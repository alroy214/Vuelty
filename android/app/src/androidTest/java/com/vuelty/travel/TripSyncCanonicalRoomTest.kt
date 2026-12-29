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
class TripSyncCanonicalRoomTest {
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private val dbName="canonical-sync-fixture-${UUID.randomUUID()}"
    private val id="canonical-trip"
    private val first=LocalDate.of(2031,6,1)
    private val last=first.plusDays(6)
    private val trip=DriveSyncTrip(id,"Fixture",first,last,"City",1,null,"EUR","ALL")
    private val binding=TripSyncIntegration.Binding(id,"canonical-fixture-file",
        TripSyncIntegration.Format.GOOGLE_SHEETS,"fixture-canonical-nonce")
    private fun event(uid:String,days:Long,title:String,locked:Boolean=false,
        status:DriveSyncStatus=DriveSyncStatus.PLAN,scenario:String="ALL") : DriveSyncEvent {
        val start=DriveSyncEndpoint(first.plusDays(days),LocalTime.of(9,0),ZoneId.of("Europe/Paris"),ZoneOffset.ofHours(2))
        return DriveSyncEvent(id,uid,start,start.copy(time=LocalTime.of(10,0)),title,
            Category.SIGHTSEEING,DriveTripSyncSchema.lightColor(Category.SIGHTSEEING),"City","Place","Keep notes",
            status,if(locked)DriveSyncPrecision.CONFIRMED else DriveSyncPrecision.PROPOSED,
            scenario,true,1,"walk",locked,false)
    }
    private val legacy=event("legacy-event",0,"Legacy")
    private val lockedEvent=event("locked-event",1,"Protected",true,DriveSyncStatus.CONFIRMED)
    private val added=event("new-event",4,"New event")
    private val conditional=event("conditional-event",3,"Alternative",status=DriveSyncStatus.CONDITIONAL,scenario="ALT")
    private val lodging=TripSyncExtras.Row(TripSyncExtras.Kind.STAY,id,"stay-1",mapOf(
        "check_in" to first.toString(),"check_out" to first.plusDays(1).toString(),"city" to "City",
        "area" to "Area","scenario" to "ALL","status" to "PLAN"),1,false)
    private val budget=TripSyncExtras.Row(TripSyncExtras.Kind.BUDGET,id,"budget-1",mapOf(
        "category" to "FOOD","title" to "Meals","quantity" to "2","unit_price" to "4.5","currency" to "EUR",
        "exchange_rate_ils" to "","actual_amount" to "","status" to "ESTIMATE"),1,false)
    private val checklist=TripSyncExtras.Row(TripSyncExtras.Kind.CHECK,id,"check-1",mapOf(
        "title" to "Prepare","status" to "OPEN","scenario" to "ALL","due_date" to "","notes" to "Keep"),1,false)
    private fun workbook(events:List<DriveSyncEvent>)=TripSyncIntegration.Workbook(DriveSyncSnapshot(trip,events),
        TripSyncExtras.Snapshot(id,first,last,listOf(lodging),listOf(budget),listOf(checklist)))
    private fun raw(row:DriveSyncEvent,withTiming:Boolean): EventRow {
        val interval=if(withTiming)TravelInterval(checkNotNull(row.start.resolved()),checkNotNull(row.end?.resolved()))else null
        return EventRow(id,row.eventUid,row.title,row.start.date.toString(),row.start.time.toString(),
            row.end?.time.toString(),row.category.name,row.location,row.notes,row.locked,interval?.let(TravelIntervalStorage::encode))
    }
    private fun open()=Room.databaseBuilder(context,TravelDatabase::class.java,dbName)
        .addMigrations(TravelDatabase.MIGRATION_1_2,TravelDatabase.MIGRATION_2_3,TravelDatabase.MIGRATION_3_4).build()
    private inline fun <R> TravelDatabase.withFixture(block:(TravelDatabase)->R):R =
        try { block(this) } finally { close() }
    @After fun cleanup(){context.deleteDatabase(dbName)}
    private fun create(dao:TravelDao){
        dao.create(TripRow(id,trip.title,trip.destination,first.toString(),last.toString(),1,"","EUR","","",false,0),
            listOf(raw(legacy,false),raw(lockedEvent,true)),
            listOf(StayRow(id,lodging.uid,"Existing Hotel",first.toString(),first.plusDays(1).toString(),"Address","Private reference")))
    }
    private fun stage(repo:TripRepository,from:List<DriveSyncEvent>,to:List<DriveSyncEvent>){
        val anchor=checkNotNull(repo.syncAnchor(id))
        val base=TripSyncIntegration.Base(binding,workbook(from))
        val local=TripSyncIntegration.Local(anchor.trip.revision,workbook(from))
        val remote=TripSyncIntegration.Remote(binding.selectedFileId,binding.format,"fixture-token",workbook(to))
        val review=checkNotNull(repo.prepareSyncDraftReview(anchor,binding,base,local,remote))
        assertEquals(TripSyncDraftResult.STAGED,repo.stageReviewedSyncDraft(anchor,binding,base,local,remote,review.approvalKey))
    }

