package com.agymobile.ui.components

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeCloudLinuxConfigTest {

    @Test
    fun `buildRemoteAgentArgs sets argv0 to binaryPath and passes --remote-agent`() {
        val binary = "/data/app/~~abc/com.agymobile/lib/arm64/libagy.so"
        val args = buildRemoteAgentArgs("  $binary  ")

        assertArrayEquals(arrayOf(binary, "--remote-agent"), args)
        assertEquals(binary, args[0])
        assertEquals("--remote-agent", args[1])
    }

    @Test(expected = IllegalArgumentException::class)
    fun `buildRemoteAgentArgs rejects blank binaryPath`() {
        buildRemoteAgentArgs("   ")
    }

    @Test
    fun `buildRemoteAgentEnv includes required PTY and sandbox variables without leaking empty proxies`() {
        val envArray = buildRemoteAgentEnv(
            homeDir = "/data/user/0/com.agymobile/files/agy-home",
            tmpDir = "/data/user/0/com.agymobile/cache/agy-tmp",
            proxyUrl = "   ",
            noProxy = null,
            extraEnv = mapOf(
                "EMPTY_VAR" to "",
                "BLANK_VAR" to "   ",
                "CUSTOM_FLAG" to "1",
            ),
        )

        val envMap = envArray.associate { entry ->
            val idx = entry.indexOf('=')
            entry.substring(0, idx) to entry.substring(idx + 1)
        }

        assertEquals("/data/user/0/com.agymobile/files/agy-home", envMap["HOME"])
        assertEquals("/data/user/0/com.agymobile/files/agy-home/.config", envMap["XDG_CONFIG_HOME"])
        assertEquals("/data/user/0/com.agymobile/cache/agy-tmp", envMap["TMPDIR"])
        assertEquals("xterm-256color", envMap["TERM"])
        assertEquals("truecolor", envMap["COLORTERM"])
        assertEquals("en_US.UTF-8", envMap["LANG"])
        assertEquals("1", envMap["CUSTOM_FLAG"])

        assertFalse(envMap.containsKey("HTTP_PROXY"))
        assertFalse(envMap.containsKey("HTTPS_PROXY"))
        assertFalse(envMap.containsKey("http_proxy"))
        assertFalse(envMap.containsKey("https_proxy"))
        assertFalse(envMap.containsKey("NO_PROXY"))
        assertFalse(envMap.containsKey("EMPTY_VAR"))
        assertFalse(envMap.containsKey("BLANK_VAR"))
        assertTrue(envArray.none { it.endsWith("=") })
    }

    @Test
    fun `buildRemoteAgentEnv passes through non-blank proxy and NO_PROXY variables`() {
        val envMap = buildRemoteAgentEnvMap(
            homeDir = "/data/user/0/com.agymobile/files/agy-home/",
            tmpDir = "/data/user/0/com.agymobile/cache/agy-tmp/",
            proxyUrl = " http://127.0.0.1:7890 ",
            noProxy = " localhost,127.0.0.1 ",
        )

        assertEquals("/data/user/0/com.agymobile/files/agy-home", envMap["HOME"])
        assertEquals("/data/user/0/com.agymobile/files/agy-home/.config", envMap["XDG_CONFIG_HOME"])
        assertEquals("http://127.0.0.1:7890", envMap["HTTP_PROXY"])
        assertEquals("http://127.0.0.1:7890", envMap["HTTPS_PROXY"])
        assertEquals("http://127.0.0.1:7890", envMap["http_proxy"])
        assertEquals("http://127.0.0.1:7890", envMap["https_proxy"])
        assertEquals("localhost,127.0.0.1", envMap["NO_PROXY"])
        assertEquals("localhost,127.0.0.1", envMap["no_proxy"])

        val envArray = toRemoteAgentEnvArray(envMap + mapOf("SHOULD_SKIP" to "  "))
        assertFalse(envArray.any { it.startsWith("SHOULD_SKIP=") })
        assertTrue(envArray.contains("TERM=xterm-256color"))
        assertTrue(envArray.contains("HTTP_PROXY=http://127.0.0.1:7890"))
    }

    @Test
    fun `MOBILE_TERMINAL_KEYS includes left and right arrows with standard ANSI escape sequences`() {
        val labels = MOBILE_TERMINAL_KEYS.map { it.label }
        assertEquals(
            listOf("Esc", "Tab", "←", "↑", "↓", "→", "Ctrl+C", "Enter"),
            labels,
        )

        val keyMap = MOBILE_TERMINAL_KEYS.associate { it.label to it.sequence }
        assertEquals("\u001B", keyMap["Esc"])
        assertEquals("\t", keyMap["Tab"])
        assertEquals("\u001B[D", keyMap["←"])
        assertEquals("\u001B[A", keyMap["↑"])
        assertEquals("\u001B[B", keyMap["↓"])
        assertEquals("\u001B[C", keyMap["→"])
        assertEquals("\u0003", keyMap["Ctrl+C"])
        assertEquals("\r", keyMap["Enter"])
    }
}
