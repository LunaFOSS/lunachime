package com.lunachime.app.runtime

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.net.toUri
import com.lunachime.app.MainActivity
import com.lunachime.app.R
import com.lunachime.app.data.AppRepository
import com.lunachime.app.data.StateCodec
import com.lunachime.core.*
import org.json.JSONObject
import java.time.Instant

object AlarmScheduler {
    @Synchronized
    fun reschedule(context: Context, recovering: Boolean = false) {
        val repo = AppRepository.get(context)
        if (repo.loadError.value != null) return
        val manager = context.getSystemService(AlarmManager::class.java)
        val now = System.currentTimeMillis()
        var previous = emptyList<ScheduledEvent>()
        var events = emptyList<ScheduledEvent>()
        repo.transaction { state, runtime ->
            val (clockState, clockRuntime) = ClockReconciler.reconcile(state, runtime, now, SystemClock.elapsedRealtime(), bootCount(context))
            val (updated, scanned) = MissedAlarmRecovery.scan(clockState, clockRuntime, now, recovering)
            previous = scanned.scheduled
            events = nextEvents(updated, scanned, now)
            repo.removeFinishedOnceAlarms(updated, scanned.copy(scheduled = events)).also { (_, cleaned) ->
                events = cleaned.scheduled
            }
        }

        try {
            check(Build.VERSION.SDK_INT < 31 || manager.canScheduleExactAlarms()) {
                "Exact alarms are disabled. Enable Alarms & reminders for ${context.getString(R.string.app_name)}."
            }
            val slots = events.mapTo(mutableSetOf()) { it.slot }
            previous.filterNot { it.slot in slots }.forEach { manager.cancel(operation(context, it)) }
            if (events.isNotEmpty()) {
                val show = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                events.forEach { event ->
                    manager.setAlarmClock(AlarmManager.AlarmClockInfo(event.triggerAt.coerceAtLeast(now + 500), show), operation(context, event))
                }
            }
            setSchedulingError(repo, null)
        } catch (error: Exception) {
            setSchedulingError(repo, error.message ?: "Unable to schedule alarms")
        } finally {
            UpcomingAlarmNotification.publish(context)
            MissedAlarmNotifications.publish(context)
        }
    }

    private fun nextEvents(state: AppState, runtime: RuntimeState, now: Long): List<ScheduledEvent> = buildList {
        val delivered = runtime.delivered.toHashSet()
        val registered = runtime.scheduled.filter { it.sessionId == null }.associateBy { it.slot }
        for (rule in alarmRules(state, runtime.usedOnceAlarmIds)) {
            val overdue = registered[rule.slot]?.takeIf { event ->
                event.triggerAt <= now && now - event.triggerAt <= DELIVERY_GRACE_MILLIS &&
                    event.key !in delivered && validEvent(state, event)
            }
            if (overdue != null) {
                add(overdue)
                continue
            }
            var after = Instant.ofEpochMilli(now - rule.offsetMillis)
            while (true) {
                val occurrence = Recurrence.nextOccurrence(rule.alarm, after, rule.skips) ?: break
                if (rule.key(occurrence) !in delivered) {
                    add(rule.event(occurrence))
                    break
                }
                after = occurrence.at
            }
        }
        for (session in runtime.sessions) {
            if (session.status == SessionStatus.SNOOZED) add(session.snoozeEvent())
        }
    }

    private fun setSchedulingError(repo: AppRepository, error: String?) {
        fun desired(previous: String?) = error ?: previous?.takeIf { it.startsWith(RINGING_SERVICE_ERROR) }
        val existing = repo.runtime.value.schedulingError
        if (desired(existing) == existing) return
        repo.transaction { state, runtime -> state to runtime.copy(schedulingError = desired(runtime.schedulingError)) }
    }

    @Synchronized internal fun reconcileClock(context: Context) {
        val repo = AppRepository.get(context)
        if (repo.loadError.value != null) return
        val wall = System.currentTimeMillis()
        val elapsed = SystemClock.elapsedRealtime()
        val boot = bootCount(context)
        repo.transaction { state, runtime ->
            ClockReconciler.reconcile(state, runtime, wall, elapsed, boot)
        }
    }

    internal fun bootCount(context: Context): Int = android.provider.Settings.Global.getInt(context.contentResolver, android.provider.Settings.Global.BOOT_COUNT, -1)

    internal fun validEvent(state: AppState, event: ScheduledEvent): Boolean {
        val alarm = state.alarms.find { it.id == event.alarmId && it.enabled } ?: return false
        val occurrence = Recurrence.nextOccurrence(alarm, Instant.ofEpochMilli(event.occurrenceAt - 1), event.stage.skipsForStage(state.skips)) ?: return false
        if (occurrence.at.toEpochMilli() != event.occurrenceAt) return false
        val settings = state.resolve(alarm)
        val offset = event.stage.triggerOffset(settings) ?: return false
        return event.triggerAt == event.occurrenceAt + offset
    }

    private fun operation(context: Context, event: ScheduledEvent): PendingIntent {
        val intent = Intent(context, AlarmReceiver::class.java)
            .setAction("com.lunachime.FIRE")
            .setData("lunachime://alarm/${Uri.encode(event.slot)}".toUri())
            .putExtra("event", StateCodec.event(event).toString())
        return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val payload = intent.getStringExtra("event") ?: return
        dispatch(context, wakeTag = "delivery") {
            AlarmRuntime.receive(context, StateCodec.readEvent(JSONObject(payload)))
        }
    }
}

class RestoreReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val exactAccessChanged = Build.VERSION.SDK_INT >= 31 &&
            intent.action == AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED
        if (!exactAccessChanged && intent.action !in restoreActions) return
        dispatch(context) {
            val repo = AppRepository.get(context)
            if (repo.loadError.value != null) return@dispatch
            runCatching { TimerDelivery.refresh(context) }
                .onFailure { Log.w("LunaChime", "Could not restore timers", it) }
            // Deliver interrupted rings through a fresh exact alarm, including after boot.
            AlarmScheduler.reconcileClock(context)
            if (!RingingService.running) {
                repo.transaction { state, runtime -> state to runtime.deferRinging(context, delayMillis = 1_000) }
            }
            AlarmScheduler.reschedule(context, recovering = true)
            runCatching { ReminderDelivery.refresh(context) }
                .onFailure { Log.w("LunaChime", "Could not restore reminders", it) }
            runCatching { StopwatchNotification.refresh(context) }
                .onFailure { Log.w("LunaChime", "Could not restore stopwatch notification", it) }
        }
    }

    private companion object {
        val restoreActions = setOf(
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_USER_UNLOCKED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
        )
    }
}
