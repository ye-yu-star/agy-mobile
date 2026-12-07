package com.agymobile.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.agymobile.R
import com.agymobile.ui.theme.AgyTheme

/**
 * Display mode for [DeviceKillSwitchBanner].
 */
enum class KillSwitchBannerMode {
    HIDDEN,
    ACTIVE,
    EMERGENCY_STOPPED,
}

/**
 * Resolves whether the global top kill-switch banner should be hidden, show active control
 * with a one-tap stop button, or indicate that emergency stop is latched.
 */
fun resolveKillSwitchBannerMode(
    masterEnabled: Boolean,
    emergencyStopped: Boolean,
): KillSwitchBannerMode = when {
    emergencyStopped -> KillSwitchBannerMode.EMERGENCY_STOPPED
    masterEnabled -> KillSwitchBannerMode.ACTIVE
    else -> KillSwitchBannerMode.HIDDEN
}

/**
 * Returns true whenever the global safety banner should remain visible at the top of the app.
 */
fun shouldShowDeviceKillSwitchBanner(
    masterEnabled: Boolean,
    emergencyStopped: Boolean,
): Boolean = resolveKillSwitchBannerMode(masterEnabled, emergencyStopped) != KillSwitchBannerMode.HIDDEN

/**
 * Compact single-row high-contrast security banner designed to pin at the top of the workspace
 * whenever on-device MCP control is enabled (or latched in emergency stop).
 */
@Composable
fun DeviceKillSwitchBanner(
    masterEnabled: Boolean,
    emergencyStopped: Boolean,
    onEmergencyStop: () -> Unit,
    modifier: Modifier = Modifier,
    endpointLabel: String? = null,
    onOpenConsole: (() -> Unit)? = null,
) {
    val mode = resolveKillSwitchBannerMode(
        masterEnabled = masterEnabled,
        emergencyStopped = emergencyStopped,
    )
    val semantic = AgyTheme.semanticColors

    AnimatedVisibility(
        visible = mode != KillSwitchBannerMode.HIDDEN,
        enter = fadeIn(animationSpec = tween(durationMillis = 160)) + expandVertically(
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMediumLow,
            ),
        ),
        exit = fadeOut(animationSpec = tween(durationMillis = 140)) + shrinkVertically(
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMediumLow,
            ),
        ),
        modifier = modifier,
    ) {
        val isEmergency = mode == KillSwitchBannerMode.EMERGENCY_STOPPED
        val pulseTransition = rememberInfiniteTransition(label = "deviceKillSwitchPulse")
        val dotAlpha by pulseTransition.animateFloat(
            initialValue = if (isEmergency) 1f else 0.3f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 850),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "deviceKillSwitchDotAlpha",
        )

        val containerColor = if (isEmergency) {
            semantic.dangerContainer
        } else {
            semantic.warningContainer
        }
        val contentColor = if (isEmergency) {
            semantic.dangerText
        } else {
            semantic.warningText
        }
        val dotColor = if (isEmergency) {
            semantic.dangerText
        } else {
            semantic.streamingAccent
        }

        val cleanEndpoint = endpointLabel?.trim()?.takeIf { it.isNotEmpty() }
        val statusText = when {
            isEmergency -> stringResource(R.string.p2c_banner_emergency_label)
            cleanEndpoint != null -> stringResource(R.string.p2c_banner_active_with_endpoint, cleanEndpoint)
            else -> stringResource(R.string.p2c_banner_active_label)
        }
        val openConsoleCd = stringResource(R.string.p2c_banner_open_console_cd)

        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = containerColor,
            border = BorderStroke(1.dp, contentColor.copy(alpha = 0.45f)),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 44.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .then(
                            if (onOpenConsole != null) {
                                Modifier
                                    .clickable(role = Role.Button, onClick = onOpenConsole)
                                    .semantics { contentDescription = openConsoleCd }
                            } else {
                                Modifier
                            },
                        )
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .alpha(dotAlpha)
                            .clip(CircleShape)
                            .background(dotColor),
                    )
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = contentColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (!isEmergency) {
                    Button(
                        onClick = onEmergencyStop,
                        shape = RoundedCornerShape(8.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                        modifier = Modifier.defaultMinSize(minHeight = 44.dp),
                    ) {
                        Icon(
                            imageVector = AgyIcons.StopSquare,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = stringResource(R.string.p2c_banner_stop_button),
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }
    }
}
