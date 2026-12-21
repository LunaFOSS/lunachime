package com.lunachime.app.ui

import android.content.Context
import android.provider.Settings
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.lunachime.app.data.AppRepository
import com.lunachime.app.data.SettingsFile
import com.lunachime.core.AppState
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsConsistencyTest {
    @get:Rule val compose = createComposeRule()
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test fun settingSearchFindsAboutAndBothOfflineLicensePages() {
        val repository = AppRepository.get(context)
        compose.setContent { LunaChimeApp(repository) }
        compose.onNodeWithTag("nav-settings").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("build")
        compose.onNodeWithText("About").performClick()
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        compose.onNodeWithText("Luna Chime ${info.versionName.orEmpty()}").assertIsDisplayed()
        compose.onNodeWithText("Build ${info.longVersionCode}").assertIsDisplayed()
        compose.onNodeWithText("https://github.com/LunaFOSS/lunachime").assertIsDisplayed()
        compose.onNodeWithText("Open source licenses").performClick()
        compose.onNodeWithContentDescription("Find").performClick()
        compose.onNodeWithTag("findField").performTextInput("coroutines")
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Kotlin coroutines", substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("findField").performTextReplacement("GNU GENERAL PUBLIC LICENSE")
        compose.onNodeWithText("No matches").assertIsDisplayed()
        compose.onNodeWithText("App license").performClick()
        compose.waitUntil(5_000) {
            val license = hasText("GNU GENERAL PUBLIC LICENSE", substring = true) and !hasSetTextAction()
            compose.onAllNodes(license).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("Close find").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Open source licenses").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("github source")
        compose.onNodeWithText("About").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).performTextReplacement("third party")
        compose.onNodeWithText("Open source licenses").performClick()
        compose.onNodeWithText("Third-party notices").assertIsDisplayed()
    }

    @Test fun clockFollowsSystemUntilOverriddenAndCanReturnToSystem() {
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "24")
        var prefs by mutableStateOf(emptyMap<String, String>())
        compose.setContent { LunaChimeTheme(prefs) { Text(time(LocalTime.of(16, 5), prefs)) } }
        compose.onNodeWithText("16:05").assertIsDisplayed()
        compose.runOnIdle { prefs = mapOf("clock24" to "false") }
        compose.onNodeWithText("4:05 PM").assertIsDisplayed()
        compose.runOnIdle { prefs = mapOf("clock24" to "system") }
        compose.onNodeWithText("16:05").assertIsDisplayed()
    }

    @Test fun importReviewAllowsDeselectingIndividualChanges() {
        val current = AppState()
        val source = current.copy(preferences = mapOf("theme" to "DARK", "accent" to "ROSE"))
        val file = SettingsFile.read(SettingsFile.capture(source).encode(setOf("theme", "accent", "uiScale")))
        val review = SettingsReview(file, importing = true, current)
        var selected: Set<String>? = null
        compose.setContent {
            LunaChimeTheme { SettingsSelection(review, current, false, null, {}) { selected = it } }
        }
        compose.onNodeWithText("Appearance").performClick()
        compose.onNodeWithText("Theme").performClick()
        compose.onNodeWithText("Import").performClick()
        compose.runOnIdle { assertEquals(setOf("accent"), selected) }
    }
}
