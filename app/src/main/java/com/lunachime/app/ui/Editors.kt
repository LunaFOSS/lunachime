package com.lunachime.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lunachime.app.data.futureRingError
import com.lunachime.app.data.withSavedAdjustments
import com.lunachime.core.*
import kotlinx.coroutines.delay
import java.time.*
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle

private enum class AlarmEditorPage { ALARM, SCHEDULE, SETTINGS }

private val AlarmDraftSaver = mapSaver(
    save = { alarm: Alarm ->
        mapOf(
            "id" to alarm.id, "label" to alarm.label, "message" to alarm.message, "enabled" to alarm.enabled,
            "group" to alarm.groupId, "profile" to alarm.profileId, "inherit" to alarm.useGroupProfile,
            "overrides" to HashMap(alarm.overrides), "type" to alarm.schedule.type.name,
            "time" to alarm.schedule.time.toString(), "endTime" to alarm.schedule.endTime.toString(),
            "days" to alarm.schedule.days.joinToString(",") { it.name }, "dates" to alarm.schedule.dates.joinToString(","),
            "interval" to alarm.schedule.intervalMinutes, "every" to alarm.schedule.everyNDays,
            "weeks" to alarm.schedule.everyNWeeks,
            "deleteAfterUse" to alarm.deleteAfterUse,
            "anchor" to alarm.schedule.anchorDate.toString(), "date" to alarm.schedule.oneTimeDate.toString(),
            "countdown" to alarm.schedule.countdownAt?.toString(), "zone" to alarm.schedule.zoneId,
            "start" to alarm.schedule.startDate?.toString(), "end" to alarm.schedule.endDate?.toString(),
            "cron" to alarm.schedule.cronExpression,
        )
    },
    restore = { saved ->
        @Suppress("UNCHECKED_CAST")
        Alarm(
            id = saved["id"] as String, label = saved["label"] as String, message = saved["message"] as String,
            enabled = saved["enabled"] as Boolean, groupId = saved["group"] as String?, profileId = saved["profile"] as String?,
            useGroupProfile = saved["inherit"] as Boolean, overrides = saved["overrides"] as Map<String, String>,
            deleteAfterUse = saved["deleteAfterUse"] as Boolean,
            schedule = Schedule(
                type = ScheduleType.valueOf(saved["type"] as String), time = LocalTime.parse(saved["time"] as String),
                endTime = LocalTime.parse(saved["endTime"] as String),
                days = (saved["days"] as String).split(',').filter { it.isNotEmpty() }.map { DayOfWeek.valueOf(it) }.toSet(),
                dates = (saved["dates"] as String).split(',').filter { it.isNotEmpty() }.map { LocalDate.parse(it) }.toSet(),
                intervalMinutes = saved["interval"] as Int, everyNDays = saved["every"] as Int,
                everyNWeeks = saved["weeks"] as Int,
                anchorDate = LocalDate.parse(saved["anchor"] as String), oneTimeDate = LocalDate.parse(saved["date"] as String),
                countdownAt = (saved["countdown"] as String?)?.let(Instant::parse), zoneId = saved["zone"] as String,
                startDate = (saved["start"] as String?)?.let(LocalDate::parse), endDate = (saved["end"] as String?)?.let(LocalDate::parse),
                cronExpression = saved["cron"] as String,
            ),
        )
    },
)

