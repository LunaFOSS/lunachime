package com.lunachime.app.ui

import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.lunachime.app.runtime.TimerDelivery
import com.lunachime.core.CountdownTimer
import com.lunachime.core.MAX_TIMER_DURATION_MILLIS
import com.lunachime.core.MAX_TIMER_LABEL_LENGTH
import com.lunachime.core.TimerClock
import com.lunachime.core.TimerStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

internal enum class TimerAction { START, PAUSE, RESTART, RESET, EDIT, DELETE }

internal val CountdownTimer.displayLabel: String get() = label.ifBlank { "Timer" }

@Composable
internal fun TimersScreen(
    timers: List<CountdownTimer>,
    schedulingError: String?,
    showAlertAccess: Boolean,
    onNew: () -> Unit,
    onAction: (CountdownTimer, TimerAction) -> Unit,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val bootCount = remember(context) { TimerDelivery.clock(context).bootCount }
    val alertsEnabled by produceState(TimerDelivery.alertsEnabled(context), context, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { value = TimerDelivery.alertsEnabled(context) }
    }
    var launchError by remember { mutableStateOf<String?>(null) }
    var refreshError by remember { mutableStateOf<String?>(null) }
    val running = timers.any { it.status == TimerStatus.RUNNING }
    val now by produceState(currentTimerClock(bootCount), running, lifecycle) {
        if (running) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = currentTimerClock(bootCount)
                delay(250L)
            }
        }
    }
    val dueRuns = timers.filter { it.status == TimerStatus.RUNNING && it.remainingAt(now) == 0L }.map { it.runId }
    LaunchedEffect(dueRuns, context) {
        refreshError = if (dueRuns.isEmpty()) null else withContext(Dispatchers.IO) {
            runCatching { TimerDelivery.refresh(context) }.exceptionOrNull()?.let { "Could not finish the timer" }
        }
    }
    CollectionGrid(minCellWidth = 256.dp, hasFab = timers.isNotEmpty()) {
        if (showAlertAccess && !alertsEnabled) fullRow {
            Surface(color = MaterialTheme.colorScheme.errorContainer, shape = RoundedCornerShape(16.dp)) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Timer alerts are off", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    TextButton(
                        onClick = {
                            val channelOnly = NotificationManagerCompat.from(context).areNotificationsEnabled()
                            val intent = if (channelOnly) {
                                Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_CHANNEL_ID, TimerDelivery.CHANNEL)
                            } else Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            intent.putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                            launchError = runCatching { context.startActivity(intent) }.exceptionOrNull()
                                ?.let { "Could not open notification settings" }
                        },
                    ) { Text("Settings") }
                }
            }
        }
        val error = schedulingError ?: refreshError ?: launchError?.takeIf { !alertsEnabled }
        if (error != null) fullRow {
            Surface(color = MaterialTheme.colorScheme.errorContainer, shape = RoundedCornerShape(16.dp)) {
                Text(error, Modifier.fillMaxWidth().padding(14.dp), style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (timers.isEmpty()) fullRow {
            EmptyCollectionState("No timers", Icons.Outlined.Timer, "New timer", onNew)
        }
        items(
            timers.asReversed(), key = { it.id },
            span = { GridItemSpan(if (timers.size == 1) maxLineSpan else 1) },
        ) { timer ->
            TimerCard(timer, timer.remainingAt(now), onAction = { onAction(timer, it) })
        }
    }
}

private fun currentTimerClock(bootCount: Int) = TimerClock(System.currentTimeMillis(), SystemClock.elapsedRealtime(), bootCount)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TimerCard(timer: CountdownTimer, remaining: Long, onAction: (TimerAction) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val status = if (timer.status == TimerStatus.RUNNING && remaining == 0L) TimerStatus.FINISHED else timer.status
    val (action, buttonLabel) = when (status) {
        TimerStatus.READY -> TimerAction.START to "Start"
        TimerStatus.RUNNING -> TimerAction.PAUSE to "Pause"
        TimerStatus.PAUSED -> TimerAction.START to "Resume"
        TimerStatus.FINISHED -> TimerAction.RESTART to "Restart"
    }
    val wide = LocalWideLayout.current
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("timer-${timer.id}"),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(if (wide) 12.dp else 18.dp)) {
            val inline = wide && maxWidth >= 400.dp * LocalDensity.current.fontScale
            val actions = @Composable {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = { onAction(action) }) { Text(buttonLabel) }
                    if (status != TimerStatus.READY) {
                        TextButton(onClick = { onAction(TimerAction.RESET) }) { Text("Reset") }
                    }
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(if (wide) 6.dp else 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(timer.displayLabel, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            when (status) {
                                TimerStatus.READY -> "Ready"
                                TimerStatus.RUNNING -> "Running"
                                TimerStatus.PAUSED -> "Paused"
                                TimerStatus.FINISHED -> "Finished"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (status == TimerStatus.FINISHED) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Box {
                        IconButton(onClick = { menu = true }) {
                            Icon(Icons.Outlined.MoreVert, "Timer actions for ${timer.displayLabel}")
                        }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text("Edit") }, onClick = { menu = false; onAction(TimerAction.EDIT) })
                            if (status == TimerStatus.RUNNING || status == TimerStatus.PAUSED) {
                                DropdownMenuItem(text = { Text("Restart") }, onClick = { menu = false; onAction(TimerAction.RESTART) })
                            }
                            DropdownMenuItem(text = { Text("Delete") }, onClick = { menu = false; onAction(TimerAction.DELETE) })
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        timerDuration(remaining),
                        modifier = Modifier.weight(1f),
                        autoSize = TextAutoSize.StepBased(minFontSize = 18.sp, maxFontSize = 40.sp, stepSize = 1.sp),
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Light,
                        maxLines = 1,
                    )
                    if (inline) actions()
                }
                LinearProgressIndicator(
                    progress = { (remaining.toFloat() / timer.durationMillis).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!inline) actions()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun TimerEditor(
    timer: CountdownTimer?,
    onSave: suspend (String, Long, Boolean) -> Result<Unit>,
    onCancel: () -> Unit,
) {
    val initialSeconds = ((timer?.durationMillis ?: 300_000L) + 999) / 1000
    var label by rememberSaveable(timer?.id) { mutableStateOf(timer?.label.orEmpty()) }
    var hours by rememberSaveable(timer?.id) { mutableStateOf((initialSeconds / 3600).toString()) }
    var minutes by rememberSaveable(timer?.id) { mutableStateOf((initialSeconds / 60 % 60).toString()) }
    var seconds by rememberSaveable(timer?.id) { mutableStateOf((initialSeconds % 60).toString()) }
    var error by rememberSaveable(timer?.id) { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val enteredMinutes = minutes.toIntOrNull() ?: 0
    val enteredSeconds = seconds.toIntOrNull() ?: 0
    val enteredDuration = ((hours.toLongOrNull() ?: 0) * 3600 + enteredMinutes * 60 + enteredSeconds) * 1000
    val duration = if (timer != null && enteredDuration == initialSeconds * 1000) timer.durationMillis else enteredDuration
    val validDuration = enteredMinutes < 60 && enteredSeconds < 60 && duration in 1..MAX_TIMER_DURATION_MILLIS

    fun save(start: Boolean) {
        if (!validDuration || saving) return
        focus.clearFocus()
        keyboard?.hide()
        saving = true
        scope.launch {
            val result = onSave(label, duration, start)
            saving = false
            if (result.isSuccess) onCancel() else error = result.exceptionOrNull()?.message ?: "Could not save timer"
        }
    }

    val wide = LocalWideLayout.current
    BackHandler { if (!saving) onCancel() }
    Scaffold(
        topBar = {
            TopAppBar(
                expandedHeight = if (wide) 48.dp else TopAppBarDefaults.TopAppBarExpandedHeight,
                title = {
                    Text(
                        if (timer == null) "New timer" else "Edit timer",
                        Modifier.testTag("screen-title"),
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onCancel, enabled = !saving) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back")
                    }
                },
                actions = {
                    TextButton(onClick = { save(start = false) }, enabled = validDuration && !saving) { Text("Save") }
                },
            )
        },
    ) { padding ->
        BoxWithConstraints(
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            val labelField = @Composable {
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it.take(MAX_TIMER_LABEL_LENGTH); error = null },
                    label = { Text("Label (optional)") },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !saving,
                    singleLine = true,
                )
            }
            val durationFields = @Composable {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Duration", style = MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (preset in listOf(1, 5, 10, 15)) {
                            FilterChip(
                                selected = validDuration && duration == preset * 60_000L,
                                onClick = { hours = "0"; minutes = preset.toString(); seconds = "0"; error = null },
                                label = { Text("$preset min") },
                                enabled = !saving,
                            )
                        }
                    }
                    TimerDurationFields(
                        hours = hours,
                        minutes = minutes,
                        seconds = seconds,
                        enabled = !saving,
                        onHours = { hours = it; error = null },
                        onMinutes = { minutes = it; error = null },
                        onSeconds = { seconds = it; error = null },
                    )
                    if (!validDuration) {
                        Text(
                            if (enteredMinutes > 59 || enteredSeconds > 59) "Minutes and seconds must be 0–59"
                            else "Set at least 1 second",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
            val statusAndStart = @Composable {
                if (timer != null && validDuration && duration != timer.durationMillis &&
                    (timer.status == TimerStatus.RUNNING || timer.status == TimerStatus.PAUSED)
                ) {
                    Text("Changing the duration resets this timer.", style = MaterialTheme.typography.bodyMedium)
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (timer == null) {
                    Button(onClick = { save(start = true) }, enabled = validDuration && !saving, modifier = Modifier.fillMaxWidth()) {
                        Text("Start")
                    }
                }
            }
            val split = wide && maxWidth >= 560.dp
            val form = Modifier.widthIn(max = if (split) 960.dp else 640.dp).fillMaxWidth()
                .verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = if (wide) 12.dp else 20.dp)
            if (split) {
                Row(form, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    Box(Modifier.weight(1.4f)) { durationFields() }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        labelField()
                        statusAndStart()
                    }
                }
            } else {
                Column(form, verticalArrangement = Arrangement.spacedBy(18.dp)) {
                    labelField()
                    durationFields()
                    statusAndStart()
                }
            }
        }
    }
}

@Composable
private fun TimerDurationFields(
    hours: String,
    minutes: String,
    seconds: String,
    enabled: Boolean,
    onHours: (String) -> Unit,
    onMinutes: (String) -> Unit,
    onSeconds: (String) -> Unit,
) {
    val fields = listOf(
        Triple("Hours", hours, onHours),
        Triple("Minutes", minutes, onMinutes),
        Triple("Seconds", seconds, onSeconds),
    )
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth < 252.dp * LocalDensity.current.fontScale) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((label, value, onChange) in fields) {
                    TimerDurationField(label, value, enabled, Modifier.fillMaxWidth(), onChange)
                }
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((label, value, onChange) in fields) {
                    TimerDurationField(label, value, enabled, Modifier.weight(1f), onChange)
                }
            }
        }
    }
}

@Composable
private fun TimerDurationField(
    label: String,
    value: String,
    enabled: Boolean,
    modifier: Modifier,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { text -> onChange(text.filter { it in '0'..'9' }.take(2)) },
        label = { Text(label, maxLines = 1) },
        modifier = modifier,
        enabled = enabled,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        isError = label != "Hours" && (value.toIntOrNull() ?: 0) > 59,
    )
}

private fun timerDuration(millis: Long): String {
    val total = (millis + 999) / 1000
    val hours = total / 3600
    val minutes = total / 60 % 60
    val seconds = total % 60
    return if (hours > 0) String.format(Locale.getDefault(), "%d:%02d:%02d", hours, minutes, seconds)
    else String.format(Locale.getDefault(), "%02d:%02d", minutes, seconds)
}
