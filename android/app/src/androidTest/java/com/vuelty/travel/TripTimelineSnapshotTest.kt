package com.vuelty.travel

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TripTimelineSnapshotTest {
    private val date = LocalDate.parse("2027-05-01")
    private val madrid = ZoneId.of("Europe/Madrid")

    @Test fun snapshotKeepsEachTimingStateAndCannotCrossTripBoundaries() = withDao { dao ->
        val repo = TripRepository(dao)
        val trip = trip("one")
        val other = trip("two")
        val resolved = event("b", 10, 11).copy(locked = true)
        val legacy = event("a", 8, 9)
        val unreadable = event("c", 12, 13)
        val inconsistent = event("d", 14, 15)
        assertNull(repo.timeline("missing"))
        assertTrue(repo.create(trip))
        assertTrue(repo.create(other))
        assertEquals(TripTimelineSnapshot(trip, 0, emptyList()), repo.timeline(trip.id))
        assertTrue(repo.persist(trip.id, CalendarSnapshot(1, listOf(inconsistent, unreadable, resolved, legacy))))
        assertTrue(repo.persist(other.id, CalendarSnapshot(1, listOf(resolved))))
        val interval = interval(10, 11)
        assertTrue(repo.saveTiming(trip.id, resolved.id, 1, interval))
        dao.upsertEvents(listOf(
            requireNotNull(dao.event(trip.id, unreadable.id)).copy(travelTiming = "2|future-format"),
            requireNotNull(dao.event(trip.id, inconsistent.id)).copy(travelTiming = TravelIntervalStorage.encode(interval))
        ))
        val timeline = requireNotNull(repo.timeline(trip.id))
        assertEquals(trip, timeline.trip)
        assertEquals(2L, timeline.revision)
        assertEquals(listOf(
            TripTimelineEntry(legacy, TravelIntervalStorage.Read.Legacy),
            TripTimelineEntry(resolved, TravelIntervalStorage.Read.Resolved(interval)),
            TripTimelineEntry(unreadable, TravelIntervalStorage.Read.Invalid),
            TripTimelineEntry(inconsistent, TravelIntervalStorage.Read.Invalid)
        ), timeline.entries)
        assertEquals(TripTimelineSnapshot(other, 1, listOf(
            TripTimelineEntry(resolved, TravelIntervalStorage.Read.Legacy)
        )), repo.timeline(other.id))
        assertEquals(TravelIntervalStorage.Read.Invalid, repo.timing(trip.id, inconsistent.id))
    }

    @Test fun authorizedChangeProducesNewRevisionWithoutStaleTiming() = withDao { dao ->
        val repo = TripRepository(dao)
        val trip = trip("one")
        val event = event("flight", 10, 11).copy(locked = true)
        assertTrue(repo.create(trip))
        assertTrue(repo.persist(trip.id, CalendarSnapshot(1, listOf(event))))
        val interval = interval(10, 11)
        assertTrue(repo.saveTiming(trip.id, event.id, 1, interval))
        val before = requireNotNull(repo.timeline(trip.id))
        val edited = event.copy(end = LocalTime.NOON)
        assertTrue(repo.persist(trip.id, CalendarSnapshot(3, listOf(edited)), setOf(event.id)))
        assertEquals(TripTimelineSnapshot(trip, 2, listOf(
            TripTimelineEntry(event, TravelIntervalStorage.Read.Resolved(interval))
        )), before)
        assertEquals(TripTimelineSnapshot(trip, 3, listOf(
            TripTimelineEntry(edited, TravelIntervalStorage.Read.Legacy)
        )), repo.timeline(trip.id))
    }

    private fun trip(id: String) = Trip(id = id, title = "Trip", destinations = "Madrid", start = date, end = date.plusDays(1))

    private fun event(id: String, start: Int, end: Int) = Event(
        id = id, title = id, date = date, start = LocalTime.of(start, 0),
        end = LocalTime.of(end, 0), category = Category.TRANSIT
    )

    private fun interval(start: Int, end: Int) = TravelInterval(
        TravelEndpoint.resolve(date.atTime(start, 0), madrid),
        TravelEndpoint.resolve(date.atTime(end, 0), madrid)
    )

    private fun withDao(block: (TravelDao) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, TravelDatabase::class.java).build()
        try {
            block(db.travelDao())
        } finally {
            db.close()
        }
    }
}
