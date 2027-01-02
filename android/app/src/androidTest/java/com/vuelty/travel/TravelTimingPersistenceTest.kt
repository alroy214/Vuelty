package com.vuelty.travel

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TravelTimingPersistenceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val databaseName = "timing-test-${UUID.randomUUID()}"
    private val departureDate = LocalDate.parse("2027-05-01")
    private val interval = TravelInterval(
        TravelEndpoint.resolve(departureDate.atTime(10, 0), ZoneId.of("Europe/Madrid")),
        TravelEndpoint.resolve(departureDate.atTime(13, 0), ZoneId.of("Europe/Athens"))
    )

    @After fun cleanup() {
        context.deleteDatabase(databaseName)
    }

    @Test fun versionOneRowsMigrateWithoutInventingTiming() {
        // The four pre-migration Room table layouts, without the schema identity table:
        // Room must validate the whole upgraded SQLite schema when it opens this fixture.
        context.openOrCreateDatabase(databaseName, 0, null).use { db ->
            createLegacySchema(db)
            db.execSQL("INSERT INTO trips VALUES ('trip','Trip','Madrid', '2027-05-01','2027-05-03',1,'','','','',0,7)")
            db.execSQL("INSERT INTO events VALUES ('trip','event','Flight','2027-05-01','10:00','13:00','SIGHTSEEING','Madrid','Keep me',1)")
            db.execSQL("INSERT INTO stays VALUES ('trip','stay','Hotel','2027-05-01','2027-05-02','Address','Ref')")
            db.execSQL("INSERT INTO metadata VALUES ('legacy-import','1')")
            db.version = 1
        }
        withDatabase { db ->
            val dao = db.travelDao()
            val repo = TripRepository(dao)
            val workspace = repo.workspace("trip")
            assertEquals(7L, workspace.calendar.revision)
            assertEquals("Keep me", workspace.calendar.events.single().notes)
            assertTrue(workspace.calendar.events.single().locked)
            assertEquals("Hotel", repo.stays("trip").single().name)
            assertEquals("1", dao.meta("legacy-import"))
            assertEquals(TravelIntervalStorage.Read.Legacy, repo.timing("trip", "event"))
            assertNull(dao.event("trip", "event")!!.travelTiming)
            assertTrue(repo.saveTiming("trip", "event", 7, interval))
        }
        withDatabase { db ->
            val repo = TripRepository(db.travelDao())
            assertEquals(TravelIntervalStorage.Read.Resolved(interval), repo.timing("trip", "event"))
            assertEquals(8L, repo.calendar("trip").revision)
        }
    }

    @Test fun unrelatedEditsKeepTimingAndClockEditsInvalidateIt() {
        withDatabase { db ->
            val repo = TripRepository(db.travelDao())
            val trip = Trip(title = "Trip", destinations = "Madrid", start = departureDate, end = departureDate.plusDays(2))
            val event = Event(title = "Flight", date = departureDate, start = LocalTime.of(10, 0),
                end = LocalTime.of(13, 0), category = Category.SIGHTSEEING)
            assertTrue(repo.create(trip))
            assertTrue(repo.persist(trip.id, CalendarSnapshot(1, listOf(event))))
            assertNull(repo.timing(trip.id, "missing"))
            assertFalse(repo.saveTiming(trip.id, event.id, 0, interval))
            val mismatch = TravelInterval(interval.start.copy(localTime = departureDate.atTime(9, 0)), interval.end)
            assertFalse(repo.saveTiming(trip.id, event.id, 1, mismatch))
            assertTrue(repo.saveTiming(trip.id, event.id, 1, interval))
            assertTrue(repo.saveTiming(trip.id, event.id, 2, interval))
            assertEquals(2L, repo.calendar(trip.id).revision)
            val updated = event.copy(notes = "Gate A2")
            assertTrue(repo.persist(trip.id, CalendarSnapshot(3, listOf(updated))))
            assertEquals(TravelIntervalStorage.Read.Resolved(interval), repo.timing(trip.id, event.id))
            assertTrue(repo.persist(trip.id, CalendarSnapshot(4, listOf(updated.copy(end = LocalTime.of(14, 0))))))
            assertEquals(TravelIntervalStorage.Read.Legacy, repo.timing(trip.id, event.id))
        }
    }

    @Test fun futureRecordSurvivesNonTimingEditsAndCannotBeSilentlyReplaced() {
        withDatabase { db ->
            val dao = db.travelDao()
            val repo = TripRepository(dao)
            val trip = Trip(title = "Trip", destinations = "Madrid", start = departureDate, end = departureDate.plusDays(2))
            val event = Event(title = "Flight", date = departureDate, start = LocalTime.of(10, 0),
                end = LocalTime.of(13, 0), category = Category.SIGHTSEEING)
            assertTrue(repo.create(trip))
            assertTrue(repo.persist(trip.id, CalendarSnapshot(1, listOf(event))))
            val futureRecord = "2|future-format"
            dao.upsertEvents(listOf(requireNotNull(dao.event(trip.id, event.id)).copy(travelTiming = futureRecord)))
            assertEquals(TravelIntervalStorage.Read.Invalid, repo.timing(trip.id, event.id))
            val updated = event.copy(notes = "Gate B1")
            assertTrue(repo.persist(trip.id, CalendarSnapshot(2, listOf(updated))))
            assertFalse(repo.saveTiming(trip.id, event.id, 2, interval))
            assertFalse(repo.persist(trip.id, CalendarSnapshot(3, listOf(updated.copy(end = LocalTime.of(14, 0))))))
            assertEquals(futureRecord, dao.event(trip.id, event.id)?.travelTiming)
            assertEquals(2L, repo.calendar(trip.id).revision)
        }
    }

    @Test fun protectedTimingCannotBeReplacedWithoutAnApprovedCalendarChange() {
        withDatabase { db ->
            val repo = TripRepository(db.travelDao())
            val trip = Trip(title = "Trip", destinations = "Madrid", start = departureDate, end = departureDate.plusDays(2))
            val booking = Event(title = "Flight", date = departureDate, start = LocalTime.of(10, 0),
                end = LocalTime.of(13, 0), category = Category.SIGHTSEEING, locked = true)
            assertTrue(repo.create(trip))
            assertTrue(repo.persist(trip.id, CalendarSnapshot(1, listOf(booking))))
            val movedToNextDay = TravelInterval(interval.start,
                interval.end.copy(localTime = interval.end.localTime.plusDays(1)))
            assertFalse(repo.saveTiming(trip.id, booking.id, 1, movedToNextDay))
            assertTrue(repo.saveTiming(trip.id, booking.id, 1, interval))
            assertTrue(repo.saveTiming(trip.id, booking.id, 2, interval))
            val differentInstant = TravelInterval(
                TravelEndpoint.resolve(interval.start.localTime, ZoneId.of("Europe/London")),
                interval.end
            )
            assertFalse(repo.saveTiming(trip.id, booking.id, 2, differentInstant))
            val clockChanged = booking.copy(end = LocalTime.of(14, 0))
            assertFalse(repo.persist(trip.id, CalendarSnapshot(3, listOf(clockChanged)), emptySet()))
            assertEquals(TravelIntervalStorage.Read.Resolved(interval), repo.timing(trip.id, booking.id))
            assertEquals(2L, repo.calendar(trip.id).revision)
            assertTrue(repo.persist(trip.id, CalendarSnapshot(3, listOf(clockChanged)), setOf(booking.id)))
            assertEquals(TravelIntervalStorage.Read.Legacy, repo.timing(trip.id, booking.id))
        }
    }

    @Test fun missingProtectedEndClockCannotBeSilentlyFilledByTimingEnrichment() {
        withDatabase { db ->
            val repo = TripRepository(db.travelDao())
            val trip = Trip(title = "Trip", destinations = "Madrid", start = departureDate, end = departureDate.plusDays(2))
            val booking = Event(title = "Flight", date = departureDate, start = LocalTime.of(10, 0),
                end = null, category = Category.SIGHTSEEING, locked = true)
            assertTrue(repo.create(trip))
            assertTrue(repo.persist(trip.id, CalendarSnapshot(1, listOf(booking))))
            assertFalse(repo.saveTiming(trip.id, booking.id, 1, interval))
            assertEquals(TravelIntervalStorage.Read.Legacy, repo.timing(trip.id, booking.id))
            assertEquals(1L, repo.calendar(trip.id).revision)
        }
    }

    private inline fun withDatabase(block: (TravelDatabase) -> Unit) {
        val db = open()
        try {
            block(db)
        } finally {
            db.close()
        }
    }

    private fun open() = Room.databaseBuilder(context, TravelDatabase::class.java, databaseName)
        .addMigrations(TravelDatabase.MIGRATION_1_2, TravelDatabase.MIGRATION_2_3, TravelDatabase.MIGRATION_3_4,TravelDatabase.MIGRATION_4_5,TravelDatabase.MIGRATION_5_6,TravelDatabase.MIGRATION_6_7,TravelDatabase.MIGRATION_7_8,TravelDatabase.MIGRATION_8_9,TravelDatabase.MIGRATION_9_10,TravelDatabase.MIGRATION_10_11,TravelDatabase.MIGRATION_11_12)
        .build()

    private fun createLegacySchema(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE trips (id TEXT NOT NULL PRIMARY KEY, title TEXT NOT NULL, destinations TEXT NOT NULL,
                start TEXT NOT NULL, end TEXT NOT NULL, travelers INTEGER NOT NULL, budget TEXT NOT NULL,
                currency TEXT NOT NULL, interests TEXT NOT NULL, pace TEXT NOT NULL, demo INTEGER NOT NULL,
                revision INTEGER NOT NULL)
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE events (tripId TEXT NOT NULL, id TEXT NOT NULL, title TEXT NOT NULL, date TEXT NOT NULL,
                start TEXT NOT NULL, end TEXT, category TEXT NOT NULL, location TEXT NOT NULL, notes TEXT NOT NULL,
                locked INTEGER NOT NULL, PRIMARY KEY(tripId,id),
                FOREIGN KEY(tripId) REFERENCES trips(id) ON UPDATE NO ACTION ON DELETE CASCADE)
        """.trimIndent())
        db.execSQL("CREATE INDEX index_events_tripId ON events(tripId)")
        db.execSQL("""
            CREATE TABLE stays (tripId TEXT NOT NULL, id TEXT NOT NULL, name TEXT NOT NULL, checkIn TEXT NOT NULL,
                checkOut TEXT NOT NULL, address TEXT NOT NULL, reference TEXT NOT NULL, PRIMARY KEY(tripId,id),
                FOREIGN KEY(tripId) REFERENCES trips(id) ON UPDATE NO ACTION ON DELETE CASCADE)
        """.trimIndent())
        db.execSQL("CREATE INDEX index_stays_tripId ON stays(tripId)")
        db.execSQL("CREATE TABLE metadata (`key` TEXT NOT NULL PRIMARY KEY, value TEXT NOT NULL)")
    }
}
