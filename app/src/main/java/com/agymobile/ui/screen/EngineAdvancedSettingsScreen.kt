package com.agymobile.ui.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.agymobile.contract.ActiveBrainRoute
import com.agymobile.contract.AgyProcessState
import com.agymobile.contract.ForegroundServiceState
import com.agymobile.ui.components.AgyIcons
import com.agymobile.ui.components.EngineDockStatus
import com.agymobile.ui.components.OFFICIAL_CLOUD_LINUX_URL
import com.agymobile.ui.state.AgyUiState
import com.agymobile.ui.state.ProxyConfig
import com.agymobile.ui.theme.AgyMonoCaptionStyle
import com.agymobile.ui.theme.AgyTheme

/**
 * Independent Engine & App Advanced Settings screen, opened exclusively from
 * [com.agymobile.ui.components.FloatingEngineDock]'s "引擎设置" button.
 *
 * Strictly separated from Antigravity Main Settings (`SettingsScreen.kt`).
 */
@Composable
fun EngineAdvancedSettingsScreen(
    uiState: AgyUiState,
    engineStatus: EngineDockStatus,
    engineStatusLabel: String,
    remoteControlRunning: Boolean,
    remoteControlStatusText: String,
    onBack: () -> Unit,
    onRestartEngine: () -> Unit,
    onOpenEngineTerminal: () -> Unit,
    onLaunchForegroundService: () -> Unit,
    onUpdateProxyConfig: (ProxyConfig) -> Unit,
    onToggleRemoteControl: (Boolean) -> Unit,
    onOpenCloudLinuxWeb: (String) -> Unit,
    onOpenSshHostManager: () -> Unit,
    onOpenDeviceControl: () -> Unit = {},
    onOpenBrainRouteSettings: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var proxyEnabled by remember(uiState.proxyConfig) { mutableStateOf(uiState.proxyConfig.enabled) }
    var httpProxyDraft by remember(uiState.proxyConfig) { mutableStateOf(uiState.proxyConfig.httpProxy) }
    var httpsProxyDraft by remember(uiState.proxyConfig) { mutableStateOf(uiState.proxyConfig.httpsProxy) }
    var noProxyDraft by remember(uiState.proxyConfig) { mutableStateOf(uiState.proxyConfig.noProxy) }
    var showStderrLogs by remember { mutableStateOf(false) }

    val statusDotColor = when (engineStatus) {
        EngineDockStatus.READY -> Color(0xFF2DD4BF)
        EngineDockStatus.BUSY -> Color(0xFFF59E0B)
        EngineDockStatus.STOPPED -> Color(0xFFF87171)
    }

    val keepAliveActive = uiState.foregroundServiceState !is ForegroundServiceState.Stopped

    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            // Top bar with back button
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                tonalElevation = 1.dp,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = AgyIcons.ArrowBack,
                            contentDescription = stringResource(com.agymobile.R.string.back),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(com.agymobile.R.string.engine_advanced_title),
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        )
                        Text(
                            text = stringResource(com.agymobile.R.string.engine_advanced_subtitle),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            HorizontalDivider(color = AgyTheme.semanticColors.subtleDivider)

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // 1. Local Engine (libagy.so) Runtime
                item(key = "engine_runtime") {
                    EngineSectionCard(title = stringResource(com.agymobile.R.string.local_engine_runtime)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(statusDotColor),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(com.agymobile.R.string.current_status, engineStatusLabel),
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                                )
                                Text(
                                    text = when (val st = uiState.processState) {
                                        is AgyProcessState.Running -> stringResource(com.agymobile.R.string.acp_running)
                                        is AgyProcessState.Starting -> stringResource(com.agymobile.R.string.launching_libagy)
                                        is AgyProcessState.Stopping -> stringResource(com.agymobile.R.string.stopping_libagy)
                                        is AgyProcessState.Failed -> stringResource(com.agymobile.R.string.process_error, st.message)
                                        is AgyProcessState.Exited -> stringResource(com.agymobile.R.string.process_exited_code, st.exitCode)
                                        AgyProcessState.Idle -> stringResource(com.agymobile.R.string.idle_on_demand)
                                    },
                                    style = AgyMonoCaptionStyle,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = onRestartEngine,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Icon(
                                    imageVector = AgyIcons.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(com.agymobile.R.string.restart_engine_button))
                            }
                            OutlinedButton(
                                onClick = onOpenEngineTerminal,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Icon(
                                    imageVector = AgyIcons.Terminal,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(com.agymobile.R.string.engine_terminal_logs))
                            }
                        }

                        HorizontalDivider(color = AgyTheme.semanticColors.subtleDivider)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(com.agymobile.R.string.foreground_service),
                                    style = MaterialTheme.typography.labelLarge,
                                )
                                Text(
                                    text = stringResource(com.agymobile.R.string.foreground_service_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Switch(
                                checked = keepAliveActive,
                                onCheckedChange = { enabled ->
                                    if (enabled) onLaunchForegroundService()
                                },
                            )
                        }
                    }
                }

                // 2. Network Proxy (HTTP / HTTPS Proxy)
                item(key = "network_proxy") {
                    EngineSectionCard(title = stringResource(com.agymobile.R.string.network_proxy_title)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(com.agymobile.R.string.enable_engine_proxy),
                                    style = MaterialTheme.typography.labelLarge,
                                )
                                Text(
                                    text = stringResource(com.agymobile.R.string.engine_proxy_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = proxyEnabled,
                                onCheckedChange = { proxyEnabled = it },
                            )
                        }

                        OutlinedTextField(
                            value = httpProxyDraft,
                            onValueChange = { httpProxyDraft = it },
                            label = { Text("HTTP Proxy") },
                            placeholder = { Text("http://127.0.0.1:7890") },
                            singleLine = true,
                            textStyle = AgyMonoCaptionStyle,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = httpsProxyDraft,
                            onValueChange = { httpsProxyDraft = it },
                            label = { Text("HTTPS Proxy") },
                            placeholder = { Text("http://127.0.0.1:7890") },
                            singleLine = true,
                            textStyle = AgyMonoCaptionStyle,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = noProxyDraft,
                            onValueChange = { noProxyDraft = it },
                            label = { Text(stringResource(com.agymobile.R.string.no_proxy_label)) },
                            placeholder = { Text("localhost,127.0.0.1") },
                            singleLine = true,
                            textStyle = AgyMonoCaptionStyle,
                            modifier = Modifier.fillMaxWidth(),
                        )

                        Button(
                            onClick = {
                                onUpdateProxyConfig(
                                    ProxyConfig(
                                        enabled = proxyEnabled,
                                        httpProxy = httpProxyDraft.trim(),
                                        httpsProxy = httpsProxyDraft.trim(),
                                        noProxy = noProxyDraft.trim(),
                                    ),
                                )
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Text(stringResource(com.agymobile.R.string.save_apply_proxy))
                        }
                    }
                }

                // 3. Official Remote Control Daemon
                item(key = "remote_control") {
                    EngineSectionCard(title = stringResource(com.agymobile.R.string.remote_control_title)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "libagy.so remote-control",
                                    style = AgyMonoCaptionStyle.copy(fontWeight = FontWeight.SemiBold),
                                )
                                Text(
                                    text = remoteControlStatusText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = remoteControlRunning,
                                onCheckedChange = onToggleRemoteControl,
                            )
                        }

                        OutlinedButton(
                            onClick = { onOpenCloudLinuxWeb(OFFICIAL_CLOUD_LINUX_URL) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Icon(
                                imageVector = AgyIcons.Cloud,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(com.agymobile.R.string.open_antigravity_console))
                        }
                    }
                }

                // 4. Private SSH Cloud Hosts (Advanced Optional)
                item(key = "private_ssh") {
                    EngineSectionCard(title = stringResource(com.agymobile.R.string.private_ssh_title)) {
                        Text(
                            text = stringResource(com.agymobile.R.string.private_ssh_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(onClick = onOpenSshHostManager),
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Icon(
                                        imageVector = AgyIcons.Server,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Column {
                                        Text(
                                            text = stringResource(com.agymobile.R.string.manage_ssh_hosts),
                                            style = MaterialTheme.typography.labelLarge,
                                        )
                                        Text(
                                            text = stringResource(com.agymobile.R.string.saved_ssh_hosts, uiState.sshHosts.size),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                Icon(
                                    imageVector = AgyIcons.ChevronRight,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }

                // 4.5 Android Device Control (MCP) Console
                item(key = "device_control_mcp") {
                    val deviceState = uiState.deviceControlUiState
                    val deviceBadge = resolveDeviceControlStatusBadge(deviceState)
                    val deviceStatusText = when (deviceBadge) {
                        DeviceControlStatusBadge.EMERGENCY_STOPPED ->
                            stringResource(com.agymobile.R.string.p2c_status_emergency_stopped)
                        DeviceControlStatusBadge.READY ->
                            stringResource(com.agymobile.R.string.p2c_status_ready)
                        DeviceControlStatusBadge.AWAITING_CHANNEL ->
                            stringResource(com.agymobile.R.string.p2c_status_awaiting_channel)
                        DeviceControlStatusBadge.DISABLED ->
                            stringResource(com.agymobile.R.string.p2c_status_disabled)
                    }
                    val deviceEndpointSummary = deviceState.mcpEndpointUrl?.takeIf { it.isNotBlank() }
                    val deviceSubtitle = if (deviceEndpointSummary != null) {
                        "$deviceStatusText · $deviceEndpointSummary"
                    } else {
                        deviceStatusText
                    }
                    EngineSectionCard(title = stringResource(com.agymobile.R.string.p2c_title)) {
                        Text(
                            text = stringResource(com.agymobile.R.string.p2c_master_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(onClick = onOpenDeviceControl),
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Icon(
                                        imageVector = AgyIcons.Smartphone,
                                        contentDescription = null,
                                        tint = when (deviceBadge) {
                                            DeviceControlStatusBadge.EMERGENCY_STOPPED -> AgyTheme.semanticColors.dangerText
                                            DeviceControlStatusBadge.READY,
                                            DeviceControlStatusBadge.AWAITING_CHANNEL,
                                            -> MaterialTheme.colorScheme.primary
                                            DeviceControlStatusBadge.DISABLED -> MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = stringResource(com.agymobile.R.string.p2c_title),
                                            style = MaterialTheme.typography.labelLarge,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = deviceSubtitle,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (deviceBadge == DeviceControlStatusBadge.EMERGENCY_STOPPED) {
                                                AgyTheme.semanticColors.dangerText
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                Icon(
                                    imageVector = AgyIcons.ChevronRight,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }

                // 4.6 S2 Multi-Engine Brain Route & Direct API
                item(key = "brain_route_api") {
                    val isDirectApi = uiState.activeBrainRoute == ActiveBrainRoute.SECONDARY_API
                    val routeSubtitle = if (isDirectApi) {
                        uiState.activeSecondaryApiProfile?.let { "${it.name} · ${it.modelId}" }
                            ?: stringResource(com.agymobile.R.string.s2_route_direct_api)
                    } else {
                        stringResource(com.agymobile.R.string.s2_route_agy_official)
                    }
                    EngineSectionCard(title = stringResource(com.agymobile.R.string.s2_brain_route_title)) {
                        Text(
                            text = stringResource(
                                com.agymobile.R.string.s2_route_compliance_notice,
                                uiState.deviceTools.size.takeIf { it > 0 }
                                    ?: DEFAULT_SHARED_DEVICE_MCP_TOOL_COUNT,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(onClick = onOpenBrainRouteSettings),
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Icon(
                                        imageVector = AgyIcons.Sliders,
                                        contentDescription = null,
                                        tint = if (isDirectApi) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = stringResource(com.agymobile.R.string.s2_brain_route_title),
                                            style = MaterialTheme.typography.labelLarge,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = routeSubtitle,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                Icon(
                                    imageVector = AgyIcons.ChevronRight,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }

                // 5. Data Storage & Low-level Diagnostic Logs
                item(key = "storage_diagnostics") {
                    EngineSectionCard(title = stringResource(com.agymobile.R.string.storage_diagnostics_title)) {
                        Text(
                            text = stringResource(
                                com.agymobile.R.string.workspace_path,
                                uiState.activeWorkspace?.rootPath ?: stringResource(com.agymobile.R.string.app_private_sandbox_root),
                            ),
                            style = AgyMonoCaptionStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = stringResource(
                                com.agymobile.R.string.session_backup_stats,
                                uiState.conversations.size,
                                uiState.stderrLines.size,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        OutlinedButton(
                            onClick = { showStderrLogs = !showStderrLogs },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Text(if (showStderrLogs) {
                                stringResource(com.agymobile.R.string.collapse_stderr_logs)
                            } else {
                                stringResource(com.agymobile.R.string.view_stderr_logs, uiState.stderrLines.size)
                            })
                        }

                        if (showStderrLogs) {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.background,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    if (uiState.stderrLines.isEmpty()) {
                                        Text(
                                            text = stringResource(com.agymobile.R.string.no_stderr_output),
                                            style = AgyMonoCaptionStyle,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    } else {
                                        uiState.stderrLines.takeLast(30).forEach { line ->
                                            Text(
                                                text = line,
                                                style = AgyMonoCaptionStyle,
                                                color = AgyTheme.semanticColors.dangerText,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                item(key = "bottom_spacer") {
                    Spacer(modifier = Modifier.height(24.dp))
                }
            }
        }
    }
}

@Composable
private fun EngineSectionCard(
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
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            )
            content()
        }
    }
}
