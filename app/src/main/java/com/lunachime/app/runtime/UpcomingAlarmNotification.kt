package com.lunachime.app.runtime

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.format.DateUtils
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.lunachime.app.MainActivity
import com.lunachime.app.R
import com.lunachime.app.data.AppRepository
import com.lunachime.app.data.StateCodec
import com.lunachime.app.data.nextAlarmOccurrence
import com.lunachime.core.AlarmStage
import com.lunachime.core.AppState
import org.json.JSONObject
import java.time.Instant

internal object UpcomingAlarmNotification {
    private val type = NotificationType.UPCOMING_ALARMS
    private const val NOTIFICATION_ID = 6
    private const val WINDOW_MILLIS = 24L * 60 * 60_000
    private const val REPOST_DELAY_MILLIS = 30L * 60_000

    @Synchronized
    fun publish(context: Context, now: Long = System.currentTimeMillis()) {
        val repo = AppRepository.get(context)
        val manager = context.getSystemService(NotificationManager::class.java)
        val state = repo.state.value
        val runtime = repo.runtime.value
        runCatching {
            val next = if (repo.loadError.value == null && canShow(context, manager, state, runtime)) {
                nextAlarm(state, runtime, now)
            } else null
            if (next == null) {
                manager.cancel(NOTIFICATION_ID)
                scheduleRefresh(repo.context, null)
                return
            }

            val channel = NotificationChannel(type.channelId, type.label, NotificationManager.IMPORTANCE_LOW).apply {
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
            if (manager.getNotificationChannel(type.channelId)?.importance == NotificationManager.IMPORTANCE_NONE) {
                manager.cancel(NOTIFICATION_ID)
                scheduleRefresh(repo.context, null)
                return
            }
            val visibleAt = next.event.triggerAt - WINDOW_MILLIS
            if (visibleAt > now) {
                manager.cancel(NOTIFICATION_ID)
                scheduleRefresh(repo.context, visibleAt)
                return
            }
            scheduleRefresh(repo.context, null)

            val openUpcoming = PendingIntent.getActivity(
                context, 0, Intent(context, MainActivity::class.java).setAction(MainActivity.SHOW_UPCOMING),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val clockFormat = notificationClockFormat(state.preferences)
            val whenText = DateUtils.formatDateTime(
                context, next.event.triggerAt,
                DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_WEEKDAY or clockFormat,
            )
            val detail = listOfNotNull(next.stage, whenText).joinToString(" · ")
            val builder = NotificationCompat.Builder(context, type.channelId)
                .setSmallIcon(R.drawable.ic_alarm)
                .setContentTitle(next.label)
                .setContentText(detail)
                .setSubText("Upcoming alarm")
                .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
                .setContentIntent(openUpcoming)
                .setDeleteIntent(actionIntent(context, next.event, UpcomingAlarmActionReceiver.DISMISSED))
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setWhen(next.event.triggerAt)
                .setShowWhen(false)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
            val event = next.event
            if (event.sessionId == null) {
                val alarm = state.alarms.first { it.id == event.alarmId }
                val parent = Instant.ofEpochMilli(event.occurrenceAt)
                val first = nextAlarmOccurrence(alarm, state.skips, runtime, Instant.ofEpochMilli(now))
                if (event.stage != AlarmStage.POST && first?.at?.toEpochMilli() == event.occurrenceAt) {
                    builder.addAction(0, "+5 min", actionIntent(context, event, UpcomingAlarmActionReceiver.LATER))
                    if (parent.minusSeconds(300).toEpochMilli() > now) {
                        builder.addAction(0, "−5 min", actionIntent(context, event, UpcomingAlarmActionReceiver.EARLIER))
                    }
                }
                builder.addAction(0, "Skip", actionIntent(context, event, UpcomingAlarmActionReceiver.SKIP))
            }
            manager.notify(NOTIFICATION_ID, builder.build())
        }.onFailure { Log.w("LunaChime", "Could not update the upcoming alarm notification", it) }
    }

    @Synchronized
    fun onDismissed(context: Context, event: ScheduledEvent, now: Long = System.currentTimeMillis()) {
        val repo = AppRepository.get(context)
        val manager = context.getSystemService(NotificationManager::class.java)
        val state = repo.state.value
        val runtime = repo.runtime.value
        runCatching {
            if (repo.loadError.value != null || !canShow(context, manager, state, runtime)) return
            val next = nextAlarm(state, runtime, now)?.event ?: return
            val retryAt = now + REPOST_DELAY_MILLIS
            if (next == event && next.triggerAt <= now + WINDOW_MILLIS && retryAt < next.triggerAt) {
                scheduleRefresh(repo.context, retryAt)
            }
        }.onFailure { Log.w("LunaChime", "Could not schedule the upcoming alarm notification", it) }
    }

    private fun scheduleRefresh(context: Context, at: Long?) {
        val intent = Intent(context, UpcomingAlarmActionReceiver::class.java).setAction(UpcomingAlarmActionReceiver.REFRESH)
        val flags = PendingIntent.FLAG_IMMUTABLE or (if (at == null) PendingIntent.FLAG_NO_CREATE else 0)
        val operation = PendingIntent.getBroadcast(context, 0, intent, flags) ?: return
        val manager = context.getSystemService(AlarmManager::class.java)
        // This is an inexact, non-wakeup refresh for the notice. The actual alarm has its own exact delivery.
        if (at == null) manager.cancel(operation) else manager.set(AlarmManager.RTC, at, operation)
    }

    private fun actionIntent(context: Context, event: ScheduledEvent, action: String): PendingIntent {
        val uri = Uri.Builder().scheme("lunachime").authority("upcoming")
            .appendPath(event.alarmId).appendPath(event.stage.name)
            .appendPath(event.occurrenceAt.toString()).appendPath(event.triggerAt.toString()).build()
        val intent = Intent(context, UpcomingAlarmActionReceiver::class.java).setAction(action).setData(uri)
            .putExtra(UpcomingAlarmActionReceiver.EVENT, StateCodec.event(event).toString())
        return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun canShow(context: Context, manager: NotificationManager, state: AppState, runtime: RuntimeState): Boolean {
        if (!type.enabled(state.preferences) || !NotificationManagerCompat.from(context).areNotificationsEnabled() ||
            manager.getNotificationChannel(type.channelId)?.importance == NotificationManager.IMPORTANCE_NONE) return false
        // Delivery errors can coexist with other alarms whose exact registrations succeeded.
        val error = runtime.schedulingError
        if (error != null && !error.startsWith(RINGING_SERVICE_ERROR)) return false
        return Build.VERSION.SDK_INT < 31 || context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
    }

    private data class UpcomingAlarm(val event: ScheduledEvent, val label: String, val stage: String?)

    private fun nextAlarm(state: AppState, runtime: RuntimeState, now: Long): UpcomingAlarm? {
        val delivered = runtime.delivered.toHashSet()
        return runtime.scheduled.asSequence()
            .filter { it.triggerAt > now && it.key !in delivered }
            .sortedBy { it.triggerAt }
            .firstNotNullOfOrNull { event ->
                val sessionId = event.sessionId
                if (sessionId != null) {
                    val snooze = runtime.sessions.find { it.id == sessionId && it.status == SessionStatus.SNOOZED && !it.preview }
                        ?.takeIf { it.wakeAt == event.triggerAt && it.occurrenceAt == event.occurrenceAt && it.alarmId == event.alarmId && it.stage == event.stage }
                    snooze?.let { UpcomingAlarm(event, it.label, "Snoozed") }
                } else {
                    state.alarms.find { it.id == event.alarmId && AlarmScheduler.validEvent(state, event) }?.let { alarm ->
                        val stage = when (event.stage) {
                            AlarmStage.PRE -> "Pre-alarm"
                            AlarmStage.POST -> "Post-alarm"
                            AlarmStage.MAIN -> null
                        }
                        UpcomingAlarm(event, alarm.label, stage)
                    }
                }
            }
    }
}

class UpcomingAlarmActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action !in setOf(SKIP, LATER, EARLIER, REFRESH, DISMISSED)) return
        val app = context.applicationContext
        dispatch(context) {
            try {
                if (action == REFRESH) {
                    UpcomingAlarmNotification.publish(app)
                    return@dispatch
                }
                val payload = intent.getStringExtra(EVENT) ?: return@dispatch
                val event = StateCodec.readEvent(JSONObject(payload))
                if (action == DISMISSED) {
                    UpcomingAlarmNotification.onDismissed(app, event)
                    return@dispatch
                }
                val repository = AppRepository.get(app)
                val result = if (action == SKIP) repository.skipUpcoming(event) else {
                    val at = Instant.ofEpochMilli(event.occurrenceAt)
                    val target = at.plusSeconds(if (action == LATER) 300 else -300)
                    repository.adjustNextOccurrence(event.alarmId, at, target, allowCrossing = true, event = event)
                }
                result.onFailure { error ->
                    Handler(Looper.getMainLooper()).post {
                        Toast.makeText(app, error.message ?: "Could not update alarm", Toast.LENGTH_SHORT).show()
                    }
                    UpcomingAlarmNotification.publish(app)
                }
            } catch (error: Exception) {
                Log.w("LunaChime", "Could not apply upcoming alarm action", error)
            }
        }
    }

    companion object {
        internal const val EVENT = "upcomingEvent"
        internal const val SKIP = "com.lunachime.SKIP_UPCOMING"
        internal const val LATER = "com.lunachime.DELAY_UPCOMING"
        internal const val EARLIER = "com.lunachime.ADVANCE_UPCOMING"
        internal const val DISMISSED = "com.lunachime.DISMISS_UPCOMING_NOTICE"
        internal const val REFRESH = "com.lunachime.REFRESH_UPCOMING"
    }
}
