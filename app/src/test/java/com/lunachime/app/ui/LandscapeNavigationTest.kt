package com.lunachime.app.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import com.lunachime.core.Alarm
import com.lunachime.core.CountdownTimer
import com.lunachime.core.Schedule
import com.lunachime.core.ScheduleType
import com.lunachime.core.StopwatchState
import java.time.LocalTime
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w800dp-h360dp-land")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LandscapeNavigationTest : AlarmUiTest() {
    private fun beside(left: SemanticsNodeInteraction, right: SemanticsNodeInteraction) {
        val first = left.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val second = right.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(first.right <= second.left)
    }

    @Test fun railAndGridLeaveRoomForBothAlarmCardsAndTheirRingActions() {
        val repository = emptyRepository()
        val alarms = listOf("Weekend", "Workout").mapIndexed { index, name ->
            Alarm(label = name, schedule = Schedule(type = ScheduleType.DAILY, time = LocalTime.of(8 + index, 30)))
        }
        repository.transaction { state, runtime -> state.copy(alarms = alarms) to runtime }
        compose.setContent { LunaChimeApp(repository) }
        val first = compose.onNodeWithText(alarms.first().label)
        val second = compose.onNodeWithText(alarms.last().label)
        beside(compose.onNodeWithTag("nav-settings"), first)
        beside(first, second)
        compose.onNodeWithContentDescription("New alarm").assertIsDisplayed().assertTouchHeightIsEqualTo(48.dp)
        compose.onAllNodesWithContentDescription("Alarm actions")[1].performClick()
        compose.onNodeWithText("Manage rings").performClick()
        beside(compose.onNodeWithText("Move next ring"), compose.onNodeWithText("Skip next ring"))
        compose.onNodeWithText("+5 min").performClick()
        compose.waitUntil(5_000) { repository.state.value.alarms.last().occurrenceAdjustments.isNotEmpty() }
        assertTrue(repository.state.value.alarms.first().occurrenceAdjustments.isEmpty())
    }

    @Test fun clockControlsStayAvailableBesideTimersAndLaps() {
        val repository = emptyRepository()
        val tea = CountdownTimer(label = "Tea", durationMillis = 120_000)
        val walk = CountdownTimer(label = "Walk", durationMillis = 900_000)
        val stopwatch = StopwatchState(elapsedMillis = 55_000, laps = listOf(10_000, 25_000))
        repository.transaction { state, runtime -> state to runtime.copy(timers = listOf(tea, walk), stopwatch = stopwatch) }
        compose.setContent { LunaChimeApp(repository) }
        compose.onNodeWithTag("nav-timers").performClick()
        beside(compose.onNodeWithTag("timer-${walk.id}"), compose.onNodeWithTag("timer-${tea.id}"))
        compose.onNodeWithContentDescription("New timer").assertIsDisplayed()
        compose.onNodeWithText("Stopwatch").performClick()
        beside(compose.onNodeWithText("Resume"), compose.onNodeWithText("Lap 2"))
        compose.onNodeWithText("Reset").performClick()
        compose.waitUntil(5_000) { repository.runtime.value.stopwatch.laps.isEmpty() }
        compose.onNodeWithText("Start").assertIsDisplayed()
    }

    @Config(qualifiers = "en-rUS-w640dp-h320dp-land")
    @Test fun shortWindowKeepsFiltersAndSortingAvailableAlongsideTheNextRing() {
        val repository = emptyRepository()
        val enabled = Alarm(label = "Morning", schedule = Schedule(type = ScheduleType.DAILY, time = LocalTime.of(8, 30)))
        val disabled = Alarm(label = "Dinner", enabled = false)
        repository.transaction { state, runtime -> state.copy(alarms = listOf(enabled, disabled)) to runtime }
        compose.setContent { LunaChimeApp(repository) }
        compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription("Filter alarms").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Sort").assertIsDisplayed()
        compose.onNodeWithContentDescription("Filter alarms").performClick()
        compose.onNodeWithText("Disabled").performClick()
        compose.onNodeWithText("Dinner").assertIsDisplayed()
        compose.onAllNodesWithContentDescription("Alarm actions").assertCountEquals(1)
    }

    @Config(qualifiers = "en-rUS-w640dp-h320dp-land")
    @Test fun shortWindowKeepsEmptyPageActionsAndNavigationVisible() {
        val repository = emptyRepository()
        compose.setContent { LunaChimeApp(repository) }
        compose.onNodeWithText("New alarm").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithTag("nav-profiles").performClick()
        compose.onNodeWithText("New profile").assertIsDisplayed()
        compose.onNodeWithText("Groups").performClick()
        compose.onNodeWithText("New group").assertIsDisplayed()
        compose.onNodeWithTag("nav-agenda").performClick()
        compose.onNodeWithText("Reminders").performClick()
        compose.onNodeWithText("New reminder").assertIsDisplayed()
        compose.onNodeWithText("History").performClick()
        compose.onNodeWithText("Manage alarms").assertIsDisplayed().performClick()
        compose.onNodeWithTag("nav-alarms").assertIsSelected()
    }
}
