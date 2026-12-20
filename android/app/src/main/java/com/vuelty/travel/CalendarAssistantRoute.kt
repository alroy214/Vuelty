package com.vuelty.travel

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.ceil

private val showRoute = Regex(
    """^(?:please )?(?:show|review)(?: me)? (?:(?:my|the|current|this|selected) ){0,2}route[.?!]?$|^(?:הצג|תראה|תראי)(?: לי)? את המסלול[.?!]?$""",
    RegexOption.IGNORE_CASE,
)

private val askSavedRoute = Regex(
    """^(?:what(?:['’]s| is) (?:my|the|our|this) (?:saved )?route(?: for (?:this|the selected) day)?|(?:מה (?:המסלול שלי|המסלול שלנו|המסלול)|מה המסלול ליום (?:הזה|שנבחר)))[.?!]?$""",
    RegexOption.IGNORE_CASE,
)

private val datedSavedRoute = Regex(
    """^(?:(?:show|review) (?:me )?(?:my |the )?(?:saved )?route (?:for|on) |what(?:['’]s| is) (?:my|the|our) (?:saved )?route (?:for|on) |(?:מה המסלול|הצג את המסלול|תראה לי את המסלול|תראי לי את המסלול) (?:ליום |בתאריך ))([0-9][0-9./-]{0,18})[.?!]?$""",
    RegexOption.IGNORE_CASE,
)

private val isoRouteDate = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")

private fun savedRouteDateText(raw: String): String? {
    if (raw.length !in 1..180 || raw.any(Char::isISOControl)) return null
    // A trailing sentence period is punctuation, not part of the date.
    return datedSavedRoute.matchEntire(raw.trim())?.groupValues?.get(1)?.removeSuffix(".")
}

internal fun explicitSavedRouteDate(raw: String): LocalDate? {
    val value = savedRouteDateText(raw)?.takeIf(isoRouteDate::matches) ?: return null
    return runCatching { LocalDate.parse(value) }.getOrNull()
}

internal fun hasInvalidSavedRouteDate(raw: String): Boolean =
    savedRouteDateText(raw) != null && explicitSavedRouteDate(raw) == null

internal fun isSavedRouteQuestion(raw: String): Boolean =
    raw.length in 1..180 && raw.none(Char::isISOControl) &&
        (showRoute.matches(raw.trim()) || askSavedRoute.matches(raw.trim()))

internal enum class AssistantSavedLeg {
    DirectionsMissing, LocationMissing, TimeUnclear, ScheduleOverlap, SavedWalkNeedsRecheck,
}
internal data class AssistantRouteStop(
    val event: Event,
    val protected: Boolean,
    val fromPrevious: AssistantSavedLeg?,
    val scheduledGapMinutes: Int? = null,
    val overlappingEvent: Event? = null,
    val gapIncludesAppointment: Boolean = false,
    val displayEnd: LocalTime? = null,
    val gapIncludesUncertainAppointment: Boolean = false,
    val hasTravelTiming: Boolean = false,
    val historicalWalk: HistoricalSavedWalk? = null,
)
internal data class AssistantSavedRoute(val date: LocalDate, val stops: List<AssistantRouteStop>, val trimmed: Boolean)

private const val SAVED_ROUTE_STOP_LIMIT = 12

