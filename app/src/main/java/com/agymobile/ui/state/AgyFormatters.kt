package com.agymobile.ui.state

import com.agymobile.contract.HighRiskOperationType
import com.agymobile.contract.McpServerStatus
import com.agymobile.contract.ReasoningEffort
import com.agymobile.contract.ResultStatus
import com.agymobile.contract.RiskLevel
import com.agymobile.runtime.ModelCatalogMapper
import java.net.URI
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.roundToInt

enum class ContextWarningLevel {
    NORMAL,
    WARNING,
    CRITICAL,
}

data class SlashCommandSpec(
    val command: String,
    val description: String,
    val executeImmediately: Boolean = false,
)

/**
 * Pure formatting and validation helpers used across UI screens and unit tests.
 */
object AgyFormatters {

    val DEFAULT_SLASH_COMMANDS: List<SlashCommandSpec> = listOf(
        SlashCommandSpec("/compact", "压缩当前上下文窗口，释放 Token 占用", executeImmediately = true),
        SlashCommandSpec("/clear", "清空当前会话消息并开启新轮次", executeImmediately = true),
        SlashCommandSpec("/model", "打开模型与推理强度快切面板", executeImmediately = true),
        SlashCommandSpec("/status", "查看当前会话、进程与工作区状态", executeImmediately = true),
        SlashCommandSpec("/review", "让 Agent 审查当前工作区改动", executeImmediately = false),
        SlashCommandSpec("/help", "查看可用指令与快捷操作说明", executeImmediately = true),
    )

    /**
     * Maps raw CLI model slugs (e.g. `gemini-4-neon-high`, `claude-opus-5-5-medium`) to clean,
     * human-readable pure element / series names (`Neon`, `Carbon`, `Hydrogen`, `Opus 5.5`,
     * `Sonnet 5.5`, `Orchestrator`) so the top bar never shows truncated slugs.
     */
    fun formatModelDisplayName(rawSlug: String): String {
        val normalized = rawSlug.trim().lowercase(Locale.US)
        if (normalized.isEmpty()) return "Neon"
        return when {
            normalized.contains("neon") -> "Neon"
            normalized.contains("carbon") -> "Carbon"
            normalized.contains("hydrogen") -> "Hydrogen"
            normalized.contains("orchestrator") -> "Orchestrator"
            normalized.contains("opus-5-5") || normalized.contains("opus-5.5") || normalized.contains("opus 5.5") -> "Opus 5.5"
            normalized.contains("sonnet-5-5") || normalized.contains("sonnet-5.5") || normalized.contains("sonnet 5.5") -> "Sonnet 5.5"
            normalized.contains("opus") -> "Opus"
            normalized.contains("sonnet") -> "Sonnet"
            normalized.contains("haiku") -> "Haiku"
            normalized.contains("2.5-pro") -> "Gemini 2.5 Pro"
            normalized.contains("2.5-flash") -> "Gemini 2.5 Flash"
            normalized.contains("flash") -> "Flash"
            normalized.contains("nano") -> "Nano"
            else -> {
                val stripped = stripEffortSuffix(rawSlug.trim())
                stripped
                    .removePrefix("gemini-4-")
                    .removePrefix("gemini-")
                    .removePrefix("claude-")
                    .split('-', '_')
                    .filter { it.isNotBlank() }
                    .joinToString(" ") { part ->
                        part.replaceFirstChar { ch ->
                            if (ch.isLowerCase()) ch.titlecase(Locale.US) else ch.toString()
                        }
                    }
                    .ifBlank { rawSlug.trim() }
            }
        }
    }

    fun formatEffortLabel(effort: ReasoningEffort): String = when (effort) {
        ReasoningEffort.LOW -> "Low"
        ReasoningEffort.MEDIUM -> "Medium"
        ReasoningEffort.HIGH -> "High"
        ReasoningEffort.XHIGH -> "XHigh"
        ReasoningEffort.MAX -> "Max"
    }

