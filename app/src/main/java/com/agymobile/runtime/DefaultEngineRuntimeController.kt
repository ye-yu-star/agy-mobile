package com.agymobile.runtime

import com.agymobile.contract.AgyBinaryLocator
import com.agymobile.contract.DesktopParityDefaults
import com.agymobile.contract.EngineRuntimeController
import com.agymobile.contract.EngineRuntimeStatus
import com.agymobile.contract.EngineTerminalLine
import com.agymobile.contract.PathValidationResult
import com.agymobile.contract.RemoteControlState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Captured output from a single short-lived engine or sandbox terminal command.
 */
data class EngineCommandResult(
    val exitCode: Int,
    val stdout: String = "",
    val stderr: String = "",
)

/**
 * Replaceable subprocess runner used by [DefaultEngineRuntimeController] so JVM unit tests
 * can mock CLI execution deterministically without spawning real host processes.
 */
fun interface EngineCommandExecutor {
    suspend fun execute(
        command: List<String>,
        workingDirectory: File,
        environment: Map<String, String>,
        timeoutMs: Long,
    ): Result<EngineCommandResult>
}

/**
 * Default [ProcessBuilder]-backed command executor with concurrent stdout/stderr draining
 * and strict timeout teardown.
 */
object DefaultEngineCommandExecutor : EngineCommandExecutor {
    override suspend fun execute(
        command: List<String>,
        workingDirectory: File,
        environment: Map<String, String>,
        timeoutMs: Long,
    ): Result<EngineCommandResult> {
        var process: Process? = null
        return try {
            val builder = ProcessBuilder(command)
            builder.directory(workingDirectory)
            val env = builder.environment()
            env.clear()
            env.putAll(environment)

            process = builder.start()
            val activeProcess = process
            closeQuietly(activeProcess.outputStream)

            coroutineScope {
                val stdoutDeferred = async { readAllText(activeProcess.inputStream) }
                val stderrDeferred = async { readAllText(activeProcess.errorStream) }

                val finished = runInterruptible {
                    activeProcess.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
                }
                if (!finished) {
                    activeProcess.destroyForcibly()
                    activeProcess.waitFor(FORCE_KILL_WAIT_MS, TimeUnit.MILLISECONDS)
                    closeQuietly(activeProcess.inputStream)
                    closeQuietly(activeProcess.errorStream)
                    return@coroutineScope Result.failure(
                        EngineCommandException("命令执行超时（>${timeoutMs}ms）并已终止。"),
                    )
                }

                val exitCode = activeProcess.exitValue()
                val stdout = stdoutDeferred.await()
                val stderr = stderrDeferred.await()
                Result.success(EngineCommandResult(exitCode = exitCode, stdout = stdout, stderr = stderr))
            }
        } catch (t: Throwable) {
            process?.destroyForcibly()
            if (t is CancellationException) throw t
            Result.failure(t)
        } finally {
            process?.let { proc ->
                if (proc.isAlive) proc.destroyForcibly()
                closeQuietly(proc.outputStream)
                closeQuietly(proc.inputStream)
                closeQuietly(proc.errorStream)
            }
        }
    }

    private fun readAllText(stream: InputStream): String =
        BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { it.readText() }

    private fun closeQuietly(closeable: Closeable?) {
        try {
            closeable?.close()
        } catch (_: IOException) {
            // Ignore cleanup IO errors.
        }
    }

    private const val FORCE_KILL_WAIT_MS: Long = 2_000L
}

class EngineCommandException(
    message: String,
    val exitCode: Int? = null,
    cause: Throwable? = null,
) : IllegalStateException(message, cause)

/**
 * Runtime controller backing the collapsible floating engine orb, sandboxed interactive
 * terminal drawer, and official `libagy.so remote-control` daemon management.
 */
