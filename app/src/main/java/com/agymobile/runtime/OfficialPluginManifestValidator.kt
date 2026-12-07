package com.agymobile.runtime

import com.agymobile.contract.MarketPluginEntry
import com.agymobile.contract.PluginCatalogSource
import com.agymobile.contract.PluginManifestSummary
import com.agymobile.contract.SidecarHostGuard
import com.agymobile.contract.SidecarPanelSpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.Locale

/**
 * Validator and manifest scanner for desktop-standard Antigravity 2.0 `plugin.json` and
 * `sidecar.json` definitions, bundled with curated official (`antigravity-plugins-official`)
 * and partner (`partners`) catalog metadata.
 *
 * Security & resilience guarantees:
 * - Tolerates missing optional fields (`skills`, `mcpServers`, `sidecar`, `panels`, `permissions`,
 *   `builtin: schedule`).
 * - Rejects `..` path traversal, NUL bytes, absolute path escapes, and disallowed/malicious
 *   sidecar `entryUrl` values (`javascript:`, `data:`, `content:`, `intent:`, external hosts,
 *   userinfo `@` spoofing) by delegating URL policy checks to [SidecarHostGuard].
 * - Safely scans installed plugin directories via [discoverInstalledSidecarPanels] without
 *   following symlinks or allowing one malformed plugin to break discovery.
 */
