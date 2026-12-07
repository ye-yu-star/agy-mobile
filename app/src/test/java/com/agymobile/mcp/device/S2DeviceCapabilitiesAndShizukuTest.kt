package com.agymobile.mcp.device

import com.agymobile.contract.DeviceCapabilityCategory
import com.agymobile.contract.DeviceCapabilityToggles
import com.agymobile.contract.DeviceUiNode
import com.agymobile.contract.McpToolCallRequest
import com.agymobile.contract.NotificationRecord
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit

class S2DeviceCapabilitiesAndShizukuTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `shizuku validator allows strict whitelist and rejects dangerous commands plus shell injection`() {
        val allowedCommands = listOf(
            "am start -n com.example/.MainActivity",
            "pm list packages",
            "dumpsys surfaceflinger",
            "screencap -p",
            "input tap 100 200",
            "cmd notification list",
            "settings get secure enabled_accessibility_services",
            "settings list system",
            "wm size",
            "getprop ro.build.version.sdk",
        )
        for (cmd in allowedCommands) {
            val res = ShizukuDeviceBridge.validateAndTokenizeCommand(cmd)
            assertTrue("Expected command '$cmd' to be allowed, got: ${res.exceptionOrNull()}", res.isSuccess)
        }

        val deniedCommands = listOf(
            "",
            "   ",
            "ls -la",
            "cat /proc/cpuinfo",
            "/system/bin/dumpsys battery",
            "settings put system screen_brightness 255",
            "settings delete global adb_enabled",
            "settings",
            "rm -rf /data",
            "dd if=/dev/zero of=/dev/null",
            "mkfs /dev/block/sda",
            "mkfs.ext4 /dev/null",
            "setenforce 0",
            "su -c id",
            "reboot",
            "chmod 777 /data/local/tmp",
            "chown root:root /data/local/tmp",
            "mount -o rw,remount /",
            "sh -c id",
            "dumpsys battery; rm -rf /",
            "pm list packages | grep com",
            "wm size && id",
            "getprop ro.product.model || id",
            "getprop \$(id)",
            "getprop `id`",
            "dumpsys battery &",
            "dumpsys\nrm -rf /",
            "am start \"unclosed",
        )
        for (cmd in deniedCommands) {
            val res = ShizukuDeviceBridge.validateAndTokenizeCommand(cmd)
            assertTrue("Expected command '$cmd' to be rejected", res.isFailure)
        }
    }

    @Test
    fun `shizuku bridge executes mock process, handles timeout, tapViaShizuku, and screencapViaShizuku`() {
        val cacheDir = tempFolder.newFolder("shizuku-cache")
        val invokedCommands = mutableListOf<List<String>>()
        val bridge = ShizukuDeviceBridge(
            context = null,
            authorizedOverride = { true },
            processLauncherOverride = ShizukuProcessLauncher { cmd ->
                invokedCommands += cmd.toList()
                when {
                    cmd.first() == "screencap" -> Result.success(
                        FakeProcess(
                            exitCode = 0,
                            stdoutBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3),
                        ),
                    )
                    cmd.first() == "getprop" -> Result.success(
                        FakeProcess(
                            exitCode = 0,
                            stdoutBytes = "34\n".toByteArray(Charsets.UTF_8),
                        ),
                    )
                    cmd.first() == "input" -> Result.success(FakeProcess(exitCode = 0))
                    cmd.first() == "dumpsys" -> Result.success(
                        FakeProcess(exitCode = 0, timedOut = true),
                    )
                    else -> Result.failure(IllegalStateException("Unexpected cmd"))
                }
            },
        )

        val propRes = bridge.execShellCommand("getprop ro.build.version.sdk").getOrThrow()
        assertEquals(0, propRes.exitCode)
        assertEquals("34\n", propRes.stdout)
        assertEquals(listOf("getprop", "ro.build.version.sdk"), propRes.command)

        assertTrue(bridge.tapViaShizuku(150, 260).isSuccess)
        assertEquals(listOf("input", "tap", "150", "260"), invokedCommands.last())
        assertTrue(bridge.tapViaShizuku(-1, 10).isFailure)

        val capRes = bridge.screencapViaShizuku(cacheDir).getOrThrow()
        assertTrue(File(capRes.filePath).isFile)
        assertEquals(7L, capRes.sizeBytes)

        val timeoutRes = bridge.execShellCommand("dumpsys battery", timeoutMs = 250L)
        assertTrue(timeoutRes.isFailure)

        // Unauthorized bridge must fail before calling launcher
        var launcherCalled = false
        val unauthBridge = ShizukuDeviceBridge(
            context = null,
            authorizedOverride = { false },
            processLauncherOverride = ShizukuProcessLauncher {
                launcherCalled = true
                Result.success(FakeProcess(exitCode = 0))
            },
        )
        assertTrue(unauthBridge.execShellCommand("wm size").isFailure)
        assertFalse(launcherCalled)
    }

    @Test
    fun `system control security validates uri schemes and volume streams`() {
        val safeUrls = listOf(
            "https://example.com/path?a=1",
            "http://127.0.0.1:8080/health",
            "tel:+8613800138000",
            "mailto:support@example.com",
            "geo:37.7749,-122.4194",
        )
        for (url in safeUrls) {
            assertTrue("Expected '$url' to be allowed", SystemControlSecurity.validateSafeUrlOrDeeplink(url).isSuccess)
        }

        val blockedUrls = listOf(
            "",
            "   ",
            "file:///etc/passwd",
            "content://settings/secure",
            "intent:#Intent;action=android.intent.action.MAIN;end",
            "javascript:alert(1)",
            "data:text/html,<script>alert(1)</script>",
            "adb://connect",
            "shizuku://exec",
            "https://",
            "https://example.com\nX-Injected: true",
        )
        for (url in blockedUrls) {
            assertTrue("Expected '$url' to be blocked", SystemControlSecurity.validateSafeUrlOrDeeplink(url).isFailure)
        }

        assertEquals("music", SystemControlSecurity.normalizeVolumeStream("media").getOrThrow())
        assertEquals("ring", SystemControlSecurity.normalizeVolumeStream("RING").getOrThrow())
        assertEquals("alarm", SystemControlSecurity.normalizeVolumeStream("alarm").getOrThrow())
        assertTrue(SystemControlSecurity.normalizeVolumeStream("voice_call").isFailure)
    }

    @Test
    fun `mcp server exposes 20 tools and enforces fail-closed independent DeviceCapabilityToggles`() = runTest {
        val dir = tempFolder.newFolder("s2-mcp-gating")
        val fakeExecutor = S2FakeDeviceActionExecutor()
        val server = RealAndroidDeviceMcpServer(
            store = DevicePolicyAndAuditStore(dir),
            executor = fakeExecutor,
            safetyGuard = DeviceSafetyGuard(clockMs = { 50_000L }),
            clockMs = { 50_000L },
        )

        // Default toggles are all false (fail-closed)
        assertEquals(20, server.tools.size)
        assertEquals(20, server.statusFlow.value.registeredToolCount)
        assertEquals(DeviceCapabilityToggles(), server.currentCapabilityToggles())

        // Enabling masterEnabled auto-enables S1 categories only; S2 categories remain fail-closed
        server.updatePolicy { it.copy(masterEnabled = true, allowShizuku = false) }
        val afterMaster = server.currentCapabilityToggles()
        assertTrue(afterMaster.screenControlEnabled)
        assertTrue(afterMaster.appsAndClipboardEnabled)
        assertFalse(afterMaster.notificationsEnabled)
        assertFalse(afterMaster.systemControlEnabled)
        assertFalse(afterMaster.shizukuShellEnabled)

        // 1. Notifications denied until NOTIFICATIONS toggle enabled
        val notifDenied = server.invokeTool(
            McpToolCallRequest("device_list_notifications", """{"maxCount":10}"""),
        )
        assertFalse(notifDenied.success)
        assertTrue(notifDenied.errorMessage.orEmpty().contains("NOTIFICATIONS"))

        server.setCapabilityEnabled(DeviceCapabilityCategory.NOTIFICATIONS, true)
        val notifAllowed = server.invokeTool(
            McpToolCallRequest("device_list_notifications", """{"maxCount":10}"""),
        )
        assertTrue(notifAllowed.success)
        val notifJson = json.parseToJsonElement(notifAllowed.outputJson!!).jsonObject
        // Blocked package (com.tencent.mm) filtered out automatically
        assertEquals(1, notifJson["count"]!!.jsonPrimitive.int)
        assertEquals(
            "com.example.chat",
            notifJson["notifications"]!!.jsonArray[0].jsonObject["packageName"]!!.jsonPrimitive.content,
        )

        // Reply redacts raw replyText in audit logs
        val replyOk = server.invokeTool(
            McpToolCallRequest(
                "device_reply_notification",
                """{"key":"k-safe","replyText":"super-private-reply-999"}""",
            ),
        )
        assertTrue(replyOk.success)
        assertTrue(
            server.auditLogsFlow.value.none {
                it.targetSummary.contains("super-private-reply-999") ||
                    it.resultSummary.contains("super-private-reply-999")
            },
        )

        // 2. System control denied until SYSTEM_CONTROL toggle enabled, and blocks unsafe URL schemes
        val sysDenied = server.invokeTool(
            McpToolCallRequest("device_system_control", """{"action":"volume_get"}"""),
        )
        assertFalse(sysDenied.success)

        server.setCapabilityEnabled(DeviceCapabilityCategory.SYSTEM_CONTROL, true)
        val badUrlRes = server.invokeTool(
            McpToolCallRequest(
                "device_system_control",
                """{"action":"open_url_or_deeplink","url":"file:///etc/hosts"}""",
            ),
        )
        assertFalse(badUrlRes.success)
        assertTrue(fakeExecutor.systemControlCalls.isEmpty())

        val volOk = server.invokeTool(
            McpToolCallRequest("device_system_control", """{"action":"volume_get","stream":"music"}"""),
        )
        assertTrue(volOk.success)
        assertEquals(listOf("volume_get"), fakeExecutor.systemControlCalls)

        // 3. Shizuku dual gating: requires BOTH shizukuShellEnabled AND policy.allowShizuku
        val shizukuToggleDenied = server.invokeTool(
            McpToolCallRequest("device_shizuku_exec", """{"command":"wm size"}"""),
        )
        assertFalse(shizukuToggleDenied.success)

        server.setCapabilityEnabled(DeviceCapabilityCategory.SHIZUKU_SHELL, true)
        val shizukuPolicyDenied = server.invokeTool(
            McpToolCallRequest("device_shizuku_exec", """{"command":"wm size"}"""),
        )
        assertFalse("Must stay denied while allowShizuku=false", shizukuPolicyDenied.success)

        server.updatePolicy { it.copy(allowShizuku = true) }
        val injectionDenied = server.invokeTool(
            McpToolCallRequest("device_shizuku_exec", """{"command":"wm size; rm -rf /"}"""),
        )
        assertFalse(injectionDenied.success)
        assertTrue(fakeExecutor.shizukuCommands.isEmpty())

        val shizukuOk = server.invokeTool(
            McpToolCallRequest("device_shizuku_exec", """{"command":"wm size"}"""),
        )
        assertTrue(shizukuOk.success)
        assertEquals(listOf("wm size"), fakeExecutor.shizukuCommands)

        val screencapOk = server.invokeTool(
            McpToolCallRequest("device_shizuku_screencap", """{}"""),
        )
        assertTrue(screencapOk.success)
        assertTrue(
            server.auditLogsFlow.value.none {
                it.resultSummary.contains("ZmFrZS1zaGl6dWt1LXBuZw==")
            },
        )

        // 4. Emergency stop immediately blocks S2 tools
        server.triggerEmergencyStop()
        assertFalse(
            server.invokeTool(McpToolCallRequest("device_system_control", """{"action":"brightness_get"}""")).success,
        )
        server.clearEmergencyStop()

        // 5. Cold reload preserves persisted capability toggles and explicit disablement
        server.setCapabilityEnabled(DeviceCapabilityCategory.SCREEN_CONTROL, false)
        val reloaded = RealAndroidDeviceMcpServer(
            store = DevicePolicyAndAuditStore(dir),
            executor = fakeExecutor,
            safetyGuard = DeviceSafetyGuard(clockMs = { 50_000L }),
            clockMs = { 50_000L },
        )
        val reloadedToggles = reloaded.currentCapabilityToggles()
        assertFalse(reloadedToggles.screenControlEnabled)
        assertTrue(reloadedToggles.notificationsEnabled)
        assertTrue(reloadedToggles.systemControlEnabled)
        assertTrue(reloadedToggles.shizukuShellEnabled)
    }

    private class FakeProcess(
        private val exitCode: Int,
        stdoutBytes: ByteArray = ByteArray(0),
        stderrBytes: ByteArray = ByteArray(0),
        private val timedOut: Boolean = false,
    ) : Process() {
        private val outStream = ByteArrayOutputStream()
        private val inStream = ByteArrayInputStream(stdoutBytes)
        private val errStream = ByteArrayInputStream(stderrBytes)

        override fun getOutputStream(): OutputStream = outStream
        override fun getInputStream(): InputStream = inStream
        override fun getErrorStream(): InputStream = errStream
        override fun waitFor(): Int = exitCode
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = !timedOut
        override fun exitValue(): Int = exitCode
        override fun destroy() {}
    }

    private class S2FakeDeviceActionExecutor : DeviceActionExecutor {
        val systemControlCalls = mutableListOf<String>()
        val shizukuCommands = mutableListOf<String>()

        override fun getUiTree(maxNodes: Int): Result<List<DeviceUiNode>> = Result.success(emptyList())
        override fun tap(x: Int, y: Int): Result<Unit> = Result.success(Unit)
        override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Result<Unit> = Result.success(Unit)
        override fun inputText(text: String): Result<Unit> = Result.success(Unit)
        override fun globalAction(actionName: String): Result<Unit> = Result.success(Unit)
        override fun launchApp(packageName: String, blockedPackages: Set<String>): Result<String> = Result.success("ok")
        override fun screenshot(): Result<String> = Result.success("ZmFrZQ==")
        override fun isNotificationListenerConnected(): Boolean = true

        override fun listNotifications(
            maxCount: Int,
            blockedPackages: Set<String>,
            packageFilter: String?,
        ): Result<List<NotificationRecord>> = Result.success(
            listOf(
                NotificationRecord(
                    key = "k-safe",
                    packageName = "com.example.chat",
                    appLabel = "Chat",
                    title = "Alice",
                    text = "Hello",
                    postedAtMs = 2_000L,
                    canReply = true,
                ),
                NotificationRecord(
                    key = "k-blocked",
                    packageName = "com.tencent.mm",
                    appLabel = "WeChat",
                    title = "Bank",
                    text = "OTP",
                    postedAtMs = 3_000L,
                    canReply = true,
                ),
            ),
        )

        override fun replyToNotification(
            key: String,
            replyText: String,
            blockedPackages: Set<String>,
        ): Result<String> = Result.success("Sent reply to $key (${replyText.length} chars)")

        override fun executeSystemControl(action: String, args: JsonObject): Result<String> {
            systemControlCalls += action
            return Result.success("""{"status":"ok","action":"$action"}""")
        }

        override fun execShizukuCommand(command: String, timeoutMs: Long): Result<ShizukuExecResult> {
            shizukuCommands += command
            return Result.success(
                ShizukuExecResult(
                    command = command.trim().split(' '),
                    exitCode = 0,
                    stdout = "Physical size: 1080x2400",
                    stderr = "",
                    truncated = false,
                ),
            )
        }

        override fun screencapViaShizuku(): Result<ScreenshotPayload> = Result.success(
            ScreenshotPayload(
                base64Jpeg = "ZmFrZS1zaGl6dWt1LXBuZw==",
                filePath = "/cache/agy-screenshots/screen_shizuku.jpg",
                width = 720,
                height = 1600,
                sizeBytes = 2048L,
            ),
        )
    }
}
