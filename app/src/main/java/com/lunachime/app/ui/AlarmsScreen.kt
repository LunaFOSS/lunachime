package com.lunachime.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lunachime.app.data.AlarmSort
import com.lunachime.app.data.nextAlarmOccurrence
import com.lunachime.app.data.pinnedAlarmIds
import com.lunachime.app.runtime.RuntimeState
import com.lunachime.core.*
import java.text.Collator
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

@Composable
internal fun AlarmsScreen(
    state: AppState,
    runtime: RuntimeState,
    now: Instant,
    onEdit: (Alarm) -> Unit,
    onNew: () -> Unit,
    onUpcoming: () -> Unit,
    onToggle: (Alarm, Boolean) -> Unit,
    onAction: (Alarm, AlarmAction) -> Unit,
    onPreferences: (Map<String, String>) -> Unit,
) {
    var filter by rememberSaveable { mutableStateOf("all") }
    val sort = AlarmSort.entries.firstOrNull { it.name == state.preferences["alarmSort"] } ?: AlarmSort.LIST_ORDER
    val locale = LocalConfiguration.current.locales[0]
    val zone = ZoneId.systemDefault()
    var next by remember { mutableStateOf<Pair<String, UpcomingRing>?>(null) }
    LaunchedEffect(state.alarms, state.profiles, state.groups, state.alarmDefaults, state.skips, runtime.sessions, runtime.delivered, runtime.usedOnceAlarmIds, now) {
        next = withContext(Dispatchers.Default) { nextUpcomingAlarm(state, runtime, now) }
    }
    LaunchedEffect(state.groups) { if (filter !in listOf("all", "enabled", "disabled") && state.groups.none { it.id == filter }) filter = "all" }
    val filtered = remember(state.alarms, filter) {
        state.alarms.filter { alarm ->
            when (filter) {
                "all" -> true
                "enabled" -> alarm.enabled
                "disabled" -> !alarm.enabled
                else -> alarm.groupId == filter
            }
        }
    }
    val pinOrder = remember(state.alarms, state.preferences) {
        state.pinnedAlarmIds().withIndex().associate { (index, id) -> id to index }
    }
    val nextTimes by produceState(
        emptyMap<String, Instant>(), sort, filtered, pinOrder, state.skips, runtime.delivered, runtime.usedOnceAlarmIds, now, zone,
    ) {
        value = if (sort == AlarmSort.NEXT_RING || sort == AlarmSort.TIME_OF_DAY) {
            withContext(Dispatchers.Default) {
                buildMap {
                    for (alarm in filtered) {
                        ensureActive()
                        if (alarm.id in pinOrder) continue
                        if (sort == AlarmSort.TIME_OF_DAY && alarm.schedule.type != ScheduleType.CRON) continue
                        nextAlarmOccurrence(alarm, state.skips, runtime, now)?.let { put(alarm.id, it.at) }
                    }
                }
            }
        } else emptyMap()
    }
    val sorted = remember(filtered, pinOrder, sort, nextTimes, zone, locale) {
        val (pinned, unpinned) = filtered.partition { it.id in pinOrder }
        pinned.sortedBy { pinOrder.getValue(it.id) } + when (sort) {
            AlarmSort.LIST_ORDER -> unpinned
            AlarmSort.NEXT_RING -> unpinned.sortedWith(compareBy(nullsLast<Instant>()) { nextTimes[it.id] })
            AlarmSort.TIME_OF_DAY -> unpinned.sortedWith(compareBy(nullsLast<LocalTime>()) { alarm ->
                alarm.displayTime(nextTimes[alarm.id], zone)
            })
            AlarmSort.NAME_ASCENDING, AlarmSort.NAME_DESCENDING -> {
                val collator = Collator.getInstance(locale).apply { strength = Collator.PRIMARY }
                val byName = compareBy<Alarm, String>(collator) { it.label }
                unpinned.sortedWith(if (sort == AlarmSort.NAME_ASCENDING) byName else byName.reversed())
            }
        }
    }
    val wide = LocalWideLayout.current
    val filters = @Composable {
        AlarmFilters(state, filter, { filter = it }, sort) { onPreferences(mapOf("alarmSort" to it.name)) }
    }
    CollectionGrid(minCellWidth = 252.dp, hasFab = state.alarms.isNotEmpty()) {
        if (state.alarms.isEmpty()) {
            fullRow {
                val currentTime = @Composable {
                    Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(20.dp),
                        modifier = Modifier.fillMaxWidth().heightIn(min = if (wide) LocalWideCardHeight.current else 0.dp)) {
                        Column(Modifier.padding(if (wide) 16.dp else 22.dp), verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically)) {
                            Text("Current time", style = MaterialTheme.typography.labelMedium)
                            Text(clock(now, state.preferences), fontWeight = FontWeight.Light, maxLines = 1,
                                autoSize = TextAutoSize.StepBased(minFontSize = 20.sp, maxFontSize = 40.sp))
                            Text(now.atZone(zone).format(DateTimeFormatter.ofPattern("EEEE, MMMM d")), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                val empty = @Composable {
                    EmptyCollectionState("No alarms", Icons.Outlined.Alarm, "New alarm", onNew, minHeight = 352.dp)
                }
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    if (wide && maxWidth >= 408.dp * LocalDensity.current.fontScale) {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Box(Modifier.weight(.42f)) { currentTime() }
                            Box(Modifier.weight(.58f)) { empty() }
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (!wide) currentTime()
                            empty()
                        }
                    }
                }
            }
        } else {
            fullRow {
                val upcoming = next
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    if (wide && upcoming != null && maxWidth >= 504.dp * LocalDensity.current.fontScale) {
                        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.width((this@BoxWithConstraints.maxWidth * .41f).coerceIn(224.dp, 380.dp))) {
                                NextAlarm(upcoming, now, state.preferences, onUpcoming)
                            }
                            Box(Modifier.weight(1f)) { filters() }
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(if (wide) 4.dp else 12.dp)) {
                            if (upcoming != null) NextAlarm(upcoming, now, state.preferences, onUpcoming)
                            filters()
                        }
                    }
                }
            }
        }
        items(sorted, key = { it.id }, span = { GridItemSpan(if (sorted.size == 1) maxLineSpan else 1) }) { alarm ->
            AlarmCard(
                alarm, state, runtime, now,
                pinned = alarm.id in pinOrder,
                onEdit = { onEdit(alarm) },
                onToggle = { onToggle(alarm, it) },
                onAction = { onAction(alarm, it) },
            )
        }
        if (filtered.isEmpty() && state.alarms.isNotEmpty()) fullRow {
            EmptyCollectionState("No alarms in this view", Icons.Outlined.FilterList, "Show all alarms", { filter = "all" }, minHeight = 352.dp)
        }
    }
}

