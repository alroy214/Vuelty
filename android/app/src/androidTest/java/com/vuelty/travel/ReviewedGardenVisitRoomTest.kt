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
    fun boundedGapRequiresStoredZoneAndRechecksWindowFreshnessRevisionAndOverlap() = withDao { dao ->
        val exact = visit.copy(start = "10:15", end = "10:45", travelTiming = timing("10:15", "10:45"))
        val gapStart = checked.plusSeconds(900)
        val gapEnd = checked.plusSeconds(2700)
        prepare(dao, booking)
        assertEquals(ReviewedVisitWrite.STALE, dao.appendReviewedGardenVisit(exact, 0, checked, now, gapStart, gapEnd))
        assertTrue(dao.writeConfirmedDayZone(trip.id, day, 0, "Europe/Paris"))
        assertEquals(ReviewedVisitWrite.STALE, dao.appendReviewedGardenVisit(exact, 0, checked, now, gapStart, gapEnd))
        assertEquals(ReviewedVisitWrite.STALE,
            dao.appendReviewedGardenVisit(exact, 1, checked, now, gapStart, gapEnd.minusSeconds(1)))
        assertEquals(ReviewedVisitWrite.STALE,
            dao.appendReviewedGardenVisit(exact, 1, checked, checked.plusSeconds(600), gapStart, gapEnd))
        val overlap = booking.copy(start = "10:30", end = "10:40", travelTiming = timing("10:30", "10:40"))
        dao.upsertEvents(listOf(overlap))
        assertEquals(ReviewedVisitWrite.CONFLICT, dao.appendReviewedGardenVisit(exact, 1, checked, now, gapStart, gapEnd))
        assertEquals(listOf(overlap), dao.events(trip.id))
        assertEquals(1L, dao.trip(trip.id)?.revision)
        assertNull(dao.event(trip.id, exact.id))
    }

    @Test
    fun pastedPlanTransactionRejectsStaleTripDuplicateAndRealOverlapWithoutWrites() = withDao { dao ->
        val planned = visit.copy(id = "449c98e0-be71-4dc5-8c6f-1521ce06be4c", title = "Pasted event",
            notes = PASTED_BOOKING_NOTES, category = Category.OTHER.name, location = "")
        prepare(dao, booking)
        assertEquals(ReviewedVisitWrite.STALE, dao.appendImportedBooking(trip, 8, planned, UnverifiedBookingSource.PASTED_TEXT))
        assertEquals(ReviewedVisitWrite.STALE, dao.appendImportedBooking(trip.copy(title = "Different trip"), 0, planned, UnverifiedBookingSource.PASTED_TEXT))
        assertEquals(ReviewedVisitWrite.CONFLICT, dao.appendImportedBooking(trip, 0, planned.copy(locked = true), UnverifiedBookingSource.PASTED_TEXT))
        assertEquals(ReviewedVisitWrite.CONFLICT, dao.appendImportedBooking(trip, 0, planned.copy(notes = "Raw input"), UnverifiedBookingSource.PASTED_TEXT))
        assertEquals(ReviewedVisitWrite.CONFLICT,
            dao.appendImportedBooking(trip, 0, planned, UnverifiedBookingSource.LOCAL_ICS))
        assertEquals(ReviewedVisitWrite.CONFLICT,
            dao.appendImportedBooking(trip, 0, planned.copy(notes = ICS_BOOKING_NOTES), UnverifiedBookingSource.PASTED_TEXT))
        val duplicate = booking.copy(title = planned.title, start = planned.start, end = planned.end,
            travelTiming = planned.travelTiming)
        dao.upsertEvents(listOf(duplicate))
        assertEquals(ReviewedVisitWrite.CONFLICT, dao.appendImportedBooking(trip, 0, planned, UnverifiedBookingSource.PASTED_TEXT))
        assertEquals(listOf(duplicate), dao.events(trip.id))
        val overlap = booking.copy(start = "09:10", end = "09:20",
            travelTiming = "1|${day}T09:10|UTC|Z|${day}T09:20|UTC|Z")
        dao.upsertEvents(listOf(overlap))
        assertEquals(ReviewedVisitWrite.CONFLICT, dao.appendImportedBooking(trip, 0, planned, UnverifiedBookingSource.PASTED_TEXT))
        val unresolved = overlap.copy(travelTiming = null)
        dao.upsertEvents(listOf(unresolved))
        assertEquals(ReviewedVisitWrite.CONFLICT, dao.appendImportedBooking(trip, 0, planned, UnverifiedBookingSource.PASTED_TEXT))
        assertEquals(listOf(unresolved), dao.events(trip.id))
        assertEquals(0L, dao.trip(trip.id)?.revision)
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

    @Test
    fun savesAllThreeWalkRowsOnceAndReopensOfflineWithoutChangingBooking() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "reviewed-pair-" + java.util.UUID.randomUUID() + ".db"
        fun open() = Room.databaseBuilder(context, TravelDatabase::class.java, name).build()
        try {
            withDb(open()) { database ->
                val dao = database.travelDao()
                val laterBooking = booking.copy(start = "14:00", end = "15:00", travelTiming = timing("14:00", "15:00"))
                prepare(dao, laterBooking)
                val repo = TripRepository(dao)
                val approval = reviewedPair(repo)
                // The read and derived review do not write or reserve anything.
                assertEquals(listOf(laterBooking), dao.events(trip.id))
                assertEquals(ReviewedVisitWrite.SAVED, repo.appendReviewedParisWalkPair(approval, now))
                assertEquals(ReviewedVisitWrite.ALREADY_SAVED, repo.appendReviewedParisWalkPair(approval, now))
                assertEquals(1L, dao.trip(trip.id)?.revision)
                assertEquals(laterBooking, dao.event(trip.id, booking.id))
                assertEquals(ReviewedVisitWrite.CONFLICT, dao.appendReviewedGardenVisit(visit, 1, checked, now))
                assertEquals(false, dao.writeCalendar(trip.id, CalendarSnapshot(2, listOf(
                    repo.calendar(trip.id).events.single { it.id == booking.id },
                )), emptySet()))
            }
            withDb(open()) { database ->
                val repo = TripRepository(database.travelDao())
                val rows = repo.calendar(trip.id).events.filter { isReviewedParisWalkPairEvent(it.id) }
                assertEquals(listOf("10:05", "10:35", "11:30"), rows.map { it.start.toString() })
                assertEquals(listOf("10:35", "11:30", "12:00"), rows.map { it.end.toString() })
                assertTrue(rows.all { !it.locked && repo.timing(trip.id, it.id) is TravelIntervalStorage.Read.Resolved })
                assertTrue(rows[0].notes.contains(parisGardenSource.toString()))
                assertTrue(rows[1].notes.contains("https://data.geopf.fr/"))
                assertTrue(rows[2].notes.contains(parisMonceauSource.toString()))
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun rejectsChangedWalkOverlapAndPartialCollisionWithoutWritingTheOtherRows() = withDao { dao ->
        val laterBooking = booking.copy(start = "14:00", end = "15:00", travelTiming = timing("14:00", "15:00"))
        prepare(dao, laterBooking)
        val repo = TripRepository(dao)
        val approval = reviewedPair(repo)
        val duringWalk = booking.copy(start = "10:45", end = "11:00", travelTiming = timing("10:45", "11:00"))
        // Simulate out-of-band change with no revision bump; the transaction still checks occupation.
        dao.upsertEvents(listOf(duringWalk))
        assertEquals(ReviewedVisitWrite.CONFLICT, repo.appendReviewedParisWalkPair(approval, now))
        assertEquals(listOf(duringWalk), dao.events(trip.id))
        dao.upsertEvents(listOf(laterBooking))
        val collision = laterBooking.copy(id = reviewedParisWalkPairIds(day).first())
        dao.upsertEvents(listOf(collision))
        assertEquals(ReviewedVisitWrite.CONFLICT, repo.appendReviewedParisWalkPair(approval, now))
        assertEquals(setOf(laterBooking, collision), dao.events(trip.id).toSet())
        assertEquals(0L, dao.trip(trip.id)?.revision)
    }

    @Test
    fun removesOnlyTheCompleteReviewedPlanInOneRevision() = withDao { dao ->
        val laterBooking = booking.copy(start = "14:00", end = "15:00", travelTiming = timing("14:00", "15:00"))
        prepare(dao, laterBooking)
        val repo = TripRepository(dao)
        assertEquals(ReviewedVisitWrite.SAVED, repo.appendReviewedParisWalkPair(reviewedPair(repo), now))
        assertEquals(ReviewedVisitWrite.STALE, repo.removeReviewedParisWalkPair(trip.id, day, 0))
        assertEquals(4, dao.events(trip.id).size)
        assertEquals(ReviewedVisitWrite.SAVED, repo.removeReviewedParisWalkPair(trip.id, day, 1))
        assertEquals(listOf(laterBooking), dao.events(trip.id))
        assertEquals(2L, dao.trip(trip.id)?.revision)
    }

    private fun reviewedPair(repo: TripRepository): ReviewedParisWalkPair {
        val selected = DayPreviewContext(trip.id, 0, day, parisReviewZone)
        fun hour(value: Int) = day.atTime(value, 0).atZone(parisReviewZone).toInstant()
        val nelson = PublishedParisGardenHours(day, checked, ItineraryTimeWindow(hour(0), hour(0).plusSeconds(86_400)))
        val monceau = PublishedMonceauHours(day, checked, ItineraryTimeWindow(hour(7), hour(20)))
        val route = ParisDirectedWalkReview(selected, checked, 3286.1, 3276.6, day,
            ignPedestrianRequest(IgnRoutePoint(2.342577, 48.862258), IgnRoutePoint(2.309907, 48.878181)),
            listOf(IgnRoutePoint(2.342493, 48.862278), IgnRoutePoint(2.342607, 48.862486),
                IgnRoutePoint(2.310037, 48.87793), IgnRoutePoint(2.30991, 48.878182)), ParisWalkTarget.MONCEAU)
        return checkNotNull(ReviewedParisWalkPair.from(selected, checkNotNull(repo.timeline(trip.id)),
            nelson, ParisGardenVisitLength.STANDARD, route, monceau, now))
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
