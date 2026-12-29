package com.vuelty.travel

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.time.LocalDate
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GoogleTripDriveImportRoomTest {
    private fun snapshot():GoogleTripReadContract.Snapshot{
        val start=LocalDate.of(2032,6,1);val trip=DriveSyncTrip("fixture-trip","Fixture",start,start.plusDays(1),
            "City",1,null,"EUR","ALL")
        val book=TripSyncIntegration.Workbook(DriveSyncSnapshot(trip,emptyList()),
            TripSyncExtras.Snapshot(trip.tripUid,trip.startDate,trip.endDate,emptyList(),emptyList(),emptyList()))
        return GoogleTripReadContract.Snapshot(GoogleTripReadContract.Binding("a".repeat(64),"fixture-file",
            GoogleTripReadContract.Mime.CSV,"fixture-nonce",trip.tripUid,"1","fixture-rev","b".repeat(64)),book)
    }
    @Test fun preparationAndWrongApprovalWriteNothingThenExactCreatePersistsBinding(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val db=Room.inMemoryDatabaseBuilder(context,TravelDatabase::class.java).build()
        val dir=File(context.noBackupFilesDir,"google-import-fixture-"+UUID.randomUUID()).also{check(it.mkdir())}
        try{
            val repo=TripRepository(db.travelDao());val store=GoogleTripBindingStore(dir)
            val importer=GoogleTripDriveImport(repo){store};val snap=snapshot()
            val plan=checkNotNull(importer.prepareSnapshot(snap))
            assertTrue(repo.storedTripsWithoutCleanup().none{it.id==snap.binding.tripUid})
            assertEquals(GoogleTripDriveImport.Result.REFUSED,importer.commit(plan,"wrong"))
            assertTrue(repo.storedTripsWithoutCleanup().none{it.id==snap.binding.tripUid})
            assertNull(store.lookup(snap.binding.tripUid))
            // Dismiss the read-only review: no mutation; a new review still works.
            val actual=checkNotNull(importer.prepareSnapshot(snap))
            assertEquals(GoogleTripDriveImport.Result.LINKED_LOCAL,importer.commit(actual,actual.local.approvalKey))
            assertEquals(1,repo.storedTripsWithoutCleanup().count{it.id==snap.binding.tripUid})
            assertEquals(GoogleTripBindingStore.LocalEvidence.Matched(snap.binding),store.localEvidence(snap.binding.tripUid,repo))
            assertNull(importer.prepareSnapshot(snap))
        }finally{db.close();dir.deleteRecursively()}
    }
    @Test fun failedAncillaryStoreDoesNotLoseOrDuplicateAlreadyCommittedTrip(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val db=Room.inMemoryDatabaseBuilder(context,TravelDatabase::class.java).build()
        try{
            val repo=TripRepository(db.travelDao());val snap=snapshot();var attempts=0
            val importer=GoogleTripDriveImport(repo){attempts++;throw java.io.IOException("Synthetic failure")}
            val plan=checkNotNull(importer.prepareSnapshot(snap))
            assertEquals(0,attempts)
            assertEquals(GoogleTripDriveImport.Result.SAVED_LOCAL_RECONNECT_REQUIRED,
                importer.commit(plan,plan.local.approvalKey))
            assertEquals(1,attempts)
            assertEquals(1,repo.storedTripsWithoutCleanup().count{it.id==snap.binding.tripUid})
            assertTrue(repo.canonicalSync(snap.binding.tripUid) is TripSyncCanonicalRead.Current)
            assertNull(importer.prepareSnapshot(snap))
        }finally{db.close()}
    }
}
