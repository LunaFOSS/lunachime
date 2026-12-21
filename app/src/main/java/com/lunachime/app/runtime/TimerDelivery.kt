package com.lunachime.app.runtime

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.lunachime.app.MainActivity
import com.lunachime.app.R
import com.lunachime.app.data.AppRepository
import com.lunachime.core.CountdownTimer
import com.lunachime.core.TimerClock
import com.lunachime.core.TimerStatus

internal object TimerDelivery {
    val CHANNEL = NotificationType.FINISHED_TIMERS.channelId
    const val EXPIRE = "com.lunachime.EXPIRE_TIMER"
    const val TIMER_ID = "timerId"
    const val RUN_ID = "runId"
    private const val NOTICE_ID = 3
    private const val RUNNING_NOTICE_ID = 4
    private const val INEXACT = "Exact alarms are off. Timer alerts may be delayed."
    private const val FAILED = "Android could not schedule the timer alert."

    fun clock(context: Context): TimerClock = TimerClock(
        wallMillis = System.currentTimeMillis(),
        elapsedMillis = SystemClock.elapsedRealtime(),
        bootCount = AlarmScheduler.bootCount(context),
    )

    @Synchronized
    fun refresh(context: Context, time: TimerClock? = null) {
        val repo = AppRepository.get(context)
        if (repo.loadError.value != null) return
        val now = time ?: clock(context)
        val preferences = repo.state.value.preferences
        val finishedEnabled = NotificationType.FINISHED_TIMERS.enabled(preferences)
        if (repo.runtime.value.timers.any { it.status == TimerStatus.RUNNING || (!finishedEnabled && it.noticePending) }) {
            repo.transaction { state, runtime ->
                val reconciled = runtime.timers.map { timer ->
                    val updated = when {
                        timer.status != TimerStatus.RUNNING -> timer
                        timer.remainingAt(now) == 0L -> timer.finish()
                        else -> timer.reconcile(now)
                    }
                    if (!finishedEnabled && updated.noticePending) updated.copy(noticePending = false) else updated
                }
                state to runtime.copy(timers = reconciled)
            }
        }

        val running = repo.runtime.value.timers.filter { it.status == TimerStatus.RUNNING }
        val next = running.minByOrNull { it.remainingAt(now) }
        val schedulingError = runCatching { schedule(context, next, now) }.getOrElse { FAILED }
        if (repo.runtime.value.timerSchedulingError != schedulingError) {
            repo.transaction { state, runtime -> state to runtime.copy(timerSchedulingError = schedulingError) }
        }

        val manager = context.getSystemService(NotificationManager::class.java)
        if (next != null && NotificationType.RUNNING_TIMERS.enabled(preferences)) {
            publishRunningNotice(context, manager, next, running.size, now)
        } else {
            manager.cancel(RUNNING_NOTICE_ID)
        }
        if (finishedEnabled) {
            publishNotices(context, repo)
        } else {
            manager.activeNotifications.filter { it.notification.channelId == CHANNEL }.forEach {
                manager.cancel(it.tag, it.id)
            }
        }
    }

    @Synchronized
    fun receive(context: Context, id: String, runId: String, now: TimerClock? = null) {
        val repo = AppRepository.get(context)
        if (repo.runtime.value.timers.none { it.id == id && it.runId == runId && it.status == TimerStatus.RUNNING }) return
        refresh(context, now)
    }

