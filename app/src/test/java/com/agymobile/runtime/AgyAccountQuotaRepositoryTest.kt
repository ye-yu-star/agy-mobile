package com.agymobile.runtime

import com.agymobile.contract.AgyBinaryLocator
import com.agymobile.contract.IsolationPaths
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AgyAccountQuotaRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createIsolationPaths(root: File): IsolationPaths {
        val home = File(root, "home").apply { mkdirs() }
        val tmp = File(root, "tmp").apply { mkdirs() }
        return IsolationPaths(
            homeDir = home.absolutePath,
            tmpDir = tmp.absolutePath,
            geminiDir = File(home, ".gemini").absolutePath,
            appDataDir = "antigravity-cli",
            logsDir = File(home, "logs").absolutePath,
        )
    }

    private fun createRepo(
        root: File,
        nowMs: () -> Long = { 1_796_572_800_000L },
        binaryPathResult: Result<String> = Result.success("/data/app/arm64/libagy.so"),
        proxyEnv: Map<String, String> = emptyMap(),
        executor: QuotaCommandExecutor,
    ): AgyAccountQuotaRepository {
        val isolation = createIsolationPaths(root)
        return AgyAccountQuotaRepository(
            binaryLocator = object : AgyBinaryLocator {
                override fun resolveBinaryPath(): Result<String> = binaryPathResult
            },
            isolationPathsProvider = { isolation },
            cacheFile = File(root, AgyAccountQuotaRepository.DEFAULT_CACHE_FILE_NAME),
            proxyEnvProvider = { proxyEnv },
            commandExecutor = executor,
            parentEnvProvider = { mapOf("PATH" to "/system/bin") },
            clock = nowMs,
            ioDispatcher = StandardTestDispatcher(),
        )
    }

    @Test
    fun `parses official agy usage json payload writes cache and isolates env`() = runTest {
        val root = tempFolder.newFolder("quota-json")
        val nowMs = java.time.Instant.parse("2026-12-06T16:15:00Z").toEpochMilli()
        var capturedSpec: QuotaCommandSpec? = null

        val sampleJson = """
            {
              "conversation_id": "",
              "status": "SUCCESS",
              "response": "Gemini Models\tWeekly Limit Remaining\t37%\t2026-12-13T02:58:00Z\n",
              "command": {
                "name": "usage",
                "data": {
                  "description": "Shared limits across tiers.",
                  "groups": [
                    {
                      "name": "Gemini Models",
                      "description": "Models within this group: Gemini 4 Neon, Gemini 4 Carbon",
                      "buckets": [
                        {
                          "id": "gemini-weekly",
                          "name": "Weekly Limit Remaining",
                          "window": "weekly",
                          "remaining_fraction": 0.3711672,
                          "reset_time": "2026-12-13T02:58:00Z"
                        },
                        {
                          "id": "gemini-5h",
                          "name": "Five Hour Limit Remaining",
                          "window": "5h",
                          "remaining_fraction": 0.184,
                          "reset_time": "2026-12-06T20:27:00Z"
                        }
                      ]
                    },
                    {
                      "name": "Claude and GPT models",
                      "description": "Claude Opus 5.5, Claude Sonnet 5.5",
                      "buckets": [
                        {
                          "id": "3p-weekly",
                          "name": "Weekly Limit Remaining",
                          "window": "weekly",
                          "remaining_fraction": 0.0,
                          "reset_time": "2026-12-11T03:18:01Z"
                        },
                        {
                          "id": "3p-5h",
                          "name": "Five Hour Limit Remaining",
                          "window": "5h",
                          "remaining_fraction": 1,
                          "reset_time": "1970-01-01T00:00:00Z"
                        }
                      ]
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val testScheduler = this.testScheduler
        val isolation = createIsolationPaths(root)
        val repo = AgyAccountQuotaRepository(
            binaryLocator = object : AgyBinaryLocator {
                override fun resolveBinaryPath(): Result<String> = Result.success("/data/app/arm64/libagy.so")
            },
            isolationPathsProvider = { isolation },
            cacheFile = File(root, AgyAccountQuotaRepository.DEFAULT_CACHE_FILE_NAME),
            proxyEnvProvider = { mapOf("HTTPS_PROXY" to "http://127.0.0.1:7890") },
            commandExecutor = QuotaCommandExecutor { spec ->
                capturedSpec = spec
                Result.success(QuotaCommandOutput(exitCode = 0, stdout = sampleJson))
            },
            parentEnvProvider = { mapOf("PATH" to "/system/bin") },
            clock = { nowMs },
            ioDispatcher = StandardTestDispatcher(testScheduler),
        )

        val result = repo.fetchLiveQuota().getOrThrow()
        assertFalse(result.isFromCache)
        assertEquals("json", result.sourceFormat)
        assertEquals(nowMs, result.fetchedAtMs)
        assertEquals(2, result.groups.size)

        // Verify isolated env variables
        val spec = requireNotNull(capturedSpec)
        assertEquals(listOf("usage", "--json"), spec.args)
        assertEquals(isolation.homeDir, spec.environment["HOME"])
        assertEquals(File(isolation.homeDir, ".config").absolutePath, spec.environment["XDG_CONFIG_HOME"])
        assertEquals("http://127.0.0.1:7890", spec.environment["HTTPS_PROXY"])

        // Gemini group checks (low <= 20% for 5h, normal for weekly)
        val gemini = requireNotNull(result.geminiGroup)
        val gWeekly = requireNotNull(gemini.weeklyBucket)
        val g5h = requireNotNull(gemini.fiveHourBucket)
        assertEquals(37, gWeekly.remainingPercent)
        assertEquals(QuotaStatusLevel.NORMAL, gWeekly.statusLevel)
        assertEquals("6天10小时后重置", gWeekly.formatResetCountdown(nowMs))

        assertEquals(18, g5h.remainingPercent)
        assertEquals(QuotaStatusLevel.LOW, g5h.statusLevel)
        assertEquals("4小时12分后重置", g5h.formatResetCountdown(nowMs))

        // Claude/GPT group checks (0% exhausted + 1970 untouched full quota)
        val claude = requireNotNull(result.claudeGptGroup)
        val cWeekly = requireNotNull(claude.weeklyBucket)
        val c5h = requireNotNull(claude.fiveHourBucket)
        assertEquals(0, cWeekly.remainingPercent)
        assertEquals(QuotaStatusLevel.EXHAUSTED, cWeekly.statusLevel)
        assertEquals(100, c5h.remainingPercent)
        assertEquals(QuotaStatusLevel.NORMAL, c5h.statusLevel)
        assertNull(c5h.resetAtEpochMs)
        assertEquals("满额可用", c5h.formatResetCountdown(nowMs))

        // Model pool lookup
        assertEquals(QuotaPoolKind.CLAUDE_GPT, result.groupForModel("claude-opus-5-5-high")?.poolKind)
        assertEquals(QuotaPoolKind.GEMINI, result.groupForModel("gemini-4-neon-medium")?.poolKind)

        // Cache persistence check
        val cached = repo.loadCachedQuota()
        assertNotNull(cached)
        assertTrue(cached!!.isFromCache)
        assertEquals(2, cached.groups.size)
        assertEquals(37, cached.geminiGroup?.weeklyBucket?.remainingPercent)
    }

    @Test
    fun `falls back to plain TSV parser and degrades to cache with sanitized error on CLI failure`() = runTest {
        val root = tempFolder.newFolder("quota-tsv-fallback")
        val nowMs = java.time.Instant.parse("2026-12-06T16:15:00Z").toEpochMilli()
        val cacheFile = File(root, AgyAccountQuotaRepository.DEFAULT_CACHE_FILE_NAME)
        val isolation = createIsolationPaths(root)
        var shouldFail = false

        val tsvOutput = """
            Gemini Models	Weekly Limit Remaining	65%	2026-12-12T16:15:00Z
            Gemini Models	Five Hour Limit Remaining	9%	2026-12-06T17:00:00Z
            Claude and GPT models	Weekly Limit Remaining	100%	1970-01-01T00:00:00Z
            Claude and GPT models	Five Hour Limit Remaining	80%	2026-12-06T18:15:00Z
        """.trimIndent()

        val repo = AgyAccountQuotaRepository(
            binaryLocator = object : AgyBinaryLocator {
                override fun resolveBinaryPath(): Result<String> = Result.success("/data/app/arm64/libagy.so")
            },
            isolationPathsProvider = { isolation },
            cacheFile = cacheFile,
            commandExecutor = QuotaCommandExecutor {
                if (!shouldFail) {
                    Result.success(QuotaCommandOutput(exitCode = 0, stdout = tsvOutput))
                } else {
                    Result.success(
                        QuotaCommandOutput(
                            exitCode = 1,
                            stdout = "",
                            stderr = "Authorization: Bearer ya29.secretToken1234567890 upstream error",
                        ),
                    )
                }
            },
            clock = { nowMs },
            ioDispatcher = StandardTestDispatcher(this.testScheduler),
        )

        val tsvResult = repo.fetchOrFallbackToCache()
        assertNull(tsvResult.errorMessage)
        assertFalse(tsvResult.isFallbackCache)
        val snap = requireNotNull(tsvResult.snapshot)
        assertEquals("tsv", snap.sourceFormat)
        assertEquals(9, snap.geminiGroup?.fiveHourBucket?.remainingPercent)
        assertEquals(QuotaStatusLevel.LOW, snap.geminiGroup?.fiveHourBucket?.statusLevel)
        assertEquals("45分钟后重置", snap.geminiGroup?.fiveHourBucket?.formatResetCountdown(nowMs))

        // Now fail the CLI call with a bearer token in stderr and verify fallback + redaction
        shouldFail = true
        val fallback = repo.fetchOrFallbackToCache()
        assertTrue(fallback.isFallbackCache)
        assertNotNull(fallback.snapshot)
        assertTrue(fallback.snapshot!!.isFromCache)
        assertEquals(80, fallback.snapshot!!.claudeGptGroup?.fiveHourBucket?.remainingPercent)
        val errMsg = requireNotNull(fallback.errorMessage)
        assertFalse("Secret token must be redacted", errMsg.contains("ya29.secretToken1234567890"))
    }
}
