package com.agymobile.runtime

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.agymobile.R
import com.agymobile.contract.AgyLaunchMode
import com.agymobile.contract.AuthState
import com.agymobile.contract.AutomationRepository
import com.agymobile.contract.AutomationRunLog
import com.agymobile.contract.AutomationRunStatus
import com.agymobile.contract.AutomationTaskRecord
import com.agymobile.contract.DesktopParityDefaults
import com.agymobile.contract.ExecutionEnvironment
import kotlinx.coroutines.CancellationException
import java.io.File
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Pure scheduling decision produced by [AutomationWorkManagerScheduler.planTaskWork].
 */
sealed interface AutomationWorkPlan {
    val taskId: String
    val uniqueWorkName: String

    data class Enqueue(
        override val taskId: String,
        override val uniqueWorkName: String,
        val targetRunAtMs: Long,
        val initialDelayMs: Long,
    ) : AutomationWorkPlan

    data class Cancel(
        override val taskId: String,
        override val uniqueWorkName: String,
        val reason: String,
    ) : AutomationWorkPlan
}

/**
 * Outcome of executing a scheduled automation task in [AutomationBackgroundWorker].
 */
sealed interface AutomationBackgroundExecutionOutcome {
    data class Skipped(val reason: String) : AutomationBackgroundExecutionOutcome

    data class Executed(
        val task: AutomationTaskRecord,
        val log: AutomationRunLog,
        val nextPlan: AutomationWorkPlan,
    ) : AutomationBackgroundExecutionOutcome
}

/**
 * Optional process-local hook allowing `AppContainer` (or tests) to supply a shared prompt
 * executor and completion observer for [AutomationBackgroundWorker]. When unset (e.g., after a
 * cold WorkManager wake-up), [AutomationBackgroundWorker] falls back to a self-contained sandboxed
 * one-shot `libagy.so` execution path.
 */
object AutomationBackgroundExecutorRegistry {
    @Volatile
    var promptExecutor: (suspend (AutomationTaskRecord) -> kotlin.Result<String>)? = null

    @Volatile
    var onRunCompleted: ((taskId: String, log: AutomationRunLog) -> Unit)? = null
}

/**
 * Real Android `WorkManager`-backed background scheduler for [AutomationTaskRecord] entries.
 *
 * - Computes `initialDelayMs` from [AutomationTaskRecord.nextRunAtMs] with a 15-second floor.
 * - Enqueues a unique [OneTimeWorkRequestBuilder] under `"agy_auto_${task.id}"` with
 *   [ExistingWorkPolicy.REPLACE].
 * - Cancels unique WorkManager queues whenever a task is disabled, deleted, or has no valid
 *   upcoming cron trigger.
 */
