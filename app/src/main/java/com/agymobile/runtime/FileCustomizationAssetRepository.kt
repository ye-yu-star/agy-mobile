package com.agymobile.runtime

import com.agymobile.contract.BuiltinCustomizationTemplate
import com.agymobile.contract.CustomizationAssetRecord
import com.agymobile.contract.CustomizationAssetRepository
import com.agymobile.contract.CustomizationKind
import com.agymobile.contract.CustomizationScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

/**
 * File-backed [CustomizationAssetRepository] aligned with desktop Antigravity 2.0 directory layout:
 *
 * - Global scope (`globalRootDir`):
 *   - `skills/<slug>/SKILL.md`
 *   - `rules/<slug>.md`
 *   - `workflows/<slug>.md`
 * - Workspace scope (`workspaceRootDir`):
 *   - `.gemini/skills/<slug>/SKILL.md`
 *   - `.gemini/rules/<slug>.md`
 *   - `.gemini/workflows/<slug>.md`
 *
 * Persists enable/disable flags and metadata in `customization-state.json` via atomic `.tmp`
 * replacement, enforces strict slug & canonical-path containment checks against traversal, and
 * bundles 4 curated built-in templates.
 */
class FileCustomizationAssetRepository(
    private val globalRootDir: File,
    private val workspaceRootDirProvider: () -> File?,
    private val stateFile: File = File(globalRootDir, DEFAULT_STATE_FILE_NAME),
    private val clock: () -> Long = System::currentTimeMillis,
) : CustomizationAssetRepository {

    constructor(
        globalRootDir: File,
        workspaceRootDir: File?,
        stateFile: File = File(globalRootDir, DEFAULT_STATE_FILE_NAME),
        clock: () -> Long = System::currentTimeMillis,
    ) : this(
        globalRootDir = globalRootDir,
        workspaceRootDirProvider = { workspaceRootDir },
        stateFile = stateFile,
        clock = clock,
    )

    private val lock = Any()

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        prettyPrint = true
    }

    private data class AssetMetaEntry(
        val name: String,
        val description: String,
        val updatedAtMs: Long,
    )

    private data class CustomizationStateIndex(
        val disabledIds: LinkedHashSet<String>,
        val metadata: LinkedHashMap<String, AssetMetaEntry>,
    )

    override fun listAssets(
        kind: CustomizationKind?,
        scope: CustomizationScope?,
    ): List<CustomizationAssetRecord> = synchronized(lock) {
        val state = loadStateLocked()
        scanAssetsLocked(state = state, kindFilter = kind, scopeFilter = scope)
    }

    override fun saveAsset(
        name: String,
        kind: CustomizationKind,
        scope: CustomizationScope,
        description: String,
        content: String,
        enabled: Boolean,
    ): Result<CustomizationAssetRecord> = synchronized(lock) {
        runCatching {
            val trimmedName = name.trim()
            val slug = toSafeSlug(trimmedName)
            saveAssetWithSlugLocked(
                slug = slug,
                displayName = trimmedName,
                kind = kind,
                scope = scope,
                description = description.trim(),
                content = content,
                enabled = enabled,
            )
        }
    }

    override fun toggleAsset(
        id: String,
        enabled: Boolean,
    ): Result<CustomizationAssetRecord> = synchronized(lock) {
        runCatching {
            val normalizedId = id.trim()
            if (normalizedId.isEmpty()) {
                throw IllegalArgumentException("Customization asset id must not be blank.")
            }
            val state = loadStateLocked()
            val existing = scanAssetsLocked(state = state, kindFilter = null, scopeFilter = null)
                .firstOrNull { it.id == normalizedId }
                ?: throw NoSuchElementException("Customization asset not found: '$normalizedId'")

            val now = clock()
            if (enabled) {
                state.disabledIds.remove(normalizedId)
                // Clean up optional legacy sibling marker if present.
                val legacyMarker = File("${existing.filePath}.disabled")
                if (legacyMarker.exists() && legacyMarker.isFile && !Files.isSymbolicLink(legacyMarker.toPath())) {
                    runCatching { legacyMarker.delete() }
                }
            } else {
                state.disabledIds.add(normalizedId)
            }
            state.metadata[normalizedId] = AssetMetaEntry(
                name = existing.name,
                description = existing.description,
                updatedAtMs = now,
            )
            saveStateAtomicallyLocked(state)

            existing.copy(
                enabled = enabled,
                updatedAtMs = now,
            )
        }
    }

    override fun deleteAsset(id: String): Boolean = synchronized(lock) {
        val normalizedId = id.trim()
        if (normalizedId.isEmpty()) return false

        val state = loadStateLocked()
        val existing = scanAssetsLocked(state = state, kindFilter = null, scopeFilter = null)
            .firstOrNull { it.id == normalizedId }
            ?: return false

        val scopeBase = scopeBaseDir(existing.scope) ?: return false
        val targetFile = File(existing.filePath)
        if (!isStrictlyInsideRoot(scopeBase, targetFile)) {
            throw SecurityException("Refusing to delete asset outside root: '${targetFile.path}'")
        }
        if (Files.isSymbolicLink(targetFile.toPath())) {
            throw SecurityException("Refusing to delete symbolic link asset: '${targetFile.path}'")
        }

        val deleted = if (targetFile.exists()) targetFile.delete() else false
        val legacyMarker = File("${targetFile.path}.disabled")
        if (legacyMarker.exists() && legacyMarker.isFile && !Files.isSymbolicLink(legacyMarker.toPath())) {
            runCatching { legacyMarker.delete() }
        }

        if (existing.kind == CustomizationKind.SKILL) {
            val skillDir = targetFile.parentFile
            if (skillDir != null &&
                skillDir.isDirectory &&
                !Files.isSymbolicLink(skillDir.toPath()) &&
                isStrictlyInsideRoot(scopeBase, skillDir)
            ) {
                val remaining = skillDir.listFiles()
                if (remaining == null || remaining.isEmpty()) {
                    runCatching { skillDir.delete() }
                }
            }
        }

        state.disabledIds.remove(normalizedId)
        state.metadata.remove(normalizedId)
        saveStateAtomicallyLocked(state)

        deleted
    }

    override fun builtinTemplates(): List<BuiltinCustomizationTemplate> = BUILTIN_TEMPLATES

    override fun installTemplate(
        templateId: String,
        scope: CustomizationScope,
    ): Result<CustomizationAssetRecord> = synchronized(lock) {
        runCatching {
            val trimmedId = templateId.trim()
            val template = BUILTIN_TEMPLATES.firstOrNull {
                it.id.equals(trimmedId, ignoreCase = true)
            } ?: throw IllegalArgumentException("Unknown built-in customization template: '$templateId'")

            val safeSlug = toSafeSlug(template.id)
            saveAssetWithSlugLocked(
                slug = safeSlug,
                displayName = template.name,
                kind = template.kind,
                scope = scope,
                description = template.description,
                content = template.content,
                enabled = true,
            )
        }
    }

    private fun saveAssetWithSlugLocked(
        slug: String,
        displayName: String,
        kind: CustomizationKind,
        scope: CustomizationScope,
        description: String,
        content: String,
        enabled: Boolean,
    ): CustomizationAssetRecord {
        val scopeBase = scopeBaseDir(scope)
            ?: throw IllegalStateException("Workspace root directory is not configured for scope $scope.")

        val targetFile = resolveAssetFile(scopeBase, kind, slug)
        if (!isStrictlyInsideRoot(scopeBase, targetFile)) {
            throw SecurityException("Resolved asset path escapes root directory: '${targetFile.path}'")
        }

        val parentDir = targetFile.parentFile
            ?: throw SecurityException("Asset target has no parent directory: '${targetFile.path}'")
        if (parentDir.exists() && Files.isSymbolicLink(parentDir.toPath())) {
            throw SecurityException("Refusing to write through symbolic link directory: '${parentDir.path}'")
        }
        if (targetFile.exists() && Files.isSymbolicLink(targetFile.toPath())) {
            throw SecurityException("Refusing to overwrite symbolic link file: '${targetFile.path}'")
        }

        if (!parentDir.exists() && !parentDir.mkdirs() && !parentDir.exists()) {
            throw IllegalStateException("Unable to create customization directory: '${parentDir.path}'")
        }
        // Re-verify canonical containment after parent directories exist on disk.
        if (!isStrictlyInsideRoot(scopeBase, targetFile)) {
            throw SecurityException("Canonical asset path escapes root directory: '${targetFile.canonicalPath}'")
        }

        writeTextAtomically(targetFile, content)

        val now = clock()
        val id = buildAssetId(scope, kind, slug)
        val state = loadStateLocked()
        if (enabled) {
            state.disabledIds.remove(id)
        } else {
            state.disabledIds.add(id)
        }
        state.metadata[id] = AssetMetaEntry(
            name = displayName,
            description = description,
            updatedAtMs = now,
        )
        saveStateAtomicallyLocked(state)

        return CustomizationAssetRecord(
            id = id,
            name = displayName,
            kind = kind,
            scope = scope,
            description = description,
            filePath = targetFile.canonicalPath,
            content = content,
            enabled = enabled,
            updatedAtMs = now,
        )
    }

    private fun scanAssetsLocked(
        state: CustomizationStateIndex,
        kindFilter: CustomizationKind?,
        scopeFilter: CustomizationScope?,
    ): List<CustomizationAssetRecord> {
        val scopes = if (scopeFilter != null) listOf(scopeFilter) else listOf(
            CustomizationScope.GLOBAL,
            CustomizationScope.WORKSPACE,
        )
        val kinds = if (kindFilter != null) listOf(kindFilter) else listOf(
            CustomizationKind.SKILL,
            CustomizationKind.RULE,
            CustomizationKind.WORKFLOW,
        )

        val records = ArrayList<CustomizationAssetRecord>()
        for (scope in scopes) {
            val baseDir = scopeBaseDir(scope) ?: continue
            if (!baseDir.exists() || !baseDir.isDirectory || Files.isSymbolicLink(baseDir.toPath())) {
                continue
            }
            for (kind in kinds) {
                scanKindInScope(baseDir, scope, kind, state, records)
            }
        }

        return records.sortedWith(
            compareBy<CustomizationAssetRecord> { it.scope.ordinal }
                .thenBy { it.kind.ordinal }
                .thenBy { it.name.lowercase(Locale.US) }
                .thenBy { it.id },
        )
    }

    private fun scanKindInScope(
        scopeBase: File,
        scope: CustomizationScope,
        kind: CustomizationKind,
        state: CustomizationStateIndex,
        out: MutableList<CustomizationAssetRecord>,
    ) {
        val kindDir = File(scopeBase, kindDirectoryName(kind))
        if (!kindDir.exists() || !kindDir.isDirectory || Files.isSymbolicLink(kindDir.toPath())) {
            return
        }
        val children = kindDir.listFiles()?.sortedBy { it.name.lowercase(Locale.US) } ?: return

        for (child in children) {
            val childPath = child.toPath()
            if (Files.isSymbolicLink(childPath)) continue
            if (child.name.startsWith(".")) continue

            val pair: Pair<String, File>? = when (kind) {
                CustomizationKind.SKILL -> {
                    if (!Files.isDirectory(childPath, LinkOption.NOFOLLOW_LINKS)) {
                        null
                    } else {
                        val skillFile = File(child, SKILL_FILE_NAME)
                        if (skillFile.isFile && !Files.isSymbolicLink(skillFile.toPath())) {
                            child.name to skillFile
                        } else {
                            null
                        }
                    }
                }
                CustomizationKind.RULE, CustomizationKind.WORKFLOW -> {
                    if (Files.isRegularFile(childPath, LinkOption.NOFOLLOW_LINKS) &&
                        child.name.endsWith(".md", ignoreCase = true)
                    ) {
                        val slug = child.name.substring(0, child.name.length - 3)
                        if (slug.isNotEmpty()) slug to child else null
                    } else {
                        null
                    }
                }
            }

            val (slug, targetFile) = pair ?: continue
            if (!SAFE_SLUG_REGEX.matches(slug)) continue
            if (!isStrictlyInsideRoot(scopeBase, targetFile)) continue

            val content = runCatching { targetFile.readText(StandardCharsets.UTF_8) }.getOrNull() ?: continue
            val id = buildAssetId(scope, kind, slug)
            val meta = state.metadata[id]
            val frontmatter = parseSimpleFrontmatter(content)

            val resolvedName = meta?.name?.takeIf { it.isNotBlank() }
                ?: frontmatter["name"]?.takeIf { it.isNotBlank() }
                ?: slug
            val resolvedDescription = meta?.description
                ?: frontmatter["description"]
                ?: ""
            val updatedAt = meta?.updatedAtMs?.takeIf { it > 0L }
                ?: targetFile.lastModified().coerceAtLeast(0L)
            val legacyDisabled = File("${targetFile.path}.disabled").isFile
            val enabled = !state.disabledIds.contains(id) && !legacyDisabled

            out.add(
                CustomizationAssetRecord(
                    id = id,
                    name = resolvedName,
                    kind = kind,
                    scope = scope,
                    description = resolvedDescription,
                    filePath = targetFile.canonicalPath,
                    content = content,
                    enabled = enabled,
                    updatedAtMs = updatedAt,
                ),
            )
        }
    }

    private fun scopeBaseDir(scope: CustomizationScope): File? = when (scope) {
        CustomizationScope.GLOBAL -> globalRootDir
        CustomizationScope.WORKSPACE -> workspaceRootDirProvider()?.let { File(it, WORKSPACE_GEMINI_DIR) }
    }

    private fun resolveAssetFile(
        scopeBase: File,
        kind: CustomizationKind,
        slug: String,
    ): File = when (kind) {
        CustomizationKind.SKILL -> File(File(File(scopeBase, SKILLS_DIR_NAME), slug), SKILL_FILE_NAME)
        CustomizationKind.RULE -> File(File(scopeBase, RULES_DIR_NAME), "$slug.md")
        CustomizationKind.WORKFLOW -> File(File(scopeBase, WORKFLOWS_DIR_NAME), "$slug.md")
    }

    private fun kindDirectoryName(kind: CustomizationKind): String = when (kind) {
        CustomizationKind.SKILL -> SKILLS_DIR_NAME
        CustomizationKind.RULE -> RULES_DIR_NAME
        CustomizationKind.WORKFLOW -> WORKFLOWS_DIR_NAME
    }

    private fun isStrictlyInsideRoot(rootDir: File, target: File): Boolean {
        val rootCanon = runCatching { rootDir.canonicalFile.path }.getOrNull() ?: return false
        val targetCanon = runCatching { target.canonicalFile.path }.getOrNull() ?: return false
        val prefix = if (rootCanon.endsWith(File.separator)) rootCanon else rootCanon + File.separator
        return targetCanon.startsWith(prefix)
    }

    private fun loadStateLocked(): CustomizationStateIndex {
        val empty = CustomizationStateIndex(
            disabledIds = LinkedHashSet(),
            metadata = LinkedHashMap(),
        )
        if (!stateFile.exists() || !stateFile.isFile || Files.isSymbolicLink(stateFile.toPath())) {
            return empty
        }
        return runCatching {
            val raw = stateFile.readText(StandardCharsets.UTF_8)
            if (raw.isBlank()) return@runCatching empty
            val root = json.parseToJsonElement(raw) as? JsonObject ?: return@runCatching empty

            val disabledIds = LinkedHashSet<String>()
            val disabledArray = (root["disabled"] as? JsonArray) ?: (root[".disabled"] as? JsonArray)
            disabledArray?.forEach { element ->
                val value = (element as? JsonPrimitive)?.contentOrNull?.trim()
                if (!value.isNullOrEmpty()) {
                    disabledIds.add(value)
                }
            }

            val metadata = LinkedHashMap<String, AssetMetaEntry>()
            val metaObj = root["metadata"] as? JsonObject
            metaObj?.forEach { (id, value) ->
                val entryObj = value as? JsonObject ?: return@forEach
                val name = (entryObj["name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                val desc = (entryObj["description"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                val updatedAtMs = (entryObj["updatedAtMs"] as? JsonPrimitive)?.longOrNull ?: 0L
                if (id.isNotBlank()) {
                    metadata[id] = AssetMetaEntry(
                        name = name,
                        description = desc,
                        updatedAtMs = updatedAtMs,
                    )
                }
            }

            CustomizationStateIndex(disabledIds = disabledIds, metadata = metadata)
        }.getOrElse { empty }
    }

    private fun saveStateAtomicallyLocked(state: CustomizationStateIndex) {
        val payloadObj = buildJsonObject {
            put("version", STATE_SCHEMA_VERSION)
            put(
                "disabled",
                buildJsonArray {
                    state.disabledIds.sorted().forEach { add(JsonPrimitive(it)) }
                },
            )
            put(
                "metadata",
                buildJsonObject {
                    state.metadata.forEach { (id, entry) ->
                        put(
                            id,
                            buildJsonObject {
                                put("name", entry.name)
                                put("description", entry.description)
                                put("updatedAtMs", entry.updatedAtMs)
                            },
                        )
                    }
                },
            )
        }
        val payload = json.encodeToString(JsonObject.serializer(), payloadObj) + "\n"
        writeTextAtomically(stateFile, payload)
    }

    private fun writeTextAtomically(target: File, content: String) {
        val parent = target.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val tmpFile = File(parent ?: File("."), "${target.name}.${UUID.randomUUID().toString().take(8)}.tmp")
        try {
            tmpFile.writeText(content, StandardCharsets.UTF_8)
            val moved = runCatching {
                Files.move(
                    tmpFile.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
                true
            }.getOrElse {
                runCatching {
                    Files.move(
                        tmpFile.toPath(),
                        target.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                    true
                }.getOrDefault(false)
            }
            if (!moved) {
                if (!tmpFile.renameTo(target)) {
                    target.writeText(content, StandardCharsets.UTF_8)
                    tmpFile.delete()
                }
            }
        } catch (error: Throwable) {
            runCatching { tmpFile.delete() }
            throw error
        }
    }

    private fun parseSimpleFrontmatter(content: String): Map<String, String> {
        val lines = content.lineSequence().toList()
        if (lines.isEmpty() || lines[0].trim() != "---") return emptyMap()
        val endIndex = lines.drop(1).indexOfFirst { it.trim() == "---" }
        if (endIndex < 0) return emptyMap()

        val result = LinkedHashMap<String, String>()
        for (line in lines.subList(1, endIndex + 1)) {
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val key = line.substring(0, colon).trim().lowercase(Locale.US)
            val rawValue = line.substring(colon + 1).trim()
            val cleaned = rawValue.removeSurrounding("\"").removeSurrounding("'").trim()
            if (key.isNotEmpty() && cleaned.isNotEmpty()) {
                result[key] = cleaned
            }
        }
        return result
    }

    companion object {
        const val DEFAULT_STATE_FILE_NAME: String = "customization-state.json"
        const val WORKSPACE_GEMINI_DIR: String = ".gemini"
        const val SKILLS_DIR_NAME: String = "skills"
        const val RULES_DIR_NAME: String = "rules"
        const val WORKFLOWS_DIR_NAME: String = "workflows"
        const val SKILL_FILE_NAME: String = "SKILL.md"
        private const val STATE_SCHEMA_VERSION: Int = 1

        private val SAFE_SLUG_REGEX = Regex("^[a-z0-9][a-z0-9-]{0,63}$")

        fun buildAssetId(
            scope: CustomizationScope,
            kind: CustomizationKind,
            slug: String,
        ): String = "${scope.name.lowercase(Locale.US)}:${kind.name.lowercase(Locale.US)}:$slug"

        /**
         * Validates and converts a user-supplied asset name into a safe filesystem slug.
         * Explicitly rejects path traversal (`..`), path separators (`/`, `\`), NUL bytes,
         * drive prefixes (`:`), and hidden dot-prefixed names.
         */
        fun toSafeSlug(rawName: String): String {
            val trimmed = rawName.trim()
            if (trimmed.isEmpty()) {
                throw IllegalArgumentException("Customization asset name must not be blank.")
            }
            if (trimmed.contains('\u0000') ||
                trimmed.contains("..") ||
                trimmed.contains('/') ||
                trimmed.contains('\\') ||
                trimmed.contains(':') ||
                trimmed.startsWith('.')
            ) {
                throw SecurityException("Unsafe customization asset name rejected: '$rawName'")
            }

            val sb = StringBuilder(trimmed.length)
            var previousDash = false
            for (ch in trimmed.lowercase(Locale.US)) {
                when {
                    ch in 'a'..'z' || ch in '0'..'9' -> {
                        sb.append(ch)
                        previousDash = false
                    }
                    ch == '-' || ch == '_' || ch == '.' || ch.isWhitespace() -> {
                        if (sb.isNotEmpty() && !previousDash) {
                            sb.append('-')
                            previousDash = true
                        }
                    }
                    else -> {
                        // Ignore punctuation / non-ASCII for ASCII slug portion; handled below if empty.
                    }
                }
            }
            val cleaned = sb.toString().trim('-').take(64).trimEnd('-')
            val candidate = if (cleaned.isNotEmpty()) {
                cleaned
            } else {
                "asset-${shortHashHex(trimmed)}"
            }
            if (!SAFE_SLUG_REGEX.matches(candidate)) {
                throw SecurityException("Derived slug is invalid for customization asset: '$rawName'")
            }
            return candidate
        }

        private fun shortHashHex(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(input.toByteArray(StandardCharsets.UTF_8))
            val sb = StringBuilder(12)
            for (i in 0 until 6) {
                sb.append(String.format(Locale.US, "%02x", digest[i].toInt() and 0xff))
            }
            return sb.toString()
        }

        val BUILTIN_TEMPLATES: List<BuiltinCustomizationTemplate> = listOf(
            BuiltinCustomizationTemplate(
                id = "code-review-skill",
                name = "Code Review & Security Audit",
                kind = CustomizationKind.SKILL,
                description = "Systematic code review checklist covering correctness, security boundaries, concurrency, and test coverage.",
                content = """
                    |---
                    |name: code-review-skill
                    |description: Systematic code review checklist covering correctness, security boundaries, concurrency, and test coverage.
                    |---
                    |
                    |# Code Review & Security Audit
                    |
                    |When reviewing changes or pull requests:
                    |
                    |1. **Correctness & Edge Cases**: Verify nullability, empty inputs, boundary indices, and error propagation.
                    |2. **Security Boundaries**: Check path canonicalization (`..` traversal), URL allowlists, command injection, and secret redaction.
                    |3. **Concurrency & State**: Confirm locks, atomic file writes (`.tmp` + rename), and coroutine cancellation safety.
                    |4. **Tests**: Require targeted unit tests for every new branch and regression case.
                """.trimMargin(),
            ),
            BuiltinCustomizationTemplate(
                id = "android-compose-rule",
                name = "Android Compose & ICU4C Safety Rule",
                kind = CustomizationKind.RULE,
                description = "Enforces Android Jetpack Compose state hoisting, stable LazyColumn keys, and ART ICU4C regex safety.",
                content = """
                    |# Android Compose & ICU4C Safety Rule
                    |
                    |- Keep Compose UI stateless where possible; hoist mutable state into ViewModels or explicit state holders.
                    |- Always assign stable, unique `key` values in `LazyColumn` / `LazyRow` items (never rely on index alone for dynamic lists).
                    |- Never use unescaped `{`, `}`, or `]` outside quantifiers/character classes in `Regex(...)` patterns, and avoid JVM-only flags `(?d)` / `(?U)` so Android ART ICU4C compilation never crashes.
                    |- Keep disk and network I/O strictly off the main thread (`Dispatchers.IO`).
                """.trimMargin(),
            ),
            BuiltinCustomizationTemplate(
                id = "pr-summary-workflow",
                name = "PR Summary & Verification Workflow",
                kind = CustomizationKind.WORKFLOW,
                description = "Structured workflow for summarizing git diffs, highlighting risks, and recording test verification evidence.",
                content = """
                    |# PR Summary & Verification Workflow
                    |
                    |1. Inspect `git status` and `git diff --stat` to list all modified modules and contract surfaces.
                    |2. Summarize behavioral changes in concise bullet points grouped by component.
                    |3. Call out backwards-compatibility guarantees, security boundaries, and rollback considerations.
                    |4. Run the project's unit test suite and attach exact pass/fail counts before finalizing.
                """.trimMargin(),
            ),
            BuiltinCustomizationTemplate(
                id = "tdd-debug-skill",
                name = "TDD Debugging & Root Cause Analysis",
                kind = CustomizationKind.SKILL,
                description = "Reproduce failures with a minimal failing test first, isolate root cause, fix cleanly, and verify zero regressions.",
                content = """
                    |---
                    |name: tdd-debug-skill
                    |description: Reproduce failures with a minimal failing test first, isolate root cause, fix cleanly, and verify zero regressions.
                    |---
                    |
                    |# TDD Debugging & Root Cause Analysis
                    |
                    |1. **Reproduce First**: Write a focused unit test that reliably triggers the bug before editing production code.
                    |2. **Trace Root Cause**: Inspect data flow and invariants instead of patching surface symptoms.
                    |3. **Minimal Fix**: Apply the cleanest change that restores invariants without widening scope.
                    |4. **Regression Verification**: Re-run both the new reproduction test and the full module test suite.
                """.trimMargin(),
            ),
        )
    }
}
