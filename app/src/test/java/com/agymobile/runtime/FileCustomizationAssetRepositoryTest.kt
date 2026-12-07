package com.agymobile.runtime

import com.agymobile.contract.CustomizationKind
import com.agymobile.contract.CustomizationScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FileCustomizationAssetRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createRepo(
        globalDir: File = tempFolder.newFolder("global-config"),
        workspaceDir: File? = tempFolder.newFolder("workspace"),
        clock: () -> Long = { 1_750_000_000_000L },
    ): FileCustomizationAssetRepository = FileCustomizationAssetRepository(
        globalRootDir = globalDir,
        workspaceRootDir = workspaceDir,
        clock = clock,
    )

    @Test
    fun `global and workspace CRUD aligns with desktop Antigravity directory layout`() {
        val globalDir = tempFolder.newFolder("global")
        val workspaceDir = tempFolder.newFolder("ws")
        var now = 1000L
        val repo = createRepo(globalDir, workspaceDir) { now }

        val skill = repo.saveAsset(
            name = "My Skill",
            kind = CustomizationKind.SKILL,
            scope = CustomizationScope.GLOBAL,
            description = "Global skill description",
            content = "# My Skill\nDetails",
        ).getOrThrow()

        assertEquals("global:skill:my-skill", skill.id)
        assertEquals(
            File(globalDir, "skills/my-skill/SKILL.md").canonicalPath,
            skill.filePath,
        )
        assertTrue(File(skill.filePath).isFile)
        assertTrue(skill.enabled)
        assertEquals(1000L, skill.updatedAtMs)

        now = 2000L
        val rule = repo.saveAsset(
            name = "Kotlin Style",
            kind = CustomizationKind.RULE,
            scope = CustomizationScope.WORKSPACE,
            description = "Workspace rule",
            content = "# Kotlin Style",
        ).getOrThrow()

        assertEquals("workspace:rule:kotlin-style", rule.id)
        assertEquals(
            File(workspaceDir, ".gemini/rules/kotlin-style.md").canonicalPath,
            rule.filePath,
        )
        assertTrue(File(rule.filePath).isFile)

        now = 3000L
        val workflow = repo.saveAsset(
            name = "Release Flow",
            kind = CustomizationKind.WORKFLOW,
            scope = CustomizationScope.WORKSPACE,
            description = "Release checklist",
            content = "1. Run tests",
        ).getOrThrow()

        assertEquals("workspace:workflow:release-flow", workflow.id)
        assertEquals(
            File(workspaceDir, ".gemini/workflows/release-flow.md").canonicalPath,
            workflow.filePath,
        )

        assertEquals(3, repo.listAssets().size)
        assertEquals(1, repo.listAssets(scope = CustomizationScope.GLOBAL).size)
        assertEquals(2, repo.listAssets(scope = CustomizationScope.WORKSPACE).size)
        assertEquals(1, repo.listAssets(kind = CustomizationKind.RULE).size)
        assertEquals(1, repo.listAssets(kind = CustomizationKind.WORKFLOW, scope = CustomizationScope.WORKSPACE).size)

        // Update existing skill content
        now = 4000L
        val updated = repo.saveAsset(
            name = "My Skill",
            kind = CustomizationKind.SKILL,
            scope = CustomizationScope.GLOBAL,
            description = "Updated description",
            content = "# My Skill v2",
        ).getOrThrow()
        assertEquals("# My Skill v2", File(updated.filePath).readText())
        assertEquals("Updated description", repo.listAssets(kind = CustomizationKind.SKILL).single().description)

        // Delete skill and verify empty parent dir cleanup
        assertTrue(repo.deleteAsset(skill.id))
        assertFalse(File(globalDir, "skills/my-skill/SKILL.md").exists())
        assertFalse(File(globalDir, "skills/my-skill").exists())
        assertFalse(repo.deleteAsset(skill.id))
        assertEquals(2, repo.listAssets().size)
    }

    @Test
    fun `path traversal and unsafe asset names are strictly rejected`() {
        val repo = createRepo()
        val maliciousNames = listOf(
            "",
            "   ",
            "../escape",
            "../../etc/passwd",
            "foo/bar",
            "foo\\bar",
            ".hidden",
            "C:evil",
            "bad\u0000name",
            "a..b",
        )

        for (bad in maliciousNames) {
            val result = repo.saveAsset(
                name = bad,
                kind = CustomizationKind.RULE,
                scope = CustomizationScope.GLOBAL,
                description = "malicious",
                content = "payload",
            )
            assertTrue("Expected unsafe name '$bad' to fail", result.isFailure)
        }
        assertTrue(repo.listAssets().isEmpty())
    }

    @Test
    fun `toggleAsset persists disabled state atomically across repository reloads`() {
        val globalDir = tempFolder.newFolder("global-toggle")
        val workspaceDir = tempFolder.newFolder("ws-toggle")
        val repo1 = createRepo(globalDir, workspaceDir)

        val saved = repo1.saveAsset(
            name = "Audit Rule",
            kind = CustomizationKind.RULE,
            scope = CustomizationScope.GLOBAL,
            description = "Security audit rule",
            content = "Always validate inputs.",
            enabled = true,
        ).getOrThrow()

        val disabled = repo1.toggleAsset(saved.id, enabled = false).getOrThrow()
        assertFalse(disabled.enabled)

        // Ensure no stray .tmp files remain after atomic replacement
        val strayTmpFiles = globalDir.listFiles().orEmpty().filter { it.name.endsWith(".tmp") }
        assertTrue("Expected zero stray .tmp files, found $strayTmpFiles", strayTmpFiles.isEmpty())

        // Reload in a brand-new repository instance
        val repo2 = createRepo(globalDir, workspaceDir)
        val reloaded = repo2.listAssets().single()
        assertEquals(saved.id, reloaded.id)
        assertFalse(reloaded.enabled)
        assertEquals("Security audit rule", reloaded.description)

        val reEnabled = repo2.toggleAsset(saved.id, enabled = true).getOrThrow()
        assertTrue(reEnabled.enabled)
        assertTrue(createRepo(globalDir, workspaceDir).listAssets().single().enabled)

        // Unknown ID fails cleanly
        assertTrue(repo2.toggleAsset("global:rule:nonexistent", enabled = false).isFailure)
    }

    @Test
    fun `corrupted state file degrades gracefully and discovers external frontmatter assets`() {
        val globalDir = tempFolder.newFolder("global-corrupt")
        val workspaceDir = tempFolder.newFolder("ws-corrupt")

        File(globalDir, FileCustomizationAssetRepository.DEFAULT_STATE_FILE_NAME)
            .writeText("{not valid json!!!")

        val externalSkillDir = File(globalDir, "skills/external-helper").apply { mkdirs() }
        File(externalSkillDir, "SKILL.md").writeText(
            """
            ---
            name: External Helper
            description: Loaded from disk frontmatter
            ---
            # External Helper
            """.trimIndent(),
        )

        val repo = createRepo(globalDir, workspaceDir)
        val assets = repo.listAssets()
        assertEquals(1, assets.size)
        val asset = assets.single()
        assertEquals("global:skill:external-helper", asset.id)
        assertEquals("External Helper", asset.name)
        assertEquals("Loaded from disk frontmatter", asset.description)
        assertTrue(asset.enabled)
    }

    @Test
    fun `builtin templates provide 4 curated entries and install into global or workspace scope`() {
        val globalDir = tempFolder.newFolder("global-tpl")
        val workspaceDir = tempFolder.newFolder("ws-tpl")
        val repo = createRepo(globalDir, workspaceDir)

        val templates = repo.builtinTemplates()
        assertEquals(4, templates.size)
        assertTrue(templates.any { it.id == "code-review-skill" && it.kind == CustomizationKind.SKILL })
        assertTrue(templates.any { it.id == "android-compose-rule" && it.kind == CustomizationKind.RULE })
        assertTrue(templates.any { it.id == "pr-summary-workflow" && it.kind == CustomizationKind.WORKFLOW })
        assertTrue(templates.any { it.id == "tdd-debug-skill" && it.kind == CustomizationKind.SKILL })

        val installedGlobal = repo.installTemplate("code-review-skill", CustomizationScope.GLOBAL).getOrThrow()
        assertEquals("global:skill:code-review-skill", installedGlobal.id)
        assertTrue(File(globalDir, "skills/code-review-skill/SKILL.md").isFile)

        val installedWorkspace = repo.installTemplate("pr-summary-workflow", CustomizationScope.WORKSPACE).getOrThrow()
        assertEquals("workspace:workflow:pr-summary-workflow", installedWorkspace.id)
        assertTrue(File(workspaceDir, ".gemini/workflows/pr-summary-workflow.md").isFile)

        val unknownResult = repo.installTemplate("unknown-template", CustomizationScope.GLOBAL)
        assertTrue(unknownResult.isFailure)
    }

    @Test
    fun `non-ascii asset name derives deterministic safe slug and null workspace fails cleanly`() {
        val globalDir = tempFolder.newFolder("global-cjk")
        val repo = createRepo(globalDir = globalDir, workspaceDir = null)

        val cjk = repo.saveAsset(
            name = "代码审查规范",
            kind = CustomizationKind.RULE,
            scope = CustomizationScope.GLOBAL,
            description = "中文规则",
            content = "# 代码审查规范",
        ).getOrThrow()

        assertTrue(cjk.id.startsWith("global:rule:asset-"))
        assertEquals("代码审查规范", cjk.name)
        assertTrue(File(cjk.filePath).isFile)

        val wsAttempt = repo.saveAsset(
            name = "ws-rule",
            kind = CustomizationKind.RULE,
            scope = CustomizationScope.WORKSPACE,
            description = "No workspace",
            content = "body",
        )
        assertTrue(wsAttempt.isFailure)
        assertNotNull(wsAttempt.exceptionOrNull())
        assertTrue(repo.listAssets(scope = CustomizationScope.WORKSPACE).isEmpty())
    }
}
