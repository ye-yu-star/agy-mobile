package com.agymobile.ui.state

import com.agymobile.contract.StepState
import com.agymobile.contract.TokenUsage
import com.agymobile.contract.TurnUsageMetrics
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * Persisted conversation snapshot for multi-session history and restart recovery.
 */
data class StoredConversation(
    val id: String,
    val remoteConversationId: String? = null,
    val title: String,
    val lastMessageAtEpochMs: Long,
    val messages: List<ChatMessageItem> = emptyList(),
    val cumulativeUsage: TokenUsage = TokenUsage.ZERO,
    val turnHistory: List<TurnUsageMetrics> = emptyList(),
    val isPinned: Boolean = false,
    val hasError: Boolean = false,
    val projectId: String = DEFAULT_PROJECT_ID,
    val isArchived: Boolean = false,
    val environment: String = DEFAULT_ENVIRONMENT,
    val modelSlug: String = "",
    val brainRoute: String = "",
) {
    fun toSummary(): ConversationSummary {
        val snippet = messages.lastOrNull()?.let { msg ->
            when (msg) {
                is ChatMessageItem.User -> msg.text
                is ChatMessageItem.AgentMessage -> msg.content
                is ChatMessageItem.SystemNotice -> msg.detail
                is ChatMessageItem.ToolStep -> msg.toolName
                is ChatMessageItem.ThinkingStep -> msg.content
            }
        }.orEmpty().take(120)
        return ConversationSummary(
            id = id,
            title = title,
            lastMessageAtEpochMs = lastMessageAtEpochMs,
            isPinned = isPinned,
            hasError = hasError || messages.any { it is ChatMessageItem.SystemNotice && it.isError },
            previewSnippet = snippet,
            projectId = projectId.ifBlank { StoredConversation.DEFAULT_PROJECT_ID },
            isArchived = isArchived,
            environment = environment.ifBlank { StoredConversation.DEFAULT_ENVIRONMENT },
        )
    }

    companion object {
        const val DEFAULT_PROJECT_ID: String = "default"
        const val DEFAULT_ENVIRONMENT: String = "LOCAL_SANDBOX"
    }
}

interface ConversationStore {
    fun loadAll(): List<StoredConversation>
    fun saveAll(conversations: List<StoredConversation>)
}

class InMemoryConversationStore(
    initial: List<StoredConversation> = emptyList(),
) : ConversationStore {
    private var snapshot: List<StoredConversation> = initial

    override fun loadAll(): List<StoredConversation> = snapshot.map { conv ->
        conv.copy(messages = deduplicateMessageIds(conv.messages))
    }

    override fun saveAll(conversations: List<StoredConversation>) {
        snapshot = conversations
    }
}

/**
 * Lightweight JSON-file conversation store persisted under `filesDir/agy-conversations.json`.
 */
