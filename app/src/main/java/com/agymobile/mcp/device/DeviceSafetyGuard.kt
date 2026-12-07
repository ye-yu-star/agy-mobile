package com.agymobile.mcp.device

import com.agymobile.contract.DeviceActionKind
import com.agymobile.contract.DeviceActionRequest
import com.agymobile.contract.DeviceControlChannel
import com.agymobile.contract.DeviceSafetyPolicy

/**
 * Outcome of [DeviceSafetyGuard.evaluate].
 */
data class GuardDecision(
    val allowed: Boolean,
    val reason: String,
)

/**
 * Fail-closed safety guardrail for every Android device control request.
 *
 * Enforces the strict 7-stage validation pipeline:
 * 1. Emergency stop state (`emergencyStopped == true`) -> deny.
 * 2. Master switch (`!policy.masterEnabled`) -> deny.
 * 3. Channel authorization (`SHIZUKU` requires `policy.allowShizuku == true`) -> deny.
 * 4. Password field protection (`policy.blockPasswordFields && request.isPasswordTarget`) -> deny.
 * 5. Sensitive package denylist (`request.targetPackage` in `policy.blockedPackages`) -> deny.
 * 6. Sliding-window rate limit (actions in last 60s >= `policy.maxActionsPerMinute`) -> deny.
 * 7. Action-specific parameter validation (non-negative coordinates, bounded text, whitelisted global actions).
 */
