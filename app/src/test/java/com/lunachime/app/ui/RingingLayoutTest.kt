package com.lunachime.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import com.lunachime.app.RingingScreen
import com.lunachime.app.runtime.AlarmSession
import com.lunachime.app.runtime.ChallengeState
import com.lunachime.app.runtime.SessionStatus
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w800dp-h360dp-land")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RingingLayoutTest : AlarmUiTest() {
    private val ring = AlarmSession(
        alarmId = "scheduled",
        label = "Morning",
        message = "A long message. ".repeat(100),
        occurrenceAt = System.currentTimeMillis(),
        sequenceDate = "2026-11-22",
        values = mapOf("showMessage" to "true", "snoozeMinutes" to "5"),
        status = SessionStatus.RINGING,
    )

    @Test fun longMessagesDoNotPushDismissAndSnoozeOffScreen() {
        val repo = emptyRepository()
        compose.setContent { LunaChimeTheme { RingingScreen(ring, repo) } }

        val label = compose.onNodeWithText(ring.label).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val dismiss = compose.onNodeWithText("Dismiss").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(label.right < dismiss.left)
        compose.onNodeWithText("Snooze · 5 min").assertIsDisplayed()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun keyboardLeavesThePromptFieldAndCheckButtonVisible() {
        val repo = emptyRepository()
        val session = ring.copy(challenge = ChallengeState("MATH", "5 + 7", "12"))
        val imeHeight = with(compose.density) { 210.dp.roundToPx() }
        val keyboard = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, imeHeight))
            .setVisible(WindowInsetsCompat.Type.ime(), true)
            .build()
        compose.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.WindowInsets(keyboard)) {
                Box(Modifier.fillMaxSize().testTag("ring-window")) {
                    LunaChimeTheme { RingingScreen(session, repo) }
                }
            }
        }

        val keyboardTop = compose.onNodeWithTag("ring-window").fetchSemanticsNode().boundsInRoot.bottom - imeHeight
        val prompt = compose.onNodeWithText("5 + 7").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val input = compose.onNode(hasSetTextAction()).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val check = compose.onNodeWithText("Check answer").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(prompt.right < input.left)
        assertTrue(maxOf(prompt.bottom, input.bottom, check.bottom) <= keyboardTop)
    }

    @Test fun answerSurvivesRecreationAndCanBeCheckedBesideTheFieldInLandscape() {
        val repo = emptyRepository()
        val session = ring.copy(
            values = mapOf("challengeType" to "TYPE"),
            challenge = ChallengeState("TYPE", "Ready", "Ready"),
        )
        repo.transaction { state, runtime -> state to runtime.copy(sessions = listOf(session)) }
        val restoration = StateRestorationTester(compose)
        var width by mutableStateOf(330.dp)
        restoration.setContent {
            Box(Modifier.width(width)) {
                LunaChimeTheme { RingingScreen(session, repo) }
            }
        }
        compose.onNode(hasSetTextAction()).performScrollTo().performTextReplacement("Rea")
        compose.runOnIdle { width = 800.dp }
        restoration.emulateSavedInstanceStateRestore()

        val field = compose.onNode(hasSetTextAction() and hasText("Rea")).assertIsDisplayed()
        val check = compose.onNodeWithText("Check answer").assertIsDisplayed()
        val inputBounds = field.fetchSemanticsNode().boundsInRoot
        val buttonBounds = check.fetchSemanticsNode().boundsInRoot
        assertTrue(inputBounds.right <= buttonBounds.left)
        assertTrue(buttonBounds.center.y in inputBounds.top..inputBounds.bottom)
        field.performTextReplacement("Ready")
        check.performClick()
        compose.waitUntil(timeoutMillis = 5_000) { repo.runtime.value.active == null }
    }
}