class OfficialPluginManifestValidator(
    private val sidecarHostGuard: SidecarHostGuard = DefaultSidecarHostGuard(),
) {

    private val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /**
     * Parsed representation of a standalone `sidecar.json` document.
     */
    data class ValidatedSidecarManifest(
        val pluginId: String,
        val isBuiltinSchedule: Boolean,
        val panels: List<SidecarPanelSpec>,
    )

    /**
     * Parses and validates a desktop `plugin.json` payload into a [PluginManifestSummary].
     *
     * Rejects malformed JSON, unsafe plugin IDs, `..` traversal in declared relative paths
     * (`skills`, `rules`, `workflows`, `hooks`, `sidecar`), and malicious sidecar `entryUrl`s.
     */
    fun validatePluginManifest(
        rawJson: String,
        source: PluginCatalogSource = PluginCatalogSource.COMMUNITY,
        fallbackPluginId: String? = null,
        pluginDir: File? = null,
        allowedStaticRoots: List<String> = emptyList(),
    ): Result<PluginManifestSummary> = runCatching {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) {
            throw IllegalArgumentException("plugin.json must not be blank.")
        }
        val root = json.parseToJsonElement(trimmed) as? JsonObject
            ?: throw IllegalArgumentException("plugin.json root must be a JSON object.")

        val rawPluginId = root.str("id")
            ?: root.str("slug")
            ?: root.str("name")
            ?: fallbackPluginId?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw IllegalArgumentException("plugin.json must declare a non-blank 'id' or 'name'.")
        val pluginId = validateSafePluginId(rawPluginId)

        val displayName = root.str("displayName") ?: root.str("name") ?: pluginId
        val version = root.str("version") ?: "0.0.0"
        val description = parseDescription(root["description"])
        val resolvedSource = parseSourceOverride(root) ?: source

        val skillsCount = parseAndValidateSkillsCount(root["skills"])
        val mcpServersCount = parseAndValidateMcpCount(root["mcpServers"], root["mcp"])
        validateDeclaredPathField(root["rules"], "rules")
        validateDeclaredPathField(root["workflows"], "workflows")
        validateDeclaredPathField(root["hooks"], "hooks")

        val permissions = parsePermissions(root)
        val effectiveStaticRoots = buildEffectiveStaticRoots(pluginDir, allowedStaticRoots)

        var hasSidecar = false
        val collectedPanels = ArrayList<SidecarPanelSpec>()

        val sidecarElement = root["sidecar"]
        if (sidecarElement != null) {
            when (sidecarElement) {
                is JsonPrimitive -> {
                    val boolVal = sidecarElement.booleanOrNull
                    if (boolVal != null) {
                        hasSidecar = boolVal
                    } else {
                        val relPath = sidecarElement.contentOrNull?.trim().orEmpty()
                        if (relPath.isNotEmpty()) {
                            validateSafeRelativePath(relPath, "sidecar")
                            hasSidecar = true
                        }
                    }
                }
                is JsonObject -> {
                    hasSidecar = true
                    val parsedSidecar = parseSidecarObject(
                        obj = sidecarElement,
                        pluginId = pluginId,
                        pluginDir = pluginDir,
                        allowedStaticRoots = effectiveStaticRoots,
                        strict = true,
                    )
                    collectedPanels.addAll(parsedSidecar.panels)
                }
                is JsonArray -> {
                    hasSidecar = sidecarElement.isNotEmpty()
                    collectedPanels.addAll(
                        parsePanelsArray(
                            array = sidecarElement,
                            pluginId = pluginId,
                            pluginDir = pluginDir,
                            allowedStaticRoots = effectiveStaticRoots,
                            strict = true,
                        ),
                    )
                }
            }
        }

        val topLevelPanels = root["panels"] as? JsonArray
        if (topLevelPanels != null) {
            hasSidecar = hasSidecar || topLevelPanels.isNotEmpty()
            collectedPanels.addAll(
                parsePanelsArray(
                    array = topLevelPanels,
                    pluginId = pluginId,
                    pluginDir = pluginDir,
                    allowedStaticRoots = effectiveStaticRoots,
                    strict = true,
                ),
            )
        }

        val uniquePanels = deduplicatePanels(collectedPanels)
        PluginManifestSummary(
            pluginId = pluginId,
            name = displayName,
            version = version,
            description = description,
            source = resolvedSource,
            hasSidecar = hasSidecar || uniquePanels.isNotEmpty(),
            sidecarPanels = uniquePanels,
            skillsCount = skillsCount,
            mcpServersCount = mcpServersCount,
            permissions = permissions,
        )
    }

    /**
     * Parses and validates a desktop `sidecar.json` payload (supporting WebUI `panels`,
     * single-panel `entryUrl` / `entry`, and `builtin: schedule` manifests).
     *
     * When [strict] is `true` (default), any unsafe path (`..`) or disallowed `entryUrl`
     * fails the result with [SecurityException]. When [strict] is `false`, unsafe panels are
     * silently filtered out while safe panels are preserved.
     */
    fun validateSidecarManifest(
        rawJson: String,
        pluginId: String,
        pluginDir: File? = null,
        allowedStaticRoots: List<String> = emptyList(),
        strict: Boolean = true,
    ): Result<ValidatedSidecarManifest> = runCatching {
        val safePluginId = validateSafePluginId(pluginId)
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) {
            throw IllegalArgumentException("sidecar.json must not be blank.")
        }
        val root = json.parseToJsonElement(trimmed) as? JsonObject
            ?: throw IllegalArgumentException("sidecar.json root must be a JSON object.")

        val effectiveStaticRoots = buildEffectiveStaticRoots(pluginDir, allowedStaticRoots)
        parseSidecarObject(
            obj = root,
            pluginId = safePluginId,
            pluginDir = pluginDir,
            allowedStaticRoots = effectiveStaticRoots,
            strict = strict,
        )
    }

    /**
     * Validates an installed plugin directory containing `plugin.json` and optional `sidecar.json`.
     */
    fun validateInstalledPluginDir(
        pluginDir: File,
        source: PluginCatalogSource = PluginCatalogSource.COMMUNITY,
    ): Result<PluginManifestSummary> = runCatching {
        if (!pluginDir.exists() || !pluginDir.isDirectory || Files.isSymbolicLink(pluginDir.toPath())) {
            throw IllegalArgumentException("Invalid plugin directory: '${pluginDir.path}'")
        }
        val manifestFile = File(pluginDir, PLUGIN_MANIFEST_FILE)
        if (!manifestFile.isFile || Files.isSymbolicLink(manifestFile.toPath())) {
            throw IllegalArgumentException("Missing plugin.json in '${pluginDir.name}'.")
        }

        val summary = validatePluginManifest(
            rawJson = manifestFile.readText(StandardCharsets.UTF_8),
            source = source,
            fallbackPluginId = pluginDir.name,
            pluginDir = pluginDir,
        ).getOrThrow()

        val sidecarFile = File(pluginDir, SIDECAR_MANIFEST_FILE)
        if (!sidecarFile.isFile || Files.isSymbolicLink(sidecarFile.toPath())) {
            return@runCatching summary
        }

        val sidecar = validateSidecarManifest(
            rawJson = sidecarFile.readText(StandardCharsets.UTF_8),
            pluginId = summary.pluginId,
            pluginDir = pluginDir,
            strict = true,
        ).getOrThrow()

        summary.copy(
            hasSidecar = true,
            sidecarPanels = deduplicatePanels(summary.sidecarPanels + sidecar.panels),
        )
    }

    /**
     * Automatically scans installed plugin subdirectories under [pluginsRootDir] for `sidecar.json`
     * (and inline `plugin.json` sidecar panels), returning only panels that pass [SidecarHostGuard]
     * verification. Corrupted manifests, symlinks, disabled plugins, and malicious URLs are safely
     * filtered out.
     */
    fun discoverInstalledSidecarPanels(
        pluginsRootDir: File,
        includeDisabled: Boolean = false,
    ): List<SidecarPanelSpec> {
        if (!pluginsRootDir.exists() || !pluginsRootDir.isDirectory || Files.isSymbolicLink(pluginsRootDir.toPath())) {
            return emptyList()
        }
        val rootCanon = runCatching { pluginsRootDir.canonicalFile.path }.getOrNull() ?: return emptyList()
        val rootPrefix = if (rootCanon.endsWith(File.separator)) rootCanon else rootCanon + File.separator

        val discovered = ArrayList<SidecarPanelSpec>()
        val children = pluginsRootDir.listFiles()?.sortedBy { it.name.lowercase(Locale.US) } ?: return emptyList()

        for (pluginDir in children) {
            val dirPath = pluginDir.toPath()
            if (Files.isSymbolicLink(dirPath) || !Files.isDirectory(dirPath, LinkOption.NOFOLLOW_LINKS)) {
                continue
            }
            if (pluginDir.name.startsWith(".")) continue

            val dirCanon = runCatching { pluginDir.canonicalFile.path }.getOrNull() ?: continue
            if (!dirCanon.startsWith(rootPrefix)) continue

            val pluginId = runCatching { validateSafePluginId(pluginDir.name) }.getOrNull() ?: continue
            val manifestFile = File(pluginDir, PLUGIN_MANIFEST_FILE)
            var resolvedPluginId = pluginId

            if (manifestFile.isFile && !Files.isSymbolicLink(manifestFile.toPath())) {
                val manifestObj = runCatching {
                    json.parseToJsonElement(manifestFile.readText(StandardCharsets.UTF_8)) as? JsonObject
                }.getOrNull()
                if (manifestObj != null) {
                    val disabled = (manifestObj["disabled"] as? JsonPrimitive)?.booleanOrNull ?: false
                    if (disabled && !includeDisabled) {
                        continue
                    }
                    val declaredId = manifestObj.str("id") ?: manifestObj.str("name")
                    if (declaredId != null) {
                        resolvedPluginId = runCatching { validateSafePluginId(declaredId) }.getOrDefault(pluginId)
                    }
                    // Extract any safe inline panels from plugin.json in non-strict mode.
                    val inlinePanels = extractSafePanelsFromManifest(manifestObj, resolvedPluginId, pluginDir)
                    discovered.addAll(inlinePanels)
                }
            }

            val sidecarFile = File(pluginDir, SIDECAR_MANIFEST_FILE)
            if (sidecarFile.isFile && !Files.isSymbolicLink(sidecarFile.toPath())) {
                val sidecarResult = runCatching {
                    validateSidecarManifest(
                        rawJson = sidecarFile.readText(StandardCharsets.UTF_8),
                        pluginId = resolvedPluginId,
                        pluginDir = pluginDir,
                        strict = false,
                    ).getOrNull()
                }.getOrNull()
                if (sidecarResult != null) {
                    discovered.addAll(sidecarResult.panels)
                }
            }
        }

        return deduplicatePanels(discovered)
    }

    /**
     * Returns curated official (`antigravity-plugins-official`) and partner (`partners`) plugin
     * manifest summaries ready for dual-source marketplace display alongside community plugins.
     */
    fun officialCuratedCatalog(
        sourceFilter: PluginCatalogSource? = null,
    ): List<PluginManifestSummary> = if (sourceFilter == null) {
        CURATED_OFFICIAL_AND_PARTNER_CATALOG
    } else {
        CURATED_OFFICIAL_AND_PARTNER_CATALOG.filter { it.source == sourceFilter }
    }

    /**
     * Converts the curated official/partner manifest catalog into [MarketPluginEntry] items so
     * existing [AgyMarketCatalogClient] and [DefaultAgyPluginManager] pipelines can merge and
     * search all sources seamlessly.
     */
    fun toMarketPluginEntries(
        sourceFilter: PluginCatalogSource? = null,
    ): List<MarketPluginEntry> = officialCuratedCatalog(sourceFilter).map { summary ->
        val sourceTag = when (summary.source) {
            PluginCatalogSource.OFFICIAL -> "official"
            PluginCatalogSource.PARTNERS -> "partners"
            PluginCatalogSource.COMMUNITY -> "community"
        }
        val badges = buildList {
            if (summary.hasSidecar) add("sidecar-ui")
            if (summary.mcpServersCount > 0) add("mcp-stdio")
            if (!summary.hasSidecar && summary.mcpServersCount == 0 && summary.skillsCount > 0) {
                add("declarative-only")
            }
        }
        val author = when (summary.source) {
            PluginCatalogSource.OFFICIAL -> OFFICIAL_CATALOG_REPO
            PluginCatalogSource.PARTNERS -> PARTNERS_CATALOG_REPO
            PluginCatalogSource.COMMUNITY -> "community"
        }
        MarketPluginEntry(
            id = "${sourceTag}__${summary.pluginId}",
            slug = summary.pluginId,
            scopedName = "@$sourceTag/${summary.pluginId}",
            displayName = summary.name,
            descriptionZh = summary.description,
            descriptionEn = summary.description,
            version = summary.version,
            author = author,
            categories = listOf(sourceTag),
            tags = listOf(sourceTag) + summary.permissions,
            badges = badges,
            parsedBadges = badges.map { AgyMarketConstants.parseBadge(it) },
            rankingScore = if (summary.source == PluginCatalogSource.OFFICIAL) 100.0 else 90.0,
        )
    }

    private fun extractSafePanelsFromManifest(
        manifestObj: JsonObject,
        pluginId: String,
        pluginDir: File,
    ): List<SidecarPanelSpec> {
        val staticRoots = buildEffectiveStaticRoots(pluginDir, emptyList())
        val out = ArrayList<SidecarPanelSpec>()
        when (val sidecar = manifestObj["sidecar"]) {
            is JsonObject -> {
                runCatching {
                    parseSidecarObject(sidecar, pluginId, pluginDir, staticRoots, strict = false)
                }.getOrNull()?.let { out.addAll(it.panels) }
            }
            is JsonArray -> {
                out.addAll(parsePanelsArray(sidecar, pluginId, pluginDir, staticRoots, strict = false))
            }
            else -> Unit
        }
        (manifestObj["panels"] as? JsonArray)?.let { arr ->
            out.addAll(parsePanelsArray(arr, pluginId, pluginDir, staticRoots, strict = false))
        }
        return out
    }

    private fun parseSidecarObject(
        obj: JsonObject,
        pluginId: String,
        pluginDir: File?,
        allowedStaticRoots: List<String>,
        strict: Boolean,
    ): ValidatedSidecarManifest {
        val rawType = obj.str("type").orEmpty()
        val normalizedType = rawType.lowercase(Locale.ROOT).filterNot { it.isWhitespace() }
        val isBuiltinSchedule = normalizedType == "builtin:schedule"

        // Reject unsafe relative paths in optional sidecar metadata fields.
        validateDeclaredPathField(obj["entryPath"], "sidecar.entryPath")
        validateDeclaredPathField(obj["staticRoot"], "sidecar.staticRoot")

        val panels = ArrayList<SidecarPanelSpec>()

        val panelsArray = obj["panels"] as? JsonArray
        if (panelsArray != null) {
            panels.addAll(
                parsePanelsArray(
                    array = panelsArray,
                    pluginId = pluginId,
                    pluginDir = pluginDir,
                    allowedStaticRoots = allowedStaticRoots,
                    strict = strict,
                ),
            )
        }

        // Also support single-panel sidecar.json shape (`entryUrl`, `url`, or `entry` directly at root, or nested under `ui`).
        val singlePanelCandidate = when {
            obj.str("entryUrl") != null || obj.str("url") != null || obj.str("entry") != null -> obj
            obj["ui"] is JsonObject -> obj["ui"] as JsonObject
            else -> null
        }
        if (singlePanelCandidate != null) {
            val parsedSingle = parseSinglePanel(
                obj = singlePanelCandidate,
                pluginId = pluginId,
                index = 0,
                pluginDir = pluginDir,
                allowedStaticRoots = allowedStaticRoots,
                strict = strict,
            )
            if (parsedSingle != null) {
                panels.add(parsedSingle)
            }
        }

        return ValidatedSidecarManifest(
            pluginId = pluginId,
            isBuiltinSchedule = isBuiltinSchedule,
            panels = deduplicatePanels(panels),
        )
    }

    private fun parsePanelsArray(
        array: JsonArray,
        pluginId: String,
        pluginDir: File?,
        allowedStaticRoots: List<String>,
        strict: Boolean,
    ): List<SidecarPanelSpec> {
        val out = ArrayList<SidecarPanelSpec>(array.size)
        array.forEachIndexed { index, element ->
            val obj = element as? JsonObject
            if (obj == null) {
                if (strict) {
                    throw IllegalArgumentException("Sidecar panel #$index for '$pluginId' must be a JSON object.")
                }
                return@forEachIndexed
            }
            val parsed = parseSinglePanel(
                obj = obj,
                pluginId = pluginId,
                index = index,
                pluginDir = pluginDir,
                allowedStaticRoots = allowedStaticRoots,
                strict = strict,
            )
            if (parsed != null) {
                out.add(parsed)
            }
        }
        return out
    }

    private fun parseSinglePanel(
        obj: JsonObject,
        pluginId: String,
        index: Int,
        pluginDir: File?,
        allowedStaticRoots: List<String>,
        strict: Boolean,
    ): SidecarPanelSpec? {
        val rawEntry = obj.str("entryUrl") ?: obj.str("url") ?: obj.str("entry")
        if (rawEntry == null) {
            if (strict) {
                throw IllegalArgumentException("Sidecar panel #$index for '$pluginId' is missing 'entryUrl'.")
            }
            return null
        }

        val resolvedUrl = resolveEntryUrl(rawEntry, pluginDir)
        if (resolvedUrl.isFailure) {
            if (strict) throw resolvedUrl.exceptionOrNull()!!
            return null
        }
        val candidateUrl = resolvedUrl.getOrThrow()

        val rawPanelId = obj.str("id") ?: "$pluginId-panel-$index"
        val panelId = runCatching { validateSafePluginId(rawPanelId) }.getOrElse { error ->
            if (strict) throw error
            return null
        }
        val title = obj.str("title") ?: obj.str("name") ?: panelId
        val requiresBearerToken = obj.bool("requiresBearerToken") ?: true
        val inferredLoopback = candidateUrl.startsWith("http://", ignoreCase = true)
        val isLoopback = obj.bool("isLoopback") ?: inferredLoopback

        val spec = SidecarPanelSpec(
            id = panelId,
            pluginId = pluginId,
            title = title,
            entryUrl = candidateUrl,
            isLoopback = isLoopback,
            requiresBearerToken = requiresBearerToken,
        )

        val decision = sidecarHostGuard.authorize(spec, allowedStaticRoots)
        if (!decision.allowed) {
            if (strict) {
                throw SecurityException(
                    "Unsafe sidecar panel '${spec.id}' in plugin '$pluginId': ${decision.rejectReason}",
                )
            }
            return null
        }

        return spec.copy(entryUrl = decision.sanitizedUrl ?: spec.entryUrl)
    }

    private fun resolveEntryUrl(rawEntry: String, pluginDir: File?): Result<String> = runCatching {
        val trimmed = rawEntry.trim()
        if (trimmed.isEmpty()) {
            throw SecurityException("Sidecar entryUrl must not be blank.")
        }
        if (trimmed.contains('\u0000') || trimmed.contains('\\')) {
            throw SecurityException("Sidecar entryUrl contains illegal characters: '$rawEntry'")
        }

        val hasScheme = trimmed.contains(':') &&
            trimmed.indexOf(':').let { colon ->
                colon > 0 && trimmed.substring(0, colon).all { ch ->
                    ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '+' || ch == '-' || ch == '.'
                }
            }

        if (hasScheme) {
            if (trimmed.contains("..")) {
                throw SecurityException("Path traversal '..' is forbidden in sidecar entryUrl: '$rawEntry'")
            }
            return@runCatching trimmed
        }

        // Relative static asset path (e.g. "ui/index.html")
        val safeRel = validateSafeRelativePath(trimmed, "entryUrl")
        if (pluginDir == null) {
            throw SecurityException(
                "Relative sidecar entry '$safeRel' requires an installed plugin directory context.",
            )
        }
        val target = File(pluginDir, safeRel)
        val rootCanon = pluginDir.canonicalFile.path
        val targetCanon = target.canonicalFile.path
        val prefix = if (rootCanon.endsWith(File.separator)) rootCanon else rootCanon + File.separator
        if (!targetCanon.startsWith(prefix)) {
            throw SecurityException("Relative sidecar entry '$safeRel' escapes plugin directory.")
        }
        target.canonicalFile.toURI().toString()
    }

    private fun parseAndValidateSkillsCount(element: JsonElement?): Int = when (element) {
        null -> 0
        is JsonArray -> {
            element.forEach { item ->
                when (item) {
                    is JsonPrimitive -> item.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                        ?.let { validateSafeRelativePath(it, "skills") }
                    is JsonObject -> item.str("path")
                        ?.let { validateSafeRelativePath(it, "skills[].path") }
                    else -> Unit
                }
            }
            element.size
        }
        is JsonObject -> {
            element.values.forEach { value ->
                when (value) {
                    is JsonPrimitive -> value.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                        ?.let { validateSafeRelativePath(it, "skills") }
                    is JsonObject -> value.str("path")
                        ?.let { validateSafeRelativePath(it, "skills.path") }
                    else -> Unit
                }
            }
            element.size
        }
        is JsonPrimitive -> {
            val path = element.contentOrNull?.trim().orEmpty()
            if (path.isNotEmpty()) {
                validateSafeRelativePath(path, "skills")
                1
            } else {
                0
            }
        }
    }

    private fun parseAndValidateMcpCount(mcpServers: JsonElement?, mcpObj: JsonElement?): Int {
        val target = mcpServers ?: (mcpObj as? JsonObject)?.get("servers") ?: return 0
        return when (target) {
            is JsonObject -> {
                target.values.forEach { cfg ->
                    val obj = cfg as? JsonObject ?: return@forEach
                    obj.str("cwd")?.let { validateSafeRelativePath(it, "mcpServers.cwd") }
                    obj.str("configPath")?.let { validateSafeRelativePath(it, "mcpServers.configPath") }
                }
                target.size
            }
            is JsonArray -> target.size
            is JsonPrimitive -> {
                val path = target.contentOrNull?.trim().orEmpty()
                if (path.isNotEmpty()) {
                    validateSafeRelativePath(path, "mcpServers")
                    1
                } else {
                    0
                }
            }
        }
    }

    private fun validateDeclaredPathField(element: JsonElement?, fieldName: String) {
        when (element) {
            null -> Unit
            is JsonPrimitive -> {
                val path = element.contentOrNull?.trim().orEmpty()
                if (path.isNotEmpty()) {
                    validateSafeRelativePath(path, fieldName)
                }
            }
            is JsonArray -> {
                element.forEach { item ->
                    when (item) {
                        is JsonPrimitive -> item.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                            ?.let { validateSafeRelativePath(it, fieldName) }
                        is JsonObject -> item.str("path")
                            ?.let { validateSafeRelativePath(it, "$fieldName.path") }
                        else -> Unit
                    }
                }
            }
            is JsonObject -> {
                element.str("path")?.let { validateSafeRelativePath(it, "$fieldName.path") }
            }
        }
    }

    private fun parsePermissions(root: JsonObject): List<String> {
        val perms = LinkedHashSet<String>()
        (root["permissions"] as? JsonArray)?.forEach { el ->
            (el as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let { perms.add(it) }
        }
        val capObj = root["capabilities"] as? JsonObject
        (capObj?.get("permissions") as? JsonArray)?.forEach { el ->
            (el as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let { perms.add(it) }
        }
        return perms.toList()
    }

    private fun parseDescription(element: JsonElement?): String = when (element) {
        is JsonPrimitive -> element.contentOrNull?.trim().orEmpty()
        is JsonObject -> (element["zh"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            ?: (element["en"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        else -> ""
    }

    private fun parseSourceOverride(root: JsonObject): PluginCatalogSource? {
        val raw = root.str("catalogSource") ?: root.str("source") ?: return null
        return when (raw.trim().lowercase(Locale.US)) {
            "official", "antigravity-plugins-official" -> PluginCatalogSource.OFFICIAL
            "partners", "partner" -> PluginCatalogSource.PARTNERS
            "community", "agy-market" -> PluginCatalogSource.COMMUNITY
            else -> null
        }
    }

    private fun buildEffectiveStaticRoots(
        pluginDir: File?,
        allowedStaticRoots: List<String>,
    ): List<String> {
        if (pluginDir == null) return allowedStaticRoots
        val canonicalPluginRoot = runCatching { pluginDir.canonicalPath }.getOrNull() ?: return allowedStaticRoots
        return (allowedStaticRoots + canonicalPluginRoot).distinct()
    }

    private fun deduplicatePanels(panels: List<SidecarPanelSpec>): List<SidecarPanelSpec> {
        val seen = LinkedHashMap<String, SidecarPanelSpec>(panels.size)
        for (panel in panels) {
            val key = "${panel.pluginId.lowercase(Locale.US)}:${panel.id.lowercase(Locale.US)}"
            seen[key] = panel
        }
        return seen.values.toList()
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    private fun JsonObject.bool(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.booleanOrNull

    companion object {
        const val PLUGIN_MANIFEST_FILE: String = "plugin.json"
        const val SIDECAR_MANIFEST_FILE: String = "sidecar.json"
        const val OFFICIAL_CATALOG_REPO: String = "antigravity-plugins-official"
        const val PARTNERS_CATALOG_REPO: String = "partners"

        private val SAFE_ID_REGEX = Regex("^[a-zA-Z0-9][a-zA-Z0-9._-]{0,127}$")
        private val WINDOWS_DRIVE_REGEX = Regex("^[A-Za-z]:")

        fun validateSafePluginId(rawId: String): String {
            val trimmed = rawId.trim()
            if (trimmed.isEmpty() ||
                trimmed == "." ||
                trimmed == ".." ||
                trimmed.contains("..") ||
                trimmed.contains('\u0000') ||
                trimmed.contains('/') ||
                trimmed.contains('\\') ||
                !SAFE_ID_REGEX.matches(trimmed)
            ) {
                throw SecurityException("Unsafe plugin or panel identifier rejected: '$rawId'")
            }
            return trimmed
        }

        fun validateSafeRelativePath(rawPath: String, fieldName: String): String {
            val trimmed = rawPath.trim()
            if (trimmed.isEmpty()) {
                throw SecurityException("Empty path in '$fieldName'.")
            }
            if (trimmed.contains('\u0000')) {
                throw SecurityException("NUL byte in '$fieldName' path is forbidden.")
            }
            val normalized = trimmed.replace('\\', '/')
            if (normalized.startsWith("/") || WINDOWS_DRIVE_REGEX.containsMatchIn(normalized)) {
                throw SecurityException("Absolute path '$rawPath' in '$fieldName' is forbidden.")
            }
            val segments = normalized.split('/')
            for (seg in segments) {
                if (seg == "..") {
                    throw SecurityException("Path traversal '..' in '$fieldName' ('$rawPath') is forbidden.")
                }
            }
            return segments.filter { it.isNotEmpty() && it != "." }.joinToString("/")
        }

        /**
         * Built-in cached catalog of official (`antigravity-plugins-official`) and partner
         * (`partners`) Antigravity 2.0 plugins for offline-first dual-source display.
         */
        val CURATED_OFFICIAL_AND_PARTNER_CATALOG: List<PluginManifestSummary> = listOf(
            PluginManifestSummary(
                pluginId = "android-cli",
                name = "Android CLI & Device Hub",
                version = "2.0.0",
                description = "Official Android CLI plugin providing Device Hub mirroring, Jetpack Compose Preview sidecar, and ADB workspace tooling.",
                source = PluginCatalogSource.OFFICIAL,
                hasSidecar = true,
                sidecarPanels = listOf(
                    SidecarPanelSpec(
                        id = "android-device-hub",
                        pluginId = "android-cli",
                        title = "Android Device Hub",
                        entryUrl = "http://127.0.0.1:18421/device-hub",
                        isLoopback = true,
                        requiresBearerToken = true,
                    ),
                    SidecarPanelSpec(
                        id = "compose-preview",
                        pluginId = "android-cli",
                        title = "Compose Preview",
                        entryUrl = "http://127.0.0.1:18422/compose-preview",
                        isLoopback = true,
                        requiresBearerToken = true,
                    ),
                ),
                skillsCount = 3,
                mcpServersCount = 0,
                permissions = listOf("adb", "workspace:read", "sidecar:loopback"),
            ),
            PluginManifestSummary(
                pluginId = "colab",
                name = "Google Colab Cloud Compute",
                version = "2.0.0",
                description = "Official Google Colab MCP runtime connector for remote GPU notebooks, file transfer, and distributed batch jobs.",
                source = PluginCatalogSource.OFFICIAL,
                hasSidecar = false,
                sidecarPanels = emptyList(),
                skillsCount = 1,
                mcpServersCount = 1,
                permissions = listOf("network:https", "mcp:stdio"),
            ),
            PluginManifestSummary(
                pluginId = "gdrive",
                name = "Google Drive Workspace Bridge",
                version = "2.0.0",
                description = "Official Google Drive plugin for browsing, exporting, uploading, and searching Drive files within agent workflows.",
                source = PluginCatalogSource.OFFICIAL,
                hasSidecar = false,
                sidecarPanels = emptyList(),
                skillsCount = 1,
                mcpServersCount = 1,
                permissions = listOf("oauth:google", "network:https"),
            ),
            PluginManifestSummary(
                pluginId = "stitch-design",
                name = "Google Stitch Design & Build",
                version = "2.0.0",
                description = "Official Stitch plugin for extracting DESIGN.md tokens, generating UI screens, and converting designs into frontend code.",
                source = PluginCatalogSource.OFFICIAL,
                hasSidecar = true,
                sidecarPanels = listOf(
                    SidecarPanelSpec(
                        id = "stitch-canvas",
                        pluginId = "stitch-design",
                        title = "Stitch Design Canvas",
                        entryUrl = "http://127.0.0.1:18430/canvas",
                        isLoopback = true,
                        requiresBearerToken = true,
                    ),
                ),
                skillsCount = 6,
                mcpServersCount = 1,
                permissions = listOf("workspace:read", "workspace:write", "mcp:remote", "sidecar:loopback"),
            ),
            PluginManifestSummary(
                pluginId = "context7",
                name = "Context7 Documentation MCP",
                version = "1.4.0",
                description = "Partner plugin providing up-to-date library documentation and API references directly over MCP.",
                source = PluginCatalogSource.PARTNERS,
                hasSidecar = false,
                sidecarPanels = emptyList(),
                skillsCount = 1,
                mcpServersCount = 1,
                permissions = listOf("network:https", "mcp:remote"),
            ),
            PluginManifestSummary(
                pluginId = "cua-driver",
                name = "CUA Native GUI Driver",
                version = "1.2.0",
                description = "Partner accessibility-tree GUI automation driver with verified window snapshots and session replay.",
                source = PluginCatalogSource.PARTNERS,
                hasSidecar = false,
                sidecarPanels = emptyList(),
                skillsCount = 1,
                mcpServersCount = 1,
                permissions = listOf("accessibility", "mcp:stdio"),
            ),
            PluginManifestSummary(
                pluginId = "github-partner",
                name = "GitHub Issues & Actions Partner",
                version = "1.5.0",
                description = "Partner GitHub integration for PR reviews, CI workflow inspection, and repository automation.",
                source = PluginCatalogSource.PARTNERS,
                hasSidecar = false,
                sidecarPanels = emptyList(),
                skillsCount = 2,
                mcpServersCount = 1,
                permissions = listOf("network:https", "mcp:remote"),
            ),
            PluginManifestSummary(
                pluginId = "chuanban-token-analytics",
                name = "Token 统计",
                version = "6.3.5",
                description = "Native read-only Token analytics panel with 12-week activity heatmap, prompt cache hit rate, offline API cost estimates, and dual-pool live quotas.",
                source = PluginCatalogSource.PARTNERS,
                hasSidecar = false,
                sidecarPanels = emptyList(),
                skillsCount = 0,
                mcpServersCount = 0,
                permissions = listOf("workspace:read", "analytics:readonly"),
            ),
        )
    }
}
