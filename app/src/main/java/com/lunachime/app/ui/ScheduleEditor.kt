package com.lunachime.app.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lunachime.core.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ScheduleEditor(
    schedule: Schedule, onChange: (Schedule) -> Unit,
    deleteAfterUse: Boolean, onDeleteAfterUseChange: (Boolean) -> Unit,
    interval: String, onIntervalChange: (String) -> Unit,
    every: String, onEveryChange: (String) -> Unit,
    countdown: String, onCountdownChange: (String) -> Unit,
    restartCountdown: Boolean, onRestartChange: (Boolean) -> Unit,
    use24Hour: Boolean,
    cronEditor: @Composable (recurrence: @Composable () -> Unit, limits: @Composable () -> Unit) -> Unit,
) {
    val locale = LocalConfiguration.current.locales[0]
    val recurrence: @Composable () -> Unit = {
        EditorSectionLabel("Recurrence")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ScheduleType.entries.forEach { type ->
                FilterChip(
                    selected = schedule.type == type,
                    onClick = {
                        onChange(schedule.copy(
                            type = type,
                            countdownAt = if (type == ScheduleType.COUNTDOWN) schedule.countdownAt ?: Instant.now().plusSeconds(900) else schedule.countdownAt,
                            cronExpression = if (type == ScheduleType.CRON && schedule.type != ScheduleType.CRON) {
                                schedule.cronExpression.ifBlank { defaultCronExpression(schedule.time) }
                            } else schedule.cronExpression,
                        ))
                    },
                    label = { Text(scheduleTypeLabel(type)) },
                )
            }
        }
    }
    val limits: @Composable () -> Unit = {
        if (schedule.type !in setOf(ScheduleType.ONCE, ScheduleType.COUNTDOWN)) {
            EditorSectionLabel("Date range")
            OptionalDateField("Start date", schedule.startDate) { onChange(schedule.copy(startDate = it)) }
            OptionalDateField("End date", schedule.endDate) { onChange(schedule.copy(endDate = it)) }
        }
        if (schedule.type != ScheduleType.COUNTDOWN) {
            EditorSectionLabel("Time zone")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Follow device time zone", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                Switch(schedule.zoneId.isEmpty(), { onChange(schedule.copy(zoneId = if (it) "" else ZoneId.systemDefault().id)) })
            }
            if (schedule.zoneId.isNotEmpty()) OutlinedTextField(schedule.zoneId, { onChange(schedule.copy(zoneId = it)) }, Modifier.fillMaxWidth(), label = { Text("Time zone ID") }, placeholder = { Text("America/New_York") }, singleLine = true, isError = runCatching { ZoneId.of(schedule.zoneId) }.isFailure)
        }
    }
    if (schedule.type == ScheduleType.CRON) {
        cronEditor(recurrence, limits)
        return
    }
    val intervalFields: @Composable () -> Unit = {
        if (schedule.type == ScheduleType.INTERVAL) {
            OutlinedTextField(interval, onIntervalChange, Modifier.fillMaxWidth(), label = { Text("Repeat every") }, suffix = { Text("min") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), isError = interval.toIntOrNull() !in 1..1440)
            EditorTimeField("Last alarm at or before", schedule.endTime, use24Hour) { onChange(schedule.copy(endTime = it)) }
            if (schedule.endTime < schedule.time) Text("Window ends the following day", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
    }
    EditorPanes(
        first = { wide ->
            recurrence()
            if (schedule.type != ScheduleType.COUNTDOWN) {
                EditorTimeField(if (schedule.type == ScheduleType.INTERVAL) "First alarm" else "Time", schedule.time, use24Hour) { onChange(schedule.copy(time = it)) }
            }
            if (wide) intervalFields()
        },
        second = { wide ->
            if (schedule.type == ScheduleType.COUNTDOWN) {
                schedule.countdownAt?.let { target -> Text("Target: ${formatDateTime(target.atZone(runCatching { schedule.zone() }.getOrDefault(ZoneId.systemDefault())), use24Hour)}", style = MaterialTheme.typography.bodyMedium) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Start countdown when saved", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                    Switch(restartCountdown, onRestartChange)
                }
                if (restartCountdown) OutlinedTextField(countdown, onCountdownChange, Modifier.fillMaxWidth(), label = { Text("Countdown duration") }, suffix = { Text("min") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), isError = countdown.toLongOrNull() !in 1L..525600L)
            }
            when (schedule.type) {
                ScheduleType.ONCE -> {
                    EditorDateField("Date", schedule.oneTimeDate) { onChange(schedule.copy(oneTimeDate = it)) }
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .toggleable(deleteAfterUse, role = Role.Switch, onValueChange = onDeleteAfterUseChange),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Delete after use", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                        Switch(deleteAfterUse, onCheckedChange = null)
                    }
                }
                ScheduleType.WEEKLY, ScheduleType.INTERVAL -> {
                    EditorSectionLabel("Days of the week")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        DayOfWeek.entries.forEach { day ->
                            FilterChip(day in schedule.days, onClick = { onChange(schedule.copy(days = if (day in schedule.days) schedule.days - day else schedule.days + day)) }, label = { Text(day.getDisplayName(TextStyle.SHORT, locale)) })
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { onChange(schedule.copy(days = DayOfWeek.entries.take(5).toSet())) }) { Text("Weekdays") }
                        TextButton(onClick = { onChange(schedule.copy(days = setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY))) }) { Text("Weekend") }
                        TextButton(onClick = { onChange(schedule.copy(days = DayOfWeek.entries.toSet())) }) {
                            Text(if (schedule.type == ScheduleType.WEEKLY) "All days" else "Every day")
                        }
                    }
                    if (schedule.days.isEmpty()) Text("Select at least one day", color = MaterialTheme.colorScheme.error)
                }
                ScheduleType.DATES -> {
                    EditorSectionLabel("Dates")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        schedule.dates.sorted().forEach { date ->
                            InputChip(selected = true, onClick = { onChange(schedule.copy(dates = schedule.dates - date)) }, label = { Text(date.format(DateTimeFormatter.ofPattern("MMM d, yyyy"))) }, trailingIcon = { Icon(Icons.Outlined.Close, "Remove $date", Modifier.size(16.dp)) })
                        }
                    }
                    EditorDateField("Add date", LocalDate.now(), buttonLabel = "Choose a date") { onChange(schedule.copy(dates = schedule.dates + it)) }
                    if (schedule.dates.isEmpty()) Text("Add at least one date", color = MaterialTheme.colorScheme.error)
                }
                else -> Unit
            }
            if (!wide) intervalFields()
            if (schedule.type in setOf(ScheduleType.DAILY, ScheduleType.INTERVAL)) {
                OutlinedTextField(every, onEveryChange, Modifier.fillMaxWidth(), label = { Text("Repeat every") }, suffix = { Text("days") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), isError = every.toIntOrNull() !in 1..3650)
                if ((every.toIntOrNull() ?: 1) > 1) EditorDateField("Counting from", schedule.anchorDate) { onChange(schedule.copy(anchorDate = it)) }
            }
            if (schedule.type == ScheduleType.WEEKLY) WeeklyRepeatEditor(schedule, onChange)
            limits()
        },
    )
}

