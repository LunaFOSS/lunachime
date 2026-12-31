package com.lunachime.core

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.Month
import java.time.ZoneId
import java.util.Locale
import java.util.TreeMap

const val MAX_CRON_EXPRESSIONS = 32
const val MAX_CRON_EXPRESSION_LENGTH = 512
const val MAX_CRON_SCHEDULE_LENGTH = MAX_CRON_EXPRESSIONS * (MAX_CRON_EXPRESSION_LENGTH + 2)
private const val CRON_FIELD_COUNT_ERROR = "Enter five cron fields (minute, hour, day, month, weekday)"

fun Schedule.cronSummary(): String {
    val expressions = cronExpression.lineSequence().filter(String::isNotBlank).toList()
    return when (expressions.size) {
        0 -> "No expression"
        1 -> expressions.single().trim()
        else -> "${expressions.size} expressions"
    }
}

enum class CronField(val label: String, val min: Int, val max: Int) {
    MINUTE("Minute", 0, 59),
    HOUR("Hour", 0, 23),
    DAY_OF_MONTH("Day of month", 1, 31),
    MONTH("Month", 1, 12),
    WEEKDAY("Weekday", 0, 6);

    fun parseValues(input: String): Set<Int> {
        val bounds = min..(if (this == WEEKDAY) 7 else max)
        val names = when (this) {
            MONTH -> monthNames
            WEEKDAY -> weekdayNames
            else -> emptyMap()
        }
        fun invalid(): Nothing = throw IllegalArgumentException("Invalid cron ${label.lowercase(Locale.ROOT)} (${bounds.first}–${bounds.last})")
        fun number(value: String): Int = (names[value] ?: value.toIntOrNull())
            ?.takeIf { it in bounds } ?: invalid()

        val values = sortedSetOf<Int>()
        for (part in input.trim().uppercase(Locale.ROOT).split(',')) {
            val (first, last, stepText) = term.matchEntire(part)?.destructured ?: invalid()
            val step = if (stepText.isEmpty()) 1 else stepText.toIntOrNull()?.takeIf { it > 0 } ?: invalid()
            val range = when {
                first == "*" && last.isEmpty() -> bounds
                first == "*" -> invalid()
                last.isNotEmpty() -> {
                    val start = number(first)
                    val end = number(last).let { if (this == WEEKDAY && it == 0 && start > 0) 7 else it }
                    if (end < start) invalid()
                    start..end
                }
                stepText.isNotEmpty() -> invalid()
                else -> number(first).let { it..it }
            }
            for (value in range step step) values.add(if (this == WEEKDAY) value % 7 else value)
        }
        return values
    }

    companion object {
        private val term = Regex("""(\*|[0-9]+|[A-Z]{3})(?:-([0-9]+|[A-Z]{3}))?(?:/([0-9]+))?""")
        private val monthNames = "JAN FEB MAR APR MAY JUN JUL AUG SEP OCT NOV DEC".split(' ')
            .withIndex().associate { (index, name) -> name to index + 1 }
        private val weekdayNames = "SUN MON TUE WED THU FRI SAT".split(' ')
            .withIndex().associate { (index, name) -> name to index }
    }
}

private class CronPattern private constructor(
    val minutesOfDay: IntArray,
    val months: Set<Int>,
    private val daysOfMonth: Set<Int>,
    private val daysOfWeek: Set<Int>,
    private val eitherDay: Boolean,
) {
    fun matchesDay(date: LocalDate): Boolean {
        val monthDay = date.dayOfMonth in daysOfMonth
        val weekDay = date.dayOfWeek.value % 7 in daysOfWeek
        return if (eitherDay) monthDay || weekDay else monthDay && weekDay
    }

    companion object {
        private val whitespace = Regex("[ \\t]+")

        fun parseAll(scheduleText: String): List<CronPattern> {
            require(scheduleText.length <= MAX_CRON_SCHEDULE_LENGTH) {
                "Cron schedule exceeds $MAX_CRON_SCHEDULE_LENGTH characters"
            }
            val expressions = scheduleText.lineSequence().withIndex()
                .filter { it.value.isNotBlank() }
                .take(MAX_CRON_EXPRESSIONS + 1)
                .toList()
            require(expressions.isNotEmpty()) { CRON_FIELD_COUNT_ERROR }
            require(expressions.size <= MAX_CRON_EXPRESSIONS) { "Enter up to $MAX_CRON_EXPRESSIONS cron expressions" }

            val patterns = linkedMapOf<String, CronPattern>()
            for ((lineIndex, expression) in expressions) {
                if (expression in patterns) continue
                try {
                    patterns[expression] = parse(expression)
                } catch (error: IllegalArgumentException) {
                    if (expressions.size == 1 && lineIndex == 0) throw error
                    throw IllegalArgumentException("Cron expression ${lineIndex + 1} · ${error.message}", error)
                }
            }
            return patterns.values.toList()
        }

        private fun parse(expression: String): CronPattern {
            require(expression.length <= MAX_CRON_EXPRESSION_LENGTH) { "Cron expression exceeds $MAX_CRON_EXPRESSION_LENGTH characters" }
            val parts = expression.trim().split(whitespace)
            require(parts.size == 5) { CRON_FIELD_COUNT_ERROR }
            val (minutes, hours, days, months, weekdays) = CronField.entries.map { it.parseValues(parts[it.ordinal]) }

            // A leading wildcard, including */step, makes the two day fields conjunctive.
            val eitherDay = !parts[2].startsWith('*') && !parts[4].startsWith('*')
            require(eitherDay || months.any { Month.of(it).maxLength() >= days.first() }) {
                "Cron day does not occur in the selected months"
            }
            val slots = IntArray(hours.size * minutes.size)
            var index = 0
            for (hour in hours) {
                for (minute in minutes) slots[index++] = hour * 60 + minute
            }
            return CronPattern(slots, months, days, weekdays, eitherDay)
        }

    }
}

