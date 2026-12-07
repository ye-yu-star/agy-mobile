package com.agymobile.engine

import com.agymobile.contract.AgyForegroundServiceController
import com.agymobile.contract.AgyLaunchMode
import com.agymobile.contract.AgyProcessConfig
import com.agymobile.contract.AgyProcessManager
import com.agymobile.contract.AgyProcessState
import com.agymobile.contract.ForegroundServiceState
import com.agymobile.contract.InitPayload
import com.agymobile.contract.ResultPayload
import com.agymobile.contract.ResultStatus
import com.agymobile.contract.StepState
import com.agymobile.contract.StepUpdatePayload
import com.agymobile.contract.StreamJsonCodec
import com.agymobile.contract.StreamOutputEvent
import com.agymobile.contract.SubagentDescriptor
import com.agymobile.contract.TurnUsageMetrics
import com.agymobile.contract.UserMessageContent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID

enum class SessionPhase {
    IDLE,
    STARTING,
    ACTIVE_IDLE,
    STREAMING,
    STOPPING,
    ENDED,
    FAILED,
}

enum class TurnStatus {
    IN_PROGRESS,
    COMPLETED,
    INTERRUPTED,
    ERROR,
}

enum class ToolCallStatus {
    RUNNING,
    SUCCEEDED,
    FAILED,
}

data class ToolCallSnapshot(
    val stepIndex: Int,
    val toolName: String,
    val status: ToolCallStatus,
    val parameters: JsonObject? = null,
    val output: String? = null,
    val errorType: String? = null,
    val errorMessage: String? = null,
    val durationSeconds: Double? = null,
)

data class ConversationTurnSnapshot(
    val turnId: String,
    val turnNumber: Int,
    val userContent: UserMessageContent,
    val userDisplayText: String,
    val assistantText: String = "",
    val thinkingText: String = "",
    val toolCalls: List<ToolCallSnapshot> = emptyList(),
    val subagents: List<SubagentDescriptor> = emptyList(),
    val status: TurnStatus = TurnStatus.IN_PROGRESS,
    val resultStatus: ResultStatus? = null,
    val errorMessage: String? = null,
    val durationSeconds: Double? = null,
    val structuredOutput: JsonElement? = null,
    val tokenMetrics: TurnUsageMetrics? = null,
    val startedAtEpochMs: Long,
    val completedAtEpochMs: Long? = null,
)

data class QueuedPromptSnapshot(
    val queueId: String,
    val displayText: String,
    val enqueuedAtEpochMs: Long,
)

data class StreamSessionState(
    val phase: SessionPhase = SessionPhase.IDLE,
    val conversationId: String? = null,
    val processState: AgyProcessState = AgyProcessState.Idle,
    val initPayload: InitPayload? = null,
    val turns: List<ConversationTurnSnapshot> = emptyList(),
    val activeTurn: ConversationTurnSnapshot? = null,
    val queuedPrompts: List<QueuedPromptSnapshot> = emptyList(),
    val tokenUsage: TokenAggregationState = TokenAggregationState(),
    val stderrTail: List<String> = emptyList(),
    val parseErrorCount: Int = 0,
    val unknownEventCount: Int = 0,
    val lastError: String? = null,
) {
    val isRunning: Boolean
        get() = phase == SessionPhase.STARTING ||
            phase == SessionPhase.ACTIVE_IDLE ||
            phase == SessionPhase.STREAMING

    val isStreamingTurn: Boolean
        get() = phase == SessionPhase.STREAMING && activeTurn != null
}

sealed interface StreamSessionEvent {
    data class SessionInitialized(
        val conversationId: String,
        val init: InitPayload,
    ) : StreamSessionEvent

    data class TextDeltaReceived(
        val turnNumber: Int,
        val stepIndex: Int,
        val delta: String,
        val isThinking: Boolean,
    ) : StreamSessionEvent

    data class ToolUpdated(
        val turnNumber: Int,
        val toolCall: ToolCallSnapshot,
    ) : StreamSessionEvent

    data class TurnCompleted(
        val turn: ConversationTurnSnapshot,
    ) : StreamSessionEvent

    data class TurnInterrupted(
        val turnNumber: Int,
    ) : StreamSessionEvent

    data class MalformedOutputLine(
        val rawLine: String,
        val errorMessage: String,
    ) : StreamSessionEvent

    data class UnknownOutputEvent(
        val eventType: String,
        val raw: JsonObject,
    ) : StreamSessionEvent

    data class StreamErrorEvent(
        val message: String,
        val raw: JsonObject?,
    ) : StreamSessionEvent

    data class StderrReceived(
        val line: String,
    ) : StreamSessionEvent

    data class ProcessExited(
        val exitCode: Int,
        val reason: String?,
    ) : StreamSessionEvent
}

/**
 * Bidirectional NDJSON conversation engine hosting `agy --input-format stream-json --output-format stream-json`
 * via [AgyProcessManager].
 *
 * Responsibilities:
 * - Asynchronous FIFO input queue for outbound `user` NDJSON events.
 * - Fault-tolerant line-by-line parsing of `init`, `step_update`, `result`, error, and unknown events.
 * - Incremental `text_delta`, reasoning/thinking, and `tool_info` assembly exposed over [StateFlow]/[SharedFlow].
 * - Multi-turn `conversation_id` capture/resume and safe current-turn interruption.
 */
