package com.agymobile.contract

import kotlinx.coroutines.flow.StateFlow

/**
 * M2 Desktop Parity incremental contracts covering:
 * 1. Multi-tab embedded browser state and bookmarks (`AuxiliaryPaneType.BROWSER`).
 * 2. Declarative cron automations compatible with desktop `sidecar.json` (`builtin: schedule`).
 *
 * Strictly additive: must never modify the six frozen Phase 1 contract files or
 * `DesktopParityContracts.kt`.
 */

/**
 * Single persisted browser tab inside the M2 multi-tab auxiliary browser pane.
 */
data class BrowserTabRecord(
    val id: String,
    val title: String,
    val url: String,
    val isPinned: Boolean = false,
    val updatedAtMs: Long = 0L,
)

/**
 * Single persisted browser bookmark entry.
 */
data class BrowserBookmarkRecord(
    val id: String,
    val title: String,
    val url: String,
    val createdAtMs: Long = 0L,
)

/**
 * Consistent immutable snapshot of all open browser tabs, the currently active tab id,
 * and saved bookmarks.
 *
 * Invariants guaranteed by implementations:
 * - [tabs] is never empty.
 * - [activeTabId] always references an existing entry in [tabs].
 */
data class BrowserStateSnapshot(
    val tabs: List<BrowserTabRecord>,
    val activeTabId: String,
    val bookmarks: List<BrowserBookmarkRecord>,
)

/**
 * Persistent repository backing the M2 multi-tab auxiliary browser and bookmark bar.
 */
interface BrowserTabRepository {
    fun loadState(): BrowserStateSnapshot
    fun openTab(url: String, title: String = ""): BrowserStateSnapshot
    fun closeTab(tabId: String): BrowserStateSnapshot
    fun selectTab(tabId: String): BrowserStateSnapshot
    fun updateTab(tabId: String, url: String, title: String = ""): BrowserStateSnapshot
    fun addBookmark(title: String, url: String): BrowserStateSnapshot
    fun removeBookmark(bookmarkId: String): BrowserStateSnapshot
}

/**
 * Lifecycle and terminal result state for an automation task execution.
 */
enum class AutomationRunStatus {
    IDLE,
    RUNNING,
    SUCCEEDED,
    FAILED,
}

/**
 * Persisted scheduled automation task aligned with desktop `sidecar.json` (`builtin: schedule`).
 */
data class AutomationTaskRecord(
    val id: String,
    val name: String,
    val cronExpression: String,
    val prompt: String,
    val projectId: String = DesktopParityDefaults.DEFAULT_PROJECT_ID,
    val environment: String = ExecutionEnvironment.LOCAL_SANDBOX.name,
    val enabled: Boolean = true,
    val createdAtMs: Long = 0L,
    val lastRunAtMs: Long? = null,
    val lastRunStatus: AutomationRunStatus = AutomationRunStatus.IDLE,
    val lastRunSummary: String = "",
    val nextRunAtMs: Long? = null,
)

/**
 * Single execution history entry recorded in the automation log ring buffer.
 * Each entry carries a unique [id] (UUID) for stable Compose LazyColumn keys.
 */
data class AutomationRunLog(
    val id: String,
    val taskId: String,
    val startedAtMs: Long,
    val finishedAtMs: Long,
    val status: AutomationRunStatus,
    val outputSummary: String,
)

/**
 * Persistent repository storing automation task definitions, bounded run logs,
 * and desktop-compatible `sidecar.json` import/export.
 */
interface AutomationRepository {
    fun loadTasks(): List<AutomationTaskRecord>
    fun upsertTask(task: AutomationTaskRecord): AutomationTaskRecord
    fun deleteTask(taskId: String): Boolean
    fun setEnabled(taskId: String, enabled: Boolean): AutomationTaskRecord?
    fun recordRun(log: AutomationRunLog): AutomationRunLog
    fun loadLogs(taskId: String? = null): List<AutomationRunLog>
    fun exportSidecarJson(): String
    fun importSidecarJson(json: String): Result<Int>
}

/**
 * Coroutine-based automation scheduler engine managing periodic due checks,
 * re-entrancy protection, manual immediate triggers, and reactive state flows.
 */
interface AutomationSchedulerEngine {
    val tasksFlow: StateFlow<List<AutomationTaskRecord>>
    val logsFlow: StateFlow<List<AutomationRunLog>>

    fun start()
    fun stop()
    fun refresh()
    fun upsertTask(task: AutomationTaskRecord): Result<AutomationTaskRecord>
    fun deleteTask(taskId: String): Boolean
    fun toggleTask(taskId: String, enabled: Boolean): AutomationTaskRecord?
    suspend fun runNow(taskId: String): Result<AutomationRunLog>
    fun exportSidecarJson(): String
    fun importSidecarJson(json: String): Result<Int>
}
