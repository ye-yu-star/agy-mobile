package com.agymobile.mcp.device

import com.agymobile.contract.AgyBinaryLocator
import com.agymobile.contract.DeviceActionKind
import com.agymobile.contract.DeviceActionRequest
import com.agymobile.contract.DeviceControlChannel
import com.agymobile.contract.DeviceUiNode
import com.agymobile.contract.IsolationPaths
import com.agymobile.contract.McpServerStatus
import com.agymobile.runtime.AgyCliCommandOutput
import com.agymobile.runtime.AgyCliCommandSpec
import com.agymobile.runtime.AgyMcpAutoRegistrar
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.Socket
import java.net.URL
import java.nio.charset.StandardCharsets

class RealAndroidDeviceMcpServerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `loopback MCP server enforces auth, supports Streamable HTTP chunked+session+DELETE+202, exposes 15 tools, and audits`() {
        val dir = tempFolder.newFolder("device-mcp-http")
        val store = DevicePolicyAndAuditStore(dir)
        val executor = FakeDeviceActionExecutor(
            foregroundPackage = "com.example.demo",
            uiNodes = listOf(
                DeviceUiNode(
                    id = "n0",
                    text = "Submit",
                    contentDescription = "Submit button",
                    className = "android.widget.Button",
                    packageName = "com.example.demo",
                    viewIdResourceName = "com.example.demo:id/submit",
                    boundsLeft = 10,
                    boundsTop = 20,
                    boundsRight = 210,
                    boundsBottom = 80,
                    clickable = true,
                    editable = false,
                    isPassword = false,
                    childrenCount = 0,
                ),
                DeviceUiNode(
                    id = "n1",
                    text = "s3cr3t-password",
                    contentDescription = "Password",
                    className = "android.widget.EditText",
                    packageName = "com.example.demo",
                    viewIdResourceName = "com.example.demo:id/password",
                    boundsLeft = 10,
                    boundsTop = 100,
                    boundsRight = 400,
                    boundsBottom = 160,
                    clickable = true,
                    editable = true,
                    isPassword = true,
                    childrenCount = 0,
                ),
            ),
            launchableApps = listOf(
                LaunchableAppInfo("com.example.calendar", "Calendar", isSystemApp = false),
                LaunchableAppInfo("com.eg.android.AlipayGphone", "Alipay", isSystemApp = false),
            ),
        )
        var now = 1_700_000_000L
        val guard = DeviceSafetyGuard(clockMs = { now })
        val server = RealAndroidDeviceMcpServer(
            store = store,
            executor = executor,
            safetyGuard = guard,
            clockMs = { now },
        )

        val endpointUrl = server.startMcpServer().getOrThrow()
        assertTrue(endpointUrl.startsWith("http://127.0.0.1:"))
        assertTrue(endpointUrl.endsWith("/mcp"))
        assertEquals(McpServerStatus.RUNNING, server.status.value)
        assertTrue(server.statusFlow.value.mcpServerRunning)
        assertEquals(endpointUrl, server.statusFlow.value.mcpEndpointUrl)
        assertEquals(20, server.statusFlow.value.registeredToolCount)

        val token = server.currentBearerToken()
        assertNotNull(token)
        assertEquals("Bearer token must be exactly 64 hex chars", 64, token!!.length)
        assertTrue("Bearer token must be lowercase hex", token.all { it in '0'..'9' || it in 'a'..'f' })

        val port = URL(endpointUrl).port
        val authHeader = "Bearer $token"

