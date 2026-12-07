package com.agymobile.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.agymobile.R
import com.agymobile.ui.theme.AgyMonoCaptionStyle
import com.agymobile.ui.theme.AgyTheme

const val TOTAL_DEVICE_CAPABILITY_COUNT = 5

@Immutable
data class DeviceCapabilityMatrixUiState(
    val screenControlEnabled: Boolean = false,
    val notificationsEnabled: Boolean = false,
    val notificationListenerConnected: Boolean = false,
    val systemControlEnabled: Boolean = false,
    val appsAndClipboardEnabled: Boolean = false,
    val shizukuShellEnabled: Boolean = false,
    val shizukuReady: Boolean = false,
)

enum class DeviceCapabilityKey {
    SCREEN_CONTROL,
    NOTIFICATIONS,
    SYSTEM_CONTROL,
    APPS_AND_CLIPBOARD,
    SHIZUKU_SHELL,
}

enum class DeviceCapabilityRiskLevel {
    LOW,
    MEDIUM,
    HIGH,
    ELEVATED,
}

fun enabledCapabilityKeys(state: DeviceCapabilityMatrixUiState): Set<DeviceCapabilityKey> = buildSet {
    if (state.screenControlEnabled) add(DeviceCapabilityKey.SCREEN_CONTROL)
    if (state.notificationsEnabled) add(DeviceCapabilityKey.NOTIFICATIONS)
    if (state.systemControlEnabled) add(DeviceCapabilityKey.SYSTEM_CONTROL)
    if (state.appsAndClipboardEnabled) add(DeviceCapabilityKey.APPS_AND_CLIPBOARD)
    if (state.shizukuShellEnabled) add(DeviceCapabilityKey.SHIZUKU_SHELL)
}

fun countEnabledDeviceCapabilities(state: DeviceCapabilityMatrixUiState): Int =
    enabledCapabilityKeys(state).size

fun countReadyEnabledCapabilities(state: DeviceCapabilityMatrixUiState): Int {
    var ready = 0
    if (state.screenControlEnabled) ready++
    if (state.notificationsEnabled && state.notificationListenerConnected) ready++
    if (state.systemControlEnabled) ready++
    if (state.appsAndClipboardEnabled) ready++
    if (state.shizukuShellEnabled && state.shizukuReady) ready++
    return ready
}

fun resolveCapabilityRiskLevel(key: DeviceCapabilityKey): DeviceCapabilityRiskLevel = when (key) {
    DeviceCapabilityKey.APPS_AND_CLIPBOARD -> DeviceCapabilityRiskLevel.LOW
    DeviceCapabilityKey.NOTIFICATIONS -> DeviceCapabilityRiskLevel.MEDIUM
    DeviceCapabilityKey.SYSTEM_CONTROL -> DeviceCapabilityRiskLevel.MEDIUM
    DeviceCapabilityKey.SCREEN_CONTROL -> DeviceCapabilityRiskLevel.HIGH
    DeviceCapabilityKey.SHIZUKU_SHELL -> DeviceCapabilityRiskLevel.ELEVATED
}

fun needsNotificationListenerAuthorization(state: DeviceCapabilityMatrixUiState): Boolean =
    !state.notificationListenerConnected

fun isShizukuCapabilityReady(state: DeviceCapabilityMatrixUiState): Boolean =
    state.shizukuShellEnabled && state.shizukuReady

