package com.lunachime.app.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.lunachime.app.MainActivity
import com.lunachime.app.data.SettingsFile
import com.lunachime.app.data.StateCodec
import com.lunachime.core.AppState
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsRotationTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val uri = Uri.parse("content://test/settings.json")

    private fun await(matcher: SemanticsMatcher) {
        compose.waitUntil(10_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun openFiles() {
        await(hasTestTag("nav-settings"))
        compose.onNodeWithTag("nav-settings").performClick()
        compose.onNodeWithText("Export and import").performScrollTo().performClick()
    }

    @Test fun exportKeepsOnlySelectedRowsAcrossReviewAndPickerRecreation() {
        openFiles()
        compose.onNodeWithText("Export settings").performClick()
        compose.onNodeWithText("None").performClick()
        compose.onNodeWithText("Appearance").performClick()
        compose.onNodeWithText("Theme").performClick()
        compose.activityRule.scenario.recreate()
        await(hasText("1 selected"))
        compose.onNodeWithText("Theme").assertIsOn()
        compose.onNodeWithText("Export").performClick()
        val picker = shadowOf(compose.activity).nextStartedActivityForResult
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, picker.intent.action)
        compose.activityRule.scenario.recreate()
        val output = ByteArrayOutputStream()
        compose.activityRule.scenario.onActivity { activity ->
            shadowOf(activity.applicationContext.contentResolver).registerOutputStreamSupplier(uri) { output }
            activity.activityResultRegistry.dispatchResult(picker.requestCode, Activity.RESULT_OK, Intent().setData(uri))
        }
        await(hasText("Settings exported"))
        assertEquals(setOf("theme"), SettingsFile.read(output.toString("UTF-8")).values.keys)
    }

    private fun returnDocument(file: String) {
        val picker = shadowOf(compose.activity).nextStartedActivityForResult
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, picker.intent.action)
        compose.activityRule.scenario.onActivity { activity ->
            shadowOf(activity.applicationContext.contentResolver).registerInputStreamSupplier(uri) { file.byteInputStream() }
            activity.activityResultRegistry.dispatchResult(picker.requestCode, Activity.RESULT_OK, Intent().setData(uri))
        }
    }

    @Test fun restoreStillRequiresConfirmationAfterRecreation() {
        openFiles()
        compose.onNodeWithText("Restore backup").performClick()
        returnDocument(StateCodec.encode(AppState()))
        await(hasText("Restore backup?"))
        compose.activityRule.scenario.recreate()
        await(hasText("Restore backup?"))
        compose.onNodeWithText("alarm history", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Restore backup?").assertDoesNotExist()
    }

    @Test fun importKeepsChangesFilterAndDeselectedRowsAcrossRecreation() {
        openFiles()
        compose.onNodeWithText("Import settings").performClick()
        val file = SettingsFile.capture(AppState(preferences = mapOf("theme" to "DARK", "accent" to "ROSE")))
            .encode(setOf("theme", "accent", "uiScale"))
        returnDocument(file)
        await(hasText("2 selected"))
        compose.onNodeWithText("Changes").performClick()
        compose.onNodeWithText("Appearance").performClick()
        compose.onNodeWithText("Theme").performClick()
        compose.activityRule.scenario.recreate()
        await(hasText("1 selected"))
        compose.onNodeWithText("Theme").assertIsOff()
        compose.onNodeWithText("Accent").assertIsOn()
        compose.onNodeWithText("Interface size").assertDoesNotExist()
    }
}
