package com.lunachime.app.data

import com.lunachime.app.runtime.*
import com.lunachime.core.*
import org.json.JSONArray
import org.json.JSONObject

internal object RuntimeCodec {
    fun encode(r: RuntimeState) = JSONObject().apply {
        put("delivered", JSONArray(r.delivered))
        put("schedulingError", r.schedulingError)
        put("startedSequences", JSONArray(r.startedSequences))
        if (r.usedOnceAlarmIds.isNotEmpty()) put("usedOnceAlarmIds", JSONArray(r.usedOnceAlarmIds))
        put("lastScheduleScanAt", r.lastScheduleScanAt)
        put("scheduleEligibleAfter", JSONObject(r.scheduleEligibleAfter))
        if (r.timers.isNotEmpty()) put("timers", JSONArray(r.timers.map(::timer)))
        put("timerSchedulingError", r.timerSchedulingError)
        if (r.stopwatch != StopwatchState()) put("stopwatch", stopwatch(r.stopwatch))
        if (r.reminders.isNotEmpty()) put("reminders", JSONArray(r.reminders.map(::reminder)))
        put("reminderSchedulingError", r.reminderSchedulingError)
        put("pendingMissedNotices", JSONArray(r.pendingMissedNotices.map(::missedNotice)))
        r.clockAnchor?.let { put("clockAnchor", clock(it.wallMillis, it.elapsedMillis, it.bootCount)) }
        put("countdownDeadlines", JSONObject().apply {
            for ((id, deadline) in r.countdownDeadlines) {
                put(id, clock(deadline.wallMillis, deadline.elapsedMillis, deadline.bootCount))
            }
        })
        put("scheduled", JSONArray(r.scheduled.map(StateCodec::event)))
        put("sessions", JSONArray(r.sessions.map(::session)))
    }

    fun read(o: JSONObject) = RuntimeState(
        sessions = o.objects("sessions").map(::readSession),
        delivered = o.strings("delivered"),
        scheduled = o.objects("scheduled").map(StateCodec::readEvent),
        schedulingError = o.nullableString("schedulingError"),
        startedSequences = o.strings("startedSequences"),
        usedOnceAlarmIds = o.strings("usedOnceAlarmIds").toSet(),
        clockAnchor = o.optJSONObject("clockAnchor")?.let { ClockAnchor(it.getLong("wallMillis"), it.getLong("elapsedMillis"), it.getInt("bootCount")) },
        countdownDeadlines = o.optJSONObject("countdownDeadlines")?.let { values ->
            values.keys().asSequence().associateWith { id ->
                val deadline = values.getJSONObject(id)
                TimerDeadline(deadline.getLong("wallMillis"), deadline.getLong("elapsedMillis"), deadline.getInt("bootCount"))
            }
        }.orEmpty(),
        lastScheduleScanAt = if (o.isNull("lastScheduleScanAt")) null else o.getLong("lastScheduleScanAt"),
        scheduleEligibleAfter = o.optJSONObject("scheduleEligibleAfter")?.let { values ->
            values.keys().asSequence().associateWith { values.getLong(it) }
        }.orEmpty(),
        pendingMissedNotices = o.objects("pendingMissedNotices").map(::readMissedNotice),
        timers = o.objects("timers").map(::readTimer).also { timers ->
            require(timers.size <= MAX_TIMERS) { "Too many timers" }
            require(timers.map { it.id }.distinct().size == timers.size) { "Duplicate timer IDs" }
        },
        timerSchedulingError = o.nullableString("timerSchedulingError"),
        stopwatch = o.optJSONObject("stopwatch")?.let(::readStopwatch) ?: StopwatchState(),
        reminders = o.objects("reminders").map(::readReminder).also { reminders ->
            require(reminders.size <= MAX_REMINDERS) { "Too many reminders" }
            require(reminders.map { it.id }.distinct().size == reminders.size) { "Duplicate reminder IDs" }
        },
        reminderSchedulingError = o.nullableString("reminderSchedulingError"),
    )

    private fun missedNotice(notice: MissedAlarmNotice) = JSONObject().apply {
        put("key", notice.key)
        put("alarmId", notice.alarmId)
        put("label", notice.label)
        put("triggerAt", notice.triggerAt)
        put("stage", notice.stage.name)
        put("blocker", notice.blocker)
        put("snooze", notice.snooze)
    }

    private fun readMissedNotice(o: JSONObject) = MissedAlarmNotice(
        key = o.getString("key"),
        alarmId = o.getString("alarmId"),
        label = o.getString("label"),
        triggerAt = o.getLong("triggerAt"),
        stage = AlarmStage.valueOf(o.getString("stage")),
        blocker = o.nullableString("blocker"),
        snooze = o.getBoolean("snooze"),
    )

