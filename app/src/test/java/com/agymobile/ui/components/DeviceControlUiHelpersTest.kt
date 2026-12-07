package com.agymobile.ui.components

import com.agymobile.ui.screen.DEFAULT_MAX_ACTIONS_PER_MINUTE
import com.agymobile.ui.screen.DEVICE_ACTION_RATE_PRESETS
import com.agymobile.ui.screen.DeviceControlStatusBadge
import com.agymobile.ui.screen.DeviceControlUiState
import com.agymobile.ui.screen.MAX_ANDROID_PACKAGE_NAME_LENGTH
import com.agymobile.ui.screen.PackageNameValidationError
import com.agymobile.ui.screen.ShizukuStatusBadge
import com.agymobile.ui.screen.normalizeMaxActionsPerMinute
import com.agymobile.ui.screen.resolveDeviceControlStatusBadge
import com.agymobile.ui.screen.resolveShizukuStatusBadge
import com.agymobile.ui.screen.validateAndroidPackageName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceControlUiHelpersTest {

    // --- Android package name validation ---

    @Test
    fun `validateAndroidPackageName accepts valid reverse-domain package names`() {
        val validSamples = listOf(
            "com.example.app",
            "com.eg.android.AlipayGphone",
            "com.tencent.mm",
            "org.bank_app.v2_client",
            "  io.agy.mobile_2026  ",
            "a.b",
            "a." + "b".repeat(MAX_ANDROID_PACKAGE_NAME_LENGTH - 2),
        )
        for (raw in validSamples) {
            val result = validateAndroidPackageName(raw)
            assertTrue("Expected '$raw' to be valid, got ${result.error}", result.isValid)
            assertNull(result.error)
            assertEquals(raw.trim(), result.normalizedPackage)
        }
    }

    @Test
    fun `validateAndroidPackageName rejects empty too-long missing-dot invalid segments and duplicates`() {
        assertEquals(
            PackageNameValidationError.EMPTY,
            validateAndroidPackageName("").error,
        )
        assertEquals(
            PackageNameValidationError.EMPTY,
            validateAndroidPackageName("   ").error,
        )
        assertEquals(
            PackageNameValidationError.TOO_LONG,
            validateAndroidPackageName("a." + "b".repeat(MAX_ANDROID_PACKAGE_NAME_LENGTH - 1)).error,
        )

        val missingDotSamples = listOf("alipay", "com_example_app", "App123")
        for (sample in missingDotSamples) {
            val res = validateAndroidPackageName(sample)
            assertFalse(res.isValid)
            assertEquals(
                "Expected MISSING_DOT for '$sample'",
                PackageNameValidationError.MISSING_DOT,
                res.error,
            )
        }

        val invalidSegmentSamples = listOf(
            ".com.example",
            "com.example.",
            "com..example",
            "123.example.app",
            "com.2app.client",
            "com._private.app",
            "com.example-app.client",
            "com.example.app name",
            "com.example/app",
            "com.example.应用",
            "com.example.app;rm",
        )
        for (sample in invalidSegmentSamples) {
            val res = validateAndroidPackageName(sample)
            assertFalse(res.isValid)
            assertEquals(
                "Expected INVALID_SEGMENT for '$sample'",
                PackageNameValidationError.INVALID_SEGMENT,
                res.error,
            )
        }

        val dup = validateAndroidPackageName(
            raw = "  COM.TENCENT.MM ",
            existingPackages = listOf("com.eg.android.AlipayGphone", "com.tencent.mm"),
        )
        assertFalse(dup.isValid)
        assertEquals(PackageNameValidationError.DUPLICATE, dup.error)
    }

    // --- Actions-per-minute rate limit preset normalization ---

    @Test
    fun `normalizeMaxActionsPerMinute preserves supported presets and snaps out-of-band inputs safely`() {
        assertEquals(listOf(10, 20, 30, 60), DEVICE_ACTION_RATE_PRESETS)
        for (preset in DEVICE_ACTION_RATE_PRESETS) {
            assertEquals(preset, normalizeMaxActionsPerMinute(preset))
        }

        // Non-positive falls back to default (30)
        assertEquals(DEFAULT_MAX_ACTIONS_PER_MINUTE, normalizeMaxActionsPerMinute(0))
        assertEquals(DEFAULT_MAX_ACTIONS_PER_MINUTE, normalizeMaxActionsPerMinute(-1))
        assertEquals(DEFAULT_MAX_ACTIONS_PER_MINUTE, normalizeMaxActionsPerMinute(-100))

        // Extremes clamp to lowest / highest preset
        assertEquals(10, normalizeMaxActionsPerMinute(1))
        assertEquals(10, normalizeMaxActionsPerMinute(9))
        assertEquals(60, normalizeMaxActionsPerMinute(61))
        assertEquals(60, normalizeMaxActionsPerMinute(500))

        // Midpoints break ties toward the lower (safer) preset
        assertEquals(10, normalizeMaxActionsPerMinute(15))
        assertEquals(20, normalizeMaxActionsPerMinute(16))
        assertEquals(20, normalizeMaxActionsPerMinute(25))
        assertEquals(30, normalizeMaxActionsPerMinute(26))
        assertEquals(30, normalizeMaxActionsPerMinute(45))
        assertEquals(60, normalizeMaxActionsPerMinute(46))
    }

    // --- Status badges & Kill Switch banner mode ---

    @Test
    fun `resolveDeviceControlStatusBadge prioritizes emergency stop then disabled then active channels`() {
        // Emergency stop always wins
        assertEquals(
            DeviceControlStatusBadge.EMERGENCY_STOPPED,
            resolveDeviceControlStatusBadge(
                DeviceControlUiState(
                    masterEnabled = true,
                    accessibilityConnected = true,
                    emergencyStopped = true,
                ),
            ),
        )
        assertEquals(
            DeviceControlStatusBadge.EMERGENCY_STOPPED,
            resolveDeviceControlStatusBadge(
                DeviceControlUiState(
                    masterEnabled = false,
                    emergencyStopped = true,
                ),
            ),
        )

        // Master disabled
        assertEquals(
            DeviceControlStatusBadge.DISABLED,
            resolveDeviceControlStatusBadge(
                DeviceControlUiState(
                    masterEnabled = false,
                    accessibilityConnected = true,
                    emergencyStopped = false,
                ),
            ),
        )

        // Master enabled + Accessibility connected -> READY
        assertEquals(
            DeviceControlStatusBadge.READY,
            resolveDeviceControlStatusBadge(
                DeviceControlUiState(
                    masterEnabled = true,
                    accessibilityConnected = true,
                ),
            ),
        )

        // Master enabled + Shizuku allowed & authorized -> READY
        assertEquals(
            DeviceControlStatusBadge.READY,
            resolveDeviceControlStatusBadge(
                DeviceControlUiState(
                    masterEnabled = true,
                    accessibilityConnected = false,
                    allowShizuku = true,
                    shizukuAvailable = true,
                    shizukuAuthorized = true,
                ),
            ),
        )

        // Master enabled without active channel -> AWAITING_CHANNEL
        assertEquals(
            DeviceControlStatusBadge.AWAITING_CHANNEL,
            resolveDeviceControlStatusBadge(
                DeviceControlUiState(
                    masterEnabled = true,
                    accessibilityConnected = false,
                    allowShizuku = false,
                    shizukuAvailable = true,
                    shizukuAuthorized = true,
                ),
            ),
        )
        assertEquals(
            DeviceControlStatusBadge.AWAITING_CHANNEL,
            resolveDeviceControlStatusBadge(
                DeviceControlUiState(
                    masterEnabled = true,
                    accessibilityConnected = false,
                    allowShizuku = true,
                    shizukuAvailable = true,
                    shizukuAuthorized = false,
                ),
            ),
        )
    }

    @Test
    fun `resolveShizukuStatusBadge classifies installed authorization states accurately`() {
        assertEquals(
            ShizukuStatusBadge.NOT_INSTALLED,
            resolveShizukuStatusBadge(available = false, authorized = false),
        )
        assertEquals(
            ShizukuStatusBadge.NOT_INSTALLED,
            resolveShizukuStatusBadge(available = false, authorized = true),
        )
        assertEquals(
            ShizukuStatusBadge.UNAUTHORIZED,
            resolveShizukuStatusBadge(available = true, authorized = false),
        )
        assertEquals(
            ShizukuStatusBadge.AUTHORIZED,
            resolveShizukuStatusBadge(available = true, authorized = true),
        )
    }

    @Test
    fun `resolveKillSwitchBannerMode and visibility handle all master and emergency combinations`() {
        assertEquals(
            KillSwitchBannerMode.HIDDEN,
            resolveKillSwitchBannerMode(masterEnabled = false, emergencyStopped = false),
        )
        assertFalse(shouldShowDeviceKillSwitchBanner(masterEnabled = false, emergencyStopped = false))

        assertEquals(
            KillSwitchBannerMode.ACTIVE,
            resolveKillSwitchBannerMode(masterEnabled = true, emergencyStopped = false),
        )
        assertTrue(shouldShowDeviceKillSwitchBanner(masterEnabled = true, emergencyStopped = false))

        assertEquals(
            KillSwitchBannerMode.EMERGENCY_STOPPED,
            resolveKillSwitchBannerMode(masterEnabled = true, emergencyStopped = true),
        )
        assertTrue(shouldShowDeviceKillSwitchBanner(masterEnabled = true, emergencyStopped = true))

        assertEquals(
            KillSwitchBannerMode.EMERGENCY_STOPPED,
            resolveKillSwitchBannerMode(masterEnabled = false, emergencyStopped = true),
        )
        assertTrue(shouldShowDeviceKillSwitchBanner(masterEnabled = false, emergencyStopped = true))
    }
}
