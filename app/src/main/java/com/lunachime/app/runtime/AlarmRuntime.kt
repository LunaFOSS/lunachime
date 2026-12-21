package com.lunachime.app.runtime

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.lunachime.app.data.AppRepository
import com.lunachime.app.data.nextAlarmOccurrence
import com.lunachime.core.*
import java.time.Instant
import java.time.ZoneId

internal const val RINGING_SERVICE_ERROR = "Android prevented the ringing service"

// Retrying an interrupted ring preserves its challenge and snooze count.
internal fun RuntimeState.deferRinging(context: Context, delayMillis: Long): RuntimeState {
    if (sessions.all { it.status == SessionStatus.SNOOZED }) return this
    val deadline = TimerDelivery.clock(context).plusMillis(delayMillis)
    return copy(sessions = sessions.map { if (it.status == SessionStatus.SNOOZED) it else it.deferUntil(deadline) })
}

object AlarmRuntime {
    @Synchronized
    fun resume(context: Context) {
        val repo = AppRepository.get(context)
        if (repo.loadError.value != null) return
        AlarmScheduler.reconcileClock(context)
        repo.transaction(::promote)
        startService(context)
        AlarmScheduler.reschedule(context, recovering = true)
    }

    @Synchronized
    internal fun receive(context: Context, originalEvent: ScheduledEvent) {
        val repo = AppRepository.get(context)
        val previouslyScheduled = repo.runtime.value.scheduled.any { it.key == originalEvent.key }
        AlarmScheduler.reconcileClock(context)
        val event = if (previouslyScheduled) {
            repo.runtime.value.scheduled.find { it.slot == originalEvent.slot } ?: originalEvent
        } else originalEvent
        val now = System.currentTimeMillis()
        if (event.triggerAt != originalEvent.triggerAt && event.triggerAt > now + 1_000) {
            AlarmScheduler.reschedule(context)
            return
        }
        repo.transaction { state, runtime ->
            when {
                event.key in runtime.delivered -> state to runtime
                event.sessionId != null -> receiveSnooze(state, runtime, event, now)
                else -> receiveScheduled(state, runtime, event, now)
            }
        }
        if (!RingingService.running) startService(context)
        AlarmScheduler.reschedule(context)
    }

    private fun receiveSnooze(state: AppState, runtime: RuntimeState, event: ScheduledEvent, now: Long): Pair<AppState, RuntimeState> {
        val session = runtime.sessions.find {
            it.id == event.sessionId && it.status == SessionStatus.SNOOZED && it.wakeAt == event.triggerAt
        } ?: return state to runtime

        val expired = now - event.triggerAt > DELIVERY_GRACE_MILLIS
        val blocker = runtime.active?.takeIf { !it.preview || session.preview }
        if (expired || blocker != null) {
            val remaining = runtime.copy(sessions = runtime.sessions.filterNot { it.id == session.id })
            if (session.preview) return promote(state, remaining.withDelivered(event))
            val notice = event.missedNotice(session.label, blocker?.label?.takeUnless { expired })
            val (updatedState, updatedRuntime) = recordMissed(state, remaining, listOf(notice))
            return promote(updatedState, updatedRuntime)
        }

        val sessions = runtime.sessions
            .filterNot { it.preview && !session.preview }
            .map { if (it.id == session.id) it.copy(status = SessionStatus.QUEUED) else it }
        return promote(state, runtime.copy(sessions = sessions).withDelivered(event))
    }

    private fun receiveScheduled(state: AppState, runtime: RuntimeState, event: ScheduledEvent, now: Long): Pair<AppState, RuntimeState> {
        if (event.stage != AlarmStage.POST && event.alarmId in runtime.usedOnceAlarmIds) return state to runtime
        if (!AlarmScheduler.validEvent(state, event)) return state to runtime
        val alarm = state.alarms.first { it.id == event.alarmId }
        if (now - event.triggerAt > DELIVERY_GRACE_MILLIS) {
            return recordMissed(state, runtime, listOf(event.missedNotice(alarm.label)))
        }

        // A main alarm ends its own pre-alarm even if another alarm blocks the main ring.
        val superseded = if (event.stage == AlarmStage.MAIN) runtime.sessions.filter {
            it.alarmId == alarm.id && it.occurrenceAt == event.occurrenceAt && it.stage == AlarmStage.PRE && !it.preview
        } else emptyList()
        val remaining = runtime.sessions.filterNot { it in superseded }
        val history = state.history + superseded.map {
            HistoryEntry(alarmId = it.alarmId, label = it.label, action = HistoryAction.AUTO_DISMISSED, detail = "Pre-alarm ended at main alarm time")
        }
        val updatedState = state.copy(history = history.takeLast(2000))
        val blocker = runtime.active?.takeIf { !it.preview && it !in superseded }
        if (blocker != null) {
            return recordMissed(updatedState, runtime.copy(sessions = remaining), listOf(event.missedNotice(alarm.label, blocker.label)))
        }

        val session = state.createSession(alarm, event.occurrenceAt, event.sequenceDate, event.stage)
        val realSessions = remaining.filterNot { it.preview }
        val sessions = if (runtime.active != null) listOf(session) + realSessions else realSessions + session
        return promote(updatedState, runtime.copy(sessions = sessions).withDelivered(event))
    }

