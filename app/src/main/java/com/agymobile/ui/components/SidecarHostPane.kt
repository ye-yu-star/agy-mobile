package com.agymobile.ui.components

import android.annotation.SuppressLint
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.os.Message
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.agymobile.R
import com.agymobile.ui.theme.AgyMonoCaptionStyle
import com.agymobile.ui.theme.AgyTheme
import java.util.Locale

/**
 * Lightweight UI view model representing a plugin Sidecar WebUI panel.
 */
data class SidecarPanelUiItem(
    val id: String,
    val pluginId: String,
    val title: String,
    val entryUrl: String,
    val isLoopback: Boolean,
    val isAuthorized: Boolean,
    val bearerToken: String? = null,
    val rejectReason: String? = null,
)

enum class SidecarSecurityBadgeKind {
    LOOPBACK_BEARER,
    LOOPBACK_OPEN,
    SANDBOX_STATIC,
    BLOCKED,
}

/**
 * Default Sidecar WebUI navigation validator: strictly permits only `http://` or `https://` URLs
 * targeting loopback (`127.0.0.1`, `localhost`, or `[::1]`) with optional valid port `1..65535`.
 *
 * Rejects userinfo (`@`), backslashes, whitespace/control chars, subdomain spoofing
 * (`127.0.0.1.evil.com`), and all non-http(s) schemes (`file://`, `javascript:`, `content:`, etc.).
 * Pure JVM implementation with zero Android `Uri` or regex dependencies.
 */
fun isDefaultSidecarLoopbackUrl(url: String?): Boolean {
    val trimmed = url?.trim().orEmpty()
    if (trimmed.isEmpty()) return false
    if (trimmed.any { ch -> ch <= '\u0020' || ch == '\\' }) return false

    val scheme = extractUrlScheme(trimmed) ?: return false
    if (scheme != "http" && scheme != "https") return false
    val schemePrefix = "$scheme://"
    if (!trimmed.startsWith(schemePrefix, ignoreCase = true)) return false

    val afterScheme = trimmed.substring(schemePrefix.length)
    val authority = afterScheme
        .substringBefore('/')
        .substringBefore('?')
        .substringBefore('#')
    if (authority.isEmpty() || authority.contains('@')) return false

    if (authority.startsWith('[')) {
        val closeBracket = authority.indexOf(']')
        if (closeBracket <= 1) return false
        val ipv6Host = authority.substring(1, closeBracket).lowercase(Locale.US)
        if (ipv6Host != "::1") return false
        val remainder = authority.substring(closeBracket + 1)
        if (remainder.isEmpty()) return true
        if (!remainder.startsWith(':')) return false
        return isValidSidecarPort(remainder.substring(1))
    }

    val colonIdx = authority.indexOf(':')
    val host: String
    if (colonIdx >= 0) {
        if (authority.indexOf(':', colonIdx + 1) >= 0) return false
        host = authority.substring(0, colonIdx).lowercase(Locale.US)
        val portPart = authority.substring(colonIdx + 1)
        if (!isValidSidecarPort(portPart)) return false
    } else {
        host = authority.lowercase(Locale.US)
    }

    return host == "127.0.0.1" || host == "localhost"
}

private fun isValidSidecarPort(portPart: String): Boolean {
    if (portPart.isEmpty() || !portPart.all { it.isDigit() }) return false
    val port = portPart.toIntOrNull() ?: return false
    return port in 1..65535
}

/**
 * Builds the `Authorization: Bearer <token>` HTTP header map for authorized Sidecar `loadUrl`
 * calls, rejecting blank tokens or CR/LF header-injection characters.
 */
fun buildSidecarAuthHeaders(bearerToken: String?): Map<String, String> {
    val token = bearerToken?.trim().orEmpty()
    if (token.isEmpty()) return emptyMap()
    if (token.any { it == '\r' || it == '\n' }) return emptyMap()
    return mapOf("Authorization" to "Bearer $token")
}

/**
 * Resolves the security posture capsule shown in the Sidecar host header.
 */
fun resolveSidecarSecurityBadge(
    panel: SidecarPanelUiItem,
    isEntryUrlAllowed: Boolean,
): SidecarSecurityBadgeKind = when {
    !panel.isAuthorized || !isEntryUrlAllowed -> SidecarSecurityBadgeKind.BLOCKED
    panel.isLoopback && !panel.bearerToken.isNullOrBlank() -> SidecarSecurityBadgeKind.LOOPBACK_BEARER
    panel.isLoopback -> SidecarSecurityBadgeKind.LOOPBACK_OPEN
    else -> SidecarSecurityBadgeKind.SANDBOX_STATIC
}

