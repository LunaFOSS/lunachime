package com.lunachime.app.ui

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.provider.Settings as SystemSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.CompareArrows
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.lunachime.app.data.AppRepository
import com.lunachime.app.data.accentColors
import com.lunachime.app.data.themeModes
import com.lunachime.app.runtime.NotificationType
import com.lunachime.app.runtime.RingingService
import com.lunachime.core.Settings

internal enum class SettingsPage(val title: String, val terms: String) {
    ACCESS("Alarm access", "permissions exact alarms notifications full-screen display over other apps battery settings"),
    NOTIFICATIONS("Notifications", "Android ringing alarms " + NotificationType.entries.joinToString(" ") { it.label }),
    APPEARANCE("Appearance", "theme accent color light dark system interface size zoom scale time format 12-hour 24-hour clock " + accentColors.joinToString(" ")),
    BACKUP("Export and import", "settings backup restore alarms history JSON"),
    DEVICE("Device", "alarm volume do not disturb text-to-speech settings TTS"),
    ABOUT("About", "Luna Chime app version release build number GitHub source repository"),
}

private val defaultsKeywords = "Alarm defaults " + Settings.specs.joinToString(" ") { it.category.title + " " + it.label }
private const val licensesKeywords = "Open source licenses licences open-source third-party third party notices copyright GPL libraries dependencies legal Apache"

@Composable
private fun SettingsHome(
    preferences: Map<String, String>,
    requiredCount: Int,
    query: String,
    onQuery: (String) -> Unit,
    onPage: (SettingsPage) -> Unit,
    onAlarmDefaults: () -> Unit,
    onLicenses: () -> Unit,
) {
    val words = query.trim().split(Regex("\\s+"))
    fun matches(text: String) = words.all { text.contains(it, ignoreCase = true) }
    val pages = SettingsPage.entries.filter { matches("${it.title} ${it.terms}") }
    val defaults = matches(defaultsKeywords)
    val licenses = query.isNotBlank() && matches(licensesKeywords)
    val row = if (LocalWideLayout.current) Modifier.heightIn(min = 72.dp) else Modifier
    CollectionGrid(Modifier.imePadding(), minCellWidth = 260.dp) {
        fullRow {
            OutlinedTextField(query, onQuery, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Search settings") },
                leadingIcon = { Icon(Icons.Outlined.Search, null) },
                trailingIcon = { if (query.isNotEmpty()) IconButton({ onQuery("") }) { Icon(Icons.Outlined.Close, "Clear settings search") } })
        }
        if (defaults) item { EditorNavigationRow("Alarm defaults", "", Icons.Outlined.Tune, modifier = row, onClick = onAlarmDefaults) }
        for (page in pages) item(key = page.name) {
            val icon = when (page) {
                SettingsPage.ACCESS -> Icons.Outlined.NotificationsActive
                SettingsPage.NOTIFICATIONS -> Icons.Outlined.Notifications
                SettingsPage.APPEARANCE -> Icons.Outlined.Palette
                SettingsPage.BACKUP -> Icons.AutoMirrored.Outlined.CompareArrows
                SettingsPage.DEVICE -> Icons.Outlined.PhoneAndroid
                SettingsPage.ABOUT -> Icons.Outlined.Info
            }
            val status = when (page) {
                SettingsPage.ACCESS -> when (requiredCount) {
                    0 -> "Allowed"
                    1 -> "1 permission required"
                    else -> "$requiredCount permissions required"
                }
                SettingsPage.APPEARANCE -> "${choiceLabel(preferences["theme"] ?: "SYSTEM")} · ${choiceLabel(preferences["accent"] ?: "SYSTEM")}"
                SettingsPage.DEVICE -> "Alarm volume · Text-to-speech"
                else -> ""
            }
            EditorNavigationRow(page.title, status, icon, modifier = row) { onPage(page) }
        }
        if (licenses) item { EditorNavigationRow("Open source licenses", "About", Icons.Outlined.Description, modifier = row, onClick = onLicenses) }
        if (!defaults && !licenses && pages.isEmpty()) item { Text("No matching settings") }
    }
}

