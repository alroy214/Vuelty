package com.vuelty.travel

import android.content.Context
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

@Entity(tableName="trips")
data class TripRow(@PrimaryKey val id:String,val title:String,val destinations:String,val start:String,val end:String,val travelers:Int,val budget:String,val currency:String,val interests:String,val pace:String,val demo:Boolean,val revision:Long=0)
@Entity(tableName="events",primaryKeys=["tripId","id"],foreignKeys=[ForeignKey(entity=TripRow::class,parentColumns=["id"],childColumns=["tripId"],onDelete=ForeignKey.CASCADE)],indices=[Index("tripId")])
data class EventRow(val tripId:String,val id:String,val title:String,val date:String,val start:String,val end:String?,val category:String,val location:String,val notes:String,val locked:Boolean,val travelTiming:String?=null)
@Entity(tableName="stays",primaryKeys=["tripId","id"],foreignKeys=[ForeignKey(entity=TripRow::class,parentColumns=["id"],childColumns=["tripId"],onDelete=ForeignKey.CASCADE)],indices=[Index("tripId")])
data class StayRow(val tripId:String,val id:String,val name:String,val checkIn:String,val checkOut:String,val address:String,val reference:String)
@Entity(tableName="metadata")
data class MetaRow(@PrimaryKey val key:String,val value:String)

/** Neutral local lifetime, independent of provider identity or consent. AUTOINCREMENT
 * deliberately never reuses a committed generation after deletion, even for the same UID. */
@Entity(tableName="trip_local_incarnation",foreignKeys=[ForeignKey(entity=TripRow::class,
    parentColumns=["id"],childColumns=["tripId"],onDelete=ForeignKey.CASCADE)],
    indices=[Index(value=["tripId"],unique=true)])
data class TripLocalIncarnation(@PrimaryKey(autoGenerate=true) val generation:Long=0,val tripId:String)

/** Local trip lifetime, not a provider identity. Never imported into an existing/recreated trip. */
@Entity(tableName="trip_google_foreground_origin",foreignKeys=[ForeignKey(entity=TripRow::class,
    parentColumns=["id"],childColumns=["tripId"],onDelete=ForeignKey.CASCADE)])
data class TripGoogleForegroundOrigin(@PrimaryKey val tripId:String,val generation:String)
internal fun validTripGoogleForegroundGeneration(generation:String)=
    runCatching{UUID.fromString(generation).toString()==generation}.getOrDefault(false)

/** Detached Room data read under one transaction; the repository decodes it after the read. */
data class TripTimelineRows(val trip:TripRow,val events:List<EventRow>)
data class TripIcsExportRows(
    val events: List<EventRow>,
    val zones: Map<LocalDate, ZoneId>,
    val overnight: Map<String, PlannedOvernightRead>,
    val trip: TripRow,
    val hasOvernightMarkers: Boolean,
)

enum class ReviewedVisitWrite { SAVED, ALREADY_SAVED, CONFLICT, STALE }

private fun EventRow.matchesLocalTiming(interval:TravelInterval):Boolean =
    interval.start.localTime.toLocalDate()==LocalDate.parse(date)&&
        interval.start.localTime.toLocalTime()==LocalTime.parse(start)&&
        (end==null||interval.end.localTime.toLocalTime()==LocalTime.parse(end))

private fun EventRow.decodedTiming():TravelIntervalStorage.Read =
    when(val timing=TravelIntervalStorage.decode(travelTiming)){
        is TravelIntervalStorage.Read.Resolved ->
            if(matchesLocalTiming(timing.interval)) timing else TravelIntervalStorage.Read.Invalid
        else -> timing
    }

private fun Trip.row(revision:Long=0)=TripRow(id,title,destinations,start.toString(),end.toString(),travelers,budget,currency,interests,pace,demo,revision)
private fun TripRow.model()=Trip(id,title,destinations,LocalDate.parse(start),LocalDate.parse(end),travelers,budget,currency,interests,pace,demo)
private fun Event.row(tripId:String)=EventRow(tripId,id,title,date.toString(),start.toString(),end?.toString(),category.name,location,notes,locked)
private fun EventRow.model()=Event(id,title,LocalDate.parse(date),LocalTime.parse(start),end?.let(LocalTime::parse),Category.valueOf(category),location,notes,locked)
private fun Stay.row(tripId:String)=StayRow(tripId,id,name,checkIn.toString(),checkOut.toString(),address,reference)
private fun StayRow.model()=Stay(id,name,LocalDate.parse(checkIn),LocalDate.parse(checkOut),address,reference)

@Dao
abstract class TravelDao {
    @Query("SELECT * FROM trip_calendar_native_origin WHERE tripId=:tripId AND eventUid=:eventUid")
    internal abstract fun nativeCalendarOrigin(tripId:String,eventUid:String):TripCalendarNativeOrigin?
    @Insert(onConflict=OnConflictStrategy.ABORT)
    protected abstract fun insertNativeCalendarOrigin(origin:TripCalendarNativeOrigin)
    @Query("SELECT * FROM trip_calendar_inbound_checkpoint WHERE tripId=:tripId AND accountKey=:accountKey AND calendarId=:calendarId")
    internal abstract fun calendarInboundCheckpoint(tripId:String,accountKey:String,calendarId:String):TripCalendarInboundCheckpointRow?
    @Insert internal abstract fun insertCalendarInboundCheckpoint(row:TripCalendarInboundCheckpointRow)
    @Update internal abstract fun updateCalendarInboundCheckpoint(row:TripCalendarInboundCheckpointRow):Int
    @Query("SELECT * FROM trip_calendar_event_journal WHERE tripId=:tripId AND accountKey=:accountKey AND calendarId=:calendarId ORDER BY remoteId LIMIT 257")
    internal abstract fun calendarInboundReceipts(tripId:String,accountKey:String,calendarId:String):List<TripCalendarJournalRow>
    @Query("SELECT * FROM trip_calendar_event_journal WHERE tripId=:tripId AND accountKey=:accountKey AND calendarId=:calendarId AND remoteId=:remoteId")
    internal abstract fun calendarMutationJournal(tripId:String,accountKey:String,calendarId:String,remoteId:String):TripCalendarJournalRow?
    @Insert internal abstract fun insertCalendarMutationJournal(row:TripCalendarJournalRow)
    @Update internal abstract fun updateCalendarMutationJournal(row:TripCalendarJournalRow):Int
    @Query("SELECT * FROM trip_calendar_event_journal WHERE tripId=:tripId")
    protected abstract fun calendarJournalForRetirement(tripId:String):List<TripCalendarJournalRow>
    @Query("SELECT digest FROM trip_calendar_retired_scope WHERE digest=:digest")
    internal abstract fun retiredCalendarMutationScope(digest:String):String?
    @Insert(onConflict=OnConflictStrategy.IGNORE)
    protected abstract fun insertRetiredCalendarMutationScope(row:TripCalendarRetiredScope)

    @Query("SELECT * FROM trips ORDER BY start DESC, title") abstract fun trips():List<TripRow>
    @Query("SELECT * FROM trips WHERE id=:id") abstract fun trip(id:String):TripRow?
    @Query("SELECT * FROM events WHERE tripId=:id ORDER BY date, start, id") abstract fun events(id:String):List<EventRow>
    @Query("SELECT * FROM events WHERE tripId=:tripId AND id=:eventId") abstract fun event(tripId:String,eventId:String):EventRow?
    @Query("UPDATE events SET travelTiming=:record WHERE tripId=:tripId AND id=:eventId")
    protected abstract fun updateTiming(tripId:String,eventId:String,record:String):Int
    @Query("UPDATE events SET `start`=:start, `end`=:end, notes=:notes, travelTiming=:timing " +
        "WHERE tripId=:tripId AND id=:eventId AND locked=0")
    protected abstract fun updateReviewedVisitTimes(
        tripId: String, eventId: String, start: String, end: String, notes: String, timing: String,
    ): Int
    @Query("SELECT * FROM stays WHERE tripId=:id ORDER BY checkIn,id") abstract fun stays(id:String):List<StayRow>
    @Insert(onConflict=OnConflictStrategy.ABORT) protected abstract fun insertTripRow(row:TripRow)
    @Query("SELECT * FROM trip_local_incarnation WHERE tripId=:tripId")
    internal abstract fun localTripIncarnation(tripId:String):TripLocalIncarnation?
    @Insert(onConflict=OnConflictStrategy.ABORT)
    protected abstract fun insertLocalTripIncarnation(row:TripLocalIncarnation):Long

    /** All normal new trips, demos, legacy recovery and reviewed new-import writes enter here.
     * The neutral generation is created atomically, never derived from imported trip data. */
    @Transaction open fun insertTrip(row:TripRow){
        insertTripRow(row)
        check(trip(row.id)==row&&localTripIncarnation(row.id)==null)
        val generation=insertLocalTripIncarnation(TripLocalIncarnation(tripId=row.id))
        check(generation>0&&localTripIncarnation(row.id)==TripLocalIncarnation(generation,row.id))
    }
    @Update abstract fun updateTrip(row:TripRow):Int
    @Upsert abstract fun upsertEvents(rows:List<EventRow>)
    @Insert(onConflict = OnConflictStrategy.ABORT) protected abstract fun insertReviewedVisit(row: EventRow)
    @Upsert abstract fun upsertStay(row:StayRow)
    @Query("DELETE FROM events WHERE tripId=:tripId AND id IN (:ids)") abstract fun deleteEvents(tripId:String,ids:List<String>)
    @Query("DELETE FROM trips WHERE id=:id") protected abstract fun deleteTripRow(id:String):Int
    @Query("DELETE FROM stays WHERE tripId=:tripId AND id=:id") abstract fun deleteStay(tripId:String,id:String):Int
    @Query("UPDATE trips SET revision=:next WHERE id=:id AND revision=:expected") abstract fun advance(id:String,expected:Long,next:Long):Int
    @Query("UPDATE trips SET revision=:next WHERE id=:id AND revision=:expected AND EXISTS(SELECT 1 FROM trip_local_incarnation WHERE tripId=:id AND generation=:generation)")
    protected abstract fun advanceLocalLodgingIncarnation(id:String,expected:Long,next:Long,generation:Long):Int
    @Query("SELECT value FROM metadata WHERE `key`=:key") abstract fun meta(key:String):String?
    @Query("SELECT * FROM metadata WHERE SUBSTR(`key`,1,LENGTH(:prefix))=:prefix")
    protected abstract fun metadataWithPrefix(prefix: String): List<MetaRow>
    @Upsert abstract fun putMeta(row:MetaRow)
    @Query("DELETE FROM metadata WHERE `key`=:key") protected abstract fun deleteMeta(key:String):Int
    @Query("DELETE FROM metadata WHERE SUBSTR(`key`,1,LENGTH(:prefix))=:prefix")
    protected abstract fun deleteMetaPrefix(prefix:String):Int

    @Query("SELECT * FROM trip_google_foreground_origin WHERE tripId=:tripId")
    internal abstract fun googleForegroundOrigin(tripId:String):TripGoogleForegroundOrigin?
    @Insert(onConflict=OnConflictStrategy.ABORT)
    protected abstract fun insertGoogleForegroundOrigin(origin:TripGoogleForegroundOrigin)

    /** Only an explicit per-trip foreground opt-in may mint this marker, from the exact live row. */
    @Transaction internal open fun googleForegroundOriginAfterApproval(expected:TripRow):TripGoogleForegroundOrigin?{
        if(expected.demo||trip(expected.id)!=expected)return null
        val prior=googleForegroundOrigin(expected.id)
        if(prior!=null)return prior.takeIf{it.tripId==expected.id&&validTripGoogleForegroundGeneration(it.generation)}
        val marker=TripGoogleForegroundOrigin(expected.id,UUID.randomUUID().toString())
        insertGoogleForegroundOrigin(marker)
        check(googleForegroundOrigin(expected.id)==marker)
        return marker
    }

    @Query("SELECT COUNT(*) FROM trip_checklist_operation WHERE tripId=:tripId")
    internal abstract fun checklistOperationCount(tripId:String):Int
    @Query("SELECT COUNT(*)<=500 AND COALESCE(SUM(LENGTH(CAST(payload AS BLOB))),0)<=8000000 AND COALESCE(MAX(LENGTH(CAST(payload AS BLOB))),0)<=100000 FROM trip_checklist_operation WHERE tripId=:tripId")
    protected abstract fun checklistStorageBounded(tripId:String):Boolean
    @Query("SELECT COUNT(*) BETWEEN 1 AND 501 AND COALESCE(SUM(LENGTH(CAST(cells AS BLOB))),0)<=8000000 AND COALESCE(MAX(LENGTH(CAST(cells AS BLOB))),0)<=100000 FROM trip_sync_canonical_rows WHERE tripId=:tripId")
    protected abstract fun checklistCanonicalBounded(tripId:String):Boolean
    @Query("SELECT COUNT(*) BETWEEN 1 AND 501 AND COALESCE(SUM(LENGTH(CAST(cells AS BLOB))),0)<=8000000 AND COALESCE(MAX(LENGTH(CAST(cells AS BLOB))),0)<=100000 FROM trip_sync_draft_rows WHERE tripId=:tripId")
    protected abstract fun checklistDraftBounded(tripId:String):Boolean
    @Query("SELECT * FROM trip_checklist_operation WHERE tripId=:tripId ORDER BY revision")
    internal abstract fun checklistOperations(tripId:String):List<TripChecklistOperationRow>
    @Insert(onConflict=OnConflictStrategy.ABORT)
    internal abstract fun insertChecklistOperation(row:TripChecklistOperationRow)

    @Query("SELECT * FROM trip_workbook_rebase_receipt WHERE generation=:generation ORDER BY sourceRevision")
    internal abstract fun workbookRebaseReceipts(generation:Long):List<TripWorkbookRebaseReceipt>
    @Query("SELECT * FROM trip_workbook_rebase_archive WHERE generation=:generation AND sourceRevision=:revision ORDER BY kind,ordinal")
    internal abstract fun workbookRebaseArchive(generation:Long,revision:Long):List<TripWorkbookRebaseArchive>
    @Query("SELECT COUNT(*) FROM trip_workbook_rebase_archive WHERE generation=:generation")
    protected abstract fun workbookArchiveCount(generation:Long):Int
    @Query("SELECT COALESCE(SUM(LENGTH(CAST(cells AS BLOB))+COALESCE(LENGTH(CAST(section AS BLOB)),0)+"+
        "COALESCE(LENGTH(CAST(rowUid AS BLOB)),0)+COALESCE(LENGTH(CAST(projection AS BLOB)),0)+"+
        "COALESCE(LENGTH(CAST(legacyAnchorHash AS BLOB)),0)),0) FROM trip_workbook_rebase_archive WHERE generation=:generation")
    protected abstract fun workbookArchiveBytes(generation:Long):Long
    @Insert(onConflict=OnConflictStrategy.ABORT)
    protected abstract fun insertWorkbookRebaseReceipt(receipt:TripWorkbookRebaseReceipt)
    @Insert(onConflict=OnConflictStrategy.ABORT)
    protected abstract fun insertWorkbookRebaseArchive(rows:List<TripWorkbookRebaseArchive>)
    @Query("DELETE FROM trip_checklist_operation WHERE tripId=:tripId AND revision IN (:revisions)")
    protected abstract fun removeArchivedWorkbookOperations(tripId:String,revisions:List<Long>):Int

