package com.agymobile.runtime

import com.agymobile.contract.DiffLineKind
import com.agymobile.contract.WorkspaceInspector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files

class WorkspaceFileInspectorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `listDirectory sorts folders before files and filters noise directories`() {
        val workspace = tempFolder.newFolder("ws")
        File(workspace, ".git").mkdirs()
        File(workspace, ".git/HEAD").writeText("ref: refs/heads/main\n")
        File(workspace, "build").mkdirs()
        File(workspace, "build/output.jar").writeText("jar")
        File(workspace, ".gradle").mkdirs()
        File(workspace, ".agy-trash").mkdirs()
        File(workspace, "src").mkdirs()
        File(workspace, "docs").mkdirs()
        File(workspace, "README.md").writeText("# Hello\n")
        File(workspace, "App.kt").writeText("fun main() {}\n")

        val inspector = WorkspaceFileInspector(workspace)
        val entries = inspector.listDirectory().getOrThrow()

        assertEquals(listOf("docs", "src", "App.kt", "README.md"), entries.map { it.name })
        assertTrue(entries[0].isDirectory)
        assertEquals("", entries[0].extension)
        assertTrue(entries[1].isDirectory)
        assertFalse(entries[2].isDirectory)
        assertEquals("kt", entries[2].extension)
        assertEquals("md", entries[3].extension)
        assertEquals("README.md", entries[3].relativePath)

