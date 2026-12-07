package com.agymobile.mcp.device

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Visual gesture types rendered by [DeviceHandOverlay] on the Android accessibility overlay.
 */
enum class HandGestureType {
    TAP,
    DOUBLE_TAP,
    LONG_PRESS,
    SWIPE,
}

/**
 * Non-interactive `TYPE_ACCESSIBILITY_OVERLAY` visual indicator ("dev hand") showing where
 * automated accessibility gestures occur on screen without intercepting any touch input.
 *
 * - Tap / Double Tap: pulsing green dot (`#22C55E`)
 * - Long Press: pulsing orange ring (`#F97316`)
 * - Swipe: sky-blue trajectory line (`#38BDF8`)
 * - Auto-fades and detaches cleanly after [displayDurationMs] (default 2.2s).
 * - Safely degrades to a no-op under JVM unit tests or headless environments without a Looper/WindowManager.
 */
class DeviceHandOverlay(
    private val displayDurationMs: Long = DEFAULT_DISPLAY_DURATION_MS,
) {
    init {
        require(displayDurationMs > 0L) { "displayDurationMs must be positive, got $displayDurationMs" }
    }

    private val lock = Any()
    private var overlayView: HandOverlayCanvasView? = null
    private var attachedWindowManager: WindowManager? = null

    fun showTap(service: AccessibilityService?, x: Int, y: Int): Boolean =
        enqueueIndicator(
            service = service,
            indicator = GestureIndicator(
                type = HandGestureType.TAP,
                startX = x.toFloat(),
                startY = y.toFloat(),
                endX = x.toFloat(),
                endY = y.toFloat(),
                createdAtUptimeMs = nowUptimeMs(),
                durationMs = displayDurationMs,
            ),
        )

    fun showDoubleTap(service: AccessibilityService?, x: Int, y: Int): Boolean =
        enqueueIndicator(
            service = service,
            indicator = GestureIndicator(
                type = HandGestureType.DOUBLE_TAP,
                startX = x.toFloat(),
                startY = y.toFloat(),
                endX = x.toFloat(),
                endY = y.toFloat(),
                createdAtUptimeMs = nowUptimeMs(),
                durationMs = displayDurationMs,
            ),
        )

    fun showLongPress(service: AccessibilityService?, x: Int, y: Int): Boolean =
        enqueueIndicator(
            service = service,
            indicator = GestureIndicator(
                type = HandGestureType.LONG_PRESS,
                startX = x.toFloat(),
                startY = y.toFloat(),
                endX = x.toFloat(),
                endY = y.toFloat(),
                createdAtUptimeMs = nowUptimeMs(),
                durationMs = displayDurationMs,
            ),
        )

    fun showSwipe(
        service: AccessibilityService?,
        startX: Int,
        startY: Int,
        endX: Int,
        endY: Int,
    ): Boolean = enqueueIndicator(
        service = service,
        indicator = GestureIndicator(
            type = HandGestureType.SWIPE,
            startX = startX.toFloat(),
            startY = startY.toFloat(),
            endX = endX.toFloat(),
            endY = endY.toFloat(),
            createdAtUptimeMs = nowUptimeMs(),
            durationMs = displayDurationMs,
        ),
    )

    fun dismissAll(service: AccessibilityService? = null) {
        val mainLooper = runCatching { Looper.getMainLooper() }.getOrNull() ?: return
        val detachAction = Runnable {
            synchronized(lock) {
                detachOverlayLocked(service)
            }
        }
        val isMain = runCatching { Looper.myLooper() == mainLooper }.getOrDefault(false)
        if (isMain) {
            detachAction.run()
        } else {
            runCatching { Handler(mainLooper).post(detachAction) }
        }
    }

    private fun enqueueIndicator(
        service: AccessibilityService?,
        indicator: GestureIndicator,
    ): Boolean {
        if (service == null) return false
        val mainLooper = runCatching { Looper.getMainLooper() }.getOrNull() ?: return false
        val windowManager = runCatching {
            service.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        }.getOrNull() ?: return false

        val renderAction = Runnable {
            runCatching {
                synchronized(lock) {
                    val view = ensureAttachedViewLocked(service, windowManager) ?: return@synchronized
                    view.addIndicator(indicator)
                }
            }
        }

        val isMain = runCatching { Looper.myLooper() == mainLooper }.getOrDefault(false)
        return if (isMain) {
            renderAction.run()
            true
        } else {
            runCatching { Handler(mainLooper).post(renderAction) }.getOrDefault(false)
        }
    }

    private fun ensureAttachedViewLocked(
        service: AccessibilityService,
        windowManager: WindowManager,
    ): HandOverlayCanvasView? {
        val existing = overlayView
        if (existing != null && existing.isAttachedToWindowCompat()) {
            return existing
        }
        if (existing != null) {
            detachOverlayLocked(service)
        }

        val view = HandOverlayCanvasView(service) {
            synchronized(lock) {
                detachOverlayLocked(service)
            }
        }
        val params = buildOverlayLayoutParams()
        val added = runCatching {
            windowManager.addView(view, params)
            true
        }.getOrDefault(false)
        if (!added) {
            return null
        }

        overlayView = view
        attachedWindowManager = windowManager
        return view
    }

    private fun detachOverlayLocked(service: AccessibilityService?) {
        val view = overlayView ?: return
        val wm = attachedWindowManager
            ?: runCatching { service?.getSystemService(Context.WINDOW_SERVICE) as? WindowManager }.getOrNull()
        view.clearIndicators()
        if (wm != null) {
            runCatching { wm.removeViewImmediate(view) }
                .onFailure { runCatching { wm.removeView(view) } }
        }
        overlayView = null
        attachedWindowManager = null
    }

    private fun buildOverlayLayoutParams(): WindowManager.LayoutParams {
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            params.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        return params
    }

    private fun nowUptimeMs(): Long =
        runCatching { SystemClock.uptimeMillis() }.getOrElse { System.currentTimeMillis() }

    private data class GestureIndicator(
        val type: HandGestureType,
        val startX: Float,
        val startY: Float,
        val endX: Float,
        val endY: Float,
        val createdAtUptimeMs: Long,
        val durationMs: Long,
    )

    private class HandOverlayCanvasView(
        context: Context,
        private val onAllExpired: () -> Unit,
    ) : View(context) {

        private val indicators = ArrayList<GestureIndicator>(8)
        private val screenLoc = IntArray(2)
        private val density = runCatching { context.resources.displayMetrics.density }.getOrDefault(2.5f)
            .coerceAtLeast(1f)

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val arrowPath = Path()
        private var animationScheduled = false

        private val frameRunnable = Runnable {
            animationScheduled = false
            invalidate()
        }

        fun isAttachedToWindowCompat(): Boolean =
            runCatching { isAttachedToWindow }.getOrDefault(false)

        fun addIndicator(indicator: GestureIndicator) {
            indicators += indicator
            if (indicators.size > MAX_CONCURRENT_INDICATORS) {
                indicators.removeAt(0)
            }
            scheduleNextFrame()
            invalidate()
        }

        fun clearIndicators() {
            indicators.clear()
            removeCallbacks(frameRunnable)
            animationScheduled = false
        }

        private fun scheduleNextFrame() {
            if (animationScheduled) return
            animationScheduled = true
            postOnAnimation(frameRunnable)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val now = runCatching { SystemClock.uptimeMillis() }.getOrElse { System.currentTimeMillis() }
            indicators.removeAll { now - it.createdAtUptimeMs >= it.durationMs }
            if (indicators.isEmpty()) {
                post { onAllExpired() }
                return
            }

            runCatching { getLocationOnScreen(screenLoc) }
            val offsetX = -screenLoc[0].toFloat()
            val offsetY = -screenLoc[1].toFloat()

            canvas.save()
            canvas.translate(offsetX, offsetY)
            for (indicator in indicators) {
                val elapsed = (now - indicator.createdAtUptimeMs).coerceAtLeast(0L)
                val progress = (elapsed.toFloat() / indicator.durationMs.toFloat()).coerceIn(0f, 1f)
                val fadeAlpha = computeFadeAlpha(progress)
                when (indicator.type) {
                    HandGestureType.TAP -> drawTap(canvas, indicator, progress, fadeAlpha)
                    HandGestureType.DOUBLE_TAP -> drawDoubleTap(canvas, indicator, progress, fadeAlpha)
                    HandGestureType.LONG_PRESS -> drawLongPress(canvas, indicator, progress, fadeAlpha)
                    HandGestureType.SWIPE -> drawSwipe(canvas, indicator, progress, fadeAlpha)
                }
            }
            canvas.restore()

            scheduleNextFrame()
        }

        private fun computeFadeAlpha(progress: Float): Float {
            // Hold full visibility briefly, then fade smoothly toward 0 at the end of 2.2s.
            return if (progress < 0.35f) {
                1f
            } else {
                (1f - ((progress - 0.35f) / 0.65f)).coerceIn(0f, 1f)
            }
        }

        private fun drawTap(
            canvas: Canvas,
            indicator: GestureIndicator,
            progress: Float,
            fadeAlpha: Float,
        ) {
            val baseRadius = 11f * density
            val pulseProgress = (progress * 2.2f).coerceIn(0f, 1f)
            val ringRadius = (12f + 28f * pulseProgress) * density

            // Outer translucent halo
            fillPaint.color = withAlpha(COLOR_TAP, (0.24f * fadeAlpha))
            canvas.drawCircle(indicator.startX, indicator.startY, baseRadius * 1.65f, fillPaint)

            // Solid green dot (#22C55E)
            fillPaint.color = withAlpha(COLOR_TAP, 0.92f * fadeAlpha)
            canvas.drawCircle(indicator.startX, indicator.startY, baseRadius, fillPaint)

            // Expanding pulse ring
            strokePaint.color = withAlpha(COLOR_TAP, (1f - pulseProgress) * 0.85f * fadeAlpha)
            strokePaint.strokeWidth = 3f * density
            canvas.drawCircle(indicator.startX, indicator.startY, ringRadius, strokePaint)
        }

        private fun drawDoubleTap(
            canvas: Canvas,
            indicator: GestureIndicator,
            progress: Float,
            fadeAlpha: Float,
        ) {
            val baseRadius = 10f * density
            fillPaint.color = withAlpha(COLOR_TAP, 0.92f * fadeAlpha)
            canvas.drawCircle(indicator.startX, indicator.startY, baseRadius, fillPaint)

            // Two staggered green rings
            for (phase in 0..1) {
                val p = ((progress * 2.4f) - phase * 0.25f).coerceIn(0f, 1f)
                if (p > 0f && p < 1f) {
                    val radius = (12f + 30f * p) * density
                    strokePaint.color = withAlpha(COLOR_TAP, (1f - p) * 0.85f * fadeAlpha)
                    strokePaint.strokeWidth = 2.8f * density
                    canvas.drawCircle(indicator.startX, indicator.startY, radius, strokePaint)
                }
            }
        }

        private fun drawLongPress(
            canvas: Canvas,
            indicator: GestureIndicator,
            progress: Float,
            fadeAlpha: Float,
        ) {
            val pulseWave = 0.5f + 0.5f * sin(progress * 4f * PI.toFloat())
            val ringRadius = (18f + 10f * pulseWave) * density

            // Soft orange glow
            fillPaint.color = withAlpha(COLOR_LONG_PRESS, 0.22f * fadeAlpha)
            canvas.drawCircle(indicator.startX, indicator.startY, ringRadius * 1.15f, fillPaint)

            // Pulsing orange ring (#F97316)
            strokePaint.color = withAlpha(COLOR_LONG_PRESS, 0.95f * fadeAlpha)
            strokePaint.strokeWidth = (4f + 2f * pulseWave) * density
            canvas.drawCircle(indicator.startX, indicator.startY, ringRadius, strokePaint)

            // Center anchor dot
            fillPaint.color = withAlpha(COLOR_LONG_PRESS, 0.88f * fadeAlpha)
            canvas.drawCircle(indicator.startX, indicator.startY, 6f * density, fillPaint)
        }

        private fun drawSwipe(
            canvas: Canvas,
            indicator: GestureIndicator,
            progress: Float,
            fadeAlpha: Float,
        ) {
            val sx = indicator.startX
            val sy = indicator.startY
            val ex = indicator.endX
            val ey = indicator.endY
            val headProgress = (progress * 3.0f).coerceIn(0f, 1f)
            val curX = sx + (ex - sx) * headProgress
            val curY = sy + (ey - sy) * headProgress

            // Soft sky-blue outer glow trajectory
            strokePaint.color = withAlpha(COLOR_SWIPE, 0.28f * fadeAlpha)
            strokePaint.strokeWidth = 10f * density
            canvas.drawLine(sx, sy, ex, ey, strokePaint)

            // Main sky-blue trajectory line (#38BDF8)
            strokePaint.color = withAlpha(COLOR_SWIPE, 0.92f * fadeAlpha)
            strokePaint.strokeWidth = 4.5f * density
            canvas.drawLine(sx, sy, curX, curY, strokePaint)

            // Start anchor dot
            fillPaint.color = withAlpha(COLOR_SWIPE, 0.92f * fadeAlpha)
            canvas.drawCircle(sx, sy, 7f * density, fillPaint)

            // Moving tip dot
            fillPaint.color = withAlpha(COLOR_SWIPE, 0.95f * fadeAlpha)
            canvas.drawCircle(curX, curY, 9f * density, fillPaint)

            // End arrowhead when trajectory completes
            if (headProgress >= 0.7f && (ex != sx || ey != sy)) {
                val angle = atan2((ey - sy).toDouble(), (ex - sx).toDouble())
                val arrowLen = 14f * density
                val spread = Math.toRadians(28.0)
                val x1 = ex - (arrowLen * cos(angle - spread)).toFloat()
                val y1 = ey - (arrowLen * sin(angle - spread)).toFloat()
                val x2 = ex - (arrowLen * cos(angle + spread)).toFloat()
                val y2 = ey - (arrowLen * sin(angle + spread)).toFloat()

                arrowPath.reset()
                arrowPath.moveTo(x1, y1)
                arrowPath.lineTo(ex, ey)
                arrowPath.lineTo(x2, y2)
                strokePaint.color = withAlpha(COLOR_SWIPE, 0.95f * fadeAlpha)
                strokePaint.strokeWidth = 4f * density
                canvas.drawPath(arrowPath, strokePaint)
            }
        }

        private fun withAlpha(argb: Int, alphaFraction: Float): Int {
            val a = (alphaFraction.coerceIn(0f, 1f) * 255f).toInt()
            return Color.argb(a, Color.red(argb), Color.green(argb), Color.blue(argb))
        }
    }

    companion object {
        const val COLOR_TAP: Int = 0xFF22C55E.toInt()
        const val COLOR_LONG_PRESS: Int = 0xFFF97316.toInt()
        const val COLOR_SWIPE: Int = 0xFF38BDF8.toInt()
        const val DEFAULT_DISPLAY_DURATION_MS: Long = 2_200L
        private const val MAX_CONCURRENT_INDICATORS: Int = 12
    }
}
