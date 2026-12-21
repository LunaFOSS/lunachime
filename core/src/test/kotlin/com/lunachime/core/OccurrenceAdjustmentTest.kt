package com.lunachime.core

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

class OccurrenceAdjustmentTest {
    @Test fun `move later replaces both crossed and coincident Cron rings`() {
        val from = at("2026-11-24T08:00:00Z")
        val to = at("2026-11-24T09:00:00Z")
        val day = LocalDate.parse("2026-11-24")
        val alarm = Alarm(schedule = Schedule(type = ScheduleType.CRON, cronExpression = "0,30 8,9 * * *", zoneId = "UTC"),
            occurrenceAdjustments = listOf(OccurrenceAdjustment(from, to, day)))
        val after = from.minusMillis(1)
        assertEquals(listOf(to, at("2026-11-24T09:30:00Z"), at("2026-11-25T08:00:00Z")),
            Recurrence.nextOccurrences(alarm, after, 3).map { it.at })
        assertEquals(emptyList<Occurrence>(), Recurrence.nextOccurrences(alarm, after, 3, before = to))
        val skip = Recurrence.skipNext(alarm, after)!!
        assertEquals(at("2026-11-24T09:30:00Z"), Recurrence.nextOccurrence(alarm, after, listOf(skip))?.at)
    }

    @Test fun `earlier and later adjustments stay in order across a daylight saving gap`() {
        val day = LocalDate.parse("2026-03-08")
        val early = OccurrenceAdjustment(at("2026-03-08T05:30:00Z"), at("2026-03-08T05:20:00Z"), day)
        val late = OccurrenceAdjustment(at("2026-03-08T06:30:00Z"), at("2026-03-08T07:20:00Z"), day)
        val alarm = Alarm(schedule = Schedule(type = ScheduleType.CRON, cronExpression = "0,30 0-3 * * *", zoneId = "America/New_York"),
            occurrenceAdjustments = listOf(early, late))
        assertEquals(listOf(early.targetAt, at("2026-03-08T06:00:00Z"), late.targetAt, at("2026-03-08T07:30:00Z")),
            Recurrence.nextOccurrences(alarm, at("2026-03-08T05:15:00Z"), 4).map { it.at })
    }

    @Test fun `adjusted Once follows a new alarm zone and still has one ring`() {
        val day = LocalDate.parse("2026-11-24")
        val adjustment = OccurrenceAdjustment(at("2026-11-24T13:00:00Z"), at("2026-11-24T14:00:00Z"), day, "America/New_York")
        val schedule = Schedule(type = ScheduleType.ONCE, oneTimeDate = day, time = java.time.LocalTime.of(8, 0), zoneId = "America/Los_Angeles")
        val alarm = Alarm(schedule = schedule, occurrenceAdjustments = listOf(adjustment))

        assertEquals(listOf(at("2026-11-24T17:00:00Z")), Recurrence.nextOccurrences(alarm, at("2026-11-24T00:00:00Z"), 2).map { it.at })
    }

    @Test fun `extra ring outside a weekly schedule does not move any scheduled rings`() {
        val first = at("2026-12-01T07:00:00Z")
        val extra = at("2026-12-02T08:00:00Z")
        val following = at("2026-12-08T07:00:00Z")
        val alarm = Alarm(schedule = Schedule(type = ScheduleType.WEEKLY, zoneId = "UTC",
            days = setOf(java.time.DayOfWeek.TUESDAY)), extraOccurrences = listOf(extra))

        val rings = Recurrence.nextOccurrences(alarm, first.minusMillis(1), 3)
        assertEquals(listOf(first, extra, following), rings.map { it.at })
        assertEquals(listOf(false, true, false), rings.map { it.isExtra })
        assertEquals(listOf(first), Recurrence.nextOccurrences(alarm, first.minusMillis(1), 3, before = extra).map { it.at })
        val skip = Recurrence.skipNext(alarm, first)!!
        assertEquals(following, Recurrence.nextOccurrence(alarm, first, listOf(skip))?.at)
    }

    @Test fun `a sequence skip and crossed time adjustment leave an independent extra ring intact`() {
        val now = at("2026-12-01T07:30:00Z")
        val extra = at("2026-12-01T08:45:00Z")
        val day = LocalDate.parse("2026-12-01")
        val alarm = Alarm(schedule = Schedule(type = ScheduleType.CRON, cronExpression = "0,30 8 * * *", zoneId = "UTC"),
            occurrenceAdjustments = listOf(OccurrenceAdjustment(at("2026-12-01T08:00:00Z"), at("2026-12-01T09:00:00Z"), day)),
            extraOccurrences = listOf(extra))

        assertEquals(extra, Recurrence.nextOccurrence(alarm, now)?.at)
        val remainder = Recurrence.skipRemainder(alarm, now)
        assertEquals(extra, Recurrence.nextOccurrence(alarm, now, listOf(remainder))?.at)
        val allDay = Recurrence.skipDate(alarm, day, now)
        assertEquals(at("2026-12-02T08:00:00Z"), Recurrence.nextOccurrence(alarm, now, listOf(allDay))?.at)
    }

    private fun at(value: String) = Instant.parse(value)
}
