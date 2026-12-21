package com.lunachime.app.runtime

import android.content.BroadcastReceiver
import android.content.Context
import android.os.PowerManager
import java.util.concurrent.Executors

internal val runtimeExecutor = Executors.newSingleThreadExecutor { runnable ->
    Thread(runnable, "Luna Chime alarms").apply { isDaemon = true }
}

// Only time-critical deliveries need to keep the CPU awake past onReceive.
internal fun BroadcastReceiver.dispatch(context: Context, wakeTag: String? = null, block: () -> Unit) {
    val wake = wakeTag?.let {
        context.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LunaChime:$it")
            .apply { acquire(20_000) }
    }
    val pending = goAsync()
    runtimeExecutor.execute {
        try {
            block()
        } finally {
            if (wake?.isHeld == true) wake.release()
            pending.finish()
        }
    }
}
