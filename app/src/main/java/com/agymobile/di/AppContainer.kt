package com.agymobile.di

import android.content.Context
import com.agymobile.contract.AgyBinaryLocator
import com.agymobile.contract.AgyForegroundServiceController
import com.agymobile.contract.AgyLaunchMode
import com.agymobile.contract.AgyMarketService
import com.agymobile.contract.AgyPluginManager
import com.agymobile.contract.AgyProcessManager
import com.agymobile.contract.AgySettingsStore
import com.agymobile.contract.AndroidDeviceMcpContract
import com.agymobile.contract.AndroidSshMcpContract
import com.agymobile.contract.AttachmentStager
import com.agymobile.contract.AuthManager
import com.agymobile.contract.AuthState
import com.agymobile.contract.AutomationRepository
import com.agymobile.contract.AutomationSchedulerEngine
import com.agymobile.contract.AutomationTaskRecord
import com.agymobile.contract.BrowserTabRepository
import com.agymobile.contract.CustomizationAssetRepository
import com.agymobile.contract.DesktopParityDefaults
import com.agymobile.contract.DeviceControlController
import com.agymobile.contract.ExecutionEnvironment
import com.agymobile.contract.PermissionGate
import com.agymobile.contract.ProjectRepository
import com.agymobile.contract.SecondaryApiEngine
import com.agymobile.contract.SidecarHostGuard
import com.agymobile.contract.SshCommandBridge
import com.agymobile.contract.SshProfileRepository
import com.agymobile.contract.WorkspaceInspector
import com.agymobile.contract.WorkspaceSandbox
import com.agymobile.engine.AndroidKeystoreApiKeyVault
import com.agymobile.engine.PermissionGateEngine
import com.agymobile.engine.SecondaryApiProfileStore
import com.agymobile.engine.StandardApiToolLoopEngine
import com.agymobile.engine.StreamJsonSessionEngine
import com.agymobile.engine.StubMcpExtensionRegistry
import com.agymobile.runtime.AgyAccountQuotaRepository
import com.agymobile.runtime.AgyMarketCatalogClient
import com.agymobile.runtime.AgyMcpAutoRegistrar
import com.agymobile.runtime.AgyProcessConfigMapper
import com.agymobile.runtime.AndroidAgyForegroundServiceController
import com.agymobile.runtime.AndroidKeystoreCredentialStore
import com.agymobile.runtime.AttachmentStagingManager
import com.agymobile.runtime.AutomationBackgroundExecutorRegistry
import com.agymobile.runtime.AutomationWorkManagerScheduler
import com.agymobile.runtime.CredentialStore
import com.agymobile.runtime.DefaultAgyBinaryLocator
import com.agymobile.runtime.DefaultAgyPluginManager
import com.agymobile.runtime.DefaultAgyProcessManager
import com.agymobile.runtime.DefaultAuthManager
import com.agymobile.runtime.DefaultAutomationEngine
import com.agymobile.runtime.DefaultEngineRuntimeController
import com.agymobile.runtime.DefaultSidecarHostGuard
import com.agymobile.runtime.DefaultWorkspaceInitializer
import com.agymobile.runtime.DefaultWorkspaceInitResult
import com.agymobile.runtime.FileAutomationRepository
import com.agymobile.runtime.FileBrowserTabRepository
import com.agymobile.runtime.FileCustomizationAssetRepository
import com.agymobile.runtime.FileProjectRepository
import com.agymobile.runtime.OfficialPluginManifestValidator
import com.agymobile.runtime.SharedPreferencesAgySettingsStore
import com.agymobile.runtime.SharedPreferencesWorkspaceRegistry
import com.agymobile.runtime.TokenAnalyticsRepository
import com.agymobile.runtime.WorkspaceFileInspector
import com.agymobile.runtime.WorkspaceRegistry
import com.agymobile.runtime.WorkspaceSandboxManager
import com.agymobile.mcp.device.AndroidDeviceActionExecutor
import com.agymobile.mcp.device.AndroidSystemControlExecutor
import com.agymobile.mcp.device.DeviceAccessibilityBridge
import com.agymobile.mcp.device.DeviceNotificationBridge
import com.agymobile.mcp.device.DeviceNotificationProvider
import com.agymobile.mcp.device.DevicePolicyAndAuditStore
import com.agymobile.mcp.device.RealAndroidDeviceMcpServer
import com.agymobile.mcp.device.SystemControlExecutor
import com.agymobile.mcp.ssh.AndroidKeystoreSshSecretVault
import com.agymobile.mcp.ssh.JschSshTransport
import com.agymobile.mcp.ssh.RealAndroidSshMcpServer
import com.agymobile.mcp.ssh.SharedPreferencesSshProfileRepository
import com.agymobile.ui.components.buildRemoteAgentEnvMap
import com.agymobile.ui.state.ConversationStore
import com.agymobile.ui.state.FileConversationStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File
import java.time.ZoneId

