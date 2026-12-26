package com.lunachime.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.EventNote
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lunachime.app.runtime.RuntimeState
import com.lunachime.app.runtime.SessionStatus
import com.lunachime.core.Alarm
import com.lunachime.core.AppState
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val UPCOMING_PAGE_DAYS = 7
private val ExpandedGroupsSaver = listSaver<List<String>, String>(save = { it }, restore = { it })

@Composable
internal fun UpcomingAgenda(state: AppState, runtime: RuntimeState, now: Instant, onEdit: (Alarm) -> Unit, onAlarms: () -> Unit) {
    val zone = ZoneId.systemDefault()
    val today = now.atZone(zone).toLocalDate()
    val locale = LocalConfiguration.current.locales[0]
    val dateFormat = remember(locale) { DateTimeFormatter.ofPattern("EEE, MMM d", locale) }
    val extendedDateFormat = remember(locale) { DateTimeFormatter.ofPattern("EEE, MMM d, yyyy", locale) }
    val alarms = remember(state.alarms) { state.alarms.associateBy { it.id } }
    val hasPotentialRings = state.alarms.any { it.enabled } || runtime.sessions.any { !it.preview && it.status == SessionStatus.SNOOZED }
    var dayCount by rememberSaveable { mutableIntStateOf(UPCOMING_PAGE_DAYS) }
    var expandedKeys by rememberSaveable(stateSaver = ExpandedGroupsSaver) { mutableStateOf(emptyList()) }
    var page by remember { mutableStateOf<UpcomingPage?>(null) }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(state.alarms, state.profiles, state.groups, state.alarmDefaults, state.skips, runtime.sessions, runtime.delivered, runtime.usedOnceAlarmIds, zone, now, dayCount) {
        if (!hasPotentialRings) {
            page = null
            loading = false
            return@LaunchedEffect
        }
        loading = true
        page = withContext(Dispatchers.Default) { upcomingPage(state, runtime, now, zone, dayCount = dayCount) }
        loading = false
    }

    val days = if (hasPotentialRings) page?.days.orEmpty() else emptyList()
    val expandedGroups = remember(days, expandedKeys) {
        if (expandedKeys.isEmpty()) emptyList() else buildList {
            val keys = expandedKeys.toHashSet()
            for (day in days) for (group in day.groups) {
                if (group.count > 1 && groupKey(day.date, group.alarmId) in keys) add(day.date to group.alarmId)
            }
        }
    }
    var expandedRings by remember { mutableStateOf<Map<String, List<UpcomingRing>>>(emptyMap()) }
    LaunchedEffect(state.alarms, state.profiles, state.groups, state.alarmDefaults, state.skips, runtime.sessions, runtime.delivered, runtime.usedOnceAlarmIds, zone, now, expandedGroups) {
        expandedRings = if (expandedGroups.isEmpty()) emptyMap() else withContext(Dispatchers.Default) {
            expandedGroups.associate { (day, alarmId) ->
                groupKey(day, alarmId) to upcomingRings(state, runtime, now, zone, day, alarmId)
            }
        }
    }

    CollectionGrid(Modifier.testTag("upcoming-list"), minCellWidth = 174.dp, gap = 8.dp) {
        if (days.isEmpty()) {
            if (hasPotentialRings && page == null && loading) {
                fullRow { Box(Modifier.fillMaxWidth().padding(top = 32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
            } else {
                fullRow { EmptyCollectionState("No upcoming alarms", Icons.AutoMirrored.Outlined.EventNote, "Manage alarms", onAlarms) }
            }
        }
        for (day in days) {
            fullRow(key = "upcoming-day:${day.date}", contentType = "day") {
                val format = if (day.date.year == today.year) dateFormat else extendedDateFormat
                UpcomingDayHeading(day.date, day.date.format(format))
            }
            for (group in day.groups) {
                val key = groupKey(day.date, group.alarmId)
                val expanded = group.count > 1 && key in expandedKeys
                fullRow(key = key, contentType = "group") {
                    UpcomingGroup(
                        group = group,
                        zone = zone,
                        preferences = state.preferences,
                        modifier = Modifier.testTag(key),
                        expanded = expanded,
                        alarm = alarms[group.alarmId],
                        onEdit = onEdit,
                        onExpand = {
                            expandedKeys = if (expanded) expandedKeys - key else expandedKeys + key
                        },
                    )
                }
                if (expanded) {
                    val rings = expandedRings[key]
                    if (rings == null) {
                        fullRow(key = "loading:$key", contentType = "loading") {
                            LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
                        }
                    } else {
                        val additional = rings.filter { it.key != group.first.key && it.at > now }
                        items(additional, key = { "$key:${it.key}" }, contentType = { "ring" }) { ring ->
                            UpcomingRingRow(ring, zone, state.preferences, Modifier.testTag("upcoming-ring:${day.date}:${group.alarmId}:${ring.at.toEpochMilli()}"))
                        }
                    }
                }
            }
        }
        if (hasPotentialRings && page?.nextDate != null) {
            fullRow(key = "upcoming-more", contentType = "more") {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    TextButton(onClick = { dayCount += UPCOMING_PAGE_DAYS }, enabled = !loading) { Text("Show more days") }
                }
            }
        }
    }
}

private fun groupKey(day: LocalDate, alarmId: String): String = "upcoming-group:$day:$alarmId"

@Composable
private fun UpcomingDayHeading(day: LocalDate, label: String) {
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 2.dp).testTag("upcoming-day:$day").semantics { heading() },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        HorizontalDivider(Modifier.weight(1f))
    }
}

