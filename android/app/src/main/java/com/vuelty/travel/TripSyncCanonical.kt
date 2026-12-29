package com.vuelty.travel

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey
import java.time.LocalDate
import java.time.LocalTime

/** Committed, lossless workbook state. Legacy-calendar projection is separately explicit. */
@Entity(tableName="trip_sync_canonical", foreignKeys=[ForeignKey(entity=TripRow::class,
    parentColumns=["id"],childColumns=["tripId"],onDelete=ForeignKey.CASCADE)])
internal data class TripSyncCanonicalState(
    @PrimaryKey val tripId: String, val selectedFileId: String, val format: String,
    val selectionNonce: String, val sourceReviewKey: String, val localCommitKey: String,
    val sourceRevision: Long, val committedRevision: Long, val anchorHash: String,
    val payloadHash: String, val projectionHash: String, val remoteVersion: String,
    val needsRemoteWrite: Boolean, val state: String
)

@Entity(tableName="trip_sync_canonical_rows",primaryKeys=["tripId","section","rowUid"],
    foreignKeys=[ForeignKey(entity=TripSyncCanonicalState::class,parentColumns=["tripId"],
        childColumns=["tripId"],onDelete=ForeignKey.CASCADE)])
internal data class TripSyncCanonicalRow(val tripId: String,val section: String,val rowUid: String,
    val cells: String,val projection: String)

internal enum class TripSyncProjection {
    CANONICAL, PROJECTED_EVENT, PENDING_TRIP_DETAILS, PENDING_LEGACY_TIMING,
    PENDING_EVENT_DETAILS, PENDING_SCENARIO, PENDING_PROTECTION, PENDING_OVERLAP,
    PENDING_LODGING_DETAILS, PENDING_TOMBSTONE
}
internal sealed interface TripSyncCanonicalRead {
    data class LegacyUnresolved(val revision: Long,val eventIds: Set<String>,val stayIds: Set<String>) : TripSyncCanonicalRead
    data object Missing : TripSyncCanonicalRead
    data object Stale : TripSyncCanonicalRead
    data object Invalid : TripSyncCanonicalRead
    data class Current(val state: TripSyncCanonicalState,val workbook: TripSyncIntegration.Workbook,
        val projection: Map<Pair<String,String>,TripSyncProjection>) : TripSyncCanonicalRead
}
internal sealed interface TripSyncCanonicalReview {
    data class Blocked(val reason: String) : TripSyncCanonicalReview
    data class Ready(val approvalKey: String,val journal: TripSyncJournalRow,val rows: List<TripSyncCanonicalRow>,
        val events: List<Event>,val newTimings: Map<String,TravelInterval>,val changesCalendar: Boolean,
        val expectedCommitRevision: Long) : TripSyncCanonicalReview
}
internal enum class TripSyncCanonicalResult { COMMITTED, ALREADY_COMMITTED, STALE, INVALID, BLOCKED }

internal object TripSyncCanonical {
    const val WAITING_REMOTE = "LOCAL_COMMITTED_WAITING_REMOTE_TRANSPORT"
    const val LOCAL_ONLY = "LOCAL_COMMITTED_REMOTE_OBSERVED_MATCH"

    private fun EventRow.asEvent()=Event(id,title,LocalDate.parse(date),LocalTime.parse(start),
        end?.let(LocalTime::parse),Category.valueOf(category),location,notes,locked)
    private fun EventRow.resolved(): TravelInterval? {
        val interval=(TravelIntervalStorage.decode(travelTiming) as? TravelIntervalStorage.Read.Resolved)?.interval
            ?: return null
        return interval.takeIf {
            it.start.localTime.toLocalDate()==LocalDate.parse(date) &&
                it.start.localTime.toLocalTime()==LocalTime.parse(start) &&
                (end==null||it.end.localTime.toLocalTime()==LocalTime.parse(end))
        }
    }
    private fun DriveSyncEvent.interval(): TravelInterval? {
        val a=start.resolved() ?: return null
        val b=end?.resolved() ?: return null
        return runCatching { TravelInterval(a,b) }.getOrNull()
    }
    private fun DriveSyncEvent.active(trip: DriveSyncTrip): Boolean =
        !deleted && includeDefault && (scenario=="ALL"||scenario==trip.selectedScenario) &&
            status in setOf(DriveSyncStatus.PLAN,DriveSyncStatus.CONFIRMED)
    private fun DriveSyncEvent.visible(): Event? {
        val time=start.time ?: return null
        val finish=end?.time
        if(end!=null && (end.date!=start.date || finish==null || finish<=time))return null
        return Event(eventUid,title,start.date,time,finish,category,location,notes,locked)
    }
    private fun projectionHash(rows: List<TripSyncCanonicalRow>)=TripSyncPersistence.digest(
        rows.sortedWith(compareBy(TripSyncCanonicalRow::section,TripSyncCanonicalRow::rowUid))
            .flatMap { listOf(it.tripId,it.section,it.rowUid,it.projection) })

