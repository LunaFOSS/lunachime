package com.lunachime.app.runtime

import com.lunachime.core.AlarmStage
import com.lunachime.core.AppState
import com.lunachime.core.Recurrence
import com.lunachime.core.ScheduleType
import com.lunachime.core.SkipKind
import com.lunachime.core.TimerClock
import java.time.Instant
import java.time.LocalDate
import kotlin.math.abs

internal object ClockReconciler {
    // Ignore small discrepancies between the separate wall and elapsed clock reads.
    private const val SHIFT_THRESHOLD_MILLIS = 1_000L

    private class CountdownShift(val from: Long, val to: Long, val date: LocalDate)

    fun reconcile(
        state: AppState,
        runtime: RuntimeState,
        wallMillis: Long,
        elapsedMillis: Long,
        bootCount: Int,
    ): Pair<AppState, RuntimeState> {
        val now = TimerClock(wallMillis, elapsedMillis, bootCount)
        val anchor = runtime.clockAnchor
        val wallShift = if (bootCount >= 0 && anchor?.bootCount == bootCount && elapsedMillis >= anchor.elapsedMillis) {
            val shift = (wallMillis - anchor.wallMillis) - (elapsedMillis - anchor.elapsedMillis)
            if (abs(shift) >= SHIFT_THRESHOLD_MILLIS) shift else 0L
        } else 0L

        val shifts = mutableMapOf<String, CountdownShift>()
        val deadlines = mutableMapOf<String, TimerDeadline>()
        val alarms = state.alarms.map { alarm ->
            if (alarm.schedule.type != ScheduleType.COUNTDOWN) return@map alarm
            val target = alarm.schedule.countdownAt?.toEpochMilli() ?: return@map alarm
            val saved = runtime.countdownDeadlines[alarm.id]?.takeIf { it.wallMillis == target }
            val deadline = now.deadline(target, saved?.elapsedMillis, saved?.bootCount)
            deadlines[alarm.id] = deadline
            if (deadline.wallMillis == target) return@map alarm
            val adjusted = Instant.ofEpochMilli(deadline.wallMillis)
            shifts[alarm.id] = CountdownShift(target, deadline.wallMillis, Recurrence.sequenceDateFor(alarm.schedule, adjusted))
            alarm.copy(schedule = alarm.schedule.copy(countdownAt = adjusted))
        }

        val sessions = runtime.sessions.map { session ->
            val shift = shifts[session.alarmId]?.takeIf { it.from == session.occurrenceAt }
            val wake = if (session.status == SessionStatus.SNOOZED) {
                now.deadline(session.wakeAt, session.elapsedWakeAt, session.bootCount)
            } else null
            session.copy(
                occurrenceAt = shift?.to ?: session.occurrenceAt,
                sequenceDate = shift?.date?.toString() ?: session.sequenceDate,
                startedAt = if (session.startedAt > 0) session.startedAt + wallShift else session.startedAt,
                wakeAt = wake?.wallMillis ?: session.wakeAt,
                elapsedWakeAt = wake?.elapsedMillis ?: session.elapsedWakeAt,
                bootCount = wake?.bootCount ?: session.bootCount,
            )
        }
        val scheduled = runtime.scheduled.map { event ->
            if (event.sessionId != null) {
                val session = sessions.find { it.id == event.sessionId } ?: return@map event
                event.copy(occurrenceAt = session.occurrenceAt, sequenceDate = session.sequenceDate, triggerAt = session.wakeAt)
            } else {
                val shift = shifts[event.alarmId]?.takeIf { it.from == event.occurrenceAt } ?: return@map event
                event.copy(
                    occurrenceAt = shift.to,
                    triggerAt = event.triggerAt + shift.to - shift.from,
                    sequenceDate = shift.date.toString(),
                )
            }
        }
        val skips = if (shifts.isEmpty()) state.skips else state.skips.map { skip ->
            val shift = shifts[skip.alarmId] ?: return@map skip
            if (skip.kind != SkipKind.OCCURRENCE || skip.at?.toEpochMilli() != shift.from) return@map skip
            skip.copy(at = Instant.ofEpochMilli(shift.to), date = shift.date)
        }
        return state.copy(alarms = alarms, skips = skips) to runtime.copy(
            sessions = sessions,
            scheduled = scheduled,
            delivered = retargetDeliveries(runtime.delivered, shifts),
            clockAnchor = ClockAnchor(wallMillis, elapsedMillis, bootCount),
            countdownDeadlines = deadlines,
            stopwatch = runtime.stopwatch.reconcile(now),
        )
    }

    private fun TimerClock.deadline(target: Long, elapsedTarget: Long?, savedBoot: Int?): TimerDeadline {
        if (elapsedTarget == null || bootCount < 0 || bootCount != savedBoot) {
            // Elapsed time resets at boot. Anchor the saved wall deadline to this boot's clock.
            return TimerDeadline(target, elapsedMillis + (target - wallMillis), bootCount)
        }
        val projected = wallMillis + (elapsedTarget - elapsedMillis)
        val adjusted = if (abs(projected - target) >= SHIFT_THRESHOLD_MILLIS) projected else target
        return TimerDeadline(adjusted, elapsedTarget, bootCount)
    }

    private fun retargetDeliveries(delivered: List<String>, shifts: Map<String, CountdownShift>): List<String> {
        if (shifts.isEmpty() || delivered.isEmpty()) return delivered
        val replacements = buildMap {
            for ((alarmId, shift) in shifts) {
                for (stage in AlarmStage.entries) {
                    put(stage.deliveryKey(alarmId, shift.from), stage.deliveryKey(alarmId, shift.to))
                }
            }
        }
        return delivered.map { replacements[it] ?: it }
    }
}
