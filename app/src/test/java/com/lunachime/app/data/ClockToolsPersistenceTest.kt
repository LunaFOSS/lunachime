package com.lunachime.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lunachime.core.StopwatchAction
import com.lunachime.core.StopwatchState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ClockToolsPersistenceTest {
    private lateinit var context: Context
    private lateinit var repository: AppRepository

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext<Context>().createDeviceProtectedStorageContext()
        resetRepository(context)
        repository = AppRepository.get(context)
    }

    @After fun tearDown() = resetRepository(context)

    @Test fun stopwatchPersistsRunningStateAndLapsOutsideAlarmBackup() {
        val backup = repository.exportJson()
        repository.updateStopwatch(StopwatchAction.START).getOrThrow()
        repository.updateStopwatch(StopwatchAction.LAP).getOrThrow()
        val stopwatch = repository.runtime.value.stopwatch
        assertTrue(stopwatch.isRunning)
        assertEquals(1, stopwatch.laps.size)
        assertEquals(backup, repository.exportJson())

        resetRepositoryInstance()
        repository = AppRepository.get(context)
        assertEquals(stopwatch, repository.runtime.value.stopwatch)
        repository.importJson(backup).getOrThrow()
        assertTrue(repository.runtime.value.stopwatch.isRunning)
        assertEquals(stopwatch.laps, repository.runtime.value.stopwatch.laps)
        repository.updateStopwatch(StopwatchAction.PAUSE).getOrThrow()
        assertFalse(repository.runtime.value.stopwatch.isRunning)
        repository.updateStopwatch(StopwatchAction.RESET).getOrThrow()
        assertEquals(StopwatchState(), repository.runtime.value.stopwatch)
    }

    @Test fun worldClockMutationsPreserveOtherCitiesAndBackupRestoresThem() {
        val tokyo = ZoneId.of("Asia/Tokyo")
        val newYork = ZoneId.of("America/New_York")
        repository.setWorldClockZone(tokyo, true).getOrThrow()
        repository.setWorldClockZone(newYork, true).getOrThrow()
        repository.setWorldClockZone(tokyo, true).getOrThrow()
        assertEquals(listOf(tokyo, newYork), worldClockZones(repository.state.value.preferences))
        val backup = repository.exportJson()

        repository.setWorldClockZone(tokyo, false).getOrThrow()
        assertEquals(listOf(newYork), worldClockZones(repository.state.value.preferences))
        repository.importJson(backup).getOrThrow()
        assertEquals(listOf(tokyo, newYork), worldClockZones(repository.state.value.preferences))
    }
}
