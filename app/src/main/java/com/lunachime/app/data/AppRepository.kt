package com.lunachime.app.data

import android.annotation.SuppressLint
import android.content.Context
import android.util.AtomicFile
import com.lunachime.app.runtime.*
import com.lunachime.core.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class AppRepository private constructor(context: Context) {
    val context: Context = context.applicationContext.createDeviceProtectedStorageContext()
    private val file = AtomicFile(File(this.context.filesDir, "lunachime.json"))
    private val mutableState = MutableStateFlow(AppState())
    private val mutableRuntime = MutableStateFlow(RuntimeState())
    private val mutableLoadError = MutableStateFlow<String?>(null)
    val state: StateFlow<AppState> = mutableState
    val runtime: StateFlow<RuntimeState> = mutableRuntime
    val loadError: StateFlow<String?> = mutableLoadError

    init {
        if (file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()) {
            try {
                val (state, runtime) = StateCodec.readStore(file.openRead().bufferedReader().use { it.readText() })
                mutableState.value = state
                mutableRuntime.value = runtime
            } catch (error: Exception) {
                mutableLoadError.value = "Could not read saved alarms: ${error.message}. The original file has been preserved."
            }
        }
    }

    @Synchronized
    internal fun transaction(block: (AppState, RuntimeState) -> Pair<AppState, RuntimeState>) {
        check(mutableLoadError.value == null) { mutableLoadError.value.orEmpty() }
        val previousState = mutableState.value
        val previousRuntime = mutableRuntime.value
        val (state, changedRuntime) = block(previousState, previousRuntime)
        val runtime = if (changedRuntime.usedOnceAlarmIds.isEmpty() || state.alarms == previousState.alarms) {
            changedRuntime
        } else {
            // A replacement schedule has its own occurrence and must survive the old one finishing.
            val previousAlarms = previousState.alarms.associateBy { it.id }
            val retained = state.alarms.filter { current ->
                val previous = previousAlarms[current.id]
                current.id in changedRuntime.usedOnceAlarmIds && current.deleteAfterUse && previous != null &&
                    current.schedule == previous.schedule && current.occurrenceAdjustments == previous.occurrenceAdjustments &&
                    current.extraOccurrences == previous.extraOccurrences && current.sequenceDelays == previous.sequenceDelays
            }.mapTo(mutableSetOf()) { it.id }
            changedRuntime.copy(usedOnceAlarmIds = retained)
        }
        if (state == previousState && runtime == previousRuntime) return
        if (state.copy(history = emptyList()) != previousState.copy(history = emptyList())) StateCodec.validateWrite(state)
        persist(state, runtime)
    }

    private fun persist(state: AppState, runtime: RuntimeState) {
        val bytes = StateCodec.encode(state, runtime).toByteArray()
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            file.finishWrite(stream)
        } catch (error: Exception) {
            file.failWrite(stream)
            throw error
        }
        mutableState.value = state
        mutableRuntime.value = runtime
    }

    internal fun removeFinishedOnceAlarms(state: AppState, runtime: RuntimeState): Pair<AppState, RuntimeState> {
        if (runtime.usedOnceAlarmIds.isEmpty()) return state to runtime
        val pendingPostIds = runtime.scheduled.filter { it.stage == AlarmStage.POST }.mapTo(mutableSetOf()) { it.alarmId }
        val liveAlarmIds = runtime.sessions.filterNot { it.preview }.mapTo(mutableSetOf()) { it.alarmId }
        val finished = runtime.usedOnceAlarmIds - pendingPostIds - liveAlarmIds
        if (finished.isEmpty()) return state to runtime
        return state.removeAlarms(finished) to runtime.copy(
            scheduled = runtime.scheduled.filterNot { it.alarmId in finished },
            usedOnceAlarmIds = runtime.usedOnceAlarmIds - finished,
        )
    }

    private fun mutate(block: (AppState, RuntimeState) -> Pair<AppState, RuntimeState>): Result<Unit> = runCatching {
        transaction { state, runtime ->
            val now = System.currentTimeMillis()
            val (adjusted, clock) = ClockReconciler.reconcile(state, runtime, now, android.os.SystemClock.elapsedRealtime(), AlarmScheduler.bootCount(context))
            val (checked, recovered) = MissedAlarmRecovery.scan(adjusted, clock, now, recovering = false)
            val (updated, changed) = block(checked, recovered)
            updated to MissedAlarmRecovery.afterConfigurationChange(checked, updated, changed, now)
        }
        AlarmScheduler.reschedule(context)
    }

    private fun change(block: (AppState, RuntimeState) -> AppState): Result<Unit> = mutate { state, runtime -> block(state, runtime) to runtime }

    private fun assertEditable(state: AppState, alarm: Alarm, runtime: RuntimeState) {
        check(runtime.sessions.none { it.alarmId == alarm.id && !it.preview }) { "This alarm is ringing, queued, or snoozed" }
        val now = System.currentTimeMillis()
        val awaitingDelivery = state.resolve(alarm).int("protectionMinutes") != 0 && runtime.scheduled.any { event ->
            event.alarmId == alarm.id && event.triggerAt <= now && now - event.triggerAt <= DELIVERY_GRACE_MILLIS &&
                event.key !in runtime.delivered && AlarmScheduler.validEvent(state, event)
        }
        check(!awaitingDelivery) { "This alarm is due and awaiting delivery" }
        val decision = Protection.checkModification(state, alarm, Instant.now())
        check(decision.allowed) { decision.reason }
    }

    private fun assertTransition(before: AppState, after: AppState, runtime: RuntimeState) {
        val updatedById = after.alarms.associateBy { it.id }
        for (alarm in before.alarms) {
            if (updatedById[alarm.id] != alarm || before.resolve(alarm).flattened() != after.resolve(alarm).flattened()) {
                assertEditable(before, alarm, runtime)
            }
        }
    }

    fun saveAlarm(alarm: Alarm): Result<Unit> = change { state, runtime ->
        val scheduleErrors = Recurrence.validate(alarm.schedule)
        require(scheduleErrors.isEmpty()) { scheduleErrors.joinToString("; ") }
        val settingsErrors = Settings.validate(alarm.overrides)
        require(settingsErrors.isEmpty()) { settingsErrors.joinToString("; ") }
        require(alarm.profileId == null || state.profiles.any { it.id == alarm.profileId }) { "Profile no longer exists" }
        require(alarm.groupId == null || state.groups.any { it.id == alarm.groupId }) { "Group no longer exists" }
        val saved = state.alarms.find { it.id == alarm.id }
        saved?.let { assertEditable(state, it, runtime) }
        val updated = alarm.withSavedAdjustments(saved)
        futureRingError(state, updated, Instant.ofEpochMilli(System.currentTimeMillis()))?.let { error(it) }
        state.copy(alarms = state.alarms.filterNot { it.id == alarm.id } + updated)
    }

    fun deleteAlarm(id: String): Result<Unit> = change { state, runtime ->
        state.alarms.find { it.id == id }?.let { assertEditable(state, it, runtime) }
        state.removeAlarms(setOf(id))
    }

    private fun AppState.removeAlarms(ids: Set<String>): AppState = copy(
        alarms = alarms.filterNot { it.id in ids },
        skips = skips.filterNot { it.alarmId in ids },
    ).withPinnedAlarmIds(pinnedAlarmIds().filterNot { it in ids })

    internal fun setAlarmPinned(id: String, pinned: Boolean): Result<Unit> = runCatching {
        transaction { state, runtime ->
            check(state.alarms.any { it.id == id }) { "Alarm no longer exists" }
            val pins = state.pinnedAlarmIds()
            val updated = if (pinned) (pins + id).distinct() else pins - id
            state.withPinnedAlarmIds(updated) to runtime
        }
    }

    fun toggleAlarm(id: String, enabled: Boolean): Result<Unit> = change { state, runtime ->
        val alarm = state.alarms.find { it.id == id } ?: error("Alarm no longer exists")
        assertEditable(state, alarm, runtime)
        state.copy(alarms = state.alarms.map { if (it.id == id) it.copy(enabled = enabled) else it })
    }

    fun saveProfile(profile: AlarmProfile): Result<Unit> = change { state, runtime ->
        val errors = Settings.validate(profile.settings)
        require(errors.isEmpty()) { errors.joinToString("; ") }
        val updated = state.copy(profiles = state.profiles.filterNot { it.id == profile.id } + profile)
        assertTransition(state, updated, runtime)
        updated
    }

    fun deleteProfile(id: String): Result<Unit> = change { state, runtime ->
        val updated = state.copy(
            profiles = state.profiles.filterNot { it.id == id },
            alarms = state.alarms.map { alarm ->
                if (state.effectiveProfile(alarm).profile?.id == id) state.detachProfile(alarm) else alarm
            },
            groups = state.groups.map { if (it.profileId == id) it.copy(profileId = null) else it },
        )
        assertTransition(state, updated, runtime)
        updated
    }

    private fun AppState.detachProfile(alarm: Alarm): Alarm = alarm.copy(
        profileId = null,
        useGroupProfile = false,
        overrides = resolve(alarm).flattened(),
    )

    fun saveGroup(group: AlarmGroup): Result<Unit> = change { state, runtime ->
        require(group.profileId == null || state.profiles.any { it.id == group.profileId }) { "Profile no longer exists" }
        val updated = state.copy(groups = state.groups.filterNot { it.id == group.id } + group)
        assertTransition(state, updated, runtime)
        updated
    }

    fun deleteGroup(id: String): Result<Unit> = change { state, runtime ->
        val updated = state.copy(
            groups = state.groups.filterNot { it.id == id },
            alarms = state.alarms.map { alarm ->
                when {
                    alarm.groupId != id -> alarm
                    state.effectiveProfile(alarm).fromGroup -> state.detachProfile(alarm).copy(groupId = null)
                    else -> alarm.copy(groupId = null)
                }
            },
        )
        assertTransition(state, updated, runtime)
        updated
    }

    fun skipNext(id: String, sessionId: String? = null): Result<Unit> = addSkip(id, "Next occurrence", sessionId) { state, runtime, alarm, now, _ ->
        val candidates = runtime.sessions.filter { it.alarmId == id && !it.preview && it.status != SessionStatus.RINGING }
        val scheduled = Recurrence.skipNext(alarm, now, state.skips)
        val queued = candidates.filter { it.status == SessionStatus.QUEUED }.minByOrNull { it.occurrenceAt }
        val snoozed = candidates.filter { it.status == SessionStatus.SNOOZED }.minByOrNull { it.wakeAt }?.takeIf { scheduled == null || it.wakeAt <= scheduled.at!!.toEpochMilli() }
        val pending = queued ?: snoozed
        pending?.let { session ->
            val canonical = Recurrence.nextOccurrence(alarm, Instant.ofEpochMilli(session.occurrenceAt - 1))?.at?.takeIf { it.toEpochMilli() == session.occurrenceAt } ?: Instant.ofEpochMilli(session.occurrenceAt)
            AlarmSkip(alarmId = id, kind = SkipKind.OCCURRENCE, at = canonical, date = LocalDate.parse(session.sequenceDate), createdAt = now)
        } ?: scheduled ?: error("No upcoming occurrence")
    }

    fun skipTomorrow(id: String): Result<Unit> = addSkip(id, "Tomorrow") { _, _, alarm, now, _ ->
        Recurrence.skipDate(alarm, now.atZone(alarm.schedule.zone()).toLocalDate().plusDays(1), now)
    }

    fun skipRemainder(id: String, sessionId: String? = null): Result<Unit> = addSkip(id, "Sequence remainder", sessionId) { _, _, alarm, now, sequenceDate ->
        require(alarm.schedule.type.supportsSequenceSkips) { "Sequence skips require a Cron or Interval schedule" }
        Recurrence.skipRemainder(alarm, now, sequenceDate)
    }

    internal fun skipUpcoming(event: ScheduledEvent): Result<Unit> = addSkip(event.alarmId, "Upcoming occurrence") { state, runtime, alarm, now, _ ->
        requireUpcomingEvent(state, runtime, event, now)
        check(runtime.sessions.none { !it.preview && it.alarmId == alarm.id && it.occurrenceAt == event.occurrenceAt &&
            it.status == SessionStatus.SNOOZED && it.settings.string("challengeType") != "NONE" }) {
            "This occurrence has a snoozed challenge"
        }
        val at = Instant.ofEpochMilli(event.occurrenceAt)
        val occurrence = Recurrence.nextOccurrence(alarm, at.minusMillis(1))?.takeIf { it.at.toEpochMilli() == event.occurrenceAt }
        AlarmSkip(alarmId = alarm.id, kind = SkipKind.OCCURRENCE, at = occurrence?.at ?: at, date = LocalDate.parse(event.sequenceDate), createdAt = now)
    }

    internal fun addExtraOccurrence(alarmId: String, at: Instant): Result<Unit> = change { state, runtime ->
        val alarm = state.alarms.find { it.id == alarmId } ?: error("Alarm no longer exists")
        assertEditable(state, alarm, runtime)
        val now = Instant.now()
        val ring = Instant.ofEpochMilli(at.toEpochMilli())
        checkExtraTime(state, runtime, alarm, ring, now)
        val recent = alarm.extraOccurrences.filter { it > now.minusSeconds(7 * 86_400L) }
        check(recent.size < MAX_EXTRA_OCCURRENCES) { "Too many extra rings for this alarm" }
        state.replaceAlarm(alarm.copy(extraOccurrences = (recent + ring).sorted()))
    }

    internal fun removeExtraOccurrence(alarmId: String, at: Instant): Result<Unit> = change { state, runtime ->
        val alarm = state.alarms.find { it.id == alarmId } ?: error("Alarm no longer exists")
        assertEditable(state, alarm, runtime)
        check(at in alarm.extraOccurrences && at > Instant.now()) { "This extra ring is no longer upcoming" }
        state.replaceAlarm(alarm.copy(extraOccurrences = alarm.extraOccurrences - at))
    }

    internal fun clearOccurrenceAdjustment(alarmId: String, originalAt: Instant, targetAt: Instant): Result<Unit> = change { state, runtime ->
        val alarm = state.alarms.find { it.id == alarmId } ?: error("Alarm no longer exists")
        assertEditable(state, alarm, runtime)
        val adjustment = alarm.occurrenceAdjustments.firstOrNull { it.originalAt == originalAt && it.targetAt == targetAt }
            ?: error("This time change no longer exists")
        val restored = adjustment.inZone(alarm.schedule.zone())
        val now = Instant.now()
        check(restored.originalAt > now && restored.targetAt > now) { "The original and adjusted times must both be in the future" }
        checkOccurrenceNotStarted(alarmId, runtime, restored.originalAt, restored.targetAt)
        val updated = alarm.copy(occurrenceAdjustments = alarm.occurrenceAdjustments - adjustment)
        val original = Recurrence.nextOccurrence(updated.copy(enabled = true), restored.originalAt.minusMillis(1), state.skips)
        check(original != null && original.at == restored.originalAt && !original.isExtra) { "The original time is no longer available" }
        state.replaceAlarm(updated)
    }

    private fun checkExtraTime(state: AppState, runtime: RuntimeState, alarm: Alarm, at: Instant, now: Instant) {
        require(at > now) { "Choose a future time" }
        val zone = alarm.schedule.zone()
        val extra = Occurrence(alarm.id, at, at.atZone(zone).toLocalDate(), isExtra = true)
        check(!Recurrence.isSkipped(extra, state.skips, zone)) { "This time is skipped. Clear the skip or choose another time." }
        val existing = Recurrence.nextOccurrence(alarm.copy(enabled = true), at.minusMillis(1))
        check(existing?.at?.toEpochMilli() != at.toEpochMilli()) { "An alarm ring is already set for that time" }
        checkOccurrenceNotStarted(alarm.id, runtime, at)
    }

    private fun checkOccurrenceNotStarted(alarmId: String, runtime: RuntimeState, vararg times: Instant) {
        check(times.none { at ->
            AlarmStage.entries.any { stage -> stage.deliveryKey(alarmId, at.toEpochMilli()) in runtime.delivered }
        }) { "This occurrence has already started" }
    }

    internal fun adjustNextOccurrence(
        id: String,
        expectedAt: Instant,
        targetAt: Instant,
        allowCrossing: Boolean,
        event: ScheduledEvent? = null,
    ): Result<Unit> = change { state, runtime ->
        val now = Instant.now()
        val alarm = state.alarms.find { it.id == id } ?: error("Alarm no longer exists")
        val occurrence = nextAlarmOccurrence(alarm, state.skips, runtime, now)
            ?.takeIf { it.at.toEpochMilli() == expectedAt.toEpochMilli() } ?: error("The next occurrence has changed")
        if (event != null) requireUpcomingEvent(state, runtime, event, now)
        if (targetAt == occurrence.at) return@change state
        require(targetAt > now) { "Choose a future time" }
        assertEditable(state, alarm, runtime)
        checkOccurrenceNotStarted(id, runtime, occurrence.at, targetAt)
        if (occurrence.isExtra) {
            val ring = Instant.ofEpochMilli(targetAt.toEpochMilli())
            checkExtraTime(state, runtime, alarm, ring, now)
            val extras = (alarm.extraOccurrences - occurrence.at + ring).sorted()
            return@change state.replaceAlarm(alarm.copy(extraOccurrences = extras))
        }
        check(alarm.extraOccurrences.none { it.toEpochMilli() == targetAt.toEpochMilli() }) { "An extra ring is already set for that time" }
        val zone = alarm.schedule.zone()
        val sequenceDate = if (alarm.schedule.type == ScheduleType.COUNTDOWN) targetAt.atZone(zone).toLocalDate() else occurrence.sequenceDate
        check(!Recurrence.isSkipped(Occurrence(id, targetAt, sequenceDate), state.skips, zone)) { "The adjusted time is skipped" }
        check(allowCrossing || !crossesOccurrence(alarm, state.skips, occurrence.at, targetAt)) {
            "This change skips another occurrence. Review the new time."
        }

        val updated = if (alarm.schedule.type == ScheduleType.COUNTDOWN) {
            alarm.copy(schedule = alarm.schedule.copy(countdownAt = targetAt))
        } else {
            val prior = alarm.occurrenceAdjustments.firstOrNull { it.inZone(zone).targetAt == occurrence.at }
            val originalAt = prior?.inZone(zone)?.originalAt ?: occurrence.at
            val recent = alarm.occurrenceAdjustments.filter { it != prior && it.inZone(zone).replacedThrough > now.minusSeconds(7 * 86_400L) }
            val adjustments = if (targetAt == originalAt) recent else recent + OccurrenceAdjustment(originalAt, targetAt, sequenceDate, zone.id)
            check(adjustments.size <= MAX_OCCURRENCE_ADJUSTMENTS) { "Too many recent adjustments for this alarm" }
            alarm.copy(occurrenceAdjustments = adjustments)
        }
        state.replaceAlarm(updated)
    }

    internal fun delayNextSequence(id: String, expectedAt: Instant, minutes: Int): Result<Unit> = change { state, runtime ->
        val alarm = state.alarms.find { it.id == id } ?: error("Alarm no longer exists")
        assertEditable(state, alarm, runtime)
        val now = Instant.now()
        val delay = nextSequenceDelay(alarm, state.skips, runtime, now, expectedAt, minutes)
        state.changeSequenceDelay(alarm, runtime, now, delay, undo = false)
    }

    internal fun clearSequenceDelay(id: String, delay: SequenceDelay): Result<Unit> = change { state, runtime ->
        val alarm = state.alarms.find { it.id == id } ?: error("Alarm no longer exists")
        assertEditable(state, alarm, runtime)
        check(alarm.sequenceDelays.lastOrNull { it.sequenceDate == delay.sequenceDate } == delay) {
            "This sequence delay has changed"
        }
        state.changeSequenceDelay(alarm, runtime, Instant.now(), delay, undo = true)
    }

    private fun AppState.replaceAlarm(updated: Alarm): AppState =
        copy(alarms = alarms.map { if (it.id == updated.id) updated else it })

    private fun requireUpcomingEvent(state: AppState, runtime: RuntimeState, event: ScheduledEvent, now: Instant) {
        check(event.sessionId == null && event.triggerAt > now.toEpochMilli() && event in runtime.scheduled &&
            event.key !in runtime.delivered && AlarmScheduler.validEvent(state, event)) { "The upcoming alarm has changed" }
    }

    private fun addSkip(
        id: String,
        detail: String,
        sessionId: String? = null,
        create: (AppState, RuntimeState, Alarm, Instant, LocalDate) -> AlarmSkip,
    ): Result<Unit> = mutate { state, runtime ->
        val alarm = state.alarms.find { it.id == id } ?: error("Alarm no longer exists")
        val now = Instant.now()
        val date = if (sessionId == null) {
            Recurrence.sequenceDateFor(alarm, now)
        } else {
            val active = runtime.active?.takeIf { it.id == sessionId && it.alarmId == id && !it.preview }
                ?: error("This alarm is no longer ringing")
            LocalDate.parse(active.sequenceDate)
        }
        val skip = create(state, runtime, alarm, now, date)
        val inSequence = alarm.schedule.type.supportsSequenceSkips && "$id@$date" in runtime.startedSequences &&
            skip.kind != SkipKind.DATE && skip.date == date && (skip.kind != SkipKind.OCCURRENCE || skip.at !in alarm.extraOccurrences)
        val decision = Protection.checkSkip(state, alarm, now, inSequence)
        check(decision.allowed) { decision.reason }
        val remaining = runtime.sessions.filterNot { session ->
            session.alarmId == id && !session.preview && session.status != SessionStatus.RINGING && when (skip.kind) {
                SkipKind.OCCURRENCE -> session.occurrenceAt == skip.at?.toEpochMilli()
                SkipKind.DATE -> Instant.ofEpochMilli(session.occurrenceAt).atZone(alarm.schedule.zone()).toLocalDate() == skip.date
                SkipKind.REMAINDER -> session.sequenceDate == skip.date.toString() &&
                    Instant.ofEpochMilli(session.occurrenceAt) !in alarm.extraOccurrences
            }
        }
        val entry = HistoryEntry(alarmId = id, label = alarm.label, action = HistoryAction.SKIPPED, detail = detail)
        state.copy(
            skips = state.skips + skip,
            history = (state.history + entry).takeLast(2_000),
        ) to runtime.copy(sessions = remaining)
    }

    fun clearSkips(id: String): Result<Unit> = change { state, runtime ->
        val alarm = state.alarms.find { it.id == id } ?: error("Alarm no longer exists")
        val decision = Protection.checkSkip(state, alarm, Instant.now(), false)
        check(decision.allowed) { decision.reason }
        state.copy(
            skips = state.skips.filterNot { it.alarmId == id },
            history = state.history.filterNot { it.alarmId == id && it.action == HistoryAction.SKIPPED },
        )
    }

    fun saveTimer(label: String, durationMillis: Long, id: String? = null, start: Boolean = false): Result<Unit> = changeTimers { timers, now ->
        val name = label.trim()
        require(name.length <= MAX_TIMER_LABEL_LENGTH) { "Timer name must be at most $MAX_TIMER_LABEL_LENGTH characters" }
        require(durationMillis in 1..MAX_TIMER_DURATION_MILLIS) { "Set a timer duration up to 99:59:59" }
        val existing = id?.let { timerId -> timers.find { it.id == timerId } ?: error("Timer no longer exists") }
        check(existing != null || timers.size < MAX_TIMERS) { "Limit of $MAX_TIMERS timers reached" }
        val edited = when {
            existing == null -> CountdownTimer(label = name, durationMillis = durationMillis)
            existing.durationMillis == durationMillis -> existing.copy(label = name)
            else -> existing.reset().copy(label = name, durationMillis = durationMillis, remainingMillis = durationMillis)
        }
        val updated = if (start) edited.restart(now, newId()) else edited
        if (existing == null) timers + updated else timers.map { if (it.id == updated.id) updated else it }
    }

    fun startTimer(id: String): Result<Unit> = updateTimer(id) { timer, now ->
        when (timer.status) {
            TimerStatus.READY, TimerStatus.PAUSED -> timer.start(now, newId())
            TimerStatus.FINISHED -> timer.restart(now, newId())
            TimerStatus.RUNNING -> timer
        }
    }

    fun pauseTimer(id: String): Result<Unit> = updateTimer(id) { timer, now ->
        if (timer.status != TimerStatus.RUNNING) timer
        else if (timer.remainingAt(now) == 0L) timer.finish() else timer.pause(now)
    }

    fun restartTimer(id: String): Result<Unit> = updateTimer(id) { timer, now -> timer.restart(now, newId()) }

    fun resetTimer(id: String): Result<Unit> = updateTimer(id) { timer, _ -> timer.reset() }

    fun deleteTimer(id: String): Result<Unit> = changeTimers { timers, _ -> timers.filterNot { it.id == id } }

    private fun updateTimer(id: String, update: (CountdownTimer, TimerClock) -> CountdownTimer): Result<Unit> = changeTimers { timers, now ->
        check(timers.any { it.id == id }) { "Timer no longer exists" }
        timers.map { if (it.id == id) update(it, now) else it }
    }

    private fun changeTimers(change: (List<CountdownTimer>, TimerClock) -> List<CountdownTimer>): Result<Unit> = runCatching {
        // An expiration and a user edit both acquire the delivery lock before entering the repository.
        synchronized(TimerDelivery) {
            var obsoleteNotices = emptyList<CountdownTimer>()
            transaction { state, runtime ->
                val timers = change(runtime.timers, TimerDelivery.clock(context))
                val currentRuns = timers.associate { it.id to it.runId }
                obsoleteNotices = runtime.timers.filter { it.status == TimerStatus.FINISHED && it.runId != currentRuns[it.id] }
                state to runtime.copy(timers = timers)
            }
            for (timer in obsoleteNotices) TimerDelivery.cancelNotice(context, timer.id, requireNotNull(timer.runId))
            TimerDelivery.refresh(context)
        }
    }

    fun saveReminder(title: String, dueAt: Long, id: String? = null): Result<Unit> = changeReminders { reminders ->
        val name = title.trim()
        require(name.isNotEmpty()) { "Enter a reminder title" }
        require(name.length <= MAX_REMINDER_TITLE_LENGTH) { "Use at most $MAX_REMINDER_TITLE_LENGTH characters" }
        require(dueAt > System.currentTimeMillis()) { "Choose a future time" }
        if (id == null) {
            check(reminders.size < MAX_REMINDERS) { "Limit of $MAX_REMINDERS reminders" }
            reminders + Reminder(title = name, dueAt = dueAt)
        } else {
            check(reminders.any { it.id == id }) { "Reminder no longer exists" }
            reminders.map { if (it.id == id) Reminder(id = id, title = name, dueAt = dueAt) else it }
        }
    }

    fun completeReminder(id: String, expectedDueAt: Long? = null): Result<Unit> = changeReminders { reminders ->
        reminders.map { reminder ->
            if (reminder.id == id && (expectedDueAt == null || reminder.dueAt == expectedDueAt)) {
                reminder.copy(completed = true, noticeHandled = true)
            } else reminder
        }
    }

    fun deleteReminder(id: String): Result<Unit> = changeReminders { reminders -> reminders.filterNot { it.id == id } }

    private fun changeReminders(change: (List<Reminder>) -> List<Reminder>): Result<Unit> = runCatching {
        synchronized(ReminderDelivery) {
            transaction { state, runtime -> state to runtime.copy(reminders = change(runtime.reminders)) }
            ReminderDelivery.refresh(context)
        }
    }

    fun updateStopwatch(action: StopwatchAction, expectedRunId: String? = null): Result<Unit> = runCatching {
        synchronized(StopwatchNotification) {
            transaction { state, runtime ->
                check(expectedRunId == null || runtime.stopwatch.runId == expectedRunId && runtime.stopwatch.isRunning) {
                    "The stopwatch run has changed"
                }
                val stopwatch = runtime.stopwatch.apply(action, TimerDelivery.clock(context))
                state to runtime.copy(stopwatch = stopwatch)
            }
            StopwatchNotification.refresh(context)
        }
    }

    fun setWorldClockZone(zone: ZoneId, enabled: Boolean): Result<Unit> = runCatching {
        require(zone.id in worldClockZoneIds) { "Unknown time zone" }
        transaction { state, runtime ->
            val zones = worldClockZones(state.preferences)
            val updated = if (enabled) (zones + zone).distinct() else zones - zone
            state.copy(preferences = state.preferences + (WORLD_CLOCK_ZONES to updated.joinToString("\n") { it.id })) to runtime
        }
    }

    fun saveAlarmDefaults(values: Map<String, String>): Result<Unit> = change { state, runtime ->
        val defaults = values.toMap()
        val errors = Settings.validate(defaults)
        require(errors.isEmpty()) { errors.joinToString("; ") }
        val updated = state.copy(alarmDefaults = defaults)
        val changedKeys = (state.alarmDefaults.keys + defaults.keys).filter { state.alarmDefaults[it] != defaults[it] }
        if (changedKeys.isNotEmpty()) {
            for (alarm in state.alarms) {
                val before = state.resolve(alarm)
                val after = updated.resolve(alarm)
                if (changedKeys.any { before.string(it) != after.string(it) }) assertEditable(state, alarm, runtime)
            }
        }
        updated
    }

    fun updatePreferences(values: Map<String, String>): Result<Unit> = change { state, _ -> state.copy(preferences = state.preferences + values) }

    internal fun setNotificationEnabled(type: NotificationType, enabled: Boolean): Result<Unit> = runCatching {
        fun savePreference() = transaction { state, runtime ->
            val updated = state.copy(preferences = state.preferences + (type.key to enabled.toString()))
            val nextRuntime = when {
                enabled -> runtime
                type == NotificationType.MISSED_ALARMS -> runtime.copy(pendingMissedNotices = emptyList())
                type == NotificationType.FINISHED_TIMERS -> runtime.copy(timers = runtime.timers.map {
                    if (it.noticePending) it.copy(noticePending = false) else it
                })
                else -> runtime
            }
            updated to nextRuntime
        }
        when (type) {
            NotificationType.UPCOMING_ALARMS -> synchronized(UpcomingAlarmNotification) {
                savePreference()
                UpcomingAlarmNotification.publish(context)
            }
            NotificationType.MISSED_ALARMS -> synchronized(MissedAlarmNotifications) {
                savePreference()
                MissedAlarmNotifications.publish(context)
            }
            NotificationType.RUNNING_TIMERS, NotificationType.FINISHED_TIMERS -> synchronized(TimerDelivery) {
                savePreference()
                TimerDelivery.refresh(context)
            }
            NotificationType.RUNNING_STOPWATCH -> synchronized(StopwatchNotification) {
                savePreference()
                StopwatchNotification.refresh(context)
            }
            NotificationType.REMINDERS -> synchronized(ReminderDelivery) {
                savePreference()
                ReminderDelivery.refresh(context)
            }
        }
    }

    fun clearHistory(): Result<Unit> = mutate { state, runtime ->
        state.copy(history = emptyList()) to runtime.copy(pendingMissedNotices = emptyList())
    }

    @Synchronized
    fun exportJson(): String {
        var exported = state.value
        var text = StateCodec.encode(exported)
        while (text.toByteArray(Charsets.UTF_8).size > StateCodec.MAX_BACKUP_BYTES && exported.history.isNotEmpty()) {
            exported = exported.copy(history = exported.history.takeLast(exported.history.size / 2))
            text = StateCodec.encode(exported)
        }
        check(text.toByteArray(Charsets.UTF_8).size <= StateCodec.MAX_BACKUP_BYTES) { "Backup exceeds the 10 MB limit" }
        return text
    }

    internal fun importSettings(document: SettingsFile, selected: Set<String>): Result<Unit> = runCatching {
        mutate { state, runtime ->
            val updated = document.apply(state, selected)
            assertTransition(state, updated, runtime)
            updated to runtime
        }.getOrThrow()
        refreshClockTools()
    }

    fun importJson(text: String): Result<Unit> = runCatching {
        val imported = StateCodec.readBackup(text)
        if (restoreUnreadableStore(imported)) {
            AlarmScheduler.reschedule(context)
        } else {
            mutate { state, runtime ->
                assertTransition(state, imported, runtime)
                val oldSkips = state.skips.groupBy { it.alarmId }
                val newSkips = imported.skips.groupBy { it.alarmId }
                for (alarm in state.alarms) {
                    if (oldSkips[alarm.id] != newSkips[alarm.id]) {
                        val decision = Protection.checkSkip(state, alarm, Instant.now(), false)
                        check(decision.allowed) { decision.reason }
                    }
                }
                imported to runtime
            }.getOrThrow()
        }
        refreshClockTools()
    }

    @Synchronized
    private fun restoreUnreadableStore(imported: AppState): Boolean {
        if (mutableLoadError.value == null) return false
        val preserved = File(context.filesDir, "lunachime-unreadable-${System.currentTimeMillis()}.json")
        if (file.baseFile.exists()) file.baseFile.copyTo(preserved, overwrite = false)
        persist(imported, RuntimeState())
        mutableLoadError.value = null
        return true
    }

    private fun refreshClockTools() {
        TimerDelivery.refresh(context)
        ReminderDelivery.refresh(context)
        StopwatchNotification.refresh(context)
    }

    companion object {
        // Only the application-scoped device-protected context is retained.
        @SuppressLint("StaticFieldLeak")
        @Volatile
        private var instance: AppRepository? = null

        fun get(context: Context): AppRepository = instance ?: synchronized(this) {
            instance ?: AppRepository(context).also { instance = it }
        }
    }
}
