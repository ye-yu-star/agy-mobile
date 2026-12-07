package com.agymobile.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.util.Log
import android.util.TypedValue
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.agymobile.ui.theme.AgyMonoCaptionStyle
import com.agymobile.ui.theme.AgyTheme
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient
import kotlin.math.roundToInt

private const val TAG = "NativeCloudLinuxPty"
private const val DEFAULT_TERMINAL_TRANSCRIPT_ROWS = 2000

/**
 * Builds the `argv` array passed to Termux `TerminalSession` (`execvp(executablePath, argv)`).
 * `argv[0]` must be the executable path so `libagy.so --remote-agent` receives its expected program
 * name and subcommand flag.
 */
fun buildRemoteAgentArgs(binaryPath: String): Array<String> {
    val trimmed = binaryPath.trim()
    require(trimmed.isNotEmpty()) { "binaryPath must not be blank" }
    return arrayOf(trimmed, "--remote-agent")
}

/**
 * Builds a clean environment map for `libagy.so --remote-agent` running inside an Android PTY.
 * Always injects `HOME`, `XDG_CONFIG_HOME`, `TMPDIR`, `TERM=xterm-256color`, `COLORTERM=truecolor`,
 * and `LANG=en_US.UTF-8`. Proxy variables (`HTTP_PROXY`, `HTTPS_PROXY`, `NO_PROXY`) are only
 * included when non-blank so unset/empty variables are never leaked into the child process.
 */
fun buildRemoteAgentEnvMap(
    homeDir: String,
    tmpDir: String,
    proxyUrl: String? = null,
    noProxy: String? = null,
    extraEnv: Map<String, String> = emptyMap(),
): Map<String, String> {
    val cleanHome = homeDir.trim().trimEnd('/', '\\').ifEmpty { homeDir.trim() }
    val cleanTmp = tmpDir.trim().trimEnd('/', '\\').ifEmpty { tmpDir.trim() }
    require(cleanHome.isNotEmpty()) { "homeDir must not be blank" }
    require(cleanTmp.isNotEmpty()) { "tmpDir must not be blank" }

    val env = linkedMapOf(
        "HOME" to cleanHome,
        "XDG_CONFIG_HOME" to "$cleanHome/.config",
        "XDG_DATA_HOME" to "$cleanHome/.local/share",
        "XDG_STATE_HOME" to "$cleanHome/.local/state",
        "XDG_CACHE_HOME" to "$cleanTmp/xdg-cache",
        "TMPDIR" to cleanTmp,
        "TERM" to "xterm-256color",
        "COLORTERM" to "truecolor",
        "LANG" to "en_US.UTF-8",
    )

    val trimmedProxy = proxyUrl?.trim().orEmpty()
    if (trimmedProxy.isNotEmpty()) {
        env["HTTP_PROXY"] = trimmedProxy
        env["HTTPS_PROXY"] = trimmedProxy
        env["http_proxy"] = trimmedProxy
        env["https_proxy"] = trimmedProxy
    }

    val trimmedNoProxy = noProxy?.trim().orEmpty()
    if (trimmedNoProxy.isNotEmpty()) {
        env["NO_PROXY"] = trimmedNoProxy
        env["no_proxy"] = trimmedNoProxy
    }

    for ((rawKey, rawValue) in extraEnv) {
        val key = rawKey.trim()
        val value = rawValue.trim()
        if (key.isEmpty() || value.isEmpty()) continue
        env[key] = value
    }

    return env
}

/**
 * Converts a `Map<String, String>` environment into the `"KEY=VALUE"` array expected by Termux
 * `TerminalSession`, filtering out any entries with blank keys or blank values.
 */
fun toRemoteAgentEnvArray(envMap: Map<String, String>): Array<String> =
    envMap.entries
        .asSequence()
        .map { (k, v) -> k.trim() to v.trim() }
        .filter { (k, v) -> k.isNotEmpty() && v.isNotEmpty() }
        .map { (k, v) -> "$k=$v" }
        .toList()
        .toTypedArray()

/**
 * Convenience helper producing the final `"KEY=VALUE"` array for `TerminalSession`.
 */
fun buildRemoteAgentEnv(
    homeDir: String,
    tmpDir: String,
    proxyUrl: String? = null,
    noProxy: String? = null,
    extraEnv: Map<String, String> = emptyMap(),
): Array<String> = toRemoteAgentEnvArray(
    buildRemoteAgentEnvMap(
        homeDir = homeDir,
        tmpDir = tmpDir,
        proxyUrl = proxyUrl,
        noProxy = noProxy,
        extraEnv = extraEnv,
    ),
)

