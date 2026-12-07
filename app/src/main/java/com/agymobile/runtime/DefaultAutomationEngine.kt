package com.agymobile.runtime

import com.agymobile.contract.AutomationRepository
import com.agymobile.contract.AutomationRunLog
import com.agymobile.contract.AutomationRunStatus
import com.agymobile.contract.AutomationSchedulerEngine
import com.agymobile.contract.AutomationTaskRecord
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Default coroutine-backed [AutomationSchedulerEngine].
 *
 * - Periodically polls every [checkIntervalMs] (default 30 seconds) for tasks matching
 *   `enabled && nextRunAtMs != null && now >= nextRunAtMs`.
 * - Dispatches due or manually triggered tasks to the injected [promptExecutor].
 * - Guards against concurrent re-entry of the same task ID using a lock-free active set.
 * - Persists an [AutomationRunLog] and advances `nextRunAtMs` via [CronScheduleParser]
 *   after every execution.
 */
class DefaultAutomationEngine(
    private val repository: AutomationRepository,
    private val promptExecutor: suspend (AutomationTaskRecord) -> Result<String>,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val checkIntervalMs: Long = DEFAULT_CHECK_INTERVAL_MS,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zoneId: ZoneId = ZoneId.systemDefault(),
) : AutomationSchedulerEngine {

    init {
        require(checkIntervalMs > 0L) { "checkIntervalMs must be positive, got $checkIntervalMs" }
    }

    private val schedulerLock = Any()
    private var tickerJob: Job? = null
    private val runningTaskIds: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private val _tasksFlow = MutableStateFlow(repository.loadTasks())
    override val tasksFlow: StateFlow<List<AutomationTaskRecord>> = _tasksFlow.asStateFlow()

    private val _logsFlow = MutableStateFlow(repository.loadLogs())
    override val logsFlow: StateFlow<List<AutomationRunLog>> = _logsFlow.asStateFlow()

    override fun start() {
        synchronized(schedulerLock) {
            if (tickerJob?.isActive == true) return
            tickerJob = scope.launch {
                while (isActive) {
                    checkDueTasksOnce()
                    delay(checkIntervalMs)
                }
            }
        }
    }

    override fun stop() {
        synchronized(schedulerLock) {
            tickerJob?.cancel()
            tickerJob = null
        }
    }

    override fun refresh() {
        _tasksFlow.value = applyRunningOverlays(repository.loadTasks())
        _logsFlow.value = repository.loadLogs()
    }

    override fun upsertTask(task: AutomationTaskRecord): Result<AutomationTaskRecord> {
        return runCatching { repository.upsertTask(task) }.also { result ->
            if (result.isSuccess) {
                refresh()
            }
        }
    }

    override fun deleteTask(taskId: String): Boolean {
        val deleted = repository.deleteTask(taskId)
        if (deleted) {
            refresh()
        }
        return deleted
    }

    override fun toggleTask(taskId: String, enabled: Boolean): AutomationTaskRecord? {
        val updated = repository.setEnabled(taskId, enabled)
        if (updated != null) {
            refresh()
        }
        return updated
    }

    override suspend fun runNow(taskId: String): Result<AutomationRunLog> {
        val normalizedId = taskId.trim()
        if (normalizedId.isEmpty()) {
            return Result.failure(IllegalArgumentException("Automation taskId must not be blank."))
        }
        return executeTask(normalizedId)
    }

    override fun exportSidecarJson(): String = repository.exportSidecarJson()

    override fun importSidecarJson(json: String): Result<Int> {
        return repository.importSidecarJson(json).also { result ->
            if (result.isSuccess) {
                refresh()
            }
        }
    }

    /**
     * Checks all persisted tasks against [clock] and launches any due task that is not
     * already executing.
     */
    internal fun checkDueTasksOnce() {
        val now = clock()
        val dueTasks = repository.loadTasks().filter { task ->
            task.enabled &&
                task.nextRunAtMs != null &&
                now >= task.nextRunAtMs &&
                !runningTaskIds.contains(task.id)
        }
        dueTasks.forEach { task ->
            scope.launch {
                executeTask(task.id)
            }
        }
    }

    private suspend fun executeTask(taskId: String): Result<AutomationRunLog> {
        val task = repository.loadTasks().firstOrNull { it.id == taskId }
            ?: return Result.failure(IllegalArgumentException("Automation task '$taskId' not found."))

        if (!runningTaskIds.add(task.id)) {
            return Result.failure(
                IllegalStateException("Automation task '${task.id}' is already running."),
            )
        }

        val startedAtMs = clock()
        refresh()

        return try {
            val execResult = try {
                promptExecutor(task)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            }

            val finishedAtMs = clock().coerceAtLeast(startedAtMs)
            val status: AutomationRunStatus
            val summary: String
            if (execResult.isSuccess) {
                status = AutomationRunStatus.SUCCEEDED
                summary = execResult.getOrNull()
                    .orEmpty()
                    .trim()
                    .ifEmpty { "Execution succeeded." }
                    .take(MAX_SUMMARY_LENGTH)
            } else {
                status = AutomationRunStatus.FAILED
                val error = execResult.exceptionOrNull()
                summary = error?.message
                    ?.trim()
                    .orEmpty()
                    .ifEmpty { error?.javaClass?.simpleName ?: "Execution failed." }
                    .take(MAX_SUMMARY_LENGTH)
            }

            val log = AutomationRunLog(
                id = UUID.randomUUID().toString(),
                taskId = task.id,
                startedAtMs = startedAtMs,
                finishedAtMs = finishedAtMs,
                status = status,
                outputSummary = summary,
            )
            val savedLog = repository.recordRun(log)

            // Re-read the task so concurrent edits or deletions are respected before advancing nextRunAtMs.
            val latestTask = repository.loadTasks().firstOrNull { it.id == task.id }
            if (latestTask != null) {
                val advancedNextRun = if (latestTask.enabled) {
                    CronScheduleParser.nextTriggerAtMs(
                        expr = latestTask.cronExpression,
                        fromEpochMs = finishedAtMs,
                        zoneId = zoneId,
                    )
                } else {
                    null
                }
                repository.upsertTask(
                    latestTask.copy(
                        lastRunAtMs = finishedAtMs,
                        lastRunStatus = status,
                        lastRunSummary = summary,
                        nextRunAtMs = advancedNextRun,
                    ),
                )
            }

            Result.success(savedLog)
        } finally {
            runningTaskIds.remove(task.id)
            refresh()
        }
    }

    private fun applyRunningOverlays(tasks: List<AutomationTaskRecord>): List<AutomationTaskRecord> {
        if (runningTaskIds.isEmpty()) return tasks
        return tasks.map { task ->
            if (runningTaskIds.contains(task.id)) {
                task.copy(lastRunStatus = AutomationRunStatus.RUNNING)
            } else {
                task
            }
        }
    }

    companion object {
        const val DEFAULT_CHECK_INTERVAL_MS: Long = 30_000L
        private const val MAX_SUMMARY_LENGTH: Int = 1_000
    }
}
