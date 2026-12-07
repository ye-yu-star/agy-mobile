package com.agymobile.mcp.device

import com.agymobile.contract.DEFAULT_BLOCKED_PACKAGES
import com.agymobile.contract.DeviceActionKind
import com.agymobile.contract.DeviceActionRequest
import com.agymobile.contract.DeviceControlChannel
import com.agymobile.contract.DeviceSafetyPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceSafetyGuardTest {

    private fun enabledPolicy(
        allowShizuku: Boolean = false,
        blockPasswordFields: Boolean = true,
        maxActionsPerMinute: Int = 30,
        blockedPackages: Set<String> = DEFAULT_BLOCKED_PACKAGES,
    ): DeviceSafetyPolicy = DeviceSafetyPolicy(
        masterEnabled = true,
        allowShizuku = allowShizuku,
        blockPasswordFields = blockPasswordFields,
        maxActionsPerMinute = maxActionsPerMinute,
        blockedPackages = blockedPackages,
    )

    @Test
    fun `emergency stop overrides enabled policy and blocks all actions`() {
        val guard = DeviceSafetyGuard(clockMs = { 10_000L })
        val request = DeviceActionRequest(
            action = DeviceActionKind.TAP,
            x = 100,
            y = 200,
            targetPackage = "com.example.safe",
        )

        val decision = guard.evaluate(
            request = request,
            policy = enabledPolicy(),
            emergencyStopped = true,
        )
        assertFalse(decision.allowed)
        assertTrue(decision.reason.contains("Emergency stop", ignoreCase = true))
        assertEquals(0, guard.recentActionCount())
    }

    @Test
    fun `default policy has masterEnabled false and blocks actions fail-closed`() {
        val guard = DeviceSafetyGuard(clockMs = { 10_000L })
        val defaultPolicy = DeviceSafetyPolicy()
        assertFalse(defaultPolicy.masterEnabled)
        assertFalse(defaultPolicy.allowShizuku)
        assertTrue(defaultPolicy.blockPasswordFields)
        assertTrue(defaultPolicy.requireConfirmHighRisk)
        assertEquals(30, defaultPolicy.maxActionsPerMinute)

        val decision = guard.evaluate(
            request = DeviceActionRequest(action = DeviceActionKind.GET_UI_TREE),
            policy = defaultPolicy,
            emergencyStopped = false,
        )
        assertFalse(decision.allowed)
        assertTrue(decision.reason.contains("master switch", ignoreCase = true))
    }

    @Test
    fun `shizuku channel requires allowShizuku true`() {
        val guard = DeviceSafetyGuard(clockMs = { 10_000L })
        val req = DeviceActionRequest(
            action = DeviceActionKind.TAP,
            channel = DeviceControlChannel.SHIZUKU,
            x = 10,
            y = 20,
        )

        val blocked = guard.evaluate(req, enabledPolicy(allowShizuku = false), emergencyStopped = false)
        assertFalse(blocked.allowed)
        assertTrue(blocked.reason.contains("Shizuku", ignoreCase = true))

        val allowed = guard.evaluate(req, enabledPolicy(allowShizuku = true), emergencyStopped = false)
        assertTrue(allowed.allowed)
    }

    @Test
    fun `password field protection blocks password targets when enabled`() {
        val guard = DeviceSafetyGuard(clockMs = { 10_000L })
        val req = DeviceActionRequest(
            action = DeviceActionKind.INPUT_TEXT,
            text = "hello",
            isPasswordTarget = true,
            targetPackage = "com.example.login",
        )

        val blocked = guard.evaluate(req, enabledPolicy(blockPasswordFields = true), emergencyStopped = false)
        assertFalse(blocked.allowed)
        assertTrue(blocked.reason.contains("Password", ignoreCase = true))

        val allowed = guard.evaluate(req, enabledPolicy(blockPasswordFields = false), emergencyStopped = false)
        assertTrue(allowed.allowed)
    }

    @Test
    fun `blocked sensitive packages are denied including case variations`() {
        val guard = DeviceSafetyGuard(clockMs = { 10_000L })
        val sensitiveSamples = listOf(
            "com.android.settings",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.eg.android.AlipayGphone",
            "COM.EG.ANDROID.ALIPAYGPHONE",
            "com.tencent.mm",
            "com.unionpay",
            "com.icbc",
            "com.chinamworld.main",
        )

        for (pkg in sensitiveSamples) {
            val res = guard.evaluate(
                request = DeviceActionRequest(
                    action = DeviceActionKind.TAP,
                    x = 50,
                    y = 50,
                    targetPackage = pkg,
                ),
                policy = enabledPolicy(),
                emergencyStopped = false,
            )
            assertFalse("Expected sensitive package $pkg to be blocked", res.allowed)
        }

        val safeDecision = guard.evaluate(
            request = DeviceActionRequest(
                action = DeviceActionKind.TAP,
                x = 50,
                y = 50,
                targetPackage = "com.example.notes",
            ),
            policy = enabledPolicy(),
            emergencyStopped = false,
        )
        assertTrue(safeDecision.allowed)
    }

    @Test
    fun `sliding window rate limiter enforces maxActionsPerMinute and recovers after 60s`() {
        var now = 1_000_000L
        val guard = DeviceSafetyGuard(clockMs = { now })
        val policy = enabledPolicy(maxActionsPerMinute = 3)
        val tapReq = DeviceActionRequest(action = DeviceActionKind.TAP, x = 10, y = 10)

        assertTrue(guard.evaluate(tapReq, policy, emergencyStopped = false).allowed)
        now += 10_000L
        assertTrue(guard.evaluate(tapReq, policy, emergencyStopped = false).allowed)
        now += 10_000L
        assertTrue(guard.evaluate(tapReq, policy, emergencyStopped = false).allowed)

        // 4th action within 60 seconds must be rejected
        now += 10_000L
        val fourth = guard.evaluate(tapReq, policy, emergencyStopped = false)
        assertFalse(fourth.allowed)
        assertTrue(fourth.reason.contains("Rate limit", ignoreCase = true))

        // Invalid parameters must not consume quota
        val invalidBeforeExpiry = guard.evaluate(
            DeviceActionRequest(action = DeviceActionKind.TAP, x = -1, y = 10),
            enabledPolicy(maxActionsPerMinute = 10),
            emergencyStopped = false,
        )
        assertFalse(invalidBeforeExpiry.allowed)
        assertEquals(3, guard.recentActionCount())

        // Advance past 60s from first action (1_000_000 + 60_000 = 1_060_000)
        now = 1_060_000L
        val recovered = guard.evaluate(tapReq, policy, emergencyStopped = false)
        assertTrue("Expected action to be allowed after oldest entry expired", recovered.allowed)
    }

    @Test
    fun `parameter validation enforces coordinates, text length, global action whitelist, and package name`() {
        val guard = DeviceSafetyGuard(clockMs = { 5_000L })
        val policy = enabledPolicy(maxActionsPerMinute = 100)

        // TAP bounds
        assertFalse(guard.evaluate(DeviceActionRequest(action = DeviceActionKind.TAP, x = null, y = 10), policy, false).allowed)
        assertFalse(guard.evaluate(DeviceActionRequest(action = DeviceActionKind.TAP, x = -1, y = 10), policy, false).allowed)
        assertFalse(guard.evaluate(DeviceActionRequest(action = DeviceActionKind.TAP, x = 10, y = -5), policy, false).allowed)
        assertTrue(guard.evaluate(DeviceActionRequest(action = DeviceActionKind.TAP, x = 0, y = 0), policy, false).allowed)

        // SWIPE bounds & duration
        assertFalse(
            guard.evaluate(
                DeviceActionRequest(action = DeviceActionKind.SWIPE, x = 0, y = 0, endX = -1, endY = 100),
                policy,
                false,
            ).allowed,
        )
        assertFalse(
            guard.evaluate(
                DeviceActionRequest(action = DeviceActionKind.SWIPE, x = 0, y = 0, endX = 100, endY = 100, durationMs = 0L),
                policy,
                false,
            ).allowed,
        )
        assertTrue(
            guard.evaluate(
                DeviceActionRequest(action = DeviceActionKind.SWIPE, x = 0, y = 0, endX = 100, endY = 200, durationMs = 300L),
                policy,
                false,
            ).allowed,
        )

        // INPUT_TEXT empty / >2000 rejected, 2000 allowed
        assertFalse(guard.evaluate(DeviceActionRequest(action = DeviceActionKind.INPUT_TEXT, text = null), policy, false).allowed)
        assertFalse(guard.evaluate(DeviceActionRequest(action = DeviceActionKind.INPUT_TEXT, text = ""), policy, false).allowed)
        assertFalse(guard.evaluate(DeviceActionRequest(action = DeviceActionKind.INPUT_TEXT, text = "   "), policy, false).allowed)
        assertFalse(
            guard.evaluate(
                DeviceActionRequest(action = DeviceActionKind.INPUT_TEXT, text = "a".repeat(2001)),
                policy,
                false,
            ).allowed,
        )
        assertTrue(
            guard.evaluate(
                DeviceActionRequest(action = DeviceActionKind.INPUT_TEXT, text = "a".repeat(2000)),
                policy,
                false,
            ).allowed,
        )

        // GLOBAL_ACTION whitelist
        for (allowedAction in listOf("BACK", "HOME", "RECENTS", "NOTIFICATIONS", "back", " home ")) {
            assertTrue(
                "Expected global action '$allowedAction' to be allowed",
                guard.evaluate(
                    DeviceActionRequest(action = DeviceActionKind.GLOBAL_ACTION, globalActionName = allowedAction),
                    policy,
                    false,
                ).allowed,
            )
        }
        for (forbiddenAction in listOf("", "POWER_DIALOG", "LOCK_SCREEN", "TAKE_SCREENSHOT", "QUICK_SETTINGS")) {
            assertFalse(
                "Expected global action '$forbiddenAction' to be rejected",
                guard.evaluate(
                    DeviceActionRequest(action = DeviceActionKind.GLOBAL_ACTION, globalActionName = forbiddenAction),
                    policy,
                    false,
                ).allowed,
            )
        }

        // LAUNCH_APP package validation & fuzzy queryText
        assertFalse(guard.evaluate(DeviceActionRequest(action = DeviceActionKind.LAUNCH_APP, targetPackage = ""), policy, false).allowed)
        assertFalse(guard.evaluate(DeviceActionRequest(action = DeviceActionKind.LAUNCH_APP, targetPackage = "invalid"), policy, false).allowed)
        assertFalse(guard.evaluate(DeviceActionRequest(action = DeviceActionKind.LAUNCH_APP, targetPackage = "com..evil"), policy, false).allowed)
        assertTrue(guard.evaluate(DeviceActionRequest(action = DeviceActionKind.LAUNCH_APP, targetPackage = "com.example.demo_app"), policy, false).allowed)
        assertTrue(guard.evaluate(DeviceActionRequest(action = DeviceActionKind.LAUNCH_APP, queryText = "Calendar"), policy, false).allowed)
    }

    @Test
    fun `read-only and new gesture actions respect masterEnabled, emergencyStop, blockedPackages, and parameter limits`() {
        val guard = DeviceSafetyGuard(clockMs = { 50_000L })
        val disabledPolicy = DeviceSafetyPolicy()
        val enabled = enabledPolicy(maxActionsPerMinute = 100)

        val newKinds = listOf(
            DeviceActionRequest(action = DeviceActionKind.GET_CONTEXT, targetPackage = "com.android.settings"),
            DeviceActionRequest(action = DeviceActionKind.LIST_APPS, targetPackage = "com.android.settings"),
            DeviceActionRequest(action = DeviceActionKind.TAP_TEXT, queryText = "Submit"),
            DeviceActionRequest(action = DeviceActionKind.LONG_PRESS, x = 50, y = 80, durationMs = 650L),
            DeviceActionRequest(action = DeviceActionKind.DOUBLE_TAP, x = 50, y = 80),
            DeviceActionRequest(action = DeviceActionKind.SCROLL_FIND, queryText = "Settings", direction = "DOWN", maxScrolls = 5),
            DeviceActionRequest(action = DeviceActionKind.WAIT_FOR, queryText = "Loaded", timeoutMs = 2_000L),
            DeviceActionRequest(action = DeviceActionKind.CLIPBOARD_READ),
            DeviceActionRequest(action = DeviceActionKind.CLIPBOARD_WRITE, text = "copied"),
        )

        // All new actions are fail-closed when masterEnabled = false or emergencyStopped = true
        for (req in newKinds) {
            assertFalse("Expected ${req.action} blocked when master disabled", guard.evaluate(req, disabledPolicy, false).allowed)
            assertFalse("Expected ${req.action} blocked during emergency stop", guard.evaluate(req, enabled, true).allowed)
        }

        // Device metadata queries GET_CONTEXT and LIST_APPS succeed even when foreground app is in blockedPackages
        assertTrue(guard.evaluate(DeviceActionRequest(action = DeviceActionKind.GET_CONTEXT, targetPackage = "com.android.settings"), enabled, false).allowed)
        assertTrue(guard.evaluate(DeviceActionRequest(action = DeviceActionKind.LIST_APPS, targetPackage = "com.android.settings"), enabled, false).allowed)

        // Interactive / screen-inspection new actions remain blocked when foreground package is blocked
        assertFalse(guard.evaluate(DeviceActionRequest(action = DeviceActionKind.TAP_TEXT, queryText = "Pay", targetPackage = "com.eg.android.AlipayGphone"), enabled, false).allowed)
        assertFalse(guard.evaluate(DeviceActionRequest(action = DeviceActionKind.LONG_PRESS, x = 10, y = 10, targetPackage = "com.tencent.mm"), enabled, false).allowed)
        assertFalse(guard.evaluate(DeviceActionRequest(action = DeviceActionKind.DOUBLE_TAP, x = 10, y = 10, targetPackage = "com.tencent.mm"), enabled, false).allowed)
        assertFalse(guard.evaluate(DeviceActionRequest(action = DeviceActionKind.SCROLL_FIND, queryText = "Pay", targetPackage = "com.tencent.mm"), enabled, false).allowed)
        assertFalse(guard.evaluate(DeviceActionRequest(action = DeviceActionKind.WAIT_FOR, queryText = "Pay", targetPackage = "com.tencent.mm"), enabled, false).allowed)
        assertFalse(guard.evaluate(DeviceActionRequest(action = DeviceActionKind.CLIPBOARD_READ, targetPackage = "com.tencent.mm"), enabled, false).allowed)
        assertFalse(guard.evaluate(DeviceActionRequest(action = DeviceActionKind.CLIPBOARD_WRITE, text = "hi", targetPackage = "com.tencent.mm"), enabled, false).allowed)

        // Parameter validation for new actions
        assertFalse(guard.evaluate(DeviceActionRequest(action = DeviceActionKind.TAP_TEXT), enabled, false).allowed)
        assertTrue(guard.evaluate(DeviceActionRequest(action = DeviceActionKind.TAP_TEXT, viewId = "btn_ok"), enabled, false).allowed)
        assertFalse(guard.evaluate(DeviceActionRequest(action = DeviceActionKind.LONG_PRESS, x = -1, y = 10, durationMs = 650L), enabled, false).allowed)
        assertFalse(guard.evaluate(DeviceActionRequest(action = DeviceActionKind.LONG_PRESS, x = 10, y = 10, durationMs = 50L), enabled, false).allowed)
        assertTrue(guard.evaluate(DeviceActionRequest(action = DeviceActionKind.LONG_PRESS, x = 10, y = 10, durationMs = 650L), enabled, false).allowed)
        assertFalse(guard.evaluate(DeviceActionRequest(action = DeviceActionKind.DOUBLE_TAP, x = null, y = 10), enabled, false).allowed)
        assertTrue(guard.evaluate(DeviceActionRequest(action = DeviceActionKind.DOUBLE_TAP, x = 10, y = 10), enabled, false).allowed)
        assertFalse(guard.evaluate(DeviceActionRequest(action = DeviceActionKind.SCROLL_FIND, queryText = "", direction = "DOWN"), enabled, false).allowed)
        assertFalse(guard.evaluate(DeviceActionRequest(action = DeviceActionKind.SCROLL_FIND, queryText = "ok", direction = "DIAGONAL"), enabled, false).allowed)
        assertFalse(guard.evaluate(DeviceActionRequest(action = DeviceActionKind.SCROLL_FIND, queryText = "ok", maxScrolls = 25), enabled, false).allowed)
        assertTrue(guard.evaluate(DeviceActionRequest(action = DeviceActionKind.SCROLL_FIND, queryText = "ok", direction = "UP", maxScrolls = 3), enabled, false).allowed)
        assertFalse(guard.evaluate(DeviceActionRequest(action = DeviceActionKind.WAIT_FOR, queryText = "ok", timeoutMs = 50L), enabled, false).allowed)
        assertTrue(guard.evaluate(DeviceActionRequest(action = DeviceActionKind.WAIT_FOR, queryText = "ok", timeoutMs = 1_000L), enabled, false).allowed)
        assertFalse(guard.evaluate(DeviceActionRequest(action = DeviceActionKind.CLIPBOARD_WRITE, text = "   "), enabled, false).allowed)
        assertTrue(guard.evaluate(DeviceActionRequest(action = DeviceActionKind.CLIPBOARD_WRITE, text = "hello"), enabled, false).allowed)
        assertTrue(guard.requiresUserConfirmation(DeviceActionRequest(action = DeviceActionKind.CLIPBOARD_WRITE, text = "hi"), enabled))
        assertTrue(guard.isReadOnlyAction(DeviceActionKind.GET_CONTEXT))
        assertTrue(guard.isReadOnlyAction(DeviceActionKind.LIST_APPS))
        assertFalse(guard.isReadOnlyAction(DeviceActionKind.TAP_TEXT))
    }
}
