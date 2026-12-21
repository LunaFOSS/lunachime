package com.lunachime.core

const val MAX_STOPWATCH_LAPS = 1_000

enum class StopwatchAction { START, PAUSE, LAP, RESET }

data class StopwatchState(
    val elapsedMillis: Long = 0,
    val runningSince: TimerClock? = null,
    val laps: List<Long> = emptyList(),
    val runId: String? = null,
) {
    init {
        require(if (runningSince == null) runId == null else !runId.isNullOrBlank()) { "Invalid stopwatch run ID" }
        require(elapsedMillis >= 0) { "Invalid stopwatch duration" }
        require(laps.size <= MAX_STOPWATCH_LAPS && laps.all { it in 0..elapsedMillis } &&
            laps.zipWithNext().all { (first, second) -> first <= second }) { "Invalid stopwatch laps" }
    }

    val isRunning: Boolean get() = runningSince != null

    fun elapsedAt(now: TimerClock): Long {
        val start = runningSince ?: return elapsedMillis
        val sameBoot = start.matchesBoot(now)
        val from = if (sameBoot) start.elapsedMillis else start.wallMillis
        val to = if (sameBoot) now.elapsedMillis else now.wallMillis
        if (to <= from) return elapsedMillis
        val duration = to - from
        return if (duration < 0 || duration > Long.MAX_VALUE - elapsedMillis) Long.MAX_VALUE else elapsedMillis + duration
    }

    fun apply(action: StopwatchAction, now: TimerClock): StopwatchState = when (action) {
        StopwatchAction.START -> if (isRunning) this else copy(runningSince = now, runId = newId())
        StopwatchAction.PAUSE -> if (!isRunning) this else copy(elapsedMillis = elapsedAt(now), runningSince = null, runId = null)
        StopwatchAction.LAP -> if (isRunning && laps.size < MAX_STOPWATCH_LAPS) {
            val elapsed = elapsedAt(now)
            copy(elapsedMillis = elapsed, runningSince = now, laps = laps + elapsed)
        } else this
        StopwatchAction.RESET -> StopwatchState()
    }

    fun reconcile(now: TimerClock): StopwatchState {
        val start = runningSince ?: return this
        if (!start.matchesBoot(now)) return copy(elapsedMillis = elapsedAt(now), runningSince = now)
        val wallStart = now.wallMillis - (now.elapsedMillis - start.elapsedMillis).coerceAtLeast(0L)
        if (wallStart in start.wallMillis - 999L..start.wallMillis + 999L) return this
        return copy(runningSince = start.copy(wallMillis = wallStart))
    }
}
