package com.lunachime.app.ui

import android.provider.Settings
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.lunachime.core.*
import com.lunachime.app.MainActivity
import com.lunachime.app.data.worldClockZones
import com.lunachime.app.runtime.MissedAlarmNotice
import com.lunachime.app.runtime.NotificationType
import com.lunachime.app.runtime.RingingService
import com.lunachime.app.runtime.recordMissed
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAlarmManager
import java.time.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AppNavigationTest : AlarmUiTest() {
    @Test fun notificationSettingsControlEachNoticeType() {
        val repository = emptyRepository()
        compose.setContent { LunaChimeApp(repository) }
        compose.onNodeWithTag("nav-settings").performClick()
        compose.onNodeWithText("Notifications").performClick()

        for (type in NotificationType.entries) {
            val row = compose.onNodeWithText(type.label)
            row.assertIsOn().performClick()
            compose.waitUntil(timeoutMillis = 5_000) { !type.enabled(repository.state.value.preferences) }
            row.assertIsOff()
        }

        compose.onNodeWithText("Ringing alarms").performClick()
        val application = ApplicationProvider.getApplicationContext<android.app.Application>()
        val intent = shadowOf(application).nextStartedActivity
        assertEquals(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS, intent?.action)
        assertEquals(RingingService.CHANNEL, intent?.getStringExtra(Settings.EXTRA_CHANNEL_ID))
    }

    @Config(qualifiers = "en-rUS-w320dp-h891dp")
    @Test fun clocksSectionsKeepTheRunningStopwatchAndSaveSelectedCities() {
        val repository = emptyRepository()
        val tokyo = ZoneId.of("Asia/Tokyo")
        compose.setContent { LunaChimeApp(repository) }

        fun selectClock(label: String) = compose.onNode(hasText(label) and hasClickAction()).performClick()
        fun clockDisplays(pattern: Regex) = compose.onAllNodes(SemanticsMatcher("Clock time with seconds") { node ->
            SemanticsProperties.Text in node.config && node.config[SemanticsProperties.Text].any { pattern.matches(it.text) }
        })
        compose.onNodeWithTag("nav-timers").performClick()
        selectClock("Stopwatch")
        compose.onNodeWithText("Start").performClick()
        compose.waitUntil(timeoutMillis = 5_000) { repository.runtime.value.stopwatch.isRunning }
        compose.onNodeWithText("Lap").performClick()
        compose.waitUntil(timeoutMillis = 5_000) { repository.runtime.value.stopwatch.laps.size == 1 }

        selectClock("World clock")
        compose.onNodeWithText("Local time").assertIsDisplayed()
        selectClock("Add city")
        compose.onNode(hasSetTextAction() and hasText("Search cities or time zones")).performTextReplacement("Asia/Tokyo")
        selectClock("Tokyo")
        compose.waitUntil(timeoutMillis = 5_000) { tokyo in worldClockZones(repository.state.value.preferences) }
        compose.onNodeWithText("Tokyo").assertIsDisplayed()
        clockDisplays(Regex("""\d{2}:\d{2}:\d{2}""")).assertCountEquals(2)

        repository.updatePreferences(mapOf("clock24" to "false")).getOrThrow()
        clockDisplays(Regex("""\d{1,2}:\d{2}:\d{2} .+""")).assertCountEquals(2)

        repository.updatePreferences(mapOf("clock24" to "true")).getOrThrow()
        clockDisplays(Regex("""\d{2}:\d{2}:\d{2}""")).assertCountEquals(2)

        selectClock("Stopwatch")
        compose.onNodeWithText("Pause").assertIsDisplayed().performClick()
        compose.onNodeWithText("Lap 1").assertIsDisplayed()
        compose.waitUntil(timeoutMillis = 5_000) { !repository.runtime.value.stopwatch.isRunning }
        compose.onNodeWithText("Resume").assertIsDisplayed()
        selectClock("World clock")
        compose.onNodeWithText("Tokyo").assertIsDisplayed()
    }

    @Test fun namedTimersCanRunPauseResumeAndResetIndependently() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        val repository = emptyRepository()
        compose.setContent { LunaChimeApp(repository) }

        fun waitForTimer(label: String, status: TimerStatus): CountdownTimer {
            compose.waitUntil(timeoutMillis = 5_000) {
                repository.runtime.value.timers.any { it.label == label && it.status == status }
            }
            return repository.runtime.value.timers.single { it.label == label }
        }

        fun tapTimerAction(timer: CountdownTimer, action: String) {
            compose.onNode(hasText(action) and hasAnyAncestor(hasTestTag("timer-${timer.id}")))
                .performScrollTo().performClick()
        }

        fun enterTimer(label: String, preset: String, action: String) {
            compose.onNode(hasSetTextAction() and hasText("Label (optional)")).performTextReplacement(label)
            compose.onNodeWithText(preset).performScrollTo().performClick().assertIsSelected()
            val button = compose.onNodeWithText(action)
            if (action == "Start") button.performScrollTo()
            button.performClick()
            compose.waitUntil(timeoutMillis = 5_000) { compose.onAllNodesWithTag("nav-timers").fetchSemanticsNodes().isNotEmpty() }
        }

        compose.onNodeWithTag("nav-timers").performClick()
        compose.onNodeWithText("No timers").assertIsDisplayed()
        compose.onNodeWithText("New timer").performClick()
        enterTimer("Tea", "1 min", "Start")
        val tea = waitForTimer("Tea", TimerStatus.RUNNING)
        assertEquals(60_000L, tea.durationMillis)
        tapTimerAction(tea, "Pause")
        val paused = waitForTimer("Tea", TimerStatus.PAUSED)
        assertNull(paused.deadline)

        compose.onNodeWithContentDescription("New timer").performClick()
        enterTimer("Break", "10 min", "Save")
        val breakTimer = waitForTimer("Break", TimerStatus.READY)
        assertEquals(600_000L, breakTimer.durationMillis)
        tapTimerAction(breakTimer, "Start")
        waitForTimer("Break", TimerStatus.RUNNING)
        tapTimerAction(tea, "Resume")
        val resumed = waitForTimer("Tea", TimerStatus.RUNNING)
        assertNotEquals(tea.runId, resumed.runId)

        compose.onNodeWithTag("nav-alarms").performClick()
        compose.onNodeWithText("No alarms").assertIsDisplayed()
        compose.onNodeWithTag("nav-timers").performClick()
        tapTimerAction(tea, "Reset")
        val reset = waitForTimer("Tea", TimerStatus.READY)
        assertEquals(60_000L, reset.remainingMillis)
        assertNull(reset.deadline)
        waitForTimer("Break", TimerStatus.RUNNING)
    }

    @Test fun pendingMissedNoticeOpensHistoryWithTheOverlapReason() {
        val repository = emptyRepository()
        val notice = MissedAlarmNotice("train:MAIN", "train", "Train", Instant.now().minusSeconds(60).toEpochMilli(), AlarmStage.MAIN, "Wake up")
        repository.transaction { state, runtime -> recordMissed(state, runtime, listOf(notice)) }

        compose.setContent { LunaChimeApp(repository) }
        compose.onNodeWithText("Missed alarm · Train").assertIsDisplayed()
        compose.onNodeWithText("History").performClick()

        compose.onNodeWithTag("nav-agenda").assertIsSelected()
        compose.onNodeWithText("Train").assertIsDisplayed()
        compose.onNodeWithText("Wake up was already ringing", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Missed alarm · Train").assertDoesNotExist()
    }

    @Test fun upcomingGroupsRingsByAlarmAndDayAndExpandsEachGroupIndependently() {
        val repository = emptyRepository()
        val zone = ZoneId.systemDefault()
        val firstDay = LocalDate.now(zone).plusDays(2)
        val secondDay = firstDay.plusDays(1)
        val repeating = Alarm(
            id = "work-reminders",
            label = "Work reminders",
            schedule = Schedule(
                type = ScheduleType.CRON,
                cronExpression = "* 7 * * *",
                startDate = firstDay,
                endDate = secondDay,
                zoneId = zone.id,
            ),
        )
        val oneOff = Alarm(
            id = "train",
            label = "Train",
            schedule = Schedule(type = ScheduleType.ONCE, oneTimeDate = firstDay, time = LocalTime.of(8, 30), zoneId = zone.id),
        )
        repository.transaction { state, runtime ->
            state.copy(alarms = listOf(repeating, oneOff), preferences = state.preferences + ("clock24" to "true")) to runtime
        }

        compose.setContent { LunaChimeApp(repository) }
        compose.onNodeWithTag("nav-agenda").performClick()

        val list = compose.onNodeWithTag("upcoming-list")
        val firstHeader = "upcoming-day:$firstDay"
        val secondHeader = "upcoming-day:$secondDay"
        val firstGroup = "upcoming-group:$firstDay:${repeating.id}"
        val secondGroup = "upcoming-group:$secondDay:${repeating.id}"
        val firstExtraRing = "upcoming-ring:$firstDay:${repeating.id}:${firstDay.atTime(7, 1).atZone(zone).toInstant().toEpochMilli()}"
        val lastRing = "upcoming-ring:$firstDay:${repeating.id}:${firstDay.atTime(7, 59).atZone(zone).toInstant().toEpochMilli()}"
        fun toggle(tag: String, action: String) = compose.onNode(
            hasContentDescription("$action ${repeating.label}") and hasAnyAncestor(hasTestTag(tag)),
        )

        compose.waitUntil(timeoutMillis = 5_000) { compose.onAllNodesWithTag(firstGroup).fetchSemanticsNodes().isNotEmpty() }
        val firstDateLabel = compose.onNodeWithTag(firstHeader).assertIsDisplayed().fetchSemanticsNode()
        val secondDateLabel = compose.onNodeWithTag(secondHeader).assertIsDisplayed().fetchSemanticsNode()
        assertTrue(firstDateLabel.boundsInRoot.top < secondDateLabel.boundsInRoot.top)
        compose.onAllNodesWithText(repeating.label).assertCountEquals(2)
        compose.onAllNodesWithText("60 rings").assertCountEquals(2)
        compose.onNodeWithTag("upcoming-group:$firstDay:${oneOff.id}").assertIsDisplayed()
        compose.onNodeWithContentDescription("Expand ${oneOff.label}").assertDoesNotExist()
        compose.onNodeWithTag(firstExtraRing).assertDoesNotExist()

        toggle(firstGroup, "Expand").performClick()
        compose.waitUntil(timeoutMillis = 5_000) { compose.onAllNodesWithTag(firstExtraRing).fetchSemanticsNodes().isNotEmpty() }
        toggle(firstGroup, "Collapse").assertIsDisplayed()
        compose.onNodeWithTag(firstExtraRing).assertIsDisplayed()

        list.performScrollToNode(hasTestTag(lastRing))
        compose.onNodeWithTag(lastRing).assertIsDisplayed()
        compose.onNode(hasText("07:59") and (hasTestTag(lastRing) or hasAnyAncestor(hasTestTag(lastRing)))).assertIsDisplayed()
        list.performScrollToNode(hasTestTag(secondGroup))
        toggle(secondGroup, "Expand").assertIsDisplayed()

        list.performScrollToNode(hasTestTag(firstGroup))
        toggle(firstGroup, "Collapse").performClick()
        compose.onNodeWithTag(firstExtraRing).assertDoesNotExist()
        toggle(firstGroup, "Expand").assertIsDisplayed()
        list.performScrollToNode(hasTestTag("upcoming-group:$firstDay:${oneOff.id}"))
        compose.onNode(hasText(oneOff.label) and hasClickAction()).performClick()
        compose.onNodeWithText("Edit alarm").assertIsDisplayed()
        compose.onNode(hasText(oneOff.label) and hasSetTextAction()).assertIsDisplayed()
    }

    @Test fun accessIsASettingsDestinationAndBackReturnsToSettings() {
        val repository = emptyRepository()
        compose.setContent { LunaChimeApp(repository) }
        compose.onNodeWithContentDescription("Alarm access").assertDoesNotExist()
        compose.onNodeWithTag("nav-settings").performClick()
        compose.onNodeWithText("Alarm access").assertIsDisplayed()
        compose.onNodeWithText("Exact alarms").assertDoesNotExist()
        compose.onNodeWithText("Appearance").assertIsDisplayed()
        val settingsTitleTop = compose.onNodeWithTag("screen-title").fetchSemanticsNode().boundsInRoot.top

        compose.onNodeWithText("Alarm access").performClick()
        compose.onNodeWithText("Exact alarms").assertIsDisplayed()
        compose.onNodeWithText("Notifications").assertIsDisplayed()
        compose.onNodeWithText("Display over other apps").assertIsDisplayed()
        compose.onNodeWithText("Appearance").assertDoesNotExist()
        assertEquals(settingsTitleTop, compose.onNodeWithTag("screen-title").fetchSemanticsNode().boundsInRoot.top, 1f)

        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Exact alarms").assertDoesNotExist()
        compose.onNodeWithText("Appearance").assertIsDisplayed()
        compose.onNodeWithTag("nav-settings").assertIsSelected()

        compose.onNodeWithTag("nav-profiles").performClick()
        assertEquals(settingsTitleTop, compose.onNodeWithTag("screen-title").fetchSemanticsNode().boundsInRoot.top, 1f)
    }

    @Test fun emptyAgendaAndTimersAlignAndLinkToAlarms() {
        val repository = emptyRepository()
        compose.setContent { LunaChimeApp(repository) }
        compose.onNodeWithTag("nav-agenda").performClick()
        compose.onNodeWithText("No upcoming alarms").assertIsDisplayed()
        compose.onNodeWithText("Skips").performClick()
        val skipsTitle = compose.onNodeWithText("No skips").assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
        compose.onNodeWithText("Reminders").performClick()
        val remindersTitle = compose.onNodeWithText("No reminders").assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
        assertEquals(skipsTitle, remindersTitle, 1f)
        compose.onNodeWithText("History").performClick()
        val historyTitle = compose.onNodeWithText("No history").assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
        assertEquals(skipsTitle, historyTitle, 1f)

        compose.onNodeWithTag("nav-timers").performClick()
        val timersTitle = compose.onNodeWithText("No timers").assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
        assertEquals(skipsTitle, timersTitle, 1f)
        compose.onNodeWithTag("nav-agenda").performClick()
        compose.onNodeWithText("Manage alarms").performClick()
        compose.onNodeWithTag("nav-alarms").assertIsSelected()
        compose.onNode(hasClickAction() and (hasText("New alarm") or hasContentDescription("New alarm"))).assertIsDisplayed()
    }

    @Test fun creationActionsRemainReachableAtMaximumScale() {
        val repository = emptyRepository()
        repository.updatePreferences(mapOf("uiScale" to "1.4")).getOrThrow()
        compose.setContent { LunaChimeApp(repository) }
        compose.onNodeWithTag("nav-profiles").performClick()
        compose.onNodeWithText("No profiles").assertIsDisplayed()
        compose.onNode(hasClickAction() and (hasText("New profile") or hasContentDescription("New profile"))).performScrollTo().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithTag("nav-alarms").performClick()
        compose.onNode(hasClickAction() and (hasText("New alarm") or hasContentDescription("New alarm"))).performScrollTo().assertIsDisplayed()
    }

    @Config(qualifiers = "en-rUS-w320dp-h891dp")
    @Test fun newReminderDefaultsToTheSameLocalTimeTomorrow() {
        val repository = emptyRepository()
        val zone = ZoneId.systemDefault()
        compose.setContent { LunaChimeApp(repository, launchAction = MainActivity.SHOW_REMINDERS) }

        val before = ZonedDateTime.now(zone)
        compose.onNodeWithText("New reminder").performClick()
        val after = ZonedDateTime.now(zone)
        compose.onNode(hasSetTextAction() and hasText("Title")).performTextInput("Call tomorrow")
        compose.onNodeWithText("Save").performClick()

        compose.waitUntil(timeoutMillis = 5_000) { repository.runtime.value.reminders.isNotEmpty() }
        val due = Instant.ofEpochMilli(repository.runtime.value.reminders.single().dueAt).atZone(zone)
        val firstMinute = before.plusDays(1).withSecond(0).withNano(0)
        val lastMinute = after.plusDays(1).withSecond(0).withNano(0)
        assertTrue(due.toLocalDateTime() in firstMinute.toLocalDateTime()..lastMinute.toLocalDateTime())
    }
}
