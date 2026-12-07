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
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.agymobile.R
import com.agymobile.ui.theme.AgyMonoCaptionStyle
import com.agymobile.ui.theme.AgyTheme
import java.net.URLEncoder
import java.util.UUID

/**
 * Lightweight UI view model representing a single tab in [MultiTabBrowserPane].
 */
data class BrowserTabUiItem(
    val id: String,
    val title: String,
    val url: String,
    val isPinned: Boolean = false,
)

/**
 * Lightweight UI view model representing a saved bookmark in [MultiTabBrowserPane].
 */
data class BrowserBookmarkUiItem(
    val id: String,
    val title: String,
    val url: String,
)

const val DEFAULT_BROWSER_SEARCH_PREFIX = "https://www.google.com/search?q="

enum class BrowserAddressResolutionKind {
    URL,
    SEARCH,
    BLOCKED_SCHEME,
    EMPTY,
}

data class BrowserAddressResolution(
    val kind: BrowserAddressResolutionKind,
    val resolvedUrl: String?,
    val displayQuery: String,
)

/**
 * Resolves raw address-bar text into a safe `http://`/`https://` URL, a search-engine query URL,
 * or a blocked-scheme rejection. Pure JVM helper with zero Android `Uri` or regex dependencies.
 */
fun resolveBrowserAddressInput(
    raw: String,
    searchPrefix: String = DEFAULT_BROWSER_SEARCH_PREFIX,
): BrowserAddressResolution {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) {
        return BrowserAddressResolution(
            kind = BrowserAddressResolutionKind.EMPTY,
            resolvedUrl = null,
            displayQuery = "",
        )
    }

    if (trimmed.startsWith("http://", ignoreCase = true) ||
        trimmed.startsWith("https://", ignoreCase = true)
    ) {
        return if (isAllowedWebUrl(trimmed)) {
            BrowserAddressResolution(
                kind = BrowserAddressResolutionKind.URL,
                resolvedUrl = trimmed,
                displayQuery = trimmed,
            )
        } else {
            BrowserAddressResolution(
                kind = BrowserAddressResolutionKind.BLOCKED_SCHEME,
                resolvedUrl = null,
                displayQuery = trimmed,
            )
        }
    }

    if (trimmed.contains("://")) {
        return BrowserAddressResolution(
            kind = BrowserAddressResolutionKind.BLOCKED_SCHEME,
            resolvedUrl = null,
            displayQuery = trimmed,
        )
    }

    val hasWhitespace = trimmed.any { it.isWhitespace() }
    val colonIdx = trimmed.indexOf(':')
    if (!hasWhitespace && colonIdx > 0) {
        val beforeColon = trimmed.substring(0, colonIdx)
        val afterColon = trimmed.substring(colonIdx + 1)
        val isHostWithPort = isLikelyHostPort(beforeColon, afterColon)
        if (!isHostWithPort && extractUrlScheme(trimmed) != null) {
            return BrowserAddressResolution(
                kind = BrowserAddressResolutionKind.BLOCKED_SCHEME,
                resolvedUrl = null,
                displayQuery = trimmed,
            )
        }
    }

    if (!hasWhitespace) {
        val authority = trimmed.substringBefore('/').substringBefore('?').substringBefore('#')
        val hostOnly = authority.substringBefore(':').lowercase()
        if (isLoopbackHost(hostOnly)) {
            val candidate = "http://$trimmed"
            if (isAllowedWebUrl(candidate)) {
                return BrowserAddressResolution(
                    kind = BrowserAddressResolutionKind.URL,
                    resolvedUrl = candidate,
                    displayQuery = trimmed,
                )
            }
        } else if (isLikelyDomainOrIpHost(hostOnly)) {
            val candidate = "https://$trimmed"
            if (isAllowedWebUrl(candidate)) {
                return BrowserAddressResolution(
                    kind = BrowserAddressResolutionKind.URL,
                    resolvedUrl = candidate,
                    displayQuery = trimmed,
                )
            }
        }
    }

    val encoded = URLEncoder.encode(trimmed, "UTF-8")
    return BrowserAddressResolution(
        kind = BrowserAddressResolutionKind.SEARCH,
        resolvedUrl = "$searchPrefix$encoded",
        displayQuery = trimmed,
    )
}

