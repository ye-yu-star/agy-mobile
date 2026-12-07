package com.agymobile.runtime

import com.agymobile.contract.AgyForegroundServiceController
import com.agymobile.contract.AutomationRunStatus
import com.agymobile.contract.AutomationTaskRecord
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime

class AutomationWorkManagerSchedulerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `computeInitialDelayMs enforces 15 second floor and exact future delays`() {
        val now = 1_700_000_000_000L

        // Far future -> exact delta
        assertEquals(
            120_000L,
            AutomationWorkManagerScheduler.computeInitialDelayMs(
                nextRunAtMs = now + 120_000L,
                nowEpochMs = now,
            ),
        )

        // Exact 15s boundary -> 15_000L
        assertEquals(
            15_000L,
            AutomationWorkManagerScheduler.computeInitialDelayMs(
                nextRunAtMs = now + 15_000L,
                nowEpochMs = now,
            ),
        )

        // Under 15s -> clamped to 15_000L floor
        assertEquals(
            15_000L,
            AutomationWorkManagerScheduler.computeInitialDelayMs(
                nextRunAtMs = now + 3_000L,
                nowEpochMs = now,
            ),
        )

        // Already overdue -> clamped to 15_000L floor
        assertEquals(
            15_000L,
            AutomationWorkManagerScheduler.computeInitialDelayMs(
                nextRunAtMs = now - 60_000L,
                nowEpochMs = now,
            ),
        )
    }

    @Test
    fun `uniqueWorkName builds deterministic agy_auto prefixed work identifiers`() {
        assertEquals("agy_auto_task-42", AutomationWorkManagerScheduler.uniqueWorkName("task-42"))
        assertEquals("agy_auto_daily", AutomationWorkManagerScheduler.uniqueWorkName("  daily  "))
        assertEquals("", AutomationWorkManagerScheduler.uniqueWorkName("   "))
    }

    @Test
    fun `planTaskWork decides enqueue vs cancel for enabled, disabled, invalid cron, and blank id`() {
        val utc = ZoneId.of("UTC")
        val now = ZonedDateTime.of(2026, 6, 15, 8, 0, 0, 0, utc).toInstant().toEpochMilli()
        val targetAtNine = ZonedDateTime.of(2026, 6, 15, 9, 0, 0, 0, utc).toInstant().toEpochMilli()

        // 1. Enabled task with explicit nextRunAtMs -> Enqueue
        val enabledTask = AutomationTaskRecord(
            id = "auto-morning",
            name = "Morning Digest",
            cronExpression = "0 9 * * *",
            prompt = "Summarize updates",
            enabled = true,
            nextRunAtMs = targetAtNine,
        )
        val enqueuePlan = AutomationWorkManagerScheduler.planTaskWork(enabledTask, now, utc)
        assertTrue(enqueuePlan is AutomationWorkPlan.Enqueue)
        enqueuePlan as AutomationWorkPlan.Enqueue
        assertEquals("agy_auto_auto-morning", enqueuePlan.uniqueWorkName)
        assertEquals(targetAtNine, enqueuePlan.targetRunAtMs)
        assertEquals(3_600_000L, enqueuePlan.initialDelayMs)

        // 2. Enabled task with null nextRunAtMs -> falls back to CronScheduleParser.nextTriggerAtMs
        val computedPlan = AutomationWorkManagerScheduler.planTaskWork(
            task = enabledTask.copy(nextRunAtMs = null),
            nowEpochMs = now,
            zoneId = utc,
        )
        assertTrue(computedPlan is AutomationWorkPlan.Enqueue)
        computedPlan as AutomationWorkPlan.Enqueue
        assertEquals(targetAtNine, computedPlan.targetRunAtMs)

        // 3. Disabled task -> Cancel
        val disabledPlan = AutomationWorkManagerScheduler.planTaskWork(
            task = enabledTask.copy(enabled = false),
            nowEpochMs = now,
            zoneId = utc,
        )
        assertTrue(disabledPlan is AutomationWorkPlan.Cancel)
        assertEquals("agy_auto_auto-morning", disabledPlan.uniqueWorkName)

        // 4. Enabled task with invalid/impossible cron and no nextRunAtMs -> Cancel
        val impossiblePlan = AutomationWorkManagerScheduler.planTaskWork(
            task = enabledTask.copy(cronExpression = "0 0 31 2 *", nextRunAtMs = null),
            nowEpochMs = now,
            zoneId = utc,
        )
        assertTrue(impossiblePlan is AutomationWorkPlan.Cancel)
        assertEquals("agy_auto_auto-morning", impossiblePlan.uniqueWorkName)

        // 5. Blank task ID -> Cancel
        val blankIdPlan = AutomationWorkManagerScheduler.planTaskWork(
            task = enabledTask.copy(id = "   "),
            nowEpochMs = now,
            zoneId = utc,
        )
        assertTrue(blankIdPlan is AutomationWorkPlan.Cancel)
        assertEquals("", blankIdPlan.uniqueWorkName)
    }

    @Test
    fun `executeScheduledTaskAndAdvance records run log and schedules next cron trigger`() = runTest {
        val utc = ZoneId.of("UTC")
        var now = ZonedDateTime.of(2026, 6, 15, 9, 0, 0, 0, utc).toInstant().toEpochMilli()
        val storageFile = File(tempFolder.root, FileAutomationRepository.DEFAULT_FILE_NAME)
        val repository = FileAutomationRepository(
            storageFile = storageFile,
            clock = { now },
            zoneId = utc,
        )

        repository.upsertTask(
            AutomationTaskRecord(
                id = "auto-hourly",
                name = "Hourly Check",
                cronExpression = "0 * * * *",
                prompt = "Check repo health",
                enabled = true,
                nextRunAtMs = now,
            ),
        )

        val outcome = AutomationWorkManagerScheduler.executeScheduledTaskAndAdvance(
            taskId = "auto-hourly",
            repository = repository,
            promptExecutor = { task ->
                now += 2_000L
                Result.success("Checked ${task.name} successfully")
            },
            clock = { now },
            zoneId = utc,
        )

        assertTrue(outcome is AutomationBackgroundExecutionOutcome.Executed)
        outcome as AutomationBackgroundExecutionOutcome.Executed
        assertEquals(AutomationRunStatus.SUCCEEDED, outcome.log.status)
        assertEquals("Checked Hourly Check successfully", outcome.log.outputSummary)

        val expectedNextTrigger = ZonedDateTime.of(2026, 6, 15, 10, 0, 0, 0, utc).toInstant().toEpochMilli()
        assertTrue(outcome.nextPlan is AutomationWorkPlan.Enqueue)
        val nextEnqueue = outcome.nextPlan as AutomationWorkPlan.Enqueue
        assertEquals("agy_auto_auto-hourly", nextEnqueue.uniqueWorkName)
        assertEquals(expectedNextTrigger, nextEnqueue.targetRunAtMs)
        assertEquals(expectedNextTrigger - now, nextEnqueue.initialDelayMs)

        // Persisted state reflects both run log and advanced nextRunAtMs
        val persistedLogs = repository.loadLogs("auto-hourly")
        assertEquals(1, persistedLogs.size)
        assertEquals(AutomationRunStatus.SUCCEEDED, persistedLogs.single().status)

        val persistedTask = repository.loadTasks().single()
        assertEquals(expectedNextTrigger, persistedTask.nextRunAtMs)
        assertEquals(AutomationRunStatus.SUCCEEDED, persistedTask.lastRunStatus)

        // Pausing the task causes subsequent worker execution to skip cleanly
        repository.setEnabled("auto-hourly", false)
        assertNull(repository.loadTasks().single().nextRunAtMs)
        val skipped = AutomationWorkManagerScheduler.executeScheduledTaskAndAdvance(
            taskId = "auto-hourly",
            repository = repository,
            promptExecutor = { Result.success("should not run") },
            clock = { now },
            zoneId = utc,
        )
        assertTrue(skipped is AutomationBackgroundExecutionOutcome.Skipped)
    }

    @Test
    fun `notificationIdForTask never collides with foreground service notification id`() {
        val sampleIds = listOf("auto-1", "auto-2", "daily-check", "")
        for (id in sampleIds) {
            val notifId = AutomationWorkManagerScheduler.notificationIdForTask(id)
            assertTrue(notifId >= 40_000)
            assertNotEquals(AgyForegroundServiceController.FOREGROUND_NOTIFICATION_ID, notifId)
        }
    }
}
