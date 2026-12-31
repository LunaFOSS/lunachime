package com.lunachime.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lunachime.app.data.AppRepository
import com.lunachime.app.data.crossesOccurrence
import com.lunachime.app.runtime.AlarmRuntime
import com.lunachime.app.runtime.NotificationType
import com.lunachime.app.runtime.RuntimeState
import com.lunachime.app.AlarmActivity
import com.lunachime.app.MainActivity
import com.lunachime.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.*

private enum class ClockSection(val label: String) {
    TIMERS("Timers"), STOPWATCH("Stopwatch"), WORLD_CLOCK("World clock")
}

private enum class AgendaSection(val label: String) {
    UPCOMING("Upcoming"), SKIPS("Skips"), HISTORY("History"), REMINDERS("Reminders")
}

private enum class Editor { ALARM, PROFILE, TIMER, DEFAULTS, LICENSES }

private val GroupEditorSaver = listSaver<AlarmGroup?, String>(
    save = { group -> group?.let { listOf(it.id, it.name, it.profileId.orEmpty()) }.orEmpty() },
    restore = { saved -> saved.takeIf { it.isNotEmpty() }?.let { AlarmGroup(id = it[0], name = it[1], profileId = it[2].ifEmpty { null }) } },
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LunaChimeApp(
    repository: AppRepository,
    startupError: String? = null,
    launchAction: String? = null,
) {
    val state by repository.state.collectAsStateWithLifecycle()
    val runtime by repository.runtime.collectAsStateWithLifecycle()
    val loadError by repository.loadError.collectAsStateWithLifecycle()
    val lockedAlarmIds = runtime.sessions.filterNot { it.preview }.map { it.alarmId }.toSet()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snack = remember { SnackbarHostState() }
    var tab by rememberSaveable {
        mutableStateOf(when (launchAction) {
            MainActivity.SHOW_TIMERS, MainActivity.SHOW_STOPWATCH -> MainTab.TIMERS
            MainActivity.SHOW_ALARM_HISTORY, MainActivity.SHOW_UPCOMING, MainActivity.SHOW_REMINDERS -> MainTab.AGENDA
            else -> MainTab.ALARMS
        })
    }
    var agendaSection by rememberSaveable {
        mutableStateOf(when (launchAction) {
            MainActivity.SHOW_REMINDERS -> AgendaSection.REMINDERS
            MainActivity.SHOW_ALARM_HISTORY -> AgendaSection.HISTORY
            else -> AgendaSection.UPCOMING
        })
    }
    var clockSection by rememberSaveable {
        mutableStateOf(if (launchAction == MainActivity.SHOW_STOPWATCH) ClockSection.STOPWATCH else ClockSection.TIMERS)
    }
    var seenMissedKey by rememberSaveable { mutableStateOf<String?>(null) }
    var settingsQuery by rememberSaveable { mutableStateOf("") }
    var settingsPage by rememberSaveable { mutableStateOf<SettingsPage?>(null) }
    var profilesSection by rememberSaveable { mutableStateOf(ProfilesSection.PROFILES) }
    var editor by rememberSaveable { mutableStateOf<Editor?>(null) }
    var editorId by rememberSaveable { mutableStateOf("") }
    var newAlarm by remember { mutableStateOf<Alarm?>(null) }
    var newProfile by remember { mutableStateOf<AlarmProfile?>(null) }
    var groupEditor by rememberSaveable(stateSaver = GroupEditorSaver) { mutableStateOf<AlarmGroup?>(null) }
    var groupError by remember { mutableStateOf<String?>(null) }
    var showAlarmDefaultsWarning by rememberSaveable { mutableStateOf(false) }
    var confirmation by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    var managingAlarmId by rememberSaveable { mutableStateOf<String?>(null) }
    var addingRingForId by rememberSaveable { mutableStateOf<String?>(null) }
    var adjustingAlarmId by rememberSaveable { mutableStateOf<String?>(null) }
    var adjustingAt by rememberSaveable { mutableStateOf<String?>(null) }
    var quickAdjustTo by rememberSaveable { mutableStateOf<String?>(null) }
    var now by remember { mutableStateOf(Instant.now()) }
    LaunchedEffect(Unit) { while (true) { now = Instant.now(); delay(15_000 - Math.floorMod(System.currentTimeMillis(), 15_000L)) } }
    fun perform(success: String = "", work: () -> Result<Unit>) {
        scope.launch {
            val result = withContext(Dispatchers.IO) { work() }
            if (result.isFailure) snack.showSnackbar(result.exceptionOrNull()?.message ?: "Could not complete action")
            else if (success.isNotBlank()) snack.showSnackbar(success)
        }
    }
    fun adjustOccurrence(alarm: Alarm, current: Instant, target: Instant?) {
        if (target != null && !crossesOccurrence(alarm, state.skips, current, target)) {
            perform { repository.adjustNextOccurrence(alarm.id, current, target, allowCrossing = false) }
        } else {
            adjustingAlarmId = alarm.id
            adjustingAt = current.toString()
            quickAdjustTo = target?.toString()
        }
    }
    fun closeAdjustment() {
        adjustingAlarmId = null
        adjustingAt = null
        quickAdjustTo = null
    }
    fun edit(alarm: Alarm) {
        newAlarm = alarm
        editorId = alarm.id
        editor = Editor.ALARM
    }
    fun createAlarm() {
        edit(Alarm(schedule = Schedule.forNewAlarm(Instant.now(), ZoneId.systemDefault())))
    }
    fun edit(profile: AlarmProfile) {
        newProfile = profile
        editorId = profile.id
        editor = Editor.PROFILE
    }
    fun editTimer(timer: CountdownTimer? = null) {
        editorId = timer?.id.orEmpty()
        editor = Editor.TIMER
    }
    fun previewAlarm(alarm: Alarm) {
        perform { runCatching { AlarmRuntime.preview(context, alarm) } }
    }
    fun saveEditor(failure: String, save: () -> Result<Unit>) {
        scope.launch {
            val result = withContext(Dispatchers.IO) { save() }
            if (result.isSuccess) editor = null
            else snack.showSnackbar(result.exceptionOrNull()?.message ?: failure)
        }
    }
    LunaChimeTheme(state.preferences) {
        WindowLayout {
            when (editor) {
                Editor.LICENSES -> Box(Modifier.safeDrawingPadding()) { LunaLicenses { editor = null } }
                Editor.ALARM -> {
                    val alarm = state.alarms.find { it.id == editorId } ?: newAlarm ?: remember(editorId) {
                        Alarm(id = editorId, schedule = Schedule.forNewAlarm(Instant.now(), ZoneId.systemDefault()))
                    }
                    Box {
                        AlarmEditor(alarm, state, lockedAlarmIds = lockedAlarmIds, onSave = { changed ->
                            saveEditor("Cannot save alarm") { repository.saveAlarm(changed) }
                        }, onCancel = { editor = null }, onTest = ::previewAlarm)
                        SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).padding(bottom = 32.dp))
                    }
                }
                Editor.PROFILE -> {
                    val profile = state.profiles.find { it.id == editorId } ?: newProfile ?: AlarmProfile(id = editorId)
                    Box {
                        ProfileEditor(profile, state = state, lockedAlarmIds = lockedAlarmIds, onSave = { changed ->
                            saveEditor("Cannot save profile") { repository.saveProfile(changed) }
                        }, onCancel = { editor = null }, onTest = { draft ->
                            previewAlarm(Alarm(label = draft.name, useGroupProfile = false, overrides = draft.settings))
                        })
                        SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).padding(bottom = 32.dp))
                    }
                }
                Editor.DEFAULTS -> {
                    Box {
                        AlarmDefaultsEditor(
                            defaults = state.alarmDefaults,
                            onSave = { defaults ->
                                saveEditor("Cannot save alarm defaults") { repository.saveAlarmDefaults(defaults) }
                            },
                            onCancel = { editor = null },
                            onTest = { defaults ->
                                val values = Settings.resolve(overrides = defaults).flattened()
                                previewAlarm(Alarm(label = "Alarm defaults", useGroupProfile = false, overrides = values))
                            },
                        )
                        SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).padding(bottom = 32.dp))
                    }
                }
                Editor.TIMER -> {
                    val timer = runtime.timers.find { it.id == editorId }
                    if (editorId.isNotEmpty() && timer == null) {
                        LaunchedEffect(editorId) { editor = null }
                    } else {
                        TimerEditor(
                            timer = timer,
                            onSave = { label, duration, start ->
                                withContext(Dispatchers.IO) { repository.saveTimer(label, duration, timer?.id, start) }
                            },
                            onCancel = { editor = null },
                        )
                    }
                }
                null -> MainScaffold(
                    tab = tab,
                    onTab = { tab = it; settingsPage = null; settingsQuery = "" },
                    title = when (tab) {
                        MainTab.SETTINGS -> settingsPage?.title ?: tab.label
                        MainTab.TIMERS -> clockSection.label
                        MainTab.AGENDA -> if (agendaSection == AgendaSection.REMINDERS) "Reminders" else tab.label
                        else -> tab.label
                    },
                    onBack = if (tab == MainTab.SETTINGS && settingsPage != null) ({ settingsPage = null }) else null,
                    create = when (tab) {
                        MainTab.ALARMS -> if (state.alarms.isEmpty()) null else CreateAction("New alarm", ::createAlarm)
                        MainTab.TIMERS -> if (clockSection == ClockSection.TIMERS && runtime.timers.isNotEmpty()) {
                            CreateAction("New timer") { editTimer() }
                        } else null
                        MainTab.PROFILES -> if (profilesSection.isEmpty(state)) null else CreateAction(profilesSection.createLabel) {
                            when (profilesSection) {
                                ProfilesSection.PROFILES -> edit(AlarmProfile())
                                ProfilesSection.GROUPS -> {
                                    groupEditor = AlarmGroup()
                                    groupError = null
                                }
                            }
                        }
                        else -> null
                    },
                    sections = when (tab) {
                        MainTab.AGENDA -> ({ SectionTabs(AgendaSection.entries, agendaSection, { it.label }) { agendaSection = it } })
                        MainTab.TIMERS -> ({ SectionTabs(ClockSection.entries, clockSection, { it.label }) { clockSection = it } })
                        MainTab.PROFILES -> ({ SectionTabs(ProfilesSection.entries, profilesSection, { it.title }) { profilesSection = it } })
                        else -> null
                    },
                    snack = snack,
                    notices = {
                        val error = loadError ?: runtime.schedulingError ?: startupError
                        if (error != null) Surface(color = MaterialTheme.colorScheme.errorContainer) {
                            Text(error, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                                style = MaterialTheme.typography.bodyMedium)
                        }
                        val latestMissed = runtime.pendingMissedNotices.lastOrNull()
                            ?.takeIf { NotificationType.MISSED_ALARMS.enabled(state.preferences) }
                        if (latestMissed != null && latestMissed.key != seenMissedKey && !(tab == MainTab.AGENDA && agendaSection == AgendaSection.HISTORY)) {
                            Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
                                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                    val count = runtime.pendingMissedNotices.size
                                    Text(if (count == 1) "Missed alarm · ${latestMissed.label}" else "$count missed alarms",
                                        modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    TextButton(onClick = {
                                        seenMissedKey = latestMissed.key
                                        settingsPage = null
                                        agendaSection = AgendaSection.HISTORY
                                        tab = MainTab.AGENDA
                                    }) { Text("History") }
                                    IconButton(onClick = { seenMissedKey = latestMissed.key }) { Icon(Icons.Outlined.Close, "Hide missed alarms") }
                                }
                            }
                        }
                        runtime.active?.let { active ->
                            Surface(onClick = { context.startActivity(AlarmActivity.intent(context, active)) }, color = MaterialTheme.colorScheme.primaryContainer) {
                                Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Icon(Icons.Outlined.AlarmOn, null)
                                    Text("${active.label} is ringing · Open alarm", modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    },
                ) {
                    when (tab) {
                        MainTab.ALARMS -> AlarmsScreen(
                            state, runtime, now, onEdit = { edit(it) }, onNew = ::createAlarm,
                            onUpcoming = { agendaSection = AgendaSection.UPCOMING; tab = MainTab.AGENDA },
                            onToggle = { alarm, enabled -> perform { repository.toggleAlarm(alarm.id, enabled) } },
                            onAction = { alarm, action ->
                                when (action) {
                                    AlarmAction.MANAGE_RINGS -> managingAlarmId = alarm.id
                                    AlarmAction.SKIP_NEXT -> perform("Next ring skipped") { repository.skipNext(alarm.id) }
                                    AlarmAction.PIN -> perform { repository.setAlarmPinned(alarm.id, true) }
                                    AlarmAction.UNPIN -> perform { repository.setAlarmPinned(alarm.id, false) }
                                    AlarmAction.EDIT -> edit(alarm)
                                    AlarmAction.TEST -> previewAlarm(alarm)
                                    AlarmAction.DUPLICATE -> edit(alarm.copy(
                                        id = newId(), label = "${alarm.label} copy", enabled = false,
                                        occurrenceAdjustments = emptyList(), extraOccurrences = emptyList(), sequenceDelays = emptyList(),
                                    ))
                                    AlarmAction.DELETE -> confirmation = "Delete ${alarm.label}?" to { perform { repository.deleteAlarm(alarm.id) } }
                                }
                            },
                            onPreferences = { prefs -> perform { repository.updatePreferences(prefs) } },
                        )
                        MainTab.AGENDA -> AgendaScreen(
                            state, runtime, now, agendaSection,
                            onEdit = { edit(it) },
                            onAlarms = { tab = MainTab.ALARMS },
                            onClearSkips = { id -> perform { repository.clearSkips(id) } },
                            onClearHistory = { confirmation = "Clear alarm history?" to { perform { repository.clearHistory() } } },
                            reminders = { RemindersScreen(repository, state.preferences) },
                        )
                        MainTab.TIMERS -> when (clockSection) {
                            ClockSection.TIMERS -> TimersScreen(
                                runtime.timers, runtime.timerSchedulingError,
                                showAlertAccess = NotificationType.FINISHED_TIMERS.enabled(state.preferences),
                                onNew = { editTimer() },
                            ) { timer, action ->
                                when (action) {
                                    TimerAction.START -> perform { repository.startTimer(timer.id) }
                                    TimerAction.PAUSE -> perform { repository.pauseTimer(timer.id) }
                                    TimerAction.RESTART -> perform { repository.restartTimer(timer.id) }
                                    TimerAction.RESET -> perform { repository.resetTimer(timer.id) }
                                    TimerAction.EDIT -> editTimer(timer)
                                    TimerAction.DELETE -> confirmation = "Delete ${timer.displayLabel}?" to {
                                        perform { repository.deleteTimer(timer.id) }
                                    }
                                }
                            }
                            ClockSection.STOPWATCH -> StopwatchScreen(runtime.stopwatch) { action -> perform { repository.updateStopwatch(action) } }
                            ClockSection.WORLD_CLOCK -> WorldClockScreen(state.preferences) { zone, enabled -> perform { repository.setWorldClockZone(zone, enabled) } }
                        }
                        MainTab.PROFILES -> ProfilesScreen(
                            state, profilesSection,
                            onEdit = { edit(it) },
                            onDelete = { profile ->
                                confirmation = "Delete ${profile.name}? Alarms will keep their effective settings." to {
                                    perform { repository.deleteProfile(profile.id) }
                                }
                            },
                            onGroup = { groupEditor = it; groupError = null },
                            onDeleteGroup = { group ->
                                confirmation = "Delete group ${group.name}? Alarms will be kept." to {
                                    perform { repository.deleteGroup(group.id) }
                                }
                            },
                        )
                        MainTab.SETTINGS -> AppSettingsScreen(state.preferences, settingsPage, settingsQuery, { settingsQuery = it },
                            onPage = { settingsPage = it },
                            onAlarmDefaults = { showAlarmDefaultsWarning = true },
                            onPreferences = { prefs -> perform { repository.updatePreferences(prefs) } },
                            onNotification = { type, enabled -> perform { repository.setNotificationEnabled(type, enabled) } },
                            onLicenses = { editor = Editor.LICENSES }, repository = repository,
                            onMessage = { message -> scope.launch { snack.showSnackbar(message) } })
                    }
                }
            }
            if (editor == null) BackHandler(enabled = tab != MainTab.ALARMS) {
                when {
                    tab == MainTab.SETTINGS && settingsPage != null -> settingsPage = null
                    tab == MainTab.SETTINGS && settingsQuery.isNotEmpty() -> settingsQuery = ""
                    else -> tab = MainTab.ALARMS
                }
            }
            state.alarms.find { it.id == managingAlarmId }?.let { alarm ->
                AlarmRingChangesDialog(
                    alarm, state, runtime, now,
                    onDismiss = { managingAlarmId = null },
                    onAdd = {
                        managingAlarmId = null
                        addingRingForId = alarm.id
                    },
                    onMove = { from, to ->
                        managingAlarmId = null
                        adjustOccurrence(alarm, from, to)
                    },
                    onDelay = { from, minutes -> withContext(Dispatchers.IO) {
                        repository.delayNextSequence(alarm.id, from, minutes)
                    } },
                    onUndoDelay = { delay ->
                        managingAlarmId = null
                        perform("Sequence delay removed") { repository.clearSequenceDelay(alarm.id, delay) }
                    },
                    onSkip = { skip ->
                        managingAlarmId = null
                        when (skip) {
                            RingSkip.NEXT -> perform("Next ring skipped") { repository.skipNext(alarm.id) }
                            RingSkip.TOMORROW -> perform("Tomorrow skipped") { repository.skipTomorrow(alarm.id) }
                            RingSkip.SEQUENCE -> perform("Remaining sequence skipped") { repository.skipRemainder(alarm.id) }
                            RingSkip.CLEAR -> perform("Skips cleared") { repository.clearSkips(alarm.id) }
                        }
                    },
                    onRemove = { at ->
                        managingAlarmId = null
                        perform("Extra ring removed") { repository.removeExtraOccurrence(alarm.id, at) }
                    },
                    onRestore = { move ->
                        managingAlarmId = null
                        perform("Original ring restored") { repository.clearOccurrenceAdjustment(alarm.id, move.originalAt, move.targetAt) }
                    },
                )
            }
            state.alarms.find { it.id == addingRingForId }?.let { alarm ->
                OccurrenceEditor(
                    alarm, state.skips, current = null, now = now, use24Hour = use24Hour(state.preferences),
                    onDismiss = { addingRingForId = null },
                    onSave = { at, _ -> withContext(Dispatchers.IO) { repository.addExtraOccurrence(alarm.id, at) } },
                )
            }
            val adjustmentAlarm = state.alarms.find { it.id == adjustingAlarmId }
            val expectedAt = adjustingAt?.let(Instant::parse)
            if (adjustmentAlarm != null && expectedAt != null) {
                val target = quickAdjustTo?.let(Instant::parse)
                if (target == null) {
                    OccurrenceEditor(
                        adjustmentAlarm, state.skips, expectedAt, now, use24Hour(state.preferences),
                        onDismiss = ::closeAdjustment,
                        onSave = { at, crossing -> withContext(Dispatchers.IO) {
                            repository.adjustNextOccurrence(adjustmentAlarm.id, expectedAt, at, allowCrossing = crossing)
                        } },
                    )
                } else {
                    AlertDialog(
                        onDismissRequest = ::closeAdjustment,
                        title = { Text("Move next ring?") },
                        text = {
                            Text("Move ${adjustmentAlarm.label} to ${dateTime(target, state.preferences)}. Regular rings through that time will be skipped.",
                                Modifier.verticalScroll(rememberScrollState()))
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                closeAdjustment()
                                perform { repository.adjustNextOccurrence(adjustmentAlarm.id, expectedAt, target, allowCrossing = true) }
                            }) { Text("Adjust and skip") }
                        },
                        dismissButton = { TextButton(onClick = ::closeAdjustment) { Text("Cancel") } },
                    )
                }
            }
            if (showAlarmDefaultsWarning) {
                AlarmDefaultsWarning(
                    onContinue = {
                        showAlarmDefaultsWarning = false
                        editor = Editor.DEFAULTS
                    },
                    onNewProfile = {
                        showAlarmDefaultsWarning = false
                        tab = MainTab.PROFILES
                        profilesSection = ProfilesSection.PROFILES
                        edit(AlarmProfile())
                    },
                    onDismiss = { showAlarmDefaultsWarning = false },
                )
            }
            confirmation?.let { (message, action) -> AlertDialog(onDismissRequest = { confirmation = null }, title = { Text(message, Modifier.verticalScroll(rememberScrollState())) },
                confirmButton = { TextButton(onClick = { confirmation = null; action() }) { Text("Confirm") } },
                dismissButton = { TextButton(onClick = { confirmation = null }) { Text("Cancel") } }) }
            groupEditor?.let { group ->
                GroupDialog(group, state, groupError, onDismiss = { groupEditor = null }) { draft ->
                    scope.launch {
                        val result = withContext(Dispatchers.IO) { repository.saveGroup(draft) }
                        if (result.isSuccess) groupEditor = null
                        else groupError = result.exceptionOrNull()?.message ?: "Cannot save group"
                    }
                }
            }
        }
    }
}

