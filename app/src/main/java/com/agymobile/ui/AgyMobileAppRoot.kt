package com.agymobile.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.agymobile.contract.AgyBinaryLocator
import com.agymobile.contract.AgyForegroundServiceController
import com.agymobile.contract.AgyMarketService
import com.agymobile.contract.AgyPluginManager
import com.agymobile.contract.AgyProcessManager
import com.agymobile.contract.AgySettingsStore
import com.agymobile.contract.AndroidDeviceMcpContract
import com.agymobile.contract.AndroidSshMcpContract
import com.agymobile.contract.AttachmentStager
import com.agymobile.contract.AuthManager
import com.agymobile.contract.AuthMethod
import com.agymobile.contract.AuthState
import com.agymobile.contract.AutomationRunLog
import com.agymobile.contract.AutomationRunStatus
import com.agymobile.contract.AutomationSchedulerEngine
import com.agymobile.contract.AutomationTaskRecord
import com.agymobile.contract.AuxiliaryPaneType
import com.agymobile.contract.BrowserTabRepository
import com.agymobile.contract.CustomizationAssetRepository
import com.agymobile.contract.CustomizationKind
import com.agymobile.contract.CustomizationScope
import com.agymobile.contract.DeviceControlController
import com.agymobile.contract.EngineRuntimeController
import com.agymobile.contract.ExecutionEnvironment
import com.agymobile.contract.PermissionGate
import com.agymobile.contract.ProjectRepository
import com.agymobile.contract.ReasoningEffort
import com.agymobile.contract.SecondaryApiEngine
import com.agymobile.contract.SidecarHostGuard
import com.agymobile.contract.StubAndroidDeviceMcpServer
import com.agymobile.contract.StubAndroidSshMcpServer
import com.agymobile.contract.SshCommandBridge
import com.agymobile.contract.SshProfileRepository
import com.agymobile.contract.WorkspaceInspector
import com.agymobile.contract.WorkspaceSandbox
import com.agymobile.engine.SecondaryApiProfileStore
import com.agymobile.mcp.device.ShizukuDeviceBridge
import com.agymobile.runtime.AgyAccountQuotaRepository
import com.agymobile.runtime.AgyMcpAutoRegistrar
import com.agymobile.runtime.AttachmentStagingManager
import com.agymobile.runtime.AutomationWorkManagerScheduler
import com.agymobile.runtime.OfficialPluginManifestValidator
import com.agymobile.runtime.TokenAnalyticsRepository
import com.agymobile.runtime.WorkspaceSandboxManager
import com.agymobile.ui.components.AgyIcons
import com.agymobile.ui.components.AppNavigationDrawer
import com.agymobile.ui.components.ArtifactUiItem
import com.agymobile.ui.components.AuthCompactChip
import com.agymobile.ui.components.BrowserBookmarkUiItem
import com.agymobile.ui.components.BrowserTabUiItem
import com.agymobile.ui.components.CloudLinuxHostPane
import com.agymobile.ui.components.CloudLinuxPaneMode
import com.agymobile.ui.components.DeviceKillSwitchBanner
import com.agymobile.ui.components.DiffLineUiItem
import com.agymobile.ui.components.FileDiffUiItem
import com.agymobile.ui.components.buildRemoteAgentEnvMap
import com.agymobile.ui.components.DrawerExtensionEntry
import com.agymobile.ui.components.DrawerProjectItem
import com.agymobile.ui.components.EngineDockStatus
import com.agymobile.ui.components.EngineTerminalSheet
import com.agymobile.ui.components.FloatingEngineDock
import com.agymobile.ui.components.OFFICIAL_CLOUD_LINUX_URL
import com.agymobile.ui.components.SidecarHostPane
import com.agymobile.ui.components.SidecarPanelUiItem
import com.agymobile.ui.components.TokenBreakdownSheet
import com.agymobile.ui.components.TokenCacheBadge
import com.agymobile.ui.components.WorkspaceFileUiItem
import com.agymobile.ui.components.WorkspaceFilesAndDiffPane
import com.agymobile.ui.components.WorkspaceInspectorTab
import com.agymobile.ui.components.WorkspacePreviewUiState
import com.agymobile.ui.components.defaultDrawerProjects
import com.agymobile.ui.components.formatWorkspaceFileSize
import com.agymobile.ui.screen.AuthSettingsScreen
import com.agymobile.ui.screen.AutomationProjectOption
import com.agymobile.ui.screen.AutomationRunLogUiItem
import com.agymobile.ui.screen.AutomationScreen
import com.agymobile.ui.screen.AutomationTaskDraft
import com.agymobile.ui.screen.AutomationTaskUiItem
import com.agymobile.ui.screen.ChatScreen
import com.agymobile.ui.screen.ConnectionsScreen
import com.agymobile.ui.screen.CustomizationAssetUiItem
import com.agymobile.ui.screen.CustomizationTemplateUiItem
import com.agymobile.ui.screen.DeviceControlScreen
import com.agymobile.ui.screen.EngineAdvancedSettingsScreen
import com.agymobile.ui.screen.ExtensionsScreen
import com.agymobile.ui.screen.PermissionGateDialog
import com.agymobile.ui.screen.SettingsScreen
import com.agymobile.ui.screen.SkillsCustomizationScreen
import com.agymobile.ui.screen.TokenAnalyticsScreen
import com.agymobile.ui.screen.WorkspaceScreen
import com.agymobile.ui.screen.normalizeCustomizationKind
import com.agymobile.ui.screen.normalizeCustomizationScope
import com.agymobile.ui.state.AgyFormatters
import com.agymobile.ui.state.AgyMainViewModel
import com.agymobile.ui.state.AgyNavTab
import com.agymobile.ui.state.AgyUiState
import com.agymobile.ui.state.ConnectionsSubpage
import com.agymobile.ui.state.ConversationStore
import com.agymobile.ui.state.ConversationSummary
import com.agymobile.ui.state.MarketPluginItem
import com.agymobile.ui.state.SettingsSubpage
import com.agymobile.ui.state.UiSshHostProfile
import com.agymobile.ui.state.UiSshTestResult
import com.agymobile.ui.theme.AgyMobileTheme
import com.agymobile.ui.theme.AgyMonoBodyStyle
import com.agymobile.ui.theme.AgyMonoCaptionStyle
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Primary Compose root entry point wired directly against frozen `com.agymobile.contract.*` interfaces.
 *
 * Optional callbacks with local no-op/degraded defaults let the integration layer later supply real
 * runtime behavior without breaking this entry point's call signature:
 *  - [onRequestExternalDirectory]: integration wires `ACTION_OPEN_DOCUMENT_TREE` SAF flow.
 *  - [onLaunchForegroundService]: integration starts the foreground service explicitly.
 */
