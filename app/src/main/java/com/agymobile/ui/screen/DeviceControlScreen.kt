package com.agymobile.ui.screen

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.agymobile.R
import com.agymobile.ui.components.AgyIcons
import com.agymobile.ui.components.DeviceCapabilityMatrixCard
import com.agymobile.ui.components.DeviceCapabilityMatrixUiState
import com.agymobile.ui.components.SectionStatusPill
import com.agymobile.ui.theme.AgyMonoBodyStyle
import com.agymobile.ui.theme.AgyMonoCaptionStyle
import com.agymobile.ui.theme.AgyTheme

/**
 * Lightweight UI state for the Phase 2-C Device Control (MCP) console, designed for direct
 * mapping from `DeviceControlContracts` during total assembly.
 */
data class DeviceControlUiState(
    val masterEnabled: Boolean = false,
    val allowShizuku: Boolean = false,
    val blockPasswordFields: Boolean = true,
    val requireConfirmHighRisk: Boolean = true,
    val maxActionsPerMinute: Int = 30,
    val blockedPackages: List<String> = emptyList(),
    val accessibilityConnected: Boolean = false,
    val shizukuAvailable: Boolean = false,
    val shizukuAuthorized: Boolean = false,
    val mcpServerRunning: Boolean = false,
    val mcpEndpointUrl: String? = null,
    val emergencyStopped: Boolean = false,
    val showHandOverlay: Boolean = true,
    val autoRegisterMcp: Boolean = true,
    val registeredInAgyCli: Boolean = false,
    val registeredToolCount: Int = 15,
    val mcpSyncSummary: String = "",
    val lastSelfTestResult: String = "",
)

/**
 * Lightweight UI audit record rendered in the Device Control operation audit list.
 */
data class DeviceAuditUiItem(
    val id: String,
    val timeText: String,
    val actionLabel: String,
    val channelLabel: String,
    val targetPackage: String,
    val targetSummary: String,
    val allowed: Boolean,
    val resultSummary: String,
)

const val MAX_ANDROID_PACKAGE_NAME_LENGTH = 128
const val DEFAULT_MAX_ACTIONS_PER_MINUTE = 30

val DEVICE_ACTION_RATE_PRESETS: List<Int> = listOf(10, 20, 30, 60)

enum class PackageNameValidationError {
    EMPTY,
    TOO_LONG,
    MISSING_DOT,
    INVALID_SEGMENT,
    DUPLICATE,
}

data class PackageNameValidationResult(
    val isValid: Boolean,
    val error: PackageNameValidationError? = null,
    val normalizedPackage: String = "",
)

/**
 * Top-bar status badge states for Device Control.
 */
enum class DeviceControlStatusBadge {
    READY,
    EMERGENCY_STOPPED,
    AWAITING_CHANNEL,
    DISABLED,
}

/**
 * Shizuku elevation channel availability & authorization states.
 */
enum class ShizukuStatusBadge {
    AUTHORIZED,
    UNAUTHORIZED,
    NOT_INSTALLED,
}

/**
 * Validates an Android application package name (reverse-domain format such as `com.example.app`)
 * using pure ASCII checks (ICU4C-safe, zero regex pitfalls) and optional duplicate detection.
 */
fun validateAndroidPackageName(
    raw: String,
    existingPackages: Collection<String> = emptyList(),
): PackageNameValidationResult {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) {
        return PackageNameValidationResult(
            isValid = false,
            error = PackageNameValidationError.EMPTY,
        )
    }
    if (trimmed.length > MAX_ANDROID_PACKAGE_NAME_LENGTH) {
        return PackageNameValidationResult(
            isValid = false,
            error = PackageNameValidationError.TOO_LONG,
        )
    }
    if (!trimmed.contains('.')) {
        return PackageNameValidationResult(
            isValid = false,
            error = PackageNameValidationError.MISSING_DOT,
        )
    }

    val segments = trimmed.split('.')
    if (segments.size < 2) {
        return PackageNameValidationResult(
            isValid = false,
            error = PackageNameValidationError.MISSING_DOT,
        )
    }

    for (segment in segments) {
        if (segment.isEmpty()) {
            return PackageNameValidationResult(
                isValid = false,
                error = PackageNameValidationError.INVALID_SEGMENT,
            )
        }
        val first = segment[0]
        val startsWithAsciiLetter = (first in 'a'..'z') || (first in 'A'..'Z')
        if (!startsWithAsciiLetter) {
            return PackageNameValidationResult(
                isValid = false,
                error = PackageNameValidationError.INVALID_SEGMENT,
            )
        }
        val allAllowed = segment.all { ch ->
            (ch in 'a'..'z') || (ch in 'A'..'Z') || (ch in '0'..'9') || ch == '_'
        }
        if (!allAllowed) {
            return PackageNameValidationResult(
                isValid = false,
                error = PackageNameValidationError.INVALID_SEGMENT,
            )
        }
    }

    val isDuplicate = existingPackages.any { existing ->
        existing.trim().equals(trimmed, ignoreCase = true)
    }
    if (isDuplicate) {
        return PackageNameValidationResult(
            isValid = false,
            error = PackageNameValidationError.DUPLICATE,
        )
    }

    return PackageNameValidationResult(
        isValid = true,
        error = null,
        normalizedPackage = trimmed,
    )
}

