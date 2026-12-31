package com.lunachime.app.data

import com.lunachime.app.runtime.RuntimeState
import com.lunachime.app.runtime.deliveryKey
import com.lunachime.app.runtime.triggerOffset
import com.lunachime.core.Alarm
import com.lunachime.core.AlarmSkip
import com.lunachime.core.AlarmStage
import com.lunachime.core.AppState
import com.lunachime.core.Occurrence
import com.lunachime.core.Recurrence
import com.lunachime.core.resolve
import java.time.Instant

internal fun futureRingError(state: AppState, alarm: Alarm, now: Instant): String? {
    val postOffset = AlarmStage.POST.triggerOffset(state.resolve(alarm)) ?: 0L
    val next = Recurrence.nextOccurrence(alarm.copy(enabled = true), now.minusMillis(postOffset))
    return if (next == null) "Schedule has no future rings" else null
}

internal fun crossesOccurrence(alarm: Alarm, skips: List<AlarmSkip>, from: Instant, to: Instant): Boolean {
    if (to <= from) return false
    val regular = alarm.copy(extraOccurrences = emptyList())
    if (from in alarm.extraOccurrences && Recurrence.nextOccurrence(regular, from.minusNanos(1), skips)?.at != from) {
        return false
    }
    return Recurrence.nextOccurrence(regular, from, skips)?.at?.let { it <= to } == true
}

internal fun Alarm.withSavedAdjustments(saved: Alarm?): Alarm =
    copy(
        occurrenceAdjustments = saved?.takeIf { it.schedule == schedule }?.occurrenceAdjustments.orEmpty(),
        sequenceDelays = saved?.takeIf { it.schedule == schedule }?.sequenceDelays.orEmpty(),
        extraOccurrences = saved?.extraOccurrences.orEmpty(),
    )

internal fun nextAlarmOccurrence(alarm: Alarm, skips: List<AlarmSkip>, runtime: RuntimeState, now: Instant): Occurrence? {
    if (alarm.id in runtime.usedOnceAlarmIds) return null
    var after = now
    while (true) {
        val next = Recurrence.nextOccurrence(alarm, after, skips) ?: return null
        if (AlarmStage.MAIN.deliveryKey(alarm.id, next.at.toEpochMilli()) !in runtime.delivered) return next
        after = next.at
    }
}
