package com.agymobile.ui.state

import com.agymobile.contract.AgyBinaryLocator
import com.agymobile.contract.AgyProcessConfig
import com.agymobile.contract.AgyProcessManager
import com.agymobile.contract.AgyProcessState
import com.agymobile.contract.AuthManager
import com.agymobile.contract.AuthState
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
import com.agymobile.engine.PermissionGateEngine
import com.agymobile.mcp.device.DeviceActionExecutor
import com.agymobile.mcp.device.DeviceContextSnapshot
import com.agymobile.mcp.device.DevicePolicyAndAuditStore
import com.agymobile.mcp.device.DeviceSafetyGuard
import com.agymobile.mcp.device.RealAndroidDeviceMcpServer
import com.agymobile.mcp.device.ScreenshotPayload
import com.agymobile.mcp.device.ShizukuStatus
import com.agymobile.mcp.ssh.InMemorySshProfileRepository
import com.agymobile.mcp.ssh.RealAndroidSshMcpServer
import com.agymobile.runtime.AgyCliCommandOutput
import com.agymobile.runtime.AgyCliCommandSpec
import com.agymobile.runtime.AgyMcpAutoRegistrar
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class S1IntegrationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `enabling master switch with autoRegisterMcp starts device MCP and registers android-device in libagy`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val storageDir = tempFolder.newFolder("s1-master-autostart")
        val sandbox = StubWorkspaceSandbox(tempFolder.root)
        val executor = FakeDeviceExecutor(accessibilityConnected = true)
        val capturedSpecs = mutableListOf<AgyCliCommandSpec>()
        val registrar = createRegistrar(
            sandbox = sandbox,
            dispatcher = dispatcher,
            capturedSpecs = capturedSpecs,
        )
        val server = createDeviceServer(
            storageDir = storageDir,
            executor = executor,
            registrar = registrar,
            dispatcher = dispatcher,
        )

        try {
            val vm = createViewModel(
                testScope = this,
                dispatcher = dispatcher,
                workspaceSandbox = sandbox,
                deviceServer = server,
                registrar = registrar,
            )
            advanceUntilIdle()

            assertFalse(vm.uiState.value.deviceControlUiState.masterEnabled)
            assertFalse(vm.uiState.value.deviceControlUiState.mcpServerRunning)
            assertFalse(vm.uiState.value.deviceControlUiState.registeredInAgyCli)
            assertTrue(capturedSpecs.isEmpty())

            // One-tap smooth loop: enabling masterEnabled with autoRegisterMcp=true starts server & registers
            vm.setDeviceMasterEnabled(true)
            advanceUntilIdle()

            val ui = vm.uiState.value.deviceControlUiState
            assertTrue(ui.masterEnabled)
            assertTrue(ui.autoRegisterMcp)
            assertTrue(ui.mcpServerRunning)
            val endpointUrl = ui.mcpEndpointUrl
            assertNotNull(endpointUrl)
            assertTrue(endpointUrl!!.startsWith("http://127.0.0.1:"))
            assertTrue(ui.registeredInAgyCli)
            assertEquals(20, ui.registeredToolCount)
            assertTrue(ui.mcpSyncSummary.isNotBlank())

            val addSpec = capturedSpecs.lastOrNull { it.args.take(2) == listOf("mcp", "add") }
            assertNotNull("Expected agy mcp add command to be executed", addSpec)
            val token = server.currentBearerToken()
            assertNotNull(token)
            assertEquals(
                listOf(
                    "mcp",
                    "add",
                    "--type",
                    "http",
                    "--header",
                    "Authorization: Bearer $token",
                    "android-device",
                    endpointUrl,
                ),
                addSpec!!.args,
            )
            assertTrue("Expected device rules file to be generated", registrar.deviceRulesFile.isFile)
        } finally {
            server.stopMcpServer()
        }
    }

    @Test
    fun `cold startup auto-starts and registers when policy persists and dev hand toggle persists`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val storageDir = tempFolder.newFolder("s1-cold-reload")
        val sandbox = StubWorkspaceSandbox(tempFolder.root)
        val executor = FakeDeviceExecutor(accessibilityConnected = true)
        val capturedSpecs1 = mutableListOf<AgyCliCommandSpec>()
        val registrar1 = createRegistrar(
            sandbox = sandbox,
            dispatcher = dispatcher,
            capturedSpecs = capturedSpecs1,
        )
        val server1 = createDeviceServer(
            storageDir = storageDir,
            executor = executor,
            registrar = registrar1,
            dispatcher = dispatcher,
        )

        try {
            val vm1 = createViewModel(
                testScope = this,
                dispatcher = dispatcher,
                workspaceSandbox = sandbox,
                deviceServer = server1,
                registrar = registrar1,
            )
            advanceUntilIdle()

            assertTrue(vm1.uiState.value.deviceControlUiState.showHandOverlay)
            vm1.setDeviceShowHandOverlay(false)
            vm1.setDeviceMasterEnabled(true)
            advanceUntilIdle()

            assertFalse(vm1.uiState.value.deviceControlUiState.showHandOverlay)
            assertFalse(executor.handOverlayStates.last())
            assertTrue(vm1.uiState.value.deviceControlUiState.mcpServerRunning)
            assertTrue(vm1.uiState.value.deviceControlUiState.registeredInAgyCli)
        } finally {
            server1.stopMcpServer()
        }

        // Cold restart against same storageDir should auto-start MCP server and re-register android-device
        val capturedSpecs2 = mutableListOf<AgyCliCommandSpec>()
        val registrar2 = createRegistrar(
            sandbox = sandbox,
            dispatcher = dispatcher,
            capturedSpecs = capturedSpecs2,
        )
        val server2 = createDeviceServer(
            storageDir = storageDir,
            executor = executor,
            registrar = registrar2,
            dispatcher = dispatcher,
        )

        try {
            val vm2 = createViewModel(
                testScope = this,
                dispatcher = dispatcher,
                workspaceSandbox = sandbox,
                deviceServer = server2,
                registrar = registrar2,
            )
            advanceUntilIdle()

            val reloaded = vm2.uiState.value.deviceControlUiState
            assertTrue(reloaded.masterEnabled)
            assertTrue(reloaded.autoRegisterMcp)
            assertFalse(reloaded.showHandOverlay)
            assertFalse(executor.handOverlayStates.last())
            assertTrue(reloaded.mcpServerRunning)
            assertNotNull(reloaded.mcpEndpointUrl)
            assertTrue(reloaded.registeredInAgyCli)
            assertTrue(capturedSpecs2.any { it.args.take(2) == listOf("mcp", "add") })

            // Disabling autoRegisterMcp persists false and unregisters android-device + removes rules file
            vm2.setDeviceAutoRegisterMcp(false)
            advanceUntilIdle()

            val afterDisableAuto = vm2.uiState.value.deviceControlUiState
            assertFalse(afterDisableAuto.autoRegisterMcp)
            assertFalse(afterDisableAuto.registeredInAgyCli)
            assertTrue(capturedSpecs2.any { it.args == listOf("mcp", "remove", "android-device") })
            assertFalse(registrar2.deviceRulesFile.exists())
        } finally {
            server2.stopMcpServer()
        }
    }

    @Test
    fun `manual syncDeviceMcpToEngine starts stopped server and redacts failures`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val storageDir = tempFolder.newFolder("s1-manual-sync")
        val sandbox = StubWorkspaceSandbox(tempFolder.root)
        val executor = FakeDeviceExecutor(accessibilityConnected = true)
        var shouldFailCli = false
        val capturedSpecs = mutableListOf<AgyCliCommandSpec>()
        val registrar = createRegistrar(
            sandbox = sandbox,
            dispatcher = dispatcher,
            capturedSpecs = capturedSpecs,
            commandHandler = { spec ->
                if (shouldFailCli) {
                    Result.success(
                        AgyCliCommandOutput(
                            exitCode = 1,
                            stdout = "",
                            stderr = "Authorization: Bearer secret123 failed",
                        ),
                    )
                } else {
                    Result.success(
                        AgyCliCommandOutput(
                            exitCode = 0,
                            stdout = "Added ${spec.args.lastOrNull()}",
                        ),
                    )
                }
            },
        )
        val server = createDeviceServer(
            storageDir = storageDir,
            executor = executor,
            registrar = registrar,
            dispatcher = dispatcher,
        )

        try {
            val vm = createViewModel(
                testScope = this,
                dispatcher = dispatcher,
                workspaceSandbox = sandbox,
                deviceServer = server,
                registrar = registrar,
            )
            advanceUntilIdle()

            assertFalse(vm.uiState.value.deviceControlUiState.masterEnabled)
            assertFalse(vm.uiState.value.deviceControlUiState.mcpServerRunning)

            vm.syncDeviceMcpToEngine()
            advanceUntilIdle()

            val synced = vm.uiState.value.deviceControlUiState
            assertTrue(synced.mcpServerRunning)
            assertTrue(synced.registeredInAgyCli)
            assertTrue(synced.mcpSyncSummary.contains("android-device"))

            // Subsequent manual sync failure must redact Bearer token in mcpSyncSummary
            shouldFailCli = true
            vm.syncDeviceMcpToEngine()
            advanceUntilIdle()

            val failedSummary = vm.uiState.value.deviceControlUiState.mcpSyncSummary
            assertTrue(failedSummary.contains("Bearer [REDACTED]"))
            assertFalse(failedSummary.contains("secret123"))
        } finally {
            server.stopMcpServer()
        }
    }

    @Test
    fun `runDeviceSelfTest executes GET_CONTEXT and SCREENSHOT when connected, sanitizes output, and skips when disconnected`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val storageDir = tempFolder.newFolder("s1-selftest")
        val sandbox = StubWorkspaceSandbox(tempFolder.root)
        val executor = FakeDeviceExecutor(accessibilityConnected = true)
        val registrar = createRegistrar(
            sandbox = sandbox,
            dispatcher = dispatcher,
            capturedSpecs = mutableListOf(),
        )
        val server = createDeviceServer(
            storageDir = storageDir,
            executor = executor,
            registrar = registrar,
            dispatcher = dispatcher,
        )

        try {
            val vm = createViewModel(
                testScope = this,
                dispatcher = dispatcher,
                workspaceSandbox = sandbox,
                deviceServer = server,
                registrar = registrar,
            )
            advanceUntilIdle()

            vm.setDeviceMasterEnabled(true)
            advanceUntilIdle()

            vm.runDeviceSelfTest()
            advanceUntilIdle()

            val resultConnected = vm.uiState.value.deviceControlUiState.lastSelfTestResult
            assertTrue("Expected Context OK in '$resultConnected'", resultConnected.contains("Context OK"))
            assertTrue("Expected foreground package in '$resultConnected'", resultConnected.contains("com.example.demo"))
            assertTrue("Expected screen dimensions in '$resultConnected'", resultConnected.contains("1080x2400"))
            assertTrue("Expected Screenshot OK in '$resultConnected'", resultConnected.contains("Screenshot OK"))
            assertTrue("Expected screenshot dimensions in '$resultConnected'", resultConnected.contains("720x1600"))
            assertTrue("Expected screenshot size in '$resultConnected'", resultConnected.contains("4096B"))
            assertFalse(
                "Self-test summary must never include raw base64",
                resultConnected.contains("/9j/4AAQSkZJRgFakeJpeg"),
            )

            val auditActions = vm.uiState.value.deviceAuditLogs.map { it.actionLabel }
            assertTrue("GET_CONTEXT" in auditActions)
            assertTrue("SCREENSHOT" in auditActions)

            // Subsequent status refresh must preserve lastSelfTestResult
            vm.refreshDeviceControlStatus()
            advanceUntilIdle()
            assertEquals(resultConnected, vm.uiState.value.deviceControlUiState.lastSelfTestResult)

            // Disconnected accessibility runs GET_CONTEXT and skips SCREENSHOT
            executor.accessibilityConnected = false
            vm.refreshDeviceControlStatus()
            vm.runDeviceSelfTest()
            advanceUntilIdle()

            val resultDisconnected = vm.uiState.value.deviceControlUiState.lastSelfTestResult
            assertTrue("Expected Context OK in '$resultDisconnected'", resultDisconnected.contains("Context OK"))
            assertTrue("Expected Screenshot SKIP in '$resultDisconnected'", resultDisconnected.contains("Screenshot SKIP"))
        } finally {
            server.stopMcpServer()
        }
    }

    @Test
    fun `RealAndroidSshMcpServer registers android-ssh on start and refresh and unregisters on stop`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val sandbox = StubWorkspaceSandbox(tempFolder.root)
        val capturedSpecs = mutableListOf<AgyCliCommandSpec>()
        val registrar = createRegistrar(
            sandbox = sandbox,
            dispatcher = dispatcher,
            capturedSpecs = capturedSpecs,
        )
        val sshServer = RealAndroidSshMcpServer(
            repository = InMemorySshProfileRepository(),
            permissionGate = PermissionGateEngine(),
            mcpAutoRegistrar = registrar,
        )

        try {
            val startResult = sshServer.start()
            assertTrue(startResult.isSuccess)
            assertEquals(McpServerStatus.RUNNING, sshServer.status.value)
            val endpoint = sshServer.endpointInfo.value
            assertNotNull(endpoint)
            assertTrue(endpoint!!.url.startsWith("http://127.0.0.1:"))
            assertTrue(registrar.registrationStateFlow.value.sshMcpRegistered)

            val addSpec = capturedSpecs.single { it.args.take(2) == listOf("mcp", "add") }
            assertEquals(
                listOf(
                    "mcp",
                    "add",
                    "--type",
                    "http",
                    "--header",
                    "Authorization: Bearer ${endpoint.authToken}",
                    "android-ssh",
                    endpoint.url,
                ),
                addSpec.args,
            )

            val refreshResult = sshServer.refreshMcpRegistration()
            assertTrue(refreshResult.isSuccess)
            assertEquals(2, capturedSpecs.count { it.args.take(2) == listOf("mcp", "add") })

            val stopResult = sshServer.stop()
            assertTrue(stopResult.isSuccess)
            assertEquals(McpServerStatus.DISABLED, sshServer.status.value)
            assertFalse(registrar.registrationStateFlow.value.sshMcpRegistered)
            assertEquals(listOf("mcp", "remove", "android-ssh"), capturedSpecs.last().args)
        } finally {
            sshServer.stop()
        }
    }

    private fun createRegistrar(
        sandbox: WorkspaceSandbox,
        dispatcher: CoroutineDispatcher,
        capturedSpecs: MutableList<AgyCliCommandSpec>,
        commandHandler: (AgyCliCommandSpec) -> Result<AgyCliCommandOutput> = { spec ->
            Result.success(AgyCliCommandOutput(exitCode = 0, stdout = "ok: ${spec.args.joinToString(" ")}"))
        },
    ): AgyMcpAutoRegistrar = AgyMcpAutoRegistrar(
        binaryLocator = object : AgyBinaryLocator {
            override fun resolveBinaryPath(): Result<String> = Result.success("/data/app/arm64/libagy.so")
        },
        isolationPathsProvider = { sandbox.isolationPaths() },
        commandExecutor = { spec ->
            capturedSpecs += spec
            commandHandler(spec)
        },
        globalGeminiDirProvider = { File(sandbox.isolationPaths().geminiDir) },
        ioDispatcher = dispatcher,
    )

    private fun createDeviceServer(
        storageDir: File,
        executor: FakeDeviceExecutor,
        registrar: AgyMcpAutoRegistrar,
        dispatcher: CoroutineDispatcher,
    ): RealAndroidDeviceMcpServer {
        var now = 1_750_000_000_000L
        return RealAndroidDeviceMcpServer(
            store = DevicePolicyAndAuditStore(storageDir),
            executor = executor,
            safetyGuard = DeviceSafetyGuard(clockMs = { now }),
            clockMs = {
                now += 1_000L
                now
            },
            mcpAutoRegistrar = registrar,
            ioDispatcher = dispatcher,
        )
    }

    private fun createViewModel(
        testScope: TestScope,
        dispatcher: CoroutineDispatcher,
        workspaceSandbox: WorkspaceSandbox,
        deviceServer: RealAndroidDeviceMcpServer,
        registrar: AgyMcpAutoRegistrar,
    ): AgyMainViewModel = AgyMainViewModel(
        processManager = StubProcessManager(),
        authManager = StubAuthManager(),
        workspaceSandbox = workspaceSandbox,
        permissionGate = StubPermissionGate(),
        deviceMcp = deviceServer,
        deviceControlController = deviceServer,
        ioDispatcher = dispatcher,
        externalScope = CoroutineScope(testScope.backgroundScope.coroutineContext + dispatcher),
        mcpAutoRegistrar = registrar,
    )

    private class FakeDeviceExecutor(
        var accessibilityConnected: Boolean = false,
        var foregroundPackage: String = "com.example.demo",
    ) : DeviceActionExecutor {
        val handOverlayStates = mutableListOf<Boolean>()

        override fun currentForegroundPackage(): String = foregroundPackage
        override fun isFocusedNodePassword(): Boolean = false
        override fun isAccessibilityConnected(): Boolean = accessibilityConnected
        override fun probeShizukuStatus(): ShizukuStatus = ShizukuStatus(
            available = false,
            authorized = false,
            summary = "Not installed",
        )

        override fun setShowHandOverlay(enabled: Boolean) {
            handOverlayStates += enabled
        }

        override fun getUiTree(maxNodes: Int): Result<List<DeviceUiNode>> = Result.success(emptyList())
        override fun tap(x: Int, y: Int): Result<Unit> = Result.success(Unit)
        override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Result<Unit> = Result.success(Unit)
        override fun inputText(text: String): Result<Unit> = Result.success(Unit)
        override fun globalAction(actionName: String): Result<Unit> = Result.success(Unit)
        override fun launchApp(packageName: String, blockedPackages: Set<String>): Result<String> =
            Result.success("Launched $packageName")

        override fun screenshot(): Result<String> = Result.success("/9j/4AAQSkZJRgFakeJpeg")

        override fun takeCompressedScreenshot(): Result<ScreenshotPayload> = Result.success(
            ScreenshotPayload(
                base64Jpeg = "/9j/4AAQSkZJRgFakeJpeg",
                filePath = "/cache/agy-screenshots/selftest_1.jpg",
                width = 720,
                height = 1600,
                sizeBytes = 4096L,
            ),
        )

        override fun getDeviceContext(): Result<DeviceContextSnapshot> = Result.success(
            DeviceContextSnapshot(
                timestampMs = 1_750_000_000_000L,
                isoTime = "2026-12-06T09:00:00Z",
                foregroundPackage = foregroundPackage,
                screenWidthPx = 1080,
                screenHeightPx = 2400,
                densityDpi = 420,
                density = 2.625f,
                batteryLevelPct = 88,
                isCharging = true,
                networkType = "WIFI",
                isNetworkConnected = true,
                isScreenLocked = false,
                isScreenInteractive = true,
                accessibilityConnected = accessibilityConnected,
            ),
        )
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
