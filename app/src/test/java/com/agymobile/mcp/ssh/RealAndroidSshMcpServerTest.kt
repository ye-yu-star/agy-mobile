package com.agymobile.mcp.ssh

import com.agymobile.contract.HighRiskOperationType
import com.agymobile.contract.McpServerStatus
import com.agymobile.contract.McpToolCallRequest
import com.agymobile.contract.PermissionDecision
import com.agymobile.contract.PermissionDecisionScope
import com.agymobile.contract.SshAuthType
import com.agymobile.contract.SshExecResult
import com.agymobile.contract.SshHostRecord
import com.agymobile.contract.SshProfileSecret
import com.agymobile.contract.SshRemoteEntry
import com.agymobile.contract.SshRemoteExecRequest
import com.agymobile.engine.PermissionGateEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Socket
import java.net.URL

@OptIn(ExperimentalCoroutinesApi::class)
class RealAndroidSshMcpServerTest {

    private val verifier = SshHostKeyVerifier()
    private val json = Json { ignoreUnknownKeys = true }
    private val nodeHostKeyBytes = "jp-ai-node-ed25519-pubkey".toByteArray(Charsets.UTF_8)
    private val mitmHostKeyBytes = "mitm-rogue-ed25519-pubkey".toByteArray(Charsets.UTF_8)
    private val nodeFingerprint = verifier.computeSha256Fingerprint(nodeHostKeyBytes)

    private fun sampleProfile(
        id: String = "jp-ai-node",
        pinnedFp: String? = nodeFingerprint,
        allowedDirs: List<String> = listOf("/home/ubuntu/work"),
    ): SshHostRecord = SshHostRecord(
        id = id,
        name = "jp-ai-node",
        host = "100.64.0.10",
        port = 22,
        username = "ubuntu",
        authType = SshAuthType.PRIVATE_KEY,
        allowedRemoteDirs = allowedDirs,
        pinnedHostKeySha256 = pinnedFp,
    )

    @Test
    fun `PermissionGate denial or timeout never invokes SSH transport`() = runTest {
        val repo = InMemorySshProfileRepository(
            initialProfiles = listOf(sampleProfile()),
            initialActiveProfileId = "jp-ai-node",
        )
        repo.saveSecret("jp-ai-node", "-----BEGIN OPENSSH PRIVATE KEY-----\nSECRET\n-----END OPENSSH PRIVATE KEY-----".toCharArray())

        val gate = PermissionGateEngine()
        val transport = FakeSshTransport(serverKeyBytes = nodeHostKeyBytes)
        val server = RealAndroidSshMcpServer(
            repository = repo,
            permissionGate = gate,
            transport = transport,
            approvalTimeoutMs = 3_000L,
        )

        // 1. Explicit user denial blocks remote execution
        val deniedDeferred = async {
            server.execCommand("jp-ai-node", "/home/ubuntu/work", "uname -a")
        }
        runCurrent()
        val pending = gate.pendingRequests.value.single()
        assertEquals(HighRiskOperationType.REMOTE_SSH, pending.operationType)
        assertEquals("jp-ai-node:/home/ubuntu/work", pending.targetResource)
        gate.submitDecision(
            PermissionDecision(
                requestId = pending.requestId,
                approved = false,
                scope = PermissionDecisionScope.DENY_ONCE,
                decidedAtEpochMs = 1_000L,
                reason = "User denied",
            ),
        )
        val deniedResult = deniedDeferred.await()
        assertTrue(deniedResult.isFailure)
        assertTrue(deniedResult.exceptionOrNull() is SecurityException)
        assertEquals(0, transport.execCalls.size)

        // 2. Approval timeout fails closed without invoking transport
        val timedOutDeferred = async {
            server.execCommand("jp-ai-node", "/home/ubuntu/work", "ls -la")
        }
        runCurrent()
        assertEquals(1, gate.pendingRequests.value.size)
        advanceTimeBy(3_001L)
        runCurrent()
        val timeoutResult = timedOutDeferred.await()
        assertTrue(timeoutResult.isFailure)
        assertTrue(timeoutResult.exceptionOrNull() is SecurityException)
        assertEquals(0, transport.execCalls.size)
    }

