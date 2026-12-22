package com.vuelty.travel

import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * A resolved travel endpoint, retaining the local representation instead of relying on the
 * device zone. A repeated DST time needs an explicit offset; a skipped time is invalid.
 */
internal data class TravelEndpoint(
    val localTime: LocalDateTime,
    val zone: ZoneId,
    val offset: ZoneOffset
) {
    init {
        require(offset in zone.rules.getValidOffsets(localTime)) {
            "Offset is invalid for the local time and zone"
        }
    }

    val instant: Instant get() = localTime.toInstant(offset)

    companion object {
        fun resolve(localTime: LocalDateTime, zone: ZoneId, offset: ZoneOffset? = null): TravelEndpoint {
            val resolved = offset ?: requireNotNull(zone.rules.getValidOffsets(localTime).singleOrNull()) {
                "Local time is skipped or ambiguous; use a valid time and explicit offset when needed"
            }
            return TravelEndpoint(localTime, zone, resolved)
        }
    }
}

/** Half-open interval on the timeline, possibly spanning local dates and zones. */
internal data class TravelInterval(val start: TravelEndpoint, val end: TravelEndpoint) {
    init {
        require(end.instant.isAfter(start.instant)) { "Travel interval must have positive duration" }
    }

    val duration: Duration get() = Duration.between(start.instant, end.instant)

    fun overlaps(other: TravelInterval): Boolean =
        start.instant.isBefore(other.end.instant) && other.start.instant.isBefore(end.instant)
}
