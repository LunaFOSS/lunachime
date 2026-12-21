package com.lunachime.app.runtime

import com.lunachime.core.AlarmStage
import com.lunachime.core.CountdownTimer
import com.lunachime.core.Reminder
import com.lunachime.core.ResolvedSettings
import com.lunachime.core.Settings
import com.lunachime.core.StopwatchState
import com.lunachime.core.TimerClock
import com.lunachime.core.newId

enum class SessionStatus { QUEUED, RINGING, SNOOZED }

data class ChallengeState(
    val type: String,
    val prompt: String,
    val answer: String,
    val completed: Int = 0,
    val taps: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
)

data class AlarmSession(
    val id: String = newId(),
    val alarmId: String,
    val label: String,
    val message: String,
    val occurrenceAt: Long,
    val sequenceDate: String,
    val stage: AlarmStage = AlarmStage.MAIN,
    val values: Map<String, String>,
    val status: SessionStatus = SessionStatus.QUEUED,
    val startedAt: Long = 0L,
    val snoozeCount: Int = 0,
    val wakeAt: Long = 0L,
    val challenge: ChallengeState? = null,
    val pendingAction: String = "DISMISS",
    val preview: Boolean = false,
    val systemVolumeBase: Int? = null,
    val elapsedWakeAt: Long? = null,
    val bootCount: Int? = null,
) {
    val settings: ResolvedSettings get() = Settings.resolve(overrides = values)
    val fullScreen: Boolean get() = settings.string("presentation") == "FULL_SCREEN"

    internal fun requiresChallenge(action: String): Boolean =
        settings.string("challengeType") != "NONE" && (action == "DISMISS" || settings.bool("snoozeChallenge"))

    internal fun deferUntil(deadline: TimerClock) = copy(
        status = SessionStatus.SNOOZED,
        wakeAt = deadline.wallMillis,
        elapsedWakeAt = deadline.elapsedMillis,
        bootCount = deadline.bootCount,
    )

    internal fun snoozeEvent() = ScheduledEvent(alarmId, occurrenceAt, sequenceDate, stage, wakeAt, id)
}

data class ScheduledEvent(
    val alarmId: String,
    val occurrenceAt: Long,
    val sequenceDate: String,
    val stage: AlarmStage,
    val triggerAt: Long,
    val sessionId: String? = null,
) {
    val slot: String get() = sessionId?.let { "snooze:$it" } ?: stage.slot(alarmId)
    val key: String get() = sessionId?.let { "$it:$triggerAt" } ?: stage.deliveryKey(alarmId, occurrenceAt)

    internal fun missedNotice(label: String, blocker: String? = null) =
        MissedAlarmNotice(key, alarmId, label, triggerAt, stage, blocker, snooze = sessionId != null)
}

data class RuntimeState(
    val sessions: List<AlarmSession> = emptyList(),
    val delivered: List<String> = emptyList(),
    val scheduled: List<ScheduledEvent> = emptyList(),
    val schedulingError: String? = null,
    val startedSequences: List<String> = emptyList(),
    val clockAnchor: ClockAnchor? = null,
    val countdownDeadlines: Map<String, TimerDeadline> = emptyMap(),
    val lastScheduleScanAt: Long? = null,
    val scheduleEligibleAfter: Map<String, Long> = emptyMap(),
    val pendingMissedNotices: List<MissedAlarmNotice> = emptyList(),
    val timers: List<CountdownTimer> = emptyList(),
    val timerSchedulingError: String? = null,
    val stopwatch: StopwatchState = StopwatchState(),
    val reminders: List<Reminder> = emptyList(),
    val reminderSchedulingError: String? = null,
    val usedOnceAlarmIds: Set<String> = emptySet(),
) {
    val active: AlarmSession? get() = sessions.firstOrNull { it.status == SessionStatus.RINGING }
}

data class ClockAnchor(val wallMillis: Long, val elapsedMillis: Long, val bootCount: Int)
data class TimerDeadline(val wallMillis: Long, val elapsedMillis: Long, val bootCount: Int)

data class MissedAlarmNotice(
    val key: String,
    val alarmId: String,
    val label: String,
    val triggerAt: Long,
    val stage: AlarmStage,
    val blocker: String? = null,
    val snooze: Boolean = false,
)
