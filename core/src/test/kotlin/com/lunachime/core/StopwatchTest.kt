package com.lunachime.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class StopwatchTest {
    private val start = TimerClock(wallMillis = 100_000, elapsedMillis = 20_000, bootCount = 2)

    @Test fun wallClockChangesAndPausedTimeDoNotAffectTheStopwatch() {
        val running = StopwatchState().apply(StopwatchAction.START, start)
        val clockShift = TimerClock(wallMillis = 500_000, elapsedMillis = 21_000, bootCount = 2)
        val firstLap = running.apply(StopwatchAction.LAP, clockShift)
        val paused = firstLap.apply(StopwatchAction.PAUSE, clockShift.plusMillis(500))
        val resume = clockShift.plusMillis(10_000)

        assertFalse(paused.isRunning)
        assertEquals(1_500L, paused.elapsedAt(resume))
        val secondLap = paused.apply(StopwatchAction.START, resume).apply(StopwatchAction.LAP, resume.plusMillis(800))
        assertEquals(listOf(1_000L, 2_300L), secondLap.laps)
        assertEquals(StopwatchState(), secondLap.apply(StopwatchAction.RESET, resume.plusMillis(800)))
    }

    @Test fun rebootContinuesFromReconciledWallTimeThenUsesElapsedTimeAgain() {
        val beforeBoot = TimerClock(wallMillis = 55_000, elapsedMillis = 25_000, bootCount = 2)
        val running = StopwatchState().apply(StopwatchAction.START, start).reconcile(beforeBoot)
        val rebooted = TimerClock(wallMillis = 58_000, elapsedMillis = 300, bootCount = 3)
        val restarted = running.reconcile(rebooted)

        assertEquals(8_000L, restarted.elapsedAt(rebooted))
        assertEquals(8_700L, restarted.elapsedAt(TimerClock(wallMillis = 90_000, elapsedMillis = 1_000, bootCount = 3)))
    }
}