/**
 * Manual dependency-injection container assembling the real `runtime` and `engine` implementations
 * behind the frozen `com.agymobile.contract.*` interfaces.
 *
 * All isolation directories (`homeDir`, `tmpDir`, `workspaceRoot`) are derived strictly from the
 * app-private `context.filesDir` / `context.cacheDir` via [WorkspaceSandboxManager]; no external
 * credential directories or hardcoded paths are ever touched.
 *
 * Phase 1.5 integration additionally materializes the built-in `default` workspace on first launch,
 * persists desktop-aligned settings via [SharedPreferencesAgySettingsStore], registers workspaces
 * through [SharedPreferencesWorkspaceRegistry], and bridges the real `agy plugin` subcommands via
 * [DefaultAgyPluginManager].
 */
class AppContainer(context: Context) {

    private val appContext: Context = context.applicationContext ?: context

    /** Creates (idempotently) the out-of-the-box `filesDir/workspaces/default` workspace. */
    private val workspaceInitializer: DefaultWorkspaceInitializer by lazy {
        DefaultWorkspaceInitializer(appContext)
    }

    /** Result of materializing the built-in default workspace. */
    private val defaultWorkspaceInitResult: DefaultWorkspaceInitResult by lazy {
        workspaceInitializer.ensureDefaultWorkspace().getOrThrow()
    }

    /** Non-secret desktop-aligned settings (model / effort / execution mode / sandbox / proxy). */
    val settingsStore: AgySettingsStore by lazy {
        SharedPreferencesAgySettingsStore(appContext)
    }

    /** Persisted multi-workspace registry and active-workspace id. */
    val workspaceRegistry: WorkspaceRegistry by lazy {
        SharedPreferencesWorkspaceRegistry(appContext)
    }

    /** Lightweight JSON-file persistence for multi-conversation history and recent messages. */
    val conversationStore: ConversationStore by lazy {
        FileConversationStore(File(appContext.filesDir, FileConversationStore.DEFAULT_FILE_NAME))
    }

    /** Locates the packaged `jniLibs/arm64-v8a/libagy.so` executable in `nativeLibraryDir`. */
    val binaryLocator: AgyBinaryLocator by lazy {
        DefaultAgyBinaryLocator(appContext)
    }

    /** Coordinates the Android `dataSync` foreground service keeping `libagy.so` alive. */
    val foregroundServiceController: AgyForegroundServiceController by lazy {
        AndroidAgyForegroundServiceController(appContext)
    }

    /** Supervises the native `libagy.so` subprocess with isolated env and clean teardown. */
    val processManager: AgyProcessManager by lazy {
        DefaultAgyProcessManager(
            binaryLocator = binaryLocator,
            foregroundServiceController = foregroundServiceController,
        )
    }

    /** Fail-closed unified gate for all high-risk agent actions. */
    val permissionGate: PermissionGate by lazy {
        PermissionGateEngine()
    }

    /** Enforces app-private workspace root containment and traversal prevention (registry-backed). */
    val workspaceSandboxManager: WorkspaceSandboxManager by lazy {
        WorkspaceSandboxManager(
            appFilesDir = appContext.filesDir,
            appCacheDir = appContext.cacheDir,
            permissionGate = permissionGate,
            workspaceRegistry = workspaceRegistry,
        )
    }

    /** Frozen contract view of the sandbox, shared across runtime + UI wiring. */
    val workspaceSandbox: WorkspaceSandbox
        get() = workspaceSandboxManager

    /**
     * Real `azwosile/agy-market-catalog` client backed by the app-private cache dir and the
     * user-configured `settingsStore.load().httpProxy`, installed plugins resolved under
     * `$HOME/.gemini/config/plugins/<slug>` from the sandbox home dir.
     */
    val marketService: AgyMarketService by lazy {
        AgyMarketCatalogClient(
            cacheDir = appContext.cacheDir,
            homeDirProvider = { workspaceSandboxManager.isolationPaths().homeDir },
            proxyUrlProvider = { settingsStore.load().httpProxy.takeIf { it.isNotBlank() } },
        )
    }

