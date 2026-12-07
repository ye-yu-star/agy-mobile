package com.agymobile.ui.components

import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.net.Uri
import android.os.Message
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.agymobile.ui.theme.AgyMonoCaptionStyle
import com.agymobile.ui.theme.AgyTheme
import kotlinx.coroutines.delay

const val OFFICIAL_CLOUD_LINUX_URL = "https://antigravity.google.com"

/**
 * Direct Google sign-in deep link that lands back on the Cloud Linux workspace after login.
 * Used as a one-tap escape hatch when the main SPA stalls at the pre-auth initialization screen.
 */
const val GOOGLE_LOGIN_URL =
    "https://accounts.google.com/ServiceLogin?passive=1209600&continue=https://antigravity.google.com/"

/**
 * Standard desktop Chrome UA used as a mobile fallback / desktop-mode override so Google OAuth and
 * the `boq-jetski` SPA never detect an embedded `wv` WebView and degrade or block sign-in.
 */
const val DESKTOP_CHROME_USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/116.0.0.0 Safari/537.36"

/**
 * Extracts the lowercase URL scheme using plain string parsing (no Android `Uri`), so it is fully
 * unit-testable on the desktop JVM and safe against ICU4C-incompatible regexes.
 */
fun extractUrlScheme(url: String): String? {
    val idx = url.indexOf(':')
    if (idx <= 0) return null
    val scheme = url.substring(0, idx)
    if (scheme.isEmpty() || !scheme[0].isLetter()) return null
    if (!scheme.all { it.isLetterOrDigit() || it == '+' || it == '-' || it == '.' }) return null
    return scheme.lowercase()
}

/**
 * Strict protocol whitelist: only `http://` and `https://` with a non-empty host are permitted.
 * Blocks `file://`, `content://`, `javascript:`, `data:`, `intent:` and every other scheme.
 */
fun isAllowedWebUrl(url: String?): Boolean {
    val trimmed = url?.trim().orEmpty()
    if (trimmed.isEmpty()) return false
    val scheme = extractUrlScheme(trimmed) ?: return false
    if (scheme != "http" && scheme != "https") return false
    val authority = trimmed.substringAfter("://", "").ifEmpty { trimmed.substringAfter(':') }
    val host = authority.substringBefore('/').substringBefore('?').substringBefore('#')
    return host.isNotBlank()
}

/**
 * Validates and normalizes user-entered URLs, strictly permitting only `http://` and `https://`
 * to prevent `file://` or `javascript:` injection inside the embedded WebView.
 */
fun sanitizeBrowserUrl(raw: String): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val withScheme = when {
        trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true) -> trimmed
        trimmed.contains("://") ||
            trimmed.startsWith("javascript:", ignoreCase = true) ||
            trimmed.startsWith("file:", ignoreCase = true) ||
            trimmed.startsWith("data:", ignoreCase = true) ||
            trimmed.startsWith("intent:", ignoreCase = true) ||
            trimmed.startsWith("content:", ignoreCase = true) -> return null
        else -> "https://$trimmed"
    }
    return if (isAllowedWebUrl(withScheme)) withScheme else null
}

/**
 * Strips the embedded `; wv)` WebView marker (and `; wv` variants) from the system default UA so
 * Google's auth endpoints and the antigravity SPA treat this as a normal mobile browser.
 */
fun sanitizeWebViewUserAgent(systemUserAgent: String?): String {
    val ua = systemUserAgent?.trim().orEmpty()
    if (ua.isEmpty()) return DESKTOP_CHROME_USER_AGENT
    return ua
        .replace("; wv)", "")
        .replace("; wv ", " ")
        .replace("; wv", "")
        .trim()
}

/**
 * Returns the safe UA for the current mode: a standard desktop Chrome UA in desktop mode, or the
 * sanitized mobile WebView UA otherwise.
 */
fun buildSafeUserAgent(systemUserAgent: String?, desktopMode: Boolean): String =
    if (desktopMode) DESKTOP_CHROME_USER_AGENT else sanitizeWebViewUserAgent(systemUserAgent)

enum class CloudLinuxPaneMode {
    NATIVE_TERMINAL,
    BUILTIN_BROWSER,
}

