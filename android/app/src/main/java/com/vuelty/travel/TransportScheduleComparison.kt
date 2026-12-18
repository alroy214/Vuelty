package com.vuelty.travel

import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime

/** Traveler-entered schedule, not a provider quote, routing estimate, or booking. */
internal data class ManualTransportSchedule(
    val origin: String,
    val destination: String,
    val departure: ZonedDateTime,
    val arrival: ZonedDateTime,
) {
    fun travelTime(): Duration? {
        val start = TravelEndpoint(departure.toLocalDateTime(), departure.zone, departure.offset)
        val end = TravelEndpoint(arrival.toLocalDateTime(), arrival.zone, arrival.offset)
        if (!end.instant.isAfter(start.instant)) return null
        return TravelInterval(start, end).duration.takeIf { it <= Duration.ofDays(7) }
    }
}

internal data class ManualTransportDurationComparison(
    val first: Duration,
    val second: Duration,
) {
    val difference: Duration get() = first.minus(second).abs()
    val shorterOption: Int? get() = when {
        first < second -> 1
        second < first -> 2
        else -> null
    }
}

/** Same explicitly selected endpoints and origin-local comparison date only. */
internal fun compareTransportSchedule(
    first: ManualTransportSchedule,
    second: ManualTransportSchedule,
    selectedDate: LocalDate,
): ManualTransportDurationComparison? {
    if (first.origin.isBlank() || first.destination.isBlank() || first.origin == first.destination ||
        first.origin != second.origin || first.destination != second.destination ||
        first.departure.zone != second.departure.zone || first.arrival.zone != second.arrival.zone ||
        first.departure.toLocalDate() != selectedDate || second.departure.toLocalDate() != selectedDate
    ) return null
    return ManualTransportDurationComparison(first.travelTime() ?: return null, second.travelTime() ?: return null)
}

/** A gap is invalid. A repeated local time requires the traveler to choose an offset. */
internal fun resolveTransportClock(
    local: LocalDateTime,
    zone: ZoneId,
    chosenOffset: ZoneOffset? = null,
): ZonedDateTime? {
    val endpoint = try {
        TravelEndpoint.resolve(local, zone, chosenOffset)
    } catch (_: IllegalArgumentException) {
        return null
    }
    return ZonedDateTime.ofStrict(endpoint.localTime, endpoint.offset, endpoint.zone)
}
