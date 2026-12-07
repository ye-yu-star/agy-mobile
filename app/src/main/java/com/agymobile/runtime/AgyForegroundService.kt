package com.agymobile.runtime

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.agymobile.R
import com.agymobile.contract.AgyForegroundServiceController
import com.agymobile.contract.ForegroundServiceState
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface ForegroundServiceAction {
    data object InterruptTurn : ForegroundServiceAction
    data object StopRequested : ForegroundServiceAction
}

interface ForegroundServiceIntentDispatcher {
    fun startOrUpdate(context: Context, state: ForegroundServiceState): Result<Unit>
    fun stop(context: Context): Result<Unit>
}

object AndroidForegroundServiceIntentDispatcher : ForegroundServiceIntentDispatcher {
    override fun startOrUpdate(context: Context, state: ForegroundServiceState): Result<Unit> = runCatching {
        val intent = AgyForegroundService.createSyncIntent(context, state)
        ContextCompat.startForegroundService(context, intent)
    }

    override fun stop(context: Context): Result<Unit> = runCatching {
        context.stopService(Intent(context, AgyForegroundService::class.java))
        Unit
    }
}

internal object AgyForegroundServiceBridge {
    private val _actions = MutableSharedFlow<ForegroundServiceAction>(
        replay = 0,
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val actions: SharedFlow<ForegroundServiceAction> = _actions.asSharedFlow()

    private val _serviceState = MutableStateFlow<ForegroundServiceState>(ForegroundServiceState.Stopped)
    val serviceState: StateFlow<ForegroundServiceState> = _serviceState.asStateFlow()

    fun updateState(state: ForegroundServiceState) {
        _serviceState.value = state
    }

    fun emitAction(action: ForegroundServiceAction) {
        _actions.tryEmit(action)
    }
}

/**
 * Coordinates [AgyForegroundService] lifecycle and notification updates to keep native `libagy.so`
 * sessions alive across background transitions on Android API 26–34+.
 */
class AndroidAgyForegroundServiceController(
    context: Context,
    private val dispatcher: ForegroundServiceIntentDispatcher = AndroidForegroundServiceIntentDispatcher,
    private val useSharedBridge: Boolean = true,
) : AgyForegroundServiceController {

    private val appContext: Context = context.applicationContext ?: context
    private val localState = MutableStateFlow<ForegroundServiceState>(ForegroundServiceState.Stopped)

    override val serviceState: StateFlow<ForegroundServiceState>
        get() = if (useSharedBridge) AgyForegroundServiceBridge.serviceState else localState.asStateFlow()

    val actions: Flow<ForegroundServiceAction> = AgyForegroundServiceBridge.actions

    override fun syncState(state: ForegroundServiceState) {
        if (state is ForegroundServiceState.Stopped) {
            stopService()
            return
        }
        setState(state)
        dispatcher.startOrUpdate(appContext, state)
    }

    override fun stopService() {
        setState(ForegroundServiceState.Stopped)
        dispatcher.stop(appContext)
    }

    private fun setState(state: ForegroundServiceState) {
        localState.value = state
        if (useSharedBridge) {
            AgyForegroundServiceBridge.updateState(state)
        }
    }
}

/**
 * Android `dataSync` foreground service presenting a low-intrusion persistent notification
 * while `libagy.so` is active, supporting safe turn interruption and service shutdown actions.
 */
class AgyForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_SERVICE -> {
                AgyForegroundServiceBridge.updateState(ForegroundServiceState.Stopped)
                AgyForegroundServiceBridge.emitAction(ForegroundServiceAction.StopRequested)
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_INTERRUPT_TURN -> {
                AgyForegroundServiceBridge.emitAction(ForegroundServiceAction.InterruptTurn)
                val current = AgyForegroundServiceBridge.serviceState.value
                val stateToDisplay = if (current is ForegroundServiceState.Stopped) {
                    ForegroundServiceState.ActiveIdle
                } else {
                    current
                }
                promoteToForeground(stateToDisplay)
                return START_NOT_STICKY
            }

