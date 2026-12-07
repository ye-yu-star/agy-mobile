package com.agymobile.mcp.device

import android.content.Context
import com.agymobile.contract.AndroidDeviceMcpContract
import com.agymobile.contract.DeviceAction
import com.agymobile.contract.DeviceActionKind
import com.agymobile.contract.DeviceActionRequest
import com.agymobile.contract.DeviceActionResult
import com.agymobile.contract.DeviceAuditEntry
import com.agymobile.contract.DeviceCapabilityCategory
import com.agymobile.contract.DeviceCapabilityStatus
import com.agymobile.contract.DeviceCapabilityToggles
import com.agymobile.contract.DeviceControlChannel
import com.agymobile.contract.DeviceControlController
import com.agymobile.contract.DeviceControlStatus
import com.agymobile.contract.DeviceSafetyPolicy
import com.agymobile.contract.DeviceUiNode
import com.agymobile.contract.HighRiskOperationType
import com.agymobile.contract.McpExtensionKind
import com.agymobile.contract.McpServerStatus
import com.agymobile.contract.McpToolCallRequest
import com.agymobile.contract.McpToolCallResult
import com.agymobile.contract.McpToolDescriptor
import com.agymobile.contract.NotificationRecord
import com.agymobile.runtime.AgyMcpAutoRegistrar
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pluggable low-level device action executor.
 *
 * Production builds wire [AndroidDeviceActionExecutor] backed by [DeviceAccessibilityBridge] and
 * [ShizukuDeviceBridge]; pure JVM unit tests inject a deterministic fake executor.
 */
interface DeviceActionExecutor {
    fun currentForegroundPackage(): String = ""
    fun isFocusedNodePassword(): Boolean = false
    fun isAccessibilityConnected(): Boolean = false
    fun probeShizukuStatus(): ShizukuStatus = ShizukuStatus(
        available = false,
        authorized = false,
        summary = "Shizuku unavailable",
    )

    fun setShowHandOverlay(enabled: Boolean) {}

    fun getUiTree(maxNodes: Int = DeviceAccessibilityBridge.DEFAULT_MAX_NODES): Result<List<DeviceUiNode>>
    fun tap(x: Int, y: Int): Result<Unit>
    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Result<Unit>
    fun inputText(text: String): Result<Unit>
    fun globalAction(actionName: String): Result<Unit>
    fun launchApp(packageName: String, blockedPackages: Set<String>): Result<String>
    fun screenshot(): Result<String>

    fun takeCompressedScreenshot(): Result<ScreenshotPayload> = screenshot().map { base64 ->
        ScreenshotPayload(
            base64Jpeg = base64,
            filePath = "",
            width = 0,
            height = 0,
            sizeBytes = base64.length.toLong(),
        )
    }

    fun getDeviceContext(): Result<DeviceContextSnapshot> = Result.failure(
        UnsupportedOperationException("getDeviceContext is not implemented on this executor."),
    )

    fun tapByTextOrId(queryText: String?, viewId: String?): Result<TapMatchResult> = Result.failure(
        UnsupportedOperationException("tapByTextOrId is not implemented on this executor."),
    )

    fun longPress(x: Int, y: Int, durationMs: Long = DeviceAccessibilityBridge.DEFAULT_LONG_PRESS_DURATION_MS): Result<Unit> =
        Result.failure(UnsupportedOperationException("longPress is not implemented on this executor."))

    fun doubleTap(x: Int, y: Int): Result<Unit> =
        Result.failure(UnsupportedOperationException("doubleTap is not implemented on this executor."))

    fun scrollFind(
        queryText: String,
        direction: String,
        maxScrolls: Int,
        blockedPackages: Set<String> = emptySet(),
    ): Result<ScrollFindResult> = Result.failure(
        UnsupportedOperationException("scrollFind is not implemented on this executor."),
    )

    fun waitForText(
        queryText: String,
        timeoutMs: Long,
        blockedPackages: Set<String> = emptySet(),
    ): Result<WaitForTextResult> = Result.failure(
        UnsupportedOperationException("waitForText is not implemented on this executor."),
    )

    fun readClipboard(): Result<String> = Result.failure(
        UnsupportedOperationException("readClipboard is not implemented on this executor."),
    )

    fun writeClipboard(text: String): Result<Unit> = Result.failure(
        UnsupportedOperationException("writeClipboard is not implemented on this executor."),
    )

    fun listLaunchableApps(
        query: String? = null,
        limit: Int = DeviceAccessibilityBridge.DEFAULT_APP_LIST_LIMIT,
    ): Result<List<LaunchableAppInfo>> = Result.success(emptyList())

    fun isNotificationListenerConnected(): Boolean = false

    fun listNotifications(
        maxCount: Int = DeviceNotificationBridge.DEFAULT_MAX_NOTIFICATIONS,
        blockedPackages: Set<String> = emptySet(),
        packageFilter: String? = null,
    ): Result<List<NotificationRecord>> = Result.failure(
        UnsupportedOperationException("listNotifications is not implemented on this executor."),
    )

    fun replyToNotification(
        key: String,
        replyText: String,
        blockedPackages: Set<String> = emptySet(),
    ): Result<String> = Result.failure(
        UnsupportedOperationException("replyToNotification is not implemented on this executor."),
    )

    fun executeSystemControl(action: String, args: JsonObject): Result<String> = Result.failure(
        UnsupportedOperationException("executeSystemControl is not implemented on this executor."),
    )

    fun execShizukuCommand(
        command: String,
        timeoutMs: Long = ShizukuDeviceBridge.DEFAULT_EXEC_TIMEOUT_MS,
    ): Result<ShizukuExecResult> = Result.failure(
        UnsupportedOperationException("execShizukuCommand is not implemented on this executor."),
    )

    fun screencapViaShizuku(): Result<ScreenshotPayload> = Result.failure(
        UnsupportedOperationException("screencapViaShizuku is not implemented on this executor."),
    )
}

/**
 * Default Android production [DeviceActionExecutor] delegating to [DeviceAccessibilityBridge],
 * [ShizukuDeviceBridge], [DeviceNotificationBridge], and [AndroidSystemControlExecutor].
 */
class AndroidDeviceActionExecutor(
    context: Context,
    private val shizukuBridge: ShizukuDeviceBridge = ShizukuDeviceBridge(context.applicationContext ?: context),
    private val cacheDir: File = (context.applicationContext ?: context).cacheDir,
    private val notificationProvider: DeviceNotificationProvider = DeviceNotificationBridge,
    private val systemControlExecutor: SystemControlExecutor = AndroidSystemControlExecutor(context.applicationContext ?: context),
) : DeviceActionExecutor {

    private val appContext: Context = context.applicationContext ?: context

    override fun currentForegroundPackage(): String =
        DeviceAccessibilityBridge.currentForegroundPackage()

    override fun isFocusedNodePassword(): Boolean =
        DeviceAccessibilityBridge.isFocusedNodePassword()

    override fun isAccessibilityConnected(): Boolean =
        DeviceAccessibilityBridge.isConnected()

    override fun probeShizukuStatus(): ShizukuStatus =
        shizukuBridge.probeStatus(appContext)

    override fun setShowHandOverlay(enabled: Boolean) {
        DeviceAccessibilityBridge.setShowHandOverlay(enabled)
    }

    override fun getUiTree(maxNodes: Int): Result<List<DeviceUiNode>> =
        DeviceAccessibilityBridge.captureUiTree(maxNodes)

    override fun tap(x: Int, y: Int): Result<Unit> =
        DeviceAccessibilityBridge.dispatchTap(x, y)

    override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Result<Unit> =
        DeviceAccessibilityBridge.dispatchSwipe(x1, y1, x2, y2, durationMs)

    override fun inputText(text: String): Result<Unit> =
        DeviceAccessibilityBridge.inputTextIntoFocusedNode(text)

    override fun globalAction(actionName: String): Result<Unit> =
        DeviceAccessibilityBridge.performNamedGlobalAction(actionName)

    override fun launchApp(packageName: String, blockedPackages: Set<String>): Result<String> =
        shizukuBridge.launchApp(appContext, packageName, blockedPackages)

    override fun screenshot(): Result<String> =
        DeviceAccessibilityBridge.takeScreenshotBase64()

    override fun takeCompressedScreenshot(): Result<ScreenshotPayload> =
        DeviceAccessibilityBridge.takeCompressedScreenshot(cacheDir)

    override fun getDeviceContext(): Result<DeviceContextSnapshot> =
        DeviceAccessibilityBridge.captureDeviceContext(appContext)

    override fun tapByTextOrId(queryText: String?, viewId: String?): Result<TapMatchResult> =
        DeviceAccessibilityBridge.tapByTextOrId(queryText, viewId)

    override fun longPress(x: Int, y: Int, durationMs: Long): Result<Unit> =
        DeviceAccessibilityBridge.longPress(x, y, durationMs)

    override fun doubleTap(x: Int, y: Int): Result<Unit> =
        DeviceAccessibilityBridge.doubleTap(x, y)

    override fun scrollFind(
        queryText: String,
        direction: String,
        maxScrolls: Int,
        blockedPackages: Set<String>,
    ): Result<ScrollFindResult> =
        DeviceAccessibilityBridge.scrollFind(queryText, direction, maxScrolls, blockedPackages)

    override fun waitForText(
        queryText: String,
        timeoutMs: Long,
        blockedPackages: Set<String>,
    ): Result<WaitForTextResult> =
        DeviceAccessibilityBridge.waitForText(queryText, timeoutMs, blockedPackages)

    override fun readClipboard(): Result<String> =
        DeviceAccessibilityBridge.readClipboard(appContext)

    override fun writeClipboard(text: String): Result<Unit> =
        DeviceAccessibilityBridge.writeClipboard(appContext, text)

    override fun listLaunchableApps(query: String?, limit: Int): Result<List<LaunchableAppInfo>> =
        DeviceAccessibilityBridge.listLaunchableApps(appContext, query, limit)

    override fun isNotificationListenerConnected(): Boolean =
        notificationProvider.isConnected()

    override fun listNotifications(
        maxCount: Int,
        blockedPackages: Set<String>,
        packageFilter: String?,
    ): Result<List<NotificationRecord>> {
        if (!notificationProvider.isConnected()) {
            return Result.failure(IllegalStateException("NotificationListenerService is not connected."))
        }
        return runCatching {
            notificationProvider.listNotifications(
                maxCount = maxCount,
                blockedPackages = blockedPackages,
                packageFilter = packageFilter,
            )
        }
    }

    override fun replyToNotification(
        key: String,
        replyText: String,
        blockedPackages: Set<String>,
    ): Result<String> = notificationProvider.replyToNotification(
        key = key,
        replyText = replyText,
        blockedPackages = blockedPackages,
    )

    override fun executeSystemControl(action: String, args: JsonObject): Result<String> {
        val normalizedAction = action.trim().lowercase()
        return when (normalizedAction) {
            "volume_get" -> {
                val stream = args["stream"]?.jsonPrimitive?.contentOrNull ?: "music"
                systemControlExecutor.getVolume(stream).map { status ->
                    buildJsonObject {
                        put("status", "ok")
                        put("action", "volume_get")
                        put("stream", status.stream)
                        put("volume", status.volume)
                        put("maxVolume", status.maxVolume)
                        put("percent", status.percent)
                    }.toString()
                }
            }
            "volume_set" -> {
                val stream = args["stream"]?.jsonPrimitive?.contentOrNull ?: "music"
                val percent = args["percent"]?.jsonPrimitive?.intOrNull
                    ?: args["level"]?.jsonPrimitive?.intOrNull
                    ?: return Result.failure(IllegalArgumentException("volume_set requires integer 'percent' (0..100)."))
                systemControlExecutor.setVolume(stream, percent).map { status ->
                    buildJsonObject {
                        put("status", "ok")
                        put("action", "volume_set")
                        put("stream", status.stream)
                        put("volume", status.volume)
                        put("maxVolume", status.maxVolume)
                        put("percent", status.percent)
                    }.toString()
                }
            }
            "brightness_get" -> systemControlExecutor.getBrightness().map { status ->
                buildJsonObject {
                    put("status", "ok")
                    put("action", "brightness_get")
                    put("brightness", status.brightness)
                    put("maxBrightness", status.maxBrightness)
                    put("percent", status.percent)
                }.toString()
            }
            "flashlight_set" -> {
                val enabled = args["enabled"]?.jsonPrimitive?.booleanOrNull
                    ?: return Result.failure(IllegalArgumentException("flashlight_set requires boolean 'enabled'."))
                systemControlExecutor.setFlashlight(enabled).map { state ->
                    buildJsonObject {
                        put("status", "ok")
                        put("action", "flashlight_set")
                        put("enabled", state)
                    }.toString()
                }
            }
            "connectivity_status" -> systemControlExecutor.getConnectivityStatus().map { snap ->
                buildJsonObject {
                    put("status", "ok")
                    put("action", "connectivity_status")
                    put("isNetworkConnected", snap.isNetworkConnected)
                    put("wifiEnabled", snap.wifiEnabled)
                    put("wifiConnected", snap.wifiConnected)
                    put("cellularConnected", snap.cellularConnected)
                    put("vpnActive", snap.vpnActive)
                    put("bluetoothEnabled", snap.bluetoothEnabled)
                }.toString()
            }
            "alarm_set" -> {
                val seconds = args["seconds"]?.jsonPrimitive?.intOrNull
                val hour = args["hour"]?.jsonPrimitive?.intOrNull
                val minute = args["minute"]?.jsonPrimitive?.intOrNull
                val label = args["label"]?.jsonPrimitive?.contentOrNull
                    ?: args["message"]?.jsonPrimitive?.contentOrNull
                val res = if (seconds != null && hour == null && minute == null) {
                    systemControlExecutor.setTimer(seconds, label)
                } else {
                    if (hour == null || minute == null) {
                        return Result.failure(
                            IllegalArgumentException("alarm_set requires ('hour' and 'minute') or 'seconds'."),
                        )
                    }
                    systemControlExecutor.setAlarm(hour, minute, label)
                }
                res.map { msg ->
                    buildJsonObject {
                        put("status", "ok")
                        put("action", "alarm_set")
                        put("message", msg)
                    }.toString()
                }
            }
            "open_url_or_deeplink" -> {
                val url = args["url"]?.jsonPrimitive?.contentOrNull
                    ?: args["deeplink"]?.jsonPrimitive?.contentOrNull
                    ?: return Result.failure(IllegalArgumentException("open_url_or_deeplink requires 'url'."))
                systemControlExecutor.openUrlOrDeeplink(url).map { msg ->
                    buildJsonObject {
                        put("status", "ok")
                        put("action", "open_url_or_deeplink")
                        put("message", msg)
                    }.toString()
                }
            }
            else -> Result.failure(
                IllegalArgumentException("Unsupported device_system_control action '$action'."),
            )
        }
    }

    override fun execShizukuCommand(command: String, timeoutMs: Long): Result<ShizukuExecResult> =
        shizukuBridge.execShellCommand(command, timeoutMs)

    override fun screencapViaShizuku(): Result<ScreenshotPayload> =
        shizukuBridge.screencapViaShizuku(cacheDir)
}

