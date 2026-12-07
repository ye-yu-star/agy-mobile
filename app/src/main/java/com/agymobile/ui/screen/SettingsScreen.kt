package com.agymobile.ui.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.agymobile.contract.ActiveBrainRoute
import com.agymobile.contract.AgyPermissionMode
import com.agymobile.contract.AuthState
import com.agymobile.contract.ForegroundServiceState
import com.agymobile.contract.ReasoningEffort
import com.agymobile.contract.SecondaryApiProtocol
import com.agymobile.ui.AppLocaleOption
import com.agymobile.ui.applyAppLocale
import com.agymobile.ui.components.AgyIcons
import com.agymobile.ui.components.DualPoolQuotaSection
import com.agymobile.ui.components.SectionStatusPill
import com.agymobile.ui.state.AgentPermissionPreset
import com.agymobile.ui.state.AgyFormatters
import com.agymobile.ui.state.AgyUiState
import com.agymobile.ui.state.ProxyConfig
import com.agymobile.ui.state.SettingsSubpage
import com.agymobile.ui.theme.AgyMonoBodyStyle
import com.agymobile.ui.theme.AgyMonoCaptionStyle
import com.agymobile.ui.theme.AgyTheme

/**
 * Grouped settings screen refactored into Overview Cards -> Secondary Subpages:
 * 1. 账号与网络代理
 * 2. 模型与默认行为
 * 3. 外观与自定义指令
 * 4. 数据与诊断
 *
 * Preserves all original callbacks for zero functional regression.
 */
