package com.agymobile.contract

import kotlinx.coroutines.flow.StateFlow

/**
 * Phase 2-A incremental contracts. Additive only so frozen Phase 1 / Phase 1.5 contracts and
 * existing UI exhaustive `when` blocks remain 100% source- and binary-compatible.
 */

/**
 * Standard 4-tier Harness execution & modification permission presets mapped onto `agy --mode`.
 *
 * - [PLAN]: read-only planning (`--mode plan`).
 * - [REQUEST_REVIEW]: default interactive review (omits `--mode`, defaulting to `request-review`).
 * - [ACCEPT_EDITS]: auto-approves workspace file edits while still prompting for commands (`--mode accept-edits`).
 * - [AUTO]: auto-approves within the isolated sandbox (`--mode auto` with `--sandbox`).
 */
enum class HarnessPermissionMode(
    val cliValue: String,
    val displayName: String,
    val summary: String,
) {
    PLAN(
        cliValue = "plan",
        displayName = "Plan",
        summary = "只读规划：仅分析与起草方案，不修改文件或执行命令",
    ),
    REQUEST_REVIEW(
        cliValue = "request-review",
        displayName = "Request Review",
        summary = "逐项审批：文件修改与命令执行均需确认（默认）",
    ),
    ACCEPT_EDITS(
        cliValue = "accept-edits",
        displayName = "Accept Edits",
        summary = "自动改文件：自动批准文件编辑，命令执行仍需审批",
    ),
    AUTO(
        cliValue = "auto",
        displayName = "Auto",
        summary = "沙箱自动放行：在隔离沙箱内自动放行操作",
    );

    companion object {
        fun fromLegacy(mode: AgyPermissionMode): HarnessPermissionMode = when (mode) {
            AgyPermissionMode.STRICT -> PLAN
            AgyPermissionMode.REQUEST_REVIEW -> REQUEST_REVIEW
            AgyPermissionMode.PROCEED_IN_SANDBOX -> AUTO
        }

        fun fromExecutionMode(mode: ExecutionMode): HarnessPermissionMode = when (mode) {
            ExecutionMode.PLAN -> PLAN
            ExecutionMode.REQUEST_REVIEW -> REQUEST_REVIEW
            ExecutionMode.ACCEPT_EDITS -> ACCEPT_EDITS
        }

        fun fromCliValue(raw: String?): HarnessPermissionMode? {
            val normalized = raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
            return entries.firstOrNull {
                it.cliValue.equals(normalized, ignoreCase = true) ||
                    it.name.equals(normalized, ignoreCase = true)
            }
        }
    }
}

/**
 * Aggregated model family entry decoupled from reasoning effort variants.
 */
data class ModelFamilyEntry(
    val familyId: String,
    val displayName: String,
    val supportedEfforts: List<ReasoningEffort>,
    val defaultEffort: ReasoningEffort?,
    val contextWindowTokens: Long,
    val availableModelIds: List<String> = emptyList(),
)

/**
 * Decomposed representation of a raw `agy models` identifier.
 */
data class ParsedModelId(
    val rawId: String,
    val familyId: String,
    val displayName: String,
    val effort: ReasoningEffort?,
    val contextWindowTokens: Long,
)

/**
 * Metadata for a single file or directory snapshot stored inside `<workspaceRoot>/.agy-trash/<batchId>/`.
 */
data class TrashFileRecord(
    val relativePath: String,
    val sizeBytes: Long,
    val isDirectory: Boolean = false,
    val deletedAtEpochMs: Long,
    val reason: String = "",
)

/**
 * Manifest persisted as `<workspaceRoot>/.agy-trash/<batchId>/manifest.json`.
 */
data class TrashBatchManifest(
    val batchId: String,
    val createdAtEpochMs: Long,
    val reason: String = "",
    val entries: List<TrashFileRecord>,
) {
    val totalBytes: Long
        get() = entries.sumOf { it.sizeBytes }
}

/**
 * Result returned after successfully restoring a workspace trash batch.
 */