    /** Explicit local-only transaction. No provider writes, retained binding updates or UI mount.
     * Existing ordinary refresh/stage/commit/delete guards remain intact. After the first write,
     * any failed invariant or cancellation must throw to make Room roll back all old/new rows. */
    @Transaction internal open fun commitMixedWorkbookRebase(prior:GoogleTripReadContract.Binding,
        fresh:GoogleTripReadContract.Snapshot,reviewed:TripWorkbookReconciliation.Plan,approvedKey:String,
        active:()->Boolean):TripWorkbookRebaseResult {
        val uid=prior.tripUid
        if(!active())return TripWorkbookRebaseResult.CANCELED
        val before=(readMixedWorkbookState(uid,prior) as? TripMixedWorkbookLocalStorage.State.Ready)?.snapshot
            ?:return TripWorkbookRebaseResult.STALE
        if(before.operations.isEmpty()||!TripWorkbookReconciliation.matchesApproval(
                before.base.context,before.operations,prior,fresh,reviewed,approvedKey))
            return TripWorkbookRebaseResult.STALE
        if(!reviewed.needsRemoteWrite)return TripWorkbookRebaseResult.BLOCKED
        val anchor=readSyncAnchor(uid)?:return TripWorkbookRebaseResult.STALE
        val oldCanonical=syncCanonicalState(uid)?:return TripWorkbookRebaseResult.STALE
        val oldJournal=syncJournal(uid)?:return TripWorkbookRebaseResult.STALE
        val oldCanonicalRows=syncCanonicalRows(uid)
        val oldDraftRows=syncDraftRows(uid)
        val oldHistory=checklistOperations(uid)
        val generation=before.base.incarnation
        val revision=before.base.revision
        if(anchor.trip.revision!=revision||localTripIncarnation(uid)?.generation!=generation||
            oldCanonical!=before.base.current.state||oldHistory.size!=before.operations.size||
            TripMixedWorkbookLocalStorage.reconstruct(before.base,oldHistory)!=before)
            return TripWorkbookRebaseResult.STALE
        val context=TripSyncCanonical.continuation(anchor,oldCanonical,oldCanonicalRows)
            ?:return TripWorkbookRebaseResult.BLOCKED
        if(context.base!=before.base.current.workbook||context.local!=context.base||
            context.localPayloadHash!=oldCanonical.payloadHash)return TripWorkbookRebaseResult.BLOCKED
        // Review the actual remote baseline R independently of merged M. Never stage M as
        // remotely observed, nor bypass the projection/protection and timing kernel.
        val binding=prior.canonicalBinding()
        val draft=TripSyncPersistence.review(anchor,binding,TripSyncIntegration.Base(binding,context.base),
            TripSyncIntegration.Local(revision,context.local),fresh.remote(),context.priorKey,context.localPayloadHash)
            ?:return TripWorkbookRebaseResult.BLOCKED
        val incoming=TripSyncPersistence.encode(fresh.workbook)
        val merged=TripSyncPersistence.encode(reviewed.proposal.merged)
        if(draft.proposal.needsRemoteWrite||TripSyncPersistence.encode(draft.proposal.merged)!=incoming)
            return TripWorkbookRebaseResult.BLOCKED
        val stored=TripSyncPersistence.prepare(anchor,draft)
        val reserved=anchor.copy(trip=anchor.trip.copy(revision=stored.journal.reservedRevision))
        val projection=TripSyncCanonical.review(reserved,stored,syncProtectedIds(reserved,draft.proposal.merged))
            as? TripSyncCanonicalReview.Ready ?:return TripWorkbookRebaseResult.BLOCKED
        if(projection.expectedCommitRevision>Long.MAX_VALUE-oldHistory.size)
            return TripWorkbookRebaseResult.BLOCKED
        val archive=TripWorkbookRebaseEvidence.rows(generation,revision,oldCanonicalRows,oldDraftRows,oldHistory)
        if(workbookRebaseReceipts(generation).size>=TripWorkbookRebaseEvidence.MAX_RECEIPTS||
            workbookArchiveCount(generation).toLong()+archive.size>TripWorkbookRebaseEvidence.MAX_ARCHIVE_ROWS||
            workbookArchiveBytes(generation)>TripWorkbookRebaseEvidence.MAX_ARCHIVE_BYTES-TripWorkbookRebaseEvidence.bytes(archive))
            return TripWorkbookRebaseResult.BLOCKED
        val receipt=TripWorkbookRebaseReceipt(generation,revision,uid,
            TripWorkbookRebaseEvidence.canonical(oldCanonical),TripWorkbookRebaseEvidence.journal(oldJournal),
            prior.observedVersion(),fresh.binding.observedVersion(),approvedKey,context.priorKey,
            TripWorkbookRebaseEvidence.historyDigest(oldHistory),TripSyncPersistence.payloadHash(incoming),
            TripSyncPersistence.payloadHash(merged),archive.size)
        if(!active())return TripWorkbookRebaseResult.CANCELED
        insertWorkbookRebaseReceipt(receipt)
        insertWorkbookRebaseArchive(archive)
        check(workbookRebaseReceipts(generation).single{it.sourceRevision==revision}==receipt)
        check(workbookRebaseArchive(generation,revision)==archive.sortedWith(compareBy(
            TripWorkbookRebaseArchive::kind,TripWorkbookRebaseArchive::ordinal)))
        check(checklistOperations(uid)==oldHistory)
        check(removeArchivedWorkbookOperations(uid,oldHistory.map{it.revision})==oldHistory.size)
        check(checklistOperationCount(uid)==0)
        fun requireActive(){if(!active())throw kotlinx.coroutines.CancellationException("Local workbook rebase cancelled")}
        requireActive()
        check(stageSyncDraft(anchor,draft)==TripSyncDraftResult.STAGED)
        check(reviewCanonicalSync(uid)==projection)
        check(commitCanonicalSync(uid,projection.approvalKey)==TripSyncCanonicalResult.COMMITTED)
        requireActive()
        val current=(readMixedWorkbookState(uid,fresh.binding) as? TripMixedWorkbookLocalStorage.State.Ready)?.snapshot
            ?:error("Rebased baseline unavailable")
        check(current.base.incarnation==generation&&current.operations.isEmpty()&&
            current.base.current.state.state==TripSyncCanonical.LOCAL_ONLY&&!current.base.current.state.needsRemoteWrite&&
            TripSyncPersistence.encode(current.base.current.workbook)==incoming)
        val rebound=TripWorkbookCausalReplay.rebase(current.base.context,before.operations)
            ?:error("Replayed workbook history rejected")
        check(rebound.size==oldHistory.size)
        var expected=current.base.revision
        for(operation in rebound){
            requireActive()
            check(operation.revision==expected+1)
            check(advanceLocalLodgingIncarnation(uid,expected,operation.revision,generation)==1)
            insertChecklistOperation(TripMixedWorkbookLocalStorage.encode(operation))
            expected=operation.revision
        }
        check(checklistStorageBounded(uid))
        val after=(readMixedWorkbookState(uid,fresh.binding) as? TripMixedWorkbookLocalStorage.State.Ready)?.snapshot
            ?:error("Rebased workbook readback failed")
        check(after.base==current.base.copy(revision=expected)&&after.operations==rebound&&
            after.view.pending==reviewed.pending&&TripSyncPersistence.encode(after.view.workbook)==merged)
        check(checklistOperations(uid)==rebound.map(TripMixedWorkbookLocalStorage::encode))
        check(workbookRebaseArchive(generation,revision)==archive.sortedWith(compareBy(
            TripWorkbookRebaseArchive::kind,TripWorkbookRebaseArchive::ordinal)))
        requireActive()
        return TripWorkbookRebaseResult.REBASED_LOCAL_PENDING_REMOTE
    }

    /** Shared authoritative baseline; called only inside a local Room transaction. */
    private fun workbookLocalBase(tripId:String,binding:GoogleTripReadContract.Binding?):TripMixedWorkbookLocalStorage.Base? {
        val anchor=readSyncAnchor(tripId)?:return null
        val state=syncCanonicalState(tripId)?:return null
        val journal=syncJournal(tripId)?:return null
        val origin=localTripIncarnation(tripId)?:return null
        if(anchor.trip.demo||state.state!=TripSyncCanonical.LOCAL_ONLY||state.needsRemoteWrite||
            journal.state!=TripSyncCanonical.LOCAL_ONLY||journal.needsRemoteWrite||
            journal.reviewKey!=state.sourceReviewKey||journal.tripId!=tripId||state.tripId!=tripId||
            journal.selectedFileId!=state.selectedFileId||journal.format!=state.format||
            journal.selectionNonce!=state.selectionNonce||journal.remoteVersion!=state.remoteVersion||
            journal.payloadHash!=state.payloadHash||journal.sourceRevision!=state.sourceRevision||
            origin.tripId!=tripId||origin.generation<=0||anchor.trip.revision<state.committedRevision||
            anchor.metadataFingerprint!=state.metadataFingerprint||TripSyncPersistence.anchorHash(anchor)!=state.anchorHash||
            syncFileAlreadyBoundElsewhere(state.selectedFileId,tripId)||
            !checklistStorageBounded(tripId)||!checklistCanonicalBounded(tripId)||!checklistDraftBounded(tripId))
            return null
        // Only exact actual retained account/file evidence may unlock a Google-linked baseline.
        // Local-file baselines must not be paired with an unrelated retained Google binding.
        if(binding!=null){
            val exact=binding.canonicalBinding()
            if(exact.tripUid!=tripId||exact.selectedFileId!=state.selectedFileId||exact.format.name!=state.format||
                exact.selectionNonce!=state.selectionNonce||binding.observedVersion()!=state.remoteVersion)return null
        }else if(state.selectedFileId.startsWith("gdrive-"))return null
        return try {
            val rows=syncCanonicalRows(tripId)
            val draft=syncDraftRows(tripId)
            val canonicalCells=rows.map{TripSyncDraftRow(it.tripId,it.section,it.rowUid,it.cells)}
            require(draft==canonicalCells&&TripSyncPersistence.payloadHash(draft)==journal.payloadHash)
            val current=TripSyncCanonical.read(anchor.copy(trip=anchor.trip.copy(revision=state.committedRevision)),
                state,rows) as? TripSyncCanonicalRead.Current?:return null
            val exact=TripSyncIntegration.Binding(tripId,state.selectedFileId,TripSyncIntegration.Format.valueOf(state.format),state.selectionNonce)
            TripMixedWorkbookLocalStorage.Base(current,origin.generation,anchor.trip.revision,exact,binding?.accountKey)
        }catch(c:kotlinx.coroutines.CancellationException){throw c}
        catch(_:Exception){null}
    }

    private fun workbookLocalProjectionIsCanonical(base:TripMixedWorkbookLocalStorage.Base,kind:TripSyncExtras.Kind):Boolean =
        base.current.workbook.extras.rows(kind).all{row->base.current.projection[kind.name to row.uid]==TripSyncProjection.CANONICAL ||
            row.deleted&&base.current.projection[kind.name to row.uid]==TripSyncProjection.PENDING_TOMBSTONE}

    @Transaction internal open fun readChecklistState(tripId:String,binding:GoogleTripReadContract.Binding?):TripChecklistLocalStorage.State {
        val unavailable=if(checklistOperationCount(tripId)>0)TripChecklistLocalStorage.State.Held else TripChecklistLocalStorage.State.Unavailable
        val base=workbookLocalBase(tripId,binding)?:return unavailable
        return try {
            require(workbookLocalProjectionIsCanonical(base,TripSyncExtras.Kind.CHECK))
            val operations=checklistOperations(tripId).map(TripChecklistLocalStorage::decode)
            val context=base.legacy(base.revision)
            val view=TripChecklistCausalOverlay.view(context,operations)?:return unavailable
            TripChecklistLocalStorage.State.Ready(TripChecklistLocalStorage.Snapshot(context,operations,view))
        }catch(c:kotlinx.coroutines.CancellationException){throw c}
        catch(_:Exception){unavailable}
    }

    @Transaction internal open fun readMixedWorkbookState(tripId:String,binding:GoogleTripReadContract.Binding?):TripMixedWorkbookLocalStorage.State {
        val unavailable=if(checklistOperationCount(tripId)>0)TripMixedWorkbookLocalStorage.State.Held else TripMixedWorkbookLocalStorage.State.Unavailable
        val base=workbookLocalBase(tripId,binding)?:return unavailable
        if(!workbookLocalProjectionIsCanonical(base,TripSyncExtras.Kind.CHECK)||!workbookLocalProjectionIsCanonical(base,TripSyncExtras.Kind.BUDGET))return unavailable
        val snapshot=TripMixedWorkbookLocalStorage.reconstruct(base,checklistOperations(tripId))?:return unavailable
        return TripMixedWorkbookLocalStorage.State.Ready(snapshot)
    }

    @Transaction internal open fun commitMixedWorkbookOperation(tripId:String,binding:GoogleTripReadContract.Binding?,
        reviewed:TripWorkbookCausalReplay.Review.Ready,active:()->Boolean):TripChecklistLocalStorage.Commit {
        val before=(readMixedWorkbookState(tripId,binding) as? TripMixedWorkbookLocalStorage.State.Ready)?.snapshot
            ?:return TripChecklistLocalStorage.Commit.STALE
        val operation=TripMixedWorkbookLocalStorage.authorize(before,reviewed)?:return TripChecklistLocalStorage.Commit.STALE
        val encoded=TripMixedWorkbookLocalStorage.encode(operation)
        if(!active())return TripChecklistLocalStorage.Commit.CANCELED
        if(advanceLocalLodgingIncarnation(tripId,before.base.revision,operation.revision,before.base.incarnation)!=1)
            return TripChecklistLocalStorage.Commit.STALE
        insertChecklistOperation(encoded)
        check(checklistStorageBounded(tripId))
        val after=(readMixedWorkbookState(tripId,binding) as? TripMixedWorkbookLocalStorage.State.Ready)?.snapshot
            ?:error("Workbook readback failed")
        check(after.operations==before.operations+operation&&after.base==before.base.copy(revision=operation.revision))
        return TripChecklistLocalStorage.Commit.SAVED
    }

    @Transaction internal open fun commitChecklistOperation(tripId:String,binding:GoogleTripReadContract.Binding?,
        reviewed:TripChecklistCausalOverlay.Review.Ready,active:()->Boolean):TripChecklistLocalStorage.Commit {
        val before=(readChecklistState(tripId,binding) as? TripChecklistLocalStorage.State.Ready)?.snapshot
            ?:return TripChecklistLocalStorage.Commit.STALE
        val requested=run{
            val row=before.view.rows.singleOrNull{it.uid==reviewed.operation.rowUid}
                ?:return TripChecklistLocalStorage.Commit.STALE
            row.fields["status"]=="OPEN"
        }
        val operation=TripChecklistCausalOverlay.authorize(before.context,before.operations,reviewed.operation.rowUid,
            requested,reviewed,reviewed.approvalKey)?:return TripChecklistLocalStorage.Commit.STALE
        val encoded=TripChecklistLocalStorage.encode(operation)
        if(!active())return TripChecklistLocalStorage.Commit.CANCELED
        if(advanceLocalLodgingIncarnation(tripId,before.context.currentRevision,operation.revision,before.context.incarnation)!=1)
            return TripChecklistLocalStorage.Commit.STALE
        insertChecklistOperation(encoded)
        check(checklistStorageBounded(tripId))
        val after=(readChecklistState(tripId,binding) as? TripChecklistLocalStorage.State.Ready)?.snapshot
            ?:error("Checklist readback failed")
        check(after.operations==before.operations+operation&&after.context==before.context.copy(currentRevision=operation.revision))
        return TripChecklistLocalStorage.Commit.SAVED
    }

    @Query("SELECT * FROM trip_sync_journal WHERE tripId=:tripId")
    internal abstract fun syncJournal(tripId: String): TripSyncJournalRow?
    @Query("SELECT * FROM trip_sync_draft_rows WHERE tripId=:tripId ORDER BY section,rowUid")
    internal abstract fun syncDraftRows(tripId: String): List<TripSyncDraftRow>
    @Query("DELETE FROM trip_sync_journal WHERE tripId=:tripId AND reviewKey=:reviewKey AND state=:state")
    internal abstract fun deleteReviewedSyncJournal(tripId: String,reviewKey: String,state: String): Int
    @Insert(onConflict=OnConflictStrategy.ABORT)
    internal abstract fun insertSyncJournal(row: TripSyncJournalRow)
    @Insert(onConflict=OnConflictStrategy.ABORT)
    internal abstract fun insertSyncDraftRows(rows: List<TripSyncDraftRow>)

