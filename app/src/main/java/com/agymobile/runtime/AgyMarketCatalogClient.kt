package com.agymobile.runtime

import com.agymobile.contract.AgyMarketService
import com.agymobile.contract.AgyPluginInfo
import com.agymobile.contract.MarketCapabilityBadge
import com.agymobile.contract.MarketCatalogSource
import com.agymobile.contract.MarketCatalogState
import com.agymobile.contract.MarketPluginEntry
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.net.URL
import java.nio.charset.StandardCharsets
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.zip.GZIPInputStream

/**
 * Thrown when a downloaded plugin archive fails SHA-256 integrity verification, attempts Zip-Slip
 * traversal, contains forbidden symlinks/hardlinks, or violates archive size limits.
 */
class MarketSecurityException(message: String, cause: Throwable? = null) : SecurityException(message, cause)

/**
 * Constants and capability badge metadata aligned with `azwosile/agy-market` (`constants.mjs`).
 */
object AgyMarketConstants {
    const val PRIMARY_CATALOG_INDEX_URL: String =
        "https://azwosile.github.io/agy-market-catalog/index.json"
    const val FALLBACK_CATALOG_INDEX_URL: String =
        "https://raw.githubusercontent.com/azwosile/agy-market-catalog/gh-pages/index.json"
    const val CACHE_FILE_NAME: String = "agy-market-cache.json"
    const val DEFAULT_MAX_UNCOMPRESSED_TAR_BYTES: Long = 64L * 1024L * 1024L

    private data class BadgeSpec(
        val id: String,
        val tone: String,
        val zh: String,
        val en: String,
        val descZh: String,
        val descEn: String,
        val privileged: Boolean,
    )

    private val BADGE_SPECS: Map<String, BadgeSpec> = listOf(
        BadgeSpec(
            id = "declarative-only",
            tone = "green",
            zh = "纯声明式技能",
            en = "Declarative Skill",
            descZh = "仅包含声明式 SKILL.md 或 Subagent，无后台常驻进程或钩子。",
            descEn = "Pure declarative skills/subagents with zero background processes or hooks.",
            privileged = false,
        ),
        BadgeSpec(
            id = "global-rules",
            tone = "blue",
            zh = "常驻规则 (~{tokens} tok)",
            en = "Global Rules (~{tokens} tok)",
            descZh = "包含启用期间常驻注入上下文的 rules/*.md 规则文件。",
            descEn = "Includes rules/*.md active in prompt context while enabled.",
            privileged = true,
        ),
        BadgeSpec(
            id = "sidecar-ui",
            tone = "purple",
            zh = "Sidebar 侧边栏",
            en = "Sidebar Panel",
            descZh = "在右侧 Sidebar 辅助栏提供可视化交互界面。",
            descEn = "Provides a visual interactive panel in the right Sidebar.",
            privileged = true,
        ),
        BadgeSpec(
            id = "mcp-stdio",
            tone = "amber",
            zh = "本地 MCP 进程",
            en = "Local MCP Process",
            descZh = "通过 mcp_config.json 启动本地 Stdio 工具服务进程。",
            descEn = "Spawns a local stdio MCP server process defined in mcp_config.json.",
            privileged = true,
        ),
        BadgeSpec(
            id = "mcp-remote",
            tone = "cyan",
            zh = "远程 MCP 服务",
            en = "Remote MCP Service",
            descZh = "连接外部 HTTPS MCP 服务端点。",
            descEn = "Connects to an external HTTPS MCP server endpoint.",
            privileged = true,
        ),
        BadgeSpec(
            id = "lifecycle-hooks",
            tone = "orange",
            zh = "生命周期钩子 (Hooks)",
            en = "Lifecycle Hooks",
            descZh = "注册了 hooks.json 会话或工具生命周期拦截脚本。",
            descEn = "Registers lifecycle event hooks via hooks.json.",
            privileged = true,
        ),
        BadgeSpec(
            id = "host-enhancement",
            tone = "subtle",
            zh = "宿主界面增强",
            en = "Host UI Enhancement",
            descZh = "使用本地 CDP 调试桥或工作台界面增强机制。",
            descEn = "Uses local CDP bridge or workbench UI enhancements.",
            privileged = true,
        ),
    ).associateBy { it.id }

    fun parseBadge(badgeId: String, rulesEstimatedTokens: Int = 0): MarketCapabilityBadge {
        val cleanId = badgeId.trim()
        val spec = BADGE_SPECS[cleanId]
        if (spec == null) {
            return MarketCapabilityBadge(
                id = cleanId,
                labelZh = cleanId,
                labelEn = cleanId,
                tone = "neutral",
                isPrivileged = false,
            )
        }
        val tokenStr = rulesEstimatedTokens.coerceAtLeast(0).toString()
        return MarketCapabilityBadge(
            id = spec.id,
            labelZh = spec.zh.replace("{tokens}", tokenStr),
            labelEn = spec.en.replace("{tokens}", tokenStr),
            descriptionZh = spec.descZh,
            descriptionEn = spec.descEn,
            tone = spec.tone,
            isPrivileged = spec.privileged,
        )
    }
}

/**
 * Resolves `HTTP_PROXY` / `HTTPS_PROXY` / `socks5://` strings into a `java.net.Proxy`.
 */
object MarketProxyResolver {
    fun resolve(
        explicitProxyUrl: String?,
        envOverrides: Map<String, String> = emptyMap(),
    ): Proxy {
        val raw = listOf(
            explicitProxyUrl,
            envOverrides["HTTPS_PROXY"],
            envOverrides["HTTP_PROXY"],
            envOverrides["https_proxy"],
            envOverrides["http_proxy"],
        ).firstOrNull { !it.isNullOrBlank() }?.trim() ?: return Proxy.NO_PROXY

        return runCatching {
            val uri = URI(raw)
            val scheme = uri.scheme?.lowercase(Locale.US) ?: return@runCatching Proxy.NO_PROXY
            val host = uri.host?.takeIf { it.isNotBlank() } ?: return@runCatching Proxy.NO_PROXY
            val defaultPort = when (scheme) {
                "http" -> 80
                "https" -> 443
                "socks5", "socks5h", "socks" -> 1080
                else -> return@runCatching Proxy.NO_PROXY
            }
            val port = if (uri.port in 1..65_535) uri.port else defaultPort
            val type = when (scheme) {
                "http", "https" -> Proxy.Type.HTTP
                "socks5", "socks5h", "socks" -> Proxy.Type.SOCKS
                else -> return@runCatching Proxy.NO_PROXY
            }
            Proxy(type, InetSocketAddress.createUnresolved(host, port))
        }.getOrDefault(Proxy.NO_PROXY)
    }
}

