package com.agymobile

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import com.agymobile.di.AppContainer
import com.agymobile.mcp.device.ShizukuDeviceBridge
import com.agymobile.ui.AgyMobileAppRoot
import com.agymobile.ui.theme.AgyMobileTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Launchable Compose entry point wiring the real `runtime` + `engine` implementations assembled by
 * [AppContainer] into the full conversation, gate, workspace, and settings UI.
 *
 * Phase 1.5 integration:
 * - Enables edge-to-edge (`WindowCompat.setDecorFitsSystemWindows(window, false)`) together with the
 *   `adjustResize` soft-input mode so `imePadding()` rides the IME without double bottom insets.
 * - Registers an `ACTION_OPEN_DOCUMENT_TREE` SAF picker and persists the granted URI permission for
 *   external-directory workspace access.
 * - Feeds the real [com.agymobile.runtime.SharedPreferencesAgySettingsStore],
 *   [com.agymobile.runtime.DefaultAgyPluginManager], and the built-in default workspace through to the
 *   ViewModel so settings and plugin actions persist and reach the next `libagy.so` launch.
 */
class MainActivity : AppCompatActivity() {

    private val appContainerLazy = lazy { AppContainer(applicationContext) }
    private val appContainer: AppContainer get() = appContainerLazy.value
    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val requestNotificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _: Boolean ->
            // Best-effort only: the foreground service degrades gracefully (no visible
            // notification) when the user declines POST_NOTIFICATIONS on Android 13+.
        }

    private val openExternalDirectory =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
            onExternalDirectorySelected(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Critical for edge-to-edge + IME: let Compose consume system bar insets so imePadding()
        // lifts the composer exactly by the keyboard height with no double bottom padding.
        WindowCompat.setDecorFitsSystemWindows(window, false)

        maybeRequestNotificationPermission()

        val container = appContainer
        activateDefaultWorkspace(container)

        setContent {
            AgyMobileTheme {
                AgyMobileAppRoot(
                    processManager = container.processManager,
                    authManager = container.authManager,
                    workspaceSandbox = container.workspaceSandbox,
                    permissionGate = container.permissionGate,
                    sshMcp = container.sshMcp,
                    deviceMcp = container.deviceMcp,
                    binaryLocator = container.binaryLocator,
                    foregroundServiceController = container.foregroundServiceController,
                    settingsStore = container.settingsStore,
                    pluginManager = container.pluginManager,
                    conversationStore = container.conversationStore,
                    marketService = container.marketService,
                    workspaceSandboxManager = container.workspaceSandboxManager,
                    sshProfileRepository = container.sshProfileRepository,
                    sshCommandBridge = container.sshCommandBridge,
                    projectRepository = container.projectRepository,
                    engineRuntimeController = container.engineRuntimeController,
                    browserTabRepository = container.browserTabRepository,
                    automationEngine = container.automationEngine,
                    customizationAssetRepository = container.customizationAssetRepository,
                    sidecarHostGuard = container.sidecarHostGuard,
                    officialPluginManifestValidator = container.officialPluginManifestValidator,
                    deviceControlController = container.deviceControlController,
                    workspaceFileInspector = container.workspaceFileInspector,
                    attachmentStager = container.attachmentStager,
                    automationWorkManagerScheduler = container.automationWorkManagerScheduler,
                    mcpAutoRegistrar = container.mcpAutoRegistrar,
                    secondaryApiProfileStore = container.secondaryApiProfileStore,
                    secondaryApiEngine = container.secondaryApiEngine,
                    accountQuotaRepository = container.accountQuotaRepository,
                    tokenAnalyticsRepository = container.tokenAnalyticsRepository,
                    onOpenAccessibilitySettings = { openAccessibilitySettings() },
                    onOpenNotificationListenerSettings = { openNotificationListenerSettings() },
                    onOpenShizukuGuide = { openShizukuGuide() },
                    cloudLinuxBinaryPath = container.binaryLocator.resolveBinaryPath().getOrNull(),
                    cloudLinuxWorkspacePath = container.workspaceSandbox.activeWorkspace.value?.rootPath
                        ?: container.defaultWorkspaceRootPath,
                    cloudLinuxEnvMap = container.buildCloudLinuxTerminalEnv(),
                    onLaunchAuthUrl = { url -> openAuthUrlInBrowser(url) },
                    onRequestExternalDirectory = { openExternalDirectory.launch(null) },
                )
            }
        }
    }

    override fun onDestroy() {
        if (!isChangingConfigurations && appContainerLazy.isInitialized()) {
            appContainer.release()
        }
        super.onDestroy()
    }

    /**
     * Selects (or first registers) the materialized built-in `default` workspace so the app opens
     * directly into an initialized workspace instead of an empty / uninitialized root.
     */
    private fun activateDefaultWorkspace(container: AppContainer) {
        activityScope.launch {
            runCatching {
                container.workspaceSandbox.createOrSelectWorkspace(
                    displayName = container.defaultWorkspaceDisplayName,
                    rootPath = container.defaultWorkspaceRootPath,
                )
            }
        }
    }

    /**
     * Persists the SAF tree permission for a user-granted external directory and registers it as a
     * workspace with the `EXTERNAL_SAF_GRANTED` tier (path containment is still enforced by the
     * sandbox layer).
     */
    private fun onExternalDirectorySelected(uri: Uri?) {
        if (uri == null) return
        val container = appContainer
        runCatching {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        // Register the grant through the sandbox (records metadata + active workspace); path
        // validation still runs through the same canonical/`toRealPath` containment checks.
        activityScope.launch {
            runCatching {
                val sandbox = container.workspaceSandbox as? com.agymobile.runtime.WorkspaceSandboxManager
                if (sandbox != null) {
                    sandbox.createOrSelectWorkspace(
                        displayName = uri.lastPathSegment?.takeIf { it.isNotBlank() } ?: "外部目录",
                        rootPath = uri.toString(),
                    )
                }
            }
        }
    }

    private fun maybeRequestNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            requestNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun openAuthUrlInBrowser(url: String) {
        val uri = runCatching { Uri.parse(url.trim()) }.getOrNull() ?: return
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
        }
        runCatching { startActivity(intent) }
    }

    private fun openAccessibilitySettings() {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { startActivity(intent) }
    }

    private fun openNotificationListenerSettings() {
        val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { startActivity(intent) }
    }

    private fun openShizukuGuide() {
        val launchIntent = runCatching {
            packageManager.getLaunchIntentForPackage(ShizukuDeviceBridge.SHIZUKU_MANAGER_PACKAGE)
        }.getOrNull()
        if (launchIntent != null) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { startActivity(launchIntent) }.isSuccess) {
                return
            }
        }
        val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse(SHIZUKU_GUIDE_URL)).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { startActivity(webIntent) }
    }

    companion object {
        private const val SHIZUKU_GUIDE_URL = "https://shizuku.rikka.app"
    }
}
