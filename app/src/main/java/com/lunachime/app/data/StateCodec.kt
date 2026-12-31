package com.lunachime.app.data

import com.lunachime.app.runtime.RuntimeState
import com.lunachime.app.runtime.ScheduledEvent
import com.lunachime.core.*
import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

internal object StateCodec {
    const val MAX_BACKUP_BYTES = 10_000_000
    private const val MAX_CONFIG_BYTES = 8_000_000
    private const val FORMAT = "lunachime"
    private const val VERSION = 1

    fun encode(state: AppState, runtime: RuntimeState? = null): String = JSONObject().apply {
        put("format", FORMAT)
        put("version", VERSION)
        put("alarms", JSONArray(state.alarms.map(::alarm)))
        put("profiles", JSONArray(state.profiles.map { profile ->
            JSONObject().put("id", profile.id).put("name", profile.name).put("settings", JSONObject(profile.settings))
        }))
        put("groups", JSONArray(state.groups.map { group ->
            JSONObject().put("id", group.id).put("name", group.name).put("profileId", group.profileId)
        }))
        put("skips", JSONArray(state.skips.map { skip ->
            JSONObject().apply {
                put("id", skip.id)
                put("alarmId", skip.alarmId)
                put("kind", skip.kind.name)
                put("at", skip.at?.toString())
                put("date", skip.date?.toString())
                put("createdAt", skip.createdAt.toString())
            }
        }))
        put("history", JSONArray(state.history.map { entry ->
            JSONObject().apply {
                put("id", entry.id)
                put("alarmId", entry.alarmId)
                put("label", entry.label)
                put("at", entry.at.toString())
                put("action", entry.action.name)
                put("detail", entry.detail)
            }
        }))
        put("preferences", JSONObject(state.preferences))
        if (state.alarmDefaults.isNotEmpty()) put("alarmDefaults", JSONObject(state.alarmDefaults))
        if (runtime != null) put("runtime", RuntimeCodec.encode(runtime))
    }.toString(2)

    fun readBackup(text: String): AppState = readState(readTransferObject(text)).also(::validateWrite)

    // Only the device-protected store can restore active sessions and delivery state.
    fun readStore(text: String): Pair<AppState, RuntimeState> {
        val root = JSONObject(text)
        return readState(root) to RuntimeCodec.read(root.getJSONObject("runtime"))
    }

    private fun readState(root: JSONObject): AppState {
        require(root.optString("format") == FORMAT) { "Not a Luna Chime alarm backup" }
        require(root.opt("version") == VERSION) { "Unsupported Luna Chime backup" }
        require(
            listOf("alarms", "profiles", "groups", "skips", "history").all { root.optJSONArray(it) != null } &&
                root.optJSONObject("preferences") != null &&
                (!root.has("alarmDefaults") || root.optJSONObject("alarmDefaults") != null)
        ) { "Incomplete Luna Chime backup" }
        val state = AppState(
            alarms = root.objects("alarms").map(::readAlarm),
            profiles = root.objects("profiles").map {
                AlarmProfile(it.getString("id"), it.getString("name"), it.stringMap("settings"))
            },
            groups = root.objects("groups").map {
                AlarmGroup(it.getString("id"), it.getString("name"), it.nullableString("profileId"))
            },
            skips = root.objects("skips").map {
                AlarmSkip(
                    id = it.getString("id"),
                    alarmId = it.getString("alarmId"),
                    kind = SkipKind.valueOf(it.getString("kind")),
                    at = it.nullableString("at")?.let(Instant::parse),
                    date = it.nullableString("date")?.let(LocalDate::parse),
                    createdAt = Instant.parse(it.getString("createdAt")),
                )
            },
            history = root.objects("history").map {
                HistoryEntry(
                    id = it.getString("id"),
                    alarmId = it.getString("alarmId"),
                    label = it.getString("label"),
                    at = Instant.parse(it.getString("at")),
                    action = HistoryAction.valueOf(it.getString("action")),
                    detail = it.optString("detail"),
                )
            },
            preferences = root.stringMap("preferences"),
            alarmDefaults = if (root.has("alarmDefaults")) root.stringMap("alarmDefaults") else emptyMap(),
        )
        validateState(state)
        return state
    }

