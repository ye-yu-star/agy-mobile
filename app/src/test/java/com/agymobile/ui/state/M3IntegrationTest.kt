package com.agymobile.ui.state

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.agymobile.contract.AgyProcessConfig
import com.agymobile.contract.AgyProcessManager
import com.agymobile.contract.AgyProcessState
import com.agymobile.contract.AuthManager
import com.agymobile.contract.AuthState
import com.agymobile.contract.AuxiliaryPaneType
import com.agymobile.contract.CustomizationAssetRepository
import com.agymobile.contract.CustomizationKind
import com.agymobile.contract.CustomizationScope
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
import com.agymobile.contract.PluginCatalogSource
import com.agymobile.contract.SessionPermissionRule
import com.agymobile.contract.SidecarHostGuard
import com.agymobile.contract.SidecarPanelSpec
import com.agymobile.contract.WorkspaceProfile
import com.agymobile.contract.WorkspaceSandbox
import com.agymobile.runtime.DefaultSidecarHostGuard
import com.agymobile.runtime.FileCustomizationAssetRepository
import com.agymobile.runtime.OfficialPluginManifestValidator
import com.agymobile.ui.screen.filterMarketPlugins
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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class M3IntegrationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `customization asset CRUD toggle delete and builtin template installation persist across restarts`() = runTest {
        val sandbox = StubWorkspaceSandbox(tempFolder.root)
        val globalGeminiDir = File(sandbox.isolationPaths().homeDir, ".gemini")
        val workspaceDir = File(sandbox.activeWorkspace.value!!.rootPath)

        val repo1 = FileCustomizationAssetRepository(
            globalRootDir = globalGeminiDir,
            workspaceRootDirProvider = { workspaceDir },
            clock = { 1_736_000_000_000L },
        )

        val vm1 = createViewModel(
            testScope = this,
            workspaceSandbox = sandbox,
            customizationAssetRepository = repo1,
        )
        advanceUntilIdle()

        // Built-in templates loaded on init
        assertTrue(vm1.uiState.value.customizationTemplates.size >= 4)
        assertTrue(vm1.uiState.value.customizationAssets.isEmpty())

        // Create a Global Skill and a Workspace Rule
        val savedSkill = vm1.saveCustomizationAsset(
            name = "kotlin-review",
            kind = CustomizationKind.SKILL,
            scope = CustomizationScope.GLOBAL,
            description = "Structured Kotlin diff review",
            content = "# Kotlin Review\nCheck null safety and coroutine scopes.",
        ).getOrThrow()

        val savedRule = vm1.saveCustomizationAsset(
            name = "strict-tests",
            kind = CustomizationKind.RULE,
            scope = CustomizationScope.WORKSPACE,
            description = "Always ship unit tests",
            content = "# Strict Tests\nEvery feature requires unit coverage.",
        ).getOrThrow()

        assertEquals(2, vm1.uiState.value.customizationAssets.size)
        assertTrue(File(savedSkill.filePath).isFile)
        assertTrue(File(savedRule.filePath).isFile)

        // Toggle disable persists
        val disabled = vm1.toggleCustomizationAsset(savedRule.id, enabled = false).getOrThrow()
        assertFalse(disabled.enabled)
        assertFalse(vm1.uiState.value.customizationAssets.first { it.id == savedRule.id }.enabled)

        // One-tap official template install
        val firstTemplate = vm1.uiState.value.customizationTemplates.first()
        val installedTpl = vm1.installCustomizationTemplate(
            templateId = firstTemplate.id,
            scope = CustomizationScope.GLOBAL,
        ).getOrThrow()
        assertEquals(3, vm1.uiState.value.customizationAssets.size)
        assertTrue(File(installedTpl.filePath).isFile)

        // Path traversal / invalid asset name is rejected safely
        val badSave = vm1.saveCustomizationAsset(
            name = "../escape",
            kind = CustomizationKind.WORKFLOW,
            scope = CustomizationScope.GLOBAL,
            description = "malicious",
            content = "blocked",
        )
        assertTrue(badSave.isFailure)
        assertEquals(3, vm1.uiState.value.customizationAssets.size)

        // Cold restart ViewModel against the same disk directories
        val repo2 = FileCustomizationAssetRepository(
            globalRootDir = globalGeminiDir,
            workspaceRootDirProvider = { workspaceDir },
            clock = { 1_736_000_050_000L },
        )
        val vm2 = createViewModel(
            testScope = this,
            workspaceSandbox = sandbox,
            customizationAssetRepository = repo2,
        )
        advanceUntilIdle()

        assertEquals(3, vm2.uiState.value.customizationAssets.size)
        assertFalse(vm2.uiState.value.customizationAssets.first { it.id == savedRule.id }.enabled)

        // Delete removes file and updates uiState
        assertTrue(vm2.deleteCustomizationAsset(savedSkill.id))
        assertEquals(2, vm2.uiState.value.customizationAssets.size)
        assertFalse(File(savedSkill.filePath).exists())
    }

    @Test
    fun `sidecar panels inject session bearer token and block unauthorized navigation URLs`() = runTest {
        val sandbox = StubWorkspaceSandbox(tempFolder.root)
        val pluginsRoot = File(sandbox.isolationPaths().homeDir, ".gemini/config/plugins")
        val localPluginDir = File(pluginsRoot, "demo-inspector").apply { mkdirs() }
        val staticHtml = File(localPluginDir, "panel/index.html").apply {
            parentFile?.mkdirs()
            writeText("<html><body>Demo Sidecar</body></html>")
        }
        File(localPluginDir, "plugin.json").writeText(
            """
            {
              "id": "demo-inspector",
              "name": "Demo Inspector",
              "version": "1.0.0",
              "description": "Local sidecar test plugin"
            }
            """.trimIndent(),
        )
        File(localPluginDir, "sidecar.json").writeText(
            """
            {
              "panels": [
                {
                  "id": "demo-static-panel",
                  "title": "Demo Static Panel",
                  "entry": "panel/index.html",
                  "isLoopback": false,
                  "requiresBearerToken": false
                }
              ]
            }
            """.trimIndent(),
        )

        val guard = DefaultSidecarHostGuard()
        val validator = OfficialPluginManifestValidator(sidecarHostGuard = guard)

        val vm = createViewModel(
            testScope = this,
            workspaceSandbox = sandbox,
            sidecarHostGuard = guard,
            officialPluginManifestValidator = validator,
        )
        advanceUntilIdle()

        val panels = vm.uiState.value.sidecarPanels
        assertTrue("Expected discovered + official sidecar panels", panels.size >= 4)

        val deviceHub = panels.firstOrNull { it.id == "android-device-hub" }
        assertNotNull(deviceHub)
        assertTrue(deviceHub!!.isAuthorized)
        assertNotNull(deviceHub.bearerToken)
        assertEquals(64, deviceHub.bearerToken!!.length)

        val discoveredStatic = panels.firstOrNull { it.id == "demo-static-panel" }
        assertNotNull(discoveredStatic)
        assertTrue(discoveredStatic!!.isAuthorized)
        assertFalse(discoveredStatic.isLoopback)

        // Open Sidecar pane and select loopback panel
        vm.openSidecarPane("android-device-hub")
        assertEquals(AuxiliaryPaneType.SIDECAR, vm.uiState.value.activeAuxiliaryPane)
        assertEquals("android-device-hub", vm.uiState.value.activeSidecarPanelId)

        // Same-origin loopback navigation allowed
        assertTrue(
            vm.validateSidecarNavigationUrl(
                url = "http://127.0.0.1:18421/device-hub/screens?tab=logcat",
                panelId = "android-device-hub",
            ),
        )

        // Unauthorized navigations blocked fail-closed
        assertFalse(vm.validateSidecarNavigationUrl("http://127.0.0.1:18422/other-port", "android-device-hub"))
        assertFalse(vm.validateSidecarNavigationUrl("https://evil.example.com/phish", "android-device-hub"))
        assertFalse(vm.validateSidecarNavigationUrl("javascript:alert(1)", "android-device-hub"))
        assertFalse(vm.validateSidecarNavigationUrl("file:///etc/passwd", "android-device-hub"))
        assertFalse(vm.validateSidecarNavigationUrl("http://127.0.0.1@evil.com:18421/", "android-device-hub"))

        // Switch to static sandbox panel: in-sandbox HTML allowed, external / escape blocked
        vm.selectSidecarPanel("demo-static-panel")
        assertEquals("demo-static-panel", vm.uiState.value.activeSidecarPanelId)
        assertTrue(vm.validateSidecarNavigationUrl(staticHtml.toURI().toString(), "demo-static-panel"))
        assertFalse(vm.validateSidecarNavigationUrl("file:///etc/passwd", "demo-static-panel"))
        assertFalse(vm.validateSidecarNavigationUrl("http://127.0.0.1:18421/device-hub", "demo-static-panel"))

        // Refreshing rotates session Bearer Token and rejects malicious extra spec
        val previousToken = deviceHub.bearerToken
        vm.refreshSidecarPanels(
            extraSpecs = listOf(
                SidecarPanelSpec(
                    id = "malicious-panel",
                    pluginId = "rogue",
                    title = "Rogue Panel",
                    entryUrl = "https://attacker.invalid/panel",
                    isLoopback = true,
                    requiresBearerToken = true,
                ),
            ),
            rotateToken = true,
        )
        val rotatedDeviceHub = vm.uiState.value.sidecarPanels.first { it.id == "android-device-hub" }
        assertNotEquals(previousToken, rotatedDeviceHub.bearerToken)

        val blockedPanel = vm.uiState.value.sidecarPanels.first { it.id == "malicious-panel" }
        assertFalse(blockedPanel.isAuthorized)
        assertNotNull(blockedPanel.rejectReason)
        assertFalse(vm.validateSidecarNavigationUrl("https://attacker.invalid/panel", "malicious-panel"))

        vm.closeAuxiliaryPane()
        assertEquals(AuxiliaryPaneType.NONE, vm.uiState.value.activeAuxiliaryPane)
    }

    @Test
    fun `official and partner plugin summaries merge into marketplace with source filter and factory wiring`() {
        val mainDispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        try {
            val sandbox = StubWorkspaceSandbox(tempFolder.root)
            val repo = FileCustomizationAssetRepository(
                globalRootDir = File(sandbox.isolationPaths().homeDir, ".gemini"),
                workspaceRootDirProvider = { File(sandbox.activeWorkspace.value!!.rootPath) },
            )
            val guard = DefaultSidecarHostGuard()
            val validator = OfficialPluginManifestValidator(sidecarHostGuard = guard)

            val store = ViewModelStore()
            val factory = AgyMainViewModel.factory(
                processManager = StubProcessManager(),
                authManager = StubAuthManager(),
                workspaceSandbox = sandbox,
                permissionGate = StubPermissionGate(),
                customizationAssetRepository = repo,
                sidecarHostGuard = guard,
                officialPluginManifestValidator = validator,
            )
            val vm = ViewModelProvider(store, factory)[AgyMainViewModel::class.java]

            val state = vm.uiState.value
            assertTrue(state.officialPluginSummaries.any { it.source == PluginCatalogSource.OFFICIAL })
            assertTrue(state.officialPluginSummaries.any { it.source == PluginCatalogSource.PARTNERS })

            val allMarket = state.marketPlugins
            val officialOnly = filterMarketPlugins(allMarket, "", MarketPluginCategory.ALL, PluginCatalogSource.OFFICIAL)
            val partnersOnly = filterMarketPlugins(allMarket, "", MarketPluginCategory.ALL, PluginCatalogSource.PARTNERS)
            val communityOnly = filterMarketPlugins(allMarket, "", MarketPluginCategory.ALL, PluginCatalogSource.COMMUNITY)

            assertTrue(officialOnly.isNotEmpty())
            assertTrue(partnersOnly.isNotEmpty())
            assertTrue(communityOnly.isNotEmpty())

            val androidCliItem = officialOnly.firstOrNull { it.id == "android-cli" }
            assertNotNull(androidCliItem)
            assertTrue(androidCliItem!!.hasSidecar)
            assertTrue("android-device-hub" in androidCliItem.sidecarPanelIds)

            vm.selectMarketSourceFilter(PluginCatalogSource.PARTNERS)
            assertEquals(PluginCatalogSource.PARTNERS, vm.uiState.value.selectedMarketSourceFilter)
            vm.selectMarketSourceFilter(null)
            assertEquals(null, vm.uiState.value.selectedMarketSourceFilter)

            store.clear()
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun createViewModel(
        testScope: TestScope,
        workspaceSandbox: WorkspaceSandbox,
        customizationAssetRepository: CustomizationAssetRepository? = null,
        sidecarHostGuard: SidecarHostGuard? = null,
        officialPluginManifestValidator: OfficialPluginManifestValidator? = null,
    ): AgyMainViewModel {
        val dispatcher = UnconfinedTestDispatcher(testScope.testScheduler)
        return AgyMainViewModel(
            processManager = StubProcessManager(),
            authManager = StubAuthManager(),
            workspaceSandbox = workspaceSandbox,
            permissionGate = StubPermissionGate(),
            ioDispatcher = dispatcher,
            externalScope = CoroutineScope(testScope.backgroundScope.coroutineContext + dispatcher),
            customizationAssetRepository = customizationAssetRepository,
            sidecarHostGuard = sidecarHostGuard,
            officialPluginManifestValidator = officialPluginManifestValidator,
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
