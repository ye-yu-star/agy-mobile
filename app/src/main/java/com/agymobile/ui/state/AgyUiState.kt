package com.agymobile.ui.state

import com.agymobile.contract.ActiveBrainRoute
import com.agymobile.contract.AgyPermissionMode
import com.agymobile.contract.AgyProcessState
import com.agymobile.contract.AuthState
import com.agymobile.contract.AutomationRunLog
import com.agymobile.contract.AutomationTaskRecord
import com.agymobile.contract.AuxiliaryPaneType
import com.agymobile.contract.BrowserBookmarkRecord
import com.agymobile.contract.BrowserTabRecord
import com.agymobile.contract.BuiltinCustomizationTemplate
import com.agymobile.contract.CustomizationAssetRecord
import com.agymobile.contract.DeviceCapabilityStatus
import com.agymobile.contract.DeviceCapabilityToggles
import com.agymobile.contract.DeviceSafetyPolicy
import com.agymobile.contract.EngineRuntimeStatus
import com.agymobile.contract.EngineTerminalLine
import com.agymobile.contract.ExecutionEnvironment
import com.agymobile.contract.ForegroundServiceState
import com.agymobile.contract.HarnessPermissionMode
import com.agymobile.contract.McpServerStatus
import com.agymobile.contract.McpToolDescriptor
import com.agymobile.contract.PermissionAuditRecord
import com.agymobile.contract.PermissionRequest
import com.agymobile.contract.PluginCatalogSource
import com.agymobile.contract.PluginManifestSummary
import com.agymobile.contract.ProjectRecord
import com.agymobile.contract.ReasoningEffort
import com.agymobile.contract.RemoteControlState
import com.agymobile.contract.SecondaryApiProfile
import com.agymobile.contract.SessionPermissionRule
import com.agymobile.contract.SidecarHostDecision
import com.agymobile.contract.SidecarPanelSpec
import com.agymobile.contract.SshHostProfile
import com.agymobile.contract.StagedAttachment
import com.agymobile.contract.StepState
import com.agymobile.contract.SubagentDescriptor
import com.agymobile.contract.TokenUsage
import com.agymobile.contract.TurnUsageMetrics
import com.agymobile.contract.WorkspaceArtifactEntry
import com.agymobile.contract.WorkspaceFileDiff
import com.agymobile.contract.WorkspaceFileEntry as ContractWorkspaceFileEntry
import com.agymobile.contract.WorkspaceFilePreview as ContractWorkspaceFilePreview
import com.agymobile.contract.WorkspaceProfile
import com.agymobile.runtime.AccountQuotaSnapshot
import com.agymobile.runtime.TokenAnalyticsSnapshot
import com.agymobile.ui.components.DeviceCapabilityMatrixUiState
import com.agymobile.ui.components.SlashSuggestionUiItem
import com.agymobile.ui.components.WorkspaceInspectorTab
import com.agymobile.ui.components.buildDefaultBuiltinSlashCommands
import com.agymobile.ui.screen.ApiConnectivityFeedback
import com.agymobile.ui.screen.DeviceAuditUiItem
import com.agymobile.ui.screen.DeviceControlUiState

enum class AgyNavTab(val label: String) {
    CHAT("对话"),
    WORKSPACE("工作区"),
    AUTOMATION("自动化任务"),
    SKILLS("技能与自定义"),
    DEVICE_CONTROL("设备操控"),
    EXTENSIONS("插件市场"),
    TOKEN_ANALYTICS("Token 统计"),
    CONNECTIONS("连接与能力"),
    SETTINGS("设置"),
}

enum class ConnectionsSubpage {
    OVERVIEW,
    SSH_HOSTS,
    DEVICE_CAPABILITIES,
    PERMISSION_AUDIT,
}

enum class SettingsSubpage {
    OVERVIEW,
    ACCOUNT_AND_PROXY,
    BRAIN_ROUTE_AND_API,
    MODEL_AND_BEHAVIOR,
    APPEARANCE_AND_INSTRUCTIONS,
    DATA_AND_DIAGNOSTICS,
}

enum class UiSshAuthType(val label: String) {
    PRIVATE_KEY("私钥认证"),
    PASSWORD("密码认证"),
}

data class UiSshTestResult(
    val success: Boolean,
    val latencyMs: Long? = null,
    val message: String,
    val testedAtEpochMs: Long = 0L,
)

