package com.agymobile.contract

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * Locates the packaged `libagy.so` ARM64 Bionic binary inside `applicationInfo.nativeLibraryDir`.
 *
 * Packaging `agy-android` as `jniLibs/arm64-v8a/libagy.so` with `extractNativeLibs="true"` ensures
 * Android extracts the executable into a read-only directory where `execve` is permitted under
 * Android 10+ (API 29+) W^X restrictions.
 */
interface AgyBinaryLocator {
    fun resolveBinaryPath(): Result<String>
}

enum class AgyLaunchMode {
    /** Bidirectional NDJSON session: `agy --input-format stream-json --output-format stream-json`. */
    STREAM_JSON,

    /** Official interactive PKCE login: `agy acp --login`. */
    ACP_LOGIN,

    /** Official Agent Client Protocol stdio server: `agy acp --stdio` (reserved for interactive RPC). */
    ACP_SERVER,

    /** Single-turn headless invocation: `agy -p <prompt> --output-format json`. */
    ONE_SHOT,
}

enum class ReasoningEffort(val cliValue: String) {
    LOW("low"),
    MEDIUM("medium"),
    HIGH("high"),
    XHIGH("xhigh"),
    MAX("max"),
}

/**
 * Permission presets supported by `agy` settings.
 *
 * Phase 1 intentionally omits unrestricted bypass by default so high-risk tools remain gated.
 */
enum class AgyPermissionMode(val cliValue: String) {
    REQUEST_REVIEW("request-review"),
    STRICT("strict"),
    PROCEED_IN_SANDBOX("proceed-in-sandbox"),
}

data class AgyProcessConfig(
    val workspaceRoot: String,
    val extraDirs: List<String> = emptyList(),
    val homeDir: String,
    val tmpDir: String,
    val appDataDir: String = "antigravity-cli",
    val launchMode: AgyLaunchMode = AgyLaunchMode.STREAM_JSON,
    val model: String? = null,
    val effort: ReasoningEffort? = null,
    val agent: String? = null,
    val conversationId: String? = null,
    val continueLatest: Boolean = false,
    val permissionMode: AgyPermissionMode = AgyPermissionMode.REQUEST_REVIEW,
    val disableSlashCommands: Boolean = false,
    val disableTelemetry: Boolean = true,
    /** Runtime-only environment overrides (e.g., user-supplied GEMINI_API_KEY); never log values. */
    val envOverrides: Map<String, String> = emptyMap(),
    val settingsJsonInline: String? = null,
    /**
     * Optional 4-tier Harness permission mode (`plan` / `request-review` / `accept-edits` / `auto`).
     * When null, [toCliArgs] falls back to [permissionMode] for backward compatibility.
     */
    val harnessMode: HarnessPermissionMode? = null,
    /** When true and running in `AUTO` / `PROCEED_IN_SANDBOX`, emits `--sandbox` alongside `--mode auto`. */
    val sandboxEnabled: Boolean = true,
) {
    /**
     * Builds CLI arguments for launching `libagy.so` in the configured [launchMode].
     */
    fun toCliArgs(oneShotPrompt: String? = null): List<String> = buildList {
        when (launchMode) {
            AgyLaunchMode.STREAM_JSON -> {
                add("--input-format")
                add("stream-json")
                add("--output-format")
                add("stream-json")
            }

            AgyLaunchMode.ACP_LOGIN -> {
                add("acp")
                add("--login")
                add("--app_data_dir")
                add(appDataDir)
                if (disableTelemetry) add("--disable_telemetry")
                return@buildList
            }

            AgyLaunchMode.ACP_SERVER -> {
                add("acp")
                add("--stdio")
                add("--app_data_dir")
                add(appDataDir)
                if (disableTelemetry) add("--disable_telemetry")
            }

            AgyLaunchMode.ONE_SHOT -> {
                val prompt = requireNotNull(oneShotPrompt?.takeIf { it.isNotBlank() }) {
                    "oneShotPrompt must be provided when launchMode is ONE_SHOT"
                }
                add("-p")
                add(prompt)
                add("--output-format")
                add("json")
            }
        }

        extraDirs.forEach { dir ->
            add("--add-dir")
            add(dir)
        }
        val normalizedModel = model?.trim()?.takeIf { it.isNotEmpty() }
        normalizedModel?.let {
            add("--model")
            add(it)
        }
        val modelHasEffortSuffix = normalizedModel != null && ReasoningEffort.entries.any { suffix ->
            normalizedModel.endsWith("-${suffix.cliValue}", ignoreCase = true)
        }
        if (!modelHasEffortSuffix) {
            effort?.let {
                add("--effort")
                add(it.cliValue)
            }
        }
        agent?.takeIf { it.isNotBlank() }?.let {
            add("--agent")
            add(it)
        }
        if (conversationId != null && conversationId.isNotBlank()) {
            add("--conversation")
            add(conversationId)
        } else if (continueLatest) {
            add("--continue")
        }
        if (disableSlashCommands) {
            add("--disable-slash-commands")
        }
        val effectiveHarnessMode = harnessMode ?: when (permissionMode) {
            AgyPermissionMode.REQUEST_REVIEW -> HarnessPermissionMode.REQUEST_REVIEW
            AgyPermissionMode.STRICT -> HarnessPermissionMode.PLAN
            AgyPermissionMode.PROCEED_IN_SANDBOX -> HarnessPermissionMode.AUTO
        }
        when (effectiveHarnessMode) {
            HarnessPermissionMode.PLAN -> {
                add("--mode")
                add("plan")
            }
            HarnessPermissionMode.REQUEST_REVIEW -> {
                // Default CLI posture (`request-review`): omit `--mode`.
            }
            HarnessPermissionMode.ACCEPT_EDITS -> {
                add("--mode")
                add("accept-edits")
            }
            HarnessPermissionMode.AUTO -> {
                add("--mode")
                add("auto")
                if (sandboxEnabled) {
                    add("--sandbox")
                }
            }
        }
        settingsJsonInline?.takeIf { it.isNotBlank() }?.let {
            add("--settings")
            add(it)
        }
    }
}

