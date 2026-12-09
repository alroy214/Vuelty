package com.vuelty.travel

import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test

class TravelIntervalStorageTest {
    private val berlin = ZoneId.of("Europe/Berlin")

    @Test fun roundTripsEachEndpointsZoneAndLocalDate() {
        val interval = TravelInterval(
            TravelEndpoint.resolve(LocalDateTime.parse("2026-12-11T00:30"), ZoneId.of("Asia/Tokyo")),
            TravelEndpoint.resolve(LocalDateTime.parse("2026-12-10T19:00"), ZoneId.of("Pacific/Honolulu"))
        )
        val record = TravelIntervalStorage.encode(interval)
        assertEquals(
            "1|2026-12-11T00:30|Asia/Tokyo|+09:00|2026-12-10T19:00|Pacific/Honolulu|-10:00",
            record
        )
        assertEquals(TravelIntervalStorage.Read.Resolved(interval), TravelIntervalStorage.decode(record))
    }

    @Test fun roundTripsBothOccurrencesOfRepeatedClockTime() {
        val local = LocalDateTime.parse("2026-10-25T02:30")
        val interval = TravelInterval(
            TravelEndpoint.resolve(local, berlin, ZoneOffset.ofHours(2)),
            TravelEndpoint.resolve(local, berlin, ZoneOffset.ofHours(1))
        )
        assertEquals(
            TravelIntervalStorage.Read.Resolved(interval),
            TravelIntervalStorage.decode(TravelIntervalStorage.encode(interval))
        )
    }

    @Test fun legacyMissingValueIsNotAnInvalidRecord() {
        assertEquals(TravelIntervalStorage.Read.Legacy, TravelIntervalStorage.decode(null))
        assertEquals(TravelIntervalStorage.Read.Invalid, TravelIntervalStorage.decode(""))
    }

    @Test fun rejectsCorruptionUnknownSchemaAndInvalidClockValues() {
        val bad = listOf(
            "2|2026-12-11T00:30|Asia/Tokyo|+09:00|2026-12-11T01:30|Asia/Tokyo|+09:00",
            "1|2026-03-29T02:30|Europe/Berlin|+01:00|2026-03-29T03:30|Europe/Berlin|+02:00",
            "1|2026-12-11T01:30|Asia/Tokyo|+09:00|2026-12-11T00:30|Asia/Tokyo|+09:00",
            "1|2026-12-11T00:30|Not/AZone|+09:00|2026-12-11T01:30|Asia/Tokyo|+09:00",
            "1|2026-12-11T00:30|Asia/Tokyo|+08:00|2026-12-11T01:30|Asia/Tokyo|+09:00",
            "1|2026-12-11T00:30|Asia/Tokyo|+09:00|2026-12-11T01:30|Asia/Tokyo|+09:00|unexpected",
            "x".repeat(257)
        )
        for (value in bad) {
            assertEquals(value, TravelIntervalStorage.Read.Invalid, TravelIntervalStorage.decode(value))
        }
    }
}
