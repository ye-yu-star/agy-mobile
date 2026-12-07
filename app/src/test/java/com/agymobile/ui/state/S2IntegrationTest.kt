package com.agymobile.ui.state

import com.agymobile.contract.ActiveBrainRoute
import com.agymobile.contract.AgyBinaryLocator
import com.agymobile.contract.AgyProcessConfig
import com.agymobile.contract.AgyProcessManager
import com.agymobile.contract.AgyProcessState
import com.agymobile.contract.AuthManager
import com.agymobile.contract.AuthState
import com.agymobile.contract.DeviceCapabilityCategory
import com.agymobile.contract.DeviceCapabilityToggles
import com.agymobile.contract.DeviceUiNode
import com.agymobile.contract.HighRiskOperationType
import com.agymobile.contract.IsolationPaths
import com.agymobile.contract.McpToolCallRequest
import com.agymobile.contract.NotificationRecord
import com.agymobile.contract.PathValidationResult
import com.agymobile.contract.PermissionAuditRecord
import com.agymobile.contract.PermissionDecision
import com.agymobile.contract.PermissionDecisionScope
import com.agymobile.contract.PermissionGate
import com.agymobile.contract.PermissionPolicyEvaluation
import com.agymobile.contract.PermissionRequest
import com.agymobile.contract.SessionPermissionRule
import com.agymobile.contract.StepState
import com.agymobile.contract.WorkspaceProfile
import com.agymobile.contract.WorkspaceSandbox
import com.agymobile.engine.HttpPostExecutor
import com.agymobile.engine.HttpPostRequest
import com.agymobile.engine.HttpPostResponse
import com.agymobile.engine.InMemoryApiKeyVault
import com.agymobile.engine.SecondaryApiProfileStore
import com.agymobile.engine.StandardApiToolLoopEngine
import com.agymobile.mcp.device.DeviceActionExecutor
import com.agymobile.mcp.device.DeviceContextSnapshot
import com.agymobile.mcp.device.DeviceNotificationProvider
import com.agymobile.mcp.device.DevicePolicyAndAuditStore
import com.agymobile.mcp.device.DeviceSafetyGuard
import com.agymobile.mcp.device.LaunchableAppInfo
import com.agymobile.mcp.device.RealAndroidDeviceMcpServer
import com.agymobile.mcp.device.ScreenshotPayload
import com.agymobile.mcp.device.ShizukuExecResult
import com.agymobile.mcp.device.ShizukuStatus
import com.agymobile.runtime.AgyCliCommandOutput
import com.agymobile.runtime.AgyMcpAutoRegistrar
import com.agymobile.ui.screen.ApiProfileDraft
import com.agymobile.ui.screen.ApiProtocolOption
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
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
import kotlinx.coroutines.test.runTest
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
class S2IntegrationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `switching to SECONDARY_API runs StandardApiToolLoopEngine with local device MCP tool call and streams into chat`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val deviceDir = tempFolder.newFolder("s2-device")
        val apiDir = tempFolder.newFolder("s2-api")
        val sandbox = StubWorkspaceSandbox(tempFolder.root)
        val executor = FakeS2DeviceExecutor(accessibilityConnected = true, shizukuAvailable = true, shizukuAuthorized = true)
        val notificationProvider = FakeNotificationProvider(initialConnected = true)
        val processManager = RecordingStubProcessManager()
        val vault = InMemoryApiKeyVault()
        val apiStore = SecondaryApiProfileStore(storageDir = apiDir, keyVault = vault)
        val server = createDeviceServer(deviceDir, executor, sandbox, dispatcher)

        val capturedRequests = mutableListOf<HttpPostRequest>()
        var round = 0
        val secondaryEngine = StandardApiToolLoopEngine(
            deviceMcp = server,
            httpExecutor = HttpPostExecutor { req ->
                capturedRequests += req
                round++
                when (round) {
                    1 -> HttpPostResponse(
                        statusCode = 200,
                        body = """
                            {
                              "id": "chatcmpl-s2-1",
                              "choices": [
                                {
                                  "message": {
                                    "role": "assistant",
                                    "content": null,
                                    "tool_calls": [
                                      {
                                        "id": "call_s2_tap",
                                        "type": "function",
                                        "function": {
                                          "name": "device_tap",
                                          "arguments": "{\"x\":240,\"y\":520}"
                                        }
                                      }
                                    ]
                                  }
                                }
                              ]
                            }
                        """.trimIndent(),
                    )
                    else -> HttpPostResponse(
                        statusCode = 200,
                        body = """
                            {
                              "id": "chatcmpl-s2-2",
                              "choices": [
                                {
                                  "message": {
                                    "role": "assistant",
                                    "content": "Completed tap on (240, 520) via shared device MCP."
                                  }
                                }
                              ]
                            }
                        """.trimIndent(),
                    )
                }
            },
        )

        try {
            val vm = createViewModel(
                testScope = this,
                dispatcher = dispatcher,
                workspaceSandbox = sandbox,
                processManager = processManager,
                deviceServer = server,
                apiStore = apiStore,
                secondaryEngine = secondaryEngine,
                notificationProvider = notificationProvider,
            )
            advanceUntilIdle()

            // Enable master + screen control capability
            vm.setDeviceMasterEnabled(true)
            vm.setScreenControlCapabilityEnabled(true)
            advanceUntilIdle()

            // Save a new DeepSeek OpenAI-compatible profile with encrypted key
            vm.saveSecondaryApiProfile(
                ApiProfileDraft(
                    id = "prof-deepseek",
                    name = "DeepSeek Test",
                    protocol = ApiProtocolOption.OPENAI_COMPATIBLE.wireValue,
                    baseUrl = "https://api.deepseek.com/v1/",
                    modelId = "deepseek-chat",
                    apiKeyInput = "sk-deepseek-secret-4242",
                    attachDeviceMcpTools = true,
                ),
            )
            advanceUntilIdle()

            assertEquals(1, vm.uiState.value.secondaryApiProfiles.size)
            assertEquals("prof-deepseek", vm.uiState.value.activeSecondaryApiProfileId)
            assertEquals(20, vm.uiState.value.deviceControlUiState.registeredToolCount)

            // Switch brain route to SECONDARY_API and send chat message
            vm.setActiveBrainRoute(ActiveBrainRoute.SECONDARY_API)
            vm.onComposerInputChange("Tap button at 240, 520")
            vm.sendMessage()
            advanceUntilIdle()

            assertEquals(0, processManager.startSessionCalls)
            assertEquals(0, processManager.writeStdinCalls)
            assertEquals(2, capturedRequests.size)
            assertEquals(listOf(240 to 520), executor.taps)

            val ui = vm.uiState.value
            assertFalse(ui.isTurnStreaming)
            assertEquals("", ui.composerInput)

            val userMsg = ui.messages.filterIsInstance<ChatMessageItem.User>().single()
            assertEquals("Tap button at 240, 520", userMsg.text)

            val toolStep = ui.messages.filterIsInstance<ChatMessageItem.ToolStep>().single()
            assertEquals("device_tap", toolStep.toolName)
            assertEquals(StepState.DONE, toolStep.state)
            assertNull(toolStep.errorMessage)
            assertNotNull(toolStep.output)

            val agentMsg = ui.messages.filterIsInstance<ChatMessageItem.AgentMessage>().single()
            assertFalse(agentMsg.isStreaming)
            assertEquals("Completed tap on (240, 520) via shared device MCP.", agentMsg.content)
        } finally {
            server.stopMcpServer()
        }
    }

    @Test
    fun `secondary API route handles missing profile, connection test, and profile deletion cleanly`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val deviceDir = tempFolder.newFolder("s2-err-device")
        val apiDir = tempFolder.newFolder("s2-err-api")
        val sandbox = StubWorkspaceSandbox(tempFolder.root)
        val executor = FakeS2DeviceExecutor()
        val vault = InMemoryApiKeyVault()
        val apiStore = SecondaryApiProfileStore(storageDir = apiDir, keyVault = vault)
        val server = createDeviceServer(deviceDir, executor, sandbox, dispatcher)

        val secondaryEngine = StandardApiToolLoopEngine(
            deviceMcp = server,
            httpExecutor = HttpPostExecutor { _ ->
                HttpPostResponse(
                    statusCode = 200,
                    body = """
                        {
                          "candidates": [
                            {
                              "content": {
                                "parts": [{"text": "OK"}]
                              }
                            }
                          ]
                        }
                    """.trimIndent(),
                )
            },
        )

        try {
            val vm = createViewModel(
                testScope = this,
                dispatcher = dispatcher,
                workspaceSandbox = sandbox,
                deviceServer = server,
                apiStore = apiStore,
                secondaryEngine = secondaryEngine,
            )
            advanceUntilIdle()

            // Sending on SECONDARY_API with no active profile emits clear error notice and stops streaming
            vm.setActiveBrainRoute(ActiveBrainRoute.SECONDARY_API)
            vm.sendMessage("hello")
            advanceUntilIdle()
            assertFalse(vm.uiState.value.isTurnStreaming)
            assertTrue(vm.uiState.value.messages.any { it is ChatMessageItem.SystemNotice && it.isError })

            // Save Gemini profile and run connectivity test
            vm.saveSecondaryApiProfile(
                ApiProfileDraft(
                    id = "prof-gemini",
                    name = "Gemini Test",
                    protocol = ApiProtocolOption.GEMINI_REST.wireValue,
                    baseUrl = "https://generativelanguage.googleapis.com/v1beta",
                    modelId = "gemini-2.5-flash",
                    apiKeyInput = "AIzaTestSecretKey9876",
                    attachDeviceMcpTools = true,
                ),
            )
            advanceUntilIdle()

            vm.testSecondaryApiProfile("prof-gemini")
            advanceUntilIdle()
            val feedback = vm.uiState.value.secondaryApiConnectivityResults["prof-gemini"]
            assertNotNull(feedback)
            assertTrue(feedback!!.success)
            assertEquals("OK", feedback.message)
            assertNull(vm.uiState.value.testingSecondaryApiProfileId)

            // Deleting profile removes it from store and clears vault secret
            vm.deleteSecondaryApiProfile("prof-gemini")
            advanceUntilIdle()
            assertTrue(vm.uiState.value.secondaryApiProfiles.isEmpty())
            assertNull(vm.uiState.value.activeSecondaryApiProfileId)
            assertFalse(vault.hasApiKey("agy_sec_prof-gemini"))
        } finally {
            server.stopMcpServer()
        }
    }

    @Test
    fun `granular 5-category capability toggles sync across ViewModel, UI matrix, notification bridge, and RealAndroidDeviceMcpServer`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val deviceDir = tempFolder.newFolder("s2-caps-device")
        val apiDir = tempFolder.newFolder("s2-caps-api")
        val sandbox = StubWorkspaceSandbox(tempFolder.root)
        val executor = FakeS2DeviceExecutor(
            accessibilityConnected = true,
            shizukuAvailable = true,
            shizukuAuthorized = true,
        )
        val notificationProvider = FakeNotificationProvider(initialConnected = false)
        val apiStore = SecondaryApiProfileStore(storageDir = apiDir, keyVault = InMemoryApiKeyVault())
        val server = createDeviceServer(deviceDir, executor, sandbox, dispatcher)

        try {
            val vm = createViewModel(
                testScope = this,
                dispatcher = dispatcher,
                workspaceSandbox = sandbox,
                deviceServer = server,
                apiStore = apiStore,
                notificationProvider = notificationProvider,
            )
            advanceUntilIdle()

            // Fail-closed defaults
            val initialMatrix = vm.uiState.value.deviceCapabilityMatrixUiState
            assertFalse(initialMatrix.screenControlEnabled)
            assertFalse(initialMatrix.notificationsEnabled)
            assertFalse(initialMatrix.notificationListenerConnected)
            assertFalse(initialMatrix.systemControlEnabled)
            assertFalse(initialMatrix.appsAndClipboardEnabled)
            assertFalse(initialMatrix.shizukuShellEnabled)
            assertTrue(initialMatrix.shizukuReady)

            // Enable master switch
            vm.setDeviceMasterEnabled(true)
            advanceUntilIdle()

            // Notifications stay denied until NOTIFICATIONS toggle is enabled
            assertFalse(
                server.invokeTool(McpToolCallRequest("device_list_notifications", "{}")).success,
            )

            // Toggle all 5 categories individually
            vm.setNotificationsCapabilityEnabled(true)
            vm.setSystemControlCapabilityEnabled(true)
            vm.setAppsAndClipboardCapabilityEnabled(true)
            vm.setShizukuShellCapabilityEnabled(true)
            vm.setScreenControlCapabilityEnabled(false)
            advanceUntilIdle()

            val updatedToggles = vm.uiState.value.deviceCapabilityToggles
            assertFalse(updatedToggles.screenControlEnabled)
            assertTrue(updatedToggles.notificationsEnabled)
            assertTrue(updatedToggles.systemControlEnabled)
            assertTrue(updatedToggles.appsAndClipboardEnabled)
            assertTrue(updatedToggles.shizukuShellEnabled)
            assertTrue(vm.uiState.value.deviceControlUiState.allowShizuku)

            // Notification listener connection stream updates matrix state live
            notificationProvider.setConnected(true)
            advanceUntilIdle()
            assertTrue(vm.uiState.value.deviceCapabilityMatrixUiState.notificationListenerConnected)

            // Tools governed by enabled toggles succeed; screen control fails closed
            assertTrue(server.invokeTool(McpToolCallRequest("device_list_notifications", "{}")).success)
            assertTrue(
                server.invokeTool(
                    McpToolCallRequest("device_system_control", """{"action":"volume_get"}"""),
                ).success,
            )
            assertTrue(
                server.invokeTool(
                    McpToolCallRequest("device_shizuku_exec", """{"command":"wm size"}"""),
                ).success,
            )
            assertFalse(
                server.invokeTool(McpToolCallRequest("device_tap", """{"x":10,"y":20}""")).success,
            )

            // Disabling allowShizuku also syncs SHIZUKU_SHELL toggle off
            vm.setDeviceAllowShizuku(false)
            advanceUntilIdle()
            assertFalse(vm.uiState.value.deviceCapabilityToggles.shizukuShellEnabled)
            assertFalse(vm.uiState.value.deviceCapabilityMatrixUiState.shizukuShellEnabled)
        } finally {
            server.stopMcpServer()
        }
    }

    @Test
    fun `web chat relay packs sanitized context to clipboard and imports normalized clipboard reply into composer`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val deviceDir = tempFolder.newFolder("s2-relay-device")
        val apiDir = tempFolder.newFolder("s2-relay-api")
        val sandbox = StubWorkspaceSandbox(tempFolder.root)
        val executor = FakeS2DeviceExecutor(accessibilityConnected = true)
        val apiStore = SecondaryApiProfileStore(storageDir = apiDir, keyVault = InMemoryApiKeyVault())
        val server = createDeviceServer(deviceDir, executor, sandbox, dispatcher)

        var clipboardMemory: String? = null

        try {
            val vm = createViewModel(
                testScope = this,
                dispatcher = dispatcher,
                workspaceSandbox = sandbox,
                deviceServer = server,
                apiStore = apiStore,
                clipboardWriter = { text ->
                    clipboardMemory = text
                    true
                },
                clipboardReader = { clipboardMemory },
            )
            advanceUntilIdle()

            // Empty clipboard returns false cleanly
            assertFalse(vm.importClipboardReply())
            assertTrue(vm.uiState.value.webChatRelayFeedback.orEmpty().isNotBlank())

            // Seed composer + secret token to verify sanitization in packed context
            vm.onComposerInputChange("Help debug Authorization: Bearer sk-top-secret-9999")
            val packed = vm.packContextForWebChat()
            assertEquals(clipboardMemory, packed)
            assertTrue(packed.contains("[AGY Mobile External Brain Context]"))
            assertFalse("Packed context must redact Bearer secret", packed.contains("sk-top-secret-9999"))
            assertTrue(packed.contains("DeviceControl:"))

            // Clear composer and import reply from clipboard with CRLF normalization
            vm.onComposerInputChange("")
            clipboardMemory = "  Step 1: Run ./gradlew testDebugUnitTest\r\nStep 2: Verify APK  "
            assertTrue(vm.importClipboardReply())
            assertEquals(
                "Step 1: Run ./gradlew testDebugUnitTest\nStep 2: Verify APK",
                vm.uiState.value.composerInput,
            )
        } finally {
            server.stopMcpServer()
        }
    }

    private fun createDeviceServer(
        storageDir: File,
        executor: FakeS2DeviceExecutor,
        sandbox: WorkspaceSandbox,
        dispatcher: CoroutineDispatcher,
    ): RealAndroidDeviceMcpServer {
        var now = 1_760_000_000_000L
        val registrar = AgyMcpAutoRegistrar(
            binaryLocator = object : AgyBinaryLocator {
                override fun resolveBinaryPath(): Result<String> = Result.success("/data/app/arm64/libagy.so")
            },
            isolationPathsProvider = { sandbox.isolationPaths() },
            commandExecutor = { spec ->
                Result.success(AgyCliCommandOutput(exitCode = 0, stdout = "ok: ${spec.args.joinToString(" ")}"))
            },
            globalGeminiDirProvider = { File(sandbox.isolationPaths().geminiDir) },
            ioDispatcher = dispatcher,
        )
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
        apiStore: SecondaryApiProfileStore,
        processManager: AgyProcessManager = RecordingStubProcessManager(),
        secondaryEngine: StandardApiToolLoopEngine? = null,
        notificationProvider: DeviceNotificationProvider = FakeNotificationProvider(false),
        clipboardWriter: ((String) -> Boolean)? = null,
        clipboardReader: (() -> String?)? = null,
    ): AgyMainViewModel = AgyMainViewModel(
        processManager = processManager,
        authManager = StubAuthManager(),
        workspaceSandbox = workspaceSandbox,
        permissionGate = StubPermissionGate(),
        deviceMcp = deviceServer,
        deviceControlController = deviceServer,
        ioDispatcher = dispatcher,
        externalScope = CoroutineScope(testScope.backgroundScope.coroutineContext + dispatcher),
        secondaryApiProfileStore = apiStore,
        secondaryApiEngine = secondaryEngine,
        notificationProvider = notificationProvider,
        clipboardWriter = clipboardWriter,
        clipboardReader = clipboardReader,
    )

    private class FakeNotificationProvider(initialConnected: Boolean) : DeviceNotificationProvider {
        private val _connected = MutableStateFlow(initialConnected)
        override val connectedFlow: StateFlow<Boolean> = _connected.asStateFlow()

        fun setConnected(connected: Boolean) {
            _connected.value = connected
        }

        override fun isConnected(): Boolean = _connected.value

        override fun listNotifications(maxCount: Int): List<NotificationRecord> = listOf(
            NotificationRecord(
                key = "notif-1",
                packageName = "com.example.chat",
                appLabel = "Chat",
                title = "Alice",
                text = "Ping",
                postedAtMs = 1_760_000_000_000L,
                canReply = true,
            ),
        )

        override fun replyToNotification(key: String, replyText: String): Result<String> =
            Result.success("Replied to $key")
    }

    private class FakeS2DeviceExecutor(
        var accessibilityConnected: Boolean = false,
        var shizukuAvailable: Boolean = false,
        var shizukuAuthorized: Boolean = false,
    ) : DeviceActionExecutor {
        val taps = mutableListOf<Pair<Int, Int>>()

        override fun currentForegroundPackage(): String = "com.example.demo"
        override fun isFocusedNodePassword(): Boolean = false
        override fun isAccessibilityConnected(): Boolean = accessibilityConnected
        override fun probeShizukuStatus(): ShizukuStatus = ShizukuStatus(
            available = shizukuAvailable,
            authorized = shizukuAuthorized,
            summary = if (shizukuAuthorized) "Ready" else "Unavailable",
        )

        override fun getUiTree(maxNodes: Int): Result<List<DeviceUiNode>> = Result.success(emptyList())
        override fun tap(x: Int, y: Int): Result<Unit> {
            taps += x to y
            return Result.success(Unit)
        }

        override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Result<Unit> = Result.success(Unit)
        override fun inputText(text: String): Result<Unit> = Result.success(Unit)
        override fun globalAction(actionName: String): Result<Unit> = Result.success(Unit)
        override fun launchApp(packageName: String, blockedPackages: Set<String>): Result<String> =
            Result.success("Launched $packageName")

        override fun screenshot(): Result<String> = Result.success("fakeBase64")
        override fun takeCompressedScreenshot(): Result<ScreenshotPayload> = Result.success(
            ScreenshotPayload("fakeBase64", "/cache/shot.jpg", 720, 1600, 1024L),
        )

        override fun getDeviceContext(): Result<DeviceContextSnapshot> = Result.success(
            DeviceContextSnapshot(
                timestampMs = 1_760_000_000_000L,
                isoTime = "2026-12-06T12:00:00Z",
                foregroundPackage = "com.example.demo",
                screenWidthPx = 1080,
                screenHeightPx = 2400,
                densityDpi = 420,
                density = 2.625f,
                batteryLevelPct = 90,
                isCharging = false,
                networkType = "WIFI",
                isNetworkConnected = true,
                isScreenLocked = false,
                isScreenInteractive = true,
                accessibilityConnected = accessibilityConnected,
            ),
        )

        override fun listLaunchableApps(query: String?, limit: Int): Result<List<LaunchableAppInfo>> =
            Result.success(listOf(LaunchableAppInfo("com.example.demo", "Demo")))

        override fun isNotificationListenerConnected(): Boolean = true

        override fun listNotifications(
            maxCount: Int,
            blockedPackages: Set<String>,
            packageFilter: String?,
        ): Result<List<NotificationRecord>> = Result.success(
            listOf(
                NotificationRecord(
                    key = "n1",
                    packageName = "com.example.chat",
                    appLabel = "Chat",
                    title = "Alice",
                    text = "Hello",
                    postedAtMs = 1_760_000_000_000L,
                    canReply = true,
                ),
            ),
        )

        override fun executeSystemControl(action: String, args: kotlinx.serialization.json.JsonObject): Result<String> =
            Result.success("""{"action":"$action","volume":50}""")

        override fun execShizukuCommand(command: String, timeoutMs: Long): Result<ShizukuExecResult> =
            Result.success(
                ShizukuExecResult(
                    command = command.trim().split(Regex("\\s+")),
                    exitCode = 0,
                    stdout = "Physical size: 1080x2400",
                    stderr = "",
                ),
            )
    }

    private class RecordingStubProcessManager : AgyProcessManager {
        var startSessionCalls = 0
        var writeStdinCalls = 0
        override val state: StateFlow<AgyProcessState> = MutableStateFlow(AgyProcessState.Idle)
        private val _stdout = MutableSharedFlow<String>(extraBufferCapacity = 8)
        private val _stderr = MutableSharedFlow<String>(extraBufferCapacity = 8)
        override val stdoutLines: Flow<String> = _stdout.asSharedFlow()
        override val stderrLines: Flow<String> = _stderr.asSharedFlow()

        override suspend fun startSession(config: AgyProcessConfig): Result<Unit> {
            startSessionCalls++
            return Result.success(Unit)
        }

        override suspend fun writeStdinLine(ndjsonLine: String): Result<Unit> {
            writeStdinCalls++
            return Result.success(Unit)
        }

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
        override fun validatePath(candidatePath: String, workspaceRoot: String): PathValidationResult =
            PathValidationResult.Allowed(candidatePath, "")
        override fun validateCommandCwd(candidateCwd: String, workspaceRoot: String): PathValidationResult =
            PathValidationResult.Allowed(candidateCwd, "")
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