    /** Android Keystore AES-256-GCM encrypted credential persistence. */
    val credentialStore: CredentialStore by lazy {
        AndroidKeystoreCredentialStore(appContext)
    }

    /** Official `agy acp --login` PKCE flow plus Keystore-backed Gemini API key management. */
    val authManager: AuthManager by lazy {
        DefaultAuthManager(
            binaryLocator = binaryLocator,
            workspaceSandbox = workspaceSandbox,
            credentialStore = credentialStore,
        )
    }

    /** Bridges the real `agy plugin` subcommands over [processManager] with offline-safe errors. */
    val pluginManager: AgyPluginManager by lazy {
        DefaultAgyPluginManager(
            processManager = processManager,
            processConfigProvider = {
                val settings = settingsStore.load()
                val isolation = workspaceSandbox.isolationPaths()
                val workspaceRoot = workspaceSandbox.activeWorkspace.value?.rootPath
                    ?: defaultWorkspaceRootPath
                AgyProcessConfigMapper.buildStreamConfig(
                    settings = settings,
                    isolation = isolation,
                    workspaceRoot = workspaceRoot,
                )
            },
            marketClient = marketService as? AgyMarketCatalogClient,
        )
    }

    /** Bidirectional NDJSON conversation engine over [processManager]. */
    val sessionEngine: StreamJsonSessionEngine by lazy {
        StreamJsonSessionEngine(
            processManager = processManager,
            foregroundServiceController = foregroundServiceController,
        )
    }

    /** Fail-closed registry for Phase 2 local MCP extensions (disabled by default). */
    val mcpExtensionRegistry: StubMcpExtensionRegistry by lazy {
        StubMcpExtensionRegistry(permissionGate)
    }

    /**
     * Automates `libagy.so mcp add/remove/list` synchronization for built-in loopback MCP servers
     * (`android-device` & `android-ssh`) and maintains `agy-mobile-device-tools.md` rules.
     */
    val mcpAutoRegistrar: AgyMcpAutoRegistrar by lazy {
        AgyMcpAutoRegistrar(
            binaryLocator = binaryLocator,
            isolationPathsProvider = { workspaceSandboxManager.isolationPaths() },
            globalGeminiDirProvider = { File(workspaceSandboxManager.isolationPaths().geminiDir) },
        )
    }

    /** Platform system control executor (volume, brightness, flashlight, connectivity, alarms, safe links). */
    val systemControlExecutor: SystemControlExecutor by lazy {
        AndroidSystemControlExecutor(appContext)
    }

    /** Notification listener bridge exposing active notifications and inline RemoteInput replies. */
    val deviceNotificationProvider: DeviceNotificationProvider
        get() = DeviceNotificationBridge

    private val deviceMcpServerLazy = lazy {
        RealAndroidDeviceMcpServer(
            store = DevicePolicyAndAuditStore(appContext.filesDir),
            executor = AndroidDeviceActionExecutor(
                context = appContext,
                cacheDir = appContext.cacheDir,
                notificationProvider = deviceNotificationProvider,
                systemControlExecutor = systemControlExecutor,
            ),
            accessibilityConnectedFlow = DeviceAccessibilityBridge.connectedFlow,
            mcpAutoRegistrar = mcpAutoRegistrar,
        )
    }

    /**
     * Compliant, rootless Android Device Control MCP Server (Phase 2-C / S2): loopback JSON-RPC 2.0
     * server with 64-hex Bearer auth, granular 5-category capability matrix, safety guardrails,
     * Kill Switch, and persistent audit logs.
     */
    val deviceControlController: DeviceControlController
        get() = deviceMcpServerLazy.value

    /** Real Android Device MCP contract backed by [RealAndroidDeviceMcpServer]. */
    val deviceMcp: AndroidDeviceMcpContract
        get() = deviceMcpServerLazy.value

    /** Android Keystore AES-256-GCM vault encrypting secondary BYO-API keys. */
    val secondaryApiKeyVault: AndroidKeystoreApiKeyVault by lazy {
        AndroidKeystoreApiKeyVault(appContext)
    }

