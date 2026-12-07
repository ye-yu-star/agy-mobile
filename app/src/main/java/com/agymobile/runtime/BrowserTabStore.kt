package com.agymobile.runtime

import com.agymobile.contract.BrowserBookmarkRecord
import com.agymobile.contract.BrowserStateSnapshot
import com.agymobile.contract.BrowserTabRecord
import com.agymobile.contract.BrowserTabRepository
import com.agymobile.contract.DesktopParityDefaults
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
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.UUID

/**
 * JSON-file implementation of [BrowserTabRepository] persisting multi-tab browser state and
 * bookmarks under `filesDir/agy-browser-tabs.json` using atomic `.tmp` + rename writes.
 *
 * Security & invariants:
 * - Only `http://` and `https://` URLs with a non-blank host are permitted; dangerous schemes
 *   such as `file://`, `javascript:`, `content:`, `data:`, `intent:`, and `blob:` are rejected.
 * - Bare domain inputs (e.g. `example.com/docs`) are normalized with `https://`, loopback hosts
 *   (e.g. `localhost:8080`, `127.0.0.1:8765`) with `http://`, and free-text search queries are
 *   rewritten to `https://www.google.com/search?q=...`.
 * - [BrowserStateSnapshot.tabs] is never empty and [BrowserStateSnapshot.activeTabId] always
 *   references an existing tab.
 * - First launch or corrupted storage degrades safely to 1 default tab
 *   (`https://antigravity.google.com`) and 2 default bookmarks (Antigravity Cloud / GitHub).
 */
