package com.agymobile.contract

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonPrimitive

// ============================================================================
// Input Events (Android -> agy stdin, NDJSON)
// ============================================================================

@Serializable
data class TextContentBlock(
    val type: String = "text",
    val text: String,
) {
    init {
        require(type == "text") {
            "Only 'text' content blocks are supported by agy stream-json input, got '$type'"
        }
    }
}

/**
 * Represents `message.content` in an outbound `user` NDJSON line.
 *
 * `agy --input-format stream-json` accepts either a plain string or an array of `{"type":"text","text":"..."}`
 * blocks. Using any other block type terminates the session.
 */
@Serializable(with = UserMessageContentSerializer::class)
sealed interface UserMessageContent {
    data class PlainText(val text: String) : UserMessageContent
    data class Blocks(val blocks: List<TextContentBlock>) : UserMessageContent
}

object UserMessageContentSerializer : KSerializer<UserMessageContent> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("UserMessageContent")
    private val blockListSerializer = ListSerializer(TextContentBlock.serializer())

    override fun serialize(encoder: Encoder, value: UserMessageContent) {
        val jsonEncoder = encoder as? JsonEncoder
            ?: throw SerializationException("UserMessageContentSerializer only supports JSON")
        when (value) {
            is UserMessageContent.PlainText -> jsonEncoder.encodeJsonElement(JsonPrimitive(value.text))
            is UserMessageContent.Blocks -> {
                jsonEncoder.encodeJsonElement(jsonEncoder.json.encodeToJsonElement(blockListSerializer, value.blocks))
            }
        }
    }

    override fun deserialize(decoder: Decoder): UserMessageContent {
        val jsonDecoder = decoder as? JsonDecoder
            ?: throw SerializationException("UserMessageContentSerializer only supports JSON")
        return when (val element = jsonDecoder.decodeJsonElement()) {
            is JsonPrimitive -> {
                if (!element.isString) {
                    throw SerializationException("Expected string or block array for message.content")
                }
                UserMessageContent.PlainText(element.content)
            }

            is JsonArray -> {
                val blocks = jsonDecoder.json.decodeFromJsonElement(blockListSerializer, element)
                UserMessageContent.Blocks(blocks)
            }

            else -> throw SerializationException("Unsupported JSON element for message.content: $element")
        }
    }
}

@Serializable
data class UserMessageBody(
    val content: UserMessageContent,
)

@Serializable
data class UserInputEvent(
    val event: String = "user",
    val message: UserMessageBody,
)

// ============================================================================
// Output Events (agy stdout -> Android, NDJSON)
// ============================================================================

/**
 * Token accounting emitted per step (`step_update.usage`) and cumulatively per session (`result.usage`).
 *
 * Empirically verified against `agy --output-format stream-json`:
 * `input_tokens` represents uncached input tokens (disjoint from `cache_read_tokens`), and
 * `total_tokens = input_tokens + output_tokens`. Therefore total prompt tokens seen by the model
 * equals `inputTokens + cacheReadTokens`, and prompt cache hit rate is
 * `cacheReadTokens / (inputTokens + cacheReadTokens)`.
 */
