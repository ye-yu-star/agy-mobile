package com.agymobile.contract

import kotlinx.coroutines.flow.StateFlow

data class WorkspaceProfile(
    val id: String,
    val displayName: String,
    val rootPath: String,
    val createdAtEpochMs: Long,
    val lastOpenedAtEpochMs: Long,
    val isReadOnly: Boolean = false,
)

/**
 * Isolated app-private directories injected into the native `libagy.so` process environment.
 */
data class IsolationPaths(
    val homeDir: String,
    val tmpDir: String,
    val geminiDir: String,
    val appDataDir: String,
    val logsDir: String,
)

enum class PathViolationReason {
    OUTSIDE_WORKSPACE_ROOT,
    PATH_TRAVERSAL_DETECTED,
    SYMLINK_ESCAPE,
    RESTRICTED_APP_PRIVATE_DIR,
    INVALID_PATH,
}

sealed interface PathValidationResult {
    data class Allowed(
        val canonicalPath: String,
        val relativePath: String,
    ) : PathValidationResult

    data class Denied(
        val requestedPath: String,
        val reason: PathViolationReason,
    ) : PathValidationResult
}

/**
 * Enforces root-directory isolation and path traversal prevention for local agent workspaces.
 */
interface WorkspaceSandbox {
    val activeWorkspace: StateFlow<WorkspaceProfile?>
    val workspaces: StateFlow<List<WorkspaceProfile>>

    fun isolationPaths(): IsolationPaths

    suspend fun createOrSelectWorkspace(displayName: String, rootPath: String): Result<WorkspaceProfile>

    /**
     * Resolves [candidatePath] canonically and verifies containment inside [workspaceRoot],
     * rejecting `..` escapes, symlinks pointing outside root, and app-private credential dirs.
     */
    fun validatePath(candidatePath: String, workspaceRoot: String): PathValidationResult

    fun validateCommandCwd(candidateCwd: String, workspaceRoot: String): PathValidationResult

    /**
     * Builds the isolated environment (`HOME`, `TMPDIR`, `XDG_CONFIG_HOME`, `XDG_CACHE_HOME`)
     * for launching `libagy.so` without touching shared device storage.
     */
    fun buildIsolatedEnvironment(baseEnv: Map<String, String> = emptyMap()): Map<String, String>
}