    /** Pure exact projection plan. No booking, deletion or protected clock change is inferred.
     * Canonical-only pending rows are committed but not misrepresented as legacy Events/Stays. */
    fun review(anchor: TripSyncAnchor, stored: TripSyncStoredDraft,
        metadataProtectedIds: Set<String>): TripSyncCanonicalReview {
        fun blocked(reason: String)=TripSyncCanonicalReview.Blocked(reason)
        val waiting=TripSyncPersistence.read(anchor,stored) as? TripSyncDraftRead.Waiting ?: return blocked("STALE_DRAFT")
        val j=waiting.journal
        val w=waiting.workbook
        val t=w.core.trip
        val live=anchor.trip
        if(live.id!=t.tripUid||live.demo||live.revision==Long.MAX_VALUE)return blocked("INVALID_TRIP")
        val oldById=anchor.events.associateBy(EventRow::id)
        val bookById=w.core.events.associateBy(DriveSyncEvent::eventUid)
        // An incomplete workbook can never silently remove or hide actual legacy records.
        if(oldById.keys.any { it !in bookById } || anchor.stays.any { stay ->
            w.extras.stays.none { it.uid==stay.id }
        })return blocked("LEGACY_ROWS_UNRESOLVED")
        if(anchor.events.any { row -> bookById.getValue(row.id).let { next ->
            row.locked && (next.deleted || !next.locked || next.visible()!=row.asEvent() ||
                (row.resolved()!=null && next.interval()!=row.resolved()))
        }})return blocked("PROTECTED_LEGACY_ROW")
        val statuses=mutableMapOf<Pair<String,String>,TripSyncProjection>()
        fun status(section: String,id: String,value: TripSyncProjection){statuses[section to id]=value}
        val legacyDatesMatch=live.start==t.startDate.toString() && live.end==t.endDate.toString()
        val tripSame=legacyDatesMatch && live.title==t.title && live.destinations==t.destination &&
            live.travelers==t.travelerCount && live.currency==t.currency &&
            live.budget==t.budgetAmount?.toPlainString().orEmpty()
        // Trip/stay schemas are not equivalent. Keep all canonical fields without fabricating a
        // hotel name/address/reference or erasing legacy fields not represented by the workbook.
        status("TRIP",t.tripUid,if(tripSame)TripSyncProjection.CANONICAL else TripSyncProjection.PENDING_TRIP_DETAILS)
        w.extras.stays.forEach { status("STAY",it.uid,
            if(it.deleted)TripSyncProjection.PENDING_TOMBSTONE else TripSyncProjection.PENDING_LODGING_DETAILS) }
        w.extras.budget.forEach { status("BUDGET",it.uid,TripSyncProjection.CANONICAL) }
        w.extras.checklist.forEach { status("CHECK",it.uid,TripSyncProjection.CANONICAL) }
        val actual=anchor.events.associate { it.id to it.asEvent() }.toMutableMap()
        val occupied=anchor.events.associate { it.id to it.resolved() }.toMutableMap()
        val newTimings=linkedMapOf<String,TravelInterval>()
        var calendarChanged=false
        for(row in w.core.events.sortedBy(DriveSyncEvent::eventUid)){
            val id=row.eventUid;val old=oldById[id]
            fun pending(reason: TripSyncProjection) { status("EVENT",id,reason) }
            if(row.deleted){ pending(TripSyncProjection.PENDING_TOMBSTONE);continue }
            if(!row.active(t)){pending(TripSyncProjection.PENDING_SCENARIO);continue}
            val event=row.visible()
            val timing=row.interval()
            if(event==null||timing==null||!legacyDatesMatch ||
                row.start.date!=row.end?.date || timing.start.zone!=timing.end.zone) {
                pending(if(old!=null)TripSyncProjection.PENDING_LEGACY_TIMING else TripSyncProjection.PENDING_EVENT_DETAILS)
                continue
            }
            if(old!=null){
                val original=old.asEvent()
                val oldTiming=old.resolved()
                if(original==event&&oldTiming==timing){pending(TripSyncProjection.PROJECTED_EVENT);continue}
                if(old.locked||row.locked||id in metadataProtectedIds){pending(TripSyncProjection.PENDING_PROTECTION);continue}
                // Only ordinary, exact-clock non-timing edits; retiming needs the existing dedicated
                // editor so original-plan metadata is never discarded.
                if(oldTiming==null||oldTiming!=timing||original.date!=event.date||original.start!=event.start||
                    original.end!=event.end){pending(TripSyncProjection.PENDING_LEGACY_TIMING);continue}
            }else if(row.locked||id in metadataProtectedIds){
                pending(TripSyncProjection.PENDING_PROTECTION);continue
            }
            // A nearby unresolved legacy interval may overlap in another zone. Do not guess a gap.
            val uncertain=anchor.events.any { previous ->
                previous.id!=id && occupied[previous.id]==null &&
                    LocalDate.parse(previous.date) in row.start.date.minusDays(1)..row.start.date.plusDays(1)
            }
            val knownOverlap=occupied.any { (other,interval) -> other!=id&&interval?.overlaps(timing)==true }
            val candidate=actual.values.filter { it.id!=id }+event
            if(uncertain||knownOverlap||validate(event,candidate)!=null){
                pending(TripSyncProjection.PENDING_OVERLAP);continue
            }
            if(old==null)newTimings[id]=timing
            actual[id]=event;occupied[id]=timing;calendarChanged=true
            pending(TripSyncProjection.PROJECTED_EVENT)
        }
        val cells=TripSyncPersistence.encode(w)
        val canonical= cells.map { cell -> TripSyncCanonicalRow(cell.tripId,cell.section,cell.rowUid,cell.cells,
            checkNotNull(statuses[cell.section to cell.rowUid]).name) }
        val increments=1L+newTimings.size
        if(live.revision>Long.MAX_VALUE-increments)return blocked("LOCAL_REVISION_EXHAUSTED")
        val next=live.revision+increments
        val ordered=actual.values.sortedBy(Event::id)
        val projectionKey=projectionHash(canonical)
        val key=TripSyncPersistence.digest(listOf("canonical-local-commit/1",j.reviewKey,j.payloadHash,
            live.revision.toString(),TripSyncPersistence.anchorHash(anchor),projectionKey,next.toString()))
        return TripSyncCanonicalReview.Ready(key,j,canonical,ordered,newTimings,calendarChanged,next)
    }

