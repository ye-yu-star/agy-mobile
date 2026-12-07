package com.agymobile.runtime

import com.agymobile.contract.AgyPluginInfo
import com.agymobile.contract.AgyPluginManager
import com.agymobile.contract.AgyProcessConfig
import com.agymobile.contract.AgyProcessManager
import com.agymobile.contract.MarketPluginEntry
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import java.util.Locale

/**
 * Thrown when the packaged `libagy.so` binary is unavailable or returned malformed output, so the
 * UI can degrade to a clear offline hint instead of crashing.
 */
class AgyPluginException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

/**
 * Robust JSON parsing for `libagy.so plugin list --json` output across the shape variants the
 * desktop `agy` CLI has historically emitted (a bare JSON array, `{"plugins":[...]}`, or
 * NDJSON lines each holding one plugin object).
 */
object AgyPluginJsonParser {

    private val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun parse(rawOutput: String): List<AgyPluginInfo> {
        val trimmed = rawOutput.trim()
        if (trimmed.isEmpty()) return emptyList()

        // 1) NDJSON: one plugin object per line.
        val lines = trimmed.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.size > 1) {
            val parsedLines = lines.mapNotNull { line ->
                runCatching { parsePluginObject(json.parseToJsonElement(line)) }.getOrNull()
            }
            if (parsedLines.size == lines.size) {
                return parsedLines
            }
        }