        try {
            // 1. Missing or invalid Bearer token -> HTTP 401
            assertEquals(
                401,
                postJsonRpc(endpointUrl, null, """{"jsonrpc":"2.0","id":1,"method":"tools/list"}""").statusCode,
            )
            assertEquals(
                401,
                postJsonRpc(endpointUrl, "Bearer wrong-token", """{"jsonrpc":"2.0","id":1,"method":"tools/list"}""").statusCode,
            )

            // 2. initialize allocates Mcp-Session-Id header
            val initResp = postJsonRpc(
                endpointUrl,
                authHeader,
                """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}""",
            )
            assertEquals(200, initResp.statusCode)
            val sessionId = initResp.sessionId
            assertNotNull("Expected Mcp-Session-Id allocated on initialize", sessionId)
            assertTrue(sessionId!!.isNotBlank())
            val initObj = json.parseToJsonElement(initResp.body).jsonObject
            assertEquals(
                RealAndroidDeviceMcpServer.SERVER_NAME,
                initObj["result"]!!.jsonObject["serverInfo"]!!.jsonObject["name"]!!.jsonPrimitive.content,
            )

            // 3. notifications/* without id return HTTP 202 Accepted (and echo Mcp-Session-Id)
            for (notifMethod in listOf("notifications/initialized", "notifications/cancelled", "notifications/roots/list_changed")) {
                val notifResp = postJsonRpc(
                    url = endpointUrl,
                    authHeader = authHeader,
                    body = """{"jsonrpc":"2.0","method":"$notifMethod"}""",
                    sessionId = sessionId,
                )
                assertEquals("Expected 202 Accepted for $notifMethod", 202, notifResp.statusCode)
                assertEquals(sessionId, notifResp.sessionId)
                assertEquals("", notifResp.body)
            }

            // 4. Transfer-Encoding: chunked HTTP POST over raw socket works (prevents Go net/http 411)
            val chunkedResp = sendRawChunkedPost(
                port = port,
                path = "/mcp",
                authHeader = authHeader,
                sessionId = sessionId,
                chunks = listOf(
                    """{"jsonrpc":"2.0",""",
                    """"id":2,"method":""",
                    """"tools/list"}""",
                ),
            )
            assertEquals(200, chunkedResp.statusCode)
            assertEquals(sessionId, chunkedResp.sessionId)
            val toolNames = json.parseToJsonElement(chunkedResp.body).jsonObject["result"]!!.jsonObject["tools"]!!.jsonArray
                .map { it.jsonObject["name"]!!.jsonPrimitive.content }
            assertEquals(
                listOf(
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
                    "device_list_notifications",
                    "device_reply_notification",
                    "device_system_control",
                    "device_shizuku_exec",
                    "device_shizuku_screencap",
                ),
                toolNames,
            )

            // 5. Master switch defaults to false -> tools/call blocked & audited
            val blockedTapResp = postJsonRpc(
                endpointUrl,
                authHeader,
                """{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"device_tap","arguments":{"x":120,"y":240}}}""",
            )
            assertEquals(200, blockedTapResp.statusCode)
            assertTrue(extractIsError(blockedTapResp.body))
            assertTrue(executor.taps.isEmpty())
            assertEquals(1, server.auditLogsFlow.value.size)
            assertFalse(server.auditLogsFlow.value.single().allowed)

            // 6. Enable master switch -> all 15 tools execute & record audits
            server.updatePolicy { it.copy(masterEnabled = true, showHandOverlay = false) }
            assertTrue(server.statusFlow.value.masterEnabled)
            assertEquals(listOf(true, true, false), executor.handOverlayStates)

            // 6a. device_context
            val ctxResp = postJsonRpc(
                endpointUrl,
                authHeader,
                """{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"device_context","arguments":{}}}""",
            )
            assertFalse(extractIsError(ctxResp.body))
            val ctxJson = json.parseToJsonElement(extractToolText(ctxResp.body)).jsonObject
            assertEquals("com.example.demo", ctxJson["foregroundPackage"]!!.jsonPrimitive.content)
            assertEquals(1080, ctxJson["screenWidthPx"]!!.jsonPrimitive.int)
            assertEquals("WIFI", ctxJson["networkType"]!!.jsonPrimitive.content)

            // 6b. device_screenshot returns standard MCP image block + metadata text block
            val shotResp = postJsonRpc(
                endpointUrl,
                authHeader,
                """{"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"name":"device_screenshot","arguments":{}}}""",
            )
            assertFalse(extractIsError(shotResp.body))
            val shotContent = json.parseToJsonElement(shotResp.body).jsonObject["result"]!!.jsonObject["content"]!!.jsonArray
            assertEquals(2, shotContent.size)
            val imageBlock = shotContent[0].jsonObject
            assertEquals("image", imageBlock["type"]!!.jsonPrimitive.content)
            assertEquals("image/jpeg", imageBlock["mimeType"]!!.jsonPrimitive.content)
            assertEquals("/cache/agy-screenshots/screen_1.jpg", json.parseToJsonElement(shotContent[1].jsonObject["text"]!!.jsonPrimitive.content).jsonObject["path"]!!.jsonPrimitive.content)
            assertTrue(imageBlock["data"]!!.jsonPrimitive.content.isNotBlank())

            // 6c. device_get_ui_tree redacts password node text
            val treeResp = postJsonRpc(
                endpointUrl,
                authHeader,
                """{"jsonrpc":"2.0","id":6,"method":"tools/call","params":{"name":"device_get_ui_tree","arguments":{"maxNodes":50}}}""",
            )
            assertFalse(extractIsError(treeResp.body))
            val treeText = extractToolText(treeResp.body)
            assertFalse("Password text must be redacted in UI tree", treeText.contains("s3cr3t-password"))
            val treeJson = json.parseToJsonElement(treeText).jsonObject
            assertEquals(2, treeJson["count"]!!.jsonPrimitive.int)
            val passwordNode = treeJson["nodes"]!!.jsonArray[1].jsonObject
            assertTrue(passwordNode["isPassword"]!!.jsonPrimitive.boolean)
            assertEquals("", passwordNode["text"]!!.jsonPrimitive.content)

            // 6d. device_tap & device_tap_text & device_long_press & device_double_tap
            val tapResp = postJsonRpc(
                endpointUrl,
                authHeader,
                """{"jsonrpc":"2.0","id":7,"method":"tools/call","params":{"name":"device_tap","arguments":{"x":120,"y":240}}}""",
            )
            assertFalse(extractIsError(tapResp.body))
            assertEquals(listOf(120 to 240), executor.taps)

            val tapTextResp = postJsonRpc(
                endpointUrl,
                authHeader,
                """{"jsonrpc":"2.0","id":8,"method":"tools/call","params":{"name":"device_tap_text","arguments":{"text":"Submit","viewId":"submit"}}}""",
            )
            assertFalse(extractIsError(tapTextResp.body))
            assertEquals(listOf("Submit" to "submit"), executor.tapTexts)

            val longPressResp = postJsonRpc(
                endpointUrl,
                authHeader,
                """{"jsonrpc":"2.0","id":9,"method":"tools/call","params":{"name":"device_long_press","arguments":{"x":300,"y":400,"durationMs":700}}}""",
            )
            assertFalse(extractIsError(longPressResp.body))
            assertEquals(listOf(Triple(300, 400, 700L)), executor.longPresses)

            val doubleTapResp = postJsonRpc(
                endpointUrl,
                authHeader,
                """{"jsonrpc":"2.0","id":10,"method":"tools/call","params":{"name":"device_double_tap","arguments":{"x":220,"y":330}}}""",
            )
            assertFalse(extractIsError(doubleTapResp.body))
            assertEquals(listOf(220 to 330), executor.doubleTaps)

            // 6e. device_swipe & device_scroll_find & device_wait_for
            val swipeResp = postJsonRpc(
                endpointUrl,
                authHeader,
                """{"jsonrpc":"2.0","id":11,"method":"tools/call","params":{"name":"device_swipe","arguments":{"x":10,"y":20,"endX":300,"endY":400,"durationMs":350}}}""",
            )
            assertFalse(extractIsError(swipeResp.body))
            assertEquals(1, executor.swipes.size)

            val scrollFindResp = postJsonRpc(
                endpointUrl,
                authHeader,
                """{"jsonrpc":"2.0","id":12,"method":"tools/call","params":{"name":"device_scroll_find","arguments":{"text":"Submit","direction":"DOWN","maxScrolls":4}}}""",
            )
            assertFalse(extractIsError(scrollFindResp.body))
            assertTrue(json.parseToJsonElement(extractToolText(scrollFindResp.body)).jsonObject["found"]!!.jsonPrimitive.boolean)

            val waitForResp = postJsonRpc(
                endpointUrl,
                authHeader,
                """{"jsonrpc":"2.0","id":13,"method":"tools/call","params":{"name":"device_wait_for","arguments":{"text":"Submit","timeoutMs":1500}}}""",
            )
            assertFalse(extractIsError(waitForResp.body))
            assertTrue(json.parseToJsonElement(extractToolText(waitForResp.body)).jsonObject["found"]!!.jsonPrimitive.boolean)

            // 6f. device_input_text (raw text never written to audit log)
            val inputResp = postJsonRpc(
                endpointUrl,
                authHeader,
                """{"jsonrpc":"2.0","id":14,"method":"tools/call","params":{"name":"device_input_text","arguments":{"text":"sensitive-input-value"}}}""",
            )
            assertFalse(extractIsError(inputResp.body))
            assertEquals(listOf("sensitive-input-value"), executor.inputs)

            // 6g. device_global_action
            val globalResp = postJsonRpc(
                endpointUrl,
                authHeader,
                """{"jsonrpc":"2.0","id":15,"method":"tools/call","params":{"name":"device_global_action","arguments":{"action":"HOME"}}}""",
            )
            assertFalse(extractIsError(globalResp.body))
            assertEquals(listOf("HOME"), executor.globalActions)

            // 6h. device_clipboard (WRITE redacted in audit log + READ)
            val clipWriteResp = postJsonRpc(
                endpointUrl,
                authHeader,
                """{"jsonrpc":"2.0","id":16,"method":"tools/call","params":{"name":"device_clipboard","arguments":{"mode":"WRITE","text":"secret-clipboard-token"}}}""",
            )
            assertFalse(extractIsError(clipWriteResp.body))
            val clipReadResp = postJsonRpc(
                endpointUrl,
                authHeader,
                """{"jsonrpc":"2.0","id":17,"method":"tools/call","params":{"name":"device_clipboard","arguments":{"mode":"READ"}}}""",
            )
            assertFalse(extractIsError(clipReadResp.body))
            assertEquals(
                "secret-clipboard-token",
                json.parseToJsonElement(extractToolText(clipReadResp.body)).jsonObject["text"]!!.jsonPrimitive.content,
            )
            assertTrue(
                "Audit log must never persist raw input or clipboard text",
                server.auditLogsFlow.value.none {
                    it.targetSummary.contains("sensitive-input-value") ||
                        it.resultSummary.contains("sensitive-input-value") ||
                        it.targetSummary.contains("secret-clipboard-token") ||
                        it.resultSummary.contains("secret-clipboard-token")
                },
            )

            // 6i. device_list_apps & device_launch_app (exact, fuzzy appName, and fuzzy blocked app denied)
            val listAppsResp = postJsonRpc(
                endpointUrl,
                authHeader,
                """{"jsonrpc":"2.0","id":18,"method":"tools/call","params":{"name":"device_list_apps","arguments":{"query":"Cal"}}}""",
            )
            assertFalse(extractIsError(listAppsResp.body))
            val appsJson = json.parseToJsonElement(extractToolText(listAppsResp.body)).jsonObject
            assertEquals(1, appsJson["count"]!!.jsonPrimitive.int)
            assertEquals(
                "com.example.calendar",
                appsJson["apps"]!!.jsonArray[0].jsonObject["packageName"]!!.jsonPrimitive.content,
            )

            val launchOkResp = postJsonRpc(
                endpointUrl,
                authHeader,
                """{"jsonrpc":"2.0","id":19,"method":"tools/call","params":{"name":"device_launch_app","arguments":{"appName":"Calendar"}}}""",
            )
            assertFalse(extractIsError(launchOkResp.body))
            assertEquals(listOf("com.example.calendar"), executor.launchedPackages)

            val launchBlockedFuzzyResp = postJsonRpc(
                endpointUrl,
                authHeader,
                """{"jsonrpc":"2.0","id":20,"method":"tools/call","params":{"name":"device_launch_app","arguments":{"appName":"Alipay"}}}""",
            )
            assertTrue("Blocked package matched by fuzzy name must still be denied", extractIsError(launchBlockedFuzzyResp.body))
            assertEquals(listOf("com.example.calendar"), executor.launchedPackages)

            // 7. Focused password field automatically blocks device_input_text even when isPasswordTarget=false
            executor.focusedNodeIsPassword = true
            val pwdBlockedResp = postJsonRpc(
                endpointUrl,
                authHeader,
                """{"jsonrpc":"2.0","id":21,"method":"tools/call","params":{"name":"device_input_text","arguments":{"text":"my-pass"}}}""",
            )
            assertTrue(extractIsError(pwdBlockedResp.body))
            assertEquals(1, executor.inputs.size)
            executor.focusedNodeIsPassword = false

            // 8. Emergency stop immediately blocks HTTP calls; clearing restores execution
            server.triggerEmergencyStop()
            assertTrue(server.statusFlow.value.emergencyStopped)
            val estopResp = postJsonRpc(
                endpointUrl,
                authHeader,
                """{"jsonrpc":"2.0","id":22,"method":"tools/call","params":{"name":"device_tap","arguments":{"x":1,"y":1}}}""",
            )
            assertTrue(extractIsError(estopResp.body))
            assertEquals(1, executor.taps.size)

            server.clearEmergencyStop()
            assertFalse(server.statusFlow.value.emergencyStopped)
            val afterClearResp = postJsonRpc(
                endpointUrl,
                authHeader,
                """{"jsonrpc":"2.0","id":23,"method":"tools/call","params":{"name":"device_tap","arguments":{"x":9,"y":9}}}""",
            )
            assertFalse(extractIsError(afterClearResp.body))
            assertEquals(2, executor.taps.size)

            // 9. DELETE /mcp requires auth and returns 204 No Content
            assertEquals(401, deleteMcp(endpointUrl, null, sessionId).statusCode)
            val deleteResp = deleteMcp(endpointUrl, authHeader, sessionId)
            assertEquals(204, deleteResp.statusCode)
            assertEquals(sessionId, deleteResp.sessionId)

            // Verify every single tool call was audited (calls #3..#23 except blocked/allowed total 21 calls)
            assertEquals(21, server.auditLogsFlow.value.size)
            assertEquals(21, server.statusFlow.value.recentAuditCount)
        } finally {
            server.stopMcpServer()
        }

