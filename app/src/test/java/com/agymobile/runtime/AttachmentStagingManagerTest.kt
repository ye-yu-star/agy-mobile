package com.agymobile.runtime

import com.agymobile.contract.AttachmentKind
import com.agymobile.contract.StagedAttachment
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.StandardCharsets

class AttachmentStagingManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `stageBytes persists attachments safely classifies kinds and removes cleanly`() {
        val workspace = tempFolder.newFolder("ws-attach")
        var counter = 0
        val manager = AttachmentStagingManager(
            idGenerator = { "id00000${++counter}-abcd" },
        )

        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x00, 0x01)
        val image = manager.stageBytes(
            workspaceRoot = workspace,
            displayName = "screenshot.png",
            mimeType = "image/png",
            bytes = pngBytes,
        ).getOrThrow()

        assertEquals(AttachmentKind.IMAGE, image.kind)
        assertEquals("screenshot.png", image.displayName)
        assertEquals("image/png", image.mimeType)
        assertEquals(pngBytes.size.toLong(), image.sizeBytes)
        assertTrue(image.relativeWorkspacePath.startsWith(".agy-attachments/"))
        assertTrue(image.relativeWorkspacePath.endsWith("_screenshot.png"))
        val stagedFile = File(image.absolutePath)
        assertTrue(stagedFile.isFile)
        assertArrayEquals(pngBytes, stagedFile.readBytes())
        assertEquals(
            File(workspace, AttachmentStagingManager.ATTACHMENTS_DIR_NAME).canonicalFile,
            stagedFile.parentFile?.canonicalFile,
        )

        val code = manager.stageBytes(
            workspaceRoot = workspace,
            displayName = "Main.kt",
            mimeType = "text/plain",
            bytes = "fun main() = Unit".toByteArray(StandardCharsets.UTF_8),
        ).getOrThrow()
        assertEquals(AttachmentKind.CODE, code.kind)

        val doc = manager.stageBytes(
            workspaceRoot = workspace,
            displayName = "design.pdf",
            mimeType = "application/pdf",
            bytes = "%PDF-1.7".toByteArray(StandardCharsets.UTF_8),
        ).getOrThrow()
        assertEquals(AttachmentKind.DOCUMENT, doc.kind)

        val other = manager.stageBytes(
            workspaceRoot = workspace,
            displayName = "archive.tar.gz",
            mimeType = "application/gzip",
            bytes = byteArrayOf(1, 2, 3),
        ).getOrThrow()
        assertEquals(AttachmentKind.OTHER, other.kind)

        // Remove staged attachment
        assertTrue(manager.removeAttachment(image))
        assertFalse(stagedFile.exists())
        assertFalse(manager.removeAttachment(image))

        // Refuse removing files outside .agy-attachments
        val externalFile = File(workspace, "important.txt").apply { writeText("keep me") }
        val forged = StagedAttachment(
            id = "forged",
            displayName = "important.txt",
            relativeWorkspacePath = "important.txt",
            absolutePath = externalFile.canonicalPath,
            mimeType = "text/plain",
            sizeBytes = externalFile.length(),
            kind = AttachmentKind.DOCUMENT,
        )
        assertFalse(manager.removeAttachment(forged))
        assertTrue(externalFile.exists())
    }

    @Test
    fun `stageBytes enforces 20 MiB per-file limit`() {
        val workspace = tempFolder.newFolder("ws-limit")
        val manager = AttachmentStagingManager()

        assertEquals(20L * 1024L * 1024L, AttachmentStagingManager.DEFAULT_MAX_FILE_SIZE_BYTES)

        val oversizedBytes = ByteArray((20 * 1024 * 1024) + 1)
        val result = manager.stageBytes(
            workspaceRoot = workspace,
            displayName = "huge.bin",
            mimeType = "application/octet-stream",
            bytes = oversizedBytes,
        )

        assertTrue("Files over 20 MiB must be rejected", result.isFailure)
        val attachDir = File(workspace, AttachmentStagingManager.ATTACHMENTS_DIR_NAME)
        assertTrue(
            "Rejected file must not leave staged artifacts on disk",
            !attachDir.exists() || attachDir.listFiles().orEmpty().isEmpty(),
        )

        // Custom exact boundary check
        val smallCapManager = AttachmentStagingManager(maxFileSizeBytes = 1024L)
        assertTrue(
            smallCapManager.stageBytes(workspace, "exact.txt", "text/plain", ByteArray(1024)).isSuccess,
        )
        assertTrue(
            smallCapManager.stageBytes(workspace, "over.txt", "text/plain", ByteArray(1025)).isFailure,
        )
    }

    @Test
    fun `stageBytes sanitizes traversal display names inside attachments directory`() {
        val workspace = tempFolder.newFolder("ws-traversal")
        val manager = AttachmentStagingManager()
        val canonicalAttachDir = File(workspace, AttachmentStagingManager.ATTACHMENTS_DIR_NAME).canonicalFile

        val hostileNames = listOf(
            "../../etc/passwd",
            "..\\..\\Windows\\System32\\evil.dll",
            "/absolute/path/secret.txt",
            "...",
            "",
            "sub/../nested/report (v1)!.pdf",
            "null\u0000byte.png",
        )

        for (hostile in hostileNames) {
            val staged = manager.stageBytes(
                workspaceRoot = workspace,
                displayName = hostile,
                mimeType = "text/plain",
                bytes = "payload".toByteArray(StandardCharsets.UTF_8),
            ).getOrThrow()

            assertFalse("Relative path must not contain '..': ${staged.relativeWorkspacePath}", staged.relativeWorkspacePath.contains(".."))
            assertTrue(staged.relativeWorkspacePath.startsWith(".agy-attachments/"))
            val stagedFile = File(staged.absolutePath).canonicalFile
            assertEquals(canonicalAttachDir, stagedFile.parentFile?.canonicalFile)
            assertTrue(stagedFile.isFile)
        }
    }

    @Test
    fun `buildPromptPrefix returns empty for no attachments and structured header for staged files`() {
        val workspace = tempFolder.newFolder("ws-prefix")
        val manager = AttachmentStagingManager(idGenerator = { "a1b2c3d4-1111" })

        assertEquals("", manager.buildPromptPrefix(emptyList()))

        val img = manager.stageBytes(
            workspaceRoot = workspace,
            displayName = "ui_mock.png",
            mimeType = "image/png",
            bytes = ByteArray(2_048),
        ).getOrThrow()
        val doc = manager.stageBytes(
            workspaceRoot = workspace,
            displayName = "spec.md",
            mimeType = "text/markdown",
            bytes = "# Spec\n".toByteArray(StandardCharsets.UTF_8),
        ).getOrThrow()

        val prefix = manager.buildPromptPrefix(listOf(img, doc))
        assertTrue(prefix.contains("[Attached Workspace Files]"))
        assertTrue(prefix.contains("1. ui_mock.png (IMAGE, image/png, 2.0 KB)"))
        assertTrue(prefix.contains(img.relativeWorkspacePath))
        assertTrue(prefix.contains(img.absolutePath))
        assertTrue(prefix.contains("2. spec.md (DOCUMENT, text/markdown, 7 B)"))
        assertTrue(prefix.contains(doc.relativeWorkspacePath))
    }
}
