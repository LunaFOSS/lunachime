package com.lunachime.app.runtime

import com.lunachime.core.Alarm
import com.lunachime.core.AlarmSkip
import com.lunachime.core.AlarmStage
import com.lunachime.core.AppState
import com.lunachime.core.Occurrence
import com.lunachime.core.ResolvedSettings
import com.lunachime.core.SkipKind
import com.lunachime.core.resolve

internal fun AlarmStage.triggerOffset(settings: ResolvedSettings): Long? = when (this) {
    AlarmStage.MAIN -> 0L
    AlarmStage.PRE -> if (settings.bool("pre.enabled")) -settings.int("pre.offsetMinutes") * 60_000L else null
    AlarmStage.POST -> if (settings.bool("post.enabled")) settings.int("post.offsetMinutes") * 60_000L else null
}

internal fun AlarmStage.slot(alarmId: String) = "$alarmId:$name"

internal fun AlarmStage.deliveryKey(alarmId: String, occurrenceAt: Long) = "$alarmId:$occurrenceAt:$name"

// A remainder skip also cancels post-alarms whose parent has already rung.
internal fun AlarmStage.skipsForStage(skips: List<AlarmSkip>): List<AlarmSkip> =
    if (this == AlarmStage.MAIN) skips else skips.map { if (it.kind == SkipKind.REMAINDER) it.copy(at = null) else it }

internal class AlarmRule(
    val alarm: Alarm,
    val stage: AlarmStage,
    val offsetMillis: Long,
    val skips: List<AlarmSkip>,
) {
    val slot get() = stage.slot(alarm.id)

    fun key(occurrence: Occurrence) = stage.deliveryKey(alarm.id, occurrence.at.toEpochMilli())

    fun event(occurrence: Occurrence): ScheduledEvent {
        val at = occurrence.at.toEpochMilli()
        return ScheduledEvent(alarm.id, at, occurrence.sequenceDate.toString(), stage, at + offsetMillis)
    }
}

internal fun alarmRules(
    state: AppState,
    usedOnceAlarmIds: Set<String>,
    alarmId: String? = null,
): Sequence<AlarmRule> = sequence {
    val skipsByAlarm = state.skips.groupBy { it.alarmId }
    for (alarm in state.alarms) {
        if (!alarm.enabled || (alarmId != null && alarm.id != alarmId)) continue
        val settings = state.resolve(alarm)
        val skips = skipsByAlarm[alarm.id].orEmpty()
        for (stage in AlarmStage.entries) {
            if (stage != AlarmStage.POST && alarm.id in usedOnceAlarmIds) continue
            val offset = stage.triggerOffset(settings) ?: continue
            yield(AlarmRule(alarm, stage, offset, stage.skipsForStage(skips)))
        }
    }
}
