package com.lunachime.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TimerTest {
    private val now = TimerClock(wallMillis = 1_000_000, elapsedMillis = 20_000, bootCount = 4)
    private val ready = CountdownTimer(id = "tea", label = "Tea", durationMillis = 60_000)

    @Test fun wallClockChangesPreserveTheElapsedDeadlineDuringABoot() {
        val running = ready.start(now, "first")
        val changedClock = TimerClock(wallMillis = 900_000, elapsedMillis = 30_000, bootCount = 4)

        assertEquals(50_000L, running.remainingAt(changedClock))
        val reconciled = running.reconcile(changedClock)
        assertEquals(TimerClock(950_000, 80_000, 4), reconciled.deadline)
        assertEquals(50_000L, reconciled.remainingAt(changedClock))
        assertEquals(running.runId, reconciled.runId)
    }

    @Test fun rebootRebasesADeadlineUsingWallTime() {
        val running = ready.start(now, "first")
        val rebooted = TimerClock(wallMillis = 1_040_000, elapsedMillis = 3_000, bootCount = 5)

        val reconciled = running.reconcile(rebooted)
        assertEquals(20_000L, running.remainingAt(rebooted))
        assertEquals(TimerClock(1_060_000, 23_000, 5), reconciled.deadline)
        assertEquals(12_000L, reconciled.remainingAt(TimerClock(2_000_000, 11_000, 5)))
    }

    @Test fun pauseResumeAndRestartKeepTheirRespectiveDurations() {
        val running = ready.start(now, "first")
        val paused = running.pause(now.plusMillis(15_000))
        assertEquals(TimerStatus.PAUSED, paused.status)
        assertNull(paused.deadline)
        assertNull(paused.runId)
        assertEquals(45_000L, paused.remainingAt(now.plusMillis(100_000)))

        val resumed = paused.start(now.plusMillis(100_000), "second")
        assertEquals("second", resumed.runId)
        assertEquals(now.plusMillis(145_000), resumed.deadline)
        val restarted = resumed.restart(now.plusMillis(105_000), "third")
        assertEquals(now.plusMillis(165_000), restarted.deadline)
        assertEquals("third", restarted.runId)
        assertEquals(ready, restarted.reset())
    }

    @Test fun anExpiredTimerStaysEligibleForDeliveryUntilFinished() {
        val running = ready.start(now, "first")
        val end = now.plusMillis(60_000)
        assertEquals(1L, running.remainingAt(now.plusMillis(59_999)))
        assertEquals(0L, running.remainingAt(end))
        assertEquals(0L, running.remainingAt(TimerClock(1_070_000, 3_000, 5)))
        assertEquals(TimerStatus.RUNNING, running.reconcile(end).status)
        assertTrue(runCatching { running.pause(end) }.isFailure)

        val finished = running.finish()
        assertEquals(TimerStatus.FINISHED, finished.status)
        assertEquals("first", finished.runId)
        assertTrue(finished.noticePending)
        assertFalse(finished.restart(end, "second").noticePending)
    }
}
