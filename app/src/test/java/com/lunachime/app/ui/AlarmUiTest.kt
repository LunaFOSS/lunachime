package com.lunachime.app.ui

import android.content.Context
import android.provider.Settings
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.lunachime.app.data.AppRepository
import com.lunachime.app.data.resetRepository
import org.junit.After
import org.junit.Before
import org.junit.Rule

// Some dialog text fields need a 320 dp window to avoid a Robolectric layout loop (#8460).
abstract class AlarmUiTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Before fun use24HourClock() {
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "24")
        resetRepository(context)
    }

    @After fun clearRepository() = resetRepository(context)

    protected fun emptyRepository(): AppRepository = AppRepository.get(context)
}