@Composable
fun AgyMobileAppRoot(
    processManager: AgyProcessManager,
    authManager: AuthManager,
    workspaceSandbox: WorkspaceSandbox,
    permissionGate: PermissionGate,
    sshMcp: AndroidSshMcpContract = remember { StubAndroidSshMcpServer() },
    deviceMcp: AndroidDeviceMcpContract = remember { StubAndroidDeviceMcpServer() },
    binaryLocator: AgyBinaryLocator? = null,
    foregroundServiceController: AgyForegroundServiceController? = null,
    settingsStore: AgySettingsStore? = null,
    pluginManager: AgyPluginManager? = null,
    conversationStore: ConversationStore? = null,
    marketService: AgyMarketService? = null,
    workspaceSandboxManager: WorkspaceSandboxManager? = null,
    onLaunchAuthUrl: ((String) -> Unit)? = null,
    onRequestExternalDirectory: (() -> Unit)? = null,
    onLaunchForegroundService: (() -> Unit)? = null,
    marketPlugins: List<MarketPluginItem>? = null,
    onRefreshMarket: (() -> Unit)? = null,
    onInstallMarketPlugin: ((MarketPluginItem) -> Unit)? = null,
    onInstallFromGitHubUrl: ((String) -> Unit)? = null,
    onOpenWorkspaceTrash: (() -> Unit)? = null,
    onUndoWorkspaceChange: (() -> Unit)? = null,
    sshHosts: List<UiSshHostProfile>? = null,
    activeSshHostId: String? = null,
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
    accountQuotaRepository: AgyAccountQuotaRepository? = null,
    tokenAnalyticsRepository: TokenAnalyticsRepository = TokenAnalyticsRepository(),
    onOpenAccessibilitySettings: (() -> Unit)? = null,
    onOpenNotificationListenerSettings: (() -> Unit)? = null,
    onOpenShizukuGuide: (() -> Unit)? = null,
    onRestartEngine: (() -> Unit)? = null,
    onSendEngineTerminalCommand: ((String) -> Unit)? = null,
    engineTerminalLogs: List<String>? = null,
    remoteControlRunning: Boolean = false,
    remoteControlStatusText: String = "未启动（开启后可在 antigravity.google.com 远程连接本机引擎）",
    onToggleRemoteControl: ((Boolean) -> Unit)? = null,
    archivedConversationIds: Set<String>? = null,
    onToggleArchiveConversation: ((String) -> Unit)? = null,
    onDuplicateConversation: ((String) -> Unit)? = null,
    cloudLinuxBinaryPath: String? = null,
    cloudLinuxWorkspacePath: String? = null,
    cloudLinuxEnvMap: Map<String, String> = emptyMap(),
    darkTheme: Boolean = isSystemInDarkTheme(),
    modifier: Modifier = Modifier,
) {
    val appContext = LocalContext.current.applicationContext
    val clipboardWriter: (String) -> Boolean = remember(appContext) {
        { text: String ->
            runCatching {
                val manager = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    ?: return@runCatching false
                manager.setPrimaryClip(ClipData.newPlainText("AGY Context", text))
                true
            }.getOrDefault(false)
        }
    }
    val clipboardReader: () -> String? = remember(appContext) {
        {
            runCatching {
                val manager = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                val clip = manager?.primaryClip
                if (clip != null && clip.itemCount > 0) {
                    clip.getItemAt(0)?.coerceToText(appContext)?.toString()
                } else {
                    null
                }
            }.getOrNull()
        }
    }
    val factory = remember(
        processManager,
        authManager,
        workspaceSandbox,
        permissionGate,
        sshMcp,
        deviceMcp,
        binaryLocator,
        foregroundServiceController,
        settingsStore,
        pluginManager,
        conversationStore,
        marketService,
        workspaceSandboxManager,
        onRequestExternalDirectory,
        onLaunchForegroundService,
        onRefreshMarket,
        onInstallMarketPlugin,
        onInstallFromGitHubUrl,
        onSaveSshHost,
        onDeleteSshHost,
        onSelectActiveSshHost,
        onTestSshHost,
        sshProfileRepository,
        sshCommandBridge,
        projectRepository,
        engineRuntimeController,
        browserTabRepository,
        automationEngine,
        customizationAssetRepository,
        sidecarHostGuard,
        officialPluginManifestValidator,
        deviceControlController,
        workspaceFileInspector,
        attachmentStager,
        automationWorkManagerScheduler,
        mcpAutoRegistrar,
        secondaryApiProfileStore,
        secondaryApiEngine,
        accountQuotaRepository,
        tokenAnalyticsRepository,
        clipboardWriter,
        clipboardReader,
    ) {
        AgyMainViewModel.factory(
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
            accountQuotaRepository = accountQuotaRepository,
            tokenAnalyticsRepository = tokenAnalyticsRepository,
            clipboardWriter = clipboardWriter,
            clipboardReader = clipboardReader,
        )
    }

    val viewModel: AgyMainViewModel = viewModel(factory = factory)
    LaunchedEffect(marketPlugins) {
        if (marketPlugins != null) {
            viewModel.updateExternalMarketPlugins(marketPlugins)
        }
    }
    LaunchedEffect(sshHosts, activeSshHostId) {
        if (sshHosts != null) {
            viewModel.updateExternalSshHosts(sshHosts, activeSshHostId)
        }
    }
    val fallbackWorkspace by workspaceSandbox.activeWorkspace.collectAsStateWithLifecycle()
    AgyMobileAppRoot(
        viewModel = viewModel,
        onLaunchAuthUrl = onLaunchAuthUrl,
        onOpenWorkspaceTrash = onOpenWorkspaceTrash,
        onUndoWorkspaceChange = onUndoWorkspaceChange,
        onRestartEngine = onRestartEngine,
        onSendEngineTerminalCommand = onSendEngineTerminalCommand,
        engineTerminalLogs = engineTerminalLogs,
        remoteControlRunning = remoteControlRunning,
        remoteControlStatusText = remoteControlStatusText,
        onToggleRemoteControl = onToggleRemoteControl,
        archivedConversationIds = archivedConversationIds,
        onToggleArchiveConversation = onToggleArchiveConversation,
        onDuplicateConversation = onDuplicateConversation,
        onOpenAccessibilitySettings = onOpenAccessibilitySettings,
        onOpenNotificationListenerSettings = onOpenNotificationListenerSettings,
        onOpenShizukuGuide = onOpenShizukuGuide,
        cloudLinuxBinaryPath = cloudLinuxBinaryPath
            ?: remember(binaryLocator) { binaryLocator?.resolveBinaryPath()?.getOrNull() },
        cloudLinuxWorkspacePath = cloudLinuxWorkspacePath ?: fallbackWorkspace?.rootPath,
        cloudLinuxEnvMap = cloudLinuxEnvMap.ifEmpty {
            remember(workspaceSandbox) {
                val paths = workspaceSandbox.isolationPaths()
                buildRemoteAgentEnvMap(homeDir = paths.homeDir, tmpDir = paths.tmpDir)
            }
        },
        darkTheme = darkTheme,
        modifier = modifier,
    )
}

/**
 * ViewModel-backed Compose root entry point for `agy-mobile`.
 */
