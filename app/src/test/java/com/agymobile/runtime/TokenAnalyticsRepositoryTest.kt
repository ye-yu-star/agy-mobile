package com.agymobile.runtime

import com.agymobile.contract.ActiveBrainRoute
import com.agymobile.contract.ProjectRecord
import com.agymobile.contract.TokenUsage
import com.agymobile.contract.TurnUsageMetrics
import com.agymobile.ui.state.ChatMessageItem
import com.agymobile.ui.state.StoredConversation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

class TokenAnalyticsRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `aggregates KPIs cache hit rate offline API cost 84-day heatmap and all 4 rankings`() {
        val nowInstant = Instant.parse("2026-12-06T12:00:00Z")
        val nowMs = nowInstant.toEpochMilli()
        val twoDaysAgoMs = Instant.parse("2026-12-04T10:00:00Z").toEpochMilli()
        val tenDaysAgoMs = Instant.parse("2026-11-26T08:00:00Z").toEpochMilli()

        val projects = listOf(
            ProjectRecord(id = "proj-mobile", name = "agy-mobile", workspacePath = "/ws/mobile"),
            ProjectRecord(id = "proj-backend", name = "backend-api", workspacePath = "/ws/backend"),
        )

        val conv1Turn1 = TokenUsage(
            inputTokens = 100_000L,
            outputTokens = 20_000L,
            thinkingTokens = 10_000L,
            cacheReadTokens = 300_000L,
            totalTokens = 120_000L,
        )
        val conv1Turn2 = TokenUsage(
            inputTokens = 50_000L,
            outputTokens = 10_000L,
            thinkingTokens = 0L,
            cacheReadTokens = 150_000L,
            totalTokens = 60_000L,
        )
        val conv1Cum = TokenUsage(
            inputTokens = 150_000L,
            outputTokens = 30_000L,
            thinkingTokens = 10_000L,
            cacheReadTokens = 450_000L,
            totalTokens = 180_000L,
        )

        val conv1 = StoredConversation(
            id = "c1",
            remoteConversationId = "remote-1",
            title = "Build S2.5 Quota UI",
            lastMessageAtEpochMs = nowMs,
            projectId = "proj-mobile",
            modelSlug = "gemini-4-neon-high",
            brainRoute = ActiveBrainRoute.AGY_OFFICIAL_CLI.name,
            cumulativeUsage = conv1Cum,
            turnHistory = listOf(
                TurnUsageMetrics(turnNumber = 1, turnDelta = conv1Turn1, cumulative = conv1Turn1),
                TurnUsageMetrics(turnNumber = 2, turnDelta = conv1Turn2, cumulative = conv1Cum),
            ),
            messages = listOf(
                ChatMessageItem.User("u1", 1, "Hi", twoDaysAgoMs),
                ChatMessageItem.User("u2", 2, "Finish", nowMs),
            ),
        )

        val conv2Usage = TokenUsage(
            inputTokens = 200_000L,
            outputTokens = 50_000L,
            thinkingTokens = 0L,
            cacheReadTokens = 0L,
            totalTokens = 250_000L,
        )
        val conv2 = StoredConversation(
            id = "c2",
            title = "Refactor Auth Flow",
            lastMessageAtEpochMs = tenDaysAgoMs,
            projectId = "proj-backend",
            modelSlug = "claude-sonnet-5-5-medium",
            brainRoute = ActiveBrainRoute.AGY_OFFICIAL_CLI.name,
            cumulativeUsage = conv2Usage,
            turnHistory = listOf(
                TurnUsageMetrics(turnNumber = 1, turnDelta = conv2Usage, cumulative = conv2Usage),
            ),
            messages = listOf(
                ChatMessageItem.User("u3", 1, "Refactor", tenDaysAgoMs),
            ),
        )

        val conv3Usage = TokenUsage(
            inputTokens = 40_000L,
            outputTokens = 10_000L,
            thinkingTokens = 0L,
            cacheReadTokens = 40_000L,
            totalTokens = 50_000L,
        )
        val conv3 = StoredConversation(
            id = "c3",
            title = "BYO API Check",
            lastMessageAtEpochMs = nowMs,
            projectId = "proj-mobile",
            modelSlug = "deepseek-reasoner",
            brainRoute = ActiveBrainRoute.SECONDARY_API.name,
            cumulativeUsage = conv3Usage,
            messages = listOf(ChatMessageItem.User("u4", 1, "Check", nowMs)),
        )

        // Probe injects 2 extra historical sessions (one on 2026-11-20 with 0 local tokens)
        val fakeProbe = ConversationSummariesDbProbe { knownIds, _ ->
            assertTrue("remote-1" in knownIds)
            HistoricalDbProbeResult(
                available = true,
                historicalConversationCount = 3,
                extraDistinctConversationCount = 2,
                dailySessionCounts = mapOf(LocalDate.of(2026, 11, 20) to 2),
            )
        }

        val repo = TokenAnalyticsRepository(
            dbProbe = fakeProbe,
            clock = { nowMs },
            zoneId = ZoneOffset.UTC,
        )

