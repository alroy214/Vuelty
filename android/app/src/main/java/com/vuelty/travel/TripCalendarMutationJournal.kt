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

/** Device-private receipt-linked inbound checkpoint. No provider, UI, or apply action is mounted. */
@Entity(tableName="trip_calendar_inbound_checkpoint",primaryKeys=["tripId","accountKey","calendarId"],
    foreignKeys=[ForeignKey(entity=TripRow::class,parentColumns=["id"],childColumns=["tripId"],onDelete=ForeignKey.CASCADE)])
data class TripCalendarInboundCheckpointRow(val tripId:String,val accountKey:String,val calendarId:String,
    val cursor:String,val generation:Long,val receiptKey:String,val stagedNotices:String?,val stagedAtLocalKey:String?)

internal data class TripCalendarInboundLease(val binding:TripCalendarSyncBinding,val ownership:GoogleCalendarBinding,
    val access:TripCalendarAccess,val localKey:String,val receiptKey:String,val initialCursor:String?,val checkpoint:TripCalendarInboundCheckpointRow?)
internal enum class TripCalendarInboundNoticeKind { CHANGED, CANCELLED, IDENTITY_CONFLICT }
internal data class TripCalendarInboundNotice(val eventUid:String,val remoteId:String,val kind:TripCalendarInboundNoticeKind,
    val observedEtag:String?,val observedProjectionHash:String?)
internal sealed interface TripCalendarInboundPage {
    val request:TripCalendarRequestPlan
    data class Data(override val request:TripCalendarRequestPlan,val calendarId:String,
        val events:List<TripCalendarEventRead.Present>,val nextPageToken:String?,val nextSyncToken:String?):TripCalendarInboundPage
    data class Gone(override val request:TripCalendarRequestPlan):TripCalendarInboundPage
}
internal data class TripCalendarInboundPending(val generation:Long,val notices:List<TripCalendarInboundNotice>,
    val staleLocal:Boolean)
internal enum class TripCalendarInboundStage { STAGED, ADVANCED, RESET_REQUIRED, INVALID, STALE, BLOCKED }

/** A bounded complete receipt-linked sweep. Unknown/new/other-trip rows are never adopted.
 * A later new-event import feature must start its own full baseline, not reuse this cursor. */
internal object TripCalendarInboundProjection {
    private fun token(value:String)=value.length in 1..4096&&value.none(Char::isISOControl)&&value.isNotBlank()
    private fun remoteId(value:String)=Regex("[A-Za-z0-9_-]{1,1024}").matches(value)
    private fun key(value:String)=Regex("[0-9a-f]{64}").matches(value)
    private fun projectedHash(fields:Map<String,Any>):String? = try {
        var bytes=0L
        fun add(v:String):String {
            bytes+=v.toByteArray(Charsets.UTF_8).size
            require(bytes<=100_000)
            return v
        }
        fun values(v:Any,depth:Int):List<String> {
            require(depth<=5)
            return when(v){
                is String->listOf("s",add(v))
                is Map<*,*>->{
                    require(v.size<=32&&v.keys.all { it is String })
                    listOf("m",v.size.toString())+v.entries.sortedBy { it.key as String }.flatMap {
                        listOf(add(it.key as String))+values(checkNotNull(it.value),depth+1) }
                }
                else->error("Unsupported projection")
            }
        }
        TripSyncPersistence.digest(listOf("calendar-inbound-projection/1")+values(fields,0))
    } catch(_:Exception){null}

