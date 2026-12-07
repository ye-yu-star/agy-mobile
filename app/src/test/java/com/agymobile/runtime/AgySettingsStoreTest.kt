package com.agymobile.runtime

import com.agymobile.contract.AgyDesktopSettings
import com.agymobile.contract.ExecutionMode
import com.agymobile.contract.ReasoningEffort
import com.agymobile.contract.WorkspacePermissionMode
import com.agymobile.contract.WorkspaceRecord
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AgySettingsStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var filesDir: File
    private lateinit var cacheDir: File

    @Before
    fun setUp() {
        filesDir = tempFolder.newFolder("files")
        cacheDir = tempFolder.newFolder("cache")
    }

    @Test
    fun `in memory store round trips defaults`() {
        val store = InMemoryAgySettingsStore()
        val defaults = store.load()

        assertEquals(AgyDesktopSettings.DEFAULT_MODEL, defaults.selectedModel)
        assertEquals(ReasoningEffort.MEDIUM, defaults.reasoningEffort)
        assertEquals(ExecutionMode.REQUEST_REVIEW, defaults.executionMode)
        assertTrue(defaults.sandboxEnabled)
        assertEquals("", defaults.httpProxy)
        assertEquals("default", defaults.activeWorkspaceId)
        assertTrue(defaults.autoStartForegroundService)
    }

    @Test
    fun `in memory store saves and reloads custom settings`() {
        val store = InMemoryAgySettingsStore()
        val custom = AgyDesktopSettings(
            selectedModel = "gemini-4-flash",
            reasoningEffort = ReasoningEffort.XHIGH,
            executionMode = ExecutionMode.ACCEPT_EDITS,
            sandboxEnabled = false,
            httpProxy = "http://127.0.0.1:7890",
            activeWorkspaceId = "project-a",
            autoStartForegroundService = false,
        )

        assertTrue(store.save(custom).isSuccess)
        assertEquals(custom, store.load())
    }

    @Test
    fun `codec falls back to defaults for corrupt or unknown persisted values`() {
        val decoded = AgySettingsCodec.decode(
            selectedModel = "   ",
            reasoningEffort = "NOT_A_REAL_EFFORT",
            executionMode = "bogus-mode",
            sandboxEnabled = null,
            httpProxy = "  http://127.0.0.1:7890  ",
            activeWorkspaceId = "  ",
            autoStartForegroundService = null,
        )

        assertEquals(AgyDesktopSettings.DEFAULT_MODEL, decoded.selectedModel)
        assertEquals(ReasoningEffort.MEDIUM, decoded.reasoningEffort)
        assertEquals(ExecutionMode.REQUEST_REVIEW, decoded.executionMode)
        assertTrue(decoded.sandboxEnabled)
        assertEquals("http://127.0.0.1:7890", decoded.httpProxy)
        assertEquals("default", decoded.activeWorkspaceId)
        assertTrue(decoded.autoStartForegroundService)
    }

    @Test
    fun `codec accepts cli value spelling for effort and mode`() {
        val decoded = AgySettingsCodec.decode(
            selectedModel = null,
            reasoningEffort = "max",
            executionMode = "accept-edits",
            sandboxEnabled = false,
            httpProxy = null,
            activeWorkspaceId = null,
            autoStartForegroundService = false,
        )

        assertEquals(ReasoningEffort.MAX, decoded.reasoningEffort)
        assertEquals(ExecutionMode.ACCEPT_EDITS, decoded.executionMode)
        assertFalse(decoded.sandboxEnabled)
    }

    @Test
    fun `workspace registry persists records with permission modes and active id`() {
        val registry = InMemoryWorkspaceRegistry()
        val now = 1_700_000_000_000L
        val records = listOf(
            WorkspaceRecord(
                id = "ws-1",
                displayName = "Default",
                rootPath = File(filesDir, "workspaces/default").absolutePath,
                permissionMode = WorkspacePermissionMode.SANDBOX_STANDARD,
                createdAtEpochMs = now,
                lastOpenedAtEpochMs = now,
            ),
            WorkspaceRecord(
                id = "ws-2",
                displayName = "Readonly",
                rootPath = File(filesDir, "workspaces/readonly").absolutePath,
                permissionMode = WorkspacePermissionMode.SANDBOX_READ_ONLY,
                createdAtEpochMs = now,
                lastOpenedAtEpochMs = now,
            ),
        )

        assertTrue(registry.saveRecords(records).isSuccess)
        assertTrue(registry.setActiveWorkspaceId("ws-2").isSuccess)

        assertEquals(records, registry.loadRecords())
        assertEquals("ws-2", registry.activeWorkspaceId())
    }

    @Test
    fun `workspace record to profile maps read only mode`() {
        val record = WorkspaceRecord(
            id = "ws-ro",
            displayName = "RO",
            rootPath = "/tmp/ro",
            permissionMode = WorkspacePermissionMode.SANDBOX_READ_ONLY,
            createdAtEpochMs = 1L,
            lastOpenedAtEpochMs = 2L,
        )

        val profile = record.toProfile()
        assertEquals("ws-ro", profile.id)
        assertTrue(profile.isReadOnly)

        val writable = record.copy(permissionMode = WorkspacePermissionMode.SANDBOX_STANDARD).toProfile()
        assertFalse(writable.isReadOnly)
    }
}
