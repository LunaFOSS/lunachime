package com.lunachime.app.data

import com.lunachime.core.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsTransferTest {
    private val source = AppState(
        preferences = mapOf("theme" to "DARK", "accent" to "INDIGO", "alarmSort" to "NEXT_RING", WORLD_CLOCK_ZONES to "UTC\nEurope/Paris"),
        alarmDefaults = mapOf("volume" to "52", "pre.volume" to "63", "post.volume" to "71"),
        alarms = listOf(Alarm(id = "source", label = "Secret alarm"))
    ).withPinnedAlarmIds(listOf("source"))

    @Test fun excludesPersonalRecordsAndRestoresOnlyCheckedSettingsIncludingExplicitResets() {
        val exported = SettingsFile.capture(source)
        val selected = setOf("theme", "clock24", "alarmDefaults.pre.volume", "alarmDefaults.loop", WORLD_CLOCK_ZONES)
        val text = exported.encode(selected)
        assertFalse(text.contains("Secret alarm"))
        assertFalse(text.contains("pinnedAlarmIds"))
        val file = SettingsFile.read(text)
        assertEquals(selected, file.values.keys)
        val receiving = AppState(alarms = listOf(Alarm(id = "keep")), alarmDefaults = mapOf("loop" to "false", "volume" to "42"),
            preferences = mapOf("theme" to "LIGHT", "clock24" to "true")).withPinnedAlarmIds(listOf("keep"))
        val applied = file.apply(receiving, selected - "theme")
        assertEquals(receiving.alarms, applied.alarms)
        assertEquals(receiving.pinnedAlarmIds(), applied.pinnedAlarmIds())
        assertEquals("LIGHT", applied.preferences["theme"])
        assertEquals("system", applied.preferences["clock24"])
        assertEquals(worldClockZones(source.preferences), worldClockZones(applied.preferences))
        assertEquals(mapOf("volume" to "42", "pre.volume" to "63"), applied.alarmDefaults)
    }

    @Test fun allPortablePreferencesAndAlarmStagesRoundTripWithoutAlarmPins() {
        val export = SettingsFile.capture(source)
        val document = SettingsFile.read(export.encode(export.values.keys))
        val applied = document.apply(AppState(), document.values.keys)
        assertEquals(source.alarmDefaults, applied.alarmDefaults)
        assertEquals("NEXT_RING", applied.preferences["alarmSort"])
        assertEquals("INDIGO", applied.preferences["accent"])
        assertTrue(applied.alarms.isEmpty())
        assertFalse(applied.preferences.containsKey("pinnedAlarmIds"))
    }

    @Test fun rejectsMalformedDocumentsBeforeReview() {
        fun malformed(json: String) = listOf(
            json + "garbage", json + "{}", json.dropLast(1),
            json.replace("\"version\"", "version"),
            json.replace("\"version\"", "\"version\": 1, \"version\""),
            json.replace("\"version\": 1", "\"version\": 1.5"),
        )
        val settings = SettingsFile.capture(source).encode(setOf("theme"))
        for (text in malformed(settings)) assertTrue(text, runCatching { SettingsFile.read(text) }.isFailure)
        val backup = StateCodec.encode(source)
        for (text in malformed(backup)) assertTrue(text, runCatching { StateCodec.readBackup(text) }.isFailure)
    }

    @Test fun ignoresUnknownKeysButRejectsInvalidValuesAndOtherAppsBeforeReview() {
        val json = JSONObject(SettingsFile.capture(source).encode(setOf("theme")))
        val settings = json.getJSONObject("settings")
        settings.put("future", "test")
        val file = SettingsFile.read(json.toString())
        assertEquals(1, file.unknown)
        assertEquals(setOf("theme"), file.values.keys)
        assertTrue(runCatching { StateCodec.readBackup(json.toString()) }.isFailure)
        assertTrue(runCatching { SettingsFile.read(StateCodec.encode(source)) }.isFailure)
        val backup = JSONObject(StateCodec.encode(source))
        backup.remove("alarms")
        assertTrue(runCatching { StateCodec.readBackup(backup.toString()) }.isFailure)
        for ((key, invalid) in mapOf("uiScale" to "NaN", "theme" to "Blue", "alarmDefaults.pre.volume" to "-1",
            WORLD_CLOCK_ZONES to "Unknown/Nowhere", "notifyReminders" to "yes")) {
            settings.put(key, invalid)
            assertTrue(key, runCatching { SettingsFile.read(json.toString()) }.isFailure)
            settings.remove(key)
        }
    }
}
