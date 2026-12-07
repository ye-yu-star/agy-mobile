package com.agymobile.contract

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class McpExtensionKind {
    ANDROID_SSH,
    ANDROID_DEVICE,
}

enum class McpServerStatus {
    DISABLED,
    READY_STUB,
    RUNNING,
    ERROR,
}

data class McpToolDescriptor(
    val name: String,
    val description: String,
    val inputSchemaJson: String,
    val requiredPermission: HighRiskOperationType,
)

data class McpToolCallRequest(
    val toolName: String,
    val argumentsJson: String,
    val callerConversationId: String? = null,
)

data class McpToolCallResult(
    val success: Boolean,
    val outputJson: String? = null,
    val errorMessage: String? = null,
)

/**
 * Common lifecycle and tool-invocation contract for in-app local MCP servers (Phase 2).
 */
interface LocalMcpServerExtension {
    val kind: McpExtensionKind
    val serverName: String
    val status: StateFlow<McpServerStatus>
    val tools: List<McpToolDescriptor>

    suspend fun start(): Result<Unit>
    suspend fun stop(): Result<Unit>
    suspend fun invokeTool(request: McpToolCallRequest): McpToolCallResult
}

// ============================================================================
// Phase 2 Extension Point 1: Android SSH MCP Server (Cloud Linux over SSHJ)
// ============================================================================

enum class SshAuthMode {
    KEYSTORE_ECDSA_ED25519,
    PASSWORD_ENCRYPTED,
}

data class SshHostProfile(
    val id: String,
    val label: String,
    val host: String,
    val port: Int = 22,
    val username: String,
    val authMode: SshAuthMode,
    val keystoreKeyAlias: String,
    val knownHostFingerprintSha256: String,
    val allowedRemoteDirectories: List<String>,
)

data class SshRemoteExecRequest(
    val profileId: String,
    val remoteWorkingDir: String,
    val command: String,
    val timeoutSeconds: Int = 60,
)

data class SshRemoteExecResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val truncated: Boolean = false,
)

/**
 * Built-in Android SSH MCP Server contract (Kotlin/SSHJ + Android Keystore + remote dir allowlist).
 * Replaces local proot containers by offloading heavy toolchains to an authorized remote Linux host.
 */
interface AndroidSshMcpContract : LocalMcpServerExtension {
    val profiles: StateFlow<List<SshHostProfile>>

    fun isRemoteDirectoryAllowed(profile: SshHostProfile, remoteDir: String): Boolean
    suspend fun executeRemoteCommand(request: SshRemoteExecRequest): Result<SshRemoteExecResult>
}

/**
 * Phase 1 no-op stub for [AndroidSshMcpContract] so Phase 1 compiles without SSHJ runtime wiring.
 */
class StubAndroidSshMcpServer : AndroidSshMcpContract {
    private val _status = MutableStateFlow(McpServerStatus.READY_STUB)
    private val _profiles = MutableStateFlow<List<SshHostProfile>>(emptyList())

    override val kind: McpExtensionKind = McpExtensionKind.ANDROID_SSH
    override val serverName: String = "android-ssh-mcp"
    override val status: StateFlow<McpServerStatus> = _status.asStateFlow()
    override val profiles: StateFlow<List<SshHostProfile>> = _profiles.asStateFlow()

    override val tools: List<McpToolDescriptor> = listOf(
        McpToolDescriptor(
            name = "ssh_exec",
            description = "Execute a shell command inside an allowlisted remote Linux directory via SSH.",
            inputSchemaJson = """{"type":"object","properties":{"profileId":{"type":"string"},"remoteWorkingDir":{"type":"string"},"command":{"type":"string"}},"required":["profileId","remoteWorkingDir","command"]}""",
            requiredPermission = HighRiskOperationType.REMOTE_SSH,
        ),
    )

    override suspend fun start(): Result<Unit> = Result.success(Unit)

    override suspend fun stop(): Result<Unit> = Result.success(Unit)

    override fun isRemoteDirectoryAllowed(profile: SshHostProfile, remoteDir: String): Boolean = false

    override suspend fun executeRemoteCommand(request: SshRemoteExecRequest): Result<SshRemoteExecResult> =
        Result.failure(UnsupportedOperationException("Android SSH MCP server is scheduled for Phase 2"))

    override suspend fun invokeTool(request: McpToolCallRequest): McpToolCallResult = McpToolCallResult(
        success = false,
        errorMessage = "Android SSH MCP server is not implemented in Phase 1 stub",
    )
}

// ============================================================================
// Phase 2 Extension Point 2: Android Device MCP Server (Accessibility + Shizuku)
// ============================================================================

data class DeviceCapabilityStatus(
    val accessibilityServiceEnabled: Boolean,
    val shizukuAvailable: Boolean,
    val shizukuPermissionGranted: Boolean,
)

sealed interface DeviceAction {
    data class Tap(val x: Int, val y: Int) : DeviceAction
    data class Swipe(
        val startX: Int,
        val startY: Int,
        val endX: Int,
        val endY: Int,
        val durationMs: Long,
    ) : DeviceAction

    data class InputText(val text: String) : DeviceAction
    data class GlobalKey(val keyCodeName: String) : DeviceAction
    data class ShizukuShell(val command: String) : DeviceAction
}

/**
 * Built-in Android Device MCP Server contract (Accessibility automation + Shizuku privilege bridge).
 */
interface AndroidDeviceMcpContract : LocalMcpServerExtension {
    val capabilities: StateFlow<DeviceCapabilityStatus>

    suspend fun inspectUiHierarchy(): Result<String>
    suspend fun performAction(action: DeviceAction): Result<Unit>
}

/**
 * Phase 1 no-op stub for [AndroidDeviceMcpContract].
 */
class StubAndroidDeviceMcpServer : AndroidDeviceMcpContract {
    private val _status = MutableStateFlow(McpServerStatus.READY_STUB)
    private val _capabilities = MutableStateFlow(
        DeviceCapabilityStatus(
            accessibilityServiceEnabled = false,
            shizukuAvailable = false,
            shizukuPermissionGranted = false,
        ),
    )

    override val kind: McpExtensionKind = McpExtensionKind.ANDROID_DEVICE
    override val serverName: String = "android-device-mcp"
    override val status: StateFlow<McpServerStatus> = _status.asStateFlow()
    override val capabilities: StateFlow<DeviceCapabilityStatus> = _capabilities.asStateFlow()

    override val tools: List<McpToolDescriptor> = listOf(
        McpToolDescriptor(
            name = "device_action",
            description = "Perform an Android UI accessibility action or Shizuku privileged shell action.",
            inputSchemaJson = """{"type":"object","properties":{"action":{"type":"string"}},"required":["action"]}""",
            requiredPermission = HighRiskOperationType.DEVICE_CONTROL,
        ),
    )

    override suspend fun start(): Result<Unit> = Result.success(Unit)

    override suspend fun stop(): Result<Unit> = Result.success(Unit)

    override suspend fun inspectUiHierarchy(): Result<String> =
        Result.failure(UnsupportedOperationException("Android Device MCP server is scheduled for Phase 2"))

    override suspend fun performAction(action: DeviceAction): Result<Unit> =
        Result.failure(UnsupportedOperationException("Android Device MCP server is scheduled for Phase 2"))

    override suspend fun invokeTool(request: McpToolCallRequest): McpToolCallResult = McpToolCallResult(
        success = false,
        errorMessage = "Android Device MCP server is not implemented in Phase 1 stub",
    )
}
