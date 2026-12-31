package com.lunachime.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import com.lunachime.app.data.nextAlarmOccurrence
import com.lunachime.app.data.nextAlarmSequence
import com.lunachime.app.runtime.RuntimeState
import com.lunachime.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter

internal enum class RingSkip { NEXT, TOMORROW, SEQUENCE, CLEAR }

@Composable
internal fun AlarmRingChangesDialog(
    alarm: Alarm,
    state: AppState,
    runtime: RuntimeState,
    now: Instant,
    onDismiss: () -> Unit,
    onAdd: () -> Unit,
    onMove: (Instant, Instant?) -> Unit,
    onDelay: suspend (Instant, Int) -> Result<Unit>,
    onUndoDelay: (SequenceDelay) -> Unit,
    onSkip: (RingSkip) -> Unit,
    onRemove: (Instant) -> Unit,
    onRestore: (OccurrenceAdjustment) -> Unit,
) {
    val zone = alarm.schedule.zone()
    val today = now.atZone(zone).toLocalDate()
    val locked = runtime.sessions.any { it.alarmId == alarm.id && !it.preview } ||
        !Protection.checkModification(state, alarm, now).allowed
    val next = remember(alarm, state.skips, runtime.delivered, runtime.usedOnceAlarmIds, now, zone) {
        nextAlarmOccurrence(alarm, state.skips, runtime, now)
    }
    val nextRegular = when {
        !alarm.schedule.type.supportsSequenceSkips -> null
        next?.isExtra == true -> remember(alarm, state.skips, runtime.delivered, runtime.usedOnceAlarmIds, next, zone) {
            nextAlarmOccurrence(alarm.copy(extraOccurrences = emptyList()), state.skips, runtime, now)
        }
        else -> next
    }
    var delayingAt by rememberSaveable(alarm.id) { mutableStateOf<String?>(null) }
    val expectedAt = delayingAt?.let(Instant::parse)
    if (expectedAt != null) {
        val rings by produceState<List<Occurrence>?>(null, alarm, state.skips, runtime.delivered, runtime.usedOnceAlarmIds, nextRegular, zone) {
            value = withContext(Dispatchers.Default) { nextAlarmSequence(alarm, state.skips, runtime, now) }
        }
        SequenceDelayEditor(
            alarm, rings, expectedAt, locked, use24Hour(state.preferences),
            onCancel = { delayingAt = null },
            onSave = { minutes -> onDelay(expectedAt, minutes) },
            onSaved = onDismiss,
        )
        return
    }
    val extra = alarm.extraOccurrences.filter { it > now }.sorted()
    val moves = alarm.occurrenceAdjustments.filter { it.inZone(zone).targetAt > now }.sortedBy { it.inZone(zone).targetAt }
    val delays = alarm.sequenceDelays.asReversed().distinctBy { it.sequenceDate }
        .filter { it.inZone(zone).lastAt > now }.sortedBy { it.sequenceDate }
    val skips = state.skips.filter { it.alarmId == alarm.id }
    val sequenceDate = Recurrence.sequenceDateFor(alarm, now)
    val activeSkips = skips.filter { skip ->
        when (skip.kind) {
            SkipKind.OCCURRENCE -> skip.at?.isAfter(now) == true
            SkipKind.DATE -> skip.date?.let { it >= today } == true
            SkipKind.REMAINDER -> skip.date?.let { it >= sequenceDate } == true
        }
    }
    val inSequence = alarm.schedule.type.supportsSequenceSkips && "${alarm.id}@$sequenceDate" in runtime.startedSequences
    val standardSkipAllowed = Protection.checkSkip(state, alarm, now, false).allowed
    val sequenceSkipAllowed = Protection.checkSkip(state, alarm, now, inSequence).allowed
    val nextSkipAllowed = if (next != null && !next.isExtra && next.sequenceDate == sequenceDate) sequenceSkipAllowed else standardSkipAllowed

    FormDialog(
        onDismissRequest = onDismiss,
        title = "Manage rings",
        text = {
            Column(
                Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                EditorGrid { cell ->
                    Column(cell, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(alarm.label, style = MaterialTheme.typography.titleSmall)
                        if (locked) Text("Schedule changes are locked", style = MaterialTheme.typography.bodySmall)
                        RingSection("Next scheduled ring")
                        if (next == null) {
                            Text(if (alarm.enabled) "No upcoming ring" else "Alarm is off")
                        } else {
                            Text(dateTime(next.at, state.preferences))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilledTonalButton(
                                    enabled = !locked && next.at.minusSeconds(300) > now,
                                    onClick = { onMove(next.at, next.at.minusSeconds(300)) },
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(horizontal = 8.dp),
                                ) { Text("−5 min", maxLines = 1) }
                                FilledTonalButton(
                                    enabled = !locked,
                                    onClick = { onMove(next.at, next.at.plusSeconds(300)) },
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(horizontal = 8.dp),
                                ) { Text("+5 min", maxLines = 1) }
                            }
                            TextButton(enabled = !locked, onClick = { onMove(next.at, null) }) { Text("Move next ring") }
                            if (nextRegular != null) {
                                TextButton(enabled = !locked, onClick = { delayingAt = nextRegular.at.toString() }) {
                                    Text("Delay next sequence")
                                }
                            }
                        }
                    }
                    Column(cell, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        RingSection("Skips")
                        TextButton(enabled = next != null && nextSkipAllowed, onClick = { onSkip(RingSkip.NEXT) }) { Text("Skip next ring") }
                        TextButton(enabled = alarm.enabled && standardSkipAllowed, onClick = { onSkip(RingSkip.TOMORROW) }) {
                            Text("Skip tomorrow · ${shortDate(today.plusDays(1))}")
                        }
                        if (alarm.schedule.type.supportsSequenceSkips) {
                            TextButton(enabled = alarm.enabled && sequenceSkipAllowed, onClick = { onSkip(RingSkip.SEQUENCE) }) {
                                Text("Skip rest of today's sequence")
                            }
                        }
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                RingSection("One-time changes")
                TextButton(enabled = !locked, onClick = onAdd) { Text("Add extra ring") }
                if (extra.isEmpty() && moves.isEmpty() && delays.isEmpty() && activeSkips.isEmpty()) {
                    Text("No upcoming changes", style = MaterialTheme.typography.bodySmall)
                }
                for (at in extra) {
                    RingChangeRow("Extra ring", dateTime(at, state.preferences), "Remove", !locked) { onRemove(at) }
                }
                for (adjustment in moves) {
                    val move = adjustment.inZone(zone)
                    val times = "${dateTime(move.originalAt, state.preferences)} → ${dateTime(move.targetAt, state.preferences)}"
                    RingChangeRow("Moved ring", times, "Undo move", !locked && move.originalAt > now) { onRestore(adjustment) }
                }
                for (delay in delays) {
                    val shift = delay.inZone(zone)
                    val times = "${dateTime(shift.from, state.preferences)} → ${dateTime(shift.targetAt, state.preferences)}"
                    RingChangeRow("Delayed sequence", times, "Undo delay", !locked && shift.from > now) { onUndoDelay(delay) }
                }
                for (skip in activeSkips.sortedByDescending { it.createdAt }) {
                    Text(skipSummary(skip, state.preferences), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 4.dp))
                }
                if (skips.isNotEmpty()) {
                    TextButton(enabled = standardSkipAllowed, onClick = { onSkip(RingSkip.CLEAR) }) { Text("Clear skips") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

@Composable
internal fun skipSummary(skip: AlarmSkip, preferences: Map<String, String>): String = when (skip.kind) {
    SkipKind.OCCURRENCE -> skip.at?.let { "Skipped ring · ${dateTime(it, preferences)}" } ?: "Skipped ring"
    SkipKind.DATE -> skip.date?.let { "Skipped day · ${shortDate(it)}" } ?: "Skipped day"
    SkipKind.REMAINDER -> skip.date?.let { "Skipped sequence · ${shortDate(it)}" } ?: "Skipped sequence"
}

@Composable
private fun shortDate(date: LocalDate): String {
    val locale = LocalConfiguration.current.locales[0]
    val formatter = remember(locale) { DateTimeFormatter.ofPattern("EEE, MMM d", locale) }
    return date.format(formatter)
}

@Composable
private fun RingSection(title: String) {
    Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 4.dp))
}

@Composable
private fun RingChangeRow(title: String, detail: String, action: String, enabled: Boolean, onClick: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.labelLarge)
            Text(detail, style = MaterialTheme.typography.bodySmall)
        }
        TextButton(enabled = enabled, onClick = onClick) { Text(action) }
    }
}