        // Nested directory listing
        File(workspace, "src/Main.kt").writeText("package demo\n")
        val srcEntries = inspector.listDirectory("src").getOrThrow()
        assertEquals(1, srcEntries.size)
        assertEquals("src/Main.kt", srcEntries.single().relativePath)
    }

    @Test
    fun `listDirectory and readFilePreview reject path traversal and external paths`() {
        val workspace = tempFolder.newFolder("ws-sandbox")
        val outsideSecret = File(tempFolder.root, "secret.txt").apply {
            writeText("TOP_SECRET", StandardCharsets.UTF_8)
        }
        File(workspace, "sub").mkdirs()

        val inspector = WorkspaceFileInspector(workspace)

        val traversalCandidates = listOf(
            "..",
            "../secret.txt",
            "sub/../../secret.txt",
            "..\\secret.txt",
            outsideSecret.absolutePath,
            "/etc/passwd",
            "foo\u0000bar.txt",
        )

        for (candidate in traversalCandidates) {
            assertTrue(
                "Expected listDirectory to fail for '$candidate'",
                inspector.listDirectory(candidate).isFailure,
            )
            assertTrue(
                "Expected readFilePreview to fail for '$candidate'",
                inspector.readFilePreview(candidate).isFailure,
            )
        }

        // Optional symlink escape check if OS permits unprivileged symlink creation
        val symlinkPath = File(workspace, "escape-link.txt").toPath()
        val createdSymlink = runCatching {
            Files.createSymbolicLink(symlinkPath, outsideSecret.toPath())
            true
        }.getOrDefault(false)
        if (createdSymlink) {
            assertTrue(
                "Symlink pointing outside workspace must be blocked",
                inspector.readFilePreview("escape-link.txt").isFailure,
            )
            val listedNames = inspector.listDirectory().getOrThrow().map { it.name }
            assertFalse("Escaping symlink must not appear in directory listing", "escape-link.txt" in listedNames)
        }
    }

    @Test
    fun `readFilePreview detects binary null bytes without garbled text`() {
        val workspace = tempFolder.newFolder("ws-binary")
        val pngHeader = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
        )
        File(workspace, "image.png").writeBytes(pngHeader)

        val inspector = WorkspaceFileInspector(workspace)
        val preview = inspector.readFilePreview("image.png").getOrThrow()

        assertTrue(preview.isBinary)
        assertEquals("", preview.content)
        assertEquals(0, preview.lineCount)
        assertEquals(pngHeader.size.toLong(), preview.sizeBytes)
        assertFalse(preview.isTruncated)
    }

    @Test
    fun `readFilePreview truncates files exceeding 256KB cleanly`() {
        val workspace = tempFolder.newFolder("ws-large")
        val line = "0123456789abcdef0123456789abcdef\n" // 33 bytes
        val repeated = line.repeat(9_000) // ~297 KB > 262_144 bytes
        val largeFile = File(workspace, "large.log")
        largeFile.writeText(repeated, StandardCharsets.UTF_8)

        val inspector = WorkspaceFileInspector(workspace)
        val preview = inspector.readFilePreview("large.log").getOrThrow()

        assertFalse(preview.isBinary)
        assertTrue(preview.isTruncated)
        assertEquals(largeFile.length(), preview.sizeBytes)
        assertTrue(
            "Truncated content must not exceed default 256KB cap",
            preview.content.toByteArray(StandardCharsets.UTF_8).size <= WorkspaceInspector.DEFAULT_PREVIEW_MAX_BYTES,
        )
        assertTrue(preview.lineCount > 0)

        // Multi-byte UTF-8 boundary check with tiny maxBytes
        val utf8File = File(workspace, "cn.txt")
        utf8File.writeText("你好世界你好世界", StandardCharsets.UTF_8) // 24 bytes (3 bytes each)
        val truncatedUtf8 = inspector.readFilePreview("cn.txt", maxBytes = 7).getOrThrow()
        assertTrue(truncatedUtf8.isTruncated)
        assertEquals("你好", truncatedUtf8.content)
    }

    @Test
    fun `computeUnifiedDiff handles identical, new file, middle edit with 3-line context, and multi-hunk diffs`() {
        val inspector = WorkspaceFileInspector(tempFolder.newFolder("ws-diff"))

        // 1. Identical files
        val unchanged = inspector.computeUnifiedDiff("a.kt", "line1\nline2\n", "line1\nline2\n")
        assertEquals(0, unchanged.addedLines)
        assertEquals(0, unchanged.removedLines)
        assertFalse(unchanged.isNewFile)
        assertTrue(unchanged.lines.isEmpty())

        // 2. New file
        val added = inspector.computeUnifiedDiff("new.kt", "", "alpha\nbeta\ngamma\n")
        assertTrue(added.isNewFile)
        assertEquals(3, added.addedLines)
        assertEquals(0, added.removedLines)
        assertEquals(DiffLineKind.HUNK_HEADER, added.lines[0].kind)
        assertEquals("@@ -0,0 +1,3 @@", added.lines[0].text)
        assertEquals(DiffLineKind.ADDED, added.lines[1].kind)
        assertNull(added.lines[1].oldLineNumber)
        assertEquals(1, added.lines[1].newLineNumber)
        assertEquals("alpha", added.lines[1].text)

        // 3. Single middle edit with 3-line context window
        val beforeLines = (1..12).map { "line-$it" }
        val afterLines = beforeLines.toMutableList().apply { set(5, "line-6-edited") }
        val middleDiff = inspector.computeUnifiedDiff(
            relativePath = "src/Main.kt",
            beforeText = beforeLines.joinToString("\n"),
            afterText = afterLines.joinToString("\n"),
        )
        assertFalse(middleDiff.isNewFile)
        assertEquals(1, middleDiff.addedLines)
        assertEquals(1, middleDiff.removedLines)
        val headers = middleDiff.lines.filter { it.kind == DiffLineKind.HUNK_HEADER }
        assertEquals(1, headers.size)
        assertEquals("@@ -3,7 +3,7 @@", headers.single().text)
        assertTrue(middleDiff.lines.any { it.kind == DiffLineKind.REMOVED && it.oldLineNumber == 6 && it.text == "line-6" })
        assertTrue(middleDiff.lines.any { it.kind == DiffLineKind.ADDED && it.newLineNumber == 6 && it.text == "line-6-edited" })
        // Context lines should span 3..5 and 7..9 (6 context lines total)
        assertEquals(6, middleDiff.lines.count { it.kind == DiffLineKind.CONTEXT })

        // 4. Two distant edits produce two separate hunks
        val beforeLong = (1..20).map { "row-$it" }
        val afterLong = beforeLong.toMutableList().apply {
            set(1, "row-2-changed")
            set(18, "row-19-changed")
        }
        val multiHunk = inspector.computeUnifiedDiff(
            relativePath = "multi.txt",
            beforeText = beforeLong.joinToString("\n"),
            afterText = afterLong.joinToString("\n"),
        )
        assertEquals(2, multiHunk.lines.count { it.kind == DiffLineKind.HUNK_HEADER })
        assertEquals(2, multiHunk.addedLines)
        assertEquals(2, multiHunk.removedLines)
    }

    @Test
    fun `scanChangedFiles detects modified, new, and deleted files against baseline`() {
        val workspace = tempFolder.newFolder("ws-changes")
        File(workspace, "keep.txt").writeText("same\n")
        File(workspace, "edit.kt").writeText("val x = 1\n")
        File(workspace, "deleted.txt").writeText("gone soon\n")
        File(workspace, ".git").mkdirs()
        File(workspace, ".git/config").writeText("ignored\n")

        val inspector = WorkspaceFileInspector(workspace)
        val baseline = inspector.captureTextSnapshots()
        assertFalse(baseline.containsKey(".git/config"))

        // Mutate workspace
        File(workspace, "edit.kt").writeText("val x = 2\nval y = 3\n")
        File(workspace, "deleted.txt").delete()
        File(workspace, "created.md").writeText("# New Doc\n")

        val diffs = inspector.scanChangedFiles(baseline)
        assertEquals(listOf("created.md", "deleted.txt", "edit.kt"), diffs.map { it.relativePath })

        val createdDiff = diffs.first { it.relativePath == "created.md" }
        assertTrue(createdDiff.isNewFile)
        assertEquals(1, createdDiff.addedLines)

        val deletedDiff = diffs.first { it.relativePath == "deleted.txt" }
        assertEquals(1, deletedDiff.removedLines)

        val editedDiff = diffs.first { it.relativePath == "edit.kt" }
        assertEquals(2, editedDiff.addedLines)
        assertEquals(1, editedDiff.removedLines)
    }

    @Test
    fun `scanArtifacts discovers supported artifacts sorted by lastModified descending`() {
        val workspace = tempFolder.newFolder("ws-artifacts")
        File(workspace, "reports").mkdirs()
        File(workspace, "build").mkdirs()
        File(workspace, "build/ignored.html").writeText("<html>ignored</html>")
        File(workspace, "Main.kt").writeText("fun main() {}") // not an artifact

        val oldest = File(workspace, "notes.md").apply {
            writeText("# Notes")
            setLastModified(1_000_000L)
        }
        val middle = File(workspace, "reports/data.csv").apply {
            writeText("a,b\n1,2\n")
            setLastModified(2_000_000L)
        }
        val newest = File(workspace, "reports/preview.html").apply {
            writeText("<h1>Report</h1>")
            setLastModified(3_000_000L)
        }
        val image = File(workspace, "chart.png").apply {
            writeBytes(byteArrayOf(1, 2, 3, 4))
            setLastModified(2_500_000L)
        }
        val json = File(workspace, "result.json").apply {
            writeText("""{"ok":true}""")
            setLastModified(1_500_000L)
        }
        val pdf = File(workspace, "summary.pdf").apply {
            writeBytes(byteArrayOf(0x25, 0x50, 0x44, 0x46))
            setLastModified(2_800_000L)
        }
        val jpg = File(workspace, "photo.jpg").apply {
            writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
            setLastModified(1_800_000L)
        }
        val webp = File(workspace, "thumb.webp").apply {
            writeBytes(byteArrayOf(0x52, 0x49, 0x46, 0x46))
            setLastModified(1_900_000L)
        }

        val inspector = WorkspaceFileInspector(workspace)
        val allArtifacts = inspector.scanArtifacts(maxResults = 60)

        assertEquals(
            listOf(
                newest.name,
                pdf.name,
                image.name,
                middle.name,
                webp.name,
                jpg.name,
                json.name,
                oldest.name,
            ),
            allArtifacts.map { it.name },
        )
        assertEquals("text/html", allArtifacts[0].mimeHint)
        assertEquals("application/pdf", allArtifacts[1].mimeHint)
        assertEquals("image/png", allArtifacts[2].mimeHint)
        assertEquals("text/csv", allArtifacts[3].mimeHint)
        assertEquals("image/webp", allArtifacts[4].mimeHint)
        assertEquals("image/jpeg", allArtifacts[5].mimeHint)
        assertEquals("application/json", allArtifacts[6].mimeHint)
        assertEquals("text/markdown", allArtifacts[7].mimeHint)

        // Respect maxResults cap
        val topTwo = inspector.scanArtifacts(maxResults = 2)
        assertEquals(listOf("preview.html", "summary.pdf"), topTwo.map { it.name })
    }
}
