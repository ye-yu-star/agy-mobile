package com.agymobile.runtime

import com.agymobile.contract.AgyBinaryLocator
import com.agymobile.contract.AgyForegroundServiceController
import com.agymobile.contract.AgyLaunchMode
import com.agymobile.contract.AgyProcessConfig
import com.agymobile.contract.AgyProcessState
import com.agymobile.contract.ForegroundServiceState
import com.agymobile.contract.ReasoningEffort
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class DefaultAgyProcessManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val testTimeout: Timeout = Timeout.seconds(15)

    private lateinit var workspaceDir: File
    private lateinit var homeDir: File
    private lateinit var tmpDir: File
    private lateinit var fakeBinary: File

    @Before
    fun setUp() {
        workspaceDir = tempFolder.newFolder("workspace")
        homeDir = tempFolder.newFolder("agy-home")
        tmpDir = tempFolder.newFolder("agy-tmp")
        fakeBinary = tempFolder.newFile("libagy.so")
    }

    private fun fixedLocator(path: String): AgyBinaryLocator = object : AgyBinaryLocator {
        override fun resolveBinaryPath(): Result<String> = Result.success(path)
    }

    private fun failingLocator(error: Throwable): AgyBinaryLocator = object : AgyBinaryLocator {
        override fun resolveBinaryPath(): Result<String> = Result.failure(error)
    }

    @Test
    fun `buildLaunchSpec constructs CLI args and isolated environment without leaking host vars`() {
        val locator = fixedLocator(fakeBinary.absolutePath)
        val manager = DefaultAgyProcessManager(
            binaryLocator = locator,
            parentEnvProvider = {
                mapOf(
                    "PATH" to "/system/bin",
                    "ANDROID_ROOT" to "/system",
                    "HOME" to "/sdcard/leaked-home",
                    "TMPDIR" to "/data/local/tmp",
                    "EXTERNAL_STORAGE" to "/storage/emulated/0",
                    "HTTP_PROXY" to "http://127.0.0.1:9999",
                    "GEMINI_API_KEY" to "leaked-host-key",
                )
            },
        )

        val config = AgyProcessConfig(
            workspaceRoot = workspaceDir.absolutePath,
            extraDirs = listOf(File(tempFolder.root, "extra").apply { mkdirs() }.absolutePath),
            homeDir = homeDir.absolutePath,
            tmpDir = tmpDir.absolutePath,
            launchMode = AgyLaunchMode.STREAM_JSON,
            model = "gemini-4-hydrogen-high",
            effort = ReasoningEffort.HIGH,
            conversationId = "conv-42",
            envOverrides = mapOf(
                "HOME" to "/tmp/attempted-override",
                "TMPDIR" to "/tmp/attempted-tmp-override",
                "LD_PRELOAD" to "/data/local/tmp/inject.so",
                "HTTP_PROXY" to "http://127.0.0.1:8888",
                "HTTPS_PROXY" to "http://127.0.0.1:8888",
                "GEMINI_API_KEY" to "user-explicit-key",
            ),
        )

        val spec = manager.buildLaunchSpec(fakeBinary.absolutePath, config).getOrThrow()

        assertEquals(workspaceDir.absolutePath, spec.workingDirectory.absolutePath)
        assertEquals(fakeBinary.absolutePath, spec.command.first())
        assertTrue(spec.command.containsAll(listOf("--input-format", "stream-json", "--output-format", "stream-json")))
        assertTrue(spec.command.containsAll(listOf("--model", "gemini-4-hydrogen-high", "--conversation", "conv-42")))
        assertFalse(spec.command.contains("--effort"))

        // Isolated dirs must override both parentEnv and malicious envOverrides
        assertEquals(homeDir.absolutePath, spec.environment["HOME"])
        assertEquals(tmpDir.absolutePath, spec.environment["TMPDIR"])
        assertEquals(tmpDir.absolutePath, spec.environment["TEMP"])
        assertEquals(tmpDir.absolutePath, spec.environment["TMP"])
        assertTrue(spec.environment["XDG_CONFIG_HOME"]!!.startsWith(homeDir.absolutePath))
        assertTrue(spec.environment["XDG_CACHE_HOME"]!!.startsWith(tmpDir.absolutePath))
        assertEquals("/system/bin", spec.environment["PATH"])
        assertEquals("/system", spec.environment["ANDROID_ROOT"])
        assertFalse(spec.environment.containsKey("EXTERNAL_STORAGE"))
        assertFalse(spec.environment.containsKey("LD_PRELOAD"))

        // Explicit proxy and GEMINI_API_KEY passthrough
        assertEquals("http://127.0.0.1:8888", spec.environment["HTTP_PROXY"])
        assertEquals("http://127.0.0.1:8888", spec.environment["HTTPS_PROXY"])
        assertEquals("user-explicit-key", spec.environment["GEMINI_API_KEY"])
    }

    @Test
    fun `buildLaunchSpec omits blank optional proxy or API key overrides and supports ACP_LOGIN`() {
        val manager = DefaultAgyProcessManager(
            binaryLocator = fixedLocator(fakeBinary.absolutePath),
            parentEnvProvider = { mapOf("HTTPS_PROXY" to "http://parent:1234", "GEMINI_API_KEY" to "parent-key") },
        )

        val config = AgyProcessConfig(
            workspaceRoot = workspaceDir.absolutePath,
            homeDir = homeDir.absolutePath,
            tmpDir = tmpDir.absolutePath,
            launchMode = AgyLaunchMode.ACP_LOGIN,
            envOverrides = mapOf("HTTPS_PROXY" to "  ", "GEMINI_API_KEY" to ""),
        )

        val spec = manager.buildLaunchSpec(fakeBinary.absolutePath, config).getOrThrow()
        assertEquals(
            listOf(fakeBinary.absolutePath, "acp", "--login", "--app_data_dir", "antigravity-cli", "--disable_telemetry"),
            spec.command,
        )
        assertFalse(spec.environment.containsKey("HTTPS_PROXY"))
        assertFalse(spec.environment.containsKey("GEMINI_API_KEY"))
    }

    @Test
    fun `startSession streams stdout stderr writes stdin and drains lines before Exited`() = runBlocking {
        val fakeProc = PipeBackedFakeProcess(fakePid = 4321L)
        val fgController = RecordingForegroundController()
        val manager = DefaultAgyProcessManager(
            binaryLocator = fixedLocator(fakeBinary.absolutePath),
            foregroundServiceController = fgController,
            processLauncher = { fakeProc },
        )

        val stdoutCollector = async(start = CoroutineStart.UNDISPATCHED) { manager.stdoutLines.take(2).toList() }
        val stderrCollector = async(start = CoroutineStart.UNDISPATCHED) { manager.stderrLines.take(1).toList() }

        val startResult = manager.startSession(
            AgyProcessConfig(
                workspaceRoot = workspaceDir.absolutePath,
                homeDir = homeDir.absolutePath,
                tmpDir = tmpDir.absolutePath,
                conversationId = "conv-1",
            ),
        )
        assertTrue(startResult.isSuccess)
        val runningState = manager.state.value as AgyProcessState.Running
        assertEquals(4321L, runningState.pid)
        assertEquals("conv-1", runningState.conversationId)
        assertEquals(ForegroundServiceState.ActiveIdle, fgController.serviceState.value)

        // Write NDJSON line to stdin
        assertTrue(manager.writeStdinLine("""{"event":"user","message":{"content":"ping"}}""").isSuccess)
        // Multiline injection must be rejected
        assertTrue(manager.writeStdinLine("line1\nline2").isFailure)

        fakeProc.emitStdout("""{"event":"init","conversation_id":"conv-1","init":{"cwd":"${workspaceDir.name}"}}""")
        fakeProc.emitStderr("warning: telemetry disabled")
        fakeProc.emitStdout("""{"event":"result","result":{"conversation_id":"conv-1","status":"SUCCESS","response":"pong"}}""")
        fakeProc.finishWithExit(0)

        val closeResult = manager.closeStdinAndWait(timeoutMs = 3_000L)
        assertEquals(0, closeResult.getOrThrow())
        assertEquals(
            listOf(
                """{"event":"init","conversation_id":"conv-1","init":{"cwd":"${workspaceDir.name}"}}""",
                """{"event":"result","result":{"conversation_id":"conv-1","status":"SUCCESS","response":"pong"}}""",
            ),
            stdoutCollector.await(),
        )
        assertEquals(listOf("warning: telemetry disabled"), stderrCollector.await())
        assertTrue(manager.state.value is AgyProcessState.Exited)
        assertEquals(0, (manager.state.value as AgyProcessState.Exited).exitCode)
        assertEquals(ForegroundServiceState.Stopped, fgController.serviceState.value)
        assertTrue(fakeProc.stdinClosed.get())
        assertEquals("""{"event":"user","message":{"content":"ping"}}""" + "\n", fakeProc.capturedStdinText())

        manager.shutdown()
    }

    @Test
    fun `closeStdinAndWait terminates hung process on timeout without leaving zombies`() = runBlocking {
        val hungProc = PipeBackedFakeProcess(fakePid = 9001L, exitOnDestroy = true)
        val manager = DefaultAgyProcessManager(
            binaryLocator = fixedLocator(fakeBinary.absolutePath),
            processLauncher = { hungProc },
            gracefulStopWaitMs = 50L,
            forceStopWaitMs = 100L,
        )

        manager.startSession(
            AgyProcessConfig(
                workspaceRoot = workspaceDir.absolutePath,
                homeDir = homeDir.absolutePath,
                tmpDir = tmpDir.absolutePath,
            ),
        ).getOrThrow()

        val closeResult = manager.closeStdinAndWait(timeoutMs = 80L)
        assertTrue(closeResult.isFailure)
        assertTrue(closeResult.exceptionOrNull() is AgyProcessTimeoutException)
        assertTrue(hungProc.destroyCalled.get())
        assertFalse(hungProc.isAlive)
        assertTrue(manager.state.value is AgyProcessState.Exited)

        manager.shutdown()
    }

    @Test
    fun `interruptTurn sends SIGINT to running pid and terminate cleans up streams`() = runBlocking {
        val signaledPids = mutableListOf<Long>()
        val proc = PipeBackedFakeProcess(fakePid = 7777L, exitOnDestroy = true)
        val fgController = RecordingForegroundController()
        val manager = DefaultAgyProcessManager(
            binaryLocator = fixedLocator(fakeBinary.absolutePath),
            foregroundServiceController = fgController,
            processLauncher = { proc },
            signalSender = { pid ->
                signaledPids.add(pid)
                true
            },
            gracefulStopWaitMs = 50L,
            forceStopWaitMs = 100L,
        )

        manager.startSession(
            AgyProcessConfig(
                workspaceRoot = workspaceDir.absolutePath,
                homeDir = homeDir.absolutePath,
                tmpDir = tmpDir.absolutePath,
            ),
        ).getOrThrow()

        assertTrue(manager.interruptTurn().isSuccess)
        assertEquals(listOf(7777L), signaledPids)

        assertTrue(manager.terminate().isSuccess)
        assertTrue(proc.destroyCalled.get())
        assertFalse(proc.isAlive)
        assertEquals(ForegroundServiceState.Stopped, fgController.serviceState.value)

        // Terminate is idempotent
        assertTrue(manager.terminate().isSuccess)
        manager.shutdown()
    }

    @Test
    fun `runOneShot captures stdout for agy models and reports non-zero failure independently`() = runBlocking {
        val invocations = mutableListOf<ProcessLaunchSpec>()
        val manager = DefaultAgyProcessManager(
            binaryLocator = fixedLocator(fakeBinary.absolutePath),
            processLauncher = { spec ->
                invocations.add(spec)
                if (spec.command.contains("models")) {
                    ImmediateFakeProcess(stdout = "gemini-4-hydrogen-high\ngemini-4-flash\n", exitCode = 0)
                } else {
                    ImmediateFakeProcess(stderr = "invalid flag", exitCode = 2)
                }
            },
        )

        val baseConfig = AgyProcessConfig(
            workspaceRoot = workspaceDir.absolutePath,
            homeDir = homeDir.absolutePath,
            tmpDir = tmpDir.absolutePath,
        )

        val modelsResult = manager.runOneShot(baseConfig, listOf("models"))
        assertTrue(modelsResult.isSuccess)
        assertTrue(modelsResult.getOrThrow().contains("gemini-4-hydrogen-high"))
        assertEquals(listOf(fakeBinary.absolutePath, "models"), invocations.first().command)
        assertEquals(AgyProcessState.Idle, manager.state.value)

        val errorResult = manager.runOneShot(baseConfig, listOf("bad-cmd"))
        assertTrue(errorResult.isFailure)
        val exitEx = errorResult.exceptionOrNull() as AgyProcessExitException
        assertEquals(2, exitEx.exitCode)
        assertTrue(exitEx.errorOutput.contains("invalid flag"))
    }

    @Test
    fun `SystemAgyProcessLauncher injects isolated HOME into real host subprocess`() = runBlocking {
        val osName = System.getProperty("os.name").orEmpty().lowercase()
        val (hostBin, args) = if (osName.contains("win")) {
            val cmdExe = System.getenv("COMSPEC") ?: "C:\\Windows\\System32\\cmd.exe"
            cmdExe to listOf("/c", "echo", "%HOME%")
        } else {
            "/bin/sh" to listOf("-c", "echo \"\$HOME\"")
        }
        val manager = DefaultAgyProcessManager(
            binaryLocator = fixedLocator(hostBin),
            processLauncher = SystemAgyProcessLauncher,
        )

        val result = manager.runOneShot(
            config = AgyProcessConfig(
                workspaceRoot = workspaceDir.absolutePath,
                homeDir = homeDir.absolutePath,
                tmpDir = tmpDir.absolutePath,
            ),
            args = args,
        )

        assertTrue(result.isSuccess)
        assertEquals(homeDir.absolutePath, result.getOrThrow().trim())
    }

    @Test
    fun `startSession transitions to Failed when binary locator fails`() = runBlocking {
        val manager = DefaultAgyProcessManager(
            binaryLocator = failingLocator(AgyBinaryException("missing libagy.so")),
        )

        val result = manager.startSession(
            AgyProcessConfig(
                workspaceRoot = workspaceDir.absolutePath,
                homeDir = homeDir.absolutePath,
                tmpDir = tmpDir.absolutePath,
            ),
        )
        assertTrue(result.isFailure)
        assertTrue(manager.state.value is AgyProcessState.Failed)
        manager.reset()
        assertEquals(AgyProcessState.Idle, manager.state.value)
    }

    private class RecordingForegroundController : AgyForegroundServiceController {
        private val _serviceState = MutableStateFlow<ForegroundServiceState>(ForegroundServiceState.Stopped)
        override val serviceState: StateFlow<ForegroundServiceState> = _serviceState.asStateFlow()

        override fun syncState(state: ForegroundServiceState) {
            _serviceState.value = state
        }

        override fun stopService() {
            _serviceState.value = ForegroundServiceState.Stopped
        }
    }

    private class ImmediateFakeProcess(
        stdout: String = "",
        stderr: String = "",
        private val exitCode: Int = 0,
    ) : Process() {
        private val outBytes = ByteArrayInputStream(stdout.toByteArray(StandardCharsets.UTF_8))
        private val errBytes = ByteArrayInputStream(stderr.toByteArray(StandardCharsets.UTF_8))
        private val closedStdin = OutputStream.nullOutputStream()

        override fun getOutputStream(): OutputStream = closedStdin
        override fun getInputStream(): InputStream = outBytes
        override fun getErrorStream(): InputStream = errBytes
        override fun waitFor(): Int = exitCode
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = true
        override fun exitValue(): Int = exitCode
        override fun destroy() = Unit
        override fun isAlive(): Boolean = false
    }

    private class PipeBackedFakeProcess(
        private val fakePid: Long,
        private val exitOnDestroy: Boolean = false,
    ) : Process() {
        private val stdoutPipeOut = PipedOutputStream()
        private val stdoutPipeIn = PipedInputStream(stdoutPipeOut, 8192)
        private val stderrPipeOut = PipedOutputStream()
        private val stderrPipeIn = PipedInputStream(stderrPipeOut, 8192)
        private val stdinBuffer = StringBuilder()
        private val exitLatch = CountDownLatch(1)

        @Volatile
        private var exitCodeValue: Int = -1
        val stdinClosed = AtomicBoolean(false)
        val destroyCalled = AtomicBoolean(false)

        private val stdinStream = object : OutputStream() {
            override fun write(b: Int) {
                if (stdinClosed.get()) throw IOException("Stream closed")
                synchronized(stdinBuffer) {
                    stdinBuffer.append(b.toChar())
                }
            }

            override fun write(b: ByteArray, off: Int, len: Int) {
                if (stdinClosed.get()) throw IOException("Stream closed")
                synchronized(stdinBuffer) {
                    stdinBuffer.append(String(b, off, len, StandardCharsets.UTF_8))
                }
            }

            override fun close() {
                stdinClosed.set(true)
            }
        }

        fun emitStdout(line: String) {
            stdoutPipeOut.write((line + "\n").toByteArray(StandardCharsets.UTF_8))
            stdoutPipeOut.flush()
        }

        fun emitStderr(line: String) {
            stderrPipeOut.write((line + "\n").toByteArray(StandardCharsets.UTF_8))
            stderrPipeOut.flush()
        }

        fun finishWithExit(code: Int) {
            exitCodeValue = code
            runCatching { stdoutPipeOut.close() }
            runCatching { stderrPipeOut.close() }
            exitLatch.countDown()
        }

        fun capturedStdinText(): String = synchronized(stdinBuffer) { stdinBuffer.toString() }

        fun pid(): Long = fakePid
        override fun getOutputStream(): OutputStream = stdinStream
        override fun getInputStream(): InputStream = stdoutPipeIn
        override fun getErrorStream(): InputStream = stderrPipeIn

        override fun waitFor(): Int {
            exitLatch.await()
            return exitCodeValue
        }

        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = exitLatch.await(timeout, unit)

        override fun exitValue(): Int {
            if (exitLatch.count > 0) throw IllegalThreadStateException("Process still running")
            return exitCodeValue
        }

        override fun isAlive(): Boolean = exitLatch.count > 0

        override fun destroy() {
            destroyCalled.set(true)
            if (exitOnDestroy) {
                finishWithExit(143)
            }
        }

        override fun destroyForcibly(): Process {
            destroyCalled.set(true)
            finishWithExit(137)
            return this
        }
    }
}
