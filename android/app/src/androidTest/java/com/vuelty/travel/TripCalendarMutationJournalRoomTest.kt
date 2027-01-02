package com.vuelty.travel

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import java.io.File
import javax.crypto.spec.SecretKeySpec
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withContext
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Real disposable Room database and synthetic in-memory provider; never opens the app DB or Google. */
@RunWith(AndroidJUnit4::class)
class TripCalendarMutationJournalRoomTest {
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private val dbName="calendar-journal-fixture-"+UUID.randomUUID()
    private val id="fixture-trip"
    private val account="fixture@example.invalid"
    private val calendar="fixture-calendar@group.calendar.google.com"
    private val first=LocalDate.of(2031,6,1)
    private val trip=DriveSyncTrip(id,"Fixture",first,first.plusDays(6),"City",1,null,"EUR","route-a")
    private val endpoint=DriveSyncEndpoint(first,LocalTime.of(9,0),ZoneId.of("Europe/Paris"),ZoneOffset.ofHours(2))
    private val locked=DriveSyncEvent(id,"locked-fixture",endpoint,endpoint.copy(time=LocalTime.of(10,0)),"Confirmed",
        Category.SIGHTSEEING,DriveTripSyncSchema.lightColor(Category.SIGHTSEEING),"City","Place","Notes",
        DriveSyncStatus.CONFIRMED,DriveSyncPrecision.CONFIRMED,"route-a",true,1,"walk",true,false)
    private val alternate=locked.copy(eventUid="other-scenario",scenario="route-b",title="Other scenario",start=endpoint.copy(date=first.plusDays(1)),
        end=endpoint.copy(date=first.plusDays(1),time=LocalTime.of(10,0)))
    private val unlocked=locked.copy(eventUid="unlocked-confirmed",title="Flight",category=Category.TRANSIT,
        colorHex=DriveTripSyncSchema.lightColor(Category.TRANSIT),locked=false,
        start=endpoint.copy(date=first.plusDays(2)),end=endpoint.copy(date=first.plusDays(2),time=LocalTime.of(10,0)))
    private val planned=locked.copy(eventUid="planned-fixture",title="Plan",status=DriveSyncStatus.PLAN,timePrecision=DriveSyncPrecision.PROPOSED,
        locked=false,start=endpoint.copy(date=first.plusDays(3)),end=endpoint.copy(date=first.plusDays(3),time=LocalTime.of(10,0)))
    private val workbookBinding=TripSyncIntegration.Binding(id,"fixture-file",TripSyncIntegration.Format.GOOGLE_SHEETS,"fixture-nonce")
    private val binding=TripCalendarSyncBinding(id,GoogleCalendarConnectionCoordinator.accountKey(account),calendar)
    private val access=TripCalendarAccess(binding,binding,setOf(VUELTY_GOOGLE_CALENDAR_SCOPE))
    private val labels=TripCalendarLabelRead(calendar,"\"labels\"",TripCalendarSyncPlan.labels(id))
    private val event get()=locked.calendarEvent()
    private val remoteId get()=stableVueltyGoogleEventId(id,locked.eventUid)
    private fun open()=Room.databaseBuilder(context,TravelDatabase::class.java,dbName).addMigrations(
        TravelDatabase.MIGRATION_1_2,TravelDatabase.MIGRATION_2_3,TravelDatabase.MIGRATION_3_4,TravelDatabase.MIGRATION_4_5,TravelDatabase.MIGRATION_5_6,TravelDatabase.MIGRATION_6_7,TravelDatabase.MIGRATION_7_8,TravelDatabase.MIGRATION_8_9,TravelDatabase.MIGRATION_9_10,TravelDatabase.MIGRATION_10_11,TravelDatabase.MIGRATION_11_12).build()
    @After fun cleanup(){context.deleteDatabase(dbName)}
    private inline fun <R> TravelDatabase.withFixture(block:(TravelDatabase)->R):R=try { block(this) } finally { close() }
    private fun raw(row:DriveSyncEvent)=EventRow(id,row.eventUid,row.title,row.start.date.toString(),row.start.time.toString(),
        row.end?.time.toString(),row.category.name,row.location,row.notes,row.locked,
        TravelIntervalStorage.encode(TravelInterval(checkNotNull(row.start.resolved()),checkNotNull(row.end?.resolved()))))
    private fun book(rows:List<DriveSyncEvent>)=TripSyncIntegration.Workbook(DriveSyncSnapshot(trip,rows),
        TripSyncExtras.Snapshot(id,trip.startDate,trip.endDate,emptyList(),emptyList(),emptyList()))
    private fun seed(db:TravelDatabase,includeUnlocked:Boolean=false,unknownMeta:Boolean=true){
        val dao=db.travelDao(); val repo=TripRepository(dao)
        val initial=listOf(locked,alternate)+(if(includeUnlocked)listOf(unlocked)else emptyList())
        dao.create(TripRow(id,trip.title,trip.destination,trip.startDate.toString(),trip.endDate.toString(),1,"","EUR","","",false,0),
            initial.map(::raw),emptyList())
        if(unknownMeta)dao.putMeta(MetaRow("fixture-meta","preserve"))
        val before=book(initial);val after=book(initial+planned)
        val anchor=checkNotNull(repo.syncAnchor(id))
        val base=TripSyncIntegration.Base(workbookBinding,before)
        val local=TripSyncIntegration.Local(anchor.trip.revision,before)
        val remote=TripSyncIntegration.Remote(workbookBinding.selectedFileId,workbookBinding.format,"fixture-version",after)
        val approved=checkNotNull(repo.prepareSyncDraftReview(anchor,workbookBinding,base,local,remote))
        assertEquals(TripSyncDraftResult.STAGED,repo.stageReviewedSyncDraft(anchor,workbookBinding,base,local,remote,approved.approvalKey))
        val review=repo.prepareCanonicalSync(id) as TripSyncCanonicalReview.Ready
        assertEquals(TripSyncCanonicalResult.COMMITTED,repo.commitReviewedCanonicalSync(id,review.approvalKey))
        val current=repo.canonicalSync(id) as TripSyncCanonicalRead.Current
        assertEquals(TripSyncProjection.PROJECTED_EVENT,current.projection["EVENT" to locked.eventUid])
        assertEquals(TripSyncCanonical.LOCAL_ONLY,current.state.state)
    }
    private class BindingMemory:GoogleCalendarBindingStore {
        var value:GoogleCalendarBinding?=null
        override fun load()=value
        override fun save(binding:GoogleCalendarBinding){value=binding}
    }
    private val bindingMemory=BindingMemory()
    private val coordinator=GoogleCalendarConnectionCoordinator(bindingMemory)
    private fun connected():VueltyGoogleCalendarSession {
        val fake=GoogleCalendarTransport { request,_ ->
            check(request.uri.path=="/calendar/v3/calendars" || request.uri.path=="/calendar/v3/calendars/"+calendar)
            GoogleCalendarResponse(200,JSONObject().put("id",calendar).put("etag","\"calendar-etag\""))
        }
        val s=VueltyGoogleCalendarSession.fromGoogleConsent(setOf(VUELTY_GOOGLE_CALENDAR_SCOPE),"synthetic-token",fake)
        coordinator.connectAfterApprovalWithReceipt(account,coordinator.choice(account),s){100L}
        return s
    }
    private class Port(var lost:Boolean=false,var mismatch:Boolean=false,var during:()->Unit={}):TripCalendarMutationPort {
        var writes=0;var reads=0;var request:TripCalendarRequestPlan?=null
        override fun exchange(intent:TripCalendarMutationIntent):TripCalendarMutationReply {
            ++writes;request=intent.request;during()
            if(lost)throw IOException("synthetic lost ack")
            return TripCalendarMutationReply(200,intent.remoteId,"\"event-etag\"",intent.remoteId)
        }
        override fun readExact(intent:TripCalendarMutationIntent,get:TripCalendarRequestPlan,maxResponseBytes:Int):TripCalendarEventRead? {
            ++reads
            if(mismatch)return null
            return TripCalendarEventRead.Present(intent.binding.calendarId,intent.remoteId,"\"event-etag\"",intent.remoteId,
                false,false,false,true,intent.request.body-"id")
        }
    }
    private fun apply(store:TripCalendarMutationStore,port:Port,row:TripCalendarSyncEvent=event,
        observed:TripCalendarEventRead=TripCalendarEventRead.Absent(calendar,stableVueltyGoogleEventId(id,row.eventUid)),
        prior:TripCalendarEventReceipt?=null,selected:TripCalendarSyncEvent?=row):TripCalendarMutationResult {
        val own=checkNotNull(bindingMemory.load())
        return TripCalendarReceiptMutation.apply(own,own,access,"route-a",row,selected,
            TripCalendarMergeDecision(row,prior?.etag,protectedApproved=true,baseEvent=prior?.base),observed,labels,store,port)
    }
    @Test fun confirmedMirrorReceiptReopensAndDoesNotAlterCanonicalOrLegacy() {
        lateinit var saved:TripCalendarEventReceipt
        lateinit var priorProjection:Map<String,Any>
        open().withFixture { db ->
            seed(db);val dao=db.travelDao();val before=checkNotNull(dao.readSyncAnchor(id));val state=dao.syncCanonicalState(id)
            val session=connected();val store=RoomTripCalendarMutationStore(db,coordinator,account,session);val port=Port()
            assertEquals(event,store.snapshot(binding,remoteId).current)
            assertEquals(TripCalendarMutationResult.REVIEW,apply(store,port,selected=null))
            assertEquals(TripCalendarMutationResult.REVIEW,apply(store,port,alternate.calendarEvent()))
            assertEquals(0,port.writes)
            assertEquals(TripCalendarMutationResult.SAVED,apply(store,port))
            saved=checkNotNull(store.snapshot(binding,remoteId).receipt)
            priorProjection=checkNotNull(port.request).body-"id"
            assertEquals(1,port.writes);assertEquals(1,port.reads)
            assertEquals(before,dao.readSyncAnchor(id));assertEquals(state,dao.syncCanonicalState(id))
            assertEquals(raw(locked),dao.event(id,locked.eventUid));session.disconnect()
        }
        open().withFixture { db ->
            val session=connected();val store=RoomTripCalendarMutationStore(db,coordinator,account,session)
            assertEquals(saved,store.snapshot(binding,remoteId).receipt)
            val remote=TripCalendarEventRead.Present(calendar,remoteId,saved.etag,remoteId,false,false,false,true,priorProjection)
            val port=Port()
            assertEquals(TripCalendarMutationResult.NO_CHANGE,apply(store,port,observed=remote,prior=saved))
            assertEquals(0,port.writes)
            assertNull(RoomTripCalendarMutationStore(db,coordinator,"other@example.invalid",session).snapshot(binding,remoteId).current)
            session.disconnect()
        }
    }
    @Test fun unresolvedLostAckSurvivesReopenAndNeverResends() {
        open().withFixture { db ->
            seed(db);val session=connected();val store=RoomTripCalendarMutationStore(db,coordinator,account,session)
            val port=Port(lost=true,mismatch=true)
            assertEquals(TripCalendarMutationResult.PENDING,apply(store,port));assertEquals(1,port.writes)
            assertTrue(store.snapshot(binding,remoteId).pending);session.disconnect()
        }
        open().withFixture { db ->
            val session=connected();val store=RoomTripCalendarMutationStore(db,coordinator,account,session);val port=Port()
            assertTrue(store.snapshot(binding,remoteId).pending)
            assertEquals(TripCalendarMutationResult.PENDING,apply(store,port));assertEquals(0,port.writes)
            session.disconnect()
        }
    }
    @Test fun changedLocalRevisionDuringWireRetainsPendingEvenAfterExactReadback() {
        open().withFixture { db ->
            seed(db);val dao=db.travelDao();val session=connected();val store=RoomTripCalendarMutationStore(db,coordinator,account,session)
            val port=Port(during={ val t=checkNotNull(dao.trip(id));dao.updateTrip(t.copy(revision=t.revision+1)) })
            assertEquals(TripCalendarMutationResult.PENDING,apply(store,port));assertEquals(1,port.writes)
            assertNull(store.snapshot(binding,remoteId).receipt);assertTrue(store.snapshot(binding,remoteId).pending)
            assertNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,remoteId)?.pendingKey)
            assertEquals(TripSyncCanonicalRead.Stale,dao.readCanonicalSync(id));session.disconnect()
        }
    }
    private val v4Tables=listOf("trips","events","stays","metadata","trip_sync_journal","trip_sync_draft_rows","trip_sync_canonical","trip_sync_canonical_rows")
    // The original v2 fixture DDL followed by the exact old v2→3 and v3→4 SQL. No v5 table is created or dropped.
    private fun createV4FromSynthetic(source:androidx.sqlite.db.SupportSQLiteDatabase){
        context.openOrCreateDatabase(dbName,0,null).use { old ->
            old.setForeignKeyConstraintsEnabled(true)
            old.execSQL("CREATE TABLE trips (id TEXT NOT NULL PRIMARY KEY,title TEXT NOT NULL,destinations TEXT NOT NULL,start TEXT NOT NULL,end TEXT NOT NULL,travelers INTEGER NOT NULL,budget TEXT NOT NULL,currency TEXT NOT NULL,interests TEXT NOT NULL,pace TEXT NOT NULL,demo INTEGER NOT NULL,revision INTEGER NOT NULL)")
            old.execSQL("CREATE TABLE events (tripId TEXT NOT NULL,id TEXT NOT NULL,title TEXT NOT NULL,date TEXT NOT NULL,start TEXT NOT NULL,end TEXT,category TEXT NOT NULL,location TEXT NOT NULL,notes TEXT NOT NULL,locked INTEGER NOT NULL,travelTiming TEXT,PRIMARY KEY(tripId,id),FOREIGN KEY(tripId) REFERENCES trips(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
            old.execSQL("CREATE INDEX index_events_tripId ON events(tripId)")
            old.execSQL("CREATE TABLE stays (tripId TEXT NOT NULL,id TEXT NOT NULL,name TEXT NOT NULL,checkIn TEXT NOT NULL,checkOut TEXT NOT NULL,address TEXT NOT NULL,reference TEXT NOT NULL,PRIMARY KEY(tripId,id),FOREIGN KEY(tripId) REFERENCES trips(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
            old.execSQL("CREATE INDEX index_stays_tripId ON stays(tripId)")
            old.execSQL("CREATE TABLE metadata (`key` TEXT NOT NULL PRIMARY KEY,value TEXT NOT NULL)")
            old.execSQL("CREATE TABLE IF NOT EXISTS trip_sync_journal (tripId TEXT NOT NULL PRIMARY KEY, selectedFileId TEXT NOT NULL, format TEXT NOT NULL, selectionNonce TEXT NOT NULL, reviewKey TEXT NOT NULL, anchorHash TEXT NOT NULL, sourceRevision INTEGER NOT NULL, reservedRevision INTEGER NOT NULL, remoteVersion TEXT NOT NULL, localFingerprint TEXT NOT NULL, remoteFingerprint TEXT NOT NULL, baseFingerprint TEXT NOT NULL, mergedFingerprint TEXT NOT NULL, payloadHash TEXT NOT NULL, needsLocalWrite INTEGER NOT NULL, needsRemoteWrite INTEGER NOT NULL, state TEXT NOT NULL, FOREIGN KEY(tripId) REFERENCES trips(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
            old.execSQL("CREATE TABLE IF NOT EXISTS trip_sync_draft_rows (tripId TEXT NOT NULL, section TEXT NOT NULL, rowUid TEXT NOT NULL, cells TEXT NOT NULL, PRIMARY KEY(tripId,section,rowUid), FOREIGN KEY(tripId) REFERENCES trip_sync_journal(tripId) ON UPDATE NO ACTION ON DELETE CASCADE)")
            old.execSQL("ALTER TABLE trip_sync_journal ADD COLUMN priorCanonicalKey TEXT")
            old.execSQL("ALTER TABLE trip_sync_journal ADD COLUMN canonicalLocalPayloadHash TEXT")
            old.execSQL("CREATE TABLE IF NOT EXISTS trip_sync_canonical (tripId TEXT NOT NULL PRIMARY KEY, selectedFileId TEXT NOT NULL, format TEXT NOT NULL, selectionNonce TEXT NOT NULL, sourceReviewKey TEXT NOT NULL, localCommitKey TEXT NOT NULL, sourceRevision INTEGER NOT NULL, committedRevision INTEGER NOT NULL, anchorHash TEXT NOT NULL, payloadHash TEXT NOT NULL, projectionHash TEXT NOT NULL, metadataFingerprint TEXT NOT NULL, remoteVersion TEXT NOT NULL, needsRemoteWrite INTEGER NOT NULL, state TEXT NOT NULL, FOREIGN KEY(tripId) REFERENCES trips(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
            old.execSQL("CREATE TABLE IF NOT EXISTS trip_sync_canonical_rows (tripId TEXT NOT NULL, section TEXT NOT NULL, rowUid TEXT NOT NULL, cells TEXT NOT NULL, projection TEXT NOT NULL, legacyAnchorHash TEXT, PRIMARY KEY(tripId,section,rowUid), FOREIGN KEY(tripId) REFERENCES trip_sync_canonical(tripId) ON UPDATE NO ACTION ON DELETE CASCADE)")
            for(table in v4Tables)source.query("SELECT * FROM "+table).use { cursor ->
                while(cursor.moveToNext()){
                    val values=android.content.ContentValues()
                    for(i in 0 until cursor.columnCount){
                        val key=cursor.getColumnName(i)
                        when(cursor.getType(i)){
                            android.database.Cursor.FIELD_TYPE_NULL -> values.putNull(key)
                            android.database.Cursor.FIELD_TYPE_INTEGER -> values.put(key,cursor.getLong(i))
                            android.database.Cursor.FIELD_TYPE_FLOAT -> values.put(key,cursor.getDouble(i))
                            android.database.Cursor.FIELD_TYPE_STRING -> values.put(key,cursor.getString(i))
                            android.database.Cursor.FIELD_TYPE_BLOB -> values.put(key,cursor.getBlob(i))
                            else -> error("Unexpected fixture cell")
                        }
                    }
                    check(old.insertOrThrow(table,null,values)>=0)
                }
            }
            old.version=4
        }
    }
    private fun v4Evidence(db:androidx.sqlite.db.SupportSQLiteDatabase):Map<String,List<List<String?>>> = v4Tables.associateWith { table ->
        db.query("SELECT * FROM "+table).use { cursor ->
            buildList { while(cursor.moveToNext())add((0 until cursor.columnCount).map { i ->if(cursor.isNull(i))null else cursor.getString(i) }) }
                .sortedBy { TripSyncPersistence.digest(it) }
        }
    }
    @Test fun migration4to5PreservesEveryExistingRowAndCanonicalFingerprint() {
        lateinit var before:TripSyncAnchor;lateinit var state:TripSyncCanonicalState;lateinit var rows:List<TripSyncCanonicalRow>
        lateinit var evidence:Map<String,List<List<String?>>>
        Room.inMemoryDatabaseBuilder(context,TravelDatabase::class.java).build().withFixture { db ->
            seed(db);val dao=db.travelDao();before=checkNotNull(dao.readSyncAnchor(id));state=checkNotNull(dao.syncCanonicalState(id));rows=dao.syncCanonicalRows(id)
            evidence=v4Evidence(db.openHelper.readableDatabase)
            createV4FromSynthetic(db.openHelper.readableDatabase)
        }
        open().withFixture { db ->
            val dao=db.travelDao();assertEquals(before,dao.readSyncAnchor(id));assertEquals(state,dao.syncCanonicalState(id));assertEquals(rows,dao.syncCanonicalRows(id))
            assertEquals(evidence,v4Evidence(db.openHelper.readableDatabase));assertEquals("preserve",dao.meta("fixture-meta"));assertNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,remoteId))
            assertNull(dao.retiredCalendarMutationScope(retiredCalendarScope(id,binding.accountKey,calendar,remoteId)))
            assertTrue(dao.readCanonicalSync(id) is TripSyncCanonicalRead.Current)
        }
    }
    @Test fun localDeleteScrubsJournalButDigestPreventsSameTripReimportReplay() {
        open().withFixture { db ->
            seed(db);val dao=db.travelDao();val session=connected();val store=RoomTripCalendarMutationStore(db,coordinator,account,session)
            val lost=Port(lost=true,mismatch=true);assertEquals(TripCalendarMutationResult.PENDING,apply(store,lost));assertEquals(1,lost.writes)
            assertEquals(1,dao.deleteTrip(id));assertNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,remoteId))
            val digest=retiredCalendarScope(id,binding.accountKey,calendar,remoteId);assertEquals(digest,dao.retiredCalendarMutationScope(digest))
            assertFalse(digest.contains(calendar));assertFalse(digest.contains(id));session.disconnect()
        }
        open().withFixture { db ->
            seed(db);val session=connected();val store=RoomTripCalendarMutationStore(db,coordinator,account,session);val retry=Port()
            assertTrue(store.snapshot(binding,remoteId).pending);assertNull(store.snapshot(binding,remoteId).receipt)
            assertEquals(TripCalendarMutationResult.PENDING,apply(store,retry));assertEquals(0,retry.writes);session.disconnect()
        }
    }
    @Test fun exactReserveRejectsTamperedRequestAndStaleLocalRowBeforeWire() {
        open().withFixture { db ->
            seed(db);val dao=db.travelDao();val session=connected();val store=RoomTripCalendarMutationStore(db,coordinator,account,session)
            val snapshot=store.snapshot(binding,remoteId);val own=checkNotNull(snapshot.ownership)
            val plan=TripCalendarSyncPlan.planEvent(access,"route-a",event,TripCalendarMergeDecision(event,null,protectedApproved=true),
                TripCalendarEventRead.Absent(calendar,remoteId),labels) as TripCalendarPlan.Request
            val intent=TripCalendarMutationIntent(binding,event,remoteId,null,plan.request,own,access,"route-a")
            assertFalse(store.reserve(intent.copy(request=plan.request.copy(path="/wrong")),snapshot))
            assertFalse(store.reserve(intent.copy(request=plan.request.copy(body=plan.request.body+("description" to "wrong"))),snapshot))
            assertNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,remoteId))
            val trip=checkNotNull(dao.trip(id));dao.updateTrip(trip.copy(revision=trip.revision+1))
            assertFalse(store.reserve(intent,snapshot));assertNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,remoteId));session.disconnect()
        }
    }

    private inner class MirrorWireFixture(targetEventUid:String):GoogleCalendarTransport {
        private val targetRemoteId=stableVueltyGoogleEventId(id,targetEventUid)
        var labelsPresent=true;var mismatch=false;var lost=false
        val calls=mutableListOf<GoogleCalendarRequest>()
        private var remote:JSONObject?=null
        private var labelProperties=JSONObject()
        override fun exchange(request:GoogleCalendarRequest,token:String):GoogleCalendarResponse {
            assertEquals("synthetic-token",token);calls+=request
            val path=request.uri.path;val calendarPath="/calendar/v3/calendars/"+calendar
            val eventPath=calendarPath+"/events"
            fun ok(body:JSONObject)=GoogleCalendarResponse(200,body)
            if(request.method==GoogleCalendarMethod.POST && path=="/calendar/v3/calendars") {
                assertTrue(request.freshMirror)
                labelProperties=checkNotNull(request.body).getJSONObject("labelProperties")
                assertEquals(6,labelProperties.getJSONArray("eventLabels").length())
                return ok(JSONObject().put("id",calendar))
            }
            if(request.method==GoogleCalendarMethod.GET && path==calendarPath) {
                val body=JSONObject().put("id",calendar).put("etag","\"calendar-etag\"")
                if(request.uri.query.contains("labelProperties")) {
                    assertTrue(request.freshMirror)
                    if(labelsPresent)body.put("labelProperties",labelProperties)
                }
                return ok(body)
            }
            if(request.method==GoogleCalendarMethod.GET && path==eventPath+"/"+targetRemoteId) {
                assertTrue(request.freshMirror);assertFalse(request.uri.query.contains("eventLabelVersion"))
                return remote?.let { original ->
                    val body=JSONObject(original.toString());if(mismatch)body.put("summary","Wrong event")
                    ok(body)
                } ?: GoogleCalendarResponse(404,JSONObject())
            }
            if(request.method==GoogleCalendarMethod.POST && path==eventPath) {
                assertTrue(request.freshMirror);assertEquals("eventLabelVersion=1&sendUpdates=none",request.uri.query)
                assertEquals(targetRemoteId,checkNotNull(request.body).getString("id"))
                val body=JSONObject(request.body.toString()).put("etag","\"event-etag\"").put("eventType","default")
                check(remote==null);remote=body
                if(lost)throw IOException("synthetic lost acknowledgement")
                return ok(JSONObject(body.toString()))
            }
            error("Unexpected provider request: "+request.method+" "+path)
        }
        fun connected():VueltyGoogleCalendarSession {
            val session=VueltyGoogleCalendarSession.fromGoogleConsent(setOf(VUELTY_GOOGLE_CALENDAR_SCOPE),"synthetic-token",this)
            coordinator.connectAfterApprovalWithReceipt(account,coordinator.choice(account),session){100L}
            return session
        }
        fun eventWrites()=calls.count { it.method==GoogleCalendarMethod.POST && it.uri.path.endsWith("/events") }
        fun eventReads()=calls.count { it.method==GoogleCalendarMethod.GET && it.uri.path.endsWith("/events/"+targetRemoteId) }
    }
    private fun choices(db:TravelDatabase,session:VueltyGoogleCalendarSession):TripCalendarCreateChoices.Available {
        val revision=checkNotNull(db.travelDao().trip(id)).revision
        return RoomTripCalendarCreateRuntime(db,coordinator,account,session)
            .reviewChoices(binding,revision,checkNotNull(bindingMemory.load())) as TripCalendarCreateChoices.Available
    }
    private fun approved(db:TravelDatabase,session:VueltyGoogleCalendarSession,row:TripCalendarSyncEvent=event):TripCalendarCreateApproval =
        checkNotNull(choices(db,session).rows.single { it.event==row }.approval)
    @Test fun concreteMirrorLostAckExactReadbackAndReopenDoNotDuplicate() {
        val wire=MirrorWireFixture(locked.eventUid).apply{lost=true}
        lateinit var approval:TripCalendarCreateApproval
        open().withFixture { db ->
            seed(db);val anchor=db.travelDao().readSyncAnchor(id);val session=wire.connected();approval=approved(db,session)
            assertEquals(TripCalendarMutationResult.SAVED,RoomTripCalendarCreateRuntime(db,coordinator,account,session).createAfterApproval(approval))
            val receipt=checkNotNull(RoomTripCalendarMutationStore(db,coordinator,account,session).snapshot(binding,remoteId).receipt)
            assertEquals("\"event-etag\"",receipt.etag);assertEquals(event,receipt.base)
            assertEquals(1,wire.eventWrites());assertEquals(2,wire.eventReads())
            assertEquals(anchor,db.travelDao().readSyncAnchor(id));session.disconnect()
        }
        open().withFixture { db ->
            val session=wire.connected()
            assertEquals(TripCalendarMutationResult.NO_CHANGE,RoomTripCalendarCreateRuntime(db,coordinator,account,session).createAfterApproval(approval))
            assertEquals(1,wire.eventWrites());session.disconnect()
        }
        assertEquals(1,wire.calls.count{it.method==GoogleCalendarMethod.POST&&it.uri.path=="/calendar/v3/calendars"})
    }
    @Test fun concreteMirrorMissingLabelsAndMismatchedReadbackFailClosed() {
        val wire=MirrorWireFixture(locked.eventUid).apply{labelsPresent=false}
        lateinit var approval:TripCalendarCreateApproval
        open().withFixture { db ->
            seed(db);val session=wire.connected();val runtime=RoomTripCalendarCreateRuntime(db,coordinator,account,session)
            approval=approved(db,session)
            assertEquals(TripCalendarMutationResult.REVIEW,runtime.createAfterApproval(approval))
            assertEquals(0,wire.eventReads());assertEquals(0,wire.eventWrites())
            wire.labelsPresent=true;wire.mismatch=true
            assertEquals(TripCalendarMutationResult.PENDING,runtime.createAfterApproval(approval))
            assertEquals(1,wire.eventWrites());assertEquals(TripCalendarMutationResult.PENDING,runtime.createAfterApproval(approval))
            assertEquals(1,wire.eventWrites());session.disconnect()
        }
        open().withFixture { db ->
            val session=wire.connected()
            assertEquals(TripCalendarMutationResult.PENDING,RoomTripCalendarCreateRuntime(db,coordinator,account,session).createAfterApproval(approval))
            assertEquals(1,wire.eventWrites());session.disconnect()
        }
    }

    @Test fun explicitChoiceAcceptsConfirmedUnlockedWithoutChangingLockOrSendingOtherRows() {
        val wire=MirrorWireFixture(unlocked.eventUid);val row=unlocked.calendarEvent()
        open().withFixture { db ->
            seed(db,includeUnlocked=true);val dao=db.travelDao();val session=wire.connected()
            val runtime=RoomTripCalendarCreateRuntime(db,coordinator,account,session)
            val before=checkNotNull(dao.readSyncAnchor(id));val beforeWire=wire.calls.size
            val selection=choices(db,session)
            assertEquals(setOf(locked.eventUid,unlocked.eventUid),selection.rows.map{it.event.eventUid}.toSet())
            assertTrue(selection.rows.all{it.state==TripCalendarCreateChoiceState.READY});assertEquals(beforeWire,wire.calls.size)
            val approval=checkNotNull(selection.rows.single{it.event==row}.approval)
            assertEquals(TripCalendarMutationResult.REVIEW,runtime.createAfterApproval(approval.copy(localRevisionKey="0".repeat(64))))
            assertEquals(beforeWire,wire.calls.size)
            assertEquals(TripCalendarMutationResult.SAVED,runtime.createAfterApproval(approval))
            assertEquals(before,dao.readSyncAnchor(id));assertEquals(raw(unlocked),dao.event(id,unlocked.eventUid));assertFalse(checkNotNull(dao.event(id,unlocked.eventUid)).locked)
            val post=wire.calls.single{it.method==GoogleCalendarMethod.POST&&it.uri.path.endsWith("/events")}
            assertEquals("false",checkNotNull(post.body).getJSONObject("extendedProperties").getJSONObject("private").getString("vueltyLocked"))
            val renewed=choices(db,session).rows.single{it.event==row}
            assertEquals(TripCalendarCreateChoiceState.ALREADY_ADDED,renewed.state);assertNull(renewed.approval)
            assertEquals(1,wire.eventWrites());session.disconnect()
        }
    }
    @Test fun actualWorkspaceRevisionChangeAfterExplicitChoicePreventsProviderReadOrWrite() {
        val wire=MirrorWireFixture(unlocked.eventUid)
        open().withFixture { db ->
            seed(db,includeUnlocked=true);val dao=db.travelDao();val session=wire.connected()
            val runtime=RoomTripCalendarCreateRuntime(db,coordinator,account,session)
            val approval=approved(db,session,unlocked.calendarEvent());val beforeWire=wire.calls.size
            val previous=checkNotNull(dao.trip(id));dao.updateTrip(previous.copy(revision=previous.revision+1))
            assertEquals(TripCalendarCreateChoices.Unavailable,runtime.reviewChoices(binding,previous.revision,checkNotNull(bindingMemory.load())))
            assertEquals(TripCalendarMutationResult.REVIEW,runtime.createAfterApproval(approval))
            assertEquals(beforeWire,wire.calls.size);assertEquals(0,wire.eventWrites());assertEquals(0,wire.eventReads());session.disconnect()
        }
    }

    private fun inboundRequest(syncToken:String?,pageToken:String?=null)=
        (TripCalendarSyncPlan.listChanges(access,syncToken,pageToken) as TripCalendarPlan.Request).request
    private fun inboundRemote(etag:String="\"event-etag\"",title:String=event.title)=
        TripCalendarEventRead.Present(calendar,remoteId,etag,remoteId,false,false,false,true,
            (checkNotNull(TripCalendarSyncPlan.confirmedMirrorCreateRequest(binding,event)).body-"id")+
                ("summary" to title))

    @Test fun inboundCursorStagesOnlyOwnedReceiptAfterAllPagesAndSurvivesReopen(){
        lateinit var saved:TripCalendarInboundCheckpointRow
        lateinit var anchor:TripSyncAnchor
        lateinit var receipt:TripCalendarJournalRow
        open().withFixture { db->
            seed(db);val dao=db.travelDao();val session=connected()
            val store=RoomTripCalendarMutationStore(db,coordinator,account,session)
            assertEquals(TripCalendarMutationResult.SAVED,apply(store,Port()))
            anchor=checkNotNull(dao.readSyncAnchor(id));receipt=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,remoteId))
            val journal=RoomTripCalendarInboundJournal(db,coordinator,account,session)
            val lease=checkNotNull(journal.begin(binding))
            val changed=inboundRemote("\"new-tag\"","Changed by Google")
            val unknown=changed.copy(eventId="ordinary-native-id",marker=null)
            val canceled=changed.copy(etag=null,marker=null,cancelled=true,projectedFields=emptyMap())
            val cancellation=TripCalendarInboundProjection.sweep(access,null,
                listOf(TripCalendarInboundPage.Data(inboundRequest(null),calendar,listOf(canceled),null,"ignored")),
                listOf(receipt)) as TripCalendarInboundProjection.Result.Complete
            assertEquals(TripCalendarInboundNoticeKind.CANCELLED,cancellation.notices.single().kind)
            assertNull(cancellation.notices.single().observedProjectionHash)
            val wrong=TripCalendarInboundProjection.sweep(access,null,
                listOf(TripCalendarInboundPage.Data(inboundRequest(null),calendar,listOf(changed.copy(marker="foreign")),null,"ignored")),
                listOf(receipt)) as TripCalendarInboundProjection.Result.Complete
            assertEquals(TripCalendarInboundNoticeKind.IDENTITY_CONFLICT,wrong.notices.single().kind)
            val first=TripCalendarInboundPage.Data(inboundRequest(null),calendar,listOf(changed),"page-2",null)
            val last=TripCalendarInboundPage.Data(inboundRequest(null,"page-2"),calendar,listOf(unknown),null,"sync-new")
            assertEquals(TripCalendarInboundStage.INVALID,journal.stage(lease,listOf(first)))
            assertNull(dao.calendarInboundCheckpoint(id,binding.accountKey,calendar))
            assertEquals(TripCalendarInboundStage.INVALID,journal.stage(lease,listOf(first,last.copy(events=listOf(changed)))))
            assertEquals(TripCalendarInboundStage.STAGED,journal.stage(lease,listOf(first,last)))
            saved=checkNotNull(dao.calendarInboundCheckpoint(id,binding.accountKey,calendar))
            assertEquals("sync-new",saved.cursor);assertEquals(1L,saved.generation)
            val notices=org.json.JSONArray(checkNotNull(saved.stagedNotices))
            assertEquals(1,notices.length()); val notice=notices.getJSONArray(0)
            assertEquals(listOf(event.eventUid,remoteId,"CHANGED","\"new-tag\""),
                (0..3).map{notice.getString(it)})
            assertTrue(Regex("[0-9a-f]{64}").matches(notice.getString(4)))
            assertFalse(checkNotNull(saved.stagedNotices).contains("Changed by Google"))
            assertEquals(anchor,dao.readSyncAnchor(id));assertEquals(receipt,dao.calendarMutationJournal(id,binding.accountKey,calendar,remoteId))
            assertEquals(raw(locked),dao.event(id,locked.eventUid))
            assertEquals(TripCalendarInboundStage.STALE,journal.stage(lease,listOf(first,last)))
            session.disconnect()
        }
        open().withFixture { db->
            val dao=db.travelDao();val session=connected()
            assertEquals(saved,dao.calendarInboundCheckpoint(id,binding.accountKey,calendar))
            val journal=RoomTripCalendarInboundJournal(db,coordinator,account,session)
            val pending=checkNotNull(journal.pending(binding))
            assertFalse(pending.staleLocal);assertEquals(saved.generation,pending.generation)
            assertEquals(TripCalendarInboundNoticeKind.CHANGED,pending.notices.single().kind)
            assertNull(journal.begin(binding))
            val wrongAccount=RoomTripCalendarInboundJournal(db,coordinator,"other@example.invalid",session)
            assertNull(wrongAccount.begin(binding));assertNull(wrongAccount.pending(binding))
            assertEquals(anchor,dao.readSyncAnchor(id));assertEquals(receipt,dao.calendarMutationJournal(id,binding.accountKey,calendar,remoteId))
            assertEquals(1,dao.deleteTrip(id));assertNull(dao.calendarInboundCheckpoint(id,binding.accountKey,calendar))
            session.disconnect()
        }
    }

    @Test fun inboundGoneRequiresCompleteFullReconcileAndNeverInfersDeletion(){
        open().withFixture { db->
            seed(db,true);val dao=db.travelDao();val session=connected()
            val store=RoomTripCalendarMutationStore(db,coordinator,account,session)
            assertEquals(TripCalendarMutationResult.SAVED,apply(store,Port()))
            val before=checkNotNull(dao.readSyncAnchor(id))
            val receipt=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,remoteId))
            val journal=RoomTripCalendarInboundJournal(db,coordinator,account,session)
            val first=checkNotNull(journal.begin(binding))
            // Exact linked v2 digest is unchanged by the standalone native v3 path.
            assertEquals(TripSyncPersistence.digest(listOf("calendar-inbound-receipt-set/2",receipt.tripId,
                receipt.accountKey,receipt.calendarId,receipt.remoteId,receipt.eventUid,receipt.receiptCells,
                receipt.remoteEtag,receipt.pendingKey,receipt.pendingPlanIntent)),first.receiptKey)
            val initial=TripCalendarInboundPage.Data(inboundRequest(null),calendar,listOf(inboundRemote()),null,"sync-1")
            assertEquals(TripCalendarInboundStage.ADVANCED,journal.stage(first,listOf(initial)))
            val lease=checkNotNull(journal.begin(binding));val saved=checkNotNull(lease.checkpoint)
            val corrupt=saved.copy(cursor="",receiptKey="0".repeat(64))
            assertEquals(1,dao.updateCalendarInboundCheckpoint(corrupt))
            assertNull(journal.begin(binding))
            val forged=lease.copy(checkpoint=corrupt,initialCursor=null)
            val forgedFull=TripCalendarInboundPage.Data(inboundRequest(null),calendar,emptyList(),null,"forged")
            assertEquals(TripCalendarInboundStage.BLOCKED,journal.stage(forged,listOf(forgedFull)))
            assertEquals(corrupt,dao.calendarInboundCheckpoint(id,binding.accountKey,calendar))
            assertEquals(1,dao.updateCalendarInboundCheckpoint(saved))
            val gone=TripCalendarInboundPage.Gone(inboundRequest("sync-1"))
            assertEquals(TripCalendarInboundStage.RESET_REQUIRED,journal.stage(lease,listOf(gone)))
            assertEquals(saved,dao.calendarInboundCheckpoint(id,binding.accountKey,calendar))
            val partial=TripCalendarInboundPage.Data(inboundRequest(null),calendar,emptyList(),"page-2",null)
            assertEquals(TripCalendarInboundStage.INVALID,journal.stage(lease,listOf(gone),listOf(partial)))
            assertEquals(saved,dao.calendarInboundCheckpoint(id,binding.accountKey,calendar))
            val full=TripCalendarInboundPage.Data(inboundRequest(null),calendar,emptyList(),null,"sync-2")
            assertEquals(TripCalendarInboundStage.ADVANCED,journal.stage(lease,listOf(gone),listOf(full)))
            val after=checkNotNull(dao.calendarInboundCheckpoint(id,binding.accountKey,calendar))
            assertEquals(2L,after.generation);assertEquals("sync-2",after.cursor);assertNull(after.stagedNotices)
            assertEquals(before,dao.readSyncAnchor(id));assertEquals(receipt,dao.calendarMutationJournal(id,binding.accountKey,calendar,remoteId))
            assertEquals(raw(locked),dao.event(id,locked.eventUid))
            assertEquals(TripCalendarMutationResult.SAVED,apply(store,Port(),row=unlocked.calendarEvent()))
            val rebound=checkNotNull(journal.begin(binding))
            assertNull(rebound.initialCursor);assertEquals(after,rebound.checkpoint)
            val wrongIncremental=TripCalendarInboundPage.Data(inboundRequest("sync-2"),calendar,emptyList(),null,"sync-wrong")
            assertEquals(TripCalendarInboundStage.INVALID,journal.stage(rebound,listOf(wrongIncremental)))
            assertEquals(after,dao.calendarInboundCheckpoint(id,binding.accountKey,calendar))
            val fullNew=TripCalendarInboundPage.Data(inboundRequest(null),calendar,emptyList(),null,"sync-rebound")
            assertEquals(TripCalendarInboundStage.ADVANCED,journal.stage(rebound,listOf(fullNew)))
            val afterRebound=checkNotNull(dao.calendarInboundCheckpoint(id,binding.accountKey,calendar))
            assertEquals("sync-rebound",afterRebound.cursor);assertNotEquals(after.receiptKey,afterRebound.receiptKey)
            val stale=checkNotNull(journal.begin(binding));val tripRow=checkNotNull(dao.trip(id))
            dao.updateTrip(tripRow.copy(revision=tripRow.revision+1))
            val changed=TripCalendarInboundPage.Data(inboundRequest("sync-rebound"),calendar,
                listOf(inboundRemote("\"new-tag\"")),null,"sync-3")
            assertEquals(TripCalendarInboundStage.STALE,journal.stage(stale,listOf(changed)))
            assertEquals(afterRebound,dao.calendarInboundCheckpoint(id,binding.accountKey,calendar))
            session.disconnect()
        }
    }

    @Test fun inboundMigration5to6PreservesReceiptAndCanonicalAndStartsEmpty(){
        lateinit var receipt:TripCalendarJournalRow
        lateinit var evidence:Map<String,List<List<String?>>>
        lateinit var anchor:TripSyncAnchor
        val retired=retiredCalendarScope(id,binding.accountKey,calendar,"synthetic-old-id")
        Room.inMemoryDatabaseBuilder(context,TravelDatabase::class.java).build().withFixture { db->
            seed(db);val dao=db.travelDao();val session=connected()
            val store=RoomTripCalendarMutationStore(db,coordinator,account,session)
            assertEquals(TripCalendarMutationResult.SAVED,apply(store,Port()))
            receipt=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,remoteId))
            anchor=checkNotNull(dao.readSyncAnchor(id));evidence=v4Evidence(db.openHelper.readableDatabase)
            createV4FromSynthetic(db.openHelper.readableDatabase)
            // Reconstruct real legacy v5 from the exact v4 fixture plus old migration DDL, not by dropping v6.
            context.openOrCreateDatabase(dbName,0,null).use { old->
                old.setForeignKeyConstraintsEnabled(true)
                old.execSQL("CREATE TABLE IF NOT EXISTS trip_calendar_event_journal (tripId TEXT NOT NULL, accountKey TEXT NOT NULL, calendarId TEXT NOT NULL, remoteId TEXT NOT NULL, eventUid TEXT NOT NULL, receiptCells TEXT, remoteEtag TEXT, pendingKey TEXT, PRIMARY KEY(tripId,accountKey,calendarId,remoteId), FOREIGN KEY(tripId) REFERENCES trips(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                old.execSQL("CREATE TABLE IF NOT EXISTS trip_calendar_retired_scope (digest TEXT NOT NULL PRIMARY KEY)")
                old.execSQL("INSERT INTO trip_calendar_event_journal(tripId,accountKey,calendarId,remoteId,eventUid,receiptCells,remoteEtag,pendingKey) VALUES(?,?,?,?,?,?,?,?)",
                    arrayOf(receipt.tripId,receipt.accountKey,receipt.calendarId,receipt.remoteId,receipt.eventUid,receipt.receiptCells,receipt.remoteEtag,receipt.pendingKey))
                old.execSQL("INSERT INTO trip_calendar_retired_scope(digest) VALUES(?)",arrayOf(retired))
                old.version=5
            }
            session.disconnect()
        }
        open().withFixture { db->
            val dao=db.travelDao()
            assertEquals(evidence,v4Evidence(db.openHelper.readableDatabase));assertEquals(anchor,dao.readSyncAnchor(id))
            assertEquals(receipt,dao.calendarMutationJournal(id,binding.accountKey,calendar,remoteId))
            assertEquals(retired,dao.retiredCalendarMutationScope(retired))
            assertNull(dao.calendarInboundCheckpoint(id,binding.accountKey,calendar))
            assertTrue(dao.readCanonicalSync(id) is TripSyncCanonicalRead.Current)
        }
    }

    private inner class InboundWireFixture:GoogleCalendarTransport {
        val calls=mutableListOf<GoogleCalendarRequest>()
        var answer:(GoogleCalendarRequest)->GoogleCalendarResponse={error("Unexpected read")}
        override fun exchange(request:GoogleCalendarRequest,token:String):GoogleCalendarResponse{
            assertEquals("synthetic-token",token)
            if(request.uri.path=="/calendar/v3/calendars"||request.uri.path=="/calendar/v3/calendars/"+calendar)
                return GoogleCalendarResponse(200,JSONObject().put("id",calendar).put("etag","\"calendar-etag\""))
            calls+=request
            assertEquals(GoogleCalendarMethod.GET,request.method);assertNull(request.body)
            assertTrue(request.freshMirror);assertNotNull(request.deadlineNanos)
            assertEquals("www.googleapis.com",request.uri.host)
            return answer(request)
        }
        fun connected():VueltyGoogleCalendarSession{
            val s=VueltyGoogleCalendarSession.fromGoogleConsent(setOf(VUELTY_GOOGLE_CALENDAR_SCOPE),"synthetic-token",this)
            coordinator.connectAfterApprovalWithReceipt(account,coordinator.choice(account),s){100L}
            return s
        }
    }
    private fun inboundMeta(uid:String,etag:String?="\"event-etag\"",status:String="confirmed"):JSONObject =
        JSONObject().put("id",uid).put("status",status).apply{etag?.let{put("etag",it)}}
    private fun inboundResponse(rows:List<JSONObject>,page:String?=null,sync:String?=null)=
        GoogleCalendarResponse(200,JSONObject().put("items",org.json.JSONArray(rows)).apply{
            page?.let{put("nextPageToken",it)};sync?.let{put("nextSyncToken",it)}
        })
    private fun inboundDetail(etag:String,title:String="Changed title")=
        GoogleCalendarResponse(200,JSONObject(checkNotNull(TripCalendarSyncPlan.confirmedMirrorCreateRequest(binding,event)).body)
            .put("etag",etag).put("summary",title).put("eventType","default"))
    @Test fun inboundTransportUsesMetadataAndOnlyChangedOwnedDetailsThenRecoversPendingAfterReopen(){
        val wire=InboundWireFixture()
        val eventPath="/calendar/v3/calendars/"+calendar+"/events"
        open().withFixture{db->
            seed(db);val dao=db.travelDao();val before=dao.readSyncAnchor(id);val session=wire.connected()
            assertEquals(TripCalendarMutationResult.SAVED,apply(RoomTripCalendarMutationStore(db,coordinator,account,session),Port()))
            val owner=checkNotNull(bindingMemory.load());val revision=checkNotNull(dao.trip(id)).revision
            val runtime=RoomTripCalendarInboundRuntime(db,coordinator,account,session)
            wire.answer={r->
                assertEquals(eventPath,r.uri.path)
                assertTrue(r.uri.query.contains("fields=items(id,etag,status),nextPageToken,nextSyncToken"))
                assertFalse(r.uri.query.contains("summary"));assertFalse(r.uri.query.contains("syncToken="))
                inboundResponse(listOf(inboundMeta(remoteId),inboundMeta("ordinary-native")),sync="sync-1")
            }
            assertEquals(TripCalendarInboundRefresh.Unavailable,runtime.refreshAfterApproval(binding,revision,owner,false))
            assertEquals(TripCalendarInboundRefresh.Unavailable,runtime.refreshAfterApproval(binding,revision,owner,true){false})
            assertEquals(TripCalendarInboundRefresh.Unavailable,runtime.refreshAfterApproval(binding,revision+1,owner,true))
            assertTrue(wire.calls.isEmpty())
            val normalAnswer=wire.answer;var active=true
            wire.answer={active=false;inboundResponse(listOf(inboundMeta(remoteId,"\"new-tag\"")),sync="discard-cancelled")}
            assertEquals(TripCalendarInboundRefresh.Unavailable,runtime.refreshAfterApproval(binding,revision,owner,true){active})
            assertEquals(1,wire.calls.size);assertNull(dao.calendarInboundCheckpoint(id,binding.accountKey,calendar))
            wire.calls.clear();wire.answer=normalAnswer
            assertEquals(TripCalendarInboundRefresh.Unchanged,runtime.refreshAfterApproval(binding,revision,owner,true))
            assertEquals(1,wire.calls.size)
            wire.answer={r->
                if(r.uri.path==eventPath){
                    when {
                        r.uri.query.contains("syncToken=sync-1")->GoogleCalendarResponse(410)
                        r.uri.query.contains("pageToken=page-2")->inboundResponse(listOf(inboundMeta("other-native")),sync="sync-2")
                        else->inboundResponse(listOf(inboundMeta(remoteId,"\"new-tag\"")),page="page-2")
                    }
                }else{
                    assertEquals(eventPath+"/"+remoteId,r.uri.path)
                    assertTrue(r.uri.query.contains("maxAttendees=1"))
                    assertTrue(r.uri.query.contains("attendees(self,responseStatus)"))
                    inboundDetail("\"new-tag\"")
                }
            }
            val result=runtime.refreshAfterApproval(binding,revision,owner,true) as TripCalendarInboundRefresh.Notices
            assertEquals(TripCalendarInboundNoticeKind.CHANGED,result.pending.notices.single().kind)
            assertEquals(2L,result.pending.generation);assertEquals(5,wire.calls.size)
            assertEquals(1,wire.calls.count{it.uri.path==eventPath+"/"+remoteId})
            val saved=checkNotNull(dao.calendarInboundCheckpoint(id,binding.accountKey,calendar))
            assertEquals("sync-2",saved.cursor);assertFalse(checkNotNull(saved.stagedNotices).contains("Changed title"))
            assertEquals(before,dao.readSyncAnchor(id))
            session.disconnect()
        }
        open().withFixture{db->
            val session=wire.connected();val dao=db.travelDao();val revision=checkNotNull(dao.trip(id)).revision
            wire.answer={error("Pending review must not fetch")}
            val result=RoomTripCalendarInboundRuntime(db,coordinator,account,session)
                .refreshAfterApproval(binding,revision,checkNotNull(bindingMemory.load()),true) as TripCalendarInboundRefresh.Notices
            assertEquals(2L,result.pending.generation);assertEquals(5,wire.calls.size)
            session.disconnect()
        }
    }
    @Test fun inboundTransportMismatchedDetailAndRepeatedMetadataCannotAdvanceAndCancellationNeedsReview(){
        val wire=InboundWireFixture()
        val eventPath="/calendar/v3/calendars/"+calendar+"/events"
        open().withFixture{db->
            seed(db);val dao=db.travelDao();val session=wire.connected()
            assertEquals(TripCalendarMutationResult.SAVED,apply(RoomTripCalendarMutationStore(db,coordinator,account,session),Port()))
            val owner=checkNotNull(bindingMemory.load());val revision=checkNotNull(dao.trip(id)).revision
            val runtime=RoomTripCalendarInboundRuntime(db,coordinator,account,session)
            wire.answer={r->if(r.uri.path==eventPath)
                inboundResponse(listOf(inboundMeta(remoteId,"\"new-tag\"")),sync="discard")
                else inboundDetail("\"later-tag\"")}
            assertEquals(TripCalendarInboundRefresh.Unavailable,runtime.refreshAfterApproval(binding,revision,owner,true))
            assertNull(dao.calendarInboundCheckpoint(id,binding.accountKey,calendar))
            wire.answer={r->
                assertEquals(eventPath,r.uri.path)
                if(r.uri.query.contains("pageToken=page-2"))inboundResponse(listOf(inboundMeta("ordinary-native")),sync="discard2")
                else inboundResponse(listOf(inboundMeta("ordinary-native")),page="page-2")
            }
            assertEquals(TripCalendarInboundRefresh.Unavailable,runtime.refreshAfterApproval(binding,revision,owner,true))
            assertNull(dao.calendarInboundCheckpoint(id,binding.accountKey,calendar))
            wire.answer={r->
                assertEquals(eventPath,r.uri.path)
                inboundResponse(listOf(inboundMeta(remoteId,null,"cancelled")),sync="real")
            }
            val result=runtime.refreshAfterApproval(binding,revision,owner,true) as TripCalendarInboundRefresh.Notices
            assertEquals(TripCalendarInboundNoticeKind.CANCELLED,result.pending.notices.single().kind)
            assertEquals(1L,result.pending.generation);assertEquals(raw(locked),dao.event(id,locked.eventUid))
            assertEquals(5,wire.calls.size);assertEquals(1,wire.calls.count{it.uri.path==eventPath+"/"+remoteId})
            session.disconnect()
        }
    }

    private val planRemoteId get()=stableVueltyGoogleEventId(id,planned.eventUid)
    private fun changedPlan(db:TravelDatabase,title:String):DriveSyncEvent {
        val repo=TripRepository(db.travelDao())
        val context=checkNotNull(repo.canonicalContinuation(id))
        val old=context.base.core.events.single{it.eventUid==planned.eventUid}
        val next=old.copy(title=title,revision=old.revision+1)
        val after=context.base.copy(core=context.base.core.copy(events=context.base.core.events.map{
            if(it.eventUid==old.eventUid)next else it}))
        val anchor=checkNotNull(repo.syncAnchor(id))
        val base=TripSyncIntegration.Base(workbookBinding,context.base)
        val local=TripSyncIntegration.Local(anchor.trip.revision,context.local)
        val remote=TripSyncIntegration.Remote(workbookBinding.selectedFileId,workbookBinding.format,"plan-edit-"+next.revision,after)
        val approved=checkNotNull(repo.prepareSyncDraftReview(anchor,workbookBinding,base,local,remote))
        assertEquals(TripSyncDraftResult.STAGED,repo.stageReviewedSyncDraft(anchor,workbookBinding,base,local,remote,approved.approvalKey))
        val review=repo.prepareCanonicalSync(id) as TripSyncCanonicalReview.Ready
        assertEquals(TripSyncCanonicalResult.COMMITTED,repo.commitReviewedCanonicalSync(id,review.approvalKey))
        val current=repo.canonicalSync(id) as TripSyncCanonicalRead.Current
        assertEquals(TripSyncCanonical.LOCAL_ONLY,current.state.state)
        assertEquals(TripSyncProjection.PROJECTED_EVENT,current.projection["EVENT" to next.eventUid])
        assertEquals(next,current.workbook.core.events.single{it.eventUid==next.eventUid})
        return next
    }
    private inner class PlanWireFixture(targetUid:String=planned.eventUid):GoogleCalendarTransport {
        private val targetRemoteId=stableVueltyGoogleEventId(id,targetUid)
        var remote:JSONObject?=null;var conflict=false;var lost=false;var duringPatch:()->Unit={};var afterEventRead:()->Unit={};var beforeEventPost:()->Unit={}
        val writes=mutableListOf<GoogleCalendarRequest>();var eventReads=0;var exchanges=0
        override fun exchange(request:GoogleCalendarRequest,token:String):GoogleCalendarResponse{
            exchanges++
            assertEquals("synthetic-token",token)
            val path=request.uri.path;val base="/calendar/v3/calendars/"+calendar;val directory=base+"/events"
            if(request.method==GoogleCalendarMethod.POST&&path=="/calendar/v3/calendars")
                return GoogleCalendarResponse(200,JSONObject().put("id",calendar))
            if(request.method==GoogleCalendarMethod.GET&&path==base){
                return GoogleCalendarResponse(200,JSONObject().put("id",calendar).put("etag","\"calendar-etag\"")
                    .put("labelProperties",JSONObject().put("eventLabels",org.json.JSONArray(TripCalendarSyncPlan.calendarCategoryLabels().map{JSONObject(it.json())}))))
            }
            if(request.method==GoogleCalendarMethod.GET&&path==directory+"/"+targetRemoteId){
                eventReads++;assertNull(request.ifMatch)
                val response=remote?.let{GoogleCalendarResponse(200,JSONObject(it.toString()))}?:GoogleCalendarResponse(404)
                afterEventRead()
                return response
            }
            assertTrue(request.freshMirror)
            assertEquals("eventLabelVersion=1&sendUpdates=none",request.uri.query)
            val body=checkNotNull(request.body)
            assertEquals("tentative",body.getString("status"))
            writes+=request
            when(request.method){
                GoogleCalendarMethod.POST->{
                    assertEquals(directory,path);assertNull(request.ifMatch);assertNull(remote)
                    assertEquals(targetRemoteId,body.getString("id"))
                    beforeEventPost()
                }
                GoogleCalendarMethod.PATCH->{
                    assertEquals(directory+"/"+targetRemoteId,path);assertFalse(body.has("id"))
                    assertEquals(checkNotNull(remote).getString("etag"),request.ifMatch)
                    if(conflict)return GoogleCalendarResponse(412)
                }
                else->error("Unexpected plan request")
            }
            val next=JSONObject(body.toString()).put("id",targetRemoteId).put("eventType","default")
                .put("etag","\"plan-"+writes.size+"\"")
            remote=next
            if(request.method==GoogleCalendarMethod.PATCH)duringPatch()
            if(lost&&request.method==GoogleCalendarMethod.PATCH)throw IOException("synthetic lost acknowledgement")
            return GoogleCalendarResponse(200,JSONObject(next.toString()))
        }
        fun connected():VueltyGoogleCalendarSession{
            val s=VueltyGoogleCalendarSession.fromGoogleConsent(setOf(VUELTY_GOOGLE_CALENDAR_SCOPE),"synthetic-token",this)
            coordinator.connectAfterApprovalWithReceipt(account,coordinator.choice(account),s){100L}
            return s
        }
    }
    @Test fun ordinaryPlanCreatesTentativeThenConditionalPatchAndLostAckReadbackExactlyOnce(){
        // Android's actual HTTPS implementation must support PATCH without reflection or a network call.
        val socket=java.net.URL("https://www.googleapis.com/").openConnection() as javax.net.ssl.HttpsURLConnection
        try{socket.requestMethod="PATCH";assertEquals("PATCH",socket.requestMethod)}finally{socket.disconnect()}
        val wire=PlanWireFixture()
        open().withFixture{db->
            seed(db,unknownMeta=false);val dao=db.travelDao();val session=wire.connected()
            val runtime=RoomTripCalendarCreateRuntime(db,coordinator,account,session)
            val approval=approved(db,session,planned.calendarEvent())
            assertNull(approval.previous)
            assertEquals(TripCalendarMutationResult.REVIEW,runtime.createAfterApproval(approval){false})
            assertTrue(wire.writes.isEmpty());assertEquals(0,wire.eventReads)
            assertEquals(TripCalendarMutationResult.SAVED,runtime.createAfterApproval(approval))
            val store=RoomTripCalendarMutationStore(db,coordinator,account,session)
            val prior=checkNotNull(store.snapshot(binding,planRemoteId).receipt)
            assertEquals("PLAN",prior.base.status);assertEquals("\"plan-1\"",prior.etag)
            val changed=changedPlan(db,"Ordinary changed plan")
            val selection=choices(db,session).rows.single{it.event.eventUid==planned.eventUid}
            assertEquals(TripCalendarCreateChoiceState.UPDATE_READY,selection.state)
            val update=checkNotNull(selection.approval);assertEquals(prior,update.previous);assertEquals(changed.calendarEvent(),update.event)
            val before=dao.readSyncAnchor(id)
            val original=JSONObject(checkNotNull(wire.remote).toString())
            wire.remote=JSONObject(original.toString()).put("etag","\"foreign-edit\"")
            assertEquals(TripCalendarMutationResult.CONFLICT,runtime.createAfterApproval(update))
            assertEquals(1,wire.writes.size);assertFalse(store.snapshot(binding,planRemoteId).pending)
            wire.remote=original;wire.lost=true
            assertEquals(TripCalendarMutationResult.SAVED,runtime.createAfterApproval(update))
            assertEquals(listOf(GoogleCalendarMethod.POST,GoogleCalendarMethod.PATCH),wire.writes.map{it.method})
            assertEquals(prior.etag,wire.writes.last().ifMatch)
            val after=checkNotNull(store.snapshot(binding,planRemoteId).receipt)
            assertEquals("\"plan-2\"",after.etag);assertEquals(changed.calendarEvent(),after.base)
            assertNull(store.pendingPlanForReview(binding,planRemoteId))
            assertEquals(before,dao.readSyncAnchor(id));assertEquals(raw(locked),dao.event(id,locked.eventUid))
            val journal=RoomTripCalendarInboundJournal(db,coordinator,account,session);val lease=checkNotNull(journal.begin(binding))
            assertEquals(after.base,journal.readLeaseReceipts(lease,checkNotNull(dao.trip(id)).revision)?.get(planRemoteId)?.base)
            session.disconnect()
        }
    }
    @Test fun ordinaryPlanConditionalConflictRetainsPriorAndTypedIntentAcrossReopenNeverResends(){
        val wire=PlanWireFixture()
        lateinit var prior:TripCalendarEventReceipt
        lateinit var intended:TripCalendarSyncEvent
        lateinit var update:TripCalendarCreateApproval
        open().withFixture{db->
            seed(db,unknownMeta=false);val dao=db.travelDao();val session=wire.connected()
            val runtime=RoomTripCalendarCreateRuntime(db,coordinator,account,session)
            assertEquals(TripCalendarMutationResult.SAVED,runtime.createAfterApproval(approved(db,session,planned.calendarEvent())))
            val store=RoomTripCalendarMutationStore(db,coordinator,account,session)
            prior=checkNotNull(store.snapshot(binding,planRemoteId).receipt)
            intended=changedPlan(db,"Review this plan").calendarEvent()
            update=approved(db,session,intended)
            assertEquals(prior,update.previous);wire.conflict=true
            assertEquals(TripCalendarMutationResult.CONFLICT,runtime.createAfterApproval(update))
            assertEquals(2,wire.writes.size)
            val stored=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,planRemoteId))
            assertEquals(prior.etag,stored.remoteEtag);assertNotNull(stored.receiptCells);assertNotNull(stored.pendingPlanIntent)
            assertEquals(prior,store.snapshot(binding,planRemoteId).receipt)
            val pending=checkNotNull(store.pendingPlanForReview(binding,planRemoteId))
            assertEquals(intended,pending.first.event);assertEquals(update.localRevisionKey,pending.first.localRevisionKey)
            assertEquals(prior,pending.second);assertEquals(TripCalendarMutationResult.PENDING,runtime.createAfterApproval(update))
            assertEquals(2,wire.writes.size)
            assertNull(RoomTripCalendarInboundJournal(db,coordinator,account,session).begin(binding))
            session.disconnect()
        }
        open().withFixture{db->
            val session=wire.connected();val store=RoomTripCalendarMutationStore(db,coordinator,account,session)
            val pending=checkNotNull(store.pendingPlanForReview(binding,planRemoteId))
            assertEquals(intended,pending.first.event);assertEquals(prior,pending.second)
            assertEquals(TripCalendarCreateChoiceState.WAITING,choices(db,session).rows.single{it.event.eventUid==planned.eventUid}.state)
            assertEquals(TripCalendarMutationResult.PENDING,RoomTripCalendarCreateRuntime(db,coordinator,account,session).createAfterApproval(update))
            assertEquals(2,wire.writes.size)
            assertNull(RoomTripCalendarMutationStore(db,coordinator,"other@example.invalid",session).pendingPlanForReview(binding,planRemoteId))
            val dao=db.travelDao();val row=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,planRemoteId))
            assertEquals(1,dao.updateCalendarMutationJournal(row.copy(pendingPlanIntent="malformed")))
            assertNull(store.pendingPlanForReview(binding,planRemoteId));assertTrue(store.snapshot(binding,planRemoteId).pending)
            assertEquals(TripCalendarMutationResult.PENDING,RoomTripCalendarCreateRuntime(db,coordinator,account,session).createAfterApproval(update))
            assertEquals(2,wire.writes.size);session.disconnect()
        }
    }
    @Test fun ordinaryPlanNeverEnablesProtectedUnselectedCandidateOrConfirmedDowngrade(){
        open().withFixture{db->
            seed(db);val session=connected()
            assertFalse(choices(db,session).rows.any{it.event.eventUid==planned.eventUid})
            val plan=planned.calendarEvent();val id=stableVueltyGoogleEventId(binding.tripUid,plan.eventUid)
            val previous=TripCalendarEventReceipt(binding,unlocked.calendarEvent(),
                stableVueltyGoogleEventId(binding.tripUid,unlocked.eventUid),"\"prior\"")
            assertNull(TripCalendarSyncPlan.ordinaryPlanRequest(binding,unlocked.calendarEvent().copy(status="PLAN",revision=2),previous,"route-a"))
            for(invalid in listOf(plan.copy(locked=true),plan.copy(status="CANDIDATE"),plan.copy(status="CONDITIONAL"),
                plan.copy(timePrecision="CANDIDATE"),plan.copy(includeDefault=false),plan.copy(scenario="route-b"),
                plan.copy(eventUid="gcal-import"),plan.copy(deleted=true)))
                assertNull(TripCalendarSyncPlan.ordinaryPlanRequest(binding,invalid,null,"route-a"))
            assertNull(TripCalendarSyncPlan.ordinaryPlanRequest(binding,plan,TripCalendarEventReceipt(binding,plan,id,"\"prior\""),"route-a"))
            session.disconnect()
        }
    }

    @Test fun ordinaryPlanLocalRevisionChangesDuringPatchKeepsIntentAndPriorReceipt(){
        val wire=PlanWireFixture()
        open().withFixture{db->
            seed(db,unknownMeta=false);val dao=db.travelDao();val session=wire.connected()
            val runtime=RoomTripCalendarCreateRuntime(db,coordinator,account,session)
            assertEquals(TripCalendarMutationResult.SAVED,runtime.createAfterApproval(approved(db,session,planned.calendarEvent())))
            val store=RoomTripCalendarMutationStore(db,coordinator,account,session)
            val prior=checkNotNull(store.snapshot(binding,planRemoteId).receipt)
            val intended=changedPlan(db,"Revision conflict").calendarEvent()
            val update=approved(db,session,intended)
            wire.duringPatch={val local=checkNotNull(dao.trip(id));dao.updateTrip(local.copy(revision=local.revision+1))}
            assertEquals(TripCalendarMutationResult.PENDING,runtime.createAfterApproval(update))
            val durable=checkNotNull(store.pendingPlanForReview(binding,planRemoteId))
            assertEquals(prior,durable.second);assertEquals(intended,durable.first.event)
            assertEquals(2,wire.writes.size);assertEquals(TripSyncCanonicalRead.Stale,dao.readCanonicalSync(id))
            assertEquals(TripCalendarMutationResult.PENDING,runtime.createAfterApproval(update))
            assertEquals(2,wire.writes.size);session.disconnect()
        }
    }

    @Test fun ordinaryPlanCancelledAfterPatchKeepsIntentWithoutFollowupRead(){
        val wire=PlanWireFixture()
        open().withFixture{db->
            seed(db,unknownMeta=false);val session=wire.connected()
            val runtime=RoomTripCalendarCreateRuntime(db,coordinator,account,session)
            assertEquals(TripCalendarMutationResult.SAVED,runtime.createAfterApproval(approved(db,session,planned.calendarEvent())))
            val store=RoomTripCalendarMutationStore(db,coordinator,account,session)
            val prior=checkNotNull(store.snapshot(binding,planRemoteId).receipt)
            val intended=changedPlan(db,"Cancelled review").calendarEvent();val update=approved(db,session,intended)
            var active=true;wire.duringPatch={active=false}
            val reads=wire.eventReads
            assertEquals(TripCalendarMutationResult.PENDING,runtime.createAfterApproval(update){active})
            assertEquals(reads+1,wire.eventReads);assertEquals(2,wire.writes.size)
            val pending=checkNotNull(store.pendingPlanForReview(binding,planRemoteId))
            assertEquals(prior,pending.second);assertEquals(intended,pending.first.event)
            assertEquals(TripCalendarMutationResult.PENDING,runtime.createAfterApproval(update))
            assertEquals(reads+1,wire.eventReads);assertEquals(2,wire.writes.size)
            session.disconnect()
        }
    }

    @Test fun explicitPlanRecoveryAfterReopenChecksOnlyExactGetAndNeverResends(){
        val wire=PlanWireFixture()
        lateinit var prior:TripCalendarEventReceipt
        lateinit var desired:TripCalendarSyncEvent
        open().withFixture{db->
            seed(db,unknownMeta=false);val session=wire.connected()
            val runtime=RoomTripCalendarCreateRuntime(db,coordinator,account,session)
            assertEquals(TripCalendarMutationResult.SAVED,runtime.createAfterApproval(approved(db,session,planned.calendarEvent())))
            val store=RoomTripCalendarMutationStore(db,coordinator,account,session)
            prior=checkNotNull(store.snapshot(binding,planRemoteId).receipt)
            desired=changedPlan(db,"Recover acknowledged plan").calendarEvent()
            var active=true;wire.duringPatch={active=false}
            assertEquals(TripCalendarMutationResult.PENDING,runtime.createAfterApproval(approved(db,session,desired)){active})
            assertEquals(2,wire.writes.size)
            assertEquals(prior,checkNotNull(store.pendingPlanForReview(binding,planRemoteId)).second)
            session.disconnect()
        }
        open().withFixture{db->
            val session=wire.connected();val runtime=RoomTripCalendarCreateRuntime(db,coordinator,account,session)
            val store=RoomTripCalendarMutationStore(db,coordinator,account,session)
            val choice=choices(db,session).rows.single{it.event==desired}
            assertEquals(TripCalendarCreateChoiceState.WAITING,choice.state)
            val recovery=checkNotNull(choice.approval);assertNotNull(recovery.recoveryKey);assertEquals(prior,recovery.previous)
            val before=checkNotNull(db.travelDao().readSyncAnchor(id))
            val remote=JSONObject(checkNotNull(wire.remote).toString())
            val reads=wire.eventReads
            assertEquals(TripCalendarMutationResult.REVIEW,runtime.createAfterApproval(recovery.copy(recoveryKey="0".repeat(64))))
            assertEquals(TripCalendarMutationResult.REVIEW,runtime.createAfterApproval(recovery){false})
            assertEquals(reads,wire.eventReads)
            wire.remote=null
            assertEquals(TripCalendarMutationResult.PENDING,runtime.createAfterApproval(recovery))
            wire.remote=JSONObject(remote.toString()).put("etag",prior.etag)
            assertEquals(TripCalendarMutationResult.PENDING,runtime.createAfterApproval(recovery))
            wire.remote=JSONObject(remote.toString()).put("summary","Different remote")
            assertEquals(TripCalendarMutationResult.PENDING,runtime.createAfterApproval(recovery))
            assertEquals(prior,checkNotNull(store.pendingPlanForReview(binding,planRemoteId)).second)
            wire.remote=remote
            assertEquals(TripCalendarMutationResult.SAVED,runtime.createAfterApproval(recovery))
            assertEquals(reads+4,wire.eventReads);assertEquals(2,wire.writes.size)
            assertNull(store.pendingPlanForReview(binding,planRemoteId))
            assertEquals(desired,checkNotNull(store.snapshot(binding,planRemoteId).receipt).base)
            assertEquals(TripCalendarMutationResult.REVIEW,runtime.createAfterApproval(recovery))
            assertEquals(reads+4,wire.eventReads);assertEquals(2,wire.writes.size);assertEquals(before,db.travelDao().readSyncAnchor(id))
            session.disconnect()
        }
    }

    @Test fun pendingPlanWithChangedLinkedWorkbookCannotCheckOrResend(){
        val wire=PlanWireFixture()
        open().withFixture{db->
            seed(db,unknownMeta=false);val dao=db.travelDao();val session=wire.connected()
            val runtime=RoomTripCalendarCreateRuntime(db,coordinator,account,session)
            assertEquals(TripCalendarMutationResult.SAVED,runtime.createAfterApproval(approved(db,session,planned.calendarEvent())))
            val intended=changedPlan(db,"Pending while local edit").calendarEvent()
            wire.conflict=true
            assertEquals(TripCalendarMutationResult.CONFLICT,runtime.createAfterApproval(approved(db,session,intended)))
            val recovery=checkNotNull(choices(db,session).rows.single{it.event==intended}.approval)
            val store=RoomTripCalendarMutationStore(db,coordinator,account,session)
            val prior=checkNotNull(store.pendingPlanForReview(binding,planRemoteId))
            val trip=checkNotNull(dao.trip(id));dao.updateTrip(trip.copy(revision=trip.revision+1))
            val reads=wire.eventReads
            assertEquals(TripCalendarCreateChoices.WorkbookPending,runtime.reviewChoices(binding,trip.revision+1,checkNotNull(bindingMemory.load())))
            assertEquals(TripCalendarMutationResult.REVIEW,runtime.createAfterApproval(recovery))
            assertEquals(reads,wire.eventReads);assertEquals(2,wire.writes.size)
            assertEquals(prior,store.pendingPlanForReview(binding,planRemoteId));session.disconnect()
        }
    }

    private fun nativeTrip(db:TravelDatabase,start:LocalDate=first,end:LocalDate=first.plusDays(6)){
        db.travelDao().create(TripRow(id,trip.title,trip.destination,start.toString(),end.toString(),1,"","EUR","","",false,0),emptyList(),emptyList())
    }
    private fun manuallyCreateNative(repo:TripRepository,event:Event){
        val before=repo.workspace(id).calendar
        assertTrue(repo.persistManualNativePlanCreation(id,event,before.revision,
            CalendarSnapshot(before.revision+1,before.events+event),emptySet()))
    }
    private fun resolveNativeTiming(repo:TripRepository,event:Event,zone:ZoneId=ZoneId.of("Europe/Paris")){
        val before=repo.workspace(id).calendar.revision
        assertTrue(repo.setConfirmedDayZone(id,event.date,before,zone.id))
        val revision=repo.workspace(id).calendar.revision
        val ready=repo.nativePlanTimingReview(id,event,revision) as NativePlanTimingReview.Ready
        assertTrue(repo.saveNativePlanTiming(ready,ready.startOffsets.single(),ready.endOffsets.single()))
    }
    @Test fun standaloneManualNativePlanCreatesThenDirectLocalEditPatchesAndReopens(){
        val event=Event(title="Native manual plan",date=first.plusDays(3),start=LocalTime.of(9,0),
            end=LocalTime.of(10,0),category=Category.SIGHTSEEING)
        val wire=PlanWireFixture(event.id);val nativeId=stableVueltyGoogleEventId(id,event.id)
        lateinit var origin:TripCalendarNativeOrigin;lateinit var receipt:TripCalendarEventReceipt
        open().withFixture{db->
            nativeTrip(db);val dao=db.travelDao();val repo=TripRepository(dao)
            manuallyCreateNative(repo,event)
            origin=checkNotNull(dao.nativeCalendarOrigin(id,event.id))
            assertNull(dao.syncJournal(id));assertNull(dao.syncCanonicalState(id))
            assertEquals(NativePlanTimingReview.NeedsZone,repo.nativePlanTimingReview(id,event,repo.workspace(id).calendar.revision))
            val session=wire.connected();val runtime=RoomTripCalendarCreateRuntime(db,coordinator,account,session)
            assertTrue(choices(db,session).rows.isEmpty())
            resolveNativeTiming(repo,event)
            val selection=choices(db,session).rows.single()
            assertEquals("PLAN",selection.event.status);assertEquals("ALL",selection.event.scenario)
            val approval=checkNotNull(selection.approval)
            assertEquals(TripCalendarMutationResult.SAVED,runtime.createAfterApproval(approval))
            val journal=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,nativeId))
            assertEquals("NATIVE:"+origin.generation,journal.sourceMode)
            val revision=repo.workspace(id).calendar.revision
            val changed=event.copy(title="Native direct edit")
            assertTrue(repo.persistManualClockEdit(id,event.id,CalendarSnapshot(revision+1,listOf(changed)),emptySet()))
            val next=choices(db,session).rows.single()
            assertEquals(TripCalendarCreateChoiceState.UPDATE_READY,next.state)
            assertEquals(TripCalendarMutationResult.SAVED,runtime.createAfterApproval(checkNotNull(next.approval)))
            assertEquals(listOf(GoogleCalendarMethod.POST,GoogleCalendarMethod.PATCH),wire.writes.map{it.method})
            assertEquals(journal.remoteEtag,wire.writes.last().ifMatch)
            val store=RoomTripCalendarMutationStore(db,coordinator,account,session)
            receipt=checkNotNull(store.snapshot(binding,nativeId).receipt)
            assertEquals(changed.title,receipt.base.title)
            assertNull(dao.syncJournal(id));assertNull(dao.syncCanonicalState(id))
            val current=checkNotNull(dao.trip(id));assertEquals(1,dao.advance(id,current.revision,current.revision+1))
            assertEquals(TripCalendarCreateChoiceState.ALREADY_ADDED,choices(db,session).rows.single().state)
            assertEquals(2,wire.writes.size);session.disconnect()
        }
        open().withFixture{db->
            val dao=db.travelDao();val session=wire.connected()
            assertEquals(origin,dao.nativeCalendarOrigin(id,event.id))
            assertEquals(receipt,RoomTripCalendarMutationStore(db,coordinator,account,session).snapshot(binding,nativeId).receipt)
            assertEquals(TripCalendarCreateChoiceState.ALREADY_ADDED,choices(db,session).rows.single().state)
            assertEquals(2,wire.writes.size);session.disconnect()
        }
    }

    @Test fun nativeOriginAndExplicitOverlapOffsetsRejectLegacyAndWrongRevision(){
        val date=LocalDate.of(2031,10,26)
        val event=Event(title="Manual overlap",date=date,start=LocalTime.of(2,15),end=LocalTime.of(2,45),category=Category.FOOD)
        open().withFixture{db->
            val gapDate=LocalDate.of(2031,3,30)
            nativeTrip(db,gapDate,date.plusDays(2));val dao=db.travelDao();val repo=TripRepository(dao)
            val legacy=event.copy(id=UUID.randomUUID().toString(),title="Legacy unknown",date=date.plusDays(1))
            assertTrue(repo.persist(id,CalendarSnapshot(1,listOf(legacy)),emptySet()))
            assertNull(dao.nativeCalendarOrigin(id,legacy.id))
            assertEquals(NativePlanTimingReview.Unavailable,repo.nativePlanTimingReview(id,legacy,1))
            manuallyCreateNative(repo,event)
            assertEquals(NativePlanTimingReview.NeedsZone,repo.nativePlanTimingReview(id,event,2))
            assertTrue(repo.setConfirmedDayZone(id,date,2,"Europe/Paris"))
            val ready=repo.nativePlanTimingReview(id,event,3) as NativePlanTimingReview.Ready
            val plus1=ZoneOffset.ofHours(1);val plus2=ZoneOffset.ofHours(2)
            assertEquals(setOf(plus1,plus2),ready.startOffsets.toSet());assertEquals(setOf(plus1,plus2),ready.endOffsets.toSet())
            assertFalse(repo.saveNativePlanTiming(ready,plus1,plus2))
            assertFalse(repo.saveNativePlanTiming(ready,ZoneOffset.UTC,plus1))
            assertEquals(3L,repo.workspace(id).calendar.revision)
            assertTrue(repo.saveNativePlanTiming(ready,plus2,plus1))
            assertFalse(repo.saveNativePlanTiming(ready,plus2,plus1))
            val session=PlanWireFixture(event.id).connected()
            assertEquals(listOf(event.id),choices(db,session).rows.map{it.event.eventUid})
            val origin=checkNotNull(dao.nativeCalendarOrigin(id,event.id))
            val lockedEvent=Event(title="Locked manual event",date=date.plusDays(2),start=LocalTime.of(9,0),
                end=LocalTime.of(10,0),category=Category.SIGHTSEEING,locked=true)
            manuallyCreateNative(repo,lockedEvent)
            assertNull(dao.nativeCalendarOrigin(id,lockedEvent.id))
            assertEquals(NativePlanTimingReview.Unavailable,repo.nativePlanTimingReview(id,lockedEvent,repo.workspace(id).calendar.revision))
            val gap=Event(title="Manual DST gap",date=gapDate,start=LocalTime.of(2,15),end=LocalTime.of(3,45),category=Category.SIGHTSEEING)
            manuallyCreateNative(repo,gap)
            val gapRevision=repo.workspace(id).calendar.revision
            assertTrue(repo.setConfirmedDayZone(id,gapDate,gapRevision,"Europe/Paris"))
            assertNotNull(dao.nativeCalendarOrigin(id,gap.id))
            assertEquals(NativePlanTimingReview.InvalidClock,repo.nativePlanTimingReview(id,gap,repo.workspace(id).calendar.revision))
            assertNull(dao.event(id,gap.id)?.travelTiming)
            assertEquals(listOf(event.id),choices(db,session).rows.map{it.event.eventUid})
            // Known protected metadata blocks even explicitly marked resolved ordinary rows.
            dao.putMeta(MetaRow(originalLocalScheduleKey(id,event.id),EventCompletion.fromPlanned(event).encode()))
            assertTrue(choices(db,session).rows.isEmpty())
            val before=repo.workspace(id).calendar
            assertTrue(repo.persist(id,CalendarSnapshot(before.revision+1,before.events.filterNot{it.id==event.id}),emptySet()))
            assertNull(dao.nativeCalendarOrigin(id,event.id))
            manuallyCreateNative(repo,event)
            assertNotEquals(origin,dao.nativeCalendarOrigin(id,event.id))
            val rereview=repo.nativePlanTimingReview(id,event,repo.workspace(id).calendar.revision) as NativePlanTimingReview.Ready
            assertTrue(repo.saveNativePlanTiming(rereview,plus2,plus1))
            assertEquals(listOf(event.id),choices(db,session).rows.map{it.event.eventUid})
            dao.putMeta(MetaRow("synthetic-unknown-metadata","do-not-interpret"))
            assertTrue(choices(db,session).rows.isEmpty())
            assertEquals(NativePlanTimingReview.Unavailable,repo.nativePlanTimingReview(id,gap,repo.workspace(id).calendar.revision))
            session.disconnect()
        }
    }

    @Test fun standaloneOriginReceiptHoldsAcrossActualWorkbookLinkAndSameUidRecreation(){
        val event=Event(title="Native standalone",date=first.plusDays(3),start=LocalTime.of(9,0),end=LocalTime.of(10,0),
            category=Category.SIGHTSEEING)
        val wire=PlanWireFixture(event.id);val nativeId=stableVueltyGoogleEventId(id,event.id)
        open().withFixture{db->
            nativeTrip(db);val dao=db.travelDao();val repo=TripRepository(dao)
            manuallyCreateNative(repo,event);resolveNativeTiming(repo,event)
            val session=wire.connected();val runtime=RoomTripCalendarCreateRuntime(db,coordinator,account,session)
            assertEquals(TripCalendarMutationResult.SAVED,runtime.createAfterApproval(checkNotNull(choices(db,session).rows.single().approval)))
            val journal=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,nativeId))
            val oldGeneration=checkNotNull(dao.nativeCalendarOrigin(id,event.id))
            val revision=repo.workspace(id).calendar.revision
            assertTrue(repo.persist(id,CalendarSnapshot(revision+1,emptyList()),emptySet()))
            manuallyCreateNative(repo,event);resolveNativeTiming(repo,event)
            assertNotEquals(oldGeneration,dao.nativeCalendarOrigin(id,event.id))
            assertTrue(choices(db,session).rows.isEmpty())
            val store=RoomTripCalendarMutationStore(db,coordinator,account,session)
            assertTrue(store.snapshot(binding,nativeId).pending);assertNull(store.snapshot(binding,nativeId).current)
            val nativeRow=planned.copy(eventUid=event.id,title=event.title,city="",location="",notes="",scenario="ALL",
                timePrecision=DriveSyncPrecision.CONFIRMED,activityType="")
            val before=book(listOf(nativeRow))
            val added=planned.copy(eventUid="linked-new-plan",title="Workbook new plan",
                start=endpoint.copy(date=first.plusDays(4)),end=endpoint.copy(date=first.plusDays(4),time=LocalTime.of(10,0)))
            val anchor=checkNotNull(repo.syncAnchor(id))
            val base=TripSyncIntegration.Base(workbookBinding,before)
            val local=TripSyncIntegration.Local(anchor.trip.revision,before)
            val remote=TripSyncIntegration.Remote(workbookBinding.selectedFileId,workbookBinding.format,"new-link",book(listOf(nativeRow,added)))
            val approved=checkNotNull(repo.prepareSyncDraftReview(anchor,workbookBinding,base,local,remote))
            assertEquals(TripSyncDraftResult.STAGED,repo.stageReviewedSyncDraft(anchor,workbookBinding,base,local,remote,approved.approvalKey))
            assertNull(store.snapshot(binding,nativeId).current)
            val review=repo.prepareCanonicalSync(id) as TripSyncCanonicalReview.Ready
            assertEquals(TripSyncCanonicalResult.COMMITTED,repo.commitReviewedCanonicalSync(id,review.approvalKey))
            assertNull(store.snapshot(binding,nativeId).current)
            assertNull(RoomTripCalendarInboundJournal(db,coordinator,account,session).begin(binding))
            assertEquals(journal,dao.calendarMutationJournal(id,binding.accountKey,calendar,nativeId))
            assertEquals(1,wire.writes.size);session.disconnect()
        }
    }

    @Test fun nativeInboundCursorUsesExactOriginAndHoldsOnRecreationAndStaleLease(){
        val local=Event(title="Native inbound plan",date=first.plusDays(3),start=LocalTime.of(9,0),
            end=LocalTime.of(10,0),category=Category.SIGHTSEEING)
        val wire=PlanWireFixture(local.id);val nativeId=stableVueltyGoogleEventId(id,local.id)
        lateinit var receipt:TripCalendarJournalRow
        lateinit var checkpoint:TripCalendarInboundCheckpointRow
        open().withFixture{db->
            nativeTrip(db);val dao=db.travelDao();val repo=TripRepository(dao)
            manuallyCreateNative(repo,local);resolveNativeTiming(repo,local)
            val session=wire.connected()
            val runtime=RoomTripCalendarCreateRuntime(db,coordinator,account,session)
            assertEquals(TripCalendarMutationResult.SAVED,runtime.createAfterApproval(checkNotNull(choices(db,session).rows.single().approval)))
            receipt=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,nativeId))
            val journal=RoomTripCalendarInboundJournal(db,coordinator,account,session)
            val revision=repo.workspace(id).calendar.revision
            val lease=checkNotNull(journal.begin(binding))
            assertNull(lease.initialCursor)
            val observed=checkNotNull(journal.readLeaseReceipts(lease,revision)).getValue(nativeId)
            val fields=checkNotNull(TripCalendarSyncPlan.receiptMirrorCreateRequest(binding,observed.base)).body-"id"
            val same=TripCalendarEventRead.Present(calendar,nativeId,observed.etag,nativeId,false,false,false,true,fields)
            val initial=TripCalendarInboundPage.Data(inboundRequest(null),calendar,listOf(same),null,"native-sync-1")
            assertEquals(TripCalendarInboundStage.ADVANCED,journal.stage(lease,listOf(initial),workspaceRevision=revision))
            checkpoint=checkNotNull(dao.calendarInboundCheckpoint(id,binding.accountKey,calendar))
            val next=checkNotNull(journal.begin(binding))
            assertEquals("native-sync-1",next.initialCursor)
            val changed=local.copy(title="Native local edit")
            assertTrue(repo.persistManualClockEdit(id,local.id,CalendarSnapshot(revision+1,listOf(changed)),emptySet()))
            val remoteChange=same.copy(etag="\"changed-native\"",projectedFields=fields+("summary" to "Changed in Google"))
            val delta=TripCalendarInboundPage.Data(inboundRequest("native-sync-1"),calendar,listOf(remoteChange),null,"native-sync-2")
            assertEquals(TripCalendarInboundStage.STALE,journal.stage(next,listOf(delta),workspaceRevision=revision))
            assertEquals(checkpoint,dao.calendarInboundCheckpoint(id,binding.accountKey,calendar))
            val fresh=checkNotNull(journal.begin(binding))
            val changedRevision=repo.workspace(id).calendar.revision
            assertEquals(TripCalendarInboundStage.BLOCKED,journal.stage(fresh,listOf(delta),workspaceRevision=changedRevision,continueReview={false}))
            assertEquals(checkpoint,dao.calendarInboundCheckpoint(id,binding.accountKey,calendar))
            assertEquals(TripCalendarInboundStage.STAGED,journal.stage(fresh,listOf(delta),workspaceRevision=changedRevision))
            checkpoint=checkNotNull(dao.calendarInboundCheckpoint(id,binding.accountKey,calendar))
            assertEquals("native-sync-2",checkpoint.cursor);assertEquals("Native local edit",repo.workspace(id).calendar.events.single().title)
            assertFalse(checkNotNull(checkpoint.stagedNotices).contains("Changed in Google"))
            assertEquals(receipt,dao.calendarMutationJournal(id,binding.accountKey,calendar,nativeId))
            session.disconnect()
        }
        open().withFixture{db->
            val dao=db.travelDao();val repo=TripRepository(dao);val session=wire.connected()
            val journal=RoomTripCalendarInboundJournal(db,coordinator,account,session)
            assertEquals(checkpoint,dao.calendarInboundCheckpoint(id,binding.accountKey,calendar))
            assertFalse(checkNotNull(journal.pending(binding)).staleLocal);assertNull(journal.begin(binding))
            val oldOrigin=checkNotNull(dao.nativeCalendarOrigin(id,local.id))
            val revision=repo.workspace(id).calendar.revision
            assertTrue(repo.persist(id,CalendarSnapshot(revision+1,emptyList()),emptySet()))
            manuallyCreateNative(repo,local);resolveNativeTiming(repo,local)
            assertNotEquals(oldOrigin,dao.nativeCalendarOrigin(id,local.id))
            assertTrue(checkNotNull(journal.pending(binding)).staleLocal);assertNull(journal.begin(binding))
            assertEquals(receipt,dao.calendarMutationJournal(id,binding.accountKey,calendar,nativeId))
            assertEquals(1,wire.writes.size);session.disconnect()
        }
    }

    @Test fun foregroundMigration8to9MintsOnlyExplicitTripIncarnationAndCascadesOnSameUidRecreation(){
        lateinit var expected:TripRow
        Room.inMemoryDatabaseBuilder(context,TravelDatabase::class.java).build().withFixture{db->
            nativeTrip(db);expected=checkNotNull(db.travelDao().trip(id))
            createV4FromSynthetic(db.openHelper.readableDatabase)
        }
        context.openOrCreateDatabase(dbName,0,null).use{old->
            old.setForeignKeyConstraintsEnabled(true)
            old.execSQL("CREATE TABLE IF NOT EXISTS trip_calendar_event_journal (tripId TEXT NOT NULL, accountKey TEXT NOT NULL, calendarId TEXT NOT NULL, remoteId TEXT NOT NULL, eventUid TEXT NOT NULL, receiptCells TEXT, remoteEtag TEXT, pendingKey TEXT, PRIMARY KEY(tripId,accountKey,calendarId,remoteId), FOREIGN KEY(tripId) REFERENCES trips(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
            old.execSQL("CREATE TABLE IF NOT EXISTS trip_calendar_retired_scope (digest TEXT NOT NULL PRIMARY KEY)")
            old.execSQL("CREATE TABLE IF NOT EXISTS trip_calendar_inbound_checkpoint (tripId TEXT NOT NULL, accountKey TEXT NOT NULL, calendarId TEXT NOT NULL, cursor TEXT NOT NULL, generation INTEGER NOT NULL, receiptKey TEXT NOT NULL, stagedNotices TEXT, stagedAtLocalKey TEXT, PRIMARY KEY(tripId,accountKey,calendarId), FOREIGN KEY(tripId) REFERENCES trips(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
            old.execSQL("ALTER TABLE trip_calendar_event_journal ADD COLUMN pendingPlanIntent TEXT DEFAULT NULL")
            old.execSQL("ALTER TABLE trip_calendar_event_journal ADD COLUMN sourceMode TEXT DEFAULT NULL")
            old.execSQL("CREATE TABLE IF NOT EXISTS trip_calendar_native_origin (tripId TEXT NOT NULL, eventUid TEXT NOT NULL, generation TEXT NOT NULL, PRIMARY KEY(tripId,eventUid), FOREIGN KEY(tripId,eventUid) REFERENCES events(tripId,id) ON UPDATE NO ACTION ON DELETE CASCADE)")
            old.version=8
        }
        lateinit var firstOrigin:TripGoogleForegroundOrigin
        open().withFixture{db->
            val dao=db.travelDao()
            assertEquals(expected,dao.trip(id));assertNull(dao.googleForegroundOrigin(id))
            assertNull(dao.googleForegroundOriginAfterApproval(expected.copy(revision=expected.revision+1)))
            firstOrigin=checkNotNull(dao.googleForegroundOriginAfterApproval(expected))
            assertEquals(firstOrigin,dao.googleForegroundOriginAfterApproval(expected))
            assertTrue(validTripGoogleForegroundGeneration(firstOrigin.generation))
            assertEquals(expected,dao.trip(id))
        }
        open().withFixture{db->
            val dao=db.travelDao()
            assertEquals(firstOrigin,dao.googleForegroundOrigin(id))
            assertEquals(1,dao.deleteTrip(id));assertNull(dao.googleForegroundOrigin(id))
            dao.create(expected,emptyList(),emptyList())
            assertEquals(expected,dao.trip(id));assertNull(dao.googleForegroundOrigin(id))
            val next=checkNotNull(dao.googleForegroundOriginAfterApproval(expected))
            assertNotEquals(firstOrigin.generation,next.generation)
        }
    }

    @Test fun nativeMigration7to8PreservesLinkedTypedPendingReceiptAndCursorWithoutInventingOrigin(){
        lateinit var receipt:TripCalendarJournalRow
        lateinit var pending:TripCalendarJournalRow
        lateinit var checkpoint:TripCalendarInboundCheckpointRow
        val wire=PlanWireFixture()
        Room.inMemoryDatabaseBuilder(context,TravelDatabase::class.java).build().withFixture{db->
            seed(db,unknownMeta=false);val dao=db.travelDao();val session=wire.connected()
            val runtime=RoomTripCalendarCreateRuntime(db,coordinator,account,session)
            val store=RoomTripCalendarMutationStore(db,coordinator,account,session)
            assertEquals(TripCalendarMutationResult.SAVED,apply(store,Port()))
            receipt=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,remoteId))
            val cursor=RoomTripCalendarInboundJournal(db,coordinator,account,session)
            val lease=checkNotNull(cursor.begin(binding))
            assertEquals(TripCalendarInboundStage.ADVANCED,cursor.stage(lease,listOf(
                TripCalendarInboundPage.Data(inboundRequest(null),calendar,listOf(inboundRemote()),null,"v7-cursor"))))
            checkpoint=checkNotNull(dao.calendarInboundCheckpoint(id,binding.accountKey,calendar))
            assertEquals(TripCalendarMutationResult.SAVED,runtime.createAfterApproval(approved(db,session,planned.calendarEvent())))
            val intended=changedPlan(db,"Typed v7 pending").calendarEvent()
            wire.conflict=true
            assertEquals(TripCalendarMutationResult.CONFLICT,runtime.createAfterApproval(approved(db,session,intended)))
            pending=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,planRemoteId))
            assertNotNull(pending.pendingPlanIntent);assertNull(pending.sourceMode)
            createV4FromSynthetic(db.openHelper.readableDatabase)
            context.openOrCreateDatabase(dbName,0,null).use{old->
                old.setForeignKeyConstraintsEnabled(true)
                old.execSQL("CREATE TABLE IF NOT EXISTS trip_calendar_event_journal (tripId TEXT NOT NULL, accountKey TEXT NOT NULL, calendarId TEXT NOT NULL, remoteId TEXT NOT NULL, eventUid TEXT NOT NULL, receiptCells TEXT, remoteEtag TEXT, pendingKey TEXT, PRIMARY KEY(tripId,accountKey,calendarId,remoteId), FOREIGN KEY(tripId) REFERENCES trips(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                old.execSQL("ALTER TABLE trip_calendar_event_journal ADD COLUMN pendingPlanIntent TEXT DEFAULT NULL")
                old.execSQL("CREATE TABLE IF NOT EXISTS trip_calendar_retired_scope (digest TEXT NOT NULL PRIMARY KEY)")
                old.execSQL("CREATE TABLE IF NOT EXISTS trip_calendar_inbound_checkpoint (tripId TEXT NOT NULL, accountKey TEXT NOT NULL, calendarId TEXT NOT NULL, cursor TEXT NOT NULL, generation INTEGER NOT NULL, receiptKey TEXT NOT NULL, stagedNotices TEXT, stagedAtLocalKey TEXT, PRIMARY KEY(tripId,accountKey,calendarId), FOREIGN KEY(tripId) REFERENCES trips(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                for(row in listOf(receipt,pending))old.execSQL(
                    "INSERT INTO trip_calendar_event_journal(tripId,accountKey,calendarId,remoteId,eventUid,receiptCells,remoteEtag,pendingKey,pendingPlanIntent) VALUES(?,?,?,?,?,?,?,?,?)",
                    arrayOf(row.tripId,row.accountKey,row.calendarId,row.remoteId,row.eventUid,row.receiptCells,row.remoteEtag,row.pendingKey,row.pendingPlanIntent))
                old.execSQL("INSERT INTO trip_calendar_inbound_checkpoint(tripId,accountKey,calendarId,cursor,generation,receiptKey,stagedNotices,stagedAtLocalKey) VALUES(?,?,?,?,?,?,?,?)",
                    arrayOf(checkpoint.tripId,checkpoint.accountKey,checkpoint.calendarId,checkpoint.cursor,checkpoint.generation,checkpoint.receiptKey,checkpoint.stagedNotices,checkpoint.stagedAtLocalKey))
                old.version=7
            }
            session.disconnect()
        }
        open().withFixture{db->
            val dao=db.travelDao()
            assertEquals(receipt,dao.calendarMutationJournal(id,binding.accountKey,calendar,remoteId))
            assertEquals(pending,dao.calendarMutationJournal(id,binding.accountKey,calendar,planRemoteId))
            assertEquals(checkpoint,dao.calendarInboundCheckpoint(id,binding.accountKey,calendar))
            assertTrue(dao.events(id).all{dao.nativeCalendarOrigin(id,it.id)==null})
            val session=wire.connected()
            val store=RoomTripCalendarMutationStore(db,coordinator,account,session)
            assertNotNull(store.pendingPlanForReview(binding,planRemoteId))
            assertNotNull(choices(db,session).rows.single{it.event.eventUid==planned.eventUid}.approval?.recoveryKey)
            session.disconnect()
        }
    }

    @Test fun ordinaryPlanMigration6to7PreservesReceiptPendingAndCursor(){
        lateinit var receipt:TripCalendarJournalRow
        lateinit var pending:TripCalendarJournalRow
        lateinit var checkpoint:TripCalendarInboundCheckpointRow
        lateinit var evidence:Map<String,List<List<String?>>>
        lateinit var anchor:TripSyncAnchor
        val retired=retiredCalendarScope(id,binding.accountKey,calendar,"synthetic-old-id")
        Room.inMemoryDatabaseBuilder(context,TravelDatabase::class.java).build().withFixture { db->
            seed(db,includeUnlocked=true);val dao=db.travelDao();val session=connected()
            val store=RoomTripCalendarMutationStore(db,coordinator,account,session)
            assertEquals(TripCalendarMutationResult.SAVED,apply(store,Port()))
            receipt=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,remoteId))
            val ordinary=unlocked.calendarEvent();val pendingId=stableVueltyGoogleEventId(id,ordinary.eventUid)
            assertEquals(TripCalendarMutationResult.PENDING,apply(store,Port(lost=true,mismatch=true),row=ordinary))
            pending=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,pendingId))
            val journal=RoomTripCalendarInboundJournal(db,coordinator,account,session)
            val lease=checkNotNull(journal.begin(binding))
            assertEquals(TripCalendarInboundStage.ADVANCED,journal.stage(lease,listOf(
                TripCalendarInboundPage.Data(inboundRequest(null),calendar,listOf(inboundRemote()),null,"legacy-v6-cursor"))))
            val newCheckpoint=checkNotNull(dao.calendarInboundCheckpoint(id,binding.accountKey,calendar))
            val oldReceiptKey=TripSyncPersistence.digest(listOf("calendar-inbound-receipt-set/1")+listOf(receipt,pending)
                .sortedBy(TripCalendarJournalRow::remoteId).flatMap{r->listOf(r.tripId,r.accountKey,r.calendarId,r.remoteId,
                    r.eventUid,r.receiptCells,r.remoteEtag,r.pendingKey)})
            checkpoint=newCheckpoint.copy(receiptKey=oldReceiptKey)
            anchor=checkNotNull(dao.readSyncAnchor(id));evidence=v4Evidence(db.openHelper.readableDatabase)
            createV4FromSynthetic(db.openHelper.readableDatabase)
            // Reconstruct genuine legacy v6 from exact v4 fixture + v5/v6 DDL, not by dropping a v7 column.
            context.openOrCreateDatabase(dbName,0,null).use { old->
                old.setForeignKeyConstraintsEnabled(true)
                old.execSQL("CREATE TABLE IF NOT EXISTS trip_calendar_event_journal (tripId TEXT NOT NULL, accountKey TEXT NOT NULL, calendarId TEXT NOT NULL, remoteId TEXT NOT NULL, eventUid TEXT NOT NULL, receiptCells TEXT, remoteEtag TEXT, pendingKey TEXT, PRIMARY KEY(tripId,accountKey,calendarId,remoteId), FOREIGN KEY(tripId) REFERENCES trips(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                old.execSQL("CREATE TABLE IF NOT EXISTS trip_calendar_retired_scope (digest TEXT NOT NULL PRIMARY KEY)")
                old.execSQL("INSERT INTO trip_calendar_event_journal(tripId,accountKey,calendarId,remoteId,eventUid,receiptCells,remoteEtag,pendingKey) VALUES(?,?,?,?,?,?,?,?)",
                    arrayOf(receipt.tripId,receipt.accountKey,receipt.calendarId,receipt.remoteId,receipt.eventUid,receipt.receiptCells,receipt.remoteEtag,receipt.pendingKey))
                old.execSQL("INSERT INTO trip_calendar_event_journal(tripId,accountKey,calendarId,remoteId,eventUid,receiptCells,remoteEtag,pendingKey) VALUES(?,?,?,?,?,?,?,?)",
                    arrayOf(pending.tripId,pending.accountKey,pending.calendarId,pending.remoteId,pending.eventUid,pending.receiptCells,pending.remoteEtag,pending.pendingKey))
                old.execSQL("INSERT INTO trip_calendar_retired_scope(digest) VALUES(?)",arrayOf(retired))
                old.execSQL("CREATE TABLE IF NOT EXISTS trip_calendar_inbound_checkpoint (tripId TEXT NOT NULL, accountKey TEXT NOT NULL, calendarId TEXT NOT NULL, cursor TEXT NOT NULL, generation INTEGER NOT NULL, receiptKey TEXT NOT NULL, stagedNotices TEXT, stagedAtLocalKey TEXT, PRIMARY KEY(tripId,accountKey,calendarId), FOREIGN KEY(tripId) REFERENCES trips(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                old.execSQL("INSERT INTO trip_calendar_inbound_checkpoint(tripId,accountKey,calendarId,cursor,generation,receiptKey,stagedNotices,stagedAtLocalKey) VALUES(?,?,?,?,?,?,?,?)",
                    arrayOf(checkpoint.tripId,checkpoint.accountKey,checkpoint.calendarId,checkpoint.cursor,checkpoint.generation,checkpoint.receiptKey,checkpoint.stagedNotices,checkpoint.stagedAtLocalKey))
                old.version=6
            }
            session.disconnect()
        }
        open().withFixture { db->
            val dao=db.travelDao()
            assertEquals(evidence,v4Evidence(db.openHelper.readableDatabase));assertEquals(anchor,dao.readSyncAnchor(id))
            assertEquals(receipt,dao.calendarMutationJournal(id,binding.accountKey,calendar,remoteId))
            assertEquals(retired,dao.retiredCalendarMutationScope(retired))
            assertEquals(pending,dao.calendarMutationJournal(id,binding.accountKey,calendar,pending.remoteId))
            assertNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,remoteId)?.pendingPlanIntent)
            assertNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,pending.remoteId)?.pendingPlanIntent)
            assertEquals(checkpoint,dao.calendarInboundCheckpoint(id,binding.accountKey,calendar))
            val session=connected()
            val lease=checkNotNull(RoomTripCalendarInboundJournal(db,coordinator,account,session).begin(binding))
            assertNull(lease.initialCursor);session.disconnect()
            assertTrue(dao.readCanonicalSync(id) is TripSyncCanonicalRead.Current)
        }
    }

    @Test fun localOutboxObservesOnlyDerivedEstablishedChangesAndReopensWithoutWire(){
        val event=Event(title="Local outbox native",date=first.plusDays(3),start=LocalTime.of(9,0),
            end=LocalTime.of(10,0),category=Category.SIGHTSEEING)
        val wire=PlanWireFixture(event.id)
        val nativeId=stableVueltyGoogleEventId(id,event.id)
        lateinit var origin:TripGoogleForegroundOrigin
        lateinit var saved:TripCalendarJournalRow
        open().withFixture{db->
            nativeTrip(db);val dao=db.travelDao();val repo=TripRepository(dao)
            manuallyCreateNative(repo,event);resolveNativeTiming(repo,event)
            origin=checkNotNull(dao.googleForegroundOriginAfterApproval(checkNotNull(dao.trip(id))))
            val outbox=RoomTripCalendarLocalOutbox(db)
            assertEquals(TripCalendarLocalOutboxStatus.Unavailable,outbox.read(binding,origin){false})
            assertEquals(TripCalendarLocalOutboxStatus.NoEstablishedMirrors,outbox.read(binding,origin){true})
            assertEquals(0,wire.exchanges)
            runBlocking {
                val results=Channel<TripCalendarLocalOutboxStatus>(Channel.UNLIMITED)
                val collection=launch{outbox.observe(binding,origin){true}.collect{results.send(it)}}
                try{
                    suspend fun next()=withTimeout(5_000){results.receive()}
                    assertEquals(TripCalendarLocalOutboxStatus.NoEstablishedMirrors,next())
                    // Deliberate explicit test-only mirror, not triggered by collection.
                    val session=wire.connected()
                    val runtime=RoomTripCalendarCreateRuntime(db,coordinator,account,session)
                    val revision=repo.workspace(id).calendar.revision
                    val approval=checkNotNull(choices(db,session).rows.single().approval)
                    val postEntered=CountDownLatch(1);val releasePost=CountDownLatch(1)
                    wire.beforeEventPost={
                        postEntered.countDown()
                        check(releasePost.await(30,TimeUnit.SECONDS)) { "Timed out waiting for pending observation" }
                    }
                    // The real production path commits its Room reservation before the synthetic
                    // POST. Pause only that fake exchange on IO; the local observer has no
                    // coordinator/session lock and must witness the committed HOLD, not skip it.
                    val creation=async(Dispatchers.IO){runtime.createAfterApproval(approval)}
                    try{
                        assertTrue(withContext(Dispatchers.IO){postEntered.await(10,TimeUnit.SECONDS)})
                        assertFalse(creation.isCompleted)
                        assertEquals(TripCalendarLocalOutboxStatus.Held(TripCalendarLocalOutboxStatus.Reason.PENDING_MUTATION),next())
                        val reserved=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,nativeId))
                        assertNotNull(reserved.pendingKey);assertNotNull(reserved.pendingPlanIntent)
                        assertNull(reserved.receiptCells);assertNull(reserved.remoteEtag)
                        assertEquals(revision,repo.workspace(id).calendar.revision)
                        assertEquals(TripCalendarLocalOutboxStatus.Held(TripCalendarLocalOutboxStatus.Reason.PENDING_MUTATION),
                            outbox.read(binding,origin){true})
                    }finally{releasePost.countDown()}
                    assertEquals(TripCalendarMutationResult.SAVED,withTimeout(10_000){creation.await()})
                    wire.beforeEventPost={}
                    session.disconnect()
                    assertEquals(revision,repo.workspace(id).calendar.revision)
                    // Strict terminal observation after the committed receipt; no broad filtering.
                    val exchanges=wire.exchanges
                    assertEquals(TripCalendarLocalOutboxStatus.NoLocalChanges,next())
                    assertEquals(TripCalendarLocalOutboxStatus.NoLocalChanges,outbox.read(binding,origin){true})
                    saved=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,nativeId))
                    assertNull(saved.pendingKey);assertNull(saved.pendingPlanIntent)
                    assertNotNull(saved.receiptCells);assertNotNull(saved.remoteEtag)
                    assertEquals(1,wire.writes.size);assertEquals(exchanges,wire.exchanges)
                    val changed=event.copy(title="Edit while offline")
                    val before=repo.workspace(id).calendar
                    assertTrue(repo.persistManualClockEdit(id,event.id,CalendarSnapshot(before.revision+1,listOf(changed)),emptySet()))
                    assertEquals(TripCalendarLocalOutboxStatus.ChangesToReview(1),next())
                    // Unestablished second row is not a new outbound candidate.
                    manuallyCreateNative(repo,event.copy(id="unestablished-fixture",title="Unestablished",date=event.date.plusDays(1)))
                    assertEquals(TripCalendarLocalOutboxStatus.ChangesToReview(1),outbox.read(binding,origin){true})
                    assertEquals(saved,dao.calendarMutationJournal(id,binding.accountKey,calendar,nativeId))
                    assertNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,stableVueltyGoogleEventId(id,"unestablished-fixture")))
                    assertEquals(exchanges,wire.exchanges)
                }finally{collection.cancel();collection.join();results.close()}
            }
        }
        val exchanges=wire.exchanges
        open().withFixture{db->
            val outbox=RoomTripCalendarLocalOutbox(db)
            val before=checkNotNull(db.travelDao().readSyncAnchor(id))
            repeat(3){assertEquals(TripCalendarLocalOutboxStatus.ChangesToReview(1),outbox.read(binding,origin){true})}
            var checks=0
            assertEquals(TripCalendarLocalOutboxStatus.Unavailable,outbox.read(binding,origin){++checks==1})
            assertEquals(saved,db.travelDao().calendarMutationJournal(id,binding.accountKey,calendar,nativeId))
            assertEquals(before,db.travelDao().readSyncAnchor(id))
            assertEquals(exchanges,wire.exchanges)
        }
    }

    @Test fun localOutboxNeverReplaysPendingIntentAfterAnotherLocalEdit(){
        val event=Event(title="Native pending outbox",date=first.plusDays(3),start=LocalTime.of(9,0),
            end=LocalTime.of(10,0),category=Category.SIGHTSEEING)
        val wire=PlanWireFixture(event.id);val nativeId=stableVueltyGoogleEventId(id,event.id)
        lateinit var origin:TripGoogleForegroundOrigin
        lateinit var pending:TripCalendarJournalRow
        open().withFixture{db->
            nativeTrip(db);val dao=db.travelDao();val repo=TripRepository(dao)
            manuallyCreateNative(repo,event);resolveNativeTiming(repo,event)
            origin=checkNotNull(dao.googleForegroundOriginAfterApproval(checkNotNull(dao.trip(id))))
            val session=wire.connected();val runtime=RoomTripCalendarCreateRuntime(db,coordinator,account,session)
            assertEquals(TripCalendarMutationResult.SAVED,runtime.createAfterApproval(checkNotNull(choices(db,session).rows.single().approval)))
            val firstEdit=event.copy(title="Reserved edit")
            assertTrue(repo.persistManualClockEdit(id,event.id,CalendarSnapshot(repo.workspace(id).calendar.revision+1,listOf(firstEdit)),emptySet()))
            val outbox=RoomTripCalendarLocalOutbox(db)
            assertEquals(TripCalendarLocalOutboxStatus.ChangesToReview(1),outbox.read(binding,origin){true})
            var current=true;wire.duringPatch={current=false}
            assertEquals(TripCalendarMutationResult.PENDING,runtime.createAfterApproval(checkNotNull(choices(db,session).rows.single().approval)){current})
            pending=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,nativeId))
            assertNotNull(pending.pendingKey);assertNotNull(pending.pendingPlanIntent);assertNotNull(pending.receiptCells)
            assertEquals(TripCalendarLocalOutboxStatus.Held(TripCalendarLocalOutboxStatus.Reason.PENDING_MUTATION),outbox.read(binding,origin){true})
            val newer=firstEdit.copy(title="Newer local edit must survive")
            assertTrue(repo.persistManualClockEdit(id,event.id,CalendarSnapshot(repo.workspace(id).calendar.revision+1,listOf(newer)),emptySet()))
            assertEquals(TripCalendarLocalOutboxStatus.Held(TripCalendarLocalOutboxStatus.Reason.PENDING_MUTATION),outbox.read(binding,origin){true})
            assertEquals(pending,dao.calendarMutationJournal(id,binding.accountKey,calendar,nativeId))
            session.disconnect()
        }
        val exchanges=wire.exchanges
        open().withFixture{db->
            val outbox=RoomTripCalendarLocalOutbox(db)
            repeat(3){assertEquals(TripCalendarLocalOutboxStatus.Held(TripCalendarLocalOutboxStatus.Reason.PENDING_MUTATION),outbox.read(binding,origin){true})}
            assertEquals(pending,db.travelDao().calendarMutationJournal(id,binding.accountKey,calendar,nativeId))
            assertEquals("Newer local edit must survive",db.travelDao().event(id,event.id)?.title)
            assertEquals(2,wire.writes.size);assertEquals(exchanges,wire.exchanges)
        }
    }

    @Test fun localOutboxHoldsStagedInboundAndRejectsRecreatedTripOrEventOrigin(){
        val event=Event(title="Native inbound/outbox",date=first.plusDays(3),start=LocalTime.of(9,0),
            end=LocalTime.of(10,0),category=Category.SIGHTSEEING)
        val wire=PlanWireFixture(event.id);val nativeId=stableVueltyGoogleEventId(id,event.id)
        open().withFixture{db->
            nativeTrip(db);val dao=db.travelDao();val repo=TripRepository(dao)
            manuallyCreateNative(repo,event);resolveNativeTiming(repo,event)
            val origin=checkNotNull(dao.googleForegroundOriginAfterApproval(checkNotNull(dao.trip(id))))
            val outbox=RoomTripCalendarLocalOutbox(db)
            val session=wire.connected();val runtime=RoomTripCalendarCreateRuntime(db,coordinator,account,session)
            assertEquals(TripCalendarMutationResult.SAVED,runtime.createAfterApproval(checkNotNull(choices(db,session).rows.single().approval)))
            val saved=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,nativeId))
            val changed=event.copy(title="Local edit")
            assertTrue(repo.persistManualClockEdit(id,event.id,CalendarSnapshot(repo.workspace(id).calendar.revision+1,listOf(changed)),emptySet()))
            assertEquals(TripCalendarLocalOutboxStatus.ChangesToReview(1),outbox.read(binding,origin){true})
            val journal=RoomTripCalendarInboundJournal(db,coordinator,account,session)
            val revision=repo.workspace(id).calendar.revision
            val lease=checkNotNull(journal.begin(binding))
            val observation=checkNotNull(journal.readLeaseReceipts(lease,revision)).getValue(nativeId)
            val baseFields=checkNotNull(TripCalendarSyncPlan.receiptMirrorCreateRequest(binding,observation.base)).body-"id"
            val remote=TripCalendarEventRead.Present(calendar,nativeId,"\"remote-conflict\"",nativeId,false,false,false,true,
                baseFields+("summary" to "Remote edit"))
            val page=TripCalendarInboundPage.Data(inboundRequest(null),calendar,listOf(remote),null,"outbox-sync")
            assertEquals(TripCalendarInboundStage.STAGED,journal.stage(lease,listOf(page),workspaceRevision=revision))
            val checkpoint=checkNotNull(dao.calendarInboundCheckpoint(id,binding.accountKey,calendar))
            assertNotNull(checkpoint.stagedNotices)
            assertEquals(TripCalendarLocalOutboxStatus.Held(TripCalendarLocalOutboxStatus.Reason.INBOUND_REVIEW),outbox.read(binding,origin){true})
            val another=changed.copy(title="More local edits")
            assertTrue(repo.persistManualClockEdit(id,event.id,CalendarSnapshot(repo.workspace(id).calendar.revision+1,listOf(another)),emptySet()))
            assertEquals(TripCalendarLocalOutboxStatus.Held(TripCalendarLocalOutboxStatus.Reason.INBOUND_REVIEW),outbox.read(binding,origin){true})
            assertEquals(checkpoint,dao.calendarInboundCheckpoint(id,binding.accountKey,calendar))
            assertEquals(saved,dao.calendarMutationJournal(id,binding.accountKey,calendar,nativeId))
            val exchanges=wire.exchanges
            // Deleting/recreating the same trip and same event IDs cannot inherit old selection or receipt.
            assertEquals(1,dao.deleteTrip(id))
            nativeTrip(db);manuallyCreateNative(repo,event);resolveNativeTiming(repo,event)
            val replacement=checkNotNull(dao.googleForegroundOriginAfterApproval(checkNotNull(dao.trip(id))))
            assertNotEquals(origin,replacement)
            assertEquals(TripCalendarLocalOutboxStatus.Unavailable,outbox.read(binding,origin){true})
            assertEquals(TripCalendarLocalOutboxStatus.NoEstablishedMirrors,outbox.read(binding,replacement){true})
            assertNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,nativeId))
            assertNotNull(dao.retiredCalendarMutationScope(retiredCalendarScope(id,binding.accountKey,calendar,nativeId)))
            assertEquals(exchanges,wire.exchanges);assertEquals(1,wire.writes.size)
            session.disconnect()
        }
    }

    @Test fun localOutboxDoesNotAdmitSameEventUidWithNewNativeOrigin(){
        val event=Event(title="Native origin outbox",date=first.plusDays(3),start=LocalTime.of(9,0),
            end=LocalTime.of(10,0),category=Category.SIGHTSEEING)
        val wire=PlanWireFixture(event.id);val nativeId=stableVueltyGoogleEventId(id,event.id)
        open().withFixture{db->
            nativeTrip(db);val dao=db.travelDao();val repo=TripRepository(dao)
            manuallyCreateNative(repo,event);resolveNativeTiming(repo,event)
            val origin=checkNotNull(dao.googleForegroundOriginAfterApproval(checkNotNull(dao.trip(id))))
            val session=wire.connected();val runtime=RoomTripCalendarCreateRuntime(db,coordinator,account,session)
            assertEquals(TripCalendarMutationResult.SAVED,runtime.createAfterApproval(checkNotNull(choices(db,session).rows.single().approval)))
            val saved=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,nativeId))
            val exchanges=wire.exchanges
            val native=checkNotNull(dao.nativeCalendarOrigin(id,event.id))
            assertTrue(repo.persist(id,CalendarSnapshot(repo.workspace(id).calendar.revision+1,emptyList()),emptySet()))
            manuallyCreateNative(repo,event);resolveNativeTiming(repo,event)
            assertNotEquals(native,dao.nativeCalendarOrigin(id,event.id))
            val outbox=RoomTripCalendarLocalOutbox(db)
            assertEquals(TripCalendarLocalOutboxStatus.Held(TripCalendarLocalOutboxStatus.Reason.ROW_UNAVAILABLE),outbox.read(binding,origin){true})
            assertEquals(saved,dao.calendarMutationJournal(id,binding.accountKey,calendar,nativeId))
            assertEquals(exchanges,wire.exchanges);assertEquals(1,wire.writes.size)
            session.disconnect()
        }
    }


    private fun withWriterFixture(db:TravelDatabase,origin:TripGoogleForegroundOrigin,
        beforeVerifiedBinding:()->Unit={},
        test:(GoogleCalendarForegroundWritePermission,GoogleCalendarForegroundWritePermission.Scope,
              GoogleForegroundPermission)->Unit) {
        val dir=File(context.cacheDir,"writer-selection-"+UUID.randomUUID()).apply{check(mkdir())}
        try {
            val routes=GoogleRememberedAccount.fixture(dir){SecretKeySpec(ByteArray(32){11},"AES")}
            val owner=checkNotNull(coordinator.verifiedBinding())
            val parent=GoogleRememberedRoute.calendar(owner)
            assertTrue(routes.remember(parent,routes.beginExplicitEnrollment(parent),account){true})
            val parentLease=checkNotNull(routes.load(parent))
            val read=GoogleForegroundPermission(routes){uid->db.travelDao().googleForegroundOrigin(uid)}
            assertTrue(read.enabledAfterExplicitApproval(parent,parentLease,GoogleForegroundProvider.CALENDAR,origin){true})
            val readAccess=checkNotNull(read.load(parent,parentLease,GoogleForegroundProvider.CALENDAR,id))
            test(GoogleCalendarForegroundWritePermission(routes,read){
                beforeVerifiedBinding();coordinator.verifiedBinding()
            },
                GoogleCalendarForegroundWritePermission.Scope(binding,origin,readAccess),read)
        } finally { dir.deleteRecursively() }
    }

    @Test fun foregroundWriterSelectsOnlyEstablishedPatchWithExactCurrentLease() {
        val event=Event(title="Writer candidate",date=first.plusDays(3),start=LocalTime.of(9,0),
            end=LocalTime.of(10,0),category=Category.SIGHTSEEING)
        val wire=PlanWireFixture(event.id);val remoteId=stableVueltyGoogleEventId(id,event.id)
        open().withFixture { db ->
            nativeTrip(db);val dao=db.travelDao();val repo=TripRepository(dao)
            manuallyCreateNative(repo,event);resolveNativeTiming(repo,event)
            val origin=checkNotNull(dao.googleForegroundOriginAfterApproval(checkNotNull(dao.trip(id))))
            val session=wire.connected()
            try { withWriterFixture(db,origin) { writer,scope,read ->
                assertNull(writer.load(scope){true})
                assertNull(writer.load(scope.copy(binding=binding.copy(tripUid="other-trip"))){true})
                assertNull(writer.load(scope.copy(binding=binding.copy(calendarId="other@group.calendar.google.com"))){true})
                assertNull(writer.load(scope.copy(binding=binding.copy(accountKey=GoogleCalendarConnectionCoordinator.accountKey("other@example.invalid")))){true})
                val declined=checkNotNull(writer.beginExplicitEnrollment(scope){true})
                assertFalse(writer.enabledAfterExplicitApproval(declined,{true}){false})
                assertNull(writer.load(scope){true})
                assertTrue(writer.enabledAfterExplicitApproval(checkNotNull(writer.beginExplicitEnrollment(scope){true}),{true}){true})
                val access=checkNotNull(writer.load(scope){true})
                val beforeCreate=wire.exchanges
                assertNull(selectNativeCalendarForegroundUpdate(db,writer,access){true})
                assertEquals(beforeCreate,wire.exchanges)
                // Only this independently explicit fixture action establishes one prior receipt.
                val runtime=RoomTripCalendarCreateRuntime(db,coordinator,account,session)
                assertEquals(TripCalendarMutationResult.SAVED,runtime.createAfterApproval(checkNotNull(choices(db,session).rows.single().approval)))
                val receipt=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,remoteId))
                val exchanges=wire.exchanges
                assertNull(selectNativeCalendarForegroundUpdate(db,writer,access){true})
                val changed=event.copy(title="Offline local edit")
                assertTrue(repo.persistManualClockEdit(id,event.id,CalendarSnapshot(repo.workspace(id).calendar.revision+1,listOf(changed)),emptySet()))
                val firstKey=checkNotNull(selectNativeCalendarForegroundUpdate(db,writer,access){true})
                assertEquals(binding,firstKey.binding);assertEquals(origin,firstKey.origin)
                assertEquals(event.id,firstKey.eventUid);assertEquals(remoteId,firstKey.remoteId)
                assertEquals(receipt.sourceMode,firstKey.sourceMode);assertEquals(receipt.remoteEtag,firstKey.priorEtag)
                assertEquals(repo.workspace(id).calendar.revision,firstKey.tripRevision)
                assertTrue(firstKey.localRevisionKey.matches(Regex("[0-9a-f]{64}")))
                assertTrue(firstKey.priorReceiptKey.matches(Regex("[0-9a-f]{64}")))
                assertEquals(firstKey,selectNativeCalendarForegroundUpdate(db,writer,access){true})
                manuallyCreateNative(repo,event.copy(id="not-mirrored",title="Never create automatically",date=event.date.plusDays(1)))
                val secondKey=checkNotNull(selectNativeCalendarForegroundUpdate(db,writer,access){true})
                assertEquals(event.id,secondKey.eventUid)
                assertNotEquals(firstKey.localRevisionKey,secondKey.localRevisionKey)
                assertNull(selectNativeCalendarForegroundUpdate(db,writer,access){false})
                assertTrue(writer.disable(scope));assertTrue(read.current(scope.read))
                assertNull(selectNativeCalendarForegroundUpdate(db,writer,access){true})
                assertTrue(writer.enabledAfterExplicitApproval(checkNotNull(writer.beginExplicitEnrollment(scope){true}),{true}){true})
                val replacement=checkNotNull(writer.load(scope){true})
                assertNull(selectNativeCalendarForegroundUpdate(db,writer,access){true})
                assertNotNull(selectNativeCalendarForegroundUpdate(db,writer,replacement){true})
                assertEquals(receipt,dao.calendarMutationJournal(id,binding.accountKey,calendar,remoteId))
                assertEquals(exchanges,wire.exchanges);assertEquals(1,wire.writes.size)
                // An actual separately explicit fixture PATCH becomes uncertain. Selection never
                // replays that intent, even after a newer local revision.
                var manualCurrent=true;wire.duringPatch={manualCurrent=false}
                val explicit=checkNotNull(choices(db,session).rows.single{it.event.eventUid==event.id}.approval)
                assertEquals(TripCalendarMutationResult.PENDING,runtime.createAfterApproval(explicit){manualCurrent})
                val pending=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,remoteId))
                assertNotNull(pending.pendingKey);assertNotNull(pending.pendingPlanIntent)
                val pendingExchanges=wire.exchanges
                assertNull(selectNativeCalendarForegroundUpdate(db,writer,replacement){true})
                val newer=changed.copy(title="Newer revision while held")
                val current=repo.workspace(id).calendar
                assertTrue(repo.persistManualClockEdit(id,event.id,CalendarSnapshot(current.revision+1,
                    current.events.map{if(it.id==event.id)newer else it}),emptySet()))
                assertNull(selectNativeCalendarForegroundUpdate(db,writer,replacement){true})
                assertEquals(pending,dao.calendarMutationJournal(id,binding.accountKey,calendar,remoteId))
                assertEquals(pendingExchanges,wire.exchanges);assertEquals(2,wire.writes.size)
            } } finally { session.disconnect() }
        }
    }

    @Test fun foregroundWriterSelectionHoldsStagedInboundAndRetiredTrip() {
        val event=Event(title="Writer hold",date=first.plusDays(3),start=LocalTime.of(9,0),
            end=LocalTime.of(10,0),category=Category.SIGHTSEEING)
        val wire=PlanWireFixture(event.id);val remoteId=stableVueltyGoogleEventId(id,event.id)
        open().withFixture { db ->
            nativeTrip(db);val dao=db.travelDao();val repo=TripRepository(dao)
            manuallyCreateNative(repo,event);resolveNativeTiming(repo,event)
            val origin=checkNotNull(dao.googleForegroundOriginAfterApproval(checkNotNull(dao.trip(id))))
            val session=wire.connected()
            try { withWriterFixture(db,origin) { writer,scope,_ ->
                assertTrue(writer.enabledAfterExplicitApproval(checkNotNull(writer.beginExplicitEnrollment(scope){true}),{true}){true})
                val access=checkNotNull(writer.load(scope){true})
                val runtime=RoomTripCalendarCreateRuntime(db,coordinator,account,session)
                assertEquals(TripCalendarMutationResult.SAVED,runtime.createAfterApproval(checkNotNull(choices(db,session).rows.single().approval)))
                val saved=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,remoteId))
                val changed=event.copy(title="Local edit")
                assertTrue(repo.persistManualClockEdit(id,event.id,CalendarSnapshot(repo.workspace(id).calendar.revision+1,listOf(changed)),emptySet()))
                assertNotNull(selectNativeCalendarForegroundUpdate(db,writer,access){true})
                val journal=RoomTripCalendarInboundJournal(db,coordinator,account,session)
                val revision=repo.workspace(id).calendar.revision
                val lease=checkNotNull(journal.begin(binding))
                val observation=checkNotNull(journal.readLeaseReceipts(lease,revision)).getValue(remoteId)
                val baseFields=checkNotNull(TripCalendarSyncPlan.receiptMirrorCreateRequest(binding,observation.base)).body-"id"
                val remote=TripCalendarEventRead.Present(calendar,remoteId,"\"remote-conflict\"",remoteId,false,false,false,true,
                    baseFields+("summary" to "Remote edit"))
                val page=TripCalendarInboundPage.Data(inboundRequest(null),calendar,listOf(remote),null,"writer-selection-sync")
                assertEquals(TripCalendarInboundStage.STAGED,journal.stage(lease,listOf(page),workspaceRevision=revision))
                val checkpoint=checkNotNull(dao.calendarInboundCheckpoint(id,binding.accountKey,calendar))
                val exchanges=wire.exchanges
                assertNull(selectNativeCalendarForegroundUpdate(db,writer,access){true})
                assertEquals(checkpoint,dao.calendarInboundCheckpoint(id,binding.accountKey,calendar))
                assertEquals(saved,dao.calendarMutationJournal(id,binding.accountKey,calendar,remoteId))
                assertEquals(1,dao.deleteTrip(id))
                nativeTrip(db);manuallyCreateNative(repo,event);resolveNativeTiming(repo,event)
                val replacement=checkNotNull(dao.googleForegroundOriginAfterApproval(checkNotNull(dao.trip(id))))
                assertNotEquals(origin,replacement)
                assertNull(selectNativeCalendarForegroundUpdate(db,writer,access){true})
                assertEquals(exchanges,wire.exchanges);assertEquals(1,wire.writes.size)
            } } finally { session.disconnect() }
        }
    }

    private fun writerSession(wire:PlanWireFixture,writer:GoogleCalendarForegroundWritePermission,
        access:GoogleCalendarForegroundWritePermission.Access,candidate:NativeCalendarForegroundUpdateCandidate):
        VueltyGoogleCalendarSession {
        val session=VueltyGoogleCalendarSession.fromForegroundWriterConsent(
            setOf(VUELTY_GOOGLE_CALENDAR_SCOPE),"synthetic-token",writer,access,candidate,{true},wire)
        try {
            coordinator.reconnectRetained(account,checkNotNull(coordinator.verifiedBinding()),session,
                {writer.current(access){true}}){200L}
            return session
        }catch(e:Exception){session.disconnect();throw e}
    }

    /** One real fixture POST under manual approval, then a locally edited established native row. */
    private fun withEstablishedWriterUpdate(db:TravelDatabase,wire:PlanWireFixture,event:Event,
        beforeVerifiedBinding:()->Unit={},
        test:(GoogleCalendarForegroundWritePermission,GoogleCalendarForegroundWritePermission.Scope,
              GoogleCalendarForegroundWritePermission.Access,NativeCalendarForegroundUpdateCandidate)->Unit) {
        nativeTrip(db);val dao=db.travelDao();val repo=TripRepository(dao)
        manuallyCreateNative(repo,event);resolveNativeTiming(repo,event)
        val origin=checkNotNull(dao.googleForegroundOriginAfterApproval(checkNotNull(dao.trip(id))))
        val manual=wire.connected()
        try {
            assertEquals(TripCalendarMutationResult.SAVED,RoomTripCalendarCreateRuntime(db,coordinator,account,manual)
                .createAfterApproval(checkNotNull(choices(db,manual).rows.single().approval)))
        } finally { manual.disconnect() }
        val changed=event.copy(title="Authorized ongoing native edit")
        assertTrue(repo.persistManualClockEdit(id,event.id,CalendarSnapshot(repo.workspace(id).calendar.revision+1,listOf(changed)),emptySet()))
        withWriterFixture(db,origin,beforeVerifiedBinding){writer,scope,_->
            assertTrue(writer.enabledAfterExplicitApproval(checkNotNull(writer.beginExplicitEnrollment(scope){true}),{true}){true})
            val access=checkNotNull(writer.load(scope){true})
            val candidate=checkNotNull(selectNativeCalendarForegroundUpdate(db,writer,access){true})
            test(writer,scope,access,candidate)
        }
    }

    @Test fun foregroundWriterProductionBridgeUsesCommittedExactSelectionAndNoninteractiveGrant() {
        val event=Event(title="Writer production bridge",date=first.plusDays(3),start=LocalTime.of(9,0),
            end=LocalTime.of(10,0),category=Category.SIGHTSEEING)
        val wire=PlanWireFixture(event.id)
        open().withFixture{db->
            withEstablishedWriterUpdate(db,wire,event){writer,_,access,candidate->
                val dao=db.travelDao()
                val prior=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,candidate.remoteId))
                val initial=wire.exchanges;var authorizations=0
                val auth=ForegroundCalendarWriterAuthorization(listOf(VUELTY_GOOGLE_CALENDAR_SCOPE),"synthetic-token",false,false)
                runBlocking {
                    assertEquals(GoogleCalendarWriterStatus.UNAVAILABLE,sendNativeCalendarForegroundUpdate(
                        db,coordinator,writer,access,candidate,{false},{authorizations++;auth},wire))
                    assertEquals(0,authorizations);assertEquals(initial,wire.exchanges)
                    assertEquals(GoogleCalendarWriterStatus.RECONNECT,sendNativeCalendarForegroundUpdate(
                        db,coordinator,writer,access,candidate,{true},{authorizations++;
                            ForegroundCalendarWriterAuthorization(listOf(VUELTY_GOOGLE_CALENDAR_SCOPE),
                                "synthetic-token",true,false)},wire))
                    assertEquals(1,authorizations);assertEquals(initial,wire.exchanges)
                    assertEquals(GoogleCalendarWriterStatus.READY,sendNativeCalendarForegroundUpdate(
                        db,coordinator,writer,access,candidate,{true},{authorizations++;auth},wire))
                    assertEquals(2,authorizations)
                    val completed=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,candidate.remoteId))
                    assertNull(completed.pendingKey);assertNotEquals(prior.remoteEtag,completed.remoteEtag)
                    assertEquals(wire.remote?.getString("etag"),completed.remoteEtag)
                    assertEquals(GoogleCalendarMethod.PATCH,wire.writes.last().method)
                    assertEquals(prior.remoteEtag,wire.writes.last().ifMatch)
                    assertEquals(2,wire.writes.size)
                    val exchanges=wire.exchanges
                    // A verified receipt retires the original candidate: replay must neither reauthorize nor reach the wire.
                    assertEquals(GoogleCalendarWriterStatus.STALE,sendNativeCalendarForegroundUpdate(
                        db,coordinator,writer,access,candidate,{true},{authorizations++;auth},wire))
                    assertEquals(2,authorizations);assertEquals(exchanges,wire.exchanges)
                }
            }
        }
    }

    @Test fun foregroundWriterProductionBridgeHoldsConflictAcrossCandidateObservationWithoutReplay(){
        val event=Event(title="Writer bridge conflict",date=first.plusDays(3),start=LocalTime.of(9,0),
            end=LocalTime.of(10,0),category=Category.SIGHTSEEING)
        val wire=PlanWireFixture(event.id)
        open().withFixture{db->
            withEstablishedWriterUpdate(db,wire,event){writer,_,access,candidate->
                val dao=db.travelDao()
                val prior=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,candidate.remoteId))
                val gate=GoogleCalendarWriterAdmission()
                val generation=access.lease.generation
                var authorizations=0
                val auth=ForegroundCalendarWriterAuthorization(listOf(VUELTY_GOOGLE_CALENDAR_SCOPE),"synthetic-token",false,false)
                runBlocking {
                    val channel=Channel<NativeCalendarForegroundUpdateCandidate?>(Channel.UNLIMITED)
                    val collector=launch { RoomTripCalendarLocalOutbox(db).observeWriter(writer,access){true}.collect{channel.send(it)} }
                    try{
                        assertEquals(candidate,withTimeout(5000){channel.receive()})
                        assertTrue(gate.begin(generation));wire.conflict=true
                        val result=sendNativeCalendarForegroundUpdate(db,coordinator,writer,access,candidate,
                            {true},{authorizations++;auth},wire)
                        assertEquals(GoogleCalendarWriterStatus.REVIEW,result)
                        gate.complete(generation,false)
                        assertTrue(gate.held(generation));assertFalse(gate.begin(generation))
                        assertEquals(1,authorizations);assertEquals(2,wire.writes.size)
                        val pending=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,candidate.remoteId))
                        assertNotNull(pending.pendingKey);assertEquals(prior.remoteEtag,pending.remoteEtag)
                        assertNull(withTimeout(5000){channel.receive()})
                        val exchanges=wire.exchanges
                        assertEquals(GoogleCalendarWriterStatus.STALE,sendNativeCalendarForegroundUpdate(
                            db,coordinator,writer,access,candidate,{true},{authorizations++;auth},wire))
                        assertEquals(1,authorizations);assertEquals(exchanges,wire.exchanges)
                        assertEquals(pending,dao.calendarMutationJournal(id,binding.accountKey,calendar,candidate.remoteId))
                    }finally{collector.cancelAndJoin();channel.close()}
                }
            }
        }
    }

    @Test fun foregroundWriterManualBoundaryCapturesBeforeReleaseAndOnlyEventEditWakes(){
        val event=Event(title="Writer manual boundary",date=first.plusDays(3),start=LocalTime.of(9,0),
            end=LocalTime.of(10,0),category=Category.SIGHTSEEING)
        val wire=PlanWireFixture(event.id)
        open().withFixture{db->
            withEstablishedWriterUpdate(db,wire,event){writer,_,access,candidate->
                val dao=db.travelDao();val repo=TripRepository(dao)
                val generation=access.lease.generation
                runBlocking {
                    val release=CompletableDeferred<Unit>()
                    val captured=CompletableDeferred<NativeCalendarWriterManualBoundary>()
                    val mainScope=CoroutineScope(coroutineContext+Dispatchers.Main.immediate)
                    val controller=withContext(Dispatchers.Main.immediate){
                        GoogleForegroundController(id,mainScope).also{it.observe(true,true)}
                    }
                    try{
                        withContext(Dispatchers.Main.immediate){
                            controller.registerWriterManualBoundary{active->
                                val baseline=withContext(Dispatchers.IO){
                                    checkNotNull(captureNativeCalendarWriterManualBoundary(db,writer,access,active))}
                                captured.complete(baseline)
                                release.await()
                                baseline
                            }
                            assertTrue(controller.beginManual());controller.awaitManual()
                            controller.transferManualToDialog()
                            controller.endManual()
                            assertNull(controller.localObservationToken())
                        }
                        val boundary=withTimeout(5000){captured.await()}
                        assertFalse(writerCandidateAfterManualBoundary(candidate,boundary,generation))
                        assertNull(selectNativeCalendarForegroundUpdate(db,writer,access,boundary){true})
                        val waiter=async(start=CoroutineStart.UNDISPATCHED){GoogleForegroundReadArbiter.read({true}){42}}
                        assertFalse(waiter.isCompleted)
                        val before=wire.exchanges
                        // A real unrelated local commit advances the whole trip revision only.
                        manuallyCreateNative(repo,event.copy(id="unrelated-boundary-row",title="Unrelated",date=event.date.plusDays(1)))
                        val unrelated=checkNotNull(selectNativeCalendarForegroundUpdate(db,writer,access){true})
                        assertNotEquals(candidate.localRevisionKey,unrelated.localRevisionKey)
                        assertEquals(candidate.eventProjectionKey,unrelated.eventProjectionKey)
                        assertFalse(writerCandidateAfterManualBoundary(unrelated,boundary,generation))
                        assertNull(selectNativeCalendarForegroundUpdate(db,writer,access,boundary){true})
                        // A valid-shape synthetic cursor/receipt invalidation is local-only, not
                        // an event edit and cannot admit an existing stale queued candidate.
                        val checkpoint=TripCalendarInboundCheckpointRow(id,binding.accountKey,calendar,"fixture-boundary",1,
                            "a".repeat(64),null,null)
                        dao.insertCalendarInboundCheckpoint(checkpoint)
                        val cursorOnly=checkNotNull(selectNativeCalendarForegroundUpdate(db,writer,access){true})
                        assertNotEquals(unrelated.checkpointKey,cursorOnly.checkpointKey)
                        assertEquals(unrelated.eventProjectionKey,cursorOnly.eventProjectionKey)
                        assertFalse(writerCandidateAfterManualBoundary(cursorOnly,boundary,generation))
                        assertNull(selectNativeCalendarForegroundUpdate(db,writer,access,boundary){true})
                        // Genuine edit immediately after the captured boundary, even BEFORE
                        // manual ownership is released, is not suppressed by a late baseline.
                        val snapshot=repo.workspace(id).calendar
                        val edited=snapshot.events.map{if(it.id==event.id)it.copy(title="Exact new event edit")else it}
                        assertTrue(repo.persistManualClockEdit(id,event.id,CalendarSnapshot(snapshot.revision+1,edited),emptySet()))
                        val next=checkNotNull(selectNativeCalendarForegroundUpdate(db,writer,access,boundary){true})
                        assertEquals(boundary,next.manualBoundary)
                        assertNotEquals(candidate.eventProjectionKey,next.eventProjectionKey)
                        assertTrue(writerCandidateAfterManualBoundary(next,boundary,generation))
                        assertFalse(writerCandidateAfterManualBoundary(next,boundary,"wrong-generation"))
                        assertEquals(before,wire.exchanges)
                        release.complete(Unit);assertEquals(42,withTimeout(5000){waiter.await()})
                        val token=withContext(Dispatchers.Main.immediate){
                            assertEquals(boundary,controller.writerManualBoundary)
                            assertNull(controller.ticket(GoogleForegroundProvider.CALENDAR))
                            checkNotNull(controller.localObservationToken())
                        }
                        val result=sendNativeCalendarForegroundUpdate(db,coordinator,writer,access,next,
                            {controller.currentLocalObservation(token)},{ForegroundCalendarWriterAuthorization(
                                listOf(VUELTY_GOOGLE_CALENDAR_SCOPE),"synthetic-token",false,false)},wire)
                        assertEquals(GoogleCalendarWriterStatus.READY,result)
                        assertEquals("Exact new event edit",wire.remote?.getString("summary"))
                        assertEquals(2,wire.writes.size)
                        assertEquals(GoogleCalendarMethod.PATCH,wire.writes.last().method)
                        // Disposal must not unlock an actually transferred manual session.
                        withContext(Dispatchers.Main.immediate){
                            assertTrue(controller.beginManual());controller.awaitManual()
                            controller.transferManualToDialog();controller.dispose()
                        }
                        val disposedWaiter=async(start=CoroutineStart.UNDISPATCHED){GoogleForegroundReadArbiter.read({true}){7}}
                        assertFalse(disposedWaiter.isCompleted)
                        withContext(Dispatchers.Main.immediate){controller.endManual()}
                        assertEquals(7,withTimeout(5000){disposedWaiter.await()})
                    }finally{
                        release.complete(Unit)
                        withContext(Dispatchers.Main.immediate){controller.dispose();controller.endManual()}
                    }
                }
            }
        }
    }

    @Test fun foregroundWriterManualBoundarySelectsNewHigherIdAndDeliberateReversal(){
        val ordered=listOf("boundary-native-a","boundary-native-b").sortedBy{stableVueltyGoogleEventId(id,it)}
        val a=Event(id=ordered[0],title="Earlier linked row",date=first.plusDays(3),start=LocalTime.of(9,0),
            end=LocalTime.of(10,0),category=Category.SIGHTSEEING)
        val b=a.copy(id=ordered[1],title="Second linked row",date=first.plusDays(4))
        val wireA=PlanWireFixture(a.id);val wireB=PlanWireFixture(b.id)
        open().withFixture{db->
            withEstablishedWriterUpdate(db,wireA,a){writer,_,access,_->
                val dao=db.travelDao();val repo=TripRepository(dao)
                manuallyCreateNative(repo,b);resolveNativeTiming(repo,b)
                val manualB=wireB.connected()
                try{
                    assertEquals(TripCalendarMutationResult.SAVED,RoomTripCalendarCreateRuntime(db,coordinator,account,manualB)
                        .createAfterApproval(checkNotNull(choices(db,manualB).rows.single{it.event.eventUid==b.id}.approval)))
                }finally{manualB.disconnect()}
                val lower=checkNotNull(selectNativeCalendarForegroundUpdate(db,writer,access){true})
                assertEquals(a.id,lower.eventUid)
                val boundary=checkNotNull(captureNativeCalendarWriterManualBoundary(db,writer,access){true})
                assertEquals(2,boundary.eventKeys.size)
                assertNull(selectNativeCalendarForegroundUpdate(db,writer,access,boundary){true})
                assertNull(selectNativeCalendarForegroundUpdate(db,writer,access,boundary.copy(writerGeneration="wrong")){true})
                val aBefore=wireA.exchanges
                val oldB=checkNotNull(wireB.remote).getString("etag")
                val snapshot=repo.workspace(id).calendar
                assertTrue(repo.persistManualClockEdit(id,b.id,CalendarSnapshot(snapshot.revision+1,
                    snapshot.events.map{if(it.id==b.id)it.copy(title="Genuine higher-ID edit")else it}),emptySet()))
                assertEquals(a.id,selectNativeCalendarForegroundUpdate(db,writer,access){true}?.eventUid)
                val higher=checkNotNull(selectNativeCalendarForegroundUpdate(db,writer,access,boundary){true})
                assertEquals(b.id,higher.eventUid);assertEquals(boundary,higher.manualBoundary)
                assertTrue(higher.remoteId>lower.remoteId)
                val auth=ForegroundCalendarWriterAuthorization(listOf(VUELTY_GOOGLE_CALENDAR_SCOPE),"synthetic-token",false,false)
                runBlocking {
                    val beforeReads=wireB.eventReads
                    assertEquals(GoogleCalendarWriterStatus.READY,sendNativeCalendarForegroundUpdate(
                        db,coordinator,writer,access,higher,{true},{auth},wireB))
                    assertEquals(beforeReads+2,wireB.eventReads)
                    assertEquals(2,wireB.writes.size);assertEquals(GoogleCalendarMethod.PATCH,wireB.writes.last().method)
                    assertEquals(oldB,wireB.writes.last().ifMatch)
                    assertEquals("Genuine higher-ID edit",wireB.remote?.getString("summary"))
                    val newBoundary=writerBoundaryAfterVerifiedSave(boundary,higher)
                    assertNull(selectNativeCalendarForegroundUpdate(db,writer,access,newBoundary){true})
                    assertEquals(boundary.eventKeys[lower.remoteId],newBoundary.eventKeys[lower.remoteId])
                    val newB=checkNotNull(wireB.remote).getString("etag")
                    // User explicitly changes B back to its boundary-era value; after the
                    // verified first PATCH that is a new edit, not a stale candidate.
                    val next=repo.workspace(id).calendar
                    assertTrue(repo.persistManualClockEdit(id,b.id,CalendarSnapshot(next.revision+1,
                        next.events.map{if(it.id==b.id)it.copy(title=b.title)else it}),emptySet()))
                    val reversal=checkNotNull(selectNativeCalendarForegroundUpdate(db,writer,access,newBoundary){true})
                    assertEquals(b.id,reversal.eventUid)
                    assertEquals(boundary.eventKeys[reversal.remoteId],reversal.eventProjectionKey)
                    assertEquals(GoogleCalendarWriterStatus.READY,sendNativeCalendarForegroundUpdate(
                        db,coordinator,writer,access,reversal,{true},{auth},wireB))
                    assertEquals(beforeReads+4,wireB.eventReads)
                    assertEquals(3,wireB.writes.size);assertEquals(newB,wireB.writes.last().ifMatch)
                    assertEquals(b.title,wireB.remote?.getString("summary"))
                    assertNull(selectNativeCalendarForegroundUpdate(db,writer,access,
                        writerBoundaryAfterVerifiedSave(newBoundary,reversal)){true})
                }
                assertEquals(aBefore,wireA.exchanges);assertEquals(1,wireA.writes.size)
                assertEquals(a.id,selectNativeCalendarForegroundUpdate(db,writer,access){true}?.eventUid)
            }
        }
    }

    @Test fun canceledManualOpeningNeverCapturesBoundaryWithoutArbiterOwnership()=runBlocking {
        val other=Any()
        GoogleForegroundReadArbiter.acquireManual(other)
        val mainScope=CoroutineScope(coroutineContext+Dispatchers.Main.immediate)
        var captures=0
        val controller=withContext(Dispatchers.Main.immediate){
            GoogleForegroundController(id,mainScope).also{
                it.observe(true,true)
                it.registerWriterManualBoundary{captures++;null}
                assertTrue(it.beginManual())
            }
        }
        try{
            val awaiting=async(Dispatchers.Main.immediate,start=CoroutineStart.UNDISPATCHED){controller.awaitManual()}
            assertFalse(awaiting.isCompleted)
            awaiting.cancelAndJoin()
            withContext(Dispatchers.Main.immediate){
                controller.endManual()
                assertEquals(0,captures);assertNull(controller.writerManualBoundary)
                assertNull(controller.ticket(GoogleForegroundProvider.CALENDAR))
                assertNotNull(controller.localObservationToken())
            }
            val otherStillOwns=async(start=CoroutineStart.UNDISPATCHED){GoogleForegroundReadArbiter.read({true}){9}}
            assertFalse(otherStillOwns.isCompleted)
            GoogleForegroundReadArbiter.releaseManual(other)
            assertEquals(9,withTimeout(5000){otherStillOwns.await()})
        }finally{
            GoogleForegroundReadArbiter.releaseManual(other)
            withContext(Dispatchers.Main.immediate){controller.dispose()}
        }
    }

    @Test fun foregroundWriterConditionalPatchRequiresOwnReservationAndReadback() {
        val event=Event(title="Writer runtime",date=first.plusDays(3),start=LocalTime.of(9,0),
            end=LocalTime.of(10,0),category=Category.SIGHTSEEING)
        val wire=PlanWireFixture(event.id)
        open().withFixture{db->
            withEstablishedWriterUpdate(db,wire,event){writer,_,access,candidate->
                val dao=db.travelDao()
                val prior=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,candidate.remoteId))
                val session=writerSession(wire,writer,access,candidate)
                try {
                    assertFalse(session.permitsExplicitMutation())
                    val runtime=RoomTripCalendarPlanRuntime(db,coordinator,account,session)
                    val before=wire.exchanges
                    assertTrue(runCatching{session.createCalendarAfterApproval(true)}.isFailure)
                    assertTrue(runCatching{session.readChangesAfterApproval(true)}.isFailure)
                    val derived=checkNotNull(RoomTripCalendarMutationStore(db,coordinator,account,session).foregroundUpdateApproval(candidate))
                    assertEquals(TripCalendarMutationResult.REVIEW,runtime.saveAfterApproval(derived){true})
                    assertEquals(before,wire.exchanges)
                    val reads=wire.eventReads
                    assertEquals(TripCalendarMutationResult.SAVED,runtime.saveForegroundUpdate(candidate))
                    assertEquals(reads+2,wire.eventReads)
                    assertEquals(2,wire.writes.size)
                    assertEquals(GoogleCalendarMethod.PATCH,wire.writes.last().method)
                    assertEquals(prior.remoteEtag,wire.writes.last().ifMatch)
                    val saved=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,candidate.remoteId))
                    assertNull(saved.pendingKey);assertNull(saved.pendingPlanIntent)
                    assertNotEquals(prior.remoteEtag,saved.remoteEtag)
                    assertEquals(wire.remote?.getString("etag"),saved.remoteEtag)
                    assertEquals("Authorized ongoing native edit",wire.remote?.getString("summary"))
                    assertNull(selectNativeCalendarForegroundUpdate(db,writer,access){true})
                    val exchanges=wire.exchanges
                    assertEquals(TripCalendarMutationResult.REVIEW,runtime.saveForegroundUpdate(candidate))
                    assertEquals(exchanges,wire.exchanges);assertEquals(saved,dao.calendarMutationJournal(id,binding.accountKey,calendar,candidate.remoteId))
                }finally{session.disconnect()}
            }
        }
    }

    @Test fun foregroundWriterConflictHoldsWithoutSecondPatchOrReadback() {
        val event=Event(title="Writer conflict",date=first.plusDays(3),start=LocalTime.of(9,0),
            end=LocalTime.of(10,0),category=Category.SIGHTSEEING)
        val wire=PlanWireFixture(event.id)
        open().withFixture{db->
            withEstablishedWriterUpdate(db,wire,event){writer,_,access,candidate->
                val dao=db.travelDao();val prior=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,candidate.remoteId))
                val session=writerSession(wire,writer,access,candidate)
                try {
                    val runtime=RoomTripCalendarPlanRuntime(db,coordinator,account,session)
                    wire.conflict=true
                    val reads=wire.eventReads
                    assertEquals(TripCalendarMutationResult.CONFLICT,runtime.saveForegroundUpdate(candidate))
                    assertEquals(reads+1,wire.eventReads);assertEquals(2,wire.writes.size)
                    val pending=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,candidate.remoteId))
                    assertNotNull(pending.pendingKey);assertEquals(prior.receiptCells,pending.receiptCells)
                    assertEquals(prior.remoteEtag,pending.remoteEtag)
                    assertNull(selectNativeCalendarForegroundUpdate(db,writer,access){true})
                    val exchanges=wire.exchanges
                    assertEquals(TripCalendarMutationResult.REVIEW,runtime.saveForegroundUpdate(candidate))
                    assertEquals(exchanges,wire.exchanges)
                    assertEquals(pending,dao.calendarMutationJournal(id,binding.accountKey,calendar,candidate.remoteId))
                }finally{session.disconnect()}
            }
        }
    }

    @Test fun foregroundWriterRevalidatesNewInboundHoldAtReservationBoundary() {
        val event=Event(title="Writer staged race",date=first.plusDays(3),start=LocalTime.of(9,0),
            end=LocalTime.of(10,0),category=Category.SIGHTSEEING)
        val wire=PlanWireFixture(event.id)
        open().withFixture{db->
            withEstablishedWriterUpdate(db,wire,event){writer,_,access,candidate->
                val dao=db.travelDao();val prior=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,candidate.remoteId))
                val session=writerSession(wire,writer,access,candidate)
                try {
                    val runtime=RoomTripCalendarPlanRuntime(db,coordinator,account,session)
                    wire.afterEventRead={
                        // A committed synthetic inbound hold after the exact prewrite GET but
                        // before reservation. A fresh transaction must not trust the old selection.
                        val journal=RoomTripCalendarInboundJournal(db,coordinator,account,session)
                        val revision=TripRepository(dao).workspace(id).calendar.revision
                        val lease=checkNotNull(journal.begin(binding))
                        val observation=checkNotNull(journal.readLeaseReceipts(lease,revision)).getValue(candidate.remoteId)
                        val baseFields=checkNotNull(TripCalendarSyncPlan.receiptMirrorCreateRequest(binding,observation.base)).body-"id"
                        val remote=TripCalendarEventRead.Present(calendar,candidate.remoteId,"\"staged-race\"",
                            candidate.remoteId,false,false,false,true,baseFields+("summary" to "Conflicting remote"))
                        val page=TripCalendarInboundPage.Data(inboundRequest(null),calendar,listOf(remote),null,"writer-race-sync")
                        assertEquals(TripCalendarInboundStage.STAGED,journal.stage(lease,listOf(page),workspaceRevision=revision))
                    }
                    assertEquals(TripCalendarMutationResult.REVIEW,runtime.saveForegroundUpdate(candidate))
                    assertEquals(1,wire.writes.size)
                    assertEquals(prior,dao.calendarMutationJournal(id,binding.accountKey,calendar,candidate.remoteId))
                    assertNotNull(dao.calendarInboundCheckpoint(id,binding.accountKey,calendar)?.stagedNotices)
                    assertNull(selectNativeCalendarForegroundUpdate(db,writer,access){true})
                }finally{session.disconnect()}
            }
        }
    }

    @Test fun foregroundWriterFinalRoomCheckRejectsEditDuringPostConfirmFullPermissionLookup() {
        val event=Event(title="Writer final gate race",date=first.plusDays(3),start=LocalTime.of(9,0),
            end=LocalTime.of(10,0),category=Category.SIGHTSEEING)
        val wire=PlanWireFixture(event.id);val remoteId=stableVueltyGoogleEventId(id,event.id)
        open().withFixture{db->
            val dao=db.travelDao()
            var armed=false;var pendingLookups=0;var injected=false
            val beforeVerifiedBinding:()->Unit={
                if(armed&&dao.calendarMutationJournal(id,binding.accountKey,calendar,remoteId)?.pendingKey!=null){
                    pendingLookups++
                    // Every permission.current performs two binding lookups. Post-reserve:
                    // coordinator admission 1/2, allows 3/4, first Room-confirm admission 5/6,
                    // then the full writer claim 7/8. Inject at 7, AFTER the first Room confirm.
                    if(pendingLookups==7){
                        injected=true
                        val repo=TripRepository(dao);val old=repo.workspace(id).calendar
                        val newer=old.events.map{if(it.id==event.id)it.copy(title="Edit during final permission check")else it}
                        assertTrue(repo.persistManualClockEdit(id,event.id,CalendarSnapshot(old.revision+1,newer),emptySet()))
                    }
                }
            }
            withEstablishedWriterUpdate(db,wire,event,beforeVerifiedBinding){writer,_,access,candidate->
                val prior=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,remoteId))
                val session=writerSession(wire,writer,access,candidate)
                try {
                    val runtime=RoomTripCalendarPlanRuntime(db,coordinator,account,session)
                    val reads=wire.eventReads;armed=true
                    assertEquals(TripCalendarMutationResult.PENDING,runtime.saveForegroundUpdate(candidate))
                    assertTrue(injected);assertTrue(pendingLookups>=7)
                    assertEquals(reads+1,wire.eventReads);assertEquals(1,wire.writes.size)
                    val pending=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,remoteId))
                    assertNotNull(pending.pendingKey);assertEquals(prior.remoteEtag,pending.remoteEtag)
                    assertEquals("Edit during final permission check",dao.event(id,event.id)?.title)
                    armed=false
                    assertNull(selectNativeCalendarForegroundUpdate(db,writer,access){true})
                    val exchanges=wire.exchanges
                    assertEquals(TripCalendarMutationResult.REVIEW,runtime.saveForegroundUpdate(candidate))
                    assertEquals(exchanges,wire.exchanges)
                    assertEquals(pending,dao.calendarMutationJournal(id,binding.accountKey,calendar,remoteId))
                }finally{session.disconnect()}
            }
        }
    }

    @Test fun foregroundWriterClaimWithoutActualWireReadbackCannotCommitFabricatedReceipt() {
        val event=Event(title="Writer proof adversary",date=first.plusDays(3),start=LocalTime.of(9,0),
            end=LocalTime.of(10,0),category=Category.SIGHTSEEING)
        val wire=PlanWireFixture(event.id)
        open().withFixture{db->
            withEstablishedWriterUpdate(db,wire,event){writer,_,access,candidate->
                val dao=db.travelDao();val prior=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,candidate.remoteId))
                val session=writerSession(wire,writer,access,candidate)
                try {
                    val store=RoomTripCalendarMutationStore(db,coordinator,account,session)
                    val approval=checkNotNull(store.foregroundUpdateApproval(candidate))
                    val expected=store.snapshot(candidate.binding,candidate.remoteId)
                    val request=checkNotNull(TripCalendarSyncPlan.ordinaryPlanRequest(candidate.binding,approval.event,approval.previous,"ALL"))
                    val intent=TripCalendarMutationIntent(candidate.binding,approval.event,candidate.remoteId,approval.previous,
                        request,checkNotNull(expected.ownership),checkNotNull(expected.access),"ALL")
                    val exchanges=wire.exchanges
                    assertTrue(store.reserveWithReview(intent,expected){true})
                    assertTrue(store.confirmReservedForWire(intent,expected))
                    assertTrue(store.claimFreshWriterReservation(intent,expected))
                    val pending=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,candidate.remoteId))
                    assertNotNull(pending.pendingKey)
                    val fabricated=TripCalendarEventReceipt(candidate.binding,approval.event,candidate.remoteId,"\"fabricated-new-tag\"")
                    assertFalse(store.commitWithReview(intent,expected,fabricated){true})
                    assertFalse(store.commitWithReview(intent,expected,fabricated){true})
                    assertEquals(pending,dao.calendarMutationJournal(id,binding.accountKey,calendar,candidate.remoteId))
                    assertEquals(prior.remoteEtag,pending.remoteEtag)
                    assertEquals(exchanges,wire.exchanges);assertEquals(1,wire.writes.size)
                    assertNull(selectNativeCalendarForegroundUpdate(db,writer,access){true})
                }finally{session.disconnect()}
            }
        }
    }

    @Test fun foregroundWriterFailedReadbackConsumesAckAndDeniesDirectRetry() {
        val event=Event(title="Writer failed readback",date=first.plusDays(3),start=LocalTime.of(9,0),
            end=LocalTime.of(10,0),category=Category.SIGHTSEEING)
        val wire=PlanWireFixture(event.id)
        open().withFixture{db->
            withEstablishedWriterUpdate(db,wire,event){writer,_,access,candidate->
                val dao=db.travelDao();val prior=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,candidate.remoteId))
                val session=writerSession(wire,writer,access,candidate)
                try {
                    val store=RoomTripCalendarMutationStore(db,coordinator,account,session)
                    val approval=checkNotNull(store.foregroundUpdateApproval(candidate))
                    val expected=store.snapshot(candidate.binding,candidate.remoteId)
                    val owner=checkNotNull(expected.ownership);val old=checkNotNull(approval.previous)
                    val request=checkNotNull(TripCalendarSyncPlan.ordinaryPlanRequest(candidate.binding,approval.event,old,"ALL"))
                    val intent=TripCalendarMutationIntent(candidate.binding,approval.event,candidate.remoteId,old,
                        request,owner,checkNotNull(expected.access),"ALL")
                    val labels=TripCalendarCreateWire.readLabels(candidate.binding)
                    val readEvent=TripCalendarCreateWire.readEvent(candidate.binding,candidate.remoteId)
                    assertNotNull(TripCalendarCreateWire.decodeLabels(session.mirrorRead(owner,candidate.binding,approval.event,labels),candidate.binding,owner))
                    val base=checkNotNull(TripCalendarSyncPlan.ordinaryPlanCreateRequest(candidate.binding,old.base,"ALL"))
                    val observed=TripCalendarCreateWire.decodeEvent(session.mirrorRead(owner,candidate.binding,approval.event,readEvent),
                        candidate.binding,candidate.remoteId,base) as TripCalendarEventRead.Present
                    assertEquals(old.etag,observed.etag);assertEquals(base.body-"id",observed.projectedFields)
                    assertTrue(store.reserveWithReview(intent,expected){true})
                    val reply=TripCalendarCreateWire.reply(session.planWrite(coordinator,account,intent,expected,store){true})
                    assertEquals(200,reply.status);assertNotNull(reply.etag);assertEquals(2,wire.writes.size)
                    val pending=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,candidate.remoteId))
                    assertNotNull(pending.pendingKey);assertEquals(prior.remoteEtag,pending.remoteEtag)
                    assertTrue(store.confirmReservedForWire(intent,expected))
                    val reads=wire.eventReads
                    wire.afterEventRead={throw IOException("synthetic failed readback")}
                    val failure=runCatching{session.mirrorRead(owner,candidate.binding,approval.event,readEvent)}.exceptionOrNull()
                    assertTrue(failure is IOException);assertEquals("synthetic failed readback",failure?.message)
                    assertEquals(reads+1,wire.eventReads)
                    wire.afterEventRead={}
                    val exchanges=wire.exchanges
                    // The fake remote now really has the new value, but the same writer session's
                    // readback admission is consumed. A direct second GET cannot mint proof.
                    val retry=runCatching{session.mirrorRead(owner,candidate.binding,approval.event,readEvent)}.exceptionOrNull()
                    assertTrue(retry is IOException);assertEquals("Foreground readback already consumed or not acknowledged",retry?.message)
                    assertEquals(exchanges,wire.exchanges)
                    val realTag=checkNotNull(reply.etag)
                    assertEquals(realTag,wire.remote?.getString("etag"))
                    val unproved=TripCalendarEventReceipt(candidate.binding,approval.event,candidate.remoteId,realTag)
                    assertFalse(store.commitWithReview(intent,expected,unproved){true})
                    assertEquals(pending,dao.calendarMutationJournal(id,binding.accountKey,calendar,candidate.remoteId))
                    assertEquals(exchanges,wire.exchanges);assertEquals(2,wire.writes.size)
                    assertNull(selectNativeCalendarForegroundUpdate(db,writer,access){true})
                }finally{session.disconnect()}
            }
        }
    }

    @Test fun foregroundWriterLostAcknowledgementHoldsWithoutAutomaticReadbackOrReplay() {
        val event=Event(title="Writer lost reply",date=first.plusDays(3),start=LocalTime.of(9,0),
            end=LocalTime.of(10,0),category=Category.SIGHTSEEING)
        val wire=PlanWireFixture(event.id)
        open().withFixture{db->
            withEstablishedWriterUpdate(db,wire,event){writer,_,access,candidate->
                val dao=db.travelDao();val prior=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,candidate.remoteId))
                val session=writerSession(wire,writer,access,candidate)
                try {
                    val runtime=RoomTripCalendarPlanRuntime(db,coordinator,account,session)
                    wire.lost=true
                    val reads=wire.eventReads
                    assertEquals(TripCalendarMutationResult.PENDING,runtime.saveForegroundUpdate(candidate))
                    assertEquals(reads+1,wire.eventReads);assertEquals(2,wire.writes.size)
                    val pending=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,candidate.remoteId))
                    assertNotNull(pending.pendingKey);assertEquals(prior.remoteEtag,pending.remoteEtag)
                    assertNotEquals(prior.remoteEtag,wire.remote?.getString("etag"))
                    assertNull(selectNativeCalendarForegroundUpdate(db,writer,access){true})
                    val exchanges=wire.exchanges
                    assertEquals(TripCalendarMutationResult.REVIEW,runtime.saveForegroundUpdate(candidate))
                    assertEquals(exchanges,wire.exchanges)
                    assertEquals(pending,dao.calendarMutationJournal(id,binding.accountKey,calendar,candidate.remoteId))
                }finally{session.disconnect()}
            }
        }
    }

    @Test fun foregroundWriterRevocationBeforeAndAfterPatchStopsWithoutReplay() {
        val event=Event(title="Writer revoked",date=first.plusDays(3),start=LocalTime.of(9,0),
            end=LocalTime.of(10,0),category=Category.SIGHTSEEING)
        val wire=PlanWireFixture(event.id)
        open().withFixture{db->
            withEstablishedWriterUpdate(db,wire,event){writer,scope,access,candidate->
                val dao=db.travelDao();val prior=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,candidate.remoteId))
                val session=writerSession(wire,writer,access,candidate)
                try {
                    wire.afterEventRead={assertTrue(writer.disable(scope))}
                    assertEquals(TripCalendarMutationResult.REVIEW,RoomTripCalendarPlanRuntime(db,coordinator,account,session).saveForegroundUpdate(candidate))
                    assertEquals(1,wire.writes.size)
                    assertEquals(prior,dao.calendarMutationJournal(id,binding.accountKey,calendar,candidate.remoteId))
                }finally{session.disconnect()}
                wire.afterEventRead={}
                assertTrue(writer.enabledAfterExplicitApproval(checkNotNull(writer.beginExplicitEnrollment(scope){true}),{true}){true})
                val nextAccess=checkNotNull(writer.load(scope){true})
                assertNull(selectNativeCalendarForegroundUpdate(db,writer,access){true})
                val next=checkNotNull(selectNativeCalendarForegroundUpdate(db,writer,nextAccess){true})
                val nextSession=writerSession(wire,writer,nextAccess,next)
                try {
                    val runtime=RoomTripCalendarPlanRuntime(db,coordinator,account,nextSession)
                    wire.duringPatch={assertTrue(writer.disable(scope))}
                    val reads=wire.eventReads
                    assertEquals(TripCalendarMutationResult.PENDING,runtime.saveForegroundUpdate(next))
                    assertEquals(reads+1,wire.eventReads);assertEquals(2,wire.writes.size)
                    val pending=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,candidate.remoteId))
                    assertNotNull(pending.pendingKey);assertEquals(prior.remoteEtag,pending.remoteEtag)
                    val exchanges=wire.exchanges
                    assertEquals(TripCalendarMutationResult.REVIEW,runtime.saveForegroundUpdate(next))
                    assertEquals(exchanges,wire.exchanges)
                    assertEquals(pending,dao.calendarMutationJournal(id,binding.accountKey,calendar,candidate.remoteId))
                }finally{nextSession.disconnect()}
            }
        }
    }

    private fun prepareNewerNativeSentPatch(db:TravelDatabase,event:Event,wire:PlanWireFixture):
        Triple<TripGoogleForegroundOrigin,VueltyGoogleCalendarSession,TripCalendarJournalRow>{
        nativeTrip(db);val dao=db.travelDao();val repo=TripRepository(dao)
        manuallyCreateNative(repo,event);resolveNativeTiming(repo,event)
        val origin=checkNotNull(dao.googleForegroundOriginAfterApproval(checkNotNull(dao.trip(id))))
        val session=wire.connected();val runtime=RoomTripCalendarCreateRuntime(db,coordinator,account,session)
        assertEquals(TripCalendarMutationResult.SAVED,runtime.createAfterApproval(checkNotNull(choices(db,session).rows.single().approval)))
        val sent=event.copy(title="Sent exact plan")
        assertTrue(repo.persistManualClockEdit(id,event.id,CalendarSnapshot(repo.workspace(id).calendar.revision+1,listOf(sent)),emptySet()))
        var current=true;wire.duringPatch={current=false}
        assertEquals(TripCalendarMutationResult.PENDING,runtime.createAfterApproval(checkNotNull(choices(db,session).rows.single().approval)){current})
        val pending=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,stableVueltyGoogleEventId(id,event.id)))
        assertNotNull(pending.pendingKey);assertNotNull(pending.pendingPlanIntent);assertNotNull(pending.receiptCells)
        val newer=sent.copy(title="Newer local plan")
        assertTrue(repo.persistManualClockEdit(id,event.id,CalendarSnapshot(repo.workspace(id).calendar.revision+1,listOf(newer)),emptySet()))
        assertEquals(2,wire.writes.size)
        return Triple(origin,session,pending)
    }

    @Test fun explicitNativeSentPatchReadbackAdvancesOnlySentReceiptAfterReopen(){
        val event=Event(title="Sent patch fixture",date=first.plusDays(3),start=LocalTime.of(9,0),
            end=LocalTime.of(10,0),category=Category.SIGHTSEEING)
        val wire=PlanWireFixture(event.id);val remoteId=stableVueltyGoogleEventId(id,event.id)
        lateinit var origin:TripGoogleForegroundOrigin
        lateinit var pending:TripCalendarJournalRow
        open().withFixture{db->
            val setup=prepareNewerNativeSentPatch(db,event,wire)
            origin=setup.first;pending=setup.third;setup.second.disconnect()
        }
        open().withFixture{db->
            val dao=db.travelDao();val session=wire.connected()
            val recovery=RoomNativeSentPatchRecoveryRuntime(db,coordinator,account,session)
            val before=checkNotNull(dao.readSyncAnchor(id))
            val owner=checkNotNull(bindingMemory.load())
            val calls=wire.exchanges;val reads=wire.eventReads
            val review=checkNotNull(recovery.review(binding,origin,event.id,owner))
            assertEquals("Sent exact plan",review.sent.title)
            assertEquals("Newer local plan",dao.event(id,event.id)?.title)
            assertEquals(pending.pendingKey,review.pendingFingerprint)
            assertEquals(pending.remoteEtag,review.previous.etag)
            assertEquals(calls,wire.exchanges)
            assertEquals(TripCalendarMutationResult.REVIEW,recovery.resolveAfterExplicitReadApproval(review,false){true})
            assertEquals(TripCalendarMutationResult.REVIEW,recovery.resolveAfterExplicitReadApproval(review.copy(pendingFingerprint="0".repeat(64)),true){true})
            assertEquals(calls,wire.exchanges)
            // Mark the exact event GET response boundary. After it, the fresh check and
            // pre-transaction check succeed; cancellation is injected only at final Room commit.
            var readbackReturned=false;var postReadChecks=0
            wire.afterEventRead={readbackReturned=true}
            assertEquals(TripCalendarMutationResult.PENDING,recovery.resolveAfterExplicitReadApproval(review,true){
                !readbackReturned || ++postReadChecks < 3
            })
            wire.afterEventRead={}
            assertEquals(3,postReadChecks)
            assertEquals(calls+2,wire.exchanges);assertEquals(reads+1,wire.eventReads)
            assertEquals(2,wire.writes.size)
            assertEquals(pending,dao.calendarMutationJournal(id,binding.accountKey,calendar,remoteId))
            assertEquals(before,dao.readSyncAnchor(id))
            assertEquals(TripCalendarLocalOutboxStatus.Held(TripCalendarLocalOutboxStatus.Reason.PENDING_MUTATION),
                RoomTripCalendarLocalOutbox(db).read(binding,origin){true})
            // Fresh explicit approval may repeat only verification GETs, never the PATCH.
            assertEquals(review,recovery.review(binding,origin,event.id,owner))
            assertEquals(TripCalendarMutationResult.SAVED,recovery.resolveAfterExplicitReadApproval(review,true){true})
            val result=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,remoteId))
            assertNull(result.pendingKey);assertNull(result.pendingPlanIntent);assertEquals(pending.sourceMode,result.sourceMode)
            assertEquals(checkNotNull(wire.remote).getString("etag"),result.remoteEtag)
            val latest=RoomTripCalendarMutationStore(db,coordinator,account,session).snapshot(binding,remoteId)
            assertEquals(review.sent,latest.receipt?.base)
            assertEquals("Newer local plan",latest.current?.title)
            assertEquals(before,dao.readSyncAnchor(id))
            assertEquals(TripCalendarLocalOutboxStatus.ChangesToReview(1),RoomTripCalendarLocalOutbox(db).read(binding,origin){true})
            assertEquals(2,wire.writes.size);assertEquals(calls+4,wire.exchanges);assertEquals(reads+2,wire.eventReads)
            assertNull(recovery.review(binding,origin,event.id,owner))
            assertEquals(TripCalendarMutationResult.REVIEW,recovery.resolveAfterExplicitReadApproval(review,true){true})
            assertEquals(calls+4,wire.exchanges);assertEquals(result,dao.calendarMutationJournal(id,binding.accountKey,calendar,remoteId))
            session.disconnect()
        }
    }

    @Test fun explicitNativeSentPatchReadbackHoldsConflictsAndConcurrentNewerEdit(){
        val event=Event(title="Sent conflict fixture",date=first.plusDays(3),start=LocalTime.of(9,0),
            end=LocalTime.of(10,0),category=Category.SIGHTSEEING)
        val wire=PlanWireFixture(event.id);val remoteId=stableVueltyGoogleEventId(id,event.id)
        open().withFixture{db->
            val (origin,session,pending)=prepareNewerNativeSentPatch(db,event,wire)
            val dao=db.travelDao();val repo=TripRepository(dao)
            val recovery=RoomNativeSentPatchRecoveryRuntime(db,coordinator,account,session)
            val owner=checkNotNull(bindingMemory.load())
            val review=checkNotNull(recovery.review(binding,origin,event.id,owner))
            val exact=JSONObject(checkNotNull(wire.remote).toString())
            val original=checkNotNull(dao.readSyncAnchor(id))
            val bad=listOf(null,JSONObject(exact.toString()).put("etag",review.previous.etag),
                JSONObject(exact.toString()).put("summary","Different provider edit"),
                JSONObject(exact.toString()).put("etag","malformed"),
                JSONObject(exact.toString()).put("attendees",org.json.JSONArray().put(JSONObject().put("email","fixture@example.invalid"))))
            for(observation in bad){
                wire.remote=observation
                assertEquals(TripCalendarMutationResult.PENDING,recovery.resolveAfterExplicitReadApproval(review,true){true})
                assertEquals(pending,dao.calendarMutationJournal(id,binding.accountKey,calendar,remoteId))
                assertEquals(original,dao.readSyncAnchor(id));assertEquals(2,wire.writes.size)
            }
            wire.remote=exact
            val calls=wire.exchanges
            wire.afterEventRead={
                val workspace=repo.workspace(id).calendar
                val changed=workspace.events.single().copy(title="Changed during verification")
                assertTrue(repo.persistManualClockEdit(id,event.id,CalendarSnapshot(workspace.revision+1,listOf(changed)),emptySet()))
            }
            assertEquals(TripCalendarMutationResult.PENDING,recovery.resolveAfterExplicitReadApproval(review,true){true})
            wire.afterEventRead={}
            assertEquals(calls+2,wire.exchanges)
            assertEquals(pending,dao.calendarMutationJournal(id,binding.accountKey,calendar,remoteId))
            assertEquals("Changed during verification",dao.event(id,event.id)?.title)
            assertEquals(2,wire.writes.size)
            assertEquals(TripCalendarMutationResult.REVIEW,recovery.resolveAfterExplicitReadApproval(review,true){true})
            assertEquals(calls+2,wire.exchanges)
            val fresh=checkNotNull(recovery.review(binding,origin,event.id,owner))
            assertNotEquals(review,fresh)
            val latest=checkNotNull(dao.readSyncAnchor(id))
            assertEquals(TripCalendarMutationResult.SAVED,recovery.resolveAfterExplicitReadApproval(fresh,true){true})
            assertEquals(latest,dao.readSyncAnchor(id));assertEquals(calls+4,wire.exchanges)
            assertEquals(2,wire.writes.size)
            session.disconnect()
        }
    }

    @Test fun explicitNativeSentPatchReadbackRejectsMalformedFingerprintStagedInboundAndWrongScope(){
        val event=Event(title="Sent hold fixture",date=first.plusDays(3),start=LocalTime.of(9,0),
            end=LocalTime.of(10,0),category=Category.SIGHTSEEING)
        val wire=PlanWireFixture(event.id);val remoteId=stableVueltyGoogleEventId(id,event.id)
        open().withFixture{db->
            val (origin,session,pending)=prepareNewerNativeSentPatch(db,event,wire)
            val dao=db.travelDao();val recovery=RoomNativeSentPatchRecoveryRuntime(db,coordinator,account,session)
            val owner=checkNotNull(bindingMemory.load())
            val review=checkNotNull(recovery.review(binding,origin,event.id,owner))
            val calls=wire.exchanges
            assertNull(recovery.review(binding.copy(accountKey="1".repeat(64)),origin,event.id,owner))
            assertNull(recovery.review(binding,origin.copy(generation=UUID.randomUUID().toString()),event.id,owner))
            assertNull(recovery.review(binding,origin,event.id,owner.copy(etag="\"different-owner\"")))
            val malformed=pending.copy(pendingKey="0".repeat(64))
            assertEquals(1,dao.updateCalendarMutationJournal(malformed))
            assertNull(recovery.review(binding,origin,event.id,owner))
            assertEquals(TripCalendarMutationResult.REVIEW,recovery.resolveAfterExplicitReadApproval(review,true){true})
            assertEquals(malformed,dao.calendarMutationJournal(id,binding.accountKey,calendar,remoteId))
            assertEquals(1,dao.updateCalendarMutationJournal(pending))
            // Synthetic persisted hold, not a new provider notice or cursor advancement.
            val notice=TripCalendarInboundNotice(event.id,remoteId,TripCalendarInboundNoticeKind.CANCELLED,
                null,null)
            val checkpoint=TripCalendarInboundCheckpointRow(id,binding.accountKey,calendar,"fixture-hold",1,
                "a".repeat(64),checkNotNull(TripCalendarInboundProjection.encode(listOf(notice))),"b".repeat(64))
            dao.insertCalendarInboundCheckpoint(checkpoint)
            assertNull(recovery.review(binding,origin,event.id,owner))
            assertEquals(TripCalendarMutationResult.REVIEW,recovery.resolveAfterExplicitReadApproval(review,true){true})
            assertEquals(checkpoint,dao.calendarInboundCheckpoint(id,binding.accountKey,calendar))
            assertEquals(pending,dao.calendarMutationJournal(id,binding.accountKey,calendar,remoteId))
            assertEquals("Newer local plan",dao.event(id,event.id)?.title)
            assertEquals(calls,wire.exchanges);assertEquals(2,wire.writes.size)
            session.disconnect()
        }
    }

    @Test fun explicitNativeSentPatchReadbackRejectsRecreatedEventAndRetiredTrip(){
        val event=Event(title="Sent origin fixture",date=first.plusDays(3),start=LocalTime.of(9,0),
            end=LocalTime.of(10,0),category=Category.SIGHTSEEING)
        val wire=PlanWireFixture(event.id);val remoteId=stableVueltyGoogleEventId(id,event.id)
        open().withFixture{db->
            val (origin,session,pending)=prepareNewerNativeSentPatch(db,event,wire)
            val dao=db.travelDao();val repo=TripRepository(dao)
            val recovery=RoomNativeSentPatchRecoveryRuntime(db,coordinator,account,session)
            val owner=checkNotNull(bindingMemory.load())
            val review=checkNotNull(recovery.review(binding,origin,event.id,owner))
            val calls=wire.exchanges
            val native=checkNotNull(dao.nativeCalendarOrigin(id,event.id))
            assertTrue(repo.persist(id,CalendarSnapshot(repo.workspace(id).calendar.revision+1,emptyList()),emptySet()))
            manuallyCreateNative(repo,event);resolveNativeTiming(repo,event)
            assertNotEquals(native,dao.nativeCalendarOrigin(id,event.id))
            assertNull(recovery.review(binding,origin,event.id,owner))
            assertEquals(TripCalendarMutationResult.REVIEW,recovery.resolveAfterExplicitReadApproval(review,true){true})
            assertEquals(pending,dao.calendarMutationJournal(id,binding.accountKey,calendar,remoteId))
            assertEquals(1,dao.deleteTrip(id))
            nativeTrip(db);manuallyCreateNative(repo,event);resolveNativeTiming(repo,event)
            val replacement=checkNotNull(dao.googleForegroundOriginAfterApproval(checkNotNull(dao.trip(id))))
            assertNotEquals(origin,replacement)
            assertNull(recovery.review(binding,replacement,event.id,owner))
            assertEquals(TripCalendarMutationResult.REVIEW,recovery.resolveAfterExplicitReadApproval(review,true){true})
            assertNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,remoteId))
            assertNotNull(dao.retiredCalendarMutationScope(retiredCalendarScope(id,binding.accountKey,calendar,remoteId)))
            assertEquals(calls,wire.exchanges);assertEquals(2,wire.writes.size)
            session.disconnect()
        }
    }


    @Test fun foregroundReadSessionCannotReserveOrTransmitManualCalendarPlanUpdate(){
        val event=Event(title="Read only session fixture",date=first.plusDays(3),start=LocalTime.of(9,0),
            end=LocalTime.of(10,0),category=Category.SIGHTSEEING)
        val wire=PlanWireFixture(event.id);val remoteId=stableVueltyGoogleEventId(id,event.id)
        open().withFixture{db->
            nativeTrip(db);val dao=db.travelDao();val repo=TripRepository(dao)
            manuallyCreateNative(repo,event);resolveNativeTiming(repo,event)
            val manual=wire.connected()
            val manualRuntime=RoomTripCalendarCreateRuntime(db,coordinator,account,manual)
            assertEquals(TripCalendarMutationResult.SAVED,manualRuntime.createAfterApproval(checkNotNull(choices(db,manual).rows.single().approval)))
            val prior=checkNotNull(dao.calendarMutationJournal(id,binding.accountKey,calendar,remoteId))
            val changed=event.copy(title="Local edit not authorized for foreground write")
            assertTrue(repo.persistManualClockEdit(id,event.id,CalendarSnapshot(repo.workspace(id).calendar.revision+1,listOf(changed)),emptySet()))
            manual.disconnect()
            val read=VueltyGoogleCalendarSession.fromForegroundReadConsent(setOf(VUELTY_GOOGLE_CALENDAR_SCOPE),
                "synthetic-token",{true},wire)
            val oldOwner=checkNotNull(bindingMemory.load())
            val owner=coordinator.reconnectRetained(account,oldOwner,read,{true}){500L}
            assertFalse(read.permitsExplicitMutation())
            val store=RoomTripCalendarMutationStore(db,coordinator,account,read)
            val runtime=RoomTripCalendarCreateRuntime(db,coordinator,account,read)
            val approval=checkNotNull(choices(db,read).rows.single().approval)
            val expected=store.snapshot(binding,remoteId)
            val desired=checkNotNull(TripCalendarSyncPlan.ordinaryPlanRequest(binding,approval.event,approval.previous,"ALL"))
            val intent=TripCalendarMutationIntent(binding,approval.event,remoteId,approval.previous,desired,owner,
                checkNotNull(expected.access),"ALL")
            assertEquals(TripCalendarHttpMethod.PATCH,desired.method)
            val calls=wire.exchanges;val anchor=checkNotNull(dao.readSyncAnchor(id))
            assertEquals(TripCalendarMutationResult.REVIEW,runtime.createAfterApproval(approval))
            assertEquals(TripCalendarMutationResult.REVIEW,RoomTripCalendarPlanRuntime(db,coordinator,account,read).saveAfterApproval(approval){true})
            assertFalse(store.reserve(intent,expected))
            try{read.planWrite(coordinator,account,intent,expected,store){true};fail("Read session accepted PATCH")}
            catch(expectedFailure:IOException){assertTrue(expectedFailure.message.orEmpty().contains("read-only"))}
            assertEquals(calls,wire.exchanges);assertEquals(1,wire.writes.size)
            assertEquals(prior,dao.calendarMutationJournal(id,binding.accountKey,calendar,remoteId))
            assertEquals(anchor,dao.readSyncAnchor(id));assertEquals(changed.title,dao.event(id,event.id)?.title)
            read.disconnect()
        }
    }

}
