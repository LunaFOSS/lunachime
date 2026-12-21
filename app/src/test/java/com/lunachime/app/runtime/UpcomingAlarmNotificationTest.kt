package com.lunachime.app.runtime

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lunachime.app.MainActivity
import com.lunachime.app.data.AppRepository
import com.lunachime.app.data.resetRepository
import com.lunachime.app.data.resetRepositoryInstance
import com.lunachime.core.Alarm
import com.lunachime.core.AlarmStage
import com.lunachime.core.CountdownTimer
import com.lunachime.core.Schedule
import com.lunachime.core.ScheduleType
import com.lunachime.core.TimerClock
import java.time.Instant
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UpcomingAlarmNotificationTest {
    private lateinit var context: Context
    private lateinit var repo: AppRepository
    private lateinit var manager: NotificationManager
    private val type = NotificationType.UPCOMING_ALARMS

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext<Context>().createDeviceProtectedStorageContext()
        resetRepository(context)
        repo = AppRepository.get(context)
        manager = context.getSystemService(NotificationManager::class.java)
        ShadowAlarmManager.setAutoSchedule(false)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        shadowOf(manager).setNotificationsEnabled(true)
    }

    @After fun tearDown() = resetRepository(context)

    @Test fun nextScheduledAlarmIsOngoingAndUpdatesAfterSkipOrDisable() {
        val now = Instant.now()
        val later = alarm("Backup", now.plusSeconds(3_600))
        val earlier = alarm("Train", now.plusSeconds(1_800)).copy(
            overrides = mapOf("pre.enabled" to "true", "pre.offsetMinutes" to "10"),
        )
        repo.saveAlarm(later).getOrThrow()
        repo.saveAlarm(earlier).getOrThrow()

        val notification = upcoming().single()
        assertEquals("Train", notification.extras.getString(Notification.EXTRA_TITLE))
        assertTrue(notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString().startsWith("Pre-alarm · "))
        assertEquals(now.plusSeconds(1_200).toEpochMilli(), notification.`when`)
        assertTrue(notification.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertFalse(notification.flags and Notification.FLAG_AUTO_CANCEL != 0)
        assertEquals(MainActivity.SHOW_UPCOMING, shadowOf(notification.contentIntent).savedIntent.action)
        val channel = manager.getNotificationChannel(notification.channelId)
        assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)
        assertNull(channel.sound)
        assertFalse(channel.shouldVibrate())

        repo.skipNext(earlier.id).getOrThrow()
        assertEquals("Backup", upcoming().single().extras.getString(Notification.EXTRA_TITLE))

        repo.toggleAlarm(later.id, false).getOrThrow()
        assertTrue(upcoming().isEmpty())
    }

    @Test fun repositoryToggleAndExactAlarmAccessCancelOnlyTheNotification() {
        val alarm = alarm("Morning", Instant.now().plusSeconds(1_800))
        repo.saveAlarm(alarm).getOrThrow()
        val scheduled = repo.runtime.value.scheduled
        assertEquals(1, upcoming().size)

        repo.setNotificationEnabled(type, false).getOrThrow()
        assertTrue(upcoming().isEmpty())
        assertEquals(scheduled, repo.runtime.value.scheduled)
        assertEquals(scheduled.single().triggerAt, repo.context.getSystemService(AlarmManager::class.java).nextAlarmClock.triggerTime)

        repo.setNotificationEnabled(type, true).getOrThrow()
        assertEquals(1, upcoming().size)
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        AlarmScheduler.reschedule(context)
        assertTrue(upcoming().isEmpty())
        assertEquals(scheduled, repo.runtime.value.scheduled)

        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        AlarmScheduler.reschedule(context)
        assertEquals(1, upcoming().size)
        shadowOf(manager).setNotificationsEnabled(false)
        UpcomingAlarmNotification.publish(context)
        assertTrue(upcoming().isEmpty())
    }

    @Test fun alarmOutsideTwentyFourHoursGetsOneNonWakeupRefreshAtTheBoundary() {
        val due = System.currentTimeMillis() + DAY + 7_200_000L
        val boundary = due - DAY
        repo.saveAlarm(alarm("Tomorrow", Instant.ofEpochMilli(due))).getOrThrow()

        UpcomingAlarmNotification.publish(repo.context, boundary - 1)
        assertTrue(upcoming().isEmpty())
        val refresh = refreshAlarms().single()
        assertPassiveRefresh(refresh)
        assertEquals(boundary, refresh.triggerAtMs)
        assertEquals(due, alarms().nextAlarmClock.triggerTime)

        UpcomingAlarmNotification.publish(repo.context, boundary)
        assertEquals(due, upcoming().single().`when`)
        assertTrue(refreshAlarms().isEmpty())
        assertEquals(due, alarms().nextAlarmClock.triggerTime)
    }

    @Test fun swipingUpcomingSchedulesOneDelayedRefreshAndStopsAfterItReturns() {
        val now = System.currentTimeMillis()
        val due = now + 7_200_000L
        repo.saveAlarm(alarm("Morning", Instant.ofEpochMilli(due))).getOrThrow()
        val displayed = manager.activeNotifications.single { it.notification.channelId == type.channelId }
        val delete = requireNotNull(displayed.notification.deleteIntent)
        assertEquals(UpcomingAlarmActionReceiver.DISMISSED, shadowOf(delete).savedIntent.action)
        assertTrue(refreshAlarms().isEmpty())

        manager.cancel(displayed.id)
        val swipeStarted = System.currentTimeMillis()
        send(delete)

        assertTrue(upcoming().isEmpty())
        val refresh = refreshAlarms().single()
        val delay = 30 * 60_000L
        assertTrue(refresh.triggerAtMs in (swipeStarted + delay)..(System.currentTimeMillis() + delay))
        assertPassiveRefresh(refresh)

        shadowOf(alarms()).fireAlarm(refresh)
        awaitRuntimeBroadcast()
        assertEquals(due, upcoming().single().`when`)
        assertTrue(refreshAlarms().isEmpty())
    }

    @Test fun disablingUpcomingCancelsTheBoundaryRefreshButKeepsAlarmDelivery() {
        val due = System.currentTimeMillis() + DAY + 7_200_000L
        repo.saveAlarm(alarm("Tomorrow", Instant.ofEpochMilli(due))).getOrThrow()
        assertEquals(1, refreshAlarms().size)

        repo.setNotificationEnabled(type, false).getOrThrow()

        assertTrue(refreshAlarms().isEmpty())
        assertTrue(upcoming().isEmpty())
        assertEquals(due, alarms().nextAlarmClock.triggerTime)
    }

    @Test fun persistedSnoozeIsShownWhilePreviewAndStandaloneTimerAreExcluded() {
        val now = Instant.now().toEpochMilli()
        val snooze = AlarmSession(
            id = "live", alarmId = "weekday", label = "Weekday", message = "", occurrenceAt = now - 60_000L,
            sequenceDate = "2026-11-24", values = emptyMap(), status = SessionStatus.SNOOZED, wakeAt = now + 300_000L,
        )
        val preview = snooze.copy(id = "preview", label = "Test", wakeAt = now + 30_000L, preview = true)
        val timer = CountdownTimer(label = "Tea", durationMillis = 20_000L).start(TimerClock(now, 0, 1), "run")
        repo.transaction { state, runtime ->
            state to runtime.copy(
                sessions = listOf(preview, snooze),
                scheduled = listOf(preview, snooze).map {
                    ScheduledEvent(it.alarmId, it.occurrenceAt, it.sequenceDate, AlarmStage.MAIN, it.wakeAt, it.id)
                },
                timers = listOf(timer),
            )
        }
        resetRepositoryInstance()
        repo = AppRepository.get(context)
        assertNull(repo.loadError.value)

        UpcomingAlarmNotification.publish(context, now)
        val notification = upcoming().single()
        assertEquals("Weekday", notification.extras.getString(Notification.EXTRA_TITLE))
        assertTrue(notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString().startsWith("Snoozed · "))
        assertEquals(snooze.wakeAt, notification.`when`)

        UpcomingAlarmNotification.publish(context, snooze.wakeAt)
        assertTrue(upcoming().isEmpty())
    }

    private fun alarm(label: String, at: Instant): Alarm = Alarm(
        label = label, schedule = Schedule(type = ScheduleType.COUNTDOWN, countdownAt = Instant.ofEpochMilli(at.toEpochMilli()), zoneId = "UTC"),
    )

    private fun upcoming(): List<Notification> = shadowOf(manager).allNotifications.filter { it.channelId == type.channelId }

    private fun alarms(): AlarmManager = repo.context.getSystemService(AlarmManager::class.java)

    private fun refreshAlarms(): List<ShadowAlarmManager.ScheduledAlarm> = shadowOf(alarms()).scheduledAlarms.filter { alarm ->
        alarm.broadcastIntent?.action == UpcomingAlarmActionReceiver.REFRESH
    }

    private fun assertPassiveRefresh(alarm: ShadowAlarmManager.ScheduledAlarm) {
        assertEquals(AlarmManager.RTC, alarm.getType())
        assertEquals(0L, alarm.intervalMs)
        assertFalse(alarm.isAllowWhileIdle)
        assertTrue(alarm.windowLengthMs != ShadowAlarmManager.WINDOW_EXACT)
    }

    private fun send(intent: PendingIntent) {
        intent.send()
        awaitRuntimeBroadcast()
    }

    private companion object {
        const val DAY = 24 * 60 * 60_000L
    }
}
