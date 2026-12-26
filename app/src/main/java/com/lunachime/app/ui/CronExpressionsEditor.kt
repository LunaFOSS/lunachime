package com.lunachime.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lunachime.core.CronField
import com.lunachime.core.MAX_CRON_EXPRESSIONS
import com.lunachime.core.MAX_CRON_EXPRESSION_LENGTH
import com.lunachime.core.MAX_CRON_SCHEDULE_LENGTH
import com.lunachime.core.Recurrence
import com.lunachime.core.Schedule
import com.lunachime.core.ScheduleType
import java.time.LocalTime

internal val CronVisualRowsSaver = listSaver<List<List<String>>, String>(
    save = { rows -> rows.flatten() },
    restore = { fields -> fields.chunked(CronField.entries.size) },
)

internal fun defaultCronExpression(time: LocalTime) = "${time.minute} ${time.hour} * * *"

private val CronFieldWhitespace = Regex("[ \\t]+")

internal fun cronExpressionError(text: String): String? =
    Recurrence.validate(Schedule(type = ScheduleType.CRON, cronExpression = text)).firstOrNull()

internal fun visualCronFieldError(rows: List<List<String>>): String? {
    // Validate each field before joining the expression. A pasted newline must not become another rule.
    for ((index, row) in rows.withIndex()) {
        for (field in CronField.entries) {
            val value = row.getOrNull(field.ordinal).orEmpty()
            try {
                require(value.length <= MAX_CRON_EXPRESSION_LENGTH) { "${field.label} exceeds $MAX_CRON_EXPRESSION_LENGTH characters" }
                field.parseValues(value)
            } catch (error: IllegalArgumentException) {
                return "Cron expression ${index + 1} · ${error.message ?: "Invalid ${field.label}"}"
            }
        }
    }
    return null
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CronExpressionsEditor(
    schedule: Schedule,
    manual: Boolean,
    visualRows: List<List<String>>,
    visualFieldsError: String?,
    onVisualChange: (List<List<String>>) -> Unit,
    onManualChange: (String) -> Unit,
    onModeChange: (Boolean) -> Unit,
    recurrence: @Composable () -> Unit,
    details: @Composable () -> Unit,
) {
    val defaultRow = remember(schedule.time) { defaultCronExpression(schedule.time).split(' ') }
    val cronError = remember(schedule.cronExpression, visualFieldsError) {
        visualFieldsError ?: cronExpressionError(schedule.cronExpression)
    }
    val expressions = remember(manual, visualRows, schedule.cronExpression, defaultRow) {
        if (manual) emptyList() else visualRows.ifEmpty {
            schedule.cronExpression.lineSequence()
                .filter { it.isNotBlank() }
                .map { it.trim().split(CronFieldWhitespace) }
                .toList()
                .ifEmpty { listOf(defaultRow) }
        }
    }
    var selectedRule by rememberSaveable { mutableIntStateOf(-1) }
    var selectedField by rememberSaveable { mutableStateOf<CronField?>(null) }
    var exact by rememberSaveable(selectedRule, selectedField) { mutableStateOf(false) }
    var openingValue by rememberSaveable { mutableStateOf("") }
    var showAddedRule by remember { mutableStateOf(false) }
    val pickerViewport = remember { BringIntoViewRequester() }
    val addedRuleViewport = remember { BringIntoViewRequester() }
    val selectedRuleViewport = remember { BringIntoViewRequester() }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    fun closePicker() {
        focus.clearFocus()
        keyboard?.hide()
        selectedRule = -1
        selectedField = null
        openingValue = ""
    }

    fun updateField(rowIndex: Int, field: CronField, value: String) {
        val row = expressions[rowIndex]
        if (row.getOrNull(field.ordinal) == value) return
        val updatedRow = defaultRow.mapIndexed { index, default ->
            if (index == field.ordinal) value else row.getOrElse(index) { default }
        }
        onVisualChange(expressions.mapIndexed { index, existing -> if (index == rowIndex) updatedRow else existing })
    }

    BackHandler(enabled = selectedField != null, onBack = ::closePicker)
    LaunchedEffect(expressions.size) {
        if (showAddedRule) {
            withFrameNanos { }
            addedRuleViewport.bringIntoView()
            showAddedRule = false
        }
    }

    val picker: @Composable () -> Unit = {
        val index = selectedRule
        val field = selectedField
        if (field != null && index in expressions.indices) {
            key(index, field) {
                CronFieldPicker(
                    field = field,
                    value = expressions[index].getOrNull(field.ordinal).orEmpty(),
                    exact = exact,
                    onExactChange = { exact = it },
                    modifier = Modifier.bringIntoViewRequester(pickerViewport),
                    onValueChange = { updateField(index, field, it) },
                    onCancel = {
                        updateField(index, field, openingValue)
                        closePicker()
                    },
                    onClose = ::closePicker,
                )
            }
        }
    }

    val expressionsForm: @Composable (Boolean) -> Unit = { wide ->
        LaunchedEffect(selectedRule, selectedField, wide) {
            if (selectedField != null) {
                withFrameNanos { }
                if (wide) selectedRuleViewport.bringIntoView()
                // A tall picker can exceed a short pane. Start at its heading in that layout.
                pickerViewport.bringIntoView(if (wide) Rect(0f, 0f, 1f, 1f) else null)
            }
        }
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = !manual,
                    enabled = !manual || cronError == null,
                    onClick = {
                        if (manual && cronError == null) {
                            focus.clearFocus()
                            keyboard?.hide()
                            onModeChange(false)
                        }
                    },
                    label = { Text("Visual") },
                )
                FilterChip(
                    selected = manual,
                    enabled = manual || cronError == null,
                    onClick = {
                        if (!manual && cronError == null) {
                            closePicker()
                            showAddedRule = false
                            onModeChange(true)
                        }
                    },
                    label = { Text("Manual") },
                )
            }
            if (manual) {
                OutlinedTextField(
                    value = schedule.cronExpression,
                    onValueChange = { onManualChange(it.take(MAX_CRON_SCHEDULE_LENGTH + 1)) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Cron expressions") },
                    supportingText = { Text(cronError ?: "One expression per line") },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii),
                    minLines = 3,
                    maxLines = 8,
                    isError = cronError != null,
                )
                return@Column
            }
            if (cronError != null) Text(cronError, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            expressions.forEachIndexed { index, fields ->
                OutlinedCard(
                    modifier = Modifier.fillMaxWidth().then(
                        if (index == expressions.lastIndex) Modifier.bringIntoViewRequester(addedRuleViewport) else Modifier,
                    ).then(
                        if (wide && index == selectedRule) Modifier.bringIntoViewRequester(selectedRuleViewport) else Modifier,
                    ),
                    colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                ) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Expression ${index + 1}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                            if (expressions.size > 1) {
                                IconButton(onClick = {
                                    closePicker()
                                    onVisualChange(expressions.filterIndexed { position, _ -> position != index })
                                }) { Icon(Icons.Outlined.DeleteOutline, "Remove expression ${index + 1}") }
                            }
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            maxItemsInEachRow = 3,
                        ) {
                            for (field in CronField.entries) {
                                val selected = selectedRule == index && selectedField == field
                                val token = fields.getOrNull(field.ordinal)
                                val value = when (token) {
                                    "*" -> "Any"
                                    null, "" -> "Unset"
                                    else -> token
                                }
                                Surface(
                                    onClick = {
                                        if (selected) closePicker() else {
                                            closePicker()
                                            openingValue = token.orEmpty()
                                            selectedRule = index
                                            selectedField = field
                                        }
                                    },
                                    modifier = Modifier.widthIn(min = 76.dp, max = 180.dp).heightIn(min = 48.dp).semantics {
                                        contentDescription = "Expression ${index + 1}, ${field.label}"
                                        stateDescription = value
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                                ) {
                                    Column(Modifier.clearAndSetSemantics { }.padding(horizontal = 12.dp, vertical = 8.dp)) {
                                        Text(field.label, style = MaterialTheme.typography.labelSmall)
                                        Text(value, style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                        if (!wide && selectedRule == index) picker()
                    }
                }
            }
            TextButton(
                onClick = {
                    closePicker()
                    showAddedRule = true
                    onVisualChange(expressions + listOf(defaultRow))
                },
                enabled = expressions.size < MAX_CRON_EXPRESSIONS,
            ) {
                Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Add expression")
            }
        }
    }
    EditorPanes(
        first = { wide ->
            recurrence()
            expressionsForm(wide)
        },
        second = { wide ->
            if (wide) picker()
            details()
        },
    )
}
