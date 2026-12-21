package com.lunachime.core

enum class SettingType { BOOLEAN, INTEGER, DECIMAL, TEXT, CHOICE, COLOR, SOUND }
enum class SettingCategory(val title: String) {
    PRESENTATION("Alarm screen"), SOUND("Sound"), VIBRATION("Vibration"), SPEECH("Spoken message"),
    SNOOZE("Snooze"), CHALLENGE("Dismissal challenge"), GESTURES("Buttons & gestures"),
    PROTECTION("Protection"), STAGES("Pre & post alarms")
}

data class SettingSpec(
    val key: String,
    val label: String,
    val category: SettingCategory,
    val type: SettingType,
    val default: String,
    val min: Double? = null,
    val max: Double? = null,
    val choices: List<String> = emptyList(),
    val unit: String = "",
)

object Settings {
    val specs: List<SettingSpec> = listOf(
        SettingSpec("presentation", "Presentation", SettingCategory.PRESENTATION, SettingType.CHOICE, "FULL_SCREEN", choices = listOf("FULL_SCREEN", "BANNER")),
        SettingSpec("brightnessOverride", "Override brightness", SettingCategory.PRESENTATION, SettingType.BOOLEAN, "false"),
        SettingSpec("brightness", "Screen brightness", SettingCategory.PRESENTATION, SettingType.INTEGER, "80", 1.0, 100.0, unit = "%"),
        SettingSpec("keepScreenOn", "Keep screen awake", SettingCategory.PRESENTATION, SettingType.BOOLEAN, "true"),
        SettingSpec("autoDismissMinutes", "Auto-dismiss after", SettingCategory.PRESENTATION, SettingType.INTEGER, "0", 0.0, 1440.0, unit = "min · 0 = never"),
        SettingSpec("backgroundColor", "Background color", SettingCategory.PRESENTATION, SettingType.COLOR, "#14181B"),
        SettingSpec("accentColor", "Accent color", SettingCategory.PRESENTATION, SettingType.COLOR, "#93CFC4"),
        SettingSpec("textColor", "Text color", SettingCategory.PRESENTATION, SettingType.COLOR, "#D9E0E3"),
        SettingSpec("clockStyle", "Clock style", SettingCategory.PRESENTATION, SettingType.CHOICE, "LARGE", choices = listOf("LARGE", "COMPACT")),
        SettingSpec("showMessage", "Show alarm message", SettingCategory.PRESENTATION, SettingType.BOOLEAN, "true"),
        SettingSpec("soundUri", "Alarm sound", SettingCategory.SOUND, SettingType.SOUND, "default"),
        SettingSpec("useSystemVolume", "Use system alarm volume", SettingCategory.SOUND, SettingType.BOOLEAN, "false"),
        SettingSpec("volume", "Alarm volume", SettingCategory.SOUND, SettingType.INTEGER, "85", 0.0, 100.0, unit = "%"),
        SettingSpec("muteUnlessNormal", "Mute in silent or vibrate mode", SettingCategory.SOUND, SettingType.BOOLEAN, "false"),
        SettingSpec("fadeInSeconds", "Fade-in duration", SettingCategory.SOUND, SettingType.INTEGER, "15", 0.0, 3600.0, unit = "sec"),
        SettingSpec("loop", "Loop alarm sound", SettingCategory.SOUND, SettingType.BOOLEAN, "true"),
        SettingSpec("vibrationEnabled", "Vibrate", SettingCategory.VIBRATION, SettingType.BOOLEAN, "true"),
        SettingSpec("vibrationIntensity", "Vibration intensity", SettingCategory.VIBRATION, SettingType.INTEGER, "80", 1.0, 100.0, unit = "%"),
        SettingSpec("vibrationDelaySeconds", "Vibration delay", SettingCategory.VIBRATION, SettingType.INTEGER, "0", 0.0, 3600.0, unit = "sec"),
        SettingSpec("vibrationPattern", "Vibration pattern", SettingCategory.VIBRATION, SettingType.CHOICE, "PULSE", choices = listOf("PULSE", "SHORT", "LONG", "HEARTBEAT")),
        SettingSpec("ttsEnabled", "Read alarm message", SettingCategory.SPEECH, SettingType.BOOLEAN, "false"),
        SettingSpec("messageOverrideEnabled", "Use custom message", SettingCategory.SPEECH, SettingType.BOOLEAN, "false"),
        SettingSpec("messageOverride", "Custom alarm message", SettingCategory.SPEECH, SettingType.TEXT, ""),
        SettingSpec("ttsRate", "Speech rate", SettingCategory.SPEECH, SettingType.DECIMAL, "1.0", 0.25, 2.0),
        SettingSpec("ttsPitch", "Voice pitch", SettingCategory.SPEECH, SettingType.DECIMAL, "1.0", 0.5, 2.0),
        SettingSpec("ttsDelaySeconds", "Speech delay", SettingCategory.SPEECH, SettingType.INTEGER, "5", 0.0, 3600.0, unit = "sec"),
        SettingSpec("ttsRepeatSeconds", "Repeat message every", SettingCategory.SPEECH, SettingType.INTEGER, "60", 0.0, 3600.0, unit = "sec · 0 = once"),
        SettingSpec("snoozeEnabled", "Allow snooze", SettingCategory.SNOOZE, SettingType.BOOLEAN, "true"),
        SettingSpec("snoozeMinutes", "Snooze duration", SettingCategory.SNOOZE, SettingType.INTEGER, "5", 1.0, 180.0, unit = "min"),
        SettingSpec("snoozeMax", "Maximum snoozes", SettingCategory.SNOOZE, SettingType.INTEGER, "3", 0.0, 100.0, unit = "0 = unlimited"),
        SettingSpec("snoozeDecreaseMinutes", "Shorten each snooze by", SettingCategory.SNOOZE, SettingType.INTEGER, "0", 0.0, 60.0, unit = "min"),
        SettingSpec("snoozeMinMinutes", "Minimum snooze duration", SettingCategory.SNOOZE, SettingType.INTEGER, "1", 1.0, 180.0, unit = "min"),
        SettingSpec("snoozeVolumeIncrease", "Raise volume each snooze", SettingCategory.SNOOZE, SettingType.INTEGER, "0", 0.0, 100.0, unit = "%"),
        SettingSpec("snoozeChallenge", "Challenge before snoozing", SettingCategory.SNOOZE, SettingType.BOOLEAN, "false"),
        SettingSpec("challengeType", "Dismissal challenge", SettingCategory.CHALLENGE, SettingType.CHOICE, "NONE", choices = listOf("NONE", "TYPE", "MATH", "MEMORY", "TAP")),
        SettingSpec("challengeText", "Phrase to type", SettingCategory.CHALLENGE, SettingType.TEXT, "I am awake and ready for the day"),
        SettingSpec("challengeCaseSensitive", "Case-sensitive typing", SettingCategory.CHALLENGE, SettingType.BOOLEAN, "false"),
        SettingSpec("challengeIgnoreTrailingWhitespace", "Ignore leading and trailing whitespace", SettingCategory.CHALLENGE, SettingType.BOOLEAN, "true"),
        SettingSpec("challengeDifficulty", "Math difficulty", SettingCategory.CHALLENGE, SettingType.CHOICE, "MEDIUM", choices = listOf("EASY", "MEDIUM", "HARD")),
        SettingSpec("challengeCount", "Problems or rounds", SettingCategory.CHALLENGE, SettingType.INTEGER, "3", 1.0, 20.0),
        SettingSpec("challengeMemoryLength", "Memory sequence length", SettingCategory.CHALLENGE, SettingType.INTEGER, "5", 3.0, 12.0),
        SettingSpec("challengeTapCount", "Required taps", SettingCategory.CHALLENGE, SettingType.INTEGER, "30", 5.0, 200.0),
        SettingSpec("shakeAction", "Shake action", SettingCategory.GESTURES, SettingType.CHOICE, "NONE", choices = listOf("NONE", "SNOOZE", "DISMISS")),
        SettingSpec("shakeSensitivity", "Shake sensitivity", SettingCategory.GESTURES, SettingType.INTEGER, "60", 1.0, 100.0, unit = "%"),
        SettingSpec("flipAction", "Face-down action", SettingCategory.GESTURES, SettingType.CHOICE, "NONE", choices = listOf("NONE", "SNOOZE", "DISMISS")),
        SettingSpec("volumeKeyAction", "Volume buttons", SettingCategory.GESTURES, SettingType.CHOICE, "NONE", choices = listOf("NONE", "SNOOZE", "DISMISS")),
        SettingSpec("protectionMinutes", "Lock changes before alarm", SettingCategory.PROTECTION, SettingType.INTEGER, "0", 0.0, 10080.0, unit = "min · 0 = off"),
        SettingSpec("protectSkips", "Protect skips while locked", SettingCategory.PROTECTION, SettingType.BOOLEAN, "true"),
        SettingSpec("protectSequenceSkips", "Protect skips after sequence starts", SettingCategory.PROTECTION, SettingType.BOOLEAN, "false"),
        SettingSpec("pre.enabled", "Enable pre-alarm", SettingCategory.STAGES, SettingType.BOOLEAN, "false"),
        SettingSpec("pre.offsetMinutes", "Pre-alarm lead time", SettingCategory.STAGES, SettingType.INTEGER, "10", 1.0, 1440.0, unit = "min"),
        SettingSpec("post.enabled", "Enable post-alarm", SettingCategory.STAGES, SettingType.BOOLEAN, "false"),
        SettingSpec("post.offsetMinutes", "Post-alarm delay", SettingCategory.STAGES, SettingType.INTEGER, "10", 1.0, 1440.0, unit = "min"),
    )
    private val byKey = specs.associateBy { it.key }
    internal val keys: Set<String> get() = byKey.keys
    val normalSpecs: List<SettingSpec> = specs.filter { it.category != SettingCategory.STAGES && it.category != SettingCategory.PROTECTION }

