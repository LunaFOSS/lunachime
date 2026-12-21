package com.lunachime.core

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class RecurrenceTest {
    private fun instant(value: String) = Instant.parse(value)
    private fun alarm(schedule: Schedule) = Alarm(id = "alarm", schedule = schedule)
    private fun interval() = Schedule(
        type = ScheduleType.INTERVAL,
        time = LocalTime.of(7, 0), endTime = LocalTime.of(8, 0), intervalMinutes = 10,
        days = setOf(DayOfWeek.MONDAY), zoneId = "UTC",
    )
    private fun alternatingWeekdays() = Schedule(
        type = ScheduleType.WEEKLY,
        time = LocalTime.of(7, 0), days = setOf(DayOfWeek.TUESDAY, DayOfWeek.SUNDAY),
        anchorDate = LocalDate.parse("2026-12-29"), zoneId = "UTC", everyNWeeks = 2,
    )

    @Test fun `new alarm starts at the next local minute including midnight rollover`() {
        val zone = ZoneId.of("America/New_York")
        val afternoon = Schedule.forNewAlarm(instant("2026-11-22T20:35:32Z"), zone)
        assertEquals(ScheduleType.ONCE, afternoon.type)
        assertEquals(LocalDate.parse("2026-11-22"), afternoon.oneTimeDate)
        assertEquals(LocalTime.of(15, 36), afternoon.time)
        assertEquals("", afternoon.zoneId)

        val midnight = Schedule.forNewAlarm(instant("2026-11-23T04:59:45Z"), zone)
        assertEquals(LocalDate.parse("2026-11-23"), midnight.oneTimeDate)
        assertEquals(LocalTime.MIDNIGHT, midnight.time)
    }

    @Test fun `new alarm time remains in the future across daylight saving transitions`() {
        val zone = ZoneId.of("America/New_York")
        val beforeGap = instant("2026-03-08T06:59:30Z")
        val spring = Schedule.forNewAlarm(beforeGap, zone).copy(zoneId = zone.id)
        assertEquals(LocalTime.of(3, 0), spring.time)
        assertEquals(instant("2026-03-08T07:00:00Z"), Recurrence.nextOccurrence(alarm(spring), beforeGap)?.at)

        val repeatedHour = instant("2026-11-01T06:15:30Z")
        val autumn = Schedule.forNewAlarm(repeatedHour, zone).copy(zoneId = zone.id)
        assertEquals(LocalTime.of(2, 0), autumn.time)
        assertEquals(instant("2026-11-01T07:00:00Z"), Recurrence.nextOccurrence(alarm(autumn), repeatedHour)?.at)
    }

    @Test fun `interval includes both endpoints and advances to next selected day`() {
        val occurrences = Recurrence.nextOccurrences(alarm(interval()), instant("2026-11-02T06:59:00Z"), 8)
        assertEquals((0..6).map { instant("2026-11-02T07:00:00Z").plusSeconds(it * 600L) } + instant("2026-11-09T07:00:00Z"), occurrences.map { it.at })
    }

    @Test fun `after is exclusive and seconds are not rounded backwards`() {
        val next = Recurrence.nextOccurrence(alarm(interval()), instant("2026-11-02T07:00:00Z"))!!
        assertEquals(instant("2026-11-02T07:10:00Z"), next.at)
    }

    @Test fun `skipping next occurrence leaves following slot intact`() {
        val alarm = alarm(interval())
        val now = instant("2026-11-02T07:01:00Z")
        val skip = Recurrence.skipNext(alarm, now)!!
        val next = Recurrence.nextOccurrence(alarm, now, listOf(skip))!!
        assertEquals(instant("2026-11-02T07:20:00Z"), next.at)
    }

    @Test fun `remainder skips only the started sequence`() {
        val alarm = alarm(interval())
        val now = instant("2026-11-02T07:21:00Z")
        val skip = Recurrence.skipRemainder(alarm, now)
        assertEquals(instant("2026-11-09T07:00:00Z"), Recurrence.nextOccurrence(alarm, now, listOf(skip))!!.at)
        val before = Recurrence.nextOccurrences(alarm, instant("2026-11-02T06:59:00Z"), 4, listOf(skip))
        assertEquals(listOf("07:00", "07:10", "07:20", "07:00"), before.map { it.at.atZone(ZoneId.of("UTC")).toLocalTime().toString() })
    }

    @Test fun `skip tomorrow suppresses all occurrences on calendar day`() {
        val alarm = alarm(interval().copy(days = DayOfWeek.entries.toSet()))
        val now = instant("2026-11-01T09:00:00Z")
        val skip = Recurrence.skipDate(alarm, LocalDate.parse("2026-11-02"), now)
        assertEquals(instant("2026-11-03T07:00:00Z"), Recurrence.nextOccurrence(alarm, now, listOf(skip))!!.at)
    }

    @Test fun `overnight window retains start day identity after midnight`() {
        val alarm = alarm(interval().copy(time = LocalTime.of(23, 0), endTime = LocalTime.of(1, 0), intervalMinutes = 30))
        val next = Recurrence.nextOccurrence(alarm, instant("2026-11-03T00:05:00Z"))!!
        assertEquals(instant("2026-11-03T00:30:00Z"), next.at)
        assertEquals(LocalDate.parse("2026-11-02"), next.sequenceDate)
        val skip = Recurrence.skipRemainder(alarm, instant("2026-11-03T00:05:00Z"))
        assertEquals(LocalDate.parse("2026-11-02"), skip.date)
        assertEquals(instant("2026-11-09T23:00:00Z"), Recurrence.nextOccurrence(alarm, instant("2026-11-03T00:05:00Z"), listOf(skip))!!.at)
    }

    @Test fun `calendar day skip in overnight window keeps next calendar day slots`() {
        val alarm = alarm(interval().copy(time = LocalTime.of(23, 0), endTime = LocalTime.of(1, 0), intervalMinutes = 30))
        val skip = Recurrence.skipDate(alarm, LocalDate.parse("2026-11-02"))
        val next = Recurrence.nextOccurrence(alarm, instant("2026-11-02T22:00:00Z"), listOf(skip))!!
        assertEquals(instant("2026-11-03T00:00:00Z"), next.at)
        assertEquals(LocalDate.parse("2026-11-02"), next.sequenceDate)
    }

    @Test fun `daily civil time survives daylight saving spring transition`() {
        val alarm = alarm(Schedule(type = ScheduleType.DAILY, time = LocalTime.of(7, 0), zoneId = "America/New_York"))
        val next = Recurrence.nextOccurrences(alarm, instant("2026-03-07T11:00:00Z"), 3)
        assertEquals(listOf("2026-03-07T12:00:00Z", "2026-03-08T11:00:00Z", "2026-03-09T11:00:00Z").map(::instant), next.map { it.at })
    }

    @Test fun `nonexistent civil time moves forward by daylight saving gap`() {
        val alarm = alarm(Schedule(type = ScheduleType.ONCE, oneTimeDate = LocalDate.parse("2026-03-08"), time = LocalTime.of(2, 30), zoneId = "America/New_York"))
        assertEquals(instant("2026-03-08T07:30:00Z"), Recurrence.nextOccurrence(alarm, instant("2026-03-08T00:00:00Z"))!!.at)
    }

    @Test fun `spring interval deduplicates converging wall time slots`() {
        val alarm = alarm(interval().copy(time = LocalTime.of(1, 30), endTime = LocalTime.of(3, 30), intervalMinutes = 30, days = setOf(DayOfWeek.SUNDAY), zoneId = "America/New_York"))
        val next = Recurrence.nextOccurrences(alarm, instant("2026-03-08T00:00:00Z"), 4)
        assertEquals(listOf("2026-03-08T06:30:00Z", "2026-03-08T07:00:00Z", "2026-03-08T07:30:00Z", "2026-03-15T05:30:00Z").map(::instant), next.map { it.at })
    }

    @Test fun `autumn repeated hour rings only at first offset`() {
        val alarm = alarm(Schedule(type = ScheduleType.DAILY, time = LocalTime.of(1, 30), zoneId = "America/New_York"))
        val next = Recurrence.nextOccurrences(alarm, instant("2026-11-01T04:00:00Z"), 2)
        assertEquals(listOf("2026-11-01T05:30:00Z", "2026-11-02T06:30:00Z").map(::instant), next.map { it.at })
    }

    @Test fun `explicit distant date is not limited by rolling search horizon`() {
        val alarm = alarm(Schedule(type = ScheduleType.DATES, dates = setOf(LocalDate.parse("2099-01-01")), time = LocalTime.NOON, zoneId = "UTC"))
        assertEquals(instant("2099-01-01T12:00:00Z"), Recurrence.nextOccurrence(alarm, instant("2026-01-01T00:00:00Z"))!!.at)
    }

    @Test fun `countdown is absolute across time zones`() {
        val target = instant("2026-11-01T14:00:00Z")
        val alarm = alarm(Schedule(type = ScheduleType.COUNTDOWN, countdownAt = target, zoneId = "Asia/Tokyo"))
        assertEquals(target, Recurrence.nextOccurrence(alarm, target.minusSeconds(1))!!.at)
        assertNull(Recurrence.nextOccurrence(alarm, target))
    }

    @Test fun `daily interval follows anchor and date limits`() {
        val schedule = Schedule(type = ScheduleType.DAILY, time = LocalTime.NOON, everyNDays = 3, anchorDate = LocalDate.parse("2026-11-01"), startDate = LocalDate.parse("2026-11-03"), endDate = LocalDate.parse("2026-11-08"), zoneId = "UTC")
        val next = Recurrence.nextOccurrences(alarm(schedule), instant("2026-11-01T00:00:00Z"), 5)
        assertEquals(listOf("2026-11-04T12:00:00Z", "2026-11-07T12:00:00Z").map(::instant), next.map { it.at })
    }

    @Test fun `selected weekdays share an alternate week across the calendar year`() {
        val schedule = alternatingWeekdays()
        assertEquals(LocalDate.parse("2026-12-28"), schedule.weeklyAnchorStart())
        val next = Recurrence.nextOccurrences(alarm(schedule), instant("2026-12-14T00:00:00Z"), 4)
        assertEquals(
            listOf("2026-12-29T07:00:00Z", "2027-01-03T07:00:00Z", "2027-01-12T07:00:00Z", "2027-01-17T07:00:00Z").map(::instant),
            next.map { it.at },
        )
    }

    @Test fun `date bounds and skips leave the active week cadence intact`() {
        val schedule = alternatingWeekdays().copy(startDate = LocalDate.parse("2026-12-31"), endDate = LocalDate.parse("2027-01-12"))
        val alarm = alarm(schedule)
        val beforeStart = instant("2026-12-28T00:00:00Z")
        val sunday = instant("2027-01-03T07:00:00Z")
        val last = instant("2027-01-12T07:00:00Z")
        assertEquals(listOf(sunday, last), Recurrence.nextOccurrences(alarm, beforeStart, 5).map { it.at })
        assertEquals(listOf(sunday), Recurrence.nextOccurrences(alarm, beforeStart, 5, before = last).map { it.at })
        val skip = Recurrence.skipNext(alarm, beforeStart)!!
        assertEquals(last, Recurrence.nextOccurrence(alarm, beforeStart, listOf(skip))!!.at)
        assertEquals(last, Recurrence.nextOccurrence(alarm, sunday)!!.at)
        assertNull(Recurrence.nextOccurrence(alarm, last))
    }

    @Test fun `weekly cadence follows local dates across the daylight saving gap`() {
        val schedule = alternatingWeekdays().copy(
            anchorDate = LocalDate.parse("2026-03-03"), time = LocalTime.of(2, 30), zoneId = "America/New_York",
        )
        val next = Recurrence.nextOccurrences(alarm(schedule), instant("2026-03-07T00:00:00Z"), 3)
        assertEquals(listOf("2026-03-08T07:30:00Z", "2026-03-17T06:30:00Z", "2026-03-22T06:30:00Z").map(::instant), next.map { it.at })
    }

    @Test fun `ordinary weekly schedules ignore the anchor and continue to run each week`() {
        val schedule = alternatingWeekdays().copy(everyNWeeks = Schedule().everyNWeeks)
        val next = Recurrence.nextOccurrences(alarm(schedule), instant("2026-12-14T00:00:00Z"), 4)
        assertEquals(
            listOf("2026-12-15T07:00:00Z", "2026-12-20T07:00:00Z", "2026-12-22T07:00:00Z", "2026-12-27T07:00:00Z").map(::instant),
            next.map { it.at },
        )
    }

    @Test fun `weekly cadence validates its range`() {
        val schedule = alternatingWeekdays()
        for (invalid in listOf(0, MAX_WEEK_INTERVAL + 1)) {
            val invalidSchedule = schedule.copy(everyNWeeks = invalid)
            assertTrue(Recurrence.validate(invalidSchedule).isNotEmpty())
            assertNull(Recurrence.nextOccurrence(alarm(invalidSchedule), Instant.EPOCH))
            val daily = invalidSchedule.copy(type = ScheduleType.DAILY)
            assertTrue(Recurrence.validate(daily).isNotEmpty())
            assertEquals(instant("2026-12-29T07:00:00Z"), Recurrence.nextOccurrence(alarm(daily), instant("2026-12-29T00:00:00Z"))!!.at)
        }
        val maximum = schedule.copy(days = setOf(DayOfWeek.TUESDAY), everyNWeeks = MAX_WEEK_INTERVAL)
        val first = instant("2026-12-29T07:00:00Z")
        assertTrue(Recurrence.validate(maximum).isEmpty())
        assertEquals(first.plusSeconds(MAX_WEEK_INTERVAL * 7L * 86_400), Recurrence.nextOccurrence(alarm(maximum), first)!!.at)
    }

    @Test fun `disabled alarm and empty weekday set yield no occurrence`() {
        assertTrue(Recurrence.nextOccurrences(alarm(interval()).copy(enabled = false), Instant.EPOCH).isEmpty())
        assertTrue(Recurrence.nextOccurrences(alarm(interval().copy(days = emptySet())), Instant.EPOCH).isEmpty())
    }

    @Test fun `skip records never affect another alarm`() {
        val alarm = alarm(interval())
        val skip = AlarmSkip(alarmId = "other", kind = SkipKind.DATE, date = LocalDate.parse("2026-11-02"))
        assertEquals(instant("2026-11-02T07:00:00Z"), Recurrence.nextOccurrence(alarm, instant("2026-11-02T06:59:00Z"), listOf(skip))!!.at)
    }
}
