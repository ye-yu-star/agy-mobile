package com.agymobile.ui.state

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.agymobile.contract.AgyProcessConfig
import com.agymobile.contract.AgyProcessManager
import com.agymobile.contract.AgyProcessState
import com.agymobile.contract.AuthManager
import com.agymobile.contract.AuthState
import com.agymobile.contract.AutomationRunLog
import com.agymobile.contract.AutomationRunStatus
import com.agymobile.contract.AutomationSchedulerEngine
import com.agymobile.contract.AutomationTaskRecord
import com.agymobile.contract.HighRiskOperationType
import com.agymobile.contract.IsolationPaths
import com.agymobile.contract.PathValidationResult
import com.agymobile.contract.PathViolationReason
import com.agymobile.contract.PermissionAuditRecord
import com.agymobile.contract.PermissionDecision
import com.agymobile.contract.PermissionDecisionScope
import com.agymobile.contract.PermissionGate
import com.agymobile.contract.PermissionPolicyEvaluation
import com.agymobile.contract.PermissionRequest
import com.agymobile.contract.SessionPermissionRule
import com.agymobile.contract.WorkspaceProfile
import com.agymobile.contract.WorkspaceSandbox
import com.agymobile.runtime.DefaultAutomationEngine
import com.agymobile.runtime.FileAutomationRepository
import com.agymobile.runtime.FileBrowserTabRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.ZoneOffset

@OptIn(ExperimentalCoroutinesApi::class)
class M2IntegrationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `multi-tab browser actions persist across ViewModel restarts and block unsafe schemes`() = runTest {
        val browserFile = File(tempFolder.root, FileBrowserTabRepository.DEFAULT_FILE_NAME)
        val repo1 = FileBrowserTabRepository(storageFile = browserFile, clock = { 1_700_000_000_000L })

        val vm1 = createViewModel(
            testScope = this,
            browserTabRepository = repo1,
        )
        advanceUntilIdle()

        // Default seeded tab + 2 bookmarks
        assertEquals(1, vm1.uiState.value.browserTabs.size)
        assertEquals(FileBrowserTabRepository.DEFAULT_TAB_URL, vm1.uiState.value.browserTabs.first().url)
        assertEquals(2, vm1.uiState.value.browserBookmarks.size)

        // Open second tab and update it
        vm1.openBrowserTab("github.com/google", title = "GitHub")
        assertEquals(2, vm1.uiState.value.browserTabs.size)
        val secondTab = vm1.uiState.value.browserTabs.last()
        assertEquals("https://github.com/google", secondTab.url)
        assertEquals(secondTab.id, vm1.uiState.value.activeBrowserTabId)

        vm1.updateBrowserTab(secondTab.id, "https://developer.android.com/jetpack", "Android Jetpack")
        assertEquals(
            "https://developer.android.com/jetpack",
            vm1.uiState.value.browserTabs.first { it.id == secondTab.id }.url,
        )
        assertEquals(
            "Android Jetpack",
            vm1.uiState.value.browserTabs.first { it.id == secondTab.id }.title,
        )

        // Add bookmark & reject dangerous schemes without crashing
        vm1.addBrowserBookmark("Android Jetpack", "https://developer.android.com/jetpack")
        assertEquals(3, vm1.uiState.value.browserBookmarks.size)

        vm1.openBrowserTab("javascript:alert(1)")
        assertEquals(2, vm1.uiState.value.browserTabs.size)
        assertNotNull(vm1.uiState.value.bannerMessage)

        vm1.openBrowserTab("file:///etc/passwd")
        assertEquals(2, vm1.uiState.value.browserTabs.size)

        // Select first tab and persist
        val firstTabId = vm1.uiState.value.browserTabs.first().id
        vm1.selectBrowserTab(firstTabId)
        assertEquals(firstTabId, vm1.uiState.value.activeBrowserTabId)

        // Cold-restart ViewModel against the same JSON file
        val repo2 = FileBrowserTabRepository(storageFile = browserFile, clock = { 1_700_000_050_000L })
        val vm2 = createViewModel(
            testScope = this,
            browserTabRepository = repo2,
        )
        advanceUntilIdle()

        assertEquals(2, vm2.uiState.value.browserTabs.size)
        assertEquals(firstTabId, vm2.uiState.value.activeBrowserTabId)
        assertEquals(3, vm2.uiState.value.browserBookmarks.size)

