package com.agymobile.contract

import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

/**
 * Phase 2-B incremental contracts for the built-in Android SSH MCP Server.
 *
 * This file is strictly additive so the frozen Phase 1 contract [McpExtensionContract]
 * (including [SshHostProfile] and [AndroidSshMcpContract]) remains 100% source- and
 * binary-compatible.
 */

enum class SshAuthType {
    PRIVATE_KEY,
    PASSWORD,
}

/**
 * Enriched Phase 2-B SSH host configuration record.
 *
 * [SshHostProfile] in `McpExtensionContract.kt` remains frozen; use [toHostProfile] to bridge
 * into [AndroidSshMcpContract.profiles].
 *
 * Non-secret metadata only: private keys, passphrases, and passwords must NEVER be stored on
 * this object or serialized into plain SharedPreferences or logs.
 */
@Serializable
data class SshHostRecord(
    val id: String,
    val name: String,
    val host: String,
    val port: Int = DEFAULT_SSH_PORT,
    val username: String,
    val authType: SshAuthType,
    val allowedRemoteDirs: List<String>,
    val pinnedHostKeySha256: String? = null,
    val lastLatencyMs: Long? = null,
    val lastTestedAtMs: Long? = null,
) {
    /**
     * Bridges this enriched record to the frozen Phase 1 [SshHostProfile] contract.
     */
    fun toHostProfile(): SshHostProfile = SshHostProfile(
        id = id,
        label = name,
        host = host,
        port = port,
        username = username,
        authMode = when (authType) {
            SshAuthType.PRIVATE_KEY -> SshAuthMode.KEYSTORE_ECDSA_ED25519
            SshAuthType.PASSWORD -> SshAuthMode.PASSWORD_ENCRYPTED
        },
        keystoreKeyAlias = secretAliasFor(id),
        knownHostFingerprintSha256 = pinnedHostKeySha256.orEmpty(),
        allowedRemoteDirectories = allowedRemoteDirs,
    )

    companion object {
        const val DEFAULT_SSH_PORT: Int = 22

        fun secretAliasFor(profileId: String): String = "ssh_secret_$profileId"

        fun fromHostProfile(profile: SshHostProfile): SshHostRecord = SshHostRecord(
            id = profile.id,
            name = profile.label,
            host = profile.host,
            port = profile.port,
            username = profile.username,
            authType = when (profile.authMode) {
                SshAuthMode.KEYSTORE_ECDSA_ED25519 -> SshAuthType.PRIVATE_KEY
                SshAuthMode.PASSWORD_ENCRYPTED -> SshAuthType.PASSWORD
            },
            allowedRemoteDirs = profile.allowedRemoteDirectories,
            pinnedHostKeySha256 = profile.knownHostFingerprintSha256.takeIf { it.isNotBlank() },
        )
    }
}

/**
 * In-memory holder for an SSH profile's private key or password material.
 *
 * Callers must invoke [wipe] in a `finally` block once authentication completes.
 * [toString] is always redacted so secrets cannot leak into logs or exception messages.
 */
class SshProfileSecret(
    val secret: CharArray,
    val passphrase: CharArray? = null,
) {
    fun wipe() {
        secret.fill('\u0000')
        passphrase?.fill('\u0000')
    }

    override fun toString(): String = "SshProfileSecret(REDACTED)"
}

/**
 * Result of testing connectivity and verifying the remote SSH host key fingerprint.
 */
@Serializable
data class SshConnectionTestResult(
    val success: Boolean,
    val latencyMs: Long,
    val remoteSummary: String? = null,
    val serverFingerprintSha256: String? = null,
    val fingerprintChangedWarning: Boolean = false,
    val errorMessage: String? = null,
)

/**
 * Result of executing a command over an SSH exec channel.
 */
@Serializable
data class SshExecResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val durationMs: Long,
    val truncated: Boolean = false,
) {
    fun toLegacyResult(): SshRemoteExecResult = SshRemoteExecResult(
        exitCode = exitCode,
        stdout = stdout,
        stderr = stderr,
        truncated = truncated,
    )
}

/**
 * Metadata for a single file or directory returned by SFTP directory listing.
 */
