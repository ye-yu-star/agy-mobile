package com.agymobile.mcp.device

import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiManager
import android.provider.AlarmClock
import android.provider.Settings
import kotlinx.serialization.Serializable
import java.net.URI
import kotlin.math.roundToInt

@Serializable
data class VolumeStatus(
    val stream: String,
    val volume: Int,
    val maxVolume: Int,
    val percent: Int,
)

@Serializable
data class BrightnessStatus(
    val brightness: Int,
    val maxBrightness: Int = 255,
    val percent: Int,
)

@Serializable
data class ConnectivityStatusSnapshot(
    val isNetworkConnected: Boolean,
    val wifiEnabled: Boolean,
    val wifiConnected: Boolean,
    val cellularConnected: Boolean,
    val vpnActive: Boolean,
    val bluetoothEnabled: Boolean,
)

/**
 * Pure-JVM security validators for system control actions (URI scheme allowlisting & stream allowlisting).
 */
object SystemControlSecurity {
    const val MAX_URL_LENGTH: Int = 2_048

    val ALLOWED_URI_SCHEMES: Set<String> = setOf("http", "https", "tel", "mailto", "geo")
    val ALLOWED_VOLUME_STREAMS: Set<String> = setOf("music", "media", "ring", "alarm")

    fun validateSafeUrlOrDeeplink(rawUrl: String): Result<String> {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("URL or deeplink must not be blank."))
        }
        if (trimmed.length > MAX_URL_LENGTH) {
            return Result.failure(
                IllegalArgumentException("URL exceeds maximum allowed length of $MAX_URL_LENGTH characters."),
            )
        }
        if (trimmed.any { ch -> ch.code < 0x20 || ch.code == 0x7F }) {
            return Result.failure(SecurityException("URL contains forbidden control characters."))
        }

        val colonIndex = trimmed.indexOf(':')
        if (colonIndex <= 0) {
            return Result.failure(IllegalArgumentException("URL must include an explicit scheme."))
        }
        val rawScheme = trimmed.substring(0, colonIndex)
        if (!isValidSchemeSyntax(rawScheme)) {
            return Result.failure(SecurityException("Malformed URI scheme '$rawScheme'."))
        }
        val scheme = rawScheme.lowercase()
        if (scheme !in ALLOWED_URI_SCHEMES) {
            return Result.failure(
                SecurityException("URI scheme '$scheme' is blocked; allowed schemes: $ALLOWED_URI_SCHEMES."),
            )
        }

        if (scheme == "http" || scheme == "https") {
            val parsed = runCatching { URI(trimmed) }.getOrElse { err ->
                return Result.failure(IllegalArgumentException("Invalid $scheme URI: ${err.message}"))
            }
            if (!parsed.scheme.equals(scheme, ignoreCase = true) || parsed.host.isNullOrBlank()) {
                return Result.failure(IllegalArgumentException("$scheme URI must contain a valid host."))
            }
        } else {
            val remainder = trimmed.substring(colonIndex + 1).trim()
            if (remainder.isEmpty()) {
                return Result.failure(IllegalArgumentException("$scheme URI requires a non-empty target."))
            }
        }

        return Result.success(trimmed)
    }

    fun normalizeVolumeStream(rawStream: String?): Result<String> {
        val candidate = rawStream?.trim()?.lowercase()?.ifEmpty { "music" } ?: "music"
        if (candidate !in ALLOWED_VOLUME_STREAMS) {
            return Result.failure(
                IllegalArgumentException(
                    "Unsupported volume stream '$candidate'; allowed: $ALLOWED_VOLUME_STREAMS.",
                ),
            )
        }
        return Result.success(if (candidate == "media") "music" else candidate)
    }

    private fun isValidSchemeSyntax(scheme: String): Boolean {
        if (scheme.isEmpty() || !scheme[0].isLetter()) return false
        return scheme.all { it.isLetterOrDigit() || it == '+' || it == '-' || it == '.' }
    }
}

/**
 * Compliant Android system control capability executor.
 */
interface SystemControlExecutor {
    fun getVolume(stream: String = "music"): Result<VolumeStatus>
    fun setVolume(stream: String = "music", percent: Int): Result<VolumeStatus>
    fun getBrightness(): Result<BrightnessStatus>
    fun setFlashlight(enabled: Boolean): Result<Boolean>
    fun getConnectivityStatus(): Result<ConnectivityStatusSnapshot>
    fun setAlarm(hour: Int, minute: Int, label: String? = null): Result<String>
    fun setTimer(seconds: Int, label: String? = null): Result<String>
    fun openUrlOrDeeplink(url: String): Result<String>
}

/**
 * Production Android system control executor backed by standard platform system services and Intents.
 */