    @Test
    fun `approved ssh_exec executes command, returns stdout and exitCode, and truncates oversized output`() = runTest {
        val repo = InMemorySshProfileRepository(
            initialProfiles = listOf(sampleProfile()),
            initialActiveProfileId = "jp-ai-node",
        )
        repo.saveSecret("jp-ai-node", "dummy-key".toCharArray())

        val gate = PermissionGateEngine()
        val transport = FakeSshTransport(
            serverKeyBytes = nodeHostKeyBytes,
            nextExecResult = SshExecResult(
                exitCode = 0,
                stdout = "hello-from-jp-ai-node\n",
                stderr = "",
                durationMs = 42L,
                truncated = false,
            ),
        )
        val server = RealAndroidSshMcpServer(
            repository = repo,
            permissionGate = gate,
            transport = transport,
            maxOutputBytes = 32,
        )

        // 1. Normal execution via legacy AndroidSshMcpContract bridge
        val deferred = async {
            server.executeRemoteCommand(
                SshRemoteExecRequest(
                    profileId = "jp-ai-node",
                    remoteWorkingDir = "/home/ubuntu/work/./repo/",
                    command = "echo hello",
                ),
            )
        }
        runCurrent()
        val req = gate.pendingRequests.value.single()
        gate.submitDecision(
            PermissionDecision(
                requestId = req.requestId,
                approved = true,
                scope = PermissionDecisionScope.ALLOW_ONCE,
                decidedAtEpochMs = 2_000L,
            ),
        )
        val res = deferred.await().getOrThrow()
        assertEquals(0, res.exitCode)
        assertEquals("hello-from-jp-ai-node\n", res.stdout)
        assertFalse(res.truncated)
        assertEquals("/home/ubuntu/work/repo", transport.execCalls.single().workingDir)

        // 2. Oversized output gets cleanly truncated with truncated=true
        transport.nextExecResult = SshExecResult(
            exitCode = 0,
            stdout = "A".repeat(120),
            stderr = "",
            durationMs = 10L,
            truncated = false,
        )
        val truncDeferred = async {
            server.execCommand("jp-ai-node", "/home/ubuntu/work", "cat large.log")
        }
        runCurrent()
        val req2 = gate.pendingRequests.value.single()
        gate.submitDecision(
            PermissionDecision(
                requestId = req2.requestId,
                approved = true,
                scope = PermissionDecisionScope.ALLOW_ONCE,
                decidedAtEpochMs = 3_000L,
            ),
        )
        val truncRes = truncDeferred.await().getOrThrow()
        assertTrue(truncRes.truncated)
        assertEquals(32, truncRes.stdout.toByteArray(Charsets.UTF_8).size)
    }

    @Test
    fun `SFTP read, write, and list enforce remote directory allowlist and write PermissionGate`() = runTest {
        val repo = InMemorySshProfileRepository(
            initialProfiles = listOf(sampleProfile()),
            initialActiveProfileId = "jp-ai-node",
        )
        repo.saveSecret("jp-ai-node", "dummy-key".toCharArray())

        val gate = PermissionGateEngine()
        val transport = FakeSshTransport(serverKeyBytes = nodeHostKeyBytes)
        transport.remoteFiles["/home/ubuntu/work/README.md"] = "# Remote Node"
        val server = RealAndroidSshMcpServer(
            repository = repo,
            permissionGate = gate,
            transport = transport,
        )

        // Out-of-allowlist traversal rejected immediately without touching transport or PermissionGate
        val escapedRead = server.readFile("jp-ai-node", "/home/ubuntu/work/../../etc/passwd")
        assertTrue(escapedRead.isFailure)
        assertTrue(escapedRead.exceptionOrNull() is SecurityException)

        val escapedList = server.listDirectory("jp-ai-node", "/home/ubuntu/work2")
        assertTrue(escapedList.isFailure)
        assertTrue(escapedList.exceptionOrNull() is SecurityException)

        val escapedWrite = server.writeFile("jp-ai-node", "/etc/hosts", "127.0.0.1 evil")
        assertTrue(escapedWrite.isFailure)
        assertTrue(escapedWrite.exceptionOrNull() is SecurityException)
        assertTrue(gate.pendingRequests.value.isEmpty())

        // Allowed read and list succeed
        assertEquals("# Remote Node", server.readFile("jp-ai-node", "/home/ubuntu/work/README.md").getOrThrow())
        val entries = server.listDirectory("jp-ai-node", "/home/ubuntu/work").getOrThrow()
        assertEquals(1, entries.size)
        assertEquals("README.md", entries.single().name)

        // Allowed write requires PermissionGate approval
        val writeDeferred = async {
            server.writeFile("jp-ai-node", "/home/ubuntu/work/out.txt", "hello remote")
        }
        runCurrent()
        val writeReq = gate.pendingRequests.value.single()
        assertEquals("ssh_write_file", writeReq.sourceTool)
        gate.submitDecision(
            PermissionDecision(
                requestId = writeReq.requestId,
                approved = true,
                scope = PermissionDecisionScope.ALLOW_ONCE,
                decidedAtEpochMs = 4_000L,
            ),
        )
        assertTrue(writeDeferred.await().isSuccess)
        assertEquals("hello remote", transport.remoteFiles["/home/ubuntu/work/out.txt"])
    }