class StreamJsonSessionEngine(
    private val processManager: AgyProcessManager,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    val tokenAggregator: TokenUsageAggregator = TokenUsageAggregator(),
    private val foregroundServiceController: AgyForegroundServiceController? = null,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
    private val maxStderrLines: Int = 100,
) {
    private data class QueuedInputItem(
        val queueId: String,
        val content: UserMessageContent,
        val displayText: String,
        val ndjsonLine: String,
        val enqueuedAtEpochMs: Long,
        val dispatchCompletion: CompletableDeferred<Result<String>>,
    )

    private val lifecycleMutex = Mutex()
    private val stateLock = Any()

    private var sessionJob: Job? = null
    private var inputChannel: Channel<QueuedInputItem>? = null
    private var runningSignal: CompletableDeferred<Result<Unit>>? = null
    private var activeTurnLatch: CompletableDeferred<Unit>? = null
    private var activeConfig: AgyProcessConfig? = null
    private var currentSessionToken: Long = 0L
    private var interruptRequestedForActiveTurn: Boolean = false
    private var awaitingLateInterruptedResult: Boolean = false

    private val queuedItems = linkedMapOf<String, QueuedInputItem>()
    private val turnCompletionWaiters = linkedMapOf<String, CompletableDeferred<Result<ConversationTurnSnapshot>>>()
    private val stderrBuffer = ArrayDeque<String>()

    private val _state = MutableStateFlow(StreamSessionState())
    val state: StateFlow<StreamSessionState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<StreamSessionEvent>(
        replay = 0,
        extraBufferCapacity = 512,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<StreamSessionEvent> = _events.asSharedFlow()

    val currentConversationId: String?
        get() = _state.value.conversationId

    /**
     * Starts a bidirectional `stream-json` session using [config].
     *
     * @param preserveHistory When true and resuming the same `conversationId`, keeps prior turns and token counters.
     */
    suspend fun startSession(
        config: AgyProcessConfig,
        preserveHistory: Boolean = false,
    ): Result<Unit> {
        if (config.launchMode != AgyLaunchMode.STREAM_JSON) {
            return Result.failure(
                IllegalArgumentException(
                    "StreamJsonSessionEngine requires AgyLaunchMode.STREAM_JSON, got ${config.launchMode}",
                ),
            )
        }

        val runToken: Long
        val runChannel: Channel<QueuedInputItem>
        val readySignal: CompletableDeferred<Result<Unit>>
        val runScope: CoroutineScope

        lifecycleMutex.withLock {
            val currentPhase = _state.value.phase
            if (currentPhase == SessionPhase.STARTING ||
                currentPhase == SessionPhase.ACTIVE_IDLE ||
                currentPhase == SessionPhase.STREAMING ||
                currentPhase == SessionPhase.STOPPING
            ) {
                return Result.failure(
                    IllegalStateException("Cannot start session while phase is $currentPhase"),
                )
            }

            cleanupSessionResourcesLocked(reason = "Replaced by new session")

            val keepHistory = preserveHistory &&
                !config.conversationId.isNullOrBlank() &&
                config.conversationId == _state.value.conversationId

            val runSupervisor = SupervisorJob(scope.coroutineContext[Job])
            val channel = Channel<QueuedInputItem>(Channel.UNLIMITED)
            val signal = CompletableDeferred<Result<Unit>>()
            val initialProcessState = processManager.state.value

            synchronized(stateLock) {
                currentSessionToken += 1L
                runToken = currentSessionToken
                sessionJob = runSupervisor
                inputChannel = channel
                runningSignal = signal
                activeTurnLatch = null
                activeConfig = config
                interruptRequestedForActiveTurn = false
                awaitingLateInterruptedResult = false

                if (!keepHistory) {
                    tokenAggregator.reset()
                    stderrBuffer.clear()
                    _state.value = StreamSessionState(
                        phase = SessionPhase.STARTING,
                        conversationId = config.conversationId,
                        processState = initialProcessState,
                        tokenUsage = tokenAggregator.state.value,
                    )
                } else {
                    _state.value = _state.value.copy(
                        phase = SessionPhase.STARTING,
                        processState = initialProcessState,
                        activeTurn = null,
                        queuedPrompts = emptyList(),
                        lastError = null,
                    )
                }
            }

            runChannel = channel
            readySignal = signal
            runScope = CoroutineScope(scope.coroutineContext + runSupervisor)

            // Skip stale terminal/idle state replayed from a prior run upon initial StateFlow subscription.
            var skipInitialStaleReplay = initialProcessState is AgyProcessState.Exited ||
                initialProcessState is AgyProcessState.Failed ||
                initialProcessState is AgyProcessState.Idle

            // Subscribe with UNDISPATCHED before starting process so initial events are never dropped.
            runScope.launch(start = CoroutineStart.UNDISPATCHED) {
                processManager.state.collect { procState ->
                    if (skipInitialStaleReplay) {
                        skipInitialStaleReplay = false
                        if (procState == initialProcessState) {
                            return@collect
                        }
                    }
                    handleProcessState(runToken, procState, readySignal)
                }
            }
            runScope.launch(start = CoroutineStart.UNDISPATCHED) {
                processManager.stdoutLines.collect { line ->
                    handleStdoutLine(runToken, line)
                }
            }
            runScope.launch(start = CoroutineStart.UNDISPATCHED) {
                processManager.stderrLines.collect { line ->
                    handleStderrLine(runToken, line)
                }
            }
            runScope.launch {
                runInputQueueLoop(runToken, runChannel, readySignal)
            }
        }

        foregroundServiceController?.syncState(ForegroundServiceState.ActiveIdle)

        val startResult = processManager.startSession(config)
        if (startResult.isFailure) {
            val error = startResult.exceptionOrNull()
                ?: IllegalStateException("Failed to start agy stream-json process")
            readySignal.complete(Result.failure(error))
            synchronized(stateLock) {
                if (currentSessionToken == runToken) {
                    failAllQueuedItemsLocked(error)
                    _state.value = _state.value.copy(
                        phase = SessionPhase.FAILED,
                        lastError = error.message ?: "Process startup failed",
                    )
                }
            }
            cleanupSessionResourcesLocked(reason = error.message ?: "Process startup failed")
            foregroundServiceController?.stopService()
            return startResult
        }

        return Result.success(Unit)
    }

    /**
     * Restarts or switches the session to [conversationId] using `--conversation <id>`.
     */
    suspend fun resumeConversation(
        conversationId: String,
        baseConfig: AgyProcessConfig? = null,
        preserveHistory: Boolean = (conversationId == _state.value.conversationId),
    ): Result<Unit> {
        if (conversationId.isBlank()) {
            return Result.failure(IllegalArgumentException("conversationId must not be blank"))
        }
        val resolvedBase = baseConfig ?: synchronized(stateLock) { activeConfig }
            ?: return Result.failure(IllegalStateException("No AgyProcessConfig available to resume conversation"))

        if (_state.value.isRunning) {
            stopSession()
        }

        val resumeConfig = resolvedBase.copy(
            launchMode = AgyLaunchMode.STREAM_JSON,
            conversationId = conversationId,
            continueLatest = false,
        )
        return startSession(resumeConfig, preserveHistory = preserveHistory)
    }

    /**
     * Returns an [AgyProcessConfig] populated with the latest captured [currentConversationId] for resume.
     */
    fun buildResumeConfig(baseConfig: AgyProcessConfig): AgyProcessConfig {
        val convId = currentConversationId?.takeIf { it.isNotBlank() } ?: baseConfig.conversationId
        return baseConfig.copy(
            launchMode = AgyLaunchMode.STREAM_JSON,
            conversationId = convId,
            continueLatest = if (convId != null) false else baseConfig.continueLatest,
        )
    }

    /**
     * Enqueues a plain-text user prompt onto the asynchronous FIFO input queue.
     *
     * Rejects blank prompts and local slash commands (e.g. `/model`, `/usage`), which must use [runOneShotCommand].
     */
    fun enqueuePrompt(prompt: String): Result<String> {
        val trimmed = prompt.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("Prompt must not be blank"))
        }
        if (isLocalSlashCommand(trimmed)) {
            return Result.failure(
                IllegalArgumentException(
                    "Local slash commands (e.g. /model, /usage) cannot be sent over stream-json stdin; use runOneShotCommand instead",
                ),
            )
        }
        val ndjsonLine = StreamJsonCodec.encodeUserPrompt(prompt)
        return enqueueEncodedInput(
            content = UserMessageContent.PlainText(prompt),
            displayText = prompt,
            ndjsonLine = ndjsonLine,
        )
    }

    /**
     * Enqueues structured `type="text"` content blocks onto the asynchronous FIFO input queue.
     */
    fun enqueueTextBlocks(texts: List<String>): Result<String> {
        if (texts.isEmpty() || texts.all { it.isBlank() }) {
            return Result.failure(IllegalArgumentException("Text blocks must contain at least one non-blank block"))
        }
        val combined = texts.joinToString(separator = "\n").trim()
        if (isLocalSlashCommand(combined)) {
            return Result.failure(
                IllegalArgumentException(
                    "Local slash commands (e.g. /model, /usage) cannot be sent over stream-json stdin; use runOneShotCommand instead",
                ),
            )
        }
        val blocks = texts.map { com.agymobile.contract.TextContentBlock(text = it) }
        val ndjsonLine = StreamJsonCodec.encodeUserBlocks(texts)
        return enqueueEncodedInput(
            content = UserMessageContent.Blocks(blocks),
            displayText = texts.joinToString(separator = "\n"),
            ndjsonLine = ndjsonLine,
        )
    }

    /**
     * Enqueues a prompt and suspends until it has been dispatched to `agy` stdin.
     * Returns the created `turnId` on success.
     */
    suspend fun sendPrompt(prompt: String): Result<String> {
        val deferred = CompletableDeferred<Result<String>>()
        val trimmed = prompt.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("Prompt must not be blank"))
        }
        if (isLocalSlashCommand(trimmed)) {
            return Result.failure(
                IllegalArgumentException(
                    "Local slash commands (e.g. /model, /usage) cannot be sent over stream-json stdin; use runOneShotCommand instead",
                ),
            )
        }
        val ndjsonLine = StreamJsonCodec.encodeUserPrompt(prompt)
        val enqueueResult = enqueueEncodedInput(
            content = UserMessageContent.PlainText(prompt),
            displayText = prompt,
            ndjsonLine = ndjsonLine,
            externalDispatchCompletion = deferred,
        )
        if (enqueueResult.isFailure) {
            return enqueueResult
        }
        return deferred.await()
    }

    /**
     * Suspends until the specified turn finishes (completes, is interrupted, or errors).
     */
    suspend fun awaitTurnCompletion(turnId: String): Result<ConversationTurnSnapshot> {
        val deferred = synchronized(stateLock) {
            val existing = _state.value.turns.firstOrNull { it.turnId == turnId }
            if (existing != null) {
                return Result.success(existing)
            }
            val active = _state.value.activeTurn
            if (active?.turnId != turnId && queuedItems.values.none { it.queueId == turnId }) {
                return Result.failure(NoSuchElementException("Unknown turnId '$turnId'"))
            }
            turnCompletionWaiters.getOrPut(turnId) { CompletableDeferred() }
        }
        return deferred.await()
    }

    /**
     * Interrupts the currently streaming turn via [AgyProcessManager.interruptTurn] and optionally clears
     * any queued unsent prompts.
     */
    suspend fun interruptCurrentTurn(clearPendingQueue: Boolean = true): Result<Unit> {
        val hasActiveOrQueued = synchronized(stateLock) {
            if (clearPendingQueue && queuedItems.isNotEmpty()) {
                failAllQueuedItemsLocked(CancellationException("Turn interrupted by user"))
            }
            val active = _state.value.activeTurn != null
            if (active) {
                interruptRequestedForActiveTurn = true
            }
            active
        }

        if (!hasActiveOrQueued) {
            return Result.success(Unit)
        }

        val interruptResult = processManager.interruptTurn()

        var interruptedTurnNumber: Int? = null
        synchronized(stateLock) {
            val active = _state.value.activeTurn
            if (active != null && interruptRequestedForActiveTurn) {
                val now = clockMs()
                val finalizedTurn = active.copy(
                    status = TurnStatus.INTERRUPTED,
                    resultStatus = ResultStatus.INTERRUPTED,
                    completedAtEpochMs = now,
                )
                tokenAggregator.discardInFlightTurn()
                awaitingLateInterruptedResult = true
                interruptRequestedForActiveTurn = false
                interruptedTurnNumber = finalizedTurn.turnNumber

                val nextPhase = if (_state.value.processState is AgyProcessState.Running) {
                    SessionPhase.ACTIVE_IDLE
                } else {
                    _state.value.phase
                }
                _state.value = _state.value.copy(
                    phase = nextPhase,
                    turns = _state.value.turns + finalizedTurn,
                    activeTurn = null,
                    tokenUsage = tokenAggregator.state.value,
                )
                completeTurnWaiterLocked(finalizedTurn.turnId, Result.success(finalizedTurn))
                activeTurnLatch?.complete(Unit)
                activeTurnLatch = null
            }
        }

        if (_state.value.phase == SessionPhase.ACTIVE_IDLE) {
            foregroundServiceController?.syncState(ForegroundServiceState.ActiveIdle)
        }
        interruptedTurnNumber?.let { turnNum ->
            _events.emit(StreamSessionEvent.TurnInterrupted(turnNum))
        }
        return interruptResult
    }

    /**
     * Executes a short-lived standalone CLI invocation (e.g., `agy models` or `agy -p /usage`)
     * outside the interactive `stream-json` pipe.
     */
    suspend fun runOneShotCommand(
        args: List<String>,
        config: AgyProcessConfig? = null,
    ): Result<String> {
        val resolvedConfig = config ?: synchronized(stateLock) { activeConfig }
            ?: return Result.failure(IllegalStateException("No AgyProcessConfig available for runOneShotCommand"))
        return processManager.runOneShot(resolvedConfig, args)
    }

    /**
     * Gracefully closes stdin and waits for the native `agy` process to exit.
     */
    suspend fun stopSession(timeoutMs: Long = 5_000L): Result<Int> {
        lifecycleMutex.withLock {
            val currentPhase = _state.value.phase
            if (currentPhase == SessionPhase.IDLE || currentPhase == SessionPhase.ENDED) {
                return Result.success(0)
            }

            synchronized(stateLock) {
                inputChannel?.close()
                failAllQueuedItemsLocked(CancellationException("Session stopping"))
                _state.value = _state.value.copy(phase = SessionPhase.STOPPING)
            }

            val exitResult = processManager.closeStdinAndWait(timeoutMs)

            synchronized(stateLock) {
                finalizeActiveTurnOnTerminationLocked(
                    status = TurnStatus.INTERRUPTED,
                    errorMessage = null,
                )
                val finalPhase = if (_state.value.phase == SessionPhase.FAILED) {
                    SessionPhase.FAILED
                } else {
                    SessionPhase.ENDED
                }
                _state.value = _state.value.copy(phase = finalPhase)
            }
            cleanupSessionResourcesLocked(reason = "Session stopped")
            foregroundServiceController?.stopService()
            return exitResult
        }
    }

    /**
     * Force-terminates the active subprocess and tears down session coroutines.
     */
    suspend fun terminateSession(): Result<Unit> {
        lifecycleMutex.withLock {
            synchronized(stateLock) {
                inputChannel?.close()
                failAllQueuedItemsLocked(CancellationException("Session terminated"))
                _state.value = _state.value.copy(phase = SessionPhase.STOPPING)
            }
            val result = processManager.terminate()
            synchronized(stateLock) {
                finalizeActiveTurnOnTerminationLocked(
                    status = TurnStatus.INTERRUPTED,
                    errorMessage = "Session terminated",
                )
                _state.value = _state.value.copy(phase = SessionPhase.ENDED)
            }
            cleanupSessionResourcesLocked(reason = "Session terminated")
            foregroundServiceController?.stopService()
            return result
        }
    }

    private fun enqueueEncodedInput(
        content: UserMessageContent,
        displayText: String,
        ndjsonLine: String,
        externalDispatchCompletion: CompletableDeferred<Result<String>>? = null,
    ): Result<String> {
        val channelToSend: Channel<QueuedInputItem>
        val item: QueuedInputItem

        synchronized(stateLock) {
            val phase = _state.value.phase
            if (phase != SessionPhase.STARTING &&
                phase != SessionPhase.ACTIVE_IDLE &&
                phase != SessionPhase.STREAMING
            ) {
                return Result.failure(
                    IllegalStateException("Cannot enqueue prompt when session phase is $phase"),
                )
            }
            val channel = inputChannel
                ?: return Result.failure(IllegalStateException("Input queue is not initialized"))

            val queueId = idGenerator()
            item = QueuedInputItem(
                queueId = queueId,
                content = content,
                displayText = displayText,
                ndjsonLine = ndjsonLine,
                enqueuedAtEpochMs = clockMs(),
                dispatchCompletion = externalDispatchCompletion ?: CompletableDeferred(),
            )
            queuedItems[queueId] = item
            publishQueuedPromptsLocked()
            channelToSend = channel
        }

        val sendResult = channelToSend.trySend(item)
        if (sendResult.isFailure) {
            synchronized(stateLock) {
                queuedItems.remove(item.queueId)
                publishQueuedPromptsLocked()
            }
            val failure = IllegalStateException("Failed to enqueue prompt into input channel")
            item.dispatchCompletion.complete(Result.failure(failure))
            return Result.failure(failure)
        }
        return Result.success(item.queueId)
    }

    private suspend fun runInputQueueLoop(
        runToken: Long,
        channel: Channel<QueuedInputItem>,
        readySignal: CompletableDeferred<Result<Unit>>,
    ) {
        try {
            for (item in channel) {
                val ready = readySignal.await()
                if (ready.isFailure) {
                    val err = ready.exceptionOrNull() ?: IllegalStateException("Session failed before running")
                    synchronized(stateLock) {
                        if (currentSessionToken == runToken) {
                            queuedItems.remove(item.queueId)
                            publishQueuedPromptsLocked()
                        }
                    }
                    item.dispatchCompletion.complete(Result.failure(err))
                    continue
                }

                // Wait for any previously running turn to conclude before writing the next turn to stdin.
                val priorLatch = synchronized(stateLock) { activeTurnLatch }
                priorLatch?.await()

                val claimed = synchronized(stateLock) {
                    if (currentSessionToken != runToken) {
                        null
                    } else {
                        val validItem = queuedItems.remove(item.queueId) ?: return@synchronized null
                        publishQueuedPromptsLocked()
                        val turnNumber = _state.value.turns.size + 1
                        val turnSnapshot = ConversationTurnSnapshot(
                            turnId = validItem.queueId,
                            turnNumber = turnNumber,
                            userContent = validItem.content,
                            userDisplayText = validItem.displayText,
                            startedAtEpochMs = clockMs(),
                        )
                        val latch = CompletableDeferred<Unit>()
                        activeTurnLatch = latch
                        interruptRequestedForActiveTurn = false
                        awaitingLateInterruptedResult = false
                        _state.value = _state.value.copy(
                            phase = SessionPhase.STREAMING,
                            activeTurn = turnSnapshot,
                        )
                        turnSnapshot to latch
                    }
                } ?: continue

                val (turnSnapshot, turnLatch) = claimed
                foregroundServiceController?.syncState(
                    ForegroundServiceState.StreamingTurn(
                        turnNumber = turnSnapshot.turnNumber,
                        summary = turnSnapshot.userDisplayText.take(80),
                    ),
                )

                val writeResult = processManager.writeStdinLine(item.ndjsonLine)
                if (writeResult.isFailure) {
                    val err = writeResult.exceptionOrNull()
                        ?: IllegalStateException("Failed to write user NDJSON line to stdin")
                    var erroredTurn: ConversationTurnSnapshot? = null
                    synchronized(stateLock) {
                        if (currentSessionToken == runToken &&
                            _state.value.activeTurn?.turnId == turnSnapshot.turnId
                        ) {
                            val failedTurn = _state.value.activeTurn!!.copy(
                                status = TurnStatus.ERROR,
                                errorMessage = err.message ?: "Failed to write stdin",
                                completedAtEpochMs = clockMs(),
                            )
                            erroredTurn = failedTurn
                            val nextPhase = if (_state.value.processState is AgyProcessState.Running) {
                                SessionPhase.ACTIVE_IDLE
                            } else {
                                _state.value.phase
                            }
                            _state.value = _state.value.copy(
                                phase = nextPhase,
                                turns = _state.value.turns + failedTurn,
                                activeTurn = null,
                                lastError = failedTurn.errorMessage,
                            )
                            completeTurnWaiterLocked(failedTurn.turnId, Result.success(failedTurn))
                            if (activeTurnLatch === turnLatch) {
                                activeTurnLatch = null
                            }
                        }
                    }
                    turnLatch.complete(Unit)
                    item.dispatchCompletion.complete(Result.failure(err))
                    erroredTurn?.let { _events.emit(StreamSessionEvent.TurnCompleted(it)) }
                    if (_state.value.phase == SessionPhase.ACTIVE_IDLE) {
                        foregroundServiceController?.syncState(ForegroundServiceState.ActiveIdle)
                    }
                    continue
                }

                item.dispatchCompletion.complete(Result.success(turnSnapshot.turnId))
                turnLatch.await()
            }
        } catch (_: CancellationException) {
            // Normal shutdown.
        }
    }

    private suspend fun handleProcessState(
        runToken: Long,
        procState: AgyProcessState,
        readySignal: CompletableDeferred<Result<Unit>>,
    ) {
        val eventsToEmit = mutableListOf<StreamSessionEvent>()
        var shouldStopForeground = false
        var fgState: ForegroundServiceState? = null

        synchronized(stateLock) {
            if (currentSessionToken != runToken) return

            when (procState) {
                is AgyProcessState.Idle -> {
                    _state.value = _state.value.copy(processState = procState)
                }

                is AgyProcessState.Starting -> {
                    _state.value = _state.value.copy(
                        phase = SessionPhase.STARTING,
                        processState = procState,
                    )
                    fgState = ForegroundServiceState.ActiveIdle
                }

                is AgyProcessState.Running -> {
                    val convId = procState.conversationId?.takeIf { it.isNotBlank() }
                        ?: _state.value.conversationId
                    val nextPhase = if (_state.value.activeTurn != null) {
                        SessionPhase.STREAMING
                    } else {
                        SessionPhase.ACTIVE_IDLE
                    }
                    _state.value = _state.value.copy(
                        phase = nextPhase,
                        conversationId = convId,
                        processState = procState,
                    )
                    if (!readySignal.isCompleted) {
                        readySignal.complete(Result.success(Unit))
                    }
                    if (_state.value.activeTurn == null) {
                        fgState = ForegroundServiceState.ActiveIdle
                    }
                }

                is AgyProcessState.Stopping -> {
                    _state.value = _state.value.copy(
                        phase = SessionPhase.STOPPING,
                        processState = procState,
                    )
                }

                is AgyProcessState.Exited -> {
                    val error = IllegalStateException(
                        "Process exited (code=${procState.exitCode}${procState.reason?.let { ", reason=$it" }.orEmpty()})",
                    )
                    if (!readySignal.isCompleted) {
                        readySignal.complete(Result.failure(error))
                    }
                    failAllQueuedItemsLocked(error)
                    val closedTurn = finalizeActiveTurnOnTerminationLocked(
                        status = if (interruptRequestedForActiveTurn) TurnStatus.INTERRUPTED else TurnStatus.ERROR,
                        errorMessage = if (procState.exitCode == 0 && interruptRequestedForActiveTurn) {
                            null
                        } else {
                            error.message
                        },
                    )
                    closedTurn?.let { eventsToEmit.add(StreamSessionEvent.TurnCompleted(it)) }
                    eventsToEmit.add(StreamSessionEvent.ProcessExited(procState.exitCode, procState.reason))
                    _state.value = _state.value.copy(
                        phase = SessionPhase.ENDED,
                        processState = procState,
                        lastError = if (procState.exitCode != 0) error.message else _state.value.lastError,
                    )
                    inputChannel?.close()
                    shouldStopForeground = true
                }

                is AgyProcessState.Failed -> {
                    val error = procState.cause ?: IllegalStateException(procState.message)
                    if (!readySignal.isCompleted) {
                        readySignal.complete(Result.failure(error))
                    }
                    failAllQueuedItemsLocked(error)
                    val closedTurn = finalizeActiveTurnOnTerminationLocked(
                        status = TurnStatus.ERROR,
                        errorMessage = procState.message,
                    )
                    closedTurn?.let { eventsToEmit.add(StreamSessionEvent.TurnCompleted(it)) }
                    _state.value = _state.value.copy(
                        phase = SessionPhase.FAILED,
                        processState = procState,
                        lastError = procState.message,
                    )
                    inputChannel?.close()
                    shouldStopForeground = true
                }
            }
        }

        if (shouldStopForeground) {
            foregroundServiceController?.stopService()
        } else {
            fgState?.let { foregroundServiceController?.syncState(it) }
        }
        eventsToEmit.forEach { _events.emit(it) }
    }

    private suspend fun handleStdoutLine(runToken: Long, rawLine: String) {
        if (rawLine.isBlank()) return

        val parsed = StreamJsonCodec.parseOutputLine(rawLine)
        if (parsed.isFailure) {
            val errMsg = parsed.exceptionOrNull()?.message ?: "Malformed NDJSON line"
            synchronized(stateLock) {
                if (currentSessionToken != runToken) return
                _state.value = _state.value.copy(
                    parseErrorCount = _state.value.parseErrorCount + 1,
                    lastError = errMsg,
                )
            }
            _events.emit(StreamSessionEvent.MalformedOutputLine(rawLine = rawLine, errorMessage = errMsg))
            return
        }

        when (val event = parsed.getOrThrow()) {
            is StreamOutputEvent.Init -> handleInitEvent(runToken, event)
            is StreamOutputEvent.StepUpdate -> handleStepUpdateEvent(runToken, event.stepUpdate)
            is StreamOutputEvent.Result -> handleResultEvent(runToken, event.result)
            is StreamOutputEvent.Unknown -> handleUnknownEvent(runToken, event)
        }
    }

    private suspend fun handleInitEvent(runToken: Long, event: StreamOutputEvent.Init) {
        synchronized(stateLock) {
            if (currentSessionToken != runToken) return
            _state.value = _state.value.copy(
                conversationId = event.conversationId.takeIf { it.isNotBlank() } ?: _state.value.conversationId,
                initPayload = event.init,
            )
        }
        _events.emit(StreamSessionEvent.SessionInitialized(event.conversationId, event.init))
    }

    private suspend fun handleStepUpdateEvent(runToken: Long, step: StepUpdatePayload) {
        val eventsToEmit = mutableListOf<StreamSessionEvent>()

        synchronized(stateLock) {
            if (currentSessionToken != runToken) return

            val tokenState = tokenAggregator.onStepUpdate(step)
            val resolvedConvId = _state.value.conversationId ?: step.conversationId.takeIf { it.isNotBlank() }

            var turn = _state.value.activeTurn
            if (turn == null) {
                val nextTurnNumber = _state.value.turns.size + 1
                turn = ConversationTurnSnapshot(
                    turnId = idGenerator(),
                    turnNumber = nextTurnNumber,
                    userContent = UserMessageContent.PlainText(""),
                    userDisplayText = "",
                    startedAtEpochMs = clockMs(),
                )
            }

            val stepTypeLower = step.stepType.lowercase()
            val isThinkingStep = stepTypeLower == "thinking" ||
                stepTypeLower == "thought" ||
                stepTypeLower == "reasoning"
            val isUserInputStep = stepTypeLower == "user_input"
            val isToolStep = stepTypeLower == "tool" ||
                stepTypeLower == "tool_call" ||
                step.toolName != null ||
                step.toolInfo != null

            var updatedAssistantText = turn.assistantText
            var updatedThinkingText = turn.thinkingText
            var updatedToolCalls = turn.toolCalls
            var updatedSubagents = turn.subagents

            val delta = step.textDelta
            if (!delta.isNullOrEmpty() && !isUserInputStep && !isToolStep) {
                if (isThinkingStep) {
                    updatedThinkingText += delta
                    eventsToEmit.add(
                        StreamSessionEvent.TextDeltaReceived(
                            turnNumber = turn.turnNumber,
                            stepIndex = step.stepIndex,
                            delta = delta,
                            isThinking = true,
                        ),
                    )
                } else {
                    updatedAssistantText += delta
                    eventsToEmit.add(
                        StreamSessionEvent.TextDeltaReceived(
                            turnNumber = turn.turnNumber,
                            stepIndex = step.stepIndex,
                            delta = delta,
                            isThinking = false,
                        ),
                    )
                }
            }

            if (isToolStep) {
                val toolName = step.toolInfo?.name ?: step.toolName ?: "unknown_tool"
                val toolStatus = when {
                    step.toolInfo?.error != null -> ToolCallStatus.FAILED
                    step.state == StepState.DONE -> ToolCallStatus.SUCCEEDED
                    else -> ToolCallStatus.RUNNING
                }
                val snapshot = ToolCallSnapshot(
                    stepIndex = step.stepIndex,
                    toolName = toolName,
                    status = toolStatus,
                    parameters = step.toolInfo?.parameters,
                    output = step.toolInfo?.output,
                    errorType = step.toolInfo?.error?.type,
                    errorMessage = step.toolInfo?.error?.message,
                    durationSeconds = step.durationSeconds,
                )
                updatedToolCalls = upsertToolCall(updatedToolCalls, snapshot)
                eventsToEmit.add(StreamSessionEvent.ToolUpdated(turn.turnNumber, snapshot))
            }

            val incomingSubagents = step.subagentInfo?.subagents.orEmpty()
            if (incomingSubagents.isNotEmpty()) {
                updatedSubagents = mergeSubagents(updatedSubagents, incomingSubagents)
            }

            val updatedTurn = turn.copy(
                assistantText = updatedAssistantText,
                thinkingText = updatedThinkingText,
                toolCalls = updatedToolCalls,
                subagents = updatedSubagents,
            )

            _state.value = _state.value.copy(
                phase = SessionPhase.STREAMING,
                conversationId = resolvedConvId,
                activeTurn = updatedTurn,
                tokenUsage = tokenState,
            )
        }

        eventsToEmit.forEach { _events.emit(it) }
    }

    private suspend fun handleResultEvent(runToken: Long, result: ResultPayload) {
        var completedTurn: ConversationTurnSnapshot? = null
        var syncIdleForeground = false

        synchronized(stateLock) {
            if (currentSessionToken != runToken) return

            val resolvedConvId = _state.value.conversationId ?: result.conversationId.takeIf { it.isNotBlank() }
            val currentActive = _state.value.activeTurn

            if (currentActive == null && awaitingLateInterruptedResult && _state.value.turns.isNotEmpty()) {
                // Reconcile late `result` onto the just-interrupted turn without duplicating turn entries.
                val lastTurn = _state.value.turns.last()
                val metrics = tokenAggregator.onTurnResult(result)
                val reconciled = lastTurn.copy(
                    assistantText = lastTurn.assistantText.ifEmpty { result.response },
                    resultStatus = result.status,
                    durationSeconds = result.durationSeconds,
                    structuredOutput = result.structuredOutput ?: lastTurn.structuredOutput,
                    tokenMetrics = metrics,
                    errorMessage = result.error ?: lastTurn.errorMessage,
                )
                awaitingLateInterruptedResult = false
                _state.value = _state.value.copy(
                    conversationId = resolvedConvId,
                    turns = _state.value.turns.dropLast(1) + reconciled,
                    tokenUsage = tokenAggregator.state.value,
                )
                return
            }

            val baseTurn = currentActive ?: ConversationTurnSnapshot(
                turnId = idGenerator(),
                turnNumber = if (result.numTurns > 0) result.numTurns else _state.value.turns.size + 1,
                userContent = UserMessageContent.PlainText(""),
                userDisplayText = "",
                startedAtEpochMs = clockMs(),
            )

            val metrics = tokenAggregator.onTurnResult(result)
            val turnStatus = when {
                result.status == ResultStatus.CANCELED || result.status == ResultStatus.INTERRUPTED -> {
                    TurnStatus.INTERRUPTED
                }
                result.status == ResultStatus.ERROR || result.status == ResultStatus.INVALID || result.error != null -> {
                    TurnStatus.ERROR
                }
                else -> TurnStatus.COMPLETED
            }

            val assembledText = baseTurn.assistantText.ifEmpty { result.response }
            val finishedTurn = baseTurn.copy(
                assistantText = assembledText,
                status = turnStatus,
                resultStatus = result.status,
                errorMessage = result.error,
                durationSeconds = result.durationSeconds,
                structuredOutput = result.structuredOutput,
                tokenMetrics = metrics,
                completedAtEpochMs = clockMs(),
            )

            awaitingLateInterruptedResult = false
            interruptRequestedForActiveTurn = false

            val nextPhase = when (_state.value.processState) {
                is AgyProcessState.Running -> SessionPhase.ACTIVE_IDLE
                is AgyProcessState.Exited -> SessionPhase.ENDED
                is AgyProcessState.Failed -> SessionPhase.FAILED
                else -> _state.value.phase
            }
            syncIdleForeground = nextPhase == SessionPhase.ACTIVE_IDLE

            _state.value = _state.value.copy(
                phase = nextPhase,
                conversationId = resolvedConvId,
                turns = _state.value.turns + finishedTurn,
                activeTurn = null,
                tokenUsage = tokenAggregator.state.value,
                lastError = if (turnStatus == TurnStatus.ERROR) result.error ?: _state.value.lastError else _state.value.lastError,
            )
            completeTurnWaiterLocked(finishedTurn.turnId, Result.success(finishedTurn))
            activeTurnLatch?.complete(Unit)
            activeTurnLatch = null
            completedTurn = finishedTurn
        }

        if (syncIdleForeground) {
            foregroundServiceController?.syncState(ForegroundServiceState.ActiveIdle)
        }
        completedTurn?.let { _events.emit(StreamSessionEvent.TurnCompleted(it)) }
    }

    private suspend fun handleUnknownEvent(runToken: Long, event: StreamOutputEvent.Unknown) {
        val errorMessage = if (event.eventType.equals("error", ignoreCase = true)) {
            extractErrorMessage(event.raw)
        } else {
            null
        }

        synchronized(stateLock) {
            if (currentSessionToken != runToken) return
            _state.value = _state.value.copy(
                unknownEventCount = _state.value.unknownEventCount + 1,
                lastError = errorMessage ?: _state.value.lastError,
            )
        }

        if (errorMessage != null) {
            _events.emit(StreamSessionEvent.StreamErrorEvent(errorMessage, event.raw))
        } else {
            _events.emit(StreamSessionEvent.UnknownOutputEvent(event.eventType, event.raw))
        }
    }

    private suspend fun handleStderrLine(runToken: Long, line: String) {
        synchronized(stateLock) {
            if (currentSessionToken != runToken) return
            if (stderrBuffer.size >= maxStderrLines) {
                stderrBuffer.removeFirst()
            }
            stderrBuffer.addLast(line)
            _state.value = _state.value.copy(stderrTail = stderrBuffer.toList())
        }
        _events.emit(StreamSessionEvent.StderrReceived(line))
    }

    private fun finalizeActiveTurnOnTerminationLocked(
        status: TurnStatus,
        errorMessage: String?,
    ): ConversationTurnSnapshot? {
        val active = _state.value.activeTurn ?: run {
            activeTurnLatch?.complete(Unit)
            activeTurnLatch = null
            return null
        }
        tokenAggregator.discardInFlightTurn()
        val closedTurn = active.copy(
            status = status,
            errorMessage = errorMessage ?: active.errorMessage,
            completedAtEpochMs = clockMs(),
        )
        _state.value = _state.value.copy(
            turns = _state.value.turns + closedTurn,
            activeTurn = null,
            tokenUsage = tokenAggregator.state.value,
        )
        completeTurnWaiterLocked(closedTurn.turnId, Result.success(closedTurn))
        activeTurnLatch?.complete(Unit)
        activeTurnLatch = null
        return closedTurn
    }

    private fun failAllQueuedItemsLocked(cause: Throwable) {
        if (queuedItems.isEmpty()) return
        val items = queuedItems.values.toList()
        queuedItems.clear()
        publishQueuedPromptsLocked()
        items.forEach { item ->
            item.dispatchCompletion.complete(Result.failure(cause))
            completeTurnWaiterLocked(item.queueId, Result.failure(cause))
        }
    }

    private fun completeTurnWaiterLocked(
        turnId: String,
        result: Result<ConversationTurnSnapshot>,
    ) {
        turnCompletionWaiters.remove(turnId)?.complete(result)
    }

    private fun publishQueuedPromptsLocked() {
        _state.value = _state.value.copy(
            queuedPrompts = queuedItems.values.map {
                QueuedPromptSnapshot(
                    queueId = it.queueId,
                    displayText = it.displayText,
                    enqueuedAtEpochMs = it.enqueuedAtEpochMs,
                )
            },
        )
    }

    private fun cleanupSessionResourcesLocked(reason: String) {
        val jobToCancel: Job?
        synchronized(stateLock) {
            inputChannel?.close()
            inputChannel = null
            val error = CancellationException(reason)
            if (runningSignal?.isCompleted == false) {
                runningSignal?.complete(Result.failure(error))
            }
            runningSignal = null
            activeTurnLatch?.complete(Unit)
            activeTurnLatch = null
            failAllQueuedItemsLocked(error)
            if (turnCompletionWaiters.isNotEmpty()) {
                val leftover = turnCompletionWaiters.values.toList()
                turnCompletionWaiters.clear()
                leftover.forEach { it.complete(Result.failure(error)) }
            }
            jobToCancel = sessionJob
            sessionJob = null
        }
        jobToCancel?.cancel()
    }

    private fun upsertToolCall(
        existing: List<ToolCallSnapshot>,
        incoming: ToolCallSnapshot,
    ): List<ToolCallSnapshot> {
        val index = existing.indexOfFirst { it.stepIndex == incoming.stepIndex }
        return if (index >= 0) {
            existing.toMutableList().apply { set(index, incoming) }
        } else {
            existing + incoming
        }
    }

    private fun mergeSubagents(
        existing: List<SubagentDescriptor>,
        incoming: List<SubagentDescriptor>,
    ): List<SubagentDescriptor> {
        val merged = existing.toMutableList()
        incoming.forEach { candidate ->
            val existingIndex = if (!candidate.conversationId.isNullOrBlank()) {
                merged.indexOfFirst { it.conversationId == candidate.conversationId }
            } else {
                -1
            }
            if (existingIndex >= 0) {
                merged[existingIndex] = candidate
            } else {
                merged.add(candidate)
            }
        }
        return merged
    }

    private fun extractErrorMessage(raw: JsonObject): String {
        val msgElement = raw["message"] ?: raw["error"]
        return when (msgElement) {
            is JsonPrimitive -> msgElement.contentOrNull ?: raw.toString()
            is JsonObject -> msgElement["message"]?.jsonPrimitive?.contentOrNull ?: msgElement.toString()
            else -> raw.toString()
        }
    }

    private fun isLocalSlashCommand(trimmedInput: String): Boolean =
        LOCAL_SLASH_COMMAND_REGEX.matches(trimmedInput)

    companion object {
        private val LOCAL_SLASH_COMMAND_REGEX = Regex(
            """^/(?:model|models|usage|help|status|clear|compact|exit|quit|login|logout|tools|agent|effort)(?:\s+.*)?$""",
            RegexOption.IGNORE_CASE,
        )
    }
}