sealed interface AgyProcessState {
    data object Idle : AgyProcessState
    data class Starting(val workspaceRoot: String) : AgyProcessState
    data class Running(
        val pid: Long?,
        val conversationId: String?,
        val startedAtEpochMs: Long,
    ) : AgyProcessState

    data object Stopping : AgyProcessState
    data class Exited(val exitCode: Int, val reason: String? = null) : AgyProcessState
    data class Failed(val message: String, val cause: Throwable? = null) : AgyProcessState
}

/**
 * Supervises the native `libagy.so` subprocess and exposes raw NDJSON line streams.
 */
interface AgyProcessManager {
    val state: StateFlow<AgyProcessState>
    val stdoutLines: Flow<String>
    val stderrLines: Flow<String>

    suspend fun startSession(config: AgyProcessConfig): Result<Unit>
    suspend fun writeStdinLine(ndjsonLine: String): Result<Unit>
    suspend fun closeStdinAndWait(timeoutMs: Long = 5_000L): Result<Int>
    suspend fun interruptTurn(): Result<Unit>
    suspend fun terminate(): Result<Unit>

    /** Executes a standalone short-lived CLI command (e.g., `agy models` or `agy -p /usage`). */
    suspend fun runOneShot(config: AgyProcessConfig, args: List<String>): Result<String>
}

sealed interface ForegroundServiceState {
    data object Stopped : ForegroundServiceState
    data object ActiveIdle : ForegroundServiceState
    data class StreamingTurn(val turnNumber: Int, val summary: String) : ForegroundServiceState
}

/**
 * Coordinates the Android `dataSync` ForegroundService that prevents OS process freezing
 * while an `agy` session is streaming.
 */
interface AgyForegroundServiceController {
    val serviceState: StateFlow<ForegroundServiceState>

    fun syncState(state: ForegroundServiceState)
    fun stopService()

    companion object {
        const val FOREGROUND_NOTIFICATION_ID: Int = 1001
        const val NOTIFICATION_CHANNEL_ID: String = "agy_agent_runtime"
    }
}
