package com.lunachime.app.runtime

import android.text.format.DateUtils

// DateUtils needs explicit hour flags to honor the app setting independently of Android.
@Suppress("DEPRECATION")
internal fun notificationClockFormat(preferences: Map<String, String>): Int = when (preferences["clock24"]) {
    "true" -> DateUtils.FORMAT_24HOUR
    "false" -> DateUtils.FORMAT_12HOUR
    else -> 0
}

internal enum class NotificationType(val label: String, val key: String, val channelId: String) {
    UPCOMING_ALARMS("Upcoming alarms", "notifyUpcomingAlarms", "lunachime_upcoming_alarms_v1"),
    MISSED_ALARMS("Missed alarms", "notifyMissedAlarms", "lunachime_missed_v1"),
    RUNNING_TIMERS("Running timers", "notifyRunningTimers", "lunachime_running_timers_v1"),
    RUNNING_STOPWATCH("Running stopwatch", "notifyRunningStopwatch", "lunachime_stopwatch_v1"),
    FINISHED_TIMERS("Timer completion", "notifyFinishedTimers", "lunachime_timer_v1"),
    REMINDERS("Reminders", "notifyReminders", "lunachime_reminders_v2");

    fun enabled(preferences: Map<String, String>): Boolean = preferences[key]?.toBooleanStrictOrNull() ?: true
}
