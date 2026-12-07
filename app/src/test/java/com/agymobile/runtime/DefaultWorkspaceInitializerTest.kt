package com.agymobile.runtime

import com.agymobile.contract.WorkspacePermissionMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DefaultWorkspaceInitializerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `first launch creates builtin default workspace with manifest readme and notes`() {
        val filesDir = tempFolder.newFolder("files")
        val initializer = DefaultWorkspaceInitializer(filesDir)

        val result = initializer.ensureDefaultWorkspace().getOrThrow()

        assertTrue(result.createdFresh)
        assertEquals(File(filesDir, "workspaces/default").canonicalPath, result.rootPath)

        val readme = File(result.readmePath)
        val manifest = File(result.manifestPath)
        val notes = File(result.notesDirPath)

        assertTrue(readme.isFile)
        assertTrue(readme.readText().contains("默认工作区"))
        assertTrue(manifest.isFile)
        assertTrue(manifest.readText().contains(".agy-workspace") || manifest.readText().contains("permissionMode"))
        assertTrue(notes.isDirectory)
    }

    @Test
    fun `initialization is idempotent and never clobbers user edits`() {
        val filesDir = tempFolder.newFolder("files")
        val initializer = DefaultWorkspaceInitializer(filesDir)

        initializer.ensureDefaultWorkspace().getOrThrow()

        val readme = File(initializer.defaultWorkspaceRootPath, DefaultWorkspaceInitializer.README_FILE_NAME)
        readme.writeText("USER EDIT")

        val manifest = File(initializer.defaultWorkspaceRootPath, DefaultWorkspaceInitializer.MANIFEST_FILE_NAME)
        val manifestBefore = manifest.readText()

        val second = initializer.ensureDefaultWorkspace().getOrThrow()

        assertFalse(second.createdFresh)
        assertEquals("USER EDIT", readme.readText())
        assertEquals(manifestBefore, manifest.readText())
    }

    @Test
    fun `workspaces root is under filesDir workspaces directory`() {
        val filesDir = tempFolder.newFolder("files")
        val initializer = DefaultWorkspaceInitializer(filesDir)

        assertEquals(File(filesDir, "workspaces").canonicalPath, File(initializer.workspacesRootPath).canonicalPath)
        assertEquals(
            File(filesDir, "workspaces/default").canonicalPath,
            File(initializer.defaultWorkspaceRootPath).canonicalPath,
        )
    }

    @Test
    fun `manifest declares standard sandbox permission mode`() {
        val filesDir = tempFolder.newFolder("files")
        val initializer = DefaultWorkspaceInitializer(filesDir)
        initializer.ensureDefaultWorkspace().getOrThrow()

        val manifest = File(initializer.defaultWorkspaceRootPath, DefaultWorkspaceInitializer.MANIFEST_FILE_NAME)
        assertTrue(manifest.readText().contains(WorkspacePermissionMode.SANDBOX_STANDARD.name))
    }
}
