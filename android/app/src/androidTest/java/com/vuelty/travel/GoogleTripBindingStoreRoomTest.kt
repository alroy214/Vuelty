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
class GoogleTripBindingStoreRoomTest {
    @Test fun lostAncillaryLinkCannotBeRecoveredByDifferentAccountWithSameFileAndBytes(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val directory=File(context.cacheDir,"google-trip-link-fixture-"+UUID.randomUUID()).also{check(it.mkdir())}
        val db=Room.inMemoryDatabaseBuilder(context,TravelDatabase::class.java).build()
        try{
            val repo=TripRepository(db.travelDao())
            val first=LocalDate.of(2031,6,1);val last=first.plusDays(1)
            val trip=DriveSyncTrip("fixture-trip","Fixture",first,last,"City",1,null,"EUR","ALL")
            val workbook=TripSyncIntegration.Workbook(DriveSyncSnapshot(trip,emptyList()),
                TripSyncExtras.Snapshot(trip.tripUid,first,last,emptyList(),emptyList(),emptyList()))
            val binding=GoogleTripReadContract.Binding("a".repeat(64),"fixture-file",GoogleTripReadContract.Mime.CSV,
                "fixture-nonce",trip.tripUid,"7","fixture-revision","c".repeat(64))
            val snapshot=GoogleTripReadContract.Snapshot(binding,workbook)
            val other=GoogleTripReadContract.Snapshot(binding.copy(accountKey="b".repeat(64)),workbook)
            assertEquals(binding.canonicalBinding(),other.binding.canonicalBinding())
            assertNotEquals(binding.observedVersion(),other.binding.observedVersion())
            val review=checkNotNull(repo.prepareNewTripImport(binding.canonicalBinding(),snapshot.remote()))
            assertEquals(TripSyncCanonicalResult.COMMITTED,repo.commitReviewedNewTripImport(
                binding.canonicalBinding(),snapshot.remote(),review.approvalKey))
            // Simulate interruption after actual Room commit, before creation of the ancillary file.
            val recovered=GoogleTripBindingStore(directory)
            assertNull(recovered.lookup(trip.tripUid))
            assertEquals(GoogleTripBindingStore.Save.STALE,recovered.recordAfterLocalCommit(null,other,repo))
            assertNull(recovered.lookup(trip.tripUid))
            assertEquals(GoogleTripBindingStore.Save.SAVED,recovered.recordAfterLocalCommit(null,snapshot,repo))
            val reopened=GoogleTripBindingStore(directory)
            assertEquals(binding,reopened.lookup(trip.tripUid))
            assertEquals(GoogleTripBindingStore.Save.STALE,reopened.recordAfterLocalCommit(null,other,repo))
            assertEquals(binding,reopened.lookup(trip.tripUid))
            assertEquals(GoogleTripBindingStore.Save.ALREADY_SAVED,reopened.recordAfterLocalCommit(null,snapshot,repo))
        }finally{db.close();directory.deleteRecursively()}
    }
}
