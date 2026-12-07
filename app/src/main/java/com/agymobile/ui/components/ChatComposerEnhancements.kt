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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.agymobile.R
import com.agymobile.ui.theme.AgyMonoBodyStyle
import com.agymobile.ui.theme.AgyMonoCaptionStyle
import com.agymobile.ui.theme.AgyTheme
import java.util.Locale

data class ComposerAttachmentUiItem(
    val id: String,
    val displayName: String,
    val sizeText: String,
    val isImage: Boolean,
)

data class SlashSuggestionUiItem(
    val command: String,
    val title: String,
    val description: String,
    val category: String,
)

const val SLASH_CATEGORY_COMMAND = "Command"
const val SLASH_CATEGORY_SKILL = "Skill"
const val SLASH_CATEGORY_WORKFLOW = "Workflow"
const val MAX_SLASH_SUGGESTIONS = 6

/**
 * Extracts the active slash command query when [inputText] begins with `/` (ignoring leading
 * horizontal spaces) and has not yet transitioned into arguments (whitespace or newline).
 *
 * Examples:
 * - `"/"` -> `""`
 * - `"/pl"` -> `"pl"`
 * - `"  /compact"` -> `"compact"`
 * - `"/plan fix bug"` -> `null`
 * - `"hello /clear"` -> `null`
 */
fun extractSlashQuery(inputText: String): String? {
    if (inputText.isEmpty()) return null
    val trimmedStart = inputText.trimStart { it == ' ' || it == '\t' }
    if (!trimmedStart.startsWith("/")) return null
    val tail = trimmedStart.substring(1)
    if (tail.any { it.isWhitespace() }) return null
    return tail
}

/**
 * Filters and ranks [all] slash suggestions against [query], returning at most [maxResults]
 * (default 6) matches. Leading `/` in [query] is tolerated so callers can pass either the output
 * of [extractSlashQuery] or raw `"/cmd"` input.
 */
fun filterSlashSuggestions(
    query: String,
    all: List<SlashSuggestionUiItem>,
    maxResults: Int = MAX_SLASH_SUGGESTIONS,
): List<SlashSuggestionUiItem> {
    val limit = maxResults.coerceAtLeast(0)
    if (limit == 0 || all.isEmpty()) return emptyList()

    val normalizedQuery = query.trim().removePrefix("/").lowercase(Locale.US)
    if (normalizedQuery.isEmpty()) {
        return all.take(limit)
    }

    val ranked = ArrayList<Pair<Int, SlashSuggestionUiItem>>()
    for (item in all) {
        val cmd = item.command.trim().removePrefix("/").lowercase(Locale.US)
        val title = item.title.trim().lowercase(Locale.US)
        val description = item.description.trim().lowercase(Locale.US)
        val category = item.category.trim().lowercase(Locale.US)

        val rank = when {
            cmd == normalizedQuery -> 0
            cmd.startsWith(normalizedQuery) -> 1
            cmd.contains(normalizedQuery) -> 2
            title.startsWith(normalizedQuery) -> 3
            title.contains(normalizedQuery) -> 4
            description.contains(normalizedQuery) || category.contains(normalizedQuery) -> 5
            else -> -1
        }
        if (rank >= 0) {
            ranked += rank to item
        }
    }

    return ranked
        .sortedBy { it.first }
        .take(limit)
        .map { it.second }
}

/**
 * Pure Kotlin factory for the default built-in slash commands (`/clear`, `/compact`, `/projects`,
 * `/resume`, `/plan`). Safe for JVM unit tests and non-UI orchestration layers.
 */
fun buildDefaultBuiltinSlashCommands(): List<SlashSuggestionUiItem> = listOf(
    SlashSuggestionUiItem(
        command = "/clear",
        title = "Clear",
        description = "Clear current chat history and start fresh",
        category = SLASH_CATEGORY_COMMAND,
    ),
    SlashSuggestionUiItem(
        command = "/compact",
        title = "Compact",
        description = "Compress conversation context to free tokens",
        category = SLASH_CATEGORY_COMMAND,
    ),
    SlashSuggestionUiItem(
        command = "/projects",
        title = "Projects",
        description = "Switch or manage workspace projects",
        category = SLASH_CATEGORY_COMMAND,
    ),
    SlashSuggestionUiItem(
        command = "/resume",
        title = "Resume",
        description = "Browse and resume a previous session",
        category = SLASH_CATEGORY_COMMAND,
    ),
    SlashSuggestionUiItem(
        command = "/plan",
        title = "Plan",
        description = "Draft an implementation plan before editing",
        category = SLASH_CATEGORY_COMMAND,
    ),
)

