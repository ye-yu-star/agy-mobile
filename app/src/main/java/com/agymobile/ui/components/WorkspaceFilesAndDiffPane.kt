package com.agymobile.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.agymobile.R
import com.agymobile.ui.theme.AgyMonoBodyStyle
import com.agymobile.ui.theme.AgyMonoCaptionStyle
import com.agymobile.ui.theme.AgyTheme
import kotlinx.coroutines.delay
import java.util.Locale

enum class WorkspaceInspectorTab {
    FILES,
    DIFF,
    ARTIFACTS,
}

data class WorkspaceFileUiItem(
    val name: String,
    val relativePath: String,
    val isDirectory: Boolean,
    val sizeText: String,
    val extension: String,
)

data class WorkspacePreviewUiState(
    val relativePath: String,
    val content: String,
    val isBinary: Boolean,
    val isTruncated: Boolean,
    val lineCount: Int,
)

data class DiffLineUiItem(
    val kind: String,
    val oldLineNumber: Int?,
    val newLineNumber: Int?,
    val text: String,
)

data class FileDiffUiItem(
    val relativePath: String,
    val addedLines: Int,
    val removedLines: Int,
    val isNewFile: Boolean,
    val lines: List<DiffLineUiItem>,
)

data class ArtifactUiItem(
    val name: String,
    val relativePath: String,
    val mimeHint: String,
    val sizeText: String,
    val updatedAtText: String,
)

data class BreadcrumbSegment(
    val label: String,
    val relativePath: String,
)

data class DiffSummaryStats(
    val fileCount: Int,
    val totalAdded: Int,
    val totalRemoved: Int,
)

enum class WorkspaceFileVisualKind {
    DIRECTORY,
    CODE,
    MARKDOWN,
    DATA,
    IMAGE,
    WEB,
    PLAIN,
}

const val DIFF_LINE_KIND_CONTEXT = "CONTEXT"
const val DIFF_LINE_KIND_ADDED = "ADDED"
const val DIFF_LINE_KIND_REMOVED = "REMOVED"
const val DIFF_LINE_KIND_HUNK_HEADER = "HUNK_HEADER"

/**
 * Splits a workspace-relative path into clickable breadcrumb segments while normalizing separators
 * and filtering empty or traversal tokens.
 */
fun buildWorkspaceBreadcrumbs(relativePath: String): List<BreadcrumbSegment> {
    val normalized = relativePath.trim().replace('\\', '/')
    if (normalized.isEmpty()) return emptyList()

    val rawSegments = normalized
        .split('/')
        .map { it.trim() }
        .filter { it.isNotEmpty() && it != "." && it != ".." }

    if (rawSegments.isEmpty()) return emptyList()

    val result = ArrayList<BreadcrumbSegment>(rawSegments.size)
    val runningPath = StringBuilder()
    for (segment in rawSegments) {
        if (runningPath.isNotEmpty()) runningPath.append('/')
        runningPath.append(segment)
        result += BreadcrumbSegment(
            label = segment,
            relativePath = runningPath.toString(),
        )
    }
    return result
}

/**
 * Returns the parent workspace-relative path for [relativePath], or empty string at root.
 */
fun parentWorkspacePath(relativePath: String): String {
    val segments = buildWorkspaceBreadcrumbs(relativePath)
    if (segments.size <= 1) return ""
    return segments[segments.size - 2].relativePath
}

/**
 * Formats byte counts into compact human-readable file sizes (B / KB / MB / GB) using US locale
 * so tabular numeric widths stay consistent across locales.
 */
fun formatWorkspaceFileSize(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    val kb = 1024L
    val mb = kb * 1024L
    val gb = mb * 1024L
    return when {
        safe < kb -> "$safe B"
        safe < mb -> String.format(Locale.US, "%.1f KB", safe / kb.toDouble())
        safe < gb -> String.format(Locale.US, "%.1f MB", safe / mb.toDouble())
        else -> String.format(Locale.US, "%.2f GB", safe / gb.toDouble())
    }
}

/**
 * Aggregates file count and added/removed line counts across [diffs].
 */
fun summarizeFileDiffs(diffs: List<FileDiffUiItem>): DiffSummaryStats {
    var added = 0
    var removed = 0
    for (item in diffs) {
        added += item.addedLines.coerceAtLeast(0)
        removed += item.removedLines.coerceAtLeast(0)
    }
    return DiffSummaryStats(
        fileCount = diffs.size,
        totalAdded = added,
        totalRemoved = removed,
    )
}

