package com.lunachime.app.runtime

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lunachime.app.MainActivity
import com.lunachime.app.data.AppRepository
import com.lunachime.app.data.resetRepository
import com.lunachime.app.data.resetRepositoryInstance
import com.lunachime.core.CountdownTimer
import com.lunachime.core.TimerClock
import com.lunachime.core.TimerStatus
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TimerDeliveryTest {
    private lateinit var context: Context
    private lateinit var repo: AppRepository
    private lateinit var alarms: AlarmManager
    private lateinit var notices: NotificationManager
    private val started = TimerClock(wallMillis = 1_800_000_000_000L, elapsedMillis = 30_000L, bootCount = 5)

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext<Context>().createDeviceProtectedStorageContext()
        alarms = context.getSystemService(AlarmManager::class.java)
        notices = context.getSystemService(NotificationManager::class.java)
        resetRepository(context)
        ShadowAlarmManager.setAutoSchedule(false)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        shadowOf(notices).setNotificationsEnabled(true)
        repo = AppRepository.get(context)
    }

    @After fun tearDown() = resetRepository(context)

    @Test fun nativeAlarmPicksNearestDeadlineAndRechecksMonotonicTimeAfterAClockChange() {
        val first = CountdownTimer(id = "first", label = "Tea", durationMillis = 5_000L).start(started, "run-1")
        val second = CountdownTimer(id = "second", label = "Laundry", durationMillis = 10_000L).start(started, "run-2")
        repo.transaction { state, runtime -> state to runtime.copy(timers = listOf(second, first)) }

        TimerDelivery.refresh(context, started)
        assertEquals(started.wallMillis + 5_000L, alarms.nextAlarmClock.triggerTime)
        val initialAlarm = shadowOf(alarms).scheduledAlarms.single()
        assertEquals("run-1", initialAlarm.broadcastIntent?.getStringExtra(TimerDelivery.RUN_ID))
        val running = timerNotices(NotificationType.RUNNING_TIMERS).single()
        assertEquals("Tea", running.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
        assertEquals("2 timers running", running.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
        assertEquals(started.wallMillis + 5_000L, running.`when`)
        assertTrue(running.extras.getBoolean(Notification.EXTRA_SHOW_WHEN))
        assertTrue(running.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
        assertTrue(running.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN))
        assertTrue(running.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertEquals(MainActivity.SHOW_TIMERS, shadowOf(running.contentIntent).savedIntent.action)
        val channel = notices.getNotificationChannel(running.channelId)
        assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)
        assertNull(channel.sound)
        assertFalse(channel.shouldVibrate())

        val changed = started.copy(wallMillis = started.wallMillis + 3_600_000L, elapsedMillis = started.elapsedMillis + 4_000L)
        // A wall-clock change can cause the old native alarm to arrive before this timer has elapsed.
        TimerDelivery.receive(context, first.id, "run-1", changed)
        assertEquals(TimerStatus.RUNNING, repo.runtime.value.timers.first { it.id == first.id }.status)
        assertEquals(changed.wallMillis + 1_000L, alarms.nextAlarmClock.triggerTime)
        assertEquals(changed.wallMillis + 1_000L, timerNotices(NotificationType.RUNNING_TIMERS).single().`when`)
        assertTrue(timerNotices(NotificationType.FINISHED_TIMERS).isEmpty())

        val due = changed.plusMillis(1_000L)
        TimerDelivery.receive(context, first.id, "old-run", due)
        assertEquals(TimerStatus.RUNNING, repo.runtime.value.timers.first { it.id == first.id }.status)
        TimerDelivery.receive(context, first.id, "run-1", due)
        assertEquals(TimerStatus.FINISHED, repo.runtime.value.timers.first { it.id == first.id }.status)
        assertEquals(due.wallMillis + 5_000L, alarms.nextAlarmClock.triggerTime)
        assertEquals("Tea", timerNotices(NotificationType.FINISHED_TIMERS).single().extras.getString(Notification.EXTRA_TITLE))
        val nextRunning = timerNotices(NotificationType.RUNNING_TIMERS).single()
        assertEquals("Laundry", nextRunning.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
        assertEquals(due.wallMillis + 5_000L, nextRunning.`when`)
    }

    @Test fun exactDeniedUsesElapsedFallbackAndPendingCompletionSurvivesReopening() {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        shadowOf(notices).setNotificationsEnabled(false)
        val timer = CountdownTimer(id = "bread", label = "Bread", durationMillis = 2_000L).start(started, "run-3")
        repo.transaction { state, runtime -> state to runtime.copy(timers = listOf(timer)) }

        TimerDelivery.refresh(context, started)
        val fallback = shadowOf(alarms).scheduledAlarms.single()
        assertEquals(AlarmManager.ELAPSED_REALTIME_WAKEUP, fallback.getType())
        assertEquals(started.elapsedMillis + 2_000L, fallback.triggerAtMs)
        assertTrue(repo.runtime.value.timerSchedulingError.orEmpty().contains("may be delayed"))
        assertTrue(shadowOf(notices).allNotifications.isEmpty())

        val due = started.plusMillis(2_000L)
        TimerDelivery.receive(context, timer.id, "run-3", due)
        assertEquals(TimerStatus.FINISHED, repo.runtime.value.timers.single().status)
        assertTrue(repo.runtime.value.timers.single().noticePending)
        assertTrue(shadowOf(notices).allNotifications.isEmpty())
        reopenRepository()
        shadowOf(notices).setNotificationsEnabled(true)

        TimerDelivery.refresh(context, due)
        TimerDelivery.refresh(context, due)
        val notice = shadowOf(notices).allNotifications.single()
        assertEquals("Bread", notice.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(MainActivity.SHOW_TIMERS, shadowOf(notice.contentIntent).savedIntent.action)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, notices.getNotificationChannel(notice.channelId).importance)
        assertFalse(repo.runtime.value.timers.single().noticePending)
        assertTrue(repo.state.value.history.isEmpty())

        TimerDelivery.cancelNotice(context, timer.id, "run-3")
        assertTrue(shadowOf(notices).allNotifications.isEmpty())
    }

    @Test fun pausingLastTimerClearsRunningNoticeAndResumingRestoresIt() {
        val now = TimerDelivery.clock(context)
        val timer = CountdownTimer(id = "tea", durationMillis = 60_000L).start(now, "run-1")
        repo.transaction { state, runtime -> state to runtime.copy(timers = listOf(timer)) }

        TimerDelivery.refresh(context, now)
        assertEquals(1, timerNotices(NotificationType.RUNNING_TIMERS).size)

        repo.pauseTimer(timer.id).getOrThrow()
        assertEquals(TimerStatus.PAUSED, repo.runtime.value.timers.single().status)
        assertTrue(shadowOf(notices).allNotifications.isEmpty())

        repo.startTimer(timer.id).getOrThrow()
        val resumed = repo.runtime.value.timers.single()
        assertEquals(TimerStatus.RUNNING, resumed.status)
        assertEquals(1, timerNotices(NotificationType.RUNNING_TIMERS).size)

        TimerDelivery.receive(context, timer.id, requireNotNull(resumed.runId), requireNotNull(resumed.deadline))
        assertEquals(TimerStatus.FINISHED, repo.runtime.value.timers.single().status)
        assertTrue(timerNotices(NotificationType.RUNNING_TIMERS).isEmpty())
        assertEquals(1, timerNotices(NotificationType.FINISHED_TIMERS).size)
    }

    @Test fun notificationPreferencesControlRunningAndFinishedAlertsIndependently() {
        val now = TimerDelivery.clock(context)
        val first = CountdownTimer(id = "first", durationMillis = 60_000L).start(now, "run-1")
        val second = CountdownTimer(id = "second", durationMillis = 120_000L).start(now, "run-2")
        repo.transaction { state, runtime -> state to runtime.copy(timers = listOf(first, second)) }

        TimerDelivery.receive(context, first.id, "run-1", requireNotNull(first.deadline))
        assertEquals(1, timerNotices(NotificationType.RUNNING_TIMERS).size)
        assertEquals(1, timerNotices(NotificationType.FINISHED_TIMERS).size)

        repo.setNotificationEnabled(NotificationType.RUNNING_TIMERS, false).getOrThrow()
        assertTrue(timerNotices(NotificationType.RUNNING_TIMERS).isEmpty())
        assertEquals(1, timerNotices(NotificationType.FINISHED_TIMERS).size)
        val nextAlarm = shadowOf(alarms).scheduledAlarms.single()
        assertEquals("run-2", nextAlarm.broadcastIntent?.getStringExtra(TimerDelivery.RUN_ID))

        repo.setNotificationEnabled(NotificationType.RUNNING_TIMERS, true).getOrThrow()
        assertEquals(1, timerNotices(NotificationType.RUNNING_TIMERS).size)

        repo.setNotificationEnabled(NotificationType.FINISHED_TIMERS, false).getOrThrow()
        assertEquals(1, timerNotices(NotificationType.RUNNING_TIMERS).size)
        assertTrue(timerNotices(NotificationType.FINISHED_TIMERS).isEmpty())

        TimerDelivery.receive(context, second.id, "run-2", requireNotNull(second.deadline))
        val finished = repo.runtime.value.timers.first { it.id == second.id }
        assertEquals(TimerStatus.FINISHED, finished.status)
        assertFalse(finished.noticePending)
        assertTrue(shadowOf(notices).allNotifications.isEmpty())

        repo.setNotificationEnabled(NotificationType.FINISHED_TIMERS, true).getOrThrow()
        assertTrue(shadowOf(notices).allNotifications.isEmpty())
    }

    private fun timerNotices(type: NotificationType): List<Notification> =
        shadowOf(notices).allNotifications.filter { it.channelId == type.channelId }

    private fun reopenRepository() {
        resetRepositoryInstance()
        repo = AppRepository.get(context)
        assertNull(repo.loadError.value)
    }
}