    private fun AppState.createSession(
        alarm: Alarm,
        occurrenceAt: Long,
        sequenceDate: String,
        stage: AlarmStage,
        preview: Boolean = false,
    ): AlarmSession {
        val settings = resolve(alarm).stage(stage)
        return AlarmSession(
            alarmId = if (preview) newId() else alarm.id,
            label = alarm.label,
            message = if (settings.bool("messageOverrideEnabled")) settings.string("messageOverride") else alarm.message,
            occurrenceAt = occurrenceAt,
            sequenceDate = sequenceDate,
            stage = stage,
            values = Settings.normalSpecs.associate { it.key to settings.string(it.key) },
            preview = preview,
        )
    }

    private fun RuntimeState.withDelivered(event: ScheduledEvent): RuntimeState =
        copy(delivered = (delivered + event.key).takeLast(8000))

    @Synchronized
    fun preview(context: Context, alarm: Alarm) {
        val repo = AppRepository.get(context)
        val now = Instant.now()
        repo.transaction { state, runtime ->
            val session = state.createSession(
                alarm, now.toEpochMilli(), now.atZone(ZoneId.systemDefault()).toLocalDate().toString(),
                AlarmStage.MAIN, preview = true,
            )
            promote(state, runtime.copy(sessions = runtime.sessions + session))
        }
        startService(context)
    }

    private fun AppState.record(session: AlarmSession, action: HistoryAction, detail: String): AppState {
        if (session.preview) return this
        val entry = HistoryEntry(alarmId = session.alarmId, label = session.label, action = action, detail = detail)
        return copy(history = (history + entry).takeLast(2000))
    }

    private fun promote(state: AppState, runtime: RuntimeState): Pair<AppState, RuntimeState> {
        if (runtime.active != null) return state to runtime
        val next = runtime.sessions.firstOrNull { it.status == SessionStatus.QUEUED } ?: return state to runtime
        val session = next.copy(
            status = SessionStatus.RINGING,
            startedAt = next.startedAt.takeIf { it > 0 } ?: System.currentTimeMillis(),
            challenge = next.challenge ?: challenge(next.settings),
        )
        val updated = state.record(session, HistoryAction.RANG, "${session.stage.name.lowercase()} · ${session.sequenceDate}")
        val extra = state.alarms.find { it.id == session.alarmId }
            ?.extraOccurrences?.contains(Instant.ofEpochMilli(session.occurrenceAt)) == true
        val startedSequences = if (session.stage == AlarmStage.MAIN && !session.preview && !extra) {
            (runtime.startedSequences + "${session.alarmId}@${session.sequenceDate}").distinct().takeLast(2000)
        } else runtime.startedSequences
        return updated to runtime.copy(
            sessions = runtime.sessions.map { if (it.id == next.id) session else it },
            startedSequences = startedSequences,
        )
    }

    fun requestAction(context: Context, action: String, sessionId: String) {
        runtimeExecutor.execute { performAction(context, action, sessionId) }
    }

    @Synchronized
    internal fun performAction(context: Context, action: String, sessionId: String) {
        val repo = AppRepository.get(context)
        val active = repo.runtime.value.active?.takeIf { it.id == sessionId } ?: return
        when (action) {
            "PREVIEW_STOP" -> if (active.preview) finish(repo, active, HistoryAction.DISMISSED)
            "DISMISS", "SNOOZE" -> {
                if (action == "SNOOZE" && !active.settings.canSnooze(active.snoozeCount)) return
                if (active.requiresChallenge(action)) {
                    repo.transaction { state, runtime ->
                        state to runtime.copy(sessions = runtime.sessions.map {
                            if (it.id == sessionId) it.copy(pendingAction = action) else it
                        })
                    }
                } else completeAction(repo, active, action)
            }
        }
        startService(context)
    }