    @Test
    fun `testConnection enforces TOFU confirmation, pins fingerprint, and warns on MITM change`() = runTest {
        val repo = InMemorySshProfileRepository(
            initialProfiles = listOf(sampleProfile(pinnedFp = null)),
            initialActiveProfileId = "jp-ai-node",
        )
        repo.saveSecret("jp-ai-node", "dummy-key".toCharArray())

        val gate = PermissionGateEngine()
        val transport = FakeSshTransport(serverKeyBytes = nodeHostKeyBytes)
        val server = RealAndroidSshMcpServer(
            repository = repo,
            permissionGate = gate,
            transport = transport,
            clockMs = { 123_456L },
        )

        // Operational command refused before fingerprint is pinned
        val unpinnedRead = server.readFile("jp-ai-node", "/home/ubuntu/work/file.txt")
        assertTrue(unpinnedRead.isFailure)
        assertTrue(unpinnedRead.exceptionOrNull() is SshHostKeyException)

        // 1. First probe without TOFU returns observed fingerprint without pinning
        val unpinnedTest = server.testConnection("jp-ai-node", trustOnFirstUse = false)
        assertFalse(unpinnedTest.success)
        assertFalse(unpinnedTest.fingerprintChangedWarning)
        assertEquals(nodeFingerprint, unpinnedTest.serverFingerprintSha256)
        assertNull(repo.getProfile("jp-ai-node")?.pinnedHostKeySha256)

        // 2. User confirms TOFU -> pins fingerprint and records latency/timestamp
        val pinnedTest = server.testConnection("jp-ai-node", trustOnFirstUse = true)
        assertTrue(pinnedTest.success)
        assertEquals(nodeFingerprint, pinnedTest.serverFingerprintSha256)
        assertEquals("ubuntu @ Linux 6.8.0", pinnedTest.remoteSummary)
        val stored = repo.getProfile("jp-ai-node")!!
        assertEquals(nodeFingerprint, stored.pinnedHostKeySha256)
        assertEquals(123_456L, stored.lastTestedAtMs)

        // 3. Server key changes (MITM) -> strictly rejected with fingerprintChangedWarning=true even if trustOnFirstUse=true
        transport.serverKeyBytes = mitmHostKeyBytes
        val mitmTest = server.testConnection("jp-ai-node", trustOnFirstUse = true)
        assertFalse(mitmTest.success)
        assertTrue(mitmTest.fingerprintChangedWarning)
        assertEquals(verifier.computeSha256Fingerprint(mitmHostKeyBytes), mitmTest.serverFingerprintSha256)
    }

