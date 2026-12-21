package com.lunachime.app.ui

import com.lunachime.app.runtime.AlarmRule
import com.lunachime.app.runtime.alarmRules
import com.lunachime.app.runtime.RuntimeState
import com.lunachime.app.runtime.SessionStatus
import com.lunachime.core.AlarmStage
import com.lunachime.core.AppState
import com.lunachime.core.Occurrence
import com.lunachime.core.Recurrence
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.PriorityQueue

internal data class UpcomingRing(val key: String, val at: Instant, val detail: String?)
internal data class UpcomingAlarmGroup(val alarmId: String, val label: String, val first: UpcomingRing, val count: Int)
internal data class UpcomingDay(val date: LocalDate, val groups: List<UpcomingAlarmGroup>)
internal data class UpcomingPage(val days: List<UpcomingDay>, val nextDate: LocalDate?)

private val ringOrder = compareBy<UpcomingRing> { it.at }.thenBy { it.key }
private val candidateOrder = compareBy<UpcomingCandidate, UpcomingRing>(ringOrder) { it.ring }

internal suspend fun nextUpcomingAlarm(state: AppState, runtime: RuntimeState, now: Instant): Pair<String, UpcomingRing>? =
    upcomingCandidates(state, runtime, now, runtime.delivered.toHashSet())
        .minWithOrNull(candidateOrder)?.let { it.label to it.ring }

internal suspend fun upcomingPage(
    state: AppState,
    runtime: RuntimeState,
    now: Instant,
    zone: ZoneId,
    startDate: LocalDate? = null,
    dayCount: Int = 7,
): UpcomingPage {
    val context = currentCoroutineContext()
    val after = startDate?.let { maxOf(now, it.atStartOfDay(zone).toInstant().minusNanos(1)) } ?: now
    val delivered = runtime.delivered.toHashSet()
    val pending = PriorityQueue(candidateOrder)
    pending.addAll(upcomingCandidates(state, runtime, after, delivered))

    val days = mutableListOf<UpcomingDay>()
    while (days.size < dayCount && pending.isNotEmpty()) {
        context.ensureActive()
        val date = pending.element().ring.at.atZone(zone).toLocalDate()
        val before = date.plusDays(1).atStartOfDay(zone).toInstant()
        val groups = linkedMapOf<String, UpcomingAlarmGroup>()
        while (pending.peek()?.ring?.at?.isBefore(before) == true) {
            context.ensureActive()
            val candidate = pending.remove()
            val rule = candidate.rule
            val count = 1 + (rule?.additionalCount(candidate.ring.at, before, delivered) ?: 0)
            val group = groups[candidate.alarmId]
            groups[candidate.alarmId] = group?.copy(count = group.count + count)
                ?: UpcomingAlarmGroup(candidate.alarmId, candidate.label, candidate.ring, count)
            if (rule != null) {
                rule.next(before.minusNanos(1), delivered)?.let { pending.add(candidate.copy(ring = it)) }
            }
        }
        days += UpcomingDay(date, groups.values.sortedWith(compareBy<UpcomingAlarmGroup> { it.first.at }.thenBy { it.label }.thenBy { it.alarmId }))
    }
    return UpcomingPage(days, pending.peek()?.ring?.at?.atZone(zone)?.toLocalDate())
}

internal suspend fun upcomingRings(
    state: AppState,
    runtime: RuntimeState,
    now: Instant,
    zone: ZoneId,
    date: LocalDate,
    alarmId: String,
): List<UpcomingRing> {
    val after = maxOf(now, date.atStartOfDay(zone).toInstant().minusNanos(1))
    val before = date.plusDays(1).atStartOfDay(zone).toInstant()
    if (after >= before) return emptyList()
    val context = currentCoroutineContext()
    val delivered = runtime.delivered.toHashSet()
    return buildList {
        for (rule in alarmRules(state, runtime.usedOnceAlarmIds, alarmId)) {
            context.ensureActive()
            addAll(rule.rings(after, before, delivered))
        }
        upcomingSnoozes(runtime, after).filter { it.alarmId == alarmId && it.ring.at < before }.forEach { add(it.ring) }
    }.sortedWith(ringOrder)
}

private data class UpcomingCandidate(val alarmId: String, val label: String, val ring: UpcomingRing, val rule: AlarmRule? = null)

private suspend fun upcomingCandidates(
    state: AppState,
    runtime: RuntimeState,
    after: Instant,
    delivered: Set<String>,
): List<UpcomingCandidate> {
    val context = currentCoroutineContext()
    val alarmsById = state.alarms.associateBy { it.id }
    return buildList {
        for (rule in alarmRules(state, runtime.usedOnceAlarmIds)) {
            context.ensureActive()
            rule.next(after, delivered)?.let { add(UpcomingCandidate(rule.alarm.id, rule.alarm.label, it, rule)) }
        }
        for (snooze in upcomingSnoozes(runtime, after)) {
            add(snooze.copy(label = alarmsById[snooze.alarmId]?.label ?: snooze.label))
        }
    }
}

private fun upcomingSnoozes(runtime: RuntimeState, after: Instant): Sequence<UpcomingCandidate> = runtime.sessions.asSequence()
    .filter { it.status == SessionStatus.SNOOZED && !it.preview }
    .map { UpcomingCandidate(it.alarmId, it.label, UpcomingRing("snooze:${it.id}", Instant.ofEpochMilli(it.wakeAt), "Snoozed")) }
    .filter { it.ring.at > after }

private suspend fun AlarmRule.next(after: Instant, delivered: Set<String>): UpcomingRing? {
    val context = currentCoroutineContext()
    var cursor = after.minusMillis(offsetMillis)
    while (true) {
        context.ensureActive()
        val occurrence = Recurrence.nextOccurrence(alarm, cursor, skips) ?: return null
        if (key(occurrence) !in delivered) return ring(occurrence)
        cursor = occurrence.at
    }
}

private fun AlarmRule.occurrences(after: Instant, before: Instant) = Recurrence.nextOccurrences(
    alarm, after.minusMillis(offsetMillis), Int.MAX_VALUE, skips, before.minusMillis(offsetMillis),
)

private fun AlarmRule.additionalCount(after: Instant, before: Instant, delivered: Set<String>): Int =
    occurrences(after, before).count { delivered.isEmpty() || key(it) !in delivered }

private fun AlarmRule.rings(after: Instant, before: Instant, delivered: Set<String>): List<UpcomingRing> =
    occurrences(after, before).asSequence().filter { key(it) !in delivered }.map { ring(it) }.toList()

private fun AlarmRule.ring(occurrence: Occurrence) = UpcomingRing(
    key = key(occurrence),
    at = occurrence.at.plusMillis(offsetMillis),
    detail = when (stage) {
        AlarmStage.MAIN -> if (occurrence.isExtra) "Extra ring" else null
        AlarmStage.PRE -> "Pre-alarm"
        AlarmStage.POST -> "Post-alarm"
    },
)