    fun spec(key: String): SettingSpec? = byKey[key] ?: if (key.startsWith("pre.") || key.startsWith("post.")) {
        byKey[key.substringAfter('.')]?.takeIf { it.category != SettingCategory.STAGES && it.category != SettingCategory.PROTECTION }
    } else null

    fun default(key: String): String = spec(key)?.default.orEmpty()

    fun resolve(
        profile: Map<String, String> = emptyMap(),
        overrides: Map<String, String> = emptyMap(),
        defaultSettings: Map<String, String> = emptyMap(),
    ): ResolvedSettings = ResolvedSettings(profile, overrides, defaultSettings = defaultSettings)

    fun validate(values: Map<String, String>): List<String> = values.mapNotNull { (key, value) ->
        val spec = spec(key) ?: return@mapNotNull "Unknown setting: $key"
        val valid = when (spec.type) {
            SettingType.BOOLEAN -> value == "true" || value == "false"
            SettingType.INTEGER -> value.toIntOrNull()?.let { (spec.min == null || it >= spec.min) && (spec.max == null || it <= spec.max) } == true
            SettingType.DECIMAL -> value.toDoubleOrNull()?.let { it.isFinite() && (spec.min == null || it >= spec.min) && (spec.max == null || it <= spec.max) } == true
            SettingType.CHOICE -> value in spec.choices
            SettingType.COLOR -> value.matches(Regex("#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?"))
            SettingType.TEXT -> key.substringAfterLast('.') != "challengeText" || value.isNotBlank()
            SettingType.SOUND -> value.isNotEmpty()
        }
        if (valid) null else "${spec.label}: invalid value"
    }
}

