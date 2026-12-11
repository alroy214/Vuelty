package com.vuelty.travel

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReviewedGardenVisitRoomTest {
    private val day = LocalDate.of(2026, 12, 11)
    private val checked = Instant.parse("2026-12-11T09:00:00Z")
    private val now = checked.plusSeconds(10)
    private val trip = Trip("review-append", "Selected trip", "Paris, France", day, day)
    private val visit = EventRow(
        trip.id, reviewedGardenEventId(day), "Jardin Nelson Mandela: public paths", day.toString(),
        "10:05", "10:35", Category.SIGHTSEEING.name, "Jardin Nelson Mandela, Paris",
        reviewedGardenNotes(checked), false, timing("10:05", "10:35"),
    )
    private val booking = EventRow(
        trip.id, "approved-train", "Booked train", day.toString(), "11:00", "12:00",
        Category.TRANSIT.name, "Paris", "Leave untouched", true, timing("11:00", "12:00"),
    )

    @Test
    fun appendsAtomicallyAndReopensOfflineWithoutChangingApprovedBooking() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "reviewed-visit-" + java.util.UUID.randomUUID() + ".db"
        fun open() = Room.databaseBuilder(context, TravelDatabase::class.java, databaseName).build()
        try {
            withDb(open()) { database ->
                val dao = database.travelDao()
                prepare(dao, booking)
                assertNull(dao.event(trip.id, visit.id))
                assertEquals(ReviewedVisitWrite.SAVED, dao.appendReviewedGardenVisit(visit, 0, checked, now))
                assertEquals(ReviewedVisitWrite.ALREADY_SAVED, dao.appendReviewedGardenVisit(visit, 0, checked, now))
                assertEquals(1L, dao.trip(trip.id)?.revision)
                assertEquals(booking, dao.event(trip.id, booking.id))
            }
            withDb(open()) { database ->
                val repo = TripRepository(database.travelDao())
                val saved = repo.workspace(trip.id).calendar.events.single { it.id == visit.id }
                assertTrue(saved.notes.contains(parisGardenSource.toString()))
                assertNotNull(repo.timing(trip.id, saved.id) as? TravelIntervalStorage.Read.Resolved)
                assertNull(repo.confirmedDayZone(trip.id, day, 1))
                assertEquals(booking, database.travelDao().event(trip.id, booking.id))
            }
        } finally {
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun rejectsStaleWrongZoneAndUnknownTimingWithoutAnyWrites() = withDao { dao ->
        prepare(dao, booking)
        assertEquals(ReviewedVisitWrite.STALE, dao.appendReviewedGardenVisit(visit, 2, checked, now))
        assertEquals(ReviewedVisitWrite.STALE, dao.appendReviewedGardenVisit(visit, 0, checked, checked.plusSeconds(301)))
        assertEquals(listOf(booking), dao.events(trip.id))
        assertEquals(0L, dao.trip(trip.id)?.revision)
        assertTrue(dao.writeConfirmedDayZone(trip.id, day, 0, "Europe/Berlin"))
        assertEquals(ReviewedVisitWrite.STALE, dao.appendReviewedGardenVisit(visit, 1, checked, now))
        assertEquals(listOf(booking), dao.events(trip.id))
        val unknown = booking.copy(tripId = "unknown-timeline", travelTiming = null)
        prepare(dao, unknown)
        assertEquals(ReviewedVisitWrite.CONFLICT,
            dao.appendReviewedGardenVisit(visit.copy(tripId = unknown.tripId), 0, checked, now))
        assertEquals(listOf(unknown), dao.events(unknown.tripId))
    }

    @Test
    fun deterministicIdCollisionCannotReplaceAnExistingRecord() = withDao { dao ->
        val occupiedId = booking.copy(id = visit.id)
        prepare(dao, occupiedId)
        assertEquals(ReviewedVisitWrite.CONFLICT, dao.appendReviewedGardenVisit(visit, 0, checked, now))
        assertEquals(listOf(occupiedId), dao.events(trip.id))
        assertEquals(0L, dao.trip(trip.id)?.revision)
    }

    @Test
    fun rejectsRealOverlapAcrossTimeZonesWithoutChangingProtectedBytes() = withDao { dao ->
        val overlapping = booking.copy(start = "09:10", end = "09:20",
            travelTiming = "1|${day}T09:10|UTC|Z|${day}T09:20|UTC|Z")
        prepare(dao, overlapping)
        assertEquals(ReviewedVisitWrite.CONFLICT, dao.appendReviewedGardenVisit(visit, 0, checked, now))
        assertEquals(listOf(overlapping), dao.events(trip.id))
        assertEquals(0L, dao.trip(trip.id)?.revision)
    }

    @Test
    fun refusesAnOldConfirmationAfterDestinationChangesAtSameRevision() = withDao { dao ->
        prepare(dao, booking)
        val stored = checkNotNull(dao.trip(trip.id))
        assertEquals(1, dao.updateTrip(stored.copy(destinations = "Paris, Texas")))
        assertEquals(ReviewedVisitWrite.STALE, dao.appendReviewedGardenVisit(visit, stored.revision, checked, now))
        assertEquals(listOf(booking), dao.events(trip.id))
        assertEquals(stored.revision, dao.trip(trip.id)?.revision)
    }

    @Test
    fun monceauUsesPinnedSourceAndCannotBypassStaleOrOverlapGates() = withDao { dao ->
        val venue = ReviewedParisVenue.MONCEAU
        val monceau = visit.copy(id = venue.eventId(day), title = venue.title,
            location = venue.location, notes = venue.notes(checked))
        val overlap = booking.copy(start = "10:15", end = "10:45",
            travelTiming = timing("10:15", "10:45"))
        prepare(dao, overlap)
        assertEquals(ReviewedVisitWrite.CONFLICT,
            dao.appendReviewedGardenVisit(monceau.copy(notes = reviewedGardenNotes(checked)), 0, checked, now))
        assertEquals(ReviewedVisitWrite.CONFLICT, dao.appendReviewedGardenVisit(monceau, 0, checked, now))
        assertEquals(ReviewedVisitWrite.STALE, dao.appendReviewedGardenVisit(monceau, 1, checked, now))
        assertEquals(ReviewedVisitWrite.STALE, dao.appendReviewedGardenVisit(monceau, 0, checked, checked.plusSeconds(301)))
        assertEquals(listOf(overlap), dao.events(trip.id))
        assertEquals(0L, dao.trip(trip.id)?.revision)
    }

    private fun prepare(dao: TravelDao, existing: EventRow) {
        dao.create(TripRow(existing.tripId, trip.title, trip.destinations, day.toString(), day.toString(),
            trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false), listOf(existing), emptyList())
    }

    private fun withDao(block: (TravelDao) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        withDb(Room.inMemoryDatabaseBuilder(context, TravelDatabase::class.java).build()) { block(it.travelDao()) }
    }

    private fun withDb(database: TravelDatabase, block: (TravelDatabase) -> Unit) {
        try {
            block(database)
        } finally {
            database.close()
        }
    }

    private fun timing(start: String, end: String): String =
        "1|${day}T$start|Europe/Paris|+01:00|${day}T$end|Europe/Paris|+01:00"
}