    /**
     * Strips any trailing `-low` / `-medium` / `-high` / `-xhigh` / `-max` effort suffix from a
     * model slug so model family and effort can be toggled independently.
     */
    fun stripEffortSuffix(slug: String): String {
        val trimmed = slug.trim()
        for (effort in ReasoningEffort.entries) {
            val suffix = "-${effort.cliValue}"
            if (trimmed.endsWith(suffix, ignoreCase = true) && trimmed.length > suffix.length) {
                return trimmed.dropLast(suffix.length)
            }
        }
        return trimmed
    }

    /**
     * Re-applies the selected [effort] suffix when the model family uses effort-suffixed slugs
     * (e.g. `gemini-4-neon-high` + `LOW` -> `gemini-4-neon-low`).
     */
    fun resolveModelSlugWithEffort(currentSlug: String, effort: ReasoningEffort): String {
        val trimmed = currentSlug.trim()
        if (trimmed.isEmpty()) return trimmed
        val hasEffortSuffix = ReasoningEffort.entries.any {
            trimmed.endsWith("-${it.cliValue}", ignoreCase = true)
        }
        if (!hasEffortSuffix) return trimmed
        return "${stripEffortSuffix(trimmed)}-${effort.cliValue}"
    }

    /**
     * Deduplicates raw model slugs by display family name for the model quick-switch sheet while
     * preserving order.
     */
    fun distinctModelFamilies(slugs: List<String>): List<String> {
        val seenFamilies = HashSet<String>()
        return slugs.filter { slug ->
            val family = formatModelDisplayName(slug).lowercase(Locale.US)
            seenFamilies.add(family)
        }
    }

    fun contextWindowLimitForModel(modelSlug: String): Long =
        ModelCatalogMapper.contextWindowForModel(modelSlug)

    fun calculateContextUsageRatio(usedTokens: Long, maxTokens: Long): Double {
        if (maxTokens <= 0L) return 0.0
        return (usedTokens.coerceAtLeast(0L).toDouble() / maxTokens.toDouble()).coerceIn(0.0, 1.0)
    }

    fun contextWarningLevel(usedTokens: Long, maxTokens: Long): ContextWarningLevel {
        val ratio = calculateContextUsageRatio(usedTokens, maxTokens)
        return when {
            ratio > 0.90 -> ContextWarningLevel.CRITICAL
            ratio > 0.70 -> ContextWarningLevel.WARNING
            else -> ContextWarningLevel.NORMAL
        }
    }

    /**
     * Formats context window usage like `18.5K / 1.0M (1.9%)`.
     */
    fun formatContextWindowSummary(usedTokens: Long, maxTokens: Long): String {
        val usedText = formatTokenCount(usedTokens)
        val maxText = formatCompactCapacity(maxTokens)
        val pct = String.format(Locale.US, "%.1f%%", calculateContextUsageRatio(usedTokens, maxTokens) * 100.0)
        return "$usedText / $maxText ($pct)"
    }

    private fun formatCompactCapacity(tokens: Long): String {
        val safe = tokens.coerceAtLeast(0L)
        return when {
            safe >= 1_000_000L && safe % 1_000_000L == 0L -> "${safe / 1_000_000L}.0M"
            safe >= 1_000_000L -> String.format(Locale.US, "%.1fM", safe / 1_000_000.0)
            safe >= 1_000L -> "${safe / 1_000L}K"
            else -> safe.toString()
        }
    }

    /**
     * Returns matching slash commands when [input] starts with `/`.
     */
    fun filterSlashCommands(
        input: String,
        commands: List<SlashCommandSpec> = DEFAULT_SLASH_COMMANDS,
    ): List<SlashCommandSpec> {
        val trimmed = input.trimStart()
        if (!trimmed.startsWith("/")) return emptyList()
        if (trimmed.contains(' ') || trimmed.contains('\n')) return emptyList()
        val query = trimmed.lowercase(Locale.US)
        return commands.filter { it.command.lowercase(Locale.US).startsWith(query) }
    }

