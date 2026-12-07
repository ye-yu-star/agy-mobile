package com.agymobile.engine

import com.agymobile.contract.AgyForegroundServiceController
import com.agymobile.contract.AgyProcessConfig
import com.agymobile.contract.AgyProcessManager
import com.agymobile.contract.AgyProcessState
import com.agymobile.contract.ForegroundServiceState
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

internal class FakeAgyProcessManager(
    private val deferRunningState: Boolean = false,
) : AgyProcessManager {
    private val _state = MutableStateFlow<AgyProcessState>(AgyProcessState.Idle)
    override val state: StateFlow<AgyProcessState> = _state.asStateFlow()

    private val _stdoutLines = MutableSharedFlow<String>(
        replay = 0,
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.SUSPEND,
    )
    override val stdoutLines: Flow<String> = _stdoutLines.asSharedFlow()

    private val _stderrLines = MutableSharedFlow<String>(
        replay = 0,
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.SUSPEND,
    )
    override val stderrLines: Flow<String> = _stderrLines.asSharedFlow()

    val startedConfigs = mutableListOf<AgyProcessConfig>()
    val writtenStdinLines = mutableListOf<String>()
    val oneShotInvocations = mutableListOf<Pair<AgyProcessConfig, List<String>>>()

    var interruptCount: Int = 0
    var closeStdinCount: Int = 0
    var terminateCount: Int = 0

    var nextStartResult: Result<Unit> = Result.success(Unit)
    var nextWriteResult: Result<Unit> = Result.success(Unit)
    var nextInterruptResult: Result<Unit> = Result.success(Unit)
    var nextOneShotResult: Result<String> = Result.success("""{"ok":true}""")

    override suspend fun startSession(config: AgyProcessConfig): Result<Unit> {
        startedConfigs.add(config)
        if (nextStartResult.isFailure) {
            _state.value = AgyProcessState.Failed(
                message = nextStartResult.exceptionOrNull()?.message ?: "start failed",
                cause = nextStartResult.exceptionOrNull(),
            )
            return nextStartResult
        }
        _state.value = AgyProcessState.Starting(config.workspaceRoot)
        if (!deferRunningState) {
            _state.value = AgyProcessState.Running(
                pid = 1000L + startedConfigs.size,
                conversationId = config.conversationId,
                startedAtEpochMs = 1_000L,
            )
        }
        return Result.success(Unit)
    }

    fun transitionToRunning(conversationId: String? = null) {
        _state.value = AgyProcessState.Running(
            pid = 2000L,
            conversationId = conversationId,
            startedAtEpochMs = 1_500L,
        )
    }

    suspend fun emitStdout(line: String) {
        _stdoutLines.emit(line)
    }

    suspend fun emitStderr(line: String) {
        _stderrLines.emit(line)
    }

    fun emitExited(exitCode: Int, reason: String? = null) {
        _state.value = AgyProcessState.Exited(exitCode, reason)
    }

    fun emitFailed(message: String, cause: Throwable? = null) {
        _state.value = AgyProcessState.Failed(message, cause)
    }

    override suspend fun writeStdinLine(ndjsonLine: String): Result<Unit> {
        if (nextWriteResult.isFailure) {
            return nextWriteResult
        }
        writtenStdinLines.add(ndjsonLine)
        return Result.success(Unit)
    }

    override suspend fun closeStdinAndWait(timeoutMs: Long): Result<Int> {
        closeStdinCount += 1
        _state.value = AgyProcessState.Stopping
        _state.value = AgyProcessState.Exited(exitCode = 0, reason = "stdin closed")
        return Result.success(0)
    }

    override suspend fun interruptTurn(): Result<Unit> {
        interruptCount += 1
        return nextInterruptResult
    }

    override suspend fun terminate(): Result<Unit> {
        terminateCount += 1
        _state.value = AgyProcessState.Exited(exitCode = 143, reason = "terminated")
        return Result.success(Unit)
    }

    override suspend fun runOneShot(config: AgyProcessConfig, args: List<String>): Result<String> {
        oneShotInvocations.add(config to args)
        return nextOneShotResult
    }
}

internal class FakeForegroundServiceController : AgyForegroundServiceController {
    private val _serviceState = MutableStateFlow<ForegroundServiceState>(ForegroundServiceState.Stopped)
    override val serviceState: StateFlow<ForegroundServiceState> = _serviceState.asStateFlow()

    val stateHistory = mutableListOf<ForegroundServiceState>()
    var stopCallCount: Int = 0

    override fun syncState(state: ForegroundServiceState) {
        _serviceState.value = state
        stateHistory.add(state)
    }

    override fun stopService() {
        stopCallCount += 1
        _serviceState.value = ForegroundServiceState.Stopped
        stateHistory.add(ForegroundServiceState.Stopped)
    }
}
