package com.agymobile.runtime

import com.agymobile.contract.SidecarPanelSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DefaultSidecarHostGuardTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val guard = DefaultSidecarHostGuard()

    private fun loopbackPanel(
        url: String,
        requiresToken: Boolean = true,
    ) = SidecarPanelSpec(
        id = "panel-loopback",
        pluginId = "test-plugin",
        title = "Test Loopback Panel",
        entryUrl = url,
        isLoopback = true,
        requiresBearerToken = requiresToken,
    )

    private fun staticPanel(
        url: String,
        requiresToken: Boolean = true,
    ) = SidecarPanelSpec(
        id = "panel-static",
        pluginId = "test-plugin",
        title = "Test Static Panel",
        entryUrl = url,
        isLoopback = false,
        requiresBearerToken = requiresToken,
    )

    @Test
    fun `allows valid loopback 127_0_0_1 and localhost URLs across port range 1024 to 65535`() {
        val validUrls = listOf(
            "http://127.0.0.1:1024/",
            "http://127.0.0.1:8765/ui/panel?mode=compact#top",
            "http://localhost:3000/dashboard",
            "http://LOCALHOST:65535",
        )

        for (url in validUrls) {
            val decision = guard.authorize(loopbackPanel(url, requiresToken = true))
            assertTrue("Expected '$url' to be allowed, got rejectReason=${decision.rejectReason}", decision.allowed)
            assertNotNull(decision.sanitizedUrl)
            assertNotNull(decision.bearerToken)
            assertEquals(64, decision.bearerToken!!.length)
            assertNull(decision.rejectReason)
        }

        val noTokenDecision = guard.authorize(loopbackPanel("http://127.0.0.1:8765/", requiresToken = false))
        assertTrue(noTokenDecision.allowed)
        assertNull(noTokenDecision.bearerToken)
    }

    @Test
    fun `blocks out-of-range ports external domains private LAN IPs userinfo spoofing and dangerous schemes`() {
        val blockedUrls = listOf(
            // Port out of bounds or omitted
            "http://127.0.0.1/no-port",
            "http://127.0.0.1:0/",
            "http://127.0.0.1:80/",
            "http://127.0.0.1:443/",
            "http://127.0.0.1:1023/",
            "http://127.0.0.1:65536/",
            // Non-loopback hosts / private LAN / 0.0.0.0 / public domains
            "http://0.0.0.0:8765/",
            "http://192.168.1.10:8765/",
            "http://10.0.0.5:8765/",
            "http://172.16.0.1:8765/",
            "http://google.com:8765/",
            "http://127.0.0.1.evil.com:8765/",
            "http://localhost.evil.com:8765/",
            // Userinfo '@' spoofing & backslash tricks
            "http://127.0.0.1@evil.com:8765/",
            "http://user:pass@127.0.0.1:8765/",
            "http://127.0.0.1:8765@evil.com/",
            "http://127.0.0.1\\@evil.com:8765/",
            // Path traversal & control chars
            "http://127.0.0.1:8765/panel/../../secret",
            "http://127.0.0.1:8765/%2e%2e/secret",
            "http://127.0.0.1:8765/panel\r\nX-Injected: 1",
            // Disallowed schemes
            "https://127.0.0.1:8765/",
            "https://antigravity.google.com/",
            "javascript:alert(1)",
            "JAVASCRIPT:void(0)",
            "content://com.android.contacts/data",
            "data:text/html,<script>alert(1)</script>",
            "intent://example#Intent;scheme=https;end",
            "about:blank",
            "",
        )

        for (badUrl in blockedUrls) {
            val decision = guard.authorize(loopbackPanel(badUrl))
            assertFalse("Expected '$badUrl' to be blocked", decision.allowed)
            assertNull(decision.bearerToken)
            assertNotNull("Expected rejectReason for '$badUrl'", decision.rejectReason)
        }
    }

    @Test
    fun `allows sandboxed static HTML files and rejects escapes non-HTML and prefix spoofing`() {
        val sandboxRoot = tempFolder.newFolder("sandbox")
        val siblingSpoofRoot = File(sandboxRoot.parentFile, "${sandboxRoot.name}-evil").apply { mkdirs() }

        val validHtml = File(sandboxRoot, "panel.html").apply { writeText("<html>ok</html>") }
        val validHtm = File(sandboxRoot, "nested/view.htm").apply {
            parentFile?.mkdirs()
            writeText("<html>nested</html>")
        }
        val nonHtml = File(sandboxRoot, "script.js").apply { writeText("alert(1)") }
        val spoofedSiblingHtml = File(siblingSpoofRoot, "index.html").apply { writeText("<html>evil</html>") }
        val outsideHtml = File(tempFolder.root, "outside.html").apply { writeText("<html>outside</html>") }

        val allowedRoots = listOf(sandboxRoot.absolutePath)

        // Valid .html and .htm inside sandbox
        val okHtml = guard.authorize(staticPanel(validHtml.toURI().toString()), allowedRoots)
        assertTrue("Expected valid .html to pass: ${okHtml.rejectReason}", okHtml.allowed)
        assertNotNull(okHtml.bearerToken)

        val okHtm = guard.authorize(staticPanel("${validHtm.toURI()}?tab=1#sec"), allowedRoots)
        assertTrue("Expected valid .htm with query/fragment to pass: ${okHtm.rejectReason}", okHtm.allowed)
        assertTrue(okHtm.sanitizedUrl!!.contains("?tab=1#sec"))

        // Reject when allowedStaticRoots is empty
        val noRoots = guard.authorize(staticPanel(validHtml.toURI().toString()), emptyList())
        assertFalse(noRoots.allowed)

        // Reject non-HTML extension
        val badExt = guard.authorize(staticPanel(nonHtml.toURI().toString()), allowedRoots)
        assertFalse(badExt.allowed)

        // Reject sibling directory sharing path prefix (`sandbox-evil` vs `sandbox`)
        val prefixSpoof = guard.authorize(staticPanel(spoofedSiblingHtml.toURI().toString()), allowedRoots)
        assertFalse(prefixSpoof.allowed)

        // Reject outside sandbox
        val outside = guard.authorize(staticPanel(outsideHtml.toURI().toString()), allowedRoots)
        assertFalse(outside.allowed)

        // Reject `..` traversal in file URI
        val traversalUri = validHtml.toURI().toString().replace("panel.html", "../outside.html")
        val traversal = guard.authorize(staticPanel(traversalUri), allowedRoots)
        assertFalse(traversal.allowed)

        // Reject remote file:// authority
        val remoteFile = guard.authorize(staticPanel("file://evil.example.com/share/index.html"), allowedRoots)
        assertFalse(remoteFile.allowed)
    }

    @Test
    fun `authorizeNavigationUrl pins navigation to active panel origin or static sandbox`() {
        val activeLoopback = loopbackPanel("http://127.0.0.1:8765/index")

        // Same host & port navigation allowed
        val sameOrigin = guard.authorizeNavigationUrl(
            url = "http://127.0.0.1:8765/details?id=42",
            activePanel = activeLoopback,
        )
        assertTrue(sameOrigin.allowed)
        assertEquals("http://127.0.0.1:8765/details?id=42", sameOrigin.sanitizedUrl)

        // Cross-port loopback navigation blocked
        val otherPort = guard.authorizeNavigationUrl(
            url = "http://127.0.0.1:9222/json",
            activePanel = activeLoopback,
        )
        assertFalse(otherPort.allowed)

        // Cross-host (localhost vs 127.0.0.1) blocked
        val otherHost = guard.authorizeNavigationUrl(
            url = "http://localhost:8765/details",
            activePanel = activeLoopback,
        )
        assertFalse(otherHost.allowed)

        // Loopback -> file:// navigation blocked even when root is allowed
        val sandboxRoot = tempFolder.newFolder("nav-sandbox")
        val pageA = File(sandboxRoot, "a.html").apply { writeText("<html>a</html>") }
        val pageB = File(sandboxRoot, "b.html").apply { writeText("<html>b</html>") }
        val roots = listOf(sandboxRoot.absolutePath)

        assertFalse(
            guard.authorizeNavigationUrl(
                url = pageA.toURI().toString(),
                activePanel = activeLoopback,
                allowedStaticRoots = roots,
            ).allowed,
        )

        // Static panel -> another static HTML inside sandbox allowed, -> loopback HTTP blocked
        val activeStatic = staticPanel(pageA.toURI().toString())
        assertTrue(
            guard.authorizeNavigationUrl(
                url = pageB.toURI().toString(),
                activePanel = activeStatic,
                allowedStaticRoots = roots,
            ).allowed,
        )
        assertFalse(
            guard.authorizeNavigationUrl(
                url = "http://127.0.0.1:8765/index",
                activePanel = activeStatic,
                allowedStaticRoots = roots,
            ).allowed,
        )
    }

    @Test
    fun `rotateSessionToken generates unique 64-char hex tokens and updates active authorization`() {
        val hexRegex = Regex("^[0-9a-f]{64}$")
        val seen = HashSet<String>()
        val initial = guard.currentSessionToken()
        assertTrue(hexRegex.matches(initial))
        seen.add(initial)

        repeat(32) {
            val rotated = guard.rotateSessionToken()
            assertTrue("Expected 64-char lowercase hex token, got '$rotated'", hexRegex.matches(rotated))
            assertTrue("Expected unique rotated token", seen.add(rotated))
        }

        val latest = guard.rotateSessionToken()
        assertNotEquals(initial, latest)
        val decision = guard.authorize(loopbackPanel("http://127.0.0.1:8765/panel"))
        assertTrue(decision.allowed)
        assertEquals(latest, decision.bearerToken)
    }
}
