package com.vuelty.travel

import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TransportComparisonReviewTest {
    @Test fun repeatedDepartureMustBeResolvedBeforeEitherOptionIsRanked() {
        val zone = ZoneId.of("Europe/Paris")
        val date = LocalDate.parse("2026-10-25")
        val repeated = TransportClockInput(LocalDateTime.parse("2026-10-25T02:30"))
        val later = TransportClockInput(LocalDateTime.parse("2026-10-25T05:00"))
        val first = TransportOptionInput(repeated, later)
        val second = TransportOptionInput(TransportClockInput(date.atTime(3, 0)), later)
        fun review(input: TransportOptionInput) = reviewTransportInputs("Origin", "Destination", zone, zone, date, input, second)
        val pending = review(first) as TransportComparisonReview.OffsetRequired
        assertEquals(TransportClockField.FirstDeparture, pending.field)
        assertEquals(listOf(ZoneOffset.ofHours(2), ZoneOffset.ofHours(1)), pending.offsets)
        assertTrue(review(first.copy(departure = repeated.copy(explicitOffset = ZoneOffset.UTC))) is TransportComparisonReview.InvalidClock)
        val ready = review(first.copy(departure = repeated.copy(explicitOffset = ZoneOffset.ofHours(1)))) as TransportComparisonReview.Ready
        assertEquals(2, ready.comparison.shorterOption)
    }
    @Test fun explicitDatesAndZonesRankAnOvernightArrivalWithoutAssumingADay() {
        val origin = ZoneId.of("Europe/Paris")
        val destination = ZoneId.of("Asia/Jerusalem")
        val date = LocalDate.parse("2026-02-10")
        val late = ManualClockDraft(date).withTime(LocalTime.of(21, 0))
        val arrival = ManualClockDraft().withTime(LocalTime.of(2, 0))
        assertNull(arrival.resolvedInput().local)
        fun review(arrivalDate: LocalDate) = reviewTransportInputs("Paris", "Tel Aviv", origin, destination, date,
            TransportOptionInput(late.resolvedInput(), arrival.withDate(arrivalDate).resolvedInput()),
            TransportOptionInput(late.resolvedInput(), arrival.withDate(date.plusDays(1)).withTime(LocalTime.of(3, 30)).resolvedInput()))
        assertEquals(TransportComparisonReview.NotComparable, review(date))
        val result = (review(date.plusDays(1)) as TransportComparisonReview.Ready).comparison
        assertEquals(1, result.shorterOption)
        assertEquals(Duration.ofHours(4), result.first)
        assertEquals(Duration.ofMinutes(90), result.difference)
    }

    @Test fun editingAPreviouslyResolvedClockClearsItsOffset() {
        val date = LocalDate.parse("2026-10-25")
        val repeated = ManualClockDraft(date, LocalTime.of(2, 30), ZoneOffset.ofHours(1))
        assertEquals(repeated, repeated.withDate(date))
        assertNull(repeated.withDate(date.plusDays(1)).resolvedInput().explicitOffset)
        assertNull(repeated.withTime(LocalTime.of(2, 45)).resolvedInput().explicitOffset)
    }
}
