package com.agymobile.ui.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agymobile.runtime.AnalyticsQuotaPool
import com.agymobile.runtime.DailyTokenActivity
import com.agymobile.runtime.TokenAnalyticsSnapshot
import com.agymobile.runtime.TokenRankingItem
import com.agymobile.ui.components.AgyIcons
import com.agymobile.ui.components.DualPoolQuotaSection
import com.agymobile.ui.components.SectionStatusPill
import com.agymobile.ui.state.AgyFormatters
import com.agymobile.ui.state.AgyUiState
import com.agymobile.ui.theme.AgyMonoBodyStyle
import com.agymobile.ui.theme.AgyMonoCaptionStyle
import com.agymobile.ui.theme.AgyTheme
import java.util.Locale

enum class TokenRankingDimension {
    BY_MODEL,
    BY_POOL,
    BY_PROJECT,
    BY_SESSION,
}

@Composable
fun TokenAnalyticsScreen(
    uiState: AgyUiState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onRefreshQuota: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val snapshot = uiState.tokenAnalytics ?: TokenAnalyticsSnapshot()
    var selectedDimension by remember { mutableStateOf(TokenRankingDimension.BY_MODEL) }
    var selectedHeatmapDay by remember { mutableStateOf<DailyTokenActivity?>(null) }

    val rankingItems = when (selectedDimension) {
        TokenRankingDimension.BY_MODEL -> snapshot.modelRankings
        TokenRankingDimension.BY_POOL -> snapshot.poolRankings
        TokenRankingDimension.BY_PROJECT -> snapshot.projectRankings
        TokenRankingDimension.BY_SESSION -> snapshot.topConversations
    }

    Column(modifier = modifier.fillMaxSize()) {
        AnalyticsTopHeader(
            isRefreshing = uiState.isRefreshingAnalytics || uiState.isRefreshingQuota,
            onBack = onBack,
            onRefresh = onRefresh,
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 1. Live dual-pool quota strip (5h + Weekly)
            item {
                DualPoolQuotaSection(
                    accountQuota = uiState.accountQuota,
                    isRefreshing = uiState.isRefreshingQuota,
                    errorMessage = uiState.quotaErrorMessage,
                    onRefreshQuota = onRefreshQuota,
                    onOpenTokenAnalytics = null,
                    selectedModel = uiState.selectedModel,
                )
            }

            // 2. 4 Core KPI cards (2x2 grid)
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        AnalyticsKpiCard(
                            title = stringResource(com.agymobile.R.string.s25_kpi_total_tokens),
                            primaryValue = AgyFormatters.formatTokenCount(snapshot.totalTokens),
                            secondaryValue = AgyFormatters.formatExactTokenCount(snapshot.totalTokens),
                            accentColor = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f),
                        )
                        AnalyticsKpiCard(
                            title = stringResource(com.agymobile.R.string.s25_kpi_cache_hit_rate),
                            primaryValue = AgyFormatters.formatCacheHitRatePercent(snapshot.cacheHitRate),
                            secondaryValue = "${AgyFormatters.formatTokenCount(snapshot.totalCacheReadTokens)} cached",
                            accentColor = AgyTheme.semanticColors.cacheHitGoodText,
                            progressRatio = snapshot.cacheHitRate.toFloat().coerceIn(0f, 1f),
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        AnalyticsKpiCard(
                            title = stringResource(com.agymobile.R.string.s25_kpi_est_api_cost),
                            primaryValue = formatUsdCost(snapshot.estimatedCostUsd),
                            secondaryValue = stringResource(com.agymobile.R.string.s25_kpi_cost_note),
                            accentColor = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        AnalyticsKpiCard(
                            title = stringResource(com.agymobile.R.string.s25_kpi_sessions_turns),
                            primaryValue = snapshot.totalConversations.toString(),
                            secondaryValue = stringResource(
                                com.agymobile.R.string.s25_kpi_sessions_detail,
                                snapshot.localConversations,
                                snapshot.totalTurns,
                            ),
                            badgeText = if (snapshot.historicalDbAvailable) {
                                stringResource(
                                    com.agymobile.R.string.s25_kpi_history_db_badge,
                                    snapshot.historicalDbConversations,
                                )
                            } else {
                                null
                            },
                            accentColor = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            // 3. Token breakdown distribution bar
            item {
                TokenDistributionCard(snapshot = snapshot)
            }

            // 4. 12-week (84-day) GitHub-style activity heatmap
            item {
                ActivityHeatmapCard(
                    heatmapDays = snapshot.heatmapDays,
                    selectedDay = selectedHeatmapDay,
                    onSelectDay = { day ->
                        selectedHeatmapDay = if (selectedHeatmapDay?.dateIso == day.dateIso) null else day
                    },
                )
            }

            // 5. Segmented dimension selector for rankings
            item {
                RankingSectionHeader(
                    selectedDimension = selectedDimension,
                    onSelectDimension = { selectedDimension = it },
                )
            }

            if (rankingItems.isEmpty()) {
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Text(
                            text = stringResource(com.agymobile.R.string.s25_ranking_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
            } else {
                itemsIndexed(
                    items = rankingItems,
                    key = { idx, item -> "${selectedDimension.name}-$idx-${item.id}" },
                ) { index, item ->
                    val localizedItem = if (selectedDimension == TokenRankingDimension.BY_POOL) {
                        val localizedPoolLabel = when (item.id) {
                            AnalyticsQuotaPool.GEMINI_MODELS.id -> stringResource(com.agymobile.R.string.s25_quota_pool_gemini)
                            AnalyticsQuotaPool.CLAUDE_GPT.id -> stringResource(com.agymobile.R.string.s25_quota_pool_claude_gpt)
                            AnalyticsQuotaPool.SECONDARY_API.id -> stringResource(com.agymobile.R.string.s25_quota_pool_secondary)
                            else -> item.label
                        }
                        item.copy(label = localizedPoolLabel, subtitle = "")
                    } else {
                        item
                    }
                    RankingRowCard(
                        rank = index + 1,
                        item = localizedItem,
                        isSessionMode = selectedDimension == TokenRankingDimension.BY_SESSION,
                    )
                }
            }
        }
    }
}

@Composable
private fun AnalyticsTopHeader(
    isRefreshing: Boolean,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 1.dp,
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = AgyIcons.ArrowBack,
                        contentDescription = stringResource(com.agymobile.R.string.back),
                        modifier = Modifier.size(20.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(com.agymobile.R.string.s25_analytics_title),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(com.agymobile.R.string.s25_analytics_subtitle),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(
                    onClick = onRefresh,
                    enabled = !isRefreshing,
                    modifier = Modifier.size(48.dp),
                ) {
                    if (isRefreshing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Icon(
                            imageVector = AgyIcons.Refresh,
                            contentDescription = stringResource(com.agymobile.R.string.s25_analytics_refresh_cd),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
            HorizontalDivider(color = AgyTheme.semanticColors.subtleDivider)
        }
    }
}

@Composable
private fun AnalyticsKpiCard(
    title: String,
    primaryValue: String,
    secondaryValue: String,
    accentColor: Color,
    modifier: Modifier = Modifier,
    progressRatio: Float? = null,
    badgeText: String? = null,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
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
                    text = title,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (!badgeText.isNullOrBlank()) {
                    SectionStatusPill(
                        text = badgeText,
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
            Text(
                text = primaryValue,
                style = AgyMonoBodyStyle.copy(
                    fontSize = 19.sp,
                    lineHeight = 24.sp,
                    fontWeight = FontWeight.Bold,
                ),
                color = accentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (progressRatio != null) {
                LinearProgressIndicator(
                    progress = { progressRatio },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp)),
                    color = accentColor,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                )
            }
            Text(
                text = secondaryValue,
                style = AgyMonoCaptionStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun TokenDistributionCard(snapshot: TokenAnalyticsSnapshot) {
    val semantic = AgyTheme.semanticColors
    val totalComponents = (
        snapshot.totalInputTokens +
            snapshot.totalCacheReadTokens +
            snapshot.totalOutputTokens +
            snapshot.totalThinkingTokens
        ).coerceAtLeast(1L)

    val inputColor = MaterialTheme.colorScheme.secondary
    val cacheColor = semantic.cacheHitGoodText
    val outputColor = MaterialTheme.colorScheme.primary
    val thinkingColor = semantic.warningText

    Surface(
        modifier = Modifier.fillMaxWidth(),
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
            Text(
                text = stringResource(com.agymobile.R.string.s25_token_distribution_title),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            )

            // Segmented horizontal ratio bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                horizontalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                val segments = listOf(
                    snapshot.totalInputTokens to inputColor,
                    snapshot.totalCacheReadTokens to cacheColor,
                    snapshot.totalOutputTokens to outputColor,
                    snapshot.totalThinkingTokens to thinkingColor,
                )
                segments.forEach { (value, color) ->
                    val weight = (value.toFloat() / totalComponents.toFloat()).coerceAtLeast(0f)
                    if (weight > 0.005f) {
                        Box(
                            modifier = Modifier
                                .weight(weight)
                                .height(8.dp)
                                .background(color),
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                DistributionLegendItem(
                    label = stringResource(com.agymobile.R.string.metric_input),
                    value = AgyFormatters.formatTokenCount(snapshot.totalInputTokens),
                    dotColor = inputColor,
                )
                DistributionLegendItem(
                    label = stringResource(com.agymobile.R.string.metric_cache_read),
                    value = AgyFormatters.formatTokenCount(snapshot.totalCacheReadTokens),
                    dotColor = cacheColor,
                )
                DistributionLegendItem(
                    label = stringResource(com.agymobile.R.string.metric_output),
                    value = AgyFormatters.formatTokenCount(snapshot.totalOutputTokens),
                    dotColor = outputColor,
                )
                DistributionLegendItem(
                    label = stringResource(com.agymobile.R.string.metric_thinking),
                    value = AgyFormatters.formatTokenCount(snapshot.totalThinkingTokens),
                    dotColor = thinkingColor,
                )
            }
        }
    }
}

@Composable
private fun DistributionLegendItem(
    label: String,
    value: String,
    dotColor: Color,
) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(dotColor),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = value,
            style = AgyMonoCaptionStyle.copy(fontWeight = FontWeight.SemiBold),
        )
    }
}

@Composable
private fun ActivityHeatmapCard(
    heatmapDays: List<DailyTokenActivity>,
    selectedDay: DailyTokenActivity?,
    onSelectDay: (DailyTokenActivity) -> Unit,
) {
    val activeDaysCount = heatmapDays.count { it.intensityLevel > 0 }
    val weeks = remember(heatmapDays) { heatmapDays.chunked(7) }

    Surface(
        modifier = Modifier.fillMaxWidth(),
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
                    text = stringResource(com.agymobile.R.string.s25_heatmap_title),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                )
                SectionStatusPill(
                    text = stringResource(com.agymobile.R.string.s25_heatmap_active_days, activeDaysCount),
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // 12 columns x 7 rows GitHub-style intensity grid
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                weeks.forEach { weekDays ->
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        weekDays.forEach { day ->
                            val isSelected = selectedDay?.dateIso == day.dateIso
                            val cellColor = heatmapCellColor(day.intensityLevel)
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(1f)
                                    .clip(RoundedCornerShape(3.dp))
                                    .background(cellColor)
                                    .then(
                                        if (isSelected) {
                                            Modifier.border(
                                                width = 1.5.dp,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                shape = RoundedCornerShape(3.dp),
                                            )
                                        } else {
                                            Modifier
                                        },
                                    )
                                    .clickable { onSelectDay(day) },
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (selectedDay != null) {
                        stringResource(
                            com.agymobile.R.string.s25_heatmap_day_detail,
                            selectedDay.dateIso,
                            AgyFormatters.formatTokenCount(selectedDay.totalTokens),
                            selectedDay.conversationCount,
                        )
                    } else {
                        stringResource(com.agymobile.R.string.s25_heatmap_tap_hint)
                    },
                    style = AgyMonoCaptionStyle,
                    color = if (selectedDay != null) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = stringResource(com.agymobile.R.string.s25_heatmap_less),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    for (lvl in 0..4) {
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(heatmapCellColor(lvl)),
                        )
                    }
                    Text(
                        text = stringResource(com.agymobile.R.string.s25_heatmap_more),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun heatmapCellColor(intensityLevel: Int): Color {
    val empty = MaterialTheme.colorScheme.surfaceContainerHigh
    val primary = MaterialTheme.colorScheme.primary
    val container = MaterialTheme.colorScheme.primaryContainer
    return when (intensityLevel.coerceIn(0, 4)) {
        0 -> empty
        1 -> container.copy(alpha = 0.72f)
        2 -> primary.copy(alpha = 0.42f)
        3 -> primary.copy(alpha = 0.72f)
        else -> primary
    }
}

@Composable
private fun RankingSectionHeader(
    selectedDimension: TokenRankingDimension,
    onSelectDimension: (TokenRankingDimension) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(com.agymobile.R.string.s25_ranking_title),
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val tabs = listOf(
                TokenRankingDimension.BY_MODEL to stringResource(com.agymobile.R.string.s25_rank_by_model),
                TokenRankingDimension.BY_POOL to stringResource(com.agymobile.R.string.s25_rank_by_pool),
                TokenRankingDimension.BY_PROJECT to stringResource(com.agymobile.R.string.s25_rank_by_project),
                TokenRankingDimension.BY_SESSION to stringResource(com.agymobile.R.string.s25_rank_by_session),
            )
            tabs.forEach { (dim, label) ->
                FilterChip(
                    selected = selectedDimension == dim,
                    onClick = { onSelectDimension(dim) },
                    label = {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium,
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
                    modifier = Modifier.heightIn(min = 44.dp),
                )
            }
        }
    }
}

@Composable
private fun RankingRowCard(
    rank: Int,
    item: TokenRankingItem,
    isSessionMode: Boolean,
) {
    val semantic = AgyTheme.semanticColors
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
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
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = if (rank <= 3) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                    ) {
                        Text(
                            text = "#$rank",
                            style = AgyMonoCaptionStyle.copy(fontWeight = FontWeight.SemiBold),
                            color = if (rank <= 3) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.label,
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (item.subtitle.isNotBlank()) {
                            Text(
                                text = item.subtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = AgyFormatters.formatTokenCount(item.totalTokens),
                    style = AgyMonoBodyStyle.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            LinearProgressIndicator(
                progress = { item.shareRatio.toFloat().coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp)),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            )

            Text(
                text = if (isSessionMode) {
                    stringResource(
                        com.agymobile.R.string.s25_ranking_session_meta,
                        item.turnCount,
                        AgyFormatters.formatCacheHitRatePercent(item.cacheHitRate),
                        formatUsdCost(item.estimatedCostUsd),
                    )
                } else {
                    stringResource(
                        com.agymobile.R.string.s25_ranking_meta_row,
                        item.conversationCount,
                        item.turnCount,
                        AgyFormatters.formatCacheHitRatePercent(item.cacheHitRate),
                        formatUsdCost(item.estimatedCostUsd),
                    )
                },
                style = AgyMonoCaptionStyle,
                color = if (item.cacheHitRate >= 0.5) {
                    semantic.cacheHitGoodText
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun formatUsdCost(costUsd: Double): String {
    val safe = if (costUsd.isNaN() || costUsd.isInfinite() || costUsd < 0.0) 0.0 else costUsd
    return if (safe in 0.0001..0.0099) {
        String.format(Locale.US, "$%.4f", safe)
    } else {
        String.format(Locale.US, "$%.2f", safe)
    }
}
