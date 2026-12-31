package com.lunachime.app.ui

import android.app.TimePickerDialog
import android.content.DialogInterface
import androidx.compose.ui.test.*
import com.lunachime.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.time.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RingChangesTest : AlarmUiTest() {
    // Keep the sequence ahead of the wall clock and away from the date boundary.
    private fun morningZone(): ZoneOffset = ZoneOffset.ofHours(8 - Instant.now().atOffset(ZoneOffset.UTC).hour)

    @Test fun addAndRemoveAnExtraRingFromAnAlarmWithoutChangingTheWeeklySchedule() {
        val repository = emptyRepository()
        val tomorrow = LocalDate.now(ZoneOffset.UTC).plusDays(1)
        val weekly = Schedule(
            type = ScheduleType.WEEKLY, time = LocalTime.of(7, 0),
            days = setOf(tomorrow.plusDays(1).dayOfWeek), zoneId = "UTC",
        )
        val alarm = Alarm(label = "Morning alarm", schedule = weekly)
        repository.transaction { state, runtime -> state.copy(alarms = listOf(alarm)) to runtime }
        compose.setContent { LunaChimeApp(repository) }

        compose.onNodeWithContentDescription("Alarm actions").performClick()
        compose.onNodeWithText("Add extra ring").assertDoesNotExist()
        compose.onNodeWithText("Manage rings").performClick()
        compose.onNodeWithText("Delay next sequence").assertDoesNotExist()
        compose.onNodeWithText("Add extra ring").performScrollTo().performClick()
        compose.onNodeWithTag("extra-occurrence-time").performClick()
        compose.runOnIdle {
            val picker = ShadowDialog.getLatestDialog() as TimePickerDialog
            picker.updateTime(8, 0)
            picker.onClick(picker, DialogInterface.BUTTON_POSITIVE)
            picker.dismiss()
        }
        compose.onNodeWithText("Add ring").performClick()
        val expected = tomorrow.atTime(8, 0).toInstant(ZoneOffset.UTC)
        compose.waitUntil(timeoutMillis = 5_000) { repository.state.value.alarms.single().extraOccurrences == listOf(expected) }
        assertEquals(weekly, repository.state.value.alarms.single().schedule)

        compose.onNodeWithContentDescription("Alarm actions").performClick()
        compose.onNodeWithText("Manage rings").performClick()
        compose.onNodeWithText("Remove", useUnmergedTree = true).performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 5_000) { repository.state.value.alarms.single().extraOccurrences.isEmpty() }
        assertEquals(weekly, repository.state.value.alarms.single().schedule)

        val next = requireNotNull(Recurrence.nextOccurrence(alarm, Instant.now()))
        compose.onNodeWithContentDescription("Alarm actions").performClick()
        compose.onNode(hasText("Skip next") and hasAnyAncestor(isPopup())).assertIsEnabled().performClick()
        compose.waitUntil(timeoutMillis = 5_000) { repository.state.value.skips.isNotEmpty() }
        assertEquals(next.at, repository.state.value.skips.single().at)
    }

    @Test fun adjustmentWarnsAndConfirmsWhenMovingPastAnInterval() {
        val repository = emptyRepository()
        val zone = morningZone()
        val alarm = Alarm(label = "Morning sequence", schedule = Schedule(
            type = ScheduleType.INTERVAL, time = LocalTime.of(10, 0), endTime = LocalTime.of(12, 0),
            days = DayOfWeek.entries.toSet(), intervalMinutes = 30, zoneId = zone.id,
        ))
        repository.transaction { state, runtime ->
            state.copy(alarms = listOf(alarm), preferences = state.preferences + ("clock24" to "true")) to runtime
        }
        compose.setContent { LunaChimeApp(repository) }
        compose.onNodeWithContentDescription("Alarm actions").performClick()
        compose.onNodeWithText("Manage rings").performClick()
        compose.onNodeWithText("Move next ring").performClick()
        compose.onNodeWithTag("adjust-occurrence-time").performClick()
        compose.runOnIdle {
            val picker = ShadowDialog.getLatestDialog() as TimePickerDialog
            picker.updateTime(11, 0)
            picker.onClick(picker, DialogInterface.BUTTON_POSITIVE)
            picker.dismiss()
        }
        compose.onNodeWithText("This skips regular rings through the adjusted time.").assertIsDisplayed()
        compose.onNodeWithText("Adjust and skip").performClick()
        compose.waitUntil(timeoutMillis = 5_000) { repository.state.value.alarms.single().occurrenceAdjustments.isNotEmpty() }
        assertEquals(LocalTime.of(11, 0), repository.state.value.alarms.single().occurrenceAdjustments.single().targetAt.atOffset(zone).toLocalTime())
    }

    @Test fun quickMenuShiftsTheNextRingAndConfirmsCrossedOccurrences() {
        val repository = emptyRepository()
        val zone = morningZone()
        val alarm = Alarm(label = "Sequence", schedule = Schedule(
            type = ScheduleType.INTERVAL, time = LocalTime.of(10, 0), endTime = LocalTime.of(12, 0),
            days = DayOfWeek.entries.toSet(), intervalMinutes = 3, zoneId = zone.id,
        ))
        repository.transaction { state, runtime -> state.copy(alarms = listOf(alarm)) to runtime }
        compose.setContent { LunaChimeApp(repository) }

        compose.onNodeWithText("Next: ", substring = true).assertIsDisplayed()

        fun shift(label: String) {
            compose.onNodeWithContentDescription("Alarm actions").performClick()
            compose.onNodeWithText("Manage rings").performClick()
            compose.onNodeWithText(label).assertIsEnabled().performClick()
        }
        fun shiftedTo(time: LocalTime) = repository.state.value.alarms.single().occurrenceAdjustments
            .singleOrNull()?.targetAt?.atOffset(zone)?.toLocalTime() == time

        shift("−5 min")
        compose.waitUntil(timeoutMillis = 5_000) { shiftedTo(LocalTime.of(9, 55)) }
        shift("+5 min")
        compose.waitUntil(timeoutMillis = 5_000) { repository.state.value.alarms.single().occurrenceAdjustments.isEmpty() }

        shift("+5 min")
        compose.onNodeWithText("Regular rings through that time will be skipped.", substring = true).assertIsDisplayed()
        assertTrue(repository.state.value.alarms.single().occurrenceAdjustments.isEmpty())
        compose.onNodeWithText("Adjust and skip").performClick()
        compose.waitUntil(timeoutMillis = 5_000) { shiftedTo(LocalTime.of(10, 5)) }
        assertEquals(alarm.schedule, repository.state.value.alarms.single().schedule)
    }

    @Config(qualifiers = "en-rUS-w320dp-h891dp")
    @Test fun delayTomorrowOnlyAndUndoFromManageRings() {
        val repository = emptyRepository()
        val tomorrow = LocalDate.now(ZoneOffset.UTC).plusDays(1)
        val alarm = Alarm(label = "Morning alarm", schedule = Schedule(
            type = ScheduleType.CRON, cronExpression = "0,30 7 * * *\n10 8 * * *", startDate = tomorrow, zoneId = "UTC",
        ))
        repository.transaction { state, runtime ->
            state.copy(alarms = listOf(alarm), preferences = state.preferences + ("clock24" to "true")) to runtime
        }
        compose.setContent { LunaChimeApp(repository) }

        fun manage() {
            compose.onNodeWithContentDescription("Alarm actions").performClick()
            compose.onNodeWithText("Manage rings").performClick()
        }
        fun upcoming() = Recurrence.nextOccurrences(repository.state.value.alarms.single(), Instant.now(), 4)
            .map { it.at.atOffset(ZoneOffset.UTC).toLocalDateTime() }
        val original = upcoming()
        manage()
        compose.onNodeWithText("Delay next sequence").performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("3 remaining rings").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Minutes").performTextReplacement("60")
        compose.onNodeWithText("Delay").assertIsNotEnabled()
        compose.onNodeWithText("Minutes").performTextReplacement("15")
        compose.onNodeWithText("08:15 – 09:25", substring = true).assertIsDisplayed()
        compose.onNodeWithText("2 hr").performClick()
        compose.onNodeWithText("09:00 – 10:10", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Delay").assertIsEnabled().performClick()
        compose.waitUntil(5_000) { repository.state.value.alarms.single().sequenceDelays.isNotEmpty() }
        assertEquals(listOf(tomorrow.atTime(9, 0), tomorrow.atTime(9, 30), tomorrow.atTime(10, 10),
            tomorrow.plusDays(1).atTime(7, 0)), upcoming())

        manage()
        compose.onNodeWithText("Undo delay").performScrollTo().assertIsEnabled().performClick()
        compose.waitUntil(5_000) { repository.state.value.alarms.single().sequenceDelays.isEmpty() }
        assertEquals(original, upcoming())
    }

    @Test fun cronAlarmMenuCanSkipTheRestOfToday() {
        val repository = emptyRepository()
        val zone = morningZone()
        val alarm = Alarm(label = "Morning alarm", schedule = Schedule(
            type = ScheduleType.CRON, cronExpression = "0,30 9 * * *\n15 10 * * *", zoneId = zone.id,
        ))
        repository.transaction { state, runtime -> state.copy(alarms = listOf(alarm)) to runtime }
        compose.setContent { LunaChimeApp(repository) }

        compose.onNodeWithContentDescription("Alarm actions").performClick()
        compose.onNodeWithText("Manage rings").performClick()
        compose.onNodeWithText("Skip rest of today's sequence").performScrollTo().assertIsEnabled().performClick()
        compose.waitUntil(timeoutMillis = 5_000) {
            repository.state.value.skips.any { it.alarmId == alarm.id && it.kind == SkipKind.REMAINDER }
        }
        compose.onNodeWithContentDescription("Has skips").assertIsDisplayed()
    }
}