            else -> {
                val targetState = parseStateFromIntent(intent)
                AgyForegroundServiceBridge.updateState(targetState)
                promoteToForeground(targetState)
                return START_NOT_STICKY
            }
        }
    }

    override fun onDestroy() {
        AgyForegroundServiceBridge.updateState(ForegroundServiceState.Stopped)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private fun parseStateFromIntent(intent: Intent?): ForegroundServiceState {
        if (intent == null) return ForegroundServiceState.ActiveIdle
        return when (intent.getStringExtra(EXTRA_STATE_MODE)) {
            STATE_MODE_STREAMING -> ForegroundServiceState.StreamingTurn(
                turnNumber = intent.getIntExtra(EXTRA_TURN_NUMBER, 1).coerceAtLeast(1),
                summary = intent.getStringExtra(EXTRA_SUMMARY).orEmpty(),
            )

            else -> ForegroundServiceState.ActiveIdle
        }
    }

    private fun promoteToForeground(state: ForegroundServiceState) {
        ensureNotificationChannel()
        val notification = buildNotification(state)
        val foregroundType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        ServiceCompat.startForeground(
            this,
            AgyForegroundServiceController.FOREGROUND_NOTIFICATION_ID,
            notification,
            foregroundType,
        )
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(AgyForegroundServiceController.NOTIFICATION_CHANNEL_ID) != null) {
            return
        }
        val channel = NotificationChannel(
            AgyForegroundServiceController.NOTIFICATION_CHANNEL_ID,
            CHANNEL_NAME,
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = CHANNEL_DESCRIPTION
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
            setSound(null, null)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(state: ForegroundServiceState): Notification {
        val builder = NotificationCompat.Builder(
            this,
            AgyForegroundServiceController.NOTIFICATION_CHANNEL_ID,
        )
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)

        createContentPendingIntent()?.let { builder.setContentIntent(it) }

        when (state) {
            is ForegroundServiceState.StreamingTurn -> {
                builder
                    .setContentTitle("AGY Mobile 运行中 · 第 ${state.turnNumber} 轮")
                    .setContentText(state.summary.ifBlank { "正在执行推理与工具调用…" })
                    .addAction(0, "中断本轮", createActionPendingIntent(ACTION_INTERRUPT_TURN, REQUEST_CODE_INTERRUPT))
                    .addAction(0, "停止服务", createActionPendingIntent(ACTION_STOP_SERVICE, REQUEST_CODE_STOP))
            }

            ForegroundServiceState.ActiveIdle,
            ForegroundServiceState.Stopped -> {
                builder
                    .setContentTitle("AGY Mobile 会话保活中")
                    .setContentText("本地运行时待命，点击返回对话")
                    .addAction(0, "停止服务", createActionPendingIntent(ACTION_STOP_SERVICE, REQUEST_CODE_STOP))
            }
        }

        return builder.build()
    }

    private fun createContentPendingIntent(): PendingIntent? {
        val launchIntent = packageManager?.getLaunchIntentForPackage(packageName)
            ?: Intent().setComponent(ComponentName(this, MAIN_ACTIVITY_CLASS_NAME)).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
        return PendingIntent.getActivity(
            this,
            REQUEST_CODE_OPEN_APP,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun createActionPendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, AgyForegroundService::class.java).apply {
            this.action = action
        }
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        const val ACTION_SYNC_STATE: String = "com.agymobile.runtime.action.SYNC_STATE"
        const val ACTION_INTERRUPT_TURN: String = "com.agymobile.runtime.action.INTERRUPT_TURN"
        const val ACTION_STOP_SERVICE: String = "com.agymobile.runtime.action.STOP_SERVICE"

        private const val EXTRA_STATE_MODE: String = "extra_state_mode"
        private const val EXTRA_TURN_NUMBER: String = "extra_turn_number"
        private const val EXTRA_SUMMARY: String = "extra_summary"
        private const val STATE_MODE_IDLE: String = "idle"
        private const val STATE_MODE_STREAMING: String = "streaming"

        private const val CHANNEL_NAME: String = "AGY Mobile 运行时保活"
        private const val CHANNEL_DESCRIPTION: String = "在 agy 会话期间保持后台连接与流式输出稳定"
        private const val MAIN_ACTIVITY_CLASS_NAME: String = "com.agymobile.MainActivity"

        private const val REQUEST_CODE_OPEN_APP: Int = 2001
        private const val REQUEST_CODE_INTERRUPT: Int = 2002
        private const val REQUEST_CODE_STOP: Int = 2003

        fun createSyncIntent(context: Context, state: ForegroundServiceState): Intent =
            Intent(context, AgyForegroundService::class.java).apply {
                action = ACTION_SYNC_STATE
                when (state) {
                    is ForegroundServiceState.StreamingTurn -> {
                        putExtra(EXTRA_STATE_MODE, STATE_MODE_STREAMING)
                        putExtra(EXTRA_TURN_NUMBER, state.turnNumber)
                        putExtra(EXTRA_SUMMARY, state.summary)
                    }

                    ForegroundServiceState.ActiveIdle,
                    ForegroundServiceState.Stopped -> {
                        putExtra(EXTRA_STATE_MODE, STATE_MODE_IDLE)
                    }
                }
            }
    }
}
