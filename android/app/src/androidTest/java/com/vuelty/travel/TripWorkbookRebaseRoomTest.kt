package com.vuelty.travel

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic selected-file snapshots only: no real account, picker, transport or network. */
@RunWith(AndroidJUnit4::class)
class TripWorkbookRebaseRoomTest {
    private val ctx get()=InstrumentationRegistry.getInstrumentation().targetContext
    private val day=LocalDate.of(2032,6,1)
    private val uid="rebase-trip"
    private val trip=DriveSyncTrip(uid,"Original",day,day.plusDays(1),"City",1,null,"EUR","ALL")
    private val check=TripSyncExtras.Row(TripSyncExtras.Kind.CHECK,uid,"pack",mapOf(
        "title" to "Pack","status" to "OPEN","scenario" to "ALL","due_date" to "",
        "notes" to "Keep"),1,false)
    private val budget=TripSyncExtras.Row(TripSyncExtras.Kind.BUDGET,uid,"meal",mapOf(
        "category" to "FOOD","title" to "Lunch","quantity" to "2","unit_price" to "12",
        "currency" to "EUR","exchange_rate_ils" to "","actual_amount" to "",
        "status" to "ESTIMATE"),1,false)
    private val book=TripSyncIntegration.Workbook(DriveSyncSnapshot(trip,emptyList()),
        TripSyncExtras.Snapshot(uid,day,day.plusDays(1),emptyList(),listOf(budget),listOf(check)))
    private val prior=GoogleTripReadContract.Binding("a".repeat(64),"fixture-file",GoogleTripReadContract.Mime.CSV,
        "selected",uid,"1","fixture-rev-1","b".repeat(64))
    private val incoming=GoogleTripReadContract.Snapshot(prior.copy(version="2",headRevision="fixture-rev-2",contentSha256="c".repeat(64)),
        book.copy(core=book.core.copy(trip=trip.copy(title="Remote title"))))
    private val ck=TripWorkbookCausalReplay.RowKey(TripSyncExtras.Kind.CHECK,check.uid)
    private val bk=TripWorkbookCausalReplay.RowKey(TripSyncExtras.Kind.BUDGET,budget.uid)
    private fun open(name:String)=Room.databaseBuilder(ctx,TravelDatabase::class.java,name)
        .addMigrations(TravelDatabase.MIGRATION_11_12).build()
    private fun snapshot(dao:TravelDao,binding:GoogleTripReadContract.Binding=prior)=
        (dao.readMixedWorkbookState(uid,binding) as TripMixedWorkbookLocalStorage.State.Ready).snapshot
    private fun append(dao:TravelDao,row:TripWorkbookCausalReplay.RowKey,change:TripWorkbookCausalReplay.Change){
        val reviewed=TripMixedWorkbookLocalStorage.review(snapshot(dao),row,change) as TripWorkbookCausalReplay.Review.Ready
        assertEquals(TripChecklistLocalStorage.Commit.SAVED,dao.commitMixedWorkbookOperation(uid,prior,reviewed){true})
    }
    private fun seed(dao:TravelDao){
        val remote=GoogleTripReadContract.Snapshot(prior,book).remote()
        val reviewed=checkNotNull(dao.previewNewTripImport(prior.canonicalBinding(),remote))
        assertEquals(TripSyncCanonicalResult.COMMITTED,dao.commitNewTripImport(prior.canonicalBinding(),remote,reviewed.approvalKey))
        // Real legacy v1 CHECK first, then a mixed BUDGET operation.
        val old=(dao.readChecklistState(uid,prior) as TripChecklistLocalStorage.State.Ready).snapshot
        val legacy=TripChecklistCausalOverlay.review(old.context,old.operations,check.uid,true) as TripChecklistCausalOverlay.Review.Ready
        assertEquals(TripChecklistLocalStorage.Commit.SAVED,dao.commitChecklistOperation(uid,prior,legacy){true})
        append(dao,bk,TripWorkbookCausalReplay.Change.BudgetActual("12.34"))
    }
    private fun plan(dao:TravelDao)=snapshot(dao).let{
        (TripWorkbookReconciliation.review(it.base.context,it.operations,prior,incoming) as TripWorkbookReconciliation.Review.Ready).plan
    }
    @Test fun exactMixedHistoryRebasesToObservedRAndPendingMWithArchiveAndRestart(){
        val name="workbook-rebase-"+UUID.randomUUID()
        var db=open(name)
        try{
            var dao=db.travelDao();seed(dao)
            val before=snapshot(dao);val gen=before.base.incarnation;val revision=before.base.revision
            val oldCanonical=checkNotNull(dao.syncCanonicalState(uid));val oldJournal=checkNotNull(dao.syncJournal(uid))
            val oldCanonicalRows=dao.syncCanonicalRows(uid);val oldDraft=dao.syncDraftRows(uid)
            val oldOps=dao.checklistOperations(uid)
            val reviewed=plan(dao)
            assertEquals(TripWorkbookRebaseResult.STALE,dao.commitMixedWorkbookRebase(prior,incoming,reviewed,"bad"){true})
            assertEquals(TripWorkbookRebaseResult.CANCELED,dao.commitMixedWorkbookRebase(prior,incoming,reviewed,reviewed.approvalKey){false})
            assertEquals(oldOps,dao.checklistOperations(uid));assertTrue(dao.workbookRebaseReceipts(gen).isEmpty())
            assertEquals(TripWorkbookRebaseResult.REBASED_LOCAL_PENDING_REMOTE,
                dao.commitMixedWorkbookRebase(prior,incoming,reviewed,reviewed.approvalKey){true})
            val current=snapshot(dao,incoming.binding)
            assertEquals(TripSyncCanonical.LOCAL_ONLY,current.base.current.state.state)
            assertFalse(current.base.current.state.needsRemoteWrite)
            assertEquals(TripSyncPersistence.encode(incoming.workbook),TripSyncPersistence.encode(current.base.current.workbook))
            assertEquals(TripSyncPersistence.encode(reviewed.proposal.merged),TripSyncPersistence.encode(current.view.workbook))
            assertEquals(setOf(ck,bk),current.view.pending)
            assertEquals(before.operations.map{it.change},current.operations.map{it.change})
            assertEquals(gen,current.base.incarnation)
            assertTrue(current.base.revision>revision)
            assertEquals(TripMixedWorkbookLocalStorage.State.Held,dao.readMixedWorkbookState(uid,prior))
            assertEquals(0,dao.deleteTrip(uid))
            val receipt=dao.workbookRebaseReceipts(gen).single()
            assertEquals(TripWorkbookRebaseEvidence.canonical(oldCanonical),receipt.canonicalBefore)
            assertEquals(TripWorkbookRebaseEvidence.journal(oldJournal),receipt.journalBefore)
            assertEquals(TripWorkbookRebaseEvidence.historyDigest(oldOps),receipt.oldHistoryDigest)
            val archive=dao.workbookRebaseArchive(gen,revision)
            assertEquals(TripWorkbookRebaseEvidence.rows(gen,revision,oldCanonicalRows,oldDraft,oldOps)
                .sortedWith(compareBy(TripWorkbookRebaseArchive::kind,TripWorkbookRebaseArchive::ordinal)),archive)
            assertEquals(TripWorkbookRebaseResult.STALE,dao.commitMixedWorkbookRebase(prior,incoming,reviewed,reviewed.approvalKey){true})
            db.close();db=open(name);dao=db.travelDao()
            assertEquals(current,snapshot(dao,incoming.binding))
            assertEquals(receipt,dao.workbookRebaseReceipts(gen).single())
            assertEquals(archive,dao.workbookRebaseArchive(gen,revision))
        }finally{db.close();ctx.deleteDatabase(name)}
    }
    @Test fun postArchiveCancellationAndIgnoredReplayInsertRollBackEveryPreimage(){
        val name="workbook-rebase-rollback-"+UUID.randomUUID()
        val db=open(name)
        try{
            val dao=db.travelDao();seed(dao)
            val before=snapshot(dao);val gen=before.base.incarnation
            val oldTrip=dao.trip(uid);val oldCanonical=dao.syncCanonicalState(uid);val oldJournal=dao.syncJournal(uid)
            val oldCanonicalRows=dao.syncCanonicalRows(uid);val oldDraft=dao.syncDraftRows(uid);val ops=dao.checklistOperations(uid)
            val reviewed=plan(dao)
            fun unchanged(){
                assertEquals(before,snapshot(dao));assertEquals(oldTrip,dao.trip(uid))
                assertEquals(oldCanonical,dao.syncCanonicalState(uid));assertEquals(oldJournal,dao.syncJournal(uid))
                assertEquals(oldCanonicalRows,dao.syncCanonicalRows(uid));assertEquals(oldDraft,dao.syncDraftRows(uid))
                assertEquals(ops,dao.checklistOperations(uid));assertTrue(dao.workbookRebaseReceipts(gen).isEmpty())
                assertTrue(dao.workbookRebaseArchive(gen,before.base.revision).isEmpty())
            }
            val sql=db.openHelper.writableDatabase
            sql.execSQL("CREATE TRIGGER ignore_replay BEFORE INSERT ON trip_checklist_operation BEGIN SELECT RAISE(IGNORE); END")
            assertTrue(runCatching{dao.commitMixedWorkbookRebase(prior,incoming,reviewed,reviewed.approvalKey){true}}.isFailure)
            unchanged();sql.execSQL("DROP TRIGGER ignore_replay")
            var calls=0
            assertTrue(runCatching{dao.commitMixedWorkbookRebase(prior,incoming,reviewed,reviewed.approvalKey){++calls<3}}.isFailure)
            unchanged()
        }finally{db.close();ctx.deleteDatabase(name)}
    }
    @Test fun additiveMigrationLeavesExistingVersion11RowsAndHistoryUntouched(){
        val name="workbook-rebase-migration-"+UUID.randomUUID()
        var db=open(name)
        try{
            val originalDao=db.travelDao();seed(originalDao)
            val original=snapshot(originalDao);val oldOps=originalDao.checklistOperations(uid)
            val oldCanonical=originalDao.syncCanonicalState(uid);val oldDraft=originalDao.syncDraftRows(uid)
            val oldJournal=originalDao.syncJournal(uid);val originalRows=originalDao.syncCanonicalRows(uid)
            // Recreate the exact v11 table set; only the two newly-added tables are removed.
            db.close()
            android.database.sqlite.SQLiteDatabase.openDatabase(ctx.getDatabasePath(name).path,null,
                android.database.sqlite.SQLiteDatabase.OPEN_READWRITE).use{sql->
                sql.execSQL("DROP TABLE trip_workbook_rebase_archive")
                sql.execSQL("DROP TABLE trip_workbook_rebase_receipt")
                sql.version=11
            }
            db=open(name);val dao=db.travelDao()
            assertEquals(original,snapshot(dao));assertEquals(oldOps,dao.checklistOperations(uid))
            assertEquals(oldCanonical,dao.syncCanonicalState(uid));assertEquals(oldDraft,dao.syncDraftRows(uid))
            assertEquals(oldJournal,dao.syncJournal(uid));assertEquals(originalRows,dao.syncCanonicalRows(uid))
            assertTrue(dao.workbookRebaseReceipts(original.base.incarnation).isEmpty())
            assertEquals(12,db.openHelper.writableDatabase.version)
        }finally{db.close();ctx.deleteDatabase(name)}
    }
}