/**
 * Normalizes any raw actions-per-minute value to one of [DEVICE_ACTION_RATE_PRESETS] (`10 / 20 / 30 / 60`).
 * Non-positive values fall back to [DEFAULT_MAX_ACTIONS_PER_MINUTE] (`30`); ties break toward the
 * lower (safer) preset.
 */
fun normalizeMaxActionsPerMinute(raw: Int): Int {
    if (raw <= 0) return DEFAULT_MAX_ACTIONS_PER_MINUTE
    var best = DEVICE_ACTION_RATE_PRESETS.first()
    var bestDistance = kotlin.math.abs(raw - best)
    for (preset in DEVICE_ACTION_RATE_PRESETS) {
        val distance = kotlin.math.abs(raw - preset)
        if (distance < bestDistance) {
            best = preset
            bestDistance = distance
        }
    }
    return best
}

/**
 * Computes the top-bar status capsule from [DeviceControlUiState].
 * Emergency stop takes highest precedence so locked state is always unmistakable.
 */
fun resolveDeviceControlStatusBadge(state: DeviceControlUiState): DeviceControlStatusBadge {
    if (state.emergencyStopped) return DeviceControlStatusBadge.EMERGENCY_STOPPED
    if (!state.masterEnabled) return DeviceControlStatusBadge.DISABLED
    val hasActiveChannel = state.accessibilityConnected ||
        (state.allowShizuku && state.shizukuAvailable && state.shizukuAuthorized)
    return if (hasActiveChannel) {
        DeviceControlStatusBadge.READY
    } else {
        DeviceControlStatusBadge.AWAITING_CHANNEL
    }
}

/**
 * Classifies Shizuku channel state into Authorized / Unauthorized / Not Installed.
 */
fun resolveShizukuStatusBadge(
    available: Boolean,
    authorized: Boolean,
): ShizukuStatusBadge = when {
    !available -> ShizukuStatusBadge.NOT_INSTALLED
    authorized -> ShizukuStatusBadge.AUTHORIZED
    else -> ShizukuStatusBadge.UNAUTHORIZED
}

const val DEFAULT_DEVICE_MCP_TOOL_COUNT = 15

/**
 * Mount status badge for the `libagy.so` CLI MCP registration card.
 */
enum class McpMountStatusBadge {
    MOUNTED,
    UNMOUNTED,
}

/**
 * Capability groupings for the 15-tool Device Control MCP overview wall.
 */
enum class DeviceToolGroup {
    PERCEPTION,
    GESTURE,
    APP_AND_CLIPBOARD,
}

/**
 * Descriptor for a single Device Control MCP tool chip in the overview wall.
 */
data class DeviceMcpToolChipItem(
    val toolId: String,
    val group: DeviceToolGroup,
    @StringRes val labelRes: Int,
)

val DEVICE_MCP_TOOL_CATALOG: List<DeviceMcpToolChipItem> = listOf(
    // Screen & Perception (5)
    DeviceMcpToolChipItem("device_get_screen_context", DeviceToolGroup.PERCEPTION, R.string.s1_tool_get_screen_context),
    DeviceMcpToolChipItem("device_get_ui_tree", DeviceToolGroup.PERCEPTION, R.string.s1_tool_get_ui_tree),
    DeviceMcpToolChipItem("device_screenshot", DeviceToolGroup.PERCEPTION, R.string.s1_tool_screenshot),
    DeviceMcpToolChipItem("device_find_nodes", DeviceToolGroup.PERCEPTION, R.string.s1_tool_find_nodes),
    DeviceMcpToolChipItem("device_wait_for_node", DeviceToolGroup.PERCEPTION, R.string.s1_tool_wait_for_node),
    // Gestures & Input (6)
    DeviceMcpToolChipItem("device_tap", DeviceToolGroup.GESTURE, R.string.s1_tool_tap),
    DeviceMcpToolChipItem("device_long_press", DeviceToolGroup.GESTURE, R.string.s1_tool_long_press),
    DeviceMcpToolChipItem("device_swipe", DeviceToolGroup.GESTURE, R.string.s1_tool_swipe),
    DeviceMcpToolChipItem("device_scroll", DeviceToolGroup.GESTURE, R.string.s1_tool_scroll),
    DeviceMcpToolChipItem("device_input_text", DeviceToolGroup.GESTURE, R.string.s1_tool_input_text),
    DeviceMcpToolChipItem("device_global_action", DeviceToolGroup.GESTURE, R.string.s1_tool_global_action),
    // Apps & Clipboard (4)
    DeviceMcpToolChipItem("device_launch_app", DeviceToolGroup.APP_AND_CLIPBOARD, R.string.s1_tool_launch_app),
    DeviceMcpToolChipItem("device_list_apps", DeviceToolGroup.APP_AND_CLIPBOARD, R.string.s1_tool_list_apps),
    DeviceMcpToolChipItem("device_get_clipboard", DeviceToolGroup.APP_AND_CLIPBOARD, R.string.s1_tool_get_clipboard),
    DeviceMcpToolChipItem("device_set_clipboard", DeviceToolGroup.APP_AND_CLIPBOARD, R.string.s1_tool_set_clipboard),
)

/**
 * Maps [registeredInAgyCli] to [McpMountStatusBadge].
 */
