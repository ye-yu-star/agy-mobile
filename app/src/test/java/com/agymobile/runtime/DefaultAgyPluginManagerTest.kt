package com.agymobile.runtime

import com.agymobile.contract.AgyProcessConfig
import com.agymobile.contract.AgyProcessManager
import com.agymobile.contract.AgyProcessState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DefaultAgyPluginManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var config: AgyProcessConfig

    private fun baseConfig(): AgyProcessConfig {
        if (::config.isInitialized) return config
        config = AgyProcessConfig(
            workspaceRoot = tempFolder.newFolder("ws").absolutePath,
            homeDir = tempFolder.newFolder("home").absolutePath,
            tmpDir = tempFolder.newFolder("tmp").absolutePath,
        )
        return config
    }

    private fun managerReturning(
        results: MutableList<Result<String>>,
    ): Pair<DefaultAgyPluginManager, RecordingPluginProcessManager> {
        val proc = RecordingPluginProcessManager(results)
        val manager = DefaultAgyPluginManager(
            processManager = proc,
            processConfigProvider = { baseConfig() },
        )
        return manager to proc
    }

    @Test
    fun `parses bare JSON array plugin list`() {
        val raw = """
            [
              {"name":"plugin-a","version":"1.2.0","enabled":true},
              {"name":"plugin-b","enabled":false,"description":"B plugin"}
            ]
        """.trimIndent()

        val plugins = AgyPluginJsonParser.parse(raw)

        assertEquals(2, plugins.size)
        assertEquals("plugin-a", plugins[0].name)
        assertEquals("1.2.0", plugins[0].version)
        assertTrue(plugins[0].enabled)
        assertEquals("plugin-b", plugins[1].name)
        assertFalse(plugins[1].enabled)
        assertEquals("B plugin", plugins[1].description)
    }

    @Test
    fun `parses plugins wrapped object and is_enabled spelling`() {
        val raw = """
            {"plugins":[{"name":"wrapped","is_enabled":true,"installed":false}]}
        """.trimIndent()

        val plugins = AgyPluginJsonParser.parse(raw)
        assertEquals(1, plugins.size)
        assertEquals("wrapped", plugins[0].name)
        assertTrue(plugins[0].enabled)
        assertFalse(plugins[0].installed)
    }

    @Test
    fun `parses NDJSON lines one plugin per line`() {
        val raw = """
            {"name":"ndjson-a","enabled":true}
            {"name":"ndjson-b","enabled":false}
        """.trimIndent()

        val plugins = AgyPluginJsonParser.parse(raw)
        assertEquals(2, plugins.size)
        assertEquals("ndjson-a", plugins[0].name)
        assertEquals("ndjson-b", plugins[1].name)
    }

    @Test
    fun `parse returns empty for blank output and throws for malformed json`() {
        assertTrue(AgyPluginJsonParser.parse("").isEmpty())
        assertTrue(AgyPluginJsonParser.parse("   \n  ").isEmpty())

        val thrown = runCatching { AgyPluginJsonParser.parse("not-json at all") }
        assertTrue(thrown.isFailure)
        assertTrue(thrown.exceptionOrNull() is AgyPluginException)
    }

    @Test
    fun `listPlugins invokes plugin list --json and parses result`() = runTest {
        val (manager, proc) = managerReturning(
            mutableListOf(
                Result.success("""[{"name":"p1","enabled":true}]"""),
            ),
        )

        val result = manager.listPlugins()
        assertTrue(result.isSuccess)
        assertEquals("p1", result.getOrThrow().first().name)

        val invocation = proc.oneShotInvocations.first()
        assertEquals(listOf("plugin", "list", "--json"), invocation.second)
    }

    @Test
    fun `enable disable install and uninstall construct correct commands`() = runTest {
        val (manager, proc) = managerReturning(
            MutableList(4) { Result.success("") },
        )

        assertTrue(manager.enablePlugin("p1").isSuccess)
        assertTrue(manager.disablePlugin("p1").isSuccess)
        assertTrue(manager.installPlugin("git+https://example.com/plugin.git").isSuccess)
        assertTrue(manager.uninstallPlugin("p1").isSuccess)

        val argLists = proc.oneShotInvocations.map { it.second }
        assertEquals(listOf("plugin", "enable", "p1"), argLists[0])
        assertEquals(listOf("plugin", "disable", "p1"), argLists[1])
        assertEquals(listOf("plugin", "install", "git+https://example.com/plugin.git"), argLists[2])
        assertEquals(listOf("plugin", "uninstall", "p1"), argLists[3])
    }

    @Test
    fun `missing binary surfaces safe degradation hint`() = runTest {
        val (manager, _) = managerReturning(
            mutableListOf(
                Result.failure(AgyBinaryException("missing libagy.so")),
            ),
        )

        val result = manager.listPlugins()
        assertTrue(result.isFailure)
        val err = result.exceptionOrNull()
        assertTrue(err is AgyPluginException)
        assertTrue((err as AgyPluginException).message.orEmpty().contains("unavailable"))
    }

    @Test
    fun `malformed plugin output surfaces parse error as plugin exception`() = runTest {
        val (manager, _) = managerReturning(
            mutableListOf(Result.success("definitely-not-json")),
        )

        val result = manager.listPlugins()
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is AgyPluginException)
    }

    private class RecordingPluginProcessManager(
        private val oneShotResults: MutableList<Result<String>>,
    ) : AgyProcessManager {
        private val _state = MutableStateFlow<AgyProcessState>(AgyProcessState.Idle)
        override val state: StateFlow<AgyProcessState> = _state.asStateFlow()

        override val stdoutLines: Flow<String> = kotlinx.coroutines.flow.emptyFlow()
        override val stderrLines: Flow<String> = kotlinx.coroutines.flow.emptyFlow()

        val oneShotInvocations = mutableListOf<Pair<AgyProcessConfig, List<String>>>()

        override suspend fun startSession(config: AgyProcessConfig): Result<Unit> = Result.success(Unit)
        override suspend fun writeStdinLine(ndjsonLine: String): Result<Unit> = Result.success(Unit)
        override suspend fun closeStdinAndWait(timeoutMs: Long): Result<Int> = Result.success(0)
        override suspend fun interruptTurn(): Result<Unit> = Result.success(Unit)
        override suspend fun terminate(): Result<Unit> = Result.success(Unit)

        override suspend fun runOneShot(config: AgyProcessConfig, args: List<String>): Result<String> {
            oneShotInvocations.add(config to args)
            return oneShotResults.removeAt(0)
        }
    }
}
