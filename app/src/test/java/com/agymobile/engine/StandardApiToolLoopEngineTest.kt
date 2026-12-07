package com.agymobile.engine

import com.agymobile.contract.ActiveBrainRoute
import com.agymobile.contract.DeviceUiNode
import com.agymobile.contract.SecondaryApiProfile
import com.agymobile.contract.SecondaryApiProtocol
import com.agymobile.contract.SecondaryTurnEvent
import com.agymobile.mcp.device.DeviceActionExecutor
import com.agymobile.mcp.device.DevicePolicyAndAuditStore
import com.agymobile.mcp.device.DeviceSafetyGuard
import com.agymobile.mcp.device.RealAndroidDeviceMcpServer
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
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
import java.io.File
import java.util.Base64
import javax.crypto.KeyGenerator

class StandardApiToolLoopEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `openai compatible protocol runs multi-round tool loop against local RealAndroidDeviceMcpServer`() = runTest {
        val dir = tempFolder.newFolder("openai-loop")
        val fakeExecutor = RecordingDeviceExecutor()
        val server = RealAndroidDeviceMcpServer(
            store = DevicePolicyAndAuditStore(dir),
            executor = fakeExecutor,
            safetyGuard = DeviceSafetyGuard(clockMs = { 10_000L }),
            clockMs = { 10_000L },
        )
        server.updatePolicy { it.copy(masterEnabled = true) }

        val capturedRequests = mutableListOf<HttpPostRequest>()
        var round = 0
        val engine = StandardApiToolLoopEngine(
            deviceMcp = server,
            httpExecutor = HttpPostExecutor { req ->
                capturedRequests += req
                round++
                when (round) {
                    1 -> HttpPostResponse(
                        statusCode = 200,
                        body = """
                            {
                              "id":"chatcmpl-1",
                              "choices":[
                                {
                                  "message":{
                                    "role":"assistant",
                                    "content":null,
                                    "tool_calls":[
                                      {
                                        "id":"call_tap_1",
                                        "type":"function",
                                        "function":{"name":"device_tap","arguments":"{\"x\":120,\"y\":340}"}
                                      }
                                    ]
                                  }
                                }
                              ]
                            }
                        """.trimIndent(),
                    )
                    else -> HttpPostResponse(
                        statusCode = 200,
                        body = """
                            {
                              "id":"chatcmpl-2",
                              "choices":[
                                {
                                  "message":{
                                    "role":"assistant",
                                    "content":"Tapped (120, 340) successfully."
                                  }
                                }
                              ]
                            }
                        """.trimIndent(),
                    )
                }
            },
        )

        val profile = SecondaryApiProfile(
            id = "openai-1",
            name = "OpenAI",
            protocol = SecondaryApiProtocol.OPENAI_COMPATIBLE,
            baseUrl = "https://api.example.com/v1/",
            modelId = "gpt-4.1-mini",
            keyAlias = "alias_openai",
        )
        val events = mutableListOf<SecondaryTurnEvent>()
        val result = engine.runTurn(
            profile = profile,
            apiKey = "sk-test-secret-openai-9999",
            historyAndPrompt = listOf("user" to "Tap at 120,340"),
            systemPrompt = "You control the device.",
            onEvent = { events += it },
        )

        assertTrue(result.isSuccess)
        assertEquals("Tapped (120, 340) successfully.", result.getOrThrow())
        assertEquals(listOf(120 to 340), fakeExecutor.taps)
        assertEquals(2, capturedRequests.size)

        val req1 = capturedRequests[0]
        assertEquals("https://api.example.com/v1/chat/completions", req1.url)
        assertEquals("Bearer sk-test-secret-openai-9999", req1.headers["Authorization"])
        val body1 = json.parseToJsonElement(req1.bodyJson).jsonObject
        assertEquals(20, body1["tools"]!!.jsonArray.size)
        assertEquals("function", body1["tools"]!!.jsonArray[0].jsonObject["type"]!!.jsonPrimitive.content)

