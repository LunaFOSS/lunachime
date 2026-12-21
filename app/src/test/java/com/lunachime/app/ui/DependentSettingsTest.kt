package com.lunachime.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.lunachime.core.AlarmStage
import com.lunachime.core.SettingCategory
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DependentSettingsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun inheritedSnoozeSwitchDisablesChildrenAndPreservesOverrides() {
        val initial = mapOf("snoozeMinutes" to "9", "snoozeDecreaseMinutes" to "2", "snoozeChallenge" to "true")
        var values by mutableStateOf(initial)
        compose.setContent {
            LunaChimeTheme {
                SettingsEditor(
                    values,
                    inherited = mapOf("snoozeEnabled" to "false", "challengeType" to "TYPE"),
                    onChange = { values = it },
                    navigation = SettingsEditorNavigation(SettingCategory.SNOOZE),
                )
            }
        }
        val dependentSettings = listOf(
            "Snooze duration", "Maximum snoozes", "Shorten each snooze by", "Minimum snooze duration",
            "Raise volume each snooze", "Use profile for Challenge before snoozing",
            "Set Challenge before snoozing off", "Set Challenge before snoozing on", "Use profile value for Snooze duration",
        )
        dependentSettings.forEach { compose.onNodeWithContentDescription(it).assertIsNotEnabled() }

        compose.onNodeWithContentDescription("Set Allow snooze on").performScrollTo().performClick()
        dependentSettings.forEach { compose.onNodeWithContentDescription(it).assertIsEnabled() }

        compose.onNodeWithContentDescription("Use profile for Allow snooze").performScrollTo().performClick()
        dependentSettings.forEach { compose.onNodeWithContentDescription(it).assertIsNotEnabled() }
        compose.runOnIdle { assertEquals(initial, values) }
    }

    @Test fun preAlarmSettingsAndOffsetFollowTheStageSwitch() {
        var values by mutableStateOf(mapOf("pre.offsetMinutes" to "12"))
        compose.setContent {
            LunaChimeTheme {
                SettingsEditor(
                    values,
                    onChange = { values = it },
                    navigation = SettingsEditorNavigation(stage = AlarmStage.PRE),
                )
            }
        }
        val offset = compose.onNodeWithContentDescription("Pre-alarm lead time")
        val reset = compose.onNodeWithContentDescription("Reset Pre-alarm lead time to app default")
        val sound = compose.onNodeWithText("Sound")
        offset.assertIsNotEnabled()
        reset.assertIsNotEnabled()
        sound.assertIsNotEnabled()

        compose.onNodeWithContentDescription("Enable pre-alarm").performClick()
        offset.assertIsEnabled()
        reset.assertIsEnabled()
        sound.assertIsEnabled()
        compose.runOnIdle { assertEquals("12", values["pre.offsetMinutes"]) }
    }
}
