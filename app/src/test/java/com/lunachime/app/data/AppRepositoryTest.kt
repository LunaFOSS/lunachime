package com.lunachime.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lunachime.app.runtime.*
import com.lunachime.core.*
import java.io.File
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppRepositoryTest {
    private lateinit var context: Context
    private lateinit var repo: AppRepository
    private lateinit var store: File

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext<Context>().createDeviceProtectedStorageContext()
        store = File(context.filesDir, "lunachime.json")
        resetRepository(context)
        repo = AppRepository.get(context)
    }

    @After fun tearDown() = resetRepository(context)

    private fun restart() {
        resetRepositoryInstance()
        repo = AppRepository.get(context)
    }

    private fun expectSuccess(result: Result<Unit>) { assertTrue(result.exceptionOrNull()?.message, result.isSuccess) }

    @Test fun timerControlsPersistLocallyAcrossRestartAndAlarmBackupRestore() {
        val alarmBackup = repo.exportJson()
        expectSuccess(repo.saveTimer("Tea", 90_000, start = true))
        expectSuccess(repo.saveTimer("Laundry", 3_600_000))
        val tea = repo.runtime.value.timers.first()
        assertEquals(TimerStatus.RUNNING, tea.status)
        assertEquals(TimerStatus.READY, repo.runtime.value.timers.last().status)
        assertEquals(alarmBackup, repo.exportJson())

        expectSuccess(repo.pauseTimer(tea.id))
        val paused = repo.runtime.value.timers.first()
        assertEquals(TimerStatus.PAUSED, paused.status)
        restart()
        expectSuccess(repo.importJson(alarmBackup))
        assertEquals(paused, repo.runtime.value.timers.first())

        expectSuccess(repo.startTimer(tea.id))
        val resumed = repo.runtime.value.timers.first()
        assertEquals(TimerStatus.RUNNING, resumed.status)
        assertEquals(paused.remainingMillis, resumed.remainingMillis)
        assertNotEquals(tea.runId, resumed.runId)

        expectSuccess(repo.resetTimer(tea.id))
        assertEquals(TimerStatus.READY, repo.runtime.value.timers.first().status)
        expectSuccess(repo.deleteTimer(tea.id))
        assertEquals("Laundry", repo.runtime.value.timers.single().label)
        assertTrue(repo.state.value.alarms.isEmpty())
    }

    private fun protectedAlarm(): Alarm {
        val profile = AlarmProfile(id = "protected", name = "Protected", settings = mapOf("protectionMinutes" to "30", "volume" to "90"))
        expectSuccess(repo.saveProfile(profile))
        val group = AlarmGroup(id = "group", name = "Morning", profileId = profile.id)
        expectSuccess(repo.saveGroup(group))
        val alarm = Alarm(id = "alarm", groupId = group.id, label = "Wake", schedule = Schedule(type = ScheduleType.COUNTDOWN, countdownAt = Instant.now().plusSeconds(600)))
        expectSuccess(repo.saveAlarm(alarm))
        return alarm
    }

    @Test fun pinsSurviveRestartAndBackupInOrderWithoutChangingProtectedAlarms() {
        val first = protectedAlarm()
        val second = Alarm(id = "second", enabled = false)
        expectSuccess(repo.saveAlarm(second))
        val savedAlarms = repo.state.value.alarms
        val runtime = repo.runtime.value

        expectSuccess(repo.setAlarmPinned(second.id, true))
        expectSuccess(repo.setAlarmPinned(first.id, true))
        expectSuccess(repo.setAlarmPinned(second.id, true))
        assertEquals(listOf(second.id, first.id), repo.state.value.pinnedAlarmIds())
        assertEquals(savedAlarms, repo.state.value.alarms)
        assertEquals(runtime, repo.runtime.value)

        val backup = repo.exportJson()
        restart()
        assertEquals(listOf(second.id, first.id), repo.state.value.pinnedAlarmIds())

        expectSuccess(repo.deleteAlarm(second.id))
        assertEquals(listOf(first.id), repo.state.value.pinnedAlarmIds())
        val replacement = second.copy(label = "Replacement")
        expectSuccess(repo.saveAlarm(replacement))
        assertEquals(listOf(first.id), repo.state.value.pinnedAlarmIds())

        expectSuccess(repo.setAlarmPinned(first.id, false))
        assertTrue(repo.state.value.pinnedAlarmIds().isEmpty())
        expectSuccess(repo.importJson(backup))
        assertEquals(listOf(second.id, first.id), repo.state.value.pinnedAlarmIds())
    }

    @Test fun creatingAnAlarmWithNoFutureRingsFailsForEveryRecurrence() {
        val yesterday = LocalDate.now(ZoneId.of("UTC")).minusDays(1)
        val base = Schedule(zoneId = "UTC", oneTimeDate = yesterday, endDate = yesterday, dates = setOf(yesterday),
            countdownAt = Instant.now().minusSeconds(30), cronExpression = "0 7 * * *")
        for (type in ScheduleType.entries) {
            val alarm = Alarm(schedule = base.copy(type = type), enabled = type != ScheduleType.ONCE)
            assertEquals(type.name, "Schedule has no future rings", repo.saveAlarm(alarm).exceptionOrNull()?.message)
            assertTrue(repo.state.value.alarms.isEmpty())
            assertTrue(repo.runtime.value.scheduled.isEmpty())
        }
    }

    @Test fun removingTheOnlyFuturePostAlarmRequiresReschedulingTheAlarm() {
        val pastTarget = Instant.now().minusSeconds(90)
        val profile = AlarmProfile(settings = mapOf("post.enabled" to "true", "post.offsetMinutes" to "5"))
        expectSuccess(repo.saveProfile(profile))
        val alarm = Alarm(profileId = profile.id, schedule = Schedule(type = ScheduleType.COUNTDOWN, countdownAt = pastTarget))

        assertEquals("Schedule has no future rings", futureRingError(repo.state.value, alarm, pastTarget.plusSeconds(300)))
        expectSuccess(repo.saveAlarm(alarm))
        val post = repo.runtime.value.scheduled.single()
        assertEquals(AlarmStage.POST, post.stage)
        assertEquals(pastTarget.plusSeconds(300).toEpochMilli(), post.triggerAt)

        val expiredEdit = alarm.copy(profileId = null, label = "Elapsed")
        assertEquals("Schedule has no future rings", repo.saveAlarm(expiredEdit).exceptionOrNull()?.message)
        assertEquals(alarm, repo.state.value.alarms.single())
        assertEquals(post, repo.runtime.value.scheduled.single())

        val futureTarget = Instant.now().plusSeconds(600)
        val futureEdit = expiredEdit.copy(schedule = alarm.schedule.copy(countdownAt = futureTarget))
        expectSuccess(repo.saveAlarm(futureEdit))
        assertEquals(futureEdit, repo.state.value.alarms.single())
        val main = repo.runtime.value.scheduled.single()
        assertEquals(AlarmStage.MAIN, main.stage)
        assertEquals(futureTarget.toEpochMilli(), main.triggerAt)
    }

    @Test fun extraRingPersistsSchedulesAndMovesIndependently() {
        val day = Instant.now().atZone(ZoneOffset.UTC).toLocalDate().plusDays(1)
        val alarm = Alarm(schedule = Schedule(type = ScheduleType.DAILY, time = LocalTime.NOON, zoneId = "UTC", startDate = day))
        expectSuccess(repo.saveAlarm(alarm))
        val original = day.atTime(LocalTime.NOON).toInstant(ZoneOffset.UTC)
        val extra = original.minusSeconds(1)
        expectSuccess(repo.addExtraOccurrence(alarm.id, extra))
        assertEquals(extra.toEpochMilli(), repo.runtime.value.scheduled.single().occurrenceAt)
        assertTrue(repo.addExtraOccurrence(alarm.id, extra).isFailure)
        assertTrue(repo.addExtraOccurrence(alarm.id, original).isFailure)

        val moved = original.plusSeconds(600)
        assertFalse(crossesOccurrence(repo.state.value.alarms.single(), emptyList(), extra, moved))
        expectSuccess(repo.adjustNextOccurrence(alarm.id, extra, moved, allowCrossing = false))
        val export = repo.exportJson()
        restart()
        assertEquals(alarm.copy(extraOccurrences = listOf(moved)), repo.state.value.alarms.single())
        assertEquals(original.toEpochMilli(), repo.runtime.value.scheduled.single().occurrenceAt)
        expectSuccess(repo.saveAlarm(alarm.copy(label = "Updated name")))
        assertEquals(listOf(moved), repo.state.value.alarms.single().extraOccurrences)

        expectSuccess(repo.removeExtraOccurrence(alarm.id, moved))
        assertTrue(repo.state.value.alarms.single().extraOccurrences.isEmpty())
        expectSuccess(repo.importJson(export))
        assertEquals(alarm.copy(extraOccurrences = listOf(moved)), repo.state.value.alarms.single())
    }

    @Test fun extraRingsAreProtectedAndARegularAdjustmentCanBeCleared() {
        val locked = protectedAlarm()
        assertTrue(repo.addExtraOccurrence(locked.id, Instant.now().plusSeconds(7200)).isFailure)

        val now = Instant.now()
        val day = now.atZone(ZoneOffset.UTC).toLocalDate().plusDays(1)
        val alarm = Alarm(schedule = Schedule(type = ScheduleType.ONCE, oneTimeDate = day, time = LocalTime.NOON, zoneId = "UTC"))
        expectSuccess(repo.saveAlarm(alarm))
        val original = day.atTime(LocalTime.NOON).toInstant(ZoneOffset.UTC)
        val moved = original.plusSeconds(300)
        expectSuccess(repo.adjustNextOccurrence(alarm.id, original, moved, allowCrossing = false))
        expectSuccess(repo.clearOccurrenceAdjustment(alarm.id, original, moved))
        assertEquals(original.toEpochMilli(), repo.runtime.value.scheduled.single { it.alarmId == alarm.id }.occurrenceAt)
        assertTrue(repo.clearOccurrenceAdjustment(alarm.id, original, moved).isFailure)
    }

    @Test fun savedAlarmsPreferencesAndSkipsSurviveProcessRecreation() {
        val alarm = Alarm(id = "alarm", schedule = Schedule(type = ScheduleType.COUNTDOWN, countdownAt = Instant.now().plusSeconds(3600)), overrides = mapOf("pre.volume" to "15", "post.volume" to "95"))
        expectSuccess(repo.saveAlarm(alarm))
        expectSuccess(repo.updatePreferences(mapOf("theme" to "DARK", "accent" to "TEAL")))
        expectSuccess(repo.skipNext(alarm.id))
        val expected = repo.state.value
        restart()
        assertNull(repo.loadError.value)
        assertEquals(expected, repo.state.value)
        assertEquals(15, repo.state.value.resolve(alarm).stage(AlarmStage.PRE).int("volume"))
    }

    @Test fun changingAlarmDefaultsUpdatesInheritedSettingsAndUpcomingStages() {
        val schedule = Schedule(type = ScheduleType.COUNTDOWN, countdownAt = Instant.now().plusSeconds(3600))
        val existing = Alarm(label = "Existing alarm", schedule = schedule)
        val profile = AlarmProfile(name = "Pinned volume", settings = mapOf("volume" to "46"))
        val profiled = Alarm(label = "Profile alarm", profileId = profile.id, schedule = schedule)
        val overridden = Alarm(label = "Custom alarm", profileId = profile.id, schedule = schedule,
            overrides = mapOf("volume" to "52", "pre.enabled" to "false"))
        expectSuccess(repo.saveProfile(profile))
        expectSuccess(repo.saveAlarm(existing))
        expectSuccess(repo.saveAlarm(profiled))
        expectSuccess(repo.saveAlarm(overridden))

        assertEquals(Settings.default("volume"), repo.state.value.resolve(existing).string("volume"))
        assertTrue(repo.runtime.value.scheduled.all { it.stage == AlarmStage.MAIN })
        val defaults = mapOf("volume" to "35", "pre.enabled" to "true", "pre.volume" to "18")
        expectSuccess(repo.saveAlarmDefaults(defaults))
        val saved = repo.state.value
        assertEquals(listOf(existing, profiled, overridden), saved.alarms)
        assertEquals(profile, saved.profiles.single())
        assertEquals(35, saved.resolve(existing).int("volume"))
        assertEquals(46, saved.resolve(profiled).int("volume"))
        assertEquals(52, saved.resolve(overridden).int("volume"))
        assertEquals(18, saved.resolve(profiled).stage(AlarmStage.PRE).int("volume"))
        assertEquals(setOf(existing.id, profiled.id), repo.runtime.value.scheduled
            .filter { it.stage == AlarmStage.PRE }.map { it.alarmId }.toSet())

        restart()
        assertEquals(saved, repo.state.value)
        val backup = repo.exportJson()
        expectSuccess(repo.saveAlarmDefaults(emptyMap()))
        assertTrue(repo.state.value.alarmDefaults.isEmpty())
        assertEquals(Settings.default("volume"), repo.state.value.resolve(existing).string("volume"))
        assertTrue(repo.runtime.value.scheduled.all { it.stage == AlarmStage.MAIN })
        expectSuccess(repo.importJson(backup))
        assertEquals(saved, repo.state.value)
    }

    @Test fun invalidAlarmDefaultsLeaveTheSavedDefaultsIntact() {
        expectSuccess(repo.saveAlarmDefaults(mapOf("volume" to "52")))
        val before = repo.state.value
        val bytes = store.readBytes()

        assertTrue(repo.saveAlarmDefaults(mapOf("pre.volume" to "101")).isFailure)
        assertEquals(before, repo.state.value)
        assertArrayEquals(bytes, store.readBytes())
    }

    @Test fun clearingSkipsRemovesOnlyThatAlarmsSkipHistoryAcrossRestart() {
        val due = Instant.now().plusSeconds(3600)
        val alarm = Alarm(id = "wake", schedule = Schedule(type = ScheduleType.COUNTDOWN, countdownAt = due))
        val other = alarm.copy(id = "tea")
        expectSuccess(repo.saveAlarm(alarm))
        expectSuccess(repo.saveAlarm(other))
        expectSuccess(repo.skipNext(alarm.id))
        expectSuccess(repo.skipTomorrow(alarm.id))
        expectSuccess(repo.skipNext(other.id))
        val ring = HistoryEntry(alarmId = alarm.id, label = alarm.label, action = HistoryAction.RANG)
        repo.transaction { state, runtime -> state.copy(history = state.history + ring) to runtime }

        expectSuccess(repo.clearSkips(alarm.id))
        restart()

        val state = repo.state.value
        assertEquals(listOf(other.id), state.skips.map { it.alarmId })
        assertEquals(listOf(other.id), state.history.filter { it.action == HistoryAction.SKIPPED }.map { it.alarmId })
        assertEquals(ring, state.history.single { it.action == HistoryAction.RANG })
        assertEquals(due, Recurrence.nextOccurrence(state.alarms.first { it.id == alarm.id }, Instant.now(), state.skips)?.at)
    }

    @Test fun protectedAlarmRejectsEditToggleDeleteAndProfileWeakening() {
        val alarm = protectedAlarm()
        val original = repo.state.value
        assertTrue(repo.saveAlarm(alarm.copy(overrides = mapOf("protectionMinutes" to "0"))).isFailure)
        assertTrue(repo.toggleAlarm(alarm.id, false).isFailure)
        assertTrue(repo.deleteAlarm(alarm.id).isFailure)
        assertTrue(repo.saveProfile(original.profiles.single().copy(settings = mapOf("protectionMinutes" to "0"))).isFailure)
        assertEquals(original, repo.state.value)
    }

    @Test fun protectedAlarmRejectsEffectiveDefaultChangesButAllowsOverriddenDefaultsToChange() {
        val alarm = protectedAlarm()
        val defaults = mapOf("volume" to "35")
        expectSuccess(repo.saveAlarmDefaults(defaults))
        val original = repo.state.value
        assertEquals(90, original.resolve(alarm).int("volume"))

        val result = repo.saveAlarmDefaults(defaults + ("loop" to "false"))
        assertEquals("This alarm is protected before it rings", result.exceptionOrNull()?.message)
        assertEquals(original, repo.state.value)
    }

    @Test fun selectiveSettingsKeepAlarmsAndRejectProtectedDefaultChangesAtomically() {
        protectedAlarm()
        val original = repo.state.value
        val exported = SettingsFile.capture(AppState(preferences = mapOf("theme" to "DARK"), alarmDefaults = mapOf("loop" to "false")))
        val file = SettingsFile.read(exported.encode(setOf("theme", "alarmDefaults.loop")))
        assertTrue(repo.importSettings(file, file.values.keys).isFailure)
        assertEquals(original, repo.state.value)

        expectSuccess(repo.importSettings(file, setOf("theme")))
        restart()
        assertEquals(original.copy(preferences = original.preferences + ("theme" to "DARK")), repo.state.value)
    }

    @Test fun groupAndProfileDeletionCannotBypassInheritedProtection() {
        protectedAlarm()
        val original = repo.state.value
        assertTrue(repo.deleteProfile("protected").isFailure)
        assertTrue(repo.deleteGroup("group").isFailure)
        assertTrue(repo.saveGroup(original.groups.single().copy(profileId = null)).isFailure)
        assertEquals(original, repo.state.value)
    }

    @Test fun deletingExplicitProfileDoesNotSilentlyAdoptGroupProfile() {
        val groupProfile = AlarmProfile(id = "group-profile", settings = mapOf("volume" to "95"))
        val explicit = AlarmProfile(id = "explicit", settings = mapOf("volume" to "20"))
        expectSuccess(repo.saveProfile(groupProfile)); expectSuccess(repo.saveProfile(explicit))
        val group = AlarmGroup(id = "group", profileId = groupProfile.id)
        expectSuccess(repo.saveGroup(group))
        val alarm = Alarm(id = "alarm", groupId = group.id, profileId = explicit.id, schedule = Schedule(type = ScheduleType.COUNTDOWN, countdownAt = Instant.now().plusSeconds(3600)))
        expectSuccess(repo.saveAlarm(alarm)); expectSuccess(repo.deleteProfile(explicit.id))
        val updated = repo.state.value.alarms.single()
        assertNull(updated.profileId)
        assertFalse(updated.useGroupProfile)
        assertNull(repo.state.value.effectiveProfile(updated).profile)
    }

    @Test fun importingAlarmDataCannotInjectActiveSessionsOrMarkRingsDelivered() {
        val alarm = Alarm(id = "wake", schedule = Schedule(type = ScheduleType.COUNTDOWN, countdownAt = Instant.now().plusSeconds(3600)))
        val session = AlarmSession(
            alarmId = alarm.id,
            label = alarm.label,
            message = "",
            occurrenceAt = System.currentTimeMillis(),
            sequenceDate = LocalDate.now().toString(),
            values = emptyMap(),
            status = SessionStatus.RINGING,
        )
        val foreignRuntime = RuntimeState(sessions = listOf(session), delivered = listOf("other-device"))
        val document = StateCodec.encode(AppState(alarms = listOf(alarm)), foreignRuntime)
        expectSuccess(repo.importJson(document))
        restart()

        assertEquals(alarm, repo.state.value.alarms.single())
        val runtime = repo.runtime.value
        assertTrue(runtime.sessions.isEmpty())
        assertTrue(runtime.delivered.isEmpty())
        assertEquals(alarm.id, runtime.scheduled.single().alarmId)
    }

    @Test fun backupRestoreCannotReplaceProtectedAlarmsOrAddProtectedSkips() {
        val alarm = protectedAlarm()
        val original = repo.state.value
        val beforeBytes = store.readBytes()
        assertTrue(repo.importJson(StateCodec.encode(AppState())).isFailure)
        assertTrue(repo.importJson(StateCodec.encode(original.copy(alarms = listOf(alarm.copy(enabled = false))))).isFailure)
        val skipped = original.copy(skips = listOf(Recurrence.skipNext(alarm, Instant.now())!!))
        assertTrue(repo.importJson(StateCodec.encode(skipped)).isFailure)
        assertEquals(original, repo.state.value)
        assertArrayEquals(beforeBytes, store.readBytes())
    }

    @Test fun inSequenceSkipExceptionDoesNotAllowTomorrowSkipOrEdits() {
        val local = Instant.now().atZone(ZoneId.of("UTC"))
        val alarm = Alarm(id = "sequence", schedule = Schedule(type = ScheduleType.INTERVAL, time = local.minusMinutes(10).toLocalTime().withSecond(0).withNano(0), endTime = local.plusMinutes(30).toLocalTime().withSecond(0).withNano(0), days = DayOfWeek.entries.toSet(), intervalMinutes = 5, zoneId = "UTC"),
            overrides = mapOf("protectionMinutes" to "30", "protectSkips" to "true", "protectSequenceSkips" to "false"))
        expectSuccess(repo.saveAlarm(alarm))
        assertTrue(repo.skipNext(alarm.id).isFailure)
        val sequenceDate = Recurrence.sequenceDateFor(alarm.schedule, Instant.now())
        repo.transaction { state, runtime -> state to runtime.copy(startedSequences = listOf("${alarm.id}@$sequenceDate")) }
        expectSuccess(repo.skipNext(alarm.id))
        expectSuccess(repo.skipRemainder(alarm.id))
        assertTrue(repo.skipTomorrow(alarm.id).isFailure)
        assertTrue(repo.toggleAlarm(alarm.id, false).isFailure)
    }

    @Test fun activeSnoozedAlarmRejectsMutationEvenWithoutTimedProtection() {
        val alarm = Alarm(id = "alarm", schedule = Schedule(type = ScheduleType.COUNTDOWN, countdownAt = Instant.now().plusSeconds(3600)))
        expectSuccess(repo.saveAlarm(alarm))
        repo.transaction { state, runtime -> state to runtime.copy(sessions = listOf(AlarmSession(alarmId = alarm.id, label = alarm.label, message = "", occurrenceAt = System.currentTimeMillis(), sequenceDate = LocalDate.now().toString(), values = emptyMap(), status = SessionStatus.SNOOZED, wakeAt = System.currentTimeMillis() + 300_000))) }
        val original = repo.state.value
        val session = repo.runtime.value.sessions.single()
        assertTrue(repo.deleteAlarm(alarm.id).isFailure)
        assertTrue(repo.saveAlarm(alarm.copy(label = "Changed")).isFailure)
        val result = repo.saveAlarmDefaults(mapOf("volume" to "37"))
        assertEquals("This alarm is ringing, queued, or snoozed", result.exceptionOrNull()?.message)
        assertEquals(original, repo.state.value)
        assertEquals(session, repo.runtime.value.sessions.single())
        restart()
        assertEquals(SessionStatus.SNOOZED, repo.runtime.value.sessions.single().status)
        assertTrue(repo.deleteAlarm(alarm.id).isFailure)
    }

    @Test fun overdueArmedAlarmRemainsProtectedWhileDeliveryIsPending() {
        val target = Instant.now().minusSeconds(5)
        val alarm = Alarm(id = "overdue", schedule = Schedule(type = ScheduleType.COUNTDOWN, countdownAt = target), overrides = mapOf("protectionMinutes" to "30"))
        val event = ScheduledEvent(alarm.id, target.toEpochMilli(), target.atZone(alarm.schedule.zone()).toLocalDate().toString(), AlarmStage.MAIN, target.toEpochMilli())
        repo.transaction { state, runtime -> state.copy(alarms = listOf(alarm)) to runtime.copy(scheduled = listOf(event)) }
        assertTrue(repo.toggleAlarm(alarm.id, false).isFailure)
        assertTrue(repo.deleteAlarm(alarm.id).isFailure)
    }

    @Test fun unreadableStoreBlocksWritesAndIsPreservedWhenRestoringABackup() {
        val corrupt = "{partial file"
        val folder = requireNotNull(store.parentFile)
        folder.mkdirs()
        store.writeText(corrupt)
        restart()
        assertNotNull(repo.loadError.value)
        assertTrue(repo.updatePreferences(mapOf("theme" to "LIGHT")).isFailure)
        assertEquals(corrupt, store.readText())

        val recovered = AppState(alarms = listOf(Alarm(enabled = false)))
        expectSuccess(repo.importJson(StateCodec.encode(recovered)))
        restart()

        assertNull(repo.loadError.value)
        assertEquals(recovered, repo.state.value)
        val preserved = folder.listFiles().orEmpty().single { it.name.startsWith("lunachime-unreadable-") }
        assertEquals(corrupt, preserved.readText())
    }

    @Test fun malformedImportLeavesExistingAlarmsAndPreferencesUntouched() {
        expectSuccess(repo.updatePreferences(mapOf("theme" to "LIGHT")))
        val original = repo.state.value
        assertTrue(repo.importJson("not valid json").isFailure)
        assertEquals(original, repo.state.value)
        restart()
        assertEquals(original, repo.state.value)
    }

    @Test fun itemLimitRejectsWriteBeforeReplacingReadableSavedConfiguration() {
        val profiles = (1..500).map { AlarmProfile(id = "profile-$it", name = "Profile $it") }
        repo.transaction { state, runtime -> state.copy(profiles = profiles) to runtime }
        val before = repo.state.value
        val bytes = store.readBytes()
        assertTrue(repo.saveProfile(AlarmProfile(id = "profile-501", name = "One too many")).isFailure)
        assertEquals(before, repo.state.value)
        assertArrayEquals(bytes, store.readBytes())
        restart()
        assertNull(repo.loadError.value)
        assertEquals(profiles, repo.state.value.profiles)
    }

    @Test fun skippingRemainderRemovesPendingSequenceSessionsButKeepsCurrentAndUnrelated() {
        val now = Instant.now()
        val date = now.atZone(ZoneId.of("UTC")).toLocalDate().toString()
        val alarm = Alarm(id = "sequence", schedule = Schedule(type = ScheduleType.INTERVAL, time = LocalTime.MIDNIGHT, endTime = LocalTime.of(23, 59), intervalMinutes = 1, days = DayOfWeek.entries.toSet(), zoneId = "UTC"))
        val other = alarm.copy(id = "other")
        expectSuccess(repo.saveAlarm(alarm)); expectSuccess(repo.saveAlarm(other))
        fun session(id: String, alarmId: String = alarm.id, status: SessionStatus, sequence: String = date) = AlarmSession(
            id = id, alarmId = alarmId, label = id, message = "", occurrenceAt = now.minusSeconds(300).toEpochMilli(), sequenceDate = sequence,
            values = emptyMap(), status = status, startedAt = if (status == SessionStatus.RINGING) now.toEpochMilli() else 0,
            wakeAt = now.plusSeconds(300).toEpochMilli(),
        )
        val current = session("current", status = SessionStatus.RINGING)
        val queued = session("queued", status = SessionStatus.QUEUED)
        val snoozed = session("snoozed", status = SessionStatus.SNOOZED)
        val unrelated = session("unrelated", alarmId = other.id, status = SessionStatus.QUEUED)
        val anotherDay = session("another-day", status = SessionStatus.SNOOZED, sequence = LocalDate.parse(date).plusDays(1).toString())
        repo.transaction { state, runtime -> state to runtime.copy(sessions = listOf(current, queued, snoozed, unrelated, anotherDay)) }
        expectSuccess(repo.skipRemainder(alarm.id))
        assertEquals(setOf("current", "unrelated", "another-day"), repo.runtime.value.sessions.map { it.id }.toSet())
        assertEquals("current", repo.runtime.value.active!!.id)
    }

    @Test fun skippingCronRemainderCoversAllExpressionsAndStagesForTheAlarmsDay() {
        val now = Instant.now()
        val zone = ZoneOffset.ofHours(12 - now.atOffset(ZoneOffset.UTC).hour)
        val today = now.atOffset(zone).toLocalDate()
        val tomorrow = today.plusDays(1)
        val alarm = Alarm(
            label = "Morning alarm",
            schedule = Schedule(type = ScheduleType.CRON, cronExpression = "0,15 12,13 * * *\n45 14 * * *", zoneId = zone.id),
            overrides = mapOf("pre.enabled" to "true", "pre.offsetMinutes" to "5", "post.enabled" to "true", "post.offsetMinutes" to "5"),
        )
        expectSuccess(repo.saveAlarm(alarm))
        assertEquals(today.toString(), repo.runtime.value.scheduled.single { it.stage == AlarmStage.MAIN }.sequenceDate)
        val active = AlarmSession(
            alarmId = alarm.id, label = alarm.label, message = "",
            occurrenceAt = today.atTime(12, 0).toInstant(zone).toEpochMilli(), sequenceDate = today.toString(),
            status = SessionStatus.RINGING, startedAt = now.toEpochMilli(), values = mapOf("challengeType" to "MATH"),
            challenge = ChallengeState("MATH", "2 + 3", "5"),
        )
        repo.transaction { state, runtime -> state to runtime.copy(sessions = listOf(active)) }

        assertTrue(repo.skipNext(alarm.id, "stale-session").isFailure)
        assertTrue(repo.skipRemainder(alarm.id, "stale-session").isFailure)
        assertTrue(repo.state.value.skips.isEmpty())
        expectSuccess(repo.skipRemainder(alarm.id, active.id))
        restart()

        val skip = repo.state.value.skips.single()
        assertEquals(SkipKind.REMAINDER, skip.kind)
        assertEquals(today, skip.date)
        assertEquals(active, repo.runtime.value.active)
        val events = repo.runtime.value.scheduled
        assertEquals(AlarmStage.entries.toSet(), events.map { it.stage }.toSet())
        assertEquals(setOf(tomorrow.toString()), events.map { it.sequenceDate }.toSet())
        assertEquals(setOf(tomorrow.atTime(12, 0).toInstant(zone).toEpochMilli()), events.map { it.occurrenceAt }.toSet())

        expectSuccess(repo.clearSkips(alarm.id))
        assertEquals(today.toString(), repo.runtime.value.scheduled.single { it.stage == AlarmStage.MAIN }.sequenceDate)
        assertTrue(repo.state.value.skips.isEmpty())
        assertTrue(repo.state.value.history.none { it.action == HistoryAction.SKIPPED })
        assertEquals(active, repo.runtime.value.active)
    }

    @Test fun cronRemainderUsesSeparateProtectionAfterTheFirstRing() {
        val now = Instant.now()
        val zone = ZoneOffset.ofHours(12 - now.atOffset(ZoneOffset.UTC).hour)
        val today = now.atOffset(zone).toLocalDate()
        val allowAfterStart = Alarm(
            schedule = Schedule(type = ScheduleType.CRON, cronExpression = "* * * * *", zoneId = zone.id),
            overrides = mapOf("protectionMinutes" to "30", "protectSkips" to "true", "protectSequenceSkips" to "false"),
        )
        val protectAfterStart = allowAfterStart.copy(id = "protect-after-start", overrides = allowAfterStart.overrides +
            mapOf("protectSkips" to "false", "protectSequenceSkips" to "true"))
        expectSuccess(repo.saveAlarm(allowAfterStart))
        expectSuccess(repo.saveAlarm(protectAfterStart))
        assertFalse(repo.skipRemainder(allowAfterStart.id).isSuccess)
        expectSuccess(repo.skipRemainder(protectAfterStart.id))
        expectSuccess(repo.clearSkips(protectAfterStart.id))

        repo.transaction { state, runtime ->
            state to runtime.copy(startedSequences = listOf("${allowAfterStart.id}@$today", "${protectAfterStart.id}@$today"))
        }
        restart()

        expectSuccess(repo.skipNext(allowAfterStart.id))
        expectSuccess(repo.skipRemainder(allowAfterStart.id))
        assertFalse(repo.skipTomorrow(allowAfterStart.id).isSuccess)
        assertFalse(repo.skipNext(protectAfterStart.id).isSuccess)
        assertFalse(repo.skipRemainder(protectAfterStart.id).isSuccess)
    }

    @Test fun skippingNextTargetsAlreadyQueuedOccurrenceBeforeFutureSchedule() {
        val now = Instant.now()
        val date = now.atZone(ZoneId.of("UTC")).toLocalDate().toString()
        val alarm = Alarm(id = "sequence", schedule = Schedule(type = ScheduleType.INTERVAL, time = LocalTime.MIDNIGHT, endTime = LocalTime.of(23, 59), intervalMinutes = 1, days = DayOfWeek.entries.toSet(), zoneId = "UTC"))
        expectSuccess(repo.saveAlarm(alarm))
        val current = AlarmSession(id = "current", alarmId = alarm.id, label = "Wake", message = "", occurrenceAt = now.minusSeconds(120).toEpochMilli(), sequenceDate = date, values = emptyMap(), status = SessionStatus.RINGING, startedAt = now.toEpochMilli())
        val queued = current.copy(id = "queued", status = SessionStatus.QUEUED, occurrenceAt = now.minusSeconds(60).toEpochMilli(), startedAt = 0)
        val later = current.copy(id = "snoozed", status = SessionStatus.SNOOZED, wakeAt = now.plusSeconds(600).toEpochMilli(), startedAt = 0)
        repo.transaction { state, runtime -> state to runtime.copy(sessions = listOf(current, queued, later)) }
        expectSuccess(repo.skipNext(alarm.id))
        assertEquals(setOf("current", "snoozed"), repo.runtime.value.sessions.map { it.id }.toSet())
        assertEquals(queued.occurrenceAt, repo.state.value.skips.single().at!!.toEpochMilli())
        assertEquals("current", repo.runtime.value.active!!.id)
    }

}
