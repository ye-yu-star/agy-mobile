package com.agymobile.mcp.ssh

import com.agymobile.contract.SshAuthType
import com.agymobile.contract.SshExecResult
import com.agymobile.contract.SshHostRecord
import com.agymobile.contract.SshProfileSecret
import com.agymobile.contract.SshRemoteEntry
import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import com.jcraft.jsch.SftpException
import com.jcraft.jsch.UIKeyboardInteractive
import com.jcraft.jsch.UserInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.concurrent.atomic.AtomicReference

/**
 * Result of a successful SSH connectivity & host-key verification probe.
 */
data class SshProbeResponse(
    val latencyMs: Long,
    val remoteSummary: String,
    val serverFingerprintSha256: String,
    val trustedOnFirstUse: Boolean,
)

/**
 * Swappable SSH transport abstraction enabling deterministic JVM unit testing while production
 * Android builds use [JschSshTransport].
 */
interface SshTransport {
    suspend fun testConnection(
        profile: SshHostRecord,
        secret: SshProfileSecret?,
        trustOnFirstUse: Boolean,
        connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    ): SshProbeResponse

    suspend fun exec(
        profile: SshHostRecord,
        secret: SshProfileSecret?,
        normalizedWorkingDir: String,
        command: String,
        timeoutSeconds: Int,
        maxOutputBytes: Int,
    ): SshExecResult

    suspend fun readFile(
        profile: SshHostRecord,
        secret: SshProfileSecret?,
        normalizedRemotePath: String,
        maxBytes: Int,
    ): String

    suspend fun writeFile(
        profile: SshHostRecord,
        secret: SshProfileSecret?,
        normalizedRemotePath: String,
        content: String,
        createParentDirs: Boolean,
    )

    suspend fun listDirectory(
        profile: SshHostRecord,
        secret: SshProfileSecret?,
        normalizedRemoteDir: String,
    ): List<SshRemoteEntry>

    suspend fun closeAll()

    companion object {
        const val DEFAULT_CONNECT_TIMEOUT_MS: Int = 10_000
    }
}

/**
 * Production [SshTransport] backed by `com.github.mwiede:jsch` (pure JVM, Ed25519/RSA/ECDSA,
 * SHA-256 host key verification, no Android/BouncyCastle conflicts).
 *
 * Security invariants:
 * - Always enforces `StrictHostKeyChecking = yes` via a custom [HostKeyRepository] delegating to
 *   [SshHostKeyVerifier]; handshakes abort BEFORE credentials are sent on unpinned or mismatched keys.
 * - Wipes transient UTF-8 credential byte arrays immediately after configuring JSch authentication.
 * - Bounds stdout/stderr buffers to `maxOutputBytes` while draining remote streams to prevent OOM.
 */
