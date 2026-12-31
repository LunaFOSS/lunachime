package com.lunachime.core

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.TreeMap

object Recurrence {
    fun nextOccurrences(
        alarm: Alarm,
        after: Instant,
        limit: Int = 1,
        skips: List<AlarmSkip> = emptyList(),
        before: Instant? = null,
    ): List<Occurrence> {
        if (!alarm.enabled || limit <= 0 || (before != null && after >= before)) return emptyList()
        val scheduled = adjustedOccurrences(alarm, after, limit, skips, before)
        if (alarm.extraOccurrences.isEmpty()) return scheduled
        val zone = runCatching { alarm.schedule.zone() }.getOrElse { return scheduled }
        val extras = alarm.extraOccurrences.asSequence()
            .filter { it > after && (before == null || it < before) }
            .map { Occurrence(alarm.id, it, it.atZone(zone).toLocalDate(), isExtra = true) }
            .filterNot { isSkipped(it, skips, zone) }
        return (scheduled.asSequence() + extras).sortedBy { it.at }.distinctBy { it.at }.take(limit).toList()
    }

    private fun adjustedOccurrences(
        alarm: Alarm,
        after: Instant,
        limit: Int,
        skips: List<AlarmSkip>,
        before: Instant?,
    ): List<Occurrence> {
        if (alarm.occurrenceAdjustments.isEmpty()) return scheduledOccurrences(alarm, after, limit, skips, before)
        val zone = runCatching { alarm.schedule.zone() }.getOrElse { return emptyList() }
        val adjustments = alarm.occurrenceAdjustments.map { it.inZone(zone) }
        val results = mutableListOf<Occurrence>()
        if (alarm.schedule.type != ScheduleType.ONCE) {
            var cursor = after
            for (adjustment in adjustments.sortedBy { it.originalAt }) {
                if (adjustment.replacedThrough <= cursor) continue
                if (before != null && adjustment.originalAt >= before) break
                if (cursor < adjustment.originalAt) {
                    results += scheduledOccurrences(alarm, cursor, limit - results.size, skips, adjustment.originalAt)
                    if (results.size == limit) break
                }
                cursor = adjustment.replacedThrough
            }
            results += scheduledOccurrences(alarm, cursor, limit - results.size, skips, before)
        }
        for (adjustment in adjustments) {
            val at = adjustment.targetAt
            if (at <= after || (before != null && at >= before)) continue
            val occurrence = Occurrence(alarm.id, at, adjustment.sequenceDate)
            if (!isSkipped(occurrence, skips, zone)) results += occurrence
        }
        return results.sortedBy { it.at }.distinctBy { it.at }.take(limit)
    }

