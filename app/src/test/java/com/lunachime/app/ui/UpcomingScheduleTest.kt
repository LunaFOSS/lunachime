package com.lunachime.app.ui

import com.lunachime.app.runtime.AlarmSession
import com.lunachime.app.runtime.RuntimeState
import com.lunachime.app.runtime.SessionStatus
import com.lunachime.core.Alarm
import com.lunachime.core.AppState
import com.lunachime.core.Recurrence
import com.lunachime.core.Schedule
import com.lunachime.core.ScheduleType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

class UpcomingScheduleTest {
    @Test fun denseRulesShowCompleteLocalDayAndPageToSparseDates() = runBlocking {
        val zone = ZoneId.of("America/New_York")
        val date = LocalDate.parse("2026-11-01")
        val later = LocalDate.parse("2026-12-31")
        val start = date.atStartOfDay(zone).toInstant()
        val before = date.plusDays(1).atStartOfDay(zone).toInstant()
        val dense = Alarm(id = "dense", label = "Reminder", schedule = Schedule(
            type = ScheduleType.CRON, zoneId = "UTC", cronExpression = "* * * * *",
            startDate = date, endDate = date.plusDays(1),
        ))
        val single = Alarm(id = "single", label = "Reminder", schedule = Schedule(
            type = ScheduleType.DATES, zoneId = zone.id, time = LocalTime.NOON, dates = setOf(date, later),
        ))
        val state = AppState(alarms = listOf(single, dense))
        val now = start.minusSeconds(1)

        val page = upcomingPage(state, RuntimeState(), now, zone, dayCount = 1)
        val day = page.days.single()
        assertEquals(date, day.date)
        assertEquals(listOf("dense", "single"), day.groups.map { it.alarmId })
        assertEquals(listOf(1500, 1), day.groups.map { it.count })
        val expanded = upcomingRings(state, RuntimeState(), now, zone, date, dense.id)
        assertEquals(day.groups.first().count, expanded.size)
        assertEquals(start, expanded.first().at)
        assertEquals(before.minusSeconds(60), expanded.last().at)

        val remaining = upcomingPage(state, RuntimeState(), now, zone, startDate = page.nextDate)
        assertEquals(listOf(date.plusDays(1), later), remaining.days.map { it.date })
        assertNull(remaining.nextDate)
    }

    @Test fun stageRingsAndSnoozesUseTheirOwnTriggerDates() = runBlocking {
        val date = LocalDate.parse("2026-11-22")
        val now = Instant.parse("2026-11-21T23:50:00Z")
        val alarm = Alarm(id = "split", label = "Reminder", schedule = Schedule(
            type = ScheduleType.ONCE, zoneId = "UTC", time = LocalTime.of(0, 5), oneTimeDate = date,
        ), overrides = mapOf("pre.enabled" to "true", "post.enabled" to "true"))
        val snooze = AlarmSession(id = "snooze", alarmId = alarm.id, label = alarm.label,
            message = "", occurrenceAt = now.toEpochMilli(), sequenceDate = date.minusDays(1).toString(), values = emptyMap(),
            status = SessionStatus.SNOOZED, wakeAt = Instant.parse("2026-11-22T00:07:00Z").toEpochMilli())
        val preview = snooze.copy(id = "preview", preview = true, wakeAt = now.plusSeconds(1).toEpochMilli())
        val runtime = RuntimeState(sessions = listOf(snooze, preview))
        val state = AppState(alarms = listOf(alarm))

        val page = upcomingPage(state, runtime, now, ZoneOffset.UTC)
        assertEquals(listOf(date.minusDays(1), date), page.days.map { it.date })
        val preAlarm = page.days.first().groups.single().first
        assertEquals("Pre-alarm", preAlarm.detail)
        assertEquals(alarm.label to preAlarm, nextUpcomingAlarm(state, runtime, now))
        assertEquals(
            "Snoozed",
            nextUpcomingAlarm(state, runtime.copy(usedOnceAlarmIds = setOf(alarm.id)), now)?.second?.detail,
        )
        assertEquals(3, page.days.last().groups.single().count)
        val rings = upcomingRings(state, runtime, now, ZoneOffset.UTC, date, alarm.id)
        assertEquals(listOf(null, "Snoozed", "Post-alarm"), rings.map { it.detail })

        val skipped = state.copy(skips = listOf(Recurrence.skipDate(alarm, date, now)))
        val remaining = upcomingPage(skipped, RuntimeState(), now, ZoneOffset.UTC)
        assertEquals(emptyList<UpcomingDay>(), remaining.days)
    }
}
