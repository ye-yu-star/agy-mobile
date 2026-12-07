package com.agymobile.ui.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.agymobile.contract.McpServerStatus
import com.agymobile.contract.PluginCatalogSource
import com.agymobile.ui.components.AgyIcons
import com.agymobile.ui.components.SectionStatusPill
import com.agymobile.ui.state.AgyFormatters
import com.agymobile.ui.state.AgyUiState
import com.agymobile.ui.state.MarketPluginCategory
import com.agymobile.ui.state.MarketPluginItem
import com.agymobile.ui.state.PluginEntry
import com.agymobile.ui.theme.AgyMonoCaptionStyle
import com.agymobile.ui.theme.AgyTheme
import java.util.Locale

private enum class ExtensionsTab(val labelResId: Int) {
    MARKETPLACE(com.agymobile.R.string.plugin_market),
    INSTALLED(com.agymobile.R.string.installed),
    MCP_CLOUD(com.agymobile.R.string.mcp_extensions),
}

/**
 * Pure filter helper for marketplace search and category capsules (also covered by unit tests).
 */
fun filterMarketPlugins(
    plugins: List<MarketPluginItem>,
    query: String,
    category: MarketPluginCategory,
    source: PluginCatalogSource? = null,
): List<MarketPluginItem> {
    val q = query.trim().lowercase(Locale.US)
    return plugins.filter { item ->
        val matchesSource = source == null || item.source == source
        val matchesCategory = category == MarketPluginCategory.ALL || item.category == category
        val matchesQuery = q.isEmpty() ||
            item.name.lowercase(Locale.US).contains(q) ||
            item.id.lowercase(Locale.US).contains(q) ||
            item.author.lowercase(Locale.US).contains(q) ||
            item.description.lowercase(Locale.US).contains(q)
        matchesSource && matchesCategory && matchesQuery
    }
}

