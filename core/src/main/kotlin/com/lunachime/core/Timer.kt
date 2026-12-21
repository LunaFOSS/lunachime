package com.lunachime.core

const val MAX_TIMERS = 50
const val MAX_TIMER_LABEL_LENGTH = 80
const val MAX_TIMER_DURATION_MILLIS = 359_999_000L

data class TimerClock(val wallMillis: Long, val elapsedMillis: Long, val bootCount: Int) {
    init {
        require(elapsedMillis >= 0) { "Invalid elapsed time" }
        require(bootCount >= -1) { "Invalid boot count" }
    }

    fun matchesBoot(other: TimerClock): Boolean = bootCount >= 0 && bootCount == other.bootCount

    fun plusMillis(durationMillis: Long): TimerClock = copy(
        wallMillis = Math.addExact(wallMillis, durationMillis),
        elapsedMillis = Math.addExact(elapsedMillis, durationMillis),
    )
}

enum class TimerStatus { READY, RUNNING, PAUSED, FINISHED }

data class CountdownTimer(
    val id: String = newId(),
    val label: String = "",
    val durationMillis: Long,
    val status: TimerStatus = TimerStatus.READY,
    val remainingMillis: Long = durationMillis,
    val deadline: TimerClock? = null,
    val runId: String? = null,
    val noticePending: Boolean = false,
) {
    init {
        require(id.isNotBlank()) { "Empty timer ID" }
        require(label.length <= MAX_TIMER_LABEL_LENGTH) { "Timer name exceeds $MAX_TIMER_LABEL_LENGTH characters" }
        require(durationMillis in 1..MAX_TIMER_DURATION_MILLIS) { "Invalid timer duration" }
        require(remainingMillis in 0..durationMillis) { "Invalid timer remaining time" }
        require((deadline != null) == (status == TimerStatus.RUNNING)) { "Invalid timer deadline" }
        require(if (status == TimerStatus.RUNNING || status == TimerStatus.FINISHED) !runId.isNullOrBlank() else runId == null) { "Invalid timer run ID" }
        require(!noticePending || status == TimerStatus.FINISHED) { "Invalid timer notification state" }
        require(when (status) {
            TimerStatus.READY -> remainingMillis == durationMillis
            TimerStatus.RUNNING, TimerStatus.PAUSED -> remainingMillis > 0
            TimerStatus.FINISHED -> remainingMillis == 0L
        }) { "Invalid timer state" }
    }

    fun remainingAt(now: TimerClock): Long {
        val target = deadline ?: return remainingMillis
        return if (target.matchesBoot(now)) remainingUntil(target.elapsedMillis, now.elapsedMillis)
        else remainingUntil(target.wallMillis, now.wallMillis)
    }

    private fun remainingUntil(target: Long, now: Long): Long {
        if (now >= target) return 0L
        val difference = target - now
        return if (difference < 0) remainingMillis else difference.coerceAtMost(remainingMillis)
    }

    fun start(now: TimerClock, runId: String): CountdownTimer {
        check(status == TimerStatus.READY || status == TimerStatus.PAUSED) { "Timer cannot start" }
        return beginRun(now, runId, remainingMillis)
    }

    fun pause(now: TimerClock): CountdownTimer {
        check(status == TimerStatus.RUNNING) { "Timer is not running" }
        val remaining = remainingAt(now)
        check(remaining > 0) { "Timer has finished" }
        return copy(status = TimerStatus.PAUSED, remainingMillis = remaining, deadline = null, runId = null)
    }

    fun restart(now: TimerClock, runId: String): CountdownTimer = beginRun(now, runId, durationMillis)

    private fun beginRun(now: TimerClock, runId: String, duration: Long): CountdownTimer = copy(
        status = TimerStatus.RUNNING,
        remainingMillis = duration,
        deadline = now.plusMillis(duration),
        runId = runId,
        noticePending = false,
    )

    fun reset(): CountdownTimer = copy(
        status = TimerStatus.READY,
        remainingMillis = durationMillis,
        deadline = null,
        runId = null,
        noticePending = false,
    )

    fun finish(): CountdownTimer {
        check(status == TimerStatus.RUNNING) { "Timer is not running" }
        return copy(status = TimerStatus.FINISHED, remainingMillis = 0, deadline = null, noticePending = true)
    }

    fun reconcile(now: TimerClock): CountdownTimer {
        val target = deadline ?: return this
        val remaining = remainingAt(now)
        if (remaining == 0L) return this
        val adjusted = if (target.matchesBoot(now)) {
            target.copy(wallMillis = Math.addExact(now.wallMillis, remaining))
        } else now.plusMillis(remaining)
        return if (adjusted == target) this else copy(deadline = adjusted)
    }
}
