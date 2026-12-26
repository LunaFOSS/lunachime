package com.lunachime.app.ui

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.lunachime.app.data.*
import com.lunachime.core.AppState
import com.lunachime.core.SettingType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONException
import java.time.LocalDate
import kotlin.math.roundToInt

internal class BackupReview(text: String) {
    val json = text
    val state = StateCodec.readBackup(text)
}

internal class SettingsReview(val file: SettingsFile, val importing: Boolean, current: AppState) {
    val settings = transferSettings.filter { it.id in file.values }
    val warnings = settings.mapNotNull { setting -> setting.warning(file.values[setting.id])?.let { setting.id to it } }.toMap()
    fun changes(state: AppState) = settings.filter { it.value(state) != file.values[it.id] }

    var selected by mutableStateOf((if (importing) changes(current) else settings).map { it.id }.toSet())
    var expanded by mutableStateOf(emptySet<String>())
    var changesOnly by mutableStateOf(false)
    var warningsOnly by mutableStateOf(false)
}

// Keep documents and picker state in memory across rotations, never in the saved-instance bundle.
internal class SettingsFilesModel : ViewModel() {
    var backup by mutableStateOf<BackupReview?>(null)
    var review by mutableStateOf<SettingsReview?>(null)
    var pending: Set<String>? = null
    var busy by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var message by mutableStateOf<String?>(null)
    private var job: Job? = null

    fun leave() {
        job?.cancel()
        backup = null
        review = null
        pending = null
        message = null
        error = null
    }

    fun <T> perform(work: () -> T, done: (T) -> Unit) {
        if (busy) return
        busy = true
        error = null
        job = viewModelScope.launch {
            try {
                done(withContext(Dispatchers.IO) { work() })
            } catch (c: CancellationException) {
                throw c
            } catch (_: JSONException) {
                error = "Invalid Luna Chime file"
            } catch (e: Exception) {
                error = e.message ?: "Could not complete transfer"
            } finally {
                busy = false
            }
        }
    }
}

@Composable
internal fun SettingsFiles(repository: AppRepository, onMessage: (String) -> Unit) {
    val activity = LocalActivity.current as ComponentActivity
    val model = remember(activity) { ViewModelProvider(activity)[SettingsFilesModel::class.java] }
    DisposableEffect(activity) {
        onDispose { if (!activity.isChangingConfigurations) model.leave() }
    }
    LaunchedEffect(model.message) {
        model.message?.let(onMessage)
        model.message = null
    }
    model.Files(repository)
}

