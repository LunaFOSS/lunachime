package com.lunachime.app.runtime

import com.lunachime.core.*
import java.time.Instant
import java.time.LocalTime
import org.junit.Assert.*
import org.junit.Test

class ClockReconcilerTest {
    private val wall = Instant.parse("2026-11-02T08:00:00Z").toEpochMilli()
    private val elapsed = 3_600_000L
    private val boot = 7
    private val target = wall + 600_000
    private val alarm = Alarm(id = "timer", schedule = Schedule(type = ScheduleType.COUNTDOWN, countdownAt = Instant.ofEpochMilli(target), zoneId = "UTC"))
    private val state = AppState(alarms = listOf(alarm))
    private val runtime = RuntimeState(clockAnchor = ClockAnchor(wall, elapsed, boot), countdownDeadlines = mapOf(alarm.id to TimerDeadline(target, elapsed + 600_000, boot)))

    @Test fun countdownKeepsNineMinutesRemainingAfterClockMovesBackOneHour() {
        val nowWall = wall - 3_600_000 + 60_000
        val nowElapsed = elapsed + 60_000
        val (updated, saved) = ClockReconciler.reconcile(state, runtime, nowWall, nowElapsed, boot)
        assertEquals(nowWall + 540_000, updated.alarms.single().schedule.countdownAt!!.toEpochMilli())
        assertEquals(elapsed + 600_000, saved.countdownDeadlines[alarm.id]!!.elapsedMillis)
        val (_, again) = ClockReconciler.reconcile(updated, saved, nowWall + 60_000, nowElapsed + 60_000, boot)
        assertEquals(saved.countdownDeadlines, again.countdownDeadlines)
    }

    @Test fun countdownShiftRetargetsItsPreSessionEventsDeliveredKeysAndSkip() {
        val event = ScheduledEvent(alarm.id, target, "2026-11-02", AlarmStage.PRE, target - 300_000)
        val session = AlarmSession(id = "pre", alarmId = alarm.id, label = "Wake", message = "", occurrenceAt = target, sequenceDate = "2026-11-02", stage = AlarmStage.PRE, values = emptyMap(), status = SessionStatus.RINGING, startedAt = wall - 10_000)
        val skip = AlarmSkip(alarmId = alarm.id, kind = SkipKind.OCCURRENCE, at = Instant.ofEpochMilli(target), date = java.time.LocalDate.parse("2026-11-02"))
        val withRelated = runtime.copy(sessions = listOf(session), scheduled = listOf(event), delivered = listOf(event.key))
        val shift = -12 * 3_600_000L
        val (updated, saved) = ClockReconciler.reconcile(state.copy(skips = listOf(skip)), withRelated, wall + shift + 60_000, elapsed + 60_000, boot)
        val newTarget = target + shift
        assertEquals(newTarget, saved.sessions.single().occurrenceAt)
        assertEquals("2026-11-01", saved.sessions.single().sequenceDate)
        assertEquals(session.startedAt + shift, saved.sessions.single().startedAt)
        assertEquals(event.triggerAt + shift, saved.scheduled.single().triggerAt)
        assertEquals(newTarget, saved.scheduled.single().occurrenceAt)
        assertEquals(listOf("timer:$newTarget:PRE"), saved.delivered)
        assertEquals(Instant.ofEpochMilli(newTarget), updated.skips.single().at)
    }

    @Test fun snoozeKeepsFourMinutesRemainingAfterClockMovesForwardOneHour() {
        val session = AlarmSession(id = "snooze", alarmId = alarm.id, label = "Wake", message = "", occurrenceAt = target, sequenceDate = "2026-11-02", values = emptyMap(), status = SessionStatus.SNOOZED,
            wakeAt = wall + 300_000, elapsedWakeAt = elapsed + 300_000, bootCount = boot)
        val event = ScheduledEvent(alarm.id, target, session.sequenceDate, AlarmStage.MAIN, session.wakeAt, session.id)
        val nowWall = wall + 3_600_000 + 60_000
        val (_, saved) = ClockReconciler.reconcile(state, runtime.copy(sessions = listOf(session), scheduled = listOf(event)), nowWall, elapsed + 60_000, boot)
        assertEquals(nowWall + 240_000, saved.sessions.single().wakeAt)
        assertEquals(elapsed + 300_000, saved.sessions.single().elapsedWakeAt)
        assertEquals(saved.sessions.single().wakeAt, saved.scheduled.single().triggerAt)
    }

    @Test fun rebootUsesPersistedWallDeadlineThenReanchorsElapsedTime() {
        val session = AlarmSession(id = "snooze", alarmId = alarm.id, label = "Wake", message = "", occurrenceAt = target, sequenceDate = "2026-11-02", values = emptyMap(), status = SessionStatus.SNOOZED,
            wakeAt = wall + 300_000, elapsedWakeAt = elapsed + 300_000, bootCount = boot)
        val nowWall = wall + 60_000
        val (updated, saved) = ClockReconciler.reconcile(state, runtime.copy(sessions = listOf(session)), nowWall, 1000, boot + 1)
        assertEquals(target, updated.alarms.single().schedule.countdownAt!!.toEpochMilli())
        assertEquals(541_000, saved.countdownDeadlines[alarm.id]!!.elapsedMillis)
        assertEquals(session.wakeAt, saved.sessions.single().wakeAt)
        assertEquals(241_000L, saved.sessions.single().elapsedWakeAt)
        assertEquals(boot + 1, saved.sessions.single().bootCount)
    }

    @Test fun editedCountdownTargetStartsFreshInsteadOfReusingOldElapsedDeadline() {
        val nowWall = wall - 3_600_000 + 60_000
        val nowElapsed = elapsed + 60_000
        val newTarget = nowWall + 900_000
        val edited = alarm.copy(schedule = alarm.schedule.copy(countdownAt = Instant.ofEpochMilli(newTarget)))
        val (updated, saved) = ClockReconciler.reconcile(state.copy(alarms = listOf(edited)), runtime, nowWall, nowElapsed, boot)
        assertEquals(newTarget, updated.alarms.single().schedule.countdownAt!!.toEpochMilli())
        assertEquals(nowElapsed + 900_000, saved.countdownDeadlines[alarm.id]!!.elapsedMillis)
    }

    @Test fun ordinaryRecurringAlarmsKeepCivilTimeWhenClockChanges() {
        val recurring = Alarm(id = "daily", schedule = Schedule(type = ScheduleType.DAILY, time = LocalTime.of(7, 30), zoneId = "America/New_York"))
        val (updated, _) = ClockReconciler.reconcile(AppState(alarms = listOf(recurring)), runtime.copy(countdownDeadlines = emptyMap()), wall + 3_600_000, elapsed, boot)
        assertEquals(recurring, updated.alarms.single())
    }
}