    @Query("SELECT EXISTS(SELECT 1 FROM trip_sync_journal WHERE selectedFileId=:fileId AND tripId!=:tripId UNION ALL SELECT 1 FROM trip_sync_canonical WHERE selectedFileId=:fileId AND tripId!=:tripId)")
    internal abstract fun syncFileAlreadyBoundElsewhere(fileId: String,tripId: String): Boolean

    /** Read-only preview of the exact workbook UID. No placeholder trip or journal is inserted. */
    @Transaction internal open fun previewNewTripImport(binding: TripSyncIntegration.Binding,
        remote: TripSyncIntegration.Remote): NewTripImportReview? {
        val t=remote.workbook.core.trip
        if(t.tripUid!=binding.tripUid || trip(t.tripUid)!=null || syncFileAlreadyBoundElsewhere(binding.selectedFileId,t.tripUid))
            return null
        val model=Trip(id=t.tripUid,title=t.title,destinations=t.destination,start=t.startDate,end=t.endDate,
            travelers=t.travelerCount,budget=t.budgetAmount?.toPlainString().orEmpty(),currency=t.currency)
        if(validateTrip(model)!=null)return null
        val anchor=TripSyncAnchor(model.row(),emptyList(),emptyList(),
            TripSyncPersistence.metadataFingerprint(metadataWithPrefix("")))
        val empty=TripSyncIntegration.Workbook(DriveSyncSnapshot(t,emptyList()),
            TripSyncExtras.Snapshot(t.tripUid,t.startDate,t.endDate,emptyList(),emptyList(),emptyList()))
        val draft=TripSyncPersistence.review(anchor,binding,TripSyncIntegration.Base(binding,empty),
            TripSyncIntegration.Local(0,empty),remote)
            ?: TripSyncPersistence.reviewNewEmpty(anchor,binding,remote) ?: return null
        val stored=TripSyncPersistence.prepare(anchor,draft)
        val reserved=anchor.copy(trip=anchor.trip.copy(revision=stored.journal.reservedRevision))
        val projection=TripSyncCanonical.review(reserved,stored,
            syncProtectedIds(reserved, draft.proposal.merged)) as? TripSyncCanonicalReview.Ready ?: return null
        return NewTripImportReview(binding,remote,anchor,draft,projection)
    }

    /** Single transaction: only a fresh preview of an absent exact UID/file may create.
     * Any unexpected failure throws; Room rolls back the trip and all journal/calendar/canonical rows. */
    @Transaction internal open fun commitNewTripImport(binding: TripSyncIntegration.Binding,
        remote: TripSyncIntegration.Remote,approvedKey: String): TripSyncCanonicalResult {
        val review=previewNewTripImport(binding,remote) ?: return TripSyncCanonicalResult.STALE
        if(review.approvalKey!=approvedKey)return TripSyncCanonicalResult.INVALID
        insertTrip(review.anchor.trip)
        check(stageSyncDraft(review.anchor,review.draft)==TripSyncDraftResult.STAGED)
        val current=reviewCanonicalSync(binding.tripUid) as? TripSyncCanonicalReview.Ready
        check(current==review.projection)
        check(commitCanonicalSync(binding.tripUid,review.projection.approvalKey)==TripSyncCanonicalResult.COMMITTED)
        return TripSyncCanonicalResult.COMMITTED
    }

    /** Read-only existing-trip refresh, remote-to-local only. Nothing is reserved yet.
     * Prior link/revision/metadata and canonical payload must still be exact. */
    @Transaction internal open fun previewLinkedTripRefresh(binding:TripSyncIntegration.Binding,
        priorVersion:String,remote:TripSyncIntegration.Remote):TripLinkedRefreshPreview {
        val uid=binding.tripUid
        if(checklistOperationCount(uid)>0)return TripLinkedRefreshPreview.WaitingRemote
        val anchor=readSyncAnchor(uid) ?:return TripLinkedRefreshPreview.Blocked
        val current=readCanonicalSync(uid) as? TripSyncCanonicalRead.Current ?:return TripLinkedRefreshPreview.Blocked
        val state=current.state
        if(state.state==TripSyncCanonical.WAITING_REMOTE||state.needsRemoteWrite)return TripLinkedRefreshPreview.WaitingRemote
        if(state.state!=TripSyncCanonical.LOCAL_ONLY||state.tripId!=uid||state.selectedFileId!=binding.selectedFileId||
            state.format!=binding.format.name||state.selectionNonce!=binding.selectionNonce||
            state.remoteVersion!=priorVersion||syncFileAlreadyBoundElsewhere(binding.selectedFileId,uid))
            return TripLinkedRefreshPreview.Blocked
        val journal=syncJournal(uid) ?:return TripLinkedRefreshPreview.Blocked
        if(journal.state!=TripSyncCanonical.LOCAL_ONLY||journal.reviewKey!=state.sourceReviewKey)
            return TripLinkedRefreshPreview.Blocked
        val context=TripSyncCanonical.continuation(anchor,state,syncCanonicalRows(uid)) ?:return TripLinkedRefreshPreview.Blocked
        if(context.localPayloadHash!=state.payloadHash)return TripLinkedRefreshPreview.Blocked
        val remoteHash=try{TripSyncPersistence.payloadHash(TripSyncPersistence.encode(remote.workbook))}
            catch(_:Exception){return TripLinkedRefreshPreview.Blocked}
        if(remote.versionToken==priorVersion&&remoteHash!=state.payloadHash)return TripLinkedRefreshPreview.Blocked
        val base=TripSyncIntegration.Base(binding,context.base)
        val local=TripSyncIntegration.Local(anchor.trip.revision,context.local)
        when(val proposed=TripSyncIntegration.review(binding,local.tripRevision,base,local,remote)){
            is TripSyncIntegration.Review.Blocked->return TripLinkedRefreshPreview.Blocked
            is TripSyncIntegration.Review.NoChange->return TripLinkedRefreshPreview.Unchanged
            is TripSyncIntegration.Review.Required->{
                val p=proposed.proposal
                if(p.needsRemoteWrite)return TripLinkedRefreshPreview.WaitingRemote
                if(remote.versionToken==priorVersion||
                    TripSyncPersistence.payloadHash(TripSyncPersistence.encode(p.merged))!=remoteHash)
                    return TripLinkedRefreshPreview.Blocked
            }
        }
        val draft=TripSyncPersistence.review(anchor,binding,base,local,remote,context.priorKey,context.localPayloadHash)
            ?:return TripLinkedRefreshPreview.Blocked
        val stored=TripSyncPersistence.prepare(anchor,draft)
        val reserved=anchor.copy(trip=anchor.trip.copy(revision=stored.journal.reservedRevision))
        val projection=TripSyncCanonical.review(reserved,stored,syncProtectedIds(reserved,draft.proposal.merged))
            as? TripSyncCanonicalReview.Ready ?:return TripLinkedRefreshPreview.Blocked
        return TripLinkedRefreshPreview.Ready(NewTripImportReview(binding,remote,anchor,draft,projection),current.workbook)
    }

    /** Exact one local transaction; never leave a partially reserved draft on failed projection. */
    @Transaction internal open fun commitLinkedTripRefresh(binding:TripSyncIntegration.Binding,
        priorVersion:String,remote:TripSyncIntegration.Remote,approvedKey:String):TripSyncCanonicalResult {
        val preview=previewLinkedTripRefresh(binding,priorVersion,remote) as? TripLinkedRefreshPreview.Ready
            ?:return TripSyncCanonicalResult.STALE
        val review=preview.review
        if(review.approvalKey!=approvedKey)return TripSyncCanonicalResult.INVALID
        check(stageSyncDraft(review.anchor,review.draft)==TripSyncDraftResult.STAGED)
        check(reviewCanonicalSync(binding.tripUid)==review.projection)
        check(commitCanonicalSync(binding.tripUid,review.projection.approvalKey)==TripSyncCanonicalResult.COMMITTED)
        return TripSyncCanonicalResult.COMMITTED
    }

    @Transaction internal open fun readSyncAnchor(tripId: String): TripSyncAnchor? {
        val current=trip(tripId)?.takeUnless { it.demo } ?: return null
        return TripSyncAnchor(current,events(tripId),stays(tripId),
            TripSyncPersistence.metadataFingerprint(metadataWithPrefix("")))
    }

    /** Same-trip local lodging transfer review; no origin is minted by this read. */
    @Transaction internal open fun reviewNativeLodgingImport(tripId:String,source:TripNativeLodgingTransfer.Source,
        book:TripSyncIntegration.Workbook):TripNativeLodgingTransfer.ImportReview {
        val anchor=readSyncAnchor(tripId) ?:return TripNativeLodgingTransfer.ImportReview.Blocked(
            TripNativeLodgingTransfer.Block.INVALID_DOCUMENT_OR_TRIP)
        if(syncFileAlreadyBoundElsewhere(source.binding.selectedFileId,tripId))return TripNativeLodgingTransfer.ImportReview.Blocked(TripNativeLodgingTransfer.Block.INVALID_DOCUMENT_OR_TRIP)
        return TripNativeLodgingTransfer.reviewImport(anchor,localTripIncarnation(tripId),source,book)
    }

    @Transaction internal open fun reviewNativeLodgingExport(tripId:String,source:TripNativeLodgingTransfer.Source,
        book:TripSyncIntegration.Workbook):TripNativeLodgingTransfer.ExportDecision {
        val anchor=readSyncAnchor(tripId) ?:return TripNativeLodgingTransfer.ExportDecision.Blocked(
            TripNativeLodgingTransfer.Block.INVALID_DOCUMENT_OR_TRIP)
        if(syncFileAlreadyBoundElsewhere(source.binding.selectedFileId,tripId))
            return TripNativeLodgingTransfer.ExportDecision.Blocked(TripNativeLodgingTransfer.Block.INVALID_DOCUMENT_OR_TRIP)
        return TripNativeLodgingTransfer.reviewExport(anchor,localTripIncarnation(tripId),source,book)
    }

    /** Recompute exact reviewed source/anchor in the write transaction. A missing lifetime
     * marker is a blocked write, not an invitation to mint one or accept identical recreation. */
    @Transaction internal open fun commitNativeLodgingImport(tripId:String,source:TripNativeLodgingTransfer.Source,
        book:TripSyncIntegration.Workbook,approvedKey:String):TripNativeLodgingTransfer.Result {
        val plan=reviewNativeLodgingImport(tripId,source,book) as? TripNativeLodgingTransfer.ImportReview.Ready
            ?:return TripNativeLodgingTransfer.Result.BLOCKED
        if(plan.approvalKey!=approvedKey)return TripNativeLodgingTransfer.Result.STALE
        if(plan.additions.isEmpty())return TripNativeLodgingTransfer.Result.NO_CHANGE
        if(!plan.canCommit)return TripNativeLodgingTransfer.Result.BLOCKED
        val before=readSyncAnchor(tripId)?:return TripNativeLodgingTransfer.Result.STALE
        if(before.trip.revision!=plan.revision||localTripIncarnation(tripId)!=plan.origin)
            return TripNativeLodgingTransfer.Result.STALE
        val rows=plan.additions.map{it.row(tripId)}
        check(rows.none{it.id in before.stays.map(StayRow::id)})
        check(advanceLocalLodgingIncarnation(tripId,plan.revision,plan.revision+1,checkNotNull(plan.origin).generation)==1)
        rows.forEach(::upsertStay)
        // An ignored/partial SQLite insert rolls back *all* stays and the one revision CAS.
        val after=checkNotNull(readSyncAnchor(tripId))
        check(after==before.copy(trip=before.trip.copy(revision=plan.revision+1),
            stays=(before.stays+rows).sortedWith(compareBy(StayRow::checkIn,StayRow::id))))
        check(localTripIncarnation(tripId)==plan.origin)
        return TripNativeLodgingTransfer.Result.COMMITTED
    }

    /** Durable review draft only. The revision CAS and all cells commit together or roll back. */
    @Transaction internal open fun stageSyncDraft(anchor: TripSyncAnchor,
        reviewed: TripSyncDraftReview): TripSyncDraftResult {
        if(checklistOperationCount(anchor.trip.id)>0)return TripSyncDraftResult.CONFLICT
        val prepared=try { TripSyncPersistence.prepare(anchor,reviewed) }
            catch (_: RuntimeException) { return TripSyncDraftResult.INVALID }
        val current=readSyncAnchor(anchor.trip.id) ?: return TripSyncDraftResult.STALE
        if(syncFileAlreadyBoundElsewhere(prepared.journal.selectedFileId,anchor.trip.id))
            return TripSyncDraftResult.CONFLICT
        val existing=syncJournal(anchor.trip.id)
        if(existing!=null) {
            val stored=TripSyncStoredDraft(existing,syncDraftRows(anchor.trip.id))
            if(stored==prepared && TripSyncPersistence.read(current,stored) is TripSyncDraftRead.Waiting)
                return TripSyncDraftResult.ALREADY_STAGED
            val prior=syncCanonicalState(anchor.trip.id) ?: return TripSyncDraftResult.CONFLICT
            val context=TripSyncCanonical.continuation(current,prior,syncCanonicalRows(anchor.trip.id))
                ?: return TripSyncDraftResult.CONFLICT
            if(existing.state!=TripSyncCanonical.LOCAL_ONLY || existing.reviewKey!=prior.sourceReviewKey ||
                reviewed.priorCanonicalKey!=context.priorKey ||
                reviewed.canonicalLocalPayloadHash!=context.localPayloadHash ||
                prepared.journal.selectedFileId!=prior.selectedFileId || prepared.journal.format!=prior.format ||
                prepared.journal.selectionNonce!=prior.selectionNonce)
                return TripSyncDraftResult.CONFLICT
        }else if(reviewed.priorCanonicalKey!=null || syncCanonicalState(anchor.trip.id)!=null)
            return TripSyncDraftResult.CONFLICT
        if(current!=anchor || advance(anchor.trip.id,anchor.trip.revision,prepared.journal.reservedRevision)!=1)
            return TripSyncDraftResult.STALE
        // Do not catch errors here: Room must roll back the CAS and all insertions/deletion together.
        // Keep the committed canonical rows until the new explicitly reviewed apply succeeds.
        if(existing!=null)check(deleteReviewedSyncJournal(anchor.trip.id,existing.reviewKey,existing.state)==1)
        insertSyncJournal(prepared.journal)
        insertSyncDraftRows(prepared.rows)
        return TripSyncDraftResult.STAGED
    }

    @Transaction internal open fun readSyncDraft(tripId: String): TripSyncDraftRead {
        val journal=syncJournal(tripId) ?: return TripSyncDraftRead.Absent
        val anchor=readSyncAnchor(tripId) ?: return TripSyncDraftRead.Stale
        return TripSyncPersistence.read(anchor,TripSyncStoredDraft(journal,syncDraftRows(tripId)))
    }

    @Query("SELECT * FROM trip_sync_canonical WHERE tripId=:tripId")
    internal abstract fun syncCanonicalState(tripId: String): TripSyncCanonicalState?
    @Query("SELECT * FROM trip_sync_canonical_rows WHERE tripId=:tripId ORDER BY section,rowUid")
    internal abstract fun syncCanonicalRows(tripId: String): List<TripSyncCanonicalRow>
    @Query("DELETE FROM trip_sync_canonical WHERE tripId=:tripId AND localCommitKey=:key AND payloadHash=:payloadHash")
    internal abstract fun deleteReviewedCanonicalState(tripId: String,key: String,payloadHash: String): Int
    @Insert(onConflict=OnConflictStrategy.ABORT)
    internal abstract fun insertSyncCanonicalState(row: TripSyncCanonicalState)
    @Insert(onConflict=OnConflictStrategy.ABORT)
    internal abstract fun insertSyncCanonicalRows(rows: List<TripSyncCanonicalRow>)
    @Query("UPDATE trip_sync_journal SET state=:nextState WHERE tripId=:tripId AND reviewKey=:reviewKey AND state=:expectedState")
    internal abstract fun transitionSyncJournal(tripId: String,reviewKey: String,expectedState: String,nextState: String): Int