/**
 * Localized Composable helper returning the 5 built-in slash commands using string resources from
 * the active locale (`en` / `zh-rCN` / `zh-rTW` / `ja`).
 */
@Composable
fun rememberLocalizedBuiltinSlashCommands(): List<SlashSuggestionUiItem> {
    val clearTitle = stringResource(R.string.v1_slash_cmd_clear_title)
    val clearDesc = stringResource(R.string.v1_slash_cmd_clear_desc)
    val compactTitle = stringResource(R.string.v1_slash_cmd_compact_title)
    val compactDesc = stringResource(R.string.v1_slash_cmd_compact_desc)
    val projectsTitle = stringResource(R.string.v1_slash_cmd_projects_title)
    val projectsDesc = stringResource(R.string.v1_slash_cmd_projects_desc)
    val resumeTitle = stringResource(R.string.v1_slash_cmd_resume_title)
    val resumeDesc = stringResource(R.string.v1_slash_cmd_resume_desc)
    val planTitle = stringResource(R.string.v1_slash_cmd_plan_title)
    val planDesc = stringResource(R.string.v1_slash_cmd_plan_desc)

    return remember(
        clearTitle, clearDesc,
        compactTitle, compactDesc,
        projectsTitle, projectsDesc,
        resumeTitle, resumeDesc,
        planTitle, planDesc,
    ) {
        listOf(
            SlashSuggestionUiItem("/clear", clearTitle, clearDesc, SLASH_CATEGORY_COMMAND),
            SlashSuggestionUiItem("/compact", compactTitle, compactDesc, SLASH_CATEGORY_COMMAND),
            SlashSuggestionUiItem("/projects", projectsTitle, projectsDesc, SLASH_CATEGORY_COMMAND),
            SlashSuggestionUiItem("/resume", resumeTitle, resumeDesc, SLASH_CATEGORY_COMMAND),
            SlashSuggestionUiItem("/plan", planTitle, planDesc, SLASH_CATEGORY_COMMAND),
        )
    }
}

/**
 * Compact horizontally scrollable strip showing attached images and files above the chat composer.
 * Occupies zero height when [attachments] is empty.
 */
@Composable
fun ComposerAttachmentStrip(
    attachments: List<ComposerAttachmentUiItem>,
    onRemoveAttachment: (attachmentId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = attachments.isNotEmpty(),
        enter = fadeIn(tween(140)) + expandVertically(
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
        modifier = modifier.fillMaxWidth(),
    ) {
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items(
                items = attachments,
                key = { it.id },
            ) { attachment ->
                ComposerAttachmentChip(
                    attachment = attachment,
                    onRemove = { onRemoveAttachment(attachment.id) },
                )
            }
        }
    }
}

@Composable
private fun ComposerAttachmentChip(
    attachment: ComposerAttachmentUiItem,
    onRemove: () -> Unit,
) {
    val containerColor = if (attachment.isImage) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val borderColor = if (attachment.isImage) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }
    val iconTint = if (attachment.isImage) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Row(
            modifier = Modifier
                .defaultMinSize(minHeight = 44.dp)
                .padding(start = 10.dp, end = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = if (attachment.isImage) {
                    ComposerEnhancementIcons.Image
                } else {
                    ComposerEnhancementIcons.AttachmentFile
                },
                contentDescription = stringResource(
                    if (attachment.isImage) R.string.v1_composer_image_badge else R.string.v1_composer_file_badge,
                ),
                tint = iconTint,
                modifier = Modifier.size(16.dp),
            )

            Column(
                modifier = Modifier.widthIn(max = 152.dp),
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                Text(
                    text = attachment.displayName,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = attachment.sizeText,
                    style = AgyMonoCaptionStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }

            IconButton(
                onClick = onRemove,
                modifier = Modifier.size(44.dp),
            ) {
                Icon(
                    imageVector = ComposerEnhancementIcons.Close,
                    contentDescription = stringResource(
                        R.string.v1_composer_remove_attachment_cd,
                        attachment.displayName,
                    ),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(15.dp),
                )
            }
        }
    }
}

