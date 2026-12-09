package com.vuelty.travel

import java.time.Duration.ofHours
import java.time.Duration.ofMinutes
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CalendarDayProjectionTest {
    private val utc = ZoneOffset.UTC
    private val berlin = ZoneId.of("Europe/Berlin")

    @Test fun clipsOvernightEventIntoTwoCalendarDates() {
        val interval = TravelInterval(endpoint("2026-12-10T23:30"), endpoint("2026-12-11T01:15"))
        val first = requireNotNull(interval.sliceOn(day("2026-12-10"), utc))
        val second = requireNotNull(interval.sliceOn(day("2026-12-11"), utc))
        assertEquals(ofMinutes(23 * 60L + 30), first.startOffset)
        assertEquals(ofHours(24), first.endOffset)
        assertEquals(first.endExclusive, second.start)
        assertEquals(ofMinutes(0), second.startOffset)
        assertEquals(ofMinutes(75), second.endOffset)
        assertNull(interval.sliceOn(day("2026-12-09"), utc))
        assertNull(interval.sliceOn(day("2026-12-12"), utc))
    }

    @Test fun exactMidnightArrivalDoesNotCreateNextDayCard() {
        val interval = TravelInterval(endpoint("2026-12-10T23:30"), endpoint("2026-12-11T00:00"))
        assertNull(interval.sliceOn(day("2026-12-11"), utc))
        assertEquals(ofHours(24), requireNotNull(interval.sliceOn(day("2026-12-10"), utc)).endOffset)
    }

    @Test fun displayZoneNotEndpointZoneControlsCalendarDates() {
        val tokyo = ZoneId.of("Asia/Tokyo")
        val honolulu = ZoneId.of("Pacific/Honolulu")
        val interval = TravelInterval(
            endpoint("2026-12-11T00:30", tokyo),
            endpoint("2026-12-10T19:00", honolulu)
        )
        val date = day("2026-12-10")
        val slice = requireNotNull(interval.sliceOn(date, utc))
        assertEquals(Instant.parse("2026-12-10T15:30:00Z"), slice.start)
        assertEquals(ofMinutes(15 * 60L + 30), slice.startOffset)
        assertEquals(ofHours(24), slice.endOffset)
        assertNull(interval.sliceOn(date, tokyo))
    }

    @Test fun springTransitionUsesTwentyThreeHourDayAndElapsedOffsets() {
        val date = day("2026-03-29")
        val interval = TravelInterval(endpoint("2026-03-29T01:30", berlin), endpoint("2026-03-29T03:30", berlin))
        val slice = requireNotNull(interval.sliceOn(date, berlin))
        assertEquals(ofHours(23), slice.dayDuration)
        assertEquals(ofMinutes(90), slice.startOffset)
        assertEquals(ofMinutes(150), slice.endOffset)
    }

    @Test fun repeatedLocalClockTimesDoNotCollapseToZeroHeight() {
        val clock = LocalDateTime.parse("2026-10-25T02:30")
        val interval = TravelInterval(
            TravelEndpoint.resolve(clock, berlin, ZoneOffset.ofHours(2)),
            TravelEndpoint.resolve(clock, berlin, ZoneOffset.ofHours(1))
        )
        val slice = requireNotNull(interval.sliceOn(clock.toLocalDate(), berlin))
        assertEquals(ofHours(25), slice.dayDuration)
        assertEquals(ofMinutes(150), slice.startOffset)
        assertEquals(ofMinutes(210), slice.endOffset)
    }

    @Test fun dateLineChangeSkipsCivilDateEntirely() {
        val apia = ZoneId.of("Pacific/Apia")
        val interval = TravelInterval(endpoint("2011-12-30T09:30"), endpoint("2011-12-30T10:30"))
        assertNull(interval.sliceOn(day("2011-12-30"), apia))
        val before = requireNotNull(interval.sliceOn(day("2011-12-29"), apia))
        val after = requireNotNull(interval.sliceOn(day("2011-12-31"), apia))
        assertEquals(Instant.parse("2011-12-30T10:00:00Z"), before.endExclusive)
        assertEquals(before.endExclusive, after.start)
    }

    private fun day(value: String) = LocalDate.parse(value)
    private fun endpoint(value: String, zone: ZoneId = utc) =
        TravelEndpoint.resolve(LocalDateTime.parse(value), zone)
}
