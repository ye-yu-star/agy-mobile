package com.agymobile.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V1UiHelpersTest {

    // --- Slash command query extraction ---

    @Test
    fun `extractSlashQuery parses active slash prefix and ignores non-leading or spaced inputs`() {
        assertEquals("", extractSlashQuery("/"))
        assertEquals("", extractSlashQuery("   /"))
        assertEquals("pl", extractSlashQuery("/pl"))
        assertEquals("Compact", extractSlashQuery("  /Compact"))
        assertEquals("code-review_v2", extractSlashQuery("/code-review_v2"))

        assertNull(extractSlashQuery(""))
        assertNull(extractSlashQuery("   "))
        assertNull(extractSlashQuery("hello world"))
        assertNull(extractSlashQuery("please run /clear"))
        assertNull(extractSlashQuery("/plan "))
        assertNull(extractSlashQuery("/plan refactor ui"))
        assertNull(extractSlashQuery("/clear\nnext line"))
        assertNull(extractSlashQuery("\n/clear"))
    }

    // --- Built-in slash commands & suggestion filtering ---

    @Test
    fun `buildDefaultBuiltinSlashCommands includes all five core commands`() {
        val builtins = buildDefaultBuiltinSlashCommands()
        val commands = builtins.map { it.command }
        assertEquals(
            listOf("/clear", "/compact", "/projects", "/resume", "/plan"),
            commands,
        )
        assertTrue(builtins.all { it.category == SLASH_CATEGORY_COMMAND })
        assertTrue(builtins.all { it.title.isNotBlank() && it.description.isNotBlank() })
    }

    @Test
    fun `filterSlashSuggestions ranks exact and prefix matches first and enforces max 6 limit`() {
        val customSkillsAndWorkflows = listOf(
            SlashSuggestionUiItem("/deploy-check", "Deploy Check", "Verify release artifacts", SLASH_CATEGORY_WORKFLOW),
            SlashSuggestionUiItem("/code-review", "Code Review", "Run structured PR review", SLASH_CATEGORY_SKILL),
            SlashSuggestionUiItem("/clean-cache", "Clean Cache", "Clear temporary build outputs", SLASH_CATEGORY_SKILL),
            SlashSuggestionUiItem("/plan-audit", "Plan Audit", "Audit an implementation plan", SLASH_CATEGORY_WORKFLOW),
        )
        val combined = buildDefaultBuiltinSlashCommands() + customSkillsAndWorkflows

        // Empty query returns at most 6 items in original order
        val defaultTop = filterSlashSuggestions("", combined)
        assertEquals(MAX_SLASH_SUGGESTIONS, defaultTop.size)
        assertEquals("/clear", defaultTop.first().command)
        assertEquals("/deploy-check", defaultTop.last().command)

        // Leading slash is tolerated identically
        assertEquals(
            filterSlashSuggestions("comp", combined),
            filterSlashSuggestions("/comp", combined),
        )

        // Exact command match outranks prefix and description matches
        val planMatches = filterSlashSuggestions("plan", combined)
        assertEquals(listOf("/plan", "/plan-audit"), planMatches.map { it.command })

        // Prefix match outranks description match
        val clearMatches = filterSlashSuggestions("cl", combined)
        assertEquals(listOf("/clear", "/clean-cache"), clearMatches.map { it.command })

        // Category and keyword matching surfaces custom skills/workflows
        val workflowMatches = filterSlashSuggestions("workflow", combined)
        assertEquals(
            listOf("/deploy-check", "/plan-audit"),
            workflowMatches.map { it.command },
        )

        // Unmatched query returns empty list
        assertEquals(emptyList<SlashSuggestionUiItem>(), filterSlashSuggestions("nonexistent-xyz", combined))
    }

    // --- Breadcrumb path splitting & parent navigation ---

    @Test
    fun `buildWorkspaceBreadcrumbs splits normalized paths and strips traversal segments`() {
        assertEquals(emptyList<BreadcrumbSegment>(), buildWorkspaceBreadcrumbs(""))
        assertEquals(emptyList<BreadcrumbSegment>(), buildWorkspaceBreadcrumbs("   "))
        assertEquals(emptyList<BreadcrumbSegment>(), buildWorkspaceBreadcrumbs("/"))
        assertEquals(emptyList<BreadcrumbSegment>(), buildWorkspaceBreadcrumbs("///"))

        val nested = buildWorkspaceBreadcrumbs("app/src/main/java")
        assertEquals(
            listOf(
                BreadcrumbSegment("app", "app"),
                BreadcrumbSegment("src", "app/src"),
                BreadcrumbSegment("main", "app/src/main"),
                BreadcrumbSegment("java", "app/src/main/java"),
            ),
            nested,
        )

        val messy = buildWorkspaceBreadcrumbs("  \\app\\\\./src/../ui/components/  ")
        assertEquals(
            listOf(
                BreadcrumbSegment("app", "app"),
                BreadcrumbSegment("src", "app/src"),
                BreadcrumbSegment("ui", "app/src/ui"),
                BreadcrumbSegment("components", "app/src/ui/components"),
            ),
            messy,
        )
    }

    @Test
    fun `parentWorkspacePath resolves parent directory or empty root`() {
        assertEquals("", parentWorkspacePath(""))
        assertEquals("", parentWorkspacePath("/"))
        assertEquals("", parentWorkspacePath("app"))
        assertEquals("app", parentWorkspacePath("app/src"))
        assertEquals("app/src/main", parentWorkspacePath("app/src/main/java/"))
    }

    // --- File size formatting ---

    @Test
    fun `formatWorkspaceFileSize formats bytes KB MB and GB cleanly`() {
        assertEquals("0 B", formatWorkspaceFileSize(-128L))
        assertEquals("0 B", formatWorkspaceFileSize(0L))
        assertEquals("1 B", formatWorkspaceFileSize(1L))
        assertEquals("512 B", formatWorkspaceFileSize(512L))
        assertEquals("1023 B", formatWorkspaceFileSize(1023L))

        assertEquals("1.0 KB", formatWorkspaceFileSize(1024L))
        assertEquals("1.5 KB", formatWorkspaceFileSize(1536L))
        assertEquals("512.0 KB", formatWorkspaceFileSize(512L * 1024L))

        assertEquals("1.0 MB", formatWorkspaceFileSize(1024L * 1024L))
        assertEquals("2.5 MB", formatWorkspaceFileSize((2.5 * 1024 * 1024).toLong()))

        assertEquals("1.00 GB", formatWorkspaceFileSize(1024L * 1024L * 1024L))
        assertEquals("2.50 GB", formatWorkspaceFileSize((2.5 * 1024 * 1024 * 1024).toLong()))
    }

    // --- Diff summary & file visual kind helpers ---

    @Test
    fun `summarizeFileDiffs totals files and clamps negative line counts`() {
        val diffs = listOf(
            FileDiffUiItem("a.kt", addedLines = 12, removedLines = 3, isNewFile = false, lines = emptyList()),
            FileDiffUiItem("b.kt", addedLines = 25, removedLines = 0, isNewFile = true, lines = emptyList()),
            FileDiffUiItem("c.kt", addedLines = -2, removedLines = -5, isNewFile = false, lines = emptyList()),
        )
        val summary = summarizeFileDiffs(diffs)
        assertEquals(3, summary.fileCount)
        assertEquals(37, summary.totalAdded)
        assertEquals(3, summary.totalRemoved)
    }

    @Test
    fun `resolveWorkspaceFileVisualKind categorizes directories code web markdown data and images`() {
        assertEquals(
            WorkspaceFileVisualKind.DIRECTORY,
            resolveWorkspaceFileVisualKind(isDirectory = true, extension = ""),
        )
        assertEquals(
            WorkspaceFileVisualKind.CODE,
            resolveWorkspaceFileVisualKind(isDirectory = false, extension = ".kt"),
        )
        assertEquals(
            WorkspaceFileVisualKind.MARKDOWN,
            resolveWorkspaceFileVisualKind(isDirectory = false, extension = "md"),
        )
        assertEquals(
            WorkspaceFileVisualKind.DATA,
            resolveWorkspaceFileVisualKind(isDirectory = false, extension = "json"),
        )
        assertEquals(
            WorkspaceFileVisualKind.DATA,
            resolveWorkspaceFileVisualKind(isDirectory = false, extension = "", mimeHint = "text/csv"),
        )
        assertEquals(
            WorkspaceFileVisualKind.IMAGE,
            resolveWorkspaceFileVisualKind(isDirectory = false, extension = "png", mimeHint = "image/png"),
        )
        assertEquals(
            WorkspaceFileVisualKind.WEB,
            resolveWorkspaceFileVisualKind(isDirectory = false, extension = "html"),
        )
        assertEquals(
            WorkspaceFileVisualKind.PLAIN,
            resolveWorkspaceFileVisualKind(isDirectory = false, extension = "txt"),
        )
    }
}
