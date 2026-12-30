package com.vuelty.travel

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey
import org.json.JSONArray
import java.util.concurrent.Callable

/** Device-local evidence only. The canonical trip remains the sole local event source. */
@Entity(tableName="trip_calendar_event_journal", primaryKeys=["tripId","accountKey","calendarId","remoteId"],
    foreignKeys=[ForeignKey(entity=TripRow::class,parentColumns=["id"],childColumns=["tripId"],onDelete=ForeignKey.CASCADE)])
data class TripCalendarJournalRow(val tripId:String,val accountKey:String,val calendarId:String,val remoteId:String,
    val eventUid:String,val receiptCells:String?,val remoteEtag:String?,val pendingKey:String?)

/** Retains only an anti-replay scope digest after explicit local trip deletion; no event or account text. */
@Entity(tableName="trip_calendar_retired_scope")
data class TripCalendarRetiredScope(@PrimaryKey val digest:String)
internal fun retiredCalendarScope(tripId:String,accountKey:String,calendarId:String,remoteId:String)=
    TripSyncPersistence.digest(listOf("calendar-retired-scope/1",tripId,accountKey,calendarId,remoteId))

internal fun DriveSyncEvent.calendarEvent()=TripCalendarSyncEvent(tripUid,eventUid,title,
    TripCalendarSyncEndpoint(start.date,start.time,start.zone,start.offset),end?.let {
        TripCalendarSyncEndpoint(it.date,it.time,it.zone,it.offset) },category,colorHex,city,location,notes,
    status.name,timePrecision.name,scenario,includeDefault,revision,activityType,locked,deleted)

private fun TripCalendarSyncEvent.driveEvent()=DriveSyncEvent(tripUid,eventUid,
    DriveSyncEndpoint(start.date,start.time,start.zone,start.offset),end?.let {
        DriveSyncEndpoint(it.date,it.time,it.zone,it.offset) },title,category,colorHex,city,location,notes,
    DriveSyncStatus.valueOf(status),DriveSyncPrecision.valueOf(timePrecision),scenario,includeDefault,revision,activityType,locked,deleted)

/** Same canonical event codec, round-trippable prior base, not another editable model. */
private fun receiptCells(event:TripCalendarSyncEvent):String = JSONArray(DriveTripSyncSchema.encodeEvent(event.driveEvent())).toString()
    .also { require(it.toByteArray(Charsets.UTF_8).size<=100_000) }
private fun receiptEvent(cells:String):TripCalendarSyncEvent {
    require(cells.toByteArray(Charsets.UTF_8).size<=100_000)
    val a=JSONArray(cells)
    require(a.length()==DriveTripSyncSchema.eventHeaders.size)
    return DriveTripSyncSchema.decodeStoredEventCells((0 until a.length()).map { a.get(it) as String }).calendarEvent()
        .also { require(receiptCells(it)==cells) }
}


internal data class TripCalendarCreateApproval(val binding: TripCalendarSyncBinding, val event: TripCalendarSyncEvent,
    val ownership: GoogleCalendarBinding, val localRevisionKey: String)
internal enum class TripCalendarCreateChoiceState { READY, ALREADY_ADDED, WAITING, UNAVAILABLE }
internal data class TripCalendarCreateChoice(val event: TripCalendarSyncEvent, val state: TripCalendarCreateChoiceState,
    val approval: TripCalendarCreateApproval? = null)
internal sealed interface TripCalendarCreateChoices {
    data object Unavailable : TripCalendarCreateChoices
    data class Available(val rows: List<TripCalendarCreateChoice>) : TripCalendarCreateChoices
}

/** Exact device receipt and live session are checked under coordinator/session monitors; no wire call.
 * Explicit UI only; no background path. All blocking calls must run off the UI thread. */
