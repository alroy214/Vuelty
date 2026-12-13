package com.vuelty.travel

import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TravelIntervalTest {
    private val berlin = ZoneId.of("Europe/Berlin")

    @Test fun durationUsesBothZonesAndExplicitDates() {
        val outbound = TravelInterval(
            endpoint("2026-12-10T23:45", ZoneId.of("Europe/London")),
            endpoint("2026-12-11T03:15", ZoneId.of("Asia/Jerusalem"))
        )
        assertEquals(Duration.ofMinutes(90), outbound.duration)
    }

    @Test fun overlapUsesInstantsAndDoesNotCountTouchingEndpoints() {
        val travel = TravelInterval(endpoint("2026-12-10T23:30"), endpoint("2026-12-11T01:10"))
        val overlap = TravelInterval(endpoint("2026-12-11T00:00"), endpoint("2026-12-11T00:15"))
        val adjacent = TravelInterval(endpoint("2026-12-11T01:10"), endpoint("2026-12-11T02:00"))
        assertTrue(travel.overlaps(overlap))
        assertFalse(travel.overlaps(adjacent))
    }

    @Test(expected = IllegalArgumentException::class)
    fun skippedClockTimeIsRejected() {
        TravelEndpoint.resolve(LocalDateTime.parse("2026-03-29T02:30"), berlin, ZoneOffset.ofHours(1))
    }

    @Test(expected = IllegalArgumentException::class)
    fun repeatedTimeWithoutAnOffsetIsRejected() {
        endpoint("2026-10-25T02:30")
    }

    @Test fun repeatedTimeCanRepresentTwoDistinctInstants() {
        val time = LocalDateTime.parse("2026-10-25T02:30")
        val first = TravelEndpoint.resolve(time, berlin, ZoneOffset.ofHours(2))
        val second = TravelEndpoint.resolve(time, berlin, ZoneOffset.ofHours(1))
        assertEquals(Duration.ofHours(1), TravelInterval(first, second).duration)
    }

    @Test(expected = IllegalArgumentException::class)
    fun earlierArrivalInstantIsRejectedEvenIfLocalClockIsLater() {
        TravelInterval(
            endpoint("2026-12-10T12:00", ZoneId.of("Europe/London")),
            endpoint("2026-12-10T13:00", ZoneId.of("Asia/Jerusalem"))
        )
    }

    private fun endpoint(time: String, zone: ZoneId = berlin): TravelEndpoint =
        TravelEndpoint.resolve(LocalDateTime.parse(time), zone)
}
