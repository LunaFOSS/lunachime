package com.lunachime.app.ui

import android.app.Activity
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import androidx.core.graphics.toColorInt
import androidx.core.net.toUri
import com.lunachime.core.*

@Stable
internal class SettingsEditorNavigation(category: SettingCategory? = null, stage: AlarmStage = AlarmStage.MAIN) {
    var category by mutableStateOf(category)
    var stage by mutableStateOf(stage)
    val inDetail: Boolean get() = category != null || stage != AlarmStage.MAIN
    val title: String get() = when (stage) {
        AlarmStage.MAIN -> category?.title ?: "Alarm settings"
        AlarmStage.PRE -> "Pre-alarm" + (category?.let { " · ${it.title}" } ?: "")
        AlarmStage.POST -> "Post-alarm" + (category?.let { " · ${it.title}" } ?: "")
    }

    fun back(): Boolean = when {
        category != null -> { category = null; true }
        stage != AlarmStage.MAIN -> { stage = AlarmStage.MAIN; true }
        else -> false
    }
}

private val SettingsNavigationSaver = listSaver<SettingsEditorNavigation, String>(
    save = { listOf(it.category?.name.orEmpty(), it.stage.name) },
    restore = { SettingsEditorNavigation(it[0].takeIf(String::isNotEmpty)?.let(SettingCategory::valueOf), AlarmStage.valueOf(it[1])) },
)

@Composable
internal fun rememberSettingsEditorNavigation(key: String = ""): SettingsEditorNavigation =
    rememberSaveable(key, saver = SettingsNavigationSaver) { SettingsEditorNavigation() }

internal fun settingsPageError(values: Map<String, String>, navigation: SettingsEditorNavigation): String? {
    val keys = navigation.category?.let { category -> Settings.specs.filter { it.category == category }.map { navigation.stage.prefix + it.key }.toSet() }
    val currentValues = when {
        keys != null -> values.filterKeys { it in keys }
        navigation.stage != AlarmStage.MAIN -> values.filterKeys { it.startsWith(navigation.stage.prefix) }
        else -> values
    }
    return Settings.validate(currentValues).firstOrNull()
}

@Composable
internal fun SettingsEditor(
    values: Map<String, String>,
    onChange: (Map<String, String>) -> Unit,
    navigation: SettingsEditorNavigation,
    modifier: Modifier = Modifier,
    inherited: Map<String, String>? = null,
    inheritedName: String = "Default",
    editingProfile: Boolean = false,
    defaultSettings: Map<String, String> = emptyMap(),
    header: @Composable () -> Unit = {},
) {
    val category = navigation.category
    val stage = navigation.stage
    val scrollState = rememberSaveable(category, stage, saver = ScrollState.Saver) { ScrollState(0) }
    val prefix = stage.prefix
    val profileBaseline = inherited?.let { Settings.resolve(it, defaultSettings = defaultSettings) }
    val resolved = Settings.resolve(inherited.orEmpty(), values, defaultSettings).stage(stage)
    val stageEnabled = stage == AlarmStage.MAIN || resolved.bool("enabled")
    val inDetail = navigation.inDetail
    Column(modifier.verticalScroll(scrollState).padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!inDetail) header()
        if (!inDetail && inherited != null) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Profile · $inheritedName", style = MaterialTheme.typography.titleSmall)
                val deviations = profileBaseline?.let { profileDeviationLabel(values, it) }
                Text(deviations ?: "No overrides", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (values.isNotEmpty()) {
                    TextButton(onClick = { onChange(emptyMap()) }) { Text("Use profile values") }
                }
            }
        } else if (!inDetail && values.isNotEmpty()) {
            TextButton(onClick = { onChange(emptyMap()) }, modifier = Modifier.align(Alignment.End)) {
                Text(if (defaultSettings.isEmpty()) "Reset all to app defaults" else "Reset all to alarm defaults")
            }
        }
        val controls = if (category == null) {
            Settings.specs.filter { stage != AlarmStage.MAIN && it.category == SettingCategory.STAGES && it.key.startsWith(prefix) }
        } else Settings.specs.filter { it.category == category }
        if (controls.isNotEmpty()) {
            SettingCards {
                controls.forEach { spec ->
                    val key = if (category == null) spec.key else prefix + spec.key
                    SettingControl(spec, key, values, inherited, inheritedName, editingProfile, resolved, stageEnabled, onChange)
                }
            }
        }
        if (category == null) {
            EditorGrid(matchHeight = true) { cell ->
                SettingCategory.entries.filter { it != SettingCategory.STAGES && (stage == AlarmStage.MAIN || it != SettingCategory.PROTECTION) }.forEach { item ->
                    val badge = profileBaseline?.let { baseline ->
                        val keys = Settings.specs.filter { it.category == item }.mapTo(mutableSetOf()) { prefix + it.key }
                        profileDeviationLabel(values.filterKeys { it in keys }, baseline)
                    }
                    EditorNavigationRow(item.title, categorySummary(item, resolved), categoryIcon(item), modifier = cell, badge = badge, enabled = stageEnabled) {
                        navigation.category = item
                    }
                }
            }
            if (stage == AlarmStage.MAIN) {
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                Text("Pre & post alarms", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                EditorGrid(matchHeight = true) { cell ->
                    for (item in listOf(AlarmStage.PRE, AlarmStage.POST)) {
                        val stageSettings = resolved.stage(item)
                        val enabled = stageSettings.bool("enabled")
                        val offset = stageSettings.string("offsetMinutes")
                        val badge = profileBaseline?.let { baseline ->
                            profileDeviationLabel(values.filterKeys { it.startsWith(item.prefix) }, baseline)
                        }
                        EditorNavigationRow(
                            if (item == AlarmStage.PRE) "Pre-alarm" else "Post-alarm",
                            if (enabled) "$offset min ${if (item == AlarmStage.PRE) "before" else "after"}" else "Off",
                            Icons.Outlined.Layers, modifier = cell, badge = badge,
                        ) { navigation.stage = item }
                    }
                }
            }
        }
        Spacer(Modifier.height(20.dp))
    }
}

