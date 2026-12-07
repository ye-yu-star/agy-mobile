package com.agymobile.ui.state

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.agymobile.contract.ActiveBrainRoute
import com.agymobile.contract.AgyBinaryLocator
import com.agymobile.contract.AgyDesktopSettings
import com.agymobile.contract.AgyForegroundServiceController
import com.agymobile.contract.AgyLaunchMode
import com.agymobile.contract.AgyMarketService
import com.agymobile.contract.AgyPermissionMode
import com.agymobile.contract.AgyPluginManager
import com.agymobile.contract.AgyProcessConfig
import com.agymobile.contract.AgyProcessManager
import com.agymobile.contract.AgyProcessState
import com.agymobile.contract.AgySettingsStore
import com.agymobile.contract.AndroidDeviceMcpContract
import com.agymobile.contract.AndroidSshMcpContract
import com.agymobile.contract.AttachmentStager
import com.agymobile.contract.AuthManager
import com.agymobile.contract.AuthState
import com.agymobile.contract.AutomationRunLog
import com.agymobile.contract.AutomationRunStatus
import com.agymobile.contract.AutomationSchedulerEngine
import com.agymobile.contract.AutomationTaskRecord
import com.agymobile.contract.AuxiliaryPaneType
import com.agymobile.contract.BrowserBookmarkRecord
import com.agymobile.contract.BrowserStateSnapshot
import com.agymobile.contract.BrowserTabRecord
import com.agymobile.contract.BrowserTabRepository
import com.agymobile.contract.BuiltinCustomizationTemplate
import com.agymobile.contract.CustomizationAssetRecord
import com.agymobile.contract.CustomizationAssetRepository
import com.agymobile.contract.CustomizationKind
import com.agymobile.contract.CustomizationScope
import com.agymobile.contract.DesktopParityDefaults
import com.agymobile.contract.DeviceActionKind
import com.agymobile.contract.DeviceActionRequest
import com.agymobile.contract.DeviceAuditEntry
import com.agymobile.contract.DeviceCapabilityCategory
import com.agymobile.contract.DeviceCapabilityToggles
import com.agymobile.contract.DeviceControlController
import com.agymobile.contract.DeviceControlStatus
import com.agymobile.contract.DeviceSafetyPolicy
import com.agymobile.engine.SecondaryApiProfileStore
import com.agymobile.engine.SecondaryApiStoreSnapshot
import com.agymobile.engine.SecurityLogSanitizer
import com.agymobile.contract.EngineRuntimeController
import com.agymobile.contract.EngineRuntimeStatus
import com.agymobile.contract.ExecutionEnvironment
import com.agymobile.contract.ExecutionMode
import com.agymobile.contract.ForegroundServiceState
import com.agymobile.contract.HarnessPermissionMode
import com.agymobile.contract.MarketPluginEntry
import com.agymobile.contract.McpServerStatus
import com.agymobile.contract.PathValidationResult
import com.agymobile.contract.PermissionDecision
import com.agymobile.contract.PermissionDecisionScope
import com.agymobile.contract.PermissionGate
import com.agymobile.contract.PluginCatalogSource
import com.agymobile.contract.PluginManifestSummary
import com.agymobile.contract.ProjectRecord
import com.agymobile.contract.ProjectRepository
import com.agymobile.contract.ReasoningEffort
import com.agymobile.contract.RemoteControlState
import com.agymobile.contract.ResultStatus
import com.agymobile.contract.SecondaryApiEngine
import com.agymobile.contract.SecondaryApiProfile
import com.agymobile.contract.SecondaryApiProtocol
import com.agymobile.contract.SecondaryTurnEvent
import com.agymobile.contract.SessionTokenAccumulator
import com.agymobile.contract.SidecarHostGuard
import com.agymobile.contract.SidecarPanelSpec
import com.agymobile.contract.SshAuthType
import com.agymobile.contract.SshCommandBridge
import com.agymobile.contract.SshHostRecord
import com.agymobile.contract.SshProfileRepository
import com.agymobile.contract.StagedAttachment
import com.agymobile.contract.StepState
import com.agymobile.contract.StepUpdatePayload
import com.agymobile.contract.StreamJsonCodec
import com.agymobile.contract.StreamOutputEvent
import com.agymobile.contract.StubAndroidDeviceMcpServer
import com.agymobile.contract.StubAndroidSshMcpServer
import com.agymobile.contract.TokenUsage
import com.agymobile.contract.TurnUsageMetrics
import com.agymobile.contract.WorkspaceInspector
import com.agymobile.contract.WorkspaceSandbox
import com.agymobile.runtime.AgyAccountQuotaRepository
import com.agymobile.runtime.AgyMcpAutoRegistrar
import com.agymobile.runtime.AgyProcessConfigMapper
import com.agymobile.runtime.AttachmentStagingManager
import com.agymobile.runtime.AutomationWorkManagerScheduler
import com.agymobile.runtime.CronScheduleParser
import com.agymobile.runtime.DefaultSidecarHostGuard
import com.agymobile.runtime.FileBrowserTabRepository
import com.agymobile.runtime.McpAutoRegistrationState
import com.agymobile.runtime.ModelCatalogMapper
import com.agymobile.runtime.OfficialPluginManifestValidator
import com.agymobile.runtime.TokenAnalyticsRepository
import com.agymobile.mcp.device.DeviceNotificationBridge
import com.agymobile.mcp.device.DeviceNotificationProvider
import com.agymobile.mcp.device.RealAndroidDeviceMcpServer
import com.agymobile.runtime.WorkspaceFileInspector
import com.agymobile.runtime.WorkspaceSandboxManager
import com.agymobile.ui.components.DeviceCapabilityMatrixUiState
import com.agymobile.ui.components.SLASH_CATEGORY_SKILL
import com.agymobile.ui.components.SLASH_CATEGORY_WORKFLOW
import com.agymobile.ui.components.SlashSuggestionUiItem
import com.agymobile.ui.components.WebChatContextPackInput
import com.agymobile.ui.components.WorkspaceInspectorTab
import com.agymobile.ui.components.buildDefaultBuiltinSlashCommands
import com.agymobile.ui.components.formatWebChatRelayContextPack
import com.agymobile.ui.components.normalizeImportedWebReply
import com.agymobile.ui.components.parentWorkspacePath
import com.agymobile.ui.screen.ApiConnectivityFeedback
import com.agymobile.ui.screen.ApiProfileDraft
import com.agymobile.ui.screen.ApiProtocolOption
import com.agymobile.ui.screen.DeviceAuditUiItem
import com.agymobile.ui.screen.DeviceControlUiState
import com.agymobile.ui.screen.maskApiKeyPreview
import com.agymobile.ui.screen.normalizeApiProtocol
import com.agymobile.ui.screen.validateApiBaseUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/**
 * Unified ViewModel for `agy-mobile` UI, strictly coupled only to `com.agymobile.contract.*`.
 */
