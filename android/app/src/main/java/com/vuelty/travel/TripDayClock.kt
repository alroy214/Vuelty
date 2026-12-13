package com.vuelty.travel

import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

internal data class TripDayClockRequest(val tripId: String, val date: LocalDate, val revision: Long)

private val tripClockRegions = setOf("Africa", "America", "Antarctica", "Arctic", "Asia", "Atlantic", "Australia",
    "Europe", "Indian", "Pacific")
private val tripClockZoneIds by lazy {
    ZoneId.getAvailableZoneIds().filter { it == "UTC" || it.substringBefore('/') in tripClockRegions }.sorted()
}

internal fun findTripDayZones(query: String): List<String> {
    val input = query.trim().replace('_', ' ').lowercase(Locale.ROOT)
    if (input.length !in 2..128) return emptyList()
    return tripClockZoneIds.asSequence()
        .filter { it.replace('_', ' ').lowercase(Locale.ROOT).contains(input) }
        .sortedWith(compareBy<String> { !it.replace('_', ' ').equals(input, ignoreCase = true) }.thenBy { it })
        .take(8).toList()
}

internal data class TripDayClockOffsets(val start: ZoneOffset, val end: ZoneOffset)

internal fun tripDayClockOffsets(date: LocalDate, zone: ZoneId): TripDayClockOffsets? = runCatching {
    val first = date.atStartOfDay(zone)
    if (first.toLocalDate() != date) return null
    val last = date.plusDays(1).atStartOfDay(zone).toInstant().minusNanos(1).atZone(zone)
    if (last.toLocalDate() != date) return null
    TripDayClockOffsets(first.offset, last.offset)
}.getOrNull()

internal fun displayTripDayOffset(offset: ZoneOffset) = if (offset == ZoneOffset.UTC) "UTC" else "UTC${offset.id}"