class DefaultEngineRuntimeController(
    private val binaryLocator: AgyBinaryLocator,
    private val sandboxManager: WorkspaceSandboxManager,
    private val onRestartSession: (suspend () -> Unit)? = null,
    private val commandExecutor: EngineCommandExecutor = DefaultEngineCommandExecutor,
    private val proxyEnvProvider: () -> Map<String, String> = { emptyMap() },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
    private val commandTimeoutMs: Long = DEFAULT_COMMAND_TIMEOUT_MS,
    private val maxTerminalLines: Int = DEFAULT_MAX_TERMINAL_LINES,
) : EngineRuntimeController {

    private val lifecycleMutex = Mutex()

    private val _statusFlow = MutableStateFlow(EngineRuntimeStatus.STOPPED)
    override val statusFlow: StateFlow<EngineRuntimeStatus> = _statusFlow.asStateFlow()

    private val _terminalLinesFlow = MutableStateFlow<List<EngineTerminalLine>>(emptyList())
    override val terminalLinesFlow: StateFlow<List<EngineTerminalLine>> = _terminalLinesFlow.asStateFlow()

    private val _remoteControlFlow = MutableStateFlow(RemoteControlState())
    override val remoteControlFlow: StateFlow<RemoteControlState> = _remoteControlFlow.asStateFlow()

    override suspend fun restartEngine(): Result<String> = lifecycleMutex.withLock {
        _statusFlow.value = EngineRuntimeStatus.STARTING
        appendLog("[engine] 正在重启 Antigravity 引擎...")

        try {
            onRestartSession?.invoke()
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            _statusFlow.value = EngineRuntimeStatus.ERROR
            val detail = t.message ?: "会话重启回调失败"
            appendLog("[engine] 重启会话失败: $detail", isError = true)
            return Result.failure(t)
        }

        val binaryPath = binaryLocator.resolveBinaryPath().getOrElse { error ->
            _statusFlow.value = EngineRuntimeStatus.ERROR
            val detail = error.message ?: "无法定位可执行的 libagy.so"
            appendLog("[engine] 引擎校验失败: $detail", isError = true)
            return Result.failure(error)
        }

        if (binaryPath.isBlank()) {
            val error = AgyBinaryException("Resolved libagy.so path must not be blank.")
            _statusFlow.value = EngineRuntimeStatus.ERROR
            appendLog("[engine] 引擎校验失败: ${error.message}", isError = true)
            return Result.failure(error)
        }

        _statusFlow.value = EngineRuntimeStatus.READY
        val readyMessage = "引擎已就绪: $binaryPath"
        appendLog("[engine] $readyMessage")
        Result.success(readyMessage)
    }

    override suspend fun runTerminalCommand(command: String): Result<String> {
        val trimmed = command.trim()
        if (trimmed.isEmpty()) {
            val error = IllegalArgumentException("终端命令不能为空。")
            appendLog("[terminal] ${error.message}", isError = true)
            return Result.failure(error)
        }

        if (containsUnsafeShellSyntax(trimmed)) {
            val error = SecurityException("已拦截越界或 Shell 拼接/重定向语法，请仅输入单条受控命令。")
            appendLog("[terminal] ${error.message}", isError = true)
            return Result.failure(error)
        }

        val tokens = tokenizeCommand(trimmed).getOrElse { error ->
            appendLog("[terminal] 命令解析失败: ${error.message}", isError = true)
            return Result.failure(error)
        }
        if (tokens.isEmpty()) {
            val error = IllegalArgumentException("终端命令不能为空。")
            appendLog("[terminal] ${error.message}", isError = true)
            return Result.failure(error)
        }

        if (isUnsupportedRemoteAgentPrintInvocation(tokens)) {
            val hint = "官方 libagy.so --remote-agent 暂不支持 --print / stream-json 非交互模式，" +
                "请改用交互模式运行，或直接打开官方云端 Linux：${DesktopParityDefaults.OFFICIAL_REMOTE_AGENT_URL}"
            appendLog("[remote-agent] $hint", isError = true)
            return Result.failure(UnsupportedOperationException(hint))
        }

        val workingDir = resolveWorkingDirectory().getOrElse { error ->
            appendLog("[terminal] 无法准备工作区目录: ${error.message}", isError = true)
            return Result.failure(error)
        }

        val resolvedArgv = buildSafeCommandArgv(tokens, workingDir).getOrElse { error ->
            appendLog("[terminal] ${error.message}", isError = true)
            return Result.failure(error)
        }

        val previousStatus = _statusFlow.value
        _statusFlow.value = EngineRuntimeStatus.BUSY
        appendLog("$ $trimmed")

        val env = buildCommandEnvironment()
        val execResult = try {
            withContext(ioDispatcher) {
                commandExecutor.execute(
                    command = resolvedArgv,
                    workingDirectory = workingDir,
                    environment = env,
                    timeoutMs = commandTimeoutMs,
                )
            }
        } catch (t: Throwable) {
            if (t is CancellationException) {
                _statusFlow.value = restoreStatusAfterBusy(previousStatus)
                throw t
            }
            Result.failure(t)
        }

        return execResult.fold(
            onSuccess = { output ->
                appendMultilineOutput(output.stdout, isError = false)
                appendMultilineOutput(output.stderr, isError = true)
                _statusFlow.value = restoreStatusAfterBusy(previousStatus)

                val combined = buildCombinedOutput(output.stdout, output.stderr)
                if (output.exitCode == 0) {
                    Result.success(combined)
                } else {
                    appendLog("[terminal] 命令退出码: ${output.exitCode}", isError = true)
                    Result.failure(
                        EngineCommandException(
                            message = combined.ifBlank { "命令执行失败（exitCode=${output.exitCode}）" },
                            exitCode = output.exitCode,
                        ),
                    )
                }
            },
            onFailure = { error ->
                _statusFlow.value = restoreStatusAfterBusy(previousStatus)
                appendLog("[terminal] 执行异常: ${error.message ?: error::class.java.simpleName}", isError = true)
                Result.failure(error)
            },
        )
    }

    override suspend fun startRemoteControl(deviceName: String): Result<RemoteControlState> {
        val safeName = sanitizeDeviceName(deviceName)
        val binaryPath = binaryLocator.resolveBinaryPath().getOrElse { error ->
            val failedState = RemoteControlState(
                isRunning = false,
                instanceName = safeName,
                statusText = "引擎未就绪",
                connectUrl = null,
            )
            _remoteControlFlow.value = failedState
            appendLog("[remote-control] 启动失败: ${error.message}", isError = true)
            return Result.failure(error)
        }

        val workingDir = resolveWorkingDirectory().getOrElse { error ->
            appendLog("[remote-control] 工作区不可用: ${error.message}", isError = true)
            return Result.failure(error)
        }

        val argv = listOf(binaryPath, "remote-control", "start", "--name", safeName)
        appendLog("$ agy remote-control start --name $safeName")

        val execResult = withContext(ioDispatcher) {
            commandExecutor.execute(
                command = argv,
                workingDirectory = workingDir,
                environment = buildCommandEnvironment(),
                timeoutMs = commandTimeoutMs,
            )
        }

        return execResult.fold(
            onSuccess = { output ->
                appendMultilineOutput(output.stdout, isError = false)
                appendMultilineOutput(output.stderr, isError = true)

                val combined = buildCombinedOutput(output.stdout, output.stderr)
                if (output.exitCode == 0) {
                    val extractedUrl = extractRemoteControlUrl(combined)
                    val runningState = RemoteControlState(
                        isRunning = true,
                        instanceName = safeName,
                        statusText = "运行中 ($safeName)",
                        connectUrl = extractedUrl ?: DesktopParityDefaults.OFFICIAL_REMOTE_AGENT_URL,
                    )
                    _remoteControlFlow.value = runningState
                    Result.success(runningState)
                } else {
                    val detail = combined.ifBlank { "exitCode=${output.exitCode}" }.take(140)
                    _remoteControlFlow.value = RemoteControlState(
                        isRunning = false,
                        instanceName = safeName,
                        statusText = "启动失败: $detail",
                        connectUrl = null,
                    )
                    Result.failure(
                        EngineCommandException(
                            message = "启动 Remote Control 失败: $detail",
                            exitCode = output.exitCode,
                        ),
                    )
                }
            },
            onFailure = { error ->
                _remoteControlFlow.value = RemoteControlState(
                    isRunning = false,
                    instanceName = safeName,
                    statusText = "启动异常: ${(error.message ?: "未知错误").take(120)}",
                    connectUrl = null,
                )
                appendLog("[remote-control] 启动异常: ${error.message}", isError = true)
                Result.failure(error)
            },
        )
    }

    override suspend fun stopRemoteControl(): Result<RemoteControlState> {
        val binaryPath = binaryLocator.resolveBinaryPath().getOrElse { error ->
            appendLog("[remote-control] 停止失败: ${error.message}", isError = true)
            return Result.failure(error)
        }

        val workingDir = resolveWorkingDirectory().getOrElse { error ->
            appendLog("[remote-control] 工作区不可用: ${error.message}", isError = true)
            return Result.failure(error)
        }

        val argv = listOf(binaryPath, "remote-control", "stop")
        appendLog("$ agy remote-control stop")

        val execResult = withContext(ioDispatcher) {
            commandExecutor.execute(
                command = argv,
                workingDirectory = workingDir,
                environment = buildCommandEnvironment(),
                timeoutMs = commandTimeoutMs,
            )
        }

        return execResult.fold(
            onSuccess = { output ->
                appendMultilineOutput(output.stdout, isError = false)
                appendMultilineOutput(output.stderr, isError = true)

                val combined = buildCombinedOutput(output.stdout, output.stderr)
                if (output.exitCode == 0) {
                    val stoppedState = RemoteControlState(
                        isRunning = false,
                        instanceName = "",
                        statusText = "已停止",
                        connectUrl = null,
                    )
                    _remoteControlFlow.value = stoppedState
                    Result.success(stoppedState)
                } else {
                    val detail = combined.ifBlank { "exitCode=${output.exitCode}" }.take(140)
                    Result.failure(
                        EngineCommandException(
                            message = "停止 Remote Control 失败: $detail",
                            exitCode = output.exitCode,
                        ),
                    )
                }
            },
            onFailure = { error ->
                appendLog("[remote-control] 停止异常: ${error.message}", isError = true)
                Result.failure(error)
            },
        )
    }

    override suspend fun refreshRemoteControlStatus(): RemoteControlState {
        val binaryPath = binaryLocator.resolveBinaryPath().getOrElse {
            val unavailable = RemoteControlState(
                isRunning = false,
                instanceName = "",
                statusText = "引擎未就绪",
                connectUrl = null,
            )
            _remoteControlFlow.value = unavailable
            return unavailable
        }

        val workingDir = resolveWorkingDirectory().getOrElse {
            val unavailable = RemoteControlState(
                isRunning = false,
                instanceName = "",
                statusText = "工作区不可用",
                connectUrl = null,
            )
            _remoteControlFlow.value = unavailable
            return unavailable
        }

        val execResult = withContext(ioDispatcher) {
            commandExecutor.execute(
                command = listOf(binaryPath, "remote-control", "status"),
                workingDirectory = workingDir,
                environment = buildCommandEnvironment(),
                timeoutMs = commandTimeoutMs,
            )
        }

        val resolvedState = execResult.fold(
            onSuccess = { output ->
                parseRemoteControlStatus(
                    exitCode = output.exitCode,
                    stdout = output.stdout,
                    stderr = output.stderr,
                    previous = _remoteControlFlow.value,
                )
            },
            onFailure = { error ->
                RemoteControlState(
                    isRunning = false,
                    instanceName = "",
                    statusText = "状态查询失败: ${(error.message ?: "未知错误").take(80)}",
                    connectUrl = null,
                )
            },
        )
        _remoteControlFlow.value = resolvedState
        return resolvedState
    }

    override fun appendLog(line: String, isError: Boolean) {
        val now = clock()
        val entry = EngineTerminalLine(
            id = UUID.randomUUID().toString(),
            timestampMs = now,
            text = stripAnsi(line),
            isError = isError,
        )
        _terminalLinesFlow.update { current ->
            val combined = current + entry
            if (combined.size > maxTerminalLines) {
                combined.subList(combined.size - maxTerminalLines, combined.size)
            } else {
                combined
            }
        }
    }

    override fun clearTerminalLogs() {
        _terminalLinesFlow.value = emptyList()
    }

    private fun appendMultilineOutput(raw: String, isError: Boolean) {
        if (raw.isEmpty()) return
        val lines = raw.lines()
        val effectiveLines = if (lines.size > 1 && lines.last().isEmpty()) {
            lines.dropLast(1)
        } else {
            lines
        }
        val entries = effectiveLines
            .filter { it.isNotEmpty() }
            .map { text ->
                EngineTerminalLine(
                    id = UUID.randomUUID().toString(),
                    timestampMs = clock(),
                    text = stripAnsi(text),
                    isError = isError,
                )
            }
        if (entries.isEmpty()) return

        _terminalLinesFlow.update { current ->
            val combined = current + entries
            if (combined.size > maxTerminalLines) {
                combined.subList(combined.size - maxTerminalLines, combined.size)
            } else {
                combined
            }
        }
    }

    private fun buildCommandEnvironment(): Map<String, String> {
        val filteredProxy = proxyEnvProvider().filterKeys { it in ALLOWED_PROXY_ENV_KEYS }
        return sandboxManager.buildIsolatedEnvironment(filteredProxy)
    }

    private fun resolveWorkingDirectory(): Result<File> = runCatching {
        val path = sandboxManager.activeWorkspace.value?.rootPath
            ?.takeIf { it.isNotBlank() }
            ?: sandboxManager.isolationPaths().homeDir
        val dir = File(path)
        if (!dir.exists() && !dir.mkdirs() && !dir.exists()) {
            throw IOException("Failed to prepare workspace directory: '${dir.absolutePath}'")
        }
        if (!dir.isDirectory) {
            throw IOException("Working path is not a directory: '${dir.absolutePath}'")
        }
        dir
    }

    private fun buildSafeCommandArgv(tokens: List<String>, workingDir: File): Result<List<String>> {
        val rawExecutable = tokens.first()
        val normalizedExecutable = rawExecutable.lowercase(Locale.US)
        val args = tokens.drop(1)

        if (normalizedExecutable == "agy" || normalizedExecutable == "libagy.so") {
            for (arg in args) {
                if (hasObviousPathEscape(arg)) {
                    return Result.failure(SecurityException("沙箱拦截到越界路径参数: '$arg'"))
                }
            }
            val binaryPath = binaryLocator.resolveBinaryPath().getOrElse { error ->
                return Result.failure(error)
            }
            return Result.success(listOf(binaryPath) + args)
        }

        if (normalizedExecutable == "git") {
            val subcommand = args.firstOrNull { !it.startsWith("-") }?.lowercase(Locale.US)
            if (subcommand == null || subcommand !in SAFE_READONLY_GIT_SUBCOMMANDS) {
                return Result.failure(
                    SecurityException("终端仅允许只读 git 子命令（${SAFE_READONLY_GIT_SUBCOMMANDS.joinToString("/")}）。"),
                )
            }
            for (arg in args) {
                if (hasObviousPathEscape(arg)) {
                    return Result.failure(SecurityException("沙箱拦截到越界路径参数: '$arg'"))
                }
            }
            return Result.success(tokens)
        }

        if (normalizedExecutable !in SAFE_READONLY_COMMANDS) {
            return Result.failure(
                SecurityException("命令 '$rawExecutable' 不在安全只读白名单内；请改用 `agy` 子命令或安全只读命令。"),
            )
        }

        if (normalizedExecutable in PATH_TAKING_READONLY_COMMANDS) {
            var skippedPatternForGrep = false
            for (arg in args) {
                if (arg.startsWith("-")) continue
                if (normalizedExecutable == "grep" && !skippedPatternForGrep) {
                    skippedPatternForGrep = true
                    continue
                }
                if (hasObviousPathEscape(arg)) {
                    return Result.failure(SecurityException("沙箱拦截到越界路径参数: '$arg'"))
                }
                val validation = sandboxManager.validatePath(arg, workingDir.absolutePath)
                if (validation is PathValidationResult.Denied) {
                    return Result.failure(
                        SecurityException("沙箱拦截越界路径 '$arg': ${validation.reason}"),
                    )
                }
            }
        } else {
            for (arg in args) {
                if (hasObviousPathEscape(arg)) {
                    return Result.failure(SecurityException("沙箱拦截到越界路径参数: '$arg'"))
                }
            }
        }

        return Result.success(tokens)
    }

    private fun restoreStatusAfterBusy(previous: EngineRuntimeStatus): EngineRuntimeStatus =
        when (previous) {
            EngineRuntimeStatus.STOPPED,
            EngineRuntimeStatus.BUSY,
            -> EngineRuntimeStatus.READY
            else -> previous
        }

    private fun buildCombinedOutput(stdout: String, stderr: String): String =
        listOf(stdout.trimEnd(), stderr.trimEnd())
            .filter { it.isNotBlank() }
            .joinToString("\n")

    companion object {
        const val DEFAULT_MAX_TERMINAL_LINES: Int = 500
        const val DEFAULT_COMMAND_TIMEOUT_MS: Long = 30_000L
        const val DEFAULT_REMOTE_CONTROL_NAME: String = "agy-mobile"

        // All Regex literals strictly comply with Android ART ICU4C rules (no unescaped '{', '}', or ']').
        private val ANSI_ESCAPE_REGEX = Regex("""\u001B\[[0-9;?]*[ -/]*[@-~]""")
        private val REMOTE_CONTROL_URL_REGEX =
            Regex("""https://antigravity\.google\.com(?:/[^\s"'<>)\]]*)?""")
        private val SAFE_DEVICE_NAME_INVALID_CHARS = Regex("""[^A-Za-z0-9._-]""")
        private val MULTI_DASH_REGEX = Regex("""-+""")
        private val INSTANCE_NAME_REGEX =
            Regex("""(?:name|instance)\s*[:=]\s*([A-Za-z0-9._-]+)""", RegexOption.IGNORE_CASE)

        private val ALLOWED_PROXY_ENV_KEYS = setOf(
            "HTTP_PROXY",
            "HTTPS_PROXY",
            "NO_PROXY",
            "http_proxy",
            "https_proxy",
            "no_proxy",
        )

        private val SAFE_READONLY_COMMANDS = setOf(
            "pwd",
            "ls",
            "cat",
            "head",
            "tail",
            "wc",
            "find",
            "stat",
            "file",
            "tree",
            "grep",
            "env",
            "whoami",
            "uname",
            "date",
            "echo",
        )

        private val PATH_TAKING_READONLY_COMMANDS = setOf(
            "ls",
            "cat",
            "head",
            "tail",
            "wc",
            "find",
            "stat",
            "file",
            "tree",
            "grep",
        )

        private val SAFE_READONLY_GIT_SUBCOMMANDS = setOf(
            "status",
            "log",
            "diff",
            "branch",
            "show",
            "rev-parse",
            "tag",
            "remote",
        )

        private val FORBIDDEN_PATH_PREFIXES = listOf(
            "/etc/",
            "/etc",
            "/proc/",
            "/proc",
            "/sys/",
            "/sys",
            "/data/data/",
            "/data/user/",
            "/sdcard/",
            "/storage/",
            "/root/",
        )

        internal fun stripAnsi(input: String): String = ANSI_ESCAPE_REGEX.replace(input, "")

        internal fun sanitizeDeviceName(raw: String): String {
            val replaced = SAFE_DEVICE_NAME_INVALID_CHARS.replace(raw.trim(), "-")
            val collapsed = MULTI_DASH_REGEX.replace(replaced, "-").trim('-', '.', '_')
            return collapsed.take(48).ifEmpty { DEFAULT_REMOTE_CONTROL_NAME }
        }

        internal fun extractRemoteControlUrl(output: String): String? {
            val cleaned = stripAnsi(output)
            val match = REMOTE_CONTROL_URL_REGEX.find(cleaned) ?: return null
            var candidate = match.value.trimEnd('.', ',', ';', ':', ']', '>', '"', '\'')
            while (candidate.endsWith(')') && candidate.count { it == '(' } < candidate.count { it == ')' }) {
                candidate = candidate.dropLast(1)
            }
            return candidate.takeIf { it.startsWith(DesktopParityDefaults.OFFICIAL_REMOTE_AGENT_URL) }
        }

        internal fun parseRemoteControlStatus(
            exitCode: Int,
            stdout: String,
            stderr: String,
            previous: RemoteControlState,
        ): RemoteControlState {
            val combined = listOf(stdout, stderr).filter { it.isNotBlank() }.joinToString("\n")
            val cleaned = stripAnsi(combined).trim()
            val lower = cleaned.lowercase(Locale.US)
            val url = extractRemoteControlUrl(cleaned)
            val extractedName = INSTANCE_NAME_REGEX.find(cleaned)?.groupValues?.getOrNull(1)
                ?.takeIf { it.isNotBlank() }
                ?: previous.instanceName

            val explicitlyStopped = lower.contains("not running") ||
                lower.contains("stopped") ||
                lower.contains("inactive") ||
                lower.contains("offline") ||
                lower.contains("disconnected") ||
                lower.contains("no active") ||
                lower.contains("未启动") ||
                lower.contains("已停止")

            val indicatesRunning = lower.contains("running") ||
                lower.contains("connected") ||
                lower.contains("active") ||
                lower.contains("online") ||
                lower.contains("listening") ||
                lower.contains("started") ||
                lower.contains("运行中") ||
                url != null

            return if (exitCode == 0 && !explicitlyStopped && indicatesRunning) {
                val statusLabel = if (extractedName.isNotBlank()) "运行中 ($extractedName)" else "运行中"
                RemoteControlState(
                    isRunning = true,
                    instanceName = extractedName,
                    statusText = statusLabel,
                    connectUrl = url ?: DesktopParityDefaults.OFFICIAL_REMOTE_AGENT_URL,
                )
            } else {
                RemoteControlState(
                    isRunning = false,
                    instanceName = "",
                    statusText = "未启动",
                    connectUrl = null,
                )
            }
        }

        internal fun containsUnsafeShellSyntax(command: String): Boolean {
            if (command.contains('\u0000') || command.contains('\n') || command.contains('\r')) {
                return true
            }
            return command.contains(';') ||
                command.contains("&&") ||
                command.contains("||") ||
                command.contains('|') ||
                command.contains('`') ||
                command.contains("$(") ||
                command.contains('>') ||
                command.contains('<')
        }

        internal fun hasObviousPathEscape(arg: String): Boolean {
            val normalized = arg.replace('\\', '/')
            if (normalized == ".." || normalized.startsWith("../") || normalized.endsWith("/..") || normalized.contains("/../")) {
                return true
            }
            val lower = normalized.lowercase(Locale.US)
            return FORBIDDEN_PATH_PREFIXES.any { prefix ->
                lower == prefix || (prefix.endsWith("/") && lower.startsWith(prefix))
            }
        }

        internal fun isUnsupportedRemoteAgentPrintInvocation(tokens: List<String>): Boolean {
            val hasRemoteAgent = tokens.any {
                it.equals("--remote-agent", ignoreCase = true) ||
                    it.startsWith("--remote-agent=", ignoreCase = true)
            }
            if (!hasRemoteAgent) return false

            val hasPrintFlag = tokens.any {
                it.equals("--print", ignoreCase = true) ||
                    it == "-p"
            }
            if (hasPrintFlag) return true

            val inputFormatIdx = tokens.indexOfFirst { it.equals("--input-format", ignoreCase = true) }
            if (inputFormatIdx >= 0 && inputFormatIdx + 1 < tokens.size &&
                tokens[inputFormatIdx + 1].equals("stream-json", ignoreCase = true)
            ) {
                return true
            }
            return tokens.any { it.equals("--input-format=stream-json", ignoreCase = true) }
        }

        internal fun tokenizeCommand(input: String): Result<List<String>> = runCatching {
            val tokens = ArrayList<String>()
            val current = StringBuilder()
            var inSingleQuote = false
            var inDoubleQuote = false
            var hasTokenContent = false

            var i = 0
            while (i < input.length) {
                val ch = input[i]
                when {
                    inSingleQuote -> {
                        if (ch == '\'') {
                            inSingleQuote = false
                        } else {
                            current.append(ch)
                        }
                    }

                    inDoubleQuote -> {
                        if (ch == '\\' && i + 1 < input.length) {
                            current.append(input[i + 1])
                            i++
                        } else if (ch == '"') {
                            inDoubleQuote = false
                        } else {
                            current.append(ch)
                        }
                    }

                    ch == '\'' -> {
                        inSingleQuote = true
                        hasTokenContent = true
                    }

                    ch == '"' -> {
                        inDoubleQuote = true
                        hasTokenContent = true
                    }

                    ch.isWhitespace() -> {
                        if (hasTokenContent) {
                            tokens.add(current.toString())
                            current.setLength(0)
                            hasTokenContent = false
                        }
                    }

                    else -> {
                        current.append(ch)
                        hasTokenContent = true
                    }
                }
                i++
            }

            if (inSingleQuote || inDoubleQuote) {
                throw IllegalArgumentException("命令引号未闭合。")
            }
            if (hasTokenContent) {
                tokens.add(current.toString())
            }
            tokens
        }
    }
}