@Composable
private fun SettingsFilesModel.Files(repository: AppRepository) {
    val resolver = LocalContext.current.applicationContext.contentResolver
    val current by repository.state.collectAsStateWithLifecycle()
    fun read(uri: Uri) = resolver.openInputStream(uri)?.use { it.readTransfer() } ?: error("Cannot read file")
    fun write(uri: Uri, json: String) {
        resolver.openOutputStream(uri, "wt")?.bufferedWriter()?.use { it.write(json) } ?: error("Cannot write file")
    }

    val saveBackup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) perform({ write(uri, repository.exportJson()) }) { message = "Backup exported" }
    }
    val readBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) perform({
            BackupReview(read(uri))
        }) { backup = it }
    }
    val saveSettings = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val file = review?.takeUnless { it.importing }?.file
        val selected = pending
        pending = null
        if (uri != null) {
            if (file == null || selected == null) error = "Export interrupted. Select settings again."
            else perform({ write(uri, file.encode(selected)) }) {
                review = null
                message = "Settings exported"
            }
        }
    }
    val readSettings = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) perform({ SettingsFile.read(read(uri)) }) {
            review = SettingsReview(it, importing = true, repository.state.value)
        }
    }
    val formats = arrayOf("application/json", "text/plain", "application/octet-stream")
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (review == null) error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        EditorGrid { cell ->
            Column(cell, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Settings", style = MaterialTheme.typography.titleSmall)
                EditorNavigationRow("Export settings", "", Icons.Outlined.FileUpload, enabled = !busy) {
                    error = null
                    review = SettingsReview(SettingsFile.capture(current), importing = false, current)
                }
                EditorNavigationRow("Import settings", "", Icons.Outlined.FileDownload, enabled = !busy) { readSettings.launch(formats) }
            }
            Column(cell, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Alarm backup", style = MaterialTheme.typography.titleSmall)
                EditorNavigationRow("Export backup", "", Icons.Outlined.FileUpload, enabled = !busy) {
                    saveBackup.launch("LunaChime-backup-${LocalDate.now()}.json")
                }
                EditorNavigationRow("Restore backup", "", Icons.Outlined.FileDownload, enabled = !busy) { readBackup.launch(formats) }
                Text("Includes alarms, profiles, groups, skips, history, defaults and app settings in plain text. Excludes audio files, timers, reminders and stopwatch.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }

    backup?.let { review ->
        AlertDialog(onDismissRequest = { backup = null }, title = { Text("Restore backup?") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val state = review.state
                Text("Alarms ${current.alarms.size} → ${state.alarms.size}\nProfiles ${current.profiles.size} → ${state.profiles.size}\n" +
                    "Groups ${current.groups.size} → ${state.groups.size}\nSkips ${current.skips.size} → ${state.skips.size}\nHistory ${current.history.size} → ${state.history.size}")
                Text("Replaces alarms, profiles, groups, skips, alarm history, alarm defaults and app settings. Sound files must be available on this device. Protected alarms cannot be replaced.")
            }
        }, confirmButton = {
            TextButton(onClick = {
                backup = null
                perform({ repository.importJson(review.json).getOrThrow() }) { message = "Backup restored" }
            }) { Text("Restore") }
        }, dismissButton = { TextButton({ backup = null }) { Text("Cancel") } })
    }
    review?.let { draft ->
        SettingsSelection(draft, current, busy, error, onClose = {
            review = null
            pending = null
            error = null
        }) { selected ->
            if (draft.importing) {
                perform({ repository.importSettings(draft.file, selected).getOrThrow() }) {
                    review = null
                    message = "Settings imported"
                }
            } else {
                pending = selected
                saveSettings.launch("LunaChime-settings-${LocalDate.now()}.json")
            }
        }
    }
}

private fun TransferSetting.display(value: String?): String {
    if (value == null) return if (spec == null) "Default" else "Default (${display(spec.default)})"
    if (spec != null) return when (spec.type) {
        SettingType.SOUND -> when (value) { "default" -> "System alarm sound"; "silent" -> "Silent"; else -> value.take(160) + if (value.length > 160) "…" else "" }
        else -> settingValueLabel(spec, value.take(160) + if (value.length > 160) "…" else "")
    }
    return when (key) {
        "clock24" -> when (value) { "true" -> "24-hour"; "false" -> "12-hour"; else -> "System" }
        "uiScale" -> "${((value.toFloatOrNull()?.takeIf { it.isFinite() } ?: 1f) * 100).roundToInt()}%"
        "alarmSort" -> AlarmSort.entries.firstOrNull { it.name == value }?.label ?: "List order"
        WORLD_CLOCK_ZONES -> value.replace("\n", ", ").ifEmpty { "None" }
        else -> when (value) { "true" -> "On"; "false" -> "Off"; else -> choiceLabel(value) }
    }
}

@Composable
internal fun SettingsSelection(
    review: SettingsReview,
    current: AppState,
    busy: Boolean,
    error: String?,
    onClose: () -> Unit,
    onContinue: (Set<String>) -> Unit,
) = with(review) {
    val changes = remember(review, current) { changes(current) }
    val shown = if (changesOnly) changes else settings
    val groups = shown.filter { !warningsOnly || it.id in warnings }.groupBy { it.group }
    val visible = groups.values.flatten().map { it.id }
    val action = if (importing) "Import" else "Export"
    Dialog(onDismissRequest = { if (!busy) onClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            val inline = LocalWideLayout.current && LocalDensity.current.fontScale <= 1.25f
            val selection = @Composable {
                Text("${selected.size} selected")
                Button({ onContinue(selected) }, enabled = selected.isNotEmpty() && !busy) { Text(action) }
            }
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    IconButton(onClose, enabled = !busy) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
                    Text("$action settings", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    if (inline) selection()
                }
                LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
                    item {
                        if (importing) {
                            if (file.version.isNotEmpty()) Text("From Luna Chime ${file.version}")
                            Text("${changes.size} changed · ${settings.size - changes.size} unchanged")
                            if (file.unknown > 0) Text("${file.unknown} unsupported settings skipped")
                            if (changes.any { it.spec != null && it.id in selected }) {
                                Text("New defaults affect alarms and profiles that inherit them. Protected alarms cannot be changed.",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            }
                        } else Text("Plain text · Excludes alarms, profiles, groups, skips and history.", style = MaterialTheme.typography.bodySmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton({ selected += visible }, enabled = !busy) { Text("All") }
                            TextButton({ selected -= visible.toSet() }, enabled = !busy) { Text("None") }
                            if (importing) FilterChip(changesOnly, { changesOnly = !changesOnly }, { Text("Changes") })
                            if (warnings.isNotEmpty()) FilterChip(warningsOnly, { warningsOnly = !warningsOnly }, { Text("Warnings (${warnings.size})") })
                        }
                        if (groups.isEmpty()) Text("No matching settings")
                    }
                    for ((group, rows) in groups) {
                        item(key = group) {
                            val ids = rows.map { it.id }
                            val count = ids.count { it in selected }
                            val warningCount = ids.count { it in warnings }
                            val open = group in expanded
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                TriStateCheckbox(when (count) {
                                    0 -> ToggleableState.Off
                                    ids.size -> ToggleableState.On
                                    else -> ToggleableState.Indeterminate
                                }, onClick = { selected = if (count == ids.size) selected - ids.toSet() else selected + ids },
                                    modifier = Modifier.semantics { contentDescription = "Select $group" }, enabled = !busy)
                                Row(Modifier.weight(1f).heightIn(min = 52.dp).clickable(onClickLabel = if (open) "Collapse" else "Expand") {
                                    expanded = if (open) expanded - group else expanded + group
                                }, verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(group, style = MaterialTheme.typography.titleSmall)
                                        if (warningCount > 0) Text("Warnings · $warningCount", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                                    }
                                    Text("$count/${ids.size}", style = MaterialTheme.typography.bodySmall)
                                    Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null)
                                }
                            }
                        }
                        if (group in expanded) items(rows, key = { it.id }) { setting ->
                            val id = setting.id
                            val value = file.values[id]
                            val label = setting.display(value)
                            val detail = if (importing && setting.value(current) != value) "${setting.display(setting.value(current))} → $label" else label
                            Row(Modifier.fillMaxWidth().padding(start = 12.dp).toggleable(id in selected, enabled = !busy, role = Role.Checkbox) {
                                selected = if (it) selected + id else selected - id
                            }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(id in selected, null, Modifier.padding(12.dp))
                                Column {
                                    Text(setting.label)
                                    Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    warnings[id]?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                                }
                            }
                        }
                    }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (error != null) Text(error, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error)
                if (!inline) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) { selection() }
                }
            }
        }
    }
}
