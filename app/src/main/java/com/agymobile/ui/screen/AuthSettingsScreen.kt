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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.agymobile.contract.AgyPermissionMode
import com.agymobile.contract.AuthMethod
import com.agymobile.contract.AuthState
import com.agymobile.ui.components.AgyIcons
import com.agymobile.ui.components.SectionStatusPill
import com.agymobile.ui.state.AgyUiState
import com.agymobile.ui.state.ProxyConfig
import com.agymobile.ui.theme.AgyMonoBodyStyle
import com.agymobile.ui.theme.AgyMonoCaptionStyle
import com.agymobile.ui.theme.AgyTheme

@Composable
fun AuthSettingsScreen(
    uiState: AgyUiState,
    onRefreshAuthStatus: () -> Unit,
    onStartPkceLogin: () -> Unit,
    onOpenAuthUrl: (String) -> Unit,
    onPkceCodeInputChange: (String) -> Unit,
    onSubmitPkceCode: () -> Unit,
    onCancelPkceLogin: () -> Unit,
    onSaveApiKey: (String) -> Unit,
    onClearCredentials: () -> Unit,
    onUpdateProxyConfig: (ProxyConfig) -> Unit,
    onSelectPermissionMode: (AgyPermissionMode) -> Unit,
    onRefreshBinaryStatus: () -> Unit,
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

    LazyColumn(
        modifier = modifier.fillMaxSize(),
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

        if (!uiState.authStatusMessage.isNullOrBlank()) {
            item {
                FeedbackBanner(
                    text = uiState.authStatusMessage,
                    isError = false,
                )
            }
        }
        if (!uiState.authErrorMessage.isNullOrBlank()) {
            item {
                FeedbackBanner(
                    text = uiState.authErrorMessage,
                    isError = true,
                )
            }
        }

        // Google PKCE OAuth Flow
        item {
            SettingsCard(title = stringResource(com.agymobile.R.string.google_pkce_login)) {
                Text(
                    text = stringResource(com.agymobile.R.string.pkce_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                val authState = uiState.authState
                when (authState) {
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

        // Compliant GEMINI_API_KEY configuration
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
                        val key = apiKeyDraft
                        onSaveApiKey(key)
                        apiKeyDraft = ""
                    },
                    enabled = !uiState.authBusy && apiKeyDraft.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(com.agymobile.R.string.save_api_key))
                }
            }
        }

        // Proxy Configuration
        item {
            SettingsCard(title = stringResource(com.agymobile.R.string.proxy_config_title_short)) {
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
                            selected = httpProxyDraft == "socks5://127.0.0.1:1080",
                            onClick = {
                                httpProxyDraft = "socks5://127.0.0.1:1080"
                                httpsProxyDraft = "socks5://127.0.0.1:1080"
                            },
                            label = { Text(stringResource(com.agymobile.R.string.proxy_socks5_1080), style = AgyMonoCaptionStyle) },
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
                        text = uiState.proxyValidationError,
                        style = MaterialTheme.typography.bodySmall,
                        color = semantic.dangerText,
                    )
                } else if (!uiState.proxySavedMessage.isNullOrBlank()) {
                    Text(
                        text = uiState.proxySavedMessage,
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

        // Permission preset & runtime diagnostics
        item {
            SettingsCard(title = stringResource(com.agymobile.R.string.security_gate_runtime)) {
                Text(
                    text = stringResource(com.agymobile.R.string.permission_preset_desc),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AgyPermissionMode.entries.forEach { mode ->
                        FilterChip(
                            selected = uiState.selectedPermissionMode == mode,
                            onClick = { onSelectPermissionMode(mode) },
                            label = { Text(mode.cliValue, style = AgyMonoCaptionStyle) },
                        )
                    }
                }

                HorizontalDivider(color = semantic.subtleDivider)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(stringResource(com.agymobile.R.string.native_binary), style = MaterialTheme.typography.labelLarge)
                        Text(
                            text = when (uiState.binaryAvailable) {
                                true -> uiState.binaryPath ?: stringResource(com.agymobile.R.string.ready)
                                false -> uiState.binaryDiagnosticError ?: stringResource(com.agymobile.R.string.binary_not_found)
                                null -> stringResource(com.agymobile.R.string.binary_locator_not_injected)
                            },
                            style = AgyMonoCaptionStyle,
                            color = when (uiState.binaryAvailable) {
                                true -> semantic.cacheHitGoodText
                                false -> semantic.dangerText
                                null -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                    TextButton(onClick = onRefreshBinaryStatus) {
                        Text(stringResource(com.agymobile.R.string.detect))
                    }
                }
            }
        }
    }
}

@Composable
internal fun AuthStatusSummaryCard(
    uiState: AgyUiState,
    onRefreshAuthStatus: () -> Unit,
    onClearCredentials: () -> Unit,
) {
    val semantic = AgyTheme.semanticColors
    val auth = uiState.authState
    val (badgeText, badgeBg, badgeFg) = when (auth) {
        is AuthState.Authenticated -> Triple(stringResource(com.agymobile.R.string.authenticated), semantic.cacheHitGoodContainer, semantic.cacheHitGoodText)
        is AuthState.AwaitingBrowserCallback -> Triple(stringResource(com.agymobile.R.string.waiting_auth_callback), semantic.warningContainer, semantic.warningText)
        AuthState.VerifyingCode -> Triple(stringResource(com.agymobile.R.string.verifying), semantic.warningContainer, semantic.warningText)
        is AuthState.Error -> Triple(stringResource(com.agymobile.R.string.auth_error), semantic.dangerContainer, semantic.dangerText)
        AuthState.Unauthenticated -> Triple(stringResource(com.agymobile.R.string.unauthenticated), semantic.warningContainer, semantic.warningText)
    }

    SettingsCard(title = stringResource(com.agymobile.R.string.current_login_status)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SectionStatusPill(
                text = badgeText,
                containerColor = badgeBg,
                contentColor = badgeFg,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(onClick = onRefreshAuthStatus) {
                    Text(stringResource(com.agymobile.R.string.refresh_status))
                }
                if (auth is AuthState.Authenticated) {
                    TextButton(onClick = onClearCredentials) {
                        Text(stringResource(com.agymobile.R.string.clear_credentials), color = semantic.dangerText)
                    }
                }
            }
        }

        when (auth) {
            is AuthState.Authenticated -> {
                val methodName = when (auth.method) {
                    AuthMethod.OAUTH_PKCE -> "Google OAuth PKCE (agy acp --login)"
                    AuthMethod.GEMINI_API_KEY -> "GEMINI_API_KEY (Android Keystore)"
                }
                Text(stringResource(com.agymobile.R.string.auth_method, methodName), style = MaterialTheme.typography.bodyMedium)
                if (!auth.accountHint.isNullOrBlank()) {
                    Text(
                        text = stringResource(com.agymobile.R.string.account_credential, auth.accountHint),
                        style = AgyMonoBodyStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            is AuthState.Error -> {
                Text(
                    text = auth.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = semantic.dangerText,
                )
            }

            AuthState.Unauthenticated -> {
                Text(
                    text = stringResource(com.agymobile.R.string.no_credentials_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            else -> Unit
        }
    }
}

@Composable
internal fun SettingsCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            )
            content()
        }
    }
}

@Composable
internal fun FeedbackBanner(
    text: String,
    isError: Boolean,
) {
    val semantic = AgyTheme.semanticColors
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = if (isError) semantic.dangerContainer else semantic.cacheHitGoodContainer,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = if (isError) semantic.dangerText else semantic.cacheHitGoodText,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
        )
    }
}
