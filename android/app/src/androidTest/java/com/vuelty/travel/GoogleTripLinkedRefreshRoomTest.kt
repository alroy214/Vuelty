package com.vuelty.travel

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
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
    @Test fun committedLocalWorkbookEditIsDerivedAfterReopenAndRemoteCannotOverwrite(){
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val dbName="workbook-outbox-"+UUID.randomUUID()
        var db=Room.databaseBuilder(ctx,TravelDatabase::class.java,dbName).build()
        val dir=File(ctx.noBackupFilesDir,"workbook-outbox-"+UUID.randomUUID()).also{check(it.mkdir())}
        try{
            var dao=db.travelDao()
            var repo=TripRepository(dao)
            val store=GoogleTripBindingStore(dir)
            val original=snapshot()
            val start=DriveSyncEndpoint(original.workbook.core.trip.startDate,LocalTime.of(9,0),
                ZoneId.of("Europe/Paris"),ZoneOffset.ofHours(2))
            val event=DriveSyncEvent(original.binding.tripUid,"event",start,start.copy(time=LocalTime.of(10,0)),
                "Original event",Category.SIGHTSEEING,DriveTripSyncSchema.lightColor(Category.SIGHTSEEING),
                "City","Place","Keep notes",DriveSyncStatus.PLAN,DriveSyncPrecision.PROPOSED,
                "ALL",true,1,"walk",false,false)
            val initial=original.copy(binding=original.binding.copy(mime=GoogleTripReadContract.Mime.SHEET),
                workbook=original.workbook.copy(core=original.workbook.core.copy(events=listOf(event))))
            seedLinkedTrip(repo,store,initial)
            val prior=initial.binding
            val origin=checkNotNull(dao.googleForegroundOriginAfterApproval(checkNotNull(dao.trip(prior.tripUid))))
            assertEquals(TripWorkbookLocalOutboxStatus.Unchanged,dao.readWorkbookLocalOutbox(prior,origin))
            val row=dao.events(prior.tripUid).single()
            val revision=checkNotNull(dao.trip(prior.tripUid)).revision
            dao.upsertEvents(listOf(row.copy(title="Edited locally")))
            assertEquals(1,dao.advance(prior.tripUid,revision,revision+1))
            val pending=dao.readWorkbookLocalOutbox(prior,origin) as TripWorkbookLocalOutboxStatus.Pending
            assertNotEquals(pending.baseHash,pending.localHash)
            // The canonical format currently requires the exact schema palette for an event's category.
            // Preserve the source-valid category color on title-only changes; arbitrary RGB is not supported.
            val projected=checkNotNull(dao.canonicalContinuation(prior.tripUid)).local.core.events.single()
            assertEquals(event.colorHex,projected.colorHex)
            assertEquals(event.category,projected.category)
            assertEquals("Edited locally",projected.title)
            assertEquals(pending,dao.readWorkbookLocalOutbox(prior,origin))
            assertEquals(TripWorkbookLocalOutboxStatus.Unavailable,dao.readWorkbookLocalOutbox(prior.copy(accountKey="d".repeat(64)),origin))
            assertEquals(TripWorkbookLocalOutboxStatus.Unavailable,dao.readWorkbookLocalOutbox(prior.copy(fileId="other-file"),origin))
            assertEquals(TripWorkbookLocalOutboxStatus.Unavailable,dao.readWorkbookLocalOutbox(prior.copy(version="2"),origin))
            assertEquals(TripWorkbookLocalOutboxStatus.Unavailable,dao.readWorkbookLocalOutbox(prior,origin.copy(generation=UUID.randomUUID().toString())))
            val refresh=GoogleTripLinkedRefresh(repo,store)
            assertEquals(GoogleTripLinkedRefresh.Read.Blocked,refresh.planSnapshot(prior,changed(initial)))
            assertEquals("Edited locally",dao.events(prior.tripUid).single().title)
            db.close()
            db=Room.databaseBuilder(ctx,TravelDatabase::class.java,dbName).build()
            dao=db.travelDao()
            assertEquals(pending,dao.readWorkbookLocalOutbox(prior,origin))
            assertEquals(prior,store.lookup(prior.tripUid))
            dao.upsertEvents(listOf(dao.events(prior.tripUid).single().copy(start="08:30")))
            assertEquals(TripWorkbookLocalOutboxStatus.HeldForReview,dao.readWorkbookLocalOutbox(prior,origin))
        }finally{db.close();ctx.deleteDatabase(dbName);dir.deleteRecursively()}
    }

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
