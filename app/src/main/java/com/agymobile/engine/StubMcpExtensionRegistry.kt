package com.agymobile.engine

import com.agymobile.contract.HighRiskOperationType
import com.agymobile.contract.LocalMcpServerExtension
import com.agymobile.contract.McpExtensionKind
import com.agymobile.contract.McpServerStatus
import com.agymobile.contract.McpToolCallRequest
import com.agymobile.contract.McpToolCallResult
import com.agymobile.contract.McpToolDescriptor
import com.agymobile.contract.PermissionGate
import com.agymobile.contract.PermissionRequest
import com.agymobile.contract.RiskLevel
import com.agymobile.contract.StreamJsonCodec
import com.agymobile.contract.StubAndroidDeviceMcpServer
import com.agymobile.contract.StubAndroidSshMcpServer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID

/**
 * Immutable registry snapshot for a registered local MCP server extension.
 */
data class RegisteredMcpExtension(
    val kind: McpExtensionKind,
    val serverName: String,
    val enabled: Boolean,
    val serverStatus: McpServerStatus,
    val effectiveStatus: McpServerStatus,
    val tools: List<McpToolDescriptor>,
)

/**
 * Central Phase 1 registry and fail-closed dispatcher for built-in local MCP extensions
 * (`StubAndroidSshMcpServer` for cloud Linux SSH execution and `StubAndroidDeviceMcpServer`
 * for Accessibility/Shizuku device control).
 *
 * Security invariants:
 * - All high-risk MCP extensions are **disabled by default** (`enabled = false`, [McpServerStatus.DISABLED]).
 * - Disabled extensions reject all tool invocations immediately without delegating to the server.
 * - Even after explicit enablement, every tool invocation must pass [PermissionGate.requestApproval]
 *   for the tool's [McpToolDescriptor.requiredPermission] before delegation.
 */