fun resolveMcpMountStatusBadge(registeredInAgyCli: Boolean): McpMountStatusBadge =
    if (registeredInAgyCli) McpMountStatusBadge.MOUNTED else McpMountStatusBadge.UNMOUNTED

/**
 * Computes [McpMountStatusBadge] from [DeviceControlUiState].
 */
fun resolveMcpMountStatusBadge(state: DeviceControlUiState): McpMountStatusBadge =
    resolveMcpMountStatusBadge(state.registeredInAgyCli)

/**
 * Returns a positive registered tool count for UI display, falling back to [DEFAULT_DEVICE_MCP_TOOL_COUNT].
 */
fun resolveDisplayRegisteredToolCount(registeredToolCount: Int): Int =
    if (registeredToolCount > 0) registeredToolCount else DEFAULT_DEVICE_MCP_TOOL_COUNT

/**
 * Groups [catalog] items by [DeviceToolGroup] in canonical enum order.
 */
fun groupedDeviceMcpTools(
    catalog: List<DeviceMcpToolChipItem> = DEVICE_MCP_TOOL_CATALOG,
): Map<DeviceToolGroup, List<DeviceMcpToolChipItem>> {
    val grouped = LinkedHashMap<DeviceToolGroup, MutableList<DeviceMcpToolChipItem>>()
    for (group in DeviceToolGroup.entries) {
        grouped[group] = mutableListOf()
    }
    for (item in catalog) {
        grouped.getValue(item.group).add(item)
    }
    return grouped
}

/**
 * Maps a [DeviceToolGroup] to its localized section title string resource.
 */
@StringRes
fun resolveDeviceToolGroupTitleRes(group: DeviceToolGroup): Int = when (group) {
    DeviceToolGroup.PERCEPTION -> R.string.s1_tools_group_perception
    DeviceToolGroup.GESTURE -> R.string.s1_tools_group_gesture
    DeviceToolGroup.APP_AND_CLIPBOARD -> R.string.s1_tools_group_app_clipboard
}

/**
 * Maps an [McpMountStatusBadge] to its localized badge label string resource.
 */
@StringRes
fun resolveMcpMountStatusLabelRes(badge: McpMountStatusBadge): Int = when (badge) {
    McpMountStatusBadge.MOUNTED -> R.string.s1_mcp_badge_registered
    McpMountStatusBadge.UNMOUNTED -> R.string.s1_mcp_badge_unregistered
}