data class MarketHttpResponse(
    val statusCode: Int,
    val bodyBytes: ByteArray,
    val headers: Map<String, String> = emptyMap(),
) {
    val isSuccessful: Boolean
        get() = statusCode in 200..299

    fun bodyText(): String = String(bodyBytes, StandardCharsets.UTF_8)
}

fun interface MarketHttpClient {
    fun get(url: String, proxy: Proxy, headers: Map<String, String>): MarketHttpResponse
}

/**
 * Zero-dependency `HttpURLConnection` transport with `java.net.Proxy` passthrough and manual
 * cross-scheme redirect following (e.g. GitHub Release tarball redirects).
 */
class UrlConnectionMarketHttpClient(
    private val connectTimeoutMs: Int = 8_000,
    private val readTimeoutMs: Int = 20_000,
    private val maxRedirects: Int = 5,
) : MarketHttpClient {

    override fun get(url: String, proxy: Proxy, headers: Map<String, String>): MarketHttpResponse {
        var currentUrl = url
        repeat(maxRedirects + 1) {
            val conn = (URL(currentUrl).openConnection(proxy) as HttpURLConnection)
            try {
                conn.requestMethod = "GET"
                conn.instanceFollowRedirects = false
                conn.connectTimeout = connectTimeoutMs
                conn.readTimeout = readTimeoutMs
                conn.setRequestProperty("User-Agent", "agy-mobile/2.0")
                headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }

                val code = conn.responseCode
                if (code in setOf(301, 302, 303, 307, 308)) {
                    val location = conn.getHeaderField("Location")
                        ?: throw IOException("HTTP $code redirect without Location header from $currentUrl")
                    currentUrl = URI(currentUrl).resolve(location).toString()
                    return@repeat
                }

                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
                val respHeaders = LinkedHashMap<String, String>()
                conn.headerFields?.forEach { (k, values) ->
                    if (!k.isNullOrBlank() && !values.isNullOrEmpty()) {
                        respHeaders[k] = values.joinToString(", ")
                    }
                }
                return MarketHttpResponse(statusCode = code, bodyBytes = bytes, headers = respHeaders)
            } finally {
                conn.disconnect()
            }
        }
        throw IOException("Too many redirects while fetching $url")
    }
}

/**
 * Parser for the real `azwosile/agy-market-catalog/index.json` catalog format.
 */
object AgyMarketCatalogParser {

    private val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    data class ParsedCatalog(
        val catalogVersion: String?,
        val generatedAt: String?,
        val plugins: List<MarketPluginEntry>,
        val categories: List<String>,
    )

    fun parse(rawJson: String): ParsedCatalog {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) {
            throw IOException("Empty agy-market catalog payload.")
        }
        val root = json.parseToJsonElement(trimmed) as? JsonObject
            ?: throw IOException("Expected root JSON object for agy-market catalog.")
        val pluginsArray = root["plugins"] as? JsonArray
            ?: throw IOException("Catalog JSON is missing 'plugins' array.")

        val entries = pluginsArray.mapNotNull { parseEntry(it) }
            .sortedWith(
                compareByDescending<MarketPluginEntry> { it.rankingScore }
                    .thenByDescending { it.stars }
                    .thenBy { it.displayName.lowercase(Locale.US) },
            )
        val categories = entries
            .flatMap { it.categories }
            .distinct()
            .sorted()

        return ParsedCatalog(
            catalogVersion = root.str("catalogVersion"),
            generatedAt = root.str("generatedAt"),
            plugins = entries,
            categories = categories,
        )
    }

    private fun parseEntry(element: JsonElement): MarketPluginEntry? {
        val obj = element as? JsonObject ?: return null
        val id = obj.str("id") ?: return null
        val rawSlug = obj.str("canonicalName")
            ?: obj.str("slug")
            ?: obj.str("name")
            ?: return null
        val safeSlug = runCatching { LocalPluginManifestStore.validateSafeSlug(rawSlug) }.getOrNull()
            ?: return null

        val version = obj.str("version") ?: "0.0.0"
        val displayName = obj.str("displayName") ?: safeSlug

        val (descZh, descEn) = when (val desc = obj["description"]) {
            is JsonObject -> (desc.str("zh").orEmpty()) to (desc.str("en").orEmpty())
            is JsonPrimitive -> {
                val text = desc.contentOrNull.orEmpty()
                text to text
            }
            else -> "" to ""
        }

        val repoObj = obj["repository"] as? JsonObject
        val repoUrl = repoObj?.str("url") ?: obj.str("repositoryUrl").orEmpty()
        val stars = repoObj?.int("stars") ?: obj.int("stars") ?: 0
        val pluginRoot = repoObj?.str("pluginRoot") ?: "."
        val author = obj.str("author")
            ?: extractOwnerFromRepoUrl(repoUrl)
            ?: id.substringBefore("__", missingDelimiterValue = "")

        val distObj = obj["distribution"] as? JsonObject
        val tarballUrl = distObj?.str("tarballUrl") ?: obj.str("tarballUrl").orEmpty()
        val sha256 = distObj?.str("sha256") ?: obj.str("sha256")
        val sizeBytes = distObj?.long("sizeBytes") ?: obj.long("sizeBytes") ?: 0L

        val mediaObj = obj["media"] as? JsonObject
        val iconUrl = mediaObj?.str("iconUrl") ?: obj.str("iconUrl")

        val taxObj = obj["taxonomy"] as? JsonObject
        val categories = taxObj?.strList("categories") ?: obj.strList("categories")
        val tags = taxObj?.strList("tags") ?: obj.strList("tags")
        val platforms = taxObj?.strList("platforms") ?: obj.strList("platforms")

        val capObj = obj["capabilities"] as? JsonObject
        val badgeIds = capObj?.strList("badges") ?: obj.strList("badges")
        val rulesTokens = capObj?.int("rulesEstimatedTokens") ?: 0
        val parsedBadges = badgeIds.map { AgyMarketConstants.parseBadge(it, rulesTokens) }

        val rankingObj = obj["ranking"] as? JsonObject
        val rankingScore = rankingObj?.double("score") ?: obj.double("score") ?: 0.0

        return MarketPluginEntry(
            id = id,
            slug = safeSlug,
            scopedName = obj.str("scopedName"),
            displayName = displayName,
            descriptionZh = descZh,
            descriptionEn = descEn,
            version = version,
            author = author,
            repositoryUrl = repoUrl,
            pluginRoot = pluginRoot,
            tarballUrl = tarballUrl,
            sha256 = sha256,
            sizeBytes = sizeBytes,
            iconUrl = iconUrl,
            categories = categories,
            tags = tags,
            platforms = platforms,
            badges = badgeIds,
            parsedBadges = parsedBadges,
            rulesEstimatedTokens = rulesTokens,
            stars = stars,
            rankingScore = rankingScore,
            updatedAt = obj.str("updatedAt"),
            status = obj.str("status"),
        )
    }

    private fun extractOwnerFromRepoUrl(repoUrl: String): String? {
        val match = Regex("""^https?://github\.com/([^/\s]+)/[^/\s]+""", RegexOption.IGNORE_CASE)
            .find(repoUrl.trim())
        return match?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    private fun JsonObject.int(key: String): Int? =
        (this[key] as? JsonPrimitive)?.intOrNull

    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.longOrNull

    private fun JsonObject.double(key: String): Double? =
        (this[key] as? JsonPrimitive)?.doubleOrNull

    private fun JsonObject.strList(key: String): List<String> {
        val arr = this[key] as? JsonArray ?: return emptyList()
        return arr.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
    }
}

