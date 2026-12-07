package com.agymobile.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.ClickableText
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agymobile.ui.theme.AgyMonoBodyStyle
import com.agymobile.ui.theme.AgyMonoCaptionStyle
import com.agymobile.ui.theme.AgyTheme

/**
 * AST blocks produced by [MarkdownParser] for pure-Compose rendering and deterministic unit testing.
 */
sealed interface MarkdownBlock {
    data class Heading(val level: Int, val text: String) : MarkdownBlock
    data class Paragraph(val text: String) : MarkdownBlock
    data class CodeBlock(val language: String?, val code: String) : MarkdownBlock
    data class BlockQuote(val text: String) : MarkdownBlock
    data class UnorderedList(val items: List<String>) : MarkdownBlock
    data class OrderedList(val items: List<Pair<Int, String>>) : MarkdownBlock
    data class Table(val headers: List<String>, val rows: List<List<String>>) : MarkdownBlock
    data object HorizontalRule : MarkdownBlock
}

/**
 * Lightweight, zero-dependency Markdown block parser supporting headings, bold/italic/inline code,
 * unordered & ordered lists, blockquotes, pipe tables, horizontal rules, and fenced code blocks.
 */
object MarkdownParser {

    private val headingRegex = Regex("""^(#{1,6})\s+(.+)$""")
    private val unorderedListRegex = Regex("""^\s*[-*+]\s+(.+)$""")
    private val orderedListRegex = Regex("""^\s*(\d+)\.\s+(.+)$""")
    private val horizontalRuleRegex = Regex("""^\s*([-*_])\1{2,}\s*$""")
    private val tableDividerRegex = Regex("""^\s*\|?(\s*:?-{3,}:?\s*\|)+\s*:?-{3,}:?\s*\|?\s*$""")

    fun parse(markdown: String): List<MarkdownBlock> {
        if (markdown.isEmpty()) return emptyList()
        val lines = markdown.replace("\r\n", "\n").lines()
        val blocks = mutableListOf<MarkdownBlock>()
        var i = 0

        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()

            if (trimmed.isEmpty()) {
                i++
                continue
            }

            // 1. Fenced code block
            if (trimmed.startsWith("```")) {
                val lang = trimmed.removePrefix("```").trim().takeIf { it.isNotEmpty() }
                val codeLines = mutableListOf<String>()
                i++
                while (i < lines.size && !lines[i].trimStart().startsWith("```")) {
                    codeLines += lines[i]
                    i++
                }
                if (i < lines.size && lines[i].trimStart().startsWith("```")) {
                    i++
                }
                blocks += MarkdownBlock.CodeBlock(language = lang, code = codeLines.joinToString("\n"))
                continue
            }

            // 2. Horizontal rule
            if (horizontalRuleRegex.matches(trimmed)) {
                blocks += MarkdownBlock.HorizontalRule
                i++
                continue
            }

            // 3. Heading
            val headingMatch = headingRegex.matchEntire(trimmed)
            if (headingMatch != null) {
                val level = headingMatch.groupValues[1].length.coerceIn(1, 3)
                val text = headingMatch.groupValues[2].trim()
                blocks += MarkdownBlock.Heading(level = level, text = text)
                i++
                continue
            }

            // 4. Table (header row + divider row)
            if (trimmed.contains('|') && i + 1 < lines.size && tableDividerRegex.matches(lines[i + 1].trim())) {
                val headers = parseTableRow(trimmed)
                i += 2
                val rows = mutableListOf<List<String>>()
                while (i < lines.size) {
                    val rowLine = lines[i].trim()
                    if (rowLine.isEmpty() || !rowLine.contains('|')) break
                    rows += parseTableRow(rowLine)
                    i++
                }
                blocks += MarkdownBlock.Table(headers = headers, rows = rows)
                continue
            }

            // 5. Blockquote
            if (trimmed.startsWith(">")) {
                val quoteLines = mutableListOf<String>()
                while (i < lines.size && lines[i].trimStart().startsWith(">")) {
                    quoteLines += lines[i].trimStart().removePrefix(">").trimStart()
                    i++
                }
                blocks += MarkdownBlock.BlockQuote(quoteLines.joinToString("\n"))
                continue
            }

            // 6. Unordered list
            if (unorderedListRegex.matches(line)) {
                val items = mutableListOf<String>()
                while (i < lines.size) {
                    val m = unorderedListRegex.matchEntire(lines[i]) ?: break
                    items += m.groupValues[1].trim()
                    i++
                }
                blocks += MarkdownBlock.UnorderedList(items)
                continue
            }

            // 7. Ordered list
            if (orderedListRegex.matches(line)) {
                val items = mutableListOf<Pair<Int, String>>()
                while (i < lines.size) {
                    val m = orderedListRegex.matchEntire(lines[i]) ?: break
                    val num = m.groupValues[1].toIntOrNull() ?: (items.size + 1)
                    items += num to m.groupValues[2].trim()
                    i++
                }
                blocks += MarkdownBlock.OrderedList(items)
                continue
            }

            // 8. Paragraph (accumulate until next block boundary)
            val paraLines = mutableListOf<String>()
            while (i < lines.size) {
                val cur = lines[i]
                val curTrimmed = cur.trim()
                if (curTrimmed.isEmpty() ||
                    curTrimmed.startsWith("```") ||
                    headingRegex.matches(curTrimmed) ||
                    horizontalRuleRegex.matches(curTrimmed) ||
                    curTrimmed.startsWith(">") ||
                    unorderedListRegex.matches(cur) ||
                    orderedListRegex.matches(cur) ||
                    (curTrimmed.contains('|') && i + 1 < lines.size && tableDividerRegex.matches(lines[i + 1].trim()))
                ) {
                    break
                }
                paraLines += cur
                i++
            }
            if (paraLines.isNotEmpty()) {
                blocks += MarkdownBlock.Paragraph(paraLines.joinToString("\n"))
            }
        }

