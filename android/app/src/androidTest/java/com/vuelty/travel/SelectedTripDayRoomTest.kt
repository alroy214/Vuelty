package com.vuelty.travel

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The real Room-to-presentation boundary. No network, production feed or UI writes. */
@RunWith(AndroidJUnit4::class)
class SelectedTripDayRoomTest {
    private val date = LocalDate.parse("2026-12-10")
    private val zone = ZoneId.of("Europe/Paris")
    private val now = at(9)

    @Test
    fun reviewedDayStopsWhenRoomChangesOrABookingIsNotFullyVerified() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, TravelDatabase::class.java).build()
        try {
            val repo = TripRepository(db.travelDao())
            val trip = Trip("reviewed-day", "Paris", "Paris", date, date)
            assertTrue(repo.create(trip))
            val emptyWorkspace = repo.workspace(trip.id)
            val initialEvidence = evidence(trip.id, emptyWorkspace.calendar.revision)
            val before = review(repo, emptyWorkspace, initialEvidence)
            val ready = before.presentation as ItineraryPresentation.Ready
            assertEquals(listOf("Tuileries"), ready.stops.map { it.name })
            assertEquals(0L, repo.calendar(trip.id).revision)

            val booking = Event(id = "locked", title = "Train", date = date, start = LocalTime.NOON,
                end = LocalTime.of(13, 0), category = Category.TRANSIT, locked = true)
            assertTrue(repo.persist(trip.id, CalendarSnapshot(1, listOf(booking))))
            val newWorkspace = repo.workspace(trip.id)
            // The older cached UI selection cannot authorize the proposal after a new Room read.
            assertUnavailable(ItineraryPresentation.Reason.EVIDENCE_MISSING,
                review(repo, emptyWorkspace, initialEvidence))
            assertUnavailable(ItineraryPresentation.Reason.EVIDENCE_MISSING,
                review(repo, newWorkspace, initialEvidence))
            assertUnavailable(ItineraryPresentation.Reason.BOOKING_TIME_UNKNOWN,
                review(repo, newWorkspace, evidence(trip.id, 1)))

            val interval = TravelInterval(
                TravelEndpoint.resolve(date.atTime(booking.start), zone),
                TravelEndpoint.resolve(date.atTime(requireNotNull(booking.end)), zone)
            )
            assertTrue(repo.saveTiming(trip.id, booking.id, 1, interval))
            val resolved = repo.workspace(trip.id)
            assertUnavailable(ItineraryPresentation.Reason.BOOKING_PLACE_UNKNOWN,
                review(repo, resolved, evidence(trip.id, 2)))
            assertEquals(CalendarSnapshot(2, listOf(booking)), repo.calendar(trip.id))
            assertEquals(TravelIntervalStorage.Read.Resolved(interval), repo.timing(trip.id, booking.id))
        } finally {
            db.close()
        }
    }

    private fun review(
        repo: TripRepository,
        workspace: CalendarWorkspace,
        batch: ReviewedParisEvidenceBatch,
    ) = selectedTripParisDayReview(
        workspace.trip.id, workspace, date, zone, repo.timeline(workspace.trip.id), batch, now
    )

    private fun assertUnavailable(reason: ItineraryPresentation.Reason, result: SelectedTripDayReview) {
        assertEquals(ItineraryPresentation.Unavailable(reason), result.presentation)
    }

    private fun evidence(id: String, revision: Long): ReviewedParisEvidenceBatch {
        // A fixed test replay at one verified entrance. No invented between-place walking leg.
        val place = "tuileries:rivoli"
        val open = ItineraryTimeWindow(at(8), at(18))
        val visit = ParisVisitEvidence(
            date, "tuileries:morning", place, open, open,
            URI("https://www.louvre.fr/decouvrir/les-jardins"), at(8)
        )
        return ReviewedParisEvidenceBatch(
            DayPreviewContext(id, revision, date, zone),
            ProposalAnchor(place, at(9)), ProposalAnchor(place, at(15)),
            emptyMap(), listOf(ReviewedParisVisit(visit, ItineraryTimeWindow(at(10), at(11)), "Tuileries")),
            emptyList()
        )
    }

    private fun at(hour: Int): Instant = date.atTime(hour, 0).atZone(zone).toInstant()
}
