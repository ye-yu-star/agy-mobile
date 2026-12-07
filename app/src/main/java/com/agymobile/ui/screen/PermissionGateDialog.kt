package com.agymobile.ui.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.agymobile.contract.PermissionRequest
import com.agymobile.contract.RiskLevel
import com.agymobile.ui.components.AgyIcons
import com.agymobile.ui.components.SectionStatusPill
import com.agymobile.ui.state.AgyFormatters
import com.agymobile.ui.theme.AgyMonoBodyStyle
import com.agymobile.ui.theme.AgyMonoCaptionStyle
import com.agymobile.ui.theme.AgyTheme

/**
 * Fail-Closed confirmation dialog for high-risk actions intercepted by `PermissionGate`.
 *
 * The "拒绝" button always acquires initial focus, and dismissing via Back executes Deny.
 */
@Composable
fun PermissionGateDialog(
    request: PermissionRequest,
    pendingCount: Int,
    onDeny: (requestId: String) -> Unit,
    onApproveOnce: (requestId: String) -> Unit,
    onApproveForSession: ((requestId: String) -> Unit)? = null,
) {
    val semantic = AgyTheme.semanticColors
    val denyFocusRequester = remember(request.requestId) { FocusRequester() }

    LaunchedEffect(request.requestId) {
        runCatching { denyFocusRequester.requestFocus() }
    }

    val (riskContainer, riskText) = when (request.riskLevel) {
        RiskLevel.CRITICAL -> semantic.dangerContainer to semantic.dangerText
        RiskLevel.HIGH -> semantic.warningContainer to semantic.warningText
        RiskLevel.MEDIUM -> MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
    }

    Dialog(
        onDismissRequest = { onDeny(request.requestId) },
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
        ),
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(1.dp, riskText.copy(alpha = 0.45f)),
            tonalElevation = 6.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = AgyIcons.ShieldAlert,
                            contentDescription = null,
                            tint = riskText,
                            modifier = Modifier.size(22.dp),
                        )
                        Text(
                            text = stringResource(com.agymobile.R.string.permission_gate_title),
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                    if (pendingCount > 1) {
                        SectionStatusPill(
                            text = stringResource(com.agymobile.R.string.pending_count, pendingCount),
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SectionStatusPill(
                        text = AgyFormatters.riskLevelLabel(request.riskLevel),
                        containerColor = riskContainer,
                        contentColor = riskText,
                    )
                    SectionStatusPill(
                        text = AgyFormatters.operationTypeLabel(request.operationType),
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = request.title,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    )
                    Text(
                        text = request.summary,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = semantic.codeSurface,
                    border = BorderStroke(1.dp, semantic.codeBorder),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = stringResource(com.agymobile.R.string.target_resource),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = request.targetResource,
                            style = AgyMonoBodyStyle,
                            color = semantic.codeText,
                        )
                        if (!request.commandPreview.isNullOrBlank()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = stringResource(com.agymobile.R.string.command_preview),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = request.commandPreview,
                                style = AgyMonoBodyStyle,
                                color = riskText,
                            )
                        }
                    }
                }

                Text(
                    text = stringResource(
                        com.agymobile.R.string.source_tool_timeout,
                        request.sourceTool,
                        (request.timeoutMs / 1000L).coerceAtLeast(1L),
                    ),
                    style = AgyMonoCaptionStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = { onDeny(request.requestId) },
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(denyFocusRequester)
                            .focusable(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = semantic.dangerContainer,
                            contentColor = semantic.dangerText,
                        ),
                    ) {
                        Text(
                            text = stringResource(com.agymobile.R.string.deny),
                            fontWeight = FontWeight.SemiBold,
                        )
                    }

                    OutlinedButton(
                        onClick = { onApproveOnce(request.requestId) },
                        modifier = Modifier.weight(1f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                    ) {
                        Text(
                            text = stringResource(com.agymobile.R.string.allow_once),
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }

                if (onApproveForSession != null) {
                    TextButton(
                        onClick = { onApproveForSession(request.requestId) },
                        modifier = Modifier.align(Alignment.End),
                    ) {
                        Text(
                            text = stringResource(com.agymobile.R.string.allow_for_session),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }
        }
    }
}
