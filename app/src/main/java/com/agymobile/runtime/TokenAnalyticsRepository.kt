package com.agymobile.runtime

import android.database.sqlite.SQLiteDatabase
import com.agymobile.contract.ActiveBrainRoute
import com.agymobile.contract.ProjectRecord
import com.agymobile.contract.TokenUsage
import com.agymobile.ui.state.ChatMessageItem
import com.agymobile.ui.state.StoredConversation
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.Locale

enum class AnalyticsQuotaPool(val id: String) {
    GEMINI_MODELS("gemini_models"),
    CLAUDE_GPT("claude_gpt"),
    SECONDARY_API("secondary_api"),
}

data class ModelPricingRate(
    val inputPerMillionUsd: Double,
    val outputPerMillionUsd: Double,
    val cacheReadPerMillionUsd: Double,
    val thinkingPerMillionUsd: Double,
)

data class DailyTokenActivity(
    val dateIso: String,
    val epochDay: Long,
    val totalTokens: Long,
    val conversationCount: Int,
    val intensityLevel: Int,
)

data class TokenRankingItem(
    val id: String,
    val label: String,
    val subtitle: String = "",
    val inputTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val thinkingTokens: Long = 0L,
    val cacheReadTokens: Long = 0L,
    val totalTokens: Long = 0L,
    val conversationCount: Int = 0,
    val turnCount: Int = 0,
    val cacheHitRate: Double = 0.0,
    val estimatedCostUsd: Double = 0.0,
    val shareRatio: Double = 0.0,
)

data class HistoricalDbProbeResult(
    val available: Boolean = false,
    val historicalConversationCount: Int = 0,
    val extraDistinctConversationCount: Int = 0,
    val dailySessionCounts: Map<LocalDate, Int> = emptyMap(),
)

data class TokenAnalyticsSnapshot(
    val generatedAtMs: Long = 0L,
    val totalConversations: Int = 0,
    val localConversations: Int = 0,
    val historicalDbConversations: Int = 0,
    val historicalDbAvailable: Boolean = false,
    val totalTurns: Int = 0,
    val totalInputTokens: Long = 0L,
    val totalOutputTokens: Long = 0L,
    val totalThinkingTokens: Long = 0L,
    val totalCacheReadTokens: Long = 0L,
    val totalTokens: Long = 0L,
    val cacheHitRate: Double = 0.0,
    val estimatedCostUsd: Double = 0.0,
    val heatmapDays: List<DailyTokenActivity> = emptyList(),
    val modelRankings: List<TokenRankingItem> = emptyList(),
    val poolRankings: List<TokenRankingItem> = emptyList(),
    val projectRankings: List<TokenRankingItem> = emptyList(),
    val topConversations: List<TokenRankingItem> = emptyList(),
)

fun interface ConversationSummariesDbProbe {
    fun probe(
        knownRemoteIds: Set<String>,
        zoneId: ZoneId,
    ): HistoricalDbProbeResult
}

/**
 * Strictly read-only probe of `<agyHome>/.gemini/antigravity-cli/conversation_summaries.db`.
 * Safely degrades to `HistoricalDbProbeResult(available = false)` when the database does not
 * exist, is unreadable, or runs under JVM unit tests where Android `SQLiteDatabase` is stubbed.
 */