    @Test fun committedCanonicalRoundtripAndSafeProjectionSurviveReopen() {
        lateinit var key:String
        open().withFixture { db ->
            val dao=db.travelDao();val repo=TripRepository(dao);create(dao)
            val legacyState=repo.canonicalSync(id) as TripSyncCanonicalRead.LegacyUnresolved
            assertEquals(setOf(legacy.eventUid,lockedEvent.eventUid),legacyState.eventIds)
            stage(repo,listOf(legacy,lockedEvent),listOf(legacy,lockedEvent,added,conditional))
            val review=repo.prepareCanonicalSync(id) as TripSyncCanonicalReview.Ready
            key=review.approvalKey
            assertEquals(TripSyncCanonicalResult.INVALID,repo.commitReviewedCanonicalSync(id,"wrong"))
            assertEquals(TripSyncCanonicalResult.COMMITTED,repo.commitReviewedCanonicalSync(id,key))
            assertEquals(3L,dao.trip(id)!!.revision)
            assertEquals(raw(legacy,false),dao.event(id,legacy.eventUid))
            assertEquals(raw(lockedEvent,true),dao.event(id,lockedEvent.eventUid))
            assertEquals(raw(added,true),dao.event(id,added.eventUid))
            assertNull(dao.event(id,conditional.eventUid))
            assertEquals("Private reference",dao.stays(id).single().reference)
            assertEquals(TripSyncCanonicalResult.ALREADY_COMMITTED,repo.commitReviewedCanonicalSync(id,key))
        }
        open().withFixture { db ->
            val dao=db.travelDao();val repo=TripRepository(dao)
            val current=repo.canonicalSync(id) as TripSyncCanonicalRead.Current
            assertEquals(setOf(legacy,lockedEvent,added,conditional),current.workbook.core.events.toSet())
            assertEquals(listOf(lodging),current.workbook.extras.stays)
            assertEquals(listOf(budget),current.workbook.extras.budget)
            assertEquals(listOf(checklist),current.workbook.extras.checklist)
            assertEquals(TripSyncProjection.PENDING_LEGACY_TIMING,current.projection["EVENT" to legacy.eventUid])
            assertEquals(TripSyncProjection.PROJECTED_EVENT,current.projection["EVENT" to added.eventUid])
            assertEquals(TripSyncProjection.PENDING_SCENARIO,current.projection["EVENT" to conditional.eventUid])
            assertEquals(TripSyncProjection.PENDING_LODGING_DETAILS,current.projection["STAY" to lodging.uid])
            assertEquals(TripSyncCanonical.LOCAL_ONLY,current.state.state)
            assertEquals(TripSyncCanonicalResult.ALREADY_COMMITTED,repo.commitReviewedCanonicalSync(id,key))
            val snap=repo.calendar(id)
            assertTrue(repo.persist(id,CalendarSnapshot(snap.revision+1,snap.events.map {
                if(it.id==legacy.eventUid)it.copy(title="Edited locally")else it
            })))
            assertEquals(TripSyncCanonicalRead.Stale,repo.canonicalSync(id))
        }
    }