/**
 * Resolves a concise visual kind for file rows and artifact cards.
 */
fun resolveWorkspaceFileVisualKind(
    isDirectory: Boolean,
    extension: String,
    mimeHint: String = "",
): WorkspaceFileVisualKind {
    if (isDirectory) return WorkspaceFileVisualKind.DIRECTORY
    val ext = extension.trim().removePrefix(".").lowercase(Locale.US)
    val mime = mimeHint.trim().lowercase(Locale.US)
    return when {
        mime.startsWith("image/") || ext in setOf("png", "jpg", "jpeg", "webp", "gif", "svg", "bmp", "ico") ->
            WorkspaceFileVisualKind.IMAGE
        mime.contains("html") || ext in setOf("html", "htm", "css", "scss") ->
            WorkspaceFileVisualKind.WEB
        mime.contains("markdown") || ext in setOf("md", "mdx", "markdown") ->
            WorkspaceFileVisualKind.MARKDOWN
        mime.contains("json") || mime.contains("csv") || mime.contains("xml") || mime.contains("yaml") ||
            ext in setOf("json", "csv", "tsv", "xml", "yaml", "yml", "toml", "properties", "env", "sql") ->
            WorkspaceFileVisualKind.DATA
        ext in setOf(
            "kt", "kts", "java", "py", "js", "jsx", "ts", "tsx", "go", "rs", "c", "cc", "cpp", "h",
            "hpp", "cs", "rb", "php", "swift", "dart", "sh", "bash", "zsh", "ps1", "gradle",
        ) -> WorkspaceFileVisualKind.CODE
        else -> WorkspaceFileVisualKind.PLAIN
    }
}

/**
 * Three-in-one Workspace Files + Unified Diff + Artifacts Inspector Pane aligned with
 * `docs/DESIGN.md` (Precision Zinc/Slate + Mineral Teal, zero pure `#000000`, tabular monospace
 * paths/metrics/code, minimum 44dp touch targets).
 */
@Composable
fun WorkspaceFilesAndDiffPane(
    workspaceName: String,
    currentRelativePath: String,
    files: List<WorkspaceFileUiItem>,
    previewState: WorkspacePreviewUiState?,
    diffs: List<FileDiffUiItem>,
    artifacts: List<ArtifactUiItem>,
    selectedTab: WorkspaceInspectorTab = WorkspaceInspectorTab.FILES,
    isLoading: Boolean = false,
    errorMessage: String? = null,
    onSelectTab: (WorkspaceInspectorTab) -> Unit = {},
    onNavigateToDirectory: (relativePath: String) -> Unit = {},
    onNavigateUp: () -> Unit = {},
    onOpenFile: (relativePath: String) -> Unit = {},
    onClosePreview: () -> Unit = {},
    onQuoteToChat: (relativePath: String) -> Unit = {},
    onOpenArtifact: (ArtifactUiItem) -> Unit = {},
    onRefresh: () -> Unit = {},
    onClose: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val semantic = AgyTheme.semanticColors
    var activeTab by remember(selectedTab) { mutableStateOf(selectedTab) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        // 1. Top Bar: Workspace Header + Refresh/Close + 3-Segment Tab Switcher
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = AgyIcons.Folder,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(1.dp),
                    ) {
                        Text(
                            text = workspaceName.ifBlank { stringResource(R.string.v1_ws_inspector_title) },
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = stringResource(R.string.v1_ws_inspector_title),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    IconButton(
                        onClick = onRefresh,
                        modifier = Modifier.size(44.dp),
                    ) {
                        Icon(
                            imageVector = AgyIcons.Refresh,
                            contentDescription = stringResource(R.string.v1_ws_refresh_cd),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }

                    IconButton(
                        onClick = onClose,
                        modifier = Modifier.size(44.dp),
                    ) {
                        Icon(
                            imageVector = WorkspaceInspectorIcons.Close,
                            contentDescription = stringResource(R.string.v1_ws_close_cd),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                // 3-segment switcher
                WorkspaceInspectorSegmentedBar(
                    activeTab = activeTab,
                    diffCount = diffs.size,
                    artifactCount = artifacts.size,
                    onSelectTab = { tab ->
                        activeTab = tab
                        onSelectTab(tab)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                )
            }
        }

        if (isLoading) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            )
        } else {
            HorizontalDivider(color = semantic.subtleDivider)
        }

        // Optional error banner
        if (!errorMessage.isNullOrBlank()) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                shape = RoundedCornerShape(10.dp),
                color = semantic.dangerContainer,
                border = BorderStroke(1.dp, semantic.dangerText.copy(alpha = 0.4f)),
            ) {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = semantic.dangerText,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                )
            }
        }

        // 2. Main Body
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (previewState != null && activeTab != WorkspaceInspectorTab.DIFF) {
                WorkspaceFilePreviewPane(
                    preview = previewState,
                    onBack = onClosePreview,
                    onQuoteToChat = { onQuoteToChat(previewState.relativePath) },
                )
            } else {
                when (activeTab) {
                    WorkspaceInspectorTab.FILES -> WorkspaceFilesTabContent(
                        currentRelativePath = currentRelativePath,
                        files = files,
                        onNavigateToDirectory = onNavigateToDirectory,
                        onNavigateUp = onNavigateUp,
                        onOpenFile = onOpenFile,
                        onQuoteToChat = onQuoteToChat,
                    )
                    WorkspaceInspectorTab.DIFF -> WorkspaceDiffTabContent(
                        diffs = diffs,
                        onQuoteToChat = onQuoteToChat,
                    )
                    WorkspaceInspectorTab.ARTIFACTS -> WorkspaceArtifactsTabContent(
                        artifacts = artifacts,
                        onOpenArtifact = onOpenArtifact,
                        onQuoteToChat = onQuoteToChat,
                    )
                }
            }
        }
    }
}

