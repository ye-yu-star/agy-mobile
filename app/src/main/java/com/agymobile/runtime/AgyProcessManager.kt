package com.agymobile.runtime

import com.agymobile.contract.AgyBinaryLocator
import com.agymobile.contract.AgyForegroundServiceController
import com.agymobile.contract.AgyProcessConfig
import com.agymobile.contract.AgyProcessManager
import com.agymobile.contract.AgyProcessState
import com.agymobile.contract.ForegroundServiceState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

data class ProcessLaunchSpec(
    val command: List<String>,
    val workingDirectory: File,
    val environment: Map<String, String>,
)

fun interface AgyProcessLauncher {
    fun launch(spec: ProcessLaunchSpec): Process
}

object SystemAgyProcessLauncher : AgyProcessLauncher {
    override fun launch(spec: ProcessLaunchSpec): Process {
        val builder = ProcessBuilder(spec.command)
        builder.directory(spec.workingDirectory)
        val env = builder.environment()
        env.clear()
        env.putAll(spec.environment)
        return builder.start()
    }
}

fun interface ProcessSignalSender {
    fun sendInterrupt(pid: Long): Boolean
}

object DefaultProcessSignalSender : ProcessSignalSender {
    override fun sendInterrupt(pid: Long): Boolean {
        if (pid <= 0L) return false
        return runCatching {
            val osClass = Class.forName("android.system.Os")
            val constantsClass = Class.forName("android.system.OsConstants")
            val sigint = constantsClass.getField("SIGINT").getInt(null)
            if (sigint == 0) {
                return@runCatching false
            }
            val killMethod = osClass.getMethod("kill", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            killMethod.invoke(null, pid.toInt(), sigint)
            true
        }.getOrElse {
            sendUnixFallbackInterrupt(pid)
        }
    }

    private fun sendUnixFallbackInterrupt(pid: Long): Boolean {
        val osName = System.getProperty("os.name").orEmpty().lowercase()
        if (osName.contains("win")) return false
        return runCatching {
            val killProc = ProcessBuilder("kill", "-INT", pid.toString()).start()
            killProc.waitFor(2_000L, TimeUnit.MILLISECONDS) && killProc.exitValue() == 0
        }.getOrDefault(false)
    }
}

open class AgyProcessException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

class AgyProcessExitException(
    val exitCode: Int,
    val errorOutput: String,
) : AgyProcessException(
    buildString {
        append("agy process exited with code $exitCode")
        if (errorOutput.isNotBlank()) {
            append(": ")
            append(errorOutput.trim().take(500))
        }
    },
)

class AgyProcessTimeoutException(
    message: String,
    val forcedExitCode: Int? = null,
) : AgyProcessException(message)

/**
 * Supervises native `libagy.so` subprocess execution via [ProcessBuilder], enforces isolated
 * `HOME`/`TMPDIR`/XDG directories and explicit env allowlisting, streams NDJSON lines safely,
 * and tears down child processes cleanly to prevent zombie processes or file descriptor leaks.
 */
class DefaultAgyProcessManager(
    private val binaryLocator: AgyBinaryLocator,
    private val foregroundServiceController: AgyForegroundServiceController? = null,
    private val processLauncher: AgyProcessLauncher = SystemAgyProcessLauncher,
    private val signalSender: ProcessSignalSender = DefaultProcessSignalSender,
    private val parentEnvProvider: () -> Map<String, String> = { System.getenv() },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
    private val oneShotTimeoutMs: Long = DEFAULT_ONE_SHOT_TIMEOUT_MS,
    private val gracefulStopWaitMs: Long = DEFAULT_GRACEFUL_STOP_WAIT_MS,
    private val forceStopWaitMs: Long = DEFAULT_FORCE_STOP_WAIT_MS,
) : AgyProcessManager {

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val lifecycleMutex = Mutex()
    private val activeSessionRef = AtomicReference<ActiveSession?>(null)

    private val _state = MutableStateFlow<AgyProcessState>(AgyProcessState.Idle)
    override val state: StateFlow<AgyProcessState> = _state.asStateFlow()

    private val _stdoutLines = MutableSharedFlow<String>(
        replay = 0,
        extraBufferCapacity = STREAM_BUFFER_CAPACITY,
        onBufferOverflow = BufferOverflow.SUSPEND,
    )
    override val stdoutLines: Flow<String> = _stdoutLines.asSharedFlow()

    private val _stderrLines = MutableSharedFlow<String>(
        replay = 0,
        extraBufferCapacity = STREAM_BUFFER_CAPACITY,
        onBufferOverflow = BufferOverflow.SUSPEND,
    )
    override val stderrLines: Flow<String> = _stderrLines.asSharedFlow()

    override suspend fun startSession(config: AgyProcessConfig): Result<Unit> = lifecycleMutex.withLock {
        val existing = activeSessionRef.get()
        if (existing != null && existing.process.isAlive) {
            return Result.failure(AgyProcessException("An agy session is already running."))
        }

        _state.value = AgyProcessState.Starting(config.workspaceRoot)

        val binaryPath = binaryLocator.resolveBinaryPath().getOrElse { error ->
            _state.value = AgyProcessState.Failed(error.message ?: "Failed to locate libagy.so", error)
            foregroundServiceController?.syncState(ForegroundServiceState.Stopped)
            return Result.failure(error)
        }

        val spec = buildLaunchSpec(binaryPath, config).getOrElse { error ->
            _state.value = AgyProcessState.Failed(error.message ?: "Invalid agy process config", error)
            foregroundServiceController?.syncState(ForegroundServiceState.Stopped)
            return Result.failure(error)
        }

        val process = try {
            withContext(ioDispatcher) {
                processLauncher.launch(spec)
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            _state.value = AgyProcessState.Failed("Failed to launch libagy.so: ${t.message}", t)
            foregroundServiceController?.syncState(ForegroundServiceState.Stopped)
            return Result.failure(t)
        }

        val session = createActiveSession(process)
        activeSessionRef.set(session)

        val pid = extractPid(process)
        _state.value = AgyProcessState.Running(
            pid = pid,
            conversationId = config.conversationId,
            startedAtEpochMs = clock(),
        )
        foregroundServiceController?.syncState(ForegroundServiceState.ActiveIdle)
        return Result.success(Unit)
    }

    override suspend fun writeStdinLine(ndjsonLine: String): Result<Unit> {
        val session = activeSessionRef.get()
            ?: return Result.failure(AgyProcessException("No active agy session."))
        if (_state.value !is AgyProcessState.Running || !session.process.isAlive) {
            return Result.failure(AgyProcessException("agy process is not in Running state."))
        }

        val sanitized = ndjsonLine.trimEnd('\r', '\n')
        if (sanitized.contains('\n') || sanitized.contains('\r')) {
            return Result.failure(IllegalArgumentException("NDJSON line must not contain embedded line breaks."))
        }

        return try {
            session.stdinMutex.withLock {
                withContext(ioDispatcher) {
                    session.stdinWriter.write(sanitized)
                    session.stdinWriter.write("\n")
                    session.stdinWriter.flush()
                }
            }
            Result.success(Unit)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Result.failure(AgyProcessException("Failed to write line to agy stdin: ${t.message}", t))
        }
    }

    override suspend fun closeStdinAndWait(timeoutMs: Long): Result<Int> {
        require(timeoutMs > 0L) { "timeoutMs must be positive, got $timeoutMs" }
        val session = activeSessionRef.get()
            ?: return Result.failure(AgyProcessException("No active agy session to wait for."))

        if (session.exitReason == null) {
            session.exitReason = "Graceful stdin close"
        }
        if (_state.value is AgyProcessState.Running || _state.value is AgyProcessState.Starting) {
            _state.value = AgyProcessState.Stopping
        }

        withContext(ioDispatcher) {
            closeQuietly(session.stdinWriter)
        }

        val completed = withTimeoutOrNull(timeoutMs) {
            session.waiterJob.join()
            session.exitCodeDeferred.await()
        }
        if (completed != null) {
            return Result.success(completed)
        }

        session.exitReason = "Graceful close timed out after ${timeoutMs}ms; process terminated"
        val forcedExit = forceDestroyAndReap(session)
        return Result.failure(
            AgyProcessTimeoutException(
                message = "agy process did not exit within ${timeoutMs}ms after stdin EOF and was terminated.",
                forcedExitCode = forcedExit,
            ),
        )
    }

    override suspend fun interruptTurn(): Result<Unit> {
        val session = activeSessionRef.get()
            ?: return Result.failure(AgyProcessException("No active agy session to interrupt."))
        val running = _state.value as? AgyProcessState.Running
            ?: return Result.failure(AgyProcessException("agy session is not currently running."))
        val pid = running.pid
            ?: return Result.failure(AgyProcessException("Subprocess PID is unavailable on this runtime."))

        val sent = withContext(ioDispatcher) {
            signalSender.sendInterrupt(pid)
        }
        return if (sent) {
            Result.success(Unit)
        } else {
            Result.failure(AgyProcessException("Failed to deliver SIGINT to agy process (pid=$pid)."))
        }
    }

    override suspend fun terminate(): Result<Unit> {
        val session = activeSessionRef.get()
        if (session == null) {
            val current = _state.value
            if (current is AgyProcessState.Starting || current is AgyProcessState.Running || current is AgyProcessState.Stopping) {
                _state.value = AgyProcessState.Exited(exitCode = -1, reason = "Terminated before process handle attached")
            }
            foregroundServiceController?.syncState(ForegroundServiceState.Stopped)
            return Result.success(Unit)
        }

        if (session.exitReason == null) {
            session.exitReason = "Terminated by client"
        }
        if (_state.value is AgyProcessState.Running || _state.value is AgyProcessState.Starting) {
            _state.value = AgyProcessState.Stopping
        }

        return try {
            forceDestroyAndReap(session)
            Result.success(Unit)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Result.failure(AgyProcessException("Failed to terminate agy process cleanly: ${t.message}", t))
        }
    }

    override suspend fun runOneShot(config: AgyProcessConfig, args: List<String>): Result<String> {
        if (args.isEmpty()) {
            return Result.failure(IllegalArgumentException("One-shot command args must not be empty."))
        }

        val binaryPath = binaryLocator.resolveBinaryPath().getOrElse { error ->
            return Result.failure(error)
        }
        val spec = buildLaunchSpec(binaryPath, config, overrideArgs = args).getOrElse { error ->
            return Result.failure(error)
        }

        return withContext(ioDispatcher) {
            var process: Process? = null
            try {
                process = processLauncher.launch(spec)
                val activeProc = process
                closeQuietly(activeProc.outputStream)

                coroutineScope {
                    val stdoutDeferred = async { readAllText(activeProc.inputStream) }
                    val stderrDeferred = async { readAllText(activeProc.errorStream) }

                    val finished = runInterruptible {
                        activeProc.waitFor(oneShotTimeoutMs, TimeUnit.MILLISECONDS)
                    }
                    if (!finished) {
                        activeProc.destroyForcibly()
                        activeProc.waitFor(forceStopWaitMs, TimeUnit.MILLISECONDS)
                        closeQuietly(activeProc.inputStream)
                        closeQuietly(activeProc.errorStream)
                        return@coroutineScope Result.failure(
                            AgyProcessTimeoutException("One-shot command timed out after ${oneShotTimeoutMs}ms."),
                        )
                    }

                    val exitCode = activeProc.exitValue()
                    val stdoutText = stdoutDeferred.await()
                    val stderrText = stderrDeferred.await()
                    if (exitCode == 0) {
                        Result.success(stdoutText)
                    } else {
                        Result.failure(AgyProcessExitException(exitCode, stderrText.ifBlank { stdoutText }))
                    }
                }
            } catch (t: Throwable) {
                process?.destroyForcibly()
                if (t is CancellationException) throw t
                Result.failure(t)
            } finally {
                process?.let { proc ->
                    if (proc.isAlive) {
                        proc.destroyForcibly()
                    }
                    closeQuietly(proc.outputStream)
                    closeQuietly(proc.inputStream)
                    closeQuietly(proc.errorStream)
                }
            }
        }
    }

    /**
     * Resets terminal states ([AgyProcessState.Exited] / [AgyProcessState.Failed]) back to [AgyProcessState.Idle].
     */
    fun reset() {
        val current = _state.value
        if (current is AgyProcessState.Exited || current is AgyProcessState.Failed) {
            _state.value = AgyProcessState.Idle
        }
    }

    /**
     * Releases internal coroutine supervision after terminating any active child process.
     */
    suspend fun shutdown() {
        terminate()
        scope.cancel()
    }

    /**
     * Constructs the exact [ProcessLaunchSpec] (CLI command, workspace working directory, and
     * strictly isolated environment variables) for launching `libagy.so`.
     */
    fun buildLaunchSpec(
        binaryPath: String,
        config: AgyProcessConfig,
        overrideArgs: List<String>? = null,
    ): Result<ProcessLaunchSpec> = runCatching {
        require(binaryPath.isNotBlank()) { "Binary path must not be blank." }
        require(config.workspaceRoot.isNotBlank()) { "workspaceRoot must not be blank." }
        require(config.homeDir.isNotBlank()) { "homeDir must not be blank." }
        require(config.tmpDir.isNotBlank()) { "tmpDir must not be blank." }

        val workspaceDir = File(config.workspaceRoot)
        if (!workspaceDir.exists() || !workspaceDir.isDirectory) {
            throw AgyProcessException("Workspace root is not an existing directory: '${workspaceDir.absolutePath}'.")
        }

        val cliArgs = overrideArgs ?: config.toCliArgs()
        val environment = buildIsolatedEnvironmentMap(config)
        ensureIsolationDirectoriesExist(config, environment)

        ProcessLaunchSpec(
            command = listOf(binaryPath) + cliArgs,
            workingDirectory = workspaceDir,
            environment = environment,
        )
    }

    private fun buildIsolatedEnvironmentMap(config: AgyProcessConfig): Map<String, String> {
        val env = LinkedHashMap<String, String>()
        val parentEnv = parentEnvProvider()
        for (key in SYSTEM_ENV_ALLOWLIST) {
            val value = parentEnv[key]
            if (!value.isNullOrEmpty()) {
                env[key] = value
            }
        }

        // Apply caller-provided overrides (e.g., GEMINI_API_KEY, HTTP_PROXY, HTTPS_PROXY) while
        // preventing overrides from weakening sandbox HOME/TMPDIR/XDG isolation or injecting LD_PRELOAD.
        for ((key, value) in config.envOverrides) {
            val trimmedKey = key.trim()
            if (trimmedKey.isEmpty() || trimmedKey in FORBIDDEN_OVERRIDE_ENV_KEYS) {
                continue
            }
            if (trimmedKey in OPTIONAL_PASSTHROUGH_ENV_KEYS && value.isBlank()) {
                continue
            }
            env[trimmedKey] = value
        }

        val homePath = File(config.homeDir).absolutePath
        val tmpPath = File(config.tmpDir).absolutePath
        val xdgConfigHome = File(homePath, ".config").absolutePath
        val xdgDataHome = File(homePath, ".local/share").absolutePath
        val xdgStateHome = File(homePath, ".local/state").absolutePath
        val xdgCacheHome = File(tmpPath, "xdg-cache").absolutePath

        env["HOME"] = homePath
        env["TMPDIR"] = tmpPath
        env["TEMP"] = tmpPath
        env["TMP"] = tmpPath
        env["XDG_CONFIG_HOME"] = xdgConfigHome
        env["XDG_DATA_HOME"] = xdgDataHome
        env["XDG_STATE_HOME"] = xdgStateHome
        env["XDG_CACHE_HOME"] = xdgCacheHome
        return env
    }

    private fun ensureIsolationDirectoriesExist(
        config: AgyProcessConfig,
        environment: Map<String, String>,
    ) {
        val dirs = listOfNotNull(
            environment["HOME"],
            environment["TMPDIR"],
            environment["XDG_CONFIG_HOME"],
            environment["XDG_DATA_HOME"],
            environment["XDG_STATE_HOME"],
            environment["XDG_CACHE_HOME"],
            File(config.homeDir, ".gemini").absolutePath,
            File(File(config.homeDir, ".gemini"), config.appDataDir).absolutePath,
        )
        for (dirPath in dirs) {
            val dir = File(dirPath)
            if (!dir.exists() && !dir.mkdirs() && !dir.exists()) {
                throw AgyProcessException("Failed to create isolated runtime directory: '$dirPath'.")
            }
        }
    }

    private fun createActiveSession(process: Process): ActiveSession {
        val stdinWriter = BufferedWriter(OutputStreamWriter(process.outputStream, StandardCharsets.UTF_8))
        val exitCodeDeferred = CompletableDeferred<Int>()

        val stdoutJob = scope.launch {
            drainLines(process.inputStream, _stdoutLines)
        }
        val stderrJob = scope.launch {
            drainLines(process.errorStream, _stderrLines)
        }

        lateinit var session: ActiveSession
        val waiterJob = scope.launch {
            try {
                val exitCode = runInterruptible(ioDispatcher) {
                    process.waitFor()
                }
                stdoutJob.join()
                stderrJob.join()
                exitCodeDeferred.complete(exitCode)

                activeSessionRef.compareAndSet(session, null)
                val reason = session.exitReason ?: defaultExitReason(exitCode)
                if (_state.value !is AgyProcessState.Failed) {
                    _state.value = AgyProcessState.Exited(exitCode = exitCode, reason = reason)
                }
                foregroundServiceController?.syncState(ForegroundServiceState.Stopped)
            } catch (t: Throwable) {
                if (t is CancellationException) {
                    exitCodeDeferred.cancel(t)
                    throw t
                }
                exitCodeDeferred.completeExceptionally(t)
                activeSessionRef.compareAndSet(session, null)
                _state.value = AgyProcessState.Failed("Process monitor failed: ${t.message}", t)
                foregroundServiceController?.syncState(ForegroundServiceState.Stopped)
            } finally {
                closeSessionStreams(process, stdinWriter)
            }
        }

        session = ActiveSession(
            process = process,
            stdinWriter = stdinWriter,
            stdoutJob = stdoutJob,
            stderrJob = stderrJob,
            waiterJob = waiterJob,
            exitCodeDeferred = exitCodeDeferred,
        )
        return session
    }

    private suspend fun drainLines(
        stream: InputStream,
        sink: MutableSharedFlow<String>,
    ) {
        try {
            BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { reader ->
                while (true) {
                    val line = runInterruptible(ioDispatcher) { reader.readLine() } ?: break
                    sink.emit(line)
                }
            }
        } catch (_: IOException) {
            // Stream closed during process termination.
        }
    }

    private suspend fun forceDestroyAndReap(session: ActiveSession): Int? {
        val process = session.process
        return withContext(ioDispatcher) {
            closeQuietly(session.stdinWriter)
            if (process.isAlive) {
                process.destroy()
                val exitedGracefully = runInterruptible {
                    process.waitFor(gracefulStopWaitMs, TimeUnit.MILLISECONDS)
                }
                if (!exitedGracefully && process.isAlive) {
                    process.destroyForcibly()
                    runInterruptible {
                        process.waitFor(forceStopWaitMs, TimeUnit.MILLISECONDS)
                    }
                }
            }

            // Close pipe descriptors so blocked reader threads unblock immediately if child FDs lingered.
            closeQuietly(process.inputStream)
            closeQuietly(process.errorStream)

            val joined = withTimeoutOrNull(forceStopWaitMs) {
                session.waiterJob.join()
            }
            if (joined == null) {
                session.stdoutJob.cancel()
                session.stderrJob.cancel()
                session.waiterJob.cancel()
                activeSessionRef.compareAndSet(session, null)
                val code = runCatching { process.exitValue() }.getOrDefault(-1)
                _state.value = AgyProcessState.Exited(exitCode = code, reason = session.exitReason)
                foregroundServiceController?.syncState(ForegroundServiceState.Stopped)
                return@withContext code
            }
            runCatching { session.exitCodeDeferred.await() }.getOrNull()
        }
    }

    private fun closeSessionStreams(process: Process, stdinWriter: BufferedWriter) {
        closeQuietly(stdinWriter)
        closeQuietly(process.outputStream)
        closeQuietly(process.inputStream)
        closeQuietly(process.errorStream)
    }

    private fun readAllText(stream: InputStream): String =
        BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { it.readText() }

    private fun closeQuietly(closeable: Closeable?) {
        try {
            closeable?.close()
        } catch (_: IOException) {
            // Ignore stream close errors during teardown.
        }
    }

    private fun extractPid(process: Process): Long? {
        runCatching {
            val pidMethod = process.javaClass.getMethod("pid")
            val pidValue = pidMethod.invoke(process) as? Long
            if (pidValue != null && pidValue > 0L) {
                return pidValue
            }
        }
        var cls: Class<*>? = process.javaClass
        while (cls != null && cls != Any::class.java) {
            val fieldValue = runCatching {
                val field = cls!!.getDeclaredField("pid")
                field.isAccessible = true
                (field.get(process) as? Number)?.toLong()?.takeIf { it > 0L }
            }.getOrNull()
            if (fieldValue != null) {
                return fieldValue
            }
            cls = cls.superclass
        }
        return null
    }

    private fun defaultExitReason(exitCode: Int): String =
        if (exitCode == 0) "Completed normally" else "Process exited with code $exitCode"

    private class ActiveSession(
        val process: Process,
        val stdinWriter: BufferedWriter,
        val stdoutJob: Job,
        val stderrJob: Job,
        val waiterJob: Job,
        val exitCodeDeferred: CompletableDeferred<Int>,
    ) {
        val stdinMutex = Mutex()
        @Volatile
        var exitReason: String? = null
    }

    companion object {
        const val DEFAULT_ONE_SHOT_TIMEOUT_MS: Long = 30_000L
        const val DEFAULT_GRACEFUL_STOP_WAIT_MS: Long = 1_000L
        const val DEFAULT_FORCE_STOP_WAIT_MS: Long = 2_000L
        private const val STREAM_BUFFER_CAPACITY: Int = 512

        private val SYSTEM_ENV_ALLOWLIST = setOf(
            "PATH",
            "ANDROID_ROOT",
            "ANDROID_DATA",
            "ANDROID_RUNTIME_ROOT",
            "ANDROID_ART_ROOT",
            "ANDROID_I18N_ROOT",
            "ANDROID_TZDATA_ROOT",
            "BOOTCLASSPATH",
            "DEX2OATBOOTCLASSPATH",
            "SYSTEMSERVERCLASSPATH",
            "LD_LIBRARY_PATH",
            "SSL_CERT_FILE",
            "SSL_CERT_DIR",
            "LANG",
            "LC_ALL",
            "LC_CTYPE",
            "TERM",
            "TZ",
            "SystemRoot",
            "WINDIR",
            "COMSPEC",
            "PATHEXT",
        )

        private val FORBIDDEN_OVERRIDE_ENV_KEYS = setOf(
            "HOME",
            "TMPDIR",
            "TEMP",
            "TMP",
            "XDG_CONFIG_HOME",
            "XDG_CACHE_HOME",
            "XDG_DATA_HOME",
            "XDG_STATE_HOME",
            "LD_PRELOAD",
            "EXTERNAL_STORAGE",
            "SECONDARY_STORAGE",
            "EMULATED_STORAGE_SOURCE",
            "EMULATED_STORAGE_TARGET",
        )

        private val OPTIONAL_PASSTHROUGH_ENV_KEYS = setOf(
            "HTTP_PROXY",
            "HTTPS_PROXY",
            "NO_PROXY",
            "http_proxy",
            "https_proxy",
            "no_proxy",
            "GEMINI_API_KEY",
        )
    }
}
