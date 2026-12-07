package com.agymobile.mcp.device

import com.agymobile.contract.DeviceAuditEntry
import com.agymobile.contract.DeviceSafetyPolicy
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * Atomic `.tmp`-backed JSON persistence for [DeviceSafetyPolicy] (`agy-device-policy.json`,
 * including `showHandOverlay` and `autoRegisterMcp` with backward-compatible defaults for older
 * policy files) and bounded [DeviceAuditEntry] ring buffer (`agy-device-audit.json`, capped at
 * 300 entries with independent UUIDs).
 */
class DevicePolicyAndAuditStore(
    private val storageDir: File,
    private val maxAuditEntries: Int = DEFAULT_MAX_AUDIT_ENTRIES,
) {
    init {
        require(maxAuditEntries > 0) { "maxAuditEntries must be positive, got $maxAuditEntries" }
    }

    private val lock = Any()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        isLenient = true
    }

    val policyFile: File
        get() = File(storageDir, POLICY_FILE_NAME)

    val auditFile: File
        get() = File(storageDir, AUDIT_FILE_NAME)

    fun loadPolicy(): DeviceSafetyPolicy = synchronized(lock) {
        val file = policyFile
        if (!file.exists() || !file.isFile) {
            return DeviceSafetyPolicy()
        }
        runCatching {
            val raw = file.readText(StandardCharsets.UTF_8)
            if (raw.isBlank()) return@runCatching DeviceSafetyPolicy()
            sanitizePolicy(json.decodeFromString<DeviceSafetyPolicy>(raw))
        }.getOrElse {
            DeviceSafetyPolicy()
        }
    }

    fun savePolicy(policy: DeviceSafetyPolicy): DeviceSafetyPolicy = synchronized(lock) {
        val sanitized = sanitizePolicy(policy)
        val payload = json.encodeToString(sanitized)
        writeAtomicallyLocked(policyFile, payload)
        sanitized
    }

    fun loadAuditLogs(): List<DeviceAuditEntry> = synchronized(lock) {
        loadAuditLogsLocked()
    }

    fun appendAuditEntry(entry: DeviceAuditEntry): DeviceAuditEntry = synchronized(lock) {
        val existing = loadAuditLogsLocked()
        val usedIds = existing.mapTo(HashSet(existing.size + 1)) { it.id }
        val uniqueId = entry.id.trim().takeIf { it.isNotEmpty() && !usedIds.contains(it) }
            ?: generateUniqueUuid(usedIds)

        val stored = entry.copy(
            id = uniqueId,
            targetSummary = entry.targetSummary.trim(),
            targetPackage = entry.targetPackage.trim(),
            resultSummary = entry.resultSummary.trim(),
        )
        val updated = (existing + stored).takeLast(maxAuditEntries)
        writeAtomicallyLocked(auditFile, json.encodeToString(updated))
        stored
    }

    fun clearAuditLogs() = synchronized(lock) {
        writeAtomicallyLocked(auditFile, json.encodeToString(emptyList<DeviceAuditEntry>()))
    }

    private fun loadAuditLogsLocked(): List<DeviceAuditEntry> {
        val file = auditFile
        if (!file.exists() || !file.isFile) {
            return emptyList()
        }
        return runCatching {
            val raw = file.readText(StandardCharsets.UTF_8)
            if (raw.isBlank()) return@runCatching emptyList()
            val decoded = json.decodeFromString<List<DeviceAuditEntry>>(raw)
            val seenIds = HashSet<String>(decoded.size)
            decoded.map { entry ->
                val trimmedId = entry.id.trim()
                val uniqueId = if (trimmedId.isNotEmpty() && seenIds.add(trimmedId)) {
                    trimmedId
                } else {
                    generateUniqueUuid(seenIds)
                }
                if (uniqueId == entry.id) entry else entry.copy(id = uniqueId)
            }.takeLast(maxAuditEntries)
        }.getOrElse {
            emptyList()
        }
    }

    private fun sanitizePolicy(policy: DeviceSafetyPolicy): DeviceSafetyPolicy {
        val cleanedPackages = policy.blockedPackages
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
        return policy.copy(
            maxActionsPerMinute = policy.maxActionsPerMinute.coerceAtLeast(0),
            blockedPackages = cleanedPackages,
        )
    }

    private fun generateUniqueUuid(existingIds: MutableSet<String>): String {
        while (true) {
            val candidate = UUID.randomUUID().toString()
            if (existingIds.add(candidate)) {
                return candidate
            }
        }
    }

    private fun writeAtomicallyLocked(targetFile: File, payload: String) {
        val parent = targetFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val tmpFile = File(parent ?: File("."), "${targetFile.name}.tmp")
        try {
            tmpFile.writeText(payload, StandardCharsets.UTF_8)

            val moved = runCatching {
                Files.move(
                    tmpFile.toPath(),
                    targetFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
                true
            }.getOrElse {
                runCatching {
                    Files.move(
                        tmpFile.toPath(),
                        targetFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                    true
                }.getOrDefault(false)
            }

            if (!moved) {
                if (!tmpFile.renameTo(targetFile)) {
                    targetFile.writeText(payload, StandardCharsets.UTF_8)
                }
            }
        } finally {
            if (tmpFile.exists()) {
                runCatching { tmpFile.delete() }
            }
        }
    }

    companion object {
        const val POLICY_FILE_NAME: String = "agy-device-policy.json"
        const val AUDIT_FILE_NAME: String = "agy-device-audit.json"
        const val DEFAULT_MAX_AUDIT_ENTRIES: Int = 300
    }
}
