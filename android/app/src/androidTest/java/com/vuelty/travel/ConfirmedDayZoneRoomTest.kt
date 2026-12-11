package com.vuelty.travel

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ConfirmedDayZoneRoomTest {
    private val day = LocalDate.parse("2026-12-10")
    private val trip = Trip("traveler:%_", "Paris → Berlin", "Paris, Berlin", day, day.plusDays(1))

    @Test
    fun confirmsOnlyOneDayAtCurrentRevisionWithoutEditingBookings() = withRepo { repo ->
        assertTrue(repo.create(trip))
        val booking = Event(id = "fixed", title = "Train", date = day, start = LocalTime.NOON,
            end = LocalTime.of(13, 0), category = Category.TRANSIT, locked = true)
        assertTrue(repo.persist(trip.id, CalendarSnapshot(1, listOf(booking))))
        val timing = repo.timing(trip.id, booking.id)
        assertNull(repo.confirmedDayZone(trip.id, day, 1))
        assertFalse(repo.setConfirmedDayZone(trip.id, day.minusDays(1), 1, "Europe/Paris"))
        assertFalse(repo.setConfirmedDayZone(trip.id, day, 1, "+01:00"))
        assertTrue(repo.setConfirmedDayZone(trip.id, day, 1, "Europe/Paris"))
        assertNull(repo.confirmedDayZone(trip.id, day, 1))
        assertFalse(repo.setConfirmedDayZone(trip.id, day, 1, "Europe/Berlin"))
        assertEquals(ZoneId.of("Europe/Paris"), repo.confirmedDayZone(trip.id, day, 2))
        assertNull(repo.confirmedDayZone(trip.id, day.plusDays(1), 2))
        assertTrue(repo.setConfirmedDayZone(trip.id, day, 2, "Europe/Paris"))
        assertEquals(CalendarSnapshot(2, listOf(booking)), repo.calendar(trip.id))
        assertEquals(timing, repo.timing(trip.id, booking.id))
        assertTrue(repo.setConfirmedDayZone(trip.id, day, 2, null))
        assertNull(repo.confirmedDayZone(trip.id, day, 3))
        assertEquals(CalendarSnapshot(3, listOf(booking)), repo.calendar(trip.id))
    }

    @Test
    fun invalidatesOnChangedTripContextAndDoesNotLeakAcrossTripsOrReuse() = withRepo { repo ->
        val secondTrip = trip.copy(id = trip.id + ":other")
        assertTrue(repo.create(trip))
        assertTrue(repo.create(secondTrip))
        assertTrue(repo.setConfirmedDayZone(trip.id, day, 0, "Europe/Paris"))
        assertTrue(repo.setConfirmedDayZone(secondTrip.id, day, 0, "Europe/Berlin"))
        assertTrue(repo.edit(trip.copy(title = "Renamed")))
        assertEquals(ZoneId.of("Europe/Paris"), repo.confirmedDayZone(trip.id, day, 2))
        assertTrue(repo.edit(trip.copy(destinations = "Prague")))
        assertNull(repo.confirmedDayZone(trip.id, day, 3))
        assertTrue(repo.setConfirmedDayZone(trip.id, day, 3, "Europe/Prague"))
        assertTrue(repo.delete(trip.id))
        assertTrue(repo.create(trip))
        assertNull(repo.confirmedDayZone(trip.id, day, 0))
        assertEquals(ZoneId.of("Europe/Berlin"), repo.confirmedDayZone(secondTrip.id, day, 1))
    }

    @Test
    fun reviewReadsTheZoneAndTimelineAtOneRevision() = withRepo { repo ->
        assertTrue(repo.create(trip))
        assertEquals(SelectedDayReviewData.ZoneMissing, repo.selectedDayReviewData(trip.id, day, 0))
        assertTrue(repo.setConfirmedDayZone(trip.id, day, 0, "Europe/Paris"))
        assertEquals(SelectedDayReviewData.Stale, repo.selectedDayReviewData(trip.id, day, 0))
        val current = repo.selectedDayReviewData(trip.id, day, 1) as SelectedDayReviewData.Current
        assertEquals(ZoneId.of("Europe/Paris"), current.zone)
        assertEquals(1L, current.timeline.revision)
        assertEquals(trip, current.timeline.trip)
        assertEquals(SelectedDayReviewData.ZoneMissing,
            repo.selectedDayReviewData(trip.id, day.plusDays(1), 1))
    }

    @Test
    fun explicitPreviewSessionZoneDoesNotPersistOrOverrideStoredDay() = withRepo { repo ->
        assertTrue(repo.create(trip))
        val before = repo.calendar(trip.id)
        val session = repo.selectedDayReviewData(trip.id, day, 0, ZoneId.of("Europe/Paris"))
            as SelectedDayReviewData.Current
        assertEquals(ZoneId.of("Europe/Paris"), session.zone)
        assertEquals(before, repo.calendar(trip.id))
        assertNull(repo.confirmedDayZone(trip.id, day, 0))
        assertEquals(SelectedDayReviewData.ZoneMissing, repo.selectedDayReviewData(trip.id, day, 0))
        assertTrue(repo.setConfirmedDayZone(trip.id, day, 0, "Europe/Berlin"))
        val stored = repo.selectedDayReviewData(trip.id, day, 1, ZoneId.of("Europe/Paris"))
            as SelectedDayReviewData.Current
        assertEquals(ZoneId.of("Europe/Berlin"), stored.zone)
    }

    @Test
    fun neverAssignsZonesToARecoveredDemoTrip() = withRepo { repo ->
        val demo = trip.copy(demo = true)
        assertTrue(repo.create(demo))
        assertFalse(repo.setConfirmedDayZone(demo.id, day, 0, "Europe/Paris"))
        assertNull(repo.confirmedDayZone(demo.id, day, 0))
    }

    private fun withRepo(block: (TripRepository) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, TravelDatabase::class.java).build()
        try {
            block(TripRepository(db.travelDao()))
        } finally {
            db.close()
        }
    }
}
