package com.agymobile.contract

import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

/**
 * Phase 2-C incremental contracts for the compliant, rootless Android Device Control MCP Server.
 *
 * Strictly additive: must never modify any frozen Phase 1/2/M2/M3 contract file.
 */

enum class DeviceControlChannel {
    ACCESSIBILITY,
    SHIZUKU,
}

enum class DeviceActionKind {
    GET_UI_TREE,
    TAP,
    SWIPE,
    INPUT_TEXT,
    GLOBAL_ACTION,
    SCREENSHOT,
    LAUNCH_APP,
    GET_CONTEXT,
    TAP_TEXT,
    LONG_PRESS,
    DOUBLE_TAP,
    SCROLL_FIND,
    WAIT_FOR,
    CLIPBOARD_READ,
    CLIPBOARD_WRITE,
    LIST_APPS,
}

@Serializable
data class DeviceUiNode(
    val id: String,
    val text: String,
    val contentDescription: String,
    val className: String,
    val packageName: String,
    val viewIdResourceName: String,
    val boundsLeft: Int,
    val boundsTop: Int,
    val boundsRight: Int,
    val boundsBottom: Int,
    val clickable: Boolean,
    val editable: Boolean,
    val isPassword: Boolean,
    val childrenCount: Int = 0,
)

/**
 * Default high-sensitivity Android packages blocked from automated device control.
 */
val DEFAULT_BLOCKED_PACKAGES: Set<String> = setOf(
    "com.android.settings",
    "com.android.packageinstaller",
    "com.google.android.packageinstaller",
    "com.android.permissioncontroller",
    "com.google.android.permissioncontroller",
    "com.eg.android.AlipayGphone",
    "com.tencent.mm",
    "com.unionpay",
    "com.icbc",
    "com.chinamworld.main",
)

@Serializable
data class DeviceSafetyPolicy(
    val masterEnabled: Boolean = false,
    val allowShizuku: Boolean = false,
    val blockPasswordFields: Boolean = true,
    val requireConfirmHighRisk: Boolean = true,
    val maxActionsPerMinute: Int = 30,
    val blockedPackages: Set<String> = DEFAULT_BLOCKED_PACKAGES,
    val showHandOverlay: Boolean = true,
    val autoRegisterMcp: Boolean = true,
) {
    companion object {
        val DEFAULT_BLOCKED_PACKAGES: Set<String> = com.agymobile.contract.DEFAULT_BLOCKED_PACKAGES
    }
}

@Serializable
data class DeviceAuditEntry(
    val id: String,
    val timestampMs: Long,
    val action: DeviceActionKind,
    val channel: DeviceControlChannel,
    val targetSummary: String,
    val targetPackage: String,
    val allowed: Boolean,
    val resultSummary: String,
)

@Serializable
data class DeviceControlStatus(
    val masterEnabled: Boolean,
    val accessibilityConnected: Boolean,
    val shizukuAvailable: Boolean,
    val shizukuAuthorized: Boolean,
    val mcpServerRunning: Boolean,
    val mcpEndpointUrl: String? = null,
    val emergencyStopped: Boolean = false,
    val recentAuditCount: Int = 0,
    val registeredInAgyCli: Boolean = false,
    val registeredToolCount: Int = 15,
)

@Serializable
data class DeviceActionRequest(
    val action: DeviceActionKind,
    val channel: DeviceControlChannel = DeviceControlChannel.ACCESSIBILITY,
    val targetPackage: String = "",
    val targetSummary: String = "",
    val x: Int? = null,
    val y: Int? = null,
    val endX: Int? = null,
    val endY: Int? = null,
    val durationMs: Long = 300L,
    val text: String? = null,
    val globalActionName: String? = null,
    val isPasswordTarget: Boolean = false,
    val queryText: String? = null,
    val viewId: String? = null,
    val maxScrolls: Int = 5,
    val timeoutMs: Long = 5_000L,
    val direction: String = "DOWN",
    val clipboardMode: String = "READ",
)

@Serializable
data class DeviceActionResult(
    val success: Boolean,
    val message: String,
    val payloadJson: String? = null,
)

/**
 * Primary controller contract for managing device automation safety policy, emergency stop,
 * audit logs, loopback MCP HTTP server lifecycle, and guarded device action execution.
 */
interface DeviceControlController {
    val statusFlow: StateFlow<DeviceControlStatus>
    val policyFlow: StateFlow<DeviceSafetyPolicy>
    val auditLogsFlow: StateFlow<List<DeviceAuditEntry>>

    fun updatePolicy(transform: (DeviceSafetyPolicy) -> DeviceSafetyPolicy)
    fun triggerEmergencyStop()
    fun clearEmergencyStop()
    fun clearAuditLogs()
    fun startMcpServer(): Result<String>
    fun stopMcpServer()
    fun executeAction(request: DeviceActionRequest): DeviceActionResult
}
