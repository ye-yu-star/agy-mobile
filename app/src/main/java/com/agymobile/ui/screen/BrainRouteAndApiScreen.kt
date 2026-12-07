package com.agymobile.ui.screen

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.agymobile.R
import com.agymobile.ui.components.AgyIcons
import com.agymobile.ui.components.SectionStatusPill
import com.agymobile.ui.theme.AgyMonoCaptionStyle
import com.agymobile.ui.theme.AgyTheme
import java.net.URI
import java.util.Locale

@Immutable
data class ApiProfileUiItem(
    val id: String,
    val name: String,
    val protocol: String,
    val baseUrl: String,
    val modelId: String,
    val maskedKeyPreview: String,
    val attachDeviceMcpTools: Boolean,
)

enum class BrainRouteMode {
    AGY_OFFICIAL_PKCE,
    STANDARD_DIRECT_API,
}

enum class ApiProtocolOption(val wireValue: String) {
    OPENAI_COMPATIBLE("openai_compatible"),
    GEMINI_REST("gemini_rest"),
    ANTHROPIC_MESSAGES("anthropic_messages"),
}

@Immutable
data class ApiProviderPreset(
    val id: String,
    val displayName: String,
    val protocol: String,
    val baseUrl: String,
    val defaultModelId: String,
    val isCustom: Boolean = false,
)

@Immutable
data class ApiProfileDraft(
    val id: String = "",
    val name: String,
    val protocol: String,
    val baseUrl: String,
    val modelId: String,
    val apiKeyInput: String,
    val attachDeviceMcpTools: Boolean = true,
)

@Immutable
data class ApiConnectivityFeedback(
    val profileId: String,
    val success: Boolean,
    val message: String = "",
    val latencyMs: Long? = null,
)

enum class ApiBaseUrlValidationError {
    EMPTY,
    INSECURE_OR_UNSUPPORTED_SCHEME,
    INVALID_URL,
}

@Immutable
data class ApiBaseUrlValidationResult(
    val normalizedUrl: String,
    val host: String = "",
    val isLoopback: Boolean = false,
    val error: ApiBaseUrlValidationError? = null,
) {
    val isValid: Boolean
        get() = error == null
}

const val DEFAULT_SHARED_DEVICE_MCP_TOOL_COUNT = 20

val API_PROVIDER_PRESETS: List<ApiProviderPreset> = listOf(
    ApiProviderPreset(
        id = "deepseek",
        displayName = "DeepSeek",
        protocol = ApiProtocolOption.OPENAI_COMPATIBLE.wireValue,
        baseUrl = "https://api.deepseek.com/v1",
        defaultModelId = "deepseek-chat",
    ),
    ApiProviderPreset(
        id = "gemini_ai_studio",
        displayName = "Gemini AI Studio",
        protocol = ApiProtocolOption.GEMINI_REST.wireValue,
        baseUrl = "https://generativelanguage.googleapis.com/v1beta",
        defaultModelId = "gemini-2.5-flash",
    ),
    ApiProviderPreset(
        id = "openrouter",
        displayName = "OpenRouter",
        protocol = ApiProtocolOption.OPENAI_COMPATIBLE.wireValue,
        baseUrl = "https://openrouter.ai/api/v1",
        defaultModelId = "anthropic/claude-sonnet-4",
    ),
    ApiProviderPreset(
        id = "anthropic",
        displayName = "Anthropic",
        protocol = ApiProtocolOption.ANTHROPIC_MESSAGES.wireValue,
        baseUrl = "https://api.anthropic.com/v1",
        defaultModelId = "claude-sonnet-4-20250514",
    ),
    ApiProviderPreset(
        id = "custom_gateway",
        displayName = "",
        protocol = ApiProtocolOption.OPENAI_COMPATIBLE.wireValue,
        baseUrl = "",
        defaultModelId = "",
        isCustom = true,
    ),
)

private val API_LOOPBACK_HOSTS = setOf(
    "localhost",
    "127.0.0.1",
    "::1",
    "[::1]",
    "10.0.2.2",
)