@Composable
fun AgyMobileAppRoot(
    viewModel: AgyMainViewModel,
    onLaunchAuthUrl: ((String) -> Unit)? = null,
    onOpenWorkspaceTrash: (() -> Unit)? = null,
    onUndoWorkspaceChange: (() -> Unit)? = null,
    onRestartEngine: (() -> Unit)? = null,
    onSendEngineTerminalCommand: ((String) -> Unit)? = null,
    engineTerminalLogs: List<String>? = null,
    remoteControlRunning: Boolean = false,
    remoteControlStatusText: String = "未启动（开启后可在 antigravity.google.com 远程连接本机引擎）",
    onToggleRemoteControl: ((Boolean) -> Unit)? = null,
    archivedConversationIds: Set<String>? = null,
    onToggleArchiveConversation: ((String) -> Unit)? = null,
    onDuplicateConversation: ((String) -> Unit)? = null,
    onOpenAccessibilitySettings: (() -> Unit)? = null,
    onOpenNotificationListenerSettings: (() -> Unit)? = null,
    onOpenShizukuGuide: (() -> Unit)? = null,
    cloudLinuxBinaryPath: String? = null,
    cloudLinuxWorkspacePath: String? = null,
    cloudLinuxEnvMap: Map<String, String> = emptyMap(),
    darkTheme: Boolean = isSystemInDarkTheme(),
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val snackbarHostState = remember { SnackbarHostState() }

    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshDeviceControlStatus()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val openAccessibilitySettingsAction: () -> Unit = {
        if (onOpenAccessibilitySettings != null) {
            onOpenAccessibilitySettings()
        } else {
            openSystemAccessibilitySettings(context)
        }
    }
    val openNotificationListenerSettingsAction: () -> Unit = {
        if (onOpenNotificationListenerSettings != null) {
            onOpenNotificationListenerSettings()
        } else {
            openSystemNotificationListenerSettings(context)
        }
    }
    val openShizukuGuideAction: () -> Unit = {
        if (onOpenShizukuGuide != null) {
            onOpenShizukuGuide()
        } else {
            openShizukuGuideOrApp(context)
        }
    }

    // M1 UI state overlays (all have safe local defaults so integration layer can wire real controllers later)
    var isEngineSettingsOpen by remember { mutableStateOf(false) }
    var isEngineTerminalOpen by remember { mutableStateOf(false) }
    var isSplitBrowserOpen by remember { mutableStateOf(false) }
    var cloudLinuxPaneMode by remember { mutableStateOf(CloudLinuxPaneMode.NATIVE_TERMINAL) }
    var splitBrowserUrl by remember { mutableStateOf(OFFICIAL_CLOUD_LINUX_URL) }
    val cloudLinuxBrowserTitleDefault = stringResource(com.agymobile.R.string.cloud_linux_browser_title)
    var splitBrowserTitle by remember { mutableStateOf(cloudLinuxBrowserTitleDefault) }

    val engineTerminalReadyLine = stringResource(com.agymobile.R.string.engine_terminal_ready)
    val effectiveArchivedIds = archivedConversationIds ?: uiState.archivedConversationIds
    val effectiveTerminalLogs = engineTerminalLogs
        ?: if (uiState.engineTerminalLines.isNotEmpty()) {
            uiState.engineTerminalLines.map { line ->
                val prefix = if (line.isError) "[stderr] " else ""
                "$prefix${line.text}"
            }
        } else {
            listOf(engineTerminalReadyLine) + uiState.stderrLines.map { "[stderr] $it" }
        }

    val effectiveRemoteControlRunning = uiState.remoteControlState.isRunning
    val effectiveRemoteControlStatusText = uiState.remoteControlState.statusText

    val projects = uiState.projects.map { record ->
        DrawerProjectItem(
            id = record.id,
            name = record.name,
            subtitle = if (record.isCloudRemote) "antigravity.google.com" else stringResource(com.agymobile.R.string.local_android_sandbox),
            isCloudRemote = record.isCloudRemote,
        )
    }.ifEmpty { defaultDrawerProjects() }

    val conversationProjectMap = remember(uiState.conversations) {
        uiState.conversations
            .filter { it.projectId.isNotBlank() }
            .associate { it.id to it.projectId }
    }

    val engineDockStatus = when (uiState.engineRuntimeStatus) {
        com.agymobile.contract.EngineRuntimeStatus.READY -> EngineDockStatus.READY
        com.agymobile.contract.EngineRuntimeStatus.STARTING,
        com.agymobile.contract.EngineRuntimeStatus.BUSY,
        -> EngineDockStatus.BUSY
        com.agymobile.contract.EngineRuntimeStatus.STOPPED,
        com.agymobile.contract.EngineRuntimeStatus.ERROR,
        -> EngineDockStatus.STOPPED
    }
    val engineStatusLabel = when (engineDockStatus) {
        EngineDockStatus.READY -> stringResource(com.agymobile.R.string.engine_ready)
        EngineDockStatus.BUSY -> stringResource(com.agymobile.R.string.engine_busy)
        EngineDockStatus.STOPPED -> stringResource(com.agymobile.R.string.engine_stopped)
    }

    val handleRestartEngine: () -> Unit = {
        if (onRestartEngine != null) {
            onRestartEngine()
        } else {
            viewModel.restartEngine()
        }
    }

    val handleSendTerminalCommand: (String) -> Unit = { cmd ->
        if (onSendEngineTerminalCommand != null) {
            onSendEngineTerminalCommand(cmd)
        } else {
            viewModel.sendEngineTerminalCommand(cmd)
        }
    }

    val handleToggleRemoteControl: (Boolean) -> Unit = { enabled ->
        if (onToggleRemoteControl != null) {
            onToggleRemoteControl(enabled)
        } else {
            viewModel.toggleRemoteControl("agy-mobile")
        }
    }

    val openCloudLinuxBrowser: (String, String) -> Unit = { url, title ->
        splitBrowserUrl = url
        splitBrowserTitle = title
        val existingTab = uiState.browserTabs.firstOrNull { it.url.equals(url, ignoreCase = true) }
        if (existingTab != null) {
            viewModel.selectBrowserTab(existingTab.id)
        } else if (uiState.browserTabs.isEmpty() || !url.equals(OFFICIAL_CLOUD_LINUX_URL, ignoreCase = true)) {
            viewModel.openBrowserTab(url = url, title = title)
        }
        cloudLinuxPaneMode = CloudLinuxPaneMode.BUILTIN_BROWSER
        isSplitBrowserOpen = true
    }

    val authUrlLauncher: (String) -> Unit = remember(context, onLaunchAuthUrl) {
        onLaunchAuthUrl ?: { url -> openAuthUrlInBrowser(context, url) }
    }

    LaunchedEffect(uiState.pendingBrowserAuthUrl) {
        val pendingUrl = uiState.pendingBrowserAuthUrl
        if (!pendingUrl.isNullOrBlank()) {
            authUrlLauncher(pendingUrl)
            viewModel.consumePendingBrowserAuthUrl()
        }
    }

    LaunchedEffect(uiState.bannerMessage) {
        val msg = uiState.bannerMessage
        if (!msg.isNullOrBlank()) {
            val res = snackbarHostState.showSnackbar(
                message = msg,
                withDismissAction = true,
            )
            if (res == SnackbarResult.Dismissed || res == SnackbarResult.ActionPerformed) {
                viewModel.dismissBanner()
            } else {
                viewModel.dismissBanner()
            }
        }
    }

    val showCloudLinuxWebView = uiState.executionEnvironment == ExecutionEnvironment.CLOUD_REMOTE_AGENT
    LaunchedEffect(showCloudLinuxWebView) {
        if (showCloudLinuxWebView) {
            cloudLinuxPaneMode = CloudLinuxPaneMode.NATIVE_TERMINAL
        }
    }

    val effectiveCloudLinuxWorkspace = uiState.activeWorkspace?.rootPath
        ?.takeIf { it.isNotBlank() }
        ?: cloudLinuxWorkspacePath
    val effectiveCloudLinuxEnv = remember(cloudLinuxEnvMap, uiState.proxyConfig) {
        val merged = cloudLinuxEnvMap.toMutableMap()
        val proxyEnv = uiState.proxyConfig.toEnvMap()
        if (proxyEnv.isNotEmpty()) {
            merged.putAll(proxyEnv)
        }
        merged
    }

    val splitPaneBrowserTitle = stringResource(com.agymobile.R.string.split_pane_browser_title)
    val cloudLinuxRemoteAgentTitle = stringResource(com.agymobile.R.string.cloud_linux_remote_agent)
    val enteredCloudLinuxBanner = stringResource(com.agymobile.R.string.entered_cloud_linux_banner)
    val attachmentTooLargeMsg = stringResource(com.agymobile.R.string.v1_composer_attachment_too_large)
    val attachmentReadFailedMsg = stringResource(com.agymobile.R.string.v1_composer_attachment_read_failed)
    val rootCoroutineScope = rememberCoroutineScope()

    val attachmentPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        rootCoroutineScope.launch {
            when (
                val readOutcome = withContext(Dispatchers.IO) {
                    readDocumentBytesBounded(
                        context = context,
                        uri = uri,
                        maxBytes = AttachmentStagingManager.DEFAULT_MAX_FILE_SIZE_BYTES,
                    )
                }
            ) {
                is DocumentReadOutcome.Success -> {
                    viewModel.stageAttachmentBytes(
                        displayName = readOutcome.displayName,
                        mimeType = readOutcome.mimeType,
                        bytes = readOutcome.bytes,
                    )
                }

                DocumentReadOutcome.TooLarge -> {
                    viewModel.showBanner(attachmentTooLargeMsg)
                }

                is DocumentReadOutcome.Error -> {
                    viewModel.showBanner(readOutcome.message.ifBlank { attachmentReadFailedMsg })
                }
            }
        }
    }

    val isWorkspaceInspectorOpen = uiState.selectedTab == AgyNavTab.CHAT &&
        (uiState.activeAuxiliaryPane == AuxiliaryPaneType.FILES_CHANGED ||
            uiState.activeAuxiliaryPane == AuxiliaryPaneType.ARTIFACTS)

    val workspaceInspectorFileUiItems = remember(uiState.workspaceInspectorFiles) {
        uiState.workspaceInspectorFiles.map { entry ->
            WorkspaceFileUiItem(
                name = entry.name,
                relativePath = entry.relativePath,
                isDirectory = entry.isDirectory,
                sizeText = if (entry.isDirectory) "" else formatWorkspaceFileSize(entry.sizeBytes),
                extension = entry.extension,
            )
        }
    }

    val workspaceInspectorPreviewUiState = remember(uiState.workspaceInspectorPreview) {
        uiState.workspaceInspectorPreview?.let { preview ->
            WorkspacePreviewUiState(
                relativePath = preview.relativePath,
                content = preview.content,
                isBinary = preview.isBinary,
                isTruncated = preview.isTruncated,
                lineCount = preview.lineCount,
            )
        }
    }

    val workspaceInspectorDiffUiItems = remember(uiState.workspaceInspectorDiffs) {
        uiState.workspaceInspectorDiffs.map { diff ->
            FileDiffUiItem(
                relativePath = diff.relativePath,
                addedLines = diff.addedLines,
                removedLines = diff.removedLines,
                isNewFile = diff.isNewFile,
                lines = diff.lines.map { line ->
                    DiffLineUiItem(
                        kind = line.kind.name,
                        oldLineNumber = line.oldLineNumber,
                        newLineNumber = line.newLineNumber,
                        text = line.text,
                    )
                },
            )
        }
    }

    val workspaceInspectorArtifactUiItems = remember(uiState.workspaceInspectorArtifacts) {
        uiState.workspaceInspectorArtifacts.map { artifact ->
            ArtifactUiItem(
                name = artifact.name,
                relativePath = artifact.relativePath,
                mimeHint = artifact.mimeHint,
                sizeText = formatWorkspaceFileSize(artifact.sizeBytes),
                updatedAtText = formatAutomationEpochMs(artifact.lastModifiedMs),
            )
        }
    }

    val browserTabUiItems = remember(uiState.browserTabs) {
        uiState.browserTabs.map { tab ->
            BrowserTabUiItem(
                id = tab.id,
                title = tab.title,
                url = tab.url,
                isPinned = tab.isPinned,
            )
        }
    }
    val browserBookmarkUiItems = remember(uiState.browserBookmarks) {
        uiState.browserBookmarks.map { bm ->
            BrowserBookmarkUiItem(
                id = bm.id,
                title = bm.title,
                url = bm.url,
            )
        }
    }
    val automationProjectOptions = remember(projects) {
        projects.map { project ->
            AutomationProjectOption(
                id = project.id,
                name = project.name,
                isCloudRemote = project.isCloudRemote,
            )
        }
    }
    val projectNameById = remember(automationProjectOptions) {
        automationProjectOptions.associate { it.id to it.name }
    }
    val automationTaskUiItems = remember(uiState.automationTasks, projectNameById) {
        uiState.automationTasks.map { record ->
            AutomationTaskUiItem(
                id = record.id,
                name = record.name,
                cronExpression = record.cronExpression,
                prompt = record.prompt,
                projectId = record.projectId,
                projectName = projectNameById[record.projectId] ?: record.projectId,
                environment = record.environment,
                enabled = record.enabled,
                lastRunStatus = record.lastRunStatus.name,
                lastRunTimeText = record.lastRunAtMs?.let(::formatAutomationEpochMs).orEmpty(),
                lastRunSummary = record.lastRunSummary,
                nextRunTimeText = record.nextRunAtMs?.let(::formatAutomationEpochMs).orEmpty(),
            )
        }
    }
    val automationRunLogsByTaskId = remember(uiState.automationLogs) {
        uiState.automationLogs
            .groupBy { it.taskId }
            .mapValues { (_, logs) ->
                logs.map { log ->
                    AutomationRunLogUiItem(
                        id = log.id,
                        taskId = log.taskId,
                        startedAtText = formatAutomationEpochMs(log.startedAtMs),
                        durationText = formatAutomationDuration(log.startedAtMs, log.finishedAtMs),
                        status = log.status.name,
                        outputSummary = log.outputSummary,
                    )
                }
            }
    }

    val customizationAssetUiItems = remember(uiState.customizationAssets) {
        uiState.customizationAssets.map { asset ->
            CustomizationAssetUiItem(
                id = asset.id,
                name = asset.name,
                kind = asset.kind.name,
                scope = asset.scope.name,
                description = asset.description,
                filePath = asset.filePath,
                content = asset.content,
                enabled = asset.enabled,
                updatedAtText = if (asset.updatedAtMs > 0L) {
                    formatAutomationEpochMs(asset.updatedAtMs)
                } else {
                    ""
                },
            )
        }
    }
    val customizationTemplateUiItems = remember(uiState.customizationTemplates) {
        uiState.customizationTemplates.map { tpl ->
            CustomizationTemplateUiItem(
                id = tpl.id,
                name = tpl.name,
                kind = tpl.kind.name,
                description = tpl.description,
            )
        }
    }
    val sidecarPanelUiItems = remember(uiState.sidecarPanels) {
        uiState.sidecarPanels.map { panel ->
            SidecarPanelUiItem(
                id = panel.id,
                pluginId = panel.pluginId,
                title = panel.title,
                entryUrl = panel.entryUrl,
                isLoopback = panel.isLoopback,
                isAuthorized = panel.isAuthorized,
                bearerToken = panel.bearerToken,
                rejectReason = panel.rejectReason,
            )
        }
    }
    val drawerExtensionEntries = listOf(
        DrawerExtensionEntry(
            id = "token_stats",
            title = stringResource(com.agymobile.R.string.token_stats),
            badge = stringResource(com.agymobile.R.string.realtime),
        ),
        DrawerExtensionEntry(
            id = "plugin_market",
            title = stringResource(com.agymobile.R.string.plugin_market),
            badge = uiState.marketPlugins.size.takeIf { it > 0 }?.toString(),
        ),
        DrawerExtensionEntry(
            id = "sidecar_host",
            title = stringResource(com.agymobile.R.string.m3_sidecar_title),
            badge = uiState.sidecarPanels.count { it.isAuthorized }.takeIf { it > 0 }?.toString(),
        ),
    )

    AgyMobileTheme(darkTheme = uiState.darkThemeOverride ?: darkTheme) {
        Box(modifier = modifier.fillMaxSize()) {
            AppNavigationScaffold(
                uiState = uiState,
                snackbarHostState = snackbarHostState,
                isSplitBrowserOpen = isSplitBrowserOpen,
                isWorkspaceInspectorOpen = isWorkspaceInspectorOpen,
                archivedConversationIds = effectiveArchivedIds,
                projects = projects,
                conversationProjectMap = conversationProjectMap,
                extensionEntries = drawerExtensionEntries,
                onSelectTab = viewModel::selectTab,
                onNavigateToAccountSettings = {
                    isSplitBrowserOpen = false
                    viewModel.closeAuxiliaryPane()
                    viewModel.openSettingsSubpage(SettingsSubpage.ACCOUNT_AND_PROXY)
                },
                onSelectConversation = { id ->
                    isSplitBrowserOpen = false
                    viewModel.closeAuxiliaryPane()
                    viewModel.selectConversation(id)
                },
                onDeleteConversation = viewModel::deleteConversation,
                onTogglePinConversation = viewModel::togglePinConversation,
                onRenameConversation = viewModel::renameConversation,
                onToggleArchiveConversation = { id ->
                    if (onToggleArchiveConversation != null) {
                        onToggleArchiveConversation(id)
                    } else {
                        viewModel.toggleArchiveConversation(id)
                    }
                },
                onOpenSplitPaneForConversation = {
                    viewModel.closeAuxiliaryPane()
                    openCloudLinuxBrowser(OFFICIAL_CLOUD_LINUX_URL, splitPaneBrowserTitle)
                },
                onDuplicateConversation = { id ->
                    if (onDuplicateConversation != null) {
                        onDuplicateConversation(id)
                    } else {
                        viewModel.duplicateConversation(id)
                    }
                },
                onOpenAutomationTasks = {
                    isSplitBrowserOpen = false
                    viewModel.closeAuxiliaryPane()
                    viewModel.exportAutomationSidecarJson()
                    viewModel.selectTab(AgyNavTab.AUTOMATION)
                },
                onOpenSkillsCustomization = {
                    isSplitBrowserOpen = false
                    viewModel.closeAuxiliaryPane()
                    viewModel.refreshCustomizationAssets()
                    viewModel.selectTab(AgyNavTab.SKILLS)
                },
                onOpenDeviceControl = {
                    isEngineSettingsOpen = false
                    isSplitBrowserOpen = false
                    viewModel.closeAuxiliaryPane()
                    viewModel.refreshDeviceControlStatus()
                    viewModel.selectTab(AgyNavTab.DEVICE_CONTROL)
                },
                onTriggerDeviceEmergencyStop = viewModel::triggerDeviceEmergencyStop,
                onOpenExtensionEntry = { entry ->
                    when (entry.id) {
                        "token_stats" -> {
                            isSplitBrowserOpen = false
                            viewModel.openTokenAnalyticsScreen()
                        }
                        "sidecar_host" -> {
                            isSplitBrowserOpen = false
                            viewModel.openSidecarPane()
                        }
                        else -> {
                            isSplitBrowserOpen = false
                            viewModel.closeAuxiliaryPane()
                            viewModel.selectTab(AgyNavTab.EXTENSIONS)
                        }
                    }
                },
                onOpenTokenAnalytics = {
                    isSplitBrowserOpen = false
                    viewModel.openTokenAnalyticsScreen()
                },
                onRefreshQuota = {
                    viewModel.refreshAccountQuota(force = true)
                },
                onCreateProject = { name ->
                    viewModel.createProject(name, isCloudRemote = false)
                },
                onSelectProject = { project ->
                    if (project.isCloudRemote) {
                        cloudLinuxPaneMode = CloudLinuxPaneMode.NATIVE_TERMINAL
                        isSplitBrowserOpen = false
                        viewModel.closeAuxiliaryPane()
                        viewModel.setExecutionEnvironment(ExecutionEnvironment.CLOUD_REMOTE_AGENT)
                    } else {
                        viewModel.selectProject(project.id)
                    }
                },
                onConversationSearchChange = viewModel::onConversationSearchQueryChange,
                onNewConversation = {
                    isSplitBrowserOpen = false
                    viewModel.closeAuxiliaryPane()
                    viewModel.startNewConversation()
                },
                onOpenTokenSheet = viewModel::openTokenDetailsSheet,
                onOpenModelSheet = viewModel::openModelSheet,
                onToggleWorkspaceInspector = {
                    if (isWorkspaceInspectorOpen) {
                        viewModel.closeAuxiliaryPane()
                    } else {
                        isSplitBrowserOpen = false
                        viewModel.openWorkspaceInspectorPane(uiState.workspaceInspectorTab)
                    }
                },
                onToggleSplitBrowser = {
                    if (uiState.selectedTab == AgyNavTab.CHAT && isSplitBrowserOpen) {
                        isSplitBrowserOpen = false
                    } else {
                        viewModel.closeAuxiliaryPane()
                        if (uiState.selectedTab != AgyNavTab.CHAT) {
                            viewModel.selectTab(AgyNavTab.CHAT)
                        }
                        cloudLinuxPaneMode = CloudLinuxPaneMode.BUILTIN_BROWSER
                        isSplitBrowserOpen = true
                    }
                },
            ) { tab ->
                if (tab == AgyNavTab.CHAT && uiState.activeAuxiliaryPane == AuxiliaryPaneType.SIDECAR) {
                    SidecarHostPane(
                        panels = sidecarPanelUiItems,
                        activePanelId = uiState.activeSidecarPanelId,
                        onSelectPanel = viewModel::selectSidecarPanel,
                        onRefreshPanel = { viewModel.refreshSidecarPanels() },
                        onClose = viewModel::closeAuxiliaryPane,
                        onOpenExtensions = {
                            viewModel.closeAuxiliaryPane()
                            viewModel.selectTab(AgyNavTab.EXTENSIONS)
                        },
                        onValidateNavigationUrl = { url ->
                            viewModel.validateSidecarNavigationUrl(url, uiState.activeSidecarPanelId)
                        },
                    )
                } else if (tab == AgyNavTab.CHAT &&
                    (uiState.activeAuxiliaryPane == AuxiliaryPaneType.FILES_CHANGED ||
                        uiState.activeAuxiliaryPane == AuxiliaryPaneType.ARTIFACTS)
                ) {
                    WorkspaceFilesAndDiffPane(
                        workspaceName = uiState.activeWorkspace?.displayName.orEmpty(),
                        currentRelativePath = uiState.workspaceInspectorCurrentDir,
                        files = workspaceInspectorFileUiItems,
                        previewState = workspaceInspectorPreviewUiState,
                        diffs = workspaceInspectorDiffUiItems,
                        artifacts = workspaceInspectorArtifactUiItems,
                        selectedTab = uiState.workspaceInspectorTab,
                        isLoading = uiState.isWorkspaceInspectorLoading,
                        errorMessage = uiState.workspaceInspectorError,
                        onSelectTab = viewModel::selectWorkspaceInspectorTab,
                        onNavigateToDirectory = viewModel::navigateWorkspaceDir,
                        onNavigateUp = viewModel::navigateWorkspaceDirUp,
                        onOpenFile = viewModel::openWorkspaceFilePreview,
                        onClosePreview = viewModel::closeWorkspaceFilePreview,
                        onQuoteToChat = { relPath ->
                            isSplitBrowserOpen = false
                            viewModel.quoteWorkspacePathToChat(relPath)
                        },
                        onOpenArtifact = { artifact ->
                            viewModel.openWorkspaceFilePreview(artifact.relativePath)
                        },
                        onRefresh = {
                            when (uiState.workspaceInspectorTab) {
                                WorkspaceInspectorTab.FILES -> viewModel.refreshWorkspaceFiles()
                                WorkspaceInspectorTab.DIFF -> viewModel.refreshWorkspaceDiffs()
                                WorkspaceInspectorTab.ARTIFACTS -> viewModel.refreshWorkspaceArtifacts()
                            }
                        },
                        onClose = viewModel::closeAuxiliaryPane,
                    )
                } else if (tab == AgyNavTab.CHAT && (isSplitBrowserOpen || showCloudLinuxWebView)) {
                    CloudLinuxHostPane(
                        mode = cloudLinuxPaneMode,
                        onModeChange = { cloudLinuxPaneMode = it },
                        binaryPath = cloudLinuxBinaryPath,
                        workspacePath = effectiveCloudLinuxWorkspace,
                        envMap = effectiveCloudLinuxEnv,
                        initialUrl = splitBrowserUrl,
                        browserTitle = splitBrowserTitle,
                        onClose = {
                            if (showCloudLinuxWebView) {
                                viewModel.setExecutionEnvironment(ExecutionEnvironment.LOCAL_SANDBOX)
                            } else {
                                isSplitBrowserOpen = false
                            }
                        },
                        onUrlChanged = { splitBrowserUrl = it },
                        browserTabs = browserTabUiItems.takeIf { it.isNotEmpty() },
                        activeBrowserTabId = uiState.activeBrowserTabId,
                        browserBookmarks = browserBookmarkUiItems,
                        onSelectBrowserTab = viewModel::selectBrowserTab,
                        onNewBrowserTab = { url -> viewModel.openBrowserTab(url) },
                        onCloseBrowserTab = viewModel::closeBrowserTab,
                        onUpdateBrowserTab = viewModel::updateBrowserTab,
                        onAddBrowserBookmark = viewModel::addBrowserBookmark,
                        onRemoveBrowserBookmark = viewModel::removeBrowserBookmark,
                        webChatRelayFeedback = uiState.webChatRelayFeedback,
                        onPackContextForWebChat = { viewModel.packContextForWebChat() },
                        onImportWebChatReply = {
                            if (viewModel.importClipboardReply()) {
                                if (showCloudLinuxWebView) {
                                    viewModel.setExecutionEnvironment(ExecutionEnvironment.LOCAL_SANDBOX)
                                } else {
                                    isSplitBrowserOpen = false
                                }
                            }
                        },
                    )
                } else {
                    when (tab) {
                        AgyNavTab.CHAT -> {
                            ChatScreen(
                                uiState = uiState,
                                onComposerChange = viewModel::onComposerInputChange,
                                onSend = { viewModel.sendMessage() },
                                onQuickPrompt = { prompt -> viewModel.sendMessage(prompt) },
                                onInterruptTurn = viewModel::interruptCurrentTurn,
                                onNewConversation = viewModel::startNewConversation,
                                onTerminateSession = viewModel::terminateSession,
                                onSelectModel = viewModel::selectModel,
                                onSelectEffort = viewModel::selectEffort,
                                onRefreshModels = viewModel::refreshModels,
                                onOpenTokenSheet = viewModel::openTokenDetailsSheet,
                                onNavigateToAuth = {
                                    viewModel.openSettingsSubpage(SettingsSubpage.ACCOUNT_AND_PROXY)
                                },
                                onNavigateToWorkspace = { viewModel.selectTab(AgyNavTab.WORKSPACE) },
                                onEditAndResend = viewModel::editAndResendUserMessage,
                                onRegenerateLast = viewModel::regenerateLastTurn,
                                onOpenPermissionSheet = viewModel::openPermissionModeSheet,
                                onDismissPermissionSheet = viewModel::dismissPermissionModeSheet,
                                onSelectPermissionPreset = viewModel::selectPermissionPreset,
                                onOpenExecutionEnvSheet = viewModel::openExecutionEnvSheet,
                                onDismissExecutionEnvSheet = viewModel::dismissExecutionEnvSheet,
                                onSelectActiveSshHost = viewModel::selectActiveSshHost,
                                onNavigateToSshManager = {
                                    viewModel.openConnectionsSubpage(ConnectionsSubpage.SSH_HOSTS)
                                },
                                onNavigateToConnections = { viewModel.selectTab(AgyNavTab.CONNECTIONS) },
                                onOpenModelSheet = viewModel::openModelSheet,
                                onCopyFeedback = viewModel::showBanner,
                                onOpenOfficialCloudLinux = {
                                    cloudLinuxPaneMode = CloudLinuxPaneMode.NATIVE_TERMINAL
                                    isSplitBrowserOpen = false
                                    viewModel.setExecutionEnvironment(ExecutionEnvironment.CLOUD_REMOTE_AGENT)
                                    viewModel.showBanner(enteredCloudLinuxBanner)
                                },
                                onPickAttachment = {
                                    runCatching { attachmentPickerLauncher.launch(arrayOf("*/*")) }
                                },
                                onRemoveStagedAttachment = viewModel::removeStagedAttachment,
                            )
                        }

                        AgyNavTab.WORKSPACE -> {
                            WorkspaceScreen(
                                uiState = uiState,
                                onSelectOrCreateWorkspace = viewModel::selectOrCreateWorkspace,
                                onRefreshEntries = viewModel::refreshWorkspaceEntries,
                                onOpenDirectory = viewModel::openDirectory,
                                onNavigateUp = viewModel::navigateDirectoryUp,
                                onPreviewFile = viewModel::previewFile,
                                onDismissPreview = viewModel::dismissFilePreview,
                                onCreateEntry = viewModel::createWorkspaceEntry,
                                onSelectPermissionLevel = viewModel::selectWorkspacePermissionLevel,
                                onRequestExternalDirectory = viewModel::requestExternalDirectory,
                            )
                        }

                        AgyNavTab.AUTOMATION -> {
                            AutomationScreen(
                                tasks = automationTaskUiItems,
                                runLogsByTaskId = automationRunLogsByTaskId,
                                projectOptions = automationProjectOptions,
                                exportedSidecarJson = uiState.automationSidecarExportJson,
                                onBack = { viewModel.selectTab(AgyNavTab.CHAT) },
                                onCreateTask = { draft ->
                                    viewModel.upsertAutomationTask(draft.toAutomationTaskRecord())
                                },
                                onUpdateTask = { draft ->
                                    val existing = draft.id?.let { id ->
                                        uiState.automationTasks.firstOrNull { it.id == id }
                                    }
                                    viewModel.upsertAutomationTask(draft.toAutomationTaskRecord(existing))
                                },
                                onToggleTaskEnabled = { taskId, enabled ->
                                    viewModel.toggleAutomationTask(taskId, enabled)
                                },
                                onRunTaskNow = viewModel::runAutomationNow,
                                onDeleteTask = { taskId ->
                                    viewModel.deleteAutomationTask(taskId)
                                },
                                onImportSidecarJson = { json ->
                                    viewModel.importAutomationSidecarJson(json).isSuccess
                                },
                                onRefreshExportJson = {
                                    viewModel.exportAutomationSidecarJson()
                                },
                            )
                        }

                        AgyNavTab.SKILLS -> {
                            SkillsCustomizationScreen(
                                assets = customizationAssetUiItems,
                                onBack = { viewModel.selectTab(AgyNavTab.CHAT) },
                                templates = customizationTemplateUiItems,
                                hasActiveWorkspace = uiState.activeWorkspace != null ||
                                    !effectiveCloudLinuxWorkspace.isNullOrBlank(),
                                onCreateAsset = { draft ->
                                    viewModel.saveCustomizationAsset(
                                        name = draft.name,
                                        kind = parseCustomizationKind(draft.kind),
                                        scope = parseCustomizationScope(draft.scope),
                                        description = draft.description,
                                        content = draft.content,
                                        enabled = draft.enabled,
                                    )
                                },
                                onUpdateAsset = { draft ->
                                    viewModel.saveCustomizationAsset(
                                        name = draft.name,
                                        kind = parseCustomizationKind(draft.kind),
                                        scope = parseCustomizationScope(draft.scope),
                                        description = draft.description,
                                        content = draft.content,
                                        enabled = draft.enabled,
                                        existingId = draft.id,
                                    )
                                },
                                onToggleAssetEnabled = { assetId, enabled ->
                                    viewModel.toggleCustomizationAsset(assetId, enabled)
                                },
                                onDeleteAsset = { assetId ->
                                    viewModel.deleteCustomizationAsset(assetId)
                                },
                                onInstallTemplate = { templateId, scopeStr ->
                                    viewModel.installCustomizationTemplate(
                                        templateId = templateId,
                                        scope = parseCustomizationScope(scopeStr),
                                    )
                                },
                            )
                        }

                        AgyNavTab.DEVICE_CONTROL -> {
                            DeviceControlScreen(
                                state = uiState.deviceControlUiState,
                                auditLogs = uiState.deviceAuditLogs,
                                onBack = { viewModel.selectTab(AgyNavTab.CHAT) },
                                onToggleMasterEnabled = viewModel::setDeviceMasterEnabled,
                                onTriggerEmergencyStop = viewModel::triggerDeviceEmergencyStop,
                                onClearEmergencyStop = viewModel::clearDeviceEmergencyStop,
                                onOpenAccessibilitySettings = openAccessibilitySettingsAction,
                                onToggleShizuku = viewModel::setDeviceAllowShizuku,
                                onOpenShizukuGuide = openShizukuGuideAction,
                                onToggleMcpServer = viewModel::setDeviceMcpServerRunning,
                                onToggleBlockPasswordFields = viewModel::setDeviceBlockPasswordFields,
                                onToggleRequireConfirmHighRisk = viewModel::setDeviceRequireConfirmHighRisk,
                                onSelectMaxActionsPerMinute = viewModel::setDeviceMaxActionsPerMinute,
                                onAddBlockedPackage = viewModel::addDeviceBlockedPackage,
                                onRemoveBlockedPackage = viewModel::removeDeviceBlockedPackage,
                                onClearAuditLogs = viewModel::clearDeviceAuditLogs,
                                onToggleHandOverlay = viewModel::setDeviceShowHandOverlay,
                                onToggleAutoRegisterMcp = viewModel::setDeviceAutoRegisterMcp,
                                onSyncMcpToEngine = viewModel::syncDeviceMcpToEngine,
                                onRunDeviceSelfTest = viewModel::runDeviceSelfTest,
                                capabilityMatrixState = uiState.deviceCapabilityMatrixUiState,
                                onToggleScreenControl = viewModel::setScreenControlCapabilityEnabled,
                                onToggleNotifications = viewModel::setNotificationsCapabilityEnabled,
                                onOpenNotificationListenerSettings = openNotificationListenerSettingsAction,
                                onToggleSystemControl = viewModel::setSystemControlCapabilityEnabled,
                                onToggleAppsAndClipboard = viewModel::setAppsAndClipboardCapabilityEnabled,
                                onToggleShizukuShell = viewModel::setShizukuShellCapabilityEnabled,
                            )
                        }

                        AgyNavTab.EXTENSIONS -> {
                            ExtensionsScreen(
                                uiState = uiState,
                                onToggleSshMcp = viewModel::toggleSshMcp,
                                onToggleDeviceMcp = viewModel::toggleDeviceMcp,
                                onClearSessionRules = viewModel::clearSessionPermissionRules,
                                onDismissNotice = viewModel::dismissExtensionNotice,
                                onPluginInstallSpecChange = viewModel::onPluginInstallSpecChange,
                                onInstallPlugin = viewModel::installPlugin,
                                onSetPluginEnabled = viewModel::setPluginEnabled,
                                onUninstallPlugin = viewModel::uninstallPlugin,
                                onRefreshPlugins = viewModel::refreshPlugins,
                                onMarketSearchQueryChange = viewModel::onMarketSearchQueryChange,
                                onSelectMarketCategory = viewModel::selectMarketCategory,
                                onSelectMarketSource = viewModel::selectMarketSourceFilter,
                                onRefreshMarket = viewModel::refreshMarketPlugins,
                                onInstallMarketPlugin = viewModel::installMarketPlugin,
                                onSetMarketPluginEnabled = viewModel::setMarketPluginEnabled,
                                onUninstallMarketPlugin = viewModel::uninstallMarketPlugin,
                                onOpenGitHubInstallDialog = viewModel::openGitHubInstallDialog,
                                onDismissGitHubInstallDialog = viewModel::dismissGitHubInstallDialog,
                                onGitHubInstallUrlChange = viewModel::onGitHubInstallUrlChange,
                                onSubmitGitHubInstall = viewModel::installPluginFromGitHubUrl,
                                onOpenSidecarPanel = { panelId ->
                                    isSplitBrowserOpen = false
                                    viewModel.openSidecarPane(panelId)
                                },
                            )
                        }

                        AgyNavTab.TOKEN_ANALYTICS -> {
                            TokenAnalyticsScreen(
                                uiState = uiState,
                                onBack = { viewModel.selectTab(AgyNavTab.CHAT) },
                                onRefresh = {
                                    viewModel.refreshTokenAnalytics()
                                    viewModel.refreshAccountQuota(force = true)
                                },
                                onRefreshQuota = { viewModel.refreshAccountQuota(force = true) },
                            )
                        }

                        AgyNavTab.CONNECTIONS -> {
                            ConnectionsScreen(
                                uiState = uiState,
                                onOpenSubpage = viewModel::openConnectionsSubpage,
                                onNavigateBack = { viewModel.navigateBackFromSubpage() },
                                onSaveSshHost = viewModel::saveSshHost,
                                onDeleteSshHost = viewModel::deleteSshHost,
                                onSelectActiveSshHost = viewModel::selectActiveSshHost,
                                onTestSshHost = viewModel::testSshHost,
                                onClearSessionRules = viewModel::clearSessionPermissionRules,
                            )
                        }

                        AgyNavTab.SETTINGS -> {
                            SettingsScreen(
                                uiState = uiState,
                                onSelectModel = viewModel::selectModel,
                                onSelectEffort = viewModel::selectEffort,
                                onRefreshModels = viewModel::refreshModels,
                                onSelectPermissionMode = viewModel::selectPermissionMode,
                                onSetTerminalSandboxEnabled = viewModel::setTerminalSandboxEnabled,
                                onLaunchForegroundService = viewModel::requestLaunchForegroundService,
                                onStartPkceLogin = viewModel::startPkceLogin,
                                onOpenAuthUrl = authUrlLauncher,
                                onPkceCodeInputChange = viewModel::onPkceCodeInputChange,
                                onSubmitPkceCode = viewModel::submitPkceAuthorizationCode,
                                onCancelPkceLogin = viewModel::cancelPkceLogin,
                                onSaveApiKey = viewModel::saveGeminiApiKey,
                                onClearCredentials = viewModel::clearCredentials,
                                onRefreshAuthStatus = viewModel::refreshAuthStatus,
                                onUpdateProxyConfig = viewModel::updateProxyConfig,
                                onOpenSubpage = viewModel::openSettingsSubpage,
                                onNavigateBack = { viewModel.navigateBackFromSubpage() },
                                onSelectPermissionPreset = viewModel::selectPermissionPreset,
                                onSetDarkThemeOverride = viewModel::setDarkThemeOverride,
                                onSelectBrainRoute = viewModel::setActiveBrainRoute,
                                onSelectActiveSecondaryApiProfile = viewModel::selectActiveSecondaryApiProfile,
                                onSaveSecondaryApiProfile = viewModel::saveSecondaryApiProfile,
                                onDeleteSecondaryApiProfile = viewModel::deleteSecondaryApiProfile,
                                onTestSecondaryApiProfile = viewModel::testSecondaryApiProfile,
                                onRefreshQuota = { viewModel.refreshAccountQuota(force = true) },
                                onOpenTokenAnalytics = {
                                    isSplitBrowserOpen = false
                                    viewModel.openTokenAnalyticsScreen()
                                },
                            )
                        }
                    }
                }
            }

            // Independent Engine Advanced Settings overlay (opened from FloatingEngineDock -> 引擎设置)
            if (isEngineSettingsOpen) {
                EngineAdvancedSettingsScreen(
                    uiState = uiState,
                    engineStatus = engineDockStatus,
                    engineStatusLabel = engineStatusLabel,
                    remoteControlRunning = effectiveRemoteControlRunning,
                    remoteControlStatusText = effectiveRemoteControlStatusText,
                    onBack = { isEngineSettingsOpen = false },
                    onRestartEngine = handleRestartEngine,
                    onOpenEngineTerminal = { isEngineTerminalOpen = true },
                    onLaunchForegroundService = viewModel::requestLaunchForegroundService,
                    onUpdateProxyConfig = viewModel::updateProxyConfig,
                    onToggleRemoteControl = handleToggleRemoteControl,
                    onOpenCloudLinuxWeb = { url ->
                        isEngineSettingsOpen = false
                        viewModel.selectTab(AgyNavTab.CHAT)
                        openCloudLinuxBrowser(url, cloudLinuxRemoteAgentTitle)
                    },
                    onOpenSshHostManager = {
                        isEngineSettingsOpen = false
                        viewModel.openConnectionsSubpage(ConnectionsSubpage.SSH_HOSTS)
                    },
                    onOpenDeviceControl = {
                        isEngineSettingsOpen = false
                        isSplitBrowserOpen = false
                        viewModel.closeAuxiliaryPane()
                        viewModel.refreshDeviceControlStatus()
                        viewModel.selectTab(AgyNavTab.DEVICE_CONTROL)
                    },
                    onOpenBrainRouteSettings = {
                        isEngineSettingsOpen = false
                        isSplitBrowserOpen = false
                        viewModel.closeAuxiliaryPane()
                        viewModel.openSettingsSubpage(SettingsSubpage.BRAIN_ROUTE_AND_API)
                    },
                )
            }

            // Floating Engine Dock mounted at root overlay (hidden while EngineAdvancedSettingsScreen is open)
            if (!isEngineSettingsOpen) {
                FloatingEngineDock(
                    status = engineDockStatus,
                    onRestartEngine = handleRestartEngine,
                    onOpenTerminal = { isEngineTerminalOpen = true },
                    onOpenEngineSettings = { isEngineSettingsOpen = true },
                )
            }
        }

        if (isEngineTerminalOpen) {
            EngineTerminalSheet(
                status = engineDockStatus,
                statusLabel = engineStatusLabel,
                logLines = effectiveTerminalLogs,
                onSendCommand = handleSendTerminalCommand,
                onRestartEngine = handleRestartEngine,
                onClearLogs = viewModel::clearEngineTerminalLogs,
                onDismiss = { isEngineTerminalOpen = false },
            )
        }

        if (uiState.isTokenSheetVisible) {
            TokenBreakdownSheet(
                cumulativeUsage = uiState.cumulativeUsage,
                turnHistory = uiState.turnHistory,
                onDismiss = viewModel::dismissTokenDetailsSheet,
                selectedModel = uiState.selectedModel,
                onCompactContext = viewModel::sendCompactCommand,
                accountQuota = uiState.accountQuota,
                isRefreshingQuota = uiState.isRefreshingQuota,
                quotaErrorMessage = uiState.quotaErrorMessage,
                onRefreshQuota = { viewModel.refreshAccountQuota(force = true) },
                onOpenTokenAnalytics = {
                    isSplitBrowserOpen = false
                    viewModel.openTokenAnalyticsScreen()
                },
            )
        }

        if (uiState.isModelSheetVisible) {
            ModelQuickSwitchBottomSheet(
                selectedModel = uiState.selectedModel,
                availableModels = uiState.availableModels,
                selectedEffort = uiState.selectedEffort,
                isRefreshingModels = uiState.isRefreshingModels,
                onSelectModel = viewModel::selectModel,
                onSelectEffort = viewModel::selectEffort,
                onRefreshModels = viewModel::refreshModels,
                onDismiss = viewModel::dismissModelSheet,
            )
        }

        uiState.pendingPermissionRequest?.let { request ->
            PermissionGateDialog(
                request = request,
                pendingCount = uiState.pendingPermissionCount,
                onDeny = { reqId -> viewModel.denyPermission(reqId) },
                onApproveOnce = { reqId -> viewModel.approvePermissionOnce(reqId) },
                onApproveForSession = { reqId -> viewModel.approvePermissionForSession(reqId) },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppNavigationScaffold(
    uiState: AgyUiState,
    snackbarHostState: SnackbarHostState,
    isSplitBrowserOpen: Boolean,
    isWorkspaceInspectorOpen: Boolean,
    archivedConversationIds: Set<String>,
    projects: List<DrawerProjectItem>,
    conversationProjectMap: Map<String, String> = emptyMap(),
    extensionEntries: List<DrawerExtensionEntry> = emptyList(),
    onSelectTab: (AgyNavTab) -> Unit,
    onNavigateToAccountSettings: () -> Unit,
    onSelectConversation: (String) -> Unit,
    onDeleteConversation: (String) -> Unit,
    onTogglePinConversation: (String) -> Unit,
    onRenameConversation: (String, String) -> Unit,
    onToggleArchiveConversation: (String) -> Unit,
    onOpenSplitPaneForConversation: (String) -> Unit,
    onDuplicateConversation: (String) -> Unit,
    onOpenAutomationTasks: () -> Unit,
    onOpenSkillsCustomization: () -> Unit,
    onOpenDeviceControl: () -> Unit,
    onTriggerDeviceEmergencyStop: () -> Unit,
    onOpenExtensionEntry: (DrawerExtensionEntry) -> Unit,
    onOpenTokenAnalytics: () -> Unit,
    onRefreshQuota: () -> Unit,
    onCreateProject: (String) -> Unit,
    onSelectProject: (DrawerProjectItem) -> Unit,
    onConversationSearchChange: (String) -> Unit,
    onNewConversation: () -> Unit,
    onOpenTokenSheet: () -> Unit,
    onOpenModelSheet: () -> Unit,
    onToggleWorkspaceInspector: () -> Unit,
    onToggleSplitBrowser: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (AgyNavTab) -> Unit,
) {
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val needsAuth = uiState.authState is AuthState.Unauthenticated ||
        uiState.authState is AuthState.Error

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            AppNavigationDrawer(
                uiState = uiState,
                needsAuth = needsAuth,
                onSelectTab = { tab ->
                    onSelectTab(tab)
                    scope.launch { drawerState.close() }
                },
                onNavigateToAccountSettings = {
                    onNavigateToAccountSettings()
                    scope.launch { drawerState.close() }
                },
                onSelectConversation = { id ->
                    onSelectConversation(id)
                    scope.launch { drawerState.close() }
                },
                onDeleteConversation = onDeleteConversation,
                onTogglePinConversation = onTogglePinConversation,
                onRenameConversation = onRenameConversation,
                onConversationSearchChange = onConversationSearchChange,
                onNewConversation = {
                    onNewConversation()
                    scope.launch { drawerState.close() }
                },
                archivedConversationIds = archivedConversationIds,
                onToggleArchiveConversation = onToggleArchiveConversation,
                onOpenSplitPaneForConversation = { id ->
                    onOpenSplitPaneForConversation(id)
                    scope.launch { drawerState.close() }
                },
                onDuplicateConversation = onDuplicateConversation,
                onOpenExtensions = {
                    onSelectTab(AgyNavTab.EXTENSIONS)
                    scope.launch { drawerState.close() }
                },
                onOpenSkillsCustomization = {
                    onOpenSkillsCustomization()
                    scope.launch { drawerState.close() }
                },
                onOpenDeviceControl = {
                    onOpenDeviceControl()
                    scope.launch { drawerState.close() }
                },
                onOpenAutomationTasks = {
                    onOpenAutomationTasks()
                    scope.launch { drawerState.close() }
                },
                onOpenTokenStatsExtension = {
                    onOpenTokenAnalytics()
                    scope.launch { drawerState.close() }
                },
                onRefreshQuota = onRefreshQuota,
                projects = projects,
                conversationProjectMap = conversationProjectMap,
                onCreateProject = onCreateProject,
                onSelectProject = { project ->
                    onSelectProject(project)
                    if (project.isCloudRemote) {
                        scope.launch { drawerState.close() }
                    }
                },
                extensionEntries = extensionEntries,
                onOpenExtensionEntry = { entry ->
                    onOpenExtensionEntry(entry)
                    scope.launch { drawerState.close() }
                },
            )
        },
        modifier = modifier.fillMaxSize(),
    ) {
        Scaffold(
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            topBar = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    AppTopBar(
                        uiState = uiState,
                        needsAuth = needsAuth,
                        isSplitBrowserOpen = isSplitBrowserOpen,
                        isWorkspaceInspectorOpen = isWorkspaceInspectorOpen,
                        onOpenDrawer = { scope.launch { drawerState.open() } },
                        onOpenModelSheet = onOpenModelSheet,
                        onOpenTokenSheet = onOpenTokenSheet,
                        onToggleWorkspaceInspector = onToggleWorkspaceInspector,
                        onToggleSplitBrowser = onToggleSplitBrowser,
                        onNewConversation = onNewConversation,
                    )
                    DeviceKillSwitchBanner(
                        masterEnabled = uiState.deviceControlUiState.masterEnabled,
                        emergencyStopped = uiState.deviceControlUiState.emergencyStopped,
                        onEmergencyStop = onTriggerDeviceEmergencyStop,
                        endpointLabel = uiState.deviceControlUiState.mcpEndpointUrl,
                        onOpenConsole = onOpenDeviceControl,
                    )
                }
            },
            contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0.dp),
        ) { innerPadding ->
            // ChatScreen owns its own navigationBars union ime insets so the composer lifts
            // smoothly with the soft keyboard and never produces double bottom padding.
            val contentModifier = if (uiState.selectedTab == AgyNavTab.CHAT) {
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            } else {
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .navigationBarsPadding()
            }
            Box(modifier = contentModifier) {
                content(uiState.selectedTab)
            }
        }
    }
}

