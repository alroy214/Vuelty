package com.vuelty.travel

import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertTextContains
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GoogleTripLinkedRefreshUiTest {
    @get:Rule val compose=createComposeRule()
    @Test fun openingAndCancellingRefreshDoesNotAuthorizeOrWrite(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val db=Room.inMemoryDatabaseBuilder(context,TravelDatabase::class.java).build()
        val dir=File(context.noBackupFilesDir,"google-refresh-ui-"+UUID.randomUUID()).also{check(it.mkdir())}
        try{
            val repo=TripRepository(db.travelDao());val store=GoogleTripBindingStore(dir)
            val day=LocalDate.of(2032,6,1)
            val trip=DriveSyncTrip("fixture-trip","Original",day,day.plusDays(1),"City",1,null,"EUR","ALL")
            val book=TripSyncIntegration.Workbook(DriveSyncSnapshot(trip,emptyList()),
                TripSyncExtras.Snapshot(trip.tripUid,trip.startDate,trip.endDate,emptyList(),emptyList(),emptyList()))
            val prior=GoogleTripReadContract.Binding("a".repeat(64),"fixture-file",
                GoogleTripReadContract.Mime.CSV,"fixture-nonce",trip.tripUid,"1","fixture-rev","b".repeat(64))
            val create=GoogleTripDriveImport(repo){store}
            val initial=checkNotNull(create.prepareSnapshot(GoogleTripReadContract.Snapshot(prior,book)))
            assertEquals(GoogleTripDriveImport.Result.LINKED_LOCAL,create.commit(initial,initial.local.approvalKey))
            val before=repo.canonicalSync(trip.tripUid)
            var dismissed=0
            val show=mutableStateOf(true)
            compose.setContent{MaterialTheme{
                if(show.value)GoogleTripLinkedRefreshEntry(context,repo,prior,true,onFinished={dismissed++;show.value=false},
                    onUpdated={error("Unexpected save")},store=store)
            }}
            compose.onNodeWithTag("trip-google-refresh-intro").assertIsDisplayed()
            compose.onNodeWithTag("trip-google-refresh-cancel").assertIsDisplayed().performClick()
            compose.runOnIdle{assertEquals(1,dismissed);assertFalse(show.value)}
            assertEquals(before,repo.canonicalSync(trip.tripUid))
            assertEquals(prior,store.lookup(trip.tripUid))
            assertEquals(1,repo.storedTripsWithoutCleanup().count{it.id==trip.tripUid})
        }finally{db.close();dir.deleteRecursively()}
    }

    @Test fun explicitMixedReviewIntroCancelsWithoutPickerOrWritesAndComparisonHasNoApply(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val db=Room.inMemoryDatabaseBuilder(context,TravelDatabase::class.java).build()
        val dir=File(context.noBackupFilesDir,"google-mixed-ui-"+UUID.randomUUID()).also{check(it.mkdir())}
        try{
            val dao=db.travelDao();val repo=TripRepository(dao);val store=GoogleTripBindingStore(dir)
            val day=LocalDate.of(2032,6,1)
            val trip=DriveSyncTrip("mixed-fixture","Original",day,day.plusDays(1),"City",1,null,"EUR","ALL")
            val check=TripSyncExtras.Row(TripSyncExtras.Kind.CHECK,trip.tripUid,"pack",mapOf(
                "title" to "Pack bag","status" to "OPEN","scenario" to "ALL","due_date" to "","notes" to ""),1,false)
            val budget=TripSyncExtras.Row(TripSyncExtras.Kind.BUDGET,trip.tripUid,"meal",mapOf(
                "category" to "FOOD","title" to "Lunch","quantity" to "1","unit_price" to "9","currency" to "EUR",
                "exchange_rate_ils" to "","actual_amount" to "","status" to "ESTIMATE"),1,false)
            val book=TripSyncIntegration.Workbook(DriveSyncSnapshot(trip,emptyList()),
                TripSyncExtras.Snapshot(trip.tripUid,trip.startDate,trip.endDate,emptyList(),listOf(budget),listOf(check)))
            val prior=GoogleTripReadContract.Binding("a".repeat(64),"fixture-file",
                GoogleTripReadContract.Mime.CSV,"fixture-nonce",trip.tripUid,"1","fixture-rev","b".repeat(64))
            val importer=GoogleTripDriveImport(repo){store}
            val initial=checkNotNull(importer.prepareSnapshot(GoogleTripReadContract.Snapshot(prior,book)))
            assertEquals(GoogleTripDriveImport.Result.LINKED_LOCAL,importer.commit(initial,initial.local.approvalKey))
            val local=TripMixedWorkbookLocal(repo,store)
            val ck=TripWorkbookCausalReplay.RowKey(TripSyncExtras.Kind.CHECK,check.uid)
            val base=(local.read(trip.tripUid) as TripMixedWorkbookLocalStorage.State.Ready).snapshot
            val edit=TripMixedWorkbookLocalStorage.review(base,ck,TripWorkbookCausalReplay.Change.Checklist(true)) as TripWorkbookCausalReplay.Review.Ready
            assertEquals(TripChecklistLocalStorage.Commit.SAVED,local.commit(trip.tripUid,edit){true})
            val adapter=GoogleTripMixedReconciliation(repo,store)
            val ticket=checkNotNull(adapter.prepareForTrip(trip.tripUid))
            val before=dao.readSyncAnchor(trip.tripUid);val operations=dao.checklistOperations(trip.tripUid)
            val canonical=dao.syncCanonicalState(trip.tripUid);val canonicalRows=dao.syncCanonicalRows(trip.tripUid)
            val show=mutableStateOf(true);val result=mutableStateOf<GoogleTripMixedReconciliation.SelectedRead.Compared?>(null)
            var dismissed=0
            compose.setContent{MaterialTheme{
                if(show.value)GoogleTripLinkedRefreshEntry(context,repo,prior,true,onFinished={dismissed++;show.value=false},
                    onUpdated={error("Review cannot save")},store=store,mixedReviewTicket=ticket)
                result.value?.let{GoogleTripMixedReviewDialog(it){result.value=null}}
            }}
            compose.onNodeWithTag("trip-google-refresh-intro").assertIsDisplayed()
            compose.onNodeWithTag("trip-google-refresh-cancel").performClick()
            compose.runOnIdle{assertEquals(1,dismissed);assertFalse(show.value)}
            val incoming=book.copy(core=book.core.copy(trip=trip.copy(title="Remote title")))
            val next=GoogleTripReadContract.Snapshot(prior.copy(version="2",headRevision="fixture-2",contentSha256="c".repeat(64)),incoming)
            val comparison=checkNotNull(adapter.plan(ticket,next))
            assertTrue(comparison is TripWorkbookReconciliation.Review.Ready)
            compose.runOnIdle{result.value=GoogleTripMixedReconciliation.SelectedRead.Compared(comparison,book,incoming)}
            compose.onNodeWithTag("trip-google-mixed-review").assertIsDisplayed()
            compose.onNodeWithTag("trip-google-mixed-local-item").assertTextContains("Pack bag",substring=true)
            compose.onNodeWithText("Remote title",substring=true).assertExists()
            compose.onNodeWithText("Apply",substring=true).assertDoesNotExist()
            compose.onNodeWithTag("trip-google-mixed-close").performClick()
            compose.runOnIdle{assertNull(result.value)}
            val held=adapter.plan(ticket,next.copy(workbook=book.copy(extras=book.extras.copy(checklist=emptyList()))))
            assertEquals(TripWorkbookReconciliation.Review.Held(TripWorkbookReconciliation.Reason.REMOTE_DELETION),held)
            compose.runOnIdle{result.value=GoogleTripMixedReconciliation.SelectedRead.Compared(checkNotNull(held),book,book.copy(extras=book.extras.copy(checklist=emptyList())))}
            compose.onNodeWithTag("trip-google-mixed-conflict").assertIsDisplayed()
            compose.onNodeWithTag("trip-google-mixed-close").performClick()
            assertEquals(before,dao.readSyncAnchor(trip.tripUid));assertEquals(operations,dao.checklistOperations(trip.tripUid))
            assertEquals(canonical,dao.syncCanonicalState(trip.tripUid));assertEquals(canonicalRows,dao.syncCanonicalRows(trip.tripUid))
            assertEquals(prior,store.lookup(trip.tripUid))
        }finally{db.close();dir.deleteRecursively()}
    }

    @Test fun heldV2LodgingAndEventOnlyFieldsShowActualBothVersionsWithoutApply(){
        val day=LocalDate.of(2032,10,31)
        val trip=DriveSyncTrip("fixture-fidelity","Original",day,day.plusDays(1),"City",1,null,"EUR","ALL")
        val check=TripSyncExtras.Row(TripSyncExtras.Kind.CHECK,trip.tripUid,"pack",mapOf(
            "title" to "Pack","status" to "OPEN","scenario" to "ALL","due_date" to "",
            "notes" to ""),1,false)
        val stay=TripSyncExtras.fromNativeStay(trip.tripUid,Stay("hotel","Hotel A",day,day.plusDays(1),
            "Address A","Reference A"),1)
        val start=DriveSyncEndpoint(day,LocalTime.of(2,30),ZoneId.of("Europe/Paris"),ZoneOffset.ofHours(2))
        val event=DriveSyncEvent(trip.tripUid,"event",start,start.copy(time=LocalTime.of(2,50)),
            "Same event",Category.SIGHTSEEING,DriveTripSyncSchema.lightColor(Category.SIGHTSEEING),
            "City","Place","Notes",DriveSyncStatus.CONFIRMED,DriveSyncPrecision.CONFIRMED,
            "ALL",true,1,"walk",false,false)
        fun workbook(stays:List<TripSyncExtras.Row>,events:List<DriveSyncEvent>)=
            TripSyncIntegration.Workbook(DriveSyncSnapshot(trip,events),
                TripSyncExtras.Snapshot(trip.tripUid,trip.startDate,trip.endDate,stays,emptyList(),listOf(check)))
        fun compare(base:TripSyncIntegration.Workbook,next:TripSyncIntegration.Workbook):GoogleTripMixedReconciliation.SelectedRead.Compared{
            val prior=GoogleTripReadContract.Binding("a".repeat(64),"fixture-file",GoogleTripReadContract.Mime.CSV,
                "fixture-nonce",trip.tripUid,"1","fixture-1","b".repeat(64))
            val context=TripWorkbookCausalReplay.Context(TripBudgetActualReview.Context(prior.canonicalBinding(),17,12,
                TripSyncPersistence.payloadHash(TripSyncPersistence.encode(base)),"d".repeat(64),prior.observedVersion(),prior.accountKey,base),
                "e".repeat(64),12)
            val key=TripWorkbookCausalReplay.RowKey(TripSyncExtras.Kind.CHECK,check.uid)
            val change=TripWorkbookCausalReplay.review(context,emptyList(),key,TripWorkbookCausalReplay.Change.Checklist(true))
                as TripWorkbookCausalReplay.Review.Ready
            val fresh=GoogleTripReadContract.Snapshot(prior.copy(version="2",headRevision="fixture-2",contentSha256="c".repeat(64)),next)
            val result=TripWorkbookReconciliation.review(context.copy(currentRevision=13),listOf(change.operation),prior,fresh)
            // V2 stays and changed protected events are deliberately held, never fake Ready.
            assertEquals(TripWorkbookReconciliation.Review.Held(TripWorkbookReconciliation.Reason.MERGE_HELD),result)
            return GoogleTripMixedReconciliation.SelectedRead.Compared(result,base,next)
        }
        val changedStay=stay.copy(nativeLodging=TripSyncExtras.NativeLodging("Hotel B","Address B","Reference B"),revision=2)
        val lodging=compare(workbook(listOf(stay),emptyList()),workbook(listOf(changedStay),emptyList()))
        val changedEvent=event.copy(start=start.copy(offset=ZoneOffset.ofHours(1)),
            end=checkNotNull(event.end).copy(offset=ZoneOffset.ofHours(1)),scenario="ALT",includeDefault=false,
            activityType="museum",locked=true,revision=2)
        val eventOnly=compare(workbook(emptyList(),listOf(event)),workbook(emptyList(),listOf(changedEvent)))
        val selected=mutableStateOf<GoogleTripMixedReconciliation.SelectedRead.Compared?>(lodging)
        compose.setContent{MaterialTheme{selected.value?.let{GoogleTripMixedReviewDialog(it){selected.value=null}}}}
        compose.onNodeWithTag("trip-google-mixed-conflict").assertExists()
        compose.onNodeWithText("Hotel B").assertExists()
        compose.onNodeWithText("Accommodation name: Hotel A → Hotel B").assertExists()
        compose.onNodeWithText("Address: Address A → Address B").assertExists()
        compose.onNodeWithText("Booking reference: Reference A → Reference B").assertExists()
        compose.onNodeWithText("Apply",substring=true).assertDoesNotExist()
        compose.onNodeWithTag("trip-google-mixed-close").performClick()
        compose.runOnIdle{assertNull(selected.value);selected.value=eventOnly}
        compose.onNodeWithTag("trip-google-mixed-conflict").assertExists()
        val before=compose.onNodeWithTag("mixed-event-before")
        val after=compose.onNodeWithTag("mixed-event-after")
        listOf("Start UTC offset: +02:00","End UTC offset: +02:00","Plan: All plans",
            "Included in default plan: Yes","Activity type: walk","Protected: No").forEach{before.assertTextContains(it,substring=true)}
        listOf("Start UTC offset: +01:00","End UTC offset: +01:00","Plan: ALT",
            "Included in default plan: No","Activity type: museum","Protected: Yes").forEach{after.assertTextContains(it,substring=true)}
        compose.onNodeWithText("Apply",substring=true).assertDoesNotExist()
        compose.onNodeWithTag("trip-google-mixed-close").performClick()
        compose.runOnIdle{assertNull(selected.value)}
    }

    @Test fun eventSummaryUsesStableUidAndDistinguishesTombstoneFromChangedRow(){
        val day=LocalDate.of(2032,6,1)
        fun event(id:String)=DriveSyncEvent("fixture-trip",id,
            DriveSyncEndpoint(day,LocalTime.of(9,0),ZoneId.of("UTC"),null),null,"Same title",
            Category.OTHER,DriveTripSyncSchema.lightColor(Category.OTHER),"","","",
            DriveSyncStatus.PLAN,DriveSyncPrecision.PROPOSED,"ALL",true,1,"",false,false)
        val changed=event("changed");val removed=event("removed");val same=event("same")
        val absent=event("absent");val added=event("added")
        val next=changed.copy(title="Changed title",revision=2)
        val tombstone=removed.copy(deleted=true,revision=2)
        val changes=linkedEventChanges(listOf(changed,removed,same,absent),
            listOf(next,tombstone,same.copy(revision=2),added))
        assertEquals(listOf("absent","added","changed","removed"),changes.map{(it.after?:it.before)!!.eventUid})
        assertEquals(listOf(LinkedEventChangeKind.REMOVED,LinkedEventChangeKind.ADDED,
            LinkedEventChangeKind.CHANGED,LinkedEventChangeKind.REMOVED),changes.map{it.kind})
        assertNull(changes[0].after)
        assertEquals(changed,changes[2].before);assertEquals(next,changes[2].after)
        assertTrue(checkNotNull(changes[3].after).deleted)
    }
    @Test fun categoryOnlyChangeShowsBothActualCategoriesAndColorSwatches(){
        val day=LocalDate.of(2032,6,1)
        val before=DriveSyncEvent("fixture-trip","category-only",
            DriveSyncEndpoint(day,LocalTime.of(9,0),ZoneId.of("UTC"),null),null,"Same title",
            Category.FOOD,DriveTripSyncSchema.lightColor(Category.FOOD),"","","",
            DriveSyncStatus.PLAN,DriveSyncPrecision.PROPOSED,"ALL",true,1,"",false,false)
        val after=before.copy(category=Category.TRANSIT,colorHex=DriveTripSyncSchema.lightColor(Category.TRANSIT),revision=2)
        val change=linkedEventChanges(listOf(before),listOf(after)).single()
        assertEquals(LinkedEventChangeKind.CHANGED,change.kind)
        assertNotEquals(before.colorHex,after.colorHex)
        compose.setContent{MaterialTheme{Column{
            LinkedEventVersion("Before",checkNotNull(change.before),"Same title","en","trip-refresh-event-before")
            LinkedEventVersion("After",checkNotNull(change.after),"Same title","en","trip-refresh-event-after")
        }}}
        compose.onNodeWithTag("trip-refresh-event-before").assertIsDisplayed().assertTextContains("Before: Food",substring=true)
        compose.onNodeWithTag("trip-refresh-event-after").assertIsDisplayed().assertTextContains("After: Transport",substring=true)
        compose.onNodeWithTag("trip-refresh-event-before-color").assertIsDisplayed()
        compose.onNodeWithTag("trip-refresh-event-after-color").assertIsDisplayed()
        assertEquals("אוכל",linkedCategoryLabel(Category.FOOD,"he"))
        assertEquals("Transporte",linkedCategoryLabel(Category.TRANSIT,"es"))
    }

}