    internal sealed interface Result {
        data class Complete(val cursor:String,val notices:List<TripCalendarInboundNotice>):Result
        data object Reset:Result
        data object Invalid:Result
    }
    /** No partial success: every request is recomputed against the exact bound access and tokens. */
    internal fun sweep(access:TripCalendarAccess,initial:String?,pages:List<TripCalendarInboundPage>,
        receipts:List<TripCalendarJournalRow>):Result {
        if(!access.validFor(access.stored.tripUid)||initial?.let { !token(it) }==true||
            pages.size !in 1..12||receipts.size>256||receipts.sumOf{(it.receiptCells?.toByteArray(Charsets.UTF_8)?.size?:0).toLong()}>5_000_000L)return Result.Invalid
        val own=mutableMapOf<String,Pair<TripCalendarSyncEvent,String>>()
        val receiptIds=mutableSetOf<String>()
        try {
            for(row in receipts){
                if(row.tripId!=access.stored.tripUid||row.accountKey!=access.stored.accountKey||
                    row.calendarId!=access.stored.calendarId||!receiptIds.add(row.remoteId)||
                    row.remoteId!=stableVueltyGoogleEventId(row.tripId,row.eventUid))return Result.Invalid
                if(row.pendingKey!=null){
                    if(!key(row.pendingKey)||row.receiptCells!=null||row.remoteEtag!=null)return Result.Invalid
                    continue // An unresolved create is not established ownership.
                }
                val saved=receiptEvent(row.receiptCells?:return Result.Invalid)
                val etag=row.remoteEtag?.takeIf(::validVueltyCalendarEtag)?:return Result.Invalid
                if(saved.tripUid!=row.tripId||saved.eventUid!=row.eventUid||
                    TripCalendarSyncPlan.confirmedMirrorCreateRequest(access.stored,saved)==null)return Result.Invalid
                own[row.remoteId]=saved to etag
            }
        } catch(_:Exception){return Result.Invalid}
        val seenIds=mutableSetOf<String>();val pageTokens=mutableSetOf<String>()
        val notices=mutableListOf<TripCalendarInboundNotice>()
        var pageToken:String?=null
        for((index,page) in pages.withIndex()){
            val expected=(TripCalendarSyncPlan.listChanges(access,initial,pageToken) as? TripCalendarPlan.Request)?.request
                ?:return Result.Invalid
            if(page.request!=expected)return Result.Invalid
            if(page is TripCalendarInboundPage.Gone)
                return if(initial!=null&&index==pages.lastIndex)Result.Reset else Result.Invalid
            if(page !is TripCalendarInboundPage.Data)return Result.Invalid
            if(page.calendarId!=access.stored.calendarId||page.events.size>100||
                (page.nextPageToken==null)==(page.nextSyncToken==null))return Result.Invalid
            for(remote in page.events){
                if(remote.calendarId!=access.stored.calendarId||!remoteId(remote.eventId)||!seenIds.add(remote.eventId))
                    return Result.Invalid
                val receipt=own[remote.eventId]?:continue // No inference from a marker/title alone.
                val (base,priorTag)=receipt
                val observedTag=remote.etag?.takeIf(::validVueltyCalendarEtag)
                val expectedFields=checkNotNull(TripCalendarSyncPlan.confirmedMirrorCreateRequest(access.stored,base)).body-"id"
                val hash=projectedHash(remote.projectedFields)
                val notice=when {
                    remote.hasAttendees||remote.recurring||!remote.defaultEvent||
                        remote.marker!=remote.eventId&&!(remote.cancelled&&remote.marker==null)->
                        TripCalendarInboundNoticeKind.IDENTITY_CONFLICT
                    remote.cancelled->TripCalendarInboundNoticeKind.CANCELLED
                    observedTag==null||hash==null||observedTag==priorTag&&remote.projectedFields!=expectedFields->
                        TripCalendarInboundNoticeKind.IDENTITY_CONFLICT
                    observedTag!=priorTag||remote.projectedFields!=expectedFields->TripCalendarInboundNoticeKind.CHANGED
                    else->null
                }
                if(notice!=null)notices.add(TripCalendarInboundNotice(base.eventUid,remote.eventId,notice,
                    observedTag,if(notice==TripCalendarInboundNoticeKind.CHANGED)hash else null))
            }
            if(page.nextPageToken!=null){
                if(index==pages.lastIndex||!token(page.nextPageToken)||!pageTokens.add(page.nextPageToken))return Result.Invalid
                pageToken=page.nextPageToken
            } else {
                val cursor=page.nextSyncToken?:return Result.Invalid
                if(index!=pages.lastIndex||!token(cursor))return Result.Invalid
                return Result.Complete(cursor,notices.sortedBy(TripCalendarInboundNotice::remoteId))
            }
        }
        return Result.Invalid
    }
    internal fun encode(notices:List<TripCalendarInboundNotice>):String? {
        if(notices.isEmpty())return null
        require(notices.size<=256)
        val out=JSONArray()
        for(n in notices)out.put(JSONArray(listOf(n.eventUid,n.remoteId,n.kind.name,n.observedEtag?:org.json.JSONObject.NULL,
            n.observedProjectionHash?:org.json.JSONObject.NULL)))
        return out.toString().also { require(it.toByteArray(Charsets.UTF_8).size<=300_000) }
    }
    internal fun decode(binding:TripCalendarSyncBinding,raw:String):List<TripCalendarInboundNotice>?=try {
        require(raw.toByteArray(Charsets.UTF_8).size<=300_000)
        val a=JSONArray(raw);require(a.length() in 1..256)
        val notices=(0 until a.length()).map { i->
            val n=a.getJSONArray(i);require(n.length()==5)
            val uid=n.get(0) as String;val remote=n.get(1) as String
            require(Regex("[A-Za-z0-9][A-Za-z0-9_.:@-]{0,127}").matches(uid)&&
                remote==stableVueltyGoogleEventId(binding.tripUid,uid))
            val kind=TripCalendarInboundNoticeKind.valueOf(n.get(2) as String)
            val tag=if(n.isNull(3))null else n.get(3) as String
            val hash=if(n.isNull(4))null else n.get(4) as String
            require(tag==null||validVueltyCalendarEtag(tag))
            require(if(kind==TripCalendarInboundNoticeKind.CHANGED)tag!=null&&hash!=null&&key(hash) else hash==null)
            TripCalendarInboundNotice(uid,remote,kind,tag,hash)
        }
        require(notices.map{it.remoteId}.distinct().size==notices.size&&
            notices==notices.sortedBy(TripCalendarInboundNotice::remoteId)&&encode(notices)==raw)
        notices
    }catch(_:Exception){null}
}


