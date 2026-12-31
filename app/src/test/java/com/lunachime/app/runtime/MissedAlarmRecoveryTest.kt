package com.lunachime.app.runtime

import android.content.Context
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.lunachime.app.data.AppRepository
import com.lunachime.app.data.resetRepository
import com.lunachime.app.data.resetRepositoryInstance
import com.lunachime.core.Alarm
import com.lunachime.core.AlarmSkip
import com.lunachime.core.AlarmStage
import com.lunachime.core.AppState
import com.lunachime.core.HistoryAction
import com.lunachime.core.HistoryEntry
import com.lunachime.core.Schedule
import com.lunachime.core.ScheduleType
import com.lunachime.core.SequenceDelay
import com.lunachime.core.SkipKind
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MissedAlarmRecoveryTest {
    private lateinit var context: Context
    private lateinit var repo: AppRepository
    private lateinit var missedDate: LocalDate

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext<Context>().createDeviceProtectedStorageContext()
        resetRepository(context)
        ShadowAlarmManager.setAutoSchedule(false)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 5)
        missedDate = LocalDate.now(ZoneOffset.UTC).minusDays(2)
        repo = AppRepository.get(context)
    }

    @After fun tearDown() = resetRepository(context)

    private fun restart() {
        resetRepositoryInstance()
        repo = AppRepository.get(context)
        assertNull(repo.loadError.value)
    }

    private fun at(hour: Int, date: LocalDate = missedDate) = date.atTime(hour, 0).toInstant(ZoneOffset.UTC)

    private fun oneTime(id: String, hour: Int = 7, enabled: Boolean = true) = Alarm(
        id = id,
        label = id,
        enabled = enabled,
        schedule = Schedule(type = ScheduleType.ONCE, time = LocalTime.of(hour, 0), oneTimeDate = missedDate, zoneId = "UTC"),
    )

    private fun event(alarm: Alarm, due: Instant = at(7)) = ScheduledEvent(
        alarm.id, due.toEpochMilli(), missedDate.toString(), AlarmStage.MAIN, due.toEpochMilli(),
    )

    private fun save(alarm: Alarm) = repo.saveAlarm(alarm).getOrThrow()

    private fun missed() = repo.state.value.history.filter { it.action == HistoryAction.MISSED }

    @Test fun reopeningRecoversEveryMissedCronOccurrenceAndKeepsNextAlarmScheduled() {
        val weekday = missedDate.dayOfWeek.value
        val alarm = Alarm(id = "cron", label = "Work reminder", schedule = Schedule(
            type = ScheduleType.CRON, cronExpression = "0 7,12 * * $weekday\n0 12,19 * * $weekday", zoneId = "UTC",
        ))
        // Robolectric uptime and the scheduler's wall clock advance independently.
        repo.transaction { state, _ ->
            state.copy(alarms = listOf(alarm)) to RuntimeState(
                scheduled = listOf(event(alarm)),
                lastScheduleScanAt = at(6).toEpochMilli(),
                scheduleEligibleAfter = mapOf("${alarm.id}:MAIN" to at(6).toEpochMilli()),
            )
        }
        restart()
        AlarmRuntime.resume(context)

        val expected = listOf(at(7), at(12), at(19))
        assertEquals(expected, missed().map { it.at })
        assertTrue(missed().all { it.alarmId == alarm.id && it.label == alarm.label })
        assertNull(repo.runtime.value.active)
        assertEquals(at(7, missedDate.plusWeeks(1)).toEpochMilli(), repo.runtime.value.scheduled.single().triggerAt)

        restart()
        AlarmRuntime.resume(context)
        assertEquals(expected, missed().map { it.at })
    }

    @Test fun recoveryAfterTheOriginalWindowUsesOnlyDelayedTimes() {
        val delay = SequenceDelay(missedDate, at(7), 120, "UTC", at(10))
        val alarm = Alarm(
            id = "shifted",
            schedule = Schedule(type = ScheduleType.CRON, cronExpression = "0 7,8 * * *", zoneId = "UTC", endDate = missedDate),
            sequenceDelays = listOf(delay),
        )
        repo.transaction { state, _ ->
            state.copy(alarms = listOf(alarm)) to RuntimeState(
                scheduled = listOf(event(alarm, at(7))),
                lastScheduleScanAt = at(6).toEpochMilli(),
            )
        }
        restart()
        AlarmRuntime.resume(context)
        assertEquals(listOf(at(9), at(10)), missed().map { it.at })
    }

    @Test fun skippedDisabledAndDeliveredOccurrencesAreExcludedFromRecovery() {
        val missedAlarm = oneTime("missed")
        val skipped = oneTime("skipped")
        val disabled = oneTime("disabled", enabled = false)
        val delivered = oneTime("delivered")
        val state = AppState(
            alarms = listOf(missedAlarm, skipped, disabled, delivered),
            skips = listOf(AlarmSkip(alarmId = skipped.id, kind = SkipKind.DATE, date = missedDate, createdAt = at(6))),
            history = listOf(HistoryEntry(alarmId = delivered.id, label = delivered.label, action = HistoryAction.RANG, at = at(7))),
        )
        val runtime = RuntimeState(
            lastScheduleScanAt = at(6).toEpochMilli(),
            scheduled = listOf(event(missedAlarm), event(skipped), event(delivered)),
            delivered = listOf(event(delivered).key),
        )
        val (scanned, _) = MissedAlarmRecovery.scan(state, runtime, at(8).toEpochMilli(), recovering = true)

        val missed = scanned.history.filter { it.action == HistoryAction.MISSED }.single()
        assertEquals(missedAlarm.id, missed.alarmId)
        assertEquals(at(7), missed.at)
        assertEquals(1, scanned.history.count { it.action == HistoryAction.RANG })
    }

    @Test fun editingAfterDowntimeReportsOldScheduleWithoutBackfillingNewRules() {
        val alarm = oneTime("Work reminder")
        repo.transaction { state, _ ->
            state.copy(alarms = listOf(alarm)) to RuntimeState(
                scheduled = listOf(event(alarm)), lastScheduleScanAt = at(6).toEpochMilli(),
            )
        }
        restart()
        val futureDate = LocalDate.now(ZoneOffset.UTC).plusDays(1)
        save(alarm.copy(schedule = alarm.schedule.copy(
            type = ScheduleType.DATES, time = LocalTime.of(8, 0), dates = setOf(missedDate, futureDate),
        )))
        val recurring = oneTime("New alarm", hour = 9)
        save(recurring.copy(schedule = recurring.schedule.copy(type = ScheduleType.DAILY)))
        AlarmRuntime.resume(context)

        assertEquals(at(7), missed().single().at)
        assertEquals(alarm.id, missed().single().alarmId)
    }

    @Test fun recoveryAtTheExactTriggerLeavesAnAlarmAwaitingDelivery() {
        val alarm = oneTime("Wake")
        val due = event(alarm)
        val state = AppState(alarms = listOf(alarm))
        val runtime = RuntimeState(scheduled = listOf(due), lastScheduleScanAt = at(6).toEpochMilli())
        val (atTrigger, pending) = MissedAlarmRecovery.scan(state, runtime, due.triggerAt, recovering = true)
        assertTrue(atTrigger.history.isEmpty())
        assertFalse(due.key in pending.delivered)

        val (afterGrace, marked) = MissedAlarmRecovery.scan(atTrigger, pending, due.triggerAt + 2_000, recovering = true)
        assertEquals(at(7), afterGrace.history.single().at)
        assertEquals(HistoryAction.MISSED, afterGrace.history.single().action)
        assertTrue(due.key in marked.delivered)
    }

    @Test fun missingExactAlarmAccessDoesNotPreventRecovery() {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        val alarm = oneTime("Wake")
        val futureDate = LocalDate.now(ZoneOffset.UTC).plusDays(1)
        save(alarm.copy(schedule = alarm.schedule.copy(oneTimeDate = futureDate)))
        assertNotNull(repo.runtime.value.schedulingError)
        repo.transaction { state, runtime ->
            state.copy(alarms = listOf(alarm)) to runtime.copy(
                lastScheduleScanAt = at(6).toEpochMilli(),
                scheduleEligibleAfter = mapOf("${alarm.id}:MAIN" to at(6).toEpochMilli()),
            )
        }
        restart()
        AlarmRuntime.resume(context)

        assertEquals(at(7), missed().single().at)
        assertEquals(alarm.id, missed().single().alarmId)
        assertNotNull(repo.runtime.value.schedulingError)
    }

    @Test fun reopeningReportsAnExpiredSnoozeAtItsSavedWakeTime() {
        val alarm = oneTime("Wake")
        val due = event(alarm)
        val wakeTime = due.triggerAt + 300_000L
        val snoozed = AlarmSession(
            alarmId = alarm.id, label = alarm.label, message = "", occurrenceAt = due.occurrenceAt,
            sequenceDate = due.sequenceDate, values = emptyMap(), status = SessionStatus.SNOOZED,
            startedAt = due.triggerAt, snoozeCount = 1, wakeAt = wakeTime, elapsedWakeAt = 300_000L, bootCount = 5,
        )
        repo.transaction { state, _ ->
            state.copy(alarms = listOf(alarm), history = listOf(
                HistoryEntry(alarmId = alarm.id, label = alarm.label, at = at(7), action = HistoryAction.RANG),
            )) to RuntimeState(sessions = listOf(snoozed), lastScheduleScanAt = at(6).toEpochMilli(), delivered = listOf(due.key))
        }
        Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 6)
        restart()
        AlarmRuntime.resume(context)

        assertEquals(wakeTime, missed().single().at.toEpochMilli())
        assertTrue(repo.runtime.value.sessions.isEmpty())
        assertEquals(1, repo.state.value.history.count { it.action == HistoryAction.RANG })
    }
}
