package com.agymobile.runtime

import com.agymobile.contract.AgyBinaryLocator
import com.agymobile.contract.IsolationPaths
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AgyMcpAutoRegistrarTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `registerDeviceMcp invokes mcp add with exact flags, isolated env, writes rules file, and updates state`() = runBlocking {
        val homeDir = tempFolder.newFolder("agy-home")
        val tmpDir = tempFolder.newFolder("agy-tmp")
        val geminiDir = File(homeDir, ".gemini")
        val capturedSpecs = mutableListOf<AgyCliCommandSpec>()

        val registrar = AgyMcpAutoRegistrar(
            binaryLocator = fakeLocator("/data/app/arm64/libagy.so"),
            isolationPathsProvider = {
                IsolationPaths(
                    homeDir = homeDir.absolutePath,
                    tmpDir = tmpDir.absolutePath,
                    geminiDir = geminiDir.absolutePath,
                    appDataDir = "antigravity-cli",
                    logsDir = File(geminiDir, "antigravity-cli/logs").absolutePath,
                )
            },
            commandExecutor = { spec ->
                capturedSpecs += spec
                Result.success(AgyCliCommandOutput(exitCode = 0, stdout = "Added MCP server android-device"))
            },
            parentEnvProvider = { mapOf("PATH" to "/system/bin", "HOME" to "/should/not/leak") },
            clockMs = { 123_456L },
        )

        val token = "a".repeat(64)
        val url = "http://127.0.0.1:41234/mcp"
        val res = registrar.registerDeviceMcp(endpointUrl = url, bearerToken = token)
        assertTrue(res.isSuccess)

        assertEquals(1, capturedSpecs.size)
        val spec = capturedSpecs.single()
        assertEquals("/data/app/arm64/libagy.so", spec.binaryPath)
        assertEquals(
            listOf(
                "mcp",
                "add",
                "--type",
                "http",
                "--header",
                "Authorization: Bearer $token",
                "android-device",
                url,
            ),
            spec.args,
        )
        assertEquals(homeDir.absolutePath, spec.environment["HOME"])
        assertEquals(tmpDir.absolutePath, spec.environment["TMPDIR"])
        assertEquals(File(homeDir, ".config").absolutePath, spec.environment["XDG_CONFIG_HOME"])
        assertEquals("/system/bin", spec.environment["PATH"])

        // Rules file written with PICK -> ACT -> VERIFY -> RETRY and all 15 tools
        val rulesFile = registrar.deviceRulesFile
        assertTrue(rulesFile.isFile)
        val rulesContent = rulesFile.readText(Charsets.UTF_8)
        assertTrue(rulesContent.contains("PICK → ACT → VERIFY → RETRY"))
        val expectedTools = listOf(
            "device_context",
            "device_screenshot",
            "device_get_ui_tree",
            "device_tap",
            "device_tap_text",
            "device_long_press",
            "device_double_tap",
            "device_swipe",
            "device_scroll_find",
            "device_wait_for",
            "device_input_text",
            "device_global_action",
            "device_clipboard",
            "device_list_apps",
            "device_launch_app",
        )
        for (tool in expectedTools) {
            assertTrue("Expected rule markdown to mention $tool", rulesContent.contains(tool))
        }

        val state = registrar.registrationStateFlow.value
        assertTrue(state.deviceMcpRegistered)
        assertFalse(state.sshMcpRegistered)
        assertEquals(123_456L, state.lastSyncAtMs)

        // Unregister removes rule file & executes mcp remove
        val removeRes = registrar.unregisterDeviceMcp()
        assertTrue(removeRes.isSuccess)
        assertEquals(listOf("mcp", "remove", "android-device"), capturedSpecs.last().args)
        assertFalse(rulesFile.exists())
        assertFalse(registrar.registrationStateFlow.value.deviceMcpRegistered)
    }

    @Test
    fun `failure during mcp add skips rules file creation and redacts Bearer token in lastSyncMessage`() = runBlocking {
        val homeDir = tempFolder.newFolder("agy-home-fail")
        val tmpDir = tempFolder.newFolder("agy-tmp-fail")
        val geminiDir = File(homeDir, ".gemini")
        val secretToken = "deadbeef".repeat(8)

        val registrar = AgyMcpAutoRegistrar(
            binaryLocator = fakeLocator("/data/app/arm64/libagy.so"),
            isolationPathsProvider = {
                IsolationPaths(
                    homeDir = homeDir.absolutePath,
                    tmpDir = tmpDir.absolutePath,
                    geminiDir = geminiDir.absolutePath,
                    appDataDir = "antigravity-cli",
                    logsDir = File(geminiDir, "antigravity-cli/logs").absolutePath,
                )
            },
            commandExecutor = {
                Result.success(
                    AgyCliCommandOutput(
                        exitCode = 1,
                        stdout = "",
                        stderr = "Error with header Authorization: Bearer $secretToken",
                    ),
                )
            },
        )

        val res = registrar.registerDeviceMcp("http://127.0.0.1:9999/mcp", secretToken)
        assertTrue(res.isFailure)
        assertFalse(registrar.deviceRulesFile.exists())
        assertFalse(registrar.registrationStateFlow.value.deviceMcpRegistered)
        assertFalse(registrar.registrationStateFlow.value.lastSyncMessage.contains(secretToken))
        assertTrue(registrar.registrationStateFlow.value.lastSyncMessage.contains("[REDACTED]"))
    }

    @Test
    fun `listMcpServers parses tabular agy mcp list output and updates device and ssh states`() = runBlocking {
        val homeDir = tempFolder.newFolder("agy-home-list")
        val tmpDir = tempFolder.newFolder("agy-tmp-list")
        val geminiDir = File(homeDir, ".gemini")

        val tableOutput = """
            NAME            TYPE   STATUS    COMMAND/URL
            android-device  http   enabled   http://127.0.0.1:45123/mcp
            android-ssh     http   enabled   http://127.0.0.1:45124/mcp
            orca            stdio  disabled  python orca_mcp.py
        """.trimIndent()

        val registrar = AgyMcpAutoRegistrar(
            binaryLocator = fakeLocator("/data/app/arm64/libagy.so"),
            isolationPathsProvider = {
                IsolationPaths(
                    homeDir = homeDir.absolutePath,
                    tmpDir = tmpDir.absolutePath,
                    geminiDir = geminiDir.absolutePath,
                    appDataDir = "antigravity-cli",
                    logsDir = File(geminiDir, "antigravity-cli/logs").absolutePath,
                )
            },
            commandExecutor = { spec ->
                assertEquals(listOf("mcp", "list"), spec.args)
                Result.success(AgyCliCommandOutput(exitCode = 0, stdout = tableOutput))
            },
        )

        val entries = registrar.listMcpServers().getOrThrow()
        assertEquals(3, entries.size)
        assertEquals("android-device", entries[0].name)
        assertEquals("http", entries[0].type)
        assertEquals("enabled", entries[0].status)
        assertEquals("http://127.0.0.1:45123/mcp", entries[0].target)

        assertTrue(registrar.registrationStateFlow.value.deviceMcpRegistered)
        assertTrue(registrar.registrationStateFlow.value.sshMcpRegistered)

        // Empty output & JSON fallback parsing
        assertTrue(AgyMcpAutoRegistrar.parseMcpListOutput("No MCP servers configured.\n").isEmpty())
        val jsonParsed = AgyMcpAutoRegistrar.parseMcpListOutput(
            """{"servers":[{"name":"android-device","type":"http","status":"enabled","url":"http://127.0.0.1:8080/mcp"}]}""",
        )
        assertEquals(1, jsonParsed.size)
        assertEquals("android-device", jsonParsed.single().name)
    }

    private fun fakeLocator(path: String): AgyBinaryLocator = object : AgyBinaryLocator {
        override fun resolveBinaryPath(): Result<String> = Result.success(path)
    }
}
