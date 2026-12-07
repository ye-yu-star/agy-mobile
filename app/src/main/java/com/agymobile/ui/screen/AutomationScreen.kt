package com.agymobile.ui.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.agymobile.R
import com.agymobile.ui.components.AgyIcons
import com.agymobile.ui.components.SectionStatusPill
import com.agymobile.ui.theme.AgyMonoBodyStyle
import com.agymobile.ui.theme.AgyMonoCaptionStyle
import com.agymobile.ui.theme.AgyTheme
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Locale

/**
 * Lightweight UI view model for a scheduled automation task, ready to bind to
 * `DefaultAutomationEngine` during total assembly.
 */
data class AutomationTaskUiItem(
    val id: String,
    val name: String,
    val cronExpression: String,
    val prompt: String,
    val projectId: String,
    val projectName: String,
    val environment: String,
    val enabled: Boolean,
    val lastRunStatus: String,
    val lastRunTimeText: String,
    val lastRunSummary: String,
    val nextRunTimeText: String,
)

/**
 * Lightweight UI view model for a single task execution history entry.
 */
data class AutomationRunLogUiItem(
    val id: String,
    val taskId: String,
    val startedAtText: String,
    val durationText: String,
    val status: String,
    val outputSummary: String,
)

/**
 * Selectable project option in the automation task editor.
 */
data class AutomationProjectOption(
    val id: String,
    val name: String,
    val isCloudRemote: Boolean,
)

/**
 * Payload emitted when creating or updating a task from the editor sheet.
 */
data class AutomationTaskDraft(
    val id: String? = null,
    val name: String,
    val cronExpression: String,
    val prompt: String,
    val projectId: String,
    val environment: String,
    val enabled: Boolean = true,
)

const val AUTOMATION_ENV_LOCAL_SANDBOX = "LOCAL_SANDBOX"
const val AUTOMATION_ENV_CLOUD_REMOTE = "CLOUD_REMOTE_AGENT"

enum class AutomationCronPreset(val cronExpression: String) {
    EVERY_15_MINUTES("*/15 * * * *"),
    HOURLY("0 * * * *"),
    DAILY_0900("0 9 * * *"),
    WEEKDAYS_0900("0 9 * * 1-5"),
    CUSTOM(""),
}

enum class CronValidationError {
    EMPTY,
    INVALID_FIELD_COUNT,
    INVALID_MINUTE,
    INVALID_HOUR,
    INVALID_DAY_OF_MONTH,
    INVALID_MONTH,
    INVALID_DAY_OF_WEEK,
}

data class CronValidationResult(
    val isValid: Boolean,
    val error: CronValidationError? = null,
)

/**
 * Maps a raw Cron string (with normalized whitespace) to one of the 4 built-in presets,
 * or [AutomationCronPreset.CUSTOM] otherwise.
 */
fun matchCronPreset(cronExpression: String): AutomationCronPreset {
    val normalized = cronExpression
        .trim()
        .split(' ', '\t', '\n', '\r')
        .filter { it.isNotEmpty() }
        .joinToString(" ")
    return AutomationCronPreset.entries.firstOrNull { preset ->
        preset != AutomationCronPreset.CUSTOM && preset.cronExpression == normalized
    } ?: AutomationCronPreset.CUSTOM
}

/**
 * Validates a standard 5-field Cron expression (`minute hour day-of-month month day-of-week`)
 * using pure string parsing (zero Android dependencies, zero ICU4C regex issues).
 */
fun validateCronExpression(raw: String): CronValidationResult {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) {
        return CronValidationResult(isValid = false, error = CronValidationError.EMPTY)
    }

    val fields = trimmed.split(' ', '\t', '\n', '\r').filter { it.isNotEmpty() }
    if (fields.size != 5) {
        return CronValidationResult(isValid = false, error = CronValidationError.INVALID_FIELD_COUNT)
    }

    val specs = listOf(
        Triple(0..59, fields[0], CronValidationError.INVALID_MINUTE),
        Triple(0..23, fields[1], CronValidationError.INVALID_HOUR),
        Triple(1..31, fields[2], CronValidationError.INVALID_DAY_OF_MONTH),
        Triple(1..12, fields[3], CronValidationError.INVALID_MONTH),
        Triple(0..7, fields[4], CronValidationError.INVALID_DAY_OF_WEEK),
    )

    for ((range, token, errorKind) in specs) {
        if (!isValidCronField(token, range)) {
            return CronValidationResult(isValid = false, error = errorKind)
        }
    }

    return CronValidationResult(isValid = true, error = null)
}

