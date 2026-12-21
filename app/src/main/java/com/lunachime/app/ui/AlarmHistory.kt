package com.lunachime.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AlarmOn
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.EventBusy
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Snooze
import androidx.compose.material.icons.outlined.TimerOff
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lunachime.core.HistoryAction
import com.lunachime.core.HistoryEntry
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
internal fun AlarmHistory(
    entries: List<HistoryEntry>,
    preferences: Map<String, String>,
    now: Instant,
    onAlarms: () -> Unit,
    onClearHistory: () -> Unit,
) {
    val zone = ZoneId.systemDefault()
    val today = now.atZone(zone).toLocalDate()
    val locale = LocalConfiguration.current.locales[0]
    val dateFormat = remember(locale) { DateTimeFormatter.ofPattern("EEE, MMM d", locale) }
    val fullDateFormat = remember(locale) { DateTimeFormatter.ofPattern("EEE, MMM d, yyyy", locale) }
    val days = remember(entries, zone) {
        entries.sortedByDescending { it.at }.groupBy { it.at.atZone(zone).toLocalDate() }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(18.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (days.isEmpty()) {
            item { EmptyCollectionState("No history", Icons.Outlined.History, "Manage alarms", onAlarms) }
        } else {
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onClearHistory) { Text("Clear history") }
                }
            }
            for ((day, dayEntries) in days) {
                val date = day.format(if (day.year == today.year) dateFormat else fullDateFormat)
                val heading = when (day) {
                    today -> "Today · $date"
                    today.minusDays(1) -> "Yesterday · $date"
                    else -> date
                }
                item(key = "history-day:$day", contentType = "day") { HistoryDayHeading(heading) }
                items(dayEntries, key = { "history-entry:${it.id}" }, contentType = { "entry" }) { entry ->
                    val detail = historyDetail(entry, day, fullDateFormat)
                    HistoryRow(entry, time(entry.at.atZone(zone).toLocalTime(), preferences), detail)
                }
            }
        }
    }
}

@Composable
private fun HistoryDayHeading(label: String) {
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 2.dp).semantics { heading() },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        HorizontalDivider(Modifier.weight(1f))
    }
}

@Composable
private fun HistoryRow(entry: HistoryEntry, timeLabel: String, detail: String?) {
    val (status, icon) = when (entry.action) {
        HistoryAction.RANG -> "Rang" to Icons.Outlined.AlarmOn
        HistoryAction.SNOOZED -> "Snoozed" to Icons.Outlined.Snooze
        HistoryAction.DISMISSED -> "Dismissed" to Icons.Outlined.Check
        HistoryAction.AUTO_DISMISSED -> "Dismissed automatically" to Icons.Outlined.TimerOff
        HistoryAction.SKIPPED -> "Skipped" to Icons.Outlined.EventBusy
        HistoryAction.MISSED -> "Missed" to Icons.Outlined.ErrorOutline
    }
    val accent = if (entry.action == HistoryAction.MISSED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    ListItem(
        modifier = Modifier.clip(RoundedCornerShape(16.dp)),
        leadingContent = { Icon(icon, contentDescription = null, tint = accent) },
        headlineContent = { Text(entry.label, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(status, style = MaterialTheme.typography.labelLarge, color = accent)
                detail?.let { Text(it) }
            }
        },
        trailingContent = { Text(timeLabel, style = MaterialTheme.typography.bodyMedium) },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    )
}

private fun historyDetail(entry: HistoryEntry, day: LocalDate, dateFormat: DateTimeFormatter): String? {
    val detail = entry.detail.trim().ifEmpty { return null }
    return when (entry.action) {
        HistoryAction.RANG -> {
            val stage = detail.substringBefore(" · ")
            if (stage !in setOf("main", "pre", "post")) return detail
            val sequence = if (stage == detail) null else {
                runCatching { LocalDate.parse(detail.substringAfter(" · ")) }.getOrNull() ?: return detail
            }
            val sequenceLabel = sequence?.takeIf { it != day }?.let { "Sequence · ${it.format(dateFormat)}" }
            listOfNotNull(historyStageLabel(stage), sequenceLabel).joinToString(" · ").ifEmpty { null }
        }
        HistoryAction.DISMISSED, HistoryAction.AUTO_DISMISSED -> historyStageLabel(detail)
        HistoryAction.MISSED -> detail.takeUnless { it == "Alarm did not ring" }
        HistoryAction.SKIPPED -> when (detail) {
            "Next occurrence" -> "Next ring"
            "Upcoming occurrence" -> "Upcoming ring"
            "Sequence remainder" -> "Rest of sequence"
            else -> detail
        }
        HistoryAction.SNOOZED -> detail
    }
}

private fun historyStageLabel(stage: String): String? = when (stage) {
    "main" -> null
    "pre" -> "Pre-alarm"
    "post" -> "Post-alarm"
    else -> stage
}
