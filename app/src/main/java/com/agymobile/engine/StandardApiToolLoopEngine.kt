package com.agymobile.engine

import com.agymobile.contract.AndroidDeviceMcpContract
import com.agymobile.contract.McpToolCallRequest
import com.agymobile.contract.McpToolCallResult
import com.agymobile.contract.McpToolDescriptor
import com.agymobile.contract.SecondaryApiEngine
import com.agymobile.contract.SecondaryApiProfile
import com.agymobile.contract.SecondaryApiProtocol
import com.agymobile.contract.SecondaryTurnEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * HTTP POST request envelope used by [HttpPostExecutor] for protocol-agnostic testing and transport.
 */
data class HttpPostRequest(
    val url: String,
    val headers: Map<String, String>,
    val bodyJson: String,
    val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
) {
    companion object {
        const val DEFAULT_CONNECT_TIMEOUT_MS: Int = 15_000
        const val DEFAULT_READ_TIMEOUT_MS: Int = 90_000
    }
}

/**
 * HTTP response envelope returned by [HttpPostExecutor].
 */
data class HttpPostResponse(
    val statusCode: Int,
    val body: String,
)

/**
 * Pluggable HTTP POST transport; production uses [UrlConnectionHttpPostExecutor] (`HttpURLConnection`),
 * while pure JVM tests inject a deterministic mock transport.
 */
fun interface HttpPostExecutor {
    suspend fun post(request: HttpPostRequest): HttpPostResponse
}

/**
 * Zero-dependency `java.net.HttpURLConnection` POST executor running on [ioDispatcher].
 */
