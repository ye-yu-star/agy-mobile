package com.agymobile.runtime

import com.agymobile.contract.DesktopParityDefaults
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.StandardCharsets

class ProjectStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `first launch seeds default local and cloud remote projects and persists json`() {
        val storageFile = File(tempFolder.root, FileProjectRepository.DEFAULT_FILE_NAME)
        val defaultWorkspace = File(tempFolder.root, "workspaces/default").absolutePath
        val repo = FileProjectRepository(
            storageFile = storageFile,
            defaultWorkspacePath = defaultWorkspace,
            clock = { 1_700_000_000_000L },
        )

        val projects = repo.loadProjects()

        assertEquals(2, projects.size)
        val local = projects[0]
        assertEquals("default", local.id)
        assertEquals("默认工作区", local.name)
        assertEquals(defaultWorkspace, local.workspacePath)
        assertFalse(local.isCloudRemote)
        assertFalse(local.isCollapsed)

        val cloud = projects[1]
        assertEquals("cloud-remote-default", cloud.id)
        assertEquals("云端 Linux (Remote Agent)", cloud.name)
        assertEquals(DesktopParityDefaults.OFFICIAL_REMOTE_AGENT_URL, cloud.workspacePath)
        assertTrue(cloud.isCloudRemote)
        assertFalse(cloud.isCollapsed)

        assertTrue("Expected agy-projects.json to be created on first launch", storageFile.exists())
        assertFalse(
            "Atomic write must not leave stray .tmp file",
            File(tempFolder.root, "${storageFile.name}.tmp").exists(),
        )
    }

    @Test
    fun `create rename toggleCollapsed and delete persist across reloads`() {
        val storageFile = File(tempFolder.root, FileProjectRepository.DEFAULT_FILE_NAME)
        val defaultWorkspace = File(tempFolder.root, "workspaces/default").absolutePath
        var now = 1_000L
        val repo = FileProjectRepository(storageFile, defaultWorkspace, clock = { now })

        // Seed defaults first
        assertEquals(2, repo.loadProjects().size)

        now = 2_000L
        val created = repo.createProject(
            name = "  Mobile App  ",
            workspacePath = "  /data/user/0/com.agymobile/files/workspaces/mobile  ",
            isCloudRemote = false,
        )
        assertEquals("Mobile App", created.name)
        assertEquals("/data/user/0/com.agymobile/files/workspaces/mobile", created.workspacePath)
        assertEquals(2_000L, created.createdAtMs)
        assertFalse(created.isCloudRemote)

        val collapsed = repo.toggleCollapsed(created.id)
        assertNotNull(collapsed)
        assertTrue(collapsed!!.isCollapsed)

        val renamed = repo.renameProject(created.id, "  AGY Mobile v2  ")
        assertNotNull(renamed)
        assertEquals("AGY Mobile v2", renamed!!.name)
        assertTrue(renamed.isCollapsed)

        // Reload with a fresh repository instance to verify persistence
        val reloadedRepo = FileProjectRepository(storageFile, defaultWorkspace)
        val reloaded = reloadedRepo.loadProjects()
        assertEquals(3, reloaded.size)
        val persisted = reloaded.firstOrNull { it.id == created.id }
        assertNotNull(persisted)
        assertEquals("AGY Mobile v2", persisted!!.name)
        assertTrue(persisted.isCollapsed)

        // Delete user project
        assertTrue(reloadedRepo.deleteProject(created.id))
        assertFalse(reloadedRepo.deleteProject(created.id))
        assertEquals(2, FileProjectRepository(storageFile, defaultWorkspace).loadProjects().size)
    }

    @Test
    fun `deleting built-in default project is forbidden while cloud project can be deleted`() {
        val storageFile = File(tempFolder.root, FileProjectRepository.DEFAULT_FILE_NAME)
        val defaultWorkspace = File(tempFolder.root, "workspaces/default").absolutePath
        val repo = FileProjectRepository(storageFile, defaultWorkspace)

        assertEquals(2, repo.loadProjects().size)

        // Built-in default project must never be deleted
        assertFalse(repo.deleteProject("default"))
        assertTrue(repo.loadProjects().any { it.id == "default" })

        // Cloud remote entry may be deleted without being re-added when file remains valid
        assertTrue(repo.deleteProject("cloud-remote-default"))
        val afterDelete = FileProjectRepository(storageFile, defaultWorkspace).loadProjects()
        assertEquals(1, afterDelete.size)
        assertEquals("default", afterDelete.single().id)
    }

    @Test
    fun `corrupted json degrades safely to default projects without crashing`() {
        val storageFile = File(tempFolder.root, FileProjectRepository.DEFAULT_FILE_NAME)
        storageFile.writeText("{not-valid-json [[[", StandardCharsets.UTF_8)
        val defaultWorkspace = File(tempFolder.root, "workspaces/default").absolutePath

        val repo = FileProjectRepository(storageFile, defaultWorkspace)
        val projects = repo.loadProjects()

        assertEquals(2, projects.size)
        assertEquals("default", projects[0].id)
        assertEquals("cloud-remote-default", projects[1].id)
    }

    @Test
    fun `unknown ids and blank renames fail safely without corrupting storage`() {
        val storageFile = File(tempFolder.root, FileProjectRepository.DEFAULT_FILE_NAME)
        val defaultWorkspace = File(tempFolder.root, "workspaces/default").absolutePath
        val repo = FileProjectRepository(storageFile, defaultWorkspace)

        assertNull(repo.toggleCollapsed("nonexistent"))
        assertNull(repo.renameProject("nonexistent", "Valid"))
        assertNull(repo.renameProject("default", "   "))

        assertEquals("默认工作区", repo.loadProjects().first { it.id == "default" }.name)
    }
}
