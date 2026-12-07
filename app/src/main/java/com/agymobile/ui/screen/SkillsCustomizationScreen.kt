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
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.agymobile.R
import com.agymobile.ui.components.AgyIcons
import com.agymobile.ui.components.SectionStatusPill
import com.agymobile.ui.theme.AgyMonoBodyStyle
import com.agymobile.ui.theme.AgyMonoCaptionStyle
import com.agymobile.ui.theme.AgyTheme
import java.util.Locale

/**
 * Lightweight UI view model for a customization asset (Skill / Rule / Workflow), designed for
 * direct mapping from `M3DesktopParityContracts` during total assembly.
 */
data class CustomizationAssetUiItem(
    val id: String,
    val name: String,
    val kind: String,
    val scope: String,
    val description: String,
    val filePath: String,
    val content: String,
    val enabled: Boolean,
    val updatedAtText: String,
)

/**
 * Lightweight UI view model for an official recommended customization template.
 */
data class CustomizationTemplateUiItem(
    val id: String,
    val name: String,
    val kind: String,
    val description: String,
)

/**
 * Payload emitted when creating or updating a customization asset from the editor sheet.
 */
data class CustomizationAssetDraft(
    val id: String? = null,
    val name: String,
    val kind: String,
    val scope: String,
    val description: String,
    val content: String,
    val enabled: Boolean = true,
)

const val CUSTOMIZATION_KIND_SKILL = "SKILL"
const val CUSTOMIZATION_KIND_RULE = "RULE"
const val CUSTOMIZATION_KIND_WORKFLOW = "WORKFLOW"

const val CUSTOMIZATION_SCOPE_ALL = "ALL"
const val CUSTOMIZATION_SCOPE_GLOBAL = "GLOBAL"
const val CUSTOMIZATION_SCOPE_WORKSPACE = "WORKSPACE"

const val MAX_CUSTOMIZATION_ASSET_NAME_LENGTH = 64

private val RESERVED_FS_NAMES = setOf(
    ".",
    "..",
    "con",
    "prn",
    "aux",
    "nul",
    "com1",
    "com2",
    "com3",
    "com4",
    "com5",
    "com6",
    "com7",
    "com8",
    "com9",
    "lpt1",
    "lpt2",
    "lpt3",
    "lpt4",
    "lpt5",
    "lpt6",
    "lpt7",
    "lpt8",
    "lpt9",
)

enum class CustomizationKindTab(
    val canonicalKind: String,
    val tabLabelResId: Int,
    val shortLabelResId: Int,
) {
    SKILL(CUSTOMIZATION_KIND_SKILL, R.string.m3_skills_tab_skills, R.string.m3_skills_kind_skill),
    RULE(CUSTOMIZATION_KIND_RULE, R.string.m3_skills_tab_rules, R.string.m3_skills_kind_rule),
    WORKFLOW(CUSTOMIZATION_KIND_WORKFLOW, R.string.m3_skills_tab_workflows, R.string.m3_skills_kind_workflow),
}

enum class CustomizationScopeFilter(
    val canonicalScope: String,
    val labelResId: Int,
) {
    ALL(CUSTOMIZATION_SCOPE_ALL, R.string.m3_skills_scope_all),
    GLOBAL(CUSTOMIZATION_SCOPE_GLOBAL, R.string.m3_skills_scope_global),
    WORKSPACE(CUSTOMIZATION_SCOPE_WORKSPACE, R.string.m3_skills_scope_workspace),
}

enum class CustomizationNameValidationError {
    EMPTY,
    TOO_LONG,
    PATH_TRAVERSAL,
    RESERVED_NAME,
    INVALID_CHARACTERS,
}

data class CustomizationNameValidationResult(
    val isValid: Boolean,
    val error: CustomizationNameValidationError? = null,
    val normalizedName: String = "",
)

/**
 * Normalizes raw asset kind tokens (e.g. `"skills"`, `"SKILL"`, `"Rule"`, `"workflows"`) into
 * canonical `"SKILL"`, `"RULE"`, or `"WORKFLOW"` strings.
 */