private fun isValidCronField(field: String, allowedRange: IntRange): Boolean {
    if (field.isEmpty()) return false
    val parts = field.split(',')
    if (parts.any { it.isEmpty() }) return false
    return parts.all { segment -> isValidCronSegment(segment, allowedRange) }
}

private fun isValidCronSegment(segment: String, allowedRange: IntRange): Boolean {
    val slashParts = segment.split('/')
    if (slashParts.size > 2) return false

    val base = slashParts[0]
    if (base.isEmpty()) return false

    if (slashParts.size == 2) {
        val stepStr = slashParts[1]
        if (stepStr.isEmpty() || !stepStr.all { it.isDigit() }) return false
        val step = stepStr.toIntOrNull() ?: return false
        val maxSpan = allowedRange.last - allowedRange.first + 1
        if (step < 1 || step > maxSpan) return false
    }

    if (base == "*") return true

    val dashIdx = base.indexOf('-')
    if (dashIdx >= 0) {
        if (base.indexOf('-', dashIdx + 1) >= 0) return false
        val startStr = base.substring(0, dashIdx)
        val endStr = base.substring(dashIdx + 1)
        if (startStr.isEmpty() || endStr.isEmpty()) return false
        if (!startStr.all { it.isDigit() } || !endStr.all { it.isDigit() }) return false
        val start = startStr.toIntOrNull() ?: return false
        val end = endStr.toIntOrNull() ?: return false
        return start in allowedRange && end in allowedRange && start <= end
    }

    if (!base.all { it.isDigit() }) return false
    val value = base.toIntOrNull() ?: return false
    return value in allowedRange
}

private val prettySidecarJson = Json { prettyPrint = true }

/**
 * Generates a desktop-compatible `sidecar.json` (`builtin: schedule`) preview string when the
 * caller does not pass pre-serialized export JSON.
 */
internal fun buildFallbackSidecarJson(tasks: List<AutomationTaskUiItem>): String {
    val root = buildJsonObject {
        put("version", 1)
        put(
            "schedules",
            buildJsonArray {
                for (task in tasks) {
                    add(
                        buildJsonObject {
                            put("type", "builtin: schedule")
                            put("id", task.id)
                            put("name", task.name)
                            put("cron", task.cronExpression)
                            put("prompt", task.prompt)
                            put("projectId", task.projectId)
                            put("environment", task.environment)
                            put("enabled", task.enabled)
                        },
                    )
                }
            },
        )
    }
    return prettySidecarJson.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), root)
}