@Composable
private fun AppTopBar(
    uiState: AgyUiState,
    needsAuth: Boolean,
    isSplitBrowserOpen: Boolean,
    isWorkspaceInspectorOpen: Boolean,
    onOpenDrawer: () -> Unit,
    onOpenModelSheet: () -> Unit,
    onOpenTokenSheet: () -> Unit,
    onToggleWorkspaceInspector: () -> Unit,
    onToggleSplitBrowser: () -> Unit,
    onNewConversation: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 1.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onOpenDrawer) {
                Icon(
                    imageVector = AgyIcons.Menu,
                    contentDescription = stringResource(com.agymobile.R.string.drawer_open),
                    modifier = Modifier.size(22.dp),
                )
            }

            // Center capsule: clickable model + workspace pill opening quick-switch bottom sheet.
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .clip(MaterialTheme.shapes.extraLarge)
                    .clickable(onClick = onOpenModelSheet),
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(1.dp),
                    ) {
                        Text(
                            text = "${AgyFormatters.formatModelDisplayName(uiState.selectedModel)} · ${
                                AgyFormatters.formatEffortLabel(uiState.selectedEffort)
                            }",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = uiState.activeWorkspace?.displayName ?: stringResource(com.agymobile.R.string.default_sandbox_workspace),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Icon(
                        imageVector = AgyIcons.ChevronDown,
                        contentDescription = stringResource(com.agymobile.R.string.model_quick_switch_cd),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.width(4.dp))

            BadgedBox(
                badge = {
                    if (needsAuth) {
                        Badge()
                    }
                },
            ) {
                TokenCacheBadge(
                    cumulativeUsage = uiState.cumulativeUsage,
                    onClick = onOpenTokenSheet,
                    modelSlug = uiState.selectedModel,
                    accountQuota = uiState.accountQuota,
                )
            }

            IconButton(onClick = onToggleWorkspaceInspector) {
                Icon(
                    imageVector = AgyIcons.Folder,
                    contentDescription = if (isWorkspaceInspectorOpen) {
                        stringResource(com.agymobile.R.string.v1_topbar_close_workspace_inspector)
                    } else {
                        stringResource(com.agymobile.R.string.v1_topbar_open_workspace_inspector)
                    },
                    tint = if (isWorkspaceInspectorOpen) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    modifier = Modifier.size(20.dp),
                )
            }

            IconButton(onClick = onToggleSplitBrowser) {
                Icon(
                    imageVector = AgyIcons.OpenInBrowser,
                    contentDescription = if (isSplitBrowserOpen) {
                        stringResource(com.agymobile.R.string.close_split_browser)
                    } else {
                        stringResource(com.agymobile.R.string.open_split_browser)
                    },
                    tint = if (isSplitBrowserOpen) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    modifier = Modifier.size(20.dp),
                )
            }

            IconButton(onClick = onNewConversation) {
                Icon(
                    imageVector = AgyIcons.Plus,
                    contentDescription = stringResource(com.agymobile.R.string.new_conversation),
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModelQuickSwitchBottomSheet(
    selectedModel: String,
    availableModels: List<String>,
    selectedEffort: ReasoningEffort,
    isRefreshingModels: Boolean,
    onSelectModel: (String) -> Unit,
    onSelectEffort: (ReasoningEffort) -> Unit,
    onRefreshModels: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var customModelDraft by remember { mutableStateOf("") }
    val distinctModels = remember(availableModels) { AgyFormatters.distinctModelFamilies(availableModels) }
    val selectedDisplayName = remember(selectedModel) { AgyFormatters.formatModelDisplayName(selectedModel) }
    val effortChoices = remember {
        listOf(ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH, ReasoningEffort.XHIGH)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(com.agymobile.R.string.model_and_effort_title), style = MaterialTheme.typography.titleMedium)
                IconButton(
                    onClick = onRefreshModels,
                    enabled = !isRefreshingModels,
                ) {
                    if (isRefreshingModels) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(
                            imageVector = AgyIcons.Refresh,
                            contentDescription = stringResource(com.agymobile.R.string.refresh_model_list),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                distinctModels.forEach { slug ->
                    val displayName = AgyFormatters.formatModelDisplayName(slug)
                    val selected = displayName.equals(selectedDisplayName, ignoreCase = true)
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                val resolved = AgyFormatters.resolveModelSlugWithEffort(slug, selectedEffort)
                                onSelectModel(resolved)
                            },
                        shape = RoundedCornerShape(10.dp),
                        color = if (selected) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainer
                        },
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = displayName,
                                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                                color = if (selected) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                            )
                            if (selected) {
                                Icon(
                                    imageVector = AgyIcons.Check,
                                    contentDescription = stringResource(com.agymobile.R.string.current_selected),
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }

            Text(
                text = stringResource(com.agymobile.R.string.effort_label),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                effortChoices.forEach { effort ->
                    FilterChip(
                        selected = effort == selectedEffort,
                        onClick = { onSelectEffort(effort) },
                        label = {
                            Text(
                                text = AgyFormatters.formatEffortLabel(effort),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        },
                    )
                }
            }

            OutlinedTextField(
                value = customModelDraft,
                onValueChange = { customModelDraft = it },
                label = { Text(stringResource(com.agymobile.R.string.custom_model_slug)) },
                singleLine = true,
                trailingIcon = {
                    TextButton(
                        onClick = {
                            if (customModelDraft.isNotBlank()) {
                                onSelectModel(customModelDraft.trim())
                                customModelDraft = ""
                            }
                        },
                    ) {
                        Text(stringResource(com.agymobile.R.string.apply))
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(modifier = Modifier.height(6.dp))
        }
    }
}

@Composable
private fun DrawerNavItem(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    badgeCount: Int = 0,
) {
    NavigationDrawerItem(
        label = { Text(label) },
        icon = {
            BadgedBox(
                badge = {
                    if (badgeCount > 0) {
                        Badge { Text("$badgeCount") }
                    }
                },
            ) {
                Icon(imageVector = icon, contentDescription = null)
            }
        },
        selected = selected,
        onClick = onClick,
        modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding),
    )
}

private val automationTimeFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.US)

private fun formatAutomationEpochMs(epochMs: Long): String {
    if (epochMs <= 0L) return ""
    return runCatching {
        Instant.ofEpochMilli(epochMs)
            .atZone(ZoneId.systemDefault())
            .format(automationTimeFormatter)
    }.getOrDefault("")
}

private fun formatAutomationDuration(startedAtMs: Long, finishedAtMs: Long): String {
    val diffMs = (finishedAtMs - startedAtMs).coerceAtLeast(0L)
    return when {
        diffMs < 1_000L -> "${diffMs} ms"
        diffMs < 60_000L -> String.format(Locale.US, "%.1f s", diffMs / 1_000.0)
        else -> {
            val totalSeconds = diffMs / 1_000L
            "${totalSeconds / 60}m ${totalSeconds % 60}s"
        }
    }
}

private fun AutomationTaskDraft.toAutomationTaskRecord(
    existing: AutomationTaskRecord? = null,
): AutomationTaskRecord = AutomationTaskRecord(
    id = id?.trim().orEmpty(),
    name = name.trim(),
    cronExpression = cronExpression.trim(),
    prompt = prompt.trim(),
    projectId = projectId.trim(),
    environment = environment.trim(),
    enabled = enabled,
    createdAtMs = existing?.createdAtMs ?: 0L,
    lastRunAtMs = existing?.lastRunAtMs,
    lastRunStatus = existing?.lastRunStatus ?: AutomationRunStatus.IDLE,
    lastRunSummary = existing?.lastRunSummary.orEmpty(),
    nextRunAtMs = if (existing != null && existing.cronExpression == cronExpression.trim()) {
        existing.nextRunAtMs
    } else {
        null
    },
)

private fun parseCustomizationKind(raw: String): CustomizationKind =
    when (normalizeCustomizationKind(raw)) {
        "RULE" -> CustomizationKind.RULE
        "WORKFLOW" -> CustomizationKind.WORKFLOW
        else -> CustomizationKind.SKILL
    }

private fun parseCustomizationScope(raw: String): CustomizationScope =
    when (normalizeCustomizationScope(raw)) {
        "WORKSPACE" -> CustomizationScope.WORKSPACE
        else -> CustomizationScope.GLOBAL
    }

private fun openAuthUrlInBrowser(context: Context, rawUrl: String) {
    val parsed = runCatching { Uri.parse(rawUrl.trim()) }.getOrNull()
    val scheme = parsed?.scheme?.lowercase()
    if (parsed == null || (scheme != "https" && scheme != "http")) {
        Toast.makeText(context, context.getString(com.agymobile.R.string.invalid_auth_url_scheme), Toast.LENGTH_SHORT).show()
        return
    }

    val intent = Intent(Intent.ACTION_VIEW, parsed).apply {
        addCategory(Intent.CATEGORY_BROWSABLE)
        // Request Chrome Custom Tabs presentation when a supporting browser is installed.
        putExtras(
            Bundle().apply {
                putBinder("android.support.customtabs.extra.SESSION", null)
            },
        )
        if (context !is Activity) {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, context.getString(com.agymobile.R.string.no_browser_found), Toast.LENGTH_LONG).show()
    } catch (_: SecurityException) {
        Toast.makeText(context, context.getString(com.agymobile.R.string.cannot_launch_browser), Toast.LENGTH_LONG).show()
    }
}

private const val SHIZUKU_GUIDE_URL = "https://shizuku.rikka.app"

private fun openSystemAccessibilitySettings(context: Context) {
    val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }
}

private fun openSystemNotificationListenerSettings(context: Context) {
    val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }
}

private fun openShizukuGuideOrApp(context: Context) {
    val launchIntent = runCatching {
        context.packageManager.getLaunchIntentForPackage(ShizukuDeviceBridge.SHIZUKU_MANAGER_PACKAGE)
    }.getOrNull()
    if (launchIntent != null) {
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(launchIntent) }.isSuccess) {
            return
        }
    }
    val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse(SHIZUKU_GUIDE_URL)).apply {
        addCategory(Intent.CATEGORY_BROWSABLE)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(webIntent) }
}

