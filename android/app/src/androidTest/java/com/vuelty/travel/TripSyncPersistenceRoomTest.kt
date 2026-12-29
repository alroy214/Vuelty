package com.vuelty.travel

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TripSyncPersistenceRoomTest {
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private val dbName="sync-migration-fixture-${UUID.randomUUID()}"
    private val tripId="trip-fixture"
    private val first=LocalDate.of(2031,6,1)
    private val last=first.plusDays(5)
    private val binding=TripSyncIntegration.Binding(tripId,"fixture-file",
        TripSyncIntegration.Format.GOOGLE_SHEETS,"fixture-nonce")
    private val originalTrip=DriveSyncTrip(tripId,"Fixture",first,last,"City",1,null,"EUR","ALL")
    private val endpoint=DriveSyncEndpoint(first,LocalTime.of(9,0),ZoneId.of("Europe/Paris"),ZoneOffset.ofHours(2))
    private val planned=DriveSyncEvent(tripId,"fixture-event",endpoint,endpoint.copy(time=LocalTime.of(10,0)),
        "Visit",Category.SIGHTSEEING,DriveTripSyncSchema.lightColor(Category.SIGHTSEEING),"City","Location","Notes",
        DriveSyncStatus.PLAN,DriveSyncPrecision.PROPOSED,"ALL",true,1,"walk",false,false)

    private fun workbook(title: String="Visit"): TripSyncIntegration.Workbook {
        val stay=TripSyncExtras.Row(TripSyncExtras.Kind.STAY,tripId,"fixture-stay",mapOf(
            "check_in" to first.toString(),"check_out" to first.plusDays(1).toString(),"city" to "City",
            "area" to "Area","scenario" to "ALL","status" to "PLAN"),1,false)
        val budget=TripSyncExtras.Row(TripSyncExtras.Kind.BUDGET,tripId,"fixture-budget",mapOf(
            "category" to "FOOD","title" to "Meals","quantity" to "2","unit_price" to "4.5","currency" to "EUR",
            "exchange_rate_ils" to "","actual_amount" to "","status" to "ESTIMATE"),1,false)
        val check=TripSyncExtras.Row(TripSyncExtras.Kind.CHECK,tripId,"fixture-check",mapOf(
            "title" to "Prepare","status" to "OPEN","scenario" to "ALL","due_date" to "","notes" to ""),1,false)
        return TripSyncIntegration.Workbook(DriveSyncSnapshot(originalTrip,listOf(planned.copy(title=title))),
            TripSyncExtras.Snapshot(tripId,first,last,listOf(stay),listOf(budget),listOf(check)))
    }

    @After fun cleanup() { context.deleteDatabase(dbName) }

    private fun open()=Room.databaseBuilder(context,TravelDatabase::class.java,dbName)
        .addMigrations(TravelDatabase.MIGRATION_1_2,TravelDatabase.MIGRATION_2_3).build()

    private fun createV2Fixture() {
        context.openOrCreateDatabase(dbName,0,null).use { db ->
            db.execSQL("CREATE TABLE trips (id TEXT NOT NULL PRIMARY KEY,title TEXT NOT NULL,destinations TEXT NOT NULL,start TEXT NOT NULL,end TEXT NOT NULL,travelers INTEGER NOT NULL,budget TEXT NOT NULL,currency TEXT NOT NULL,interests TEXT NOT NULL,pace TEXT NOT NULL,demo INTEGER NOT NULL,revision INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE events (tripId TEXT NOT NULL,id TEXT NOT NULL,title TEXT NOT NULL,date TEXT NOT NULL,start TEXT NOT NULL,end TEXT,category TEXT NOT NULL,location TEXT NOT NULL,notes TEXT NOT NULL,locked INTEGER NOT NULL,travelTiming TEXT,PRIMARY KEY(tripId,id),FOREIGN KEY(tripId) REFERENCES trips(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
            db.execSQL("CREATE INDEX index_events_tripId ON events(tripId)")
            db.execSQL("CREATE TABLE stays (tripId TEXT NOT NULL,id TEXT NOT NULL,name TEXT NOT NULL,checkIn TEXT NOT NULL,checkOut TEXT NOT NULL,address TEXT NOT NULL,reference TEXT NOT NULL,PRIMARY KEY(tripId,id),FOREIGN KEY(tripId) REFERENCES trips(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
            db.execSQL("CREATE INDEX index_stays_tripId ON stays(tripId)")
            db.execSQL("CREATE TABLE metadata (`key` TEXT NOT NULL PRIMARY KEY,value TEXT NOT NULL)")
            db.execSQL("INSERT INTO trips VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",arrayOf(tripId,"Fixture","City",first.toString(),last.toString(),1,"","EUR","","",0,7))
            db.execSQL("INSERT INTO events VALUES (?,?,?,?,?,?,?,?,?,?,?)",arrayOf(tripId,"fixture-event","Visit",first.toString(),"09:00","10:00","SIGHTSEEING","Location","Notes",0,null))
            db.execSQL("INSERT INTO stays VALUES (?,?,?,?,?,?,?)",arrayOf(tripId,"fixture-stay","Hotel",first.toString(),first.plusDays(1).toString(),"Address","Reference"))
            db.execSQL("INSERT INTO metadata VALUES ('fixture-meta','preserved')")
            db.version=2
        }
    }

    private data class Request(val base: TripSyncIntegration.Base,val local: TripSyncIntegration.Local,
        val remote: TripSyncIntegration.Remote,val reviewKey: String)
    private fun request(): Request {
        val base=TripSyncIntegration.Base(binding,workbook())
        val local=TripSyncIntegration.Local(7,workbook())
        val remote=TripSyncIntegration.Remote(binding.selectedFileId,binding.format,"fixture-token",workbook("Changed"))
        val review=TripSyncIntegration.review(binding,7,base,local,remote) as TripSyncIntegration.Review.Required
        return Request(base,local,remote,review.proposal.reviewKey)
    }

    @Test fun migrationPreservesOldRowsAndDraftSurvivesReopenWithoutCalendarProjection() {
        createV2Fixture()
        val req=request()
        var anchor: TripSyncAnchor?=null
        open().use { db ->
            val dao=db.travelDao(); val repo=TripRepository(dao)
            anchor=checkNotNull(repo.syncAnchor(tripId))
            assertEquals(7L,anchor!!.trip.revision)
            assertEquals("preserved",dao.meta("fixture-meta"))
            assertEquals("Reference",anchor!!.stays.single().reference)
            assertNull(anchor!!.events.single().travelTiming)
            assertEquals(TripSyncDraftRead.Absent,repo.syncDraft(tripId))
            assertEquals(TripSyncDraftResult.INVALID,repo.stageReviewedSyncDraft(anchor!!,binding,req.base,req.local,req.remote,"wrong-key"))
            assertEquals(7L,dao.trip(tripId)!!.revision)
            assertEquals(TripSyncDraftResult.STAGED,repo.stageReviewedSyncDraft(anchor!!,binding,req.base,req.local,req.remote,req.reviewKey))
            assertEquals(8L,dao.trip(tripId)!!.revision)
            assertEquals("Visit",dao.event(tripId,"fixture-event")!!.title)
            assertEquals("Hotel",dao.stays(tripId).single().name)
            assertEquals("preserved",dao.meta("fixture-meta"))
        }
        open().use { db ->
            val dao=db.travelDao(); val repo=TripRepository(dao)
            val waiting=repo.syncDraft(tripId) as TripSyncDraftRead.Waiting
            assertEquals(TripSyncPersistence.WAITING,waiting.journal.state)
            assertEquals(binding.selectedFileId,waiting.journal.selectedFileId)
            assertEquals("Changed",waiting.workbook.core.events.single().title)
            assertEquals("Area",waiting.workbook.extras.stays.single().fields["area"])
            assertEquals("4.5",waiting.workbook.extras.budget.single().fields["unit_price"])
            assertEquals("OPEN",waiting.workbook.extras.checklist.single().fields["status"])
            assertEquals(TripSyncDraftResult.ALREADY_STAGED,
                repo.stageReviewedSyncDraft(anchor!!,binding,req.base,req.local,req.remote,req.reviewKey))
            assertEquals(8L,dao.trip(tripId)!!.revision)
            assertEquals(5,dao.syncDraftRows(tripId).size)
        }
    }

    @Test fun staleAnchorAndStayOnlyChangeFailClosed() {
        createV2Fixture()
        val req=request()
        open().use { db ->
            val dao=db.travelDao(); val repo=TripRepository(dao)
            val anchor=checkNotNull(repo.syncAnchor(tripId))
            dao.upsertStay(anchor.stays.single().copy(reference="Changed without revision"))
            assertEquals(TripSyncDraftResult.STALE,repo.stageReviewedSyncDraft(anchor,binding,req.base,req.local,req.remote,req.reviewKey))
            assertNull(dao.syncJournal(tripId))
            assertEquals(7L,dao.trip(tripId)!!.revision)
            val fresh=checkNotNull(repo.syncAnchor(tripId))
            assertEquals(TripSyncDraftResult.STAGED,repo.stageReviewedSyncDraft(fresh,binding,req.base,req.local,req.remote,req.reviewKey))
            dao.upsertStay(fresh.stays.single().copy(reference="Another stay change"))
            assertEquals(TripSyncDraftRead.Stale,repo.syncDraft(tripId))
        }
    }

    @Test fun deletingTripCascadesJournalAndDraftRows() {
        createV2Fixture()
        val req=request()
        open().use { db ->
            val dao=db.travelDao(); val repo=TripRepository(dao)
            val anchor=checkNotNull(repo.syncAnchor(tripId))
            assertEquals(TripSyncDraftResult.STAGED,repo.stageReviewedSyncDraft(anchor,binding,req.base,req.local,req.remote,req.reviewKey))
            assertTrue(repo.delete(tripId))
            assertNull(dao.syncJournal(tripId))
            assertTrue(dao.syncDraftRows(tripId).isEmpty())
        }
    }
}