    @Transaction internal open fun readCanonicalSync(tripId: String): TripSyncCanonicalRead {
        val anchor=readSyncAnchor(tripId) ?: return TripSyncCanonicalRead.Missing
        val state=syncCanonicalState(tripId) ?: return TripSyncCanonicalRead.LegacyUnresolved(anchor.trip.revision,
            anchor.events.map { it.id }.toSet(),anchor.stays.map { it.id }.toSet())
        return TripSyncCanonical.read(anchor,state,syncCanonicalRows(tripId))
    }

    /** Authoritative export snapshot; generation and complete canonical payload are read in
     * one Room transaction. Legacy/unresolved/demo trips are not presented as complete. */
    @Transaction internal open fun readFreshWorkbookSnapshot(tripId:String,
        binding:GoogleTripReadContract.Binding?):TripFreshWorkbookSnapshot? {
        val trip=trip(tripId)?:return null
        if(trip.demo)return null
        val generation=localTripIncarnation(tripId)?.generation?.takeIf{it>0}?:return null
        if(checklistOperationCount(tripId)==0){
            val current=readCanonicalSync(tripId) as? TripSyncCanonicalRead.Current?:return null
            return TripFreshWorkbookSnapshot(tripId,generation,current)
        }
        // Same mixed history as local native edits, including a validated legacy CHECK prefix.
        val local=(readMixedWorkbookState(tripId,binding) as? TripMixedWorkbookLocalStorage.State.Ready)?.snapshot
            ?:return null
        val key=local.view.lastOperationKey?:return null
        if(local.operations.isEmpty()||local.base.incarnation!=generation||local.base.revision!=trip.revision)return null
        return TripFreshWorkbookSnapshot(tripId,generation,local.base.current,local.view.workbook,trip.revision,key)
    }

    /** Local-only read; does not relax provider connection evidence or modify the journal. */
    @Transaction internal open fun readWorkbookLocalOutbox(binding:GoogleTripReadContract.Binding,
        expectedOrigin:TripGoogleForegroundOrigin):TripWorkbookLocalOutboxStatus {
        val tripId=binding.tripUid
        if(googleForegroundOrigin(tripId)!=expectedOrigin)return TripWorkbookLocalOutboxStatus.Unavailable
        val anchor=readSyncAnchor(tripId)?:return TripWorkbookLocalOutboxStatus.Unavailable
        if(anchor.trip.demo||syncFileAlreadyBoundElsewhere(binding.canonicalBinding().selectedFileId,tripId))
            return TripWorkbookLocalOutboxStatus.Unavailable
        val state=syncCanonicalState(tripId)?:return TripWorkbookLocalOutboxStatus.Unavailable
        val journal=syncJournal(tripId)
        val context=if(checklistOperationCount(tripId)==0&&journal?.state==TripSyncCanonical.LOCAL_ONLY&&journal.reviewKey==state.sourceReviewKey)
            TripSyncCanonical.workbookOutboxContinuation(anchor,state,syncCanonicalRows(tripId)) else null
        return workbookLocalOutboxIdentity(state,binding,expectedOrigin,context)
    }

    @Transaction internal open fun canonicalContinuation(tripId: String): TripSyncCanonicalContext? {
        if(checklistOperationCount(tripId)>0)return null
        val anchor=readSyncAnchor(tripId) ?: return null
        val prior=syncCanonicalState(tripId) ?: return null
        return TripSyncCanonical.continuation(anchor,prior,syncCanonicalRows(tripId))
    }

    @Transaction internal open fun reviewCanonicalSync(tripId: String): TripSyncCanonicalReview {
        if(checklistOperationCount(tripId)>0)return TripSyncCanonicalReview.Blocked("LOCAL_CHECKLIST_PENDING")
        val anchor=readSyncAnchor(tripId) ?: return TripSyncCanonicalReview.Blocked("MISSING_TRIP")
        val journal=syncJournal(tripId) ?: return TripSyncCanonicalReview.Blocked("MISSING_APPROVED_DRAFT")
        val stored=TripSyncStoredDraft(journal,syncDraftRows(tripId))
        val prior=syncCanonicalState(tripId)
        if(prior!=null){
            val context=TripSyncCanonical.continuation(anchor,prior,syncCanonicalRows(tripId))
                ?: return TripSyncCanonicalReview.Blocked("PRIOR_CANONICAL_UNRESOLVED")
            if(journal.priorCanonicalKey!=context.priorKey || journal.canonicalLocalPayloadHash!=context.localPayloadHash)
                return TripSyncCanonicalReview.Blocked("PRIOR_REVIEW_MISMATCH")
        }else if(journal.priorCanonicalKey!=null)return TripSyncCanonicalReview.Blocked("MISSING_PRIOR_CANONICAL")
        val waiting=TripSyncPersistence.read(anchor,stored) as? TripSyncDraftRead.Waiting
            ?: return TripSyncCanonicalReview.Blocked("STALE_DRAFT")
        return TripSyncCanonical.review(anchor,stored,syncProtectedIds(anchor,waiting.workbook))
    }

    internal fun calendarPlanProtectedIds(anchor:TripSyncAnchor,workbook:TripSyncIntegration.Workbook):Set<String> = syncProtectedIds(anchor,workbook)

    private fun syncProtectedIds(anchor: TripSyncAnchor,workbook: TripSyncIntegration.Workbook): Set<String> =
        calendarProtectedIds(anchor,workbook.core.events.map { it.eventUid }.toSet(),
            workbook.core.events.map { Triple(it.eventUid,it.start.date,it.start.zone) })
    internal fun nativeCalendarProtectedIds(anchor:TripSyncAnchor,eventUid:String,date:LocalDate,zone:ZoneId?):Set<String> =
        calendarProtectedIds(anchor,setOf(eventUid),listOf(Triple(eventUid,date,zone)))
    private fun calendarProtectedIds(anchor:TripSyncAnchor,extraIds:Set<String>,
        zones:List<Triple<String,LocalDate,ZoneId?>>):Set<String>{
        val tripId=anchor.trip.id
        val candidateIds=anchor.events.map { it.id }.toSet()+extraIds
        val protected=candidateIds.filter { id ->
            meta(eventCompletionKey(tripId,id))!=null || meta(originalLocalScheduleKey(tripId,id))!=null ||
                meta(plannedOvernightKey(tripId,id))!=null
        }.toSet()
        // Unknown Room metadata or external stores may be relevant to an event edit. No raw
        // metadata leaves this transaction. Unknown metadata conservatively blocks legacy edits.
        val knownPrefixes=(trips().map(TripRow::id)+tripId).distinct().flatMap { ownerTripId ->
            listOf(ConfirmedDayZone.tripPrefix(ownerTripId),eventCompletionPrefix(ownerTripId),
                originalLocalSchedulePrefix(ownerTripId),plannedOvernightPrefix(ownerTripId))
        }
        val unknownMeta=metadataWithPrefix("").any { row ->
            row.key!="legacy-import" && knownPrefixes.none { row.key.startsWith(it) }
        }
        val zoneConflicts=zones.filter { (_,date,zone) ->
            val saved=meta(ConfirmedDayZone.key(tripId,date))
            saved!=null && ConfirmedDayZone.parse(saved)!=zone
        }.map { it.first }
        val metadataProtected=if(unknownMeta)candidateIds else protected+zoneConflicts
        return metadataProtected
    }

    /** Reviewed local commit. Nested existing calendar/timing transactions run inside this
     * outer transaction. Any unexpected failure throws, rolling back every revision/row. */
    @Transaction internal open fun commitCanonicalSync(tripId: String,approvedKey: String): TripSyncCanonicalResult {
        if(checklistOperationCount(tripId)>0)return TripSyncCanonicalResult.BLOCKED
        val existing=syncCanonicalState(tripId)
        if(existing!=null&&existing.localCommitKey==approvedKey)
            return if(readCanonicalSync(tripId) is TripSyncCanonicalRead.Current)
                TripSyncCanonicalResult.ALREADY_COMMITTED else TripSyncCanonicalResult.BLOCKED
        val prepared=reviewCanonicalSync(tripId) as? TripSyncCanonicalReview.Ready ?: return TripSyncCanonicalResult.BLOCKED
        if(prepared.approvalKey!=approvedKey)return TripSyncCanonicalResult.INVALID
        val before=readSyncAnchor(tripId) ?: return TripSyncCanonicalResult.STALE
        if(before.trip.revision!=prepared.journal.reservedRevision)return TripSyncCanonicalResult.STALE
        var revision=before.trip.revision
        if(prepared.changesCalendar){
            check(writeCalendar(tripId,CalendarSnapshot(revision+1,prepared.events),emptySet()))
            revision++
            // Enrichment uses the existing protected/timing path. Never direct-upsert timing.
            for((id,timing) in prepared.newTimings){
                check(writeTiming(tripId,id,revision,TravelIntervalStorage.encode(timing)))
                revision++
            }
        }else{
            check(advance(tripId,revision,revision+1)==1)
            revision++
        }
        check(revision==prepared.expectedCommitRevision)
        val after=checkNotNull(readSyncAnchor(tripId))
        val finalRows=TripSyncCanonical.attachLegacy(after,prepared.rows)
        val state=TripSyncCanonical.state(after,prepared,finalRows)
        if(existing!=null)check(deleteReviewedCanonicalState(tripId,existing.localCommitKey,existing.payloadHash)==1)
        insertSyncCanonicalState(state)
        insertSyncCanonicalRows(finalRows)
        check(transitionSyncJournal(tripId,prepared.journal.reviewKey,TripSyncPersistence.WAITING,state.state)==1)
        check(readCanonicalSync(tripId) is TripSyncCanonicalRead.Current)
        return TripSyncCanonicalResult.COMMITTED
    }

    @Transaction open fun create(row:TripRow,events:List<EventRow>,stays:List<StayRow>){
        insertTrip(row)
        if(events.isNotEmpty())upsertEvents(events)
        stays.forEach{upsertStay(it)}
    }
    @Transaction open fun migrateLegacy(row:TripRow?,events:List<EventRow>){
        if(meta("legacy-import")!=null)return
        if(row!=null)create(row,events,emptyList())
        putMeta(MetaRow("legacy-import","1"))
    }
    @Transaction open fun readCalendar(tripId:String):CalendarSnapshot {
        val current=checkNotNull(trip(tripId))
        return CalendarSnapshot(current.revision,events(tripId).map{it.model()})
    }
    @Transaction open fun readTimelineRows(tripId:String):TripTimelineRows?{
        val current=trip(tripId)?:return null
        return TripTimelineRows(current,events(tripId))
    }
    @Transaction open fun readSelectedDayRows(
        tripId: String, date: LocalDate, expectedRevision: Long,
    ): Pair<TripTimelineRows, ZoneId?>? {
        val current = trip(tripId) ?: return null
        if (current.revision != expectedRevision || !current.supportsConfirmedZone(date)) return null
        val zone = meta(ConfirmedDayZone.key(tripId, date))?.let(ConfirmedDayZone::parse)
        return TripTimelineRows(current, events(tripId)) to zone
    }
    @Transaction open fun readIcsExportRows(tripId: String): TripIcsExportRows? {
        val current = trip(tripId)?.takeUnless { it.demo } ?: return null
        val rows = events(tripId)
        val prefix = plannedOvernightPrefix(tripId)
        val markers = metadataWithPrefix(prefix).associate { it.key to it.value }
        val overnight = rows.mapNotNull { row ->
            val marker = markers[prefix + row.id] ?: return@mapNotNull null
            val timing = if (row.travelTiming != null || !canRecordEventCompletion(row.model())) {
                PlannedOvernightRead.Unsupported
            } else decodePlannedOvernight(row, marker)
            row.id to timing
        }.toMap()
        val dates = (rows.map { LocalDate.parse(it.date) } + overnight.values
            .filterIsInstance<PlannedOvernightRead.Explicit>().map { it.endExclusive.toLocalDate() }).distinct()
        val zones = dates.mapNotNull { date ->
            if (!current.supportsConfirmedZone(date)) return@mapNotNull null
            meta(ConfirmedDayZone.key(tripId, date))?.let(ConfirmedDayZone::parse)?.let { date to it }
        }.toMap()
        return TripIcsExportRows(rows, zones, overnight, current, markers.isNotEmpty())
    }

    @Transaction open fun readConfirmedDayZone(
        tripId: String, date: LocalDate, expectedRevision: Long
    ): ZoneId? {
        val current = trip(tripId) ?: return null
        if (current.revision != expectedRevision || !current.supportsConfirmedZone(date)) return null
        return meta(ConfirmedDayZone.key(tripId, date))?.let(ConfirmedDayZone::parse)
    }

    /** This changes selected-day interpretation only, not stored event or booking clocks. */
    @Transaction open fun writeConfirmedDayZone(
        tripId: String, date: LocalDate, expectedRevision: Long, zoneId: String?
    ): Boolean {
        val current = trip(tripId) ?: return false
        if (current.revision != expectedRevision || !current.supportsConfirmedZone(date)) return false
        val verifiedId = if (zoneId == null) null else ConfirmedDayZone.parse(zoneId)?.id ?: return false
        val key = ConfirmedDayZone.key(tripId, date)
        if (meta(key) == verifiedId) return true
        if (expectedRevision == Long.MAX_VALUE || advance(tripId, expectedRevision, expectedRevision + 1) != 1) {
            return false
        }
        if (verifiedId == null) deleteMeta(key) else putMeta(MetaRow(key, verifiedId))
        return true
    }

    @Transaction open fun readEventCompletion(tripId: String, eventId: String, expectedRevision: Long): String? {
        val current = trip(tripId) ?: return null
        val row = event(tripId, eventId) ?: return null
        if (current.demo || current.revision != expectedRevision || row.travelTiming != null ||
            !canRecordEventCompletion(row.model())) return null
        return meta(eventCompletionKey(tripId, eventId))
    }

    @Transaction open fun writeEventCompletion(
        tripId: String, eventId: String, expectedRevision: Long,
        previous: String?, next: String?,
    ): Boolean {
        val current = trip(tripId) ?: return false
        val row = event(tripId, eventId) ?: return false
        val planned = row.model()
        if (current.demo || current.revision != expectedRevision || row.travelTiming != null ||
            !canRecordEventCompletion(planned)) return false
        val key = eventCompletionKey(tripId, eventId)
        if (meta(key) != previous) return false
        if (next == null) deleteMeta(key) else {
            val parsed = EventCompletion.decode(next) ?: return false
            val baseline = if (previous == null) EventCompletion.fromPlanned(planned)
                else EventCompletion.decode(previous) ?: return false
            if (parsed.withoutActual() != baseline.withoutActual())
                return false
            putMeta(MetaRow(key, next))
        }
        return true
    }

    /** Read only: planned overnight markers are not written or exposed by the app. */
    @Transaction open fun readPlannedOvernight(tripId: String, eventId: String, revision: Long): PlannedOvernightRead? {
        val current = trip(tripId) ?: return null
        val row = event(tripId, eventId) ?: return null
        if (current.demo || current.revision != revision) return null
        val saved = meta(plannedOvernightKey(tripId, eventId)) ?: return PlannedOvernightRead.Legacy
        if (row.travelTiming != null || !canRecordEventCompletion(row.model())) return PlannedOvernightRead.Unsupported
        return decodePlannedOvernight(row, saved)
    }

    /** Read one explicit event and both already-confirmed day zones at its exact calendar revision. */
    @Transaction open fun readOvernightReview(
        tripId: String, expected: Event, revision: Long,
    ): PlannedOvernightReview? {
        val current = trip(tripId) ?: return null
        val row = event(tripId, expected.id) ?: return null
        if (current.demo || current.revision != revision || row.model() != expected ||
            row.travelTiming != null || !canRecordEventCompletion(expected)) return null
        val marker = meta(plannedOvernightKey(tripId, expected.id)) ?: return null
        val explicit = decodePlannedOvernight(row, marker) as? PlannedOvernightRead.Explicit ?: return null
        val dates = setOf(explicit.start.toLocalDate(), explicit.endExclusive.toLocalDate())
        if (dates.any { !current.supportsConfirmedZone(it) }) return null
        val zones = dates.mapNotNull { date ->
            meta(ConfirmedDayZone.key(tripId, date))?.let(ConfirmedDayZone::parse)?.let { date to it }
        }.toMap()
        return PlannedOvernightReview(explicit, zones)
    }

