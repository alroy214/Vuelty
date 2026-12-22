package com.vuelty.travel

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class GuidePaceComparisonTest {
    private val day = LocalDate.of(2026, 12, 15)
    private val zone = ZoneId.of("Europe/Paris")
    private val now = Instant.parse("2026-12-15T17:00:00Z")
    private val trip = Trip(title = "Fixture", destinations = "Paris", start = day, end = day)
    private val fixed = Event("booking", "Fixed reservation", day, LocalTime.of(21, 40),
        LocalTime.of(23, 59), Category.TRANSIT, locked = true)
    private val workspace = CalendarWorkspace(trip, CalendarSnapshot(7, listOf(fixed)), emptyList())
    private val snapshot = SavedDayQuestionSnapshot(TripTimelineSnapshot(trip, 7,
        listOf(TripTimelineEntry(fixed, TravelIntervalStorage.Read.Legacy))), zone)
    private val order = GuideDayOrder(TravelGuidePage("Paris", null, "Paris"), day, LocalTime.of(20, 0),
        GuideDayActivity("First selected activity", 30), GuideDayActivity("Second selected activity", 30), 10)
    private val preferences = GuidePace.entries.associateWith { it.minimumRest }

    @Test fun comparisonKeepsIdentityOrderAndTravelButOnlyFittingRestIsStaged() {
        val original = fitGuideDayOrder(order, workspace, snapshot, now, zone)
        val result = compareGuidePaces(original, preferences, workspace, snapshot, now) as GuidePaceComparison.Ready
        assertNull(result.options[0].draft)
        val balanced = checkNotNull(result.options[1].draft)
        val intensive = checkNotNull(result.options[2].draft)
        assertEquals(LocalTime.of(21, 5), balanced.changes.last().after.start)
        assertEquals(LocalTime.of(20, 50), intensive.changes.last().after.start)
        for (draft in listOf(balanced, intensive)) {
            assertEquals(10L, draft.order.travelBufferMinutes)
            assertEquals(original.changes.map { it.after.id }, draft.changes.map { it.after.id })
            assertEquals(listOf(order.first.title, order.second.title), draft.changes.map { it.after.title })
            assertTrue(draft.changes.all { it.before == null && it.revision == 7L })
        }
        assertEquals(listOf(fixed), workspace.calendar.events)
        assertEquals(7L, workspace.calendar.revision)
    }

    @Test fun refusesUnknownZoneAndStaleRevisionAndSupportsExplicitEditedRest() {
        val original = fitGuideDayOrder(order, workspace, snapshot, now, zone)
        assertEquals(GuidePaceComparison.ConfirmDayZone,
            compareGuidePaces(original, preferences, workspace, snapshot.copy(confirmedZone = null), now))
        assertEquals(GuidePaceComparison.Stale,
            compareGuidePaces(original, preferences, workspace, snapshot.copy(timeline = snapshot.timeline.copy(revision = 8)), now))
        val edited = compareGuidePaces(original, preferences + (GuidePace.Relaxed to 15L), workspace, snapshot, now)
            as GuidePaceComparison.Ready
        assertEquals(15L, edited.options.first().draft?.order?.restMinutes)
    }
}