/**
 * Extracts a concise host label for tab chips and bookmark rows without using Android `Uri`.
 */
fun extractDisplayHost(url: String): String {
    val trimmed = url.trim()
    if (trimmed.isEmpty()) return ""
    val withoutScheme = when {
        trimmed.startsWith("https://", ignoreCase = true) -> trimmed.substring("https://".length)
        trimmed.startsWith("http://", ignoreCase = true) -> trimmed.substring("http://".length)
        else -> trimmed
    }
    return withoutScheme
        .substringBefore('/')
        .substringBefore('?')
        .substringBefore('#')
        .ifBlank { trimmed }
}

private fun isLoopbackHost(hostLower: String): Boolean =
    hostLower == "localhost" || hostLower == "127.0.0.1"

private fun isLikelyHostPort(beforeColon: String, afterColon: String): Boolean {
    if (beforeColon.isEmpty() || afterColon.isEmpty()) return false
    val portSegment = afterColon.substringBefore('/').substringBefore('?').substringBefore('#')
    if (portSegment.isEmpty() || !portSegment.all { it.isDigit() }) return false
    val port = portSegment.toIntOrNull() ?: return false
    if (port !in 1..65535) return false
    val hostLower = beforeColon.lowercase()
    return isLoopbackHost(hostLower) || isLikelyDomainOrIpHost(hostLower)
}

private fun isLikelyDomainOrIpHost(hostLower: String): Boolean {
    if (hostLower.isEmpty()) return false
    if (!hostLower.contains('.')) return false
    if (hostLower.startsWith('.') || hostLower.endsWith('.') || hostLower.contains("..")) return false
    val labels = hostLower.split('.')
    if (labels.any { it.isEmpty() }) return false
    val allValidChars = labels.all { label ->
        label.all { ch -> ch.isLetterOrDigit() || ch == '-' } &&
            !label.startsWith('-') &&
            !label.endsWith('-')
    }
    if (!allValidChars) return false
    val tld = labels.last()
    val isIpv4 = labels.size == 4 && labels.all { seg -> seg.toIntOrNull()?.let { it in 0..255 } == true }
    return isIpv4 || (tld.length >= 2 && tld.all { it.isLetter() })
}

/**
 * Hardened multi-tab embedded browser pane adhering to `docs/DESIGN.md` (Precision Zinc/Slate +
 * Mineral Teal). Reuses the hardened WebView helpers from `CloudLinuxWebViewPane` (third-party
 * cookies + flush, `; wv)` UA sanitization, popup takeover, renderer crash recovery, and strict
 * `http/https` protocol whitelist) and provides full local state fallback when managed tab/bookmark
 * lists are not passed by the host.
 */