    @Test fun failureAfterCalendarAndTimingRollsBackRevisionAndBothCanonicalTables() {
        open().withFixture { db ->
            val dao=db.travelDao();val repo=TripRepository(dao);create(dao)
            stage(repo,listOf(legacy,lockedEvent),listOf(legacy,lockedEvent,added,conditional))
            val review=repo.prepareCanonicalSync(id) as TripSyncCanonicalReview.Ready
            db.openHelper.writableDatabase.execSQL("CREATE TRIGGER fail_canonical_fixture BEFORE INSERT ON trip_sync_canonical_rows BEGIN SELECT RAISE(ABORT,'synthetic canonical failure'); END")
            assertTrue(runCatching { repo.commitReviewedCanonicalSync(id,review.approvalKey) }.isFailure)
            assertEquals(1L,dao.trip(id)!!.revision)
            assertNull(dao.event(id,added.eventUid))
            assertNull(dao.syncCanonicalState(id))
            assertTrue(dao.syncCanonicalRows(id).isEmpty())
            assertEquals(TripSyncPersistence.WAITING,dao.syncJournal(id)!!.state)
            db.openHelper.writableDatabase.execSQL("DROP TRIGGER fail_canonical_fixture")
            assertEquals(TripSyncCanonicalResult.COMMITTED,repo.commitReviewedCanonicalSync(id,review.approvalKey))
        }
    }

    @Test fun legacyMissingAndProtectedMismatchBlockCanonicalCommit() {
        open().withFixture { db ->
            val dao=db.travelDao();val repo=TripRepository(dao);create(dao)
            stage(repo,listOf(legacy),listOf(legacy,added))
            assertEquals(TripSyncCanonicalReview.Blocked("LEGACY_ROWS_UNRESOLVED"),repo.prepareCanonicalSync(id))
            assertNull(dao.syncCanonicalState(id))
            assertEquals(1L,dao.trip(id)!!.revision)
            assertEquals(raw(lockedEvent,true),dao.event(id,lockedEvent.eventUid))
        }
    }

    @Test fun newOverlapAndUnknownLegacyClockRemainPendingInsteadOfBooking() {
        open().withFixture { db ->
            val dao=db.travelDao();val repo=TripRepository(dao);create(dao)
            val overlap=event("new-overlap",0,"Overlap")
            stage(repo,listOf(legacy,lockedEvent),listOf(legacy,lockedEvent,overlap))
            val review=repo.prepareCanonicalSync(id) as TripSyncCanonicalReview.Ready
            assertFalse(review.changesCalendar)
            assertEquals(TripSyncCanonicalResult.COMMITTED,repo.commitReviewedCanonicalSync(id,review.approvalKey))
            assertEquals(2L,dao.trip(id)!!.revision)
            assertNull(dao.event(id,overlap.eventUid))
            val current=repo.canonicalSync(id) as TripSyncCanonicalRead.Current
            assertEquals(TripSyncProjection.PENDING_OVERLAP,current.projection["EVENT" to overlap.eventUid])
            assertTrue(current.workbook.core.events.any { it.eventUid==overlap.eventUid })
        }
    }

    @Test fun reviewedWorkbookCannotChangeProtectedLegacyClockOrLock() {
        open().withFixture { db ->
            val dao=db.travelDao();val repo=TripRepository(dao);create(dao)
            val incorrect=lockedEvent.copy(locked=false,status=DriveSyncStatus.PLAN,timePrecision=DriveSyncPrecision.PROPOSED)
            stage(repo,listOf(legacy,incorrect),listOf(legacy,incorrect,added))
            assertEquals(TripSyncCanonicalReview.Blocked("PROTECTED_LEGACY_ROW"),repo.prepareCanonicalSync(id))
            assertNull(dao.syncCanonicalState(id))
            assertEquals(raw(lockedEvent,true),dao.event(id,lockedEvent.eventUid))
        }
    }
}
