package com.agymobile.ui.components

import com.agymobile.ui.screen.CUSTOMIZATION_KIND_RULE
import com.agymobile.ui.screen.CUSTOMIZATION_KIND_SKILL
import com.agymobile.ui.screen.CUSTOMIZATION_KIND_WORKFLOW
import com.agymobile.ui.screen.CUSTOMIZATION_SCOPE_ALL
import com.agymobile.ui.screen.CUSTOMIZATION_SCOPE_GLOBAL
import com.agymobile.ui.screen.CUSTOMIZATION_SCOPE_WORKSPACE
import com.agymobile.ui.screen.CustomizationAssetUiItem
import com.agymobile.ui.screen.CustomizationNameValidationError
import com.agymobile.ui.screen.CustomizationTemplateUiItem
import com.agymobile.ui.screen.MAX_CUSTOMIZATION_ASSET_NAME_LENGTH
import com.agymobile.ui.screen.filterCustomizationAssets
import com.agymobile.ui.screen.filterCustomizationTemplates
import com.agymobile.ui.screen.normalizeCustomizationKind
import com.agymobile.ui.screen.normalizeCustomizationScope
import com.agymobile.ui.screen.validateCustomizationAssetName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class M3UiHelpersTest {

    // --- Sidecar default loopback navigation validator ---

    @Test
    fun `isDefaultSidecarLoopbackUrl permits valid loopback http and https URLs`() {
        val allowed = listOf(
            "http://127.0.0.1",
            "http://127.0.0.1:8765/",
            "http://127.0.0.1:5173/panel?tab=logs#bottom",
            "https://127.0.0.1:8443/api/status",
            "http://localhost",
            "http://localhost:3000/dashboard",
            "HTTPS://LOCALHOST:443/app",
            "http://[::1]:8080/preview",
            "https://[::1]/",
        )
        for (url in allowed) {
            assertTrue("Expected loopback URL to be allowed: $url", isDefaultSidecarLoopbackUrl(url))
        }
    }

    @Test
    fun `isDefaultSidecarLoopbackUrl blocks external hosts spoofing and dangerous schemes`() {
        val blocked = listOf(
            null,
            "",
            "   ",
            "https://example.com",
            "http://192.168.1.10:8080/",
            "http://0.0.0.0:8080/",
            "http://127.0.0.2:8080/",
            "http://127.0.0.1.evil.com/",
            "http://localhost.attacker.io:8080/",
            "http://evil-localhost:3000/",
            "http://127.0.0.1@evil.com/",
            "http://localhost:8080@evil.com/path",
            "http://user:pass@127.0.0.1:8080/",
            "http://127.0.0.1\\@evil.com/",
            "http://127.0.0.1:0/",
            "http://127.0.0.1:65536/",
            "http://127.0.0.1:abc/",
            "http://127.0.0.1:/",
            "http://[::2]:8080/",
            "http://[::1]:99999/",
            "file:///etc/passwd",
            "javascript:alert(1)",
            "content://com.android.providers/settings",
            "data:text/html,<script>alert(1)</script>",
            "intent://127.0.0.1/#Intent;end",
            "ws://127.0.0.1:8080/ws",
            "ftp://127.0.0.1/file",
            "http://127.0.0.1:8080/has space",
        )
        for (url in blocked) {
            assertFalse("Expected URL to be blocked: $url", isDefaultSidecarLoopbackUrl(url))
        }
    }

    @Test
    fun `buildSidecarAuthHeaders builds Bearer header and blocks empty or CRLF tokens`() {
        assertEquals(
            mapOf("Authorization" to "Bearer secret-token-123"),
            buildSidecarAuthHeaders("  secret-token-123  "),
        )
        assertEquals(emptyMap<String, String>(), buildSidecarAuthHeaders(null))
        assertEquals(emptyMap<String, String>(), buildSidecarAuthHeaders("   "))
        assertEquals(emptyMap<String, String>(), buildSidecarAuthHeaders("abc\r\nX-Injected: 1"))
        assertEquals(emptyMap<String, String>(), buildSidecarAuthHeaders("abc\nEvil: 1"))
    }

    @Test
    fun `resolveSidecarSecurityBadge classifies authorized loopback sandbox and blocked states`() {
        val base = SidecarPanelUiItem(
            id = "p1",
            pluginId = "demo-plugin",
            title = "Inspector",
            entryUrl = "http://127.0.0.1:8765/",
            isLoopback = true,
            isAuthorized = true,
            bearerToken = "tok_123",
        )
        assertEquals(
            SidecarSecurityBadgeKind.LOOPBACK_BEARER,
            resolveSidecarSecurityBadge(base, isEntryUrlAllowed = true),
        )
        assertEquals(
            SidecarSecurityBadgeKind.LOOPBACK_OPEN,
            resolveSidecarSecurityBadge(base.copy(bearerToken = null), isEntryUrlAllowed = true),
        )
        assertEquals(
            SidecarSecurityBadgeKind.SANDBOX_STATIC,
            resolveSidecarSecurityBadge(base.copy(isLoopback = false, bearerToken = null), isEntryUrlAllowed = true),
        )
        assertEquals(
            SidecarSecurityBadgeKind.BLOCKED,
            resolveSidecarSecurityBadge(base.copy(isAuthorized = false), isEntryUrlAllowed = true),
        )
        assertEquals(
            SidecarSecurityBadgeKind.BLOCKED,
            resolveSidecarSecurityBadge(base, isEntryUrlAllowed = false),
        )
    }

    // --- Customization asset safe name validation ---

    @Test
    fun `validateCustomizationAssetName accepts safe ASCII identifiers`() {
        val validNames = listOf(
            "code-review",
            "kotlin_style_v2",
            "ReleaseChecklist2026",
            "  a1-b2_c3  ",
            "a".repeat(MAX_CUSTOMIZATION_ASSET_NAME_LENGTH),
        )
        for (raw in validNames) {
            val result = validateCustomizationAssetName(raw)
            assertTrue("Expected '$raw' to be valid, got ${result.error}", result.isValid)
            assertNull(result.error)
            assertEquals(raw.trim(), result.normalizedName)
        }
    }

    @Test
    fun `validateCustomizationAssetName rejects empty traversal reserved too-long and unsafe chars`() {
        assertEquals(
            CustomizationNameValidationError.EMPTY,
            validateCustomizationAssetName("   ").error,
        )
        assertEquals(
            CustomizationNameValidationError.TOO_LONG,
            validateCustomizationAssetName("a".repeat(MAX_CUSTOMIZATION_ASSET_NAME_LENGTH + 1)).error,
        )

        val traversalSamples = listOf(
            "../etc/passwd",
            "..\\windows",
            "sub/skill",
            "sub\\skill",
            "foo..bar",
            "bad\u0000name",
        )
        for (sample in traversalSamples) {
            val res = validateCustomizationAssetName(sample)
            assertFalse(res.isValid)
            assertEquals(
                "Expected PATH_TRAVERSAL for $sample",
                CustomizationNameValidationError.PATH_TRAVERSAL,
                res.error,
            )
        }

        val reservedSamples = listOf(".", "con", "PRN", "aux", "NUL", "com1", "LPT9")
        for (sample in reservedSamples) {
            val res = validateCustomizationAssetName(sample)
            assertFalse(res.isValid)
            assertEquals(
                "Expected RESERVED_NAME for $sample",
                CustomizationNameValidationError.RESERVED_NAME,
                res.error,
            )
        }

        val invalidCharSamples = listOf(
            "-leading-dash",
            "_leading_underscore",
            ".hidden",
            "has space",
            "bad;rm",
            "file.md",
            "技能名称",
        )
        for (sample in invalidCharSamples) {
            val res = validateCustomizationAssetName(sample)
            assertFalse(res.isValid)
            assertEquals(
                "Expected INVALID_CHARACTERS for $sample",
                CustomizationNameValidationError.INVALID_CHARACTERS,
                res.error,
            )
        }
    }

    // --- Category & scope normalization and filtering helpers ---

    @Test
    fun `normalizeCustomizationKind and Scope handle casing and aliases`() {
        assertEquals(CUSTOMIZATION_KIND_SKILL, normalizeCustomizationKind("skills"))
        assertEquals(CUSTOMIZATION_KIND_SKILL, normalizeCustomizationKind(" Skill "))
        assertEquals(CUSTOMIZATION_KIND_RULE, normalizeCustomizationKind("rules"))
        assertEquals(CUSTOMIZATION_KIND_WORKFLOW, normalizeCustomizationKind("Workflows"))

        assertEquals(CUSTOMIZATION_SCOPE_GLOBAL, normalizeCustomizationScope("global"))
        assertEquals(CUSTOMIZATION_SCOPE_GLOBAL, normalizeCustomizationScope("user"))
        assertEquals(CUSTOMIZATION_SCOPE_WORKSPACE, normalizeCustomizationScope("workspace"))
        assertEquals(CUSTOMIZATION_SCOPE_WORKSPACE, normalizeCustomizationScope("project"))
        assertEquals(CUSTOMIZATION_SCOPE_ALL, normalizeCustomizationScope("all"))
    }

    @Test
    fun `filterCustomizationAssets filters accurately by kind scope and query`() {
        val sampleAssets = listOf(
            CustomizationAssetUiItem(
                id = "a1",
                name = "android-lint",
                kind = "SKILL",
                scope = "GLOBAL",
                description = "Run Android lint audit",
                filePath = "~/.gemini/skills/android-lint/SKILL.md",
                content = "# Android Lint",
                enabled = true,
                updatedAtText = "2026-12-06 10:00",
            ),
            CustomizationAssetUiItem(
                id = "a2",
                name = "compose-design",
                kind = "skills",
                scope = "WORKSPACE",
                description = "Precision Zinc Compose theme guide",
                filePath = ".agents/skills/compose-design/SKILL.md",
                content = "# Compose Design",
                enabled = true,
                updatedAtText = "2026-12-06 11:00",
            ),
            CustomizationAssetUiItem(
                id = "a3",
                name = "strict-i18n",
                kind = "RULE",
                scope = "WORKSPACE",
                description = "Four locale sync rule",
                filePath = ".agents/rules/strict-i18n.md",
                content = "# Strict i18n",
                enabled = false,
                updatedAtText = "2026-12-05 18:30",
            ),
            CustomizationAssetUiItem(
                id = "a4",
                name = "release-preflight",
                kind = "WORKFLOW",
                scope = "GLOBAL",
                description = "Pre-release Gradle test workflow",
                filePath = "~/.gemini/workflows/release-preflight.md",
                content = "# Preflight",
                enabled = true,
                updatedAtText = "2026-12-04 09:15",
            ),
        )

        assertEquals(
            listOf("a1", "a2"),
            filterCustomizationAssets(sampleAssets, kind = CUSTOMIZATION_KIND_SKILL, scope = CUSTOMIZATION_SCOPE_ALL)
                .map { it.id },
        )
        assertEquals(
            listOf("a2"),
            filterCustomizationAssets(sampleAssets, kind = CUSTOMIZATION_KIND_SKILL, scope = CUSTOMIZATION_SCOPE_WORKSPACE)
                .map { it.id },
        )
        assertEquals(
            listOf("a1"),
            filterCustomizationAssets(sampleAssets, kind = CUSTOMIZATION_KIND_SKILL, scope = CUSTOMIZATION_SCOPE_GLOBAL)
                .map { it.id },
        )
        assertEquals(
            listOf("a3"),
            filterCustomizationAssets(sampleAssets, kind = CUSTOMIZATION_KIND_RULE, scope = CUSTOMIZATION_SCOPE_WORKSPACE)
                .map { it.id },
        )
        assertEquals(
            listOf("a4"),
            filterCustomizationAssets(sampleAssets, kind = CUSTOMIZATION_KIND_WORKFLOW, scope = CUSTOMIZATION_SCOPE_GLOBAL)
                .map { it.id },
        )
        assertEquals(
            listOf("a2"),
            filterCustomizationAssets(sampleAssets, kind = null, scope = CUSTOMIZATION_SCOPE_ALL, query = "zinc")
                .map { it.id },
        )
    }

    @Test
    fun `filterCustomizationTemplates filters by category or returns all`() {
        val templates = listOf(
            CustomizationTemplateUiItem("t1", "PR Reviewer", "SKILL", "Review pull requests"),
            CustomizationTemplateUiItem("t2", "No Pure Black", "RULE", "Enforce Zinc palette"),
            CustomizationTemplateUiItem("t3", "Nightly Audit", "WORKFLOW", "Run unit tests"),
        )
        assertEquals(3, filterCustomizationTemplates(templates, kind = null).size)
        assertEquals(3, filterCustomizationTemplates(templates, kind = "ALL").size)
        assertEquals(listOf("t1"), filterCustomizationTemplates(templates, kind = "skill").map { it.id })
        assertEquals(listOf("t2"), filterCustomizationTemplates(templates, kind = "RULE").map { it.id })
        assertEquals(listOf("t3"), filterCustomizationTemplates(templates, kind = "workflows").map { it.id })
    }
}
