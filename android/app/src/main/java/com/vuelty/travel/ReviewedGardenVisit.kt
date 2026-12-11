package com.vuelty.travel

import java.time.Duration
import java.time.Instant
import java.time.LocalDate

/** Only the explicit reviewed garden visit can create an add-only approval request. */
internal class ReviewedGardenVisit private constructor(
    val day: DayPreviewContext,
    val event: Event,
    val timing: TravelInterval,
    val checkedAt: Instant,
) {
    fun isFresh(now: Instant): Boolean =
        reviewedGardenTimingIsFresh(day.date, checkedAt, timing, now)

    companion object {
        fun from(ready: ItineraryPresentation.Ready, checkedAt: Instant, now: Instant): ReviewedGardenVisit? {
            val day = ready.day
            val stop = ready.stops.singleOrNull()?.activity ?: return null
            if (day.zone != parisReviewZone || stop.occurrenceId != parisGardenOccurrenceId ||
                stop.placeId != parisGardenPlaceId || stop.sourceRef != parisGardenSource.toString() ||
                stop.admission != ProposalAdmission.WALK_IN_NOT_GUARANTEED
            ) return null
            val timing = runCatching {
                TravelInterval(
                    TravelEndpoint.resolve(stop.startsAt.toLocalDateTime(), stop.startsAt.zone, stop.startsAt.offset),
                    TravelEndpoint.resolve(stop.endsAt.toLocalDateTime(), stop.endsAt.zone, stop.endsAt.offset),
                )
            }.getOrNull() ?: return null
            if (!reviewedGardenTimingIsFresh(day.date, checkedAt, timing, now)) return null
            val event = Event(
                id = reviewedGardenEventId(day.date),
                title = "Jardin Nelson Mandela: public paths",
                date = day.date,
                start = timing.start.localTime.toLocalTime(),
                end = timing.end.localTime.toLocalTime(),
                category = Category.SIGHTSEEING,
                location = "Jardin Nelson Mandela, Paris",
                notes = reviewedGardenNotes(checkedAt),
                locked = false,
            )
            return ReviewedGardenVisit(day, event, timing, checkedAt)
        }
    }
}

internal fun reviewedGardenEventId(date: LocalDate): String = "reviewed-paris-garden:$date"

internal fun reviewedGardenNotes(checkedAt: Instant): String = "Published hours checked $checkedAt. " +
    "Garden paths only. No booking or live access guarantee.\nSource: $parisGardenSource"

internal fun reviewedGardenTimingIsFresh(
    date: LocalDate, checkedAt: Instant, timing: TravelInterval, now: Instant,
): Boolean =
    timing.start.zone == parisReviewZone && timing.end.zone == parisReviewZone &&
        timing.start.localTime.toLocalDate() == date && timing.end.localTime.toLocalDate() == date &&
        timing.duration == Duration.ofMinutes(30) &&
        checkedAt.atZone(parisReviewZone).toLocalDate() == date &&
        checkedAt <= now && Duration.between(checkedAt, now) < Duration.ofMinutes(10) &&
        now < timing.start.instant && timing.start.instant <= checkedAt.plus(Duration.ofMinutes(10))
