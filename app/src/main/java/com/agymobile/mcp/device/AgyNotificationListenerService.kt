package com.agymobile.mcp.device

import android.app.Notification
import android.app.RemoteInput
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.agymobile.contract.NotificationRecord
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicReference

/**
 * Abstraction for active notification listing and RemoteInput reply execution.
 */
interface DeviceNotificationProvider {
    val connectedFlow: StateFlow<Boolean>
    fun isConnected(): Boolean

    fun listNotifications(maxCount: Int = 20): List<NotificationRecord>

    fun listNotifications(
        maxCount: Int,
        blockedPackages: Set<String>,
        packageFilter: String?,
    ): List<NotificationRecord> = listNotifications(maxCount).filter { record ->
        val blocked = blockedPackages.any { it.trim().equals(record.packageName, ignoreCase = true) }
        val matchesPkg = packageFilter.isNullOrBlank() ||
            record.packageName.equals(packageFilter.trim(), ignoreCase = true)
        !blocked && matchesPkg
    }

    fun replyToNotification(key: String, replyText: String): Result<String>

    fun replyToNotification(
        key: String,
        replyText: String,
        blockedPackages: Set<String>,
    ): Result<String> = replyToNotification(key, replyText)
}

/**
 * Singleton lifecycle bridge connecting [AgyNotificationListenerService] to the Device MCP layer.
 * Never retains a strong reference beyond `onListenerDisconnected` / `onDestroy`.
 */
object DeviceNotificationBridge : DeviceNotificationProvider {
    const val DEFAULT_MAX_NOTIFICATIONS: Int = 20
    const val MAX_NOTIFICATIONS_LIMIT: Int = 100
    const val MAX_REPLY_TEXT_LENGTH: Int = 2_000

    private val serviceRef = AtomicReference<AgyNotificationListenerService?>(null)
    private val _connectedFlow = MutableStateFlow(false)
    override val connectedFlow: StateFlow<Boolean> = _connectedFlow.asStateFlow()

    internal fun attach(service: AgyNotificationListenerService) {
        serviceRef.set(service)
        _connectedFlow.value = true
    }

    internal fun detach(service: AgyNotificationListenerService) {
        serviceRef.compareAndSet(service, null)
        _connectedFlow.value = serviceRef.get() != null
    }

    override fun isConnected(): Boolean = serviceRef.get() != null

    override fun listNotifications(maxCount: Int): List<NotificationRecord> =
        listNotifications(
            maxCount = maxCount,
            blockedPackages = emptySet(),
            packageFilter = null,
        )

    override fun listNotifications(
        maxCount: Int,
        blockedPackages: Set<String>,
        packageFilter: String?,
    ): List<NotificationRecord> {
        val service = serviceRef.get() ?: return emptyList()
        val limit = maxCount.coerceIn(1, MAX_NOTIFICATIONS_LIMIT)
        val filterPkg = packageFilter?.trim()?.takeIf { it.isNotEmpty() }
        val pm = runCatching { service.applicationContext.packageManager }.getOrNull()
        val active = runCatching { service.activeNotifications }.getOrNull() ?: return emptyList()

        return active.asSequence()
            .filterNotNull()
            .filter { sbn ->
                val pkg = sbn.packageName.orEmpty().trim()
                val blocked = blockedPackages.any { it.trim().equals(pkg, ignoreCase = true) }
                val matchesFilter = filterPkg == null || pkg.equals(filterPkg, ignoreCase = true)
                pkg.isNotEmpty() && !blocked && matchesFilter
            }
            .sortedByDescending { it.postTime }
            .take(limit)
            .map { sbn -> toNotificationRecord(sbn, pm) }
            .toList()
    }

    override fun replyToNotification(key: String, replyText: String): Result<String> =
        replyToNotification(
            key = key,
            replyText = replyText,
            blockedPackages = emptySet(),
        )