private val ProfileDraftSaver = mapSaver(
    save = { profile: AlarmProfile -> mapOf("id" to profile.id, "name" to profile.name, "settings" to HashMap(profile.settings)) },
    restore = { saved ->
        @Suppress("UNCHECKED_CAST")
        AlarmProfile(saved["id"] as String, saved["name"] as String, saved["settings"] as Map<String, String>)
    },
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AlarmEditor(
    alarm: Alarm,
    state: AppState,
    onSave: (Alarm) -> Unit,
    onCancel: () -> Unit,
    lockedAlarmIds: Set<String> = emptySet(),
    onTest: ((Alarm) -> Unit)? = null,
) {
    var draft by rememberSaveable(alarm.id, stateSaver = AlarmDraftSaver) { mutableStateOf(alarm) }
    var page by rememberSaveable(alarm.id) { mutableStateOf(AlarmEditorPage.ALARM) }
    var intervalInput by rememberSaveable(alarm.id) { mutableStateOf(alarm.schedule.intervalMinutes.toString()) }
    var everyInput by rememberSaveable(alarm.id) { mutableStateOf(alarm.schedule.everyNDays.toString()) }
    var countdownInput by rememberSaveable(alarm.id) { mutableStateOf("15") }
    var restartCountdown by rememberSaveable(alarm.id) { mutableStateOf(alarm.schedule.countdownAt == null) }
    var visualCronRows by rememberSaveable(alarm.id, stateSaver = CronVisualRowsSaver) { mutableStateOf(emptyList()) }
    var manualCron by rememberSaveable(alarm.id) {
        mutableStateOf(alarm.schedule.cronExpression.isNotBlank() && cronExpressionError(alarm.schedule.cronExpression) != null)
    }
    var error by rememberSaveable(alarm.id) { mutableStateOf<String?>(null) }
    val settingsNavigation = rememberSettingsEditorNavigation(alarm.id)
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var now by remember { mutableStateOf(Instant.now()) }
    LaunchedEffect(alarm.id) { while (true) { now = Instant.now(); delay(5_000) } }
    val savedAlarm = state.alarms.find { it.id == alarm.id }
    val protection = savedAlarm?.let { Protection.checkModification(state, it, now) }
    val sessionLocked = alarm.id in lockedAlarmIds
    val locked = protection?.allowed == false || sessionLocked
    val effectiveProfile = state.effectiveProfile(draft)
    val use24Hour = use24Hour(state.preferences)
    val locale = LocalConfiguration.current.locales[0]
    val visualCron = draft.schedule.type == ScheduleType.CRON && !manualCron
    val visualCronError = remember(visualCronRows) { visualCronFieldError(visualCronRows) }
    val editedSchedule = remember(draft.schedule, visualCron, visualCronRows) {
        if (visualCron && visualCronRows.isNotEmpty()) {
            draft.schedule.copy(cronExpression = visualCronRows.joinToString("\n") { row -> row.joinToString(" ") { it.trim() } })
        } else draft.schedule
    }
    fun goBack() {
        focus.clearFocus()
        keyboard?.hide()
        error = null
        when {
            page == AlarmEditorPage.ALARM -> onCancel()
            page == AlarmEditorPage.SETTINGS && settingsNavigation.back() -> Unit
            else -> page = AlarmEditorPage.ALARM
        }
    }
    BackHandler { goBack() }
    fun scheduleFormError(): String? {
        val minutes = countdownInput.toLongOrNull()
        return when {
            visualCron && visualCronError != null -> visualCronError
            draft.schedule.type == ScheduleType.INTERVAL && intervalInput.toIntOrNull() !in 1..1440 -> "Interval must be 1–1440 minutes"
            draft.schedule.type in setOf(ScheduleType.DAILY, ScheduleType.INTERVAL) && everyInput.toIntOrNull() !in 1..3650 -> "Day interval must be 1–3650 days"
            draft.schedule.type == ScheduleType.COUNTDOWN && restartCountdown && (minutes == null || minutes !in 1..525600) -> "Countdown must be 1–525600 minutes"
            else -> null
        }
    }
    fun preparedDraft(now: Instant): Alarm {
        val schedule = when {
            editedSchedule.type != ScheduleType.COUNTDOWN -> editedSchedule
            // Clock reconciliation may have moved the target while the editor was open.
            !restartCountdown -> editedSchedule.copy(countdownAt = savedAlarm?.schedule?.countdownAt ?: editedSchedule.countdownAt)
            else -> {
                val minutes = countdownInput.toLongOrNull()?.takeIf { it in 1..525600L }
                if (minutes == null) editedSchedule else editedSchedule.copy(countdownAt = now.plusSeconds(minutes * 60))
            }
        }
        return draft.copy(schedule = schedule).withSavedAdjustments(savedAlarm)
    }
    fun save() {
        focus.clearFocus()
        keyboard?.hide()
        if (locked) { error = if (sessionLocked) "This alarm is ringing, queued, or snoozed" else protection?.reason; return }
        val saveTime = Instant.ofEpochMilli(System.currentTimeMillis())
        val finalDraft = preparedDraft(saveTime)
        error = if (draft.label.isBlank()) "Give the alarm a name" else {
            scheduleFormError() ?: Recurrence.validate(finalDraft.schedule).firstOrNull()
                ?: Settings.validate(finalDraft.overrides).firstOrNull()
                ?: futureRingError(state, finalDraft, saveTime)
        }
        if (error == null) onSave(finalDraft)
    }
    fun testAlarm() {
        focus.clearFocus()
        keyboard?.hide()
        // Recheck against the saved alarm if the protection window began while this editor was open.
        val previewLocked = sessionLocked || savedAlarm?.let { !Protection.canModify(state, it, Instant.now()) } == true
        val preview = if (previewLocked) savedAlarm ?: return else draft
        val settings = state.resolve(preview)
        val mainValues = Settings.normalSpecs.associate { it.key to settings.string(it.key) }
        error = if (preview.label.isBlank()) "Give the alarm a name" else Settings.validate(mainValues).firstOrNull()
        if (error == null) onTest?.invoke(preview)
    }
    fun done() {
        focus.clearFocus()
        keyboard?.hide()
        error = if (locked) null else when (page) {
            AlarmEditorPage.SCHEDULE -> scheduleFormError() ?: Recurrence.validate(preparedDraft(Instant.now()).schedule).firstOrNull()
            AlarmEditorPage.SETTINGS -> settingsPageError(draft.overrides, settingsNavigation)
            AlarmEditorPage.ALARM -> null
        }
        if (error == null) {
            if (page == AlarmEditorPage.SCHEDULE && visualCron && !locked) {
                draft = draft.copy(schedule = editedSchedule)
                visualCronRows = emptyList()
            }
            goBack()
        }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    val title = when (page) {
                        AlarmEditorPage.SCHEDULE -> "Schedule"
                        AlarmEditorPage.SETTINGS -> settingsNavigation.title
                        AlarmEditorPage.ALARM -> if (savedAlarm == null) "New alarm" else "Edit alarm"
                    }
                    Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                navigationIcon = { IconButton(onClick = ::goBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") } },
                actions = {
                    TextButton(onClick = { if (page == AlarmEditorPage.ALARM) save() else done() }, enabled = !locked || page != AlarmEditorPage.ALARM) {
                        Text(when {
                            page == AlarmEditorPage.ALARM -> "Save"
                            page == AlarmEditorPage.SCHEDULE && visualCron && !locked -> "Apply"
                            else -> "Done"
                        }, fontWeight = FontWeight.SemiBold)
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding().widthIn(max = 900.dp)) {
            if (error != null) Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
                Text(error!!, Modifier.padding(horizontal = 20.dp, vertical = 12.dp), color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodyMedium)
            }
            if (locked) {
                EditorLockPanel(alarm.label, if (sessionLocked) "This alarm is ringing, queued, or snoozed" else protection?.reason.orEmpty(), if (sessionLocked) null else protection?.lockedUntil, use24Hour)
                if (page == AlarmEditorPage.ALARM && !sessionLocked && onTest != null) {
                    TestAlarmButton(::testAlarm, Modifier.padding(horizontal = 20.dp))
                }
            } else when (page) {
                AlarmEditorPage.SETTINGS -> SettingsEditor(
                    values = draft.overrides,
                    inherited = effectiveProfile.profile?.settings,
                    onChange = { draft = draft.copy(overrides = it); error = null },
                    modifier = Modifier.fillMaxSize(),
                    inheritedName = effectiveProfile.profile?.name.orEmpty(),
                    navigation = settingsNavigation,
                    defaultSettings = state.alarmDefaults,
                )
                AlarmEditorPage.SCHEDULE -> ScheduleEditor(
                    schedule = draft.schedule, onChange = { draft = draft.copy(schedule = it); error = null },
                    deleteAfterUse = draft.deleteAfterUse, onDeleteAfterUseChange = { draft = draft.copy(deleteAfterUse = it) },
                    interval = intervalInput,
                    onIntervalChange = { value ->
                        intervalInput = value
                        value.toIntOrNull()?.takeIf { it in 1..1440 }?.let {
                            draft = draft.copy(schedule = draft.schedule.copy(intervalMinutes = it))
                        }
                    },
                    every = everyInput,
                    onEveryChange = { value ->
                        everyInput = value
                        value.toIntOrNull()?.takeIf { it in 1..3650 }?.let {
                            draft = draft.copy(schedule = draft.schedule.copy(everyNDays = it))
                        }
                    },
                    countdown = countdownInput,
                    onCountdownChange = { value ->
                        countdownInput = value
                        restartCountdown = true
                        value.toLongOrNull()?.takeIf { it in 1..525600L }?.let {
                            draft = draft.copy(schedule = draft.schedule.copy(countdownAt = Instant.now().plusSeconds(it * 60)))
                        }
                    },
                    restartCountdown = restartCountdown, onRestartChange = { restartCountdown = it },
                    use24Hour = use24Hour,
                    cronEditor = {
                        CronExpressionsEditor(
                            schedule = editedSchedule,
                            manual = manualCron,
                            visualRows = visualCronRows,
                            visualFieldsError = visualCronError,
                            onVisualChange = { rows -> visualCronRows = rows; error = null },
                            onManualChange = { text -> draft = draft.copy(schedule = draft.schedule.copy(cronExpression = text)); error = null },
                            onModeChange = { manual ->
                                if (manual) draft = draft.copy(schedule = editedSchedule)
                                visualCronRows = emptyList()
                                manualCron = manual
                                error = null
                            },
                        )
                        if (visualCronError == null && remember(editedSchedule) { Recurrence.validate(editedSchedule).isEmpty() }) {
                            UpcomingPreview(draft.copy(schedule = editedSchedule, enabled = true).withSavedAdjustments(savedAlarm), state.skips, use24Hour, now)
                        }
                    },
                )
                AlarmEditorPage.ALARM -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                    Surface(onClick = { page = AlarmEditorPage.SCHEDULE }, color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text("Schedule", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.onPrimaryContainer)
                                Switch(draft.enabled, { draft = draft.copy(enabled = it) }, modifier = Modifier.semantics { contentDescription = "Alarm enabled" })
                                Icon(Icons.Outlined.ChevronRight, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(20.dp))
                            }
                            BoxWithConstraints(Modifier.fillMaxWidth()) {
                                val heading = when (draft.schedule.type) {
                                    ScheduleType.COUNTDOWN -> "Timer"
                                    ScheduleType.CRON -> "Cron"
                                    else -> formatTime(draft.schedule.time, use24Hour)
                                }
                                Text(heading, fontSize = if (maxWidth < 240.dp) 32.sp else 40.sp, fontWeight = FontWeight.Light, modifier = Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.onPrimaryContainer, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            val summarySchedule = if (visualCronError == null) editedSchedule else draft.schedule
                            Text(editorScheduleSummary(summarySchedule, use24Hour, locale), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        }
                    }
                    OutlinedTextField(draft.label, { draft = draft.copy(label = it); error = null }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
                    if (onTest != null) TestAlarmButton(::testAlarm)
                    EditorChoice("Group", draft.groupId ?: "", listOf("" to "Ungrouped") + state.groups.map { it.id to it.name }) { draft = draft.copy(groupId = it.ifEmpty { null }) }
                    EditorChoice(
                        "Profile", draft.profileId ?: if (draft.useGroupProfile) "@group" else "@none",
                        listOf("@group" to "Use group profile", "@none" to "No profile") + state.profiles.map { it.id to it.name },
                    ) { value -> draft = draft.copy(profileId = value.takeUnless { it.startsWith('@') }, useGroupProfile = value == "@group") }
                    val source = effectiveProfile.profile?.let { profile ->
                        "${if (effectiveProfile.fromGroup) "Group profile" else "Profile"} · ${profile.name}"
                    }.orEmpty()
                    val badge = effectiveProfile.profile?.let { profile ->
                        profileDeviationLabel(draft.overrides, Settings.resolve(profile.settings, defaultSettings = state.alarmDefaults))
                    }
                    EditorNavigationRow("Alarm settings", source, Icons.Outlined.Tune, badge) { page = AlarmEditorPage.SETTINGS }
                    OutlinedTextField(draft.message, { draft = draft.copy(message = it) }, Modifier.fillMaxWidth(), label = { Text("Message") }, minLines = 1, maxLines = 5)
                    if (!visualCron || visualCronError == null) {
                        UpcomingPreview(draft.copy(schedule = editedSchedule).withSavedAdjustments(savedAlarm), state.skips, use24Hour, now)
                    }
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProfileEditor(
    profile: AlarmProfile,
    onSave: (AlarmProfile) -> Unit,
    onCancel: () -> Unit,
    onTest: (AlarmProfile) -> Unit,
    state: AppState,
    lockedAlarmIds: Set<String> = emptySet(),
) {
    var draft by rememberSaveable(profile.id, stateSaver = ProfileDraftSaver) { mutableStateOf(profile) }
    var error by rememberSaveable(profile.id) { mutableStateOf<String?>(null) }
    val navigation = rememberSettingsEditorNavigation(profile.id)
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var now by remember { mutableStateOf(Instant.now()) }
    LaunchedEffect(profile.id) { while (true) { now = Instant.now(); delay(5_000) } }
    val lockedAlarm = state.alarms.firstOrNull { alarm ->
        state.effectiveProfile(alarm).profile?.id == profile.id &&
            (alarm.id in lockedAlarmIds || !Protection.canModify(state, alarm, now))
    }
    fun goBack() {
        focus.clearFocus()
        keyboard?.hide()
        error = null
        if (!navigation.back()) onCancel()
    }
    fun validate(): Boolean {
        focus.clearFocus()
        keyboard?.hide()
        error = if (draft.name.isBlank()) "Give the profile a name" else Settings.validate(draft.settings).firstOrNull()
        return error == null
    }
    fun done() {
        focus.clearFocus()
        keyboard?.hide()
        error = if (lockedAlarm == null) settingsPageError(draft.settings, navigation) else null
        if (error == null) navigation.back()
    }
    BackHandler { goBack() }
    Scaffold(topBar = {
        TopAppBar(
            title = {
                val title = when {
                    navigation.inDetail -> navigation.title
                    state.profiles.none { it.id == profile.id } -> "New profile"
                    else -> "Edit profile"
                }
                Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            },
            navigationIcon = { IconButton(onClick = ::goBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") } },
            actions = {
                TextButton(
                    onClick = {
                        if (navigation.inDetail) done() else if (lockedAlarm == null && validate()) onSave(draft)
                    },
                    enabled = lockedAlarm == null || navigation.inDetail,
                ) { Text(if (navigation.inDetail) "Done" else "Save", fontWeight = FontWeight.SemiBold) }
            },
        )
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding().widthIn(max = 900.dp)) {
            if (!navigation.inDetail) {
                OutlinedTextField(draft.name, { draft = draft.copy(name = it); error = null }, Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), label = { Text("Profile name") }, singleLine = true, enabled = lockedAlarm == null)
                TestAlarmButton(onClick = { if (validate()) onTest(draft) }, modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 8.dp))
            }
            if (error != null) Text(error!!, Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.error)
            if (lockedAlarm != null) EditorLockPanel(lockedAlarm.label, "A protected alarm uses this profile", if (lockedAlarm.id in lockedAlarmIds) null else Protection.checkModification(state, lockedAlarm, now).lockedUntil, use24Hour(state.preferences))
            else SettingsEditor(
                values = draft.settings,
                onChange = { draft = draft.copy(settings = it); error = null },
                modifier = Modifier.weight(1f),
                navigation = navigation,
                editingProfile = true,
                defaultSettings = state.alarmDefaults,
            )
        }
    }
}

@Composable
internal fun TestAlarmButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    FilledTonalButton(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        contentPadding = PaddingValues(14.dp),
    ) {
        Icon(Icons.Outlined.PlayArrow, null)
        Spacer(Modifier.width(8.dp))
        Text("Test alarm")
    }
}

private fun editorScheduleSummary(schedule: Schedule, use24Hour: Boolean, locale: java.util.Locale): String {
    val days = schedule.days.sortedBy { it.value }.joinToString(" · ") { it.getDisplayName(TextStyle.SHORT, locale) }.ifEmpty { "No days selected" }
    val summary = when (schedule.type) {
        ScheduleType.ONCE -> schedule.oneTimeDate.format(DateTimeFormatter.ofPattern("EEE, MMM d", locale))
        ScheduleType.DAILY -> if (schedule.everyNDays == 1) "Daily" else "Every ${schedule.everyNDays} days"
        ScheduleType.WEEKLY -> if (schedule.everyNWeeks == 1) days else "Every ${schedule.everyNWeeks} weeks · $days"
        ScheduleType.DATES -> "${schedule.dates.size} ${if (schedule.dates.size == 1) "date" else "dates"}"
        ScheduleType.INTERVAL -> "Every ${schedule.intervalMinutes} min · ${formatTime(schedule.time, use24Hour)}–${formatTime(schedule.endTime, use24Hour)}\n$days" + if (schedule.everyNDays > 1) " · every ${schedule.everyNDays} days" else ""
        ScheduleType.COUNTDOWN -> "Countdown"
        ScheduleType.CRON -> schedule.cronSummary()
    }
    return summary + if (schedule.zoneId.isNotBlank()) " · ${schedule.zoneId}" else ""
}

@Composable
internal fun EditorSectionLabel(text: String) { Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary) }

@Composable
private fun EditorLockPanel(label: String, reason: String, next: Instant?, use24Hour: Boolean) {
    Column(Modifier.fillMaxWidth().padding(28.dp), verticalArrangement = Arrangement.spacedBy(14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Outlined.Lock, "Editing protected", Modifier.size(40.dp), tint = MaterialTheme.colorScheme.primary)
        Text(label, style = MaterialTheme.typography.titleLarge)
        Text(reason, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        next?.let { Text("Next alarm ${formatDateTime(it.atZone(ZoneId.systemDefault()), use24Hour)}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary) }
    }
}

@Composable
private fun EditorChoice(label: String, selected: String, choices: List<Pair<String, String>>, onChange: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        EditorSectionLabel(label)
        Box {
            OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), contentPadding = PaddingValues(16.dp)) {
                Text(choices.find { it.first == selected }?.second ?: "Unavailable", Modifier.weight(1f))
                Icon(Icons.Outlined.ExpandMore, null)
            }
            DropdownMenu(expanded, { expanded = false }) {
                choices.forEach { choice -> DropdownMenuItem(text = { Text(choice.second) }, onClick = { onChange(choice.first); expanded = false }, trailingIcon = if (choice.first == selected) ({ Icon(Icons.Outlined.Check, null) }) else null) }
            }
        }
    }
}

@Composable
private fun UpcomingPreview(alarm: Alarm, skips: List<AlarmSkip>, use24Hour: Boolean, now: Instant) {
    val upcoming = remember(alarm, skips, now) {
        Recurrence.nextOccurrences(alarm, now, 3, skips)
    }
    if (alarm.enabled) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            EditorSectionLabel("Next alarms")
            if (upcoming.isEmpty()) Text("No upcoming occurrences", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            upcoming.forEach { occurrence ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Alarm, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                    Text(formatDateTime(occurrence.at.atZone(alarm.schedule.zone()), use24Hour), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}
