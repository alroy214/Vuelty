package com.vuelty.travel

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

sealed interface PlannedOvernightRead {
    data object Legacy : PlannedOvernightRead
    data object Unsupported : PlannedOvernightRead
    data class Explicit(val start: LocalDateTime, val endExclusive: LocalDateTime) : PlannedOvernightRead
}

internal fun plannedOvernightKey(tripId: String, eventId: String): String =
    "planned-end-date:1:${tripId.length}:$tripId:$eventId"

internal fun decodePlannedOvernight(row: EventRow, value: String): PlannedOvernightRead {
    if (value.length != 12 || !value.startsWith("1|")) return PlannedOvernightRead.Unsupported
    return runCatching {
        val startDate = LocalDate.parse(row.date)
        val endDate = LocalDate.parse(value.substring(2))
        val endClock = row.end ?: return PlannedOvernightRead.Unsupported
        if (endDate <= startDate || endDate.year !in 1..9999 || "1|$endDate" != value) {
            return PlannedOvernightRead.Unsupported
        }
        PlannedOvernightRead.Explicit(
            startDate.atTime(LocalTime.parse(row.start)), endDate.atTime(LocalTime.parse(endClock)),
        )
    }.getOrElse { PlannedOvernightRead.Unsupported }
}
