package com.agymobile.ui.screen

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.agymobile.contract.AgyProcessState
import com.agymobile.contract.AttachmentKind
import com.agymobile.contract.AuthState
import com.agymobile.contract.ForegroundServiceState
import com.agymobile.contract.ReasoningEffort
import com.agymobile.contract.StepState
import com.agymobile.ui.components.AgyIcons
import com.agymobile.ui.components.ComposerAttachmentStrip
import com.agymobile.ui.components.ComposerAttachmentUiItem
import com.agymobile.ui.components.MarkdownText
import com.agymobile.ui.components.ProcessStatusDot
import com.agymobile.ui.components.SectionStatusPill
import com.agymobile.ui.components.SlashCommandSuggestionPopup
import com.agymobile.ui.components.extractSlashQuery
import com.agymobile.ui.components.formatWorkspaceFileSize
import com.agymobile.ui.components.rememberLocalizedBuiltinSlashCommands
import com.agymobile.ui.state.AgentPermissionPreset
import com.agymobile.ui.state.AgyFormatters
import com.agymobile.ui.state.AgyUiState
import com.agymobile.ui.state.ChatMessageItem
import com.agymobile.ui.state.WorkspaceFileEntry
import com.agymobile.ui.theme.AgyMonoBodyStyle
import com.agymobile.ui.theme.AgyMonoCaptionStyle
import com.agymobile.ui.theme.AgyTheme
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
fun ChatScreen(
    uiState: AgyUiState,
    onComposerChange: (String) -> Unit,
    onSend: () -> Unit,
    onQuickPrompt: (String) -> Unit,
    onInterruptTurn: () -> Unit,
    onNewConversation: () -> Unit,
    onTerminateSession: () -> Unit,
    onSelectModel: (String) -> Unit,
    onSelectEffort: (ReasoningEffort) -> Unit,
    onRefreshModels: () -> Unit,
    onOpenTokenSheet: () -> Unit,
    onNavigateToAuth: () -> Unit,
    onNavigateToWorkspace: () -> Unit,
    onEditAndResend: (String) -> Unit = { onComposerChange(it) },
    onRegenerateLast: () -> Unit = {},
    onOpenPermissionSheet: () -> Unit = {},
    onDismissPermissionSheet: () -> Unit = {},
    onSelectPermissionPreset: (AgentPermissionPreset) -> Unit = {},
    onOpenExecutionEnvSheet: () -> Unit = {},
    onDismissExecutionEnvSheet: () -> Unit = {},
    onSelectActiveSshHost: (String?) -> Unit = {},
    onNavigateToSshManager: () -> Unit = {},
    onNavigateToConnections: () -> Unit = {},
    onOpenModelSheet: () -> Unit = {},
    onCopyFeedback: (String) -> Unit = {},
    onOpenOfficialCloudLinux: () -> Unit = {},
    onPickAttachment: () -> Unit = {},
    onRemoveStagedAttachment: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var showStderrPanel by remember { mutableStateOf(false) }

    val showScrollToBottom by remember {
        derivedStateOf {
            val total = uiState.messages.size
            if (total == 0) {
                false
            } else {
                val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                lastVisible < total - 2
            }
        }
    }

    val lastMessageKey = uiState.messages.lastOrNull()?.let { last ->
        when (last) {
            is ChatMessageItem.AgentMessage -> "${last.id}:${last.content.length}"
            is ChatMessageItem.ThinkingStep -> "${last.id}:${last.content.length}"
            is ChatMessageItem.ToolStep -> "${last.id}:${last.state}:${last.output?.length ?: 0}"
            is ChatMessageItem.User -> last.id
            is ChatMessageItem.SystemNotice -> last.id
        }
    }

    LaunchedEffect(uiState.messages.size, lastMessageKey) {
        if (uiState.messages.isNotEmpty()) {
            val lastIndex = uiState.messages.lastIndex
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            if (lastIndex - lastVisible <= 4 || uiState.isTurnStreaming) {
                listState.animateScrollToItem(lastIndex)
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars)),
    ) {
        val showActiveProcessStrip = uiState.processState is AgyProcessState.Running ||
            uiState.processState is AgyProcessState.Starting ||
            uiState.processState is AgyProcessState.Failed ||
            uiState.foregroundServiceState is ForegroundServiceState.StreamingTurn
        if (showActiveProcessStrip) {
            ChatProcessStatusStrip(
                uiState = uiState,
                onTerminateSession = onTerminateSession,
            )
        }

        if (uiState.authState is AuthState.Unauthenticated || uiState.authState is AuthState.Error) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onNavigateToAuth),
                color = AgyTheme.semanticColors.warningContainer,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (uiState.authState is AuthState.Error) {
                            stringResource(com.agymobile.R.string.auth_error_banner, uiState.authState.message)
                        } else {
                            stringResource(com.agymobile.R.string.not_logged_in_banner)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = AgyTheme.semanticColors.warningText,
                        modifier = Modifier.weight(1f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(com.agymobile.R.string.go_login),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = AgyTheme.semanticColors.warningText,
                    )
                }
            }
        }

        if (uiState.stderrLines.isNotEmpty()) {
            StderrToggleBanner(
                stderrLines = uiState.stderrLines,
                expanded = showStderrPanel,
                onToggle = { showStderrPanel = !showStderrPanel },
            )
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            if (uiState.messages.isEmpty()) {
                EmptyConversationPlaceholder(
                    uiState = uiState,
                    onQuickPrompt = onQuickPrompt,
                    onNavigateToWorkspace = onNavigateToWorkspace,
                    modifier = Modifier.align(Alignment.Center),
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    itemsIndexed(
                        items = uiState.messages,
                        key = { index, item -> "${item.id}#$index" },
                    ) { _, message ->
                        ChatMessageRow(
                            item = message,
                            onNavigateToAuth = onNavigateToAuth,
                            onEditAndResend = onEditAndResend,
                            onRegenerateLast = onRegenerateLast,
                            onCopyFeedback = onCopyFeedback,
                        )
                    }
                }
            }

            // Smooth "Scroll to bottom" floating button
            androidx.compose.animation.AnimatedVisibility(
                visible = showScrollToBottom,
                enter = fadeIn() + scaleIn(
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                ),
                exit = fadeOut() + scaleOut(),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 14.dp, bottom = 12.dp),
            ) {
                SmallFloatingActionButton(
                    onClick = {
                        scope.launch {
                            if (uiState.messages.isNotEmpty()) {
                                listState.animateScrollToItem(uiState.messages.lastIndex)
                            }
                        }
                    },
                    shape = CircleShape,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ) {
                    Icon(
                        imageVector = AgyIcons.ArrowDown,
                        contentDescription = stringResource(com.agymobile.R.string.scroll_to_bottom),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        ChatComposerBar(
            uiState = uiState,
            onComposerChange = onComposerChange,
            onSend = onSend,
            onQuickPrompt = onQuickPrompt,
            onInterruptTurn = onInterruptTurn,
            onNewConversation = onNewConversation,
            onNavigateToWorkspace = onNavigateToWorkspace,
            onOpenPermissionSheet = onOpenPermissionSheet,
            onOpenExecutionEnvSheet = onOpenExecutionEnvSheet,
            onNavigateToConnections = onNavigateToConnections,
            onOpenModelSheet = onOpenModelSheet,
            onOpenTokenSheet = onOpenTokenSheet,
            onPickAttachment = onPickAttachment,
            onRemoveStagedAttachment = onRemoveStagedAttachment,
        )
    }

    if (uiState.isPermissionModeSheetVisible) {
        PermissionModeQuickSheet(
            selectedPreset = uiState.selectedPermissionPreset,
            onSelectPreset = onSelectPermissionPreset,
            onDismiss = onDismissPermissionSheet,
        )
    }

    if (uiState.isExecutionEnvSheetVisible) {
        ExecutionEnvironmentQuickSheet(
            uiState = uiState,
            onSelectHost = onSelectActiveSshHost,
            onOpenOfficialCloudLinux = {
                onDismissExecutionEnvSheet()
                onOpenOfficialCloudLinux()
            },
            onManageSshHosts = onNavigateToSshManager,
            onDismiss = onDismissExecutionEnvSheet,
        )
    }
}

@Composable
private fun ChatProcessStatusStrip(
    uiState: AgyUiState,
    onTerminateSession: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ProcessStatusDot(processState = uiState.processState)
                    val convId = uiState.conversationId
                    if (!convId.isNullOrBlank()) {
                        Text(
                            text = stringResource(com.agymobile.R.string.conversation_id_prefix, convId.take(8)),
                            style = AgyMonoCaptionStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (uiState.foregroundServiceState is ForegroundServiceState.StreamingTurn) {
                        Text(
                            text = stringResource(com.agymobile.R.string.foreground_keep_alive),
                            style = MaterialTheme.typography.labelSmall,
                            color = AgyTheme.semanticColors.streamingAccent,
                        )
                    }
                }

                if (uiState.processState is AgyProcessState.Running) {
                    TextButton(
                        onClick = onTerminateSession,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text(stringResource(com.agymobile.R.string.terminate_process), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            HorizontalDivider(color = AgyTheme.semanticColors.subtleDivider)
        }
    }
}

@Composable
private fun StderrToggleBanner(
    stderrLines: List<String>,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val semantic = AgyTheme.semanticColors
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = semantic.codeSurface,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggle)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(com.agymobile.R.string.stderr_log_header, stderrLines.size),
                    style = AgyMonoCaptionStyle,
                    color = semantic.warningText,
                )
                Icon(
                    imageVector = if (expanded) AgyIcons.ChevronUp else AgyIcons.ChevronDown,
                    contentDescription = null,
                    tint = semantic.warningText,
                    modifier = Modifier.size(16.dp),
                )
            }
            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    stderrLines.takeLast(8).forEach { line ->
                        Text(
                            text = line,
                            style = AgyMonoCaptionStyle,
                            color = semantic.codeText,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            HorizontalDivider(color = semantic.codeBorder)
        }
    }
}

