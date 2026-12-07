package com.agymobile.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudLinuxWebViewHelperTest {

    // --- User-Agent sanitization ---

    @Test
    fun `sanitizeWebViewUserAgent removes the embedded wv marker`() {
        val system = "Mozilla/5.0 (Linux; Android 13; V2312A Build/TP1A.220624.014; wv) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/116.0.0.0 Mobile Safari/537.36"
        val sanitized = sanitizeWebViewUserAgent(system)
        assertFalse("UA must not contain '; wv)'", sanitized.contains("; wv)"))
        assertFalse("UA must not contain 'wv'", sanitized.contains("wv"))
        assertTrue(sanitized.contains("Android 13"))
    }

    @Test
    fun `sanitizeWebViewUserAgent handles null and blank`() {
        assertEquals(DESKTOP_CHROME_USER_AGENT, sanitizeWebViewUserAgent(null))
        assertEquals(DESKTOP_CHROME_USER_AGENT, sanitizeWebViewUserAgent("   "))
    }

    @Test
    fun `buildSafeUserAgent switches to desktop chrome UA in desktop mode`() {
        val system = "Mozilla/5.0 (Linux; Android 13; wv) Chrome/116.0.0.0"
        assertEquals(DESKTOP_CHROME_USER_AGENT, buildSafeUserAgent(system, desktopMode = true))
        assertEquals(sanitizeWebViewUserAgent(system), buildSafeUserAgent(system, desktopMode = false))
    }

    // --- URL protocol whitelist ---

    @Test
    fun `isAllowedWebUrl permits antigravity and google accounts over https`() {
        assertTrue(isAllowedWebUrl("https://antigravity.google.com"))
        assertTrue(isAllowedWebUrl("https://accounts.google.com/ServiceLogin?passive=1209600&continue=https://antigravity.google.com/"))
        assertTrue(isAllowedWebUrl("http://example.com/path?q=1#frag"))
    }

    @Test
    fun `isAllowedWebUrl blocks non-http schemes`() {
        assertFalse(isAllowedWebUrl("file:///etc/passwd"))
        assertFalse(isAllowedWebUrl("content://com.android.providers/x"))
        assertFalse(isAllowedWebUrl("javascript:alert(1)"))
        assertFalse(isAllowedWebUrl("intent://scan/#Intent;end"))
        assertFalse(isAllowedWebUrl("data:text/html,<h1>x</h1>"))
        assertFalse(isAllowedWebUrl("blob:https://example.com/abc"))
        assertFalse(isAllowedWebUrl(""))
        assertFalse(isAllowedWebUrl(null))
    }

    @Test
    fun `isAllowedWebUrl rejects empty or malformed hosts`() {
        assertFalse(isAllowedWebUrl("https://"))
        assertFalse(isAllowedWebUrl("https:///path"))
        assertFalse(isAllowedWebUrl("https://   "))
    }

    @Test
    fun `sanitizeBrowserUrl normalizes bare hosts and blocks dangerous schemes`() {
        assertEquals("https://antigravity.google.com", sanitizeBrowserUrl("antigravity.google.com"))
        assertEquals("https://antigravity.google.com", sanitizeBrowserUrl("https://antigravity.google.com"))
        assertNull(sanitizeBrowserUrl("file:///etc/passwd"))
        assertNull(sanitizeBrowserUrl("javascript:alert(1)"))
        assertNull(sanitizeBrowserUrl("intent://scan/#Intent;end"))
        assertNull(sanitizeBrowserUrl("content://x"))
        assertNull(sanitizeBrowserUrl("data:text/html,x"))
        assertNull(sanitizeBrowserUrl("   "))
    }

    @Test
    fun `extractUrlScheme parses schemes without regex`() {
        assertEquals("https", extractUrlScheme("https://antigravity.google.com"))
        assertEquals("http", extractUrlScheme("HTTP://example.com"))
        assertEquals("javascript", extractUrlScheme("javascript:alert(1)"))
        assertEquals("file", extractUrlScheme("file:///etc/passwd"))
        assertNull(extractUrlScheme("antigravity.google.com"))
        assertNull(extractUrlScheme(""))
    }
}
