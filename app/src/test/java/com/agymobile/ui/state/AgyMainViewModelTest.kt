package com.agymobile.ui.state

import androidx.lifecycle.ViewModelStore
import com.agymobile.contract.AgyBinaryLocator
import com.agymobile.contract.AgyDesktopSettings
import com.agymobile.contract.AgyForegroundServiceController
import com.agymobile.contract.AgyProcessConfig
import com.agymobile.contract.AgyProcessManager
import com.agymobile.contract.AgyProcessState
import com.agymobile.contract.AgySettingsStore
import com.agymobile.contract.AuthManager
import com.agymobile.contract.AuthMethod
import com.agymobile.contract.AuthState
import com.agymobile.contract.EngineRuntimeController
import com.agymobile.contract.EngineRuntimeStatus
import com.agymobile.contract.EngineTerminalLine
import com.agymobile.contract.ForegroundServiceState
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
import com.agymobile.contract.ProjectRepository
import com.agymobile.contract.ReasoningEffort
import com.agymobile.contract.RemoteControlState
import com.agymobile.contract.RiskLevel
import com.agymobile.contract.SessionPermissionRule
import com.agymobile.contract.StepState
import com.agymobile.contract.TokenUsage
import com.agymobile.contract.WorkspaceProfile
import com.agymobile.contract.WorkspaceSandbox
import com.agymobile.runtime.FileProjectRepository
import com.agymobile.runtime.InMemoryAgySettingsStore
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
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
class AgyMainViewModelTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `streams multi-turn responses tools and computes per-turn and cumulative cache hit rates`() = runTest {
        val harness = createHarness(this)
        val vm = harness.viewModel
        advanceUntilIdle()

        // Configure proxy + save API key so AgyProcessConfig carries both into launch env
        harness.authManager.saveApiKey("AIzaFakeKey123".toCharArray())
        vm.updateProxyConfig(
            ProxyConfig(
                enabled = true,
                httpProxy = "http://127.0.0.1:7890",
                httpsProxy = "http://127.0.0.1:7890",
            ),
        )
        vm.onComposerInputChange("Inspect workspace and reply apple")
        vm.sendMessage()
        advanceUntilIdle()

        val startedConfig = requireNotNull(harness.processManager.lastStartedConfig)
        assertEquals("AIzaFakeKey123", startedConfig.envOverrides["GEMINI_API_KEY"])
        assertEquals("http://127.0.0.1:7890", startedConfig.envOverrides["HTTPS_PROXY"])
        assertEquals(1, harness.processManager.writtenStdinLines.size)
        assertTrue(harness.processManager.writtenStdinLines[0].contains("Inspect workspace and reply apple"))
        assertTrue(vm.uiState.value.isTurnStreaming)
        assertTrue(harness.fgController.serviceState.value is ForegroundServiceState.StreamingTurn)

        // Emit Turn 1 stream-json events (thinking + tool + response + result)
        harness.processManager.emitStdout(
            """{"event":"init","conversation_id":"conv-100","init":{"cwd":"/ws/demo","tools":["run_command"],"permission_mode":"request-review","model":"gemini-4-hydrogen-high"}}""",
        )
        harness.processManager.emitStdout(
            """{"event":"step_update","step_update":{"conversation_id":"conv-100","step_index":0,"state":"DONE","step_type":"user_input"}}""",
        )
        harness.processManager.emitStdout(
            """{"event":"step_update","step_update":{"conversation_id":"conv-100","step_index":1,"state":"ACTIVE","step_type":"thinking","text_delta":"Checking files..."}}""",
        )
        harness.processManager.emitStdout(
            """{"event":"step_update","step_update":{"conversation_id":"conv-100","step_index":1,"state":"DONE","step_type":"thinking","text_delta":" done","duration_seconds":0.25}}""",
        )
        harness.processManager.emitStdout(
            """{"event":"step_update","step_update":{"conversation_id":"conv-100","step_index":2,"state":"ACTIVE","step_type":"tool","tool_name":"run_command","tool_info":{"name":"run_command","parameters":{"CommandLine":"ls"}}}}""",
        )
        harness.processManager.emitStdout(
            """{"event":"step_update","step_update":{"conversation_id":"conv-100","step_index":2,"state":"DONE","step_type":"tool","tool_name":"run_command","duration_seconds":0.07,"tool_info":{"name":"run_command","parameters":{"CommandLine":"ls"},"output":"README.md\n"}}}""",
        )
        harness.processManager.emitStdout(
            """{"event":"step_update","step_update":{"conversation_id":"conv-100","step_index":3,"state":"ACTIVE","step_type":"agent_response","text_delta":"app"}}""",
        )
        harness.processManager.emitStdout(
            """{"event":"step_update","step_update":{"conversation_id":"conv-100","step_index":3,"state":"DONE","step_type":"agent_response","text_delta":"le","duration_seconds":1.1}}""",
        )
        harness.processManager.emitStdout(
            """{"event":"result","result":{"conversation_id":"conv-100","status":"SUCCESS","response":"apple","duration_seconds":1.42,"num_turns":1,"usage":{"input_tokens":30384,"output_tokens":4,"thinking_tokens":128,"cache_read_tokens":0,"total_tokens":30388}}}""",
        )
        advanceUntilIdle()

        val afterTurn1 = vm.uiState.value
        assertFalse(afterTurn1.isTurnStreaming)
        assertEquals("conv-100", afterTurn1.conversationId)
        assertEquals(ForegroundServiceState.ActiveIdle, harness.fgController.serviceState.value)
        assertEquals(1, afterTurn1.turnHistory.size)
        assertEquals(30_388L, afterTurn1.cumulativeUsage.totalTokens)
        assertEquals(0.0, afterTurn1.cumulativeUsage.cacheHitRate, 1e-9)

        val thinkingItem = afterTurn1.messages.filterIsInstance<ChatMessageItem.ThinkingStep>().single()
        assertEquals("Checking files... done", thinkingItem.content)
        assertFalse(thinkingItem.isStreaming)

        val toolItem = afterTurn1.messages.filterIsInstance<ChatMessageItem.ToolStep>().single()
        assertEquals("run_command", toolItem.toolName)
        assertEquals(StepState.DONE, toolItem.state)
        assertEquals("README.md\n", toolItem.output)

        val agentItem = afterTurn1.messages.filterIsInstance<ChatMessageItem.AgentMessage>().single()
        assertEquals("apple", agentItem.content)
        assertFalse(agentItem.isStreaming)

        // Turn 2: prompt cache hit kicks in (30214 cached out of 30492 total prompt)
        vm.sendMessage("Repeat apple")
        advanceUntilIdle()
        harness.processManager.emitStdout(
            """{"event":"step_update","step_update":{"conversation_id":"conv-100","step_index":4,"state":"DONE","step_type":"agent_response","text_delta":"apple"}}""",
        )
        harness.processManager.emitStdout(
            """{"event":"result","result":{"conversation_id":"conv-100","status":"SUCCESS","response":"apple","duration_seconds":0.89,"num_turns":2,"usage":{"input_tokens":30662,"output_tokens":8,"thinking_tokens":128,"cache_read_tokens":30214,"total_tokens":30670}}}""",
        )
        advanceUntilIdle()

        val afterTurn2 = vm.uiState.value
        assertEquals(2, afterTurn2.turnHistory.size)
        val turn2 = afterTurn2.latestTurnMetrics!!
        assertEquals(2, turn2.turnNumber)
        assertEquals(278L, turn2.turnDelta.inputTokens)
        assertEquals(30_214L, turn2.turnDelta.cacheReadTokens)
        assertEquals(4L, turn2.turnDelta.outputTokens)
        assertEquals("99.1%", AgyFormatters.formatCacheHitRatePercent(turn2.turnCacheHitRate))
        assertEquals("49.6%", AgyFormatters.formatCacheHitRatePercent(afterTurn2.cumulativeUsage.cacheHitRate))

        // Token sheet toggle & new conversation reset
        vm.openTokenDetailsSheet()
        assertTrue(vm.uiState.value.isTokenSheetVisible)
        vm.dismissTokenDetailsSheet()
        assertFalse(vm.uiState.value.isTokenSheetVisible)

