package com.lunachime.app.data

import com.lunachime.app.runtime.*
import com.lunachime.core.*
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StateCodecTest {
    private fun fixture(): AppState {
        val profile = AlarmProfile(id = "p", name = "Wake", settings = mapOf("volume" to "80", "pre.enabled" to "true", "pre.volume" to "20", "post.challengeType" to "MATH"))
        val group = AlarmGroup(id = "g", name = "Work", profileId = profile.id)
        val alarm = Alarm(id = "a", label = "Morning", message = "Get up", groupId = group.id, overrides = mapOf("volume" to "95", "snoozeDecreaseMinutes" to "1"), schedule = Schedule(
            type = ScheduleType.INTERVAL, time = LocalTime.of(23, 0), endTime = LocalTime.of(1, 0), intervalMinutes = 20,
            days = setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY), everyNDays = 2, anchorDate = LocalDate.parse("2026-11-01"),
            zoneId = "America/New_York", startDate = LocalDate.parse("2026-11-01"), endDate = LocalDate.parse("2026-12-01"),
        ))
        return AppState(alarms = listOf(alarm), profiles = listOf(profile), groups = listOf(group),
            skips = listOf(AlarmSkip(alarmId = alarm.id, kind = SkipKind.REMAINDER, at = Instant.parse("2026-11-02T23:30:00Z"), date = LocalDate.parse("2026-11-02"))),
            history = listOf(HistoryEntry(alarmId = alarm.id, label = alarm.label, action = HistoryAction.SNOOZED, detail = "5 minutes")),
            preferences = mapOf("theme" to "DARK", "accent" to "TEAL", "uiScale" to "1.2"))
    }

    @Test fun versionOneBackupPreservesExtraRingsInheritanceStagesSkipsAndPreferences() {
        val state = fixture()
        val alarmWithExtraRing = state.alarms.single().copy(extraOccurrences = listOf(Instant.parse("2026-11-04T12:00:00Z")))
        val original = state.copy(alarms = listOf(alarmWithExtraRing))
        val encoded = StateCodec.encode(original)
        assertEquals(1, JSONObject(encoded).getInt("version"))
        assertFalse(JSONObject(encoded).getJSONArray("alarms").getJSONObject(0).has("sequenceDelays"))
        val restored = StateCodec.readBackup(encoded)
        assertEquals(original, restored)
        val alarm = restored.alarms.single()
        assertEquals(95, restored.resolve(alarm).int("volume"))
        assertEquals(20, restored.resolve(alarm).stage(AlarmStage.PRE).int("volume"))
        assertEquals("MATH", restored.resolve(alarm).stage(AlarmStage.POST).string("challengeType"))
    }

    @Test fun backupAndStorePreserveSuccessiveDelaysAcrossMidnight() {
        val state = fixture()
        val alarm = state.alarms.single()
        val date = LocalDate.parse("2026-11-11")
        val delays = listOf(
            SequenceDelay(date, Instant.parse("2026-11-12T04:00:00Z"), 120, alarm.schedule.zoneId, Instant.parse("2026-11-12T08:00:00Z")),
            SequenceDelay(date, Instant.parse("2026-11-12T06:40:00Z"), 30, alarm.schedule.zoneId, Instant.parse("2026-11-12T08:30:00Z")),
        )
        val original = state.copy(alarms = listOf(alarm.copy(sequenceDelays = delays)))
        assertEquals(original, StateCodec.readBackup(StateCodec.encode(original)))
        assertEquals(original, StateCodec.readStore(StateCodec.encode(original, RuntimeState())).first)
    }

    @Test fun importRejectsMalformedOrUnsupportedSequenceDelays() {
        val backup = JSONObject(StateCodec.encode(fixture()))
        val alarm = backup.getJSONArray("alarms").getJSONObject(0)
        val delay = JSONObject()
            .put("sequenceDate", "2026-11-11")
            .put("from", "2026-11-12T04:00:00Z")
            .put("minutes", 120)
            .put("zoneId", "America/New_York")
            .put("lastAt", "2026-11-12T08:00:00Z")
        fun reject(value: Any) {
            alarm.put("sequenceDelays", value)
            assertTrue(runCatching { StateCodec.readBackup(backup.toString()) }.isFailure)
        }
        reject(delay)
        reject(JSONArray(List(MAX_SEQUENCE_DELAYS + 1) { delay }))
        for (value in listOf(0, MAX_SEQUENCE_DELAY_MINUTES + 1, 1.5, "120")) {
            reject(JSONArray().put(JSONObject(delay.toString()).put("minutes", value)))
        }
        for ((field, value) in listOf(
            "sequenceDate" to LocalDate.MAX.toString(),
            "from" to Instant.MIN.toString(),
            "zoneId" to "Invalid/Zone",
            "lastAt" to "2026-11-12T05:59:00Z",
            "lastAt" to "2026-11-15T08:00:00Z",
        )) {
            reject(JSONArray().put(JSONObject(delay.toString()).put(field, value)))
        }
        alarm.getJSONObject("schedule").put("type", "DAILY")
        reject(JSONArray().put(delay))
    }

    @Test fun backupPreservesCronExpressionsTimeZoneAndDateBounds() {
        val state = fixture()
        val alarm = state.alarms.single()
        val single = "0,30 7-10 * NOV MON-FRI"
        val cases = mapOf(
            single to listOf("2026-11-02T12:00:00Z", "2026-11-02T12:30:00Z"),
            "$single\n15 6 * NOV MON" to listOf("2026-11-02T11:15:00Z", "2026-11-02T12:00:00Z"),
        )
        for ((expression, expected) in cases) {
            val schedule = alarm.schedule.copy(type = ScheduleType.CRON, cronExpression = expression)
            val original = state.copy(alarms = listOf(alarm.copy(schedule = schedule)))

            val restored = StateCodec.readBackup(StateCodec.encode(original))
            val upcoming = Recurrence.nextOccurrences(restored.alarms.single(), Instant.parse("2026-11-01T00:00:00Z"), limit = 2)

            assertEquals(original, restored)
            assertEquals(expected.map(Instant::parse), upcoming.map { it.at })
        }
    }

    @Test fun backupPreservesWeeklyCadenceAndDefaultsToEveryWeek() {
        val state = fixture()
        val schedule = Schedule(
            type = ScheduleType.WEEKLY,
            time = LocalTime.of(7, 15),
            days = setOf(DayOfWeek.TUESDAY, DayOfWeek.SUNDAY),
            everyNWeeks = 2,
            anchorDate = LocalDate.parse("2026-12-21"),
            zoneId = "UTC",
        )
        val alarm = state.alarms.single().copy(schedule = schedule)
        val original = state.copy(alarms = listOf(alarm))
        val backup = JSONObject(StateCodec.encode(original))

        assertEquals(original, StateCodec.readBackup(backup.toString()))

        val encodedSchedule = backup.getJSONArray("alarms").getJSONObject(0).getJSONObject("schedule")
        for (invalid in listOf(1.5, "two", Int.MAX_VALUE.toLong() + 1)) {
            encodedSchedule.put("everyNWeeks", invalid)
            assertTrue("Invalid week interval accepted: $invalid", runCatching { StateCodec.readBackup(backup.toString()) }.isFailure)
        }
        encodedSchedule.remove("everyNWeeks")
        val restored = StateCodec.readBackup(backup.toString())
        assertEquals(schedule.copy(everyNWeeks = 1), restored.alarms.single().schedule)
    }

    @Test fun backupPreservesLiveAlarmDefaults() {
        val original = fixture().copy(alarmDefaults = mapOf("volume" to "66", "post.volume" to "17"))
        val restored = StateCodec.readBackup(StateCodec.encode(original))
        assertEquals(original, restored)
        assertEquals(17, restored.resolve(restored.alarms.single()).stage(AlarmStage.POST).int("volume"))
    }

    @Test fun storeAndBackupsRequireTheSameFormatAndVersion() {
        val store = JSONObject(StateCodec.encode(fixture(), RuntimeState()))
        for (invalid in listOf(2, 1.5, "1")) {
            store.put("version", invalid)
            assertThrows(IllegalArgumentException::class.java) { StateCodec.readBackup(store.toString()) }
            assertThrows(IllegalArgumentException::class.java) { StateCodec.readStore(store.toString()) }
        }
        store.put("version", 1).put("format", "other")
        assertThrows(IllegalArgumentException::class.java) { StateCodec.readBackup(store.toString()) }
        assertThrows(IllegalArgumentException::class.java) { StateCodec.readStore(store.toString()) }
    }

    @Test fun durableRuntimeRoundTripPreservesSnoozeAndChallengeProgress() {
        val session = AlarmSession(id = "session", alarmId = "a", label = "Wake", message = "Up", occurrenceAt = 123_000, sequenceDate = "2026-11-02", stage = AlarmStage.POST,
            values = mapOf("volume" to "80", "challengeType" to "MATH"), status = SessionStatus.SNOOZED, startedAt = 123_001,
            snoozeCount = 2, wakeAt = 999_000, challenge = ChallengeState("MATH", "4 + 5 = ?", "9", completed = 1, createdAt = 123_001), pendingAction = "SNOOZE", elapsedWakeAt = 888_000, bootCount = 3)
        val event = ScheduledEvent("a", 123_000, "2026-11-02", AlarmStage.POST, 999_000, session.id)
        val runtime = RuntimeState(
            sessions = listOf(session),
            delivered = listOf("delivered"),
            scheduled = listOf(event),
            startedSequences = listOf("a@2026-11-02"),
            clockAnchor = ClockAnchor(100_000, 80_000, 3),
            countdownDeadlines = mapOf("a" to TimerDeadline(999_000, 888_000, 3)),
            scheduleEligibleAfter = mapOf("a:MAIN" to 10_000L, "a:PRE" to 11_000L, "a:POST" to 12_000L),
        )
        val state = fixture()
        assertEquals(state to runtime, StateCodec.readStore(StateCodec.encode(state, runtime)))
    }

    @Test fun durableRuntimePreservesTimerRunsAndPendingAlerts() {
        val now = TimerClock(wallMillis = 2_000L, elapsedMillis = 1_000L, bootCount = 7)
        val ready = CountdownTimer(id = "tea", label = "Tea", durationMillis = 90_000)
        val running = ready.copy(id = "oven").start(now, "running")
        val paused = ready.copy(id = "break").start(now, "paused").pause(now.plusMillis(20_000))
        val finished = ready.copy(id = "focus").start(now, "finished").finish()
        val runtime = RuntimeState(timers = listOf(ready, running, paused, finished), timerSchedulingError = "Timing warning")

        val stored = StateCodec.encode(fixture(), runtime)
        assertEquals(runtime, StateCodec.readStore(stored).second)
        val backup = StateCodec.encode(fixture())
        assertFalse(JSONObject(backup).has("runtime"))
    }

    @Test fun importRejectsUnresolvedReferencesAndDuplicateIds() {
        val state = fixture()
        assertTrue(runCatching { StateCodec.readBackup(StateCodec.encode(state.copy(profiles = emptyList()))) }.isFailure)
        assertTrue(runCatching { StateCodec.readBackup(StateCodec.encode(state.copy(groups = emptyList()))) }.isFailure)
        assertTrue(runCatching { StateCodec.readBackup(StateCodec.encode(state.copy(alarms = state.alarms + state.alarms))) }.isFailure)
    }

    @Test fun importRejectsInvalidRecurrenceWithoutInventingFallbackSchedule() {
        val state = fixture()
        val alarm = state.alarms.single()
        val invalid = listOf(
            alarm.schedule.copy(type = ScheduleType.COUNTDOWN, countdownAt = null),
            alarm.schedule.copy(days = emptySet()),
            alarm.schedule.copy(type = ScheduleType.DATES, dates = emptySet()),
            alarm.schedule.copy(type = ScheduleType.CRON, cronExpression = "15 7 * * MON-FRI\n0 25 * * *"),
            alarm.schedule.copy(type = ScheduleType.WEEKLY, everyNWeeks = 0),
            alarm.schedule.copy(startDate = LocalDate.parse("2026-12-01"), endDate = LocalDate.parse("2026-11-01")),
        )
        invalid.forEach { schedule ->
            assertTrue("Invalid recurrence accepted: $schedule", runCatching { StateCodec.readBackup(StateCodec.encode(state.copy(alarms = listOf(alarm.copy(schedule = schedule))))) }.isFailure)
        }
    }

    @Test fun importRejectsInvalidSettings() {
        val original = fixture()
        val invalid = mapOf("volume" to "101")
        val cases = listOf(
            original.copy(profiles = original.profiles.map { it.copy(settings = invalid) }),
            original.copy(alarmDefaults = invalid),
            original.copy(alarms = original.alarms.map { it.copy(overrides = invalid) }),
        )
        cases.forEach { state ->
            assertTrue(runCatching { StateCodec.readBackup(StateCodec.encode(state)) }.isFailure)
        }
    }

    @Test fun trustedStorageLoadsLargeHistoryThatExternalImportsReject() {
        val original = fixture().copy(history = listOf(HistoryEntry(alarmId = "a", label = "Wake", action = HistoryAction.MISSED, detail = "x".repeat(10_000_000))))
        val encoded = StateCodec.encode(original, RuntimeState())
        assertTrue(runCatching { StateCodec.readBackup(encoded) }.isFailure)
        val restored = StateCodec.readStore(encoded).first
        assertEquals(original.alarms, restored.alarms)
        assertEquals(original.history, restored.history)
        assertEquals(original.preferences, restored.preferences)
    }
}
