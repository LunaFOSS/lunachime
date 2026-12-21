package com.lunachime.core

import java.time.Instant
import java.time.LocalTime
import org.junit.Assert.*
import org.junit.Test

class SettingsProtectionTest {
    private val profile = AlarmProfile(id = "p", settings = mapOf("volume" to "70", "loop" to "false", "protectionMinutes" to "30"))
    private val group = AlarmGroup(id = "g", profileId = profile.id)
    private val alarm = Alarm(id = "a", groupId = group.id, schedule = Schedule(type = ScheduleType.DAILY, time = LocalTime.of(7, 0), zoneId = "UTC"))
    private val state = AppState(alarms = listOf(alarm), profiles = listOf(profile), groups = listOf(group))
    private val now = Instant.parse("2026-11-02T06:45:00Z")

    @Test fun `group profile supplies inherited settings and individual overrides win`() {
        val alarm = alarm.copy(overrides = mapOf("volume" to "95"))
        val settings = state.resolve(alarm)
        assertEquals(95, settings.int("volume"))
        assertFalse(settings.bool("loop"))
        assertTrue(state.effectiveProfile(alarm).fromGroup)
    }

    @Test fun `explicit profile replaces group profile and no profile opts out`() {
        val other = AlarmProfile(id = "other", settings = mapOf("volume" to "20"))
        val state = state.copy(profiles = state.profiles + other)
        assertEquals(20, state.resolve(alarm.copy(profileId = other.id)).int("volume"))
        assertEquals(Settings.default("volume").toInt(), state.resolve(alarm.copy(useGroupProfile = false)).int("volume"))
    }

    @Test fun `changed alarm defaults update existing alarms where a profile or override leaves a value unset`() {
        val configured = alarm.copy(overrides = mapOf("pre.volume" to "25"))
        val standalone = configured.copy(useGroupProfile = false)
        val original = state.copy(alarmDefaults = mapOf("volume" to "40", "post.loop" to "true"))
        val updated = original.copy(alarmDefaults = mapOf("volume" to "60", "pre.enabled" to "true", "pre.volume" to "30", "post.loop" to "false"))
        val settings = updated.resolve(configured)

        assertEquals(40, original.resolve(standalone).int("volume"))
        assertEquals(60, updated.resolve(standalone).int("volume"))
        assertEquals(70, settings.int("volume"))
        assertTrue(settings.stage(AlarmStage.PRE).bool("enabled"))
        assertEquals(25, settings.stage(AlarmStage.PRE).int("volume"))
        assertTrue(original.resolve(configured).stage(AlarmStage.POST).bool("loop"))
        assertFalse(settings.stage(AlarmStage.POST).bool("loop"))
        assertEquals(Settings.default("post.volume"), settings.stage(AlarmStage.POST).string("volume"))
        assertEquals("false", settings.flattened()["post.loop"])
    }

    @Test fun `pre and post settings have independent values and defaults`() {
        val settings = Settings.resolve(mapOf("volume" to "100", "pre.volume" to "20", "post.loop" to "false"), mapOf("pre.volume" to "30"))
        assertEquals(30, settings.stage(AlarmStage.PRE).int("volume"))
        assertEquals(Settings.default("volume").toInt(), settings.stage(AlarmStage.POST).int("volume"))
        assertTrue(settings.stage(AlarmStage.PRE).bool("loop"))
        assertFalse(settings.stage(AlarmStage.POST).bool("loop"))
    }

    @Test fun `snooze shrinks to floor and raises volume without overflow`() {
        val settings = Settings.resolve(overrides = mapOf("snoozeMinutes" to "10", "snoozeDecreaseMinutes" to "3", "snoozeMinMinutes" to "2", "volume" to "80", "snoozeVolumeIncrease" to "15"))
        assertEquals(listOf(10, 7, 4, 2, 2), (0..4).map(settings::snoozeDurationMinutes))
        assertEquals(listOf(80, 95, 100, 100), (0..3).map(settings::volumeForSnooze))
    }

    @Test fun `snooze count limit and unlimited setting are respected`() {
        assertTrue(Settings.resolve().canSnooze(2))
        assertFalse(Settings.resolve().canSnooze(3))
        assertTrue(Settings.resolve(overrides = mapOf("snoozeMax" to "0")).canSnooze(1000))
        assertFalse(Settings.resolve(overrides = mapOf("snoozeEnabled" to "false")).canSnooze(0))
    }

    @Test fun `protection evaluates saved profile settings before mutation`() {
        assertFalse(Protection.canModify(state, alarm, now))
        assertTrue(Protection.canModify(state, alarm, now.minusSeconds(31 * 60)))
    }

    @Test fun `alarm remains protected at exact scheduled instant`() {
        assertFalse(Protection.canModify(state, alarm, Instant.parse("2026-11-02T07:00:00Z")))
    }

    @Test fun `skip permissions and in-sequence skip permissions are independent`() {
        assertFalse(Protection.checkSkip(state, alarm, now, inSequence = false).allowed)
        assertTrue(Protection.checkSkip(state, alarm, now, inSequence = true).allowed)
        val strict = alarm.copy(overrides = mapOf("protectSkips" to "false", "protectSequenceSkips" to "true"))
        assertTrue(Protection.checkSkip(state, strict, now, inSequence = false).allowed)
        assertFalse(Protection.checkSkip(state, strict, now, inSequence = true).allowed)
    }

    @Test fun `permitted skip cannot erase protection for settings mutation`() {
        val skip = Recurrence.skipNext(alarm, now)!!
        val state = state.copy(skips = listOf(skip))
        assertFalse(Protection.canModify(state, alarm, now))
    }

    @Test fun `pre alarm and post alarm have their own protection boundaries`() {
        val alarm = alarm.copy(overrides = mapOf("protectionMinutes" to "5", "pre.enabled" to "true", "pre.offsetMinutes" to "30", "post.enabled" to "true", "post.offsetMinutes" to "30"))
        assertFalse(Protection.canModify(state, alarm, Instant.parse("2026-11-02T06:26:00Z")))
        assertTrue(Protection.canModify(state, alarm, Instant.parse("2026-11-02T06:36:00Z")))
        assertFalse(Protection.canModify(state, alarm, Instant.parse("2026-11-02T07:26:00Z")))
    }

    @Test fun `invalid imported setting values are rejected and numeric getters are bounded`() {
        assertEquals(4, Settings.validate(mapOf("volume" to "101", "loop" to "yes", "backgroundColor" to "red", "challengeText" to "")).size)
        assertEquals(100, Settings.resolve(overrides = mapOf("volume" to "1000000")).int("volume"))
        assertEquals(1f, Settings.resolve(overrides = mapOf("ttsRate" to "NaN")).float("ttsRate"))
    }
}
