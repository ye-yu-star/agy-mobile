package com.agymobile.ui.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.agymobile.ui.components.AgyIcons
import com.agymobile.ui.components.SectionStatusPill
import com.agymobile.ui.state.AgyUiState
import com.agymobile.ui.state.ConnectionsSubpage
import com.agymobile.ui.state.UiSshAuthType
import com.agymobile.ui.state.UiSshHostProfile
import com.agymobile.ui.theme.AgyMonoCaptionStyle
import com.agymobile.ui.theme.AgyTheme

/**
 * Top-level "连接与能力" hub following the "Overview Card -> Secondary Subpage" IA rule:
 * - Card A: SSH 云端 Linux 执行 → [SshHostManagerSubpage]
 * - Card B: Android 设备能力中心 (Phase 2-C 预留) → [DeviceCapabilitiesPreviewSubpage]
 * - Card C: 高危权限审计与会话规则 → [PermissionAuditSubpage]
 */
@Composable
fun ConnectionsScreen(
    uiState: AgyUiState,
    onOpenSubpage: (ConnectionsSubpage) -> Unit,
    onNavigateBack: () -> Unit,
    onSaveSshHost: (UiSshHostProfile) -> Unit,
    onDeleteSshHost: (String) -> Unit,
    onSelectActiveSshHost: (String?) -> Unit,
    onTestSshHost: (String) -> Unit,
    onClearSessionRules: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when (uiState.connectionsSubpage) {
        ConnectionsSubpage.OVERVIEW -> {
            ConnectionsOverviewPage(
                uiState = uiState,
                onOpenSubpage = onOpenSubpage,
                modifier = modifier,
            )
        }

        ConnectionsSubpage.SSH_HOSTS -> {
            SshHostManagerSubpage(
                uiState = uiState,
                onBack = onNavigateBack,
                onSaveHost = onSaveSshHost,
                onDeleteHost = onDeleteSshHost,
                onSelectActiveHost = onSelectActiveSshHost,
                onTestHost = onTestSshHost,
                modifier = modifier,
            )
        }

        ConnectionsSubpage.DEVICE_CAPABILITIES -> {
            DeviceCapabilitiesPreviewSubpage(
                onBack = onNavigateBack,
                modifier = modifier,
            )
        }

        ConnectionsSubpage.PERMISSION_AUDIT -> {
            PermissionAuditSubpage(
                uiState = uiState,
                onBack = onNavigateBack,
                onClearSessionRules = onClearSessionRules,
                modifier = modifier,
            )
        }
    }
}

