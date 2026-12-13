package com.vuelty.travel

import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class TripDayClockTest {
    @Test
    fun onlyExplicitNamedZoneSearchAndNoDefaultSuggestions() {
        assertTrue(findTripDayZones("").isEmpty())
        assertTrue(findTripDayZones("U").isEmpty())
        assertTrue(findTripDayZones("+09:00").isEmpty())
        assertEquals(listOf("America/New_York"), findTripDayZones("new york"))
        assertEquals("Asia/Tokyo", findTripDayZones("Asia/Tokyo").first())
        assertEquals(listOf("UTC"), findTripDayZones("UTC"))
        assertNull(ConfirmedDayZone.parse("+09:00"))
    }

    @Test
    fun exactDateOffsetsExposeDstAndNeverConfirmASkippedCivilDay() {
        val eastern = ZoneId.of("America/New_York")
        assertEquals(TripDayClockOffsets(ZoneOffset.of("-05:00"), ZoneOffset.of("-04:00")),
            tripDayClockOffsets(LocalDate.of(2026, 3, 8), eastern))
        assertEquals(TripDayClockOffsets(ZoneOffset.of("-04:00"), ZoneOffset.of("-05:00")),
            tripDayClockOffsets(LocalDate.of(2026, 11, 1), eastern))
        assertEquals(TripDayClockOffsets(ZoneOffset.of("+09:00"), ZoneOffset.of("+09:00")),
            tripDayClockOffsets(LocalDate.of(2026, 11, 1), ZoneId.of("Asia/Tokyo")))
        assertNull(tripDayClockOffsets(LocalDate.of(2011, 12, 30), ZoneId.of("Pacific/Apia")))
        assertEquals("UTC", displayTripDayOffset(ZoneOffset.UTC))
    }
}