@Composable
internal fun EditorNavigationRow(
    title: String,
    subtitle: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    badge: String? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val titleColor = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
    val iconColor = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(18.dp), modifier = modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Icon(icon, null, tint = iconColor, modifier = Modifier.size(23.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, color = titleColor, style = MaterialTheme.typography.titleMedium)
                if (subtitle.isNotEmpty()) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (badge != null) ProfileDeviationBadge(badge)
            }
            Icon(Icons.Outlined.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
        }
    }
}

private fun categoryIcon(category: SettingCategory): ImageVector = when (category) {
    SettingCategory.PRESENTATION -> Icons.Outlined.PhoneAndroid
    SettingCategory.SOUND -> Icons.AutoMirrored.Outlined.VolumeUp
    SettingCategory.VIBRATION -> Icons.Outlined.Vibration
    SettingCategory.SPEECH -> Icons.Outlined.RecordVoiceOver
    SettingCategory.SNOOZE -> Icons.Outlined.Snooze
    SettingCategory.CHALLENGE -> Icons.Outlined.Calculate
    SettingCategory.GESTURES -> Icons.Outlined.Gesture
    SettingCategory.PROTECTION -> Icons.Outlined.Lock
    SettingCategory.STAGES -> Icons.Outlined.Layers
}

private fun categorySummary(category: SettingCategory, settings: ResolvedSettings): String {
    fun value(key: String) = settings.string(key)
    return when (category) {
        SettingCategory.PRESENTATION -> "${choiceLabel(value("presentation"))} · ${choiceLabel(value("clockStyle"))} clock"
        SettingCategory.SOUND -> if (value("soundUri") == "silent") "Silent" else "${if (value("useSystemVolume") == "true") "System volume" else value("volume") + "% volume"} · ${value("fadeInSeconds")}s fade"
        SettingCategory.VIBRATION -> if (value("vibrationEnabled") == "true") "${choiceLabel(value("vibrationPattern"))} · ${value("vibrationIntensity")}%" else "Off"
        SettingCategory.SPEECH -> if (value("ttsEnabled") == "true") "On · ${value("ttsRate")}× speed" else "Off"
        SettingCategory.SNOOZE -> if (value("snoozeEnabled") == "true") "${value("snoozeMinutes")} min · ${if (value("snoozeMax") == "0") "unlimited" else value("snoozeMax") + " times"}" else "Off"
        SettingCategory.CHALLENGE -> choiceLabel(value("challengeType"))
        SettingCategory.GESTURES -> ""
        SettingCategory.PROTECTION -> if (value("protectionMinutes") == "0") "Unlocked" else "Lock ${value("protectionMinutes")} min before ringing"
        SettingCategory.STAGES -> "Independent pre & post alarms"
    }
}