private sealed interface DocumentReadOutcome {
    data class Success(
        val displayName: String,
        val mimeType: String,
        val bytes: ByteArray,
    ) : DocumentReadOutcome

    data object TooLarge : DocumentReadOutcome

    data class Error(val message: String) : DocumentReadOutcome
}

private fun readDocumentBytesBounded(
    context: Context,
    uri: Uri,
    maxBytes: Long,
): DocumentReadOutcome {
    val resolver = context.contentResolver
    var displayName: String? = null
    var reportedSize: Long = -1L

    runCatching {
        resolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIndex >= 0) {
                    displayName = cursor.getString(nameIndex)
                }
                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                    reportedSize = cursor.getLong(sizeIndex)
                }
            }
        }
    }

    if (reportedSize > maxBytes) {
        return DocumentReadOutcome.TooLarge
    }

    val safeName = displayName?.trim()?.takeIf { it.isNotEmpty() }
        ?: uri.lastPathSegment?.substringAfterLast('/')?.trim()?.takeIf { it.isNotEmpty() }
        ?: "attachment"
    val mimeType = runCatching { resolver.getType(uri) }.getOrNull()
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?: "application/octet-stream"

    return try {
        val inputStream = resolver.openInputStream(uri)
            ?: return DocumentReadOutcome.Error("")
        inputStream.use { stream ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8 * 1024)
            var totalRead = 0L
            while (true) {
                val count = stream.read(buffer)
                if (count <= 0) break
                totalRead += count.toLong()
                if (totalRead > maxBytes) {
                    return DocumentReadOutcome.TooLarge
                }
                out.write(buffer, 0, count)
            }
            DocumentReadOutcome.Success(
                displayName = safeName,
                mimeType = mimeType,
                bytes = out.toByteArray(),
            )
        }
    } catch (t: Throwable) {
        DocumentReadOutcome.Error(t.message.orEmpty())
    }
}