class FileConversationStore(
    private val storageFile: File,
    private val maxConversations: Int = DEFAULT_MAX_CONVERSATIONS,
    private val maxMessagesPerConversation: Int = DEFAULT_MAX_MESSAGES_PER_CONVERSATION,
) : ConversationStore {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    override fun loadAll(): List<StoredConversation> {
        if (!storageFile.exists() || !storageFile.isFile) return emptyList()
        return runCatching {
            val raw = storageFile.readText(StandardCharsets.UTF_8)
            if (raw.isBlank()) return emptyList()
            val root = json.parseToJsonElement(raw).jsonArray
            root.mapNotNull { decodeConversation(it.jsonObject) }
                .sortedByDescending { it.lastMessageAtEpochMs }
        }.getOrElse { emptyList() }
    }

    override fun saveAll(conversations: List<StoredConversation>) {
        runCatching {
            storageFile.parentFile?.let { parent ->
                if (!parent.exists()) parent.mkdirs()
            }
            val trimmed = conversations
                .sortedByDescending { it.lastMessageAtEpochMs }
                .take(maxConversations)
                .map { conv ->
                    conv.copy(messages = conv.messages.takeLast(maxMessagesPerConversation))
                }
            val array = buildJsonArray {
                trimmed.forEach { add(encodeConversation(it)) }
            }
            val tmpFile = File(storageFile.parentFile, "${storageFile.name}.tmp")
            tmpFile.writeText(array.toString(), StandardCharsets.UTF_8)
            if (!tmpFile.renameTo(storageFile)) {
                storageFile.writeText(array.toString(), StandardCharsets.UTF_8)
                tmpFile.delete()
            }
        }
    }

    private fun encodeConversation(conv: StoredConversation): JsonObject = buildJsonObject {
        put("id", conv.id)
        conv.remoteConversationId?.let { put("remoteConversationId", it) }
        put("title", conv.title)
        put("lastMessageAtEpochMs", conv.lastMessageAtEpochMs)
        if (conv.isPinned) put("isPinned", true)
        if (conv.hasError) put("hasError", true)
        put("projectId", conv.projectId.ifBlank { StoredConversation.DEFAULT_PROJECT_ID })
        if (conv.isArchived) put("isArchived", true)
        put("environment", conv.environment.ifBlank { StoredConversation.DEFAULT_ENVIRONMENT })
        if (conv.modelSlug.isNotBlank()) put("modelSlug", conv.modelSlug)
        if (conv.brainRoute.isNotBlank()) put("brainRoute", conv.brainRoute)
        if (hasNonZeroUsage(conv.cumulativeUsage)) {
            put("cumulativeUsage", encodeTokenUsage(conv.cumulativeUsage))
        }
        if (conv.turnHistory.isNotEmpty()) {
            put(
                "turnHistory",
                buildJsonArray {
                    conv.turnHistory.forEach { metrics -> add(encodeTurnMetrics(metrics)) }
                },
            )
        }
        put(
            "messages",
            buildJsonArray {
                conv.messages.forEach { msg -> add(encodeMessage(msg)) }
            },
        )
    }

    private fun decodeConversation(obj: JsonObject): StoredConversation? {
        val id = obj.stringOrNull("id")?.takeIf { it.isNotBlank() } ?: return null
        val title = obj.stringOrNull("title").orEmpty()
        val lastAt = obj.longOrNull("lastMessageAtEpochMs") ?: 0L
        val remoteId = obj.stringOrNull("remoteConversationId")?.takeIf { it.isNotBlank() }
        val cumulativeUsage = (obj["cumulativeUsage"] as? JsonObject)
            ?.let { decodeTokenUsage(it) }
            ?: TokenUsage.ZERO
        val turnHistory = (obj["turnHistory"] as? JsonArray)
            ?.mapNotNull { runCatching { decodeTurnMetrics(it.jsonObject) }.getOrNull() }
            .orEmpty()
        val rawMessages = (obj["messages"] as? JsonArray)
            ?.mapNotNull { runCatching { decodeMessage(it.jsonObject) }.getOrNull() }
            .orEmpty()
        val messages = deduplicateMessageIds(rawMessages)
        val isPinned = obj.booleanOrNull("isPinned") ?: false
        val hasError = obj.booleanOrNull("hasError") ?: false
        val projectId = obj.stringOrNull("projectId")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: StoredConversation.DEFAULT_PROJECT_ID
        val isArchived = obj.booleanOrNull("isArchived") ?: false
        val environment = obj.stringOrNull("environment")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: StoredConversation.DEFAULT_ENVIRONMENT
        val modelSlug = obj.stringOrNull("modelSlug")?.trim().orEmpty()
        val brainRoute = obj.stringOrNull("brainRoute")?.trim().orEmpty()
        return StoredConversation(
            id = id,
            remoteConversationId = remoteId,
            title = title,
            lastMessageAtEpochMs = lastAt,
            messages = messages,
            cumulativeUsage = cumulativeUsage,
            turnHistory = turnHistory,
            isPinned = isPinned,
            hasError = hasError,
            projectId = projectId,
            isArchived = isArchived,
            environment = environment,
            modelSlug = modelSlug,
            brainRoute = brainRoute,
        )
    }

    private fun encodeMessage(item: ChatMessageItem): JsonObject = buildJsonObject {
        put("id", item.id)
        put("turnNumber", item.turnNumber)
        put("timestampEpochMs", item.timestampEpochMs)
        when (item) {
            is ChatMessageItem.User -> {
                put("kind", "user")
                put("text", item.text)
            }

            is ChatMessageItem.ThinkingStep -> {
                put("kind", "thinking")
                put("stepIndex", item.stepIndex)
                put("content", item.content)
                item.durationSeconds?.let { put("durationSeconds", it) }
            }

            is ChatMessageItem.AgentMessage -> {
                put("kind", "agent")
                put("stepIndex", item.stepIndex)
                put("content", item.content)
                item.durationSeconds?.let { put("durationSeconds", it) }
                item.stepUsage?.let { put("stepUsage", encodeTokenUsage(it)) }
            }

            is ChatMessageItem.ToolStep -> {
                put("kind", "tool")
                put("stepIndex", item.stepIndex)
                put("toolName", item.toolName)
                put("state", item.state.name)
                item.parametersJson?.let { put("parametersJson", it) }
                item.output?.let { put("output", it.take(4000)) }
                item.errorType?.let { put("errorType", it) }
                item.errorMessage?.let { put("errorMessage", it) }
                item.durationSeconds?.let { put("durationSeconds", it) }
                item.stepUsage?.let { put("stepUsage", encodeTokenUsage(it)) }
            }

            is ChatMessageItem.SystemNotice -> {
                put("kind", "notice")
                put("title", item.title)
                put("detail", item.detail)
                put("isError", item.isError)
            }
        }
    }

    private fun decodeMessage(obj: JsonObject): ChatMessageItem? {
        val kind = obj.stringOrNull("kind") ?: return null
        val id = obj.stringOrNull("id") ?: return null
        val turn = obj.intOrNull("turnNumber") ?: 1
        val ts = obj.longOrNull("timestampEpochMs") ?: 0L
        return when (kind) {
            "user" -> ChatMessageItem.User(
                id = id,
                turnNumber = turn,
                text = obj.stringOrNull("text").orEmpty(),
                timestampEpochMs = ts,
            )

            "thinking" -> ChatMessageItem.ThinkingStep(
                id = id,
                turnNumber = turn,
                stepIndex = obj.intOrNull("stepIndex") ?: 0,
                content = obj.stringOrNull("content").orEmpty(),
                isStreaming = false,
                durationSeconds = obj.doubleOrNull("durationSeconds"),
                timestampEpochMs = ts,
            )

            "agent" -> ChatMessageItem.AgentMessage(
                id = id,
                turnNumber = turn,
                stepIndex = obj.intOrNull("stepIndex") ?: 0,
                content = obj.stringOrNull("content").orEmpty(),
                isStreaming = false,
                durationSeconds = obj.doubleOrNull("durationSeconds"),
                stepUsage = (obj["stepUsage"] as? JsonObject)?.let { decodeTokenUsage(it) },
                timestampEpochMs = ts,
            )

            "tool" -> ChatMessageItem.ToolStep(
                id = id,
                turnNumber = turn,
                stepIndex = obj.intOrNull("stepIndex") ?: 0,
                toolName = obj.stringOrNull("toolName") ?: "tool",
                state = obj.stringOrNull("state")
                    ?.let { runCatching { StepState.valueOf(it) }.getOrNull() }
                    ?: StepState.DONE,
                parametersJson = obj.stringOrNull("parametersJson"),
                output = obj.stringOrNull("output"),
                errorType = obj.stringOrNull("errorType"),
                errorMessage = obj.stringOrNull("errorMessage"),
                durationSeconds = obj.doubleOrNull("durationSeconds"),
                stepUsage = (obj["stepUsage"] as? JsonObject)?.let { decodeTokenUsage(it) },
                timestampEpochMs = ts,
            )

            "notice" -> ChatMessageItem.SystemNotice(
                id = id,
                turnNumber = turn,
                title = obj.stringOrNull("title").orEmpty(),
                detail = obj.stringOrNull("detail").orEmpty(),
                isError = obj.booleanOrNull("isError") ?: false,
                timestampEpochMs = ts,
            )

            else -> null
        }
    }

    private fun encodeTokenUsage(usage: TokenUsage): JsonObject = buildJsonObject {
        put("inputTokens", usage.inputTokens)
        put("outputTokens", usage.outputTokens)
        put("thinkingTokens", usage.thinkingTokens)
        put("cacheReadTokens", usage.cacheReadTokens)
        put("totalTokens", usage.totalTokens)
    }

    private fun decodeTokenUsage(obj: JsonObject): TokenUsage = TokenUsage(
        inputTokens = (obj.longOrNull("inputTokens") ?: obj.longOrNull("input_tokens") ?: 0L).coerceAtLeast(0L),
        outputTokens = (obj.longOrNull("outputTokens") ?: obj.longOrNull("output_tokens") ?: 0L).coerceAtLeast(0L),
        thinkingTokens = (obj.longOrNull("thinkingTokens") ?: obj.longOrNull("thinking_tokens") ?: 0L).coerceAtLeast(0L),
        cacheReadTokens = (obj.longOrNull("cacheReadTokens") ?: obj.longOrNull("cache_read_tokens") ?: 0L).coerceAtLeast(0L),
        totalTokens = (obj.longOrNull("totalTokens") ?: obj.longOrNull("total_tokens") ?: 0L).coerceAtLeast(0L),
    )

    private fun encodeTurnMetrics(metrics: TurnUsageMetrics): JsonObject = buildJsonObject {
        put("turnNumber", metrics.turnNumber)
        put("turnDelta", encodeTokenUsage(metrics.turnDelta))
        put("cumulative", encodeTokenUsage(metrics.cumulative))
    }

    private fun decodeTurnMetrics(obj: JsonObject): TurnUsageMetrics? {
        val turnNumber = obj.intOrNull("turnNumber") ?: return null
        val turnDeltaObj = obj["turnDelta"] as? JsonObject ?: return null
        val cumulativeObj = obj["cumulative"] as? JsonObject ?: return null
        return TurnUsageMetrics(
            turnNumber = turnNumber,
            turnDelta = decodeTokenUsage(turnDeltaObj),
            cumulative = decodeTokenUsage(cumulativeObj),
        )
    }

    private fun hasNonZeroUsage(usage: TokenUsage): Boolean =
        usage.inputTokens > 0L ||
            usage.outputTokens > 0L ||
            usage.thinkingTokens > 0L ||
            usage.cacheReadTokens > 0L ||
            usage.totalTokens > 0L

    private fun JsonObject.stringOrNull(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.intOrNull(key: String): Int? =
        (this[key] as? JsonPrimitive)?.intOrNull

    private fun JsonObject.longOrNull(key: String): Long? =
        (this[key] as? JsonPrimitive)?.longOrNull

    private fun JsonObject.doubleOrNull(key: String): Double? =
        (this[key] as? JsonPrimitive)?.doubleOrNull

    private fun JsonObject.booleanOrNull(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.booleanOrNull

    companion object {
        const val DEFAULT_FILE_NAME: String = "agy-conversations.json"
        private const val DEFAULT_MAX_CONVERSATIONS: Int = 50
        private const val DEFAULT_MAX_MESSAGES_PER_CONVERSATION: Int = 200
    }
}

/**
 * Ensures every [ChatMessageItem.id] inside a conversation is unique after loading from storage,
 * repairing legacy persisted files that may contain duplicate IDs (e.g., `"user-1"`).
 */
internal fun deduplicateMessageIds(messages: List<ChatMessageItem>): List<ChatMessageItem> {
    if (messages.isEmpty()) return messages
    val seen = HashSet<String>(messages.size)
    return messages.mapIndexed { idx, msg ->
        val rawId = msg.id
        if (rawId.isNotBlank() && seen.add(rawId)) {
            msg
        } else {
            val baseId = rawId.ifBlank { "msg" }
            var suffix = idx
            var candidate = "$baseId-dup-$suffix"
            while (!seen.add(candidate)) {
                suffix += 1
                candidate = "$baseId-dup-$suffix"
            }
            msg.withId(candidate)
        }
    }
}

private fun ChatMessageItem.withId(newId: String): ChatMessageItem = when (this) {
    is ChatMessageItem.User -> copy(id = newId)
    is ChatMessageItem.ThinkingStep -> copy(id = newId)
    is ChatMessageItem.AgentMessage -> copy(id = newId)
    is ChatMessageItem.ToolStep -> copy(id = newId, subagents = subagents.toList())
    is ChatMessageItem.SystemNotice -> copy(id = newId)
}

/**
 * Deep-copies [source] into a brand-new conversation with [newId] and [nowMs]:
 * - Assigns a fresh UUID to every copied [ChatMessageItem] to prevent Compose LazyColumn key collisions.
 * - Appends `" (副本)"` to [StoredConversation.title].
 * - Clears [StoredConversation.remoteConversationId] so future turns do not mutate the source session.
 */
fun duplicateConversation(
    source: StoredConversation,
    newId: String,
    nowMs: Long,
): StoredConversation {
    require(newId.isNotBlank()) { "newId must not be blank." }
    val copiedMessages = source.messages.map { msg ->
        msg.withId(UUID.randomUUID().toString())
    }
    return StoredConversation(
        id = newId,
        remoteConversationId = null,
        title = "${source.title} (副本)",
        lastMessageAtEpochMs = nowMs,
        messages = copiedMessages,
        cumulativeUsage = source.cumulativeUsage.copy(),
        turnHistory = source.turnHistory.map { metrics ->
            metrics.copy(
                turnDelta = metrics.turnDelta.copy(),
                cumulative = metrics.cumulative.copy(),
            )
        },
        isPinned = false,
        hasError = source.hasError,
        projectId = source.projectId.ifBlank { StoredConversation.DEFAULT_PROJECT_ID },
        isArchived = false,
        environment = source.environment.ifBlank { StoredConversation.DEFAULT_ENVIRONMENT },
        modelSlug = source.modelSlug,
        brainRoute = source.brainRoute,
    )
}
