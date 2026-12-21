package com.lunachime.app.data

import android.util.JsonReader
import android.util.JsonToken
import com.lunachime.app.BuildConfig
import com.lunachime.app.runtime.NotificationType
import com.lunachime.core.AppState
import com.lunachime.core.SettingSpec
import com.lunachime.core.SettingType
import com.lunachime.core.Settings
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.StringReader

internal val themeModes = listOf("SYSTEM", "LIGHT", "DARK")
internal val accentColors = listOf("SYSTEM", "TEAL", "INDIGO", "VIOLET", "ROSE", "AMBER", "GRAPHITE")

internal enum class AlarmSort(val label: String) {
    LIST_ORDER("List order"),
    NEXT_RING("Next ring"),
    TIME_OF_DAY("Time of day"),
    NAME_ASCENDING("Name (A–Z)"),
    NAME_DESCENDING("Name (Z–A)"),
}

internal class TransferSetting(
    val key: String,
    val label: String,
    val group: String,
    private val fallback: String,
    val spec: SettingSpec? = null,
    val accepts: (String) -> Boolean,
) {
    val id = if (spec == null) key else "alarmDefaults.$key"

    fun value(state: AppState): String? = if (spec == null) state.preferences[key] ?: fallback else state.alarmDefaults[key]

    fun warning(value: String?): String? = when {
        spec?.type == SettingType.SOUND && value != null && value != "default" && value != "silent" ->
            "The audio file and permission must be available on this device."
        spec?.type == SettingType.TEXT && !value.isNullOrEmpty() -> "Includes a personal message or phrase."
        key.startsWith("notify") && value == "false" -> "Turns off this notification."
        else -> null
    }
}

internal val transferSettings: List<TransferSetting> = buildList {
    add(TransferSetting("theme", "Theme", "Appearance", "SYSTEM") { it in themeModes })
    add(TransferSetting("accent", "Accent", "Appearance", "SYSTEM") { it in accentColors })
    add(TransferSetting("uiScale", "Interface size", "Appearance", "1.0") { it.toFloatOrNull()?.let { scale -> scale in .8f..1.4f } == true })
    add(TransferSetting("clock24", "Time format", "Appearance", "system") { it == "system" || it.toBooleanStrictOrNull() != null })
    add(TransferSetting("alarmSort", "Alarm order", "Alarms and clocks", AlarmSort.LIST_ORDER.name) { value ->
        AlarmSort.entries.any { it.name == value }
    })
    add(TransferSetting(WORLD_CLOCK_ZONES, "World clocks", "Alarms and clocks", "") { value ->
        value.isEmpty() || value.lineSequence().all { it in worldClockZoneIds }
    })
    NotificationType.entries.forEach { type ->
        add(TransferSetting(type.key, type.label, "Notifications", "true") { it.toBooleanStrictOrNull() != null })
    }
    fun alarmSetting(spec: SettingSpec, prefix: String, section: String) {
        val key = prefix + spec.key
        add(TransferSetting(key, spec.label, section, spec.default, spec) {
            Settings.validate(mapOf(key to it)).isEmpty() &&
                (spec.type != SettingType.SOUND || it == "default" || it == "silent" || it.startsWith("content://"))
        })
    }
    Settings.specs.forEach { alarmSetting(it, "", "Alarm defaults · " + it.category.title) }
    Settings.normalSpecs.forEach { alarmSetting(it, "pre.", "Pre-alarm · " + it.category.title) }
    Settings.normalSpecs.forEach { alarmSetting(it, "post.", "Post-alarm · " + it.category.title) }
}

private val byId = transferSettings.associateBy { it.id }
private const val FORMAT = "LunaChime-settings"

internal class SettingsFile private constructor(
    val values: Map<String, String?>,
    val version: String,
    val unknown: Int,
) {
    fun encode(selected: Set<String>): String {
        require(selected.isNotEmpty() && values.keys.containsAll(selected))
        val items = JSONObject()
        for ((id, value) in values) if (id in selected) items.put(id, value ?: JSONObject.NULL)
        val json = JSONObject().put("format", FORMAT).put("version", 1).put("app", version)
            .put("written", System.currentTimeMillis()).put("settings", items).toString(2)
        require(json.toByteArray().size <= StateCodec.MAX_BACKUP_BYTES) { "Settings exceed the 10 MB limit" }
        return json
    }

    fun apply(state: AppState, selected: Set<String>): AppState {
        require(selected.isNotEmpty() && values.keys.containsAll(selected))
        val preferences = state.preferences.toMutableMap()
        val defaults = state.alarmDefaults.toMutableMap()
        for (id in selected) {
            val setting = byId.getValue(id)
            val value = values.getValue(id)
            if (setting.spec == null) preferences[setting.key] = requireNotNull(value)
            else if (value == null) defaults.remove(setting.key)
            else defaults[setting.key] = value
        }
        return state.copy(preferences = preferences, alarmDefaults = defaults)
    }

    companion object {
        fun capture(state: AppState) = SettingsFile(
            transferSettings.associate { it.id to it.value(state) }, BuildConfig.VERSION_NAME, 0,
        )

        fun read(text: String): SettingsFile {
            val root = readTransferObject(text)
            require(root.optString("format") == FORMAT) { "Not a Luna Chime settings file" }
            require(root.opt("version") == 1) { "Unsupported Luna Chime settings version" }
            val items = root.getJSONObject("settings")
            val known = mutableMapOf<String, String?>()
            for (setting in transferSettings) {
                if (!items.has(setting.id)) continue
                // A null default restores inheritance. An absent setting is left alone.
                val value = items.get(setting.id)
                known[setting.id] = when {
                    value === JSONObject.NULL && setting.spec != null -> null
                    value is String && setting.accepts(value) -> value
                    else -> error("Invalid value for ${setting.label}")
                }
            }
            require(known.isNotEmpty()) { "No supported settings in this file" }
            return SettingsFile(known, root.optString("app").take(32), items.length() - known.size)
        }
    }
}

// JSONObject alone tolerates comments, duplicate keys and extra data after the document.
internal fun readTransferObject(text: String): JSONObject {
    require(text.toByteArray().size <= StateCodec.MAX_BACKUP_BYTES) { "File exceeds the 10 MB limit" }
    try {
        JsonReader(StringReader(text)).use { reader ->
            fun checkValue(depth: Int) {
                require(depth <= 32) { "Too many nested values" }
                when (reader.peek()) {
                    JsonToken.BEGIN_OBJECT -> {
                        reader.beginObject()
                        val names = mutableSetOf<String>()
                        while (reader.hasNext()) {
                            require(names.add(reader.nextName())) { "Duplicate field in file" }
                            checkValue(depth + 1)
                        }
                        reader.endObject()
                    }
                    JsonToken.BEGIN_ARRAY -> {
                        reader.beginArray()
                        while (reader.hasNext()) checkValue(depth + 1)
                        reader.endArray()
                    }
                    else -> reader.skipValue()
                }
            }
            require(reader.peek() == JsonToken.BEGIN_OBJECT) { "Invalid Luna Chime file" }
            checkValue(0)
            require(reader.peek() == JsonToken.END_DOCUMENT) { "Unexpected data after document" }
        }
    } catch (e: IOException) {
        throw IllegalArgumentException("Invalid Luna Chime file", e)
    }
    return JSONObject(text)
}

internal fun InputStream.readTransfer(): String {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer)
        if (count < 0) break
        require(output.size() + count <= StateCodec.MAX_BACKUP_BYTES) { "File exceeds the 10 MB limit" }
        output.write(buffer, 0, count)
    }
    return output.toString("UTF-8")
}
