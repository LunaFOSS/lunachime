package com.lunachime.app.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.lunachime.core.HistoryAction
import com.lunachime.core.HistoryEntry
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AlarmHistoryTest {
    @get:Rule val compose = createComposeRule()

    @Test fun historyGroupsDaysAndShowsLocalTimesAndClearOutcomes() {
        val zone = ZoneId.systemDefault()
        val today = LocalDate.of(2026, 11, 26)
        val yesterday = today.minusDays(1)
        val entries = listOf(
            HistoryEntry(alarmId = "other", label = "Evening", at = yesterday.atTime(20, 0).atZone(zone).toInstant(),
                action = HistoryAction.AUTO_DISMISSED, detail = "main"),
            HistoryEntry(alarmId = "main", label = "Morning", at = today.atTime(6, 30).atZone(zone).toInstant(),
                action = HistoryAction.RANG, detail = "pre · $today"),
            HistoryEntry(alarmId = "train", label = "Train", at = today.atTime(7, 0).atZone(zone).toInstant(),
                action = HistoryAction.MISSED, detail = "Morning was already ringing"),
        )
        var cleared = false
        compose.setContent {
            LunaChimeTheme {
                AlarmHistory(entries, mapOf("clock24" to "true"), today.atTime(8, 0).atZone(zone).toInstant(), {}, { cleared = true })
            }
        }

        val todayHeading = compose.onNodeWithText("Today · Thu, Nov 26").assertIsDisplayed()
        val missedTime = compose.onNodeWithText("07:00").assertIsDisplayed()
        val ringTime = compose.onNodeWithText("06:30").assertIsDisplayed()
        val yesterdayHeading = compose.onNodeWithText("Yesterday · Wed, Nov 25").assertIsDisplayed()
        assertTrue(todayHeading.fetchSemanticsNode().boundsInRoot.top < missedTime.fetchSemanticsNode().boundsInRoot.top)
        assertTrue(missedTime.fetchSemanticsNode().boundsInRoot.top < ringTime.fetchSemanticsNode().boundsInRoot.top)
        assertTrue(ringTime.fetchSemanticsNode().boundsInRoot.top < yesterdayHeading.fetchSemanticsNode().boundsInRoot.top)
        compose.onNodeWithText("Missed").assertIsDisplayed()
        compose.onNodeWithText("Morning was already ringing").assertIsDisplayed()
        compose.onNodeWithText("Rang").assertIsDisplayed()
        compose.onNodeWithText("Pre-alarm").assertIsDisplayed()
        compose.onNodeWithText("Dismissed automatically").assertIsDisplayed()
        compose.onNodeWithText("pre · $today").assertDoesNotExist()

        compose.onNodeWithText("Clear history").performClick()
        compose.runOnIdle { assertTrue(cleared) }
    }
}