@Serializable
data class TokenUsage(
    @SerialName("input_tokens") val inputTokens: Long = 0L,
    @SerialName("output_tokens") val outputTokens: Long = 0L,
    @SerialName("thinking_tokens") val thinkingTokens: Long = 0L,
    @SerialName("cache_read_tokens") val cacheReadTokens: Long = 0L,
    @SerialName("total_tokens") val totalTokens: Long = 0L,
) {
    /** Total prompt tokens including both uncached input and cached prefix hits. */
    val totalPromptTokens: Long
        get() = inputTokens + cacheReadTokens

    /** Prompt cache hit ratio in [0.0, 1.0]. Returns 0.0 when no prompt tokens were consumed. */
    val cacheHitRate: Double
        get() = if (totalPromptTokens > 0L) {
            cacheReadTokens.toDouble() / totalPromptTokens.toDouble()
        } else {
            0.0
        }

    /** Prompt cache hit percentage in [0.0, 100.0]. */
    val cacheHitPercent: Double
        get() = cacheHitRate * 100.0

    /**
     * Computes incremental per-turn usage given the previous cumulative `result.usage`.
     */
    fun deltaFrom(previousCumulative: TokenUsage): TokenUsage = TokenUsage(
        inputTokens = (inputTokens - previousCumulative.inputTokens).coerceAtLeast(0L),
        outputTokens = (outputTokens - previousCumulative.outputTokens).coerceAtLeast(0L),
        thinkingTokens = (thinkingTokens - previousCumulative.thinkingTokens).coerceAtLeast(0L),
        cacheReadTokens = (cacheReadTokens - previousCumulative.cacheReadTokens).coerceAtLeast(0L),
        totalTokens = (totalTokens - previousCumulative.totalTokens).coerceAtLeast(0L),
    )

    companion object {
        val ZERO = TokenUsage()
    }
}

data class TurnUsageMetrics(
    val turnNumber: Int,
    val turnDelta: TokenUsage,
    val cumulative: TokenUsage,
) {
    val turnCacheHitRate: Double get() = turnDelta.cacheHitRate
    val cumulativeCacheHitRate: Double get() = cumulative.cacheHitRate
}

/**
 * Stateful accumulator that converts cumulative `result.usage` snapshots into per-turn deltas.
 */
class SessionTokenAccumulator {
    private var lastCumulative: TokenUsage = TokenUsage.ZERO

    fun recordTurnResult(
        cumulativeUsage: TokenUsage,
        turnNumber: Int,
    ): TurnUsageMetrics {
        val delta = cumulativeUsage.deltaFrom(lastCumulative)
        lastCumulative = cumulativeUsage
        return TurnUsageMetrics(
            turnNumber = turnNumber,
            turnDelta = delta,
            cumulative = cumulativeUsage,
        )
    }

    fun currentCumulative(): TokenUsage = lastCumulative

    fun reset() {
        lastCumulative = TokenUsage.ZERO
    }
}

@Serializable(with = StepStateSerializer::class)
enum class StepState {
    ACTIVE,
    DONE,
    UNKNOWN,
}

object StepStateSerializer : KSerializer<StepState> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("StepState", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: StepState) {
        encoder.encodeString(value.name)
    }

    override fun deserialize(decoder: Decoder): StepState {
        val raw = decoder.decodeString()
        return StepState.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: StepState.UNKNOWN
    }
}

@Serializable(with = ResultStatusSerializer::class)
enum class ResultStatus {
    SUCCESS,
    ERROR,
    CANCELED,
    INTERRUPTED,
    INVALID,
    WAITING,
    RUNNING,
    UNKNOWN,
}

object ResultStatusSerializer : KSerializer<ResultStatus> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("ResultStatus", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: ResultStatus) {
        encoder.encodeString(value.name)
    }

    override fun deserialize(decoder: Decoder): ResultStatus {
        val raw = decoder.decodeString()
        return ResultStatus.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: ResultStatus.UNKNOWN
    }
}

@Serializable
data class InitPayload(
    val cwd: String,
    val tools: List<String> = emptyList(),
    @SerialName("permission_mode") val permissionMode: String = "request-review",
    val model: String? = null,
    val agent: String? = null,
    @SerialName("json_schema") val jsonSchema: JsonObject? = null,
)

@Serializable
data class ToolErrorInfo(
    val type: String? = null,
    val message: String,
)

@Serializable
data class ToolInfo(
    val name: String,
    val parameters: JsonObject? = null,
    val output: String? = null,
    val error: ToolErrorInfo? = null,
)

@Serializable
data class SubagentDescriptor(
    @SerialName("type_name") val typeName: String? = null,
    val role: String? = null,
    @SerialName("conversation_id") val conversationId: String? = null,
    @SerialName("log_uri") val logUri: String? = null,
    @SerialName("workspace_uris") val workspaceUris: List<String> = emptyList(),
)

