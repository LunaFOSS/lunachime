package com.lunachime.app.runtime

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.text.format.DateUtils
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.lunachime.app.MainActivity
import com.lunachime.app.R
import com.lunachime.app.data.AppRepository
import com.lunachime.core.AlarmStage
import com.lunachime.core.AppState
import com.lunachime.core.HistoryAction
import com.lunachime.core.HistoryEntry
import java.time.Instant

internal fun recordMissed(
    state: AppState,
    runtime: RuntimeState,
    notices: List<MissedAlarmNotice>,
): Pair<AppState, RuntimeState> {
    if (notices.isEmpty()) return state to runtime
    val accountedFor = (runtime.delivered + runtime.pendingMissedNotices.map { it.key }).toHashSet()
    val fresh = notices.filter { accountedFor.add(it.key) }
    if (fresh.isEmpty()) return state to runtime
    val history = fresh.map {
        HistoryEntry(
            alarmId = it.alarmId,
            label = it.displayLabel,
            at = Instant.ofEpochMilli(it.triggerAt),
            action = HistoryAction.MISSED,
            detail = it.blocker?.let { name -> "$name was already ringing" } ?: "Alarm did not ring",
        )
    }
    return state.copy(history = (state.history + history).takeLast(2000)) to runtime.copy(
        delivered = (runtime.delivered + fresh.map { it.key }).takeLast(8000),
        pendingMissedNotices = if (NotificationType.MISSED_ALARMS.enabled(state.preferences)) {
            (runtime.pendingMissedNotices + fresh).takeLast(2000)
        } else emptyList(),
    )
}

private val MissedAlarmNotice.displayLabel: String
    get() = when {
        snooze -> "$label (snooze)"
        stage == AlarmStage.PRE -> "$label (pre-alarm)"
        stage == AlarmStage.POST -> "$label (post-alarm)"
        else -> label
    }

internal object MissedAlarmNotifications {
    val CHANNEL = NotificationType.MISSED_ALARMS.channelId
    private const val NOTIFICATION_ID = 2
    private const val MAX_PREVIEW_LINES = 6

    @Synchronized
    fun publish(context: Context) {
        val repo = AppRepository.get(context)
        val pending = repo.runtime.value.pendingMissedNotices
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!NotificationType.MISSED_ALARMS.enabled(repo.state.value.preferences)) {
            manager.activeNotifications.filter { it.notification.channelId == CHANNEL }.forEach { manager.cancel(it.tag, it.id) }
            if (pending.isNotEmpty()) repo.transaction { state, runtime ->
                state to if (NotificationType.MISSED_ALARMS.enabled(state.preferences)) runtime else runtime.copy(pendingMissedNotices = emptyList())
            }
            return
        }
        if (pending.isEmpty() || !NotificationManagerCompat.from(context).areNotificationsEnabled()) return
        val posted = runCatching {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Missed alarms", NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
            })
            if (manager.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE) return
            val clockFormat = notificationClockFormat(repo.state.value.preferences)
            val latest = pending.sortedByDescending { it.triggerAt }
            val title = if (latest.size == 1) "Missed alarm: ${latest.first().displayLabel}" else "${latest.size} missed alarms"
            val openHistory = PendingIntent.getActivity(
                context, 0, Intent(context, MainActivity::class.java).setAction(MainActivity.SHOW_ALARM_HISTORY),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val builder = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_alarm)
                .setContentTitle(title)
                .setContentText(line(context, latest.first(), clockFormat))
                .setContentIntent(openHistory)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setWhen(latest.first().triggerAt)
            if (latest.size == 1) {
                builder.setStyle(NotificationCompat.BigTextStyle().bigText(line(context, latest.first(), clockFormat)))
            } else {
                val style = NotificationCompat.InboxStyle()
                latest.take(MAX_PREVIEW_LINES).forEach { style.addLine(line(context, it, clockFormat)) }
                if (latest.size > MAX_PREVIEW_LINES) style.setSummaryText("View all in alarm history")
                builder.setStyle(style)
            }
            // Keep the batch identity stable if the app stops between posting and persisting the acknowledgement.
            manager.notify("missed:${pending.last().triggerAt}:${pending.hashCode()}", NOTIFICATION_ID, builder.build())
        }.isSuccess
        if (posted) {
            val keys = pending.mapTo(mutableSetOf()) { it.key }
            repo.transaction { state, runtime ->
                state to runtime.copy(pendingMissedNotices = runtime.pendingMissedNotices.filterNot { it.key in keys })
            }
        }
    }

    private fun line(context: Context, notice: MissedAlarmNotice, clockFormat: Int): String {
        val time = DateUtils.formatDateTime(context, notice.triggerAt, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or clockFormat)
        return notice.blocker?.let { "${notice.displayLabel} was due ${time}. $it was already ringing." }
            ?: "${notice.displayLabel} was due ${time}."
    }
}
