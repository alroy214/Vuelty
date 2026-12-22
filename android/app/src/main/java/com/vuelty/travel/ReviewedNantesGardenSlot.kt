package com.vuelty.travel

import java.time.Instant
import java.time.LocalDate
import java.time.ZonedDateTime

internal const val NANTES_GARDEN_VISIT_MINUTES = 30L

internal data class NantesOutdoorVisit(val start: ZonedDateTime, val end: ZonedDateTime, val checked: Instant)

internal fun fitNantesGardenGap(
    context: DayPreviewContext, slot: SavedDayAvailability.Slot, hours: NantesGardenHours, now: Instant,
): NantesOutdoorVisit? {
    if (context.zone != nantesGardenZone || !isNantesGardenDateReviewed(context.date) ||
        slot.start.zone != context.zone || slot.end.zone != context.zone ||
        slot.start.toLocalDate() != context.date || slot.end.toLocalDate() != context.date ||
        slot.minutes < NANTES_GARDEN_VISIT_MINUTES || slot.start.toInstant() <= now
    ) return null
    val open = context.date.atTime(hours.opensAt).atZone(context.zone)
    val close = context.date.atTime(hours.closesAt).atZone(context.zone)
    val start = maxOf(open, slot.start)
    val end = start.plusMinutes(NANTES_GARDEN_VISIT_MINUTES)
    return NantesOutdoorVisit(start, end, now).takeIf { end <= close && end <= slot.end }
}

/** Freezes a locally verified window for a future explicit approval; performs no writes. */
class ReviewedNantesGardenSlot private constructor(
    internal val day: DayPreviewContext,
    private val window: SavedDayAvailability.Slot,
    internal val visit: NantesOutdoorVisit,
    private val hours: NantesGardenHours,
) {
    internal fun stillMatches(current: DayPreviewContext, now: Instant): Boolean =
        current == day && visit.checked <= now &&
            now < nantesGardenEvidenceExpiry(visit.checked, window.start.toInstant()) &&
            fitNantesGardenGap(day, window, hours, visit.checked) == visit

    internal fun timing(): TravelInterval = TravelInterval(
        TravelEndpoint.resolve(visit.start.toLocalDateTime(), day.zone, visit.start.offset),
        TravelEndpoint.resolve(visit.end.toLocalDateTime(), day.zone, visit.end.offset),
    )

    internal fun event(): Event = Event(
        id = nantesReviewedEventId(day.date),
        title = "Jardin des Plantes",
        date = day.date,
        start = visit.start.toLocalTime(),
        end = visit.end.toLocalTime(),
        category = Category.SIGHTSEEING,
        location = "Jardin des Plantes, Nantes",
        notes = "Published grounds hours checked ${visit.checked}. No booking or live access guarantee.\n" +
            "Source: $nantesGardenPublishedSource",
    )

    companion object {
        internal fun freeze(
            day: DayPreviewContext, window: SavedDayAvailability.Slot,
            hours: NantesGardenHours, checked: Instant,
        ): ReviewedNantesGardenSlot? =
            fitNantesGardenGap(day, window, hours, checked)?.let {
                ReviewedNantesGardenSlot(day, window, it, hours)
            }
    }
}


internal fun nantesReviewedEventId(date: LocalDate): String = "reviewed-nantes-garden:$date"

internal fun isNantesReviewedEvent(id: String): Boolean {
    val suffix = id.removePrefix("reviewed-nantes-garden:")
    return suffix != id && runCatching { LocalDate.parse(suffix) }.getOrNull()?.let(::nantesReviewedEventId) == id
}