@Composable
private fun WeeklyRepeatEditor(schedule: Schedule, onChange: (Schedule) -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    var editing by rememberSaveable { mutableStateOf(false) }
    Surface(
        onClick = { editing = true },
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Repeat", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                Text(
                    if (schedule.everyNWeeks == 1) "Every week" else "Every ${schedule.everyNWeeks} weeks",
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Icon(Icons.Outlined.ExpandMore, null, Modifier.size(18.dp))
            }
            if (schedule.everyNWeeks > 1) Text(
                editorWeekRange(schedule.weeklyAnchorStart(), locale),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
    if (editing) {
        WeeklyRepeatDialog(schedule, onDismiss = { editing = false }) { updated ->
            onChange(updated)
            editing = false
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WeeklyRepeatDialog(schedule: Schedule, onDismiss: () -> Unit, onApply: (Schedule) -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    var weeksInput by rememberSaveable { mutableStateOf(schedule.everyNWeeks.toString()) }
    var custom by rememberSaveable { mutableStateOf(schedule.everyNWeeks > 2) }
    var anchor by rememberSaveable { mutableStateOf(schedule.anchorDate.toString()) }
    val weeks = weeksInput.toIntOrNull()?.takeIf { it in 1..MAX_WEEK_INTERVAL }
    val draft = schedule.copy(anchorDate = LocalDate.parse(anchor))
    FormDialog(
        onDismissRequest = onDismiss,
        title = "Repeat",
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((count, label) in listOf(1 to "Every week", 2 to "Every 2 weeks")) {
                        FilterChip(
                            selected = !custom && weeks == count,
                            onClick = { custom = false; weeksInput = count.toString() },
                            label = { Text(label) },
                        )
                    }
                    FilterChip(selected = custom, onClick = { custom = true }, label = { Text("Custom") })
                }
                if (custom) OutlinedTextField(
                    value = weeksInput,
                    onValueChange = { weeksInput = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Repeat every") },
                    suffix = { Text("weeks") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    isError = weeks == null,
                    supportingText = if (weeks == null) ({ Text("1–$MAX_WEEK_INTERVAL weeks") }) else null,
                )
                if (weeks != null && weeks > 1) {
                    val weekStart = draft.weeklyAnchorStart()
                    val label = "First active week"
                    val dates = editorWeekRange(weekStart, locale)
                    EditorDateField(
                        label,
                        weekStart,
                        buttonLabel = dates,
                        pickerTitle = "Choose a date in the first active week",
                        modifier = Modifier.semantics { contentDescription = label; stateDescription = dates },
                    ) { anchor = it.toString() }
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        confirmButton = {
            TextButton(onClick = { weeks?.let { onApply(draft.copy(everyNWeeks = it)) } }, enabled = weeks != null) {
                Text("Apply")
            }
        },
    )
}

private fun editorWeekRange(start: LocalDate, locale: java.util.Locale): String {
    val end = start.plusDays(minOf(6L, LocalDate.MAX.toEpochDay() - start.toEpochDay()))
    val withYear = DateTimeFormatter.ofPattern("EEE, MMM d, yyyy", locale)
    val startFormat = if (start.year != end.year) withYear else DateTimeFormatter.ofPattern("EEE, MMM d", locale)
    return "${start.format(startFormat)} – ${end.format(withYear)}"
}

private fun scheduleTypeLabel(type: ScheduleType) = when (type) {
    ScheduleType.ONCE -> "Once"
    ScheduleType.DAILY -> "Daily"
    ScheduleType.WEEKLY -> "Weekly"
    ScheduleType.DATES -> "Specific dates"
    ScheduleType.INTERVAL -> "Interval window"
    ScheduleType.COUNTDOWN -> "Countdown"
    ScheduleType.CRON -> "Cron"
}

@Composable
private fun EditorTimeField(label: String, value: LocalTime, use24Hour: Boolean, onChange: (LocalTime) -> Unit) {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        EditorSectionLabel(label)
        OutlinedButton(onClick = { TimePickerDialog(context, { _, hour, minute -> onChange(LocalTime.of(hour, minute)) }, value.hour, value.minute, use24Hour).show() }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), contentPadding = PaddingValues(18.dp)) {
            Icon(Icons.Outlined.Schedule, null)
            Spacer(Modifier.width(12.dp))
            Text(formatTime(value, use24Hour), fontSize = 32.sp, fontWeight = FontWeight.Light)
        }
    }
}

@Composable
private fun EditorDateField(
    label: String,
    value: LocalDate,
    modifier: Modifier = Modifier,
    buttonLabel: String? = null,
    pickerTitle: String? = null,
    onChange: (LocalDate) -> Unit,
) {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        EditorSectionLabel(label)
        OutlinedButton(
            onClick = {
                DatePickerDialog(
                    context, { _, year, month, day -> onChange(LocalDate.of(year, month + 1, day)) },
                    value.year, value.monthValue - 1, value.dayOfMonth,
                ).apply { if (pickerTitle != null) setTitle(pickerTitle) }.show()
            },
            modifier = modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
        ) {
            Icon(Icons.Outlined.CalendarToday, null, Modifier.size(18.dp))
            Spacer(Modifier.width(10.dp))
            Text(buttonLabel ?: value.format(DateTimeFormatter.ofPattern("EEE, MMM d, yyyy")))
        }
    }
}

@Composable
private fun OptionalDateField(label: String, value: LocalDate?, onChange: (LocalDate?) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Switch(value != null, { onChange(if (it) LocalDate.now() else null) })
        }
        if (value != null) EditorDateField("", value, onChange = { onChange(it) })
    }
}
