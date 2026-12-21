package com.lunachime.app.runtime

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lunachime.app.MainActivity
import com.lunachime.app.data.AppRepository
import com.lunachime.app.data.resetRepository
import com.lunachime.app.data.resetRepositoryInstance
import com.lunachime.core.AlarmStage
import com.lunachime.core.HistoryAction
import java.time.Instant
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MissedAlarmNotificationsTest {
    private lateinit var repo: AppRepository
    private lateinit var manager: NotificationManager

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>().createDeviceProtectedStorageContext()
        resetRepository(context)
        repo = AppRepository.get(context)
        manager = repo.context.getSystemService(NotificationManager::class.java)
    }

    @After fun tearDown() = resetRepository(repo.context)

    @Test fun conflictNoticeSurvivesDisabledNotificationsAndOpensHistoryAfterPermissionReturns() {
        shadowOf(manager).setNotificationsEnabled(false)
        val scheduled = Instant.parse("2026-11-22T12:00:00Z")
        val notice = MissedAlarmNotice("alarm:occurrence:MAIN", "alarm", "Train", scheduled.toEpochMilli(), AlarmStage.MAIN, "Wake up")
        repo.transaction { state, runtime -> recordMissed(state, runtime, listOf(notice, notice)) }

        MissedAlarmNotifications.publish(repo.context)
        assertEquals(listOf(notice), repo.runtime.value.pendingMissedNotices)
        val history = repo.state.value.history.single()
        assertEquals(HistoryAction.MISSED, history.action)
        assertEquals(scheduled, history.at)
        assertEquals("Wake up was already ringing", history.detail)

        resetRepositoryInstance()
        repo = AppRepository.get(repo.context)
        manager = repo.context.getSystemService(NotificationManager::class.java)
        shadowOf(manager).setNotificationsEnabled(true)
        MissedAlarmNotifications.publish(repo.context)
        MissedAlarmNotifications.publish(repo.context)

        val notification = shadowOf(manager).allNotifications.single()
        assertEquals("Missed alarm: Train", notification.extras.getString(Notification.EXTRA_TITLE))
        assertTrue(notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("Wake up was already ringing"))
        assertEquals(scheduled.toEpochMilli(), notification.`when`)
        assertEquals(MainActivity.SHOW_ALARM_HISTORY, shadowOf(notification.contentIntent).savedIntent.action)
        assertEquals(NotificationManager.IMPORTANCE_LOW, manager.getNotificationChannel(notification.channelId).importance)
        assertTrue(repo.runtime.value.pendingMissedNotices.isEmpty())
    }

    @Test fun missedOccurrencesAreBatchedIntoOneNotification() {
        shadowOf(manager).setNotificationsEnabled(true)
        val notices = listOf("Morning", "Afternoon").mapIndexed { index, name ->
            val at = Instant.parse("2026-11-22T12:00:00Z").plusSeconds(index * 3600L).toEpochMilli()
            MissedAlarmNotice("missed:$index", "alarm:$index", name, at, AlarmStage.MAIN)
        }
        repo.transaction { state, runtime -> recordMissed(state, runtime, notices) }

        MissedAlarmNotifications.publish(repo.context)

        val notification = shadowOf(manager).allNotifications.single()
        assertEquals("2 missed alarms", notification.extras.getString(Notification.EXTRA_TITLE))
        val lines = notification.extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES).orEmpty()
        assertTrue(lines.any { "Morning" in it })
        assertTrue(lines.any { "Afternoon" in it })
        assertEquals(2, repo.state.value.history.size)
    }

    @Test fun disablingMissedNotificationsClearsNoticesAndKeepsHistory() {
        val type = NotificationType.MISSED_ALARMS
        val due = Instant.parse("2026-11-22T12:00:00Z").toEpochMilli()
        val first = MissedAlarmNotice("alarm:1:MAIN", "alarm", "Train", due, AlarmStage.MAIN)
        repo.transaction { state, runtime -> recordMissed(state, runtime, listOf(first)) }
        MissedAlarmNotifications.publish(repo.context)
        assertEquals(1, shadowOf(manager).allNotifications.size)

        repo.setNotificationEnabled(type, false).getOrThrow()
        assertTrue(shadowOf(manager).allNotifications.isEmpty())
        val second = first.copy(key = "alarm:2:MAIN", triggerAt = due + 60_000)
        repo.transaction { state, runtime -> recordMissed(state, runtime, listOf(second)) }
        assertTrue(repo.runtime.value.pendingMissedNotices.isEmpty())
        assertEquals(2, repo.state.value.history.count { it.action == HistoryAction.MISSED })

        repo.setNotificationEnabled(type, true).getOrThrow()
        assertTrue(shadowOf(manager).allNotifications.isEmpty())
    }
}