        vm.startNewConversation()
        advanceUntilIdle()
        assertNull(vm.uiState.value.conversationId)
        assertTrue(vm.uiState.value.messages.isEmpty())
        assertTrue(vm.uiState.value.turnHistory.isEmpty())
        assertEquals(0L, vm.uiState.value.cumulativeUsage.totalTokens)
        harness.vmScope.cancel()
    }

    @Test
    fun `handles Google PKCE login transitions API key entry and credential clearing`() = runTest {
        val harness = createHarness(this)
        val vm = harness.viewModel
        advanceUntilIdle()

        assertEquals(AuthState.Unauthenticated, vm.uiState.value.authState)

        // Start PKCE flow
        vm.startPkceLogin()
        advanceUntilIdle()

        val awaiting = vm.uiState.value.authState as AuthState.AwaitingBrowserCallback
        assertEquals("https://accounts.google.com/o/oauth2/v2/auth?code_challenge=xyz", awaiting.authUrl)
        assertEquals(awaiting.authUrl, vm.uiState.value.pendingBrowserAuthUrl)

        vm.consumePendingBrowserAuthUrl()
        assertNull(vm.uiState.value.pendingBrowserAuthUrl)

        // Blank code validation
        vm.submitPkceAuthorizationCode()
        assertNotNull(vm.uiState.value.authErrorMessage)

        // Submit valid code
        vm.onPkceCodeInputChange("http://localhost:8080/callback?code=auth-code-42")
        vm.submitPkceAuthorizationCode()
        advanceUntilIdle()

        val pkceAuthed = vm.uiState.value.authState as AuthState.Authenticated
        assertEquals(AuthMethod.OAUTH_PKCE, pkceAuthed.method)
        assertEquals("", vm.uiState.value.pkceCodeInput)

        // Clear credentials
        vm.clearCredentials()
        advanceUntilIdle()
        assertEquals(AuthState.Unauthenticated, vm.uiState.value.authState)

        // Save API key
        vm.saveGeminiApiKey("  AIzaUserKey999  ")
        advanceUntilIdle()
        val keyAuthed = vm.uiState.value.authState as AuthState.Authenticated
        assertEquals(AuthMethod.GEMINI_API_KEY, keyAuthed.method)
        assertEquals(listOf("AIzaUserKey999"), harness.authManager.savedKeysHistory)
        harness.vmScope.cancel()
    }

    @Test
    fun `processes permission gate queue with fail-closed denial and once approval`() = runTest {
        val harness = createHarness(this)
        val vm = harness.viewModel
        advanceUntilIdle()

        val req1 = PermissionRequest(
            requestId = "req-1",
            operationType = HighRiskOperationType.FILE_DELETE,
            riskLevel = RiskLevel.CRITICAL,
            title = "删除重要配置",
            summary = "删除项目配置文件",
            targetResource = "/ws/demo/settings.json",
            commandPreview = "rm -f /ws/demo/settings.json",
            sourceTool = "delete_file",
            requestedAtEpochMs = 1_000L,
        )
        val req2 = PermissionRequest(
            requestId = "req-2",
            operationType = HighRiskOperationType.SHELL_EXEC,
            riskLevel = RiskLevel.HIGH,
            title = "执行测试脚本",
            summary = "在沙箱目录执行 ./gradlew test",
            targetResource = "/ws/demo",
            commandPreview = "./gradlew test",
            sourceTool = "run_command",
            requestedAtEpochMs = 1_100L,
        )
        harness.permissionGate.enqueue(req1)
        harness.permissionGate.enqueue(req2)
        advanceUntilIdle()

        assertEquals(req1, vm.uiState.value.pendingPermissionRequest)
        assertEquals(2, vm.uiState.value.pendingPermissionCount)

        // Deny req1 (default safe decision)
        vm.denyPermission(req1.requestId)
        advanceUntilIdle()

        assertEquals(req2, vm.uiState.value.pendingPermissionRequest)
        assertEquals(1, vm.uiState.value.pendingPermissionCount)
        assertFalse(harness.permissionGate.submittedDecisions[0].approved)
        assertEquals(PermissionDecisionScope.DENY_ONCE, harness.permissionGate.submittedDecisions[0].scope)

        // Approve req2 once
        vm.approvePermissionOnce(req2.requestId)
        advanceUntilIdle()

        assertNull(vm.uiState.value.pendingPermissionRequest)
        assertEquals(0, vm.uiState.value.pendingPermissionCount)
        assertTrue(harness.permissionGate.submittedDecisions[1].approved)
        assertEquals(PermissionDecisionScope.ALLOW_ONCE, harness.permissionGate.submittedDecisions[1].scope)
        assertEquals(2, vm.uiState.value.permissionAuditTrail.size)
        harness.vmScope.cancel()
    }

    @Test
    fun `browses workspace sandbox creates entries previews files and blocks traversal`() = runTest {
        val harness = createHarness(this)
        val vm = harness.viewModel
        advanceUntilIdle()

        val wsRoot = harness.workspaceRoot
        File(wsRoot, "README.md").writeText("# agy-mobile\nhello world")
        File(wsRoot, "src").mkdirs()
        File(wsRoot, "src/Main.kt").writeText("fun main() = println(\"hi\")")

        vm.refreshWorkspaceEntries()
        advanceUntilIdle()

        val rootEntries = vm.uiState.value.workspaceEntries
        assertEquals(listOf("src", "README.md"), rootEntries.map { it.name })
        assertTrue(rootEntries[0].isDirectory)
        assertFalse(rootEntries[1].isDirectory)

        // Preview file
        vm.previewFile("README.md")
        advanceUntilIdle()
        assertEquals("# agy-mobile\nhello world", vm.uiState.value.selectedFilePreview?.content)
        vm.dismissFilePreview()
        assertNull(vm.uiState.value.selectedFilePreview)

        // Navigate into subdir and create a new file
        vm.openDirectory("src")
        advanceUntilIdle()
        assertEquals("src", vm.uiState.value.currentRelativeDir)
        assertEquals(listOf("Main.kt"), vm.uiState.value.workspaceEntries.map { it.name })

        vm.createWorkspaceEntry("Notes.txt", isDirectory = false, initialContent = "sandbox ok")
        advanceUntilIdle()
        assertTrue(File(wsRoot, "src/Notes.txt").exists())

        // Reject path traversal
        vm.openDirectory("../../etc")
        advanceUntilIdle()
        assertNotNull(vm.uiState.value.workspaceError)

        vm.createWorkspaceEntry("../escape.txt", isDirectory = false)
        advanceUntilIdle()
        assertNotNull(vm.uiState.value.workspaceError)

        // Navigate up back to root
        vm.navigateDirectoryUp()
        advanceUntilIdle()
        assertEquals("", vm.uiState.value.currentRelativeDir)
        harness.vmScope.cancel()
    }

    @Test
    fun `keeps Phase 2 MCP extensions safely off by default and blocks invalid proxy urls`() = runTest {
        val harness = createHarness(this)
        val vm = harness.viewModel
        advanceUntilIdle()

        assertEquals(McpServerStatus.READY_STUB, vm.uiState.value.sshMcpStatus)
        assertEquals(McpServerStatus.READY_STUB, vm.uiState.value.deviceMcpStatus)
        assertFalse(vm.uiState.value.sshOptInEnabled)
        assertFalse(vm.uiState.value.deviceOptInEnabled)

        vm.toggleSshMcp(true)
        vm.toggleDeviceMcp(true)
        advanceUntilIdle()
        assertFalse(vm.uiState.value.sshOptInEnabled)
        assertFalse(vm.uiState.value.deviceOptInEnabled)
        assertNotNull(vm.uiState.value.extensionNotice)

        vm.updateProxyConfig(ProxyConfig(enabled = true, httpProxy = "not-a-proxy"))
        assertNotNull(vm.uiState.value.proxyValidationError)
        assertFalse(vm.uiState.value.proxyConfig.enabled)
        harness.vmScope.cancel()
    }

    @Test
    fun `interrupts active turn refreshes models handles process failure and manages session rules`() = runTest {
        val harness = createHarness(this)
        val vm = harness.viewModel
        advanceUntilIdle()

        // Binary status resolved
        assertEquals(true, vm.uiState.value.binaryAvailable)
        assertEquals("/data/app/lib/arm64/libagy.so", vm.uiState.value.binaryPath)

        // Refresh models via runOneShot
        vm.refreshModels()
        advanceUntilIdle()
        assertEquals(listOf("gemini-4-hydrogen-high", "gemini-2.5-pro"), vm.uiState.value.availableModels)

        // Start turn then interrupt
        vm.sendMessage("Long task")
        advanceUntilIdle()
        assertTrue(vm.uiState.value.isTurnStreaming)

        vm.interruptCurrentTurn()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.isTurnStreaming)
        assertEquals(1, harness.processManager.interruptCalled)
        assertEquals(ForegroundServiceState.ActiveIdle, harness.fgController.serviceState.value)

        // Session permission approval & rule clearing
        val sshReq = PermissionRequest(
            requestId = "req-ssh",
            operationType = HighRiskOperationType.REMOTE_SSH,
            riskLevel = RiskLevel.HIGH,
            title = "SSH 命令",
            summary = "在远端编译项目",
            targetResource = "prod-build:/srv/app",
            sourceTool = "ssh_exec",
            requestedAtEpochMs = 2_000L,
        )
        harness.permissionGate.enqueue(sshReq)
        advanceUntilIdle()
        vm.approvePermissionForSession(sshReq.requestId)
        advanceUntilIdle()
        assertEquals(1, vm.uiState.value.sessionPermissionRules.size)

        vm.clearSessionPermissionRules()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.sessionPermissionRules.isEmpty())

        // Process failure emits system notice and stops foreground service
        harness.processManager.emitFailure("libagy.so exited unexpectedly")
        advanceUntilIdle()
        assertEquals(ForegroundServiceState.Stopped, harness.fgController.serviceState.value)
        assertTrue(vm.uiState.value.messages.any { it is ChatMessageItem.SystemNotice && it.isError })
        harness.vmScope.cancel()
    }

    @Test
    fun `constructs ViewModel cleanly through factory with Main dispatcher`() {
        val mainDispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        val store = ViewModelStore()
        try {
            val wsRoot = tempFolder.newFolder("factory-ws")
            val homeDir = tempFolder.newFolder("factory-home")
            val tmpDir = tempFolder.newFolder("factory-tmp")
            val factory = AgyMainViewModel.factory(
                processManager = FakeAgyProcessManager(),
                authManager = FakeAuthManager(),
                workspaceSandbox = FakeWorkspaceSandbox(wsRoot, homeDir, tmpDir),
                permissionGate = FakePermissionGate(),
            )
            val vm = factory.create(AgyMainViewModel::class.java)
            store.put("agy-vm", vm)
            vm.selectTab(AgyNavTab.SETTINGS)
            assertEquals(AgyNavTab.SETTINGS, vm.uiState.value.selectedTab)
            assertEquals(AgyUiState.DEFAULT_MODEL, vm.uiState.value.selectedModel)
        } finally {
            store.clear()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `switches deletes conversations and selects workspace permission levels`() = runTest {
        val harness = createHarness(this)
        val vm = harness.viewModel
        advanceUntilIdle()

        assertEquals(
            WorkspacePermissionLevel.SANDBOX_STANDARD_READ_WRITE,
            vm.uiState.value.selectedWorkspacePermission,
        )

        vm.selectWorkspacePermissionLevel(WorkspacePermissionLevel.SANDBOX_READ_ONLY)
        assertEquals(
            WorkspacePermissionLevel.SANDBOX_READ_ONLY,
            vm.uiState.value.selectedWorkspacePermission,
        )

        vm.selectWorkspacePermissionLevel(WorkspacePermissionLevel.EXTERNAL_DIRECTORY_SAF)
        assertEquals(
            WorkspacePermissionLevel.EXTERNAL_DIRECTORY_SAF,
            vm.uiState.value.selectedWorkspacePermission,
        )

        // Conversation select/delete with local state
        vm.selectConversation("conv-drawer-1")
        assertEquals(AgyNavTab.CHAT, vm.uiState.value.selectedTab)
        assertEquals("conv-drawer-1", vm.uiState.value.conversationId)

        vm.deleteConversation("conv-drawer-1")
        assertNotNull(vm.uiState.value.bannerMessage)

        // Terminal sandbox toggle
        assertTrue(vm.uiState.value.terminalSandboxEnabled)
        vm.setTerminalSandboxEnabled(false)
        assertFalse(vm.uiState.value.terminalSandboxEnabled)
        harness.vmScope.cancel()
    }

    @Test
    fun `installs toggles and uninstalls plugins and fires external directory callback`() = runTest {
        val externalRequested = mutableListOf<Boolean>()
        val harness = createHarness(
            this,
            onRequestExternalDirectory = { externalRequested += true },
        )
        val vm = harness.viewModel
        advanceUntilIdle()

        val initialCount = vm.uiState.value.installedPlugins.size
        assertTrue(initialCount >= 2)

        // Install a plugin via spec
        vm.onPluginInstallSpecChange("my-plugin@corp.market")
        vm.installPlugin()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.installedPlugins.any { it.id == "my-plugin" })
        assertEquals("", vm.uiState.value.pluginInstallSpecInput)

        // Toggle a built-in plugin off then on
        vm.setPluginEnabled("workspace", false)
        assertEquals(false, vm.uiState.value.installedPlugins.first { it.id == "workspace" }.enabled)
        vm.setPluginEnabled("workspace", true)
        assertEquals(true, vm.uiState.value.installedPlugins.first { it.id == "workspace" }.enabled)

        // Uninstall
        vm.uninstallPlugin("my-plugin")
        assertTrue(vm.uiState.value.installedPlugins.none { it.id == "my-plugin" })

        // External directory callback flows through
        vm.requestExternalDirectory()
        advanceUntilIdle()
        assertEquals(1, externalRequested.size)

        // Invalid install spec rejected without crash
        vm.onPluginInstallSpecChange("  ")
        vm.installPlugin()
        assertNotNull(vm.uiState.value.extensionNotice)
        harness.vmScope.cancel()
    }

    @Test
    fun `startNewConversation from SETTINGS or WORKSPACE switches back to CHAT and creates session`() = runTest {
        val harness = createHarness(this)
        val vm = harness.viewModel
        advanceUntilIdle()

        vm.selectTab(AgyNavTab.SETTINGS)
        assertEquals(AgyNavTab.SETTINGS, vm.uiState.value.selectedTab)

        vm.startNewConversation()
        advanceUntilIdle()

        assertEquals(AgyNavTab.CHAT, vm.uiState.value.selectedTab)
        assertNotNull(vm.uiState.value.activeConversationId)
        assertEquals(1, vm.uiState.value.conversations.size)

        vm.selectTab(AgyNavTab.WORKSPACE)
        assertEquals(AgyNavTab.WORKSPACE, vm.uiState.value.selectedTab)

        vm.startNewConversation()
        advanceUntilIdle()

        assertEquals(AgyNavTab.CHAT, vm.uiState.value.selectedTab)
        // Reuses the existing empty conversation instead of creating a duplicate empty shell.
        assertEquals(1, vm.uiState.value.conversations.size)
        harness.vmScope.cancel()
    }

    @Test
    fun `multi-conversation switch delete and file persistence restore across restarts`() = runTest {
        val storeFile = File(tempFolder.root, "agy-conversations.json")
        val store = FileConversationStore(storeFile)
        val harness = createHarness(this, conversationStore = store)
        val vm = harness.viewModel
        advanceUntilIdle()

        vm.startNewConversation()
        advanceUntilIdle()
        val firstId = requireNotNull(vm.uiState.value.activeConversationId)
        vm.sendMessage("第一条会话消息")
        advanceUntilIdle()
        harness.processManager.emitStdout(
            """{"event":"result","result":{"conversation_id":"remote-1","status":"SUCCESS","response":"回复一","duration_seconds":0.5,"num_turns":1,"usage":{"input_tokens":10,"output_tokens":5,"thinking_tokens":0,"cache_read_tokens":0,"total_tokens":15}}}""",
        )
        advanceUntilIdle()

        vm.startNewConversation()
        advanceUntilIdle()
        val secondId = requireNotNull(vm.uiState.value.activeConversationId)
        vm.sendMessage("第二条会话消息")
        advanceUntilIdle()
        harness.processManager.emitStdout(
            """{"event":"result","result":{"conversation_id":"remote-2","status":"SUCCESS","response":"回复二","duration_seconds":0.4,"num_turns":1,"usage":{"input_tokens":10,"output_tokens":5,"thinking_tokens":0,"cache_read_tokens":0,"total_tokens":15}}}""",
        )
        advanceUntilIdle()

        // Switch back to first conversation from SETTINGS tab
        vm.selectTab(AgyNavTab.SETTINGS)
        vm.selectConversation(firstId)
        advanceUntilIdle()
        assertEquals(AgyNavTab.CHAT, vm.uiState.value.selectedTab)
        assertEquals(firstId, vm.uiState.value.activeConversationId)
        assertTrue(vm.uiState.value.messages.any { it is ChatMessageItem.User && it.text == "第一条会话消息" })
        assertTrue(vm.uiState.value.messages.any { it is ChatMessageItem.AgentMessage && it.content == "回复一" })

        // Verify JSON file persisted and a fresh ViewModel restores conversations & messages
        assertTrue(storeFile.exists())
        val restored = store.loadAll()
        assertEquals(2, restored.size)

        // Delete active conversation and verify fallback
        vm.deleteConversation(firstId)
        advanceUntilIdle()
        assertEquals(1, vm.uiState.value.conversations.size)
        assertEquals(secondId, vm.uiState.value.activeConversationId)
        assertTrue(vm.uiState.value.messages.any { it is ChatMessageItem.User && it.text == "第二条会话消息" })

        harness.vmScope.cancel()
    }

    @Test
    fun `sendMessage error releases isTurnStreaming and appends error card with safe appDataDir`() = runTest {
        val harness = createHarness(this)
        val vm = harness.viewModel
        advanceUntilIdle()

        harness.processManager.failStartWith = IllegalStateException("未登录或代理连接失败")
        vm.sendMessage("你好")
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isTurnStreaming)
        val errorCard = vm.uiState.value.messages.filterIsInstance<ChatMessageItem.SystemNotice>()
            .lastOrNull { it.isError }
        assertNotNull(errorCard)
        assertTrue(errorCard!!.detail.contains("未登录或代理连接失败"))

        val attemptedConfig = requireNotNull(harness.processManager.lastStartedConfig)
        assertEquals("antigravity-cli", attemptedConfig.appDataDir)
        harness.vmScope.cancel()
    }

    @Test
    fun `selectConversation restores cumulativeUsage cacheHitRate and turnHistory across switches and restarts`() = runTest {
        val storeFile = File(tempFolder.root, "agy-conversations-usage.json")
        val store = FileConversationStore(storeFile)
        val harness = createHarness(this, conversationStore = store)
        val vm = harness.viewModel
        advanceUntilIdle()

        // Conversation 1 with two turns and prompt cache hits
        vm.startNewConversation()
        advanceUntilIdle()
        val conv1Id = requireNotNull(vm.uiState.value.activeConversationId)

        vm.sendMessage("第一轮问题")
        advanceUntilIdle()
        harness.processManager.emitStdout(
            """{"event":"step_update","step_update":{"conversation_id":"remote-u1","step_index":1,"state":"DONE","step_type":"agent_response","text_delta":"第一轮回答"}}""",
        )
        harness.processManager.emitStdout(
            """{"event":"result","result":{"conversation_id":"remote-u1","status":"SUCCESS","response":"第一轮回答","duration_seconds":1.0,"num_turns":1,"usage":{"input_tokens":30000,"output_tokens":100,"thinking_tokens":50,"cache_read_tokens":0,"total_tokens":30100}}}""",
        )
        advanceUntilIdle()

        vm.sendMessage("第二轮问题")
        advanceUntilIdle()
        harness.processManager.emitStdout(
            """{"event":"step_update","step_update":{"conversation_id":"remote-u1","step_index":2,"state":"DONE","step_type":"agent_response","text_delta":"第二轮回答"}}""",
        )
        harness.processManager.emitStdout(
            """{"event":"result","result":{"conversation_id":"remote-u1","status":"SUCCESS","response":"第二轮回答","duration_seconds":0.8,"num_turns":2,"usage":{"input_tokens":30500,"output_tokens":200,"thinking_tokens":80,"cache_read_tokens":29500,"total_tokens":30700}}}""",
        )
        advanceUntilIdle()

        assertEquals(30_700L, vm.uiState.value.cumulativeUsage.totalTokens)
        assertEquals(29_500L, vm.uiState.value.cumulativeUsage.cacheReadTokens)
        assertEquals(2, vm.uiState.value.turnHistory.size)

        // Start Conversation 2 with smaller usage
        vm.startNewConversation()
        advanceUntilIdle()
        val conv2Id = requireNotNull(vm.uiState.value.activeConversationId)
        vm.sendMessage("会话二问题")
        advanceUntilIdle()
        harness.processManager.emitStdout(
            """{"event":"result","result":{"conversation_id":"remote-u2","status":"SUCCESS","response":"会话二回答","duration_seconds":0.3,"num_turns":1,"usage":{"input_tokens":1000,"output_tokens":50,"thinking_tokens":0,"cache_read_tokens":0,"total_tokens":1050}}}""",
        )
        advanceUntilIdle()
        assertEquals(1_050L, vm.uiState.value.cumulativeUsage.totalTokens)

        // Switch back to Conversation 1 -> cumulativeUsage & turnHistory must NOT reset to zero
        vm.selectConversation(conv1Id)
        advanceUntilIdle()
        assertEquals(conv1Id, vm.uiState.value.activeConversationId)
        assertEquals(30_700L, vm.uiState.value.cumulativeUsage.totalTokens)
        assertEquals(30_500L, vm.uiState.value.cumulativeUsage.inputTokens)
        assertEquals(29_500L, vm.uiState.value.cumulativeUsage.cacheReadTokens)
        assertEquals(29_500.0 / 60_000.0, vm.uiState.value.cumulativeUsage.cacheHitRate, 1e-9)
        assertEquals(2, vm.uiState.value.turnHistory.size)
        assertEquals(2, vm.uiState.value.latestTurnMetrics?.turnNumber)

        // Simulate restart with fresh ViewModel backed by the same FileConversationStore
        val restartedHarness = createHarness(this, conversationStore = store)
        val restartedVm = restartedHarness.viewModel
        advanceUntilIdle()

        // Switch to conv1 on restarted ViewModel -> persisted usage restored
        restartedVm.selectConversation(conv1Id)
        advanceUntilIdle()
        assertEquals(30_700L, restartedVm.uiState.value.cumulativeUsage.totalTokens)
        assertEquals(29_500L, restartedVm.uiState.value.cumulativeUsage.cacheReadTokens)
        assertEquals(2, restartedVm.uiState.value.turnHistory.size)

        // Switch to conv2 on restarted ViewModel -> conv2 usage restored
        restartedVm.selectConversation(conv2Id)
        advanceUntilIdle()
        assertEquals(1_050L, restartedVm.uiState.value.cumulativeUsage.totalTokens)
        assertEquals(1, restartedVm.uiState.value.turnHistory.size)

        harness.vmScope.cancel()
        restartedHarness.vmScope.cancel()
    }

    @Test
    fun `selectConversation aggregates stepUsage from messages when stored turnHistory is absent`() = runTest {
        val legacyConv = StoredConversation(
            id = "legacy-conv-1",
            remoteConversationId = "remote-legacy-1",
            title = "历史会话",
            lastMessageAtEpochMs = 1_700_000_000_000L,
            messages = listOf(
                ChatMessageItem.User(
                    id = "u-1",
                    turnNumber = 1,
                    text = "你好",
                    timestampEpochMs = 1_700_000_000_000L,
                ),
                ChatMessageItem.AgentMessage(
                    id = "a-1",
                    turnNumber = 1,
                    stepIndex = 1,
                    content = "你好！",
                    isStreaming = false,
                    stepUsage = TokenUsage(
                        inputTokens = 1_000L,
                        outputTokens = 100L,
                        thinkingTokens = 20L,
                        cacheReadTokens = 0L,
                        totalTokens = 1_100L,
                    ),
                    timestampEpochMs = 1_700_000_000_100L,
                ),
                ChatMessageItem.User(
                    id = "u-2",
                    turnNumber = 2,
                    text = "继续",
                    timestampEpochMs = 1_700_000_000_200L,
                ),
                ChatMessageItem.AgentMessage(
                    id = "a-2",
                    turnNumber = 2,
                    stepIndex = 2,
                    content = "好的",
                    isStreaming = false,
                    stepUsage = TokenUsage(
                        inputTokens = 200L,
                        outputTokens = 50L,
                        thinkingTokens = 10L,
                        cacheReadTokens = 800L,
                        totalTokens = 250L,
                    ),
                    timestampEpochMs = 1_700_000_000_300L,
                ),
            ),
        )
        val store = InMemoryConversationStore(listOf(legacyConv))
        val harness = createHarness(this, conversationStore = store)
        val vm = harness.viewModel
        advanceUntilIdle()

        // Restored on initial load from message stepUsage
        assertEquals(1_350L, vm.uiState.value.cumulativeUsage.totalTokens)
        assertEquals(800L, vm.uiState.value.cumulativeUsage.cacheReadTokens)
        assertEquals(800.0 / 2_000.0, vm.uiState.value.cumulativeUsage.cacheHitRate, 1e-9)
        assertEquals(2, vm.uiState.value.turnHistory.size)

        // Start a new conversation (resets to 0), then switch back to legacyConv
        vm.startNewConversation()
        advanceUntilIdle()
        assertEquals(0L, vm.uiState.value.cumulativeUsage.totalTokens)

        vm.selectConversation("legacy-conv-1")
        advanceUntilIdle()
        assertEquals(1_350L, vm.uiState.value.cumulativeUsage.totalTokens)
        assertEquals(800L, vm.uiState.value.cumulativeUsage.cacheReadTokens)
        assertEquals(2, vm.uiState.value.turnHistory.size)
        assertEquals(2, vm.uiState.value.latestTurnMetrics?.turnNumber)

        harness.vmScope.cancel()
    }

    @Test
    fun `ConversationStore deduplicates duplicate legacy message IDs on load without colliding keys`() = runTest {
        val storeFile = File(tempFolder.root, "corrupt-duplicate-ids.json")
        storeFile.writeText(
            """
            [
              {
                "id": "conv-legacy-dup",
                "title": "旧版重复ID会话",
                "lastMessageAtEpochMs": 1700000000500,
                "messages": [
                  {"id": "user-1", "kind": "user", "turnNumber": 1, "timestampEpochMs": 1700000000000, "text": "第一次发送"},
                  {"id": "agent-1-1", "kind": "agent", "turnNumber": 1, "stepIndex": 1, "timestampEpochMs": 1700000000100, "content": "第一次回复"},
                  {"id": "user-1", "kind": "user", "turnNumber": 2, "timestampEpochMs": 1700000000200, "text": "重启后重复ID发送"},
                  {"id": "user-1", "kind": "user", "turnNumber": 3, "timestampEpochMs": 1700000000300, "text": "再次重复ID发送"}
                ]
              }
            ]
            """.trimIndent(),
        )
        val store = FileConversationStore(storeFile)
        val loaded = store.loadAll()
        assertEquals(1, loaded.size)
        val loadedIds = loaded.first().messages.map { it.id }
        assertEquals(4, loadedIds.size)
        assertEquals(4, loadedIds.toSet().size)
        assertEquals("user-1", loadedIds[0])
        assertTrue(loadedIds[2].startsWith("user-1-dup-"))
        assertTrue(loadedIds[3].startsWith("user-1-dup-"))

        val harness = createHarness(this, conversationStore = store)
        val vm = harness.viewModel
        advanceUntilIdle()

        val uiIds = vm.uiState.value.messages.map { it.id }
        assertEquals(4, uiIds.size)
        assertEquals(4, uiIds.toSet().size)
        assertEquals(
            listOf("第一次发送", "重启后重复ID发送", "再次重复ID发送"),
            vm.uiState.value.messages.filterIsInstance<ChatMessageItem.User>().map { it.text },
        )
        harness.vmScope.cancel()
    }

    @Test
    fun `sending messages across ViewModel restarts always produces unique UUID message IDs`() = runTest {
        val storeFile = File(tempFolder.root, "restart-unique-ids.json")
        val store = FileConversationStore(storeFile)

        val harness1 = createHarness(this, conversationStore = store)
        val vm1 = harness1.viewModel
        advanceUntilIdle()
        vm1.sendMessage("重启前第一条")
        advanceUntilIdle()
        harness1.processManager.emitStdout(
            """{"event":"result","result":{"conversation_id":"remote-r1","status":"SUCCESS","response":"收到1","duration_seconds":0.2,"num_turns":1,"usage":{"input_tokens":10,"output_tokens":5,"thinking_tokens":0,"cache_read_tokens":0,"total_tokens":15}}}""",
        )
        advanceUntilIdle()
        harness1.vmScope.cancel()

        // Fresh ViewModel simulating process restart reading persisted conversation
        val harness2 = createHarness(this, conversationStore = store)
        val vm2 = harness2.viewModel
        advanceUntilIdle()
        vm2.sendMessage("重启后第二条")
        advanceUntilIdle()
        harness2.processManager.emitStdout(
            """{"event":"result","result":{"conversation_id":"remote-r1","status":"SUCCESS","response":"收到2","duration_seconds":0.2,"num_turns":2,"usage":{"input_tokens":20,"output_tokens":10,"thinking_tokens":0,"cache_read_tokens":0,"total_tokens":30}}}""",
        )
        advanceUntilIdle()

        val allMessages = vm2.uiState.value.messages
        val allIds = allMessages.map { it.id }
        assertEquals(allIds.size, allIds.toSet().size)

        val userMessages = allMessages.filterIsInstance<ChatMessageItem.User>()
        assertEquals(2, userMessages.size)
        assertTrue(userMessages[0].id != userMessages[1].id)
        assertTrue(userMessages[0].id.startsWith("user-"))
        assertTrue(userMessages[1].id.startsWith("user-"))
        assertFalse(userMessages[0].id == "user-1")
        assertFalse(userMessages[1].id == "user-1")

        // Persisted file also holds unique IDs
        val persistedIds = store.loadAll().first().messages.map { it.id }
        assertEquals(persistedIds.size, persistedIds.toSet().size)
        harness2.vmScope.cancel()
    }

    @Test
    fun `selectEffort rewrites suffixed model slug and persists without conflicting cli args`() = runTest {
        val settingsStore = InMemoryAgySettingsStore(
            initial = AgyDesktopSettings(
                selectedModel = "gemini-4-hydrogen-medium",
                reasoningEffort = ReasoningEffort.MEDIUM,
            ),
        )
        val harness = createHarness(this, settingsStore = settingsStore)
        val vm = harness.viewModel
        advanceUntilIdle()

        assertEquals("gemini-4-hydrogen-medium", vm.uiState.value.selectedModel)
        assertEquals(ReasoningEffort.MEDIUM, vm.uiState.value.selectedEffort)

        // Switching effort on suffixed model rewrites the suffix and persists both
        vm.selectEffort(ReasoningEffort.LOW)
        assertEquals("gemini-4-hydrogen-low", vm.uiState.value.selectedModel)
        assertEquals(ReasoningEffort.LOW, vm.uiState.value.selectedEffort)
        assertTrue("gemini-4-hydrogen-low" in vm.uiState.value.availableModels)
        assertEquals("gemini-4-hydrogen-low", settingsStore.load().selectedModel)
        assertEquals(ReasoningEffort.LOW, settingsStore.load().reasoningEffort)

        // Sending a message passes the suffixed model without conflicting --effort flag
        vm.sendMessage("测试低推理强度")
        advanceUntilIdle()
        val launchedArgs = requireNotNull(harness.processManager.lastStartedConfig).toCliArgs()
        assertTrue(launchedArgs.containsAll(listOf("--model", "gemini-4-hydrogen-low")))
        assertFalse(launchedArgs.contains("--effort"))

        // Switching to HIGH reuses existing gemini-4-hydrogen-high entry
        vm.selectEffort(ReasoningEffort.HIGH)
        assertEquals("gemini-4-hydrogen-high", vm.uiState.value.selectedModel)
        assertEquals(ReasoningEffort.HIGH, vm.uiState.value.selectedEffort)
        assertEquals("gemini-4-hydrogen-high", settingsStore.load().selectedModel)

        // Switching effort on an unsuffixed model leaves model unchanged and updates effort only
        vm.selectModel("gemini-2.5-pro")
        vm.selectEffort(ReasoningEffort.XHIGH)
        assertEquals("gemini-2.5-pro", vm.uiState.value.selectedModel)
        assertEquals(ReasoningEffort.XHIGH, vm.uiState.value.selectedEffort)
        assertEquals("gemini-2.5-pro", settingsStore.load().selectedModel)
        assertEquals(ReasoningEffort.XHIGH, settingsStore.load().reasoningEffort)

        harness.vmScope.cancel()
    }

    private fun createHarness(
        testScope: TestScope,
        onRequestExternalDirectory: (() -> Unit)? = null,
        conversationStore: ConversationStore? = null,
        settingsStore: AgySettingsStore? = null,
        projectRepository: ProjectRepository? = null,
        engineRuntimeController: EngineRuntimeController? = null,
    ): TestHarness {
        val dispatcher = StandardTestDispatcher(testScope.testScheduler)
        val vmScope = CoroutineScope(
            SupervisorJob() + dispatcher + CoroutineExceptionHandler { _, err ->
                throw err
            },
        )
        val harnessRoot = tempFolder.newFolder()
        val wsRoot = File(harnessRoot, "workspace").apply { mkdirs() }
        val homeDir = File(harnessRoot, "agy-home").apply { mkdirs() }
        val tmpDir = File(harnessRoot, "agy-tmp").apply { mkdirs() }

        val processManager = FakeAgyProcessManager()
        val authManager = FakeAuthManager()
        val workspaceSandbox = FakeWorkspaceSandbox(wsRoot, homeDir, tmpDir)
        val permissionGate = FakePermissionGate()
        val fgController = FakeForegroundServiceController()
        val binaryLocator = object : AgyBinaryLocator {
            override fun resolveBinaryPath(): Result<String> =
                Result.success("/data/app/lib/arm64/libagy.so")
        }

        val vm = AgyMainViewModel(
            processManager = processManager,
            authManager = authManager,
            workspaceSandbox = workspaceSandbox,
            permissionGate = permissionGate,
            binaryLocator = binaryLocator,
            foregroundServiceController = fgController,
            settingsStore = settingsStore,
            conversationStore = conversationStore,
            ioDispatcher = dispatcher,
            clock = { 1_700_000_000_000L },
            externalScope = vmScope,
            onRequestExternalDirectory = onRequestExternalDirectory,
            projectRepository = projectRepository,
            engineRuntimeController = engineRuntimeController,
        )
        return TestHarness(
            viewModel = vm,
            vmScope = vmScope,
            processManager = processManager,
            authManager = authManager,
            workspaceSandbox = workspaceSandbox,
            permissionGate = permissionGate,
            fgController = fgController,
            workspaceRoot = wsRoot,
        )
    }

    @Test
    fun `drawer pin rename search edit-resend and permission preset flow`() = runTest {
        val store = InMemoryConversationStore(
            initial = listOf(
                StoredConversation(
                    id = "c1",
                    title = "Kotlin 重构",
                    lastMessageAtEpochMs = 1_000L,
                    messages = listOf(ChatMessageItem.User("u1", 1, "帮我重构代码", 1_000L)),
                ),
                StoredConversation(
                    id = "c2",
                    title = "Compose 主题升级",
                    lastMessageAtEpochMs = 2_000L,
                    messages = listOf(ChatMessageItem.User("u2", 1, "升级配色", 2_000L)),
                ),
            ),
        )
        val harness = createHarness(this, conversationStore = store)
        val vm = harness.viewModel
        advanceUntilIdle()

        vm.togglePinConversation("c1")
        assertEquals("c1", vm.uiState.value.conversations.first().id)
        assertTrue(vm.uiState.value.conversations.first().isPinned)

        vm.renameConversation("c2", "Stitch 视觉规范")
        assertEquals("Stitch 视觉规范", vm.uiState.value.conversations.first { it.id == "c2" }.title)

        vm.onConversationSearchQueryChange("Stitch")
        assertEquals("Stitch", vm.uiState.value.conversationSearchQuery)

        vm.editAndResendUserMessage("请重新分析性能瓶颈")
        assertEquals("请重新分析性能瓶颈", vm.uiState.value.composerInput)

        vm.selectPermissionPreset(AgentPermissionPreset.PLAN)
        assertEquals(AgentPermissionPreset.PLAN, vm.uiState.value.selectedPermissionPreset)
        assertEquals(com.agymobile.contract.AgyPermissionMode.STRICT, vm.uiState.value.selectedPermissionMode)
    }

    @Test
    fun `marketplace install toggle and github url install update state`() = runTest {
        val harness = createHarness(this)
        val vm = harness.viewModel
        advanceUntilIdle()

        val target = vm.uiState.value.marketPlugins.first { it.id == "context7-docs" }
        vm.installMarketPlugin(target)
        val installed = vm.uiState.value.marketPlugins.first { it.id == target.id }
        assertTrue(installed.isInstalled)
        assertTrue(installed.enabled)

        vm.setMarketPluginEnabled(target.id, false)
        assertFalse(vm.uiState.value.marketPlugins.first { it.id == target.id }.enabled)

        vm.installPluginFromGitHubUrl("https://github.com/azwosile/my-skill-pack")
        assertTrue(vm.uiState.value.installedPlugins.any { it.id == "my-skill-pack" })
    }

    @Test
    fun `drawer 4-entry navigation and secondary subpage back stack work cleanly`() = runTest {
        val harness = createHarness(this)
        val vm = harness.viewModel
        advanceUntilIdle()

        assertEquals(AgyNavTab.CHAT, vm.uiState.value.selectedTab)
        assertFalse(vm.navigateBackFromSubpage())

        // Switch through 4 drawer entries
        vm.selectTab(AgyNavTab.WORKSPACE)
        assertEquals(AgyNavTab.WORKSPACE, vm.uiState.value.selectedTab)

        vm.selectTab(AgyNavTab.EXTENSIONS)
        assertEquals(AgyNavTab.EXTENSIONS, vm.uiState.value.selectedTab)

        vm.selectTab(AgyNavTab.CONNECTIONS)
        assertEquals(AgyNavTab.CONNECTIONS, vm.uiState.value.selectedTab)
        assertEquals(ConnectionsSubpage.OVERVIEW, vm.uiState.value.connectionsSubpage)

        // Open SSH host manager subpage & pop back
        vm.openConnectionsSubpage(ConnectionsSubpage.SSH_HOSTS)
        assertEquals(ConnectionsSubpage.SSH_HOSTS, vm.uiState.value.connectionsSubpage)
        assertTrue(vm.navigateBackFromSubpage())
        assertEquals(ConnectionsSubpage.OVERVIEW, vm.uiState.value.connectionsSubpage)
        assertFalse(vm.navigateBackFromSubpage())

        // Open Settings grouped subpage & pop back
        vm.openSettingsSubpage(SettingsSubpage.ACCOUNT_AND_PROXY)
        assertEquals(AgyNavTab.SETTINGS, vm.uiState.value.selectedTab)
        assertEquals(SettingsSubpage.ACCOUNT_AND_PROXY, vm.uiState.value.settingsSubpage)
        assertTrue(vm.navigateBackFromSubpage())
        assertEquals(SettingsSubpage.OVERVIEW, vm.uiState.value.settingsSubpage)

        // Switching tab resets subpage to OVERVIEW
        vm.openSettingsSubpage(SettingsSubpage.DATA_AND_DIAGNOSTICS)
        vm.selectTab(AgyNavTab.CHAT)
        assertEquals(SettingsSubpage.OVERVIEW, vm.uiState.value.settingsSubpage)
    }

    @Test
    fun `execution environment quick switch toggles between local sandbox and ssh host`() = runTest {
        val harness = createHarness(this)
        val vm = harness.viewModel
        advanceUntilIdle()

        assertNull(vm.uiState.value.activeSshHostId)
        assertNull(vm.uiState.value.activeSshHost)

        vm.saveSshHost(
            UiSshHostProfile(
                id = "node-jp",
                name = "jp-ai-node",
                host = "100.64.0.12",
                port = 22,
                username = "ubuntu",
            ),
        )

        vm.openExecutionEnvSheet()
        assertTrue(vm.uiState.value.isExecutionEnvSheetVisible)

        vm.selectActiveSshHost("node-jp")
        assertFalse(vm.uiState.value.isExecutionEnvSheetVisible)
        assertEquals("node-jp", vm.uiState.value.activeSshHostId)
        assertEquals("jp-ai-node", vm.uiState.value.activeSshHost?.name)

        vm.selectActiveSshHost(null)
        assertNull(vm.uiState.value.activeSshHostId)
        assertNull(vm.uiState.value.activeSshHost)
    }

    @Test
    fun `ssh host crud active fallback and connection test update state`() = runTest {
        val harness = createHarness(this)
        val vm = harness.viewModel
        advanceUntilIdle()

        // Create
        vm.saveSshHost(
            UiSshHostProfile(
                id = "host-1",
                name = "jp-ai-node",
                host = "100.64.1.8",
                port = 2222,
                username = "dev",
                authType = UiSshAuthType.PRIVATE_KEY,
                allowedRemoteDirs = listOf("/home/dev/work", "/srv/repos"),
            ),
        )
        assertEquals(1, vm.uiState.value.sshHosts.size)
        assertEquals(2222, vm.uiState.value.sshHosts.first().port)

        // Update
        vm.saveSshHost(
            vm.uiState.value.sshHosts.first().copy(name = "jp-gpu-node", port = 22),
        )
        assertEquals(1, vm.uiState.value.sshHosts.size)
        assertEquals("jp-gpu-node", vm.uiState.value.sshHosts.first().name)
        assertEquals(22, vm.uiState.value.sshHosts.first().port)

        // Test connection (local fallback succeeds and pins fingerprint)
        vm.testSshHost("host-1")
        val tested = vm.uiState.value.sshHosts.first()
        assertNotNull(tested.lastTestResult)
        assertTrue(tested.lastTestResult!!.success)
        assertNotNull(tested.lastTestResult!!.latencyMs)
        assertNotNull(tested.pinnedFingerprint)

        // Set active then delete -> automatically falls back to local sandbox
        vm.selectActiveSshHost("host-1")
        assertEquals("host-1", vm.uiState.value.activeSshHostId)
        vm.deleteSshHost("host-1")
        assertTrue(vm.uiState.value.sshHosts.isEmpty())
        assertNull(vm.uiState.value.activeSshHostId)
    }

    @Test
    fun `settings grouped subpages and dark theme override update state`() = runTest {
        val harness = createHarness(this)
        val vm = harness.viewModel
        advanceUntilIdle()

        assertNull(vm.uiState.value.darkThemeOverride)
        vm.openSettingsSubpage(SettingsSubpage.APPEARANCE_AND_INSTRUCTIONS)
        assertEquals(SettingsSubpage.APPEARANCE_AND_INSTRUCTIONS, vm.uiState.value.settingsSubpage)

        vm.setDarkThemeOverride(true)
        assertEquals(true, vm.uiState.value.darkThemeOverride)
        vm.setDarkThemeOverride(false)
        assertEquals(false, vm.uiState.value.darkThemeOverride)
        vm.setDarkThemeOverride(null)
        assertNull(vm.uiState.value.darkThemeOverride)
    }

    @Test
    fun `leaving empty new conversation auto-removes it and preserves existing conversations`() = runTest {
        val store = InMemoryConversationStore(
            initial = listOf(
                StoredConversation(
                    id = "c1",
                    title = "已有会话",
                    lastMessageAtEpochMs = 3_000L,
                    messages = listOf(ChatMessageItem.User("u1", 1, "你好", 3_000L)),
                ),
            ),
        )
        val harness = createHarness(this, conversationStore = store)
        val vm = harness.viewModel
        advanceUntilIdle()

        // Create a fresh empty conversation -> 2 conversations total
        vm.startNewConversation()
        advanceUntilIdle()
        val emptyId = vm.uiState.value.activeConversationId!!
        assertTrue(emptyId != "c1")
        assertEquals(2, vm.uiState.value.conversations.size)

        // Switch back to c1 without sending any message -> empty conversation is auto-removed
        vm.selectConversation("c1")
        advanceUntilIdle()
        assertEquals("c1", vm.uiState.value.activeConversationId)
        assertEquals(1, vm.uiState.value.conversations.size)
        assertFalse(vm.uiState.value.conversations.any { it.id == emptyId })
        assertEquals(listOf("c1"), store.loadAll().map { it.id })
    }

    @Test
    fun `starting new conversation while already in an empty conversation reuses it without duplicating`() = runTest {
        val store = InMemoryConversationStore(
            initial = listOf(
                StoredConversation(
                    id = "c1",
                    title = "已有会话",
                    lastMessageAtEpochMs = 3_000L,
                    messages = listOf(ChatMessageItem.User("u1", 1, "你好", 3_000L)),
                ),
            ),
        )
        val harness = createHarness(this, conversationStore = store)
        val vm = harness.viewModel
        advanceUntilIdle()

        vm.startNewConversation()
        advanceUntilIdle()
        val firstEmptyId = vm.uiState.value.activeConversationId!!
        assertEquals(2, vm.uiState.value.conversations.size)

        // Clicking "+ 新建对话" again while still in the empty conversation reuses it
        vm.startNewConversation()
        advanceUntilIdle()
        assertEquals(firstEmptyId, vm.uiState.value.activeConversationId)
        assertEquals(2, vm.uiState.value.conversations.size)
        assertEquals(2, store.loadAll().size)
    }

    @Test
    fun `archive and unarchive conversation persists and auto-switches away when active`() = runTest {
        val store = InMemoryConversationStore(
            initial = listOf(
                StoredConversation(
                    id = "c1",
                    title = "会话一",
                    lastMessageAtEpochMs = 3_000L,
                    messages = listOf(ChatMessageItem.User("u1", 1, "一", 3_000L)),
                ),
                StoredConversation(
                    id = "c2",
                    title = "会话二",
                    lastMessageAtEpochMs = 2_000L,
                    messages = listOf(ChatMessageItem.User("u2", 1, "二", 2_000L)),
                ),
            ),
        )
        val harness = createHarness(this, conversationStore = store)
        val vm = harness.viewModel
        advanceUntilIdle()

        // Archive an inactive conversation -> stays on c1, c2 moves to archived set.
        vm.toggleArchiveConversation("c2")
        advanceUntilIdle()
        assertTrue(vm.uiState.value.archivedConversationIds.contains("c2"))
        assertEquals("c1", vm.uiState.value.activeConversationId)
        assertTrue(store.loadAll().first { it.id == "c2" }.isArchived)

        // Unarchive c2 so it can serve as a fallback target.
        vm.toggleArchiveConversation("c2")
        advanceUntilIdle()
        assertFalse(vm.uiState.value.archivedConversationIds.contains("c2"))

        // Archive the ACTIVE conversation -> auto-switch to the other unarchived conversation.
        vm.toggleArchiveConversation("c1")
        advanceUntilIdle()
        assertTrue(vm.uiState.value.archivedConversationIds.contains("c1"))
        assertEquals("c2", vm.uiState.value.activeConversationId)

        // Unarchive -> removed from archived set but conversation remains intact.
        vm.toggleArchiveConversation("c1")
        advanceUntilIdle()
        assertFalse(vm.uiState.value.archivedConversationIds.contains("c1"))
        assertFalse(store.loadAll().first { it.id == "c1" }.isArchived)
        harness.vmScope.cancel()
    }

    @Test
    fun `duplicate conversation deep-copies without key collision and switches to copy`() = runTest {
        val store = InMemoryConversationStore(
            initial = listOf(
                StoredConversation(
                    id = "src-1",
                    title = "原始会话",
                    lastMessageAtEpochMs = 1_000L,
                    messages = listOf(
                        ChatMessageItem.User("orig-user-1", 1, "你好", 1_000L),
                        ChatMessageItem.AgentMessage("orig-agent-1", 1, 1, "你好！", false, null, null, 1_100L),
                    ),
                ),
            ),
        )
        val harness = createHarness(this, conversationStore = store)
        val vm = harness.viewModel
        advanceUntilIdle()

        vm.duplicateConversation("src-1")
        advanceUntilIdle()

        val all = store.loadAll()
        assertEquals(2, all.size)
        val copy = all.first { it.id != "src-1" }
        assertEquals("原始会话 (副本)", copy.title)
        assertTrue(copy.messages.isNotEmpty())
        assertTrue(
            "Copied message IDs must not collide with source IDs",
            copy.messages.none { copied -> all.first { it.id == "src-1" }.messages.any { it.id == copied.id } },
        )
        assertEquals(copy.id, vm.uiState.value.activeConversationId)
        harness.vmScope.cancel()
    }

    @Test
    fun `project create collapse delete persists through repository`() = runTest {
        val storageFile = File(tempFolder.root, "agy-projects-test.json")
        val repo = FileProjectRepository(storageFile, tempFolder.root.resolve("ws").absolutePath)
        val harness = createHarness(this, projectRepository = repo)
        val vm = harness.viewModel
        advanceUntilIdle()

        // Defaults seeded into state on init.
        assertEquals(2, vm.uiState.value.projects.size)

        vm.createProject("移动研发", isCloudRemote = false)
        advanceUntilIdle()
        val created = vm.uiState.value.projects.first { it.name == "移动研发" }
        assertTrue(created.id.startsWith("proj-"))

        vm.toggleProjectCollapsed(created.id)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.projects.first { it.id == created.id }.isCollapsed)

        // A fresh ViewModel backed by the same repo restores persisted project collapse.
        val harness2 = createHarness(this, projectRepository = FileProjectRepository(storageFile, tempFolder.root.resolve("ws").absolutePath))
        val vm2 = harness2.viewModel
        advanceUntilIdle()
        assertTrue(vm2.uiState.value.projects.first { it.id == created.id }.isCollapsed)

        vm2.deleteProject(created.id)
        advanceUntilIdle()
        assertTrue(vm2.uiState.value.projects.none { it.id == created.id })

        harness.vmScope.cancel()
        harness2.vmScope.cancel()
    }

    @Test
    fun `engine restart terminal command and remote control toggle call through to controller`() = runTest {
        val engine = FakeEngineRuntimeController()
        val harness = createHarness(this, engineRuntimeController = engine)
        val vm = harness.viewModel
        advanceUntilIdle()

        assertEquals(EngineRuntimeStatus.STOPPED, vm.uiState.value.engineRuntimeStatus)
        assertEquals(emptyList<EngineTerminalLine>(), vm.uiState.value.engineTerminalLines)

        vm.restartEngine()
        advanceUntilIdle()
        assertTrue(engine.restartCalled)

        vm.sendEngineTerminalCommand("agy --version")
        advanceUntilIdle()
        assertEquals(listOf("agy --version"), engine.commands)

        vm.toggleRemoteControl("Pixel-9")
        advanceUntilIdle()
        assertTrue(engine.remoteControlRunning)
        assertEquals(RemoteControlState(true, "Pixel-9", "运行中 (Pixel-9)"), vm.uiState.value.remoteControlState)

        vm.toggleRemoteControl("Pixel-9")
        advanceUntilIdle()
        assertFalse(engine.remoteControlRunning)

        vm.clearEngineTerminalLogs()
        assertTrue(engine.cleared)
        harness.vmScope.cancel()
    }

    @Test
    fun `selecting cloud remote project flips execution environment to cloud linux`() = runTest {
        val harness = createHarness(this)
        val vm = harness.viewModel
        advanceUntilIdle()

        vm.setExecutionEnvironment(com.agymobile.contract.ExecutionEnvironment.CLOUD_REMOTE_AGENT)
        assertEquals(
            com.agymobile.contract.ExecutionEnvironment.CLOUD_REMOTE_AGENT,
            vm.uiState.value.executionEnvironment,
        )
        vm.setExecutionEnvironment(com.agymobile.contract.ExecutionEnvironment.LOCAL_SANDBOX)
        assertEquals(
            com.agymobile.contract.ExecutionEnvironment.LOCAL_SANDBOX,
            vm.uiState.value.executionEnvironment,
        )
        harness.vmScope.cancel()
    }

    private data class TestHarness(
        val viewModel: AgyMainViewModel,
        val vmScope: CoroutineScope,
        val processManager: FakeAgyProcessManager,
        val authManager: FakeAuthManager,
        val workspaceSandbox: FakeWorkspaceSandbox,
        val permissionGate: FakePermissionGate,
        val fgController: FakeForegroundServiceController,
        val workspaceRoot: File,
    )

    private class FakeAgyProcessManager : AgyProcessManager {
        private val _state = MutableStateFlow<AgyProcessState>(AgyProcessState.Idle)
        private val _stdout = MutableSharedFlow<String>(extraBufferCapacity = 64)
        private val _stderr = MutableSharedFlow<String>(extraBufferCapacity = 32)

        override val state: StateFlow<AgyProcessState> = _state.asStateFlow()
        override val stdoutLines: Flow<String> = _stdout.asSharedFlow()
        override val stderrLines: Flow<String> = _stderr.asSharedFlow()

        var lastStartedConfig: AgyProcessConfig? = null
        var failStartWith: Throwable? = null
        val writtenStdinLines = mutableListOf<String>()
        var interruptCalled = 0

        suspend fun emitStdout(line: String) {
            _stdout.emit(line)
        }

        fun emitFailure(message: String) {
            _state.value = AgyProcessState.Failed(message)
        }

        override suspend fun startSession(config: AgyProcessConfig): Result<Unit> {
            lastStartedConfig = config
            failStartWith?.let { err ->
                return Result.failure(err)
            }
            _state.value = AgyProcessState.Running(
                pid = 4242L,
                conversationId = config.conversationId,
                startedAtEpochMs = 1_700_000_000_000L,
            )
            return Result.success(Unit)
        }

        override suspend fun writeStdinLine(ndjsonLine: String): Result<Unit> {
            writtenStdinLines += ndjsonLine
            return Result.success(Unit)
        }

        override suspend fun closeStdinAndWait(timeoutMs: Long): Result<Int> {
            _state.value = AgyProcessState.Exited(0)
            return Result.success(0)
        }

        override suspend fun interruptTurn(): Result<Unit> {
            interruptCalled += 1
            return Result.success(Unit)
        }

        override suspend fun terminate(): Result<Unit> {
            _state.value = AgyProcessState.Exited(0, "terminated")
            return Result.success(Unit)
        }

        override suspend fun runOneShot(config: AgyProcessConfig, args: List<String>): Result<String> =
            Result.success("gemini-4-hydrogen-high\ngemini-2.5-pro\n")
    }

    private class FakeAuthManager : AuthManager {
        private val _authState = MutableStateFlow<AuthState>(AuthState.Unauthenticated)
        override val authState: StateFlow<AuthState> = _authState.asStateFlow()

        val savedKeysHistory = mutableListOf<String>()
        private var currentEnvKey: String? = null

        override suspend fun refreshStatus(): AuthState = _authState.value

        override suspend fun startPkceLogin(): Result<String> {
            val url = "https://accounts.google.com/o/oauth2/v2/auth?code_challenge=xyz"
            _authState.value = AuthState.AwaitingBrowserCallback(
                authUrl = url,
                instructions = "Complete login in browser and paste callback URL",
                startedAtEpochMs = 1_700_000_000_000L,
            )
            return Result.success(url)
        }

        override suspend fun submitPkceAuthorizationCode(codeOrRedirectUri: String): Result<AuthState> {
            val authed = AuthState.Authenticated(
                method = AuthMethod.OAUTH_PKCE,
                accountHint = "dev@example.com",
                authenticatedAtEpochMs = 1_700_000_001_000L,
            )
            _authState.value = authed
            return Result.success(authed)
        }

        override suspend fun cancelPkceLogin() {
            _authState.value = AuthState.Unauthenticated
        }

        override suspend fun saveApiKey(apiKey: CharArray): Result<AuthState> {
            val captured = String(apiKey)
            savedKeysHistory += captured
            currentEnvKey = captured
            apiKey.fill('\u0000')
            val authed = AuthState.Authenticated(
                method = AuthMethod.GEMINI_API_KEY,
                accountHint = "AIza***",
                authenticatedAtEpochMs = 1_700_000_002_000L,
            )
            _authState.value = authed
            return Result.success(authed)
        }

        override suspend fun clearCredentials(): Result<Unit> {
            currentEnvKey = null
            _authState.value = AuthState.Unauthenticated
            return Result.success(Unit)
        }

        override suspend fun resolveLaunchEnv(): Map<String, String> =
            currentEnvKey?.let { mapOf("GEMINI_API_KEY" to it) } ?: emptyMap()
    }

    private class FakeWorkspaceSandbox(
        wsRoot: File,
        private val homeDir: File,
        private val tmpDir: File,
    ) : WorkspaceSandbox {
        private val defaultProfile = WorkspaceProfile(
            id = "ws-default",
            displayName = "demo",
            rootPath = wsRoot.canonicalPath,
            createdAtEpochMs = 1_000L,
            lastOpenedAtEpochMs = 1_000L,
        )
        private val _active = MutableStateFlow<WorkspaceProfile?>(defaultProfile)
        private val _all = MutableStateFlow(listOf(defaultProfile))

        override val activeWorkspace: StateFlow<WorkspaceProfile?> = _active.asStateFlow()
        override val workspaces: StateFlow<List<WorkspaceProfile>> = _all.asStateFlow()

        override fun isolationPaths(): IsolationPaths = IsolationPaths(
            homeDir = homeDir.canonicalPath,
            tmpDir = tmpDir.canonicalPath,
            geminiDir = File(homeDir, ".gemini").canonicalPath,
            appDataDir = "antigravity-cli",
            logsDir = File(homeDir, "logs").canonicalPath,
        )

        override suspend fun createOrSelectWorkspace(displayName: String, rootPath: String): Result<WorkspaceProfile> {
            val profile = WorkspaceProfile(
                id = "ws-${displayName.lowercase()}",
                displayName = displayName,
                rootPath = File(rootPath).canonicalPath,
                createdAtEpochMs = 2_000L,
                lastOpenedAtEpochMs = 2_000L,
            )
            _active.value = profile
            _all.value = (_all.value + profile).distinctBy { it.id }
            return Result.success(profile)
        }

        override fun validatePath(candidatePath: String, workspaceRoot: String): PathValidationResult {
            val rootCanonical = File(workspaceRoot).canonicalFile
            val targetCanonical = File(candidatePath).canonicalFile
            val rootStr = rootCanonical.path
            val targetStr = targetCanonical.path
            val inside = targetStr == rootStr || targetStr.startsWith(rootStr + File.separator)
            return if (!inside) {
                PathValidationResult.Denied(candidatePath, PathViolationReason.PATH_TRAVERSAL_DETECTED)
            } else {
                val rel = if (targetStr == rootStr) "" else targetStr.removePrefix(rootStr + File.separator).replace('\\', '/')
                PathValidationResult.Allowed(canonicalPath = targetStr, relativePath = rel)
            }
        }

        override fun validateCommandCwd(candidateCwd: String, workspaceRoot: String): PathValidationResult =
            validatePath(candidateCwd, workspaceRoot)

        override fun buildIsolatedEnvironment(baseEnv: Map<String, String>): Map<String, String> =
            baseEnv + mapOf(
                "HOME" to homeDir.canonicalPath,
                "TMPDIR" to tmpDir.canonicalPath,
            )
    }

    private class FakePermissionGate : PermissionGate {
        private val _pending = MutableStateFlow<List<PermissionRequest>>(emptyList())
        private val _rules = MutableStateFlow<List<SessionPermissionRule>>(emptyList())
        private val _audit = MutableStateFlow<List<PermissionAuditRecord>>(emptyList())

        override val pendingRequests: StateFlow<List<PermissionRequest>> = _pending.asStateFlow()
        override val sessionRules: StateFlow<List<SessionPermissionRule>> = _rules.asStateFlow()
        override val auditTrail: StateFlow<List<PermissionAuditRecord>> = _audit.asStateFlow()

        val submittedDecisions = mutableListOf<PermissionDecision>()

        fun enqueue(request: PermissionRequest) {
            _pending.value = _pending.value + request
        }

        override fun evaluatePolicy(operationType: HighRiskOperationType, targetResource: String): PermissionPolicyEvaluation =
            PermissionPolicyEvaluation.REQUIRE_USER_PROMPT

        override suspend fun requestApproval(request: PermissionRequest): PermissionDecision =
            PermissionDecision(request.requestId, approved = false, PermissionDecisionScope.DENY_ONCE, 0L)

        override suspend fun submitDecision(decision: PermissionDecision) {
            submittedDecisions += decision
            val matched = _pending.value.firstOrNull { it.requestId == decision.requestId }
            _pending.value = _pending.value.filterNot { it.requestId == decision.requestId }
            if (matched != null) {
                _audit.value = _audit.value + PermissionAuditRecord(matched, decision)
                if (decision.scope == PermissionDecisionScope.ALLOW_FOR_SESSION ||
                    decision.scope == PermissionDecisionScope.DENY_FOR_SESSION
                ) {
                    _rules.value = _rules.value + SessionPermissionRule(
                        operationType = matched.operationType,
                        targetPattern = matched.targetResource,
                        allow = decision.approved,
                        createdAtEpochMs = decision.decidedAtEpochMs,
                    )
                }
            }
        }

        override suspend fun clearSessionRules() {
            _rules.value = emptyList()
        }
    }

    private class FakeForegroundServiceController : AgyForegroundServiceController {
        private val _serviceState = MutableStateFlow<ForegroundServiceState>(ForegroundServiceState.Stopped)
        override val serviceState: StateFlow<ForegroundServiceState> = _serviceState.asStateFlow()

        override fun syncState(state: ForegroundServiceState) {
            _serviceState.value = state
        }

        override fun stopService() {
            _serviceState.value = ForegroundServiceState.Stopped
        }
    }

    private class FakeEngineRuntimeController : EngineRuntimeController {
        private val _status = MutableStateFlow(EngineRuntimeStatus.STOPPED)
        private val _terminalLines = MutableStateFlow<List<EngineTerminalLine>>(emptyList())
        private val _remoteControl = MutableStateFlow(RemoteControlState())

        override val statusFlow: StateFlow<EngineRuntimeStatus> = _status.asStateFlow()
        override val terminalLinesFlow: StateFlow<List<EngineTerminalLine>> = _terminalLines.asStateFlow()
        override val remoteControlFlow: StateFlow<RemoteControlState> = _remoteControl.asStateFlow()

        var restartCalled = false
        val commands = mutableListOf<String>()
        var remoteControlRunning = false
        var cleared = false

        override suspend fun restartEngine(): Result<String> {
            restartCalled = true
            _status.value = EngineRuntimeStatus.READY
            return Result.success("ready")
        }

        override suspend fun runTerminalCommand(command: String): Result<String> {
            commands += command
            _terminalLines.value = _terminalLines.value + EngineTerminalLine(
                id = "line-${commands.size}",
                timestampMs = 1_700_000_000_000L,
                text = command,
            )
            return Result.success("")
        }

        override suspend fun startRemoteControl(deviceName: String): Result<RemoteControlState> {
            remoteControlRunning = true
            val state = RemoteControlState(true, deviceName, "运行中 ($deviceName)")
            _remoteControl.value = state
            return Result.success(state)
        }

        override suspend fun stopRemoteControl(): Result<RemoteControlState> {
            remoteControlRunning = false
            val state = RemoteControlState()
            _remoteControl.value = state
            return Result.success(state)
        }

        override suspend fun refreshRemoteControlStatus(): RemoteControlState = _remoteControl.value

        override fun appendLog(line: String, isError: Boolean) {
            _terminalLines.value = _terminalLines.value + EngineTerminalLine(
                id = "log-${_terminalLines.value.size}",
                timestampMs = 1_700_000_000_000L,
                text = line,
                isError = isError,
            )
        }

        override fun clearTerminalLogs() {
            cleared = true
            _terminalLines.value = emptyList()
        }
    }
}
