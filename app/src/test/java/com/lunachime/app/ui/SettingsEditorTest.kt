package com.lunachime.app.ui

import android.content.Context
import android.media.AudioManager
import android.net.Uri
import android.os.Looper
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.test.core.app.ApplicationProvider
import com.lunachime.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.util.DataSource
import java.time.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsEditorTest : AlarmUiTest() {
    @Test fun editingAnInheritedValueShowsAnOverrideAndRevertingFollowsTheProfileAgain() {
        var values by mutableStateOf(mapOf("loop" to "false"))
        var profile by mutableStateOf(mapOf("volume" to "35", "loop" to "true"))
        val navigation = SettingsEditorNavigation()
        compose.setContent {
            LunaChimeTheme {
                SettingsEditor(values, { values = it }, navigation, inherited = profile, inheritedName = "Gentle")
            }
        }
        compose.onNodeWithText("Sound").performScrollTo().performClick()
        val revertVolume = compose.onNodeWithContentDescription("Use profile value for Alarm volume")
        compose.onNodeWithText("From Gentle").performScrollTo().assertIsDisplayed()
        revertVolume.assertDoesNotExist()
        compose.onNodeWithContentDescription("Edit alarm volume").performScrollTo().performClick()
        compose.onNode(hasSetTextAction() and hasText("35")).performScrollTo().performTextReplacement("85")
        compose.onAllNodesWithText("Alarm override").assertCountEquals(2)
        compose.onNodeWithText("Gentle · 35%").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertEquals("85", values["volume"]) }

        revertVolume.performScrollTo().performClick()
        compose.runOnIdle {
            assertFalse(values.containsKey("volume"))
            assertEquals("false", values["loop"])
            assertEquals(35, Settings.resolve(profile, values).int("volume"))
            profile = profile + ("volume" to "45")
        }
        compose.onNodeWithText("From Gentle").assertExists()
        revertVolume.assertDoesNotExist()
        compose.onNode(hasSetTextAction() and hasText("45")).assertExists()
    }

    @Test fun volumeControlsFollowTheEffectiveSystemVolumeForEachAlarmStage() {
        var values by mutableStateOf(mapOf("volume" to "73", "pre.volume" to "24"))
        val profile = mapOf(
            "useSystemVolume" to "true",
            "soundUri" to "silent",
            "pre.enabled" to "true",
            "pre.useSystemVolume" to "false",
            "pre.soundUri" to "silent",
        )
        val navigation = SettingsEditorNavigation()
        compose.setContent {
            LunaChimeTheme {
                SettingsEditor(values, { values = it }, navigation, inherited = profile, inheritedName = "Gentle")
            }
        }

        compose.onNodeWithText("Sound").performScrollTo().performClick()
        val slider = compose.onNodeWithContentDescription("Alarm volume slider")
        val manual = compose.onNodeWithContentDescription("Edit alarm volume")
        val exactVolume = compose.onNode(hasSetTextAction() and hasText("Volume"))
        slider.assertIsNotEnabled()
        manual.assertDoesNotExist()
        exactVolume.assertDoesNotExist()

        compose.onNodeWithContentDescription("Set Use system alarm volume off").performScrollTo().performClick()
        slider.assertIsEnabled()
        manual.performScrollTo().performClick()
        compose.onNode(hasSetTextAction() and hasText("73")).assertExists()
        compose.onNodeWithContentDescription("Use profile for Use system alarm volume").performScrollTo().performClick()
        slider.assertIsNotEnabled()
        exactVolume.assertDoesNotExist()

        compose.runOnIdle { navigation.back() }
        compose.onNodeWithText("Pre-alarm").performScrollTo().performClick()
        compose.onNodeWithText("Sound").performScrollTo().performClick()
        slider.performScrollTo().assertIsEnabled().performSemanticsAction(SemanticsActions.SetProgress) { it(50f) }
        compose.runOnIdle {
            assertEquals(mapOf("volume" to "73", "pre.volume" to "50"), values)
        }
    }

    @Test fun standaloneDiscreteSettingsReturnToLiveDefaultsAndTypedSettingsKeepAReset() {
        var values by mutableStateOf(mapOf("presentation" to "FULL_SCREEN", "loop" to "false", "fadeInSeconds" to "45"))
        var defaults by mutableStateOf(mapOf("presentation" to "BANNER", "loop" to "true", "fadeInSeconds" to "25"))
        val navigation = SettingsEditorNavigation()
        compose.setContent {
            LunaChimeTheme { SettingsEditor(values, { values = it }, navigation, defaultSettings = defaults) }
        }

        compose.onNodeWithText("Alarm screen").performScrollTo().performClick()
        val fullScreen = compose.onNodeWithContentDescription("Set Presentation to Full screen")
        val topBar = compose.onNodeWithContentDescription("Set Presentation to Top bar")
        val defaultChoice = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Default choice")
        fullScreen.assertIsSelected()
        compose.onNodeWithContentDescription("Reset Presentation to alarm defaults").assertDoesNotExist()
        topBar.assert(defaultChoice).assertIsNotSelected().performClick().assertIsSelected()
        compose.runOnIdle {
            assertFalse("presentation" in values)
            defaults = defaults + ("presentation" to "FULL_SCREEN")
        }
        fullScreen.assert(defaultChoice).assertIsSelected()

        compose.runOnIdle { navigation.back() }
        compose.onNodeWithText("Sound").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Loop alarm sound").performScrollTo().assertIsOff().performClick().assertIsOn()
        compose.runOnIdle { assertFalse("loop" in values) }

        compose.onNode(hasSetTextAction() and hasText("45")).performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Reset Fade-in duration to alarm defaults").performScrollTo().performClick()
        compose.onNode(hasSetTextAction() and hasText("25")).assertExists()
        compose.runOnIdle { assertTrue(values.isEmpty()) }
    }

    @Test fun draggingVolumePreviewsTheSelectedSoundAndPlayUsesTheEnteredVolume() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val audio = context.getSystemService(AudioManager::class.java)
        val stream = AudioManager.STREAM_ALARM
        shadowOf(audio).setStreamMaxVolume(100)
        audio.setStreamVolume(stream, 10, 0)
        val source = Uri.parse("file:///storage/emulated/0/Alarms/Morning.ogg")
        ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(context, source), ShadowMediaPlayer.MediaInfo(30_000, -1))
        var player: ShadowMediaPlayer? = null
        ShadowMediaPlayer.setCreateListener { _, shadow -> player = shadow }
        fun assertPlayback(volume: Int) {
            val current = requireNotNull(player) { "The preview did not open a player" }
            assertEquals(source, current.sourceUri)
            assertEquals(ShadowMediaPlayer.State.PREPARING, current.state)
            current.invokePreparedListener()
            assertTrue("The prepared preview did not start", current.isReallyPlaying)
            assertEquals(volume, audio.getStreamVolume(stream))
        }
        var values by mutableStateOf(mapOf("soundUri" to source.toString(), "volume" to "40"))
        val navigation = SettingsEditorNavigation()
        compose.setContent {
            LunaChimeTheme {
                Surface { SettingsEditor(values, { values = it }, navigation) }
            }
        }
        compose.onNodeWithText("Sound").performScrollTo().performClick()
        val slider = compose.onNodeWithContentDescription("Alarm volume slider").performScrollTo()
        slider.performTouchInput {
            down(Offset(width * 0.4f, center.y))
            moveTo(Offset(width * 0.6f, center.y))
            moveTo(Offset(width * 0.8f, center.y))
        }
        compose.runOnIdle {
            val volume = values.getValue("volume").toInt()
            assertTrue("Dragging did not move the volume above 40%", volume > 40)
            assertPlayback(volume)
        }
        slider.performTouchInput { moveTo(Offset(width * 0.2f, center.y)) }
        compose.runOnIdle {
            assertTrue(values.getValue("volume").toInt() < 40)
            assertEquals(values.getValue("volume").toInt(), audio.getStreamVolume(stream))
        }
        slider.performTouchInput { up() }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        compose.runOnIdle { assertEquals(10, audio.getStreamVolume(stream)) }

        compose.onNode(hasClickAction() and hasText("${values.getValue("volume")}%")).performScrollTo().performClick()
        val volumeField = compose.onNode(hasSetTextAction() and hasText("Volume"))
        volumeField.assertIsFocused().performTextReplacement("63")
        volumeField.performImeAction()
        compose.onNode(hasClickAction() and hasText("63%")).assertExists()
        compose.onNodeWithText("Play preview").performScrollTo().performClick()
        compose.runOnIdle { assertPlayback(63) }
        compose.onNodeWithText("Stop preview").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(10, audio.getStreamVolume(stream)) }
    }
}