@Composable
private fun EmptyConversationPlaceholder(
    uiState: AgyUiState,
    onQuickPrompt: (String) -> Unit,
    onNavigateToWorkspace: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = AgyIcons.Terminal,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(36.dp),
        )
        Text(
            text = stringResource(com.agymobile.R.string.empty_placeholder_title),
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            text = uiState.activeWorkspace?.let {
                stringResource(com.agymobile.R.string.current_workspace, it.displayName, it.rootPath)
            } ?: stringResource(com.agymobile.R.string.select_workspace_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = false,
                onClick = { onQuickPrompt("请列出并概括当前工作区的文件结构。") },
                label = { Text(stringResource(com.agymobile.R.string.explore_workspace), style = MaterialTheme.typography.labelMedium) },
            )
            FilterChip(
                selected = false,
                onClick = onNavigateToWorkspace,
                label = { Text(stringResource(com.agymobile.R.string.browse_files), style = MaterialTheme.typography.labelMedium) },
            )
        }
    }
}

@Composable
private fun ChatMessageRow(
    item: ChatMessageItem,
    onNavigateToAuth: () -> Unit,
    onEditAndResend: (String) -> Unit,
    onRegenerateLast: () -> Unit,
    onCopyFeedback: (String) -> Unit,
) {
    when (item) {
        is ChatMessageItem.User -> UserBubble(
            item = item,
            onEditAndResend = onEditAndResend,
            onCopyFeedback = onCopyFeedback,
        )

        is ChatMessageItem.ThinkingStep -> ThinkingStepCard(item)
        is ChatMessageItem.AgentMessage -> AgentMessageCard(
            item = item,
            onRegenerate = onRegenerateLast,
            onCopyFeedback = onCopyFeedback,
        )

        is ChatMessageItem.ToolStep -> ToolStepCard(
            item = item,
            onCopyFeedback = onCopyFeedback,
        )

        is ChatMessageItem.SystemNotice -> SystemNoticeRow(
            item = item,
            onNavigateToAuth = onNavigateToAuth,
        )
    }
}

