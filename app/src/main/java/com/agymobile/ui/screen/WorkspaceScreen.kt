package com.agymobile.ui.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.agymobile.contract.WorkspaceProfile
import com.agymobile.ui.components.AgyIcons
import com.agymobile.ui.components.SectionStatusPill
import com.agymobile.ui.state.AgyFormatters
import com.agymobile.ui.state.AgyUiState
import com.agymobile.ui.state.WorkspaceFileEntry
import com.agymobile.ui.state.WorkspaceFilePreview
import com.agymobile.ui.state.WorkspacePermissionLevel
import com.agymobile.ui.theme.AgyMonoBodyStyle
import com.agymobile.ui.theme.AgyMonoCaptionStyle
import com.agymobile.ui.theme.AgyTheme

@Composable
fun WorkspaceScreen(
    uiState: AgyUiState,
    onSelectOrCreateWorkspace: (displayName: String, rootPath: String) -> Unit,
    onRefreshEntries: () -> Unit,
    onOpenDirectory: (String) -> Unit,
    onNavigateUp: () -> Unit,
    onPreviewFile: (String) -> Unit,
    onDismissPreview: () -> Unit,
    onCreateEntry: (name: String, isDirectory: Boolean, initialContent: String) -> Unit,
    onSelectPermissionLevel: (WorkspacePermissionLevel) -> Unit,
    onRequestExternalDirectory: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val semantic = AgyTheme.semanticColors
    var showWorkspacePicker by remember { mutableStateOf(false) }
    var showCreateEntryDialog by remember { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxSize()) {
        // Workspace header
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            tonalElevation = 1.dp,
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clickable { showWorkspacePicker = true },
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = uiState.activeWorkspace?.displayName ?: stringResource(com.agymobile.R.string.no_workspace_selected),
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Icon(
                                imageVector = AgyIcons.ChevronDown,
                                contentDescription = stringResource(com.agymobile.R.string.switch_workspace),
                                modifier = Modifier.size(16.dp),
                            )
                            if (uiState.activeWorkspace?.isReadOnly == true) {
                                SectionStatusPill(
                                    text = stringResource(com.agymobile.R.string.read_only),
                                    containerColor = semantic.warningContainer,
                                    contentColor = semantic.warningText,
                                )
                            }
                        }
                        Text(
                            text = uiState.activeWorkspace?.rootPath ?: stringResource(com.agymobile.R.string.click_switch_workspace),
                            style = AgyMonoCaptionStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = onRefreshEntries,
                            enabled = uiState.activeWorkspace != null,
                        ) {
                            Icon(
                                imageVector = AgyIcons.Refresh,
                                contentDescription = stringResource(com.agymobile.R.string.refresh_workspace),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        IconButton(
                            onClick = { showCreateEntryDialog = true },
                            enabled = uiState.activeWorkspace != null && !uiState.activeWorkspace.isReadOnly,
                        ) {
                            Icon(
                                imageVector = AgyIcons.Plus,
                                contentDescription = stringResource(com.agymobile.R.string.new_file_or_dir),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }

                // Breadcrumb bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 14.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "/" + uiState.currentRelativeDir.trim('/'),
                        style = AgyMonoCaptionStyle,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (uiState.currentRelativeDir.isNotBlank()) {
                        TextButton(
                            onClick = onNavigateUp,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Icon(
                                imageVector = AgyIcons.ArrowUp,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(stringResource(com.agymobile.R.string.parent_directory), style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }

                HorizontalDivider(color = semantic.subtleDivider)
            }
        }

        WorkspacePermissionSelector(
            selectedLevel = uiState.selectedWorkspacePermission,
            onSelectLevel = onSelectPermissionLevel,
            onRequestExternalDirectory = onRequestExternalDirectory,
        )

        if (!uiState.workspaceError.isNullOrBlank()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = semantic.dangerContainer,
            ) {
                Text(
                    text = uiState.workspaceError,
                    style = MaterialTheme.typography.bodySmall,
                    color = semantic.dangerText,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            when {
                uiState.isWorkspaceLoading -> {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                }

                uiState.activeWorkspace == null -> {
                    Column(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = AgyIcons.Folder,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(36.dp),
                        )
                        Text(stringResource(com.agymobile.R.string.workspace_not_initialized), style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = stringResource(com.agymobile.R.string.workspace_sandbox_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedButton(onClick = { showWorkspacePicker = true }) {
                            Text(stringResource(com.agymobile.R.string.select_or_create_workspace))
                        }
                    }
                }

                uiState.workspaceEntries.isEmpty() -> {
                    Column(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(stringResource(com.agymobile.R.string.current_dir_empty), style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = stringResource(com.agymobile.R.string.current_dir_empty_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(
                            items = uiState.workspaceEntries,
                            key = { it.relativePath },
                        ) { entry ->
                            WorkspaceEntryRow(
                                entry = entry,
                                onClick = {
                                    if (entry.isDirectory) {
                                        onOpenDirectory(entry.relativePath)
                                    } else {
                                        onPreviewFile(entry.relativePath)
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    uiState.selectedFilePreview?.let { preview ->
        FilePreviewBottomSheet(
            preview = preview,
            onDismiss = onDismissPreview,
        )
    }

    if (showWorkspacePicker) {
        WorkspaceSwitcherDialog(
            workspaces = uiState.workspaces,
            activeWorkspace = uiState.activeWorkspace,
            onSelectExisting = { ws ->
                onSelectOrCreateWorkspace(ws.displayName, ws.rootPath)
                showWorkspacePicker = false
            },
            onCreateNew = { name, path ->
                onSelectOrCreateWorkspace(name, path)
                showWorkspacePicker = false
            },
            onDismiss = { showWorkspacePicker = false },
        )
    }

    if (showCreateEntryDialog) {
        CreateWorkspaceEntryDialog(
            onCreate = { name, isDir, content ->
                onCreateEntry(name, isDir, content)
                showCreateEntryDialog = false
            },
            onDismiss = { showCreateEntryDialog = false },
        )
    }
}

@Composable
private fun WorkspacePermissionSelector(
    selectedLevel: WorkspacePermissionLevel,
    onSelectLevel: (WorkspacePermissionLevel) -> Unit,
    onRequestExternalDirectory: () -> Unit,
) {
    val semantic = AgyTheme.semanticColors
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 1.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(com.agymobile.R.string.workspace_permission),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            )

            val entries: List<Pair<WorkspacePermissionLevel, String>> = listOf(
                WorkspacePermissionLevel.SANDBOX_READ_ONLY to stringResource(com.agymobile.R.string.sandbox_read_only_desc),
                WorkspacePermissionLevel.SANDBOX_STANDARD_READ_WRITE to stringResource(com.agymobile.R.string.sandbox_rw_desc),
                WorkspacePermissionLevel.EXTERNAL_DIRECTORY_SAF to stringResource(com.agymobile.R.string.external_saf_desc),
            )
            entries.forEach { (level, description) ->
                val selected = level == selectedLevel
                val isReadOnly = level == WorkspacePermissionLevel.SANDBOX_READ_ONLY
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable {
                            if (level == WorkspacePermissionLevel.EXTERNAL_DIRECTORY_SAF) {
                                onRequestExternalDirectory()
                            } else {
                                onSelectLevel(level)
                            }
                        },
                    shape = RoundedCornerShape(10.dp),
                    color = if (selected) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainer
                    },
                    border = BorderStroke(
                        1.dp,
                        if (selected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.outlineVariant
                        },
                    ),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = if (selected) AgyIcons.Check else when {
                                isReadOnly -> AgyIcons.ShieldAlert
                                level == WorkspacePermissionLevel.EXTERNAL_DIRECTORY_SAF -> AgyIcons.Folder
                                else -> AgyIcons.Terminal
                            },
                            contentDescription = null,
                            tint = if (selected) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else if (isReadOnly) {
                                semantic.warningText
                            } else {
                                MaterialTheme.colorScheme.secondary
                            },
                            modifier = Modifier.size(18.dp),
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            Text(
                                text = level.label,
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            )
                            Text(
                                text = description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            if (selectedLevel == WorkspacePermissionLevel.EXTERNAL_DIRECTORY_SAF) {
                Text(
                    text = stringResource(com.agymobile.R.string.saf_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = semantic.warningText,
                )
            }
        }
    }
}

@Composable
private fun WorkspaceEntryRow(
    entry: WorkspaceFileEntry,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = if (entry.isDirectory) AgyIcons.Folder else AgyIcons.FileCode,
                    contentDescription = null,
                    tint = if (entry.isDirectory) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.secondary
                    },
                    modifier = Modifier.size(20.dp),
                )
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = entry.name,
                        style = AgyMonoBodyStyle.copy(fontWeight = FontWeight.Medium),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = if (entry.isDirectory) stringResource(com.agymobile.R.string.directory) else AgyFormatters.formatByteSize(entry.sizeBytes),
                        style = AgyMonoCaptionStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (!entry.isDirectory) {
                Text(
                    text = stringResource(com.agymobile.R.string.preview),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FilePreviewBottomSheet(
    preview: WorkspaceFilePreview,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val semantic = AgyTheme.semanticColors
    val clipboardManager = LocalClipboardManager.current
    val lines = remember(preview.content) { preview.content.lines() }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = preview.relativePath,
                        style = AgyMonoBodyStyle.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(com.agymobile.R.string.read_only_preview, AgyFormatters.formatByteSize(preview.totalBytes)) +
                            if (preview.isTruncated) stringResource(com.agymobile.R.string.truncated_suffix) else "",
                        style = AgyMonoCaptionStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(
                    onClick = { clipboardManager.setText(AnnotatedString(preview.content)) },
                ) {
                    Icon(
                        imageVector = AgyIcons.Copy,
                        contentDescription = stringResource(com.agymobile.R.string.copy_file_content),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            if (!preview.errorMessage.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = semantic.dangerContainer,
                ) {
                    Text(
                        text = preview.errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = semantic.dangerText,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            } else {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 160.dp, max = 440.dp),
                    shape = RoundedCornerShape(10.dp),
                    color = semantic.codeSurface,
                    border = BorderStroke(1.dp, semantic.codeBorder),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .horizontalScroll(rememberScrollState())
                            .padding(10.dp),
                    ) {
                        lines.forEachIndexed { idx, line ->
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(
                                    text = "${idx + 1}".padStart(4, ' '),
                                    style = AgyMonoCaptionStyle,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                )
                                Text(
                                    text = line,
                                    style = AgyMonoBodyStyle,
                                    color = semantic.codeText,
                                    softWrap = false,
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
private fun WorkspaceSwitcherDialog(
    workspaces: List<WorkspaceProfile>,
    activeWorkspace: WorkspaceProfile?,
    onSelectExisting: (WorkspaceProfile) -> Unit,
    onCreateNew: (displayName: String, rootPath: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var nameDraft by remember { mutableStateOf("") }
    var pathDraft by remember { mutableStateOf(activeWorkspace?.rootPath ?: "") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(com.agymobile.R.string.switch_or_create_workspace), style = MaterialTheme.typography.titleMedium) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (workspaces.isNotEmpty()) {
                    Text(
                        text = stringResource(com.agymobile.R.string.existing_workspaces),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    workspaces.forEach { ws ->
                        val isCurrent = ws.id == activeWorkspace?.id
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onSelectExisting(ws) },
                            shape = RoundedCornerShape(8.dp),
                            color = if (isCurrent) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainer
                            },
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text(ws.displayName, style = MaterialTheme.typography.labelLarge)
                                Text(ws.rootPath, style = AgyMonoCaptionStyle)
                            }
                        }
                    }
                    HorizontalDivider()
                }

                Text(
                    text = stringResource(com.agymobile.R.string.new_or_open_path),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = nameDraft,
                    onValueChange = { nameDraft = it },
                    label = { Text(stringResource(com.agymobile.R.string.workspace_name)) },
                    placeholder = { Text("demo-project") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = pathDraft,
                    onValueChange = { pathDraft = it },
                    label = { Text(stringResource(com.agymobile.R.string.sandbox_path)) },
                    placeholder = { Text("/data/user/0/com.agymobile/files/workspaces/demo") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onCreateNew(nameDraft, pathDraft) },
                enabled = nameDraft.isNotBlank() && pathDraft.isNotBlank(),
            ) {
                Text(stringResource(com.agymobile.R.string.create_and_switch))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(com.agymobile.R.string.close))
            }
        },
    )
}

@Composable
private fun CreateWorkspaceEntryDialog(
    onCreate: (name: String, isDirectory: Boolean, initialContent: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var isDirectory by remember { mutableStateOf(false) }
    var content by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(com.agymobile.R.string.create_in_current_dir), style = MaterialTheme.typography.titleMedium) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = !isDirectory,
                        onClick = { isDirectory = false },
                        label = { Text(stringResource(com.agymobile.R.string.file)) },
                    )
                    FilterChip(
                        selected = isDirectory,
                        onClick = { isDirectory = true },
                        label = { Text(stringResource(com.agymobile.R.string.directory)) },
                    )
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(if (isDirectory) stringResource(com.agymobile.R.string.dir_name) else stringResource(com.agymobile.R.string.file_name)) },
                    placeholder = { Text(if (isDirectory) "src" else "notes.md") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!isDirectory) {
                    OutlinedTextField(
                        value = content,
                        onValueChange = { content = it },
                        label = { Text(stringResource(com.agymobile.R.string.initial_content_optional)) },
                        minLines = 3,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onCreate(name, isDirectory, content) },
                enabled = name.isNotBlank(),
            ) {
                Text(stringResource(com.agymobile.R.string.create))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(com.agymobile.R.string.cancel))
            }
        },
    )
}