    private fun session(value: AlarmSession) = JSONObject().apply {
        put("id", value.id)
        put("alarmId", value.alarmId)
        put("label", value.label)
        put("message", value.message)
        put("occurrenceAt", value.occurrenceAt)
        put("sequenceDate", value.sequenceDate)
        put("stage", value.stage.name)
        put("values", JSONObject(value.values))
        put("status", value.status.name)
        put("startedAt", value.startedAt)
        put("snoozeCount", value.snoozeCount)
        put("wakeAt", value.wakeAt)
        put("pendingAction", value.pendingAction)
        put("preview", value.preview)
        put("systemVolumeBase", value.systemVolumeBase)
        put("elapsedWakeAt", value.elapsedWakeAt)
        put("bootCount", value.bootCount)
        value.challenge?.let { challenge ->
            put("challenge", JSONObject().apply {
                put("type", challenge.type)
                put("prompt", challenge.prompt)
                put("answer", challenge.answer)
                put("completed", challenge.completed)
                put("taps", challenge.taps)
                put("createdAt", challenge.createdAt)
            })
        }
    }

    private fun readSession(o: JSONObject) = AlarmSession(
        id = o.getString("id"),
        alarmId = o.getString("alarmId"),
        label = o.getString("label"),
        message = o.getString("message"),
        occurrenceAt = o.getLong("occurrenceAt"),
        sequenceDate = o.getString("sequenceDate"),
        stage = AlarmStage.valueOf(o.getString("stage")),
        values = o.stringMap("values"),
        status = SessionStatus.valueOf(o.getString("status")),
        startedAt = o.getLong("startedAt"),
        snoozeCount = o.getInt("snoozeCount"),
        wakeAt = o.getLong("wakeAt"),
        pendingAction = o.getString("pendingAction"),
        preview = o.getBoolean("preview"),
        systemVolumeBase = if (o.isNull("systemVolumeBase")) null else o.getInt("systemVolumeBase"),
        elapsedWakeAt = if (o.isNull("elapsedWakeAt")) null else o.getLong("elapsedWakeAt"),
        bootCount = if (o.isNull("bootCount")) null else o.getInt("bootCount"),
        challenge = o.optJSONObject("challenge")?.let {
            ChallengeState(
                type = it.getString("type"),
                prompt = it.getString("prompt"),
                answer = it.getString("answer"),
                completed = it.getInt("completed"),
                taps = it.getInt("taps"),
                createdAt = it.getLong("createdAt"),
            )
        },
    )

    private fun clock(wallMillis: Long, elapsedMillis: Long, bootCount: Int) = JSONObject()
        .put("wallMillis", wallMillis)
        .put("elapsedMillis", elapsedMillis)
        .put("bootCount", bootCount)

    private fun stopwatch(value: StopwatchState) = JSONObject().apply {
        put("elapsedMillis", value.elapsedMillis)
        put("laps", JSONArray(value.laps))
        value.runId?.let { put("runId", it) }
        value.runningSince?.let {
            put("runningSince", clock(it.wallMillis, it.elapsedMillis, it.bootCount))
        }
    }

    private fun readStopwatch(o: JSONObject): StopwatchState {
        val laps = o.optJSONArray("laps")
        require(laps == null || laps.length() <= MAX_STOPWATCH_LAPS) { "Too many stopwatch laps" }
        val start = o.optJSONObject("runningSince")?.let {
            TimerClock(it.getLong("wallMillis"), it.getLong("elapsedMillis"), it.getInt("bootCount"))
        }
        return StopwatchState(
            elapsedMillis = o.getLong("elapsedMillis"),
            laps = laps?.let { values -> (0 until values.length()).map(values::getLong) }.orEmpty(),
            runningSince = start,
            runId = o.nullableString("runId"),
        )
    }

    private fun reminder(value: Reminder) = JSONObject().apply {
        put("id", value.id)
        put("title", value.title)
        put("dueAt", value.dueAt)
        if (value.completed) put("completed", true)
        if (value.noticeHandled) put("noticeHandled", true)
    }

    private fun readReminder(o: JSONObject) = Reminder(
        id = o.getString("id"),
        title = o.getString("title"),
        dueAt = o.getLong("dueAt"),
        completed = o.optBoolean("completed"),
        noticeHandled = o.optBoolean("noticeHandled"),
    )

    private fun timer(value: CountdownTimer) = JSONObject().apply {
        put("id", value.id)
        put("label", value.label)
        put("durationMillis", value.durationMillis)
        put("status", value.status.name)
        put("remainingMillis", value.remainingMillis)
        put("runId", value.runId)
        if (value.noticePending) put("noticePending", true)
        value.deadline?.let { deadline ->
            put("deadline", clock(deadline.wallMillis, deadline.elapsedMillis, deadline.bootCount))
        }
    }

    private fun readTimer(o: JSONObject) = CountdownTimer(
        id = o.getString("id"),
        label = o.optString("label"),
        durationMillis = o.getLong("durationMillis"),
        status = TimerStatus.valueOf(o.getString("status")),
        remainingMillis = o.getLong("remainingMillis"),
        runId = o.nullableString("runId"),
        noticePending = o.optBoolean("noticePending"),
        deadline = o.optJSONObject("deadline")?.let {
            TimerClock(it.getLong("wallMillis"), it.getLong("elapsedMillis"), it.getInt("bootCount"))
        },
    )
}