    @Synchronized
    fun cancelNotice(context: Context, id: String, runId: String) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.cancel(noticeTag(id, runId), NOTICE_ID)
    }

    fun alertsEnabled(context: Context): Boolean = alertsEnabled(context, CHANNEL)

    private fun alertsEnabled(context: Context, channelId: String): Boolean = NotificationManagerCompat.from(context).areNotificationsEnabled() &&
        context.getSystemService(NotificationManager::class.java).getNotificationChannel(channelId)?.importance != NotificationManager.IMPORTANCE_NONE

    private fun schedule(context: Context, timer: CountdownTimer?, now: TimerClock): String? {
        val manager = context.getSystemService(AlarmManager::class.java)
        // A single native slot is enough. Each wake finishes all due runs and schedules the next one.
        val intent = Intent(context, TimerReceiver::class.java).setAction(EXPIRE)
        if (timer == null) {
            PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)
                ?.let(manager::cancel)
            return null
        }
        val runId = checkNotNull(timer.runId)
        val operation = PendingIntent.getBroadcast(
            context, 0, intent.putExtra(TIMER_ID, timer.id).putExtra(RUN_ID, runId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val remaining = timer.remainingAt(now).coerceAtLeast(1L)
        if (Build.VERSION.SDK_INT < 31 || manager.canScheduleExactAlarms()) {
            try {
                // Alarm clocks avoid the while-idle rate limit between closely spaced timers.
                // Derive the wall deadline from elapsed remaining time after every clock change.
                manager.setAlarmClock(AlarmManager.AlarmClockInfo(now.wallMillis + remaining, openTimers(context, timer.id, runId)), operation)
                return null
            } catch (_: SecurityException) {
                // Permission can change between the capability check and registration.
            }
        }
        manager.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, now.elapsedMillis + remaining, operation)
        return INEXACT
    }

    private fun publishRunningNotice(
        context: Context,
        manager: NotificationManager,
        next: CountdownTimer,
        count: Int,
        now: TimerClock,
    ) {
        val type = NotificationType.RUNNING_TIMERS
        manager.createNotificationChannel(NotificationChannel(type.channelId, type.label, NotificationManager.IMPORTANCE_LOW).apply {
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        })
        if (!alertsEnabled(context, type.channelId)) {
            manager.cancel(RUNNING_NOTICE_ID)
            return
        }

        val notice = NotificationCompat.Builder(context, type.channelId)
            .setSmallIcon(R.drawable.ic_alarm)
            .setContentTitle(next.label.ifBlank { "Timer" })
            .setContentText(if (count == 1) "Timer running" else "$count timers running")
            .setContentIntent(openTimers(context, next.id, checkNotNull(next.runId)))
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setWhen(now.wallMillis + next.remainingAt(now))
            .setShowWhen(true)
            .setUsesChronometer(true)
            .setChronometerCountDown(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setOngoing(true)
            .build()
        runCatching { manager.notify(RUNNING_NOTICE_ID, notice) }
    }

    private fun publishNotices(context: Context, repo: AppRepository) {
        val pending = repo.runtime.value.timers.filter { it.status == TimerStatus.FINISHED && it.noticePending }
        if (pending.isEmpty() || !alertsEnabled(context)) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Timer alerts", NotificationManager.IMPORTANCE_HIGH).apply {
            setShowBadge(false)
            setSound(
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
            )
            enableVibration(true)
        })
        if (!alertsEnabled(context)) return

        val posted = mutableSetOf<Pair<String, String>>()
        for (timer in pending) {
            val runId = checkNotNull(timer.runId)
            val notification = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_alarm)
                .setContentTitle(timer.label.ifBlank { "Timer" })
                .setContentText("Timer finished")
                .setContentIntent(openTimers(context, timer.id, runId))
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setSilent(repo.runtime.value.active?.preview == false)
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
                .build()
            // Keep the notice identity stable across a process stop between posting and acknowledging it.
            if (runCatching { manager.notify(noticeTag(timer.id, runId), NOTICE_ID, notification) }.isSuccess) {
                posted += timer.id to runId
            }
        }
        if (posted.isEmpty()) return
        repo.transaction { state, runtime ->
            state to runtime.copy(timers = runtime.timers.map { timer ->
                val runId = timer.runId
                if (timer.noticePending && runId != null && (timer.id to runId) in posted) timer.copy(noticePending = false) else timer
            })
        }
    }

    private fun openTimers(context: Context, id: String, runId: String): PendingIntent = PendingIntent.getActivity(
        context, 0,
        Intent(context, MainActivity::class.java)
            .setAction(MainActivity.SHOW_TIMERS)
            .setData(Uri.Builder().scheme("lunachime").authority("timer").appendPath(id).appendPath(runId).build()),
        PendingIntent.FLAG_IMMUTABLE,
    )

    private fun noticeTag(id: String, runId: String): String = "timer:${Uri.encode(id)}:${Uri.encode(runId)}"
}

class TimerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TimerDelivery.EXPIRE) return
        val id = intent.getStringExtra(TimerDelivery.TIMER_ID) ?: return
        val runId = intent.getStringExtra(TimerDelivery.RUN_ID) ?: return
        dispatch(context, wakeTag = "timer") {
            runCatching { TimerDelivery.receive(context, id, runId) }
                .onFailure { Log.w("LunaChime", "Could not restore timer delivery", it) }
        }
    }
}
