package com.agymobile.runtime

import com.agymobile.contract.AgyLaunchMode
import com.agymobile.contract.AgyPermissionMode
import com.agymobile.contract.AgyProcessConfig
import com.agymobile.contract.HarnessPermissionMode
import com.agymobile.contract.ReasoningEffort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCatalogMapperTest {

    @Test
    fun `maps raw model ids to pure element and series display names`() {
        assertEquals("Neon", ModelCatalogMapper.displayNameForModelId("gemini-4-neon-low"))
        assertEquals("Neon", ModelCatalogMapper.displayNameForModelId("gemini-4-neon-medium"))
        assertEquals("Neon", ModelCatalogMapper.displayNameForModelId("gemini-4-neon-high"))
        assertEquals("Neon", ModelCatalogMapper.displayNameForModelId("gemini-4-neon-xhigh"))

        assertEquals("Carbon", ModelCatalogMapper.displayNameForModelId("gemini-4-carbon-low"))
        assertEquals("Carbon", ModelCatalogMapper.displayNameForModelId("gemini-4-carbon-medium"))
        assertEquals("Carbon", ModelCatalogMapper.displayNameForModelId("gemini-4-carbon-high"))

        assertEquals("Hydrogen", ModelCatalogMapper.displayNameForModelId("gemini-4-hydrogen-low"))
        assertEquals("Hydrogen", ModelCatalogMapper.displayNameForModelId("gemini-4-hydrogen-xhigh"))

        assertEquals("Opus 5.5", ModelCatalogMapper.displayNameForModelId("claude-opus-5-5-low"))
        assertEquals("Opus 5.5", ModelCatalogMapper.displayNameForModelId("claude-opus-5-5-medium"))
        assertEquals("Opus 5.5", ModelCatalogMapper.displayNameForModelId("claude-opus-5-5-high"))

        assertEquals("Sonnet 5.5", ModelCatalogMapper.displayNameForModelId("claude-sonnet-5-5-low"))
        assertEquals("Sonnet 5.5", ModelCatalogMapper.displayNameForModelId("claude-sonnet-5-5-high"))

        assertEquals("Orchestrator", ModelCatalogMapper.displayNameForModelId("gemini-pro-orchestrator"))
        assertEquals("Orchestrator", ModelCatalogMapper.displayNameForModelId("gemini-pro-orchestrator-v2"))
    }

    @Test
    fun `extractFamilyAndEffort distinguishes xhigh from high and handles prefix families`() {
        assertEquals("gemini-4-neon" to ReasoningEffort.XHIGH, ModelCatalogMapper.extractFamilyAndEffort("gemini-4-neon-xhigh"))
        assertEquals("gemini-4-neon" to ReasoningEffort.HIGH, ModelCatalogMapper.extractFamilyAndEffort("gemini-4-neon-high"))
        assertEquals("gemini-4-carbon" to ReasoningEffort.LOW, ModelCatalogMapper.extractFamilyAndEffort("gemini-4-carbon-low"))
        assertEquals("claude-opus-5-5" to ReasoningEffort.MEDIUM, ModelCatalogMapper.extractFamilyAndEffort("claude-opus-5-5-medium"))
        assertEquals("claude-sonnet-5-5" to ReasoningEffort.HIGH, ModelCatalogMapper.extractFamilyAndEffort("claude-sonnet-5-5-high"))
        assertEquals("gemini-pro-orchestrator" to null, ModelCatalogMapper.extractFamilyAndEffort("gemini-pro-orchestrator-preview"))
        assertEquals("gemini-4-neon" to null, ModelCatalogMapper.extractFamilyAndEffort("Neon"))
        assertEquals("claude-opus-5-5" to null, ModelCatalogMapper.extractFamilyAndEffort("Opus 5.5"))
    }

    @Test
    fun `contextWindowForModel returns 1M for Gemini families and 200K for Claude families`() {
        assertEquals(1_000_000L, ModelCatalogMapper.contextWindowForModel("gemini-4-neon-high"))
        assertEquals(1_000_000L, ModelCatalogMapper.contextWindowForModel("gemini-4-carbon-medium"))
        assertEquals(1_000_000L, ModelCatalogMapper.contextWindowForModel("gemini-4-hydrogen-xhigh"))
        assertEquals(1_000_000L, ModelCatalogMapper.contextWindowForModel("gemini-pro-orchestrator"))
        assertEquals(1_000_000L, ModelCatalogMapper.contextWindowForModel("Neon"))

        assertEquals(200_000L, ModelCatalogMapper.contextWindowForModel("claude-opus-5-5-high"))
        assertEquals(200_000L, ModelCatalogMapper.contextWindowForModel("claude-sonnet-5-5-medium"))
        assertEquals(200_000L, ModelCatalogMapper.contextWindowForModel("Opus 5.5"))
        assertEquals(200_000L, ModelCatalogMapper.contextWindowForModel("Sonnet 5.5"))
    }

    @Test
    fun `resolveModelId switches effort cleanly and clamps unsupported effort without CLI conflict`() {
        val available = listOf(
            "gemini-4-neon-low",
            "gemini-4-neon-medium",
            "gemini-4-neon-high",
            "gemini-4-neon-xhigh",
            "gemini-4-carbon-low",
            "gemini-4-carbon-medium",
            "gemini-4-carbon-high",
            "claude-opus-5-5-low",
            "claude-opus-5-5-medium",
            "claude-opus-5-5-high",
            "gemini-pro-orchestrator",
        )

        // Switching Neon from low to xhigh resolves exact available ID
        assertEquals(
            "gemini-4-neon-xhigh",
            ModelCatalogMapper.resolveModelId("Neon", ReasoningEffort.XHIGH, available),
        )
        assertEquals(
            "gemini-4-neon-low",
            ModelCatalogMapper.resolveModelId("gemini-4-neon-high", ReasoningEffort.LOW, available),
        )

        // Carbon and Opus 5.5 do not support XHIGH -> clamped safely to HIGH
        assertEquals(
            "gemini-4-carbon-high",
            ModelCatalogMapper.resolveModelId("Carbon", ReasoningEffort.XHIGH, available),
        )
        assertEquals(
            "claude-opus-5-5-high",
            ModelCatalogMapper.resolveModelId("Opus 5.5", ReasoningEffort.XHIGH, available),
        )

        // Orchestrator ignores unsupported effort suffixes
        assertEquals(
            "gemini-pro-orchestrator",
            ModelCatalogMapper.resolveModelId("Orchestrator", ReasoningEffort.HIGH, available),
        )

        // CLI pair never emits both suffixed --model and conflicting --effort
        val (modelFlag, effortFlag) = ModelCatalogMapper.resolveCliModelAndEffort(
            familyOrModelId = "Neon",
            effort = ReasoningEffort.HIGH,
            availableIds = available,
        )
        assertEquals("gemini-4-neon-high", modelFlag)
        assertNull(effortFlag)

        val cliArgs = AgyProcessConfig(
            workspaceRoot = "/ws",
            homeDir = "/home",
            tmpDir = "/tmp",
            model = modelFlag,
            effort = ReasoningEffort.LOW, // even if caller passes a stale effort, toCliArgs suppresses --effort
        ).toCliArgs()
        assertTrue(cliArgs.containsAll(listOf("--model", "gemini-4-neon-high")))
        assertFalse(cliArgs.contains("--effort"))
    }

    @Test
    fun `buildCatalog aggregates raw models into ordered pure element entries`() {
        val raw = listOf(
            "claude-sonnet-5-5-medium",
            "gemini-pro-orchestrator",
            "gemini-4-neon-high",
            "gemini-4-neon-low",
            "gemini-4-neon-xhigh",
            "claude-opus-5-5-high",
            "gemini-4-carbon-medium",
            "gemini-4-hydrogen-xhigh",
        )

        val catalog = ModelCatalogMapper.buildCatalog(raw)
        assertEquals(
            listOf("Neon", "Carbon", "Hydrogen", "Opus 5.5", "Sonnet 5.5", "Orchestrator"),
            catalog.map { it.displayName },
        )

        val neon = catalog.first { it.displayName == "Neon" }
        assertEquals(1_000_000L, neon.contextWindowTokens)
        assertEquals(
            listOf(ReasoningEffort.LOW, ReasoningEffort.HIGH, ReasoningEffort.XHIGH),
            neon.supportedEfforts,
        )

        val opus = catalog.first { it.displayName == "Opus 5.5" }
        assertEquals(200_000L, opus.contextWindowTokens)
    }

    @Test
    fun `toCliArgs emits exact 4-tier Harness --mode flags and preserves legacy compatibility`() {
        fun argsFor(
            harnessMode: HarnessPermissionMode? = null,
            legacyMode: AgyPermissionMode = AgyPermissionMode.REQUEST_REVIEW,
            sandboxEnabled: Boolean = true,
        ): List<String> = AgyProcessConfig(
            workspaceRoot = "/ws",
            homeDir = "/home",
            tmpDir = "/tmp",
            launchMode = AgyLaunchMode.STREAM_JSON,
            permissionMode = legacyMode,
            harnessMode = harnessMode,
            sandboxEnabled = sandboxEnabled,
        ).toCliArgs()

        // 1) PLAN -> --mode plan
        val planArgs = argsFor(harnessMode = HarnessPermissionMode.PLAN)
        assertTrue(planArgs.containsAll(listOf("--mode", "plan")))
        assertFalse(planArgs.contains("--sandbox"))

        // 2) REQUEST_REVIEW -> omit --mode
        val reviewArgs = argsFor(harnessMode = HarnessPermissionMode.REQUEST_REVIEW)
        assertFalse(reviewArgs.contains("--mode"))

        // 3) ACCEPT_EDITS -> --mode accept-edits
        val acceptEditsArgs = argsFor(harnessMode = HarnessPermissionMode.ACCEPT_EDITS)
        assertTrue(acceptEditsArgs.containsAll(listOf("--mode", "accept-edits")))

        // 4) AUTO -> --mode auto + --sandbox
        val autoArgs = argsFor(harnessMode = HarnessPermissionMode.AUTO, sandboxEnabled = true)
        assertTrue(autoArgs.containsAll(listOf("--mode", "auto", "--sandbox")))

        // Legacy fallback when harnessMode is null
        val legacyStrict = argsFor(harnessMode = null, legacyMode = AgyPermissionMode.STRICT)
        assertTrue(legacyStrict.containsAll(listOf("--mode", "plan")))

        val legacyReview = argsFor(harnessMode = null, legacyMode = AgyPermissionMode.REQUEST_REVIEW)
        assertFalse(legacyReview.contains("--mode"))

        val legacySandbox = argsFor(harnessMode = null, legacyMode = AgyPermissionMode.PROCEED_IN_SANDBOX)
        assertTrue(legacySandbox.containsAll(listOf("--mode", "auto", "--sandbox")))
    }
}
