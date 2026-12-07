package com.agymobile.runtime

import com.agymobile.contract.SidecarHostDecision
import com.agymobile.contract.SidecarHostGuard
import com.agymobile.contract.SidecarPanelSpec
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

/**
 * Least-privilege [SidecarHostGuard] implementation for `AuxiliaryPaneType.SIDECAR` WebUI panels.
 *
 * Security policy:
 * 1. Allows only loopback HTTP (`http://127.0.0.1:<port>/...` or `http://localhost:<port>/...`)
 *    with explicit non-privileged ports `1024..65535`, strictly forbidding userinfo (`@`),
 *    backslashes, `0.0.0.0`, private LAN IPs, and external domains.
 * 2. Allows local static HTML panels (`file://...`) only when `File(uri).canonicalFile` resides
 *    strictly inside one of [allowedStaticRoots], has `.html` or `.htm` suffix, and contains no
 *    directory traversal (`..`) or remote authority.
 * 3. Unconditionally rejects `javascript:`, `content:`, `data:`, `intent:`, `https:`, and all
 *    other schemes.
 * 4. Generates 32-byte (64-char hex) per-session Bearer Tokens via [SecureRandom] and pins
 *    in-panel navigation to the active panel's origin/sandbox.
 */
class DefaultSidecarHostGuard(
    private val secureRandom: SecureRandom = SecureRandom(),
) : SidecarHostGuard {

    private val sessionTokenRef = AtomicReference<String>(generateSessionToken())

    /**
     * Returns the currently active 64-character hex session Bearer Token without rotating it.
     */
    fun currentSessionToken(): String = sessionTokenRef.get()

    override fun rotateSessionToken(): String {
        val next = generateSessionToken()
        sessionTokenRef.set(next)
        return next
    }

    override fun authorize(
        panel: SidecarPanelSpec,
        allowedStaticRoots: List<String>,
    ): SidecarHostDecision {
        val validated = validateUrl(panel.entryUrl, allowedStaticRoots)
            ?: return reject("Invalid or disallowed sidecar entryUrl.")

        if (validated.rejectReason != null) {
            return reject(validated.rejectReason)
        }

        if (panel.isLoopback && !validated.isLoopback) {
            return reject("Loopback sidecar panel '${panel.id}' must use http://127.0.0.1 or http://localhost.")
        }
        if (!panel.isLoopback && validated.isLoopback) {
            return reject("Static sidecar panel '${panel.id}' must use a sandboxed file:// HTML entry.")
        }

        return SidecarHostDecision(
            allowed = true,
            sanitizedUrl = validated.sanitizedUrl,
            bearerToken = if (panel.requiresBearerToken) sessionTokenRef.get() else null,
            rejectReason = null,
        )
    }

    override fun authorizeNavigationUrl(
        url: String,
        activePanel: SidecarPanelSpec,
        allowedStaticRoots: List<String>,
    ): SidecarHostDecision {
        val panelValidation = validateUrl(activePanel.entryUrl, allowedStaticRoots)
            ?: return reject("Active sidecar panel '${activePanel.id}' is not authorized.")
        if (panelValidation.rejectReason != null) {
            return reject("Active sidecar panel '${activePanel.id}' is invalid: ${panelValidation.rejectReason}")
        }
        if (activePanel.isLoopback != panelValidation.isLoopback) {
            return reject("Active sidecar panel '${activePanel.id}' mode does not match its entryUrl.")
        }

        val targetValidation = validateUrl(url, allowedStaticRoots)
            ?: return reject("Navigation target URL is invalid.")
        if (targetValidation.rejectReason != null) {
            return reject(targetValidation.rejectReason)
        }

        if (panelValidation.isLoopback) {
            if (!targetValidation.isLoopback) {
                return reject("Loopback sidecar panel cannot navigate to non-loopback target.")
            }
            if (!targetValidation.host.equals(panelValidation.host, ignoreCase = true) ||
                targetValidation.port != panelValidation.port
            ) {
                return reject(
                    "Cross-origin loopback navigation blocked: expected " +
                        "${panelValidation.host}:${panelValidation.port}, got " +
                        "${targetValidation.host}:${targetValidation.port}.",
                )
            }
        } else {
            if (targetValidation.isLoopback) {
                return reject("Static file sidecar panel cannot navigate to HTTP loopback URL.")
            }
        }

        return SidecarHostDecision(
            allowed = true,
            sanitizedUrl = targetValidation.sanitizedUrl,
            bearerToken = if (activePanel.requiresBearerToken) sessionTokenRef.get() else null,
            rejectReason = null,
        )
    }

    internal fun validateRawEntryUrl(
        rawUrl: String,
        allowedStaticRoots: List<String> = emptyList(),
    ): SidecarHostDecision {
        val validated = validateUrl(rawUrl, allowedStaticRoots)
            ?: return reject("Malformed sidecar URL.")
        if (validated.rejectReason != null) {
            return reject(validated.rejectReason)
        }
        return SidecarHostDecision(
            allowed = true,
            sanitizedUrl = validated.sanitizedUrl,
            bearerToken = null,
            rejectReason = null,
        )
    }

    private data class UrlValidationResult(
        val isLoopback: Boolean = false,
        val host: String? = null,
        val port: Int = -1,
        val sanitizedUrl: String? = null,
        val rejectReason: String? = null,
    )

    private fun validateUrl(
        rawUrl: String,
        allowedStaticRoots: List<String>,
    ): UrlValidationResult? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) {
            return UrlValidationResult(rejectReason = "URL must not be blank.")
        }
        if (containsControlChars(trimmed)) {
            return UrlValidationResult(rejectReason = "URL contains forbidden control characters.")
        }
        if (trimmed.contains('\\') || trimmed.contains("%5c", ignoreCase = true)) {
            return UrlValidationResult(rejectReason = "URL contains forbidden backslash character.")
        }
        if (trimmed.contains("%00", ignoreCase = true)) {
            return UrlValidationResult(rejectReason = "URL contains forbidden NUL escape.")
        }

        // Fast scheme pre-check before URI parsing to give deterministic rejection on forbidden schemes.
        val colonIdx = trimmed.indexOf(':')
        if (colonIdx <= 0) {
            return UrlValidationResult(rejectReason = "URL must declare an explicit scheme (http or file).")
        }
        val rawScheme = trimmed.substring(0, colonIdx).lowercase(Locale.US)
        if (rawScheme in EXPLICITLY_FORBIDDEN_SCHEMES) {
            return UrlValidationResult(rejectReason = "Forbidden URL scheme '$rawScheme:' is blocked.")
        }
        if (rawScheme != "http" && rawScheme != "file") {
            return UrlValidationResult(rejectReason = "Unsupported or external URL scheme '$rawScheme:' is blocked.")
        }

        val uri = runCatching { URI(trimmed) }.getOrElse { error ->
            return UrlValidationResult(rejectReason = "Malformed URI: ${error.message}")
        }
        if (uri.isOpaque) {
            return UrlValidationResult(rejectReason = "Opaque URI '$rawScheme:' is not permitted.")
        }

        return when (rawScheme) {
            "http" -> validateLoopbackHttp(trimmed, uri)
            "file" -> validateLocalStaticFile(uri, allowedStaticRoots)
            else -> UrlValidationResult(rejectReason = "Disallowed scheme '$rawScheme'.")
        }
    }

    private fun validateLoopbackHttp(rawUrl: String, uri: URI): UrlValidationResult {
        val afterScheme = rawUrl.substringAfter("://", missingDelimiterValue = "")
        val rawAuthoritySegment = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        if (rawAuthoritySegment.contains('@') ||
            uri.rawUserInfo != null ||
            uri.userInfo != null ||
            uri.rawAuthority?.contains('@') == true
        ) {
            return UrlValidationResult(rejectReason = "Userinfo '@' in loopback URL is strictly forbidden.")
        }

        val host = uri.host?.lowercase(Locale.US)
        if (host == null || (host != "127.0.0.1" && host != "localhost")) {
            return UrlValidationResult(
                rejectReason = "Host '${uri.host ?: rawAuthoritySegment}' is not an allowed loopback host (127.0.0.1 or localhost).",
            )
        }

        val port = uri.port
        if (port !in MIN_LOOPBACK_PORT..MAX_LOOPBACK_PORT) {
            return UrlValidationResult(
                rejectReason = "Loopback port $port is out of allowed range ($MIN_LOOPBACK_PORT..$MAX_LOOPBACK_PORT).",
            )
        }

        // Guard against parser differentials (e.g. non-canonical authority, extra colons, IPv4 octals).
        val expectedAuthority = "$host:$port"
        if (!uri.rawAuthority.equals(expectedAuthority, ignoreCase = true) ||
            !rawAuthoritySegment.equals(expectedAuthority, ignoreCase = true)
        ) {
            return UrlValidationResult(
                rejectReason = "Non-canonical loopback authority '${uri.rawAuthority}' rejected.",
            )
        }

        val rawPath = uri.rawPath.orEmpty()
        val decodedPath = uri.path.orEmpty()
        if (hasPathTraversalSegment(rawPath) || hasPathTraversalSegment(decodedPath)) {
            return UrlValidationResult(rejectReason = "Path traversal '..' is forbidden in loopback URL path.")
        }

        val normalizedPath = if (rawPath.isEmpty()) "/" else rawPath
        val sanitized = buildString {
            append("http://")
            append(host)
            append(':')
            append(port)
            append(normalizedPath)
            if (!uri.rawQuery.isNullOrEmpty()) {
                append('?').append(uri.rawQuery)
            }
            if (!uri.rawFragment.isNullOrEmpty()) {
                append('#').append(uri.rawFragment)
            }
        }

        return UrlValidationResult(
            isLoopback = true,
            host = host,
            port = port,
            sanitizedUrl = sanitized,
        )
    }

    private fun validateLocalStaticFile(
        uri: URI,
        allowedStaticRoots: List<String>,
    ): UrlValidationResult {
        if (uri.rawUserInfo != null ||
            !uri.host.isNullOrEmpty() ||
            !uri.rawAuthority.isNullOrEmpty() ||
            uri.port != -1
        ) {
            return UrlValidationResult(rejectReason = "Remote or authority-bearing file:// URI is forbidden.")
        }

        val rawPath = uri.rawPath.orEmpty()
        val decodedPath = uri.path.orEmpty()
        if (decodedPath.isBlank()) {
            return UrlValidationResult(rejectReason = "file:// URI has an empty path.")
        }
        if (hasPathTraversalSegment(rawPath) || hasPathTraversalSegment(decodedPath)) {
            return UrlValidationResult(rejectReason = "Path traversal '..' is forbidden in file:// sidecar URI.")
        }

        val cleanRoots = allowedStaticRoots.mapNotNull { root ->
            val trimmedRoot = root.trim()
            if (trimmedRoot.isEmpty()) null else runCatching { File(trimmedRoot).canonicalFile }.getOrNull()
        }
        if (cleanRoots.isEmpty()) {
            return UrlValidationResult(rejectReason = "No allowedStaticRoots sandbox configured for file:// panel.")
        }

        val rawFile = runCatching {
            val fileOnlyUri = URI("file", null, decodedPath, null, null)
            File(fileOnlyUri)
        }.getOrElse { error ->
            return UrlValidationResult(rejectReason = "Unable to resolve file:// URI to local path: ${error.message}")
        }

        if (Files.isSymbolicLink(rawFile.toPath())) {
            return UrlValidationResult(rejectReason = "Symbolic link file:// sidecar entry is forbidden.")
        }

        val canonicalFile = runCatching { rawFile.canonicalFile }.getOrElse { error ->
            return UrlValidationResult(rejectReason = "Unable to canonicalize file:// sidecar path: ${error.message}")
        }

        if (canonicalFile.exists() && canonicalFile.isDirectory) {
            return UrlValidationResult(rejectReason = "Directory file:// target is forbidden; expected .html or .htm file.")
        }

        val lowerName = canonicalFile.name.lowercase(Locale.US)
        if (!lowerName.endsWith(".html") && !lowerName.endsWith(".htm")) {
            return UrlValidationResult(
                rejectReason = "Static sidecar entry must have .html or .htm extension, got '${canonicalFile.name}'.",
            )
        }

        val canonicalPath = canonicalFile.path
        val insideSandbox = cleanRoots.any { root ->
            val rootPrefix = if (root.path.endsWith(File.separator)) root.path else root.path + File.separator
            canonicalPath.startsWith(rootPrefix)
        }
        if (!insideSandbox) {
            return UrlValidationResult(
                rejectReason = "Static sidecar file '${canonicalFile.path}' escapes allowedStaticRoots sandbox.",
            )
        }

        val sanitized = buildString {
            append(canonicalFile.toURI().toString())
            if (!uri.rawQuery.isNullOrEmpty()) {
                append('?').append(uri.rawQuery)
            }
            if (!uri.rawFragment.isNullOrEmpty()) {
                append('#').append(uri.rawFragment)
            }
        }

        return UrlValidationResult(
            isLoopback = false,
            host = null,
            port = -1,
            sanitizedUrl = sanitized,
        )
    }

    private fun containsControlChars(value: String): Boolean {
        for (ch in value) {
            if (ch.code < 0x20 || ch.code == 0x7f) return true
        }
        return false
    }

    private fun hasPathTraversalSegment(path: String): Boolean {
        if (path.isEmpty()) return false
        val normalized = path.lowercase(Locale.US)
            .replace("%2f", "/")
            .replace("%5c", "/")
            .replace("%2e", ".")
        return normalized.split('/').any { segment -> segment == ".." }
    }

    private fun generateSessionToken(): String {
        val bytes = ByteArray(SESSION_TOKEN_BYTES)
        secureRandom.nextBytes(bytes)
        val sb = StringBuilder(SESSION_TOKEN_BYTES * 2)
        for (b in bytes) {
            sb.append(HEX_CHARS[(b.toInt() ushr 4) and 0x0f])
            sb.append(HEX_CHARS[b.toInt() and 0x0f])
        }
        return sb.toString()
    }

    private fun reject(reason: String): SidecarHostDecision = SidecarHostDecision(
        allowed = false,
        sanitizedUrl = null,
        bearerToken = null,
        rejectReason = reason,
    )

    companion object {
        const val MIN_LOOPBACK_PORT: Int = 1024
        const val MAX_LOOPBACK_PORT: Int = 65535
        const val SESSION_TOKEN_BYTES: Int = 32
        const val SESSION_TOKEN_HEX_LENGTH: Int = SESSION_TOKEN_BYTES * 2

        private val HEX_CHARS = charArrayOf(
            '0', '1', '2', '3', '4', '5', '6', '7',
            '8', '9', 'a', 'b', 'c', 'd', 'e', 'f',
        )

        private val EXPLICITLY_FORBIDDEN_SCHEMES = setOf(
            "javascript",
            "content",
            "data",
            "intent",
            "vbscript",
            "blob",
            "about",
            "tel",
            "mailto",
            "sms",
        )
    }
}
