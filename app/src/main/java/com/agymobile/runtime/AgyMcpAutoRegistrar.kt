package com.agymobile.runtime

import com.agymobile.contract.AgyBinaryLocator
import com.agymobile.contract.IsolationPaths
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.concurrent.TimeUnit

@Serializable
data class McpAutoRegistrationState(
    val deviceMcpRegistered: Boolean = false,
    val sshMcpRegistered: Boolean = false,
    val lastSyncMessage: String = "",
    val lastSyncAtMs: Long = 0L,
)

data class RegisteredMcpServerEntry(
    val name: String,
    val type: String = "http",
    val status: String = "enabled",
    val target: String = "",
)

data class AgyCliCommandSpec(
    val binaryPath: String,
    val args: List<String>,
    val workingDirectory: File,
    val environment: Map<String, String>,
)

data class AgyCliCommandOutput(
    val exitCode: Int,
    val stdout: String,
    val stderr: String = "",
) {
    val isSuccess: Boolean
        get() = exitCode == 0
}

fun interface AgyCliCommandExecutor {
    suspend fun execute(spec: AgyCliCommandSpec): Result<AgyCliCommandOutput>
}

class ProcessBuilderAgyCliCommandExecutor(
    private val timeoutMs: Long = DEFAULT_COMMAND_TIMEOUT_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : AgyCliCommandExecutor {

    override suspend fun execute(spec: AgyCliCommandSpec): Result<AgyCliCommandOutput> = withContext(ioDispatcher) {
        var process: Process? = null
        try {
            val builder = ProcessBuilder(listOf(spec.binaryPath) + spec.args)
            builder.directory(spec.workingDirectory)
            val env = builder.environment()
            env.clear()
            env.putAll(spec.environment)

            process = builder.start()
            val proc = process
            runCatching { proc.outputStream.close() }

            coroutineScope {
                val stdoutDeferred = async { readAll(proc.inputStream) }
                val stderrDeferred = async { readAll(proc.errorStream) }

                val finished = runInterruptible {
                    proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
                }
                if (!finished) {
                    proc.destroyForcibly()
                    proc.waitFor(1_500L, TimeUnit.MILLISECONDS)
                    return@coroutineScope Result.failure(
                        IllegalStateException("agy CLI command timed out after ${timeoutMs}ms."),
                    )
                }

                Result.success(
                    AgyCliCommandOutput(
                        exitCode = proc.exitValue(),
                        stdout = stdoutDeferred.await(),
                        stderr = stderrDeferred.await(),
                    ),
                )
            }
        } catch (t: Throwable) {
            process?.destroyForcibly()
            if (t is CancellationException) throw t
            Result.failure(t)
        } finally {
            process?.let { proc ->
                if (proc.isAlive) {
                    proc.destroyForcibly()
                }
                runCatching { proc.outputStream.close() }
                runCatching { proc.inputStream.close() }
                runCatching { proc.errorStream.close() }
            }
        }
    }

    private fun readAll(stream: InputStream): String =
        BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { it.readText() }

    companion object {
        const val DEFAULT_COMMAND_TIMEOUT_MS: Long = 15_000L
    }
}

/**
 * Automates `libagy.so mcp add/remove/list` registration for built-in loopback MCP servers
 * (`android-device` and `android-ssh`) using the exact `HOME` / `XDG_CONFIG_HOME` isolation layout
 * as [DefaultAgyProcessManager], and maintains the managed `<globalGeminiDir>/rules/agy-mobile-device-tools.md`
 * strategy & 15-tool reference file while `android-device` is registered.
 */
class AgyMcpAutoRegistrar(
    private val binaryLocator: AgyBinaryLocator,
    private val isolationPathsProvider: () -> IsolationPaths,
    private val commandExecutor: AgyCliCommandExecutor = ProcessBuilderAgyCliCommandExecutor(),
    private val parentEnvProvider: () -> Map<String, String> = { System.getenv() },
    private val globalGeminiDirProvider: () -> File = { File(isolationPathsProvider().geminiDir) },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()

    private val _registrationStateFlow = MutableStateFlow(McpAutoRegistrationState())
    val registrationStateFlow: StateFlow<McpAutoRegistrationState> = _registrationStateFlow.asStateFlow()

    val deviceRulesFile: File
        get() = File(File(globalGeminiDirProvider(), "rules"), DEVICE_TOOLS_RULE_FILENAME)

    suspend fun registerDeviceMcp(endpointUrl: String, bearerToken: String): Result<Unit> =
        registerHttpMcpServer(
            serverName = DEVICE_MCP_SERVER_NAME,
            endpointUrl = endpointUrl,
            bearerToken = bearerToken,
        )

    suspend fun unregisterDeviceMcp(): Result<Unit> =
        removeMcpServer(DEVICE_MCP_SERVER_NAME)

    suspend fun registerSshMcp(endpointUrl: String, bearerToken: String): Result<Unit> =
        registerHttpMcpServer(
            serverName = SSH_MCP_SERVER_NAME,
            endpointUrl = endpointUrl,
            bearerToken = bearerToken,
        )

    suspend fun unregisterSshMcp(): Result<Unit> =
        removeMcpServer(SSH_MCP_SERVER_NAME)

    suspend fun registerHttpMcpServer(
        serverName: String,
        endpointUrl: String,
        bearerToken: String? = null,
    ): Result<Unit> = mutex.withLock {
        withContext(ioDispatcher) {
            val cleanName = serverName.trim()
            val cleanUrl = endpointUrl.trim()
            if (cleanName.isEmpty()) {
                return@withContext failSync("MCP serverName must not be blank.")
            }
            if (!cleanUrl.startsWith("http://", ignoreCase = true) &&
                !cleanUrl.startsWith("https://", ignoreCase = true)
            ) {
                return@withContext failSync("Invalid MCP endpoint URL for '$cleanName'.")
            }

            val args = buildMcpAddArgs(
                serverName = cleanName,
                endpointUrl = cleanUrl,
                bearerToken = bearerToken,
            )
            val result = runCliCommand(args)
            if (result.isFailure) {
                val msg = sanitizeErrorMessage(
                    result.exceptionOrNull()?.message ?: "Failed to register MCP '$cleanName'.",
                )
                return@withContext failSync(msg, result.exceptionOrNull())
            }

            if (cleanName.equals(DEVICE_MCP_SERVER_NAME, ignoreCase = true)) {
                runCatching {
                    writeAtomically(deviceRulesFile, buildDeviceToolsRuleMarkdown())
                }.onFailure { err ->
                    val msg = sanitizeErrorMessage(
                        "Registered '$cleanName', but failed to write rules file: ${err.message}",
                    )
                    updateState(
                        serverName = cleanName,
                        registered = true,
                        message = msg,
                    )
                    return@withContext Result.failure(err)
                }
            }

            updateState(
                serverName = cleanName,
                registered = true,
                message = "Registered MCP '$cleanName' -> $cleanUrl",
            )
            Result.success(Unit)
        }
    }

    suspend fun removeMcpServer(serverName: String): Result<Unit> = mutex.withLock {
        withContext(ioDispatcher) {
            val cleanName = serverName.trim()
            if (cleanName.isEmpty()) {
                return@withContext failSync("MCP serverName must not be blank.")
            }

            if (cleanName.equals(DEVICE_MCP_SERVER_NAME, ignoreCase = true)) {
                runCatching {
                    val file = deviceRulesFile
                    if (file.exists()) {
                        file.delete()
                    }
                }
            }

            val result = runCliCommand(listOf("mcp", "remove", cleanName))
            if (result.isFailure) {
                val msg = sanitizeErrorMessage(
                    result.exceptionOrNull()?.message ?: "Failed to remove MCP '$cleanName'.",
                )
                updateState(
                    serverName = cleanName,
                    registered = false,
                    message = msg,
                )
                return@withContext Result.failure(IllegalStateException(msg, result.exceptionOrNull()))
            }

            updateState(
                serverName = cleanName,
                registered = false,
                message = "Removed MCP '$cleanName'.",
            )
            Result.success(Unit)
        }
    }

    suspend fun listMcpServers(): Result<List<RegisteredMcpServerEntry>> = mutex.withLock {
        withContext(ioDispatcher) {
            val result = runCliCommand(listOf("mcp", "list"))
            if (result.isFailure) {
                val err = result.exceptionOrNull()
                val msg = sanitizeErrorMessage(err?.message ?: "agy mcp list failed.")
                _registrationStateFlow.value = _registrationStateFlow.value.copy(
                    lastSyncMessage = msg,
                    lastSyncAtMs = clockMs(),
                )
                return@withContext Result.failure(err ?: IllegalStateException(msg))
            }

            val parsed = parseMcpListOutput(result.getOrThrow().stdout)
            val hasDevice = parsed.any {
                it.name.equals(DEVICE_MCP_SERVER_NAME, ignoreCase = true) &&
                    !it.status.equals("disabled", ignoreCase = true)
            }
            val hasSsh = parsed.any {
                it.name.equals(SSH_MCP_SERVER_NAME, ignoreCase = true) &&
                    !it.status.equals("disabled", ignoreCase = true)
            }
            _registrationStateFlow.value = _registrationStateFlow.value.copy(
                deviceMcpRegistered = hasDevice,
                sshMcpRegistered = hasSsh,
                lastSyncMessage = "Listed ${parsed.size} MCP server(s).",
                lastSyncAtMs = clockMs(),
            )
            Result.success(parsed)
        }
    }

    private suspend fun runCliCommand(args: List<String>): Result<AgyCliCommandOutput> {
        val binaryPath = binaryLocator.resolveBinaryPath().getOrElse { return Result.failure(it) }
        val spec = runCatching { buildCommandSpec(binaryPath, args) }.getOrElse { return Result.failure(it) }
        val execResult = commandExecutor.execute(spec)
        if (execResult.isFailure) return execResult

        val output = execResult.getOrThrow()
        return if (output.isSuccess) {
            Result.success(output)
        } else {
            val detail = output.stderr.ifBlank { output.stdout }.trim().take(400)
            Result.failure(
                IllegalStateException(
                    "agy ${args.take(2).joinToString(" ")} exited with code ${output.exitCode}" +
                        if (detail.isNotEmpty()) ": $detail" else ".",
                ),
            )
        }
    }

    internal fun buildCommandSpec(binaryPath: String, args: List<String>): AgyCliCommandSpec {
        val isolation = isolationPathsProvider()
        val homeDir = File(isolation.homeDir)
        val tmpDir = File(isolation.tmpDir)
        val geminiDir = File(isolation.geminiDir)
        val appDataDir = File(geminiDir, isolation.appDataDir)
        val xdgConfigHome = File(homeDir, ".config")
        val xdgDataHome = File(homeDir, ".local/share")
        val xdgStateHome = File(homeDir, ".local/state")
        val xdgCacheHome = File(tmpDir, "xdg-cache")

        for (dir in listOf(homeDir, tmpDir, geminiDir, appDataDir, xdgConfigHome, xdgDataHome, xdgStateHome, xdgCacheHome)) {
            if (!dir.exists() && !dir.mkdirs() && !dir.exists()) {
                throw IOException("Failed to create isolated directory: '${dir.absolutePath}'.")
            }
        }

        val env = LinkedHashMap<String, String>()
        val parentEnv = parentEnvProvider()
        for (key in SYSTEM_ENV_ALLOWLIST) {
            val value = parentEnv[key]
            if (!value.isNullOrEmpty()) {
                env[key] = value
            }
        }
        env["HOME"] = homeDir.absolutePath
        env["TMPDIR"] = tmpDir.absolutePath
        env["TEMP"] = tmpDir.absolutePath
        env["TMP"] = tmpDir.absolutePath
        env["XDG_CONFIG_HOME"] = xdgConfigHome.absolutePath
        env["XDG_DATA_HOME"] = xdgDataHome.absolutePath
        env["XDG_STATE_HOME"] = xdgStateHome.absolutePath
        env["XDG_CACHE_HOME"] = xdgCacheHome.absolutePath

        return AgyCliCommandSpec(
            binaryPath = binaryPath,
            args = args,
            workingDirectory = homeDir,
            environment = env,
        )
    }

    private fun failSync(message: String, cause: Throwable? = null): Result<Unit> {
        val cleanMsg = sanitizeErrorMessage(message)
        _registrationStateFlow.value = _registrationStateFlow.value.copy(
            lastSyncMessage = cleanMsg,
            lastSyncAtMs = clockMs(),
        )
        return Result.failure(cause ?: IllegalStateException(cleanMsg))
    }

    private fun updateState(serverName: String, registered: Boolean, message: String) {
        val current = _registrationStateFlow.value
        val updated = when {
            serverName.equals(DEVICE_MCP_SERVER_NAME, ignoreCase = true) ->
                current.copy(deviceMcpRegistered = registered)
            serverName.equals(SSH_MCP_SERVER_NAME, ignoreCase = true) ->
                current.copy(sshMcpRegistered = registered)
            else -> current
        }
        _registrationStateFlow.value = updated.copy(
            lastSyncMessage = sanitizeErrorMessage(message),
            lastSyncAtMs = clockMs(),
        )
    }

    private fun sanitizeErrorMessage(raw: String): String =
        raw.replace(BEARER_TOKEN_REDACT_REGEX, "Bearer [REDACTED]")

    private fun writeAtomically(targetFile: File, content: String) {
        val parent = targetFile.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.exists()) {
            throw IOException("Failed to create parent directory: '${parent.absolutePath}'.")
        }
        val tmpFile = File(parent ?: File("."), "${targetFile.name}.tmp")
        try {
            tmpFile.writeText(content, StandardCharsets.UTF_8)
            val moved = runCatching {
                Files.move(
                    tmpFile.toPath(),
                    targetFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
                true
            }.getOrElse {
                runCatching {
                    Files.move(
                        tmpFile.toPath(),
                        targetFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                    true
                }.getOrDefault(false)
            }
            if (!moved && !tmpFile.renameTo(targetFile)) {
                targetFile.writeText(content, StandardCharsets.UTF_8)
            }
        } finally {
            if (tmpFile.exists()) {
                runCatching { tmpFile.delete() }
            }
        }
    }

    companion object {
        const val DEVICE_MCP_SERVER_NAME: String = "android-device"
        const val SSH_MCP_SERVER_NAME: String = "android-ssh"
        const val DEVICE_TOOLS_RULE_FILENAME: String = "agy-mobile-device-tools.md"

        private val WHITESPACE_SPLIT_REGEX = Regex("\\s+")
        private val BEARER_TOKEN_REDACT_REGEX = Regex("Bearer\\s+\\S+", RegexOption.IGNORE_CASE)

        private val listJson = Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

        private val SYSTEM_ENV_ALLOWLIST = setOf(
            "PATH",
            "ANDROID_ROOT",
            "ANDROID_DATA",
            "ANDROID_RUNTIME_ROOT",
            "ANDROID_ART_ROOT",
            "ANDROID_I18N_ROOT",
            "ANDROID_TZDATA_ROOT",
            "BOOTCLASSPATH",
            "DEX2OATBOOTCLASSPATH",
            "SYSTEMSERVERCLASSPATH",
            "LD_LIBRARY_PATH",
            "SSL_CERT_FILE",
            "SSL_CERT_DIR",
            "LANG",
            "LC_ALL",
            "LC_CTYPE",
            "TERM",
            "TZ",
            "SystemRoot",
            "WINDIR",
            "COMSPEC",
            "PATHEXT",
        )

        fun buildMcpAddArgs(
            serverName: String,
            endpointUrl: String,
            bearerToken: String? = null,
        ): List<String> = buildList {
            add("mcp")
            add("add")
            add("--type")
            add("http")
            val token = bearerToken?.trim().orEmpty()
            if (token.isNotEmpty()) {
                add("--header")
                add("Authorization: Bearer $token")
            }
            add(serverName.trim())
            add(endpointUrl.trim())
        }

        /**
         * Parses `agy mcp list` output across both the human-readable tabular format
         * (`NAME  TYPE  STATUS  COMMAND/URL`) and JSON shapes (`[...]`, `{"servers":[...]}`,
         * `{"mcpServers":{...}}`).
         */
        fun parseMcpListOutput(rawOutput: String): List<RegisteredMcpServerEntry> {
            val trimmed = rawOutput.trim()
            if (trimmed.isEmpty()) return emptyList()
            if (trimmed.contains("No MCP servers configured", ignoreCase = true) ||
                trimmed.equals("none", ignoreCase = true)
            ) {
                return emptyList()
            }

            if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
                parseJsonList(trimmed)?.let { return it }
            }

            val entries = ArrayList<RegisteredMcpServerEntry>()
            for (rawLine in trimmed.lineSequence()) {
                val line = rawLine.trim()
                if (line.isEmpty()) continue
                if (line.startsWith("---")) continue

                val parts = line.split(WHITESPACE_SPLIT_REGEX, limit = 4)
                if (parts.isEmpty()) continue
                if (parts.size >= 3 &&
                    parts[0].equals("NAME", ignoreCase = true) &&
                    parts[1].equals("TYPE", ignoreCase = true)
                ) {
                    continue
                }
                val name = parts[0]
                val type = parts.getOrElse(1) { "http" }.lowercase(Locale.US)
                val status = parts.getOrElse(2) { "enabled" }.lowercase(Locale.US)
                val target = parts.getOrElse(3) { "" }.trim()
                entries += RegisteredMcpServerEntry(
                    name = name,
                    type = type,
                    status = status,
                    target = target,
                )
            }
            return entries
        }

        private fun parseJsonList(rawJson: String): List<RegisteredMcpServerEntry>? = runCatching {
            when (val elem = listJson.parseToJsonElement(rawJson)) {
                is JsonArray -> elem.mapNotNull { parseJsonServerEntry(it as? JsonObject) }
                is JsonObject -> {
                    val serversArr = elem["servers"] as? JsonArray
                    if (serversArr != null) {
                        serversArr.mapNotNull { parseJsonServerEntry(it as? JsonObject) }
                    } else {
                        val mapObj = elem["mcpServers"] as? JsonObject
                        mapObj?.entries?.mapNotNull { (k, v) ->
                            val obj = v as? JsonObject ?: return@mapNotNull null
                            RegisteredMcpServerEntry(
                                name = k,
                                type = (obj["type"] as? JsonPrimitive)?.contentOrNull ?: "http",
                                status = if ((obj["disabled"] as? JsonPrimitive)?.contentOrNull == "true") "disabled" else "enabled",
                                target = (obj["url"] as? JsonPrimitive)?.contentOrNull
                                    ?: (obj["command"] as? JsonPrimitive)?.contentOrNull
                                    ?: "",
                            )
                        }
                    }
                }
                else -> null
            }
        }.getOrNull()

        private fun parseJsonServerEntry(obj: JsonObject?): RegisteredMcpServerEntry? {
            if (obj == null) return null
            val name = (obj["name"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
            return RegisteredMcpServerEntry(
                name = name,
                type = (obj["type"] as? JsonPrimitive)?.contentOrNull ?: "http",
                status = (obj["status"] as? JsonPrimitive)?.contentOrNull ?: "enabled",
                target = (obj["url"] as? JsonPrimitive)?.contentOrNull
                    ?: (obj["command"] as? JsonPrimitive)?.contentOrNull
                    ?: "",
            )
        }

        fun buildDeviceToolsRuleMarkdown(): String = """
            |# Agy Mobile Android Device Control Rules
            |
            |When the user asks you to inspect or operate the Android device via the `android-device` MCP server, follow the closed-loop **PICK → ACT → VERIFY → RETRY** workflow:
            |
            |## Closed-Loop Execution Strategy (`PICK → ACT → VERIFY → RETRY`)
            |1. **PICK**: Before acting, inspect state cleanly:
            |   - Call `device_context` for foreground package, screen dimensions, battery, network, and lock state.
            |   - Call `device_get_ui_tree` first for fast semantic UI nodes (`text`, `viewId`, clickable bounds); call `device_screenshot` whenever visual verification or unlabeled icons/WebViews are involved.
            |   - Use `device_list_apps` if you need an app's package name before calling `device_launch_app`.
            |2. **ACT**: Prefer semantic targeting over fragile raw coordinates:
            |   - Prefer `device_tap_text` (`text` / `viewId`), `device_scroll_find`, `device_wait_for`, and `device_launch_app` (supports package name or app name).
            |   - Fall back to `device_tap`, `device_long_press`, `device_double_tap`, or `device_swipe` with exact bounds/coordinates when needed.
            |   - For text entry, tap/focus the field first, then call `device_input_text`. Never attempt to automate password fields or blocked sensitive apps.
            |3. **VERIFY**: After every state-changing gesture, call `device_wait_for`, `device_get_ui_tree`, or `device_screenshot` to confirm the expected screen/state transition actually occurred.
            |4. **RETRY**: If an action did not take effect, inspect the new UI tree/screenshot, adjust target (`viewId`, scroll direction, or coordinates), and retry up to 2–3 times before reporting failure.
            |
            |## 15 Device MCP Tools Reference
            || Tool | Purpose | Key Arguments |
            || :--- | :--- | :--- |
            || `device_context` | Foreground app, screen metrics, battery, network, lock state | — |
            || `device_screenshot` | Compressed JPEG screenshot (`<=720px`) + file metadata | — |
            || `device_get_ui_tree` | Active accessibility node hierarchy (passwords redacted) | `maxNodes` |
            || `device_tap` | Single tap at screen coordinates | `x`, `y` |
            || `device_tap_text` | Find node by text/contentDescription or `viewId` and tap | `text` / `queryText`, `viewId` |
            || `device_long_press` | Press and hold at coordinates | `x`, `y`, `durationMs` |
            || `device_double_tap` | Double-tap at coordinates | `x`, `y` |
            || `device_swipe` | Swipe from start to end coordinates | `x`, `y`, `endX`, `endY`, `durationMs` |
            || `device_scroll_find` | Scroll until matching text appears | `text` / `queryText`, `direction`, `maxScrolls` |
            || `device_wait_for` | Poll until matching text appears or times out | `text` / `queryText`, `timeoutMs` |
            || `device_input_text` | Set text into focused non-password input | `text` |
            || `device_global_action` | System navigation (`BACK`, `HOME`, `RECENTS`, `NOTIFICATIONS`) | `action` |
            || `device_clipboard` | Read (`READ`) or set (`WRITE`) device clipboard | `mode`, `text` |
            || `device_list_apps` | List launchable apps with optional filter | `query`, `limit` |
            || `device_launch_app` | Launch app by package name or app name | `packageName` / `appName` |
        """.trimMargin() + "\n"
    }
}