    /** Apply one already prepared transition, including its exact inverse, as one Room write. */
    @Transaction
    internal open fun applyOvernightTimingChange(change: OvernightTimingChange): Boolean {
        val expected = change.trip
        if (expected.demo || expected.revision < 0 || expected.revision == Long.MAX_VALUE) return false
        val before = change.before
        val after = change.after
        val old = before.row
        val proposed = after.row
        if (old.tripId != expected.id || old.travelTiming != null || !canRecordEventCompletion(old.model()) ||
            proposed != old.copy(start = proposed.start, end = proposed.end) || before == after
        ) return false
        val key = plannedOvernightKey(expected.id, old.id)
        if (trip(expected.id) != expected || event(expected.id, old.id) != old || meta(key) != before.marker) {
            return false
        }
        fun stillConfirmed(state: OvernightTimingState): Boolean {
            val explicit = decodePlannedOvernight(state.row, state.marker)
                as? PlannedOvernightRead.Explicit ?: return false
            val dates = setOf(explicit.start.toLocalDate(), explicit.endExclusive.toLocalDate())
            if (dates.any { !expected.supportsConfirmedZone(it) }) return false
            val zones = dates.mapNotNull { date ->
                meta(ConfirmedDayZone.key(expected.id, date))?.let(ConfirmedDayZone::parse)?.let { date to it }
            }.toMap()
            return resolveOvernightIcsExportTiming(explicit, zones) == state.timing
        }
        if (!stillConfirmed(before) || !stillConfirmed(after)) return false
        if (advance(expected.id, expected.revision, expected.revision + 1) != 1) return false
        upsertEvents(listOf(proposed))
        putMeta(MetaRow(key, after.marker))
        return true
    }

    /** Exact read-only check. The normal calendar/undo store cannot yet save an overnight marker. */
    @Transaction open fun readOvernightTimingDraft(
        tripId: String, expected: Event, revision: Long, prior: PlannedOvernightReview,
        input: OvernightTimingFields,
    ): PlannedOvernightTimingDraft? {
        val reviewed = readOvernightReview(tripId, expected, revision) ?: return null
        if (reviewed != prior) return null
        val saved = reviewed.interval ?: return null
        val current = trip(tripId) ?: return null
        val proposal = parseOvernightTiming(input, reviewed.marker.start.toLocalDate()) ?: return null
        val endDate = proposal.endExclusive.toLocalDate()
        if (!current.supportsConfirmedZone(endDate)) return null
        val endZone = meta(ConfirmedDayZone.key(tripId, endDate))?.let(ConfirmedDayZone::parse)
        if (endZone != saved.end.zone) return null
        val candidate = resolveOvernightIcsExportTiming(
            proposal, mapOf(proposal.start.toLocalDate() to saved.start.zone, endDate to saved.end.zone),
        ) ?: return null
        val snapshot = readIcsExportRows(tripId) ?: return null
        if (snapshot.trip.revision != revision) return null
        val occupied = snapshot.events.filter { it.id != expected.id }.map { row ->
            when (val marker = snapshot.overnight[row.id]) {
                is PlannedOvernightRead.Explicit -> resolveOvernightIcsExportTiming(marker, snapshot.zones)
                PlannedOvernightRead.Legacy, PlannedOvernightRead.Unsupported -> null
                null -> {
                    val event = row.model()
                    resolveIcsExportTiming(event, row.decodedTiming(), snapshot.zones[event.date])
                }
            }
        }
        val conflict = when {
            occupied.any { it?.overlaps(candidate) == true } -> OvernightDraftConflict.Conflict
            occupied.any { it == null } -> OvernightDraftConflict.Unresolved
            else -> OvernightDraftConflict.NoKnownOverlap
        }
        val ready = if (conflict == OvernightDraftConflict.NoKnownOverlap) {
            val row = snapshot.events.singleOrNull { it.id == expected.id } ?: return null
            val marker = meta(plannedOvernightKey(tripId, expected.id)) ?: return null
            prepareOvernightTimingChange(current, row, marker, saved, candidate)
        } else null
        return PlannedOvernightTimingDraft(candidate, conflict, ready)
    }

    @Transaction open fun readOriginalLocalSchedule(tripId: String, eventId: String, revision: Long): String? {
        val current = trip(tripId) ?: return null
        val row = event(tripId, eventId) ?: return null
        if (current.demo || current.revision != revision || row.travelTiming != null ||
            !canRecordEventCompletion(row.model())) return null
        return meta(originalLocalScheduleKey(tripId, eventId))
    }

    /** The old clocks and successful one-row manual edit commit in the same transaction. */
    @Transaction open fun writeManualClockEdit(
        tripId: String, eventId: String, next: CalendarSnapshot, authorizedProtectedIds: Set<String>,
    ): Boolean {
        val current = trip(tripId) ?: return false
        if (current.revision == Long.MAX_VALUE || next.revision != current.revision + 1) return false
        val before = events(tripId)
        val row = before.singleOrNull { it.id == eventId } ?: return false
        val old = row.model()
        val edited = next.events.singleOrNull { it.id == eventId } ?: return false
        val expected = before.associate { it.id to if (it.id == eventId) edited else it.model() }
        if (next.events.size != expected.size || next.events.associateBy(Event::id) != expected) return false
        val key = originalLocalScheduleKey(tripId, eventId)
        val capture = !current.demo && row.travelTiming == null && canRecordEventCompletion(old) &&
            canRecordEventCompletion(edited) &&
            (old.date != edited.date || old.start != edited.start || old.end != edited.end) && meta(key) == null
        if (!writeCalendar(tripId, next, authorizedProtectedIds)) return false
        if (capture) putMeta(MetaRow(key, EventCompletion.fromPlanned(old).encode()))
        return true
    }

    /** Only the explicit new manual EventEditor action calls this path. Origin is created atomically
     * after one exact new ordinary event, never inferred for pre-existing or other editor/import rows. */
    @Transaction internal open fun writeManualNativePlanCreation(tripId:String,created:Event,expectedRevision:Long,
        next:CalendarSnapshot,authorizedProtectedIds:Set<String>):Boolean {
        val current=trip(tripId)?:return false
        if(current.revision!=expectedRevision||expectedRevision==Long.MAX_VALUE||next.revision!=expectedRevision+1)return false
        val before=events(tripId)
        if(before.any{it.id==created.id}||next.events.size!=before.size+1||
            next.events.associateBy(Event::id)!=(before.map{it.model()}+created).associateBy(Event::id))return false
        val mark=!current.demo&&!created.locked&&syncCanonicalState(tripId)==null&&syncJournal(tripId)==null
        if(!writeCalendar(tripId,next,authorizedProtectedIds))return false
        if(mark){
            check(event(tripId,created.id)==created.row(tripId))
            check(nativeCalendarOrigin(tripId,created.id)==null)
            insertNativeCalendarOrigin(TripCalendarNativeOrigin(tripId,created.id,UUID.randomUUID().toString()))
            check(nativeCalendarOrigin(tripId,created.id)!=null)
        }
        return true
    }

    @Transaction internal open fun nativePlanTimingReview(tripId:String,expected:Event,revision:Long):NativePlanTimingReview =
        NativeTripCalendarProjection.timingReview(this,tripId,expected,revision)
    @Transaction internal open fun saveNativePlanTiming(review:NativePlanTimingReview.Ready,startOffset:ZoneOffset,
        endOffset:ZoneOffset):Boolean {
        if(nativePlanTimingReview(review.tripId,review.event,review.revision)!=review)return false
        val interval=review.interval(startOffset,endOffset)?:return false
        return writeTiming(review.tripId,review.event.id,review.revision,TravelIntervalStorage.encode(interval))
    }

    @Transaction open fun deleteTrip(id:String):Int {
        if(trip(id)==null||checklistOperationCount(id)>0)return 0
        // Retain only domain-separated anti-replay digests; the existing FK cascade removes all event payloads.
        for(row in calendarJournalForRetirement(id)){
            val digest=retiredCalendarScope(row.tripId,row.accountKey,row.calendarId,row.remoteId)
            insertRetiredCalendarMutationScope(TripCalendarRetiredScope(digest))
            check(retiredCalendarMutationScope(digest)==digest)
        }
        val deleted = deleteTripRow(id)
        check(deleted==1)
        check(localTripIncarnation(id)==null)
        if (deleted == 1) {
            deleteMetaPrefix(ConfirmedDayZone.tripPrefix(id))
            deleteMetaPrefix(eventCompletionPrefix(id))
            deleteMetaPrefix(originalLocalSchedulePrefix(id))
        }
        return deleted
    }

    private fun TripRow.supportsConfirmedZone(date: LocalDate): Boolean =
        id.isNotBlank() && !demo && revision >= 0 && date in LocalDate.parse(start)..LocalDate.parse(end)
    @Transaction open fun readWorkspace(tripId:String):CalendarWorkspace {
        val current=checkNotNull(trip(tripId))
        val rows = events(tripId)
        val trip = current.model()
        val prefix = plannedOvernightPrefix(tripId)
        val markers = if (current.demo) emptyMap() else metadataWithPrefix(prefix).associate { it.key to it.value }
        val marked = rows.mapNotNull { row ->
            val stored = markers[prefix + row.id] ?: return@mapNotNull null
            val read = if (row.travelTiming != null || !canRecordEventCompletion(row.model())) {
                PlannedOvernightRead.Unsupported
            } else decodePlannedOvernight(row, stored)
            row.id to if (read is PlannedOvernightRead.Explicit &&
                (read.start.toLocalDate() !in trip.start..trip.end || read.endExclusive.toLocalDate() !in trip.start..trip.end)
            ) PlannedOvernightRead.Unsupported else read
        }.toMap()
        return CalendarWorkspace(trip, CalendarSnapshot(current.revision, rows.map { it.model() }),
            stays(tripId).map { it.model() }, rows.filter { it.travelTiming != null }.mapTo(mutableSetOf()) { it.id },
            PlannedOvernightOccupancy(current.revision, marked), rows.bookingScheduleRead())

    }
    @Transaction open fun writeCalendar(tripId:String,next:CalendarSnapshot,authorizedProtectedIds:Set<String>):Boolean{
        val current=trip(tripId)?:return false
        if(next.revision!=current.revision+1)return false
        val start=LocalDate.parse(current.start);val end=LocalDate.parse(current.end)
        if(next.events.any{it.date !in start..end})return false
        if(next.events.map{it.id}.distinct().size!=next.events.size)return false
        val previous=events(tripId).associateBy{it.id}
        val currentEvents=previous.mapValues{it.value.model()}
        val nextById = next.events.associateBy { it.id }
        val markedOvernight = previous.keys.filterTo(mutableSetOf()) {
            meta(plannedOvernightKey(tripId, it)) != null
        }
        // Event-only whole-calendar history must not edit or orphan an overnight marker.
        if (markedOvernight.any { currentEvents[it] != nextById[it] }) return false
        if ((currentEvents.keys + nextById.keys).any { id ->
                isReviewedParisWalkPairEvent(id) && currentEvents[id] != nextById[id]
            }
        ) return false
        // Reviewed visits keep authoritative source history and resolved timing through their own editor.
        if (next.events.any { event ->
                when (reviewedVenueForEventId(event.id)) {
                    ReviewedParisVenue.NELSON -> currentEvents[event.id]?.let { it != event } == true
                    ReviewedParisVenue.MONCEAU -> currentEvents[event.id] != event
                    null -> false
                }
            }
        ) return false
        if (next.events.any { isNantesReviewedEvent(it.id) && currentEvents[it.id] != it }) return false
        // Compare against the persisted rows in this same transaction, not a caller's old copy.
        val protectedIds=changedProtectedIds(currentEvents.values,next.events.associateBy{it.id})
        if(!authorizedProtectedIds.containsAll(protectedIds))return false
        if(next.events.any{event->currentEvents[event.id]!=event&&validate(event,next.events)!=null})return false
        val rows=next.events.map{event->
            val row=event.row(tripId)
            val existing=previous[event.id]
            if (existing != null && event.id in markedOvernight) return@map existing
            // Retain both valid and unrecognized records on edits unrelated to timing.
            if(existing!=null&&LocalDate.parse(existing.date)==event.date&&
                LocalTime.parse(existing.start)==event.start&&existing.end?.let(LocalTime::parse)==event.end){
                row.copy(travelTiming=existing.travelTiming)
            }else row
        }
        if(rows.any{row->
            val existing=previous[row.id]
            existing?.travelTiming!=null&&row.travelTiming==null&&
                TravelIntervalStorage.decode(existing.travelTiming)==TravelIntervalStorage.Read.Invalid
        })return false
        val nextIds=rows.map{it.id}.toSet()
        val removed=previous.keys.filter{it !in nextIds}
        if(advance(tripId,current.revision,next.revision)!=1)return false
        if (removed.isNotEmpty()) {
            deleteEvents(tripId, removed)
            removed.forEach {
                deleteMeta(eventCompletionKey(tripId, it))
                deleteMeta(originalLocalScheduleKey(tripId, it))
            }
        }
        val changed=rows.filter{previous[it.id]!=it}
        if(changed.isNotEmpty())upsertEvents(changed)
        check(events(tripId).associateBy{it.id}==rows.associateBy{it.id})
        return true
    }
    /** One consistent read of the exact saved trip, event, revision and confirmed clock. */
    @Transaction open fun readGoogleCalendarOutbound(review: GoogleCalendarOutboundReview): EventRow? {
        val current = trip(review.trip.id) ?: return null
        val date = review.event.date
        if (current.model() != review.trip || current.revision != review.revision ||
            !current.supportsConfirmedZone(date)) return null
        val zone = meta(ConfirmedDayZone.key(current.id, date))?.let(ConfirmedDayZone::parse)
        if (zone != review.zone) return null
        val saved = event(current.id, review.event.id) ?: return null
        if (saved.locked || saved.travelTiming != null || saved.model() != review.event) return null
        return saved
    }

    /** A Google review can insert only its exact selected rows, never update another event or booking. */
    @Transaction open fun writeGoogleCalendarInbound(approval: GoogleCalendarInboundApproval, next: CalendarSnapshot): Boolean {
        val row = trip(approval.trip.id) ?: return false
        if (row.model() != approval.trip || row.revision != approval.revision || row.demo ||
            approval.revision == Long.MAX_VALUE || next.revision != approval.revision + 1) return false
        val current = events(row.id).map { it.model() }
        val zones = approval.dayZones.mapValues { (day, _) ->
            meta(ConfirmedDayZone.key(row.id, day))?.let(ConfirmedDayZone::parse) ?: return false
        }
        if (zones != approval.dayZones) return false
        val fresh = prepareGoogleCalendarInbound(CalendarWorkspace(approval.trip,
            CalendarSnapshot(row.revision, current), emptyList()), approval.selections, zones) ?: return false
        if (fresh.events != approval.events) return false
        val exact = current + fresh.events
        if (next.events.size != exact.size || next.events.associateBy(Event::id) != exact.associateBy(Event::id)) return false
        return writeCalendar(row.id, next, emptySet())
    }

    /** Only this existing ordinary, unzoned row may change, and only its local end. */
    @Transaction open fun writeLocalCalendarResize(tripId: String, eventId: String, next: CalendarSnapshot): Boolean {
        val trip = trip(tripId) ?: return false
        if (trip.demo || trip.revision == Long.MAX_VALUE || next.revision != trip.revision + 1) return false
        val rows = events(tripId)
        val previous = rows.singleOrNull { it.id == eventId } ?: return false
        val old = previous.model()
        if (!canResizeLocalCalendarEvent(old, previous.travelTiming != null)) return false
        val edited = next.events.singleOrNull { it.id == eventId } ?: return false
        val end = edited.end ?: return false
        if (edited != old.copy(end = end) || end == old.end || !isValidLocalResizeEnd(old.start, end)) return false
        if (next.events.size != rows.size ||
            next.events.associateBy { it.id } != rows.associate { it.id to if (it.id == eventId) edited else it.model() }
        ) return false
        return writeManualClockEdit(tripId, eventId, next, emptySet())
    }

