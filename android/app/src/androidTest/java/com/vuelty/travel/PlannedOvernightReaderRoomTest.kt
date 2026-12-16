package com.vuelty.travel

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlannedOvernightReaderRoomTest {
    @Test fun explicitMarkerIsReadAtExactRevisionAndNeverInferredForLegacyOrProtectedRows() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, TravelDatabase::class.java).build()
        try {
            val dao = db.travelDao()
            val date = LocalDate.parse("2026-12-15")
            val next = date.plusDays(1)
            val trip = Trip(title = "Synthetic trip", destinations = "Madrid", start = date, end = next)
            val row = EventRow(trip.id, "ordinary", "Fictional plan", date.toString(), "23:00",
                "01:00", Category.OTHER.name, "", "", false)
            val protected = row.copy(id = "protected", locked = true)
            dao.create(TripRow(trip.id, trip.title, trip.destinations, date.toString(), next.toString(),
                trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false),
                listOf(row, protected), emptyList())
            fun mark(id: String, value: String) = dao.putMeta(MetaRow(plannedOvernightKey(trip.id, id), value))
            assertEquals(PlannedOvernightRead.Legacy, dao.readPlannedOvernight(trip.id, row.id, 0))
            assertNull(dao.readPlannedOvernight(trip.id, row.id, 1))
            assertNotNull(dao.readIcsExportRows(trip.id))
            mark(row.id, "2|2026-12-16")
            assertNull(dao.readIcsExportRows(trip.id))
            assertEquals(PlannedOvernightRead.Unsupported, dao.readPlannedOvernight(trip.id, row.id, 0))
            mark(row.id, "1|2026-12-16")
            assertNull(dao.readIcsExportRows(trip.id))
            mark(protected.id, "1|2026-12-16")
            assertEquals(PlannedOvernightRead.Explicit(date.atTime(LocalTime.of(23, 0)), next.atTime(LocalTime.of(1, 0))),
                dao.readPlannedOvernight(trip.id, row.id, 0))
            assertEquals(PlannedOvernightRead.Unsupported, dao.readPlannedOvernight(trip.id, protected.id, 0))
            val workspace = dao.readWorkspace(trip.id)
            val occupancy = checkNotNull(workspace.plannedOvernight)
            assertEquals(0L, occupancy.revision)
            assertEquals(setOf(row.id, protected.id), workspace.calendar.events.map { it.id }.toSet())
            assertEquals(2, workspace.calendar.events.size)
            assertEquals(PlannedOvernightRead.Explicit(next.atStartOfDay(), next.atTime(1, 0)),
                occupancy.continuationOn(row.id, next, expectedRevision = 0))
            assertNull(occupancy.continuationOn(row.id, date, expectedRevision = 0))
            assertNull(occupancy.continuationOn(row.id, next, expectedRevision = 1))
            assertNull(occupancy.continuationOn(protected.id, next, expectedRevision = 0))
            assertEquals(PlannedOvernightRead.Unsupported, occupancy.markedEvents[protected.id])
            assertEquals(row, dao.event(trip.id, row.id))
            assertEquals(protected, dao.event(trip.id, protected.id))
            assertEquals(0L, dao.trip(trip.id)?.revision)
        } finally {
            db.close()
        }
    }
}
