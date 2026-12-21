package com.lunachime.app.data

import com.lunachime.core.AppState
import org.json.JSONArray

private const val PINNED_ALARMS = "pinnedAlarmIds"

internal fun AppState.pinnedAlarmIds(): List<String> {
    val stored = preferences[PINNED_ALARMS] ?: return emptyList()
    val pins = runCatching { JSONArray(stored) }.getOrNull() ?: return emptyList()
    val alarmIds = alarms.mapTo(HashSet()) { it.id }
    return (0 until pins.length()).asSequence()
        .mapNotNull { pins.opt(it) as? String }
        .filter { it in alarmIds }
        .distinct()
        .toList()
}

internal fun AppState.withPinnedAlarmIds(ids: List<String>): AppState = copy(
    preferences = if (ids.isEmpty()) preferences - PINNED_ALARMS
        else preferences + (PINNED_ALARMS to JSONArray(ids).toString()),
)
