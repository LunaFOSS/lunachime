package com.lunachime.app.runtime

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.net.Uri
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.lunachime.app.MainActivity
import com.lunachime.app.data.AppRepository
import com.lunachime.app.data.resetRepository
import com.lunachime.app.data.resetRepositoryInstance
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
class ReminderDeliveryTest {
    private lateinit var context: Context
    private lateinit var repo: AppRepository

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext<Context>().createDeviceProtectedStorageContext()
        resetRepository(context)
        repo = AppRepository.get(context)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        ShadowAlarmManager.setAutoSchedule(false)
        shadowOf(notices()).setNotificationsEnabled(true)
    }

    @After fun tearDown() = resetRepository(context)

    @Test fun remindersPersistUseOneNativeWakeAndCanBeCompletedFromTheirNotice() {
        val firstDue = System.currentTimeMillis() + 60_000
        val secondDue = firstDue + 30_000
        repo.saveReminder("Collect prescription", secondDue).getOrThrow()
        repo.saveReminder("Put bins out", firstDue).getOrThrow()
        val first = repo.runtime.value.reminders.single { it.title == "Put bins out" }
        val second = repo.runtime.value.reminders.single { it.title == "Collect prescription" }
        assertEquals(firstDue, scheduledWake())

        reopen()
        ReminderDelivery.refresh(repo.context, firstDue - 1)
        assertEquals(firstDue, scheduledWake())
        assertEquals(listOf(second, first), repo.runtime.value.reminders)

        ReminderDelivery.refresh(repo.context, firstDue)
        ReminderDelivery.refresh(repo.context, firstDue)
        assertEquals(secondDue, scheduledWake())
        val notification = shadowOf(notices()).allNotifications.single()
        assertEquals("Put bins out", notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
        assertEquals(MainActivity.SHOW_REMINDERS, shadowOf(notification.contentIntent).savedIntent.action)
        assertEquals(NotificationType.REMINDERS.channelId, notification.channelId)
        val channel = notices().getNotificationChannel(notification.channelId)
        assertFalse(channel.canShowBadge())
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, channel.importance)
        assertEquals(Settings.System.DEFAULT_NOTIFICATION_URI, channel.sound)
        assertEquals(AudioAttributes.USAGE_NOTIFICATION, channel.audioAttributes.usage)
        assertEquals("Complete", notification.actions.single().title.toString())
        val action = shadowOf(notification.actions.single().actionIntent).savedIntent
        assertEquals(ReminderDelivery.COMPLETE, action.action)
        assertEquals(first.id, action.getStringExtra(ReminderDelivery.ID))

        repo.completeReminder(first.id, firstDue - 1).getOrThrow()
        assertFalse(repo.runtime.value.reminders.single { it.id == first.id }.completed)
        repo.completeReminder(first.id, action.getLongExtra(ReminderDelivery.DEADLINE, 0)).getOrThrow()
        assertTrue(repo.runtime.value.reminders.single { it.id == first.id }.completed)
        assertTrue(shadowOf(notices()).allNotifications.isEmpty())

        repo.deleteReminder(second.id).getOrThrow()
        assertTrue(shadowOf(repo.context.getSystemService(AlarmManager::class.java)).scheduledAlarms.isEmpty())
    }

    @Test fun systemDenialLeavesNoticePendingWhileAppToggleSuppressesIt() {
        val due = System.currentTimeMillis() + 60_000
        val later = due + 60_000
        shadowOf(notices()).setNotificationsEnabled(false)
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        repo.saveReminder("Pick up tickets", due).getOrThrow()
        repo.saveReminder("Call back", later).getOrThrow()
        assertEquals(due, scheduledWake())
        assertTrue(repo.runtime.value.reminderSchedulingError.orEmpty().contains("may be delayed"))

        ReminderDelivery.refresh(repo.context, due)
        assertFalse(repo.runtime.value.reminders.first().noticeHandled)
        reopen()
        shadowOf(notices()).setNotificationsEnabled(true)
        ReminderDelivery.refresh(repo.context, due)
        assertEquals(1, shadowOf(notices()).allNotifications.size)
        assertTrue(repo.runtime.value.reminders.first().noticeHandled)

        repo.setNotificationEnabled(NotificationType.REMINDERS, false).getOrThrow()
        assertTrue(shadowOf(notices()).allNotifications.isEmpty())
        ReminderDelivery.refresh(repo.context, later)
        assertTrue(repo.runtime.value.reminders.all { !it.completed && it.noticeHandled })
        repo.setNotificationEnabled(NotificationType.REMINDERS, true).getOrThrow()
        ReminderDelivery.refresh(repo.context, later)
        assertTrue(shadowOf(notices()).allNotifications.isEmpty())
    }

    @Test fun blockedReminderChannelKeepsNoticePending() {
        val channelId = NotificationType.REMINDERS.channelId
        notices().createNotificationChannel(NotificationChannel(channelId, "Reminders", NotificationManager.IMPORTANCE_NONE))
        val due = System.currentTimeMillis() + 60_000
        repo.saveReminder("Pick up the order", due).getOrThrow()

        ReminderDelivery.refresh(repo.context, due)

        assertFalse(repo.runtime.value.reminders.single().noticeHandled)
        assertEquals(NotificationManager.IMPORTANCE_NONE, notices().getNotificationChannel(channelId).importance)
        assertTrue(shadowOf(notices()).allNotifications.isEmpty())
    }

    @Test fun customizedReminderChannelKeepsItsRingtone() {
        val channelId = NotificationType.REMINDERS.channelId
        val selectedSound = Uri.parse("content://media/internal/audio/media/1")
        notices().createNotificationChannel(NotificationChannel(channelId, "Reminders", NotificationManager.IMPORTANCE_DEFAULT).apply {
            setSound(selectedSound, Notification.AUDIO_ATTRIBUTES_DEFAULT)
            setShowBadge(false)
        })
        val due = System.currentTimeMillis() + 60_000
        repo.saveReminder("Close the windows", due).getOrThrow()

        ReminderDelivery.refresh(repo.context, due)

        val notification = shadowOf(notices()).allNotifications.single()
        assertEquals(channelId, notification.channelId)
        assertEquals(selectedSound, notices().getNotificationChannel(channelId).sound)
    }

    private fun scheduledWake(): Long {
        val alarms = repo.context.getSystemService(AlarmManager::class.java)
        val wake = shadowOf(alarms).scheduledAlarms.single()
        assertEquals(AlarmManager.RTC_WAKEUP, wake.getType())
        assertEquals(ReminderDelivery.DUE, wake.broadcastIntent?.action)
        return wake.triggerAtMs
    }

    private fun notices(): NotificationManager = repo.context.getSystemService(NotificationManager::class.java)

    private fun reopen() {
        resetRepositoryInstance()
        repo = AppRepository.get(context)
        assertNull(repo.loadError.value)
    }
}