    private fun scheduledOccurrences(
        alarm: Alarm,
        after: Instant,
        limit: Int,
        skips: List<AlarmSkip>,
        before: Instant?,
    ): List<Occurrence> {
        if (!alarm.enabled || limit <= 0 || (before != null && after >= before)) return emptyList()
        val schedule = alarm.schedule
        val zone = runCatching { schedule.zone() }.getOrElse { return emptyList() }
        val relevantSkips = skips.filter { it.alarmId == alarm.id }
        val delays = alarm.sequenceDelays.groupBy({ it.sequenceDate }, { it.inZone(zone) })
        if (schedule.type == ScheduleType.CRON) return nextCronOccurrences(alarm, zone, after, limit, relevantSkips, before, delays)
        val results = TreeMap<Instant, Occurrence>()
        fun offer(at: Instant, date: LocalDate) {
            if (at <= after || (before != null && at >= before)) return
            if (results.size == limit && at >= results.lastKey()) return
            val occurrence = Occurrence(alarm.id, at, date)
            if (isSkipped(occurrence, relevantSkips, zone)) return
            results.putIfAbsent(at, occurrence)
            if (results.size > limit) results.pollLastEntry()
        }
        if (schedule.type == ScheduleType.COUNTDOWN) {
            schedule.countdownAt?.let { offer(it, it.atZone(zone).toLocalDate()) }
            return results.values.toList()
        }
        if (schedule.type == ScheduleType.ONCE) {
            if (withinDateRange(schedule, schedule.oneTimeDate)) {
                offer(schedule.oneTimeDate.atTime(schedule.time).atZone(zone).toInstant(), schedule.oneTimeDate)
            }
            return results.values.toList()
        }
        if (schedule.type == ScheduleType.DATES) {
            schedule.dates.sorted().filter { withinDateRange(schedule, it) }.forEach { date ->
                if (results.size < limit) offer(date.atTime(schedule.time).atZone(zone).toInstant(), date)
            }
            return results.values.toList()
        }
        if (schedule.type in setOf(ScheduleType.WEEKLY, ScheduleType.INTERVAL) && schedule.days.isEmpty()) return emptyList()
        if (schedule.everyNDays < 1 || schedule.intervalMinutes < 1) return emptyList()
        if (schedule.type == ScheduleType.WEEKLY && schedule.everyNWeeks !in 1..MAX_WEEK_INTERVAL) return emptyList()
        val anchorWeek = if (schedule.type == ScheduleType.WEEKLY && schedule.everyNWeeks > 1) schedule.weeklyAnchorStart() else null
        val searchAfter = delays.searchAfter(after, zone)
        var date = searchAfter.atZone(zone).toLocalDate().minusDays(if (schedule.type == ScheduleType.INTERVAL) 1 else 0)
        schedule.startDate?.let { if (date < it) date = it }
        if (anchorWeek != null && date < anchorWeek) date = anchorWeek
        // A bounded search prevents malformed imports from holding the scheduler indefinitely.
        val horizon = if (date.year > LocalDate.MAX.year - 30) LocalDate.MAX else date.plusYears(30)
        val lastDate = schedule.endDate?.coerceAtMost(horizon) ?: horizon
        while (date <= lastDate) {
            val dayStart = date.atStartOfDay(zone).toInstant()
            if (before != null && dayStart >= before) break
            // After a zone change, a delayed window can finish after the following window starts.
            if (results.size == limit && dayStart >= results.lastKey()) break
            if (anchorWeek != null) {
                val weeksIntoCycle = ChronoUnit.WEEKS.between(anchorWeek, date) % schedule.everyNWeeks
                if (weeksIntoCycle != 0L) {
                    val daysToNextActiveWeek = (schedule.everyNWeeks - weeksIntoCycle) * 7 - (date.dayOfWeek.value - 1)
                    if (daysToNextActiveWeek > ChronoUnit.DAYS.between(date, lastDate)) break
                    date = date.plusDays(daysToNextActiveWeek)
                    continue
                }
            }
            if (matchesDay(schedule, date)) {
                if (schedule.type == ScheduleType.INTERVAL) {
                    val start = date.atTime(schedule.time)
                    val end = (if (schedule.endTime < schedule.time) date.plusDays(1) else date).atTime(schedule.endTime)
                    val steps = Duration.between(start, end).toMinutes() / schedule.intervalMinutes
                    val windowDelays = delays[date].orEmpty()
                    // Sort and deduplicate wall-clock slots that converge during a daylight-saving gap.
                    for (step in 0L..steps) {
                        val at = start.plusMinutes(step * schedule.intervalMinutes).atZone(zone).toInstant()
                        offer(windowDelays.shift(at), date)
                    }
                } else {
                    offer(date.atTime(schedule.time).atZone(zone).toInstant(), date)
                }
            }
            if (date == lastDate) break
            date = date.plusDays(1)
        }
        return results.values.toList()
    }

    fun nextOccurrence(alarm: Alarm, after: Instant, skips: List<AlarmSkip> = emptyList()): Occurrence? =
        nextOccurrences(alarm, after, 1, skips).firstOrNull()

    fun isSkipped(occurrence: Occurrence, skips: List<AlarmSkip>, zone: ZoneId): Boolean = skips.any { skip ->
        skip.alarmId == occurrence.alarmId && when (skip.kind) {
            SkipKind.OCCURRENCE -> skip.at == occurrence.at
            SkipKind.DATE -> skip.date == occurrence.at.atZone(zone).toLocalDate()
            SkipKind.REMAINDER -> !occurrence.isExtra && skip.date == occurrence.sequenceDate && (skip.at == null || occurrence.at >= skip.at)
        }
    }