/** A saved calendar order is not a geographically verified route or a live estimate. */
internal fun savedAssistantRoute(workspace: CalendarWorkspace, date: LocalDate): AssistantSavedRoute {
    if (workspace.trip.demo || date !in workspace.trip.start..workspace.trip.end) {
        return AssistantSavedRoute(date, emptyList(), false)
    }
    val day = workspace.calendar.events.filter { it.date == date }
    val savedPairIds = reviewedParisWalkPairIds(date)
    val reviewed = day.filter { it.id in savedPairIds }.associateBy(Event::id)
    val reviewedWalk = reviewed.values.singleOrNull { it.id.endsWith(":WALK") }
        ?.takeIf { reviewed.keys == savedPairIds && it.id in workspace.eventsWithTimingRecord }
    fun Event.protected() = locked || id in workspace.eventsWithTimingRecord ||
        id in savedPairIds || category in setOf(Category.STAY, Category.TRANSIT)
    val calendarOrder = day.filterNot { it.id == reviewedWalk?.id }
        .sortedWith(compareBy(Event::start, Event::id))
    val (relevant, otherAppointments) = calendarOrder.partition { event ->
        event.category != Category.OTHER || event.location.isNotBlank() || event.protected()
    }
    fun Event.exactEnd() = end?.takeIf { it > start && id !in workspace.eventsWithTimingRecord }
    fun Event.hasKnownStartOnly() = end == null && id !in workspace.eventsWithTimingRecord
    val visible = relevant.take(SAVED_ROUTE_STOP_LIMIT)
    return AssistantSavedRoute(date, visible.mapIndexed { index, current ->
        val previous = visible.getOrNull(index - 1)
        val end = current.exactEnd()
        val overlappingEvent = when {
            end != null -> {
                // A known local start inside this exact range is enough, regardless of stop order.
                val rangeEnd: LocalTime = end
                fun Event.startsInsideRange() = hasKnownStartOnly() && start >= current.start && start < rangeEnd
                visible.take(index).lastOrNull {
                    it.exactEnd()?.isAfter(current.start) == true || it.startsInsideRange()
                } ?: otherAppointments.firstOrNull { appointment ->
                    (appointment.start < end && appointment.exactEnd()?.isAfter(current.start) == true) ||
                        appointment.startsInsideRange()
                }
            }
            // A known local start inside an exact saved range is already a conflict, even with no end.
            current.hasKnownStartOnly() -> {
                fun Event.coversStart() = start <= current.start && exactEnd()?.isAfter(current.start) == true
                visible.take(index).lastOrNull { it.coversStart() } ?: otherAppointments.firstOrNull { it.coversStart() }
            }
            else -> null
        }
        val leg = when {
            overlappingEvent != null -> AssistantSavedLeg.ScheduleOverlap
            previous == null -> null
            reviewedWalk != null && previous.id.endsWith(":NELSON") && current.id.endsWith(":MONCEAU") &&
                previous.id in savedPairIds && current.id in savedPairIds &&
                previous.end == reviewedWalk.start && reviewedWalk.end == current.start ->
                    AssistantSavedLeg.SavedWalkNeedsRecheck
            previous.location.isBlank() || current.location.isBlank() -> AssistantSavedLeg.LocationMissing
            previous.end == null || previous.end <= previous.start || previous.end > current.start ||
                previous.id in workspace.eventsWithTimingRecord || current.id in workspace.eventsWithTimingRecord ->
                    AssistantSavedLeg.TimeUnclear
            else -> AssistantSavedLeg.DirectionsMissing
        }
        // Calendar clock time between these entries, not availability or a route ETA.
        val scheduledGap = if (leg == AssistantSavedLeg.DirectionsMissing) {
            previous?.end?.let { ChronoUnit.MINUTES.between(it, current.start).toInt() }
        } else null
        val gapIncludesAppointment = scheduledGap != null && scheduledGap > 0 &&
            previous?.end?.let { gapStart ->
                calendarOrder.any { it.start < current.start && it.exactEnd()?.isAfter(gapStart) == true }
            } == true
        // A preceding same-day appointment with no usable end may still occupy this gap.
        val gapIncludesUncertainAppointment = scheduledGap != null && scheduledGap > 0 &&
            !gapIncludesAppointment && calendarOrder.any { it.start < current.start && it.exactEnd() == null }
        AssistantRouteStop(current, current.protected(), leg, scheduledGap, overlappingEvent,
            gapIncludesAppointment, current.exactEnd(), gapIncludesUncertainAppointment,
            hasTravelTiming = current.id in workspace.eventsWithTimingRecord,
            historicalWalk = if (leg == AssistantSavedLeg.SavedWalkNeedsRecheck && previous != null && reviewedWalk != null)
                historicalSavedWalk(date, previous, reviewedWalk, current, workspace.eventsWithTimingRecord)
            else null)
    }, relevant.size > visible.size)
}

internal data class AssistantParisPair(val first: Event, val second: Event, val target: ParisWalkTarget)

internal sealed interface AssistantRouteFit {
    data object ExistingSchedule : AssistantRouteFit
    data object NoSafeMove : AssistantRouteFit
    data class Proposed(val change: AssistantChange) : AssistantRouteFit
}

internal data class AssistantCheckedRoute(
    val pair: AssistantParisPair, val evidence: ParisDirectedWalkReview, val minutes: Int, val fit: AssistantRouteFit,
)

// An explicit calendar location takes precedence over its descriptive title.
// Do not query the pinned route when a saved stop might actually be elsewhere.
private fun matchesPlace(event: Event, name: String): Boolean =
    event.location.trim().ifEmpty { event.title.trim() }.equals(name, ignoreCase = true)