@Composable
fun SettingsScreen(
    uiState: AgyUiState,
    onSelectModel: (String) -> Unit,
    onSelectEffort: (ReasoningEffort) -> Unit,
    onRefreshModels: () -> Unit,
    onSelectPermissionMode: (AgyPermissionMode) -> Unit,
    onSetTerminalSandboxEnabled: (Boolean) -> Unit,
    onLaunchForegroundService: () -> Unit,
    onStartPkceLogin: () -> Unit,
    onOpenAuthUrl: (String) -> Unit,
    onPkceCodeInputChange: (String) -> Unit,
    onSubmitPkceCode: () -> Unit,
    onCancelPkceLogin: () -> Unit,
    onSaveApiKey: (String) -> Unit,
    onClearCredentials: () -> Unit,
    onRefreshAuthStatus: () -> Unit,
    onUpdateProxyConfig: (ProxyConfig) -> Unit,
    onOpenSubpage: (SettingsSubpage) -> Unit = {},
    onNavigateBack: () -> Unit = {},
    onSelectPermissionPreset: (AgentPermissionPreset) -> Unit = { onSelectPermissionMode(it.contractMode) },
    onSetDarkThemeOverride: (Boolean?) -> Unit = {},
    onSelectBrainRoute: (ActiveBrainRoute) -> Unit = {},
    onSelectActiveSecondaryApiProfile: (String) -> Unit = {},
    onSaveSecondaryApiProfile: (ApiProfileDraft) -> Unit = {},
    onDeleteSecondaryApiProfile: (String) -> Unit = {},
    onTestSecondaryApiProfile: (String) -> Unit = {},
    onRefreshQuota: () -> Unit = {},
    onOpenTokenAnalytics: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    when (uiState.settingsSubpage) {
        SettingsSubpage.OVERVIEW -> {
            SettingsOverviewPage(
                uiState = uiState,
                onOpenSubpage = onOpenSubpage,
                modifier = modifier,
            )
        }

        SettingsSubpage.ACCOUNT_AND_PROXY -> {
            AccountAndProxySubpage(
                uiState = uiState,
                onBack = onNavigateBack,
                onStartPkceLogin = onStartPkceLogin,
                onOpenAuthUrl = onOpenAuthUrl,
                onPkceCodeInputChange = onPkceCodeInputChange,
                onSubmitPkceCode = onSubmitPkceCode,
                onCancelPkceLogin = onCancelPkceLogin,
                onSaveApiKey = onSaveApiKey,
                onClearCredentials = onClearCredentials,
                onRefreshAuthStatus = onRefreshAuthStatus,
                onUpdateProxyConfig = onUpdateProxyConfig,
                onRefreshQuota = onRefreshQuota,
                onOpenTokenAnalytics = onOpenTokenAnalytics,
                modifier = modifier,
            )
        }

        SettingsSubpage.BRAIN_ROUTE_AND_API -> {
            val mappedRoute = when (uiState.activeBrainRoute) {
                ActiveBrainRoute.AGY_OFFICIAL_CLI -> BrainRouteMode.AGY_OFFICIAL_PKCE
                ActiveBrainRoute.SECONDARY_API -> BrainRouteMode.STANDARD_DIRECT_API
            }
            val mappedProfiles = uiState.secondaryApiProfiles.map { profile ->
                ApiProfileUiItem(
                    id = profile.id,
                    name = profile.name,
                    protocol = when (profile.protocol) {
                        SecondaryApiProtocol.OPENAI_COMPATIBLE -> ApiProtocolOption.OPENAI_COMPATIBLE.wireValue
                        SecondaryApiProtocol.GEMINI_API -> ApiProtocolOption.GEMINI_REST.wireValue
                        SecondaryApiProtocol.ANTHROPIC_API -> ApiProtocolOption.ANTHROPIC_MESSAGES.wireValue
                    },
                    baseUrl = profile.baseUrl,
                    modelId = profile.modelId,
                    maskedKeyPreview = profile.maskedKeyPreview,
                    attachDeviceMcpTools = profile.attachDeviceMcpTools,
                )
            }
            val sharedToolsCount = uiState.deviceTools.size.takeIf { it > 0 }
                ?: DEFAULT_SHARED_DEVICE_MCP_TOOL_COUNT
            BrainRouteAndApiScreen(
                activeRoute = mappedRoute,
                profiles = mappedProfiles,
                activeProfileId = uiState.activeSecondaryApiProfileId,
                onBack = onNavigateBack,
                modifier = modifier,
                onSelectRoute = { mode ->
                    onSelectBrainRoute(
                        when (mode) {
                            BrainRouteMode.AGY_OFFICIAL_PKCE -> ActiveBrainRoute.AGY_OFFICIAL_CLI
                            BrainRouteMode.STANDARD_DIRECT_API -> ActiveBrainRoute.SECONDARY_API
                        },
                    )
                },
                onSelectActiveProfile = onSelectActiveSecondaryApiProfile,
                onSaveProfile = onSaveSecondaryApiProfile,
                onDeleteProfile = onDeleteSecondaryApiProfile,
                onTestProfileConnection = onTestSecondaryApiProfile,
                testingProfileId = uiState.testingSecondaryApiProfileId,
                connectivityResults = uiState.secondaryApiConnectivityResults,
                deviceMcpToolCount = sharedToolsCount,
                statusMessage = uiState.secondaryApiStatusMessage,
                errorMessage = uiState.secondaryApiErrorMessage,
            )
        }

        SettingsSubpage.MODEL_AND_BEHAVIOR -> {
            ModelAndBehaviorSubpage(
                uiState = uiState,
                onBack = onNavigateBack,
                onSelectModel = onSelectModel,
                onSelectEffort = onSelectEffort,
                onRefreshModels = onRefreshModels,
                onSelectPermissionMode = onSelectPermissionMode,
                onSelectPermissionPreset = onSelectPermissionPreset,
                onSetTerminalSandboxEnabled = onSetTerminalSandboxEnabled,
                onLaunchForegroundService = onLaunchForegroundService,
                modifier = modifier,
            )
        }

        SettingsSubpage.APPEARANCE_AND_INSTRUCTIONS -> {
            AppearanceAndInstructionsSubpage(
                uiState = uiState,
                onBack = onNavigateBack,
                onSetDarkThemeOverride = onSetDarkThemeOverride,
                modifier = modifier,
            )
        }

        SettingsSubpage.DATA_AND_DIAGNOSTICS -> {
            BrowserAndLinksSubpage(
                onBack = onNavigateBack,
                modifier = modifier,
            )
        }
    }
}

