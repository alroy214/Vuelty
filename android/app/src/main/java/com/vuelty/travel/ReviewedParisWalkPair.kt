package com.vuelty.travel

import java.time.Instant
import java.time.LocalDate

private const val pairPrefix = "reviewed-paris-walk-pair:"
private enum class PairPart { NELSON, WALK, MONCEAU }

/** These rows represent one reviewed plan, not three independently editable events. */
internal fun isReviewedParisWalkPairEvent(id: String): Boolean =
    id.startsWith(pairPrefix)

internal fun reviewedParisWalkPairIds(date: LocalDate): Set<String> =
    PairPart.entries.map { "$pairPrefix$date:${it.name}" }.toSet()

/** Opaque proof of the exact plan the user saw. Room checks it again before writing. */
class ReviewedParisWalkPair private constructor(
    internal val day: DayPreviewContext,
    private val nelson: PublishedParisGardenHours,
    private val length: ParisGardenVisitLength,
    private val route: ParisDirectedWalkReview,
    private val monceau: PublishedMonceauHours,
    internal val shown: ParisTwoStopFeasibility,
    private val budget: ParisWalkBudget,
) {
    internal fun restrictedTo(preference: ParisWalkBudget): ReviewedParisWalkPair? =
        if (preference.permits(route.durationSeconds)) {
            ReviewedParisWalkPair(day, nelson, length, route, monceau, shown, preference)
        } else null

    internal fun stillMatches(timeline: TripTimelineSnapshot, now: Instant): Boolean =
        now < shown.expiresAt && budget.permits(route.durationSeconds) &&
            monceauTwoStopFeasibility(day, timeline, nelson, length, route, monceau, now) == shown

    internal fun members(): List<Pair<Event, TravelInterval>> {
        val windows = listOf(shown.firstVisit, shown.walk, shown.secondVisit)
        return PairPart.entries.zip(windows).map { (part, window) ->
            val start = window.start.atZone(day.zone)
            val end = window.endExclusive.atZone(day.zone)
            val interval = TravelInterval(
                TravelEndpoint.resolve(start.toLocalDateTime(), day.zone, start.offset),
                TravelEndpoint.resolve(end.toLocalDateTime(), day.zone, end.offset),
            )
            val (title, category, location) = when (part) {
                PairPart.NELSON -> Triple(ReviewedParisVenue.NELSON.title, Category.SIGHTSEEING,
                    ReviewedParisVenue.NELSON.location)
                PairPart.WALK -> Triple("Walk: Jardin Nelson Mandela to Parc Monceau", Category.TRANSIT,
                    "Rue Sauval to Avenue Van Dyck, Paris")
                PairPart.MONCEAU -> Triple(ReviewedParisVenue.MONCEAU.title, Category.SIGHTSEEING,
                    ReviewedParisVenue.MONCEAU.location)
            }
            val notes = "Reviewed walking plan (Paris time). No booking or live access guarantee.\n" +
                when (part) {
                    PairPart.NELSON -> "Published garden hours checked ${nelson.checkedAt}. " +
                        "Window: ${nelson.opening.start.atZone(day.zone).toLocalTime()}–" +
                        "${nelson.opening.endExclusive.atZone(day.zone).toLocalTime()} (end ${nelson.opening.endExclusive.atZone(day.zone).toLocalDate()}).\n" +
                        "Source: $parisGardenSource"
                    PairPart.WALK -> "IGN pedestrian estimate checked ${route.checkedAt}. Graph: ${route.graphDate}. " +
                        "${route.distanceMeters} m, ${route.durationSeconds} s.\nSource: ${route.request}"
                    PairPart.MONCEAU -> "Published park hours checked ${monceau.checkedAt}. " +
                        "Window: ${monceau.opening.start.atZone(day.zone).toLocalTime()}–" +
                        "${monceau.opening.endExclusive.atZone(day.zone).toLocalTime()}; " +
                        "plan ends at least 15 minutes before published closing.\nSource: $parisMonceauSource"
                }
            Event(
                id = "$pairPrefix${day.date}:${part.name}", title = title, date = day.date,
                start = start.toLocalTime(), end = end.toLocalTime(), category = category,
                location = location, notes = notes, locked = false,
            ) to interval
        }
    }

    internal companion object {
        fun from(
            day: DayPreviewContext, timeline: TripTimelineSnapshot,
            nelson: PublishedParisGardenHours, length: ParisGardenVisitLength,
            route: ParisDirectedWalkReview, monceau: PublishedMonceauHours, now: Instant,
        ): ReviewedParisWalkPair? {
            if (!isPinnedMonceauWalk(route) ||
                parisTripEvidenceScope(timeline.trip, day.date, now) != ParisTripEvidenceScope.ELIGIBLE
            ) return null
            val shown = monceauTwoStopFeasibility(day, timeline, nelson, length, route, monceau, now) ?: return null
            return ReviewedParisWalkPair(
                day, nelson, length, route.copy(geometry = route.geometry.toList()), monceau, shown,
                ParisWalkBudget.NO_LIMIT,
            )
        }
    }
}
