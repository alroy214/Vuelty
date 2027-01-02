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
class GoogleTripMixedReconciliationRoomTest {
    private fun initial():GoogleTripReadContract.Snapshot {
        val start=LocalDate.of(2032,6,1)
        val trip=DriveSyncTrip("mixed-trip","Original",start,start.plusDays(1),"City",1,null,"EUR","ALL")
        val check=TripSyncExtras.Row(TripSyncExtras.Kind.CHECK,trip.tripUid,"pack",mapOf(
            "title" to "Pack","status" to "OPEN","scenario" to "ALL","due_date" to "",
            "notes" to "Keep"),1,false)
        val budget=TripSyncExtras.Row(TripSyncExtras.Kind.BUDGET,trip.tripUid,"meal",mapOf(
            "category" to "FOOD","title" to "Lunch","quantity" to "2","unit_price" to "12",
            "currency" to "EUR","exchange_rate_ils" to "","actual_amount" to "",
            "status" to "ESTIMATE"),1,false)
        val book=TripSyncIntegration.Workbook(DriveSyncSnapshot(trip,emptyList()),
            TripSyncExtras.Snapshot(trip.tripUid,trip.startDate,trip.endDate,emptyList(),listOf(budget),listOf(check)))
        return GoogleTripReadContract.Snapshot(GoogleTripReadContract.Binding("a".repeat(64),"fixture-file",
            GoogleTripReadContract.Mime.CSV,"fixture-nonce",trip.tripUid,"1","fixture-rev","b".repeat(64)),book)
    }
    private fun append(repo:TripRepository,store:GoogleTripBindingStore,uid:String,
        key:TripWorkbookCausalReplay.RowKey,change:TripWorkbookCausalReplay.Change) {
        val local=TripMixedWorkbookLocal(repo,store)
        val snapshot=(local.read(uid) as TripMixedWorkbookLocalStorage.State.Ready).snapshot
        val reviewed=TripMixedWorkbookLocalStorage.review(snapshot,key,change) as TripWorkbookCausalReplay.Review.Ready
        assertEquals(TripChecklistLocalStorage.Commit.SAVED,local.commit(uid,reviewed){true})
    }

    // No real provider, token, or network; this exercises the actual bracketed selected read
    // contract using canonical bytes and a fixture-owned port with exact counters.
    private class SelectedPort(
        prior:GoogleTripReadContract.Binding,book:TripSyncIntegration.Workbook,
        override val picked:GoogleTripReadContract.Picked=GoogleTripReadContract.Picked(
            prior.accountKey,prior.fileId,prior.mime,prior.selectionNonce),
        override val grantedScopes:Set<String> = setOf(GoogleTripReadContract.SCOPE),
        private val afterMetadata:()->Unit={}
    ):GoogleTripReadContract.SelectedFilePort {
        override val accountKey=prior.accountKey
        private val payload=TripSyncCsv.encode(book)
        private val before=GoogleTripReadContract.Metadata(prior.fileId,prior.mime,"2","fixture-rev-2",true,false,payload.size.toLong())
        var after=before
        var metadataReads=0;var bodyReads=0;var closes=0
        override fun metadata():GoogleTripReadContract.Metadata {
            val result=if(metadataReads++==0)before else after
            afterMetadata()
            return result
        }
        override fun openBlob()=java.io.ByteArrayInputStream(payload).also{bodyReads++}
        override fun readOwnedGrid():List<GoogleTripReadContract.Grid> = error("CSV fixture has no grid")
        override fun close(){closes++}
    }

