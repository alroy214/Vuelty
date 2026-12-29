package com.vuelty.travel

import android.content.Context
import android.content.ContextWrapper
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
class GoogleTripLocalEvidenceRoomTest {
    @Test fun privateLinkRequiresCurrentRoomAndExactReconnectAfterCrash(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val directory=File(context.noBackupFilesDir,"google-trip-evidence-"+UUID.randomUUID()).also{check(it.mkdir())}
        val fixture=object:ContextWrapper(context){
            override fun getApplicationContext():Context=this
            override fun getNoBackupFilesDir():File=directory
        }
        val db=Room.inMemoryDatabaseBuilder(context,TravelDatabase::class.java).build()
        val emptyDb=Room.inMemoryDatabaseBuilder(context,TravelDatabase::class.java).build()
        try{
            val repo=TripRepository(db.travelDao())
            val emptyRepo=TripRepository(emptyDb.travelDao())
            val start=LocalDate.of(2032,5,1);val end=start.plusDays(1)
            val trip=DriveSyncTrip("fixture-trip","Fixture",start,end,"City",1,null,"EUR","ALL")
            val book=TripSyncIntegration.Workbook(DriveSyncSnapshot(trip,emptyList()),
                TripSyncExtras.Snapshot(trip.tripUid,start,end,emptyList(),emptyList(),emptyList()))
            val binding=GoogleTripReadContract.Binding("a".repeat(64),"test-file",GoogleTripReadContract.Mime.CSV,
                "fixture-nonce",trip.tripUid,"7","fixture-revision","c".repeat(64))
            val snapshot=GoogleTripReadContract.Snapshot(binding,book)
            val wrong=GoogleTripReadContract.Snapshot(binding.copy(accountKey="b".repeat(64)),book)
            val store=GoogleTripBindingStore.forApp(fixture)
            val path=File(directory,"google-trip-bindings-v1.json")
            // An empty canonical DB can return Missing or LegacyUnresolved depending on anchor.
            val before=store.localEvidence(trip.tripUid,repo)
            assertTrue(before==GoogleTripBindingStore.LocalEvidence.NoLink||
                before==GoogleTripBindingStore.LocalEvidence.Blocked)
            val approved=checkNotNull(repo.prepareNewTripImport(binding.canonicalBinding(),snapshot.remote()))
            assertEquals(TripSyncCanonicalResult.COMMITTED,repo.commitReviewedNewTripImport(
                binding.canonicalBinding(),snapshot.remote(),approved.approvalKey))
            assertFalse(path.exists())
            assertEquals(GoogleTripBindingStore.LocalEvidence.ReconnectRequired(null),
                store.localEvidence(trip.tripUid,repo))
            assertEquals(GoogleTripBindingStore.Save.STALE,store.recordAfterLocalCommit(null,wrong,repo))
            assertFalse(path.exists())
            assertEquals(GoogleTripBindingStore.Save.SAVED,store.recordAfterLocalCommit(null,snapshot,repo))
            assertTrue(path.isFile)
            val reopened=GoogleTripBindingStore.forApp(fixture)
            assertEquals(GoogleTripBindingStore.LocalEvidence.Matched(binding),reopened.localEvidence(trip.tripUid,repo))
            assertEquals(GoogleTripBindingStore.LocalEvidence.Blocked,reopened.localEvidence(trip.tripUid,emptyRepo))
            assertEquals(GoogleTripBindingStore.Save.STALE,reopened.recordAfterLocalCommit(null,wrong,repo))
            assertEquals(GoogleTripBindingStore.LocalEvidence.Matched(binding),reopened.localEvidence(trip.tripUid,repo))
            // Corrupt the test fixture only. The connection observer refuses it, never rewrites it.
            path.writeText("{invalid")
            assertEquals(GoogleTripBindingStore.LocalEvidence.Blocked,reopened.localEvidence(trip.tripUid,repo))
            assertEquals("{invalid",path.readText())
        }finally{db.close();emptyDb.close();directory.deleteRecursively()}
    }
}