fun normalizeApiProtocol(raw: String): ApiProtocolOption {
    val cleaned = raw.trim().lowercase(Locale.ROOT)
    return when {
        cleaned.contains("gemini") -> ApiProtocolOption.GEMINI_REST
        cleaned.contains("anthropic") || cleaned.contains("claude") -> ApiProtocolOption.ANTHROPIC_MESSAGES
        else -> ApiProtocolOption.OPENAI_COMPATIBLE
    }
}

@StringRes
fun resolveApiProtocolLabelRes(protocol: String): Int = when (normalizeApiProtocol(protocol)) {
    ApiProtocolOption.OPENAI_COMPATIBLE -> R.string.s2_api_protocol_openai
    ApiProtocolOption.GEMINI_REST -> R.string.s2_api_protocol_gemini
    ApiProtocolOption.ANTHROPIC_MESSAGES -> R.string.s2_api_protocol_anthropic
}

fun findApiProviderPresetById(id: String): ApiProviderPreset? =
    API_PROVIDER_PRESETS.firstOrNull { it.id == id }

fun inferApiProviderPreset(baseUrl: String): ApiProviderPreset {
    val normalized = normalizeApiBaseUrl(baseUrl)
    val parsedHost = runCatching { URI(normalized).host }
        .getOrNull()
        ?.trim()
        ?.trimEnd('.')
        ?.lowercase(Locale.ROOT)
        .orEmpty()

    if (parsedHost.isNotEmpty()) {
        val hostMatch = API_PROVIDER_PRESETS.firstOrNull { preset ->
            if (preset.isCustom || preset.baseUrl.isBlank()) {
                false
            } else {
                val presetHost = runCatching { URI(preset.baseUrl).host }
                    .getOrNull()
                    ?.lowercase(Locale.ROOT)
                presetHost == parsedHost
            }
        }
        if (hostMatch != null) return hostMatch
    }
    return API_PROVIDER_PRESETS.last()
}

fun normalizeApiBaseUrl(rawUrl: String): String {
    var cleaned = rawUrl.trim()
    while (cleaned.endsWith("/")) {
        cleaned = cleaned.dropLast(1)
    }
    return cleaned
}

fun validateApiBaseUrl(rawUrl: String): ApiBaseUrlValidationResult {
    val normalized = normalizeApiBaseUrl(rawUrl)
    if (normalized.isEmpty()) {
        return ApiBaseUrlValidationResult(
            normalizedUrl = "",
            error = ApiBaseUrlValidationError.EMPTY,
        )
    }
    if (normalized.any { it.isWhitespace() }) {
        return ApiBaseUrlValidationResult(
            normalizedUrl = normalized,
            error = ApiBaseUrlValidationError.INVALID_URL,
        )
    }
    val uri = runCatching { URI(normalized) }.getOrNull()
        ?: return ApiBaseUrlValidationResult(
            normalizedUrl = normalized,
            error = ApiBaseUrlValidationError.INVALID_URL,
        )

    val scheme = uri.scheme?.lowercase(Locale.ROOT).orEmpty()
    if (scheme.isEmpty()) {
        return ApiBaseUrlValidationResult(
            normalizedUrl = normalized,
            error = ApiBaseUrlValidationError.INVALID_URL,
        )
    }
    if (scheme != "https" && scheme != "http") {
        return ApiBaseUrlValidationResult(
            normalizedUrl = normalized,
            error = ApiBaseUrlValidationError.INSECURE_OR_UNSUPPORTED_SCHEME,
        )
    }

    val host = uri.host?.trim()?.trimEnd('.')?.lowercase(Locale.ROOT).orEmpty()
    val validPort = uri.port == -1 || uri.port in 1..65535
    if (host.isEmpty() || uri.userInfo != null || !validPort) {
        return ApiBaseUrlValidationResult(
            normalizedUrl = normalized,
            error = ApiBaseUrlValidationError.INVALID_URL,
        )
    }

    val isLoopback = host in API_LOOPBACK_HOSTS
    if (scheme == "http" && !isLoopback) {
        return ApiBaseUrlValidationResult(
            normalizedUrl = normalized,
            host = host,
            isLoopback = false,
            error = ApiBaseUrlValidationError.INSECURE_OR_UNSUPPORTED_SCHEME,
        )
    }

    return ApiBaseUrlValidationResult(
        normalizedUrl = normalized,
        host = host,
        isLoopback = isLoopback,
        error = null,
    )
}

