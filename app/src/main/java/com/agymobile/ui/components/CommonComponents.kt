package com.agymobile.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agymobile.contract.AgyProcessState
import com.agymobile.contract.AuthMethod
import com.agymobile.contract.AuthState
import com.agymobile.contract.TokenUsage
import com.agymobile.contract.TurnUsageMetrics
import com.agymobile.runtime.AccountQuotaSnapshot
import com.agymobile.runtime.QuotaBucketSnapshot
import com.agymobile.runtime.QuotaGroupSnapshot
import com.agymobile.runtime.QuotaPoolKind
import com.agymobile.runtime.QuotaStatusLevel
import com.agymobile.ui.state.AgyFormatters
import com.agymobile.ui.state.ContextWarningLevel
import com.agymobile.ui.theme.AgyMonoCaptionStyle
import com.agymobile.ui.theme.AgyTheme

@Composable
fun TokenCacheBadge(
    cumulativeUsage: TokenUsage,
    onClick: () -> Unit,
    modelSlug: String = "",
    accountQuota: AccountQuotaSnapshot? = null,
    modifier: Modifier = Modifier,
) {
    val semantic = AgyTheme.semanticColors
    val maxTokens = AgyFormatters.contextWindowLimitForModel(modelSlug)
    val usedContext = cumulativeUsage.totalPromptTokens.takeIf { it > 0L } ?: cumulativeUsage.totalTokens
    val warningLevel = AgyFormatters.contextWarningLevel(usedContext, maxTokens)
    val hitGood = cumulativeUsage.cacheHitRate >= 0.50 && cumulativeUsage.cacheReadTokens > 0L
    val activeGroup = accountQuota?.groupForModel(modelSlug)
    val fiveHour = activeGroup?.fiveHourBucket
    val weekly = activeGroup?.weeklyBucket
    val worstQuotaLevel = worstQuotaStatusLevel(fiveHour, weekly)

    val containerColor = when (warningLevel) {
        ContextWarningLevel.CRITICAL -> semantic.dangerContainer
        ContextWarningLevel.WARNING -> semantic.warningContainer
        ContextWarningLevel.NORMAL -> if (hitGood) {
            semantic.cacheHitGoodContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        }
    }
    val contentColor = when (warningLevel) {
        ContextWarningLevel.CRITICAL -> semantic.dangerText
        ContextWarningLevel.WARNING -> semantic.warningText
        ContextWarningLevel.NORMAL -> if (hitGood) {
            semantic.cacheHitGoodText
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        }
    }

    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(10.dp),
        color = containerColor,
        border = BorderStroke(1.dp, contentColor.copy(alpha = 0.25f)),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = AgyIcons.TokenMetrics,
                    contentDescription = stringResource(com.agymobile.R.string.token_cache_detail),
                    tint = contentColor,
                    modifier = Modifier.size(12.dp),
                )
                Text(
                    text = "${AgyFormatters.formatTokenCount(cumulativeUsage.totalTokens)} · ${
                        AgyFormatters.formatCacheHitRatePercent(cumulativeUsage.cacheHitRate)
                    }",
                    style = AgyMonoCaptionStyle.copy(fontWeight = FontWeight.SemiBold),
                    color = contentColor,
                    maxLines = 1,
                    softWrap = false,
                )
            }
            if (fiveHour != null && weekly != null) {
                Text(
                    text = stringResource(
                        com.agymobile.R.string.s25_quota_compact_summary,
                        fiveHour.remainingPercent,
                        weekly.remainingPercent,
                    ),
                    style = AgyMonoCaptionStyle.copy(
                        fontSize = 9.5.sp,
                        lineHeight = 12.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = quotaStatusColor(worstQuotaLevel),
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TokenBreakdownSheet(
    cumulativeUsage: TokenUsage,
    turnHistory: List<TurnUsageMetrics>,
    onDismiss: () -> Unit,
    selectedModel: String = "",
    onCompactContext: (() -> Unit)? = null,
    accountQuota: AccountQuotaSnapshot? = null,
    isRefreshingQuota: Boolean = false,
    quotaErrorMessage: String? = null,
    onRefreshQuota: (() -> Unit)? = null,
    onOpenTokenAnalytics: (() -> Unit)? = null,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val semantic = AgyTheme.semanticColors
    val maxTokens = AgyFormatters.contextWindowLimitForModel(selectedModel)
    val usedContextTokens = cumulativeUsage.totalPromptTokens.takeIf { it > 0L } ?: cumulativeUsage.totalTokens
    val contextRatio = AgyFormatters.calculateContextUsageRatio(usedContextTokens, maxTokens)
    val contextWarning = AgyFormatters.contextWarningLevel(usedContextTokens, maxTokens)
    val contextBarColor = when (contextWarning) {
        ContextWarningLevel.CRITICAL -> semantic.dangerText
        ContextWarningLevel.WARNING -> semantic.warningText
        ContextWarningLevel.NORMAL -> MaterialTheme.colorScheme.primary
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 640.dp),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text(
                    text = stringResource(com.agymobile.R.string.s25_quota_and_context_sheet_title),
                    style = MaterialTheme.typography.titleMedium,
                )
            }

            // 1. Context window occupancy card + /compact action
            item {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(
                        1.dp,
                        when (contextWarning) {
                            ContextWarningLevel.CRITICAL -> semantic.dangerText.copy(alpha = 0.5f)
                            ContextWarningLevel.WARNING -> semantic.warningText.copy(alpha = 0.5f)
                            ContextWarningLevel.NORMAL -> MaterialTheme.colorScheme.outlineVariant
                        },
                    ),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(com.agymobile.R.string.context_window_occupancy),
                                style = MaterialTheme.typography.labelLarge,
                            )
                            Text(
                                text = AgyFormatters.formatContextWindowSummary(usedContextTokens, maxTokens),
                                style = AgyMonoCaptionStyle.copy(fontWeight = FontWeight.SemiBold),
                                color = contextBarColor,
                            )
                        }
                        LinearProgressIndicator(
                            progress = { contextRatio.toFloat().coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp)),
                            color = contextBarColor,
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        )
                        if (contextWarning != ContextWarningLevel.NORMAL) {
                            Text(
                                text = if (contextWarning == ContextWarningLevel.CRITICAL) {
                                    stringResource(com.agymobile.R.string.context_critical_hint)
                                } else {
                                    stringResource(com.agymobile.R.string.context_warning_hint)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = contextBarColor,
                            )
                        }
                        if (onCompactContext != null) {
                            Button(
                                onClick = onCompactContext,
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(10.dp),
                                colors = if (contextWarning == ContextWarningLevel.CRITICAL) {
                                    ButtonDefaults.buttonColors(
                                        containerColor = semantic.dangerContainer,
                                        contentColor = semantic.dangerText,
                                    )
                                } else {
                                    ButtonDefaults.buttonColors()
                                },
                            ) {
                                Text(stringResource(com.agymobile.R.string.compact_context))
                            }
                        }
                    }
                }
            }

            // 2. Dual-pool 5-hour & Weekly real-time quota card
            item {
                DualPoolQuotaSection(
                    accountQuota = accountQuota,
                    isRefreshing = isRefreshingQuota,
                    errorMessage = quotaErrorMessage,
                    onRefreshQuota = onRefreshQuota ?: {},
                    onOpenTokenAnalytics = onOpenTokenAnalytics,
                    selectedModel = selectedModel,
                )
            }

            // 3. Cumulative cache hit rate & token distribution
            item {
                Surface(
                    shape = RoundedCornerShape(12.dp),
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
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(com.agymobile.R.string.cumulative_cache_hit_rate),
                                style = MaterialTheme.typography.labelLarge,
                            )
                            Text(
                                text = AgyFormatters.formatCacheHitRatePercent(cumulativeUsage.cacheHitRate),
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                color = semantic.cacheHitGoodText,
                            )
                        }
                        LinearProgressIndicator(
                            progress = { cumulativeUsage.cacheHitRate.toFloat().coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp)),
                            color = semantic.cacheHitGoodText,
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            MetricColumn(
                                label = stringResource(com.agymobile.R.string.metric_input),
                                value = AgyFormatters.formatExactTokenCount(cumulativeUsage.inputTokens),
                            )
                            MetricColumn(
                                label = stringResource(com.agymobile.R.string.metric_cache_read),
                                value = AgyFormatters.formatExactTokenCount(cumulativeUsage.cacheReadTokens),
                            )
                            MetricColumn(
                                label = stringResource(com.agymobile.R.string.metric_output),
                                value = AgyFormatters.formatExactTokenCount(cumulativeUsage.outputTokens),
                            )
                            MetricColumn(
                                label = stringResource(com.agymobile.R.string.metric_thinking),
                                value = AgyFormatters.formatExactTokenCount(cumulativeUsage.thinkingTokens),
                            )
                        }
                        HorizontalDivider(color = semantic.subtleDivider)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = stringResource(com.agymobile.R.string.context_window_token_detail),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = AgyFormatters.formatExactTokenCount(cumulativeUsage.totalPromptTokens),
                                style = AgyMonoCaptionStyle.copy(fontWeight = FontWeight.SemiBold),
                            )
                        }
                    }
                }
            }

            // 4. Per-turn history
            item {
                Text(
                    text = stringResource(com.agymobile.R.string.per_turn_delta, turnHistory.size),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (turnHistory.isEmpty()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                    ) {
                        Text(
                            text = stringResource(com.agymobile.R.string.no_turn_history),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                        )
                    }
                }
            } else {
                items(
                    items = turnHistory.asReversed(),
                    key = { "turn-${it.turnNumber}" },
                ) { metrics ->
                    TurnMetricRow(metrics = metrics)
                }
            }
        }
    }
}

