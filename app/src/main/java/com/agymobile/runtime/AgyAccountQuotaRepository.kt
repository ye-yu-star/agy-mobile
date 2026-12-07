package com.agymobile.runtime

import com.agymobile.contract.AgyBinaryLocator
import com.agymobile.contract.IsolationPaths
import com.agymobile.engine.SecurityLogSanitizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.OffsetDateTime
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

enum class QuotaWindowType {
    FIVE_HOUR,
    WEEKLY,
    OTHER,
}

enum class QuotaStatusLevel {
    NORMAL,
    LOW,
    EXHAUSTED,
}

enum class QuotaPoolKind {
    GEMINI,
    CLAUDE_GPT,
    OTHER,
}

data class QuotaResetCountdown(
    val days: Long = 0L,
    val hours: Long = 0L,
    val minutes: Long = 0L,
    val isUntouched: Boolean = false,
    val isLessThanMinute: Boolean = false,
)

data class QuotaBucketSnapshot(
    val id: String,
    val name: String,
    val windowRaw: String,
    val windowType: QuotaWindowType,
    val remainingFraction: Double,
    val remainingPercent: Int,
    val resetTimeIso: String? = null,
    val resetAtEpochMs: Long? = null,
    val description: String = "",
) {
    val statusLevel: QuotaStatusLevel
        get() = when {
            remainingPercent <= 0 -> QuotaStatusLevel.EXHAUSTED
            remainingPercent <= LOW_QUOTA_THRESHOLD_PERCENT -> QuotaStatusLevel.LOW
            else -> QuotaStatusLevel.NORMAL
        }

    fun computeResetCountdown(nowMs: Long = System.currentTimeMillis()): QuotaResetCountdown {
        val resetEpoch = resetAtEpochMs ?: return QuotaResetCountdown(isUntouched = true)
        if (resetEpoch <= 0L) {
            return QuotaResetCountdown(isUntouched = true)
        }
        val diffMs = resetEpoch - nowMs
        if (diffMs <= 0L) {
            return if (remainingPercent >= 100) {
                QuotaResetCountdown(isUntouched = true)
            } else {
                QuotaResetCountdown(isLessThanMinute = true)
            }
        }
        if (diffMs < 60_000L) {
            return QuotaResetCountdown(isLessThanMinute = true)
        }
        val totalMinutes = diffMs / 60_000L
        val days = totalMinutes / (24L * 60L)
        val hours = (totalMinutes % (24L * 60L)) / 60L
        val minutes = totalMinutes % 60L
        return QuotaResetCountdown(
            days = days,
            hours = hours,
            minutes = minutes,
            isUntouched = false,
            isLessThanMinute = false,
        )
    }

    fun formatResetCountdown(nowMs: Long = System.currentTimeMillis()): String {
        val c = computeResetCountdown(nowMs)
        return when {
            c.isUntouched -> "满额可用"
            c.isLessThanMinute -> "1分钟内重置"
            c.days > 0L && c.hours > 0L -> "${c.days}天${c.hours}小时后重置"
            c.days > 0L -> "${c.days}天后重置"
            c.hours > 0L && c.minutes > 0L -> "${c.hours}小时${c.minutes}分后重置"
            c.hours > 0L -> "${c.hours}小时后重置"
            else -> "${c.minutes.coerceAtLeast(1L)}分钟后重置"
        }
    }

    companion object {
        const val LOW_QUOTA_THRESHOLD_PERCENT: Int = 20
    }
}

data class QuotaGroupSnapshot(
    val name: String,
    val poolKind: QuotaPoolKind,
    val description: String = "",
    val buckets: List<QuotaBucketSnapshot> = emptyList(),
) {
    val fiveHourBucket: QuotaBucketSnapshot?
        get() = buckets.firstOrNull { it.windowType == QuotaWindowType.FIVE_HOUR }

    val weeklyBucket: QuotaBucketSnapshot?
        get() = buckets.firstOrNull { it.windowType == QuotaWindowType.WEEKLY }
}