        // 2) A single JSON document.
        return try {
            when (val element = json.parseToJsonElement(trimmed)) {
                is JsonArray -> element.mapNotNull { parsePluginObject(it) }
                is JsonObject -> {
                    val plugins = element["plugins"]
                    when (plugins) {
                        is JsonArray -> plugins.mapNotNull { parsePluginObject(it) }
                        else -> listOfNotNull(parsePluginObject(element))
                    }
                }
                else -> throw AgyPluginException("Expected a JSON array or object for agy plugin list.")
            }
        } catch (error: AgyPluginException) {
            throw error
        } catch (error: Throwable) {
            throw AgyPluginException("Failed to parse agy plugin list JSON: ${error.message}", error)
        }
    }

    private fun parsePluginObject(element: JsonElement): AgyPluginInfo? {
        val obj = element as? JsonObject ?: return null
        val name = obj.stringField("name")
            ?: obj.stringField("id")
            ?: obj.stringField("plugin")
            ?: return null

        return AgyPluginInfo(
            name = name,
            version = obj.stringField("version") ?: obj.stringField("installed_version"),
            description = obj.stringField("description"),
            enabled = obj.booleanField("enabled") ?: obj.booleanField("is_enabled") ?: false,
            installed = obj.booleanField("installed") ?: true,
        )
    }

    private fun JsonObject.stringField(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    private fun JsonObject.booleanField(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.booleanOrNull
}

/**
 * Bridges the real `agy plugin` subcommands over [AgyProcessManager.runOneShot] AND synchronizes
 * directly with `$HOME/.gemini/config/plugins/<slug>/plugin.json` for instant offline-resilient
 * discovery, enable/disable toggling, and verified native tarball fallback installation.
 */
class DefaultAgyPluginManager(
    private val processManager: AgyProcessManager,
    private val processConfigProvider: () -> AgyProcessConfig,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val marketClient: AgyMarketCatalogClient? = null,
) : AgyPluginManager {

    override suspend fun listPlugins(): Result<List<AgyPluginInfo>> = withContext(ioDispatcher) {
        val config = processConfigProvider()
        val localPlugins = runCatching {
            LocalPluginManifestStore.scanInstalledPlugins(config.homeDir)
        }.getOrDefault(emptyList())

        val cliAttempt = processManager.runOneShot(
            config,
            listOf("plugin", "list", "--json"),
        )
        if (cliAttempt.isSuccess) {
            return@withContext try {
                val cliPlugins = AgyPluginJsonParser.parse(cliAttempt.getOrThrow())
                Result.success(mergePlugins(cliPlugins, localPlugins))
            } catch (error: Throwable) {
                Result.failure(error.asPluginException("list plugins"))
            }
        }

        // Offline / binary-unavailable resilience: return locally installed plugins when present.
        if (localPlugins.isNotEmpty()) {
            return@withContext Result.success(localPlugins)
        }

        val cliError = cliAttempt.exceptionOrNull() ?: AgyPluginException("agy plugin list failed")
        Result.failure(cliError.asPluginException("list plugins"))
    }

    override suspend fun enablePlugin(name: String): Result<Unit> =
        togglePlugin(name = name, disabled = false, verb = "enable")

    override suspend fun disablePlugin(name: String): Result<Unit> =
        togglePlugin(name = name, disabled = true, verb = "disable")

    override suspend fun installPlugin(target: String): Result<Unit> = withContext(ioDispatcher) {
        val config = processConfigProvider()
        val cliResult = processManager.runOneShot(config, listOf("plugin", "install", target))
        if (cliResult.isSuccess) {
            return@withContext Result.success(Unit)
        }

        // Fallback to verified native tarball / GitHub archive installation when CLI is unavailable.
        val trimmed = target.trim()
        val supportsNativeFallback = trimmed.endsWith(".tar.gz", ignoreCase = true) ||
            trimmed.endsWith(".tgz", ignoreCase = true) ||
            AgyMarketCatalogClient.deriveGithubTarballUrl(trimmed) != null

        if (marketClient != null && supportsNativeFallback) {
            val proxyUrl = config.envOverrides["HTTPS_PROXY"] ?: config.envOverrides["HTTP_PROXY"]
            val nativeAttempt = marketClient.installFromTarballOrGithubUrl(
                targetUrl = trimmed,
                proxyUrl = proxyUrl,
            )
            return@withContext nativeAttempt.map { Unit }
        }

        val cliError = cliResult.exceptionOrNull() ?: AgyPluginException("install plugin failed")
        Result.failure(cliError.asPluginException("install plugin"))
    }

    /**
     * Installs a [MarketPluginEntry] preferring official `libagy.so plugin install`, falling back
     * to verified SHA-256 + Zip-Slip-checked tarball extraction into `$HOME/.gemini/config/plugins/<slug>`.
     */
    suspend fun installMarketPlugin(
        entry: MarketPluginEntry,
        proxyUrl: String? = null,
    ): Result<AgyPluginInfo> = withContext(ioDispatcher) {
        val config = processConfigProvider()
        val cliTarget = entry.repositoryUrl.ifBlank { entry.tarballUrl }
        if (cliTarget.isNotBlank()) {
            val cliResult = processManager.runOneShot(config, listOf("plugin", "install", cliTarget))
            if (cliResult.isSuccess) {
                val scanned = LocalPluginManifestStore.scanInstalledPlugins(config.homeDir)
                    .firstOrNull { it.name.equals(entry.slug, ignoreCase = true) }
                    ?: AgyPluginInfo(
                        name = entry.slug,
                        version = entry.version,
                        description = entry.localizedDescription(),
                        enabled = true,
                        installed = true,
                    )
                return@withContext Result.success(scanned)
            }
        }

        val client = marketClient
            ?: return@withContext Result.failure(
                AgyPluginException("Native market installer unavailable: AgyMarketCatalogClient not configured."),
            )
        val effectiveProxy = proxyUrl ?: config.envOverrides["HTTPS_PROXY"] ?: config.envOverrides["HTTP_PROXY"]
        client.installMarketPlugin(entry = entry, proxyUrl = effectiveProxy)
    }

    override suspend fun uninstallPlugin(name: String): Result<Unit> = withContext(ioDispatcher) {
        val config = processConfigProvider()
        val cliResult = processManager.runOneShot(config, listOf("plugin", "uninstall", name))
        val localRemoved = runCatching {
            LocalPluginManifestStore.removeLocalPlugin(config.homeDir, name)
        }.getOrDefault(false)

        if (cliResult.isSuccess || localRemoved) {
            Result.success(Unit)
        } else {
            val cliError = cliResult.exceptionOrNull() ?: AgyPluginException("uninstall plugin failed")
            Result.failure(cliError.asPluginException("uninstall plugin '$name'"))
        }
    }

    private suspend fun togglePlugin(
        name: String,
        disabled: Boolean,
        verb: String,
    ): Result<Unit> = withContext(ioDispatcher) {
        val config = processConfigProvider()
        val localUpdated = try {
            LocalPluginManifestStore.setPluginDisabled(
                homeDir = config.homeDir,
                pluginNameOrSlug = name,
                disabled = disabled,
            )
        } catch (error: Throwable) {
            return@withContext Result.failure(error.asPluginException("$verb plugin '$name'"))
        }

        val cliResult = processManager.runOneShot(config, listOf("plugin", verb, name))
        if (cliResult.isSuccess || localUpdated) {
            Result.success(Unit)
        } else {
            val cliError = cliResult.exceptionOrNull() ?: AgyPluginException("$verb plugin failed")
            Result.failure(cliError.asPluginException("$verb plugin '$name'"))
        }
    }

    private fun mergePlugins(
        cliPlugins: List<AgyPluginInfo>,
        localPlugins: List<AgyPluginInfo>,
    ): List<AgyPluginInfo> {
        if (localPlugins.isEmpty()) return cliPlugins
        if (cliPlugins.isEmpty()) return localPlugins

        val merged = LinkedHashMap<String, AgyPluginInfo>()
        val localByKey = localPlugins.associateBy { it.name.lowercase(Locale.US) }

        for (cli in cliPlugins) {
            val key = cli.name.lowercase(Locale.US)
            val local = localByKey[key]
            merged[key] = if (local != null) {
                cli.copy(
                    version = cli.version ?: local.version,
                    description = cli.description ?: local.description,
                    enabled = local.enabled,
                    installed = true,
                )
            } else {
                cli
            }
        }
        for (local in localPlugins) {
            val key = local.name.lowercase(Locale.US)
            if (!merged.containsKey(key)) {
                merged[key] = local
            }
        }
        return merged.values.toList()
    }

    private fun Throwable.asPluginException(action: String): AgyPluginException =
        when (this) {
            is AgyPluginException -> this
            else -> AgyPluginException(
                "agy plugin $action is unavailable. " +
                    "Ensure the native libagy.so binary is packaged (jniLibs/arm64-v8a/libagy.so) and the device is online.",
                this,
            )
        }
}
