package com.vuelty.travel

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReviewedGardenVisitEditRoomTest {
    private val day = LocalDate.of(2026, 12, 11)
    private val checked = Instant.parse("2026-12-11T09:00:00Z")
    private val trip = TripRow("edit-fixture", "Paris fixture", "Paris, France", day.toString(), day.plusDays(1).toString(),
        1, "", "EUR", "", "", false)
    private val visit = EventRow(
        trip.id, reviewedGardenEventId(day), "Jardin Nelson Mandela: public paths", day.toString(),
        "10:05", "10:35", Category.SIGHTSEEING.name, "Jardin Nelson Mandela, Paris",
        reviewedGardenNotes(checked), false, timing("10:05", "10:35"),
    )
    private val booking = EventRow(
        trip.id, "approved-train", "Approved train", day.toString(), "12:00", "13:00",
        Category.TRANSIT.name, "Paris station", "Original booking", true, timing("12:00", "13:00"),
    )

    @Test
    fun editsOnlyVisitAndRetainsHistoricalSourceAndResolvedTiming() = withDao { dao ->
        assertEquals(ReviewedVisitWrite.SAVED, edit(dao, "10:50", "11:20"))
        val updated = dao.event(trip.id, visit.id)!!
        assertEquals("10:50", updated.start)
        assertEquals("11:20", updated.end)
        assertEquals(timing("10:50", "11:20"), updated.travelTiming)
        assertTrue(updated.notes.startsWith(visit.notes))
        assertTrue(updated.notes.contains("10:05–10:35"))
        assertTrue(updated.notes.endsWith("The original source does not verify the edited time."))
        assertEquals(booking, dao.event(trip.id, booking.id))
        assertEquals(1L, dao.trip(trip.id)?.revision)
        assertEquals(ReviewedVisitWrite.ALREADY_SAVED, edit(dao, "10:50", "11:20", revision = 1))
        assertEquals(1L, dao.trip(trip.id)?.revision)
    }

    @Test
    fun staleCrossDayOverlapAndGenericMoveCannotChangeEitherRow() = withDao { dao ->
        assertEquals(ReviewedVisitWrite.STALE, edit(dao, "10:50", "11:20", revision = 5))
        assertEquals(ReviewedVisitWrite.CONFLICT, edit(dao, "10:50", "11:20", date = day.plusDays(1)))
        assertEquals(ReviewedVisitWrite.CONFLICT, edit(dao, "12:10", "12:40"))
        assertEquals(ReviewedVisitWrite.CONFLICT, dao.editReviewedGardenVisit(
            trip.id, booking.id, 0, day, LocalTime.of(13, 0), LocalTime.of(13, 30),
        ))
        val before = dao.readCalendar(trip.id)
        val edited = before.events.map {
            if (it.id == visit.id) it.copy(start = LocalTime.of(10, 50), end = LocalTime.of(11, 20)) else it
        }
        assertFalse(dao.writeCalendar(trip.id, CalendarSnapshot(1, edited), emptySet()))
        assertEquals(listOf(visit, booking), dao.events(trip.id))
        assertEquals(0L, dao.trip(trip.id)?.revision)
    }

    @Test
    fun monceauEditingRetainsItsOriginalSourceAndCannotOverwriteAnotherAppointment() = withDao { dao ->
        val venue = ReviewedParisVenue.MONCEAU
        val monceau = visit.copy(id = venue.eventId(day), title = venue.title, location = venue.location,
            start = "11:00", end = "11:30", notes = venue.notes(checked), travelTiming = timing("11:00", "11:30"))
        dao.upsertEvents(listOf(monceau))
        fun editMonceau(start: String, end: String, revision: Long = 0) =
            dao.editReviewedGardenVisit(trip.id, monceau.id, revision, day, LocalTime.parse(start), LocalTime.parse(end))
        assertEquals(ReviewedVisitWrite.STALE, editMonceau("11:10", "11:40", 5))
        assertEquals(ReviewedVisitWrite.CONFLICT, editMonceau("12:10", "12:40"))
        val snapshot = dao.readCalendar(trip.id)
        val forged = snapshot.events.map { if (it.id == monceau.id) it.copy(end = LocalTime.of(11, 40)) else it }
        assertFalse(dao.writeCalendar(trip.id, CalendarSnapshot(1, forged), emptySet()))
        assertEquals(monceau, dao.event(trip.id, monceau.id))
        assertEquals(0L, dao.trip(trip.id)?.revision)
        assertEquals(ReviewedVisitWrite.SAVED, editMonceau("11:10", "11:40"))
        val updated = checkNotNull(dao.event(trip.id, monceau.id))
        assertEquals(timing("11:10", "11:40"), updated.travelTiming)
        assertTrue(updated.notes.startsWith(monceau.notes))
        assertTrue(updated.notes.contains("11:00–11:30"))
        assertTrue(updated.notes.endsWith("The original source does not verify the edited time."))
        assertEquals(ReviewedVisitWrite.SAVED, editMonceau("11:15", "11:45", 1))
        assertEquals(updated.notes, dao.event(trip.id, monceau.id)?.notes)
        assertEquals(booking, dao.event(trip.id, booking.id))
        assertEquals(visit, dao.event(trip.id, visit.id))
    }

    private fun edit(
        dao: TravelDao, start: String, end: String, revision: Long = 0, date: LocalDate = day,
    ): ReviewedVisitWrite =
        dao.editReviewedGardenVisit(trip.id, visit.id, revision, date, LocalTime.parse(start), LocalTime.parse(end))

    private fun withDao(block: (TravelDao) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, TravelDatabase::class.java).build()
        try {
            val dao = database.travelDao()
            dao.create(trip, listOf(visit, booking), emptyList())
            block(dao)
        } finally {
            database.close()
        }
    }

    private fun timing(start: String, end: String): String =
        "1|${day}T$start|Europe/Paris|+01:00|${day}T$end|Europe/Paris|+01:00"
}