    private fun validateState(state: AppState) {
        require(Settings.validate(state.alarmDefaults).isEmpty()) { "Invalid alarm defaults" }
        require(withinItemLimits(state)) { "Backup contains too many items" }
        val profiles = state.profiles.mapTo(hashSetOf()) { it.id }
        val groups = state.groups.mapTo(hashSetOf()) { it.id }
        require(
            state.alarms.distinctBy { it.id }.size == state.alarms.size &&
                profiles.size == state.profiles.size && groups.size == state.groups.size
        ) { "Duplicate item IDs" }
        for (alarm in state.alarms) {
            require(alarm.id.isNotBlank()) { "Empty alarm ID" }
            require(alarm.profileId == null || alarm.profileId in profiles) { "Missing alarm profile" }
            require(alarm.groupId == null || alarm.groupId in groups) { "Missing alarm group" }
            val settingsErrors = Settings.validate(alarm.overrides)
            require(settingsErrors.isEmpty()) { settingsErrors.joinToString() }
            val scheduleErrors = Recurrence.validate(alarm.schedule)
            require(scheduleErrors.isEmpty()) { scheduleErrors.joinToString("; ") }
        }
        for (profile in state.profiles) {
            require(profile.id.isNotBlank() && Settings.validate(profile.settings).isEmpty()) { "Invalid profile settings or ID" }
        }
        for (group in state.groups) {
            require(group.id.isNotBlank()) { "Empty group ID" }
            require(group.profileId == null || group.profileId in profiles) { "Missing group profile" }
        }
        for (skip in state.skips) {
            val complete = when (skip.kind) {
                SkipKind.OCCURRENCE -> skip.at != null
                SkipKind.DATE, SkipKind.REMAINDER -> skip.date != null
            }
            require(complete) { "Incomplete skip rule" }
        }
    }

    private fun withinItemLimits(state: AppState) =
        state.alarms.size <= 2_000 && state.profiles.size <= 500 && state.groups.size <= 500

    fun validateWrite(state: AppState) {
        require(withinItemLimits(state)) { "Limit: 2,000 alarms, 500 profiles, and 500 groups" }
        require(encode(state.copy(history = emptyList())).toByteArray().size <= MAX_CONFIG_BYTES) {
            "Alarm configuration exceeds the 8 MB limit"
        }
    }

    private fun alarm(alarm: Alarm) = JSONObject().apply {
        put("id", alarm.id)
        put("label", alarm.label)
        put("message", alarm.message)
        put("enabled", alarm.enabled)
        if (alarm.deleteAfterUse) put("deleteAfterUse", true)
        put("groupId", alarm.groupId)
        put("profileId", alarm.profileId)
        put("useGroupProfile", alarm.useGroupProfile)
        put("overrides", JSONObject(alarm.overrides))
        if (alarm.extraOccurrences.isNotEmpty()) put("extraOccurrences", JSONArray(alarm.extraOccurrences.map(Instant::toString)))
        if (alarm.occurrenceAdjustments.isNotEmpty()) {
            put("occurrenceAdjustments", JSONArray(alarm.occurrenceAdjustments.map { move ->
                JSONObject().apply {
                    put("originalAt", move.originalAt.toString())
                    put("targetAt", move.targetAt.toString())
                    put("sequenceDate", move.sequenceDate.toString())
                    put("zoneId", move.zoneId)
                }
            }))
        }
        if (alarm.sequenceDelays.isNotEmpty()) {
            put("sequenceDelays", JSONArray(alarm.sequenceDelays.map { delay ->
                JSONObject().apply {
                    put("sequenceDate", delay.sequenceDate.toString())
                    put("from", delay.from.toString())
                    put("minutes", delay.minutes)
                    put("zoneId", delay.zoneId)
                    put("lastAt", delay.lastAt.toString())
                }
            }))
        }
        put("schedule", schedule(alarm.schedule))
    }

    private fun schedule(value: Schedule) = JSONObject().apply {
        put("type", value.type.name)
        put("time", value.time.toString())
        put("endTime", value.endTime.toString())
        put("days", JSONArray(value.days.map { it.name }))
        put("dates", JSONArray(value.dates.map(LocalDate::toString)))
        put("intervalMinutes", value.intervalMinutes)
        put("everyNDays", value.everyNDays)
        put("anchorDate", value.anchorDate.toString())
        put("oneTimeDate", value.oneTimeDate.toString())
        put("countdownAt", value.countdownAt?.toString())
        put("zoneId", value.zoneId)
        put("startDate", value.startDate?.toString())
        put("endDate", value.endDate?.toString())
        if (value.cronExpression.isNotEmpty()) put("cronExpression", value.cronExpression)
        if (value.everyNWeeks != 1) put("everyNWeeks", value.everyNWeeks)
    }