@Composable
private fun SettingsOverviewPage(
    uiState: AgyUiState,
    onOpenSubpage: (SettingsSubpage) -> Unit,
    modifier: Modifier = Modifier,
) {
    val semantic = AgyTheme.semanticColors
    val authed = uiState.authState is AuthState.Authenticated
    val accountHint = (uiState.authState as? AuthState.Authenticated)?.accountHint?.takeIf { it.isNotBlank() }
    val proxyLabel = if (uiState.proxyConfig.enabled) stringResource(com.agymobile.R.string.proxy_on) else stringResource(com.agymobile.R.string.direct_connection)

    val modelSummary = "${AgyFormatters.formatModelDisplayName(uiState.selectedModel)} · ${
        AgyFormatters.formatEffortLabel(uiState.selectedEffort)
    } · ${uiState.selectedPermissionPreset.shortLabel}"

    val themeLabel = when (uiState.darkThemeOverride) {
        true -> stringResource(com.agymobile.R.string.dark_mode)
        false -> stringResource(com.agymobile.R.string.light_mode)
        null -> stringResource(com.agymobile.R.string.follow_system)
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(com.agymobile.R.string.settings_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = stringResource(com.agymobile.R.string.settings_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        item {
            val activeGroup = uiState.accountQuota?.groupForModel(uiState.selectedModel)
            val fiveHour = activeGroup?.fiveHourBucket
            val weekly = activeGroup?.weeklyBucket
            val accountSubtitle = buildString {
                append(accountHint ?: if (authed) stringResource(com.agymobile.R.string.logged_in_google) else stringResource(com.agymobile.R.string.not_logged_in_short))
                if (fiveHour != null && weekly != null) {
                    append(" · ")
                    append(
                        stringResource(
                            com.agymobile.R.string.s25_quota_compact_summary,
                            fiveHour.remainingPercent,
                            weekly.remainingPercent,
                        ),
                    )
                }
            }
            OverviewHubCard(
                icon = AgyIcons.KeyAuth,
                title = stringResource(com.agymobile.R.string.account_quota),
                subtitle = accountSubtitle,
                description = stringResource(com.agymobile.R.string.account_quota_desc),
                badgeText = if (authed) stringResource(com.agymobile.R.string.authenticated) else stringResource(com.agymobile.R.string.needs_login),
                badgeActive = authed,
                badgeContainerOverride = if (!authed) semantic.warningContainer else null,
                badgeContentOverride = if (!authed) semantic.warningText else null,
                onClick = { onOpenSubpage(SettingsSubpage.ACCOUNT_AND_PROXY) },
            )
        }

        item {
            val isDirectApi = uiState.activeBrainRoute == ActiveBrainRoute.SECONDARY_API
            val activeProfile = uiState.activeSecondaryApiProfile
            val brainRouteSubtitle = if (isDirectApi) {
                activeProfile?.let { "${it.name} · ${it.modelId}" }
                    ?: stringResource(com.agymobile.R.string.s2_route_direct_api)
            } else {
                stringResource(com.agymobile.R.string.s2_route_agy_official)
            }
            val sharedToolsCount = uiState.deviceTools.size.takeIf { it > 0 }
                ?: DEFAULT_SHARED_DEVICE_MCP_TOOL_COUNT
            OverviewHubCard(
                icon = AgyIcons.Sliders,
                title = stringResource(com.agymobile.R.string.s2_brain_route_title),
                subtitle = brainRouteSubtitle,
                description = stringResource(
                    com.agymobile.R.string.s2_route_compliance_notice,
                    sharedToolsCount,
                ),
                badgeText = if (isDirectApi) {
                    stringResource(com.agymobile.R.string.s2_route_badge_direct_api)
                } else {
                    stringResource(com.agymobile.R.string.s2_route_badge_official)
                },
                badgeActive = isDirectApi,
                onClick = { onOpenSubpage(SettingsSubpage.BRAIN_ROUTE_AND_API) },
            )
        }

        item {
            OverviewHubCard(
                icon = AgyIcons.Sliders,
                title = stringResource(com.agymobile.R.string.model_behavior),
                subtitle = modelSummary,
                description = stringResource(com.agymobile.R.string.model_behavior_desc),
                badgeText = if (uiState.terminalSandboxEnabled) stringResource(com.agymobile.R.string.sandbox_on) else stringResource(com.agymobile.R.string.direct),
                badgeActive = uiState.terminalSandboxEnabled,
                onClick = { onOpenSubpage(SettingsSubpage.MODEL_AND_BEHAVIOR) },
            )
        }

        item {
            OverviewHubCard(
                icon = AgyIcons.OpenInBrowser,
                title = stringResource(com.agymobile.R.string.browser_link_policy),
                subtitle = stringResource(com.agymobile.R.string.browser_link_subtitle),
                description = stringResource(com.agymobile.R.string.browser_link_desc),
                badgeText = stringResource(com.agymobile.R.string.builtin_browser),
                badgeActive = true,
                onClick = { onOpenSubpage(SettingsSubpage.DATA_AND_DIAGNOSTICS) },
            )
        }

        item {
            OverviewHubCard(
                icon = AgyIcons.Settings,
                title = stringResource(com.agymobile.R.string.appearance_custom_instructions),
                subtitle = stringResource(com.agymobile.R.string.appearance_subtitle, themeLabel),
                description = stringResource(com.agymobile.R.string.appearance_desc),
                badgeText = themeLabel,
                badgeActive = false,
                onClick = { onOpenSubpage(SettingsSubpage.APPEARANCE_AND_INSTRUCTIONS) },
            )
        }

        item {
            Text(
                text = stringResource(com.agymobile.R.string.settings_hint),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun AccountAndProxySubpage(
    uiState: AgyUiState,
    onBack: () -> Unit,
    onStartPkceLogin: () -> Unit,
    onOpenAuthUrl: (String) -> Unit,
    onPkceCodeInputChange: (String) -> Unit,
    onSubmitPkceCode: () -> Unit,
    onCancelPkceLogin: () -> Unit,
    onSaveApiKey: (String) -> Unit,
    onClearCredentials: () -> Unit,
    onRefreshAuthStatus: () -> Unit,
    onUpdateProxyConfig: (ProxyConfig) -> Unit,
    onRefreshQuota: () -> Unit = {},
    onOpenTokenAnalytics: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val semantic = AgyTheme.semanticColors
    val clipboardManager = LocalClipboardManager.current

    var apiKeyDraft by remember { mutableStateOf("") }
    var apiKeyVisible by remember { mutableStateOf(false) }

    var proxyEnabled by remember(uiState.proxyConfig) { mutableStateOf(uiState.proxyConfig.enabled) }
    var httpProxyDraft by remember(uiState.proxyConfig) { mutableStateOf(uiState.proxyConfig.httpProxy) }
    var httpsProxyDraft by remember(uiState.proxyConfig) { mutableStateOf(uiState.proxyConfig.httpsProxy) }
    var noProxyDraft by remember(uiState.proxyConfig) { mutableStateOf(uiState.proxyConfig.noProxy) }

    Column(modifier = modifier.fillMaxSize()) {
        SubpageHeader(title = stringResource(com.agymobile.R.string.account_and_proxy), onBack = onBack)

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                AuthStatusSummaryCard(
                    uiState = uiState,
                    onRefreshAuthStatus = onRefreshAuthStatus,
                    onClearCredentials = onClearCredentials,
                )
            }

            item {
                DualPoolQuotaSection(
                    accountQuota = uiState.accountQuota,
                    isRefreshing = uiState.isRefreshingQuota,
                    errorMessage = uiState.quotaErrorMessage,
                    onRefreshQuota = onRefreshQuota,
                    onOpenTokenAnalytics = onOpenTokenAnalytics,
                    selectedModel = uiState.selectedModel,
                )
            }

            if (!uiState.authStatusMessage.isNullOrBlank()) {
                item { FeedbackBanner(uiState.authStatusMessage!!, isError = false) }
            }
            if (!uiState.authErrorMessage.isNullOrBlank()) {
                item { FeedbackBanner(uiState.authErrorMessage!!, isError = true) }
            }

            item {
                SettingsCard(title = stringResource(com.agymobile.R.string.google_pkce_login)) {
                    Text(
                        text = stringResource(com.agymobile.R.string.pkce_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    when (val authState = uiState.authState) {
                        is AuthState.AwaitingBrowserCallback -> {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = semantic.codeSurface,
                                border = BorderStroke(1.dp, semantic.codeBorder),
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = authState.instructions.ifBlank {
                                            stringResource(com.agymobile.R.string.pkce_instructions)
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                    Text(
                                        text = authState.authUrl,
                                        style = AgyMonoCaptionStyle,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(
                                            onClick = { onOpenAuthUrl(authState.authUrl) },
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                        ) {
                                            Icon(
                                                imageVector = AgyIcons.OpenInBrowser,
                                                contentDescription = null,
                                                modifier = Modifier.size(15.dp),
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(stringResource(com.agymobile.R.string.open_auth_page), style = MaterialTheme.typography.labelMedium)
                                        }
                                        OutlinedButton(
                                            onClick = { clipboardManager.setText(AnnotatedString(authState.authUrl)) },
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                        ) {
                                            Icon(
                                                imageVector = AgyIcons.Copy,
                                                contentDescription = null,
                                                modifier = Modifier.size(15.dp),
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(stringResource(com.agymobile.R.string.copy_link), style = MaterialTheme.typography.labelMedium)
                                        }
                                    }
                                }
                            }

                            OutlinedTextField(
                                value = uiState.pkceCodeInput,
                                onValueChange = onPkceCodeInputChange,
                                label = { Text(stringResource(com.agymobile.R.string.auth_code_label)) },
                                placeholder = { Text(stringResource(com.agymobile.R.string.auth_code_placeholder)) },
                                singleLine = true,
                                trailingIcon = {
                                    TextButton(
                                        onClick = {
                                            clipboardManager.getText()?.text?.let(onPkceCodeInputChange)
                                        },
                                    ) {
                                        Text(stringResource(com.agymobile.R.string.paste))
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                OutlinedButton(
                                    onClick = onCancelPkceLogin,
                                    enabled = !uiState.authBusy,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(stringResource(com.agymobile.R.string.cancel_login))
                                }
                                Button(
                                    onClick = onSubmitPkceCode,
                                    enabled = !uiState.authBusy && uiState.pkceCodeInput.isNotBlank(),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(stringResource(com.agymobile.R.string.submit_login))
                                }
                            }
                        }

                        AuthState.VerifyingCode -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                Text(stringResource(com.agymobile.R.string.verifying_pkce), style = MaterialTheme.typography.bodyMedium)
                            }
                        }

                        else -> {
                            Button(
                                onClick = onStartPkceLogin,
                                enabled = !uiState.authBusy,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                if (uiState.authBusy) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary,
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                } else {
                                    Icon(
                                        imageVector = AgyIcons.KeyAuth,
                                        contentDescription = null,
                                        modifier = Modifier.size(17.dp),
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                }
                                Text(stringResource(com.agymobile.R.string.trigger_pkce_login))
                            }
                        }
                    }
                }
            }

            item {
                SettingsCard(title = stringResource(com.agymobile.R.string.gemini_api_key_title)) {
                    Text(
                        text = stringResource(com.agymobile.R.string.api_key_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = apiKeyDraft,
                        onValueChange = { apiKeyDraft = it },
                        label = { Text("GEMINI_API_KEY") },
                        placeholder = { Text("AIza...") },
                        singleLine = true,
                        visualTransformation = if (apiKeyVisible) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        trailingIcon = {
                            TextButton(onClick = { apiKeyVisible = !apiKeyVisible }) {
                                Text(stringResource(if (apiKeyVisible) com.agymobile.R.string.hide else com.agymobile.R.string.show))
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        onClick = {
                            onSaveApiKey(apiKeyDraft)
                            apiKeyDraft = ""
                        },
                        enabled = !uiState.authBusy && apiKeyDraft.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(com.agymobile.R.string.save_api_key))
                    }
                }
            }

            item {
                SettingsCard(title = stringResource(com.agymobile.R.string.proxy_config_title)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(com.agymobile.R.string.proxy_desc_1), style = MaterialTheme.typography.bodyMedium)
                            Text(
                                stringResource(com.agymobile.R.string.proxy_desc_2),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = proxyEnabled,
                            onCheckedChange = { proxyEnabled = it },
                        )
                    }

                    if (proxyEnabled) {
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilterChip(
                                selected = httpProxyDraft == "http://127.0.0.1:7890",
                                onClick = {
                                    httpProxyDraft = "http://127.0.0.1:7890"
                                    httpsProxyDraft = "http://127.0.0.1:7890"
                                },
                                label = { Text(stringResource(com.agymobile.R.string.proxy_local_7890), style = AgyMonoCaptionStyle) },
                            )
                            FilterChip(
                                selected = httpProxyDraft == "http://127.0.0.1:7897",
                                onClick = {
                                    httpProxyDraft = "http://127.0.0.1:7897"
                                    httpsProxyDraft = "http://127.0.0.1:7897"
                                },
                                label = { Text(stringResource(com.agymobile.R.string.proxy_local_7897), style = AgyMonoCaptionStyle) },
                            )
                            FilterChip(
                                selected = httpProxyDraft == "socks5://127.0.0.1:1080",
                                onClick = {
                                    httpProxyDraft = "socks5://127.0.0.1:1080"
                                    httpsProxyDraft = "socks5://127.0.0.1:1080"
                                },
                                label = { Text(stringResource(com.agymobile.R.string.proxy_socks5_1080), style = AgyMonoCaptionStyle) },
                            )
                            FilterChip(
                                selected = false,
                                onClick = {
                                    httpProxyDraft = ""
                                    httpsProxyDraft = ""
                                },
                                label = { Text(stringResource(com.agymobile.R.string.clear), style = AgyMonoCaptionStyle) },
                            )
                        }

                        OutlinedTextField(
                            value = httpProxyDraft,
                            onValueChange = { httpProxyDraft = it },
                            label = { Text("HTTP_PROXY") },
                            placeholder = { Text("http://127.0.0.1:7890") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = httpsProxyDraft,
                            onValueChange = { httpsProxyDraft = it },
                            label = { Text("HTTPS_PROXY") },
                            placeholder = { Text("http://127.0.0.1:7890") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = noProxyDraft,
                            onValueChange = { noProxyDraft = it },
                            label = { Text("NO_PROXY") },
                            placeholder = { Text("localhost,127.0.0.1") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    if (!uiState.proxyValidationError.isNullOrBlank()) {
                        Text(
                            text = uiState.proxyValidationError!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = semantic.dangerText,
                        )
                    } else if (!uiState.proxySavedMessage.isNullOrBlank()) {
                        Text(
                            text = uiState.proxySavedMessage!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = semantic.cacheHitGoodText,
                        )
                    }

                    OutlinedButton(
                        onClick = {
                            onUpdateProxyConfig(
                                ProxyConfig(
                                    enabled = proxyEnabled,
                                    httpProxy = httpProxyDraft,
                                    httpsProxy = httpsProxyDraft,
                                    noProxy = noProxyDraft,
                                ),
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(com.agymobile.R.string.apply_proxy_config))
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelAndBehaviorSubpage(
    uiState: AgyUiState,
    onBack: () -> Unit,
    onSelectModel: (String) -> Unit,
    onSelectEffort: (ReasoningEffort) -> Unit,
    onRefreshModels: () -> Unit,
    onSelectPermissionMode: (AgyPermissionMode) -> Unit,
    onSelectPermissionPreset: (AgentPermissionPreset) -> Unit,
    onSetTerminalSandboxEnabled: (Boolean) -> Unit,
    onLaunchForegroundService: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val semantic = AgyTheme.semanticColors
    var customModelDraft by remember { mutableStateOf("") }

    Column(modifier = modifier.fillMaxSize()) {
        SubpageHeader(title = stringResource(com.agymobile.R.string.model_behavior), onBack = onBack)

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                SettingsCard(title = stringResource(com.agymobile.R.string.pure_element_models)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(com.agymobile.R.string.current_model), style = MaterialTheme.typography.labelLarge)
                            Text(
                                text = "${AgyFormatters.formatModelDisplayName(uiState.selectedModel)} · ${
                                    AgyFormatters.formatEffortLabel(uiState.selectedEffort)
                                }",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        OutlinedButton(onClick = onRefreshModels, enabled = !uiState.isRefreshingModels) {
                            if (uiState.isRefreshingModels) {
                                CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(
                                    imageVector = AgyIcons.Refresh,
                                    contentDescription = stringResource(com.agymobile.R.string.refresh_model_list),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(com.agymobile.R.string.refresh))
                        }
                    }

                    uiState.availableModels.forEach { slug ->
                        val selected = slug == uiState.selectedModel
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onSelectModel(slug) },
                            shape = RoundedCornerShape(8.dp),
                            color = if (selected) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainer
                            },
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 9.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = AgyFormatters.formatModelDisplayName(slug),
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (selected) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                )
                                Text(
                                    text = slug,
                                    style = AgyMonoCaptionStyle,
                                    color = if (selected) {
                                        MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    OutlinedTextField(
                        value = customModelDraft,
                        onValueChange = { customModelDraft = it },
                        label = { Text(stringResource(com.agymobile.R.string.custom_model_slug)) },
                        singleLine = true,
                        trailingIcon = {
                            TextButton(
                                onClick = {
                                    if (customModelDraft.isNotBlank()) {
                                        onSelectModel(customModelDraft.trim())
                                        customModelDraft = ""
                                    }
                                },
                            ) {
                                Text(stringResource(com.agymobile.R.string.apply))
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            item {
                SettingsCard(title = stringResource(com.agymobile.R.string.default_effort)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ReasoningEffort.entries.forEach { effort ->
                            FilterChip(
                                selected = effort == uiState.selectedEffort,
                                onClick = { onSelectEffort(effort) },
                                label = { Text(AgyFormatters.formatEffortLabel(effort), style = AgyMonoCaptionStyle) },
                            )
                        }
                    }
                    Text(
                        text = stringResource(com.agymobile.R.string.effort_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            item {
                SettingsCard(title = stringResource(com.agymobile.R.string.harness_permission_title)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        AgentPermissionPreset.entries.forEach { preset ->
                            FilterChip(
                                selected = uiState.selectedPermissionPreset == preset,
                                onClick = {
                                    onSelectPermissionPreset(preset)
                                    onSelectPermissionMode(preset.contractMode)
                                },
                                label = { Text(preset.shortLabel, style = AgyMonoCaptionStyle) },
                            )
                        }
                    }
                    Text(
                        text = uiState.selectedPermissionPreset.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            item {
                SettingsCard(title = stringResource(com.agymobile.R.string.terminal_sandbox_keep_alive)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(com.agymobile.R.string.enable_sandbox), style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = if (uiState.terminalSandboxEnabled) {
                                    stringResource(com.agymobile.R.string.sandbox_enabled)
                                } else {
                                    stringResource(com.agymobile.R.string.sandbox_disabled)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (uiState.terminalSandboxEnabled) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else {
                                    semantic.dangerText
                                },
                            )
                        }
                        Switch(
                            checked = uiState.terminalSandboxEnabled,
                            onCheckedChange = onSetTerminalSandboxEnabled,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(com.agymobile.R.string.foreground_service), style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = when (uiState.foregroundServiceState) {
                                    is ForegroundServiceState.StreamingTurn ->
                                        stringResource(com.agymobile.R.string.keep_alive_streaming, uiState.foregroundServiceState.turnNumber)
                                    ForegroundServiceState.ActiveIdle -> stringResource(com.agymobile.R.string.keep_alive_idle)
                                    ForegroundServiceState.Stopped -> stringResource(com.agymobile.R.string.stopped)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        SectionStatusPill(
                            text = if (uiState.foregroundServiceState is ForegroundServiceState.Stopped) {
                                stringResource(com.agymobile.R.string.not_running)
                            } else {
                                stringResource(com.agymobile.R.string.running)
                            },
                            containerColor = if (uiState.foregroundServiceState is ForegroundServiceState.Stopped) {
                                MaterialTheme.colorScheme.surfaceContainerHighest
                            } else {
                                semantic.cacheHitGoodContainer
                            },
                            contentColor = if (uiState.foregroundServiceState is ForegroundServiceState.Stopped) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                semantic.cacheHitGoodText
                            },
                        )
                    }
                    Button(
                        onClick = onLaunchForegroundService,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(com.agymobile.R.string.start_foreground_service))
                    }
                }
            }
        }
    }
}

@Composable
private fun AppearanceAndInstructionsSubpage(
    uiState: AgyUiState,
    onBack: () -> Unit,
    onSetDarkThemeOverride: (Boolean?) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxSize()) {
        SubpageHeader(title = stringResource(com.agymobile.R.string.appearance_custom_instructions), onBack = onBack)

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                SettingsCard(title = stringResource(com.agymobile.R.string.theme_appearance)) {
                    Text(
                        text = stringResource(com.agymobile.R.string.theme_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = uiState.darkThemeOverride == null,
                            onClick = { onSetDarkThemeOverride(null) },
                            label = { Text(stringResource(com.agymobile.R.string.follow_system)) },
                        )
                        FilterChip(
                            selected = uiState.darkThemeOverride == true,
                            onClick = { onSetDarkThemeOverride(true) },
                            label = { Text(stringResource(com.agymobile.R.string.dark)) },
                        )
                        FilterChip(
                            selected = uiState.darkThemeOverride == false,
                            onClick = { onSetDarkThemeOverride(false) },
                            label = { Text(stringResource(com.agymobile.R.string.light)) },
                        )
                    }
                }
            }

            item {
                SettingsCard(title = stringResource(com.agymobile.R.string.language_title)) {
                    Text(
                        text = stringResource(com.agymobile.R.string.language_follow_system),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 2.dp),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        AppLocaleOption.entries.forEach { option ->
                            val selected = option == AppLocaleOption.fromCurrentLocales()
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        applyAppLocale(option)
                                    },
                                shape = RoundedCornerShape(10.dp),
                                color = if (selected) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainer
                                },
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 11.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = stringResource(option.displayResId),
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                                        color = if (selected) {
                                            MaterialTheme.colorScheme.onPrimaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.onSurface
                                        },
                                    )
                                    if (selected) {
                                        Icon(
                                            imageVector = AgyIcons.Check,
                                            contentDescription = stringResource(com.agymobile.R.string.selected),
                                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item {
                SettingsCard(title = stringResource(com.agymobile.R.string.font_scale_title)) {
                    Text(
                        text = stringResource(com.agymobile.R.string.font_scale_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            item {
                SettingsCard(title = stringResource(com.agymobile.R.string.custom_instructions_title)) {
                    Text(
                        text = uiState.customInstructionsPreview.ifBlank {
                            stringResource(com.agymobile.R.string.custom_instructions_empty)
                        },
                        style = AgyMonoBodyStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun BrowserAndLinksSubpage(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var openLinksInAppBrowser by remember { mutableStateOf(true) }
    var clearedNotice by remember { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxSize()) {
        SubpageHeader(title = stringResource(com.agymobile.R.string.browser_link_policy), onBack = onBack)

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                SettingsCard(title = stringResource(com.agymobile.R.string.link_open_method)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(com.agymobile.R.string.link_default_browser), style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = stringResource(com.agymobile.R.string.link_default_browser_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Switch(
                            checked = openLinksInAppBrowser,
                            onCheckedChange = { openLinksInAppBrowser = it },
                        )
                    }
                }
            }

            item {
                SettingsCard(title = stringResource(com.agymobile.R.string.browser_data_privacy)) {
                    Text(
                        text = if (clearedNotice) {
                            stringResource(com.agymobile.R.string.cleared_notice)
                        } else {
                            stringResource(com.agymobile.R.string.clear_browser_data_desc)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        onClick = {
                            android.webkit.CookieManager.getInstance().removeAllCookies(null)
                            android.webkit.CookieManager.getInstance().flush()
                            clearedNotice = true
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(com.agymobile.R.string.clear_browser_data))
                    }
                }
            }

            item {
                SettingsCard(title = stringResource(com.agymobile.R.string.domain_whitelist_title)) {
                    Text(
                        text = stringResource(com.agymobile.R.string.domain_whitelist_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
