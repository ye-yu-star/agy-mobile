package com.agymobile.runtime

import com.agymobile.contract.DesktopParityDefaults
import com.agymobile.contract.ProjectRecord
import com.agymobile.contract.ProjectRepository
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
import java.util.UUID

/**
 * JSON-file implementation of [ProjectRepository] persisting sidebar projects under
 * `filesDir/agy-projects.json` using atomic `.tmp` + rename writes.
 *
 * - Seeds two built-in defaults on first launch:
 *   1. `default` — local workspace (`defaultWorkspacePath`)
 *   2. `cloud-remote-default` — official cloud Linux (`https://antigravity.google.com`)
 * - Protects the built-in `default` project from deletion.
 * - Gracefully degrades to the default project list if the file is missing, blank, or corrupted.
 */
class FileProjectRepository(
    private val storageFile: File,
    private val defaultWorkspacePath: String,
    private val clock: () -> Long = System::currentTimeMillis,
) : ProjectRepository {

    private val lock = Any()

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    override fun loadProjects(): List<ProjectRecord> = synchronized(lock) {
        loadProjectsLocked(seedIfMissing = true)
    }

    override fun createProject(
        name: String,
        workspacePath: String,
        isCloudRemote: Boolean,
    ): ProjectRecord = synchronized(lock) {
        val trimmedName = name.trim()
        val trimmedPath = workspacePath.trim()
        require(trimmedName.isNotEmpty()) { "Project name must not be blank." }
        require(trimmedPath.isNotEmpty()) { "Project workspacePath must not be blank." }

        val current = loadProjectsLocked(seedIfMissing = false)
        val created = ProjectRecord(
            id = "proj-${UUID.randomUUID()}",
            name = trimmedName,
            workspacePath = trimmedPath,
            isCloudRemote = isCloudRemote,
            isCollapsed = false,
            createdAtMs = clock(),
        )
        val updated = current + created
        saveAtomicallyLocked(updated)
        created
    }

    override fun deleteProject(id: String): Boolean = synchronized(lock) {
        val normalizedId = id.trim()
        if (normalizedId.isEmpty() || normalizedId == DEFAULT_PROJECT_ID) {
            return false
        }
        val current = loadProjectsLocked(seedIfMissing = false)
        val updated = current.filterNot { it.id == normalizedId }
        if (updated.size == current.size) {
            return false
        }
        saveAtomicallyLocked(updated)
        true
    }

    override fun toggleCollapsed(id: String): ProjectRecord? = synchronized(lock) {
        val normalizedId = id.trim()
        if (normalizedId.isEmpty()) return null
        val current = loadProjectsLocked(seedIfMissing = false)
        val index = current.indexOfFirst { it.id == normalizedId }
        if (index < 0) return null

        val toggled = current[index].copy(isCollapsed = !current[index].isCollapsed)
        val updated = current.toMutableList().apply { set(index, toggled) }
        saveAtomicallyLocked(updated)
        toggled
    }

    override fun renameProject(id: String, newName: String): ProjectRecord? = synchronized(lock) {
        val normalizedId = id.trim()
        val trimmedName = newName.trim()
        if (normalizedId.isEmpty() || trimmedName.isEmpty()) return null

        val current = loadProjectsLocked(seedIfMissing = false)
        val index = current.indexOfFirst { it.id == normalizedId }
        if (index < 0) return null

        val renamed = current[index].copy(name = trimmedName)
        val updated = current.toMutableList().apply { set(index, renamed) }
        saveAtomicallyLocked(updated)
        renamed
    }

    private fun loadProjectsLocked(seedIfMissing: Boolean): List<ProjectRecord> {
        if (!storageFile.exists() || !storageFile.isFile) {
            val defaults = defaultProjects()
            if (seedIfMissing) {
                runCatching { saveAtomicallyLocked(defaults) }
            }
            return defaults
        }

        val parsed = runCatching {
            val raw = storageFile.readText(StandardCharsets.UTF_8)
            if (raw.isBlank()) return@runCatching null
            val root = json.parseToJsonElement(raw) as? JsonArray ?: return@runCatching null
            val seenIds = HashSet<String>(root.size)
            val records = root.mapNotNull { element ->
                val obj = element as? JsonObject ?: return@mapNotNull null
                val record = decodeProject(obj) ?: return@mapNotNull null
                if (seenIds.add(record.id)) record else null
            }
            records.takeIf { it.isNotEmpty() }
        }.getOrNull()

        if (parsed == null) {
            return defaultProjects()
        }

        return if (parsed.any { it.id == DEFAULT_PROJECT_ID }) {
            parsed
        } else {
            listOf(defaultLocalProject()) + parsed
        }
    }

    private fun saveAtomicallyLocked(projects: List<ProjectRecord>) {
        val parent = storageFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val payload = buildJsonArray {
            projects.forEach { add(encodeProject(it)) }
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

    private fun defaultProjects(): List<ProjectRecord> = listOf(
        defaultLocalProject(),
        ProjectRecord(
            id = CLOUD_REMOTE_PROJECT_ID,
            name = DesktopParityDefaults.CLOUD_REMOTE_PROJECT_NAME,
            workspacePath = DesktopParityDefaults.OFFICIAL_REMOTE_AGENT_URL,
            isCloudRemote = true,
            isCollapsed = false,
            createdAtMs = clock(),
        ),
    )

    private fun defaultLocalProject(): ProjectRecord = ProjectRecord(
        id = DEFAULT_PROJECT_ID,
        name = DesktopParityDefaults.DEFAULT_PROJECT_NAME,
        workspacePath = defaultWorkspacePath,
        isCloudRemote = false,
        isCollapsed = false,
        createdAtMs = clock(),
    )

    private fun encodeProject(record: ProjectRecord): JsonObject = buildJsonObject {
        put("id", record.id)
        put("name", record.name)
        put("workspacePath", record.workspacePath)
        put("isCloudRemote", record.isCloudRemote)
        put("isCollapsed", record.isCollapsed)
        put("createdAtMs", record.createdAtMs)
    }

    private fun decodeProject(obj: JsonObject): ProjectRecord? {
        val id = obj.stringOrNull("id")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val name = obj.stringOrNull("name")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val workspacePath = obj.stringOrNull("workspacePath")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val isCloudRemote = obj.booleanOrNull("isCloudRemote") ?: false
        val isCollapsed = obj.booleanOrNull("isCollapsed") ?: false
        val createdAtMs = obj.longOrNull("createdAtMs") ?: 0L
        return ProjectRecord(
            id = id,
            name = name,
            workspacePath = workspacePath,
            isCloudRemote = isCloudRemote,
            isCollapsed = isCollapsed,
            createdAtMs = createdAtMs,
        )
    }

    private fun JsonObject.stringOrNull(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.booleanOrNull(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.booleanOrNull

    private fun JsonObject.longOrNull(key: String): Long? =
        (this[key] as? JsonPrimitive)?.longOrNull

    companion object {
        const val DEFAULT_FILE_NAME: String = "agy-projects.json"
        const val DEFAULT_PROJECT_ID: String = DesktopParityDefaults.DEFAULT_PROJECT_ID
        const val CLOUD_REMOTE_PROJECT_ID: String = DesktopParityDefaults.CLOUD_REMOTE_PROJECT_ID
    }
}
