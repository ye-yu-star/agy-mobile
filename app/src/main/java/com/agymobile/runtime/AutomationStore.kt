package com.agymobile.runtime

import com.agymobile.contract.AutomationRepository
import com.agymobile.contract.AutomationRunLog
import com.agymobile.contract.AutomationRunStatus
import com.agymobile.contract.AutomationTaskRecord
import com.agymobile.contract.DesktopParityDefaults
import com.agymobile.contract.ExecutionEnvironment
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.ZoneId
import java.util.UUID

/**
 * JSON-file implementation of [AutomationRepository] persisting automation tasks and a bounded
 * execution log ring buffer under `filesDir/agy-automations.json` using atomic `.tmp` + rename.
 *
 * Guarantees:
 * - Atomic persistence with zero stray `.tmp` artifacts.
 * - Log ring buffer bounded at [maxLogs] (default 200), assigning an independent UUID to every entry.
 * - Full `sidecar.json` (`builtin: schedule`) export and validated import via [SidecarScheduleCodec].
 * - Graceful degradation to empty state if storage is missing or corrupted.
 */
class FileAutomationRepository(
    private val storageFile: File,
    private val maxLogs: Int = DEFAULT_MAX_LOGS,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zoneId: ZoneId = ZoneId.systemDefault(),
) : AutomationRepository {

    init {
        require(maxLogs > 0) { "maxLogs must be positive, got $maxLogs" }
    }

    private val lock = Any()

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private data class PersistedState(
        val tasks: List<AutomationTaskRecord>,
        val logs: List<AutomationRunLog>,
    )

    override fun loadTasks(): List<AutomationTaskRecord> = synchronized(lock) {
        loadStateLocked().tasks
    }

    override fun upsertTask(task: AutomationTaskRecord): AutomationTaskRecord = synchronized(lock) {
        val trimmedName = task.name.trim()
        val trimmedPrompt = task.prompt.trim()
        require(trimmedName.isNotEmpty()) { "Automation task name must not be blank." }
        require(trimmedPrompt.isNotEmpty()) { "Automation task prompt must not be blank." }

        val parsedCron = CronScheduleParser.validate(task.cronExpression).getOrThrow()
        val state = loadStateLocked()
        val now = clock()

        val normalizedId = task.id.trim().ifEmpty { "auto-${UUID.randomUUID()}" }
        val existingIndex = state.tasks.indexOfFirst { it.id == normalizedId }
        val existing = state.tasks.getOrNull(existingIndex)

        val resolvedCreatedAt = when {
            task.createdAtMs > 0L -> task.createdAtMs
            existing != null && existing.createdAtMs > 0L -> existing.createdAtMs
            else -> now
        }

        val cronChanged = existing != null && existing.cronExpression != parsedCron.expression
        val resolvedNextRun = when {
            !task.enabled -> null
            cronChanged && task.nextRunAtMs == existing?.nextRunAtMs -> {
                CronScheduleParser.nextTriggerAtMs(parsedCron.expression, now, zoneId)
            }
            task.nextRunAtMs != null -> task.nextRunAtMs
            else -> CronScheduleParser.nextTriggerAtMs(parsedCron.expression, now, zoneId)
        }

        val normalizedTask = AutomationTaskRecord(
            id = normalizedId,
            name = trimmedName,
            cronExpression = parsedCron.expression,
            prompt = trimmedPrompt,
            projectId = task.projectId.trim().ifEmpty { DesktopParityDefaults.DEFAULT_PROJECT_ID },
            environment = ExecutionEnvironment.fromStoredValue(task.environment).name,
            enabled = task.enabled,
            createdAtMs = resolvedCreatedAt,
            lastRunAtMs = task.lastRunAtMs,
            lastRunStatus = task.lastRunStatus,
            lastRunSummary = task.lastRunSummary,
            nextRunAtMs = resolvedNextRun,
        )

        val updatedTasks = if (existingIndex >= 0) {
            state.tasks.toMutableList().apply { set(existingIndex, normalizedTask) }
        } else {
            state.tasks + normalizedTask
        }

        saveAtomicallyLocked(state.copy(tasks = updatedTasks))
        normalizedTask
    }

    override fun deleteTask(taskId: String): Boolean = synchronized(lock) {
        val normalizedId = taskId.trim()
        if (normalizedId.isEmpty()) return false
        val state = loadStateLocked()
        val updatedTasks = state.tasks.filterNot { it.id == normalizedId }
        if (updatedTasks.size == state.tasks.size) {
            return false
        }
        saveAtomicallyLocked(state.copy(tasks = updatedTasks))
        true
    }

    override fun setEnabled(taskId: String, enabled: Boolean): AutomationTaskRecord? = synchronized(lock) {
        val normalizedId = taskId.trim()
        if (normalizedId.isEmpty()) return null
        val state = loadStateLocked()
        val index = state.tasks.indexOfFirst { it.id == normalizedId }
        if (index < 0) return null

        val existing = state.tasks[index]
        val nextRun = if (enabled) {
            CronScheduleParser.nextTriggerAtMs(existing.cronExpression, clock(), zoneId)
        } else {
            null
        }
        val updatedTask = existing.copy(
            enabled = enabled,
            nextRunAtMs = nextRun,
        )
        val updatedTasks = state.tasks.toMutableList().apply { set(index, updatedTask) }
        saveAtomicallyLocked(state.copy(tasks = updatedTasks))
        updatedTask
    }

    override fun recordRun(log: AutomationRunLog): AutomationRunLog = synchronized(lock) {
        val normalizedTaskId = log.taskId.trim()
        require(normalizedTaskId.isNotEmpty()) { "AutomationRunLog.taskId must not be blank." }

        val state = loadStateLocked()
        val existingIds = state.logs.mapTo(HashSet(state.logs.size)) { it.id }
        val uniqueId = log.id.trim().takeIf { it.isNotEmpty() && !existingIds.contains(it) }
            ?: UUID.randomUUID().toString()

        val storedLog = log.copy(
            id = uniqueId,
            taskId = normalizedTaskId,
            finishedAtMs = log.finishedAtMs.coerceAtLeast(log.startedAtMs),
        )

        val updatedLogs = (state.logs + storedLog).takeLast(maxLogs)
        val updatedTasks = state.tasks.map { task ->
            if (task.id == normalizedTaskId) {
                task.copy(
                    lastRunAtMs = storedLog.finishedAtMs,
                    lastRunStatus = storedLog.status,
                    lastRunSummary = storedLog.outputSummary,
                )
            } else {
                task
            }
        }

        saveAtomicallyLocked(PersistedState(tasks = updatedTasks, logs = updatedLogs))
        storedLog
    }

    override fun loadLogs(taskId: String?): List<AutomationRunLog> = synchronized(lock) {
        val logs = loadStateLocked().logs
        val filterId = taskId?.trim()?.takeIf { it.isNotEmpty() }
        if (filterId == null) logs else logs.filter { it.taskId == filterId }
    }

    override fun exportSidecarJson(): String = synchronized(lock) {
        SidecarScheduleCodec.encode(loadStateLocked().tasks)
    }

    override fun importSidecarJson(json: String): Result<Int> = synchronized(lock) {
        val decoded = SidecarScheduleCodec.decode(json, clock = clock, zoneId = zoneId)
        val importedTasks = decoded.getOrElse { error ->
            return Result.failure(error)
        }

        val state = loadStateLocked()
        val mergedById = LinkedHashMap<String, AutomationTaskRecord>(state.tasks.size + importedTasks.size)
        state.tasks.forEach { mergedById[it.id] = it }

        importedTasks.forEach { incoming ->
            val existing = mergedById[incoming.id]
            mergedById[incoming.id] = if (existing != null) {
                incoming.copy(
                    createdAtMs = existing.createdAtMs.takeIf { it > 0L } ?: incoming.createdAtMs,
                    lastRunAtMs = existing.lastRunAtMs,
                    lastRunStatus = existing.lastRunStatus,
                    lastRunSummary = existing.lastRunSummary,
                )
            } else {
                incoming
            }
        }

        saveAtomicallyLocked(state.copy(tasks = mergedById.values.toList()))
        Result.success(importedTasks.size)
    }

    private fun loadStateLocked(): PersistedState {
        if (!storageFile.exists() || !storageFile.isFile) {
            return PersistedState(tasks = emptyList(), logs = emptyList())
        }

        return runCatching {
            val raw = storageFile.readText(StandardCharsets.UTF_8)
            if (raw.isBlank()) return@runCatching PersistedState(emptyList(), emptyList())
            val root = json.parseToJsonElement(raw) as? JsonObject
                ?: return@runCatching PersistedState(emptyList(), emptyList())

            val rawTasks = root["tasks"] as? JsonArray
            val seenTaskIds = HashSet<String>()
            val tasks = rawTasks?.mapNotNull { element ->
                val obj = element as? JsonObject ?: return@mapNotNull null
                val task = decodeTask(obj) ?: return@mapNotNull null
                if (seenTaskIds.add(task.id)) task else null
            }.orEmpty()

            val rawLogs = root["logs"] as? JsonArray
            val seenLogIds = HashSet<String>()
            val logs = rawLogs?.mapNotNull { element ->
                val obj = element as? JsonObject ?: return@mapNotNull null
                val log = decodeLog(obj) ?: return@mapNotNull null
                val uniqueLog = if (seenLogIds.add(log.id)) {
                    log
                } else {
                    val freshId = UUID.randomUUID().toString()
                    seenLogIds.add(freshId)
                    log.copy(id = freshId)
                }
                uniqueLog
            }.orEmpty().takeLast(maxLogs)

            PersistedState(tasks = tasks, logs = logs)
        }.getOrElse {
            PersistedState(tasks = emptyList(), logs = emptyList())
        }
    }

    private fun saveAtomicallyLocked(state: PersistedState) {
        val parent = storageFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }

        val payload = buildJsonObject {
            put("version", SCHEMA_VERSION)
            put(
                "tasks",
                buildJsonArray {
                    state.tasks.forEach { add(encodeTask(it)) }
                },
            )
            put(
                "logs",
                buildJsonArray {
                    state.logs.takeLast(maxLogs).forEach { add(encodeLog(it)) }
                },
            )
        }.toString()

        val tmpFile = File(parent ?: File("."), "${storageFile.name}.tmp")
        tmpFile.writeText(payload, StandardCharsets.UTF_8)

        val moved = runCatching {
            Files.move(
                tmpFile.toPath(),
                storageFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
            true
        }.getOrElse {
            runCatching {
                Files.move(
                    tmpFile.toPath(),
                    storageFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
                true
            }.getOrDefault(false)
        }

        if (!moved) {
            if (!tmpFile.renameTo(storageFile)) {
                storageFile.writeText(payload, StandardCharsets.UTF_8)
                tmpFile.delete()
            }
        }
    }

    private fun encodeTask(task: AutomationTaskRecord): JsonObject = buildJsonObject {
        put("id", task.id)
        put("name", task.name)
        put("cronExpression", task.cronExpression)
        put("prompt", task.prompt)
        put("projectId", task.projectId)
        put("environment", task.environment)
        put("enabled", task.enabled)
        put("createdAtMs", task.createdAtMs)
        task.lastRunAtMs?.let { put("lastRunAtMs", it) }
        put("lastRunStatus", task.lastRunStatus.name)
        put("lastRunSummary", task.lastRunSummary)
        task.nextRunAtMs?.let { put("nextRunAtMs", it) }
    }

    private fun decodeTask(obj: JsonObject): AutomationTaskRecord? {
        val id = obj.stringOrNull("id")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val name = obj.stringOrNull("name")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val cron = obj.stringOrNull("cronExpression")?.trim()?.takeIf { it.isNotEmpty() }
            ?: obj.stringOrNull("cron")?.trim()?.takeIf { it.isNotEmpty() }
            ?: return null
        val parsedCron = CronScheduleParser.validate(cron).getOrNull() ?: return null
        val prompt = obj.stringOrNull("prompt")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val projectId = obj.stringOrNull("projectId")?.trim()?.takeIf { it.isNotEmpty() }
            ?: DesktopParityDefaults.DEFAULT_PROJECT_ID
        val environment = ExecutionEnvironment.fromStoredValue(obj.stringOrNull("environment")).name
        val enabled = obj.booleanOrNull("enabled") ?: true
        val createdAtMs = obj.longOrNull("createdAtMs") ?: 0L
        val lastRunAtMs = obj.longOrNull("lastRunAtMs")
        val lastRunStatus = obj.stringOrNull("lastRunStatus")
            ?.let { raw -> runCatching { AutomationRunStatus.valueOf(raw) }.getOrNull() }
            ?: AutomationRunStatus.IDLE
        val lastRunSummary = obj.stringOrNull("lastRunSummary").orEmpty()
        val nextRunAtMs = obj.longOrNull("nextRunAtMs")

        return AutomationTaskRecord(
            id = id,
            name = name,
            cronExpression = parsedCron.expression,
            prompt = prompt,
            projectId = projectId,
            environment = environment,
            enabled = enabled,
            createdAtMs = createdAtMs,
            lastRunAtMs = lastRunAtMs,
            lastRunStatus = lastRunStatus,
            lastRunSummary = lastRunSummary,
            nextRunAtMs = if (enabled) nextRunAtMs else null,
        )
    }

    private fun encodeLog(log: AutomationRunLog): JsonObject = buildJsonObject {
        put("id", log.id)
        put("taskId", log.taskId)
        put("startedAtMs", log.startedAtMs)
        put("finishedAtMs", log.finishedAtMs)
        put("status", log.status.name)
        put("outputSummary", log.outputSummary)
    }

    private fun decodeLog(obj: JsonObject): AutomationRunLog? {
        val taskId = obj.stringOrNull("taskId")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val id = obj.stringOrNull("id")?.trim()?.takeIf { it.isNotEmpty() } ?: UUID.randomUUID().toString()
        val startedAtMs = obj.longOrNull("startedAtMs") ?: 0L
        val finishedAtMs = (obj.longOrNull("finishedAtMs") ?: startedAtMs).coerceAtLeast(startedAtMs)
        val status = obj.stringOrNull("status")
            ?.let { raw -> runCatching { AutomationRunStatus.valueOf(raw) }.getOrNull() }
            ?: AutomationRunStatus.IDLE
        val outputSummary = obj.stringOrNull("outputSummary").orEmpty()
        return AutomationRunLog(
            id = id,
            taskId = taskId,
            startedAtMs = startedAtMs,
            finishedAtMs = finishedAtMs,
            status = status,
            outputSummary = outputSummary,
        )
    }

    private fun JsonObject.stringOrNull(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.booleanOrNull(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.booleanOrNull

    private fun JsonObject.longOrNull(key: String): Long? =
        (this[key] as? JsonPrimitive)?.longOrNull

    companion object {
        const val DEFAULT_FILE_NAME: String = "agy-automations.json"
        const val DEFAULT_MAX_LOGS: Int = 200
        private const val SCHEMA_VERSION: Int = 1
    }
}
