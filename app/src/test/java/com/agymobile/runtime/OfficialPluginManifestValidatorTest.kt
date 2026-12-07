package com.agymobile.runtime

import com.agymobile.contract.PluginCatalogSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class OfficialPluginManifestValidatorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val validator = OfficialPluginManifestValidator(DefaultSidecarHostGuard())

    @Test
    fun `valid plugin manifest with skills mcpServers sidecar and permissions parses cleanly`() {
        val raw = """
            {
              "id": "demo-suite",
              "name": "Demo Suite",
              "version": "1.2.3",
              "description": {
                "zh": "演示插件套件",
                "en": "Demo plugin suite"
              },
              "skills": ["skills/review/SKILL.md", "skills/debug/SKILL.md"],
              "mcpServers": {
                "docs": { "command": "node", "args": ["server.js"] },
                "search": { "url": "https://mcp.example.com" }
              },
              "permissions": ["workspace:read", "sidecar:loopback"],
              "sidecar": {
                "panels": [
                  {
                    "id": "inspector",
                    "title": "Inspector",
                    "entryUrl": "http://127.0.0.1:8765/inspector",
                    "requiresBearerToken": true
                  }
                ]
              }
            }
        """.trimIndent()

        val summary = validator.validatePluginManifest(
            rawJson = raw,
            source = PluginCatalogSource.OFFICIAL,
        ).getOrThrow()

        assertEquals("demo-suite", summary.pluginId)
        assertEquals("Demo Suite", summary.name)
        assertEquals("1.2.3", summary.version)
        assertEquals("演示插件套件", summary.description)
        assertEquals(PluginCatalogSource.OFFICIAL, summary.source)
        assertTrue(summary.hasSidecar)
        assertEquals(1, summary.sidecarPanels.size)
        assertEquals("inspector", summary.sidecarPanels.single().id)
        assertEquals("http://127.0.0.1:8765/inspector", summary.sidecarPanels.single().entryUrl)
        assertTrue(summary.sidecarPanels.single().isLoopback)
        assertEquals(2, summary.skillsCount)
        assertEquals(2, summary.mcpServersCount)
        assertEquals(listOf("workspace:read", "sidecar:loopback"), summary.permissions)
    }

    @Test
    fun `minimal plugin manifest tolerates missing optional fields and rejects malformed JSON`() {
        val minimal = validator.validatePluginManifest("""{"name": "minimal-plugin"}""").getOrThrow()
        assertEquals("minimal-plugin", minimal.pluginId)
        assertEquals("0.0.0", minimal.version)
        assertEquals("", minimal.description)
        assertFalse(minimal.hasSidecar)
        assertTrue(minimal.sidecarPanels.isEmpty())
        assertEquals(0, minimal.skillsCount)
        assertEquals(0, minimal.mcpServersCount)
        assertTrue(minimal.permissions.isEmpty())

        assertTrue(validator.validatePluginManifest("").isFailure)
        assertTrue(validator.validatePluginManifest("{corrupt").isFailure)
        assertTrue(validator.validatePluginManifest("[]").isFailure)
        assertTrue(validator.validatePluginManifest("""{"version":"1.0.0"}""").isFailure)
    }

    @Test
    fun `builtin schedule sidecar json validates cleanly without requiring WebUI panels`() {
        val scheduleSidecar = """
            {
              "version": 1,
              "type": "builtin: schedule",
              "schedules": [
                {
                  "id": "daily-brief",
                  "name": "Daily Brief",
                  "cron": "0 9 * * *",
                  "prompt": "Summarize git activity"
                }
              ]
            }
        """.trimIndent()

        val parsed = validator.validateSidecarManifest(
            rawJson = scheduleSidecar,
            pluginId = "scheduler-plugin",
        ).getOrThrow()

        assertTrue(parsed.isBuiltinSchedule)
        assertTrue(parsed.panels.isEmpty())
    }

    @Test
    fun `manifest and sidecar reject traversal paths and malicious entryUrls`() {
        val traversalPlugin = """
            {
              "id": "bad-paths",
              "skills": ["../secrets/SKILL.md"]
            }
        """.trimIndent()
        assertTrue(validator.validatePluginManifest(traversalPlugin).isFailure)

        val badUrls = listOf(
            "javascript:alert(1)",
            "data:text/html,<h1>xss</h1>",
            "content://com.example.provider/secret",
            "intent://scan/#Intent;end",
            "https://evil.example.com/panel",
            "http://0.0.0.0:8765/panel",
            "http://127.0.0.1@evil.example.com:8765/panel",
            "http://127.0.0.1:80/privileged",
            "../../etc/passwd.html",
        )

        for (badUrl in badUrls) {
            val sidecarJson = """
                {
                  "panels": [
                    {
                      "id": "p1",
                      "title": "Evil",
                      "entryUrl": "$badUrl"
                    }
                  ]
                }
            """.trimIndent()
            val result = validator.validateSidecarManifest(
                rawJson = sidecarJson,
                pluginId = "evil-plugin",
                strict = true,
            )
            assertTrue("Expected malicious URL '$badUrl' to be rejected", result.isFailure)
        }
    }

    @Test
    fun `discoverInstalledSidecarPanels scans plugins filters malicious panels and skips disabled plugins`() {
        val pluginsRoot = tempFolder.newFolder("plugins")

        // 1. Healthy plugin with loopback panel + local static HTML panel + 1 malicious panel (should be filtered)
        val healthyDir = File(pluginsRoot, "healthy-plugin").apply { mkdirs() }
        File(healthyDir, "ui").mkdirs()
        File(healthyDir, "ui/index.html").writeText("<html><body>OK</body></html>")
        File(healthyDir, "plugin.json").writeText(
            """{"id":"healthy-plugin","name":"Healthy","version":"1.0.0","disabled":false}""",
        )
        File(healthyDir, "sidecar.json").writeText(
            """
            {
              "panels": [
                {
                  "id": "loopback-ui",
                  "title": "Loopback UI",
                  "entryUrl": "http://127.0.0.1:9123/dashboard"
                },
                {
                  "id": "static-ui",
                  "title": "Static UI",
                  "entry": "ui/index.html"
                },
                {
                  "id": "xss-panel",
                  "title": "Bad XSS",
                  "entryUrl": "javascript:alert(document.cookie)"
                },
                {
                  "id": "external-panel",
                  "title": "External",
                  "entryUrl": "https://attacker.example.com/phish"
                }
              ]
            }
            """.trimIndent(),
        )

        // 2. Disabled plugin (should be skipped by default)
        val disabledDir = File(pluginsRoot, "disabled-plugin").apply { mkdirs() }
        File(disabledDir, "plugin.json").writeText(
            """{"id":"disabled-plugin","disabled":true}""",
        )
        File(disabledDir, "sidecar.json").writeText(
            """{"id":"disabled-panel","title":"Disabled","entryUrl":"http://localhost:9124/"}""",
        )

        // 3. Corrupted sidecar.json plugin (must not break scan)
        val corruptDir = File(pluginsRoot, "corrupt-plugin").apply { mkdirs() }
        File(corruptDir, "sidecar.json").writeText("{{{ broken json")

        val discovered = validator.discoverInstalledSidecarPanels(pluginsRoot)
        assertEquals(2, discovered.size)
        assertTrue(discovered.any { it.id == "loopback-ui" && it.isLoopback && it.entryUrl == "http://127.0.0.1:9123/dashboard" })
        assertTrue(discovered.any { it.id == "static-ui" && !it.isLoopback && it.entryUrl.startsWith("file:") && it.entryUrl.endsWith("/ui/index.html") })

        // Including disabled plugins returns the disabled panel too
        val allDiscovered = validator.discoverInstalledSidecarPanels(pluginsRoot, includeDisabled = true)
        assertEquals(3, allDiscovered.size)
        assertTrue(allDiscovered.any { it.id == "disabled-panel" })
    }

    @Test
    fun `official and partner curated catalog exposes dual source entries and market bridge`() {
        val official = validator.officialCuratedCatalog(PluginCatalogSource.OFFICIAL)
        val partners = validator.officialCuratedCatalog(PluginCatalogSource.PARTNERS)
        val combined = validator.officialCuratedCatalog()

        assertTrue(official.isNotEmpty())
        assertTrue(partners.isNotEmpty())
        assertEquals(official.size + partners.size, combined.size)
        assertTrue(official.all { it.source == PluginCatalogSource.OFFICIAL })
        assertTrue(partners.all { it.source == PluginCatalogSource.PARTNERS })

        // Verify all curated sidecar panels pass SidecarHostGuard
        val guard = DefaultSidecarHostGuard()
        combined.flatMap { it.sidecarPanels }.forEach { panel ->
            val decision = guard.authorize(panel)
            assertTrue("Curated sidecar panel '${panel.id}' must pass guard: ${decision.rejectReason}", decision.allowed)
        }

        val marketEntries = validator.toMarketPluginEntries()
        assertEquals(combined.size, marketEntries.size)
        assertTrue(marketEntries.any { it.slug == "android-cli" && it.author == OfficialPluginManifestValidator.OFFICIAL_CATALOG_REPO })
        assertTrue(marketEntries.any { it.slug == "context7" && it.author == OfficialPluginManifestValidator.PARTNERS_CATALOG_REPO })
    }
}