        val snapshot = repo.aggregate(
            conversations = listOf(conv1, conv2, conv3),
            projects = projects,
        )

        // KPI checks
        assertEquals(3, snapshot.localConversations)
        assertEquals(5, snapshot.totalConversations) // 3 local + 2 extra from DB
        assertEquals(3, snapshot.historicalDbConversations)
        assertTrue(snapshot.historicalDbAvailable)
        assertEquals(4, snapshot.totalTurns)
        assertEquals(390_000L, snapshot.totalInputTokens)
        assertEquals(90_000L, snapshot.totalOutputTokens)
        assertEquals(10_000L, snapshot.totalThinkingTokens)
        assertEquals(490_000L, snapshot.totalCacheReadTokens)
        assertEquals(480_000L, snapshot.totalTokens)

        // Cache hit rate = 490_000 / (390_000 + 490_000) = 490_000 / 880_000
        assertEquals(490_000.0 / 880_000.0, snapshot.cacheHitRate, 1e-6)

        // Estimated offline API cost:
        // conv1 (neon): 0.15*2.5 + 0.03*15 + 0.01*15 + 0.45*0.625 = 0.375 + 0.45 + 0.15 + 0.28125 = 1.25625
        // conv2 (sonnet): 0.20*3.0 + 0.05*15.0 = 0.60 + 0.75 = 1.35
        // conv3 (deepseek): 0.04*0.55 + 0.01*2.19 + 0.04*0.14 = 0.022 + 0.0219 + 0.0056 = 0.0495
        val expectedCost = 1.25625 + 1.35 + 0.0495
        assertEquals(expectedCost, snapshot.estimatedCostUsd, 1e-6)

        // Heatmap checks: 84 days ordered chronologically
        assertEquals(84, snapshot.heatmapDays.size)
        assertEquals("2026-12-06", snapshot.heatmapDays.last().dateIso)
        val dayDec06 = snapshot.heatmapDays.first { it.dateIso == "2026-12-06" }
        val dayDec04 = snapshot.heatmapDays.first { it.dateIso == "2026-12-04" }
        val dayNov26 = snapshot.heatmapDays.first { it.dateIso == "2026-11-26" }
        val dayNov20 = snapshot.heatmapDays.first { it.dateIso == "2026-11-20" }
        assertEquals(110_000L, dayDec06.totalTokens) // conv1 turn2 (60k) + conv3 (50k)
        assertEquals(2, dayDec06.conversationCount)
        assertEquals(120_000L, dayDec04.totalTokens) // conv1 turn1 (120k)
        assertEquals(250_000L, dayNov26.totalTokens) // conv2 (250k) -> max day => level 4
        assertEquals(4, dayNov26.intensityLevel)
        assertEquals(2, dayNov20.conversationCount)
        assertEquals(1, dayNov20.intensityLevel)

        // 4 Ranking dimensions
        assertEquals(3, snapshot.modelRankings.size)
        assertEquals("Sonnet 5.5", snapshot.modelRankings[0].label)
        assertEquals("Neon", snapshot.modelRankings[1].label)

        assertEquals(3, snapshot.poolRankings.size)
        assertEquals(AnalyticsQuotaPool.CLAUDE_GPT.id, snapshot.poolRankings[0].id)
        assertEquals(AnalyticsQuotaPool.GEMINI_MODELS.id, snapshot.poolRankings[1].id)
        assertEquals(AnalyticsQuotaPool.SECONDARY_API.id, snapshot.poolRankings[2].id)

        assertEquals(2, snapshot.projectRankings.size)
        assertEquals("backend-api", snapshot.projectRankings[0].label)
        assertEquals("agy-mobile", snapshot.projectRankings[1].label)

        assertEquals(3, snapshot.topConversations.size)
        assertEquals("c2", snapshot.topConversations[0].id)
    }

    @Test
    fun `missing or corrupt SQLite summaries DB degrades gracefully without crashing and catalog registers token analytics`() {
        val fakeHome = tempFolder.newFolder("agy-home-missing-db")
        val dbDir = File(fakeHome, ".gemini/antigravity-cli").apply { mkdirs() }
        // Create an unreadable/corrupted placeholder file to test safe fallback on JVM stub
        File(dbDir, "conversation_summaries.db").writeText("not-a-sqlite-file")

        val repo = TokenAnalyticsRepository(agyHomeDirProvider = { fakeHome })
        val snapshot = repo.aggregate(conversations = emptyList())
        assertFalse(snapshot.historicalDbAvailable)
        assertEquals(0, snapshot.totalConversations)
        assertEquals(84, snapshot.heatmapDays.size)

        // Verify OfficialPluginManifestValidator curated catalog contains chuanban-token-analytics 6.3.5
        val validator = OfficialPluginManifestValidator(DefaultSidecarHostGuard())
        val entry = validator.officialCuratedCatalog()
            .firstOrNull { it.pluginId == "chuanban-token-analytics" }
        assertTrue(entry != null)
        assertEquals("Token 统计", entry!!.name)
        assertEquals("6.3.5", entry.version)
    }
}
