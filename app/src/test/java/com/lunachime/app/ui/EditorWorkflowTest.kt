package com.lunachime.app.ui

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.test.core.app.ApplicationProvider
import com.lunachime.core.*
import com.lunachime.app.runtime.AlarmRuntime
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EditorWorkflowTest : AlarmUiTest() {
    @Test fun alarmDefaultsEditorWarnsEveryTimeAndUpdatesExistingInheritedAlarmsAndProfiles() {
        val repository = emptyRepository()
        val existing = Alarm(label = "Existing alarm", enabled = false)
        repository.saveAlarm(existing).getOrThrow()
        compose.setContent { LunaChimeApp(repository) }
        val defaultsEntry = hasClickAction() and hasText("Alarm defaults")
        fun openWarning() {
            compose.onNode(defaultsEntry).performScrollTo().performClick()
            compose.onNodeWithText("Edit alarm defaults?").assertIsDisplayed()
            compose.onNodeWithText("existing alarms and profiles", substring = true).assertIsDisplayed()
            compose.onNodeWithText("Create a profile", substring = true).assertIsDisplayed()
            compose.onNodeWithText("Sound").assertDoesNotExist()
        }

        compose.onNodeWithTag("nav-settings").performClick()
        openWarning()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Edit alarm defaults?").assertDoesNotExist()
        compose.runOnIdle { assertTrue(repository.state.value.alarmDefaults.isEmpty()) }

        openWarning()
        compose.onNodeWithText("Continue").performClick()
        compose.onNodeWithText("Sound").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Edit alarm volume").performScrollTo().performClick()
        val volumeField = compose.onNode(hasSetTextAction() and hasText("Volume"))
        volumeField.performTextReplacement("37")
        volumeField.performImeAction()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Save").performClick()
        compose.waitUntil(timeoutMillis = 5_000) { repository.state.value.alarmDefaults == mapOf("volume" to "37") }
        compose.waitUntil(timeoutMillis = 5_000) { compose.onAllNodes(defaultsEntry).fetchSemanticsNodes().isNotEmpty() }
        compose.runOnIdle {
            val state = repository.state.value
            val savedAlarm = state.alarms.single()
            assertEquals(existing, savedAlarm)
            assertEquals(37, state.resolve(savedAlarm).int("volume"))
        }

        openWarning()
        compose.onNodeWithText("New profile").performClick()
        compose.onNodeWithText("Profile name").assertIsDisplayed()
        compose.onNodeWithText("Sound").performScrollTo().performClick()
        compose.onNode(hasClickAction() and hasText("37%")).performScrollTo().assertIsDisplayed()
    }

    @Test fun previewingANewProfileLeavesNoSavedAlarmOrHistory() {
        val repository = emptyRepository()
        compose.setContent { LunaChimeApp(repository) }
        compose.onNodeWithTag("nav-profiles").performClick()
        compose.onNodeWithText("No profiles").assertIsDisplayed()
        compose.onNodeWithText("Groups").performClick()
        compose.onNodeWithText("No groups").assertIsDisplayed()
        compose.onNode(hasClickAction() and (hasText("New group") or hasContentDescription("New group"))).assertIsDisplayed()
        compose.onNode(hasText("Profiles") and hasClickAction() and !hasTestTag("nav-profiles")).performClick()
        compose.onNode(hasClickAction() and (hasText("New profile") or hasContentDescription("New profile"))).performClick()
        compose.onNodeWithText("Profile name").assertIsDisplayed()
        compose.onNodeWithText("Test alarm").assertIsDisplayed()
        compose.onNodeWithText("Profile name").performTextReplacement("Test profile")
        compose.onNodeWithText("Test alarm").performClick()
        compose.waitUntil(timeoutMillis = 5_000) { repository.runtime.value.active?.preview == true }
        compose.runOnIdle {
            val preview = requireNotNull(repository.runtime.value.active)
            assertEquals("Test profile", preview.label)
            assertTrue(repository.state.value.alarms.isEmpty())
            assertTrue(repository.state.value.profiles.isEmpty())
            AlarmRuntime.performAction(ApplicationProvider.getApplicationContext(), "PREVIEW_STOP", preview.id)
            assertTrue(repository.runtime.value.sessions.isEmpty())
            assertTrue(repository.state.value.history.isEmpty())
        }
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("No profiles").assertIsDisplayed()
        compose.runOnIdle { assertTrue(repository.state.value.profiles.isEmpty()) }
    }

    @Test fun testingProfileUsesRestoredUnsavedSettingsWithoutSaving() {
        val original = AlarmProfile(id = "profile-test", name = "Workdays", settings = mapOf("volume" to "47", "loop" to "false"))
        var tested: AlarmProfile? = null
        var saved: AlarmProfile? = null
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            LunaChimeTheme {
                ProfileEditor(original, onSave = { saved = it }, onCancel = {}, state = AppState(profiles = listOf(original)), onTest = { tested = it })
            }
        }
        compose.onNodeWithText("Profile name").performTextReplacement("Weekend")
        compose.onNodeWithText("Sound").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Reset Loop alarm sound to app default").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Edit alarm volume").performScrollTo().performClick()
        compose.onNode(hasSetTextAction() and hasText("47")).performScrollTo().performTextReplacement("73")
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Test alarm").performClick()
        compose.runOnIdle {
            assertNull(saved)
            assertEquals("Weekend", requireNotNull(tested).name)
            assertEquals("73", requireNotNull(tested).settings["volume"])
            assertEquals("false", requireNotNull(tested).settings["loop"])
            assertEquals("47", original.settings["volume"])
        }
    }

    @Test fun testingProfileRejectsInvalidSettings() {
        val invalid = AlarmProfile(id = "invalid-profile", name = "Invalid", settings = mapOf("volume" to "101"))
        var tested = false
        var saved = false
        compose.setContent {
            LunaChimeTheme { ProfileEditor(invalid, state = AppState(), onSave = { saved = true }, onCancel = {}, onTest = { tested = true }) }
        }
        compose.onNodeWithText("Test alarm").performClick()
        compose.onNodeWithText(Settings.validate(invalid.settings).first()).assertIsDisplayed()
        compose.runOnIdle { assertFalse(tested); assertFalse(saved) }
    }

    @Config(qualifiers = "en-rUS-w320dp-h891dp")
    @Test fun groupDraftAndSelectedSectionSurviveActivityStateRestoration() {
        val repository = emptyRepository()
        val profile = AlarmProfile(id = "group-profile", name = "Shared settings")
        repository.transaction { state, runtime -> state.copy(profiles = listOf(profile)) to runtime }
        val restoration = StateRestorationTester(compose)
        restoration.setContent { LunaChimeApp(repository) }
        compose.onNodeWithTag("nav-profiles").performClick()
        compose.onNodeWithText("Groups").performClick()
        compose.onNode(hasClickAction() and (hasText("New group") or hasContentDescription("New group"))).performClick()
        compose.onNodeWithText("Name").performTextReplacement("Work alarms")
        compose.onNodeWithText("No shared profile").performClick()
        compose.onNodeWithText("Shared settings").performClick()

        restoration.emulateSavedInstanceStateRestore()
        compose.onNode(hasSetTextAction() and hasText("Work alarms")).assertIsDisplayed()
        compose.onNodeWithText("Shared settings").assertIsDisplayed()
        compose.onNodeWithText("Save").performClick()
        compose.waitUntil(timeoutMillis = 5_000) { repository.state.value.groups.any { it.name == "Work alarms" } }
        compose.runOnIdle { assertEquals(profile.id, repository.state.value.groups.single().profileId) }
        compose.onNodeWithText("Name").assertDoesNotExist()
        compose.onNodeWithText("Groups").assertIsSelected()
        compose.onNode(hasClickAction() and (hasText("New group") or hasContentDescription("New group"))).assertIsDisplayed()
        compose.onNodeWithText("Work alarms").assertIsDisplayed()
    }

    @Test fun alarmCardShowsTheGroupProfileAndAnIndividualOverride() {
        val repository = emptyRepository()
        val profile = AlarmProfile(name = "Fade-in", settings = mapOf("fadeInSeconds" to "30"))
        val group = AlarmGroup(name = "Morning", profileId = profile.id)
        val alarm = Alarm(label = "Wake up", groupId = group.id, enabled = false, overrides = mapOf("challengeType" to "MATH"))
        repository.transaction { state, runtime ->
            state.copy(alarms = listOf(alarm), profiles = listOf(profile), groups = listOf(group)) to runtime
        }

        compose.setContent { LunaChimeApp(repository) }
        compose.onNodeWithText("Group profile · Fade-in").assertIsDisplayed()
        compose.onNodeWithText("1 difference").assertIsDisplayed()
    }

    @Test fun testingAlarmUsesUnsavedDraftWithoutCreatingAnAlarm() {
        val repository = emptyRepository()
        compose.setContent { LunaChimeApp(repository) }
        compose.onNode(hasClickAction() and hasText("New alarm")).performClick()
        compose.onNodeWithText("Name").performScrollTo().performTextReplacement("Draft preview")
        compose.onNodeWithText("Message").performScrollTo().performTextReplacement("Draft message")
        compose.onNodeWithText("Alarm settings").performScrollTo().performClick()
        compose.onNodeWithText("Sound").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Edit alarm volume").performScrollTo().performClick()
        val defaultVolume = Settings.default("volume")
        compose.onNode(hasSetTextAction() and hasText(defaultVolume)).performScrollTo().performTextReplacement("73")
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Done").performClick()

        compose.onNodeWithText("Test alarm").performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 5_000) { repository.runtime.value.active?.preview == true }
        compose.runOnIdle {
            val preview = requireNotNull(repository.runtime.value.active)
            assertEquals("Draft preview", preview.label)
            assertEquals("Draft message", preview.message)
            assertEquals("73", preview.values["volume"])
            assertTrue(repository.state.value.alarms.isEmpty())
            val context = ApplicationProvider.getApplicationContext<Context>()
            AlarmRuntime.performAction(context, "PREVIEW_STOP", "other-session")
            assertEquals(preview.id, repository.runtime.value.active?.id)
            AlarmRuntime.performAction(context, "PREVIEW_STOP", preview.id)
            assertTrue(repository.runtime.value.sessions.isEmpty())
            assertTrue(repository.state.value.history.isEmpty())
        }
        compose.onNode(hasSetTextAction() and hasText("Draft preview")).assertExists()
    }

    @Test fun explicitBooleanOffSurvivesProfileChangesUntilInheritanceIsRestored() {
        val repository = emptyRepository()
        val profile = AlarmProfile(id = "shared", name = "Gentle", settings = mapOf("loop" to "false"))
        val group = AlarmGroup(id = "weekday", name = "Weekdays", profileId = profile.id)
        val alarm = Alarm(id = "wake", label = "Wake up", enabled = false, groupId = group.id)
        repository.transaction { state, runtime ->
            state.copy(alarms = listOf(alarm), profiles = listOf(profile), groups = listOf(group)) to runtime
        }

        compose.setContent { LunaChimeApp(repository) }

        fun openSoundSettings() {
            compose.onNode(hasText(alarm.label) and hasClickAction()).performClick()
            compose.onNodeWithText("Alarm settings").performScrollTo().performClick()
            compose.onNodeWithText("Sound").performScrollTo().performClick()
        }

        fun saveAlarm() {
            repeat(2) { compose.onNodeWithText("Done").performClick() }
            compose.onNodeWithText("Save").performClick()
            compose.waitUntil(timeoutMillis = 5_000) { compose.onAllNodesWithTag("nav-alarms").fetchSemanticsNodes().isNotEmpty() }
        }

        fun effectiveLoop() = repository.state.value.let { it.resolve(it.alarms.single()).bool("loop") }

        val inherit = compose.onNodeWithContentDescription("Use profile for Loop alarm sound")
        val off = compose.onNodeWithContentDescription("Set Loop alarm sound off")
        val on = compose.onNodeWithContentDescription("Set Loop alarm sound on")

        openSoundSettings()
        inherit.performScrollTo().assertIsSelected()
        off.assertIsNotSelected().performClick().assertIsSelected()
        inherit.assertIsNotSelected()
        compose.onNodeWithText("Pinned · matches profile").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Alarm · Off").assertExists()
        compose.onNodeWithText("Gentle · Off").assertExists()
        saveAlarm()
        compose.runOnIdle {
            assertEquals("false", repository.state.value.alarms.single().overrides["loop"])
            repository.saveProfile(profile.copy(settings = mapOf("loop" to "true"))).getOrThrow()
            assertFalse(effectiveLoop())
        }

        openSoundSettings()
        off.performScrollTo().assertIsSelected()
        on.assertIsNotSelected()
        compose.onNodeWithText("Alarm override").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Alarm · Off").assertExists()
        compose.onNodeWithText("Gentle · On").assertExists()
        compose.onNodeWithText("Pinned · matches profile").assertDoesNotExist()
        inherit.performScrollTo().performClick().assertIsSelected()
        off.assertIsNotSelected()
        saveAlarm()
        compose.runOnIdle {
            assertFalse("loop" in repository.state.value.alarms.single().overrides)
            assertTrue(effectiveLoop())
            repository.saveProfile(profile).getOrThrow()
            assertFalse(effectiveLoop())
        }
    }

    @Test fun protectedAlarmCannotBeEditedOrSaved() {
        val soon = LocalDateTime.now(ZoneOffset.UTC).plusMinutes(15)
        val alarm = Alarm(
            id = "locked", label = "Protected morning",
            schedule = Schedule(type = ScheduleType.ONCE, time = soon.toLocalTime(), oneTimeDate = soon.toLocalDate(), zoneId = "UTC"),
            overrides = mapOf("protectionMinutes" to "30"),
        )
        var saved = false
        var cancelled = false
        compose.setContent {
            MaterialTheme { AlarmEditor(alarm, AppState(alarms = listOf(alarm)), onSave = { saved = true }, onCancel = { cancelled = true }) }
        }
        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        compose.onNodeWithContentDescription("Editing protected").assertExists()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.runOnIdle { assertFalse(saved); assertTrue(cancelled) }
    }

    @Test fun unsavedAlarmAndOverridesSurviveActivityStateRestoration() {
        var saved: Alarm? = null
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            MaterialTheme { AlarmEditor(Alarm(id = "draft", overrides = mapOf("volume" to "63")), AppState(), onSave = { saved = it }, onCancel = {}) }
        }
        compose.onNodeWithText("Name").performScrollTo().performTextReplacement("Remember this alarm")
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Alarm settings").performScrollTo().performClick()
        compose.onNodeWithText("1 override").assertDoesNotExist()
        compose.onNodeWithText("Sound").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Edit alarm volume").performScrollTo().performClick()
        compose.onNode(hasSetTextAction() and hasText("63")).assertExists()
        compose.onNodeWithText("Alarm override").assertDoesNotExist()
        compose.onNodeWithContentDescription("Use profile value for Alarm volume").assertDoesNotExist()
        compose.onNodeWithContentDescription("Reset Alarm volume to app default").assertExists()
        val loopSwitch = compose.onNodeWithContentDescription("Loop alarm sound")
        loopSwitch.performScrollTo().assertIsOn().performClick().assertIsOff()
        compose.onNodeWithContentDescription("Reset Loop alarm sound to app default").assertDoesNotExist()
        compose.onNodeWithContentDescription("Use profile for Loop alarm sound").assertDoesNotExist()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle {
            assertEquals("Remember this alarm", requireNotNull(saved).label)
            assertEquals("63", requireNotNull(saved).overrides["volume"])
            assertEquals("false", requireNotNull(saved).overrides["loop"])
        }
    }

    @Test fun editingMessagePreservesCountdownAdjustedByClockReconciliation() {
        val alarm = Alarm(id = "timer", schedule = Schedule(type = ScheduleType.COUNTDOWN, countdownAt = Instant.now().plusSeconds(600)))
        var state by mutableStateOf(AppState(alarms = listOf(alarm)))
        var saved: Alarm? = null
        compose.setContent {
            LunaChimeTheme { AlarmEditor(state.alarms.single(), state, onSave = { saved = it }, onCancel = {}) }
        }
        compose.onNodeWithText("Message").performScrollTo().performTextReplacement("Take a break")
        val corrected = alarm.schedule.countdownAt!!.plusSeconds(3600)
        compose.runOnIdle { state = state.copy(alarms = listOf(alarm.copy(schedule = alarm.schedule.copy(countdownAt = corrected)))) }
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle {
            assertEquals(corrected, requireNotNull(saved).schedule.countdownAt)
            assertEquals("Take a break", requireNotNull(saved).message)
        }
    }
}