    @Synchronized
    fun submitAnswer(context: Context, sessionId: String, answer: String): Result<Boolean> = runCatching {
        val repo = AppRepository.get(context)
        var solved = false
        var completedSession: AlarmSession? = null
        repo.transaction { state, runtime ->
            val active = runtime.active?.takeIf { it.id == sessionId } ?: error("This alarm is no longer ringing")
            val current = active.challenge ?: error("No challenge is required")
            if (!Challenges.accepts(active.settings, current.type, current.answer, answer)) return@transaction state to runtime
            solved = true
            val taps = if (current.type == "TAP") current.taps + 1 else current.taps
            val finishedRound = current.type != "TAP" || taps >= active.settings.int("challengeTapCount")
            val completed = current.completed + if (finishedRound) 1 else 0
            val rounds = Challenges.rounds(active.settings)
            if (completed >= rounds) completedSession = active
            val next = if (finishedRound && completed < rounds) {
                challenge(active.settings)?.copy(completed = completed)
            } else current.copy(completed = completed, taps = taps)
            state to runtime.copy(sessions = runtime.sessions.map { if (it.id == active.id) it.copy(challenge = next) else it })
        }
        completedSession?.let { completeAction(repo, it, it.pendingAction) }
        startService(context)
        solved
    }

    @Synchronized
    internal fun autoDismiss(context: Context, sessionId: String) {
        val repo = AppRepository.get(context)
        val active = repo.runtime.value.active?.takeIf { it.id == sessionId } ?: return
        finish(repo, active, HistoryAction.AUTO_DISMISSED)
        startService(context)
    }

    private fun completeAction(repo: AppRepository, session: AlarmSession, action: String) {
        if (action != "SNOOZE") {
            finish(repo, session, HistoryAction.DISMISSED)
            return
        }
        if (!session.settings.canSnooze(session.snoozeCount)) return
        val duration = session.settings.snoozeDurationMinutes(session.snoozeCount)
        repo.transaction { state, runtime ->
            if (runtime.active?.id != session.id) return@transaction state to runtime
            val deadline = TimerDelivery.clock(repo.context).plusMillis(duration * 60_000L)
            val snoozed = session.deferUntil(deadline).copy(
                startedAt = 0,
                snoozeCount = session.snoozeCount + 1,
                challenge = null,
                pendingAction = "DISMISS",
            )
            val updated = state.record(session, HistoryAction.SNOOZED, "$duration min · snooze ${snoozed.snoozeCount}")
            val sessions = runtime.sessions.map { if (it.id == session.id) snoozed else it }
            promote(updated, runtime.copy(sessions = sessions))
        }
        AlarmScheduler.reschedule(repo.context)
    }

    private fun finish(repo: AppRepository, session: AlarmSession, action: HistoryAction) {
        repo.transaction { state, runtime ->
            if (runtime.active?.id != session.id) return@transaction state to runtime
            val alarm = state.alarms.find { it.id == session.alarmId }
            // Delivery keys identify rings at millisecond precision.
            val endOfRingMillis = Instant.ofEpochMilli(session.occurrenceAt).plusNanos(999_999)
            val used = if (!session.preview && session.stage == AlarmStage.MAIN && alarm?.deleteAfterUse == true &&
                alarm.schedule.type == ScheduleType.ONCE &&
                nextAlarmOccurrence(alarm, state.skips, runtime, endOfRingMillis) == null
            ) {
                runtime.usedOnceAlarmIds + session.alarmId
            } else runtime.usedOnceAlarmIds
            promote(
                state.record(session, action, session.stage.name.lowercase()),
                runtime.copy(sessions = runtime.sessions.filterNot { it.id == session.id }, usedOnceAlarmIds = used),
            )
        }
        AlarmScheduler.reschedule(repo.context)
    }

    private fun challenge(settings: ResolvedSettings): ChallengeState? {
        if (settings.string("challengeType") == "NONE") return null
        val result = Challenges.create(settings)
        return ChallengeState(result.type.name, result.prompt, result.answer)
    }

    private fun startService(context: Context) {
        val repo = AppRepository.get(context)
        if (repo.runtime.value.active == null) return
        try {
            ContextCompat.startForegroundService(context, Intent(context, RingingService::class.java))
        } catch (error: RuntimeException) {
            repo.transaction { state, runtime ->
                val updated = if (RingingService.running) runtime else runtime.deferRinging(context, delayMillis = 30_000)
                state to updated.copy(schedulingError = "$RINGING_SERVICE_ERROR: ${error.message}")
            }
            AlarmScheduler.reschedule(context)
        }
    }
}