data class AccountQuotaSnapshot(
    val groups: List<QuotaGroupSnapshot> = emptyList(),
    val description: String = "",
    val fetchedAtMs: Long = 0L,
    val sourceFormat: String = "",
    val isFromCache: Boolean = false,
) {
    val geminiGroup: QuotaGroupSnapshot?
        get() = groups.firstOrNull { it.poolKind == QuotaPoolKind.GEMINI }

    val claudeGptGroup: QuotaGroupSnapshot?
        get() = groups.firstOrNull { it.poolKind == QuotaPoolKind.CLAUDE_GPT }

    fun groupForModel(modelSlug: String): QuotaGroupSnapshot? {
        val lower = modelSlug.trim().lowercase(Locale.US)
        val prefersClaudeGpt = lower.contains("claude") ||
            lower.contains("opus") ||
            lower.contains("sonnet") ||
            lower.contains("haiku") ||
            lower.contains("gpt") ||
            lower.startsWith("o1") ||
            lower.startsWith("o3") ||
            lower.startsWith("o4")
        val preferred = if (prefersClaudeGpt) claudeGptGroup else geminiGroup
        return preferred ?: groups.firstOrNull()
    }
}

data class QuotaFetchResult(
    val snapshot: AccountQuotaSnapshot?,
    val errorMessage: String? = null,
    val isFallbackCache: Boolean = false,
)

data class QuotaCommandSpec(
    val binaryPath: String,
    val args: List<String>,
    val workingDirectory: File,
    val environment: Map<String, String>,
)

data class QuotaCommandOutput(
    val exitCode: Int,
    val stdout: String,
    val stderr: String = "",
) {
    val isSuccess: Boolean get() = exitCode == 0
}

fun interface QuotaCommandExecutor {
    suspend fun execute(spec: QuotaCommandSpec): Result<QuotaCommandOutput>
}