        assertFalse(server.statusFlow.value.mcpServerRunning)
        assertNull(server.statusFlow.value.mcpEndpointUrl)
        assertNull(server.currentBearerToken())
        assertEquals(McpServerStatus.DISABLED, server.status.value)

        // Verify loopback port was cleanly released
        val portStillOpen = runCatching {
            Socket("127.0.0.1", port).use { true }
        }.getOrDefault(false)
        assertFalse(portStillOpen)
    }

    @Test
    fun `chunked HTTP server rejects oversized chunked payloads with 413 and malformed chunks with 400`() {
        val httpServer = DeviceLoopbackMcpHttpServer(
            serverName = "test-device",
            serverVersion = "1.0.0",
            rpcPath = "/mcp",
            toolsProvider = { emptyList() },
            toolInvoker = { _, _ -> RichMcpToolCallResult(success = true) },
            maxRequestBodyBytes = 32,
        )
        val url = httpServer.start()
        val port = URL(url).port
        val auth = "Bearer ${httpServer.currentBearerToken!!}"

        try {
            val oversized = sendRawChunkedPost(
                port = port,
                path = "/mcp",
                authHeader = auth,
                sessionId = null,
                chunks = listOf("{" + "\"a\":\"12345678901234567890123456789012345\"" + "}"),
            )
            assertEquals(413, oversized.statusCode)

            val malformed = sendRawHttp(
                port = port,
                rawRequest = "POST /mcp HTTP/1.1\r\n" +
                    "Host: 127.0.0.1:$port\r\n" +
                    "Authorization: $auth\r\n" +
                    "Transfer-Encoding: chunked\r\n\r\n" +
                    "NOT_HEX\r\n0\r\n\r\n",
            )
            assertEquals(400, malformed.statusCode)
        } finally {
            httpServer.stop()
        }
    }

    @Test
    fun `screenshot ring buffer keeps only latest 10 jpg files`() {
        val cacheDir = tempFolder.newFolder("screenshot-ring")
        for (i in 1..15) {
            DeviceAccessibilityBridge.persistScreenshotWithRingLimit(
                cacheDir = cacheDir,
                jpegBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), i.toByte()),
                timestampMs = 1_700_000_000_000L + i,
            )
        }
        val dir = File(cacheDir, DeviceAccessibilityBridge.SCREENSHOT_DIR_NAME)
        val files = dir.listFiles().orEmpty().sortedBy { it.name }
        assertEquals(10, files.size)
        assertEquals("screen_1700000000006.jpg", files.first().name)
        assertEquals("screen_1700000000015.jpg", files.last().name)
    }

    @Test
    fun `DeviceHandOverlay safely degrades to no-op without Looper or AccessibilityService`() {
        val overlay = DeviceHandOverlay()
        assertFalse(overlay.showTap(null, 100, 200))
        assertFalse(overlay.showDoubleTap(null, 100, 200))
        assertFalse(overlay.showLongPress(null, 100, 200))
        assertFalse(overlay.showSwipe(null, 10, 20, 300, 400))
        overlay.dismissAll(null)
    }

    @Test
    fun `RealAndroidDeviceMcpServer auto-registers and unregisters via attached AgyMcpAutoRegistrar`() {
        val storeDir = tempFolder.newFolder("device-autoreg-store")
        val homeDir = tempFolder.newFolder("device-autoreg-home")
        val tmpDir = tempFolder.newFolder("device-autoreg-tmp")
        val geminiDir = File(homeDir, ".gemini").apply { mkdirs() }

        val recordedCommands = mutableListOf<AgyCliCommandSpec>()
        val registrar = AgyMcpAutoRegistrar(
            binaryLocator = object : AgyBinaryLocator {
                override fun resolveBinaryPath(): Result<String> = Result.success("/data/app/libagy.so")
            },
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
                recordedCommands += spec
                Result.success(AgyCliCommandOutput(exitCode = 0, stdout = "ok"))
            },
            ioDispatcher = Dispatchers.Unconfined,
        )

        val server = RealAndroidDeviceMcpServer(
            store = DevicePolicyAndAuditStore(storeDir),
            executor = FakeDeviceActionExecutor(),
            mcpAutoRegistrar = registrar,
            ioDispatcher = Dispatchers.Unconfined,
        )

        val endpoint = server.startMcpServer().getOrThrow()
        assertTrue(server.statusFlow.value.registeredInAgyCli)
        assertTrue(registrar.deviceRulesFile.isFile)
        assertEquals(1, recordedCommands.size)
        assertEquals("add", recordedCommands[0].args[1])
        assertEquals(endpoint, recordedCommands[0].args.last())

        server.stopMcpServer()
        assertFalse(server.statusFlow.value.registeredInAgyCli)
        assertFalse(registrar.deviceRulesFile.exists())
        assertEquals(2, recordedCommands.size)
        assertEquals(listOf("mcp", "remove", "android-device"), recordedCommands[1].args)
    }

    @Test
    fun `executeAction enforces foreground blocked package, Shizuku policy, and clearAuditLogs`() {
        val dir = tempFolder.newFolder("device-mcp-direct")
        val store = DevicePolicyAndAuditStore(dir)
        val executor = FakeDeviceActionExecutor(foregroundPackage = "com.tencent.mm")
        val server = RealAndroidDeviceMcpServer(
            store = store,
            executor = executor,
            safetyGuard = DeviceSafetyGuard(clockMs = { 5_000L }),
            clockMs = { 5_000L },
        )
        server.updatePolicy { it.copy(masterEnabled = true, allowShizuku = false) }

        val blockedWeChat = server.executeAction(
            DeviceActionRequest(action = DeviceActionKind.TAP, x = 50, y = 50),
        )
        assertFalse(blockedWeChat.success)
        assertTrue(executor.taps.isEmpty())
        assertEquals("com.tencent.mm", server.auditLogsFlow.value.last().targetPackage)
        assertFalse(server.auditLogsFlow.value.last().allowed)

        executor.foregroundPackage = "com.example.safe"
        val blockedShizuku = server.executeAction(
            DeviceActionRequest(
                action = DeviceActionKind.TAP,
                channel = DeviceControlChannel.SHIZUKU,
                x = 50,
                y = 50,
            ),
        )
        assertFalse(blockedShizuku.success)
        assertTrue(executor.taps.isEmpty())

        server.clearAuditLogs()
        assertTrue(server.auditLogsFlow.value.isEmpty())
        assertEquals(0, server.statusFlow.value.recentAuditCount)
    }

    @Test
    fun `ShizukuDeviceBridge degrades safely without Shizuku SDK or Context`() {
        val bridge = ShizukuDeviceBridge(context = null)
        assertFalse(bridge.isShizukuPackageInstalled())
        val status = bridge.probeStatus()
        assertFalse(status.available)
        assertFalse(status.authorized)
    }

    private data class HttpTestResponse(
        val statusCode: Int,
        val body: String,
        val sessionId: String? = null,
    )

    private fun extractIsError(rpcResponseJson: String): Boolean =
        json.parseToJsonElement(rpcResponseJson)
            .jsonObject["result"]!!
            .jsonObject["isError"]!!
            .jsonPrimitive.boolean

    private fun extractToolText(rpcResponseJson: String): String =
        json.parseToJsonElement(rpcResponseJson)
            .jsonObject["result"]!!
            .jsonObject["content"]!!
            .jsonArray.single()
            .jsonObject["text"]!!
            .jsonPrimitive.content

    private fun postJsonRpc(
        url: String,
        authHeader: String?,
        body: String,
        sessionId: String? = null,
    ): HttpTestResponse {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 5_000
            readTimeout = 5_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            if (authHeader != null) {
                setRequestProperty("Authorization", authHeader)
            }
            if (sessionId != null) {
                setRequestProperty("Mcp-Session-Id", sessionId)
            }
        }
        try {
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val responseText = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val respSession = conn.getHeaderField("Mcp-Session-Id")
            return HttpTestResponse(code, responseText, respSession)
        } finally {
            conn.disconnect()
        }
    }

    private fun deleteMcp(
        url: String,
        authHeader: String?,
        sessionId: String? = null,
    ): HttpTestResponse {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "DELETE"
            connectTimeout = 5_000
            readTimeout = 5_000
            if (authHeader != null) {
                setRequestProperty("Authorization", authHeader)
            }
            if (sessionId != null) {
                setRequestProperty("Mcp-Session-Id", sessionId)
            }
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val responseText = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val respSession = conn.getHeaderField("Mcp-Session-Id")
            return HttpTestResponse(code, responseText, respSession)
        } finally {
            conn.disconnect()
        }
    }

    private fun sendRawChunkedPost(
        port: Int,
        path: String,
        authHeader: String,
        sessionId: String?,
        chunks: List<String>,
    ): HttpTestResponse {
        val payload = buildString {
            append("POST ").append(path).append(" HTTP/1.1\r\n")
            append("Host: 127.0.0.1:").append(port).append("\r\n")
            append("Authorization: ").append(authHeader).append("\r\n")
            if (!sessionId.isNullOrBlank()) {
                append("Mcp-Session-Id: ").append(sessionId).append("\r\n")
            }
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Transfer-Encoding: chunked\r\n")
            append("Connection: close\r\n\r\n")
            for (chunk in chunks) {
                val bytes = chunk.toByteArray(StandardCharsets.UTF_8)
                append(Integer.toHexString(bytes.size)).append("\r\n")
                append(chunk).append("\r\n")
            }
            append("0\r\n\r\n")
        }
        return sendRawHttp(port, payload)
    }

    private fun sendRawHttp(port: Int, rawRequest: String): HttpTestResponse {
        Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 5_000
            val out = socket.getOutputStream()
            out.write(rawRequest.toByteArray(StandardCharsets.UTF_8))
            out.flush()

            val input = BufferedInputStream(socket.getInputStream())
            val baos = ByteArrayOutputStream()
            val buf = ByteArray(1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                baos.write(buf, 0, n)
            }
            val rawResp = baos.toString(StandardCharsets.UTF_8.name())
            val headerEnd = rawResp.indexOf("\r\n\r\n")
            val headerBlock = if (headerEnd >= 0) rawResp.substring(0, headerEnd) else rawResp
            val body = if (headerEnd >= 0) rawResp.substring(headerEnd + 4) else ""
            val lines = headerBlock.split("\r\n")
            val statusCode = lines.firstOrNull()?.split(' ')?.getOrNull(1)?.toIntOrNull() ?: 0
            val sessionHeader = lines.drop(1)
                .firstOrNull { it.startsWith("Mcp-Session-Id:", ignoreCase = true) }
                ?.substringAfter(':')
                ?.trim()
            return HttpTestResponse(statusCode, body, sessionHeader)
        }
    }

    private class FakeDeviceActionExecutor(
        var foregroundPackage: String = "com.example.demo",
        var focusedNodeIsPassword: Boolean = false,
        var accessibilityConnected: Boolean = true,
        var uiNodes: List<DeviceUiNode> = emptyList(),
        var launchableApps: List<LaunchableAppInfo> = emptyList(),
    ) : DeviceActionExecutor {
        data class SwipeCall(val x1: Int, val y1: Int, val x2: Int, val y2: Int, val durationMs: Long)

        val taps = mutableListOf<Pair<Int, Int>>()
        val tapTexts = mutableListOf<Pair<String?, String?>>()
        val longPresses = mutableListOf<Triple<Int, Int, Long>>()
        val doubleTaps = mutableListOf<Pair<Int, Int>>()
        val swipes = mutableListOf<SwipeCall>()
        val inputs = mutableListOf<String>()
        val globalActions = mutableListOf<String>()
        val launchedPackages = mutableListOf<String>()
        val handOverlayStates = mutableListOf<Boolean>()
        var clipboardText: String = ""

        override fun currentForegroundPackage(): String = foregroundPackage
        override fun isFocusedNodePassword(): Boolean = focusedNodeIsPassword
        override fun isAccessibilityConnected(): Boolean = accessibilityConnected

        override fun setShowHandOverlay(enabled: Boolean) {
            handOverlayStates += enabled
        }

        override fun getUiTree(maxNodes: Int): Result<List<DeviceUiNode>> =
            Result.success(uiNodes.take(maxNodes))

        override fun tap(x: Int, y: Int): Result<Unit> {
            taps += x to y
            return Result.success(Unit)
        }

        override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Result<Unit> {
            swipes += SwipeCall(x1, y1, x2, y2, durationMs)
            return Result.success(Unit)
        }

        override fun inputText(text: String): Result<Unit> {
            inputs += text
            return Result.success(Unit)
        }

        override fun globalAction(actionName: String): Result<Unit> {
            globalActions += actionName
            return Result.success(Unit)
        }

        override fun launchApp(packageName: String, blockedPackages: Set<String>): Result<String> {
            launchedPackages += packageName
            return Result.success("Launched $packageName")
        }

        override fun screenshot(): Result<String> =
            Result.success("/9j/4AAQSkZJRgFakeJpeg")

        override fun takeCompressedScreenshot(): Result<ScreenshotPayload> = Result.success(
            ScreenshotPayload(
                base64Jpeg = "/9j/4AAQSkZJRgFakeJpeg",
                filePath = "/cache/agy-screenshots/screen_1.jpg",
                width = 720,
                height = 1600,
                sizeBytes = 4096L,
            ),
        )

        override fun getDeviceContext(): Result<DeviceContextSnapshot> = Result.success(
            DeviceContextSnapshot(
                timestampMs = 1_700_000_000L,
                isoTime = "2023-11-14T22:13:20Z",
                foregroundPackage = foregroundPackage,
                screenWidthPx = 1080,
                screenHeightPx = 2400,
                densityDpi = 420,
                density = 2.625f,
                batteryLevelPct = 85,
                isCharging = true,
                networkType = "WIFI",
                isNetworkConnected = true,
                isScreenLocked = false,
                isScreenInteractive = true,
                accessibilityConnected = accessibilityConnected,
            ),
        )

        override fun tapByTextOrId(queryText: String?, viewId: String?): Result<TapMatchResult> {
            tapTexts += queryText to viewId
            return Result.success(
                TapMatchResult(
                    matchedText = queryText ?: "",
                    viewId = viewId ?: "",
                    className = "android.widget.Button",
                    x = 110,
                    y = 50,
                    usedParentClickable = false,
                ),
            )
        }

        override fun longPress(x: Int, y: Int, durationMs: Long): Result<Unit> {
            longPresses += Triple(x, y, durationMs)
            return Result.success(Unit)
        }

        override fun doubleTap(x: Int, y: Int): Result<Unit> {
            doubleTaps += x to y
            return Result.success(Unit)
        }

        override fun scrollFind(
            queryText: String,
            direction: String,
            maxScrolls: Int,
            blockedPackages: Set<String>,
        ): Result<ScrollFindResult> {
            val matched = uiNodes.firstOrNull { it.text.contains(queryText, ignoreCase = true) }
            return Result.success(
                ScrollFindResult(
                    found = matched != null,
                    scrollsPerformed = 1,
                    direction = direction,
                    matchedNode = matched,
                ),
            )
        }

        override fun waitForText(
            queryText: String,
            timeoutMs: Long,
            blockedPackages: Set<String>,
        ): Result<WaitForTextResult> {
            val matched = uiNodes.firstOrNull { it.text.contains(queryText, ignoreCase = true) }
            return Result.success(
                WaitForTextResult(
                    found = matched != null,
                    elapsedMs = 25L,
                    matchedNode = matched,
                ),
            )
        }

        override fun readClipboard(): Result<String> = Result.success(clipboardText)

        override fun writeClipboard(text: String): Result<Unit> {
            clipboardText = text
            return Result.success(Unit)
        }

        override fun listLaunchableApps(query: String?, limit: Int): Result<List<LaunchableAppInfo>> {
            val needle = query?.trim().orEmpty()
            val filtered = if (needle.isEmpty()) {
                launchableApps
            } else {
                launchableApps.filter {
                    it.appName.contains(needle, ignoreCase = true) ||
                        it.packageName.contains(needle, ignoreCase = true)
                }
            }
            return Result.success(filtered.take(limit))
        }
    }
}