/**
 * Pure-JVM POSIX ustar / PAX / GNU-LongName `.tar.gz` extractor with mandatory SHA-256 verification
 * and strict Zip-Slip (`..`, absolute paths, NUL bytes) and symlink/hardlink rejection.
 */
object TarGzPluginExtractor {

    private val SHA256_HEX_REGEX = Regex("^[0-9a-fA-F]{64}$")
    private val WINDOWS_DRIVE_PREFIX = Regex("^[A-Za-z]:")

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            sb.append(String.format(Locale.US, "%02x", b.toInt() and 0xff))
        }
        return sb.toString()
    }

    fun verifySha256(bytes: ByteArray, expectedHex: String) {
        val normalizedExpected = expectedHex.trim().lowercase(Locale.US)
        if (!SHA256_HEX_REGEX.matches(normalizedExpected)) {
            throw MarketSecurityException("ERR_SHA256_INVALID: Expected SHA-256 must be 64 hex chars, got '$expectedHex'.")
        }
        val actual = sha256Hex(bytes)
        if (actual != normalizedExpected) {
            throw MarketSecurityException(
                "ERR_SHA256_MISMATCH: Archive SHA-256 mismatch (expected=$normalizedExpected, actual=$actual).",
            )
        }
    }

    fun validateSafeRelPath(rawPath: String): String {
        if (rawPath.isEmpty()) {
            throw MarketSecurityException("ERR_TAR_UNSAFE_PATH: Empty archive path.")
        }
        if (rawPath.contains('\u0000')) {
            throw MarketSecurityException("ERR_TAR_UNSAFE_PATH: NUL byte in archive path.")
        }
        val normalized = rawPath.replace('\\', '/')
        if (normalized.startsWith("/") || WINDOWS_DRIVE_PREFIX.containsMatchIn(normalized)) {
            throw MarketSecurityException("ERR_TAR_UNSAFE_PATH: Absolute archive path '$rawPath' prohibited.")
        }
        val clean = ArrayList<String>()
        for (segment in normalized.split('/')) {
            if (segment.isEmpty() || segment == ".") continue
            if (segment == "..") {
                throw MarketSecurityException("ERR_TAR_PATH_TRAVERSAL: Parent traversal '..' prohibited ('$rawPath').")
            }
            clean.add(segment)
        }
        return clean.joinToString("/")
    }

    /**
     * Verifies optional [expectedSha256], unpacks [tarGzBytes] in memory with strict Zip-Slip and
     * symlink/hardlink checks, and atomically installs extracted files into [destinationDir].
     */
    fun extractToDirectory(
        tarGzBytes: ByteArray,
        destinationDir: File,
        expectedSha256: String? = null,
        pluginRoot: String = ".",
        maxUncompressedBytes: Long = AgyMarketConstants.DEFAULT_MAX_UNCOMPRESSED_TAR_BYTES,
    ): List<String> {
        if (tarGzBytes.isEmpty()) {
            throw MarketSecurityException("ERR_TAR_EMPTY: Archive bytes are empty.")
        }
        if (!expectedSha256.isNullOrBlank()) {
            verifySha256(tarGzBytes, expectedSha256)
        }

        val tarBytes = gunzipBounded(tarGzBytes, maxUncompressedBytes)
        val rawFiles = parseTarEntries(tarBytes)

        val unwrappedFiles = unwrapSingleTopDirectory(rawFiles)
        val scopedFiles = scopeToPluginRoot(unwrappedFiles, pluginRoot)
        if (scopedFiles.isEmpty()) {
            throw MarketSecurityException("ERR_TAR_EMPTY: Archive contains no extractable regular files.")
        }

        val parentDir = destinationDir.parentFile
            ?: throw IOException("Destination directory has no parent: '${destinationDir.absolutePath}'")
        if (!parentDir.exists() && !parentDir.mkdirs() && !parentDir.exists()) {
            throw IOException("Unable to create plugins directory: '${parentDir.absolutePath}'")
        }

        val stagingDir = File(parentDir, ".staging-${destinationDir.name}-${UUID.randomUUID().toString().take(8)}")
        if (!stagingDir.mkdirs()) {
            throw IOException("Unable to create staging directory: '${stagingDir.absolutePath}'")
        }

        val writtenRelativePaths = ArrayList<String>(scopedFiles.size)
        try {
            val stagingCanonPrefix = stagingDir.canonicalFile.path + File.separator
            for ((relPath, content) in scopedFiles) {
                val safeRel = validateSafeRelPath(relPath)
                if (safeRel.isEmpty()) continue
                val targetFile = File(stagingDir, safeRel)
                val targetCanon = targetFile.canonicalFile.path
                if (!targetCanon.startsWith(stagingCanonPrefix)) {
                    throw MarketSecurityException("ERR_TAR_PATH_TRAVERSAL: Destination '$safeRel' escapes staging root.")
                }
                val fileParent = targetFile.parentFile
                if (fileParent != null && !fileParent.exists() && !fileParent.mkdirs() && !fileParent.exists()) {
                    throw IOException("Failed to create directory '${fileParent.absolutePath}'")
                }
                Files.write(targetFile.toPath(), content)
                writtenRelativePaths.add(safeRel)
            }

            // Replace existing destination directory cleanly.
            if (destinationDir.exists()) {
                deleteDirectoryNoFollow(destinationDir.toPath())
            }
            try {
                Files.move(
                    stagingDir.toPath(),
                    destinationDir.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: IOException) {
                Files.move(
                    stagingDir.toPath(),
                    destinationDir.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
            return writtenRelativePaths
        } catch (error: Throwable) {
            runCatching { deleteDirectoryNoFollow(stagingDir.toPath()) }
            throw error
        }
    }

    private fun gunzipBounded(compressed: ByteArray, maxUncompressedBytes: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0L
        try {
            GZIPInputStream(ByteArrayInputStream(compressed)).use { gzip ->
                while (true) {
                    val read = gzip.read(buffer)
                    if (read == -1) break
                    total += read
                    if (maxUncompressedBytes > 0 && total > maxUncompressedBytes) {
                        throw MarketSecurityException(
                            "ERR_TAR_SIZE_LIMIT: Uncompressed archive exceeds $maxUncompressedBytes bytes.",
                        )
                    }
                    out.write(buffer, 0, read)
                }
            }
        } catch (sec: MarketSecurityException) {
            throw sec
        } catch (error: Throwable) {
            throw MarketSecurityException("ERR_TAR_GUNZIP: Failed to decompress .tar.gz: ${error.message}", error)
        }
        return out.toByteArray()
    }

    private fun parseTarEntries(tarBytes: ByteArray): LinkedHashMap<String, ByteArray> {
        val files = LinkedHashMap<String, ByteArray>()
        var offset = 0
        var nextPax = emptyMap<String, String>()
        var globalPax = emptyMap<String, String>()
        var nextLongName: String? = null

        while (offset + 512 <= tarBytes.size) {
            var allZero = true
            for (i in 0 until 512) {
                if (tarBytes[offset + i].toInt() != 0) {
                    allZero = false
                    break
                }
            }
            val headerStart = offset
            offset += 512
            if (allZero) continue

            val namePart = readNullTerminatedUtf8(tarBytes, headerStart, 100)
            val prefixPart = readNullTerminatedUtf8(tarBytes, headerStart + 345, 155)
            val rawTypeByte = tarBytes[headerStart + 156].toInt() and 0xff
            val typeFlag = if (rawTypeByte == 0) '0' else rawTypeByte.toChar()

            val sizeLong = parseEntrySize(tarBytes, headerStart, nextPax["size"])
            if (sizeLong < 0 || sizeLong > Int.MAX_VALUE || offset + sizeLong > tarBytes.size) {
                throw MarketSecurityException("ERR_TAR_TRUNCATED: Archive truncated or invalid entry size ($sizeLong).")
            }
            val size = sizeLong.toInt()
            val payload = tarBytes.copyOfRange(offset, offset + size)
            val paddedBlocks = ((sizeLong + 511L) / 512L) * 512L
            offset += paddedBlocks.toInt()

            when (typeFlag) {
                'x' -> {
                    nextPax = parsePaxRecords(payload)
                    continue
                }
                'g' -> {
                    globalPax = globalPax + parsePaxRecords(payload)
                    continue
                }
                'L' -> {
                    nextLongName = readNullTerminatedUtf8(payload, 0, payload.size)
                    continue
                }
                'K' -> {
                    // GNU LongLink target; consumed if a link follows (which will be rejected below).
                    continue
                }
            }

            val mergedPax = globalPax + nextPax
            nextPax = emptyMap()
            val entryName = nextLongName
                ?: mergedPax["path"]
                ?: if (prefixPart.isNotEmpty()) "$prefixPart/$namePart" else namePart
            nextLongName = null

            if (typeFlag == '1' || typeFlag == '2') {
                throw MarketSecurityException(
                    "ERR_TAR_SYMLINK_FORBIDDEN: Link entry '$entryName' (typeflag=$typeFlag) is forbidden.",
                )
            }
            if (typeFlag != '0' && typeFlag != '5') {
                throw MarketSecurityException(
                    "ERR_TAR_UNSUPPORTED_TYPE: Disallowed entry type '$typeFlag' for '$entryName'.",
                )
            }

            val safeRel = validateSafeRelPath(entryName)
            if (safeRel.isEmpty() || typeFlag == '5' || entryName.endsWith("/")) {
                continue
            }
            files[safeRel] = payload
        }
        return files
    }

    private fun unwrapSingleTopDirectory(rawFiles: LinkedHashMap<String, ByteArray>): LinkedHashMap<String, ByteArray> {
        if (rawFiles.isEmpty() || rawFiles.containsKey("plugin.json")) {
            return rawFiles
        }
        val firstSegments = rawFiles.keys.map { key ->
            val slash = key.indexOf('/')
            if (slash < 0) null else key.substring(0, slash)
        }
        if (firstSegments.any { it == null }) {
            return rawFiles
        }
        val uniqueRoots = firstSegments.toSet()
        if (uniqueRoots.size != 1) {
            return rawFiles
        }
        val prefix = uniqueRoots.first()!! + "/"
        val unwrapped = LinkedHashMap<String, ByteArray>(rawFiles.size)
        for ((k, v) in rawFiles) {
            val trimmed = k.removePrefix(prefix)
            if (trimmed.isNotEmpty()) {
                unwrapped[trimmed] = v
            }
        }
        return unwrapped
    }

    private fun scopeToPluginRoot(
        files: LinkedHashMap<String, ByteArray>,
        rawPluginRoot: String,
    ): LinkedHashMap<String, ByteArray> {
        val trimmed = rawPluginRoot.trim().replace('\\', '/').removePrefix("./").trimEnd('/')
        if (trimmed.isEmpty() || trimmed == ".") {
            return files
        }
        val safeRoot = validateSafeRelPath(trimmed)
        if (safeRoot.isEmpty()) return files
        val prefix = "$safeRoot/"
        val scoped = LinkedHashMap<String, ByteArray>()
        for ((k, v) in files) {
            if (k.startsWith(prefix)) {
                val rel = k.removePrefix(prefix)
                if (rel.isNotEmpty()) {
                    scoped[rel] = v
                }
            }
        }
        return scoped
    }

    private fun parseEntrySize(tarBytes: ByteArray, headerStart: Int, paxSize: String?): Long {
        if (paxSize != null) {
            return paxSize.toLongOrNull()?.takeIf { it >= 0L }
                ?: throw MarketSecurityException("ERR_TAR_CORRUPT: Invalid PAX size '$paxSize'.")
        }
        val start = headerStart + 124
        val first = tarBytes[start].toInt() and 0xff
        if ((first and 0x80) != 0) {
            var value = 0L
            for (i in 1 until 12) {
                value = (value shl 8) or (tarBytes[start + i].toLong() and 0xffL)
            }
            return value
        }
        val str = readNullTerminatedUtf8(tarBytes, start, 12).trim()
        if (str.isEmpty()) return 0L
        return str.toLongOrNull(8)?.takeIf { it >= 0L }
            ?: throw MarketSecurityException("ERR_TAR_CORRUPT: Invalid octal size '$str'.")
    }

    private fun parsePaxRecords(payload: ByteArray): Map<String, String> {
        val attrs = LinkedHashMap<String, String>()
        var offset = 0
        while (offset < payload.size) {
            var sp = offset
            while (sp < payload.size && payload[sp].toInt() != 0x20) sp++
            if (sp >= payload.size) break
            val lenStr = String(payload, offset, sp - offset, StandardCharsets.US_ASCII)
            val len = lenStr.toIntOrNull() ?: break
            if (len <= sp - offset + 1 || offset + len > payload.size) break
            var end = offset + len
            if (payload[end - 1].toInt() == 0x0a) end -= 1
            val record = String(payload, sp + 1, end - (sp + 1), StandardCharsets.UTF_8)
            val eq = record.indexOf('=')
            if (eq > 0) {
                attrs[record.substring(0, eq)] = record.substring(eq + 1)
            }
            offset += len
        }
        return attrs
    }

    private fun readNullTerminatedUtf8(buf: ByteArray, start: Int, length: Int): String {
        val endLimit = (start + length).coerceAtMost(buf.size)
        var nul = start
        while (nul < endLimit && buf[nul].toInt() != 0) nul++
        return String(buf, start, nul - start, StandardCharsets.UTF_8)
    }

    internal fun deleteDirectoryNoFollow(root: Path) {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            Files.deleteIfExists(root)
            return
        }
        Files.walkFileTree(
            root,
            object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    Files.deleteIfExists(file)
                    return FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                    if (exc != null) throw exc
                    Files.deleteIfExists(dir)
                    return FileVisitResult.CONTINUE
                }
            },
        )
    }
}

