package com.lunachime.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import com.lunachime.core.Settings

private val AlarmDefaultsSaver = mapSaver<Map<String, String>>(
    save = { it },
    restore = { it.mapValues { (_, value) -> value as String } },
)

@Composable
internal fun AlarmDefaultsWarning(
    onContinue: () -> Unit,
    onNewProfile: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit alarm defaults?") },
        text = {
            Text(
                "Saved changes affect existing alarms and profiles that use these defaults. Create a profile to apply changes only to selected alarms.",
                Modifier.verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = { TextButton(onClick = onContinue) { Text("Continue") } },
        dismissButton = {
            Row {
                TextButton(onClick = onDismiss) { Text("Cancel") }
                TextButton(onClick = onNewProfile) { Text("New profile") }
            }
        },
    )
}

@Composable
internal fun AlarmDefaultsEditor(
    defaults: Map<String, String>,
    onSave: (Map<String, String>) -> Unit,
    onCancel: () -> Unit,
    onTest: (Map<String, String>) -> Unit,
) {
    var draft by rememberSaveable(stateSaver = AlarmDefaultsSaver) { mutableStateOf(defaults) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val navigation = rememberSettingsEditorNavigation()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    fun hideKeyboard() {
        focus.clearFocus()
        keyboard?.hide()
    }

    fun goBack() {
        hideKeyboard()
        error = null
        if (!navigation.back()) onCancel()
    }

    fun saveOrTest(action: (Map<String, String>) -> Unit) {
        hideKeyboard()
        error = Settings.validate(draft).firstOrNull()
        if (error == null) action(draft)
    }

    BackHandler { goBack() }
    EditorScaffold(
        title = if (navigation.inDetail) navigation.title else "Alarm defaults",
        action = if (navigation.inDetail) "Done" else "Save",
        onBack = ::goBack,
        onAction = {
            if (navigation.inDetail) {
                hideKeyboard()
                error = settingsPageError(draft, navigation)
                if (error == null) navigation.back()
            } else saveOrTest(onSave)
        },
    ) {
        error?.let { Text(it, Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.error) }
        SettingsEditor(
            values = draft,
            onChange = { draft = it; error = null },
            modifier = Modifier.weight(1f),
            navigation = navigation,
            editingProfile = true,
            header = { TestAlarmButton(onClick = { saveOrTest(onTest) }) },
        )
    }
}