    @Test
    fun `profile repository and log redactor keep credentials out of metadata and logs`() = runTest {
        val repo = InMemorySshProfileRepository()
        val profile = sampleProfile()
        repo.upsertProfile(profile).getOrThrow()
        repo.setActiveProfileId(profile.id).getOrThrow()

        val rawPem = "-----BEGIN OPENSSH PRIVATE KEY-----\nabc123secret\n-----END OPENSSH PRIVATE KEY-----"
        repo.saveSecret(profile.id, rawPem.toCharArray(), "pass123".toCharArray()).getOrThrow()
        assertTrue(repo.hasSecret(profile.id))

        val loaded = repo.loadSecret(profile.id).getOrThrow()!!
        assertEquals("SshProfileSecret(REDACTED)", loaded.toString())
        assertEquals(rawPem, String(loaded.secret))
        loaded.wipe()
        assertTrue(loaded.secret.all { it == '\u0000' })

        val redacted = SshLogRedactor.redact("Failed auth with $rawPem and password=supersecret Authorization: Bearer tok_1234567890")
        assertFalse(redacted.contains("abc123secret"))
        assertFalse(redacted.contains("supersecret"))
        assertFalse(redacted.contains("tok_1234567890"))

        repo.deleteProfile(profile.id).getOrThrow()
        assertFalse(repo.hasSecret(profile.id))
        assertNull(repo.getActiveProfileId())
    }

    @Test
    fun `blocks dangerous commands before opening PermissionGate and keeps legacy profiles flow synced`() = runTest {
        val repo = InMemorySshProfileRepository()
        val gate = PermissionGateEngine()
        val transport = FakeSshTransport(serverKeyBytes = nodeHostKeyBytes)
        val server = RealAndroidSshMcpServer(
            repository = repo,
            permissionGate = gate,
            transport = transport,
        )

        assertTrue(server.profiles.value.isEmpty())
        val profile = sampleProfile()
        repo.upsertProfile(profile).getOrThrow()
        assertEquals(1, server.profiles.value.size)
        val legacyProfile = server.profiles.value.single()
        assertEquals("jp-ai-node", legacyProfile.id)
        assertTrue(server.isRemoteDirectoryAllowed(legacyProfile, "/home/ubuntu/work/sub"))
        assertFalse(server.isRemoteDirectoryAllowed(legacyProfile, "/home/ubuntu/work/../etc"))

        // High-risk destructive command must fail BEFORE prompting PermissionGate or touching transport
        val blockedRm = server.execCommand("jp-ai-node", "/home/ubuntu/work", "rm -rf /")
        assertTrue(blockedRm.isFailure)
        assertTrue(blockedRm.exceptionOrNull() is SecurityException)
        assertTrue(gate.pendingRequests.value.isEmpty())
        assertEquals(0, transport.execCalls.size)

        val blockedAuthKeys = server.execCommand("jp-ai-node", "/home/ubuntu/work", "echo key >> ~/.ssh/authorized_keys")
        assertTrue(blockedAuthKeys.isFailure)
        assertTrue(blockedAuthKeys.exceptionOrNull() is SecurityException)
        assertTrue(gate.pendingRequests.value.isEmpty())
        assertEquals(0, transport.execCalls.size)
    }

