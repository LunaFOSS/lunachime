package com.lunachime.app.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lunachime.app.data.AppRepository
import com.lunachime.core.MAX_REMINDER_TITLE_LENGTH
import com.lunachime.core.Reminder
import com.lunachime.core.Schedule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.ChronoUnit

@Composable
internal fun RemindersScreen(repository: AppRepository, preferences: Map<String, String>) {
    val runtime by repository.runtime.collectAsStateWithLifecycle()
    val reminders = runtime.reminders
    val open = reminders.filterNot { it.completed }.sortedBy { it.dueAt }
    val completed = reminders.filter { it.completed }.sortedByDescending { it.dueAt }
    var editorId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteId by rememberSaveable { mutableStateOf<String?>(null) }
    val snack = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val now by produceState(System.currentTimeMillis(), open) {
        while (true) {
            value = System.currentTimeMillis()
            val next = open.firstOrNull { it.dueAt > value } ?: break
            delay((next.dueAt - value).coerceIn(1L, 60_000L))
        }
    }

    fun perform(work: () -> Result<Unit>) {
        scope.launch {
            withContext(Dispatchers.IO) { work() }
                .exceptionOrNull()?.let { snack.showSnackbar(it.message ?: "Could not update reminder") }
        }
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            runtime.reminderSchedulingError?.let { error ->
                item {
                    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.errorContainer) {
                        Text(error, Modifier.fillMaxWidth().padding(14.dp), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            if (reminders.isEmpty()) {
                item {
                    EmptyCollectionState(
                        "No reminders", Icons.Outlined.NotificationsNone, "New reminder", { editorId = "" },
                    )
                }
            } else {
                item {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        if (open.isNotEmpty()) Text("Scheduled", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        else Spacer(Modifier.weight(1f))
                        FilledTonalButton(onClick = { editorId = "" }) {
                            Icon(Icons.Outlined.Add, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("New reminder")
                        }
                    }
                }
            }
            items(open, key = { it.id }) { reminder ->
                ReminderRow(reminder, reminder.dueAt <= now, preferences,
                    onComplete = { perform { repository.completeReminder(reminder.id) } },
                    onEdit = { editorId = reminder.id },
                    onDelete = { deleteId = reminder.id },
                )
            }
            if (completed.isNotEmpty()) {
                item { Text("Completed", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleMedium) }
                items(completed, key = { it.id }) { reminder ->
                    ReminderRow(reminder, false, preferences,
                        onComplete = null,
                        onEdit = { editorId = reminder.id },
                        onDelete = { deleteId = reminder.id },
                    )
                }
            }
        }
        SnackbarHost(snack, Modifier.align(Alignment.BottomCenter))
    }

    editorId?.let { id ->
        val reminder = reminders.find { it.id == id }
        if (id.isEmpty() || reminder != null) {
            ReminderEditor(reminder, preferences, onDismiss = { editorId = null }) { title, dueAt ->
                withContext(Dispatchers.IO) { repository.saveReminder(title, dueAt, reminder?.id) }
            }
        }
    }
    deleteId?.let { id ->
        val reminder = reminders.find { it.id == id }
        if (reminder != null) AlertDialog(
            onDismissRequest = { deleteId = null },
            title = { Text("Delete reminder?") },
            text = { Text(reminder.title) },
            confirmButton = {
                TextButton(onClick = {
                    deleteId = null
                    perform { repository.deleteReminder(id) }
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleteId = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ReminderRow(
    reminder: Reminder,
    due: Boolean,
    preferences: Map<String, String>,
    onComplete: (() -> Unit)?,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(reminder.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(dateTime(Instant.ofEpochMilli(reminder.dueAt), preferences), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (due) Text("Due", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
            if (onComplete != null) IconButton(onClick = onComplete) {
                Icon(Icons.Outlined.Check, "Complete ${reminder.title}", tint = MaterialTheme.colorScheme.primary)
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "Reminder actions for ${reminder.title}") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(if (reminder.completed || due) "Reschedule" else "Edit") }, onClick = { menu = false; onEdit() })
                    DropdownMenuItem(text = { Text("Delete") }, onClick = { menu = false; onDelete() })
                }
            }
        }
    }
}

@Composable
private fun ReminderEditor(
    reminder: Reminder?,
    preferences: Map<String, String>,
    onDismiss: () -> Unit,
    onSave: suspend (String, Long) -> Result<Unit>,
) {
    val zone = ZoneId.systemDefault()
    val initial = remember(reminder?.id) {
        val now = Instant.now()
        when {
            reminder == null -> now.atZone(zone).plusDays(1).truncatedTo(ChronoUnit.MINUTES).toLocalDateTime()
            reminder.dueAt > now.toEpochMilli() -> Instant.ofEpochMilli(reminder.dueAt).atZone(zone).toLocalDateTime()
            else -> Schedule.forNewAlarm(now, zone).let { it.oneTimeDate.atTime(it.time) }
        }
    }
    var title by rememberSaveable(reminder?.id) { mutableStateOf(reminder?.title.orEmpty()) }
    var day by rememberSaveable(reminder?.id) { mutableLongStateOf(initial.toLocalDate().toEpochDay()) }
    var second by rememberSaveable(reminder?.id) { mutableIntStateOf(initial.toLocalTime().toSecondOfDay()) }
    var error by rememberSaveable(reminder?.id) { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val date = LocalDate.ofEpochDay(day)
    val selectedTime = LocalTime.ofSecondOfDay(second.toLong())
    val clock24 = use24Hour(preferences)

    fun clearInputFocus() {
        focus.clearFocus()
        keyboard?.hide()
    }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(if (reminder == null) "New reminder" else "Edit reminder") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(title, { title = it.take(MAX_REMINDER_TITLE_LENGTH); error = null },
                    Modifier.fillMaxWidth(), label = { Text("Title") }, enabled = !saving, singleLine = true)
                OutlinedButton(onClick = {
                    clearInputFocus()
                    DatePickerDialog(context, { _, year, month, value ->
                        day = LocalDate.of(year, month + 1, value).toEpochDay()
                        error = null
                    }, date.year, date.monthValue - 1, date.dayOfMonth).show()
                }, modifier = Modifier.fillMaxWidth(), enabled = !saving) {
                    Text(date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)))
                }
                OutlinedButton(onClick = {
                    clearInputFocus()
                    TimePickerDialog(context, { _, hour, minute ->
                        second = LocalTime.of(hour, minute).toSecondOfDay()
                        error = null
                    }, selectedTime.hour, selectedTime.minute, clock24).show()
                }, modifier = Modifier.fillMaxWidth(), enabled = !saving) {
                    Text(time(selectedTime, preferences))
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = title.isNotBlank() && !saving, onClick = {
                clearInputFocus()
                val dueAt = date.atTime(selectedTime).atZone(zone).toInstant().toEpochMilli()
                saving = true
                scope.launch {
                    val result = onSave(title, dueAt)
                    saving = false
                    if (result.isSuccess) onDismiss() else error = result.exceptionOrNull()?.message ?: "Could not save reminder"
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(enabled = !saving, onClick = onDismiss) { Text("Cancel") } },
    )
}
