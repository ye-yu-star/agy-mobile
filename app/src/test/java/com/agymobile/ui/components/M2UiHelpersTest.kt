package com.agymobile.ui.components

import com.agymobile.ui.screen.AutomationCronPreset
import com.agymobile.ui.screen.AutomationTaskUiItem
import com.agymobile.ui.screen.CronValidationError
import com.agymobile.ui.screen.buildFallbackSidecarJson
import com.agymobile.ui.screen.matchCronPreset
import com.agymobile.ui.screen.validateCronExpression
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class M2UiHelpersTest {

    // --- Address bar input normalization (URL / Search / Dangerous scheme blocking) ---

    @Test
    fun `resolveBrowserAddressInput keeps valid http and https URLs`() {
        val httpsResult = resolveBrowserAddressInput("https://antigravity.google.com/workspace")
        assertEquals(BrowserAddressResolutionKind.URL, httpsResult.kind)
        assertEquals("https://antigravity.google.com/workspace", httpsResult.resolvedUrl)

        val httpResult = resolveBrowserAddressInput("http://127.0.0.1:8080/preview?tab=1")
        assertEquals(BrowserAddressResolutionKind.URL, httpResult.kind)
        assertEquals("http://127.0.0.1:8080/preview?tab=1", httpResult.resolvedUrl)
    }

    @Test
    fun `resolveBrowserAddressInput normalizes bare domains and loopback host ports`() {
        val domainResult = resolveBrowserAddressInput("antigravity.google.com")
        assertEquals(BrowserAddressResolutionKind.URL, domainResult.kind)
        assertEquals("https://antigravity.google.com", domainResult.resolvedUrl)

        val pathDomainResult = resolveBrowserAddressInput("github.com/google/antigravity")
        assertEquals(BrowserAddressResolutionKind.URL, pathDomainResult.kind)
        assertEquals("https://github.com/google/antigravity", pathDomainResult.resolvedUrl)

        val localhostResult = resolveBrowserAddressInput("localhost:3000/dashboard")
        assertEquals(BrowserAddressResolutionKind.URL, localhostResult.kind)
        assertEquals("http://localhost:3000/dashboard", localhostResult.resolvedUrl)

        val loopbackIpResult = resolveBrowserAddressInput("127.0.0.1:5173")
        assertEquals(BrowserAddressResolutionKind.URL, loopbackIpResult.kind)
        assertEquals("http://127.0.0.1:5173", loopbackIpResult.resolvedUrl)
    }

    @Test
    fun `resolveBrowserAddressInput converts plain keywords into search queries`() {
        val multiWord = resolveBrowserAddressInput("jetpack compose lazyrow key")
        assertEquals(BrowserAddressResolutionKind.SEARCH, multiWord.kind)
        assertEquals(
            "${DEFAULT_BROWSER_SEARCH_PREFIX}jetpack+compose+lazyrow+key",
            multiWord.resolvedUrl,
        )

        val singleWord = resolveBrowserAddressInput("antigravity")
        assertEquals(BrowserAddressResolutionKind.SEARCH, singleWord.kind)
        assertEquals("${DEFAULT_BROWSER_SEARCH_PREFIX}antigravity", singleWord.resolvedUrl)
    }

    @Test
    fun `resolveBrowserAddressInput blocks dangerous and non-http schemes`() {
        val dangerousInputs = listOf(
            "javascript:alert(1)",
            "JAVASCRIPT:void(0)",
            "file:///etc/passwd",
            "content://com.android.providers/settings",
            "intent://scan/#Intent;end",
            "data:text/html,<script>alert(1)</script>",
            "vbscript:msgbox(1)",
            "ftp://example.com/archive.tar.gz",
            "blob:https://example.com/uuid",
            "https://",
        )
        for (input in dangerousInputs) {
            val result = resolveBrowserAddressInput(input)
            assertEquals(
                "Expected BLOCKED_SCHEME for $input",
                BrowserAddressResolutionKind.BLOCKED_SCHEME,
                result.kind,
            )
            assertNull("Expected null resolvedUrl for $input", result.resolvedUrl)
        }
    }

    @Test
    fun `resolveBrowserAddressInput returns EMPTY for blank input`() {
        val empty = resolveBrowserAddressInput("   \t  ")
        assertEquals(BrowserAddressResolutionKind.EMPTY, empty.kind)
        assertNull(empty.resolvedUrl)
    }

    @Test
    fun `extractDisplayHost extracts clean host without Android Uri`() {
        assertEquals("antigravity.google.com", extractDisplayHost("https://antigravity.google.com/sessions/1?x=2"))
        assertEquals("localhost:8080", extractDisplayHost("http://localhost:8080/api"))
        assertEquals("", extractDisplayHost("   "))
    }

    // --- Cron preset mapping ---

    @Test
    fun `matchCronPreset maps all four built-in presets and normalizes whitespace`() {
        assertEquals(AutomationCronPreset.EVERY_15_MINUTES, matchCronPreset("*/15 * * * *"))
        assertEquals(AutomationCronPreset.HOURLY, matchCronPreset("0  *   * * *"))
        assertEquals(AutomationCronPreset.DAILY_0900, matchCronPreset(" 0 9 * * * "))
        assertEquals(AutomationCronPreset.WEEKDAYS_0900, matchCronPreset("0 9 * * 1-5"))
        assertEquals(AutomationCronPreset.CUSTOM, matchCronPreset("30 18 * * 1,3,5"))
        assertEquals(AutomationCronPreset.CUSTOM, matchCronPreset("invalid"))
    }

    // --- Frontend Cron 5-field basic validation ---

    @Test
    fun `validateCronExpression accepts valid standard 5-field cron expressions`() {
        val validSamples = listOf(
            "* * * * *",
            "*/15 * * * *",
            "0 * * * *",
            "0 9 * * *",
            "0 9 * * 1-5",
            "0,15,30,45 8-18/2 1,15 1-12 0,7",
            "59 23 31 12 6",
        )
        for (expr in validSamples) {
            val result = validateCronExpression(expr)
            assertTrue("Expected valid cron for '$expr', got ${result.error}", result.isValid)
            assertNull(result.error)
        }
    }

    @Test
    fun `validateCronExpression rejects empty and wrong field count expressions`() {
        val empty = validateCronExpression("   ")
        assertFalse(empty.isValid)
        assertEquals(CronValidationError.EMPTY, empty.error)

        val fourFields = validateCronExpression("0 9 * *")
        assertFalse(fourFields.isValid)
        assertEquals(CronValidationError.INVALID_FIELD_COUNT, fourFields.error)

        val sixFields = validateCronExpression("0 0 9 * * *")
        assertFalse(sixFields.isValid)
        assertEquals(CronValidationError.INVALID_FIELD_COUNT, sixFields.error)
    }

    @Test
    fun `validateCronExpression pinpoints invalid individual fields`() {
        assertEquals(CronValidationError.INVALID_MINUTE, validateCronExpression("60 * * * *").error)
        assertEquals(CronValidationError.INVALID_MINUTE, validateCronExpression("*/0 * * * *").error)
        assertEquals(CronValidationError.INVALID_MINUTE, validateCronExpression("20-10 * * * *").error)
        assertEquals(CronValidationError.INVALID_MINUTE, validateCronExpression("1,,2 * * * *").error)
        assertEquals(CronValidationError.INVALID_HOUR, validateCronExpression("0 24 * * *").error)
        assertEquals(CronValidationError.INVALID_DAY_OF_MONTH, validateCronExpression("0 9 0 * *").error)
        assertEquals(CronValidationError.INVALID_DAY_OF_MONTH, validateCronExpression("0 9 32 * *").error)
        assertEquals(CronValidationError.INVALID_MONTH, validateCronExpression("0 9 1 13 *").error)
        assertEquals(CronValidationError.INVALID_DAY_OF_WEEK, validateCronExpression("0 9 * * 8").error)
        assertEquals(CronValidationError.INVALID_DAY_OF_WEEK, validateCronExpression("0 9 * * MON").error)
    }

    @Test
    fun `buildFallbackSidecarJson emits desktop builtin schedule schema`() {
        val json = buildFallbackSidecarJson(
            listOf(
                AutomationTaskUiItem(
                    id = "task-1",
                    name = "Morning Sync",
                    cronExpression = "0 9 * * 1-5",
                    prompt = "Inspect build status",
                    projectId = "default",
                    projectName = "Default Workspace",
                    environment = "LOCAL_SANDBOX",
                    enabled = true,
                    lastRunStatus = "SUCCESS",
                    lastRunTimeText = "09:00",
                    lastRunSummary = "All checks passed",
                    nextRunTimeText = "Tomorrow 09:00",
                ),
            ),
        )
        assertTrue(json.contains("\"builtin: schedule\""))
        assertTrue(json.contains("\"cron\": \"0 9 * * 1-5\""))
        assertTrue(json.contains("\"name\": \"Morning Sync\""))
    }
}
