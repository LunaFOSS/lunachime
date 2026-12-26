package com.lunachime.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.unit.dp
import com.lunachime.core.Alarm
import com.lunachime.core.AppState
import com.lunachime.core.Schedule
import com.lunachime.core.ScheduleType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w800dp-h360dp-land")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LandscapeEditorTest : AlarmUiTest() {
    @Test fun bothPanesStayUsableWhenEditingAnAlarmAndResizingWithAnOpenCronField() {
        val initial = Alarm(schedule = Schedule(type = ScheduleType.CRON, cronExpression = "0 7 * * *"))
        var saved: Alarm? = null
        var width by mutableStateOf(800.dp)
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            LunaChimeTheme {
                Box(Modifier.width(width)) {
                    WindowLayout { AlarmEditor(initial, AppState(), onSave = { saved = it }, onCancel = {}) }
                }
            }
        }
        val schedule = compose.onNodeWithText("Schedule")
        val name = compose.onNodeWithText("Name")
        assertTrue(schedule.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.right <=
            name.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.left)
        name.performTextReplacement("Weekday routine")
        compose.onNodeWithText("Message").performScrollTo().performTextReplacement("Breakfast")
        schedule.assertIsDisplayed().performClick()

        val minute = compose.onNodeWithContentDescription("Expression 1, Minute")
        minute.performScrollTo().performClick()
        val exact = compose.onNodeWithText("Exact value")
        assertTrue(minute.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.right <=
            exact.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.left)
        exact.performClick()
        val value = compose.onNode(hasSetTextAction() and hasText("Value"))
        value.performScrollTo().performTextReplacement("12,42")
        compose.runOnIdle { width = 360.dp }
        value.performScrollTo().assertTextContains("12,42")
        restoration.emulateSavedInstanceStateRestore()
        compose.runOnIdle { width = 800.dp }
        value.performScrollTo().assertTextContains("12,42")
        compose.onNodeWithText("Apply").assertIsDisplayed().performClick()
        compose.onNodeWithText("Save").assertIsDisplayed().performClick()

        compose.runOnIdle {
            val edited = requireNotNull(saved)
            assertEquals("Weekday routine", edited.label)
            assertEquals("Breakfast", edited.message)
            assertEquals("12,42 7 * * *", edited.schedule.cronExpression)
        }
    }
}
