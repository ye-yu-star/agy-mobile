package com.agymobile.mcp.device

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.RequiresApi
import com.agymobile.contract.DeviceUiNode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.ref.WeakReference
import java.net.NetworkInterface
import java.time.Instant
import java.util.Base64
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@Serializable
data class ScreenshotPayload(
    val base64Jpeg: String,
    val filePath: String,
    val width: Int,
    val height: Int,
    val sizeBytes: Long,
)

@Serializable
data class TapMatchResult(
    val matchedText: String,
    val viewId: String,
    val className: String,
    val x: Int,
    val y: Int,
    val usedParentClickable: Boolean,
)

@Serializable
data class ScrollFindResult(
    val found: Boolean,
    val scrollsPerformed: Int,
    val direction: String,
    val matchedNode: DeviceUiNode? = null,
)

@Serializable
data class WaitForTextResult(
    val found: Boolean,
    val elapsedMs: Long,
    val matchedNode: DeviceUiNode? = null,
)

@Serializable
data class DeviceContextSnapshot(
    val timestampMs: Long,
    val isoTime: String,
    val foregroundPackage: String,
    val screenWidthPx: Int,
    val screenHeightPx: Int,
    val densityDpi: Int,
    val density: Float,
    val batteryLevelPct: Int,
    val isCharging: Boolean,
    val networkType: String,
    val isNetworkConnected: Boolean,
    val isScreenLocked: Boolean,
    val isScreenInteractive: Boolean,
    val accessibilityConnected: Boolean,
)

@Serializable
data class LaunchableAppInfo(
    val packageName: String,
    val appName: String,
    val isSystemApp: Boolean = false,
)

/**
 * Singleton bridge exposing live [AgyAccessibilityService] connection state and strictly scoped,
 * compliant Android accessibility operations.
 *
 * Security & lifecycle invariants:
 * - Never holds a strong reference to the [AccessibilityService] beyond its bound lifetime;
 *   [detach] immediately clears the reference and foreground package on `onUnbind` and `onDestroy`.
 * - Password nodes are explicitly flagged (`isPassword = true`) and their text is redacted to `""`
 *   when capturing UI trees.
 * - [inputTextIntoFocusedNode] refuses to write into any focused node where `isPassword == true`.
 * - [performNamedGlobalAction] enforces the strict allowlist (`BACK`, `HOME`, `RECENTS`, `NOTIFICATIONS`).
 */
object DeviceAccessibilityBridge {

    private val lock = Any()
    private var serviceRef: WeakReference<AgyAccessibilityService>? = null
    private val handOverlay = DeviceHandOverlay()

    @Volatile
    private var showHandOverlayEnabled: Boolean = true

    @Volatile
    private var lastForegroundPackage: String = ""

    private val _connectedFlow = MutableStateFlow(false)
    val connectedFlow: StateFlow<Boolean> = _connectedFlow.asStateFlow()

    fun setShowHandOverlay(enabled: Boolean) {
        showHandOverlayEnabled = enabled
        if (!enabled) {
            handOverlay.dismissAll(currentService())
        }
    }

    fun isShowHandOverlayEnabled(): Boolean = showHandOverlayEnabled

    internal fun attach(service: AgyAccessibilityService) {
        synchronized(lock) {
            serviceRef = WeakReference(service)
            _connectedFlow.value = true
        }
    }

    internal fun detach(service: AgyAccessibilityService) {
        handOverlay.dismissAll(service)
        synchronized(lock) {
            val current = serviceRef?.get()
            if (current == null || current === service) {
                serviceRef = null
                lastForegroundPackage = ""
                _connectedFlow.value = false
            }
        }
    }

    internal fun updateForegroundPackage(packageName: String?) {
        val cleaned = packageName?.trim().orEmpty()
        if (cleaned.isNotEmpty()) {
            lastForegroundPackage = cleaned
        }
    }

    fun isConnected(): Boolean = synchronized(lock) {
        val alive = serviceRef?.get() != null
        if (!alive && _connectedFlow.value) {
            _connectedFlow.value = false
        }
        alive
    }

    private fun currentService(): AgyAccessibilityService? = synchronized(lock) {
        val svc = serviceRef?.get()
        if (svc == null && _connectedFlow.value) {
            _connectedFlow.value = false
        }
        svc
    }

    fun currentForegroundPackage(): String {
        val service = currentService() ?: return ""
        val root = runCatching { service.rootInActiveWindow }.getOrNull()
        if (root != null) {
            try {
                val pkg = root.packageName?.toString()?.trim().orEmpty()
                if (pkg.isNotEmpty()) {
                    lastForegroundPackage = pkg
                    return pkg
                }
            } finally {
                safeRecycle(root)
            }
        }
        return lastForegroundPackage
    }

    fun isFocusedNodePassword(): Boolean {
        val service = currentService() ?: return false
        val focused = runCatching {
            service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        }.getOrNull() ?: return false
        return try {
            focused.isPassword
        } finally {
            safeRecycle(focused)
        }
    }