internal sealed interface McpContentBlock {
    data class Text(val text: String) : McpContentBlock
    data class Image(val base64Data: String, val mimeType: String) : McpContentBlock
}

internal data class RichMcpToolCallResult(
    val success: Boolean,
    val contentBlocks: List<McpContentBlock> = emptyList(),
    val primaryTextJson: String? = null,
    val errorMessage: String? = null,
)

/**
 * Compliant, rootless Android Device Control MCP Server implementing both
 * [DeviceControlController] (Phase 2-C) and [AndroidDeviceMcpContract] (Phase 1 frozen contract).
 *
 * Security & protocol invariants:
 * - Streamable HTTP MCP loopback server binds strictly to `127.0.0.1` on an ephemeral OS port,
 *   supports `Transfer-Encoding: chunked`, `Mcp-Session-Id`, `DELETE /mcp` (`204`), and `202` for
 *   all MCP notification requests.
 * - Uses [SecureRandom] to generate a 64-character hex Bearer token verified in constant time;
 *   requests missing or failing `Authorization: Bearer <token>` receive HTTP `401 Unauthorized`.
 * - Every device action and MCP `tools/call` passes through [DeviceSafetyGuard] and records an
 *   immutable [DeviceAuditEntry] in [DevicePolicyAndAuditStore].
 * - Password fields are blocked automatically and redacted from UI tree snapshots; raw `INPUT_TEXT`
 *   and `CLIPBOARD_WRITE` content is never persisted into audit logs.
 */
