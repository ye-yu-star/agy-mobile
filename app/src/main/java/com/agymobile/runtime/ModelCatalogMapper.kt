package com.agymobile.runtime

import com.agymobile.contract.ModelFamilyEntry
import com.agymobile.contract.ParsedModelId
import com.agymobile.contract.ReasoningEffort
import java.util.Locale
import kotlin.math.abs

/**
 * Pure model catalog mapper that aggregates raw `agy models` IDs into clean element/series display
 * names (`Neon`, `Carbon`, `Hydrogen`, `Opus 5.5`, `Sonnet 5.5`, `Orchestrator`), decouples
 * reasoning effort selection from raw IDs, prevents `--model` / `--effort` CLI conflicts, and
 * supplies exact context window capacities.
 */
object ModelCatalogMapper {

    const val CONTEXT_WINDOW_1M: Long = 1_000_000L
    const val CONTEXT_WINDOW_200K: Long = 200_000L

    private data class FamilySpec(
        val familyId: String,
        val displayName: String,
        val supportedEfforts: List<ReasoningEffort>,
        val defaultEffort: ReasoningEffort?,
        val contextWindowTokens: Long,
        val sortOrder: Int,
        val isPrefixFamily: Boolean = false,
    )

    private val KNOWN_SPECS: List<FamilySpec> = listOf(
        FamilySpec(
            familyId = "gemini-4-neon",
            displayName = "Neon",
            supportedEfforts = listOf(
                ReasoningEffort.LOW,
                ReasoningEffort.MEDIUM,
                ReasoningEffort.HIGH,
                ReasoningEffort.XHIGH,
            ),
            defaultEffort = ReasoningEffort.MEDIUM,
            contextWindowTokens = CONTEXT_WINDOW_1M,
            sortOrder = 0,
        ),
        FamilySpec(
            familyId = "gemini-4-carbon",
            displayName = "Carbon",
            supportedEfforts = listOf(
                ReasoningEffort.LOW,
                ReasoningEffort.MEDIUM,
                ReasoningEffort.HIGH,
            ),
            defaultEffort = ReasoningEffort.MEDIUM,
            contextWindowTokens = CONTEXT_WINDOW_1M,
            sortOrder = 1,
        ),
        FamilySpec(
            familyId = "gemini-4-hydrogen",
            displayName = "Hydrogen",
            supportedEfforts = listOf(
                ReasoningEffort.LOW,
                ReasoningEffort.MEDIUM,
                ReasoningEffort.HIGH,
                ReasoningEffort.XHIGH,
            ),
            defaultEffort = ReasoningEffort.HIGH,
            contextWindowTokens = CONTEXT_WINDOW_1M,
            sortOrder = 2,
        ),
        FamilySpec(
            familyId = "claude-opus-5-5",
            displayName = "Opus 5.5",
            supportedEfforts = listOf(
                ReasoningEffort.LOW,
                ReasoningEffort.MEDIUM,
                ReasoningEffort.HIGH,
            ),
            defaultEffort = ReasoningEffort.HIGH,
            contextWindowTokens = CONTEXT_WINDOW_200K,
            sortOrder = 3,
        ),
        FamilySpec(
            familyId = "claude-sonnet-5-5",
            displayName = "Sonnet 5.5",
            supportedEfforts = listOf(
                ReasoningEffort.LOW,
                ReasoningEffort.MEDIUM,
                ReasoningEffort.HIGH,
            ),
            defaultEffort = ReasoningEffort.MEDIUM,
            contextWindowTokens = CONTEXT_WINDOW_200K,
            sortOrder = 4,
        ),
        FamilySpec(
            familyId = "gemini-pro-orchestrator",
            displayName = "Orchestrator",
            supportedEfforts = emptyList(),
            defaultEffort = null,
            contextWindowTokens = CONTEXT_WINDOW_1M,
            sortOrder = 5,
            isPrefixFamily = true,
        ),
    )

    private val SPEC_BY_FAMILY_ID: Map<String, FamilySpec> =
        KNOWN_SPECS.associateBy { it.familyId }

    private val SPEC_BY_DISPLAY_NAME: Map<String, FamilySpec> =
        KNOWN_SPECS.associateBy { it.displayName.lowercase(Locale.US) }

