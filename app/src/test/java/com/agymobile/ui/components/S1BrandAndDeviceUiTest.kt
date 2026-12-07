package com.agymobile.ui.components

import com.agymobile.R
import com.agymobile.ui.screen.DEFAULT_DEVICE_MCP_TOOL_COUNT
import com.agymobile.ui.screen.DEVICE_MCP_TOOL_CATALOG
import com.agymobile.ui.screen.DeviceControlUiState
import com.agymobile.ui.screen.DeviceToolGroup
import com.agymobile.ui.screen.McpMountStatusBadge
import com.agymobile.ui.screen.groupedDeviceMcpTools
import com.agymobile.ui.screen.resolveDeviceToolGroupTitleRes
import com.agymobile.ui.screen.resolveDisplayRegisteredToolCount
import com.agymobile.ui.screen.resolveMcpMountStatusBadge
import com.agymobile.ui.screen.resolveMcpMountStatusLabelRes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class S1BrandAndDeviceUiTest {

    private val localeDirs = listOf(
        "values",
        "values-zh-rCN",
        "values-zh-rTW",
        "values-ja",
    )

    @Test
    fun `all four locale strings xml set app_name to AGY Mobile and rebrand user-facing copy`() {
        for (dir in localeDirs) {
            val values = parseStrings(locateStringsFile(dir))
            assertEquals("$dir/app_name must be AGY Mobile", "AGY Mobile", values["app_name"])

            val placeholderTitle = values.getValue("empty_placeholder_title")
            assertTrue(
                "$dir/empty_placeholder_title must contain AGY Mobile",
                placeholderTitle.contains("AGY Mobile"),
            )
            assertFalse(
                "$dir/empty_placeholder_title must not contain agy-mobile",
                placeholderTitle.contains("agy-mobile", ignoreCase = true),
            )

            val floatingOrbDesc = values.getValue("floating_orb_desc")
            assertTrue(
                "$dir/floating_orb_desc must contain AGY Mobile",
                floatingOrbDesc.contains("AGY Mobile"),
            )
            assertFalse(
                "$dir/floating_orb_desc must not contain agy-mobile",
                floatingOrbDesc.contains("agy-mobile", ignoreCase = true),
            )

            // Preserve technical binary, CLI, and specification references unchanged
            assertTrue(
                "$dir/engine_terminal_subtitle must keep libagy.so",
                values.getValue("engine_terminal_subtitle").contains("libagy.so"),
            )
            assertTrue(
                "$dir/local_engine_runtime must keep libagy.so",
                values.getValue("local_engine_runtime").contains("libagy.so"),
            )
            assertTrue(
                "$dir/engine_command_hint must keep agy --version",
                values.getValue("engine_command_hint").contains("agy --version"),
            )
            assertTrue(
                "$dir/pkce_desc must keep agy acp --login",
                values.getValue("pkce_desc").contains("agy acp --login"),
            )
            assertTrue(
                "$dir/trigger_pkce_login must keep agy acp --login",
                values.getValue("trigger_pkce_login").contains("agy acp --login"),
            )
            assertTrue(
                "$dir/github_install_desc must keep agy-market",
                values.getValue("github_install_desc").contains("agy-market"),
            )
        }
    }

    @Test
    fun `all four locale strings xml define identical non-empty s1 string keys`() {
        val referenceS1 = parseStrings(locateStringsFile("values"))
            .filterKeys { it.startsWith("s1_") }

        assertEquals("Expected 38 s1_* string keys in default locale", 38, referenceS1.size)
        for ((key, value) in referenceS1) {
            assertTrue("values/$key must not be blank", value.isNotBlank())
        }

        for (dir in listOf("values-zh-rCN", "values-zh-rTW", "values-ja")) {
            val localeS1 = parseStrings(locateStringsFile(dir))
                .filterKeys { it.startsWith("s1_") }
            assertEquals(
                "$dir s1_* key set must match default values/",
                referenceS1.keys,
                localeS1.keys,
            )
            for ((key, value) in localeS1) {
                assertTrue("$dir/$key must not be blank", value.isNotBlank())
            }
        }
    }

    @Test
    fun `device control ui state S1 defaults are backward compatible`() {
        val defaults = DeviceControlUiState()

        // Existing defaults preserved
        assertFalse(defaults.masterEnabled)
        assertFalse(defaults.allowShizuku)
        assertTrue(defaults.blockPasswordFields)
        assertTrue(defaults.requireConfirmHighRisk)
        assertEquals(30, defaults.maxActionsPerMinute)
        assertEquals(emptyList<String>(), defaults.blockedPackages)
        assertFalse(defaults.accessibilityConnected)
        assertFalse(defaults.shizukuAvailable)
        assertFalse(defaults.shizukuAuthorized)
        assertFalse(defaults.mcpServerRunning)
        assertNull(defaults.mcpEndpointUrl)
        assertFalse(defaults.emergencyStopped)

        // New S1 defaults
        assertTrue(defaults.showHandOverlay)
        assertTrue(defaults.autoRegisterMcp)
        assertFalse(defaults.registeredInAgyCli)
        assertEquals(15, defaults.registeredToolCount)
        assertEquals("", defaults.mcpSyncSummary)
        assertEquals("", defaults.lastSelfTestResult)
    }

    @Test
    fun `device mcp tool catalog exposes 15 unique tools across all three groups`() {
        assertEquals(DEFAULT_DEVICE_MCP_TOOL_COUNT, DEVICE_MCP_TOOL_CATALOG.size)
        assertEquals(15, DEVICE_MCP_TOOL_CATALOG.size)

        val toolIds = DEVICE_MCP_TOOL_CATALOG.map { it.toolId }
        assertEquals(15, toolIds.toSet().size)
        assertTrue(toolIds.all { it.startsWith("device_") })

        val labelResIds = DEVICE_MCP_TOOL_CATALOG.map { it.labelRes }
        assertEquals(15, labelResIds.toSet().size)

        val grouped = groupedDeviceMcpTools()
        assertEquals(
            listOf(
                DeviceToolGroup.PERCEPTION,
                DeviceToolGroup.GESTURE,
                DeviceToolGroup.APP_AND_CLIPBOARD,
            ),
            grouped.keys.toList(),
        )
        assertEquals(5, grouped.getValue(DeviceToolGroup.PERCEPTION).size)
        assertEquals(6, grouped.getValue(DeviceToolGroup.GESTURE).size)
        assertEquals(4, grouped.getValue(DeviceToolGroup.APP_AND_CLIPBOARD).size)
        assertEquals(15, grouped.values.sumOf { it.size })

        assertEquals(
            R.string.s1_tools_group_perception,
            resolveDeviceToolGroupTitleRes(DeviceToolGroup.PERCEPTION),
        )
        assertEquals(
            R.string.s1_tools_group_gesture,
            resolveDeviceToolGroupTitleRes(DeviceToolGroup.GESTURE),
        )
        assertEquals(
            R.string.s1_tools_group_app_clipboard,
            resolveDeviceToolGroupTitleRes(DeviceToolGroup.APP_AND_CLIPBOARD),
        )
    }

    @Test
    fun `mcp mount status badge and label mappings handle mounted unmounted and invalid tool counts`() {
        assertEquals(McpMountStatusBadge.MOUNTED, resolveMcpMountStatusBadge(registeredInAgyCli = true))
        assertEquals(McpMountStatusBadge.UNMOUNTED, resolveMcpMountStatusBadge(registeredInAgyCli = false))

        assertEquals(
            McpMountStatusBadge.MOUNTED,
            resolveMcpMountStatusBadge(DeviceControlUiState(registeredInAgyCli = true)),
        )
        assertEquals(
            McpMountStatusBadge.UNMOUNTED,
            resolveMcpMountStatusBadge(DeviceControlUiState(registeredInAgyCli = false)),
        )

        assertEquals(
            R.string.s1_mcp_badge_registered,
            resolveMcpMountStatusLabelRes(McpMountStatusBadge.MOUNTED),
        )
        assertEquals(
            R.string.s1_mcp_badge_unregistered,
            resolveMcpMountStatusLabelRes(McpMountStatusBadge.UNMOUNTED),
        )

        assertEquals(15, resolveDisplayRegisteredToolCount(15))
        assertEquals(7, resolveDisplayRegisteredToolCount(7))
        assertEquals(DEFAULT_DEVICE_MCP_TOOL_COUNT, resolveDisplayRegisteredToolCount(0))
        assertEquals(DEFAULT_DEVICE_MCP_TOOL_COUNT, resolveDisplayRegisteredToolCount(-1))
    }

    private fun locateStringsFile(dir: String): File {
        val candidates = listOf(
            File("src/main/res/$dir/strings.xml"),
            File("app/src/main/res/$dir/strings.xml"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Unable to find $dir/strings.xml from working dir ${File("").absolutePath}")
    }

    private fun parseStrings(file: File): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        for (line in file.readLines()) {
            if (!line.contains("<string ")) continue
            val nameStart = line.indexOf("name=\"")
            if (nameStart < 0) continue
            val keyStart = nameStart + "name=\"".length
            val keyEnd = line.indexOf('"', keyStart)
            if (keyEnd < 0) continue
            val key = line.substring(keyStart, keyEnd)
            val raw = line.substringAfter(">").substringBeforeLast("<").trim()
            val decoded = raw
                .replace("\\'", "'")
                .replace("\\\"", "\"")
                .replace("\\@", "@")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
            result[key] = decoded
        }
        return result
    }

    @Test
    fun `manifest declares explicit MainActivity app_name label and all settings_title use AGY Mobile`() {
        val manifestFile = listOf(
            File("src/main/AndroidManifest.xml"),
            File("app/src/main/AndroidManifest.xml"),
        ).firstOrNull { it.isFile }
            ?: error("Unable to locate AndroidManifest.xml from ${File("").absolutePath}")
        val manifestText = manifestFile.readText(Charsets.UTF_8)
        val activityIdx = manifestText.indexOf("android:name=\".MainActivity\"")
        assertTrue("AndroidManifest.xml must declare .MainActivity", activityIdx >= 0)
        val activityBlockEnd = manifestText.indexOf(">", activityIdx)
        val activityOpenTag = manifestText.substring(
            manifestText.lastIndexOf("<activity", activityIdx),
            activityBlockEnd + 1,
        )
        assertTrue(
            "MainActivity must explicitly declare android:label=\"@string/app_name\"",
            activityOpenTag.contains("android:label=\"@string/app_name\""),
        )

        for (dir in localeDirs) {
            val values = parseStrings(locateStringsFile(dir))
            val settingsTitle = values.getValue("settings_title")
            assertTrue(
                "$dir/settings_title must contain AGY Mobile (actual: $settingsTitle)",
                settingsTitle.contains("AGY Mobile"),
            )
            assertFalse(
                "$dir/settings_title must not contain Antigravity (actual: $settingsTitle)",
                settingsTitle.contains("Antigravity", ignoreCase = true),
            )
        }
    }
}
