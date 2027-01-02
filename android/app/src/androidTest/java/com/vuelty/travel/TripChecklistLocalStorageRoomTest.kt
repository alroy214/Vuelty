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
        .addMigrations(TravelDatabase.MIGRATION_10_11,TravelDatabase.MIGRATION_11_12).build()
    private inline fun fixture(action:(TravelDatabase)->Unit){
        val db=open();try{action(db)}finally{db.close()}
    }
    private fun seed(db:TravelDatabase,selected:GoogleTripReadContract.Snapshot=snapshot):TripRepository {
        val repo=TripRepository(db.travelDao())
        val plan=checkNotNull(repo.prepareNewTripImport(binding.canonicalBinding(),selected.remote()))
        assertEquals(TripSyncCanonicalResult.COMMITTED,repo.commitReviewedNewTripImport(binding.canonicalBinding(),selected.remote(),plan.approvalKey))
        assertEquals(GoogleTripBindingStore.Save.SAVED,GoogleTripBindingStore(dir).recordAfterLocalCommit(null,selected,repo))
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

    @Test fun freshCopiesUseValidatedLocalChecklistAndInvalidatePriorApproval(){
        fixture{db->
            val dao=db.travelDao();val repo=seed(db);val store=GoogleTripBindingStore(dir)
            val service=TripChecklistLocal(repo,store)
            val baseline=dao.syncCanonicalState(id)
            val baselineWorkbook=(repo.canonicalSync(id) as TripSyncCanonicalRead.Current).workbook
            val baseRow=baselineWorkbook.extras.checklist.single()
            val written=mutableMapOf<TripDocumentFormat,ByteArray>()
            val documents=object:TripSafDocumentAccess{
                override fun read(picked:TripPickedSource):TripSafDocuments.Source=error("No source")
                override fun unchanged(source:TripSafDocuments.Source)=error("No source")
                override fun exportNew(source:TripSafDocuments.Source,destination:TripCreatedDestination,
                    payload:ByteArray):TripSafBytes.Result=error("No template")
                override fun exportFresh(destination:TripCreatedDestination,payload:ByteArray,
                    stillCurrent:()->Boolean):TripSafBytes.Result {
                    if(!destination.consume()||!stillCurrent())return TripSafBytes.Result.STALE
                    check(destination.format !in written)
                    written[destination.format]=payload.clone()
                    return if(stillCurrent())TripSafBytes.Result.EXPORTED else TripSafBytes.Result.UNCERTAIN
                }
            }
            val exporter=TripFreshWorkbookExport(repo,documents,store)
            fun dest(format:TripDocumentFormat)=TripCreatedDestination(
                android.net.Uri.parse("content://synthetic.invalid/document/"+format.name),format)
            val before=checkNotNull(exporter.prepare(id,TripDocumentFormat.CSV))
            assertFalse(before.includesLocalEdits)
            assertEquals(TripChecklistLocalStorage.Commit.SAVED,service.commit(id,plan(service,true)){true})
            assertEquals(TripSafBytes.Result.STALE,exporter.writeReviewed(before,before.approvalKey,dest(TripDocumentFormat.CSV)))
            assertTrue(written.isEmpty())
            val csv=checkNotNull(exporter.prepare(id,TripDocumentFormat.CSV))
            val xlsx=checkNotNull(exporter.prepare(id,TripDocumentFormat.XLSX))
            assertTrue(csv.includesLocalEdits&&xlsx.includesLocalEdits)
            assertEquals(baseRow.copy(fields=baseRow.fields+("status" to "DONE"),revision=baseRow.revision+1),
                csv.source.workbook.extras.checklist.single())
            assertEquals(baselineWorkbook,csv.source.current.workbook)
            assertEquals(TripSafBytes.Result.EXPORTED,exporter.writeReviewed(csv,csv.approvalKey,dest(TripDocumentFormat.CSV)))
            assertEquals(TripSafBytes.Result.EXPORTED,exporter.writeReviewed(xlsx,xlsx.approvalKey,dest(TripDocumentFormat.XLSX)))
            assertArrayEquals(written.getValue(TripDocumentFormat.CSV),TripSyncCsv.encode(
                TripWorkbookXlsx.decodeUnbound(written.getValue(TripDocumentFormat.XLSX))))
            assertEquals("DONE",TripSyncCsv.decode(written.getValue(TripDocumentFormat.CSV)).extras.checklist.single().fields["status"])
            val preReversal=checkNotNull(exporter.prepare(id,TripDocumentFormat.CSV))
            assertEquals(TripChecklistLocalStorage.Commit.SAVED,service.commit(id,plan(service,false)){true})
            assertEquals(TripSafBytes.Result.STALE,exporter.writeReviewed(preReversal,preReversal.approvalKey,dest(TripDocumentFormat.CSV)))
            val reversed=checkNotNull(exporter.prepare(id,TripDocumentFormat.CSV))
            assertEquals("OPEN",reversed.source.workbook.extras.checklist.single().fields["status"])
            assertTrue(reversed.includesLocalEdits)
            assertEquals(baseline,dao.syncCanonicalState(id))
            assertEquals(2,dao.checklistOperationCount(id))
            File(dir,"google-trip-bindings-v1.json").writeText("{broken")
            assertNull(exporter.prepare(id,TripDocumentFormat.CSV))
            assertNull(exporter.prepare(id,TripDocumentFormat.XLSX))
        }
    }
    @Test fun legacyChecklistPlusBudgetUseOneDurableRevisionAndFreshCopies(){
        val budget=TripSyncExtras.Row(TripSyncExtras.Kind.BUDGET,id,row.uid,mapOf(
            "category" to "FOOD","title" to "Meal","quantity" to "2","unit_price" to "5",
            "currency" to "EUR","exchange_rate_ils" to "","actual_amount" to "","status" to "ESTIMATE"),1,false)
        val mixedBook=book.copy(extras=book.extras.copy(budget=listOf(budget)))
        val selected=GoogleTripReadContract.Snapshot(binding,mixedBook)
        val bk=TripWorkbookCausalReplay.RowKey(TripSyncExtras.Kind.BUDGET,budget.uid)
        val ck=TripWorkbookCausalReplay.RowKey(TripSyncExtras.Kind.CHECK,row.uid)
        var baseline:TripSyncCanonicalState?=null
        lateinit var storedLegacy:TripChecklistOperationRow
        fun readyMixed(service:TripMixedWorkbookLocal)=
            (service.read(id) as TripMixedWorkbookLocalStorage.State.Ready).snapshot
        fun reviewed(service:TripMixedWorkbookLocal,key:TripWorkbookCausalReplay.RowKey,change:TripWorkbookCausalReplay.Change)=
            TripMixedWorkbookLocalStorage.review(readyMixed(service),key,change) as TripWorkbookCausalReplay.Review.Ready
        fixture{db->
            val dao=db.travelDao();val repo=seed(db,selected);val store=GoogleTripBindingStore(dir)
            val legacy=TripChecklistLocal(repo,store);val mixed=TripMixedWorkbookLocal(repo,store)
            baseline=dao.syncCanonicalState(id)
            val stale=reviewed(mixed,bk,TripWorkbookCausalReplay.Change.BudgetActual("12.34"))
            assertEquals(TripChecklistLocalStorage.Commit.SAVED,legacy.commit(id,plan(legacy,true)){true})
            storedLegacy=dao.checklistOperations(id).single()
            assertEquals(TripChecklistLocalStorage.Commit.STALE,mixed.commit(id,stale){true})
            val expense=reviewed(mixed,bk,TripWorkbookCausalReplay.Change.BudgetActual("12.34"))
            assertEquals(TripChecklistLocalStorage.Commit.CANCELED,mixed.commit(id,expense){false})
            assertEquals(1,dao.checklistOperationCount(id))
            assertEquals(TripChecklistLocalStorage.Commit.SAVED,mixed.commit(id,expense){true})
            assertEquals(TripChecklistLocalStorage.Commit.STALE,mixed.commit(id,expense){true})
            assertEquals(storedLegacy,dao.checklistOperations(id).first())
            assertEquals(baseline,dao.syncCanonicalState(id))
        }
        fixture{db->
            val dao=db.travelDao();val repo=TripRepository(dao);val store=GoogleTripBindingStore(dir)
            val mixed=TripMixedWorkbookLocal(repo,store);val state=readyMixed(mixed)
            assertEquals(storedLegacy,dao.checklistOperations(id).first())
            assertEquals(2,state.operations.size);assertEquals(setOf(bk,ck),state.view.pending)
            assertEquals("DONE",state.view.workbook.extras.checklist.single().fields["status"])
            assertEquals("12.34",state.view.workbook.extras.budget.single().fields["actual_amount"])
            val documents=object:TripSafDocumentAccess{
                override fun read(picked:TripPickedSource):TripSafDocuments.Source=error("No source")
                override fun unchanged(source:TripSafDocuments.Source)=error("No source")
                override fun exportNew(source:TripSafDocuments.Source,destination:TripCreatedDestination,
                    payload:ByteArray):TripSafBytes.Result=error("No template")
                override fun exportFresh(destination:TripCreatedDestination,payload:ByteArray,stillCurrent:()->Boolean):TripSafBytes.Result=error("Not writing a document")
            }
            val exporter=TripFreshWorkbookExport(repo,documents,store)
            val csv=checkNotNull(exporter.prepare(id,TripDocumentFormat.CSV))
            val excel=checkNotNull(exporter.prepare(id,TripDocumentFormat.XLSX))
            assertTrue(csv.includesLocalEdits&&excel.includesLocalEdits)
            assertEquals(state.view.workbook,TripSyncCsv.decode(csv.bytes()))
            assertEquals(state.view.workbook,TripWorkbookXlsx.decodeUnbound(excel.bytes()))
            assertEquals(baseline,dao.syncCanonicalState(id))
            val reverse=reviewed(mixed,ck,TripWorkbookCausalReplay.Change.Checklist(false))
            assertEquals(TripChecklistLocalStorage.Commit.SAVED,mixed.commit(id,reverse){true})
            assertEquals(setOf(bk),readyMixed(mixed).view.pending)
            assertEquals(3,dao.checklistOperationCount(id))
            db.openHelper.writableDatabase.execSQL("UPDATE trip_checklist_operation SET payload='bad' WHERE tripId=? AND revision=?",
                arrayOf(id,dao.checklistOperations(id).last().revision))
            assertEquals(TripMixedWorkbookLocalStorage.State.Held,mixed.read(id))
            assertNull(exporter.prepare(id,TripDocumentFormat.CSV));assertEquals(baseline,dao.syncCanonicalState(id))
        }
    }

}
