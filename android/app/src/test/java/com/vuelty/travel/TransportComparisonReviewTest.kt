package com.vuelty.travel

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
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
}