class DeviceSafetyGuard(
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val windowMs: Long = DEFAULT_RATE_WINDOW_MS,
) {
    init {
        require(windowMs > 0L) { "windowMs must be positive, got $windowMs" }
    }

    private val lock = Any()
    private val recentActionTimestamps = ArrayDeque<Long>()

    fun evaluate(
        request: DeviceActionRequest,
        policy: DeviceSafetyPolicy,
        emergencyStopped: Boolean,
        recordIfAllowed: Boolean = true,
    ): GuardDecision {
        // 1. Emergency stop
        if (emergencyStopped) {
            return GuardDecision(
                allowed = false,
                reason = "Emergency stop is active; all device control actions are blocked.",
            )
        }

        // 2. Master kill switch
        if (!policy.masterEnabled) {
            return GuardDecision(
                allowed = false,
                reason = "Device control master switch is disabled.",
            )
        }

        // 3. Channel authorization
        if (request.channel == DeviceControlChannel.SHIZUKU && !policy.allowShizuku) {
            return GuardDecision(
                allowed = false,
                reason = "Shizuku channel is disabled in DeviceSafetyPolicy.",
            )
        }

        // 4. Password field protection
        if (policy.blockPasswordFields && request.isPasswordTarget) {
            return GuardDecision(
                allowed = false,
                reason = "Password input fields are protected and blocked by DeviceSafetyPolicy.",
            )
        }

        // 5. Sensitive package denylist (device-wide metadata queries GET_CONTEXT / LIST_APPS bypass foreground denial)
        val normalizedPackage = request.targetPackage.trim()
        if (!isDeviceMetadataQuery(request.action) &&
            normalizedPackage.isNotEmpty() &&
            isPackageBlocked(normalizedPackage, policy.blockedPackages)
        ) {
            return GuardDecision(
                allowed = false,
                reason = "Target package '$normalizedPackage' is blocked by DeviceSafetyPolicy.",
            )
        }

        // 6. Sliding window rate limit + 7. Parameter validation
        synchronized(lock) {
            val now = clockMs()
            evictExpiredLocked(now)

            if (policy.maxActionsPerMinute <= 0 || recentActionTimestamps.size >= policy.maxActionsPerMinute) {
                return GuardDecision(
                    allowed = false,
                    reason = "Rate limit exceeded (${recentActionTimestamps.size}/${policy.maxActionsPerMinute} actions per minute).",
                )
            }

            val paramViolation = validateParameters(request, normalizedPackage)
            if (paramViolation != null) {
                return GuardDecision(
                    allowed = false,
                    reason = paramViolation,
                )
            }

            if (recordIfAllowed) {
                recentActionTimestamps.addLast(now)
            }
        }

        return GuardDecision(allowed = true, reason = "Allowed")
    }

    fun isPackageBlocked(packageName: String, blockedPackages: Set<String>): Boolean {
        val candidate = packageName.trim()
        if (candidate.isEmpty()) return false
        return blockedPackages.any { blocked ->
            val trimmed = blocked.trim()
            trimmed.isNotEmpty() && trimmed.equals(candidate, ignoreCase = true)
        }
    }

    fun isReadOnlyAction(action: DeviceActionKind): Boolean = when (action) {
        DeviceActionKind.GET_CONTEXT,
        DeviceActionKind.GET_UI_TREE,
        DeviceActionKind.SCREENSHOT,
        DeviceActionKind.LIST_APPS,
        DeviceActionKind.WAIT_FOR,
        DeviceActionKind.CLIPBOARD_READ,
        -> true
        else -> false
    }

    fun isHighRiskAction(request: DeviceActionRequest): Boolean =
        request.channel == DeviceControlChannel.SHIZUKU ||
            request.action == DeviceActionKind.INPUT_TEXT ||
            request.action == DeviceActionKind.LAUNCH_APP ||
            request.action == DeviceActionKind.CLIPBOARD_WRITE

    fun requiresUserConfirmation(
        request: DeviceActionRequest,
        policy: DeviceSafetyPolicy,
    ): Boolean = policy.requireConfirmHighRisk && isHighRiskAction(request)

    private fun isDeviceMetadataQuery(action: DeviceActionKind): Boolean =
        action == DeviceActionKind.GET_CONTEXT || action == DeviceActionKind.LIST_APPS

    fun recentActionCount(): Int = synchronized(lock) {
        evictExpiredLocked(clockMs())
        recentActionTimestamps.size
    }

    fun resetRateLimit() = synchronized(lock) {
        recentActionTimestamps.clear()
    }

    private fun evictExpiredLocked(nowMs: Long) {
        while (recentActionTimestamps.isNotEmpty()) {
            val oldest = recentActionTimestamps.first()
            if (nowMs - oldest >= windowMs) {
                recentActionTimestamps.removeFirst()
            } else {
                break
            }
        }
    }

    private fun validateParameters(
        request: DeviceActionRequest,
        normalizedPackage: String,
    ): String? = when (request.action) {
        DeviceActionKind.TAP -> {
            val x = request.x
            val y = request.y
            when {
                x == null || y == null -> "TAP requires both x and y coordinates."
                x < 0 || y < 0 -> "TAP coordinates must be non-negative (got x=$x, y=$y)."
                else -> null
            }
        }

        DeviceActionKind.SWIPE -> {
            val x = request.x
            val y = request.y
            val endX = request.endX
            val endY = request.endY
            when {
                x == null || y == null || endX == null || endY == null ->
                    "SWIPE requires x, y, endX, and endY coordinates."
                x < 0 || y < 0 || endX < 0 || endY < 0 ->
                    "SWIPE coordinates must be non-negative (got start=($x,$y), end=($endX,$endY))."
                request.durationMs !in MIN_SWIPE_DURATION_MS..MAX_SWIPE_DURATION_MS ->
                    "SWIPE durationMs must be between $MIN_SWIPE_DURATION_MS and $MAX_SWIPE_DURATION_MS (got ${request.durationMs})."
                else -> null
            }
        }

        DeviceActionKind.INPUT_TEXT -> {
            val text = request.text
            when {
                text.isNullOrBlank() -> "INPUT_TEXT requires non-empty text."
                text.length > MAX_INPUT_TEXT_LENGTH ->
                    "INPUT_TEXT length (${text.length}) exceeds maximum of $MAX_INPUT_TEXT_LENGTH characters."
                else -> null
            }
        }

        DeviceActionKind.GLOBAL_ACTION -> {
            val actionName = request.globalActionName?.trim()?.uppercase()
            when {
                actionName.isNullOrEmpty() -> "GLOBAL_ACTION requires globalActionName."
                actionName !in ALLOWED_GLOBAL_ACTIONS ->
                    "GLOBAL_ACTION '$actionName' is not in allowlist $ALLOWED_GLOBAL_ACTIONS."
                else -> null
            }
        }

        DeviceActionKind.LAUNCH_APP -> {
            val query = request.queryText?.trim().orEmpty()
            when {
                normalizedPackage.isNotEmpty() -> {
                    if (!isValidPackageName(normalizedPackage)) {
                        "LAUNCH_APP requires a valid Android packageName (got '$normalizedPackage')."
                    } else {
                        null
                    }
                }
                query.isNotEmpty() -> {
                    if (query.length > MAX_QUERY_TEXT_LENGTH) {
                        "LAUNCH_APP queryText exceeds $MAX_QUERY_TEXT_LENGTH characters."
                    } else {
                        null
                    }
                }
                else -> "LAUNCH_APP requires a valid Android packageName or appName query."
            }
        }

        DeviceActionKind.TAP_TEXT -> {
            val q = request.queryText?.trim().orEmpty()
            val vid = request.viewId?.trim().orEmpty()
            when {
                q.isEmpty() && vid.isEmpty() -> "TAP_TEXT requires queryText or viewId."
                q.length > MAX_QUERY_TEXT_LENGTH -> "TAP_TEXT queryText exceeds $MAX_QUERY_TEXT_LENGTH characters."
                vid.length > MAX_QUERY_TEXT_LENGTH -> "TAP_TEXT viewId exceeds $MAX_QUERY_TEXT_LENGTH characters."
                else -> null
            }
        }

        DeviceActionKind.LONG_PRESS -> {
            val x = request.x
            val y = request.y
            when {
                x == null || y == null -> "LONG_PRESS requires both x and y coordinates."
                x < 0 || y < 0 -> "LONG_PRESS coordinates must be non-negative (got x=$x, y=$y)."
                request.durationMs !in MIN_LONG_PRESS_DURATION_MS..MAX_LONG_PRESS_DURATION_MS ->
                    "LONG_PRESS durationMs must be between $MIN_LONG_PRESS_DURATION_MS and $MAX_LONG_PRESS_DURATION_MS (got ${request.durationMs})."
                else -> null
            }
        }

        DeviceActionKind.DOUBLE_TAP -> {
            val x = request.x
            val y = request.y
            when {
                x == null || y == null -> "DOUBLE_TAP requires both x and y coordinates."
                x < 0 || y < 0 -> "DOUBLE_TAP coordinates must be non-negative (got x=$x, y=$y)."
                else -> null
            }
        }

        DeviceActionKind.SCROLL_FIND -> {
            val q = request.queryText?.trim().orEmpty()
            val dir = request.direction.trim().uppercase()
            when {
                q.isEmpty() -> "SCROLL_FIND requires non-empty queryText."
                q.length > MAX_QUERY_TEXT_LENGTH -> "SCROLL_FIND queryText exceeds $MAX_QUERY_TEXT_LENGTH characters."
                request.maxScrolls !in 1..MAX_SCROLL_ATTEMPTS ->
                    "SCROLL_FIND maxScrolls must be between 1 and $MAX_SCROLL_ATTEMPTS (got ${request.maxScrolls})."
                dir !in ALLOWED_SCROLL_DIRECTIONS ->
                    "SCROLL_FIND direction '$dir' must be one of $ALLOWED_SCROLL_DIRECTIONS."
                else -> null
            }
        }

        DeviceActionKind.WAIT_FOR -> {
            val q = request.queryText?.trim().orEmpty()
            when {
                q.isEmpty() -> "WAIT_FOR requires non-empty queryText."
                q.length > MAX_QUERY_TEXT_LENGTH -> "WAIT_FOR queryText exceeds $MAX_QUERY_TEXT_LENGTH characters."
                request.timeoutMs !in MIN_WAIT_TIMEOUT_MS..MAX_WAIT_TIMEOUT_MS ->
                    "WAIT_FOR timeoutMs must be between $MIN_WAIT_TIMEOUT_MS and $MAX_WAIT_TIMEOUT_MS (got ${request.timeoutMs})."
                else -> null
            }
        }

        DeviceActionKind.CLIPBOARD_WRITE -> {
            val text = request.text
            when {
                text.isNullOrBlank() -> "CLIPBOARD_WRITE requires non-empty text."
                text.length > MAX_INPUT_TEXT_LENGTH ->
                    "CLIPBOARD_WRITE length (${text.length}) exceeds maximum of $MAX_INPUT_TEXT_LENGTH characters."
                else -> null
            }
        }

        DeviceActionKind.LIST_APPS -> {
            val q = request.queryText?.trim().orEmpty()
            if (q.length > MAX_QUERY_TEXT_LENGTH) {
                "LIST_APPS queryText exceeds $MAX_QUERY_TEXT_LENGTH characters."
            } else {
                null
            }
        }

        DeviceActionKind.GET_UI_TREE,
        DeviceActionKind.SCREENSHOT,
        DeviceActionKind.GET_CONTEXT,
        DeviceActionKind.CLIPBOARD_READ,
        -> null
    }

    internal fun isValidPackageName(pkg: String): Boolean {
        if (pkg.isEmpty() || pkg.length > 255) return false
        if (!pkg.contains('.')) return false
        if (pkg.startsWith('.') || pkg.endsWith('.') || pkg.contains("..")) return false
        val segments = pkg.split('.')
        if (segments.size < 2) return false
        return segments.all { seg ->
            seg.isNotEmpty() &&
                (seg[0].isLetter() || seg[0] == '_') &&
                seg.all { ch -> ch.isLetterOrDigit() || ch == '_' }
        }
    }

    companion object {
        const val DEFAULT_RATE_WINDOW_MS: Long = 60_000L
        const val MAX_INPUT_TEXT_LENGTH: Int = 2_000
        const val MAX_QUERY_TEXT_LENGTH: Int = 200
        const val MIN_SWIPE_DURATION_MS: Long = 1L
        const val MAX_SWIPE_DURATION_MS: Long = 10_000L
        const val MIN_LONG_PRESS_DURATION_MS: Long = 200L
        const val MAX_LONG_PRESS_DURATION_MS: Long = 10_000L
        const val MAX_SCROLL_ATTEMPTS: Int = 20
        const val MIN_WAIT_TIMEOUT_MS: Long = 100L
        const val MAX_WAIT_TIMEOUT_MS: Long = 30_000L

        val ALLOWED_GLOBAL_ACTIONS: Set<String> = setOf(
            "BACK",
            "HOME",
            "RECENTS",
            "NOTIFICATIONS",
        )

        val ALLOWED_SCROLL_DIRECTIONS: Set<String> = setOf(
            "DOWN",
            "UP",
            "LEFT",
            "RIGHT",
        )
    }
}