    @Test
    fun `Loopback MCP HTTP server enforces Bearer auth and completes JSON-RPC tools_list and tools_call`() = runTest {
        val repo = InMemorySshProfileRepository(
            initialProfiles = listOf(sampleProfile()),
            initialActiveProfileId = "jp-ai-node",
        )
        repo.saveSecret("jp-ai-node", "-----BEGIN OPENSSH PRIVATE KEY-----\nTOPSECRET\n-----END OPENSSH PRIVATE KEY-----".toCharArray())

        val gate = PermissionGateEngine(
            initialRules = listOf(
                com.agymobile.contract.SessionPermissionRule(
                    operationType = HighRiskOperationType.REMOTE_SSH,
                    targetPattern = "jp-ai-node:/home/ubuntu/work",
                    allow = true,
                    createdAtEpochMs = 1L,
                ),
            ),
        )
        val transport = FakeSshTransport(
            serverKeyBytes = nodeHostKeyBytes,
            nextExecResult = SshExecResult(
                exitCode = 0,
                stdout = "build-ok\n",
                stderr = "",
                durationMs = 15L,
            ),
        )
        val server = RealAndroidSshMcpServer(
            repository = repo,
            permissionGate = gate,
            transport = transport,
        )

        server.start().getOrThrow()
        assertEquals(McpServerStatus.RUNNING, server.status.value)
        val endpoint = server.endpointInfo.value
        assertNotNull(endpoint)
        assertEquals("127.0.0.1", endpoint!!.host)
        assertTrue(endpoint.port > 0)
        assertFalse(endpoint.toString().contains(endpoint.authToken))

        try {
            withContext(Dispatchers.IO) {
                // 1. Missing or wrong Bearer token -> 401 Unauthorized
                val unauthStatus = postJsonRpc(endpoint.url, authHeader = null, body = """{"jsonrpc":"2.0","id":1,"method":"tools/list"}""").first
                assertEquals(401, unauthStatus)

                val wrongTokenStatus = postJsonRpc(endpoint.url, authHeader = "Bearer wrong-token", body = """{"jsonrpc":"2.0","id":1,"method":"tools/list"}""").first
                assertEquals(401, wrongTokenStatus)

                val authHeader = "Bearer ${endpoint.authToken}"

                // 2. initialize
                val (initStatus, initBody) = postJsonRpc(endpoint.url, authHeader, """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}""")
                assertEquals(200, initStatus)
                val initJson = json.parseToJsonElement(initBody).jsonObject
                assertEquals("android-ssh-mcp", initJson["result"]!!.jsonObject["serverInfo"]!!.jsonObject["name"]!!.jsonPrimitive.content)

                // 3. tools/list returns all 5 MCP tools
                val (listStatus, listBody) = postJsonRpc(endpoint.url, authHeader, """{"jsonrpc":"2.0","id":2,"method":"tools/list"}""")
                assertEquals(200, listStatus)
                val toolNames = json.parseToJsonElement(listBody).jsonObject["result"]!!.jsonObject["tools"]!!.jsonArray
                    .map { it.jsonObject["name"]!!.jsonPrimitive.content }
                assertEquals(
                    listOf("ssh_list_hosts", "ssh_exec", "ssh_read_file", "ssh_write_file", "ssh_list_dir"),
                    toolNames,
                )

                // 4. tools/call ssh_list_hosts never leaks secrets
                val (hostsStatus, hostsBody) = postJsonRpc(
                    endpoint.url,
                    authHeader,
                    """{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"ssh_list_hosts","arguments":{}}}""",
                )
                assertEquals(200, hostsStatus)
                assertFalse(hostsBody.contains("TOPSECRET"))
                val hostsResult = json.parseToJsonElement(hostsBody).jsonObject["result"]!!.jsonObject
                assertFalse(hostsResult["isError"]!!.jsonPrimitive.boolean)
                assertTrue(hostsResult["content"]!!.jsonArray.single().jsonObject["text"]!!.jsonPrimitive.content.contains("jp-ai-node"))

                // 5. tools/call ssh_exec executes through server & PermissionGate
                val (execStatus, execBody) = postJsonRpc(
                    endpoint.url,
                    authHeader,
                    """{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"ssh_exec","arguments":{"remoteWorkingDir":"/home/ubuntu/work","command":"make build"}}}""",
                )
                assertEquals(200, execStatus)
                val execRpcResult = json.parseToJsonElement(execBody).jsonObject["result"]!!.jsonObject
                assertFalse(execRpcResult["isError"]!!.jsonPrimitive.boolean)
                val innerExecJson = json.parseToJsonElement(
                    execRpcResult["content"]!!.jsonArray.single().jsonObject["text"]!!.jsonPrimitive.content,
                ).jsonObject
                assertEquals(0, innerExecJson["exitCode"]!!.jsonPrimitive.int)
                assertEquals("build-ok\n", innerExecJson["stdout"]!!.jsonPrimitive.content)

                // 6. tools/call ssh_list_dir with traversal path returns isError=true
                val (escapeStatus, escapeBody) = postJsonRpc(
                    endpoint.url,
                    authHeader,
                    """{"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"name":"ssh_list_dir","arguments":{"remoteDir":"/home/ubuntu/work/../../etc"}}}""",
                )
                assertEquals(200, escapeStatus)
                val escapeResult = json.parseToJsonElement(escapeBody).jsonObject["result"]!!.jsonObject
                assertTrue(escapeResult["isError"]!!.jsonPrimitive.boolean)
            }
        } finally {
            server.stop().getOrThrow()
        }

        assertEquals(McpServerStatus.DISABLED, server.status.value)
        assertNull(server.endpointInfo.value)
        assertEquals(1, transport.closeAllCalls)

        // Verify loopback port was cleanly released
        val portStillOpen = runCatching {
            Socket("127.0.0.1", endpoint.port).use { true }
        }.getOrDefault(false)
        assertFalse(portStillOpen)
    }

