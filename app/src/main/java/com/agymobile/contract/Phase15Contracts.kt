package com.agymobile.contract

/**
 * Phase 1.5 incremental contracts. This file is additive only: it must never modify the six
 * frozen Phase 1 contract files (`AgyProcessContract`, `AuthContract`, `McpExtensionContract`,
 * `PermissionGateContract`, `StreamJsonModels`, `WorkspaceSandboxContract`).
 *
 * It declares the desktop-aligned `agy` settings model, the multi-workspace permission registry,
 * and the `agy plugin` management bridge that the integration layer assembles behind the frozen
 * Phase 1 interfaces.
 */

/**
 * Desktop `agy` execution mode. Maps onto the mobile permission gate so that high-risk tool use
 * keeps a fail-closed posture regardless of which desktop preset is selected.
 */
enum class ExecutionMode(val cliValue: String) {
    REQUEST_REVIEW("request-review"),
    ACCEPT_EDITS("accept-edits"),
    PLAN("plan"),
}

/**
 * Per-workspace permission tier recorded by the workspace registry.
 *
 * - [SANDBOX_READ_ONLY]: files may be listed/read but writes and deletes are refused.
 * - [SANDBOX_STANDARD]: full sandboxed read/write with high-risk deletes still gated.
 * - [EXTERNAL_SAF_GRANTED]: user granted SAF access to an external directory; still validated
 *   through the same canonical/`toRealPath` containment checks.
 */
enum class WorkspacePermissionMode {
    SANDBOX_READ_ONLY,
    SANDBOX_STANDARD,
    EXTERNAL_SAF_GRANTED,
}

/**
 * Desktop-aligned `agy` settings persisted by [AgySettingsStore].
 */
data class AgyDesktopSettings(
    val selectedModel: String = DEFAULT_MODEL,
    val reasoningEffort: ReasoningEffort = DEFAULT_EFFORT,
    val executionMode: ExecutionMode = DEFAULT_EXECUTION_MODE,
    /** Corresponds to the desktop `--sandbox` flag. */
    val sandboxEnabled: Boolean = true,
    /** e.g. `http://127.0.0.1:7890`, or empty to disable. */
    val httpProxy: String = "",
    val activeWorkspaceId: String = DEFAULT_WORKSPACE_ID,
    val autoStartForegroundService: Boolean = true,
    /**
     * Standard 4-tier Harness permission preset (`plan` / `request-review` / `accept-edits` / `auto`).
     * Additive Phase 2-A field defaulting to [DEFAULT_HARNESS_MODE]; [executionMode] remains the
     * frozen 3-tier bridge for backward compatibility.
     */
    val harnessMode: HarnessPermissionMode = DEFAULT_HARNESS_MODE,
) {
    companion object {
        const val DEFAULT_MODEL: String = "gemini-4-neon-medium"
        const val DEFAULT_WORKSPACE_ID: String = "default"

        val DEFAULT_EFFORT: ReasoningEffort = ReasoningEffort.MEDIUM
        val DEFAULT_EXECUTION_MODE: ExecutionMode = ExecutionMode.REQUEST_REVIEW
        val DEFAULT_HARNESS_MODE: HarnessPermissionMode = HarnessPermissionMode.REQUEST_REVIEW

        /**
         * Common desktop `agy` model list used as the UI baseline before `libagy.so models`
         * dynamically refreshes the catalog.
         */
        val DESKTOP_MODELS: List<String> = listOf(
            "gemini-4-neon-medium",
            "gemini-4-hydrogen-high",
            "gemini-4-flash",
            "gemini-4-nano",
            "gemini-3-pro",
        )
    }
}

/**
 * A workspace entry enriched with its [WorkspacePermissionMode]. [WorkspaceProfile] remains frozen
 * in `WorkspaceSandboxContract`; [toProfile] is the bridge for the Phase 1 UI.
 */
data class WorkspaceRecord(
    val id: String,
    val displayName: String,
    val rootPath: String,
    val permissionMode: WorkspacePermissionMode,
    val createdAtEpochMs: Long,
    val lastOpenedAtEpochMs: Long,
) {
    fun toProfile(): WorkspaceProfile = WorkspaceProfile(
        id = id,
        displayName = displayName,
        rootPath = rootPath,
        createdAtEpochMs = createdAtEpochMs,
        lastOpenedAtEpochMs = lastOpenedAtEpochMs,
        isReadOnly = permissionMode == WorkspacePermissionMode.SANDBOX_READ_ONLY,
    )
}

/**
 * Persists non-secret `agy` settings. Android uses [com.agymobile.runtime.SharedPreferencesAgySettingsStore];
 * JVM unit tests use [com.agymobile.runtime.InMemoryAgySettingsStore].
 */
interface AgySettingsStore {
    /** Returns stored settings, applying defaults for any missing/unparseable field. */
    fun load(): AgyDesktopSettings
    fun save(settings: AgyDesktopSettings): Result<Unit>
}

/**
 * A plugin reported by `libagy.so plugin list --json`.
 */
data class AgyPluginInfo(
    val name: String,
    val version: String? = null,
    val description: String? = null,
    val enabled: Boolean = false,
    val installed: Boolean = true,
)

/**
 * Bridges the real `agy plugin` subcommands over [AgyProcessManager].
 */
interface AgyPluginManager {
    suspend fun listPlugins(): Result<List<AgyPluginInfo>>
    suspend fun enablePlugin(name: String): Result<Unit>
    suspend fun disablePlugin(name: String): Result<Unit>
    suspend fun installPlugin(target: String): Result<Unit>
    suspend fun uninstallPlugin(name: String): Result<Unit>
}
