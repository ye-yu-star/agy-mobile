package com.agymobile.runtime

import android.content.Context
import android.content.SharedPreferences
import com.agymobile.contract.AgyDesktopSettings
import com.agymobile.contract.AgySettingsStore
import com.agymobile.contract.ExecutionMode
import com.agymobile.contract.HarnessPermissionMode
import com.agymobile.contract.ReasoningEffort

/**
 * Loads a non-secret [AgyDesktopSettings] from a typed flat key-value store so Android
 * `SharedPreferences` and the JVM [InMemoryAgySettingsStore] share one defensive parsing path.
 */
object AgySettingsCodec {

    /**
     * Defensive reader: never throws on corrupt/unknown persisted values; unknown enum names or
     * malformed entries fall back to [AgyDesktopSettings] defaults.
     */
    fun decode(
        selectedModel: String?,
        reasoningEffort: String?,
        executionMode: String?,
        sandboxEnabled: Boolean?,
        httpProxy: String?,
        activeWorkspaceId: String?,
        autoStartForegroundService: Boolean?,
        harnessMode: String? = null,
    ): AgyDesktopSettings {
        val model = selectedModel?.trim().orEmpty().ifEmpty { AgyDesktopSettings.DEFAULT_MODEL }
        val effort = reasoningEffort?.let { raw ->
            ReasoningEffort.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) || it.cliValue.equals(raw, ignoreCase = true) }
        } ?: AgyDesktopSettings.DEFAULT_EFFORT

        val mode = executionMode?.let { raw ->
            ExecutionMode.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) || it.cliValue.equals(raw, ignoreCase = true) }
        } ?: AgyDesktopSettings.DEFAULT_EXECUTION_MODE

        val resolvedHarnessMode = harnessMode?.let { HarnessPermissionMode.fromCliValue(it) }
            ?: com.agymobile.runtime.AgyProcessConfigMapper.toHarnessMode(mode)

        val proxy = httpProxy?.trim().orEmpty()
        val workspaceId = activeWorkspaceId?.trim().orEmpty().ifEmpty { AgyDesktopSettings.DEFAULT_WORKSPACE_ID }

        return AgyDesktopSettings(
            selectedModel = model,
            reasoningEffort = effort,
            executionMode = mode,
            sandboxEnabled = sandboxEnabled ?: true,
            httpProxy = proxy,
            activeWorkspaceId = workspaceId,
            autoStartForegroundService = autoStartForegroundService ?: true,
            harnessMode = resolvedHarnessMode,
        )
    }
}

/**
 * `SharedPreferences`-backed [AgySettingsStore]. Non-secret settings only; `GEMINI_API_KEY` and
 * OAuth artifacts stay in the separate [CredentialStore] / official `$HOME/.gemini` directory.
 */
class SharedPreferencesAgySettingsStore(
    context: Context,
    private val prefsName: String = DEFAULT_PREFS_NAME,
) : AgySettingsStore {

    private val appContext: Context = context.applicationContext ?: context
    private val prefs: SharedPreferences by lazy {
        appContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
    }

    override fun load(): AgyDesktopSettings = AgySettingsCodec.decode(
        selectedModel = prefs.getString(KEY_SELECTED_MODEL, null),
        reasoningEffort = prefs.getString(KEY_REASONING_EFFORT, null),
        executionMode = prefs.getString(KEY_EXECUTION_MODE, null),
        sandboxEnabled = if (prefs.contains(KEY_SANDBOX_ENABLED)) prefs.getBoolean(KEY_SANDBOX_ENABLED, true) else null,
        httpProxy = prefs.getString(KEY_HTTP_PROXY, null),
        activeWorkspaceId = prefs.getString(KEY_ACTIVE_WORKSPACE_ID, null),
        autoStartForegroundService = if (prefs.contains(KEY_AUTO_START_FOREGROUND_SERVICE)) {
            prefs.getBoolean(KEY_AUTO_START_FOREGROUND_SERVICE, true)
        } else {
            null
        },
        harnessMode = prefs.getString(KEY_HARNESS_MODE, null),
    )

    override fun save(settings: AgyDesktopSettings): Result<Unit> = runCatching {
        val committed = prefs.edit()
            .putString(KEY_SELECTED_MODEL, settings.selectedModel)
            .putString(KEY_REASONING_EFFORT, settings.reasoningEffort.name)
            .putString(KEY_EXECUTION_MODE, settings.executionMode.name)
            .putBoolean(KEY_SANDBOX_ENABLED, settings.sandboxEnabled)
            .putString(KEY_HTTP_PROXY, settings.httpProxy)
            .putString(KEY_ACTIVE_WORKSPACE_ID, settings.activeWorkspaceId)
            .putBoolean(KEY_AUTO_START_FOREGROUND_SERVICE, settings.autoStartForegroundService)
            .putString(KEY_HARNESS_MODE, settings.harnessMode.cliValue)
            .commit()
        check(committed) { "Failed to commit agy settings to SharedPreferences." }
    }

    companion object {
        const val DEFAULT_PREFS_NAME: String = "agy_mobile_settings"

        private const val KEY_SELECTED_MODEL: String = "selected_model"
        private const val KEY_REASONING_EFFORT: String = "reasoning_effort"
        private const val KEY_EXECUTION_MODE: String = "execution_mode"
        private const val KEY_SANDBOX_ENABLED: String = "sandbox_enabled"
        private const val KEY_HTTP_PROXY: String = "http_proxy"
        private const val KEY_ACTIVE_WORKSPACE_ID: String = "active_workspace_id"
        private const val KEY_AUTO_START_FOREGROUND_SERVICE: String = "auto_start_foreground_service"
        private const val KEY_HARNESS_MODE: String = "harness_mode"
    }
}

/**
 * Thread-safe in-memory [AgySettingsStore] for deterministic JVM unit tests.
 */
class InMemoryAgySettingsStore(initial: AgyDesktopSettings = AgyDesktopSettings()) : AgySettingsStore {
    private var current: AgyDesktopSettings = initial

    override fun load(): AgyDesktopSettings = current

    override fun save(settings: AgyDesktopSettings): Result<Unit> {
        current = settings
        return Result.success(Unit)
    }
}
