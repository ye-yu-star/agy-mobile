package com.agymobile.runtime

import com.agymobile.contract.AgyBinaryLocator
import com.agymobile.contract.DesktopParityDefaults
import com.agymobile.contract.EngineRuntimeStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class DefaultEngineRuntimeControllerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createSandbox(): WorkspaceSandboxManager {
        val filesDir = tempFolder.newFolder("files")
        val cacheDir = tempFolder.newFolder("cache")
        return WorkspaceSandboxManager(appFilesDir = filesDir, appCacheDir = cacheDir)
    }

    private fun createFakeBinaryFile(): File = tempFolder.newFile("libagy.so").apply {
        writeText("#!/bin/sh\n")
    }

    private fun createPassingBinaryLocator(binaryFile: File): AgyBinaryLocator =
        DefaultAgyBinaryLocator(
            explicitBinaryPath = binaryFile.absolutePath,
            accessChecker = object : BinaryAccessChecker {
                override fun exists(file: File): Boolean = file.exists()
                override fun isRegularFile(file: File): Boolean = file.isFile
                override fun canRead(file: File): Boolean = true
                override fun canExecute(file: File): Boolean = true
            },
        )

    @Test
    fun `restartEngine transitions STOPPED to STARTING to READY and invokes restart callback`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sandbox = createSandbox()
        val binaryFile = createFakeBinaryFile()
        var callbackCount = 0
        val observedStatuses = mutableListOf<EngineRuntimeStatus>()

        lateinit var controller: DefaultEngineRuntimeController
        controller = DefaultEngineRuntimeController(
            binaryLocator = createPassingBinaryLocator(binaryFile),
            sandboxManager = sandbox,
            onRestartSession = {
                callbackCount++
                observedStatuses += controller.statusFlow.value
            },
            ioDispatcher = dispatcher,
        )

        assertEquals(EngineRuntimeStatus.STOPPED, controller.statusFlow.value)

        val result = controller.restartEngine()

        assertTrue("Expected restartEngine success, got $result", result.isSuccess)
        assertEquals(1, callbackCount)
        assertEquals(listOf(EngineRuntimeStatus.STARTING), observedStatuses)
        assertEquals(EngineRuntimeStatus.READY, controller.statusFlow.value)
        assertTrue(controller.terminalLinesFlow.value.any { it.text.contains("引擎已就绪") })
    }

    @Test
    fun `restartEngine transitions to ERROR when binary is missing or not executable`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sandbox = createSandbox()
        val missingPath = File(tempFolder.root, "missing-libagy.so").absolutePath
        val failingLocator = DefaultAgyBinaryLocator(explicitBinaryPath = missingPath)

        val controller = DefaultEngineRuntimeController(
            binaryLocator = failingLocator,
            sandboxManager = sandbox,
            ioDispatcher = dispatcher,
        )

        val result = controller.restartEngine()

        assertTrue(result.isFailure)
        assertEquals(EngineRuntimeStatus.ERROR, controller.statusFlow.value)
        assertTrue(controller.terminalLinesFlow.value.any { it.isError })
    }

    @Test
    fun `terminal log ring buffer enforces 500 line cap with unique UUIDs and clears cleanly`() = runTest {
        val sandbox = createSandbox()
        val binaryFile = createFakeBinaryFile()
        val controller = DefaultEngineRuntimeController(
            binaryLocator = createPassingBinaryLocator(binaryFile),
            sandboxManager = sandbox,
        )

        for (i in 1..620) {
            controller.appendLog("line-$i", isError = (i % 10 == 0))
        }

        val lines = controller.terminalLinesFlow.value
        assertEquals(DefaultEngineRuntimeController.DEFAULT_MAX_TERMINAL_LINES, lines.size)
        assertEquals("line-121", lines.first().text)
        assertEquals("line-620", lines.last().text)
        assertEquals(
            "Every terminal line must have a unique UUID key",
            lines.size,
            lines.map { it.id }.toSet().size,
        )

        controller.clearTerminalLogs()
        assertTrue(controller.terminalLinesFlow.value.isEmpty())
    }

    @Test
    fun `runTerminalCommand blocks empty shell chaining traversal and unsupported remote-agent print`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sandbox = createSandbox()
        val workspaceDir = tempFolder.newFolder("ws-guard")
        sandbox.createOrSelectWorkspace("Guard", workspaceDir.absolutePath).getOrThrow()

        val binaryFile = createFakeBinaryFile()
        var executorInvocations = 0
        val mockExecutor = EngineCommandExecutor { _, _, _, _ ->
            executorInvocations++
            Result.success(EngineCommandResult(0, "should-not-run"))
        }

        val controller = DefaultEngineRuntimeController(
            binaryLocator = createPassingBinaryLocator(binaryFile),
            sandboxManager = sandbox,
            commandExecutor = mockExecutor,
            ioDispatcher = dispatcher,
        )

        // 1. Blank command
        assertTrue(controller.runTerminalCommand("   ").isFailure)

        // 2. Shell chaining / injection
        assertTrue(controller.runTerminalCommand("ls; rm -rf /").isFailure)
        assertTrue(controller.runTerminalCommand("agy --version && whoami").isFailure)

        // 3. Disallowed destructive command
        assertTrue(controller.runTerminalCommand("rm -rf foo").isFailure)

        // 4. Path traversal in read-only command
        assertTrue(controller.runTerminalCommand("cat ../secret.txt").isFailure)

        // 5. Unsupported `--remote-agent --print` must warn with official web portal URL
        val remotePrintResult = controller.runTerminalCommand("agy --remote-agent --print \"hello\"")
        assertTrue(remotePrintResult.isFailure)
        val errorMsg = remotePrintResult.exceptionOrNull()?.message.orEmpty()
        assertTrue(
            "Expected hint pointing to ${DesktopParityDefaults.OFFICIAL_REMOTE_AGENT_URL}, got: $errorMsg",
            errorMsg.contains(DesktopParityDefaults.OFFICIAL_REMOTE_AGENT_URL),
        )
        assertTrue(
            controller.terminalLinesFlow.value.any {
                it.isError && it.text.contains(DesktopParityDefaults.OFFICIAL_REMOTE_AGENT_URL)
            },
        )

        assertEquals("Blocked commands must never reach executor", 0, executorInvocations)
    }

    @Test
    fun `runTerminalCommand executes agy shortcuts and safe sandbox readonly commands and streams logs`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sandbox = createSandbox()
        val workspaceDir = tempFolder.newFolder("ws-exec")
        File(workspaceDir, "README.md").writeText("# Hello")
        sandbox.createOrSelectWorkspace("Exec", workspaceDir.absolutePath).getOrThrow()

        val binaryFile = createFakeBinaryFile()
        val capturedCommands = mutableListOf<List<String>>()
        val mockExecutor = EngineCommandExecutor { command, _, _, _ ->
            capturedCommands += command
            when {
                command.contains("--version") ->
                    Result.success(EngineCommandResult(0, stdout = "agy 2.0.14-android\n"))
                command.contains("plugin") ->
                    Result.success(EngineCommandResult(0, stdout = "[{\"name\":\"demo\"}]", stderr = "warn: offline cache\n"))
                else ->
                    Result.success(EngineCommandResult(0, stdout = "# Hello\n"))
            }
        }

        val controller = DefaultEngineRuntimeController(
            binaryLocator = createPassingBinaryLocator(binaryFile),
            sandboxManager = sandbox,
            commandExecutor = mockExecutor,
            ioDispatcher = dispatcher,
        )

        val versionRes = controller.runTerminalCommand("agy --version")
        assertTrue(versionRes.isSuccess)
        assertEquals("agy 2.0.14-android", versionRes.getOrThrow())
        assertEquals(listOf(binaryFile.absolutePath, "--version"), capturedCommands[0])

        val pluginRes = controller.runTerminalCommand("agy plugin list --json")
        assertTrue(pluginRes.isSuccess)
        assertEquals(listOf(binaryFile.absolutePath, "plugin", "list", "--json"), capturedCommands[1])

        val catRes = controller.runTerminalCommand("cat README.md")
        assertTrue(catRes.isSuccess)
        assertEquals(listOf("cat", "README.md"), capturedCommands[2])

        val logs = controller.terminalLinesFlow.value
        assertTrue(logs.any { !it.isError && it.text.contains("agy 2.0.14-android") })
        assertTrue(logs.any { it.isError && it.text.contains("warn: offline cache") })
        assertEquals(EngineRuntimeStatus.READY, controller.statusFlow.value)
    }

    @Test
    fun `remote control lifecycle start status stop sanitizes device name and parses connect url`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sandbox = createSandbox()
        val binaryFile = createFakeBinaryFile()
        val capturedCommands = mutableListOf<List<String>>()

        val mockExecutor = EngineCommandExecutor { command, _, _, _ ->
            capturedCommands += command
            val sub = command.getOrNull(2)
            when (sub) {
                "start" -> Result.success(
                    EngineCommandResult(
                        exitCode = 0,
                        stdout = "\u001B[32mRemote control started\u001B[0m\nConnect at https://antigravity.google.com/remote/dev-42?mode=mobile.\n",
                    ),
                )

                "status" -> Result.success(
                    EngineCommandResult(
                        exitCode = 0,
                        stdout = "Status: running\nName: Pixel-9-Pro\nURL: https://antigravity.google.com/remote/dev-42\n",
                    ),
                )

                "stop" -> Result.success(
                    EngineCommandResult(
                        exitCode = 0,
                        stdout = "Remote control stopped.\n",
                    ),
                )

                else -> Result.success(EngineCommandResult(1, stderr = "unknown"))
            }
        }

        val controller = DefaultEngineRuntimeController(
            binaryLocator = createPassingBinaryLocator(binaryFile),
            sandboxManager = sandbox,
            commandExecutor = mockExecutor,
            ioDispatcher = dispatcher,
        )

        val startRes = controller.startRemoteControl("  Pixel 9 Pro!!  ")
        assertTrue(startRes.isSuccess)
        val started = startRes.getOrThrow()
        assertTrue(started.isRunning)
        assertEquals("Pixel-9-Pro", started.instanceName)
        assertEquals("https://antigravity.google.com/remote/dev-42?mode=mobile", started.connectUrl)
        assertEquals(
            listOf(binaryFile.absolutePath, "remote-control", "start", "--name", "Pixel-9-Pro"),
            capturedCommands[0],
        )
        assertEquals(started, controller.remoteControlFlow.value)

        val refreshed = controller.refreshRemoteControlStatus()
        assertTrue(refreshed.isRunning)
        assertEquals("Pixel-9-Pro", refreshed.instanceName)
        assertEquals("https://antigravity.google.com/remote/dev-42", refreshed.connectUrl)

        val stopRes = controller.stopRemoteControl()
        assertTrue(stopRes.isSuccess)
        val stopped = stopRes.getOrThrow()
        assertFalse(stopped.isRunning)
        assertNull(stopped.connectUrl)
        assertEquals("已停止", stopped.statusText)
        assertEquals(stopped, controller.remoteControlFlow.value)
    }

    @Test
    fun `refreshRemoteControlStatus handles stopped daemon output cleanly`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sandbox = createSandbox()
        val binaryFile = createFakeBinaryFile()

        val mockExecutor = EngineCommandExecutor { _, _, _, _ ->
            Result.success(
                EngineCommandResult(
                    exitCode = 0,
                    stdout = "Remote control is not running.\n",
                ),
            )
        }

        val controller = DefaultEngineRuntimeController(
            binaryLocator = createPassingBinaryLocator(binaryFile),
            sandboxManager = sandbox,
            commandExecutor = mockExecutor,
            ioDispatcher = dispatcher,
        )

        val state = controller.refreshRemoteControlStatus()
        assertFalse(state.isRunning)
        assertNull(state.connectUrl)
        assertEquals("未启动", state.statusText)
    }
}
