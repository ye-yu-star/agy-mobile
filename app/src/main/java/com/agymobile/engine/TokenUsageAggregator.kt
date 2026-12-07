package com.agymobile.engine

import com.agymobile.contract.ResultPayload
import com.agymobile.contract.SessionTokenAccumulator
import com.agymobile.contract.StepUpdatePayload
import com.agymobile.contract.StreamJsonCodec
import com.agymobile.contract.TokenUsage
import com.agymobile.contract.TurnUsageMetrics
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Snapshot of per-turn and cumulative session token metrics.
 *
 * Cache hit rates follow the frozen `StreamJsonModels` contract:
 * `cache_read_tokens / (input_tokens + cache_read_tokens)` with zero-denominator protection.
 */
data class TokenAggregationState(
    val committedCumulative: TokenUsage = TokenUsage.ZERO,
    val inFlightTurnUsage: TokenUsage = TokenUsage.ZERO,
    val liveCumulative: TokenUsage = TokenUsage.ZERO,
    val lastTurnMetrics: TurnUsageMetrics? = null,
    val turnHistory: List<TurnUsageMetrics> = emptyList(),
    val lastStepUsage: TokenUsage? = null,
) {
    val cumulativeCacheHitRate: Double
        get() = committedCumulative.cacheHitRate

    val cumulativeCacheHitPercent: Double
        get() = committedCumulative.cacheHitPercent

    val liveCumulativeCacheHitRate: Double
        get() = liveCumulative.cacheHitRate

    val liveCumulativeCacheHitPercent: Double
        get() = liveCumulative.cacheHitPercent

    val latestTurnDelta: TokenUsage
        get() = lastTurnMetrics?.turnDelta ?: TokenUsage.ZERO

    val latestTurnCacheHitRate: Double
        get() = lastTurnMetrics?.turnCacheHitRate ?: 0.0

    val latestTurnCacheHitPercent: Double
        get() = latestTurnDelta.cacheHitPercent

    val inFlightCacheHitRate: Double
        get() = inFlightTurnUsage.cacheHitRate

    val inFlightCacheHitPercent: Double
        get() = inFlightTurnUsage.cacheHitPercent
}

/**
 * Aggregates per-step (`step_update.usage`) and cumulative (`result.usage`) token accounting
 * for a bidirectional `stream-json` conversation, deriving accurate per-turn deltas and
 * prompt cache hit rates.
 */
class TokenUsageAggregator {
    private val lock = Any()
    private val processAccumulator = SessionTokenAccumulator()
    private var archivedCumulative: TokenUsage = TokenUsage.ZERO
    private val inFlightSteps = linkedMapOf<Int, TokenUsage>()
    private val history = mutableListOf<TurnUsageMetrics>()
    private var lastStepUsage: TokenUsage? = null

    private val _state = MutableStateFlow(TokenAggregationState())
    val state: StateFlow<TokenAggregationState> = _state.asStateFlow()

    /**
     * Parses a raw JSON `usage` object string into [TokenUsage].
     */
    fun parseUsageJson(rawUsageJson: String): Result<TokenUsage> = runCatching {
        val parsed = StreamJsonCodec.json.decodeFromString(TokenUsage.serializer(), rawUsageJson)
        sanitize(parsed)
    }

    /**
     * Records a `step_update` payload if it carries step-level `usage` metrics.
     * Repeated updates for the same `stepIndex` replace the prior entry to prevent double-counting.
     */
    fun onStepUpdate(stepUpdate: StepUpdatePayload): TokenAggregationState {
        val rawUsage = stepUpdate.usage ?: return _state.value
        val stepUsage = sanitize(rawUsage)
        return synchronized(lock) {
            inFlightSteps[stepUpdate.stepIndex] = stepUsage
            lastStepUsage = stepUsage
            publishStateLocked()
        }
    }

