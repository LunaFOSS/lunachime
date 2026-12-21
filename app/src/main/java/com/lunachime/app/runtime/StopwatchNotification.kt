package com.lunachime.app.runtime

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.lunachime.app.MainActivity
import com.lunachime.app.R
import com.lunachime.app.data.AppRepository
import com.lunachime.core.MAX_STOPWATCH_LAPS
import com.lunachime.core.StopwatchAction
import com.lunachime.core.TimerClock

internal object StopwatchNotification {
    private const val NOTIFICATION_ID = 7
    private val type = NotificationType.RUNNING_STOPWATCH

    @Synchronized
    fun refresh(context: Context, clock: TimerClock = TimerDelivery.clock(context)) {
        val repository = AppRepository.get(context)
        val manager = context.getSystemService(NotificationManager::class.java)
        val stopwatch = repository.runtime.value.stopwatch
        val runId = stopwatch.runId
        runCatching {
            if (repository.loadError.value != null || !stopwatch.isRunning || runId == null ||
                !type.enabled(repository.state.value.preferences) || !NotificationManagerCompat.from(context).areNotificationsEnabled()
            ) {
                manager.cancel(NOTIFICATION_ID)
                return
            }

            manager.createNotificationChannel(NotificationChannel(type.channelId, type.label, NotificationManager.IMPORTANCE_LOW).apply {
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            })
            if (manager.getNotificationChannel(type.channelId)?.importance == NotificationManager.IMPORTANCE_NONE) {
                manager.cancel(NOTIFICATION_ID)
                return
            }

            val open = PendingIntent.getActivity(context, 0,
                Intent(context, MainActivity::class.java).setAction(MainActivity.SHOW_STOPWATCH), PendingIntent.FLAG_IMMUTABLE)
            val notice = NotificationCompat.Builder(context, type.channelId)
                .setSmallIcon(R.drawable.ic_stopwatch)
                .setContentTitle("Stopwatch")
                .setContentIntent(open)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .setWhen(clock.wallMillis - stopwatch.elapsedAt(clock))
                .setShowWhen(true)
                .setUsesChronometer(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setOngoing(true)
                .addAction(0, "Pause", actionIntent(context, StopwatchActionReceiver.PAUSE, runId))
            val laps = stopwatch.laps.size
            if (laps > 0) notice.setContentText(if (laps == 1) "1 lap" else "$laps laps")
            if (laps < MAX_STOPWATCH_LAPS) notice.addAction(0, "Lap", actionIntent(context, StopwatchActionReceiver.LAP, runId))
            manager.notify(NOTIFICATION_ID, notice.build())
        }.onFailure { Log.w("LunaChime", "Could not update stopwatch notification", it) }
    }

    private fun actionIntent(context: Context, action: String, runId: String): PendingIntent {
        val uri = Uri.Builder().scheme("lunachime").authority("stopwatch").appendPath(runId).build()
        val intent = Intent(context, StopwatchActionReceiver::class.java).setAction(action).setData(uri).putExtra(StopwatchActionReceiver.RUN_ID, runId)
        return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
    }
}

class StopwatchActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = when (intent.action) {
            PAUSE -> StopwatchAction.PAUSE
            LAP -> StopwatchAction.LAP
            else -> return
        }
        val runId = intent.getStringExtra(RUN_ID) ?: return
        val repositoryContext = context.applicationContext
        dispatch(context) {
            AppRepository.get(repositoryContext).updateStopwatch(action, expectedRunId = runId)
        }
    }

    companion object {
        internal const val PAUSE = "com.lunachime.PAUSE_STOPWATCH"
        internal const val LAP = "com.lunachime.LAP_STOPWATCH"
        internal const val RUN_ID = "stopwatchRunId"
    }
}