fun maskApiKeyPreview(rawKey: String): String {
    val trimmed = rawKey.trim()
    if (trimmed.isEmpty()) return ""
    if (trimmed.length < 10) return "****"
    return "${trimmed.take(5)}...${trimmed.takeLast(4)}"
}

fun canSubmitApiProfileDraft(
    isEditing: Boolean,
    baseUrl: String,
    modelId: String,
    apiKeyInput: String,
): Boolean {
    val urlResult = validateApiBaseUrl(baseUrl)
    if (!urlResult.isValid) return false
    if (modelId.trim().isEmpty()) return false
    return isEditing || urlResult.isLoopback || apiKeyInput.trim().isNotEmpty()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BrainRouteAndApiScreen(
    activeRoute: BrainRouteMode,
    profiles: List<ApiProfileUiItem>,
    activeProfileId: String?,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onSelectRoute: (BrainRouteMode) -> Unit = {},
    onSelectActiveProfile: (String) -> Unit = {},
    onSaveProfile: (ApiProfileDraft) -> Unit = {},
    onDeleteProfile: (String) -> Unit = {},
    onTestProfileConnection: (String) -> Unit = {},
    testingProfileId: String? = null,
    connectivityResults: Map<String, ApiConnectivityFeedback> = emptyMap(),
    deviceMcpToolCount: Int = DEFAULT_SHARED_DEVICE_MCP_TOOL_COUNT,
    statusMessage: String? = null,
    errorMessage: String? = null,
) {
    val semantic = AgyTheme.semanticColors
    var editorTarget by remember { mutableStateOf<ApiProfileDraft?>(null) }
    var editorIsEdit by remember { mutableStateOf(false) }
    var deletingProfile by remember { mutableStateOf<ApiProfileUiItem?>(null) }

    val openCreateWithPreset: (ApiProviderPreset) -> Unit = { preset ->
        editorIsEdit = false
        editorTarget = ApiProfileDraft(
            id = "",
            name = preset.displayName,
            protocol = preset.protocol,
            baseUrl = preset.baseUrl,
            modelId = preset.defaultModelId,
            apiKeyInput = "",
            attachDeviceMcpTools = true,
        )
    }

    val openEditProfile: (ApiProfileUiItem) -> Unit = { item ->
        editorIsEdit = true
        editorTarget = ApiProfileDraft(
            id = item.id,
            name = item.name,
            protocol = item.protocol,
            baseUrl = item.baseUrl,
            modelId = item.modelId,
            apiKeyInput = "",
            attachDeviceMcpTools = item.attachDeviceMcpTools,
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.size(44.dp),
                    ) {
                        Icon(
                            imageVector = AgyIcons.ArrowBack,
                            contentDescription = stringResource(R.string.s2_brain_route_back_cd),
                            modifier = Modifier.size(20.dp),
                        )
                    }

                    Text(
                        text = stringResource(R.string.s2_brain_route_title),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )

                    OutlinedButton(
                        onClick = { openCreateWithPreset(API_PROVIDER_PRESETS.first()) },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier.defaultMinSize(minHeight = 44.dp),
                    ) {
                        Icon(
                            imageVector = AgyIcons.Plus,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.s2_brain_route_add_btn),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
                HorizontalDivider(color = semantic.subtleDivider)
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (!statusMessage.isNullOrBlank()) {
                item(key = "status_banner") {
                    RouteStatusBanner(
                        text = statusMessage,
                        containerColor = semantic.cacheHitGoodContainer,
                        contentColor = semantic.cacheHitGoodText,
                    )
                }
            }
            if (!errorMessage.isNullOrBlank()) {
                item(key = "error_banner") {
                    RouteStatusBanner(
                        text = errorMessage,
                        containerColor = semantic.dangerContainer,
                        contentColor = semantic.dangerText,
                    )
                }
            }

            item(key = "active_brain_route_card") {
                ActiveBrainRouteCard(
                    activeRoute = activeRoute,
                    hasActiveProfile = !activeProfileId.isNullOrBlank() &&
                        profiles.any { it.id == activeProfileId },
                    deviceMcpToolCount = deviceMcpToolCount,
                    onSelectRoute = onSelectRoute,
                )
            }

            item(key = "quick_templates_card") {
                QuickProviderTemplatesCard(
                    onSelectPreset = openCreateWithPreset,
                )
            }

            item(key = "profiles_header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.s2_api_profiles_title, profiles.size),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    TextButton(
                        onClick = { openCreateWithPreset(API_PROVIDER_PRESETS.last()) },
                        modifier = Modifier.defaultMinSize(minHeight = 44.dp),
                    ) {
                        Icon(
                            imageVector = AgyIcons.Plus,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = stringResource(R.string.s2_brain_route_add_btn),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }

            if (profiles.isEmpty()) {
                item(key = "empty_profiles") {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.s2_api_profiles_empty_title),
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = stringResource(R.string.s2_api_profiles_empty_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            } else {
                items(profiles, key = { it.id }) { profile ->
                    ApiProfileCard(
                        profile = profile,
                        isActive = profile.id == activeProfileId,
                        isTesting = testingProfileId == profile.id,
                        feedback = connectivityResults[profile.id],
                        onSetActive = { onSelectActiveProfile(profile.id) },
                        onTestConnection = { onTestProfileConnection(profile.id) },
                        onEdit = { openEditProfile(profile) },
                        onDelete = { deletingProfile = profile },
                    )
                }
            }
        }
    }

    val activeDraft = editorTarget
    if (activeDraft != null) {
        ApiProfileEditorDialog(
            initialDraft = activeDraft,
            isEditing = editorIsEdit,
            onDismiss = { editorTarget = null },
            onSave = { savedDraft ->
                onSaveProfile(savedDraft)
                editorTarget = null
            },
        )
    }

    val pendingDelete = deletingProfile
    if (pendingDelete != null) {
        AlertDialog(
            onDismissRequest = { deletingProfile = null },
            title = { Text(stringResource(R.string.s2_api_delete_confirm_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.s2_api_delete_confirm_body,
                        pendingDelete.name.ifBlank { pendingDelete.modelId },
                    ),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteProfile(pendingDelete.id)
                        deletingProfile = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) {
                    Text(stringResource(R.string.s2_api_delete_btn))
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingProfile = null }) {
                    Text(stringResource(R.string.s2_api_cancel_btn))
                }
            },
        )
    }
}

@Composable
private fun RouteStatusBanner(
    text: String,
    containerColor: Color,
    contentColor: Color,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = containerColor,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = contentColor,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        )
    }
}