    fun captureUiTree(maxNodes: Int = DEFAULT_MAX_NODES): Result<List<DeviceUiNode>> {
        val service = currentService()
            ?: return Result.failure(IllegalStateException("AccessibilityService is not connected."))
        val effectiveMax = maxNodes.coerceIn(1, HARD_MAX_NODES)
        val root = runCatching { service.rootInActiveWindow }.getOrNull()
            ?: return Result.failure(IllegalStateException("No active accessibility window is available."))

        val collected = ArrayList<DeviceUiNode>(minOf(effectiveMax, 64))
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.addLast(root)

        return try {
            var index = 0
            while (queue.isNotEmpty() && collected.size < effectiveMax) {
                val node = queue.removeFirst()
                try {
                    val rect = Rect()
                    node.getBoundsInScreen(rect)
                    val isPwd = node.isPassword
                    val childCount = node.childCount

                    collected += DeviceUiNode(
                        id = "n$index",
                        text = if (isPwd) "" else node.text?.toString().orEmpty(),
                        contentDescription = node.contentDescription?.toString().orEmpty(),
                        className = node.className?.toString().orEmpty(),
                        packageName = node.packageName?.toString().orEmpty(),
                        viewIdResourceName = node.viewIdResourceName.orEmpty(),
                        boundsLeft = rect.left,
                        boundsTop = rect.top,
                        boundsRight = rect.right,
                        boundsBottom = rect.bottom,
                        clickable = node.isClickable,
                        editable = node.isEditable,
                        isPassword = isPwd,
                        childrenCount = childCount,
                    )
                    index++

                    if (collected.size + queue.size < effectiveMax) {
                        for (i in 0 until childCount) {
                            if (collected.size + queue.size >= effectiveMax) break
                            val child = node.getChild(i) ?: continue
                            queue.addLast(child)
                        }
                    }
                } finally {
                    safeRecycle(node)
                }
            }
            Result.success(collected)
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            while (queue.isNotEmpty()) {
                safeRecycle(queue.removeFirst())
            }
        }
    }

    fun dispatchTap(x: Int, y: Int): Result<Unit> {
        if (x < 0 || y < 0) {
            return Result.failure(IllegalArgumentException("Tap coordinates must be non-negative (got x=$x, y=$y)."))
        }
        val service = currentService()
            ?: return Result.failure(IllegalStateException("AccessibilityService is not connected."))

        if (showHandOverlayEnabled) {
            handOverlay.showTap(service, x, y)
        }
        return dispatchTapRaw(service, x, y)
    }

    fun doubleTap(x: Int, y: Int): Result<Unit> {
        if (x < 0 || y < 0) {
            return Result.failure(IllegalArgumentException("Double-tap coordinates must be non-negative (got x=$x, y=$y)."))
        }
        val service = currentService()
            ?: return Result.failure(IllegalStateException("AccessibilityService is not connected."))

        if (showHandOverlayEnabled) {
            handOverlay.showDoubleTap(service, x, y)
        }
        val first = dispatchTapRaw(service, x, y)
        if (first.isFailure) return first
        runCatching { Thread.sleep(DOUBLE_TAP_GAP_MS) }
        return dispatchTapRaw(service, x, y)
    }