class JschSshTransport(
    private val hostKeyVerifier: SshHostKeyVerifier = SshHostKeyVerifier(),
    private val pathGuard: SshPathGuard = SshPathGuard(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val connectTimeoutMs: Int = SshTransport.DEFAULT_CONNECT_TIMEOUT_MS,
) : SshTransport {

    private val activeSessions = Collections.synchronizedSet(mutableSetOf<Session>())

    override suspend fun testConnection(
        profile: SshHostRecord,
        secret: SshProfileSecret?,
        trustOnFirstUse: Boolean,
        connectTimeoutMs: Int,
    ): SshProbeResponse = withContext(ioDispatcher) {
        val startedAt = System.currentTimeMillis()
        val (session, verification) = openVerifiedSession(
            profile = profile,
            secret = secret,
            allowTrustOnFirstUse = trustOnFirstUse,
            timeoutMs = connectTimeoutMs,
        )
        try {
            val probeExec = runExecChannel(
                session = session,
                remoteCommand = "whoami && uname -sr",
                timeoutSeconds = 15,
                maxOutputBytes = 4096,
            )
            val latencyMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(0L)
            val summaryLines = probeExec.stdout
                .lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toList()
            val summary = if (summaryLines.isNotEmpty()) {
                summaryLines.joinToString(" @ ")
            } else {
                "${profile.username}@${profile.host}"
            }
            SshProbeResponse(
                latencyMs = latencyMs,
                remoteSummary = summary,
                serverFingerprintSha256 = verification.observedFingerprintSha256,
                trustedOnFirstUse = verification is HostKeyVerificationResult.TrustOnFirstUseAccepted,
            )
        } finally {
            disconnectQuietly(session)
        }
    }

    override suspend fun exec(
        profile: SshHostRecord,
        secret: SshProfileSecret?,
        normalizedWorkingDir: String,
        command: String,
        timeoutSeconds: Int,
        maxOutputBytes: Int,
    ): SshExecResult = withContext(ioDispatcher) {
        val (session, _) = openVerifiedSession(
            profile = profile,
            secret = secret,
            allowTrustOnFirstUse = false,
            timeoutMs = connectTimeoutMs,
        )
        try {
            val scopedCommand = pathGuard.buildScopedExecCommand(normalizedWorkingDir, command)
            runExecChannel(
                session = session,
                remoteCommand = scopedCommand,
                timeoutSeconds = timeoutSeconds,
                maxOutputBytes = maxOutputBytes,
            )
        } finally {
            disconnectQuietly(session)
        }
    }

    override suspend fun readFile(
        profile: SshHostRecord,
        secret: SshProfileSecret?,
        normalizedRemotePath: String,
        maxBytes: Int,
    ): String = withContext(ioDispatcher) {
        require(maxBytes > 0) { "maxBytes must be positive." }
        val (session, _) = openVerifiedSession(
            profile = profile,
            secret = secret,
            allowTrustOnFirstUse = false,
            timeoutMs = connectTimeoutMs,
        )
        var sftp: ChannelSftp? = null
        try {
            sftp = (session.openChannel("sftp") as ChannelSftp).apply {
                connect(connectTimeoutMs)
            }
            val attrs = sftp.stat(normalizedRemotePath)
            if (attrs.isDir) {
                throw IllegalArgumentException("Remote path '$normalizedRemotePath' is a directory, not a file.")
            }
            if (attrs.size > maxBytes.toLong()) {
                throw IllegalStateException(
                    "Remote file '$normalizedRemotePath' (${attrs.size} bytes) exceeds maxBytes limit ($maxBytes bytes).",
                )
            }
            sftp.get(normalizedRemotePath).use { input ->
                val result = readBoundedStream(input, maxBytes)
                if (result.truncated) {
                    throw IllegalStateException(
                        "Remote file '$normalizedRemotePath' exceeds maxBytes limit ($maxBytes bytes).",
                    )
                }
                result.text
            }
        } catch (se: SftpException) {
            throw IOException("SFTP read failed for '$normalizedRemotePath': ${SshLogRedactor.redact(se.message.orEmpty())}", se)
        } finally {
            runCatching { sftp?.disconnect() }
            disconnectQuietly(session)
        }
    }

    override suspend fun writeFile(
        profile: SshHostRecord,
        secret: SshProfileSecret?,
        normalizedRemotePath: String,
        content: String,
        createParentDirs: Boolean,
    ) = withContext(ioDispatcher) {
        val (session, _) = openVerifiedSession(
            profile = profile,
            secret = secret,
            allowTrustOnFirstUse = false,
            timeoutMs = connectTimeoutMs,
        )
        var sftp: ChannelSftp? = null
        try {
            sftp = (session.openChannel("sftp") as ChannelSftp).apply {
                connect(connectTimeoutMs)
            }
            if (createParentDirs) {
                val parent = parentPosixDir(normalizedRemotePath)
                if (parent != null) {
                    ensureRemoteDirectories(sftp, parent)
                }
            }
            val bytes = content.toByteArray(StandardCharsets.UTF_8)
            ByteArrayInputStream(bytes).use { stream ->
                sftp.put(stream, normalizedRemotePath, ChannelSftp.OVERWRITE)
            }
        } catch (se: SftpException) {
            throw IOException("SFTP write failed for '$normalizedRemotePath': ${SshLogRedactor.redact(se.message.orEmpty())}", se)
        } finally {
            runCatching { sftp?.disconnect() }
            disconnectQuietly(session)
        }
    }

    override suspend fun listDirectory(
        profile: SshHostRecord,
        secret: SshProfileSecret?,
        normalizedRemoteDir: String,
    ): List<SshRemoteEntry> = withContext(ioDispatcher) {
        val (session, _) = openVerifiedSession(
            profile = profile,
            secret = secret,
            allowTrustOnFirstUse = false,
            timeoutMs = connectTimeoutMs,
        )
        var sftp: ChannelSftp? = null
        try {
            sftp = (session.openChannel("sftp") as ChannelSftp).apply {
                connect(connectTimeoutMs)
            }
            val rawEntries = sftp.ls(normalizedRemoteDir)
            val entries = mutableListOf<SshRemoteEntry>()
            for (item in rawEntries) {
                val lsEntry = item as? ChannelSftp.LsEntry ?: continue
                val name = lsEntry.filename
                if (name == "." || name == "..") continue
                val attrs = lsEntry.attrs
                val childPath = if (normalizedRemoteDir == "/") "/$name" else "$normalizedRemoteDir/$name"
                entries += SshRemoteEntry(
                    name = name,
                    path = childPath,
                    isDirectory = attrs.isDir,
                    sizeBytes = attrs.size,
                    modifiedEpochSec = attrs.mTime.toLong(),
                )
            }
            entries.sortedWith(compareByDescending<SshRemoteEntry> { it.isDirectory }.thenBy { it.name })
        } catch (se: SftpException) {
            throw IOException("SFTP list failed for '$normalizedRemoteDir': ${SshLogRedactor.redact(se.message.orEmpty())}", se)
        } finally {
            runCatching { sftp?.disconnect() }
            disconnectQuietly(session)
        }
    }

    override suspend fun closeAll() {
        val snapshot = synchronized(activeSessions) { activeSessions.toList() }
        snapshot.forEach(::disconnectQuietly)
    }

    private fun openVerifiedSession(
        profile: SshHostRecord,
        secret: SshProfileSecret?,
        allowTrustOnFirstUse: Boolean,
        timeoutMs: Int,
    ): Pair<Session, HostKeyVerificationResult> {
        val jsch = JSch()
        val lastVerification = AtomicReference<HostKeyVerificationResult?>(null)
        jsch.hostKeyRepository = StrictVerifierHostKeyRepository(
            verifier = hostKeyVerifier,
            pinnedFingerprint = profile.pinnedHostKeySha256,
            allowTrustOnFirstUse = allowTrustOnFirstUse,
            lastVerificationRef = lastVerification,
        )

        var passwordForAuth: String? = null
        when (profile.authType) {
            SshAuthType.PRIVATE_KEY -> {
                if (secret != null && secret.secret.isNotEmpty()) {
                    val keyBytes = charsToUtf8Bytes(secret.secret)
                    val passBytes = secret.passphrase?.takeIf { it.isNotEmpty() }?.let(::charsToUtf8Bytes)
                    try {
                        jsch.addIdentity("profile-${profile.id}", keyBytes, null, passBytes)
                    } finally {
                        keyBytes.fill(0)
                        passBytes?.fill(0)
                    }
                } else if (!allowTrustOnFirstUse && profile.pinnedHostKeySha256 != null) {
                    throw IllegalStateException("Missing private key credential for SSH profile '${profile.id}'.")
                }
            }

            SshAuthType.PASSWORD -> {
                if (secret != null && secret.secret.isNotEmpty()) {
                    passwordForAuth = String(secret.secret)
                } else if (!allowTrustOnFirstUse && profile.pinnedHostKeySha256 != null) {
                    throw IllegalStateException("Missing password credential for SSH profile '${profile.id}'.")
                }
            }
        }

        val session = jsch.getSession(profile.username, profile.host, profile.port)
        // StrictHostKeyChecking is ALWAYS "yes"; our HostKeyRepository decides OK / CHANGED / NOT_INCLUDED.
        session.setConfig("StrictHostKeyChecking", "yes")
        session.setConfig("HashKnownHosts", "no")
        session.setConfig("server_host_key", PREFERRED_HOST_KEY_ALGORITHMS)
        session.setConfig(
            "PreferredAuthentications",
            when (profile.authType) {
                SshAuthType.PRIVATE_KEY -> "publickey"
                SshAuthType.PASSWORD -> "password,keyboard-interactive"
            },
        )
        if (passwordForAuth != null) {
            val pwdBytes = passwordForAuth.toByteArray(StandardCharsets.UTF_8)
            try {
                session.setPassword(pwdBytes)
            } finally {
                pwdBytes.fill(0)
            }
        }
        session.userInfo = NonInteractiveSshUserInfo(passwordForAuth)

        activeSessions.add(session)
        try {
            session.connect(timeoutMs)
            val verified = lastVerification.get()
                ?: throw SshHostKeyException(
                    observedFingerprintSha256 = "",
                    expectedFingerprintSha256 = profile.pinnedHostKeySha256,
                    isMismatchMitm = false,
                    message = "SSH host key verification callback did not execute; connection aborted.",
                )
            when (verified) {
                is HostKeyVerificationResult.Matched,
                is HostKeyVerificationResult.TrustOnFirstUseAccepted,
                -> return session to verified

                is HostKeyVerificationResult.UnpinnedRequiresConfirmation -> {
                    disconnectQuietly(session)
                    throw SshHostKeyException(
                        observedFingerprintSha256 = verified.observedFingerprintSha256,
                        expectedFingerprintSha256 = null,
                        isMismatchMitm = false,
                        message = "Unpinned SSH host key (${verified.observedFingerprintSha256}). Confirm fingerprint to trust and pin.",
                    )
                }

                is HostKeyVerificationResult.MismatchMitmDetected -> {
                    disconnectQuietly(session)
                    throw SshHostKeyException(
                        observedFingerprintSha256 = verified.observedFingerprintSha256,
                        expectedFingerprintSha256 = verified.expectedFingerprintSha256,
                        isMismatchMitm = true,
                        message = "MITM WARNING: SSH host key fingerprint changed! Expected ${verified.expectedFingerprintSha256}, observed ${verified.observedFingerprintSha256}.",
                    )
                }
            }
        } catch (ex: JSchException) {
            disconnectQuietly(session)
            val observed = lastVerification.get()
            if (observed is HostKeyVerificationResult.MismatchMitmDetected) {
                throw SshHostKeyException(
                    observedFingerprintSha256 = observed.observedFingerprintSha256,
                    expectedFingerprintSha256 = observed.expectedFingerprintSha256,
                    isMismatchMitm = true,
                    message = "MITM WARNING: SSH host key fingerprint changed! Expected ${observed.expectedFingerprintSha256}, observed ${observed.observedFingerprintSha256}.",
                )
            }
            if (observed is HostKeyVerificationResult.UnpinnedRequiresConfirmation) {
                throw SshHostKeyException(
                    observedFingerprintSha256 = observed.observedFingerprintSha256,
                    expectedFingerprintSha256 = null,
                    isMismatchMitm = false,
                    message = "Unpinned SSH host key (${observed.observedFingerprintSha256}). Confirm fingerprint to trust and pin.",
                )
            }
            throw IOException("SSH connection failed: ${SshLogRedactor.redact(ex.message.orEmpty())}", ex)
        } catch (t: Throwable) {
            disconnectQuietly(session)
            throw t
        }
    }

    private suspend fun runExecChannel(
        session: Session,
        remoteCommand: String,
        timeoutSeconds: Int,
        maxOutputBytes: Int,
    ): SshExecResult = coroutineScope {
        val startedAt = System.currentTimeMillis()
        val channel = session.openChannel("exec") as ChannelExec
        channel.setCommand(remoteCommand)
        channel.setInputStream(null)
        val stdoutStream = channel.inputStream
        val stderrStream = channel.errStream

        val timeoutMs = timeoutSeconds.coerceAtLeast(1) * 1_000L
        channel.connect(connectTimeoutMs)
        try {
            val stdoutDeferred = async(ioDispatcher) { readBoundedStream(stdoutStream, maxOutputBytes) }
            val stderrDeferred = async(ioDispatcher) { readBoundedStream(stderrStream, maxOutputBytes) }

            val completed = withTimeoutOrNull(timeoutMs) {
                val out = stdoutDeferred.await()
                val err = stderrDeferred.await()
                while (!channel.isClosed) {
                    delay(10L)
                }
                out to err
            }

            if (completed == null) {
                runCatching { channel.sendSignal("KILL") }
                runCatching { channel.disconnect() }
                stdoutDeferred.cancel()
                stderrDeferred.cancel()
                throw IOException("SSH command timed out after ${timeoutSeconds}s.")
            }

            val (outResult, errResult) = completed
            val durationMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(0L)
            SshExecResult(
                exitCode = channel.exitStatus,
                stdout = outResult.text,
                stderr = errResult.text,
                durationMs = durationMs,
                truncated = outResult.truncated || errResult.truncated,
            )
        } catch (ce: CancellationException) {
            runCatching { channel.sendSignal("KILL") }
            throw ce
        } finally {
            runCatching { channel.disconnect() }
        }
    }

    private fun ensureRemoteDirectories(sftp: ChannelSftp, normalizedDir: String) {
        val segments = normalizedDir.split('/').filter { it.isNotEmpty() }
        var current = ""
        for (segment in segments) {
            current = "$current/$segment"
            val exists = runCatching { sftp.stat(current) }.isSuccess
            if (!exists) {
                sftp.mkdir(current)
            }
        }
    }

    private fun parentPosixDir(normalizedPath: String): String? {
        val lastSlash = normalizedPath.lastIndexOf('/')
        return if (lastSlash <= 0) null else normalizedPath.substring(0, lastSlash)
    }

    private fun disconnectQuietly(session: Session) {
        activeSessions.remove(session)
        runCatching {
            if (session.isConnected) {
                session.disconnect()
            }
        }
    }

    private data class BoundedReadResult(
        val text: String,
        val truncated: Boolean,
    )

    private fun readBoundedStream(stream: InputStream, maxBytes: Int): BoundedReadResult {
        val out = ByteArrayOutputStream(minOf(maxBytes, 8192))
        val buffer = ByteArray(4096)
        var captured = 0
        var truncated = false
        while (true) {
            val read = stream.read(buffer)
            if (read < 0) break
            if (captured < maxBytes) {
                val toWrite = minOf(read, maxBytes - captured)
                out.write(buffer, 0, toWrite)
                captured += toWrite
                if (toWrite < read) {
                    truncated = true
                }
            } else if (read > 0) {
                truncated = true
            }
        }
        return BoundedReadResult(
            text = out.toString(StandardCharsets.UTF_8.name()),
            truncated = truncated,
        )
    }

    private fun charsToUtf8Bytes(chars: CharArray): ByteArray {
        val bb: ByteBuffer = StandardCharsets.UTF_8.encode(CharBuffer.wrap(chars))
        val bytes = ByteArray(bb.remaining())
        bb.get(bytes)
        if (bb.hasArray()) {
            bb.array().fill(0)
        }
        return bytes
    }

    /**
     * Bridges JSch's [HostKeyRepository] callback directly into [SshHostKeyVerifier].
     */
    private class StrictVerifierHostKeyRepository(
        private val verifier: SshHostKeyVerifier,
        private val pinnedFingerprint: String?,
        private val allowTrustOnFirstUse: Boolean,
        private val lastVerificationRef: AtomicReference<HostKeyVerificationResult?>,
    ) : HostKeyRepository {
        override fun check(host: String, key: ByteArray): Int {
            val result = verifier.verify(
                observedKeyBytes = key,
                pinnedFingerprintSha256 = pinnedFingerprint,
                allowTrustOnFirstUse = allowTrustOnFirstUse,
            )
            lastVerificationRef.set(result)
            return when (result) {
                is HostKeyVerificationResult.Matched,
                is HostKeyVerificationResult.TrustOnFirstUseAccepted,
                -> HostKeyRepository.OK

                is HostKeyVerificationResult.UnpinnedRequiresConfirmation ->
                    HostKeyRepository.NOT_INCLUDED

                is HostKeyVerificationResult.MismatchMitmDetected ->
                    HostKeyRepository.CHANGED
            }
        }

        override fun add(hostkey: HostKey, ui: UserInfo?) = Unit
        override fun remove(host: String, type: String) = Unit
        override fun remove(host: String, type: String, key: ByteArray?) = Unit
        override fun getKnownHostsRepositoryID(): String = "agy-mobile-strict-sha256-verifier"
        override fun getHostKey(): Array<HostKey> = emptyArray()
        override fun getHostKey(host: String, type: String): Array<HostKey> = emptyArray()
    }

    /**
     * Non-interactive [UserInfo] that NEVER auto-accepts yes/no host key prompts.
     */
    private class NonInteractiveSshUserInfo(
        private val password: String?,
    ) : UserInfo, UIKeyboardInteractive {
        override fun getPassphrase(): String? = null
        override fun getPassword(): String? = password
        override fun promptPassword(message: String?): Boolean = password != null
        override fun promptPassphrase(message: String?): Boolean = false
        override fun promptYesNo(message: String?): Boolean = false
        override fun showMessage(message: String?) = Unit

        override fun promptKeyboardInteractive(
            destination: String?,
            name: String?,
            instruction: String?,
            prompt: Array<out String>?,
            echo: BooleanArray?,
        ): Array<String>? {
            val pwd = password ?: return null
            if (prompt == null || prompt.size != 1) return null
            return arrayOf(pwd)
        }
    }

    companion object {
        private const val PREFERRED_HOST_KEY_ALGORITHMS: String =
            "ssh-ed25519,ecdsa-sha2-nistp256,ecdsa-sha2-nistp384,ecdsa-sha2-nistp521,rsa-sha2-512,rsa-sha2-256,ssh-rsa"
    }
}
