package com.agymobile.runtime

import com.agymobile.contract.AgyDesktopSettings
import com.agymobile.contract.AgyLaunchMode
import com.agymobile.contract.AgyPermissionMode
import com.agymobile.contract.AgyProcessConfig
import com.agymobile.contract.ExecutionMode
import com.agymobile.contract.HarnessPermissionMode
import com.agymobile.contract.IsolationPaths

/**
 * Maps the desktop-aligned [AgyDesktopSettings] onto an [AgyProcessConfig] consumed by
 * [com.agymobile.runtime.DefaultAgyProcessManager], so settings changes flow into CLI arguments
 * (`--model`, `--effort`) and the isolated environment (`HTTP_PROXY` / `HTTPS_PROXY`).
 *
 * Sandbox isolation is always enforced: `sandboxEnabled = false` is recorded but never weakens
 * `HOME`/`TMPDIR`/XDG containment, matching Phase 1's fail-closed posture (no unrestricted bypass).
 */
object AgyProcessConfigMapper {

    /**
     * Maps [ExecutionMode] to the closest Phase 1 [AgyPermissionMode]. `PLAN` runs read-only
     * (`STRICT`, no execution), `ACCEPT_EDITS` allows sandboxed edits, `REQUEST_REVIEW` prompts.
     */
    fun toPermissionMode(executionMode: ExecutionMode): AgyPermissionMode = when (executionMode) {
        ExecutionMode.REQUEST_REVIEW -> AgyPermissionMode.REQUEST_REVIEW
        ExecutionMode.ACCEPT_EDITS -> AgyPermissionMode.PROCEED_IN_SANDBOX
        ExecutionMode.PLAN -> AgyPermissionMode.STRICT
    }

    /**
     * Maps [ExecutionMode] to the standard 4-tier [HarnessPermissionMode].
     */
    fun toHarnessMode(executionMode: ExecutionMode): HarnessPermissionMode =
        HarnessPermissionMode.fromExecutionMode(executionMode)

    /**
     * Maps legacy [AgyPermissionMode] to the standard 4-tier [HarnessPermissionMode].
     */
    fun toHarnessMode(permissionMode: AgyPermissionMode): HarnessPermissionMode =
        HarnessPermissionMode.fromLegacy(permissionMode)

    /**
     * Builds the proxy passthrough environment for [AgyProcessConfig.envOverrides].
     * An empty/blank [AgyDesktopSettings.httpProxy] yields an empty map.
     */
    fun buildProxyEnv(settings: AgyDesktopSettings): Map<String, String> {
        val proxy = settings.httpProxy.trim()
        if (proxy.isEmpty()) return emptyMap()
        return mapOf(
            "HTTP_PROXY" to proxy,
            "HTTPS_PROXY" to proxy,
        )
    }

    /**
     * Combines settings, isolation paths, and already-resolved auth environment into a full
     * [AgyProcessConfig] for `STREAM_JSON` sessions. [extraDirOverrides] carries additional
     * `--add-dir` entries (e.g. SAF-granted directories) and may be empty.
     */
    fun buildStreamConfig(
        settings: AgyDesktopSettings,
        isolation: IsolationPaths,
        workspaceRoot: String,
        authEnv: Map<String, String> = emptyMap(),
        extraDirs: List<String> = emptyList(),
        conversationId: String? = null,
        harnessModeOverride: HarnessPermissionMode? = null,
    ): AgyProcessConfig = AgyProcessConfig(
        workspaceRoot = workspaceRoot,
        extraDirs = extraDirs,
        homeDir = isolation.homeDir,
        tmpDir = isolation.tmpDir,
        appDataDir = isolation.appDataDir,
        launchMode = AgyLaunchMode.STREAM_JSON,
        model = settings.selectedModel.takeIf { it.isNotBlank() },
        effort = settings.reasoningEffort,
        conversationId = conversationId,
        permissionMode = toPermissionMode(settings.executionMode),
        disableSlashCommands = false,
        disableTelemetry = true,
        envOverrides = authEnv + buildProxyEnv(settings),
        harnessMode = harnessModeOverride ?: settings.harnessMode,
        sandboxEnabled = settings.sandboxEnabled,
    )
}