    /**
     * Ordered longest-suffix-first so `-xhigh` always matches before `-high`.
     */
    private val EFFORT_SUFFIXES: List<Pair<String, ReasoningEffort>> = listOf(
        "-xhigh" to ReasoningEffort.XHIGH,
        "-medium" to ReasoningEffort.MEDIUM,
        "-high" to ReasoningEffort.HIGH,
        "-low" to ReasoningEffort.LOW,
        "-max" to ReasoningEffort.MAX,
    )

    private val EFFORT_RANK: Map<ReasoningEffort, Int> = mapOf(
        ReasoningEffort.LOW to 0,
        ReasoningEffort.MEDIUM to 1,
        ReasoningEffort.HIGH to 2,
        ReasoningEffort.XHIGH to 3,
        ReasoningEffort.MAX to 4,
    )

    /**
     * Returns the clean element/series display name for any raw model ID, family ID, or display name.
     */
    fun displayNameForModelId(id: String): String {
        val trimmed = id.trim()
        if (trimmed.isEmpty()) return ""
        val (familyId, _) = extractFamilyAndEffort(trimmed)
        SPEC_BY_FAMILY_ID[familyId]?.let { return it.displayName }
        return familyId
    }

    /**
     * Extracts `(canonicalFamilyId, effort)` from a raw model ID, family ID, or display name.
     */
    fun extractFamilyAndEffort(id: String): Pair<String, ReasoningEffort?> {
        val trimmed = id.trim()
        if (trimmed.isEmpty()) return "" to null
        val lower = trimmed.lowercase(Locale.US)

        // Direct display-name lookup (e.g. "Neon", "Opus 5.5", "Orchestrator").
        SPEC_BY_DISPLAY_NAME[lower]?.let { spec ->
            return spec.familyId to null
        }

        // Prefix families such as `gemini-pro-orchestrator*`.
        for (spec in KNOWN_SPECS) {
            if (spec.isPrefixFamily && lower.startsWith(spec.familyId)) {
                val remainder = lower.removePrefix(spec.familyId)
                val parsedEffort = EFFORT_SUFFIXES.firstOrNull { (suffix, _) ->
                    remainder.endsWith(suffix)
                }?.second
                return spec.familyId to parsedEffort
            }
        }

        // Standard `-<effort>` suffix extraction (`-xhigh` checked before `-high`).
        val matchedSuffix = EFFORT_SUFFIXES.firstOrNull { (suffix, _) ->
            lower.endsWith(suffix) && lower.length > suffix.length
        }
        val baseFamily = if (matchedSuffix != null) {
            lower.removeSuffix(matchedSuffix.first)
        } else {
            lower
        }
        val effort = matchedSuffix?.second
        return baseFamily to effort
    }

    /**
     * Parses a raw model ID into a structured [ParsedModelId].
     */
    fun parseModelId(id: String): ParsedModelId {
        val (familyId, effort) = extractFamilyAndEffort(id)
        return ParsedModelId(
            rawId = id.trim(),
            familyId = familyId,
            displayName = displayNameForModelId(id),
            effort = effort,
            contextWindowTokens = contextWindowForModel(id),
        )
    }

