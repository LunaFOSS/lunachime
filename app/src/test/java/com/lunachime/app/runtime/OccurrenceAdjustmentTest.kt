package com.lunachime.app.runtime

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lunachime.app.data.AppRepository
import com.lunachime.app.data.nextAlarmSequence
import com.lunachime.app.data.resetRepository
import com.lunachime.app.data.resetRepositoryInstance
import com.lunachime.app.data.StateCodec
import com.lunachime.core.Alarm
import com.lunachime.core.AlarmSkip
import com.lunachime.core.AlarmStage
import com.lunachime.core.Recurrence
import com.lunachime.core.Schedule
import com.lunachime.core.ScheduleType
import com.lunachime.core.SkipKind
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

    @Test fun sequenceDelayReplacesRegisteredStagesAndSurvivesRestartAndUnrelatedEdits() {
        val first = nextTestMinute()
        val shifted = first.plusSeconds(7200)
        val alarm = intervalAlarm(first, 15).copy(overrides = mapOf(
            "pre.enabled" to "true", "pre.offsetMinutes" to "7",
            "post.enabled" to "true", "post.offsetMinutes" to "11",
        ))
        repo.saveAlarm(alarm).getOrThrow()
        val old = repo.runtime.value.scheduled
        repo.delayNextSequence(alarm.id, first, 120).getOrThrow()
        assertTrue(old.none { AlarmScheduler.validEvent(repo.state.value, it) })
        assertTrue(repo.delayNextSequence(alarm.id, first, 120).isFailure)
        assertEquals(mapOf(
            AlarmStage.PRE to shifted.minusSeconds(420).toEpochMilli(),
            AlarmStage.MAIN to shifted.toEpochMilli(),
            AlarmStage.POST to shifted.plusSeconds(660).toEpochMilli(),
        ), repo.runtime.value.scheduled.associate { it.stage to it.triggerAt })
        assertEquals(shifted.minusSeconds(420).toEpochMilli(), upcoming().`when`)

        repo.saveAlarm(alarm.copy(label = "Edited")).getOrThrow()
        reopen()
        val saved = repo.state.value.alarms.single()
        assertEquals(alarm.schedule, saved.schedule)
        assertEquals(listOf(shifted, shifted.plusSeconds(900), first.plusSeconds(86_400)),
            Recurrence.nextOccurrences(saved, Instant.now(), 3).map { it.at })
        val backup = repo.exportJson()
        repo.saveAlarm(saved.copy(schedule = saved.schedule.copy(intervalMinutes = 5))).getOrThrow()
        assertTrue(repo.state.value.alarms.single().sequenceDelays.isEmpty())
        repo.importJson(backup).getOrThrow()
        assertEquals(saved, repo.state.value.alarms.single())
        repo.clearSequenceDelay(alarm.id, saved.sequenceDelays.single()).getOrThrow()
        assertEquals(old, repo.runtime.value.scheduled)
        assertTrue(repo.clearSequenceDelay(alarm.id, saved.sequenceDelays.single()).isFailure)
    }

    @Test fun delayedRingsKeepTheirOwnSkipsWithoutMovingExtras() {
        val first = nextTestMinute()
        val second = first.plusSeconds(1800)
        val extra = first.minusSeconds(300)
        val alarm = intervalAlarm(first, 30)
        repo.saveAlarm(alarm).getOrThrow()
        repo.addExtraOccurrence(alarm.id, extra).getOrThrow()
        val skip = AlarmSkip(alarmId = alarm.id, at = second, kind = SkipKind.OCCURRENCE)
        repo.transaction { state, clock -> state.copy(skips = listOf(skip)) to clock }
        repo.delayNextSequence(alarm.id, first, 30).getOrThrow()
        val state = repo.state.value
        val delayed = state.alarms.single()
        assertEquals(listOf(extra, second, first.plusSeconds(86_400)),
            Recurrence.nextOccurrences(delayed, Instant.now(), 3, state.skips).map { it.at })
        assertEquals(second.plusSeconds(1800), state.skips.single().at)
        repo.clearSequenceDelay(alarm.id, delayed.sequenceDelays.single()).getOrThrow()
        assertEquals(skip, repo.state.value.skips.single())
    }

    @Test fun undoingASingleMoveLeavesItsOriginalSlotInTheDelayedSequence() {
        val first = nextTestMinute()
        val alarm = intervalAlarm(first, 15)
        repo.saveAlarm(alarm).getOrThrow()
        for (seconds in listOf(300L, -300L)) {
            val moved = first.plusSeconds(seconds)
            repo.adjustNextOccurrence(alarm.id, first, moved, allowCrossing = false).getOrThrow()
            repo.delayNextSequence(alarm.id, moved, 120).getOrThrow()
            val saved = repo.state.value.alarms.single()
            val move = saved.occurrenceAdjustments.single()
            assertEquals(moved.plusSeconds(7200), move.targetAt)
            repo.clearOccurrenceAdjustment(alarm.id, move.originalAt, move.targetAt).getOrThrow()
            assertEquals(first.plusSeconds(7200).toEpochMilli(), repo.runtime.value.scheduled.single().occurrenceAt)
            repo.clearSequenceDelay(alarm.id, saved.sequenceDelays.single()).getOrThrow()
            assertEquals(alarm, repo.state.value.alarms.single())
        }
    }

    @Test fun delayRejectsProtectionAndConflictsWithoutChangingDelivery() {
        val first = nextTestMinute()
        val alarm = intervalAlarm(first, 15)
        repo.saveAlarm(alarm.copy(overrides = mapOf("protectionMinutes" to "120"))).getOrThrow()
        assertTrue(repo.delayNextSequence(alarm.id, first, 60).isFailure)
        assertTrue(repo.state.value.alarms.single().sequenceDelays.isEmpty())
        repo.transaction { state, clock -> state.copy(alarms = listOf(alarm)) to clock }
        repo.addExtraOccurrence(alarm.id, first.plusSeconds(4500)).getOrThrow()
        val planned = repo.runtime.value.scheduled
        for (minutes in listOf(0, 60, 1430, 1441)) {
            assertTrue(repo.delayNextSequence(alarm.id, first, minutes).isFailure)
        }
        repo.transaction { state, clock ->
            state to clock.copy(delivered = listOf(AlarmStage.PRE.deliveryKey(alarm.id, first.toEpochMilli())))
        }
        assertTrue(repo.delayNextSequence(alarm.id, first, 120).isFailure)
        assertEquals(planned, repo.runtime.value.scheduled)
        assertTrue(repo.state.value.alarms.single().sequenceDelays.isEmpty())
    }

    @Test fun selectingMidSequenceAndDelayingAgainLeavesElapsedRingsAlone() {
        val first = nextTestMinute()
        val local = first.atOffset(ZoneOffset.UTC)
        val alarm = intervalAlarm(first, 15).let {
            it.copy(schedule = it.schedule.copy(
                time = local.minusMinutes(90).toLocalTime(),
                startDate = local.minusMinutes(90).toLocalDate(),
            ))
        }
        repo.saveAlarm(alarm).getOrThrow()
        val now = Instant.now()
        val remaining = nextAlarmSequence(alarm, emptyList(), repo.runtime.value, now)
        assertTrue(remaining.first().at > now)
        val initial = remaining.first().at
        val elapsed = initial.minusSeconds(900)
        repo.delayNextSequence(alarm.id, initial, 120).getOrThrow()
        repo.delayNextSequence(alarm.id, initial.plusSeconds(7200), 15).getOrThrow()
        val saved = repo.state.value.alarms.single()
        val actual = Recurrence.nextOccurrences(saved, elapsed.minusMillis(1), remaining.size + 2)
        assertEquals(listOf(elapsed) + remaining.map { it.at.plusSeconds(8100) } + local.minusMinutes(90).plusDays(1).toInstant(),
            actual.map { it.at })
        assertTrue(repo.clearSequenceDelay(alarm.id, saved.sequenceDelays.first()).isFailure)
        repo.clearSequenceDelay(alarm.id, saved.sequenceDelays.last()).getOrThrow()
        assertEquals(initial.plusSeconds(7200).toEpochMilli(), repo.runtime.value.scheduled.single().occurrenceAt)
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
