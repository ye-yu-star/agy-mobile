package com.agymobile.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.agymobile.R
import com.agymobile.ui.theme.AgyTheme
import java.net.URI
import java.util.Locale

const val DEFAULT_WEB_CHAT_PACK_MAX_CHARS = 6000
const val DEFAULT_WEB_CHAT_IMPORT_MAX_CHARS = 12000

private const val CONTEXT_PACK_TRUNCATED_SUFFIX = "\n...[truncated]"

@Immutable
data class WebChatProvider(
    val id: String,
    val label: String,
    val url: String,
    val allowedHosts: Set<String>,
)

@Immutable
data class WebChatContextPackInput(
    val conversationSummary: String = "",
    val recentError: String = "",
    val screenContext: String = "",
    val activeGoal: String = "",
    val maxTotalChars: Int = DEFAULT_WEB_CHAT_PACK_MAX_CHARS,
)

val WEB_CHAT_PROVIDERS: List<WebChatProvider> = listOf(
    WebChatProvider(
        id = "gemini_web",
        label = "Gemini Web",
        url = "https://gemini.google.com/app",
        allowedHosts = setOf("gemini.google.com"),
    ),
    WebChatProvider(
        id = "chatgpt",
        label = "ChatGPT",
        url = "https://chatgpt.com/",
        allowedHosts = setOf("chatgpt.com", "chat.openai.com"),
    ),
    WebChatProvider(
        id = "claude_web",
        label = "Claude Web",
        url = "https://claude.ai/new",
        allowedHosts = setOf("claude.ai"),
    ),
    WebChatProvider(
        id = "deepseek_web",
        label = "DeepSeek",
        url = "https://chat.deepseek.com/",
        allowedHosts = setOf("chat.deepseek.com"),
    ),
)

private val ALLOWED_WEB_CHAT_HOSTS: Set<String> = WEB_CHAT_PROVIDERS
    .flatMap { it.allowedHosts }
    .toSet()

fun isAllowedWebChatUrl(rawUrl: String): Boolean {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return false
    val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
    if (uri.scheme?.equals("https", ignoreCase = true) != true) return false
    if (uri.userInfo != null) return false
    if (uri.port != -1 && uri.port != 443) return false
    val host = uri.host?.trim()?.trimEnd('.')?.lowercase(Locale.ROOT).orEmpty()
    return host.isNotEmpty() && host in ALLOWED_WEB_CHAT_HOSTS
}

fun matchWebChatProvider(rawUrl: String?): WebChatProvider? {
    val candidate = rawUrl?.trim().orEmpty()
    if (!isAllowedWebChatUrl(candidate)) return null
    val host = runCatching { URI(candidate).host }
        .getOrNull()
        ?.trim()
        ?.trimEnd('.')
        ?.lowercase(Locale.ROOT)
        .orEmpty()
    if (host.isEmpty()) return null
    return WEB_CHAT_PROVIDERS.firstOrNull { host in it.allowedHosts }
}

fun formatWebChatRelayContextPack(input: WebChatContextPackInput): String {
    val goal = input.activeGoal.trim()
    val summary = input.conversationSummary.trim()
    val error = input.recentError.trim()
    val screen = input.screenContext.trim()

    if (goal.isEmpty() && summary.isEmpty() && error.isEmpty() && screen.isEmpty()) {
        return ""
    }

    val sb = StringBuilder()
    sb.appendLine("[AGY Mobile External Brain Context]")
    if (goal.isNotEmpty()) {
        sb.appendLine()
        sb.appendLine("## Goal")
        sb.appendLine(goal)
    }
    if (summary.isNotEmpty()) {
        sb.appendLine()
        sb.appendLine("## Recent Conversation Summary")
        sb.appendLine(summary)
    }
    if (error.isNotEmpty()) {
        sb.appendLine()
        sb.appendLine("## Recent Error / Diagnostics")
        sb.appendLine(error)
    }
    if (screen.isNotEmpty()) {
        sb.appendLine()
        sb.appendLine("## Current Screen Context")
        sb.appendLine(screen)
    }
    sb.appendLine()
    sb.append("Please reply with clear next steps or commands to paste back into AGY Mobile.")

    val fullText = sb.toString().trim()
    val effectiveMax = input.maxTotalChars.coerceAtLeast(120)
    if (fullText.length <= effectiveMax) return fullText

    val keepLength = (effectiveMax - CONTEXT_PACK_TRUNCATED_SUFFIX.length).coerceAtLeast(1)
    return fullText.take(keepLength).trimEnd() + CONTEXT_PACK_TRUNCATED_SUFFIX
}

fun normalizeImportedWebReply(
    rawClipboardText: String,
    maxChars: Int = DEFAULT_WEB_CHAT_IMPORT_MAX_CHARS,
): String? {
    val normalized = rawClipboardText
        .replace("\r\n", "\n")
        .replace('\r', '\n')
        .trim()
    if (normalized.isEmpty()) return null
    val effectiveMax = maxChars.coerceAtLeast(64)
    return if (normalized.length <= effectiveMax) normalized else normalized.take(effectiveMax)
}

@Composable
fun WebChatRelayBar(
    currentUrl: String?,
    onOpenProviderUrl: (WebChatProvider) -> Unit,
    onPackContextToClipboard: () -> Unit,
    onImportClipboardReply: () -> Unit,
    modifier: Modifier = Modifier,
    statusFeedback: String? = null,
    isPackEnabled: Boolean = true,
    isImportEnabled: Boolean = true,
) {
    val semantic = AgyTheme.semanticColors
    val activeProvider = remember(currentUrl) { matchWebChatProvider(currentUrl) }
    val packCd = stringResource(R.string.s2_web_relay_pack_cd)
    val importCd = stringResource(R.string.s2_web_relay_import_cd)

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            HorizontalDivider(color = semantic.subtleDivider)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = stringResource(R.string.s2_web_relay_title),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                    )

                    WEB_CHAT_PROVIDERS.forEach { provider ->
                        val selected = activeProvider?.id == provider.id
                        WebChatProviderChip(
                            label = provider.label,
                            selected = selected,
                            onClick = {
                                if (isAllowedWebChatUrl(provider.url)) {
                                    onOpenProviderUrl(provider)
                                }
                            },
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = onPackContextToClipboard,
                        enabled = isPackEnabled,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 44.dp)
                            .semantics { contentDescription = packCd },
                    ) {
                        Icon(
                            imageVector = AgyIcons.Copy,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.s2_web_relay_pack_btn),
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Button(
                        onClick = onImportClipboardReply,
                        enabled = isImportEnabled,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 44.dp)
                            .semantics { contentDescription = importCd },
                    ) {
                        Icon(
                            imageVector = AgyIcons.SendArrow,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.s2_web_relay_import_btn),
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                if (!statusFeedback.isNullOrBlank()) {
                    Text(
                        text = statusFeedback,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            HorizontalDivider(color = semantic.subtleDivider)
        }
    }
}

@Composable
private fun WebChatProviderChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(9.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        border = BorderStroke(
            1.dp,
            if (selected) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.outlineVariant
            },
        ),
        modifier = Modifier
            .heightIn(min = 36.dp)
            .clip(RoundedCornerShape(9.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(
                imageVector = AgyIcons.OpenInBrowser,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(13.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = if (selected) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}
