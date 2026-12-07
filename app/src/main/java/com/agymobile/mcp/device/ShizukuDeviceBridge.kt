package com.agymobile.mcp.device

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import com.agymobile.contract.DeviceSafetyPolicy
import kotlinx.serialization.Serializable
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Snapshot of Shizuku availability and authorization state probed without hard Maven dependencies.
 */
data class ShizukuStatus(
    val available: Boolean,
    val authorized: Boolean,
    val summary: String,
)

/**
 * Result of executing a strictly allowlisted Shizuku shell command.
 */
@Serializable
data class ShizukuExecResult(
    val command: List<String>,
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val truncated: Boolean = false,
)

/**
 * Process launcher abstraction enabling deterministic pure JVM unit testing of [ShizukuDeviceBridge].
 */
fun interface ShizukuProcessLauncher {
    fun start(cmdArray: Array<String>): Result<Process>
}

/**
 * Zero-external-dependency Shizuku privileged bridge and app-launch bridge.
 *
 * - Probes whether `moe.shizuku.privileged.api` is installed via [PackageManager].
 * - Uses safe reflection against `rikka.shizuku.Shizuku` to inspect binder liveness, permission
 *   status, and invoke `newProcess(cmdArray, null, null)` for strictly allowlisted commands.
 * - Enforces an explicit first-command allowlist, `settings` read-only subcommand restriction,
 *   dangerous binary rejection, and shell metacharacter injection denial.
 */
