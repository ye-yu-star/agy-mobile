package com.agymobile.engine

import com.agymobile.contract.ResultPayload
import com.agymobile.contract.ResultStatus
import com.agymobile.contract.StepState
import com.agymobile.contract.StepUpdatePayload
import com.agymobile.contract.TokenUsage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TokenUsageAggregatorTest {

    @Test
    fun `tracks step live usage and computes per-turn deltas and cache hit rates across multi-turn session`() {
        val aggregator = TokenUsageAggregator()

        // Turn 1 active step without usage yet
        aggregator.onStepUpdate(
            StepUpdatePayload(
                conversationId = "conv-1",
                stepIndex = 1,
                state = StepState.ACTIVE,
                stepType = "agent_response",
                textDelta = "apple",
            ),
        )
        assertEquals(TokenUsage.ZERO, aggregator.state.value.liveCumulative)

        // Turn 1 DONE step with usage (no cache hits on first turn)
        val afterTurn1Step = aggregator.onStepUpdate(
            StepUpdatePayload(
                conversationId = "conv-1",
                stepIndex = 1,
                state = StepState.DONE,
                stepType = "agent_response",
                textDelta = "\n",
                usage = TokenUsage(
                    inputTokens = 30_384L,
                    outputTokens = 4L,
                    thinkingTokens = 128L,
                    cacheReadTokens = 0L,
                    totalTokens = 30_388L,
                ),
            ),
        )
        assertEquals(30_384L, afterTurn1Step.inFlightTurnUsage.inputTokens)
        assertEquals(0.0, afterTurn1Step.inFlightCacheHitRate, 1e-9)

        // Turn 1 Result commits cumulative
        val turn1Metrics = aggregator.onTurnResult(
            ResultPayload(
                conversationId = "conv-1",
                status = ResultStatus.SUCCESS,
                response = "apple\n",
                numTurns = 1,
                usage = TokenUsage(
                    inputTokens = 30_384L,
                    outputTokens = 4L,
                    thinkingTokens = 128L,
                    cacheReadTokens = 0L,
                    totalTokens = 30_388L,
                ),
            ),
        )
        assertEquals(1, turn1Metrics.turnNumber)
        assertEquals(30_384L, turn1Metrics.turnDelta.inputTokens)
        assertEquals(0.0, turn1Metrics.turnCacheHitRate, 1e-9)
        assertEquals(TokenUsage.ZERO, aggregator.state.value.inFlightTurnUsage)

        // Turn 2 step with heavy cache hit (30214 / (278 + 30214))
        val afterTurn2Step = aggregator.onStepUpdate(
            StepUpdatePayload(
                conversationId = "conv-1",
                stepIndex = 4,
                state = StepState.DONE,
                stepType = "agent_response",
                textDelta = "apple\n",
                usage = TokenUsage(
                    inputTokens = 278L,
                    outputTokens = 4L,
                    thinkingTokens = 0L,
                    cacheReadTokens = 30_214L,
                    totalTokens = 282L,
                ),
            ),
        )
        assertEquals(30_214.0 / 30_492.0, afterTurn2Step.inFlightCacheHitRate, 1e-6)
        assertEquals(30_662L, afterTurn2Step.liveCumulative.inputTokens)
        assertEquals(30_214L, afterTurn2Step.liveCumulative.cacheReadTokens)

        // Turn 2 Result commits cumulative
        val turn2Metrics = aggregator.onTurnResult(
            ResultPayload(
                conversationId = "conv-1",
                status = ResultStatus.SUCCESS,
                response = "apple\n",
                numTurns = 2,
                usage = TokenUsage(
                    inputTokens = 30_662L,
                    outputTokens = 8L,
                    thinkingTokens = 128L,
                    cacheReadTokens = 30_214L,
                    totalTokens = 30_670L,
                ),
            ),
        )
        assertEquals(2, turn2Metrics.turnNumber)
        assertEquals(278L, turn2Metrics.turnDelta.inputTokens)
        assertEquals(4L, turn2Metrics.turnDelta.outputTokens)
        assertEquals(0L, turn2Metrics.turnDelta.thinkingTokens)
        assertEquals(30_214L, turn2Metrics.turnDelta.cacheReadTokens)
        assertEquals(282L, turn2Metrics.turnDelta.totalTokens)
        assertEquals(30_214.0 / 30_492.0, turn2Metrics.turnCacheHitRate, 1e-6)

        val finalState = aggregator.state.value
        assertEquals(2, finalState.turnHistory.size)
        assertEquals(30_214.0 / (30_662.0 + 30_214.0), finalState.cumulativeCacheHitRate, 1e-6)
        assertEquals(finalState.cumulativeCacheHitRate * 100.0, finalState.cumulativeCacheHitPercent, 1e-4)
    }

    @Test
    fun `deduplicates repeated step_index updates and sums multiple steps in same turn`() {
        val aggregator = TokenUsageAggregator()

        aggregator.onStepUpdate(
            StepUpdatePayload(
                conversationId = "c1",
                stepIndex = 2,
                state = StepState.ACTIVE,
                stepType = "tool",
                usage = TokenUsage(inputTokens = 100L, outputTokens = 10L, cacheReadTokens = 100L, totalTokens = 110L),
            ),
        )
        // Same stepIndex updated when DONE -> replaces, does not double-count
        aggregator.onStepUpdate(
            StepUpdatePayload(
                conversationId = "c1",
                stepIndex = 2,
                state = StepState.DONE,
                stepType = "tool",
                usage = TokenUsage(inputTokens = 120L, outputTokens = 15L, cacheReadTokens = 180L, totalTokens = 135L),
            ),
        )
        // Second step in same turn
        val state = aggregator.onStepUpdate(
            StepUpdatePayload(
                conversationId = "c1",
                stepIndex = 3,
                state = StepState.DONE,
                stepType = "agent_response",
                usage = TokenUsage(inputTokens = 80L, outputTokens = 25L, cacheReadTokens = 420L, totalTokens = 105L),
            ),
        )

        assertEquals(200L, state.inFlightTurnUsage.inputTokens)
        assertEquals(40L, state.inFlightTurnUsage.outputTokens)
        assertEquals(600L, state.inFlightTurnUsage.cacheReadTokens)
        assertEquals(240L, state.inFlightTurnUsage.totalTokens)
        assertEquals(600.0 / 800.0, state.inFlightCacheHitRate, 1e-9)
    }

    @Test
    fun `handles zero denominators negative usage values and raw JSON parsing safely`() {
        val aggregator = TokenUsageAggregator()

        val zeroParsed = aggregator.parseUsageJson(
            """{"input_tokens":0,"output_tokens":0,"thinking_tokens":0,"cache_read_tokens":0,"total_tokens":0}""",
        ).getOrThrow()
        assertEquals(0.0, zeroParsed.cacheHitRate, 1e-9)
        assertEquals(0.0, zeroParsed.cacheHitPercent, 1e-9)

        val negativeParsed = aggregator.parseUsageJson(
            """{"input_tokens":-10,"output_tokens":-2,"cache_read_tokens":-5,"total_tokens":-12}""",
        ).getOrThrow()
        assertEquals(TokenUsage.ZERO, negativeParsed)
        assertEquals(0.0, negativeParsed.cacheHitRate, 1e-9)

        assertTrue(aggregator.parseUsageJson("{not-valid-json").isFailure)

        // All-cached prompt tokens (input_tokens = 0, cache_read_tokens = 500) -> 100% cache hit rate
        val allCached = aggregator.parseUsageJson(
            """{"input_tokens":0,"output_tokens":5,"cache_read_tokens":500,"total_tokens":5}""",
        ).getOrThrow()
        assertEquals(1.0, allCached.cacheHitRate, 1e-9)
        assertEquals(100.0, allCached.cacheHitPercent, 1e-9)
    }

    @Test
    fun `archives prior subprocess totals when resumed subprocess restarts cumulative counters`() {
        val aggregator = TokenUsageAggregator()

        aggregator.onTurnResult(
            ResultPayload(
                conversationId = "conv-resume",
                status = ResultStatus.SUCCESS,
                numTurns = 1,
                usage = TokenUsage(inputTokens = 1_000L, outputTokens = 50L, thinkingTokens = 20L, cacheReadTokens = 0L, totalTokens = 1_050L),
            ),
        )

        // New subprocess starts fresh counter (200 < 1000)
        val turn2 = aggregator.onTurnResult(
            ResultPayload(
                conversationId = "conv-resume",
                status = ResultStatus.SUCCESS,
                numTurns = 2,
                usage = TokenUsage(inputTokens = 200L, outputTokens = 20L, thinkingTokens = 10L, cacheReadTokens = 800L, totalTokens = 220L),
            ),
        )

        assertEquals(200L, turn2.turnDelta.inputTokens)
        assertEquals(800L, turn2.turnDelta.cacheReadTokens)
        assertEquals(0.8, turn2.turnCacheHitRate, 1e-9)

        assertEquals(1_200L, turn2.cumulative.inputTokens)
        assertEquals(70L, turn2.cumulative.outputTokens)
        assertEquals(30L, turn2.cumulative.thinkingTokens)
        assertEquals(800L, turn2.cumulative.cacheReadTokens)
        assertEquals(1_270L, turn2.cumulative.totalTokens)
        assertEquals(800.0 / 2_000.0, turn2.cumulativeCacheHitRate, 1e-9)
    }

    @Test
    fun `discardInFlightTurn and reset restore clean state`() {
        val aggregator = TokenUsageAggregator()

        aggregator.onStepUpdate(
            StepUpdatePayload(
                conversationId = "c1",
                stepIndex = 1,
                state = StepState.ACTIVE,
                stepType = "agent_response",
                usage = TokenUsage(inputTokens = 150L, outputTokens = 10L, totalTokens = 160L),
            ),
        )
        assertEquals(150L, aggregator.state.value.inFlightTurnUsage.inputTokens)

        val discarded = aggregator.discardInFlightTurn()
        assertEquals(TokenUsage.ZERO, discarded.inFlightTurnUsage)
        assertEquals(TokenUsage.ZERO, discarded.liveCumulative)

        aggregator.onTurnResult(
            ResultPayload(
                conversationId = "c1",
                status = ResultStatus.SUCCESS,
                numTurns = 1,
                usage = TokenUsage(inputTokens = 300L, outputTokens = 30L, totalTokens = 330L),
            ),
        )
        assertNotNull(aggregator.state.value.lastTurnMetrics)

        val resetState = aggregator.reset()
        assertEquals(TokenUsage.ZERO, resetState.committedCumulative)
        assertEquals(emptyList<Any>(), resetState.turnHistory)
        assertNull(resetState.lastTurnMetrics)
    }
}
