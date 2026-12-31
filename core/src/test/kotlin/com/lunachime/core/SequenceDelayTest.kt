package com.lunachime.core

import org.junit.Assert.*
import org.junit.Test
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset

class SequenceDelayTest {
    private val day = LocalDate.parse("2026-12-31")
    private fun at(hour: Int, minute: Int = 0, days: Long = 0) =
        day.plusDays(days).atTime(hour, minute).toInstant(ZoneOffset.UTC)

    @Test fun `dense cron suffix keeps every ring and respects exclusive query bounds`() {
        val alarm = Alarm(
            schedule = Schedule(type = ScheduleType.CRON, cronExpression = "* 7,8 * * *\n30 7 * * *", zoneId = "UTC"),
            sequenceDelays = listOf(SequenceDelay(day, at(7), 120, "UTC", at(10, 59))),
            extraOccurrences = listOf(at(8, 15)),
        )
        for (now in listOf(at(23, days = -1), at(3))) {
            val rings = Recurrence.nextOccurrences(alarm, now, 122)
            assertTrue(rings.first().isExtra)
            assertEquals(at(8, 15), rings.first().at)
            assertEquals((0L..119L).map { at(9).plusSeconds(it * 60) }, rings.drop(1).dropLast(1).map { it.at })
            assertEquals(at(7, days = 1), rings.last().at)
        }
        assertEquals(listOf(at(9), at(9, 1)), Recurrence.nextOccurrences(alarm, at(8, 59), 5, before = at(9, 2)).map { it.at })
        assertEquals(at(10, 59), Recurrence.nextOccurrence(alarm, at(10, 59).minusMillis(1))?.at)
    }

    @Test fun `successive delays move only the remaining overnight window and keep its original skip identity`() {
        val alarm = Alarm(
            schedule = Schedule(
                type = ScheduleType.INTERVAL, time = LocalTime.of(23, 0), endTime = LocalTime.of(0, 30),
                intervalMinutes = 30, days = DayOfWeek.entries.toSet(), zoneId = "UTC",
            ),
            sequenceDelays = listOf(
                SequenceDelay(day, at(23, 30), 120, "UTC", at(2, 30, 1)),
                SequenceDelay(day, at(2, days = 1), 15, "UTC", at(2, 45, 1)),
            ),
        )
        val rings = Recurrence.nextOccurrences(alarm, at(22), 5)
        assertEquals(listOf(at(23), at(1, 30, 1), at(2, 15, 1), at(2, 45, 1), at(23, days = 1)), rings.map { it.at })
        assertTrue(rings.take(4).all { it.sequenceDate == day })
        val during = at(1, 45, 1)
        assertEquals(at(2, 15, 1), Recurrence.nextOccurrence(alarm, during)?.at)
        val skip = Recurrence.skipRemainder(alarm, during)
        assertEquals(day, skip.date)
        assertEquals(at(23, days = 1), Recurrence.nextOccurrence(alarm, during, listOf(skip))?.at)
    }

    @Test fun `day skips follow the delayed calendar date while cron sequence skips follow the start date`() {
        val alarm = Alarm(
            schedule = Schedule(type = ScheduleType.CRON, cronExpression = "0,30 23 * * *", zoneId = "UTC"),
            sequenceDelays = listOf(SequenceDelay(day, at(23), 120, "UTC", at(1, 30, 1))),
        )
        val skip = Recurrence.skipDate(alarm, day, at(10))
        assertEquals(at(1, days = 1), Recurrence.nextOccurrence(alarm, at(21), listOf(skip))?.at)
        assertEquals(at(23, days = 2), Recurrence.nextOccurrence(alarm, at(21), listOf(skip.copy(date = day.plusDays(1))))?.at)
        val remainder = Recurrence.skipRemainder(alarm, at(1, 10, 1))
        assertEquals(at(23, days = 1), Recurrence.nextOccurrence(alarm, at(1, 10, 1), listOf(remainder))?.at)
    }

    @Test fun `travel across a short day preserves the next interval even when shifted windows interleave`() {
        val date = LocalDate.parse("2026-03-07")
        val delay = SequenceDelay(date, Instant.parse("2026-03-07T07:00:00Z"), 1395, "UTC", Instant.parse("2026-03-08T06:45:00Z"))
        val alarm = Alarm(
            schedule = Schedule(
                type = ScheduleType.INTERVAL, time = LocalTime.of(7, 0), endTime = LocalTime.of(7, 30),
                intervalMinutes = 30, days = DayOfWeek.entries.toSet(), startDate = date, zoneId = "America/New_York",
            ),
            sequenceDelays = listOf(delay),
        )
        val after = Instant.parse("2026-03-08T10:00:00Z")
        val times = (0L..3L).map { after.plusSeconds(3600 + it * 900) }
        assertEquals(times, Recurrence.nextOccurrences(alarm, after, 4).map { it.at })
        var cursor = after
        for (time in times) {
            assertEquals(time, Recurrence.nextOccurrence(alarm, cursor)?.at)
            cursor = time
        }
    }

    @Test fun `delay adds elapsed minutes after daylight saving resolution and deduplication`() {
        val spring = LocalDate.parse("2026-03-08")
        val first = Instant.parse("2026-03-08T06:30:00Z")
        val alarm = Alarm(
            schedule = Schedule(type = ScheduleType.CRON, cronExpression = "30 1-3 * * *", zoneId = "America/New_York", endDate = spring),
            sequenceDelays = listOf(SequenceDelay(spring, first, 60, "America/New_York", first.plusSeconds(7200))),
        )
        assertEquals(listOf(first.plusSeconds(3600), first.plusSeconds(7200)),
            Recurrence.nextOccurrences(alarm, first, 3).map { it.at })
        assertEquals(first.plusSeconds(7200), Recurrence.nextOccurrence(alarm, first.plusSeconds(5400))?.at)
    }
}
