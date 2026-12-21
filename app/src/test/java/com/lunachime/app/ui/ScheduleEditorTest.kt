package com.lunachime.app.ui

import android.app.AlarmManager
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.DialogInterface
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import com.lunachime.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAlarmManager
import org.robolectric.shadows.ShadowDialog
import java.time.*
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScheduleEditorTest : AlarmUiTest() {
    private fun pickScheduleDate(date: LocalDate) {
        compose.runOnIdle {
            val picker = ShadowDialog.getLatestDialog() as DatePickerDialog
            picker.updateDate(date.year, date.monthValue - 1, date.dayOfMonth)
            picker.onClick(picker, DialogInterface.BUTTON_POSITIVE)
            picker.dismiss()
        }
    }

    private fun selectScheduleDate(date: LocalDate) {
        pickScheduleDate(date)
        compose.onNodeWithText("Done").performClick()
    }

    @Test fun newAlarmStartsAsOnceAndRejectsAYesterdayDateWhenSaved() {
        val repository = emptyRepository()
        compose.setContent { LunaChimeApp(repository) }
        compose.onNode(hasClickAction() and hasText("New alarm")).performClick()
        compose.onNodeWithText("Schedule").performClick()
        compose.onNodeWithText("Once").assertIsSelected()

        val dateFormat = DateTimeFormatter.ofPattern("EEE, MMM d, yyyy", Locale.getDefault())
        val date = LocalDate.now()
        val dateButton = compose.onNode(hasClickAction() and (hasText(date.format(dateFormat)) or hasText(date.plusDays(1).format(dateFormat))))
        dateButton.performScrollTo().performClick()
        selectScheduleDate(date.minusDays(1))
        compose.onNodeWithText("Save").performClick()
        compose.onNodeWithText("Schedule has no future rings").assertIsDisplayed()
        compose.runOnIdle { assertTrue(repository.state.value.alarms.isEmpty()) }
    }

    @Test fun onceAutoDeleteToggleRestoresWithTheDraftAndSaves() {
        val initial = Alarm(schedule = Schedule(type = ScheduleType.ONCE, oneTimeDate = LocalDate.now().plusDays(1)))
        var saved: Alarm? = null
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            LunaChimeTheme { AlarmEditor(initial, AppState(), onSave = { saved = it }, onCancel = {}) }
        }
        compose.onNodeWithText("Schedule").performClick()
        val deleteAfterUse = compose.onNode(hasText("Delete after use") and hasClickAction())
        deleteAfterUse.performScrollTo().assertIsOff().performClick()
        restoration.emulateSavedInstanceStateRestore()
        deleteAfterUse.performScrollTo().assertIsOn()
        compose.onNodeWithText("Daily").performScrollTo().performClick()
        deleteAfterUse.assertDoesNotExist()
        compose.onNodeWithText("Once").performScrollTo().performClick()
        deleteAfterUse.performScrollTo().assertIsOn()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle { assertTrue(requireNotNull(saved).deleteAfterUse) }
    }

    @Test fun editingAnAlarmRejectsAPastDateAndAllowsAReschedule() {
        val repository = emptyRepository()
        val today = LocalDate.now()
        val scheduledDate = today.plusDays(2)
        val yesterday = today.minusDays(1)
        val rescheduledDate = scheduledDate.plusDays(1)
        val dateFormat = DateTimeFormatter.ofPattern("EEE, MMM d, yyyy", Locale.getDefault())
        val alarm = Alarm(label = "Appointment", enabled = false, schedule = Schedule(type = ScheduleType.ONCE, oneTimeDate = scheduledDate))
        repository.saveAlarm(alarm).getOrThrow()

        compose.setContent { LunaChimeApp(repository) }
        compose.onNode(hasClickAction() and hasText(alarm.label)).performClick()
        compose.onNodeWithText("Schedule").performClick()
        compose.onNodeWithText(scheduledDate.format(dateFormat)).performScrollTo().performClick()
        selectScheduleDate(yesterday)
        compose.onNodeWithText("Save").performClick()

        compose.onNodeWithText("Schedule has no future rings").assertIsDisplayed()
        compose.runOnIdle { assertEquals(alarm, repository.state.value.alarms.single()) }

        compose.onNodeWithText("Schedule").performClick()
        compose.onNodeWithText(yesterday.format(dateFormat)).performScrollTo().performClick()
        selectScheduleDate(rescheduledDate)
        compose.onNodeWithText("Save").performClick()

        compose.waitUntil(timeoutMillis = 5_000) { repository.state.value.alarms.single().schedule.oneTimeDate == rescheduledDate }
        compose.runOnIdle { assertEquals(alarm.copy(schedule = alarm.schedule.copy(oneTimeDate = rescheduledDate)), repository.state.value.alarms.single()) }
    }

    @Test fun intervalWindowSavesEditedBoundsCadenceAndWeekdays() {
        var saved: Alarm? = null
        val preferences = mapOf("clock24" to "true")
        compose.setContent {
            LunaChimeTheme(preferences) { AlarmEditor(Alarm(id = "interval", label = "Work mornings"), AppState(preferences = preferences), onSave = { saved = it }, onCancel = {}) }
        }
        compose.onNodeWithText("Schedule").performClick()
        compose.onNodeWithText("Interval window").performScrollTo().performClick()
        compose.onNodeWithText("07:00").performScrollTo().performClick()
        compose.runOnIdle {
            val picker = ShadowDialog.getLatestDialog() as TimePickerDialog
            picker.updateTime(7, 15)
            picker.onClick(picker, DialogInterface.BUTTON_POSITIVE)
            picker.dismiss()
        }
        compose.onNodeWithText("Tue").performScrollTo().performClick()
        compose.onNodeWithText("Thu").performScrollTo().performClick()
        compose.onAllNodesWithText("Repeat every")[0].performScrollTo().performTextReplacement("17")
        compose.onNodeWithText("08:00").performScrollTo().performClick()
        compose.runOnIdle {
            val picker = ShadowDialog.getLatestDialog() as TimePickerDialog
            picker.updateTime(8, 45)
            picker.onClick(picker, DialogInterface.BUTTON_POSITIVE)
            picker.dismiss()
        }
        compose.onNodeWithText("Done").performClick()
        compose.runOnIdle { assertNull(saved) }
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle {
            val schedule = requireNotNull(saved).schedule
            assertEquals(ScheduleType.INTERVAL, schedule.type)
            assertEquals(LocalTime.of(7, 15), schedule.time)
            assertEquals(LocalTime.of(8, 45), schedule.endTime)
            assertEquals(17, schedule.intervalMinutes)
            assertEquals(setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY), schedule.days)
        }
    }

    @Test fun alternatingWeekdaysSurviveRestorationAndRegisterTheFirstExactAlarm() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        val repository = emptyRepository()
        val activeWeek = LocalDate.now(ZoneOffset.UTC).with(TemporalAdjusters.next(DayOfWeek.MONDAY))
        val selectedAnchorDate = activeWeek.plusDays(4)
        val original = Alarm(label = "Alternating mornings", schedule = Schedule(
            type = ScheduleType.ONCE,
            time = LocalTime.of(7, 15),
            days = setOf(DayOfWeek.MONDAY),
            anchorDate = activeWeek.minusWeeks(1),
            oneTimeDate = activeWeek,
            zoneId = "UTC",
        ))
        repository.transaction { state, runtime -> state.copy(alarms = listOf(original)) to runtime }
        val restoration = StateRestorationTester(compose)
        restoration.setContent { LunaChimeApp(repository) }

        compose.onNode(hasClickAction() and hasText(original.label) and hasText("Default settings")).performClick()
        compose.onNodeWithText("Schedule").performClick()
        compose.onNodeWithText("Weekly").performScrollTo().performClick()
        compose.onNodeWithText("Mon").performScrollTo().performClick()
        compose.onNodeWithText("Tue").performScrollTo().performClick()
        compose.onNodeWithText("Sun").performScrollTo().performClick()

        val repeatMatcher = hasClickAction() and hasText("Repeat")
        val repeat = compose.onNode(repeatMatcher)
        val apply = compose.onNodeWithText("Apply")
        fun assertCollapsedRepeat(cadence: String) {
            compose.onAllNodes(repeatMatcher).assertCountEquals(1)
            repeat.performScrollTo().assertTextContains(cadence)
            compose.onNodeWithText("Custom").assertDoesNotExist()
            compose.onNodeWithContentDescription("First active week").assertDoesNotExist()
            compose.onNodeWithText("Next alarms").assertDoesNotExist()
            apply.assertDoesNotExist()
        }

        assertCollapsedRepeat("Every week")
        repeat.performClick()
        compose.onNodeWithText("Every 2 weeks").performClick()
        compose.onNodeWithText("Cancel").performClick()
        assertCollapsedRepeat("Every week")

        repeat.performClick()
        compose.onNodeWithText("Every 2 weeks").performClick()
        compose.onNodeWithContentDescription("First active week").performClick()
        pickScheduleDate(selectedAnchorDate)

        restoration.emulateSavedInstanceStateRestore()
        compose.runOnIdle { assertEquals(original, repository.state.value.alarms.single()) }
        compose.onNodeWithText("Every 2 weeks").assertIsSelected()
        val labelDate = DateTimeFormatter.ofPattern("EEE, MMM d", Locale.getDefault())
        compose.onNode(
            hasContentDescription("First active week") and hasText(activeWeek.format(labelDate), substring = true) and
                hasText(activeWeek.plusDays(6).format(labelDate), substring = true),
        ).assertIsDisplayed()
        apply.performClick()

        assertCollapsedRepeat("Every 2 weeks")
        repeat.assertTextContains(activeWeek.format(labelDate), substring = true)
        compose.onNodeWithText("Tue").assertIsSelected()
        compose.onNodeWithText("Sun").assertIsSelected()
        compose.onNodeWithText("Done").performClick()

        fun previewDate(date: LocalDate) = compose.onNodeWithText("${date.format(labelDate)} · ", substring = true)
        compose.onNodeWithText("Next alarms").performScrollTo().assertIsDisplayed()
        listOf(1L, 6L, 15L).forEach { previewDate(activeWeek.plusDays(it)).performScrollTo().assertIsDisplayed() }
        previewDate(activeWeek.plusDays(8)).assertDoesNotExist()
        compose.onNodeWithText("Save").performClick()

        val firstRing = activeWeek.plusDays(1).atTime(original.schedule.time).toInstant(ZoneOffset.UTC)
        val manager = repository.context.getSystemService(AlarmManager::class.java)
        compose.waitUntil(timeoutMillis = 5_000) {
            repository.runtime.value.scheduled.any { it.alarmId == original.id && it.triggerAt == firstRing.toEpochMilli() } &&
                manager.nextAlarmClock?.triggerTime == firstRing.toEpochMilli()
        }
        compose.runOnIdle {
            val saved = repository.state.value.alarms.single()
            assertEquals(original.schedule.copy(
                type = ScheduleType.WEEKLY,
                days = setOf(DayOfWeek.TUESDAY, DayOfWeek.SUNDAY),
                everyNWeeks = 2,
                anchorDate = selectedAnchorDate,
            ), saved.schedule)
            val rings = Recurrence.nextOccurrences(saved, activeWeek.atStartOfDay().toInstant(ZoneOffset.UTC), 4)
            assertEquals(listOf(1L, 6L, 15L, 20L).map(activeWeek::plusDays), rings.map { it.sequenceDate })
        }
    }

    @Config(qualifiers = "en-rUS-w320dp-h891dp")
    @Test fun weeklyRepeatAppliesOnlyValidCustomIntervals() {
        var saved: Alarm? = null
        compose.setContent {
            LunaChimeTheme { AlarmEditor(Alarm(id = "weekly", label = "Weekly alarm"), AppState(), onSave = { saved = it }, onCancel = {}) }
        }
        compose.onNodeWithText("Schedule").performClick()
        val repeat = compose.onNode(hasClickAction() and hasText("Repeat"))
        repeat.performScrollTo().performClick()
        compose.onNodeWithText("Custom").performClick()
        val count = compose.onNode(hasSetTextAction() and hasText("Repeat every"))
        val apply = compose.onNodeWithText("Apply")
        count.performTextReplacement("0")
        apply.assertIsNotEnabled()
        count.performTextReplacement((MAX_WEEK_INTERVAL + 1).toString())
        apply.assertIsNotEnabled()
        count.performTextReplacement("3")
        apply.assertIsEnabled().performClick()

        repeat.assertTextContains("Every 3 weeks")
        count.assertDoesNotExist()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle { assertEquals(3, requireNotNull(saved).schedule.everyNWeeks) }
    }

    @Test fun visualAndManualCronExpressionsSurviveRestorationAndScheduleTheEarliestExactAlarm() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        val repository = emptyRepository()
        val startDate = LocalDate.now(ZoneOffset.UTC).with(TemporalAdjusters.next(DayOfWeek.MONDAY))
        val original = Alarm(label = "Work mornings", schedule = Schedule(
            type = ScheduleType.DAILY,
            zoneId = "UTC",
            startDate = startDate,
            endDate = startDate.plusWeeks(2),
        ))
        repository.transaction { state, runtime -> state.copy(alarms = listOf(original)) to runtime }
        val restoration = StateRestorationTester(compose)
        restoration.setContent { LunaChimeApp(repository) }

        compose.onNode(hasText(original.label) and hasClickAction() and hasText("Daily · UTC")).performClick()
        compose.onNodeWithText("Schedule").performClick()
        compose.onNodeWithText("Cron").performScrollTo().performClick()

        fun cronField(row: Int, field: String) = compose.onNodeWithContentDescription("Expression $row, $field")
        fun fieldValue(value: String) = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, value)
        fun addExpression() = compose.onNode(hasClickAction() and (hasText("Add expression") or hasContentDescription("Add expression")))
        val defaults = mapOf("Minute" to "0", "Hour" to "7", "Day of month" to "Any", "Month" to "Any", "Weekday" to "Any")
        for ((field, value) in defaults) {
            cronField(1, field).assertHasClickAction().assert(fieldValue(value))
        }

        cronField(1, "Minute").performScrollTo().performClick()
        compose.onNodeWithText("Any").performScrollTo().performClick()
        compose.onNodeWithText("15").performScrollTo().performClick()
        cronField(1, "Minute").assert(fieldValue("15"))
        compose.onNodeWithContentDescription("Minute values").performScrollToNode(hasText("45"))
        compose.onNodeWithText("45").performClick()
        cronField(1, "Minute").assert(fieldValue("15,45"))

        cronField(1, "Hour").performScrollTo().performClick()
        compose.onNodeWithText("Any").performScrollTo().performClick()
        compose.onNodeWithText("08").performScrollTo().performClick()
        cronField(1, "Hour").assert(fieldValue("8"))
        cronField(1, "Minute").assert(fieldValue("15,45"))

        cronField(1, "Day of month").performScrollTo().performClick()
        compose.onNodeWithText("2").performScrollTo().performClick()
        cronField(1, "Day of month").assert(fieldValue("2"))
        compose.onNodeWithText("Cancel").performScrollTo().performClick()
        cronField(1, "Day of month").assert(fieldValue("Any"))
        cronField(1, "Hour").assert(fieldValue("8"))

        addExpression().performScrollTo().performClick()
        cronField(2, "Hour").performScrollTo().performClick()
        compose.onNodeWithText("Exact value").performScrollTo().performClick()
        val exactValue = compose.onNode(hasSetTextAction() and hasText("Value"))
        exactValue.performScrollTo().performTextReplacement("25")
        cronField(2, "Minute").performScrollTo().performClick()
        compose.onNodeWithText("Any").performScrollTo().performClick()
        compose.onNodeWithText("05").performScrollTo().performClick()
        cronField(2, "Hour").assert(fieldValue("25"))
        compose.onNodeWithText("Apply").performClick()
        compose.onNodeWithText("Schedule").assertIsDisplayed()
        compose.onAllNodesWithText("Invalid cron hour", substring = true).onFirst().assertExists()

        cronField(2, "Hour").performScrollTo().performClick()
        compose.onNodeWithText("Exact value").performScrollTo().performClick()
        exactValue.assertTextContains("25").performTextReplacement("6")
        compose.onNodeWithText("Close").performScrollTo().performClick()
        cronField(2, "Minute").assert(fieldValue("5"))

        addExpression().performScrollTo().performClick()
        cronField(3, "Minute").assert(fieldValue("0"))
        compose.onNodeWithContentDescription("Remove expression 3").performScrollTo().performClick()
        cronField(3, "Minute").assertDoesNotExist()

        restoration.emulateSavedInstanceStateRestore()
        cronField(1, "Minute").assert(fieldValue("15,45"))
        cronField(1, "Hour").assert(fieldValue("8"))
        cronField(2, "Hour").assert(fieldValue("6"))
        cronField(2, "Minute").assert(fieldValue("5"))
        compose.onNodeWithText("6:05", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Apply").performClick()
        compose.onNodeWithText("Edit alarm").assertIsDisplayed()
        compose.runOnIdle { assertEquals(original, repository.state.value.alarms.single()) }
        compose.onNodeWithText("Schedule").performScrollTo().performClick()

        compose.onNodeWithText("Manual").performScrollTo().performClick()
        val manualInput = compose.onNode(hasSetTextAction() and hasText("Cron expressions"))
        manualInput.assertTextContains("15,45 8 * * *\n5 6 * * *")
        val invalidExpressions = "15,45 8 * * MON-FRI\n10 25 * * MON-WED"
        manualInput.performScrollTo().performTextReplacement(invalidExpressions)
        val invalidSchedule = original.schedule.copy(type = ScheduleType.CRON, cronExpression = invalidExpressions)
        compose.onNodeWithText(Recurrence.validate(invalidSchedule).single()).assertExists()
        compose.onNodeWithText("Visual").assertIsNotEnabled()

        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Manual").assertIsSelected()
        manualInput.assertTextContains(invalidExpressions)
        val manualExpressions = "15,45 8 * * MON-FRI\n10 6 * * MON-WED"
        manualInput.performScrollTo().performTextReplacement(manualExpressions)
        compose.onNodeWithText("Visual").performScrollTo().performClick()

        cronField(1, "Minute").assert(fieldValue("15,45"))
        cronField(1, "Weekday").assert(fieldValue("MON-FRI"))
        cronField(2, "Hour").assert(fieldValue("6"))
        cronField(2, "Minute").assert(fieldValue("10"))
        cronField(2, "Weekday").assert(fieldValue("MON-WED"))
        compose.onNodeWithText("Next alarms").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("6:10", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Apply").performClick()
        compose.runOnIdle { assertEquals(original, repository.state.value.alarms.single()) }
        compose.onNodeWithText("Save").performClick()

        val expected = startDate.atTime(6, 10).toInstant(ZoneOffset.UTC).toEpochMilli()
        val manager = repository.context.getSystemService(AlarmManager::class.java)
        compose.waitUntil(timeoutMillis = 5_000) {
            repository.runtime.value.scheduled.any { it.alarmId == original.id && it.triggerAt == expected } &&
                manager.nextAlarmClock?.triggerTime == expected
        }
        compose.runOnIdle {
            assertEquals(original.schedule.copy(type = ScheduleType.CRON, cronExpression = manualExpressions),
                repository.state.value.alarms.single().schedule)
            assertEquals(expected, requireNotNull(manager.nextAlarmClock).triggerTime)
        }
    }
}
