package com.lunachime.app.ui

import android.icu.text.TimeZoneNames
import android.icu.util.TimeZone
import android.os.SystemClock
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.lunachime.app.data.worldClockZoneIds
import com.lunachime.app.data.worldClockZones
import com.lunachime.app.runtime.AlarmScheduler
import com.lunachime.core.MAX_STOPWATCH_LAPS
import com.lunachime.core.StopwatchAction
import com.lunachime.core.StopwatchState
import com.lunachime.core.TimerClock
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StopwatchScreen(stopwatch: StopwatchState, onAction: (StopwatchAction) -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val bootCount = remember(context) { AlarmScheduler.bootCount(context) }
    val elapsed by produceState(stopwatch.elapsedMillis, stopwatch, lifecycle) {
        value = stopwatch.elapsedMillis
        if (stopwatch.isRunning) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = stopwatch.elapsedAt(TimerClock(System.currentTimeMillis(), SystemClock.elapsedRealtime(), bootCount))
                delay(20L)
            }
        }
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Text(
                        stopwatchTime(elapsed),
                        autoSize = TextAutoSize.StepBased(minFontSize = 20.sp, maxFontSize = 44.sp, stepSize = 1.sp),
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Light,
                        maxLines = 1,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally)) {
                        if (stopwatch.isRunning) {
                            FilledTonalButton(onClick = { onAction(StopwatchAction.PAUSE) }) { Text("Pause") }
                            OutlinedButton(onClick = { onAction(StopwatchAction.LAP) }, enabled = stopwatch.laps.size < MAX_STOPWATCH_LAPS) { Text("Lap") }
                        } else {
                            FilledTonalButton(onClick = { onAction(StopwatchAction.START) }) {
                                Text(if (elapsed == 0L && stopwatch.laps.isEmpty()) "Start" else "Resume")
                            }
                            OutlinedButton(onClick = { onAction(StopwatchAction.RESET) }, enabled = elapsed != 0L || stopwatch.laps.isNotEmpty()) { Text("Reset") }
                        }
                    }
                }
            }
        }
        if (stopwatch.laps.isNotEmpty()) {
            item { Text("Laps", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 4.dp)) }
            items(stopwatch.laps.size) { index ->
                val lapIndex = stopwatch.laps.lastIndex - index
                val total = stopwatch.laps[lapIndex]
                val split = total - (stopwatch.laps.getOrNull(lapIndex - 1) ?: 0L)
                ListItem(
                    headlineContent = { Text("Lap ${lapIndex + 1}") },
                    supportingContent = { Text("Total ${stopwatchTime(total)}") },
                    trailingContent = { Text(stopwatchTime(split), fontFamily = FontFamily.Monospace) },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                )
            }
        }
    }
}

private fun stopwatchTime(millis: Long): String = String.format(
    Locale.ROOT,
    "%02d:%02d:%02d.%02d",
    millis / 3_600_000,
    millis / 60_000 % 60,
    millis / 1_000 % 60,
    millis / 10 % 100,
)

@Composable
internal fun WorldClockScreen(preferences: Map<String, String>, onZoneChange: (ZoneId, Boolean) -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val now by produceState(Instant.now(), lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = Instant.now()
                delay(1_000L - Math.floorMod(value.toEpochMilli(), 1_000L))
            }
        }
    }
    val zones = remember(preferences) { worldClockZones(preferences) }
    val locale = LocalConfiguration.current.locales[0]
    val names = remember(locale) { TimeZoneNames.getInstance(locale) }
    val clock24 = use24Hour(preferences)
    val timeFormat = remember(clock24, locale) {
        DateTimeFormatter.ofPattern(if (clock24) "HH:mm:ss" else "h:mm:ss a", locale)
    }
    var adding by rememberSaveable { mutableStateOf(false) }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            WorldClockCard("Local time", now.atZone(ZoneId.systemDefault()), timeFormat)
        }
        items(zones, key = { it.id }) { zone ->
            val label = remember(zone, names) { locationName(zone.id, names) }
            WorldClockCard(label, now.atZone(zone), timeFormat) { onZoneChange(zone, false) }
        }
        item {
            FilledTonalButton(onClick = { adding = true }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Outlined.Add, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Add city")
            }
        }
    }
    if (adding) WorldClockPicker(names, zones, onDismiss = { adding = false }) { zone ->
        adding = false
        onZoneChange(zone, true)
    }
}

@Composable
private fun WorldClockCard(label: String, local: ZonedDateTime, timeFormat: DateTimeFormatter, onRemove: (() -> Unit)? = null) {
    val offset = if (local.offset.totalSeconds == 0) "UTC" else "UTC${local.offset.id}"
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(start = 18.dp, end = 10.dp, top = 14.dp, bottom = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                if (onRemove != null) IconButton(onClick = onRemove) { Icon(Icons.Outlined.Close, "Remove $label") }
            }
            Text(
                local.format(timeFormat),
                autoSize = TextAutoSize.StepBased(minFontSize = 20.sp, maxFontSize = 38.sp, stepSize = 1.sp),
                fontWeight = FontWeight.Light,
                maxLines = 1,
            )
            val day = local.format(DateTimeFormatter.ofPattern("EEE, MMM d", LocalConfiguration.current.locales[0]))
            Text("$day · $offset", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

private data class WorldClockCity(val id: String, val label: String)

@Composable
private fun WorldClockPicker(names: TimeZoneNames, selected: List<ZoneId>, onDismiss: () -> Unit, onSelect: (ZoneId) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val available = remember(names, selected) {
        val selectedIds = selected.mapTo(mutableSetOf()) { TimeZone.getCanonicalID(it.id) ?: it.id }
        worldClockZoneIds.asSequence()
            .filter { id -> id == "UTC" || ('/' in id && !id.startsWith("Etc/") && TimeZone.getCanonicalID(id) == id) }
            .filter { id -> (TimeZone.getCanonicalID(id) ?: id) !in selectedIds }
            .map { id -> WorldClockCity(id, locationName(id, names)) }
            .sortedBy { it.label }
            .toList()
    }
    val search = query.trim().replace('_', ' ')
    val results = remember(search, available) {
        available.filter { it.label.contains(search, ignoreCase = true) || it.id.replace('_', ' ').contains(search, ignoreCase = true) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add city") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("Search cities or time zones") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (results.isEmpty()) Text("No matching cities", color = MaterialTheme.colorScheme.onSurfaceVariant)
                else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp)) {
                    items(results, key = { it.id }) { city ->
                        ListItem(
                            headlineContent = { Text(city.label) },
                            supportingContent = if (city.id == "UTC") null else { { Text(city.id.replace('_', ' ')) } },
                            modifier = Modifier.clickable { onSelect(ZoneId.of(city.id)) },
                            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

private fun locationName(id: String, names: TimeZoneNames): String = if (id == "UTC") id else
    names.getExemplarLocationName(id) ?: id.substringAfterLast('/').replace('_', ' ')