    /**
     * Resolves a concrete `agy` model ID for the requested [family] (accepts canonical family ID,
     * display name like `"Neon"` / `"Opus 5.5"`, or any raw model ID) and [effort], honoring
     * [availableIds] when provided and clamping unsupported efforts so `--model` and `--effort`
     * never conflict.
     */
    fun resolveModelId(
        family: String,
        effort: ReasoningEffort?,
        availableIds: Collection<String> = emptyList(),
    ): String {
        val trimmedFamily = family.trim()
        if (trimmedFamily.isEmpty()) return ""

        val (canonicalFamily, inlineEffort) = extractFamilyAndEffort(trimmedFamily)
        val spec = SPEC_BY_FAMILY_ID[canonicalFamily]
        val requestedEffort = effort ?: inlineEffort
        val effectiveEffort = clampEffort(requestedEffort, spec)

        val cleanedAvailable = availableIds
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

        if (cleanedAvailable.isNotEmpty()) {
            val familyMatches = cleanedAvailable.filter { candidate ->
                extractFamilyAndEffort(candidate).first == canonicalFamily
            }
            if (familyMatches.isNotEmpty()) {
                // 1) Exact match with effective effort suffix.
                if (effectiveEffort != null) {
                    val exactWithEffort = familyMatches.firstOrNull { candidate ->
                        extractFamilyAndEffort(candidate).second == effectiveEffort
                    }
                    if (exactWithEffort != null) return exactWithEffort
                }

                // 2) Exact unsuffixed match when no effort is required or requested.
                if (effectiveEffort == null || spec?.isPrefixFamily == true) {
                    val exactBase = familyMatches.firstOrNull { candidate ->
                        candidate.equals(canonicalFamily, ignoreCase = true)
                    } ?: familyMatches.firstOrNull { candidate ->
                        extractFamilyAndEffort(candidate).second == null
                    }
                    if (exactBase != null) return exactBase
                }

                // 3) Nearest available effort in the same family.
                val targetRank = EFFORT_RANK[effectiveEffort ?: spec?.defaultEffort ?: ReasoningEffort.MEDIUM] ?: 1
                val nearest = familyMatches.minWithOrNull(
                    compareBy<String>(
                        { candidate ->
                            val candidateEffort = extractFamilyAndEffort(candidate).second
                            if (candidateEffort == null) Int.MAX_VALUE / 2
                            else abs((EFFORT_RANK[candidateEffort] ?: 1) - targetRank)
                        },
                        { candidate ->
                            val candidateEffort = extractFamilyAndEffort(candidate).second
                            EFFORT_RANK[candidateEffort] ?: Int.MAX_VALUE
                        },
                    ),
                )
                if (nearest != null) return nearest
            }
        }

        // Fallback synthesis when `availableIds` is empty or does not list the family.
        if (spec != null) {
            if (spec.isPrefixFamily) {
                return if (trimmedFamily.lowercase(Locale.US).startsWith(spec.familyId)) {
                    trimmedFamily
                } else {
                    spec.familyId
                }
            }
            val chosenEffort = effectiveEffort ?: spec.defaultEffort
            return if (chosenEffort != null) {
                "${spec.familyId}-${chosenEffort.cliValue}"
            } else {
                spec.familyId
            }
        }

        return if (requestedEffort != null && !hasEffortSuffix(trimmedFamily)) {
            "$canonicalFamily-${requestedEffort.cliValue}"
        } else {
            trimmedFamily
        }
    }

    /**
     * Resolves `(modelFlag, effortFlag)` for CLI invocation, guaranteeing that `effortFlag` is
     * always `null` whenever `modelFlag` already encodes an effort suffix (eliminating any
     * `--model` / `--effort` conflict).
     */
    fun resolveCliModelAndEffort(
        familyOrModelId: String,
        effort: ReasoningEffort?,
        availableIds: Collection<String> = emptyList(),
    ): Pair<String, ReasoningEffort?> {
        val resolvedModel = resolveModelId(familyOrModelId, effort, availableIds)
        val encodedEffort = extractFamilyAndEffort(resolvedModel).second
        val cliEffort = if (encodedEffort != null) null else effort
        return resolvedModel to cliEffort
    }

    /**
     * Returns the context window capacity (in tokens) for a model ID, family ID, or display name.
     */
    fun contextWindowForModel(id: String): Long {
        val trimmed = id.trim()
        if (trimmed.isEmpty()) return CONTEXT_WINDOW_200K
        val (familyId, _) = extractFamilyAndEffort(trimmed)
        SPEC_BY_FAMILY_ID[familyId]?.let { return it.contextWindowTokens }

        val lower = familyId.lowercase(Locale.US)
        return when {
            lower.startsWith("gemini-") -> CONTEXT_WINDOW_1M
            lower.startsWith("claude-") -> CONTEXT_WINDOW_200K
            else -> CONTEXT_WINDOW_200K
        }
    }