/**
 * Scheduled Automation Tasks management page aligned with `docs/DESIGN.md` (Precision Zinc/Slate
 * + Mineral Teal) and desktop `sidecar.json` (`builtin: schedule`) interoperability.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AutomationScreen(
    tasks: List<AutomationTaskUiItem>,
    runLogsByTaskId: Map<String, List<AutomationRunLogUiItem>> = emptyMap(),
    projectOptions: List<AutomationProjectOption> = emptyList(),
    exportedSidecarJson: String = "",
    onBack: () -> Unit,
    onCreateTask: (AutomationTaskDraft) -> Unit = {},
    onUpdateTask: (AutomationTaskDraft) -> Unit = {},
    onToggleTaskEnabled: (taskId: String, enabled: Boolean) -> Unit = { _, _ -> },
    onRunTaskNow: (taskId: String) -> Unit = {},
    onDeleteTask: (taskId: String) -> Unit = {},
    onImportSidecarJson: (String) -> Boolean = { true },
    onRefreshExportJson: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val semantic = AgyTheme.semanticColors
    val defaultLocalProjectLabel = stringResource(R.string.m2_automation_default_project_local)
    val defaultCloudProjectLabel = stringResource(R.string.m2_automation_default_project_cloud)

    val effectiveProjects = remember(projectOptions, defaultLocalProjectLabel, defaultCloudProjectLabel) {
        if (projectOptions.isNotEmpty()) {
            projectOptions
        } else {
            listOf(
                AutomationProjectOption(
                    id = "default",
                    name = defaultLocalProjectLabel,
                    isCloudRemote = false,
                ),
                AutomationProjectOption(
                    id = "cloud-remote-default",
                    name = defaultCloudProjectLabel,
                    isCloudRemote = true,
                ),
            )
        }
    }

    var showEditorSheet by remember { mutableStateOf(false) }
    var editingTask by remember { mutableStateOf<AutomationTaskUiItem?>(null) }
    var historyTask by remember { mutableStateOf<AutomationTaskUiItem?>(null) }
    var pendingDeleteTask by remember { mutableStateOf<AutomationTaskUiItem?>(null) }
    var showSidecarDialog by remember { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxSize()) {
        // Top Header Bar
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
                            contentDescription = stringResource(R.string.m2_automation_back),
                            modifier = Modifier.size(20.dp),
                        )
                    }

                    Text(
                        text = stringResource(R.string.m2_automation_title),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )

                    IconButton(
                        onClick = {
                            onRefreshExportJson()
                            showSidecarDialog = true
                        },
                        modifier = Modifier.size(44.dp),
                    ) {
                        Icon(
                            imageVector = AutomationIcons.SidecarSync,
                            contentDescription = stringResource(R.string.m2_automation_sidecar_io),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }

                    Button(
                        onClick = {
                            editingTask = null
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
                            text = stringResource(R.string.m2_automation_new_task),
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                        )
                    }
                }
                HorizontalDivider(color = semantic.subtleDivider)
            }
        }

        // Body: Empty state or task card list
        if (tasks.isEmpty()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(16.dp),
                contentAlignment = Alignment.TopCenter,
            ) {
                AutomationEmptyStateCard(
                    onCreateClick = {
                        editingTask = null
                        showEditorSheet = true
                    },
                    onImportSidecarClick = {
                        onRefreshExportJson()
                        showSidecarDialog = true
                    },
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(
                    items = tasks,
                    key = { it.id },
                ) { task ->
                    AutomationTaskCard(
                        task = task,
                        onToggleEnabled = { enabled -> onToggleTaskEnabled(task.id, enabled) },
                        onRunNow = { onRunTaskNow(task.id) },
                        onEdit = {
                            editingTask = task
                            showEditorSheet = true
                        },
                        onOpenHistory = { historyTask = task },
                        onRequestDelete = { pendingDeleteTask = task },
                    )
                }
            }
        }
    }

    // Create / Edit Task BottomSheet
    if (showEditorSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = {
                showEditorSheet = false
                editingTask = null
            },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            AutomationTaskEditorSheetContent(
                initialTask = editingTask,
                projectOptions = effectiveProjects,
                onCancel = {
                    showEditorSheet = false
                    editingTask = null
                },
                onSave = { draft ->
                    if (draft.id == null) {
                        onCreateTask(draft)
                    } else {
                        onUpdateTask(draft)
                    }
                    showEditorSheet = false
                    editingTask = null
                },
            )
        }
    }

    // Run History BottomSheet
    historyTask?.let { targetTask ->
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { historyTask = null },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            AutomationRunHistorySheetContent(
                task = targetTask,
                logs = runLogsByTaskId[targetTask.id].orEmpty(),
                onRunNow = { onRunTaskNow(targetTask.id) },
            )
        }
    }

    // Delete Confirmation Dialog (never one-tap destructive delete)
    pendingDeleteTask?.let { targetTask ->
        AlertDialog(
            onDismissRequest = { pendingDeleteTask = null },
            title = {
                Text(
                    text = stringResource(R.string.m2_automation_delete_title),
                    style = MaterialTheme.typography.titleMedium,
                )
            },
            text = {
                Text(
                    text = stringResource(R.string.m2_automation_delete_message, targetTask.name),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteTask(targetTask.id)
                        pendingDeleteTask = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = semantic.dangerContainer,
                        contentColor = semantic.dangerText,
                    ),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Text(stringResource(R.string.m2_automation_action_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteTask = null }) {
                    Text(stringResource(R.string.m2_automation_cancel))
                }
            },
        )
    }

    // sidecar.json Import / Export Dialog
    if (showSidecarDialog) {
        val exportText = remember(exportedSidecarJson, tasks) {
            exportedSidecarJson.ifBlank { buildFallbackSidecarJson(tasks) }
        }
        SidecarJsonSyncDialog(
            exportedJson = exportText,
            onImportJson = onImportSidecarJson,
            onDismiss = { showSidecarDialog = false },
        )
    }
}

@Composable
private fun AutomationEmptyStateCard(
    onCreateClick: () -> Unit,
    onImportSidecarClick: () -> Unit,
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
                        imageVector = AutomationIcons.Clock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }

            Text(
                text = stringResource(R.string.m2_automation_empty_title),
                style = MaterialTheme.typography.titleMedium,
            )

            Text(
                text = stringResource(R.string.m2_automation_empty_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = onCreateClick,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 44.dp),
                ) {
                    Icon(
                        imageVector = AgyIcons.Plus,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.m2_automation_new_task))
                }
                OutlinedButton(
                    onClick = onImportSidecarClick,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 44.dp),
                ) {
                    Text(
                        text = stringResource(R.string.m2_automation_import_sidecar_cta),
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
private fun AutomationTaskCard(
    task: AutomationTaskUiItem,
    onToggleEnabled: (Boolean) -> Unit,
    onRunNow: () -> Unit,
    onEdit: () -> Unit,
    onOpenHistory: () -> Unit,
    onRequestDelete: () -> Unit,
) {
    val semantic = AgyTheme.semanticColors
    val isCloudEnv = task.environment.equals(AUTOMATION_ENV_CLOUD_REMOTE, ignoreCase = true) ||
        task.environment.contains("CLOUD", ignoreCase = true)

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
            // Card header: Name + status capsules + Switch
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
                        text = task.name,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        SectionStatusPill(
                            text = if (task.enabled) {
                                stringResource(R.string.m2_automation_status_enabled)
                            } else {
                                stringResource(R.string.m2_automation_status_paused)
                            },
                            containerColor = if (task.enabled) {
                                semantic.cacheHitGoodContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHighest
                            },
                            contentColor = if (task.enabled) {
                                semantic.cacheHitGoodText
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                        val runBadge = resolveRunStatusBadge(task.lastRunStatus)
                        if (runBadge != null) {
                            SectionStatusPill(
                                text = runBadge.label,
                                containerColor = runBadge.containerColor,
                                contentColor = runBadge.contentColor,
                            )
                        }
                    }
                }

                val toggleCd = stringResource(R.string.m2_automation_toggle_cd)
                Switch(
                    checked = task.enabled,
                    onCheckedChange = onToggleEnabled,
                    modifier = Modifier.semantics { contentDescription = toggleCd },
                )
            }

            // Metadata row: Monospace Cron + next trigger + project + environment pill
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = semantic.codeSurface,
                    border = BorderStroke(1.dp, semantic.codeBorder),
                ) {
                    Text(
                        text = task.cronExpression,
                        style = AgyMonoCaptionStyle.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                    )
                }

                if (task.nextRunTimeText.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ) {
                        Text(
                            text = stringResource(R.string.m2_automation_next_run, task.nextRunTimeText),
                            style = AgyMonoCaptionStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                        )
                    }
                }

                if (task.projectName.isNotBlank()) {
                    SectionStatusPill(
                        text = task.projectName,
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }

                SectionStatusPill(
                    text = if (isCloudEnv) {
                        stringResource(R.string.m2_automation_env_cloud)
                    } else {
                        stringResource(R.string.m2_automation_env_local)
                    },
                    containerColor = if (isCloudEnv) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHighest
                    },
                    contentColor = if (isCloudEnv) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }

            // Prompt 2-line preview
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, semantic.subtleDivider),
            ) {
                Text(
                    text = task.prompt,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                )
            }

            if (task.lastRunTimeText.isNotBlank() || task.lastRunSummary.isNotBlank()) {
                val summaryLine = buildString {
                    if (task.lastRunTimeText.isNotBlank()) {
                        append(stringResource(R.string.m2_automation_last_run, task.lastRunTimeText))
                    }
                    if (task.lastRunSummary.isNotBlank()) {
                        if (isNotEmpty()) append(" · ")
                        append(task.lastRunSummary)
                    }
                }
                Text(
                    text = summaryLine,
                    style = AgyMonoCaptionStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            HorizontalDivider(color = semantic.subtleDivider)

            // Bottom Action Bar: Run Now | Edit | History | Delete
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TaskActionChip(
                    icon = AutomationIcons.Play,
                    label = stringResource(R.string.m2_automation_action_run_now),
                    contentColor = MaterialTheme.colorScheme.primary,
                    onClick = onRunNow,
                )
                TaskActionChip(
                    icon = AgyIcons.Edit,
                    label = stringResource(R.string.m2_automation_action_edit),
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    onClick = onEdit,
                )
                TaskActionChip(
                    icon = AutomationIcons.History,
                    label = stringResource(R.string.m2_automation_action_history),
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    onClick = onOpenHistory,
                )
                TaskActionChip(
                    icon = AgyIcons.Trash,
                    label = stringResource(R.string.m2_automation_action_delete),
                    contentColor = semantic.dangerText,
                    onClick = onRequestDelete,
                )
            }
        }
    }
}

@Composable
private fun TaskActionChip(
    icon: ImageVector,
    label: String,
    contentColor: Color,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier
            .defaultMinSize(minHeight = 40.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(15.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
            color = contentColor,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AutomationTaskEditorSheetContent(
    initialTask: AutomationTaskUiItem?,
    projectOptions: List<AutomationProjectOption>,
    onCancel: () -> Unit,
    onSave: (AutomationTaskDraft) -> Unit,
) {
    val semantic = AgyTheme.semanticColors
    var name by remember(initialTask) { mutableStateOf(initialTask?.name.orEmpty()) }
    var prompt by remember(initialTask) { mutableStateOf(initialTask?.prompt.orEmpty()) }
    var cronInput by remember(initialTask) {
        mutableStateOf(initialTask?.cronExpression ?: AutomationCronPreset.DAILY_0900.cronExpression)
    }
    var selectedPreset by remember(initialTask) {
        mutableStateOf(
            if (initialTask == null) {
                AutomationCronPreset.DAILY_0900
            } else {
                matchCronPreset(initialTask.cronExpression)
            },
        )
    }
    var selectedProjectId by remember(initialTask, projectOptions) {
        mutableStateOf(
            initialTask?.projectId?.takeIf { id -> projectOptions.any { it.id == id } }
                ?: projectOptions.firstOrNull()?.id
                ?: "default",
        )
    }
    var selectedEnvironment by remember(initialTask) {
        mutableStateOf(
            initialTask?.environment?.ifBlank { AUTOMATION_ENV_LOCAL_SANDBOX }
                ?: AUTOMATION_ENV_LOCAL_SANDBOX,
        )
    }

    val cronValidation = remember(cronInput) { validateCronExpression(cronInput) }
    val canSave = name.isNotBlank() && prompt.isNotBlank() && cronValidation.isValid

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = if (initialTask == null) {
                stringResource(R.string.m2_automation_editor_create_title)
            } else {
                stringResource(R.string.m2_automation_editor_edit_title)
            },
            style = MaterialTheme.typography.titleMedium,
        )

        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text(stringResource(R.string.m2_automation_field_name)) },
            placeholder = { Text(stringResource(R.string.m2_automation_field_name_hint)) },
            singleLine = true,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth(),
        )

        OutlinedTextField(
            value = prompt,
            onValueChange = { prompt = it },
            label = { Text(stringResource(R.string.m2_automation_field_prompt)) },
            placeholder = { Text(stringResource(R.string.m2_automation_field_prompt_hint)) },
            minLines = 3,
            maxLines = 6,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth(),
        )

        // Cron presets + custom expression input with real-time validation
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.m2_automation_field_schedule),
                style = MaterialTheme.typography.labelLarge,
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                AutomationCronPreset.entries.forEach { preset ->
                    FilterChip(
                        selected = selectedPreset == preset,
                        onClick = {
                            selectedPreset = preset
                            if (preset != AutomationCronPreset.CUSTOM) {
                                cronInput = preset.cronExpression
                            }
                        },
                        label = {
                            Text(
                                text = cronPresetLabel(preset),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        },
                    )
                }
            }

            OutlinedTextField(
                value = cronInput,
                onValueChange = { updated ->
                    cronInput = updated
                    selectedPreset = matchCronPreset(updated)
                },
                label = { Text(stringResource(R.string.m2_automation_field_cron_input)) },
                placeholder = { Text(stringResource(R.string.m2_automation_field_cron_hint), style = AgyMonoCaptionStyle) },
                singleLine = true,
                textStyle = AgyMonoBodyStyle,
                isError = !cronValidation.isValid,
                supportingText = {
                    Text(
                        text = cronValidationMessage(cronValidation),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (cronValidation.isValid) {
                            semantic.cacheHitGoodText
                        } else {
                            semantic.dangerText
                        },
                    )
                },
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth(),
            )
        }

        // Target project selector
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = stringResource(R.string.m2_automation_field_project),
                style = MaterialTheme.typography.labelLarge,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                projectOptions.forEach { option ->
                    FilterChip(
                        selected = selectedProjectId == option.id,
                        onClick = {
                            selectedProjectId = option.id
                            if (option.isCloudRemote) {
                                selectedEnvironment = AUTOMATION_ENV_CLOUD_REMOTE
                            }
                        },
                        label = {
                            Text(
                                text = option.name,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                    )
                }
            }
        }

        // Execution environment selector
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = stringResource(R.string.m2_automation_field_environment),
                style = MaterialTheme.typography.labelLarge,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = !selectedEnvironment.contains("CLOUD", ignoreCase = true),
                    onClick = { selectedEnvironment = AUTOMATION_ENV_LOCAL_SANDBOX },
                    label = { Text(stringResource(R.string.m2_automation_env_local)) },
                )
                FilterChip(
                    selected = selectedEnvironment.contains("CLOUD", ignoreCase = true),
                    onClick = { selectedEnvironment = AUTOMATION_ENV_CLOUD_REMOTE },
                    label = { Text(stringResource(R.string.m2_automation_env_cloud)) },
                )
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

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
                Text(stringResource(R.string.m2_automation_cancel))
            }
            Button(
                onClick = {
                    onSave(
                        AutomationTaskDraft(
                            id = initialTask?.id,
                            name = name.trim(),
                            cronExpression = cronInput.trim(),
                            prompt = prompt.trim(),
                            projectId = selectedProjectId,
                            environment = selectedEnvironment,
                            enabled = initialTask?.enabled ?: true,
                        ),
                    )
                },
                enabled = canSave,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 44.dp),
            ) {
                Text(stringResource(R.string.m2_automation_save))
            }
        }
    }
}

@Composable
private fun AutomationRunHistorySheetContent(
    task: AutomationTaskUiItem,
    logs: List<AutomationRunLogUiItem>,
    onRunNow: () -> Unit,
) {
    val semantic = AgyTheme.semanticColors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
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
                    text = stringResource(R.string.m2_automation_history_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = task.name,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            SectionStatusPill(
                text = stringResource(R.string.m2_automation_history_count, logs.size),
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (logs.isEmpty()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = stringResource(R.string.m2_automation_history_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        onClick = onRunNow,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.defaultMinSize(minHeight = 44.dp),
                    ) {
                        Text(stringResource(R.string.m2_automation_action_run_now))
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(
                    items = logs,
                    key = { it.id },
                ) { entry ->
                    val badge = resolveRunStatusBadge(entry.status)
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
                                Text(
                                    text = entry.startedAtText,
                                    style = AgyMonoCaptionStyle.copy(fontWeight = FontWeight.SemiBold),
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    if (entry.durationText.isNotBlank()) {
                                        Text(
                                            text = stringResource(R.string.m2_automation_history_duration, entry.durationText),
                                            style = AgyMonoCaptionStyle,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    if (badge != null) {
                                        SectionStatusPill(
                                            text = badge.label,
                                            containerColor = badge.containerColor,
                                            contentColor = badge.contentColor,
                                        )
                                    }
                                }
                            }
                            if (entry.outputSummary.isNotBlank()) {
                                HorizontalDivider(color = semantic.subtleDivider)
                                SelectionContainer {
                                    Text(
                                        text = entry.outputSummary,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SidecarJsonSyncDialog(
    exportedJson: String,
    onImportJson: (String) -> Boolean,
    onDismiss: () -> Unit,
) {
    val semantic = AgyTheme.semanticColors
    val clipboardManager = LocalClipboardManager.current
    var isImportTab by remember { mutableStateOf(false) }
    var importInput by remember { mutableStateOf("") }
    var copiedNotice by remember { mutableStateOf(false) }
    var importFeedbackSuccess by remember { mutableStateOf<Boolean?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.m2_automation_sidecar_title),
                style = MaterialTheme.typography.titleMedium,
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = !isImportTab,
                        onClick = {
                            isImportTab = false
                            importFeedbackSuccess = null
                        },
                        label = { Text(stringResource(R.string.m2_automation_sidecar_export_tab)) },
                    )
                    FilterChip(
                        selected = isImportTab,
                        onClick = {
                            isImportTab = true
                            copiedNotice = false
                        },
                        label = { Text(stringResource(R.string.m2_automation_sidecar_import_tab)) },
                    )
                }

                if (!isImportTab) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 140.dp, max = 260.dp),
                        shape = RoundedCornerShape(10.dp),
                        color = semantic.codeSurface,
                        border = BorderStroke(1.dp, semantic.codeBorder),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .padding(10.dp),
                        ) {
                            SelectionContainer {
                                Text(
                                    text = exportedJson,
                                    style = AgyMonoCaptionStyle,
                                    color = semantic.codeText,
                                )
                            }
                        }
                    }
                    if (copiedNotice) {
                        Text(
                            text = stringResource(R.string.m2_automation_sidecar_copied),
                            style = MaterialTheme.typography.labelSmall,
                            color = semantic.cacheHitGoodText,
                        )
                    }
                } else {
                    OutlinedTextField(
                        value = importInput,
                        onValueChange = {
                            importInput = it
                            importFeedbackSuccess = null
                        },
                        placeholder = {
                            Text(
                                text = stringResource(R.string.m2_automation_sidecar_import_hint),
                                style = AgyMonoCaptionStyle,
                            )
                        },
                        textStyle = AgyMonoCaptionStyle,
                        minLines = 5,
                        maxLines = 8,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    importFeedbackSuccess?.let { ok ->
                        Text(
                            text = if (ok) {
                                stringResource(R.string.m2_automation_sidecar_import_success)
                            } else {
                                stringResource(R.string.m2_automation_sidecar_import_failed)
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (ok) semantic.cacheHitGoodText else semantic.dangerText,
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (!isImportTab) {
                Button(
                    onClick = {
                        clipboardManager.setText(AnnotatedString(exportedJson))
                        copiedNotice = true
                    },
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Icon(
                        imageVector = AgyIcons.Copy,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.m2_automation_sidecar_copy))
                }
            } else {
                Button(
                    onClick = {
                        val trimmed = importInput.trim()
                        val ok = trimmed.isNotEmpty() && onImportJson(trimmed)
                        importFeedbackSuccess = ok
                        if (ok) {
                            importInput = ""
                        }
                    },
                    enabled = importInput.isNotBlank(),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Text(stringResource(R.string.m2_automation_sidecar_import_action))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.m2_automation_close))
            }
        },
    )
}

private data class RunStatusBadgeStyle(
    val label: String,
    val containerColor: Color,
    val contentColor: Color,
)

@Composable
private fun resolveRunStatusBadge(rawStatus: String): RunStatusBadgeStyle? {
    val normalized = rawStatus.trim().uppercase(Locale.US)
    if (normalized.isEmpty()) return null
    val semantic = AgyTheme.semanticColors
    return when {
        normalized == "RUNNING" || normalized == "IN_PROGRESS" -> RunStatusBadgeStyle(
            label = stringResource(R.string.m2_automation_status_running),
            containerColor = semantic.warningContainer,
            contentColor = semantic.warningText,
        )
        normalized == "SUCCESS" || normalized == "SUCCEEDED" || normalized == "OK" -> RunStatusBadgeStyle(
            label = stringResource(R.string.m2_automation_status_last_success),
            containerColor = semantic.cacheHitGoodContainer,
            contentColor = semantic.cacheHitGoodText,
        )
        normalized == "FAILED" || normalized == "ERROR" -> RunStatusBadgeStyle(
            label = stringResource(R.string.m2_automation_status_last_failed),
            containerColor = semantic.dangerContainer,
            contentColor = semantic.dangerText,
        )
        normalized == "IDLE" || normalized == "NEVER" -> RunStatusBadgeStyle(
            label = stringResource(R.string.m2_automation_status_idle),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        else -> RunStatusBadgeStyle(
            label = rawStatus.trim(),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun cronPresetLabel(preset: AutomationCronPreset): String = when (preset) {
    AutomationCronPreset.EVERY_15_MINUTES -> stringResource(R.string.m2_cron_preset_15m)
    AutomationCronPreset.HOURLY -> stringResource(R.string.m2_cron_preset_hourly)
    AutomationCronPreset.DAILY_0900 -> stringResource(R.string.m2_cron_preset_daily_0900)
    AutomationCronPreset.WEEKDAYS_0900 -> stringResource(R.string.m2_cron_preset_weekdays_0900)
    AutomationCronPreset.CUSTOM -> stringResource(R.string.m2_cron_preset_custom)
}

@Composable
private fun cronValidationMessage(result: CronValidationResult): String {
    if (result.isValid) return stringResource(R.string.m2_cron_valid)
    return when (result.error) {
        CronValidationError.EMPTY -> stringResource(R.string.m2_cron_err_empty)
        CronValidationError.INVALID_FIELD_COUNT -> stringResource(R.string.m2_cron_err_field_count)
        CronValidationError.INVALID_MINUTE -> stringResource(R.string.m2_cron_err_minute)
        CronValidationError.INVALID_HOUR -> stringResource(R.string.m2_cron_err_hour)
        CronValidationError.INVALID_DAY_OF_MONTH -> stringResource(R.string.m2_cron_err_dom)
        CronValidationError.INVALID_MONTH -> stringResource(R.string.m2_cron_err_month)
        CronValidationError.INVALID_DAY_OF_WEEK -> stringResource(R.string.m2_cron_err_dow)
        null -> stringResource(R.string.m2_cron_err_field_count)
    }
}

private object AutomationIcons {

    val Clock: ImageVector by lazy {
        automationStrokeIcon("AutomationClock") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 3.5f)
                curveTo(16.69f, 3.5f, 20.5f, 7.31f, 20.5f, 12f)
                curveTo(20.5f, 16.69f, 16.69f, 20.5f, 12f, 20.5f)
                curveTo(7.31f, 20.5f, 3.5f, 16.69f, 3.5f, 12f)
                curveTo(3.5f, 7.31f, 7.31f, 3.5f, 12f, 3.5f)
                close()
                moveTo(12f, 7.5f)
                verticalLineTo(12f)
                lineTo(15.2f, 13.8f)
            }
        }
    }

    val Play: ImageVector by lazy {
        automationStrokeIcon("AutomationPlay") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(7.5f, 5.5f)
                lineTo(18.5f, 12f)
                lineTo(7.5f, 18.5f)
                close()
            }
        }
    }

    val History: ImageVector by lazy {
        automationStrokeIcon("AutomationHistory") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4.5f, 12f)
                curveTo(4.5f, 7.86f, 7.86f, 4.5f, 12f, 4.5f)
                curveTo(16.14f, 4.5f, 19.5f, 7.86f, 19.5f, 12f)
                curveTo(19.5f, 16.14f, 16.14f, 19.5f, 12f, 19.5f)
                curveTo(9.4f, 19.5f, 7.1f, 18.18f, 5.75f, 16.15f)
                moveTo(4.5f, 6.5f)
                verticalLineTo(12f)
                horizontalLineTo(9.5f)
                moveTo(12f, 8.5f)
                verticalLineTo(12.2f)
                lineTo(14.5f, 13.8f)
            }
        }
    }

    val SidecarSync: ImageVector by lazy {
        automationStrokeIcon("AutomationSidecarSync") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(7f, 15.5f)
                verticalLineTo(5f)
                moveTo(4f, 8f)
                lineTo(7f, 5f)
                lineTo(10f, 8f)
                moveTo(17f, 8.5f)
                verticalLineTo(19f)
                moveTo(14f, 16f)
                lineTo(17f, 19f)
                lineTo(20f, 16f)
            }
        }
    }

    private inline fun automationStrokeIcon(
        name: String,
        block: ImageVector.Builder.() -> Unit,
    ): ImageVector = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply(block).build()
}
