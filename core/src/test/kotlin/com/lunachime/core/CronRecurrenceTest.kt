package com.lunachime.core

import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class CronRecurrenceTest {
    private fun alarm(expression: String, zone: String = "UTC") =
        Alarm(id = "cron", schedule = Schedule(type = ScheduleType.CRON, cronExpression = expression, zoneId = zone))

    private fun times(alarm: Alarm, after: String, count: Int, skips: List<AlarmSkip> = emptyList()) =
        Recurrence.nextOccurrences(alarm, Instant.parse(after), count, skips).map { it.at.toString() }

    @Test fun `lists ranges steps and case insensitive names select minute slots`() {
        val alarm = alarm(" 5,15-45/15 6-7 * JAN,mar mOn-fRi ")
        assertTrue(Recurrence.validate(alarm.schedule).isEmpty())
        assertEquals(
            listOf("2026-01-05T06:30:00Z", "2026-01-05T06:45:00Z", "2026-01-05T07:05:00Z"),
            times(alarm, "2026-01-05T06:15:00Z", 3),
        )
        assertEquals(listOf("2026-03-02T06:05:00Z"), times(alarm, "2026-01-30T07:45:00Z", 1))
    }

    @Test fun `Sunday aliases converge into one occurrence and work at end of range`() {
        val alarm = alarm("0 8 * * Fri-Sun,0,7")
        assertEquals(
            listOf("2026-11-01T08:00:00Z", "2026-11-06T08:00:00Z"),
            times(alarm, "2026-10-31T08:00:00Z", 2),
        )
    }

    @Test fun `both restricted day fields match either day within the selected month`() {
        val alarm = alarm("0 9 12 feb FRI")
        assertEquals(
            listOf("2026-02-06T09:00:00Z", "2026-02-12T09:00:00Z", "2026-02-13T09:00:00Z"),
            times(alarm, "2026-01-01T00:00:00Z", 3),
        )
        assertEquals(listOf("2026-02-06T09:00:00Z"), times(alarm("0 9 31 feb FRI"), "2026-02-01T00:00:00Z", 1))
    }

    @Test fun `a stepped wildcard day field still limits the days that match`() {
        val alarm = alarm("0 9 */2 JAN MON")
        assertEquals(
            listOf("2026-01-05T09:00:00Z", "2026-01-19T09:00:00Z"),
            times(alarm, "2026-01-01T00:00:00Z", 2),
        )
    }

    @Test fun `leap day passes a century boundary and date limits are inclusive`() {
        val alarm = alarm("0 10 29 FEB *")
        assertEquals(listOf("2104-02-29T10:00:00Z"), times(alarm, "2096-02-29T10:00:00Z", 1))
        val leapDay = LocalDate.parse("2104-02-29")
        val bounded = alarm.copy(schedule = alarm.schedule.copy(startDate = leapDay, endDate = leapDay))
        assertEquals(listOf("2104-02-29T10:00:00Z"), times(bounded, "2026-01-01T00:00:00Z", 3))
        assertTrue(times(bounded, "2104-02-29T10:00:00Z", 1).isEmpty())
    }

    @Test fun `cron honors calendar date and occurrence skips in its own time zone`() {
        val alarm = alarm("*/20 8 * * MON-FRI", "Asia/Tokyo")
        val now = Instant.parse("2026-11-01T00:00:00Z")
        val daySkip = Recurrence.skipDate(alarm, LocalDate.parse("2026-11-02"), now)
        val slotSkip = Recurrence.skipNext(alarm, now, listOf(daySkip))!!
        assertEquals(Instant.parse("2026-11-02T23:00:00Z"), slotSkip.at)
        assertEquals(
            listOf("2026-11-02T23:20:00Z", "2026-11-02T23:40:00Z", "2026-11-03T23:00:00Z"),
            times(alarm, now.toString(), 3, listOf(daySkip, slotSkip)),
        )
    }

    @Test fun `cron remainder spans expressions and keeps the next day in the alarm time zone`() {
        val alarm = alarm("0,35 20 * * *\n45 20 * * *", "America/New_York")
        val now = Instant.parse("2026-11-25T01:35:00Z")
        val skip = Recurrence.skipRemainder(alarm, now)

        assertEquals(LocalDate.parse("2026-11-24"), skip.date)
        assertEquals(
            listOf("2026-11-25T01:00:00Z", "2026-11-26T01:00:00Z", "2026-11-26T01:35:00Z"),
            times(alarm, "2026-11-25T00:59:00Z", 3, listOf(skip)),
        )
    }

    @Test fun `spring gap slots remain chronological and deduplicated from inside the shifted hour`() {
        val alarm = alarm("0,20,30,40 2 * * *", "Australia/Lord_Howe")
        assertEquals(
            listOf("2026-10-03T15:30:00Z", "2026-10-03T15:40:00Z", "2026-10-03T15:50:00Z"),
            times(alarm, "2026-10-03T15:29:59.999Z", 3),
        )
        assertEquals(listOf("2026-10-03T15:40:00Z"), times(alarm, "2026-10-03T15:30:00Z", 1))
        assertEquals(listOf("2026-10-03T15:50:00Z"), times(alarm, "2026-10-03T15:49:59.999Z", 1))
    }

    @Test fun `skipped civil day shifts by a day while date skips use the ringing day`() {
        val nominalDate = LocalDate.parse("2011-12-30")
        val alarm = alarm("0 12 30 DEC *", "Pacific/Apia").let {
            it.copy(schedule = it.schedule.copy(startDate = nominalDate, endDate = nominalDate))
        }
        val after = Instant.parse("2011-12-30T21:59:59.999Z")
        val occurrence = Recurrence.nextOccurrence(alarm, after)!!
        assertEquals(Instant.parse("2011-12-30T22:00:00Z"), occurrence.at)
        assertEquals(nominalDate, occurrence.sequenceDate)
        assertNull(Recurrence.nextOccurrence(alarm, occurrence.at))
        val nominalDateSkip = Recurrence.skipDate(alarm, nominalDate, after)
        assertEquals(occurrence, Recurrence.nextOccurrence(alarm, after, listOf(nominalDateSkip)))
        val ringingDateSkip = Recurrence.skipDate(alarm, nominalDate.plusDays(1), after)
        assertNull(Recurrence.nextOccurrence(alarm, after, listOf(ringingDateSkip)))
    }

    @Test fun `repeated autumn hour rings only at the earlier offset`() {
        val alarm = alarm("30 1 * * *", "America/New_York")
        assertEquals(
            listOf("2026-11-01T05:30:00Z", "2026-11-02T06:30:00Z"),
            times(alarm, "2026-11-01T04:00:00Z", 2),
        )
        assertEquals(listOf("2026-11-02T06:30:00Z"), times(alarm, "2026-11-01T06:15:00Z", 1))
    }

    @Test fun `multiple rules merge in order with distinct slots and an exclusive boundary`() {
        val alarm = alarm("30 9 * * SAT,SUN\r\n\r\n0,30 7 * * MON-FRI\n0 7 * * FRI")
        assertTrue(Recurrence.validate(alarm.schedule).isEmpty())
        assertEquals("3 expressions", alarm.schedule.cronSummary())
        assertEquals(
            listOf("2026-11-06T07:00:00Z", "2026-11-06T07:30:00Z", "2026-11-07T09:30:00Z", "2026-11-08T09:30:00Z"),
            times(alarm, "2026-11-06T06:59:59.999Z", 4),
        )
        assertEquals(listOf("2026-11-06T07:30:00Z"), times(alarm, "2026-11-06T07:00:00Z", 1))
    }

    @Test fun `different rules deduplicate shifted slots and share skips and date bounds`() {
        val date = LocalDate.parse("2026-10-04")
        val alarm = alarm("20 2 * * *\n30 2 * * *\n0 2 * * *\n40 2 * * *", "Australia/Lord_Howe").let {
            it.copy(schedule = it.schedule.copy(startDate = date, endDate = date))
        }
        val after = Instant.parse("2026-10-03T15:29:59.999Z")
        assertEquals(
            listOf("2026-10-03T15:30:00Z", "2026-10-03T15:40:00Z", "2026-10-03T15:50:00Z"),
            times(alarm, after.toString(), 4),
        )
        val skip = Recurrence.skipNext(alarm, after)!!
        assertEquals(Instant.parse("2026-10-03T15:30:00Z"), skip.at)
        assertEquals(
            listOf("2026-10-03T15:40:00Z", "2026-10-03T15:50:00Z"),
            times(alarm, after.toString(), 4, listOf(skip)),
        )
    }

    @Test fun `validation identifies the failing row and limits the number of expressions`() {
        val invalid = alarm("0 9 * * *\n\n0 24 * * *")
        assertEquals("Cron expression 3 · Invalid cron hour (0–23)", Recurrence.validate(invalid.schedule).single())
        assertTrue(times(invalid, "2026-01-01T00:00:00Z", 1).isEmpty())

        val maxExpressions = alarm(List(MAX_CRON_EXPRESSIONS) { "0 9 * * *" }.joinToString("\n"))
        assertTrue(Recurrence.validate(maxExpressions.schedule).isEmpty())
        val tooMany = maxExpressions.schedule.copy(cronExpression = maxExpressions.schedule.cronExpression + "\n0 10 * * *")
        assertTrue(Recurrence.validate(tooMany).isNotEmpty())
        val tooLong = maxExpressions.schedule.copy(cronExpression = " ".repeat(MAX_CRON_SCHEDULE_LENGTH) + "0 9 * * *")
        assertTrue(Recurrence.validate(tooLong).isNotEmpty())
    }

    @Test fun `field controls can expand named ranges and canonical Sunday values`() {
        assertEquals(listOf(1, 3, 10), CronField.MONTH.parseValues("jan-mar/2,oct").toList())
        assertEquals(listOf(0, 1, 3, 5), CronField.WEEKDAY.parseValues("7,MON,WED-FRI/2").toList())
        assertEquals((0..6).toSet(), CronField.WEEKDAY.parseValues("*"))
    }

    @Test fun `invalid field ranges and impossible dates do not produce occurrences`() {
        val invalid = listOf("", "0 0 * * * *", "@reboot", "60 0 * * *", "*/0 0 * * *", "1, 0 * * *",
            "30-20 0 * * *", "0 24 * * *", "0 0 31 FEB *", "0 0 * * 8", "0 0 * * MONDAY", "0 0 * * ?",
            "0 ".repeat(260))
        for (expression in invalid) {
            val alarm = alarm(expression)
            assertTrue(expression, Recurrence.validate(alarm.schedule).isNotEmpty())
            assertTrue(expression, times(alarm, "2026-01-01T00:00:00Z", 1).isEmpty())
        }
    }
}