    /** Atomic JSON store for secondary API profiles, active profile ID, and active brain route. */
    val secondaryApiProfileStore: SecondaryApiProfileStore by lazy {
        SecondaryApiProfileStore(
            storageDir = appContext.filesDir,
            keyVault = secondaryApiKeyVault,
        )
    }

    /** Universal BYO-API multi-round tool loop sharing the local 20-tool Android Device MCP server. */
    val secondaryApiEngine: StandardApiToolLoopEngine by lazy {
        StandardApiToolLoopEngine(
            toolsProvider = { deviceMcpServerLazy.value.tools },
            toolInvoker = { request -> deviceMcpServerLazy.value.invokeTool(request) },
        )
    }

    /** Android Keystore AES-256-GCM vault encrypting SSH private keys, passphrases, and passwords. */
    val sshSecretVault: AndroidKeystoreSshSecretVault by lazy {
        AndroidKeystoreSshSecretVault(appContext)
    }

    /**
     * Persistent SSH host profile repository: non-secret metadata in a dedicated SharedPreferences
     * file, all credential material exclusively through [sshSecretVault].
     */
    val sshProfileRepository: SshProfileRepository by lazy {
        SharedPreferencesSshProfileRepository(
            context = appContext,
            secretVault = sshSecretVault,
        )
    }

    /**
     * Real built-in Android SSH MCP server (Phase 2-B): loopback JSON-RPC bridge + JSch transport,
     * TOFU host-key verification, remote directory allowlist, and PermissionGate-gated exec/write.
     */
    val sshMcp: AndroidSshMcpContract by lazy {
        RealAndroidSshMcpServer(
            repository = sshProfileRepository,
            permissionGate = permissionGate,
            transport = JschSshTransport(),
            mcpAutoRegistrar = mcpAutoRegistrar,
        )
    }

    /** Strongly-typed SSH command bridge view of [sshMcp] for exec/SFTP/file operations. */
    val sshCommandBridge: SshCommandBridge
        get() = sshMcp as SshCommandBridge

    /** Root path of the built-in default workspace, guaranteed to exist after init. */
    val defaultWorkspaceRootPath: String
        get() = defaultWorkspaceInitResult.rootPath

    /** Human-readable display name for the built-in default workspace. */
    val defaultWorkspaceDisplayName: String
        get() = "默认工作区"

    /** JSON-file sidebar project repository persisting local + cloud-remote project groupings. */
    val projectRepository: ProjectRepository by lazy {
        FileProjectRepository(
            storageFile = File(appContext.filesDir, FileProjectRepository.DEFAULT_FILE_NAME),
            defaultWorkspacePath = defaultWorkspaceRootPath,
        )
    }

    /** Persistent multi-tab embedded browser state and bookmarks (`filesDir/agy-browser-tabs.json`). */
    val browserTabRepository: BrowserTabRepository by lazy {
        FileBrowserTabRepository(
            storageFile = File(appContext.filesDir, FileBrowserTabRepository.DEFAULT_FILE_NAME),
            clock = System::currentTimeMillis,
        )
    }

    /** Persistent scheduled automation tasks, bounded run logs, and desktop `sidecar.json` codec. */
    val automationRepository: AutomationRepository by lazy {
        FileAutomationRepository(
            storageFile = File(appContext.filesDir, FileAutomationRepository.DEFAULT_FILE_NAME),
            maxLogs = 200,
            clock = System::currentTimeMillis,
            zoneId = ZoneId.systemDefault(),
        )
    }

    /** Coroutine-backed automation scheduler executing due/manual tasks in sandboxed one-shot mode. */
    val automationEngine: AutomationSchedulerEngine by lazy {
        DefaultAutomationEngine(
            repository = automationRepository,
            promptExecutor = { task -> executeAutomationTaskPrompt(task) },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            checkIntervalMs = 30_000L,
            clock = System::currentTimeMillis,
            zoneId = ZoneId.systemDefault(),
        )
    }

    private fun resolveActiveWorkspaceRootDir(): File {
        val activePath = workspaceSandboxManager.activeWorkspace.value?.rootPath
            ?.takeIf { it.isNotBlank() && !it.startsWith("content://", ignoreCase = true) }
            ?: defaultWorkspaceRootPath
        return File(activePath)
    }

    /** Sandboxed inspector for workspace file tree browsing, code previews, diffs, and artifacts. */
    val workspaceFileInspector: WorkspaceInspector by lazy {
        WorkspaceFileInspector(
            workspaceRootProvider = { resolveActiveWorkspaceRootDir() },
        )
    }