class UrlConnectionHttpPostExecutor(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : HttpPostExecutor {
    override suspend fun post(request: HttpPostRequest): HttpPostResponse = withContext(ioDispatcher) {
        val conn = (URL(request.url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = request.connectTimeoutMs
            readTimeout = request.readTimeoutMs
            doInput = true
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            for ((k, v) in request.headers) {
                setRequestProperty(k, v)
            }
        }
        try {
            val payloadBytes = request.bodyJson.toByteArray(StandardCharsets.UTF_8)
            conn.setFixedLengthStreamingMode(payloadBytes.size)
            conn.outputStream.use { it.write(payloadBytes) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
            HttpPostResponse(statusCode = code, body = body)
        } finally {
            conn.disconnect()
        }
    }
}

/**
 * Universal BYO-API multi-round tool-calling loop engine supporting:
 * - [SecondaryApiProtocol.OPENAI_COMPATIBLE] (`POST <baseUrl>/chat/completions`)
 * - [SecondaryApiProtocol.GEMINI_API] (`POST <baseUrl>/models/<model>:generateContent`)
 * - [SecondaryApiProtocol.ANTHROPIC_API] (`POST <baseUrl>/messages`)
 *
 * Bridges local Android Device MCP tools up to [maxToolRounds] (default 8) rounds per turn,
 * inheriting all `DeviceSafetyGuard` and emergency-stop protections inside the tool invoker.
 */
class StandardApiToolLoopEngine(
    private val toolsProvider: () -> List<McpToolDescriptor>,
    private val toolInvoker: suspend (McpToolCallRequest) -> McpToolCallResult,
    private val httpExecutor: HttpPostExecutor = UrlConnectionHttpPostExecutor(),
    private val maxToolRounds: Int = DEFAULT_MAX_TOOL_ROUNDS,
) : SecondaryApiEngine {

    constructor(
        deviceMcp: AndroidDeviceMcpContract,
        httpExecutor: HttpPostExecutor = UrlConnectionHttpPostExecutor(),
        maxToolRounds: Int = DEFAULT_MAX_TOOL_ROUNDS,
    ) : this(
        toolsProvider = { deviceMcp.tools },
        toolInvoker = { request -> deviceMcp.invokeTool(request) },
        httpExecutor = httpExecutor,
        maxToolRounds = maxToolRounds,
    )

    init {
        require(maxToolRounds in 1..32) { "maxToolRounds must be in 1..32, got $maxToolRounds" }
    }

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        isLenient = true
    }

    private data class ParsedToolCall(
        val id: String,
        val name: String,
        val argumentsJson: String,
        val argumentsObject: JsonObject,
    )

    private data class ExecutedToolCall(
        val call: ParsedToolCall,
        val result: McpToolCallResult,
        val resultString: String,
        val resultJsonObject: JsonObject,
    )

    override suspend fun runTurn(
        profile: SecondaryApiProfile,
        apiKey: String,
        historyAndPrompt: List<Pair<String, String>>,
        systemPrompt: String,
        onEvent: (SecondaryTurnEvent) -> Unit,
    ): Result<String> {
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) {
            val msg = "Secondary API key is missing or blank."
            onEvent(SecondaryTurnEvent.Failed(msg))
            return Result.failure(IllegalArgumentException(msg))
        }
        val cleanBaseUrl = profile.baseUrl.trim().trimEnd('/')
        if (!cleanBaseUrl.startsWith("https://") && !cleanBaseUrl.startsWith("http://")) {
            val msg = "Invalid Secondary API baseUrl '${profile.baseUrl}'."
            onEvent(SecondaryTurnEvent.Failed(msg))
            return Result.failure(IllegalArgumentException(msg))
        }
        val cleanModel = profile.modelId.trim()
        if (cleanModel.isEmpty()) {
            val msg = "Secondary API modelId must not be blank."
            onEvent(SecondaryTurnEvent.Failed(msg))
            return Result.failure(IllegalArgumentException(msg))
        }

        val attachedTools = if (profile.attachDeviceMcpTools) toolsProvider() else emptyList()
        val effectiveSystem = buildEffectiveSystemPrompt(systemPrompt, historyAndPrompt)
        val conversationTurns = historyAndPrompt
            .filterNot { (role, _) -> role.trim().equals("system", ignoreCase = true) }
            .filter { (_, content) -> content.isNotBlank() }

        if (conversationTurns.isEmpty()) {
            val msg = "At least one non-empty user/assistant message is required."
            onEvent(SecondaryTurnEvent.Failed(msg))
            return Result.failure(IllegalArgumentException(msg))
        }

        return try {
            when (profile.protocol) {
                SecondaryApiProtocol.OPENAI_COMPATIBLE -> runOpenAiLoop(
                    profile = profile.copy(baseUrl = cleanBaseUrl, modelId = cleanModel),
                    apiKey = cleanKey,
                    turns = conversationTurns,
                    systemPrompt = effectiveSystem,
                    tools = attachedTools,
                    onEvent = onEvent,
                )

                SecondaryApiProtocol.GEMINI_API -> runGeminiLoop(
                    profile = profile.copy(baseUrl = cleanBaseUrl, modelId = cleanModel),
                    apiKey = cleanKey,
                    turns = conversationTurns,
                    systemPrompt = effectiveSystem,
                    tools = attachedTools,
                    onEvent = onEvent,
                )

                SecondaryApiProtocol.ANTHROPIC_API -> runAnthropicLoop(
                    profile = profile.copy(baseUrl = cleanBaseUrl, modelId = cleanModel),
                    apiKey = cleanKey,
                    turns = conversationTurns,
                    systemPrompt = effectiveSystem,
                    tools = attachedTools,
                    onEvent = onEvent,
                )
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            val safeMsg = redactSecret(t.message ?: t.javaClass.simpleName, cleanKey)
            onEvent(SecondaryTurnEvent.Failed(safeMsg))
            Result.failure(IllegalStateException(safeMsg, t))
        }
    }

    // ---- OpenAI Compatible Loop ----

    private suspend fun runOpenAiLoop(
        profile: SecondaryApiProfile,
        apiKey: String,
        turns: List<Pair<String, String>>,
        systemPrompt: String,
        tools: List<McpToolDescriptor>,
        onEvent: (SecondaryTurnEvent) -> Unit,
    ): Result<String> {
        val url = resolveOpenAiUrl(profile.baseUrl)
        val headers = mapOf(
            "Authorization" to "Bearer $apiKey",
            "Content-Type" to "application/json; charset=utf-8",
            "Accept" to "application/json",
        )
        val messages = mutableListOf<JsonObject>()
        if (systemPrompt.isNotBlank()) {
            messages += buildJsonObject {
                put("role", "system")
                put("content", systemPrompt)
            }
        }
        for ((rawRole, content) in turns) {
            val role = when (rawRole.trim().lowercase()) {
                "assistant", "model" -> "assistant"
                else -> "user"
            }
            messages += buildJsonObject {
                put("role", role)
                put("content", content)
            }
        }

        val toolsJson = if (tools.isNotEmpty()) {
            buildJsonArray {
                for (tool in tools) {
                    add(
                        buildJsonObject {
                            put("type", "function")
                            put(
                                "function",
                                buildJsonObject {
                                    put("name", tool.name)
                                    put("description", tool.description)
                                    put("parameters", parseToolSchemaObject(tool.inputSchemaJson))
                                },
                            )
                        },
                    )
                }
            }
        } else {
            null
        }

        for (round in 1..(maxToolRounds + 1)) {
            val requestObj = buildJsonObject {
                put("model", profile.modelId)
                put("messages", JsonArray(messages))
                if (toolsJson != null) {
                    put("tools", toolsJson)
                    put("tool_choice", "auto")
                }
            }
            val response = executeHttpPost(url, headers, json.encodeToString(requestObj), apiKey)
                .getOrElse { err ->
                    val safeMsg = redactSecret(err.message ?: "OpenAI HTTP request failed", apiKey)
                    onEvent(SecondaryTurnEvent.Failed(safeMsg))
                    return Result.failure(IOException(safeMsg, err))
                }

            val root = runCatching { json.parseToJsonElement(response.body).jsonObject }.getOrElse { err ->
                val msg = "Malformed OpenAI JSON response: ${err.message}"
                onEvent(SecondaryTurnEvent.Failed(msg))
                return Result.failure(IllegalStateException(msg, err))
            }

            val firstChoice = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject
                ?: return failTurn("OpenAI response missing choices[0].", onEvent)
            val messageObj = firstChoice["message"]?.jsonObject
                ?: return failTurn("OpenAI response missing choices[0].message.", onEvent)

            val text = extractOpenAiMessageText(messageObj["content"])
            val rawToolCalls = (messageObj["tool_calls"] as? JsonArray).orEmpty()

            if (rawToolCalls.isEmpty()) {
                if (text.isNotEmpty()) {
                    onEvent(SecondaryTurnEvent.DeltaText(text))
                }
                onEvent(SecondaryTurnEvent.Completed(finalText = text, roundsUsed = round))
                return Result.success(text)
            }

            if (round > maxToolRounds) {
                return failTurn("Exceeded maximum tool-calling rounds ($maxToolRounds).", onEvent)
            }

            val parsedCalls = rawToolCalls.mapIndexed { idx, item ->
                val callObj = item.jsonObject
                val id = callObj["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: "call_${round}_$idx"
                val fnObj = callObj["function"]?.jsonObject
                    ?: throw IllegalStateException("OpenAI tool_calls[$idx] missing 'function'.")
                val name = fnObj["name"]?.jsonPrimitive?.contentOrNull
                    ?: throw IllegalStateException("OpenAI tool_calls[$idx].function missing 'name'.")
                val (argsJson, argsObj) = normalizeToolArguments(fnObj["arguments"])
                ParsedToolCall(
                    id = id,
                    name = name,
                    argumentsJson = argsJson,
                    argumentsObject = argsObj,
                )
            }

            messages += buildJsonObject {
                put("role", "assistant")
                if (text.isNotEmpty()) {
                    put("content", text)
                } else {
                    put("content", JsonNull)
                }
                put("tool_calls", JsonArray(rawToolCalls))
            }

            val executed = executeToolCalls(parsedCalls, onEvent)
            for (item in executed) {
                messages += buildJsonObject {
                    put("role", "tool")
                    put("tool_call_id", item.call.id)
                    put("name", item.call.name)
                    put("content", item.resultString)
                }
            }
        }

        return failTurn("Exceeded maximum tool-calling rounds ($maxToolRounds).", onEvent)
    }

    // ---- Gemini REST API Loop ----

    private suspend fun runGeminiLoop(
        profile: SecondaryApiProfile,
        apiKey: String,
        turns: List<Pair<String, String>>,
        systemPrompt: String,
        tools: List<McpToolDescriptor>,
        onEvent: (SecondaryTurnEvent) -> Unit,
    ): Result<String> {
        val url = resolveGeminiUrl(profile.baseUrl, profile.modelId)
        val headers = mapOf(
            "x-goog-api-key" to apiKey,
            "Content-Type" to "application/json; charset=utf-8",
            "Accept" to "application/json",
        )
        val contents = mutableListOf<JsonObject>()
        for ((rawRole, content) in turns) {
            val role = when (rawRole.trim().lowercase()) {
                "assistant", "model" -> "model"
                else -> "user"
            }
            contents += buildJsonObject {
                put("role", role)
                put(
                    "parts",
                    buildJsonArray {
                        add(buildJsonObject { put("text", content) })
                    },
                )
            }
        }

        val toolsJson = if (tools.isNotEmpty()) {
            buildJsonArray {
                add(
                    buildJsonObject {
                        put(
                            "functionDeclarations",
                            buildJsonArray {
                                for (tool in tools) {
                                    add(
                                        buildJsonObject {
                                            put("name", tool.name)
                                            put("description", tool.description)
                                            put(
                                                "parameters",
                                                sanitizeSchemaForGemini(parseToolSchemaObject(tool.inputSchemaJson)),
                                            )
                                        },
                                    )
                                }
                            },
                        )
                    },
                )
            }
        } else {
            null
        }

        for (round in 1..(maxToolRounds + 1)) {
            val requestObj = buildJsonObject {
                if (systemPrompt.isNotBlank()) {
                    put(
                        "systemInstruction",
                        buildJsonObject {
                            put(
                                "parts",
                                buildJsonArray {
                                    add(buildJsonObject { put("text", systemPrompt) })
                                },
                            )
                        },
                    )
                }
                put("contents", JsonArray(contents))
                if (toolsJson != null) {
                    put("tools", toolsJson)
                }
            }

            val response = executeHttpPost(url, headers, json.encodeToString(requestObj), apiKey)
                .getOrElse { err ->
                    val safeMsg = redactSecret(err.message ?: "Gemini HTTP request failed", apiKey)
                    onEvent(SecondaryTurnEvent.Failed(safeMsg))
                    return Result.failure(IOException(safeMsg, err))
                }

            val root = runCatching { json.parseToJsonElement(response.body).jsonObject }.getOrElse { err ->
                val msg = "Malformed Gemini JSON response: ${err.message}"
                onEvent(SecondaryTurnEvent.Failed(msg))
                return Result.failure(IllegalStateException(msg, err))
            }

            val candidateContent = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject?.get("content")?.jsonObject
                ?: return failTurn("Gemini response missing candidates[0].content.", onEvent)
            val parts = (candidateContent["parts"] as? JsonArray).orEmpty()

            val textBuilder = StringBuilder()
            val parsedCalls = mutableListOf<ParsedToolCall>()
            for ((idx, partElem) in parts.withIndex()) {
                val partObj = partElem as? JsonObject ?: continue
                val isThought = partObj["thought"]?.jsonPrimitive?.booleanOrNull == true
                val partText = partObj["text"]?.jsonPrimitive?.contentOrNull
                if (!isThought && !partText.isNullOrEmpty()) {
                    textBuilder.append(partText)
                }
                val fnCall = partObj["functionCall"] as? JsonObject
                if (fnCall != null) {
                    val name = fnCall["name"]?.jsonPrimitive?.contentOrNull
                        ?: throw IllegalStateException("Gemini functionCall[$idx] missing 'name'.")
                    val (argsJson, argsObj) = normalizeToolArguments(fnCall["args"])
                    parsedCalls += ParsedToolCall(
                        id = "gemini_${round}_$idx",
                        name = name,
                        argumentsJson = argsJson,
                        argumentsObject = argsObj,
                    )
                }
            }

            val finalText = textBuilder.toString()
            if (parsedCalls.isEmpty()) {
                if (finalText.isNotEmpty()) {
                    onEvent(SecondaryTurnEvent.DeltaText(finalText))
                }
                onEvent(SecondaryTurnEvent.Completed(finalText = finalText, roundsUsed = round))
                return Result.success(finalText)
            }

            if (round > maxToolRounds) {
                return failTurn("Exceeded maximum tool-calling rounds ($maxToolRounds).", onEvent)
            }

            contents += buildJsonObject {
                put("role", "model")
                put("parts", JsonArray(parts))
            }

            val executed = executeToolCalls(parsedCalls, onEvent)
            contents += buildJsonObject {
                put("role", "user")
                put(
                    "parts",
                    buildJsonArray {
                        for (item in executed) {
                            add(
                                buildJsonObject {
                                    put(
                                        "functionResponse",
                                        buildJsonObject {
                                            put("name", item.call.name)
                                            put("response", item.resultJsonObject)
                                        },
                                    )
                                },
                            )
                        }
                    },
                )
            }
        }

        return failTurn("Exceeded maximum tool-calling rounds ($maxToolRounds).", onEvent)
    }

    // ---- Anthropic Messages API Loop ----

    private suspend fun runAnthropicLoop(
        profile: SecondaryApiProfile,
        apiKey: String,
        turns: List<Pair<String, String>>,
        systemPrompt: String,
        tools: List<McpToolDescriptor>,
        onEvent: (SecondaryTurnEvent) -> Unit,
    ): Result<String> {
        val url = resolveAnthropicUrl(profile.baseUrl)
        val headers = mapOf(
            "x-api-key" to apiKey,
            "anthropic-version" to ANTHROPIC_API_VERSION,
            "Content-Type" to "application/json; charset=utf-8",
            "Accept" to "application/json",
        )
        val messages = mutableListOf<JsonObject>()
        for ((rawRole, content) in turns) {
            val role = when (rawRole.trim().lowercase()) {
                "assistant", "model" -> "assistant"
                else -> "user"
            }
            messages += buildJsonObject {
                put("role", role)
                put("content", content)
            }
        }

        val toolsJson = if (tools.isNotEmpty()) {
            buildJsonArray {
                for (tool in tools) {
                    add(
                        buildJsonObject {
                            put("name", tool.name)
                            put("description", tool.description)
                            put("input_schema", parseToolSchemaObject(tool.inputSchemaJson))
                        },
                    )
                }
            }
        } else {
            null
        }

        for (round in 1..(maxToolRounds + 1)) {
            val requestObj = buildJsonObject {
                put("model", profile.modelId)
                put("max_tokens", DEFAULT_ANTHROPIC_MAX_TOKENS)
                if (systemPrompt.isNotBlank()) {
                    put("system", systemPrompt)
                }
                put("messages", JsonArray(messages))
                if (toolsJson != null) {
                    put("tools", toolsJson)
                }
            }

            val response = executeHttpPost(url, headers, json.encodeToString(requestObj), apiKey)
                .getOrElse { err ->
                    val safeMsg = redactSecret(err.message ?: "Anthropic HTTP request failed", apiKey)
                    onEvent(SecondaryTurnEvent.Failed(safeMsg))
                    return Result.failure(IOException(safeMsg, err))
                }

            val root = runCatching { json.parseToJsonElement(response.body).jsonObject }.getOrElse { err ->
                val msg = "Malformed Anthropic JSON response: ${err.message}"
                onEvent(SecondaryTurnEvent.Failed(msg))
                return Result.failure(IllegalStateException(msg, err))
            }

            val contentBlocks = (root["content"] as? JsonArray)
                ?: return failTurn("Anthropic response missing 'content' array.", onEvent)

            val textBuilder = StringBuilder()
            val parsedCalls = mutableListOf<ParsedToolCall>()
            for ((idx, blockElem) in contentBlocks.withIndex()) {
                val block = blockElem as? JsonObject ?: continue
                when (block["type"]?.jsonPrimitive?.contentOrNull) {
                    "text" -> {
                        block["text"]?.jsonPrimitive?.contentOrNull?.let { textBuilder.append(it) }
                    }
                    "tool_use" -> {
                        val id = block["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                            ?: "toolu_${round}_$idx"
                        val name = block["name"]?.jsonPrimitive?.contentOrNull
                            ?: throw IllegalStateException("Anthropic tool_use[$idx] missing 'name'.")
                        val (argsJson, argsObj) = normalizeToolArguments(block["input"])
                        parsedCalls += ParsedToolCall(
                            id = id,
                            name = name,
                            argumentsJson = argsJson,
                            argumentsObject = argsObj,
                        )
                    }
                }
            }

            val finalText = textBuilder.toString()
            if (parsedCalls.isEmpty()) {
                if (finalText.isNotEmpty()) {
                    onEvent(SecondaryTurnEvent.DeltaText(finalText))
                }
                onEvent(SecondaryTurnEvent.Completed(finalText = finalText, roundsUsed = round))
                return Result.success(finalText)
            }

            if (round > maxToolRounds) {
                return failTurn("Exceeded maximum tool-calling rounds ($maxToolRounds).", onEvent)
            }

            messages += buildJsonObject {
                put("role", "assistant")
                put("content", contentBlocks)
            }

            val executed = executeToolCalls(parsedCalls, onEvent)
            messages += buildJsonObject {
                put("role", "user")
                put(
                    "content",
                    buildJsonArray {
                        for (item in executed) {
                            add(
                                buildJsonObject {
                                    put("type", "tool_result")
                                    put("tool_use_id", item.call.id)
                                    put("content", item.resultString)
                                    put("is_error", !item.result.success)
                                },
                            )
                        }
                    },
                )
            }
        }

        return failTurn("Exceeded maximum tool-calling rounds ($maxToolRounds).", onEvent)
    }

    // ---- Shared Execution & Normalization Helpers ----

    private suspend fun executeToolCalls(
        calls: List<ParsedToolCall>,
        onEvent: (SecondaryTurnEvent) -> Unit,
    ): List<ExecutedToolCall> {
        val executed = ArrayList<ExecutedToolCall>(calls.size)
        for (call in calls) {
            onEvent(
                SecondaryTurnEvent.ToolCallStarted(
                    toolName = call.name,
                    argsSummary = summarizeToolArgsForEvent(call.name, call.argumentsObject),
                ),
            )
            val result = try {
                toolInvoker(
                    McpToolCallRequest(
                        toolName = call.name,
                        argumentsJson = call.argumentsJson,
                    ),
                )
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                McpToolCallResult(
                    success = false,
                    errorMessage = t.message ?: t.javaClass.simpleName,
                )
            }

            val (resultString, resultObject) = encodeToolResult(result)
            onEvent(
                SecondaryTurnEvent.ToolCallFinished(
                    toolName = call.name,
                    success = result.success,
                    resultSummary = summarizeToolResultForEvent(result, resultString),
                ),
            )
            executed += ExecutedToolCall(
                call = call,
                result = result,
                resultString = resultString,
                resultJsonObject = resultObject,
            )
        }
        return executed
    }

    private suspend fun executeHttpPost(
        url: String,
        headers: Map<String, String>,
        bodyJson: String,
        apiKey: String,
    ): Result<HttpPostResponse> {
        val response = try {
            httpExecutor.post(
                HttpPostRequest(
                    url = url,
                    headers = headers,
                    bodyJson = bodyJson,
                ),
            )
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            return Result.failure(IOException(redactSecret(t.message ?: t.javaClass.simpleName, apiKey), t))
        }

        if (response.statusCode !in 200..299) {
            val detail = extractErrorMessage(response.body)
            val safeDetail = redactSecret(detail, apiKey)
            return Result.failure(
                IOException("HTTP ${response.statusCode}: $safeDetail"),
            )
        }
        return Result.success(response)
    }

    private fun encodeToolResult(result: McpToolCallResult): Pair<String, JsonObject> {
        return if (result.success) {
            val rawOut = result.outputJson?.takeIf { it.isNotBlank() } ?: """{"status":"ok"}"""
            val parsedObj = runCatching { json.parseToJsonElement(rawOut) as? JsonObject }.getOrNull()
            val obj = parsedObj ?: buildJsonObject {
                put("status", "ok")
                put("output", rawOut)
            }
            rawOut to obj
        } else {
            val errMsg = result.errorMessage?.takeIf { it.isNotBlank() } ?: "Tool execution failed"
            val obj = buildJsonObject {
                put("status", "error")
                put("error", errMsg)
            }
            json.encodeToString(obj) to obj
        }
    }

    private fun parseToolSchemaObject(schemaJson: String): JsonObject {
        if (schemaJson.isBlank()) {
            return buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {})
            }
        }
        return runCatching { json.parseToJsonElement(schemaJson).jsonObject }.getOrElse {
            buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {})
            }
        }
    }

    private fun sanitizeSchemaForGemini(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> buildJsonObject {
            for ((k, v) in element) {
                if (k in GEMINI_UNSUPPORTED_SCHEMA_KEYS) continue
                put(k, sanitizeSchemaForGemini(v))
            }
            if (!element.containsKey("properties") &&
                element["type"]?.jsonPrimitive?.contentOrNull.equals("object", ignoreCase = true)
            ) {
                put("properties", buildJsonObject {})
            }
        }
        is JsonArray -> buildJsonArray {
            for (item in element) {
                add(sanitizeSchemaForGemini(item))
            }
        }
        else -> element
    }

    private fun normalizeToolArguments(raw: JsonElement?): Pair<String, JsonObject> = when (raw) {
        null, JsonNull -> "{}" to buildJsonObject {}
        is JsonObject -> json.encodeToString(raw) to raw
        is JsonPrimitive -> {
            val text = raw.contentOrNull?.trim().orEmpty()
            if (text.isEmpty()) {
                "{}" to buildJsonObject {}
            } else {
                val parsed = runCatching { json.parseToJsonElement(text).jsonObject }.getOrElse {
                    buildJsonObject { put("raw", text) }
                }
                json.encodeToString(parsed) to parsed
            }
        }
        else -> "{}" to buildJsonObject {}
    }

    private fun extractOpenAiMessageText(contentElem: JsonElement?): String = when (contentElem) {
        null, JsonNull -> ""
        is JsonPrimitive -> contentElem.contentOrNull.orEmpty()
        is JsonArray -> buildString {
            for (item in contentElem) {
                val obj = item as? JsonObject ?: continue
                val text = obj["text"]?.jsonPrimitive?.contentOrNull
                if (!text.isNullOrEmpty()) append(text)
            }
        }
        else -> ""
    }

    private fun buildEffectiveSystemPrompt(
        systemPrompt: String,
        historyAndPrompt: List<Pair<String, String>>,
    ): String {
        val parts = mutableListOf<String>()
        systemPrompt.trim().takeIf { it.isNotEmpty() }?.let { parts += it }
        for ((role, content) in historyAndPrompt) {
            if (role.trim().equals("system", ignoreCase = true) && content.isNotBlank()) {
                parts += content.trim()
            }
        }
        return parts.joinToString("\n\n")
    }

    private fun summarizeToolArgsForEvent(toolName: String, argsObj: JsonObject): String {
        val isSensitiveTextTool = toolName in SENSITIVE_TEXT_TOOLS
        val sanitized = buildJsonObject {
            for ((k, v) in argsObj) {
                if (isSensitiveTextTool && (k == "text" || k == "replyText")) {
                    val len = (v as? JsonPrimitive)?.contentOrNull?.length ?: 0
                    put(k, "[REDACTED len=$len]")
                } else {
                    put(k, v)
                }
            }
        }
        val raw = json.encodeToString(sanitized)
        return if (raw.length > MAX_EVENT_SUMMARY_CHARS) {
            raw.take(MAX_EVENT_SUMMARY_CHARS) + "..."
        } else {
            raw
        }
    }

    private fun summarizeToolResultForEvent(
        result: McpToolCallResult,
        resultString: String,
    ): String {
        if (!result.success) {
            val err = result.errorMessage ?: "Tool call failed"
            return err.take(MAX_EVENT_SUMMARY_CHARS)
        }
        // Avoid dumping base64 image strings or raw clipboard payloads into event summaries
        val parsed = runCatching { json.parseToJsonElement(resultString) as? JsonObject }.getOrNull()
        if (parsed != null && parsed.containsKey("base64")) {
            val w = parsed["width"]?.jsonPrimitive?.contentOrNull ?: "?"
            val h = parsed["height"]?.jsonPrimitive?.contentOrNull ?: "?"
            val sz = parsed["sizeBytes"]?.jsonPrimitive?.contentOrNull ?: "?"
            return "screenshot(${w}x${h}, ${sz}B)"
        }
        return if (resultString.length > MAX_EVENT_SUMMARY_CHARS) {
            resultString.take(MAX_EVENT_SUMMARY_CHARS) + "..."
        } else {
            resultString
        }
    }

    private fun extractErrorMessage(body: String): String {
        val trimmed = body.trim()
        if (trimmed.isEmpty()) return "Empty error response"
        val parsed = runCatching { json.parseToJsonElement(trimmed).jsonObject }.getOrNull()
        val msg = parsed?.get("error")?.let { errElem ->
            when (errElem) {
                is JsonObject -> errElem["message"]?.jsonPrimitive?.contentOrNull
                is JsonPrimitive -> errElem.contentOrNull
                else -> null
            }
        } ?: parsed?.get("message")?.jsonPrimitive?.contentOrNull
        return (msg ?: trimmed).take(400)
    }

    private fun failTurn(
        message: String,
        onEvent: (SecondaryTurnEvent) -> Unit,
    ): Result<String> {
        onEvent(SecondaryTurnEvent.Failed(message))
        return Result.failure(IllegalStateException(message))
    }

    private fun redactSecret(raw: String, apiKey: String): String {
        var sanitized = raw
        val trimmed = apiKey.trim()
        if (trimmed.length >= 4) {
            sanitized = sanitized.replace(trimmed, "[REDACTED]")
        }
        if (apiKey.length >= 4) {
            sanitized = sanitized.replace(apiKey, "[REDACTED]")
        }
        return SshLogRedactorProxy.redactAuthHeader(sanitized)
    }

    private fun resolveOpenAiUrl(baseUrl: String): String {
        val clean = baseUrl.trimEnd('/')
        return if (clean.endsWith("/chat/completions")) clean else "$clean/chat/completions"
    }

    private fun resolveGeminiUrl(baseUrl: String, modelId: String): String {
        val clean = baseUrl.trimEnd('/')
        if (clean.endsWith(":generateContent")) return clean
        val cleanModel = modelId.removePrefix("models/").trim()
        val encodedModel = URLEncoder.encode(cleanModel, StandardCharsets.UTF_8.name()).replace("+", "%20")
        return "$clean/models/$encodedModel:generateContent"
    }

    private fun resolveAnthropicUrl(baseUrl: String): String {
        val clean = baseUrl.trimEnd('/')
        return if (clean.endsWith("/messages")) clean else "$clean/messages"
    }

    private object SshLogRedactorProxy {
        private val authHeaderRegex = Regex("""(?i)(Authorization\s*:\s*Bearer\s+)(\S+)""")
        private val apiKeyHeaderRegex = Regex("""(?i)((?:x-api-key|x-goog-api-key)\s*[:=]\s*)(\S+)""")

        fun redactAuthHeader(raw: String): String {
            var out = authHeaderRegex.replace(raw) { "${it.groupValues[1]}[REDACTED]" }
            out = apiKeyHeaderRegex.replace(out) { "${it.groupValues[1]}[REDACTED]" }
            return out
        }
    }

    companion object {
        const val DEFAULT_MAX_TOOL_ROUNDS: Int = 8
        const val ANTHROPIC_API_VERSION: String = "2023-06-01"
        const val DEFAULT_ANTHROPIC_MAX_TOKENS: Int = 4096
        private const val MAX_EVENT_SUMMARY_CHARS: Int = 240

        private val GEMINI_UNSUPPORTED_SCHEMA_KEYS: Set<String> = setOf(
            "default",
            "minimum",
            "maximum",
            "exclusiveMinimum",
            "exclusiveMaximum",
            "minLength",
            "maxLength",
            "additionalProperties",
            "\$schema",
            "pattern",
        )

        private val SENSITIVE_TEXT_TOOLS: Set<String> = setOf(
            "device_input_text",
            "device_clipboard",
            "device_reply_notification",
        )
    }
}
