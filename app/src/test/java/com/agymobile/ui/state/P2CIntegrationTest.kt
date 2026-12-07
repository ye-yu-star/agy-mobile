package com.agymobile.ui.state

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.agymobile.contract.AgyProcessConfig
import com.agymobile.contract.AgyProcessManager
import com.agymobile.contract.AgyProcessState
import com.agymobile.contract.AuthManager
import com.agymobile.contract.AuthState
import com.agymobile.contract.DeviceActionKind
import com.agymobile.contract.DeviceActionRequest
import com.agymobile.contract.DeviceControlChannel
import com.agymobile.contract.DeviceControlController
import com.agymobile.contract.DeviceSafetyPolicy
import com.agymobile.contract.DeviceUiNode
import com.agymobile.contract.HighRiskOperationType
import com.agymobile.contract.IsolationPaths
import com.agymobile.contract.McpServerStatus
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
import com.agymobile.mcp.device.DeviceActionExecutor
import com.agymobile.mcp.device.DevicePolicyAndAuditStore
import com.agymobile.mcp.device.DeviceSafetyGuard
import com.agymobile.mcp.device.RealAndroidDeviceMcpServer
import com.agymobile.mcp.device.ShizukuStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class P2CIntegrationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `default state is safely disabled and master switch plus guardrails persist across reloads`() = runTest {
        val storageDir = tempFolder.newFolder("p2c-policy")
        val sandbox = StubWorkspaceSandbox(tempFolder.root)
        val executor = FakeDeviceExecutor(accessibilityConnected = true)
        val server1 = createServer(storageDir = storageDir, executor = executor)

        val vm1 = createViewModel(
            testScope = this,
            workspaceSandbox = sandbox,
            deviceServer = server1,
        )
        advanceUntilIdle()

        // Default fail-closed state
        val initial = vm1.uiState.value.deviceControlUiState
        assertFalse(initial.masterEnabled)
        assertFalse(initial.allowShizuku)
        assertTrue(initial.blockPasswordFields)
        assertTrue(initial.requireConfirmHighRisk)
        assertEquals(30, initial.maxActionsPerMinute)
        assertFalse(initial.mcpServerRunning)
        assertNull(initial.mcpEndpointUrl)
        assertFalse(initial.emergencyStopped)
        assertTrue(initial.blockedPackages.contains("com.eg.android.AlipayGphone"))
        assertTrue(vm1.uiState.value.deviceAuditLogs.isEmpty())

        // Action blocked before master switch enabled
        val blockedBeforeEnable = server1.executeAction(
            DeviceActionRequest(
                action = DeviceActionKind.TAP,
                targetPackage = "com.example.demo",
                x = 120,
                y = 240,
            ),
        )
        assertFalse(blockedBeforeEnable.success)
        assertEquals(0, executor.tapCalls)

        // Enable master switch & tune safety guardrails
        vm1.setDeviceMasterEnabled(true)
        vm1.setDeviceAllowShizuku(true)
        vm1.setDeviceBlockPasswordFields(false)
        vm1.setDeviceRequireConfirmHighRisk(false)
        vm1.setDeviceMaxActionsPerMinute(60)
        advanceUntilIdle()

        val updated = vm1.uiState.value.deviceControlUiState
        assertTrue(updated.masterEnabled)
        assertTrue(updated.allowShizuku)
        assertFalse(updated.blockPasswordFields)
        assertFalse(updated.requireConfirmHighRisk)
        assertEquals(60, updated.maxActionsPerMinute)

        // Action now succeeds through executor
        val allowedAfterEnable = server1.executeAction(
            DeviceActionRequest(
                action = DeviceActionKind.TAP,
                targetPackage = "com.example.demo",
                x = 120,
                y = 240,
            ),
        )
        assertTrue(allowedAfterEnable.success)
        assertEquals(1, executor.tapCalls)

        // Cold reload from same storageDir preserves policy and audit logs
        val server2 = createServer(storageDir = storageDir, executor = executor)
        val vm2 = createViewModel(
            testScope = this,
            workspaceSandbox = sandbox,
            deviceServer = server2,
        )
        advanceUntilIdle()

        val reloaded = vm2.uiState.value.deviceControlUiState
        assertTrue(reloaded.masterEnabled)
        assertTrue(reloaded.allowShizuku)
        assertFalse(reloaded.blockPasswordFields)
        assertFalse(reloaded.requireConfirmHighRisk)
        assertEquals(60, reloaded.maxActionsPerMinute)
        assertEquals(2, vm2.uiState.value.deviceAuditLogs.size)
    }

    @Test
    fun `emergency kill switch halts device execution immediately and clear restores control`() = runTest {
        val storageDir = tempFolder.newFolder("p2c-kill-switch")
        val sandbox = StubWorkspaceSandbox(tempFolder.root)
        val executor = FakeDeviceExecutor(accessibilityConnected = true)
        val server = createServer(storageDir = storageDir, executor = executor)
        val vm = createViewModel(
            testScope = this,
            workspaceSandbox = sandbox,
            deviceServer = server,
        )
        advanceUntilIdle()

        vm.setDeviceMasterEnabled(true)
        assertTrue(vm.uiState.value.deviceControlUiState.masterEnabled)
        assertFalse(vm.uiState.value.deviceControlUiState.emergencyStopped)

        // Trigger Kill Switch
        vm.triggerDeviceEmergencyStop()
        assertTrue(vm.uiState.value.deviceControlUiState.emergencyStopped)

        val haltedResult = server.executeAction(
            DeviceActionRequest(
                action = DeviceActionKind.TAP,
                targetPackage = "com.example.demo",
                x = 50,
                y = 60,
            ),
        )
        assertFalse(haltedResult.success)
        assertEquals(0, executor.tapCalls)

        // Clear Kill Switch
        vm.clearDeviceEmergencyStop()
        assertFalse(vm.uiState.value.deviceControlUiState.emergencyStopped)

        val resumedResult = server.executeAction(
            DeviceActionRequest(
                action = DeviceActionKind.TAP,
                targetPackage = "com.example.demo",
                x = 50,
                y = 60,
            ),
        )
        assertTrue(resumedResult.success)
        assertEquals(1, executor.tapCalls)
    }

    @Test
    fun `blocked package add and remove enforce safety guard and update ui state`() = runTest {
        val storageDir = tempFolder.newFolder("p2c-blacklist")
        val sandbox = StubWorkspaceSandbox(tempFolder.root)
        val executor = FakeDeviceExecutor(
            accessibilityConnected = true,
            foregroundPackage = "com.custom.vault",
        )
        val server = createServer(storageDir = storageDir, executor = executor)
        val vm = createViewModel(
            testScope = this,
            workspaceSandbox = sandbox,
            deviceServer = server,
        )
        advanceUntilIdle()

        vm.setDeviceMasterEnabled(true)
        assertFalse("com.custom.vault" in vm.uiState.value.deviceControlUiState.blockedPackages)

        // Add custom sensitive package
        vm.addDeviceBlockedPackage("  com.custom.vault  ")
        assertTrue("com.custom.vault" in vm.uiState.value.deviceControlUiState.blockedPackages)

        val blockedResult = server.executeAction(
            DeviceActionRequest(
                action = DeviceActionKind.TAP,
                targetPackage = "com.custom.vault",
                x = 10,
                y = 20,
            ),
        )
        assertFalse(blockedResult.success)
        assertEquals(0, executor.tapCalls)

        // Remove custom package and verify action is allowed
        vm.removeDeviceBlockedPackage("com.custom.vault")
        assertFalse("com.custom.vault" in vm.uiState.value.deviceControlUiState.blockedPackages)

        val allowedResult = server.executeAction(
            DeviceActionRequest(
                action = DeviceActionKind.TAP,
                targetPackage = "com.custom.vault",
                x = 10,
                y = 20,
            ),
        )
        assertTrue(allowedResult.success)
        assertEquals(1, executor.tapCalls)
    }

    @Test
    fun `mcp server toggle updates endpoint, records and clears audit logs, and stops cleanly on onCleared`() = runTest {
        val mainDispatcher = UnconfinedTestDispatcher(testScheduler)
        Dispatchers.setMain(mainDispatcher)
        val storageDir = tempFolder.newFolder("p2c-mcp-lifecycle")
        val sandbox = StubWorkspaceSandbox(tempFolder.root)
        val executor = FakeDeviceExecutor(accessibilityConnected = true)
        val server = createServer(storageDir = storageDir, executor = executor)

        try {
            val vmStore = ViewModelStore()
            val factory = AgyMainViewModel.factory(
                processManager = StubProcessManager(),
                authManager = StubAuthManager(),
                workspaceSandbox = sandbox,
                permissionGate = StubPermissionGate(),
                deviceMcp = server,
                deviceControlController = server,
            )
            val vm = ViewModelProvider(vmStore, factory)[AgyMainViewModel::class.java]
            advanceUntilIdle()

            // Start MCP server via toggleDeviceMcpServer()
            vm.toggleDeviceMcpServer()
            advanceUntilIdle()

            val started = vm.uiState.value.deviceControlUiState
            assertTrue(started.mcpServerRunning)
            assertNotNull(started.mcpEndpointUrl)
            assertTrue(started.mcpEndpointUrl!!.startsWith("http://127.0.0.1:"))
            assertEquals(McpServerStatus.RUNNING, server.status.value)

            // Execute an action and confirm audit log appears in ViewModel state, then clear it
            vm.setDeviceMasterEnabled(true)
            val actionResult = server.executeAction(
                DeviceActionRequest(
                    action = DeviceActionKind.GLOBAL_ACTION,
                    channel = DeviceControlChannel.ACCESSIBILITY,
                    targetPackage = "com.example.demo",
                    globalActionName = "HOME",
                ),
            )
            assertTrue(actionResult.success)
            advanceUntilIdle()

            assertEquals(1, vm.uiState.value.deviceAuditLogs.size)
            assertEquals("GLOBAL_ACTION", vm.uiState.value.deviceAuditLogs.first().actionLabel)
            assertTrue(vm.uiState.value.deviceAuditLogs.first().allowed)

            vm.clearDeviceAuditLogs()
            advanceUntilIdle()
            assertTrue(vm.uiState.value.deviceAuditLogs.isEmpty())
            assertTrue(server.auditLogsFlow.value.isEmpty())

            // Toggle off and back on to ensure idempotent restart
            vm.toggleDeviceMcpServer()
            advanceUntilIdle()
            assertFalse(vm.uiState.value.deviceControlUiState.mcpServerRunning)
            assertNull(vm.uiState.value.deviceControlUiState.mcpEndpointUrl)

            vm.toggleDeviceMcpServer()
            advanceUntilIdle()
            assertTrue(vm.uiState.value.deviceControlUiState.mcpServerRunning)

            // Clearing ViewModelStore triggers onCleared() and stops loopback MCP server
            vmStore.clear()
            assertFalse(server.statusFlow.value.mcpServerRunning)
            assertNull(server.statusFlow.value.mcpEndpointUrl)
            assertEquals(McpServerStatus.DISABLED, server.status.value)
        } finally {
            server.stopMcpServer()
            Dispatchers.resetMain()
        }
    }

    private fun createServer(
        storageDir: File,
        executor: FakeDeviceExecutor,
    ): RealAndroidDeviceMcpServer {
        var now = 1_740_000_000_000L
        return RealAndroidDeviceMcpServer(
            store = DevicePolicyAndAuditStore(storageDir),
            executor = executor,
            safetyGuard = DeviceSafetyGuard(clockMs = { now }),
            clockMs = {
                now += 1_000L
                now
            },
        )
    }

    private fun createViewModel(
        testScope: TestScope,
        workspaceSandbox: WorkspaceSandbox,
        deviceServer: RealAndroidDeviceMcpServer,
    ): AgyMainViewModel {
        val dispatcher = UnconfinedTestDispatcher(testScope.testScheduler)
        return AgyMainViewModel(
            processManager = StubProcessManager(),
            authManager = StubAuthManager(),
            workspaceSandbox = workspaceSandbox,
            permissionGate = StubPermissionGate(),
            deviceMcp = deviceServer,
            deviceControlController = deviceServer,
            ioDispatcher = dispatcher,
            externalScope = CoroutineScope(testScope.backgroundScope.coroutineContext + dispatcher),
        )
    }

    private class FakeDeviceExecutor(
        var accessibilityConnected: Boolean = false,
        var foregroundPackage: String = "com.example.demo",
    ) : DeviceActionExecutor {
        var tapCalls: Int = 0
        var globalActionCalls: Int = 0

        override fun currentForegroundPackage(): String = foregroundPackage
        override fun isFocusedNodePassword(): Boolean = false
        override fun isAccessibilityConnected(): Boolean = accessibilityConnected
        override fun probeShizukuStatus(): ShizukuStatus = ShizukuStatus(
            available = false,
            authorized = false,
            summary = "Not installed",
        )

        override fun getUiTree(maxNodes: Int): Result<List<DeviceUiNode>> = Result.success(emptyList())
        override fun tap(x: Int, y: Int): Result<Unit> {
            tapCalls++
            return Result.success(Unit)
        }

        override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Result<Unit> =
            Result.success(Unit)

        override fun inputText(text: String): Result<Unit> = Result.success(Unit)
        override fun globalAction(actionName: String): Result<Unit> {
            globalActionCalls++
            return Result.success(Unit)
        }

        override fun launchApp(packageName: String, blockedPackages: Set<String>): Result<String> =
            Result.success("Launched $packageName")

        override fun screenshot(): Result<String> = Result.success("ZmFrZQ==")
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