    /** Stages user-selected images and documents safely under `<workspaceRoot>/.agy-attachments/`. */
    val attachmentStager: AttachmentStager by lazy {
        AttachmentStagingManager()
    }

    private val automationWorkManagerSchedulerLazy = lazy {
        AutomationWorkManagerScheduler(appContext).also { scheduler ->
            AutomationBackgroundExecutorRegistry.promptExecutor = { task ->
                executeAutomationTaskPrompt(task)
            }
            AutomationBackgroundExecutorRegistry.onRunCompleted = { _, _ ->
                runCatching { automationEngine.refresh() }
            }
            runCatching {
                scheduler.syncAllTasks(automationRepository.loadTasks())
            }
        }
    }

    /** Real Android WorkManager scheduler keeping enabled automation tasks scheduled across process death. */
    val automationWorkManagerScheduler: AutomationWorkManagerScheduler
        get() = automationWorkManagerSchedulerLazy.value

    /**
     * File-backed repository for desktop-aligned Skills, Rules, and Workflows across global
     * (`filesDir/agy-home/.gemini`) and active workspace (`.gemini`) scopes.
     */
    val customizationAssetRepository: CustomizationAssetRepository by lazy {
        FileCustomizationAssetRepository(
            globalRootDir = File(appContext.filesDir, "agy-home/.gemini"),
            workspaceRootDirProvider = { resolveActiveWorkspaceRootDir() },
        )
    }

    /** Least-privilege security guard enforcing loopback/sandbox boundaries & Bearer Token injection. */
    val sidecarHostGuard: SidecarHostGuard by lazy {
        DefaultSidecarHostGuard()
    }

    /** Official `libagy.so usage --json` live quota repository with atomic local snapshot cache. */
    val accountQuotaRepository: AgyAccountQuotaRepository by lazy {
        AgyAccountQuotaRepository(
            binaryLocator = binaryLocator,
            isolationPathsProvider = { workspaceSandboxManager.isolationPaths() },
            cacheFile = File(appContext.filesDir, AgyAccountQuotaRepository.DEFAULT_CACHE_FILE_NAME),
            proxyEnvProvider = {
                val proxy = settingsStore.load().httpProxy.trim()
                if (proxy.isEmpty()) {
                    emptyMap()
                } else {
                    mapOf(
                        "HTTP_PROXY" to proxy,
                        "http_proxy" to proxy,
                        "HTTPS_PROXY" to proxy,
                        "https_proxy" to proxy,
                    )
                }
            },
        )
    }

    /** Strictly read-only Token analytics aggregator across local conversations and CLI summaries DB. */
    val tokenAnalyticsRepository: TokenAnalyticsRepository by lazy {
        TokenAnalyticsRepository(
            agyHomeDirProvider = { File(workspaceSandboxManager.isolationPaths().homeDir) },
        )
    }

    /** Validator and curated official/partner manifest catalog paired with [sidecarHostGuard]. */
    val officialPluginManifestValidator: OfficialPluginManifestValidator by lazy {
        OfficialPluginManifestValidator(
            sidecarHostGuard = sidecarHostGuard,
        )
    }

