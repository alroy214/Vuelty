package com.vuelty.travel

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TripNativeLodgingEntryUiTest {
    @get:Rule val compose=createEmptyComposeRule()
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private val day=LocalDate.of(2032,6,1)
    private val trip=Trip("lodging-ui-fixture","Trip fixture","City",day,day.plusDays(6))
    private val existing=Stay("old-stay","First hotel",day,day.plusDays(1),"Address A","Ref A")
    private val added=Stay("new-stay","Second hotel",day.plusDays(1),day.plusDays(2),"Address B","Ref B")
    private val source=Uri.parse("content://synthetic.invalid/document/source")
    private val destination=Uri.parse("content://synthetic.invalid/document/new")
    private fun book(vararg stays:Stay):TripSyncIntegration.Workbook {
        val core=DriveSyncTrip(trip.id,trip.title,trip.start,trip.end,trip.destinations,trip.travelers,
            null,trip.currency,"ALL")
        return TripSyncIntegration.Workbook(DriveSyncSnapshot(core,emptyList()),TripSyncExtras.Snapshot(
            trip.id,trip.start,trip.end,stays.map{TripSyncExtras.fromNativeStay(trip.id,it,1)},emptyList(),emptyList()))
    }
    private fun create(dao:TravelDao){
        dao.create(TripRow(trip.id,trip.title,trip.destinations,trip.start.toString(),trip.end.toString(),
            trip.travelers,trip.budget,trip.currency,trip.interests,trip.pace,false),
            emptyList(),listOf(StayRow(trip.id,existing.id,existing.name,existing.checkIn.toString(),
                existing.checkOut.toString(),existing.address,existing.reference)))
    }
    private fun awaitTag(tag:String)=compose.waitUntil(15_000){compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()}
    private fun awaitText(text:String)=compose.waitUntil(15_000){compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()}
    private fun tap(tag:String){awaitTag(tag);compose.onNodeWithTag(tag).performClick()}
    private class Picker(private val context:android.content.Context):ActivityResultRegistryOwner {
        val opens=AtomicInteger();val creates=AtomicInteger()
        @Volatile var openUri:Uri?=null
        @Volatile var createUri:Uri?=null
        override val activityResultRegistry=object:ActivityResultRegistry(){
            override fun <I,O> onLaunch(requestCode:Int,contract:ActivityResultContract<I,O>,input:I,options:ActivityOptionsCompat?){
                val request=contract.createIntent(context,input)
                val chosen=when(request.action){
                    Intent.ACTION_OPEN_DOCUMENT->{
                        assertEquals(setOf(TripDocumentFormat.XLSX.mime,TripDocumentFormat.CSV.mime,"application/csv"),
                            request.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.toSet())
                        opens.incrementAndGet();openUri
                    }
                    Intent.ACTION_CREATE_DOCUMENT->{
                        assertEquals(TripDocumentFormat.CSV.mime,request.type)
                        assertEquals("Vuelty-lodging-copy.csv",request.getStringExtra(Intent.EXTRA_TITLE))
                        creates.incrementAndGet();createUri
                    }
                    else->error("Unexpected document action")
                }
                dispatchResult(requestCode,if(chosen==null)Activity.RESULT_CANCELED else Activity.RESULT_OK,
                    chosen?.let{Intent().setData(it)})
            }
        }
    }
    /** Replace only the selected document I/O boundary. Real picker callbacks, codecs, snapshot
     * freshness, export-new byte readback and Room service run unchanged; no Android provider calls. */
    private class Documents:TripSafDocumentAccess,TripSafBytes.Access {
        private val bytes=ConcurrentHashMap<String,ByteArray>()
        val writes=AtomicInteger();val reads=AtomicInteger()
        fun put(uri:Uri,value:ByteArray){bytes[uri.toString()]=value.clone()}
        fun bytes(uri:Uri)=checkNotNull(bytes[uri.toString()]).clone()
        override fun version(document:String)=TripSafBytes.hash(checkNotNull(bytes[document]))
        override fun read(document:String):InputStream=checkNotNull(bytes[document]).inputStream()
        override fun writeNew(document:String):OutputStream{
            writes.incrementAndGet()
            return object:ByteArrayOutputStream(){
                override fun close(){super.close();bytes[document]=toByteArray()}
            }
        }
        override fun read(picked:TripPickedSource):TripSafDocuments.Source {
            reads.incrementAndGet()
            val uri=picked.uri
            return TripSafDocuments.Source(uri,"saf-"+TripSafBytes.hash(uri.toString().toByteArray()),
                TripDocumentFormat.CSV,TripSafBytes.capture(this,uri.toString()),"fixture-nonce")
        }
        override fun unchanged(source:TripSafDocuments.Source)=
            source.snapshot.matches(TripSafBytes.capture(this,source.uri.toString()))
        override fun exportNew(source:TripSafDocuments.Source,destination:TripCreatedDestination,payload:ByteArray):TripSafBytes.Result {
            if(!destination.consume())return TripSafBytes.Result.INVALID
            return TripSafBytes.exportNew(this,source.snapshot,TripSafBytes.capture(this,destination.uri.toString()),payload)
        }
    }

    @Test fun activeTripToolsOpenRealLocalPickerAndCanceledSelectionDoesNotChangeRoom(){
        val db=Room.inMemoryDatabaseBuilder(context,TravelDatabase::class.java).build()
        try{
            val dao=db.travelDao();create(dao);val repo=TripRepository(dao);val before=repo.syncAnchor(trip.id)
            val picker=Picker(context)
            ActivityScenario.launch(ComponentActivity::class.java).use{scenario->
                scenario.onActivity{activity->activity.setContent{MaterialTheme{
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker){
                        TripCalendar(activity,repo,trip,onTrips={})
                    }
                }}}
                tap("trip-tab-3")
                tap("trip-lodging-transfer-open")
                tap("trip-lodging-import")
                compose.waitForIdle()
                assertEquals(1,picker.opens.get());assertEquals(0,picker.creates.get())
                assertTrue(compose.onAllNodesWithTag("trip-lodging-review-confirm").fetchSemanticsNodes().isEmpty())
                assertEquals(before,repo.syncAnchor(trip.id))
            }
        }finally{db.close()}
    }

    // The selected source remains unchanged; only a confirmed local addition or separate verified copy may write.
    @Test fun selectedCsvReviewCancelCommitNoReplayConflictAndExportVerifiedCopy(){
        val db=Room.inMemoryDatabaseBuilder(context,TravelDatabase::class.java).build()
        try{
            val dao=db.travelDao();create(dao);val repo=TripRepository(dao);val before=checkNotNull(repo.syncAnchor(trip.id))
            assertNull(dao.googleForegroundOrigin(trip.id))
            val docs=Documents();val picker=Picker(context);val refreshed=AtomicInteger()
            val incoming=TripSyncCsv.encode(book(existing,added))
            docs.put(source,incoming);docs.put(destination,byteArrayOf())
            picker.openUri=source;picker.createUri=destination
            ActivityScenario.launch(ComponentActivity::class.java).use{scenario->
                scenario.onActivity{activity->activity.setContent{MaterialTheme{
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker){
                        TripNativeLodgingEntry(activity,repo,trip.id,true,{refreshed.incrementAndGet()},docs)
                    }
                }}}
                fun import(){tap("trip-lodging-transfer-open");tap("trip-lodging-import")}
                fun export(){tap("trip-lodging-transfer-open");tap("trip-lodging-export")}
                import();awaitText("New: 1 · Unchanged: 1");awaitText(added.name)
                assertEquals(before,repo.syncAnchor(trip.id))
                tap("trip-lodging-review-cancel")
                assertEquals(before,repo.syncAnchor(trip.id))
                import();awaitText("New: 1 · Unchanged: 1")
                docs.put(source,TripSyncCsv.encode(book(existing,added.copy(reference="Changed while reviewing"))))
                tap("trip-lodging-review-confirm")
                awaitText("The file or trip changed. Review again.")
                assertEquals(before,repo.syncAnchor(trip.id));assertEquals(0,refreshed.get())
                docs.put(source,incoming)
                import();awaitText("New: 1 · Unchanged: 1");tap("trip-lodging-review-confirm")
                awaitText("Lodging added.")
                val after=checkNotNull(repo.syncAnchor(trip.id))
                assertEquals(before.trip.revision+1,after.trip.revision)
                assertEquals(setOf(existing.id,added.id),after.stays.map{it.id}.toSet())
                assertEquals(1,refreshed.get())
                assertArrayEquals(incoming,docs.bytes(source))
                import();awaitText("New: 0 · Unchanged: 2")
                compose.onNodeWithTag("trip-lodging-review-confirm").assertIsNotEnabled()
                tap("trip-lodging-review-cancel")
                assertEquals(after,repo.syncAnchor(trip.id));assertEquals(1,refreshed.get())
                docs.put(source,TripSyncCsv.encode(book(existing.copy(name="Conflicting name"),added)))
                import();awaitText("Lodging conflicts with the trip. No changes made.")
                assertTrue(compose.onAllNodesWithTag("trip-lodging-review-confirm").fetchSemanticsNodes().isEmpty())
                assertEquals(after,repo.syncAnchor(trip.id))
                val template=TripSyncCsv.encode(book());docs.put(source,template)
                export();awaitText("Saved stays: 2")
                picker.createUri=null;tap("trip-lodging-review-confirm")
                compose.waitForIdle();assertEquals(0,docs.writes.get())
                assertArrayEquals(template,docs.bytes(source))
                picker.createUri=destination
                export();awaitText("Saved stays: 2");tap("trip-lodging-review-confirm")
                awaitText("Copy saved.")
                assertEquals(2,picker.creates.get());assertEquals(1,docs.writes.get())
                assertArrayEquals(template,docs.bytes(source))
                val output=TripSyncCsv.decode(docs.bytes(destination))
                assertEquals(setOf(existing,added),output.extras.stays.mapNotNull(TripSyncExtras::nativeStay).toSet())
                assertEquals(after,repo.syncAnchor(trip.id));assertNull(dao.googleForegroundOrigin(trip.id))
            }
        }finally{db.close()}
    }
}