@Composable
fun DualPoolQuotaSection(
    accountQuota: AccountQuotaSnapshot?,
    isRefreshing: Boolean,
    errorMessage: String?,
    onRefreshQuota: () -> Unit,
    onOpenTokenAnalytics: (() -> Unit)? = null,
    selectedModel: String = "",
    modifier: Modifier = Modifier,
) {
    val semantic = AgyTheme.semanticColors
    val activePoolKind = accountQuota?.groupForModel(selectedModel)?.poolKind

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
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
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = stringResource(com.agymobile.R.string.s25_account_quota_card_title),
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (accountQuota?.isFromCache == true) {
                        SectionStatusPill(
                            text = stringResource(com.agymobile.R.string.s25_quota_cached_badge),
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                TextButton(
                    onClick = onRefreshQuota,
                    enabled = !isRefreshing,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.heightIn(min = 44.dp),
                ) {
                    if (isRefreshing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(com.agymobile.R.string.s25_refreshing_quota),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    } else {
                        Icon(
                            imageVector = AgyIcons.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = stringResource(com.agymobile.R.string.s25_refresh_quota),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }

            if (accountQuota == null || accountQuota.groups.isEmpty()) {
                Text(
                    text = stringResource(com.agymobile.R.string.s25_quota_empty_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    accountQuota.groups.forEachIndexed { idx, group ->
                        if (idx > 0) {
                            HorizontalDivider(color = semantic.subtleDivider)
                        }
                        QuotaPoolCardContent(
                            group = group,
                            isActivePool = activePoolKind != null && group.poolKind == activePoolKind,
                        )
                    }
                }
            }

            if (!errorMessage.isNullOrBlank()) {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = semantic.warningText,
                )
            }

            if (onOpenTokenAnalytics != null) {
                OutlinedButton(
                    onClick = onOpenTokenAnalytics,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Icon(
                        imageVector = AgyIcons.TokenMetrics,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(com.agymobile.R.string.s25_open_full_token_analytics),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}

@Composable
private fun QuotaPoolCardContent(
    group: QuotaGroupSnapshot,
    isActivePool: Boolean,
) {
    val poolTitle = when (group.poolKind) {
        QuotaPoolKind.GEMINI -> stringResource(com.agymobile.R.string.s25_quota_pool_gemini)
        QuotaPoolKind.CLAUDE_GPT -> stringResource(com.agymobile.R.string.s25_quota_pool_claude_gpt)
        QuotaPoolKind.OTHER -> group.name
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = poolTitle,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = if (isActivePool) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            )
            if (isActivePool) {
                SectionStatusPill(
                    text = stringResource(com.agymobile.R.string.s2_api_active_badge),
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }
        group.fiveHourBucket?.let { bucket ->
            QuotaWindowProgressRow(
                label = stringResource(com.agymobile.R.string.s25_quota_window_5h),
                bucket = bucket,
            )
        }
        group.weeklyBucket?.let { bucket ->
            QuotaWindowProgressRow(
                label = stringResource(com.agymobile.R.string.s25_quota_window_weekly),
                bucket = bucket,
            )
        }
    }
}

@Composable
private fun QuotaWindowProgressRow(
    label: String,
    bucket: QuotaBucketSnapshot,
) {
    val statusColor = quotaStatusColor(bucket.statusLevel)
    val statusText = when (bucket.statusLevel) {
        QuotaStatusLevel.NORMAL -> stringResource(com.agymobile.R.string.s25_quota_status_normal)
        QuotaStatusLevel.LOW -> stringResource(com.agymobile.R.string.s25_quota_status_low)
        QuotaStatusLevel.EXHAUSTED -> stringResource(com.agymobile.R.string.s25_quota_status_exhausted)
    }
    val countdownText = formatLocalizedQuotaCountdown(bucket)

    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "$label · $statusText",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = countdownText,
                    style = AgyMonoCaptionStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = stringResource(com.agymobile.R.string.s25_quota_percent_value, bucket.remainingPercent),
                    style = AgyMonoCaptionStyle.copy(fontWeight = FontWeight.SemiBold),
                    color = statusColor,
                )
            }
        }
        LinearProgressIndicator(
            progress = { bucket.remainingFraction.toFloat().coerceIn(0f, 1f) },
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp)),
            color = statusColor,
            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        )
    }
}

@Composable
fun quotaStatusColor(level: QuotaStatusLevel): Color {
    val semantic = AgyTheme.semanticColors
    return when (level) {
        QuotaStatusLevel.NORMAL -> semantic.cacheHitGoodText
        QuotaStatusLevel.LOW -> semantic.warningText
        QuotaStatusLevel.EXHAUSTED -> semantic.dangerText
    }
}

fun worstQuotaStatusLevel(
    first: QuotaBucketSnapshot?,
    second: QuotaBucketSnapshot?,
): QuotaStatusLevel {
    val levels = listOfNotNull(first?.statusLevel, second?.statusLevel)
    return when {
        QuotaStatusLevel.EXHAUSTED in levels -> QuotaStatusLevel.EXHAUSTED
        QuotaStatusLevel.LOW in levels -> QuotaStatusLevel.LOW
        else -> QuotaStatusLevel.NORMAL
    }
}

@Composable
fun formatLocalizedQuotaCountdown(
    bucket: QuotaBucketSnapshot,
    nowMs: Long = System.currentTimeMillis(),
): String {
    val c = bucket.computeResetCountdown(nowMs)
    return when {
        c.isUntouched -> stringResource(com.agymobile.R.string.s25_quota_full_ready)
        c.isLessThanMinute -> stringResource(com.agymobile.R.string.s25_quota_reset_soon)
        c.days > 0L && c.hours > 0L -> stringResource(com.agymobile.R.string.s25_quota_reset_days_hours, c.days.toInt(), c.hours.toInt())
        c.days > 0L -> stringResource(com.agymobile.R.string.s25_quota_reset_days, c.days.toInt())
        c.hours > 0L && c.minutes > 0L -> stringResource(com.agymobile.R.string.s25_quota_reset_hours_mins, c.hours.toInt(), c.minutes.toInt())
        c.hours > 0L -> stringResource(com.agymobile.R.string.s25_quota_reset_hours, c.hours.toInt())
        else -> stringResource(com.agymobile.R.string.s25_quota_reset_mins, c.minutes.coerceAtLeast(1L).toInt())
    }
}

@Composable
private fun MetricColumn(
    label: String,
    value: String,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = AgyMonoCaptionStyle.copy(fontWeight = FontWeight.SemiBold),
        )
    }
}

