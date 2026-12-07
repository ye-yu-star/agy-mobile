package com.agymobile.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.agymobile.contract.AuthState
import com.agymobile.runtime.QuotaPoolKind
import com.agymobile.ui.state.AgyFormatters
import com.agymobile.ui.state.AgyNavTab
import com.agymobile.ui.state.AgyUiState
import com.agymobile.ui.state.ConversationSummary
import com.agymobile.ui.theme.AgyMonoCaptionStyle
import com.agymobile.ui.theme.AgyTheme
import java.util.Locale

/**
 * Lightweight UI model for sidebar project groups (1:1 desktop Antigravity 2.0 "项目管理").
 */
data class DrawerProjectItem(
    val id: String,
    val name: String,
    val subtitle: String,
    val isCloudRemote: Boolean = false,
)

/**
 * Lightweight UI model for enabled Sidecar / UI extensions shown in the sidebar.
 */
data class DrawerExtensionEntry(
    val id: String,
    val title: String,
    val badge: String? = null,
)

/**
 * 1:1 native mobile port of the Desktop Antigravity 2.0 navigation sidebar.
 */
@Composable
fun AppNavigationDrawer(
    uiState: AgyUiState,
    needsAuth: Boolean,
    onSelectTab: (AgyNavTab) -> Unit,
    onNavigateToAccountSettings: () -> Unit,
    onSelectConversation: (String) -> Unit,
    onDeleteConversation: (String) -> Unit,
    onTogglePinConversation: (String) -> Unit,
    onRenameConversation: (String, String) -> Unit,
    onConversationSearchChange: (String) -> Unit,
    onNewConversation: () -> Unit,
    archivedConversationIds: Set<String> = emptySet(),
    onToggleArchiveConversation: (String) -> Unit = {},
    onOpenSplitPaneForConversation: (String) -> Unit = {},
    onDuplicateConversation: (String) -> Unit = {},
    onOpenExtensions: () -> Unit = { onSelectTab(AgyNavTab.EXTENSIONS) },
    onOpenSkillsCustomization: () -> Unit = { onSelectTab(AgyNavTab.SKILLS) },
    onOpenDeviceControl: () -> Unit = { onSelectTab(AgyNavTab.DEVICE_CONTROL) },
    onOpenAutomationTasks: () -> Unit = {},
    onOpenTokenStatsExtension: () -> Unit = {},
    projects: List<DrawerProjectItem> = defaultDrawerProjects(),
    conversationProjectMap: Map<String, String> = emptyMap(),
    onCreateProject: (String) -> Unit = {},
    onSelectProject: (DrawerProjectItem) -> Unit = {},
    extensionEntries: List<DrawerExtensionEntry> = defaultDrawerExtensions(),
    onOpenExtensionEntry: (DrawerExtensionEntry) -> Unit = { entry ->
        if (entry.id == "token_stats") onOpenTokenStatsExtension() else onOpenExtensions()
    },
    onRefreshQuota: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val semantic = AgyTheme.semanticColors
    var pendingRename by remember { mutableStateOf<ConversationSummary?>(null) }
    var renameDraft by remember { mutableStateOf("") }
    var showCreateProjectDialog by remember { mutableStateOf(false) }
    var newProjectNameDraft by remember { mutableStateOf("") }
    var showArchivedSection by remember { mutableStateOf(false) }

    val expandedProjects = remember {
        mutableStateMapOf<String, Boolean>().apply {
            projects.forEach { put(it.id, true) }
        }
    }

    val filteredConversations = remember(uiState.conversations, uiState.conversationSearchQuery) {
        val q = uiState.conversationSearchQuery.trim().lowercase(Locale.US)
        if (q.isEmpty()) {
            uiState.conversations
        } else {
            uiState.conversations.filter { conv ->
                conv.title.lowercase(Locale.US).contains(q) ||
                    conv.previewSnippet.lowercase(Locale.US).contains(q)
            }
        }
    }

    val activeConversations = remember(filteredConversations, archivedConversationIds) {
        filteredConversations.filterNot { it.id in archivedConversationIds }
    }
    val archivedConversations = remember(filteredConversations, archivedConversationIds) {
        filteredConversations.filter { it.id in archivedConversationIds }
    }

    // Conversations assigned to a project vs standalone conversations
    val projectIds = remember(projects) { projects.map { it.id }.toSet() }
    val standaloneConversations = remember(activeConversations, conversationProjectMap, projectIds) {
        activeConversations.filter { conv ->
            val pid = conversationProjectMap[conv.id]
            pid == null || pid !in projectIds
        }
    }

    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            // 1. Top Primary Actions (Desktop 2.0: + 新建对话 / 自动化任务 / 技能与自定义)
            Button(
                onClick = onNewConversation,
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
            ) {
                Icon(
                    imageVector = AgyIcons.Plus,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(com.agymobile.R.string.new_conversation), fontWeight = FontWeight.SemiBold)
            }

            Spacer(modifier = Modifier.height(6.dp))

            DrawerPrimaryActionRow(
                icon = DrawerScheduleIcon,
                label = stringResource(com.agymobile.R.string.automation_tasks),
                badgeText = uiState.automationTasks.count { it.enabled }.takeIf { it > 0 }?.toString(),
                selected = uiState.selectedTab == AgyNavTab.AUTOMATION,
                onClick = onOpenAutomationTasks,
            )

            DrawerPrimaryActionRow(
                icon = AgyIcons.Extension,
                label = stringResource(com.agymobile.R.string.skills_and_custom),
                badgeText = uiState.customizationAssets.count { it.enabled }.takeIf { it > 0 }?.toString(),
                selected = uiState.selectedTab == AgyNavTab.SKILLS,
                onClick = onOpenSkillsCustomization,
            )

            val deviceUi = uiState.deviceControlUiState
            val deviceBadgeText = when {
                deviceUi.emergencyStopped -> stringResource(com.agymobile.R.string.p2c_status_emergency_stopped)
                deviceUi.masterEnabled && (
                    deviceUi.accessibilityConnected ||
                        (deviceUi.allowShizuku && deviceUi.shizukuAvailable && deviceUi.shizukuAuthorized)
                    ) -> stringResource(com.agymobile.R.string.p2c_status_ready)
                deviceUi.masterEnabled -> stringResource(com.agymobile.R.string.p2c_status_awaiting_channel)
                else -> null
            }
            DrawerPrimaryActionRow(
                icon = AgyIcons.Smartphone,
                label = stringResource(com.agymobile.R.string.p2c_title),
                badgeText = deviceBadgeText,
                selected = uiState.selectedTab == AgyNavTab.DEVICE_CONTROL,
                onClick = onOpenDeviceControl,
            )

            Spacer(modifier = Modifier.height(6.dp))

            // 2. Search box
            OutlinedTextField(
                value = uiState.conversationSearchQuery,
                onValueChange = onConversationSearchChange,
                placeholder = { Text(stringResource(com.agymobile.R.string.search_conversations_hint), style = MaterialTheme.typography.bodySmall) },
                leadingIcon = {
                    Icon(
                        imageVector = AgyIcons.Search,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
                singleLine = true,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth(),
            )

            // Scrollable middle: 扩展插件 / 项目管理 / 对话管理 / 已归档
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
            ) {
                // 扩展插件分区 (Sidecar / UI Extensions)
                DrawerSectionHeader(title = stringResource(com.agymobile.R.string.extensions_section))
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    extensionEntries.forEach { entry ->
                        val isEntrySelected = entry.id == "token_stats" &&
                            uiState.selectedTab == AgyNavTab.TOKEN_ANALYTICS
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onOpenExtensionEntry(entry) },
                            shape = RoundedCornerShape(10.dp),
                            color = if (isEntrySelected) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainer
                            },
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = if (entry.id == "token_stats") AgyIcons.TokenMetrics else AgyIcons.Extension,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = entry.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (!entry.badge.isNullOrBlank()) {
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                    ) {
                                        Text(
                                            text = entry.badge,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // 项目管理分区 (with + button)
                DrawerSectionHeader(
                    title = stringResource(com.agymobile.R.string.project_management),
                    trailingAction = {
                        IconButton(
                            onClick = { showCreateProjectDialog = true },
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                imageVector = AgyIcons.Plus,
                                contentDescription = stringResource(com.agymobile.R.string.new_project),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    },
                )

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    projects.forEach { project ->
                        val isExpanded = expandedProjects[project.id] ?: true
                        val projectConvs = activeConversations.filter { conversationProjectMap[it.id] == project.id }
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    expandedProjects[project.id] = !isExpanded
                                    onSelectProject(project)
                                },
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = if (isExpanded) AgyIcons.ChevronDown else AgyIcons.ChevronRight,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(14.dp),
                                )
                                Icon(
                                    imageVector = if (project.isCloudRemote) AgyIcons.Cloud else AgyIcons.Folder,
                                    contentDescription = null,
                                    tint = if (project.isCloudRemote) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.size(16.dp),
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = project.name,
                                        style = MaterialTheme.typography.labelLarge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = project.subtitle,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (projectConvs.isNotEmpty()) {
                                    Text(
                                        text = "${projectConvs.size}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }

                        if (isExpanded && projectConvs.isNotEmpty()) {
                            Column(
                                modifier = Modifier.padding(start = 16.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                projectConvs.forEach { conv ->
                                    DrawerConversationRow(
                                        conversation = conv,
                                        isActive = conv.id == uiState.activeConversationId,
                                        isStreamingThis = conv.id == uiState.activeConversationId && uiState.isTurnStreaming,
                                        isArchived = false,
                                        onSelect = { onSelectConversation(conv.id) },
                                        onRequestRename = {
                                            pendingRename = conv
                                            renameDraft = conv.title
                                        },
                                        onTogglePin = { onTogglePinConversation(conv.id) },
                                        onToggleArchive = { onToggleArchiveConversation(conv.id) },
                                        onOpenSplitPane = { onOpenSplitPaneForConversation(conv.id) },
                                        onDuplicate = { onDuplicateConversation(conv.id) },
                                        onOpenExtensions = onOpenExtensions,
                                    )
                                }
                            }
                        }
                    }
                }

                // 对话管理分区
                DrawerSectionHeader(title = stringResource(com.agymobile.R.string.conversation_management, standaloneConversations.size))
                if (standaloneConversations.isEmpty()) {
                    Text(
                        text = stringResource(com.agymobile.R.string.no_matching_conversations),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 4.dp, top = 2.dp, bottom = 6.dp),
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        standaloneConversations.forEach { conv ->
                            DrawerConversationRow(
                                conversation = conv,
                                isActive = conv.id == uiState.activeConversationId,
                                isStreamingThis = conv.id == uiState.activeConversationId && uiState.isTurnStreaming,
                                isArchived = false,
                                onSelect = { onSelectConversation(conv.id) },
                                onRequestRename = {
                                    pendingRename = conv
                                    renameDraft = conv.title
                                },
                                onTogglePin = { onTogglePinConversation(conv.id) },
                                onToggleArchive = { onToggleArchiveConversation(conv.id) },
                                onOpenSplitPane = { onOpenSplitPaneForConversation(conv.id) },
                                onDuplicate = { onDuplicateConversation(conv.id) },
                                onOpenExtensions = onOpenExtensions,
                            )
                        }
                    }
                }

                // 已归档 (N) 可折叠分区
                if (archivedConversations.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { showArchivedSection = !showArchivedSection }
                            .padding(horizontal = 4.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = if (showArchivedSection) AgyIcons.ChevronDown else AgyIcons.ChevronRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = stringResource(com.agymobile.R.string.archived_section, archivedConversations.size),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (showArchivedSection) {
                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            archivedConversations.forEach { conv ->
                                DrawerConversationRow(
                                    conversation = conv,
                                    isActive = conv.id == uiState.activeConversationId,
                                    isStreamingThis = false,
                                    isArchived = true,
                                    onSelect = { onSelectConversation(conv.id) },
                                    onRequestRename = {
                                        pendingRename = conv
                                        renameDraft = conv.title
                                    },
                                    onTogglePin = { onTogglePinConversation(conv.id) },
                                    onToggleArchive = { onToggleArchiveConversation(conv.id) },
                                    onOpenSplitPane = { onOpenSplitPaneForConversation(conv.id) },
                                    onDuplicate = { onDuplicateConversation(conv.id) },
                                    onOpenExtensions = onOpenExtensions,
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))

            // 3. Bottom fixed: compact account strip + 系统设置 (Antigravity 主设置 ONLY)
            DrawerCompactAccountStrip(
                uiState = uiState,
                needsAuth = needsAuth,
                onClick = onNavigateToAccountSettings,
                onRefreshQuota = onRefreshQuota,
            )

            Spacer(modifier = Modifier.height(6.dp))

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onSelectTab(AgyNavTab.SETTINGS) },
                shape = RoundedCornerShape(10.dp),
                color = if (uiState.selectedTab == AgyNavTab.SETTINGS) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    BadgedBox(
                        badge = {
                            if (needsAuth) {
                                Badge()
                            }
                        },
                    ) {
                        Icon(
                            imageVector = AgyIcons.Settings,
                            contentDescription = null,
                            tint = if (uiState.selectedTab == AgyNavTab.SETTINGS) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Text(
                        text = stringResource(com.agymobile.R.string.system_settings),
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                        color = if (uiState.selectedTab == AgyNavTab.SETTINGS) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        modifier = Modifier.weight(1f),
                    )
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

    // Rename dialog
    pendingRename?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingRename = null },
            title = { Text(stringResource(com.agymobile.R.string.rename_conversation), style = MaterialTheme.typography.titleMedium) },
            text = {
                OutlinedTextField(
                    value = renameDraft,
                    onValueChange = { renameDraft = it },
                    label = { Text(stringResource(com.agymobile.R.string.conversation_title)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onRenameConversation(target.id, renameDraft)
                        pendingRename = null
                    },
                    enabled = renameDraft.isNotBlank(),
                ) {
                    Text(stringResource(com.agymobile.R.string.save))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingRename = null }) {
                    Text(stringResource(com.agymobile.R.string.cancel))
                }
            },
        )
    }

    // Create project dialog
    if (showCreateProjectDialog) {
        AlertDialog(
            onDismissRequest = { showCreateProjectDialog = false },
            title = { Text(stringResource(com.agymobile.R.string.new_project), style = MaterialTheme.typography.titleMedium) },
            text = {
                OutlinedTextField(
                    value = newProjectNameDraft,
                    onValueChange = { newProjectNameDraft = it },
                    label = { Text(stringResource(com.agymobile.R.string.project_name)) },
                    placeholder = { Text(stringResource(com.agymobile.R.string.project_name_placeholder)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val trimmed = newProjectNameDraft.trim()
                        if (trimmed.isNotEmpty()) {
                            onCreateProject(trimmed)
                            newProjectNameDraft = ""
                            showCreateProjectDialog = false
                        }
                    },
                    enabled = newProjectNameDraft.isNotBlank(),
                ) {
                    Text(stringResource(com.agymobile.R.string.create))
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreateProjectDialog = false }) {
                    Text(stringResource(com.agymobile.R.string.cancel))
                }
            },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DrawerConversationRow(
    conversation: ConversationSummary,
    isActive: Boolean,
    isStreamingThis: Boolean,
    isArchived: Boolean,
    onSelect: () -> Unit,
    onRequestRename: () -> Unit,
    onTogglePin: () -> Unit,
    onToggleArchive: () -> Unit,
    onOpenSplitPane: () -> Unit,
    onDuplicate: () -> Unit,
    onOpenExtensions: () -> Unit,
) {
    val semantic = AgyTheme.semanticColors
    var menuExpanded by remember { mutableStateOf(false) }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .combinedClickable(
                onClick = onSelect,
                onLongClick = { menuExpanded = true },
            ),
        shape = MaterialTheme.shapes.medium,
        color = if (isActive) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 4.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isStreamingThis || conversation.hasError) {
                Box(
                    modifier = Modifier
                        .padding(end = 7.dp)
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(
                            if (isStreamingThis) semantic.streamingAccent else semantic.dangerText,
                        ),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = conversation.title.ifBlank { stringResource(com.agymobile.R.string.conversation_placeholder, conversation.id.take(8)) },
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (isActive) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = (if (conversation.isPinned) stringResource(com.agymobile.R.string.pinned_prefix) else "") +
                        AgyFormatters.formatRelativeTime(conversation.lastMessageAtEpochMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isActive) {
                        MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.75f)
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }

            Box {
                IconButton(
                    onClick = { menuExpanded = true },
                    modifier = Modifier.size(34.dp),
                ) {
                    Icon(
                        imageVector = DrawerMoreVertIcon,
                        contentDescription = stringResource(com.agymobile.R.string.conversation_more_actions),
                        tint = if (isActive) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(18.dp),
                    )
                }

                // 1:1 Desktop Antigravity 2.0 6-item context menu
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    shape = RoundedCornerShape(12.dp),
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(com.agymobile.R.string.rename)) },
                        leadingIcon = {
                            Icon(AgyIcons.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                        },
                        onClick = {
                            menuExpanded = false
                            onRequestRename()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(if (conversation.isPinned) com.agymobile.R.string.unpin else com.agymobile.R.string.pin)) },
                        leadingIcon = {
                            Icon(AgyIcons.Pin, contentDescription = null, modifier = Modifier.size(16.dp))
                        },
                        onClick = {
                            menuExpanded = false
                            onTogglePin()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(if (isArchived) com.agymobile.R.string.unarchive else com.agymobile.R.string.archive)) },
                        leadingIcon = {
                            Icon(DrawerArchiveIcon, contentDescription = null, modifier = Modifier.size(16.dp))
                        },
                        onClick = {
                            menuExpanded = false
                            onToggleArchive()
                        },
                    )
                    HorizontalDivider(color = AgyTheme.semanticColors.subtleDivider)
                    DropdownMenuItem(
                        text = { Text(stringResource(com.agymobile.R.string.split_pane)) },
                        leadingIcon = {
                            Icon(DrawerSplitPaneIcon, contentDescription = null, modifier = Modifier.size(16.dp))
                        },
                        onClick = {
                            menuExpanded = false
                            onOpenSplitPane()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(com.agymobile.R.string.copy)) },
                        leadingIcon = {
                            Icon(AgyIcons.Copy, contentDescription = null, modifier = Modifier.size(16.dp))
                        },
                        onClick = {
                            menuExpanded = false
                            onDuplicate()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(com.agymobile.R.string.menu_extensions)) },
                        leadingIcon = {
                            Icon(AgyIcons.Extension, contentDescription = null, modifier = Modifier.size(16.dp))
                        },
                        onClick = {
                            menuExpanded = false
                            onOpenExtensions()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun DrawerPrimaryActionRow(
    icon: ImageVector,
    label: String,
    badgeText: String?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(10.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            Color.Transparent
        },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = if (selected) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                modifier = Modifier.weight(1f),
            )
            if (!badgeText.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun DrawerSectionHeader(
    title: String,
    trailingAction: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 4.dp, top = 12.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        trailingAction?.invoke()
    }
}

@Composable
private fun DrawerCompactAccountStrip(
    uiState: AgyUiState,
    needsAuth: Boolean,
    onClick: () -> Unit,
    onRefreshQuota: () -> Unit = {},
) {
    val semantic = AgyTheme.semanticColors
    val auth = uiState.authState
    val authed = auth is AuthState.Authenticated
    val email = (auth as? AuthState.Authenticated)?.accountHint?.takeIf { it.isNotBlank() }
    val activeGroup = uiState.accountQuota?.groupForModel(uiState.selectedModel)
    val fiveHour = activeGroup?.fiveHourBucket
    val weekly = activeGroup?.weeklyBucket

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onClick)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    shape = CircleShape,
                    color = if (authed) MaterialTheme.colorScheme.secondaryContainer else semantic.warningContainer,
                ) {
                    Icon(
                        imageVector = if (authed) AgyIcons.AccountCircle else AgyIcons.Login,
                        contentDescription = null,
                        tint = if (authed) {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        } else {
                            semantic.warningText
                        },
                        modifier = Modifier
                            .padding(6.dp)
                            .size(16.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (authed) email ?: stringResource(com.agymobile.R.string.authenticated_google_account) else stringResource(com.agymobile.R.string.not_logged_in),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = if (authed) stringResource(com.agymobile.R.string.auth_ready) else stringResource(com.agymobile.R.string.click_to_configure_google_login),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (needsAuth) {
                    AuthCompactChip(authState = auth, onClick = onClick)
                }
            }

            if (authed || activeGroup != null) {
                HorizontalDivider(color = semantic.subtleDivider)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp)
                        .clickable(enabled = !uiState.isRefreshingQuota, onClick = onRefreshQuota)
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    if (fiveHour != null && weekly != null) {
                        val poolLabel = when (activeGroup.poolKind) {
                            QuotaPoolKind.GEMINI -> stringResource(com.agymobile.R.string.s25_quota_pool_gemini)
                            QuotaPoolKind.CLAUDE_GPT -> stringResource(com.agymobile.R.string.s25_quota_pool_claude_gpt)
                            QuotaPoolKind.OTHER -> activeGroup.name
                        }
                        val worstLevel = worstQuotaStatusLevel(fiveHour, weekly)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = poolLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Text(
                                    text = stringResource(
                                        com.agymobile.R.string.s25_quota_compact_summary,
                                        fiveHour.remainingPercent,
                                        weekly.remainingPercent,
                                    ),
                                    style = AgyMonoCaptionStyle.copy(fontWeight = FontWeight.SemiBold),
                                    color = quotaStatusColor(worstLevel),
                                )
                                if (uiState.isRefreshingQuota) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(11.dp),
                                        strokeWidth = 1.5.dp,
                                    )
                                } else {
                                    Icon(
                                        imageVector = AgyIcons.Refresh,
                                        contentDescription = stringResource(com.agymobile.R.string.s25_refresh_quota),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(12.dp),
                                    )
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            LinearProgressIndicator(
                                progress = { fiveHour.remainingFraction.toFloat().coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(4.dp)
                                    .clip(RoundedCornerShape(2.dp)),
                                color = quotaStatusColor(fiveHour.statusLevel),
                                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            )
                            LinearProgressIndicator(
                                progress = { weekly.remainingFraction.toFloat().coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(4.dp)
                                    .clip(RoundedCornerShape(2.dp)),
                                color = quotaStatusColor(weekly.statusLevel),
                                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            )
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = if (uiState.isRefreshingQuota) {
                                    stringResource(com.agymobile.R.string.s25_refreshing_quota)
                                } else {
                                    stringResource(com.agymobile.R.string.s25_quota_tap_to_refresh)
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (uiState.isRefreshingQuota) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(12.dp),
                                    strokeWidth = 1.5.dp,
                                )
                            } else {
                                Icon(
                                    imageVector = AgyIcons.Refresh,
                                    contentDescription = stringResource(com.agymobile.R.string.s25_refresh_quota),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(12.dp),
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
fun defaultDrawerProjects(): List<DrawerProjectItem> = listOf(
    DrawerProjectItem(
        id = "local_default",
        name = stringResource(com.agymobile.R.string.default_workspace_local),
        subtitle = stringResource(com.agymobile.R.string.local_android_sandbox),
        isCloudRemote = false,
    ),
    DrawerProjectItem(
        id = "cloud_linux_official",
        name = stringResource(com.agymobile.R.string.cloud_linux_remote_agent),
        subtitle = "antigravity.google.com",
        isCloudRemote = true,
    ),
)

@Composable
fun defaultDrawerExtensions(): List<DrawerExtensionEntry> = listOf(
    DrawerExtensionEntry(
        id = "token_stats",
        title = stringResource(com.agymobile.R.string.token_stats),
        badge = stringResource(com.agymobile.R.string.realtime),
    ),
)

private val DrawerMoreVertIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "AgyDrawerMoreVert",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(fill = SolidColor(Color.Black)) {
            moveTo(12f, 5.5f); horizontalLineTo(12.01f)
            moveTo(10.5f, 5.5f); lineTo(13.5f, 5.5f); lineTo(13.5f, 8.5f); lineTo(10.5f, 8.5f); close()
            moveTo(10.5f, 10.5f); lineTo(13.5f, 10.5f); lineTo(13.5f, 13.5f); lineTo(10.5f, 13.5f); close()
            moveTo(10.5f, 15.5f); lineTo(13.5f, 15.5f); lineTo(13.5f, 18.5f); lineTo(10.5f, 18.5f); close()
        }
    }.build()
}

private val DrawerScheduleIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "AgyDrawerSchedule",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.9f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(12f, 4f)
            curveTo(16.42f, 4f, 20f, 7.58f, 20f, 12f)
            curveTo(20f, 16.42f, 16.42f, 20f, 12f, 20f)
            curveTo(7.58f, 20f, 4f, 16.42f, 4f, 12f)
            curveTo(4f, 7.58f, 7.58f, 4f, 12f, 4f)
            close()
            moveTo(12f, 7.5f)
            verticalLineTo(12f)
            lineTo(15.5f, 14f)
        }
    }.build()
}

private val DrawerArchiveIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "AgyDrawerArchive",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.9f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(3.5f, 5f)
            horizontalLineTo(20.5f)
            verticalLineTo(9f)
            horizontalLineTo(3.5f)
            close()
            moveTo(5f, 9f)
            verticalLineTo(19f)
            horizontalLineTo(19f)
            verticalLineTo(9f)
            moveTo(10f, 13f)
            horizontalLineTo(14f)
        }
    }.build()
}

private val DrawerSplitPaneIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "AgyDrawerSplitPane",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.9f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(3.5f, 5f)
            horizontalLineTo(20.5f)
            verticalLineTo(19f)
            horizontalLineTo(3.5f)
            close()
            moveTo(12f, 5f)
            verticalLineTo(19f)
        }
    }.build()
}
