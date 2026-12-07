package com.agymobile.runtime

import com.agymobile.contract.AutomationRunLog
import com.agymobile.contract.AutomationRunStatus
import com.agymobile.contract.AutomationTaskRecord
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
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
import java.nio.charset.StandardCharsets
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class AutomationStoreAndEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `repository supports task crud toggle persistence and corrupted file degradation`() {
        val utc = ZoneId.of("UTC")
        val storageFile = File(tempFolder.root, FileAutomationRepository.DEFAULT_FILE_NAME)
        var now = ZonedDateTime.of(2026, 6, 15, 8, 0, 0, 0, utc).toInstant().toEpochMilli()

        val repo = FileAutomationRepository(
            storageFile = storageFile,
            clock = { now },
            zoneId = utc,
        )

        assertTrue(repo.loadTasks().isEmpty())
        assertTrue(repo.loadLogs().isEmpty())

        val created = repo.upsertTask(
            AutomationTaskRecord(
                id = "auto-1",
                name = "Daily Status",
                cronExpression = "0 9 * * *",
                prompt = "Summarize workspace status",
            ),
        )
        assertEquals("auto-1", created.id)
        assertEquals(now, created.createdAtMs)
        assertEquals(
            ZonedDateTime.of(2026, 6, 15, 9, 0, 0, 0, utc).toInstant().toEpochMilli(),
            created.nextRunAtMs,
        )
        assertFalse(
            "Atomic write must not leave stray .tmp file",
            File(tempFolder.root, "${storageFile.name}.tmp").exists(),
        )

        // Disable clears nextRunAtMs
        val disabled = repo.setEnabled("auto-1", false)
        assertNotNull(disabled)
        assertFalse(disabled!!.enabled)
        assertNull(disabled.nextRunAtMs)

        // Re-enable recomputes nextRunAtMs
        now = ZonedDateTime.of(2026, 6, 15, 10, 0, 0, 0, utc).toInstant().toEpochMilli()
        val reEnabled = repo.setEnabled("auto-1", true)
        assertNotNull(reEnabled)
        assertTrue(reEnabled!!.enabled)
        assertEquals(
            ZonedDateTime.of(2026, 6, 16, 9, 0, 0, 0, utc).toInstant().toEpochMilli(),
            reEnabled.nextRunAtMs,
        )

        // Reload with fresh repo instance
        val reloaded = FileAutomationRepository(storageFile, clock = { now }, zoneId = utc)
        assertEquals(1, reloaded.loadTasks().size)
        assertEquals("Daily Status", reloaded.loadTasks().single().name)

        // Sidecar export & import round-trip
        val sidecarJson = reloaded.exportSidecarJson()
        val otherFile = File(tempFolder.root, "other-automations.json")
        val otherRepo = FileAutomationRepository(otherFile, clock = { now }, zoneId = utc)
        val importedCount = otherRepo.importSidecarJson(sidecarJson).getOrThrow()
        assertEquals(1, importedCount)
        assertEquals("auto-1", otherRepo.loadTasks().single().id)

        // Delete
        assertTrue(reloaded.deleteTask("auto-1"))
        assertFalse(reloaded.deleteTask("auto-1"))
        assertTrue(reloaded.loadTasks().isEmpty())

        // Corrupted file degrades cleanly
        storageFile.writeText("{broken-json", StandardCharsets.UTF_8)
        val corruptedRepo = FileAutomationRepository(storageFile)
        assertTrue(corruptedRepo.loadTasks().isEmpty())
        assertTrue(corruptedRepo.loadLogs().isEmpty())
    }

    @Test
    fun `repository enforces 200-entry log ring buffer with unique UUIDs`() {
        val storageFile = File(tempFolder.root, FileAutomationRepository.DEFAULT_FILE_NAME)
        val repo = FileAutomationRepository(storageFile)

        for (i in 1..250) {
            repo.recordRun(
                AutomationRunLog(
                    id = "duplicate-id", // deliberately duplicated to test unique UUID assignment
                    taskId = if (i % 2 == 0) "task-even" else "task-odd",
                    startedAtMs = i * 1_000L,
                    finishedAtMs = i * 1_000L + 500L,
                    status = AutomationRunStatus.SUCCEEDED,
                    outputSummary = "Run #$i",
                ),
            )
        }

        val allLogs = repo.loadLogs()
        assertEquals(FileAutomationRepository.DEFAULT_MAX_LOGS, allLogs.size)
        assertEquals("Run #51", allLogs.first().outputSummary)
        assertEquals("Run #250", allLogs.last().outputSummary)

        val uniqueIds = allLogs.map { it.id }.toSet()
        assertEquals("Every log entry must carry an independent unique ID", allLogs.size, uniqueIds.size)

        val evenLogs = repo.loadLogs(taskId = "task-even")
        assertEquals(100, evenLogs.size)
        assertTrue(evenLogs.all { it.taskId == "task-even" })
    }

    @Test
    fun `engine runNow records succeeded and failed runs and advances nextRunAtMs`() = runTest {
        val utc = ZoneId.of("UTC")
        val storageFile = File(tempFolder.root, FileAutomationRepository.DEFAULT_FILE_NAME)
        var now = ZonedDateTime.of(2026, 6, 15, 8, 0, 0, 0, utc).toInstant().toEpochMilli()

        val repo = FileAutomationRepository(storageFile, clock = { now }, zoneId = utc)
        var shouldFail = false
        val engine = DefaultAutomationEngine(
            repository = repo,
            promptExecutor = { task ->
                now += 2_000L
                if (shouldFail) {
                    Result.failure(RuntimeException("network timeout"))
                } else {
                    Result.success("OK: ${task.prompt}")
                }
            },
            scope = this,
            clock = { now },
            zoneId = utc,
        )

        val created = engine.upsertTask(
            AutomationTaskRecord(
                id = "auto-run",
                name = "Check Repo",
                cronExpression = "*/15 * * * *",
                prompt = "git status",
            ),
        ).getOrThrow()
        assertEquals(1, engine.tasksFlow.value.size)
        assertEquals(
            ZonedDateTime.of(2026, 6, 15, 8, 15, 0, 0, utc).toInstant().toEpochMilli(),
            created.nextRunAtMs,
        )

        // 1. Succeeded run
        now = ZonedDateTime.of(2026, 6, 15, 8, 15, 5, 0, utc).toInstant().toEpochMilli()
        val successLog = engine.runNow("auto-run").getOrThrow()
        assertEquals(AutomationRunStatus.SUCCEEDED, successLog.status)
        assertEquals("OK: git status", successLog.outputSummary)
        assertEquals(1, engine.logsFlow.value.size)

        val taskAfterSuccess = engine.tasksFlow.value.single()
        assertEquals(AutomationRunStatus.SUCCEEDED, taskAfterSuccess.lastRunStatus)
        assertEquals("OK: git status", taskAfterSuccess.lastRunSummary)
        assertEquals(
            ZonedDateTime.of(2026, 6, 15, 8, 30, 0, 0, utc).toInstant().toEpochMilli(),
            taskAfterSuccess.nextRunAtMs,
        )

        // 2. Failed run
        shouldFail = true
        now = ZonedDateTime.of(2026, 6, 15, 8, 30, 10, 0, utc).toInstant().toEpochMilli()
        val failLog = engine.runNow("auto-run").getOrThrow()
        assertEquals(AutomationRunStatus.FAILED, failLog.status)
        assertEquals("network timeout", failLog.outputSummary)
        assertEquals(2, engine.logsFlow.value.size)

        val taskAfterFail = engine.tasksFlow.value.single()
        assertEquals(AutomationRunStatus.FAILED, taskAfterFail.lastRunStatus)
        assertEquals("network timeout", taskAfterFail.lastRunSummary)
        assertEquals(
            ZonedDateTime.of(2026, 6, 15, 8, 45, 0, 0, utc).toInstant().toEpochMilli(),
            taskAfterFail.nextRunAtMs,
        )

        // 3. Unknown task fails cleanly
        assertTrue(engine.runNow("nonexistent").isFailure)
    }

    @Test
    fun `engine prevents concurrent re-entrancy for the same task`() = runTest {
        val utc = ZoneId.of("UTC")
        val storageFile = File(tempFolder.root, FileAutomationRepository.DEFAULT_FILE_NAME)
        val now = ZonedDateTime.of(2026, 6, 15, 8, 0, 0, 0, utc).toInstant().toEpochMilli()

        val repo = FileAutomationRepository(storageFile, clock = { now }, zoneId = utc)
        val startedGate = CompletableDeferred<Unit>()
        val releaseGate = CompletableDeferred<Unit>()
        val invocationCount = AtomicInteger(0)

        val engine = DefaultAutomationEngine(
            repository = repo,
            promptExecutor = {
                invocationCount.incrementAndGet()
                startedGate.complete(Unit)
                releaseGate.await()
                Result.success("finished")
            },
            scope = this,
            clock = { now },
            zoneId = utc,
        )

        engine.upsertTask(
            AutomationTaskRecord(
                id = "auto-mutex",
                name = "Long Task",
                cronExpression = "* * * * *",
                prompt = "run long job",
            ),
        ).getOrThrow()

        val firstRun = async { engine.runNow("auto-mutex") }
        startedGate.await()

        // While first run is in-flight, task status must show RUNNING and second run must be rejected
        assertEquals(AutomationRunStatus.RUNNING, engine.tasksFlow.value.single().lastRunStatus)
        val secondRunResult = engine.runNow("auto-mutex")
        assertTrue("Concurrent re-entry must be rejected", secondRunResult.isFailure)
        assertEquals(1, invocationCount.get())

        // Release first run and verify clean completion
        releaseGate.complete(Unit)
        val firstLog = firstRun.await().getOrThrow()
        assertEquals(AutomationRunStatus.SUCCEEDED, firstLog.status)
        assertEquals(AutomationRunStatus.SUCCEEDED, engine.tasksFlow.value.single().lastRunStatus)
        assertEquals(1, engine.logsFlow.value.size)
    }

    @Test
    fun `scheduler loop automatically triggers due enabled tasks and skips disabled tasks`() = runTest {
        val utc = ZoneId.of("UTC")
        val storageFile = File(tempFolder.root, FileAutomationRepository.DEFAULT_FILE_NAME)
        var now = ZonedDateTime.of(2026, 6, 15, 8, 0, 0, 0, utc).toInstant().toEpochMilli()

        val repo = FileAutomationRepository(storageFile, clock = { now }, zoneId = utc)
        val executedIds = mutableListOf<String>()
        val engine = DefaultAutomationEngine(
            repository = repo,
            promptExecutor = { task ->
                executedIds += task.id
                Result.success("executed ${task.id}")
            },
            scope = this,
            checkIntervalMs = 30_000L,
            clock = { now },
            zoneId = utc,
        )

        // Task 1: enabled, due at 08:01:00
        engine.upsertTask(
            AutomationTaskRecord(
                id = "auto-enabled",
                name = "Enabled",
                cronExpression = "* * * * *",
                prompt = "ping",
                enabled = true,
            ),
        ).getOrThrow()

        // Task 2: disabled
        engine.upsertTask(
            AutomationTaskRecord(
                id = "auto-disabled",
                name = "Disabled",
                cronExpression = "* * * * *",
                prompt = "noop",
                enabled = false,
            ),
        ).getOrThrow()

        engine.start()
        runCurrent()
        // At 08:00:00, nextRunAtMs is 08:01:00 so nothing should have run yet
        assertTrue(executedIds.isEmpty())

        // Move clock to 08:01:05 and advance virtual scheduler by 30 seconds
        now = ZonedDateTime.of(2026, 6, 15, 8, 1, 5, 0, utc).toInstant().toEpochMilli()
        advanceTimeBy(30_000L)
        runCurrent()

        assertEquals(listOf("auto-enabled"), executedIds)
        assertEquals(1, engine.logsFlow.value.size)
        assertEquals(
            ZonedDateTime.of(2026, 6, 15, 8, 2, 0, 0, utc).toInstant().toEpochMilli(),
            engine.tasksFlow.value.first { it.id == "auto-enabled" }.nextRunAtMs,
        )

        engine.stop()
    }
}
