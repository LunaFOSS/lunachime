package com.lunachime.core

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.UUID

fun newId(): String = UUID.randomUUID().toString()

enum class ScheduleType {
    ONCE, DAILY, WEEKLY, DATES, INTERVAL, COUNTDOWN, CRON;

    val supportsSequenceSkips: Boolean get() = this == INTERVAL || this == CRON
}

const val MAX_WEEK_INTERVAL = 520

data class Schedule(
    val type: ScheduleType = ScheduleType.WEEKLY,
    val time: LocalTime = LocalTime.of(7, 0),
    val endTime: LocalTime = LocalTime.of(8, 0),
    val days: Set<DayOfWeek> = DayOfWeek.entries.take(5).toSet(),
    val dates: Set<LocalDate> = emptySet(),
    val intervalMinutes: Int = 10,
    val everyNDays: Int = 1,
    val anchorDate: LocalDate = LocalDate.now(),
    val oneTimeDate: LocalDate = LocalDate.now(),
    val countdownAt: Instant? = null,
    val zoneId: String = "",
    val startDate: LocalDate? = null,
    val endDate: LocalDate? = null,
    val cronExpression: String = "",
    val everyNWeeks: Int = 1,
) {
    fun zone(): ZoneId = if (zoneId.isBlank()) ZoneId.systemDefault() else ZoneId.of(zoneId)

    fun weeklyAnchorStart(): LocalDate = anchorDate.minusDays(anchorDate.dayOfWeek.value - 1L)

    companion object {
        fun forNewAlarm(now: Instant, deviceZone: ZoneId): Schedule {
            val nextMinute = now.plusSeconds(60).atZone(deviceZone).truncatedTo(ChronoUnit.MINUTES).toLocalDateTime()
            val transition = deviceZone.rules.getTransition(nextMinute)
            // Recurrence resolves repeated times at the earlier offset. Skip a repeated slot that has passed.
            val firstRing = if (transition?.isOverlap == true && nextMinute.atZone(deviceZone).toInstant() <= now) {
                transition.dateTimeBefore
            } else nextMinute
            return Schedule(
                type = ScheduleType.ONCE,
                time = firstRing.toLocalTime(),
                endTime = firstRing.plusHours(1).toLocalTime(),
                anchorDate = firstRing.toLocalDate(),
                oneTimeDate = firstRing.toLocalDate(),
            )
        }
    }
}

data class Alarm(
    val id: String = newId(),
    val label: String = "Alarm",
    val message: String = "",
    val enabled: Boolean = true,
    val groupId: String? = null,
    val profileId: String? = null,
    val useGroupProfile: Boolean = true,
    val schedule: Schedule = Schedule(),
    val overrides: Map<String, String> = emptyMap(),
    val occurrenceAdjustments: List<OccurrenceAdjustment> = emptyList(),
    val deleteAfterUse: Boolean = false,
    val extraOccurrences: List<Instant> = emptyList(),
    val sequenceDelays: List<SequenceDelay> = emptyList(),
)

const val MAX_OCCURRENCE_ADJUSTMENTS = 64
const val MAX_EXTRA_OCCURRENCES = 64
const val MAX_SEQUENCE_DELAYS = 64
const val MAX_SEQUENCE_DELAY_MINUTES = 1440

/** Each delay starts at the first remaining ring, including any delays applied before it. */
data class SequenceDelay(
    val sequenceDate: LocalDate,
    val from: Instant,
    val minutes: Int,
    val zoneId: String,
    val lastAt: Instant,
) {
    val targetAt: Instant get() = from.plusSeconds(minutes * 60L)

    fun inZone(zone: ZoneId): SequenceDelay {
        if (zone.id == zoneId) return this
        val savedZone = ZoneId.of(zoneId)
        fun local(at: Instant) = at.atZone(savedZone).toLocalDateTime().atZone(zone).toInstant()
        return copy(
            from = local(from),
            lastAt = local(lastAt.minusSeconds(minutes * 60L)).plusSeconds(minutes * 60L),
            zoneId = zone.id,
        )
    }
}

data class OccurrenceAdjustment(val originalAt: Instant, val targetAt: Instant, val sequenceDate: LocalDate, val zoneId: String? = null) {
    val replacedThrough: Instant get() = maxOf(originalAt, targetAt)

    fun inZone(zone: ZoneId): OccurrenceAdjustment {
        if (zoneId == null || zoneId == zone.id) return this
        val savedZone = ZoneId.of(zoneId)
        return copy(
            originalAt = originalAt.atZone(savedZone).toLocalDateTime().atZone(zone).toInstant(),
            targetAt = targetAt.atZone(savedZone).toLocalDateTime().atZone(zone).toInstant(),
            zoneId = zone.id,
        )
    }
}

data class AlarmProfile(
    val id: String = newId(),
    val name: String = "New profile",
    val settings: Map<String, String> = emptyMap(),
)

data class AlarmGroup(
    val id: String = newId(),
    val name: String = "New group",
    val profileId: String? = null,
)

data class Occurrence(
    val alarmId: String,
    val at: Instant,
    val sequenceDate: LocalDate,
    val isExtra: Boolean = false,
)

enum class SkipKind { OCCURRENCE, DATE, REMAINDER }

data class AlarmSkip(
    val id: String = newId(),
    val alarmId: String,
    val kind: SkipKind,
    val at: Instant? = null,
    val date: LocalDate? = null,
    val createdAt: Instant = Instant.now(),
)

enum class HistoryAction { RANG, SNOOZED, DISMISSED, AUTO_DISMISSED, SKIPPED, MISSED }

data class HistoryEntry(
    val id: String = newId(),
    val alarmId: String,
    val label: String,
    val at: Instant = Instant.now(),
    val action: HistoryAction,
    val detail: String = "",
)

data class AppState(
    val alarms: List<Alarm> = emptyList(),
    val profiles: List<AlarmProfile> = emptyList(),
    val groups: List<AlarmGroup> = emptyList(),
    val skips: List<AlarmSkip> = emptyList(),
    val history: List<HistoryEntry> = emptyList(),
    val preferences: Map<String, String> = emptyMap(),
    val alarmDefaults: Map<String, String> = emptyMap(),
)

enum class AlarmStage(val prefix: String) { MAIN(""), PRE("pre."), POST("post.") }

data class EffectiveProfile(val profile: AlarmProfile?, val fromGroup: Boolean)

fun AppState.effectiveProfile(alarm: Alarm): EffectiveProfile {
    alarm.profileId?.let { id -> return EffectiveProfile(profiles.find { it.id == id }, false) }
    val groupProfile = if (alarm.useGroupProfile) groups.find { it.id == alarm.groupId }?.profileId else null
    return EffectiveProfile(profiles.find { it.id == groupProfile }, groupProfile != null)
}

fun AppState.resolve(alarm: Alarm): ResolvedSettings =
    Settings.resolve(effectiveProfile(alarm).profile?.settings.orEmpty(), alarm.overrides, alarmDefaults)
