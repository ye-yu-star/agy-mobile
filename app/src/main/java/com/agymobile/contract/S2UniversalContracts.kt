package com.agymobile.contract

import kotlinx.serialization.Serializable

/**
 * Supported external secondary LLM protocols for BYO-API universal tool loop routing.
 */
@Serializable
enum class SecondaryApiProtocol {
    OPENAI_COMPATIBLE,
    GEMINI_API,
    ANTHROPIC_API,
}

/**
 * Non-secret metadata for a user-configured secondary LLM API profile.
 * Actual API keys are stored encrypted in `SecondaryApiKeyVault` via [keyAlias].
 */
@Serializable
data class SecondaryApiProfile(
    val id: String,
    val name: String,
    val protocol: SecondaryApiProtocol,
    val baseUrl: String,
    val modelId: String,
    val keyAlias: String,
    val maskedKeyPreview: String = "",
    val attachDeviceMcpTools: Boolean = true,
    val createdAtMs: Long = 0L,
)

/**
 * Active brain routing target selected by the user.
 */
@Serializable
enum class ActiveBrainRoute {
    AGY_OFFICIAL_CLI,
    SECONDARY_API,
}

/**
 * Streaming and tool-execution events emitted by [SecondaryApiEngine.runTurn].
 */
sealed class SecondaryTurnEvent {
    data class DeltaText(val text: String) : SecondaryTurnEvent()
    data class ToolCallStarted(val toolName: String, val argsSummary: String) : SecondaryTurnEvent()
    data class ToolCallFinished(
        val toolName: String,
        val success: Boolean,
        val resultSummary: String,
    ) : SecondaryTurnEvent()

    data class Completed(val finalText: String, val roundsUsed: Int) : SecondaryTurnEvent()
    data class Failed(val errorMessage: String) : SecondaryTurnEvent()
}

/**
 * Multi-round tool-calling inference engine for external OpenAI/Gemini/Anthropic API profiles.
 */
interface SecondaryApiEngine {
    suspend fun runTurn(
        profile: SecondaryApiProfile,
        apiKey: String,
        historyAndPrompt: List<Pair<String, String>>,
        systemPrompt: String,
        onEvent: (SecondaryTurnEvent) -> Unit,
    ): Result<String>
}

/**
 * Independent capability authorization categories for the Android Device MCP server.
 */
@Serializable
enum class DeviceCapabilityCategory {
    SCREEN_CONTROL,
    NOTIFICATIONS,
    SYSTEM_CONTROL,
    APPS_AND_CLIPBOARD,
    SHIZUKU_SHELL,
}

/**
 * Granular capability toggles for device automation.
 * All toggles default to `false` (fail-closed) until explicitly authorized.
 */
@Serializable
data class DeviceCapabilityToggles(
    val screenControlEnabled: Boolean = false,
    val notificationsEnabled: Boolean = false,
    val systemControlEnabled: Boolean = false,
    val appsAndClipboardEnabled: Boolean = false,
    val shizukuShellEnabled: Boolean = false,
) {
    fun isEnabled(category: DeviceCapabilityCategory): Boolean = when (category) {
        DeviceCapabilityCategory.SCREEN_CONTROL -> screenControlEnabled
        DeviceCapabilityCategory.NOTIFICATIONS -> notificationsEnabled
        DeviceCapabilityCategory.SYSTEM_CONTROL -> systemControlEnabled
        DeviceCapabilityCategory.APPS_AND_CLIPBOARD -> appsAndClipboardEnabled
        DeviceCapabilityCategory.SHIZUKU_SHELL -> shizukuShellEnabled
    }

    fun withCategory(category: DeviceCapabilityCategory, enabled: Boolean): DeviceCapabilityToggles =
        when (category) {
            DeviceCapabilityCategory.SCREEN_CONTROL -> copy(screenControlEnabled = enabled)
            DeviceCapabilityCategory.NOTIFICATIONS -> copy(notificationsEnabled = enabled)
            DeviceCapabilityCategory.SYSTEM_CONTROL -> copy(systemControlEnabled = enabled)
            DeviceCapabilityCategory.APPS_AND_CLIPBOARD -> copy(appsAndClipboardEnabled = enabled)
            DeviceCapabilityCategory.SHIZUKU_SHELL -> copy(shizukuShellEnabled = enabled)
        }
}

/**
 * Sanitized active Android status-bar notification snapshot exposed through Device MCP.
 */
@Serializable
data class NotificationRecord(
    val key: String,
    val packageName: String,
    val appLabel: String,
    val title: String,
    val text: String,
    val postedAtMs: Long,
    val canReply: Boolean,
)