fun normalizeCustomizationKind(raw: String): String {
    val upper = raw.trim().uppercase(Locale.US)
    return when {
        upper == "SKILL" || upper == "SKILLS" -> CUSTOMIZATION_KIND_SKILL
        upper == "RULE" || upper == "RULES" -> CUSTOMIZATION_KIND_RULE
        upper == "WORKFLOW" || upper == "WORKFLOWS" -> CUSTOMIZATION_KIND_WORKFLOW
        else -> upper
    }
}

/**
 * Normalizes raw scope tokens (e.g. `"global"`, `"user"`, `"workspace"`, `"project"`, `"all"`)
 * into canonical `"GLOBAL"`, `"WORKSPACE"`, or `"ALL"` strings.
 */
fun normalizeCustomizationScope(raw: String): String {
    val upper = raw.trim().uppercase(Locale.US)
    return when {
        upper == "GLOBAL" || upper == "USER" -> CUSTOMIZATION_SCOPE_GLOBAL
        upper == "WORKSPACE" || upper == "PROJECT" || upper == "LOCAL" -> CUSTOMIZATION_SCOPE_WORKSPACE
        upper == "ALL" -> CUSTOMIZATION_SCOPE_ALL
        else -> upper
    }
}

/**
 * Validates that a customization asset name is filesystem-safe (no path traversal, no reserved
 * device names, ASCII `[A-Za-z0-9][A-Za-z0-9_-]*`, max 64 chars). Pure JVM character checks
 * with zero Android or regex dependencies.
 */
fun validateCustomizationAssetName(raw: String): CustomizationNameValidationResult {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) {
        return CustomizationNameValidationResult(
            isValid = false,
            error = CustomizationNameValidationError.EMPTY,
        )
    }

    if (trimmed.contains("..") ||
        trimmed.contains('/') ||
        trimmed.contains('\\') ||
        trimmed.contains('\u0000')
    ) {
        return CustomizationNameValidationResult(
            isValid = false,
            error = CustomizationNameValidationError.PATH_TRAVERSAL,
        )
    }

    if (trimmed.lowercase(Locale.US) in RESERVED_FS_NAMES) {
        return CustomizationNameValidationResult(
            isValid = false,
            error = CustomizationNameValidationError.RESERVED_NAME,
        )
    }

    if (trimmed.length > MAX_CUSTOMIZATION_ASSET_NAME_LENGTH) {
        return CustomizationNameValidationResult(
            isValid = false,
            error = CustomizationNameValidationError.TOO_LONG,
        )
    }

    val first = trimmed[0]
    val startsWithAsciiAlnum = (first in 'a'..'z') || (first in 'A'..'Z') || (first in '0'..'9')
    val allSafeChars = trimmed.all { ch ->
        (ch in 'a'..'z') || (ch in 'A'..'Z') || (ch in '0'..'9') || ch == '-' || ch == '_'
    }
    if (!startsWithAsciiAlnum || !allSafeChars) {
        return CustomizationNameValidationResult(
            isValid = false,
            error = CustomizationNameValidationError.INVALID_CHARACTERS,
        )
    }

    return CustomizationNameValidationResult(
        isValid = true,
        error = null,
        normalizedName = trimmed,
    )
}

/**
 * Filters customization assets by category (`kind`), scope (`ALL` / `GLOBAL` / `WORKSPACE`),
 * and optional case-insensitive search query. Pure JVM helper covered by unit tests.
 */
fun filterCustomizationAssets(
    assets: List<CustomizationAssetUiItem>,
    kind: String? = null,
    scope: String? = CUSTOMIZATION_SCOPE_ALL,
    query: String = "",
): List<CustomizationAssetUiItem> {
    val targetKind = kind?.trim()?.takeIf { it.isNotEmpty() && !it.equals("ALL", ignoreCase = true) }
        ?.let(::normalizeCustomizationKind)
    val targetScope = scope?.trim()?.takeIf { it.isNotEmpty() }
        ?.let(::normalizeCustomizationScope)
        ?: CUSTOMIZATION_SCOPE_ALL
    val q = query.trim().lowercase(Locale.US)

    return assets.filter { item ->
        val matchesKind = targetKind == null || normalizeCustomizationKind(item.kind) == targetKind
        val matchesScope = targetScope == CUSTOMIZATION_SCOPE_ALL ||
            normalizeCustomizationScope(item.scope) == targetScope
        val matchesQuery = q.isEmpty() ||
            item.name.lowercase(Locale.US).contains(q) ||
            item.description.lowercase(Locale.US).contains(q) ||
            item.filePath.lowercase(Locale.US).contains(q) ||
            item.content.lowercase(Locale.US).contains(q)
        matchesKind && matchesScope && matchesQuery
    }
}