@Serializable
data class SubagentInfo(
    val subagents: List<SubagentDescriptor> = emptyList(),
)

@Serializable
data class StepUpdatePayload(
    @SerialName("conversation_id") val conversationId: String,
    @SerialName("step_index") val stepIndex: Int,
    val state: StepState,
    @SerialName("step_type") val stepType: String,
    @SerialName("tool_name") val toolName: String? = null,
    @SerialName("text_delta") val textDelta: String? = null,
    @SerialName("duration_seconds") val durationSeconds: Double? = null,
    val usage: TokenUsage? = null,
    @SerialName("tool_info") val toolInfo: ToolInfo? = null,
    @SerialName("subagent_info") val subagentInfo: SubagentInfo? = null,
)

@Serializable
data class ResultPayload(
    @SerialName("conversation_id") val conversationId: String,
    val status: ResultStatus,
    val response: String = "",
    val error: String? = null,
    @SerialName("duration_seconds") val durationSeconds: Double = 0.0,
    @SerialName("num_turns") val numTurns: Int = 0,
    @SerialName("structured_output") val structuredOutput: JsonElement? = null,
    @SerialName("json_schema") val jsonSchema: JsonObject? = null,
    val usage: TokenUsage = TokenUsage.ZERO,
)

sealed interface StreamOutputEvent {
    data class Init(
        val conversationId: String,
        val init: InitPayload,
    ) : StreamOutputEvent

    data class StepUpdate(
        val stepUpdate: StepUpdatePayload,
    ) : StreamOutputEvent

    data class Result(
        val result: ResultPayload,
    ) : StreamOutputEvent

    /** Forward-compatibility container for unrecognized future event types. */
    data class Unknown(
        val eventType: String,
        val raw: JsonObject,
    ) : StreamOutputEvent
}

object StreamJsonCodec {
    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    fun encodeUserPrompt(prompt: String): String {
        val payload = UserInputEvent(
            message = UserMessageBody(UserMessageContent.PlainText(prompt)),
        )
        return json.encodeToString(UserInputEvent.serializer(), payload)
    }

    fun encodeUserBlocks(texts: List<String>): String {
        val payload = UserInputEvent(
            message = UserMessageBody(
                UserMessageContent.Blocks(texts.map { TextContentBlock(text = it) }),
            ),
        )
        return json.encodeToString(UserInputEvent.serializer(), payload)
    }

    fun parseOutputLine(line: String): kotlin.Result<StreamOutputEvent> = runCatching {
        val trimmed = line.trim()
        require(trimmed.isNotEmpty()) { "Blank NDJSON line" }
        val obj = json.parseToJsonElement(trimmed) as? JsonObject
            ?: throw SerializationException("Expected JSON object line, got: $trimmed")
        val eventType = obj["event"]?.jsonPrimitive?.content
            ?: throw SerializationException("Missing 'event' field in stream-json line")

        when (eventType) {
            "init" -> {
                val conversationId = obj["conversation_id"]?.jsonPrimitive?.content
                    ?: throw SerializationException("Missing 'conversation_id' in init event")
                val initObj = obj["init"]
                    ?: throw SerializationException("Missing 'init' payload in init event")
                val initPayload = json.decodeFromJsonElement<InitPayload>(initObj)
                StreamOutputEvent.Init(conversationId = conversationId, init = initPayload)
            }

            "step_update" -> {
                val payloadElement = obj["step_update"]
                    ?: throw SerializationException("Missing 'step_update' payload")
                val payload = json.decodeFromJsonElement<StepUpdatePayload>(payloadElement)
                StreamOutputEvent.StepUpdate(stepUpdate = payload)
            }

            "result" -> {
                val payloadElement = obj["result"]
                    ?: throw SerializationException("Missing 'result' payload")
                val payload = json.decodeFromJsonElement<ResultPayload>(payloadElement)
                StreamOutputEvent.Result(result = payload)
            }

            else -> StreamOutputEvent.Unknown(eventType = eventType, raw = obj)
        }
    }
}
