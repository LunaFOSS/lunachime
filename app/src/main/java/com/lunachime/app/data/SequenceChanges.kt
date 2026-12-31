package com.lunachime.app.data

import com.lunachime.app.runtime.RuntimeState
import com.lunachime.app.runtime.deliveryKey
import com.lunachime.core.*
import java.time.Instant
import java.time.LocalDate

internal fun nextAlarmSequence(
    alarm: Alarm,
    skips: List<AlarmSkip>,
    runtime: RuntimeState,
    now: Instant,
): List<Occurrence> {
    if (!alarm.schedule.type.supportsSequenceSkips) return emptyList()
    val regular = alarm.copy(extraOccurrences = emptyList())
    val first = nextAlarmOccurrence(regular, skips, runtime, now) ?: return emptyList()
    return regular.sequenceFrom(first.sequenceDate, first.at, skips)
}

// Restrict the start date so that intervals crossing midnight include their entire window.
private fun Alarm.sequenceFrom(date: LocalDate, from: Instant, skips: List<AlarmSkip> = emptyList()): List<Occurrence> {
    val sequence = copy(
        enabled = true,
        schedule = schedule.copy(startDate = date, endDate = date),
        extraOccurrences = emptyList(),
    )
    return Recurrence.nextOccurrences(sequence, from.minusNanos(1), Int.MAX_VALUE, skips)
        .filter { it.sequenceDate == date }
}

internal fun nextSequenceDelay(
    alarm: Alarm,
    skips: List<AlarmSkip>,
    runtime: RuntimeState,
    now: Instant,
    expectedAt: Instant,
    minutes: Int,
): SequenceDelay {
    require(minutes in 1..MAX_SEQUENCE_DELAY_MINUTES) { "Choose a delay of 1 minute to 24 hours" }
    require(alarm.schedule.type.supportsSequenceSkips) { "Choose a cron or interval alarm" }
    val regular = alarm.copy(extraOccurrences = emptyList())
    val first = nextAlarmOccurrence(regular, skips, runtime, now)
        ?.takeIf { it.at == expectedAt } ?: error("The next sequence has changed")
    val zone = alarm.schedule.zone()
    // Include the underlying slot of a moved ring so undoing the move still leaves that slot delayed.
    val original = alarm.occurrenceAdjustments.firstNotNullOfOrNull { saved ->
        val move = saved.inZone(zone)
        move.originalAt.takeIf { move.sequenceDate == first.sequenceDate && move.targetAt == first.at && it > now }
    }
    val from = minOf(first.at, original ?: first.at)
    val last = regular.sequenceFrom(first.sequenceDate, first.at).last().at
    val delay = SequenceDelay(first.sequenceDate, from, minutes, zone.id, last.plusSeconds(minutes * 60L))
    val following = Recurrence.nextOccurrence(regular, last)
    check(following == null || delay.lastAt < following.at) { "Choose a shorter delay. This overlaps the following sequence." }
    check(delay.lastAt <= delay.targetAt.plusSeconds(48 * 3600L)) { "Undo the individual time change first" }
    return delay
}

internal fun AppState.changeSequenceDelay(
    alarm: Alarm,
    runtime: RuntimeState,
    now: Instant,
    saved: SequenceDelay,
    undo: Boolean,
): AppState {
    val zone = alarm.schedule.zone()
    val delay = saved.inZone(zone)
    check(delay.from > now) { "The original start time has passed" }
    val date = delay.sequenceDate
    val from = if (undo) delay.targetAt else delay.from
    val seconds = delay.minutes * (if (undo) -60L else 60L)
    val rings = alarm.sequenceFrom(date, from)
    val sources = rings.mapTo(hashSetOf()) { it.at }
    val targets = rings.map { it.at.plusSeconds(seconds) }
    check(sources.isNotEmpty()) { "Undo the individual time change first" }
    check(alarm.extraOccurrences.none { it in targets }) { "An extra ring is already set for that time" }
    val delivered = runtime.delivered.toHashSet()
    check((sources + targets).none { at ->
        AlarmStage.entries.any { it.deliveryKey(alarm.id, at.toEpochMilli()) in delivered }
    }) { "A ring in this sequence has already started" }

    val delays = if (undo) alarm.sequenceDelays - saved else {
        val recent = alarm.sequenceDelays.filter { it.inZone(zone).lastAt > now.minusSeconds(7 * 86_400L) }
        check(recent.size < MAX_SEQUENCE_DELAYS) { "Too many recent delays for this alarm" }
        recent + saved
    }
    // Exact skips and single-ring moves follow their slots. Day and remainder skips retain their scope.
    val updatedSkips = skips.map { skip ->
        if (skip.alarmId == alarm.id && skip.kind == SkipKind.OCCURRENCE && skip.at in sources) {
            skip.copy(at = requireNotNull(skip.at).plusSeconds(seconds))
        } else skip
    }
    val moves = alarm.occurrenceAdjustments.map { savedMove ->
        val move = savedMove.inZone(zone)
        if (move.sequenceDate != date || move.targetAt < from) savedMove else move.copy(
            originalAt = if (move.originalAt < from) move.originalAt else move.originalAt.plusSeconds(seconds),
            targetAt = move.targetAt.plusSeconds(seconds),
        )
    }
    val updated = alarm.copy(sequenceDelays = delays, occurrenceAdjustments = moves)
    val targetFrom = from.plusSeconds(seconds)
    check(updated.sequenceFrom(date, targetFrom).map { it.at } == targets) { "Undo the individual time change first" }
    if (skips.any { it.alarmId == alarm.id }) {
        val expected = alarm.sequenceFrom(date, from, skips).map { it.at.plusSeconds(seconds) }
        check(updated.sequenceFrom(date, targetFrom, updatedSkips).map { it.at } == expected) {
            "This change conflicts with a skip. Clear the skip or choose another delay."
        }
    }
    return copy(alarms = alarms.map { if (it.id == alarm.id) updated else it }, skips = updatedSkips)
}