@Composable
private fun UpcomingGroup(
    group: UpcomingAlarmGroup,
    zone: ZoneId,
    preferences: Map<String, String>,
    modifier: Modifier,
    expanded: Boolean,
    alarm: Alarm?,
    onEdit: (Alarm) -> Unit,
    onExpand: () -> Unit,
) {
    val wide = LocalWideLayout.current
    Card(modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                contentAlignment = Alignment.CenterStart,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    .clickable(enabled = alarm != null, onClickLabel = "Edit ${group.label}", role = Role.Button) { alarm?.let(onEdit) }
                    .padding(horizontal = 16.dp, vertical = if (wide) 8.dp else 14.dp),
            ) {
                val timeLabel = time(group.first.at.atZone(zone).toLocalTime(), preferences)
                val description = group.first.detail?.let { "$timeLabel · $it" } ?: timeLabel
                val title = @Composable {
                    Text(group.label, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                val subtitle = @Composable {
                    Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    if (wide && maxWidth >= 328.dp) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            Box(Modifier.weight(1f)) { title() }
                            Box(Modifier.widthIn(max = this@BoxWithConstraints.maxWidth * .52f)) { subtitle() }
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) { title(); subtitle() }
                    }
                }
            }
            if (group.count > 1) {
                TextButton(
                    onClick = onExpand,
                    modifier = Modifier.padding(end = 8.dp).semantics {
                        contentDescription = if (expanded) "Collapse ${group.label}" else "Expand ${group.label}"
                        stateDescription = if (expanded) "Expanded" else "Collapsed"
                    },
                    contentPadding = PaddingValues(horizontal = 8.dp),
                ) {
                    Text("${group.count} rings", style = MaterialTheme.typography.labelMedium)
                    Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null, Modifier.size(20.dp))
                }
            }
        }
    }
}

@Composable
private fun UpcomingRingRow(ring: UpcomingRing, zone: ZoneId, preferences: Map<String, String>, modifier: Modifier) {
    Surface(modifier.fillMaxWidth().padding(start = 16.dp), shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(time(ring.at.atZone(zone).toLocalTime(), preferences), style = MaterialTheme.typography.bodyMedium)
            ring.detail?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}