@Composable
private fun WorkspaceInspectorSegmentedBar(
    activeTab: WorkspaceInspectorTab,
    diffCount: Int,
    artifactCount: Int,
    onSelectTab: (WorkspaceInspectorTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SegmentedTabButton(
                label = stringResource(R.string.v1_ws_tab_files),
                badgeCount = null,
                selected = activeTab == WorkspaceInspectorTab.FILES,
                onClick = { onSelectTab(WorkspaceInspectorTab.FILES) },
                modifier = Modifier.weight(1f),
            )
            SegmentedTabButton(
                label = stringResource(R.string.v1_ws_tab_diff),
                badgeCount = diffCount.takeIf { it > 0 },
                selected = activeTab == WorkspaceInspectorTab.DIFF,
                onClick = { onSelectTab(WorkspaceInspectorTab.DIFF) },
                modifier = Modifier.weight(1f),
            )
            SegmentedTabButton(
                label = stringResource(R.string.v1_ws_tab_artifacts),
                badgeCount = artifactCount.takeIf { it > 0 },
                selected = activeTab == WorkspaceInspectorTab.ARTIFACTS,
                onClick = { onSelectTab(WorkspaceInspectorTab.ARTIFACTS) },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun SegmentedTabButton(
    label: String,
    badgeCount: Int?,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val containerColor = if (selected) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        Color.Transparent
    }
    val contentColor = if (selected) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val border = if (selected) {
        BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
    } else {
        null
    }

    Surface(
        modifier = modifier
            .defaultMinSize(minHeight = 44.dp)
            .clip(RoundedCornerShape(9.dp))
            .clickable(role = Role.Tab, onClick = onClick),
        shape = RoundedCornerShape(9.dp),
        color = containerColor,
        border = border,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (badgeCount != null) {
                Spacer(modifier = Modifier.width(5.dp))
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = if (selected) {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHighest
                    },
                ) {
                    Text(
                        text = badgeCount.toString(),
                        style = AgyMonoCaptionStyle.copy(fontWeight = FontWeight.SemiBold),
                        color = contentColor,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun WorkspaceFilesTabContent(
    currentRelativePath: String,
    files: List<WorkspaceFileUiItem>,
    onNavigateToDirectory: (String) -> Unit,
    onNavigateUp: () -> Unit,
    onOpenFile: (String) -> Unit,
    onQuoteToChat: (String) -> Unit,
) {
    val semantic = AgyTheme.semanticColors
    val breadcrumbs = remember(currentRelativePath) { buildWorkspaceBreadcrumbs(currentRelativePath) }
    val breadcrumbScroll = rememberScrollState()

    LaunchedEffect(currentRelativePath) {
        breadcrumbScroll.scrollTo(breadcrumbScroll.maxValue)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Breadcrumb bar
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (breadcrumbs.isNotEmpty()) {
                    IconButton(
                        onClick = onNavigateUp,
                        modifier = Modifier.size(44.dp),
                    ) {
                        Icon(
                            imageVector = AgyIcons.ArrowBack,
                            contentDescription = stringResource(R.string.v1_ws_navigate_up_cd),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(breadcrumbScroll),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    BreadcrumbChip(
                        label = stringResource(R.string.v1_ws_breadcrumb_root),
                        isCurrent = breadcrumbs.isEmpty(),
                        onClick = { onNavigateToDirectory("") },
                    )
                    breadcrumbs.forEachIndexed { index, segment ->
                        Icon(
                            imageVector = AgyIcons.ChevronRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                            modifier = Modifier.size(14.dp),
                        )
                        BreadcrumbChip(
                            label = segment.label,
                            isCurrent = index == breadcrumbs.lastIndex,
                            onClick = { onNavigateToDirectory(segment.relativePath) },
                        )
                    }
                }
            }
        }
        HorizontalDivider(color = semantic.subtleDivider)

        if (files.isEmpty()) {
            WorkspaceInspectorEmptyState(
                icon = AgyIcons.Folder,
                title = stringResource(R.string.v1_ws_files_empty_title),
                hint = stringResource(R.string.v1_ws_files_empty_hint),
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(
                    items = files,
                    key = { "${if (it.isDirectory) "d" else "f"}:${it.relativePath}" },
                ) { item ->
                    WorkspaceFileRowCard(
                        item = item,
                        onClick = {
                            if (item.isDirectory) {
                                onNavigateToDirectory(item.relativePath)
                            } else {
                                onOpenFile(item.relativePath)
                            }
                        },
                        onQuoteToChat = { onQuoteToChat(item.relativePath) },
                    )
                }
            }
        }
    }
}

@Composable
private fun BreadcrumbChip(
    label: String,
    isCurrent: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .defaultMinSize(minHeight = 44.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(role = Role.Button, onClick = onClick),
        shape = RoundedCornerShape(8.dp),
        color = if (isCurrent) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
        } else {
            Color.Transparent
        },
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = AgyMonoCaptionStyle.copy(
                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = if (isCurrent) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

@Composable
private fun WorkspaceFileRowCard(
    item: WorkspaceFileUiItem,
    onClick: () -> Unit,
    onQuoteToChat: () -> Unit,
) {
    val visualKind = remember(item.isDirectory, item.extension) {
        resolveWorkspaceFileVisualKind(item.isDirectory, item.extension)
    }
    val extBadge = remember(item.isDirectory, item.extension) {
        if (item.isDirectory) "" else item.extension.trim().removePrefix(".").uppercase(Locale.US).take(6)
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 52.dp)
                .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = if (item.isDirectory) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
            ) {
                Box(
                    modifier = Modifier.size(34.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = iconForVisualKind(visualKind),
                        contentDescription = null,
                        tint = if (item.isDirectory) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = if (item.isDirectory) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = if (item.isDirectory) {
                            stringResource(R.string.v1_ws_folder_label)
                        } else {
                            item.sizeText
                        },
                        style = AgyMonoCaptionStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                    if (extBadge.isNotEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(5.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        ) {
                            Text(
                                text = extBadge,
                                style = AgyMonoCaptionStyle.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                            )
                        }
                    }
                }
            }

            if (item.isDirectory) {
                Box(
                    modifier = Modifier.size(44.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = AgyIcons.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            } else {
                IconButton(
                    onClick = onQuoteToChat,
                    modifier = Modifier.size(44.dp),
                ) {
                    Icon(
                        imageVector = WorkspaceInspectorIcons.Quote,
                        contentDescription = stringResource(R.string.v1_ws_quote_file_cd),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun WorkspaceFilePreviewPane(
    preview: WorkspacePreviewUiState,
    onBack: () -> Unit,
    onQuoteToChat: () -> Unit,
) {
    val semantic = AgyTheme.semanticColors
    val clipboardManager = LocalClipboardManager.current
    var copiedRecently by remember(preview.relativePath) { mutableStateOf(false) }

    LaunchedEffect(copiedRecently) {
        if (copiedRecently) {
            delay(1800L)
            copiedRecently = false
        }
    }

    val lines = remember(preview.content, preview.isBinary) {
        if (preview.isBinary || preview.content.isEmpty()) {
            emptyList()
        } else {
            preview.content.split('\n')
        }
    }
    val gutterDigits = remember(lines.size) { maxOf(3, lines.size.toString().length) }
    val horizontalScroll = rememberScrollState()

    Column(modifier = Modifier.fillMaxSize()) {
        // Preview Header
        Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.size(44.dp),
                    ) {
                        Icon(
                            imageVector = AgyIcons.ArrowBack,
                            contentDescription = stringResource(R.string.v1_ws_preview_back_cd),
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = preview.relativePath,
                            style = AgyMonoBodyStyle.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = stringResource(R.string.v1_ws_preview_lines_count, preview.lineCount),
                            style = AgyMonoCaptionStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                // Action Row: Copy + Quote to Chat
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (!preview.isBinary) {
                        OutlinedButton(
                            onClick = {
                                clipboardManager.setText(AnnotatedString(preview.content))
                                copiedRecently = true
                            },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 44.dp),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            Icon(
                                imageVector = if (copiedRecently) AgyIcons.Check else AgyIcons.Copy,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(
                                    if (copiedRecently) R.string.v1_ws_preview_copied else R.string.v1_ws_preview_copy,
                                ),
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                            )
                        }
                    }

                    Button(
                        onClick = onQuoteToChat,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 44.dp),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Icon(
                            imageVector = WorkspaceInspectorIcons.Quote,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.v1_ws_preview_quote_to_chat),
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        HorizontalDivider(color = semantic.subtleDivider)

        if (preview.isBinary) {
            WorkspaceInspectorEmptyState(
                icon = WorkspaceInspectorIcons.Binary,
                title = stringResource(R.string.v1_ws_preview_binary_title),
                hint = stringResource(R.string.v1_ws_preview_binary_hint),
            )
            return
        }

        if (preview.isTruncated) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                shape = RoundedCornerShape(10.dp),
                color = semantic.warningContainer,
                border = BorderStroke(1.dp, semantic.warningText.copy(alpha = 0.4f)),
            ) {
                Text(
                    text = stringResource(R.string.v1_ws_preview_truncated_notice, preview.lineCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = semantic.warningText,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }

        if (lines.isEmpty()) {
            WorkspaceInspectorEmptyState(
                icon = AgyIcons.FileCode,
                title = stringResource(R.string.v1_ws_preview_empty_file),
                hint = preview.relativePath,
            )
        } else {
            Surface(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                shape = RoundedCornerShape(12.dp),
                color = semantic.codeSurface,
                border = BorderStroke(1.dp, semantic.codeBorder),
            ) {
                SelectionContainer {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(vertical = 8.dp),
                    ) {
                        itemsIndexed(
                            items = lines,
                            key = { index, _ -> index },
                        ) { index, lineText ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp, vertical = 1.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                Text(
                                    text = (index + 1).toString().padStart(gutterDigits, ' '),
                                    style = AgyMonoCaptionStyle,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                                    textAlign = TextAlign.End,
                                    softWrap = false,
                                    modifier = Modifier.widthIn(min = 32.dp),
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .horizontalScroll(horizontalScroll),
                                ) {
                                    Text(
                                        text = lineText,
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
}

@Composable
private fun WorkspaceDiffTabContent(
    diffs: List<FileDiffUiItem>,
    onQuoteToChat: (String) -> Unit,
) {
    val semantic = AgyTheme.semanticColors
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val diffPalette = remember(isDark) { diffVisualPalette(isDark) }
    val summary = remember(diffs) { summarizeFileDiffs(diffs) }

    var expandedPaths by remember(diffs) {
        mutableStateOf(
            if (diffs.size == 1) setOf(diffs.first().relativePath) else emptySet(),
        )
    }

    if (diffs.isEmpty()) {
        WorkspaceInspectorEmptyState(
            icon = WorkspaceInspectorIcons.Diff,
            title = stringResource(R.string.v1_ws_diff_empty_title),
            hint = stringResource(R.string.v1_ws_diff_empty_hint),
        )
        return
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Aggregate Diff Summary Bar
        Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.v1_ws_diff_summary, summary.fileCount),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    DiffDeltaPill(
                        text = "+${summary.totalAdded}",
                        containerColor = diffPalette.addedBg,
                        contentColor = diffPalette.addedAccent,
                    )
                    DiffDeltaPill(
                        text = "-${summary.totalRemoved}",
                        containerColor = diffPalette.removedBg,
                        contentColor = diffPalette.removedAccent,
                    )
                }
            }
        }
        HorizontalDivider(color = semantic.subtleDivider)

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(
                items = diffs,
                key = { it.relativePath },
            ) { fileDiff ->
                val expanded = fileDiff.relativePath in expandedPaths
                FileDiffCard(
                    diff = fileDiff,
                    expanded = expanded,
                    palette = diffPalette,
                    onToggleExpand = {
                        expandedPaths = if (expanded) {
                            expandedPaths - fileDiff.relativePath
                        } else {
                            expandedPaths + fileDiff.relativePath
                        }
                    },
                    onQuoteToChat = { onQuoteToChat(fileDiff.relativePath) },
                )
            }
        }
    }
}

private data class DiffVisualPalette(
    val addedBg: Color,
    val addedAccent: Color,
    val removedBg: Color,
    val removedAccent: Color,
    val hunkBg: Color,
    val hunkAccent: Color,
)

private fun diffVisualPalette(isDark: Boolean): DiffVisualPalette = if (isDark) {
    DiffVisualPalette(
        addedBg = Color(0xFF0E291E),
        addedAccent = Color(0xFF4ADE80),
        removedBg = Color(0xFF2D1418),
        removedAccent = Color(0xFFF87171),
        hunkBg = Color(0xFF0E252A),
        hunkAccent = Color(0xFF2DD4BF),
    )
} else {
    DiffVisualPalette(
        addedBg = Color(0xFFDCFCE7),
        addedAccent = Color(0xFF15803D),
        removedBg = Color(0xFFFEE2E2),
        removedAccent = Color(0xFFB91C1C),
        hunkBg = Color(0xFFCCFBF1),
        hunkAccent = Color(0xFF0F766E),
    )
}

@Composable
private fun DiffDeltaPill(
    text: String,
    containerColor: Color,
    contentColor: Color,
) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = containerColor,
        border = BorderStroke(1.dp, contentColor.copy(alpha = 0.35f)),
    ) {
        Text(
            text = text,
            style = AgyMonoCaptionStyle.copy(fontWeight = FontWeight.SemiBold),
            color = contentColor,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun FileDiffCard(
    diff: FileDiffUiItem,
    expanded: Boolean,
    palette: DiffVisualPalette,
    onToggleExpand: () -> Unit,
    onQuoteToChat: () -> Unit,
) {
    val semantic = AgyTheme.semanticColors

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // File header row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 52.dp)
                    .clickable(onClick = onToggleExpand)
                    .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = if (expanded) AgyIcons.ChevronUp else AgyIcons.ChevronDown,
                    contentDescription = stringResource(R.string.v1_ws_diff_expand_cd),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = diff.relativePath,
                        style = AgyMonoBodyStyle.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (diff.isNewFile) {
                            Surface(
                                shape = RoundedCornerShape(5.dp),
                                color = MaterialTheme.colorScheme.primaryContainer,
                            ) {
                                Text(
                                    text = stringResource(R.string.v1_ws_diff_new_file_badge),
                                    style = AgyMonoCaptionStyle.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                )
                            }
                        }
                        DiffDeltaPill(
                            text = "+${diff.addedLines}",
                            containerColor = palette.addedBg,
                            contentColor = palette.addedAccent,
                        )
                        DiffDeltaPill(
                            text = "-${diff.removedLines}",
                            containerColor = palette.removedBg,
                            contentColor = palette.removedAccent,
                        )
                    }
                }

                IconButton(
                    onClick = onQuoteToChat,
                    modifier = Modifier.size(44.dp),
                ) {
                    Icon(
                        imageVector = WorkspaceInspectorIcons.Quote,
                        contentDescription = stringResource(R.string.v1_ws_quote_file_cd),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            // Expandable colored unified diff body
            AnimatedVisibility(
                visible = expanded,
                enter = fadeIn(tween(150)) + expandVertically(
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                ),
                exit = fadeOut(tween(120)) + shrinkVertically(
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                ),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    HorizontalDivider(color = semantic.subtleDivider)
                    if (diff.lines.isEmpty()) {
                        Text(
                            text = stringResource(R.string.v1_ws_diff_no_lines),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(12.dp),
                        )
                    } else {
                        val hScroll = rememberScrollState()
                        SelectionContainer {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(semantic.codeSurface)
                                    .horizontalScroll(hScroll)
                                    .padding(vertical = 6.dp),
                            ) {
                                diff.lines.forEach { line ->
                                    UnifiedDiffLineRow(
                                        line = line,
                                        palette = palette,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UnifiedDiffLineRow(
    line: DiffLineUiItem,
    palette: DiffVisualPalette,
) {
    val semantic = AgyTheme.semanticColors
    val normalizedKind = line.kind.trim().uppercase(Locale.US)

    val rowBg: Color
    val marker: String
    val markerColor: Color
    val textColor: Color

    when (normalizedKind) {
        DIFF_LINE_KIND_ADDED -> {
            rowBg = palette.addedBg
            marker = "+"
            markerColor = palette.addedAccent
            textColor = semantic.codeText
        }
        DIFF_LINE_KIND_REMOVED -> {
            rowBg = palette.removedBg
            marker = "-"
            markerColor = palette.removedAccent
            textColor = semantic.codeText
        }
        DIFF_LINE_KIND_HUNK_HEADER -> {
            rowBg = palette.hunkBg
            marker = "@@"
            markerColor = palette.hunkAccent
            textColor = palette.hunkAccent
        }
        else -> {
            rowBg = Color.Transparent
            marker = " "
            markerColor = MaterialTheme.colorScheme.onSurfaceVariant
            textColor = semantic.codeText
        }
    }

    Row(
        modifier = Modifier
            .background(rowBg)
            .padding(horizontal = 8.dp, vertical = 1.5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (normalizedKind == DIFF_LINE_KIND_HUNK_HEADER) {
            Text(
                text = if (line.text.startsWith("@@")) line.text else "$marker ${line.text}",
                style = AgyMonoCaptionStyle.copy(fontWeight = FontWeight.SemiBold),
                color = textColor,
                softWrap = false,
            )
        } else {
            val oldNum = line.oldLineNumber?.toString()?.padStart(4, ' ') ?: "    "
            val newNum = line.newLineNumber?.toString()?.padStart(4, ' ') ?: "    "
            Text(
                text = oldNum,
                style = AgyMonoCaptionStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                softWrap = false,
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = newNum,
                style = AgyMonoCaptionStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                softWrap = false,
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = marker,
                style = AgyMonoBodyStyle.copy(fontWeight = FontWeight.Bold),
                color = markerColor,
                softWrap = false,
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = line.text,
                style = AgyMonoBodyStyle,
                color = textColor,
                softWrap = false,
            )
        }
    }
}

@Composable
private fun WorkspaceArtifactsTabContent(
    artifacts: List<ArtifactUiItem>,
    onOpenArtifact: (ArtifactUiItem) -> Unit,
    onQuoteToChat: (String) -> Unit,
) {
    if (artifacts.isEmpty()) {
        WorkspaceInspectorEmptyState(
            icon = WorkspaceInspectorIcons.Artifact,
            title = stringResource(R.string.v1_ws_artifacts_empty_title),
            hint = stringResource(R.string.v1_ws_artifacts_empty_hint),
        )
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(
            items = artifacts,
            key = { it.relativePath },
        ) { artifact ->
            ArtifactCard(
                artifact = artifact,
                onPreview = { onOpenArtifact(artifact) },
                onQuote = { onQuoteToChat(artifact.relativePath) },
            )
        }
    }
}

@Composable
private fun ArtifactCard(
    artifact: ArtifactUiItem,
    onPreview: () -> Unit,
    onQuote: () -> Unit,
) {
    val ext = remember(artifact.name, artifact.relativePath) {
        artifact.name.substringAfterLast('.', missingDelimiterValue = "")
    }
    val visualKind = remember(ext, artifact.mimeHint) {
        resolveWorkspaceFileVisualKind(
            isDirectory = false,
            extension = ext,
            mimeHint = artifact.mimeHint,
        )
    }
    val badgeLabel = remember(ext, artifact.mimeHint) {
        ext.takeIf { it.isNotBlank() }?.uppercase(Locale.US)?.take(6)
            ?: artifact.mimeHint.substringAfterLast('/').uppercase(Locale.US).take(6).ifBlank { "FILE" }
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onPreview),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                    Box(
                        modifier = Modifier.size(36.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = iconForVisualKind(visualKind),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = artifact.name,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Surface(
                            shape = RoundedCornerShape(5.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        ) {
                            Text(
                                text = badgeLabel,
                                style = AgyMonoCaptionStyle.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                            )
                        }
                    }
                    Text(
                        text = artifact.relativePath,
                        style = AgyMonoCaptionStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${artifact.sizeText} · ${artifact.updatedAtText}",
                        style = AgyMonoCaptionStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onPreview,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 44.dp),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.v1_ws_artifact_preview),
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                    )
                }

                Button(
                    onClick = onQuote,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 44.dp),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.v1_ws_artifact_quote),
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun WorkspaceInspectorEmptyState(
    icon: ImageVector,
    title: String,
    hint: String,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Box(
                    modifier = Modifier.size(48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Text(
                text = hint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

private fun iconForVisualKind(kind: WorkspaceFileVisualKind): ImageVector = when (kind) {
    WorkspaceFileVisualKind.DIRECTORY -> AgyIcons.Folder
    WorkspaceFileVisualKind.CODE -> AgyIcons.FileCode
    WorkspaceFileVisualKind.IMAGE -> WorkspaceInspectorIcons.Image
    WorkspaceFileVisualKind.WEB -> AgyIcons.OpenInBrowser
    WorkspaceFileVisualKind.MARKDOWN -> WorkspaceInspectorIcons.Document
    WorkspaceFileVisualKind.DATA -> WorkspaceInspectorIcons.Artifact
    WorkspaceFileVisualKind.PLAIN -> WorkspaceInspectorIcons.Document
}

private object WorkspaceInspectorIcons {

    val Close: ImageVector by lazy {
        strokeIcon("WsInspectorClose") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(6f, 6f)
                lineTo(18f, 18f)
                moveTo(18f, 6f)
                lineTo(6f, 18f)
            }
        }
    }

    val Diff: ImageVector by lazy {
        strokeIcon("WsInspectorDiff") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 5f)
                verticalLineTo(13f)
                moveTo(8f, 9f)
                horizontalLineTo(16f)
                moveTo(8f, 18f)
                horizontalLineTo(16f)
            }
        }
    }

    val Artifact: ImageVector by lazy {
        strokeIcon("WsInspectorArtifact") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(5f, 4.5f)
                horizontalLineTo(19f)
                verticalLineTo(19.5f)
                horizontalLineTo(5f)
                close()
                moveTo(9f, 9f)
                horizontalLineTo(15f)
                moveTo(9f, 13f)
                horizontalLineTo(15f)
                moveTo(9f, 16.5f)
                horizontalLineTo(12.5f)
            }
        }
    }

    val Document: ImageVector by lazy {
        strokeIcon("WsInspectorDocument") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(6.5f, 3.5f)
                horizontalLineTo(14f)
                lineTo(18.5f, 8f)
                verticalLineTo(19.5f)
                curveTo(18.5f, 20.05f, 18.05f, 20.5f, 17.5f, 20.5f)
                horizontalLineTo(6.5f)
                curveTo(5.95f, 20.5f, 5.5f, 20.05f, 5.5f, 19.5f)
                verticalLineTo(4.5f)
                curveTo(5.5f, 3.95f, 5.95f, 3.5f, 6.5f, 3.5f)
                close()
                moveTo(14f, 3.5f)
                verticalLineTo(8f)
                horizontalLineTo(18.5f)
                moveTo(9f, 12.5f)
                horizontalLineTo(15f)
                moveTo(9f, 16f)
                horizontalLineTo(13.5f)
            }
        }
    }

    val Image: ImageVector by lazy {
        strokeIcon("WsInspectorImage") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4.5f, 5.5f)
                horizontalLineTo(19.5f)
                verticalLineTo(18.5f)
                horizontalLineTo(4.5f)
                close()
                moveTo(6.5f, 16.5f)
                lineTo(10.5f, 12f)
                lineTo(13.5f, 15f)
                lineTo(16f, 12.5f)
                lineTo(18.5f, 16.5f)
                moveTo(9f, 9.5f)
                horizontalLineTo(9.2f)
            }
        }
    }

    val Binary: ImageVector by lazy {
        strokeIcon("WsInspectorBinary") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(5f, 5f)
                horizontalLineTo(10f)
                verticalLineTo(10.5f)
                horizontalLineTo(5f)
                close()
                moveTo(15f, 5f)
                verticalLineTo(10.5f)
                moveTo(7.5f, 13.5f)
                verticalLineTo(19f)
                moveTo(13f, 13.5f)
                horizontalLineTo(18f)
                verticalLineTo(19f)
                horizontalLineTo(13f)
                close()
            }
        }
    }

    val Quote: ImageVector by lazy {
        strokeIcon("WsInspectorQuote") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(5f, 6.5f)
                horizontalLineTo(19f)
                moveTo(5f, 12f)
                horizontalLineTo(14f)
                moveTo(5f, 17.5f)
                horizontalLineTo(11f)
                moveTo(15.5f, 14.5f)
                lineTo(19f, 17.5f)
                lineTo(15.5f, 20.5f)
            }
        }
    }

    private inline fun strokeIcon(
        name: String,
        block: ImageVector.Builder.() -> Unit,
    ): ImageVector = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply(block).build()
}