class AndroidReadOnlySummariesDbProbe(
    private val agyHomeDirProvider: () -> File?,
) : ConversationSummariesDbProbe {

    override fun probe(
        knownRemoteIds: Set<String>,
        zoneId: ZoneId,
    ): HistoricalDbProbeResult {
        val homeDir = agyHomeDirProvider() ?: return HistoricalDbProbeResult()
        val dbFile = File(homeDir, ".gemini/antigravity-cli/conversation_summaries.db")
        if (!dbFile.exists() || !dbFile.isFile || !dbFile.canRead()) {
            return HistoricalDbProbeResult()
        }

        return runCatching {
            var db: SQLiteDatabase? = null
            try {
                db = SQLiteDatabase.openDatabase(
                    dbFile.absolutePath,
                    null,
                    SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                ) ?: return@runCatching HistoricalDbProbeResult()

                val dailyCounts = LinkedHashMap<LocalDate, Int>()
                var totalRows = 0
                var extraDistinct = 0
                db.rawQuery(
                    "SELECT conversation_id, last_modified_time FROM conversation_summaries",
                    null,
                )?.use { cursor ->
                    val idIdx = cursor.getColumnIndex("conversation_id")
                    val timeIdx = cursor.getColumnIndex("last_modified_time")
                    while (cursor.moveToNext()) {
                        totalRows += 1
                        val convId = if (idIdx >= 0) cursor.getString(idIdx)?.trim().orEmpty() else ""
                        val isKnownLocal = convId.isNotEmpty() && convId in knownRemoteIds
                        if (!isKnownLocal) {
                            extraDistinct += 1
                            val rawTime = if (timeIdx >= 0) cursor.getString(timeIdx) else null
                            val date = parseSqlDate(rawTime, zoneId)
                            if (date != null) {
                                dailyCounts[date] = (dailyCounts[date] ?: 0) + 1
                            }
                        }
                    }
                }
                HistoricalDbProbeResult(
                    available = true,
                    historicalConversationCount = totalRows,
                    extraDistinctConversationCount = extraDistinct,
                    dailySessionCounts = dailyCounts,
                )
            } finally {
                runCatching { db?.close() }
            }
        }.getOrElse { HistoricalDbProbeResult() }
    }

    internal fun parseSqlDate(rawTime: String?, zoneId: ZoneId): LocalDate? {
        val trimmed = rawTime?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val normalized = if (trimmed.length > 10 && trimmed[10] == ' ') {
            trimmed.substring(0, 10) + "T" + trimmed.substring(11)
        } else {
            trimmed
        }
        return runCatching {
            OffsetDateTime.parse(normalized).atZoneSameInstant(zoneId).toLocalDate()
        }.getOrNull()
            ?: runCatching {
                Instant.parse(normalized).atZone(zoneId).toLocalDate()
            }.getOrNull()
            ?: runCatching {
                LocalDate.parse(trimmed.take(10))
            }.getOrNull()
    }
}

/**
 * Native read-only Token analytics aggregator aligned with desktop `chuanban-token-analytics`.
 *
 * Computes 4 core KPIs, an 84-day (12-week) activity heatmap, and 4 ranking dimensions
 * (by model, quota pool, project, and top 20 conversations), plus read-only SQLite historical
 * conversation count probing.
 */
