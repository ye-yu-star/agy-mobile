package com.agymobile.mcp.ssh

import com.agymobile.contract.McpToolCallRequest
import com.agymobile.contract.McpToolCallResult
import com.agymobile.contract.McpToolDescriptor
import com.agymobile.contract.SshMcpEndpointInfo
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight local-only (`127.0.0.1`, ephemeral OS port) JSON-RPC 2.0 MCP HTTP server.
 *
 * Security invariants:
 * - Binds strictly to IPv4 loopback `127.0.0.1` (never `0.0.0.0`).
 * - Requires `Authorization: Bearer <per-session-256bit-token>` checked in constant time on every
 *   request to block cross-app local port access on Android.
 * - Caps incoming request body size to [maxRequestBodyBytes] to prevent local memory exhaustion.
 */
class LocalLoopbackMcpHttpServer(
    private val serverName: String,
    private val serverVersion: String = "1.0.0",
    private val rpcPath: String = DEFAULT_RPC_PATH,
    private val toolsProvider: () -> List<McpToolDescriptor>,
    private val toolInvoker: suspend (McpToolCallRequest) -> McpToolCallResult,
    private val maxRequestBodyBytes: Int = DEFAULT_MAX_REQUEST_BODY_BYTES,
    private val socketTimeoutMs: Int = DEFAULT_SOCKET_TIMEOUT_MS,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    private val running = AtomicBoolean(false)
    private val lock = Any()

    private var serverSocket: ServerSocket? = null
    private var acceptExecutor: ExecutorService? = null
    private var workerExecutor: ExecutorService? = null
    private var currentEndpoint: SshMcpEndpointInfo? = null

    val isRunning: Boolean
        get() = running.get()

    val endpointInfo: SshMcpEndpointInfo?
        get() = synchronized(lock) { currentEndpoint }

    /**
     * Binds strictly to `127.0.0.1` on a random free port and starts accepting JSON-RPC 2.0 MCP
     * requests. Idempotent if already running.
     */
    fun start(): SshMcpEndpointInfo = synchronized(lock) {
        currentEndpoint?.let { if (running.get()) return it }

        val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        val socket = ServerSocket(0, 16, loopback)
        val token = generateBearerToken()
        val endpoint = SshMcpEndpointInfo(
            host = LOOPBACK_HOST,
            port = socket.localPort,
            rpcPath = rpcPath,
            authToken = token,
        )

        val acceptPool = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "ssh-mcp-accept-${socket.localPort}").apply { isDaemon = true }
        }
        val workerPool = Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "ssh-mcp-worker-${socket.localPort}").apply { isDaemon = true }
        }

        serverSocket = socket
        acceptExecutor = acceptPool
        workerExecutor = workerPool
        currentEndpoint = endpoint
        running.set(true)

        acceptPool.execute { acceptLoop(socket, token, workerPool) }
        endpoint
    }

    /**
     * Cleanly closes the listening socket and stops worker threads, releasing the loopback port.
     */
    fun stop() {
        val socketToClose: ServerSocket?
        val acceptToStop: ExecutorService?
        val workersToStop: ExecutorService?
        synchronized(lock) {
            running.set(false)
            socketToClose = serverSocket
            acceptToStop = acceptExecutor
            workersToStop = workerExecutor
            serverSocket = null
            acceptExecutor = null
            workerExecutor = null
            currentEndpoint = null
        }

        runCatching { socketToClose?.close() }
        acceptToStop?.shutdownNow()
        workersToStop?.shutdownNow()
        runCatching { acceptToStop?.awaitTermination(1, TimeUnit.SECONDS) }
        runCatching { workersToStop?.awaitTermination(1, TimeUnit.SECONDS) }
    }

    private fun acceptLoop(
        socket: ServerSocket,
        expectedToken: String,
        workerPool: ExecutorService,
    ) {
        while (running.get() && !socket.isClosed) {
            try {
                val client = socket.accept()
                workerPool.execute { handleClient(client, expectedToken) }
            } catch (_: SocketException) {
                // Expected when stop() closes ServerSocket.
                break
            } catch (_: IOException) {
                if (!running.get() || socket.isClosed) break
            }
        }
    }

    private fun handleClient(client: Socket, expectedToken: String) {
        client.use { socket ->
            runCatching {
                socket.soTimeout = socketTimeoutMs
                val input = BufferedInputStream(socket.getInputStream())
                val requestLine = readAsciiLine(input) ?: return
                val parts = requestLine.trim().split(' ')
                if (parts.size < 2) {
                    writeHttpResponse(socket, 400, "Bad Request", """{"error":"Malformed HTTP request line"}""")
                    return
                }
                val method = parts[0].uppercase()
                val path = parts[1].substringBefore('?')

                val headers = linkedMapOf<String, String>()
                while (true) {
                    val line = readAsciiLine(input) ?: break
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        val key = line.substring(0, colon).trim().lowercase()
                        val value = line.substring(colon + 1).trim()
                        headers[key] = value
                    }
                }

                if (!isAuthorized(headers["authorization"], expectedToken)) {
                    writeHttpResponse(
                        socket = socket,
                        statusCode = 401,
                        reason = "Unauthorized",
                        body = """{"error":"Missing or invalid Bearer token"}""",
                    )
                    return
                }

                if (path != rpcPath) {
                    writeHttpResponse(
                        socket = socket,
                        statusCode = 404,
                        reason = "Not Found",
                        body = """{"error":"Not found"}""",
                    )
                    return
                }

                if (method != "POST") {
                    writeHttpResponse(
                        socket = socket,
                        statusCode = 405,
                        reason = "Method Not Allowed",
                        body = """{"error":"Only POST is allowed on $rpcPath"}""",
                    )
                    return
                }

                val contentLength = headers["content-length"]?.toIntOrNull()
                if (contentLength == null || contentLength < 0) {
                    writeHttpResponse(
                        socket = socket,
                        statusCode = 411,
                        reason = "Length Required",
                        body = """{"error":"Valid Content-Length header is required"}""",
                    )
                    return
                }
                if (contentLength > maxRequestBodyBytes) {
                    writeHttpResponse(
                        socket = socket,
                        statusCode = 413,
                        reason = "Payload Too Large",
                        body = """{"error":"Request body exceeds $maxRequestBodyBytes bytes"}""",
                    )
                    return
                }

                val bodyBytes = readExactBytes(input, contentLength)
                val bodyText = String(bodyBytes, StandardCharsets.UTF_8)
                val rpcResponse = handleJsonRpcPayload(bodyText)
                if (rpcResponse == null) {
                    writeHttpResponse(socket, 202, "Accepted", "")
                } else {
                    writeHttpResponse(socket, 200, "OK", rpcResponse)
                }
            }
        }
    }

    /**
     * Handles a single JSON-RPC 2.0 MCP payload and returns the serialized JSON response, or
     * `null` for notifications that expect no body.
     */
    internal fun handleJsonRpcPayload(rawBody: String): String? {
        val root = runCatching {
            json.parseToJsonElement(rawBody).jsonObject
        }.getOrElse {
            return encodeJsonRpcError(id = JsonNull, code = -32700, message = "Parse error")
        }

        val jsonrpcVersion = root["jsonrpc"]?.jsonPrimitive?.contentOrNull
        val method = root["method"]?.jsonPrimitive?.contentOrNull
        val id: JsonElement? = root["id"]

        if (jsonrpcVersion != "2.0" || method.isNullOrBlank()) {
            return encodeJsonRpcError(
                id = id ?: JsonNull,
                code = -32600,
                message = "Invalid JSON-RPC 2.0 request",
            )
        }

        if (id == null && method == "notifications/initialized") {
            return null
        }

        val responseId = id ?: JsonNull
        return when (method) {
            "initialize" -> encodeJsonRpcResult(
                id = responseId,
                result = buildJsonObject {
                    put("protocolVersion", MCP_PROTOCOL_VERSION)
                    put(
                        "capabilities",
                        buildJsonObject {
                            put("tools", buildJsonObject {})
                        },
                    )
                    put(
                        "serverInfo",
                        buildJsonObject {
                            put("name", serverName)
                            put("version", serverVersion)
                        },
                    )
                },
            )

            "ping" -> encodeJsonRpcResult(
                id = responseId,
                result = buildJsonObject {},
            )

            "tools/list" -> {
                val toolsArray = buildJsonArray {
                    for (tool in toolsProvider()) {
                        val schemaElement = runCatching {
                            json.parseToJsonElement(tool.inputSchemaJson)
                        }.getOrElse {
                            buildJsonObject { put("type", "object") }
                        }
                        add(
                            buildJsonObject {
                                put("name", tool.name)
                                put("description", tool.description)
                                put("inputSchema", schemaElement)
                            },
                        )
                    }
                }
                encodeJsonRpcResult(
                    id = responseId,
                    result = buildJsonObject {
                        put("tools", toolsArray)
                    },
                )
            }

            "tools/call" -> {
                val params = root["params"] as? JsonObject
                    ?: return encodeJsonRpcError(responseId, -32602, "Missing params object for tools/call")
                val toolName = params["name"]?.jsonPrimitive?.contentOrNull
                    ?.takeIf { it.isNotBlank() }
                    ?: return encodeJsonRpcError(responseId, -32602, "Missing required param 'name'")
                val argumentsObj = params["arguments"] as? JsonObject ?: buildJsonObject {}
                val argumentsJson = json.encodeToString(JsonObject.serializer(), argumentsObj)

                val callResult = runBlocking {
                    toolInvoker(
                        McpToolCallRequest(
                            toolName = toolName,
                            argumentsJson = argumentsJson,
                        ),
                    )
                }

                val textPayload = if (callResult.success) {
                    callResult.outputJson ?: "{}"
                } else {
                    callResult.errorMessage ?: "MCP tool call failed"
                }

                encodeJsonRpcResult(
                    id = responseId,
                    result = buildJsonObject {
                        put(
                            "content",
                            buildJsonArray {
                                add(
                                    buildJsonObject {
                                        put("type", "text")
                                        put("text", textPayload)
                                    },
                                )
                            },
                        )
                        put("isError", !callResult.success)
                    },
                )
            }

            else -> encodeJsonRpcError(
                id = responseId,
                code = -32601,
                message = "Method not found: $method",
            )
        }
    }

    private fun encodeJsonRpcResult(id: JsonElement, result: JsonElement): String {
        val obj = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("result", result)
        }
        return json.encodeToString(obj)
    }

    private fun encodeJsonRpcError(id: JsonElement, code: Int, message: String): String {
        val obj = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put(
                "error",
                buildJsonObject {
                    put("code", code)
                    put("message", SshLogRedactor.redact(message))
                },
            )
        }
        return json.encodeToString(obj)
    }

    private fun isAuthorized(authHeader: String?, expectedToken: String): Boolean {
        val header = authHeader?.trim() ?: return false
        if (!header.startsWith("Bearer ", ignoreCase = true)) return false
        val provided = header.substring("Bearer ".length).trim()
        if (provided.isEmpty()) return false
        return MessageDigest.isEqual(
            provided.toByteArray(StandardCharsets.UTF_8),
            expectedToken.toByteArray(StandardCharsets.UTF_8),
        )
    }

    private fun writeHttpResponse(
        socket: Socket,
        statusCode: Int,
        reason: String,
        body: String,
    ) {
        val bodyBytes = body.toByteArray(StandardCharsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 ").append(statusCode).append(' ').append(reason).append("\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ").append(bodyBytes.size).append("\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(StandardCharsets.US_ASCII)

        val out = socket.getOutputStream()
        out.write(headers)
        if (bodyBytes.isNotEmpty()) {
            out.write(bodyBytes)
        }
        out.flush()
    }

    private fun readAsciiLine(input: BufferedInputStream): String? {
        val baos = ByteArrayOutputStream(128)
        var prev = -1
        var seenAny = false
        while (true) {
            val b = input.read()
            if (b < 0) {
                return if (!seenAny) null else baos.toString(StandardCharsets.ISO_8859_1.name())
            }
            seenAny = true
            if (b == '\n'.code) {
                val bytes = baos.toByteArray()
                val length = if (prev == '\r'.code && bytes.isNotEmpty()) bytes.size - 1 else bytes.size
                return String(bytes, 0, length, StandardCharsets.ISO_8859_1)
            }
            baos.write(b)
            prev = b
            if (baos.size() > MAX_HEADER_LINE_BYTES) {
                throw IOException("HTTP header line too long.")
            }
        }
    }

    private fun readExactBytes(input: BufferedInputStream, length: Int): ByteArray {
        val buffer = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = input.read(buffer, offset, length - offset)
            if (read < 0) {
                throw IOException("Unexpected EOF while reading HTTP request body.")
            }
            offset += read
        }
        return buffer
    }

    private fun generateBearerToken(): String {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    companion object {
        const val LOOPBACK_HOST: String = "127.0.0.1"
        const val DEFAULT_RPC_PATH: String = "/mcp"
        const val MCP_PROTOCOL_VERSION: String = "2024-11-05"
        const val DEFAULT_MAX_REQUEST_BODY_BYTES: Int = 2 * 1024 * 1024
        const val DEFAULT_SOCKET_TIMEOUT_MS: Int = 30_000
        private const val MAX_HEADER_LINE_BYTES: Int = 8192
    }
}
