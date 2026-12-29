package com.vuelty.travel

import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertTextContains
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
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
