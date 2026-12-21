package com.lunachime.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.lunachime.app.data.AppRepository
import com.lunachime.app.runtime.AlarmRuntime
import com.lunachime.app.runtime.ReminderDelivery
import com.lunachime.app.runtime.StopwatchNotification
import com.lunachime.app.runtime.TimerDelivery
import com.lunachime.app.ui.LunaChimeApp
import com.lunachime.app.ui.LunaChimeTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            var repository by remember { mutableStateOf<AppRepository?>(null) }
            var startupError by remember { mutableStateOf<String?>(null) }
            LaunchedEffect(Unit) {
                val repo = withContext(Dispatchers.IO) { AppRepository.get(applicationContext) }
                lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    startupError = withContext(Dispatchers.IO) {
                        val alarms = runCatching { AlarmRuntime.resume(applicationContext) }
                        val timers = runCatching { TimerDelivery.refresh(applicationContext) }
                        val reminders = runCatching { ReminderDelivery.refresh(applicationContext) }
                        val stopwatch = runCatching { StopwatchNotification.refresh(applicationContext) }
                        alarms.exceptionOrNull()?.let { "Could not restore alarm delivery: ${it.message}" }
                            ?: timers.exceptionOrNull()?.let { "Could not restore timers: ${it.message}" }
                            ?: reminders.exceptionOrNull()?.let { "Could not restore reminders: ${it.message}" }
                            ?: stopwatch.exceptionOrNull()?.let { "Could not restore stopwatch: ${it.message}" }
                    }
                    repository = repo
                }
            }
            val repo = repository
            if (repo == null) {
                LunaChimeTheme {
                    Surface {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    }
                }
            } else {
                LunaChimeApp(repo, startupError, launchAction = intent.action)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        visibleInstances++
    }

    override fun onStop() {
        visibleInstances--
        super.onStop()
    }

    companion object {
        const val SHOW_ALARM_HISTORY = "com.lunachime.SHOW_ALARM_HISTORY"
        const val SHOW_TIMERS = "com.lunachime.SHOW_TIMERS"
        const val SHOW_UPCOMING = "com.lunachime.SHOW_UPCOMING"
        const val SHOW_REMINDERS = "com.lunachime.SHOW_REMINDERS"
        const val SHOW_STOPWATCH = "com.lunachime.SHOW_STOPWATCH"
        private var visibleInstances = 0
        internal val isVisible: Boolean get() = visibleInstances > 0
    }
}