        return blocks
    }

    private fun parseTableRow(line: String): List<String> {
        val stripped = line.trim().removePrefix("|").removeSuffix("|")
        return stripped.split('|').map { it.trim() }
    }
}

private const val URL_ANNOTATION_TAG = "URL"

/**
 * Builds an [AnnotatedString] with inline bold (`**text**`), italic (`*text*`), inline code
 * (`` `code` ``), Markdown links (`[label](url)`), and bare `http(s)://` URLs.
 */
fun buildInlineMarkdownAnnotatedString(
    text: String,
    linkColor: Color,
    inlineCodeBackground: Color,
    inlineCodeText: Color,
): AnnotatedString = buildAnnotatedString {
    val tokenRegex = Regex(
        """(`[^`\n]+`)|(\*\*[^*\n]+\*\*)|(\*[^*\n]+\*)|(\[[^\]\n]+\]\((https?://[^\s)]+)\))|(https?://[^\s<>()]+)""",
    )
    var cursor = 0
    for (match in tokenRegex.findAll(text)) {
        if (match.range.first > cursor) {
            append(text.substring(cursor, match.range.first))
        }
        val value = match.value
        when {
            value.startsWith("`") && value.endsWith("`") && value.length >= 2 -> {
                pushStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                        background = inlineCodeBackground,
                        color = inlineCodeText,
                    ),
                )
                append(" ${value.substring(1, value.length - 1)} ")
                pop()
            }

            value.startsWith("**") && value.endsWith("**") && value.length >= 4 -> {
                pushStyle(SpanStyle(fontWeight = FontWeight.SemiBold))
                append(value.substring(2, value.length - 2))
                pop()
            }

            value.startsWith("*") && value.endsWith("*") && value.length >= 2 -> {
                pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                append(value.substring(1, value.length - 1))
                pop()
            }

            value.startsWith("[") -> {
                val closeBracket = value.indexOf("](")
                if (closeBracket > 1 && value.endsWith(")")) {
                    val label = value.substring(1, closeBracket)
                    val url = value.substring(closeBracket + 2, value.length - 1)
                    pushStringAnnotation(tag = URL_ANNOTATION_TAG, annotation = url)
                    pushStyle(
                        SpanStyle(
                            color = linkColor,
                            textDecoration = TextDecoration.Underline,
                        ),
                    )
                    append(label)
                    pop()
                    pop()
                } else {
                    append(value)
                }
            }

            value.startsWith("http://") || value.startsWith("https://") -> {
                pushStringAnnotation(tag = URL_ANNOTATION_TAG, annotation = value)
                pushStyle(
                    SpanStyle(
                        color = linkColor,
                        textDecoration = TextDecoration.Underline,
                    ),
                )
                append(value)
                pop()
                pop()
            }

            else -> append(value)
        }
        cursor = match.range.last + 1
    }
    if (cursor < text.length) {
        append(text.substring(cursor))
    }
}

