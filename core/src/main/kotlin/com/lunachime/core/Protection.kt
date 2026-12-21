package com.lunachime.core

import java.time.Duration
import java.time.Instant

/** Always evaluate against saved state before applying an edit. */
object Protection {
    fun checkModification(state: AppState, alarm: Alarm, now: Instant): ProtectionDecision {
        val settings = state.resolve(alarm)
        val minutes = settings.int("protectionMinutes")
        if (!alarm.enabled || minutes <= 0) return ProtectionDecision(true)
        val at = nextStage(alarm, settings, now.minusNanos(1)) ?: return ProtectionDecision(true)
        return if (at <= now.plusSeconds(minutes.toLong() * 60))
            ProtectionDecision(false, "This alarm is protected before it rings", at)
        else ProtectionDecision(true)
    }

    fun canModify(state: AppState, alarm: Alarm, now: Instant): Boolean = checkModification(state, alarm, now).allowed

    fun checkSkip(state: AppState, alarm: Alarm, now: Instant, inSequence: Boolean = false): ProtectionDecision {
        val settings = state.resolve(alarm)
        val protects = if (inSequence) settings.bool("protectSequenceSkips") else settings.bool("protectSkips")
        if (!protects) return ProtectionDecision(true)
        return checkModification(state, alarm, now)
    }

    private fun nextStage(alarm: Alarm, settings: ResolvedSettings, now: Instant): Instant? {
        val candidates = mutableListOf<Instant>()
        Recurrence.nextOccurrence(alarm, now)?.at?.let(candidates::add)
        if (settings.bool("pre.enabled")) {
            val lead = Duration.ofMinutes(settings.int("pre.offsetMinutes").toLong())
            Recurrence.nextOccurrence(alarm, now.plus(lead))?.at?.minus(lead)?.let(candidates::add)
        }
        if (settings.bool("post.enabled")) {
            val delay = Duration.ofMinutes(settings.int("post.offsetMinutes").toLong())
            Recurrence.nextOccurrence(alarm, now.minus(delay))?.at?.plus(delay)?.let(candidates::add)
        }
        return candidates.minOrNull()
    }
}

data class ProtectionDecision(
    val allowed: Boolean,
    val reason: String = "",
    val lockedUntil: Instant? = null,
)