@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun MultiTabBrowserPane(
    tabs: List<BrowserTabUiItem>? = null,
    activeTabId: String? = null,
    bookmarks: List<BrowserBookmarkUiItem>? = null,
    initialUrl: String = OFFICIAL_CLOUD_LINUX_URL,
    onSelectTab: ((tabId: String) -> Unit)? = null,
    onNewTab: ((url: String) -> Unit)? = null,
    onCloseTab: ((tabId: String) -> Unit)? = null,
    onUpdateTab: (tabId: String, url: String, title: String) -> Unit = { _, _, _ -> },
    onAddBookmark: ((title: String, url: String) -> Unit)? = null,
    onRemoveBookmark: ((bookmarkId: String) -> Unit)? = null,
    onClose: (() -> Unit)? = null,
    showWebChatRelayBar: Boolean = true,
    webChatRelayFeedback: String? = null,
    onPackContextForWebChat: (() -> Unit)? = null,
    onImportWebChatReply: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val semantic = AgyTheme.semanticColors
    val safeInitial = remember(initialUrl) {
        sanitizeBrowserUrl(initialUrl) ?: OFFICIAL_CLOUD_LINUX_URL
    }

    // Localized strings captured for WebView callbacks (avoiding hardcoded text).
    val untitledTabLabel = stringResource(R.string.m2_browser_untitled_tab)
    val blockedSchemeMsg = stringResource(R.string.m2_browser_blocked_scheme)
    val blockedNavFmt = stringResource(R.string.m2_browser_blocked_nav)
    val blockedPopupFmt = stringResource(R.string.m2_browser_blocked_popup)
    val loadFailedFmt = stringResource(R.string.m2_browser_load_failed)
    val httpErrorFmt = stringResource(R.string.m2_browser_http_error)
    val renderCrashedMsg = stringResource(R.string.m2_browser_render_crashed)
    val externalFailedFmt = stringResource(R.string.m2_browser_external_failed)
    val networkErrorLabel = stringResource(R.string.m2_browser_network_error)
    val unknownErrorLabel = stringResource(R.string.m2_browser_unknown_error)

    // Local fallback state for standalone usage / preview before host persistence is wired.
    var localTabs by remember(safeInitial) {
        mutableStateOf(
            listOf(
                BrowserTabUiItem(
                    id = "tab-local-1",
                    title = extractDisplayHost(safeInitial).ifBlank { untitledTabLabel },
                    url = safeInitial,
                ),
            ),
        )
    }
    var localActiveTabId by remember(safeInitial) { mutableStateOf("tab-local-1") }
    var localBookmarks by remember { mutableStateOf<List<BrowserBookmarkUiItem>>(emptyList()) }

    val effectiveTabs = remember(tabs, localTabs, safeInitial, untitledTabLabel) {
        when {
            tabs != null && tabs.isNotEmpty() -> tabs
            tabs != null -> listOf(
                BrowserTabUiItem(
                    id = "tab-fallback",
                    title = extractDisplayHost(safeInitial).ifBlank { untitledTabLabel },
                    url = safeInitial,
                ),
            )
            else -> localTabs
        }
    }
    val effectiveActiveTab = remember(effectiveTabs, activeTabId, localActiveTabId, tabs) {
        val desiredId = if (tabs != null) activeTabId else localActiveTabId
        effectiveTabs.firstOrNull { it.id == desiredId } ?: effectiveTabs.first()
    }
    val effectiveBookmarks = bookmarks ?: localBookmarks

    val latestActiveTab by rememberUpdatedState(effectiveActiveTab)
    val latestOnUpdateTab by rememberUpdatedState(onUpdateTab)

    val handleSelectTab: (String) -> Unit = { tabId ->
        if (onSelectTab != null) {
            onSelectTab(tabId)
        } else {
            localActiveTabId = tabId
        }
    }

    val handleNewTab: (String) -> Unit = { targetUrl ->
        val safeUrl = sanitizeBrowserUrl(targetUrl) ?: OFFICIAL_CLOUD_LINUX_URL
        if (onNewTab != null) {
            onNewTab(safeUrl)
        } else {
            val newId = "tab-${UUID.randomUUID().toString().take(8)}"
            val newTab = BrowserTabUiItem(
                id = newId,
                title = extractDisplayHost(safeUrl).ifBlank { untitledTabLabel },
                url = safeUrl,
            )
            localTabs = localTabs + newTab
            localActiveTabId = newId
        }
    }

    val handleCloseTab: (String) -> Unit = { tabId ->
        if (onCloseTab != null) {
            onCloseTab(tabId)
        } else {
            val remaining = localTabs.filterNot { it.id == tabId }
            if (remaining.isEmpty()) {
                val freshId = "tab-${UUID.randomUUID().toString().take(8)}"
                localTabs = listOf(
                    BrowserTabUiItem(
                        id = freshId,
                        title = extractDisplayHost(OFFICIAL_CLOUD_LINUX_URL).ifBlank { untitledTabLabel },
                        url = OFFICIAL_CLOUD_LINUX_URL,
                    ),
                )
                localActiveTabId = freshId
            } else {
                localTabs = remaining
                if (localActiveTabId == tabId) {
                    localActiveTabId = remaining.last().id
                }
            }
        }
    }

    val syncTabMetadata: (tabId: String, url: String, title: String) -> Unit = { tabId, url, title ->
        val cleanTitle = title.trim().ifBlank { extractDisplayHost(url).ifBlank { untitledTabLabel } }
        if (tabs == null) {
            localTabs = localTabs.map { tab ->
                if (tab.id == tabId) tab.copy(url = url, title = cleanTitle) else tab
            }
        }
        latestOnUpdateTab(tabId, url, cleanTitle)
    }

    val latestSyncTabMetadata by rememberUpdatedState(syncTabMetadata)
    val latestHandleNewTab by rememberUpdatedState(handleNewTab)

    val systemUserAgent = remember(context) {
        runCatching { WebSettings.getDefaultUserAgent(context) }.getOrNull()
    }

    var urlInput by remember { mutableStateOf(effectiveActiveTab.url) }
    var activeUrl by remember { mutableStateOf(effectiveActiveTab.url) }
    var activeTitle by remember { mutableStateOf(effectiveActiveTab.title) }
    var loadProgress by remember { mutableIntStateOf(0) }
    var isLoading by remember { mutableStateOf(false) }
    var canGoBack by remember { mutableStateOf(false) }
    var canGoForward by remember { mutableStateOf(false) }
    var desktopMode by remember { mutableStateOf(false) }
    var errorBanner by remember { mutableStateOf<String?>(null) }
    var showBookmarksSheet by remember { mutableStateOf(false) }
    var webViewInstanceKey by remember { mutableIntStateOf(0) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var lastRequestedTabId by remember { mutableStateOf(effectiveActiveTab.id) }
    var lastLoadedUrl by remember { mutableStateOf(effectiveActiveTab.url) }

    val currentBookmark = remember(effectiveBookmarks, activeUrl) {
        effectiveBookmarks.firstOrNull { it.url.equals(activeUrl, ignoreCase = true) }
    }

    val navigateToInput: (String) -> Unit = { candidate ->
        val resolution = resolveBrowserAddressInput(candidate)
        when (resolution.kind) {
            BrowserAddressResolutionKind.EMPTY -> Unit
            BrowserAddressResolutionKind.BLOCKED_SCHEME -> {
                errorBanner = blockedSchemeMsg
            }
            BrowserAddressResolutionKind.URL,
            BrowserAddressResolutionKind.SEARCH -> {
                val target = resolution.resolvedUrl
                if (target != null) {
                    errorBanner = null
                    urlInput = target
                    activeUrl = target
                    lastLoadedUrl = target
                    syncTabMetadata(latestActiveTab.id, target, extractDisplayHost(target))
                    webViewRef?.loadUrl(target)
                }
            }
        }
    }

    val toggleBookmark: () -> Unit = {
        val existing = currentBookmark
        if (existing != null) {
            if (onRemoveBookmark != null) {
                onRemoveBookmark(existing.id)
            } else {
                localBookmarks = localBookmarks.filterNot { it.id == existing.id }
            }
        } else {
            val safeTarget = sanitizeBrowserUrl(activeUrl)
            if (safeTarget != null) {
                val label = activeTitle.ifBlank { extractDisplayHost(safeTarget).ifBlank { untitledTabLabel } }
                if (onAddBookmark != null) {
                    onAddBookmark(label, safeTarget)
                } else {
                    val item = BrowserBookmarkUiItem(
                        id = "bm-${UUID.randomUUID().toString().take(8)}",
                        title = label,
                        url = safeTarget,
                    )
                    localBookmarks = listOf(item) + localBookmarks
                }
            }
        }
    }

    val toggleDesktopMode: () -> Unit = {
        desktopMode = !desktopMode
        webViewRef?.settings?.userAgentString = buildSafeUserAgent(systemUserAgent, desktopMode)
        webViewRef?.reload()
    }

    val openExternalBrowser: () -> Unit = {
        val target = sanitizeBrowserUrl(activeUrl) ?: OFFICIAL_CLOUD_LINUX_URL
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(target)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            errorBanner = externalFailedFmt.format(e.message ?: unknownErrorLabel)
        }
    }

    // Smoothly load corresponding tab URL when the user switches tabs.
    LaunchedEffect(effectiveActiveTab.id, effectiveActiveTab.url) {
        val targetUrl = sanitizeBrowserUrl(effectiveActiveTab.url) ?: OFFICIAL_CLOUD_LINUX_URL
        val tabSwitched = effectiveActiveTab.id != lastRequestedTabId
        val urlChangedExternally = !targetUrl.equals(lastLoadedUrl, ignoreCase = true)
        if (tabSwitched || urlChangedExternally) {
            lastRequestedTabId = effectiveActiveTab.id
            lastLoadedUrl = targetUrl
            errorBanner = null
            urlInput = targetUrl
            activeUrl = targetUrl
            activeTitle = effectiveActiveTab.title
            val currentViewUrl = webViewRef?.url
            if (webViewRef != null && !targetUrl.equals(currentViewUrl, ignoreCase = true)) {
                webViewRef?.loadUrl(targetUrl)
            }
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
        // 1. Top horizontally scrollable multi-tab strip + fixed "+" button
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (onClose != null) {
                    IconButton(
                        onClick = onClose,
                        modifier = Modifier.size(44.dp),
                    ) {
                        Icon(
                            imageVector = AgyIcons.ArrowBack,
                            contentDescription = stringResource(R.string.m2_browser_close_pane),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                LazyRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    contentPadding = PaddingValues(horizontal = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    items(
                        items = effectiveTabs,
                        key = { it.id },
                    ) { tab ->
                        BrowserTabChip(
                            tab = tab,
                            active = tab.id == effectiveActiveTab.id,
                            fallbackTitle = untitledTabLabel,
                            onSelect = { handleSelectTab(tab.id) },
                            onClose = { handleCloseTab(tab.id) },
                        )
                    }
                }

                IconButton(
                    onClick = { handleNewTab(OFFICIAL_CLOUD_LINUX_URL) },
                    modifier = Modifier.size(44.dp),
                ) {
                    Icon(
                        imageVector = AgyIcons.Plus,
                        contentDescription = stringResource(R.string.m2_browser_new_tab),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        HorizontalDivider(color = semantic.subtleDivider)

        // 2. Compact address bar + action toolbar
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OutlinedTextField(
                    value = urlInput,
                    onValueChange = { urlInput = it },
                    placeholder = {
                        Text(
                            text = stringResource(R.string.m2_browser_address_hint),
                            style = AgyMonoCaptionStyle,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    singleLine = true,
                    textStyle = AgyMonoCaptionStyle,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { navigateToInput(urlInput) }),
                    trailingIcon = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            IconButton(
                                onClick = toggleBookmark,
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(
                                    imageVector = if (currentBookmark != null) {
                                        BrowserPaneIcons.StarFilled
                                    } else {
                                        BrowserPaneIcons.StarOutline
                                    },
                                    contentDescription = if (currentBookmark != null) {
                                        stringResource(R.string.m2_browser_bookmark_remove)
                                    } else {
                                        stringResource(R.string.m2_browser_bookmark_add)
                                    },
                                    tint = if (currentBookmark != null) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            Text(
                                text = stringResource(R.string.m2_browser_go),
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { navigateToInput(urlInput) }
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                            )
                        }
                    },
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    BrowserToolbarIconAction(
                        icon = AgyIcons.ArrowBack,
                        contentDescription = stringResource(R.string.m2_browser_back),
                        enabled = canGoBack,
                        onClick = { webViewRef?.goBack() },
                    )
                    BrowserToolbarIconAction(
                        icon = AgyIcons.ChevronRight,
                        contentDescription = stringResource(R.string.m2_browser_forward),
                        enabled = canGoForward,
                        onClick = { webViewRef?.goForward() },
                    )
                    BrowserToolbarIconAction(
                        icon = AgyIcons.Refresh,
                        contentDescription = stringResource(R.string.m2_browser_refresh),
                        enabled = true,
                        onClick = {
                            errorBanner = null
                            webViewRef?.reload()
                        },
                    )
                    BrowserToolbarPill(
                        icon = AgyIcons.Smartphone,
                        label = if (desktopMode) {
                            stringResource(R.string.m2_browser_mobile_ua)
                        } else {
                            stringResource(R.string.m2_browser_desktop_ua)
                        },
                        highlighted = desktopMode,
                        onClick = toggleDesktopMode,
                    )
                    BrowserToolbarPill(
                        icon = BrowserPaneIcons.BookmarkList,
                        label = if (effectiveBookmarks.isEmpty()) {
                            stringResource(R.string.m2_browser_bookmarks)
                        } else {
                            stringResource(R.string.m2_browser_bookmarks_count, effectiveBookmarks.size)
                        },
                        highlighted = showBookmarksSheet,
                        onClick = { showBookmarksSheet = true },
                    )
                    BrowserToolbarPill(
                        icon = AgyIcons.OpenInBrowser,
                        label = stringResource(R.string.m2_browser_open_external),
                        highlighted = false,
                        onClick = openExternalBrowser,
                    )
                }
            }
        }

        // 3. Linear progress indicator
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

        // 4. Main-frame error diagnostic banner
        errorBanner?.let { message ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = semantic.warningContainer,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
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
                        text = stringResource(R.string.m2_browser_retry),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = semantic.warningText,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable {
                                errorBanner = null
                                webViewRef?.reload()
                            }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                    Text(
                        text = stringResource(R.string.m2_browser_dismiss),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = semantic.warningText,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { errorBanner = null }
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                    )
                }
            }
        }

        // 5. Hardened embedded WebView (reuses CloudLinuxWebViewPane security helpers)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            key(webViewInstanceKey) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            if ((ctx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
                                WebView.setWebContentsDebuggingEnabled(true)
                            }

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

                                override fun onReceivedTitle(view: WebView?, title: String?) {
                                    val cleanTitle = title?.trim().orEmpty()
                                    if (cleanTitle.isNotEmpty()) {
                                        activeTitle = cleanTitle
                                        val currentUrl = view?.url?.takeIf { isAllowedWebUrl(it) } ?: activeUrl
                                        latestSyncTabMetadata(latestActiveTab.id, currentUrl, cleanTitle)
                                    }
                                }

                                override fun onCreateWindow(
                                    view: WebView?,
                                    isDialog: Boolean,
                                    isUserGesture: Boolean,
                                    resultMsg: Message?,
                                ): Boolean {
                                    val transport = resultMsg?.obj as? WebView.WebViewTransport
                                    val mainView = view ?: return false
                                    val tempView = WebView(mainView.context)
                                    tempView.webViewClient = object : WebViewClient() {
                                        override fun onPageStarted(v: WebView?, url: String?, favicon: Bitmap?) {
                                            val target = url ?: return
                                            val sanitized = sanitizeBrowserUrl(target)
                                            if (sanitized != null) {
                                                mainView.post {
                                                    if (isDialog) {
                                                        mainView.loadUrl(sanitized)
                                                    } else {
                                                        latestHandleNewTab(sanitized)
                                                    }
                                                }
                                            } else {
                                                mainView.post {
                                                    errorBanner = blockedPopupFmt.format(target)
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
                                            "MultiTabBrowser",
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
                                    errorBanner = blockedNavFmt.format(target)
                                    return true
                                }

                                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                    isLoading = true
                                    if (!url.isNullOrBlank() && isAllowedWebUrl(url)) {
                                        urlInput = url
                                        activeUrl = url
                                        lastLoadedUrl = url
                                        val pageTitle = view?.title?.takeIf { it.isNotBlank() }
                                            ?: extractDisplayHost(url)
                                        activeTitle = pageTitle
                                        latestSyncTabMetadata(latestActiveTab.id, url, pageTitle)
                                    }
                                    canGoBack = view?.canGoBack() == true
                                    canGoForward = view?.canGoForward() == true
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    isLoading = false
                                    canGoBack = view?.canGoBack() == true
                                    canGoForward = view?.canGoForward() == true
                                    if (!url.isNullOrBlank() && isAllowedWebUrl(url)) {
                                        val finalTitle = view?.title?.takeIf { it.isNotBlank() }
                                            ?: extractDisplayHost(url)
                                        activeTitle = finalTitle
                                        latestSyncTabMetadata(latestActiveTab.id, url, finalTitle)
                                    }
                                    CookieManager.getInstance().flush()
                                }

                                override fun onReceivedError(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                    error: WebResourceError?,
                                ) {
                                    if (request?.isForMainFrame == true) {
                                        errorBanner = loadFailedFmt.format(error?.description ?: networkErrorLabel)
                                    }
                                }

                                override fun onReceivedHttpError(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                    errorResponse: WebResourceResponse?,
                                ) {
                                    if (request?.isForMainFrame == true && (errorResponse?.statusCode ?: 0) >= 400) {
                                        errorBanner = httpErrorFmt.format(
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
                                    errorBanner = renderCrashedMsg
                                    view?.destroy()
                                    webViewInstanceKey++
                                    return true
                                }
                            }

                            webViewRef = this
                            val bootUrl = sanitizeBrowserUrl(latestActiveTab.url) ?: OFFICIAL_CLOUD_LINUX_URL
                            lastLoadedUrl = bootUrl
                            loadUrl(bootUrl)
                        }
                    },
                )
            }

            if (showWebChatRelayBar) {
                WebChatRelayBar(
                    currentUrl = activeUrl,
                    onOpenProviderUrl = { provider ->
                        navigateToInput(provider.url)
                    },
                    onPackContextToClipboard = { onPackContextForWebChat?.invoke() },
                    onImportClipboardReply = { onImportWebChatReply?.invoke() },
                    statusFeedback = webChatRelayFeedback,
                    isPackEnabled = onPackContextForWebChat != null,
                    isImportEnabled = onImportWebChatReply != null,
                )
            }
        }
    }

    if (showBookmarksSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showBookmarksSheet = false },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            BookmarksSheetContent(
                bookmarks = effectiveBookmarks,
                isCurrentBookmarked = currentBookmark != null,
                onBookmarkCurrent = {
                    toggleBookmark()
                },
                onOpenBookmark = { bookmark ->
                    showBookmarksSheet = false
                    navigateToInput(bookmark.url)
                },
                onOpenBookmarkInNewTab = { bookmark ->
                    showBookmarksSheet = false
                    handleNewTab(bookmark.url)
                },
                onDeleteBookmark = { bookmarkId ->
                    if (onRemoveBookmark != null) {
                        onRemoveBookmark(bookmarkId)
                    } else {
                        localBookmarks = localBookmarks.filterNot { it.id == bookmarkId }
                    }
                },
            )
        }
    }
}