class FileBrowserTabRepository(
    private val storageFile: File,
    private val clock: () -> Long = System::currentTimeMillis,
) : BrowserTabRepository {

    private val lock = Any()

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    override fun loadState(): BrowserStateSnapshot = synchronized(lock) {
        loadStateLocked(seedIfMissing = true)
    }

    override fun openTab(url: String, title: String): BrowserStateSnapshot = synchronized(lock) {
        val normalizedUrl = requireAllowedOrNormalizedUrl(url)
        val current = loadStateLocked(seedIfMissing = false)
        val resolvedTitle = title.trim().ifEmpty { deriveTitleFromUrl(normalizedUrl) }
        val created = BrowserTabRecord(
            id = "tab-${UUID.randomUUID()}",
            title = resolvedTitle,
            url = normalizedUrl,
            isPinned = false,
            updatedAtMs = clock(),
        )
        val updated = current.copy(
            tabs = current.tabs + created,
            activeTabId = created.id,
        )
        saveAtomicallyLocked(updated)
        updated
    }

    override fun closeTab(tabId: String): BrowserStateSnapshot = synchronized(lock) {
        val normalizedId = tabId.trim()
        val current = loadStateLocked(seedIfMissing = false)
        if (normalizedId.isEmpty()) return current

        val removedIndex = current.tabs.indexOfFirst { it.id == normalizedId }
        if (removedIndex < 0) return current

        val remaining = current.tabs.filterNot { it.id == normalizedId }
        val updated = if (remaining.isEmpty()) {
            val fallbackTab = createDefaultTab(id = DEFAULT_TAB_ID, nowMs = clock())
            current.copy(
                tabs = listOf(fallbackTab),
                activeTabId = fallbackTab.id,
            )
        } else {
            val nextActiveId = if (current.activeTabId == normalizedId) {
                remaining.getOrNull(removedIndex)?.id ?: remaining.last().id
            } else if (remaining.any { it.id == current.activeTabId }) {
                current.activeTabId
            } else {
                remaining.first().id
            }
            current.copy(
                tabs = remaining,
                activeTabId = nextActiveId,
            )
        }
        saveAtomicallyLocked(updated)
        updated
    }

    override fun selectTab(tabId: String): BrowserStateSnapshot = synchronized(lock) {
        val normalizedId = tabId.trim()
        val current = loadStateLocked(seedIfMissing = false)
        if (normalizedId.isEmpty() || current.tabs.none { it.id == normalizedId }) {
            return current
        }
        if (current.activeTabId == normalizedId) {
            return current
        }
        val updated = current.copy(activeTabId = normalizedId)
        saveAtomicallyLocked(updated)
        updated
    }

    override fun updateTab(tabId: String, url: String, title: String): BrowserStateSnapshot = synchronized(lock) {
        val normalizedUrl = requireAllowedOrNormalizedUrl(url)
        val normalizedId = tabId.trim()
        val current = loadStateLocked(seedIfMissing = false)
        if (normalizedId.isEmpty()) return current

        val index = current.tabs.indexOfFirst { it.id == normalizedId }
        if (index < 0) return current

        val existing = current.tabs[index]
        val trimmedTitle = title.trim()
        val resolvedTitle = when {
            trimmedTitle.isNotEmpty() -> trimmedTitle
            existing.url == normalizedUrl && existing.title.isNotBlank() -> existing.title
            else -> deriveTitleFromUrl(normalizedUrl)
        }
        val replacement = existing.copy(
            title = resolvedTitle,
            url = normalizedUrl,
            updatedAtMs = clock(),
        )
        val updatedTabs = current.tabs.toMutableList().apply { set(index, replacement) }
        val updated = current.copy(tabs = updatedTabs)
        saveAtomicallyLocked(updated)
        updated
    }

    override fun addBookmark(title: String, url: String): BrowserStateSnapshot = synchronized(lock) {
        val normalizedUrl = requireAllowedOrNormalizedUrl(url)
        val current = loadStateLocked(seedIfMissing = false)
        val resolvedTitle = title.trim().ifEmpty { deriveTitleFromUrl(normalizedUrl) }
        val existingIndex = current.bookmarks.indexOfFirst { it.url == normalizedUrl }

        val updatedBookmarks = if (existingIndex >= 0) {
            val existing = current.bookmarks[existingIndex]
            current.bookmarks.toMutableList().apply {
                set(existingIndex, existing.copy(title = resolvedTitle))
            }
        } else {
            current.bookmarks + BrowserBookmarkRecord(
                id = "bm-${UUID.randomUUID()}",
                title = resolvedTitle,
                url = normalizedUrl,
                createdAtMs = clock(),
            )
        }

        val updated = current.copy(bookmarks = updatedBookmarks)
        saveAtomicallyLocked(updated)
        updated
    }

    override fun removeBookmark(bookmarkId: String): BrowserStateSnapshot = synchronized(lock) {
        val normalizedId = bookmarkId.trim()
        val current = loadStateLocked(seedIfMissing = false)
        if (normalizedId.isEmpty()) return current

        val updatedBookmarks = current.bookmarks.filterNot { it.id == normalizedId }
        if (updatedBookmarks.size == current.bookmarks.size) {
            return current
        }
        val updated = current.copy(bookmarks = updatedBookmarks)
        saveAtomicallyLocked(updated)
        updated
    }

    private fun loadStateLocked(seedIfMissing: Boolean): BrowserStateSnapshot {
        if (!storageFile.exists() || !storageFile.isFile) {
            val defaults = defaultSnapshot()
            if (seedIfMissing) {
                runCatching { saveAtomicallyLocked(defaults) }
            }
            return defaults
        }

        val parsed = runCatching {
            val raw = storageFile.readText(StandardCharsets.UTF_8)
            if (raw.isBlank()) return@runCatching null
            val root = json.parseToJsonElement(raw) as? JsonObject ?: return@runCatching null
            decodeSnapshot(root)
        }.getOrNull()

        return parsed ?: defaultSnapshot()
    }

    private fun decodeSnapshot(root: JsonObject): BrowserStateSnapshot? {
        val rawTabs = root["tabs"] as? JsonArray ?: return null
        val seenTabIds = HashSet<String>(rawTabs.size)
        val tabs = rawTabs.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val tab = decodeTab(obj) ?: return@mapNotNull null
            if (seenTabIds.add(tab.id)) tab else null
        }

        val effectiveTabs = if (tabs.isEmpty()) {
            listOf(createDefaultTab(id = DEFAULT_TAB_ID, nowMs = clock()))
        } else {
            tabs
        }

        val rawActiveId = root.stringOrNull("activeTabId")?.trim().orEmpty()
        val activeTabId = if (effectiveTabs.any { it.id == rawActiveId }) {
            rawActiveId
        } else {
            effectiveTabs.first().id
        }

        val rawBookmarks = root["bookmarks"] as? JsonArray
        val bookmarks = if (rawBookmarks == null) {
            defaultBookmarks(clock())
        } else {
            val seenBookmarkIds = HashSet<String>(rawBookmarks.size)
            rawBookmarks.mapNotNull { element ->
                val obj = element as? JsonObject ?: return@mapNotNull null
                val bm = decodeBookmark(obj) ?: return@mapNotNull null
                if (seenBookmarkIds.add(bm.id)) bm else null
            }
        }

        return BrowserStateSnapshot(
            tabs = effectiveTabs,
            activeTabId = activeTabId,
            bookmarks = bookmarks,
        )
    }

    private fun decodeTab(obj: JsonObject): BrowserTabRecord? {
        val id = obj.stringOrNull("id")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val url = obj.stringOrNull("url")?.trim()?.takeIf { isAllowedBrowserUrl(it) } ?: return null
        val title = obj.stringOrNull("title")?.trim().orEmpty().ifEmpty { deriveTitleFromUrl(url) }
        val isPinned = obj.booleanOrNull("isPinned") ?: false
        val updatedAtMs = obj.longOrNull("updatedAtMs") ?: 0L
        return BrowserTabRecord(
            id = id,
            title = title,
            url = url,
            isPinned = isPinned,
            updatedAtMs = updatedAtMs,
        )
    }

    private fun decodeBookmark(obj: JsonObject): BrowserBookmarkRecord? {
        val id = obj.stringOrNull("id")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val url = obj.stringOrNull("url")?.trim()?.takeIf { isAllowedBrowserUrl(it) } ?: return null
        val title = obj.stringOrNull("title")?.trim().orEmpty().ifEmpty { deriveTitleFromUrl(url) }
        val createdAtMs = obj.longOrNull("createdAtMs") ?: 0L
        return BrowserBookmarkRecord(
            id = id,
            title = title,
            url = url,
            createdAtMs = createdAtMs,
        )
    }

    private fun saveAtomicallyLocked(snapshot: BrowserStateSnapshot) {
        val parent = storageFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val payload = buildJsonObject {
            put("version", SCHEMA_VERSION)
            put("activeTabId", snapshot.activeTabId)
            put(
                "tabs",
                buildJsonArray {
                    snapshot.tabs.forEach { tab ->
                        add(
                            buildJsonObject {
                                put("id", tab.id)
                                put("title", tab.title)
                                put("url", tab.url)
                                put("isPinned", tab.isPinned)
                                put("updatedAtMs", tab.updatedAtMs)
                            },
                        )
                    }
                },
            )
            put(
                "bookmarks",
                buildJsonArray {
                    snapshot.bookmarks.forEach { bm ->
                        add(
                            buildJsonObject {
                                put("id", bm.id)
                                put("title", bm.title)
                                put("url", bm.url)
                                put("createdAtMs", bm.createdAtMs)
                            },
                        )
                    }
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

    private fun defaultSnapshot(): BrowserStateSnapshot {
        val now = clock()
        val defaultTab = createDefaultTab(id = DEFAULT_TAB_ID, nowMs = now)
        return BrowserStateSnapshot(
            tabs = listOf(defaultTab),
            activeTabId = defaultTab.id,
            bookmarks = defaultBookmarks(now),
        )
    }

    private fun createDefaultTab(id: String, nowMs: Long): BrowserTabRecord = BrowserTabRecord(
        id = id,
        title = DEFAULT_TAB_TITLE,
        url = DEFAULT_TAB_URL,
        isPinned = false,
        updatedAtMs = nowMs,
    )

    private fun defaultBookmarks(nowMs: Long): List<BrowserBookmarkRecord> = listOf(
        BrowserBookmarkRecord(
            id = DEFAULT_BOOKMARK_ANTIGRAVITY_ID,
            title = DEFAULT_TAB_TITLE,
            url = DEFAULT_TAB_URL,
            createdAtMs = nowMs,
        ),
        BrowserBookmarkRecord(
            id = DEFAULT_BOOKMARK_GITHUB_ID,
            title = "GitHub",
            url = DEFAULT_GITHUB_URL,
            createdAtMs = nowMs,
        ),
    )

    private fun requireAllowedOrNormalizedUrl(raw: String): String {
        val normalized = normalizeBrowserUrl(raw)
        require(normalized != null) {
            "Rejected unsafe or invalid browser URL (only http:// and https:// are permitted): '$raw'"
        }
        return normalized
    }

    private fun JsonObject.stringOrNull(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.booleanOrNull(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.booleanOrNull

    private fun JsonObject.longOrNull(key: String): Long? =
        (this[key] as? JsonPrimitive)?.longOrNull

    companion object {
        const val DEFAULT_FILE_NAME: String = "agy-browser-tabs.json"
        const val DEFAULT_TAB_ID: String = "tab-antigravity-cloud"
        const val DEFAULT_TAB_TITLE: String = "Antigravity Cloud"
        const val DEFAULT_TAB_URL: String = DesktopParityDefaults.OFFICIAL_REMOTE_AGENT_URL
        const val DEFAULT_BOOKMARK_ANTIGRAVITY_ID: String = "bm-antigravity-cloud"
        const val DEFAULT_BOOKMARK_GITHUB_ID: String = "bm-github"
        const val DEFAULT_GITHUB_URL: String = "https://github.com"

        private const val SCHEMA_VERSION: Int = 1
        private const val GOOGLE_SEARCH_PREFIX: String = "https://www.google.com/search?q="

        /**
         * Strict allowlist validation for already-formed URLs: permits only `http://` and `https://`
         * with a valid non-empty host and no control characters or whitespace in authority.
         */
        fun isAllowedBrowserUrl(url: String?): Boolean {
            val trimmed = url?.trim().orEmpty()
            if (trimmed.isEmpty()) return false
            if (containsControlChars(trimmed)) return false

            val lower = trimmed.lowercase(Locale.ROOT)
            val rest = when {
                lower.startsWith("https://") -> trimmed.substring("https://".length)
                lower.startsWith("http://") -> trimmed.substring("http://".length)
                else -> return false
            }
            if (rest.isEmpty()) return false

            val authority = rest.substringBefore('/').substringBefore('?').substringBefore('#')
            if (authority.isBlank() || authority.any { it.isWhitespace() }) return false
            val hostPort = authority.substringAfterLast('@')
            if (hostPort.isBlank()) return false

            val host = if (hostPort.startsWith("[")) {
                // Bracketed IPv6 literal e.g. [::1]:8080
                val closeIdx = hostPort.indexOf(']')
                if (closeIdx <= 1) return false
                hostPort.substring(1, closeIdx)
            } else {
                val colonIdx = hostPort.indexOf(':')
                if (colonIdx >= 0) {
                    val portStr = hostPort.substring(colonIdx + 1)
                    val port = portStr.toIntOrNull() ?: return false
                    if (port !in 1..65535) return false
                    hostPort.substring(0, colonIdx)
                } else {
                    hostPort
                }
            }
            return host.isNotBlank() && !host.startsWith(".") && !host.endsWith(".")
        }

        /**
         * Normalizes user omnibox input into a safe `http://` or `https://` URL:
         * - Explicit `http://` / `https://` URLs are validated and scheme-lowercased.
         * - Any other explicit scheme (`file://`, `javascript:`, `content:`, `data:`, `intent:`,
         *   `blob:`, `vbscript:`, `ftp:`, `about:`, `mailto:`, etc.) returns `null` (blocked).
         * - Bare domains (`example.com`, `github.com/org/repo`) receive `https://`.
         * - Localhost / loopback (`localhost:8080`, `127.0.0.1:8765`) receive `http://`.
         * - Plain keywords / search phrases convert to `https://www.google.com/search?q=...`.
         */
        fun normalizeBrowserUrl(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || containsControlChars(trimmed)) return null

            val lower = trimmed.lowercase(Locale.ROOT)

            // 1. Explicit http:// or https://
            if (lower.startsWith("https://")) {
                val candidate = "https://" + trimmed.substring("https://".length)
                return candidate.takeIf { isAllowedBrowserUrl(it) }
            }
            if (lower.startsWith("http://")) {
                val candidate = "http://" + trimmed.substring("http://".length)
                return candidate.takeIf { isAllowedBrowserUrl(it) }
            }

            // 2. Any other `scheme://` is strictly forbidden (file://, content://, intent://, ftp://, ...)
            val schemeSepIdx = trimmed.indexOf("://")
            if (schemeSepIdx >= 0) {
                return null
            }

            // 3. Check for `prefix:rest` before any '/', '?', '#', or whitespace
            val firstDelimiterIdx = findFirstIndexOf(trimmed, charArrayOf('/', '?', '#', ' ', '\t'))
            val colonIdx = trimmed.indexOf(':')
            if (colonIdx >= 0 && (firstDelimiterIdx < 0 || colonIdx < firstDelimiterIdx)) {
                val prefix = trimmed.substring(0, colonIdx)
                val afterColon = trimmed.substring(colonIdx + 1)

                // Check if this is `host:port[/...]` (no whitespace anywhere)
                if (!trimmed.any { it.isWhitespace() } && isHostPortPrefix(prefix, afterColon)) {
                    val scheme = if (isLoopbackHost(prefix)) "http" else "https"
                    val candidate = "$scheme://$trimmed"
                    return candidate.takeIf { isAllowedBrowserUrl(it) }
                }

                // Otherwise, if prefix looks like a URI scheme (e.g. javascript:, data:, file:, about:, content:),
                // block it strictly!
                if (isValidSchemeToken(prefix)) {
                    return null
                }
            }

            // 4. Bare domain or loopback host (no whitespace)
            if (!trimmed.any { it.isWhitespace() }) {
                val hostPart = trimmed.substringBefore('/').substringBefore('?').substringBefore('#')
                if (isLoopbackHost(hostPart)) {
                    val candidate = "http://$trimmed"
                    return candidate.takeIf { isAllowedBrowserUrl(it) }
                }
                if (isLikelyDomainHost(hostPart)) {
                    val candidate = "https://$trimmed"
                    return candidate.takeIf { isAllowedBrowserUrl(it) }
                }
            }

            // 5. Fallback: treat as search query
            val encodedQuery = URLEncoder.encode(trimmed, StandardCharsets.UTF_8.name())
            return "$GOOGLE_SEARCH_PREFIX$encodedQuery"
        }

        internal fun deriveTitleFromUrl(url: String): String {
            val withoutScheme = url.substringAfter("://", url)
            val authority = withoutScheme.substringBefore('/').substringBefore('?').substringBefore('#')
            val host = authority.substringAfterLast('@').substringBefore(':')
            return host.ifBlank { url }
        }

        private fun containsControlChars(value: String): Boolean =
            value.any { ch -> ch.code < 0x20 || ch.code == 0x7F }

        private fun findFirstIndexOf(value: String, targets: CharArray): Int {
            for (i in value.indices) {
                if (value[i] in targets) return i
            }
            return -1
        }

        private fun isValidSchemeToken(token: String): Boolean {
            if (token.isEmpty() || !token[0].isLetter()) return false
            return token.all { it.isLetterOrDigit() || it == '+' || it == '-' || it == '.' }
        }

        private fun isHostPortPrefix(host: String, afterColon: String): Boolean {
            if (!isLoopbackHost(host) && !isLikelyDomainHost(host)) return false
            val portStr = afterColon.substringBefore('/').substringBefore('?').substringBefore('#')
            if (portStr.isEmpty() || !portStr.all { it.isDigit() }) return false
            val port = portStr.toIntOrNull() ?: return false
            return port in 1..65535
        }

        private fun isLoopbackHost(host: String): Boolean {
            if (host.equals("localhost", ignoreCase = true)) return true
            if (host == "127.0.0.1") return true
            return isIpv4Address(host)
        }

        private fun isIpv4Address(host: String): Boolean {
            val parts = host.split('.')
            if (parts.size != 4) return false
            return parts.all { part ->
                part.isNotEmpty() && part.length <= 3 && part.all { it.isDigit() } &&
                    (part.toIntOrNull() ?: -1) in 0..255
            }
        }

        private fun isLikelyDomainHost(host: String): Boolean {
            if (host.isEmpty() || !host.contains('.') || host.startsWith('.') || host.endsWith('.')) {
                return false
            }
            if (host.contains("..")) return false
            val labels = host.split('.')
            if (labels.size < 2) return false
            val allLabelsValid = labels.all { label ->
                label.isNotEmpty() &&
                    !label.startsWith('-') &&
                    !label.endsWith('-') &&
                    label.all { ch -> ch.isLetterOrDigit() || ch == '-' }
            }
            if (!allLabelsValid) return false
            val tld = labels.last()
            return tld.length >= 2 && tld.all { it.isLetter() }
        }
    }
}
