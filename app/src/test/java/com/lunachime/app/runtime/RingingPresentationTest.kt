package com.lunachime.app.runtime

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.os.Looper
import android.view.WindowManager.LayoutParams
import androidx.test.core.app.ApplicationProvider
import com.lunachime.app.AlarmActivity
import com.lunachime.app.data.AppRepository
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RingingPresentationTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val repo = AppRepository.get(context)
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val mainLooper = shadowOf(Looper.getMainLooper())
    private var service: ServiceController<RingingService>? = null

    @After fun tearDown() {
        service?.destroy()
        repo.transaction { state, runtime -> state to runtime.copy(sessions = emptyList()) }
    }

    @Test fun dismissedHeadsUpReturnsAsQuietStatusOnlyWhileTheSameAlarmRings() {
        val first = ringingSession("Wake up")
        setRinging(first)
        startService()
        val alert = requireNotNull(notification())
        assertNotNull(alert.fullScreenIntent)
        assertEquals(first.id, shadowOf(alert.contentIntent).savedIntent.getStringExtra("sessionId"))

        manager.cancel(notificationId())
        alert.deleteIntent.send()
        mainLooper.idle()

        val status = requireNotNull(notification())
        assertNull(status.fullScreenIntent)
        assertTrue(status.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
        assertTrue(status.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertEquals(first.id, shadowOf(status.contentIntent).savedIntent.getStringExtra("sessionId"))

        val nextRing = first.copy(snoozeCount = 1)
        setRinging(nextRing)
        assertNotNull(requireNotNull(notification()).fullScreenIntent)
        alert.deleteIntent.send()
        mainLooper.idle()
        assertNotNull(requireNotNull(notification()).fullScreenIntent)

        setRinging(null)
        assertNull(notification())
        status.deleteIntent.send()
        mainLooper.idle()
        assertNull(notification())
    }

    @Test fun fullScreenAttemptsDirectLaunchWithOverlayAccessAndFallsBackWithoutAVisibleScreen() {
        ShadowSettings.setCanDrawOverlays(true)
        val session = ringingSession("Preview")
        setRinging(session)
        startService()

        val launched = shadowOf(context).nextStartedActivity
        assertEquals(AlarmActivity::class.java.name, launched.component?.className)
        assertEquals(session.id, launched.getStringExtra("sessionId"))
        val activity = context.packageManager.getActivityInfo(requireNotNull(launched.component), 0)
        assertTrue(activity.taskAffinity.isNullOrEmpty())
        assertEquals(LayoutParams.SOFT_INPUT_ADJUST_RESIZE, activity.softInputMode and LayoutParams.SOFT_INPUT_MASK_ADJUST)
        assertTrue(launched.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertNull(requireNotNull(notification()).fullScreenIntent)
        val quietId = notificationId()

        mainLooper.idleFor(Duration.ofSeconds(2))
        assertNotNull(requireNotNull(notification()).fullScreenIntent)
        assertTrue(quietId != notificationId())
    }

    private fun startService() {
        service = Robolectric.buildService(RingingService::class.java).create()
        mainLooper.idle()
    }

    private fun notificationId() = shadowOf(requireNotNull(service).get()).lastForegroundNotificationId

    private fun notification() = shadowOf(manager).getNotification(notificationId())

    private fun setRinging(session: AlarmSession?) {
        repo.transaction { state, runtime -> state to runtime.copy(sessions = listOfNotNull(session)) }
        mainLooper.idle()
    }

    private fun ringingSession(label: String) = AlarmSession(
        alarmId = "alarm",
        label = label,
        message = "",
        occurrenceAt = System.currentTimeMillis(),
        sequenceDate = "2026-11-22",
        values = mapOf("useSystemVolume" to "true", "soundUri" to "silent", "vibrationEnabled" to "false"),
        status = SessionStatus.RINGING,
        startedAt = System.currentTimeMillis(),
    )
}
