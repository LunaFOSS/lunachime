package com.lunachime.app.runtime

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lunachime.app.data.AppRepository
import com.lunachime.app.data.resetRepository
import com.lunachime.app.data.resetRepositoryInstance
import com.lunachime.app.data.StateCodec
import com.lunachime.core.Alarm
import com.lunachime.core.AlarmStage
import com.lunachime.core.Recurrence
import com.lunachime.core.Schedule
import com.lunachime.core.ScheduleType
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import org.json.JSONObject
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
class OccurrenceAdjustmentTest {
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

    @Test fun confirmedCrossingMovesAllStagesAndSurvivesBackupRestore() {
        val original = nextTestMinute()
        val target = original.plusSeconds(3_600)
        val alarm = intervalAlarm(original, 30).copy(overrides = mapOf(
            "pre.enabled" to "true", "pre.offsetMinutes" to "7",
            "post.enabled" to "true", "post.offsetMinutes" to "11",
        ))
        repo.saveAlarm(alarm).getOrThrow()
        val previous = repo.runtime.value.scheduled

        val unconfirmed = repo.adjustNextOccurrence(alarm.id, original, target, allowCrossing = false)
        assertTrue(unconfirmed.exceptionOrNull()?.message.orEmpty().contains("skips another occurrence"))
        assertEquals(alarm, repo.state.value.alarms.single())
        assertEquals(previous, repo.runtime.value.scheduled)

        repo.adjustNextOccurrence(alarm.id, original, target, allowCrossing = true).getOrThrow()
        assertEquals(mapOf(
            AlarmStage.PRE to target.minusSeconds(7 * 60L).toEpochMilli(),
            AlarmStage.MAIN to target.toEpochMilli(),
            AlarmStage.POST to target.plusSeconds(11 * 60L).toEpochMilli(),
        ), repo.runtime.value.scheduled.associate { it.stage to it.triggerAt })
        val alarms = repo.context.getSystemService(AlarmManager::class.java)
        assertEquals(target.minusSeconds(7 * 60L).toEpochMilli(), alarms.nextAlarmClock.triggerTime)
        val updated = repo.state.value.alarms.single()
        assertEquals(listOf(target, original.plusSeconds(86_400)), Recurrence.nextOccurrences(updated, Instant.now(), 2).map { it.at })
        assertTrue(previous.none { AlarmScheduler.validEvent(repo.state.value, it) })

        val backup = repo.exportJson()
        reopen()
        assertEquals(updated, repo.state.value.alarms.single())
        repo.deleteAlarm(alarm.id).getOrThrow()
        repo.importJson(backup).getOrThrow()
        assertEquals(updated, repo.state.value.alarms.single())
        assertEquals(target.toEpochMilli(), repo.runtime.value.scheduled.single { it.stage == AlarmStage.MAIN }.triggerAt)
    }

    @Test fun upcomingShortcutsStayBoundToTheirDisplayedEvent() {
        val original = nextTestMinute()
        val alarm = intervalAlarm(original, 3)
        repo.saveAlarm(alarm).getOrThrow()
        val notification = upcoming()
        val actions = notification.actions.associateBy { it.title.toString() }
        assertEquals(setOf("+5 min", "−5 min", "Skip"), actions.keys)
        assertEquals(3, actions.values.map { it.actionIntent }.toSet().size)
        assertFalse(notices().getNotificationChannel(notification.channelId).canShowBadge())
        RingingService.ensureNotificationChannel(repo.context)
        assertFalse(notices().getNotificationChannel(RingingService.CHANNEL).canShowBadge())

        val shown = repo.runtime.value.scheduled.single()
        val later = eventAction(actions.getValue("+5 min"), UpcomingAlarmActionReceiver.LATER)
        val earlier = eventAction(actions.getValue("−5 min"), UpcomingAlarmActionReceiver.EARLIER)
        val skip = eventAction(actions.getValue("Skip"), UpcomingAlarmActionReceiver.SKIP)
        assertEquals(listOf(shown, shown, shown), listOf(later, earlier, skip))

        val target = original.plusSeconds(300)
        actions.getValue("+5 min").actionIntent.send()
        awaitRuntimeBroadcast()
        assertEquals(target.toEpochMilli(), upcoming().`when`)
        assertTrue(repo.skipUpcoming(skip).isFailure)
        assertTrue(repo.adjustNextOccurrence(alarm.id, original, original.minusSeconds(300), allowCrossing = true, event = earlier).isFailure)
        assertTrue(repo.state.value.skips.isEmpty())

        val freshSkip = upcoming().actions.single { it.title.toString() == "Skip" }
        freshSkip.actionIntent.send()
        awaitRuntimeBroadcast()
        assertTrue(shadowOf(notices()).allNotifications.none { it.channelId == NotificationType.UPCOMING_ALARMS.channelId })
        UpcomingAlarmNotification.publish(repo.context, original.toEpochMilli())
        assertEquals(original.plusSeconds(86_400).toEpochMilli(), upcoming().`when`)
        assertEquals(target, repo.state.value.skips.single().at)
    }

    private fun eventAction(action: Notification.Action, expectedAction: String): ScheduledEvent {
        val intent = shadowOf(action.actionIntent).savedIntent
        assertEquals(expectedAction, intent.action)
        assertEquals(UpcomingAlarmActionReceiver::class.java.name, intent.component?.className)
        return StateCodec.readEvent(JSONObject(requireNotNull(intent.getStringExtra(UpcomingAlarmActionReceiver.EVENT))))
    }

    private fun upcoming(): Notification = shadowOf(notices()).allNotifications.single { it.channelId == NotificationType.UPCOMING_ALARMS.channelId }

    private fun nextTestMinute(): Instant = Instant.now().plusSeconds(3_600).truncatedTo(ChronoUnit.MINUTES)

    private fun intervalAlarm(original: Instant, intervalMinutes: Int): Alarm {
        val start = original.atOffset(ZoneOffset.UTC)
        return Alarm(label = "Morning", schedule = Schedule(
            type = ScheduleType.INTERVAL,
            zoneId = "UTC",
            time = start.toLocalTime(),
            endTime = start.plusMinutes(intervalMinutes.toLong()).toLocalTime(),
            days = DayOfWeek.entries.toSet(),
            intervalMinutes = intervalMinutes,
            startDate = start.toLocalDate(),
        ))
    }

    private fun notices(): NotificationManager = repo.context.getSystemService(NotificationManager::class.java)

    private fun reopen() {
        resetRepositoryInstance()
        repo = AppRepository.get(context)
        assertNull(repo.loadError.value)
    }
}
