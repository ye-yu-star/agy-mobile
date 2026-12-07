package com.agymobile.runtime

import android.content.Context
import android.content.SharedPreferences
import com.agymobile.contract.WorkspacePermissionMode
import com.agymobile.contract.WorkspaceRecord
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Persists the non-secret workspace registry (ids, display names, root paths, permission modes,
 * and the active workspace id). Android uses [SharedPreferencesWorkspaceRegistry]; JVM unit tests
 * use [InMemoryWorkspaceRegistry]. All destructive/sandbox path checks remain in the sandbox layer;
 * this registry only stores validated metadata.
 */
interface WorkspaceRegistry {
    fun loadRecords(): List<WorkspaceRecord>
    fun activeWorkspaceId(): String?
    fun saveRecords(records: List<WorkspaceRecord>): Result<Unit>
    fun setActiveWorkspaceId(id: String): Result<Unit>
}

@Serializable
internal data class StoredWorkspaceRecord(
    val id: String,
    val displayName: String,
    val rootPath: String,
    val permissionMode: String,
    val createdAtEpochMs: Long,
    val lastOpenedAtEpochMs: Long,
)

internal object WorkspaceRegistryJson {
    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    fun encode(records: List<WorkspaceRecord>): String {
        val stored = records.map { record ->
            StoredWorkspaceRecord(
                id = record.id,
                displayName = record.displayName,
                rootPath = record.rootPath,
                permissionMode = record.permissionMode.name,
                createdAtEpochMs = record.createdAtEpochMs,
                lastOpenedAtEpochMs = record.lastOpenedAtEpochMs,
            )
        }
        return json.encodeToString(stored)
    }

    fun decode(raw: String?): List<WorkspaceRecord> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            json.decodeFromString<List<StoredWorkspaceRecord>>(raw).mapNotNull { stored ->
                val mode = WorkspacePermissionMode.entries.firstOrNull { it.name == stored.permissionMode }
                    ?: return@mapNotNull null
                WorkspaceRecord(
                    id = stored.id,
                    displayName = stored.displayName,
                    rootPath = stored.rootPath,
                    permissionMode = mode,
                    createdAtEpochMs = stored.createdAtEpochMs,
                    lastOpenedAtEpochMs = stored.lastOpenedAtEpochMs,
                )
            }
        }.getOrDefault(emptyList())
    }
}

class SharedPreferencesWorkspaceRegistry(
    context: Context,
    private val prefsName: String = DEFAULT_PREFS_NAME,
) : WorkspaceRegistry {

    private val appContext: Context = context.applicationContext ?: context
    private val prefs: SharedPreferences by lazy {
        appContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
    }

    override fun loadRecords(): List<WorkspaceRecord> =
        WorkspaceRegistryJson.decode(prefs.getString(KEY_RECORDS, null))

    override fun activeWorkspaceId(): String? =
        prefs.getString(KEY_ACTIVE_ID, null)?.takeIf { it.isNotBlank() }

    override fun saveRecords(records: List<WorkspaceRecord>): Result<Unit> = runCatching {
        val committed = prefs.edit()
            .putString(KEY_RECORDS, WorkspaceRegistryJson.encode(records))
            .commit()
        check(committed) { "Failed to commit workspace registry to SharedPreferences." }
    }

    override fun setActiveWorkspaceId(id: String): Result<Unit> = runCatching {
        val committed = prefs.edit()
            .putString(KEY_ACTIVE_ID, id)
            .commit()
        check(committed) { "Failed to commit active workspace id to SharedPreferences." }
    }

    companion object {
        const val DEFAULT_PREFS_NAME: String = "agy_mobile_workspace_registry"

        private const val KEY_RECORDS: String = "workspace_records"
        private const val KEY_ACTIVE_ID: String = "active_workspace_id"
    }
}

class InMemoryWorkspaceRegistry(
    records: List<WorkspaceRecord> = emptyList(),
    activeId: String? = null,
) : WorkspaceRegistry {

    private var currentRecords: List<WorkspaceRecord> = records
    private var currentActiveId: String? = activeId

    override fun loadRecords(): List<WorkspaceRecord> = currentRecords

    override fun activeWorkspaceId(): String? = currentActiveId

    override fun saveRecords(records: List<WorkspaceRecord>): Result<Unit> {
        currentRecords = records
        return Result.success(Unit)
    }

    override fun setActiveWorkspaceId(id: String): Result<Unit> {
        currentActiveId = id
        return Result.success(Unit)
    }
}