/**
 * Hardened Sidecar WebUI host component aligned with `docs/DESIGN.md` (Precision Zinc/Slate +
 * Mineral Teal). Enforces authorization gating, `Authorization: Bearer` header injection on load,
 * strict navigation interception via [onValidateNavigationUrl], renderer crash self-recovery, and
 * explicit disablement of dangerous WebView file/content settings.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun SidecarHostPane(
    panels: List<SidecarPanelUiItem>,
    modifier: Modifier = Modifier,
    activePanelId: String? = null,
    onSelectPanel: (panelId: String) -> Unit = {},
    onRefreshPanel: (panelId: String) -> Unit = {},
    onClose: () -> Unit = {},
    onOpenExtensions: () -> Unit = {},
    onValidateNavigationUrl: (String) -> Boolean = ::isDefaultSidecarLoopbackUrl,
) {
    val semantic = AgyTheme.semanticColors

    // Localized strings captured for WebView callbacks (zero hardcoded copy).
    val blockedNavFmt = stringResource(R.string.m3_sidecar_blocked_nav_banner)
    val blockedPopupMsg = stringResource(R.string.m3_sidecar_blocked_popup_banner)
    val renderCrashedMsg = stringResource(R.string.m3_sidecar_render_crashed)
    val loadFailedFmt = stringResource(R.string.m3_sidecar_load_failed)
    val httpErrorFmt = stringResource(R.string.m3_sidecar_http_error)
    val networkErrorLabel = stringResource(R.string.m3_sidecar_network_error)
    val unknownUrlLabel = stringResource(R.string.m3_sidecar_unknown_url)

    var localActivePanelId by remember { mutableStateOf(panels.firstOrNull()?.id) }
    val effectivePanel = remember(panels, activePanelId, localActivePanelId) {
        val desiredId = activePanelId ?: localActivePanelId
        panels.firstOrNull { it.id == desiredId } ?: panels.firstOrNull()
    }

    val latestValidateUrl by rememberUpdatedState(onValidateNavigationUrl)

    val isEntryUrlAllowed = remember(effectivePanel, onValidateNavigationUrl) {
        val panel = effectivePanel ?: return@remember false
        panel.isAuthorized && onValidateNavigationUrl(panel.entryUrl)
    }

    var loadProgress by remember { mutableIntStateOf(0) }
    var isLoading by remember { mutableStateOf(false) }
    var blockedNavBanner by remember { mutableStateOf<String?>(null) }
    var statusBanner by remember { mutableStateOf<String?>(null) }
    var webViewInstanceKey by remember { mutableIntStateOf(0) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    // Reset transient banners when switching panels or changing panel authorization.
    LaunchedEffect(effectivePanel?.id, effectivePanel?.entryUrl, effectivePanel?.isAuthorized) {
        blockedNavBanner = null
        statusBanner = null
        loadProgress = 0
        isLoading = false
    }

    val reloadActivePanel: () -> Unit = {
        val panel = effectivePanel
        if (panel != null && panel.isAuthorized && latestValidateUrl(panel.entryUrl)) {
            blockedNavBanner = null
            statusBanner = null
            val headers = buildSidecarAuthHeaders(panel.bearerToken)
            val view = webViewRef
            if (view != null) {
                if (headers.isNotEmpty()) {
                    view.loadUrl(panel.entryUrl, headers)
                } else {
                    view.loadUrl(panel.entryUrl)
                }
            } else {
                webViewInstanceKey++
            }
            onRefreshPanel(panel.id)
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        // 1. Top Bar: Panel Switcher Chips + Refresh & Close + Security Status Capsule
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (panels.isEmpty()) {
                        Text(
                            text = stringResource(R.string.m3_sidecar_title),
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 8.dp),
                        )
                    } else {
                        LazyRow(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            contentPadding = PaddingValues(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            items(
                                items = panels,
                                key = { it.id },
                            ) { panel ->
                                SidecarPanelChip(
                                    panel = panel,
                                    active = panel.id == effectivePanel?.id,
                                    onSelect = {
                                        localActivePanelId = panel.id
                                        onSelectPanel(panel.id)
                                    },
                                )
                            }
                        }
                    }

                    IconButton(
                        onClick = reloadActivePanel,
                        enabled = effectivePanel != null && isEntryUrlAllowed,
                        modifier = Modifier.size(44.dp),
                    ) {
                        Icon(
                            imageVector = AgyIcons.Refresh,
                            contentDescription = stringResource(R.string.m3_sidecar_refresh),
                            modifier = Modifier.size(18.dp),
                        )
                    }

                    IconButton(
                        onClick = onClose,
                        modifier = Modifier.size(44.dp),
                    ) {
                        Icon(
                            imageVector = SidecarPaneIcons.Close,
                            contentDescription = stringResource(R.string.m3_sidecar_close),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                // Security status capsule + monospace endpoint summary
                effectivePanel?.let { panel ->
                    val badgeKind = resolveSidecarSecurityBadge(panel, isEntryUrlAllowed)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SidecarSecurityStatusCapsule(kind = badgeKind)
                        Text(
                            text = extractDisplayHost(panel.entryUrl).ifBlank { panel.entryUrl },
                            style = AgyMonoCaptionStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        // 2. Progress Indicator or Hairline Divider
        if (isLoading && loadProgress in 1..99) {
            LinearProgressIndicator(
                progress = { loadProgress / 100f },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            )
        } else {
            HorizontalDivider(color = semantic.subtleDivider)
        }

        // 3. Top Security Interception Banner (unauthorized external navigation / popup blocked)
        blockedNavBanner?.let { message ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = semantic.dangerContainer,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = AgyIcons.ShieldAlert,
                        contentDescription = null,
                        tint = semantic.dangerText,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = message,
                        style = MaterialTheme.typography.labelSmall,
                        color = semantic.dangerText,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = stringResource(R.string.m3_sidecar_dismiss),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = semantic.dangerText,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { blockedNavBanner = null }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                    )
                }
            }
        }

        // 4. Diagnostic / Renderer Recovery Banner
        statusBanner?.let { message ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = semantic.warningContainer,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = message,
                        style = MaterialTheme.typography.labelSmall,
                        color = semantic.warningText,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = stringResource(R.string.m3_sidecar_retry),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = semantic.warningText,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(onClick = reloadActivePanel)
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                    )
                    Text(
                        text = stringResource(R.string.m3_sidecar_dismiss),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = semantic.warningText,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { statusBanner = null }
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                    )
                }
            }
        }

        // 5. Main Content Area: Empty State | Security Blocked Card | Sandboxed WebView
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            when {
                effectivePanel == null -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                        contentAlignment = Alignment.TopCenter,
                    ) {
                        SidecarEmptyStateCard(onOpenExtensions = onOpenExtensions)
                    }
                }

                !effectivePanel.isAuthorized || !isEntryUrlAllowed -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                        contentAlignment = Alignment.TopCenter,
                    ) {
                        SidecarSecurityBlockedCard(panel = effectivePanel)
                    }
                }

                else -> {
                    val active = effectivePanel
                    key(active.id, active.entryUrl, webViewInstanceKey) {
                        DisposableEffect(active.id, active.entryUrl, webViewInstanceKey) {
                            onDispose {
                                webViewRef?.stopLoading()
                                webViewRef?.onPause()
                                webViewRef?.destroy()
                                webViewRef = null
                            }
                        }

                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { ctx ->
                                WebView(ctx).apply {
                                    if ((ctx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
                                        WebView.setWebContentsDebuggingEnabled(true)
                                    }

                                    settings.apply {
                                        javaScriptEnabled = true
                                        domStorageEnabled = true
                                        databaseEnabled = false
                                        javaScriptCanOpenWindowsAutomatically = false
                                        setSupportMultipleWindows(false)
                                        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                        cacheMode = WebSettings.LOAD_DEFAULT
                                        useWideViewPort = true
                                        loadWithOverviewMode = true
                                        allowFileAccess = false
                                        allowContentAccess = false
                                        @Suppress("DEPRECATION")
                                        run {
                                            allowFileAccessFromFileURLs = false
                                            allowUniversalAccessFromFileURLs = false
                                            saveFormData = false
                                        }
                                        setSupportZoom(true)
                                        builtInZoomControls = true
                                        displayZoomControls = false
                                    }

                                    webChromeClient = object : WebChromeClient() {
                                        override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                            loadProgress = newProgress
                                            isLoading = newProgress in 1..99
                                        }

                                        override fun onCreateWindow(
                                            view: WebView?,
                                            isDialog: Boolean,
                                            isUserGesture: Boolean,
                                            resultMsg: Message?,
                                        ): Boolean {
                                            blockedNavBanner = blockedPopupMsg
                                            return false
                                        }

                                        override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                                            if (consoleMessage?.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                                                Log.w(
                                                    "SidecarHostPane",
                                                    "panel=${active.id} console error (${consoleMessage.lineNumber()})",
                                                )
                                            }
                                            return true
                                        }
                                    }

                                    webViewClient = object : WebViewClient() {
                                        override fun shouldOverrideUrlLoading(
                                            view: WebView?,
                                            request: WebResourceRequest?,
                                        ): Boolean {
                                            val target = request?.url?.toString().orEmpty()
                                            if (latestValidateUrl(target)) {
                                                return false
                                            }
                                            blockedNavBanner = blockedNavFmt.format(
                                                target.ifBlank { unknownUrlLabel },
                                            )
                                            return true
                                        }

                                        override fun onPageStarted(
                                            view: WebView?,
                                            url: String?,
                                            favicon: Bitmap?,
                                        ) {
                                            isLoading = true
                                        }

                                        override fun onPageFinished(view: WebView?, url: String?) {
                                            isLoading = false
                                        }

                                        override fun onReceivedError(
                                            view: WebView?,
                                            request: WebResourceRequest?,
                                            error: WebResourceError?,
                                        ) {
                                            if (request?.isForMainFrame == true) {
                                                statusBanner = loadFailedFmt.format(
                                                    error?.description?.toString().orEmpty()
                                                        .ifBlank { networkErrorLabel },
                                                )
                                            }
                                        }

                                        override fun onReceivedHttpError(
                                            view: WebView?,
                                            request: WebResourceRequest?,
                                            errorResponse: WebResourceResponse?,
                                        ) {
                                            if (request?.isForMainFrame == true &&
                                                (errorResponse?.statusCode ?: 0) >= 400
                                            ) {
                                                statusBanner = httpErrorFmt.format(
                                                    errorResponse?.statusCode ?: 0,
                                                    errorResponse?.reasonPhrase.orEmpty(),
                                                )
                                            }
                                        }

                                        override fun onRenderProcessGone(
                                            view: WebView?,
                                            detail: RenderProcessGoneDetail?,
                                        ): Boolean {
                                            if (view === webViewRef) {
                                                webViewRef = null
                                            }
                                            statusBanner = renderCrashedMsg
                                            view?.destroy()
                                            webViewInstanceKey++
                                            return true
                                        }
                                    }

                                    webViewRef = this
                                    val headers = buildSidecarAuthHeaders(active.bearerToken)
                                    if (headers.isNotEmpty()) {
                                        loadUrl(active.entryUrl, headers)
                                    } else {
                                        loadUrl(active.entryUrl)
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SidecarPanelChip(
    panel: SidecarPanelUiItem,
    active: Boolean,
    onSelect: () -> Unit,
) {
    val semantic = AgyTheme.semanticColors
    val containerColor = when {
        !panel.isAuthorized -> semantic.dangerContainer
        active -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val borderColor = when {
        !panel.isAuthorized -> semantic.dangerText.copy(alpha = 0.5f)
        active -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.outlineVariant
    }
    val contentColor = when {
        !panel.isAuthorized -> semantic.dangerText
        active -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier
            .widthIn(min = 96.dp, max = 200.dp)
            .defaultMinSize(minHeight = 44.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onSelect),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = if (panel.isAuthorized) {
                    SidecarPaneIcons.ShieldCheck
                } else {
                    AgyIcons.ShieldAlert
                },
                contentDescription = null,
                tint = if (active && panel.isAuthorized) MaterialTheme.colorScheme.primary else contentColor,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = panel.title.ifBlank { panel.pluginId },
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SidecarSecurityStatusCapsule(kind: SidecarSecurityBadgeKind) {
    val semantic = AgyTheme.semanticColors
    val (label, containerColor, contentColor, icon) = when (kind) {
        SidecarSecurityBadgeKind.LOOPBACK_BEARER -> Quadruple(
            stringResource(R.string.m3_sidecar_status_loopback_bearer),
            semantic.cacheHitGoodContainer,
            semantic.cacheHitGoodText,
            SidecarPaneIcons.ShieldCheck,
        )

        SidecarSecurityBadgeKind.LOOPBACK_OPEN -> Quadruple(
            stringResource(R.string.m3_sidecar_status_loopback),
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer,
            SidecarPaneIcons.ShieldCheck,
        )

        SidecarSecurityBadgeKind.SANDBOX_STATIC -> Quadruple(
            stringResource(R.string.m3_sidecar_status_sandbox_static),
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer,
            SidecarPaneIcons.ShieldCheck,
        )

        SidecarSecurityBadgeKind.BLOCKED -> Quadruple(
            stringResource(R.string.m3_sidecar_status_blocked),
            semantic.dangerContainer,
            semantic.dangerText,
            AgyIcons.ShieldAlert,
        )
    }

    Surface(
        shape = RoundedCornerShape(8.dp),
        color = containerColor,
        border = BorderStroke(1.dp, contentColor.copy(alpha = 0.25f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(13.dp),
            )
            Text(
                text = label,
                style = AgyMonoCaptionStyle.copy(fontWeight = FontWeight.SemiBold),
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SidecarEmptyStateCard(
    onOpenExtensions: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.padding(10.dp),
                ) {
                    Icon(
                        imageVector = AgyIcons.Extension,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }

            Text(
                text = stringResource(R.string.m3_sidecar_empty_title),
                style = MaterialTheme.typography.titleMedium,
            )

            Text(
                text = stringResource(R.string.m3_sidecar_empty_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Button(
                onClick = onOpenExtensions,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 44.dp),
            ) {
                Icon(
                    imageVector = AgyIcons.Extension,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.m3_sidecar_empty_cta))
            }
        }
    }
}

@Composable
private fun SidecarSecurityBlockedCard(
    panel: SidecarPanelUiItem,
) {
    val semantic = AgyTheme.semanticColors
    val reasonText = panel.rejectReason?.trim()?.takeIf { it.isNotEmpty() }
        ?: stringResource(R.string.m3_sidecar_blocked_reason_default)

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, semantic.dangerText.copy(alpha = 0.45f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = semantic.dangerContainer,
                    border = BorderStroke(1.dp, semantic.dangerText.copy(alpha = 0.4f)),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.padding(10.dp),
                    ) {
                        Icon(
                            imageVector = AgyIcons.ShieldAlert,
                            contentDescription = null,
                            tint = semantic.dangerText,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.m3_sidecar_blocked_card_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = semantic.dangerText,
                    )
                    if (panel.pluginId.isNotBlank()) {
                        Text(
                            text = stringResource(R.string.m3_sidecar_blocked_plugin_label, panel.pluginId),
                            style = AgyMonoCaptionStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.m3_sidecar_blocked_url_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(8.dp),
                    color = semantic.codeSurface,
                    border = BorderStroke(1.dp, semantic.codeBorder),
                ) {
                    Text(
                        text = panel.entryUrl.ifBlank { stringResource(R.string.m3_sidecar_unknown_url) },
                        style = AgyMonoCaptionStyle,
                        color = semantic.codeText,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.m3_sidecar_blocked_reason_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(8.dp),
                    color = semantic.dangerContainer,
                ) {
                    Text(
                        text = reasonText,
                        style = MaterialTheme.typography.bodySmall,
                        color = semantic.dangerText,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
}

private data class Quadruple<A, B, C, D>(
    val first: A,
    val second: B,
    val third: C,
    val fourth: D,
)

private object SidecarPaneIcons {
    val Close: ImageVector by lazy {
        ImageVector.Builder(
            name = "SidecarClose",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(6.5f, 6.5f)
                lineTo(17.5f, 17.5f)
                moveTo(17.5f, 6.5f)
                lineTo(6.5f, 17.5f)
            }
        }.build()
    }

    val ShieldCheck: ImageVector by lazy {
        ImageVector.Builder(
            name = "SidecarShieldCheck",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 3f)
                lineTo(19f, 6f)
                verticalLineTo(11.5f)
                curveTo(19f, 16.0f, 15.9f, 19.6f, 12f, 21f)
                curveTo(8.1f, 19.6f, 5f, 16.0f, 5f, 11.5f)
                verticalLineTo(6f)
                close()
                moveTo(9f, 12f)
                lineTo(11.2f, 14.2f)
                lineTo(15.5f, 9.8f)
            }
        }.build()
    }
}
