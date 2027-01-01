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
    val payloadHash: String, val projectionHash: String, val metadataFingerprint: String, val remoteVersion: String,
    val needsRemoteWrite: Boolean, val state: String
)

@Entity(tableName="trip_sync_canonical_rows",primaryKeys=["tripId","section","rowUid"],
    foreignKeys=[ForeignKey(entity=TripSyncCanonicalState::class,parentColumns=["tripId"],
        childColumns=["tripId"],onDelete=ForeignKey.CASCADE)])
internal data class TripSyncCanonicalRow(val tripId: String,val section: String,val rowUid: String,
    val cells: String,val projection: String,val legacyAnchorHash: String? = null)

internal enum class TripSyncProjection {
    CANONICAL, PROJECTED_EVENT, PENDING_TRIP_DETAILS, PENDING_LEGACY_TIMING,
    PENDING_EVENT_DETAILS, PENDING_SCENARIO, PENDING_CANDIDATE, PENDING_PROTECTION, PENDING_OVERLAP,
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
internal data class TripSyncCanonicalContext(val priorKey: String,val base: TripSyncIntegration.Workbook,
    val local: TripSyncIntegration.Workbook,val localPayloadHash: String)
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
        !deleted && includeDefault && (scenario=="ALL"||scenario==trip.selectedScenario)
    private fun DriveSyncEvent.visible(): Event? {
        val time=start.time ?: return null
        val finish=end?.time
        if(end!=null && (end.date!=start.date || finish==null || finish<=time))return null
        return Event(eventUid,title,start.date,time,finish,category,location,notes,locked)
    }
    private fun projectionHash(rows: List<TripSyncCanonicalRow>)=TripSyncPersistence.digest(
        rows.sortedWith(compareBy(TripSyncCanonicalRow::section,TripSyncCanonicalRow::rowUid))
            .flatMap { listOf(it.tripId,it.section,it.rowUid,it.projection,it.legacyAnchorHash) })
    private fun tripHash(t: TripRow)=TripSyncPersistence.digest(listOf(t.id,t.title,t.destinations,t.start,t.end,
        t.travelers.toString(),t.budget,t.currency,t.interests,t.pace,t.demo.toString()))
    private fun eventHash(e: EventRow)=TripSyncPersistence.digest(listOf(e.tripId,e.id,e.title,e.date,e.start,e.end,
        e.category,e.location,e.notes,e.locked.toString(),e.travelTiming))
    private fun stayHash(s: StayRow)=TripSyncPersistence.digest(listOf(s.tripId,s.id,s.name,s.checkIn,s.checkOut,s.address,s.reference))

    fun attachLegacy(anchor: TripSyncAnchor,rows: List<TripSyncCanonicalRow>): List<TripSyncCanonicalRow> {
        val events=anchor.events.associateBy(EventRow::id);val stays=anchor.stays.associateBy(StayRow::id)
        return rows.map { row -> row.copy(legacyAnchorHash=when(row.section){
            "TRIP" -> tripHash(anchor.trip)
            "EVENT" -> events[row.rowUid]?.let(::eventHash)
            "STAY" -> stays[row.rowUid]?.let(::stayHash)
            else -> null
        }) }
    }

    fun priorKey(state: TripSyncCanonicalState): String=TripSyncPersistence.digest(listOf("canonical-prior/1",
        state.tripId,state.selectedFileId,state.format,state.selectionNonce,state.sourceReviewKey,state.localCommitKey,
        state.committedRevision.toString(),state.anchorHash,state.payloadHash,state.projectionHash,
        state.metadataFingerprint,state.remoteVersion,state.state))

    private fun storedWorkbook(state: TripSyncCanonicalState,rows: List<TripSyncCanonicalRow>): TripSyncIntegration.Workbook {
        require(rows.all { it.tripId==state.tripId })
        val cells=rows.map { TripSyncDraftRow(it.tripId,it.section,it.rowUid,it.cells) }
        require(TripSyncPersistence.payloadHash(cells)==state.payloadHash&&projectionHash(rows)==state.projectionHash)
        require(rows.all { it.projection in TripSyncProjection.entries.map { value -> value.name } })
        return TripSyncPersistence.decode(state.tripId,cells)
    }

    /** Re-read actual projected ordinary PLAN edits only for existing draft/approval callers. */
    fun continuation(anchor: TripSyncAnchor,state: TripSyncCanonicalState,rows: List<TripSyncCanonicalRow>): TripSyncCanonicalContext? =
        continuation(anchor,state,rows,allowLocalBudgetObservation=false)

    /** Local-only pending observation, not a new valid draft or a write authority. */
    fun workbookOutboxContinuation(anchor: TripSyncAnchor,state: TripSyncCanonicalState,
        rows: List<TripSyncCanonicalRow>): TripSyncCanonicalContext? =
        continuation(anchor,state,rows,allowLocalBudgetObservation=true)