    private fun readAlarm(o: JSONObject): Alarm {
        val s = o.getJSONObject("schedule")
        val type = ScheduleType.valueOf(s.getString("type"))
        val weekInterval = s.opt("everyNWeeks")?.let { value ->
            require(value is Int) { "Invalid week interval" }
            value
        } ?: 1
        return Alarm(
            id = o.getString("id"),
            label = o.getString("label"),
            message = o.optString("message"),
            enabled = o.optBoolean("enabled", true),
            groupId = o.nullableString("groupId"),
            profileId = o.nullableString("profileId"),
            useGroupProfile = o.optBoolean("useGroupProfile", true),
            deleteAfterUse = o.optBoolean("deleteAfterUse", false),
            schedule = Schedule(
                type = type,
                time = LocalTime.parse(s.getString("time")),
                endTime = LocalTime.parse(s.getString("endTime")),
                days = s.strings("days").map(DayOfWeek::valueOf).toSet(),
                dates = s.strings("dates").map(LocalDate::parse).toSet(),
                intervalMinutes = s.optInt("intervalMinutes", 10),
                everyNDays = s.optInt("everyNDays", 1),
                anchorDate = LocalDate.parse(s.getString("anchorDate")),
                oneTimeDate = LocalDate.parse(s.getString("oneTimeDate")),
                countdownAt = s.nullableString("countdownAt")?.let(Instant::parse),
                zoneId = s.optString("zoneId"),
                startDate = s.nullableString("startDate")?.let(LocalDate::parse),
                endDate = s.nullableString("endDate")?.let(LocalDate::parse),
                cronExpression = s.optString("cronExpression"),
                everyNWeeks = weekInterval,
            ),
            overrides = o.stringMap("overrides"),
            extraOccurrences = o.strings("extraOccurrences").map { text ->
                val at = Instant.parse(text)
                require(at == Instant.ofEpochMilli(at.toEpochMilli())) { "Invalid extra ring time" }
                at
            }.also { rings ->
                require(rings.size <= MAX_EXTRA_OCCURRENCES && rings.distinct().size == rings.size) { "Invalid extra rings" }
            },
            occurrenceAdjustments = o.objects("occurrenceAdjustments").map { adjustment ->
                OccurrenceAdjustment(
                    Instant.parse(adjustment.getString("originalAt")),
                    Instant.parse(adjustment.getString("targetAt")),
                    LocalDate.parse(adjustment.getString("sequenceDate")),
                    adjustment.nullableString("zoneId")?.also { ZoneId.of(it) },
                ).also {
                    it.originalAt.toEpochMilli()
                    it.targetAt.toEpochMilli()
                }
            }.also { adjustments ->
                require(adjustments.size <= MAX_OCCURRENCE_ADJUSTMENTS && adjustments.distinctBy { it.originalAt }.size == adjustments.size) {
                    "Invalid occurrence adjustments"
                }
                require(type != ScheduleType.COUNTDOWN || adjustments.isEmpty()) { "Invalid countdown adjustment" }
                require(type != ScheduleType.ONCE || adjustments.size <= 1) { "Invalid one-time adjustment" }
            },
            sequenceDelays = readSequenceDelays(o, type),
        )
    }

    private fun readSequenceDelays(alarm: JSONObject, type: ScheduleType): List<SequenceDelay> {
        if (!alarm.has("sequenceDelays")) return emptyList()
        val delays = alarm.getJSONArray("sequenceDelays")
        require(delays.length() <= MAX_SEQUENCE_DELAYS && (delays.length() == 0 || type.supportsSequenceSkips)) {
            "Invalid sequence delays"
        }
        return List(delays.length()) { index ->
            val entry = delays.getJSONObject(index)
            val minutes = entry.get("minutes")
            require(minutes is Int && minutes in 1..MAX_SEQUENCE_DELAY_MINUTES) { "Invalid sequence delay duration" }
            val zone = ZoneId.of(entry.getString("zoneId"))
            val delay = SequenceDelay(
                sequenceDate = LocalDate.parse(entry.getString("sequenceDate")),
                from = Instant.parse(entry.getString("from")),
                minutes = minutes,
                zoneId = zone.id,
                lastAt = Instant.parse(entry.getString("lastAt")),
            )
            delay.sequenceDate.atStartOfDay(zone).toInstant().toEpochMilli()
            delay.from.toEpochMilli()
            delay.lastAt.toEpochMilli()
            // A single civil-time window can span more than 24 elapsed hours across a clock change.
            require(delay.lastAt in delay.targetAt..delay.targetAt.plusSeconds(48 * 3600L)) { "Invalid delayed sequence range" }
            delay
        }
    }

    fun event(event: ScheduledEvent) = JSONObject().apply {
        put("alarmId", event.alarmId)
        put("occurrenceAt", event.occurrenceAt)
        put("sequenceDate", event.sequenceDate)
        put("stage", event.stage.name)
        put("triggerAt", event.triggerAt)
        put("sessionId", event.sessionId)
    }

    fun readEvent(o: JSONObject) = ScheduledEvent(
        alarmId = o.getString("alarmId"),
        occurrenceAt = o.getLong("occurrenceAt"),
        sequenceDate = o.getString("sequenceDate"),
        stage = AlarmStage.valueOf(o.getString("stage")),
        triggerAt = o.getLong("triggerAt"),
        sessionId = o.nullableString("sessionId"),
    )
}

internal fun JSONObject.stringMap(key: String): Map<String, String> {
    val values = getJSONObject(key)
    return values.keys().asSequence().associateWith(values::getString)
}

internal fun JSONObject.objects(key: String): List<JSONObject> = optJSONArray(key)?.let { values ->
    (0 until values.length()).map(values::getJSONObject)
}.orEmpty()

internal fun JSONObject.strings(key: String): List<String> = optJSONArray(key)?.let { values ->
    (0 until values.length()).map(values::getString)
}.orEmpty()

internal fun JSONObject.nullableString(key: String): String? = if (isNull(key)) null else getString(key)