        val body2 = json.parseToJsonElement(capturedRequests[1].bodyJson).jsonObject
        val msgs2 = body2["messages"]!!.jsonArray
        val toolMsg = msgs2.last().jsonObject
        assertEquals("tool", toolMsg["role"]!!.jsonPrimitive.content)
        assertEquals("call_tap_1", toolMsg["tool_call_id"]!!.jsonPrimitive.content)
        assertEquals("device_tap", toolMsg["name"]!!.jsonPrimitive.content)

        assertTrue(events.any { it is SecondaryTurnEvent.ToolCallStarted && it.toolName == "device_tap" })
        assertTrue(events.any { it is SecondaryTurnEvent.ToolCallFinished && it.toolName == "device_tap" && it.success })
        assertTrue(events.any { it is SecondaryTurnEvent.Completed && it.roundsUsed == 2 })
    }

    @Test
    fun `gemini protocol uses x-goog-api-key, sanitizes schema, and handles functionCall roundtrip`() = runTest {
        val dir = tempFolder.newFolder("gemini-loop")
        val fakeExecutor = RecordingDeviceExecutor()
        val server = RealAndroidDeviceMcpServer(
            store = DevicePolicyAndAuditStore(dir),
            executor = fakeExecutor,
            safetyGuard = DeviceSafetyGuard(clockMs = { 20_000L }),
            clockMs = { 20_000L },
        )
        server.updatePolicy { it.copy(masterEnabled = true) }

        val capturedRequests = mutableListOf<HttpPostRequest>()
        var round = 0
        val engine = StandardApiToolLoopEngine(
            deviceMcp = server,
            httpExecutor = HttpPostExecutor { req ->
                capturedRequests += req
                round++
                when (round) {
                    1 -> HttpPostResponse(
                        statusCode = 200,
                        body = """
                            {
                              "candidates":[
                                {
                                  "content":{
                                    "role":"model",
                                    "parts":[
                                      {
                                        "functionCall":{"name":"device_input_text","args":{"text":"secret-token-abc"}},
                                        "thoughtSignature":"sig-xyz"
                                      }
                                    ]
                                  }
                                }
                              ]
                            }
                        """.trimIndent(),
                    )
                    else -> HttpPostResponse(
                        statusCode = 200,
                        body = """
                            {
                              "candidates":[
                                {
                                  "content":{
                                    "role":"model",
                                    "parts":[{"text":"Input done."}]
                                  }
                                }
                              ]
                            }
                        """.trimIndent(),
                    )
                }
            },
        )

        val profile = SecondaryApiProfile(
            id = "gem-1",
            name = "Gemini",
            protocol = SecondaryApiProtocol.GEMINI_API,
            baseUrl = "https://generativelanguage.googleapis.com/v1beta",
            modelId = "gemini-2.5-flash",
            keyAlias = "alias_gem",
        )
        val events = mutableListOf<SecondaryTurnEvent>()
        val result = engine.runTurn(
            profile = profile,
            apiKey = "AIzaSy-test-gemini-1234",
            historyAndPrompt = listOf("user" to "Type text"),
            systemPrompt = "Be precise.",
            onEvent = { events += it },
        )

        assertTrue(result.isSuccess)
        assertEquals("Input done.", result.getOrThrow())
        assertEquals(listOf("secret-token-abc"), fakeExecutor.inputs)

        val req1 = capturedRequests[0]
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent",
            req1.url,
        )
        assertEquals("AIzaSy-test-gemini-1234", req1.headers["x-goog-api-key"])
        val body1 = json.parseToJsonElement(req1.bodyJson).jsonObject
        val declarations = body1["tools"]!!.jsonArray[0].jsonObject["functionDeclarations"]!!.jsonArray
        assertEquals(20, declarations.size)
        // Verify Gemini unsupported keywords (minimum/maximum/default) were stripped
        val tapSchema = declarations.first {
            it.jsonObject["name"]!!.jsonPrimitive.content == "device_tap"
        }.jsonObject["parameters"]!!.jsonObject
        val xProp = tapSchema["properties"]!!.jsonObject["x"]!!.jsonObject
        assertFalse(xProp.containsKey("minimum"))

        // Verify sensitive text redaction in ToolCallStarted event
        val started = events.filterIsInstance<SecondaryTurnEvent.ToolCallStarted>().single()
        assertFalse(started.argsSummary.contains("secret-token-abc"))
        assertTrue(started.argsSummary.contains("REDACTED"))

        // Verify round 2 preserved model thoughtSignature and passed functionResponse
        val body2 = json.parseToJsonElement(capturedRequests[1].bodyJson).jsonObject
        val contents2 = body2["contents"]!!.jsonArray
        assertEquals("model", contents2[1].jsonObject["role"]!!.jsonPrimitive.content)
        val fnResp = contents2[2].jsonObject["parts"]!!.jsonArray[0].jsonObject["functionResponse"]!!.jsonObject
        assertEquals("device_input_text", fnResp["name"]!!.jsonPrimitive.content)
        assertNotNull(fnResp["response"]!!.jsonObject)
    }

    @Test
    fun `anthropic messages protocol sends required headers and handles tool_use plus emergency stop`() = runTest {
        val dir = tempFolder.newFolder("anthropic-loop")
        val fakeExecutor = RecordingDeviceExecutor()
        val server = RealAndroidDeviceMcpServer(
            store = DevicePolicyAndAuditStore(dir),
            executor = fakeExecutor,
            safetyGuard = DeviceSafetyGuard(clockMs = { 30_000L }),
            clockMs = { 30_000L },
        )
        server.updatePolicy { it.copy(masterEnabled = true) }
        // Engage emergency stop so MCP tool invocation is blocked safely
        server.triggerEmergencyStop()

        val capturedRequests = mutableListOf<HttpPostRequest>()
        var round = 0
        val engine = StandardApiToolLoopEngine(
            deviceMcp = server,
            httpExecutor = HttpPostExecutor { req ->
                capturedRequests += req
                round++
                when (round) {
                    1 -> HttpPostResponse(
                        statusCode = 200,
                        body = """
                            {
                              "id":"msg_1",
                              "type":"message",
                              "role":"assistant",
                              "content":[
                                {"type":"tool_use","id":"toolu_01","name":"device_tap","input":{"x":10,"y":20}}
                              ]
                            }
                        """.trimIndent(),
                    )
                    else -> HttpPostResponse(
                        statusCode = 200,
                        body = """
                            {
                              "id":"msg_2",
                              "type":"message",
                              "role":"assistant",
                              "content":[
                                {"type":"text","text":"Blocked by emergency stop."}
                              ]
                            }
                        """.trimIndent(),
                    )
                }
            },
        )

        val profile = SecondaryApiProfile(
            id = "ant-1",
            name = "Claude",
            protocol = SecondaryApiProtocol.ANTHROPIC_API,
            baseUrl = "https://api.anthropic.com/v1",
            modelId = "claude-sonnet-4-20250514",
            keyAlias = "alias_ant",
        )
        val events = mutableListOf<SecondaryTurnEvent>()
        val result = engine.runTurn(
            profile = profile,
            apiKey = "sk-ant-test-key-0001",
            historyAndPrompt = listOf("user" to "Tap now"),
            systemPrompt = "System instructions",
            onEvent = { events += it },
        )

        assertTrue(result.isSuccess)
        assertEquals("Blocked by emergency stop.", result.getOrThrow())
        assertTrue("Emergency stop must block tap execution", fakeExecutor.taps.isEmpty())

        val req1 = capturedRequests[0]
        assertEquals("https://api.anthropic.com/v1/messages", req1.url)
        assertEquals("sk-ant-test-key-0001", req1.headers["x-api-key"])
        assertEquals(StandardApiToolLoopEngine.ANTHROPIC_API_VERSION, req1.headers["anthropic-version"])

        val body2 = json.parseToJsonElement(capturedRequests[1].bodyJson).jsonObject
        val toolResultBlock = body2["messages"]!!.jsonArray.last().jsonObject["content"]!!
            .jsonArray[0].jsonObject
        assertEquals("tool_result", toolResultBlock["type"]!!.jsonPrimitive.content)
        assertEquals("toolu_01", toolResultBlock["tool_use_id"]!!.jsonPrimitive.content)
        assertTrue(toolResultBlock["is_error"]!!.jsonPrimitive.boolean)

        assertTrue(events.any { it is SecondaryTurnEvent.ToolCallFinished && !it.success })
    }

    @Test
    fun `tool loop aborts after exceeding 8 tool rounds and redacts api key from errors`() = runTest {
        val dir = tempFolder.newFolder("loop-limit")
        val fakeExecutor = RecordingDeviceExecutor()
        val server = RealAndroidDeviceMcpServer(
            store = DevicePolicyAndAuditStore(dir),
            executor = fakeExecutor,
            safetyGuard = DeviceSafetyGuard(clockMs = { 40_000L }),
            clockMs = { 40_000L },
        )
        server.updatePolicy { it.copy(masterEnabled = true) }

        var apiCalls = 0
        val engine = StandardApiToolLoopEngine(
            deviceMcp = server,
            httpExecutor = HttpPostExecutor {
                apiCalls++
                HttpPostResponse(
                    statusCode = 200,
                    body = """
                        {
                          "choices":[
                            {
                              "message":{
                                "role":"assistant",
                                "content":null,
                                "tool_calls":[
                                  {"id":"c_$apiCalls","type":"function","function":{"name":"device_tap","arguments":"{\"x\":$apiCalls,\"y\":1}"}}
                                ]
                              }
                            }
                          ]
                        }
                    """.trimIndent(),
                )
            },
        )

        val profile = SecondaryApiProfile(
            id = "loop-max",
            name = "LoopMax",
            protocol = SecondaryApiProtocol.OPENAI_COMPATIBLE,
            baseUrl = "https://api.example.com/v1",
            modelId = "gpt-test",
            keyAlias = "alias_loop",
        )
        val events = mutableListOf<SecondaryTurnEvent>()
        val failedResult = engine.runTurn(
            profile = profile,
            apiKey = "sk-secret-never-leak-777",
            historyAndPrompt = listOf("user" to "Loop forever"),
            systemPrompt = "",
            onEvent = { events += it },
        )

        assertTrue(failedResult.isFailure)
        assertEquals("Must stop at 8 tool executions (9th inference pass refused)", 8, fakeExecutor.taps.size)
        assertEquals(9, apiCalls)
        assertTrue(events.last() is SecondaryTurnEvent.Failed)

        // Also check HTTP error redaction of API key
        val errorEngine = StandardApiToolLoopEngine(
            deviceMcp = server,
            httpExecutor = HttpPostExecutor {
                HttpPostResponse(
                    statusCode = 401,
                    body = """{"error":{"message":"Invalid key sk-secret-never-leak-777 provided"}}""",
                )
            },
        )
        val errEvents = mutableListOf<SecondaryTurnEvent>()
        val errRes = errorEngine.runTurn(
            profile = profile,
            apiKey = "sk-secret-never-leak-777",
            historyAndPrompt = listOf("user" to "Hi"),
            systemPrompt = "",
            onEvent = { errEvents += it },
        )
        assertTrue(errRes.isFailure)
        val errMsg = errRes.exceptionOrNull()?.message.orEmpty()
        assertFalse(errMsg.contains("sk-secret-never-leak-777"))
        assertTrue(errMsg.contains("[REDACTED]"))
    }

    @Test
    fun `vault encrypts with AES-256-GCM codec and profile store persists atomically without leaking plaintext keys`() = runTest {
        // 1. Verify AES-256-GCM envelope codec round-trip & tamper detection
        val keyGen = KeyGenerator.getInstance("AES").apply { init(256) }
        val secretKey = keyGen.generateKey()
        val rawChars = "sk-live-gcm-test-1234567890".toCharArray()
        val envelope = AesGcmSecretEnvelopeCodec.encryptChars(rawChars, secretKey)
        val decrypted = AesGcmSecretEnvelopeCodec.decryptToChars(envelope, secretKey)
        assertEquals("sk-live-gcm-test-1234567890", String(decrypted))
        decrypted.fill('\u0000')

        // Tamper ciphertext byte -> must fail AEAD authentication
        val rawEnvelope = Base64.getDecoder().decode(envelope)
        rawEnvelope[rawEnvelope.lastIndex] = (rawEnvelope[rawEnvelope.lastIndex].toInt() xor 0xFF).toByte()
        val tampered = Base64.getEncoder().encodeToString(rawEnvelope)
        assertTrue(runCatching { AesGcmSecretEnvelopeCodec.decryptToChars(tampered, secretKey) }.isFailure)

        // 2. Verify InMemoryApiKeyVault & SecondaryApiProfileStore atomic persistence + reload
        val dir = tempFolder.newFolder("profile-store")
        val vault = InMemoryApiKeyVault()
        val store = SecondaryApiProfileStore(
            storageDir = dir,
            keyVault = vault,
            clockMs = { 5_000L },
        )

        val profile = SecondaryApiProfile(
            id = "p-claude",
            name = "My Claude",
            protocol = SecondaryApiProtocol.ANTHROPIC_API,
            baseUrl = "https://api.anthropic.com/v1/",
            modelId = "claude-sonnet-4-20250514",
            keyAlias = "key_p_claude",
        )
        val rawApiKey = "sk-ant-api03-supersecret9876"
        val saved = store.saveProfileWithApiKey(profile, rawApiKey).getOrThrow()
        assertEquals("sk-a...9876", saved.maskedKeyPreview)
        assertEquals("https://api.anthropic.com/v1", saved.baseUrl)
        assertEquals(5_000L, saved.createdAtMs)

        store.setActiveBrainRoute(ActiveBrainRoute.SECONDARY_API)
        store.setActiveProfileId("p-claude").getOrThrow()

        // Disk JSON must exist without .tmp left behind and must NOT contain plaintext API key
        assertTrue(store.storeFile.isFile)
        assertFalse(File(dir, "${SecondaryApiProfileStore.STORAGE_FILE_NAME}.tmp").exists())
        val diskJson = store.storeFile.readText(Charsets.UTF_8)
        assertFalse("Plaintext API key must never be written to JSON store", diskJson.contains(rawApiKey))
        assertTrue(diskJson.contains("sk-a...9876"))

        // Reload store with same vault simulates cold restart
        val reloadedStore = SecondaryApiProfileStore(storageDir = dir, keyVault = vault)
        assertEquals(ActiveBrainRoute.SECONDARY_API, reloadedStore.stateFlow.value.activeBrainRoute)
        assertEquals("p-claude", reloadedStore.stateFlow.value.activeProfileId)
        assertEquals(1, reloadedStore.listProfiles().size)
        assertEquals(rawApiKey, reloadedStore.loadApiKeyForProfile("p-claude").getOrThrow())

        // Delete profile clears key from vault as well
        reloadedStore.deleteProfile("p-claude").getOrThrow()
        assertTrue(reloadedStore.listProfiles().isEmpty())
        assertNull(reloadedStore.stateFlow.value.activeProfileId)
        assertFalse(vault.hasApiKey("key_p_claude"))
    }

    private class RecordingDeviceExecutor : DeviceActionExecutor {
        val taps = mutableListOf<Pair<Int, Int>>()
        val inputs = mutableListOf<String>()

        override fun getUiTree(maxNodes: Int): Result<List<DeviceUiNode>> = Result.success(emptyList())
        override fun tap(x: Int, y: Int): Result<Unit> {
            taps += x to y
            return Result.success(Unit)
        }

        override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Result<Unit> =
            Result.success(Unit)

        override fun inputText(text: String): Result<Unit> {
            inputs += text
            return Result.success(Unit)
        }

        override fun globalAction(actionName: String): Result<Unit> = Result.success(Unit)
        override fun launchApp(packageName: String, blockedPackages: Set<String>): Result<String> =
            Result.success("Launched $packageName")

        override fun screenshot(): Result<String> = Result.success("ZmFrZQ==")
    }
}