@Composable
fun ExtensionsScreen(
    uiState: AgyUiState,
    onToggleSshMcp: (Boolean) -> Unit,
    onToggleDeviceMcp: (Boolean) -> Unit,
    onClearSessionRules: () -> Unit,
    onDismissNotice: () -> Unit,
    onPluginInstallSpecChange: (String) -> Unit,
    onInstallPlugin: () -> Unit,
    onSetPluginEnabled: (pluginId: String, enabled: Boolean) -> Unit,
    onUninstallPlugin: (pluginId: String) -> Unit,
    onRefreshPlugins: () -> Unit,
    onMarketSearchQueryChange: (String) -> Unit = {},
    onSelectMarketCategory: (MarketPluginCategory) -> Unit = {},
    onSelectMarketSource: (PluginCatalogSource?) -> Unit = {},
    onRefreshMarket: () -> Unit = onRefreshPlugins,
    onInstallMarketPlugin: (MarketPluginItem) -> Unit = {},
    onSetMarketPluginEnabled: (pluginId: String, enabled: Boolean) -> Unit = onSetPluginEnabled,
    onUninstallMarketPlugin: (pluginId: String) -> Unit = onUninstallPlugin,
    onOpenGitHubInstallDialog: () -> Unit = {},
    onDismissGitHubInstallDialog: () -> Unit = {},
    onGitHubInstallUrlChange: (String) -> Unit = {},
    onSubmitGitHubInstall: (String) -> Unit = {},
    onOpenSidecarPanel: (panelId: String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val semantic = AgyTheme.semanticColors
    var selectedTabIndex by remember { mutableIntStateOf(0) }

    Column(modifier = modifier.fillMaxSize()) {
        TabRow(
            selectedTabIndex = selectedTabIndex,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            ExtensionsTab.entries.forEachIndexed { index, tab ->
                Tab(
                    selected = selectedTabIndex == index,
                    onClick = { selectedTabIndex = index },
                    text = {
                        Text(
                            text = if (tab == ExtensionsTab.INSTALLED) {
                                stringResource(com.agymobile.R.string.installed_plugins_count, uiState.installedPlugins.size)
                            } else {
                                stringResource(tab.labelResId)
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                )
            }
        }

        if (!uiState.extensionNotice.isNullOrBlank()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(0.dp),
                color = semantic.warningContainer,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = uiState.extensionNotice,
                        style = MaterialTheme.typography.bodySmall,
                        color = semantic.warningText,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onDismissNotice) {
                        Text(stringResource(com.agymobile.R.string.got_it), color = semantic.warningText)
                    }
                }
            }
        }

        when (ExtensionsTab.entries[selectedTabIndex]) {
            ExtensionsTab.MARKETPLACE -> MarketplaceTab(
                uiState = uiState,
                onSearchQueryChange = onMarketSearchQueryChange,
                onSelectCategory = onSelectMarketCategory,
                onSelectSource = onSelectMarketSource,
                onRefreshMarket = onRefreshMarket,
                onInstallMarketPlugin = onInstallMarketPlugin,
                onSetMarketPluginEnabled = onSetMarketPluginEnabled,
                onUninstallMarketPlugin = onUninstallMarketPlugin,
                onOpenGitHubInstallDialog = onOpenGitHubInstallDialog,
                onOpenSidecarPanel = onOpenSidecarPanel,
            )

            ExtensionsTab.INSTALLED -> InstalledPluginsTab(
                uiState = uiState,
                onInstallSpecChange = onPluginInstallSpecChange,
                onInstall = onInstallPlugin,
                onSetEnabled = onSetPluginEnabled,
                onUninstall = onUninstallPlugin,
                onRefresh = onRefreshPlugins,
                onOpenSidecarPanel = onOpenSidecarPanel,
            )

            ExtensionsTab.MCP_CLOUD -> McpCloudTab(
                uiState = uiState,
                onToggleSshMcp = onToggleSshMcp,
                onToggleDeviceMcp = onToggleDeviceMcp,
                onClearSessionRules = onClearSessionRules,
            )
        }
    }

    if (uiState.isGitHubInstallDialogVisible) {
        GitHubInstallDialog(
            urlInput = uiState.githubInstallUrlInput,
            onUrlChange = onGitHubInstallUrlChange,
            onDismiss = onDismissGitHubInstallDialog,
            onConfirm = { onSubmitGitHubInstall(uiState.githubInstallUrlInput) },
        )
    }
}

@Composable
private fun MarketplaceTab(
    uiState: AgyUiState,
    onSearchQueryChange: (String) -> Unit,
    onSelectCategory: (MarketPluginCategory) -> Unit,
    onSelectSource: (PluginCatalogSource?) -> Unit,
    onRefreshMarket: () -> Unit,
    onInstallMarketPlugin: (MarketPluginItem) -> Unit,
    onSetMarketPluginEnabled: (pluginId: String, enabled: Boolean) -> Unit,
    onUninstallMarketPlugin: (pluginId: String) -> Unit,
    onOpenGitHubInstallDialog: () -> Unit,
    onOpenSidecarPanel: (panelId: String) -> Unit,
) {
    val semantic = AgyTheme.semanticColors
    val filtered = remember(
        uiState.marketPlugins,
        uiState.marketSearchQuery,
        uiState.selectedMarketCategory,
        uiState.selectedMarketSourceFilter,
    ) {
        filterMarketPlugins(
            plugins = uiState.marketPlugins,
            query = uiState.marketSearchQuery,
            category = uiState.selectedMarketCategory,
            source = uiState.selectedMarketSourceFilter,
        )
    }
    val sidecarPanelIdByPluginId = remember(uiState.sidecarPanels, uiState.officialPluginSummaries) {
        buildMap<String, String> {
            uiState.officialPluginSummaries.forEach { summary ->
                summary.sidecarPanels.firstOrNull()?.let { panel ->
                    put(summary.pluginId, panel.id)
                }
            }
            uiState.sidecarPanels.forEach { panel ->
                put(panel.pluginId, panel.id)
            }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Search + GitHub Install + Refresh bar
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = uiState.marketSearchQuery,
                        onValueChange = onSearchQueryChange,
                        placeholder = { Text(stringResource(com.agymobile.R.string.search_plugins_hint)) },
                        leadingIcon = {
                            Icon(
                                imageVector = AgyIcons.Search,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onRefreshMarket) {
                        Icon(
                            imageVector = AgyIcons.Refresh,
                            contentDescription = stringResource(com.agymobile.R.string.refresh_market),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                // Provenance source filter chips: All / Official / Partners / Community
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilterChip(
                        selected = uiState.selectedMarketSourceFilter == null,
                        onClick = { onSelectSource(null) },
                        label = {
                            Text(
                                stringResource(com.agymobile.R.string.m3_plugin_source_all),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        },
                    )
                    FilterChip(
                        selected = uiState.selectedMarketSourceFilter == PluginCatalogSource.OFFICIAL,
                        onClick = { onSelectSource(PluginCatalogSource.OFFICIAL) },
                        label = {
                            Text(
                                stringResource(com.agymobile.R.string.m3_plugin_source_official),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        },
                    )
                    FilterChip(
                        selected = uiState.selectedMarketSourceFilter == PluginCatalogSource.PARTNERS,
                        onClick = { onSelectSource(PluginCatalogSource.PARTNERS) },
                        label = {
                            Text(
                                stringResource(com.agymobile.R.string.m3_plugin_source_partners),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        },
                    )
                    FilterChip(
                        selected = uiState.selectedMarketSourceFilter == PluginCatalogSource.COMMUNITY,
                        onClick = { onSelectSource(PluginCatalogSource.COMMUNITY) },
                        label = {
                            Text(
                                stringResource(com.agymobile.R.string.m3_plugin_source_community),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        },
                    )
                }

                // Category filter capsules + GitHub URL install entry
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MarketPluginCategory.entries.forEach { category ->
                        FilterChip(
                            selected = uiState.selectedMarketCategory == category,
                            onClick = { onSelectCategory(category) },
                            label = { Text(category.label, style = MaterialTheme.typography.labelMedium) },
                        )
                    }
                    OutlinedButton(
                        onClick = onOpenGitHubInstallDialog,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Icon(
                            imageVector = AgyIcons.Link,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(stringResource(com.agymobile.R.string.github_link_install), style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }

        if (!uiState.marketError.isNullOrBlank()) {
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = semantic.warningContainer,
                    border = BorderStroke(1.dp, semantic.warningText.copy(alpha = 0.35f)),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(com.agymobile.R.string.market_unavailable),
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = semantic.warningText,
                        )
                        Text(
                            text = uiState.marketError,
                            style = MaterialTheme.typography.bodySmall,
                            color = semantic.warningText,
                        )
                        OutlinedButton(onClick = onOpenGitHubInstallDialog) {
                            Text(stringResource(com.agymobile.R.string.use_github_manual_install))
                        }
                    }
                }
            }
        }

        if (uiState.isMarketLoading) {
            items(3) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(112.dp),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(14.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(
                            text = stringResource(com.agymobile.R.string.syncing_market),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        } else if (filtered.isEmpty()) {
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(com.agymobile.R.string.no_matching_plugins),
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        )
                        Text(
                            text = stringResource(com.agymobile.R.string.no_matching_plugins_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedButton(onClick = onOpenGitHubInstallDialog) {
                            Text(stringResource(com.agymobile.R.string.github_link_install))
                        }
                    }
                }
            }
        } else {
            items(
                items = filtered,
                key = { it.id },
            ) { item ->
                val sidecarPanelId = item.sidecarPanelIds.firstOrNull()
                    ?: sidecarPanelIdByPluginId[item.id]
                MarketPluginCard(
                    item = item,
                    sidecarPanelId = sidecarPanelId,
                    onInstallOrUpdate = { onInstallMarketPlugin(item) },
                    onSetEnabled = { onSetMarketPluginEnabled(item.id, it) },
                    onUninstall = { onUninstallMarketPlugin(item.id) },
                    onOpenSidecarPanel = { panelId -> onOpenSidecarPanel(panelId) },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MarketPluginCard(
    item: MarketPluginItem,
    sidecarPanelId: String?,
    onInstallOrUpdate: () -> Unit,
    onSetEnabled: (Boolean) -> Unit,
    onUninstall: () -> Unit,
    onOpenSidecarPanel: (String) -> Unit,
) {
    val semantic = AgyTheme.semanticColors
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
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = item.name,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${item.author} · v${item.version}",
                        style = AgyMonoCaptionStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                if (item.isInstalled) {
                    Switch(
                        checked = item.enabled,
                        onCheckedChange = onSetEnabled,
                    )
                } else {
                    Button(
                        onClick = onInstallOrUpdate,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                        Text(stringResource(com.agymobile.R.string.install), style = MaterialTheme.typography.labelMedium)
                    }
                }
            }

            if (item.description.isNotBlank()) {
                Text(
                    text = item.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val (sourceLabelRes, sourceContainer, sourceContent) = when (item.source) {
                    PluginCatalogSource.OFFICIAL -> Triple(
                        com.agymobile.R.string.m3_plugin_source_official,
                        MaterialTheme.colorScheme.primaryContainer,
                        MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    PluginCatalogSource.PARTNERS -> Triple(
                        com.agymobile.R.string.m3_plugin_source_partners,
                        MaterialTheme.colorScheme.secondaryContainer,
                        MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    PluginCatalogSource.COMMUNITY -> Triple(
                        com.agymobile.R.string.m3_plugin_source_community,
                        MaterialTheme.colorScheme.surfaceContainerHigh,
                        MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                SectionStatusPill(
                    text = stringResource(sourceLabelRes),
                    containerColor = sourceContainer,
                    contentColor = sourceContent,
                )
                if (item.hasSidecar || !sidecarPanelId.isNullOrBlank()) {
                    SectionStatusPill(
                        text = stringResource(com.agymobile.R.string.m3_plugin_sidecar_badge),
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                }
                item.capabilities.forEach { cap ->
                    SectionStatusPill(
                        text = cap.label,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (!sidecarPanelId.isNullOrBlank()) {
                OutlinedButton(
                    onClick = { onOpenSidecarPanel(sidecarPanelId) },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Icon(
                        imageVector = AgyIcons.OpenInBrowser,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(com.agymobile.R.string.m3_plugin_open_sidecar),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }

            if (item.isInstalled) {
                HorizontalDivider(color = semantic.subtleDivider)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SectionStatusPill(
                        text = if (item.enabled) stringResource(com.agymobile.R.string.enabled_version, item.installedVersion.orEmpty()) else stringResource(com.agymobile.R.string.disabled),
                        containerColor = if (item.enabled) {
                            semantic.cacheHitGoodContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHighest
                        },
                        contentColor = if (item.enabled) {
                            semantic.cacheHitGoodText
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (item.hasUpdate) {
                            OutlinedButton(
                                onClick = onInstallOrUpdate,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Text(stringResource(com.agymobile.R.string.update_to_version, item.version), style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        TextButton(onClick = onUninstall) {
                            Text(stringResource(com.agymobile.R.string.uninstall), color = semantic.dangerText)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GitHubInstallDialog(
    urlInput: String,
    onUrlChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(com.agymobile.R.string.github_install_title), style = MaterialTheme.typography.titleMedium) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(com.agymobile.R.string.github_install_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = urlInput,
                    onValueChange = onUrlChange,
                    placeholder = { Text("https://github.com/owner/repo") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                enabled = urlInput.isNotBlank(),
            ) {
                Text(stringResource(com.agymobile.R.string.install))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(com.agymobile.R.string.cancel))
            }
        },
    )
}

@Composable
private fun InstalledPluginsTab(
    uiState: AgyUiState,
    onInstallSpecChange: (String) -> Unit,
    onInstall: () -> Unit,
    onSetEnabled: (pluginId: String, enabled: Boolean) -> Unit,
    onUninstall: (pluginId: String) -> Unit,
    onRefresh: () -> Unit,
    onOpenSidecarPanel: (panelId: String) -> Unit,
) {
    val sidecarPanelIdByPluginId = remember(uiState.sidecarPanels, uiState.officialPluginSummaries) {
        buildMap<String, String> {
            uiState.officialPluginSummaries.forEach { summary ->
                summary.sidecarPanels.firstOrNull()?.let { panel ->
                    put(summary.pluginId, panel.id)
                }
            }
            uiState.sidecarPanels.forEach { panel ->
                put(panel.pluginId, panel.id)
            }
        }
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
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
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(com.agymobile.R.string.manual_spec_install),
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            )
                            Text(
                                text = stringResource(com.agymobile.R.string.manual_spec_install_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        OutlinedButton(onClick = onRefresh) {
                            Icon(
                                imageVector = AgyIcons.Refresh,
                                contentDescription = stringResource(com.agymobile.R.string.refresh_plugins),
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(stringResource(com.agymobile.R.string.refresh))
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = uiState.pluginInstallSpecInput,
                            onValueChange = onInstallSpecChange,
                            placeholder = { Text("plugin@marketplace") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        Button(
                            onClick = onInstall,
                            enabled = uiState.pluginInstallSpecInput.isNotBlank(),
                        ) {
                            Text(stringResource(com.agymobile.R.string.install))
                        }
                    }
                }
            }
        }

        item {
            Text(
                text = stringResource(com.agymobile.R.string.installed_plugins_count, uiState.installedPlugins.size),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        items(
            items = uiState.installedPlugins,
            key = { it.id },
        ) { plugin ->
            PluginCard(
                plugin = plugin,
                sidecarPanelId = sidecarPanelIdByPluginId[plugin.id],
                onSetEnabled = { onSetEnabled(plugin.id, it) },
                onUninstall = { onUninstall(plugin.id) },
                onOpenSidecarPanel = { panelId -> onOpenSidecarPanel(panelId) },
            )
        }
    }
}

@Composable
private fun PluginCard(
    plugin: PluginEntry,
    sidecarPanelId: String?,
    onSetEnabled: (Boolean) -> Unit,
    onUninstall: () -> Unit,
    onOpenSidecarPanel: (String) -> Unit,
) {
    val semantic = AgyTheme.semanticColors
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
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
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
                            text = plugin.displayName,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        )
                    }
                    Text(
                        text = plugin.spec + (plugin.version?.let { " · v$it" } ?: ""),
                        style = AgyMonoCaptionStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = plugin.enabled,
                    onCheckedChange = onSetEnabled,
                )
            }

            if (plugin.description.isNotBlank()) {
                Text(
                    text = plugin.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SectionStatusPill(
                    text = if (plugin.enabled) stringResource(com.agymobile.R.string.enabled) else stringResource(com.agymobile.R.string.disabled),
                    containerColor = if (plugin.enabled) {
                        semantic.cacheHitGoodContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHighest
                    },
                    contentColor = if (plugin.enabled) {
                        semantic.cacheHitGoodText
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!sidecarPanelId.isNullOrBlank()) {
                        OutlinedButton(
                            onClick = { onOpenSidecarPanel(sidecarPanelId) },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Text(
                                text = stringResource(com.agymobile.R.string.m3_plugin_open_sidecar),
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                    TextButton(onClick = onUninstall) {
                        Text(stringResource(com.agymobile.R.string.uninstall), color = semantic.dangerText)
                    }
                }
            }
        }
    }
}

@Composable
private fun McpCloudTab(
    uiState: AgyUiState,
    onToggleSshMcp: (Boolean) -> Unit,
    onToggleDeviceMcp: (Boolean) -> Unit,
    onClearSessionRules: () -> Unit,
) {
    val semantic = AgyTheme.semanticColors
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = AgyIcons.Cloud,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = stringResource(com.agymobile.R.string.phase2_cloud_security),
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        )
                        Text(
                            text = stringResource(com.agymobile.R.string.phase2_cloud_security_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        // Phase 2 Card 1: SSH Cloud Linux (Replaces local proot)
        item {
            ExtensionCard(
                title = stringResource(com.agymobile.R.string.ssh_cloud_linux_title),
                subtitle = "server: android-ssh-mcp · Kotlin/SSHJ + Android Keystore",
                status = uiState.sshMcpStatus,
                optInEnabled = uiState.sshOptInEnabled,
                onToggle = onToggleSshMcp,
                description = stringResource(com.agymobile.R.string.ssh_cloud_linux_desc),
            ) {
                Text(
                    text = stringResource(com.agymobile.R.string.configured_remote_hosts, uiState.sshProfiles.size),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (uiState.sshProfiles.isEmpty()) {
                    Text(
                        text = stringResource(com.agymobile.R.string.no_remote_hosts),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    uiState.sshProfiles.forEach { profile ->
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = semantic.codeSurface,
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(8.dp),
                            ) {
                                Text(
                                    text = "${profile.label} (${profile.username}@${profile.host}:${profile.port})",
                                    style = AgyMonoCaptionStyle.copy(fontWeight = FontWeight.SemiBold),
                                    color = semantic.codeText,
                                )
                                Text(
                                    text = stringResource(com.agymobile.R.string.whitelist_dirs, profile.allowedRemoteDirectories.joinToString(", ")),
                                    style = AgyMonoCaptionStyle,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                if (uiState.sshTools.isNotEmpty()) {
                    HorizontalDivider(color = semantic.subtleDivider)
                    uiState.sshTools.forEach { tool ->
                        Text(
                            text = stringResource(com.agymobile.R.string.tool_gate, tool.name, AgyFormatters.operationTypeLabel(tool.requiredPermission)),
                            style = AgyMonoCaptionStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        // Phase 2 Card 2: Android Accessibility & Shizuku Device MCP
        item {
            val caps = uiState.deviceCapabilities
            ExtensionCard(
                title = stringResource(com.agymobile.R.string.device_mcp_title),
                subtitle = "server: android-device-mcp · Accessibility + Shizuku Bridge",
                status = uiState.deviceMcpStatus,
                optInEnabled = uiState.deviceOptInEnabled,
                onToggle = onToggleDeviceMcp,
                description = stringResource(com.agymobile.R.string.device_mcp_desc),
            ) {
                CapabilityStatusRow(stringResource(com.agymobile.R.string.accessibility_service), caps.accessibilityServiceEnabled)
                CapabilityStatusRow(stringResource(com.agymobile.R.string.shizuku_service), caps.shizukuAvailable)
                CapabilityStatusRow(stringResource(com.agymobile.R.string.shizuku_permission), caps.shizukuPermissionGranted)

                if (uiState.deviceTools.isNotEmpty()) {
                    HorizontalDivider(color = semantic.subtleDivider)
                    uiState.deviceTools.forEach { tool ->
                        Text(
                            text = stringResource(com.agymobile.R.string.tool_gate, tool.name, AgyFormatters.operationTypeLabel(tool.requiredPermission)),
                            style = AgyMonoCaptionStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        // Permission Gate Rules & Audit Trail
        item {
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
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(com.agymobile.R.string.session_permission_policy, uiState.sessionPermissionRules.size),
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        )
                        if (uiState.sessionPermissionRules.isNotEmpty()) {
                            TextButton(onClick = onClearSessionRules) {
                                Text(stringResource(com.agymobile.R.string.clear_session_rules))
                            }
                        }
                    }

                    if (uiState.sessionPermissionRules.isEmpty()) {
                        Text(
                            text = stringResource(com.agymobile.R.string.no_session_rules_cache),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        uiState.sessionPermissionRules.forEach { rule ->
                            Text(
                                text = "${if (rule.allow) "ALLOW" else "DENY"} · ${rule.operationType.name} -> ${rule.targetPattern}",
                                style = AgyMonoCaptionStyle,
                                color = if (rule.allow) semantic.cacheHitGoodText else semantic.dangerText,
                            )
                        }
                    }
                }
            }
        }

        if (uiState.permissionAuditTrail.isNotEmpty()) {
            item {
                Text(
                    text = stringResource(com.agymobile.R.string.permission_audit_records, uiState.permissionAuditTrail.size),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            items(
                items = uiState.permissionAuditTrail.asReversed().take(15),
                key = { "${it.request.requestId}-${it.decision.decidedAtEpochMs}" },
            ) { record ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = AgyFormatters.operationTypeLabel(record.request.operationType),
                                style = MaterialTheme.typography.labelMedium,
                            )
                            SectionStatusPill(
                                text = if (record.decision.approved) {
                                    stringResource(com.agymobile.R.string.approved_scope, record.decision.scope.name)
                                } else {
                                    stringResource(com.agymobile.R.string.denied_scope, record.decision.scope.name)
                                },
                                containerColor = if (record.decision.approved) {
                                    semantic.cacheHitGoodContainer
                                } else {
                                    semantic.dangerContainer
                                },
                                contentColor = if (record.decision.approved) {
                                    semantic.cacheHitGoodText
                                } else {
                                    semantic.dangerText
                                },
                            )
                        }
                        Text(
                            text = record.request.targetResource,
                            style = AgyMonoCaptionStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ExtensionCard(
    title: String,
    subtitle: String,
    status: McpServerStatus,
    optInEnabled: Boolean,
    onToggle: (Boolean) -> Unit,
    description: String,
    details: @Composable () -> Unit,
) {
    val semantic = AgyTheme.semanticColors
    val (statusContainer, statusText) = when (status) {
        McpServerStatus.RUNNING -> semantic.cacheHitGoodContainer to semantic.cacheHitGoodText
        McpServerStatus.ERROR -> semantic.dangerContainer to semantic.dangerText
        McpServerStatus.READY_STUB, McpServerStatus.DISABLED ->
            MaterialTheme.colorScheme.surfaceContainerHighest to MaterialTheme.colorScheme.onSurfaceVariant
    }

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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    )
                    Text(
                        text = subtitle,
                        style = AgyMonoCaptionStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = optInEnabled,
                    onCheckedChange = onToggle,
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SectionStatusPill(
                    text = stringResource(com.agymobile.R.string.phase2_reserved),
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                )
                SectionStatusPill(
                    text = if (optInEnabled && status == McpServerStatus.RUNNING) {
                        stringResource(com.agymobile.R.string.enabled)
                    } else {
                        stringResource(com.agymobile.R.string.safe_default_off)
                    },
                    containerColor = if (optInEnabled && status == McpServerStatus.RUNNING) {
                        semantic.cacheHitGoodContainer
                    } else {
                        semantic.warningContainer
                    },
                    contentColor = if (optInEnabled && status == McpServerStatus.RUNNING) {
                        semantic.cacheHitGoodText
                    } else {
                        semantic.warningText
                    },
                )
                SectionStatusPill(
                    text = AgyFormatters.mcpStatusLabel(status),
                    containerColor = statusContainer,
                    contentColor = statusText,
                )
            }

            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            HorizontalDivider(color = semantic.subtleDivider)
            details()
        }
    }
}

@Composable
private fun CapabilityStatusRow(
    label: String,
    available: Boolean,
) {
    val semantic = AgyTheme.semanticColors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label, style = MaterialTheme.typography.bodySmall)
        SectionStatusPill(
            text = if (available) stringResource(com.agymobile.R.string.ready) else stringResource(com.agymobile.R.string.not_enabled),
            containerColor = if (available) semantic.cacheHitGoodContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
            contentColor = if (available) semantic.cacheHitGoodText else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
