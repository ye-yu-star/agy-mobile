package com.agymobile.ui.state

import com.agymobile.contract.AgyBinaryLocator
import com.agymobile.contract.AgyProcessConfig
import com.agymobile.contract.AgyProcessManager
import com.agymobile.contract.AgyProcessState
import com.agymobile.contract.AuthManager
import com.agymobile.contract.AuthMethod
import com.agymobile.contract.AuthState
import com.agymobile.contract.HighRiskOperationType
import com.agymobile.contract.IsolationPaths
import com.agymobile.contract.PathValidationResult
import com.agymobile.contract.PermissionAuditRecord
import com.agymobile.contract.PermissionDecision
import com.agymobile.contract.PermissionDecisionScope
import com.agymobile.contract.PermissionGate
import com.agymobile.contract.PermissionPolicyEvaluation
import com.agymobile.contract.PermissionRequest
import com.agymobile.contract.SessionPermissionRule
import com.agymobile.contract.TokenUsage
import com.agymobile.contract.TurnUsageMetrics
import com.agymobile.contract.WorkspaceProfile
import com.agymobile.contract.WorkspaceSandbox
import com.agymobile.runtime.AgyAccountQuotaRepository
import com.agymobile.runtime.QuotaCommandExecutor
import com.agymobile.runtime.QuotaCommandOutput
import com.agymobile.runtime.TokenAnalyticsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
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
class S25QuotaAndAnalyticsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `authenticated startup refreshes dual-pool quota enforces 15s turn debounce and builds analytics snapshot`() = runTest {
        val root = tempFolder.newFolder("s25-vm")
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val sandbox = StubWorkspaceSandbox(root)
        val authManager = MutableStubAuthManager(
            AuthState.Authenticated(
                method = AuthMethod.OAUTH_PKCE,
                accountHint = "dev@example.com",
                authenticatedAtEpochMs = 1_796_572_000_000L,
            ),
        )
        val processManager = FakeStreamProcessManager()

        var clockMs = 1_796_572_800_000L
        var usageExecCount = 0
        var gemini5hFraction = 0.50

        val quotaRepo = AgyAccountQuotaRepository(
            binaryLocator = object : AgyBinaryLocator {
                override fun resolveBinaryPath(): Result<String> = Result.success("/data/app/arm64/libagy.so")
            },
            isolationPathsProvider = { sandbox.isolationPaths() },
            cacheFile = File(root, AgyAccountQuotaRepository.DEFAULT_CACHE_FILE_NAME),
            commandExecutor = QuotaCommandExecutor {
                usageExecCount += 1
                val json = """
                    {
                      "status": "SUCCESS",
                      "command": {
                        "name": "usage",
                        "data": {
                          "groups": [
                            {
                              "name": "Gemini Models",
                              "buckets": [
                                {"id":"gemini-weekly","window":"weekly","remaining_fraction":0.37,"reset_time":"2026-12-13T02:58:00Z"},
                                {"id":"gemini-5h","window":"5h","remaining_fraction":$gemini5hFraction,"reset_time":"2026-12-06T20:44:46Z"}
                              ]
                            },
                            {
                              "name": "Claude and GPT models",
                              "buckets": [
                                {"id":"3p-weekly","window":"weekly","remaining_fraction":0.42,"reset_time":"2026-12-11T03:18:01Z"},
                                {"id":"3p-5h","window":"5h","remaining_fraction":1,"reset_time":"1970-01-01T00:00:00Z"}
                              ]
                            }
                          ]
                        }
                      }
                    }
                """.trimIndent()
                Result.success(QuotaCommandOutput(exitCode = 0, stdout = json))
            },
            clock = { clockMs },
            ioDispatcher = dispatcher,
        )

        val storedUsage = TokenUsage(
            inputTokens = 12_000L,
            outputTokens = 3_000L,
            thinkingTokens = 500L,
            cacheReadTokens = 48_000L,
            totalTokens = 15_000L,
        )
        val conversationStore = InMemoryConversationStore(
            listOf(
                StoredConversation(
                    id = "conv-existing",
                    title = "Analyze repo",
                    lastMessageAtEpochMs = clockMs,
                    modelSlug = "gemini-4-hydrogen-high",
                    cumulativeUsage = storedUsage,
                    turnHistory = listOf(
                        TurnUsageMetrics(turnNumber = 1, turnDelta = storedUsage, cumulative = storedUsage),
                    ),
                    messages = listOf(
                        ChatMessageItem.User("u1", 1, "Analyze", clockMs),
                    ),
                ),
            ),
        )

        val vm = AgyMainViewModel(
            processManager = processManager,
            authManager = authManager,
            workspaceSandbox = sandbox,
            permissionGate = StubPermissionGate(),
            conversationStore = conversationStore,
            ioDispatcher = dispatcher,
            clock = { clockMs },
            externalScope = CoroutineScope(backgroundScope.coroutineContext + dispatcher),
            accountQuotaRepository = quotaRepo,
            tokenAnalyticsRepository = TokenAnalyticsRepository(clock = { clockMs }),
        )
        advanceUntilIdle()