@Composable
fun DeviceCapabilityMatrixCard(
    state: DeviceCapabilityMatrixUiState,
    modifier: Modifier = Modifier,
    masterEnabled: Boolean = true,
    onToggleScreenControl: (Boolean) -> Unit = {},
    onToggleNotifications: (Boolean) -> Unit = {},
    onOpenNotificationListenerSettings: () -> Unit = {},
    onToggleSystemControl: (Boolean) -> Unit = {},
    onToggleAppsAndClipboard: (Boolean) -> Unit = {},
    onToggleShizukuShell: (Boolean) -> Unit = {},
    onOpenShizukuGuide: (() -> Unit)? = null,
) {
    val semantic = AgyTheme.semanticColors
    val enabledCount = countEnabledDeviceCapabilities(state)

    Surface(
        modifier = modifier.fillMaxWidth(),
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
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = AgyIcons.ShieldAlert,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(R.string.s2_cap_matrix_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                SectionStatusPill(
                    text = stringResource(
                        R.string.s2_cap_matrix_enabled_count,
                        enabledCount,
                        TOTAL_DEVICE_CAPABILITY_COUNT,
                    ),
                    containerColor = if (enabledCount > 0) {
                        semantic.cacheHitGoodContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                    contentColor = if (enabledCount > 0) {
                        semantic.cacheHitGoodText
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }

            Text(
                text = stringResource(R.string.s2_cap_matrix_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (!masterEnabled) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = semantic.warningContainer,
                ) {
                    Text(
                        text = stringResource(R.string.s2_cap_matrix_master_paused_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = semantic.warningText,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }
            }

            // 1. Screen Vision & Accessibility Control
            CapabilityMatrixItemRow(
                title = stringResource(R.string.s2_cap_screen_title),
                description = stringResource(R.string.s2_cap_screen_desc),
                permissionNote = stringResource(R.string.s2_cap_screen_perm),
                riskLevel = resolveCapabilityRiskLevel(DeviceCapabilityKey.SCREEN_CONTROL),
                checked = state.screenControlEnabled,
                toggleContentDescription = stringResource(R.string.s2_cap_screen_cd),
                onCheckedChange = onToggleScreenControl,
            )

            HorizontalDivider(color = semantic.subtleDivider)

            // 2. Notifications Read & Direct Reply
            CapabilityMatrixItemRow(
                title = stringResource(R.string.s2_cap_notif_title),
                description = stringResource(R.string.s2_cap_notif_desc),
                permissionNote = stringResource(R.string.s2_cap_notif_perm),
                riskLevel = resolveCapabilityRiskLevel(DeviceCapabilityKey.NOTIFICATIONS),
                checked = state.notificationsEnabled,
                toggleContentDescription = stringResource(R.string.s2_cap_notif_cd),
                onCheckedChange = onToggleNotifications,
                extraContent = {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SectionStatusPill(
                            text = stringResource(
                                if (state.notificationListenerConnected) {
                                    R.string.s2_cap_notif_status_connected
                                } else {
                                    R.string.s2_cap_notif_status_disconnected
                                },
                            ),
                            containerColor = if (state.notificationListenerConnected) {
                                semantic.cacheHitGoodContainer
                            } else {
                                semantic.warningContainer
                            },
                            contentColor = if (state.notificationListenerConnected) {
                                semantic.cacheHitGoodText
                            } else {
                                semantic.warningText
                            },
                        )

                        Spacer(modifier = Modifier.weight(1f))

                        OutlinedButton(
                            onClick = onOpenNotificationListenerSettings,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier.defaultMinSize(minHeight = 44.dp),
                        ) {
                            Icon(
                                imageVector = AgyIcons.Settings,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.s2_cap_notif_open_settings_btn),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                },
            )

            HorizontalDivider(color = semantic.subtleDivider)

            // 3. System Controls (Volume / Flashlight / Wi-Fi Status / Alarms / Safe Deep Links)
            CapabilityMatrixItemRow(
                title = stringResource(R.string.s2_cap_system_title),
                description = stringResource(R.string.s2_cap_system_desc),
                permissionNote = stringResource(R.string.s2_cap_system_perm),
                riskLevel = resolveCapabilityRiskLevel(DeviceCapabilityKey.SYSTEM_CONTROL),
                checked = state.systemControlEnabled,
                toggleContentDescription = stringResource(R.string.s2_cap_system_cd),
                onCheckedChange = onToggleSystemControl,
            )

            HorizontalDivider(color = semantic.subtleDivider)

            // 4. App List & Clipboard Read/Write
            CapabilityMatrixItemRow(
                title = stringResource(R.string.s2_cap_apps_title),
                description = stringResource(R.string.s2_cap_apps_desc),
                permissionNote = stringResource(R.string.s2_cap_apps_perm),
                riskLevel = resolveCapabilityRiskLevel(DeviceCapabilityKey.APPS_AND_CLIPBOARD),
                checked = state.appsAndClipboardEnabled,
                toggleContentDescription = stringResource(R.string.s2_cap_apps_cd),
                onCheckedChange = onToggleAppsAndClipboard,
            )

            HorizontalDivider(color = semantic.subtleDivider)

            // 5. Shizuku Whitelisted Shell
            CapabilityMatrixItemRow(
                title = stringResource(R.string.s2_cap_shizuku_title),
                description = stringResource(R.string.s2_cap_shizuku_desc),
                permissionNote = stringResource(R.string.s2_cap_shizuku_perm),
                riskLevel = resolveCapabilityRiskLevel(DeviceCapabilityKey.SHIZUKU_SHELL),
                checked = state.shizukuShellEnabled,
                toggleContentDescription = stringResource(R.string.s2_cap_shizuku_cd),
                onCheckedChange = onToggleShizukuShell,
                extraContent = {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SectionStatusPill(
                            text = stringResource(
                                if (state.shizukuReady) {
                                    R.string.s2_cap_shizuku_ready
                                } else {
                                    R.string.s2_cap_shizuku_not_ready
                                },
                            ),
                            containerColor = if (state.shizukuReady) {
                                semantic.cacheHitGoodContainer
                            } else {
                                semantic.warningContainer
                            },
                            contentColor = if (state.shizukuReady) {
                                semantic.cacheHitGoodText
                            } else {
                                semantic.warningText
                            },
                        )

                        if (!state.shizukuReady && onOpenShizukuGuide != null) {
                            Spacer(modifier = Modifier.weight(1f))
                            OutlinedButton(
                                onClick = onOpenShizukuGuide,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                modifier = Modifier.defaultMinSize(minHeight = 44.dp),
                            ) {
                                Icon(
                                    imageVector = AgyIcons.Terminal,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.s2_cap_shizuku_guide_btn),
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        }
                    }
                },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CapabilityMatrixItemRow(
    title: String,
    description: String,
    permissionNote: String,
    riskLevel: DeviceCapabilityRiskLevel,
    checked: Boolean,
    toggleContentDescription: String,
    onCheckedChange: (Boolean) -> Unit,
    extraContent: (@Composable () -> Unit)? = null,
) {
    val (riskLabelRes, riskContainer, riskContent) = resolveRiskBadgeStyle(riskLevel)

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    SectionStatusPill(
                        text = stringResource(riskLabelRes),
                        containerColor = riskContainer,
                        contentColor = riskContent,
                    )
                }

                Text(
                    text = permissionNote,
                    style = AgyMonoCaptionStyle,
                    color = MaterialTheme.colorScheme.primary,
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

        if (extraContent != null) {
            extraContent()
        }
    }
}

@Composable
private fun resolveRiskBadgeStyle(
    riskLevel: DeviceCapabilityRiskLevel,
): Triple<Int, Color, Color> {
    val semantic = AgyTheme.semanticColors
    return when (riskLevel) {
        DeviceCapabilityRiskLevel.LOW -> Triple(
            R.string.s2_cap_risk_low,
            semantic.cacheHitGoodContainer,
            semantic.cacheHitGoodText,
        )
        DeviceCapabilityRiskLevel.MEDIUM -> Triple(
            R.string.s2_cap_risk_medium,
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer,
        )
        DeviceCapabilityRiskLevel.HIGH -> Triple(
            R.string.s2_cap_risk_high,
            semantic.warningContainer,
            semantic.warningText,
        )
        DeviceCapabilityRiskLevel.ELEVATED -> Triple(
            R.string.s2_cap_risk_elevated,
            semantic.dangerContainer,
            semantic.dangerText,
        )
    }
}