@Composable
private fun ConnectionsOverviewPage(
    uiState: AgyUiState,
    onOpenSubpage: (ConnectionsSubpage) -> Unit,
    modifier: Modifier = Modifier,
) {
    val semantic = AgyTheme.semanticColors
    val activeHost = uiState.activeSshHost
    val sshSummary = when {
        activeHost != null -> {
            val latencyText = activeHost.lastTestResult?.latencyMs?.let { " · ${it}ms" } ?: ""
            stringResource(
                com.agymobile.R.string.active_ssh_summary,
                activeHost.name,
                activeHost.host,
                activeHost.port,
                latencyText,
            )
        }

        uiState.sshHosts.isNotEmpty() -> stringResource(com.agymobile.R.string.saved_hosts_local, uiState.sshHosts.size)
        else -> stringResource(com.agymobile.R.string.no_hosts_configured)
    }
    val sshBadgeText = when {
        activeHost != null -> stringResource(com.agymobile.R.string.ssh_active)
        uiState.sshHosts.isNotEmpty() -> stringResource(com.agymobile.R.string.hosts_standby, uiState.sshHosts.size)
        else -> stringResource(com.agymobile.R.string.unconfigured)
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(com.agymobile.R.string.connections_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = stringResource(com.agymobile.R.string.connections_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // Card A: SSH Cloud Linux Execution
        item {
            OverviewHubCard(
                icon = AgyIcons.Server,
                title = stringResource(com.agymobile.R.string.ssh_cloud_exec),
                subtitle = sshSummary,
                description = stringResource(com.agymobile.R.string.ssh_cloud_exec_desc),
                badgeText = sshBadgeText,
                badgeActive = activeHost != null,
                onClick = { onOpenSubpage(ConnectionsSubpage.SSH_HOSTS) },
            )
        }

        // Card B: Android Device Capability Center (Phase 2-C Preview)
        item {
            OverviewHubCard(
                icon = AgyIcons.Smartphone,
                title = stringResource(com.agymobile.R.string.device_capabilities),
                subtitle = stringResource(com.agymobile.R.string.device_capabilities_subtitle),
                description = stringResource(com.agymobile.R.string.device_capabilities_desc),
                badgeText = "Phase 2-C",
                badgeActive = false,
                onClick = { onOpenSubpage(ConnectionsSubpage.DEVICE_CAPABILITIES) },
            )
        }

        // Card C: High-Risk Permission Audit & Session Rules
        item {
            OverviewHubCard(
                icon = AgyIcons.ShieldAlert,
                title = stringResource(com.agymobile.R.string.permission_audit_title),
                subtitle = stringResource(
                    com.agymobile.R.string.permission_audit_subtitle,
                    uiState.sessionPermissionRules.size,
                    uiState.permissionAuditTrail.size,
                ),
                description = stringResource(com.agymobile.R.string.permission_audit_desc),
                badgeText = if (uiState.sessionPermissionRules.isNotEmpty()) {
                    stringResource(com.agymobile.R.string.rule_count, uiState.sessionPermissionRules.size)
                } else {
                    stringResource(com.agymobile.R.string.clean)
                },
                badgeActive = uiState.sessionPermissionRules.isEmpty(),
                badgeContainerOverride = if (uiState.sessionPermissionRules.isNotEmpty()) {
                    semantic.warningContainer
                } else {
                    null
                },
                badgeContentOverride = if (uiState.sessionPermissionRules.isNotEmpty()) {
                    semantic.warningText
                } else {
                    null
                },
                onClick = { onOpenSubpage(ConnectionsSubpage.PERMISSION_AUDIT) },
            )
        }
    }
}

@Composable
internal fun SshHostManagerSubpage(
    uiState: AgyUiState,
    onBack: () -> Unit,
    onSaveHost: (UiSshHostProfile) -> Unit,
    onDeleteHost: (String) -> Unit,
    onSelectActiveHost: (String?) -> Unit,
    onTestHost: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var editingHost by remember { mutableStateOf<UiSshHostProfile?>(null) }
    var showAddDialog by remember { mutableStateOf(false) }
    var pendingDeleteHost by remember { mutableStateOf<UiSshHostProfile?>(null) }

    Column(modifier = modifier.fillMaxSize()) {
        SubpageHeader(
            title = stringResource(com.agymobile.R.string.ssh_host_manager_title),
            onBack = onBack,
            trailingAction = {
                TextButton(
                    onClick = {
                        editingHost = null
                        showAddDialog = true
                    },
                ) {
                    Icon(
                        imageVector = AgyIcons.Plus,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(com.agymobile.R.string.add_host))
                }
            },
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (uiState.activeSshHost != null) {
                                    stringResource(com.agymobile.R.string.current_exec_ssh, uiState.activeSshHost!!.name)
                                } else {
                                    stringResource(com.agymobile.R.string.current_exec_local)
                                },
                                style = MaterialTheme.typography.labelLarge,
                            )
                            Text(
                                text = stringResource(com.agymobile.R.string.exec_env_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (uiState.activeSshHostId != null) {
                            TextButton(onClick = { onSelectActiveHost(null) }) {
                                Text(stringResource(com.agymobile.R.string.switch_back_local))
                            }
                        }
                    }
                }
            }

            if (uiState.sshHosts.isEmpty()) {
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = AgyIcons.Server,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(32.dp),
                            )
                            Text(
                                text = stringResource(com.agymobile.R.string.no_ssh_hosts),
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                text = stringResource(com.agymobile.R.string.no_ssh_hosts_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Button(
                                onClick = {
                                    editingHost = null
                                    showAddDialog = true
                                },
                            ) {
                                Icon(
                                    imageVector = AgyIcons.Plus,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(com.agymobile.R.string.add_ssh_host))
                            }
                        }
                    }
                }
            } else {
                items(uiState.sshHosts, key = { it.id }) { host ->
                    SshHostCard(
                        host = host,
                        isActive = uiState.activeSshHostId == host.id,
                        isTesting = uiState.testingSshHostId == host.id,
                        onSetDefault = {
                            onSelectActiveHost(if (uiState.activeSshHostId == host.id) null else host.id)
                        },
                        onTest = { onTestHost(host.id) },
                        onEdit = {
                            editingHost = host
                            showAddDialog = true
                        },
                        onDelete = { pendingDeleteHost = host },
                    )
                }
            }
        }
    }

    if (showAddDialog) {
        SshHostFormDialog(
            initial = editingHost,
            onDismiss = {
                showAddDialog = false
                editingHost = null
            },
            onSave = { saved ->
                onSaveHost(saved)
                showAddDialog = false
                editingHost = null
            },
        )
    }

    pendingDeleteHost?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDeleteHost = null },
            title = { Text(stringResource(com.agymobile.R.string.delete_ssh_host_title)) },
            text = {
                Text(stringResource(com.agymobile.R.string.delete_ssh_host_confirm, target.name, target.username, target.host, target.port))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteHost(target.id)
                        pendingDeleteHost = null
                    },
                ) {
                    Text(stringResource(com.agymobile.R.string.confirm_delete), color = AgyTheme.semanticColors.dangerText)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteHost = null }) {
                    Text(stringResource(com.agymobile.R.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun SshHostCard(
    host: UiSshHostProfile,
    isActive: Boolean,
    isTesting: Boolean,
    onSetDefault: () -> Unit,
    onTest: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val semantic = AgyTheme.semanticColors
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            width = 1.dp,
            color = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = AgyIcons.Server,
                        contentDescription = null,
                        tint = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = host.name,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "${host.username}@${host.host}:${host.port} · ${host.authType.label}",
                            style = AgyMonoCaptionStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                SectionStatusPill(
                    text = if (isActive) stringResource(com.agymobile.R.string.default_exec) else stringResource(com.agymobile.R.string.saved),
                    containerColor = if (isActive) {
                        semantic.cacheHitGoodContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHighest
                    },
                    contentColor = if (isActive) {
                        semantic.cacheHitGoodText
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }

            // Allowed remote directory whitelist tags
            if (host.allowedRemoteDirs.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(com.agymobile.R.string.remote_dir_whitelist),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    host.allowedRemoteDirs.forEach { dir ->
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        ) {
                            Text(
                                text = dir,
                                style = AgyMonoCaptionStyle,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    }
                }
            }

            // Fingerprint pinning badge
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SectionStatusPill(
                    text = if (host.pinnedFingerprint != null) {
                        stringResource(com.agymobile.R.string.fingerprint_pinned)
                    } else {
                        stringResource(com.agymobile.R.string.fingerprint_pending)
                    },
                    containerColor = if (host.pinnedFingerprint != null) {
                        MaterialTheme.colorScheme.secondaryContainer
                    } else {
                        semantic.warningContainer
                    },
                    contentColor = if (host.pinnedFingerprint != null) {
                        MaterialTheme.colorScheme.onSecondaryContainer
                    } else {
                        semantic.warningText
                    },
                )
                host.pinnedFingerprint?.let { fp ->
                    Text(
                        text = fp.take(22),
                        style = AgyMonoCaptionStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // Connection test feedback
            host.lastTestResult?.let { test ->
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (test.success) semantic.cacheHitGoodContainer else semantic.dangerContainer,
                ) {
                    Text(
                        text = test.message,
                        style = AgyMonoCaptionStyle,
                        color = if (test.success) semantic.cacheHitGoodText else semantic.dangerText,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }

            HorizontalDivider(color = semantic.subtleDivider)

            // Action row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = onSetDefault,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = if (isActive) stringResource(com.agymobile.R.string.unset_default) else stringResource(com.agymobile.R.string.set_default),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
                OutlinedButton(
                    onClick = onTest,
                    enabled = !isTesting,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    if (isTesting) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        Spacer(modifier = Modifier.width(6.dp))
                    }
                    Text(stringResource(com.agymobile.R.string.test_connection), style = MaterialTheme.typography.labelMedium)
                }
                IconButton(onClick = onEdit) {
                    Icon(
                        imageVector = AgyIcons.Edit,
                        contentDescription = stringResource(com.agymobile.R.string.edit_host),
                        modifier = Modifier.size(18.dp),
                    )
                }
                IconButton(onClick = onDelete) {
                    Icon(
                        imageVector = AgyIcons.Trash,
                        contentDescription = stringResource(com.agymobile.R.string.delete_host),
                        tint = semantic.dangerText,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SshHostFormDialog(
    initial: UiSshHostProfile?,
    onDismiss: () -> Unit,
    onSave: (UiSshHostProfile) -> Unit,
) {
    var name by remember(initial) { mutableStateOf(initial?.name ?: "") }
    var host by remember(initial) { mutableStateOf(initial?.host ?: "") }
    var portText by remember(initial) { mutableStateOf((initial?.port ?: 22).toString()) }
    var username by remember(initial) { mutableStateOf(initial?.username ?: "ubuntu") }
    var authType by remember(initial) { mutableStateOf(initial?.authType ?: UiSshAuthType.PRIVATE_KEY) }
    var secret by remember(initial) { mutableStateOf(initial?.secretMasked ?: "") }
    var secretVisible by remember { mutableStateOf(false) }
    var allowedDirsText by remember(initial) {
        mutableStateOf(
            initial?.allowedRemoteDirs?.joinToString("\n") ?: "/home/ubuntu/work",
        )
    }

    val parsedPort = portText.toIntOrNull()
    val canSubmit = host.isNotBlank() && username.isNotBlank() && parsedPort != null && parsedPort in 1..65535

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) stringResource(com.agymobile.R.string.add_ssh_cloud_host) else stringResource(com.agymobile.R.string.edit_ssh_host)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(com.agymobile.R.string.host_name)) },
                    placeholder = { Text("jp-ai-node") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = host,
                    onValueChange = { host = it },
                    label = { Text(stringResource(com.agymobile.R.string.host_ip_label)) },
                    placeholder = { Text(stringResource(com.agymobile.R.string.host_ip_placeholder)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = username,
                        onValueChange = { username = it },
                        label = { Text(stringResource(com.agymobile.R.string.username)) },
                        singleLine = true,
                        modifier = Modifier.weight(1.4f),
                    )
                    OutlinedTextField(
                        value = portText,
                        onValueChange = { portText = it.filter { ch -> ch.isDigit() }.take(5) },
                        label = { Text(stringResource(com.agymobile.R.string.port)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }

                // Auth mode toggle
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    UiSshAuthType.entries.forEach { mode ->
                        FilterChip(
                            selected = authType == mode,
                            onClick = { authType = mode },
                            label = { Text(mode.label, style = MaterialTheme.typography.labelMedium) },
                        )
                    }
                }

                OutlinedTextField(
                    value = secret,
                    onValueChange = { secret = it },
                    label = {
                        Text(if (authType == UiSshAuthType.PRIVATE_KEY) stringResource(com.agymobile.R.string.private_key_label) else stringResource(com.agymobile.R.string.ssh_password))
                    },
                    placeholder = {
                        Text(if (authType == UiSshAuthType.PRIVATE_KEY) "-----BEGIN OPENSSH PRIVATE KEY-----" else stringResource(com.agymobile.R.string.enter_password))
                    },
                    singleLine = authType == UiSshAuthType.PASSWORD,
                    maxLines = if (authType == UiSshAuthType.PRIVATE_KEY) 3 else 1,
                    visualTransformation = if (secretVisible) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        TextButton(onClick = { secretVisible = !secretVisible }) {
                            Text(stringResource(if (secretVisible) com.agymobile.R.string.hide else com.agymobile.R.string.show))
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = allowedDirsText,
                    onValueChange = { allowedDirsText = it },
                    label = { Text(stringResource(com.agymobile.R.string.remote_dir_whitelist_label)) },
                    placeholder = { Text("/home/ubuntu/work") },
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val dirs = allowedDirsText
                        .split('\n', ',')
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .ifEmpty { listOf("/home/ubuntu/work") }
                    onSave(
                        UiSshHostProfile(
                            id = initial?.id ?: "",
                            name = name.trim().ifBlank { host.trim() },
                            host = host.trim(),
                            port = parsedPort ?: 22,
                            username = username.trim(),
                            authType = authType,
                            secretMasked = secret,
                            allowedRemoteDirs = dirs,
                            pinnedFingerprint = initial?.pinnedFingerprint,
                            lastTestResult = initial?.lastTestResult,
                        ),
                    )
                },
                enabled = canSubmit,
            ) {
                Text(stringResource(com.agymobile.R.string.save_host))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(com.agymobile.R.string.cancel))
            }
        },
    )
}

@Composable
private fun DeviceCapabilitiesPreviewSubpage(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val envAwareness = stringResource(com.agymobile.R.string.env_awareness)
    val envAwarenessDesc = stringResource(com.agymobile.R.string.env_awareness_desc)
    val screenAccessibility = stringResource(com.agymobile.R.string.screen_accessibility)
    val screenAccessibilityDesc = stringResource(com.agymobile.R.string.screen_accessibility_desc)
    val notificationClipboard = stringResource(com.agymobile.R.string.notification_clipboard)
    val notificationClipboardDesc = stringResource(com.agymobile.R.string.notification_clipboard_desc)
    val shizukuElevation = stringResource(com.agymobile.R.string.shizuku_elevation)
    val shizukuElevationDesc = stringResource(com.agymobile.R.string.shizuku_elevation_desc)
    val floatingOrb = stringResource(com.agymobile.R.string.floating_orb)
    val floatingOrbDesc = stringResource(com.agymobile.R.string.floating_orb_desc)

    val domains = remember {
        listOf(
            DeviceDomainPreview(
                name = envAwareness,
                summary = envAwarenessDesc,
            ),
            DeviceDomainPreview(
                name = screenAccessibility,
                summary = screenAccessibilityDesc,
            ),
            DeviceDomainPreview(
                name = notificationClipboard,
                summary = notificationClipboardDesc,
            ),
            DeviceDomainPreview(
                name = shizukuElevation,
                summary = shizukuElevationDesc,
            ),
            DeviceDomainPreview(
                name = floatingOrb,
                summary = floatingOrbDesc,
            ),
        )
    }

    Column(modifier = modifier.fillMaxSize()) {
        SubpageHeader(
            title = stringResource(com.agymobile.R.string.device_capabilities),
            onBack = onBack,
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = AgyTheme.semanticColors.warningContainer,
                ) {
                    Text(
                        text = stringResource(com.agymobile.R.string.device_preview_notice),
                        style = MaterialTheme.typography.bodySmall,
                        color = AgyTheme.semanticColors.warningText,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                    )
                }
            }

            items(domains) { domain ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = domain.name,
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            )
                            Text(
                                text = domain.summary,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        SectionStatusPill(
                            text = stringResource(com.agymobile.R.string.phase2c_unlock),
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

private data class DeviceDomainPreview(
    val name: String,
    val summary: String,
)

@Composable
private fun PermissionAuditSubpage(
    uiState: AgyUiState,
    onBack: () -> Unit,
    onClearSessionRules: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxSize()) {
        SubpageHeader(
            title = stringResource(com.agymobile.R.string.permission_audit_title),
            onBack = onBack,
            trailingAction = {
                if (uiState.sessionPermissionRules.isNotEmpty()) {
                    TextButton(onClick = onClearSessionRules) {
                        Text(stringResource(com.agymobile.R.string.clear_rules))
                    }
                }
            },
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text(
                    text = stringResource(com.agymobile.R.string.current_session_rules, uiState.sessionPermissionRules.size),
                    style = MaterialTheme.typography.titleSmall,
                )
            }

            if (uiState.sessionPermissionRules.isEmpty()) {
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Text(
                            text = stringResource(com.agymobile.R.string.no_session_rules),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(14.dp),
                        )
                    }
                }
            } else {
                items(uiState.sessionPermissionRules) { rule ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "${rule.operationType.name} · ${if (rule.allow) stringResource(com.agymobile.R.string.allow) else stringResource(com.agymobile.R.string.deny)}",
                                style = AgyMonoCaptionStyle.copy(fontWeight = FontWeight.SemiBold),
                            )
                            Text(
                                text = stringResource(com.agymobile.R.string.target, rule.targetPattern),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            item {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = stringResource(com.agymobile.R.string.recent_audit_records, uiState.permissionAuditTrail.size),
                    style = MaterialTheme.typography.titleSmall,
                )
            }

            if (uiState.permissionAuditTrail.isEmpty()) {
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Text(
                            text = stringResource(com.agymobile.R.string.no_audit_records),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(14.dp),
                        )
                    }
                }
            } else {
                items(uiState.permissionAuditTrail.takeLast(20).reversed()) { record ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "${record.request.operationType.name} · ${record.decision.scope.name}",
                                style = AgyMonoCaptionStyle.copy(fontWeight = FontWeight.SemiBold),
                            )
                            Text(
                                text = record.request.targetResource,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SubpageHeader(
    title: String,
    onBack: () -> Unit,
    trailingAction: (@Composable () -> Unit)? = null,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f),
                ) {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = AgyIcons.ArrowBack,
                            contentDescription = stringResource(com.agymobile.R.string.back_to_previous),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (trailingAction != null) {
                    trailingAction()
                }
            }
            HorizontalDivider(color = AgyTheme.semanticColors.subtleDivider)
        }
    }
}

@Composable
internal fun OverviewHubCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    description: String,
    badgeText: String,
    badgeActive: Boolean,
    badgeContainerOverride: androidx.compose.ui.graphics.Color? = null,
    badgeContentOverride: androidx.compose.ui.graphics.Color? = null,
    onClick: () -> Unit,
) {
    val semantic = AgyTheme.semanticColors
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    SectionStatusPill(
                        text = badgeText,
                        containerColor = badgeContainerOverride ?: if (badgeActive) {
                            semantic.cacheHitGoodContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHighest
                        },
                        contentColor = badgeContentOverride ?: if (badgeActive) {
                            semantic.cacheHitGoodText
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                    Icon(
                        imageVector = AgyIcons.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            Text(
                text = subtitle,
                style = AgyMonoCaptionStyle,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