class ShizukuDeviceBridge(
    private val context: Context? = null,
    private val safetyGuard: DeviceSafetyGuard = DeviceSafetyGuard(),
    private val processLauncherOverride: ShizukuProcessLauncher? = null,
    private val authorizedOverride: (() -> Boolean)? = null,
) {

    fun isShizukuPackageInstalled(targetContext: Context? = context): Boolean {
        val ctx = targetContext ?: return false
        return runCatching {
            val pm = ctx.packageManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(SHIZUKU_MANAGER_PACKAGE, PackageManager.PackageInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(SHIZUKU_MANAGER_PACKAGE, 0)
            }
            true
        }.getOrDefault(false)
    }

    fun isShizukuInstalled(targetContext: Context? = context): Boolean =
        isShizukuPackageInstalled(targetContext)

    fun probeStatus(targetContext: Context? = context): ShizukuStatus {
        val packageInstalled = isShizukuPackageInstalled(targetContext)
        if (!packageInstalled) {
            return ShizukuStatus(
                available = false,
                authorized = false,
                summary = "Shizuku package ($SHIZUKU_MANAGER_PACKAGE) is not installed.",
            )
        }

        val shizukuClass = runCatching { Class.forName(SHIZUKU_SDK_CLASS) }.getOrNull()
            ?: return ShizukuStatus(
                available = false,
                authorized = false,
                summary = "Shizuku package detected, but Shizuku SDK runtime is not bundled.",
            )

        val binderAlive = runCatching {
            val pingMethod = shizukuClass.getMethod("pingBinder")
            (pingMethod.invoke(null) as? Boolean) == true
        }.getOrDefault(false)

        if (!binderAlive) {
            return ShizukuStatus(
                available = false,
                authorized = false,
                summary = "Shizuku binder is not active.",
            )
        }

        val isPreV11 = runCatching {
            val preV11Method = shizukuClass.getMethod("isPreV11")
            (preV11Method.invoke(null) as? Boolean) == true
        }.getOrDefault(false)

        if (isPreV11) {
            return ShizukuStatus(
                available = true,
                authorized = false,
                summary = "Shizuku pre-v11 is unsupported for runtime authorization.",
            )
        }

        val granted = runCatching {
            val checkMethod = shizukuClass.getMethod("checkSelfPermission")
            (checkMethod.invoke(null) as? Int) == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)

        return ShizukuStatus(
            available = true,
            authorized = granted,
            summary = if (granted) "Shizuku binder connected and authorized." else "Shizuku binder connected; permission not granted.",
        )
    }

    fun isShizukuAuthorized(targetContext: Context? = context): Boolean =
        authorizedOverride?.invoke() ?: probeStatus(targetContext).authorized

    fun launchApp(
        context: Context,
        packageName: String,
        blockedPackages: Set<String> = DeviceSafetyPolicy.DEFAULT_BLOCKED_PACKAGES,
    ): Result<String> {
        val normalized = packageName.trim()
        if (normalized.isEmpty()) {
            return Result.failure(IllegalArgumentException("Package name must not be blank."))
        }
        if (safetyGuard.isPackageBlocked(normalized, blockedPackages)) {
            return Result.failure(
                SecurityException("Package '$normalized' is blocked by DeviceSafetyPolicy."),
            )
        }

        return runCatching {
            val appCtx = context.applicationContext ?: context
            val launchIntent = appCtx.packageManager.getLaunchIntentForPackage(normalized)
                ?: throw IllegalArgumentException("No launchable activity found for package '$normalized'.")
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            appCtx.startActivity(launchIntent)
            "Launched package '$normalized'"
        }
    }

    fun execShellCommand(
        rawCommand: String,
        timeoutMs: Long = DEFAULT_EXEC_TIMEOUT_MS,
    ): Result<ShizukuExecResult> {
        val args = validateAndTokenizeCommand(rawCommand).getOrElse {
            return Result.failure(it)
        }
        return execShellArgs(args = args, timeoutMs = timeoutMs)
    }

    fun execShellArgs(
        args: List<String>,
        timeoutMs: Long = DEFAULT_EXEC_TIMEOUT_MS,
    ): Result<ShizukuExecResult> {
        val validatedArgs = validateCommandArgs(args).getOrElse {
            return Result.failure(it)
        }
        val raw = runAuthorizedProcess(
            args = validatedArgs,
            timeoutMs = timeoutMs,
            maxStdoutBytes = MAX_TEXT_OUTPUT_BYTES,
        ).getOrElse {
            return Result.failure(it)
        }
        return Result.success(
            ShizukuExecResult(
                command = validatedArgs,
                exitCode = raw.exitCode,
                stdout = String(raw.stdoutBytes, StandardCharsets.UTF_8),
                stderr = String(raw.stderrBytes, StandardCharsets.UTF_8),
                truncated = raw.truncated,
            ),
        )
    }

    fun tapViaShizuku(
        x: Int,
        y: Int,
        timeoutMs: Long = DEFAULT_EXEC_TIMEOUT_MS,
    ): Result<Unit> {
        if (x < 0 || y < 0) {
            return Result.failure(
                IllegalArgumentException("Tap coordinates must be non-negative (got x=$x, y=$y)."),
            )
        }
        return execShellArgs(
            args = listOf("input", "tap", x.toString(), y.toString()),
            timeoutMs = timeoutMs,
        ).mapCatching { execResult ->
            if (execResult.exitCode != 0) {
                throw IllegalStateException(
                    "Shizuku input tap failed (exit=${execResult.exitCode}): ${execResult.stderr.ifBlank { execResult.stdout }}",
                )
            }
        }
    }

    fun screencapViaShizuku(
        cacheDir: File,
        timeoutMs: Long = DEFAULT_SCREENSHOT_TIMEOUT_MS,
    ): Result<ScreenshotPayload> {
        val raw = runAuthorizedProcess(
            args = listOf("screencap", "-p"),
            timeoutMs = timeoutMs,
            maxStdoutBytes = MAX_SCREENSHOT_OUTPUT_BYTES,
        ).getOrElse {
            return Result.failure(it)
        }
        if (raw.exitCode != 0) {
            val errMsg = String(raw.stderrBytes, StandardCharsets.UTF_8).trim()
            return Result.failure(
                IllegalStateException("Shizuku screencap failed (exit=${raw.exitCode}): $errMsg"),
            )
        }
        if (raw.stdoutBytes.isEmpty()) {
            return Result.failure(IllegalStateException("Shizuku screencap produced empty output."))
        }

        return runCatching {
            val decodedBitmap = runCatching {
                BitmapFactory.decodeByteArray(raw.stdoutBytes, 0, raw.stdoutBytes.size)
            }.getOrNull()

            if (decodedBitmap != null) {
                var scaledBitmap: Bitmap? = null
                try {
                    val outputBitmap = if (decodedBitmap.width > DeviceAccessibilityBridge.SCREENSHOT_MAX_WIDTH_PX) {
                        val targetW = DeviceAccessibilityBridge.SCREENSHOT_MAX_WIDTH_PX
                        val targetH = ((decodedBitmap.height.toLong() * targetW.toLong()) /
                            decodedBitmap.width.toLong().coerceAtLeast(1L)).toInt().coerceAtLeast(1)
                        Bitmap.createScaledBitmap(decodedBitmap, targetW, targetH, true).also {
                            if (it !== decodedBitmap) {
                                scaledBitmap = it
                            }
                        }
                    } else {
                        decodedBitmap
                    }
                    val outW = outputBitmap.width
                    val outH = outputBitmap.height
                    val baos = ByteArrayOutputStream()
                    outputBitmap.compress(
                        Bitmap.CompressFormat.JPEG,
                        DeviceAccessibilityBridge.SCREENSHOT_JPEG_QUALITY,
                        baos,
                    )
                    val jpegBytes = baos.toByteArray()
                    val savedFile = DeviceAccessibilityBridge.persistScreenshotWithRingLimit(
                        cacheDir = cacheDir,
                        jpegBytes = jpegBytes,
                    )
                    ScreenshotPayload(
                        base64Jpeg = Base64.getEncoder().encodeToString(jpegBytes),
                        filePath = savedFile.absolutePath,
                        width = outW,
                        height = outH,
                        sizeBytes = jpegBytes.size.toLong(),
                    )
                } finally {
                    scaledBitmap?.let { if (!it.isRecycled) it.recycle() }
                    if (!decodedBitmap.isRecycled) decodedBitmap.recycle()
                }
            } else {
                val vmName = System.getProperty("java.vm.name").orEmpty()
                if (vmName.contains("Dalvik", ignoreCase = true)) {
                    throw IllegalStateException("Failed to decode Shizuku screencap PNG stream.")
                }
                // Pure JVM unit tests stub Android BitmapFactory to null; persist raw bytes deterministically.
                val savedFile = DeviceAccessibilityBridge.persistScreenshotWithRingLimit(
                    cacheDir = cacheDir,
                    jpegBytes = raw.stdoutBytes,
                )
                ScreenshotPayload(
                    base64Jpeg = Base64.getEncoder().encodeToString(raw.stdoutBytes),
                    filePath = savedFile.absolutePath,
                    width = 0,
                    height = 0,
                    sizeBytes = raw.stdoutBytes.size.toLong(),
                )
            }
        }
    }

    private data class RawProcessOutput(
        val exitCode: Int,
        val stdoutBytes: ByteArray,
        val stderrBytes: ByteArray,
        val truncated: Boolean,
    )

    private fun runAuthorizedProcess(
        args: List<String>,
        timeoutMs: Long,
        maxStdoutBytes: Int,
    ): Result<RawProcessOutput> {
        val effectiveTimeout = timeoutMs.coerceIn(MIN_EXEC_TIMEOUT_MS, MAX_EXEC_TIMEOUT_MS)
        if (!isShizukuAuthorized()) {
            return Result.failure(
                SecurityException("Shizuku is unavailable or not authorized for this app."),
            )
        }

        val process = startShizukuProcess(args.toTypedArray()).getOrElse {
            return Result.failure(it)
        }

        return try {
            runCatching { process.outputStream.close() }
            val stdoutOut = ByteArrayOutputStream()
            val stderrOut = ByteArrayOutputStream()
            var stdoutTruncated = false
            var stderrTruncated = false

            val outThread = thread(start = true, isDaemon = true, name = "shizuku-stdout") {
                val buf = ByteArray(4096)
                process.inputStream.use { stream ->
                    while (true) {
                        val n = stream.read(buf)
                        if (n < 0) break
                        val remaining = maxStdoutBytes - stdoutOut.size()
                        if (remaining > 0) {
                            val toWrite = minOf(n, remaining)
                            stdoutOut.write(buf, 0, toWrite)
                            if (toWrite < n) {
                                stdoutTruncated = true
                            }
                        } else {
                            stdoutTruncated = true
                        }
                    }
                }
            }

            val errThread = thread(start = true, isDaemon = true, name = "shizuku-stderr") {
                val buf = ByteArray(2048)
                process.errorStream.use { stream ->
                    while (true) {
                        val n = stream.read(buf)
                        if (n < 0) break
                        val remaining = MAX_STDERR_OUTPUT_BYTES - stderrOut.size()
                        if (remaining > 0) {
                            val toWrite = minOf(n, remaining)
                            stderrOut.write(buf, 0, toWrite)
                            if (toWrite < n) {
                                stderrTruncated = true
                            }
                        } else {
                            stderrTruncated = true
                        }
                    }
                }
            }

            val completed = process.waitFor(effectiveTimeout, TimeUnit.MILLISECONDS)
            if (!completed) {
                process.destroyForcibly()
                runCatching { outThread.join(500L) }
                runCatching { errThread.join(500L) }
                return Result.failure(
                    IllegalStateException("Shizuku command timed out after ${effectiveTimeout}ms."),
                )
            }

            outThread.join(1_000L)
            errThread.join(1_000L)
            RawProcessOutput(
                exitCode = process.exitValue(),
                stdoutBytes = stdoutOut.toByteArray(),
                stderrBytes = stderrOut.toByteArray(),
                truncated = stdoutTruncated || stderrTruncated,
            ).let { Result.success(it) }
        } catch (t: Throwable) {
            runCatching { process.destroyForcibly() }
            Result.failure(t)
        }
    }

    private fun startShizukuProcess(cmdArray: Array<String>): Result<Process> {
        processLauncherOverride?.let { launcher ->
            return launcher.start(cmdArray)
        }
        return runCatching {
            val shizukuClass = Class.forName(SHIZUKU_SDK_CLASS)
            val method = runCatching {
                shizukuClass.getDeclaredMethod(
                    "newProcess",
                    Array<String>::class.java,
                    Array<String>::class.java,
                    String::class.java,
                ).apply { isAccessible = true }
            }.getOrElse {
                shizukuClass.getMethod(
                    "newProcess",
                    Array<String>::class.java,
                    Array<String>::class.java,
                    String::class.java,
                )
            }
            val invoked = method.invoke(null, cmdArray, null, null) as? Process
                ?: throw IllegalStateException("Shizuku.newProcess returned null.")
            invoked
        }
    }

    companion object {
        const val SHIZUKU_MANAGER_PACKAGE: String = "moe.shizuku.privileged.api"
        private const val SHIZUKU_SDK_CLASS: String = "rikka.shizuku.Shizuku"

        const val DEFAULT_EXEC_TIMEOUT_MS: Long = 10_000L
        const val DEFAULT_SCREENSHOT_TIMEOUT_MS: Long = 15_000L
        const val MIN_EXEC_TIMEOUT_MS: Long = 200L
        const val MAX_EXEC_TIMEOUT_MS: Long = 30_000L
        const val MAX_COMMAND_LENGTH: Int = 1_024
        const val MAX_TEXT_OUTPUT_BYTES: Int = 256 * 1024
        const val MAX_STDERR_OUTPUT_BYTES: Int = 64 * 1024
        const val MAX_SCREENSHOT_OUTPUT_BYTES: Int = 16 * 1024 * 1024

        val ALLOWED_COMMANDS: Set<String> = setOf(
            "am",
            "pm",
            "dumpsys",
            "screencap",
            "input",
            "cmd",
            "settings",
            "wm",
            "getprop",
        )

        val ALLOWED_SETTINGS_SUBCOMMANDS: Set<String> = setOf("get", "list")

        val DANGEROUS_COMMANDS: Set<String> = setOf(
            "rm",
            "dd",
            "mkfs",
            "setenforce",
            "su",
            "reboot",
            "chmod",
            "chown",
            "mount",
            "umount",
            "sh",
            "bash",
            "ash",
        )

        /**
         * Parses and strictly validates a raw command string against shell injection tokens,
         * hardcoded dangerous commands, and [ALLOWED_COMMANDS].
         */
        fun validateAndTokenizeCommand(rawCommand: String): Result<List<String>> {
            val trimmed = rawCommand.trim()
            if (trimmed.isEmpty()) {
                return Result.failure(IllegalArgumentException("Shizuku command must not be blank."))
            }
            if (trimmed.length > MAX_COMMAND_LENGTH) {
                return Result.failure(
                    IllegalArgumentException("Shizuku command exceeds $MAX_COMMAND_LENGTH characters."),
                )
            }
            findInjectionViolation(trimmed)?.let { violation ->
                return Result.failure(SecurityException(violation))
            }

            val tokens = tokenizeRespectingQuotes(trimmed).getOrElse {
                return Result.failure(it)
            }
            return validateCommandArgs(tokens)
        }

        /**
         * Validates pre-split command arguments against shell metacharacters, dangerous binaries,
         * and [ALLOWED_COMMANDS].
         */
        fun validateCommandArgs(args: List<String>): Result<List<String>> {
            if (args.isEmpty()) {
                return Result.failure(IllegalArgumentException("Shizuku command arguments must not be empty."))
            }
            val cleanArgs = args.map { it.trim() }
            if (cleanArgs.any { it.isEmpty() }) {
                return Result.failure(IllegalArgumentException("Shizuku command contains blank argument token."))
            }

            for (token in cleanArgs) {
                findInjectionViolation(token)?.let { violation ->
                    return Result.failure(SecurityException(violation))
                }
                val base = token.substringAfterLast('/').lowercase()
                if (base in DANGEROUS_COMMANDS || base.startsWith("mkfs.")) {
                    return Result.failure(
                        SecurityException("Dangerous command or binary '$base' is forbidden via Shizuku."),
                    )
                }
            }

            val firstCmd = cleanArgs.first().substringAfterLast('/').lowercase()
            if (firstCmd != cleanArgs.first().lowercase()) {
                return Result.failure(
                    SecurityException("Absolute/relative binary paths are not allowed; use bare command name."),
                )
            }
            if (firstCmd !in ALLOWED_COMMANDS) {
                return Result.failure(
                    SecurityException("Command '$firstCmd' is not in Shizuku allowlist $ALLOWED_COMMANDS."),
                )
            }

            if (firstCmd == "settings") {
                val sub = cleanArgs.getOrNull(1)?.lowercase()
                if (sub == null || sub !in ALLOWED_SETTINGS_SUBCOMMANDS) {
                    return Result.failure(
                        SecurityException(
                            "Shizuku 'settings' command only allows read-only subcommands $ALLOWED_SETTINGS_SUBCOMMANDS.",
                        ),
                    )
                }
            }

            return Result.success(cleanArgs)
        }

        private fun findInjectionViolation(text: String): String? {
            if (text.contains('\u0000') || text.contains('\n') || text.contains('\r')) {
                return "Control characters/newlines are forbidden in Shizuku commands."
            }
            if (text.contains("&&") || text.contains("||") || text.contains("$(")) {
                return "Shell chaining or command substitution is forbidden in Shizuku commands."
            }
            for (ch in text) {
                if (ch == ';' || ch == '|' || ch == '&' || ch == '`' || ch == '>' || ch == '<') {
                    return "Shell metacharacter '$ch' is forbidden in Shizuku commands."
                }
            }
            return null
        }

        private fun tokenizeRespectingQuotes(input: String): Result<List<String>> {
            val tokens = mutableListOf<String>()
            val current = StringBuilder()
            var inSingleQuote = false
            var inDoubleQuote = false
            var tokenStarted = false

            var i = 0
            while (i < input.length) {
                val ch = input[i]
                when {
                    inSingleQuote -> {
                        if (ch == '\'') {
                            inSingleQuote = false
                        } else {
                            current.append(ch)
                        }
                    }
                    inDoubleQuote -> {
                        if (ch == '\\' && i + 1 < input.length &&
                            (input[i + 1] == '"' || input[i + 1] == '\\')
                        ) {
                            current.append(input[i + 1])
                            i++
                        } else if (ch == '"') {
                            inDoubleQuote = false
                        } else {
                            current.append(ch)
                        }
                    }
                    ch == '\'' -> {
                        inSingleQuote = true
                        tokenStarted = true
                    }
                    ch == '"' -> {
                        inDoubleQuote = true
                        tokenStarted = true
                    }
                    ch.isWhitespace() -> {
                        if (tokenStarted) {
                            tokens += current.toString()
                            current.setLength(0)
                            tokenStarted = false
                        }
                    }
                    else -> {
                        current.append(ch)
                        tokenStarted = true
                    }
                }
                i++
            }

            if (inSingleQuote || inDoubleQuote) {
                return Result.failure(IllegalArgumentException("Unclosed quote in Shizuku command."))
            }
            if (tokenStarted) {
                tokens += current.toString()
            }
            return Result.success(tokens)
        }
    }
}