    /** Add one explicitly confirmed local plan; never upsert or alter a previously stored event. */
    @Transaction open fun appendImportedBooking(
        expectedTrip: Trip, expectedRevision: Long, candidate: EventRow, source: UnverifiedBookingSource,
    ): ReviewedVisitWrite {
        val current = trip(expectedTrip.id) ?: return ReviewedVisitWrite.STALE
        if (current.model() != expectedTrip || current.demo || current.revision != expectedRevision ||
            current.revision < 0 || current.revision == Long.MAX_VALUE
        ) return ReviewedVisitWrite.STALE
        if (candidate.tripId != current.id || !isCanonicalBookingId(candidate.id) ||
            candidate.locked || candidate.notes != source.notes ||
            candidate.category != Category.OTHER.name || candidate.location.isNotEmpty() || candidate.end == null
        ) return ReviewedVisitWrite.CONFLICT
        val timing = (candidate.decodedTiming() as? TravelIntervalStorage.Read.Resolved)?.interval
            ?: return ReviewedVisitWrite.CONFLICT
        val validation = validateBookingTextFields(BookingTextFields(
            candidate.title, candidate.date, candidate.start, candidate.end, timing.start.zone.id,
        ), expectedTrip) as? BookingTextValidation.Ready ?: return ReviewedVisitWrite.CONFLICT
        val draft = validation.draft
        if (candidate.title != draft.title || draft.timing != timing ||
            candidate.travelTiming != TravelIntervalStorage.encode(draft.timing)
        ) return ReviewedVisitWrite.CONFLICT
        val previous = events(current.id)
        if (previous.any { it.id == candidate.id } || draft.possibleDuplicate(previous.map { it.model() })) {
            return ReviewedVisitWrite.CONFLICT
        }
        if (previous.bookingScheduleRead().conflict(draft) != null) return ReviewedVisitWrite.CONFLICT
        if (advance(current.id, expectedRevision, expectedRevision + 1) != 1) return ReviewedVisitWrite.STALE
        insertReviewedVisit(candidate)
        check(event(current.id, candidate.id) == candidate)
        check(events(current.id).filterNot { it.id == candidate.id } == previous)
        return ReviewedVisitWrite.SAVED
    }

    /** Insert a single explicitly accepted visit and its resolved timing in one Room transaction. */
    @Transaction open fun appendReviewedGardenVisit(
        candidate: EventRow, expectedRevision: Long, checkedAt: Instant, now: Instant,
        confirmedGapStart: Instant? = null, confirmedGapEnd: Instant? = null,
    ): ReviewedVisitWrite {
        val current = trip(candidate.tripId) ?: return ReviewedVisitWrite.STALE
        val date = runCatching { LocalDate.parse(candidate.date) }.getOrNull() ?: return ReviewedVisitWrite.CONFLICT
        if (!current.supportsConfirmedZone(date) ||
            !isExplicitParisFranceDestination(current.destinations)
        ) return ReviewedVisitWrite.STALE
        val zoneRecord = meta(ConfirmedDayZone.key(current.id, date))
        val zone = zoneRecord?.let(ConfirmedDayZone::parse)
        val confirmedGap = if (confirmedGapStart == null && confirmedGapEnd == null) null else {
            if (confirmedGapStart == null || confirmedGapEnd == null || confirmedGapStart >= confirmedGapEnd) {
                return ReviewedVisitWrite.CONFLICT
            }
            ItineraryTimeWindow(confirmedGapStart, confirmedGapEnd)
        }
        if ((zoneRecord != null || confirmedGap != null) && zone != parisReviewZone) return ReviewedVisitWrite.STALE
        val timing = runCatching { (candidate.decodedTiming() as? TravelIntervalStorage.Read.Resolved)?.interval }
            .getOrNull() ?: return ReviewedVisitWrite.CONFLICT
        // Retain the persisted-booking protection: this path has no update/delete primitive.
        val venue = reviewedVenueForEventId(candidate.id) ?: return ReviewedVisitWrite.CONFLICT
        if (candidate.id != venue.eventId(date) || candidate.title != venue.title ||
            candidate.category != Category.SIGHTSEEING.name || candidate.locked || candidate.end == null ||
            candidate.location != venue.location || candidate.notes != venue.notes(checkedAt)
        ) return ReviewedVisitWrite.CONFLICT
        val previous = events(current.id)
        if (previous.any { it.id in reviewedParisWalkPairIds(date) }) return ReviewedVisitWrite.CONFLICT
        val saved = previous.firstOrNull { it.id == candidate.id }
        if (saved != null) {
            return if (candidate == saved) ReviewedVisitWrite.ALREADY_SAVED else ReviewedVisitWrite.CONFLICT
        }
        if (expectedRevision != current.revision || current.revision == Long.MAX_VALUE ||
            !reviewedGardenTimingIsFresh(date, checkedAt, timing, now, venue, confirmedGap)
        ) return ReviewedVisitWrite.STALE
        if (validate(candidate.model(), previous.map { it.model() }) != null) return ReviewedVisitWrite.CONFLICT
        for (existing in previous) {
            when (val resolved = existing.decodedTiming()) {
                is TravelIntervalStorage.Read.Resolved -> {
                    if (resolved.interval.overlaps(timing)) return ReviewedVisitWrite.CONFLICT
                }
                TravelIntervalStorage.Read.Legacy, TravelIntervalStorage.Read.Invalid -> {
                    if (LocalDate.parse(existing.date) <= date.plusDays(2)) return ReviewedVisitWrite.CONFLICT
                }
            }
        }
        if (advance(current.id, expectedRevision, expectedRevision + 1) != 1) return ReviewedVisitWrite.STALE
        insertReviewedVisit(candidate)
        check(event(current.id, candidate.id) == candidate)
        check(events(current.id).filterNot { it.id == candidate.id } == previous)
        return ReviewedVisitWrite.SAVED
    }

    @Transaction open fun appendReviewedNantesGardenSlot(
        approval: ReviewedNantesGardenSlot, expectedTrip: Trip, now: Instant,
    ): ReviewedVisitWrite {
        val day = approval.day
        val trip = trip(day.tripId) ?: return ReviewedVisitWrite.STALE
        if (trip.model() != expectedTrip || !trip.supportsConfirmedZone(day.date) ||
            !trip.destinations.trim().equals("Nantes, France", ignoreCase = true)
        ) return ReviewedVisitWrite.STALE
        val zone = meta(ConfirmedDayZone.key(trip.id, day.date))?.let(ConfirmedDayZone::parse)
            ?: return ReviewedVisitWrite.STALE
        if (zone != nantesGardenZone || trip.revision == Long.MAX_VALUE ||
            !approval.stillMatches(DayPreviewContext(trip.id, trip.revision, day.date, zone), now)
        ) return ReviewedVisitWrite.STALE
        val timing = approval.timing()
        val candidate = approval.event().row(trip.id).copy(travelTiming = TravelIntervalStorage.encode(timing))
        val before = events(trip.id)
        if (before.any { it.id == candidate.id } ||
            validate(candidate.model(), before.map { it.model() }) != null
        ) return ReviewedVisitWrite.CONFLICT
        for (existing in before) {
            when (val read = existing.decodedTiming()) {
                is TravelIntervalStorage.Read.Resolved ->
                    if (read.interval.overlaps(timing)) return ReviewedVisitWrite.CONFLICT
                TravelIntervalStorage.Read.Legacy, TravelIntervalStorage.Read.Invalid ->
                    if (LocalDate.parse(existing.date) <= day.date.plusDays(2)) return ReviewedVisitWrite.CONFLICT
            }
        }
        if (advance(trip.id, day.revision, day.revision + 1) != 1) return ReviewedVisitWrite.STALE
        insertReviewedVisit(candidate)
        check(events(trip.id).toSet() == (before + candidate).toSet())
        return ReviewedVisitWrite.SAVED
    }

    /** Atomically append the confirmed two visits and the full intervening walk. */
    @Transaction open fun appendReviewedParisWalkPair(approval: ReviewedParisWalkPair, now: Instant): ReviewedVisitWrite {
        val day = approval.day
        val current = trip(day.tripId) ?: return ReviewedVisitWrite.STALE
        if (day.zone != parisReviewZone || !current.supportsConfirmedZone(day.date) ||
            parisTripEvidenceScope(current.model(), day.date, now) != ParisTripEvidenceScope.ELIGIBLE
        ) return ReviewedVisitWrite.STALE
        val zoneRecord = meta(ConfirmedDayZone.key(current.id, day.date))
        if (zoneRecord != null && ConfirmedDayZone.parse(zoneRecord) != parisReviewZone) return ReviewedVisitWrite.STALE
        val previous = events(current.id)
        val rows = approval.members().map { (event, timing) ->
            event.row(current.id).copy(travelTiming = TravelIntervalStorage.encode(timing))
        }
        val occupiedIds = reviewedParisWalkPairIds(day.date)
        val priorMembers = previous.filter { it.id in occupiedIds }
        if (priorMembers.isNotEmpty()) {
            return if (priorMembers.toSet() == rows.toSet()) ReviewedVisitWrite.ALREADY_SAVED
            else ReviewedVisitWrite.CONFLICT
        }
        if (current.revision != day.revision || day.revision == Long.MAX_VALUE || now >= approval.shown.expiresAt) {
            return ReviewedVisitWrite.STALE
        }
        if (previous.any { it.id in ReviewedParisVenue.entries.map { venue -> venue.eventId(day.date) } }) {
            return ReviewedVisitWrite.CONFLICT
        }
        val timeline = TripTimelineSnapshot(
            current.model(), current.revision, previous.map { TripTimelineEntry(it.model(), it.decodedTiming()) },
        )
        if (!approval.stillMatches(timeline, now)) return ReviewedVisitWrite.CONFLICT
        if (advance(current.id, day.revision, day.revision + 1) != 1) return ReviewedVisitWrite.STALE
        rows.forEach(::insertReviewedVisit)
        check(events(current.id).toSet() == (previous + rows).toSet())
        return ReviewedVisitWrite.SAVED
    }

    /** Remove only the complete local plan after an explicit group confirmation. */
    @Transaction open fun removeReviewedParisWalkPair(tripId: String, date: LocalDate, revision: Long): ReviewedVisitWrite {
        val current = trip(tripId) ?: return ReviewedVisitWrite.STALE
        if (!current.supportsConfirmedZone(date) || current.revision != revision || revision == Long.MAX_VALUE) {
            return ReviewedVisitWrite.STALE
        }
        val ids = reviewedParisWalkPairIds(date)
        val before = events(tripId)
        val members = before.filter { it.id in ids }
        if (members.map { it.id }.toSet() != ids || members.any {
                it.locked || it.date != date.toString() || it.decodedTiming() !is TravelIntervalStorage.Read.Resolved
            }
        ) return ReviewedVisitWrite.CONFLICT
        if (advance(tripId, revision, revision + 1) != 1) return ReviewedVisitWrite.STALE
        deleteEvents(tripId, ids.toList())
        check(events(tripId) == before.filterNot { it.id in ids })
        return ReviewedVisitWrite.SAVED
    }

    /** One same-day civil-time edit; the old evidence stays historical and no other row is written. */
    @Transaction open fun editReviewedGardenVisit(
        tripId: String, eventId: String, expectedRevision: Long, day: LocalDate,
        start: LocalTime, end: LocalTime,
    ): ReviewedVisitWrite {
        val current = trip(tripId) ?: return ReviewedVisitWrite.STALE
        if (current.revision != expectedRevision || expectedRevision == Long.MAX_VALUE ||
            !current.supportsConfirmedZone(day)
        ) return ReviewedVisitWrite.STALE
        val zoneRecord = meta(ConfirmedDayZone.key(tripId, day))
        if (zoneRecord != null && ConfirmedDayZone.parse(zoneRecord) != parisReviewZone) return ReviewedVisitWrite.STALE
        val original = event(tripId, eventId) ?: return ReviewedVisitWrite.STALE
        val venue = reviewedVenueForEventId(eventId) ?: return ReviewedVisitWrite.CONFLICT
        if (venue == ReviewedParisVenue.MONCEAU && !isExplicitParisFranceDestination(current.destinations)) {
            return ReviewedVisitWrite.STALE
        }
        if (original.locked || original.date != day.toString() || eventId != venue.eventId(day) ||
            original.category != Category.SIGHTSEEING.name || original.location != venue.location ||
            (venue == ReviewedParisVenue.MONCEAU && original.title != venue.title)
        ) return ReviewedVisitWrite.CONFLICT
        val oldTiming = (original.decodedTiming() as? TravelIntervalStorage.Read.Resolved)?.interval
            ?: return ReviewedVisitWrite.CONFLICT
        if (oldTiming.start.zone != parisReviewZone || oldTiming.end.zone != parisReviewZone ||
            oldTiming.end.localTime.toLocalDate() != day
        ) return ReviewedVisitWrite.CONFLICT
        val old = original.model()
        val notes = historicalReviewedGardenNotes(old) ?: return ReviewedVisitWrite.CONFLICT
        val timing = resolveReviewedGardenEdit(day, start, end) ?: return ReviewedVisitWrite.CONFLICT
        if (old.start == start && old.end == end) return ReviewedVisitWrite.ALREADY_SAVED
        val others = events(tripId).filterNot { it.id == eventId }
        if (validate(old.copy(start = start, end = end), others.map { it.model() }) != null) {
            return ReviewedVisitWrite.CONFLICT
        }
        for (other in others) {
            when (val interval = other.decodedTiming()) {
                is TravelIntervalStorage.Read.Resolved -> {
                    if (interval.interval.overlaps(timing)) return ReviewedVisitWrite.CONFLICT
                }
                TravelIntervalStorage.Read.Legacy, TravelIntervalStorage.Read.Invalid -> {
                    if (LocalDate.parse(other.date) <= day.plusDays(2)) return ReviewedVisitWrite.CONFLICT
                }
            }
        }
        val encoded = TravelIntervalStorage.encode(timing)
        if (advance(tripId, expectedRevision, expectedRevision + 1) != 1) return ReviewedVisitWrite.STALE
        check(updateReviewedVisitTimes(tripId, eventId, start.toString(), end.toString(), notes, encoded) == 1)
        check(event(tripId, eventId) == original.copy(
            start = start.toString(), end = end.toString(), notes = notes, travelTiming = encoded,
        ))
        check(events(tripId).filterNot { it.id == eventId } == others)
        return ReviewedVisitWrite.SAVED
    }

    @Transaction open fun writeTiming(tripId:String,eventId:String,expectedRevision:Long,record:String):Boolean{
        val current=trip(tripId)?:return false
        if(current.revision!=expectedRevision)return false
        val event=event(tripId,eventId)?:return false
        val timing=(TravelIntervalStorage.decode(record) as? TravelIntervalStorage.Read.Resolved)?.interval?:return false
        // This enriches an existing event; editing its visible local clocks is a separate operation.
        if(!event.matchesLocalTiming(timing))return false
        if(event.travelTiming==record)return true
        if(isReviewedParisWalkPairEvent(eventId))return false
        // A protected booking can gain explicit timing only if both original clocks are known
        // and unchanged. This path has no approval to replace an existing protected instant.
        if(event.locked&&(event.travelTiming!=null||event.end==null||
            timing.end.localTime.toLocalDate()!=LocalDate.parse(event.date)))return false
        // Do not overwrite a record needing explicit repair or a newer format.
        if(event.decodedTiming()==TravelIntervalStorage.Read.Invalid)return false
        if(advance(tripId,expectedRevision,expectedRevision+1)!=1)return false
        check(updateTiming(tripId,eventId,record)==1)
        return true
    }
    @Transaction open fun changeTrip(trip:Trip):Boolean{
        val existing=trip(trip.id)?:return false
        if(validateTrip(trip)!=null)return false
        if(events(trip.id).any{LocalDate.parse(it.date) !in trip.start..trip.end})return false
        if(stays(trip.id).any{LocalDate.parse(it.checkIn)<trip.start||LocalDate.parse(it.checkOut)>trip.end.plusDays(1)})return false
        if(trip==existing.model())return true
        if (updateTrip(trip.row(existing.revision + 1)) != 1) return false
        if (trip.destinations != existing.destinations ||
            trip.start.toString() != existing.start || trip.end.toString() != existing.end || trip.demo != existing.demo
        ) {
            deleteMetaPrefix(ConfirmedDayZone.tripPrefix(trip.id))
        }
        return true
    }
    /** A real lodging mutation is part of the same trip revision as events and
     * workbook anchors. Validate and advance before writing any lodging row. */
    @Transaction open fun saveStay(tripId:String,stay:Stay):Boolean{
        val current=trip(tripId)?:return false
        val previous=stays(tripId)
        if(validateStay(stay,current.model(),previous.map{it.model()})!=null)return false
        val next=stay.row(tripId)
        if(previous.any{it==next})return true
        if(current.revision==Long.MAX_VALUE||advance(tripId,current.revision,current.revision+1)!=1)return false
        upsertStay(next)
        // Upsert returns Unit: an ignored SQLite write must roll back the revision.
        check(stays(tripId).singleOrNull{it.id==stay.id}==next)
        return true
    }

