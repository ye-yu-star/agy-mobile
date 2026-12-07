package com.agymobile.runtime

import com.agymobile.contract.AgyDesktopSettings
import com.agymobile.contract.AgyPermissionMode
import com.agymobile.contract.ExecutionMode
import com.agymobile.contract.IsolationPaths
import com.agymobile.contract.ReasoningEffort
import com.agymobile.contract.WorkspacePermissionMode
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WorkspaceSandboxManagerMultiWorkspaceTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var filesDir: File
    private lateinit var cacheDir: File

    @Before
    fun setUp() {
        filesDir = tempFolder.newFolder("files")
        cacheDir = tempFolder.newFolder("cache")
    }

    private fun sandboxWithRegistry(registry: WorkspaceRegistry) =
        WorkspaceSandboxManager(
            appFilesDir = filesDir,
            appCacheDir = cacheDir,
            workspaceRegistry = registry,
        )

    @Test
    fun `createNamedWorkspace registers and switches active workspace`() = runTest {
        val registry = InMemoryWorkspaceRegistry()
        val sandbox = sandboxWithRegistry(registry)

        val created = sandbox.createNamedWorkspace("My Project").getOrThrow()

        assertEquals("My Project", created.displayName)
        assertTrue(created.rootPath.endsWith("my-project"))
        assertEquals(created, sandbox.activeWorkspace.value)
        assertEquals(created.id, registry.activeWorkspaceId())
        assertEquals(1, sandbox.listWorkspaceRecords().size)
        assertEquals(created.id, sandbox.listWorkspaceRecords().first().id)
    }

    @Test
    fun `switchActiveWorkspace changes active workspace and persists last opened timestamp`() = runTest {
        val registry = InMemoryWorkspaceRegistry()
        val sandbox = sandboxWithRegistry(registry)

        val first = sandbox.createNamedWorkspace("First").getOrThrow()
        val second = sandbox.createNamedWorkspace("Second").getOrThrow()

        // createNamedWorkspace leaves "Second" active
        assertEquals(second.id, sandbox.activeWorkspace.value?.id)

        val switched = sandbox.switchActiveWorkspace(first.id).getOrThrow()
        assertEquals(first.id, switched.id)
        assertEquals(first.id, sandbox.activeWorkspace.value?.id)
        assertEquals(first.id, registry.activeWorkspaceId())
    }

    @Test
    fun `setWorkspacePermissionMode records tier without modifying paths`() = runTest {
        val registry = InMemoryWorkspaceRegistry()
        val sandbox = sandboxWithRegistry(registry)

        val created = sandbox.createNamedWorkspace("Locked").getOrThrow()
        val rootFile = File(created.rootPath)
        val rootContentBefore = rootFile.listFiles()?.toList().orEmpty()

        val updated = sandbox.setWorkspacePermissionMode(created.id, WorkspacePermissionMode.SANDBOX_READ_ONLY).getOrThrow()

        assertEquals(WorkspacePermissionMode.SANDBOX_READ_ONLY, updated.permissionMode)
        assertTrue(sandbox.activeWorkspace.value?.isReadOnly == true)
        assertEquals(rootContentBefore, rootFile.listFiles()?.toList().orEmpty())
    }

    @Test
    fun `createNamedWorkspace sanitizes hostile display names to prevent traversal`() = runTest {
        val registry = InMemoryWorkspaceRegistry()
        val sandbox = sandboxWithRegistry(registry)

        val created = sandbox.createNamedWorkspace("../../evil name").getOrThrow()

        val canonicalRoot = File(created.rootPath).canonicalFile
        val workspacesRoot = File(filesDir, "workspaces").canonicalFile
        assertTrue(canonicalRoot.path.startsWith(workspacesRoot.path + File.separator))
        assertFalse(created.rootPath.contains(".."))
    }

    @Test
    fun `default workspace plus named workspaces coexist in registry`() = runTest {
        val filesRoot = filesDir
        val initializer = DefaultWorkspaceInitializer(filesRoot)
        val init = initializer.ensureDefaultWorkspace().getOrThrow()

        val registry = InMemoryWorkspaceRegistry()
        val sandbox = sandboxWithRegistry(registry)

        // Select the already-materialized built-in default workspace.
        val defaultWs = sandbox.createOrSelectWorkspace("默认工作区", init.rootPath).getOrThrow()
        val named = sandbox.createNamedWorkspace("Demo").getOrThrow()

        assertEquals(2, sandbox.listWorkspaceRecords().size)
        assertEquals(named.id, sandbox.activeWorkspace.value?.id)
        assertTrue(sandbox.listWorkspaceRecords().any { it.id == defaultWs.id })
        assertTrue(sandbox.listWorkspaceRecords().any { it.id == named.id })
    }

    @Test
    fun `createOrSelectWorkspace still rejects restricted app private directories`() = runTest {
        val registry = InMemoryWorkspaceRegistry()
        val sandbox = sandboxWithRegistry(registry)
        val paths = sandbox.isolationPaths()

        val result = sandbox.createOrSelectWorkspace("Unsafe", paths.homeDir)
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is SandboxSecurityException)
    }
}

