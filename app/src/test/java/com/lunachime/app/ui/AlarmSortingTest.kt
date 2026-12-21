package com.lunachime.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.lunachime.app.data.pinnedAlarmIds
import com.lunachime.app.data.withPinnedAlarmIds
import com.lunachime.app.runtime.RuntimeState
import com.lunachime.core.Alarm
import com.lunachime.core.AppState
import com.lunachime.core.Schedule
import com.lunachime.core.ScheduleType
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AlarmSortingTest {
    @get:Rule val compose = createComposeRule()

    @Test fun pinnedAlarmsKeepPinOrderWhenSortChangesAndRejoinTheListOnUnpin() {
        val first = Alarm(label = "Zulu", enabled = false)
        val second = Alarm(label = "Bravo", enabled = false)
        val unpinned = Alarm(label = "Alpha", enabled = false)
        var state by mutableStateOf(AppState(alarms = listOf(unpinned, second, first)))

        compose.setContent {
            LunaChimeTheme {
                AlarmsScreen(
                    state, RuntimeState(), Instant.parse("2026-12-02T12:00:00Z"),
                    onEdit = {}, onNew = {}, onUpcoming = {}, onToggle = { _, _ -> },
                    onAction = { alarm, action ->
                        val ids = state.pinnedAlarmIds()
                        state = when (action) {
                            AlarmAction.PIN -> state.withPinnedAlarmIds(ids + alarm.id)
                            AlarmAction.UNPIN -> state.withPinnedAlarmIds(ids - alarm.id)
                            else -> error("Unexpected action: $action")
                        }
                    },
                    onPreferences = { state = state.copy(preferences = state.preferences + it) },
                )
            }
        }

        fun chooseAlarmAction(index: Int, text: String) {
            compose.onAllNodesWithContentDescription("Alarm actions")[index].performClick()
            compose.onNodeWithText(text).performClick()
        }

        fun cardY(alarm: Alarm) = compose.onNodeWithText(alarm.label).assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top

        chooseAlarmAction(2, "Pin alarm")
        chooseAlarmAction(2, "Pin alarm")
        compose.runOnIdle { assertEquals(listOf(first.id, second.id), state.pinnedAlarmIds()) }

        compose.onNodeWithText("Sort").performClick()
        compose.onNodeWithText("Name (A–Z)").performClick()
        assertTrue(cardY(first) < cardY(second))
        assertTrue(cardY(second) < cardY(unpinned))

        chooseAlarmAction(0, "Unpin alarm")
        assertTrue(cardY(second) < cardY(unpinned))
        assertTrue(cardY(unpinned) < cardY(first))
    }

    @Test fun sortMenuReordersAlarmCardsAndSavesOnlyTheSortPreference() {
        val late = Alarm(
            label = "Morning", enabled = false,
            schedule = Schedule(type = ScheduleType.WEEKLY, time = LocalTime.of(9, 0), days = setOf(DayOfWeek.WEDNESDAY)),
        )
        val early = Alarm(
            label = "Walk", enabled = false,
            schedule = Schedule(type = ScheduleType.DAILY, time = LocalTime.of(7, 0)),
        )
        var state by mutableStateOf(AppState(alarms = listOf(late, early), preferences = mapOf("theme" to "DARK")))
        var updated = emptyMap<String, String>()

        compose.setContent {
            LunaChimeTheme(state.preferences) {
                AlarmsScreen(
                    state, RuntimeState(), Instant.parse("2026-12-02T12:00:00Z"),
                    onEdit = {}, onNew = {}, onUpcoming = {}, onToggle = { _, _ -> }, onAction = { _, _ -> },
                    onPreferences = { delta ->
                        updated = delta
                        state = state.copy(preferences = state.preferences + delta)
                    },
                )
            }
        }

        fun cardY(label: String) = compose.onNodeWithText(label).assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top

        assertTrue(cardY(late.label) < cardY(early.label))
        compose.onNodeWithText("Sort").performClick()
        compose.onNodeWithText("Time of day").performClick()
        assertTrue(cardY(early.label) < cardY(late.label))
        compose.runOnIdle {
            assertEquals(mapOf("alarmSort" to "TIME_OF_DAY"), updated)
            assertEquals("DARK", state.preferences["theme"])
        }
    }
}
