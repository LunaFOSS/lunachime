package com.lunachime.app.runtime

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lunachime.app.MainActivity
import com.lunachime.app.data.AppRepository
import com.lunachime.app.data.resetRepository
import com.lunachime.core.StopwatchAction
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
class StopwatchNotificationTest {
    private lateinit var context: Context
    private lateinit var repository: AppRepository
    private lateinit var manager: NotificationManager
    private val type = NotificationType.RUNNING_STOPWATCH

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext<Context>().createDeviceProtectedStorageContext()
        resetRepository(context)
        repository = AppRepository.get(context)
        manager = repository.context.getSystemService(NotificationManager::class.java)
        shadowOf(manager).setNotificationsEnabled(true)
    }

    @After fun tearDown() = resetRepository(context)

    @Test fun elapsedNotificationControlsTheSameRunAndRejectsStaleActions() {
        repository.updateStopwatch(StopwatchAction.START).getOrThrow()
        val start = requireNotNull(repository.runtime.value.stopwatch.runningSince)
        val firstRun = requireNotNull(repository.runtime.value.stopwatch.runId)

        StopwatchNotification.refresh(repository.context, start.plusMillis(3_500))
        val running = notices().single()
        assertEquals("Stopwatch", running.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals(start.wallMillis, running.`when`)
        assertTrue(running.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
        assertFalse(running.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN))
        assertTrue(running.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertEquals(MainActivity.SHOW_STOPWATCH, shadowOf(running.contentIntent).savedIntent.action)
        val channel = manager.getNotificationChannel(running.channelId)
        assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)
        assertNull(channel.sound)
        assertFalse(channel.canShowBadge())

        val pause = running.actions.single { it.title.toString() == "Pause" }.actionIntent
        val lap = running.actions.single { it.title.toString() == "Lap" }.actionIntent
        send(lap)
        assertEquals(firstRun, repository.runtime.value.stopwatch.runId)
        assertEquals(1, repository.runtime.value.stopwatch.laps.size)
        assertEquals("1 lap", notices().single().extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        send(pause)
        assertFalse(repository.runtime.value.stopwatch.isRunning)
        assertTrue(notices().isEmpty())

        repository.updateStopwatch(StopwatchAction.START).getOrThrow()
        assertNotEquals(firstRun, repository.runtime.value.stopwatch.runId)
        send(pause)
        send(lap)
        assertTrue(repository.runtime.value.stopwatch.isRunning)
        assertEquals(1, repository.runtime.value.stopwatch.laps.size)
        assertEquals(1, notices().size)
    }

    @Test fun turningTheNotificationOffKeepsTheStopwatchRunning() {
        repository.updateStopwatch(StopwatchAction.START).getOrThrow()
        assertEquals(1, notices().size)

        repository.setNotificationEnabled(type, false).getOrThrow()
        assertTrue(notices().isEmpty())
        assertTrue(repository.runtime.value.stopwatch.isRunning)

        repository.setNotificationEnabled(type, true).getOrThrow()
        assertEquals(1, notices().size)

        repository.updateStopwatch(StopwatchAction.RESET).getOrThrow()
        assertTrue(notices().isEmpty())
    }

    private fun notices(): List<Notification> = shadowOf(manager).allNotifications.filter { it.channelId == type.channelId }

    private fun send(intent: PendingIntent) {
        intent.send()
        awaitRuntimeBroadcast()
    }
}