@Serializable
data class SshRemoteEntry(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val modifiedEpochSec: Long,
)

/**
 * Loopback HTTP JSON-RPC 2.0 endpoint exposed by the built-in Android SSH MCP server for
 * `libagy.so` mounting. Bound strictly to `127.0.0.1` and protected by a per-session Bearer token.
 */
data class SshMcpEndpointInfo(
    val host: String,
    val port: Int,
    val rpcPath: String,
    val authToken: String,
) {
    val url: String
        get() = "http://$host:$port$rpcPath"

    override fun toString(): String =
        "SshMcpEndpointInfo(host=$host, port=$port, rpcPath=$rpcPath, authToken=[REDACTED])"
}

/**
 * Persistent repository for SSH host profiles (non-secret metadata) and their encrypted credentials.
 *
 * Private keys, passphrases, and passwords must only be persisted through the encrypted vault
 * backing [saveSecret]/[loadSecret] — never in plain SharedPreferences or diagnostic logs.
 */
interface SshProfileRepository {
    val profilesFlow: StateFlow<List<SshHostRecord>>
    val activeProfileIdFlow: StateFlow<String?>

    suspend fun listProfiles(): List<SshHostRecord>
    suspend fun getProfile(profileId: String): SshHostRecord?
    suspend fun upsertProfile(profile: SshHostRecord): Result<SshHostRecord>
    suspend fun deleteProfile(profileId: String): Result<Unit>

    suspend fun getActiveProfileId(): String?
    suspend fun setActiveProfileId(profileId: String?): Result<Unit>

    suspend fun saveSecret(
        profileId: String,
        secret: CharArray,
        passphrase: CharArray? = null,
    ): Result<Unit>

    suspend fun loadSecret(profileId: String): Result<SshProfileSecret?>
    suspend fun hasSecret(profileId: String): Boolean
    suspend fun clearSecret(profileId: String): Result<Unit>
}

/**
 * Strongly-typed bridge extending [AndroidSshMcpContract] with host connectivity probing,
 * remote shell execution, and allowlisted SFTP file operations.
 */
interface SshCommandBridge {
    val hostRecords: StateFlow<List<SshHostRecord>>
    val activeProfileId: StateFlow<String?>
    val endpointInfo: StateFlow<SshMcpEndpointInfo?>

    /**
     * Connects to [profileId], verifies its SHA-256 host key fingerprint, and probes remote
     * identity (`whoami` + `uname -sr`).
     *
     * - When `pinnedHostKeySha256` is already set and differs from the server's key, connection
     *   is strictly rejected with `fingerprintChangedWarning = true` (even if [trustOnFirstUse]
     *   is true).
     * - When `pinnedHostKeySha256` is null/blank and [trustOnFirstUse] is false, returns the
     *   observed fingerprint with `success = false` so the user can explicitly confirm/pin it.
     * - When `pinnedHostKeySha256` is null/blank and [trustOnFirstUse] is true, pins the observed
     *   fingerprint in [SshProfileRepository] and completes the probe.
     */
    suspend fun testConnection(
        profileId: String,
        trustOnFirstUse: Boolean = false,
    ): SshConnectionTestResult

    suspend fun execCommand(
        profileId: String,
        remoteWorkingDir: String,
        command: String,
        timeoutSeconds: Int = DEFAULT_TIMEOUT_SECONDS,
    ): Result<SshExecResult>

    suspend fun readFile(
        profileId: String,
        remotePath: String,
        maxBytes: Int = DEFAULT_MAX_FILE_BYTES,
    ): Result<String>

    suspend fun writeFile(
        profileId: String,
        remotePath: String,
        content: String,
        createParentDirs: Boolean = false,
    ): Result<Unit>

    suspend fun listDirectory(
        profileId: String,
        remoteDir: String,
    ): Result<List<SshRemoteEntry>>

    companion object {
        const val DEFAULT_TIMEOUT_SECONDS: Int = 60
        const val MAX_TIMEOUT_SECONDS: Int = 600
        const val DEFAULT_MAX_FILE_BYTES: Int = 256 * 1024
        const val DEFAULT_MAX_OUTPUT_BYTES: Int = 256 * 1024
    }
}
