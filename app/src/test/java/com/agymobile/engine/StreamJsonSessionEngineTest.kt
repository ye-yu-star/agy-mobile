package com.agymobile.engine

import com.agymobile.contract.AgyLaunchMode
import com.agymobile.contract.AgyProcessConfig
import com.agymobile.contract.ForegroundServiceState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StreamJsonSessionEngineTest {

    private var clock = 1_000L
    private var idSeq = 0

    private fun testConfig(conversationId: String? = null): AgyProcessConfig = AgyProcessConfig(
        workspaceRoot = "/data/user/0/com.agymobile/files/ws/demo",
        homeDir = "/data/user/0/com.agymobile/files/agy-home",
        tmpDir = "/data/user/0/com.agymobile/cache/agy-tmp",
        model = "gemini-4-hydrogen-high",
        conversationId = conversationId,
    )

    private fun newEngine(
        processManager: FakeAgyProcessManager,
        fgController: FakeForegroundServiceController = FakeForegroundServiceController(),
        scope: CoroutineScope,
    ): StreamJsonSessionEngine = StreamJsonSessionEngine(
        processManager = processManager,
        scope = scope,
        foregroundServiceController = fgController,
        clockMs = { clock++ },
        idGenerator = { "id-${++idSeq}" },
    )

    @Test
    fun `assembles multi-turn stream-json text_delta thinking tool_info and token metrics`() = runTest {
        val process = FakeAgyProcessManager()
        val fg = FakeForegroundServiceController()
        val engine = newEngine(process, fg, backgroundScope)

        val events = mutableListOf<StreamSessionEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            engine.events.collect { events.add(it) }
        }

        assertTrue(engine.startSession(testConfig()).isSuccess)
        runCurrent()
        assertEquals(SessionPhase.ACTIVE_IDLE, engine.state.value.phase)
        assertEquals(ForegroundServiceState.ActiveIdle, fg.serviceState.value)

        // Turn 1
        val turn1Id = engine.sendPrompt("Reply with apple").getOrThrow()
        runCurrent()
        assertEquals(1, process.writtenStdinLines.size)
        assertEquals(SessionPhase.STREAMING, engine.state.value.phase)
        assertTrue(fg.serviceState.value is ForegroundServiceState.StreamingTurn)

        process.emitStdout(
            """{"event":"init","conversation_id":"conv-9ec5","init":{"cwd":"/data/user/0/com.agymobile/files/ws/demo","tools":["run_command"],"permission_mode":"request-review","model":"gemini-4-hydrogen-high"}}""",
        )
        process.emitStdout(
            """{"event":"step_update","step_update":{"conversation_id":"conv-9ec5","step_index":0,"state":"DONE","step_type":"user_input"}}""",
        )
        process.emitStdout(
            """{"event":"step_update","step_update":{"conversation_id":"conv-9ec5","step_index":1,"state":"ACTIVE","step_type":"thinking","text_delta":"Checking "}}""",
        )
        process.emitStdout(
            """{"event":"step_update","step_update":{"conversation_id":"conv-9ec5","step_index":1,"state":"DONE","step_type":"thinking","text_delta":"workspace"}}""",
        )
        process.emitStdout(
            """{"event":"step_update","step_update":{"conversation_id":"conv-9ec5","step_index":2,"state":"ACTIVE","step_type":"tool","tool_name":"run_command","tool_info":{"name":"run_command","parameters":{"CommandLine":"echo ok"}}}}""",
        )
        process.emitStdout(
            """{"event":"step_update","step_update":{"conversation_id":"conv-9ec5","step_index":2,"state":"DONE","step_type":"tool","tool_name":"run_command","duration_seconds":0.05,"tool_info":{"name":"run_command","parameters":{"CommandLine":"echo ok"},"output":"ok\n"}}}""",
        )
        process.emitStdout(
            """{"event":"step_update","step_update":{"conversation_id":"conv-9ec5","step_index":3,"state":"ACTIVE","step_type":"agent_response","text_delta":"app"}}""",
        )
        process.emitStdout(
            """{"event":"step_update","step_update":{"conversation_id":"conv-9ec5","step_index":3,"state":"DONE","step_type":"agent_response","text_delta":"le\n","usage":{"input_tokens":30384,"output_tokens":4,"thinking_tokens":128,"cache_read_tokens":0,"total_tokens":30388}}}""",
        )
        runCurrent()

        // Verify live in-flight state before Result arrives
        val inFlight = requireNotNull(engine.state.value.activeTurn)
        assertEquals("conv-9ec5", engine.currentConversationId)
        assertEquals("Checking workspace", inFlight.thinkingText)
        assertEquals("apple\n", inFlight.assistantText)
        assertEquals(1, inFlight.toolCalls.size)
        assertEquals(ToolCallStatus.SUCCEEDED, inFlight.toolCalls.single().status)
        assertEquals("ok\n", inFlight.toolCalls.single().output)

        process.emitStdout(
            """{"event":"result","result":{"conversation_id":"conv-9ec5","status":"SUCCESS","response":"apple\n","duration_seconds":1.42,"num_turns":1,"usage":{"input_tokens":30384,"output_tokens":4,"thinking_tokens":128,"cache_read_tokens":0,"total_tokens":30388}}}""",
        )
        runCurrent()

        assertEquals(SessionPhase.ACTIVE_IDLE, engine.state.value.phase)
        assertNull(engine.state.value.activeTurn)
        assertEquals(1, engine.state.value.turns.size)
        val completed1 = engine.awaitTurnCompletion(turn1Id).getOrThrow()
        assertEquals(TurnStatus.COMPLETED, completed1.status)
        assertEquals("apple\n", completed1.assistantText)
        assertEquals(0.0, completed1.tokenMetrics!!.turnCacheHitRate, 1e-9)

        // Turn 2 (high cache hit rate)
        engine.sendPrompt("Again").getOrThrow()
        runCurrent()
        process.emitStdout(
            """{"event":"step_update","step_update":{"conversation_id":"conv-9ec5","step_index":4,"state":"DONE","step_type":"agent_response","text_delta":"apple\n","usage":{"input_tokens":278,"output_tokens":4,"thinking_tokens":0,"cache_read_tokens":30214,"total_tokens":282}}}""",
        )
        process.emitStdout(
            """{"event":"result","result":{"conversation_id":"conv-9ec5","status":"SUCCESS","response":"apple\n","duration_seconds":0.9,"num_turns":2,"usage":{"input_tokens":30662,"output_tokens":8,"thinking_tokens":128,"cache_read_tokens":30214,"total_tokens":30670}}}""",
        )
        runCurrent()

        assertEquals(2, engine.state.value.turns.size)
        val turn2Metrics = engine.state.value.tokenUsage.lastTurnMetrics!!
        assertEquals(278L, turn2Metrics.turnDelta.inputTokens)
        assertEquals(30_214L, turn2Metrics.turnDelta.cacheReadTokens)
        assertEquals(30_214.0 / 30_492.0, turn2Metrics.turnCacheHitRate, 1e-6)
        assertTrue(events.any { it is StreamSessionEvent.SessionInitialized })
        assertTrue(events.any { it is StreamSessionEvent.TurnCompleted })

        assertEquals(0, engine.stopSession().getOrThrow())
        assertEquals(SessionPhase.ENDED, engine.state.value.phase)
        assertEquals(ForegroundServiceState.Stopped, fg.serviceState.value)
    }

    @Test
    fun `asynchronous FIFO input queue dispatches second prompt only after first turn result`() = runTest {
        val process = FakeAgyProcessManager()
        val engine = newEngine(process, scope = backgroundScope)
        engine.startSession(testConfig()).getOrThrow()
        runCurrent()

        val q1 = engine.enqueuePrompt("First prompt").getOrThrow()
        val q2 = engine.enqueuePrompt("Second prompt").getOrThrow()
        runCurrent()

        // Only First prompt written to stdin; Second sits in queuedPrompts
        assertEquals(1, process.writtenStdinLines.size)
        assertTrue(process.writtenStdinLines[0].contains("First prompt"))
        assertEquals(q1, engine.state.value.activeTurn?.turnId)
        assertEquals(listOf(q2), engine.state.value.queuedPrompts.map { it.queueId })
        assertEquals("Second prompt", engine.state.value.queuedPrompts.single().displayText)

        // Complete Turn 1 -> Turn 2 automatically dequeues and writes to stdin
        process.emitStdout(
            """{"event":"result","result":{"conversation_id":"conv-fifo","status":"SUCCESS","response":"one","num_turns":1,"usage":{"input_tokens":10,"output_tokens":2,"total_tokens":12}}}""",
        )
        runCurrent()

        assertEquals(2, process.writtenStdinLines.size)
        assertTrue(process.writtenStdinLines[1].contains("Second prompt"))
        assertEquals(q2, engine.state.value.activeTurn?.turnId)
        assertTrue(engine.state.value.queuedPrompts.isEmpty())

        process.emitStdout(
            """{"event":"result","result":{"conversation_id":"conv-fifo","status":"SUCCESS","response":"two","num_turns":2,"usage":{"input_tokens":20,"output_tokens":4,"total_tokens":24}}}""",
        )
        runCurrent()
        assertEquals(2, engine.state.value.turns.size)
        assertEquals("one", engine.state.value.turns[0].assistantText)
        assertEquals("two", engine.state.value.turns[1].assistantText)
    }

    @Test
    fun `tolerates blank lines malformed JSON unknown events error events and stderr without crashing stream`() = runTest {
        val process = FakeAgyProcessManager()
        val engine = newEngine(process, scope = backgroundScope)
        val events = mutableListOf<StreamSessionEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            engine.events.collect { events.add(it) }
        }

        engine.startSession(testConfig()).getOrThrow()
        runCurrent()
        engine.sendPrompt("Test resilience").getOrThrow()
        runCurrent()

        process.emitStderr("warning: experimental flag")
        process.emitStdout("")
        process.emitStdout("   ")
        process.emitStdout("{broken-ndjson")
        process.emitStdout("""{"event":"future_telemetry","meta":{"ok":true}}""")
        process.emitStdout("""{"event":"error","message":"Transient upstream warning"}""")
        process.emitStdout(
            """{"event":"step_update","step_update":{"conversation_id":"conv-err","step_index":1,"state":"DONE","step_type":"agent_response","text_delta":"Recovered"}}""",
        )
        process.emitStdout(
            """{"event":"result","result":{"conversation_id":"conv-err","status":"SUCCESS","response":"Recovered","num_turns":1,"usage":{"input_tokens":50,"output_tokens":5,"total_tokens":55}}}""",
        )
        runCurrent()

        val state = engine.state.value
        assertEquals(SessionPhase.ACTIVE_IDLE, state.phase)
        assertEquals(1, state.parseErrorCount)
        assertEquals(2, state.unknownEventCount)
        assertEquals(listOf("warning: experimental flag"), state.stderrTail)
        assertEquals("Recovered", state.turns.single().assistantText)
        assertTrue(events.any { it is StreamSessionEvent.MalformedOutputLine })
        assertTrue(events.any { it is StreamSessionEvent.UnknownOutputEvent && it.eventType == "future_telemetry" })
        assertTrue(events.any { it is StreamSessionEvent.StreamErrorEvent && it.message == "Transient upstream warning" })
        assertTrue(events.any { it is StreamSessionEvent.StderrReceived })
    }

    @Test
    fun `blocks local slash commands on stream-json stdin and supports text blocks plus runOneShotCommand`() = runTest {
        val process = FakeAgyProcessManager()
        val engine = newEngine(process, scope = backgroundScope)
        engine.startSession(testConfig()).getOrThrow()
        runCurrent()

        assertTrue(engine.enqueuePrompt("   ").isFailure)
        assertTrue(engine.enqueuePrompt("/usage").isFailure)
        assertTrue(engine.enqueuePrompt("/model gemini-4-hydrogen-high").isFailure)
        assertTrue(engine.sendPrompt("/clear").isFailure)
        assertTrue(process.writtenStdinLines.isEmpty())

        // File paths beginning with '/' are normal prompts, not slash commands
        engine.sendPrompt("/data/user/0/ws/main.kt please inspect").getOrThrow()
        runCurrent()
        assertEquals(1, process.writtenStdinLines.size)

        // Complete Turn 1 before testing text blocks
        process.emitStdout(
            """{"event":"result","result":{"conversation_id":"c1","status":"SUCCESS","response":"inspected","num_turns":1}}""",
        )
        runCurrent()

        engine.enqueueTextBlocks(listOf("Line A", "Line B")).getOrThrow()
        runCurrent()
        assertEquals(2, process.writtenStdinLines.size)
        val parsedBlocks = Json.parseToJsonElement(process.writtenStdinLines[1]).jsonObject
        val contentArr = parsedBlocks["message"]!!.jsonObject["content"]!!.jsonArray
        assertEquals("text", contentArr[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("Line B", contentArr[1].jsonObject["text"]!!.jsonPrimitive.content)

        val oneShotOut = engine.runOneShotCommand(listOf("-p", "/usage", "--output-format", "json")).getOrThrow()
        assertEquals("""{"ok":true}""", oneShotOut)
        assertEquals(1, process.oneShotInvocations.size)
    }

    @Test
    fun `interruptCurrentTurn clears queued prompts reconciles late result and allows next turn`() = runTest {
        val process = FakeAgyProcessManager()
        val fg = FakeForegroundServiceController()
        val engine = newEngine(process, fg, backgroundScope)
        engine.startSession(testConfig()).getOrThrow()
        runCurrent()

        val turn1Id = engine.sendPrompt("Long task").getOrThrow()
        val queuedId = engine.enqueuePrompt("Should be cleared").getOrThrow()
        runCurrent()

        process.emitStdout(
            """{"event":"step_update","step_update":{"conversation_id":"conv-int","step_index":1,"state":"ACTIVE","step_type":"agent_response","text_delta":"Partial answer"}}""",
        )
        runCurrent()

        engine.interruptCurrentTurn(clearPendingQueue = true).getOrThrow()
        runCurrent()

        assertEquals(1, process.interruptCount)
        assertEquals(SessionPhase.ACTIVE_IDLE, engine.state.value.phase)
        assertNull(engine.state.value.activeTurn)
        assertTrue(engine.state.value.queuedPrompts.isEmpty())
        assertEquals(ForegroundServiceState.ActiveIdle, fg.serviceState.value)

        val turn1 = engine.state.value.turns.single()
        assertEquals(turn1Id, turn1.turnId)
        assertEquals(TurnStatus.INTERRUPTED, turn1.status)
        assertEquals("Partial answer", turn1.assistantText)
        assertTrue(engine.awaitTurnCompletion(queuedId).isFailure)

        // Late result from subprocess reconciles usage onto Turn 1 rather than adding duplicate turn
        process.emitStdout(
            """{"event":"result","result":{"conversation_id":"conv-int","status":"INTERRUPTED","response":"","duration_seconds":0.7,"num_turns":1,"usage":{"input_tokens":500,"output_tokens":12,"total_tokens":512}}}""",
        )
        runCurrent()
        assertEquals(1, engine.state.value.turns.size)
        assertEquals(500L, engine.state.value.turns.single().tokenMetrics?.cumulative?.inputTokens)

        // Subsequent prompt works cleanly
        engine.sendPrompt("Next question").getOrThrow()
        runCurrent()
        assertEquals(2, process.writtenStdinLines.size)
    }

    @Test
    fun `resumes conversation_id across subprocess restarts while preserving history and cumulative tokens`() = runTest {
        val process = FakeAgyProcessManager()
        val engine = newEngine(process, scope = backgroundScope)
        val baseConfig = testConfig()

        engine.startSession(baseConfig).getOrThrow()
        runCurrent()
        engine.sendPrompt("Turn 1").getOrThrow()
        runCurrent()
        process.emitStdout(
            """{"event":"init","conversation_id":"conv-persistent-42","init":{"cwd":"/ws","tools":[]}}""",
        )
        process.emitStdout(
            """{"event":"result","result":{"conversation_id":"conv-persistent-42","status":"SUCCESS","response":"Answer 1","num_turns":1,"usage":{"input_tokens":1000,"output_tokens":50,"cache_read_tokens":0,"total_tokens":1050}}}""",
        )
        runCurrent()
        engine.stopSession().getOrThrow()

        val resumeCfg = engine.buildResumeConfig(baseConfig)
        assertEquals("conv-persistent-42", resumeCfg.conversationId)
        assertFalse(resumeCfg.continueLatest)

        engine.resumeConversation("conv-persistent-42", baseConfig).getOrThrow()
        runCurrent()
        assertEquals("conv-persistent-42", process.startedConfigs.last().conversationId)
        assertEquals(1, engine.state.value.turns.size)

        engine.sendPrompt("Turn 2").getOrThrow()
        runCurrent()
        process.emitStdout(
            """{"event":"result","result":{"conversation_id":"conv-persistent-42","status":"SUCCESS","response":"Answer 2","num_turns":2,"usage":{"input_tokens":200,"output_tokens":20,"cache_read_tokens":800,"total_tokens":220}}}""",
        )
        runCurrent()

        assertEquals(2, engine.state.value.turns.size)
        assertEquals("Answer 1", engine.state.value.turns[0].assistantText)
        assertEquals("Answer 2", engine.state.value.turns[1].assistantText)
        assertEquals(1_200L, engine.state.value.tokenUsage.committedCumulative.inputTokens)
        assertEquals(800L, engine.state.value.tokenUsage.committedCumulative.cacheReadTokens)
    }

    @Test
    fun `handles deferred Running failure and unexpected process crash without stranding callers`() = runTest {
        val process = FakeAgyProcessManager(deferRunningState = true)
        val fg = FakeForegroundServiceController()
        val engine = newEngine(process, fg, backgroundScope)

        // Rejects non-STREAM_JSON launchMode
        assertTrue(
            engine.startSession(testConfig().copy(launchMode = AgyLaunchMode.ACP_LOGIN)).isFailure,
        )

        engine.startSession(testConfig()).getOrThrow()
        runCurrent()
        assertEquals(SessionPhase.STARTING, engine.state.value.phase)

        val pendingSend = async { engine.sendPrompt("Early queued prompt") }
        runCurrent()
        assertEquals(1, engine.state.value.queuedPrompts.size)

        // Crash before process ever reaches Running
        process.emitFailed("W^X execve EACCES")
        runCurrent()

        val sendResult = pendingSend.await()
        assertTrue(sendResult.isFailure)
        assertEquals(SessionPhase.FAILED, engine.state.value.phase)
        assertTrue(engine.state.value.queuedPrompts.isEmpty())
        assertTrue(fg.stopCallCount > 0)
    }
}
