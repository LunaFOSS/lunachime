package com.lunachime.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.lunachime.core.Alarm
import com.lunachime.core.MAX_SEQUENCE_DELAY_MINUTES
import com.lunachime.core.Occurrence
import kotlinx.coroutines.launch
import java.time.Instant

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SequenceDelayEditor(
    alarm: Alarm,
    rings: List<Occurrence>?,
    expectedAt: Instant,
    locked: Boolean,
    use24Hour: Boolean,
    onCancel: () -> Unit,
    onSave: suspend (Int) -> Result<Unit>,
    onSaved: () -> Unit,
) {
    val zone = alarm.schedule.zone()
    var hours by rememberSaveable { mutableStateOf("1") }
    var minutes by rememberSaveable { mutableStateOf("0") }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val minutePart = minutes.toIntOrNull() ?: 0
    val duration = (hours.toIntOrNull() ?: 0) * 60 + minutePart
    val problem = when {
        locked -> "Schedule changes are locked"
        rings != null && rings.firstOrNull()?.at != expectedAt -> "The next sequence has changed. Reopen the delay settings."
        minutePart > 59 -> "Minutes must be 0–59"
        duration !in 1..MAX_SEQUENCE_DELAY_MINUTES -> "Choose a delay from 1 minute to 24 hours"
        else -> null
    }
    fun range(first: Instant, last: Instant): String {
        val start = first.atZone(zone)
        val end = last.atZone(zone)
        val from = formatDateTime(start, use24Hour)
        return when {
            first == last -> from
            start.toLocalDate() == end.toLocalDate() -> "$from – ${formatTime(end.toLocalTime(), use24Hour)}"
            else -> "$from – ${formatDateTime(end, use24Hour)}"
        }
    }
    FormDialog(
        onDismissRequest = { if (!busy) onCancel() },
        title = "Delay next sequence",
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(alarm.label, style = MaterialTheme.typography.titleSmall)
                EditorGrid { cell ->
                    Column(cell, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (preset in listOf(30, 60, 120)) {
                                FilterChip(
                                    selected = minutePart < 60 && duration == preset,
                                    enabled = !busy,
                                    onClick = {
                                        hours = (preset / 60).toString()
                                        minutes = (preset % 60).toString()
                                        error = null
                                    },
                                    label = { Text(if (preset < 60) "$preset min" else "${preset / 60} hr") },
                                )
                            }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            val field = Modifier.weight(1f).widthIn(min = 96.dp * LocalDensity.current.fontScale)
                            for (isHour in listOf(true, false)) {
                                OutlinedTextField(
                                    value = if (isHour) hours else minutes,
                                    onValueChange = { input ->
                                        if (input.length <= 2 && input.all(Char::isDigit)) {
                                            if (isHour) hours = input else minutes = input
                                            error = null
                                        }
                                    },
                                    label = { Text(if (isHour) "Hours" else "Minutes") },
                                    modifier = field,
                                    enabled = !busy,
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = KeyboardType.Number,
                                        imeAction = if (isHour) ImeAction.Next else ImeAction.Done,
                                    ),
                                )
                            }
                        }
                    }
                    Column(cell, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (rings == null) {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        } else if (problem == null) {
                            val first = rings.first().at
                            val last = rings.last().at
                            val seconds = duration * 60L
                            Text(if (rings.size == 1) "1 remaining ring" else "${rings.size} remaining rings",
                                style = MaterialTheme.typography.labelLarge)
                            Text(range(first, last))
                            Text("After delay", style = MaterialTheme.typography.labelLarge)
                            Text(range(first.plusSeconds(seconds), last.plusSeconds(seconds)), color = MaterialTheme.colorScheme.primary)
                            if (alarm.schedule.zoneId.isNotEmpty()) Text(zone.id, style = MaterialTheme.typography.bodySmall)
                            Text("Later sequences and extra rings stay on schedule.", style = MaterialTheme.typography.bodySmall)
                        }
                        (problem ?: error)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && rings != null && problem == null, onClick = {
                busy = true
                scope.launch {
                    val result = onSave(duration)
                    busy = false
                    if (result.isSuccess) onSaved() else error = result.exceptionOrNull()?.message ?: "Could not delay sequence"
                }
            }) { Text("Delay") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onCancel) { Text("Cancel") } },
    )
}