@Composable
fun MarkdownText(
    markdown: String,
    isStreaming: Boolean = false,
    onCodeCopied: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val blocks = remember(markdown) { MarkdownParser.parse(markdown) }
    val semantic = AgyTheme.semanticColors

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        blocks.forEachIndexed { index, block ->
            val showCursor = isStreaming && index == blocks.lastIndex
            when (block) {
                is MarkdownBlock.Heading -> {
                    val style = when (block.level) {
                        1 -> MaterialTheme.typography.titleLarge
                        2 -> MaterialTheme.typography.titleMedium
                        else -> MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                    }
                    InlineMarkdownText(
                        text = if (showCursor) "${block.text} ▍" else block.text,
                        style = style,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }

                is MarkdownBlock.Paragraph -> {
                    InlineMarkdownText(
                        text = if (showCursor) "${block.text} ▍" else block.text,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }

                is MarkdownBlock.CodeBlock -> {
                    CodeBlockSurface(
                        language = block.language,
                        code = block.code,
                        onCopied = onCodeCopied,
                    )
                }

                is MarkdownBlock.BlockQuote -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Min),
                    ) {
                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .fillMaxHeight()
                                .background(
                                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.65f),
                                    shape = RoundedCornerShape(2.dp),
                                ),
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        InlineMarkdownText(
                            text = if (showCursor) "${block.text} ▍" else block.text,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                is MarkdownBlock.UnorderedList -> {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        block.items.forEachIndexed { itemIdx, itemText ->
                            val suffix = if (showCursor && itemIdx == block.items.lastIndex) " ▍" else ""
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = "•",
                                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                InlineMarkdownText(
                                    text = itemText + suffix,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }

                is MarkdownBlock.OrderedList -> {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        block.items.forEachIndexed { itemIdx, (num, itemText) ->
                            val suffix = if (showCursor && itemIdx == block.items.lastIndex) " ▍" else ""
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = "$num.",
                                    style = AgyMonoBodyStyle.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                InlineMarkdownText(
                                    text = itemText + suffix,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }

                is MarkdownBlock.Table -> {
                    MarkdownTableSurface(
                        headers = block.headers,
                        rows = block.rows,
                    )
                }

                MarkdownBlock.HorizontalRule -> {
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 4.dp),
                        color = semantic.subtleDivider,
                    )
                }
            }
        }
    }
}

@Suppress("DEPRECATION")
@Composable
private fun InlineMarkdownText(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val semantic = AgyTheme.semanticColors
    val uriHandler = LocalUriHandler.current
    val linkColor = MaterialTheme.colorScheme.primary
    val annotated = remember(text, linkColor, semantic.codeSurface, semantic.codeText) {
        buildInlineMarkdownAnnotatedString(
            text = text,
            linkColor = linkColor,
            inlineCodeBackground = semantic.codeSurface,
            inlineCodeText = semantic.codeText,
        )
    }

    val hasLinks = remember(annotated) {
        annotated.getStringAnnotations(tag = URL_ANNOTATION_TAG, start = 0, end = annotated.length).isNotEmpty()
    }

    if (hasLinks) {
        ClickableText(
            text = annotated,
            style = style.copy(color = color),
            modifier = modifier,
            onClick = { offset ->
                annotated.getStringAnnotations(tag = URL_ANNOTATION_TAG, start = offset, end = offset)
                    .firstOrNull()
                    ?.let { annotation ->
                        runCatching { uriHandler.openUri(annotation.item) }
                    }
            },
        )
    } else {
        Text(
            text = annotated,
            style = style,
            color = color,
            modifier = modifier,
        )
    }
}

@Composable
private fun MarkdownTableSurface(
    headers: List<String>,
    rows: List<List<String>>,
) {
    val semantic = AgyTheme.semanticColors
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
        color = semantic.codeSurface,
        border = BorderStroke(1.dp, semantic.codeBorder),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
        ) {
            Row(
                modifier = Modifier
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                headers.forEach { header ->
                    Text(
                        text = header,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.widthIn(min = 80.dp, max = 200.dp),
                    )
                }
            }
            HorizontalDivider(color = semantic.codeBorder)
            rows.forEachIndexed { idx, row ->
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    headers.indices.forEach { colIdx ->
                        Text(
                            text = row.getOrNull(colIdx).orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.widthIn(min = 80.dp, max = 200.dp),
                        )
                    }
                }
                if (idx < rows.lastIndex) {
                    HorizontalDivider(color = semantic.subtleDivider)
                }
            }
        }
    }
}

@Composable
fun CodeBlockSurface(
    language: String?,
    code: String,
    onCopied: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val semantic = AgyTheme.semanticColors
    val clipboardManager = LocalClipboardManager.current
    var copied by remember(code) { mutableStateOf(false) }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
        color = semantic.codeSurface,
        border = BorderStroke(1.dp, semantic.codeBorder),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = language?.takeIf { it.isNotBlank() } ?: "code",
                    style = AgyMonoCaptionStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = if (copied) stringResource(com.agymobile.R.string.copied) else stringResource(com.agymobile.R.string.copy),
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                    color = if (copied) semantic.cacheHitGoodText else MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .clickable {
                            clipboardManager.setText(AnnotatedString(code))
                            copied = true
                            onCopied?.invoke(code)
                        }
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
            HorizontalDivider(color = semantic.codeBorder)
            Text(
                text = code,
                style = AgyMonoBodyStyle,
                color = semantic.codeText,
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(10.dp),
            )
        }
    }
}