internal fun assistantParisPair(workspace: CalendarWorkspace, date: LocalDate): AssistantParisPair? {
    if (workspace.trip.demo || !workspace.trip.destinations.trim().equals("Paris, France", ignoreCase = true) ||
        date !in workspace.trip.start..workspace.trip.end
    ) return null
    val stops = workspace.calendar.events.filter { it.date == date && it.category == Category.SIGHTSEEING }
    val first = stops.singleOrNull { matchesPlace(it, "Jardin Nelson Mandela") } ?: return null
    val second = stops.singleOrNull {
        matchesPlace(it, "Jardin des Tuileries") || matchesPlace(it, "Parc Monceau")
    } ?: return null
    val target = if (matchesPlace(second, "Parc Monceau")) ParisWalkTarget.MONCEAU else ParisWalkTarget.TUILERIES
    return AssistantParisPair(first, second, target)
}

internal fun fitAssistantRoute(
    pair: AssistantParisPair,
    workspace: CalendarWorkspace,
    zone: ZoneId,
    now: Instant,
    minutes: Int,
): AssistantRouteFit {
    if (zone != parisReviewZone || minutes !in 1..75) return AssistantRouteFit.NoSafeMove
    val firstEnd = pair.first.end?.takeIf { it > pair.first.start } ?: return AssistantRouteFit.NoSafeMove
    val secondEnd = pair.second.end?.takeIf { it > pair.second.start } ?: return AssistantRouteFit.NoSafeMove
    val date = pair.first.date
    if (date != pair.second.date || now.atZone(zone).toLocalDate() != date) return AssistantRouteFit.NoSafeMove
    val depart = date.atTime(firstEnd)
    val localNow = now.atZone(zone).toLocalDateTime()
    val walkStart = maxOf(depart, localNow.plusSeconds(59).truncatedTo(ChronoUnit.MINUTES))
    val arrival = walkStart.plusMinutes(minutes.toLong())
    if (arrival.toLocalDate() != date) return AssistantRouteFit.NoSafeMove
    val other = workspace.calendar.events.filter { it.date == date && it.id != pair.first.id && it.id != pair.second.id }
    // Explicit time-zone records may represent overnight or remote events; don't infer availability.
    if (workspace.eventsWithTimingRecord.isNotEmpty() ||
        other.any { event ->
            val end = event.end?.takeIf { it > event.start } ?: return@any true
            event.start < arrival.toLocalTime() && walkStart.toLocalTime() < end
        }
    ) return AssistantRouteFit.NoSafeMove
    // A clear walking window is not enough if either visit collides with another appointment.
    if (validate(pair.first, other) != null) return AssistantRouteFit.NoSafeMove
    if (pair.second.start >= arrival.toLocalTime()) {
        return if (validate(pair.second, other) == null) {
            AssistantRouteFit.ExistingSchedule
        } else {
            AssistantRouteFit.NoSafeMove
        }
    }
    if (pair.second.locked) return AssistantRouteFit.NoSafeMove
    val end = arrival.plusNanos(ChronoUnit.NANOS.between(pair.second.start, secondEnd))
    if (end.toLocalDate() != date) return AssistantRouteFit.NoSafeMove
    val updated = pair.second.copy(start = arrival.toLocalTime(), end = end.toLocalTime())
    if (validate(updated, other + pair.first) != null) return AssistantRouteFit.NoSafeMove
    return AssistantRouteFit.Proposed(AssistantChange(pair.second, updated, workspace.calendar.revision))
}

internal fun readCalendarAssistantRoute(
    repository: TripRepository,
    workspace: CalendarWorkspace,
    date: LocalDate,
    clock: () -> Instant,
    sources: ParisWalkReviewSources,
): AssistantCheckedRoute? {
    val pair = assistantParisPair(workspace, date) ?: return null
    val rev = workspace.calendar.revision
    val before = repository.savedDayQuestionSnapshot(workspace.trip.id, date, rev) ?: return null
    if (before.confirmedZone != parisReviewZone || before.timeline.trip != workspace.trip) return null
    val context = DayPreviewContext(workspace.trip.id, rev, date, parisReviewZone)
    val result = readSelectedWalk(repository, workspace, context, clock) { scope, now ->
        readParisDirectedWalk(scope, now, pair.target, sources.route)
    } ?: return null
    if (before != repository.savedDayQuestionSnapshot(workspace.trip.id, date, rev)) return null
    val minutes = ceil(result.durationSeconds / 60).toInt()
    return AssistantCheckedRoute(pair, result, minutes, fitAssistantRoute(pair, workspace, context.zone, clock(), minutes))
}