data class TrashUndoResult(
    val batchId: String,
    val restoredPaths: List<String>,
)

/**
 * Workspace anti-accidental-delete trash manager contract (`.agy-trash`).
 */
interface WorkspaceTrashStore {
    suspend fun snapshotBeforeDelete(
        workspaceRoot: String,
        relativePaths: List<String>,
        reason: String = "",
    ): Result<TrashBatchManifest>

    suspend fun snapshotBeforeOverwrite(
        workspaceRoot: String,
        relativePath: String,
        reason: String = "overwrite",
    ): Result<TrashBatchManifest?>

    suspend fun listBatches(workspaceRoot: String): Result<List<TrashBatchManifest>>

    suspend fun undoBatch(workspaceRoot: String, batchId: String): Result<TrashUndoResult>

    suspend fun purgeOldBatches(workspaceRoot: String, keepLatest: Int = 20): Result<Int>
}

/**
 * Capability badge metadata aligned with `azwosile/agy-market` `CAPABILITY_BADGE_SPECS`.
 */
data class MarketCapabilityBadge(
    val id: String,
    val labelZh: String,
    val labelEn: String,
    val descriptionZh: String = "",
    val descriptionEn: String = "",
    val tone: String = "neutral",
    val isPrivileged: Boolean = false,
)

/**
 * A community plugin entry parsed from the `azwosile/agy-market-catalog` `index.json` feed.
 */
data class MarketPluginEntry(
    val id: String,
    val slug: String,
    val scopedName: String? = null,
    val displayName: String,
    val descriptionZh: String = "",
    val descriptionEn: String = "",
    val version: String,
    val author: String = "",
    val repositoryUrl: String = "",
    val pluginRoot: String = ".",
    val tarballUrl: String = "",
    val sha256: String? = null,
    val sizeBytes: Long = 0L,
    val iconUrl: String? = null,
    val categories: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val platforms: List<String> = emptyList(),
    val badges: List<String> = emptyList(),
    val parsedBadges: List<MarketCapabilityBadge> = emptyList(),
    val rulesEstimatedTokens: Int = 0,
    val stars: Int = 0,
    val rankingScore: Double = 0.0,
    val updatedAt: String? = null,
    val status: String? = null,
    val isInstalled: Boolean = false,
    val isEnabled: Boolean = false,
    val installedVersion: String? = null,
) {
    fun localizedDescription(preferZh: Boolean = true): String =
        if (preferZh) descriptionZh.ifBlank { descriptionEn } else descriptionEn.ifBlank { descriptionZh }
}

enum class MarketCatalogSource {
    NONE,
    PRIMARY_CDN,
    FALLBACK_RAW_GITHUB,
    OFFLINE_CACHE,
}

/**
 * Reactive state snapshot of the AGY Market catalog feed.
 */
data class MarketCatalogState(
    val isLoading: Boolean = false,
    val plugins: List<MarketPluginEntry> = emptyList(),
    val categories: List<String> = emptyList(),
    val catalogVersion: String? = null,
    val generatedAt: String? = null,
    val source: MarketCatalogSource = MarketCatalogSource.NONE,
    val lastUpdatedEpochMs: Long? = null,
    val errorMessage: String? = null,
    val isOfflineFallback: Boolean = false,
)

/**
 * Client service for browsing, searching, and installing plugins from `azwosile/agy-market-catalog`.
 */
interface AgyMarketService {
    val catalogState: StateFlow<MarketCatalogState>

    suspend fun fetchCatalog(
        forceRefresh: Boolean = false,
        proxyUrl: String? = null,
    ): Result<MarketCatalogState>

    fun searchPlugins(
        query: String = "",
        category: String? = null,
        plugins: List<MarketPluginEntry> = catalogState.value.plugins,
    ): List<MarketPluginEntry>

    suspend fun installMarketPlugin(
        entry: MarketPluginEntry,
        proxyUrl: String? = null,
    ): Result<AgyPluginInfo>
}