    /**
     * Returns the supported reasoning efforts for a model ID, family ID, or display name.
     */
    fun supportedEffortsForModel(
        idOrFamily: String,
        availableIds: Collection<String> = emptyList(),
    ): List<ReasoningEffort> {
        val (familyId, _) = extractFamilyAndEffort(idOrFamily)
        val spec = SPEC_BY_FAMILY_ID[familyId]

        val fromAvailable = availableIds
            .map { it.trim() }
            .filter { it.isNotEmpty() && extractFamilyAndEffort(it).first == familyId }
            .mapNotNull { extractFamilyAndEffort(it).second }
            .distinct()
            .sortedBy { EFFORT_RANK[it] ?: Int.MAX_VALUE }

        if (fromAvailable.isNotEmpty()) {
            return if (spec != null && spec.supportedEfforts.isNotEmpty()) {
                fromAvailable.filter { it in spec.supportedEfforts }.ifEmpty { fromAvailable }
            } else {
                fromAvailable
            }
        }
        return spec?.supportedEfforts.orEmpty()
    }

    /**
     * Aggregates raw `agy models` IDs into clean, deduplicated [ModelFamilyEntry] items sorted in
     * curated display order.
     */
    fun buildCatalog(availableIds: Collection<String>): List<ModelFamilyEntry> {
        val grouped = LinkedHashMap<String, MutableList<String>>()
        for (raw in availableIds) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) continue
            val (familyId, _) = extractFamilyAndEffort(trimmed)
            val list = grouped.getOrPut(familyId) { mutableListOf() }
            if (trimmed !in list) {
                list.add(trimmed)
            }
        }

        return grouped.entries.map { (familyId, ids) ->
            val spec = SPEC_BY_FAMILY_ID[familyId]
            val efforts = supportedEffortsForModel(familyId, ids)
            val defaultEffort = when {
                spec?.defaultEffort != null && (efforts.isEmpty() || spec.defaultEffort in efforts) ->
                    spec.defaultEffort
                efforts.isNotEmpty() -> efforts.first()
                else -> null
            }
            ModelFamilyEntry(
                familyId = familyId,
                displayName = spec?.displayName ?: familyId,
                supportedEfforts = efforts,
                defaultEffort = defaultEffort,
                contextWindowTokens = contextWindowForModel(familyId),
                availableModelIds = ids,
            )
        }.sortedWith(
            compareBy<ModelFamilyEntry>(
                { SPEC_BY_FAMILY_ID[it.familyId]?.sortOrder ?: Int.MAX_VALUE },
                { it.displayName.lowercase(Locale.US) },
            ),
        )
    }

    /**
     * Returns the built-in catalog families when no dynamic `agy models` list has been fetched yet.
     */
    fun defaultCatalog(): List<ModelFamilyEntry> = KNOWN_SPECS.map { spec ->
        val ids = if (spec.supportedEfforts.isEmpty()) {
            listOf(spec.familyId)
        } else {
            spec.supportedEfforts.map { "${spec.familyId}-${it.cliValue}" }
        }
        ModelFamilyEntry(
            familyId = spec.familyId,
            displayName = spec.displayName,
            supportedEfforts = spec.supportedEfforts,
            defaultEffort = spec.defaultEffort,
            contextWindowTokens = spec.contextWindowTokens,
            availableModelIds = ids,
        )
    }

    fun hasEffortSuffix(modelId: String): Boolean {
        val lower = modelId.trim().lowercase(Locale.US)
        return EFFORT_SUFFIXES.any { (suffix, _) -> lower.endsWith(suffix) && lower.length > suffix.length }
    }

    private fun clampEffort(
        requested: ReasoningEffort?,
        spec: FamilySpec?,
    ): ReasoningEffort? {
        if (spec == null) return requested
        if (spec.supportedEfforts.isEmpty()) return null
        if (requested == null) return spec.defaultEffort
        if (requested in spec.supportedEfforts) return requested

        val requestedRank = EFFORT_RANK[requested] ?: return spec.defaultEffort
        val sortedSupported = spec.supportedEfforts.sortedBy { EFFORT_RANK[it] ?: Int.MAX_VALUE }
        // Prefer nearest lower supported effort (e.g. XHIGH/MAX -> HIGH), or lowest if below min.
        return sortedSupported.lastOrNull { (EFFORT_RANK[it] ?: 0) <= requestedRank }
            ?: sortedSupported.first()
    }
}