    /**
     * Records an authoritative turn-end `result` payload.
     *
     * Computes the per-turn delta against the prior cumulative snapshot. If a resumed subprocess
     * restarts its cumulative counter from a lower baseline, prior subprocess totals are archived
     * automatically so session totals remain monotonic.
     */
    fun onTurnResult(result: ResultPayload): TurnUsageMetrics = synchronized(lock) {
        val cumulativeUsage = sanitize(result.usage)
        val previousProcessCumulative = processAccumulator.currentCumulative()
        if (didCounterReset(cumulativeUsage, previousProcessCumulative)) {
            archivedCumulative = sumUsage(archivedCumulative, previousProcessCumulative)
            processAccumulator.reset()
        }

        val resolvedTurnNumber = if (result.numTurns > 0) {
            result.numTurns
        } else {
            history.size + 1
        }
        val processMetrics = processAccumulator.recordTurnResult(cumulativeUsage, resolvedTurnNumber)
        val totalSessionCumulative = sumUsage(archivedCumulative, processMetrics.cumulative)
        val sessionMetrics = TurnUsageMetrics(
            turnNumber = resolvedTurnNumber,
            turnDelta = processMetrics.turnDelta,
            cumulative = totalSessionCumulative,
        )

        history.add(sessionMetrics)
        inFlightSteps.clear()
        publishStateLocked()
        sessionMetrics
    }

    /**
     * Clears any uncommitted in-flight step metrics (e.g., when a turn is interrupted before `result`).
     */
    fun discardInFlightTurn(): TokenAggregationState = synchronized(lock) {
        inFlightSteps.clear()
        publishStateLocked()
    }

    /**
     * Resets all turn history and cumulative counters for a brand-new conversation.
     */
    fun reset(): TokenAggregationState = synchronized(lock) {
        processAccumulator.reset()
        archivedCumulative = TokenUsage.ZERO
        inFlightSteps.clear()
        history.clear()
        lastStepUsage = null
        val resetState = TokenAggregationState()
        _state.value = resetState
        resetState
    }

    private fun publishStateLocked(): TokenAggregationState {
        val committed = sumUsage(archivedCumulative, processAccumulator.currentCumulative())
        val inFlight = inFlightSteps.values.fold(TokenUsage.ZERO, ::sumUsage)
        val snapshot = TokenAggregationState(
            committedCumulative = committed,
            inFlightTurnUsage = inFlight,
            liveCumulative = sumUsage(committed, inFlight),
            lastTurnMetrics = history.lastOrNull(),
            turnHistory = history.toList(),
            lastStepUsage = lastStepUsage,
        )
        _state.value = snapshot
        return snapshot
    }

    private fun didCounterReset(current: TokenUsage, previous: TokenUsage): Boolean {
        return current.inputTokens < previous.inputTokens ||
            current.outputTokens < previous.outputTokens ||
            current.thinkingTokens < previous.thinkingTokens ||
            current.cacheReadTokens < previous.cacheReadTokens ||
            current.totalTokens < previous.totalTokens
    }

    private fun sanitize(usage: TokenUsage): TokenUsage = TokenUsage(
        inputTokens = usage.inputTokens.coerceAtLeast(0L),
        outputTokens = usage.outputTokens.coerceAtLeast(0L),
        thinkingTokens = usage.thinkingTokens.coerceAtLeast(0L),
        cacheReadTokens = usage.cacheReadTokens.coerceAtLeast(0L),
        totalTokens = usage.totalTokens.coerceAtLeast(0L),
    )

    private fun sumUsage(a: TokenUsage, b: TokenUsage): TokenUsage = TokenUsage(
        inputTokens = a.inputTokens + b.inputTokens,
        outputTokens = a.outputTokens + b.outputTokens,
        thinkingTokens = a.thinkingTokens + b.thinkingTokens,
        cacheReadTokens = a.cacheReadTokens + b.cacheReadTokens,
        totalTokens = a.totalTokens + b.totalTokens,
    )
}
