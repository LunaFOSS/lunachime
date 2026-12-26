package com.lunachime.app.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.lunachime.app.data.crossesOccurrence
import com.lunachime.core.Alarm
import com.lunachime.core.AlarmSkip
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.ChronoUnit

@Composable
internal fun OccurrenceEditor(
    alarm: Alarm,
    skips: List<AlarmSkip>,
    current: Instant?,
    now: Instant,
    use24Hour: Boolean,
    onDismiss: () -> Unit,
    onSave: suspend (Instant, Boolean) -> Result<Unit>,
) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val zone = alarm.schedule.zone()
    val original = current?.atZone(zone)
    val adding = original == null
    val initial = original ?: now.atZone(zone).plusDays(1).truncatedTo(ChronoUnit.MINUTES)
    val dateFormat = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)
    val timeFormat = DateTimeFormatter.ofPattern(if (use24Hour) "HH:mm" else "h:mm a", locale)
    var dateText by rememberSaveable(alarm.id, current) { mutableStateOf(initial.toLocalDate().toString()) }
    var timeText by rememberSaveable(alarm.id, current) { mutableStateOf(initial.toLocalTime().toString()) }
    val date = LocalDate.parse(dateText)
    val time = LocalTime.parse(timeText)
    val selected = date.atTime(time)
    val zoned = selected.atZone(zone).withEarlierOffsetAtOverlap()
    val target = zoned.toInstant()
    val crosses = remember(alarm, skips, current, target) { current != null && crossesOccurrence(alarm, skips, current, target) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    FormDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = if (adding) "Add extra ring" else "Move next ring",
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(alarm.label, style = MaterialTheme.typography.titleSmall)
                if (original != null) Text("Current · ${original.format(dateFormat)} · ${original.format(timeFormat)}")
                if (alarm.schedule.zoneId.isNotEmpty()) Text(zone.id, style = MaterialTheme.typography.bodySmall)
                EditorGrid { cell ->
                    OutlinedButton(enabled = !busy, onClick = {
                        DatePickerDialog(context, { _, year, month, day ->
                            dateText = LocalDate.of(year, month + 1, day).toString()
                            error = null
                        }, date.year, date.monthValue - 1, date.dayOfMonth).show()
                    }, modifier = cell) { Text(date.format(dateFormat)) }
                    OutlinedButton(enabled = !busy, onClick = {
                        TimePickerDialog(context, { _, hour, minute ->
                            timeText = LocalTime.of(hour, minute).toString()
                            error = null
                        }, time.hour, time.minute, use24Hour).show()
                    }, modifier = cell.testTag(if (adding) "extra-occurrence-time" else "adjust-occurrence-time")) { Text(time.format(timeFormat)) }
                }
                if (zoned.toLocalDateTime() != selected) Text("Adjusted for daylight saving · ${zoned.format(timeFormat)}")
                if (target <= now) Text("Choose a future time", color = MaterialTheme.colorScheme.error)
                if (crosses && target > now) Text("This skips regular rings through the adjusted time.", color = MaterialTheme.colorScheme.error)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && target > now && target != current, onClick = {
                busy = true
                scope.launch {
                    val result = onSave(target, crosses)
                    busy = false
                    if (result.isSuccess) onDismiss() else error = result.exceptionOrNull()?.message ?: "Could not save ring"
                }
            }) { Text(when { adding -> "Add ring"; crosses -> "Adjust and skip"; else -> "Move ring" }) }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancel") } },
    )
}