/**
 * Pure UI-layer SSH cloud Linux host profile so Phase 2-B UI & unit tests remain self-contained
 * while allowing the integration layer to bind `SshProfileRepository` and `RealAndroidSshMcpServer`.
 */
data class UiSshHostProfile(
    val id: String,
    val name: String,
    val host: String,
    val port: Int = 22,
    val username: String = "ubuntu",
    val authType: UiSshAuthType = UiSshAuthType.PRIVATE_KEY,
    val secretMasked: String = "",
    val allowedRemoteDirs: List<String> = listOf("/home/ubuntu/work"),
    val pinnedFingerprint: String? = null,
    val lastTestResult: UiSshTestResult? = null,
)

/**
 * Human-readable workspace permission tiers, mirroring the `agy` desktop permission system.
 *
 * [SANDBOX_READ_ONLY] blocks all writes; [SANDBOX_STANDARD_READ_WRITE] is the recommended
 * Phase 1 default; [EXTERNAL_DIRECTORY_SAF] delegates to the Android Storage Access Framework
 * so the integration layer can widen access through `ACTION_OPEN_DOCUMENT_TREE`.
 */
enum class WorkspacePermissionLevel(val label: String) {
    SANDBOX_READ_ONLY("仅沙箱只读"),
    SANDBOX_STANDARD_READ_WRITE("沙箱标准读写"),
    EXTERNAL_DIRECTORY_SAF("授权外部目录 SAF"),
}

/**
 * A Phase 1 locally-installed plugin modelled after `agy` desktop plugin manifests.
 * The optional [marketplace] string enables the `plugin[@marketplace]` install syntax.
 */
data class PluginEntry(
    val id: String,
    val displayName: String,
    val version: String? = null,
    val description: String = "",
    val enabled: Boolean = true,
    val marketplace: String? = null,
) {
    val spec: String
        get() = if (marketplace.isNullOrBlank()) id else "$id@$marketplace"
}

/**
 * Harness-style agent modification permission presets surfaced in the chat composer capsule
 * and quick-switch bottom sheet, mapped onto the frozen [AgyPermissionMode] contract.
 */
enum class AgentPermissionPreset(
    val shortLabel: String,
    val title: String,
    val description: String,
    val contractMode: AgyPermissionMode,
    val harnessMode: HarnessPermissionMode,
) {
    PLAN(
        shortLabel = "Plan",
        title = "Plan（只读规划）",
        description = "仅分析与制定方案，禁止直接写入或修改工作区文件。",
        contractMode = AgyPermissionMode.STRICT,
        harnessMode = HarnessPermissionMode.PLAN,
    ),
    REVIEW(
        shortLabel = "Review",
        title = "Review（逐项审批）",
        description = "所有文件修改与命令执行均需逐项确认（默认推荐）。",
        contractMode = AgyPermissionMode.REQUEST_REVIEW,
        harnessMode = HarnessPermissionMode.REQUEST_REVIEW,
    ),
    ACCEPT_EDITS(
        shortLabel = "Accept Edits",
        title = "Accept Edits（自动批编辑）",
        description = "自动批准工作区常规文件编辑，高风险删除与 Shell 仍需审批。",
        contractMode = AgyPermissionMode.REQUEST_REVIEW,
        harnessMode = HarnessPermissionMode.ACCEPT_EDITS,
    ),
    AUTO(
        shortLabel = "Auto",
        title = "Auto（沙箱放行）",
        description = "在当前沙箱工作区内自动放行常规工具操作，外部操作仍受门禁保护。",
        contractMode = AgyPermissionMode.PROCEED_IN_SANDBOX,
        harnessMode = HarnessPermissionMode.AUTO,
    );

    companion object {
        fun fromContractMode(mode: AgyPermissionMode): AgentPermissionPreset = when (mode) {
            AgyPermissionMode.STRICT -> PLAN
            AgyPermissionMode.REQUEST_REVIEW -> REVIEW
            AgyPermissionMode.PROCEED_IN_SANDBOX -> AUTO
        }

        fun fromHarnessMode(mode: HarnessPermissionMode): AgentPermissionPreset = when (mode) {
            HarnessPermissionMode.PLAN -> PLAN
            HarnessPermissionMode.REQUEST_REVIEW -> REVIEW
            HarnessPermissionMode.ACCEPT_EDITS -> ACCEPT_EDITS
            HarnessPermissionMode.AUTO -> AUTO
        }
    }
}

enum class MarketPluginCategory(val label: String) {
    ALL("全部"),
    SKILLS("技能"),
    RULES("规则"),
    MCP("MCP"),
    TOOLS("工具"),
    THEMES("主题"),
}