    /**
     * Executes an [AutomationTaskRecord] prompt inside sandbox constraints using non-blocking
     * one-shot `libagy.so -p <prompt> --output-format json`. Always degrades to a clear readable
     * [Result.failure] when unauthenticated, offline, targeting interactive Cloud Remote Agent, or
     * when the native binary is unavailable.
     */
    private suspend fun executeAutomationTaskPrompt(task: AutomationTaskRecord): Result<String> {
        val prompt = task.prompt.trim()
        if (prompt.isEmpty()) {
            return Result.failure(IllegalArgumentException("自动化任务提示词不能为空。"))
        }

        val env = ExecutionEnvironment.fromStoredValue(task.environment)
        if (env == ExecutionEnvironment.CLOUD_REMOTE_AGENT) {
            return Result.failure(
                UnsupportedOperationException(
                    "云端 Linux（--remote-agent）仅支持交互式终端或浏览器会话，暂不支持后台定时执行（${DesktopParityDefaults.OFFICIAL_REMOTE_AGENT_URL}）。",
                ),
            )
        }

        val authState = try {
            authManager.refreshStatus()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            authManager.authState.value
        }
        if (authState !is AuthState.Authenticated) {
            return Result.failure(
                IllegalStateException("未登录 Antigravity / Gemini 账号，请先完成登录或配置 API Key 后再执行自动化任务。"),
            )
        }

        val binaryPathResult = binaryLocator.resolveBinaryPath()
        if (binaryPathResult.isFailure) {
            val detail = binaryPathResult.exceptionOrNull()?.message ?: "libagy.so 不可用"
            return Result.failure(IllegalStateException("本地引擎未就绪：$detail"))
        }

        val settings = settingsStore.load()
        val isolation = workspaceSandbox.isolationPaths()
        val projectWorkspacePath = runCatching {
            projectRepository.loadProjects()
                .firstOrNull { it.id == task.projectId && !it.isCloudRemote }
                ?.workspacePath
                ?.takeIf { path ->
                    val dir = File(path)
                    dir.exists() && dir.isDirectory
                }
        }.getOrNull()
        val workspaceRoot = projectWorkspacePath
            ?: workspaceSandbox.activeWorkspace.value?.rootPath
            ?: defaultWorkspaceRootPath

        val authEnv = try {
            authManager.resolveLaunchEnv()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            emptyMap()
        }

        val config = AgyProcessConfigMapper.buildStreamConfig(
            settings = settings,
            isolation = isolation,
            workspaceRoot = workspaceRoot,
            authEnv = authEnv,
        ).copy(
            launchMode = AgyLaunchMode.ONE_SHOT,
            sandboxEnabled = true,
        )

        val args = try {
            config.toCliArgs(oneShotPrompt = prompt)
        } catch (t: Throwable) {
            return Result.failure(IllegalArgumentException("构造自动化命令失败：${t.message ?: t::class.java.simpleName}", t))
        }

        return try {
            processManager.runOneShot(config, args).fold(
                onSuccess = { stdout ->
                    Result.success(stdout.trim().ifEmpty { "自动化任务执行完成（无输出）。" })
                },
                onFailure = { err ->
                    val detail = err.message?.trim().orEmpty().ifEmpty { "执行失败（请检查网络、代理或登录状态）" }
                    Result.failure(IllegalStateException(detail, err))
                },
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val detail = t.message?.trim().orEmpty().ifEmpty { t::class.java.simpleName }
            Result.failure(IllegalStateException("自动化任务执行异常：$detail", t))
        }
    }

    /**
     * Builds the isolated PTY environment map for `libagy.so --remote-agent`, reusing the
     * sandbox `HOME`/`XDG_CONFIG_HOME`/`TMPDIR` (and persisted Google PKCE credentials) plus
     * any configured HTTP/HTTPS proxy.
     */
    fun buildCloudLinuxTerminalEnv(): Map<String, String> {
        val isolation = workspaceSandboxManager.isolationPaths()
        val proxy = settingsStore.load().httpProxy
        return buildRemoteAgentEnvMap(
            homeDir = isolation.homeDir,
            tmpDir = isolation.tmpDir,
            proxyUrl = proxy,
        )
    }

    /**
     * Runtime controller backing the collapsible floating engine orb, terminal drawer, and official
     * `libagy.so remote-control` daemon. Restarting the engine safely tears down and re-creates the
     * active `stream-json` session, and reuses the saved proxy configuration as env vars.
     */
    val engineRuntimeController: DefaultEngineRuntimeController by lazy {
        DefaultEngineRuntimeController(
            binaryLocator = binaryLocator,
            sandboxManager = workspaceSandboxManager,
            onRestartSession = {
                runCatching { processManager.terminate() }
            },
            proxyEnvProvider = {
                val proxy = settingsStore.load().httpProxy
                if (proxy.isBlank()) {
                    emptyMap()
                } else {
                    mapOf(
                        "HTTP_PROXY" to proxy,
                        "http_proxy" to proxy,
                        "HTTPS_PROXY" to proxy,
                        "https_proxy" to proxy,
                    )
                }
            },
        )
    }

    /**
     * Safely stops managed loopback MCP servers owned by this container so ports are never leaked.
     */
    fun release() {
        if (deviceMcpServerLazy.isInitialized()) {
            runCatching { deviceMcpServerLazy.value.stopMcpServer() }
        }
        if (automationWorkManagerSchedulerLazy.isInitialized()) {
            AutomationBackgroundExecutorRegistry.promptExecutor = null
            AutomationBackgroundExecutorRegistry.onRunCompleted = null
        }
    }
}