    // Only exact existing ordinary PLAN fields and, for the local-only observer, one
    // previously projected trip amount. Missing/new legacy IDs and other mutations hold.
    private fun continuation(anchor: TripSyncAnchor,state: TripSyncCanonicalState,rows: List<TripSyncCanonicalRow>,
        allowLocalBudgetObservation:Boolean): TripSyncCanonicalContext? {
        if(state.state!=LOCAL_ONLY||state.needsRemoteWrite||anchor.trip.demo||anchor.trip.id!=state.tripId||
            anchor.trip.revision<state.committedRevision||anchor.metadataFingerprint!=state.metadataFingerprint)return null
        return try {
            val base=storedWorkbook(state,rows)
            val map=rows.associateBy { it.section to it.rowUid }
            val baselineTrip=map.getValue("TRIP" to anchor.trip.id)
            val originalTrip=base.core.trip
            val projectedTrip=if(baselineTrip.legacyAnchorHash==tripHash(anchor.trip))originalTrip else {
                require(allowLocalBudgetObservation && baselineTrip.projection==TripSyncProjection.CANONICAL.name)
                // Reconstruct only the previous amount. The whole-row hash proves every other
                // field (including currency, dates and local-only preferences) is unchanged.
                val previousAmount=originalTrip.budgetAmount?.toPlainString().orEmpty()
                require(baselineTrip.legacyAnchorHash==tripHash(anchor.trip.copy(budget=previousAmount)))
                val currentAmount=anchor.trip.budget.takeIf(String::isNotEmpty)?.let { value ->
                    require(Regex("[0-9]{1,12}(\\.[0-9]{1,6})?").matches(value))
                    value.toBigDecimal().stripTrailingZeros()
                }
                val changed=originalTrip.copy(budgetAmount=currentAmount)
                DriveTripSyncSchema.validateTrip(changed)
                // A representation-only edit is not a semantic workbook change, and the
                // exact legacy anchor is nevertheless stale. Keep it held, not synchronized.
                require(!changed.sameContent(originalTrip))
                changed
            }
            val events=anchor.events.associateBy(EventRow::id);val stays=anchor.stays.associateBy(StayRow::id)
            require(events.keys==rows.filter { it.section=="EVENT"&&it.legacyAnchorHash!=null }.map { it.rowUid }.toSet())
            require(stays.keys==rows.filter { it.section=="STAY"&&it.legacyAnchorHash!=null }.map { it.rowUid }.toSet())
            require(stays.all { (id,row) -> map.getValue("STAY" to id).legacyAnchorHash==stayHash(row) })
            val projected=base.core.events.map { original ->
                val actual=events[original.eventUid] ?: return@map original
                val baseline=map.getValue("EVENT" to original.eventUid)
                if(baseline.legacyAnchorHash==eventHash(actual))return@map original
                require(baseline.projection==TripSyncProjection.PROJECTED_EVENT.name && !actual.locked && !original.locked &&
                    original.status==DriveSyncStatus.PLAN&&original.timePrecision!=DriveSyncPrecision.CANDIDATE)
                val previous=checkNotNull(original.visible())
                val now=actual.asEvent()
                require(previous.date==now.date&&previous.start==now.start&&previous.end==now.end&&
                    original.interval()!=null&&original.interval()==actual.resolved())
                val changed=original.copy(title=now.title,category=now.category,
                    colorHex=if(now.category==original.category)original.colorHex else DriveTripSyncSchema.lightColor(now.category),
                    location=now.location,notes=now.notes)
                if(changed.sameContent(original))original else {
                    require(original.revision<Long.MAX_VALUE);changed.copy(revision=original.revision+1)
                }
            }
            val local=base.copy(core=base.core.copy(trip=projectedTrip,events=projected))
            val digest=TripSyncPersistence.payloadHash(TripSyncPersistence.encode(local))
            TripSyncCanonicalContext(priorKey(state),base,local,digest)
        } catch (_:Exception) { null }
    }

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
            val event=row.visible()
            val timing=row.interval()
            if(row.status==DriveSyncStatus.CONFIRMED){
                // Mark an already visible confirmed row only when this is an exact no-op.
                // Existing locked rows retain their protection; unlocked rows require confirmed timing and active scenario.
                val selectedConfirmed=row.timePrecision==DriveSyncPrecision.CONFIRMED&&
                    (row.scenario=="ALL"||row.scenario==t.selectedScenario)
                if(old!=null&&old.locked==row.locked&&old.asEvent()==event&&timing!=null&&old.resolved()==timing&&
                    (row.locked||selectedConfirmed))pending(TripSyncProjection.PROJECTED_EVENT)
                else pending(TripSyncProjection.PENDING_PROTECTION)
                continue
            }
            if(!row.active(t)){pending(TripSyncProjection.PENDING_SCENARIO);continue}
            if(row.status!=DriveSyncStatus.PLAN||row.timePrecision==DriveSyncPrecision.CANDIDATE){
                pending(TripSyncProjection.PENDING_CANDIDATE);continue
            }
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

    fun state(after: TripSyncAnchor,ready: TripSyncCanonicalReview.Ready, finalRows: List<TripSyncCanonicalRow>): TripSyncCanonicalState {
        require(after.trip.id==ready.journal.tripId&&after.trip.revision==ready.expectedCommitRevision)
        val j=ready.journal
        return TripSyncCanonicalState(j.tripId,j.selectedFileId,j.format,j.selectionNonce,j.reviewKey,ready.approvalKey,
            j.sourceRevision,after.trip.revision,TripSyncPersistence.anchorHash(after),j.payloadHash,
            projectionHash(finalRows),after.metadataFingerprint,j.remoteVersion,j.needsRemoteWrite,
            if(j.needsRemoteWrite)WAITING_REMOTE else LOCAL_ONLY)
    }

    fun read(anchor: TripSyncAnchor,state: TripSyncCanonicalState,rows: List<TripSyncCanonicalRow>): TripSyncCanonicalRead {
        if(anchor.trip.id!=state.tripId||anchor.trip.revision!=state.committedRevision||
            TripSyncPersistence.anchorHash(anchor)!=state.anchorHash)return TripSyncCanonicalRead.Stale
        return try {
            require(state.state in setOf(WAITING_REMOTE,LOCAL_ONLY))
            val workbook=storedWorkbook(state,rows)
            TripSyncCanonicalRead.Current(state,workbook,rows.associate {
                (it.section to it.rowUid) to TripSyncProjection.valueOf(it.projection)
            })
        }catch(_: Exception){TripSyncCanonicalRead.Invalid}
    }
}