@Composable
private fun TurnMetricRow(metrics: TurnUsageMetrics) {
    val semantic = AgyTheme.semanticColors
    val delta = metrics.turnDelta
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(com.agymobile.R.string.turn_number, metrics.turnNumber),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                )
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = semantic.cacheHitGoodContainer,
                ) {
                    Text(
                        text = stringResource(
                            com.agymobile.R.string.turn_cache_hit,
                            AgyFormatters.formatCacheHitRatePercent(metrics.turnCacheHitRate),
                        ),
                        style = AgyMonoCaptionStyle,
                        color = semantic.cacheHitGoodText,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
            Text(
                text = stringResource(
                    com.agymobile.R.string.turn_token_delta,
                    AgyFormatters.formatExactTokenCount(delta.inputTokens),
                    AgyFormatters.formatExactTokenCount(delta.cacheReadTokens),
                    AgyFormatters.formatExactTokenCount(delta.outputTokens),
                ) + if (delta.thinkingTokens > 0L) {
                    stringResource(
                        com.agymobile.R.string.turn_thinking_delta,
                        AgyFormatters.formatExactTokenCount(delta.thinkingTokens),
                    )
                } else {
                    ""
                },
                style = AgyMonoCaptionStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
fun ProcessStatusDot(
    processState: AgyProcessState,
    modifier: Modifier = Modifier,
) {
    val semantic = AgyTheme.semanticColors
    val (color, label) = when (processState) {
        AgyProcessState.Idle -> MaterialTheme.colorScheme.outline to stringResource(com.agymobile.R.string.process_idle)
        is AgyProcessState.Starting -> semantic.warningText to stringResource(com.agymobile.R.string.process_starting)
        is AgyProcessState.Running -> semantic.cacheHitGoodText to stringResource(com.agymobile.R.string.process_running)
        AgyProcessState.Stopping -> semantic.warningText to stringResource(com.agymobile.R.string.process_stopping)
        is AgyProcessState.Exited -> MaterialTheme.colorScheme.outline to stringResource(com.agymobile.R.string.process_exited, processState.exitCode)
        is AgyProcessState.Failed -> semantic.dangerText to stringResource(com.agymobile.R.string.process_failed)
    }

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(color),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun AuthCompactChip(
    authState: AuthState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val semantic = AgyTheme.semanticColors
    val (text, container, tint) = when (authState) {
        is AuthState.Authenticated -> {
            val prefix = when (authState.method) {
                AuthMethod.OAUTH_PKCE -> "Google"
                AuthMethod.GEMINI_API_KEY -> "API Key"
            }
            val label = authState.accountHint?.takeIf { it.isNotBlank() }?.let { "$prefix · $it" } ?: prefix
            Triple(label, MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer)
        }

        is AuthState.AwaitingBrowserCallback -> Triple(stringResource(com.agymobile.R.string.auth_waiting), semantic.warningContainer, semantic.warningText)
        AuthState.VerifyingCode -> Triple(stringResource(com.agymobile.R.string.auth_verifying), semantic.warningContainer, semantic.warningText)
        is AuthState.Error -> Triple(stringResource(com.agymobile.R.string.auth_error), semantic.dangerContainer, semantic.dangerText)
        AuthState.Unauthenticated -> Triple(stringResource(com.agymobile.R.string.auth_not_logged_in), semantic.warningContainer, semantic.warningText)
    }

    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(8.dp),
        color = container,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

@Composable
fun SectionStatusPill(
    text: String,
    containerColor: androidx.compose.ui.graphics.Color,
    contentColor: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(6.dp),
        color = containerColor,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
        )
    }
}