    fun longPress(
        x: Int,
        y: Int,
        durationMs: Long = DEFAULT_LONG_PRESS_DURATION_MS,
    ): Result<Unit> {
        if (x < 0 || y < 0) {
            return Result.failure(IllegalArgumentException("Long-press coordinates must be non-negative (got x=$x, y=$y)."))
        }
        val clampedDuration = durationMs.coerceIn(
            DeviceSafetyGuard.MIN_LONG_PRESS_DURATION_MS,
            DeviceSafetyGuard.MAX_LONG_PRESS_DURATION_MS,
        )
        val service = currentService()
            ?: return Result.failure(IllegalStateException("AccessibilityService is not connected."))

        if (showHandOverlayEnabled) {
            handOverlay.showLongPress(service, x, y)
        }
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, clampedDuration)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGestureSyncOrAsync(service, gesture, waitTimeoutMs = clampedDuration + 3_000L)
    }

    private fun dispatchTapRaw(service: AgyAccessibilityService, x: Int, y: Int): Result<Unit> {
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, TAP_DURATION_MS)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGestureSyncOrAsync(service, gesture, waitTimeoutMs = 3_000L)
    }

    fun dispatchSwipe(
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        durationMs: Long = DEFAULT_SWIPE_DURATION_MS,
    ): Result<Unit> {
        if (x1 < 0 || y1 < 0 || x2 < 0 || y2 < 0) {
            return Result.failure(
                IllegalArgumentException("Swipe coordinates must be non-negative (start=($x1,$y1), end=($x2,$y2))."),
            )
        }
        val clampedDuration = durationMs.coerceIn(
            DeviceSafetyGuard.MIN_SWIPE_DURATION_MS,
            DeviceSafetyGuard.MAX_SWIPE_DURATION_MS,
        )
        val service = currentService()
            ?: return Result.failure(IllegalStateException("AccessibilityService is not connected."))

        if (showHandOverlayEnabled) {
            handOverlay.showSwipe(service, x1, y1, x2, y2)
        }
        val path = Path().apply {
            moveTo(x1.toFloat(), y1.toFloat())
            lineTo(x2.toFloat(), y2.toFloat())
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, clampedDuration)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGestureSyncOrAsync(service, gesture, waitTimeoutMs = clampedDuration + 3_000L)
    }

    fun tapByTextOrId(
        queryText: String? = null,
        viewId: String? = null,
    ): Result<TapMatchResult> {
        val normalizedQuery = queryText?.trim().orEmpty()
        val normalizedViewId = viewId?.trim().orEmpty()
        if (normalizedQuery.isEmpty() && normalizedViewId.isEmpty()) {
            return Result.failure(IllegalArgumentException("tapByTextOrId requires queryText or viewId."))
        }
        val service = currentService()
            ?: return Result.failure(IllegalStateException("AccessibilityService is not connected."))
        val root = runCatching { service.rootInActiveWindow }.getOrNull()
            ?: return Result.failure(IllegalStateException("No active accessibility window is available."))

        val allNodes = ArrayList<AccessibilityNodeInfo>(64)
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.addLast(root)

        var bestNode: AccessibilityNodeInfo? = null
        var bestScore = Int.MIN_VALUE

        return try {
            while (queue.isNotEmpty() && allNodes.size < HARD_MAX_NODES) {
                val node = queue.removeFirst()
                allNodes += node

                val score = scoreAccessibilityNode(node, normalizedQuery, normalizedViewId)
                if (score > bestScore) {
                    bestScore = score
                    bestNode = node
                }

                if (allNodes.size + queue.size < HARD_MAX_NODES) {
                    val childCount = node.childCount
                    for (i in 0 until childCount) {
                        if (allNodes.size + queue.size >= HARD_MAX_NODES) break
                        val child = node.getChild(i) ?: continue
                        queue.addLast(child)
                    }
                }
            }

            val target = bestNode
                ?: return Result.failure(
                    NoSuchElementException(
                        "No UI node matched queryText='$normalizedQuery' viewId='$normalizedViewId'.",
                    ),
                )

            val targetBounds = Rect()
            target.getBoundsInScreen(targetBounds)
            var clickNode: AccessibilityNodeInfo = target
            var usedParent = false
            var clickBounds = Rect(targetBounds)

            if (!target.isClickable || clickBounds.width() <= 0 || clickBounds.height() <= 0) {
                var hop = 0
                var cursor: AccessibilityNodeInfo? = runCatching { target.parent }.getOrNull()
                while (cursor != null && hop < MAX_CLICKABLE_PARENT_HOPS) {
                    allNodes += cursor
                    val rect = Rect()
                    cursor.getBoundsInScreen(rect)
                    if (cursor.isClickable && rect.width() > 0 && rect.height() > 0) {
                        clickNode = cursor
                        clickBounds = rect
                        usedParent = true
                        break
                    }
                    if (clickBounds.width() <= 0 && rect.width() > 0 && rect.height() > 0) {
                        clickBounds = rect
                    }
                    cursor = runCatching { cursor.parent }.getOrNull()
                    hop++
                }
            }

            if (clickBounds.width() <= 0 || clickBounds.height() <= 0) {
                return Result.failure(
                    IllegalStateException("Matched UI node has invalid screen bounds: $clickBounds"),
                )
            }

            val cx = clickBounds.centerX().coerceAtLeast(0)
            val cy = clickBounds.centerY().coerceAtLeast(0)
            val tapRes = dispatchTap(cx, cy)
            if (tapRes.isFailure) {
                return Result.failure(tapRes.exceptionOrNull() ?: IllegalStateException("Tap dispatch failed."))
            }

            val matchedLabel = if (target.isPassword) {
                ""
            } else {
                target.text?.toString()?.takeIf { it.isNotBlank() }
                    ?: target.contentDescription?.toString().orEmpty()
            }
            Result.success(
                TapMatchResult(
                    matchedText = matchedLabel,
                    viewId = target.viewIdResourceName.orEmpty(),
                    className = clickNode.className?.toString().orEmpty(),
                    x = cx,
                    y = cy,
                    usedParentClickable = usedParent,
                ),
            )
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            while (queue.isNotEmpty()) {
                safeRecycle(queue.removeFirst())
            }
            for (n in allNodes) {
                safeRecycle(n)
            }
        }
    }

    fun scrollFind(
        queryText: String,
        direction: String = "DOWN",
        maxScrolls: Int = 5,
        blockedPackages: Set<String> = emptySet(),
    ): Result<ScrollFindResult> {
        val needle = queryText.trim()
        if (needle.isEmpty()) {
            return Result.failure(IllegalArgumentException("scrollFind requires non-empty queryText."))
        }
        val normalizedDir = direction.trim().uppercase(Locale.US)
        if (normalizedDir !in DeviceSafetyGuard.ALLOWED_SCROLL_DIRECTIONS) {
            return Result.failure(
                IllegalArgumentException(
                    "Invalid scroll direction '$direction'; expected ${DeviceSafetyGuard.ALLOWED_SCROLL_DIRECTIONS}.",
                ),
            )
        }
        val effectiveScrolls = maxScrolls.coerceIn(1, DeviceSafetyGuard.MAX_SCROLL_ATTEMPTS)
        val service = currentService()
            ?: return Result.failure(IllegalStateException("AccessibilityService is not connected."))

        val (width, height) = resolveDisplaySize(service)
        val (x1, y1, x2, y2) = computeScrollSwipeCoords(normalizedDir, width, height)

        for (attempt in 0..effectiveScrolls) {
            val treeResult = captureUiTree(HARD_MAX_NODES)
            if (treeResult.isFailure) {
                return Result.failure(
                    treeResult.exceptionOrNull() ?: IllegalStateException("Failed to inspect UI tree."),
                )
            }
            val matched = findNodeByQuery(treeResult.getOrThrow(), needle, blockedPackages)
            if (matched != null) {
                return Result.success(
                    ScrollFindResult(
                        found = true,
                        scrollsPerformed = attempt,
                        direction = normalizedDir,
                        matchedNode = matched,
                    ),
                )
            }
            if (attempt >= effectiveScrolls) break
            val swipeRes = dispatchSwipe(x1, y1, x2, y2, durationMs = DEFAULT_SCROLL_SWIPE_DURATION_MS)
            if (swipeRes.isFailure) {
                return Result.failure(
                    swipeRes.exceptionOrNull() ?: IllegalStateException("Swipe during scrollFind failed."),
                )
            }
            runCatching { Thread.sleep(SCROLL_SETTLE_DELAY_MS) }
        }

        return Result.success(
            ScrollFindResult(
                found = false,
                scrollsPerformed = effectiveScrolls,
                direction = normalizedDir,
                matchedNode = null,
            ),
        )
    }

    fun waitForText(
        queryText: String,
        timeoutMs: Long = 5_000L,
        blockedPackages: Set<String> = emptySet(),
    ): Result<WaitForTextResult> {
        val needle = queryText.trim()
        if (needle.isEmpty()) {
            return Result.failure(IllegalArgumentException("waitForText requires non-empty queryText."))
        }
        if (!isConnected()) {
            return Result.failure(IllegalStateException("AccessibilityService is not connected."))
        }
        val clampedTimeout = timeoutMs.coerceIn(
            DeviceSafetyGuard.MIN_WAIT_TIMEOUT_MS,
            DeviceSafetyGuard.MAX_WAIT_TIMEOUT_MS,
        )
        val startMs = System.currentTimeMillis()
        while (true) {
            val treeResult = captureUiTree(HARD_MAX_NODES)
            if (treeResult.isFailure) {
                return Result.failure(
                    treeResult.exceptionOrNull() ?: IllegalStateException("Failed to inspect UI tree."),
                )
            }
            val matched = findNodeByQuery(treeResult.getOrThrow(), needle, blockedPackages)
            val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            if (matched != null) {
                return Result.success(
                    WaitForTextResult(found = true, elapsedMs = elapsed, matchedNode = matched),
                )
            }
            if (elapsed >= clampedTimeout) {
                return Result.success(
                    WaitForTextResult(found = false, elapsedMs = elapsed, matchedNode = null),
                )
            }
            val sleepMs = minOf(WAIT_POLL_INTERVAL_MS, (clampedTimeout - elapsed).coerceAtLeast(1L))
            runCatching { Thread.sleep(sleepMs) }
        }
    }

    fun captureDeviceContext(context: Context): Result<DeviceContextSnapshot> = runCatching {
        val appCtx = context.applicationContext ?: context
        val nowMs = System.currentTimeMillis()
        val isoTime = Instant.ofEpochMilli(nowMs).toString()
        val foregroundPkg = currentForegroundPackage()

        val (widthPx, heightPx, densityDpi, density) = readScreenMetrics(appCtx)
        val (batteryPct, isCharging) = readBatteryInfo(appCtx)
        val (networkType, isConnectedNet) = readNetworkInfo(appCtx)
        val isLocked = runCatching {
            (appCtx.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager)?.isKeyguardLocked == true
        }.getOrDefault(false)
        val isInteractive = runCatching {
            (appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive ?: true
        }.getOrDefault(true)

        DeviceContextSnapshot(
            timestampMs = nowMs,
            isoTime = isoTime,
            foregroundPackage = foregroundPkg,
            screenWidthPx = widthPx,
            screenHeightPx = heightPx,
            densityDpi = densityDpi,
            density = density,
            batteryLevelPct = batteryPct,
            isCharging = isCharging,
            networkType = networkType,
            isNetworkConnected = isConnectedNet,
            isScreenLocked = isLocked,
            isScreenInteractive = isInteractive,
            accessibilityConnected = isConnected(),
        )
    }

    fun readClipboard(context: Context): Result<String> {
        val appCtx = context.applicationContext ?: context
        return runOnMainThreadSync {
            val clipboard = appCtx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                ?: throw IllegalStateException("ClipboardManager service is unavailable.")
            val clip = clipboard.primaryClip
            if (clip == null || clip.itemCount <= 0) {
                ""
            } else {
                clip.getItemAt(0)?.coerceToText(appCtx)?.toString().orEmpty()
            }
        }
    }

    fun writeClipboard(context: Context, text: String): Result<Unit> {
        if (text.isBlank()) {
            return Result.failure(IllegalArgumentException("Clipboard text must not be empty."))
        }
        if (text.length > DeviceSafetyGuard.MAX_INPUT_TEXT_LENGTH) {
            return Result.failure(
                IllegalArgumentException("Clipboard text exceeds ${DeviceSafetyGuard.MAX_INPUT_TEXT_LENGTH} characters."),
            )
        }
        val appCtx = context.applicationContext ?: context
        return runOnMainThreadSync {
            val clipboard = appCtx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                ?: throw IllegalStateException("ClipboardManager service is unavailable.")
            clipboard.setPrimaryClip(ClipData.newPlainText("agy-device-mcp", text))
        }
    }

    @Suppress("DEPRECATION")
    fun listLaunchableApps(
        context: Context,
        query: String? = null,
        limit: Int = DEFAULT_APP_LIST_LIMIT,
    ): Result<List<LaunchableAppInfo>> = runCatching {
        val appCtx = context.applicationContext ?: context
        val pm = appCtx.packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val resolveInfos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(launcherIntent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            pm.queryIntentActivities(launcherIntent, 0)
        }

        val byPackage = LinkedHashMap<String, LaunchableAppInfo>(resolveInfos.size)
        for (ri in resolveInfos) {
            val actInfo = ri.activityInfo ?: continue
            val pkg = actInfo.packageName?.trim().orEmpty()
            if (pkg.isEmpty() || byPackage.containsKey(pkg)) continue
            val label = runCatching { ri.loadLabel(pm)?.toString()?.trim().orEmpty() }
                .getOrDefault("")
                .ifEmpty { pkg }
            val appInfo = actInfo.applicationInfo
            val isSys = appInfo != null && (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            byPackage[pkg] = LaunchableAppInfo(
                packageName = pkg,
                appName = label,
                isSystemApp = isSys,
            )
        }

        val needle = query?.trim().orEmpty()
        val effectiveLimit = limit.coerceIn(1, MAX_APP_LIST_LIMIT)
        val filtered = if (needle.isEmpty()) {
            byPackage.values.toList()
        } else {
            byPackage.values.filter { info ->
                info.appName.contains(needle, ignoreCase = true) ||
                    info.packageName.contains(needle, ignoreCase = true)
            }
        }

        filtered
            .sortedWith(
                compareBy<LaunchableAppInfo>(
                    { if (needle.isNotEmpty()) appMatchRank(it, needle) else 0 },
                    { it.appName.lowercase(Locale.US) },
                    { it.packageName.lowercase(Locale.US) },
                ),
            )
            .take(effectiveLimit)
    }

    fun resolveAppPackageByNameOrPackage(
        apps: List<LaunchableAppInfo>,
        nameOrPackage: String,
    ): LaunchableAppInfo? {
        val needle = nameOrPackage.trim()
        if (needle.isEmpty()) return null
        return apps.firstOrNull { it.packageName.equals(needle, ignoreCase = true) }
            ?: apps.firstOrNull { it.appName.equals(needle, ignoreCase = true) }
            ?: apps.firstOrNull { it.appName.startsWith(needle, ignoreCase = true) }
            ?: apps.firstOrNull {
                it.appName.contains(needle, ignoreCase = true) ||
                    it.packageName.contains(needle, ignoreCase = true)
            }
    }

    fun inputTextIntoFocusedNode(text: String): Result<Unit> {
        if (text.isBlank()) {
            return Result.failure(IllegalArgumentException("Input text must not be empty."))
        }
        if (text.length > DeviceSafetyGuard.MAX_INPUT_TEXT_LENGTH) {
            return Result.failure(
                IllegalArgumentException("Input text exceeds ${DeviceSafetyGuard.MAX_INPUT_TEXT_LENGTH} characters."),
            )
        }
        val service = currentService()
            ?: return Result.failure(IllegalStateException("AccessibilityService is not connected."))

        val focused = runCatching {
            service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        }.getOrNull() ?: return Result.failure(IllegalStateException("No focused editable node found."))

        return try {
            if (focused.isPassword) {
                return Result.failure(SecurityException("Refused to input text into a password field."))
            }
            if (!focused.isEditable) {
                return Result.failure(IllegalStateException("Focused node is not editable."))
            }
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            val performed = focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            if (performed) {
                Result.success(Unit)
            } else {
                Result.failure(IllegalStateException("ACTION_SET_TEXT returned false for focused node."))
            }
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            safeRecycle(focused)
        }
    }

    fun performNamedGlobalAction(name: String): Result<Unit> {
        val normalized = name.trim().uppercase()
        val actionId = when (normalized) {
            "BACK" -> AccessibilityService.GLOBAL_ACTION_BACK
            "HOME" -> AccessibilityService.GLOBAL_ACTION_HOME
            "RECENTS" -> AccessibilityService.GLOBAL_ACTION_RECENTS
            "NOTIFICATIONS" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            else -> return Result.failure(
                IllegalArgumentException(
                    "Unsupported global action '$normalized'; allowed: ${DeviceSafetyGuard.ALLOWED_GLOBAL_ACTIONS}",
                ),
            )
        }
        val service = currentService()
            ?: return Result.failure(IllegalStateException("AccessibilityService is not connected."))

        val ok = runCatching { service.performGlobalAction(actionId) }.getOrElse { err ->
            return Result.failure(err)
        }
        return if (ok) {
            Result.success(Unit)
        } else {
            Result.failure(IllegalStateException("performGlobalAction($normalized) returned false."))
        }
    }

    fun takeScreenshotBase64(): Result<String> {
        val service = currentService()
            ?: return Result.failure(IllegalStateException("AccessibilityService is not connected."))
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return Result.failure(
                UnsupportedOperationException("Accessibility screenshot requires Android 11 (API 30) or higher."),
            )
        }
        return takeScreenshotApi30(service)
    }

    fun takeCompressedScreenshot(cacheDir: File): Result<ScreenshotPayload> {
        val service = currentService()
            ?: return Result.failure(IllegalStateException("AccessibilityService is not connected."))
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return Result.failure(
                UnsupportedOperationException("Accessibility screenshot requires Android 11 (API 30) or higher."),
            )
        }
        return takeCompressedScreenshotApi30(service, cacheDir)
    }

    internal fun persistScreenshotWithRingLimit(
        cacheDir: File,
        jpegBytes: ByteArray,
        timestampMs: Long = System.currentTimeMillis(),
        maxRetained: Int = MAX_RETAINED_SCREENSHOTS,
    ): File {
        val dir = File(cacheDir, SCREENSHOT_DIR_NAME)
        if (!dir.exists() && !dir.mkdirs() && !dir.exists()) {
            throw IllegalStateException("Failed to create screenshot cache directory: '${dir.absolutePath}'.")
        }
        val targetFile = File(dir, "screen_${timestampMs}.jpg")
        targetFile.writeBytes(jpegBytes)

        val effectiveMax = maxRetained.coerceAtLeast(1)
        val existing = dir.listFiles { file ->
            file.isFile && file.name.startsWith("screen_") && file.name.endsWith(".jpg")
        }.orEmpty()
        if (existing.size > effectiveMax) {
            val sortedOldestFirst = existing.sortedWith(
                compareBy<File>(
                    { extractScreenshotTimestamp(it.name) ?: it.lastModified() },
                    { it.name },
                ),
            )
            val toDelete = sortedOldestFirst.size - effectiveMax
            for (i in 0 until toDelete) {
                runCatching { sortedOldestFirst[i].delete() }
            }
        }
        return targetFile
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun takeScreenshotApi30(service: AgyAccessibilityService): Result<String> {
        val onMain = runCatching { Looper.myLooper() == Looper.getMainLooper() }.getOrDefault(false)
        if (onMain) {
            return Result.failure(IllegalStateException("takeScreenshot must be called off the main thread."))
        }
        val latch = CountDownLatch(1)
        val resultRef = AtomicReference<Result<String>>(
            Result.failure(IllegalStateException("Accessibility screenshot timed out.")),
        )
        val callbackExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "agy-a11y-screenshot").apply { isDaemon = true }
        }
        return try {
            service.takeScreenshot(
                Display.DEFAULT_DISPLAY,
                callbackExecutor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                        val encoded = runCatching {
                            val hwBuffer = screenshot.hardwareBuffer
                            try {
                                val hwBitmap = Bitmap.wrapHardwareBuffer(hwBuffer, screenshot.colorSpace)
                                    ?: throw IllegalStateException("Failed to wrap screenshot HardwareBuffer.")
                                val swBitmap = hwBitmap.copy(Bitmap.Config.ARGB_8888, false)
                                hwBitmap.recycle()
                                try {
                                    val baos = ByteArrayOutputStream()
                                    swBitmap.compress(Bitmap.CompressFormat.PNG, 90, baos)
                                    Base64.getEncoder().encodeToString(baos.toByteArray())
                                } finally {
                                    swBitmap.recycle()
                                }
                            } finally {
                                hwBuffer.close()
                            }
                        }
                        resultRef.set(encoded)
                        latch.countDown()
                    }

                    override fun onFailure(errorCode: Int) {
                        resultRef.set(
                            Result.failure(IllegalStateException("Accessibility screenshot failed (code=$errorCode).")),
                        )
                        latch.countDown()
                    }
                },
            )
            latch.await(SCREENSHOT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            resultRef.get()
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            callbackExecutor.shutdownNow()
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun takeCompressedScreenshotApi30(
        service: AgyAccessibilityService,
        cacheDir: File,
    ): Result<ScreenshotPayload> {
        val onMain = runCatching { Looper.myLooper() == Looper.getMainLooper() }.getOrDefault(false)
        if (onMain) {
            return Result.failure(IllegalStateException("takeCompressedScreenshot must be called off the main thread."))
        }
        val latch = CountDownLatch(1)
        val resultRef = AtomicReference<Result<ScreenshotPayload>>(
            Result.failure(IllegalStateException("Accessibility screenshot timed out.")),
        )
        val callbackExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "agy-a11y-screenshot-jpeg").apply { isDaemon = true }
        }
        return try {
            service.takeScreenshot(
                Display.DEFAULT_DISPLAY,
                callbackExecutor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                        val encoded = runCatching {
                            val hwBuffer = screenshot.hardwareBuffer
                            try {
                                val hwBitmap = Bitmap.wrapHardwareBuffer(hwBuffer, screenshot.colorSpace)
                                    ?: throw IllegalStateException("Failed to wrap screenshot HardwareBuffer.")
                                val swBitmap = hwBitmap.copy(Bitmap.Config.ARGB_8888, false)
                                hwBitmap.recycle()
                                var scaledBitmap: Bitmap? = null
                                try {
                                    val outputBitmap = if (swBitmap.width > SCREENSHOT_MAX_WIDTH_PX) {
                                        val targetW = SCREENSHOT_MAX_WIDTH_PX
                                        val targetH = ((swBitmap.height.toLong() * targetW.toLong()) /
                                            swBitmap.width.toLong().coerceAtLeast(1L)).toInt().coerceAtLeast(1)
                                        Bitmap.createScaledBitmap(swBitmap, targetW, targetH, true).also {
                                            if (it !== swBitmap) {
                                                scaledBitmap = it
                                            }
                                        }
                                    } else {
                                        swBitmap
                                    }
                                    val outW = outputBitmap.width
                                    val outH = outputBitmap.height
                                    val baos = ByteArrayOutputStream()
                                    outputBitmap.compress(Bitmap.CompressFormat.JPEG, SCREENSHOT_JPEG_QUALITY, baos)
                                    val jpegBytes = baos.toByteArray()
                                    val savedFile = persistScreenshotWithRingLimit(
                                        cacheDir = cacheDir,
                                        jpegBytes = jpegBytes,
                                    )
                                    val base64Jpeg = Base64.getEncoder().encodeToString(jpegBytes)
                                    ScreenshotPayload(
                                        base64Jpeg = base64Jpeg,
                                        filePath = savedFile.absolutePath,
                                        width = outW,
                                        height = outH,
                                        sizeBytes = jpegBytes.size.toLong(),
                                    )
                                } finally {
                                    scaledBitmap?.let { if (!it.isRecycled) it.recycle() }
                                    if (!swBitmap.isRecycled) swBitmap.recycle()
                                }
                            } finally {
                                hwBuffer.close()
                            }
                        }
                        resultRef.set(encoded)
                        latch.countDown()
                    }

                    override fun onFailure(errorCode: Int) {
                        resultRef.set(
                            Result.failure(IllegalStateException("Accessibility screenshot failed (code=$errorCode).")),
                        )
                        latch.countDown()
                    }
                },
            )
            latch.await(SCREENSHOT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            resultRef.get()
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            callbackExecutor.shutdownNow()
        }
    }

    private fun extractScreenshotTimestamp(filename: String): Long? {
        if (!filename.startsWith("screen_") || !filename.endsWith(".jpg")) return null
        return filename.removePrefix("screen_").removeSuffix(".jpg").toLongOrNull()
    }

    private fun scoreAccessibilityNode(
        node: AccessibilityNodeInfo,
        queryText: String,
        viewId: String,
    ): Int {
        var score = 0
        if (viewId.isNotEmpty()) {
            val resId = node.viewIdResourceName.orEmpty()
            val idScore = when {
                resId.equals(viewId, ignoreCase = true) -> 100
                resId.endsWith(":id/$viewId", ignoreCase = true) -> 95
                resId.contains(viewId, ignoreCase = true) -> 75
                else -> return Int.MIN_VALUE
            }
            score += idScore
        }
        if (queryText.isNotEmpty()) {
            if (node.isPassword) return Int.MIN_VALUE
            val txt = node.text?.toString().orEmpty().trim()
            val desc = node.contentDescription?.toString().orEmpty().trim()
            val textScore = when {
                txt.equals(queryText, ignoreCase = true) || desc.equals(queryText, ignoreCase = true) -> 90
                txt.startsWith(queryText, ignoreCase = true) || desc.startsWith(queryText, ignoreCase = true) -> 75
                txt.contains(queryText, ignoreCase = true) || desc.contains(queryText, ignoreCase = true) -> 60
                else -> return Int.MIN_VALUE
            }
            score += textScore
        }
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.width() > 0 && rect.height() > 0) score += 10
        if (node.isClickable) score += 5
        return score
    }

    private fun findNodeByQuery(
        nodes: List<DeviceUiNode>,
        queryText: String,
        blockedPackages: Set<String>,
    ): DeviceUiNode? {
        val visible = nodes.filter { node ->
            !node.isPassword &&
                (node.packageName.isBlank() || blockedPackages.none { it.equals(node.packageName, ignoreCase = true) })
        }
        return visible.firstOrNull {
            it.text.equals(queryText, ignoreCase = true) ||
                it.contentDescription.equals(queryText, ignoreCase = true)
        } ?: visible.firstOrNull {
            it.text.contains(queryText, ignoreCase = true) ||
                it.contentDescription.contains(queryText, ignoreCase = true)
        }
    }

    private fun resolveDisplaySize(service: AgyAccessibilityService): Pair<Int, Int> {
        val (w, h, _, _) = readScreenMetrics(service)
        return (if (w > 0) w else DEFAULT_SCREEN_WIDTH_PX) to (if (h > 0) h else DEFAULT_SCREEN_HEIGHT_PX)
    }

    private fun computeScrollSwipeCoords(direction: String, width: Int, height: Int): IntArray {
        val cx = width / 2
        val cy = height / 2
        return when (direction) {
            "DOWN" -> intArrayOf(cx, (height * 75) / 100, cx, (height * 25) / 100)
            "UP" -> intArrayOf(cx, (height * 25) / 100, cx, (height * 75) / 100)
            "RIGHT" -> intArrayOf((width * 80) / 100, cy, (width * 20) / 100, cy)
            "LEFT" -> intArrayOf((width * 20) / 100, cy, (width * 80) / 100, cy)
            else -> intArrayOf(cx, (height * 75) / 100, cx, (height * 25) / 100)
        }
    }

    private data class ScreenMetricsInfo(
        val widthPx: Int,
        val heightPx: Int,
        val densityDpi: Int,
        val density: Float,
    )

    @Suppress("DEPRECATION")
    private fun readScreenMetrics(context: Context): ScreenMetricsInfo {
        val dm = runCatching { context.resources.displayMetrics }.getOrNull()
        var widthPx = dm?.widthPixels ?: 0
        var heightPx = dm?.heightPixels ?: 0
        val densityDpi = dm?.densityDpi ?: 0
        val density = dm?.density ?: 0f

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
                val bounds = wm?.currentWindowMetrics?.bounds
                if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                    widthPx = bounds.width()
                    heightPx = bounds.height()
                }
            }
        }
        return ScreenMetricsInfo(widthPx, heightPx, densityDpi, density)
    }

    private fun readBatteryInfo(context: Context): Pair<Int, Boolean> {
        val intent = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()

        var pct = -1
        var charging = false
        if (intent != null) {
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            if (level >= 0 && scale > 0) {
                pct = ((level * 100f) / scale.toFloat()).toInt().coerceIn(0, 100)
            }
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
        }
        if (pct < 0) {
            val bm = runCatching { context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager }.getOrNull()
            if (bm != null) {
                val cap = runCatching { bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) }.getOrDefault(-1)
                if (cap in 0..100) pct = cap
                charging = charging || runCatching { bm.isCharging }.getOrDefault(false)
            }
        }
        return pct to charging
    }

    @Suppress("DEPRECATION")
    private fun readNetworkInfo(context: Context): Pair<String, Boolean> {
        val cmResult = runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null) {
                val active = cm.activeNetwork
                val caps = if (active != null) cm.getNetworkCapabilities(active) else null
                if (caps != null) {
                    val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    val type = when {
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WIFI"
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "CELLULAR"
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ETHERNET"
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
                        else -> "OTHER"
                    }
                    return@runCatching type to hasInternet
                }
                return@runCatching "NONE" to false
            }
            null
        }.getOrNull()
        if (cmResult != null) return cmResult

        // Fallback when ACCESS_NETWORK_STATE permission is absent.
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            val upNames = interfaces
                .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
                .map { it.name.lowercase(Locale.US) }
            when {
                upNames.any { it.startsWith("wlan") || it.startsWith("wifi") } -> "WIFI" to true
                upNames.any { it.startsWith("rmnet") || it.startsWith("ccmni") || it.startsWith("pdp") } -> "CELLULAR" to true
                upNames.any { it.startsWith("eth") } -> "ETHERNET" to true
                upNames.any { it.startsWith("tun") || it.startsWith("ppp") } -> "VPN" to true
                upNames.isNotEmpty() -> "OTHER" to true
                else -> "NONE" to false
            }
        }.getOrDefault("UNKNOWN" to false)
    }

    private fun appMatchRank(info: LaunchableAppInfo, needle: String): Int = when {
        info.packageName.equals(needle, ignoreCase = true) -> 0
        info.appName.equals(needle, ignoreCase = true) -> 1
        info.appName.startsWith(needle, ignoreCase = true) -> 2
        info.packageName.startsWith(needle, ignoreCase = true) -> 3
        else -> 4
    }

    private fun <T> runOnMainThreadSync(block: () -> T): Result<T> {
        val mainLooper = runCatching { Looper.getMainLooper() }.getOrNull()
        val isMain = mainLooper == null || runCatching { Looper.myLooper() == mainLooper }.getOrDefault(true)
        if (isMain) {
            return runCatching { block() }
        }
        val latch = CountDownLatch(1)
        val ref = AtomicReference<Result<T>>()
        val posted = runCatching {
            Handler(mainLooper!!).post {
                ref.set(runCatching { block() })
                latch.countDown()
            }
        }.getOrDefault(false)
        if (!posted) {
            return Result.failure(IllegalStateException("Failed to dispatch operation onto main thread."))
        }
        val finished = runCatching { latch.await(MAIN_THREAD_SYNC_TIMEOUT_MS, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        if (!finished) {
            return Result.failure(IllegalStateException("Timed out waiting for main-thread operation."))
        }
        return ref.get() ?: Result.failure(IllegalStateException("Main-thread operation produced no result."))
    }

    private fun dispatchGestureSyncOrAsync(
        service: AgyAccessibilityService,
        gesture: GestureDescription,
        waitTimeoutMs: Long,
    ): Result<Unit> {
        val onMainThread = runCatching { Looper.myLooper() == Looper.getMainLooper() }.getOrDefault(false)
        if (onMainThread) {
            val accepted = runCatching { service.dispatchGesture(gesture, null, null) }
                .getOrElse { return Result.failure(it) }
            return if (accepted) {
                Result.success(Unit)
            } else {
                Result.failure(IllegalStateException("AccessibilityService rejected gesture dispatch."))
            }
        }

        val latch = CountDownLatch(1)
        val completed = AtomicBoolean(false)
        val cancelled = AtomicBoolean(false)
        val accepted = runCatching {
            service.dispatchGesture(
                gesture,
                object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        completed.set(true)
                        latch.countDown()
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        cancelled.set(true)
                        latch.countDown()
                    }
                },
                null,
            )
        }.getOrElse { return Result.failure(it) }

        if (!accepted) {
            return Result.failure(IllegalStateException("AccessibilityService rejected gesture dispatch."))
        }

        val finished = latch.await(waitTimeoutMs, TimeUnit.MILLISECONDS)
        return when {
            !finished -> Result.failure(IllegalStateException("Accessibility gesture timed out."))
            cancelled.get() -> Result.failure(IllegalStateException("Accessibility gesture was cancelled."))
            completed.get() -> Result.success(Unit)
            else -> Result.failure(IllegalStateException("Accessibility gesture did not complete."))
        }
    }

    @Suppress("DEPRECATION")
    private fun safeRecycle(node: AccessibilityNodeInfo) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            runCatching { node.recycle() }
        }
    }

    const val DEFAULT_MAX_NODES: Int = 120
    const val DEFAULT_LONG_PRESS_DURATION_MS: Long = 650L
    const val SCREENSHOT_MAX_WIDTH_PX: Int = 720
    const val SCREENSHOT_JPEG_QUALITY: Int = 75
    const val MAX_RETAINED_SCREENSHOTS: Int = 10
    const val SCREENSHOT_DIR_NAME: String = "agy-screenshots"
    const val DEFAULT_APP_LIST_LIMIT: Int = 60
    private const val MAX_APP_LIST_LIMIT: Int = 200
    private const val HARD_MAX_NODES: Int = 500
    private const val TAP_DURATION_MS: Long = 50L
    private const val DOUBLE_TAP_GAP_MS: Long = 80L
    private const val DEFAULT_SWIPE_DURATION_MS: Long = 300L
    private const val DEFAULT_SCROLL_SWIPE_DURATION_MS: Long = 350L
    private const val SCROLL_SETTLE_DELAY_MS: Long = 450L
    private const val WAIT_POLL_INTERVAL_MS: Long = 250L
    private const val MAX_CLICKABLE_PARENT_HOPS: Int = 6
    private const val SCREENSHOT_TIMEOUT_MS: Long = 5_000L
    private const val MAIN_THREAD_SYNC_TIMEOUT_MS: Long = 3_000L
    private const val DEFAULT_SCREEN_WIDTH_PX: Int = 1080
    private const val DEFAULT_SCREEN_HEIGHT_PX: Int = 2400
}

/**
 * Compliant, rootless Android [AccessibilityService] backing the local Device Control MCP server.
 *
 * - Never requests unnecessary permissions or attempts to auto-confirm system dialogs.
 * - Immediately registers/deregisters itself with [DeviceAccessibilityBridge] across its lifecycle.
 */
class AgyAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        DeviceAccessibilityBridge.attach(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString()
        if (!pkg.isNullOrBlank()) {
            DeviceAccessibilityBridge.updateForegroundPackage(pkg)
        }
    }

    override fun onInterrupt() {
        // Feedback interrupted; service remains connected until onUnbind / onDestroy.
    }

    override fun onUnbind(intent: Intent?): Boolean {
        DeviceAccessibilityBridge.detach(this)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        DeviceAccessibilityBridge.detach(this)
        super.onDestroy()
    }
}
