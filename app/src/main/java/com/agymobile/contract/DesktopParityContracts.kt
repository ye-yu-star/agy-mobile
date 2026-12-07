package com.agymobile.contract

import kotlinx.coroutines.flow.StateFlow

/**
 * M1–M3 Desktop Parity incremental contracts for Antigravity 2.0 feature alignment.
 *
 * Strictly additive: must never modify the six frozen Phase 1 contract files
 * (`AgyProcessContract`, `AuthContract`, `McpExtensionContract`, `PermissionGateContract`,
 * `StreamJsonModels`, `WorkspaceSandboxContract`).
 */

/**
 * Target execution environment selected for a conversation or project.
 *
 * - [LOCAL_SANDBOX]: On-device isolated workspace managed by `WorkspaceSandbox`.
 * - [CLOUD_REMOTE_AGENT]: Official zero-config Google Cloud Linux via `https://antigravity.google.com`
 *   and `libagy.so remote-control` (note: `--remote-agent` does not support `--print` / `stream-json`).
 * - [CUSTOM_SSH]: Advanced opt-in user-managed SSH Linux host via `AndroidSshMcpContract`.
 */
enum class ExecutionEnvironment {
    LOCAL_SANDBOX,
    CLOUD_REMOTE_AGENT,
    CUSTOM_SSH;

    companion object {
        fun fromStoredValue(raw: String?): ExecutionEnvironment {
            val normalized = raw?.trim()?.uppercase() ?: return LOCAL_SANDBOX
            return entries.firstOrNull { it.name == normalized } ?: LOCAL_SANDBOX
        }
    }
}

/**
 * Lifecycle state exposed to the collapsible floating engine orb and terminal drawer.
 */
enum class EngineRuntimeStatus {
    STOPPED,
    STARTING,
    READY,
    BUSY,
    ERROR,
}

/**
 * Auxiliary split-pane content types aligned with desktop Antigravity 2.0 (M1–M3).
 */
enum class AuxiliaryPaneType {
    NONE,
    BROWSER,
    TERMINAL,
    FILES_CHANGED,
    ARTIFACTS,
    SIDECAR,
}

/**
 * Six standard per-conversation actions exposed in the sidebar conversation menu.
 */
enum class ConversationMenuAction {
    RENAME,
    PIN_TOGGLE,
    ARCHIVE_TOGGLE,
    SPLIT_PANE,
    DUPLICATE,
    EXTENSIONS,
}

/**
 * Strict two-tier settings separation:
 * - [ANTIGRAVITY_MAIN]: Main Antigravity preferences opened from the sidebar.
 * - [ENGINE_ADVANCED]: App & engine runtime controls opened from the floating engine orb.
 */
enum class SettingsScope {
    ANTIGRAVITY_MAIN,
    ENGINE_ADVANCED,
}

/**
 * A project grouping in the sidebar, mapped either to a local sandbox workspace or
 * the official cloud Linux remote agent portal.
 */
data class ProjectRecord(
    val id: String,
    val name: String,
    val workspacePath: String,
    val isCloudRemote: Boolean = false,
    val isCollapsed: Boolean = false,
    val createdAtMs: Long = 0L,
)

/**
 * Current status of the `libagy.so remote-control` daemon bridging this device to
 * `https://antigravity.google.com`.
 */
data class RemoteControlState(
    val isRunning: Boolean = false,
    val instanceName: String = "",
    val statusText: String = "未启动",
    val connectUrl: String? = null,
)

/**
 * Single terminal output line in the engine terminal ring buffer.
 * Each line carries a unique [id] (UUID) to guarantee stable Compose LazyColumn keys.
 */
data class EngineTerminalLine(
    val id: String,
    val timestampMs: Long,
    val text: String,
    val isError: Boolean = false,
)

/**
 * Repository persisting sidebar project groupings (local sandboxes and cloud remote entries).
 */
interface ProjectRepository {
    fun loadProjects(): List<ProjectRecord>
    fun createProject(name: String, workspacePath: String, isCloudRemote: Boolean = false): ProjectRecord
    fun deleteProject(id: String): Boolean
    fun toggleCollapsed(id: String): ProjectRecord?
    fun renameProject(id: String, newName: String): ProjectRecord?
}

/**
 * Runtime controller backing the floating engine orb, interactive terminal pane,
 * and `libagy.so remote-control` daemon lifecycle.
 */
interface EngineRuntimeController {
    val statusFlow: StateFlow<EngineRuntimeStatus>
    val terminalLinesFlow: StateFlow<List<EngineTerminalLine>>
    val remoteControlFlow: StateFlow<RemoteControlState>

    suspend fun restartEngine(): Result<String>
    suspend fun runTerminalCommand(command: String): Result<String>
    suspend fun startRemoteControl(deviceName: String): Result<RemoteControlState>
    suspend fun stopRemoteControl(): Result<RemoteControlState>
    suspend fun refreshRemoteControlStatus(): RemoteControlState
    fun appendLog(line: String, isError: Boolean = false)
    fun clearTerminalLogs()
}

/**
 * Canonical desktop-parity constants shared across runtime, persistence, and UI layers.
 */
object DesktopParityDefaults {
    const val DEFAULT_PROJECT_ID: String = "default"
    const val DEFAULT_PROJECT_NAME: String = "默认工作区"
    const val CLOUD_REMOTE_PROJECT_ID: String = "cloud-remote-default"
    const val CLOUD_REMOTE_PROJECT_NAME: String = "云端 Linux (Remote Agent)"
    const val OFFICIAL_REMOTE_AGENT_URL: String = "https://antigravity.google.com"
}