    /**
     * Extracts the active `@file` token query at the end of [input], or `null` if not typing `@`.
     */
    fun extractAtFileQuery(input: String): String? {
        if (input.isEmpty()) return null
        val lastAt = input.lastIndexOf('@')
        if (lastAt < 0) return null
        if (lastAt > 0 && !input[lastAt - 1].isWhitespace()) return null
        val tail = input.substring(lastAt + 1)
        if (tail.any { it.isWhitespace() }) return null
        return tail
    }

    fun filterWorkspaceFiles(
        entries: List<WorkspaceFileEntry>,
        query: String,
        maxResults: Int = 8,
    ): List<WorkspaceFileEntry> {
        val q = query.trim().lowercase(Locale.US)
        return entries
            .filter { entry ->
                q.isEmpty() ||
                    entry.name.lowercase(Locale.US).contains(q) ||
                    entry.relativePath.lowercase(Locale.US).contains(q)
            }
            .sortedWith(compareBy<WorkspaceFileEntry> { it.isDirectory }.thenBy { it.name.lowercase(Locale.US) })
            .take(maxResults)
    }

    fun replaceAtFileQuery(input: String, relativePath: String): String {
        val lastAt = input.lastIndexOf('@')
        if (lastAt < 0) return "$input @$relativePath "
        return input.substring(0, lastAt) + "@$relativePath "
    }

    fun formatTokenCount(count: Long): String {
        val safe = count.coerceAtLeast(0L)
        return when {
            safe < 1_000L -> safe.toString()
            safe < 1_000_000L -> String.format(Locale.US, "%.1fK", safe / 1_000.0)
            else -> String.format(Locale.US, "%.2fM", safe / 1_000_000.0)
        }
    }

    fun formatExactTokenCount(count: Long): String {
        val safe = count.coerceAtLeast(0L)
        return NumberFormat.getIntegerInstance(Locale.US).format(safe)
    }

    /**
     * Formats a normalized cache hit ratio in `[0.0, 1.0]` as a one-decimal percentage string (e.g. `99.1%`).
     */
    fun formatCacheHitRatePercent(rate: Double): String {
        val normalized = if (rate.isNaN() || rate.isInfinite()) {
            0.0
        } else {
            rate.coerceIn(0.0, 1.0)
        }
        return String.format(Locale.US, "%.1f%%", normalized * 100.0)
    }

    fun formatDurationSeconds(seconds: Double?): String {
        if (seconds == null || seconds.isNaN() || seconds.isInfinite() || seconds < 0.0) {
            return "--"
        }
        return if (seconds < 1.0) {
            "${(seconds * 1000.0).roundToInt()}ms"
        } else {
            String.format(Locale.US, "%.1fs", seconds)
        }
    }

    /**
     * Coarse human-readable relative time for drawer conversation history, safe for unit tests.
     */
    fun formatRelativeTime(timestampEpochMs: Long, nowEpochMs: Long = System.currentTimeMillis()): String {
        if (timestampEpochMs <= 0L) return "未知时间"
        val elapsedMs = (nowEpochMs - timestampEpochMs).coerceAtLeast(0L)
        val minutes = elapsedMs / 60_000L
        return when {
            minutes < 1L -> "刚刚"
            minutes < 60L -> "${minutes} 分钟前"
            minutes < 24L * 60L -> "${minutes / 60L} 小时前"
            else -> "${minutes / (24L * 60L)} 天前"
        }
    }

