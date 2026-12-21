package com.lunachime.app.runtime

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.format.DateUtils
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.lunachime.app.MainActivity
import com.lunachime.app.R
import com.lunachime.app.data.AppRepository
import com.lunachime.core.Reminder

internal object ReminderDelivery {
    const val DUE = "com.lunachime.REMINDER_DUE"
    const val COMPLETE = "com.lunachime.COMPLETE_REMINDER"
    const val ID = "reminderId"
    const val DEADLINE = "reminderDueAt"
    private const val NOTICE_ID = 17
    private val type = NotificationType.REMINDERS

    @Synchronized
    fun refresh(context: Context, now: Long = System.currentTimeMillis()) {
        val repository = AppRepository.get(context)
        if (repository.loadError.value != null) return
        val reminders = repository.runtime.value.reminders.filterNot { it.completed }
        val upcoming = reminders.filter { it.dueAt > now }
        val error = runCatching { schedule(context, upcoming.minOfOrNull { it.dueAt }) }
            .getOrElse { "Android could not schedule reminders." }
        if (error != repository.runtime.value.reminderSchedulingError) {
            repository.transaction { state, runtime -> state to runtime.copy(reminderSchedulingError = error) }
        }

        val manager = context.getSystemService(NotificationManager::class.java)
        val enabled = type.enabled(repository.state.value.preferences)
        val due = reminders.filter { it.dueAt <= now }
        val currentTags = if (enabled) due.mapTo(mutableSetOf(), ::tag) else emptySet()
        manager.activeNotifications.forEach { notice ->
            if (notice.notification.channelId == type.channelId && notice.tag !in currentTags) {
                manager.cancel(notice.tag, notice.id)
            }
        }

        val pending = due.filterNot { it.noticeHandled }
        if (pending.isEmpty()) return
        val handled = if (enabled) post(context, manager, pending, notificationClockFormat(repository.state.value.preferences)) else pending
        if (handled.isNotEmpty()) {
            val deadlines = handled.associate { it.id to it.dueAt }
            repository.transaction { state, runtime -> state to runtime.copy(reminders = runtime.reminders.map { reminder ->
                if (deadlines[reminder.id] == reminder.dueAt) reminder.copy(noticeHandled = true) else reminder
            }) }
        }
    }

    private fun schedule(context: Context, at: Long?): String? {
        val manager = context.getSystemService(AlarmManager::class.java)
        val intent = Intent(context, ReminderReceiver::class.java).setAction(DUE)
        if (at == null) {
            PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE)
                ?.let(manager::cancel)
            return null
        }
        val operation = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
        if (Build.VERSION.SDK_INT < 31 || manager.canScheduleExactAlarms()) {
            try {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, operation)
                return null
            } catch (_: SecurityException) {
                // Exact-alarm access may change after the capability check.
            }
        }
        manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, operation)
        return "Exact alarms are off. Reminder notifications may be delayed."
    }

    private fun post(context: Context, manager: NotificationManager, pending: List<Reminder>, clockFormat: Int): List<Reminder> {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return emptyList()
        val channel = reminderChannel(manager)
        if (channel.importance == NotificationManager.IMPORTANCE_NONE) return emptyList()
        return pending.filter { reminder ->
            val notice = NotificationCompat.Builder(context, channel.id)
                .setSmallIcon(R.drawable.ic_alarm)
                .setContentTitle(reminder.title)
                .setContentText(DateUtils.formatDateTime(context, reminder.dueAt, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or clockFormat))
                .setSubText("Reminder")
                .setContentIntent(PendingIntent.getActivity(
                    context, 0, Intent(context, MainActivity::class.java).setAction(MainActivity.SHOW_REMINDERS),
                    PendingIntent.FLAG_IMMUTABLE,
                ))
                .addAction(0, "Complete", completionIntent(context, reminder))
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setWhen(reminder.dueAt)
                .setShowWhen(false)
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
                .build()
            runCatching { manager.notify(tag(reminder), NOTICE_ID, notice) }.isSuccess
        }
    }

    private fun reminderChannel(manager: NotificationManager): NotificationChannel {
        manager.getNotificationChannel(type.channelId)?.let { return it }

        // Android keeps channel importance and sound once a channel has been registered.
        val channel = NotificationChannel(type.channelId, type.label, NotificationManager.IMPORTANCE_DEFAULT).apply {
            val audio = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
            setSound(Settings.System.DEFAULT_NOTIFICATION_URI, audio)
            enableVibration(false)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
        return manager.getNotificationChannel(channel.id) ?: channel
    }

    private fun completionIntent(context: Context, reminder: Reminder): PendingIntent = PendingIntent.getBroadcast(
        context, 0, Intent(context, ReminderReceiver::class.java)
            .setAction(COMPLETE)
            .setData(Uri.Builder().scheme("lunachime").authority("reminder").appendPath(reminder.id).appendPath(reminder.dueAt.toString()).build())
            .putExtra(ID, reminder.id)
            .putExtra(DEADLINE, reminder.dueAt),
        PendingIntent.FLAG_IMMUTABLE,
    )

    private fun tag(reminder: Reminder): String = "reminder:${reminder.id}:${reminder.dueAt}"
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in setOf(ReminderDelivery.DUE, ReminderDelivery.COMPLETE)) return
        dispatch(context, wakeTag = "reminder") {
            try {
                when (intent.action) {
                    ReminderDelivery.DUE -> ReminderDelivery.refresh(context)
                    ReminderDelivery.COMPLETE -> {
                        val id = intent.getStringExtra(ReminderDelivery.ID) ?: return@dispatch
                        val deadline = intent.getLongExtra(ReminderDelivery.DEADLINE, 0)
                        if (deadline > 0) AppRepository.get(context).completeReminder(id, deadline).getOrThrow()
                    }
                }
            } catch (error: Exception) {
                Log.w("LunaChime", "Could not update reminders", error)
            }
        }
    }
}