internal fun choiceLabel(value: String): String = when (value) {
    "FULL_SCREEN" -> "Full screen"
    "BANNER" -> "Top bar"
    "NONE" -> "None"
    "TYPE" -> "Type a phrase"
    "MATH" -> "Math problems"
    "MEMORY" -> "Memory sequence"
    "TAP" -> "Tap target"
    else -> value.lowercase().replace('_', ' ').replaceFirstChar { it.titlecase() }
}

private fun settingEnabled(spec: SettingSpec, settings: ResolvedSettings, stageEnabled: Boolean): Boolean {
    if (!stageEnabled) return spec.key == settings.prefix + "enabled"
    if (spec.category == SettingCategory.SNOOZE && spec.key != "snoozeEnabled" && !settings.bool("snoozeEnabled")) return false

    return when (spec.key) {
        "brightness" -> settings.bool("brightnessOverride")
        "fadeInSeconds", "loop" -> settings.string("soundUri") != "silent"
        "vibrationIntensity", "vibrationDelaySeconds", "vibrationPattern" -> settings.bool("vibrationEnabled")
        "ttsRate", "ttsPitch", "ttsDelaySeconds", "ttsRepeatSeconds" -> settings.bool("ttsEnabled")
        "messageOverride" -> settings.bool("messageOverrideEnabled")
        "snoozeMinMinutes" -> settings.int("snoozeDecreaseMinutes") > 0
        "snoozeChallenge" -> settings.string("challengeType") != "NONE"
        "challengeText", "challengeCaseSensitive", "challengeIgnoreTrailingWhitespace" -> settings.string("challengeType") == "TYPE"
        "challengeDifficulty" -> settings.string("challengeType") == "MATH"
        "challengeCount" -> settings.string("challengeType") in setOf("MATH", "MEMORY")
        "challengeMemoryLength" -> settings.string("challengeType") == "MEMORY"
        "challengeTapCount" -> settings.string("challengeType") == "TAP"
        "shakeSensitivity" -> when (settings.string("shakeAction")) {
            "NONE" -> false
            "SNOOZE" -> settings.bool("snoozeEnabled")
            else -> true
        }
        "protectSkips", "protectSequenceSkips" -> settings.int("protectionMinutes") > 0
        else -> true
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SettingControl(
    spec: SettingSpec,
    key: String,
    values: Map<String, String>,
    inherited: Map<String, String>?,
    inheritedName: String,
    editingProfile: Boolean,
    settings: ResolvedSettings,
    stageEnabled: Boolean,
    onChange: (Map<String, String>) -> Unit,
) {
    val profileValue = inherited?.get(key)
    val alarmDefault = settings.defaultSettings[key]
    val inheritedValue = profileValue ?: alarmDefault ?: Settings.default(key)
    val inheritedSource = when {
        profileValue != null -> inheritedName
        alarmDefault != null -> "Alarm defaults"
        else -> "App default"
    }
    val value = values[key] ?: inheritedValue
    val changed = key in values
    val boolean = spec.type == SettingType.BOOLEAN
    val linkedBoolean = boolean && inherited != null
    val linkedOverride = changed && inherited != null
    val differs = linkedOverride && !settingValueMatches(key, value, inheritedValue)
    val standaloneDiscrete = inherited == null && !editingProfile && (boolean || spec.type == SettingType.CHOICE)
    val volumeControl = spec.key == "volume"
    val active = settingEnabled(spec, settings, stageEnabled)
    val useSystemVolume = volumeControl && settings.bool("useSystemVolume")
    val enabled = active && !useSystemVolume
    val origin = when {
        differs -> "Alarm override"
        linkedOverride -> "Pinned · matches profile"
        profileValue != null -> "From $inheritedName"
        else -> inheritedSource
    }
    val invalid = Settings.validate(mapOf(key to value)).isNotEmpty()
    fun set(newValue: String) {
        if (!enabled) return
        when {
            standaloneDiscrete && newValue == inheritedValue -> if (changed) onChange(values - key)
            linkedBoolean && newValue != values[key] -> onChange(values + (key to newValue))
            newValue != value -> onChange(values + (key to newValue))
        }
    }
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (differs) colors.surfaceContainer else colors.surfaceContainerLow,
        border = if (differs) BorderStroke(1.dp, colors.primary.copy(alpha = 0.65f)) else null,
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        spec.label,
                        style = MaterialTheme.typography.titleSmall,
                        color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (inherited != null || (alarmDefault != null && !changed)) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (differs) colors.primaryContainer else colors.surfaceContainerHigh,
                            contentColor = if (differs) colors.onPrimaryContainer else colors.onSurfaceVariant,
                        ) {
                            Text(origin, Modifier.padding(horizontal = 8.dp, vertical = 3.dp), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                if (changed && inherited == null && !standaloneDiscrete) {
                    IconButton(onClick = { onChange(values - key) }, enabled = enabled) {
                        val defaultLabel = if (alarmDefault == null) "app default" else "alarm defaults"
                        Icon(Icons.Outlined.Restore, "Reset ${spec.label} to $defaultLabel", modifier = Modifier.size(19.dp))
                    }
                }
                if (boolean && !linkedBoolean) {
                    Switch(
                        checked = value == "true",
                        onCheckedChange = { set(it.toString()) },
                        modifier = Modifier.semantics { contentDescription = spec.label },
                        enabled = enabled,
                    )
                }
            }
            if (linkedOverride) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    val alarmLabel = settingDisplayLabel(spec, value)
                    val inheritedLabel = settingDisplayLabel(spec, inheritedValue)
                    Text(
                        "Alarm · $alarmLabel",
                        style = MaterialTheme.typography.labelLarge,
                        color = if (differs) colors.primary else colors.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "$inheritedSource · $inheritedLabel",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (volumeControl) {
                if (active) AlarmVolumeControl(
                    value = value,
                    useSystemVolume = useSystemVolume,
                    sound = settings.string("soundUri"),
                    muteUnlessNormal = settings.bool("muteUnlessNormal"),
                    onChange = { onChange(values + (key to it)) },
                ) else Text(settingValueLabel(spec, value), color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else when (spec.type) {
                SettingType.BOOLEAN -> if (linkedBoolean) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val inheritedLabel = settingValueLabel(spec, inheritedValue)
                        FilterChip(
                            selected = !changed,
                            onClick = { if (changed) onChange(values - key) },
                            label = { Text(if (linkedOverride) "Use profile" else "Use profile · $inheritedLabel") },
                            enabled = enabled,
                            modifier = Modifier.semantics {
                                contentDescription = "Use profile for ${spec.label}"
                                stateDescription = inheritedLabel
                            },
                        )
                        for (pinned in listOf(true, false)) {
                            val pin = pinned.toString()
                            val label = settingValueLabel(spec, pin)
                            FilterChip(
                                selected = values[key] == pin,
                                onClick = { set(pin) },
                                label = { Text(label) },
                                enabled = enabled,
                                modifier = Modifier.semantics { contentDescription = "Set ${spec.label} ${label.lowercase()}" },
                            )
                        }
                    }
                }
                SettingType.CHOICE -> FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    spec.choices.forEach { choice ->
                        val label = choiceLabel(choice)
                        val isDefault = standaloneDiscrete && choice == inheritedValue
                        FilterChip(
                            selected = choice == value,
                            onClick = { set(choice) },
                            label = {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(label)
                                    if (isDefault) Text("Default", style = MaterialTheme.typography.labelSmall, color = LocalContentColor.current.copy(alpha = 0.75f))
                                }
                            },
                            enabled = enabled && (choice != "SNOOZE" || settings.bool("snoozeEnabled")),
                            modifier = Modifier.semantics {
                                contentDescription = "Set ${spec.label} to $label"
                                if (isDefault) stateDescription = "Default choice"
                            },
                        )
                    }
                }
                SettingType.SOUND -> {
                    if (enabled) SoundControl(value, ::set, showValue = !linkedOverride)
                    else if (!linkedOverride) Text(rememberAlarmSoundLabel(value), color = colors.onSurfaceVariant)
                }
                SettingType.COLOR -> {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.size(32.dp).background(runCatching { Color(value.toColorInt()) }.getOrDefault(MaterialTheme.colorScheme.primary), CircleShape))
                        OutlinedTextField(value, ::set, Modifier.weight(1f), singleLine = true, label = { Text("Hex color") }, isError = invalid, enabled = enabled)
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        listOf("#14181B", "#F4F6F4", "#93CFC4", "#B7C3FF", "#CFBCFF", "#FFB2BC", "#E6C264", "#D9E0E3").forEach { color ->
                            Box(Modifier.size(44.dp).semantics { contentDescription = "Use color $color" }.clickable(enabled = enabled, role = Role.Button) { set(color) }.padding(6.dp).background(Color(color.toColorInt()), CircleShape))
                        }
                    }
                }
                SettingType.INTEGER, SettingType.DECIMAL -> OutlinedTextField(
                    value = value, onValueChange = ::set,
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = spec.label }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = if (spec.type == SettingType.INTEGER) KeyboardType.Number else KeyboardType.Decimal),
                    suffix = if (spec.unit.isNotBlank()) ({ Text(spec.unit, style = MaterialTheme.typography.bodySmall) }) else null,
                    isError = invalid,
                    enabled = enabled,
                    supportingText = if (invalid) ({ Text("${spec.min?.let { numberLabel(it) }}–${spec.max?.let { numberLabel(it) }}") }) else null,
                )
                SettingType.TEXT -> OutlinedTextField(
                    value = value,
                    onValueChange = ::set,
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = spec.label },
                    minLines = 2,
                    maxLines = 5,
                    isError = invalid,
                    enabled = enabled,
                )
            }
            if (linkedOverride && !linkedBoolean) {
                HorizontalDivider()
                TextButton(
                    onClick = { onChange(values - key) },
                    modifier = Modifier.semantics { contentDescription = "Use profile value for ${spec.label}" },
                    enabled = enabled,
                ) { Text("Use profile value") }
            }
        }
    }
}