class AutomationWorkManagerScheduler(
    context: Context,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zoneId: ZoneId = ZoneId.systemDefault(),
    private val minDelayMs: Long = MIN_INITIAL_DELAY_MS,
) {

    private val appContext: Context = context.applicationContext ?: context

    /**
     * Computes the work plan for [task] and applies it to Android [WorkManager]
     * (either enqueueing with `ExistingWorkPolicy.REPLACE` or cancelling).
     */
    fun scheduleTask(task: AutomationTaskRecord): AutomationWorkPlan {
        val plan = planTaskWork(
            task = task,
            nowEpochMs = clock(),
            zoneId = zoneId,
            minDelayMs = minDelayMs,
        )
        applyPlan(plan)
        return plan
    }

    /**
     * Reconciles all provided [tasks] with [WorkManager], enqueueing enabled tasks and cancelling
     * disabled or unschedulable ones.
     */
    fun syncAllTasks(tasks: List<AutomationTaskRecord>): List<AutomationWorkPlan> =
        tasks.map { scheduleTask(it) }

    /**
     * Applies a previously computed [AutomationWorkPlan] to [WorkManager].
     */
    fun applyPlan(plan: AutomationWorkPlan) {
        when (plan) {
            is AutomationWorkPlan.Cancel -> {
                if (plan.taskId.isNotEmpty()) {
                    cancelTask(plan.taskId)
                }
            }

            is AutomationWorkPlan.Enqueue -> {
                val request = OneTimeWorkRequestBuilder<AutomationBackgroundWorker>()
                    .setInitialDelay(plan.initialDelayMs, TimeUnit.MILLISECONDS)
                    .setInputData(workDataOf(KEY_TASK_ID to plan.taskId))
                    .addTag(AUTOMATION_WORK_TAG)
                    .addTag(plan.uniqueWorkName)
                    .build()

                runCatching {
                    WorkManager.getInstance(appContext).enqueueUniqueWork(
                        plan.uniqueWorkName,
                        ExistingWorkPolicy.REPLACE,
                        request,
                    )
                }
            }
        }
    }

    /**
     * Cancels the unique [WorkManager] queue for [taskId] (called on task pause or deletion).
     */
    fun cancelTask(taskId: String) {
        val normalizedId = taskId.trim()
        if (normalizedId.isEmpty()) return
        runCatching {
            WorkManager.getInstance(appContext).cancelUniqueWork(uniqueWorkName(normalizedId))
        }
    }

    /**
     * Cancels all scheduled automation background work managed by this scheduler.
     */
    fun cancelAll() {
        runCatching {
            WorkManager.getInstance(appContext).cancelAllWorkByTag(AUTOMATION_WORK_TAG)
        }
    }

    companion object {
        const val MIN_INITIAL_DELAY_MS: Long = 15_000L
        const val UNIQUE_WORK_PREFIX: String = "agy_auto_"
        const val KEY_TASK_ID: String = "agy_automation_task_id"
        const val AUTOMATION_WORK_TAG: String = "agy_automation_background"
        const val NOTIFICATION_CHANNEL_ID: String = "agy_automation_results"
        private const val NOTIFICATION_ID_BASE: Int = 40_000
        private const val MAX_SUMMARY_LENGTH: Int = 1_000

        /**
         * Builds the deterministic unique WorkManager name `"agy_auto_<taskId>"`.
         */
        fun uniqueWorkName(taskId: String): String {
            val trimmed = taskId.trim()
            return if (trimmed.isEmpty()) "" else "$UNIQUE_WORK_PREFIX$trimmed"
        }

        /**
         * Computes `initialDelayMs` from [nextRunAtMs] relative to [nowEpochMs], enforcing a
         * minimum delay floor of [minDelayMs] (default 15 seconds).
         */
        fun computeInitialDelayMs(
            nextRunAtMs: Long,
            nowEpochMs: Long,
            minDelayMs: Long = MIN_INITIAL_DELAY_MS,
        ): Long {
            val safeFloor = minDelayMs.coerceAtLeast(0L)
            val delta = nextRunAtMs - nowEpochMs
            return if (delta < safeFloor) safeFloor else delta
        }

        /**
         * Pure scheduling decision determining whether [task] should be enqueued into [WorkManager]
         * or cancelled (when blank ID, disabled, or lacking any valid upcoming cron trigger).
         */
        fun planTaskWork(
            task: AutomationTaskRecord,
            nowEpochMs: Long,
            zoneId: ZoneId = ZoneId.systemDefault(),
            minDelayMs: Long = MIN_INITIAL_DELAY_MS,
        ): AutomationWorkPlan {
            val taskId = task.id.trim()
            if (taskId.isEmpty()) {
                return AutomationWorkPlan.Cancel(
                    taskId = "",
                    uniqueWorkName = "",
                    reason = "Automation task ID is blank.",
                )
            }

            val workName = uniqueWorkName(taskId)
            if (!task.enabled) {
                return AutomationWorkPlan.Cancel(
                    taskId = taskId,
                    uniqueWorkName = workName,
                    reason = "Automation task '$taskId' is disabled.",
                )
            }

            val resolvedNextRun = task.nextRunAtMs
                ?: CronScheduleParser.nextTriggerAtMs(
                    expr = task.cronExpression,
                    fromEpochMs = nowEpochMs,
                    zoneId = zoneId,
                )

            if (resolvedNextRun == null) {
                return AutomationWorkPlan.Cancel(
                    taskId = taskId,
                    uniqueWorkName = workName,
                    reason = "No upcoming cron trigger available for task '$taskId'.",
                )
            }

            val delayMs = computeInitialDelayMs(
                nextRunAtMs = resolvedNextRun,
                nowEpochMs = nowEpochMs,
                minDelayMs = minDelayMs,
            )

            return AutomationWorkPlan.Enqueue(
                taskId = taskId,
                uniqueWorkName = workName,
                targetRunAtMs = resolvedNextRun,
                initialDelayMs = delayMs,
            )
        }

        /**
         * Computes a stable notification ID outside the foreground service notification range.
         */
        fun notificationIdForTask(taskId: String): Int =
            NOTIFICATION_ID_BASE + (taskId.hashCode() and 0x7FFF)

        /**
         * Pure JVM-testable background execution pipeline shared by [AutomationBackgroundWorker]:
         * loads the task from [repository], executes [promptExecutor], persists [AutomationRunLog],
         * advances `nextRunAtMs` via [CronScheduleParser.nextTriggerAtMs], and returns the next
         * [AutomationWorkPlan].
         */
        internal suspend fun executeScheduledTaskAndAdvance(
            taskId: String,
            repository: AutomationRepository,
            promptExecutor: suspend (AutomationTaskRecord) -> kotlin.Result<String>,
            clock: () -> Long = System::currentTimeMillis,
            zoneId: ZoneId = ZoneId.systemDefault(),
            minDelayMs: Long = MIN_INITIAL_DELAY_MS,
        ): AutomationBackgroundExecutionOutcome {
            val normalizedId = taskId.trim()
            if (normalizedId.isEmpty()) {
                return AutomationBackgroundExecutionOutcome.Skipped("Blank task ID.")
            }

            val task = repository.loadTasks().firstOrNull { it.id == normalizedId }
                ?: return AutomationBackgroundExecutionOutcome.Skipped("Task '$normalizedId' not found.")

            if (!task.enabled) {
                return AutomationBackgroundExecutionOutcome.Skipped("Task '$normalizedId' is disabled.")
            }

            val startedAtMs = clock()
            val execResult = try {
                promptExecutor(task)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                kotlin.Result.failure(t)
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

            val latestTask = repository.loadTasks().firstOrNull { it.id == task.id }
            val nextPlan = if (latestTask == null) {
                AutomationWorkPlan.Cancel(
                    taskId = task.id,
                    uniqueWorkName = uniqueWorkName(task.id),
                    reason = "Task '${task.id}' was deleted during execution.",
                )
            } else if (!latestTask.enabled) {
                repository.upsertTask(
                    latestTask.copy(
                        lastRunAtMs = finishedAtMs,
                        lastRunStatus = status,
                        lastRunSummary = summary,
                        nextRunAtMs = null,
                    ),
                )
                AutomationWorkPlan.Cancel(
                    taskId = latestTask.id,
                    uniqueWorkName = uniqueWorkName(latestTask.id),
                    reason = "Task '${latestTask.id}' was disabled during execution.",
                )
            } else {
                val advancedNextRun = CronScheduleParser.nextTriggerAtMs(
                    expr = latestTask.cronExpression,
                    fromEpochMs = finishedAtMs,
                    zoneId = zoneId,
                )
                val updatedTask = repository.upsertTask(
                    latestTask.copy(
                        lastRunAtMs = finishedAtMs,
                        lastRunStatus = status,
                        lastRunSummary = summary,
                        nextRunAtMs = advancedNextRun,
                    ),
                )
                planTaskWork(
                    task = updatedTask,
                    nowEpochMs = finishedAtMs,
                    zoneId = zoneId,
                    minDelayMs = minDelayMs,
                )
            }

            return AutomationBackgroundExecutionOutcome.Executed(
                task = latestTask ?: task,
                log = savedLog,
                nextPlan = nextPlan,
            )
        }
    }
}

/**
 * Android [CoroutineWorker] waking up on scheduled [AutomationTaskRecord] trigger timestamps,
 * executing the due task, persisting [AutomationRunLog], emitting a result notification on channel
 * `agy_automation_results`, and scheduling the next cron trigger via [AutomationWorkManagerScheduler].
 */
class AutomationBackgroundWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val taskId = inputData.getString(AutomationWorkManagerScheduler.KEY_TASK_ID)
            ?.trim()
            .orEmpty()
        if (taskId.isEmpty()) {
            return Result.success()
        }

        val repository = FileAutomationRepository(
            storageFile = File(applicationContext.filesDir, FileAutomationRepository.DEFAULT_FILE_NAME),
        )
        val executor: suspend (AutomationTaskRecord) -> kotlin.Result<String> =
            AutomationBackgroundExecutorRegistry.promptExecutor
                ?: { task -> executeTaskColdStart(applicationContext, task) }

        val outcome = AutomationWorkManagerScheduler.executeScheduledTaskAndAdvance(
            taskId = taskId,
            repository = repository,
            promptExecutor = executor,
        )

        if (outcome is AutomationBackgroundExecutionOutcome.Executed) {
            val scheduler = AutomationWorkManagerScheduler(applicationContext)
            scheduler.applyPlan(outcome.nextPlan)
            postResultNotificationSafely(
                context = applicationContext,
                task = outcome.task,
                log = outcome.log,
            )
            runCatching {
                AutomationBackgroundExecutorRegistry.onRunCompleted?.invoke(outcome.task.id, outcome.log)
            }
        }

        return Result.success()
    }

    private suspend fun executeTaskColdStart(
        context: Context,
        task: AutomationTaskRecord,
    ): kotlin.Result<String> {
        val prompt = task.prompt.trim()
        if (prompt.isEmpty()) {
            return kotlin.Result.failure(IllegalArgumentException("自动化任务提示词不能为空。"))
        }

        val env = ExecutionEnvironment.fromStoredValue(task.environment)
        if (env == ExecutionEnvironment.CLOUD_REMOTE_AGENT) {
            return kotlin.Result.failure(
                UnsupportedOperationException(
                    "云端 Linux（--remote-agent）仅支持交互式会话，暂不支持后台定时执行（${DesktopParityDefaults.OFFICIAL_REMOTE_AGENT_URL}）。",
                ),
            )
        }

        val binaryLocator = DefaultAgyBinaryLocator(context)
        val workspaceRegistry = SharedPreferencesWorkspaceRegistry(context)
        val workspaceSandbox = WorkspaceSandboxManager(
            appFilesDir = context.filesDir,
            appCacheDir = context.cacheDir,
            workspaceRegistry = workspaceRegistry,
        )
        val credentialStore = AndroidKeystoreCredentialStore(context)
        val authManager = DefaultAuthManager(
            binaryLocator = binaryLocator,
            workspaceSandbox = workspaceSandbox,
            credentialStore = credentialStore,
        )

        val authState = try {
            authManager.refreshStatus()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            authManager.authState.value
        }
        if (authState !is AuthState.Authenticated) {
            return kotlin.Result.failure(
                IllegalStateException("未登录 Antigravity / Gemini 账号，无法后台执行自动化任务。"),
            )
        }

        val binaryPathResult = binaryLocator.resolveBinaryPath()
        if (binaryPathResult.isFailure) {
            val detail = binaryPathResult.exceptionOrNull()?.message ?: "libagy.so 不可用"
            return kotlin.Result.failure(IllegalStateException("本地引擎未就绪：$detail"))
        }

        val settings = SharedPreferencesAgySettingsStore(context).load()
        val isolation = workspaceSandbox.isolationPaths()
        val defaultWorkspaceRoot = runCatching {
            DefaultWorkspaceInitializer(context).ensureDefaultWorkspace().getOrNull()?.rootPath
        }.getOrNull() ?: File(context.filesDir, "workspaces/default").apply { mkdirs() }.absolutePath

        val projectWorkspacePath = runCatching {
            FileProjectRepository(
                storageFile = File(context.filesDir, FileProjectRepository.DEFAULT_FILE_NAME),
                defaultWorkspacePath = defaultWorkspaceRoot,
            ).loadProjects()
                .firstOrNull { it.id == task.projectId && !it.isCloudRemote }
                ?.workspacePath
                ?.takeIf { path ->
                    val dir = File(path)
                    dir.exists() && dir.isDirectory
                }
        }.getOrNull()

        val activeWorkspaceRoot = runCatching {
            val activeId = workspaceRegistry.activeWorkspaceId()
            workspaceRegistry.loadRecords().firstOrNull { it.id == activeId }?.rootPath
        }.getOrNull()

        val workspaceRoot = projectWorkspacePath ?: activeWorkspaceRoot ?: defaultWorkspaceRoot

        val authEnv = try {
            authManager.resolveLaunchEnv()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            emptyMap()
        }

        val config = AgyProcessConfigMapper.buildStreamConfig(
            settings = settings,
            isolation = isolation,
            workspaceRoot = workspaceRoot,
            authEnv = authEnv,
        ).copy(
            launchMode = AgyLaunchMode.ONE_SHOT,
            sandboxEnabled = true,
        )

        val args = try {
            config.toCliArgs(oneShotPrompt = prompt)
        } catch (t: Throwable) {
            return kotlin.Result.failure(
                IllegalArgumentException("构造自动化命令失败：${t.message ?: t::class.java.simpleName}", t),
            )
        }

        val processManager = DefaultAgyProcessManager(
            binaryLocator = binaryLocator,
            foregroundServiceController = null,
        )

        return try {
            processManager.runOneShot(config, args).fold(
                onSuccess = { stdout ->
                    kotlin.Result.success(stdout.trim().ifEmpty { "自动化任务执行完成（无输出）。" })
                },
                onFailure = { err ->
                    val detail = err.message?.trim().orEmpty()
                        .ifEmpty { "执行失败（请检查网络、代理或登录状态）" }
                    kotlin.Result.failure(IllegalStateException(detail, err))
                },
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val detail = t.message?.trim().orEmpty().ifEmpty { t::class.java.simpleName }
            kotlin.Result.failure(IllegalStateException("自动化任务执行异常：$detail", t))
        }
    }

    private fun postResultNotificationSafely(
        context: Context,
        task: AutomationTaskRecord,
        log: AutomationRunLog,
    ) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val granted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) == PackageManager.PERMISSION_GRANTED
                if (!granted) return
            }

            ensureResultNotificationChannel(context)

            val succeeded = log.status == AutomationRunStatus.SUCCEEDED
            val title = if (succeeded) {
                "定时任务完成：${task.name}"
            } else {
                "定时任务失败：${task.name}"
            }
            val body = log.outputSummary.ifBlank {
                if (succeeded) "后台自动化任务已执行完成。" else "后台自动化任务执行失败。"
            }

            val builder = NotificationCompat.Builder(
                context,
                AutomationWorkManagerScheduler.NOTIFICATION_CHANNEL_ID,
            )
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setAutoCancel(true)

            createLaunchPendingIntent(context)?.let { builder.setContentIntent(it) }

            NotificationManagerCompat.from(context).notify(
                AutomationWorkManagerScheduler.notificationIdForTask(task.id),
                builder.build(),
            )
        }
    }

    private fun ensureResultNotificationChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(AutomationWorkManagerScheduler.NOTIFICATION_CHANNEL_ID) != null) {
            return
        }
        val channel = NotificationChannel(
            AutomationWorkManagerScheduler.NOTIFICATION_CHANNEL_ID,
            CHANNEL_NAME,
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = CHANNEL_DESCRIPTION
        }
        manager.createNotificationChannel(channel)
    }

    private fun createLaunchPendingIntent(context: Context): PendingIntent? {
        val launchIntent = context.packageManager?.getLaunchIntentForPackage(context.packageName)
            ?: Intent().setComponent(ComponentName(context, MAIN_ACTIVITY_CLASS_NAME)).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
        return PendingIntent.getActivity(
            context,
            REQUEST_CODE_OPEN_APP,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        private const val CHANNEL_NAME: String = "Antigravity 定时任务结果"
        private const val CHANNEL_DESCRIPTION: String = "展示后台 WorkManager 定时自动化任务的执行结果通知"
        private const val MAIN_ACTIVITY_CLASS_NAME: String = "com.agymobile.MainActivity"
        private const val REQUEST_CODE_OPEN_APP: Int = 4001
    }
}
