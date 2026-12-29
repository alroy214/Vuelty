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
class GoogleTripLinkedRefreshRoomTest {
    private fun snapshot():GoogleTripReadContract.Snapshot{
        val start=LocalDate.of(2032,6,1)
        val trip=DriveSyncTrip("fixture-trip","Original",start,start.plusDays(1),"City",1,null,"EUR","ALL")
        val book=TripSyncIntegration.Workbook(DriveSyncSnapshot(trip,emptyList()),
            TripSyncExtras.Snapshot(trip.tripUid,trip.startDate,trip.endDate,emptyList(),emptyList(),emptyList()))
        return GoogleTripReadContract.Snapshot(GoogleTripReadContract.Binding("a".repeat(64),"fixture-file",
            GoogleTripReadContract.Mime.CSV,"fixture-nonce",trip.tripUid,"1","fixture-rev","b".repeat(64)),book)
    }
    private fun seedLinkedTrip(repo:TripRepository,store:GoogleTripBindingStore,snap:GoogleTripReadContract.Snapshot){
        val create=GoogleTripDriveImport(repo){store}
        val initial=checkNotNull(create.prepareSnapshot(snap))
        assertEquals(GoogleTripDriveImport.Result.LINKED_LOCAL,create.commit(initial,initial.local.approvalKey))
    }
    private fun changed(original:GoogleTripReadContract.Snapshot):GoogleTripReadContract.Snapshot=
        original.copy(binding=original.binding.copy(version="2",headRevision="fixture-rev-2",contentSha256="c".repeat(64)),
            workbook=original.workbook.copy(core=original.workbook.core.copy(trip=original.workbook.core.trip.copy(title="Remote title"))))
    @Test fun remoteOnlyRefreshReviewsAndUpdatesSameTripWithoutImplicitBaselineAdvance(){
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val db=Room.inMemoryDatabaseBuilder(ctx,TravelDatabase::class.java).build()
        val dir=File(ctx.noBackupFilesDir,"google-refresh-"+UUID.randomUUID()).also{check(it.mkdir())}
        try{
            val repo=TripRepository(db.travelDao());val store=GoogleTripBindingStore(dir)
            val initial=snapshot();val prior=initial.binding
            seedLinkedTrip(repo,store,initial)
            val before=repo.canonicalSync(prior.tripUid)
            val refresh=GoogleTripLinkedRefresh(repo,store)
            assertEquals(GoogleTripLinkedRefresh.Read.Unchanged,refresh.planSnapshot(prior,initial))
            val newerSame=initial.copy(binding=prior.copy(version="2",headRevision="new-head"))
            assertEquals(GoogleTripLinkedRefresh.Read.Unchanged,refresh.planSnapshot(prior,newerSame))
            assertEquals(before,repo.canonicalSync(prior.tripUid));assertEquals(prior,store.lookup(prior.tripUid))
            val next=changed(initial)
            assertEquals(GoogleTripLinkedRefresh.Read.Blocked,refresh.planSnapshot(prior,next.copy(binding=next.binding.copy(accountKey="d".repeat(64)))))
            val plan=refresh.planSnapshot(prior,next) as GoogleTripLinkedRefresh.Read.Review
            assertEquals(before,repo.canonicalSync(prior.tripUid))
            assertEquals(GoogleTripLinkedRefresh.Commit.REFUSED,refresh.apply(plan,"wrong-approval"))
            assertEquals(before,repo.canonicalSync(prior.tripUid))
            assertEquals(GoogleTripLinkedRefresh.Commit.UPDATED_LOCAL,refresh.apply(plan,plan.local.review.approvalKey))
            val current=repo.canonicalSync(prior.tripUid) as TripSyncCanonicalRead.Current
            assertEquals("Remote title",current.workbook.core.trip.title)
            // Actual ordinary trip title is not silently overwritten; canonical detail pending.
            assertEquals(TripSyncProjection.PENDING_TRIP_DETAILS,current.projection["TRIP" to prior.tripUid])
            assertEquals(1,repo.storedTripsWithoutCleanup().count{it.id==prior.tripUid})
            assertEquals(next.binding,store.lookup(prior.tripUid))
            assertEquals(GoogleTripLinkedRefresh.Commit.REFUSED,refresh.apply(plan,plan.local.review.approvalKey))
        }finally{db.close();dir.deleteRecursively()}
    }