class RealAndroidDeviceMcpServer(
    private val store: DevicePolicyAndAuditStore,
    private val executor: DeviceActionExecutor,
    private val safetyGuard: DeviceSafetyGuard = DeviceSafetyGuard(),
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val uuidGenerator: () -> String = { UUID.randomUUID().toString() },
    accessibilityConnectedFlow: StateFlow<Boolean>? = null,
    mcpAutoRegistrar: AgyMcpAutoRegistrar? = null,
    private val onServerLifecycleChanged: ((running: Boolean, endpointUrl: String?, bearerToken: String?, autoRegisterMcp: Boolean) -> Unit)? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : DeviceControlController, AndroidDeviceMcpContract {

    /**
     * Convenience constructor for the Android DI / assembly layer (`AppContainer`).
     */
    constructor(
        context: Context,
        storageDir: File = (context.applicationContext ?: context).filesDir,
        cacheDir: File = (context.applicationContext ?: context).cacheDir,
        mcpAutoRegistrar: AgyMcpAutoRegistrar? = null,
        onServerLifecycleChanged: ((running: Boolean, endpointUrl: String?, bearerToken: String?, autoRegisterMcp: Boolean) -> Unit)? = null,
    ) : this(
        store = DevicePolicyAndAuditStore(storageDir),
        executor = AndroidDeviceActionExecutor(
            context = context.applicationContext ?: context,
            cacheDir = cacheDir,
        ),
        accessibilityConnectedFlow = DeviceAccessibilityBridge.connectedFlow,
        mcpAutoRegistrar = mcpAutoRegistrar,
        onServerLifecycleChanged = onServerLifecycleChanged,
    )

    private val stateLock = Any()
    private val observerScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val syncScope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    private val httpServer = DeviceLoopbackMcpHttpServer(
        serverName = SERVER_NAME,
        serverVersion = SERVER_VERSION,
        rpcPath = DEFAULT_RPC_PATH,
        toolsProvider = { tools },
        toolInvoker = { name, args -> handleMcpToolCallRich(name, args) },
    )

    private var emergencyStopped: Boolean = false
    private var attachedRegistrar: AgyMcpAutoRegistrar? = mcpAutoRegistrar
    private var registrarObserverJob: Job? = null
    private var registeredInAgyCliState: Boolean = false
    private var hasExplicitCapabilityToggles: Boolean = false

    private val capabilityTogglesFile: File
        get() = File(store.policyFile.parentFile ?: File("."), CAPABILITY_TOGGLES_FILE_NAME)

    private val _policyFlow = MutableStateFlow(store.loadPolicy())
    override val policyFlow: StateFlow<DeviceSafetyPolicy> = _policyFlow.asStateFlow()

    private val _capabilityTogglesFlow = MutableStateFlow(loadInitialCapabilityToggles())
    val capabilityTogglesFlow: StateFlow<DeviceCapabilityToggles> = _capabilityTogglesFlow.asStateFlow()

    private val _auditLogsFlow = MutableStateFlow(store.loadAuditLogs())
    override val auditLogsFlow: StateFlow<List<DeviceAuditEntry>> = _auditLogsFlow.asStateFlow()

    private val _mcpStatus = MutableStateFlow(McpServerStatus.DISABLED)
    override val status: StateFlow<McpServerStatus> = _mcpStatus.asStateFlow()

    private val _capabilities = MutableStateFlow(buildCapabilities())
    override val capabilities: StateFlow<DeviceCapabilityStatus> = _capabilities.asStateFlow()

    override val kind: McpExtensionKind = McpExtensionKind.ANDROID_DEVICE
    override val serverName: String = SERVER_NAME

    override val tools: List<McpToolDescriptor> = listOf(
        McpToolDescriptor(
            name = TOOL_DEVICE_CONTEXT,
            description = "Get current device context: time, foreground package, screen dimensions/density, battery, network, lock state, and accessibility connection.",
            inputSchemaJson = """{"type":"object","properties":{"channel":{"type":"string","enum":["ACCESSIBILITY","SHIZUKU"]},"targetPackage":{"type":"string"}}}""",
            requiredPermission = HighRiskOperationType.DEVICE_CONTROL,
        ),
        McpToolDescriptor(
            name = TOOL_DEVICE_SCREENSHOT,
            description = "Capture a compressed JPEG screenshot (<=720px wide, q75) and return standard MCP image content plus file metadata.",
            inputSchemaJson = """{"type":"object","properties":{"channel":{"type":"string","enum":["ACCESSIBILITY","SHIZUKU"]},"targetPackage":{"type":"string"}}}""",
            requiredPermission = HighRiskOperationType.DEVICE_CONTROL,
        ),
        McpToolDescriptor(
            name = TOOL_DEVICE_GET_UI_TREE,
            description = "Capture the active Android UI accessibility hierarchy (password node text is redacted).",
            inputSchemaJson = """{"type":"object","properties":{"maxNodes":{"type":"integer","minimum":1,"maximum":500,"default":120},"channel":{"type":"string","enum":["ACCESSIBILITY","SHIZUKU"]},"targetPackage":{"type":"string"}}}""",
            requiredPermission = HighRiskOperationType.DEVICE_CONTROL,
        ),
        McpToolDescriptor(
            name = TOOL_DEVICE_TAP,
            description = "Dispatch a single tap gesture at non-negative screen coordinates (x, y).",
            inputSchemaJson = """{"type":"object","properties":{"x":{"type":"integer","minimum":0},"y":{"type":"integer","minimum":0},"channel":{"type":"string","enum":["ACCESSIBILITY","SHIZUKU"]},"targetPackage":{"type":"string"},"targetSummary":{"type":"string"}},"required":["x","y"]}""",
            requiredPermission = HighRiskOperationType.DEVICE_CONTROL,
        ),
        McpToolDescriptor(
            name = TOOL_DEVICE_TAP_TEXT,
            description = "Find a UI node by visible text/contentDescription or viewId (or its clickable ancestor) and tap its center.",
            inputSchemaJson = """{"type":"object","properties":{"text":{"type":"string","minLength":1},"queryText":{"type":"string","minLength":1},"viewId":{"type":"string","minLength":1},"channel":{"type":"string","enum":["ACCESSIBILITY","SHIZUKU"]},"targetPackage":{"type":"string"},"targetSummary":{"type":"string"}}}""",
            requiredPermission = HighRiskOperationType.DEVICE_CONTROL,
        ),
        McpToolDescriptor(
            name = TOOL_DEVICE_LONG_PRESS,
            description = "Dispatch a press-and-hold gesture at screen coordinates (x, y) for durationMs (default 650ms).",
            inputSchemaJson = """{"type":"object","properties":{"x":{"type":"integer","minimum":0},"y":{"type":"integer","minimum":0},"durationMs":{"type":"integer","minimum":200,"maximum":10000,"default":650},"channel":{"type":"string","enum":["ACCESSIBILITY","SHIZUKU"]},"targetPackage":{"type":"string"},"targetSummary":{"type":"string"}},"required":["x","y"]}""",
            requiredPermission = HighRiskOperationType.DEVICE_CONTROL,
        ),
        McpToolDescriptor(
            name = TOOL_DEVICE_DOUBLE_TAP,
            description = "Dispatch a double-tap gesture at non-negative screen coordinates (x, y).",
            inputSchemaJson = """{"type":"object","properties":{"x":{"type":"integer","minimum":0},"y":{"type":"integer","minimum":0},"channel":{"type":"string","enum":["ACCESSIBILITY","SHIZUKU"]},"targetPackage":{"type":"string"},"targetSummary":{"type":"string"}},"required":["x","y"]}""",
            requiredPermission = HighRiskOperationType.DEVICE_CONTROL,
        ),
        McpToolDescriptor(
            name = TOOL_DEVICE_SWIPE,
            description = "Dispatch a swipe gesture from (x, y) to (endX, endY) over durationMs.",
            inputSchemaJson = """{"type":"object","properties":{"x":{"type":"integer","minimum":0},"y":{"type":"integer","minimum":0},"endX":{"type":"integer","minimum":0},"endY":{"type":"integer","minimum":0},"durationMs":{"type":"integer","minimum":1,"maximum":10000,"default":300},"channel":{"type":"string","enum":["ACCESSIBILITY","SHIZUKU"]},"targetPackage":{"type":"string"},"targetSummary":{"type":"string"}},"required":["x","y","endX","endY"]}""",
            requiredPermission = HighRiskOperationType.DEVICE_CONTROL,
        ),
        McpToolDescriptor(
            name = TOOL_DEVICE_SCROLL_FIND,
            description = "Scroll in the given direction (DOWN, UP, LEFT, RIGHT) up to maxScrolls times until matching text appears.",
            inputSchemaJson = """{"type":"object","properties":{"text":{"type":"string","minLength":1},"queryText":{"type":"string","minLength":1},"direction":{"type":"string","enum":["DOWN","UP","LEFT","RIGHT"],"default":"DOWN"},"maxScrolls":{"type":"integer","minimum":1,"maximum":20,"default":5},"channel":{"type":"string","enum":["ACCESSIBILITY","SHIZUKU"]},"targetPackage":{"type":"string"}}}""",
            requiredPermission = HighRiskOperationType.DEVICE_CONTROL,
        ),
        McpToolDescriptor(
            name = TOOL_DEVICE_WAIT_FOR,
            description = "Wait until a UI node matching text/contentDescription appears or timeoutMs expires.",
            inputSchemaJson = """{"type":"object","properties":{"text":{"type":"string","minLength":1},"queryText":{"type":"string","minLength":1},"timeoutMs":{"type":"integer","minimum":100,"maximum":30000,"default":5000},"channel":{"type":"string","enum":["ACCESSIBILITY","SHIZUKU"]},"targetPackage":{"type":"string"}}}""",
            requiredPermission = HighRiskOperationType.DEVICE_CONTROL,
        ),
        McpToolDescriptor(
            name = TOOL_DEVICE_INPUT_TEXT,
            description = "Input text into the currently focused non-password editable node (max 2000 chars).",
            inputSchemaJson = """{"type":"object","properties":{"text":{"type":"string","minLength":1,"maxLength":2000},"isPasswordTarget":{"type":"boolean","default":false},"channel":{"type":"string","enum":["ACCESSIBILITY","SHIZUKU"]},"targetPackage":{"type":"string"},"targetSummary":{"type":"string"}},"required":["text"]}""",
            requiredPermission = HighRiskOperationType.DEVICE_CONTROL,
        ),
        McpToolDescriptor(
            name = TOOL_DEVICE_GLOBAL_ACTION,
            description = "Perform an allowlisted Android global navigation action (BACK, HOME, RECENTS, NOTIFICATIONS).",
            inputSchemaJson = """{"type":"object","properties":{"action":{"type":"string","enum":["BACK","HOME","RECENTS","NOTIFICATIONS"]},"channel":{"type":"string","enum":["ACCESSIBILITY","SHIZUKU"]},"targetPackage":{"type":"string"}},"required":["action"]}""",
            requiredPermission = HighRiskOperationType.DEVICE_CONTROL,
        ),
        McpToolDescriptor(
            name = TOOL_DEVICE_CLIPBOARD,
            description = "Read from (READ) or write to (WRITE) the Android clipboard.",
            inputSchemaJson = """{"type":"object","properties":{"mode":{"type":"string","enum":["READ","WRITE"],"default":"READ"},"text":{"type":"string","minLength":1,"maxLength":2000},"channel":{"type":"string","enum":["ACCESSIBILITY","SHIZUKU"]},"targetPackage":{"type":"string"}}}""",
            requiredPermission = HighRiskOperationType.DEVICE_CONTROL,
        ),
        McpToolDescriptor(
            name = TOOL_DEVICE_LIST_APPS,
            description = "List launchable installed Android applications with optional name/package filter.",
            inputSchemaJson = """{"type":"object","properties":{"query":{"type":"string"},"limit":{"type":"integer","minimum":1,"maximum":200,"default":60},"channel":{"type":"string","enum":["ACCESSIBILITY","SHIZUKU"]}}}""",
            requiredPermission = HighRiskOperationType.DEVICE_CONTROL,
        ),
        McpToolDescriptor(
            name = TOOL_DEVICE_LAUNCH_APP,
            description = "Launch an installed Android application by package name or fuzzy app name (subject to blockedPackages denylist).",
            inputSchemaJson = """{"type":"object","properties":{"packageName":{"type":"string"},"appName":{"type":"string"},"query":{"type":"string"},"channel":{"type":"string","enum":["ACCESSIBILITY","SHIZUKU"]}}}""",
            requiredPermission = HighRiskOperationType.DEVICE_CONTROL,
        ),
        McpToolDescriptor(
            name = TOOL_DEVICE_LIST_NOTIFICATIONS,
            description = "List recent active status-bar notifications (blocked packages excluded; requires NotificationListenerService and NOTIFICATIONS capability).",
            inputSchemaJson = """{"type":"object","properties":{"maxCount":{"type":"integer","minimum":1,"maximum":100,"default":20},"packageName":{"type":"string"}}}""",
            requiredPermission = HighRiskOperationType.DEVICE_CONTROL,
        ),
        McpToolDescriptor(
            name = TOOL_DEVICE_REPLY_NOTIFICATION,
            description = "Send a direct RemoteInput reply to an active notification by key (blocked packages excluded; requires NOTIFICATIONS capability).",
            inputSchemaJson = """{"type":"object","properties":{"key":{"type":"string","minLength":1},"replyText":{"type":"string","minLength":1,"maxLength":2000},"targetPackage":{"type":"string"}},"required":["key","replyText"]}""",
            requiredPermission = HighRiskOperationType.DEVICE_CONTROL,
        ),
        McpToolDescriptor(
            name = TOOL_DEVICE_SYSTEM_CONTROL,
            description = "Perform allowlisted compliant system controls: volume_get, volume_set, brightness_get, flashlight_set, connectivity_status, alarm_set, open_url_or_deeplink (requires SYSTEM_CONTROL capability).",
            inputSchemaJson = """{"type":"object","properties":{"action":{"type":"string","enum":["volume_get","volume_set","brightness_get","flashlight_set","connectivity_status","alarm_set","open_url_or_deeplink"]},"stream":{"type":"string","enum":["music","media","ring","alarm"]},"percent":{"type":"integer","minimum":0,"maximum":100},"enabled":{"type":"boolean"},"hour":{"type":"integer","minimum":0,"maximum":23},"minute":{"type":"integer","minimum":0,"maximum":59},"seconds":{"type":"integer","minimum":1,"maximum":86400},"label":{"type":"string"},"url":{"type":"string"}},"required":["action"]}""",
            requiredPermission = HighRiskOperationType.DEVICE_CONTROL,
        ),
        McpToolDescriptor(
            name = TOOL_DEVICE_SHIZUKU_EXEC,
            description = "Execute a strictly allowlisted diagnostic/automation command via Shizuku Binder (am, pm, dumpsys, screencap, input, cmd, settings get/list, wm, getprop; requires allowShizuku and SHIZUKU_SHELL capability).",
            inputSchemaJson = """{"type":"object","properties":{"command":{"type":"string","minLength":1,"maxLength":1024},"timeoutMs":{"type":"integer","minimum":200,"maximum":30000,"default":10000},"targetPackage":{"type":"string"}},"required":["command"]}""",
            requiredPermission = HighRiskOperationType.DEVICE_CONTROL,
        ),
        McpToolDescriptor(
            name = TOOL_DEVICE_SHIZUKU_SCREENCAP,
            description = "Capture a compressed JPEG screenshot via Shizuku screencap fallback (requires allowShizuku and SHIZUKU_SHELL capability).",
            inputSchemaJson = """{"type":"object","properties":{"targetPackage":{"type":"string"},"targetSummary":{"type":"string"}}}""",
            requiredPermission = HighRiskOperationType.DEVICE_CONTROL,
        ),
    )

    private val _statusFlow = MutableStateFlow(buildControlStatusLocked())
    override val statusFlow: StateFlow<DeviceControlStatus> = _statusFlow.asStateFlow()

    init {
        executor.setShowHandOverlay(_policyFlow.value.showHandOverlay)
        if (accessibilityConnectedFlow != null) {
            observerScope.launch {
                accessibilityConnectedFlow.collect {
                    refreshStatus()
                }
            }
        }
        mcpAutoRegistrar?.let { attachMcpAutoRegistrar(it) }
    }

    /**
     * Attaches an [AgyMcpAutoRegistrar] after construction so the assembly layer (`AppContainer`)
     * can wire automatic `libagy.so mcp add/remove` synchronization and `registeredInAgyCli` state.
     */
    fun attachMcpAutoRegistrar(registrar: AgyMcpAutoRegistrar) {
        synchronized(stateLock) {
            attachedRegistrar = registrar
            registrarObserverJob?.cancel()
            registeredInAgyCliState = registrar.registrationStateFlow.value.deviceMcpRegistered
            updateStatusFlowsLocked()
        }
        registrarObserverJob = observerScope.launch {
            registrar.registrationStateFlow.collect { regState ->
                setRegisteredInAgyCli(regState.deviceMcpRegistered)
            }
        }
    }

    fun setRegisteredInAgyCli(registered: Boolean) {
        synchronized(stateLock) {
            if (registeredInAgyCliState != registered) {
                registeredInAgyCliState = registered
                updateStatusFlowsLocked()
            }
        }
    }

    /**
     * Returns the active per-session 64-character hex Bearer token while the loopback HTTP MCP
     * server is running, or `null` when stopped.
     */
    fun currentBearerToken(): String? = httpServer.currentBearerToken

    /**
     * Re-probes live accessibility/Shizuku status and updates [statusFlow] and [capabilities].
     */
    fun refreshStatus() {
        synchronized(stateLock) {
            updateStatusFlowsLocked()
        }
    }

    override fun updatePolicy(transform: (DeviceSafetyPolicy) -> DeviceSafetyPolicy) {
        var registrarToSync: AgyMcpAutoRegistrar? = null
        var shouldRegisterNow = false
        var shouldUnregisterNow = false
        var activeEndpoint: String? = null
        var activeToken: String? = null

        synchronized(stateLock) {
            val previous = _policyFlow.value
            val transformed = transform(previous)
            val persisted = store.savePolicy(transformed)
            _policyFlow.value = persisted
            if (!hasExplicitCapabilityToggles && persisted.masterEnabled && !previous.masterEnabled) {
                val upgraded = _capabilityTogglesFlow.value.copy(
                    screenControlEnabled = true,
                    appsAndClipboardEnabled = true,
                )
                _capabilityTogglesFlow.value = upgraded
                saveCapabilityTogglesLocked(upgraded)
            }
            executor.setShowHandOverlay(persisted.showHandOverlay)
            updateStatusFlowsLocked()

            if (httpServer.isRunning && previous.autoRegisterMcp != persisted.autoRegisterMcp) {
                registrarToSync = attachedRegistrar
                activeEndpoint = httpServer.endpointUrl
                activeToken = httpServer.currentBearerToken
                shouldRegisterNow = persisted.autoRegisterMcp && activeEndpoint != null && activeToken != null
                shouldUnregisterNow = !persisted.autoRegisterMcp
            }
        }

        val reg = registrarToSync
        if (reg != null) {
            if (shouldRegisterNow) {
                syncScope.launch { reg.registerDeviceMcp(activeEndpoint!!, activeToken!!) }
            } else if (shouldUnregisterNow) {
                syncScope.launch { reg.unregisterDeviceMcp() }
            }
        }
    }

    fun currentCapabilityToggles(): DeviceCapabilityToggles = _capabilityTogglesFlow.value

    fun updateCapabilityToggles(transform: (DeviceCapabilityToggles) -> DeviceCapabilityToggles) {
        synchronized(stateLock) {
            val updated = transform(_capabilityTogglesFlow.value)
            hasExplicitCapabilityToggles = true
            _capabilityTogglesFlow.value = updated
            saveCapabilityTogglesLocked(updated)
            updateStatusFlowsLocked()
        }
    }

    fun setCapabilityEnabled(category: DeviceCapabilityCategory, enabled: Boolean) {
        updateCapabilityToggles { current -> current.withCategory(category, enabled) }
    }

    override fun triggerEmergencyStop() {
        synchronized(stateLock) {
            emergencyStopped = true
            updateStatusFlowsLocked()
        }
    }

    override fun clearEmergencyStop() {
        synchronized(stateLock) {
            emergencyStopped = false
            updateStatusFlowsLocked()
        }
    }

    override fun clearAuditLogs() {
        synchronized(stateLock) {
            store.clearAuditLogs()
            _auditLogsFlow.value = emptyList()
            updateStatusFlowsLocked()
        }
    }

    override fun startMcpServer(): Result<String> {
        var autoRegister = false
        var registrar: AgyMcpAutoRegistrar? = null
        var bearerToken: String? = null

        val result = synchronized(stateLock) {
            runCatching {
                val policy = _policyFlow.value
                executor.setShowHandOverlay(policy.showHandOverlay)
                val endpointUrl = httpServer.start()
                bearerToken = httpServer.currentBearerToken
                autoRegister = policy.autoRegisterMcp
                registrar = attachedRegistrar
                _mcpStatus.value = McpServerStatus.RUNNING
                updateStatusFlowsLocked()
                endpointUrl
            }.onFailure {
                _mcpStatus.value = McpServerStatus.ERROR
                updateStatusFlowsLocked()
            }
        }

        result.onSuccess { endpointUrl ->
            val token = bearerToken
            if (autoRegister && registrar != null && !token.isNullOrBlank()) {
                syncScope.launch {
                    registrar!!.registerDeviceMcp(endpointUrl, token)
                }
            }
            onServerLifecycleChanged?.invoke(true, endpointUrl, token, autoRegister)
        }
        return result
    }

    override fun stopMcpServer() {
        val registrar: AgyMcpAutoRegistrar?
        val autoRegister: Boolean
        synchronized(stateLock) {
            httpServer.stop()
            _mcpStatus.value = McpServerStatus.DISABLED
            registrar = attachedRegistrar
            autoRegister = _policyFlow.value.autoRegisterMcp
            updateStatusFlowsLocked()
        }

        if (registrar != null) {
            syncScope.launch {
                registrar.unregisterDeviceMcp()
            }
        }
        onServerLifecycleChanged?.invoke(false, null, null, autoRegister)
    }

    override fun executeAction(request: DeviceActionRequest): DeviceActionResult =
        executeActionInternal(
            request = request,
            maxNodes = DeviceAccessibilityBridge.DEFAULT_MAX_NODES,
            appLimit = DeviceAccessibilityBridge.DEFAULT_APP_LIST_LIMIT,
        )

    private fun executeActionInternal(
        request: DeviceActionRequest,
        maxNodes: Int,
        appLimit: Int = DeviceAccessibilityBridge.DEFAULT_APP_LIST_LIMIT,
    ): DeviceActionResult {
        val currentPolicy: DeviceSafetyPolicy
        val currentToggles: DeviceCapabilityToggles
        val isEmergency: Boolean
        synchronized(stateLock) {
            currentPolicy = _policyFlow.value
            currentToggles = _capabilityTogglesFlow.value
            isEmergency = emergencyStopped
        }

        var effectiveRequest = request
        if (request.action == DeviceActionKind.LAUNCH_APP &&
            currentPolicy.masterEnabled &&
            !isEmergency &&
            request.targetPackage.isBlank() &&
            !request.queryText.isNullOrBlank()
        ) {
            val query = request.queryText.trim()
            val apps = runCatching {
                executor.listLaunchableApps(query = query, limit = 50).getOrDefault(emptyList())
            }.getOrDefault(emptyList())
            val matched = DeviceAccessibilityBridge.resolveAppPackageByNameOrPackage(apps, query)
            if (matched != null) {
                effectiveRequest = request.copy(targetPackage = matched.packageName)
            }
        }

        val resolvedPackage = effectiveRequest.targetPackage.trim().ifEmpty {
            if (effectiveRequest.action == DeviceActionKind.LAUNCH_APP) {
                ""
            } else {
                runCatching { executor.currentForegroundPackage().trim() }.getOrDefault("")
            }
        }
        val detectedPasswordFocus = effectiveRequest.action == DeviceActionKind.INPUT_TEXT &&
            runCatching { executor.isFocusedNodePassword() }.getOrDefault(false)
        val effectiveIsPassword = effectiveRequest.isPasswordTarget || detectedPasswordFocus
        val safeTargetSummary = effectiveRequest.targetSummary.trim().ifEmpty {
            buildSafeTargetSummary(effectiveRequest, resolvedPackage, effectiveIsPassword)
        }

        val enrichedRequest = effectiveRequest.copy(
            targetPackage = resolvedPackage,
            targetSummary = safeTargetSummary,
            isPasswordTarget = effectiveIsPassword,
        )

        if (!isEmergency && currentPolicy.masterEnabled) {
            val requiredCategory = categoryForAction(enrichedRequest.action)
            if (!currentToggles.isEnabled(requiredCategory)) {
                val reason = capabilityDisabledMessage(requiredCategory)
                recordAuditEntry(
                    action = enrichedRequest.action,
                    channel = enrichedRequest.channel,
                    targetSummary = safeTargetSummary,
                    targetPackage = resolvedPackage,
                    allowed = false,
                    resultSummary = "Denied: $reason",
                )
                return DeviceActionResult(
                    success = false,
                    message = reason,
                )
            }
        }

        val decision = safetyGuard.evaluate(
            request = enrichedRequest,
            policy = currentPolicy,
            emergencyStopped = isEmergency,
        )

        if (!decision.allowed) {
            recordAuditEntry(
                action = enrichedRequest.action,
                channel = enrichedRequest.channel,
                targetSummary = safeTargetSummary,
                targetPackage = resolvedPackage,
                allowed = false,
                resultSummary = "Denied: ${decision.reason}",
            )
            return DeviceActionResult(
                success = false,
                message = decision.reason,
            )
        }

        val actionResult = dispatchAllowedAction(enrichedRequest, currentPolicy, maxNodes, appLimit)
        recordAuditEntry(
            action = enrichedRequest.action,
            channel = enrichedRequest.channel,
            targetSummary = safeTargetSummary,
            targetPackage = resolvedPackage,
            allowed = true,
            resultSummary = if (actionResult.success) {
                "OK: ${actionResult.message}"
            } else {
                "Error: ${actionResult.message}"
            },
        )
        return actionResult
    }

    // ---- AndroidDeviceMcpContract compatibility bridge ----

    override suspend fun start(): Result<Unit> = startMcpServer().map { Unit }

    override suspend fun stop(): Result<Unit> {
        stopMcpServer()
        return Result.success(Unit)
    }

    override suspend fun inspectUiHierarchy(): Result<String> {
        val res = executeAction(DeviceActionRequest(action = DeviceActionKind.GET_UI_TREE))
        return if (res.success) {
            Result.success(res.payloadJson ?: """{"nodes":[],"count":0}""")
        } else {
            Result.failure(IllegalStateException(res.message))
        }
    }

    override suspend fun performAction(action: DeviceAction): Result<Unit> {
        val request = when (action) {
            is DeviceAction.Tap -> DeviceActionRequest(
                action = DeviceActionKind.TAP,
                x = action.x,
                y = action.y,
            )
            is DeviceAction.Swipe -> DeviceActionRequest(
                action = DeviceActionKind.SWIPE,
                x = action.startX,
                y = action.startY,
                endX = action.endX,
                endY = action.endY,
                durationMs = action.durationMs,
            )
            is DeviceAction.InputText -> DeviceActionRequest(
                action = DeviceActionKind.INPUT_TEXT,
                text = action.text,
            )
            is DeviceAction.GlobalKey -> DeviceActionRequest(
                action = DeviceActionKind.GLOBAL_ACTION,
                globalActionName = action.keyCodeName,
            )
            is DeviceAction.ShizukuShell -> {
                return Result.failure(
                    SecurityException("Raw Shizuku shell commands are disabled by DeviceSafetyPolicy."),
                )
            }
        }
        val res = executeAction(request)
        return if (res.success) {
            Result.success(Unit)
        } else {
            Result.failure(SecurityException(res.message))
        }
    }

    override suspend fun invokeTool(request: McpToolCallRequest): McpToolCallResult {
        val args = parseArgumentsObject(request.argumentsJson)
            ?: return McpToolCallResult(
                success = false,
                errorMessage = "Invalid JSON arguments for tool '${request.toolName}'.",
            )
        val rich = handleMcpToolCallRich(request.toolName, args)
        return if (rich.success) {
            val textOutput = rich.primaryTextJson
                ?: rich.contentBlocks.filterIsInstance<McpContentBlock.Text>().firstOrNull()?.text
                ?: "{}"
            McpToolCallResult(success = true, outputJson = textOutput)
        } else {
            McpToolCallResult(success = false, errorMessage = rich.errorMessage)
        }
    }

    // ---- Internal tool dispatch & auditing ----

    private fun handleMcpToolCallRich(toolName: String, args: JsonObject): RichMcpToolCallResult {
        val channel = parseChannel(args["channel"]?.jsonPrimitive?.contentOrNull)
            ?: return RichMcpToolCallResult(
                success = false,
                errorMessage = "Invalid 'channel' argument; expected ACCESSIBILITY or SHIZUKU.",
            )
        val targetPackage = args["targetPackage"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val targetSummary = args["targetSummary"]?.jsonPrimitive?.contentOrNull.orEmpty()

        if (toolName == TOOL_DEVICE_SCREENSHOT) {
            val (result, payload) = executeScreenshotAction(
                DeviceActionRequest(
                    action = DeviceActionKind.SCREENSHOT,
                    channel = channel,
                    targetPackage = targetPackage,
                    targetSummary = targetSummary,
                ),
            )
            return if (result.success && payload != null) {
                val metaJson = buildJsonObject {
                    put("status", "ok")
                    put("path", payload.filePath)
                    put("filePath", payload.filePath)
                    put("width", payload.width)
                    put("height", payload.height)
                    put("sizeBytes", payload.sizeBytes)
                    put("mimeType", "image/jpeg")
                }.toString()
                RichMcpToolCallResult(
                    success = true,
                    contentBlocks = listOf(
                        McpContentBlock.Image(
                            base64Data = payload.base64Jpeg,
                            mimeType = "image/jpeg",
                        ),
                        McpContentBlock.Text(metaJson),
                    ),
                    primaryTextJson = result.payloadJson ?: metaJson,
                )
            } else {
                RichMcpToolCallResult(
                    success = false,
                    errorMessage = result.message,
                )
            }
        }

        val result: DeviceActionResult = when (toolName) {
            TOOL_DEVICE_CONTEXT -> executeAction(
                DeviceActionRequest(
                    action = DeviceActionKind.GET_CONTEXT,
                    channel = channel,
                    targetPackage = targetPackage,
                    targetSummary = targetSummary,
                ),
            )

            TOOL_DEVICE_GET_UI_TREE -> {
                val maxNodes = args["maxNodes"]?.jsonPrimitive?.intOrNull
                    ?: DeviceAccessibilityBridge.DEFAULT_MAX_NODES
                executeActionInternal(
                    request = DeviceActionRequest(
                        action = DeviceActionKind.GET_UI_TREE,
                        channel = channel,
                        targetPackage = targetPackage,
                        targetSummary = targetSummary,
                    ),
                    maxNodes = maxNodes,
                )
            }

            TOOL_DEVICE_TAP -> executeAction(
                DeviceActionRequest(
                    action = DeviceActionKind.TAP,
                    channel = channel,
                    targetPackage = targetPackage,
                    targetSummary = targetSummary,
                    x = args["x"]?.jsonPrimitive?.intOrNull,
                    y = args["y"]?.jsonPrimitive?.intOrNull,
                ),
            )

            TOOL_DEVICE_TAP_TEXT -> executeAction(
                DeviceActionRequest(
                    action = DeviceActionKind.TAP_TEXT,
                    channel = channel,
                    targetPackage = targetPackage,
                    targetSummary = targetSummary,
                    queryText = stringArg(args, "text", "queryText", "query"),
                    viewId = stringArg(args, "viewId", "resourceId"),
                ),
            )

            TOOL_DEVICE_LONG_PRESS -> executeAction(
                DeviceActionRequest(
                    action = DeviceActionKind.LONG_PRESS,
                    channel = channel,
                    targetPackage = targetPackage,
                    targetSummary = targetSummary,
                    x = args["x"]?.jsonPrimitive?.intOrNull,
                    y = args["y"]?.jsonPrimitive?.intOrNull,
                    durationMs = args["durationMs"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
                        ?: DeviceAccessibilityBridge.DEFAULT_LONG_PRESS_DURATION_MS,
                ),
            )

            TOOL_DEVICE_DOUBLE_TAP -> executeAction(
                DeviceActionRequest(
                    action = DeviceActionKind.DOUBLE_TAP,
                    channel = channel,
                    targetPackage = targetPackage,
                    targetSummary = targetSummary,
                    x = args["x"]?.jsonPrimitive?.intOrNull,
                    y = args["y"]?.jsonPrimitive?.intOrNull,
                ),
            )

            TOOL_DEVICE_SWIPE -> executeAction(
                DeviceActionRequest(
                    action = DeviceActionKind.SWIPE,
                    channel = channel,
                    targetPackage = targetPackage,
                    targetSummary = targetSummary,
                    x = args["x"]?.jsonPrimitive?.intOrNull ?: args["startX"]?.jsonPrimitive?.intOrNull,
                    y = args["y"]?.jsonPrimitive?.intOrNull ?: args["startY"]?.jsonPrimitive?.intOrNull,
                    endX = args["endX"]?.jsonPrimitive?.intOrNull,
                    endY = args["endY"]?.jsonPrimitive?.intOrNull,
                    durationMs = args["durationMs"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 300L,
                ),
            )

            TOOL_DEVICE_SCROLL_FIND -> executeAction(
                DeviceActionRequest(
                    action = DeviceActionKind.SCROLL_FIND,
                    channel = channel,
                    targetPackage = targetPackage,
                    targetSummary = targetSummary,
                    queryText = stringArg(args, "text", "queryText", "query"),
                    direction = args["direction"]?.jsonPrimitive?.contentOrNull ?: "DOWN",
                    maxScrolls = args["maxScrolls"]?.jsonPrimitive?.intOrNull ?: 5,
                ),
            )

            TOOL_DEVICE_WAIT_FOR -> executeAction(
                DeviceActionRequest(
                    action = DeviceActionKind.WAIT_FOR,
                    channel = channel,
                    targetPackage = targetPackage,
                    targetSummary = targetSummary,
                    queryText = stringArg(args, "text", "queryText", "query"),
                    timeoutMs = args["timeoutMs"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 5_000L,
                ),
            )

            TOOL_DEVICE_INPUT_TEXT -> executeAction(
                DeviceActionRequest(
                    action = DeviceActionKind.INPUT_TEXT,
                    channel = channel,
                    targetPackage = targetPackage,
                    targetSummary = targetSummary,
                    text = args["text"]?.jsonPrimitive?.contentOrNull,
                    isPasswordTarget = args["isPasswordTarget"]?.jsonPrimitive?.booleanOrNull ?: false,
                ),
            )

            TOOL_DEVICE_GLOBAL_ACTION -> executeAction(
                DeviceActionRequest(
                    action = DeviceActionKind.GLOBAL_ACTION,
                    channel = channel,
                    targetPackage = targetPackage,
                    targetSummary = targetSummary,
                    globalActionName = stringArg(args, "action", "globalActionName"),
                ),
            )

            TOOL_DEVICE_CLIPBOARD -> {
                val clipText = args["text"]?.jsonPrimitive?.contentOrNull
                val rawMode = args["mode"]?.jsonPrimitive?.contentOrNull?.trim()?.uppercase()
                val effectiveMode = when {
                    rawMode == null && clipText != null -> "WRITE"
                    rawMode == null -> "READ"
                    rawMode == "READ" || rawMode == "WRITE" -> rawMode
                    else -> return RichMcpToolCallResult(
                        success = false,
                        errorMessage = "Invalid clipboard mode '$rawMode'; expected READ or WRITE.",
                    )
                }
                val actionKind = if (effectiveMode == "WRITE") {
                    DeviceActionKind.CLIPBOARD_WRITE
                } else {
                    DeviceActionKind.CLIPBOARD_READ
                }
                executeAction(
                    DeviceActionRequest(
                        action = actionKind,
                        channel = channel,
                        targetPackage = targetPackage,
                        targetSummary = targetSummary,
                        text = clipText,
                        clipboardMode = effectiveMode,
                    ),
                )
            }

            TOOL_DEVICE_LIST_APPS -> {
                val query = stringArg(args, "query", "queryText")
                val limit = args["limit"]?.jsonPrimitive?.intOrNull
                    ?: DeviceAccessibilityBridge.DEFAULT_APP_LIST_LIMIT
                executeActionInternal(
                    request = DeviceActionRequest(
                        action = DeviceActionKind.LIST_APPS,
                        channel = channel,
                        targetPackage = targetPackage,
                        targetSummary = targetSummary,
                        queryText = query,
                    ),
                    maxNodes = DeviceAccessibilityBridge.DEFAULT_MAX_NODES,
                    appLimit = limit,
                )
            }

            TOOL_DEVICE_LAUNCH_APP -> {
                val rawPkg = (stringArg(args, "packageName") ?: targetPackage).trim()
                val rawAppName = stringArg(args, "appName", "query", "queryText")?.trim().orEmpty()
                val resolvedPkg = if (rawPkg.isNotEmpty() && safetyGuard.isValidPackageName(rawPkg)) rawPkg else ""
                val fallbackQuery = rawAppName.ifEmpty { if (resolvedPkg.isEmpty()) rawPkg else "" }.ifEmpty { null }
                executeAction(
                    DeviceActionRequest(
                        action = DeviceActionKind.LAUNCH_APP,
                        channel = channel,
                        targetPackage = resolvedPkg,
                        targetSummary = targetSummary,
                        queryText = fallbackQuery,
                    ),
                )
            }

            TOOL_DEVICE_LIST_NOTIFICATIONS -> return handleListNotificationsTool(args, targetPackage)

            TOOL_DEVICE_REPLY_NOTIFICATION -> return handleReplyNotificationTool(args, targetPackage)

            TOOL_DEVICE_SYSTEM_CONTROL -> return handleSystemControlTool(args, targetPackage)

            TOOL_DEVICE_SHIZUKU_EXEC -> return handleShizukuExecTool(args, targetPackage)

            TOOL_DEVICE_SHIZUKU_SCREENCAP -> return handleShizukuScreencapTool(targetPackage, targetSummary)

            else -> return RichMcpToolCallResult(
                success = false,
                errorMessage = "Unknown Android Device MCP tool '$toolName'.",
            )
        }

        return if (result.success) {
            val outText = result.payloadJson ?: buildJsonObject {
                put("status", "ok")
                put("message", result.message)
            }.toString()
            RichMcpToolCallResult(
                success = true,
                contentBlocks = listOf(McpContentBlock.Text(outText)),
                primaryTextJson = outText,
            )
        } else {
            RichMcpToolCallResult(
                success = false,
                errorMessage = result.message,
            )
        }
    }

    private fun executeScreenshotAction(
        request: DeviceActionRequest,
    ): Pair<DeviceActionResult, ScreenshotPayload?> {
        val currentPolicy: DeviceSafetyPolicy
        val currentToggles: DeviceCapabilityToggles
        val isEmergency: Boolean
        synchronized(stateLock) {
            currentPolicy = _policyFlow.value
            currentToggles = _capabilityTogglesFlow.value
            isEmergency = emergencyStopped
        }

        val resolvedPackage = request.targetPackage.trim().ifEmpty {
            runCatching { executor.currentForegroundPackage().trim() }.getOrDefault("")
        }
        val safeTargetSummary = request.targetSummary.trim().ifEmpty { "screenshot" }
        val enrichedRequest = request.copy(
            targetPackage = resolvedPackage,
            targetSummary = safeTargetSummary,
        )

        if (!isEmergency && currentPolicy.masterEnabled &&
            !currentToggles.isEnabled(DeviceCapabilityCategory.SCREEN_CONTROL)
        ) {
            val reason = capabilityDisabledMessage(DeviceCapabilityCategory.SCREEN_CONTROL)
            recordAuditEntry(
                action = enrichedRequest.action,
                channel = enrichedRequest.channel,
                targetSummary = safeTargetSummary,
                targetPackage = resolvedPackage,
                allowed = false,
                resultSummary = "Denied: $reason",
            )
            return DeviceActionResult(success = false, message = reason) to null
        }

        val decision = safetyGuard.evaluate(
            request = enrichedRequest,
            policy = currentPolicy,
            emergencyStopped = isEmergency,
        )
        if (!decision.allowed) {
            recordAuditEntry(
                action = enrichedRequest.action,
                channel = enrichedRequest.channel,
                targetSummary = safeTargetSummary,
                targetPackage = resolvedPackage,
                allowed = false,
                resultSummary = "Denied: ${decision.reason}",
            )
            return DeviceActionResult(success = false, message = decision.reason) to null
        }

        val screenshotResult = executor.takeCompressedScreenshot()
        val pair = screenshotResult.fold(
            onSuccess = { payload ->
                val payloadJson = buildJsonObject {
                    put("status", "ok")
                    put("mimeType", "image/jpeg")
                    put("path", payload.filePath)
                    put("filePath", payload.filePath)
                    put("width", payload.width)
                    put("height", payload.height)
                    put("sizeBytes", payload.sizeBytes)
                    put("base64", payload.base64Jpeg)
                }.toString()
                DeviceActionResult(
                    success = true,
                    message = "Captured compressed JPEG screenshot (${payload.width}x${payload.height}, ${payload.sizeBytes} bytes).",
                    payloadJson = payloadJson,
                ) to payload
            },
            onFailure = { err ->
                DeviceActionResult(
                    success = false,
                    message = err.message ?: err.javaClass.simpleName,
                ) to null
            },
        )
        val res = pair.first
        recordAuditEntry(
            action = enrichedRequest.action,
            channel = enrichedRequest.channel,
            targetSummary = safeTargetSummary,
            targetPackage = resolvedPackage,
            allowed = true,
            resultSummary = if (res.success) "OK: ${res.message}" else "Error: ${res.message}",
        )
        return pair
    }

    private fun dispatchAllowedAction(
        request: DeviceActionRequest,
        policy: DeviceSafetyPolicy,
        maxNodes: Int,
        appLimit: Int,
    ): DeviceActionResult = when (request.action) {
        DeviceActionKind.GET_CONTEXT -> executor.getDeviceContext().fold(
            onSuccess = { snapshot ->
                val payload = buildJsonObject {
                    put("status", "ok")
                    put("timestampMs", snapshot.timestampMs)
                    put("isoTime", snapshot.isoTime)
                    put("foregroundPackage", snapshot.foregroundPackage)
                    put("screenWidthPx", snapshot.screenWidthPx)
                    put("screenHeightPx", snapshot.screenHeightPx)
                    put("densityDpi", snapshot.densityDpi)
                    put("density", snapshot.density)
                    put("batteryLevelPct", snapshot.batteryLevelPct)
                    put("isCharging", snapshot.isCharging)
                    put("networkType", snapshot.networkType)
                    put("isNetworkConnected", snapshot.isNetworkConnected)
                    put("isScreenLocked", snapshot.isScreenLocked)
                    put("isScreenInteractive", snapshot.isScreenInteractive)
                    put("accessibilityConnected", snapshot.accessibilityConnected)
                }
                DeviceActionResult(
                    success = true,
                    message = "Captured device context (fg=${snapshot.foregroundPackage.ifBlank { "<unknown>" }}).",
                    payloadJson = json.encodeToString(payload),
                )
            },
            onFailure = { err ->
                DeviceActionResult(success = false, message = err.message ?: err.javaClass.simpleName)
            },
        )

        DeviceActionKind.GET_UI_TREE -> executor.getUiTree(maxNodes).fold(
            onSuccess = { nodes ->
                val sanitizedNodes = sanitizeUiNodes(nodes, policy.blockedPackages)
                val payload = buildJsonObject {
                    put("count", sanitizedNodes.size)
                    put(
                        "nodes",
                        json.encodeToJsonElement(ListSerializer(DeviceUiNode.serializer()), sanitizedNodes),
                    )
                }
                DeviceActionResult(
                    success = true,
                    message = "Captured ${sanitizedNodes.size} UI nodes.",
                    payloadJson = json.encodeToString(payload),
                )
            },
            onFailure = { err ->
                DeviceActionResult(
                    success = false,
                    message = err.message ?: err.javaClass.simpleName,
                )
            },
        )

        DeviceActionKind.TAP -> {
            val x = request.x!!
            val y = request.y!!
            executor.tap(x, y).fold(
                onSuccess = {
                    val payload = buildJsonObject {
                        put("status", "ok")
                        put("x", x)
                        put("y", y)
                    }
                    DeviceActionResult(
                        success = true,
                        message = "Dispatched tap at ($x, $y).",
                        payloadJson = json.encodeToString(payload),
                    )
                },
                onFailure = { err ->
                    DeviceActionResult(success = false, message = err.message ?: err.javaClass.simpleName)
                },
            )
        }

        DeviceActionKind.TAP_TEXT -> executor.tapByTextOrId(request.queryText, request.viewId).fold(
            onSuccess = { match ->
                val payload = buildJsonObject {
                    put("status", "ok")
                    put("matchedText", match.matchedText)
                    put("viewId", match.viewId)
                    put("className", match.className)
                    put("x", match.x)
                    put("y", match.y)
                    put("usedParentClickable", match.usedParentClickable)
                }
                DeviceActionResult(
                    success = true,
                    message = "Tapped node '${match.matchedText.ifBlank { match.viewId }}' at (${match.x}, ${match.y}).",
                    payloadJson = json.encodeToString(payload),
                )
            },
            onFailure = { err ->
                DeviceActionResult(success = false, message = err.message ?: err.javaClass.simpleName)
            },
        )

        DeviceActionKind.LONG_PRESS -> {
            val x = request.x!!
            val y = request.y!!
            val durationMs = request.durationMs
            executor.longPress(x, y, durationMs).fold(
                onSuccess = {
                    val payload = buildJsonObject {
                        put("status", "ok")
                        put("x", x)
                        put("y", y)
                        put("durationMs", durationMs)
                    }
                    DeviceActionResult(
                        success = true,
                        message = "Dispatched long press at ($x, $y) for ${durationMs}ms.",
                        payloadJson = json.encodeToString(payload),
                    )
                },
                onFailure = { err ->
                    DeviceActionResult(success = false, message = err.message ?: err.javaClass.simpleName)
                },
            )
        }

        DeviceActionKind.DOUBLE_TAP -> {
            val x = request.x!!
            val y = request.y!!
            executor.doubleTap(x, y).fold(
                onSuccess = {
                    val payload = buildJsonObject {
                        put("status", "ok")
                        put("x", x)
                        put("y", y)
                    }
                    DeviceActionResult(
                        success = true,
                        message = "Dispatched double tap at ($x, $y).",
                        payloadJson = json.encodeToString(payload),
                    )
                },
                onFailure = { err ->
                    DeviceActionResult(success = false, message = err.message ?: err.javaClass.simpleName)
                },
            )
        }

        DeviceActionKind.SWIPE -> {
            val x = request.x!!
            val y = request.y!!
            val endX = request.endX!!
            val endY = request.endY!!
            val durationMs = request.durationMs
            executor.swipe(x, y, endX, endY, durationMs).fold(
                onSuccess = {
                    val payload = buildJsonObject {
                        put("status", "ok")
                        put("x", x)
                        put("y", y)
                        put("endX", endX)
                        put("endY", endY)
                        put("durationMs", durationMs)
                    }
                    DeviceActionResult(
                        success = true,
                        message = "Dispatched swipe ($x,$y)->($endX,$endY) in ${durationMs}ms.",
                        payloadJson = json.encodeToString(payload),
                    )
                },
                onFailure = { err ->
                    DeviceActionResult(success = false, message = err.message ?: err.javaClass.simpleName)
                },
            )
        }

        DeviceActionKind.SCROLL_FIND -> {
            val query = request.queryText!!.trim()
            val direction = request.direction.trim().uppercase()
            executor.scrollFind(query, direction, request.maxScrolls, policy.blockedPackages).fold(
                onSuccess = { scrollResult ->
                    val sanitizedNode = scrollResult.matchedNode?.let {
                        sanitizeUiNodes(listOf(it), policy.blockedPackages).firstOrNull()
                    }
                    val payload = buildJsonObject {
                        put("status", if (scrollResult.found) "ok" else "not_found")
                        put("found", scrollResult.found)
                        put("scrollsPerformed", scrollResult.scrollsPerformed)
                        put("direction", scrollResult.direction)
                        sanitizedNode?.let {
                            put("matchedNode", json.encodeToJsonElement(DeviceUiNode.serializer(), it))
                        }
                    }
                    DeviceActionResult(
                        success = scrollResult.found,
                        message = if (scrollResult.found) {
                            "Found '$query' after ${scrollResult.scrollsPerformed} scroll(s) ($direction)."
                        } else {
                            "Did not find '$query' after ${scrollResult.scrollsPerformed} scroll(s) ($direction)."
                        },
                        payloadJson = json.encodeToString(payload),
                    )
                },
                onFailure = { err ->
                    DeviceActionResult(success = false, message = err.message ?: err.javaClass.simpleName)
                },
            )
        }

        DeviceActionKind.WAIT_FOR -> {
            val query = request.queryText!!.trim()
            executor.waitForText(query, request.timeoutMs, policy.blockedPackages).fold(
                onSuccess = { waitResult ->
                    val sanitizedNode = waitResult.matchedNode?.let {
                        sanitizeUiNodes(listOf(it), policy.blockedPackages).firstOrNull()
                    }
                    val payload = buildJsonObject {
                        put("status", if (waitResult.found) "ok" else "timeout")
                        put("found", waitResult.found)
                        put("elapsedMs", waitResult.elapsedMs)
                        sanitizedNode?.let {
                            put("matchedNode", json.encodeToJsonElement(DeviceUiNode.serializer(), it))
                        }
                    }
                    DeviceActionResult(
                        success = waitResult.found,
                        message = if (waitResult.found) {
                            "Matched '$query' in ${waitResult.elapsedMs}ms."
                        } else {
                            "Timed out waiting for '$query' after ${waitResult.elapsedMs}ms."
                        },
                        payloadJson = json.encodeToString(payload),
                    )
                },
                onFailure = { err ->
                    DeviceActionResult(success = false, message = err.message ?: err.javaClass.simpleName)
                },
            )
        }

        DeviceActionKind.INPUT_TEXT -> {
            val text = request.text!!
            executor.inputText(text).fold(
                onSuccess = {
                    val payload = buildJsonObject {
                        put("status", "ok")
                        put("length", text.length)
                    }
                    DeviceActionResult(
                        success = true,
                        message = "Input ${text.length} characters into focused node.",
                        payloadJson = json.encodeToString(payload),
                    )
                },
                onFailure = { err ->
                    DeviceActionResult(success = false, message = err.message ?: err.javaClass.simpleName)
                },
            )
        }

        DeviceActionKind.GLOBAL_ACTION -> {
            val normalized = request.globalActionName!!.trim().uppercase()
            executor.globalAction(normalized).fold(
                onSuccess = {
                    val payload = buildJsonObject {
                        put("status", "ok")
                        put("action", normalized)
                    }
                    DeviceActionResult(
                        success = true,
                        message = "Performed global action $normalized.",
                        payloadJson = json.encodeToString(payload),
                    )
                },
                onFailure = { err ->
                    DeviceActionResult(success = false, message = err.message ?: err.javaClass.simpleName)
                },
            )
        }

        DeviceActionKind.CLIPBOARD_READ -> executor.readClipboard().fold(
            onSuccess = { clip ->
                val payload = buildJsonObject {
                    put("status", "ok")
                    put("mode", "READ")
                    put("text", clip)
                    put("length", clip.length)
                }
                DeviceActionResult(
                    success = true,
                    message = "Read clipboard (${clip.length} chars).",
                    payloadJson = json.encodeToString(payload),
                )
            },
            onFailure = { err ->
                DeviceActionResult(success = false, message = err.message ?: err.javaClass.simpleName)
            },
        )

        DeviceActionKind.CLIPBOARD_WRITE -> {
            val text = request.text!!
            executor.writeClipboard(text).fold(
                onSuccess = {
                    val payload = buildJsonObject {
                        put("status", "ok")
                        put("mode", "WRITE")
                        put("length", text.length)
                    }
                    DeviceActionResult(
                        success = true,
                        message = "Wrote ${text.length} characters to clipboard.",
                        payloadJson = json.encodeToString(payload),
                    )
                },
                onFailure = { err ->
                    DeviceActionResult(success = false, message = err.message ?: err.javaClass.simpleName)
                },
            )
        }

        DeviceActionKind.LIST_APPS -> executor.listLaunchableApps(request.queryText, appLimit).fold(
            onSuccess = { apps ->
                val appsArray = buildJsonArray {
                    for (app in apps) {
                        add(
                            buildJsonObject {
                                put("packageName", app.packageName)
                                put("appName", app.appName)
                                put("isSystemApp", app.isSystemApp)
                                put("blocked", safetyGuard.isPackageBlocked(app.packageName, policy.blockedPackages))
                            },
                        )
                    }
                }
                val payload = buildJsonObject {
                    put("status", "ok")
                    put("count", apps.size)
                    put("apps", appsArray)
                }
                DeviceActionResult(
                    success = true,
                    message = "Listed ${apps.size} launchable app(s).",
                    payloadJson = json.encodeToString(payload),
                )
            },
            onFailure = { err ->
                DeviceActionResult(success = false, message = err.message ?: err.javaClass.simpleName)
            },
        )

        DeviceActionKind.LAUNCH_APP -> {
            val pkg = request.targetPackage.trim()
            if (pkg.isEmpty()) {
                val queryDesc = request.queryText?.trim().orEmpty()
                DeviceActionResult(
                    success = false,
                    message = if (queryDesc.isNotEmpty()) {
                        "No launchable application matched '$queryDesc'."
                    } else {
                        "LAUNCH_APP requires a valid Android packageName or appName."
                    },
                )
            } else {
                executor.launchApp(pkg, policy.blockedPackages).fold(
                    onSuccess = { summary ->
                        val payload = buildJsonObject {
                            put("status", "ok")
                            put("packageName", pkg)
                            put("summary", summary)
                        }
                        DeviceActionResult(
                            success = true,
                            message = summary,
                            payloadJson = json.encodeToString(payload),
                        )
                    },
                    onFailure = { err ->
                        DeviceActionResult(success = false, message = err.message ?: err.javaClass.simpleName)
                    },
                )
            }
        }

        DeviceActionKind.SCREENSHOT -> executor.takeCompressedScreenshot().fold(
            onSuccess = { shot ->
                val payload = buildJsonObject {
                    put("status", "ok")
                    put("mimeType", "image/jpeg")
                    put("path", shot.filePath)
                    put("filePath", shot.filePath)
                    put("width", shot.width)
                    put("height", shot.height)
                    put("sizeBytes", shot.sizeBytes)
                    put("base64", shot.base64Jpeg)
                }
                DeviceActionResult(
                    success = true,
                    message = "Captured screenshot (${shot.width}x${shot.height}, ${shot.sizeBytes} bytes).",
                    payloadJson = json.encodeToString(payload),
                )
            },
            onFailure = { err ->
                DeviceActionResult(success = false, message = err.message ?: err.javaClass.simpleName)
            },
        )
    }

    private fun sanitizeUiNodes(
        nodes: List<DeviceUiNode>,
        blockedPackages: Set<String>,
    ): List<DeviceUiNode> = nodes
        .filterNot { node ->
            node.packageName.isNotBlank() &&
                safetyGuard.isPackageBlocked(node.packageName, blockedPackages)
        }
        .map { node ->
            if (node.isPassword) node.copy(text = "") else node
        }

    private fun recordAuditEntry(
        action: DeviceActionKind,
        channel: DeviceControlChannel,
        targetSummary: String,
        targetPackage: String,
        allowed: Boolean,
        resultSummary: String,
    ) {
        synchronized(stateLock) {
            store.appendAuditEntry(
                DeviceAuditEntry(
                    id = uuidGenerator(),
                    timestampMs = clockMs(),
                    action = action,
                    channel = channel,
                    targetSummary = targetSummary,
                    targetPackage = targetPackage,
                    allowed = allowed,
                    resultSummary = resultSummary,
                ),
            )
            _auditLogsFlow.value = store.loadAuditLogs()
            updateStatusFlowsLocked()
        }
    }

    private fun buildCapabilities(): DeviceCapabilityStatus {
        val shizuku = runCatching { executor.probeShizukuStatus() }.getOrElse {
            ShizukuStatus(available = false, authorized = false, summary = "Shizuku probe failed")
        }
        return DeviceCapabilityStatus(
            accessibilityServiceEnabled = runCatching { executor.isAccessibilityConnected() }.getOrDefault(false),
            shizukuAvailable = shizuku.available,
            shizukuPermissionGranted = shizuku.authorized,
        )
    }

    private fun buildControlStatusLocked(): DeviceControlStatus {
        val caps = buildCapabilities()
        return DeviceControlStatus(
            masterEnabled = _policyFlow.value.masterEnabled,
            accessibilityConnected = caps.accessibilityServiceEnabled,
            shizukuAvailable = caps.shizukuAvailable,
            shizukuAuthorized = caps.shizukuPermissionGranted,
            mcpServerRunning = httpServer.isRunning,
            mcpEndpointUrl = httpServer.endpointUrl,
            emergencyStopped = emergencyStopped,
            recentAuditCount = _auditLogsFlow.value.size,
            registeredInAgyCli = registeredInAgyCliState,
            registeredToolCount = tools.size,
        )
    }

    private fun updateStatusFlowsLocked() {
        val caps = buildCapabilities()
        _capabilities.value = caps
        _statusFlow.value = DeviceControlStatus(
            masterEnabled = _policyFlow.value.masterEnabled,
            accessibilityConnected = caps.accessibilityServiceEnabled,
            shizukuAvailable = caps.shizukuAvailable,
            shizukuAuthorized = caps.shizukuPermissionGranted,
            mcpServerRunning = httpServer.isRunning,
            mcpEndpointUrl = httpServer.endpointUrl,
            emergencyStopped = emergencyStopped,
            recentAuditCount = _auditLogsFlow.value.size,
            registeredInAgyCli = registeredInAgyCliState,
            registeredToolCount = tools.size,
        )
    }

    private fun buildSafeTargetSummary(
        request: DeviceActionRequest,
        resolvedPackage: String,
        effectiveIsPassword: Boolean,
    ): String = when (request.action) {
        DeviceActionKind.GET_CONTEXT -> "device_context"
        DeviceActionKind.GET_UI_TREE ->
            if (resolvedPackage.isNotEmpty()) "ui_tree($resolvedPackage)" else "ui_tree"
        DeviceActionKind.TAP -> "tap(${request.x},${request.y})"
        DeviceActionKind.TAP_TEXT -> "tap_text(q=${request.queryText.orEmpty()},id=${request.viewId.orEmpty()})"
        DeviceActionKind.LONG_PRESS -> "long_press(${request.x},${request.y},${request.durationMs}ms)"
        DeviceActionKind.DOUBLE_TAP -> "double_tap(${request.x},${request.y})"
        DeviceActionKind.SWIPE -> "swipe(${request.x},${request.y}->${request.endX},${request.endY},${request.durationMs}ms)"
        DeviceActionKind.SCROLL_FIND -> "scroll_find(${request.direction},max=${request.maxScrolls},q=${request.queryText.orEmpty()})"
        DeviceActionKind.WAIT_FOR -> "wait_for(${request.timeoutMs}ms,q=${request.queryText.orEmpty()})"
        DeviceActionKind.INPUT_TEXT -> "input_text(len=${request.text?.length ?: 0},pwd=$effectiveIsPassword)"
        DeviceActionKind.GLOBAL_ACTION -> "global_action(${request.globalActionName?.trim()?.uppercase().orEmpty()})"
        DeviceActionKind.CLIPBOARD_READ -> "clipboard_read"
        DeviceActionKind.CLIPBOARD_WRITE -> "clipboard_write(len=${request.text?.length ?: 0})"
        DeviceActionKind.LIST_APPS -> "list_apps(q=${request.queryText.orEmpty()})"
        DeviceActionKind.LAUNCH_APP -> "launch_app(${resolvedPackage.ifEmpty { request.queryText.orEmpty() }})"
        DeviceActionKind.SCREENSHOT -> "screenshot"
    }

    private fun stringArg(args: JsonObject, vararg keys: String): String? {
        for (key in keys) {
            val value = args[key]?.jsonPrimitive?.contentOrNull
            if (!value.isNullOrBlank()) return value
        }
        return null
    }

    private fun parseChannel(raw: String?): DeviceControlChannel? {
        if (raw.isNullOrBlank()) return DeviceControlChannel.ACCESSIBILITY
        return runCatching { DeviceControlChannel.valueOf(raw.trim().uppercase()) }.getOrNull()
    }

    private fun parseArgumentsObject(rawJson: String): JsonObject? {
        if (rawJson.isBlank()) return buildJsonObject {}
        return runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
    }

    // ---- S2 Device Tool Handlers ----

    private fun handleListNotificationsTool(
        args: JsonObject,
        targetPackage: String,
    ): RichMcpToolCallResult {
        val pkgFilter = (stringArg(args, "packageName") ?: targetPackage).trim()
        val rawMaxCount = args["maxCount"]?.jsonPrimitive?.intOrNull
            ?: DeviceNotificationBridge.DEFAULT_MAX_NOTIFICATIONS
        val summary = "s2:$TOOL_DEVICE_LIST_NOTIFICATIONS(max=$rawMaxCount)"

        val gateResult = evaluateS2Gate(
            category = DeviceCapabilityCategory.NOTIFICATIONS,
            auditAction = DeviceActionKind.GET_CONTEXT,
            guardAction = DeviceActionKind.GET_CONTEXT,
            channel = DeviceControlChannel.ACCESSIBILITY,
            targetPackage = pkgFilter,
            targetSummary = summary,
        )
        if (gateResult.deniedResult != null) {
            return gateResult.deniedResult
        }
        val policy = gateResult.policy

        if (rawMaxCount !in 1..DeviceNotificationBridge.MAX_NOTIFICATIONS_LIMIT) {
            val err = "maxCount must be between 1 and ${DeviceNotificationBridge.MAX_NOTIFICATIONS_LIMIT}."
            recordAuditEntry(
                action = DeviceActionKind.GET_CONTEXT,
                channel = DeviceControlChannel.ACCESSIBILITY,
                targetSummary = summary,
                targetPackage = pkgFilter,
                allowed = false,
                resultSummary = "Denied: $err",
            )
            return RichMcpToolCallResult(success = false, errorMessage = err)
        }

        if (pkgFilter.isNotEmpty() && safetyGuard.isPackageBlocked(pkgFilter, policy.blockedPackages)) {
            val err = "Target package '$pkgFilter' is blocked by DeviceSafetyPolicy."
            recordAuditEntry(
                action = DeviceActionKind.GET_CONTEXT,
                channel = DeviceControlChannel.ACCESSIBILITY,
                targetSummary = summary,
                targetPackage = pkgFilter,
                allowed = false,
                resultSummary = "Denied: $err",
            )
            return RichMcpToolCallResult(success = false, errorMessage = err)
        }

        val listResult = executor.listNotifications(
            maxCount = rawMaxCount,
            blockedPackages = policy.blockedPackages,
            packageFilter = pkgFilter.ifEmpty { null },
        )

        return listResult.fold(
            onSuccess = { records ->
                val filtered = records.filterNot { rec ->
                    rec.packageName.isNotBlank() &&
                        safetyGuard.isPackageBlocked(rec.packageName, policy.blockedPackages)
                }.let { nonBlocked ->
                    if (pkgFilter.isEmpty()) nonBlocked else nonBlocked.filter {
                        it.packageName.equals(pkgFilter, ignoreCase = true)
                    }
                }.take(rawMaxCount)

                val notifArray = buildJsonArray {
                    for (rec in filtered) {
                        add(
                            buildJsonObject {
                                put("key", rec.key)
                                put("packageName", rec.packageName)
                                put("appLabel", rec.appLabel)
                                put("title", rec.title)
                                put("text", rec.text)
                                put("postedAtMs", rec.postedAtMs)
                                put("canReply", rec.canReply)
                            },
                        )
                    }
                }
                val payloadText = buildJsonObject {
                    put("status", "ok")
                    put("listenerConnected", executor.isNotificationListenerConnected())
                    put("count", filtered.size)
                    put("notifications", notifArray)
                }.toString()

                recordAuditEntry(
                    action = DeviceActionKind.GET_CONTEXT,
                    channel = DeviceControlChannel.ACCESSIBILITY,
                    targetSummary = summary,
                    targetPackage = pkgFilter,
                    allowed = true,
                    resultSummary = "OK: Listed ${filtered.size} notification(s).",
                )
                RichMcpToolCallResult(
                    success = true,
                    contentBlocks = listOf(McpContentBlock.Text(payloadText)),
                    primaryTextJson = payloadText,
                )
            },
            onFailure = { err ->
                val msg = err.message ?: err.javaClass.simpleName
                recordAuditEntry(
                    action = DeviceActionKind.GET_CONTEXT,
                    channel = DeviceControlChannel.ACCESSIBILITY,
                    targetSummary = summary,
                    targetPackage = pkgFilter,
                    allowed = true,
                    resultSummary = "Error: $msg",
                )
                RichMcpToolCallResult(success = false, errorMessage = msg)
            },
        )
    }

    private fun handleReplyNotificationTool(
        args: JsonObject,
        targetPackage: String,
    ): RichMcpToolCallResult {
        val key = stringArg(args, "key", "notificationKey")?.trim().orEmpty()
        val replyText = stringArg(args, "replyText", "text")?.trim().orEmpty()
        val explicitPkg = targetPackage.trim()
        val summary = "s2:$TOOL_DEVICE_REPLY_NOTIFICATION(key=${key.take(40)},len=${replyText.length})"

        val gateResult = evaluateS2Gate(
            category = DeviceCapabilityCategory.NOTIFICATIONS,
            auditAction = DeviceActionKind.INPUT_TEXT,
            guardAction = DeviceActionKind.CLIPBOARD_WRITE,
            channel = DeviceControlChannel.ACCESSIBILITY,
            targetPackage = explicitPkg,
            targetSummary = summary,
            guardText = replyText.ifEmpty { null },
        )
        if (gateResult.deniedResult != null) {
            return gateResult.deniedResult
        }
        val policy = gateResult.policy

        if (key.isEmpty()) {
            val err = "device_reply_notification requires non-empty 'key'."
            recordAuditEntry(
                action = DeviceActionKind.INPUT_TEXT,
                channel = DeviceControlChannel.ACCESSIBILITY,
                targetSummary = summary,
                targetPackage = explicitPkg,
                allowed = false,
                resultSummary = "Denied: $err",
            )
            return RichMcpToolCallResult(success = false, errorMessage = err)
        }
        if (replyText.isEmpty() || replyText.length > DeviceNotificationBridge.MAX_REPLY_TEXT_LENGTH) {
            val err = "device_reply_notification requires non-empty 'replyText' (<= ${DeviceNotificationBridge.MAX_REPLY_TEXT_LENGTH} chars)."
            recordAuditEntry(
                action = DeviceActionKind.INPUT_TEXT,
                channel = DeviceControlChannel.ACCESSIBILITY,
                targetSummary = summary,
                targetPackage = explicitPkg,
                allowed = false,
                resultSummary = "Denied: $err",
            )
            return RichMcpToolCallResult(success = false, errorMessage = err)
        }

        val replyResult = executor.replyToNotification(
            key = key,
            replyText = replyText,
            blockedPackages = policy.blockedPackages,
        )

        return replyResult.fold(
            onSuccess = { msg ->
                val outJson = buildJsonObject {
                    put("status", "ok")
                    put("key", key)
                    put("length", replyText.length)
                    put("message", msg)
                }.toString()
                recordAuditEntry(
                    action = DeviceActionKind.INPUT_TEXT,
                    channel = DeviceControlChannel.ACCESSIBILITY,
                    targetSummary = summary,
                    targetPackage = explicitPkg,
                    allowed = true,
                    resultSummary = "OK: Replied to notification (${replyText.length} chars).",
                )
                RichMcpToolCallResult(
                    success = true,
                    contentBlocks = listOf(McpContentBlock.Text(outJson)),
                    primaryTextJson = outJson,
                )
            },
            onFailure = { err ->
                val msg = err.message ?: err.javaClass.simpleName
                recordAuditEntry(
                    action = DeviceActionKind.INPUT_TEXT,
                    channel = DeviceControlChannel.ACCESSIBILITY,
                    targetSummary = summary,
                    targetPackage = explicitPkg,
                    allowed = true,
                    resultSummary = "Error: $msg",
                )
                RichMcpToolCallResult(success = false, errorMessage = msg)
            },
        )
    }

    private fun handleSystemControlTool(
        args: JsonObject,
        targetPackage: String,
    ): RichMcpToolCallResult {
        val rawAction = stringArg(args, "action")?.trim()?.lowercase().orEmpty()
        val explicitPkg = targetPackage.trim()
        val isReadOnly = rawAction in READ_ONLY_SYSTEM_ACTIONS
        val auditAction = if (isReadOnly) DeviceActionKind.GET_CONTEXT else DeviceActionKind.GLOBAL_ACTION
        val guardAction = if (isReadOnly) DeviceActionKind.GET_CONTEXT else DeviceActionKind.GLOBAL_ACTION
        val urlArg = stringArg(args, "url", "deeplink")
        val schemeSuffix = if (rawAction == "open_url_or_deeplink" && !urlArg.isNullOrBlank()) {
            ":${urlArg.substringBefore(':').lowercase()}"
        } else {
            ""
        }
        val summary = "s2:$TOOL_DEVICE_SYSTEM_CONTROL($rawAction$schemeSuffix)"

        val gateResult = evaluateS2Gate(
            category = DeviceCapabilityCategory.SYSTEM_CONTROL,
            auditAction = auditAction,
            guardAction = guardAction,
            channel = DeviceControlChannel.ACCESSIBILITY,
            targetPackage = explicitPkg,
            targetSummary = summary,
            guardGlobalActionName = if (isReadOnly) null else "HOME",
        )
        if (gateResult.deniedResult != null) {
            return gateResult.deniedResult
        }

        val validationError = validateSystemControlArgs(rawAction, args)
        if (validationError != null) {
            recordAuditEntry(
                action = auditAction,
                channel = DeviceControlChannel.ACCESSIBILITY,
                targetSummary = summary,
                targetPackage = explicitPkg,
                allowed = false,
                resultSummary = "Denied: $validationError",
            )
            return RichMcpToolCallResult(success = false, errorMessage = validationError)
        }

        val execResult = executor.executeSystemControl(rawAction, args)
        return execResult.fold(
            onSuccess = { jsonText ->
                val outText = jsonText.takeIf { it.isNotBlank() } ?: buildJsonObject {
                    put("status", "ok")
                    put("action", rawAction)
                }.toString()
                recordAuditEntry(
                    action = auditAction,
                    channel = DeviceControlChannel.ACCESSIBILITY,
                    targetSummary = summary,
                    targetPackage = explicitPkg,
                    allowed = true,
                    resultSummary = "OK: System control '$rawAction' completed.",
                )
                RichMcpToolCallResult(
                    success = true,
                    contentBlocks = listOf(McpContentBlock.Text(outText)),
                    primaryTextJson = outText,
                )
            },
            onFailure = { err ->
                val msg = err.message ?: err.javaClass.simpleName
                recordAuditEntry(
                    action = auditAction,
                    channel = DeviceControlChannel.ACCESSIBILITY,
                    targetSummary = summary,
                    targetPackage = explicitPkg,
                    allowed = true,
                    resultSummary = "Error: $msg",
                )
                RichMcpToolCallResult(success = false, errorMessage = msg)
            },
        )
    }

    private fun handleShizukuExecTool(
        args: JsonObject,
        targetPackage: String,
    ): RichMcpToolCallResult {
        val rawCommand = stringArg(args, "command").orEmpty()
        val timeoutMs = args["timeoutMs"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
            ?: ShizukuDeviceBridge.DEFAULT_EXEC_TIMEOUT_MS
        val resolvedPkg = targetPackage.trim().ifEmpty {
            runCatching { executor.currentForegroundPackage().trim() }.getOrDefault("")
        }
        val previewCmd = rawCommand.trim().split(' ').take(2).joinToString(" ").take(80)
        val summary = "s2:$TOOL_DEVICE_SHIZUKU_EXEC($previewCmd)"

        val gateResult = evaluateS2Gate(
            category = DeviceCapabilityCategory.SHIZUKU_SHELL,
            auditAction = DeviceActionKind.GET_UI_TREE,
            guardAction = DeviceActionKind.GET_UI_TREE,
            channel = DeviceControlChannel.SHIZUKU,
            targetPackage = resolvedPkg,
            targetSummary = summary,
        )
        if (gateResult.deniedResult != null) {
            return gateResult.deniedResult
        }

        if (timeoutMs !in ShizukuDeviceBridge.MIN_EXEC_TIMEOUT_MS..ShizukuDeviceBridge.MAX_EXEC_TIMEOUT_MS) {
            val err = "timeoutMs must be between ${ShizukuDeviceBridge.MIN_EXEC_TIMEOUT_MS} and ${ShizukuDeviceBridge.MAX_EXEC_TIMEOUT_MS}."
            recordAuditEntry(
                action = DeviceActionKind.GET_UI_TREE,
                channel = DeviceControlChannel.SHIZUKU,
                targetSummary = summary,
                targetPackage = resolvedPkg,
                allowed = false,
                resultSummary = "Denied: $err",
            )
            return RichMcpToolCallResult(success = false, errorMessage = err)
        }

        // Defense-in-depth validation inside MCP server before delegating to executor
        val validatedTokens = ShizukuDeviceBridge.validateAndTokenizeCommand(rawCommand).getOrElse { err ->
            val msg = err.message ?: "Shizuku command rejected."
            recordAuditEntry(
                action = DeviceActionKind.GET_UI_TREE,
                channel = DeviceControlChannel.SHIZUKU,
                targetSummary = summary,
                targetPackage = resolvedPkg,
                allowed = false,
                resultSummary = "Denied: $msg",
            )
            return RichMcpToolCallResult(success = false, errorMessage = msg)
        }

        val execResult = executor.execShizukuCommand(rawCommand, timeoutMs)
        return execResult.fold(
            onSuccess = { res ->
                val cmdArray = JsonArray(res.command.ifEmpty { validatedTokens }.map { kotlinx.serialization.json.JsonPrimitive(it) })
                val outJson = buildJsonObject {
                    put("status", "ok")
                    put("command", cmdArray)
                    put("exitCode", res.exitCode)
                    put("stdout", res.stdout)
                    put("stderr", res.stderr)
                    put("truncated", res.truncated)
                }.toString()
                recordAuditEntry(
                    action = DeviceActionKind.GET_UI_TREE,
                    channel = DeviceControlChannel.SHIZUKU,
                    targetSummary = summary,
                    targetPackage = resolvedPkg,
                    allowed = true,
                    resultSummary = "OK: Shizuku exitCode=${res.exitCode}, stdoutLen=${res.stdout.length}.",
                )
                RichMcpToolCallResult(
                    success = true,
                    contentBlocks = listOf(McpContentBlock.Text(outJson)),
                    primaryTextJson = outJson,
                )
            },
            onFailure = { err ->
                val msg = err.message ?: err.javaClass.simpleName
                recordAuditEntry(
                    action = DeviceActionKind.GET_UI_TREE,
                    channel = DeviceControlChannel.SHIZUKU,
                    targetSummary = summary,
                    targetPackage = resolvedPkg,
                    allowed = true,
                    resultSummary = "Error: $msg",
                )
                RichMcpToolCallResult(success = false, errorMessage = msg)
            },
        )
    }

    private fun handleShizukuScreencapTool(
        targetPackage: String,
        targetSummary: String,
    ): RichMcpToolCallResult {
        val resolvedPkg = targetPackage.trim().ifEmpty {
            runCatching { executor.currentForegroundPackage().trim() }.getOrDefault("")
        }
        val summary = targetSummary.trim().ifEmpty { "s2:$TOOL_DEVICE_SHIZUKU_SCREENCAP" }

        val gateResult = evaluateS2Gate(
            category = DeviceCapabilityCategory.SHIZUKU_SHELL,
            auditAction = DeviceActionKind.SCREENSHOT,
            guardAction = DeviceActionKind.SCREENSHOT,
            channel = DeviceControlChannel.SHIZUKU,
            targetPackage = resolvedPkg,
            targetSummary = summary,
        )
        if (gateResult.deniedResult != null) {
            return gateResult.deniedResult
        }

        return executor.screencapViaShizuku().fold(
            onSuccess = { payload ->
                val metaJson = buildJsonObject {
                    put("status", "ok")
                    put("channel", "SHIZUKU")
                    put("mimeType", "image/jpeg")
                    put("path", payload.filePath)
                    put("filePath", payload.filePath)
                    put("width", payload.width)
                    put("height", payload.height)
                    put("sizeBytes", payload.sizeBytes)
                }.toString()
                val fullJson = buildJsonObject {
                    put("status", "ok")
                    put("channel", "SHIZUKU")
                    put("mimeType", "image/jpeg")
                    put("path", payload.filePath)
                    put("filePath", payload.filePath)
                    put("width", payload.width)
                    put("height", payload.height)
                    put("sizeBytes", payload.sizeBytes)
                    put("base64", payload.base64Jpeg)
                }.toString()
                recordAuditEntry(
                    action = DeviceActionKind.SCREENSHOT,
                    channel = DeviceControlChannel.SHIZUKU,
                    targetSummary = summary,
                    targetPackage = resolvedPkg,
                    allowed = true,
                    resultSummary = "OK: Captured Shizuku screenshot (${payload.width}x${payload.height}, ${payload.sizeBytes} bytes).",
                )
                RichMcpToolCallResult(
                    success = true,
                    contentBlocks = listOf(
                        McpContentBlock.Image(
                            base64Data = payload.base64Jpeg,
                            mimeType = "image/jpeg",
                        ),
                        McpContentBlock.Text(metaJson),
                    ),
                    primaryTextJson = fullJson,
                )
            },
            onFailure = { err ->
                val msg = err.message ?: err.javaClass.simpleName
                recordAuditEntry(
                    action = DeviceActionKind.SCREENSHOT,
                    channel = DeviceControlChannel.SHIZUKU,
                    targetSummary = summary,
                    targetPackage = resolvedPkg,
                    allowed = true,
                    resultSummary = "Error: $msg",
                )
                RichMcpToolCallResult(success = false, errorMessage = msg)
            },
        )
    }

    private data class S2GateOutcome(
        val policy: DeviceSafetyPolicy,
        val deniedResult: RichMcpToolCallResult? = null,
    )

    private fun evaluateS2Gate(
        category: DeviceCapabilityCategory,
        auditAction: DeviceActionKind,
        guardAction: DeviceActionKind,
        channel: DeviceControlChannel,
        targetPackage: String,
        targetSummary: String,
        guardText: String? = null,
        guardGlobalActionName: String? = null,
    ): S2GateOutcome {
        val currentPolicy: DeviceSafetyPolicy
        val currentToggles: DeviceCapabilityToggles
        val isEmergency: Boolean
        synchronized(stateLock) {
            currentPolicy = _policyFlow.value
            currentToggles = _capabilityTogglesFlow.value
            isEmergency = emergencyStopped
        }

        if (isEmergency) {
            val reason = "Emergency stop is active; all device control actions are blocked."
            recordAuditEntry(
                action = auditAction,
                channel = channel,
                targetSummary = targetSummary,
                targetPackage = targetPackage,
                allowed = false,
                resultSummary = "Denied: $reason",
            )
            return S2GateOutcome(
                policy = currentPolicy,
                deniedResult = RichMcpToolCallResult(success = false, errorMessage = reason),
            )
        }

        if (!currentPolicy.masterEnabled) {
            val reason = "Device control master switch is disabled."
            recordAuditEntry(
                action = auditAction,
                channel = channel,
                targetSummary = targetSummary,
                targetPackage = targetPackage,
                allowed = false,
                resultSummary = "Denied: $reason",
            )
            return S2GateOutcome(
                policy = currentPolicy,
                deniedResult = RichMcpToolCallResult(success = false, errorMessage = reason),
            )
        }

        if (!currentToggles.isEnabled(category)) {
            val reason = capabilityDisabledMessage(category)
            recordAuditEntry(
                action = auditAction,
                channel = channel,
                targetSummary = targetSummary,
                targetPackage = targetPackage,
                allowed = false,
                resultSummary = "Denied: $reason",
            )
            return S2GateOutcome(
                policy = currentPolicy,
                deniedResult = RichMcpToolCallResult(success = false, errorMessage = reason),
            )
        }

        val guardRequest = DeviceActionRequest(
            action = guardAction,
            channel = channel,
            targetPackage = targetPackage,
            targetSummary = targetSummary,
            text = guardText,
            globalActionName = guardGlobalActionName,
        )
        val decision = safetyGuard.evaluate(
            request = guardRequest,
            policy = currentPolicy,
            emergencyStopped = false,
        )
        if (!decision.allowed) {
            recordAuditEntry(
                action = auditAction,
                channel = channel,
                targetSummary = targetSummary,
                targetPackage = targetPackage,
                allowed = false,
                resultSummary = "Denied: ${decision.reason}",
            )
            return S2GateOutcome(
                policy = currentPolicy,
                deniedResult = RichMcpToolCallResult(success = false, errorMessage = decision.reason),
            )
        }

        return S2GateOutcome(policy = currentPolicy, deniedResult = null)
    }

    private fun validateSystemControlArgs(action: String, args: JsonObject): String? {
        if (action !in ALLOWED_SYSTEM_CONTROL_ACTIONS) {
            return "Unsupported system control action '$action'; allowed: $ALLOWED_SYSTEM_CONTROL_ACTIONS."
        }
        return when (action) {
            "volume_get" -> {
                val stream = stringArg(args, "stream")
                SystemControlSecurity.normalizeVolumeStream(stream).exceptionOrNull()?.message
            }
            "volume_set" -> {
                val streamErr = SystemControlSecurity.normalizeVolumeStream(stringArg(args, "stream"))
                    .exceptionOrNull()?.message
                if (streamErr != null) return streamErr
                val percent = args["percent"]?.jsonPrimitive?.intOrNull
                    ?: args["level"]?.jsonPrimitive?.intOrNull
                    ?: return "volume_set requires integer 'percent' (0..100)."
                if (percent !in 0..100) "Volume percent must be in 0..100 (got $percent)." else null
            }
            "flashlight_set" -> {
                if (args["enabled"]?.jsonPrimitive?.booleanOrNull == null) {
                    "flashlight_set requires boolean 'enabled'."
                } else {
                    null
                }
            }
            "alarm_set" -> {
                val seconds = args["seconds"]?.jsonPrimitive?.intOrNull
                val hour = args["hour"]?.jsonPrimitive?.intOrNull
                val minute = args["minute"]?.jsonPrimitive?.intOrNull
                if (seconds != null && hour == null && minute == null) {
                    if (seconds !in 1..86_400) "Timer seconds must be in 1..86400 (got $seconds)." else null
                } else {
                    when {
                        hour == null || minute == null -> "alarm_set requires ('hour' and 'minute') or 'seconds'."
                        hour !in 0..23 -> "Alarm hour must be in 0..23 (got $hour)."
                        minute !in 0..59 -> "Alarm minute must be in 0..59 (got $minute)."
                        else -> null
                    }
                }
            }
            "open_url_or_deeplink" -> {
                val url = stringArg(args, "url", "deeplink")
                    ?: return "open_url_or_deeplink requires non-empty 'url'."
                SystemControlSecurity.validateSafeUrlOrDeeplink(url).exceptionOrNull()?.message
            }
            else -> null
        }
    }

    private fun categoryForAction(action: DeviceActionKind): DeviceCapabilityCategory = when (action) {
        DeviceActionKind.CLIPBOARD_READ,
        DeviceActionKind.CLIPBOARD_WRITE,
        DeviceActionKind.LIST_APPS,
        DeviceActionKind.LAUNCH_APP,
        -> DeviceCapabilityCategory.APPS_AND_CLIPBOARD

        DeviceActionKind.GET_CONTEXT,
        DeviceActionKind.SCREENSHOT,
        DeviceActionKind.GET_UI_TREE,
        DeviceActionKind.TAP,
        DeviceActionKind.TAP_TEXT,
        DeviceActionKind.LONG_PRESS,
        DeviceActionKind.DOUBLE_TAP,
        DeviceActionKind.SWIPE,
        DeviceActionKind.SCROLL_FIND,
        DeviceActionKind.WAIT_FOR,
        DeviceActionKind.INPUT_TEXT,
        DeviceActionKind.GLOBAL_ACTION,
        -> DeviceCapabilityCategory.SCREEN_CONTROL
    }

    private fun capabilityDisabledMessage(category: DeviceCapabilityCategory): String =
        "Capability '${category.name}' is disabled; authorize it in DeviceCapabilityToggles."

    private fun loadInitialCapabilityToggles(): DeviceCapabilityToggles {
        val file = capabilityTogglesFile
        if (file.exists() && file.isFile) {
            val loaded = runCatching {
                val raw = file.readText(StandardCharsets.UTF_8)
                if (raw.isBlank()) null else json.decodeFromString<DeviceCapabilityToggles>(raw)
            }.getOrNull()
            if (loaded != null) {
                hasExplicitCapabilityToggles = true
                return loaded
            }
        }
        hasExplicitCapabilityToggles = false
        return if (_policyFlow.value.masterEnabled) {
            DeviceCapabilityToggles(
                screenControlEnabled = true,
                appsAndClipboardEnabled = true,
            )
        } else {
            DeviceCapabilityToggles()
        }
    }

    private fun saveCapabilityTogglesLocked(toggles: DeviceCapabilityToggles) {
        val target = capabilityTogglesFile
        val parent = target.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val payload = json.encodeToString(toggles)
        val tmpFile = File(parent ?: File("."), "${target.name}.tmp")
        try {
            tmpFile.writeText(payload, StandardCharsets.UTF_8)
            val moved = runCatching {
                Files.move(
                    tmpFile.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
                true
            }.getOrElse {
                runCatching {
                    Files.move(
                        tmpFile.toPath(),
                        target.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                    true
                }.getOrDefault(false)
            }
            if (!moved && !tmpFile.renameTo(target)) {
                target.writeText(payload, StandardCharsets.UTF_8)
            }
        } finally {
            if (tmpFile.exists()) {
                runCatching { tmpFile.delete() }
            }
        }
    }

    companion object {
        const val SERVER_NAME: String = "android-device-mcp"
        const val SERVER_VERSION: String = "1.2.0"
        const val DEFAULT_RPC_PATH: String = "/mcp"
        const val CAPABILITY_TOGGLES_FILE_NAME: String = "agy-device-capability-toggles.json"

        const val TOOL_DEVICE_CONTEXT: String = "device_context"
        const val TOOL_DEVICE_SCREENSHOT: String = "device_screenshot"
        const val TOOL_DEVICE_GET_UI_TREE: String = "device_get_ui_tree"
        const val TOOL_DEVICE_TAP: String = "device_tap"
        const val TOOL_DEVICE_TAP_TEXT: String = "device_tap_text"
        const val TOOL_DEVICE_LONG_PRESS: String = "device_long_press"
        const val TOOL_DEVICE_DOUBLE_TAP: String = "device_double_tap"
        const val TOOL_DEVICE_SWIPE: String = "device_swipe"
        const val TOOL_DEVICE_SCROLL_FIND: String = "device_scroll_find"
        const val TOOL_DEVICE_WAIT_FOR: String = "device_wait_for"
        const val TOOL_DEVICE_INPUT_TEXT: String = "device_input_text"
        const val TOOL_DEVICE_GLOBAL_ACTION: String = "device_global_action"
        const val TOOL_DEVICE_CLIPBOARD: String = "device_clipboard"
        const val TOOL_DEVICE_LIST_APPS: String = "device_list_apps"
        const val TOOL_DEVICE_LAUNCH_APP: String = "device_launch_app"

        const val TOOL_DEVICE_LIST_NOTIFICATIONS: String = "device_list_notifications"
        const val TOOL_DEVICE_REPLY_NOTIFICATION: String = "device_reply_notification"
        const val TOOL_DEVICE_SYSTEM_CONTROL: String = "device_system_control"
        const val TOOL_DEVICE_SHIZUKU_EXEC: String = "device_shizuku_exec"
        const val TOOL_DEVICE_SHIZUKU_SCREENCAP: String = "device_shizuku_screencap"

        val ALLOWED_SYSTEM_CONTROL_ACTIONS: Set<String> = setOf(
            "volume_get",
            "volume_set",
            "brightness_get",
            "flashlight_set",
            "connectivity_status",
            "alarm_set",
            "open_url_or_deeplink",
        )

        private val READ_ONLY_SYSTEM_ACTIONS: Set<String> = setOf(
            "volume_get",
            "brightness_get",
            "connectivity_status",
        )
    }
}

/**
 * Self-contained loopback-only (`127.0.0.1`) Streamable HTTP JSON-RPC 2.0 MCP server with a
 * [SecureRandom]-generated 64-character lowercase hex Bearer token.
 *
 * Supports:
 * - `Transfer-Encoding: chunked` and `Content-Length` HTTP POST request bodies.
 * - `Mcp-Session-Id` allocation on `initialize` and echoing on subsequent requests.
 * - `DELETE /mcp` returning `204 No Content`.
 * - `202 Accepted` for all MCP notification requests without an id.
 */
internal class DeviceLoopbackMcpHttpServer(
    private val serverName: String,
    private val serverVersion: String,
    private val rpcPath: String,
    private val toolsProvider: () -> List<McpToolDescriptor>,
    private val toolInvoker: (toolName: String, args: JsonObject) -> RichMcpToolCallResult,
    private val maxRequestBodyBytes: Int = DEFAULT_MAX_REQUEST_BODY_BYTES,
    private val socketTimeoutMs: Int = DEFAULT_SOCKET_TIMEOUT_MS,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    private val secureRandom = SecureRandom()
    private val running = AtomicBoolean(false)
    private val lock = Any()
    private val activeSessionIds = ConcurrentHashMap.newKeySet<String>()

    private var serverSocket: ServerSocket? = null
    private var acceptExecutor: ExecutorService? = null
    private var workerExecutor: ExecutorService? = null
    private var activeEndpointUrl: String? = null
    private var activeBearerToken: String? = null

    val isRunning: Boolean
        get() = running.get()

    val endpointUrl: String?
        get() = synchronized(lock) { activeEndpointUrl }

    val currentBearerToken: String?
        get() = synchronized(lock) { activeBearerToken }

    fun start(): String = synchronized(lock) {
        activeEndpointUrl?.let { if (running.get()) return it }

        val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        val socket = ServerSocket(0, 16, loopback)
        val token = generate64HexToken()
        val url = "http://$LOOPBACK_HOST:${socket.localPort}$rpcPath"

        val acceptPool = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "device-mcp-accept-${socket.localPort}").apply { isDaemon = true }
        }
        val workerPool = Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "device-mcp-worker-${socket.localPort}").apply { isDaemon = true }
        }

        activeSessionIds.clear()
        serverSocket = socket
        acceptExecutor = acceptPool
        workerExecutor = workerPool
        activeEndpointUrl = url
        activeBearerToken = token
        running.set(true)

        acceptPool.execute { acceptLoop(socket, token, workerPool) }
        url
    }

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
            activeEndpointUrl = null
            activeBearerToken = null
            activeSessionIds.clear()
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

                val incomingSessionId = headers["mcp-session-id"]?.trim()?.takeIf { it.isNotEmpty() }

                if (method == "DELETE") {
                    if (incomingSessionId != null) {
                        activeSessionIds.remove(incomingSessionId)
                    }
                    writeHttpNoContent(socket, incomingSessionId)
                    return
                }

                if (method != "POST") {
                    writeHttpResponse(
                        socket = socket,
                        statusCode = 405,
                        reason = "Method Not Allowed",
                        body = """{"error":"Only POST and DELETE are allowed on $rpcPath"}""",
                        extraHeaders = mapOf("Allow" to "POST, DELETE"),
                    )
                    return
                }

                if (headers["expect"]?.equals("100-continue", ignoreCase = true) == true) {
                    val out = socket.getOutputStream()
                    out.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
                    out.flush()
                }

                val transferEncoding = headers["transfer-encoding"].orEmpty()
                val isChunked = transferEncoding
                    .split(',')
                    .any { it.trim().equals("chunked", ignoreCase = true) }

                val bodyBytes = if (isChunked) {
                    try {
                        readChunkedBody(input, maxRequestBodyBytes)
                    } catch (tooLarge: PayloadTooLargeException) {
                        writeHttpResponse(
                            socket = socket,
                            statusCode = 413,
                            reason = "Payload Too Large",
                            body = """{"error":"${tooLarge.message}"}""",
                        )
                        return
                    } catch (malformed: MalformedChunkedBodyException) {
                        writeHttpResponse(
                            socket = socket,
                            statusCode = 400,
                            reason = "Bad Request",
                            body = """{"error":"${malformed.message}"}""",
                        )
                        return
                    }
                } else {
                    val contentLength = headers["content-length"]?.toIntOrNull()
                    if (contentLength == null || contentLength < 0) {
                        writeHttpResponse(
                            socket = socket,
                            statusCode = 411,
                            reason = "Length Required",
                            body = """{"error":"Valid Content-Length or Transfer-Encoding: chunked header is required"}""",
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
                    readExactBytes(input, contentLength)
                }

                val bodyText = String(bodyBytes, StandardCharsets.UTF_8)
                val rpcOutcome = handleJsonRpcPayloadInternal(bodyText, incomingSessionId)
                val responseHeaders = if (rpcOutcome.sessionId != null) {
                    mapOf("Mcp-Session-Id" to rpcOutcome.sessionId)
                } else {
                    emptyMap()
                }

                if (rpcOutcome.responseBody == null) {
                    writeHttpResponse(
                        socket = socket,
                        statusCode = 202,
                        reason = "Accepted",
                        body = "",
                        extraHeaders = responseHeaders,
                    )
                } else {
                    writeHttpResponse(
                        socket = socket,
                        statusCode = 200,
                        reason = "OK",
                        body = rpcOutcome.responseBody,
                        extraHeaders = responseHeaders,
                    )
                }
            }
        }
    }

    private data class RpcDispatchOutcome(
        val responseBody: String?,
        val sessionId: String?,
    )

    internal fun handleJsonRpcPayload(rawBody: String): String? =
        handleJsonRpcPayloadInternal(rawBody, incomingSessionId = null).responseBody

    private fun handleJsonRpcPayloadInternal(
        rawBody: String,
        incomingSessionId: String?,
    ): RpcDispatchOutcome {
        val root = runCatching {
            json.parseToJsonElement(rawBody).jsonObject
        }.getOrElse {
            return RpcDispatchOutcome(
                responseBody = encodeJsonRpcError(id = JsonNull, code = -32700, message = "Parse error"),
                sessionId = incomingSessionId,
            )
        }

        val jsonrpcVersion = root["jsonrpc"]?.jsonPrimitive?.contentOrNull
        val method = root["method"]?.jsonPrimitive?.contentOrNull
        val id: JsonElement? = root["id"]

        if (jsonrpcVersion != "2.0" || method.isNullOrBlank()) {
            return RpcDispatchOutcome(
                responseBody = encodeJsonRpcError(
                    id = id ?: JsonNull,
                    code = -32600,
                    message = "Invalid JSON-RPC 2.0 request",
                ),
                sessionId = incomingSessionId,
            )
        }

        val isNotification = (id == null || id is JsonNull) && method.startsWith("notifications/")
        if (isNotification) {
            if (incomingSessionId != null) {
                activeSessionIds.add(incomingSessionId)
            }
            return RpcDispatchOutcome(responseBody = null, sessionId = incomingSessionId)
        }

        val responseId = id ?: JsonNull
        return when (method) {
            "initialize" -> {
                val assignedSessionId = incomingSessionId ?: UUID.randomUUID().toString()
                activeSessionIds.add(assignedSessionId)
                val body = encodeJsonRpcResult(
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
                RpcDispatchOutcome(responseBody = body, sessionId = assignedSessionId)
            }

            "ping" -> {
                if (incomingSessionId != null) activeSessionIds.add(incomingSessionId)
                RpcDispatchOutcome(
                    responseBody = encodeJsonRpcResult(id = responseId, result = buildJsonObject {}),
                    sessionId = incomingSessionId,
                )
            }

            "tools/list" -> {
                if (incomingSessionId != null) activeSessionIds.add(incomingSessionId)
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
                RpcDispatchOutcome(
                    responseBody = encodeJsonRpcResult(
                        id = responseId,
                        result = buildJsonObject {
                            put("tools", toolsArray)
                        },
                    ),
                    sessionId = incomingSessionId,
                )
            }

            "tools/call" -> {
                if (incomingSessionId != null) activeSessionIds.add(incomingSessionId)
                val params = root["params"] as? JsonObject
                    ?: return RpcDispatchOutcome(
                        responseBody = encodeJsonRpcError(responseId, -32602, "Missing params object for tools/call"),
                        sessionId = incomingSessionId,
                    )
                val toolName = params["name"]?.jsonPrimitive?.contentOrNull
                    ?.takeIf { it.isNotBlank() }
                    ?: return RpcDispatchOutcome(
                        responseBody = encodeJsonRpcError(responseId, -32602, "Missing required param 'name'"),
                        sessionId = incomingSessionId,
                    )
                val argumentsObj = params["arguments"] as? JsonObject ?: buildJsonObject {}

                val callResult = toolInvoker(toolName, argumentsObj)
                val contentArray = buildJsonArray {
                    if (callResult.success && callResult.contentBlocks.isNotEmpty()) {
                        for (block in callResult.contentBlocks) {
                            when (block) {
                                is McpContentBlock.Image -> add(
                                    buildJsonObject {
                                        put("type", "image")
                                        put("data", block.base64Data)
                                        put("mimeType", block.mimeType)
                                    },
                                )
                                is McpContentBlock.Text -> add(
                                    buildJsonObject {
                                        put("type", "text")
                                        put("text", block.text)
                                    },
                                )
                            }
                        }
                    } else {
                        val textPayload = if (callResult.success) {
                            callResult.primaryTextJson ?: "{}"
                        } else {
                            callResult.errorMessage ?: "Device MCP tool call failed"
                        }
                        add(
                            buildJsonObject {
                                put("type", "text")
                                put("text", textPayload)
                            },
                        )
                    }
                }

                RpcDispatchOutcome(
                    responseBody = encodeJsonRpcResult(
                        id = responseId,
                        result = buildJsonObject {
                            put("content", contentArray)
                            put("isError", !callResult.success)
                        },
                    ),
                    sessionId = incomingSessionId,
                )
            }

            else -> RpcDispatchOutcome(
                responseBody = encodeJsonRpcError(
                    id = responseId,
                    code = -32601,
                    message = "Method not found: $method",
                ),
                sessionId = incomingSessionId,
            )
        }
    }

    private fun readChunkedBody(input: BufferedInputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            val sizeLine = readAsciiLine(input)
                ?: throw MalformedChunkedBodyException("Unexpected EOF while reading chunk size.")
            val hexPart = sizeLine.substringBefore(';').trim()
            if (hexPart.isEmpty()) {
                throw MalformedChunkedBodyException("Empty HTTP chunk size line.")
            }
            val chunkSize = hexPart.toIntOrNull(16)
                ?: throw MalformedChunkedBodyException("Invalid HTTP chunk size '$hexPart'.")
            if (chunkSize < 0) {
                throw MalformedChunkedBodyException("Negative HTTP chunk size: $chunkSize.")
            }
            if (chunkSize == 0) {
                // Drain optional HTTP trailer lines until blank line
                while (true) {
                    val trailerLine = readAsciiLine(input) ?: break
                    if (trailerLine.isEmpty()) break
                }
                return out.toByteArray()
            }
            if (out.size() + chunkSize > maxBytes) {
                throw PayloadTooLargeException("Chunked request body exceeds $maxBytes bytes")
            }
            val chunkBytes = readExactBytes(input, chunkSize)
            out.write(chunkBytes)

            val crlfAfterChunk = readAsciiLine(input)
                ?: throw MalformedChunkedBodyException("Unexpected EOF after HTTP chunk payload.")
            if (crlfAfterChunk.isNotEmpty()) {
                throw MalformedChunkedBodyException("Expected CRLF terminator after HTTP chunk payload.")
            }
        }
    }

    private class PayloadTooLargeException(message: String) : IOException(message)
    private class MalformedChunkedBodyException(message: String) : IOException(message)

    private fun encodeJsonRpcResult(id: JsonElement, result: JsonElement): String =
        json.encodeToString(
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                put("result", result)
            },
        )

    private fun encodeJsonRpcError(id: JsonElement, code: Int, message: String): String =
        json.encodeToString(
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                put(
                    "error",
                    buildJsonObject {
                        put("code", code)
                        put("message", message)
                    },
                )
            },
        )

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
        extraHeaders: Map<String, String> = emptyMap(),
    ) {
        val bodyBytes = body.toByteArray(StandardCharsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 ").append(statusCode).append(' ').append(reason).append("\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ").append(bodyBytes.size).append("\r\n")
            append("Cache-Control: no-store\r\n")
            for ((k, v) in extraHeaders) {
                append(k).append(": ").append(v).append("\r\n")
            }
            append("Connection: close\r\n\r\n")
        }.toByteArray(StandardCharsets.US_ASCII)

        val out = socket.getOutputStream()
        out.write(headers)
        if (bodyBytes.isNotEmpty()) {
            out.write(bodyBytes)
        }
        out.flush()
    }

    private fun writeHttpNoContent(
        socket: Socket,
        sessionId: String?,
    ) {
        val headers = buildString {
            append("HTTP/1.1 204 No Content\r\n")
            append("Cache-Control: no-store\r\n")
            if (!sessionId.isNullOrBlank()) {
                append("Mcp-Session-Id: ").append(sessionId).append("\r\n")
            }
            append("Connection: close\r\n\r\n")
        }.toByteArray(StandardCharsets.US_ASCII)

        val out = socket.getOutputStream()
        out.write(headers)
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

    private fun generate64HexToken(): String {
        val bytes = ByteArray(32)
        secureRandom.nextBytes(bytes)
        val hexChars = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            hexChars[i * 2] = HEX_DIGITS[v ushr 4]
            hexChars[i * 2 + 1] = HEX_DIGITS[v and 0x0F]
        }
        return String(hexChars)
    }

    companion object {
        const val LOOPBACK_HOST: String = "127.0.0.1"
        const val MCP_PROTOCOL_VERSION: String = "2024-11-05"
        const val DEFAULT_MAX_REQUEST_BODY_BYTES: Int = 2 * 1024 * 1024
        const val DEFAULT_SOCKET_TIMEOUT_MS: Int = 30_000
        private const val MAX_HEADER_LINE_BYTES: Int = 8_192
        private val HEX_DIGITS: CharArray = "0123456789abcdef".toCharArray()
    }
}