@Composable
private fun NextAlarm(
    upcoming: Pair<String, UpcomingRing>,
    now: Instant,
    preferences: Map<String, String>,
    onClick: () -> Unit,
) {
    val (label, ring) = upcoming
    val wide = LocalWideLayout.current
    val detail = ring.detail?.let { "$label · $it" } ?: label
    Surface(onClick = onClick, color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.padding(horizontal = if (wide) 14.dp else 18.dp, vertical = if (wide) 8.dp else 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val time = clock(ring.at, preferences)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (wide) 2.dp else 4.dp)) {
                Text("Next alarm · ${relative(ring.at, now)}", style = MaterialTheme.typography.labelMedium)
                if (!wide) Text(time, fontSize = 36.sp, fontWeight = FontWeight.Light)
                Text(if (wide) "$time · $detail" else detail, maxLines = if (wide) 1 else 2, overflow = TextOverflow.Ellipsis,
                    style = if (wide) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge)
            }
            Icon(Icons.Outlined.ChevronRight, null)
        }
    }
}

@Composable
private fun AlarmFilters(
    state: AppState,
    filter: String,
    onFilter: (String) -> Unit,
    sort: AlarmSort,
    onSort: (AlarmSort) -> Unit,
) {
    val options = remember(state.alarms.size, state.groups) {
        listOf("all" to "All (${state.alarms.size})", "enabled" to "Enabled", "disabled" to "Disabled") +
            state.groups.map { it.id to it.name }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = LocalWideLayout.current && (maxWidth < 360.dp * LocalDensity.current.fontScale || state.groups.isNotEmpty())
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (compact) {
                var expanded by remember { mutableStateOf(false) }
                Box(Modifier.weight(1f, fill = false)) {
                    val name = options.firstOrNull { it.first == filter }?.second ?: options.first().second
                    AssistChip(
                        onClick = { expanded = true },
                        label = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        trailingIcon = { Icon(Icons.Outlined.ArrowDropDown, "Filter alarms") },
                    )
                    DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                        for ((id, label) in options) {
                            DropdownMenuItem(
                                text = { Text(label) },
                                trailingIcon = if (filter == id) ({ Icon(Icons.Outlined.Check, "Selected") }) else null,
                                onClick = { expanded = false; onFilter(id) },
                            )
                        }
                    }
                }
            } else {
                LazyRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(options) { (id, label) ->
                        FilterChip(filter == id, onClick = { onFilter(id) }, label = { Text(label) })
                    }
                }
            }
            AlarmSortMenu(sort, onSort)
        }
    }
}