    fun formatByteSize(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe < 1_024L -> "$safe B"
            safe < 1_024L * 1_024L -> String.format(Locale.US, "%.1f KB", safe / 1_024.0)
            else -> String.format(Locale.US, "%.2f MB", safe / (1_024.0 * 1_024.0))
        }
    }

    /**
     * Validates optional proxy URL strings (`http://`, `https://`, `socks5://`, `socks5h://`).
     * Blank strings are treated as valid (meaning unset).
     */
    fun isValidProxyUrl(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return true
        if (trimmed.any { it.isWhitespace() }) return false
        return runCatching {
            val uri = URI(trimmed)
            val scheme = uri.scheme?.lowercase(Locale.US)
            val allowedScheme = scheme in setOf("http", "https", "socks5", "socks5h")
            val hasHost = !uri.host.isNullOrBlank()
            val validPort = uri.port == -1 || uri.port in 1..65_535
            allowedScheme && hasHost && validPort
        }.getOrDefault(false)
    }

    /**
     * Parses `agy models` stdout into deduplicated model slugs.
     */
    fun parseModelListOutput(rawOutput: String): List<String> {
        if (rawOutput.isBlank()) return emptyList()
        val slugPattern = Regex("""^[a-zA-Z0-9][a-zA-Z0-9._:/-]{1,80}$""")
        return rawOutput
            .lineSequence()
            .map { it.trim().removePrefix("- ").removePrefix("* ").trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .mapNotNull { line ->
                val token = line.split(Regex("""\s+""")).firstOrNull()?.trim(',')
                if (token != null && slugPattern.matches(token) && !token.equals("models", ignoreCase = true)) {
                    token
                } else {
                    null
                }
            }
            .distinct()
            .toList()
    }

    fun operationTypeLabel(type: HighRiskOperationType): String = when (type) {
        HighRiskOperationType.FILE_DELETE -> "文件删除"
        HighRiskOperationType.SHELL_EXEC -> "Shell 命令执行"
        HighRiskOperationType.NETWORK_EGRESS -> "网络外发请求"
        HighRiskOperationType.REMOTE_SSH -> "SSH 远程执行"
        HighRiskOperationType.DEVICE_CONTROL -> "设备操控 / Shizuku"
    }

    fun riskLevelLabel(level: RiskLevel): String = when (level) {
        RiskLevel.MEDIUM -> "中风险"
        RiskLevel.HIGH -> "高风险"
        RiskLevel.CRITICAL -> "极高风险"
    }

    fun resultStatusLabel(status: ResultStatus): String = when (status) {
        ResultStatus.SUCCESS -> "完成"
        ResultStatus.ERROR -> "错误"
        ResultStatus.CANCELED -> "已取消"
        ResultStatus.INTERRUPTED -> "已中断"
        ResultStatus.INVALID -> "协议无效"
        ResultStatus.WAITING -> "等待中"
        ResultStatus.RUNNING -> "运行中"
        ResultStatus.UNKNOWN -> "未知状态"
    }

    fun mcpStatusLabel(status: McpServerStatus): String = when (status) {
        McpServerStatus.DISABLED -> "已关闭 (DISABLED)"
        McpServerStatus.READY_STUB -> "Phase 2 空桩待命 (READY_STUB)"
        McpServerStatus.RUNNING -> "运行中 (RUNNING)"
        McpServerStatus.ERROR -> "异常 (ERROR)"
    }

    /**
     * Parses a `plugin[@marketplace]` install spec into its id and optional marketplace parts.
     * A blank or malformed spec yields `null` so callers can surface a user-facing error.
     */
    fun parsePluginSpec(rawSpec: String): Pair<String, String?>? {
        val trimmed = rawSpec.trim()
        if (trimmed.isEmpty()) return null
        val idPattern = Regex("""^[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}$""")
        val atIndex = trimmed.lastIndexOf('@')
        if (atIndex < 0) {
            return if (idPattern.matches(trimmed)) trimmed to null else null
        }
        val id = trimmed.substring(0, atIndex)
        val marketplace = trimmed.substring(atIndex + 1).takeIf { it.isNotBlank() }
        return if (idPattern.matches(id) && marketplace != null && marketplace.none { it.isWhitespace() }) {
            id to marketplace
        } else {
            null
        }
    }
}