class AndroidSystemControlExecutor(
    context: Context,
) : SystemControlExecutor {

    private val appContext: Context = context.applicationContext ?: context

    override fun getVolume(stream: String): Result<VolumeStatus> {
        val normalized = SystemControlSecurity.normalizeVolumeStream(stream).getOrElse {
            return Result.failure(it)
        }
        return runCatching {
            val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                ?: throw IllegalStateException("AudioManager unavailable.")
            val streamType = resolveAudioStreamType(normalized)
            val current = audioManager.getStreamVolume(streamType)
            val max = audioManager.getStreamMaxVolume(streamType).coerceAtLeast(1)
            val percent = ((current.toDouble() / max.toDouble()) * 100.0).roundToInt().coerceIn(0, 100)
            VolumeStatus(
                stream = normalized,
                volume = current,
                maxVolume = max,
                percent = percent,
            )
        }
    }

    override fun setVolume(stream: String, percent: Int): Result<VolumeStatus> {
        val normalized = SystemControlSecurity.normalizeVolumeStream(stream).getOrElse {
            return Result.failure(it)
        }
        if (percent !in 0..100) {
            return Result.failure(IllegalArgumentException("Volume percent must be in 0..100 (got $percent)."))
        }
        return runCatching {
            val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                ?: throw IllegalStateException("AudioManager unavailable.")
            val streamType = resolveAudioStreamType(normalized)
            val max = audioManager.getStreamMaxVolume(streamType).coerceAtLeast(1)
            val targetLevel = ((percent / 100.0) * max).roundToInt().coerceIn(0, max)
            audioManager.setStreamVolume(streamType, targetLevel, 0)
            val actual = audioManager.getStreamVolume(streamType)
            val actualPercent = ((actual.toDouble() / max.toDouble()) * 100.0).roundToInt().coerceIn(0, 100)
            VolumeStatus(
                stream = normalized,
                volume = actual,
                maxVolume = max,
                percent = actualPercent,
            )
        }
    }

    override fun getBrightness(): Result<BrightnessStatus> = runCatching {
        val value = Settings.System.getInt(appContext.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
            .coerceIn(0, 255)
        val percent = ((value / 255.0) * 100.0).roundToInt().coerceIn(0, 100)
        BrightnessStatus(
            brightness = value,
            maxBrightness = 255,
            percent = percent,
        )
    }

    override fun setFlashlight(enabled: Boolean): Result<Boolean> = runCatching {
        val cameraManager = appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            ?: throw IllegalStateException("CameraManager unavailable.")
        val cameraId = selectFlashCameraId(cameraManager)
            ?: throw UnsupportedOperationException("No camera with flash unit found on device.")
        cameraManager.setTorchMode(cameraId, enabled)
        enabled
    }

    override fun getConnectivityStatus(): Result<ConnectivityStatusSnapshot> = runCatching {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val caps = cm?.let { manager ->
            runCatching {
                manager.activeNetwork?.let { network -> manager.getNetworkCapabilities(network) }
            }.getOrNull()
        }
        val wifiConnected = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val cellularConnected = caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
        val vpnActive = caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        val networkConnected = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true

        val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val wifiEnabled = wifiManager?.let { wm ->
            runCatching { wm.isWifiEnabled }.getOrDefault(wifiConnected)
        } ?: wifiConnected

        val bluetoothEnabled = runCatching {
            val btManager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            btManager?.adapter?.isEnabled == true
        }.getOrDefault(false)

        ConnectivityStatusSnapshot(
            isNetworkConnected = networkConnected,
            wifiEnabled = wifiEnabled,
            wifiConnected = wifiConnected,
            cellularConnected = cellularConnected,
            vpnActive = vpnActive,
            bluetoothEnabled = bluetoothEnabled,
        )
    }

    override fun setAlarm(hour: Int, minute: Int, label: String?): Result<String> {
        if (hour !in 0..23) {
            return Result.failure(IllegalArgumentException("Alarm hour must be in 0..23 (got $hour)."))
        }
        if (minute !in 0..59) {
            return Result.failure(IllegalArgumentException("Alarm minute must be in 0..59 (got $minute)."))
        }
        return runCatching {
            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, hour)
                putExtra(AlarmClock.EXTRA_MINUTES, minute)
                putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                label?.trim()?.takeIf { it.isNotEmpty() }?.let {
                    putExtra(AlarmClock.EXTRA_MESSAGE, it)
                }
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(intent)
            String.format("%02d:%02d", hour, minute).let { formatted ->
                "Opened alarm clock intent for $formatted"
            }
        }
    }

    override fun setTimer(seconds: Int, label: String?): Result<String> {
        if (seconds !in 1..86_400) {
            return Result.failure(IllegalArgumentException("Timer seconds must be in 1..86400 (got $seconds)."))
        }
        return runCatching {
            val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                label?.trim()?.takeIf { it.isNotEmpty() }?.let {
                    putExtra(AlarmClock.EXTRA_MESSAGE, it)
                }
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(intent)
            "Opened timer intent for ${seconds}s"
        }
    }

    override fun openUrlOrDeeplink(url: String): Result<String> {
        val validUrl = SystemControlSecurity.validateSafeUrlOrDeeplink(url).getOrElse {
            return Result.failure(it)
        }
        return runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(validUrl)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(intent)
            "Opened URI scheme '${validUrl.substringBefore(':').lowercase()}'"
        }
    }

    private fun resolveAudioStreamType(normalizedStream: String): Int = when (normalizedStream) {
        "ring" -> AudioManager.STREAM_RING
        "alarm" -> AudioManager.STREAM_ALARM
        else -> AudioManager.STREAM_MUSIC
    }

    private fun selectFlashCameraId(cameraManager: CameraManager): String? {
        var fallbackId: String? = null
        for (id in cameraManager.cameraIdList) {
            val chars = runCatching { cameraManager.getCameraCharacteristics(id) }.getOrNull() ?: continue
            val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            if (!hasFlash) continue
            val lensFacing = chars.get(CameraCharacteristics.LENS_FACING)
            if (lensFacing == CameraCharacteristics.LENS_FACING_BACK) {
                return id
            }
            if (fallbackId == null) {
                fallbackId = id
            }
        }
        return fallbackId
    }
}