internal data class TerminalQuickKey(
    val label: String,
    val sequence: String,
    val isAccent: Boolean = false,
)

internal val MOBILE_TERMINAL_KEYS = listOf(
    TerminalQuickKey("Esc", "\u001B"),
    TerminalQuickKey("Tab", "\t"),
    TerminalQuickKey("←", "\u001B[D"),
    TerminalQuickKey("↑", "\u001B[A"),
    TerminalQuickKey("↓", "\u001B[B"),
    TerminalQuickKey("→", "\u001B[C"),
    TerminalQuickKey("Ctrl+C", "\u0003", isAccent = true),
    TerminalQuickKey("Enter", "\r"),
)

/**
 * Native Android PTY terminal pane hosting `libagy.so --remote-agent` via Termux
 * `TerminalSession` + `TerminalView`. Bypasses older system WebViews completely and reuses the
 * persisted Google PKCE OAuth credentials inside the app-private sandbox `HOME`.
 */
@Composable
fun NativeCloudLinuxTerminalPane(
    binaryPath: String?,
    workspacePath: String?,
    envMap: Map<String, String>,
    onClose: () -> Unit,
    showHeaderCloseButton: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var sessionGeneration by remember { mutableIntStateOf(0) }
    var isRunning by remember { mutableStateOf(false) }
    var exitStatus by remember { mutableStateOf<Int?>(null) }
    var activeSession by remember { mutableStateOf<TerminalSession?>(null) }
    var terminalViewRef by remember { mutableStateOf<TerminalView?>(null) }

    val defaultTextSizePx = remember(context) {
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            13f,
            context.resources.displayMetrics,
        ).roundToInt().coerceIn(22, 42)
    }
    val minTextSizePx = remember(context) {
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            9f,
            context.resources.displayMetrics,
        ).roundToInt().coerceAtLeast(16)
    }
    val maxTextSizePx = remember(context) {
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            24f,
            context.resources.displayMetrics,
        ).roundToInt().coerceAtMost(72)
    }
    var textSizePx by remember(defaultTextSizePx) { mutableIntStateOf(defaultTextSizePx) }

    val showSoftKeyboard: () -> Unit = {
        terminalViewRef?.let { view ->
            view.requestFocus()
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    val writeToSession: (String) -> Unit = { payload ->
        val session = activeSession
        if (session != null && session.isRunning) {
            session.write(payload)
        } else {
            Toast.makeText(context, context.getString(com.agymobile.R.string.terminal_not_running), Toast.LENGTH_SHORT).show()
        }
    }

    val restartSession: () -> Unit = {
        activeSession?.finishIfRunning()
        activeSession = null
        exitStatus = null
        isRunning = false
        sessionGeneration++
    }

    DisposableEffect(Unit) {
        onDispose {
            activeSession?.finishIfRunning()
            activeSession = null
            terminalViewRef = null
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF0D1117)),
    ) {
        // Top status + quick command bar
        Surface(
            color = Color(0xFF161B22),
            tonalElevation = 1.dp,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (showHeaderCloseButton) {
                    IconButton(
                        onClick = onClose,
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(
                            imageVector = AgyIcons.ArrowBack,
                            contentDescription = stringResource(com.agymobile.R.string.back_to_local_chat),
                            tint = Color(0xFFE6EDF3),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                // Status pill (running / exited)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF21262D))
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    binaryPath.isNullOrBlank() -> Color(0xFFF85149)
                                    isRunning -> Color(0xFF3FB950)
                                    exitStatus != null -> Color(0xFFD29922)
                                    else -> Color(0xFF8B949E)
                                },
                            ),
                    )
                    Text(
                        text = when {
                            binaryPath.isNullOrBlank() -> stringResource(com.agymobile.R.string.missing_libagy)
                            isRunning -> stringResource(com.agymobile.R.string.pty_running)
                            exitStatus != null -> stringResource(com.agymobile.R.string.exited_code, exitStatus!!)
                            else -> stringResource(com.agymobile.R.string.preparing)
                        },
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                        color = Color(0xFFE6EDF3),
                        maxLines = 1,
                    )
                }

                TerminalHeaderChip(
                    label = stringResource(com.agymobile.R.string.restart_session),
                    highlighted = false,
                    onClick = restartSession,
                )
                TerminalHeaderChip(
                    label = stringResource(com.agymobile.R.string.send_projects),
                    highlighted = true,
                    onClick = { writeToSession("/projects\r") },
                )
                TerminalHeaderChip(
                    label = stringResource(com.agymobile.R.string.send_resume),
                    highlighted = true,
                    onClick = { writeToSession("/resume\r") },
                )
            }
        }

        HorizontalDivider(color = Color(0xFF30363D))

        if (exitStatus != null && !isRunning) {
            val exitCode = exitStatus ?: 0
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = Color(0xFF2D2212),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(com.agymobile.R.string.remote_agent_exited, exitCode),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFE3B341),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = Color(0xFF238636),
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = restartSession),
                    ) {
                        Text(
                            text = stringResource(com.agymobile.R.string.reconnect),
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }
                }
            }
        }

        // Terminal viewport
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(Color(0xFF0D1117)),
        ) {
            if (binaryPath.isNullOrBlank() || workspacePath.isNullOrBlank()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = stringResource(com.agymobile.R.string.cannot_start_cloud_terminal),
                        style = MaterialTheme.typography.titleMedium,
                        color = Color(0xFFE6EDF3),
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = if (binaryPath.isNullOrBlank()) {
                            stringResource(com.agymobile.R.string.libagy_not_found)
                        } else {
                            stringResource(com.agymobile.R.string.workspace_path_unavailable)
                        },
                        style = AgyMonoCaptionStyle,
                        color = Color(0xFF8B949E),
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Button(onClick = restartSession) {
                        Text(stringResource(com.agymobile.R.string.retry))
                    }
                }
            } else {
                key(sessionGeneration, binaryPath, workspacePath) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            val view = TerminalView(ctx, null)
                            view.setBackgroundColor(android.graphics.Color.parseColor("#0D1117"))
                            view.setTextSize(textSizePx)
                            view.setTypeface(Typeface.MONOSPACE)
                            view.isFocusable = true
                            view.isFocusableInTouchMode = true

                            val sessionClient = object : TerminalSessionClient {
                                override fun onTextChanged(changedSession: TerminalSession) {
                                    view.onScreenUpdated()
                                }

                                override fun onTitleChanged(changedSession: TerminalSession) = Unit

                                override fun onSessionFinished(finishedSession: TerminalSession) {
                                    isRunning = false
                                    exitStatus = finishedSession.exitStatus
                                }

                                override fun onCopyTextToClipboard(
                                    session: TerminalSession,
                                    text: String?,
                                ) {
                                    val content = text ?: return
                                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    cm?.setPrimaryClip(ClipData.newPlainText("agy-terminal", content))
                                    Toast.makeText(ctx, ctx.getString(com.agymobile.R.string.copied_terminal_text), Toast.LENGTH_SHORT).show()
                                }

                                override fun onPasteTextFromClipboard(session: TerminalSession?) {
                                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    val clip = cm?.primaryClip
                                    if (clip != null && clip.itemCount > 0) {
                                        val paste = clip.getItemAt(0).coerceToText(ctx)?.toString()
                                        if (!paste.isNullOrEmpty()) {
                                            session?.write(paste)
                                        }
                                    }
                                }

                                override fun onBell(session: TerminalSession) = Unit

                                override fun onColorsChanged(session: TerminalSession) {
                                    view.onScreenUpdated()
                                }

                                override fun onTerminalCursorStateChange(state: Boolean) = Unit

                                override fun getTerminalCursorStyle(): Int = 0

                                override fun logError(tag: String?, message: String?) {
                                    Log.e(tag ?: TAG, message.orEmpty())
                                }

                                override fun logWarn(tag: String?, message: String?) {
                                    Log.w(tag ?: TAG, message.orEmpty())
                                }

                                override fun logInfo(tag: String?, message: String?) {
                                    Log.i(tag ?: TAG, message.orEmpty())
                                }

                                override fun logDebug(tag: String?, message: String?) {
                                    Log.d(tag ?: TAG, message.orEmpty())
                                }

                                override fun logVerbose(tag: String?, message: String?) {
                                    Log.v(tag ?: TAG, message.orEmpty())
                                }

                                override fun logStackTraceWithMessage(
                                    tag: String?,
                                    message: String?,
                                    e: Exception?,
                                ) {
                                    Log.e(tag ?: TAG, message.orEmpty(), e)
                                }

                                override fun logStackTrace(tag: String?, e: Exception?) {
                                    Log.e(tag ?: TAG, "TerminalSession exception", e)
                                }
                            }

                            val viewClient = object : TerminalViewClient {
                                override fun onScale(scale: Float): Float {
                                    if (scale < 0.95f || scale > 1.05f) {
                                        val updated = (textSizePx * scale).roundToInt()
                                            .coerceIn(minTextSizePx, maxTextSizePx)
                                        if (updated != textSizePx) {
                                            textSizePx = updated
                                            view.setTextSize(updated)
                                        }
                                        return 1.0f
                                    }
                                    return scale
                                }

                                override fun onSingleTapUp(e: MotionEvent) {
                                    view.requestFocus()
                                    val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                                    imm?.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
                                }

                                override fun shouldBackButtonBeMappedToEscape(): Boolean = false

                                override fun shouldEnforceCharBasedInput(): Boolean = true

                                override fun shouldUseCtrlSpaceWorkaround(): Boolean = false

                                override fun isTerminalViewSelected(): Boolean = true

                                override fun copyModeChanged(copyMode: Boolean) = Unit

                                override fun onKeyDown(
                                    keyCode: Int,
                                    e: KeyEvent,
                                    session: TerminalSession,
                                ): Boolean = false

                                override fun onKeyUp(keyCode: Int, e: KeyEvent): Boolean = false

                                override fun onLongPress(event: MotionEvent): Boolean {
                                    view.startTextSelectionMode(event)
                                    return true
                                }

                                override fun readControlKey(): Boolean = false

                                override fun readAltKey(): Boolean = false

                                override fun readShiftKey(): Boolean = false

                                override fun readFnKey(): Boolean = false

                                override fun onCodePoint(
                                    codePoint: Int,
                                    ctrlDown: Boolean,
                                    session: TerminalSession,
                                ): Boolean = false

                                override fun onEmulatorSet() {
                                    isRunning = activeSession?.isRunning == true
                                }

                                override fun logError(tag: String?, message: String?) {
                                    Log.e(tag ?: TAG, message.orEmpty())
                                }

                                override fun logWarn(tag: String?, message: String?) {
                                    Log.w(tag ?: TAG, message.orEmpty())
                                }

                                override fun logInfo(tag: String?, message: String?) {
                                    Log.i(tag ?: TAG, message.orEmpty())
                                }

                                override fun logDebug(tag: String?, message: String?) {
                                    Log.d(tag ?: TAG, message.orEmpty())
                                }

                                override fun logVerbose(tag: String?, message: String?) {
                                    Log.v(tag ?: TAG, message.orEmpty())
                                }

                                override fun logStackTraceWithMessage(
                                    tag: String?,
                                    message: String?,
                                    e: Exception?,
                                ) {
                                    Log.e(tag ?: TAG, message.orEmpty(), e)
                                }

                                override fun logStackTrace(tag: String?, e: Exception?) {
                                    Log.e(tag ?: TAG, "TerminalView exception", e)
                                }
                            }

                            val args = buildRemoteAgentArgs(binaryPath)
                            val envArray = toRemoteAgentEnvArray(envMap)
                            val session = TerminalSession(
                                binaryPath,
                                workspacePath,
                                args,
                                envArray,
                                DEFAULT_TERMINAL_TRANSCRIPT_ROWS,
                                sessionClient,
                            )

                            view.setTerminalViewClient(viewClient)
                            view.attachSession(session)

                            activeSession?.finishIfRunning()
                            activeSession = session
                            terminalViewRef = view
                            isRunning = true
                            exitStatus = null

                            view
                        },
                    )
                }
            }
        }

        // Bottom compact dark mobile terminal key bar (rides above IME)
        Surface(
            color = Color(0xFF161B22),
            modifier = Modifier
                .fillMaxWidth()
                .imePadding(),
        ) {
            Column {
                HorizontalDivider(color = Color(0xFF30363D))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MOBILE_TERMINAL_KEYS.forEach { keyItem ->
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (keyItem.isAccent) Color(0xFF3B1D22) else Color(0xFF21262D),
                            border = BorderStroke(
                                1.dp,
                                if (keyItem.isAccent) Color(0xFFF85149).copy(alpha = 0.45f) else Color(0xFF30363D),
                            ),
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { writeToSession(keyItem.sequence) },
                        ) {
                            Text(
                                text = keyItem.label,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = if (keyItem.isAccent) Color(0xFFFF7B72) else Color(0xFFE6EDF3),
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = Color(0xFF1F6FEB).copy(alpha = 0.22f),
                        border = BorderStroke(1.dp, Color(0xFF388BFD).copy(alpha = 0.5f)),
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = showSoftKeyboard),
                    ) {
                        Text(
                            text = stringResource(com.agymobile.R.string.soft_keyboard),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFF79C0FF),
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TerminalHeaderChip(
    label: String,
    highlighted: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (highlighted) Color(0xFF1F6FEB).copy(alpha = 0.22f) else Color(0xFF21262D),
        border = BorderStroke(
            1.dp,
            if (highlighted) Color(0xFF388BFD).copy(alpha = 0.45f) else Color(0xFF30363D),
        ),
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
            color = if (highlighted) Color(0xFF79C0FF) else Color(0xFFE6EDF3),
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
        )
    }
}
