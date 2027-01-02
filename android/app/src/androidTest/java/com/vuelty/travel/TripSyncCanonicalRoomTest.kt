package com.vuelty.travel

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TripSyncCanonicalRoomTest {
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private val dbName="canonical-sync-fixture-${UUID.randomUUID()}"
    private val id="canonical-trip"
    private val first=LocalDate.of(2031,6,1)
    private val last=first.plusDays(6)
    private val trip=DriveSyncTrip(id,"Fixture",first,last,"City",1,null,"EUR","ALL")
    private val binding=TripSyncIntegration.Binding(id,"canonical-fixture-file",
        TripSyncIntegration.Format.GOOGLE_SHEETS,"fixture-canonical-nonce")
    private fun event(uid:String,days:Long,title:String,locked:Boolean=false,
        status:DriveSyncStatus=DriveSyncStatus.PLAN,scenario:String="ALL") : DriveSyncEvent {
        val start=DriveSyncEndpoint(first.plusDays(days),LocalTime.of(9,0),ZoneId.of("Europe/Paris"),ZoneOffset.ofHours(2))
        return DriveSyncEvent(id,uid,start,start.copy(time=LocalTime.of(10,0)),title,
            Category.SIGHTSEEING,DriveTripSyncSchema.lightColor(Category.SIGHTSEEING),"City","Place","Keep notes",
            status,if(locked)DriveSyncPrecision.CONFIRMED else DriveSyncPrecision.PROPOSED,
            scenario,true,1,"walk",locked,false)
    }
    private val legacy=event("legacy-event",0,"Legacy")
    private val lockedEvent=event("locked-event",1,"Protected",true,DriveSyncStatus.CONFIRMED)
    private val added=event("new-event",4,"New event")
    private val conditional=event("conditional-event",3,"Alternative",status=DriveSyncStatus.CONDITIONAL,scenario="ALT")
    private val lodging=TripSyncExtras.Row(TripSyncExtras.Kind.STAY,id,"stay-1",mapOf(
        "check_in" to first.toString(),"check_out" to first.plusDays(1).toString(),"city" to "City",
        "area" to "Area","scenario" to "ALL","status" to "PLAN"),1,false)
    private val budget=TripSyncExtras.Row(TripSyncExtras.Kind.BUDGET,id,"budget-1",mapOf(
        "category" to "FOOD","title" to "Meals","quantity" to "2","unit_price" to "4.5","currency" to "EUR",
        "exchange_rate_ils" to "","actual_amount" to "","status" to "ESTIMATE"),1,false)
    private val checklist=TripSyncExtras.Row(TripSyncExtras.Kind.CHECK,id,"check-1",mapOf(
        "title" to "Prepare","status" to "OPEN","scenario" to "ALL","due_date" to "","notes" to "Keep"),1,false)
    private fun workbook(events:List<DriveSyncEvent>)=TripSyncIntegration.Workbook(DriveSyncSnapshot(trip,events),
        TripSyncExtras.Snapshot(id,first,last,listOf(lodging),listOf(budget),listOf(checklist)))
    private fun raw(row:DriveSyncEvent,withTiming:Boolean): EventRow {
        val interval=if(withTiming)TravelInterval(checkNotNull(row.start.resolved()),checkNotNull(row.end?.resolved()))else null
        return EventRow(id,row.eventUid,row.title,row.start.date.toString(),row.start.time.toString(),
            row.end?.time.toString(),row.category.name,row.location,row.notes,row.locked,interval?.let(TravelIntervalStorage::encode))
    }
    private fun open()=Room.databaseBuilder(context,TravelDatabase::class.java,dbName)
        .addMigrations(TravelDatabase.MIGRATION_1_2,TravelDatabase.MIGRATION_2_3,TravelDatabase.MIGRATION_3_4,TravelDatabase.MIGRATION_4_5,TravelDatabase.MIGRATION_5_6,TravelDatabase.MIGRATION_6_7,TravelDatabase.MIGRATION_7_8,TravelDatabase.MIGRATION_8_9,TravelDatabase.MIGRATION_9_10,TravelDatabase.MIGRATION_10_11,TravelDatabase.MIGRATION_11_12).build()
    private inline fun <R> TravelDatabase.withFixture(block:(TravelDatabase)->R):R =
        try { block(this) } finally { close() }
    @After fun cleanup(){context.deleteDatabase(dbName)}
    private fun create(dao:TravelDao){
        dao.create(TripRow(id,trip.title,trip.destination,first.toString(),last.toString(),1,"","EUR","","",false,0),
            listOf(raw(legacy,false),raw(lockedEvent,true)),
            listOf(StayRow(id,lodging.uid,"Existing Hotel",first.toString(),first.plusDays(1).toString(),"Address","Private reference")))
    }
    private fun stage(repo:TripRepository,from:List<DriveSyncEvent>,to:List<DriveSyncEvent>){
        val anchor=checkNotNull(repo.syncAnchor(id))
        val base=TripSyncIntegration.Base(binding,workbook(from))
        val local=TripSyncIntegration.Local(anchor.trip.revision,workbook(from))
        val remote=TripSyncIntegration.Remote(binding.selectedFileId,binding.format,"fixture-token",workbook(to))
        val review=checkNotNull(repo.prepareSyncDraftReview(anchor,binding,base,local,remote))
        assertEquals(TripSyncDraftResult.STAGED,repo.stageReviewedSyncDraft(anchor,binding,base,local,remote,review.approvalKey))
    }

    @Test fun committedCanonicalRoundtripAndSafeProjectionSurviveReopen() {
        lateinit var key:String
        open().withFixture { db ->
            val dao=db.travelDao();val repo=TripRepository(dao);create(dao)
            val legacyState=repo.canonicalSync(id) as TripSyncCanonicalRead.LegacyUnresolved
            assertEquals(setOf(legacy.eventUid,lockedEvent.eventUid),legacyState.eventIds)
            stage(repo,listOf(legacy,lockedEvent),listOf(legacy,lockedEvent,added,conditional))
            val review=repo.prepareCanonicalSync(id) as TripSyncCanonicalReview.Ready
            key=review.approvalKey
            assertEquals(TripSyncCanonicalResult.INVALID,repo.commitReviewedCanonicalSync(id,"wrong"))
            assertEquals(TripSyncCanonicalResult.COMMITTED,repo.commitReviewedCanonicalSync(id,key))
            assertEquals(3L,dao.trip(id)!!.revision)
            assertEquals(raw(legacy,false),dao.event(id,legacy.eventUid))
            assertEquals(raw(lockedEvent,true),dao.event(id,lockedEvent.eventUid))
            assertEquals(raw(added,true),dao.event(id,added.eventUid))
            assertNull(dao.event(id,conditional.eventUid))
            assertEquals("Private reference",dao.stays(id).single().reference)
            assertEquals(TripSyncCanonicalResult.ALREADY_COMMITTED,repo.commitReviewedCanonicalSync(id,key))
        }
        open().withFixture { db ->
            val dao=db.travelDao();val repo=TripRepository(dao)
            val current=repo.canonicalSync(id) as TripSyncCanonicalRead.Current
            assertEquals(setOf(legacy,lockedEvent,added,conditional),current.workbook.core.events.toSet())
            assertEquals(listOf(lodging),current.workbook.extras.stays)
            assertEquals(listOf(budget),current.workbook.extras.budget)
            assertEquals(listOf(checklist),current.workbook.extras.checklist)
            assertEquals(TripSyncProjection.PENDING_LEGACY_TIMING,current.projection["EVENT" to legacy.eventUid])
            assertEquals(TripSyncProjection.PROJECTED_EVENT,current.projection["EVENT" to added.eventUid])
            assertEquals(TripSyncProjection.PENDING_SCENARIO,current.projection["EVENT" to conditional.eventUid])
            assertEquals(TripSyncProjection.PENDING_LODGING_DETAILS,current.projection["STAY" to lodging.uid])
            assertEquals(TripSyncCanonical.LOCAL_ONLY,current.state.state)
            assertEquals(TripSyncCanonicalResult.ALREADY_COMMITTED,repo.commitReviewedCanonicalSync(id,key))
            val snap=repo.calendar(id)
            assertTrue(repo.persist(id,CalendarSnapshot(snap.revision+1,snap.events.map {
                if(it.id==legacy.eventUid)it.copy(title="Edited locally")else it
            })))
            assertEquals(TripSyncCanonicalRead.Stale,repo.canonicalSync(id))
        }
    }

    @Test fun failureAfterCalendarAndTimingRollsBackRevisionAndBothCanonicalTables() {
        open().withFixture { db ->
            val dao=db.travelDao();val repo=TripRepository(dao);create(dao)
            stage(repo,listOf(legacy,lockedEvent),listOf(legacy,lockedEvent,added,conditional))
            val review=repo.prepareCanonicalSync(id) as TripSyncCanonicalReview.Ready
            db.openHelper.writableDatabase.execSQL("CREATE TRIGGER fail_canonical_fixture BEFORE INSERT ON trip_sync_canonical_rows BEGIN SELECT RAISE(ABORT,'synthetic canonical failure'); END")
            assertTrue(runCatching { repo.commitReviewedCanonicalSync(id,review.approvalKey) }.isFailure)
            assertEquals(1L,dao.trip(id)!!.revision)
            assertNull(dao.event(id,added.eventUid))
            assertNull(dao.syncCanonicalState(id))
            assertTrue(dao.syncCanonicalRows(id).isEmpty())
            assertEquals(TripSyncPersistence.WAITING,dao.syncJournal(id)!!.state)
            db.openHelper.writableDatabase.execSQL("DROP TRIGGER fail_canonical_fixture")
            assertEquals(TripSyncCanonicalResult.COMMITTED,repo.commitReviewedCanonicalSync(id,review.approvalKey))
        }
    }

    @Test fun legacyMissingAndProtectedMismatchBlockCanonicalCommit() {
        open().withFixture { db ->
            val dao=db.travelDao();val repo=TripRepository(dao);create(dao)
            stage(repo,listOf(legacy),listOf(legacy,added))
            assertEquals(TripSyncCanonicalReview.Blocked("LEGACY_ROWS_UNRESOLVED"),repo.prepareCanonicalSync(id))
            assertNull(dao.syncCanonicalState(id))
            assertEquals(1L,dao.trip(id)!!.revision)
            assertEquals(raw(lockedEvent,true),dao.event(id,lockedEvent.eventUid))
        }
    }

    @Test fun newOverlapAndUnknownLegacyClockRemainPendingInsteadOfBooking() {
        open().withFixture { db ->
            val dao=db.travelDao();val repo=TripRepository(dao);create(dao)
            val overlap=event("new-overlap",0,"Overlap")
            stage(repo,listOf(legacy,lockedEvent),listOf(legacy,lockedEvent,overlap))
            val review=repo.prepareCanonicalSync(id) as TripSyncCanonicalReview.Ready
            assertFalse(review.changesCalendar)
            assertEquals(TripSyncCanonicalResult.COMMITTED,repo.commitReviewedCanonicalSync(id,review.approvalKey))
            assertEquals(2L,dao.trip(id)!!.revision)
            assertNull(dao.event(id,overlap.eventUid))
            val current=repo.canonicalSync(id) as TripSyncCanonicalRead.Current
            assertEquals(TripSyncProjection.PENDING_OVERLAP,current.projection["EVENT" to overlap.eventUid])
            assertTrue(current.workbook.core.events.any { it.eventUid==overlap.eventUid })
        }
    }

    @Test fun reviewedWorkbookCannotChangeProtectedLegacyClockOrLock() {
        open().withFixture { db ->
            val dao=db.travelDao();val repo=TripRepository(dao);create(dao)
            val incorrect=lockedEvent.copy(locked=false,status=DriveSyncStatus.PLAN,timePrecision=DriveSyncPrecision.PROPOSED)
            stage(repo,listOf(legacy,incorrect),listOf(legacy,incorrect,added))
            assertEquals(TripSyncCanonicalReview.Blocked("PROTECTED_LEGACY_ROW"),repo.prepareCanonicalSync(id))
            assertNull(dao.syncCanonicalState(id))
            assertEquals(raw(lockedEvent,true),dao.event(id,lockedEvent.eventUid))
        }
    }

    @Test fun confirmedUnlockedAndCandidatePrecisionNeverBecomeEditableCalendarRows() {
        open().withFixture { db ->
            val dao=db.travelDao();val repo=TripRepository(dao);create(dao)
            val confirmed=event("confirmed-unlocked",4,"Confirmed",status=DriveSyncStatus.CONFIRMED)
                .copy(timePrecision=DriveSyncPrecision.CONFIRMED)
            val candidate=event("candidate-precision",5,"Candidate").copy(timePrecision=DriveSyncPrecision.CANDIDATE)
            stage(repo,listOf(legacy,lockedEvent),listOf(legacy,lockedEvent,confirmed,candidate))
            val review=repo.prepareCanonicalSync(id) as TripSyncCanonicalReview.Ready
            assertFalse(review.changesCalendar)
            assertEquals(TripSyncCanonicalResult.COMMITTED,repo.commitReviewedCanonicalSync(id,review.approvalKey))
            assertEquals(2L,dao.trip(id)!!.revision)
            assertEquals(raw(lockedEvent,true),dao.event(id,lockedEvent.eventUid))
            assertNull(dao.event(id,confirmed.eventUid))
            assertNull(dao.event(id,candidate.eventUid))
            val current=repo.canonicalSync(id) as TripSyncCanonicalRead.Current
            assertEquals(setOf(legacy,lockedEvent,confirmed,candidate),current.workbook.core.events.toSet())
            assertEquals(TripSyncProjection.PROJECTED_EVENT,current.projection["EVENT" to lockedEvent.eventUid])
            assertEquals(TripSyncProjection.PENDING_PROTECTION,current.projection["EVENT" to confirmed.eventUid])
            assertEquals(TripSyncProjection.PENDING_CANDIDATE,current.projection["EVENT" to candidate.eventUid])
        }
    }

    @Test fun unchangedConfirmedUnlockedIsProjectedReadOnlyWhileDifferencesStayPending() {
        open().withFixture { db ->
            val dao=db.travelDao();val repo=TripRepository(dao)
            fun confirmed(uid:String,day:Long)=event(uid,day,uid,status=DriveSyncStatus.CONFIRMED)
                .copy(timePrecision=DriveSyncPrecision.CONFIRMED)
            val exact=confirmed("exact-unlocked",0)
            val renamed=confirmed("renamed-unlocked",1)
            val category=confirmed("category-unlocked",2)
            val clock=confirmed("clock-unlocked",3)
            val zone=confirmed("zone-unlocked",3)
            val lock=confirmed("lock-unlocked",4)
            val removed=confirmed("removed-unlocked",5)
            val inactive=confirmed("inactive-unlocked",5)
            val precision=confirmed("precision-unlocked",6)
            val missing=confirmed("missing-unlocked",6)
            val actual=listOf(exact,renamed,category,clock,zone,lock,removed,inactive,precision).map { raw(it,true) }
            dao.create(TripRow(id,trip.title,trip.destination,first.toString(),last.toString(),1,"","EUR","","",false,0),
                actual,listOf(StayRow(id,lodging.uid,"Existing Hotel",first.toString(),first.plusDays(1).toString(),"Address","Private reference")))
            val incoming=listOf(exact,renamed.copy(title="Changed"),
                category.copy(category=Category.TRANSIT,colorHex=DriveTripSyncSchema.lightColor(Category.TRANSIT)),
                clock.copy(end=clock.end!!.copy(time=LocalTime.of(11,0))),
                zone.copy(start=zone.start.copy(zone=ZoneId.of("Europe/Athens"),offset=ZoneOffset.ofHours(3)),
                    end=zone.end!!.copy(zone=ZoneId.of("Europe/Athens"),offset=ZoneOffset.ofHours(3))),
                lock.copy(locked=true),removed.copy(deleted=true),inactive.copy(scenario="ALT"),
                precision.copy(timePrecision=DriveSyncPrecision.PROPOSED))
            // Canonical declarations already agree in the workbook; the actual legacy row is the authority for projection.
            stage(repo,incoming,incoming+missing)
            val review=repo.prepareCanonicalSync(id) as TripSyncCanonicalReview.Ready
            assertFalse(review.changesCalendar);assertTrue(review.newTimings.isEmpty())
            val projection=review.rows.filter { it.section=="EVENT" }.associate { it.rowUid to it.projection }
            assertEquals(TripSyncProjection.PROJECTED_EVENT.name,projection[exact.eventUid])
            for(row in listOf(renamed,category,clock,zone,lock,inactive,precision,missing))
                assertEquals(row.eventUid,TripSyncProjection.PENDING_PROTECTION.name,projection[row.eventUid])
            assertEquals(TripSyncProjection.PENDING_TOMBSTONE.name,projection[removed.eventUid])
            assertEquals(TripSyncCanonicalResult.COMMITTED,repo.commitReviewedCanonicalSync(id,review.approvalKey))
            assertEquals(actual.toSet(),dao.events(id).toSet());assertNull(dao.event(id,missing.eventUid))
            val current=repo.canonicalSync(id) as TripSyncCanonicalRead.Current
            assertEquals(TripSyncProjection.PROJECTED_EVENT,current.projection["EVENT" to exact.eventUid])
            assertFalse(checkNotNull(dao.event(id,exact.eventUid)).locked)
            // PROJECTED_EVENT for a confirmed no-op grants no ordinary PLAN edit/continuation authority.
            val row=checkNotNull(dao.event(id,exact.eventUid))
            dao.upsertEvents(listOf(row.copy(title="Synthetic local edit")))
            val live=checkNotNull(dao.trip(id));dao.updateTrip(live.copy(revision=live.revision+1))
            assertNull(repo.canonicalContinuation(id))
        }
    }

    @Test fun secondReviewedCanonicalUpdateUsesExactPriorProjectionAndRollsBackReplacement() {
        open().withFixture { db ->
            val dao=db.travelDao();val repo=TripRepository(dao);create(dao)
            stage(repo,listOf(legacy,lockedEvent),listOf(legacy,lockedEvent,added,conditional))
            val firstReview=repo.prepareCanonicalSync(id) as TripSyncCanonicalReview.Ready
            assertEquals(TripSyncCanonicalResult.COMMITTED,repo.commitReviewedCanonicalSync(id,firstReview.approvalKey))
            val firstState=checkNotNull(dao.syncCanonicalState(id))
            val firstRows=dao.syncCanonicalRows(id)
            val visible=repo.calendar(id)
            assertTrue(repo.persist(id,CalendarSnapshot(visible.revision+1,visible.events.map {
                if(it.id==added.eventUid)it.copy(title="Ordinary local edit")else it
            })))
            assertEquals(TripSyncCanonicalRead.Stale,repo.canonicalSync(id))
            val context=checkNotNull(repo.canonicalContinuation(id))
            assertEquals("Ordinary local edit",context.local.core.events.single { it.eventUid==added.eventUid }.title)
            val anchor=checkNotNull(repo.syncAnchor(id))
            val base=TripSyncIntegration.Base(binding,context.base)
            val local=TripSyncIntegration.Local(anchor.trip.revision,context.local)
            val changedBudget=context.base.extras.budget.map { row ->
                row.copy(fields=row.fields+("unit_price" to "5.5"),revision=row.revision+1)
            }
            val remote=TripSyncIntegration.Remote(binding.selectedFileId,binding.format,"second-token",
                context.base.copy(extras=context.base.extras.copy(budget=changedBudget)))
            val stale=local.copy(workbook=context.base)
            assertNull(repo.prepareSyncDraftReview(anchor,binding,base,stale,remote))
            val review=checkNotNull(repo.prepareSyncDraftReview(anchor,binding,base,local,remote))
            assertEquals(context.priorKey,review.priorCanonicalKey)
            assertNotEquals(firstReview.approvalKey,review.approvalKey)
            assertEquals(TripSyncDraftResult.INVALID,repo.stageReviewedSyncDraft(anchor,binding,base,local,remote,firstReview.approvalKey))
            assertEquals(TripSyncDraftResult.STAGED,repo.stageReviewedSyncDraft(anchor,binding,base,local,remote,review.approvalKey))
            assertEquals(firstState,dao.syncCanonicalState(id))
            assertEquals(firstRows,dao.syncCanonicalRows(id))
            assertEquals(TripSyncCanonicalResult.BLOCKED,repo.commitReviewedCanonicalSync(id,firstReview.approvalKey))
            val second=repo.prepareCanonicalSync(id) as TripSyncCanonicalReview.Ready
            val reserved=dao.trip(id)!!.revision
            db.openHelper.writableDatabase.execSQL("CREATE TRIGGER fail_replacement BEFORE INSERT ON trip_sync_canonical_rows BEGIN SELECT RAISE(ABORT,'synthetic replacement failure'); END")
            assertTrue(runCatching { repo.commitReviewedCanonicalSync(id,second.approvalKey) }.isFailure)
            assertEquals(reserved,dao.trip(id)!!.revision)
            assertEquals(firstState,dao.syncCanonicalState(id))
            assertEquals(firstRows,dao.syncCanonicalRows(id))
            assertEquals(TripSyncPersistence.WAITING,dao.syncJournal(id)!!.state)
            db.openHelper.writableDatabase.execSQL("DROP TRIGGER fail_replacement")
            assertEquals(TripSyncCanonicalResult.COMMITTED,repo.commitReviewedCanonicalSync(id,second.approvalKey))
            val current=repo.canonicalSync(id) as TripSyncCanonicalRead.Current
            assertEquals("Ordinary local edit",current.workbook.core.events.single { it.eventUid==added.eventUid }.title)
            assertEquals("5.5",current.workbook.extras.budget.single().fields["unit_price"])
            assertEquals(TripSyncCanonical.WAITING_REMOTE,current.state.state)
            assertEquals(TripSyncCanonicalResult.ALREADY_COMMITTED,repo.commitReviewedCanonicalSync(id,second.approvalKey))
            assertNull(repo.canonicalContinuation(id)) // prior remote write must be resolved first
        }
    }

    @Test fun changedLegacyStayCannotBeGuessedDuringContinuation() {
        open().withFixture { db ->
            val dao=db.travelDao();val repo=TripRepository(dao);create(dao)
            stage(repo,listOf(legacy,lockedEvent),listOf(legacy,lockedEvent,added))
            val firstReview=repo.prepareCanonicalSync(id) as TripSyncCanonicalReview.Ready
            assertEquals(TripSyncCanonicalResult.COMMITTED,repo.commitReviewedCanonicalSync(id,firstReview.approvalKey))
            dao.upsertStay(dao.stays(id).single().copy(reference="Changed private legacy reference"))
            assertEquals(TripSyncCanonicalRead.Stale,repo.canonicalSync(id))
            assertNull(repo.canonicalContinuation(id))
        }
    }
    @Test fun freshExcelAndCsvSameCanonicalWorkbookOneUseAndStaleGuard() {
        open().withFixture { db ->
            val dao=db.travelDao();val repo=TripRepository(dao);create(dao)
            val written=mutableMapOf<TripDocumentFormat,ByteArray>()
            val access=object:TripSafDocumentAccess {
                override fun read(picked:TripPickedSource):TripSafDocuments.Source=error("No source document")
                override fun unchanged(source:TripSafDocuments.Source)=error("No source document")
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
            val export=TripFreshWorkbookExport(repo,access)
            fun dest(format:TripDocumentFormat)=TripCreatedDestination(
                android.net.Uri.parse("content://synthetic.invalid/document/"+format.name),format)
            assertNull(export.prepare(id,TripDocumentFormat.XLSX))
            stage(repo,listOf(legacy,lockedEvent),listOf(legacy,lockedEvent,added,conditional))
            val review=repo.prepareCanonicalSync(id) as TripSyncCanonicalReview.Ready
            assertEquals(TripSyncCanonicalResult.COMMITTED,repo.commitReviewedCanonicalSync(id,review.approvalKey))
            val before=repo.syncAnchor(id)
            val xlsx=checkNotNull(export.prepare(id,TripDocumentFormat.XLSX))
            val csv=checkNotNull(export.prepare(id,TripDocumentFormat.CSV))
            assertNotEquals(xlsx.approvalKey,csv.approvalKey)
            assertEquals(TripSafBytes.Result.INVALID,export.writeReviewed(xlsx,xlsx.approvalKey,dest(TripDocumentFormat.CSV)))
            assertEquals(TripSafBytes.Result.INVALID,export.writeReviewed(csv,xlsx.approvalKey,dest(TripDocumentFormat.CSV)))
            assertTrue(written.isEmpty())
            assertEquals(TripSafBytes.Result.EXPORTED,export.writeReviewed(xlsx,xlsx.approvalKey,dest(TripDocumentFormat.XLSX)))
            assertEquals(TripSafBytes.Result.INVALID,export.writeReviewed(xlsx,xlsx.approvalKey,dest(TripDocumentFormat.XLSX)))
            assertEquals(TripSafBytes.Result.EXPORTED,export.writeReviewed(csv,csv.approvalKey,dest(TripDocumentFormat.CSV)))
            assertArrayEquals(written.getValue(TripDocumentFormat.CSV),TripSyncCsv.encode(
                TripWorkbookXlsx.decodeUnbound(written.getValue(TripDocumentFormat.XLSX))))
            assertEquals(before,repo.syncAnchor(id))
            val stale=checkNotNull(export.prepare(id,TripDocumentFormat.CSV))
            dao.upsertStay(dao.stays(id).single().copy(reference="Synthetic changed reference"))
            assertEquals(TripSafBytes.Result.STALE,export.writeReviewed(stale,stale.approvalKey,dest(TripDocumentFormat.CSV)))
            assertEquals(2,written.size)
        }
    }

}
