package com.lunachime.app.ui

import androidx.compose.runtime.Composable
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

internal fun formatTime(value: LocalTime, use24Hour: Boolean): String =
    value.format(DateTimeFormatter.ofPattern(if (use24Hour) "HH:mm" else "h:mm a"))

internal fun formatDateTime(value: ZonedDateTime, use24Hour: Boolean): String =
    value.format(DateTimeFormatter.ofPattern("EEE, MMM d · ")) + formatTime(value.toLocalTime(), use24Hour)

@Composable
internal fun time(value: LocalTime, prefs: Map<String, String>): String = formatTime(value, use24Hour(prefs))

@Composable
internal fun clock(instant: Instant, prefs: Map<String, String>): String =
    time(instant.atZone(ZoneId.systemDefault()).toLocalTime(), prefs)

@Composable
internal fun dateTime(instant: Instant, prefs: Map<String, String>): String =
    formatDateTime(instant.atZone(ZoneId.systemDefault()), use24Hour(prefs))