/**
 * Floating-above slash command & custom Skill/Workflow autocomplete popup for the chat composer.
 * Automatically filters [suggestions] with [filterSlashSuggestions] and renders up to 6 matches
 * with category pills (`Command` / `Skill` / `Workflow`).
 */
@Composable
fun SlashCommandSuggestionPopup(
    query: String?,
    suggestions: List<SlashSuggestionUiItem>,
    onSelectSuggestion: (SlashSuggestionUiItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val semantic = AgyTheme.semanticColors
    val filtered = remember(query, suggestions) {
        if (query == null) {
            emptyList()
        } else {
            filterSlashSuggestions(query, suggestions, MAX_SLASH_SUGGESTIONS)
        }
    }

    AnimatedVisibility(
        visible = query != null && filtered.isNotEmpty(),
        enter = fadeIn(tween(130)) + expandVertically(
            expandFrom = Alignment.Bottom,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMediumLow,
            ),
        ),
        exit = fadeOut(tween(110)) + shrinkVertically(
            shrinkTowards = Alignment.Bottom,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMediumLow,
            ),
        ),
        modifier = modifier.fillMaxWidth(),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 4.dp),
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            tonalElevation = 2.dp,
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.v1_slash_popup_header),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = stringResource(R.string.v1_slash_popup_count, filtered.size),
                        style = AgyMonoCaptionStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                HorizontalDivider(color = semantic.subtleDivider)

                filtered.forEachIndexed { index, item ->
                    SlashSuggestionRow(
                        item = item,
                        onClick = { onSelectSuggestion(item) },
                    )
                    if (index < filtered.lastIndex) {
                        HorizontalDivider(
                            color = semantic.subtleDivider,
                            modifier = Modifier.padding(horizontal = 12.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SlashSuggestionRow(
    item: SlashSuggestionUiItem,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = item.command,
                    style = AgyMonoBodyStyle.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (item.title.isNotBlank() &&
                    !item.title.equals(item.command.removePrefix("/"), ignoreCase = true)
                ) {
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (item.description.isNotBlank()) {
                Text(
                    text = item.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        SlashCategoryBadge(category = item.category)
    }
}

@Composable
private fun SlashCategoryBadge(category: String) {
    val semantic = AgyTheme.semanticColors
    val normalized = category.trim().lowercase(Locale.US)

    val (label, containerColor, contentColor) = when (normalized) {
        "command" -> Triple(
            stringResource(R.string.v1_slash_category_command),
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer,
        )
        "skill" -> Triple(
            stringResource(R.string.v1_slash_category_skill),
            semantic.cacheHitGoodContainer,
            semantic.cacheHitGoodText,
        )
        "workflow" -> Triple(
            stringResource(R.string.v1_slash_category_workflow),
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer,
        )
        else -> Triple(
            category.ifBlank { stringResource(R.string.v1_slash_category_command) },
            MaterialTheme.colorScheme.surfaceContainerHigh,
            MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    Surface(
        shape = RoundedCornerShape(6.dp),
        color = containerColor,
        border = BorderStroke(1.dp, contentColor.copy(alpha = 0.25f)),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            color = contentColor,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
        )
    }
}

private object ComposerEnhancementIcons {

    val Image: ImageVector by lazy {
        strokeIcon("ComposerAttachmentImage") {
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

    val AttachmentFile: ImageVector by lazy {
        strokeIcon("ComposerAttachmentFile") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(7f, 3.5f)
                horizontalLineTo(14f)
                lineTo(18.5f, 8f)
                verticalLineTo(19.5f)
                curveTo(18.5f, 20.05f, 18.05f, 20.5f, 17.5f, 20.5f)
                horizontalLineTo(7f)
                curveTo(6.45f, 20.5f, 6f, 20.05f, 6f, 19.5f)
                verticalLineTo(4.5f)
                curveTo(6f, 3.95f, 6.45f, 3.5f, 7f, 3.5f)
                close()
                moveTo(14f, 3.5f)
                verticalLineTo(8f)
                horizontalLineTo(18.5f)
            }
        }
    }

    val Close: ImageVector by lazy {
        strokeIcon("ComposerAttachmentClose") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.0f,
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