internal fun cronValidationError(scheduleText: String): String? = try {
    CronPattern.parseAll(scheduleText)
    null
} catch (error: IllegalArgumentException) {
    error.message ?: "Invalid cron expression"
}

internal fun nextCronOccurrences(
    alarm: Alarm,
    zone: ZoneId,
    after: Instant,
    limit: Int,
    skips: List<AlarmSkip>,
    before: Instant?,
    delays: Map<LocalDate, List<SequenceDelay>>,
): List<Occurrence> {
    val schedule = alarm.schedule
    val patterns = try {
        CronPattern.parseAll(schedule.cronExpression)
    } catch (_: IllegalArgumentException) {
        return emptyList()
    }
    val patternsByMonth = Array(12) { index -> patterns.filter { (index + 1) in it.months } }
    val earliestLocal = earliestCronLocalTime(delays.searchAfter(after, zone), zone)
    val firstDate = earliestLocal.toLocalDate()
    var date = schedule.startDate?.coerceAtLeast(firstDate) ?: firstDate
    // Gregorian dates and weekdays repeat every 400 years. This also caps a search through skipped dates.
    val horizon = if (date.year > LocalDate.MAX.year - 400) LocalDate.MAX else date.plusYears(400)
    val lastDate = schedule.endDate?.coerceAtMost(horizon) ?: horizon
    val skippedInstants = mutableSetOf<Instant>()
    val skippedDates = mutableSetOf<LocalDate>()
    val remainders = mutableMapOf<LocalDate, Instant>()
    for (skip in skips) {
        when (skip.kind) {
            SkipKind.OCCURRENCE -> skip.at?.let(skippedInstants::add)
            SkipKind.DATE -> skip.date?.let(skippedDates::add)
            SkipKind.REMAINDER -> skip.date?.let { day ->
                val from = skip.at ?: Instant.MIN
                remainders[day] = minOf(from, remainders[day] ?: from)
            }
        }
    }

    val result = TreeMap<Instant, Occurrence>()
    while (date <= lastDate) {
        val dayStart = date.atStartOfDay(zone).toInstant()
        if (before != null && dayStart >= before) break
        if (result.size == limit && dayStart >= result.lastKey()) break
        val monthPatterns = patternsByMonth[date.monthValue - 1]
        if (monthPatterns.isEmpty()) {
            val monthEnd = date.withDayOfMonth(date.lengthOfMonth())
            if (monthEnd >= lastDate) break
            date = monthEnd.plusDays(1)
            continue
        }
        val remainderFrom = remainders[date]
        if (remainderFrom == null || dayStart < remainderFrom) {
            val dayDelays = delays[date].orEmpty()
            val startMinute = if (date == firstDate) earliestLocal.hour * 60 + earliestLocal.minute else 0
            // A civil slot shifted by a gap may land on the next calendar day.
            val firstMinute = if (dayDelays.isEmpty() && date in skippedDates && date < LocalDate.MAX) {
                val nextMidnight = date.plusDays(1).atStartOfDay(zone).toInstant()
                val local = earliestCronLocalTime(nextMidnight, zone)
                if (local.toLocalDate() > date) 1440 else maxOf(startMinute, local.hour * 60 + local.minute)
            } else startMinute
            for (pattern in monthPatterns) {
                if (!pattern.matchesDay(date)) continue
                val slots = pattern.minutesOfDay
                val index = slots.binarySearch(firstMinute).let { if (it < 0) -it - 1 else it }
                for (slotIndex in index until slots.size) {
                    val minute = slots[slotIndex]
                    val local = date.atTime(minute / 60, minute % 60)
                    val zoned = local.atZone(zone)
                    val at = dayDelays.shift(zoned.toInstant())
                    // During a gap, later civil slots can resolve to earlier instants than this one.
                    val earliestRemaining = if (zoned.toLocalDateTime() == local) at else dayDelays.shift(zone.rules.getTransition(local).instant)
                    if (before != null && earliestRemaining >= before) break
                    if (result.size == limit && earliestRemaining >= result.lastKey()) break
                    if (remainderFrom != null && earliestRemaining >= remainderFrom) break
                    if (at <= after || (before != null && at >= before) || at in skippedInstants ||
                        (skippedDates.isNotEmpty() && at.atZone(zone).toLocalDate() in skippedDates) ||
                        (remainderFrom != null && at >= remainderFrom)
                    ) continue
                    result.putIfAbsent(at, Occurrence(alarm.id, at, date))
                    if (result.size > limit) result.pollLastEntry()
                }
            }
        }
        if (date == lastDate) break
        date = date.plusDays(1)
    }
    return result.values.toList()
}

private fun earliestCronLocalTime(after: Instant, zone: ZoneId): LocalDateTime {
    val rules = zone.rules
    val transition = rules.previousTransition(after.plusNanos(1))
    // While shifted times from the previous gap can still ring, search from the old offset.
    val offset = if (transition != null && transition.isGap && after < transition.instant.plus(transition.duration)) {
        transition.offsetBefore
    } else rules.getOffset(after)
    return LocalDateTime.ofInstant(after, offset)
}