@Composable
private fun AlarmSortMenu(selected: AlarmSort, onSelect: (AlarmSort) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        AssistChip(
            onClick = { expanded = true },
            label = { Text("Sort") },
            leadingIcon = { Icon(Icons.AutoMirrored.Outlined.Sort, null, Modifier.size(18.dp)) },
            modifier = Modifier.semantics { stateDescription = selected.label },
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            for (sort in AlarmSort.entries) {
                DropdownMenuItem(
                    text = { Text(sort.label) },
                    onClick = {
                        expanded = false
                        if (sort != selected) onSelect(sort)
                    },
                    trailingIcon = if (sort == selected) ({ Icon(Icons.Outlined.Check, "Selected") }) else null,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AlarmCard(
    alarm: Alarm,
    state: AppState,
    runtime: RuntimeState,
    now: Instant,
    pinned: Boolean,
    onEdit: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onAction: (AlarmAction) -> Unit,
) {
    val next = remember(alarm, state.skips, runtime.delivered, runtime.usedOnceAlarmIds, now) {
        nextAlarmOccurrence(alarm, state.skips, runtime, now)
    }
    val sessionLocked = runtime.sessions.any { it.alarmId == alarm.id && !it.preview }
    val hasSkips = state.skips.any { it.alarmId == alarm.id }
    val effective = state.effectiveProfile(alarm)
    val profile = effective.profile
    val source = when {
        profile != null -> "${if (effective.fromGroup) "Group profile" else "Profile"} · ${profile.name}"
        alarm.overrides.isNotEmpty() -> "Individual settings"
        else -> "Default settings"
    }
    val profileDeviation = profile?.let {
        profileDeviationLabel(alarm.overrides, Settings.resolve(it.settings, defaultSettings = state.alarmDefaults))
    }
    val lock = sessionLocked || !Protection.checkModification(state, alarm, now).allowed
    val displayTime = alarm.displayTime(next?.at, ZoneId.systemDefault())?.let { time(it, state.preferences) }
        ?: if (alarm.schedule.type == ScheduleType.CRON) "Cron" else "Timer"
    val wide = LocalWideLayout.current
    val timeContent: @Composable () -> Unit = {
        Text(displayTime, autoSize = TextAutoSize.StepBased(minFontSize = 18.sp, maxFontSize = if (wide) 32.sp else 36.sp), fontWeight = FontWeight.Light, maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = if (alarm.enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Card(onClick = onEdit, shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(horizontal = if (wide) 14.dp else 18.dp, vertical = if (wide) 8.dp else 18.dp)) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val compact = maxWidth < (if (wide) 220.dp else 300.dp) * LocalDensity.current.fontScale
                Column {
                    if (compact) timeContent()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            if (!compact) timeContent()
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (pinned) Icon(Icons.Outlined.PushPin, "Pinned", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                                Text(alarm.label, style = MaterialTheme.typography.titleMedium)
                            }
                        }
                        if (lock) Icon(Icons.Outlined.Lock, "Protected", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                        Switch(checked = alarm.enabled, onCheckedChange = onToggle, enabled = !lock, modifier = Modifier.padding(start = 8.dp))
                        AlarmActionsMenu(locked = lock, hasNextRing = next != null, pinned = pinned, onAction = onAction)
                    }
                }
            }
            Spacer(Modifier.height(if (wide) 5.dp else 10.dp))
            AlarmScheduleDescription(alarm.schedule, state.preferences)
            Spacer(Modifier.height(if (wide) 5.dp else 10.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(if (effective.profile != null) Icons.Outlined.Tune else Icons.Outlined.Settings, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                    Text(source, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, maxLines = 2)
                    profileDeviation?.let { ProfileDeviationBadge(it) }
                }
            }
            if (next != null || hasSkips) {
                Spacer(Modifier.height(if (wide) 6.dp else 12.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .5f))
                if (!wide) Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (!alarm.enabled) "Off" else next?.let { "Next: ${dateTime(it.at, state.preferences)}" } ?: "No upcoming occurrence", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    if (hasSkips) Icon(Icons.Outlined.EventBusy, "Has skips", Modifier.size(17.dp), tint = MaterialTheme.colorScheme.primary)
                    if (alarm.enabled && next != null) TextButton(onClick = { onAction(AlarmAction.SKIP_NEXT) }) { Text("Skip next") }
                }
            }
        }
    }
}

private fun Alarm.displayTime(next: Instant?, zone: ZoneId): LocalTime? = when (schedule.type) {
    ScheduleType.COUNTDOWN -> schedule.countdownAt?.atZone(zone)?.toLocalTime()
    ScheduleType.CRON -> next?.atZone(zone)?.toLocalTime()
    else -> schedule.time
}

@Composable
private fun AlarmScheduleDescription(schedule: Schedule, preferences: Map<String, String>) {
    val icon = when (schedule.type) {
        ScheduleType.ONCE -> Icons.Outlined.Event
        ScheduleType.DAILY -> Icons.Outlined.Repeat
        ScheduleType.WEEKLY -> Icons.Outlined.EventRepeat
        ScheduleType.DATES -> Icons.Outlined.CalendarMonth
        ScheduleType.INTERVAL -> Icons.Outlined.Update
        ScheduleType.COUNTDOWN -> Icons.Outlined.Timer
        ScheduleType.CRON -> Icons.Outlined.Code
    }
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(icon, if (schedule.type == ScheduleType.WEEKLY) "Weekly" else null, Modifier.padding(top = 2.dp).size(16.dp), tint = color)
        Text(scheduleDescription(schedule, preferences), color = color, style = MaterialTheme.typography.bodyMedium)
    }
}

private fun relative(at: Instant, now: Instant): String {
    val minutes = Duration.between(now, at).toMinutes().coerceAtLeast(0)
    return when { minutes == 0L -> "in <1 min"; minutes < 60 -> "in ${minutes}m"; minutes < 1440 -> "in ${minutes / 60}h ${minutes % 60}m"; else -> "in ${minutes / 1440}d ${(minutes % 1440) / 60}h" }
}
@Composable
private fun scheduleDescription(s: Schedule, prefs: Map<String, String>): String {
    val days = s.days.sortedBy { it.value }.joinToString(" ") { it.name.take(3).lowercase().replaceFirstChar(Char::uppercase) }
    val cadence = if (s.everyNDays > 1) " · every ${s.everyNDays} days" else ""
    val zone = if (s.zoneId.isNotBlank()) " · ${s.zoneId}" else ""
    return when(s.type) {
        ScheduleType.ONCE -> s.oneTimeDate.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
        ScheduleType.DAILY -> "Daily$cadence"
        ScheduleType.WEEKLY -> if (s.everyNWeeks == 1) days else "$days · every ${s.everyNWeeks} weeks"
        ScheduleType.DATES -> "${s.dates.size} specific dates"
        ScheduleType.INTERVAL -> "Every ${s.intervalMinutes} min · ${time(s.time, prefs)}–${time(s.endTime, prefs)}\n$days$cadence"
        ScheduleType.COUNTDOWN -> "Countdown"
        ScheduleType.CRON -> "Cron · ${s.cronSummary()}"
    } + zone
}