@Composable
private fun ActiveBrainRouteCard(
    activeRoute: BrainRouteMode,
    hasActiveProfile: Boolean,
    deviceMcpToolCount: Int,
    onSelectRoute: (BrainRouteMode) -> Unit,
) {
    val semantic = AgyTheme.semanticColors
    val isDirectApi = activeRoute == BrainRouteMode.STANDARD_DIRECT_API

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = AgyIcons.KeyAuth,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(R.string.s2_brain_route_card_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                SectionStatusPill(
                    text = stringResource(
                        if (isDirectApi) R.string.s2_route_badge_direct_api
                        else R.string.s2_route_badge_official,
                    ),
                    containerColor = if (isDirectApi) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        semantic.cacheHitGoodContainer
                    },
                    contentColor = if (isDirectApi) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        semantic.cacheHitGoodText
                    },
                )
            }

            // Segmented route selector
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    RouteSegmentOption(
                        label = stringResource(R.string.s2_route_agy_official),
                        selected = activeRoute == BrainRouteMode.AGY_OFFICIAL_PKCE,
                        onClick = { onSelectRoute(BrainRouteMode.AGY_OFFICIAL_PKCE) },
                        modifier = Modifier.weight(1f),
                    )
                    RouteSegmentOption(
                        label = stringResource(R.string.s2_route_direct_api),
                        selected = activeRoute == BrainRouteMode.STANDARD_DIRECT_API,
                        onClick = { onSelectRoute(BrainRouteMode.STANDARD_DIRECT_API) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            // Compliance capsule explaining local MCP sharing without touching PKCE credentials
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = semantic.toolContainer,
                border = BorderStroke(1.dp, semantic.toolBorder),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = AgyIcons.ShieldAlert,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(
                            R.string.s2_route_compliance_notice,
                            deviceMcpToolCount.coerceAtLeast(1),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (isDirectApi && !hasActiveProfile) {
                RouteStatusBanner(
                    text = stringResource(R.string.s2_route_direct_api_missing_profile),
                    containerColor = semantic.warningContainer,
                    contentColor = semantic.warningText,
                )
            }
        }
    }
}

