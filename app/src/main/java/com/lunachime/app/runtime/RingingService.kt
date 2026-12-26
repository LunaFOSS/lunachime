package com.lunachime.app.runtime

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.media.AudioManager
import android.net.Uri
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.toColorInt
import androidx.core.net.toUri
import com.lunachime.app.AlarmActivity
import com.lunachime.app.MainActivity
import com.lunachime.app.R
import com.lunachime.app.data.AppRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.sqrt

class RingingService : Service(), SensorEventListener {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var output: AlarmOutput? = null
    private var current: AlarmSession? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var overlay: LinearLayout? = null
    private var lastGesture = 0L
    private var faceDownSamples = 0
    private var startedElapsed = 0L
    private var wakeAcquiredElapsed = 0L
    private var noticeDismissed = false
    private var notificationId = NOTIFICATION_ID
    private lateinit var repo: AppRepository
    private val ringerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { output?.updateRingerMode() }
    }
    private val noticeDismissedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val active = repo.runtime.value.active ?: return
            if (!active.isSameRing(current) || intent.data != noticeDismissalUri(active)) return
            noticeDismissed = true
            publishRing(active, alert = false)
        }
    }

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel(this)
        foreground(notification(null, alert = false))
        running = true
        repo = AppRepository.get(this)
        ContextCompat.registerReceiver(
            this, noticeDismissedReceiver, IntentFilter(NOTICE_DISMISSED).apply { addDataScheme("lunachime") },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        if (repo.runtime.value.schedulingError?.startsWith(RINGING_SERVICE_ERROR) == true) {
            repo.transaction { state, runtime ->
                val error = runtime.schedulingError?.takeUnless { it.startsWith(RINGING_SERVICE_ERROR) }
                state to runtime.copy(schedulingError = error)
            }
        }
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LunaChime:ringing").apply {
                setReferenceCounted(false)
                acquire(10 * 60_000L)
            }
        wakeAcquiredElapsed = SystemClock.elapsedRealtime()
        val sensors = getSystemService(SensorManager::class.java)
        sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL)
        }
        ContextCompat.registerReceiver(
            this, ringerReceiver, IntentFilter(AudioManager.RINGER_MODE_CHANGED_ACTION),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        scope.launch {
            repo.runtime.collect { runtime ->
                val active = runtime.active
                if (active == null) {
                    output?.close()
                    output = null
                    current = null
                    removeOverlay()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                } else if (!active.isSameRing(current)) {
                    output?.close()
                    current = active
                    noticeDismissed = false
                    startedElapsed = SystemClock.elapsedRealtime() - (System.currentTimeMillis() - active.startedAt).coerceAtLeast(0)
                    output = AlarmOutput(this@RingingService, active).also { it.start() }
                    presentRing(active)
                } else {
                    current = active
                }
            }
        }
        scope.launch {
            while (true) {
                delay(1000)
                if (wakeLock?.isHeld == false || SystemClock.elapsedRealtime() - wakeAcquiredElapsed >= 5 * 60_000L) {
                    wakeLock?.acquire(10 * 60_000L)
                    wakeAcquiredElapsed = SystemClock.elapsedRealtime()
                }
                val active = current ?: continue
                val minutes = active.settings.int("autoDismissMinutes")
                if (minutes > 0 && SystemClock.elapsedRealtime() - startedElapsed >= minutes * 60_000L) {
                    runtimeExecutor.execute { AlarmRuntime.autoDismiss(this@RingingService, active.id) }
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onBind(intent: Intent?): IBinder? = null

    private fun foreground(notification: Notification, id: Int = notificationId) {
        if (Build.VERSION.SDK_INT >= 29) startForeground(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(id, notification)
    }

    private fun publishRing(session: AlarmSession, alert: Boolean) {
        val notice = notification(session, alert)
        // System UI can launch a full-screen intent from a newly posted notification.
        // Android removes the prior foreground notification when the ID changes.
        val id = if (!alert) notificationId else if (notificationId == NOTIFICATION_ID) NEXT_NOTIFICATION_ID else NOTIFICATION_ID
        if (runCatching { foreground(notice, id) }.isSuccess) notificationId = id
        else getSystemService(NotificationManager::class.java).notify(notificationId, notice)
    }

    private fun presentRing(session: AlarmSession) {
        showOverlay(session)
        val alreadyVisible = AlarmActivity.isVisible && session.fullScreen
        val attemptedDirectLaunch = session.fullScreen && !alreadyVisible &&
            (MainActivity.isVisible || Settings.canDrawOverlays(this)) && openAlarm(session)
        publishRing(session, alert = !alreadyVisible && !attemptedDirectLaunch && overlay == null)
        if (attemptedDirectLaunch) scope.launch {
            // Android can decline startActivity without throwing when app visibility changes.
            delay(1_000)
            if (!noticeDismissed && !AlarmActivity.isVisible && session.isSameRing(repo.runtime.value.active)) {
                publishRing(session, alert = true)
            }
        }
    }

    private fun activityIntent(session: AlarmSession, action: String = "OPEN"): PendingIntent = PendingIntent.getActivity(
        this, 0, AlarmActivity.intent(this, session, action), PendingIntent.FLAG_IMMUTABLE,
    )

    private fun noticeDismissalUri(session: AlarmSession): Uri =
        "lunachime://ringing-notice/${Uri.encode(session.id)}/${session.snoozeCount}".toUri()

    private fun notification(session: AlarmSession?, alert: Boolean): Notification {
        val builder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_alarm)
            .setContentTitle(session?.label ?: getString(R.string.app_name))
            .setContentText(if (session == null) "Preparing alarm" else session.message.ifBlank { "Alarm is ringing" })
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .setOnlyAlertOnce(!alert)
            .setSilent(!alert)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (session != null) {
            builder.setContentIntent(activityIntent(session))
            builder.setDeleteIntent(PendingIntent.getBroadcast(
                this, 0, Intent(NOTICE_DISMISSED).setPackage(packageName).setData(noticeDismissalUri(session)),
                PendingIntent.FLAG_IMMUTABLE,
            ))
            if (session.settings.canSnooze(session.snoozeCount)) builder.addAction(0, getString(R.string.alarm_snooze), activityIntent(session, "SNOOZE"))
            builder.addAction(0, getString(R.string.alarm_dismiss), activityIntent(session, "DISMISS"))
            if (alert && session.fullScreen) builder.setFullScreenIntent(activityIntent(session), true)
        }
        return builder.build()
    }

    private fun showOverlay(session: AlarmSession) {
        removeOverlay()
        if (session.settings.string("presentation") != "BANNER" || !Settings.canDrawOverlays(this)) return
        val density = resources.displayMetrics.density
        val layout = AlarmBanner(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding((16 * density).toInt(), (12 * density).toInt(), (16 * density).toInt(), (8 * density).toInt())
            setBackgroundColor(parseColor(session.settings.string("backgroundColor"), Color.DKGRAY))
            addView(TextView(this@RingingService).apply {
                text = if (session.message.isNotBlank() && session.settings.bool("showMessage")) {
                    getString(R.string.alarm_with_message, session.label, session.message)
                } else session.label
                textSize = 18f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                minHeight = (48 * density).toInt()
                gravity = Gravity.CENTER_VERTICAL
                setTextColor(parseColor(session.settings.string("textColor"), Color.WHITE))
                setOnClickListener { openAlarm(session) }
            })
            addView(LinearLayout(this@RingingService).apply {
                orientation = LinearLayout.HORIZONTAL
                fun action(label: Int, onClick: () -> Unit) {
                    val button = Button(this@RingingService).apply {
                        setText(label)
                        setOnClickListener { onClick() }
                    }
                    addView(button, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                }
                action(R.string.alarm_open) { openAlarm(session) }
                if (session.settings.canSnooze(session.snoozeCount)) {
                    action(R.string.alarm_snooze) { performAction(session, "SNOOZE") }
                }
                action(R.string.alarm_dismiss) { performAction(session, "DISMISS") }
            })
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            android.graphics.PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP
            if (session.settings.bool("brightnessOverride")) screenBrightness = session.settings.int("brightness") / 100f
            if (session.settings.bool("keepScreenOn")) flags = flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        }
        try {
            getSystemService(WindowManager::class.java).addView(layout, params)
            overlay = layout
        } catch (_: Exception) {
            // Leave the notification alert enabled if Android rejects the overlay.
        }
    }

    private fun removeOverlay() {
        overlay?.let { runCatching { getSystemService(WindowManager::class.java).removeView(it) } }
        overlay = null
    }

    private fun openAlarm(session: AlarmSession): Boolean {
        if (!session.isSameRing(repo.runtime.value.active)) return false
        return runCatching { startActivity(AlarmActivity.intent(this, session)) }.isSuccess
    }

    private fun performAction(session: AlarmSession, action: String) {
        if (!session.isSameRing(repo.runtime.value.active)) return
        AlarmRuntime.requestAction(this, action, session.id)
        if (session.requiresChallenge(action)) openAlarm(session)
    }

    override fun onSensorChanged(event: SensorEvent) {
        val active = current ?: return
        val now = SystemClock.elapsedRealtime()
        if (now - lastGesture < 3000) return
        val (x, y, z) = event.values
        val threshold = 28f - active.settings.int("shakeSensitivity") * 0.13f
        if (sqrt(x * x + y * y + z * z) > threshold && active.settings.string("shakeAction") != "NONE") {
            lastGesture = now
            performAction(active, active.settings.string("shakeAction"))
            return
        }
        faceDownSamples = if (z < -8.5f) faceDownSamples + 1 else 0
        if (faceDownSamples >= 5 && active.settings.string("flipAction") != "NONE") {
            faceDownSamples = 0
            lastGesture = now
            performAction(active, active.settings.string("flipAction"))
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onDestroy() {
        running = false
        scope.cancel()
        output?.close()
        output = null
        removeOverlay()
        getSystemService(SensorManager::class.java).unregisterListener(this)
        runCatching { unregisterReceiver(ringerReceiver) }
        runCatching { unregisterReceiver(noticeDismissedReceiver) }
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    companion object {
        const val CHANNEL = "lunachime_ringing_v1"

        internal fun ensureNotificationChannel(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Ringing alarms", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Alarm controls and full-screen alarms"
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                setBypassDnd(true)
            })
        }

        private const val NOTIFICATION_ID = 41
        private const val NEXT_NOTIFICATION_ID = 42
        private const val NOTICE_DISMISSED = "com.lunachime.RINGING_NOTICE_DISMISSED"
        @Volatile var running = false
            private set
        private fun parseColor(value: String, fallback: Int): Int = runCatching { value.toColorInt() }.getOrDefault(fallback)
    }
}

private fun AlarmSession.isSameRing(other: AlarmSession?): Boolean = id == other?.id && snoozeCount == other.snoozeCount

// The overlay can rotate without recreating the service. Size it from the actual window
// and keep the same buttons and session callbacks attached during the change.
private class AlarmBanner(context: Context) : LinearLayout(context) {
    init { orientation = VERTICAL }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val minWidth = 600 * resources.displayMetrics.density * resources.configuration.fontScale.coerceAtLeast(1f)
        val wide = MeasureSpec.getSize(widthMeasureSpec) >= minWidth
        val direction = if (wide) HORIZONTAL else VERTICAL
        if (orientation != direction) {
            orientation = direction
            for (index in 0 until childCount) {
                val params = getChildAt(index).layoutParams as LayoutParams
                params.width = if (wide) 0 else LayoutParams.MATCH_PARENT
                params.weight = if (wide) 1f else 0f
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