    @Test fun failedSecondRevisionRollsBackReservedDraftAndKeepsPriorLink(){
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val db=Room.inMemoryDatabaseBuilder(ctx,TravelDatabase::class.java).build()
        val dir=File(ctx.noBackupFilesDir,"google-refresh-rollback-"+UUID.randomUUID()).also{check(it.mkdir())}
        try{
            val repo=TripRepository(db.travelDao());val store=GoogleTripBindingStore(dir)
            val initial=snapshot();val prior=initial.binding
            seedLinkedTrip(repo,store,initial)
            val refresh=GoogleTripLinkedRefresh(repo,store)
            val plan=refresh.planSnapshot(prior,changed(initial)) as GoogleTripLinkedRefresh.Read.Review
            val before=repo.canonicalSync(prior.tripUid)
            val anchor=checkNotNull(repo.syncAnchor(prior.tripUid))
            // First revision reservation succeeds; ignore only the second local commit advance.
            // The nested commit check throws and the outer refresh transaction rolls back.
            db.openHelper.writableDatabase.execSQL("CREATE TRIGGER fixture_google_commit_fail BEFORE UPDATE ON trips "+
                "WHEN OLD.revision="+(anchor.trip.revision+1)+" AND NEW.revision="+(anchor.trip.revision+2)+
                " BEGIN SELECT RAISE(IGNORE); END")
            assertTrue(runCatching { refresh.apply(plan,plan.local.review.approvalKey) }.isFailure)
            assertEquals(before,repo.canonicalSync(prior.tripUid))
            assertEquals(anchor,repo.syncAnchor(prior.tripUid))
            assertEquals(prior,store.lookup(prior.tripUid))
            assertEquals(1,repo.storedTripsWithoutCleanup().count{it.id==prior.tripUid})
            db.openHelper.writableDatabase.execSQL("DROP TRIGGER fixture_google_commit_fail")
            assertEquals(GoogleTripLinkedRefresh.Commit.UPDATED_LOCAL,refresh.apply(plan,plan.local.review.approvalKey))
        }finally{db.close();dir.deleteRecursively()}
    }

    @Test fun staleLocalRevisionAfterReviewBlocksWithoutImportingOrUpdating(){
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val db=Room.inMemoryDatabaseBuilder(ctx,TravelDatabase::class.java).build()
        val dir=File(ctx.noBackupFilesDir,"google-refresh-stale-"+UUID.randomUUID()).also{check(it.mkdir())}
        try{
            val repo=TripRepository(db.travelDao());val store=GoogleTripBindingStore(dir)
            val initial=snapshot();val prior=initial.binding
            seedLinkedTrip(repo,store,initial)
            val refresh=GoogleTripLinkedRefresh(repo,store)
            val plan=refresh.planSnapshot(prior,changed(initial)) as GoogleTripLinkedRefresh.Read.Review
            val before=checkNotNull(repo.syncAnchor(prior.tripUid)).trip.revision
            assertEquals(1,db.travelDao().advance(prior.tripUid,before,before+1))
            assertEquals(GoogleTripLinkedRefresh.Commit.REFUSED,refresh.apply(plan,plan.local.review.approvalKey))
            assertEquals(before+1,checkNotNull(repo.syncAnchor(prior.tripUid)).trip.revision)
            assertEquals(prior,store.lookup(prior.tripUid))
            assertEquals(1,repo.storedTripsWithoutCleanup().count{it.id==prior.tripUid})
        }finally{db.close();dir.deleteRecursively()}
    }
}
