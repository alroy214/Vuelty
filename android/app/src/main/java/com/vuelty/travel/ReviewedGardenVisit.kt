package com.vuelty.travel

import java.time.Duration
import java.time.Instant
import java.time.LocalDate

/** Closed mapping for locally accepted visits; ID, label, source and scope cannot come from input. */
internal enum class ReviewedParisVenue(
    val prefix: String, val title: String, val location: String, val occurrenceId: String, val placeId: String,
    val source: java.net.URI, private val scopeNote: String,
) {
    NELSON("reviewed-paris-garden:", "Jardin Nelson Mandela: public paths", "Jardin Nelson Mandela, Paris",
        parisGardenOccurrenceId, parisGardenPlaceId, parisGardenSource, "Garden paths only."),
    MONCEAU("reviewed-paris-monceau:", "Parc Monceau", "Parc Monceau, Paris",
        monceauOccurrence, monceauPlace, parisMonceauSource, "Published ordinary park hours only.");

    fun eventId(date: LocalDate) = "$prefix$date"
    fun notes(checked: Instant) = "Published hours checked $checked. " +
        "$scopeNote No booking or live access guarantee.\nSource: $source"
    fun allowsDuration(duration: Duration) = if (this == MONCEAU) duration == Duration.ofMinutes(30)
        else ParisGardenVisitLength.entries.any { it.duration == duration }
}

/** Only explicit, pinned dated venues can create an add-only approval request. */
internal class ReviewedGardenVisit private constructor(
    val day: DayPreviewContext,
    val event: Event,
    val timing: TravelInterval,
    val checkedAt: Instant,
    val venue: ReviewedParisVenue,
    val confirmedGap: ItineraryTimeWindow?,
) {
    fun isFresh(now: Instant): Boolean =
        reviewedGardenTimingIsFresh(day.date, checkedAt, timing, now, venue, confirmedGap)

    companion object {
        fun from(ready: ItineraryPresentation.Ready, checkedAt: Instant, now: Instant): ReviewedGardenVisit? =
            fromVenue(ready, checkedAt, now, ReviewedParisVenue.NELSON)

        fun fromConfirmedGap(
            ready: ItineraryPresentation.Ready, source: PublishedParisGardenHours,
            gap: ItineraryTimeWindow, now: Instant,
        ): ReviewedGardenVisit? {
            if (source.date != ready.day.date) return null
            val approval = fromVenue(ready, source.checkedAt, now, ReviewedParisVenue.NELSON, gap) ?: return null
            val visit = ItineraryTimeWindow(approval.timing.start.instant, approval.timing.end.instant)
            return approval.takeIf { source.opening.contains(visit) }
        }

        fun fromMonceau(
            ready: ItineraryPresentation.Ready, hours: PublishedMonceauHours, now: Instant,
        ): ReviewedGardenVisit? {
            if (hours.date != ready.day.date) return null
            val approval = fromVenue(ready, hours.checkedAt, now, ReviewedParisVenue.MONCEAU) ?: return null
            return approval.takeIf { hours.opening.contains(
                ItineraryTimeWindow(it.timing.start.instant, it.timing.end.instant),
            ) }
        }

        private fun fromVenue(
            ready: ItineraryPresentation.Ready, checkedAt: Instant, now: Instant, venue: ReviewedParisVenue,
            confirmedGap: ItineraryTimeWindow? = null,
        ): ReviewedGardenVisit? {
            val day = ready.day
            val stop = ready.stops.singleOrNull()?.activity ?: return null
            if (day.zone != parisReviewZone || stop.occurrenceId != venue.occurrenceId ||
                stop.placeId != venue.placeId || stop.sourceRef != venue.source.toString() ||
                stop.admission != ProposalAdmission.WALK_IN_NOT_GUARANTEED
            ) return null
            val timing = runCatching {
                TravelInterval(
                    TravelEndpoint.resolve(stop.startsAt.toLocalDateTime(), stop.startsAt.zone, stop.startsAt.offset),
                    TravelEndpoint.resolve(stop.endsAt.toLocalDateTime(), stop.endsAt.zone, stop.endsAt.offset),
                )
            }.getOrNull() ?: return null
            if (!reviewedGardenTimingIsFresh(day.date, checkedAt, timing, now, venue, confirmedGap)) return null
            val event = Event(
                id = venue.eventId(day.date),
                title = venue.title,
                date = day.date,
                start = timing.start.localTime.toLocalTime(),
                end = timing.end.localTime.toLocalTime(),
                category = Category.SIGHTSEEING,
                location = venue.location,
                notes = venue.notes(checkedAt),
                locked = false,
            )
            return ReviewedGardenVisit(day, event, timing, checkedAt, venue, confirmedGap)
        }
    }
}

internal fun reviewedGardenEventId(date: LocalDate): String = ReviewedParisVenue.NELSON.eventId(date)

internal fun reviewedGardenNotes(checkedAt: Instant): String = ReviewedParisVenue.NELSON.notes(checkedAt)

internal fun reviewedVenueForEventId(id: String): ReviewedParisVenue? = ReviewedParisVenue.entries.firstOrNull { venue ->
    val suffix = id.removePrefix(venue.prefix)
    suffix != id && runCatching { LocalDate.parse(suffix) }.getOrNull()?.let(venue::eventId) == id
}

internal fun reviewedGardenTimingIsFresh(
    date: LocalDate, checkedAt: Instant, timing: TravelInterval, now: Instant,
    venue: ReviewedParisVenue = ReviewedParisVenue.NELSON,
    confirmedGap: ItineraryTimeWindow? = null,
): Boolean =
    timing.start.zone == parisReviewZone && timing.end.zone == parisReviewZone &&
        timing.start.localTime.toLocalDate() == date && timing.end.localTime.toLocalDate() == date &&
        venue.allowsDuration(timing.duration) &&
        checkedAt.atZone(parisReviewZone).toLocalDate() == date &&
        checkedAt <= now && Duration.between(checkedAt, now) < Duration.ofMinutes(10) &&
        now < timing.start.instant && if (confirmedGap == null) {
            timing.start.instant <= checkedAt.plus(Duration.ofMinutes(10))
        } else {
            // Today's explicitly checked gap uses the published day scope, not the immediate-visit heuristic.
            venue == ReviewedParisVenue.NELSON && timing.duration == ParisGardenVisitLength.STANDARD.duration &&
                confirmedGap.start.atZone(parisReviewZone).toLocalDate() == date &&
                confirmedGap.endExclusive <= date.plusDays(1).atStartOfDay(parisReviewZone).toInstant() &&
                confirmedGap.contains(ItineraryTimeWindow(timing.start.instant, timing.end.instant))
        }

/** A reserved ID prevents generic drag/history from accidentally rewriting source-bearing rows. */
internal fun isReviewedGardenEventId(id: String): Boolean {
    val suffix = id.removePrefix("reviewed-paris-garden:")
    return suffix != id && runCatching { LocalDate.parse(suffix) }.getOrNull()
        ?.let(::reviewedGardenEventId) == id
}

private const val editedGardenMarker = "\n\nOriginal reviewed slot: "

internal fun historicalReviewedGardenNotes(event: Event): String? {
    val venue = reviewedVenueForEventId(event.id) ?: return null
    if (event.id != venue.eventId(event.date) || event.locked || event.end == null) return null
    val base = event.notes.substringBefore(editedGardenMarker)
    val checked = runCatching {
        Instant.parse(base.substringAfter("Published hours checked ", "").substringBefore(". "))
    }.getOrNull() ?: return null
    if (checked.atZone(parisReviewZone).toLocalDate() != event.date || base != venue.notes(checked)) return null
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
