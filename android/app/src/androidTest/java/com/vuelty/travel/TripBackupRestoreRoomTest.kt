package com.vuelty.travel

import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TripBackupRestoreRoomTest {
    @Test fun restoreCreatesOnlyANewLocalTripAndRollsBackOnFailure() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, TravelDatabase::class.java).build()
        try {
            val dao = db.travelDao()
            val repo = TripRepository(dao)
            val day = LocalDate.of(2026, 12, 15)
            val trip = Trip("existing-trip", "Original", "Paris", day, day.plusDays(1))
            val existing = EventRow(trip.id, "existing-provider-event", "Existing booking", day.toString(), "17:00",
                "18:00", Category.TRANSIT.name, "Saved location", "Saved note", true)
            dao.create(TripRow(trip.id, trip.title, trip.destinations, trip.start.toString(), trip.end.toString(),
                trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false), listOf(existing), emptyList())
            val interval = TravelInterval(
                TravelEndpoint.resolve(day.atTime(23, 0), ZoneId.of("Europe/Paris")),
                TravelEndpoint.resolve(day.plusDays(1).atTime(3, 0), ZoneId.of("Europe/Athens")),
            )
            val backup = TripBackupV1("Synthetic duplicate", "Paris Athens", day, day.plusDays(1), listOf(
                BackupEventV1(0, "known", day, LocalTime.of(23, 0), LocalTime.of(3, 0), Category.TRANSIT, interval),
                BackupEventV1(1, "unverified", day, LocalTime.of(18, 0), LocalTime.of(3, 0), Category.TRANSIT, null),
            ))
            val restored = repo.restoreTripBackup(backup)
            assertNotEquals(trip.id, restored.id)
            val restoredRows = dao.events(restored.id)
            assertEquals(2, restoredRows.map { it.id }.toSet().size)
            assertTrue(restoredRows.none { it.id == existing.id })
            assertTrue(restoredRows.all { !it.locked && it.location.isEmpty() && it.notes.isEmpty() })
            val known = restoredRows.single { it.title == "known" }
            assertEquals(TravelIntervalStorage.Read.Resolved(interval), TravelIntervalStorage.decode(known.travelTiming))
            val unknown = restoredRows.single { it.title == "unverified" }
            assertNull(unknown.travelTiming)
            assertNull(unknown.end)
            assertFalse(restored.demo)
            assertTrue(dao.stays(restored.id).isEmpty())
            assertEquals(listOf(existing), dao.events(trip.id))
            assertEquals(0L, dao.trip(trip.id)?.revision)

            val before = dao.trips()
            db.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER fixture_abort_restore BEFORE INSERT ON events " +
                    "WHEN NEW.title = 'reject me' BEGIN SELECT RAISE(ABORT, 'synthetic abort'); END",
            )
            val failure = backup.copy(events = listOf(backup.events.first(), backup.events.last().copy(title = "reject me")))
            assertThrows(SQLiteConstraintException::class.java) { repo.restoreTripBackup(failure) }
            assertEquals(before, dao.trips())
            assertEquals(listOf(existing), dao.events(trip.id))
            assertEquals(restoredRows, dao.events(restored.id))
        } finally {
            db.close()
        }
    }
}