/**
 * Local `$HOME/.gemini/config/plugins/<slug>/plugin.json` scanner and instant toggle store.
 */
object LocalPluginManifestStore {

    private val SAFE_SLUG_PATTERN = Regex("^[a-zA-Z0-9][a-zA-Z0-9._-]{0,127}$")

    private val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        prettyPrint = true
    }

    fun pluginsDir(homeDir: String): File = File(homeDir, ".gemini/config/plugins")

    fun validateSafeSlug(rawSlug: String): String {
        val trimmed = rawSlug.trim()
        if (trimmed.isEmpty() ||
            trimmed == "." ||
            trimmed == ".." ||
            trimmed.contains('\u0000') ||
            trimmed.contains('/') ||
            trimmed.contains('\\') ||
            !SAFE_SLUG_PATTERN.matches(trimmed)
        ) {
            throw MarketSecurityException("Unsafe plugin slug rejected: '$rawSlug'")
        }
        return trimmed
    }

    /**
     * Scans `$HOME/.gemini/config/plugins/<slug>/plugin.json` for installed plugins and their persisted
     * `disabled` state.
     */
    fun scanInstalledPlugins(homeDir: String): List<AgyPluginInfo> {
        val root = pluginsDir(homeDir)
        if (!root.exists() || !root.isDirectory) return emptyList()

        val results = mutableListOf<AgyPluginInfo>()
        val children = root.listFiles()?.sortedBy { it.name.lowercase(Locale.US) } ?: return emptyList()
        for (dir in children) {
            val dirPath = dir.toPath()
            if (Files.isSymbolicLink(dirPath) || !Files.isDirectory(dirPath, LinkOption.NOFOLLOW_LINKS)) {
                continue
            }
            if (dir.name.startsWith(".")) continue
            val manifestFile = File(dir, "plugin.json")
            if (!manifestFile.exists() || !manifestFile.isFile || Files.isSymbolicLink(manifestFile.toPath())) {
                continue
            }
            val parsed = runCatching {
                val text = manifestFile.readText(StandardCharsets.UTF_8)
                val obj = json.parseToJsonElement(text) as? JsonObject ?: return@runCatching null
                val name = (obj["name"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: dir.name
                val version = (obj["version"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                val description = when (val d = obj["description"]) {
                    is JsonPrimitive -> d.contentOrNull?.takeIf { it.isNotBlank() }
                    is JsonObject -> (d["zh"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                        ?: (d["en"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                    else -> null
                }
                val disabled = (obj["disabled"] as? JsonPrimitive)?.booleanOrNull ?: false
                AgyPluginInfo(
                    name = name,
                    version = version,
                    description = description,
                    enabled = !disabled,
                    installed = true,
                )
            }.getOrNull()
            if (parsed != null) {
                results.add(parsed)
            }
        }
        return results
    }

    /**
     * Synchronously updates `"disabled": true/false` in `$HOME/.gemini/config/plugins/<slug>/plugin.json`,
     * preserving all other fields. Returns `true` if the local manifest was located and updated.
     */
    fun setPluginDisabled(
        homeDir: String,
        pluginNameOrSlug: String,
        disabled: Boolean,
    ): Boolean {
        val pluginDir = locatePluginDir(homeDir, pluginNameOrSlug) ?: return false
        val manifestFile = File(pluginDir, "plugin.json")
        if (!manifestFile.exists() || !manifestFile.isFile || Files.isSymbolicLink(manifestFile.toPath())) {
            return false
        }
        val text = manifestFile.readText(StandardCharsets.UTF_8)
        val existing = json.parseToJsonElement(text) as? JsonObject
            ?: throw IOException("Malformed plugin.json in '${pluginDir.name}'.")

        val updated = buildJsonObject {
            existing.forEach { (key, value) ->
                if (key != "disabled") {
                    put(key, value)
                }
            }
            put("disabled", disabled)
        }
        writeJsonAtomic(manifestFile, json.encodeToString(JsonObject.serializer(), updated) + "\n")
        return true
    }

    /**
     * Ensures `plugin.json` exists inside [pluginDir] after tarball extraction so local scanning
     * and instant toggle always work seamlessly.
     */
    fun ensurePluginManifest(
        pluginDir: File,
        slug: String,
        displayName: String,
        version: String,
        description: String,
    ): AgyPluginInfo {
        val manifestFile = File(pluginDir, "plugin.json")
        if (!manifestFile.exists()) {
            val minimal = buildJsonObject {
                put("name", slug)
                put("displayName", displayName.ifBlank { slug })
                put("version", version.ifBlank { "0.0.0" })
                if (description.isNotBlank()) {
                    put("description", description)
                }
                put("disabled", false)
            }
            writeJsonAtomic(manifestFile, json.encodeToString(JsonObject.serializer(), minimal) + "\n")
        }
        val scanned = runCatching {
            val obj = json.parseToJsonElement(manifestFile.readText(StandardCharsets.UTF_8)) as? JsonObject
            val name = (obj?.get("name") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: slug
            val ver = (obj?.get("version") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: version
            val desc = (obj?.get("description") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: description.takeIf { it.isNotBlank() }
            val disabled = (obj?.get("disabled") as? JsonPrimitive)?.booleanOrNull ?: false
            AgyPluginInfo(
                name = name,
                version = ver,
                description = desc,
                enabled = !disabled,
                installed = true,
            )
        }.getOrElse {
            AgyPluginInfo(
                name = slug,
                version = version.takeIf { it.isNotBlank() },
                description = description.takeIf { it.isNotBlank() },
                enabled = true,
                installed = true,
            )
        }
        return scanned
    }

    /**
     * Safely removes a locally installed plugin directory under `$HOME/.gemini/config/plugins/`.
     */
    fun removeLocalPlugin(homeDir: String, pluginNameOrSlug: String): Boolean {
        val dir = locatePluginDir(homeDir, pluginNameOrSlug) ?: return false
        val rootCanon = pluginsDir(homeDir).canonicalFile.path + File.separator
        if (!dir.canonicalFile.path.startsWith(rootCanon)) {
            throw MarketSecurityException("Refusing to remove directory outside plugins root: '${dir.absolutePath}'")
        }
        TarGzPluginExtractor.deleteDirectoryNoFollow(dir.toPath())
        return true
    }

    private fun locatePluginDir(homeDir: String, pluginNameOrSlug: String): File? {
        val target = pluginNameOrSlug.trim()
        if (target.isEmpty()) return null
        val root = pluginsDir(homeDir)
        if (!root.exists() || !root.isDirectory) return null

        // 1) Direct directory slug match (validated against traversal).
        runCatching { validateSafeSlug(target) }.getOrNull()?.let { safeSlug ->
            val direct = File(root, safeSlug)
            if (direct.isDirectory && !Files.isSymbolicLink(direct.toPath())) {
                return direct
            }
        }

        // 2) Scan manifests for matching `"name"` field.
        val children = root.listFiles() ?: return null
        for (child in children) {
            if (!child.isDirectory || Files.isSymbolicLink(child.toPath())) continue
            val manifest = File(child, "plugin.json")
            if (!manifest.isFile || Files.isSymbolicLink(manifest.toPath())) continue
            val name = runCatching {
                val obj = json.parseToJsonElement(manifest.readText(StandardCharsets.UTF_8)) as? JsonObject
                (obj?.get("name") as? JsonPrimitive)?.contentOrNull
            }.getOrNull()
            if (name != null && name.equals(target, ignoreCase = true)) {
                return child
            }
        }
        return null
    }

    private fun writeJsonAtomic(target: File, content: String) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.${UUID.randomUUID().toString().take(8)}.tmp")
        tmp.writeText(content, StandardCharsets.UTF_8)
        try {
            Files.move(
                tmp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: IOException) {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}

/**
 * AGY Market catalog client aligned with `azwosile/agy-market` protocol:
 * - Primary GitHub Pages CDN with automatic Raw GitHub fallback;
 * - `HTTP_PROXY` / `HTTPS_PROXY` passthrough via `java.net.Proxy`;
 * - Offline cache at `<cacheDir>/agy-market-cache.json` for instant cold-start / offline fallback;
 * - Verified native `.tar.gz` installation (SHA-256 + strict Zip-Slip & symlink rejection) into
 *   `$HOME/.gemini/config/plugins/<slug>`.
 */
class AgyMarketCatalogClient(
    private val cacheDir: File,
    private val homeDirProvider: () -> String,
    private val proxyUrlProvider: () -> String? = { null },
    private val httpClient: MarketHttpClient = UrlConnectionMarketHttpClient(),
    private val pluginInstallerDelegate: (suspend (target: String) -> Result<Unit>)? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
    private val primaryCatalogUrl: String = AgyMarketConstants.PRIMARY_CATALOG_INDEX_URL,
    private val fallbackCatalogUrl: String = AgyMarketConstants.FALLBACK_CATALOG_INDEX_URL,
) : AgyMarketService {

    private val _catalogState = MutableStateFlow(MarketCatalogState())
    override val catalogState: StateFlow<MarketCatalogState> = _catalogState.asStateFlow()

    val cacheFile: File
        get() = File(cacheDir, AgyMarketConstants.CACHE_FILE_NAME)

    /**
     * Loads the last cached catalog from `<cacheDir>/agy-market-cache.json` without touching the network.
     */
    fun loadCachedCatalog(): MarketCatalogState? {
        if (!cacheFile.isFile) return null
        return runCatching {
            val raw = cacheFile.readText(StandardCharsets.UTF_8)
            val parsed = AgyMarketCatalogParser.parse(raw)
            val annotated = annotateInstalledState(parsed.plugins)
            val state = MarketCatalogState(
                isLoading = false,
                plugins = annotated,
                categories = parsed.categories,
                catalogVersion = parsed.catalogVersion,
                generatedAt = parsed.generatedAt,
                source = MarketCatalogSource.OFFLINE_CACHE,
                lastUpdatedEpochMs = cacheFile.lastModified().takeIf { it > 0L },
                errorMessage = null,
                isOfflineFallback = true,
            )
            _catalogState.value = state
            state
        }.getOrNull()
    }

    override suspend fun fetchCatalog(
        forceRefresh: Boolean,
        proxyUrl: String?,
    ): Result<MarketCatalogState> = withContext(ioDispatcher) {
        if (!forceRefresh && _catalogState.value.plugins.isEmpty()) {
            loadCachedCatalog()
        }
        _catalogState.value = _catalogState.value.copy(isLoading = true, errorMessage = null)

        val proxy = MarketProxyResolver.resolve(proxyUrl ?: proxyUrlProvider())
        val headers = mapOf("Accept" to "application/json")
        val errors = mutableListOf<String>()

        val sources = listOf(
            primaryCatalogUrl to MarketCatalogSource.PRIMARY_CDN,
            fallbackCatalogUrl to MarketCatalogSource.FALLBACK_RAW_GITHUB,
        )

        for ((url, source) in sources) {
            val attempt = runCatching {
                val response = httpClient.get(url, proxy, headers)
                if (!response.isSuccessful) {
                    throw IOException("HTTP ${response.statusCode} fetching $url")
                }
                val rawJson = response.bodyText()
                val parsed = AgyMarketCatalogParser.parse(rawJson)
                writeCacheAtomic(rawJson)
                val annotated = annotateInstalledState(parsed.plugins)
                MarketCatalogState(
                    isLoading = false,
                    plugins = annotated,
                    categories = parsed.categories,
                    catalogVersion = parsed.catalogVersion,
                    generatedAt = parsed.generatedAt,
                    source = source,
                    lastUpdatedEpochMs = clock(),
                    errorMessage = null,
                    isOfflineFallback = false,
                )
            }
            if (attempt.isSuccess) {
                val fresh = attempt.getOrThrow()
                _catalogState.value = fresh
                return@withContext Result.success(fresh)
            } else {
                errors.add("$url: ${attempt.exceptionOrNull()?.message ?: "unknown error"}")
            }
        }

        // Network failed on all mirrors: degrade cleanly to local offline cache if available.
        val cached = loadCachedCatalog()
        if (cached != null) {
            val offlineState = cached.copy(
                isLoading = false,
                source = MarketCatalogSource.OFFLINE_CACHE,
                isOfflineFallback = true,
                errorMessage = "离线缓存模式：${errors.joinToString("; ")}",
            )
            _catalogState.value = offlineState
            return@withContext Result.success(offlineState)
        }

        val failureMessage = "无法拉取插件市场目录：${errors.joinToString("; ")}"
        _catalogState.value = _catalogState.value.copy(
            isLoading = false,
            errorMessage = failureMessage,
        )
        Result.failure(IOException(failureMessage))
    }

    override fun searchPlugins(
        query: String,
        category: String?,
        plugins: List<MarketPluginEntry>,
    ): List<MarketPluginEntry> {
        val cleanCategory = category?.trim()?.lowercase(Locale.US)
            ?.takeIf { it.isNotEmpty() && it != "all" }
        val tokens = query.trim()
            .lowercase(Locale.US)
            .split(Regex("""\s+"""))
            .filter { it.isNotEmpty() }

        return plugins.filter { entry ->
            val categoryMatch = cleanCategory == null || entry.categories.any {
                it.equals(cleanCategory, ignoreCase = true)
            }
            if (!categoryMatch) return@filter false
            if (tokens.isEmpty()) return@filter true

            val haystack = buildString {
                append(entry.slug).append(' ')
                append(entry.id).append(' ')
                append(entry.displayName).append(' ')
                append(entry.descriptionZh).append(' ')
                append(entry.descriptionEn).append(' ')
                append(entry.author).append(' ')
                append(entry.categories.joinToString(" ")).append(' ')
                append(entry.tags.joinToString(" ")).append(' ')
                append(entry.badges.joinToString(" "))
            }.lowercase(Locale.US)

            tokens.all { token -> haystack.contains(token) }
        }
    }

    override suspend fun installMarketPlugin(
        entry: MarketPluginEntry,
        proxyUrl: String?,
    ): Result<AgyPluginInfo> = withContext(ioDispatcher) {
        runCatching {
            val safeSlug = LocalPluginManifestStore.validateSafeSlug(entry.slug)

            // 1) Prefer official `libagy.so plugin install <target>` when wired and available.
            val cliTarget = entry.repositoryUrl.ifBlank { entry.tarballUrl }
            if (pluginInstallerDelegate != null && cliTarget.isNotBlank()) {
                val cliResult = pluginInstallerDelegate.invoke(cliTarget)
                if (cliResult.isSuccess) {
                    val scanned = LocalPluginManifestStore.scanInstalledPlugins(homeDirProvider())
                        .firstOrNull { it.name.equals(safeSlug, ignoreCase = true) }
                        ?: AgyPluginInfo(
                            name = safeSlug,
                            version = entry.version,
                            description = entry.localizedDescription(),
                            enabled = true,
                            installed = true,
                        )
                    refreshInstalledFlagsInState()
                    return@runCatching scanned
                }
            }

            // 2) Native fallback: download tarball -> SHA-256 verify -> strict Zip-Slip/symlink-free extract.
            val tarballUrl = entry.tarballUrl.takeIf { it.isNotBlank() }
                ?: deriveGithubTarballUrl(entry.repositoryUrl)
                ?: throw IOException("Plugin '${entry.slug}' has no tarballUrl or GitHub repository URL.")

            installFromTarballInternal(
                slug = safeSlug,
                tarballUrl = tarballUrl,
                expectedSha256 = entry.sha256,
                pluginRoot = entry.pluginRoot,
                proxyUrl = proxyUrl,
                displayName = entry.displayName,
                version = entry.version,
                description = entry.localizedDescription(),
            )
        }
    }

    /**
     * Downloads and securely extracts a `.tar.gz` URL or GitHub repository URL into
     * `$HOME/.gemini/config/plugins/<slug>`.
     */
    suspend fun installFromTarballOrGithubUrl(
        targetUrl: String,
        slugHint: String? = null,
        expectedSha256: String? = null,
        pluginRoot: String = ".",
        proxyUrl: String? = null,
    ): Result<AgyPluginInfo> = withContext(ioDispatcher) {
        runCatching {
            val trimmed = targetUrl.trim()
            val resolvedTarballUrl = when {
                trimmed.endsWith(".tar.gz", ignoreCase = true) ||
                    trimmed.endsWith(".tgz", ignoreCase = true) -> trimmed
                else -> deriveGithubTarballUrl(trimmed)
                    ?: throw IOException("Unsupported plugin URL for native fallback install: '$trimmed'")
            }
            val rawSlug = slugHint?.takeIf { it.isNotBlank() }
                ?: deriveSlugFromUrl(trimmed)
                ?: throw MarketSecurityException("Unable to derive a safe plugin slug from '$trimmed'.")
            val safeSlug = LocalPluginManifestStore.validateSafeSlug(rawSlug)

            installFromTarballInternal(
                slug = safeSlug,
                tarballUrl = resolvedTarballUrl,
                expectedSha256 = expectedSha256,
                pluginRoot = pluginRoot,
                proxyUrl = proxyUrl,
                displayName = safeSlug,
                version = "0.0.0",
                description = "",
            )
        }
    }

    private fun installFromTarballInternal(
        slug: String,
        tarballUrl: String,
        expectedSha256: String?,
        pluginRoot: String,
        proxyUrl: String?,
        displayName: String,
        version: String,
        description: String,
    ): AgyPluginInfo {
        val proxy = MarketProxyResolver.resolve(proxyUrl ?: proxyUrlProvider())
        val response = httpClient.get(
            url = tarballUrl,
            proxy = proxy,
            headers = mapOf("Accept" to "application/gzip, application/octet-stream, */*"),
        )
        if (!response.isSuccessful) {
            throw IOException("HTTP ${response.statusCode} downloading plugin archive from $tarballUrl")
        }

        val pluginsRoot = LocalPluginManifestStore.pluginsDir(homeDirProvider())
        val destDir = File(pluginsRoot, slug)
        TarGzPluginExtractor.extractToDirectory(
            tarGzBytes = response.bodyBytes,
            destinationDir = destDir,
            expectedSha256 = expectedSha256,
            pluginRoot = pluginRoot,
        )

        val installedInfo = LocalPluginManifestStore.ensurePluginManifest(
            pluginDir = destDir,
            slug = slug,
            displayName = displayName,
            version = version,
            description = description,
        )
        refreshInstalledFlagsInState()
        return installedInfo
    }

    private fun annotateInstalledState(plugins: List<MarketPluginEntry>): List<MarketPluginEntry> {
        val installedByName = LocalPluginManifestStore.scanInstalledPlugins(homeDirProvider())
            .associateBy { it.name.lowercase(Locale.US) }
        if (installedByName.isEmpty()) return plugins

        return plugins.map { entry ->
            val match = installedByName[entry.slug.lowercase(Locale.US)]
                ?: entry.scopedName?.let { installedByName[it.lowercase(Locale.US)] }
            if (match != null) {
                entry.copy(
                    isInstalled = true,
                    isEnabled = match.enabled,
                    installedVersion = match.version,
                )
            } else {
                entry.copy(isInstalled = false, isEnabled = false, installedVersion = null)
            }
        }
    }

    private fun refreshInstalledFlagsInState() {
        val current = _catalogState.value
        if (current.plugins.isNotEmpty()) {
            _catalogState.value = current.copy(plugins = annotateInstalledState(current.plugins))
        }
    }

    private fun writeCacheAtomic(rawJson: String) {
        if (!cacheDir.exists()) {
            cacheDir.mkdirs()
        }
        val tmp = File(cacheDir, "${AgyMarketConstants.CACHE_FILE_NAME}.${UUID.randomUUID().toString().take(8)}.tmp")
        tmp.writeText(rawJson, StandardCharsets.UTF_8)
        try {
            Files.move(
                tmp.toPath(),
                cacheFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: IOException) {
            Files.move(tmp.toPath(), cacheFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    companion object {
        fun deriveGithubTarballUrl(rawUrl: String): String? {
            val trimmed = rawUrl.trim().removePrefix("git+").removeSuffix(".git").trimEnd('/')
            val treeMatch = Regex(
                """^https?://github\.com/([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+)/tree/([^/\s]+)$""",
                RegexOption.IGNORE_CASE,
            ).find(trimmed)
            if (treeMatch != null) {
                val (owner, repo, ref) = treeMatch.destructured
                return "https://github.com/$owner/$repo/archive/$ref.tar.gz"
            }
            val repoMatch = Regex(
                """^https?://github\.com/([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+)$""",
                RegexOption.IGNORE_CASE,
            ).find(trimmed)
            if (repoMatch != null) {
                val (owner, repo) = repoMatch.destructured
                return "https://github.com/$owner/$repo/archive/HEAD.tar.gz"
            }
            return null
        }

        fun deriveSlugFromUrl(rawUrl: String): String? {
            val trimmed = rawUrl.trim().removePrefix("git+").removeSuffix(".git").trimEnd('/')
            val ghMatch = Regex(
                """^https?://github\.com/[A-Za-z0-9_.-]+/([A-Za-z0-9_.-]+)""",
                RegexOption.IGNORE_CASE,
            ).find(trimmed)
            if (ghMatch != null) {
                return ghMatch.groupValues[1]
            }
            val fileName = trimmed.substringAfterLast('/')
                .removeSuffix(".tar.gz")
                .removeSuffix(".tgz")
                .trim()
            return fileName.takeIf { it.isNotEmpty() }
        }
    }
}