@Composable
private fun RouteSegmentOption(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .heightIn(min = 44.dp)
            .clip(RoundedCornerShape(9.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(9.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
        border = if (selected) {
            BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
        } else {
            null
        },
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = if (selected) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuickProviderTemplatesCard(
    onSelectPreset: (ApiProviderPreset) -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = AgyIcons.Extension,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(R.string.s2_api_templates_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }

            Text(
                text = stringResource(R.string.s2_api_templates_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                API_PROVIDER_PRESETS.forEach { preset ->
                    val label = if (preset.isCustom) {
                        stringResource(R.string.s2_api_preset_custom)
                    } else {
                        preset.displayName
                    }
                    Surface(
                        modifier = Modifier
                            .heightIn(min = 44.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onSelectPreset(preset) },
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = if (preset.isCustom) AgyIcons.Sliders else AgyIcons.Link,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ApiProfileCard(
    profile: ApiProfileUiItem,
    isActive: Boolean,
    isTesting: Boolean,
    feedback: ApiConnectivityFeedback?,
    onSetActive: () -> Unit,
    onTestConnection: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val semantic = AgyTheme.semanticColors
    val borderColor = if (isActive) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = profile.name.ifBlank { profile.modelId },
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (isActive) {
                    SectionStatusPill(
                        text = stringResource(R.string.s2_api_active_badge),
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SectionStatusPill(
                    text = stringResource(resolveApiProtocolLabelRes(profile.protocol)),
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SectionStatusPill(
                    text = stringResource(
                        if (profile.attachDeviceMcpTools) {
                            R.string.s2_api_mcp_attached_badge
                        } else {
                            R.string.s2_api_mcp_detached_badge
                        },
                    ),
                    containerColor = if (profile.attachDeviceMcpTools) {
                        semantic.cacheHitGoodContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                    contentColor = if (profile.attachDeviceMcpTools) {
                        semantic.cacheHitGoodText
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = semantic.codeSurface,
                border = BorderStroke(1.dp, semantic.codeBorder),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    ProfileMetadataRow(
                        label = stringResource(R.string.s2_api_meta_url),
                        value = profile.baseUrl,
                    )
                    ProfileMetadataRow(
                        label = stringResource(R.string.s2_api_meta_model),
                        value = profile.modelId,
                    )
                    ProfileMetadataRow(
                        label = stringResource(R.string.s2_api_meta_key),
                        value = profile.maskedKeyPreview.ifBlank {
                            stringResource(R.string.s2_api_key_not_set)
                        },
                    )
                }
            }

            if (feedback != null) {
                val baseText = feedback.message.ifBlank {
                    stringResource(
                        if (feedback.success) R.string.s2_api_test_passed
                        else R.string.s2_api_test_failed,
                    )
                }
                val displayText = if (feedback.latencyMs != null) {
                    stringResource(R.string.s2_api_test_latency, baseText, feedback.latencyMs)
                } else {
                    baseText
                }
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(8.dp),
                    color = if (feedback.success) {
                        semantic.cacheHitGoodContainer
                    } else {
                        semantic.dangerContainer
                    },
                ) {
                    Text(
                        text = displayText,
                        style = AgyMonoCaptionStyle,
                        color = if (feedback.success) {
                            semantic.cacheHitGoodText
                        } else {
                            semantic.dangerText
                        },
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    )
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!isActive) {
                    Button(
                        onClick = onSetActive,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier.defaultMinSize(minHeight = 44.dp),
                    ) {
                        Icon(
                            imageVector = AgyIcons.Check,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.s2_api_set_active_btn),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }

                OutlinedButton(
                    onClick = onTestConnection,
                    enabled = !isTesting,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier.defaultMinSize(minHeight = 44.dp),
                ) {
                    if (isTesting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.s2_api_testing_btn),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    } else {
                        Icon(
                            imageVector = AgyIcons.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.s2_api_test_btn),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }

                OutlinedButton(
                    onClick = onEdit,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier.defaultMinSize(minHeight = 44.dp),
                ) {
                    Icon(
                        imageVector = AgyIcons.Edit,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.s2_api_edit_btn),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }

                OutlinedButton(
                    onClick = onDelete,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    border = BorderStroke(1.dp, semantic.dangerText.copy(alpha = 0.45f)),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = semantic.dangerText,
                    ),
                    modifier = Modifier.defaultMinSize(minHeight = 44.dp),
                ) {
                    Icon(
                        imageVector = AgyIcons.Trash,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.s2_api_delete_btn),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }
    }
}

@Composable
private fun ProfileMetadataRow(
    label: String,
    value: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(74.dp),
        )
        Text(
            text = value,
            style = AgyMonoCaptionStyle,
            color = AgyTheme.semanticColors.codeText,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ApiProfileEditorDialog(
    initialDraft: ApiProfileDraft,
    isEditing: Boolean,
    onDismiss: () -> Unit,
    onSave: (ApiProfileDraft) -> Unit,
) {
    var name by remember(initialDraft) { mutableStateOf(initialDraft.name) }
    var protocol by remember(initialDraft) {
        mutableStateOf(normalizeApiProtocol(initialDraft.protocol))
    }
    var baseUrl by remember(initialDraft) { mutableStateOf(initialDraft.baseUrl) }
    var modelId by remember(initialDraft) { mutableStateOf(initialDraft.modelId) }
    var apiKeyInput by remember(initialDraft) { mutableStateOf(initialDraft.apiKeyInput) }
    var apiKeyVisible by remember { mutableStateOf(false) }
    var attachMcpTools by remember(initialDraft) {
        mutableStateOf(initialDraft.attachDeviceMcpTools)
    }

    val urlValidation = remember(baseUrl) { validateApiBaseUrl(baseUrl) }
    val activePreset = remember(baseUrl) { inferApiProviderPreset(baseUrl) }
    val showUrlError = baseUrl.isNotBlank() && !urlValidation.isValid
    val canSubmit = canSubmitApiProfileDraft(
        isEditing = isEditing,
        baseUrl = baseUrl,
        modelId = modelId,
        apiKeyInput = apiKeyInput,
    )
    val attachMcpCd = stringResource(R.string.s2_api_attach_mcp_cd)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(
                    if (isEditing) R.string.s2_api_dialog_edit_title
                    else R.string.s2_api_dialog_create_title,
                ),
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    API_PROVIDER_PRESETS.forEach { preset ->
                        val chipLabel = if (preset.isCustom) {
                            stringResource(R.string.s2_api_preset_custom)
                        } else {
                            preset.displayName
                        }
                        FilterChip(
                            selected = activePreset.id == preset.id &&
                                (preset.isCustom || baseUrl.isNotBlank()),
                            onClick = {
                                protocol = normalizeApiProtocol(preset.protocol)
                                if (!preset.isCustom) {
                                    baseUrl = preset.baseUrl
                                    modelId = preset.defaultModelId
                                    if (name.isBlank() || API_PROVIDER_PRESETS.any { it.displayName == name }) {
                                        name = preset.displayName
                                    }
                                }
                            },
                            label = {
                                Text(
                                    text = chipLabel,
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            },
                        )
                    }
                }

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.s2_api_field_name)) },
                    placeholder = { Text("DeepSeek") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Text(
                    text = stringResource(R.string.s2_api_field_protocol),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    ApiProtocolOption.entries.forEach { option ->
                        FilterChip(
                            selected = protocol == option,
                            onClick = { protocol = option },
                            label = {
                                Text(
                                    text = stringResource(resolveApiProtocolLabelRes(option.wireValue)),
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            },
                        )
                    }
                }

                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = { Text(stringResource(R.string.s2_api_field_base_url)) },
                    placeholder = { Text("https://api.deepseek.com/v1") },
                    singleLine = true,
                    isError = showUrlError,
                    supportingText = if (showUrlError) {
                        {
                            Text(
                                text = stringResource(apiUrlErrorStringRes(urlValidation.error)),
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    } else {
                        null
                    },
                    textStyle = AgyMonoCaptionStyle,
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = modelId,
                    onValueChange = { modelId = it },
                    label = { Text(stringResource(R.string.s2_api_field_model_id)) },
                    placeholder = { Text("deepseek-chat") },
                    singleLine = true,
                    textStyle = AgyMonoCaptionStyle,
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = apiKeyInput,
                    onValueChange = { apiKeyInput = it },
                    label = { Text(stringResource(R.string.s2_api_field_api_key)) },
                    placeholder = { Text("sk-...") },
                    singleLine = true,
                    visualTransformation = if (apiKeyVisible) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        TextButton(onClick = { apiKeyVisible = !apiKeyVisible }) {
                            Text(
                                stringResource(
                                    if (apiKeyVisible) R.string.s2_api_hide_key
                                    else R.string.s2_api_show_key,
                                ),
                            )
                        }
                    },
                    supportingText = {
                        Text(
                            stringResource(
                                if (isEditing) R.string.s2_api_keystore_edit_hint
                                else R.string.s2_api_keystore_hint,
                            ),
                        )
                    },
                    textStyle = AgyMonoCaptionStyle,
                    modifier = Modifier.fillMaxWidth(),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.s2_api_attach_mcp_title),
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = stringResource(R.string.s2_api_attach_mcp_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = attachMcpTools,
                        onCheckedChange = { attachMcpTools = it },
                        modifier = Modifier.semantics { contentDescription = attachMcpCd },
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val normalizedUrl = urlValidation.normalizedUrl
                    val fallbackName = modelId.trim().ifBlank { urlValidation.host }
                    onSave(
                        ApiProfileDraft(
                            id = initialDraft.id,
                            name = name.trim().ifBlank { fallbackName },
                            protocol = protocol.wireValue,
                            baseUrl = normalizedUrl,
                            modelId = modelId.trim(),
                            apiKeyInput = apiKeyInput.trim(),
                            attachDeviceMcpTools = attachMcpTools,
                        ),
                    )
                },
                enabled = canSubmit,
            ) {
                Text(stringResource(R.string.s2_api_save_btn))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.s2_api_cancel_btn))
            }
        },
    )
}

@StringRes
private fun apiUrlErrorStringRes(error: ApiBaseUrlValidationError?): Int = when (error) {
    ApiBaseUrlValidationError.EMPTY -> R.string.s2_api_err_url_empty
    ApiBaseUrlValidationError.INSECURE_OR_UNSUPPORTED_SCHEME -> R.string.s2_api_err_url_scheme
    ApiBaseUrlValidationError.INVALID_URL, null -> R.string.s2_api_err_url_invalid
}
