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
class NewTripImportRoomTest {
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private val dbName="canonical-sync-fixture-${UUID.randomUUID()}"
    private val id="canonical-trip"
    private val first=LocalDate.of(2031,6,1)
    private val last=first.plusDays(6)
    private val trip=DriveSyncTrip(id,"Fixture",first,last,"City",1,null,"EUR","ALL")
    private val binding=TripSyncIntegration.Binding(id,"canonical-fixture-file",
        TripSyncIntegration.Format.XLSX,"fixture-canonical-nonce")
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
        .addMigrations(TravelDatabase.MIGRATION_1_2,TravelDatabase.MIGRATION_2_3,TravelDatabase.MIGRATION_3_4,TravelDatabase.MIGRATION_4_5,TravelDatabase.MIGRATION_5_6,TravelDatabase.MIGRATION_6_7,TravelDatabase.MIGRATION_7_8,TravelDatabase.MIGRATION_8_9,TravelDatabase.MIGRATION_9_10,TravelDatabase.MIGRATION_10_11,TravelDatabase.MIGRATION_11_12).build()
    private inline fun <R> TravelDatabase.withFixture(block:(TravelDatabase)->R):R =
        try { block(this) } finally { close() }
    @After fun cleanup(){context.deleteDatabase(dbName)}

    private fun remote(book:TripSyncIntegration.Workbook=workbook(listOf(added)))=
        TripSyncIntegration.Remote(binding.selectedFileId,binding.format,"fixture-version",book)

    @Test fun explicitPreviewThenOneAtomicCreatePreservesCanonicalWorkbookAndExactTiming() {
        lateinit var marker:TripLocalIncarnation
        open().withFixture { db ->
            val dao=db.travelDao();val repo=TripRepository(dao)
            val src=remote()
            val review=checkNotNull(repo.prepareNewTripImport(binding,src))
            assertNull(dao.trip(id));assertNull(dao.syncJournal(id));assertNull(dao.syncCanonicalState(id))
            assertNull(dao.localTripIncarnation(id))
            assertEquals(TripSyncCanonicalResult.INVALID,repo.commitReviewedNewTripImport(binding,src,"wrong"))
            assertNull(dao.trip(id))
            assertEquals(TripSyncCanonicalResult.COMMITTED,repo.commitReviewedNewTripImport(binding,src,review.approvalKey))
            marker=checkNotNull(dao.localTripIncarnation(id));assertTrue(marker.generation>0)
            assertNull(dao.googleForegroundOrigin(id))
            assertEquals(raw(added,true),dao.event(id,added.eventUid))
            val state=repo.canonicalSync(id) as TripSyncCanonicalRead.Current
            assertEquals(src.workbook.core.events,state.workbook.core.events)
            assertEquals(src.workbook.extras,state.workbook.extras)
            assertEquals(binding.selectedFileId,state.state.selectedFileId)
            assertEquals(binding.selectionNonce,state.state.selectionNonce)
            assertEquals(TripSyncCanonicalResult.STALE,repo.commitReviewedNewTripImport(binding,src,review.approvalKey))
            assertEquals(1,dao.trips().size)
        }
        open().withFixture { db ->
            assertEquals(marker,db.travelDao().localTripIncarnation(id))
            assertEquals(workbook(listOf(added)).core.events,
                (TripRepository(db.travelDao()).canonicalSync(id) as TripSyncCanonicalRead.Current).workbook.core.events)
        }
    }

    @Test fun competingTripAndChangedSourceCannotConsumeAnOldApproval() {
        open().withFixture { db ->
            val dao=db.travelDao();val repo=TripRepository(dao);val src=remote()
            val review=checkNotNull(repo.prepareNewTripImport(binding,src))
            val changed=src.copy(versionToken="changed")
            assertEquals(TripSyncCanonicalResult.INVALID,repo.commitReviewedNewTripImport(binding,changed,review.approvalKey))
            assertNull(dao.trip(id))
            val concurrent=review.anchor.trip.copy(title="Existing trip")
            dao.create(concurrent,emptyList(),emptyList())
            assertEquals(TripSyncCanonicalResult.STALE,repo.commitReviewedNewTripImport(binding,src,review.approvalKey))
            assertEquals(concurrent,dao.trip(id));assertNull(dao.syncJournal(id))
        }
    }