class TokenAnalyticsRepository(
    private val agyHomeDirProvider: () -> File? = { null },
    private val dbProbe: ConversationSummariesDbProbe = AndroidReadOnlySummariesDbProbe(agyHomeDirProvider),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val zoneId: ZoneId = ZoneId.systemDefault(),
) {

    private data class MutableBucket(
        val id: String,
        val label: String,
        val subtitle: String = "",
        var inputTokens: Long = 0L,
        var outputTokens: Long = 0L,
        var thinkingTokens: Long = 0L,
        var cacheReadTokens: Long = 0L,
        var totalTokens: Long = 0L,
        var conversationCount: Int = 0,
        var turnCount: Int = 0,
        var estimatedCostUsd: Double = 0.0,
    ) {
        fun addUsage(
            usage: TokenUsage,
            turns: Int,
            costUsd: Double,
            addConversation: Boolean = true,
        ) {
            inputTokens += usage.inputTokens
            outputTokens += usage.outputTokens
            thinkingTokens += usage.thinkingTokens
            cacheReadTokens += usage.cacheReadTokens
            totalTokens += resolvedTotal(usage)
            if (addConversation) {
                conversationCount += 1
            }
            turnCount += turns
            estimatedCostUsd += costUsd
        }

        fun toRanking(grandTotalTokens: Long): TokenRankingItem {
            val promptTokens = inputTokens + cacheReadTokens
            val hitRate = if (promptTokens > 0L) {
                cacheReadTokens.toDouble() / promptTokens.toDouble()
            } else {
                0.0
            }
            val share = if (grandTotalTokens > 0L) {
                (totalTokens.toDouble() / grandTotalTokens.toDouble()).coerceIn(0.0, 1.0)
            } else {
                0.0
            }
            return TokenRankingItem(
                id = id,
                label = label,
                subtitle = subtitle,
                inputTokens = inputTokens,
                outputTokens = outputTokens,
                thinkingTokens = thinkingTokens,
                cacheReadTokens = cacheReadTokens,
                totalTokens = totalTokens,
                conversationCount = conversationCount,
                turnCount = turnCount,
                cacheHitRate = hitRate,
                estimatedCostUsd = estimatedCostUsd,
                shareRatio = share,
            )
        }
    }

    private data class ConversationExtractedUsage(
        val usage: TokenUsage,
        val turnCount: Int,
        val dailyTokens: Map<LocalDate, Long>,
    )

    fun aggregate(
        conversations: List<StoredConversation>,
        projects: List<ProjectRecord> = emptyList(),
        defaultModelSlug: String = "",
    ): TokenAnalyticsSnapshot {
        val nowMs = clock()
        val today = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
        val startDate = today.minusDays((HEATMAP_DAYS - 1).toLong())

        val projectNameById = LinkedHashMap<String, String>(projects.size + 2)
        projectNameById[StoredConversation.DEFAULT_PROJECT_ID] = "默认工作区"
        projectNameById["local_default"] = "默认工作区"
        for (project in projects) {
            projectNameById[project.id] = project.name.ifBlank { project.id }
        }

        var totalInput = 0L
        var totalOutput = 0L
        var totalThinking = 0L
        var totalCacheRead = 0L
        var totalTokens = 0L
        var totalTurns = 0
        var totalCostUsd = 0.0

        val modelBuckets = LinkedHashMap<String, MutableBucket>()
        val poolBuckets = LinkedHashMap<AnalyticsQuotaPool, MutableBucket>()
        val projectBuckets = LinkedHashMap<String, MutableBucket>()
        val sessionItems = ArrayList<TokenRankingItem>(conversations.size)

        val dailyTokensMap = LinkedHashMap<LocalDate, Long>()
        val dailyConversationIds = LinkedHashMap<LocalDate, MutableSet<String>>()
        val knownRemoteIds = HashSet<String>(conversations.size)

        for (conv in conversations) {
            conv.remoteConversationId?.trim()?.takeIf { it.isNotEmpty() }?.let { knownRemoteIds.add(it) }
            knownRemoteIds.add(conv.id)

            val extracted = extractConversationUsage(conv)
            val usage = extracted.usage
            val convTotalTokens = resolvedTotal(usage)
            val effectiveModel = conv.modelSlug.trim().ifEmpty { defaultModelSlug.trim() }.ifEmpty { "gemini-4-hydrogen-high" }
            val modelDisplay = displayNameForModel(effectiveModel)
            val modelKey = canonicalModelKey(effectiveModel)
            val pool = classifyQuotaPool(effectiveModel, conv.brainRoute)
            val costUsd = estimateCostUsd(
                modelSlug = effectiveModel,
                inputTokens = usage.inputTokens,
                outputTokens = usage.outputTokens,
                thinkingTokens = usage.thinkingTokens,
                cacheReadTokens = usage.cacheReadTokens,
            )

            totalInput += usage.inputTokens
            totalOutput += usage.outputTokens
            totalThinking += usage.thinkingTokens
            totalCacheRead += usage.cacheReadTokens
            totalTokens += convTotalTokens
            totalTurns += extracted.turnCount
            totalCostUsd += costUsd

            // Model ranking
            modelBuckets.getOrPut(modelKey) {
                MutableBucket(
                    id = modelKey,
                    label = modelDisplay,
                    subtitle = poolLabel(pool),
                )
            }.addUsage(usage, extracted.turnCount, costUsd)

            // Quota pool ranking
            poolBuckets.getOrPut(pool) {
                MutableBucket(
                    id = pool.id,
                    label = poolLabel(pool),
                    subtitle = pool.name,
                )
            }.addUsage(usage, extracted.turnCount, costUsd)

            // Project ranking
            val projectId = conv.projectId.trim().ifEmpty { StoredConversation.DEFAULT_PROJECT_ID }
            val projectLabel = projectNameById[projectId] ?: projectId
            projectBuckets.getOrPut(projectId) {
                MutableBucket(
                    id = projectId,
                    label = projectLabel,
                )
            }.addUsage(usage, extracted.turnCount, costUsd)

            // Session item
            val convPrompt = usage.inputTokens + usage.cacheReadTokens
            val convHitRate = if (convPrompt > 0L) {
                usage.cacheReadTokens.toDouble() / convPrompt.toDouble()
            } else {
                0.0
            }
            if (convTotalTokens > 0L || extracted.turnCount > 0 || conv.messages.isNotEmpty()) {
                sessionItems += TokenRankingItem(
                    id = conv.id,
                    label = conv.title.trim().ifEmpty { "未命名会话" },
                    subtitle = "$modelDisplay · ${poolLabel(pool)}",
                    inputTokens = usage.inputTokens,
                    outputTokens = usage.outputTokens,
                    thinkingTokens = usage.thinkingTokens,
                    cacheReadTokens = usage.cacheReadTokens,
                    totalTokens = convTotalTokens,
                    conversationCount = 1,
                    turnCount = extracted.turnCount,
                    cacheHitRate = convHitRate,
                    estimatedCostUsd = costUsd,
                    shareRatio = 0.0,
                )
            }

            // Daily heatmap aggregation
            for ((date, dayTokens) in extracted.dailyTokens) {
                if (!date.isBefore(startDate) && !date.isAfter(today)) {
                    dailyTokensMap[date] = (dailyTokensMap[date] ?: 0L) + dayTokens
                    dailyConversationIds.getOrPut(date) { HashSet() }.add(conv.id)
                }
            }
        }

        // Safely probe CLI conversation_summaries.db (never throws on missing/stubbed DB)
        val dbResult = runCatching {
            dbProbe.probe(knownRemoteIds = knownRemoteIds, zoneId = zoneId)
        }.getOrElse { HistoricalDbProbeResult() }

        val dailyExtraDbCount = LinkedHashMap<LocalDate, Int>()
        if (dbResult.available) {
            for ((date, cnt) in dbResult.dailySessionCounts) {
                if (!date.isBefore(startDate) && !date.isAfter(today) && cnt > 0) {
                    dailyExtraDbCount[date] = (dailyExtraDbCount[date] ?: 0) + cnt
                }
            }
        }

        // Compute 84-day heatmap with 0..4 intensity scale
        val maxDailyTokens = dailyTokensMap.values.maxOrNull() ?: 0L
        val heatmapDays = ArrayList<DailyTokenActivity>(HEATMAP_DAYS)
        for (offset in 0 until HEATMAP_DAYS) {
            val date = startDate.plusDays(offset.toLong())
            val dayTokens = dailyTokensMap[date] ?: 0L
            val dayConvCount = (dailyConversationIds[date]?.size ?: 0) + (dailyExtraDbCount[date] ?: 0)
            val intensity = computeIntensityLevel(
                tokens = dayTokens,
                sessionCount = dayConvCount,
                maxTokens = maxDailyTokens,
            )
            heatmapDays += DailyTokenActivity(
                dateIso = date.toString(),
                epochDay = date.toEpochDay(),
                totalTokens = dayTokens,
                conversationCount = dayConvCount,
                intensityLevel = intensity,
            )
        }

        val totalPrompt = totalInput + totalCacheRead
        val overallHitRate = if (totalPrompt > 0L) {
            totalCacheRead.toDouble() / totalPrompt.toDouble()
        } else {
            0.0
        }

        val modelRankings = modelBuckets.values
            .map { it.toRanking(totalTokens) }
            .sortedByDescending { it.totalTokens }

        val poolRankings = poolBuckets.values
            .map { it.toRanking(totalTokens) }
            .sortedByDescending { it.totalTokens }

        val projectRankings = projectBuckets.values
            .map { it.toRanking(totalTokens) }
            .sortedByDescending { it.totalTokens }

        val topConversations = sessionItems
            .sortedByDescending { it.totalTokens }
            .take(TOP_CONVERSATIONS_LIMIT)
            .map { item ->
                val share = if (totalTokens > 0L) {
                    (item.totalTokens.toDouble() / totalTokens.toDouble()).coerceIn(0.0, 1.0)
                } else {
                    0.0
                }
                item.copy(shareRatio = share)
            }

        val localCount = conversations.size
        val combinedConversationCount = localCount +
            if (dbResult.available) dbResult.extraDistinctConversationCount else 0

        return TokenAnalyticsSnapshot(
            generatedAtMs = nowMs,
            totalConversations = combinedConversationCount,
            localConversations = localCount,
            historicalDbConversations = dbResult.historicalConversationCount,
            historicalDbAvailable = dbResult.available,
            totalTurns = totalTurns,
            totalInputTokens = totalInput,
            totalOutputTokens = totalOutput,
            totalThinkingTokens = totalThinking,
            totalCacheReadTokens = totalCacheRead,
            totalTokens = totalTokens,
            cacheHitRate = overallHitRate,
            estimatedCostUsd = totalCostUsd,
            heatmapDays = heatmapDays,
            modelRankings = modelRankings,
            poolRankings = poolRankings,
            projectRankings = projectRankings,
            topConversations = topConversations,
        )
    }

    private fun extractConversationUsage(conv: StoredConversation): ConversationExtractedUsage {
        val turnTimestamps = LinkedHashMap<Int, Long>()
        for (msg in conv.messages) {
            if (msg.timestampEpochMs > 0L) {
                val prev = turnTimestamps[msg.turnNumber] ?: 0L
                if (msg.timestampEpochMs > prev) {
                    turnTimestamps[msg.turnNumber] = msg.timestampEpochMs
                }
            }
        }
        val fallbackEpoch = conv.lastMessageAtEpochMs.takeIf { it > 0L }
            ?: conv.messages.lastOrNull { it.timestampEpochMs > 0L }?.timestampEpochMs

        val dailyTokens = LinkedHashMap<LocalDate, Long>()

        if (conv.turnHistory.isNotEmpty()) {
            var sumIn = 0L
            var sumOut = 0L
            var sumThink = 0L
            var sumCache = 0L
            var sumTotal = 0L

            for (turn in conv.turnHistory) {
                val delta = turn.turnDelta
                sumIn += delta.inputTokens
                sumOut += delta.outputTokens
                sumThink += delta.thinkingTokens
                sumCache += delta.cacheReadTokens
                val turnTotal = resolvedTotal(delta)
                sumTotal += turnTotal

                val ts = turnTimestamps[turn.turnNumber] ?: fallbackEpoch
                if (ts != null && ts > 0L) {
                    val date = Instant.ofEpochMilli(ts).atZone(zoneId).toLocalDate()
                    dailyTokens[date] = (dailyTokens[date] ?: 0L) + turnTotal
                }
            }

            // Reconcile with cumulativeUsage if cumulative carries additional unrecorded delta.
            val cum = conv.cumulativeUsage
            val cumTotal = resolvedTotal(cum)
            val finalIn = maxOf(sumIn, cum.inputTokens)
            val finalOut = maxOf(sumOut, cum.outputTokens)
            val finalThink = maxOf(sumThink, cum.thinkingTokens)
            val finalCache = maxOf(sumCache, cum.cacheReadTokens)
            val finalTotal = maxOf(sumTotal, cumTotal, finalIn + finalOut)

            if (finalTotal > sumTotal && fallbackEpoch != null && fallbackEpoch > 0L) {
                val date = Instant.ofEpochMilli(fallbackEpoch).atZone(zoneId).toLocalDate()
                dailyTokens[date] = (dailyTokens[date] ?: 0L) + (finalTotal - sumTotal)
            }

            return ConversationExtractedUsage(
                usage = TokenUsage(
                    inputTokens = finalIn,
                    outputTokens = finalOut,
                    thinkingTokens = finalThink,
                    cacheReadTokens = finalCache,
                    totalTokens = finalTotal,
                ),
                turnCount = conv.turnHistory.size,
                dailyTokens = dailyTokens,
            )
        }

        val cum = conv.cumulativeUsage
        val cumTotal = resolvedTotal(cum)
        val userTurns = conv.messages.count { it is ChatMessageItem.User }
        if (cumTotal > 0L || cum.cacheReadTokens > 0L || cum.thinkingTokens > 0L) {
            if (fallbackEpoch != null && fallbackEpoch > 0L) {
                val date = Instant.ofEpochMilli(fallbackEpoch).atZone(zoneId).toLocalDate()
                dailyTokens[date] = cumTotal
            }
            return ConversationExtractedUsage(
                usage = cum.copy(totalTokens = cumTotal),
                turnCount = userTurns.coerceAtLeast(1),
                dailyTokens = dailyTokens,
            )
        }

        // Fallback to message-level stepUsage if neither turnHistory nor cumulativeUsage was stored.
        var stepIn = 0L
        var stepOut = 0L
        var stepThink = 0L
        var stepCache = 0L
        var stepTotal = 0L
        for (msg in conv.messages) {
            val stepUsage = when (msg) {
                is ChatMessageItem.AgentMessage -> msg.stepUsage
                is ChatMessageItem.ToolStep -> msg.stepUsage
                else -> null
            } ?: continue
            stepIn += stepUsage.inputTokens
            stepOut += stepUsage.outputTokens
            stepThink += stepUsage.thinkingTokens
            stepCache += stepUsage.cacheReadTokens
            val sTotal = resolvedTotal(stepUsage)
            stepTotal += sTotal
            val ts = msg.timestampEpochMs.takeIf { it > 0L } ?: fallbackEpoch
            if (ts != null && ts > 0L && sTotal > 0L) {
                val date = Instant.ofEpochMilli(ts).atZone(zoneId).toLocalDate()
                dailyTokens[date] = (dailyTokens[date] ?: 0L) + sTotal
            }
        }

        if (fallbackEpoch != null && fallbackEpoch > 0L && dailyTokens.isEmpty() && conv.messages.isNotEmpty()) {
            val date = Instant.ofEpochMilli(fallbackEpoch).atZone(zoneId).toLocalDate()
            dailyTokens[date] = 0L
        }

        return ConversationExtractedUsage(
            usage = TokenUsage(
                inputTokens = stepIn,
                outputTokens = stepOut,
                thinkingTokens = stepThink,
                cacheReadTokens = stepCache,
                totalTokens = stepTotal,
            ),
            turnCount = userTurns,
            dailyTokens = dailyTokens,
        )
    }

    companion object {
        const val HEATMAP_WEEKS: Int = 12
        const val DAYS_PER_WEEK: Int = 7
        const val HEATMAP_DAYS: Int = HEATMAP_WEEKS * DAYS_PER_WEEK
        const val TOP_CONVERSATIONS_LIMIT: Int = 20

        private fun resolvedTotal(usage: TokenUsage): Long =
            usage.totalTokens.takeIf { it > 0L } ?: (usage.inputTokens + usage.outputTokens)

        fun computeIntensityLevel(
            tokens: Long,
            sessionCount: Int,
            maxTokens: Long,
        ): Int {
            if (tokens <= 0L) {
                return if (sessionCount > 0) 1 else 0
            }
            if (maxTokens <= 0L) return 1
            val ratio = tokens.toDouble() / maxTokens.toDouble()
            return when {
                ratio <= 0.25 -> 1
                ratio <= 0.50 -> 2
                ratio <= 0.75 -> 3
                else -> 4
            }
        }

        fun classifyQuotaPool(
            modelSlug: String,
            brainRoute: String = "",
        ): AnalyticsQuotaPool {
            if (brainRoute.equals(ActiveBrainRoute.SECONDARY_API.name, ignoreCase = true)) {
                return AnalyticsQuotaPool.SECONDARY_API
            }
            val lower = modelSlug.trim().lowercase(Locale.US)
            return when {
                lower.contains("deepseek") ||
                    lower.contains("qwen") ||
                    lower.contains("llama") ||
                    lower.contains("mistral") ||
                    lower.contains("openrouter") -> AnalyticsQuotaPool.SECONDARY_API
                lower.contains("claude") ||
                    lower.contains("opus") ||
                    lower.contains("sonnet") ||
                    lower.contains("haiku") ||
                    lower.contains("gpt") ||
                    lower.startsWith("o1") ||
                    lower.startsWith("o3") ||
                    lower.startsWith("o4") -> AnalyticsQuotaPool.CLAUDE_GPT
                else -> AnalyticsQuotaPool.GEMINI_MODELS
            }
        }

        fun poolLabel(pool: AnalyticsQuotaPool): String = when (pool) {
            AnalyticsQuotaPool.GEMINI_MODELS -> "Gemini Models"
            AnalyticsQuotaPool.CLAUDE_GPT -> "Claude / GPT"
            AnalyticsQuotaPool.SECONDARY_API -> "Secondary API"
        }

        fun canonicalModelKey(modelSlug: String): String {
            val trimmed = modelSlug.trim()
            if (trimmed.isEmpty()) return "gemini-4-hydrogen"
            val (familyId, _) = ModelCatalogMapper.extractFamilyAndEffort(trimmed)
            return familyId.ifBlank { trimmed.lowercase(Locale.US) }
        }

        fun displayNameForModel(modelSlug: String): String {
            val trimmed = modelSlug.trim()
            if (trimmed.isEmpty()) return "Hydrogen"
            val mapped = ModelCatalogMapper.displayNameForModelId(trimmed)
            val lower = trimmed.lowercase(Locale.US)
            return when {
                mapped != trimmed && mapped != ModelCatalogMapper.extractFamilyAndEffort(trimmed).first -> mapped
                lower.contains("neon") -> "Neon"
                lower.contains("carbon") -> "Carbon"
                lower.contains("hydrogen") -> "Hydrogen"
                lower.contains("orchestrator") -> "Orchestrator"
                lower.contains("opus-5-5") || lower.contains("opus-5.5") || lower.contains("opus 5.5") -> "Opus 5.5"
                lower.contains("sonnet-5-5") || lower.contains("sonnet-5.5") || lower.contains("sonnet 5.5") -> "Sonnet 5.5"
                else -> trimmed
            }
        }

        /**
         * Public offline API pricing table (USD per 1M tokens) for Gemini / Claude / GPT / DeepSeek.
         */
        fun pricingRateForModel(modelSlug: String): ModelPricingRate {
            val lower = modelSlug.trim().lowercase(Locale.US)
            return when {
                lower.contains("opus") -> ModelPricingRate(
                    inputPerMillionUsd = 15.0,
                    outputPerMillionUsd = 75.0,
                    cacheReadPerMillionUsd = 1.50,
                    thinkingPerMillionUsd = 75.0,
                )
                lower.contains("sonnet") -> ModelPricingRate(
                    inputPerMillionUsd = 3.0,
                    outputPerMillionUsd = 15.0,
                    cacheReadPerMillionUsd = 0.30,
                    thinkingPerMillionUsd = 15.0,
                )
                lower.contains("haiku") -> ModelPricingRate(
                    inputPerMillionUsd = 0.80,
                    outputPerMillionUsd = 4.0,
                    cacheReadPerMillionUsd = 0.08,
                    thinkingPerMillionUsd = 4.0,
                )
                lower.contains("neon") -> ModelPricingRate(
                    inputPerMillionUsd = 2.50,
                    outputPerMillionUsd = 15.0,
                    cacheReadPerMillionUsd = 0.625,
                    thinkingPerMillionUsd = 15.0,
                )
                lower.contains("hydrogen") || lower.contains("2.5-pro") || lower.contains("orchestrator") ->
                    ModelPricingRate(
                        inputPerMillionUsd = 1.25,
                        outputPerMillionUsd = 10.0,
                        cacheReadPerMillionUsd = 0.31,
                        thinkingPerMillionUsd = 10.0,
                    )
                lower.contains("carbon") || lower.contains("2.5-flash") || lower.contains("flash") ->
                    ModelPricingRate(
                        inputPerMillionUsd = 0.30,
                        outputPerMillionUsd = 2.50,
                        cacheReadPerMillionUsd = 0.075,
                        thinkingPerMillionUsd = 2.50,
                    )
                lower.contains("deepseek") -> ModelPricingRate(
                    inputPerMillionUsd = 0.55,
                    outputPerMillionUsd = 2.19,
                    cacheReadPerMillionUsd = 0.14,
                    thinkingPerMillionUsd = 2.19,
                )
                lower.startsWith("o1") || lower.startsWith("o3") || lower.startsWith("o4") ->
                    ModelPricingRate(
                        inputPerMillionUsd = 10.0,
                        outputPerMillionUsd = 40.0,
                        cacheReadPerMillionUsd = 2.50,
                        thinkingPerMillionUsd = 40.0,
                    )
                lower.contains("gpt") -> ModelPricingRate(
                    inputPerMillionUsd = 2.50,
                    outputPerMillionUsd = 10.0,
                    cacheReadPerMillionUsd = 0.625,
                    thinkingPerMillionUsd = 10.0,
                )
                else -> ModelPricingRate(
                    inputPerMillionUsd = 1.25,
                    outputPerMillionUsd = 5.0,
                    cacheReadPerMillionUsd = 0.30,
                    thinkingPerMillionUsd = 5.0,
                )
            }
        }

        fun estimateCostUsd(
            modelSlug: String,
            inputTokens: Long,
            outputTokens: Long,
            thinkingTokens: Long,
            cacheReadTokens: Long,
        ): Double {
            val rate = pricingRateForModel(modelSlug)
            val perMillion = 1_000_000.0
            return (inputTokens.coerceAtLeast(0L) / perMillion) * rate.inputPerMillionUsd +
                (outputTokens.coerceAtLeast(0L) / perMillion) * rate.outputPerMillionUsd +
                (thinkingTokens.coerceAtLeast(0L) / perMillion) * rate.thinkingPerMillionUsd +
                (cacheReadTokens.coerceAtLeast(0L) / perMillion) * rate.cacheReadPerMillionUsd
        }
    }
}