class ProcessBuilderQuotaCommandExecutor(
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : QuotaCommandExecutor {

    override suspend fun execute(spec: QuotaCommandSpec): Result<QuotaCommandOutput> = withContext(ioDispatcher) {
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
                        IllegalStateException("agy usage timed out after ${timeoutMs}ms."),
                    )
                }

                Result.success(
                    QuotaCommandOutput(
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
        const val DEFAULT_TIMEOUT_MS: Long = 20_000L
    }
}

/**
 * Official real-time quota repository backed by `libagy.so usage --json` (with TSV fallback and
 * atomic local snapshot caching under `filesDir/agy-quota-cache.json`).
 *
 * Security invariant: never reads, parses, logs, or stores any OAuth credentials or access tokens.
 */
class AgyAccountQuotaRepository(
    private val binaryLocator: AgyBinaryLocator,
    private val isolationPathsProvider: () -> IsolationPaths,
    private val cacheFile: File,
    private val proxyEnvProvider: () -> Map<String, String> = { emptyMap() },
    private val commandExecutor: QuotaCommandExecutor = ProcessBuilderQuotaCommandExecutor(),
    private val parentEnvProvider: () -> Map<String, String> = { System.getenv() },
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    suspend fun fetchLiveQuota(): Result<AccountQuotaSnapshot> {
        val binaryPath = binaryLocator.resolveBinaryPath().getOrElse { err ->
            return Result.failure(IllegalStateException(sanitizeMessage(err.message ?: "libagy.so unavailable"), err))
        }
        val spec = runCatching { buildCommandSpec(binaryPath) }.getOrElse { err ->
            return Result.failure(IllegalStateException(sanitizeMessage(err.message ?: "Failed to prepare quota command"), err))
        }
        val execResult = commandExecutor.execute(spec)
        if (execResult.isFailure) {
            val err = execResult.exceptionOrNull()
            return Result.failure(IllegalStateException(sanitizeMessage(err?.message ?: "Failed to run agy usage"), err))
        }
        val output = execResult.getOrThrow()
        if (!output.isSuccess) {
            val detail = sanitizeMessage(output.stderr.ifBlank { output.stdout }.trim().take(360))
            return Result.failure(
                IllegalStateException(
                    if (detail.isNotEmpty()) {
                        "agy usage exited with ${output.exitCode}: $detail"
                    } else {
                        "agy usage exited with code ${output.exitCode}"
                    },
                ),
            )
        }
        val raw = output.stdout.ifBlank { output.stderr }
        val parsed = parseUsageOutput(raw, clock())
        if (parsed.isSuccess) {
            saveCachedQuota(parsed.getOrThrow())
        }
        return parsed
    }

    suspend fun fetchOrFallbackToCache(): QuotaFetchResult {
        val live = fetchLiveQuota()
        if (live.isSuccess) {
            return QuotaFetchResult(
                snapshot = live.getOrThrow(),
                errorMessage = null,
                isFallbackCache = false,
            )
        }
        val errMsg = sanitizeMessage(live.exceptionOrNull()?.message ?: "Unable to fetch quota")
        val cached = loadCachedQuota()
        return QuotaFetchResult(
            snapshot = cached,
            errorMessage = errMsg,
            isFallbackCache = cached != null,
        )
    }

    suspend fun loadCachedQuota(): AccountQuotaSnapshot? = withContext(ioDispatcher) {
        if (!cacheFile.exists() || !cacheFile.isFile) return@withContext null
        runCatching {
            val raw = cacheFile.readText(StandardCharsets.UTF_8)
            if (raw.isBlank()) return@runCatching null
            val root = json.parseToJsonElement(raw) as? JsonObject ?: return@runCatching null
            decodeCacheObject(root)
        }.getOrNull()
    }

    suspend fun saveCachedQuota(snapshot: AccountQuotaSnapshot) = withContext(ioDispatcher) {
        runCatching {
            cacheFile.parentFile?.let { parent ->
                if (!parent.exists()) parent.mkdirs()
            }
            val encoded = encodeCacheObject(snapshot).toString()
            val tmpFile = File(cacheFile.parentFile, "${cacheFile.name}.tmp")
            tmpFile.writeText(encoded, StandardCharsets.UTF_8)
            if (!tmpFile.renameTo(cacheFile)) {
                cacheFile.writeText(encoded, StandardCharsets.UTF_8)
                tmpFile.delete()
            }
        }
        Unit
    }

    internal fun buildCommandSpec(binaryPath: String): QuotaCommandSpec {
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
        for ((key, value) in proxyEnvProvider()) {
            val trimmedKey = key.trim()
            if (trimmedKey in PROXY_ENV_KEYS && value.isNotBlank()) {
                env[trimmedKey] = value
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

        return QuotaCommandSpec(
            binaryPath = binaryPath,
            args = listOf("usage", "--json"),
            workingDirectory = homeDir,
            environment = env,
        )
    }

    fun parseUsageOutput(rawOutput: String, fetchedAtMs: Long = clock()): Result<AccountQuotaSnapshot> {
        val trimmed = rawOutput.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalStateException("agy usage returned empty output."))
        }

        if (trimmed.startsWith("{")) {
            val jsonCandidate = parseJsonUsage(trimmed, fetchedAtMs)
            if (jsonCandidate != null && jsonCandidate.groups.isNotEmpty()) {
                return Result.success(jsonCandidate)
            }
            // Fallback to `response` TSV embedded inside JSON if `command.data.groups` was absent.
            val embeddedResponse = runCatching {
                (json.parseToJsonElement(trimmed) as? JsonObject)?.str("response")
            }.getOrNull()
            if (!embeddedResponse.isNullOrBlank()) {
                val tsvFromResponse = parseTsvUsage(embeddedResponse, fetchedAtMs)
                if (tsvFromResponse != null && tsvFromResponse.groups.isNotEmpty()) {
                    return Result.success(tsvFromResponse)
                }
            }
        }

        val tsvParsed = parseTsvUsage(trimmed, fetchedAtMs)
        if (tsvParsed != null && tsvParsed.groups.isNotEmpty()) {
            return Result.success(tsvParsed)
        }

        return Result.failure(IllegalStateException("Unrecognized agy usage payload format."))
    }

    private fun parseJsonUsage(rawJson: String, fetchedAtMs: Long): AccountQuotaSnapshot? {
        val root = runCatching { json.parseToJsonElement(rawJson) as? JsonObject }.getOrNull()
            ?: return null
        val status = root.str("status")
        if (status != null && status.equals("ERROR", ignoreCase = true)) {
            return null
        }

        val commandObj = root["command"] as? JsonObject
        val dataObj = (commandObj?.get("data") as? JsonObject)
            ?: (root["data"] as? JsonObject)
            ?: root
        val description = dataObj.str("description").orEmpty()
        val groupsArr = dataObj["groups"] as? JsonArray ?: return null

        val groups = groupsArr.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val groupName = obj.str("name") ?: return@mapNotNull null
            val groupDesc = obj.str("description").orEmpty()
            val bucketsArr = obj["buckets"] as? JsonArray ?: return@mapNotNull null
            val buckets = bucketsArr.mapNotNull { bucketElem ->
                val bObj = bucketElem as? JsonObject ?: return@mapNotNull null
                val windowRaw = bObj.str("window") ?: bObj.str("name") ?: bObj.str("id").orEmpty()
                val windowType = classifyWindow(windowRaw)
                val rawFraction = (bObj["remaining_fraction"] as? JsonPrimitive)?.doubleOrNull
                    ?: (bObj["remainingFraction"] as? JsonPrimitive)?.doubleOrNull
                    ?: ((bObj["remaining_percent"] as? JsonPrimitive)?.doubleOrNull?.div(100.0))
                    ?: return@mapNotNull null
                val clampedFraction = rawFraction.coerceIn(0.0, 1.0)
                val percent = (clampedFraction * 100.0).roundToInt().coerceIn(0, 100)
                val resetTime = bObj.str("reset_time") ?: bObj.str("resetTime")
                QuotaBucketSnapshot(
                    id = bObj.str("id") ?: "${groupName.lowercase(Locale.US)}-${windowType.name.lowercase(Locale.US)}",
                    name = bObj.str("name") ?: defaultBucketLabel(windowType),
                    windowRaw = windowRaw,
                    windowType = windowType,
                    remainingFraction = clampedFraction,
                    remainingPercent = percent,
                    resetTimeIso = resetTime,
                    resetAtEpochMs = parseResetEpochMs(resetTime),
                    description = bObj.str("description").orEmpty(),
                )
            }
            if (buckets.isEmpty()) return@mapNotNull null
            QuotaGroupSnapshot(
                name = groupName,
                poolKind = classifyPoolKind(groupName),
                description = groupDesc,
                buckets = buckets,
            )
        }

        return AccountQuotaSnapshot(
            groups = groups,
            description = description,
            fetchedAtMs = fetchedAtMs,
            sourceFormat = "json",
            isFromCache = false,
        )
    }

    private fun parseTsvUsage(rawText: String, fetchedAtMs: Long): AccountQuotaSnapshot? {
        val groupedBuckets = LinkedHashMap<String, MutableList<QuotaBucketSnapshot>>()
        for (rawLine in rawText.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val cols = line.split('\t')
            if (cols.size < 3) continue
            val groupName = cols[0].trim()
            val windowLabel = cols[1].trim()
            val percentText = cols[2].trim().removeSuffix("%").trim()
            if (groupName.isEmpty() || windowLabel.isEmpty()) continue
            val pctValue = percentText.toDoubleOrNull() ?: continue
            val clampedPercent = pctValue.roundToInt().coerceIn(0, 100)
            val fraction = (pctValue / 100.0).coerceIn(0.0, 1.0)
            val resetTime = cols.getOrNull(3)?.trim()?.takeIf { it.isNotEmpty() }
            val windowType = classifyWindow(windowLabel)
            val bucket = QuotaBucketSnapshot(
                id = "${groupName.lowercase(Locale.US).replace(' ', '-')}-${windowType.name.lowercase(Locale.US)}",
                name = windowLabel,
                windowRaw = windowLabel,
                windowType = windowType,
                remainingFraction = fraction,
                remainingPercent = clampedPercent,
                resetTimeIso = resetTime,
                resetAtEpochMs = parseResetEpochMs(resetTime),
                description = "",
            )
            groupedBuckets.getOrPut(groupName) { ArrayList() }.add(bucket)
        }
        if (groupedBuckets.isEmpty()) return null
        val groups = groupedBuckets.entries.map { (groupName, buckets) ->
            QuotaGroupSnapshot(
                name = groupName,
                poolKind = classifyPoolKind(groupName),
                description = "",
                buckets = buckets,
            )
        }
        return AccountQuotaSnapshot(
            groups = groups,
            description = "",
            fetchedAtMs = fetchedAtMs,
            sourceFormat = "tsv",
            isFromCache = false,
        )
    }

    private fun encodeCacheObject(snapshot: AccountQuotaSnapshot): JsonObject = buildJsonObject {
        put("fetchedAtMs", snapshot.fetchedAtMs)
        put("description", snapshot.description)
        put("sourceFormat", snapshot.sourceFormat)
        put(
            "groups",
            buildJsonArray {
                snapshot.groups.forEach { group ->
                    add(
                        buildJsonObject {
                            put("name", group.name)
                            put("poolKind", group.poolKind.name)
                            put("description", group.description)
                            put(
                                "buckets",
                                buildJsonArray {
                                    group.buckets.forEach { bucket ->
                                        add(
                                            buildJsonObject {
                                                put("id", bucket.id)
                                                put("name", bucket.name)
                                                put("windowRaw", bucket.windowRaw)
                                                put("windowType", bucket.windowType.name)
                                                put("remainingFraction", bucket.remainingFraction)
                                                put("remainingPercent", bucket.remainingPercent)
                                                bucket.resetTimeIso?.let { put("resetTimeIso", it) }
                                                bucket.resetAtEpochMs?.let { put("resetAtEpochMs", it) }
                                                put("description", bucket.description)
                                            },
                                        )
                                    }
                                },
                            )
                        },
                    )
                }
            },
        )
    }

    private fun decodeCacheObject(root: JsonObject): AccountQuotaSnapshot? {
        val fetchedAtMs = (root["fetchedAtMs"] as? JsonPrimitive)?.longOrNull ?: 0L
        val description = root.str("description").orEmpty()
        val sourceFormat = root.str("sourceFormat").orEmpty().ifEmpty { "cache" }
        val groupsArr = root["groups"] as? JsonArray ?: return null
        val groups = groupsArr.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val name = obj.str("name") ?: return@mapNotNull null
            val poolKind = obj.str("poolKind")
                ?.let { runCatching { QuotaPoolKind.valueOf(it) }.getOrNull() }
                ?: classifyPoolKind(name)
            val bucketsArr = obj["buckets"] as? JsonArray ?: return@mapNotNull null
            val buckets = bucketsArr.mapNotNull { bElem ->
                val bObj = bElem as? JsonObject ?: return@mapNotNull null
                val windowRaw = bObj.str("windowRaw").orEmpty()
                val windowType = bObj.str("windowType")
                    ?.let { runCatching { QuotaWindowType.valueOf(it) }.getOrNull() }
                    ?: classifyWindow(windowRaw)
                val fraction = (bObj["remainingFraction"] as? JsonPrimitive)?.doubleOrNull?.coerceIn(0.0, 1.0)
                    ?: return@mapNotNull null
                val percent = (bObj["remainingPercent"] as? JsonPrimitive)?.intOrNull?.coerceIn(0, 100)
                    ?: (fraction * 100.0).roundToInt().coerceIn(0, 100)
                val resetTimeIso = bObj.str("resetTimeIso")
                val resetEpoch = (bObj["resetAtEpochMs"] as? JsonPrimitive)?.longOrNull
                    ?: parseResetEpochMs(resetTimeIso)
                QuotaBucketSnapshot(
                    id = bObj.str("id") ?: "${name}-${windowType.name}",
                    name = bObj.str("name") ?: defaultBucketLabel(windowType),
                    windowRaw = windowRaw,
                    windowType = windowType,
                    remainingFraction = fraction,
                    remainingPercent = percent,
                    resetTimeIso = resetTimeIso,
                    resetAtEpochMs = resetEpoch?.takeIf { it > 0L },
                    description = bObj.str("description").orEmpty(),
                )
            }
            if (buckets.isEmpty()) return@mapNotNull null
            QuotaGroupSnapshot(
                name = name,
                poolKind = poolKind,
                description = obj.str("description").orEmpty(),
                buckets = buckets,
            )
        }
        if (groups.isEmpty()) return null
        return AccountQuotaSnapshot(
            groups = groups,
            description = description,
            fetchedAtMs = fetchedAtMs,
            sourceFormat = sourceFormat,
            isFromCache = true,
        )
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    private fun sanitizeMessage(raw: String): String =
        SecurityLogSanitizer.sanitize(raw).trim().take(360)

    companion object {
        const val DEFAULT_CACHE_FILE_NAME: String = "agy-quota-cache.json"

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

        private val PROXY_ENV_KEYS = setOf(
            "HTTP_PROXY",
            "HTTPS_PROXY",
            "NO_PROXY",
            "http_proxy",
            "https_proxy",
            "no_proxy",
        )

        fun classifyPoolKind(groupName: String): QuotaPoolKind {
            val lower = groupName.trim().lowercase(Locale.US)
            return when {
                lower.contains("claude") || lower.contains("gpt") || lower.contains("3p") ->
                    QuotaPoolKind.CLAUDE_GPT
                lower.contains("gemini") ->
                    QuotaPoolKind.GEMINI
                else -> QuotaPoolKind.OTHER
            }
        }

        fun classifyWindow(rawWindow: String): QuotaWindowType {
            val lower = rawWindow.trim().lowercase(Locale.US)
            return when {
                lower == "5h" ||
                    lower.contains("5h") ||
                    lower.contains("5-hour") ||
                    lower.contains("5 hour") ||
                    lower.contains("five hour") ||
                    lower.contains("five_hour") -> QuotaWindowType.FIVE_HOUR
                lower == "weekly" ||
                    lower.contains("week") ||
                    lower.contains("7d") -> QuotaWindowType.WEEKLY
                else -> QuotaWindowType.OTHER
            }
        }

        fun parseResetEpochMs(rawIso: String?): Long? {
            val trimmed = rawIso?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val epochMs = runCatching { Instant.parse(trimmed).toEpochMilli() }.getOrNull()
                ?: runCatching {
                    OffsetDateTime.parse(trimmed.replace(' ', 'T')).toInstant().toEpochMilli()
                }.getOrNull()
                ?: return null
            return epochMs.takeIf { it > 0L }
        }

        private fun defaultBucketLabel(type: QuotaWindowType): String = when (type) {
            QuotaWindowType.FIVE_HOUR -> "Five Hour Limit Remaining"
            QuotaWindowType.WEEKLY -> "Weekly Limit Remaining"
            QuotaWindowType.OTHER -> "Limit Remaining"
        }
    }
}
