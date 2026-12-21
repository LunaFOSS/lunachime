package com.lunachime.app.runtime

import android.content.Intent
import android.os.Looper
import java.util.concurrent.TimeUnit
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAlarmManager

internal fun awaitRuntimeBroadcast() {
    shadowOf(Looper.getMainLooper()).idle()
    runtimeExecutor.submit {}.get(5, TimeUnit.SECONDS)
}

// Robolectric exposes the pending intent only through the operation field.
@Suppress("DEPRECATION")
internal val ShadowAlarmManager.ScheduledAlarm.broadcastIntent: Intent?
    get() = operation?.let { shadowOf(it).savedIntent }