internal class RoomTripCalendarMutationStore(private val db:TravelDatabase,
    private val coordinator:GoogleCalendarConnectionCoordinator,private val account:String,
    private val session:VueltyGoogleCalendarSession) : TripCalendarMutationStore {
    private val dao get()=db.travelDao()
    private fun <T> transaction(action:()->T):T=db.runInTransaction(Callable { action() })
    private fun <T> authorized(binding:TripCalendarSyncBinding,action:(GoogleCalendarBinding,TripCalendarAccess)->T):T? =
        coordinator.withEventAuthority(account,session,binding) { receipt,access -> transaction { action(receipt,access) } }
    private fun row(binding:TripCalendarSyncBinding,remoteId:String)=dao.calendarMutationJournal(binding.tripUid,binding.accountKey,binding.calendarId,remoteId)
    private fun retired(binding:TripCalendarSyncBinding,remoteId:String)=dao.retiredCalendarMutationScope(
        retiredCalendarScope(binding.tripUid,binding.accountKey,binding.calendarId,remoteId))!=null
    private fun validKey(id:String)=Regex("[0-9a-f]{64}").matches(id)
    private fun pendingOnly(binding:TripCalendarSyncBinding,remoteId:String)=transaction {
        val saved=row(binding,remoteId)
        // Disconnected or different account: disclose no prior event content; an unresolved marker still blocks retry.
        TripCalendarMutationSnapshot(retired(binding,remoteId)||saved?.pendingKey!=null,null,null,null,null,null,null)
    }
    private data class CalendarProjection(val anchor:TripSyncAnchor,val state:TripSyncCanonicalState,
        val rows:List<TripSyncCanonicalRow>,val canonical:TripSyncCanonicalRead.Current)
    private fun readProjection(binding:TripCalendarSyncBinding):CalendarProjection? {
        val anchor=dao.readSyncAnchor(binding.tripUid)?:return null
        val state=dao.syncCanonicalState(binding.tripUid)?:return null
        if(state.state!=TripSyncCanonical.LOCAL_ONLY||state.needsRemoteWrite)return null
        val rows=dao.syncCanonicalRows(binding.tripUid)
        val canonical=TripSyncCanonical.read(anchor,state,rows) as? TripSyncCanonicalRead.Current?:return null
        return CalendarProjection(anchor,state,rows,canonical)
    }
    /** Read only the currently selected trip under one Room transaction and current consent receipt. */
    internal fun reviewCreateChoices(binding:TripCalendarSyncBinding,workspaceRevision:Long,
        reviewedOwnership:GoogleCalendarBinding):TripCalendarCreateChoices = authorized(binding) { ownership,access ->
        if(ownership!=reviewedOwnership)return@authorized TripCalendarCreateChoices.Unavailable
        val projection=readProjection(binding)?:return@authorized TripCalendarCreateChoices.Unavailable
        if(projection.anchor.trip.revision!=workspaceRevision)return@authorized TripCalendarCreateChoices.Unavailable
        val book=projection.canonical.workbook.core
        val rows=book.events.filter { event ->
            !event.deleted&&event.status==DriveSyncStatus.CONFIRMED&&event.timePrecision==DriveSyncPrecision.CONFIRMED&&
                !event.eventUid.startsWith("gcal-")&&(event.scenario=="ALL"||event.scenario==book.trip.selectedScenario)&&
                projection.canonical.projection["EVENT" to event.eventUid]==TripSyncProjection.PROJECTED_EVENT
        }.map { source ->
            val event=source.calendarEvent(); val remoteId=stableVueltyGoogleEventId(binding.tripUid,event.eventUid)
            val current=load(binding,remoteId,ownership,access,projection)
            val revision=current.localRevisionKey
            val approval=if(!current.pending&&current.receipt==null&&current.current==event&&revision!=null&&
                TripCalendarSyncPlan.confirmedMirrorCreateRequest(binding,event)!=null)
                TripCalendarCreateApproval(binding,event,ownership,revision) else null
            val state=when {
                current.pending -> TripCalendarCreateChoiceState.WAITING
                current.receipt?.base==event&&current.current==event -> TripCalendarCreateChoiceState.ALREADY_ADDED
                approval!=null -> TripCalendarCreateChoiceState.READY
                else -> TripCalendarCreateChoiceState.UNAVAILABLE
            }
            TripCalendarCreateChoice(event,state,approval)
        }.sortedWith(compareBy({it.event.start.date},{it.event.start.time},{it.event.title}))
        TripCalendarCreateChoices.Available(rows)
    } ?:TripCalendarCreateChoices.Unavailable

    private fun load(binding:TripCalendarSyncBinding, remoteId:String, ownership:GoogleCalendarBinding,
        access:TripCalendarAccess,projection:CalendarProjection?=null):TripCalendarMutationSnapshot {
        if(retired(binding,remoteId))return TripCalendarMutationSnapshot(true,null,null,ownership,access,null,null)
        val saved=row(binding,remoteId)
        val pending=saved?.pendingKey!=null
        fun blocked()=TripCalendarMutationSnapshot(pending||saved!=null,null,null,ownership,access,null,null)
        if(saved!=null && (!validKey(saved.pendingKey ?: "0".repeat(64)) ||
            (saved.receiptCells==null)!=(saved.remoteEtag==null) || (saved.pendingKey==null)==(saved.receiptCells==null) ||
            saved.remoteId!=stableVueltyGoogleEventId(binding.tripUid,saved.eventUid)))return blocked()
        val prior=try { saved?.receiptCells?.let { cells ->
            val event=receiptEvent(cells)
            require(event.eventUid==saved.eventUid && event.tripUid==binding.tripUid)
            TripCalendarEventReceipt(binding,event,remoteId,checkNotNull(saved.remoteEtag))
        } } catch(_:RuntimeException) { return blocked() }
        val local=projection?:readProjection(binding)?:return blocked()
        val (anchor,state,canonicalRows,canonical)=local
        val workbook=canonical.workbook.core
        val event=workbook.events.singleOrNull { stableVueltyGoogleEventId(binding.tripUid,it.eventUid)==remoteId } ?:return blocked()
        val scenario=workbook.trip.selectedScenario
        if(event.deleted || event.eventUid.startsWith("gcal-") || event.status!=DriveSyncStatus.CONFIRMED ||
            event.timePrecision!=DriveSyncPrecision.CONFIRMED ||
            (event.scenario!="ALL" && event.scenario!=scenario) ||
            canonical.projection["EVENT" to event.eventUid]!=TripSyncProjection.PROJECTED_EVENT)return blocked()
        val actual=dao.event(binding.tripUid,event.eventUid) ?:return blocked()
        val canonicalRow=canonicalRows.singleOrNull { it.section=="EVENT" && it.rowUid==event.eventUid } ?:return blocked()
        val rowAnchor=canonicalRow.legacyAnchorHash ?:return blocked()
        val interval=runCatching { TravelInterval(checkNotNull(event.start.resolved()),checkNotNull(event.end?.resolved())) }.getOrNull() ?:return blocked()
        val storedTiming=(TravelIntervalStorage.decode(actual.travelTiming) as? TravelIntervalStorage.Read.Resolved)?.interval
        if(actual.locked!=event.locked || actual.title!=event.title || actual.date!=event.start.date.toString() ||
            actual.start!=event.start.time.toString() || actual.end!=event.end?.time?.toString() ||
            actual.category!=event.category.name || actual.location!=event.location || actual.notes!=event.notes ||
            interval!=storedTiming || TripSyncCanonical.attachLegacy(anchor,listOf(canonicalRow)).single().legacyAnchorHash!=rowAnchor)
            return blocked()
        if(saved!=null && saved.eventUid!=event.eventUid)return blocked()
        val revisionKey=TripSyncPersistence.digest(listOf("calendar-journal-revision/1",TripSyncCanonical.priorKey(state),
            anchor.trip.revision.toString(),rowAnchor,canonicalRow.cells,scenario))
        return TripCalendarMutationSnapshot(pending,prior,event.calendarEvent(),ownership,access,scenario,revisionKey)
    }
    override fun snapshot(binding:TripCalendarSyncBinding,remoteId:String):TripCalendarMutationSnapshot =
        authorized(binding) { receipt,access -> load(binding,remoteId,receipt,access) } ?:pendingOnly(binding,remoteId)

    override fun confirmUnchanged(binding:TripCalendarSyncBinding,remoteId:String,expected:TripCalendarMutationSnapshot):Boolean =
        authorized(binding) { receipt,access -> !expected.pending && expected.localRevisionKey!=null &&
            expected.current!=null && expected.receipt?.base==expected.current && load(binding,remoteId,receipt,access)==expected } ?:false

    private fun fingerprint(intent:TripCalendarMutationIntent,expected:TripCalendarMutationSnapshot):String {
        // Domain-separated, deterministic snapshot/request hash; do not store an OAuth token nor any callable request.
        fun value(v:Any):List<String> = when(v) {
            is String -> listOf("str",v)
            is Map<*,*> -> listOf("map",v.size.toString())+v.entries.sortedBy { it.key as String }.flatMap {
                listOf(it.key as String)+value(checkNotNull(it.value)) }
            else -> error("Unexpected event request body shape")
        }
        return TripSyncPersistence.digest(listOf("calendar-event-intent/1",intent.binding.tripUid,intent.binding.accountKey,
            intent.binding.calendarId,intent.event.eventUid,intent.remoteId,receiptCells(intent.event),expected.localRevisionKey,
            intent.previous?.let { receiptCells(it.base) },intent.previous?.etag,intent.ownership.etag,
            intent.ownership.verifiedAtEpochMillis.toString(),intent.selectedScenario,intent.request.method.name,intent.request.path)+
            value(intent.request.headers)+value(intent.request.body))
    }
    private fun matches(intent: TripCalendarMutationIntent, expected:TripCalendarMutationSnapshot) =
        !expected.pending && expected.localRevisionKey!=null && expected.current==intent.event &&
            expected.receipt==intent.previous && expected.ownership==intent.ownership && expected.access==intent.access &&
            expected.selectedScenario==intent.selectedScenario && intent.remoteId==stableVueltyGoogleEventId(intent.binding.tripUid,intent.event.eventUid) &&
            intent.previous==null && TripCalendarSyncPlan.isExactConfirmedMirrorCreate(intent.binding,intent.event,intent.request)

    override fun reserve(intent:TripCalendarMutationIntent,expected:TripCalendarMutationSnapshot):Boolean =
        authorized(intent.binding) { ownership,access ->
            if(!matches(intent,expected) || load(intent.binding,intent.remoteId,ownership,access)!=expected)return@authorized false
            // A confirmed mirror is create-only in this stage. An existing record is never overwritten.
            if(row(intent.binding,intent.remoteId)!=null)return@authorized false
            val key=fingerprint(intent,expected)
            dao.insertCalendarMutationJournal(TripCalendarJournalRow(intent.binding.tripUid,intent.binding.accountKey,
                intent.binding.calendarId,intent.remoteId,intent.event.eventUid,null,null,key))
            true
        } ?:false

    /** The real port rechecks this exact reserved request and durable row immediately before wire. */
    internal fun confirmReservedForWire(intent:TripCalendarMutationIntent,expected:TripCalendarMutationSnapshot):Boolean =
        authorized(intent.binding) { ownership,access ->
            if(!matches(intent,expected))return@authorized false
            val saved=row(intent.binding,intent.remoteId) ?:return@authorized false
            saved.pendingKey==fingerprint(intent,expected) && saved.receiptCells==null && saved.remoteEtag==null &&
                load(intent.binding,intent.remoteId,ownership,access)==expected.copy(pending=true)
        } ?:false

    override fun commit(intent:TripCalendarMutationIntent,expected:TripCalendarMutationSnapshot,receipt:TripCalendarEventReceipt):Boolean =
        authorized(intent.binding) { ownership,access ->
            if(!matches(intent,expected) || receipt.binding!=intent.binding || receipt.remoteId!=intent.remoteId ||
                receipt.base!=intent.event || !validVueltyCalendarEtag(receipt.etag))return@authorized false
            val saved=row(intent.binding,intent.remoteId) ?:return@authorized false
            if(saved.pendingKey!=fingerprint(intent,expected) || saved.receiptCells!=null || saved.remoteEtag!=null ||
                load(intent.binding,intent.remoteId,ownership,access)!=expected.copy(pending=true))return@authorized false
            check(dao.updateCalendarMutationJournal(saved.copy(receiptCells=receiptCells(receipt.base),remoteEtag=receipt.etag,pendingKey=null))==1)
            true
        } ?:false
}