class StubMcpExtensionRegistry(
    private val permissionGate: PermissionGate,
    initialExtensions: List<LocalMcpServerExtension> = listOf(
        StubAndroidSshMcpServer(),
        StubAndroidDeviceMcpServer(),
    ),
    private val defaultTimeoutMs: Long = 60_000L,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val requestIdGenerator: () -> String = { UUID.randomUUID().toString() },
) {
    private data class ExtensionEntry(
        val extension: LocalMcpServerExtension,
        var enabled: Boolean = false,
    )

    private val mutex = Mutex()
    private val entries = linkedMapOf<McpExtensionKind, ExtensionEntry>()

    private val _extensions = MutableStateFlow<List<RegisteredMcpExtension>>(emptyList())
    val extensions: StateFlow<List<RegisteredMcpExtension>> = _extensions.asStateFlow()

    init {
        initialExtensions.forEach { ext ->
            entries[ext.kind] = ExtensionEntry(extension = ext, enabled = false)
        }
        publishLocked()
    }

    /**
     * Registers or replaces a local MCP extension (for Phase 2 runtime implementations or tests).
     * Defaults to disabled unless [startDisabled] is explicitly overridden.
     */
    suspend fun registerExtension(
        extension: LocalMcpServerExtension,
        startDisabled: Boolean = true,
    ) {
        mutex.withLock {
            val previous = entries[extension.kind]
            if (previous != null && previous.enabled) {
                runCatching { previous.extension.stop() }
            }
            entries[extension.kind] = ExtensionEntry(
                extension = extension,
                enabled = !startDisabled,
            )
            publishLocked()
        }
    }

    fun isExtensionEnabled(kind: McpExtensionKind): Boolean =
        _extensions.value.firstOrNull { it.kind == kind }?.enabled == true

    fun getExtensionState(kind: McpExtensionKind): RegisteredMcpExtension? =
        _extensions.value.firstOrNull { it.kind == kind }

    suspend fun getExtension(kind: McpExtensionKind): LocalMcpServerExtension? =
        mutex.withLock { entries[kind]?.extension }

    /**
     * Returns descriptors for currently active tools, or all registered tools when [includeDisabled] is true.
     */
    fun listTools(includeDisabled: Boolean = false): List<McpToolDescriptor> =
        _extensions.value
            .filter { includeDisabled || it.enabled }
            .flatMap { it.tools }

    /**
     * Updates user-controlled enablement for [kind]. Disabling stops the server immediately.
     */
    suspend fun setExtensionEnabled(
        kind: McpExtensionKind,
        enabled: Boolean,
    ): Result<Unit> {
        val targetExtension: LocalMcpServerExtension
        mutex.withLock {
            val entry = entries[kind]
                ?: return Result.failure(IllegalArgumentException("No MCP extension registered for $kind"))
            if (entry.enabled == enabled) {
                publishLocked()
                return Result.success(Unit)
            }
            targetExtension = entry.extension
        }

        val lifecycleResult = if (enabled) {
            targetExtension.start()
        } else {
            targetExtension.stop()
        }

        if (lifecycleResult.isFailure) {
            return lifecycleResult
        }

        mutex.withLock {
            val entry = entries[kind]
                ?: return Result.failure(IllegalStateException("MCP extension $kind was unregistered"))
            entry.enabled = enabled
            publishLocked()
        }
        return Result.success(Unit)
    }

    /**
     * Requests explicit [PermissionGate] approval before enabling a high-risk MCP extension.
     */
    suspend fun requestEnableExtension(
        kind: McpExtensionKind,
        sourceTool: String = "mcp_extension_registry",
    ): Result<Boolean> {
        val snapshot = getExtensionState(kind)
            ?: return Result.failure(IllegalArgumentException("No MCP extension registered for $kind"))
        val requiredOp = when (kind) {
            McpExtensionKind.ANDROID_SSH -> HighRiskOperationType.REMOTE_SSH
            McpExtensionKind.ANDROID_DEVICE -> HighRiskOperationType.DEVICE_CONTROL
        }
        val decision = permissionGate.requestApproval(
            PermissionRequest(
                requestId = requestIdGenerator(),
                operationType = requiredOp,
                riskLevel = RiskLevel.CRITICAL,
                title = "Enable ${snapshot.serverName}",
                summary = "Allow enabling local MCP extension '${snapshot.serverName}' (${kind.name}).",
                targetResource = "mcp:${snapshot.serverName}",
                commandPreview = null,
                sourceTool = sourceTool,
                requestedAtEpochMs = clockMs(),
                timeoutMs = defaultTimeoutMs,
            ),
        )
        if (!decision.approved) {
            return Result.success(false)
        }
        return setExtensionEnabled(kind, true).map { true }
    }

    /**
     * Dispatches an MCP tool call through fail-closed registry enablement and [PermissionGate] approval.
     */
    suspend fun invokeTool(request: McpToolCallRequest): McpToolCallResult {
        val target = mutex.withLock {
            findToolOwnerLocked(request.toolName)
        } ?: return McpToolCallResult(
            success = false,
            errorMessage = "Unknown MCP tool '${request.toolName}'",
        )

        val (entry, descriptor) = target
        if (!entry.enabled) {
            return McpToolCallResult(
                success = false,
                errorMessage = "MCP extension '${entry.extension.serverName}' (${entry.extension.kind}) is disabled",
            )
        }

        val permissionRequest = buildPermissionRequest(
            extension = entry.extension,
            descriptor = descriptor,
            request = request,
        )
        val decision = permissionGate.requestApproval(permissionRequest)
        if (!decision.approved) {
            return McpToolCallResult(
                success = false,
                errorMessage = "Permission denied for '${descriptor.name}' (${decision.scope}): ${decision.reason ?: "Rejected"}",
            )
        }

        // Re-check enablement in case the extension was disabled while awaiting user approval.
        val stillEnabled = mutex.withLock {
            entries[entry.extension.kind]?.enabled == true
        }
        if (!stillEnabled) {
            return McpToolCallResult(
                success = false,
                errorMessage = "MCP extension '${entry.extension.serverName}' was disabled before execution",
            )
        }

        return entry.extension.invokeTool(request)
    }

    private fun findToolOwnerLocked(toolName: String): Pair<ExtensionEntry, McpToolDescriptor>? {
        entries.values.forEach { entry ->
            val descriptor = entry.extension.tools.firstOrNull { it.name == toolName }
            if (descriptor != null) {
                return entry to descriptor
            }
        }
        return null
    }

    private fun buildPermissionRequest(
        extension: LocalMcpServerExtension,
        descriptor: McpToolDescriptor,
        request: McpToolCallRequest,
    ): PermissionRequest {
        val argsObj = runCatching {
            StreamJsonCodec.json.parseToJsonElement(request.argumentsJson) as? JsonObject
        }.getOrNull()

        val (targetResource, commandPreview) = when (extension.kind) {
            McpExtensionKind.ANDROID_SSH -> {
                val profileId = argsObj?.get("profileId")?.jsonPrimitive?.contentOrNull.orEmpty()
                val remoteDir = argsObj?.get("remoteWorkingDir")?.jsonPrimitive?.contentOrNull.orEmpty()
                val command = argsObj?.get("command")?.jsonPrimitive?.contentOrNull
                val target = listOf(profileId, remoteDir)
                    .filter { it.isNotBlank() }
                    .joinToString(separator = ":")
                    .ifBlank { "ssh:${descriptor.name}" }
                target to command
            }

            McpExtensionKind.ANDROID_DEVICE -> {
                val action = argsObj?.get("action")?.jsonPrimitive?.contentOrNull.orEmpty()
                val command = argsObj?.get("command")?.jsonPrimitive?.contentOrNull
                val target = if (action.isNotBlank()) "device:$action" else "device:${descriptor.name}"
                target to (command ?: action.takeIf { it.isNotBlank() })
            }
        }

        return PermissionRequest(
            requestId = requestIdGenerator(),
            operationType = descriptor.requiredPermission,
            riskLevel = RiskLevel.CRITICAL,
            title = "Authorize ${extension.serverName} (${descriptor.name})",
            summary = "Execute high-risk MCP tool '${descriptor.name}' on ${extension.serverName}.",
            targetResource = targetResource,
            commandPreview = commandPreview,
            sourceTool = descriptor.name,
            requestedAtEpochMs = clockMs(),
            timeoutMs = defaultTimeoutMs,
        )
    }

    private fun publishLocked() {
        _extensions.value = entries.values.map { entry ->
            val underlyingStatus = entry.extension.status.value
            RegisteredMcpExtension(
                kind = entry.extension.kind,
                serverName = entry.extension.serverName,
                enabled = entry.enabled,
                serverStatus = underlyingStatus,
                effectiveStatus = if (entry.enabled) underlyingStatus else McpServerStatus.DISABLED,
                tools = entry.extension.tools,
            )
        }
    }
}
