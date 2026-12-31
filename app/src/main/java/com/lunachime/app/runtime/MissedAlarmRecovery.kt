package com.lunachime.app.runtime

import com.lunachime.core.AlarmStage
import com.lunachime.core.AppState
import com.lunachime.core.Recurrence
import com.lunachime.core.resolve
import java.time.Instant
import java.util.PriorityQueue

internal const val DELIVERY_GRACE_MILLIS = 15 * 60_000L

internal object MissedAlarmRecovery {
    private const val RECOVERY_GRACE_MILLIS = 1_000L
    private const val INITIAL_SCAN_MILLIS = 24 * 60 * 60_000L
    private const val MAX_NOTICES = 2_000
    private const val BATCH_SIZE = 64

    fun scan(
        state: AppState,
        runtime: RuntimeState,
        now: Long,
        recovering: Boolean,
    ): Pair<AppState, RuntimeState> {
        val grace = if (recovering) RECOVERY_GRACE_MILLIS else DELIVERY_GRACE_MILLIS
        val cutoff = now - grace - 1
        val since = (runtime.lastScheduleScanAt ?: now).coerceAtMost(now)
        val eligibility = runtime.scheduleEligibleAfter.mapValues { (_, at) -> at.coerceAtMost(now) }
            .filterValues { it > maxOf(since, cutoff) }
        val delivered = (runtime.delivered + runtime.pendingMissedNotices.map { it.key }).toHashSet()
        runtime.sessions.filterNot { it.preview }.forEach { session ->
            // A session already represents delivery of its parent occurrence, independent of its next snooze.
            delivered += session.stage.deliveryKey(session.alarmId, session.occurrenceAt)
        }
        val alarms = state.alarms.associateBy { it.id }

        // Reserve space for registered deliveries before scanning other occurrences during downtime.
        val known = runtime.scheduled.asSequence()
            .filter { it.sessionId == null && it.triggerAt <= cutoff && it.key !in delivered }
            .filter { it.stage == AlarmStage.POST || it.alarmId !in runtime.usedOnceAlarmIds }
            .filter { AlarmScheduler.validEvent(state, it) }
            .map { it.missedNotice(alarms.getValue(it.alarmId).label) }
            .toMutableList()
        val expiredSnoozes = runtime.sessions.filter { it.status == SessionStatus.SNOOZED && it.wakeAt <= cutoff }
        for (session in expiredSnoozes) {
            if (session.preview) continue
            val event = session.snoozeEvent()
            if (event.key !in delivered) known += event.missedNotice(session.label)
        }
        delivered.addAll(known.map { it.key })

        val recent = if (since < cutoff) {
            findMisses(state, runtime.scheduleEligibleAfter, runtime.usedOnceAlarmIds, since, cutoff, delivered, (MAX_NOTICES - known.size).coerceAtLeast(0))
        } else emptyList()
        val missed = (known + recent).sortedBy { it.triggerAt }
        val expiredIds = expiredSnoozes.mapTo(mutableSetOf()) { it.id }
        return recordMissed(state, runtime.copy(
            lastScheduleScanAt = maxOf(since, cutoff),
            scheduleEligibleAfter = eligibility,
            sessions = runtime.sessions.filterNot { it.id in expiredIds },
        ), missed)
    }

    fun afterConfigurationChange(before: AppState, after: AppState, runtime: RuntimeState, now: Long): RuntimeState {
        if (before.alarms == after.alarms && before.profiles == after.profiles && before.groups == after.groups &&
            before.skips == after.skips && before.alarmDefaults == after.alarmDefaults
        ) return runtime
        val priorAlarms = before.alarms.associateBy { it.id }
        val oldSkips = before.skips.groupBy { it.alarmId }
        val newSkips = after.skips.groupBy { it.alarmId }
        val eligibility = buildMap {
            for (alarm in after.alarms) {
                if (!alarm.enabled) continue
                val previous = priorAlarms[alarm.id]
                val scheduleChanged = previous == null || !previous.enabled || previous.schedule != alarm.schedule ||
                    previous.occurrenceAdjustments != alarm.occurrenceAdjustments ||
                    previous.sequenceDelays != alarm.sequenceDelays ||
                    previous.extraOccurrences != alarm.extraOccurrences || oldSkips[alarm.id] != newSkips[alarm.id]
                val previousSettings = previous?.let(before::resolve)
                val settings = after.resolve(alarm)
                for (stage in AlarmStage.entries) {
                    val offset = stage.triggerOffset(settings) ?: continue
                    val slot = stage.slot(alarm.id)
                    val changed = scheduleChanged || previousSettings?.let(stage::triggerOffset) != offset
                    val marker = if (changed) now else runtime.scheduleEligibleAfter[slot]
                    if (marker != null) put(slot, marker)
                }
            }
        }
        return runtime.copy(scheduleEligibleAfter = eligibility)
    }

    private fun findMisses(
        state: AppState,
        eligibility: Map<String, Long>,
        usedOnceAlarmIds: Set<String>,
        since: Long,
        cutoff: Long,
        delivered: Set<String>,
        capacity: Int,
    ): List<MissedAlarmNotice> {
        if (capacity == 0) return emptyList()
        val rules = alarmRules(state, usedOnceAlarmIds).mapNotNull { rule ->
            val from = maxOf(since, eligibility[rule.slot] ?: since)
            if (from < cutoff) rule to from else null
        }.toList()
        if (rules.isEmpty()) return emptyList()

        // Scan recent windows first. The history limit bounds work even when a cron alarm is due every minute.
        val newest = PriorityQueue(compareBy<MissedAlarmNotice> { it.triggerAt }.thenBy { it.key })
        var end = cutoff
        var span = INITIAL_SCAN_MILLIS
        while (end > since && newest.size < capacity) {
            val start = maxOf(since, end - span)
            for ((rule, eligibleFrom) in rules) {
                val retainedFrom = newest.peek()?.takeIf { newest.size == capacity }?.let { it.triggerAt - 1 } ?: start
                val lower = maxOf(start, eligibleFrom, retainedFrom)
                if (lower >= end) continue
                var after = Instant.ofEpochMilli(lower - rule.offsetMillis)
                var occurrences = listOfNotNull(Recurrence.nextOccurrence(rule.alarm, after, rule.skips))
                while (occurrences.isNotEmpty()) {
                    for (occurrence in occurrences) {
                        val at = occurrence.at.toEpochMilli() + rule.offsetMillis
                        if (at > end) break
                        val event = rule.event(occurrence)
                        if (event.key in delivered) continue
                        newest += event.missedNotice(rule.alarm.label)
                        if (newest.size > capacity) newest.remove()
                    }
                    after = occurrences.last().at
                    if (after.toEpochMilli() + rule.offsetMillis >= end || occurrences.size in 2 until BATCH_SIZE) break
                    occurrences = Recurrence.nextOccurrences(rule.alarm, after, BATCH_SIZE, rule.skips)
                }
            }
            end = start
            span = (span * 2).coerceAtMost(end - since)
        }
        return newest.toList()
    }
}