/** Established receipt version; never created from an event-list response. */
internal data class TripCalendarInboundReadReceipt(val base:TripCalendarSyncEvent,val etag:String)

/** Atomic cursor plus staged notices, not an inbox/apply or mutation entry. Pending notices block
 * another sweep until a future explicitly reviewed reconciliation transaction resolves them. */
internal class RoomTripCalendarInboundJournal(private val db:TravelDatabase,
    private val coordinator:GoogleCalendarConnectionCoordinator,private val account:String,
    private val session:VueltyGoogleCalendarSession){
    private val dao get()=db.travelDao()
    private fun <T> authorized(binding:TripCalendarSyncBinding,action:(GoogleCalendarBinding,TripCalendarAccess)->T):T?=
        coordinator.withEventAuthority(account,session,binding){receipt,access->db.runInTransaction(Callable{action(receipt,access)})}
    private fun row(b:TripCalendarSyncBinding)=dao.calendarInboundCheckpoint(b.tripUid,b.accountKey,b.calendarId)
    private fun receipts(b:TripCalendarSyncBinding)=dao.calendarInboundReceipts(b.tripUid,b.accountKey,b.calendarId)
    private fun validCheckpoint(b:TripCalendarSyncBinding,c:TripCalendarInboundCheckpointRow):Boolean=
        c.tripId==b.tripUid&&c.accountKey==b.accountKey&&c.calendarId==b.calendarId&&c.generation>=1&&
            c.cursor.isNotBlank()&&c.cursor.length<=4096&&c.cursor.none(Char::isISOControl)&&
            Regex("[0-9a-f]{64}").matches(c.receiptKey)&&
            (c.stagedNotices==null)==(c.stagedAtLocalKey==null)&&
            (c.stagedAtLocalKey==null||Regex("[0-9a-f]{64}").matches(c.stagedAtLocalKey))&&
            (c.stagedNotices==null||TripCalendarInboundProjection.decode(b,c.stagedNotices)!=null)
    private fun receiptKey(rows:List<TripCalendarJournalRow>):String? {
        if(rows.size>256||rows.sumOf{(it.receiptCells?.toByteArray(Charsets.UTF_8)?.size?:0).toLong()}>5_000_000L)return null
        return TripSyncPersistence.digest(listOf("calendar-inbound-receipt-set/1")+rows.sortedBy(TripCalendarJournalRow::remoteId).flatMap{
            listOf(it.tripId,it.accountKey,it.calendarId,it.remoteId,it.eventUid,it.receiptCells,it.remoteEtag,it.pendingKey) })
    }
    private fun localKey(b:TripCalendarSyncBinding,rows:List<TripCalendarJournalRow>):String?{
        val receiptsHash=receiptKey(rows)?:return null
        val anchor=dao.readSyncAnchor(b.tripUid)?:return null
        val state=dao.syncCanonicalState(b.tripUid)?:return null
        if(state.state!=TripSyncCanonical.LOCAL_ONLY||state.needsRemoteWrite||
            TripSyncCanonical.read(anchor,state,dao.syncCanonicalRows(b.tripUid)) !is TripSyncCanonicalRead.Current)return null
        return TripSyncPersistence.digest(listOf("calendar-inbound-local/1",TripSyncPersistence.anchorHash(anchor),
            TripSyncCanonical.priorKey(state),receiptsHash))
    }
    fun begin(binding:TripCalendarSyncBinding):TripCalendarInboundLease?=authorized(binding){owner,access->
        val checkpoint=row(binding);val known=receipts(binding)
        if(checkpoint!=null&&!validCheckpoint(binding,checkpoint))return@authorized null
        if(checkpoint?.stagedNotices!=null||checkpoint?.stagedAtLocalKey!=null||
            known.none { it.pendingKey==null&&it.receiptCells!=null&&it.remoteEtag!=null })return@authorized null
        val key=localKey(binding,known)?:return@authorized null
        val knownKey=receiptKey(known)?:return@authorized null
        // A new receipt may have been absent from the old observation; start a complete new baseline.
        val initial=checkpoint?.takeIf{it.receiptKey==knownKey}?.cursor
        TripCalendarInboundLease(binding,owner,access,key,knownKey,initial,checkpoint)
    }

    /** Revalidate exact workspace and lease before any network read; no DB lock crosses the wire. */
    internal fun readLeaseReceipts(lease:TripCalendarInboundLease,workspaceRevision:Long):Map<String,TripCalendarInboundReadReceipt>?=
        authorized(lease.binding){owner,access->
            val b=lease.binding;val before=row(b);val known=receipts(b)
            if(owner!=lease.ownership||access!=lease.access||before!=lease.checkpoint||
                (before!=null&&!validCheckpoint(b,before))||before?.stagedNotices!=null||
                before?.stagedAtLocalKey!=null||before?.generation==Long.MAX_VALUE||
                dao.readSyncAnchor(b.tripUid)?.trip?.revision!=workspaceRevision||
                localKey(b,known)!=lease.localKey||receiptKey(known)!=lease.receiptKey||
                before?.takeIf{it.receiptKey==lease.receiptKey}?.cursor!=lease.initialCursor)return@authorized null
            try {
                val result=mutableMapOf<String,TripCalendarInboundReadReceipt>()
                val ids=mutableSetOf<String>()
                for(r in known){
                    if(r.tripId!=b.tripUid||r.accountKey!=b.accountKey||r.calendarId!=b.calendarId||
                        !ids.add(r.remoteId)||r.remoteId!=stableVueltyGoogleEventId(b.tripUid,r.eventUid))return@authorized null
                    if(r.pendingKey!=null){
                        if(!Regex("[0-9a-f]{64}").matches(r.pendingKey)||r.receiptCells!=null||r.remoteEtag!=null)return@authorized null
                        continue
                    }
                    val base=receiptEvent(r.receiptCells?:return@authorized null)
                    val etag=r.remoteEtag?.takeIf(::validVueltyCalendarEtag)?:return@authorized null
                    if(base.tripUid!=b.tripUid||base.eventUid!=r.eventUid||
                        TripCalendarSyncPlan.confirmedMirrorCreateRequest(b,base)==null)return@authorized null
                    result[r.remoteId]=TripCalendarInboundReadReceipt(base,etag)
                }
                result.takeIf{it.isNotEmpty()}
            }catch(_:Exception){null}
        }

    /** Current account can recover staged notices after reconnect, but stale local evidence is
     * reported, not accepted. There is deliberately no confirmation/apply/clear operation. */
    fun pending(binding:TripCalendarSyncBinding):TripCalendarInboundPending?=authorized(binding){_,_->
        val saved=row(binding)?:return@authorized null
        val raw=saved.stagedNotices?:return@authorized null
        val oldKey=saved.stagedAtLocalKey?.takeIf{Regex("[0-9a-f]{64}").matches(it)}?:return@authorized null
        if(!validCheckpoint(binding,saved))return@authorized null
        val notices=TripCalendarInboundProjection.decode(binding,raw)?:return@authorized null
        TripCalendarInboundPending(saved.generation,notices,localKey(binding,receipts(binding))!=oldKey)
    }
    /** If a proven incremental sequence returned 410, an independently complete full sequence
     * replaces only the cursor and stages changes; no absence is treated as deletion. */
    fun stage(lease:TripCalendarInboundLease,pages:List<TripCalendarInboundPage>,
        fullAfterGone:List<TripCalendarInboundPage>?=null,workspaceRevision:Long?=null,continueReview:()->Boolean={true}):TripCalendarInboundStage=
        authorized(lease.binding){owner,access->
            val b=lease.binding; val before=row(b); val known=receipts(b)
            if(owner!=lease.ownership||access!=lease.access||before!=lease.checkpoint||
                (workspaceRevision!=null&&dao.readSyncAnchor(b.tripUid)?.trip?.revision!=workspaceRevision)||
                localKey(b,known)!=lease.localKey||receiptKey(known)!=lease.receiptKey||
                before?.takeIf{it.receiptKey==lease.receiptKey}?.cursor!=lease.initialCursor)return@authorized TripCalendarInboundStage.STALE
            if(before!=null&&!validCheckpoint(b,before)||before?.stagedNotices!=null||before?.stagedAtLocalKey!=null||
                before?.generation==Long.MAX_VALUE||known.none { it.pendingKey==null&&it.receiptCells!=null&&it.remoteEtag!=null })
                return@authorized TripCalendarInboundStage.BLOCKED
            val outcome=TripCalendarInboundProjection.sweep(access,lease.initialCursor,pages,known)
            val complete=when(outcome){
                is TripCalendarInboundProjection.Result.Complete->{
                    if(fullAfterGone!=null)return@authorized TripCalendarInboundStage.INVALID
                    outcome
                }
                TripCalendarInboundProjection.Result.Invalid->return@authorized TripCalendarInboundStage.INVALID
                TripCalendarInboundProjection.Result.Reset->{
                    if(fullAfterGone==null)return@authorized TripCalendarInboundStage.RESET_REQUIRED
                    TripCalendarInboundProjection.sweep(access,null,fullAfterGone,known) as? TripCalendarInboundProjection.Result.Complete
                        ?:return@authorized TripCalendarInboundStage.INVALID
                }
            }
            val staged=try{TripCalendarInboundProjection.encode(complete.notices)}
                catch(_:Exception){return@authorized TripCalendarInboundStage.INVALID}
            val next=TripCalendarInboundCheckpointRow(b.tripUid,b.accountKey,b.calendarId,complete.cursor,
                (before?.generation?:0L)+1L,lease.receiptKey,staged,lease.localKey.takeIf{staged!=null})
            if(!continueReview())return@authorized TripCalendarInboundStage.BLOCKED
            if(before==null)dao.insertCalendarInboundCheckpoint(next) else check(dao.updateCalendarInboundCheckpoint(next)==1)
            if(staged==null)TripCalendarInboundStage.ADVANCED else TripCalendarInboundStage.STAGED
        }?:TripCalendarInboundStage.BLOCKED
}