    /** Absent/invalid/exhausted removals never advance. If the row removal
     * cannot be proven after CAS, Room rolls back the revision and deletion. */
    @Transaction open fun removeStay(tripId:String,stayId:String):Boolean{
        val current=trip(tripId)?:return false
        if(stays(tripId).none{it.id==stayId})return false
        if(current.revision==Long.MAX_VALUE||advance(tripId,current.revision,current.revision+1)!=1)return false
        check(deleteStay(tripId,stayId)==1)
        return true
    }
}
@Database(entities=[TripRow::class,EventRow::class,StayRow::class,MetaRow::class,
    TripSyncJournalRow::class,TripSyncDraftRow::class,TripSyncCanonicalState::class,
    TripSyncCanonicalRow::class,TripCalendarJournalRow::class,TripCalendarRetiredScope::class,TripCalendarInboundCheckpointRow::class,TripCalendarNativeOrigin::class,TripGoogleForegroundOrigin::class,TripLocalIncarnation::class,TripChecklistOperationRow::class,TripWorkbookRebaseReceipt::class,TripWorkbookRebaseArchive::class],version=12,exportSchema=true)
abstract class TravelDatabase:RoomDatabase(){
    abstract fun travelDao():TravelDao
    companion object{
        internal val MIGRATION_1_2=object:Migration(1,2){
            override fun migrate(db:SupportSQLiteDatabase){
                // Existing civil times do not identify a zone; leave them exactly as stored.
                db.execSQL("ALTER TABLE events ADD COLUMN travelTiming TEXT")
            }
        }
        internal val MIGRATION_2_3=object:Migration(2,3){
            override fun migrate(db:SupportSQLiteDatabase){
                db.execSQL("CREATE TABLE IF NOT EXISTS trip_sync_journal (tripId TEXT NOT NULL PRIMARY KEY, " +
                    "selectedFileId TEXT NOT NULL, format TEXT NOT NULL, selectionNonce TEXT NOT NULL, " +
                    "reviewKey TEXT NOT NULL, anchorHash TEXT NOT NULL, sourceRevision INTEGER NOT NULL, " +
                    "reservedRevision INTEGER NOT NULL, remoteVersion TEXT NOT NULL, localFingerprint TEXT NOT NULL, " +
                    "remoteFingerprint TEXT NOT NULL, baseFingerprint TEXT NOT NULL, mergedFingerprint TEXT NOT NULL, " +
                    "payloadHash TEXT NOT NULL, needsLocalWrite INTEGER NOT NULL, needsRemoteWrite INTEGER NOT NULL, " +
                    "state TEXT NOT NULL, FOREIGN KEY(tripId) REFERENCES trips(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE TABLE IF NOT EXISTS trip_sync_draft_rows (tripId TEXT NOT NULL, " +
                    "section TEXT NOT NULL, rowUid TEXT NOT NULL, cells TEXT NOT NULL, PRIMARY KEY(tripId,section,rowUid), " +
                    "FOREIGN KEY(tripId) REFERENCES trip_sync_journal(tripId) ON UPDATE NO ACTION ON DELETE CASCADE)")
            }
        }
        internal val MIGRATION_3_4=object:Migration(3,4){
            override fun migrate(db:SupportSQLiteDatabase){
                db.execSQL("ALTER TABLE trip_sync_journal ADD COLUMN priorCanonicalKey TEXT")
                db.execSQL("ALTER TABLE trip_sync_journal ADD COLUMN canonicalLocalPayloadHash TEXT")
                db.execSQL("CREATE TABLE IF NOT EXISTS trip_sync_canonical (tripId TEXT NOT NULL PRIMARY KEY, " +
                    "selectedFileId TEXT NOT NULL, format TEXT NOT NULL, selectionNonce TEXT NOT NULL, " +
                    "sourceReviewKey TEXT NOT NULL, localCommitKey TEXT NOT NULL, sourceRevision INTEGER NOT NULL, " +
                    "committedRevision INTEGER NOT NULL, anchorHash TEXT NOT NULL, payloadHash TEXT NOT NULL, " +
                    "projectionHash TEXT NOT NULL, metadataFingerprint TEXT NOT NULL, remoteVersion TEXT NOT NULL, needsRemoteWrite INTEGER NOT NULL, " +
                    "state TEXT NOT NULL, FOREIGN KEY(tripId) REFERENCES trips(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE TABLE IF NOT EXISTS trip_sync_canonical_rows (tripId TEXT NOT NULL, " +
                    "section TEXT NOT NULL, rowUid TEXT NOT NULL, cells TEXT NOT NULL, projection TEXT NOT NULL, legacyAnchorHash TEXT, PRIMARY KEY(tripId,section,rowUid), " +
                    "FOREIGN KEY(tripId) REFERENCES trip_sync_canonical(tripId) ON UPDATE NO ACTION ON DELETE CASCADE)")
            }
        }
        internal val MIGRATION_4_5=object:Migration(4,5){
            override fun migrate(db:SupportSQLiteDatabase){
                db.execSQL("CREATE TABLE IF NOT EXISTS trip_calendar_event_journal (tripId TEXT NOT NULL, " +
                    "accountKey TEXT NOT NULL, calendarId TEXT NOT NULL, remoteId TEXT NOT NULL, eventUid TEXT NOT NULL, " +
                    "receiptCells TEXT, remoteEtag TEXT, pendingKey TEXT, PRIMARY KEY(tripId,accountKey,calendarId,remoteId), " +
                    "FOREIGN KEY(tripId) REFERENCES trips(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE TABLE IF NOT EXISTS trip_calendar_retired_scope (digest TEXT NOT NULL PRIMARY KEY)")
            }
        }
        internal val MIGRATION_5_6=object:Migration(5,6){
            override fun migrate(db:SupportSQLiteDatabase){
                db.execSQL("CREATE TABLE IF NOT EXISTS trip_calendar_inbound_checkpoint (tripId TEXT NOT NULL, " +
                    "accountKey TEXT NOT NULL, calendarId TEXT NOT NULL, cursor TEXT NOT NULL, generation INTEGER NOT NULL, receiptKey TEXT NOT NULL, " +
                    "stagedNotices TEXT, stagedAtLocalKey TEXT, PRIMARY KEY(tripId,accountKey,calendarId), " +
                    "FOREIGN KEY(tripId) REFERENCES trips(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
            }
        }
        internal val MIGRATION_6_7=object:Migration(6,7){
            override fun migrate(db:SupportSQLiteDatabase){
                db.execSQL("ALTER TABLE trip_calendar_event_journal ADD COLUMN pendingPlanIntent TEXT DEFAULT NULL")
            }
        }
        internal val MIGRATION_7_8=object:Migration(7,8){
            override fun migrate(db:SupportSQLiteDatabase){
                db.execSQL("ALTER TABLE trip_calendar_event_journal ADD COLUMN sourceMode TEXT DEFAULT NULL")
                db.execSQL("CREATE TABLE IF NOT EXISTS trip_calendar_native_origin (tripId TEXT NOT NULL, eventUid TEXT NOT NULL, generation TEXT NOT NULL, PRIMARY KEY(tripId,eventUid), FOREIGN KEY(tripId,eventUid) REFERENCES events(tripId,id) ON UPDATE NO ACTION ON DELETE CASCADE)")
            }
        }
        internal val MIGRATION_8_9=object:Migration(8,9){
            override fun migrate(db:SupportSQLiteDatabase){
                // No existing trip receives implicit foreground consent or an origin.
                db.execSQL("CREATE TABLE IF NOT EXISTS trip_google_foreground_origin (tripId TEXT NOT NULL PRIMARY KEY, generation TEXT NOT NULL, FOREIGN KEY(tripId) REFERENCES trips(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
            }
        }
        internal val MIGRATION_9_10=object:Migration(9,10){
            override fun migrate(db:SupportSQLiteDatabase){
                // Solely local lifetime identity. Existing trip rows, revision, Google origins,
                // permissions and every canonical/event/stay payload remain unchanged.
                db.execSQL("CREATE TABLE IF NOT EXISTS trip_local_incarnation (generation INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, tripId TEXT NOT NULL, FOREIGN KEY(tripId) REFERENCES trips(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_trip_local_incarnation_tripId ON trip_local_incarnation(tripId)")
                db.execSQL("INSERT INTO trip_local_incarnation(tripId) SELECT id FROM trips ORDER BY id")
                db.query("SELECT COUNT(*) FROM trips LEFT JOIN trip_local_incarnation ON trips.id=trip_local_incarnation.tripId WHERE trip_local_incarnation.generation IS NULL OR trip_local_incarnation.generation<=0").use{cursor->
                    check(cursor.moveToFirst()&&cursor.getLong(0)==0L)
                }
            }
        }
        internal val MIGRATION_10_11=object:Migration(10,11){
            override fun migrate(db:SupportSQLiteDatabase){
                db.execSQL("CREATE TABLE IF NOT EXISTS trip_checklist_operation (tripId TEXT NOT NULL, revision INTEGER NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(tripId,revision), FOREIGN KEY(tripId) REFERENCES trips(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
            }
        }
        internal val MIGRATION_11_12=object:Migration(11,12){
            override fun migrate(db:SupportSQLiteDatabase){
                db.execSQL("CREATE TABLE IF NOT EXISTS trip_workbook_rebase_receipt (generation INTEGER NOT NULL, sourceRevision INTEGER NOT NULL, tripId TEXT NOT NULL, canonicalBefore TEXT NOT NULL, journalBefore TEXT NOT NULL, priorVersion TEXT NOT NULL, freshVersion TEXT NOT NULL, approvalKey TEXT NOT NULL, priorCanonicalKey TEXT NOT NULL, oldHistoryDigest TEXT NOT NULL, incomingPayloadHash TEXT NOT NULL, mergedPayloadHash TEXT NOT NULL, archivedRows INTEGER NOT NULL, PRIMARY KEY(generation,sourceRevision), FOREIGN KEY(generation) REFERENCES trip_local_incarnation(generation) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE TABLE IF NOT EXISTS trip_workbook_rebase_archive (generation INTEGER NOT NULL, sourceRevision INTEGER NOT NULL, kind TEXT NOT NULL, ordinal INTEGER NOT NULL, section TEXT, rowUid TEXT, operationRevision INTEGER, cells TEXT NOT NULL, projection TEXT, legacyAnchorHash TEXT, PRIMARY KEY(generation,sourceRevision,kind,ordinal), FOREIGN KEY(generation,sourceRevision) REFERENCES trip_workbook_rebase_receipt(generation,sourceRevision) ON UPDATE NO ACTION ON DELETE CASCADE)")
            }
        }
        @Volatile private var instance:TravelDatabase?=null
        fun get(context:Context):TravelDatabase=instance?:synchronized(this){
            instance?:Room.databaseBuilder(context.applicationContext,TravelDatabase::class.java,"vuelty.db")
                .addMigrations(MIGRATION_1_2,MIGRATION_2_3,MIGRATION_3_4,MIGRATION_4_5,MIGRATION_5_6,MIGRATION_6_7,MIGRATION_7_8,MIGRATION_8_9,MIGRATION_9_10,MIGRATION_10_11,MIGRATION_11_12).build().also{instance=it}
        }
    }
}

/** Blocking DAO methods; callers must execute these on Dispatchers.IO. */
class TripRepository internal constructor(
    private val dao: TravelDao,
    private val ticketStores: TripTicketStores? = null,
): CalendarWorkspaceRepository {
    constructor(context: Context): this(TravelDatabase.get(context).travelDao(), TripTicketStores(context.noBackupFilesDir))
    internal fun storedTripsWithoutCleanup() = dao.trips().map { it.model() }
    fun trips() = storedTripsWithoutCleanup().also { trips ->
        runCatching { ticketStores?.removeOrphans(trips.map { it.id }) }
    }
    fun calendar(id:String)=dao.readCalendar(id)
    // Source-only sync draft API. Does not project into calendar rows or perform transport.
    internal fun prepareNewTripImport(binding: TripSyncIntegration.Binding,remote: TripSyncIntegration.Remote) =
        dao.previewNewTripImport(binding,remote)

    internal fun commitReviewedNewTripImport(binding: TripSyncIntegration.Binding,remote: TripSyncIntegration.Remote,
        approvedKey: String): TripSyncCanonicalResult = dao.commitNewTripImport(binding,remote,approvedKey)

    internal fun prepareLinkedTripRefresh(binding:TripSyncIntegration.Binding,priorVersion:String,
        remote:TripSyncIntegration.Remote)=dao.previewLinkedTripRefresh(binding,priorVersion,remote)

    internal fun commitReviewedLinkedTripRefresh(binding:TripSyncIntegration.Binding,priorVersion:String,
        remote:TripSyncIntegration.Remote,approvedKey:String)=dao.commitLinkedTripRefresh(binding,priorVersion,remote,approvedKey)

    internal fun syncAnchor(tripId: String): TripSyncAnchor? = dao.readSyncAnchor(tripId)
    internal fun prepareNativeLodgingImport(tripId:String,source:TripNativeLodgingTransfer.Source,
        book:TripSyncIntegration.Workbook)=dao.reviewNativeLodgingImport(tripId,source,book)
    internal fun prepareNativeLodgingExport(tripId:String,source:TripNativeLodgingTransfer.Source,
        book:TripSyncIntegration.Workbook)=dao.reviewNativeLodgingExport(tripId,source,book)
    internal fun commitReviewedNativeLodgingImport(tripId:String,source:TripNativeLodgingTransfer.Source,
        book:TripSyncIntegration.Workbook,approvalKey:String)=dao.commitNativeLodgingImport(tripId,source,book,approvalKey)

    internal fun checklistState(tripId:String,binding:GoogleTripReadContract.Binding?)=dao.readChecklistState(tripId,binding)
    internal fun commitChecklist(tripId:String,binding:GoogleTripReadContract.Binding?,
        reviewed:TripChecklistCausalOverlay.Review.Ready,active:()->Boolean)=dao.commitChecklistOperation(tripId,binding,reviewed,active)

    internal fun mixedWorkbookState(tripId:String,binding:GoogleTripReadContract.Binding?)=dao.readMixedWorkbookState(tripId,binding)
    internal fun commitMixedWorkbook(tripId:String,binding:GoogleTripReadContract.Binding?,
        reviewed:TripWorkbookCausalReplay.Review.Ready,active:()->Boolean)=dao.commitMixedWorkbookOperation(tripId,binding,reviewed,active)

    internal fun syncDraft(tripId: String): TripSyncDraftRead = dao.readSyncDraft(tripId)
    internal fun canonicalSync(tripId: String): TripSyncCanonicalRead = dao.readCanonicalSync(tripId)
    internal fun freshWorkbookSnapshot(tripId:String,binding:GoogleTripReadContract.Binding?=null):TripFreshWorkbookSnapshot? =
        dao.readFreshWorkbookSnapshot(tripId,binding)
    internal fun prepareCanonicalSync(tripId: String): TripSyncCanonicalReview = dao.reviewCanonicalSync(tripId)
    internal fun commitReviewedCanonicalSync(tripId: String,approvedKey: String): TripSyncCanonicalResult =
        dao.commitCanonicalSync(tripId,approvedKey)

    internal fun canonicalContinuation(tripId: String): TripSyncCanonicalContext? = dao.canonicalContinuation(tripId)

    private fun draftReviewWithContinuation(anchor: TripSyncAnchor,binding: TripSyncIntegration.Binding,
        base: TripSyncIntegration.Base,local: TripSyncIntegration.Local,remote: TripSyncIntegration.Remote): TripSyncDraftReview? {
        val prior=dao.syncCanonicalState(anchor.trip.id)
        if(prior==null)return TripSyncPersistence.review(anchor,binding,base,local,remote)
        val context=dao.canonicalContinuation(anchor.trip.id) ?: return null
        if(binding.selectedFileId!=prior.selectedFileId||binding.format.name!=prior.format||
            binding.selectionNonce!=prior.selectionNonce)return null
        fun hash(book: TripSyncIntegration.Workbook)=TripSyncPersistence.payloadHash(TripSyncPersistence.encode(book))
        if(runCatching { hash(base.workbook)==hash(context.base)&&hash(local.workbook)==context.localPayloadHash }
            .getOrDefault(false).not())return null
        return TripSyncPersistence.review(anchor,binding,base,local,remote,context.priorKey,context.localPayloadHash)
    }

    internal fun prepareSyncDraftReview(anchor: TripSyncAnchor, binding: TripSyncIntegration.Binding,
        base: TripSyncIntegration.Base, local: TripSyncIntegration.Local,
        remote: TripSyncIntegration.Remote): TripSyncDraftReview? {
        if(dao.readSyncAnchor(anchor.trip.id)!=anchor ||
            dao.syncFileAlreadyBoundElsewhere(binding.selectedFileId,anchor.trip.id)) return null
        return draftReviewWithContinuation(anchor,binding,base,local,remote)
    }

    internal fun stageReviewedSyncDraft(anchor: TripSyncAnchor, binding: TripSyncIntegration.Binding,
        base: TripSyncIntegration.Base, local: TripSyncIntegration.Local,
        remote: TripSyncIntegration.Remote, approvedReviewKey: String): TripSyncDraftResult {
        if(anchor.trip.revision!=local.tripRevision || anchor.trip.id!=binding.tripUid) return TripSyncDraftResult.STALE
        // Recompute the anchored key including exact prior base and canonical local projection.
        // DAO rechecks the current anchor and prior context within its own CAS transaction.
        val reviewed=draftReviewWithContinuation(anchor,binding,base,local,remote) ?: return TripSyncDraftResult.INVALID
        if(reviewed.approvalKey!=approvedReviewKey) return TripSyncDraftResult.INVALID
        return dao.stageSyncDraft(anchor,reviewed)
    }

    // Null means the event itself does not exist, distinct from a legacy event without timing.
    internal fun tripBackup(id: String): TripBackupV1? {
        val snapshot = dao.readIcsExportRows(id) ?: return null
        // The V1 backup still cannot reconstruct explicit overnight markers.
        if (snapshot.hasOvernightMarkers) return null
        val trip = snapshot.trip.model()
        val zones = snapshot.zones
        return TripBackupV1(trip.title, trip.destinations, trip.start, trip.end, snapshot.events.mapIndexed { index, row ->
            val event = row.model()
            BackupEventV1(index, event.title, event.date, event.start, event.end, event.category,
                resolveIcsExportTiming(event, row.decodedTiming(), zones[event.date]))
        })
    }

    internal fun restoreTripBackup(backup: TripBackupV1): Trip {
        TripBackupCodec.validate(backup)
        val trip = Trip(title = backup.title, destinations = backup.destinations, start = backup.start, end = backup.end)
        check(validateTrip(trip) == null)
        val rows = backup.events.map { plan ->
            val localEnd = plan.end?.takeIf { plan.timing != null || it > plan.start }
            Event(title = plan.title, date = plan.date, start = plan.start, end = localEnd, category = plan.category)
                .row(trip.id)
                .copy(travelTiming = plan.timing?.let(TravelIntervalStorage::encode))
        }
        dao.create(trip.row(), rows, emptyList())
        return trip
    }

    internal fun overnightReview(tripId: String, event: Event, revision: Long): PlannedOvernightReview? =
        dao.readOvernightReview(tripId, event, revision)

    internal fun overnightTimingDraft(tripId: String, event: Event, revision: Long,
        prior: PlannedOvernightReview, input: OvernightTimingFields): PlannedOvernightTimingDraft? =
        dao.readOvernightTimingDraft(tripId, event, revision, prior, input)

    // Not called by UI yet: CalendarStore snapshots cannot own the marker inverse.
    internal fun commitOvernightTiming(change: OvernightTimingChange): Boolean =
        dao.applyOvernightTimingChange(change)

    internal fun applyOvernightTiming(store: CalendarStore, change: OvernightTimingChange): CalendarResult =
        store.applyOvernight(change.trip.revision, change.before.row.model(), change.after.row.model()) { revision, reverse ->
            val expected = change.trip.copy(revision = revision)
            val before = if (reverse) change.after else change.before
            val after = if (reverse) change.before else change.after
            commitOvernightTiming(OvernightTimingChange(expected, before, after))
        }

    internal fun originalLocalSchedule(tripId: String, eventId: String, revision: Long): EventCompletion? =
        dao.readOriginalLocalSchedule(tripId, eventId, revision)
            ?.let(EventCompletion::decode)?.takeIf { it.actualStart == null && it.actualEnd == null }

    internal fun persistManualNativePlanCreation(tripId:String,created:Event,revision:Long,
        next:CalendarSnapshot,authorizedProtectedIds:Set<String>):Boolean =
        dao.writeManualNativePlanCreation(tripId,created,revision,next,authorizedProtectedIds)
    internal fun nativePlanTimingReview(tripId:String,event:Event,revision:Long):NativePlanTimingReview =
        dao.nativePlanTimingReview(tripId,event,revision)
    internal fun saveNativePlanTiming(review:NativePlanTimingReview.Ready,start:ZoneOffset,end:ZoneOffset):Boolean =
        dao.saveNativePlanTiming(review,start,end)

    internal fun persistManualClockEdit(
        tripId: String, eventId: String, snapshot: CalendarSnapshot, authorizedProtectedIds: Set<String>,
    ): Boolean = dao.writeManualClockEdit(tripId, eventId, snapshot, authorizedProtectedIds)

    internal fun eventCompletion(tripId: String, eventId: String, revision: Long): EventCompletion? =
        dao.readEventCompletion(tripId, eventId, revision)?.let(EventCompletion::decode)

    internal fun saveEventCompletion(
        tripId: String, event: Event, revision: Long, previous: EventCompletion?, next: EventCompletion?,
    ): Boolean = dao.writeEventCompletion(tripId, event.id, revision, previous?.encode(), next?.encode())

    internal fun tripIcsExport(id: String, now: java.time.Instant): TripIcsDraft? {
        val (rows, zones, overnight) = dao.readIcsExportRows(id) ?: return null
        return TripIcsExport.render(id, rows.map { row ->
            val event = row.model()
            val interval = when (val marker = overnight[row.id]) {
                null -> resolveIcsExportTiming(event, row.decodedTiming(), zones[event.date])
                is PlannedOvernightRead.Explicit -> resolveOvernightIcsExportTiming(marker, zones)
                else -> null
            }
            IcsExportEvent(event.id, event.title, interval)
        }, now)
    }

    internal fun appendImportedBooking(approval: ApprovedBookingImport): ReviewedVisitWrite {
        val draft = approval.draft
        val record = Event(
            id = approval.eventId, title = draft.title, date = draft.date,
            start = draft.timing.start.localTime.toLocalTime(), end = draft.timing.end.localTime.toLocalTime(),
            category = Category.OTHER, notes = approval.source.notes,
        ).row(approval.trip.id).copy(travelTiming = TravelIntervalStorage.encode(draft.timing))
        return dao.appendImportedBooking(approval.trip, approval.revision, record, approval.source)
    }

    internal fun appendReviewedGardenVisit(approval: ReviewedGardenVisit, now: Instant): ReviewedVisitWrite =
        dao.appendReviewedGardenVisit(
            approval.event.row(approval.day.tripId).copy(travelTiming = TravelIntervalStorage.encode(approval.timing)),
            approval.day.revision, approval.checkedAt, now, approval.confirmedGap?.start, approval.confirmedGap?.endExclusive,
        )

    internal fun appendReviewedNantesGardenSlot(
        approval: ReviewedNantesGardenSlot, expectedTrip: Trip, now: Instant,
    ): ReviewedVisitWrite = dao.appendReviewedNantesGardenSlot(approval, expectedTrip, now)

    internal fun appendReviewedParisWalkPair(approval: ReviewedParisWalkPair, now: Instant): ReviewedVisitWrite =
        dao.appendReviewedParisWalkPair(approval, now)

    internal fun removeReviewedParisWalkPair(tripId: String, date: LocalDate, revision: Long): ReviewedVisitWrite =
        dao.removeReviewedParisWalkPair(tripId, date, revision)

    internal fun editReviewedGardenVisit(
        tripId: String, eventId: String, expectedRevision: Long, day: LocalDate,
        start: LocalTime, end: LocalTime,
    ): ReviewedVisitWrite = dao.editReviewedGardenVisit(tripId, eventId, expectedRevision, day, start, end)

    internal fun timing(tripId:String,eventId:String):TravelIntervalStorage.Read? =
        dao.event(tripId,eventId)?.decodedTiming()
    internal fun timeline(tripId: String): TripTimelineSnapshot? = dao.readTimelineRows(tripId)?.snapshot()

    private fun TripTimelineRows.snapshot() = TripTimelineSnapshot(
        trip.model(), trip.revision, events.map { TripTimelineEntry(it.model(), it.decodedTiming()) },
    )
    internal fun saveTiming(tripId:String,eventId:String,expectedRevision:Long,interval:TravelInterval):Boolean =
        dao.writeTiming(tripId,eventId,expectedRevision,TravelIntervalStorage.encode(interval))
    internal fun confirmedDayZone(tripId: String, date: LocalDate, expectedRevision: Long): ZoneId? =
        dao.readConfirmedDayZone(tripId, date, expectedRevision)
    internal fun selectedDayReviewData(
        tripId: String, date: LocalDate, revision: Long, sessionZone: ZoneId? = null,
    ): SelectedDayReviewData {
        val (rows, storedZone) = dao.readSelectedDayRows(tripId, date, revision)
            ?: return SelectedDayReviewData.Stale
        val zone = storedZone ?: sessionZone ?: return SelectedDayReviewData.ZoneMissing
        return SelectedDayReviewData.Current(rows.snapshot(), zone)
    }
    /** Includes saved civil clocks even when the selected day has no confirmed time zone. */
    internal fun savedTransitArrivals(tripId: String, date: LocalDate, revision: Long): List<Pair<Event, TravelEndpoint>> =
        savedTransitArrivalsByDay(tripId, setOf(date), revision)[date].orEmpty()

    internal fun savedTransitArrivalsByDay(
        tripId: String, dates: Set<LocalDate>, revision: Long,
    ): Map<LocalDate, List<Pair<Event, TravelEndpoint>>> {
        val first = dates.minOrNull() ?: return emptyMap()
        val (timeline, _) = dao.readSelectedDayRows(tripId, first, revision) ?: return emptyMap()
        val tripDates = LocalDate.parse(timeline.trip.start)..LocalDate.parse(timeline.trip.end)
        val last = dates.maxOrNull().toString()
        return timeline.events.mapNotNull { row ->
            if (row.category != Category.TRANSIT.name || row.date >= last) return@mapNotNull null
            val interval = (row.decodedTiming() as? TravelIntervalStorage.Read.Resolved)?.interval
                ?: return@mapNotNull null
            val date = interval.end.localTime.toLocalDate()
            if (date !in dates || date !in tripDates || row.date >= date.toString()) return@mapNotNull null
            row.model() to interval.end
        }.groupBy { it.second.localTime.toLocalDate() }
            .mapValues { (_, arrivals) -> arrivals.sortedWith(compareBy({ it.second.localTime }, { it.first.id })) }
    }

    internal fun savedTravelTiming(tripId: String, event: Event, revision: Long): TravelInterval? {
        val (timeline, _) = dao.readSelectedDayRows(tripId, event.date, revision) ?: return null
        val row = timeline.events.singleOrNull { it.id == event.id && it.model() == event } ?: return null
        return (row.decodedTiming() as? TravelIntervalStorage.Read.Resolved)?.interval
    }

    internal fun savedDayQuestionSnapshot(tripId: String, date: LocalDate, revision: Long): SavedDayQuestionSnapshot? {
        val (rows, storedZone) = dao.readSelectedDayRows(tripId, date, revision) ?: return null
        return SavedDayQuestionSnapshot(rows.snapshot(), storedZone)
    }

    /** Call only in response to explicit confirmation (or explicit clearing) of this day. */
    internal fun setConfirmedDayZone(tripId: String, date: LocalDate, expectedRevision: Long, zoneId: String?): Boolean =
        dao.writeConfirmedDayZone(tripId, date, expectedRevision, zoneId)
    override fun workspace(id:String)=dao.readWorkspace(id)
    override fun stays(id:String)=dao.stays(id).map{it.model()}
    internal fun readGoogleCalendarOutbound(review: GoogleCalendarOutboundReview): GoogleCalendarVisit? =
        dao.readGoogleCalendarOutbound(review)?.let { GoogleCalendarVisit.approved(it, review.revision, review.zone, true) }

    internal fun persistGoogleCalendarInbound(approval: GoogleCalendarInboundApproval, snapshot: CalendarSnapshot) =
        dao.writeGoogleCalendarInbound(approval, snapshot)
    internal fun persistLocalResize(id: String, eventId: String, snapshot: CalendarSnapshot): Boolean =
        dao.writeLocalCalendarResize(id, eventId, snapshot)
    override fun persist(id:String,snapshot:CalendarSnapshot,authorizedProtectedIds:Set<String>)=
        dao.writeCalendar(id,snapshot,authorizedProtectedIds)
    fun create(trip:Trip):Boolean{
        if(validateTrip(trip)!=null)return false
        dao.create(trip.row(),emptyList(),emptyList());return true
    }
    fun edit(trip:Trip)=dao.changeTrip(trip)
    fun delete(id: String): Boolean {
        val deleted = dao.deleteTrip(id) == 1
        if (deleted) runCatching { ticketStores?.removeTrip(id) }
        return deleted
    }
    override fun saveStay(id:String,stay:Stay)=dao.saveStay(id,stay)
    override fun deleteStay(id:String,stayId:String)=dao.removeStay(id,stayId)
    fun migrateLegacyIfNeeded(read:()->List<Event>?){
        if(dao.meta("legacy-import")==null)migrateLegacy(read())
    }
    fun migrateLegacy(events:List<Event>?){
        val trip=events?.let{
            Trip(id="legacy-preview",title="Recovered preview trip",destinations="Prague / Berlin (preview)",start=it.minOfOrNull{e->e.date}?:referenceDate,end=it.maxOfOrNull{e->e.date}?:referenceDate.plusDays(3),demo=true)
        }
        dao.migrateLegacy(trip?.row(),events?.map{it.row("legacy-preview")}.orEmpty())
    }
    fun demo():Trip{
        val trip=Trip(title="Prague → Berlin",destinations="Prague, Berlin",start=referenceDate,end=referenceDate.plusDays(if (DemoSeed.longTrip) 11 else 3),demo=true)
        dao.create(trip.row(),demoEvents().map{it.row(trip.id)},listOf(
            Stay(name="Onefam Prague",checkIn=referenceDate,checkOut=referenceDate.plusDays(3)),
            Stay(name="Berlin Hostel",checkIn=referenceDate.plusDays(3),checkOut=referenceDate.plusDays(4))
        ).map{it.row(trip.id)})
        return trip
    }
}

private fun List<EventRow>.bookingScheduleRead() = BookingScheduleRead(map { row ->
    LocalDate.parse(row.date) to (row.decodedTiming() as? TravelIntervalStorage.Read.Resolved)?.interval
})