class AgyMainViewModel(
    private val processManager: AgyProcessManager,
    private val authManager: AuthManager,
    private val workspaceSandbox: WorkspaceSandbox,
    private val permissionGate: PermissionGate,
    private val sshMcp: AndroidSshMcpContract = StubAndroidSshMcpServer(),
    private val deviceMcp: AndroidDeviceMcpContract = StubAndroidDeviceMcpServer(),
    private val binaryLocator: AgyBinaryLocator? = null,
    private val foregroundServiceController: AgyForegroundServiceController? = null,
    private val settingsStore: AgySettingsStore? = null,
    private val pluginManager: AgyPluginManager? = null,
    private val conversationStore: ConversationStore? = null,
    private val marketService: AgyMarketService? = null,
    private val workspaceSandboxManager: WorkspaceSandboxManager? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = { System.currentTimeMillis() },
    externalScope: CoroutineScope? = null,
    private val onRequestExternalDirectory: (() -> Unit)? = null,
    private val onLaunchForegroundService: (() -> Unit)? = null,
    private val onRefreshMarket: (() -> Unit)? = null,
    private val onInstallMarketPlugin: ((MarketPluginItem) -> Unit)? = null,
    private val onInstallFromGitHubUrl: ((String) -> Unit)? = null,
    private val onSaveSshHost: ((UiSshHostProfile) -> Unit)? = null,
    private val onDeleteSshHost: ((String) -> Unit)? = null,
    private val onSelectActiveSshHost: ((String?) -> Unit)? = null,
    private val onTestSshHost: ((UiSshHostProfile, (UiSshTestResult) -> Unit) -> Unit)? = null,
    private val sshProfileRepository: SshProfileRepository? = null,
    private val sshCommandBridge: SshCommandBridge? = null,
    private val projectRepository: ProjectRepository? = null,
    private val engineRuntimeController: EngineRuntimeController? = null,
    private val browserTabRepository: BrowserTabRepository? = null,
    private val automationEngine: AutomationSchedulerEngine? = null,
    private val customizationAssetRepository: CustomizationAssetRepository? = null,
    private val sidecarHostGuard: SidecarHostGuard? = null,
    private val officialPluginManifestValidator: OfficialPluginManifestValidator? = null,
    private val deviceControlController: DeviceControlController? = null,
    private val workspaceFileInspector: WorkspaceInspector? = null,
    private val attachmentStager: AttachmentStager? = null,
    private val automationWorkManagerScheduler: AutomationWorkManagerScheduler? = null,
    private val onAutomationScheduleSync: ((AutomationTaskRecord) -> Unit)? = null,
    private val onAutomationScheduleCancel: ((String) -> Unit)? = null,
    private val mcpAutoRegistrar: AgyMcpAutoRegistrar? = null,
    private val secondaryApiProfileStore: SecondaryApiProfileStore? = null,
    private val secondaryApiEngine: SecondaryApiEngine? = null,
    private val notificationProvider: DeviceNotificationProvider = DeviceNotificationBridge,
    private val clipboardWriter: ((String) -> Boolean)? = null,
    private val clipboardReader: (() -> String?)? = null,
    private val accountQuotaRepository: AgyAccountQuotaRepository? = null,
    private val tokenAnalyticsRepository: TokenAnalyticsRepository = TokenAnalyticsRepository(),
) : ViewModel() {

    private val scope: CoroutineScope = externalScope ?: viewModelScope
    private val sendMutex = Mutex()
    private val tokenAccumulator = SessionTokenAccumulator()
    private var archivedCumulativeUsage: TokenUsage = TokenUsage.ZERO
    private val effectiveAttachmentStager: AttachmentStager = attachmentStager ?: AttachmentStagingManager()
    private var workspaceBaselineSnapshots: Map<String, String> = emptyMap()
    private val selfTestJson = Json { ignoreUnknownKeys = true; isLenient = true }
    @Volatile
    private var deviceMcpSyncSummaryOverride: String? = null
    private var activeSecondaryTurnJob: Job? = null
    private var lastQuotaRefreshEpochMs: Long = Long.MIN_VALUE

    private var activeTurnSeq = 0
    private var turnCompleted = true
    private var conversationIdCounter = 0L

    private val conversationRecords = LinkedHashMap<String, StoredConversation>()
    private var activeLocalConversationId: String? = null
    private var activeRemoteConversationId: String? = null

    private val projectRecords = LinkedHashMap<String, ProjectRecord>()

    private val initialSettings: AgyDesktopSettings? = settingsStore?.load()
    private val initialSecondarySnapshot: SecondaryApiStoreSnapshot =
        secondaryApiProfileStore?.loadSnapshot() ?: SecondaryApiStoreSnapshot()
    private val initialCapabilityToggles: DeviceCapabilityToggles =
        (deviceControlController as? RealAndroidDeviceMcpServer)?.currentCapabilityToggles()
            ?: DeviceCapabilityToggles()
    private val initialConversations: List<StoredConversation> = conversationStore?.loadAll().orEmpty()
        .also { loaded ->
            loaded.forEach { conversationRecords[it.id] = it }
            loaded.firstOrNull()?.let { latest ->
                activeLocalConversationId = latest.id
                activeRemoteConversationId = latest.remoteConversationId
            }
        }
    private val initialProjects: List<ProjectRecord> = projectRepository?.loadProjects().orEmpty()
        .also { loaded ->
            loaded.forEach { projectRecords[it.id] = it }
        }
    private val initialBrowserState: BrowserStateSnapshot? = browserTabRepository?.loadState()
    private val initialAutomationTasks: List<AutomationTaskRecord> =
        automationEngine?.tasksFlow?.value.orEmpty()
    private val initialAutomationLogs: List<AutomationRunLog> =
        automationEngine?.logsFlow?.value.orEmpty()
    private val initialAutomationExportJson: String =
        automationEngine?.let { runCatching { it.exportSidecarJson() }.getOrDefault("") }.orEmpty()
    private val effectiveSidecarGuard: SidecarHostGuard =
        sidecarHostGuard ?: DefaultSidecarHostGuard()
    private val initialCustomizationAssets: List<CustomizationAssetRecord> =
        customizationAssetRepository?.let { runCatching { it.listAssets() }.getOrDefault(emptyList()) }.orEmpty()
    private val initialCustomizationTemplates: List<BuiltinCustomizationTemplate> =
        customizationAssetRepository?.let { runCatching { it.builtinTemplates() }.getOrDefault(emptyList()) }.orEmpty()
    private val initialOfficialPluginSummaries: List<PluginManifestSummary> =
        officialPluginManifestValidator?.let { runCatching { it.officialCuratedCatalog() }.getOrDefault(emptyList()) }.orEmpty()
    private val initialSidecarPanels: List<AuthorizedSidecarPanel> =
        collectAndAuthorizeSidecarPanels(
            extraSpecs = emptyList(),
            rotateToken = false,
            officialSummaries = initialOfficialPluginSummaries,
        )
    private val initialMarketPlugins: List<MarketPluginItem> =
        mergeMarketPluginsWithOfficial(
            basePlugins = AgyUiState.DEFAULT_MARKET_PLUGINS,
            officialSummaries = initialOfficialPluginSummaries,
        )
    private val initialExecutionEnvironment: ExecutionEnvironment =
        ExecutionEnvironment.fromStoredValue(
            initialConversations.firstOrNull()?.environment
                ?: StoredConversation.DEFAULT_ENVIRONMENT,
        )
    private val initialRestoredUsage: RestoredUsageState =
        rehydrateConversationUsage(initialConversations.firstOrNull()).also { restored ->
            archivedCumulativeUsage = restored.cumulativeUsage
            activeTurnSeq = maxOf(
                initialConversations.firstOrNull()?.messages?.maxOfOrNull { it.turnNumber } ?: 0,
                restored.turnHistory.maxOfOrNull { it.turnNumber } ?: 0,
            )
        }

    private val _uiState = MutableStateFlow(
        AgyUiState(
            authState = authManager.authState.value,
            processState = processManager.state.value,
            foregroundServiceState = foregroundServiceController?.serviceState?.value
                ?: ForegroundServiceState.Stopped,
            activeWorkspace = workspaceSandbox.activeWorkspace.value,
            workspaces = workspaceSandbox.workspaces.value,
            selectedModel = initialSettings?.selectedModel ?: AgyUiState.DEFAULT_MODEL,
            availableModels = if (initialSettings != null && initialSettings.selectedModel !in AgyUiState.DEFAULT_MODELS) {
                (listOf(initialSettings.selectedModel) + AgyUiState.DEFAULT_MODELS).distinct()
            } else {
                AgyUiState.DEFAULT_MODELS
            },
            selectedEffort = initialSettings?.reasoningEffort ?: ReasoningEffort.HIGH,
            selectedPermissionMode = initialSettings?.let {
                AgyProcessConfigMapper.toPermissionMode(it.executionMode)
            } ?: AgyPermissionMode.REQUEST_REVIEW,
            selectedHarnessMode = initialSettings?.harnessMode ?: HarnessPermissionMode.REQUEST_REVIEW,
            selectedPermissionPreset = initialSettings?.let {
                AgentPermissionPreset.fromHarnessMode(it.harnessMode)
            } ?: AgentPermissionPreset.REVIEW,
            terminalSandboxEnabled = initialSettings?.sandboxEnabled ?: true,
            proxyConfig = if (initialSettings != null && initialSettings.httpProxy.isNotBlank()) {
                ProxyConfig(
                    enabled = true,
                    httpProxy = initialSettings.httpProxy,
                    httpsProxy = initialSettings.httpProxy,
                )
            } else {
                ProxyConfig()
            },
            pendingPermissionRequest = permissionGate.pendingRequests.value.firstOrNull(),
            pendingPermissionCount = permissionGate.pendingRequests.value.size,
            sessionPermissionRules = permissionGate.sessionRules.value,
            permissionAuditTrail = permissionGate.auditTrail.value,
            sshMcpStatus = sshMcp.status.value,
            sshProfiles = sshMcp.profiles.value,
            sshTools = sshMcp.tools,
            deviceMcpStatus = deviceMcp.status.value,
            deviceCapabilities = deviceMcp.capabilities.value,
            deviceTools = deviceMcp.tools,
            deviceControlUiState = deviceControlController?.let { controller ->
                buildDeviceControlUiState(
                    policy = controller.policyFlow.value,
                    status = controller.statusFlow.value,
                    registrationState = mcpAutoRegistrar?.registrationStateFlow?.value,
                )
            } ?: DeviceControlUiState(
                blockedPackages = DeviceSafetyPolicy.DEFAULT_BLOCKED_PACKAGES.sorted(),
                registeredInAgyCli = mcpAutoRegistrar?.registrationStateFlow?.value?.deviceMcpRegistered ?: false,
                mcpSyncSummary = mcpAutoRegistrar?.registrationStateFlow?.value?.lastSyncMessage.orEmpty(),
            ),
            deviceAuditLogs = deviceControlController?.auditLogsFlow?.value
                ?.map(::toDeviceAuditUiItem)
                .orEmpty(),
            activeConversationId = activeLocalConversationId,
            conversationId = activeRemoteConversationId,
            messages = initialConversations.firstOrNull()?.messages.orEmpty(),
            cumulativeUsage = initialRestoredUsage.cumulativeUsage,
            latestTurnMetrics = initialRestoredUsage.latestTurnMetrics,
            turnHistory = initialRestoredUsage.turnHistory,
            conversations = initialConversations.map { it.toSummary() },
            projects = initialProjects,
            executionEnvironment = initialExecutionEnvironment,
            archivedConversationIds = initialConversations
                .filter { it.isArchived }
                .map { it.id }
                .toSet(),
            engineRuntimeStatus = engineRuntimeController?.statusFlow?.value
                ?: EngineRuntimeStatus.STOPPED,
            engineTerminalLines = engineRuntimeController?.terminalLinesFlow?.value.orEmpty(),
            remoteControlState = engineRuntimeController?.remoteControlFlow?.value
                ?: RemoteControlState(),
            browserTabs = initialBrowserState?.tabs.orEmpty(),
            activeBrowserTabId = initialBrowserState?.activeTabId,
            browserBookmarks = initialBrowserState?.bookmarks.orEmpty(),
            automationTasks = initialAutomationTasks,
            automationLogs = initialAutomationLogs,
            automationSidecarExportJson = initialAutomationExportJson,
            customizationAssets = initialCustomizationAssets,
            customizationTemplates = initialCustomizationTemplates,
            sidecarPanels = initialSidecarPanels,
            activeSidecarPanelId = initialSidecarPanels.firstOrNull { it.isAuthorized }?.id
                ?: initialSidecarPanels.firstOrNull()?.id,
            officialPluginSummaries = initialOfficialPluginSummaries,
            marketPlugins = initialMarketPlugins,
            slashSuggestions = buildAggregatedSlashSuggestions(initialCustomizationAssets),
            sshMcpRegisteredInAgyCli = mcpAutoRegistrar?.registrationStateFlow?.value?.sshMcpRegistered ?: false,
            activeBrainRoute = initialSecondarySnapshot.activeBrainRoute,
            secondaryApiProfiles = initialSecondarySnapshot.profiles,
            activeSecondaryApiProfileId = initialSecondarySnapshot.activeProfileId,
            deviceCapabilityToggles = initialCapabilityToggles,
            deviceCapabilityMatrixUiState = buildDeviceCapabilityMatrixUiState(
                toggles = initialCapabilityToggles,
                status = deviceControlController?.statusFlow?.value,
                notificationListenerConnected = notificationProvider.isConnected(),
            ),
        ),
    )
    val uiState: StateFlow<AgyUiState> = _uiState.asStateFlow()

    init {
        observeContracts()
        deviceControlController?.let { controller ->
            val initialPolicy = controller.policyFlow.value
            if (initialPolicy.masterEnabled && initialPolicy.autoRegisterMcp) {
                autoStartAndSyncDeviceMcp(controller = controller, forceSync = false)
            }
        }
        automationEngine?.start()
        refreshBinaryStatus()
        loadInitialCachedQuota()
        refreshAuthStatus()
        refreshWorkspaceEntries()
        if (workspaceFileInspector is WorkspaceFileInspector) {
            captureWorkspaceDiffBaseline()
        }
        if (pluginManager != null) {
            refreshPlugins()
        }
        if (marketService != null) {
            observeMarketCatalog()
            refreshMarketCatalog()
        }
        if (sshProfileRepository != null) {
            observeSshRepository()
            refreshSshHostsFromRepository()
        }
    }

    override fun onCleared() {
        activeSecondaryTurnJob?.cancel()
        automationEngine?.stop()
        runCatching { deviceControlController?.stopMcpServer() }
        super.onCleared()
    }

    private fun observeMarketCatalog() {
        val market = marketService ?: return
        scope.launch {
            market.catalogState.collect { catalog ->
                val mapped = catalog.plugins.map { it.toMarketPluginItem() }
                _uiState.update { state ->
                    val merged = mergeMarketPluginsWithOfficial(
                        basePlugins = mapped,
                        officialSummaries = state.officialPluginSummaries,
                    )
                    state.copy(
                        marketPlugins = merged,
                        isMarketLoading = catalog.isLoading,
                        marketError = catalog.errorMessage,
                    )
                }
            }
        }
    }

    private fun refreshMarketCatalog() {
        val market = marketService ?: return
        _uiState.update { it.copy(isMarketLoading = true, marketError = null) }
        scope.launch {
            market.fetchCatalog(forceRefresh = false).fold(
                onSuccess = { _ ->
                    _uiState.update { it.copy(isMarketLoading = false) }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isMarketLoading = false,
                            marketError = err.message ?: "无法拉取插件市场目录",
                        )
                    }
                },
            )
        }
    }

    private fun MarketPluginEntry.toMarketPluginItem(): MarketPluginItem {
        val category = when {
            categories.any { it.equals("mcp", ignoreCase = true) } -> MarketPluginCategory.MCP
            categories.any { it.equals("rules", ignoreCase = true) } -> MarketPluginCategory.RULES
            categories.any { it.equals("tools", ignoreCase = true) } -> MarketPluginCategory.TOOLS
            categories.any { it.equals("themes", ignoreCase = true) } -> MarketPluginCategory.THEMES
            else -> MarketPluginCategory.SKILLS
        }
        val capabilities = badges.mapNotNull { badgeId ->
            when (badgeId) {
                "mcp-stdio", "mcp-remote" -> MarketPluginCapability.MCP_SERVER
                "global-rules" -> MarketPluginCapability.PERSISTENT_RULE
                "declarative-only" -> MarketPluginCapability.DECLARATIVE_SKILL
                "host-enhancement" -> MarketPluginCapability.TOOLING
                else -> null
            }
        }.distinct()
        return MarketPluginItem(
            id = slug,
            name = displayName.ifBlank { slug },
            author = author.ifBlank { "agy-market" },
            version = version,
            description = localizedDescription(preferZh = true),
            category = category,
            capabilities = capabilities,
            marketplace = "agy-market",
            repoUrl = repositoryUrl.takeIf { it.isNotBlank() },
            installedVersion = if (isInstalled) installedVersion ?: version else null,
            enabled = isEnabled,
        )
    }

    private fun observeContracts() {
        scope.launch {
            authManager.authState.collect { auth ->
                val wasAuthed = _uiState.value.authState is AuthState.Authenticated
                _uiState.update { state ->
                    state.copy(
                        authState = auth,
                        authBusy = auth is AuthState.VerifyingCode,
                        pendingBrowserAuthUrl = when (auth) {
                            is AuthState.AwaitingBrowserCallback -> state.pendingBrowserAuthUrl
                            else -> null
                        },
                    )
                }
                if (auth is AuthState.Authenticated && !wasAuthed) {
                    refreshAccountQuota(force = false)
                }
            }
        }

        scope.launch {
            processManager.state.collect { procState ->
                _uiState.update { state ->
                    val shouldStopStreaming = procState is AgyProcessState.Exited ||
                        procState is AgyProcessState.Failed ||
                        procState is AgyProcessState.Idle
                    val updatedMessages = if (shouldStopStreaming) {
                        stopStreamingMarkers(state.messages)
                    } else {
                        state.messages
                    }
                    val withErrorNotice = if (procState is AgyProcessState.Failed) {
                        updatedMessages + ChatMessageItem.SystemNotice(
                            id = nextMessageId("proc-err"),
                            turnNumber = activeTurnSeq.coerceAtLeast(1),
                            title = "进程异常退出",
                            detail = procState.message,
                            isError = true,
                            timestampEpochMs = clock(),
                        )
                    } else {
                        updatedMessages
                    }
                    state.copy(
                        processState = procState,
                        isTurnStreaming = if (shouldStopStreaming) false else state.isTurnStreaming,
                        messages = withErrorNotice,
                    )
                }

                when (procState) {
                    is AgyProcessState.Starting -> {
                        foregroundServiceController?.syncState(ForegroundServiceState.ActiveIdle)
                    }

                    is AgyProcessState.Running -> {
                        val currentTurn = activeTurnSeq.coerceAtLeast(1)
                        if (_uiState.value.isTurnStreaming) {
                            foregroundServiceController?.syncState(
                                ForegroundServiceState.StreamingTurn(
                                    turnNumber = currentTurn,
                                    summary = "正在执行第 $currentTurn 轮推理",
                                ),
                            )
                        } else {
                            foregroundServiceController?.syncState(ForegroundServiceState.ActiveIdle)
                        }
                    }

                    is AgyProcessState.Exited, is AgyProcessState.Failed, AgyProcessState.Idle -> {
                        foregroundServiceController?.stopService()
                    }

                    AgyProcessState.Stopping -> Unit
                }
            }
        }

        scope.launch {
            processManager.stdoutLines.collect { line ->
                handleRawStdoutLine(line)
            }
        }

        scope.launch {
            processManager.stderrLines.collect { errLine ->
                if (errLine.isBlank()) return@collect
                _uiState.update { state ->
                    state.copy(
                        stderrLines = (state.stderrLines + errLine).takeLast(MAX_STDERR_LINES),
                    )
                }
            }
        }

        foregroundServiceController?.let { controller ->
            scope.launch {
                controller.serviceState.collect { svcState ->
                    _uiState.update { it.copy(foregroundServiceState = svcState) }
                }
            }
        }

        scope.launch {
            workspaceSandbox.activeWorkspace.collect { active ->
                val changed = _uiState.value.activeWorkspace?.id != active?.id ||
                    _uiState.value.activeWorkspace?.rootPath != active?.rootPath
                _uiState.update { state ->
                    state.copy(
                        activeWorkspace = active,
                        currentRelativeDir = if (changed) "" else state.currentRelativeDir,
                        selectedFilePreview = if (changed) null else state.selectedFilePreview,
                        workspaceInspectorCurrentDir = if (changed) "" else state.workspaceInspectorCurrentDir,
                        workspaceInspectorPreview = if (changed) null else state.workspaceInspectorPreview,
                    )
                }
                if (active != null) {
                    refreshWorkspaceEntries()
                    if (changed) {
                        captureWorkspaceDiffBaseline()
                        refreshWorkspaceFiles("")
                    }
                }
                if (changed && customizationAssetRepository != null) {
                    refreshCustomizationAssets()
                }
            }
        }

        scope.launch {
            workspaceSandbox.workspaces.collect { list ->
                _uiState.update { it.copy(workspaces = list) }
            }
        }

        scope.launch {
            permissionGate.pendingRequests.collect { requests ->
                _uiState.update {
                    it.copy(
                        pendingPermissionRequest = requests.firstOrNull(),
                        pendingPermissionCount = requests.size,
                    )
                }
            }
        }

        scope.launch {
            permissionGate.sessionRules.collect { rules ->
                _uiState.update { it.copy(sessionPermissionRules = rules) }
            }
        }

        scope.launch {
            permissionGate.auditTrail.collect { audit ->
                _uiState.update { it.copy(permissionAuditTrail = audit) }
            }
        }

        scope.launch {
            sshMcp.status.collect { status ->
                _uiState.update { it.copy(sshMcpStatus = status) }
            }
        }

        scope.launch {
            sshMcp.profiles.collect { profiles ->
                _uiState.update { it.copy(sshProfiles = profiles) }
            }
        }

        scope.launch {
            deviceMcp.status.collect { status ->
                _uiState.update { it.copy(deviceMcpStatus = status) }
            }
        }

        scope.launch {
            deviceMcp.capabilities.collect { caps ->
                _uiState.update { it.copy(deviceCapabilities = caps) }
            }
        }

        engineRuntimeController?.let { engine ->
            scope.launch {
                engine.statusFlow.collect { status ->
                    _uiState.update { it.copy(engineRuntimeStatus = status) }
                }
            }
            scope.launch {
                engine.terminalLinesFlow.collect { lines ->
                    _uiState.update { it.copy(engineTerminalLines = lines) }
                }
            }
            scope.launch {
                engine.remoteControlFlow.collect { state ->
                    _uiState.update { it.copy(remoteControlState = state) }
                }
            }
        }

        automationEngine?.let { engine ->
            scope.launch {
                engine.tasksFlow.collect { tasks ->
                    _uiState.update { state ->
                        state.copy(
                            automationTasks = tasks,
                            automationSidecarExportJson = runCatching { engine.exportSidecarJson() }
                                .getOrDefault(state.automationSidecarExportJson),
                        )
                    }
                }
            }
            scope.launch {
                engine.logsFlow.collect { logs ->
                    _uiState.update { it.copy(automationLogs = logs) }
                }
            }
        }

        deviceControlController?.let { controller ->
            scope.launch {
                controller.statusFlow.collect { status ->
                    _uiState.update { state ->
                        val toggles = (controller as? RealAndroidDeviceMcpServer)?.currentCapabilityToggles()
                            ?: state.deviceCapabilityToggles
                        state.copy(
                            deviceControlUiState = buildDeviceControlUiState(
                                policy = controller.policyFlow.value,
                                status = status,
                                registrationState = mcpAutoRegistrar?.registrationStateFlow?.value,
                                previous = state.deviceControlUiState,
                            ),
                            deviceOptInEnabled = status.mcpServerRunning,
                            deviceCapabilityToggles = toggles,
                            deviceCapabilityMatrixUiState = buildDeviceCapabilityMatrixUiState(
                                toggles = toggles,
                                status = status,
                                notificationListenerConnected = notificationProvider.isConnected(),
                            ),
                        )
                    }
                }
            }
            scope.launch {
                controller.policyFlow.collect { policy ->
                    _uiState.update { state ->
                        state.copy(
                            deviceControlUiState = buildDeviceControlUiState(
                                policy = policy,
                                status = controller.statusFlow.value,
                                registrationState = mcpAutoRegistrar?.registrationStateFlow?.value,
                                previous = state.deviceControlUiState,
                            ),
                        )
                    }
                }
            }
            scope.launch {
                controller.auditLogsFlow.collect { entries ->
                    _uiState.update { state ->
                        state.copy(
                            deviceAuditLogs = entries.map(::toDeviceAuditUiItem),
                        )
                    }
                }
            }
            (controller as? RealAndroidDeviceMcpServer)?.capabilityTogglesFlow?.let { togglesFlow ->
                scope.launch {
                    togglesFlow.collect { toggles ->
                        _uiState.update { state ->
                            state.copy(
                                deviceCapabilityToggles = toggles,
                                deviceCapabilityMatrixUiState = buildDeviceCapabilityMatrixUiState(
                                    toggles = toggles,
                                    status = controller.statusFlow.value,
                                    notificationListenerConnected = notificationProvider.isConnected(),
                                ),
                            )
                        }
                    }
                }
            }
        }

        scope.launch {
            notificationProvider.connectedFlow.collect { connected ->
                _uiState.update { state ->
                    state.copy(
                        deviceCapabilityMatrixUiState = state.deviceCapabilityMatrixUiState.copy(
                            notificationListenerConnected = connected,
                        ),
                    )
                }
            }
        }

        secondaryApiProfileStore?.let { store ->
            scope.launch {
                store.stateFlow.collect { snapshot ->
                    _uiState.update { state ->
                        state.copy(
                            activeBrainRoute = snapshot.activeBrainRoute,
                            secondaryApiProfiles = snapshot.profiles,
                            activeSecondaryApiProfileId = snapshot.activeProfileId,
                        )
                    }
                }
            }
        }

        mcpAutoRegistrar?.let { registrar ->
            scope.launch {
                registrar.registrationStateFlow.collect { regState ->
                    if (regState.lastSyncMessage.isNotBlank()) {
                        deviceMcpSyncSummaryOverride = null
                    }
                    _uiState.update { state ->
                        val controller = deviceControlController
                        val updatedDeviceUi = if (controller != null) {
                            buildDeviceControlUiState(
                                policy = controller.policyFlow.value,
                                status = controller.statusFlow.value,
                                registrationState = regState,
                                previous = state.deviceControlUiState,
                            )
                        } else {
                            state.deviceControlUiState.copy(
                                registeredInAgyCli = regState.deviceMcpRegistered,
                                mcpSyncSummary = deviceMcpSyncSummaryOverride
                                    ?: regState.lastSyncMessage.ifBlank { state.deviceControlUiState.mcpSyncSummary },
                            )
                        }
                        state.copy(
                            deviceControlUiState = updatedDeviceUi,
                            sshMcpRegisteredInAgyCli = regState.sshMcpRegistered,
                        )
                    }
                }
            }
        }
    }

    fun selectTab(tab: AgyNavTab) {
        _uiState.update { state ->
            state.copy(
                selectedTab = tab,
                activeAuxiliaryPane = if (tab == AgyNavTab.CHAT) state.activeAuxiliaryPane else AuxiliaryPaneType.NONE,
                connectionsSubpage = if (tab == AgyNavTab.CONNECTIONS) state.connectionsSubpage else ConnectionsSubpage.OVERVIEW,
                settingsSubpage = if (tab == AgyNavTab.SETTINGS) state.settingsSubpage else SettingsSubpage.OVERVIEW,
            )
        }
    }

    fun openConnectionsSubpage(subpage: ConnectionsSubpage) {
        _uiState.update {
            it.copy(
                selectedTab = AgyNavTab.CONNECTIONS,
                connectionsSubpage = subpage,
                isExecutionEnvSheetVisible = false,
            )
        }
    }

    fun openSettingsSubpage(subpage: SettingsSubpage) {
        _uiState.update {
            it.copy(
                selectedTab = AgyNavTab.SETTINGS,
                settingsSubpage = subpage,
            )
        }
    }

    /**
     * Pops an active secondary subpage back to its overview card screen.
     * Returns true if a subpage was popped, false if already at a top-level tab.
     */
    fun navigateBackFromSubpage(): Boolean {
        val current = _uiState.value
        return when {
            current.selectedTab == AgyNavTab.CONNECTIONS && current.connectionsSubpage != ConnectionsSubpage.OVERVIEW -> {
                _uiState.update { it.copy(connectionsSubpage = ConnectionsSubpage.OVERVIEW) }
                true
            }

            current.selectedTab == AgyNavTab.SETTINGS && current.settingsSubpage != SettingsSubpage.OVERVIEW -> {
                _uiState.update { it.copy(settingsSubpage = SettingsSubpage.OVERVIEW) }
                true
            }

            else -> false
        }
    }

    fun openExecutionEnvSheet() {
        _uiState.update { it.copy(isExecutionEnvSheetVisible = true) }
    }

    fun dismissExecutionEnvSheet() {
        _uiState.update { it.copy(isExecutionEnvSheetVisible = false) }
    }

    fun updateExternalSshHosts(
        hosts: List<UiSshHostProfile>,
        activeHostId: String?,
    ) {
        _uiState.update { state ->
            val resolvedActive = activeHostId?.takeIf { id -> hosts.any { it.id == id } }
            state.copy(
                sshHosts = hosts,
                activeSshHostId = resolvedActive,
            )
        }
    }

    // ========================================================================
    // SSH cloud Linux host persistence (Phase 2-B integration)
    // ========================================================================

    private fun observeSshRepository() {
        val repo = sshProfileRepository ?: return
        scope.launch {
            repo.profilesFlow.collect { records ->
                _uiState.update { state ->
                    state.copy(sshHosts = records.map { it.toUiSshHostProfile() })
                }
            }
        }
        scope.launch {
            repo.activeProfileIdFlow.collect { activeId ->
                _uiState.update { state ->
                    state.copy(activeSshHostId = activeId)
                }
            }
        }
    }

    private fun refreshSshHostsFromRepository() {
        val repo = sshProfileRepository ?: return
        scope.launch {
            val records = repo.listProfiles()
            val activeId = repo.getActiveProfileId()
            _uiState.update { state ->
                state.copy(
                    sshHosts = records.map { it.toUiSshHostProfile() },
                    activeSshHostId = activeId?.takeIf { id -> records.any { it.id == id } },
                )
            }
        }
    }

    private fun SshHostRecord.toUiSshHostProfile(): UiSshHostProfile = UiSshHostProfile(
        id = id,
        name = name,
        host = host,
        port = port,
        username = username,
        authType = when (authType) {
            SshAuthType.PRIVATE_KEY -> UiSshAuthType.PRIVATE_KEY
            SshAuthType.PASSWORD -> UiSshAuthType.PASSWORD
        },
        secretMasked = "",
        allowedRemoteDirs = allowedRemoteDirs,
        pinnedFingerprint = pinnedHostKeySha256,
        lastTestResult = lastLatencyMs?.let { latency ->
            UiSshTestResult(
                success = true,
                latencyMs = latency,
                message = "上次测试 ${latency} ms · 连接正常",
                testedAtEpochMs = lastTestedAtMs ?: 0L,
            )
        },
    )

    private fun UiSshHostProfile.toSshHostRecord(): SshHostRecord = SshHostRecord(
        id = id,
        name = name,
        host = host,
        port = port,
        username = username,
        authType = when (authType) {
            UiSshAuthType.PRIVATE_KEY -> SshAuthType.PRIVATE_KEY
            UiSshAuthType.PASSWORD -> SshAuthType.PASSWORD
        },
        allowedRemoteDirs = allowedRemoteDirs,
        pinnedHostKeySha256 = pinnedFingerprint?.takeIf { it.isNotBlank() },
    )

    /**
     * Writes a normalized host record and (when non-empty) its secret material to the persistent
     * [SshProfileRepository]. Metadata goes to plain SharedPreferences; the secret goes only to the
     * encrypted Keystore-backed vault and is wiped from memory immediately afterwards.
     */
    private suspend fun persistSshHostRecord(record: SshHostRecord, secret: String) {
        val repo = sshProfileRepository ?: return
        repo.upsertProfile(record).getOrThrow()
        if (secret.isNotBlank()) {
            val secretChars = secret.toCharArray()
            try {
                repo.saveSecret(record.id, secretChars).getOrThrow()
            } finally {
                secretChars.fill('\u0000')
            }
        }
    }

    fun saveSshHost(profile: UiSshHostProfile) {
        val normalizedId = profile.id.ifBlank { "ssh-${clock()}-${UUID.randomUUID().toString().take(6)}" }
        val normalized = profile.copy(
            id = normalizedId,
            name = profile.name.trim().ifBlank { profile.host.trim() },
            host = profile.host.trim(),
            port = profile.port.coerceIn(1, 65535),
            username = profile.username.trim().ifBlank { "ubuntu" },
            allowedRemoteDirs = profile.allowedRemoteDirs
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .ifEmpty { listOf("/home/ubuntu/work") },
        )
        val record = normalized.toSshHostRecord()
        val secret = normalized.secretMasked
        onSaveSshHost?.invoke(normalized.copy(secretMasked = ""))
        if (sshProfileRepository != null) {
            scope.launch {
                runCatching { persistSshHostRecord(record, secret) }
                    .onSuccess {
                        _uiState.update { state ->
                            state.copy(bannerMessage = "已保存 SSH 主机：${normalized.name}")
                        }
                    }
                    .onFailure { err ->
                        _uiState.update { state ->
                            state.copy(
                                bannerMessage = "保存 SSH 主机失败：${err.message ?: "未知错误"}",
                            )
                        }
                    }
            }
        }
        _uiState.update { state ->
            val exists = state.sshHosts.any { it.id == normalized.id }
            val updated = if (exists) {
                state.sshHosts.map { if (it.id == normalized.id) normalized.copy(secretMasked = "") else it }
            } else {
                state.sshHosts + normalized.copy(secretMasked = "")
            }
            state.copy(sshHosts = updated)
        }
    }

    fun deleteSshHost(hostId: String) {
        val target = _uiState.value.sshHosts.firstOrNull { it.id == hostId } ?: return
        onDeleteSshHost?.invoke(hostId)
        if (sshProfileRepository != null) {
            scope.launch {
                runCatching { sshProfileRepository.deleteProfile(hostId).getOrThrow() }
                    .onFailure { err ->
                        _uiState.update {
                            it.copy(bannerMessage = "删除 SSH 主机失败：${err.message ?: "未知错误"}")
                        }
                    }
            }
        }
        _uiState.update { state ->
            val remaining = state.sshHosts.filterNot { it.id == hostId }
            val nextActive = if (state.activeSshHostId == hostId) null else state.activeSshHostId
            state.copy(
                sshHosts = remaining,
                activeSshHostId = nextActive,
                bannerMessage = "已删除 SSH 主机：${target.name}",
            )
        }
    }

    fun selectActiveSshHost(hostId: String?) {
        val resolved = hostId?.takeIf { id -> _uiState.value.sshHosts.any { it.id == id } }
        onSelectActiveSshHost?.invoke(resolved)
        if (sshProfileRepository != null) {
            scope.launch {
                runCatching { sshProfileRepository.setActiveProfileId(resolved).getOrThrow() }
            }
        }
        // Bind/unbind the loopback SSH MCP endpoint to match the execution environment: a real SSH
        // host needs the local JSON-RPC bridge running; switching back to local sandbox releases it.
        if (sshMcp !is StubAndroidSshMcpServer) {
            scope.launch {
                if (resolved != null) {
                    runCatching { sshMcp.start() }
                } else {
                    runCatching { sshMcp.stop() }
                }
            }
        }
        val hostName = resolved?.let { id -> _uiState.value.sshHosts.firstOrNull { it.id == id }?.name }
        _uiState.update { state ->
            state.copy(
                activeSshHostId = resolved,
                isExecutionEnvSheetVisible = false,
                bannerMessage = if (hostName != null) {
                    "执行环境已切换至 SSH · $hostName"
                } else {
                    "执行环境已切换至本地沙箱"
                },
            )
        }
    }

    fun testSshHost(hostId: String) {
        val target = _uiState.value.sshHosts.firstOrNull { it.id == hostId } ?: return
        _uiState.update { it.copy(testingSshHostId = hostId) }

        // Real backend path: probe through RealAndroidSshMcpServer (latency + whoami/uname + SHA-256
        // fingerprint, TOFU pinning, MITM change detection).
        val bridge = sshCommandBridge
        if (bridge != null) {
            scope.launch {
                val record = sshProfileRepository?.getProfile(hostId)
                val trustOnFirstUse = record?.pinnedHostKeySha256.isNullOrBlank()
                val probe = runCatching {
                    bridge.testConnection(hostId, trustOnFirstUse = trustOnFirstUse)
                }.getOrElse { err ->
                    _uiState.update {
                        it.copy(
                            testingSshHostId = null,
                            bannerMessage = "SSH 测试失败：${err.message ?: "未知错误"}",
                        )
                    }
                    return@launch
                }
                applySshProbeResult(hostId, probe)
            }
            return
        }

        // Integration callback path (no repository-backed bridge).
        val callback = onTestSshHost
        if (callback != null) {
            callback(target) { result ->
                applySshTestResult(hostId, result)
            }
            return
        }
        // Local in-memory fallback for standalone preview and JVM unit tests.
        val validHost = target.host.isNotBlank() && !target.host.contains(' ')
        val result = if (validHost) {
            UiSshTestResult(
                success = true,
                latencyMs = 42L,
                message = "连接测试通过（42 ms · 预览模式）",
                testedAtEpochMs = clock(),
            )
        } else {
            UiSshTestResult(
                success = false,
                latencyMs = null,
                message = "主机地址格式无效，请检查 Host 或 Tailscale IP",
                testedAtEpochMs = clock(),
            )
        }
        applySshTestResult(hostId, result)
    }

    private fun applySshProbeResult(
        hostId: String,
        result: com.agymobile.contract.SshConnectionTestResult,
    ) {
        _uiState.update { state ->
            val message = when {
                result.fingerprintChangedWarning ->
                    "MITM 安全告警：主机指纹已变化！拒绝连接。预期指纹已固定，实际收到 ${result.serverFingerprintSha256 ?: "未知"}"

                !result.success ->
                    result.errorMessage ?: "SSH 连接测试失败"

                result.serverFingerprintSha256 != null ->
                    "连接通过（${result.latencyMs} ms · ${result.remoteSummary ?: ""}）· 指纹 ${result.serverFingerprintSha256}"

                else -> "连接通过（${result.latencyMs} ms · ${result.remoteSummary ?: ""}）"
            }
            val updated = state.sshHosts.map { host ->
                if (host.id == hostId) {
                    host.copy(
                        lastTestResult = UiSshTestResult(
                            success = result.success,
                            latencyMs = result.latencyMs,
                            message = message,
                            testedAtEpochMs = clock(),
                        ),
                        pinnedFingerprint = host.pinnedFingerprint ?: result.serverFingerprintSha256,
                    )
                } else {
                    host
                }
            }
            state.copy(
                sshHosts = updated,
                testingSshHostId = if (state.testingSshHostId == hostId) null else state.testingSshHostId,
                bannerMessage = message,
            )
        }
    }

    private fun applySshTestResult(
        hostId: String,
        result: UiSshTestResult,
    ) {
        _uiState.update { state ->
            val updated = state.sshHosts.map { host ->
                if (host.id == hostId) {
                    host.copy(
                        lastTestResult = result,
                        pinnedFingerprint = host.pinnedFingerprint
                            ?: if (result.success) "SHA256:ed25519-pinned-${host.id.takeLast(6)}" else null,
                    )
                } else {
                    host
                }
            }
            state.copy(
                sshHosts = updated,
                testingSshHostId = if (state.testingSshHostId == hostId) null else state.testingSshHostId,
                bannerMessage = result.message,
            )
        }
    }

    fun setDarkThemeOverride(dark: Boolean?) {
        _uiState.update { it.copy(darkThemeOverride = dark) }
    }

    fun dismissBanner() {
        _uiState.update { it.copy(bannerMessage = null) }
    }

    // ========================================================================
    // Navigation Drawer: conversations, workspace permission, plugins, sandbox
    // ========================================================================

    fun selectConversation(conversationId: String) {
        if (conversationId.isBlank()) return
        snapshotOrPruneCurrentConversationLocked(leavingForId = conversationId)
        val target = conversationRecords[conversationId]
        val restoredUsage = rehydrateConversationUsage(target)
        activeLocalConversationId = target?.id ?: conversationId
        activeRemoteConversationId = target?.remoteConversationId
        tokenAccumulator.reset()
        archivedCumulativeUsage = restoredUsage.cumulativeUsage
        activeTurnSeq = maxOf(
            target?.messages?.maxOfOrNull { it.turnNumber } ?: 0,
            restoredUsage.turnHistory.maxOfOrNull { it.turnNumber } ?: 0,
        )
        turnCompleted = true
        _uiState.update { state ->
            state.copy(
                selectedTab = AgyNavTab.CHAT,
                activeConversationId = activeLocalConversationId,
                conversationId = activeRemoteConversationId ?: conversationId,
                isTurnStreaming = false,
                messages = target?.messages.orEmpty(),
                stderrLines = emptyList(),
                cumulativeUsage = restoredUsage.cumulativeUsage,
                latestTurnMetrics = restoredUsage.latestTurnMetrics,
                turnHistory = restoredUsage.turnHistory,
                isTokenSheetVisible = false,
                conversations = sortedConversationSummaries(),
                bannerMessage = "已切换到会话：${target?.title?.ifBlank { null } ?: "#${conversationId.take(8)}"}",
            )
        }
        foregroundServiceController?.stopService()
        if (processManager.state.value is AgyProcessState.Running) {
            scope.launch { processManager.terminate() }
        }
    }

    fun deleteConversation(conversationId: String) {
        if (conversationId.isBlank()) return
        val wasActive = activeLocalConversationId == conversationId ||
            _uiState.value.activeConversationId == conversationId ||
            _uiState.value.conversationId == conversationId
        conversationRecords.remove(conversationId)
        persistConversations()

        if (wasActive) {
            val fallback = conversationRecords.values.maxByOrNull { it.lastMessageAtEpochMs }
            val restoredUsage = rehydrateConversationUsage(fallback)
            activeLocalConversationId = fallback?.id
            activeRemoteConversationId = fallback?.remoteConversationId
            tokenAccumulator.reset()
            archivedCumulativeUsage = restoredUsage.cumulativeUsage
            activeTurnSeq = maxOf(
                fallback?.messages?.maxOfOrNull { it.turnNumber } ?: 0,
                restoredUsage.turnHistory.maxOfOrNull { it.turnNumber } ?: 0,
            )
            turnCompleted = true
            _uiState.update { state ->
                state.copy(
                    activeConversationId = activeLocalConversationId,
                    conversationId = activeRemoteConversationId,
                    isTurnStreaming = false,
                    messages = fallback?.messages.orEmpty(),
                    stderrLines = emptyList(),
                    cumulativeUsage = restoredUsage.cumulativeUsage,
                    latestTurnMetrics = restoredUsage.latestTurnMetrics,
                    turnHistory = restoredUsage.turnHistory,
                    conversations = sortedConversationSummaries(),
                    bannerMessage = "已删除会话 #${conversationId.take(8)}",
                )
            }
            foregroundServiceController?.stopService()
            if (processManager.state.value is AgyProcessState.Running) {
                scope.launch { processManager.terminate() }
            }
        } else {
            _uiState.update { state ->
                state.copy(
                    conversations = sortedConversationSummaries(),
                    bannerMessage = "已删除会话 #${conversationId.take(8)}",
                )
            }
        }
    }

    fun selectWorkspacePermissionLevel(level: WorkspacePermissionLevel) {
        _uiState.update { it.copy(selectedWorkspacePermission = level) }
    }

    // ========================================================================
    // M1 Project Management (sidebar project groups)
    // ========================================================================

    fun createProject(name: String, isCloudRemote: Boolean) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) {
            _uiState.update { it.copy(bannerMessage = "项目名称不能为空") }
            return
        }
        val repo = projectRepository
        if (repo == null) {
            val id = "proj-${clock()}-${UUID.randomUUID().toString().take(6)}"
            val record = ProjectRecord(
                id = id,
                name = trimmed,
                workspacePath = if (isCloudRemote) {
                    com.agymobile.contract.DesktopParityDefaults.OFFICIAL_REMOTE_AGENT_URL
                } else {
                    _uiState.value.activeWorkspace?.rootPath ?: ""
                },
                isCloudRemote = isCloudRemote,
                createdAtMs = clock(),
            )
            projectRecords[id] = record
            _uiState.update {
                it.copy(projects = sortedProjects(), bannerMessage = "已创建项目：$trimmed")
            }
            return
        }
        val workspacePath = if (isCloudRemote) {
            com.agymobile.contract.DesktopParityDefaults.OFFICIAL_REMOTE_AGENT_URL
        } else {
            _uiState.value.activeWorkspace?.rootPath
                ?: workspaceSandbox.isolationPaths().homeDir
        }
        scope.launch {
            runCatching { repo.createProject(trimmed, workspacePath, isCloudRemote) }
                .onSuccess { created ->
                    projectRecords[created.id] = created
                    _uiState.update {
                        it.copy(projects = sortedProjects(), bannerMessage = "已创建项目：${created.name}")
                    }
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(bannerMessage = "创建项目失败：${err.message ?: "未知错误"}")
                    }
                }
        }
    }

    fun deleteProject(id: String) {
        if (id.isBlank()) return
        val repo = projectRepository
        if (repo == null) {
            projectRecords.remove(id)
            _uiState.update { it.copy(projects = sortedProjects()) }
            return
        }
        scope.launch {
            runCatching { repo.deleteProject(id) }
                .onSuccess { deleted ->
                    if (deleted) {
                        projectRecords.remove(id)
                        _uiState.update {
                            it.copy(
                                projects = sortedProjects(),
                                bannerMessage = "已删除项目 #${id.take(8)}",
                            )
                        }
                    }
                }
        }
    }

    fun toggleProjectCollapsed(id: String) {
        if (id.isBlank()) return
        val repo = projectRepository
        if (repo == null) {
            projectRecords[id]?.let { existing ->
                projectRecords[id] = existing.copy(isCollapsed = !existing.isCollapsed)
                _uiState.update { it.copy(projects = sortedProjects()) }
            }
            return
        }
        scope.launch {
            runCatching { repo.toggleCollapsed(id) }
                .onSuccess { updated ->
                    if (updated != null) {
                        projectRecords[updated.id] = updated
                        _uiState.update { it.copy(projects = sortedProjects()) }
                    }
                }
        }
    }

    fun selectProject(id: String) {
        if (id.isBlank()) return
        val record = projectRecords[id] ?: projectRepository?.loadProjects()?.firstOrNull { it.id == id }
        if (record == null) return
        if (record.isCloudRemote) {
            _uiState.update {
                it.copy(
                    executionEnvironment = ExecutionEnvironment.CLOUD_REMOTE_AGENT,
                    bannerMessage = "执行环境已切换至云端 Linux，聊天页已切入内置 antigravity.google.com 面板",
                )
            }
        } else {
            _uiState.update {
                it.copy(
                    executionEnvironment = ExecutionEnvironment.LOCAL_SANDBOX,
                    bannerMessage = "执行环境已切换至本地沙箱 · ${record.name}",
                )
            }
            if (record.workspacePath.isNotBlank()) {
                scope.launch {
                    runCatching {
                        workspaceSandbox.createOrSelectWorkspace(record.name, record.workspacePath)
                    }
                }
            }
        }
    }

    fun refreshProjects() {
        val repo = projectRepository ?: return
        val loaded = repo.loadProjects()
        projectRecords.clear()
        loaded.forEach { projectRecords[it.id] = it }
        _uiState.update { it.copy(projects = sortedProjects()) }
    }

    private fun sortedProjects(): List<ProjectRecord> =
        projectRecords.values.sortedWith(
            compareBy<ProjectRecord> { it.isCloudRemote }.thenBy { it.createdAtMs },
        )

    // ========================================================================
    // M1 Conversation archive / duplicate / environment persistence
    // ========================================================================

    fun toggleArchiveConversation(conversationId: String) {
        if (conversationId.isBlank()) return
        val existing = conversationRecords[conversationId] ?: return
        val nowArchived = !existing.isArchived
        conversationRecords[conversationId] = existing.copy(isArchived = nowArchived)
        persistConversations()

        val wasActive = activeLocalConversationId == conversationId
        if (wasActive && nowArchived) {
            // Archiving the active conversation must switch to another unarchived conversation
            // or start a fresh blank one.
            val fallback = conversationRecords.values
                .filterNot { it.id == conversationId || it.isArchived }
                .maxByOrNull { it.lastMessageAtEpochMs }
            if (fallback != null) {
                activateConversationRecord(fallback.id, keepTab = true)
            } else {
                startNewConversation()
            }
        } else {
            _uiState.update {
                it.copy(
                    conversations = sortedConversationSummaries(),
                    archivedConversationIds = conversationRecords.values
                        .filter { c -> c.isArchived }
                        .map { c -> c.id }
                        .toSet(),
                    bannerMessage = if (nowArchived) "已归档会话" else "已取消归档",
                )
            }
        }
    }

    fun duplicateConversation(conversationId: String, switchToCopy: Boolean = true) {
        if (conversationId.isBlank()) return
        val source = conversationRecords[conversationId] ?: return
        val now = clock()
        val newId = nextConversationId(now)
        val copy = duplicateConversation(source, newId, now)
        conversationRecords[newId] = copy
        persistConversations()

        if (switchToCopy) {
            activateConversationRecord(newId, keepTab = false)
        } else {
            _uiState.update { it.copy(conversations = sortedConversationSummaries()) }
        }
    }

    fun setExecutionEnvironment(environment: ExecutionEnvironment) {
        val currentId = activeLocalConversationId
        if (currentId != null && conversationRecords.containsKey(currentId)) {
            val existing = conversationRecords[currentId] ?: return
            conversationRecords[currentId] = existing.copy(environment = environment.name)
            persistConversations()
        }
        _uiState.update {
            it.copy(
                executionEnvironment = environment,
                conversations = sortedConversationSummaries(),
                bannerMessage = when (environment) {
                    ExecutionEnvironment.CLOUD_REMOTE_AGENT -> "执行环境已切换至云端 Linux (Remote Agent)"
                    ExecutionEnvironment.CUSTOM_SSH -> "执行环境已切换至自有 SSH 主机"
                    ExecutionEnvironment.LOCAL_SANDBOX -> "执行环境已切换至本地沙箱"
                },
            )
        }
    }

    /** Reuses the existing selection logic for a record known to be present in [conversationRecords]. */
    private fun activateConversationRecord(conversationId: String, keepTab: Boolean) {
        val target = conversationRecords[conversationId] ?: return
        snapshotOrPruneCurrentConversationLocked(leavingForId = conversationId)
        val restoredUsage = rehydrateConversationUsage(target)
        activeLocalConversationId = target.id
        activeRemoteConversationId = target.remoteConversationId
        tokenAccumulator.reset()
        archivedCumulativeUsage = restoredUsage.cumulativeUsage
        activeTurnSeq = maxOf(
            target.messages.maxOfOrNull { it.turnNumber } ?: 0,
            restoredUsage.turnHistory.maxOfOrNull { it.turnNumber } ?: 0,
        )
        turnCompleted = true
        _uiState.update { state ->
            state.copy(
                selectedTab = if (keepTab) state.selectedTab else AgyNavTab.CHAT,
                activeConversationId = activeLocalConversationId,
                conversationId = activeRemoteConversationId ?: conversationId,
                isTurnStreaming = false,
                messages = target.messages,
                stderrLines = emptyList(),
                cumulativeUsage = restoredUsage.cumulativeUsage,
                latestTurnMetrics = restoredUsage.latestTurnMetrics,
                turnHistory = restoredUsage.turnHistory,
                isTokenSheetVisible = false,
                conversations = sortedConversationSummaries(),
                archivedConversationIds = conversationRecords.values
                    .filter { it.isArchived }
                    .map { it.id }
                    .toSet(),
                bannerMessage = "已切换到会话：${target.title.ifBlank { "#${conversationId.take(8)}" }}",
            )
        }
        foregroundServiceController?.stopService()
        if (processManager.state.value is AgyProcessState.Running) {
            scope.launch { processManager.terminate() }
        }
    }

    fun requestExternalDirectory() {
        val callback = onRequestExternalDirectory
        if (callback == null) {
            _uiState.update {
                it.copy(workspaceError = "外部目录授权需由集成层接入 SAF（ACTION_OPEN_DOCUMENT_TREE）")
            }
            return
        }
        callback()
    }

    fun onPluginInstallSpecChange(value: String) {
        _uiState.update { it.copy(pluginInstallSpecInput = value, extensionNotice = null) }
    }

    fun installPlugin() {
        val spec = _uiState.value.pluginInstallSpecInput.trim()
        if (spec.isEmpty()) {
            _uiState.update { it.copy(extensionNotice = "请输入 plugin 或 plugin@marketplace 规格") }
            return
        }
        val parsed = AgyFormatters.parsePluginSpec(spec)
        if (parsed == null) {
            _uiState.update { it.copy(extensionNotice = "插件规格非法，格式：plugin 或 plugin@marketplace") }
            return
        }
        val (id, marketplace) = parsed
        val manager = pluginManager
        if (manager == null) {
            _uiState.update { state ->
                state.copy(
                    installedPlugins = (state.installedPlugins.filterNot { it.id == id } + PluginEntry(
                        id = id,
                        displayName = id,
                        version = "pending",
                        description = "从${marketplace?.let { "市场 $it " } ?: "默认市场 "}安装的插件（Phase 1 本地登记，待运行时接线）",
                        enabled = true,
                        marketplace = marketplace,
                    )).sortedBy { it.id },
                    pluginInstallSpecInput = "",
                    extensionNotice = "已安装插件 $spec",
                )
            }
            return
        }

        scope.launch {
            _uiState.update { it.copy(extensionNotice = null) }
            val target = marketplace?.let { "$id@$it" } ?: id
            manager.installPlugin(target).fold(
                onSuccess = {
                    _uiState.update { state ->
                        state.copy(
                            pluginInstallSpecInput = "",
                            installedPlugins = (state.installedPlugins.filterNot { it.id == id } + PluginEntry(
                                id = id,
                                displayName = id,
                                version = null,
                                description = "通过 libagy.so 安装的插件",
                                enabled = true,
                                marketplace = marketplace,
                            )).sortedBy { it.id },
                            extensionNotice = "已安装插件 $spec",
                        )
                    }
                    refreshPlugins()
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(extensionNotice = err.message ?: "安装插件 $spec 失败")
                    }
                },
            )
        }
    }

    fun setPluginEnabled(pluginId: String, enabled: Boolean) {
        val manager = pluginManager
        if (manager == null) {
            _uiState.update { state ->
                state.copy(
                    installedPlugins = state.installedPlugins.map {
                        if (it.id == pluginId) it.copy(enabled = enabled) else it
                    },
                    extensionNotice = "插件 $pluginId 已${if (enabled) "启用" else "停用"}（Phase 1 本地状态）",
                )
            }
            return
        }

        scope.launch {
            _uiState.update { it.copy(extensionNotice = null) }
            val result = if (enabled) manager.enablePlugin(pluginId) else manager.disablePlugin(pluginId)
            result.fold(
                onSuccess = {
                    _uiState.update { state ->
                        state.copy(
                            installedPlugins = state.installedPlugins.map {
                                if (it.id == pluginId) it.copy(enabled = enabled) else it
                            },
                            extensionNotice = "插件 $pluginId 已${if (enabled) "启用" else "停用"}",
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(extensionNotice = err.message ?: "插件 $pluginId 操作失败")
                    }
                },
            )
        }
    }

    fun uninstallPlugin(pluginId: String) {
        val manager = pluginManager
        if (manager == null) {
            _uiState.update { state ->
                state.copy(
                    installedPlugins = state.installedPlugins.filterNot { it.id == pluginId },
                    extensionNotice = "已卸载插件 $pluginId",
                )
            }
            return
        }

        scope.launch {
            _uiState.update { it.copy(extensionNotice = null) }
            manager.uninstallPlugin(pluginId).fold(
                onSuccess = {
                    _uiState.update { state ->
                        state.copy(
                            installedPlugins = state.installedPlugins.filterNot { it.id == pluginId },
                            extensionNotice = "已卸载插件 $pluginId",
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(extensionNotice = err.message ?: "卸载插件 $pluginId 失败")
                    }
                },
            )
        }
    }

    fun refreshPlugins() {
        val manager = pluginManager
        if (manager == null) {
            _uiState.update { state ->
                state.copy(
                    extensionNotice = "已刷新插件列表（共 ${state.installedPlugins.size} 个，Phase 1 为本地登记）",
                )
            }
            return
        }

        scope.launch {
            _uiState.update { it.copy(extensionNotice = null) }
            manager.listPlugins().fold(
                onSuccess = { plugins ->
                    val builtins = AgyUiState.DEFAULT_PLUGINS.filter { builtin ->
                        plugins.none { it.name == builtin.id }
                    }
                    val mapped = plugins.map { info ->
                        PluginEntry(
                            id = info.name,
                            displayName = info.name,
                            version = info.version,
                            description = info.description.orEmpty(),
                            enabled = info.enabled,
                        )
                    }
                    _uiState.update { state ->
                        state.copy(
                            installedPlugins = (builtins + mapped).sortedBy { it.id },
                            extensionNotice = "已刷新插件列表（共 ${mapped.size} 个来自 libagy.so）",
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(extensionNotice = err.message ?: "刷新插件列表失败")
                    }
                },
            )
        }
    }

    fun setTerminalSandboxEnabled(enabled: Boolean) {
        _uiState.update {
            it.copy(
                terminalSandboxEnabled = enabled,
                bannerMessage = if (enabled) "终端沙箱已开启 (--sandbox)" else "终端沙箱已关闭（高危，请谨慎）",
            )
        }
        persistSettings { it.copy(sandboxEnabled = enabled) }
    }

    fun requestLaunchForegroundService() {
        val callback = onLaunchForegroundService
        if (callback == null) {
            _uiState.update {
                it.copy(bannerMessage = "前台保活服务需由集成层装配控制器后开启")
            }
            return
        }
        callback()
    }

    // ========================================================================
    // Chat & Process Control
    // ========================================================================

    fun onComposerInputChange(text: String) {
        _uiState.update { it.copy(composerInput = text) }
    }

    fun sendMessage(overridePrompt: String? = null) {
        val rawPrompt = overridePrompt ?: _uiState.value.composerInput
        val trimmed = rawPrompt.trim()
        val stagedSnapshot = _uiState.value.stagedAttachments
        if (trimmed.isEmpty() && stagedSnapshot.isEmpty()) return

        scope.launch {
            sendMutex.withLock {
                if (_uiState.value.isTurnStreaming) return@withLock

                val attachmentsToSend = _uiState.value.stagedAttachments
                if (trimmed.isEmpty() && attachmentsToSend.isEmpty()) return@withLock

                val attachmentPrefix = if (attachmentsToSend.isNotEmpty()) {
                    effectiveAttachmentStager.buildPromptPrefix(attachmentsToSend)
                } else {
                    ""
                }
                val promptForEngine = buildString {
                    if (attachmentPrefix.isNotEmpty()) {
                        append(attachmentPrefix.trimEnd())
                        if (trimmed.isNotEmpty()) {
                            append("\n\n")
                        }
                    }
                    if (trimmed.isNotEmpty()) {
                        append(trimmed)
                    }
                }.trim()
                val displayText = trimmed.ifEmpty {
                    attachmentsToSend.joinToString(", ") { it.displayName }
                }

                val nextTurn = activeTurnSeq + 1
                activeTurnSeq = nextTurn
                turnCompleted = false

                val now = clock()
                val localConvId = ensureActiveConversationLocked(firstUserPrompt = displayText, nowEpochMs = now)

                val userMessage = ChatMessageItem.User(
                    id = nextMessageId("user"),
                    turnNumber = nextTurn,
                    text = displayText,
                    timestampEpochMs = now,
                )
                _uiState.update { state ->
                    state.copy(
                        selectedTab = AgyNavTab.CHAT,
                        activeConversationId = localConvId,
                        composerInput = if (overridePrompt == null) "" else state.composerInput,
                        isTurnStreaming = true,
                        messages = state.messages + userMessage,
                        conversations = sortedConversationSummaries(),
                        bannerMessage = null,
                    )
                }
                snapshotCurrentConversationLocked()

                if (_uiState.value.activeBrainRoute == ActiveBrainRoute.SECONDARY_API) {
                    launchSecondaryApiTurnLocked(
                        nextTurn = nextTurn,
                        promptForEngine = promptForEngine,
                        attachmentsToSend = attachmentsToSend,
                    )
                    return@withLock
                }

                val currentProcState = processManager.state.value
                if (currentProcState !is AgyProcessState.Running) {
                    val startResult = runCatching {
                        val config = buildProcessConfig(AgyLaunchMode.STREAM_JSON)
                        processManager.startSession(config).getOrThrow()
                    }
                    if (startResult.isFailure) {
                        val err = startResult.exceptionOrNull()?.message ?: "启动 agy 会话失败"
                        val authHint = if (_uiState.value.authState !is AuthState.Authenticated) {
                            "（当前未完成账号认证，请先前往设置页配置 Google 登录或 Gemini API Key / 代理）"
                        } else {
                            ""
                        }
                        _uiState.update { state ->
                            state.copy(
                                isTurnStreaming = false,
                                composerInput = if (overridePrompt == null && state.composerInput.isBlank()) {
                                    trimmed
                                } else {
                                    state.composerInput
                                },
                                messages = state.messages + ChatMessageItem.SystemNotice(
                                    id = nextMessageId("start-err"),
                                    turnNumber = nextTurn,
                                    title = "会话启动失败",
                                    detail = "$err$authHint",
                                    isError = true,
                                    timestampEpochMs = clock(),
                                ),
                            )
                        }
                        turnCompleted = true
                        snapshotCurrentConversationLocked()
                        return@withLock
                    }
                }

                foregroundServiceController?.syncState(
                    ForegroundServiceState.StreamingTurn(
                        turnNumber = nextTurn,
                        summary = displayText.take(40),
                    ),
                )

                val ndjsonLine = StreamJsonCodec.encodeUserPrompt(promptForEngine)
                val writeResult = runCatching {
                    processManager.writeStdinLine(ndjsonLine).getOrThrow()
                }
                if (writeResult.isFailure) {
                    val err = writeResult.exceptionOrNull()?.message ?: "写入消息失败"
                    _uiState.update { state ->
                        state.copy(
                            isTurnStreaming = false,
                            messages = state.messages + ChatMessageItem.SystemNotice(
                                id = nextMessageId("write-err"),
                                turnNumber = nextTurn,
                                title = "发送失败",
                                detail = err,
                                isError = true,
                                timestampEpochMs = clock(),
                            ),
                        )
                    }
                    foregroundServiceController?.syncState(ForegroundServiceState.ActiveIdle)
                    turnCompleted = true
                    snapshotCurrentConversationLocked()
                } else if (attachmentsToSend.isNotEmpty()) {
                    val sentIds = attachmentsToSend.map { it.id }.toSet()
                    _uiState.update { state ->
                        state.copy(
                            stagedAttachments = state.stagedAttachments.filterNot { it.id in sentIds },
                        )
                    }
                }
            }
        }
    }

    fun interruptCurrentTurn() {
        val secondaryJob = activeSecondaryTurnJob
        if (secondaryJob != null && secondaryJob.isActive) {
            secondaryJob.cancel()
            activeSecondaryTurnJob = null
            _uiState.update { state ->
                state.copy(
                    isTurnStreaming = false,
                    messages = stopStreamingMarkers(state.messages),
                )
            }
            turnCompleted = true
            snapshotCurrentConversationLocked()
            foregroundServiceController?.syncState(ForegroundServiceState.ActiveIdle)
            return
        }
        scope.launch {
            val result = processManager.interruptTurn()
            _uiState.update { state ->
                state.copy(
                    isTurnStreaming = false,
                    messages = stopStreamingMarkers(state.messages) + if (result.isFailure) {
                        listOf(
                            ChatMessageItem.SystemNotice(
                                id = nextMessageId("int-err"),
                                turnNumber = activeTurnSeq.coerceAtLeast(1),
                                title = "中断请求失败",
                                detail = result.exceptionOrNull()?.message ?: "未知错误",
                                isError = true,
                                timestampEpochMs = clock(),
                            ),
                        )
                    } else {
                        emptyList()
                    },
                )
            }
            foregroundServiceController?.syncState(ForegroundServiceState.ActiveIdle)
        }
    }

    fun terminateSession() {
        activeSecondaryTurnJob?.cancel()
        activeSecondaryTurnJob = null
        scope.launch {
            processManager.terminate()
            _uiState.update { state ->
                state.copy(
                    isTurnStreaming = false,
                    messages = stopStreamingMarkers(state.messages),
                )
            }
            foregroundServiceController?.stopService()
        }
    }

    fun startNewConversation() {
        val currentId = activeLocalConversationId
        val currentRecord = currentId?.let { conversationRecords[it] }
        if (
            currentId != null &&
            currentRecord != null &&
            _uiState.value.messages.isEmpty() &&
            currentRecord.messages.isEmpty() &&
            !currentRecord.isPinned &&
            !currentRecord.isArchived
        ) {
            _uiState.update { state ->
                state.copy(
                    selectedTab = AgyNavTab.CHAT,
                    activeConversationId = currentId,
                    isTokenSheetVisible = false,
                    conversations = sortedConversationSummaries(),
                )
            }
            return
        }
        snapshotCurrentConversationLocked()
        val now = clock()
        val newId = nextConversationId(now)
        val fresh = StoredConversation(
            id = newId,
            remoteConversationId = null,
            title = "新对话",
            lastMessageAtEpochMs = now,
            messages = emptyList(),
        )
        conversationRecords[newId] = fresh
        activeLocalConversationId = newId
        activeRemoteConversationId = null
        persistConversations()

        tokenAccumulator.reset()
        archivedCumulativeUsage = TokenUsage.ZERO
        activeTurnSeq = 0
        turnCompleted = true
        _uiState.update { state ->
            state.copy(
                selectedTab = AgyNavTab.CHAT,
                activeConversationId = newId,
                conversationId = null,
                sessionCwd = null,
                sessionTools = emptyList(),
                isTurnStreaming = false,
                messages = emptyList(),
                stderrLines = emptyList(),
                cumulativeUsage = TokenUsage.ZERO,
                latestTurnMetrics = null,
                turnHistory = emptyList(),
                isTokenSheetVisible = false,
                conversations = sortedConversationSummaries(),
            )
        }
        foregroundServiceController?.stopService()
        if (processManager.state.value is AgyProcessState.Running) {
            scope.launch { processManager.terminate() }
        }
    }

    fun selectModel(model: String) {
        val trimmed = model.trim()
        if (trimmed.isEmpty()) return
        val parsedEffort = ModelCatalogMapper.extractFamilyAndEffort(trimmed).second
        val isKnownFamily = ModelCatalogMapper.supportedEffortsForModel(trimmed).isNotEmpty()
        // Pure-element / known-family selections are resolved through the catalog mapper so the
        // persisted slug and effort never conflict; unknown custom slugs stay verbatim.
        val resolved = if (isKnownFamily) {
            ModelCatalogMapper.resolveModelId(
                family = trimmed,
                effort = parsedEffort ?: _uiState.value.selectedEffort,
                availableIds = _uiState.value.availableModels,
            ).takeIf { it.isNotBlank() } ?: trimmed
        } else {
            trimmed
        }
        val effectiveEffort = if (isKnownFamily) {
            ModelCatalogMapper.extractFamilyAndEffort(resolved).second
                ?: parsedEffort
                ?: _uiState.value.selectedEffort
        } else {
            parsedEffort ?: _uiState.value.selectedEffort
        }
        _uiState.update { state ->
            val known = if (resolved in state.availableModels) {
                state.availableModels
            } else {
                listOf(resolved) + state.availableModels
            }
            state.copy(
                selectedModel = resolved,
                selectedEffort = effectiveEffort,
                availableModels = known,
                bannerMessage = if (state.processState is AgyProcessState.Running) {
                    "已选择模型 ${AgyFormatters.formatModelDisplayName(resolved)}，开启新会话或重启会话后生效"
                } else {
                    null
                },
            )
        }
        persistSettings { settings ->
            settings.copy(
                selectedModel = resolved,
                reasoningEffort = effectiveEffort,
            )
        }
    }

    fun selectEffort(effort: ReasoningEffort) {
        var resolvedModelForPersist: String? = null
        _uiState.update { state ->
            val hasSuffix = ModelCatalogMapper.hasEffortSuffix(state.selectedModel)
            val resolvedModel = if (hasSuffix) {
                // Reuse the catalog mapper to rewrite the family suffix cleanly (e.g. -medium -> -low).
                val family = ModelCatalogMapper.extractFamilyAndEffort(state.selectedModel).first
                ModelCatalogMapper.resolveModelId(
                    family = family,
                    effort = effort,
                    availableIds = emptyList(),
                ).takeIf { it.isNotBlank() } ?: state.selectedModel
            } else {
                // Unsuffixed models (e.g. custom IDs) keep their model and only change effort.
                state.selectedModel
            }
            resolvedModelForPersist = resolvedModel
            val updatedAvailable = if (resolvedModel in state.availableModels) {
                state.availableModels
            } else {
                listOf(resolvedModel) + state.availableModels
            }
            state.copy(
                selectedEffort = effort,
                selectedModel = resolvedModel,
                availableModels = updatedAvailable,
            )
        }
        val persistedModel = resolvedModelForPersist
        persistSettings { settings ->
            if (persistedModel != null && persistedModel != settings.selectedModel) {
                settings.copy(
                    reasoningEffort = effort,
                    selectedModel = persistedModel,
                )
            } else {
                settings.copy(reasoningEffort = effort)
            }
        }
    }

    fun selectPermissionMode(mode: AgyPermissionMode) {
        val harnessMode = AgyProcessConfigMapper.toHarnessMode(mode)
        _uiState.update {
            it.copy(
                selectedPermissionMode = mode,
                selectedHarnessMode = harnessMode,
                selectedPermissionPreset = AgentPermissionPreset.fromContractMode(mode),
            )
        }
        val executionMode = when (mode) {
            AgyPermissionMode.REQUEST_REVIEW -> ExecutionMode.REQUEST_REVIEW
            AgyPermissionMode.PROCEED_IN_SANDBOX -> ExecutionMode.ACCEPT_EDITS
            AgyPermissionMode.STRICT -> ExecutionMode.PLAN
        }
        persistSettings {
            it.copy(
                executionMode = executionMode,
                harnessMode = harnessMode,
            )
        }
    }

    fun refreshModels() {
        if (_uiState.value.isRefreshingModels) return
        scope.launch {
            _uiState.update { it.copy(isRefreshingModels = true) }
            val config = buildProcessConfig(AgyLaunchMode.ONE_SHOT)
            val result = processManager.runOneShot(config, listOf("models"))
            result.fold(
                onSuccess = { stdout ->
                    val parsed = AgyFormatters.parseModelListOutput(stdout)
                    _uiState.update { state ->
                        if (parsed.isNotEmpty()) {
                            state.copy(
                                isRefreshingModels = false,
                                availableModels = parsed,
                                selectedModel = if (state.selectedModel in parsed) {
                                    state.selectedModel
                                } else {
                                    parsed.first()
                                },
                                bannerMessage = "已刷新 ${parsed.size} 个可用模型",
                            )
                        } else {
                            state.copy(
                                isRefreshingModels = false,
                                bannerMessage = "未解析到额外模型列表，保留默认列表",
                            )
                        }
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isRefreshingModels = false,
                            bannerMessage = "刷新模型列表失败: ${err.message ?: "未知错误"}",
                        )
                    }
                },
            )
        }
    }

    fun openTokenDetailsSheet() {
        _uiState.update { it.copy(isTokenSheetVisible = true) }
        refreshAccountQuota(force = false)
    }

    fun dismissTokenDetailsSheet() {
        _uiState.update { it.copy(isTokenSheetVisible = false) }
    }

    fun openTokenAnalyticsScreen() {
        _uiState.update {
            it.copy(
                isTokenSheetVisible = false,
                selectedTab = AgyNavTab.TOKEN_ANALYTICS,
                activeAuxiliaryPane = AuxiliaryPaneType.NONE,
            )
        }
        refreshTokenAnalytics()
        refreshAccountQuota(force = false)
    }

    fun refreshTokenAnalytics() {
        val state = _uiState.value
        val activeId = activeLocalConversationId
        val activeSnapshot = if (activeId != null && state.messages.isNotEmpty()) {
            val existing = conversationRecords[activeId]
            val activeModel = if (state.activeBrainRoute == ActiveBrainRoute.SECONDARY_API) {
                state.activeSecondaryApiProfile?.modelId?.takeIf { it.isNotBlank() } ?: state.selectedModel
            } else {
                state.selectedModel
            }
            StoredConversation(
                id = activeId,
                remoteConversationId = activeRemoteConversationId ?: existing?.remoteConversationId,
                title = existing?.title?.takeIf { it.isNotBlank() } ?: "新对话",
                lastMessageAtEpochMs = state.messages.lastOrNull()?.timestampEpochMs
                    ?: existing?.lastMessageAtEpochMs
                    ?: clock(),
                messages = stopStreamingMarkers(state.messages),
                cumulativeUsage = state.cumulativeUsage,
                turnHistory = state.turnHistory,
                isPinned = existing?.isPinned ?: false,
                hasError = existing?.hasError ?: false,
                projectId = existing?.projectId ?: StoredConversation.DEFAULT_PROJECT_ID,
                isArchived = existing?.isArchived ?: false,
                environment = existing?.environment ?: StoredConversation.DEFAULT_ENVIRONMENT,
                modelSlug = activeModel,
                brainRoute = state.activeBrainRoute.name,
            )
        } else {
            null
        }
        val allConversations = buildList {
            if (activeSnapshot != null) {
                add(activeSnapshot)
            }
            for ((id, conv) in conversationRecords) {
                if (id != activeSnapshot?.id) {
                    add(conv)
                }
            }
        }
        val projectsSnapshot = projectRecords.values.toList()
        val defaultModel = state.selectedModel

        _uiState.update { it.copy(isRefreshingAnalytics = true) }
        scope.launch {
            val snapshot = withContext(ioDispatcher) {
                tokenAnalyticsRepository.aggregate(
                    conversations = allConversations,
                    projects = projectsSnapshot,
                    defaultModelSlug = defaultModel,
                )
            }
            _uiState.update {
                it.copy(
                    tokenAnalytics = snapshot,
                    isRefreshingAnalytics = false,
                )
            }
        }
    }

    private fun loadInitialCachedQuota() {
        val repo = accountQuotaRepository ?: return
        scope.launch {
            val cached = withContext(ioDispatcher) { repo.loadCachedQuota() } ?: return@launch
            _uiState.update { current ->
                if (current.accountQuota == null) {
                    current.copy(accountQuota = cached)
                } else {
                    current
                }
            }
        }
    }

    fun refreshAccountQuota(force: Boolean = true) {
        val repo = accountQuotaRepository ?: return
        val currentState = _uiState.value
        if (currentState.isRefreshingQuota) return
        if (!force) {
            if (currentState.authState !is AuthState.Authenticated) return
            val nowMs = clock()
            if (lastQuotaRefreshEpochMs != Long.MIN_VALUE &&
                nowMs - lastQuotaRefreshEpochMs < QUOTA_REFRESH_DEBOUNCE_MS
            ) {
                return
            }
        }

        lastQuotaRefreshEpochMs = clock()
        _uiState.update {
            it.copy(
                isRefreshingQuota = true,
                quotaErrorMessage = if (force) null else it.quotaErrorMessage,
            )
        }
        scope.launch {
            val fetchResult = withContext(ioDispatcher) {
                repo.fetchOrFallbackToCache()
            }
            _uiState.update { state ->
                state.copy(
                    accountQuota = fetchResult.snapshot ?: state.accountQuota,
                    isRefreshingQuota = false,
                    quotaErrorMessage = fetchResult.errorMessage,
                )
            }
        }
    }

    fun openModelSheet() {
        _uiState.update { it.copy(isModelSheetVisible = true) }
    }

    fun dismissModelSheet() {
        _uiState.update { it.copy(isModelSheetVisible = false) }
    }

    // ========================================================================
    // Authentication & Proxy Settings
    // ========================================================================

    fun refreshAuthStatus() {
        scope.launch {
            val status = authManager.refreshStatus()
            _uiState.update { it.copy(authState = status) }
            if (status is AuthState.Authenticated) {
                refreshAccountQuota(force = false)
            }
        }
    }

    fun refreshBinaryStatus() {
        val locator = binaryLocator ?: return
        val result = locator.resolveBinaryPath()
        _uiState.update { state ->
            result.fold(
                onSuccess = { path ->
                    state.copy(
                        binaryPath = path,
                        binaryAvailable = true,
                        binaryDiagnosticError = null,
                    )
                },
                onFailure = { err ->
                    state.copy(
                        binaryPath = null,
                        binaryAvailable = false,
                        binaryDiagnosticError = err.message ?: "未检测到 libagy.so",
                    )
                },
            )
        }
    }

    // ========================================================================
    // M1 Engine Runtime Controller (floating orb / terminal / remote control)
    // ========================================================================

    fun restartEngine() {
        val engine = engineRuntimeController ?: run {
            terminateSession()
            _uiState.update {
                it.copy(bannerMessage = "已请求重启本地引擎（未装配 EngineRuntimeController）")
            }
            return
        }
        scope.launch {
            val result = engine.restartEngine()
            _uiState.update {
                it.copy(
                    bannerMessage = result.fold(
                        onSuccess = { it },
                        onFailure = { err -> "引擎重启失败：${err.message ?: "未知错误"}" },
                    ),
                )
            }
        }
    }

    fun sendEngineTerminalCommand(command: String) {
        val engine = engineRuntimeController ?: run {
            _uiState.update { it.copy(bannerMessage = "引擎终端未装配 EngineRuntimeController") }
            return
        }
        scope.launch {
            val result = engine.runTerminalCommand(command)
            if (result.isFailure) {
                _uiState.update {
                    it.copy(bannerMessage = "终端命令失败：${result.exceptionOrNull()?.message ?: "未知错误"}")
                }
            }
        }
    }

    fun clearEngineTerminalLogs() {
        engineRuntimeController?.clearTerminalLogs()
    }

    fun toggleRemoteControl(deviceName: String) {
        val engine = engineRuntimeController ?: run {
            _uiState.update { it.copy(bannerMessage = "Remote Control 未装配 EngineRuntimeController") }
            return
        }
        scope.launch {
            val currentlyRunning = engine.remoteControlFlow.value.isRunning
            val result = if (currentlyRunning) {
                engine.stopRemoteControl()
            } else {
                engine.startRemoteControl(deviceName)
            }
            _uiState.update {
                it.copy(
                    bannerMessage = result.fold(
                        onSuccess = { state ->
                            if (state.isRunning) "Remote Control 已启动 · ${state.statusText}" else "Remote Control 已停止"
                        },
                        onFailure = { err -> "Remote Control 操作失败：${err.message ?: "未知错误"}" },
                    ),
                )
            }
        }
    }

    fun refreshRemoteControlStatus() {
        val engine = engineRuntimeController ?: return
        scope.launch { engine.refreshRemoteControlStatus() }
    }

    fun startPkceLogin() {
        if (_uiState.value.authBusy) return
        scope.launch {
            _uiState.update {
                it.copy(
                    authBusy = true,
                    authErrorMessage = null,
                    authStatusMessage = null,
                )
            }
            val result = authManager.startPkceLogin()
            result.fold(
                onSuccess = { authUrl ->
                    _uiState.update {
                        it.copy(
                            authBusy = false,
                            pendingBrowserAuthUrl = authUrl,
                            authStatusMessage = "已启动 agy acp --login，请在浏览器完成 Google 授权并粘贴回调码",
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            authBusy = false,
                            authErrorMessage = err.message ?: "启动 PKCE 登录失败",
                        )
                    }
                },
            )
        }
    }

    fun consumePendingBrowserAuthUrl() {
        _uiState.update { it.copy(pendingBrowserAuthUrl = null) }
    }

    fun onPkceCodeInputChange(value: String) {
        _uiState.update { it.copy(pkceCodeInput = value, authErrorMessage = null) }
    }

    fun submitPkceAuthorizationCode() {
        val code = _uiState.value.pkceCodeInput.trim()
        if (code.isEmpty()) {
            _uiState.update { it.copy(authErrorMessage = "请先粘贴授权码或完整回调 URL") }
            return
        }
        scope.launch {
            _uiState.update {
                it.copy(
                    authBusy = true,
                    authErrorMessage = null,
                    authStatusMessage = null,
                )
            }
            val result = authManager.submitPkceAuthorizationCode(code)
            result.fold(
                onSuccess = { newState ->
                    _uiState.update {
                        it.copy(
                            authBusy = false,
                            authState = newState,
                            pkceCodeInput = "",
                            pendingBrowserAuthUrl = null,
                            authStatusMessage = "Google PKCE 授权成功",
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            authBusy = false,
                            authErrorMessage = err.message ?: "授权码校验失败",
                        )
                    }
                },
            )
        }
    }

    fun cancelPkceLogin() {
        scope.launch {
            authManager.cancelPkceLogin()
            _uiState.update {
                it.copy(
                    authBusy = false,
                    pkceCodeInput = "",
                    pendingBrowserAuthUrl = null,
                    authStatusMessage = "已取消 PKCE 登录",
                )
            }
        }
    }

    fun saveGeminiApiKey(rawApiKey: String) {
        val trimmed = rawApiKey.trim()
        if (trimmed.isEmpty()) {
            _uiState.update { it.copy(authErrorMessage = "API Key 不能为空") }
            return
        }
        scope.launch {
            _uiState.update {
                it.copy(
                    authBusy = true,
                    authErrorMessage = null,
                    authStatusMessage = null,
                )
            }
            val chars = trimmed.toCharArray()
            val result = try {
                authManager.saveApiKey(chars)
            } finally {
                chars.fill('\u0000')
            }
            result.fold(
                onSuccess = { newState ->
                    _uiState.update {
                        it.copy(
                            authBusy = false,
                            authState = newState,
                            authStatusMessage = "API Key 已安全加密保存（Android Keystore）",
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            authBusy = false,
                            authErrorMessage = err.message ?: "保存 API Key 失败",
                        )
                    }
                },
            )
        }
    }

    fun clearCredentials() {
        scope.launch {
            _uiState.update { it.copy(authBusy = true, authErrorMessage = null) }
            val result = authManager.clearCredentials()
            result.fold(
                onSuccess = {
                    val refreshed = authManager.refreshStatus()
                    _uiState.update {
                        it.copy(
                            authBusy = false,
                            authState = refreshed,
                            pkceCodeInput = "",
                            authStatusMessage = "已清除本地认证凭据",
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            authBusy = false,
                            authErrorMessage = err.message ?: "清除凭据失败",
                        )
                    }
                },
            )
        }
    }

    fun updateProxyConfig(newConfig: ProxyConfig) {
        if (newConfig.enabled) {
            if (!AgyFormatters.isValidProxyUrl(newConfig.httpProxy) ||
                !AgyFormatters.isValidProxyUrl(newConfig.httpsProxy)
            ) {
                _uiState.update {
                    it.copy(
                        proxyValidationError = "代理 URL 格式无效，请使用 http://、https:// 或 socks5:// 协议并包含主机名",
                        proxySavedMessage = null,
                    )
                }
                return
            }
            if (newConfig.httpProxy.isBlank() && newConfig.httpsProxy.isBlank()) {
                _uiState.update {
                    it.copy(
                        proxyValidationError = "启用代理时请至少填写 HTTP 或 HTTPS 代理地址",
                        proxySavedMessage = null,
                    )
                }
                return
            }
        }
        _uiState.update {
            it.copy(
                proxyConfig = newConfig.copy(
                    httpProxy = newConfig.httpProxy.trim(),
                    httpsProxy = newConfig.httpsProxy.trim(),
                    noProxy = newConfig.noProxy.trim(),
                ),
                proxyValidationError = null,
                proxySavedMessage = if (newConfig.enabled) {
                    "已保存代理配置，将在下次启动 agy 会话或登录时注入环境变量"
                } else {
                    "已关闭代理配置"
                },
            )
        }
        persistSettings {
            it.copy(httpProxy = if (newConfig.enabled) newConfig.httpProxy.trim() else "")
        }
    }

    // ========================================================================
    // Workspace Sandbox Browser
    // ========================================================================

    fun selectOrCreateWorkspace(displayName: String, rootPath: String) {
        val name = displayName.trim()
        val path = rootPath.trim()
        if (name.isEmpty() || path.isEmpty()) {
            _uiState.update { it.copy(workspaceError = "工作区名称和路径不能为空") }
            return
        }
        scope.launch {
            _uiState.update { it.copy(isWorkspaceLoading = true, workspaceError = null) }
            val result = workspaceSandbox.createOrSelectWorkspace(name, path)
            result.fold(
                onSuccess = { profile ->
                    _uiState.update {
                        it.copy(
                            activeWorkspace = profile,
                            currentRelativeDir = "",
                            selectedFilePreview = null,
                            isWorkspaceLoading = false,
                            workspaceError = null,
                        )
                    }
                    refreshWorkspaceEntries()
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isWorkspaceLoading = false,
                            workspaceError = err.message ?: "切换工作区失败",
                        )
                    }
                },
            )
        }
    }

    fun refreshWorkspaceEntries() {
        val workspace = workspaceSandbox.activeWorkspace.value ?: _uiState.value.activeWorkspace
        if (workspace == null) {
            _uiState.update {
                it.copy(
                    workspaceEntries = emptyList(),
                    isWorkspaceLoading = false,
                )
            }
            return
        }

        val currentRel = _uiState.value.currentRelativeDir
        val candidatePath = if (currentRel.isBlank()) {
            workspace.rootPath
        } else {
            File(workspace.rootPath, currentRel).path
        }

        scope.launch {
            _uiState.update { it.copy(isWorkspaceLoading = true, workspaceError = null) }
            when (val validation = workspaceSandbox.validatePath(candidatePath, workspace.rootPath)) {
                is PathValidationResult.Denied -> {
                    _uiState.update {
                        it.copy(
                            isWorkspaceLoading = false,
                            workspaceEntries = emptyList(),
                            workspaceError = "路径被沙箱拦截 (${validation.reason.name}): ${validation.requestedPath}",
                        )
                    }
                }

                is PathValidationResult.Allowed -> {
                    val entriesResult = withContext(ioDispatcher) {
                        runCatching {
                            val dir = File(validation.canonicalPath)
                            if (!dir.exists() || !dir.isDirectory) {
                                emptyList()
                            } else {
                                val children = dir.listFiles()?.toList().orEmpty()
                                children.mapNotNull { child ->
                                    val childValidation = workspaceSandbox.validatePath(
                                        child.absolutePath,
                                        workspace.rootPath,
                                    )
                                    if (childValidation is PathValidationResult.Allowed) {
                                        WorkspaceFileEntry(
                                            name = child.name,
                                            relativePath = childValidation.relativePath,
                                            isDirectory = child.isDirectory,
                                            sizeBytes = if (child.isDirectory) 0L else child.length(),
                                            lastModifiedEpochMs = child.lastModified(),
                                        )
                                    } else {
                                        null
                                    }
                                }.sortedWith(
                                    compareByDescending<WorkspaceFileEntry> { it.isDirectory }
                                        .thenBy { it.name.lowercase() },
                                )
                            }
                        }
                    }
                    entriesResult.fold(
                        onSuccess = { list ->
                            _uiState.update {
                                it.copy(
                                    currentRelativeDir = validation.relativePath,
                                    workspaceEntries = list,
                                    isWorkspaceLoading = false,
                                    workspaceError = null,
                                )
                            }
                        },
                        onFailure = { err ->
                            _uiState.update {
                                it.copy(
                                    isWorkspaceLoading = false,
                                    workspaceError = err.message ?: "读取工作区目录失败",
                                )
                            }
                        },
                    )
                }
            }
        }
    }

    fun openDirectory(relativePath: String) {
        val workspace = workspaceSandbox.activeWorkspace.value ?: _uiState.value.activeWorkspace ?: return
        val candidate = if (relativePath.isBlank()) workspace.rootPath else File(workspace.rootPath, relativePath).path
        when (val validation = workspaceSandbox.validatePath(candidate, workspace.rootPath)) {
            is PathValidationResult.Denied -> {
                _uiState.update {
                    it.copy(workspaceError = "拒绝越权目录 (${validation.reason.name})")
                }
            }

            is PathValidationResult.Allowed -> {
                _uiState.update {
                    it.copy(
                        currentRelativeDir = validation.relativePath,
                        selectedFilePreview = null,
                        workspaceError = null,
                    )
                }
                refreshWorkspaceEntries()
            }
        }
    }

    fun navigateDirectoryUp() {
        val current = _uiState.value.currentRelativeDir.trim('/', '\\')
        if (current.isEmpty()) return
        val parent = current.substringBeforeLast('/', missingDelimiterValue = "")
        openDirectory(parent)
    }

    fun previewFile(relativePath: String) {
        val workspace = workspaceSandbox.activeWorkspace.value ?: _uiState.value.activeWorkspace
        if (workspace == null) {
            _uiState.update { it.copy(workspaceError = "尚未选择活动工作区") }
            return
        }
        val candidate = File(workspace.rootPath, relativePath).path
        scope.launch {
            when (val validation = workspaceSandbox.validatePath(candidate, workspace.rootPath)) {
                is PathValidationResult.Denied -> {
                    _uiState.update {
                        it.copy(
                            workspaceError = "沙箱禁止读取该文件 (${validation.reason.name})",
                            selectedFilePreview = null,
                        )
                    }
                }

                is PathValidationResult.Allowed -> {
                    val preview = withContext(ioDispatcher) {
                        readFilePreviewSafe(
                            file = File(validation.canonicalPath),
                            relativePath = validation.relativePath,
                        )
                    }
                    _uiState.update {
                        it.copy(
                            selectedFilePreview = preview,
                            workspaceError = preview.errorMessage,
                        )
                    }
                }
            }
        }
    }

    fun dismissFilePreview() {
        _uiState.update { it.copy(selectedFilePreview = null) }
    }

    fun createWorkspaceEntry(
        name: String,
        isDirectory: Boolean,
        initialContent: String = "",
    ) {
        val workspace = workspaceSandbox.activeWorkspace.value ?: _uiState.value.activeWorkspace
        if (workspace == null) {
            _uiState.update { it.copy(workspaceError = "请先创建或选择工作区") }
            return
        }
        if (workspace.isReadOnly) {
            _uiState.update { it.copy(workspaceError = "当前工作区为只读模式，无法新建文件或目录") }
            return
        }
        val trimmedName = name.trim()
        if (!isValidEntryName(trimmedName)) {
            _uiState.update { it.copy(workspaceError = "非法名称：不可为空、包含路径分隔符或 '.' / '..'") }
            return
        }

        val currentRel = _uiState.value.currentRelativeDir
        val parentFile = if (currentRel.isBlank()) {
            File(workspace.rootPath)
        } else {
            File(workspace.rootPath, currentRel)
        }
        val targetFile = File(parentFile, trimmedName)

        scope.launch {
            when (val validation = workspaceSandbox.validatePath(targetFile.path, workspace.rootPath)) {
                is PathValidationResult.Denied -> {
                    _uiState.update {
                        it.copy(workspaceError = "路径校验失败 (${validation.reason.name})")
                    }
                }

                is PathValidationResult.Allowed -> {
                    val createResult = withContext(ioDispatcher) {
                        runCatching {
                            val resolved = File(validation.canonicalPath)
                            if (resolved.exists()) {
                                error("目标已存在: ${validation.relativePath}")
                            }
                            if (isDirectory) {
                                check(resolved.mkdirs()) { "创建目录失败: ${validation.relativePath}" }
                            } else {
                                resolved.parentFile?.mkdirs()
                                resolved.writeText(initialContent, StandardCharsets.UTF_8)
                            }
                        }
                    }
                    createResult.fold(
                        onSuccess = { refreshWorkspaceEntries() },
                        onFailure = { err ->
                            _uiState.update {
                                it.copy(workspaceError = err.message ?: "新建操作失败")
                            }
                        },
                    )
                }
            }
        }
    }

    // ========================================================================
    // Workspace Trash / Undo (Phase 2-A)
    // ========================================================================

    fun openWorkspaceTrash() {
        val manager = workspaceSandboxManager ?: run {
            _uiState.update { it.copy(bannerMessage = "工作区回收站待后端接入") }
            return
        }
        val workspace = workspaceSandbox.activeWorkspace.value ?: _uiState.value.activeWorkspace
        if (workspace == null) {
            _uiState.update { it.copy(bannerMessage = "尚未选择活动工作区") }
            return
        }
        scope.launch {
            manager.listTrashBatches(workspace.rootPath).fold(
                onSuccess = { batches ->
                    val summary = if (batches.isEmpty()) {
                        "回收站为空，暂无历史删除快照"
                    } else {
                        "回收站有 ${batches.size} 个历史删除批次，点击「撤销修改」恢复最近一次"
                    }
                    _uiState.update { it.copy(bannerMessage = summary) }
                },
                onFailure = { err ->
                    _uiState.update { it.copy(bannerMessage = err.message ?: "读取回收站失败") }
                },
            )
        }
    }

    fun undoWorkspaceChange() {
        val manager = workspaceSandboxManager ?: run {
            _uiState.update { it.copy(bannerMessage = "工作区撤销修改待后端接入") }
            return
        }
        val workspace = workspaceSandbox.activeWorkspace.value ?: _uiState.value.activeWorkspace
        if (workspace == null) {
            _uiState.update { it.copy(bannerMessage = "尚未选择活动工作区") }
            return
        }
        scope.launch {
            val batchesResult = manager.listTrashBatches(workspace.rootPath)
            if (batchesResult.isFailure) {
                _uiState.update {
                    it.copy(bannerMessage = batchesResult.exceptionOrNull()?.message ?: "读取回收站失败")
                }
                return@launch
            }
            val latest = batchesResult.getOrThrow().firstOrNull()
            if (latest == null) {
                _uiState.update { it.copy(bannerMessage = "回收站为空，无可撤销的修改") }
                return@launch
            }
            manager.undoTrashBatch(batchId = latest.batchId, workspaceRoot = workspace.rootPath).fold(
                onSuccess = { result ->
                    refreshWorkspaceEntries()
                    _uiState.update {
                        it.copy(
                            bannerMessage = "已撤销 ${result.restoredPaths.size} 个文件/目录的修改",
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(bannerMessage = err.message ?: "撤销修改失败")
                    }
                },
            )
        }
    }

    // ========================================================================
    // Permission Gate (Fail-Closed)
    // ========================================================================

    fun approvePermissionOnce(requestId: String) {
        submitPermissionDecision(
            requestId = requestId,
            approved = true,
            scope = PermissionDecisionScope.ALLOW_ONCE,
            reason = "Approved once by user",
        )
    }

    fun approvePermissionForSession(requestId: String) {
        submitPermissionDecision(
            requestId = requestId,
            approved = true,
            scope = PermissionDecisionScope.ALLOW_FOR_SESSION,
            reason = "Approved for session by user",
        )
    }

    fun denyPermission(
        requestId: String,
        forSession: Boolean = false,
        reason: String = "Denied by user",
    ) {
        submitPermissionDecision(
            requestId = requestId,
            approved = false,
            scope = if (forSession) {
                PermissionDecisionScope.DENY_FOR_SESSION
            } else {
                PermissionDecisionScope.DENY_ONCE
            },
            reason = reason,
        )
    }

    fun clearSessionPermissionRules() {
        scope.launch {
            permissionGate.clearSessionRules()
        }
    }

    private fun submitPermissionDecision(
        requestId: String,
        approved: Boolean,
        scope: PermissionDecisionScope,
        reason: String?,
    ) {
        this.scope.launch {
            permissionGate.submitDecision(
                PermissionDecision(
                    requestId = requestId,
                    approved = approved,
                    scope = scope,
                    decidedAtEpochMs = clock(),
                    reason = reason,
                ),
            )
        }
    }

    // ========================================================================
    // Phase 2 MCP Extensions (Safe Default Off)
    // ========================================================================

    fun toggleSshMcp(enabled: Boolean) {
        scope.launch {
            if (!enabled) {
                sshMcp.stop()
                _uiState.update {
                    it.copy(
                        sshOptInEnabled = false,
                        extensionNotice = "SSH 云端 Linux MCP 已保持关闭",
                    )
                }
                return@launch
            }
            if (sshMcp.status.value == McpServerStatus.READY_STUB) {
                _uiState.update {
                    it.copy(
                        sshOptInEnabled = false,
                        extensionNotice = "SSH 云端 Linux MCP 属于 Phase 2 预留能力，Phase 1 安全默认关闭（仅保留空桩契约）",
                    )
                }
                return@launch
            }
            val result = sshMcp.start()
            _uiState.update {
                it.copy(
                    sshOptInEnabled = result.isSuccess && sshMcp.status.value == McpServerStatus.RUNNING,
                    extensionNotice = result.exceptionOrNull()?.message ?: "已更新 SSH MCP 状态",
                )
            }
        }
    }

    fun toggleDeviceMcp(enabled: Boolean) {
        scope.launch {
            if (!enabled) {
                deviceMcp.stop()
                _uiState.update {
                    it.copy(
                        deviceOptInEnabled = false,
                        extensionNotice = "设备无障碍 / Shizuku MCP 已保持关闭",
                    )
                }
                return@launch
            }
            if (deviceMcp.status.value == McpServerStatus.READY_STUB) {
                _uiState.update {
                    it.copy(
                        deviceOptInEnabled = false,
                        extensionNotice = "设备无障碍 / Shizuku MCP 属于 Phase 2 预留能力，Phase 1 安全默认关闭（仅保留空桩契约）",
                    )
                }
                return@launch
            }
            val result = deviceMcp.start()
            _uiState.update {
                it.copy(
                    deviceOptInEnabled = result.isSuccess && deviceMcp.status.value == McpServerStatus.RUNNING,
                    extensionNotice = result.exceptionOrNull()?.message ?: "已更新设备操控 MCP 状态",
                )
            }
        }
    }

    fun dismissExtensionNotice() {
        _uiState.update { it.copy(extensionNotice = null) }
    }

    // ========================================================================
    // Phase 2-C Device Control (MCP) Policy, Kill Switch & Audit Actions
    // ========================================================================

    fun refreshDeviceControlStatus() {
        val controller = deviceControlController
        if (controller != null) {
            (controller as? RealAndroidDeviceMcpServer)?.refreshStatus()
            syncDeviceControlStateFromController(controller)
        } else {
            _uiState.update { state ->
                state.copy(
                    deviceCapabilityMatrixUiState = state.deviceCapabilityMatrixUiState.copy(
                        notificationListenerConnected = notificationProvider.isConnected(),
                    ),
                )
            }
        }
    }

    fun setDeviceCapabilityEnabled(category: DeviceCapabilityCategory, enabled: Boolean) {
        val controller = deviceControlController
        if (controller is RealAndroidDeviceMcpServer) {
            controller.setCapabilityEnabled(category, enabled)
            if (category == DeviceCapabilityCategory.SHIZUKU_SHELL) {
                controller.updatePolicy { it.copy(allowShizuku = enabled) }
            }
            syncDeviceControlStateFromController(controller)
        } else {
            if (controller != null && category == DeviceCapabilityCategory.SHIZUKU_SHELL) {
                controller.updatePolicy { it.copy(allowShizuku = enabled) }
                syncDeviceControlStateFromController(controller)
            }
            _uiState.update { state ->
                val updatedToggles = state.deviceCapabilityToggles.withCategory(category, enabled)
                val updatedDeviceUi = if (category == DeviceCapabilityCategory.SHIZUKU_SHELL) {
                    state.deviceControlUiState.copy(allowShizuku = enabled)
                } else {
                    state.deviceControlUiState
                }
                state.copy(
                    deviceControlUiState = updatedDeviceUi,
                    deviceCapabilityToggles = updatedToggles,
                    deviceCapabilityMatrixUiState = buildDeviceCapabilityMatrixUiState(
                        toggles = updatedToggles,
                        status = controller?.statusFlow?.value,
                        notificationListenerConnected = notificationProvider.isConnected(),
                    ).let { matrix ->
                        if (controller == null) {
                            matrix.copy(
                                shizukuReady = updatedDeviceUi.shizukuAvailable && updatedDeviceUi.shizukuAuthorized,
                            )
                        } else {
                            matrix
                        }
                    },
                )
            }
        }
    }

    fun setScreenControlCapabilityEnabled(enabled: Boolean) =
        setDeviceCapabilityEnabled(DeviceCapabilityCategory.SCREEN_CONTROL, enabled)

    fun setNotificationsCapabilityEnabled(enabled: Boolean) =
        setDeviceCapabilityEnabled(DeviceCapabilityCategory.NOTIFICATIONS, enabled)

    fun setSystemControlCapabilityEnabled(enabled: Boolean) =
        setDeviceCapabilityEnabled(DeviceCapabilityCategory.SYSTEM_CONTROL, enabled)

    fun setAppsAndClipboardCapabilityEnabled(enabled: Boolean) =
        setDeviceCapabilityEnabled(DeviceCapabilityCategory.APPS_AND_CLIPBOARD, enabled)

    fun setShizukuShellCapabilityEnabled(enabled: Boolean) =
        setDeviceCapabilityEnabled(DeviceCapabilityCategory.SHIZUKU_SHELL, enabled)

    // ========================================================================
    // S2 Multi-Engine Routing, BYO-API Profiles & Web Chat Relay
    // ========================================================================

    fun setActiveBrainRoute(route: ActiveBrainRoute) {
        val snapshot = secondaryApiProfileStore?.setActiveBrainRoute(route)
        _uiState.update { state ->
            state.copy(
                activeBrainRoute = snapshot?.activeBrainRoute ?: route,
                secondaryApiProfiles = snapshot?.profiles ?: state.secondaryApiProfiles,
                activeSecondaryApiProfileId = snapshot?.activeProfileId ?: state.activeSecondaryApiProfileId,
                secondaryApiErrorMessage = null,
                secondaryApiStatusMessage = null,
            )
        }
    }

    fun selectActiveSecondaryApiProfile(profileId: String) {
        val store = secondaryApiProfileStore
        if (store == null) {
            _uiState.update { state ->
                if (state.secondaryApiProfiles.any { it.id == profileId }) {
                    state.copy(activeSecondaryApiProfileId = profileId, secondaryApiErrorMessage = null)
                } else {
                    state
                }
            }
            return
        }
        store.setActiveProfileId(profileId).fold(
            onSuccess = { snapshot ->
                _uiState.update { state ->
                    state.copy(
                        activeBrainRoute = snapshot.activeBrainRoute,
                        secondaryApiProfiles = snapshot.profiles,
                        activeSecondaryApiProfileId = snapshot.activeProfileId,
                        secondaryApiErrorMessage = null,
                    )
                }
            },
            onFailure = { err ->
                _uiState.update { state ->
                    state.copy(
                        secondaryApiErrorMessage = SecurityLogSanitizer.sanitize(
                            err.message ?: "切换激活 API 配置失败",
                        ),
                    )
                }
            },
        )
    }

    fun saveSecondaryApiProfile(draft: ApiProfileDraft) {
        val urlValidation = validateApiBaseUrl(draft.baseUrl)
        if (!urlValidation.isValid) {
            _uiState.update {
                it.copy(
                    secondaryApiErrorMessage = "Base URL 无效，请填写安全的 https:// 地址或本机回环地址。",
                    secondaryApiStatusMessage = null,
                )
            }
            return
        }
        val cleanModelId = draft.modelId.trim()
        if (cleanModelId.isEmpty()) {
            _uiState.update {
                it.copy(
                    secondaryApiErrorMessage = "Model ID 不能为空。",
                    secondaryApiStatusMessage = null,
                )
            }
            return
        }
        val mappedProtocol = when (normalizeApiProtocol(draft.protocol)) {
            ApiProtocolOption.OPENAI_COMPATIBLE -> SecondaryApiProtocol.OPENAI_COMPATIBLE
            ApiProtocolOption.GEMINI_REST -> SecondaryApiProtocol.GEMINI_API
            ApiProtocolOption.ANTHROPIC_MESSAGES -> SecondaryApiProtocol.ANTHROPIC_API
        }
        val cleanId = draft.id.trim().ifEmpty {
            "api-${clock()}-${UUID.randomUUID().toString().take(6)}"
        }
        val existing = _uiState.value.secondaryApiProfiles.firstOrNull { it.id == cleanId }
        val cleanName = draft.name.trim().ifEmpty {
            urlValidation.host.ifBlank { cleanModelId }
        }
        val rawKey = draft.apiKeyInput.trim()
        if (rawKey.isEmpty() && existing == null && !urlValidation.isLoopback) {
            _uiState.update {
                it.copy(
                    secondaryApiErrorMessage = "请填写 API Key（本地采用 Android Keystore 加密保存）。",
                    secondaryApiStatusMessage = null,
                )
            }
            return
        }

        val profile = SecondaryApiProfile(
            id = cleanId,
            name = cleanName,
            protocol = mappedProtocol,
            baseUrl = urlValidation.normalizedUrl,
            modelId = cleanModelId,
            keyAlias = existing?.keyAlias?.takeIf { it.isNotBlank() } ?: "agy_sec_$cleanId",
            maskedKeyPreview = if (rawKey.isNotEmpty()) {
                maskApiKeyPreview(rawKey)
            } else {
                existing?.maskedKeyPreview.orEmpty()
            },
            attachDeviceMcpTools = draft.attachDeviceMcpTools,
            createdAtMs = existing?.createdAtMs ?: clock(),
        )

        val store = secondaryApiProfileStore
        if (store == null) {
            _uiState.update { state ->
                val updated = state.secondaryApiProfiles.filterNot { it.id == profile.id } + profile
                val nextActive = state.activeSecondaryApiProfileId?.takeIf { id -> updated.any { it.id == id } }
                    ?: profile.id
                state.copy(
                    secondaryApiProfiles = updated,
                    activeSecondaryApiProfileId = nextActive,
                    secondaryApiErrorMessage = null,
                    secondaryApiStatusMessage = "已保存 API 配置「${profile.name}」",
                )
            }
            return
        }

        scope.launch(ioDispatcher) {
            val saveResult = when {
                rawKey.isNotEmpty() -> store.saveProfileWithApiKey(profile, rawKey)
                existing != null -> store.upsertProfile(profile)
                else -> store.saveProfileWithApiKey(profile, "local-no-key")
            }
            saveResult.fold(
                onSuccess = { saved ->
                    val snapshot = store.stateFlow.value
                    _uiState.update { state ->
                        state.copy(
                            activeBrainRoute = snapshot.activeBrainRoute,
                            secondaryApiProfiles = snapshot.profiles,
                            activeSecondaryApiProfileId = snapshot.activeProfileId,
                            secondaryApiErrorMessage = null,
                            secondaryApiStatusMessage = "已保存 API 配置「${saved.name}」",
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update { state ->
                        state.copy(
                            secondaryApiErrorMessage = SecurityLogSanitizer.sanitize(
                                err.message ?: "保存 API 配置失败",
                            ),
                            secondaryApiStatusMessage = null,
                        )
                    }
                },
            )
        }
    }

    fun deleteSecondaryApiProfile(profileId: String) {
        val store = secondaryApiProfileStore
        if (store == null) {
            _uiState.update { state ->
                val remaining = state.secondaryApiProfiles.filterNot { it.id == profileId }
                val nextActive = if (state.activeSecondaryApiProfileId == profileId) {
                    remaining.firstOrNull()?.id
                } else {
                    state.activeSecondaryApiProfileId
                }
                state.copy(
                    secondaryApiProfiles = remaining,
                    activeSecondaryApiProfileId = nextActive,
                    secondaryApiConnectivityResults = state.secondaryApiConnectivityResults - profileId,
                    secondaryApiErrorMessage = null,
                    secondaryApiStatusMessage = "已删除 API 配置",
                )
            }
            return
        }
        scope.launch(ioDispatcher) {
            store.deleteProfile(profileId).fold(
                onSuccess = {
                    val snapshot = store.stateFlow.value
                    _uiState.update { state ->
                        state.copy(
                            activeBrainRoute = snapshot.activeBrainRoute,
                            secondaryApiProfiles = snapshot.profiles,
                            activeSecondaryApiProfileId = snapshot.activeProfileId,
                            secondaryApiConnectivityResults = state.secondaryApiConnectivityResults - profileId,
                            secondaryApiErrorMessage = null,
                            secondaryApiStatusMessage = "已删除 API 配置并清理加密密钥",
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update { state ->
                        state.copy(
                            secondaryApiErrorMessage = SecurityLogSanitizer.sanitize(
                                err.message ?: "删除 API 配置失败",
                            ),
                        )
                    }
                },
            )
        }
    }

    fun testSecondaryApiProfile(profileId: String) {
        val profile = _uiState.value.secondaryApiProfiles.firstOrNull { it.id == profileId }
            ?: secondaryApiProfileStore?.getProfile(profileId)
            ?: return
        val engine = secondaryApiEngine
        if (engine == null) {
            _uiState.update { state ->
                state.copy(
                    secondaryApiConnectivityResults = state.secondaryApiConnectivityResults + (
                        profileId to ApiConnectivityFeedback(
                            profileId = profileId,
                            success = false,
                            message = "StandardApiToolLoopEngine 未就绪",
                        )
                        ),
                )
            }
            return
        }

        _uiState.update {
            it.copy(
                testingSecondaryApiProfileId = profileId,
                secondaryApiErrorMessage = null,
            )
        }

        scope.launch(ioDispatcher) {
            val loadedKey = secondaryApiProfileStore?.loadApiKeyForProfile(profileId)?.getOrNull()?.trim().orEmpty()
            val effectiveKey = when {
                loadedKey.isNotEmpty() -> loadedKey
                validateApiBaseUrl(profile.baseUrl).isLoopback -> "local-no-key"
                else -> ""
            }
            if (effectiveKey.isEmpty()) {
                _uiState.update { state ->
                    state.copy(
                        testingSecondaryApiProfileId = null,
                        secondaryApiConnectivityResults = state.secondaryApiConnectivityResults + (
                            profileId to ApiConnectivityFeedback(
                                profileId = profileId,
                                success = false,
                                message = "未找到有效加密 API Key，请重新编辑保存。",
                            )
                            ),
                    )
                }
                return@launch
            }

            val startMs = clock()
            val testResult = engine.runTurn(
                profile = profile.copy(attachDeviceMcpTools = false),
                apiKey = effectiveKey,
                historyAndPrompt = listOf("user" to "Reply with OK."),
                systemPrompt = "Connectivity test. Reply briefly with OK.",
                onEvent = {},
            )
            val latencyMs = (clock() - startMs).coerceAtLeast(1L)
            val feedback = testResult.fold(
                onSuccess = { reply ->
                    ApiConnectivityFeedback(
                        profileId = profileId,
                        success = true,
                        message = reply.trim().take(80).ifEmpty { "OK" },
                        latencyMs = latencyMs,
                    )
                },
                onFailure = { err ->
                    val sanitized = SecurityLogSanitizer.sanitize(err.message ?: "连接失败")
                        .let { msg -> if (effectiveKey.length >= 4) msg.replace(effectiveKey, "[REDACTED]") else msg }
                    ApiConnectivityFeedback(
                        profileId = profileId,
                        success = false,
                        message = sanitized,
                        latencyMs = latencyMs,
                    )
                },
            )
            _uiState.update { state ->
                state.copy(
                    testingSecondaryApiProfileId = if (state.testingSecondaryApiProfileId == profileId) {
                        null
                    } else {
                        state.testingSecondaryApiProfileId
                    },
                    secondaryApiConnectivityResults = state.secondaryApiConnectivityResults + (profileId to feedback),
                )
            }
        }
    }

    private fun launchSecondaryApiTurnLocked(
        nextTurn: Int,
        promptForEngine: String,
        attachmentsToSend: List<StagedAttachment>,
    ) {
        val profile = _uiState.value.activeSecondaryApiProfile
            ?: secondaryApiProfileStore?.getActiveProfile()
        if (profile == null) {
            _uiState.update { state ->
                state.copy(
                    isTurnStreaming = false,
                    messages = state.messages + ChatMessageItem.SystemNotice(
                        id = nextMessageId("sec-no-profile"),
                        turnNumber = nextTurn,
                        title = "未选择直连 API 配置",
                        detail = "当前处于直连标准 API 模式，请前往「设置 -> 多引擎与 API 直连」添加并激活一个 API 配置。",
                        isError = true,
                        timestampEpochMs = clock(),
                    ),
                )
            }
            turnCompleted = true
            snapshotCurrentConversationLocked()
            return
        }

        val engine = secondaryApiEngine
        if (engine == null) {
            _uiState.update { state ->
                state.copy(
                    isTurnStreaming = false,
                    messages = state.messages + ChatMessageItem.SystemNotice(
                        id = nextMessageId("sec-no-engine"),
                        turnNumber = nextTurn,
                        title = "副引擎未就绪",
                        detail = "StandardApiToolLoopEngine 尚未初始化，无法调用直连标准 API。",
                        isError = true,
                        timestampEpochMs = clock(),
                    ),
                )
            }
            turnCompleted = true
            snapshotCurrentConversationLocked()
            return
        }

        if (attachmentsToSend.isNotEmpty()) {
            val sentIds = attachmentsToSend.map { it.id }.toSet()
            _uiState.update { state ->
                state.copy(
                    stagedAttachments = state.stagedAttachments.filterNot { it.id in sentIds },
                )
            }
        }

        val previousTurns = _uiState.value.messages
            .dropLast(1)
            .mapNotNull { item ->
                when (item) {
                    is ChatMessageItem.User -> item.text.trim().takeIf { it.isNotEmpty() }?.let { "user" to it }
                    is ChatMessageItem.AgentMessage -> item.content.trim().takeIf { it.isNotEmpty() }?.let { "assistant" to it }
                    else -> null
                }
            }
            .takeLast(20)
        val historyAndPrompt = previousTurns + ("user" to promptForEngine)

        val customPrompt = _uiState.value.customInstructionsPreview.trim()
        val systemPrompt = buildString {
            append("You are AGY Mobile assistant running on Android.")
            if (profile.attachDeviceMcpTools) {
                append(" Local Android Device MCP tools are available and governed by user capability permissions.")
            }
            if (customPrompt.isNotEmpty()) {
                append("\n\n")
                append(customPrompt)
            }
        }

        activeSecondaryTurnJob?.cancel()
        activeSecondaryTurnJob = scope.launch(ioDispatcher) {
            try {
                val loadedKeyResult = secondaryApiProfileStore?.loadApiKeyForProfile(profile.id)
                val loadedKey = loadedKeyResult?.getOrNull()?.trim().orEmpty()
                val effectiveKey = when {
                    loadedKey.isNotEmpty() -> loadedKey
                    validateApiBaseUrl(profile.baseUrl).isLoopback -> "local-no-key"
                    else -> ""
                }
                if (effectiveKey.isEmpty()) {
                    _uiState.update { state ->
                        state.copy(
                            isTurnStreaming = false,
                            messages = stopStreamingMarkers(state.messages) + ChatMessageItem.SystemNotice(
                                id = nextMessageId("sec-no-key"),
                                turnNumber = nextTurn,
                                title = "缺少 API Key",
                                detail = "未能从 Android Keystore 读取配置「${profile.name}」的密钥，请重新编辑并保存 API Key。",
                                isError = true,
                                timestampEpochMs = clock(),
                            ),
                        )
                    }
                    turnCompleted = true
                    snapshotCurrentConversationLocked()
                    return@launch
                }

                val eventLock = Any()
                var stepCounter = 0
                var currentAgentMsgId: String? = null
                val pendingToolCalls = ArrayDeque<Pair<String, String>>()
                var sawCompletedEvent = false
                var sawFailedEvent = false
                var emittedAgentContent = false

                val turnResult = engine.runTurn(
                    profile = profile,
                    apiKey = effectiveKey,
                    historyAndPrompt = historyAndPrompt,
                    systemPrompt = systemPrompt,
                ) { event ->
                    synchronized(eventLock) {
                        when (event) {
                            is SecondaryTurnEvent.DeltaText -> {
                                if (event.text.isNotEmpty()) {
                                    emittedAgentContent = true
                                    val targetId = currentAgentMsgId ?: "sec-agent-$nextTurn-${++stepCounter}".also {
                                        currentAgentMsgId = it
                                    }
                                    val stepIdx = stepCounter
                                    _uiState.update { state ->
                                        val list = state.messages.toMutableList()
                                        val idx = list.indexOfFirst { it.id == targetId }
                                        if (idx >= 0) {
                                            val prev = list[idx] as ChatMessageItem.AgentMessage
                                            list[idx] = prev.copy(
                                                content = prev.content + event.text,
                                                isStreaming = true,
                                            )
                                        } else {
                                            list += ChatMessageItem.AgentMessage(
                                                id = targetId,
                                                turnNumber = nextTurn,
                                                stepIndex = stepIdx,
                                                content = event.text,
                                                isStreaming = true,
                                                timestampEpochMs = clock(),
                                            )
                                        }
                                        state.copy(
                                            isTurnStreaming = true,
                                            messages = list,
                                        )
                                    }
                                }
                            }

                            is SecondaryTurnEvent.ToolCallStarted -> {
                                val prevAgentId = currentAgentMsgId
                                currentAgentMsgId = null
                                val toolId = "sec-tool-$nextTurn-${++stepCounter}"
                                val stepIdx = stepCounter
                                pendingToolCalls.addLast(toolId to event.toolName)
                                _uiState.update { state ->
                                    val list = state.messages.toMutableList()
                                    if (prevAgentId != null) {
                                        val agentIdx = list.indexOfFirst { it.id == prevAgentId }
                                        if (agentIdx >= 0) {
                                            val prevAgent = list[agentIdx] as? ChatMessageItem.AgentMessage
                                            if (prevAgent != null && prevAgent.isStreaming) {
                                                list[agentIdx] = prevAgent.copy(isStreaming = false)
                                            }
                                        }
                                    }
                                    list += ChatMessageItem.ToolStep(
                                        id = toolId,
                                        turnNumber = nextTurn,
                                        stepIndex = stepIdx,
                                        toolName = event.toolName,
                                        state = StepState.ACTIVE,
                                        parametersJson = event.argsSummary.takeIf { it.isNotBlank() },
                                        timestampEpochMs = clock(),
                                    )
                                    state.copy(
                                        isTurnStreaming = true,
                                        messages = list,
                                    )
                                }
                            }

                            is SecondaryTurnEvent.ToolCallFinished -> {
                                val matchedIdx = pendingToolCalls.indexOfFirst { it.second == event.toolName }
                                val matchedToolId = if (matchedIdx >= 0) {
                                    pendingToolCalls.removeAt(matchedIdx).first
                                } else {
                                    null
                                }
                                val fallbackStepIdx = if (matchedToolId == null) ++stepCounter else 0
                                _uiState.update { state ->
                                    val list = state.messages.toMutableList()
                                    val targetIdx = if (matchedToolId != null) {
                                        list.indexOfFirst { it.id == matchedToolId }
                                    } else {
                                        list.indexOfLast {
                                            it is ChatMessageItem.ToolStep &&
                                                it.turnNumber == nextTurn &&
                                                it.toolName == event.toolName &&
                                                it.state == StepState.ACTIVE
                                        }
                                    }
                                    if (targetIdx >= 0) {
                                        val prev = list[targetIdx] as ChatMessageItem.ToolStep
                                        list[targetIdx] = prev.copy(
                                            state = StepState.DONE,
                                            output = if (event.success) event.resultSummary else null,
                                            errorType = if (event.success) null else "TOOL_ERROR",
                                            errorMessage = if (event.success) null else event.resultSummary,
                                        )
                                    } else {
                                        list += ChatMessageItem.ToolStep(
                                            id = matchedToolId ?: "sec-tool-$nextTurn-$fallbackStepIdx",
                                            turnNumber = nextTurn,
                                            stepIndex = fallbackStepIdx,
                                            toolName = event.toolName,
                                            state = StepState.DONE,
                                            output = if (event.success) event.resultSummary else null,
                                            errorType = if (event.success) null else "TOOL_ERROR",
                                            errorMessage = if (event.success) null else event.resultSummary,
                                            timestampEpochMs = clock(),
                                        )
                                    }
                                    state.copy(
                                        isTurnStreaming = true,
                                        messages = list,
                                    )
                                }
                            }

                            is SecondaryTurnEvent.Completed -> {
                                sawCompletedEvent = true
                                _uiState.update { state ->
                                    val base = stopStreamingMarkers(state.messages).toMutableList()
                                    if (!emittedAgentContent && event.finalText.isNotBlank()) {
                                        emittedAgentContent = true
                                        base += ChatMessageItem.AgentMessage(
                                            id = "sec-agent-$nextTurn-${++stepCounter}",
                                            turnNumber = nextTurn,
                                            stepIndex = stepCounter,
                                            content = event.finalText,
                                            isStreaming = false,
                                            timestampEpochMs = clock(),
                                        )
                                    }
                                    state.copy(
                                        isTurnStreaming = false,
                                        messages = base,
                                    )
                                }
                                turnCompleted = true
                                snapshotCurrentConversationLocked()
                            }

                            is SecondaryTurnEvent.Failed -> {
                                sawFailedEvent = true
                                val safeErr = SecurityLogSanitizer.sanitize(event.errorMessage)
                                    .let { msg -> if (effectiveKey.length >= 4) msg.replace(effectiveKey, "[REDACTED]") else msg }
                                _uiState.update { state ->
                                    state.copy(
                                        isTurnStreaming = false,
                                        messages = stopStreamingMarkers(state.messages) + ChatMessageItem.SystemNotice(
                                            id = nextMessageId("sec-err"),
                                            turnNumber = nextTurn,
                                            title = "直连 API 请求失败",
                                            detail = safeErr,
                                            isError = true,
                                            timestampEpochMs = clock(),
                                        ),
                                    )
                                }
                                turnCompleted = true
                                snapshotCurrentConversationLocked()
                            }
                        }
                    }
                }

                if (turnResult.isFailure && !sawFailedEvent) {
                    val rawErr = turnResult.exceptionOrNull()?.message ?: "直连 API 执行失败"
                    val safeErr = SecurityLogSanitizer.sanitize(rawErr)
                        .let { msg -> if (effectiveKey.length >= 4) msg.replace(effectiveKey, "[REDACTED]") else msg }
                    _uiState.update { state ->
                        state.copy(
                            isTurnStreaming = false,
                            messages = stopStreamingMarkers(state.messages) + ChatMessageItem.SystemNotice(
                                id = nextMessageId("sec-err"),
                                turnNumber = nextTurn,
                                title = "直连 API 请求失败",
                                detail = safeErr,
                                isError = true,
                                timestampEpochMs = clock(),
                            ),
                        )
                    }
                    turnCompleted = true
                    snapshotCurrentConversationLocked()
                } else if (turnResult.isSuccess && !sawCompletedEvent) {
                    val replyText = turnResult.getOrNull().orEmpty()
                    _uiState.update { state ->
                        val base = stopStreamingMarkers(state.messages).toMutableList()
                        if (!emittedAgentContent && replyText.isNotBlank()) {
                            base += ChatMessageItem.AgentMessage(
                                id = "sec-agent-$nextTurn-${++stepCounter}",
                                turnNumber = nextTurn,
                                stepIndex = stepCounter,
                                content = replyText,
                                isStreaming = false,
                                timestampEpochMs = clock(),
                            )
                        }
                        state.copy(
                            isTurnStreaming = false,
                            messages = base,
                        )
                    }
                    turnCompleted = true
                    snapshotCurrentConversationLocked()
                }
            } catch (ce: CancellationException) {
                _uiState.update { state ->
                    state.copy(
                        isTurnStreaming = false,
                        messages = stopStreamingMarkers(state.messages),
                    )
                }
                turnCompleted = true
                snapshotCurrentConversationLocked()
                throw ce
            } catch (t: Throwable) {
                val safeErr = SecurityLogSanitizer.sanitize(t.message ?: t.javaClass.simpleName)
                _uiState.update { state ->
                    state.copy(
                        isTurnStreaming = false,
                        messages = stopStreamingMarkers(state.messages) + ChatMessageItem.SystemNotice(
                            id = nextMessageId("sec-exc"),
                            turnNumber = nextTurn,
                            title = "直连 API 异常",
                            detail = safeErr,
                            isError = true,
                            timestampEpochMs = clock(),
                        ),
                    )
                }
                turnCompleted = true
                snapshotCurrentConversationLocked()
            } finally {
                activeSecondaryTurnJob = null
            }
        }
    }

    fun packContextForWebChat(): String {
        val state = _uiState.value
        val activeGoal = state.composerInput.trim()
            .ifEmpty {
                state.messages
                    .filterIsInstance<ChatMessageItem.User>()
                    .lastOrNull()
                    ?.text
                    ?.trim()
                    .orEmpty()
            }
            .let { SecurityLogSanitizer.sanitize(it) }
            .ifEmpty { "AGY Mobile session" }

        val conversationSummary = state.messages
            .takeLast(8)
            .mapNotNull { item ->
                when (item) {
                    is ChatMessageItem.User -> "User: ${SecurityLogSanitizer.sanitize(item.text.trim()).take(400)}"
                    is ChatMessageItem.AgentMessage -> "Assistant: ${SecurityLogSanitizer.sanitize(item.content.trim()).take(500)}"
                    is ChatMessageItem.ToolStep -> {
                        val statusText = if (item.errorMessage != null) {
                            "error=${SecurityLogSanitizer.sanitize(item.errorMessage).take(160)}"
                        } else {
                            SecurityLogSanitizer.sanitize(item.output.orEmpty()).take(160)
                        }
                        "Tool(${item.toolName}): $statusText"
                    }
                    is ChatMessageItem.SystemNotice -> if (item.isError) {
                        "Notice(${item.title}): ${SecurityLogSanitizer.sanitize(item.detail).take(200)}"
                    } else {
                        null
                    }
                    is ChatMessageItem.ThinkingStep -> null
                }
            }
            .joinToString("\n")

        val recentErrors = buildList {
            state.messages
                .filterIsInstance<ChatMessageItem.SystemNotice>()
                .filter { it.isError }
                .takeLast(2)
                .forEach { add("${it.title}: ${SecurityLogSanitizer.sanitize(it.detail)}") }
            state.messages
                .filterIsInstance<ChatMessageItem.ToolStep>()
                .filter { !it.errorMessage.isNullOrBlank() }
                .takeLast(2)
                .forEach { add("${it.toolName}: ${SecurityLogSanitizer.sanitize(it.errorMessage.orEmpty())}") }
            state.stderrLines.takeLast(4).forEach { add(SecurityLogSanitizer.sanitize(it)) }
        }.joinToString("\n")

        val screenContext = buildString {
            append("Route: ${state.activeBrainRoute.name}")
            state.activeSecondaryApiProfile?.let { profile ->
                append(" (${profile.name} / ${profile.modelId})")
            }
            state.activeWorkspace?.let { ws ->
                append("\nWorkspace: ${ws.displayName}")
            }
            val deviceUi = state.deviceControlUiState
            append(
                "\nDeviceControl: master=${deviceUi.masterEnabled}, " +
                    "accessibility=${deviceUi.accessibilityConnected}, " +
                    "shizuku=${deviceUi.shizukuAvailable}/${deviceUi.shizukuAuthorized}, " +
                    "mcpTools=${deviceUi.registeredToolCount}",
            )
            if (deviceUi.lastSelfTestResult.isNotBlank()) {
                append("\nSelfTest: ${SecurityLogSanitizer.sanitize(deviceUi.lastSelfTestResult)}")
            }
        }

        val packed = formatWebChatRelayContextPack(
            WebChatContextPackInput(
                activeGoal = activeGoal,
                conversationSummary = conversationSummary,
                recentError = recentErrors,
                screenContext = screenContext,
            ),
        )
        val copied = clipboardWriter?.invoke(packed) ?: true
        val feedback = if (copied) {
            "已打包上下文并复制到剪贴板（${packed.length} 字符）"
        } else {
            "已生成上下文包，但写入系统剪贴板失败"
        }
        _uiState.update {
            it.copy(
                webChatRelayFeedback = feedback,
                bannerMessage = feedback,
            )
        }
        return packed
    }

    fun importClipboardReply(overrideClipboardText: String? = null): Boolean {
        val raw = overrideClipboardText ?: clipboardReader?.invoke()
        val imported = normalizeImportedWebReply(raw.orEmpty())
        if (imported == null) {
            val feedback = "剪贴板为空，请先在网页端复制回复内容"
            _uiState.update {
                it.copy(
                    webChatRelayFeedback = feedback,
                    bannerMessage = feedback,
                )
            }
            return false
        }
        _uiState.update { state ->
            val current = state.composerInput
            val merged = if (current.isBlank()) imported else "${current.trimEnd()}\n\n$imported"
            state.copy(
                composerInput = merged,
                webChatRelayFeedback = "已导入 ${imported.length} 字符到聊天输入框",
                bannerMessage = "已回传网页回复到聊天输入框",
            )
        }
        return true
    }

    fun setDeviceMasterEnabled(enabled: Boolean) {
        val controller = deviceControlController
        if (controller != null) {
            controller.updatePolicy { it.copy(masterEnabled = enabled) }
            syncDeviceControlStateFromController(controller)
            if (enabled && controller.policyFlow.value.autoRegisterMcp) {
                autoStartAndSyncDeviceMcp(controller = controller, forceSync = false)
            }
        } else {
            _uiState.update { state ->
                state.copy(deviceControlUiState = state.deviceControlUiState.copy(masterEnabled = enabled))
            }
        }
    }

    fun setDeviceAllowShizuku(allow: Boolean) {
        val controller = deviceControlController
        if (controller != null) {
            controller.updatePolicy { it.copy(allowShizuku = allow) }
            (controller as? RealAndroidDeviceMcpServer)?.setCapabilityEnabled(
                DeviceCapabilityCategory.SHIZUKU_SHELL,
                allow,
            )
            syncDeviceControlStateFromController(controller)
        } else {
            _uiState.update { state ->
                val updatedToggles = state.deviceCapabilityToggles.withCategory(
                    DeviceCapabilityCategory.SHIZUKU_SHELL,
                    allow,
                )
                state.copy(
                    deviceControlUiState = state.deviceControlUiState.copy(allowShizuku = allow),
                    deviceCapabilityToggles = updatedToggles,
                    deviceCapabilityMatrixUiState = state.deviceCapabilityMatrixUiState.copy(
                        shizukuShellEnabled = allow,
                    ),
                )
            }
        }
    }

    fun setDeviceBlockPasswordFields(block: Boolean) {
        val controller = deviceControlController
        if (controller != null) {
            controller.updatePolicy { it.copy(blockPasswordFields = block) }
            syncDeviceControlStateFromController(controller)
        } else {
            _uiState.update { state ->
                state.copy(deviceControlUiState = state.deviceControlUiState.copy(blockPasswordFields = block))
            }
        }
    }

    fun setDeviceRequireConfirmHighRisk(require: Boolean) {
        val controller = deviceControlController
        if (controller != null) {
            controller.updatePolicy { it.copy(requireConfirmHighRisk = require) }
            syncDeviceControlStateFromController(controller)
        } else {
            _uiState.update { state ->
                state.copy(deviceControlUiState = state.deviceControlUiState.copy(requireConfirmHighRisk = require))
            }
        }
    }

    fun setDeviceMaxActionsPerMinute(max: Int) {
        val clamped = max.coerceAtLeast(1)
        val controller = deviceControlController
        if (controller != null) {
            controller.updatePolicy { it.copy(maxActionsPerMinute = clamped) }
            syncDeviceControlStateFromController(controller)
        } else {
            _uiState.update { state ->
                state.copy(deviceControlUiState = state.deviceControlUiState.copy(maxActionsPerMinute = clamped))
            }
        }
    }

    fun addDeviceBlockedPackage(pkg: String) {
        val trimmed = pkg.trim()
        if (trimmed.isEmpty()) return
        val controller = deviceControlController
        if (controller != null) {
            controller.updatePolicy { policy ->
                val exists = policy.blockedPackages.any { it.equals(trimmed, ignoreCase = true) }
                if (exists) policy else policy.copy(blockedPackages = policy.blockedPackages + trimmed)
            }
            syncDeviceControlStateFromController(controller)
        } else {
            _uiState.update { state ->
                val current = state.deviceControlUiState.blockedPackages
                val exists = current.any { it.equals(trimmed, ignoreCase = true) }
                val updated = if (exists) current else (current + trimmed).sorted()
                state.copy(deviceControlUiState = state.deviceControlUiState.copy(blockedPackages = updated))
            }
        }
    }

    fun removeDeviceBlockedPackage(pkg: String) {
        val trimmed = pkg.trim()
        if (trimmed.isEmpty()) return
        val controller = deviceControlController
        if (controller != null) {
            controller.updatePolicy { policy ->
                policy.copy(
                    blockedPackages = policy.blockedPackages
                        .filterNot { it.equals(trimmed, ignoreCase = true) }
                        .toSet(),
                )
            }
            syncDeviceControlStateFromController(controller)
        } else {
            _uiState.update { state ->
                val updated = state.deviceControlUiState.blockedPackages
                    .filterNot { it.equals(trimmed, ignoreCase = true) }
                state.copy(deviceControlUiState = state.deviceControlUiState.copy(blockedPackages = updated))
            }
        }
    }

    fun triggerDeviceEmergencyStop() {
        val controller = deviceControlController
        if (controller != null) {
            controller.triggerEmergencyStop()
            syncDeviceControlStateFromController(controller)
        } else {
            _uiState.update { state ->
                state.copy(deviceControlUiState = state.deviceControlUiState.copy(emergencyStopped = true))
            }
        }
    }

    fun clearDeviceEmergencyStop() {
        val controller = deviceControlController
        if (controller != null) {
            controller.clearEmergencyStop()
            syncDeviceControlStateFromController(controller)
        } else {
            _uiState.update { state ->
                state.copy(deviceControlUiState = state.deviceControlUiState.copy(emergencyStopped = false))
            }
        }
    }

    fun toggleDeviceMcpServer() {
        val running = deviceControlController?.statusFlow?.value?.mcpServerRunning
            ?: _uiState.value.deviceControlUiState.mcpServerRunning
        setDeviceMcpServerRunning(!running)
    }

    fun setDeviceMcpServerRunning(enabled: Boolean) {
        val controller = deviceControlController
        if (controller != null) {
            if (enabled) {
                val result = controller.startMcpServer()
                syncDeviceControlStateFromController(controller)
                result.fold(
                    onSuccess = {
                        if (controller.policyFlow.value.autoRegisterMcp && mcpAutoRegistrar != null) {
                            autoStartAndSyncDeviceMcp(controller = controller, forceSync = false)
                        }
                    },
                    onFailure = { err ->
                        _uiState.update { state ->
                            state.copy(bannerMessage = err.message ?: "启动设备操控 MCP 服务失败")
                        }
                    },
                )
            } else {
                controller.stopMcpServer()
                syncDeviceControlStateFromController(controller)
                mcpAutoRegistrar?.let { registrar ->
                    scope.launch(ioDispatcher) {
                        deviceMcpSyncSummaryOverride = null
                        registrar.unregisterDeviceMcp()
                        syncDeviceControlStateFromController(controller)
                    }
                }
            }
        } else {
            _uiState.update { state ->
                state.copy(
                    deviceControlUiState = state.deviceControlUiState.copy(
                        mcpServerRunning = enabled,
                        mcpEndpointUrl = if (enabled) state.deviceControlUiState.mcpEndpointUrl else null,
                    ),
                    deviceOptInEnabled = enabled,
                )
            }
        }
    }

    fun setDeviceShowHandOverlay(enabled: Boolean) {
        val controller = deviceControlController
        if (controller != null) {
            controller.updatePolicy { it.copy(showHandOverlay = enabled) }
            syncDeviceControlStateFromController(controller)
        } else {
            _uiState.update { state ->
                state.copy(deviceControlUiState = state.deviceControlUiState.copy(showHandOverlay = enabled))
            }
        }
    }

    fun setDeviceAutoRegisterMcp(enabled: Boolean) {
        val controller = deviceControlController
        if (controller != null) {
            controller.updatePolicy { it.copy(autoRegisterMcp = enabled) }
            syncDeviceControlStateFromController(controller)
            if (enabled && controller.policyFlow.value.masterEnabled) {
                autoStartAndSyncDeviceMcp(controller = controller, forceSync = false)
            } else if (!enabled) {
                mcpAutoRegistrar?.let { registrar ->
                    scope.launch(ioDispatcher) {
                        deviceMcpSyncSummaryOverride = null
                        registrar.unregisterDeviceMcp()
                        syncDeviceControlStateFromController(controller)
                    }
                }
            }
        } else {
            _uiState.update { state ->
                state.copy(deviceControlUiState = state.deviceControlUiState.copy(autoRegisterMcp = enabled))
            }
        }
    }

    fun syncDeviceMcpToEngine() {
        val controller = deviceControlController
        if (controller == null) {
            val msg = "设备操控控制器未初始化，无法同步 MCP。"
            deviceMcpSyncSummaryOverride = msg
            _uiState.update { state ->
                state.copy(
                    deviceControlUiState = state.deviceControlUiState.copy(mcpSyncSummary = msg),
                )
            }
            return
        }
        autoStartAndSyncDeviceMcp(controller = controller, forceSync = true)
    }

    fun runDeviceSelfTest() {
        val controller = deviceControlController
        if (controller == null) {
            _uiState.update { state ->
                state.copy(
                    deviceControlUiState = state.deviceControlUiState.copy(
                        lastSelfTestResult = "自检失败：设备操控控制器未初始化",
                    ),
                )
            }
            return
        }

        scope.launch(ioDispatcher) {
            val contextResult = controller.executeAction(
                DeviceActionRequest(action = DeviceActionKind.GET_CONTEXT),
            )
            val contextSummary = formatContextSelfTestSummary(contextResult.success, contextResult.message, contextResult.payloadJson)

            val screenshotSummary = if (controller.statusFlow.value.accessibilityConnected) {
                val shotResult = controller.executeAction(
                    DeviceActionRequest(action = DeviceActionKind.SCREENSHOT),
                )
                formatScreenshotSelfTestSummary(shotResult.success, shotResult.message, shotResult.payloadJson)
            } else {
                "Screenshot SKIP (无障碍未连接)"
            }

            val combinedSummary = SecurityLogSanitizer.sanitize("$contextSummary | $screenshotSummary")
                .take(280)

            val policy = controller.policyFlow.value
            val status = controller.statusFlow.value
            val audits = controller.auditLogsFlow.value
            val regState = mcpAutoRegistrar?.registrationStateFlow?.value
            _uiState.update { state ->
                state.copy(
                    deviceControlUiState = buildDeviceControlUiState(
                        policy = policy,
                        status = status,
                        registrationState = regState,
                        previous = state.deviceControlUiState,
                    ).copy(lastSelfTestResult = combinedSummary),
                    deviceAuditLogs = audits.map(::toDeviceAuditUiItem),
                    deviceOptInEnabled = status.mcpServerRunning,
                    sshMcpRegisteredInAgyCli = regState?.sshMcpRegistered ?: state.sshMcpRegisteredInAgyCli,
                )
            }
        }
    }

    private fun autoStartAndSyncDeviceMcp(
        controller: DeviceControlController,
        forceSync: Boolean,
    ) {
        scope.launch(ioDispatcher) {
            var startEndpoint: String? = null
            if (!controller.statusFlow.value.mcpServerRunning) {
                val startResult = controller.startMcpServer()
                if (startResult.isFailure) {
                    val errText = SecurityLogSanitizer.sanitize(
                        startResult.exceptionOrNull()?.message ?: "启动设备操控 MCP 服务失败",
                    )
                    deviceMcpSyncSummaryOverride = errText
                    syncDeviceControlStateFromController(controller)
                    if (forceSync) {
                        _uiState.update { state -> state.copy(bannerMessage = errText) }
                    }
                    return@launch
                }
                startEndpoint = startResult.getOrNull()
            }

            syncDeviceControlStateFromController(controller)

            val registrar = mcpAutoRegistrar
            if (registrar == null) {
                if (forceSync) {
                    deviceMcpSyncSummaryOverride = "本地设备 MCP 已运行，未配置 AGY 引擎自动注册器。"
                    syncDeviceControlStateFromController(controller)
                }
                return@launch
            }

            val endpointUrl = controller.statusFlow.value.mcpEndpointUrl ?: startEndpoint
            val bearerToken = (controller as? RealAndroidDeviceMcpServer)?.currentBearerToken()
            if (endpointUrl.isNullOrBlank() || bearerToken.isNullOrBlank()) {
                if (forceSync) {
                    deviceMcpSyncSummaryOverride = "无法读取设备 MCP 端点或会话凭证，请重启服务后重试。"
                    syncDeviceControlStateFromController(controller)
                }
                return@launch
            }

            if (forceSync || !registrar.registrationStateFlow.value.deviceMcpRegistered) {
                deviceMcpSyncSummaryOverride = null
                registrar.registerDeviceMcp(
                    endpointUrl = endpointUrl,
                    bearerToken = bearerToken,
                )
                syncDeviceControlStateFromController(controller)
            }
        }
    }

    private fun formatContextSelfTestSummary(
        success: Boolean,
        message: String,
        payloadJson: String?,
    ): String {
        if (!success) {
            return "Context FAIL (${SecurityLogSanitizer.sanitize(message)})"
        }
        val obj = parseSelfTestJsonObject(payloadJson)
        if (obj == null) {
            return "Context OK (${SecurityLogSanitizer.sanitize(message)})"
        }
        val fgPkg = (obj["foregroundPackage"] as? JsonPrimitive)?.contentOrNull?.ifBlank { "<unknown>" } ?: "<unknown>"
        val width = (obj["screenWidthPx"] as? JsonPrimitive)?.intOrNull ?: 0
        val height = (obj["screenHeightPx"] as? JsonPrimitive)?.intOrNull ?: 0
        val battery = (obj["batteryLevelPct"] as? JsonPrimitive)?.intOrNull
        val network = (obj["networkType"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        val details = buildList {
            add("fg=$fgPkg")
            if (width > 0 && height > 0) add("${width}x${height}")
            if (battery != null && battery >= 0) add("bat=${battery}%")
            if (network != null) add("net=$network")
        }
        return "Context OK (${details.joinToString(", ")})"
    }

    private fun formatScreenshotSelfTestSummary(
        success: Boolean,
        message: String,
        payloadJson: String?,
    ): String {
        if (!success) {
            return "Screenshot FAIL (${SecurityLogSanitizer.sanitize(message)})"
        }
        val obj = parseSelfTestJsonObject(payloadJson)
        val width = (obj?.get("width") as? JsonPrimitive)?.intOrNull ?: 0
        val height = (obj?.get("height") as? JsonPrimitive)?.intOrNull ?: 0
        val sizeBytes = (obj?.get("sizeBytes") as? JsonPrimitive)?.longOrNull ?: 0L
        return if (width > 0 && height > 0) {
            "Screenshot OK (${width}x${height}, ${sizeBytes}B)"
        } else {
            "Screenshot OK (${SecurityLogSanitizer.sanitize(message)})"
        }
    }

    private fun parseSelfTestJsonObject(raw: String?): JsonObject? {
        if (raw.isNullOrBlank()) return null
        return runCatching { selfTestJson.parseToJsonElement(raw) as? JsonObject }.getOrNull()
    }

    fun clearDeviceAuditLogs() {
        val controller = deviceControlController
        if (controller != null) {
            controller.clearAuditLogs()
            syncDeviceControlStateFromController(controller)
        } else {
            _uiState.update { it.copy(deviceAuditLogs = emptyList()) }
        }
    }

    private fun syncDeviceControlStateFromController(controller: DeviceControlController) {
        val policy = controller.policyFlow.value
        val status = controller.statusFlow.value
        val audits = controller.auditLogsFlow.value
        val regState = mcpAutoRegistrar?.registrationStateFlow?.value
        val toggles = (controller as? RealAndroidDeviceMcpServer)?.currentCapabilityToggles()
        val listenerConnected = notificationProvider.isConnected()
        _uiState.update { state ->
            val resolvedToggles = toggles ?: state.deviceCapabilityToggles
            state.copy(
                deviceControlUiState = buildDeviceControlUiState(
                    policy = policy,
                    status = status,
                    registrationState = regState,
                    previous = state.deviceControlUiState,
                ),
                deviceAuditLogs = audits.map(::toDeviceAuditUiItem),
                deviceOptInEnabled = status.mcpServerRunning,
                sshMcpRegisteredInAgyCli = regState?.sshMcpRegistered ?: state.sshMcpRegisteredInAgyCli,
                deviceCapabilityToggles = resolvedToggles,
                deviceCapabilityMatrixUiState = buildDeviceCapabilityMatrixUiState(
                    toggles = resolvedToggles,
                    status = status,
                    notificationListenerConnected = listenerConnected,
                ),
            )
        }
    }

    private fun buildDeviceCapabilityMatrixUiState(
        toggles: DeviceCapabilityToggles,
        status: DeviceControlStatus?,
        notificationListenerConnected: Boolean,
    ): DeviceCapabilityMatrixUiState = DeviceCapabilityMatrixUiState(
        screenControlEnabled = toggles.screenControlEnabled,
        notificationsEnabled = toggles.notificationsEnabled,
        notificationListenerConnected = notificationListenerConnected,
        systemControlEnabled = toggles.systemControlEnabled,
        appsAndClipboardEnabled = toggles.appsAndClipboardEnabled,
        shizukuShellEnabled = toggles.shizukuShellEnabled,
        shizukuReady = status?.shizukuAvailable == true && status.shizukuAuthorized,
    )

    private fun buildDeviceControlUiState(
        policy: DeviceSafetyPolicy,
        status: DeviceControlStatus,
        registrationState: McpAutoRegistrationState? = mcpAutoRegistrar?.registrationStateFlow?.value,
        previous: DeviceControlUiState? = null,
    ): DeviceControlUiState {
        val effectiveRegistered = if (mcpAutoRegistrar != null) {
            registrationState?.deviceMcpRegistered == true
        } else {
            status.registeredInAgyCli
        }
        val effectiveToolCount = status.registeredToolCount.takeIf { it > 0 } ?: 15
        val effectiveSyncSummary = deviceMcpSyncSummaryOverride
            ?: registrationState?.lastSyncMessage?.takeIf { it.isNotBlank() }
            ?: previous?.mcpSyncSummary.orEmpty()
        return DeviceControlUiState(
            masterEnabled = policy.masterEnabled,
            allowShizuku = policy.allowShizuku,
            blockPasswordFields = policy.blockPasswordFields,
            requireConfirmHighRisk = policy.requireConfirmHighRisk,
            maxActionsPerMinute = policy.maxActionsPerMinute,
            blockedPackages = policy.blockedPackages.sorted(),
            accessibilityConnected = status.accessibilityConnected,
            shizukuAvailable = status.shizukuAvailable,
            shizukuAuthorized = status.shizukuAuthorized,
            mcpServerRunning = status.mcpServerRunning,
            mcpEndpointUrl = status.mcpEndpointUrl,
            emergencyStopped = status.emergencyStopped,
            showHandOverlay = policy.showHandOverlay,
            autoRegisterMcp = policy.autoRegisterMcp,
            registeredInAgyCli = effectiveRegistered,
            registeredToolCount = effectiveToolCount,
            mcpSyncSummary = effectiveSyncSummary,
            lastSelfTestResult = previous?.lastSelfTestResult.orEmpty(),
        )
    }

    private fun toDeviceAuditUiItem(entry: DeviceAuditEntry): DeviceAuditUiItem {
        val timeText = runCatching {
            Instant.ofEpochMilli(entry.timestampMs)
                .atZone(ZoneId.systemDefault())
                .format(DEVICE_AUDIT_TIME_FORMATTER)
        }.getOrDefault("--:--:--")
        return DeviceAuditUiItem(
            id = entry.id,
            timeText = timeText,
            actionLabel = entry.action.name,
            channelLabel = entry.channel.name,
            targetPackage = entry.targetPackage,
            targetSummary = entry.targetSummary,
            allowed = entry.allowed,
            resultSummary = entry.resultSummary,
        )
    }

    // ========================================================================
    // Stream-JSON Event Processing
    // ========================================================================

    private fun handleRawStdoutLine(line: String) {
        if (line.isBlank()) return
        val parsed = StreamJsonCodec.parseOutputLine(line)
        parsed.fold(
            onSuccess = { event -> handleStreamEvent(event) },
            onFailure = { err ->
                _uiState.update { state ->
                    state.copy(
                        stderrLines = (state.stderrLines + "[stream-parse] ${err.message}: ${line.take(120)}")
                            .takeLast(MAX_STDERR_LINES),
                    )
                }
            },
        )
    }

    private fun handleStreamEvent(event: StreamOutputEvent) {
        when (event) {
            is StreamOutputEvent.Init -> {
                if (event.conversationId.isNotBlank()) {
                    activeRemoteConversationId = event.conversationId
                }
                _uiState.update { state ->
                    val notice = ChatMessageItem.SystemNotice(
                        id = nextMessageId("init"),
                        turnNumber = activeTurnSeq.coerceAtLeast(1),
                        title = "会话已连接",
                        detail = "cwd: ${event.init.cwd} · mode: ${event.init.permissionMode}",
                        isError = false,
                        timestampEpochMs = clock(),
                    )
                    state.copy(
                        conversationId = event.conversationId,
                        sessionCwd = event.init.cwd,
                        sessionTools = event.init.tools,
                        selectedModel = event.init.model?.takeIf { it.isNotBlank() } ?: state.selectedModel,
                        messages = if (state.messages.none { it is ChatMessageItem.SystemNotice && it.title == "会话已连接" }) {
                            state.messages + notice
                        } else {
                            state.messages
                        },
                    )
                }
                snapshotCurrentConversationLocked()
            }

            is StreamOutputEvent.StepUpdate -> {
                if (turnCompleted) {
                    activeTurnSeq += 1
                    turnCompleted = false
                }
                applyStepUpdate(event.stepUpdate, activeTurnSeq.coerceAtLeast(1))
            }

            is StreamOutputEvent.Result -> {
                val res = event.result
                val turnSeq = activeTurnSeq.coerceAtLeast(1)
                val effectiveTurnNumber = maxOf(if (res.numTurns > 0) res.numTurns else turnSeq, turnSeq)
                val processMetrics = tokenAccumulator.recordTurnResult(res.usage, effectiveTurnNumber)
                val totalCumulative = addTokenUsage(archivedCumulativeUsage, processMetrics.cumulative)
                val metrics = TurnUsageMetrics(
                    turnNumber = effectiveTurnNumber,
                    turnDelta = processMetrics.turnDelta,
                    cumulative = totalCumulative,
                )

                _uiState.update { state ->
                    val stoppedMessages = stopStreamingMarkers(state.messages).toMutableList()
                    val hasAgentTextInTurn = stoppedMessages.any {
                        it is ChatMessageItem.AgentMessage && it.turnNumber == turnSeq && it.content.isNotBlank()
                    }
                    if (!hasAgentTextInTurn && res.response.isNotBlank()) {
                        stoppedMessages += ChatMessageItem.AgentMessage(
                            id = "agent-$turnSeq-result",
                            turnNumber = turnSeq,
                            stepIndex = Int.MAX_VALUE,
                            content = res.response,
                            isStreaming = false,
                            durationSeconds = res.durationSeconds,
                            stepUsage = metrics.turnDelta,
                            timestampEpochMs = clock(),
                        )
                    } else if (hasAgentTextInTurn && hasNonZeroUsage(metrics.turnDelta)) {
                        val turnHasExistingUsage = stoppedMessages.any { item ->
                            item.turnNumber == turnSeq && (
                                (item is ChatMessageItem.AgentMessage && item.stepUsage != null) ||
                                    (item is ChatMessageItem.ToolStep && item.stepUsage != null)
                                )
                        }
                        if (!turnHasExistingUsage) {
                            val lastAgentIdx = stoppedMessages.indexOfLast {
                                it is ChatMessageItem.AgentMessage && it.turnNumber == turnSeq
                            }
                            if (lastAgentIdx >= 0) {
                                val existingAgent = stoppedMessages[lastAgentIdx] as ChatMessageItem.AgentMessage
                                stoppedMessages[lastAgentIdx] = existingAgent.copy(
                                    stepUsage = metrics.turnDelta,
                                    durationSeconds = existingAgent.durationSeconds ?: res.durationSeconds,
                                )
                            }
                        }
                    }
                    if (res.status != ResultStatus.SUCCESS) {
                        val isErr = res.status == ResultStatus.ERROR || res.status == ResultStatus.INVALID
                        stoppedMessages += ChatMessageItem.SystemNotice(
                            id = nextMessageId("result-status"),
                            turnNumber = turnSeq,
                            title = "轮次状态: ${AgyFormatters.resultStatusLabel(res.status)}",
                            detail = res.error ?: "第 $effectiveTurnNumber 轮已结束 (${res.status.name})",
                            isError = isErr,
                            timestampEpochMs = clock(),
                        )
                    }

                    if (res.conversationId.isNotBlank()) {
                        activeRemoteConversationId = res.conversationId
                    }
                    state.copy(
                        conversationId = res.conversationId.ifBlank { state.conversationId },
                        isTurnStreaming = false,
                        messages = stoppedMessages,
                        cumulativeUsage = metrics.cumulative,
                        latestTurnMetrics = metrics,
                        turnHistory = state.turnHistory + metrics,
                    )
                }

                turnCompleted = true
                snapshotCurrentConversationLocked()
                if (processManager.state.value is AgyProcessState.Running) {
                    foregroundServiceController?.syncState(ForegroundServiceState.ActiveIdle)
                }
                refreshAccountQuota(force = false)
            }

            is StreamOutputEvent.Unknown -> {
                // Forward-compatible no-op for unknown telemetry frames.
            }
        }
    }

    private fun applyStepUpdate(step: StepUpdatePayload, turnSeq: Int) {
        val type = step.stepType.lowercase()
        if (type == "user_input") {
            _uiState.update { state ->
                state.copy(
                    conversationId = step.conversationId.ifBlank { state.conversationId },
                    isTurnStreaming = true,
                )
            }
            return
        }

        val isThinking = type.contains("think") || type.contains("thought") || type.contains("reason")
        val isTool = !isThinking && (
            step.toolInfo != null ||
                step.toolName != null ||
                type.contains("tool") ||
                step.subagentInfo != null
            )

        _uiState.update { state ->
            val list = state.messages.toMutableList()
            when {
                isThinking -> {
                    val targetId = "think-$turnSeq-${step.stepIndex}"
                    val idx = list.indexOfFirst { it.id == targetId }
                    if (idx >= 0) {
                        val prev = list[idx] as ChatMessageItem.ThinkingStep
                        list[idx] = prev.copy(
                            content = prev.content + step.textDelta.orEmpty(),
                            isStreaming = step.state == StepState.ACTIVE,
                            durationSeconds = step.durationSeconds ?: prev.durationSeconds,
                        )
                    } else {
                        list += ChatMessageItem.ThinkingStep(
                            id = targetId,
                            turnNumber = turnSeq,
                            stepIndex = step.stepIndex,
                            content = step.textDelta.orEmpty(),
                            isStreaming = step.state == StepState.ACTIVE,
                            durationSeconds = step.durationSeconds,
                            timestampEpochMs = clock(),
                        )
                    }
                }

                isTool -> {
                    val targetId = "tool-$turnSeq-${step.stepIndex}"
                    val idx = list.indexOfFirst { it.id == targetId }
                    val resolvedName = step.toolInfo?.name ?: step.toolName ?: "tool"
                    val paramsText = step.toolInfo?.parameters?.toString()
                    val subagentsList = step.subagentInfo?.subagents.orEmpty()
                    if (idx >= 0) {
                        val prev = list[idx] as ChatMessageItem.ToolStep
                        list[idx] = prev.copy(
                            toolName = resolvedName,
                            state = step.state,
                            parametersJson = paramsText ?: prev.parametersJson,
                            output = step.toolInfo?.output ?: prev.output,
                            errorType = step.toolInfo?.error?.type ?: prev.errorType,
                            errorMessage = step.toolInfo?.error?.message ?: prev.errorMessage,
                            subagents = if (subagentsList.isNotEmpty()) subagentsList else prev.subagents,
                            durationSeconds = step.durationSeconds ?: prev.durationSeconds,
                            stepUsage = step.usage ?: prev.stepUsage,
                        )
                    } else {
                        list += ChatMessageItem.ToolStep(
                            id = targetId,
                            turnNumber = turnSeq,
                            stepIndex = step.stepIndex,
                            toolName = resolvedName,
                            state = step.state,
                            parametersJson = paramsText,
                            output = step.toolInfo?.output,
                            errorType = step.toolInfo?.error?.type,
                            errorMessage = step.toolInfo?.error?.message,
                            subagents = subagentsList,
                            durationSeconds = step.durationSeconds,
                            stepUsage = step.usage,
                            timestampEpochMs = clock(),
                        )
                    }
                }

                else -> {
                    val targetId = "agent-$turnSeq-${step.stepIndex}"
                    val idx = list.indexOfFirst { it.id == targetId }
                    if (idx >= 0) {
                        val prev = list[idx] as ChatMessageItem.AgentMessage
                        list[idx] = prev.copy(
                            content = prev.content + step.textDelta.orEmpty(),
                            isStreaming = step.state == StepState.ACTIVE,
                            durationSeconds = step.durationSeconds ?: prev.durationSeconds,
                            stepUsage = step.usage ?: prev.stepUsage,
                        )
                    } else {
                        list += ChatMessageItem.AgentMessage(
                            id = targetId,
                            turnNumber = turnSeq,
                            stepIndex = step.stepIndex,
                            content = step.textDelta.orEmpty(),
                            isStreaming = step.state == StepState.ACTIVE,
                            durationSeconds = step.durationSeconds,
                            stepUsage = step.usage,
                            timestampEpochMs = clock(),
                        )
                    }
                }
            }

            state.copy(
                conversationId = step.conversationId.ifBlank { state.conversationId },
                isTurnStreaming = true,
                messages = list,
            )
        }
    }

    private fun persistSettings(transform: (AgyDesktopSettings) -> AgyDesktopSettings) {
        val store = settingsStore ?: return
        val updated = transform(store.load())
        store.save(updated)
    }

    private suspend fun buildProcessConfig(launchMode: AgyLaunchMode): AgyProcessConfig {
        val state = _uiState.value
        val isolation = workspaceSandbox.isolationPaths()
        val workspaceRoot = workspaceSandbox.activeWorkspace.value?.rootPath
            ?: state.activeWorkspace?.rootPath
            ?: isolation.homeDir

        val authEnv = authManager.resolveLaunchEnv()
        val proxyEnv = state.proxyConfig.toEnvMap()
        val baseOverrides = authEnv + proxyEnv
        val isolatedEnv = workspaceSandbox.buildIsolatedEnvironment(baseOverrides)
        var mergedEnv = baseOverrides + isolatedEnv

        // When the execution environment is a real SSH cloud host, ensure the local loopback MCP
        // bridge is running and inject its endpoint URL + Bearer token into the libagy.so session
        // environment so the CLI can mount the built-in SSH MCP server. The token is never logged.
        val bridge = sshCommandBridge
        if (state.activeSshHostId != null && bridge != null) {
            var endpoint = bridge.endpointInfo.value
            if (endpoint == null) {
                runCatching { sshMcp.start() }
                endpoint = bridge.endpointInfo.value
            }
            if (endpoint != null) {
                val registrar = mcpAutoRegistrar
                if (registrar != null && !registrar.registrationStateFlow.value.sshMcpRegistered) {
                    runCatching { registrar.registerSshMcp(endpoint.url, endpoint.authToken) }
                }
                mergedEnv = mergedEnv + mapOf(
                    "AGY_SSH_MCP_ENDPOINT_URL" to endpoint.url,
                    "AGY_SSH_MCP_BEARER_TOKEN" to endpoint.authToken,
                )
            }
        }

        val safeAppDataDir = isolation.appDataDir
            .trim()
            .takeIf { it.isNotEmpty() && !it.contains('/') && !it.contains('\\') }
            ?: "antigravity-cli"

        // Resolve the model + effort pair through the catalog mapper so the CLI never receives a
        // suffixed `--model` together with a conflicting `--effort`.
        val (cliModel, cliEffort) = ModelCatalogMapper.resolveCliModelAndEffort(
            familyOrModelId = state.selectedModel,
            effort = state.selectedEffort,
            availableIds = state.availableModels,
        )

        return AgyProcessConfig(
            workspaceRoot = workspaceRoot,
            homeDir = isolation.homeDir,
            tmpDir = isolation.tmpDir,
            appDataDir = safeAppDataDir,
            launchMode = launchMode,
            model = cliModel.takeIf { it.isNotBlank() },
            effort = cliEffort,
            conversationId = activeRemoteConversationId,
            permissionMode = state.selectedPermissionMode,
            harnessMode = state.selectedHarnessMode,
            sandboxEnabled = state.terminalSandboxEnabled,
            envOverrides = mergedEnv,
        )
    }

    private fun stopStreamingMarkers(messages: List<ChatMessageItem>): List<ChatMessageItem> =
        messages.map { item ->
            when (item) {
                is ChatMessageItem.AgentMessage -> if (item.isStreaming) item.copy(isStreaming = false) else item
                is ChatMessageItem.ThinkingStep -> if (item.isStreaming) item.copy(isStreaming = false) else item
                is ChatMessageItem.ToolStep -> if (item.state == StepState.ACTIVE) {
                    item.copy(state = StepState.DONE)
                } else {
                    item
                }
                is ChatMessageItem.User, is ChatMessageItem.SystemNotice -> item
            }
        }

    private fun readFilePreviewSafe(file: File, relativePath: String): WorkspaceFilePreview {
        if (!file.exists()) {
            return WorkspaceFilePreview(
                relativePath = relativePath,
                content = "",
                isTruncated = false,
                totalBytes = 0L,
                errorMessage = "文件不存在: $relativePath",
            )
        }
        if (file.isDirectory) {
            return WorkspaceFilePreview(
                relativePath = relativePath,
                content = "",
                isTruncated = false,
                totalBytes = 0L,
                errorMessage = "目标是目录，无法作为文本预览",
            )
        }
        return runCatching {
            val totalLength = file.length()
            val bytesToRead = totalLength.coerceAtMost(MAX_PREVIEW_BYTES.toLong()).toInt()
            val buffer = ByteArray(bytesToRead)
            RandomAccessFile(file, "r").use { raf ->
                raf.readFully(buffer)
            }
            WorkspaceFilePreview(
                relativePath = relativePath,
                content = String(buffer, StandardCharsets.UTF_8),
                isTruncated = totalLength > MAX_PREVIEW_BYTES,
                totalBytes = totalLength,
                errorMessage = null,
            )
        }.getOrElse { err ->
            WorkspaceFilePreview(
                relativePath = relativePath,
                content = "",
                isTruncated = false,
                totalBytes = 0L,
                errorMessage = "读取文件失败: ${err.message ?: "未知错误"}",
            )
        }
    }

    private fun isValidEntryName(name: String): Boolean {
        if (name.isEmpty() || name == "." || name == "..") return false
        if (name.contains('/') || name.contains('\\') || name.contains('\u0000')) return false
        return true
    }

    private fun ensureActiveConversationLocked(
        firstUserPrompt: String? = null,
        nowEpochMs: Long = clock(),
    ): String {
        val currentId = activeLocalConversationId
        if (currentId != null) {
            val existing = conversationRecords[currentId]
            if (existing != null) {
                val updatedTitle = if (
                    !firstUserPrompt.isNullOrBlank() &&
                    (existing.title.isBlank() || existing.title == "新对话")
                ) {
                    firstUserPrompt.trim().take(24)
                } else {
                    existing.title
                }
                conversationRecords[currentId] = existing.copy(
                    title = updatedTitle,
                    lastMessageAtEpochMs = nowEpochMs,
                )
                return currentId
            }
        }
        val newId = nextConversationId(nowEpochMs)
        val title = firstUserPrompt?.trim()?.take(24)?.ifBlank { "新对话" } ?: "新对话"
        conversationRecords[newId] = StoredConversation(
            id = newId,
            remoteConversationId = activeRemoteConversationId,
            title = title,
            lastMessageAtEpochMs = nowEpochMs,
            messages = _uiState.value.messages,
        )
        activeLocalConversationId = newId
        return newId
    }

    private fun snapshotOrPruneCurrentConversationLocked(leavingForId: String?) {
        val currentId = activeLocalConversationId
        val state = _uiState.value
        if (
            currentId != null &&
            leavingForId != null &&
            currentId != leavingForId &&
            state.messages.isEmpty() &&
            conversationRecords.size > 1
        ) {
            val existing = conversationRecords[currentId]
            if (existing != null && existing.messages.isEmpty() && !existing.isPinned && !existing.isArchived) {
                conversationRecords.remove(currentId)
                persistConversations()
                return
            }
        }
        snapshotCurrentConversationLocked()
    }

    private fun snapshotCurrentConversationLocked() {
        val state = _uiState.value
        val currentId = activeLocalConversationId ?: run {
            if (state.messages.isEmpty()) return
            ensureActiveConversationLocked(
                firstUserPrompt = state.messages.filterIsInstance<ChatMessageItem.User>().firstOrNull()?.text,
            )
        }
        val existing = conversationRecords[currentId]
        val firstUserText = state.messages.filterIsInstance<ChatMessageItem.User>().firstOrNull()?.text
        val resolvedTitle = when {
            existing != null && existing.title.isNotBlank() && existing.title != "新对话" -> existing.title
            !firstUserText.isNullOrBlank() -> firstUserText.trim().take(24)
            else -> existing?.title ?: "新对话"
        }
        val lastTimestamp = state.messages.lastOrNull()?.timestampEpochMs
            ?: existing?.lastMessageAtEpochMs
            ?: clock()
        conversationRecords[currentId] = StoredConversation(
            id = currentId,
            remoteConversationId = activeRemoteConversationId ?: existing?.remoteConversationId,
            title = resolvedTitle,
            lastMessageAtEpochMs = lastTimestamp,
            messages = stopStreamingMarkers(state.messages),
            cumulativeUsage = state.cumulativeUsage,
            turnHistory = state.turnHistory,
            isPinned = existing?.isPinned ?: false,
            hasError = existing?.hasError ?: false,
            projectId = existing?.projectId?.ifBlank { StoredConversation.DEFAULT_PROJECT_ID }
                ?: StoredConversation.DEFAULT_PROJECT_ID,
            isArchived = existing?.isArchived ?: false,
            environment = existing?.environment?.ifBlank { StoredConversation.DEFAULT_ENVIRONMENT }
                ?: StoredConversation.DEFAULT_ENVIRONMENT,
            modelSlug = if (state.activeBrainRoute == ActiveBrainRoute.SECONDARY_API) {
                state.activeSecondaryApiProfile?.modelId?.takeIf { it.isNotBlank() } ?: state.selectedModel
            } else {
                state.selectedModel
            },
            brainRoute = state.activeBrainRoute.name,
        )
        _uiState.update { it.copy(conversations = sortedConversationSummaries()) }
        persistConversations()
    }

    private data class RestoredUsageState(
        val cumulativeUsage: TokenUsage,
        val turnHistory: List<TurnUsageMetrics>,
        val latestTurnMetrics: TurnUsageMetrics?,
    )

    private fun rehydrateConversationUsage(conversation: StoredConversation?): RestoredUsageState {
        if (conversation == null) {
            return RestoredUsageState(
                cumulativeUsage = TokenUsage.ZERO,
                turnHistory = emptyList(),
                latestTurnMetrics = null,
            )
        }

        if (conversation.turnHistory.isNotEmpty()) {
            val cumulative = if (hasNonZeroUsage(conversation.cumulativeUsage)) {
                conversation.cumulativeUsage
            } else {
                conversation.turnHistory.last().cumulative
            }
            return RestoredUsageState(
                cumulativeUsage = cumulative,
                turnHistory = conversation.turnHistory,
                latestTurnMetrics = conversation.turnHistory.lastOrNull(),
            )
        }

        val perTurnDeltas = linkedMapOf<Int, TokenUsage>()
        for (item in conversation.messages) {
            val usage = when (item) {
                is ChatMessageItem.AgentMessage -> item.stepUsage
                is ChatMessageItem.ToolStep -> item.stepUsage
                else -> null
            } ?: continue
            if (!hasNonZeroUsage(usage)) continue
            val turnKey = item.turnNumber.coerceAtLeast(1)
            val prev = perTurnDeltas[turnKey] ?: TokenUsage.ZERO
            perTurnDeltas[turnKey] = addTokenUsage(prev, usage)
        }

        if (perTurnDeltas.isNotEmpty()) {
            val derivedHistory = mutableListOf<TurnUsageMetrics>()
            var runningCumulative = TokenUsage.ZERO
            for (turnNum in perTurnDeltas.keys.sorted()) {
                val delta = perTurnDeltas.getValue(turnNum)
                runningCumulative = addTokenUsage(runningCumulative, delta)
                derivedHistory += TurnUsageMetrics(
                    turnNumber = turnNum,
                    turnDelta = delta,
                    cumulative = runningCumulative,
                )
            }
            val cumulative = if (hasNonZeroUsage(conversation.cumulativeUsage)) {
                conversation.cumulativeUsage
            } else {
                runningCumulative
            }
            return RestoredUsageState(
                cumulativeUsage = cumulative,
                turnHistory = derivedHistory,
                latestTurnMetrics = derivedHistory.lastOrNull(),
            )
        }

        if (hasNonZeroUsage(conversation.cumulativeUsage)) {
            val turnNum = conversation.messages.maxOfOrNull { it.turnNumber }?.coerceAtLeast(1) ?: 1
            val syntheticTurn = TurnUsageMetrics(
                turnNumber = turnNum,
                turnDelta = conversation.cumulativeUsage,
                cumulative = conversation.cumulativeUsage,
            )
            return RestoredUsageState(
                cumulativeUsage = conversation.cumulativeUsage,
                turnHistory = listOf(syntheticTurn),
                latestTurnMetrics = syntheticTurn,
            )
        }

        return RestoredUsageState(
            cumulativeUsage = TokenUsage.ZERO,
            turnHistory = emptyList(),
            latestTurnMetrics = null,
        )
    }

    private fun addTokenUsage(a: TokenUsage, b: TokenUsage): TokenUsage = TokenUsage(
        inputTokens = a.inputTokens + b.inputTokens,
        outputTokens = a.outputTokens + b.outputTokens,
        thinkingTokens = a.thinkingTokens + b.thinkingTokens,
        cacheReadTokens = a.cacheReadTokens + b.cacheReadTokens,
        totalTokens = a.totalTokens + b.totalTokens,
    )

    private fun hasNonZeroUsage(usage: TokenUsage): Boolean =
        usage.inputTokens > 0L ||
            usage.outputTokens > 0L ||
            usage.thinkingTokens > 0L ||
            usage.cacheReadTokens > 0L ||
            usage.totalTokens > 0L

    private fun sortedConversationSummaries(): List<ConversationSummary> =
        conversationRecords.values
            .sortedWith(
                compareByDescending<StoredConversation> { it.isPinned }
                    .thenByDescending { it.lastMessageAtEpochMs },
            )
            .map { it.toSummary() }

    fun showBanner(message: String) {
        if (message.isBlank()) return
        _uiState.update { it.copy(bannerMessage = message) }
    }

    fun onConversationSearchQueryChange(query: String) {
        _uiState.update { it.copy(conversationSearchQuery = query) }
    }

    fun togglePinConversation(conversationId: String) {
        val existing = conversationRecords[conversationId] ?: return
        val updated = existing.copy(isPinned = !existing.isPinned)
        conversationRecords[conversationId] = updated
        persistConversations()
        _uiState.update {
            it.copy(
                conversations = sortedConversationSummaries(),
                bannerMessage = if (updated.isPinned) "已置顶会话" else "已取消置顶",
            )
        }
    }

    fun renameConversation(conversationId: String, newTitle: String) {
        val trimmed = newTitle.trim()
        if (trimmed.isEmpty()) return
        val existing = conversationRecords[conversationId] ?: return
        conversationRecords[conversationId] = existing.copy(title = trimmed)
        persistConversations()
        _uiState.update {
            it.copy(
                conversations = sortedConversationSummaries(),
                bannerMessage = "已重命名为「$trimmed」",
            )
        }
    }

    fun editAndResendUserMessage(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        _uiState.update {
            it.copy(
                composerInput = trimmed,
                bannerMessage = "已填充至输入框，修改后即可重发",
            )
        }
    }

    fun regenerateLastTurn() {
        val lastUserText = _uiState.value.messages
            .filterIsInstance<ChatMessageItem.User>()
            .lastOrNull()
            ?.text
            ?.trim()
        if (lastUserText.isNullOrEmpty()) {
            showBanner("暂无可重新生成的用户提问")
            return
        }
        sendMessage(lastUserText)
    }

    fun sendCompactCommand() {
        _uiState.update { it.copy(isTokenSheetVisible = false) }
        sendMessage("/compact")
    }

    fun openPermissionModeSheet() {
        _uiState.update { it.copy(isPermissionModeSheetVisible = true) }
    }

    fun dismissPermissionModeSheet() {
        _uiState.update { it.copy(isPermissionModeSheetVisible = false) }
    }

    fun selectPermissionPreset(preset: AgentPermissionPreset) {
        _uiState.update {
            it.copy(
                selectedPermissionPreset = preset,
                selectedPermissionMode = preset.contractMode,
                selectedHarnessMode = preset.harnessMode,
                isPermissionModeSheetVisible = false,
            )
        }
        val executionMode = when (preset.contractMode) {
            AgyPermissionMode.REQUEST_REVIEW -> ExecutionMode.REQUEST_REVIEW
            AgyPermissionMode.PROCEED_IN_SANDBOX -> ExecutionMode.ACCEPT_EDITS
            AgyPermissionMode.STRICT -> ExecutionMode.PLAN
        }
        persistSettings {
            it.copy(
                executionMode = executionMode,
                harnessMode = preset.harnessMode,
            )
        }
    }

    fun onMarketSearchQueryChange(query: String) {
        _uiState.update { it.copy(marketSearchQuery = query) }
    }

    fun selectMarketCategory(category: MarketPluginCategory) {
        _uiState.update { it.copy(selectedMarketCategory = category) }
    }

    fun selectMarketSourceFilter(source: PluginCatalogSource?) {
        _uiState.update { it.copy(selectedMarketSourceFilter = source) }
    }

    fun openGitHubInstallDialog() {
        _uiState.update { it.copy(isGitHubInstallDialogVisible = true) }
    }

    fun dismissGitHubInstallDialog() {
        _uiState.update { it.copy(isGitHubInstallDialogVisible = false) }
    }

    fun onGitHubInstallUrlChange(url: String) {
        _uiState.update { it.copy(githubInstallUrlInput = url) }
    }

    fun updateExternalMarketPlugins(items: List<MarketPluginItem>) {
        _uiState.update { state ->
            val installedMap = state.installedPlugins.associateBy { it.id }
            val merged = items.map { item ->
                val inst = installedMap[item.id]
                if (inst != null) {
                    item.copy(
                        installedVersion = inst.version ?: item.version,
                        enabled = inst.enabled,
                    )
                } else {
                    item
                }
            }
            state.copy(marketPlugins = merged, isMarketLoading = false, marketError = null)
        }
    }

    fun refreshMarketPlugins() {
        val market = marketService
        if (market != null) {
            _uiState.update { it.copy(isMarketLoading = true, marketError = null) }
            scope.launch {
                market.fetchCatalog(forceRefresh = true).fold(
                    onSuccess = { _ -> _uiState.update { it.copy(isMarketLoading = false) } },
                    onFailure = { err ->
                        _uiState.update {
                            it.copy(
                                isMarketLoading = false,
                                marketError = err.message ?: "无法拉取插件市场目录",
                            )
                        }
                    },
                )
            }
            return
        }
        if (onRefreshMarket != null) {
            _uiState.update { it.copy(isMarketLoading = true, marketError = null) }
            onRefreshMarket.invoke()
        } else {
            _uiState.update { state ->
                val installedMap = state.installedPlugins.associateBy { it.id }
                val synced = state.marketPlugins.map { item ->
                    val inst = installedMap[item.id]
                    item.copy(
                        installedVersion = inst?.version ?: item.installedVersion,
                        enabled = inst?.enabled ?: item.enabled,
                    )
                }
                state.copy(
                    marketPlugins = synced,
                    isMarketLoading = false,
                    bannerMessage = "已刷新本地插件市场目录",
                )
            }
        }
    }

    fun installMarketPlugin(item: MarketPluginItem) {
        val market = marketService
        if (market != null) {
            // Rebuild the full catalog entry so native install can use sha256 + tarball URL.
            val entry = market.catalogState.value.plugins.firstOrNull { it.slug == item.id }
            if (entry != null) {
                _uiState.update { it.copy(isMarketLoading = true, marketError = null) }
                scope.launch {
                    market.installMarketPlugin(entry).fold(
                        onSuccess = { _ ->
                            _uiState.update { state ->
                                val updatedMarket = state.marketPlugins.map { candidate ->
                                    if (candidate.id == item.id) {
                                        candidate.copy(installedVersion = candidate.version, enabled = true)
                                    } else {
                                        candidate
                                    }
                                }
                                val updatedInstalled = if (state.installedPlugins.any { it.id == item.id }) {
                                    state.installedPlugins.map { p ->
                                        if (p.id == item.id) p.copy(version = item.version, enabled = true) else p
                                    }
                                } else {
                                    state.installedPlugins + PluginEntry(
                                        id = item.id,
                                        displayName = item.name,
                                        version = item.version,
                                        description = item.description,
                                        enabled = true,
                                        marketplace = item.marketplace,
                                    )
                                }
                                state.copy(
                                    marketPlugins = updatedMarket,
                                    installedPlugins = updatedInstalled,
                                    isMarketLoading = false,
                                    bannerMessage = if (item.hasUpdate) {
                                        "已更新插件 ${item.name} 至 v${item.version}"
                                    } else {
                                        "已安装插件 ${item.name}"
                                    },
                                )
                            }
                            refreshPlugins()
                            refreshMarketCatalog()
                        },
                        onFailure = { err ->
                            _uiState.update {
                                it.copy(
                                    isMarketLoading = false,
                                    marketError = err.message ?: "安装插件 ${item.name} 失败",
                                )
                            }
                        },
                    )
                }
                return
            }
        }
        // Degraded path (no market service or no catalog entry): forward to integration callback.
        onInstallMarketPlugin?.invoke(item)
        _uiState.update { state ->
            val updatedMarket = state.marketPlugins.map { candidate ->
                if (candidate.id == item.id) {
                    candidate.copy(installedVersion = candidate.version, enabled = true)
                } else {
                    candidate
                }
            }
            val alreadyInstalled = state.installedPlugins.any { it.id == item.id }
            val updatedInstalled = if (alreadyInstalled) {
                state.installedPlugins.map { p ->
                    if (p.id == item.id) p.copy(version = item.version, enabled = true) else p
                }
            } else {
                state.installedPlugins + PluginEntry(
                    id = item.id,
                    displayName = item.name,
                    version = item.version,
                    description = item.description,
                    enabled = true,
                    marketplace = item.marketplace,
                )
            }
            state.copy(
                marketPlugins = updatedMarket,
                installedPlugins = updatedInstalled,
                bannerMessage = if (item.hasUpdate) "已更新插件 ${item.name} 至 v${item.version}" else "已安装插件 ${item.name}",
            )
        }
    }

    fun setMarketPluginEnabled(pluginId: String, enabled: Boolean) {
        setPluginEnabled(pluginId, enabled)
        _uiState.update { state ->
            state.copy(
                marketPlugins = state.marketPlugins.map { item ->
                    if (item.id == pluginId) item.copy(enabled = enabled) else item
                },
            )
        }
    }

    fun uninstallMarketPlugin(pluginId: String) {
        uninstallPlugin(pluginId)
        _uiState.update { state ->
            state.copy(
                marketPlugins = state.marketPlugins.map { item ->
                    if (item.id == pluginId) item.copy(installedVersion = null, enabled = false) else item
                },
            )
        }
    }

    fun installPluginFromGitHubUrl(rawUrl: String) {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty() || (!trimmed.startsWith("https://") && !trimmed.startsWith("http://"))) {
            _uiState.update { it.copy(extensionNotice = "请输入有效的 GitHub 仓库链接（https://github.com/...）") }
            return
        }
        val repoName = trimmed.trimEnd('/').substringAfterLast('/').removeSuffix(".git").ifBlank { "custom-plugin" }

        // Prefer the real `libagy.so plugin install <url>` + native SHA-256/Zip-Slip fallback bridge.
        val manager = pluginManager
        if (manager != null) {
            _uiState.update { it.copy(isMarketLoading = true, marketError = null) }
            scope.launch {
                manager.installPlugin(trimmed).fold(
                    onSuccess = {
                        _uiState.update { state ->
                            val newEntry = PluginEntry(
                                id = repoName,
                                displayName = repoName,
                                version = "git",
                                description = "来自 GitHub：$trimmed",
                                enabled = true,
                                marketplace = "github",
                            )
                            val updatedInstalled = if (state.installedPlugins.any { it.id == repoName }) {
                                state.installedPlugins.map { p -> if (p.id == repoName) newEntry else p }
                            } else {
                                state.installedPlugins + newEntry
                            }
                            state.copy(
                                installedPlugins = updatedInstalled,
                                isGitHubInstallDialogVisible = false,
                                githubInstallUrlInput = "",
                                isMarketLoading = false,
                                bannerMessage = "已安装 GitHub 插件：$repoName",
                            )
                        }
                        refreshPlugins()
                        refreshMarketCatalog()
                    },
                    onFailure = { err ->
                        _uiState.update {
                            it.copy(
                                isMarketLoading = false,
                                extensionNotice = err.message ?: "从 GitHub 安装插件失败",
                                isGitHubInstallDialogVisible = false,
                            )
                        }
                    },
                )
            }
            return
        }

        onInstallFromGitHubUrl?.invoke(trimmed)
        _uiState.update { state ->
            val newEntry = PluginEntry(
                id = repoName,
                displayName = repoName,
                version = "git",
                description = "来自 GitHub：$trimmed",
                enabled = true,
                marketplace = "github",
            )
            val updatedInstalled = if (state.installedPlugins.any { it.id == repoName }) {
                state.installedPlugins
            } else {
                state.installedPlugins + newEntry
            }
            state.copy(
                installedPlugins = updatedInstalled,
                isGitHubInstallDialogVisible = false,
                githubInstallUrlInput = "",
                bannerMessage = "已提交安装 GitHub 插件：$repoName",
            )
        }
    }

    // ========================================================================
    // M2 Multi-tab browser persistence & bookmarks
    // ========================================================================

    private fun applyBrowserSnapshot(snapshot: BrowserStateSnapshot) {
        _uiState.update { state ->
            state.copy(
                browserTabs = snapshot.tabs,
                activeBrowserTabId = snapshot.activeTabId,
                browserBookmarks = snapshot.bookmarks,
            )
        }
    }

    fun openBrowserTab(url: String, title: String = "") {
        val repo = browserTabRepository
        if (repo != null) {
            runCatching { repo.openTab(url, title) }
                .onSuccess { applyBrowserSnapshot(it) }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(bannerMessage = err.message ?: "无法打开该浏览器地址")
                    }
                }
            return
        }
        val normalized = FileBrowserTabRepository.normalizeBrowserUrl(url)
        if (normalized == null) {
            _uiState.update { it.copy(bannerMessage = "仅允许 http:// 或 https:// 网址") }
            return
        }
        val newTab = BrowserTabRecord(
            id = "tab-${UUID.randomUUID()}",
            title = title.trim().ifEmpty { FileBrowserTabRepository.deriveTitleFromUrl(normalized) },
            url = normalized,
            updatedAtMs = clock(),
        )
        _uiState.update { state ->
            state.copy(
                browserTabs = state.browserTabs + newTab,
                activeBrowserTabId = newTab.id,
            )
        }
    }

    fun closeBrowserTab(tabId: String) {
        val repo = browserTabRepository
        if (repo != null) {
            runCatching { repo.closeTab(tabId) }
                .onSuccess { applyBrowserSnapshot(it) }
            return
        }
        _uiState.update { state ->
            val remaining = state.browserTabs.filterNot { it.id == tabId }
            if (remaining.isEmpty()) {
                val fallback = BrowserTabRecord(
                    id = FileBrowserTabRepository.DEFAULT_TAB_ID,
                    title = FileBrowserTabRepository.DEFAULT_TAB_TITLE,
                    url = FileBrowserTabRepository.DEFAULT_TAB_URL,
                    updatedAtMs = clock(),
                )
                state.copy(
                    browserTabs = listOf(fallback),
                    activeBrowserTabId = fallback.id,
                )
            } else {
                val nextActive = if (state.activeBrowserTabId == tabId) {
                    remaining.last().id
                } else {
                    state.activeBrowserTabId
                }
                state.copy(
                    browserTabs = remaining,
                    activeBrowserTabId = nextActive,
                )
            }
        }
    }

    fun selectBrowserTab(tabId: String) {
        val repo = browserTabRepository
        if (repo != null) {
            runCatching { repo.selectTab(tabId) }
                .onSuccess { applyBrowserSnapshot(it) }
            return
        }
        _uiState.update { state ->
            if (state.browserTabs.any { it.id == tabId }) {
                state.copy(activeBrowserTabId = tabId)
            } else {
                state
            }
        }
    }

    fun updateBrowserTab(tabId: String, url: String, title: String = "") {
        val repo = browserTabRepository
        if (repo != null) {
            runCatching { repo.updateTab(tabId, url, title) }
                .onSuccess { applyBrowserSnapshot(it) }
            return
        }
        val normalized = FileBrowserTabRepository.normalizeBrowserUrl(url) ?: return
        val resolvedTitle = title.trim().ifEmpty { FileBrowserTabRepository.deriveTitleFromUrl(normalized) }
        _uiState.update { state ->
            state.copy(
                browserTabs = state.browserTabs.map { tab ->
                    if (tab.id == tabId) {
                        tab.copy(url = normalized, title = resolvedTitle, updatedAtMs = clock())
                    } else {
                        tab
                    }
                },
            )
        }
    }

    fun addBrowserBookmark(title: String, url: String) {
        val repo = browserTabRepository
        if (repo != null) {
            runCatching { repo.addBookmark(title, url) }
                .onSuccess { applyBrowserSnapshot(it) }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(bannerMessage = err.message ?: "无法添加该书签")
                    }
                }
            return
        }
        val normalized = FileBrowserTabRepository.normalizeBrowserUrl(url) ?: return
        val resolvedTitle = title.trim().ifEmpty { FileBrowserTabRepository.deriveTitleFromUrl(normalized) }
        val bookmark = BrowserBookmarkRecord(
            id = "bm-${UUID.randomUUID()}",
            title = resolvedTitle,
            url = normalized,
            createdAtMs = clock(),
        )
        _uiState.update { state ->
            val withoutDup = state.browserBookmarks.filterNot { it.url.equals(normalized, ignoreCase = true) }
            state.copy(browserBookmarks = listOf(bookmark) + withoutDup)
        }
    }

    fun removeBrowserBookmark(bookmarkId: String) {
        val repo = browserTabRepository
        if (repo != null) {
            runCatching { repo.removeBookmark(bookmarkId) }
                .onSuccess { applyBrowserSnapshot(it) }
            return
        }
        _uiState.update { state ->
            state.copy(browserBookmarks = state.browserBookmarks.filterNot { it.id == bookmarkId })
        }
    }

    // ========================================================================
    // M2 Automation tasks & desktop sidecar.json sync
    // ========================================================================

    fun upsertAutomationTask(task: AutomationTaskRecord): Result<AutomationTaskRecord> {
        val engine = automationEngine
        if (engine != null) {
            return engine.upsertTask(task).also { result ->
                result.fold(
                    onSuccess = { saved ->
                        syncAutomationTaskToWorkManager(saved)
                        _uiState.update { state ->
                            state.copy(
                                automationTasks = engine.tasksFlow.value,
                                automationSidecarExportJson = runCatching { engine.exportSidecarJson() }
                                    .getOrDefault(state.automationSidecarExportJson),
                                bannerMessage = "已保存自动化任务：${saved.name}",
                            )
                        }
                    },
                    onFailure = { err ->
                        _uiState.update {
                            it.copy(bannerMessage = "保存自动化任务失败：${err.message ?: "无效任务配置"}")
                        }
                    },
                )
            }
        }
        val validation = CronScheduleParser.validate(task.cronExpression)
        if (validation.isFailure) {
            val err = validation.exceptionOrNull() ?: IllegalArgumentException("无效 Cron 表达式")
            _uiState.update { it.copy(bannerMessage = "保存自动化任务失败：${err.message}") }
            return Result.failure(err)
        }
        val now = clock()
        val normalized = task.copy(
            id = task.id.trim().ifEmpty { "auto-${UUID.randomUUID()}" },
            name = task.name.trim(),
            prompt = task.prompt.trim(),
            cronExpression = validation.getOrThrow().expression,
            projectId = task.projectId.trim().ifEmpty { DesktopParityDefaults.DEFAULT_PROJECT_ID },
            createdAtMs = if (task.createdAtMs > 0L) task.createdAtMs else now,
            nextRunAtMs = if (task.enabled) {
                task.nextRunAtMs ?: CronScheduleParser.nextTriggerAtMs(validation.getOrThrow().expression, now)
            } else {
                null
            },
        )
        syncAutomationTaskToWorkManager(normalized)
        _uiState.update { state ->
            val exists = state.automationTasks.any { it.id == normalized.id }
            val updated = if (exists) {
                state.automationTasks.map { if (it.id == normalized.id) normalized else it }
            } else {
                state.automationTasks + normalized
            }
            state.copy(
                automationTasks = updated,
                bannerMessage = "已保存自动化任务：${normalized.name}",
            )
        }
        return Result.success(normalized)
    }

    fun deleteAutomationTask(taskId: String): Boolean {
        val engine = automationEngine
        if (engine != null) {
            val deleted = engine.deleteTask(taskId)
            if (deleted) {
                cancelAutomationTaskInWorkManager(taskId)
                _uiState.update { state ->
                    state.copy(
                        automationTasks = engine.tasksFlow.value,
                        automationLogs = engine.logsFlow.value,
                        automationSidecarExportJson = runCatching { engine.exportSidecarJson() }
                            .getOrDefault(state.automationSidecarExportJson),
                        bannerMessage = "已删除自动化任务",
                    )
                }
            }
            return deleted
        }
        val existed = _uiState.value.automationTasks.any { it.id == taskId }
        if (existed) {
            cancelAutomationTaskInWorkManager(taskId)
            _uiState.update { state ->
                state.copy(
                    automationTasks = state.automationTasks.filterNot { it.id == taskId },
                    bannerMessage = "已删除自动化任务",
                )
            }
        }
        return existed
    }

    fun toggleAutomationTask(taskId: String, enabled: Boolean): AutomationTaskRecord? {
        val engine = automationEngine
        if (engine != null) {
            val updated = engine.toggleTask(taskId, enabled)
            if (updated != null) {
                if (updated.enabled) {
                    syncAutomationTaskToWorkManager(updated)
                } else {
                    cancelAutomationTaskInWorkManager(updated.id)
                }
                _uiState.update { state ->
                    state.copy(
                        automationTasks = engine.tasksFlow.value,
                        automationSidecarExportJson = runCatching { engine.exportSidecarJson() }
                            .getOrDefault(state.automationSidecarExportJson),
                        bannerMessage = if (enabled) {
                            "已启用自动化任务：${updated.name}"
                        } else {
                            "已暂停自动化任务：${updated.name}"
                        },
                    )
                }
            }
            return updated
        }
        var result: AutomationTaskRecord? = null
        _uiState.update { state ->
            val updatedList = state.automationTasks.map { item ->
                if (item.id == taskId) {
                    val toggled = item.copy(
                        enabled = enabled,
                        nextRunAtMs = if (enabled) {
                            CronScheduleParser.nextTriggerAtMs(item.cronExpression, clock())
                        } else {
                            null
                        },
                    )
                    result = toggled
                    toggled
                } else {
                    item
                }
            }
            state.copy(automationTasks = updatedList)
        }
        result?.let { updated ->
            if (updated.enabled) {
                syncAutomationTaskToWorkManager(updated)
            } else {
                cancelAutomationTaskInWorkManager(updated.id)
            }
        }
        return result
    }

    private fun syncAutomationTaskToWorkManager(task: AutomationTaskRecord) {
        if (task.enabled) {
            runCatching { automationWorkManagerScheduler?.scheduleTask(task) }
            onAutomationScheduleSync?.invoke(task)
        } else {
            cancelAutomationTaskInWorkManager(task.id)
        }
    }

    private fun cancelAutomationTaskInWorkManager(taskId: String) {
        val trimmed = taskId.trim()
        if (trimmed.isEmpty()) return
        runCatching { automationWorkManagerScheduler?.cancelTask(trimmed) }
        onAutomationScheduleCancel?.invoke(trimmed)
    }

    fun runAutomationNow(taskId: String) {
        val engine = automationEngine
        if (engine == null) {
            _uiState.update { it.copy(bannerMessage = "自动化调度引擎未初始化") }
            return
        }
        scope.launch {
            engine.runNow(taskId).fold(
                onSuccess = { log ->
                    _uiState.update { state ->
                        val summaryPreview = log.outputSummary.trim().take(72)
                        val banner = if (log.status == AutomationRunStatus.SUCCEEDED) {
                            "自动化任务执行完成：$summaryPreview"
                        } else {
                            "自动化任务执行失败：$summaryPreview"
                        }
                        state.copy(
                            automationTasks = engine.tasksFlow.value,
                            automationLogs = engine.logsFlow.value,
                            bannerMessage = banner,
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(bannerMessage = "触发自动化任务失败：${err.message ?: "未知错误"}")
                    }
                },
            )
        }
    }

    fun exportAutomationSidecarJson(): String {
        val exported = automationEngine?.let { engine ->
            runCatching { engine.exportSidecarJson() }.getOrDefault("")
        }.orEmpty()
        _uiState.update { it.copy(automationSidecarExportJson = exported) }
        return exported
    }

    fun importAutomationSidecarJson(json: String): Result<Int> {
        val engine = automationEngine
            ?: return Result.failure(IllegalStateException("自动化调度引擎未初始化"))
        return engine.importSidecarJson(json).also { result ->
            result.fold(
                onSuccess = { importedCount ->
                    val tasks = engine.tasksFlow.value
                    runCatching { automationWorkManagerScheduler?.syncAllTasks(tasks) }
                    tasks.forEach { task ->
                        if (task.enabled) {
                            onAutomationScheduleSync?.invoke(task)
                        } else {
                            onAutomationScheduleCancel?.invoke(task.id)
                        }
                    }
                    _uiState.update { state ->
                        state.copy(
                            automationTasks = tasks,
                            automationLogs = engine.logsFlow.value,
                            automationSidecarExportJson = runCatching { engine.exportSidecarJson() }
                                .getOrDefault(state.automationSidecarExportJson),
                            bannerMessage = "已导入 $importedCount 条自动化任务",
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(bannerMessage = "导入 sidecar.json 失败：${err.message ?: "格式无效"}")
                    }
                },
            )
        }
    }

    // ========================================================================
    // M3 Customizations (Skills / Rules / Workflows), Sidecar Host & Official Catalog
    // ========================================================================

    fun refreshCustomizationAssets() {
        val repo = customizationAssetRepository ?: return
        val assets = runCatching { repo.listAssets() }.getOrDefault(emptyList())
        val templates = runCatching { repo.builtinTemplates() }.getOrDefault(emptyList())
        _uiState.update { state ->
            state.copy(
                customizationAssets = assets,
                customizationTemplates = templates,
                slashSuggestions = buildAggregatedSlashSuggestions(assets),
            )
        }
    }

    fun saveCustomizationAsset(
        name: String,
        kind: CustomizationKind,
        scope: CustomizationScope,
        description: String,
        content: String,
        enabled: Boolean = true,
        existingId: String? = null,
    ): Result<CustomizationAssetRecord> {
        val repo = customizationAssetRepository
            ?: return Result.failure(IllegalStateException("自定义资产仓库未初始化"))
        val savedResult = repo.saveAsset(
            name = name,
            kind = kind,
            scope = scope,
            description = description,
            content = content,
            enabled = enabled,
        )
        savedResult.fold(
            onSuccess = { saved ->
                if (!existingId.isNullOrBlank() && existingId != saved.id) {
                    runCatching { repo.deleteAsset(existingId) }
                }
                val refreshed = runCatching { repo.listAssets() }.getOrDefault(emptyList())
                _uiState.update { state ->
                    state.copy(
                        customizationAssets = refreshed,
                        slashSuggestions = buildAggregatedSlashSuggestions(refreshed),
                        bannerMessage = "已保存自定义资产：${saved.name}",
                    )
                }
            },
            onFailure = { err ->
                _uiState.update {
                    it.copy(bannerMessage = "保存自定义资产失败：${err.message ?: "无效资产配置"}")
                }
            },
        )
        return savedResult
    }

    fun toggleCustomizationAsset(
        id: String,
        enabled: Boolean,
    ): Result<CustomizationAssetRecord> {
        val repo = customizationAssetRepository
            ?: return Result.failure(IllegalStateException("自定义资产仓库未初始化"))
        val result = repo.toggleAsset(id = id, enabled = enabled)
        result.fold(
            onSuccess = { updated ->
                val refreshed = runCatching { repo.listAssets() }.getOrDefault(emptyList())
                _uiState.update { state ->
                    state.copy(
                        customizationAssets = refreshed,
                        slashSuggestions = buildAggregatedSlashSuggestions(refreshed),
                        bannerMessage = if (enabled) {
                            "已启用自定义资产：${updated.name}"
                        } else {
                            "已停用自定义资产：${updated.name}"
                        },
                    )
                }
            },
            onFailure = { err ->
                _uiState.update {
                    it.copy(bannerMessage = "更新自定义资产状态失败：${err.message ?: "未找到目标资产"}")
                }
            },
        )
        return result
    }

    fun deleteCustomizationAsset(id: String): Boolean {
        val repo = customizationAssetRepository ?: return false
        val deleted = runCatching { repo.deleteAsset(id) }.getOrDefault(false)
        if (deleted) {
            val refreshed = runCatching { repo.listAssets() }.getOrDefault(emptyList())
            _uiState.update { state ->
                state.copy(
                    customizationAssets = refreshed,
                    slashSuggestions = buildAggregatedSlashSuggestions(refreshed),
                    bannerMessage = "已删除自定义资产",
                )
            }
        }
        return deleted
    }

    fun installCustomizationTemplate(
        templateId: String,
        scope: CustomizationScope,
    ): Result<CustomizationAssetRecord> {
        val repo = customizationAssetRepository
            ?: return Result.failure(IllegalStateException("自定义资产仓库未初始化"))
        val result = repo.installTemplate(templateId = templateId, scope = scope)
        result.fold(
            onSuccess = { installed ->
                val refreshed = runCatching { repo.listAssets() }.getOrDefault(emptyList())
                _uiState.update { state ->
                    state.copy(
                        customizationAssets = refreshed,
                        slashSuggestions = buildAggregatedSlashSuggestions(refreshed),
                        bannerMessage = "已安装官方模板：${installed.name}",
                    )
                }
            },
            onFailure = { err ->
                _uiState.update {
                    it.copy(bannerMessage = "安装官方模板失败：${err.message ?: "模板不存在"}")
                }
            },
        )
        return result
    }

    fun refreshSidecarPanels(
        extraSpecs: List<SidecarPanelSpec> = emptyList(),
        rotateToken: Boolean = true,
    ) {
        val summaries = officialPluginManifestValidator?.let {
            runCatching { it.officialCuratedCatalog() }.getOrDefault(emptyList())
        } ?: _uiState.value.officialPluginSummaries
        val authorizedPanels = collectAndAuthorizeSidecarPanels(
            extraSpecs = extraSpecs,
            rotateToken = rotateToken,
            officialSummaries = summaries,
        )
        _uiState.update { state ->
            val currentActive = state.activeSidecarPanelId
            val nextActive = currentActive?.takeIf { id -> authorizedPanels.any { it.id == id } }
                ?: authorizedPanels.firstOrNull { it.isAuthorized }?.id
                ?: authorizedPanels.firstOrNull()?.id
            state.copy(
                officialPluginSummaries = summaries,
                sidecarPanels = authorizedPanels,
                activeSidecarPanelId = nextActive,
            )
        }
    }

    fun selectSidecarPanel(id: String) {
        val trimmed = id.trim()
        if (trimmed.isEmpty()) return
        _uiState.update { state ->
            val matched = state.sidecarPanels.firstOrNull { it.id == trimmed }
            if (matched != null) {
                state.copy(activeSidecarPanelId = matched.id)
            } else {
                state
            }
        }
    }

    fun openSidecarPane(panelId: String? = null) {
        if (_uiState.value.sidecarPanels.isEmpty()) {
            refreshSidecarPanels(rotateToken = false)
        }
        _uiState.update { state ->
            val targetId = panelId?.trim()?.takeIf { id ->
                id.isNotEmpty() && state.sidecarPanels.any { it.id == id }
            } ?: state.activeSidecarPanelId
                ?: state.sidecarPanels.firstOrNull { it.isAuthorized }?.id
                ?: state.sidecarPanels.firstOrNull()?.id
            state.copy(
                selectedTab = AgyNavTab.CHAT,
                activeAuxiliaryPane = AuxiliaryPaneType.SIDECAR,
                activeSidecarPanelId = targetId,
            )
        }
    }

    fun closeAuxiliaryPane() {
        _uiState.update { it.copy(activeAuxiliaryPane = AuxiliaryPaneType.NONE) }
    }

    // ========================================================================
    // v1.0.0-rc1 Workspace Inspector (Files / Diff / Artifacts), Attachments & Slash Suggestions
    // ========================================================================

    private fun resolveWorkspaceInspector(): WorkspaceInspector? {
        if (workspaceFileInspector != null) return workspaceFileInspector
        val rootDir = resolveActiveWorkspaceRootDirForV1() ?: return null
        return WorkspaceFileInspector(workspaceRoot = rootDir)
    }

    private fun resolveActiveWorkspaceRootDirForV1(): File? {
        val rawPath = workspaceSandbox.activeWorkspace.value?.rootPath
            ?.takeIf { it.isNotBlank() && !it.startsWith("content://", ignoreCase = true) }
            ?: _uiState.value.activeWorkspace?.rootPath
                ?.takeIf { it.isNotBlank() && !it.startsWith("content://", ignoreCase = true) }
            ?: workspaceSandbox.workspaces.value.firstOrNull()?.rootPath
                ?.takeIf { it.isNotBlank() && !it.startsWith("content://", ignoreCase = true) }
            ?: return null
        return File(rawPath)
    }

    fun captureWorkspaceDiffBaseline(snapshots: Map<String, String>? = null) {
        if (snapshots != null) {
            workspaceBaselineSnapshots = snapshots
            return
        }
        val concreteInspector = resolveWorkspaceInspector() as? WorkspaceFileInspector ?: return
        scope.launch {
            val captured = withContext(ioDispatcher) {
                runCatching { concreteInspector.captureTextSnapshots() }.getOrDefault(emptyMap())
            }
            workspaceBaselineSnapshots = captured
        }
    }

    fun openWorkspaceInspectorPane(initialTab: WorkspaceInspectorTab = WorkspaceInspectorTab.FILES) {
        val paneType = if (initialTab == WorkspaceInspectorTab.ARTIFACTS) {
            AuxiliaryPaneType.ARTIFACTS
        } else {
            AuxiliaryPaneType.FILES_CHANGED
        }
        _uiState.update { state ->
            state.copy(
                selectedTab = AgyNavTab.CHAT,
                activeAuxiliaryPane = paneType,
                workspaceInspectorTab = initialTab,
                workspaceInspectorPreview = null,
                workspaceInspectorError = null,
            )
        }
        refreshWorkspaceFiles()
        refreshWorkspaceDiffs()
        refreshWorkspaceArtifacts()
    }

    fun selectWorkspaceInspectorTab(tab: WorkspaceInspectorTab) {
        val paneType = if (tab == WorkspaceInspectorTab.ARTIFACTS) {
            AuxiliaryPaneType.ARTIFACTS
        } else {
            AuxiliaryPaneType.FILES_CHANGED
        }
        _uiState.update { state ->
            state.copy(
                activeAuxiliaryPane = paneType,
                workspaceInspectorTab = tab,
                workspaceInspectorPreview = if (tab == WorkspaceInspectorTab.DIFF) null else state.workspaceInspectorPreview,
            )
        }
        when (tab) {
            WorkspaceInspectorTab.FILES -> refreshWorkspaceFiles()
            WorkspaceInspectorTab.DIFF -> refreshWorkspaceDiffs()
            WorkspaceInspectorTab.ARTIFACTS -> refreshWorkspaceArtifacts()
        }
    }

    fun refreshWorkspaceFiles(relativeDir: String = _uiState.value.workspaceInspectorCurrentDir) {
        val inspector = resolveWorkspaceInspector()
        if (inspector == null) {
            _uiState.update {
                it.copy(
                    workspaceInspectorFiles = emptyList(),
                    isWorkspaceInspectorLoading = false,
                )
            }
            return
        }
        val normalizedDir = relativeDir.trim().replace('\\', '/').trim('/')
        scope.launch {
            _uiState.update { it.copy(isWorkspaceInspectorLoading = true, workspaceInspectorError = null) }
            val result = withContext(ioDispatcher) {
                inspector.listDirectory(normalizedDir)
            }
            result.fold(
                onSuccess = { entries ->
                    _uiState.update {
                        it.copy(
                            workspaceInspectorCurrentDir = normalizedDir,
                            workspaceInspectorFiles = entries,
                            isWorkspaceInspectorLoading = false,
                            workspaceInspectorError = null,
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isWorkspaceInspectorLoading = false,
                            workspaceInspectorError = err.message ?: "读取工作区目录失败",
                        )
                    }
                },
            )
        }
    }

    fun navigateWorkspaceDir(relativeDir: String) {
        val normalizedDir = relativeDir.trim().replace('\\', '/').trim('/')
        _uiState.update {
            it.copy(
                workspaceInspectorCurrentDir = normalizedDir,
                workspaceInspectorPreview = null,
                workspaceInspectorError = null,
            )
        }
        refreshWorkspaceFiles(normalizedDir)
    }

    fun navigateWorkspaceDirUp() {
        val parent = parentWorkspacePath(_uiState.value.workspaceInspectorCurrentDir)
        navigateWorkspaceDir(parent)
    }

    fun openWorkspaceFilePreview(relativePath: String) {
        val inspector = resolveWorkspaceInspector()
        if (inspector == null) {
            _uiState.update { it.copy(workspaceInspectorError = "工作区检查器未就绪") }
            return
        }
        val normalizedPath = relativePath.trim().replace('\\', '/').trimStart('/')
        if (normalizedPath.isEmpty()) return
        scope.launch {
            _uiState.update { it.copy(isWorkspaceInspectorLoading = true, workspaceInspectorError = null) }
            val result = withContext(ioDispatcher) {
                inspector.readFilePreview(normalizedPath)
            }
            result.fold(
                onSuccess = { preview ->
                    _uiState.update {
                        it.copy(
                            workspaceInspectorPreview = preview,
                            isWorkspaceInspectorLoading = false,
                            workspaceInspectorError = null,
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isWorkspaceInspectorLoading = false,
                            workspaceInspectorError = err.message ?: "读取文件预览失败",
                        )
                    }
                },
            )
        }
    }

    fun closeWorkspaceFilePreview() {
        _uiState.update { it.copy(workspaceInspectorPreview = null) }
    }

    fun refreshWorkspaceDiffs() {
        val inspector = resolveWorkspaceInspector()
        if (inspector == null) {
            _uiState.update {
                it.copy(
                    workspaceInspectorDiffs = emptyList(),
                    isWorkspaceInspectorLoading = false,
                )
            }
            return
        }
        scope.launch {
            _uiState.update { it.copy(isWorkspaceInspectorLoading = true, workspaceInspectorError = null) }
            val result = withContext(ioDispatcher) {
                runCatching { inspector.scanChangedFiles(workspaceBaselineSnapshots) }
            }
            result.fold(
                onSuccess = { diffs ->
                    _uiState.update {
                        it.copy(
                            workspaceInspectorDiffs = diffs,
                            isWorkspaceInspectorLoading = false,
                            workspaceInspectorError = null,
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isWorkspaceInspectorLoading = false,
                            workspaceInspectorError = err.message ?: "扫描工作区 Diff 失败",
                        )
                    }
                },
            )
        }
    }

    fun refreshWorkspaceArtifacts() {
        val inspector = resolveWorkspaceInspector()
        if (inspector == null) {
            _uiState.update {
                it.copy(
                    workspaceInspectorArtifacts = emptyList(),
                    isWorkspaceInspectorLoading = false,
                )
            }
            return
        }
        scope.launch {
            _uiState.update { it.copy(isWorkspaceInspectorLoading = true, workspaceInspectorError = null) }
            val result = withContext(ioDispatcher) {
                runCatching { inspector.scanArtifacts() }
            }
            result.fold(
                onSuccess = { artifacts ->
                    _uiState.update {
                        it.copy(
                            workspaceInspectorArtifacts = artifacts,
                            isWorkspaceInspectorLoading = false,
                            workspaceInspectorError = null,
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isWorkspaceInspectorLoading = false,
                            workspaceInspectorError = err.message ?: "扫描工作区产物失败",
                        )
                    }
                },
            )
        }
    }

    fun quoteWorkspacePathToChat(relativePath: String) {
        val normalized = relativePath.trim().replace('\\', '/').trimStart('/')
        if (normalized.isEmpty()) return
        val mention = "@$normalized "
        _uiState.update { state ->
            val current = state.composerInput
            val nextInput = when {
                current.isEmpty() -> mention
                current.last().isWhitespace() -> "$current$mention"
                else -> "$current $mention"
            }
            state.copy(
                selectedTab = AgyNavTab.CHAT,
                activeAuxiliaryPane = AuxiliaryPaneType.NONE,
                composerInput = nextInput,
            )
        }
    }

    fun stageAttachmentBytes(
        displayName: String,
        mimeType: String,
        bytes: ByteArray,
    ) {
        val rootDir = resolveActiveWorkspaceRootDirForV1()
        if (rootDir == null) {
            _uiState.update { it.copy(bannerMessage = "尚未选择活动工作区，无法暂存附件") }
            return
        }
        scope.launch {
            val result = withContext(ioDispatcher) {
                effectiveAttachmentStager.stageBytes(
                    workspaceRoot = rootDir,
                    displayName = displayName,
                    mimeType = mimeType,
                    bytes = bytes,
                )
            }
            result.fold(
                onSuccess = { staged ->
                    _uiState.update { state ->
                        val updated = state.stagedAttachments.filterNot { it.id == staged.id } + staged
                        state.copy(
                            stagedAttachments = updated,
                            bannerMessage = null,
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(bannerMessage = err.message ?: "暂存附件失败")
                    }
                },
            )
        }
    }

    fun removeStagedAttachment(attachmentId: String) {
        val target = _uiState.value.stagedAttachments.firstOrNull { it.id == attachmentId } ?: return
        _uiState.update { state ->
            state.copy(
                stagedAttachments = state.stagedAttachments.filterNot { it.id == attachmentId },
            )
        }
        scope.launch {
            withContext(ioDispatcher) {
                runCatching { effectiveAttachmentStager.removeAttachment(target) }
            }
        }
    }

    fun clearStagedAttachments(deleteFiles: Boolean = true) {
        val existing = _uiState.value.stagedAttachments
        if (existing.isEmpty()) return
        _uiState.update { it.copy(stagedAttachments = emptyList()) }
        if (deleteFiles) {
            scope.launch {
                withContext(ioDispatcher) {
                    existing.forEach { attachment ->
                        runCatching { effectiveAttachmentStager.removeAttachment(attachment) }
                    }
                }
            }
        }
    }

    private fun buildAggregatedSlashSuggestions(
        assets: List<CustomizationAssetRecord>,
    ): List<SlashSuggestionUiItem> {
        val builtins = buildDefaultBuiltinSlashCommands()
        val result = ArrayList<SlashSuggestionUiItem>(builtins.size + assets.size)
        val seenCommands = LinkedHashSet<String>()

        for (item in builtins) {
            val key = item.command.trim().lowercase(Locale.US)
            if (seenCommands.add(key)) {
                result.add(item)
            }
        }

        for (asset in assets) {
            if (!asset.enabled) continue
            val category = when (asset.kind) {
                CustomizationKind.SKILL -> SLASH_CATEGORY_SKILL
                CustomizationKind.WORKFLOW -> SLASH_CATEGORY_WORKFLOW
                CustomizationKind.RULE -> continue
            }
            val token = formatSlashCommandToken(asset.name, fallback = asset.id)
            if (token.isEmpty()) continue
            val command = "/$token"
            val key = command.lowercase(Locale.US)
            if (seenCommands.add(key)) {
                result.add(
                    SlashSuggestionUiItem(
                        command = command,
                        title = asset.name.trim().ifEmpty { token },
                        description = asset.description.trim().ifEmpty { category },
                        category = category,
                    ),
                )
            }
        }

        return result
    }

    private fun formatSlashCommandToken(name: String, fallback: String): String {
        val source = name.trim().ifEmpty { fallback.substringAfterLast('/').trim() }
        if (source.isEmpty()) return ""
        val sb = StringBuilder(source.length)
        var lastWasDash = false
        for (ch in source) {
            when {
                ch == '/' && sb.isEmpty() -> Unit
                ch.isLetterOrDigit() || ch == '_' -> {
                    sb.append(ch.lowercaseChar())
                    lastWasDash = false
                }
                ch == '-' || ch.isWhitespace() || ch == '.' || ch == '/' -> {
                    if (sb.isNotEmpty() && !lastWasDash) {
                        sb.append('-')
                        lastWasDash = true
                    }
                }
            }
        }
        return sb.toString().trim('-')
    }

    fun validateSidecarNavigationUrl(
        url: String,
        panelId: String? = null,
    ): Boolean {
        val state = _uiState.value
        val targetPanelId = panelId?.takeIf { it.isNotBlank() } ?: state.activeSidecarPanelId
        val activePanel = state.sidecarPanels.firstOrNull { it.id == targetPanelId }
            ?: state.sidecarPanels.firstOrNull()
            ?: return false
        val decision = effectiveSidecarGuard.authorizeNavigationUrl(
            url = url,
            activePanel = activePanel.spec,
            allowedStaticRoots = resolveAllowedSidecarStaticRoots(),
        )
        return decision.allowed
    }

    private fun resolveInstalledPluginsRootDir(): File {
        val homeDir = workspaceSandbox.isolationPaths().homeDir
        return File(homeDir, ".gemini/config/plugins")
    }

    private fun resolveAllowedSidecarStaticRoots(): List<String> {
        val pluginsRoot = resolveInstalledPluginsRootDir()
        return listOf(pluginsRoot.path)
    }

    private fun collectAndAuthorizeSidecarPanels(
        extraSpecs: List<SidecarPanelSpec>,
        rotateToken: Boolean,
        officialSummaries: List<PluginManifestSummary>,
    ): List<AuthorizedSidecarPanel> {
        if (rotateToken) {
            effectiveSidecarGuard.rotateSessionToken()
        }
        val allowedRoots = resolveAllowedSidecarStaticRoots()
        val orderedById = LinkedHashMap<String, SidecarPanelSpec>()

        val pluginsRoot = resolveInstalledPluginsRootDir()
        val discovered = officialPluginManifestValidator?.let { validator ->
            runCatching { validator.discoverInstalledSidecarPanels(pluginsRoot) }.getOrDefault(emptyList())
        }.orEmpty()
        discovered.forEach { orderedById[it.id] = it }
        extraSpecs.forEach { orderedById[it.id] = it }
        officialSummaries.forEach { summary ->
            summary.sidecarPanels.forEach { panel ->
                if (!orderedById.containsKey(panel.id)) {
                    orderedById[panel.id] = panel
                }
            }
        }

        return orderedById.values.map { spec ->
            val decision = effectiveSidecarGuard.authorize(
                panel = spec,
                allowedStaticRoots = allowedRoots,
            )
            AuthorizedSidecarPanel(
                spec = spec,
                decision = decision,
            )
        }
    }

    private fun mergeMarketPluginsWithOfficial(
        basePlugins: List<MarketPluginItem>,
        officialSummaries: List<PluginManifestSummary>,
    ): List<MarketPluginItem> {
        if (officialSummaries.isEmpty()) {
            return basePlugins
        }
        val existingById = basePlugins.associateBy { it.id }
        val result = ArrayList<MarketPluginItem>(officialSummaries.size + basePlugins.size)
        val seenIds = LinkedHashSet<String>()

        officialSummaries.forEach { summary ->
            val existing = existingById[summary.pluginId]
            val item = summary.toMarketPluginItem(existing)
            result.add(item)
            seenIds.add(item.id)
        }

        basePlugins.forEach { item ->
            if (seenIds.add(item.id)) {
                result.add(item)
            }
        }
        return result
    }

    private fun PluginManifestSummary.toMarketPluginItem(
        existing: MarketPluginItem?,
    ): MarketPluginItem {
        val category = when {
            mcpServersCount > 0 -> MarketPluginCategory.MCP
            hasSidecar -> MarketPluginCategory.TOOLS
            else -> MarketPluginCategory.SKILLS
        }
        val capabilities = buildList {
            if (skillsCount > 0) add(MarketPluginCapability.DECLARATIVE_SKILL)
            if (mcpServersCount > 0) add(MarketPluginCapability.MCP_SERVER)
            if (hasSidecar) add(MarketPluginCapability.TOOLING)
        }
        val authorLabel = when (source) {
            PluginCatalogSource.OFFICIAL -> "antigravity-plugins-official"
            PluginCatalogSource.PARTNERS -> "antigravity-partners"
            PluginCatalogSource.COMMUNITY -> existing?.author ?: "agy-market"
        }
        val marketplaceName = when (source) {
            PluginCatalogSource.OFFICIAL -> "antigravity-plugins-official"
            PluginCatalogSource.PARTNERS -> "partners"
            PluginCatalogSource.COMMUNITY -> existing?.marketplace ?: "agy-market"
        }
        return MarketPluginItem(
            id = pluginId,
            name = name.ifBlank { pluginId },
            author = authorLabel,
            version = version,
            description = description,
            category = existing?.category ?: category,
            capabilities = capabilities.ifEmpty { existing?.capabilities.orEmpty() },
            marketplace = marketplaceName,
            repoUrl = existing?.repoUrl,
            installedVersion = existing?.installedVersion,
            enabled = existing?.enabled ?: false,
            source = source,
            hasSidecar = hasSidecar || sidecarPanels.isNotEmpty(),
            sidecarPanelIds = sidecarPanels.map { it.id },
        )
    }

    private fun persistConversations() {
        conversationStore?.saveAll(
            conversationRecords.values.sortedByDescending { it.lastMessageAtEpochMs },
        )
    }

    private fun nextConversationId(nowEpochMs: Long): String {
        conversationIdCounter += 1
        return "conv-$nowEpochMs-$conversationIdCounter"
    }

    private fun nextMessageId(prefix: String): String =
        "$prefix-${UUID.randomUUID()}"

    companion object {
        private const val MAX_PREVIEW_BYTES = 256 * 1024
        private const val MAX_STDERR_LINES = 80
        const val QUOTA_REFRESH_DEBOUNCE_MS: Long = 15_000L
        private val DEVICE_AUDIT_TIME_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("HH:mm:ss", Locale.US)

        fun factory(
            processManager: AgyProcessManager,
            authManager: AuthManager,
            workspaceSandbox: WorkspaceSandbox,
            permissionGate: PermissionGate,
            sshMcp: AndroidSshMcpContract = StubAndroidSshMcpServer(),
            deviceMcp: AndroidDeviceMcpContract = StubAndroidDeviceMcpServer(),
            binaryLocator: AgyBinaryLocator? = null,
            foregroundServiceController: AgyForegroundServiceController? = null,
            settingsStore: AgySettingsStore? = null,
            pluginManager: AgyPluginManager? = null,
            conversationStore: ConversationStore? = null,
            marketService: AgyMarketService? = null,
            workspaceSandboxManager: WorkspaceSandboxManager? = null,
            onRequestExternalDirectory: (() -> Unit)? = null,
            onLaunchForegroundService: (() -> Unit)? = null,
            onRefreshMarket: (() -> Unit)? = null,
            onInstallMarketPlugin: ((MarketPluginItem) -> Unit)? = null,
            onInstallFromGitHubUrl: ((String) -> Unit)? = null,
            onSaveSshHost: ((UiSshHostProfile) -> Unit)? = null,
            onDeleteSshHost: ((String) -> Unit)? = null,
            onSelectActiveSshHost: ((String?) -> Unit)? = null,
            onTestSshHost: ((UiSshHostProfile, (UiSshTestResult) -> Unit) -> Unit)? = null,
            sshProfileRepository: SshProfileRepository? = null,
            sshCommandBridge: SshCommandBridge? = null,
            projectRepository: ProjectRepository? = null,
            engineRuntimeController: EngineRuntimeController? = null,
            browserTabRepository: BrowserTabRepository? = null,
            automationEngine: AutomationSchedulerEngine? = null,
            customizationAssetRepository: CustomizationAssetRepository? = null,
            sidecarHostGuard: SidecarHostGuard? = null,
            officialPluginManifestValidator: OfficialPluginManifestValidator? = null,
            deviceControlController: DeviceControlController? = null,
            workspaceFileInspector: WorkspaceInspector? = null,
            attachmentStager: AttachmentStager? = null,
            automationWorkManagerScheduler: AutomationWorkManagerScheduler? = null,
            mcpAutoRegistrar: AgyMcpAutoRegistrar? = null,
            secondaryApiProfileStore: SecondaryApiProfileStore? = null,
            secondaryApiEngine: SecondaryApiEngine? = null,
            notificationProvider: DeviceNotificationProvider = DeviceNotificationBridge,
            clipboardWriter: ((String) -> Boolean)? = null,
            clipboardReader: (() -> String?)? = null,
            accountQuotaRepository: AgyAccountQuotaRepository? = null,
            tokenAnalyticsRepository: TokenAnalyticsRepository = TokenAnalyticsRepository(),
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass.isAssignableFrom(AgyMainViewModel::class.java)) {
                    "Unknown ViewModel class: ${modelClass.name}"
                }
                return AgyMainViewModel(
                    processManager = processManager,
                    authManager = authManager,
                    workspaceSandbox = workspaceSandbox,
                    permissionGate = permissionGate,
                    sshMcp = sshMcp,
                    deviceMcp = deviceMcp,
                    binaryLocator = binaryLocator,
                    foregroundServiceController = foregroundServiceController,
                    settingsStore = settingsStore,
                    pluginManager = pluginManager,
                    conversationStore = conversationStore,
                    marketService = marketService,
                    workspaceSandboxManager = workspaceSandboxManager,
                    onRequestExternalDirectory = onRequestExternalDirectory,
                    onLaunchForegroundService = onLaunchForegroundService,
                    onRefreshMarket = onRefreshMarket,
                    onInstallMarketPlugin = onInstallMarketPlugin,
                    onInstallFromGitHubUrl = onInstallFromGitHubUrl,
                    onSaveSshHost = onSaveSshHost,
                    onDeleteSshHost = onDeleteSshHost,
                    onSelectActiveSshHost = onSelectActiveSshHost,
                    onTestSshHost = onTestSshHost,
                    sshProfileRepository = sshProfileRepository,
                    sshCommandBridge = sshCommandBridge,
                    projectRepository = projectRepository,
                    engineRuntimeController = engineRuntimeController,
                    browserTabRepository = browserTabRepository,
                    automationEngine = automationEngine,
                    customizationAssetRepository = customizationAssetRepository,
                    sidecarHostGuard = sidecarHostGuard,
                    officialPluginManifestValidator = officialPluginManifestValidator,
                    deviceControlController = deviceControlController,
                    workspaceFileInspector = workspaceFileInspector,
                    attachmentStager = attachmentStager,
                    automationWorkManagerScheduler = automationWorkManagerScheduler,
                    mcpAutoRegistrar = mcpAutoRegistrar,
                    secondaryApiProfileStore = secondaryApiProfileStore,
                    secondaryApiEngine = secondaryApiEngine,
                    notificationProvider = notificationProvider,
                    clipboardWriter = clipboardWriter,
                    clipboardReader = clipboardReader,
                    accountQuotaRepository = accountQuotaRepository,
                    tokenAnalyticsRepository = tokenAnalyticsRepository,
                ) as T
            }
        }
    }
}
