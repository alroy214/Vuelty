package com.vuelty.travel

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TripNativeLodgingTransferRoomTest {
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private val first=LocalDate.of(2031,6,1)
    private val id="native-lodging-trip"
    private val trip=TripRow(id,"Fixture","City",first.toString(),first.plusDays(6).toString(),1,"","EUR","","Balanced",false,7)
    private val core=DriveSyncTrip(id,trip.title,first,first.plusDays(6),trip.destinations,1,null,"EUR","ALL")
    private val existing=Stay("existing","Hôtel אב",first,first.plusDays(1),"Addr", "=Ref")
    private val added=Stay("added","Hostel",first.plusDays(1),first.plusDays(2),"A\r\nB","ref")
    private val second=Stay("second","Stay 2",first.plusDays(2),first.plusDays(3),"", "")
    private val fixedEvent=EventRow(id,"event-1","Keep",first.toString(),"09:00","10:00","SIGHTSEEING","","",true)
    private fun row(s:Stay)=StayRow(id,s.id,s.name,s.checkIn.toString(),s.checkOut.toString(),s.address,s.reference)
    private fun book(stays:List<TripSyncExtras.Row>,t:DriveSyncTrip=core)=TripSyncIntegration.Workbook(
        DriveSyncSnapshot(t,emptyList()),TripSyncExtras.Snapshot(t.tripUid,t.startDate,t.endDate,
            stays,emptyList(),emptyList()))
    private fun source(w:TripSyncIntegration.Workbook)=TripNativeLodgingTransfer.Source(
        TripSyncIntegration.Binding(w.core.trip.tripUid,"saf-fixture",TripSyncIntegration.Format.CSV,"nonce"),
        "version",TripSafBytes.hash(TripSyncCsv.encode(w)))
    private fun native(s:Stay)=TripSyncExtras.fromNativeStay(id,s,1)
    private fun withDb(block:(TravelDatabase)->Unit){
        val name="native-stays-"+UUID.randomUUID()
        val db=Room.databaseBuilder(context,TravelDatabase::class.java,name).build()
        try{block(db)}finally{db.close();context.deleteDatabase(name)}
    }
    private fun create(db:TravelDatabase):TravelDao=db.travelDao().also{
        it.create(trip,listOf(fixedEvent),listOf(row(existing)))
    }

    @Test fun actualRoomStaysExportWithoutInventingMetadataAndNoGoogleOriginRequired(){
        withDb{db->
            val dao=create(db);val repo=TripRepository(dao)
            val before=checkNotNull(repo.syncAnchor(id))
            val budget=TripSyncExtras.Row(TripSyncExtras.Kind.BUDGET,id,"budget",mapOf(
                "category" to "FOOD","title" to "Meal","quantity" to "2","unit_price" to "4","currency" to "EUR",
                "exchange_rate_ils" to "","actual_amount" to "","status" to "ESTIMATE"),1,false)
            val template=book(emptyList()).let{it.copy(extras=it.extras.copy(budget=listOf(budget)))}
            val review=repo.prepareNativeLodgingExport(id,source(template),template) as TripNativeLodgingTransfer.ExportReview
            assertEquals(dao.localTripIncarnation(id),review.origin)
            assertNotNull(review.origin)
            assertEquals(template.core,review.workbook.core)
            assertEquals(template.extras.budget,review.workbook.extras.budget)
            val nativeRow=review.workbook.extras.stays.single()
            assertEquals(existing,TripSyncExtras.nativeStay(nativeRow))
            assertEquals(7L,nativeRow.revision)
            assertTrue(listOf("city","area","scenario","status").all{nativeRow.fields[it]==""})
            val roundtrip=TripSyncCsv.decode(TripSyncCsv.encode(review.workbook))
            assertEquals(review.workbook,roundtrip)
            // A document-only V2 row cannot be described as the actual native export.
            // Source bytes remain unchanged and no copy plan is produced.
            val documentOnly=book(listOf(native(added)))
            val originalBytes=TripSyncCsv.encode(documentOnly)
            val refusal=repo.prepareNativeLodgingExport(id,source(documentOnly),documentOnly)
                as TripNativeLodgingTransfer.ExportDecision.Blocked
            assertEquals(TripNativeLodgingTransfer.Block.DOCUMENT_ONLY_LODGING,refusal.reason)
            assertArrayEquals(originalBytes,TripSyncCsv.encode(documentOnly))
            assertEquals(before,repo.syncAnchor(id))
            assertNull(dao.googleForegroundOrigin(id))
            val incoming=book(listOf(native(added)))
            val reviewImport=repo.prepareNativeLodgingImport(id,source(incoming),incoming) as TripNativeLodgingTransfer.ImportReview.Ready
            assertTrue(reviewImport.canCommit)
            assertEquals(dao.localTripIncarnation(id),reviewImport.origin)
            assertEquals(TripNativeLodgingTransfer.Result.STALE,repo.commitReviewedNativeLodgingImport(id,source(incoming),incoming,"forged"))
            assertEquals(before,repo.syncAnchor(id))
            assertNull(dao.googleForegroundOrigin(id))
            // A corrupted/missing neutral row must fail closed rather than mint one on review.
            db.openHelper.writableDatabase.execSQL("DELETE FROM trip_local_incarnation WHERE tripId=?",arrayOf(id))
            val blocked=repo.prepareNativeLodgingImport(id,source(incoming),incoming) as TripNativeLodgingTransfer.ImportReview.Blocked
            assertEquals(TripNativeLodgingTransfer.Block.INCARNATION_REQUIRED,blocked.reason)
            assertEquals(TripNativeLodgingTransfer.Result.BLOCKED,repo.commitReviewedNativeLodgingImport(id,source(incoming),incoming,reviewImport.approvalKey))
            assertEquals(before,repo.syncAnchor(id));assertNull(dao.localTripIncarnation(id))
        }
    }

    @Test fun explicitSameTripAdditionsCommitOnceAndRejectStaleOrConflictingLodging(){
        withDb{db->
            val dao=create(db);val repo=TripRepository(dao)
            val origin=checkNotNull(dao.localTripIncarnation(id))
            assertNull(dao.googleForegroundOrigin(id))
            val incoming=book(listOf(native(existing),native(added),native(second)))
            val src=source(incoming)
            val plan=repo.prepareNativeLodgingImport(id,src,incoming) as TripNativeLodgingTransfer.ImportReview.Ready
            assertTrue(plan.canCommit);assertEquals(origin,plan.origin)
            assertEquals(listOf(existing),plan.unchanged);assertEquals(listOf(added,second),plan.additions)
            assertEquals(TripNativeLodgingTransfer.Result.STALE,repo.commitReviewedNativeLodgingImport(id,src,incoming,"wrong"))
            assertEquals(7L,dao.trip(id)!!.revision)
            val overlap=book(listOf(native(added.copy(id="overlap",checkIn=existing.checkIn,checkOut=existing.checkOut))))
            val replacement=book(listOf(native(existing.copy(name="Different"))))
            val known=book(listOf(TripSyncExtras.fromNativeStay(id,added,1,status="CONFIRMED")))
            val legacy=book(listOf(TripSyncExtras.Row(TripSyncExtras.Kind.STAY,id,"legacy",mapOf(
                "check_in" to added.checkIn.toString(),"check_out" to added.checkOut.toString(),
                "city" to "City","area" to "","scenario" to "ALL","status" to "PLAN"),1,false)))
            for(w in listOf(overlap,replacement,known,legacy)){
                assertTrue(repo.prepareNativeLodgingImport(id,source(w),w) is TripNativeLodgingTransfer.ImportReview.Blocked)
            }
            assertTrue(repo.prepareNativeLodgingImport("foreign",src,incoming) is TripNativeLodgingTransfer.ImportReview.Blocked)
            assertEquals(TripNativeLodgingTransfer.Result.COMMITTED,repo.commitReviewedNativeLodgingImport(id,src,incoming,plan.approvalKey))
            assertEquals(8L,dao.trip(id)!!.revision)
            assertEquals(listOf(row(existing),row(added),row(second)),dao.stays(id))
            assertEquals(listOf(fixedEvent),dao.events(id))
            assertNull(dao.syncJournal(id));assertNull(dao.syncCanonicalState(id))
            assertEquals(TripNativeLodgingTransfer.Result.STALE,repo.commitReviewedNativeLodgingImport(id,src,incoming,plan.approvalKey))
            val noOp=repo.prepareNativeLodgingImport(id,src,incoming) as TripNativeLodgingTransfer.ImportReview.Ready
            assertFalse(noOp.canCommit)
            assertEquals(TripNativeLodgingTransfer.Result.NO_CHANGE,repo.commitReviewedNativeLodgingImport(id,src,incoming,noOp.approvalKey))
            assertEquals(8L,dao.trip(id)!!.revision)
        }
    }

    @Test fun partialIgnoredWriteRollsBackWholeBatchAndRetiredTripOriginCannotReplay(){
        withDb{db->
            val dao=create(db);val repo=TripRepository(dao)
            val origin=checkNotNull(dao.localTripIncarnation(id))
            assertNull(dao.googleForegroundOrigin(id))
            val incoming=book(listOf(native(added),native(second)))
            val src=source(incoming)
            val plan=repo.prepareNativeLodgingImport(id,src,incoming) as TripNativeLodgingTransfer.ImportReview.Ready
            val before=checkNotNull(repo.syncAnchor(id))
            db.openHelper.writableDatabase.execSQL("CREATE TRIGGER ignore_lodging_fixture BEFORE INSERT ON stays WHEN NEW.id='second' BEGIN SELECT RAISE(IGNORE); END")
            assertTrue(runCatching{repo.commitReviewedNativeLodgingImport(id,src,incoming,plan.approvalKey)}.isFailure)
            assertEquals(before,repo.syncAnchor(id))
            assertEquals(origin,dao.localTripIncarnation(id))
            assertNull(dao.googleForegroundOrigin(id))
            db.openHelper.writableDatabase.execSQL("DROP TRIGGER ignore_lodging_fixture")
            // A genuine intervening native edit invalidates the exact old review.
            assertTrue(repo.saveStay(id,existing.copy(reference="Changed")))
            assertEquals(TripNativeLodgingTransfer.Result.STALE,repo.commitReviewedNativeLodgingImport(id,src,incoming,plan.approvalKey))
            assertEquals(8L,dao.trip(id)!!.revision)
            // Recreate the exact old trip/rows/revision, but a distinct lifetime marker.
            assertEquals(1,dao.deleteTrip(id))
            assertNull(dao.localTripIncarnation(id))
            dao.create(trip,listOf(fixedEvent),listOf(row(existing)))
            val newOrigin=checkNotNull(dao.localTripIncarnation(id))
            assertTrue(newOrigin.generation>origin.generation)
            assertNull(dao.googleForegroundOrigin(id))
            assertEquals(before,repo.syncAnchor(id))
            assertEquals(TripNativeLodgingTransfer.Result.STALE,repo.commitReviewedNativeLodgingImport(id,src,incoming,plan.approvalKey))
            assertEquals(listOf(row(existing)),dao.stays(id))
            val fresh=repo.prepareNativeLodgingImport(id,src,incoming) as TripNativeLodgingTransfer.ImportReview.Ready
            assertEquals(TripNativeLodgingTransfer.Result.COMMITTED,repo.commitReviewedNativeLodgingImport(id,src,incoming,fresh.approvalKey))
            assertEquals(8L,dao.trip(id)!!.revision)
        }
    }
}