    private fun postJsonRpc(url: String, authHeader: String?, body: String): Pair<Int, String> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 5_000
            readTimeout = 5_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            if (authHeader != null) {
                setRequestProperty("Authorization", authHeader)
            }
        }
        try {
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val responseText = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            return code to responseText
        } finally {
            conn.disconnect()
        }
    }

    private class FakeSshTransport(
        var serverKeyBytes: ByteArray,
        var nextExecResult: SshExecResult = SshExecResult(0, "ok\n", "", 5L),
    ) : SshTransport {
        data class RecordedExec(
            val profileId: String,
            val workingDir: String,
            val command: String,
        )

        private val hostKeyVerifier = SshHostKeyVerifier()
        val execCalls = mutableListOf<RecordedExec>()
        val remoteFiles = linkedMapOf<String, String>()
        var closeAllCalls: Int = 0

        override suspend fun testConnection(
            profile: SshHostRecord,
            secret: SshProfileSecret?,
            trustOnFirstUse: Boolean,
            connectTimeoutMs: Int,
        ): SshProbeResponse {
            val verified = hostKeyVerifier.requireVerified(
                observedKeyBytes = serverKeyBytes,
                pinnedFingerprintSha256 = profile.pinnedHostKeySha256,
                allowTrustOnFirstUse = trustOnFirstUse,
            )
            return SshProbeResponse(
                latencyMs = 18L,
                remoteSummary = "${profile.username} @ Linux 6.8.0",
                serverFingerprintSha256 = verified.observedFingerprintSha256,
                trustedOnFirstUse = verified is HostKeyVerificationResult.TrustOnFirstUseAccepted,
            )
        }

        override suspend fun exec(
            profile: SshHostRecord,
            secret: SshProfileSecret?,
            normalizedWorkingDir: String,
            command: String,
            timeoutSeconds: Int,
            maxOutputBytes: Int,
        ): SshExecResult {
            hostKeyVerifier.requireVerified(
                observedKeyBytes = serverKeyBytes,
                pinnedFingerprintSha256 = profile.pinnedHostKeySha256,
                allowTrustOnFirstUse = false,
            )
            execCalls += RecordedExec(profile.id, normalizedWorkingDir, command)
            return nextExecResult
        }

        override suspend fun readFile(
            profile: SshHostRecord,
            secret: SshProfileSecret?,
            normalizedRemotePath: String,
            maxBytes: Int,
        ): String {
            hostKeyVerifier.requireVerified(serverKeyBytes, profile.pinnedHostKeySha256, allowTrustOnFirstUse = false)
            return remoteFiles[normalizedRemotePath]
                ?: throw IOException("No such remote file: $normalizedRemotePath")
        }

        override suspend fun writeFile(
            profile: SshHostRecord,
            secret: SshProfileSecret?,
            normalizedRemotePath: String,
            content: String,
            createParentDirs: Boolean,
        ) {
            hostKeyVerifier.requireVerified(serverKeyBytes, profile.pinnedHostKeySha256, allowTrustOnFirstUse = false)
            remoteFiles[normalizedRemotePath] = content
        }

        override suspend fun listDirectory(
            profile: SshHostRecord,
            secret: SshProfileSecret?,
            normalizedRemoteDir: String,
        ): List<SshRemoteEntry> {
            hostKeyVerifier.requireVerified(serverKeyBytes, profile.pinnedHostKeySha256, allowTrustOnFirstUse = false)
            val prefix = "$normalizedRemoteDir/"
            return remoteFiles.entries
                .filter { it.key.startsWith(prefix) && !it.key.removePrefix(prefix).contains('/') }
                .map { (path, content) ->
                    SshRemoteEntry(
                        name = path.removePrefix(prefix),
                        path = path,
                        isDirectory = false,
                        sizeBytes = content.toByteArray(Charsets.UTF_8).size.toLong(),
                        modifiedEpochSec = 1_700_000_000L,
                    )
                }
        }

        override suspend fun closeAll() {
            closeAllCalls += 1
        }
    }
}
