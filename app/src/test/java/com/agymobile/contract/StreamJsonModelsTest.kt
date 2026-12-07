package com.agymobile.contract

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamJsonModelsTest {

    @Test
    fun `parses Phase 0 multi-turn stream-json transcript and computes per-turn cache hit rate`() {
        val sampleLines = listOf(
            """{"event":"init","conversation_id":"9ec58bfd-4d67-4f5e-83a5-9d907e9c6b1f","init":{"cwd":"/data/user/0/com.agymobile/files/workspaces/demo","tools":["ask_permission","run_command","write_to_file"],"permission_mode":"request-review","model":"gemini-4-hydrogen-high"}}""",
            """{"event":"step_update","step_update":{"conversation_id":"9ec58bfd-4d67-4f5e-83a5-9d907e9c6b1f","step_index":0,"state":"DONE","step_type":"user_input"}}""",
            """{"event":"step_update","step_update":{"conversation_id":"9ec58bfd-4d67-4f5e-83a5-9d907e9c6b1f","step_index":2,"state":"ACTIVE","step_type":"agent_response","text_delta":"apple"}}""",
            """{"event":"step_update","step_update":{"conversation_id":"9ec58bfd-4d67-4f5e-83a5-9d907e9c6b1f","step_index":2,"state":"DONE","step_type":"agent_response","text_delta":"\n","duration_seconds":1.169607627,"usage":{"input_tokens":30384,"output_tokens":4,"thinking_tokens":128,"cache_read_tokens":0,"total_tokens":30388}}}""",
            """{"event":"result","result":{"conversation_id":"9ec58bfd-4d67-4f5e-83a5-9d907e9c6b1f","status":"SUCCESS","response":"apple\n","duration_seconds":1.427806958,"num_turns":1,"usage":{"input_tokens":30384,"output_tokens":4,"thinking_tokens":128,"cache_read_tokens":0,"total_tokens":30388}}}""",
            """{"event":"step_update","step_update":{"conversation_id":"9ec58bfd-4d67-4f5e-83a5-9d907e9c6b1f","step_index":3,"state":"DONE","step_type":"user_input"}}""",
            """{"event":"step_update","step_update":{"conversation_id":"9ec58bfd-4d67-4f5e-83a5-9d907e9c6b1f","step_index":4,"state":"DONE","step_type":"agent_response","text_delta":"apple\n","duration_seconds":0.895679386,"usage":{"input_tokens":278,"output_tokens":4,"thinking_tokens":0,"cache_read_tokens":30214,"total_tokens":282}}}""",
            """{"event":"result","result":{"conversation_id":"9ec58bfd-4d67-4f5e-83a5-9d907e9c6b1f","status":"SUCCESS","response":"apple\n","duration_seconds":2.548755756,"num_turns":2,"usage":{"input_tokens":30662,"output_tokens":8,"thinking_tokens":128,"cache_read_tokens":30214,"total_tokens":30670}}}""",
        )

        val events = sampleLines.map { line ->
            StreamJsonCodec.parseOutputLine(line).getOrThrow()
        }

        val initEvent = events[0] as StreamOutputEvent.Init
        assertEquals("9ec58bfd-4d67-4f5e-83a5-9d907e9c6b1f", initEvent.conversationId)
        assertEquals("/data/user/0/com.agymobile/files/workspaces/demo", initEvent.init.cwd)
        assertEquals(listOf("ask_permission", "run_command", "write_to_file"), initEvent.init.tools)
        assertEquals("request-review", initEvent.init.permissionMode)
        assertEquals("gemini-4-hydrogen-high", initEvent.init.model)

        val activeDelta = (events[2] as StreamOutputEvent.StepUpdate).stepUpdate
        assertEquals(StepState.ACTIVE, activeDelta.state)
        assertEquals("agent_response", activeDelta.stepType)
        assertEquals("apple", activeDelta.textDelta)
        assertNull(activeDelta.usage)

        val turn2Step = (events[6] as StreamOutputEvent.StepUpdate).stepUpdate
        val turn2StepUsage = requireNotNull(turn2Step.usage)
        assertEquals(278L, turn2StepUsage.inputTokens)
        assertEquals(30214L, turn2StepUsage.cacheReadTokens)
        assertEquals(30492L, turn2StepUsage.totalPromptTokens)
        assertEquals(30214.0 / 30492.0, turn2StepUsage.cacheHitRate, 1e-6)
        assertEquals((30214.0 / 30492.0) * 100.0, turn2StepUsage.cacheHitPercent, 1e-4)

        val accumulator = SessionTokenAccumulator()
        val turn1Result = (events[4] as StreamOutputEvent.Result).result
        val turn1Metrics = accumulator.recordTurnResult(turn1Result.usage, turn1Result.numTurns)
        assertEquals(1, turn1Metrics.turnNumber)
        assertEquals(ResultStatus.SUCCESS, turn1Result.status)
        assertEquals(30384L, turn1Metrics.turnDelta.inputTokens)
        assertEquals(128L, turn1Metrics.turnDelta.thinkingTokens)
        assertEquals(0L, turn1Metrics.turnDelta.cacheReadTokens)
        assertEquals(0.0, turn1Metrics.turnCacheHitRate, 1e-9)

        val turn2Result = (events[7] as StreamOutputEvent.Result).result
        val turn2Metrics = accumulator.recordTurnResult(turn2Result.usage, turn2Result.numTurns)
        assertEquals(2, turn2Metrics.turnNumber)
        assertEquals(278L, turn2Metrics.turnDelta.inputTokens)
        assertEquals(4L, turn2Metrics.turnDelta.outputTokens)
        assertEquals(0L, turn2Metrics.turnDelta.thinkingTokens)
        assertEquals(30214L, turn2Metrics.turnDelta.cacheReadTokens)
        assertEquals(282L, turn2Metrics.turnDelta.totalTokens)
        assertEquals(30214.0 / 30492.0, turn2Metrics.turnCacheHitRate, 1e-6)

        assertEquals(30662L, turn2Metrics.cumulative.inputTokens)
        assertEquals(30214L, turn2Metrics.cumulative.cacheReadTokens)
        assertEquals(30214.0 / (30662.0 + 30214.0), turn2Metrics.cumulativeCacheHitRate, 1e-6)
    }

    @Test
    fun `parses tool step with parameters output and error details`() {
        val toolSuccessLine =
            """{"event":"step_update","step_update":{"conversation_id":"edb1c8c1","step_index":4,"state":"DONE","step_type":"tool","tool_name":"run_command","duration_seconds":0.07,"tool_info":{"name":"run_command","parameters":{"CommandLine":"echo hello"},"output":"hello\n"}}}"""
        val toolErrorLine =
            """{"event":"step_update","step_update":{"conversation_id":"edb1c8c1","step_index":5,"state":"DONE","step_type":"tool","tool_name":"run_command","tool_info":{"name":"run_command","parameters":{"CommandLine":"false"},"error":{"type":"exit_error","message":"Command exited with 1"}}}}"""

        val successStep = (StreamJsonCodec.parseOutputLine(toolSuccessLine).getOrThrow() as StreamOutputEvent.StepUpdate).stepUpdate
        assertEquals("run_command", successStep.toolName)
        assertNotNull(successStep.toolInfo)
        assertEquals("hello\n", successStep.toolInfo?.output)
        assertEquals("echo hello", successStep.toolInfo?.parameters?.get("CommandLine")?.jsonPrimitive?.content)

        val errorStep = (StreamJsonCodec.parseOutputLine(toolErrorLine).getOrThrow() as StreamOutputEvent.StepUpdate).stepUpdate
        assertEquals("exit_error", errorStep.toolInfo?.error?.type)
        assertEquals("Command exited with 1", errorStep.toolInfo?.error?.message)
    }

    @Test
    fun `encodes user prompt string and text blocks for stdin stream-json`() {
        val plainLine = StreamJsonCodec.encodeUserPrompt("Reply with ok")
        val plainObj = Json.parseToJsonElement(plainLine).jsonObject
        assertEquals("user", plainObj["event"]?.jsonPrimitive?.content)
        assertEquals("Reply with ok", plainObj["message"]?.jsonObject?.get("content")?.jsonPrimitive?.content)

        val blocksLine = StreamJsonCodec.encodeUserBlocks(listOf("First", "Second"))
        val blocksObj = Json.parseToJsonElement(blocksLine).jsonObject
        val contentArray = blocksObj["message"]?.jsonObject?.get("content")?.jsonArray
        assertNotNull(contentArray)
        assertEquals(2, contentArray?.size)
        assertEquals("text", contentArray?.get(0)?.jsonObject?.get("type")?.jsonPrimitive?.content)
        assertEquals("Second", contentArray?.get(1)?.jsonObject?.get("text")?.jsonPrimitive?.content)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rejects non-text content blocks to protect agy stdin session`() {
        TextContentBlock(type = "image", text = "not-allowed")
    }

    @Test
    fun `tolerates unknown events and unknown enum states while rejecting invalid json`() {
        val unknownEventLine = """{"event":"future_telemetry","payload":{"ok":true}}"""
        val parsedUnknown = StreamJsonCodec.parseOutputLine(unknownEventLine).getOrThrow()
        assertTrue(parsedUnknown is StreamOutputEvent.Unknown)
        assertEquals("future_telemetry", (parsedUnknown as StreamOutputEvent.Unknown).eventType)

        val unknownStateLine =
            """{"event":"step_update","step_update":{"conversation_id":"c1","step_index":1,"state":"PAUSED_FUTURE","step_type":"agent_response"}}"""
        val parsedStep = StreamJsonCodec.parseOutputLine(unknownStateLine).getOrThrow() as StreamOutputEvent.StepUpdate
        assertEquals(StepState.UNKNOWN, parsedStep.stepUpdate.state)

        assertTrue(StreamJsonCodec.parseOutputLine("").isFailure)
        assertTrue(StreamJsonCodec.parseOutputLine("{invalid-json").isFailure)
        assertEquals(0.0, TokenUsage.ZERO.cacheHitRate, 1e-9)
    }

    @Test
    fun `builds expected cli arguments from AgyProcessConfig`() {
        val suffixedModelConfig = AgyProcessConfig(
            workspaceRoot = "/data/user/0/com.agymobile/files/ws",
            extraDirs = listOf("/data/user/0/com.agymobile/files/shared"),
            homeDir = "/data/user/0/com.agymobile/files/agy-home",
            tmpDir = "/data/user/0/com.agymobile/cache/agy-tmp",
            model = "gemini-4-hydrogen-high",
            effort = ReasoningEffort.HIGH,
            conversationId = "conv-123",
        )
        assertEquals(
            listOf(
                "--input-format",
                "stream-json",
                "--output-format",
                "stream-json",
                "--add-dir",
                "/data/user/0/com.agymobile/files/shared",
                "--model",
                "gemini-4-hydrogen-high",
                "--conversation",
                "conv-123",
            ),
            suffixedModelConfig.toCliArgs(),
        )

        val unsuffixedModelConfig = suffixedModelConfig.copy(
            model = "gemini-2.5-pro",
            effort = ReasoningEffort.MEDIUM,
        )
        assertEquals(
            listOf(
                "--input-format",
                "stream-json",
                "--output-format",
                "stream-json",
                "--add-dir",
                "/data/user/0/com.agymobile/files/shared",
                "--model",
                "gemini-2.5-pro",
                "--effort",
                "medium",
                "--conversation",
                "conv-123",
            ),
            unsuffixedModelConfig.toCliArgs(),
        )

        val loginConfig = suffixedModelConfig.copy(launchMode = AgyLaunchMode.ACP_LOGIN)
        assertEquals(
            listOf("acp", "--login", "--app_data_dir", "antigravity-cli", "--disable_telemetry"),
            loginConfig.toCliArgs(),
        )
    }

    @Test
    fun `toCliArgs omits effort flag whenever model already carries effort suffix`() {
        val baseConfig = AgyProcessConfig(
            workspaceRoot = "/ws",
            homeDir = "/home",
            tmpDir = "/tmp",
            effort = ReasoningEffort.LOW,
        )
        val suffixedModels = listOf(
            "gemini-4-hydrogen-low",
            "gemini-4-hydrogen-medium",
            "gemini-4-hydrogen-high",
            "gemini-4-hydrogen-xhigh",
            "gemini-4-hydrogen-max",
            "GEMINI-4-HYDROGEN-MEDIUM",
        )
        for (modelName in suffixedModels) {
            val args = baseConfig.copy(model = modelName).toCliArgs()
            assertTrue("Expected --model $modelName in $args", args.containsAll(listOf("--model", modelName)))
            assertFalse("Must not emit --effort for suffixed model $modelName: $args", args.contains("--effort"))
        }

        val plainModelArgs = baseConfig.copy(model = "gemini-2.5-pro", effort = ReasoningEffort.LOW).toCliArgs()
        assertTrue(plainModelArgs.containsAll(listOf("--model", "gemini-2.5-pro", "--effort", "low")))

        val noModelArgs = baseConfig.copy(model = null, effort = ReasoningEffort.XHIGH).toCliArgs()
        assertTrue(noModelArgs.containsAll(listOf("--effort", "xhigh")))
    }
}