    fun sequenceDateFor(schedule: Schedule, at: Instant): LocalDate {
        val local = at.atZone(schedule.zone())
        return if (schedule.type == ScheduleType.INTERVAL && schedule.endTime < schedule.time && local.toLocalTime() <= schedule.endTime)
            local.toLocalDate().minusDays(1) else local.toLocalDate()
    }

    fun sequenceDateFor(alarm: Alarm, at: Instant): LocalDate {
        val zone = alarm.schedule.zone()
        return alarm.sequenceDelays.asReversed().firstNotNullOfOrNull { saved ->
            val delay = saved.inZone(zone)
            delay.sequenceDate.takeIf { at >= delay.from && at <= delay.lastAt }
        } ?: sequenceDateFor(alarm.schedule, at)
    }

    fun skipNext(alarm: Alarm, now: Instant, existing: List<AlarmSkip> = emptyList()): AlarmSkip? =
        nextOccurrence(alarm, now, existing)?.let { AlarmSkip(alarmId = alarm.id, kind = SkipKind.OCCURRENCE, at = it.at, date = it.sequenceDate, createdAt = now) }

    fun skipDate(alarm: Alarm, date: LocalDate, now: Instant = Instant.now()): AlarmSkip =
        AlarmSkip(alarmId = alarm.id, kind = SkipKind.DATE, date = date, createdAt = now)

    fun skipRemainder(alarm: Alarm, now: Instant, sequenceDate: LocalDate = sequenceDateFor(alarm, now)): AlarmSkip =
        AlarmSkip(alarmId = alarm.id, kind = SkipKind.REMAINDER, at = now, date = sequenceDate, createdAt = now)

    fun validate(schedule: Schedule): List<String> = buildList {
        if (runCatching { schedule.zone() }.isFailure) add("Invalid time zone")
        if (schedule.intervalMinutes !in 1..1440) add("Interval must be 1–1440 minutes")
        if (schedule.everyNDays !in 1..3650) add("Day interval must be 1–3650 days")
        if (schedule.everyNWeeks !in 1..MAX_WEEK_INTERVAL) add("Week interval must be 1–$MAX_WEEK_INTERVAL weeks")
        if (schedule.startDate != null && schedule.endDate != null && schedule.endDate < schedule.startDate) add("End date must follow start date")
        if (schedule.type in setOf(ScheduleType.WEEKLY, ScheduleType.INTERVAL) && schedule.days.isEmpty()) add("Select at least one weekday")
        if (schedule.type == ScheduleType.DATES && schedule.dates.isEmpty()) add("Add at least one date")
        if (schedule.type == ScheduleType.COUNTDOWN && schedule.countdownAt == null) add("Set a countdown target")
        if (schedule.type == ScheduleType.CRON) {
            cronValidationError(schedule.cronExpression)?.let(::add)
        }
    }

    private fun matchesDay(schedule: Schedule, date: LocalDate): Boolean {
        if (!withinDateRange(schedule, date)) return false
        return when (schedule.type) {
            ScheduleType.DAILY -> Math.floorMod(ChronoUnit.DAYS.between(schedule.anchorDate, date), schedule.everyNDays.toLong()) == 0L
            ScheduleType.WEEKLY -> date.dayOfWeek in schedule.days
            ScheduleType.INTERVAL -> date.dayOfWeek in schedule.days && Math.floorMod(ChronoUnit.DAYS.between(schedule.anchorDate, date), schedule.everyNDays.toLong()) == 0L
            else -> false
        }
    }

    private fun withinDateRange(schedule: Schedule, date: LocalDate): Boolean =
        (schedule.startDate == null || date >= schedule.startDate) && (schedule.endDate == null || date <= schedule.endDate)
}

internal fun List<SequenceDelay>.shift(at: Instant): Instant =
    fold(at) { current, delay ->
        if (current >= delay.from) current.plusSeconds(delay.minutes * 60L) else current
    }

// A query can start after a slot's original time, including after the end of an overnight window.
internal fun Map<LocalDate, List<SequenceDelay>>.searchAfter(after: Instant, zone: ZoneId): Instant {
    var start = after
    for ((date, delays) in this) {
        if (after < delays.first().from) continue
        val original = after.minusSeconds(delays.sumOf { it.minutes * 60L })
        if (original.atZone(zone).toLocalDate() <= date.plusDays(1)) start = minOf(start, original)
    }
    return start
}
