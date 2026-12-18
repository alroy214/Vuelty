package com.vuelty.travel

import java.time.ZonedDateTime
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.Duration

import org.junit.Test

class TransportScheduleComparisonTest {
    @Test fun comparesOnlyTheSameOriginDestinationAndDate() {
        val night = ManualTransportSchedule("origin-id", "destination-id",
            ZonedDateTime.parse("2026-10-24T23:10:00+02:00[Europe/Paris]"),
            ZonedDateTime.parse("2026-10-25T03:10:00+01:00[Europe/Paris]"))
        val faster = night.copy(arrival = night.arrival.minusHours(1))
        val day = night.departure.toLocalDate()
        val compared = checkNotNull(compareTransportSchedule(night, faster, day))
        check(compared.first == Duration.ofHours(5) && compared.second == Duration.ofHours(4))
        check(compared.shorterOption == 2 && compared.difference == Duration.ofHours(1))
        check(compareTransportSchedule(night, night, day)?.shorterOption == null)
        check(compareTransportSchedule(night, faster.copy(destination = "other"), day) == null)
        check(compareTransportSchedule(night, faster.copy(arrival = night.departure.minusSeconds(1)), day) == null)
        check(compareTransportSchedule(night, faster, day.plusDays(1)) == null)
        check(compareTransportSchedule(night, faster.copy(departure = faster.departure.withFixedOffsetZone()), day) == null)
    }

    @Test fun rejectsClockGapsAndRequiresOffsetForOverlaps() {
        val paris = ZoneId.of("Europe/Paris")
        val springGap = LocalDateTime.parse("2026-03-29T02:30")
        val autumnOverlap = LocalDateTime.parse("2026-10-25T02:30")
        val summer = ZoneOffset.ofHours(2)
        val winter = ZoneOffset.ofHours(1)
        check(resolveTransportClock(springGap, paris) == null)
        check(resolveTransportClock(springGap, paris, summer) == null)
        check(resolveTransportClock(autumnOverlap, paris) == null)
        val firstClock = checkNotNull(resolveTransportClock(autumnOverlap, paris, summer))
        val secondClock = checkNotNull(resolveTransportClock(autumnOverlap, paris, winter))
        check(Duration.between(firstClock, secondClock) == Duration.ofHours(1))
        check(resolveTransportClock(autumnOverlap, paris, ZoneOffset.UTC) == null)
        check(resolveTransportClock(autumnOverlap.plusHours(1), paris)?.offset == winter)
    }

    @Test fun preservesElapsedTimeAcrossTheInternationalDateLine() {
        val tokyo = ZoneId.of("Asia/Tokyo")
        val losAngeles = ZoneId.of("America/Los_Angeles")
        val from = ZonedDateTime.of(LocalDateTime.parse("2027-02-05T18:00"), tokyo)
        val to = ZonedDateTime.of(LocalDateTime.parse("2027-02-05T12:00"), losAngeles)
        val flight = ManualTransportSchedule("HND", "LAX", from, to)
        val nextFlight = flight.copy(arrival = to.plusHours(1))
        val flights = checkNotNull(compareTransportSchedule(flight, nextFlight, from.toLocalDate()))
        check(flights.first == Duration.ofHours(11) && flights.difference == Duration.ofHours(1))
        check(compareTransportSchedule(flight, flight.copy(arrival = to.plusDays(8)), from.toLocalDate()) == null)
        check(compareTransportSchedule(flight, flight.copy(departure = from.plusDays(1)), from.toLocalDate()) == null)
    }
}