enum class MarketPluginCapability(val label: String) {
    DECLARATIVE_SKILL("纯声明式技能"),
    PERSISTENT_RULE("常驻规则"),
    MCP_SERVER("MCP"),
    TOOLING("工具链"),
}

/**
 * Marketplace catalog entry modelled after `azwosile/agy-market`.
 */
data class MarketPluginItem(
    val id: String,
    val name: String,
    val author: String,
    val version: String,
    val description: String,
    val category: MarketPluginCategory,
    val capabilities: List<MarketPluginCapability> = emptyList(),
    val marketplace: String = "agy-market",
    val repoUrl: String? = null,
    val installedVersion: String? = null,
    val enabled: Boolean = false,
    val source: PluginCatalogSource = PluginCatalogSource.COMMUNITY,
    val hasSidecar: Boolean = false,
    val sidecarPanelIds: List<String> = emptyList(),
) {
    val isInstalled: Boolean get() = !installedVersion.isNullOrBlank()
    val hasUpdate: Boolean get() = isInstalled && installedVersion != version
    val installSpec: String get() = "$id@$marketplace"
}

/**
 * Sidecar WebUI panel specification paired with its [SidecarHostGuard] authorization outcome,
 * carrying the sanitized URL and per-session Bearer Token injected into `SidecarHostPane`.
 */
data class AuthorizedSidecarPanel(
    val spec: SidecarPanelSpec,
    val decision: SidecarHostDecision,
) {
    val id: String get() = spec.id
    val pluginId: String get() = spec.pluginId
    val title: String get() = spec.title
    val entryUrl: String get() = decision.sanitizedUrl ?: spec.entryUrl
    val isLoopback: Boolean get() = spec.isLoopback
    val isAuthorized: Boolean get() = decision.allowed
    val bearerToken: String? get() = decision.bearerToken
    val rejectReason: String? get() = decision.rejectReason
}

/**
 * Conversation history summary surfaced in the navigation drawer.
 */
data class ConversationSummary(
    val id: String,
    val title: String,
    val lastMessageAtEpochMs: Long,
    val isPinned: Boolean = false,
    val hasError: Boolean = false,
    val previewSnippet: String = "",
    val projectId: String = StoredConversation.DEFAULT_PROJECT_ID,
    val isArchived: Boolean = false,
    val environment: String = StoredConversation.DEFAULT_ENVIRONMENT,
)

data class ProxyConfig(
    val enabled: Boolean = false,
    val httpProxy: String = "",
    val httpsProxy: String = "",
    val noProxy: String = "localhost,127.0.0.1",
) {
    fun toEnvMap(): Map<String, String> {
        if (!enabled) return emptyMap()
        return buildMap {
            val http = httpProxy.trim()
            if (http.isNotEmpty()) {
                put("HTTP_PROXY", http)
                put("http_proxy", http)
            }
            val https = httpsProxy.trim()
            if (https.isNotEmpty()) {
                put("HTTPS_PROXY", https)
                put("https_proxy", https)
            }
            val no = noProxy.trim()
            if (no.isNotEmpty()) {
                put("NO_PROXY", no)
                put("no_proxy", no)
            }
        }
    }
}

sealed interface ChatMessageItem {
    val id: String
    val turnNumber: Int
    val timestampEpochMs: Long

    data class User(
        override val id: String,
        override val turnNumber: Int,
        val text: String,
        override val timestampEpochMs: Long,
    ) : ChatMessageItem

    data class ThinkingStep(
        override val id: String,
        override val turnNumber: Int,
        val stepIndex: Int,
        val content: String,
        val isStreaming: Boolean,
        val durationSeconds: Double? = null,
        override val timestampEpochMs: Long,
    ) : ChatMessageItem

    data class AgentMessage(
        override val id: String,
        override val turnNumber: Int,
        val stepIndex: Int,
        val content: String,
        val isStreaming: Boolean,
        val durationSeconds: Double? = null,
        val stepUsage: TokenUsage? = null,
        override val timestampEpochMs: Long,
    ) : ChatMessageItem

    data class ToolStep(
        override val id: String,
        override val turnNumber: Int,
        val stepIndex: Int,
        val toolName: String,
        val state: StepState,
        val parametersJson: String? = null,
        val output: String? = null,
        val errorType: String? = null,
        val errorMessage: String? = null,
        val subagents: List<SubagentDescriptor> = emptyList(),
        val durationSeconds: Double? = null,
        val stepUsage: TokenUsage? = null,
        override val timestampEpochMs: Long,
    ) : ChatMessageItem