    @Test fun mismatchedIdentityAndAlreadyBoundDocumentNeverCreateAnotherTrip() {
        open().withFixture { db ->
            val dao=db.travelDao();val repo=TripRepository(dao);val src=remote()
            assertNull(repo.prepareNewTripImport(binding.copy(tripUid="other-trip"),src))
            val review=checkNotNull(repo.prepareNewTripImport(binding,src))
            assertEquals(TripSyncCanonicalResult.COMMITTED,repo.commitReviewedNewTripImport(binding,src,review.approvalKey))
            val other="another-trip"
            val book=src.workbook.copy(core=DriveSyncSnapshot(trip.copy(tripUid=other),emptyList()),
                extras=src.workbook.extras.copy(tripUid=other,stays=emptyList(),budget=emptyList(),checklist=emptyList()))
            assertNull(repo.prepareNewTripImport(binding.copy(tripUid=other),src.copy(workbook=book)))
            assertNull(dao.trip(other))
        }
    }

    @Test fun emptyBooksHaveDistinctExplicitInitialApprovalAndPersistNeitherPhantomEventsNorWrites() {
        for(format in listOf(TripSyncIntegration.Format.XLSX,TripSyncIntegration.Format.CSV)){
            open().withFixture { db ->
                val dao=db.travelDao();val repo=TripRepository(dao)
                val b=binding.copy(tripUid=id+format.name,selectedFileId="fixture-"+format.name,format=format)
                val t=trip.copy(tripUid=b.tripUid)
                val empty=TripSyncIntegration.Workbook(DriveSyncSnapshot(t,emptyList()),
                    TripSyncExtras.Snapshot(t.tripUid,first,last,emptyList(),emptyList(),emptyList()))
                val r=TripSyncIntegration.Remote(b.selectedFileId,format,"source-v1",empty)
                val review=checkNotNull(repo.prepareNewTripImport(b,r))
                val newer=checkNotNull(repo.prepareNewTripImport(b,r.copy(versionToken="source-v2")))
                assertNotEquals(review.approvalKey,newer.approvalKey);assertNull(dao.trip(t.tripUid))
                assertEquals(TripSyncCanonicalResult.COMMITTED,repo.commitReviewedNewTripImport(b,r,review.approvalKey))
                val state=repo.canonicalSync(b.tripUid) as TripSyncCanonicalRead.Current
                assertEquals(empty,state.workbook);assertFalse(state.state.needsRemoteWrite)
                assertTrue(dao.events(b.tripUid).isEmpty());assertTrue(dao.stays(b.tripUid).isEmpty())
            }
        }
    }

    @Test fun unrelatedKnownMetadataDoesNotBlockProjectionAndRealWriteCalendarRejectionRollsBackEverything() {
        open().withFixture { db ->
            val dao=db.travelDao();val repo=TripRepository(dao)
            val other=id+"-other"
            val otherRow=TripRow(other,"Other","City",first.toString(),last.toString(),1,"","EUR","","Balanced",false,0)
            dao.create(otherRow,emptyList(),emptyList())
            val metadata=MetaRow(eventCompletionKey(other,"other-event"),"synthetic-completion")
            dao.putMeta(metadata)
            val r=remote();val review=checkNotNull(repo.prepareNewTripImport(binding,r))
            assertTrue(review.projection.changesCalendar)
            assertEquals(listOf(added.eventUid),review.projection.events.map(Event::id))
            // Stage advances 0→1. Reject only the subsequent writeCalendar revision CAS.
            db.openHelper.writableDatabase.execSQL("CREATE TRIGGER reject_import_calendar BEFORE UPDATE OF revision ON trips "+
                "WHEN OLD.id='canonical-trip' AND OLD.revision=1 AND NEW.revision=2 BEGIN SELECT RAISE(IGNORE); END")
            assertTrue(runCatching { repo.commitReviewedNewTripImport(binding,r,review.approvalKey) }.isFailure)
            assertNull(dao.trip(id));assertNull(dao.syncJournal(id));assertTrue(dao.syncDraftRows(id).isEmpty())
            assertNull(dao.localTripIncarnation(id));assertNotNull(dao.localTripIncarnation(other))
            assertNull(dao.syncCanonicalState(id));assertTrue(dao.syncCanonicalRows(id).isEmpty())
            assertTrue(dao.events(id).isEmpty());assertEquals(otherRow,dao.trip(other))
            assertEquals(metadata.value,dao.meta(metadata.key))
        }
    }
}