data class ResolvedSettings(
    val profile: Map<String, String> = emptyMap(),
    val overrides: Map<String, String> = emptyMap(),
    val prefix: String = "",
    val defaultSettings: Map<String, String> = emptyMap(),
) {
    fun string(key: String): String = value(prefix + key)

    private fun value(key: String): String = overrides[key] ?: profile[key] ?: defaultSettings[key] ?: Settings.default(key)
    fun bool(key: String): Boolean = string(key).toBooleanStrictOrNull() ?: Settings.default(prefix + key).toBoolean()
    fun int(key: String): Int {
        val spec = Settings.spec(prefix + key)
        val value = string(key).toIntOrNull() ?: spec?.default?.toIntOrNull() ?: 0
        return value.coerceIn(spec?.min?.toInt() ?: Int.MIN_VALUE, spec?.max?.toInt() ?: Int.MAX_VALUE)
    }
    fun float(key: String): Float {
        val spec = Settings.spec(prefix + key)
        val raw = string(key).toFloatOrNull()?.takeIf { it.isFinite() } ?: spec?.default?.toFloatOrNull() ?: 0f
        return raw.coerceIn(spec?.min?.toFloat() ?: -Float.MAX_VALUE, spec?.max?.toFloat() ?: Float.MAX_VALUE)
    }
    fun stage(stage: AlarmStage): ResolvedSettings = copy(prefix = stage.prefix)
    fun flattened(): Map<String, String> =
        (Settings.keys + defaultSettings.keys + profile.keys + overrides.keys).associateWith(::value)
    fun snoozeDurationMinutes(previousSnoozes: Int): Int =
        (int("snoozeMinutes") - previousSnoozes.coerceAtLeast(0) * int("snoozeDecreaseMinutes"))
            .coerceAtLeast(int("snoozeMinMinutes").coerceAtMost(int("snoozeMinutes")))
    fun canSnooze(previousSnoozes: Int): Boolean = bool("snoozeEnabled") && (int("snoozeMax") == 0 || previousSnoozes < int("snoozeMax"))
    fun volumeForSnooze(snoozes: Int): Int = (int("volume") + snoozes.coerceAtLeast(0) * int("snoozeVolumeIncrease")).coerceIn(0, 100)
}