    @Test fun reopenedExactMixedHistoryProducesOnlyReadOnlyReconciliationPlan(){
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val dbName="mixed-reconciliation-"+UUID.randomUUID()
        var db=Room.databaseBuilder(ctx,TravelDatabase::class.java,dbName).build()
        val dir=File(ctx.noBackupFilesDir,dbName).also{check(it.mkdir())}
        try {
            val source=initial();val prior=source.binding;val uid=prior.tripUid
            var repo=TripRepository(db.travelDao());val store=GoogleTripBindingStore(dir)
            val importer=GoogleTripDriveImport(repo){store}
            val initial=checkNotNull(importer.prepareSnapshot(source))
            assertEquals(GoogleTripDriveImport.Result.LINKED_LOCAL,importer.commit(initial,initial.local.approvalKey))
            val checkId=source.workbook.extras.checklist.single().uid
            val budgetId=source.workbook.extras.budget.single().uid
            val ck=TripWorkbookCausalReplay.RowKey(TripSyncExtras.Kind.CHECK,checkId)
            val bk=TripWorkbookCausalReplay.RowKey(TripSyncExtras.Kind.BUDGET,budgetId)
            assertNull(GoogleTripMixedReconciliation(repo,store).prepare(prior))
            append(repo,store,uid,ck,TripWorkbookCausalReplay.Change.Checklist(true))
            append(repo,store,uid,bk,TripWorkbookCausalReplay.Change.BudgetActual("12.34"))
            val oldTicket=checkNotNull(GoogleTripMixedReconciliation(repo,store).prepare(prior))
            db.close()
            db=Room.databaseBuilder(ctx,TravelDatabase::class.java,dbName).build()
            val dao=db.travelDao();repo=TripRepository(dao)
            val adapter=GoogleTripMixedReconciliation(repo,store)
            val ticket=checkNotNull(adapter.prepare(prior))
            assertEquals(oldTicket,ticket)
            val beforeTrip=checkNotNull(dao.trip(uid))
            val beforeCanonical=dao.syncCanonicalState(uid)
            val beforeRows=dao.syncCanonicalRows(uid)
            val beforeDraft=dao.syncDraftRows(uid)
            val beforeJournal=dao.syncJournal(uid)
            val beforeOperations=dao.checklistOperations(uid)
            val beforeAnchor=dao.readSyncAnchor(uid)
            val external=source.copy(binding=prior.copy(version="2",headRevision="fixture-rev-2",contentSha256="c".repeat(64)),
                workbook=source.workbook.copy(core=source.workbook.core.copy(trip=source.workbook.core.trip.copy(title="Remote title"))))
            // Existing ordinary connection and local-only apply routes are deliberately unchanged.
            assertEquals(GoogleTripBindingStore.LocalEvidence.Blocked,store.localEvidence(uid,repo))
            assertEquals(GoogleTripLinkedRefresh.Read.Blocked,GoogleTripLinkedRefresh(repo,store).planSnapshot(prior,external))
            assertEquals(TripLinkedRefreshPreview.WaitingRemote,repo.prepareLinkedTripRefresh(
                prior.canonicalBinding(),prior.observedVersion(),external.remote()))
            val plan=(adapter.plan(ticket,external) as TripWorkbookReconciliation.Review.Ready).plan
            assertEquals(setOf(ck,bk),plan.pending)
            assertEquals("Remote title",plan.proposal.merged.core.trip.title)
            assertEquals("DONE",plan.proposal.merged.extras.checklist.single().fields["status"])
            assertEquals("12.34",plan.proposal.merged.extras.budget.single().fields["actual_amount"])
            assertTrue(plan.needsRemoteWrite)
            assertEquals(plan,(adapter.plan(ticket,external) as TripWorkbookReconciliation.Review.Ready).plan)
            val selected=SelectedPort(prior,external.workbook)
            val compared=adapter.readAfterExplicitAuthorization(ticket,selected){true} as GoogleTripMixedReconciliation.SelectedRead.Compared
            val realPlan=(compared.review as TripWorkbookReconciliation.Review.Ready).plan
            assertEquals(plan.proposal.merged,realPlan.proposal.merged)
            assertEquals(setOf(ck,bk),realPlan.pending)
            assertEquals(2,selected.metadataReads);assertEquals(1,selected.bodyReads);assertEquals(1,selected.closes)
            val deniedPorts=listOf(
                SelectedPort(prior,external.workbook,selected.picked.copy(accountKey="d".repeat(64))),
                SelectedPort(prior,external.workbook,selected.picked.copy(fileId="different")),
                SelectedPort(prior,external.workbook,selected.picked.copy(mime=GoogleTripReadContract.Mime.SHEET)),
                SelectedPort(prior,external.workbook,selected.picked.copy(selectionNonce="different")),
                SelectedPort(prior,external.workbook,selected.picked.copy(evidence=GoogleTripReadContract.SelectionEvidence.RETAINED_BOUND)),
                SelectedPort(prior,external.workbook,grantedScopes=setOf(GoogleTripReadContract.SCOPE,"extra-scope"))
            )
            deniedPorts.forEach{port->
                assertEquals(GoogleTripMixedReconciliation.SelectedRead.Blocked,adapter.readAfterExplicitAuthorization(ticket,port){true})
                assertEquals(0,port.metadataReads);assertEquals(0,port.bodyReads);assertEquals(1,port.closes)
            }
            val premature=SelectedPort(prior,external.workbook)
            assertEquals(GoogleTripMixedReconciliation.SelectedRead.Blocked,adapter.readAfterExplicitAuthorization(ticket,premature){false})
            assertEquals(0,premature.metadataReads);assertEquals(0,premature.bodyReads);assertEquals(1,premature.closes)
            var active=true
            val canceled=SelectedPort(prior,external.workbook,afterMetadata={active=false})
            assertEquals(GoogleTripMixedReconciliation.SelectedRead.Blocked,adapter.readAfterExplicitAuthorization(ticket,canceled){active})
            assertEquals(1,canceled.metadataReads);assertEquals(0,canceled.bodyReads);assertEquals(1,canceled.closes)
            val moving=SelectedPort(prior,external.workbook).also{it.after=it.after.copy(version="3")}
            assertEquals(GoogleTripMixedReconciliation.SelectedRead.Unavailable,adapter.readAfterExplicitAuthorization(ticket,moving){true})
            assertEquals(2,moving.metadataReads);assertEquals(1,moving.bodyReads);assertEquals(1,moving.closes)
            val wrong=prior.copy(accountKey="d".repeat(64))
            assertNull(adapter.prepare(wrong))
            assertNull(adapter.plan(ticket.copy(prior=wrong),external))
            assertNull(adapter.plan(ticket.copy(incarnation=ticket.incarnation+1),external))
            assertEquals(TripWorkbookReconciliation.Review.Held(TripWorkbookReconciliation.Reason.WRONG_SOURCE),
                adapter.plan(ticket,external.copy(binding=external.binding.copy(accountKey=wrong.accountKey))))
            assertEquals(TripWorkbookReconciliation.Review.Held(TripWorkbookReconciliation.Reason.NOT_NEWER),
                adapter.plan(ticket,source))
            assertEquals(TripSyncCanonicalResult.STALE,repo.commitReviewedLinkedTripRefresh(
                prior.canonicalBinding(),prior.observedVersion(),external.remote(),plan.approvalKey))
            assertEquals(TripSyncCanonicalResult.BLOCKED,repo.commitReviewedCanonicalSync(uid,plan.approvalKey))
            assertEquals(beforeTrip,dao.trip(uid));assertEquals(beforeCanonical,dao.syncCanonicalState(uid))
            assertEquals(beforeRows,dao.syncCanonicalRows(uid));assertEquals(beforeDraft,dao.syncDraftRows(uid))
            assertEquals(beforeJournal,dao.syncJournal(uid));assertEquals(beforeOperations,dao.checklistOperations(uid))
            assertEquals(beforeAnchor,dao.readSyncAnchor(uid));assertEquals(prior,store.lookup(uid))
            var changedDuringRead=false
            val localRace=SelectedPort(prior,external.workbook,afterMetadata={
                if(!changedDuringRead){
                    changedDuringRead=true
                    append(repo,store,uid,ck,TripWorkbookCausalReplay.Change.Checklist(false))
                }
            })
            assertEquals(GoogleTripMixedReconciliation.SelectedRead.Blocked,adapter.readAfterExplicitAuthorization(ticket,localRace){true})
            assertEquals(2,localRace.metadataReads);assertEquals(1,localRace.bodyReads);assertEquals(1,localRace.closes)
            val advanced=checkNotNull(adapter.prepare(prior))
            assertNotEquals(ticket,advanced)
            assertNull(adapter.plan(ticket,external))
            val stale=SelectedPort(prior,external.workbook)
            assertEquals(GoogleTripMixedReconciliation.SelectedRead.Blocked,adapter.readAfterExplicitAuthorization(ticket,stale){true})
            assertEquals(0,stale.metadataReads);assertEquals(0,stale.bodyReads);assertEquals(1,stale.closes)
            assertEquals(beforeOperations,dao.checklistOperations(uid).take(2))
            assertEquals(beforeCanonical,dao.syncCanonicalState(uid));assertEquals(prior,store.lookup(uid))
        }finally{db.close();ctx.deleteDatabase(dbName);dir.deleteRecursively()}
    }
}