    override fun replyToNotification(
        key: String,
        replyText: String,
        blockedPackages: Set<String>,
    ): Result<String> {
        val cleanKey = key.trim()
        if (cleanKey.isEmpty()) {
            return Result.failure(IllegalArgumentException("Notification key must not be blank."))
        }
        val cleanReply = replyText.trim()
        if (cleanReply.isEmpty()) {
            return Result.failure(IllegalArgumentException("Reply text must not be blank."))
        }
        if (cleanReply.length > MAX_REPLY_TEXT_LENGTH) {
            return Result.failure(
                IllegalArgumentException("Reply text exceeds $MAX_REPLY_TEXT_LENGTH characters."),
            )
        }

        val service = serviceRef.get()
            ?: return Result.failure(
                IllegalStateException("NotificationListenerService is not connected."),
            )

        val active = runCatching { service.activeNotifications }.getOrNull()
            ?: return Result.failure(IllegalStateException("Unable to inspect active notifications."))
        val target = active.firstOrNull { it != null && it.key == cleanKey }
            ?: return Result.failure(NoSuchElementException("Active notification not found for key '$cleanKey'."))

        val pkg = target.packageName.orEmpty().trim()
        if (blockedPackages.any { it.trim().equals(pkg, ignoreCase = true) }) {
            return Result.failure(
                SecurityException("Notifications from blocked package '$pkg' cannot be replied to."),
            )
        }

        val replyAction = findReplyAction(target.notification)
            ?: return Result.failure(
                UnsupportedOperationException("Notification '$cleanKey' does not expose a RemoteInput reply action."),
            )

        val remoteInputs = replyAction.remoteInputs
        if (remoteInputs.isNullOrEmpty() || replyAction.actionIntent == null) {
            return Result.failure(
                UnsupportedOperationException("Notification '$cleanKey' lacks a valid RemoteInput PendingIntent."),
            )
        }

        return runCatching {
            val fillInIntent = Intent()
            val resultsBundle = Bundle()
            for (remoteInput in remoteInputs) {
                resultsBundle.putCharSequence(remoteInput.resultKey, cleanReply)
            }
            RemoteInput.addResultsToIntent(remoteInputs, fillInIntent, resultsBundle)
            replyAction.actionIntent.send(service.applicationContext, 0, fillInIntent)
            // Never echo raw reply text in result summaries to preserve audit privacy.
            "Sent notification reply to '$pkg' (${cleanReply.length} chars)."
        }
    }

    private fun toNotificationRecord(
        sbn: StatusBarNotification,
        pm: android.content.pm.PackageManager?,
    ): NotificationRecord {
        val pkg = sbn.packageName.orEmpty()
        val appLabel = if (pm != null && pkg.isNotEmpty()) {
            runCatching {
                @Suppress("DEPRECATION")
                val info = pm.getApplicationInfo(pkg, 0)
                pm.getApplicationLabel(info).toString()
            }.getOrDefault(pkg)
        } else {
            pkg
        }
        val extras = sbn.notification?.extras
        val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val bigText = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()
        val regularText = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim()
        val bodyText = (bigText?.takeIf { it.isNotEmpty() } ?: regularText).orEmpty()
        val canReply = findReplyAction(sbn.notification) != null

        return NotificationRecord(
            key = sbn.key.orEmpty(),
            packageName = pkg,
            appLabel = appLabel,
            title = title,
            text = bodyText,
            postedAtMs = sbn.postTime,
            canReply = canReply,
        )
    }

    private fun findReplyAction(notification: Notification?): Notification.Action? {
        val actions = notification?.actions ?: return null
        return actions.firstOrNull { action ->
            action != null &&
                action.actionIntent != null &&
                !action.remoteInputs.isNullOrEmpty()
        }
    }
}

/**
 * Compliant Android [NotificationListenerService] bridging live notifications into [DeviceNotificationBridge].
 */
class AgyNotificationListenerService : NotificationListenerService() {
    override fun onListenerConnected() {
        super.onListenerConnected()
        DeviceNotificationBridge.attach(this)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        super.onNotificationPosted(sbn)
        DeviceNotificationBridge.attach(this)
    }

    override fun onListenerDisconnected() {
        DeviceNotificationBridge.detach(this)
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        DeviceNotificationBridge.detach(this)
        super.onDestroy()
    }
}