@Composable
private fun UserBubble(
    item: ChatMessageItem.User,
    onEditAndResend: (String) -> Unit,
    onCopyFeedback: (String) -> Unit,
) {
    val semantic = AgyTheme.semanticColors
    val clipboardManager = LocalClipboardManager.current
    var showActions by remember(item.id) { mutableStateOf(false) }
    val copiedQuestion = stringResource(com.agymobile.R.string.copied_question)

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Surface(
            modifier = Modifier
                .widthIn(max = 316.dp)
                .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 4.dp, bottomStart = 16.dp, bottomEnd = 16.dp))
                .clickable { showActions = !showActions },
            shape = RoundedCornerShape(topStart = 16.dp, topEnd = 4.dp, bottomStart = 16.dp, bottomEnd = 16.dp),
            color = semantic.userBubbleContainer,
        ) {
            SelectionContainer {
                Text(
                    text = item.text,
                    style = MaterialTheme.typography.bodyLarge,
                    color = semantic.userBubbleContent,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(end = 4.dp),
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable {
                        clipboardManager.setText(AnnotatedString(item.text))
                        onCopyFeedback(copiedQuestion)
                    }
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = AgyIcons.Copy,
                    contentDescription = stringResource(com.agymobile.R.string.copy_question),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(13.dp),
                )
                Text(
                    text = stringResource(com.agymobile.R.string.copy),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable { onEditAndResend(item.text) }
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = AgyIcons.Edit,
                    contentDescription = stringResource(com.agymobile.R.string.edit_resend),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(13.dp),
                )
                Text(
                    text = stringResource(com.agymobile.R.string.edit_resend),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ThinkingStepCard(item: ChatMessageItem.ThinkingStep) {
    val semantic = AgyTheme.semanticColors
    var expanded by remember(item.id) { mutableStateOf(item.isStreaming) }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = semantic.thinkingContainer,
        border = BorderStroke(1.dp, semantic.thinkingBorder),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (item.isStreaming) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(13.dp),
                            strokeWidth = 2.dp,
                            color = semantic.thinkingAccent,
                        )
                    }
                    Text(
                        text = if (item.isStreaming) {
                            stringResource(com.agymobile.R.string.agent_thinking)
                        } else {
                            stringResource(com.agymobile.R.string.agent_thought_process)
                        },
                        style = MaterialTheme.typography.labelMedium.copy(fontStyle = FontStyle.Italic),
                        color = semantic.thinkingAccent,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (item.durationSeconds != null) {
                        Text(
                            text = AgyFormatters.formatDurationSeconds(item.durationSeconds),
                            style = AgyMonoCaptionStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(
                        imageVector = if (expanded) AgyIcons.ChevronUp else AgyIcons.ChevronDown,
                        contentDescription = null,
                        tint = semantic.thinkingAccent,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            AnimatedVisibility(visible = expanded && item.content.isNotBlank()) {
                SelectionContainer {
                    Text(
                        text = item.content,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun AgentMessageCard(
    item: ChatMessageItem.AgentMessage,
    onRegenerate: () -> Unit,
    onCopyFeedback: (String) -> Unit,
) {
    val semantic = AgyTheme.semanticColors
    val clipboardManager = LocalClipboardManager.current
    val copiedCodeBlock = stringResource(com.agymobile.R.string.copied_code_block)
    val copiedFullText = stringResource(com.agymobile.R.string.copied_full_text)

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(topStart = 4.dp, topEnd = 14.dp, bottomStart = 14.dp, bottomEnd = 14.dp),
        color = semantic.agentCardContainer,
        border = BorderStroke(1.dp, semantic.agentCardBorder),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = stringResource(com.agymobile.R.string.app_name),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.primary,
                    )
                    if (item.isStreaming) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(12.dp),
                            strokeWidth = 1.8.dp,
                            color = semantic.streamingAccent,
                        )
                        Text(
                            text = stringResource(com.agymobile.R.string.outputting),
                            style = MaterialTheme.typography.labelSmall,
                            color = semantic.streamingAccent,
                        )
                    }
                }
            }

            if (item.content.isEmpty() && item.isStreaming) {
                Text(
                    text = "▍",
                    style = AgyMonoBodyStyle,
                    color = semantic.streamingAccent,
                )
            } else {
                SelectionContainer {
                    MarkdownText(
                        markdown = item.content,
                        isStreaming = item.isStreaming,
                        onCodeCopied = { onCopyFeedback(copiedCodeBlock) },
                    )
                }
            }

            HorizontalDivider(color = semantic.subtleDivider)

            // Footer: Copy full text, Regenerate, plus duration / step tokens / cache hit rate
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable {
                                clipboardManager.setText(AnnotatedString(item.content))
                                onCopyFeedback(copiedFullText)
                            }
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = AgyIcons.Copy,
                            contentDescription = stringResource(com.agymobile.R.string.copy_full_text),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = stringResource(com.agymobile.R.string.copy_full_text),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    if (!item.isStreaming) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(onClick = onRegenerate)
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = AgyIcons.Refresh,
                                contentDescription = stringResource(com.agymobile.R.string.regenerate),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(13.dp),
                            )
                            Text(
                                text = stringResource(com.agymobile.R.string.regenerate),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                if (item.durationSeconds != null || item.stepUsage != null) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        item.durationSeconds?.let { dur ->
                            Text(
                                text = AgyFormatters.formatDurationSeconds(dur),
                                style = AgyMonoCaptionStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        item.stepUsage?.let { u ->
                            Text(
                                text = "${AgyFormatters.formatTokenCount(u.totalTokens)} · ${
                                    AgyFormatters.formatCacheHitRatePercent(u.cacheHitRate)
                                }",
                                style = AgyMonoCaptionStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolStepCard(
    item: ChatMessageItem.ToolStep,
    onCopyFeedback: (String) -> Unit,
) {
    val semantic = AgyTheme.semanticColors
    val clipboardManager = LocalClipboardManager.current
    var expanded by remember(item.id) { mutableStateOf(item.errorMessage != null) }
    var fullScreenOutputTitle by remember(item.id) { mutableStateOf<String?>(null) }
    var fullScreenOutputBody by remember(item.id) { mutableStateOf<String?>(null) }
    val copiedToolParams = stringResource(com.agymobile.R.string.copied_tool_params)
    val copiedToolOutput = stringResource(com.agymobile.R.string.copied_tool_output)
    val copiedFullOutput = stringResource(com.agymobile.R.string.copied_full_output)
    val fullScreenOutputTitleForThisTool = stringResource(com.agymobile.R.string.tool_output_title, item.toolName)

    val hasError = !item.errorMessage.isNullOrBlank()
    val statusColor = when {
        hasError -> semantic.dangerText
        item.state == StepState.ACTIVE -> semantic.streamingAccent
        else -> semantic.cacheHitGoodText
    }
    val statusContainer = when {
        hasError -> semantic.dangerContainer
        item.state == StepState.ACTIVE -> MaterialTheme.colorScheme.secondaryContainer
        else -> semantic.cacheHitGoodContainer
    }
    val statusText = when {
        hasError -> stringResource(com.agymobile.R.string.failed)
        item.state == StepState.ACTIVE -> stringResource(com.agymobile.R.string.executing)
        else -> stringResource(com.agymobile.R.string.done)
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = semantic.toolContainer,
        border = BorderStroke(1.dp, if (hasError) semantic.dangerText.copy(alpha = 0.45f) else semantic.toolBorder),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 11.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = AgyIcons.Terminal,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = item.toolName,
                        style = AgyMonoBodyStyle.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    SectionStatusPill(
                        text = statusText,
                        containerColor = statusContainer,
                        contentColor = statusColor,
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (item.durationSeconds != null) {
                        Text(
                            text = AgyFormatters.formatDurationSeconds(item.durationSeconds),
                            style = AgyMonoCaptionStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(
                        imageVector = if (expanded) AgyIcons.ChevronUp else AgyIcons.ChevronDown,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 11.dp, end = 11.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (!item.parametersJson.isNullOrBlank()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(com.agymobile.R.string.params_json),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = stringResource(com.agymobile.R.string.copy),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .clickable {
                                        clipboardManager.setText(AnnotatedString(item.parametersJson))
                                        onCopyFeedback(copiedToolParams)
                                    }
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = semantic.codeSurface,
                            border = BorderStroke(1.dp, semantic.codeBorder),
                        ) {
                            Text(
                                text = item.parametersJson,
                                style = AgyMonoCaptionStyle,
                                color = semantic.codeText,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(8.dp),
                            )
                        }
                    }

                    if (!item.output.isNullOrBlank()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(com.agymobile.R.string.output_result_chars, item.output.length),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(
                                    text = stringResource(com.agymobile.R.string.view_fullscreen),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .clickable {
                                            fullScreenOutputTitle = fullScreenOutputTitleForThisTool
                                            fullScreenOutputBody = item.output
                                        }
                                        .padding(horizontal = 4.dp, vertical = 2.dp),
                                )
                                Text(
                                    text = stringResource(com.agymobile.R.string.copy),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .clickable {
                                            clipboardManager.setText(AnnotatedString(item.output))
                                            onCopyFeedback(copiedToolOutput)
                                        }
                                        .padding(horizontal = 4.dp, vertical = 2.dp),
                                )
                            }
                        }
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = semantic.codeSurface,
                            border = BorderStroke(1.dp, semantic.codeBorder),
                        ) {
                            Text(
                                text = item.output.take(1_500),
                                style = AgyMonoCaptionStyle,
                                color = semantic.codeText,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(8.dp),
                            )
                        }
                    }

                    if (!item.errorMessage.isNullOrBlank()) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = semantic.dangerContainer,
                        ) {
                            Text(
                                text = listOfNotNull(item.errorType, item.errorMessage).joinToString(": "),
                                style = AgyMonoCaptionStyle,
                                color = semantic.dangerText,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(8.dp),
                            )
                        }
                    }

                    if (item.subagents.isNotEmpty()) {
                        Text(
                            text = stringResource(com.agymobile.R.string.subagents_count, item.subagents.size),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        item.subagents.forEach { sub ->
                            Text(
                                text = "• ${sub.role ?: sub.typeName ?: "subagent"} (${sub.conversationId?.take(8) ?: "--"})",
                                style = AgyMonoCaptionStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }

    if (fullScreenOutputBody != null) {
        AlertDialog(
            onDismissRequest = {
                fullScreenOutputTitle = null
                fullScreenOutputBody = null
            },
            title = {
                Text(
                    text = fullScreenOutputTitle ?: stringResource(com.agymobile.R.string.tool_output_detail),
                    style = MaterialTheme.typography.titleMedium,
                )
            },
            text = {
                SelectionContainer {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 420.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        Text(
                            text = fullScreenOutputBody.orEmpty(),
                            style = AgyMonoCaptionStyle,
                            color = semantic.codeText,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        clipboardManager.setText(AnnotatedString(fullScreenOutputBody.orEmpty()))
                        onCopyFeedback(copiedFullOutput)
                        fullScreenOutputTitle = null
                        fullScreenOutputBody = null
                    },
                ) {
                    Text(stringResource(com.agymobile.R.string.copy_all))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        fullScreenOutputTitle = null
                        fullScreenOutputBody = null
                    },
                ) {
                    Text(stringResource(com.agymobile.R.string.close))
                }
            },
        )
    }
}

@Composable
private fun SystemNoticeRow(
    item: ChatMessageItem.SystemNotice,
    onNavigateToAuth: () -> Unit,
) {
    val semantic = AgyTheme.semanticColors
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = if (item.isError) semantic.dangerContainer else MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(
            1.dp,
            if (item.isError) semantic.dangerText.copy(alpha = 0.4f) else MaterialTheme.colorScheme.outlineVariant,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = if (item.isError) semantic.dangerText else MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = item.detail,
                style = AgyMonoCaptionStyle,
                color = if (item.isError) semantic.dangerText else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (item.isError) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(
                        onClick = onNavigateToAuth,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = stringResource(com.agymobile.R.string.go_login_proxy_settings),
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = semantic.dangerText,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatComposerBar(
    uiState: AgyUiState,
    onComposerChange: (String) -> Unit,
    onSend: () -> Unit,
    onQuickPrompt: (String) -> Unit,
    onInterruptTurn: () -> Unit,
    onNewConversation: () -> Unit,
    onNavigateToWorkspace: () -> Unit,
    onOpenPermissionSheet: () -> Unit,
    onOpenExecutionEnvSheet: () -> Unit,
    onNavigateToConnections: () -> Unit,
    onOpenModelSheet: () -> Unit,
    onOpenTokenSheet: () -> Unit,
    onPickAttachment: () -> Unit,
    onRemoveStagedAttachment: (String) -> Unit,
) {
    val slashQuery = remember(uiState.composerInput) {
        extractSlashQuery(uiState.composerInput)
    }
    val localizedBuiltins = rememberLocalizedBuiltinSlashCommands()
    val mergedSlashSuggestions = remember(uiState.slashSuggestions, localizedBuiltins) {
        val localizedByCmd = localizedBuiltins.associateBy { it.command.lowercase(Locale.US) }
        val seen = LinkedHashSet<String>()
        buildList {
            for (item in uiState.slashSuggestions) {
                val key = item.command.trim().lowercase(Locale.US)
                if (seen.add(key)) {
                    add(localizedByCmd[key] ?: item)
                }
            }
            for (builtin in localizedBuiltins) {
                val key = builtin.command.trim().lowercase(Locale.US)
                if (seen.add(key)) {
                    add(builtin)
                }
            }
        }
    }
    val stagedAttachmentUiItems = remember(uiState.stagedAttachments) {
        uiState.stagedAttachments.map { att ->
            ComposerAttachmentUiItem(
                id = att.id,
                displayName = att.displayName,
                sizeText = formatWorkspaceFileSize(att.sizeBytes),
                isImage = att.kind == AttachmentKind.IMAGE,
            )
        }
    }
    val atQuery = remember(uiState.composerInput) {
        AgyFormatters.extractAtFileQuery(uiState.composerInput)
    }
    val atFileMatches = remember(atQuery, uiState.workspaceEntries) {
        if (atQuery != null) AgyFormatters.filterWorkspaceFiles(uiState.workspaceEntries, atQuery) else emptyList()
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 1.dp,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Smart Slash Command + Custom Skills / Workflows Autocomplete Popup
            SlashCommandSuggestionPopup(
                query = slashQuery,
                suggestions = mergedSlashSuggestions,
                onSelectSuggestion = { item ->
                    when (item.command.trim().lowercase(Locale.US)) {
                        "/model" -> {
                            onComposerChange("")
                            onOpenModelSheet()
                        }

                        "/clear" -> {
                            onComposerChange("")
                            onNewConversation()
                        }

                        "/status" -> {
                            onComposerChange("")
                            onOpenTokenSheet()
                        }

                        "/projects" -> {
                            onComposerChange("")
                            onNavigateToWorkspace()
                        }

                        "/compact", "/resume" -> {
                            onComposerChange("")
                            onQuickPrompt(item.command)
                        }

                        else -> {
                            onComposerChange("${item.command} ")
                        }
                    }
                },
            )

            // Smart @file Workspace Reference Overlay
            AnimatedVisibility(visible = atQuery != null && atFileMatches.isNotEmpty()) {
                AtFileReferenceOverlay(
                    entries = atFileMatches,
                    onSelectFile = { entry ->
                        onComposerChange(AgyFormatters.replaceAtFileQuery(uiState.composerInput, entry.relativePath))
                    },
                )
            }

            // Staged Chat Attachments Strip
            ComposerAttachmentStrip(
                attachments = stagedAttachmentUiItems,
                onRemoveAttachment = onRemoveStagedAttachment,
            )

            HorizontalDivider(color = AgyTheme.semanticColors.subtleDivider)

            // Layer 1 (upper): single-row horizontal scrollable compact capsule strip (3 capsules)
            val activeSshHost = uiState.activeSshHost
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Capsule 1: Permission Preset
                ComposerCapsule(
                    icon = AgyIcons.Sliders,
                    label = uiState.selectedPermissionPreset.shortLabel,
                    highlighted = false,
                    showChevron = true,
                    onClick = onOpenPermissionSheet,
                )

                // Capsule 2: Execution Environment (Local Sandbox vs SSH Cloud Host)
                ComposerCapsule(
                    icon = if (activeSshHost != null) AgyIcons.Server else AgyIcons.Terminal,
                    label = if (activeSshHost != null) {
                        stringResource(com.agymobile.R.string.ssh_host_label, activeSshHost.name)
                    } else {
                        stringResource(com.agymobile.R.string.local_sandbox)
                    },
                    highlighted = activeSshHost != null,
                    showChevron = true,
                    onClick = onOpenExecutionEnvSheet,
                )

                // Capsule 3: Device Bridge Status
                ComposerCapsule(
                    icon = AgyIcons.Smartphone,
                    label = if (uiState.deviceOptInEnabled) {
                        stringResource(com.agymobile.R.string.device_bridge_on)
                    } else {
                        stringResource(com.agymobile.R.string.device_bridge_off)
                    },
                    highlighted = uiState.deviceOptInEnabled,
                    showChevron = false,
                    onClick = onNavigateToConnections,
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 8.dp, end = 12.dp, bottom = 10.dp, top = 2.dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                IconButton(
                    onClick = onPickAttachment,
                    enabled = !uiState.isTurnStreaming,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = AgyIcons.AttachFile,
                        contentDescription = stringResource(com.agymobile.R.string.v1_composer_attach_cd),
                        tint = if (uiState.stagedAttachments.isNotEmpty()) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(21.dp),
                    )
                }

                OutlinedTextField(
                    value = uiState.composerInput,
                    onValueChange = onComposerChange,
                    modifier = Modifier.weight(1f),
                    placeholder = {
                        Text(
                            text = if (uiState.isTurnStreaming) {
                                stringResource(com.agymobile.R.string.agent_streaming_placeholder)
                            } else {
                                stringResource(com.agymobile.R.string.composer_placeholder)
                            },
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    },
                    maxLines = 5,
                    shape = RoundedCornerShape(14.dp),
                )

                if (uiState.isTurnStreaming) {
                    FilledIconButton(
                        onClick = onInterruptTurn,
                        modifier = Modifier.size(48.dp),
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = AgyTheme.semanticColors.dangerContainer,
                            contentColor = AgyTheme.semanticColors.dangerText,
                        ),
                    ) {
                        Icon(
                            imageVector = AgyIcons.StopSquare,
                            contentDescription = stringResource(com.agymobile.R.string.interrupt_generation),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                } else {
                    FilledIconButton(
                        onClick = onSend,
                        enabled = uiState.composerInput.isNotBlank() || uiState.stagedAttachments.isNotEmpty(),
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = AgyIcons.SendArrow,
                            contentDescription = stringResource(com.agymobile.R.string.send_message),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AtFileReferenceOverlay(
    entries: List<WorkspaceFileEntry>,
    onSelectFile: (WorkspaceFileEntry) -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = stringResource(com.agymobile.R.string.reference_workspace_file),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            )
            HorizontalDivider(color = AgyTheme.semanticColors.subtleDivider)
            entries.forEachIndexed { idx, entry ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelectFile(entry) }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = if (entry.isDirectory) AgyIcons.Folder else AgyIcons.FileCode,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = entry.relativePath,
                        style = AgyMonoCaptionStyle,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (idx < entries.lastIndex) {
                    HorizontalDivider(color = AgyTheme.semanticColors.subtleDivider)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PermissionModeQuickSheet(
    selectedPreset: AgentPermissionPreset,
    onSelectPreset: (AgentPermissionPreset) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(com.agymobile.R.string.permission_mode_title),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = stringResource(com.agymobile.R.string.permission_mode_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            AgentPermissionPreset.entries.forEach { preset ->
                val selected = preset == selectedPreset
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onSelectPreset(preset) },
                    shape = RoundedCornerShape(12.dp),
                    color = if (selected) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainer
                    },
                    border = BorderStroke(
                        1.dp,
                        if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                    ),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(
                                text = preset.title,
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = if (selected) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                            )
                            Text(
                                text = preset.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (selected) {
                                    MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                        if (selected) {
                            Spacer(modifier = Modifier.width(8.dp))
                            Icon(
                                imageVector = AgyIcons.Check,
                                contentDescription = stringResource(com.agymobile.R.string.selected),
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.size(8.dp))
        }
    }
}

@Composable
private fun ComposerCapsule(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    highlighted: Boolean,
    showChevron: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(10.dp),
        color = if (highlighted) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        border = BorderStroke(
            1.dp,
            if (highlighted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (highlighted) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = label,
                style = AgyMonoCaptionStyle.copy(fontWeight = FontWeight.SemiBold),
                color = if (highlighted) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (showChevron) {
                Icon(
                    imageVector = AgyIcons.ChevronDown,
                    contentDescription = null,
                    tint = if (highlighted) {
                        MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.size(12.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExecutionEnvironmentQuickSheet(
    uiState: AgyUiState,
    onSelectHost: (String?) -> Unit,
    onOpenOfficialCloudLinux: () -> Unit,
    onManageSshHosts: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(com.agymobile.R.string.exec_env_quick_switch),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = stringResource(com.agymobile.R.string.exec_env_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            // Option 1: Local Sandbox
            val isLocalSelected = uiState.activeSshHostId == null
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { onSelectHost(null) },
                shape = RoundedCornerShape(12.dp),
                color = if (isLocalSelected) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainer
                },
                border = BorderStroke(
                    1.dp,
                    if (isLocalSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                ),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = AgyIcons.Terminal,
                            contentDescription = null,
                            tint = if (isLocalSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = stringResource(com.agymobile.R.string.local_sandbox),
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = if (isLocalSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = uiState.activeWorkspace?.displayName ?: stringResource(com.agymobile.R.string.default_app_private_workspace),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isLocalSelected) {
                                    MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                    }
                    if (isLocalSelected) {
                        Icon(
                            imageVector = AgyIcons.Check,
                            contentDescription = stringResource(com.agymobile.R.string.selected),
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            // Option 2: Official Cloud Linux (Zero-config)
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClick = onOpenOfficialCloudLinux),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = AgyIcons.Cloud,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = stringResource(com.agymobile.R.string.cloud_linux),
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = stringResource(com.agymobile.R.string.cloud_linux_official_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Icon(
                        imageVector = AgyIcons.ChevronRight,
                        contentDescription = stringResource(com.agymobile.R.string.enter_cloud_linux),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            // Saved private SSH hosts (if any)
            if (uiState.sshHosts.isNotEmpty()) {
                uiState.sshHosts.forEach { host ->
                    val selected = uiState.activeSshHostId == host.id
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onSelectHost(host.id) },
                        shape = RoundedCornerShape(12.dp),
                        color = if (selected) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainer
                        },
                        border = BorderStroke(
                            1.dp,
                            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                        ),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = AgyIcons.Server,
                                    contentDescription = null,
                                    tint = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = stringResource(com.agymobile.R.string.ssh_host_label, host.name),
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                        color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = "${host.username}@${host.host}:${host.port}",
                                        style = AgyMonoCaptionStyle,
                                        color = if (selected) {
                                            MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    )
                                }
                            }
                            if (selected) {
                                Icon(
                                    imageVector = AgyIcons.Check,
                                    contentDescription = stringResource(com.agymobile.R.string.selected),
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }

            TextButton(
                onClick = onManageSshHosts,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = AgyIcons.Plus,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(com.agymobile.R.string.add_or_manage_ssh_hosts))
            }

            Spacer(modifier = Modifier.size(8.dp))
        }
    }
}
