package com.lunachime.app.runtime

import android.app.AlarmManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.lunachime.app.data.AppRepository
import com.lunachime.app.data.resetRepository
import com.lunachime.app.data.resetRepositoryInstance
import com.lunachime.core.*
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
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
class AlarmRuntimeTest {
    private lateinit var context: Context
    private lateinit var repo: AppRepository

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext<Context>().createDeviceProtectedStorageContext()
        resetRepository(context)
        repo = AppRepository.get(context)
    }

    @After fun tearDown() = resetRepository(context)

    private fun restart() {
        resetRepositoryInstance()
        repo = AppRepository.get(context)
        assertNull(repo.loadError.value)
    }

    private fun act(action: String) = AlarmRuntime.performAction(context, action, requireNotNull(repo.runtime.value.active).id)

    private fun alarm(id: String = "alarm", values: Map<String, String> = emptyMap(), message: String = ""): Alarm {
        val alarm = Alarm(id = id, label = id, message = message, schedule = Schedule(type = ScheduleType.COUNTDOWN, countdownAt = Instant.now().minusSeconds(1)), overrides = values)
        storeSavedAlarm(alarm)
        return alarm
    }

    private fun storeSavedAlarm(alarm: Alarm) {
        repo.transaction { state, runtime -> state.copy(alarms = state.alarms + alarm) to runtime }
    }

    private fun onceAlarm(values: Map<String, String> = emptyMap(), agoSeconds: Long = 1): Alarm {
        val local = Instant.now().minusSeconds(agoSeconds).truncatedTo(ChronoUnit.MILLIS).atOffset(ZoneOffset.UTC)
        val schedule = Schedule(type = ScheduleType.ONCE, time = local.toLocalTime(), oneTimeDate = local.toLocalDate(), zoneId = "UTC")
        return Alarm(schedule = schedule, overrides = values, deleteAfterUse = true).also(::storeSavedAlarm)
    }

    private fun event(alarm: Alarm, stage: AlarmStage = AlarmStage.MAIN): ScheduledEvent {
        val target = if (alarm.schedule.type == ScheduleType.ONCE) {
            alarm.schedule.oneTimeDate.atTime(alarm.schedule.time).atZone(alarm.schedule.zone()).toInstant()
        } else requireNotNull(alarm.schedule.countdownAt)
        val settings = repo.state.value.resolve(alarm)
        val offset = requireNotNull(stage.triggerOffset(settings))
        return ScheduledEvent(alarm.id, target.toEpochMilli(), target.atZone(alarm.schedule.zone()).toLocalDate().toString(), stage, target.toEpochMilli() + offset)
    }

    private fun disableNotifications() = shadowOf(context.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(false)

    @Config(sdk = [26, 35])
    @Test fun lockedBootBroadcastRestoresAnAlarmWithoutStartingMainActivity() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        ShadowAlarmManager.setAutoSchedule(false)
        val target = Instant.now().plusSeconds(10_800).truncatedTo(ChronoUnit.MILLIS)
        storeSavedAlarm(Alarm(schedule = Schedule(type = ScheduleType.COUNTDOWN, countdownAt = target)))
        restart()
        assertTrue(repo.runtime.value.scheduled.isEmpty())
        val receiver = ComponentName(context, RestoreReceiver::class.java)
        val receiverInfo = context.packageManager.getReceiverInfo(receiver, 0)
        assertTrue(receiverInfo.directBootAware)
        assertFalse(receiverInfo.exported)

        context.sendBroadcast(Intent(Intent.ACTION_LOCKED_BOOT_COMPLETED).setComponent(receiver))
        awaitRuntimeBroadcast()

        assertEquals(target.toEpochMilli(), repo.runtime.value.scheduled.single().triggerAt)
        assertFalse(com.lunachime.app.MainActivity.isVisible)
    }

    @Test fun rebootReschedulesAnInterruptedChallengeWithoutExtendingAnotherSnooze() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        ShadowAlarmManager.setAutoSchedule(false)
        AlarmRuntime.receive(context, event(alarm("first")))
        act("SNOOZE")
        val snoozed = repo.runtime.value.sessions.single()
        val interrupted = alarm("second", mapOf("challengeType" to "TAP", "challengeTapCount" to "5"))
        AlarmRuntime.receive(context, event(interrupted))
        val id = requireNotNull(repo.runtime.value.active).id
        assertTrue(AlarmRuntime.submitAnswer(context, id, "tap").getOrThrow())

        restart()
        // Robolectric gives each context a separate alarm queue. Use the broadcast sender's queue.
        val app = context.applicationContext
        app.sendBroadcast(Intent(Intent.ACTION_LOCKED_BOOT_COMPLETED).setComponent(ComponentName(app, RestoreReceiver::class.java)))
        awaitRuntimeBroadcast()

        val events = repo.runtime.value.scheduled
        assertEquals(snoozed.wakeAt, events.single { it.sessionId == snoozed.id }.triggerAt)
        val retry = events.single { it.sessionId == id }
        assertTrue(retry.triggerAt < snoozed.wakeAt)
        val manager = app.getSystemService(AlarmManager::class.java)
        val alarms = shadowOf(manager)
        val wake = requireNotNull(alarms.peekNextScheduledAlarm())
        assertEquals(retry.triggerAt, wake.triggerAtMs)
        alarms.fireAlarm(wake)
        awaitRuntimeBroadcast()

        val resumed = requireNotNull(repo.runtime.value.active)
        assertEquals(id, resumed.id)
        assertEquals(0, resumed.snoozeCount)
        assertEquals(1, resumed.challenge?.taps)
        AlarmRuntime.performAction(context, "DISMISS", id)
        assertEquals(id, repo.runtime.value.active?.id)
    }

    @Test fun cronRegistersExactAlarmAndReschedulesAfterSkipAndDelivery() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        val currentMinute = Instant.now().atOffset(ZoneOffset.UTC).truncatedTo(ChronoUnit.MINUTES)
        val nextWindow = currentMinute.plusHours(2).withMinute(0)
        val cron = "${currentMinute.minute} ${currentMinute.hour} * * *\n* ${nextWindow.hour} * * *"
        val alarm = Alarm(id = "cron", schedule = Schedule(type = ScheduleType.CRON, cronExpression = cron, zoneId = "UTC"))
        repo.saveAlarm(alarm).getOrThrow()
        val first = repo.runtime.value.scheduled.single()
        assertEquals(nextWindow.toInstant().toEpochMilli(), first.triggerAt)
        val manager = repo.context.getSystemService(AlarmManager::class.java)
        assertEquals(first.triggerAt, requireNotNull(manager.nextAlarmClock).triggerTime)

        assertTrue(repo.skipNext(alarm.id).isSuccess)
        val second = repo.runtime.value.scheduled.single()
        assertEquals(first.triggerAt + 60_000, second.triggerAt)
        assertFalse(AlarmScheduler.validEvent(repo.state.value, first))
        assertTrue(AlarmScheduler.validEvent(repo.state.value, second))

        // Simulate a due delivery, without advancing Android's pending-intent queue.
        val due = currentMinute.toInstant()
        val event = ScheduledEvent(alarm.id, due.toEpochMilli(), due.atZone(alarm.schedule.zone()).toLocalDate().toString(), AlarmStage.MAIN, due.toEpochMilli())
        AlarmRuntime.receive(context, event)
        assertEquals(due.toEpochMilli(), repo.runtime.value.active?.occurrenceAt)
        assertEquals(second, repo.runtime.value.scheduled.single())
    }

    @Test fun ringingAlarmWinsAndOverlapNoticeSurvivesRestartWithoutLateRinging() {
        disableNotifications()
        val first = alarm("first")
        val second = alarm("second")
        AlarmRuntime.receive(context, event(first))
        val ringing = repo.runtime.value.active!!
        val overlap = event(second)
        AlarmRuntime.receive(context, overlap)
        restart()
        AlarmRuntime.receive(context, overlap)

        assertEquals(listOf(ringing), repo.runtime.value.sessions)
        val notice = repo.runtime.value.pendingMissedNotices.single()
        assertEquals(overlap.key, notice.key)
        assertEquals("second", notice.alarmId)
        assertEquals("second", notice.label)
        assertEquals("first", notice.blocker)
        assertEquals(overlap.triggerAt, notice.triggerAt)
        assertEquals(1, repo.state.value.history.count { it.action == HistoryAction.MISSED && it.alarmId == second.id })
        AlarmRuntime.performAction(context, "DISMISS", ringing.id)
        assertTrue(repo.runtime.value.sessions.isEmpty())
        assertEquals(listOf(first.id), repo.state.value.history.filter { it.action == HistoryAction.RANG }.map { it.alarmId })
    }

    @Test fun snoozeWakeBlockedByRingingAlarmIsRecordedAndDoesNotResumeLater() {
        disableNotifications()
        val first = alarm("snoozed")
        val second = alarm("ringing")
        AlarmRuntime.receive(context, event(first))
        act("SNOOZE")
        val snoozed = repo.runtime.value.sessions.single()
        AlarmRuntime.receive(context, event(second))
        AlarmRuntime.receive(context, snoozed.snoozeEvent())

        assertEquals(listOf(second.id), repo.runtime.value.sessions.map { it.alarmId })
        val notice = repo.runtime.value.pendingMissedNotices.single()
        assertEquals(first.id, notice.alarmId)
        assertEquals(second.label, notice.blocker)
        assertEquals(snoozed.wakeAt, notice.triggerAt)
        assertTrue(notice.snooze)
        act("DISMISS")
        assertTrue(repo.runtime.value.sessions.isEmpty())
    }

    @Test fun realAlarmReplacesPreviewWithoutRecordingPreviewAsMissed() {
        val scheduled = alarm("scheduled")
        AlarmRuntime.preview(context, Alarm(label = "Preview"))
        val previewId = repo.runtime.value.active!!.id
        assertTrue(repo.runtime.value.active!!.preview)

        AlarmRuntime.receive(context, event(scheduled))
        assertEquals(scheduled.id, repo.runtime.value.sessions.single().alarmId)
        assertFalse(repo.runtime.value.active!!.preview)
        assertTrue(repo.state.value.history.none { it.action == HistoryAction.MISSED })
        AlarmRuntime.performAction(context, "PREVIEW_STOP", previewId)
        assertEquals(scheduled.id, repo.runtime.value.active?.alarmId)
    }

    @Test fun snoozeRestoresAfterRestartShrinksAndStopsAtConfiguredLimit() {
        val alarm = alarm(values = mapOf("snoozeMinutes" to "10", "snoozeDecreaseMinutes" to "3", "snoozeMinMinutes" to "2", "snoozeMax" to "2", "volume" to "80", "snoozeVolumeIncrease" to "15"))
        AlarmRuntime.receive(context, event(alarm))
        val before = System.currentTimeMillis()
        act("SNOOZE")
        var snoozed = repo.runtime.value.sessions.single()
        assertEquals(SessionStatus.SNOOZED, snoozed.status)
        assertEquals(1, snoozed.snoozeCount)
        assertTrue(snoozed.wakeAt in (before + 600_000)..(System.currentTimeMillis() + 600_000))
        restart()
        assertEquals(snoozed, repo.runtime.value.sessions.single())
        AlarmRuntime.receive(context, snoozed.snoozeEvent())
        assertEquals(95, repo.runtime.value.active!!.settings.volumeForSnooze(1))
        val secondBefore = System.currentTimeMillis()
        act("SNOOZE")
        snoozed = repo.runtime.value.sessions.single()
        assertEquals(2, snoozed.snoozeCount)
        assertTrue(snoozed.wakeAt in (secondBefore + 420_000)..(System.currentTimeMillis() + 420_000))
        AlarmRuntime.receive(context, snoozed.snoozeEvent())
        val active = repo.runtime.value.active!!
        act("SNOOZE")
        assertEquals(active, repo.runtime.value.active)
        assertEquals(2, repo.state.value.history.count { it.action == HistoryAction.SNOOZED })
    }

    @Test fun dismissalButtonsCannotBypassTypingChallengeAndProgressPersists() {
        val alarm = alarm(values = mapOf("challengeType" to "TYPE", "challengeText" to "I am awake", "challengeCaseSensitive" to "true"))
        AlarmRuntime.receive(context, event(alarm))
        act("DISMISS")
        val id = repo.runtime.value.active!!.id
        assertFalse(AlarmRuntime.submitAnswer(context, id, "i am awake ").getOrThrow())
        assertFalse(AlarmRuntime.submitAnswer(context, id, " I  am awake ").getOrThrow())
        restart()
        assertEquals(id, repo.runtime.value.active!!.id)
        assertTrue(AlarmRuntime.submitAnswer(context, id, "\t I am awake \t").getOrThrow())
        assertNull(repo.runtime.value.active)
        assertEquals(HistoryAction.DISMISSED, repo.state.value.history.last().action)
    }

    @Test fun typingChallengeCanRequireExactOuterWhitespace() {
        val alarm = alarm(values = mapOf(
            "challengeType" to "TYPE",
            "challengeText" to "I am awake",
            "challengeIgnoreTrailingWhitespace" to "false",
        ))
        AlarmRuntime.receive(context, event(alarm))
        val id = repo.runtime.value.active!!.id

        assertFalse(AlarmRuntime.submitAnswer(context, id, "I am awake ").getOrThrow())
        assertFalse(AlarmRuntime.submitAnswer(context, id, " I am awake").getOrThrow())
        assertEquals(id, repo.runtime.value.active!!.id)
        assertTrue(AlarmRuntime.submitAnswer(context, id, "I am awake").getOrThrow())
        assertNull(repo.runtime.value.active)
    }

    @Test fun mathRequiresAllRoundsAndAStaleAnswerCannotDismissNextAlarm() {
        val first = alarm("first", mapOf("challengeType" to "MATH", "challengeCount" to "2"))
        val second = alarm("second")
        AlarmRuntime.receive(context, event(first))
        val id = repo.runtime.value.active!!.id
        val answer = repo.runtime.value.active!!.challenge!!.answer
        assertTrue(AlarmRuntime.submitAnswer(context, id, answer).getOrThrow())
        assertEquals(1, repo.runtime.value.active!!.challenge!!.completed)
        restart()
        assertEquals(1, repo.runtime.value.active!!.challenge!!.completed)
        assertTrue(AlarmRuntime.submitAnswer(context, id, repo.runtime.value.active!!.challenge!!.answer).getOrThrow())
        AlarmRuntime.receive(context, event(second))
        assertEquals("second", repo.runtime.value.active!!.alarmId)
        assertTrue(AlarmRuntime.submitAnswer(context, id, answer).isFailure)
        assertEquals("second", repo.runtime.value.active!!.alarmId)
    }

    @Test fun challengeBeforeSnoozeMustCompleteBeforeSnoozing() {
        val alarm = alarm(values = mapOf("challengeType" to "TYPE", "challengeText" to "Up", "snoozeChallenge" to "true"))
        AlarmRuntime.receive(context, event(alarm))
        act("SNOOZE")
        val active = repo.runtime.value.active!!
        assertEquals("SNOOZE", active.pendingAction)
        assertEquals(0, active.snoozeCount)
        assertTrue(AlarmRuntime.submitAnswer(context, active.id, "Up").getOrThrow())
        assertNull(repo.runtime.value.active)
        assertEquals(SessionStatus.SNOOZED, repo.runtime.value.sessions.single().status)
        assertEquals(1, repo.runtime.value.sessions.single().snoozeCount)
    }

    @Test fun tapChallengeCountsOnlyRequiredTapsAndCannotStopThroughPreviewAction() {
        val alarm = alarm(values = mapOf("challengeType" to "TAP", "challengeTapCount" to "5"))
        AlarmRuntime.receive(context, event(alarm))
        val active = repo.runtime.value.active!!
        act("PREVIEW_STOP")
        assertNotNull(repo.runtime.value.active)
        assertFalse(AlarmRuntime.submitAnswer(context, active.id, "5").getOrThrow())
        repeat(4) { assertTrue(AlarmRuntime.submitAnswer(context, active.id, "tap").getOrThrow()) }
        assertEquals(4, repo.runtime.value.active!!.challenge!!.taps)
        assertTrue(AlarmRuntime.submitAnswer(context, active.id, "tap").getOrThrow())
        assertNull(repo.runtime.value.active)
    }

    @Test fun preAndPostDeliverIndependentSettingsAndDoNotMarkMainSequenceStarted() {
        val alarm = alarm(values = mapOf("pre.enabled" to "true", "pre.volume" to "20", "post.enabled" to "true", "post.volume" to "95", "volume" to "70"))
        AlarmRuntime.receive(context, event(alarm, AlarmStage.PRE))
        assertEquals(20, repo.runtime.value.active!!.settings.int("volume"))
        assertTrue(repo.runtime.value.startedSequences.isEmpty())
        act("DISMISS")
        AlarmRuntime.receive(context, event(alarm, AlarmStage.POST))
        assertEquals(AlarmStage.POST, repo.runtime.value.active!!.stage)
        assertEquals(95, repo.runtime.value.active!!.settings.int("volume"))
        assertTrue(repo.runtime.value.startedSequences.isEmpty())
    }

    @Test fun onceAlarmDeletesAfterRealDismissalAndKeepsItsHistory() {
        val alarm = onceAlarm(mapOf("challengeType" to "TYPE", "challengeText" to "Up", "snoozeChallenge" to "false"))
        AlarmRuntime.preview(context, alarm)
        act("PREVIEW_STOP")
        assertEquals(alarm, repo.state.value.alarms.single())

        val main = event(alarm)
        AlarmRuntime.receive(context, main)
        act("SNOOZE")
        assertEquals(alarm, repo.state.value.alarms.single())
        AlarmRuntime.receive(context, repo.runtime.value.sessions.single().snoozeEvent())
        val id = requireNotNull(repo.runtime.value.active).id
        AlarmRuntime.performAction(context, "DISMISS", id)
        assertFalse(AlarmRuntime.submitAnswer(context, id, "wrong").getOrThrow())
        assertEquals(alarm, repo.state.value.alarms.single())

        assertTrue(AlarmRuntime.submitAnswer(context, id, "Up").getOrThrow())
        restart()
        assertTrue(repo.state.value.alarms.isEmpty())
        assertTrue(repo.runtime.value.sessions.isEmpty())
        assertTrue(repo.runtime.value.usedOnceAlarmIds.isEmpty())
        assertEquals(alarm.id, repo.state.value.history.last().alarmId)
        assertEquals(HistoryAction.DISMISSED, repo.state.value.history.last().action)
        AlarmRuntime.receive(context, main)
        assertNull(repo.runtime.value.active)
    }

    @Test fun onceAlarmWithAnExtraRingDeletesAfterBothMainRings() {
        val saved = onceAlarm()
        val extraAt = Instant.now().plusSeconds(3600).truncatedTo(ChronoUnit.MILLIS)
        val alarm = saved.copy(extraOccurrences = listOf(extraAt))
        repo.transaction { state, runtime -> state.copy(alarms = listOf(alarm)) to runtime }

        AlarmRuntime.receive(context, event(alarm))
        act("DISMISS")
        assertEquals(alarm, repo.state.value.alarms.single())
        restart()
        val extra = repo.runtime.value.scheduled.single()
        assertEquals(extraAt.toEpochMilli(), extra.occurrenceAt)
        AlarmRuntime.receive(context, extra)
        assertEquals(extra.occurrenceAt, requireNotNull(repo.runtime.value.active).occurrenceAt)
        act("DISMISS")
        assertTrue(repo.state.value.alarms.isEmpty())
    }

    @Test fun onceAlarmDeletesAfterDismissalWhenTheExtraRingWasAlreadyMissed() {
        val saved = onceAlarm(agoSeconds = 5)
        val extraAt = Instant.now().minusSeconds(1).truncatedTo(ChronoUnit.MILLIS)
        val alarm = saved.copy(
            schedule = saved.schedule.copy(time = saved.schedule.time.plusNanos(123)),
            extraOccurrences = listOf(extraAt),
        )
        repo.transaction { state, runtime -> state.copy(alarms = listOf(alarm)) to runtime }
        val main = event(alarm)
        val extra = main.copy(
            occurrenceAt = extraAt.toEpochMilli(),
            triggerAt = extraAt.toEpochMilli(),
            sequenceDate = extraAt.atOffset(ZoneOffset.UTC).toLocalDate().toString(),
        )

        AlarmRuntime.receive(context, main)
        AlarmRuntime.receive(context, extra)
        assertTrue(repo.state.value.history.any { it.action == HistoryAction.MISSED && it.at == extraAt })
        act("DISMISS")
        assertTrue(repo.state.value.alarms.isEmpty())
    }

    @Test fun onceAlarmWaitsForPostToFinishAcrossReload() {
        val alarm = onceAlarm(mapOf("post.enabled" to "true", "post.offsetMinutes" to "5"))
        AlarmRuntime.receive(context, event(alarm))
        act("DISMISS")
        val post = repo.runtime.value.scheduled.single()
        assertEquals(AlarmStage.POST, post.stage)
        restart()
        assertEquals(alarm, repo.state.value.alarms.single())
        assertEquals(setOf(alarm.id), repo.runtime.value.usedOnceAlarmIds)

        AlarmRuntime.receive(context, post)
        val active = requireNotNull(repo.runtime.value.active)
        assertEquals(AlarmStage.POST, active.stage)
        assertEquals(alarm, repo.state.value.alarms.single())
        AlarmRuntime.autoDismiss(context, active.id)
        assertTrue(repo.state.value.alarms.isEmpty())
        assertTrue(repo.runtime.value.scheduled.isEmpty())
        assertEquals(HistoryAction.AUTO_DISMISSED, repo.state.value.history.last().action)
    }

    @Test fun missedOnceAlarmStaysButExpiredPostFinishesAUsedOnceAlarm() {
        disableNotifications()
        val missed = onceAlarm(agoSeconds = 16 * 60L)
        AlarmRuntime.receive(context, event(missed))
        assertEquals(missed, repo.state.value.alarms.single())
        assertEquals(HistoryAction.MISSED, repo.state.value.history.last().action)

        val used = onceAlarm(mapOf("post.enabled" to "true", "post.offsetMinutes" to "5"), agoSeconds = 8 * 60L)
        repo.transaction { state, runtime -> state to runtime.copy(
            usedOnceAlarmIds = setOf(used.id),
            scheduled = listOf(event(used, AlarmStage.POST)),
        ) }
        restart()
        AlarmRuntime.resume(context)
        assertEquals(listOf(missed), repo.state.value.alarms)
        assertTrue(repo.runtime.value.usedOnceAlarmIds.isEmpty())
        assertEquals(used.id, repo.state.value.history.last().alarmId)
        assertEquals(HistoryAction.MISSED, repo.state.value.history.last().action)
    }

    @Test fun oldOrSkippedBroadcastCannotCreateRingingSession() {
        val alarm = alarm()
        val old = event(alarm)
        val edited = alarm.copy(schedule = alarm.schedule.copy(countdownAt = Instant.now().plusSeconds(600)))
        assertTrue(repo.saveAlarm(edited).isSuccess)
        assertFalse(AlarmScheduler.validEvent(repo.state.value, old))
        AlarmRuntime.receive(context, old)
        assertTrue(repo.runtime.value.sessions.isEmpty())
        assertTrue(repo.skipNext(edited.id).isSuccess)
        val skipped = event(edited)
        assertFalse(AlarmScheduler.validEvent(repo.state.value, skipped))
        AlarmRuntime.receive(context, skipped)
        assertTrue(repo.runtime.value.sessions.isEmpty())
    }

    @Test fun queuedPreviewTakesOverWithoutAnIdleEmissionOrStaleDismissal() {
        AlarmRuntime.receive(context, event(alarm("first")))
        val firstId = requireNotNull(repo.runtime.value.active).id
        AlarmRuntime.preview(context, Alarm(label = "Second"))
        restart()
        val preview = repo.runtime.value.sessions.single { it.preview }
        assertEquals(SessionStatus.QUEUED, preview.status)
        val observed = mutableListOf<String?>()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        scope.launch { repo.runtime.collect { observed += it.active?.id } }
        try {
            AlarmRuntime.performAction(context, "DISMISS", firstId)
            assertEquals(preview.id, repo.runtime.value.active?.id)
            assertFalse("Queued handoff emitted a transient idle state", observed.contains(null))
            AlarmRuntime.performAction(context, "DISMISS", firstId)
            assertEquals(preview.id, repo.runtime.value.active?.id)
        } finally {
            scope.cancel()
        }
    }

    @Test fun skippingRemainderAlsoCancelsUpcomingPostForEarlierParentOccurrence() {
        val now = Instant.now()
        val local = now.atZone(java.time.ZoneId.systemDefault())
        val alarm = Alarm(id = "sequence", schedule = Schedule(type = ScheduleType.INTERVAL, time = LocalTime.MIDNIGHT, endTime = LocalTime.of(23, 59), intervalMinutes = 1, days = DayOfWeek.entries.toSet()), overrides = mapOf("post.enabled" to "true", "post.offsetMinutes" to "10"))
        assertTrue(repo.saveAlarm(alarm).isSuccess)
        val parent = local.withSecond(0).withNano(0).toInstant()
        val post = ScheduledEvent(alarm.id, parent.toEpochMilli(), local.toLocalDate().toString(), AlarmStage.POST, parent.toEpochMilli() + 600_000)
        assertTrue(AlarmScheduler.validEvent(repo.state.value, post))
        assertTrue(repo.skipRemainder(alarm.id).isSuccess)
        assertFalse(AlarmScheduler.validEvent(repo.state.value, post))
        val tomorrow = local.toLocalDate().plusDays(1).atStartOfDay(alarm.schedule.zone()).toInstant()
        val nextDay = ScheduledEvent(alarm.id, tomorrow.toEpochMilli(), local.toLocalDate().plusDays(1).toString(), AlarmStage.POST, tomorrow.toEpochMilli() + 600_000)
        assertTrue(AlarmScheduler.validEvent(repo.state.value, nextDay))
    }

    @Test fun expiredBroadcastIsRecordedAsMissedExactlyOnceWithoutRinging() {
        val alarm = Alarm(id = "expired", label = "Expired", schedule = Schedule(type = ScheduleType.COUNTDOWN, countdownAt = Instant.now().minusSeconds(16 * 60)))
        storeSavedAlarm(alarm)
        val expired = event(alarm)
        AlarmRuntime.receive(context, expired)
        AlarmRuntime.receive(context, expired)
        assertTrue(repo.runtime.value.sessions.isEmpty())
        assertEquals(1, repo.state.value.history.count { it.alarmId == alarm.id && it.action == HistoryAction.MISSED })
        assertEquals(0, repo.state.value.history.count { it.alarmId == alarm.id && it.action == HistoryAction.RANG })
    }

    @Test fun mainAlarmReplacesItsStillRingingPreAlarm() {
        val alarm = alarm(values = mapOf("pre.enabled" to "true", "pre.volume" to "20", "volume" to "90"))
        AlarmRuntime.receive(context, event(alarm, AlarmStage.PRE))
        val preId = repo.runtime.value.active!!.id
        AlarmRuntime.receive(context, event(alarm))
        assertEquals(AlarmStage.MAIN, repo.runtime.value.active!!.stage)
        assertEquals(90, repo.runtime.value.active!!.settings.int("volume"))
        assertTrue(repo.runtime.value.sessions.none { it.id == preId })
    }

    @Test fun mainAlarmBlockedByUnrelatedRingingAlarmEndsItsOwnSnoozedPreAlarm() {
        val alarm = alarm(values = mapOf("pre.enabled" to "true"))
        val other = alarm("other")
        AlarmRuntime.receive(context, event(alarm, AlarmStage.PRE))
        val pre = repo.runtime.value.active!!
        AlarmRuntime.performAction(context, "SNOOZE", pre.id)
        val preWake = repo.runtime.value.sessions.single().snoozeEvent()
        AlarmRuntime.receive(context, event(other))
        val unrelatedId = repo.runtime.value.active!!.id
        AlarmRuntime.receive(context, event(alarm))
        assertTrue(repo.runtime.value.sessions.none { it.id == pre.id })
        assertTrue(repo.runtime.value.sessions.any { it.id == unrelatedId })
        assertEquals(1, repo.state.value.history.count { it.alarmId == alarm.id && it.action == HistoryAction.MISSED })
        AlarmRuntime.receive(context, preWake)
        assertTrue(repo.runtime.value.sessions.none { it.id == pre.id })
        assertEquals(1, repo.runtime.value.sessions.size)
    }

    @Test fun eachStageUsesItsOwnMessageOverrideAndMainRetainsAlarmMessage() {
        val alarm = alarm(values = mapOf(
            "pre.enabled" to "true", "post.enabled" to "true",
            "pre.messageOverrideEnabled" to "true", "pre.messageOverride" to "Wake gently",
            "post.messageOverrideEnabled" to "true", "post.messageOverride" to "Time to leave",
        ), message = "Start the day")
        AlarmRuntime.receive(context, event(alarm, AlarmStage.PRE))
        assertEquals("Wake gently", repo.runtime.value.active!!.message)
        AlarmRuntime.receive(context, event(alarm))
        assertEquals("Start the day", repo.runtime.value.active!!.message)
        act("DISMISS")
        AlarmRuntime.receive(context, event(alarm, AlarmStage.POST))
        assertEquals("Time to leave", repo.runtime.value.active!!.message)
    }

    @Test fun enabledEmptyStageMessageIntentionallySuppressesInheritedMessage() {
        val alarm = alarm(values = mapOf(
            "pre.enabled" to "true", "pre.messageOverrideEnabled" to "true", "pre.messageOverride" to "",
        ), message = "Speak only for the main alarm")
        AlarmRuntime.receive(context, event(alarm, AlarmStage.PRE))
        assertEquals("", repo.runtime.value.active!!.message)
        AlarmRuntime.receive(context, event(alarm))
        assertEquals("Speak only for the main alarm", repo.runtime.value.active!!.message)
    }

    @Test fun clockJumpBroadcastCannotMarkAnUnelapsedCountdownMissed() {
        val nowWall = System.currentTimeMillis()
        val nowElapsed = android.os.SystemClock.elapsedRealtime()
        val bootCount = 7
        android.provider.Settings.Global.putInt(context.contentResolver, android.provider.Settings.Global.BOOT_COUNT, bootCount)
        val oldWall = nowWall - 3_600_000
        val oldTarget = oldWall + 300_000
        val alarm = Alarm(id = "clock-timer", schedule = Schedule(type = ScheduleType.COUNTDOWN, countdownAt = Instant.ofEpochMilli(oldTarget)))
        val event = ScheduledEvent(alarm.id, oldTarget, Instant.ofEpochMilli(oldTarget).atZone(alarm.schedule.zone()).toLocalDate().toString(), AlarmStage.MAIN, oldTarget)
        repo.transaction { state, runtime -> state.copy(alarms = listOf(alarm)) to runtime.copy(
            scheduled = listOf(event), clockAnchor = ClockAnchor(oldWall, nowElapsed, bootCount),
            countdownDeadlines = mapOf(alarm.id to TimerDeadline(oldTarget, nowElapsed + 300_000, bootCount)),
        ) }
        AlarmRuntime.receive(context, event)
        assertTrue(repo.runtime.value.sessions.isEmpty())
        assertEquals(0, repo.state.value.history.count { it.action == HistoryAction.MISSED || it.action == HistoryAction.RANG })
        val adjusted = repo.state.value.alarms.single().schedule.countdownAt!!.toEpochMilli()
        assertTrue("Countdown lost its remaining duration", adjusted in (nowWall + 299_000)..(nowWall + 301_000))
        assertTrue(repo.runtime.value.scheduled.any { it.alarmId == alarm.id && it.triggerAt == adjusted })
    }
}