/**
 * Device Control (MCP) console aligned with `docs/DESIGN.md`
 * (Precision Zinc/Slate + Mineral Teal + Crimson Kill Switch, zero pure `#000000`, 100% localized).
 *
 * [auditLogs] are presented in reverse order (newest first).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DeviceControlScreen(
    state: DeviceControlUiState,
    auditLogs: List<DeviceAuditUiItem>,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onToggleMasterEnabled: (Boolean) -> Unit = {},
    onTriggerEmergencyStop: () -> Unit = {},
    onClearEmergencyStop: () -> Unit = {},
    onOpenAccessibilitySettings: () -> Unit = {},
    onToggleShizuku: (Boolean) -> Unit = {},
    onOpenShizukuGuide: () -> Unit = {},
    onToggleMcpServer: (Boolean) -> Unit = {},
    onToggleBlockPasswordFields: (Boolean) -> Unit = {},
    onToggleRequireConfirmHighRisk: (Boolean) -> Unit = {},
    onSelectMaxActionsPerMinute: (Int) -> Unit = {},
    onAddBlockedPackage: (String) -> Unit = {},
    onRemoveBlockedPackage: (String) -> Unit = {},
    onClearAuditLogs: () -> Unit = {},
    onToggleHandOverlay: (Boolean) -> Unit = {},
    onToggleAutoRegisterMcp: (Boolean) -> Unit = {},
    onSyncMcpToEngine: () -> Unit = {},
    onRunDeviceSelfTest: () -> Unit = {},
    capabilityMatrixState: DeviceCapabilityMatrixUiState = DeviceCapabilityMatrixUiState(),
    onToggleScreenControl: (Boolean) -> Unit = {},
    onToggleNotifications: (Boolean) -> Unit = {},
    onOpenNotificationListenerSettings: () -> Unit = {},
    onToggleSystemControl: (Boolean) -> Unit = {},
    onToggleAppsAndClipboard: (Boolean) -> Unit = {},
    onToggleShizukuShell: (Boolean) -> Unit = {},
) {
    val semantic = AgyTheme.semanticColors
    val statusBadge = remember(state) { resolveDeviceControlStatusBadge(state) }
    val normalizedRate = remember(state.maxActionsPerMinute) {
        normalizeMaxActionsPerMinute(state.maxActionsPerMinute)
    }
    val orderedAuditLogs = remember(auditLogs) { auditLogs.asReversed() }

    var packageInput by remember { mutableStateOf("") }
    var packageError by remember { mutableStateOf<PackageNameValidationError?>(null) }
    var showClearAuditConfirm by remember { mutableStateOf(false) }

    val submitPackageInput = {
        val validation = validateAndroidPackageName(packageInput, state.blockedPackages)
        if (validation.isValid) {
            onAddBlockedPackage(validation.normalizedPackage)
            packageInput = ""
            packageError = null
        } else {
            packageError = validation.error
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        // 1. Top Header Bar: Back + Title + Real-time Status Capsule
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.size(44.dp),
                    ) {
                        Icon(
                            imageVector = AgyIcons.ArrowBack,
                            contentDescription = stringResource(R.string.p2c_back),
                            modifier = Modifier.size(20.dp),
                        )
                    }

                    Text(
                        text = stringResource(R.string.p2c_title),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )

                    DeviceControlHeaderStatusCapsule(badge = statusBadge)
                }
                HorizontalDivider(color = semantic.subtleDivider)
            }
        }

        // Scrollable single-column console body
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 2. Master Switch & One-Tap Kill Switch Card
            item(key = "master_kill_switch_card") {
                MasterKillSwitchCard(
                    state = state,
                    onToggleMasterEnabled = onToggleMasterEnabled,
                    onTriggerEmergencyStop = onTriggerEmergencyStop,
                    onClearEmergencyStop = onClearEmergencyStop,
                )
            }

            // 2.05 S2 Granular 5-Category Capability Matrix Card
            item(key = "device_capability_matrix_card") {
                DeviceCapabilityMatrixCard(
                    state = capabilityMatrixState,
                    masterEnabled = state.masterEnabled,
                    onToggleScreenControl = onToggleScreenControl,
                    onToggleNotifications = onToggleNotifications,
                    onOpenNotificationListenerSettings = onOpenNotificationListenerSettings,
                    onToggleSystemControl = onToggleSystemControl,
                    onToggleAppsAndClipboard = onToggleAppsAndClipboard,
                    onToggleShizukuShell = onToggleShizukuShell,
                    onOpenShizukuGuide = onOpenShizukuGuide,
                )
            }

            // 2.1 Engine MCP Auto-Mount & Self-Test Card
            item(key = "engine_mcp_mount_card") {
                EngineMcpMountAndSelfTestCard(
                    state = state,
                    onToggleAutoRegisterMcp = onToggleAutoRegisterMcp,
                    onSyncMcpToEngine = onSyncMcpToEngine,
                    onRunDeviceSelfTest = onRunDeviceSelfTest,
                )
            }

            // 2.2 dev hand On-Screen Touch Indicator Card
            item(key = "hand_overlay_card") {
                HandOverlayControlCard(
                    showHandOverlay = state.showHandOverlay,
                    onToggleHandOverlay = onToggleHandOverlay,
                )
            }

            // 3. Dual Channel & Loopback MCP Status Card
            item(key = "channels_mcp_card") {
                ChannelsAndMcpCard(
                    state = state,
                    onOpenAccessibilitySettings = onOpenAccessibilitySettings,
                    onToggleShizuku = onToggleShizuku,
                    onOpenShizukuGuide = onOpenShizukuGuide,
                    onToggleMcpServer = onToggleMcpServer,
                )
            }

            // 3.1 15 Device Control MCP Tools Overview Wall
            item(key = "device_mcp_tools_wall_card") {
                DeviceMcpToolsOverviewCard(
                    registeredInAgyCli = state.registeredInAgyCli,
                )
            }

            // 4. Safety Guardrails Configuration Card
            item(key = "safety_guardrails_card") {
                SafetyGuardrailsCard(
                    state = state,
                    normalizedRate = normalizedRate,
                    packageInput = packageInput,
                    packageError = packageError,
                    onPackageInputChange = {
                        packageInput = it
                        if (packageError != null) packageError = null
                    },
                    onSubmitPackage = submitPackageInput,
                    onToggleBlockPasswordFields = onToggleBlockPasswordFields,
                    onToggleRequireConfirmHighRisk = onToggleRequireConfirmHighRisk,
                    onSelectMaxActionsPerMinute = onSelectMaxActionsPerMinute,
                    onRemoveBlockedPackage = onRemoveBlockedPackage,
                )
            }

            // 5. Operation Audit Log Section Header
            item(key = "audit_log_header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.p2c_audit_title, orderedAuditLogs.size),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = { showClearAuditConfirm = true },
                        enabled = orderedAuditLogs.isNotEmpty(),
                        modifier = Modifier.defaultMinSize(minHeight = 44.dp),
                    ) {
                        Icon(
                            imageVector = AgyIcons.Trash,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = stringResource(R.string.p2c_audit_clear),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }

            if (orderedAuditLogs.isEmpty()) {
                item(key = "audit_log_empty") {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.p2c_audit_empty_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = stringResource(R.string.p2c_audit_empty_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            } else {
                items(
                    items = orderedAuditLogs,
                    key = { item -> item.id },
                ) { auditItem ->
                    DeviceAuditLogCard(item = auditItem)
                }
            }

            item(key = "bottom_spacer") {
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }

    if (showClearAuditConfirm) {
        AlertDialog(
            onDismissRequest = { showClearAuditConfirm = false },
            title = {
                Text(
                    text = stringResource(R.string.p2c_audit_clear_dialog_title),
                    style = MaterialTheme.typography.titleMedium,
                )
            },
            text = {
                Text(
                    text = stringResource(R.string.p2c_audit_clear_dialog_message),
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showClearAuditConfirm = false
                        onClearAuditLogs()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) {
                    Text(stringResource(R.string.p2c_audit_confirm_clear))
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearAuditConfirm = false }) {
                    Text(stringResource(R.string.p2c_audit_cancel))
                }
            },
        )
    }
}

@Composable
private fun DeviceControlHeaderStatusCapsule(
    badge: DeviceControlStatusBadge,
    modifier: Modifier = Modifier,
) {
    val semantic = AgyTheme.semanticColors
    val (labelRes, containerColor, contentColor) = when (badge) {
        DeviceControlStatusBadge.READY -> Triple(
            R.string.p2c_status_ready,
            semantic.cacheHitGoodContainer,
            semantic.cacheHitGoodText,
        )
        DeviceControlStatusBadge.EMERGENCY_STOPPED -> Triple(
            R.string.p2c_status_emergency_stopped,
            semantic.dangerContainer,
            semantic.dangerText,
        )
        DeviceControlStatusBadge.AWAITING_CHANNEL -> Triple(
            R.string.p2c_status_awaiting_channel,
            semantic.warningContainer,
            semantic.warningText,
        )
        DeviceControlStatusBadge.DISABLED -> Triple(
            R.string.p2c_status_disabled,
            MaterialTheme.colorScheme.surfaceContainerHigh,
            MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(999.dp),
        color = containerColor,
        border = BorderStroke(1.dp, contentColor.copy(alpha = 0.3f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(contentColor),
            )
            Text(
                text = stringResource(labelRes),
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = contentColor,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

@Composable
private fun MasterKillSwitchCard(
    state: DeviceControlUiState,
    onToggleMasterEnabled: (Boolean) -> Unit,
    onTriggerEmergencyStop: () -> Unit,
    onClearEmergencyStop: () -> Unit,
) {
    val semantic = AgyTheme.semanticColors
    val borderColor = when {
        state.emergencyStopped -> semantic.dangerText.copy(alpha = 0.6f)
        state.masterEnabled -> MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
        else -> MaterialTheme.colorScheme.outlineVariant
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val masterToggleCd = stringResource(R.string.p2c_master_toggle_cd)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = AgyIcons.ShieldAlert,
                    contentDescription = null,
                    tint = if (state.emergencyStopped) {
                        semantic.dangerText
                    } else if (state.masterEnabled) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.size(22.dp),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.p2c_master_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.p2c_master_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = state.masterEnabled && !state.emergencyStopped,
                    onCheckedChange = onToggleMasterEnabled,
                    enabled = !state.emergencyStopped,
                    modifier = Modifier.semantics { contentDescription = masterToggleCd },
                )
            }

            // Safety disclaimer or latched emergency stop notice
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = if (state.emergencyStopped) {
                    semantic.dangerContainer
                } else {
                    semantic.warningContainer
                },
                border = BorderStroke(
                    1.dp,
                    (if (state.emergencyStopped) semantic.dangerText else semantic.warningText)
                        .copy(alpha = 0.35f),
                ),
            ) {
                Text(
                    text = if (state.emergencyStopped) {
                        stringResource(R.string.p2c_emergency_active_note)
                    } else {
                        stringResource(R.string.p2c_safety_notice)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (state.emergencyStopped) semantic.dangerText else semantic.warningText,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                )
            }

            // Prominent One-Tap Kill Switch / Clear Emergency Stop CTA
            if (!state.emergencyStopped) {
                Button(
                    onClick = onTriggerEmergencyStop,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) {
                    Icon(
                        imageVector = AgyIcons.StopSquare,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.p2c_kill_switch_trigger),
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    )
                }
            } else {
                OutlinedButton(
                    onClick = onClearEmergencyStop,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, semantic.warningText.copy(alpha = 0.65f)),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = semantic.warningContainer,
                        contentColor = semantic.warningText,
                    ),
                ) {
                    Icon(
                        imageVector = AgyIcons.Undo,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.p2c_kill_switch_clear),
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    )
                }
            }
        }
    }
}

@Composable
private fun ChannelsAndMcpCard(
    state: DeviceControlUiState,
    onOpenAccessibilitySettings: () -> Unit,
    onToggleShizuku: (Boolean) -> Unit,
    onOpenShizukuGuide: () -> Unit,
    onToggleMcpServer: (Boolean) -> Unit,
) {
    val semantic = AgyTheme.semanticColors
    val shizukuStatus = remember(state.shizukuAvailable, state.shizukuAuthorized) {
        resolveShizukuStatusBadge(
            available = state.shizukuAvailable,
            authorized = state.shizukuAuthorized,
        )
    }

    SectionCardContainer(
        icon = AgyIcons.Smartphone,
        title = stringResource(R.string.p2c_channels_title),
    ) {
        // 1. Accessibility Service Row
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.p2c_accessibility_title),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    modifier = Modifier.weight(1f),
                )
                SectionStatusPill(
                    text = if (state.accessibilityConnected) {
                        stringResource(R.string.p2c_accessibility_connected)
                    } else {
                        stringResource(R.string.p2c_accessibility_disconnected)
                    },
                    containerColor = if (state.accessibilityConnected) {
                        semantic.cacheHitGoodContainer
                    } else {
                        semantic.warningContainer
                    },
                    contentColor = if (state.accessibilityConnected) {
                        semantic.cacheHitGoodText
                    } else {
                        semantic.warningText
                    },
                )
            }
            Text(
                text = stringResource(R.string.p2c_accessibility_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(
                onClick = onOpenAccessibilitySettings,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 44.dp),
            ) {
                Icon(
                    imageVector = AgyIcons.Settings,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.p2c_accessibility_open_settings),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }

        HorizontalDivider(color = semantic.subtleDivider)

        // 2. Shizuku Privileged Channel (Optional)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val shizukuToggleCd = stringResource(R.string.p2c_shizuku_toggle_cd)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.p2c_shizuku_title),
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        val (pillRes, pillBg, pillFg) = when (shizukuStatus) {
                            ShizukuStatusBadge.AUTHORIZED -> Triple(
                                R.string.p2c_shizuku_authorized,
                                semantic.cacheHitGoodContainer,
                                semantic.cacheHitGoodText,
                            )
                            ShizukuStatusBadge.UNAUTHORIZED -> Triple(
                                R.string.p2c_shizuku_unauthorized,
                                semantic.warningContainer,
                                semantic.warningText,
                            )
                            ShizukuStatusBadge.NOT_INSTALLED -> Triple(
                                R.string.p2c_shizuku_not_installed,
                                MaterialTheme.colorScheme.surfaceContainerHigh,
                                MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        SectionStatusPill(
                            text = stringResource(pillRes),
                            containerColor = pillBg,
                            contentColor = pillFg,
                        )
                    }
                    Text(
                        text = stringResource(R.string.p2c_shizuku_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Switch(
                    checked = state.allowShizuku,
                    onCheckedChange = onToggleShizuku,
                    enabled = state.shizukuAvailable && !state.emergencyStopped,
                    modifier = Modifier.semantics { contentDescription = shizukuToggleCd },
                )
            }

            OutlinedButton(
                onClick = onOpenShizukuGuide,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 44.dp),
            ) {
                Icon(
                    imageVector = AgyIcons.OpenInBrowser,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.p2c_shizuku_guide),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }

        HorizontalDivider(color = semantic.subtleDivider)

        // 3. Local Loopback MCP Service Row
        val mcpToggleCd = stringResource(R.string.p2c_mcp_toggle_cd)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = stringResource(R.string.p2c_mcp_title),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    SectionStatusPill(
                        text = if (state.mcpServerRunning) {
                            stringResource(R.string.p2c_mcp_running)
                        } else {
                            stringResource(R.string.p2c_mcp_stopped)
                        },
                        containerColor = if (state.mcpServerRunning) {
                            semantic.cacheHitGoodContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        contentColor = if (state.mcpServerRunning) {
                            semantic.cacheHitGoodText
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }

                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = semantic.codeSurface,
                    border = BorderStroke(1.dp, semantic.codeBorder),
                ) {
                    Text(
                        text = state.mcpEndpointUrl?.trim()?.takeIf { it.isNotEmpty() }
                            ?: stringResource(R.string.p2c_mcp_endpoint_placeholder),
                        style = AgyMonoBodyStyle,
                        color = semantic.codeText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }

            Switch(
                checked = state.mcpServerRunning,
                onCheckedChange = onToggleMcpServer,
                enabled = !state.emergencyStopped,
                modifier = Modifier.semantics { contentDescription = mcpToggleCd },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SafetyGuardrailsCard(
    state: DeviceControlUiState,
    normalizedRate: Int,
    packageInput: String,
    packageError: PackageNameValidationError?,
    onPackageInputChange: (String) -> Unit,
    onSubmitPackage: () -> Unit,
    onToggleBlockPasswordFields: (Boolean) -> Unit,
    onToggleRequireConfirmHighRisk: (Boolean) -> Unit,
    onSelectMaxActionsPerMinute: (Int) -> Unit,
    onRemoveBlockedPackage: (String) -> Unit,
) {
    val semantic = AgyTheme.semanticColors
    val passwordCd = stringResource(R.string.p2c_guard_password_cd)
    val highRiskCd = stringResource(R.string.p2c_guard_high_risk_cd)

    SectionCardContainer(
        icon = AgyIcons.Sliders,
        title = stringResource(R.string.p2c_guardrails_title),
    ) {
        // Password field auto-input protection
        GuardrailToggleRow(
            title = stringResource(R.string.p2c_guard_password_title),
            description = stringResource(R.string.p2c_guard_password_desc),
            checked = state.blockPasswordFields,
            toggleContentDescription = passwordCd,
            onCheckedChange = onToggleBlockPasswordFields,
        )

        HorizontalDivider(color = semantic.subtleDivider)

        // High-risk confirmation switch
        GuardrailToggleRow(
            title = stringResource(R.string.p2c_guard_high_risk_title),
            description = stringResource(R.string.p2c_guard_high_risk_desc),
            checked = state.requireConfirmHighRisk,
            toggleContentDescription = highRiskCd,
            onCheckedChange = onToggleRequireConfirmHighRisk,
        )

        HorizontalDivider(color = semantic.subtleDivider)

        // Actions-per-minute rate limit chips (10 / 20 / 30 / 60)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.p2c_rate_limit_title),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                )
                Text(
                    text = stringResource(R.string.p2c_rate_limit_value, normalizedRate),
                    style = AgyMonoBodyStyle.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (preset in DEVICE_ACTION_RATE_PRESETS) {
                    val selected = normalizedRate == preset
                    FilterChip(
                        selected = selected,
                        onClick = { onSelectMaxActionsPerMinute(preset) },
                        label = {
                            Text(
                                text = preset.toString(),
                                style = AgyMonoBodyStyle.copy(fontWeight = FontWeight.SemiBold),
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ),
                        modifier = Modifier.defaultMinSize(minWidth = 56.dp, minHeight = 44.dp),
                    )
                }
            }
        }

        HorizontalDivider(color = semantic.subtleDivider)

        // Sensitive app package blacklist
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.p2c_blacklist_title),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            )
            Text(
                text = stringResource(R.string.p2c_blacklist_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = packageInput,
                    onValueChange = onPackageInputChange,
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    textStyle = AgyMonoBodyStyle,
                    label = { Text(stringResource(R.string.p2c_blacklist_input_label)) },
                    placeholder = {
                        Text(
                            text = stringResource(R.string.p2c_blacklist_input_hint),
                            style = AgyMonoCaptionStyle,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    isError = packageError != null,
                    supportingText = if (packageError != null) {
                        {
                            Text(
                                text = packageValidationErrorMessage(packageError),
                                color = semantic.dangerText,
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    } else {
                        null
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { onSubmitPackage() }),
                )

                Button(
                    onClick = onSubmitPackage,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                    modifier = Modifier
                        .padding(top = 6.dp)
                        .defaultMinSize(minHeight = 48.dp),
                ) {
                    Icon(
                        imageVector = AgyIcons.Plus,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = stringResource(R.string.p2c_blacklist_add),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }

            if (state.blockedPackages.isEmpty()) {
                Text(
                    text = stringResource(R.string.p2c_blacklist_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for (pkg in state.blockedPackages) {
                        val removeCd = stringResource(R.string.p2c_blacklist_remove_cd, pkg)
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        ) {
                            Row(
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 44.dp)
                                    .clickable(role = Role.Button) { onRemoveBlockedPackage(pkg) }
                                    .semantics { contentDescription = removeCd }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = pkg,
                                    style = AgyMonoCaptionStyle,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Icon(
                                    imageVector = AgyIcons.Trash,
                                    contentDescription = null,
                                    tint = semantic.dangerText,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GuardrailToggleRow(
    title: String,
    description: String,
    checked: Boolean,
    toggleContentDescription: String,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.semantics { contentDescription = toggleContentDescription },
        )
    }
}

@Composable
private fun DeviceAuditLogCard(
    item: DeviceAuditUiItem,
) {
    val semantic = AgyTheme.semanticColors
    val borderColor = if (item.allowed) {
        MaterialTheme.colorScheme.outlineVariant
    } else {
        semantic.dangerText.copy(alpha = 0.4f)
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = item.timeText,
                    style = AgyMonoCaptionStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
                SectionStatusPill(
                    text = item.channelLabel,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.weight(1f))
                SectionStatusPill(
                    text = if (item.allowed) {
                        stringResource(R.string.p2c_audit_allowed)
                    } else {
                        stringResource(R.string.p2c_audit_blocked)
                    },
                    containerColor = if (item.allowed) {
                        semantic.cacheHitGoodContainer
                    } else {
                        semantic.dangerContainer
                    },
                    contentColor = if (item.allowed) {
                        semantic.cacheHitGoodText
                    } else {
                        semantic.dangerText
                    },
                )
            }

            Text(
                text = item.actionLabel,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            if (item.targetPackage.isNotBlank()) {
                Text(
                    text = item.targetPackage,
                    style = AgyMonoCaptionStyle,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (item.targetSummary.isNotBlank()) {
                Text(
                    text = item.targetSummary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (item.resultSummary.isNotBlank()) {
                Text(
                    text = item.resultSummary,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (item.allowed) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        semantic.dangerText
                    },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun SectionCardContainer(
    icon: ImageVector,
    title: String,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            content()
        }
    }
}

@Composable
private fun packageValidationErrorMessage(error: PackageNameValidationError): String = when (error) {
    PackageNameValidationError.EMPTY -> stringResource(R.string.p2c_err_pkg_empty)
    PackageNameValidationError.TOO_LONG -> stringResource(R.string.p2c_err_pkg_too_long)
    PackageNameValidationError.MISSING_DOT -> stringResource(R.string.p2c_err_pkg_missing_dot)
    PackageNameValidationError.INVALID_SEGMENT -> stringResource(R.string.p2c_err_pkg_invalid_segment)
    PackageNameValidationError.DUPLICATE -> stringResource(R.string.p2c_err_pkg_duplicate)
}

@Composable
private fun EngineMcpMountAndSelfTestCard(
    state: DeviceControlUiState,
    onToggleAutoRegisterMcp: (Boolean) -> Unit,
    onSyncMcpToEngine: () -> Unit,
    onRunDeviceSelfTest: () -> Unit,
) {
    val semantic = AgyTheme.semanticColors
    val mountBadge = remember(state.registeredInAgyCli) {
        resolveMcpMountStatusBadge(state)
    }
    val displayToolCount = remember(state.registeredToolCount) {
        resolveDisplayRegisteredToolCount(state.registeredToolCount)
    }
    val isMounted = mountBadge == McpMountStatusBadge.MOUNTED
    val badgeBg = if (isMounted) {
        semantic.cacheHitGoodContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val badgeFg = if (isMounted) {
        semantic.cacheHitGoodText
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val badgeText = if (isMounted) {
        stringResource(resolveMcpMountStatusLabelRes(mountBadge), displayToolCount)
    } else {
        stringResource(resolveMcpMountStatusLabelRes(mountBadge))
    }
    val autoRegisterCd = stringResource(R.string.s1_mcp_auto_register_cd)

    SectionCardContainer(
        icon = AgyIcons.Link,
        title = stringResource(R.string.s1_mcp_mount_card_title),
    ) {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = badgeBg,
            border = BorderStroke(1.dp, badgeFg.copy(alpha = 0.3f)),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(badgeFg),
                )
                Text(
                    text = badgeText,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = badgeFg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        GuardrailToggleRow(
            title = stringResource(R.string.s1_mcp_auto_register_title),
            description = stringResource(R.string.s1_mcp_auto_register_desc),
            checked = state.autoRegisterMcp,
            toggleContentDescription = autoRegisterCd,
            onCheckedChange = onToggleAutoRegisterMcp,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = onSyncMcpToEngine,
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 44.dp),
            ) {
                Icon(
                    imageVector = AgyIcons.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.s1_mcp_sync_now_btn),
                    style = MaterialTheme.typography.labelLarge,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            OutlinedButton(
                onClick = onRunDeviceSelfTest,
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 44.dp),
            ) {
                Icon(
                    imageVector = AgyIcons.Terminal,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.s1_mcp_self_test_btn),
                    style = MaterialTheme.typography.labelLarge,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        val syncSummary = state.mcpSyncSummary.trim()
        val selfTestSummary = state.lastSelfTestResult.trim()
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            color = semantic.codeSurface,
            border = BorderStroke(1.dp, semantic.codeBorder),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (syncSummary.isEmpty() && selfTestSummary.isEmpty()) {
                    Text(
                        text = stringResource(R.string.s1_mcp_diag_empty),
                        style = AgyMonoCaptionStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    if (syncSummary.isNotEmpty()) {
                        DiagnosticsMonospaceBlock(
                            label = stringResource(R.string.s1_mcp_sync_summary_label),
                            content = syncSummary,
                        )
                    }
                    if (syncSummary.isNotEmpty() && selfTestSummary.isNotEmpty()) {
                        HorizontalDivider(color = semantic.codeBorder)
                    }
                    if (selfTestSummary.isNotEmpty()) {
                        DiagnosticsMonospaceBlock(
                            label = stringResource(R.string.s1_mcp_self_test_result_label),
                            content = selfTestSummary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DiagnosticsMonospaceBlock(
    label: String,
    content: String,
) {
    val semantic = AgyTheme.semanticColors
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = content,
            style = AgyMonoCaptionStyle,
            color = semantic.codeText,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HandOverlayControlCard(
    showHandOverlay: Boolean,
    onToggleHandOverlay: (Boolean) -> Unit,
) {
    val handOverlayCd = stringResource(R.string.s1_hand_overlay_cd)
    SectionCardContainer(
        icon = AgyIcons.Smartphone,
        title = stringResource(R.string.s1_hand_overlay_title),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.s1_hand_overlay_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Switch(
                checked = showHandOverlay,
                onCheckedChange = onToggleHandOverlay,
                modifier = Modifier.semantics { contentDescription = handOverlayCd },
            )
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            HandLegendPill(
                dotColor = Color(0xFF22C55E),
                label = stringResource(R.string.s1_hand_legend_tap),
            )
            HandLegendPill(
                dotColor = Color(0xFFF59E0B),
                label = stringResource(R.string.s1_hand_legend_long_press),
            )
            HandLegendPill(
                dotColor = Color(0xFF3B82F6),
                label = stringResource(R.string.s1_hand_legend_swipe),
            )
        }
    }
}

@Composable
private fun HandLegendPill(
    dotColor: Color,
    label: String,
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DeviceMcpToolsOverviewCard(
    registeredInAgyCli: Boolean,
) {
    val semantic = AgyTheme.semanticColors
    val groupedTools = remember { groupedDeviceMcpTools() }

    SectionCardContainer(
        icon = AgyIcons.Extension,
        title = stringResource(R.string.s1_tools_wall_title, DEVICE_MCP_TOOL_CATALOG.size),
    ) {
        Text(
            text = stringResource(R.string.s1_tools_wall_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        groupedTools.entries.forEachIndexed { index, (group, tools) ->
            if (index > 0) {
                HorizontalDivider(color = semantic.subtleDivider)
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(resolveDeviceToolGroupTitleRes(group)),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    SectionStatusPill(
                        text = stringResource(R.string.s1_tools_group_count, tools.size),
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for (tool in tools) {
                        DeviceMcpToolChip(
                            label = stringResource(tool.labelRes),
                            isReady = registeredInAgyCli,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DeviceMcpToolChip(
    label: String,
    isReady: Boolean,
) {
    val semantic = AgyTheme.semanticColors
    val containerColor = if (isReady) {
        semantic.cacheHitGoodContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val dotColor = if (isReady) {
        semantic.cacheHitGoodText
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val textColor = if (isReady) {
        semantic.cacheHitGoodText
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val borderColor = if (isReady) {
        semantic.cacheHitGoodText.copy(alpha = 0.3f)
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }

    Surface(
        shape = RoundedCornerShape(8.dp),
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = textColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
