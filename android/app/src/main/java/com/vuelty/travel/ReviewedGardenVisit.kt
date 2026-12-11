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
        ParisGardenVisitLength.entries.any { it.duration == timing.duration } &&
        checkedAt.atZone(parisReviewZone).toLocalDate() == date &&
        checkedAt <= now && Duration.between(checkedAt, now) < Duration.ofMinutes(10) &&
        now < timing.start.instant && timing.start.instant <= checkedAt.plus(Duration.ofMinutes(10))

/** A reserved ID prevents generic drag/history from accidentally rewriting source-bearing rows. */
internal fun isReviewedGardenEventId(id: String): Boolean {
    val suffix = id.removePrefix("reviewed-paris-garden:")
    return suffix != id && runCatching { LocalDate.parse(suffix) }.getOrNull()
        ?.let(::reviewedGardenEventId) == id
}

private const val editedGardenMarker = "\n\nOriginal reviewed slot: "

internal fun historicalReviewedGardenNotes(event: Event): String? {
    if (event.id != reviewedGardenEventId(event.date) || event.locked || event.end == null) return null
    val base = event.notes.substringBefore(editedGardenMarker)
    val checked = runCatching {
        Instant.parse(base.substringAfter("Published hours checked ", "").substringBefore(". Garden paths only."))
    }.getOrNull() ?: return null
    if (checked.atZone(parisReviewZone).toLocalDate() != event.date || base != reviewedGardenNotes(checked)) return null
    if (event.notes != base) {
        return event.notes.takeIf { it.startsWith(base + editedGardenMarker) &&
            it.endsWith("The original source does not verify the edited time.") }
    }
    return base + editedGardenMarker + "${event.date}, ${event.start}–${event.end} (Paris). " +
        "The original source does not verify the edited time."
}

internal fun resolveReviewedGardenEdit(
    date: LocalDate, start: java.time.LocalTime, end: java.time.LocalTime,
): TravelInterval? = runCatching {
    TravelInterval(
        TravelEndpoint.resolve(date.atTime(start), parisReviewZone),
        TravelEndpoint.resolve(date.atTime(end), parisReviewZone),
    )
}.getOrNull()
