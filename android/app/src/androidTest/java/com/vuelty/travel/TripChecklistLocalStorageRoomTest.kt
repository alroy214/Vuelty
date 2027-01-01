package com.vuelty.travel

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.time.LocalDate
import java.util.UUID
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TripChecklistLocalStorageRoomTest {
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private val dbName="checklist-fixture-"+UUID.randomUUID()
    private val dir=File(context.cacheDir,dbName).apply{mkdirs()}
    private val id="checklist-fixture"
    private val day=LocalDate.of(2031,5,1)
    private val row=TripSyncExtras.Row(TripSyncExtras.Kind.CHECK,id,"row-a",mapOf(
        "title" to "Prepare","status" to "OPEN","scenario" to "ALL","due_date" to day.toString(),"notes" to "Keep exactly"),1,false)
    private val book=TripSyncIntegration.Workbook(DriveSyncSnapshot(
        DriveSyncTrip(id,"Fixture",day,day.plusDays(2),"City",1,null,"EUR","ALL"),emptyList()),
        TripSyncExtras.Snapshot(id,day,day.plusDays(2),emptyList(),emptyList(),listOf(row)))
    private val binding=GoogleTripReadContract.Binding("a".repeat(64),"fixture-file",GoogleTripReadContract.Mime.SHEET,
        "fixture-nonce",id,"1",null,"b".repeat(64))
    private val snapshot=GoogleTripReadContract.Snapshot(binding,book)
    private fun open()=Room.databaseBuilder(context,TravelDatabase::class.java,dbName)
        .addMigrations(TravelDatabase.MIGRATION_10_11).build()
    private inline fun fixture(action:(TravelDatabase)->Unit){
        val db=open();try{action(db)}finally{db.close()}
    }
    private fun seed(db:TravelDatabase):TripRepository {
        val repo=TripRepository(db.travelDao())
        val plan=checkNotNull(repo.prepareNewTripImport(binding.canonicalBinding(),snapshot.remote()))
        assertEquals(TripSyncCanonicalResult.COMMITTED,repo.commitReviewedNewTripImport(binding.canonicalBinding(),snapshot.remote(),plan.approvalKey))
        assertEquals(GoogleTripBindingStore.Save.SAVED,GoogleTripBindingStore(dir).recordAfterLocalCommit(null,snapshot,repo))
        return repo
    }
    private fun ready(service:TripChecklistLocal)=
        (service.read(id) as TripChecklistLocalStorage.State.Ready).snapshot
    private fun plan(service:TripChecklistLocal,done:Boolean)=ready(service).let{
        TripChecklistCausalOverlay.review(it.context,it.operations,row.uid,done) as TripChecklistCausalOverlay.Review.Ready
    }
    @After fun cleanup(){context.deleteDatabase(dbName);dir.deleteRecursively()}
    @Test fun explicitCommitCancelRestartReversalRetainsBaselineAndBlocksRefresh(){
        lateinit var baseline:TripSyncCanonicalState
        lateinit var first:TripChecklistCausalOverlay.Review.Ready
        fixture{db->
            val dao=db.travelDao();val repo=seed(db);val service=TripChecklistLocal(repo,GoogleTripBindingStore(dir))
            baseline=checkNotNull(dao.syncCanonicalState(id))
            first=plan(service,true)
            assertEquals(TripChecklistLocalStorage.Commit.CANCELED,service.commit(id,first){false})
            assertEquals(0,dao.checklistOperationCount(id))
            assertEquals(TripChecklistLocalStorage.Commit.SAVED,service.commit(id,first){true})
            assertEquals(TripChecklistLocalStorage.Commit.STALE,service.commit(id,first){true})
            assertEquals(baseline,dao.syncCanonicalState(id))
            assertEquals(TripLinkedRefreshPreview.WaitingRemote,repo.prepareLinkedTripRefresh(binding.canonicalBinding(),binding.observedVersion(),snapshot.remote()))
            assertFalse(repo.delete(id))
        }
        fixture{db->
            val dao=db.travelDao();val service=TripChecklistLocal(TripRepository(dao),GoogleTripBindingStore(dir))
            val pending=ready(service);assertEquals(setOf(row.uid),pending.view.pendingIds)
            assertEquals(row.fields+("status" to "DONE"),pending.view.rows.single().fields)
            assertEquals(TripChecklistLocalStorage.Commit.SAVED,service.commit(id,plan(service,false)){true})
            val reversed=ready(service)
            assertTrue(reversed.view.pendingIds.isEmpty());assertEquals(2,reversed.operations.size)
            assertEquals(baseline,dao.syncCanonicalState(id));assertEquals(2,dao.checklistOperationCount(id))
            assertEquals(TripChecklistLocalStorage.State.Held,dao.readChecklistState(id,binding.copy(accountKey="c".repeat(64))))
            assertEquals(TripChecklistLocalStorage.State.Held,dao.readChecklistState(id,null))
        }
    }
    @Test fun ignoredInsertRollsBackAndCorruptHistoryHoldsWithoutOverwrite(){
        fixture{db->
            val dao=db.travelDao();val repo=seed(db);val service=TripChecklistLocal(repo,GoogleTripBindingStore(dir))
            val start=ready(service);val draft=plan(service,true)
            val sql=db.openHelper.writableDatabase
            sql.execSQL("CREATE TRIGGER ignore_check BEFORE INSERT ON trip_checklist_operation BEGIN SELECT RAISE(IGNORE); END")
            assertTrue(runCatching{service.commit(id,draft){true}}.isFailure)
            assertEquals(start,ready(service));assertEquals(0,dao.checklistOperationCount(id))
            sql.execSQL("DROP TRIGGER ignore_check")
            assertEquals(TripChecklistLocalStorage.Commit.SAVED,service.commit(id,draft){true})
            sql.execSQL("UPDATE trip_checklist_operation SET payload=hex(zeroblob(50001)) WHERE tripId=?",arrayOf(id))
            assertEquals(TripChecklistLocalStorage.State.Held,service.read(id))
            sql.execSQL("UPDATE trip_checklist_operation SET payload='bad' WHERE tripId=?",arrayOf(id))
            assertEquals(TripChecklistLocalStorage.State.Held,service.read(id))
            assertEquals(TripChecklistLocalStorage.Commit.STALE,service.commit(id,draft){true})
            assertEquals(1,dao.checklistOperationCount(id))
        }
    }
    @Test fun corruptBindingHoldsAndIndependentRememberedRouteForgetPreservesHistory(){
        fixture{db->
            val dao=db.travelDao();val repo=seed(db);val store=GoogleTripBindingStore(dir)
            val service=TripChecklistLocal(repo,store)
            val route=checkNotNull(service.rememberedRoute(id))
            val key=javax.crypto.spec.SecretKeySpec(ByteArray(32){7},"AES")
            val routes=GoogleRememberedAccount.fixture(dir){key}
            assertTrue(routes.remember(route,routes.beginExplicitEnrollment(route),"fixture@example.invalid"){true})
            val first=plan(service,true)
            assertEquals(TripChecklistLocalStorage.Commit.SAVED,service.commit(id,first){true})
            assertTrue(routes.forget(route));assertNull(routes.load(route))
            assertEquals(1,ready(service).operations.size)
            File(dir,"google-trip-bindings-v1.json").writeText("{broken")
            assertEquals(TripChecklistLocalStorage.State.Held,service.read(id))
            assertEquals(TripChecklistLocalStorage.Commit.STALE,service.commit(id,first){true})
            assertNull(service.rememberedRoute(id));assertEquals(1,dao.checklistOperationCount(id))
        }
    }
    @Test fun waitingRemoteAndWrongSelectionDoNotAdmitChecklistEdit(){
        fixture{db->
            val dao=db.travelDao();val repo=seed(db);val service=TripChecklistLocal(repo,GoogleTripBindingStore(dir))
            val draft=plan(service,true)
            assertEquals(TripChecklistLocalStorage.State.Unavailable,dao.readChecklistState(id,binding.copy(selectionNonce="foreign")))
            db.openHelper.writableDatabase.execSQL("UPDATE trip_sync_canonical SET needsRemoteWrite=1,state=? WHERE tripId=?",
                arrayOf(TripSyncCanonical.WAITING_REMOTE,id))
            assertEquals(TripChecklistLocalStorage.State.Unavailable,service.read(id))
            assertEquals(TripChecklistLocalStorage.Commit.STALE,service.commit(id,draft){true})
            assertEquals(0,dao.checklistOperationCount(id))
        }
    }
}