@Composable
private fun settingDisplayLabel(spec: SettingSpec, value: String): String =
    if (spec.type == SettingType.SOUND) rememberAlarmSoundLabel(value) else settingValueLabel(spec, value)

internal fun settingValueLabel(spec: SettingSpec, value: String): String = when (spec.type) {
    SettingType.CHOICE -> choiceLabel(value)
    SettingType.BOOLEAN -> if (value == "true") "On" else "Off"
    SettingType.INTEGER, SettingType.DECIMAL -> when (val unit = spec.unit.substringBefore(" · ")) {
        "%" -> "$value%"
        "" -> value
        else -> if ('=' in unit) value else "$value $unit"
    }
    else -> value.ifBlank { "Empty" }
}

private fun numberLabel(number: Double): String = if (number % 1 == 0.0) number.toInt().toString() else number.toString()

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SoundControl(value: String, onChange: (String) -> Unit, showValue: Boolean) {
    val context = LocalContext.current
    var error by remember { mutableStateOf<String?>(null) }
    val systemSound = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val uri = result.data?.let {
                IntentCompat.getParcelableExtra(it, RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
            }
            onChange(uri?.toString() ?: "silent")
        }
    }
    val fileSound = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                onChange(uri.toString())
                error = null
            } catch (_: SecurityException) {
                error = "This provider cannot keep access to the sound. Choose another file."
            }
        }
    }
    if (showValue) Text(rememberAlarmSoundLabel(value), style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = {
            try {
                systemSound.launch(Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
                    putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
                    putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, "Alarm sound")
                    putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                    putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true)
                    putExtra(RingtoneManager.EXTRA_RINGTONE_DEFAULT_URI, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM))
                    val existingUri = when (value) {
                        "default" -> RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                        "silent" -> null
                        else -> value.toUri()
                    }
                    putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, existingUri)
                })
            } catch (_: android.content.ActivityNotFoundException) { error = "System sound picker unavailable. Choose an audio file." }
        }) { Text("System sounds") }
        OutlinedButton(onClick = { fileSound.launch(arrayOf("audio/*")) }) { Text("Audio file") }
        TextButton(onClick = { onChange("default") }) { Text("Default") }
        TextButton(onClick = { onChange("silent") }) { Text("Silent") }
    }
    if (error != null) Text(error!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
}
