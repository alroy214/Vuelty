package com.vuelty.travel

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TripChecklistEntryUiTest {
    @get:Rule val compose=createComposeRule()
    private fun waitNamed(stage:String,condition:()->Boolean){
        try{compose.waitUntil(15_000){condition()}}catch(e:androidx.compose.ui.test.ComposeTimeoutException){
            throw AssertionError("Checklist fixture timed out at "+stage,e)
        }
    }
    private fun awaitTag(tag:String)=waitNamed("visible tag "+tag){compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()}
    private fun tap(tag:String){awaitTag(tag);compose.onNodeWithTag(tag).performClick()}
    @Test fun actualChecklistUiCancelReopenSaveReverseThenStaleHoldAndForget(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val db=Room.inMemoryDatabaseBuilder(context,TravelDatabase::class.java).build()
        val dir=File(context.cacheDir,"checklist-ui-"+UUID.randomUUID()).apply{check(mkdir())}
        try{
            val dao=db.travelDao();val repo=TripRepository(dao);val store=GoogleTripBindingStore(dir)
            val id="ui-checklist-"+UUID.randomUUID()
            val day=LocalDate.of(2031,6,1)
            val trip=DriveSyncTrip(id,"Fixture",day,day.plusDays(2),"City",1,null,"EUR","ALL")
            fun task(uid:String,title:String,scenario:String)=TripSyncExtras.Row(TripSyncExtras.Kind.CHECK,id,uid,
                mapOf("title" to title,"status" to "OPEN","scenario" to scenario,"due_date" to day.toString(),"notes" to "Keep exactly"),1,false)
            val book=TripSyncIntegration.Workbook(DriveSyncSnapshot(trip,emptyList()),TripSyncExtras.Snapshot(
                id,day,day.plusDays(2),emptyList(),emptyList(),listOf(task("a","Prepare","ALL"),task("b","Alternative","ALT"))))
            val binding=GoogleTripReadContract.Binding("a".repeat(64),"fixture-file",GoogleTripReadContract.Mime.SHEET,
                "fixture-ui-nonce",id,"1",null,"b".repeat(64))
            val snapshot=GoogleTripReadContract.Snapshot(binding,book)
            val plan=checkNotNull(repo.prepareNewTripImport(binding.canonicalBinding(),snapshot.remote()))
            assertEquals(TripSyncCanonicalResult.COMMITTED,repo.commitReviewedNewTripImport(binding.canonicalBinding(),snapshot.remote(),plan.approvalKey))
            assertEquals(GoogleTripBindingStore.Save.SAVED,store.recordAfterLocalCommit(null,snapshot,repo))
            val routes=GoogleRememberedAccount.fixture(dir){SecretKeySpec(ByteArray(32){7},"AES")}
            val exactRoute=GoogleRememberedRoute.drive(binding)
            assertTrue(routes.remember(exactRoute,routes.beginExplicitEnrollment(exactRoute),"fixture@example.invalid"){true})
            val start=checkNotNull(dao.trip(id)).revision
            val revision=mutableStateOf(start)
            // The same fixture later enters the real Tools tab with a local-only baseline,
            // avoiding any Google connection on that actual navigation path.
            val localId="ui-tools-"+UUID.randomUUID()
            val localTrip=trip.copy(tripUid=localId)
            val localBook=TripSyncIntegration.Workbook(DriveSyncSnapshot(localTrip,emptyList()),book.extras.copy(
                tripUid=localId,checklist=book.extras.checklist.map{it.copy(tripUid=localId)}))
            val localBinding=TripSyncIntegration.Binding(localId,"local-file-fixture",TripSyncIntegration.Format.CSV,"tools-nonce")
            val localRemote=TripSyncIntegration.Remote(localBinding.selectedFileId,localBinding.format,"local-version",localBook)
            val localPlan=checkNotNull(repo.prepareNewTripImport(localBinding,localRemote))
            assertEquals(TripSyncCanonicalResult.COMMITTED,repo.commitReviewedNewTripImport(localBinding,localRemote,localPlan.approvalKey))
            val localModel=repo.storedTripsWithoutCleanup().single{it.id==localId}
            val realTools=mutableStateOf(false)
            val expectedStatus=AtomicReference<Pair<String,String>>()
            compose.setContent{MaterialTheme{
                val language=LocalConfiguration.current.locales[0].language
                SideEffect{expectedStatus.set(when(language){"he","iw"->"הושלמה" to "פתוחה";"es"->"Completada" to "Pendiente";else->"Completed" to "Open"})}
                if(realTools.value)TripCalendar(LocalContext.current,repo,localModel,onTrips={})
                else TripChecklistEntry(context,repo,id,revision.value,true,
                    onChanged={revision.value++},bindingStore=store,rememberedStore=routes)
            }}
            tap("trip-checklist-open")
            awaitTag("trip-checklist-row-a");compose.onNodeWithTag("trip-checklist-row-a").assertIsOff()
            compose.onNodeWithTag("trip-checklist-row-b").assertIsNotEnabled()
            tap("trip-checklist-row-a")
            awaitTag("trip-checklist-reviewed-item");compose.onNodeWithTag("trip-checklist-reviewed-item").assertTextContains("Prepare: "+expectedStatus.get().first)
            tap("trip-checklist-cancel");assertEquals(0,dao.checklistOperationCount(id))
            tap("trip-checklist-close");tap("trip-checklist-open")
            tap("trip-checklist-row-a");tap("trip-checklist-save")
            waitNamed("first committed row"){dao.checklistOperationCount(id)==1}
            awaitTag("trip-checklist-pending");compose.onNodeWithTag("trip-checklist-row-a").assertIsOn()
            tap("trip-checklist-row-a")
            awaitTag("trip-checklist-reviewed-item");compose.onNodeWithTag("trip-checklist-reviewed-item").assertTextContains("Prepare: "+expectedStatus.get().second)
            tap("trip-checklist-save")
            waitNamed("reversed committed row"){dao.checklistOperationCount(id)==2}
            waitNamed("UI revision after reversal"){revision.value==start+2}
            compose.onNodeWithTag("trip-checklist-row-a").assertIsOff()
            awaitTag("trip-checklist-pending")
            tap("trip-checklist-row-a")
            // External native revision while explicit plan is visible: commit must reject.
            assertEquals(1,dao.advance(id,start+2,start+3))
            tap("trip-checklist-save");awaitTag("trip-checklist-held")
            assertEquals(2,dao.checklistOperationCount(id))
            tap("trip-checklist-forget");tap("trip-checklist-forget-confirm")
            waitNamed("remembered route removed"){routes.load(exactRoute)==null}
            assertEquals(2,dao.checklistOperationCount(id))
            assertEquals(binding,store.lookup(id))
            assertEquals(TripMixedWorkbookLocalStorage.State.Held,TripMixedWorkbookLocal(repo,store).read(id))
            val localBefore=dao.trip(localId)
            compose.runOnIdle{realTools.value=true}
            tap("trip-tab-3")
            awaitTag("trip-checklist-open")
            compose.onNodeWithTag("trip-checklist-open").performScrollTo().performClick()
            awaitTag("trip-checklist-row-a");compose.onNodeWithTag("trip-checklist-row-a").assertIsOff()
            tap("trip-checklist-close")
            assertEquals(localBefore,dao.trip(localId));assertEquals(0,dao.checklistOperationCount(localId))
        }finally{db.close();dir.deleteRecursively()}
    }
}