/**
 * Filters official recommended templates by category (`kind`). When [kind] is null or `"ALL"`,
 * all templates are returned.
 */
fun filterCustomizationTemplates(
    templates: List<CustomizationTemplateUiItem>,
    kind: String? = null,
): List<CustomizationTemplateUiItem> {
    val targetKind = kind?.trim()?.takeIf { it.isNotEmpty() && !it.equals("ALL", ignoreCase = true) }
        ?.let(::normalizeCustomizationKind)
        ?: return templates
    return templates.filter { normalizeCustomizationKind(it.kind) == targetKind }
}

/**
 * Skills, Rules & Workflows customization center aligned with `docs/DESIGN.md`
 * (Precision Zinc/Slate + Mineral Teal, zero pure `#000000`, 100% localized).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SkillsCustomizationScreen(
    assets: List<CustomizationAssetUiItem>,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    templates: List<CustomizationTemplateUiItem> = emptyList(),
    hasActiveWorkspace: Boolean = true,
    onCreateAsset: (CustomizationAssetDraft) -> Unit = {},
    onUpdateAsset: (CustomizationAssetDraft) -> Unit = {},
    onToggleAssetEnabled: (assetId: String, enabled: Boolean) -> Unit = { _, _ -> },
    onDeleteAsset: (assetId: String) -> Unit = {},
    onInstallTemplate: (templateId: String, scope: String) -> Unit = { _, _ -> },
) {
    val semantic = AgyTheme.semanticColors
    var selectedTabIndex by remember { mutableIntStateOf(0) }
    var selectedScope by remember { mutableStateOf(CustomizationScopeFilter.ALL) }
    var showEditorSheet by remember { mutableStateOf(false) }
    var editingAsset by remember { mutableStateOf<CustomizationAssetUiItem?>(null) }
    var pendingDeleteAsset by remember { mutableStateOf<CustomizationAssetUiItem?>(null) }

    val selectedKindTab = CustomizationKindTab.entries[selectedTabIndex]

    val countByKind = remember(assets) {
        CustomizationKindTab.entries.associateWith { tab ->
            assets.count { normalizeCustomizationKind(it.kind) == tab.canonicalKind }
        }
    }

    val filteredAssets = remember(assets, selectedKindTab, selectedScope) {
        filterCustomizationAssets(
            assets = assets,
            kind = selectedKindTab.canonicalKind,
            scope = selectedScope.canonicalScope,
        )
    }

    val visibleTemplates = remember(templates, selectedKindTab) {
        val kindMatched = filterCustomizationTemplates(templates, selectedKindTab.canonicalKind)
        if (kindMatched.isNotEmpty()) kindMatched else templates
    }

    Column(modifier = modifier.fillMaxSize()) {
        // 1. Top Header Bar: Back + Title + "+ New"
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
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
                            contentDescription = stringResource(R.string.m3_skills_back),
                            modifier = Modifier.size(20.dp),
                        )
                    }

                    Text(
                        text = stringResource(R.string.m3_skills_title),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )

                    Button(
                        onClick = {
                            editingAsset = null
                            showEditorSheet = true
                        },
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier.defaultMinSize(minHeight = 44.dp),
                    ) {
                        Icon(
                            imageVector = AgyIcons.Plus,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = stringResource(R.string.m3_skills_new_asset),
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                        )
                    }
                }

                // 2. Category Segmented Tabs: Skills | Rules | Workflows
                TabRow(
                    selectedTabIndex = selectedTabIndex,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    CustomizationKindTab.entries.forEachIndexed { index, tab ->
                        val count = countByKind[tab] ?: 0
                        val baseLabel = stringResource(tab.tabLabelResId)
                        Tab(
                            selected = selectedTabIndex == index,
                            onClick = { selectedTabIndex = index },
                            text = {
                                Text(
                                    text = if (count > 0) {
                                        stringResource(R.string.m3_skills_tab_with_count, baseLabel, count)
                                    } else {
                                        baseLabel
                                    },
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = if (selectedTabIndex == index) {
                                            FontWeight.SemiBold
                                        } else {
                                            FontWeight.Medium
                                        },
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                        )
                    }
                }

                // 3. Scope Filter Chips: All / Global / Current Workspace
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CustomizationScopeFilter.entries.forEach { scopeOption ->
                        FilterChip(
                            selected = selectedScope == scopeOption,
                            onClick = { selectedScope = scopeOption },
                            label = {
                                Text(
                                    text = stringResource(scopeOption.labelResId),
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                )
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 44.dp),
                        )
                    }
                }

                HorizontalDivider(color = semantic.subtleDivider)
            }
        }

        // 4. Main Scrollable Body: Recommended Templates Strip + Assets LazyColumn
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (visibleTemplates.isNotEmpty()) {
                item(key = "__m3_official_templates_section__") {
                    OfficialTemplatesStrip(
                        templates = visibleTemplates,
                        hasActiveWorkspace = hasActiveWorkspace,
                        onInstallTemplate = onInstallTemplate,
                    )
                }
            }

            item(key = "__m3_assets_section_header__") {
                Text(
                    text = stringResource(R.string.m3_skills_assets_section_title, filteredAssets.size),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }

            if (filteredAssets.isEmpty()) {
                item(key = "__m3_assets_empty_state__") {
                    SkillsEmptyStateCard(
                        onCreateClick = {
                            editingAsset = null
                            showEditorSheet = true
                        },
                    )
                }
            } else {
                items(
                    items = filteredAssets,
                    key = { it.id },
                ) { asset ->
                    CustomizationAssetCard(
                        asset = asset,
                        onToggleEnabled = { enabled -> onToggleAssetEnabled(asset.id, enabled) },
                        onEdit = {
                            editingAsset = asset
                            showEditorSheet = true
                        },
                        onRequestDelete = { pendingDeleteAsset = asset },
                    )
                }
            }
        }
    }

    // Create / Edit ModalBottomSheet
    if (showEditorSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = {
                showEditorSheet = false
                editingAsset = null
            },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            CustomizationAssetEditorSheetContent(
                initialAsset = editingAsset,
                defaultKind = selectedKindTab.canonicalKind,
                defaultScope = if (selectedScope == CustomizationScopeFilter.WORKSPACE && hasActiveWorkspace) {
                    CUSTOMIZATION_SCOPE_WORKSPACE
                } else {
                    CUSTOMIZATION_SCOPE_GLOBAL
                },
                hasActiveWorkspace = hasActiveWorkspace,
                onCancel = {
                    showEditorSheet = false
                    editingAsset = null
                },
                onSave = { draft ->
                    if (draft.id == null) {
                        onCreateAsset(draft)
                    } else {
                        onUpdateAsset(draft)
                    }
                    showEditorSheet = false
                    editingAsset = null
                },
            )
        }
    }

    // Delete Confirmation Dialog (never one-tap destructive delete)
    pendingDeleteAsset?.let { targetAsset ->
        AlertDialog(
            onDismissRequest = { pendingDeleteAsset = null },
            title = {
                Text(
                    text = stringResource(R.string.m3_skills_delete_title),
                    style = MaterialTheme.typography.titleMedium,
                )
            },
            text = {
                Text(
                    text = stringResource(
                        R.string.m3_skills_delete_message,
                        targetAsset.name,
                        resolveKindLabel(targetAsset.kind),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteAsset(targetAsset.id)
                        pendingDeleteAsset = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = semantic.dangerContainer,
                        contentColor = semantic.dangerText,
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.defaultMinSize(minHeight = 44.dp),
                ) {
                    Text(stringResource(R.string.m3_skills_action_delete))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingDeleteAsset = null },
                    modifier = Modifier.defaultMinSize(minHeight = 44.dp),
                ) {
                    Text(stringResource(R.string.m3_skills_cancel))
                }
            },
        )
    }
}

@Composable
private fun OfficialTemplatesStrip(
    templates: List<CustomizationTemplateUiItem>,
    hasActiveWorkspace: Boolean,
    onInstallTemplate: (templateId: String, scope: String) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = stringResource(R.string.m3_skills_templates_title),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            )
            Text(
                text = stringResource(R.string.m3_skills_templates_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(
                items = templates,
                key = { it.id },
            ) { template ->
                OfficialTemplateCard(
                    template = template,
                    hasActiveWorkspace = hasActiveWorkspace,
                    onInstallGlobal = {
                        onInstallTemplate(template.id, CUSTOMIZATION_SCOPE_GLOBAL)
                    },
                    onInstallWorkspace = {
                        onInstallTemplate(template.id, CUSTOMIZATION_SCOPE_WORKSPACE)
                    },
                )
            }
        }
    }
}

@Composable
private fun OfficialTemplateCard(
    template: CustomizationTemplateUiItem,
    hasActiveWorkspace: Boolean,
    onInstallGlobal: () -> Unit,
    onInstallWorkspace: () -> Unit,
) {
    Surface(
        modifier = Modifier.width(264.dp),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = SkillsScreenIcons.TemplateSpark,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = template.name,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                SectionStatusPill(
                    text = resolveKindLabel(template.kind),
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }

            Text(
                text = template.description.ifBlank { stringResource(R.string.m3_skills_no_description) },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                minLines = 2,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onInstallGlobal,
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 44.dp),
                ) {
                    Text(
                        text = stringResource(R.string.m3_skills_install_global),
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Button(
                    onClick = onInstallWorkspace,
                    enabled = hasActiveWorkspace,
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 44.dp),
                ) {
                    Text(
                        text = stringResource(R.string.m3_skills_install_workspace),
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CustomizationAssetCard(
    asset: CustomizationAssetUiItem,
    onToggleEnabled: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onRequestDelete: () -> Unit,
) {
    val semantic = AgyTheme.semanticColors
    val isWorkspaceScope = normalizeCustomizationScope(asset.scope) == CUSTOMIZATION_SCOPE_WORKSPACE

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
            // Header: Name + scope/status capsules + Switch
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = asset.name,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        SectionStatusPill(
                            text = if (isWorkspaceScope) {
                                stringResource(R.string.m3_skills_scope_workspace)
                            } else {
                                stringResource(R.string.m3_skills_scope_global)
                            },
                            containerColor = if (isWorkspaceScope) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.secondaryContainer
                            },
                            contentColor = if (isWorkspaceScope) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            },
                        )

                        SectionStatusPill(
                            text = if (asset.enabled) {
                                stringResource(R.string.m3_skills_status_enabled)
                            } else {
                                stringResource(R.string.m3_skills_status_disabled)
                            },
                            containerColor = if (asset.enabled) {
                                semantic.cacheHitGoodContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHighest
                            },
                            contentColor = if (asset.enabled) {
                                semantic.cacheHitGoodText
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }

                val toggleCd = stringResource(R.string.m3_skills_toggle_cd)
                Switch(
                    checked = asset.enabled,
                    onCheckedChange = onToggleEnabled,
                    modifier = Modifier.semantics { contentDescription = toggleCd },
                )
            }

            // Monospace file path + updated timestamp
            if (asset.filePath.isNotBlank() || asset.updatedAtText.isNotBlank()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (asset.filePath.isNotBlank()) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(6.dp),
                            color = semantic.codeSurface,
                            border = BorderStroke(1.dp, semantic.codeBorder),
                        ) {
                            Text(
                                text = asset.filePath,
                                style = AgyMonoCaptionStyle,
                                color = semantic.codeText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                    }
                    if (asset.updatedAtText.isNotBlank()) {
                        Text(
                            text = stringResource(R.string.m3_skills_updated_at, asset.updatedAtText),
                            style = AgyMonoCaptionStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            // Summary / Markdown preview
            val previewText = asset.description.trim().ifEmpty {
                asset.content.trim().lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()
            }.ifEmpty {
                stringResource(R.string.m3_skills_no_description)
            }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, semantic.subtleDivider),
            ) {
                Text(
                    text = previewText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                )
            }

            // Action Buttons: Edit / Delete (minimum 44dp touch targets)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = onEdit,
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 44.dp),
                ) {
                    Icon(
                        imageVector = AgyIcons.Edit,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.m3_skills_action_edit),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }

                OutlinedButton(
                    onClick = onRequestDelete,
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    border = BorderStroke(1.dp, semantic.dangerText.copy(alpha = 0.45f)),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = semantic.dangerText,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 44.dp),
                ) {
                    Icon(
                        imageVector = AgyIcons.Trash,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.m3_skills_action_delete),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}

@Composable
private fun SkillsEmptyStateCard(
    onCreateClick: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.padding(10.dp),
                ) {
                    Icon(
                        imageVector = AgyIcons.FileCode,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }

            Text(
                text = stringResource(R.string.m3_skills_empty_title),
                style = MaterialTheme.typography.titleMedium,
            )

            Text(
                text = stringResource(R.string.m3_skills_empty_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Button(
                onClick = onCreateClick,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 44.dp),
            ) {
                Icon(
                    imageVector = AgyIcons.Plus,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.m3_skills_empty_cta))
            }
        }
    }
}

@Composable
private fun CustomizationAssetEditorSheetContent(
    initialAsset: CustomizationAssetUiItem?,
    defaultKind: String,
    defaultScope: String,
    hasActiveWorkspace: Boolean,
    onCancel: () -> Unit,
    onSave: (CustomizationAssetDraft) -> Unit,
) {
    val semantic = AgyTheme.semanticColors
    var name by remember(initialAsset?.id) { mutableStateOf(initialAsset?.name.orEmpty()) }
    var kind by remember(initialAsset?.id) {
        mutableStateOf(
            initialAsset?.kind?.let(::normalizeCustomizationKind) ?: normalizeCustomizationKind(defaultKind),
        )
    }
    var scope by remember(initialAsset?.id) {
        mutableStateOf(
            initialAsset?.scope?.let(::normalizeCustomizationScope) ?: normalizeCustomizationScope(defaultScope),
        )
    }
    var description by remember(initialAsset?.id) { mutableStateOf(initialAsset?.description.orEmpty()) }
    var content by remember(initialAsset?.id) { mutableStateOf(initialAsset?.content.orEmpty()) }
    var attemptedSubmit by remember(initialAsset?.id) { mutableStateOf(false) }

    val nameValidation = remember(name) { validateCustomizationAssetName(name) }
    val showNameError = !nameValidation.isValid && (attemptedSubmit || name.isNotEmpty())
    val isContentEmpty = content.trim().isEmpty()
    val showContentError = isContentEmpty && attemptedSubmit
    val canSave = nameValidation.isValid && !isContentEmpty

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = if (initialAsset == null) {
                stringResource(R.string.m3_skills_editor_create_title)
            } else {
                stringResource(R.string.m3_skills_editor_edit_title)
            },
            style = MaterialTheme.typography.titleMedium,
        )

        // Asset name field with real-time safe-name validation
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text(stringResource(R.string.m3_skills_field_name)) },
            placeholder = { Text(stringResource(R.string.m3_skills_field_name_hint)) },
            singleLine = true,
            isError = showNameError,
            textStyle = AgyMonoBodyStyle,
            supportingText = {
                if (showNameError) {
                    Text(
                        text = resolveNameErrorText(nameValidation.error),
                        color = semantic.dangerText,
                        style = MaterialTheme.typography.labelSmall,
                    )
                } else {
                    Text(
                        text = stringResource(R.string.m3_skills_field_name_helper),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            },
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth(),
        )

        // Category selector chips
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = stringResource(R.string.m3_skills_field_kind),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CustomizationKindTab.entries.forEach { tab ->
                    FilterChip(
                        selected = kind == tab.canonicalKind,
                        onClick = { kind = tab.canonicalKind },
                        label = { Text(stringResource(tab.shortLabelResId)) },
                        modifier = Modifier.defaultMinSize(minHeight = 44.dp),
                    )
                }
            }
        }

        // Scope selector chips
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = stringResource(R.string.m3_skills_field_scope),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = scope == CUSTOMIZATION_SCOPE_GLOBAL,
                    onClick = { scope = CUSTOMIZATION_SCOPE_GLOBAL },
                    label = { Text(stringResource(R.string.m3_skills_scope_global)) },
                    modifier = Modifier.defaultMinSize(minHeight = 44.dp),
                )
                FilterChip(
                    selected = scope == CUSTOMIZATION_SCOPE_WORKSPACE,
                    enabled = hasActiveWorkspace || scope == CUSTOMIZATION_SCOPE_WORKSPACE,
                    onClick = { scope = CUSTOMIZATION_SCOPE_WORKSPACE },
                    label = { Text(stringResource(R.string.m3_skills_scope_workspace)) },
                    modifier = Modifier.defaultMinSize(minHeight = 44.dp),
                )
            }
        }

        // Short description field
        OutlinedTextField(
            value = description,
            onValueChange = { description = it },
            label = { Text(stringResource(R.string.m3_skills_field_description)) },
            placeholder = { Text(stringResource(R.string.m3_skills_field_description_hint)) },
            maxLines = 3,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth(),
        )

        // Monospace Markdown content editor with non-empty validation
        OutlinedTextField(
            value = content,
            onValueChange = { content = it },
            label = { Text(stringResource(R.string.m3_skills_field_content)) },
            placeholder = {
                Text(
                    text = stringResource(R.string.m3_skills_field_content_hint),
                    style = AgyMonoBodyStyle,
                )
            },
            textStyle = AgyMonoBodyStyle,
            isError = showContentError,
            supportingText = if (showContentError) {
                {
                    Text(
                        text = stringResource(R.string.m3_skills_err_content_empty),
                        color = semantic.dangerText,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            } else {
                null
            },
            minLines = 6,
            maxLines = 12,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 160.dp),
        )

        Spacer(modifier = Modifier.height(4.dp))

        // Cancel / Save actions
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(
                onClick = onCancel,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 44.dp),
            ) {
                Text(stringResource(R.string.m3_skills_cancel))
            }

            Button(
                onClick = {
                    attemptedSubmit = true
                    if (canSave) {
                        onSave(
                            CustomizationAssetDraft(
                                id = initialAsset?.id,
                                name = nameValidation.normalizedName,
                                kind = kind,
                                scope = scope,
                                description = description.trim(),
                                content = content,
                                enabled = initialAsset?.enabled ?: true,
                            ),
                        )
                    }
                },
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 44.dp),
            ) {
                Text(stringResource(R.string.m3_skills_save))
            }
        }
    }
}

@Composable
private fun resolveKindLabel(kind: String): String = when (normalizeCustomizationKind(kind)) {
    CUSTOMIZATION_KIND_RULE -> stringResource(R.string.m3_skills_kind_rule)
    CUSTOMIZATION_KIND_WORKFLOW -> stringResource(R.string.m3_skills_kind_workflow)
    else -> stringResource(R.string.m3_skills_kind_skill)
}

@Composable
private fun resolveNameErrorText(error: CustomizationNameValidationError?): String = when (error) {
    CustomizationNameValidationError.EMPTY -> stringResource(R.string.m3_skills_err_name_empty)
    CustomizationNameValidationError.TOO_LONG -> stringResource(R.string.m3_skills_err_name_too_long)
    CustomizationNameValidationError.PATH_TRAVERSAL -> stringResource(R.string.m3_skills_err_name_traversal)
    CustomizationNameValidationError.RESERVED_NAME -> stringResource(R.string.m3_skills_err_name_reserved)
    CustomizationNameValidationError.INVALID_CHARACTERS,
    null,
    -> stringResource(R.string.m3_skills_err_name_invalid_chars)
}

private object SkillsScreenIcons {
    val TemplateSpark: ImageVector by lazy {
        ImageVector.Builder(
            name = "SkillsTemplateSpark",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 3.5f)
                lineTo(14.1f, 9.4f)
                lineTo(20f, 11.5f)
                lineTo(14.1f, 13.6f)
                lineTo(12f, 19.5f)
                lineTo(9.9f, 13.6f)
                lineTo(4f, 11.5f)
                lineTo(9.9f, 9.4f)
                close()
            }
        }.build()
    }
}