        // Remove bookmark and close all tabs -> fallback default tab preserved
        val customBm = vm2.uiState.value.browserBookmarks.first { it.url == "https://developer.android.com/jetpack" }
        vm2.removeBrowserBookmark(customBm.id)
        assertEquals(2, vm2.uiState.value.browserBookmarks.size)

        vm2.closeBrowserTab(secondTab.id)
        assertEquals(1, vm2.uiState.value.browserTabs.size)
        vm2.closeBrowserTab(firstTabId)
        assertEquals(1, vm2.uiState.value.browserTabs.size)
        assertEquals(FileBrowserTabRepository.DEFAULT_TAB_URL, vm2.uiState.value.browserTabs.first().url)
    }

    @Test
    fun `automation CRUD runNow and sidecar import export flow end-to-end in ViewModel`() = runTest {
        val storageFile = File(tempFolder.root, FileAutomationRepository.DEFAULT_FILE_NAME)
        val nowMs = 1_735_689_600_000L // 2025-01-01T00:00:00Z
        var clockMs = nowMs

        val repository = FileAutomationRepository(
            storageFile = storageFile,
            maxLogs = 50,
            clock = { clockMs },
            zoneId = ZoneOffset.UTC,
        )
        var shouldFail = false
        val executedPrompts = mutableListOf<String>()
        val engine = DefaultAutomationEngine(
            repository = repository,
            promptExecutor = { task ->
                executedPrompts += task.prompt
                clockMs += 250L
                if (shouldFail) {
                    Result.failure(IllegalStateException("Offline: auth required"))
                } else {
                    Result.success("Checked repo status cleanly")
                }
            },
            scope = backgroundScope,
            checkIntervalMs = 60_000L,
            clock = { clockMs },
            zoneId = ZoneOffset.UTC,
        )

        val vm = createViewModel(
            testScope = this,
            automationEngine = engine,
        )
        advanceUntilIdle()

        // Navigate to AUTOMATION tab
        vm.selectTab(AgyNavTab.AUTOMATION)
        assertEquals(AgyNavTab.AUTOMATION, vm.uiState.value.selectedTab)

        // Create task
        val created = vm.upsertAutomationTask(
            AutomationTaskRecord(
                id = "",
                name = "Morning Git Digest",
                cronExpression = "0 9 * * *",
                prompt = "Summarize workspace git status",
                projectId = "default",
                enabled = true,
            ),
        ).getOrThrow()

        advanceUntilIdle()
        assertEquals(1, vm.uiState.value.automationTasks.size)
        assertEquals("Morning Git Digest", vm.uiState.value.automationTasks.first().name)
        assertTrue(vm.uiState.value.automationSidecarExportJson.contains("builtin: schedule"))

        // Run now (success)
        vm.runAutomationNow(created.id)
        advanceUntilIdle()
        assertEquals(listOf("Summarize workspace git status"), executedPrompts)
        assertEquals(1, vm.uiState.value.automationLogs.size)
        assertEquals(AutomationRunStatus.SUCCEEDED, vm.uiState.value.automationLogs.first().status)
        assertEquals(AutomationRunStatus.SUCCEEDED, vm.uiState.value.automationTasks.first().lastRunStatus)

        // Run now (failure degrades cleanly into FAILED log & banner)
        shouldFail = true
        vm.runAutomationNow(created.id)
        advanceUntilIdle()
        assertEquals(2, vm.uiState.value.automationLogs.size)
        assertEquals(AutomationRunStatus.FAILED, vm.uiState.value.automationTasks.first().lastRunStatus)
        assertTrue(vm.uiState.value.automationTasks.first().lastRunSummary.contains("Offline"))

        // Toggle disabled
        val disabled = vm.toggleAutomationTask(created.id, enabled = false)
        advanceUntilIdle()
        assertNotNull(disabled)
        assertFalse(vm.uiState.value.automationTasks.first().enabled)

        // Export sidecar JSON & import into a fresh repository + ViewModel
        val exportedJson = vm.exportAutomationSidecarJson()
        assertTrue(exportedJson.contains("Morning Git Digest"))

        val secondFile = File(tempFolder.root, "second-automations.json")
        val secondEngine = DefaultAutomationEngine(
            repository = FileAutomationRepository(
                storageFile = secondFile,
                clock = { clockMs },
                zoneId = ZoneOffset.UTC,
            ),
            promptExecutor = { Result.success("ok") },
            scope = backgroundScope,
            checkIntervalMs = 60_000L,
            clock = { clockMs },
            zoneId = ZoneOffset.UTC,
        )
        val vm2 = createViewModel(
            testScope = this,
            automationEngine = secondEngine,
        )
        advanceUntilIdle()

        val importResult = vm2.importAutomationSidecarJson(exportedJson)
        advanceUntilIdle()
        assertTrue(importResult.isSuccess)
        assertEquals(1, importResult.getOrNull())
        assertEquals(1, vm2.uiState.value.automationTasks.size)
        assertEquals("Morning Git Digest", vm2.uiState.value.automationTasks.first().name)

        // Reject malformed import cleanly
        val badImport = vm2.importAutomationSidecarJson("{not-valid-json")
        assertTrue(badImport.isFailure)

        // Delete task
        assertTrue(vm.deleteAutomationTask(created.id))
        advanceUntilIdle()
        assertTrue(vm.uiState.value.automationTasks.isEmpty())

        engine.stop()
        secondEngine.stop()
    }

    @Test
    fun `ViewModel starts automationEngine on init and stops it onCleared`() {
        val mainDispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        try {
            val spyEngine = SpyAutomationEngine()
            val store = ViewModelStore()
            val factory = AgyMainViewModel.factory(
                processManager = StubProcessManager(),
                authManager = StubAuthManager(),
                workspaceSandbox = StubWorkspaceSandbox(tempFolder.root),
                permissionGate = StubPermissionGate(),
                automationEngine = spyEngine,
            )
            val provider = ViewModelProvider(store, factory)
            provider[AgyMainViewModel::class.java]

            assertEquals(1, spyEngine.startCalls)
            assertEquals(0, spyEngine.stopCalls)

            store.clear()

            assertEquals(1, spyEngine.startCalls)
            assertEquals(1, spyEngine.stopCalls)
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun createViewModel(
        testScope: TestScope,
        browserTabRepository: FileBrowserTabRepository? = null,
        automationEngine: AutomationSchedulerEngine? = null,
    ): AgyMainViewModel {
        val dispatcher = UnconfinedTestDispatcher(testScope.testScheduler)
        return AgyMainViewModel(
            processManager = StubProcessManager(),
            authManager = StubAuthManager(),
            workspaceSandbox = StubWorkspaceSandbox(tempFolder.root),
            permissionGate = StubPermissionGate(),
            ioDispatcher = dispatcher,
            externalScope = CoroutineScope(testScope.backgroundScope.coroutineContext + dispatcher),
            browserTabRepository = browserTabRepository,
            automationEngine = automationEngine,
        )
    }

    private class SpyAutomationEngine : AutomationSchedulerEngine {
        var startCalls = 0
        var stopCalls = 0

        override val tasksFlow: StateFlow<List<AutomationTaskRecord>> = MutableStateFlow(emptyList())
        override val logsFlow: StateFlow<List<AutomationRunLog>> = MutableStateFlow(emptyList())

        override fun start() {
            startCalls += 1
        }

        override fun stop() {
            stopCalls += 1
        }

        override fun refresh() = Unit
        override fun upsertTask(task: AutomationTaskRecord): Result<AutomationTaskRecord> = Result.success(task)
        override fun deleteTask(taskId: String): Boolean = false
        override fun toggleTask(taskId: String, enabled: Boolean): AutomationTaskRecord? = null
        override suspend fun runNow(taskId: String): Result<AutomationRunLog> =
            Result.failure(UnsupportedOperationException("stub"))
        override fun exportSidecarJson(): String = """{"version":1,"schedules":[]}"""
        override fun importSidecarJson(json: String): Result<Int> = Result.success(0)
    }

    private class StubProcessManager : AgyProcessManager {
        override val state: StateFlow<AgyProcessState> = MutableStateFlow(AgyProcessState.Idle)
        private val _stdout = MutableSharedFlow<String>(extraBufferCapacity = 16)
        private val _stderr = MutableSharedFlow<String>(extraBufferCapacity = 16)
        override val stdoutLines: Flow<String> = _stdout.asSharedFlow()
        override val stderrLines: Flow<String> = _stderr.asSharedFlow()
        override suspend fun startSession(config: AgyProcessConfig): Result<Unit> = Result.success(Unit)
        override suspend fun writeStdinLine(ndjsonLine: String): Result<Unit> = Result.success(Unit)
        override suspend fun closeStdinAndWait(timeoutMs: Long): Result<Int> = Result.success(0)
        override suspend fun interruptTurn(): Result<Unit> = Result.success(Unit)
        override suspend fun terminate(): Result<Unit> = Result.success(Unit)
        override suspend fun runOneShot(config: AgyProcessConfig, args: List<String>): Result<String> =
            Result.success("")
    }

    private class StubAuthManager : AuthManager {
        override val authState: StateFlow<AuthState> = MutableStateFlow(AuthState.Unauthenticated)
        override suspend fun refreshStatus(): AuthState = authState.value
        override suspend fun startPkceLogin(): Result<String> = Result.failure(UnsupportedOperationException())
        override suspend fun submitPkceAuthorizationCode(codeOrRedirectUri: String): Result<AuthState> =
            Result.failure(UnsupportedOperationException())
        override suspend fun cancelPkceLogin() = Unit
        override suspend fun saveApiKey(apiKey: CharArray): Result<AuthState> =
            Result.failure(UnsupportedOperationException())
        override suspend fun clearCredentials(): Result<Unit> = Result.success(Unit)
        override suspend fun resolveLaunchEnv(): Map<String, String> = emptyMap()
    }

    private class StubWorkspaceSandbox(root: File) : WorkspaceSandbox {
        private val wsRoot = File(root, "ws").apply { mkdirs() }
        private val homeDir = File(root, "home").apply { mkdirs() }
        private val tmpDir = File(root, "tmp").apply { mkdirs() }
        private val defaultProfile = WorkspaceProfile(
            id = "ws-default",
            displayName = "Default",
            rootPath = wsRoot.canonicalPath,
            createdAtEpochMs = 1_000L,
            lastOpenedAtEpochMs = 1_000L,
        )
        override val activeWorkspace: StateFlow<WorkspaceProfile?> = MutableStateFlow(defaultProfile)
        override val workspaces: StateFlow<List<WorkspaceProfile>> = MutableStateFlow(listOf(defaultProfile))
        override fun isolationPaths(): IsolationPaths = IsolationPaths(
            homeDir = homeDir.canonicalPath,
            tmpDir = tmpDir.canonicalPath,
            geminiDir = File(homeDir, ".gemini").canonicalPath,
            appDataDir = "antigravity-cli",
            logsDir = File(homeDir, "logs").canonicalPath,
        )
        override suspend fun createOrSelectWorkspace(displayName: String, rootPath: String): Result<WorkspaceProfile> =
            Result.success(defaultProfile)
        override fun validatePath(candidatePath: String, workspaceRoot: String): PathValidationResult {
            val rootCanonical = File(workspaceRoot).canonicalFile.path
            val targetCanonical = File(candidatePath).canonicalFile.path
            return if (targetCanonical == rootCanonical || targetCanonical.startsWith(rootCanonical + File.separator)) {
                PathValidationResult.Allowed(targetCanonical, "")
            } else {
                PathValidationResult.Denied(candidatePath, PathViolationReason.PATH_TRAVERSAL_DETECTED)
            }
        }
        override fun validateCommandCwd(candidateCwd: String, workspaceRoot: String): PathValidationResult =
            validatePath(candidateCwd, workspaceRoot)
        override fun buildIsolatedEnvironment(baseEnv: Map<String, String>): Map<String, String> = baseEnv
    }

    private class StubPermissionGate : PermissionGate {
        override val pendingRequests: StateFlow<List<PermissionRequest>> = MutableStateFlow(emptyList())
        override val sessionRules: StateFlow<List<SessionPermissionRule>> = MutableStateFlow(emptyList())
        override val auditTrail: StateFlow<List<PermissionAuditRecord>> = MutableStateFlow(emptyList())
        override fun evaluatePolicy(operationType: HighRiskOperationType, targetResource: String): PermissionPolicyEvaluation =
            PermissionPolicyEvaluation.REQUIRE_USER_PROMPT
        override suspend fun requestApproval(request: PermissionRequest): PermissionDecision =
            PermissionDecision(request.requestId, approved = false, PermissionDecisionScope.DENY_ONCE, 0L)
        override suspend fun submitDecision(decision: PermissionDecision) = Unit
        override suspend fun clearSessionRules() = Unit
    }
}