    data class SystemNotice(
        override val id: String,
        override val turnNumber: Int,
        val title: String,
        val detail: String,
        val isError: Boolean,
        override val timestampEpochMs: Long,
    ) : ChatMessageItem
}

data class WorkspaceFileEntry(
    val name: String,
    val relativePath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModifiedEpochMs: Long,
)

data class WorkspaceFilePreview(
    val relativePath: String,
    val content: String,
    val isTruncated: Boolean,
    val totalBytes: Long,
    val errorMessage: String? = null,
)

data class AgyUiState(
    val selectedTab: AgyNavTab = AgyNavTab.CHAT,
    val authState: AuthState = AuthState.Unauthenticated,
    val authBusy: Boolean = false,
    val pkceCodeInput: String = "",
    val pendingBrowserAuthUrl: String? = null,
    val authStatusMessage: String? = null,
    val authErrorMessage: String? = null,
    val proxyConfig: ProxyConfig = ProxyConfig(),
    val proxyValidationError: String? = null,
    val proxySavedMessage: String? = null,
    val processState: AgyProcessState = AgyProcessState.Idle,
    val foregroundServiceState: ForegroundServiceState = ForegroundServiceState.Stopped,
    val binaryPath: String? = null,
    val binaryAvailable: Boolean? = null,
    val binaryDiagnosticError: String? = null,
    val conversationId: String? = null,
    val sessionCwd: String? = null,
    val sessionTools: List<String> = emptyList(),
    val selectedModel: String = DEFAULT_MODEL,
    val availableModels: List<String> = DEFAULT_MODELS,
    val isRefreshingModels: Boolean = false,
    val selectedEffort: ReasoningEffort = ReasoningEffort.HIGH,
    val selectedPermissionMode: AgyPermissionMode = AgyPermissionMode.REQUEST_REVIEW,
    val selectedHarnessMode: HarnessPermissionMode = HarnessPermissionMode.REQUEST_REVIEW,
    val selectedPermissionPreset: AgentPermissionPreset = AgentPermissionPreset.REVIEW,
    val isPermissionModeSheetVisible: Boolean = false,
    val composerInput: String = "",
    val isTurnStreaming: Boolean = false,
    val messages: List<ChatMessageItem> = emptyList(),
    val stderrLines: List<String> = emptyList(),
    val cumulativeUsage: TokenUsage = TokenUsage.ZERO,
    val latestTurnMetrics: TurnUsageMetrics? = null,
    val turnHistory: List<TurnUsageMetrics> = emptyList(),
    val isTokenSheetVisible: Boolean = false,
    val isModelSheetVisible: Boolean = false,
    val activeConversationId: String? = null,
    val activeWorkspace: WorkspaceProfile? = null,
    val workspaces: List<WorkspaceProfile> = emptyList(),
    val currentRelativeDir: String = "",
    val workspaceEntries: List<WorkspaceFileEntry> = emptyList(),
    val selectedFilePreview: WorkspaceFilePreview? = null,
    val isWorkspaceLoading: Boolean = false,
    val workspaceError: String? = null,
    val pendingPermissionRequest: PermissionRequest? = null,
    val pendingPermissionCount: Int = 0,
    val sessionPermissionRules: List<SessionPermissionRule> = emptyList(),
    val permissionAuditTrail: List<PermissionAuditRecord> = emptyList(),
    val sshMcpStatus: McpServerStatus = McpServerStatus.READY_STUB,
    val sshProfiles: List<SshHostProfile> = emptyList(),
    val sshTools: List<McpToolDescriptor> = emptyList(),
    val sshOptInEnabled: Boolean = false,
    val deviceMcpStatus: McpServerStatus = McpServerStatus.READY_STUB,
    val deviceCapabilities: DeviceCapabilityStatus = DeviceCapabilityStatus(
        accessibilityServiceEnabled = false,
        shizukuAvailable = false,
        shizukuPermissionGranted = false,
    ),
    val deviceTools: List<McpToolDescriptor> = emptyList(),
    val deviceOptInEnabled: Boolean = false,
    val deviceControlUiState: DeviceControlUiState = DeviceControlUiState(
        blockedPackages = DeviceSafetyPolicy.DEFAULT_BLOCKED_PACKAGES.sorted(),
    ),
    val deviceAuditLogs: List<DeviceAuditUiItem> = emptyList(),
    val extensionNotice: String? = null,
    val installedPlugins: List<PluginEntry> = DEFAULT_PLUGINS,
    val pluginInstallSpecInput: String = "",
    val selectedWorkspacePermission: WorkspacePermissionLevel =
        WorkspacePermissionLevel.SANDBOX_STANDARD_READ_WRITE,
    val conversations: List<ConversationSummary> = emptyList(),
    val conversationSearchQuery: String = "",
    val archivedConversationIds: Set<String> = emptySet(),
    val projects: List<ProjectRecord> = emptyList(),
    val executionEnvironment: ExecutionEnvironment = ExecutionEnvironment.LOCAL_SANDBOX,
    val engineRuntimeStatus: EngineRuntimeStatus = EngineRuntimeStatus.STOPPED,
    val engineTerminalLines: List<EngineTerminalLine> = emptyList(),
    val remoteControlState: RemoteControlState = RemoteControlState(),
    val browserTabs: List<BrowserTabRecord> = emptyList(),
    val activeBrowserTabId: String? = null,
    val browserBookmarks: List<BrowserBookmarkRecord> = emptyList(),
    val automationTasks: List<AutomationTaskRecord> = emptyList(),
    val automationLogs: List<AutomationRunLog> = emptyList(),
    val automationSidecarExportJson: String = "",
    val activeAuxiliaryPane: AuxiliaryPaneType = AuxiliaryPaneType.NONE,
    val customizationAssets: List<CustomizationAssetRecord> = emptyList(),
    val customizationTemplates: List<BuiltinCustomizationTemplate> = emptyList(),
    val sidecarPanels: List<AuthorizedSidecarPanel> = emptyList(),
    val activeSidecarPanelId: String? = null,
    val officialPluginSummaries: List<PluginManifestSummary> = emptyList(),
    val selectedMarketSourceFilter: PluginCatalogSource? = null,
    val marketPlugins: List<MarketPluginItem> = DEFAULT_MARKET_PLUGINS,
    val marketSearchQuery: String = "",
    val selectedMarketCategory: MarketPluginCategory = MarketPluginCategory.ALL,
    val isMarketLoading: Boolean = false,
    val marketError: String? = null,
    val isGitHubInstallDialogVisible: Boolean = false,
    val githubInstallUrlInput: String = "",
    val terminalSandboxEnabled: Boolean = true,
    val bannerMessage: String? = null,
    val sshHosts: List<UiSshHostProfile> = emptyList(),
    val activeSshHostId: String? = null,
    val testingSshHostId: String? = null,
    val isExecutionEnvSheetVisible: Boolean = false,
    val connectionsSubpage: ConnectionsSubpage = ConnectionsSubpage.OVERVIEW,
    val settingsSubpage: SettingsSubpage = SettingsSubpage.OVERVIEW,
    val darkThemeOverride: Boolean? = null,
    val customInstructionsPreview: String = "",
    val workspaceInspectorFiles: List<ContractWorkspaceFileEntry> = emptyList(),
    val workspaceInspectorCurrentDir: String = "",
    val workspaceInspectorPreview: ContractWorkspaceFilePreview? = null,
    val workspaceInspectorDiffs: List<WorkspaceFileDiff> = emptyList(),
    val workspaceInspectorArtifacts: List<WorkspaceArtifactEntry> = emptyList(),
    val workspaceInspectorTab: WorkspaceInspectorTab = WorkspaceInspectorTab.FILES,
    val isWorkspaceInspectorLoading: Boolean = false,
    val workspaceInspectorError: String? = null,
    val stagedAttachments: List<StagedAttachment> = emptyList(),
    val slashSuggestions: List<SlashSuggestionUiItem> = buildDefaultBuiltinSlashCommands(),
    val sshMcpRegisteredInAgyCli: Boolean = false,
    val activeBrainRoute: ActiveBrainRoute = ActiveBrainRoute.AGY_OFFICIAL_CLI,
    val secondaryApiProfiles: List<SecondaryApiProfile> = emptyList(),
    val activeSecondaryApiProfileId: String? = null,
    val testingSecondaryApiProfileId: String? = null,
    val secondaryApiConnectivityResults: Map<String, ApiConnectivityFeedback> = emptyMap(),
    val secondaryApiStatusMessage: String? = null,
    val secondaryApiErrorMessage: String? = null,
    val deviceCapabilityToggles: DeviceCapabilityToggles = DeviceCapabilityToggles(),
    val deviceCapabilityMatrixUiState: DeviceCapabilityMatrixUiState = DeviceCapabilityMatrixUiState(),
    val webChatRelayFeedback: String? = null,
    val accountQuota: AccountQuotaSnapshot? = null,
    val isRefreshingQuota: Boolean = false,
    val quotaErrorMessage: String? = null,
    val tokenAnalytics: TokenAnalyticsSnapshot? = null,
    val isRefreshingAnalytics: Boolean = false,
) {
    val activeSshHost: UiSshHostProfile?
        get() = activeSshHostId?.let { id -> sshHosts.firstOrNull { it.id == id } }

    val activeSecondaryApiProfile: SecondaryApiProfile?
        get() = activeSecondaryApiProfileId?.let { id -> secondaryApiProfiles.firstOrNull { it.id == id } }

    companion object {
        const val DEFAULT_MODEL: String = "gemini-4-hydrogen-high"
        val DEFAULT_MODELS: List<String> = listOf(
            "gemini-4-neon-medium",
            "gemini-4-carbon-medium",
            "gemini-4-hydrogen-high",
            "claude-opus-5-5-medium",
            "claude-sonnet-5-5-medium",
            "orchestrator",
        )

        val DEFAULT_MARKET_PLUGINS: List<MarketPluginItem> = listOf(
            MarketPluginItem(
                id = "taste-design",
                name = "Stitch Taste Design",
                author = "agy-market",
                version = "1.2.0",
                description = "反模板化高质感 UI 语义设计系统技能，强制克制调色与严格排版。",
                category = MarketPluginCategory.SKILLS,
                capabilities = listOf(MarketPluginCapability.DECLARATIVE_SKILL),
            ),
            MarketPluginItem(
                id = "context7-docs",
                name = "Context7 文档检索",
                author = "upstash",
                version = "2.0.1",
                description = "实时查询主流框架与 SDK 官方文档及代码示例。",
                category = MarketPluginCategory.MCP,
                capabilities = listOf(MarketPluginCapability.MCP_SERVER, MarketPluginCapability.DECLARATIVE_SKILL),
            ),
            MarketPluginItem(
                id = "strict-kotlin-rules",
                name = "Kotlin 严格规范",
                author = "agy-community",
                version = "0.9.4",
                description = "常驻代码规范规则，自动约束空安全、协程作用域与单测覆盖。",
                category = MarketPluginCategory.RULES,
                capabilities = listOf(MarketPluginCapability.PERSISTENT_RULE),
            ),
            MarketPluginItem(
                id = "git-review-helper",
                name = "Git Diff 审查助手",
                author = "agy-market",
                version = "1.0.3",
                description = "结构化审查工作区变更、识别潜在回归并生成提交说明。",
                category = MarketPluginCategory.TOOLS,
                capabilities = listOf(MarketPluginCapability.DECLARATIVE_SKILL, MarketPluginCapability.TOOLING),
            ),
            MarketPluginItem(
                id = "zinc-slate-theme",
                name = "Zinc Slate 极简主题包",
                author = "agy-market",
                version = "1.0.0",
                description = "精密中性灰暗色/亮色终端配色预设，拒绝刺眼高饱和发光。",
                category = MarketPluginCategory.THEMES,
                capabilities = listOf(MarketPluginCapability.DECLARATIVE_SKILL),
            ),
        )

        val DEFAULT_PLUGINS: List<PluginEntry> = listOf(
            PluginEntry(
                id = "workspace",
                displayName = "工作区沙箱",
                version = "builtin",
                description = "内置本地工作区隔离与文件浏览能力，Phase 1 默认启用。",
                enabled = true,
            ),
            PluginEntry(
                id = "permission-gate",
                displayName = "安全门禁",
                version = "builtin",
                description = "高风险操作审批门禁（DENY > ASK > ALLOW），Phase 1 默认启用。",
                enabled = true,
            ),
            PluginEntry(
                id = "ssh-cloud-linux",
                displayName = "SSH 云端 Linux",
                version = "0.1.0",
                description = "Phase 2 预留：远程 Linux 主机替代本地 proot（安全默认关闭）。",
                enabled = false,
                marketplace = "community",
            ),
            PluginEntry(
                id = "android-device-mcp",
                displayName = "设备 MCP",
                version = "0.1.0",
                description = "Phase 2 预留：无障碍 / Shizuku 提权（安全默认关闭）。",
                enabled = false,
                marketplace = "community",
            ),
        )
    }
}