@Composable
private fun AgendaScreen(
    state: AppState,
    runtime: RuntimeState,
    now: Instant,
    section: AgendaSection,
    onEdit: (Alarm) -> Unit,
    onAlarms: () -> Unit,
    onClearSkips: (String) -> Unit,
    onClearHistory: () -> Unit,
    reminders: @Composable () -> Unit,
) {
    when (section) {
        AgendaSection.UPCOMING -> UpcomingAgenda(state, runtime, now, onEdit, onAlarms)
        AgendaSection.HISTORY -> AlarmHistory(state.history, state.preferences, now, onAlarms, onClearHistory)
        AgendaSection.REMINDERS -> reminders()
        AgendaSection.SKIPS -> AlarmSkips(state, onAlarms, onClearSkips)
    }
}

@Composable
private fun AlarmSkips(state: AppState, onAlarms: () -> Unit, onClearSkips: (String) -> Unit) {
    CollectionGrid(gap = 10.dp) {
        if (state.skips.isEmpty()) {
            fullRow { EmptyCollectionState("No skips", Icons.Outlined.EventBusy, "Manage alarms", onAlarms) }
        }
        items(state.skips.groupBy { it.alarmId }.entries.toList(), key = { it.key }) { (id, skips) ->
            Card {
                Column(Modifier.fillMaxWidth().padding(18.dp)) {
                    Text(state.alarms.find { it.id == id }?.label ?: "Alarm", style = MaterialTheme.typography.titleMedium)
                    skips.forEach { skip ->
                        Text(
                            skipSummary(skip, state.preferences),
                            Modifier.padding(top = 6.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = { onClearSkips(id) }) { Text("Clear skips") }
                }
            }
        }
    }
}
