package com.lunachime.app.data

import java.time.ZoneId

internal const val WORLD_CLOCK_ZONES = "worldClockZones"
internal val worldClockZoneIds: Set<String> = ZoneId.getAvailableZoneIds() + "UTC"

internal fun worldClockZones(preferences: Map<String, String>): List<ZoneId> = preferences[WORLD_CLOCK_ZONES].orEmpty()
    .lineSequence()
    .filter { it in worldClockZoneIds }
    .distinct()
    .map(ZoneId::of)
    .toList()