@Composable
private fun BrowserTabChip(
    tab: BrowserTabUiItem,
    active: Boolean,
    fallbackTitle: String,
    onSelect: () -> Unit,
    onClose: () -> Unit,
) {
    val containerColor = if (active) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val borderColor = if (active) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }
    val contentColor = if (active) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val displayTitle = tab.title.ifBlank { extractDisplayHost(tab.url).ifBlank { fallbackTitle } }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier
            .widthIn(min = 104.dp, max = 188.dp)
            .defaultMinSize(minHeight = 36.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onSelect),
    ) {
        Row(
            modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = if (tab.isPinned) AgyIcons.Pin else BrowserPaneIcons.Globe,
                contentDescription = null,
                tint = if (active) MaterialTheme.colorScheme.primary else contentColor,
                modifier = Modifier.size(13.dp),
            )
            Text(
                text = displayTitle,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (!tab.isPinned) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(onClick = onClose),
                ) {
                    Icon(
                        imageVector = BrowserPaneIcons.Close,
                        contentDescription = stringResource(R.string.m2_browser_close_tab),
                        tint = contentColor,
                        modifier = Modifier.size(13.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun BrowserToolbarIconAction(
    icon: ImageVector,
    contentDescription: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .defaultMinSize(minWidth = 40.dp, minHeight = 36.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = if (enabled) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                },
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
private fun BrowserToolbarPill(
    icon: ImageVector,
    label: String,
    highlighted: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (highlighted) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        border = BorderStroke(
            1.dp,
            if (highlighted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        ),
        modifier = Modifier
            .defaultMinSize(minHeight = 36.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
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
                color = if (highlighted) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

@Composable
private fun BookmarksSheetContent(
    bookmarks: List<BrowserBookmarkUiItem>,
    isCurrentBookmarked: Boolean,
    onBookmarkCurrent: () -> Unit,
    onOpenBookmark: (BrowserBookmarkUiItem) -> Unit,
    onOpenBookmarkInNewTab: (BrowserBookmarkUiItem) -> Unit,
    onDeleteBookmark: (String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (bookmarks.isEmpty()) {
                    stringResource(R.string.m2_browser_bookmarks)
                } else {
                    stringResource(R.string.m2_browser_bookmarks_count, bookmarks.size)
                },
                style = MaterialTheme.typography.titleMedium,
            )
            if (!isCurrentBookmarked) {
                Button(
                    onClick = onBookmarkCurrent,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = stringResource(R.string.m2_browser_bookmark_current),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }

        if (bookmarks.isEmpty()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Text(
                    text = stringResource(R.string.m2_browser_bookmarks_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(14.dp),
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(
                    items = bookmarks,
                    key = { it.id },
                ) { bookmark ->
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onOpenBookmark(bookmark) },
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = BrowserPaneIcons.Globe,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp),
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = bookmark.title.ifBlank { extractDisplayHost(bookmark.url) },
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = bookmark.url,
                                    style = AgyMonoCaptionStyle,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            IconButton(
                                onClick = { onOpenBookmarkInNewTab(bookmark) },
                                modifier = Modifier.size(40.dp),
                            ) {
                                Icon(
                                    imageVector = AgyIcons.Plus,
                                    contentDescription = stringResource(R.string.m2_browser_open_in_new_tab),
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            IconButton(
                                onClick = { onDeleteBookmark(bookmark.id) },
                                modifier = Modifier.size(40.dp),
                            ) {
                                Icon(
                                    imageVector = AgyIcons.Trash,
                                    contentDescription = stringResource(R.string.m2_browser_delete_bookmark),
                                    tint = AgyTheme.semanticColors.dangerText,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private object BrowserPaneIcons {

    val Close: ImageVector by lazy {
        browserStrokeIcon("BrowserClose") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(6f, 6f)
                lineTo(18f, 18f)
                moveTo(18f, 6f)
                lineTo(6f, 18f)
            }
        }
    }

    val Globe: ImageVector by lazy {
        browserStrokeIcon("BrowserGlobe") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 3.5f)
                curveTo(16.69f, 3.5f, 20.5f, 7.31f, 20.5f, 12f)
                curveTo(20.5f, 16.69f, 16.69f, 20.5f, 12f, 20.5f)
                curveTo(7.31f, 20.5f, 3.5f, 16.69f, 3.5f, 12f)
                curveTo(3.5f, 7.31f, 7.31f, 3.5f, 12f, 3.5f)
                close()
                moveTo(3.5f, 12f)
                horizontalLineTo(20.5f)
                moveTo(12f, 3.5f)
                curveTo(14.3f, 6f, 15.5f, 9f, 15.5f, 12f)
                curveTo(15.5f, 15f, 14.3f, 18f, 12f, 20.5f)
                moveTo(12f, 3.5f)
                curveTo(9.7f, 6f, 8.5f, 9f, 8.5f, 12f)
                curveTo(8.5f, 15f, 9.7f, 18f, 12f, 20.5f)
            }
        }
    }

    val StarOutline: ImageVector by lazy {
        browserStrokeIcon("BrowserStarOutline") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 3.5f)
                lineTo(14.7f, 9f)
                lineTo(20.8f, 9.9f)
                lineTo(16.4f, 14.1f)
                lineTo(17.4f, 20.2f)
                lineTo(12f, 17.3f)
                lineTo(6.6f, 20.2f)
                lineTo(7.6f, 14.1f)
                lineTo(3.2f, 9.9f)
                lineTo(9.3f, 9f)
                close()
            }
        }
    }

    val StarFilled: ImageVector by lazy {
        browserStrokeIcon("BrowserStarFilled") {
            path(
                fill = SolidColor(Color.Black),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.2f,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 3.5f)
                lineTo(14.7f, 9f)
                lineTo(20.8f, 9.9f)
                lineTo(16.4f, 14.1f)
                lineTo(17.4f, 20.2f)
                lineTo(12f, 17.3f)
                lineTo(6.6f, 20.2f)
                lineTo(7.6f, 14.1f)
                lineTo(3.2f, 9.9f)
                lineTo(9.3f, 9f)
                close()
            }
        }
    }

    val BookmarkList: ImageVector by lazy {
        browserStrokeIcon("BrowserBookmarkList") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(6.5f, 4f)
                horizontalLineTo(17.5f)
                verticalLineTo(20f)
                lineTo(12f, 16.2f)
                lineTo(6.5f, 20f)
                close()
            }
        }
    }

    private inline fun browserStrokeIcon(
        name: String,
        block: ImageVector.Builder.() -> Unit,
    ): ImageVector = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply(block).build()
}