@Composable
internal fun AppSettingsScreen(
    preferences: Map<String, String>,
    page: SettingsPage?,
    query: String,
    onQuery: (String) -> Unit,
    onPage: (SettingsPage) -> Unit,
    onAlarmDefaults: () -> Unit,
    onPreferences: (Map<String, String>) -> Unit,
    onNotification: (NotificationType, Boolean) -> Unit,
    onLicenses: () -> Unit,
    repository: AppRepository,
    onMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    var revision by remember { mutableIntStateOf(0) }
    var launchError by remember(page) { mutableStateOf("") }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) revision++ }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer) }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { revision++ }
    fun open(intent: Intent) {
        try { context.startActivity(intent) } catch (_: Exception) { launchError = "This settings page is unavailable on this device." }
    }
    fun openAppNotifications() {
        open(Intent(SystemSettings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(SystemSettings.EXTRA_APP_PACKAGE, context.packageName))
    }
    val exact = remember(revision) { Build.VERSION.SDK_INT < 31 || context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms() }
    val notificationManager = context.getSystemService(NotificationManager::class.java)
    val notifications = remember(revision) { NotificationManagerCompat.from(context).areNotificationsEnabled() }
    val fullScreen = remember(revision) { Build.VERSION.SDK_INT < 34 || notificationManager.canUseFullScreenIntent() }
    val overlay = remember(revision) { SystemSettings.canDrawOverlays(context) }
    val unrestricted = remember(revision) { context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName) }
    val channelBlocked = remember(revision) { notificationManager.getNotificationChannel(RingingService.CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE }
    val requiredCount = listOf(exact, notifications && !channelBlocked, fullScreen).count { !it }
    if (page == null) {
        SettingsHome(preferences, requiredCount, query, onQuery, onPage, onAlarmDefaults, onLicenses)
        return
    }
    if (page == SettingsPage.BACKUP) {
        SettingsFiles(repository, onMessage)
        return
    }
    key(page) {
        CollectionGrid(minCellWidth = 260.dp) {
            if (launchError.isNotBlank()) fullRow { Text(launchError, color = MaterialTheme.colorScheme.error) }
            when (page) {
                SettingsPage.ACCESS -> {
                    val packageUri = "package:${context.packageName}".toUri()
                    item { ReadinessRow("Exact alarms", if (exact) "Allowed" else "Required", exact) {
                        if (Build.VERSION.SDK_INT >= 31) open(Intent(SystemSettings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, packageUri))
                    } }
                    item { ReadinessRow("Notifications", if (notifications && !channelBlocked) "Allowed" else "Disabled or channel blocked", notifications && !channelBlocked) {
                        if (Build.VERSION.SDK_INT >= 33 && !notifications) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                        else openAppNotifications()
                    } }
                    item { ReadinessRow("Full-screen alarms", if (fullScreen) "Allowed" else "Not allowed", fullScreen) {
                        if (Build.VERSION.SDK_INT >= 34) open(Intent(SystemSettings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, packageUri))
                    } }
                    item { ReadinessRow("Display over other apps", "Unlocked full screen and top bar · ${if (overlay) "Allowed" else "Off"}", overlay) {
                        open(Intent(SystemSettings.ACTION_MANAGE_OVERLAY_PERMISSION, packageUri))
                    } }
                    item { ReadinessRow("Battery settings", if (unrestricted) "Unrestricted" else "Battery optimization enabled", unrestricted) {
                        open(Intent(SystemSettings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri))
                    } }
                }
                SettingsPage.NOTIFICATIONS -> {
                    item { ReadinessRow("Android notifications", if (notifications) "Allowed" else "Off", notifications, ::openAppNotifications) }
                    item { ReadinessRow("Ringing alarms", if (notifications && !channelBlocked) "On" else "Off", null) {
                        RingingService.ensureNotificationChannel(context)
                        open(Intent(SystemSettings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                            .putExtra(SystemSettings.EXTRA_APP_PACKAGE, context.packageName)
                            .putExtra(SystemSettings.EXTRA_CHANNEL_ID, RingingService.CHANNEL))
                    } }
                    NotificationType.entries.forEach { type ->
                        item(key = type.key) {
                            val enabled = type.enabled(preferences)
                            ListItem(
                                headlineContent = { Text(type.label) },
                                trailingContent = { Switch(checked = enabled, onCheckedChange = null) },
                                modifier = Modifier.toggleable(enabled, role = Role.Switch) { onNotification(type, it) },
                                colors = settingsColors(),
                            )
                        }
                    }
                }
                SettingsPage.APPEARANCE -> {
                    item {
                        LunaColors(preferences["theme"] ?: "SYSTEM", themeModes, { onPreferences(mapOf("theme" to it)) },
                            preferences["accent"] ?: "SYSTEM", accentColors, { onPreferences(mapOf("accent" to it)) })
                    }
                    item {
                        Column {
                            Text("Time format", style = MaterialTheme.typography.titleSmall)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                val mode = preferences["clock24"]?.toBooleanStrictOrNull()
                                for ((value, label) in listOf(null to "System", false to "12-hour", true to "24-hour")) {
                                    FilterChip(mode == value, { onPreferences(mapOf("clock24" to (value?.toString() ?: "system"))) }, { Text(label) })
                                }
                            }
                            Spacer(Modifier.height(12.dp))
                            val scale = preferences["uiScale"]?.toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(.8f, 1.4f) ?: 1f
                            LunaInterfaceSize(scale) { onPreferences(mapOf("uiScale" to it.toString())) }
                        }
                    }
                }
                SettingsPage.BACKUP -> Unit
                SettingsPage.ABOUT -> fullRow { LunaAbout(onLicenses) }
                SettingsPage.DEVICE -> {
                    item { ReadinessRow("Alarm volume & Do Not Disturb", null, null) { open(Intent(SystemSettings.ACTION_SOUND_SETTINGS)) } }
                    item { ReadinessRow("Text-to-speech settings", null, null) { open(Intent("com.android.settings.TTS_SETTINGS")) } }
                }
            }
        }
    }
}

@Composable
private fun ReadinessRow(title: String, status: String?, ready: Boolean?, onClick: () -> Unit) {
    ListItem(headlineContent = { Text(title) }, supportingContent = status?.let { { Text(it) } },
        leadingContent = ready?.let { { Icon(if (it) Icons.Outlined.CheckCircle else Icons.Outlined.RadioButtonUnchecked, null, tint = if (it) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant) } },
        trailingContent = { Icon(Icons.AutoMirrored.Outlined.OpenInNew, null, Modifier.size(17.dp)) },
        modifier = Modifier.clickable(onClick = onClick), colors = settingsColors())
}

@Composable private fun settingsColors() = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