/**
 * Dual-mode Cloud Linux host pane with a top segmented pill switching between:
 * 1. [CloudLinuxPaneMode.NATIVE_TERMINAL] (default): native Android PTY running
 *    `libagy.so --remote-agent` via Termux [com.termux.terminal.TerminalSession].
 * 2. [CloudLinuxPaneMode.BUILTIN_BROWSER]: hardened embedded WebView for `antigravity.google.com`
 *    or arbitrary `http(s)://` URLs.
 */
@Composable
fun CloudLinuxHostPane(
    mode: CloudLinuxPaneMode,
    onModeChange: (CloudLinuxPaneMode) -> Unit,
    binaryPath: String?,
    workspacePath: String?,
    envMap: Map<String, String>,
    initialUrl: String = OFFICIAL_CLOUD_LINUX_URL,
    browserTitle: String = "云端 Linux / 内置浏览器",
    onClose: () -> Unit,
    onUrlChanged: (String) -> Unit = {},
    browserTabs: List<BrowserTabUiItem>? = null,
    activeBrowserTabId: String? = null,
    browserBookmarks: List<BrowserBookmarkUiItem>? = null,
    onSelectBrowserTab: ((tabId: String) -> Unit)? = null,
    onNewBrowserTab: ((url: String) -> Unit)? = null,
    onCloseBrowserTab: ((tabId: String) -> Unit)? = null,
    onUpdateBrowserTab: (tabId: String, url: String, title: String) -> Unit = { _, _, _ -> },
    onAddBrowserBookmark: ((title: String, url: String) -> Unit)? = null,
    onRemoveBrowserBookmark: ((bookmarkId: String) -> Unit)? = null,
    webChatRelayFeedback: String? = null,
    onPackContextForWebChat: (() -> Unit)? = null,
    onImportWebChatReply: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxSize()) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            tonalElevation = 2.dp,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                IconButton(
                    onClick = onClose,
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        imageVector = AgyIcons.ArrowBack,
                        contentDescription = stringResource(com.agymobile.R.string.close_cloud_linux_panel),
                        modifier = Modifier.size(18.dp),
                    )
                }

                // Segmented Pill: 原生云端终端 (default) | 内置浏览器
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.weight(1f),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        CloudLinuxModePill(
                            label = stringResource(com.agymobile.R.string.native_cloud_terminal),
                            selected = mode == CloudLinuxPaneMode.NATIVE_TERMINAL,
                            onClick = { onModeChange(CloudLinuxPaneMode.NATIVE_TERMINAL) },
                            modifier = Modifier.weight(1f),
                        )
                        CloudLinuxModePill(
                            label = stringResource(com.agymobile.R.string.builtin_browser),
                            selected = mode == CloudLinuxPaneMode.BUILTIN_BROWSER,
                            onClick = { onModeChange(CloudLinuxPaneMode.BUILTIN_BROWSER) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        HorizontalDivider(color = AgyTheme.semanticColors.subtleDivider)

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when (mode) {
                CloudLinuxPaneMode.NATIVE_TERMINAL -> {
                    NativeCloudLinuxTerminalPane(
                        binaryPath = binaryPath,
                        workspacePath = workspacePath,
                        envMap = envMap,
                        onClose = onClose,
                        showHeaderCloseButton = false,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                CloudLinuxPaneMode.BUILTIN_BROWSER -> {
                    MultiTabBrowserPane(
                        tabs = browserTabs,
                        activeTabId = activeBrowserTabId,
                        bookmarks = browserBookmarks,
                        initialUrl = initialUrl,
                        onSelectTab = onSelectBrowserTab,
                        onNewTab = onNewBrowserTab,
                        onCloseTab = onCloseBrowserTab,
                        onUpdateTab = { tabId, url, title ->
                            onUpdateBrowserTab(tabId, url, title)
                            onUrlChanged(url)
                        },
                        onAddBookmark = onAddBrowserBookmark,
                        onRemoveBookmark = onRemoveBrowserBookmark,
                        onClose = null,
                        webChatRelayFeedback = webChatRelayFeedback,
                        onPackContextForWebChat = onPackContextForWebChat,
                        onImportWebChatReply = onImportWebChatReply,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
}

@Composable
private fun CloudLinuxModePill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (selected) MaterialTheme.colorScheme.primary else androidx.compose.ui.graphics.Color.Transparent,
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = if (selected) {
                    MaterialTheme.colorScheme.onPrimary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Reusable embedded browser / Official Cloud Linux (`antigravity.google.com`) pane.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun CloudLinuxWebViewPane(
    initialUrl: String = OFFICIAL_CLOUD_LINUX_URL,
    title: String = "云端 Linux / 内置浏览器",
    onClose: () -> Unit,
    onUrlChanged: (String) -> Unit = {},
    showHeaderCloseButton: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val safeInitial = remember(initialUrl) {
        sanitizeBrowserUrl(initialUrl) ?: OFFICIAL_CLOUD_LINUX_URL
    }
    val urlSchemeBlocked = stringResource(com.agymobile.R.string.url_scheme_blocked)
    val cannotOpenExternalBrowser = stringResource(com.agymobile.R.string.cannot_open_external_browser)
    val unknownError = stringResource(com.agymobile.R.string.unknown_error)
    val networkError = stringResource(com.agymobile.R.string.network_error)
    val blockedPopupPrefix = stringResource(com.agymobile.R.string.blocked_non_http_popup)
    val blockedNavPrefix = stringResource(com.agymobile.R.string.blocked_non_http_nav)
    val pageLoadFailed = stringResource(com.agymobile.R.string.page_load_failed)
    val pageLoadHttpFailed = stringResource(com.agymobile.R.string.page_load_http_failed)
    val renderProcessCrashed = stringResource(com.agymobile.R.string.render_process_crashed)
    val systemUserAgent = remember(context) {
        runCatching { WebSettings.getDefaultUserAgent(context) }.getOrNull()
    }
    var urlInput by remember(safeInitial) { mutableStateOf(safeInitial) }
    var activeUrl by remember(safeInitial) { mutableStateOf(safeInitial) }
    var loadProgress by remember { mutableIntStateOf(0) }
    var isLoading by remember { mutableStateOf(false) }
    var canGoBack by remember { mutableStateOf(false) }
    var canGoForward by remember { mutableStateOf(false) }
    var errorBanner by remember { mutableStateOf<String?>(null) }
    var slowLoadHintVisible by remember { mutableStateOf(false) }
    var desktopMode by remember { mutableStateOf(false) }
    var webViewInstanceKey by remember { mutableIntStateOf(0) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    val navigateTo: (String) -> Unit = { candidate ->
        val sanitized = sanitizeBrowserUrl(candidate)
        if (sanitized == null) {
            errorBanner = urlSchemeBlocked
        } else {
            errorBanner = null
            slowLoadHintVisible = false
            urlInput = sanitized
            activeUrl = sanitized
            onUrlChanged(sanitized)
            webViewRef?.loadUrl(sanitized)
        }
    }

    val toggleDesktopMode: () -> Unit = {
        desktopMode = !desktopMode
        webViewRef?.settings?.userAgentString = buildSafeUserAgent(systemUserAgent, desktopMode)
        webViewRef?.reload()
    }

    val openInExternalBrowser: () -> Unit = {
        val target = sanitizeBrowserUrl(activeUrl) ?: OFFICIAL_CLOUD_LINUX_URL
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(target))
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        } catch (e: Exception) {
            errorBanner = cannotOpenExternalBrowser.format(e.message ?: unknownError)
        }
    }

    // Show a gentle fallback hint when a page has been loading for more than 10 seconds.
    LaunchedEffect(isLoading) {
        if (isLoading) {
            slowLoadHintVisible = false
            delay(10_000)
            if (isLoading) {
                slowLoadHintVisible = true
            }
        } else {
            slowLoadHintVisible = false
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.stopLoading()
            webViewRef?.onPause()
            webViewRef?.destroy()
            webViewRef = null
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        // Compact browser control header
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            tonalElevation = 1.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    if (showHeaderCloseButton) {
                        IconButton(
                            onClick = onClose,
                            modifier = Modifier.size(40.dp),
                        ) {
                            Icon(
                                imageVector = AgyIcons.ArrowBack,
                                contentDescription = stringResource(com.agymobile.R.string.close_split_browser),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }

                    Text(
                        text = title,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )

                    IconButton(
                        onClick = { webViewRef?.goBack() },
                        enabled = canGoBack,
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = AgyIcons.ArrowBack,
                            contentDescription = stringResource(com.agymobile.R.string.back_nav),
                            modifier = Modifier.size(16.dp),
                        )
                    }

                    IconButton(
                        onClick = { webViewRef?.goForward() },
                        enabled = canGoForward,
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = AgyIcons.ChevronRight,
                            contentDescription = stringResource(com.agymobile.R.string.forward),
                            modifier = Modifier.size(16.dp),
                        )
                    }

                    IconButton(
                        onClick = {
                            errorBanner = null
                            webViewRef?.reload()
                        },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = AgyIcons.Refresh,
                            contentDescription = stringResource(com.agymobile.R.string.refresh),
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }

                // Editable URL bar
                OutlinedTextField(
                    value = urlInput,
                    onValueChange = { urlInput = it },
                    placeholder = { Text(stringResource(com.agymobile.R.string.url_hint), style = AgyMonoCaptionStyle) },
                    singleLine = true,
                    textStyle = AgyMonoCaptionStyle,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { navigateTo(urlInput) }),
                    trailingIcon = {
                        Text(
                            text = stringResource(com.agymobile.R.string.go),
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { navigateTo(urlInput) }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    },
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                )

                // Single-row horizontally scrollable shortcut chip strip.
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ShortcutChip(
                        icon = AgyIcons.Cloud,
                        label = stringResource(com.agymobile.R.string.cloud_linux),
                        highlighted = activeUrl.contains("antigravity.google.com", ignoreCase = true),
                        onClick = { navigateTo(OFFICIAL_CLOUD_LINUX_URL) },
                    )
                    ShortcutChip(
                        icon = AgyIcons.Login,
                        label = stringResource(com.agymobile.R.string.google_login),
                        highlighted = activeUrl.contains("accounts.google.com", ignoreCase = true),
                        onClick = { navigateTo(GOOGLE_LOGIN_URL) },
                    )
                    ShortcutChip(
                        icon = AgyIcons.Smartphone,
                        label = if (desktopMode) {
                            stringResource(com.agymobile.R.string.mobile_mode)
                        } else {
                            stringResource(com.agymobile.R.string.desktop_mode)
                        },
                        highlighted = desktopMode,
                        onClick = toggleDesktopMode,
                    )
                    ShortcutChip(
                        icon = AgyIcons.OpenInBrowser,
                        label = stringResource(com.agymobile.R.string.external_browser),
                        highlighted = false,
                        onClick = openInExternalBrowser,
                    )
                }
            }
        }

        if (isLoading && loadProgress in 1..99) {
            LinearProgressIndicator(
                progress = { loadProgress / 100f },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp),
            )
        } else {
            HorizontalDivider(color = AgyTheme.semanticColors.subtleDivider)
        }

        errorBanner?.let { message ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = AgyTheme.semanticColors.warningContainer,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = message,
                        style = MaterialTheme.typography.labelSmall,
                        color = AgyTheme.semanticColors.warningText,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(com.agymobile.R.string.retry),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = AgyTheme.semanticColors.warningText,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable {
                                errorBanner = null
                                webViewRef?.reload()
                            }
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                    Text(
                        text = stringResource(com.agymobile.R.string.close),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = AgyTheme.semanticColors.warningText,
                        modifier = Modifier.clickable { errorBanner = null },
                    )
                }
            }
        }

        if (slowLoadHintVisible) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = AgyTheme.semanticColors.warningContainer,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(com.agymobile.R.string.slow_load_hint),
                        style = MaterialTheme.typography.labelSmall,
                        color = AgyTheme.semanticColors.warningText,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(com.agymobile.R.string.got_it),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = AgyTheme.semanticColors.warningText,
                        modifier = Modifier.clickable { slowLoadHintVisible = false },
                    )
                }
            }
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            key(webViewInstanceKey) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            // Debug-only WebView inspection (Chrome DevTools).
                            if ((ctx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
                                WebView.setWebContentsDebuggingEnabled(true)
                            }

                            // Full cookie + storage enablement so Google OAuth / SPA auth survives.
                            CookieManager.getInstance().setAcceptCookie(true)
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

                            settings.apply {
                                javaScriptEnabled = true
                                domStorageEnabled = true
                                databaseEnabled = true
                                javaScriptCanOpenWindowsAutomatically = true
                                setSupportMultipleWindows(true)
                                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                cacheMode = WebSettings.LOAD_DEFAULT
                                useWideViewPort = true
                                loadWithOverviewMode = true
                                allowFileAccess = false
                                allowContentAccess = false
                                setSupportZoom(true)
                                builtInZoomControls = true
                                displayZoomControls = false
                                userAgentString = buildSafeUserAgent(systemUserAgent, desktopMode)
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
                                    // Intercept login popups / target="_blank" and replay them in the
                                    // current WebView instead of silently dropping Google OAuth windows.
                                    val transport = resultMsg?.obj as? WebView.WebViewTransport
                                    val mainView = view ?: return false
                                    val tempView = WebView(mainView.context)
                                    tempView.webViewClient = object : WebViewClient() {
                                        override fun onPageStarted(v: WebView?, url: String?, favicon: Bitmap?) {
                                            val target = url ?: return
                                            val sanitized = sanitizeBrowserUrl(target)
                                            if (sanitized != null) {
                                                mainView.post { mainView.loadUrl(sanitized) }
                                            } else {
                                                mainView.post {
                                                    errorBanner = blockedPopupPrefix.format(target)
                                                }
                                            }
                                            transport?.webView = null
                                            v?.destroy()
                                        }
                                    }
                                    transport?.webView = tempView
                                    return true
                                }

                                override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                                    if (consoleMessage?.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                                        Log.w(
                                            "CloudLinuxWebView",
                                            "console error (${consoleMessage.sourceId()}:${consoleMessage.lineNumber()}): ${consoleMessage.message()}",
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
                                    if (isAllowedWebUrl(target)) return false
                                    errorBanner = blockedNavPrefix.format(target)
                                    return true
                                }

                                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                    isLoading = true
                                    if (!url.isNullOrBlank()) {
                                        urlInput = url
                                        activeUrl = url
                                        onUrlChanged(url)
                                    }
                                    canGoBack = view?.canGoBack() == true
                                    canGoForward = view?.canGoForward() == true
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    isLoading = false
                                    canGoBack = view?.canGoBack() == true
                                    canGoForward = view?.canGoForward() == true
                                    CookieManager.getInstance().flush()
                                }

                                override fun onReceivedError(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                    error: WebResourceError?,
                                ) {
                                    if (request?.isForMainFrame == true) {
                                        errorBanner = pageLoadFailed.format(error?.description ?: networkError)
                                    }
                                }

                                override fun onReceivedHttpError(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                    errorResponse: android.webkit.WebResourceResponse?,
                                ) {
                                    if (request?.isForMainFrame == true && (errorResponse?.statusCode ?: 0) >= 400) {
                                        errorBanner =
                                            pageLoadHttpFailed.format(errorResponse?.statusCode, errorResponse?.reasonPhrase.orEmpty())
                                    }
                                }

                                override fun onRenderProcessGone(
                                    view: WebView?,
                                    detail: RenderProcessGoneDetail?,
                                ): Boolean {
                                    // Chromium renderer crashed (`code -1`): rebuild a fresh WebView
                                    // instead of leaving a permanently white/dead surface.
                                    if (view === webViewRef) {
                                        webViewRef = null
                                    }
                                    errorBanner = renderProcessCrashed
                                    view?.destroy()
                                    webViewInstanceKey++
                                    return true
                                }
                            }

                            webViewRef = this
                            loadUrl(safeInitial)
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun ShortcutChip(
    icon: ImageVector,
    label: String,
    highlighted: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        color = if (highlighted) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
            )
        }
    }
}
