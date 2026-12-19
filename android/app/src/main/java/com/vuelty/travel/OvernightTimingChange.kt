package com.vuelty.travel

import java.time.LocalDate

/** One stored row, its versioned end-date marker, and its two proven endpoints. */
internal data class OvernightTimingState(
    val row: EventRow,
    val marker: String,
    val timing: TravelInterval,
)

/** Prepared inside the exact read transaction; does not itself grant write authority. */
internal class OvernightTimingChange(
    val trip: TripRow,
    val before: OvernightTimingState,
    val after: OvernightTimingState,
) {
    /** The inverse targets only the exact state committed by the preceding operation. */
    fun inverse(): OvernightTimingChange? =
        if (trip.revision >= Long.MAX_VALUE - 1) null
        else OvernightTimingChange(trip.copy(revision = trip.revision + 1), after, before)
}

internal fun prepareOvernightTimingChange(
    trip: TripRow,
    row: EventRow,
    marker: String,
    saved: TravelInterval,
    candidate: TravelInterval,
): OvernightTimingChange? {
    if (trip.demo || trip.revision < 0 || trip.revision >= Long.MAX_VALUE - 1 ||
        row.tripId != trip.id || row.locked || row.travelTiming != null || saved == candidate
    ) return null
    if (candidate.start.localTime.toLocalDate() != saved.start.localTime.toLocalDate() ||
        candidate.start.zone != saved.start.zone ||
        candidate.end.zone != saved.end.zone
    ) return null
    val dates = LocalDate.parse(trip.start)..LocalDate.parse(trip.end)
    if (candidate.start.localTime.toLocalDate() !in dates || candidate.end.localTime.toLocalDate() !in dates) return null
    if (!matchesStoredTiming(row, marker, saved)) return null
    val updated = row.copy(
        start = candidate.start.localTime.toLocalTime().toString(),
        end = candidate.end.localTime.toLocalTime().toString(),
    )
    val nextMarker = "1|${candidate.end.localTime.toLocalDate()}"
    if (!matchesStoredTiming(updated, nextMarker, candidate)) return null
    return OvernightTimingChange(trip, OvernightTimingState(row, marker, saved),
        OvernightTimingState(updated, nextMarker, candidate))
}

private fun matchesStoredTiming(row: EventRow, marker: String, timing: TravelInterval): Boolean {
    val explicit = decodePlannedOvernight(row, marker) as? PlannedOvernightRead.Explicit ?: return false
    val zones = mapOf(timing.start.localTime.toLocalDate() to timing.start.zone, timing.end.localTime.toLocalDate() to timing.end.zone)
    return resolveOvernightIcsExportTiming(explicit, zones) == timing
}