        // 1. Authenticated startup automatically triggered quota refresh once
        assertEquals(1, usageExecCount)
        val initialQuota = vm.uiState.value.accountQuota
        assertNotNull(initialQuota)
        assertEquals(50, initialQuota!!.geminiGroup?.fiveHourBucket?.remainingPercent)
        assertEquals(37, initialQuota.geminiGroup?.weeklyBucket?.remainingPercent)
        assertEquals(100, initialQuota.claudeGptGroup?.fiveHourBucket?.remainingPercent)
        assertEquals(42, initialQuota.claudeGptGroup?.weeklyBucket?.remainingPercent)

        // 2. Turn completion within 15s debounce window does NOT re-query agy usage
        clockMs += 5_000L
        gemini5hFraction = 0.44
        processManager.emitStdout(
            """{"event":"result","result":{"conversation_id":"conv-r1","status":"SUCCESS","response":"Done","duration_seconds":0.5,"num_turns":1,"usage":{"input_tokens":1000,"output_tokens":200,"thinking_tokens":0,"cache_read_tokens":2000,"total_tokens":1200}}}""",
        )
        advanceUntilIdle()
        assertEquals(1, usageExecCount)

        // 3. Turn completion after >= 15s debounce window DOES refresh quota
        clockMs += AgyMainViewModel.QUOTA_REFRESH_DEBOUNCE_MS + 1_000L
        processManager.emitStdout(
            """{"event":"result","result":{"conversation_id":"conv-r1","status":"SUCCESS","response":"Done 2","duration_seconds":0.4,"num_turns":2,"usage":{"input_tokens":1500,"output_tokens":300,"thinking_tokens":0,"cache_read_tokens":3500,"total_tokens":1800}}}""",
        )
        advanceUntilIdle()
        assertEquals(2, usageExecCount)
        assertEquals(44, vm.uiState.value.accountQuota?.geminiGroup?.fiveHourBucket?.remainingPercent)

        // 4. Manual force refresh bypasses debounce
        gemini5hFraction = 0.41
        vm.refreshAccountQuota(force = true)
        advanceUntilIdle()
        assertEquals(3, usageExecCount)
        assertEquals(41, vm.uiState.value.accountQuota?.geminiGroup?.fiveHourBucket?.remainingPercent)

        // 5. Open native Token Analytics screen aggregates local conversations
        vm.openTokenAnalyticsScreen()
        advanceUntilIdle()
        assertEquals(AgyNavTab.TOKEN_ANALYTICS, vm.uiState.value.selectedTab)
        assertFalse(vm.uiState.value.isTokenSheetVisible)
        val analytics = vm.uiState.value.tokenAnalytics
        assertNotNull(analytics)
        assertTrue(analytics!!.totalTokens >= 15_000L)
        assertTrue(analytics.modelRankings.isNotEmpty())
        assertTrue(analytics.poolRankings.isNotEmpty())
        assertEquals(84, analytics.heatmapDays.size)
    }

    @Test
    fun `legacy ViewModel constructor without S2_5 dependencies remains backward compatible`() = runTest {
        val root = tempFolder.newFolder("s25-legacy")
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val vm = AgyMainViewModel(
            processManager = FakeStreamProcessManager(),
            authManager = MutableStubAuthManager(AuthState.Unauthenticated),
            workspaceSandbox = StubWorkspaceSandbox(root),
            permissionGate = StubPermissionGate(),
            ioDispatcher = dispatcher,
            externalScope = CoroutineScope(backgroundScope.coroutineContext + dispatcher),
        )
        advanceUntilIdle()

        vm.openTokenAnalyticsScreen()
        advanceUntilIdle()
        assertEquals(AgyNavTab.TOKEN_ANALYTICS, vm.uiState.value.selectedTab)
        assertNotNull(vm.uiState.value.tokenAnalytics)
        assertEquals(0L, vm.uiState.value.tokenAnalytics!!.totalTokens)
    }

    private class FakeStreamProcessManager : AgyProcessManager {
        private val _state = MutableStateFlow<AgyProcessState>(AgyProcessState.Idle)
        override val state: StateFlow<AgyProcessState> = _state.asStateFlow()
        private val _stdout = MutableSharedFlow<String>(extraBufferCapacity = 16)
        private val _stderr = MutableSharedFlow<String>(extraBufferCapacity = 8)
        override val stdoutLines: Flow<String> = _stdout.asSharedFlow()
        override val stderrLines: Flow<String> = _stderr.asSharedFlow()

        suspend fun emitStdout(line: String) {
            _stdout.emit(line)
        }

        override suspend fun startSession(config: AgyProcessConfig): Result<Unit> = Result.success(Unit)
        override suspend fun writeStdinLine(ndjsonLine: String): Result<Unit> = Result.success(Unit)
        override suspend fun closeStdinAndWait(timeoutMs: Long): Result<Int> = Result.success(0)
        override suspend fun interruptTurn(): Result<Unit> = Result.success(Unit)
        override suspend fun terminate(): Result<Unit> = Result.success(Unit)
        override suspend fun runOneShot(config: AgyProcessConfig, args: List<String>): Result<String> = Result.success("")
    }

    private class MutableStubAuthManager(initial: AuthState) : AuthManager {
        private val _authState = MutableStateFlow(initial)
        override val authState: StateFlow<AuthState> = _authState.asStateFlow()
        override suspend fun refreshStatus(): AuthState = _authState.value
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