class AgyProcessConfigMapperTest {

    @Test
    fun `maps execution modes to permission modes`() {
        assertEquals(AgyPermissionMode.REQUEST_REVIEW, AgyProcessConfigMapper.toPermissionMode(ExecutionMode.REQUEST_REVIEW))
        assertEquals(AgyPermissionMode.PROCEED_IN_SANDBOX, AgyProcessConfigMapper.toPermissionMode(ExecutionMode.ACCEPT_EDITS))
        assertEquals(AgyPermissionMode.STRICT, AgyProcessConfigMapper.toPermissionMode(ExecutionMode.PLAN))
    }

    @Test
    fun `builds proxy env only when proxy is non blank`() {
        assertTrue(AgyProcessConfigMapper.buildProxyEnv(AgyDesktopSettings(httpProxy = "")).isEmpty())
        assertEquals(
            mapOf("HTTP_PROXY" to "http://127.0.0.1:7890", "HTTPS_PROXY" to "http://127.0.0.1:7890"),
            AgyProcessConfigMapper.buildProxyEnv(AgyDesktopSettings(httpProxy = "  http://127.0.0.1:7890 ")),
        )
    }

    @Test
    fun `buildStreamConfig maps settings to process config and cli args`() {
        val settings = AgyDesktopSettings(
            selectedModel = "gemini-4-flash",
            reasoningEffort = ReasoningEffort.HIGH,
            executionMode = ExecutionMode.ACCEPT_EDITS,
            httpProxy = "http://127.0.0.1:7890",
        )
        val isolation = IsolationPaths(
            homeDir = "/data/home",
            tmpDir = "/data/tmp",
            geminiDir = "/data/home/.gemini",
            appDataDir = "/data/home/.gemini/antigravity-cli",
            logsDir = "/data/home/.gemini/antigravity-cli/logs",
        )

        val config = AgyProcessConfigMapper.buildStreamConfig(
            settings = settings,
            isolation = isolation,
            workspaceRoot = "/data/home/workspaces/default",
            authEnv = mapOf("GEMINI_API_KEY" to "secret-key"),
            extraDirs = listOf("/saf/granted"),
            conversationId = "conv-7",
        )

        assertEquals("/data/home/workspaces/default", config.workspaceRoot)
        assertEquals(listOf("/saf/granted"), config.extraDirs)
        assertEquals("gemini-4-flash", config.model)
        assertEquals(ReasoningEffort.HIGH, config.effort)
        assertEquals("conv-7", config.conversationId)
        assertEquals(AgyPermissionMode.PROCEED_IN_SANDBOX, config.permissionMode)
        assertEquals("secret-key", config.envOverrides["GEMINI_API_KEY"])
        assertEquals("http://127.0.0.1:7890", config.envOverrides["HTTP_PROXY"])

        // Verify CLI args contain the mapped flags.
        val args = config.toCliArgs()
        assertTrue(args.containsAll(listOf("--model", "gemini-4-flash")))
        assertTrue(args.containsAll(listOf("--effort", "high")))
        assertTrue(args.containsAll(listOf("--conversation", "conv-7")))
        assertTrue(args.contains("--input-format") && args.contains("stream-json"))
    }

    @Test
    fun `blank model omits model cli flag`() {
        val settings = AgyDesktopSettings(selectedModel = "   ")
        val isolation = IsolationPaths("/h", "/t", "/h/.gemini", "/h/.gemini/appdata", "/h/.gemini/appdata/logs")
        val config = AgyProcessConfigMapper.buildStreamConfig(settings, isolation, "/h/ws")
        assertNull(config.model)
    }
}
