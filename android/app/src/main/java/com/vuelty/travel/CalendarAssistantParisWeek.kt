package com.vuelty.travel

import androidx.compose.runtime.staticCompositionLocalOf
import java.time.Duration
import java.time.Instant
import java.time.LocalDate

internal val LocalParisWeekEventFeed = staticCompositionLocalOf { ParisEventFeed() }

internal fun buildParisWeekActivities(
    repository: TripRepository,
    workspace: CalendarWorkspace,
    first: LocalDate,
    clock: () -> Instant,
    feed: ParisEventFeed,
    sourceEnabled: Boolean,
): AssistantWeekActivities {
    val checked = clock()
    val days = assistantWeek(workspace, first)
    val supported = sourceEnabled && !workspace.trip.demo && isExplicitParisFranceDestination(workspace.trip.destinations)
    val empty = AssistantWeekActivities(days, emptyList(), supported, false, checked)
    val dates = days.map { it.day }.filter { it >= checked.atZone(parisReviewZone).toLocalDate() }
    if (!supported || dates.isEmpty()) return empty
    val revision = workspace.calendar.revision
    val candidates = feed.fetchWeek(dates.first(), dates.last()).sortedBy { it.rawStart.toLocalDateTime() }
    val checkedDetails = mutableMapOf<java.net.URI, String?>()
    val used = mutableSetOf<String>()
    var missing = false
    val options = dates.mapNotNull { date ->
        val snapshot = repository.savedDayQuestionSnapshot(workspace.trip.id, date, revision)
            ?.takeIf { it.timeline.trip == workspace.trip } ?: return empty
        val local = if (snapshot.confirmedZone == null && snapshot.timeline.entries.isEmpty())
            snapshot.copy(confirmedZone = parisReviewZone) else snapshot
        if (local.confirmedZone != parisReviewZone) {
            missing = true
            return@mapNotNull null
        }
        candidates.firstNotNullOfOrNull { listing ->
            if (listing.sourceId in used || listing.title.length !in 1..100 || listing.title.any(Char::isISOControl) ||
                workspace.calendar.events.any { it.date == date && it.title.equals(listing.title, ignoreCase = true) }
            ) return@firstNotNullOfOrNull null
            val checkedListing = if (listing.timing is ParisEventTiming.NeedsReview &&
                parisReviewCanCheckDetails(listing, date, clock()) &&
                (listing.link in checkedDetails || checkedDetails.size < 3)
            ) {
                if (listing.link !in checkedDetails) checkedDetails[listing.link] = feed.checkedDetails(listing)
                val page = checkedDetails[listing.link] ?: return@firstNotNullOfOrNull null
                corroborateParisEventTiming(listing, page) ?: return@firstNotNullOfOrNull null
            } else listing
            val now = clock()
            val period = parisWeekCandidateWindow(checkedListing, date, now) ?: return@firstNotNullOfOrNull null
            val start = period.start.atZone(parisReviewZone).toLocalTime()
            val end = period.endExclusive.atZone(parisReviewZone).toLocalTime()
            val minutes = Duration.between(period.start, period.endExclusive).toMinutes().toInt()
            val free = findSavedDayAvailability(SavedDayQuestion.FreeAfter(minutes, start), date, local, now)
                as? SavedDayAvailability.Slot ?: return@firstNotNullOfOrNull null
            if (free.start.toInstant() != period.start || free.end.toInstant() != period.endExclusive ||
                start >= end
            ) return@firstNotNullOfOrNull null
            val after = Event(title = listing.title, date = date, start = start, end = end,
                category = Category.SIGHTSEEING, location = "Paris, France",
                notes = "Published City of Paris listing (ODbL), checked $checked. Admission and tickets not verified.\nSource: ${listing.link}")
            if (validate(after, workspace.calendar.events) != null) return@firstNotNullOfOrNull null
            used.add(listing.sourceId)
            AssistantWeekActivity("paris-${listing.sourceId}", listing.link, AssistantChange(null, after, revision), period.start)
        }
    }
    val now = clock()
    if (!empty.isFresh(now) || repository.workspace(workspace.trip.id).calendar.revision != revision) return empty
    return empty.copy(options = options.filter { it.startsAt > now }, missingLocalTime = missing)
}