    fun state(after: TripSyncAnchor,ready: TripSyncCanonicalReview.Ready): TripSyncCanonicalState {
        require(after.trip.id==ready.journal.tripId&&after.trip.revision==ready.expectedCommitRevision)
        val j=ready.journal
        return TripSyncCanonicalState(j.tripId,j.selectedFileId,j.format,j.selectionNonce,j.reviewKey,ready.approvalKey,
            j.sourceRevision,after.trip.revision,TripSyncPersistence.anchorHash(after),j.payloadHash,
            projectionHash(ready.rows),j.remoteVersion,j.needsRemoteWrite,
            if(j.needsRemoteWrite)WAITING_REMOTE else LOCAL_ONLY)
    }

    fun read(anchor: TripSyncAnchor,state: TripSyncCanonicalState,rows: List<TripSyncCanonicalRow>): TripSyncCanonicalRead {
        if(anchor.trip.id!=state.tripId||anchor.trip.revision!=state.committedRevision||
            TripSyncPersistence.anchorHash(anchor)!=state.anchorHash)return TripSyncCanonicalRead.Stale
        return try {
            require(state.state in setOf(WAITING_REMOTE,LOCAL_ONLY))
            require(rows.all { it.tripId==state.tripId })
            val cells=rows.map { TripSyncDraftRow(it.tripId,it.section,it.rowUid,it.cells) }
            require(TripSyncPersistence.payloadHash(cells)==state.payloadHash&&projectionHash(rows)==state.projectionHash)
            val workbook=TripSyncPersistence.decode(state.tripId,cells)
            TripSyncCanonicalRead.Current(state,workbook,rows.associate {
                (it.section to it.rowUid) to TripSyncProjection.valueOf(it.projection)
            })
        }catch(_: Exception){TripSyncCanonicalRead.Invalid}
    }
}
