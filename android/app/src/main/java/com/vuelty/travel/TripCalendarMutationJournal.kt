package com.vuelty.travel

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey
import org.json.JSONArray
import java.util.concurrent.Callable

/** Device-local evidence only. The canonical trip remains the sole local event source. */
@Entity(tableName="trip_calendar_event_journal", primaryKeys=["tripId","accountKey","calendarId","remoteId"],
    foreignKeys=[ForeignKey(entity=TripRow::class,parentColumns=["id"],childColumns=["tripId"],onDelete=ForeignKey.CASCADE)])
data class TripCalendarJournalRow(val tripId:String,val accountKey:String,val calendarId:String,val remoteId:String,
    val eventUid:String,val receiptCells:String?,val remoteEtag:String?,val pendingKey:String?,
    @ColumnInfo(defaultValue="NULL") val pendingPlanIntent:String?=null,
    @ColumnInfo(defaultValue="NULL") val sourceMode:String?=null)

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



/** Exact durable intent contains only the approved canonical event, revision and receipt authority.
 * No credentials or arbitrary URL. Prior receipt remains independently stored. */
internal data class TripCalendarPendingPlan(val event:TripCalendarSyncEvent,val localRevisionKey:String,
    val ownership:GoogleCalendarBinding,val selectedScenario:String)
private fun pendingPlanCells(value:TripCalendarPendingPlan):String =
    JSONArray(listOf(receiptCells(value.event),value.localRevisionKey,checkNotNull(value.ownership.etag),
        checkNotNull(value.ownership.verifiedAtEpochMillis).toString(),value.selectedScenario)).toString()
        .also{require(it.toByteArray(Charsets.UTF_8).size<=120_000)}
private fun readPendingPlan(binding:TripCalendarSyncBinding,cells:String):TripCalendarPendingPlan {
    require(cells.toByteArray(Charsets.UTF_8).size<=120_000)
    val a=JSONArray(cells);require(a.length()==5)
    val event=receiptEvent(a.get(0) as String)
    val revision=a.get(1) as String;require(Regex("[0-9a-f]{64}").matches(revision))
    val owner=GoogleCalendarBinding(binding.accountKey,binding.calendarId,a.get(2) as String,(a.get(3) as String).toLong())
    val scenario=a.get(4) as String
    require(TripCalendarSyncPlan.ordinaryPlanCreateRequest(binding,event,scenario)!=null)
    return TripCalendarPendingPlan(event,revision,owner,scenario).also{require(pendingPlanCells(it)==cells)}
}
private fun calendarIntentFingerprint(intent:TripCalendarMutationIntent,revisionKey:String?,sourceMode:String?=null):String {
    fun value(v:Any):List<String> = when(v) {
        is String -> listOf("str",v)
        is Map<*,*> -> listOf("map",v.size.toString())+v.entries.sortedBy { it.key as String }.flatMap {
            listOf(it.key as String)+value(checkNotNull(it.value)) }
        else -> error("Unexpected event request body shape")
    }
    return TripSyncPersistence.digest(listOf("calendar-event-intent/1",intent.binding.tripUid,intent.binding.accountKey,
        intent.binding.calendarId,intent.event.eventUid,intent.remoteId,receiptCells(intent.event),revisionKey,
        intent.previous?.let { receiptCells(it.base) },intent.previous?.etag,intent.ownership.etag,
        intent.ownership.verifiedAtEpochMillis.toString(),intent.selectedScenario,intent.request.method.name,intent.request.path)+
        value(intent.request.headers)+value(intent.request.body)+
        (sourceMode?.let{listOf("calendar-native-origin/1",it)}?:emptyList()))
}
private fun readStoredReceipt(binding:TripCalendarSyncBinding,row:TripCalendarJournalRow):TripCalendarEventReceipt? {
    if(row.receiptCells==null&&row.remoteEtag==null)return null
    val event=receiptEvent(checkNotNull(row.receiptCells))
    require(event.tripUid==binding.tripUid&&event.eventUid==row.eventUid)
    require(TripCalendarSyncPlan.receiptMirrorCreateRequest(binding,event)!=null)
    return TripCalendarEventReceipt(binding,event,row.remoteId,checkNotNull(row.remoteEtag))
}
/** Validate either historical create-pending, completed receipt, or exact PLAN intent.
 * A malformed row is blocked; it is never normalized/reset or replayed. */
private fun validCalendarJournalRow(binding:TripCalendarSyncBinding,row:TripCalendarJournalRow):Boolean=try {
    require(row.tripId==binding.tripUid&&row.accountKey==binding.accountKey&&row.calendarId==binding.calendarId&&
        row.remoteId==stableVueltyGoogleEventId(row.tripId,row.eventUid))
    val prior=readStoredReceipt(binding,row)
    require(row.sourceMode==null||validNativeCalendarMode(row.sourceMode)&&prior?.base?.status!="CONFIRMED")
    val key=row.pendingKey
    val cells=row.pendingPlanIntent
    when{
        key==null->prior!=null&&cells==null
        !Regex("[0-9a-f]{64}").matches(key)->false
        cells==null->prior==null&&row.sourceMode==null // Existing confirmed create pending, no established receipt.
        else->{
            val value=readPendingPlan(binding,cells)
            val request=TripCalendarSyncPlan.ordinaryPlanRequest(binding,value.event,prior,value.selectedScenario)
                ?:error("Invalid pending request")
            val access=TripCalendarAccess(binding,binding,setOf(VUELTY_GOOGLE_CALENDAR_SCOPE))
            val intent=TripCalendarMutationIntent(binding,value.event,row.remoteId,prior,request,value.ownership,
                access,value.selectedScenario)
            value.event.eventUid==row.eventUid&&calendarIntentFingerprint(intent,value.localRevisionKey,row.sourceMode)==key
        }
    }
}catch(_:Exception){false}

internal data class TripCalendarCreateApproval(val binding: TripCalendarSyncBinding, val event: TripCalendarSyncEvent,
    val ownership: GoogleCalendarBinding, val localRevisionKey: String,val previous:TripCalendarEventReceipt?=null,val recoveryKey:String?=null)
internal enum class TripCalendarCreateChoiceState { READY, UPDATE_READY, ALREADY_ADDED, WAITING, UNAVAILABLE }
internal data class TripCalendarCreateChoice(val event: TripCalendarSyncEvent, val state: TripCalendarCreateChoiceState,
    val approval: TripCalendarCreateApproval? = null)
internal sealed interface TripCalendarCreateChoices {
    data object Unavailable : TripCalendarCreateChoices
    data object WorkbookPending : TripCalendarCreateChoices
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
        if(NativeTripCalendarProjection.standalone(dao,binding.tripUid)){
            val anchor=dao.readSyncAnchor(binding.tripUid)?:return@authorized TripCalendarCreateChoices.Unavailable
            if(anchor.trip.revision!=workspaceRevision)return@authorized TripCalendarCreateChoices.Unavailable
            val nativeRows=anchor.events.mapNotNull { actual ->
                val remoteId=stableVueltyGoogleEventId(binding.tripUid,actual.id)
                val snapshot=load(binding,remoteId,ownership,access)
                val model=snapshot.current?:return@mapNotNull null
                val revision=snapshot.localRevisionKey?:return@mapNotNull null
                val prior=snapshot.receipt
                val request=TripCalendarSyncPlan.ordinaryPlanRequest(binding,model,prior,"ALL")
                val approval=if(!snapshot.pending&&request!=null)
                    TripCalendarCreateApproval(binding,model,ownership,revision,prior)
                else if(snapshot.pending)row(binding,remoteId)?.pendingKey?.let{key->
                    TripCalendarCreateApproval(binding,model,ownership,revision,prior,key).takeIf{
                        recoveryMatches(it,ownership,access)==snapshot
                    }
                }else null
                val state=when{
                    snapshot.pending->TripCalendarCreateChoiceState.WAITING
                    prior?.base==model->TripCalendarCreateChoiceState.ALREADY_ADDED
                    approval!=null&&prior!=null->TripCalendarCreateChoiceState.UPDATE_READY
                    approval!=null->TripCalendarCreateChoiceState.READY
                    else->TripCalendarCreateChoiceState.UNAVAILABLE
                }
                TripCalendarCreateChoice(model,state,approval)
            }.sortedWith(compareBy({it.event.start.date},{it.event.start.time},{it.event.title}))
            return@authorized TripCalendarCreateChoices.Available(nativeRows)
        }
        val projection=readProjection(binding)?:run {
            val anchor=dao.readSyncAnchor(binding.tripUid)
            val state=dao.syncCanonicalState(binding.tripUid)
            if(anchor!=null&&anchor.trip.revision==workspaceRevision&&state!=null&&
                (state.needsRemoteWrite||state.state==TripSyncCanonical.WAITING_REMOTE||
                    TripSyncCanonical.read(anchor,state,dao.syncCanonicalRows(binding.tripUid))==TripSyncCanonicalRead.Stale))
                return@authorized TripCalendarCreateChoices.WorkbookPending
            return@authorized TripCalendarCreateChoices.Unavailable
        }
        if(projection.anchor.trip.revision!=workspaceRevision)return@authorized TripCalendarCreateChoices.Unavailable
        val book=projection.canonical.workbook.core
        val scenario=book.trip.selectedScenario
        val protected=dao.calendarPlanProtectedIds(projection.anchor,projection.canonical.workbook)
        val rows=book.events.filter { source ->
            val event=source.calendarEvent()
            !event.deleted&&!event.eventUid.startsWith("gcal-")&&(event.scenario=="ALL"||event.scenario==scenario)&&
                projection.canonical.projection["EVENT" to event.eventUid]==TripSyncProjection.PROJECTED_EVENT&&
                (TripCalendarSyncPlan.confirmedMirrorCreateRequest(binding,event)!=null||
                    event.eventUid !in protected&&TripCalendarSyncPlan.ordinaryPlanCreateRequest(binding,event,scenario)!=null)
        }.map { source ->
            val event=source.calendarEvent();val remoteId=stableVueltyGoogleEventId(binding.tripUid,event.eventUid)
            val current=load(binding,remoteId,ownership,access,projection)
            val revision=current.localRevisionKey
            val prior=current.receipt
            val request=if(event.status=="PLAN")TripCalendarSyncPlan.ordinaryPlanRequest(binding,event,prior,scenario)
                else if(prior==null)TripCalendarSyncPlan.confirmedMirrorCreateRequest(binding,event) else null
            val approval=if(!current.pending&&current.current==event&&revision!=null&&request!=null)
                TripCalendarCreateApproval(binding,event,ownership,revision,prior) else if(current.pending&&revision!=null&&event.status=="PLAN"){
                    row(binding,remoteId)?.pendingKey?.let{key->
                        TripCalendarCreateApproval(binding,event,ownership,revision,prior,key).takeIf{
                            recoveryMatches(it,ownership,access)==current
                        }
                    }
                }else null
            val state=when {
                current.pending -> TripCalendarCreateChoiceState.WAITING
                prior?.base==event&&current.current==event -> TripCalendarCreateChoiceState.ALREADY_ADDED
                approval!=null&&prior!=null -> TripCalendarCreateChoiceState.UPDATE_READY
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
        if(saved!=null&&!validCalendarJournalRow(binding,saved))return blocked()
        val prior=try{saved?.let{readStoredReceipt(binding,it)}}catch(_:Exception){return blocked()}
        if(NativeTripCalendarProjection.standalone(dao,binding.tripUid)){
            if(saved!=null&&saved.sourceMode==null)return blocked()
            val anchor=dao.readSyncAnchor(binding.tripUid)?:return blocked()
            val actual=anchor.events.singleOrNull{stableVueltyGoogleEventId(binding.tripUid,it.id)==remoteId}?:return blocked()
            val native=NativeTripCalendarProjection.read(dao,binding,anchor,actual,prior,saved?.sourceMode)?:return blocked()
            if(saved!=null&&(saved.eventUid!=actual.id||saved.sourceMode!=native.mode))return blocked()
            return TripCalendarMutationSnapshot(pending,prior,native.event,ownership,access,"ALL",native.revisionKey,native.mode)
        }
        if(saved?.sourceMode!=null)return blocked()
        val local=projection?:readProjection(binding)?:return blocked()
        val (anchor,state,canonicalRows,canonical)=local
        val workbook=canonical.workbook.core
        val event=workbook.events.singleOrNull { stableVueltyGoogleEventId(binding.tripUid,it.eventUid)==remoteId } ?:return blocked()
        val scenario=workbook.trip.selectedScenario
        val model=event.calendarEvent()
        if(event.deleted||event.eventUid.startsWith("gcal-")||(event.scenario!="ALL"&&event.scenario!=scenario)||
            canonical.projection["EVENT" to event.eventUid]!=TripSyncProjection.PROJECTED_EVENT)return blocked()
        if(TripCalendarSyncPlan.confirmedMirrorCreateRequest(binding,model)==null&&
            (TripCalendarSyncPlan.ordinaryPlanCreateRequest(binding,model,scenario)==null||
                event.eventUid in dao.calendarPlanProtectedIds(anchor,canonical.workbook)))return blocked()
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

    private fun fingerprint(intent:TripCalendarMutationIntent,expected:TripCalendarMutationSnapshot):String =
        calendarIntentFingerprint(intent,expected.localRevisionKey,expected.sourceMode)

    private fun matches(intent:TripCalendarMutationIntent,expected:TripCalendarMutationSnapshot) =
        !expected.pending && expected.localRevisionKey!=null && expected.current==intent.event &&
            expected.receipt==intent.previous && expected.ownership==intent.ownership && expected.access==intent.access &&
            (expected.sourceMode==null||validNativeCalendarMode(expected.sourceMode)&&intent.event.status=="PLAN")&&
            expected.selectedScenario==intent.selectedScenario && intent.remoteId==stableVueltyGoogleEventId(intent.binding.tripUid,intent.event.eventUid) &&
            ((intent.previous==null&&TripCalendarSyncPlan.isExactConfirmedMirrorCreate(intent.binding,intent.event,intent.request))||
                TripCalendarSyncPlan.ordinaryPlanRequest(intent.binding,intent.event,intent.previous,intent.selectedScenario)==intent.request)

    private fun intendedPlan(intent:TripCalendarMutationIntent,expected:TripCalendarMutationSnapshot):String? =
        if(intent.event.status=="PLAN")pendingPlanCells(TripCalendarPendingPlan(intent.event,checkNotNull(expected.localRevisionKey),
            intent.ownership,intent.selectedScenario))else null

    /** Only the exact separately admitted native PATCH may use the writer session.
     * Re-scan the whole selected trip in the existing transaction before reservation/wire/receipt.
     * Full generation and ownership checks are outside Room; only process epoch witness here. */
    private fun writerSelectionCurrent(intent:TripCalendarMutationIntent,expected:TripCalendarMutationSnapshot,
        ownReservation:Boolean):Boolean {
        val candidate=session.foregroundCandidate()?:return false
        if(candidate.binding!=intent.binding||candidate.eventUid!=intent.event.eventUid||
            candidate.remoteId!=intent.remoteId||candidate.sourceMode!=expected.sourceMode||
            candidate.localRevisionKey!=expected.localRevisionKey||intent.event.status!="PLAN"||
            intent.selectedScenario!="ALL"||intent.previous?.etag!=candidate.priorEtag||
            intent.request.method!=TripCalendarHttpMethod.PATCH||
            intent.request.headers!=mapOf("If-Match" to candidate.priorEtag)||
            !session.foregroundTransactionWitness())return false
        val selected=scanLocalCalendarOutbox(dao,candidate.binding,candidate.origin,true,
            candidate.remoteId.takeIf{ownReservation},candidate.manualBoundary).candidate
        return selected==candidate&&session.foregroundTransactionWitness()
    }

    /** Select the exact revalidated candidate inside the same authorized Room transaction.
     * Caller cannot nominate another row or POST; no implicit manual approval. */
    internal fun foregroundUpdateApproval(candidate:NativeCalendarForegroundUpdateCandidate):TripCalendarCreateApproval? =
        authorized(candidate.binding){owner,access->
            if(session.foregroundCandidate()!=candidate||!session.foregroundTransactionWitness()||
                scanLocalCalendarOutbox(dao,candidate.binding,candidate.origin,true,manualBoundary=candidate.manualBoundary).candidate!=candidate)
                return@authorized null
            val expected=load(candidate.binding,candidate.remoteId,owner,access)
            val event=expected.current?:return@authorized null
            val prior=expected.receipt?:return@authorized null
            if(expected.pending||expected.sourceMode!=candidate.sourceMode||
                expected.localRevisionKey!=candidate.localRevisionKey||prior.etag!=candidate.priorEtag||
                event.eventUid!=candidate.eventUid||event.status!="PLAN"||expected.selectedScenario!="ALL"||
                TripCalendarSyncPlan.ordinaryPlanRequest(candidate.binding,event,prior,"ALL")?.method!=TripCalendarHttpMethod.PATCH||
                !session.foregroundTransactionWitness())return@authorized null
            TripCalendarCreateApproval(candidate.binding,event,owner,candidate.localRevisionKey,prior)
        }

    // In-memory only, held by the exact store instance that personally committed the reservation.
    // Reopening a store/session with an existing pending row cannot remint this witness.
    private val freshWriterReservation=java.util.concurrent.atomic.AtomicReference<Pair<TripCalendarMutationIntent,TripCalendarMutationSnapshot>?>(null)
    private val claimedWriterReservation=java.util.concurrent.atomic.AtomicReference<Pair<TripCalendarMutationIntent,TripCalendarMutationSnapshot>?>(null)
    internal fun claimFreshWriterReservation(intent:TripCalendarMutationIntent,expected:TripCalendarMutationSnapshot):Boolean {
        if(session.foregroundCandidate()==null||!session.foregroundTransactionWitness())return false
        val witness=freshWriterReservation.get()?:return false
        return witness==(intent to expected)&&freshWriterReservation.compareAndSet(witness,null)&&
            claimedWriterReservation.compareAndSet(null,witness)
    }

    override fun reserve(intent:TripCalendarMutationIntent,expected:TripCalendarMutationSnapshot):Boolean =
        reserveWithReview(intent,expected){true}
    internal fun reserveWithReview(intent:TripCalendarMutationIntent,expected:TripCalendarMutationSnapshot,
        continueReview:()->Boolean):Boolean {
        val reserved=authorized(intent.binding){ownership,access->
            if(!session.permitsExplicitMutation()&&!writerSelectionCurrent(intent,expected,false))return@authorized false
            if(!matches(intent,expected)||load(intent.binding,intent.remoteId,ownership,access)!=expected)return@authorized false
            val saved=row(intent.binding,intent.remoteId)
            if((saved==null)!=(intent.previous==null)||saved?.pendingKey!=null||saved?.pendingPlanIntent!=null||
                saved!=null&&saved.sourceMode!=expected.sourceMode)return@authorized false
            val pending=intendedPlan(intent,expected)
            val key=fingerprint(intent,expected)
            val next=(saved?:TripCalendarJournalRow(intent.binding.tripUid,intent.binding.accountKey,
                intent.binding.calendarId,intent.remoteId,intent.event.eventUid,null,null,null))
                .copy(pendingKey=key,pendingPlanIntent=pending,sourceMode=expected.sourceMode)
            if(!validCalendarJournalRow(intent.binding,next)||!continueReview()||
                (!session.permitsExplicitMutation()&&!session.foregroundTransactionWitness()))return@authorized false
            if(saved==null)dao.insertCalendarMutationJournal(next)
            else check(dao.updateCalendarMutationJournal(next)==1)
            true
        }?:false
        return reserved&&(session.permitsExplicitMutation()||
            session.foregroundTransactionWitness()&&freshWriterReservation.compareAndSet(null,intent to expected))
    }

    /** Exact exclusive reservation and same local/authority/receipt immediately before wire. */
    internal fun confirmReservedForWire(intent:TripCalendarMutationIntent,expected:TripCalendarMutationSnapshot):Boolean =
        authorized(intent.binding){ownership,access->
            if(!session.permitsExplicitMutation()&&session.foregroundCandidate()==null)return@authorized false
            if(!matches(intent,expected))return@authorized false
            val saved=row(intent.binding,intent.remoteId)?:return@authorized false
            validCalendarJournalRow(intent.binding,saved)&&saved.sourceMode==expected.sourceMode&&saved.pendingKey==fingerprint(intent,expected)&&
                saved.pendingPlanIntent==intendedPlan(intent,expected)&&readStoredReceipt(intent.binding,saved)==expected.receipt&&
                load(intent.binding,intent.remoteId,ownership,access)==expected.copy(pending=true)&&
                (session.permitsExplicitMutation()||writerSelectionCurrent(intent,expected,true))
        }?:false

    override fun commit(intent:TripCalendarMutationIntent,expected:TripCalendarMutationSnapshot,receipt:TripCalendarEventReceipt):Boolean =
        commitWithReview(intent,expected,receipt){true}
    internal fun commitWithReview(intent:TripCalendarMutationIntent,expected:TripCalendarMutationSnapshot,
        receipt:TripCalendarEventReceipt,continueReview:()->Boolean):Boolean =
        authorized(intent.binding){ownership,access->
            if(!session.permitsExplicitMutation()&&session.foregroundCandidate()==null)return@authorized false
            if(!matches(intent,expected)||receipt.binding!=intent.binding||receipt.remoteId!=intent.remoteId||
                receipt.base!=intent.event||!validVueltyCalendarEtag(receipt.etag)||
                (intent.previous!=null&&receipt.etag==intent.previous.etag))return@authorized false
            val saved=row(intent.binding,intent.remoteId)?:return@authorized false
            if(!validCalendarJournalRow(intent.binding,saved)||saved.sourceMode!=expected.sourceMode||saved.pendingKey!=fingerprint(intent,expected)||
                saved.pendingPlanIntent!=intendedPlan(intent,expected)||readStoredReceipt(intent.binding,saved)!=expected.receipt||
                load(intent.binding,intent.remoteId,ownership,access)!=expected.copy(pending=true)||
                (!session.permitsExplicitMutation()&&(claimedWriterReservation.get()!=(intent to expected)||
                    !writerSelectionCurrent(intent,expected,true))))return@authorized false
            val completed=saved.copy(receiptCells=receiptCells(receipt.base),remoteEtag=receipt.etag,pendingKey=null,pendingPlanIntent=null)
            if(!validCalendarJournalRow(intent.binding,completed)||!continueReview()||
                (!session.permitsExplicitMutation()&&(!session.foregroundTransactionWitness()||
                    !session.consumeForegroundReadbackProof(this,intent,expected,receipt)||
                    !session.foregroundTransactionWitness())))return@authorized false
            check(dao.updateCalendarMutationJournal(completed)==1)
            true
        }?:false

    /** Match the exact durable reservation and current local snapshot under renewed same-scope
     * authority. Never regenerate a pending operation or treat a different local revision as saved. */
    private fun recoveryMatches(approval:TripCalendarCreateApproval,ownership:GoogleCalendarBinding,
        access:TripCalendarAccess):TripCalendarMutationSnapshot? {
        val binding=approval.binding
        val id=stableVueltyGoogleEventId(binding.tripUid,approval.event.eventUid)
        if(approval.recoveryKey==null||approval.ownership!=ownership||retired(binding,id))return null
        val saved=row(binding,id)?:return null
        if(!validCalendarJournalRow(binding,saved)||saved.pendingKey!=approval.recoveryKey)return null
        val pending=readPendingPlan(binding,saved.pendingPlanIntent?:return null)
        val prior=readStoredReceipt(binding,saved)
        val actual=load(binding,id,ownership,access)
        if(pending.event!=approval.event||pending.localRevisionKey!=approval.localRevisionKey||prior!=approval.previous||
            actual!=TripCalendarMutationSnapshot(true,prior,approval.event,ownership,access,pending.selectedScenario,pending.localRevisionKey,saved.sourceMode))
            return null
        return actual
    }
    internal fun recoverySnapshot(approval:TripCalendarCreateApproval):TripCalendarMutationSnapshot? =
        authorized(approval.binding){owner,access->recoveryMatches(approval,owner,access)}
    internal fun completeRecovery(approval:TripCalendarCreateApproval,expected:TripCalendarMutationSnapshot,
        verified:TripCalendarEventReceipt,continueReview:()->Boolean):Boolean =
        authorized(approval.binding){owner,access->
            if(!session.permitsExplicitMutation())return@authorized false
            val b=approval.binding;val id=stableVueltyGoogleEventId(b.tripUid,approval.event.eventUid)
            if(recoveryMatches(approval,owner,access)!=expected||verified.binding!=b||verified.remoteId!=id||
                verified.base!=approval.event||!validVueltyCalendarEtag(verified.etag)||verified.etag==approval.previous?.etag)
                return@authorized false
            val saved=row(b,id)?:return@authorized false
            val completed=saved.copy(receiptCells=receiptCells(verified.base),remoteEtag=verified.etag,
                pendingKey=null,pendingPlanIntent=null)
            if(!validCalendarJournalRow(b,completed)||!continueReview())return@authorized false
            check(dao.updateCalendarMutationJournal(completed)==1);true
        }?:false

    /** Read-only durable intent inspection of a prior explicitly reviewed reservation.
     * Current account/calendar must match, but reconnect may have a newer ownership timestamp.
     * The separate recovery path may clear only an exactly verified successful reservation. */
    internal fun pendingPlanForReview(binding:TripCalendarSyncBinding,remoteId:String):Pair<TripCalendarPendingPlan,TripCalendarEventReceipt?>? =
        authorized(binding){_,_->
            val saved=row(binding,remoteId)?:return@authorized null
            if(retired(binding,remoteId)||!validCalendarJournalRow(binding,saved))return@authorized null
            val cells=saved.pendingPlanIntent?:return@authorized null
            readPendingPlan(binding,cells) to readStoredReceipt(binding,saved)
        }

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
private fun inboundReceiptBytes(row:TripCalendarJournalRow)=
    (row.receiptCells?.toByteArray(Charsets.UTF_8)?.size?:0).toLong()+(row.pendingPlanIntent?.toByteArray(Charsets.UTF_8)?.size?:0)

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
            pages.size !in 1..12||receipts.size>256||receipts.sumOf(::inboundReceiptBytes)>5_000_000L)return Result.Invalid
        val own=mutableMapOf<String,Pair<TripCalendarSyncEvent,String>>()
        val receiptIds=mutableSetOf<String>()
        try {
            for(row in receipts){
                if(!receiptIds.add(row.remoteId)||!validCalendarJournalRow(access.stored,row))return Result.Invalid
                if(row.pendingKey!=null)continue // Pending CREATE or PATCH never becomes established inbound authority.
                val prior=readStoredReceipt(access.stored,row)?:return Result.Invalid
                val saved=prior.base;val etag=prior.etag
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
                val expectedFields=checkNotNull(TripCalendarSyncPlan.receiptMirrorCreateRequest(access.stored,base)).body-"id"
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
        if(rows.size>256||rows.sumOf(::inboundReceiptBytes)>5_000_000L)return null
        val native=rows.any{it.sourceMode!=null}
        if(native&&rows.any{it.sourceMode==null||!validNativeCalendarMode(checkNotNull(it.sourceMode))||it.pendingKey!=null})return null
        // Preserve the exact v2 digest on linked trips; native generations cannot alias it.
        return TripSyncPersistence.digest(listOf(if(native)"calendar-inbound-receipt-set/native-v3" else "calendar-inbound-receipt-set/2")+
            rows.sortedBy(TripCalendarJournalRow::remoteId).flatMap{
                val fields=listOf(it.tripId,it.accountKey,it.calendarId,it.remoteId,it.eventUid,it.receiptCells,it.remoteEtag,it.pendingKey,it.pendingPlanIntent)
                if(native)fields+it.sourceMode else fields
            })
    }
    private fun localKey(b:TripCalendarSyncBinding,rows:List<TripCalendarJournalRow>):String?{
        val receiptsHash=receiptKey(rows)?:return null
        val anchor=dao.readSyncAnchor(b.tripUid)?:return null
        if(rows.any{it.sourceMode!=null}){
            if(!NativeTripCalendarProjection.standalone(dao,b.tripUid))return null
            val exact=rows.sortedBy(TripCalendarJournalRow::remoteId).map{row->
                if(!validCalendarJournalRow(b,row)||row.pendingKey!=null)return null
                val prior=readStoredReceipt(b,row)?:return null
                val current=anchor.events.singleOrNull{it.id==row.eventUid}?:return null
                val projection=NativeTripCalendarProjection.read(dao,b,anchor,current,prior,row.sourceMode)?:return null
                if(projection.mode!=row.sourceMode)return null
                listOf(row.remoteId,projection.mode,projection.revisionKey)
            }.flatten()
            return TripSyncPersistence.digest(listOf("calendar-inbound-native-local/v1",
                TripSyncPersistence.anchorHash(anchor),receiptsHash)+exact)
        }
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
                    if(!ids.add(r.remoteId)||!validCalendarJournalRow(b,r))return@authorized null
                    if(r.pendingKey!=null)continue
                    val prior=readStoredReceipt(b,r)?:return@authorized null
                    val base=prior.base;val etag=prior.etag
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

/** Local-only derived outbox. Use the established receipt codec and native source guard, but never
 * call the mutation store/session or create an intent. The trip lifetime and all evidence are read
 * together; no write, optimistic remote assertion or retry originates here. */
internal fun readLocalCalendarOutbox(db: TravelDatabase, binding: TripCalendarSyncBinding,
    expectedOrigin: TripGoogleForegroundOrigin, stillSelected: () -> Boolean): TripCalendarLocalOutboxStatus =
    readLocalCalendarOutboxProjection(db, binding, expectedOrigin, false, stillSelected=stillSelected).status

/** An exact, local-only revalidation key. Not an approval or mutation request. It intentionally
 * contains no event payload, OAuth token, mutable session, or provider response. An eventual writer
 * must revalidate its revision, origin, prior tag, staged checkpoint and exclusive reservation
 * in the admission transaction, then conditionally PATCH and verify readback. Never cache/replay. */
internal data class NativeCalendarForegroundUpdateCandidate internal constructor(
    val binding: TripCalendarSyncBinding, val origin: TripGoogleForegroundOrigin,
    val eventUid: String, val remoteId: String, val sourceMode: String,
    val tripRevision: Long, val localRevisionKey: String, val priorEtag: String,
    val priorReceiptKey: String, val checkpointKey: String?,
    val eventProjectionKey:String,
    val manualBoundary:NativeCalendarWriterManualBoundary?=null,
)

/** Manual-boundary identity excludes whole-trip revision, receipt, checkpoint and unrelated
 * event/metadata/stay changes. It includes only this established native row's persisted values,
 * incarnation and its selected day zone, which can change the event's actual clock meaning. */
private fun nativeCalendarLocalEventKey(dao:TravelDao,anchor:TripSyncAnchor,row:EventRow,mode:String):String =
    TripSyncPersistence.digest(listOf("native-calendar-local-event/1",mode,row.tripId,row.id,row.title,
        row.date,row.start,row.end,row.category,row.location,row.notes,row.locked.toString(),row.travelTiming,
        dao.readConfirmedDayZone(row.tripId,java.time.LocalDate.parse(row.date),anchor.trip.revision)?.id))

/** Only a local pre-release snapshot, never a provider receipt or mutation authority. */
internal data class NativeCalendarWriterManualBoundary(
    val binding:TripCalendarSyncBinding,val origin:TripGoogleForegroundOrigin,val writerGeneration:String,
    val eventKeys:Map<String,String>,
)

/** Capture all established native row fingerprints in one Room transaction, regardless of
 * staged inbound/pending holds. Such holds remain authoritative for selection; clearing one
 * alone does not create a local edit. Missing or malformed evidence gives no automatic admission. */
internal fun captureNativeCalendarWriterManualBoundary(db:TravelDatabase,
    permission:GoogleCalendarForegroundWritePermission,access:GoogleCalendarForegroundWritePermission.Access,
    active:()->Boolean):NativeCalendarWriterManualBoundary? {
    val scope=access.scope;val b=scope.binding
    if(!permission.current(access,active))return null
    val boundary=db.runInTransaction(Callable<NativeCalendarWriterManualBoundary?> {
        val dao=db.travelDao()
        if(dao.googleForegroundOrigin(b.tripUid)!=scope.origin||!NativeTripCalendarProjection.standalone(dao,b.tripUid))return@Callable null
        val anchor=dao.readSyncAnchor(b.tripUid)?.takeUnless{it.trip.demo||it.trip.revision<0}?:return@Callable null
        val known=dao.calendarInboundReceipts(b.tripUid,b.accountKey,b.calendarId)
        if(known.size>256||known.sumOf(::inboundReceiptBytes)>5_000_000L||
            known.map{it.remoteId}.distinct().size!=known.size||known.any{!validCalendarJournalRow(b,it)})
            return@Callable null
        val keys=linkedMapOf<String,String>()
        for(saved in known){
            // A pending create without an established receipt cannot be an automatic PATCH.
            if(saved.receiptCells==null||saved.remoteEtag==null)continue
            val row=anchor.events.singleOrNull{it.id==saved.eventUid}?:return@Callable null
            val origin=dao.nativeCalendarOrigin(b.tripUid,row.id)?:return@Callable null
            val mode="NATIVE:"+origin.generation
            if(!validNativeCalendarMode(mode)||saved.sourceMode!=mode||origin.tripId!=b.tripUid||
                origin.eventUid!=row.id||dao.retiredCalendarMutationScope(retiredCalendarScope(b.tripUid,b.accountKey,b.calendarId,saved.remoteId))!=null)
                return@Callable null
            keys[saved.remoteId]=nativeCalendarLocalEventKey(dao,anchor,row,mode)
        }
        NativeCalendarWriterManualBoundary(b,scope.origin,access.lease.generation,keys.toMap())
    })
    return boundary.takeIf{permission.current(access,active)}
}

private data class LocalCalendarOutboxProjection(
    val status: TripCalendarLocalOutboxStatus,
    val candidate: NativeCalendarForegroundUpdateCandidate? = null,
)

/** Separately consented exact writer scope only. Current authority checked before and after
 * the Room transaction; no permission/coordinator work under that transaction. Inbound notices,
 * uncertain pending writes and any invalid/retired/protected source hold the selected trip.
 * Return only one stable deterministic established PATCH key, never a create or a replay. */
internal fun selectNativeCalendarForegroundUpdate(db: TravelDatabase,
    permission: GoogleCalendarForegroundWritePermission,
    access: GoogleCalendarForegroundWritePermission.Access,
    manualBoundary:NativeCalendarWriterManualBoundary?=null,
    active: () -> Boolean): NativeCalendarForegroundUpdateCandidate? {
    val scope = access.scope
    if(manualBoundary!=null&&(manualBoundary.binding!=scope.binding||manualBoundary.origin!=scope.origin||
            manualBoundary.writerGeneration!=access.lease.generation))return null
    return readLocalCalendarOutboxProjection(db, scope.binding, scope.origin, true,manualBoundary) {
        permission.current(access, active)
    }.candidate
}

private fun readLocalCalendarOutboxProjection(db: TravelDatabase, binding: TripCalendarSyncBinding,
    expectedOrigin: TripGoogleForegroundOrigin, includeCandidate: Boolean,
    manualBoundary:NativeCalendarWriterManualBoundary?=null,
    stillSelected: () -> Boolean): LocalCalendarOutboxProjection {
    val unavailable = LocalCalendarOutboxProjection(TripCalendarLocalOutboxStatus.Unavailable)
    if (expectedOrigin.tripId != binding.tripUid ||
        !validTripGoogleForegroundGeneration(expectedOrigin.generation) || !stillSelected()) return unavailable
    val result = db.runInTransaction(Callable {
        scanLocalCalendarOutbox(db.travelDao(),binding,expectedOrigin,includeCandidate,manualBoundary=manualBoundary)
    })
    // Full permission validation is outside the Room transaction.
    return if (stillSelected()) result else unavailable
}

/** Caller owns exactly one Room transaction. No user callback or provider access. ownReservedRemoteId
 * is only supplied after the caller already verified its exact journal fingerprint and intent. */
private fun scanLocalCalendarOutbox(dao:TravelDao,binding:TripCalendarSyncBinding,
    expectedOrigin:TripGoogleForegroundOrigin,includeCandidate:Boolean,ownReservedRemoteId:String?=null,
    manualBoundary:NativeCalendarWriterManualBoundary?=null):LocalCalendarOutboxProjection {
    val unavailable=LocalCalendarOutboxProjection(TripCalendarLocalOutboxStatus.Unavailable)
    fun held(reason: TripCalendarLocalOutboxStatus.Reason) =
        LocalCalendarOutboxProjection(TripCalendarLocalOutboxStatus.Held(reason))
    if (expectedOrigin.tripId != binding.tripUid ||
        !validTripGoogleForegroundGeneration(expectedOrigin.generation) ||
        dao.googleForegroundOrigin(binding.tripUid) != expectedOrigin) return unavailable
    val anchor = dao.readSyncAnchor(binding.tripUid) ?: return unavailable
    if (anchor.trip.demo || anchor.trip.revision < 0) return unavailable
    if (!NativeTripCalendarProjection.standalone(dao, binding.tripUid))
        return held(TripCalendarLocalOutboxStatus.Reason.SOURCE_CHANGED)

    val checkpoint = dao.calendarInboundCheckpoint(binding.tripUid, binding.accountKey, binding.calendarId)
    if (checkpoint != null) {
        // Staged/partially staged notices are never cleared, ignored or converted into local writes.
        if (checkpoint.stagedNotices != null || checkpoint.stagedAtLocalKey != null)
            return held(TripCalendarLocalOutboxStatus.Reason.INBOUND_REVIEW)
        if (checkpoint.tripId != binding.tripUid || checkpoint.accountKey != binding.accountKey ||
            checkpoint.calendarId != binding.calendarId || checkpoint.generation <= 0L || checkpoint.generation == Long.MAX_VALUE ||
            checkpoint.cursor.isBlank() || checkpoint.cursor.length > 4096 ||
            checkpoint.cursor.any(Char::isISOControl) ||
            !Regex("[0-9a-f]{64}").matches(checkpoint.receiptKey))
            return held(TripCalendarLocalOutboxStatus.Reason.INVALID_EVIDENCE)
    }

    val known = dao.calendarInboundReceipts(binding.tripUid, binding.accountKey, binding.calendarId)
    if (known.size > 256 || known.sumOf(::inboundReceiptBytes) > 5_000_000L ||
        known.map { it.remoteId }.distinct().size != known.size ||
        known.any { !validCalendarJournalRow(binding, it) })
        return held(TripCalendarLocalOutboxStatus.Reason.INVALID_EVIDENCE)
    // A prior uncertain transmission blocks review admission across this selected trip.
    // No regeneration from a newer row; no old pending intent payload reaches the caller.
    if (known.any { it.pendingKey != null && it.remoteId != ownReservedRemoteId })
        return held(TripCalendarLocalOutboxStatus.Reason.PENDING_MUTATION)
    if (known.isEmpty()) return LocalCalendarOutboxProjection(TripCalendarLocalOutboxStatus.NoEstablishedMirrors)
    var changed = 0
    var firstCandidate: NativeCalendarForegroundUpdateCandidate? = null
    var allChangesPatchable = true
    for (saved in known) {
        if (saved.sourceMode == null ||
            dao.retiredCalendarMutationScope(retiredCalendarScope(binding.tripUid, binding.accountKey,
                binding.calendarId, saved.remoteId)) != null)
            return held(TripCalendarLocalOutboxStatus.Reason.SOURCE_CHANGED)
        val prior = try { readStoredReceipt(binding, saved) } catch (_: Exception) { null }
            ?: return held(TripCalendarLocalOutboxStatus.Reason.INVALID_EVIDENCE)
        if (TripCalendarSyncPlan.ordinaryPlanCreateRequest(binding, prior.base, "ALL") == null)
            return held(TripCalendarLocalOutboxStatus.Reason.ROW_UNAVAILABLE)
        val row = anchor.events.singleOrNull { it.id == saved.eventUid }
            ?: return held(TripCalendarLocalOutboxStatus.Reason.ROW_UNAVAILABLE)
        val projection = NativeTripCalendarProjection.read(dao, binding, anchor, row, prior, saved.sourceMode)
            ?: return held(TripCalendarLocalOutboxStatus.Reason.ROW_UNAVAILABLE)
        if (projection.mode != saved.sourceMode)
            return held(TripCalendarLocalOutboxStatus.Reason.SOURCE_CHANGED)
        if (projection.event != prior.base) {
            changed++
            if (!includeCandidate) continue
            val request = TripCalendarSyncPlan.ordinaryPlanRequest(binding, projection.event, prior, "ALL")
            if (request == null || request.method != TripCalendarHttpMethod.PATCH ||
                request.headers != mapOf("If-Match" to prior.etag)) {
                allChangesPatchable = false
            } else {
                val candidate = NativeCalendarForegroundUpdateCandidate(binding, expectedOrigin,
                    saved.eventUid, saved.remoteId, projection.mode, anchor.trip.revision,
                    projection.revisionKey, prior.etag,
                    TripSyncPersistence.digest(listOf("native-foreground-update-receipt/1",saved.receiptCells,saved.remoteEtag)),
                    checkpoint?.let { TripSyncPersistence.digest(listOf("native-foreground-update-checkpoint/1",
                        it.tripId,it.accountKey,it.calendarId,it.cursor,it.generation.toString(),it.receiptKey)) },
                    nativeCalendarLocalEventKey(dao,anchor,row,projection.mode),manualBoundary)
                // A suppressed dirty lower-ID row remains visible to local review but must
                // not shadow another newly edited eligible row. Every changed row still
                // passes the same whole-trip validity and patchability checks above.
                if ((manualBoundary==null||writerCandidateAfterManualBoundary(candidate,manualBoundary,manualBoundary.writerGeneration))&&
                    (firstCandidate == null || candidate.remoteId < firstCandidate.remoteId))
                    firstCandidate = candidate
            }
        }
    }
    return if (changed == 0) LocalCalendarOutboxProjection(TripCalendarLocalOutboxStatus.NoLocalChanges)
    else LocalCalendarOutboxProjection(TripCalendarLocalOutboxStatus.ChangesToReview(changed),
        firstCandidate.takeIf { allChangesPatchable })
}

/** Separate explicit readback review of an uncertain native PATCH after the local trip advanced.
 * The sent version is not the newer local event, and is never issued as a mutation approval. */
internal data class NativeSentPatchRecoveryReview internal constructor(
    val binding: TripCalendarSyncBinding, val origin: TripGoogleForegroundOrigin,
    val ownership: GoogleCalendarBinding, val pendingFingerprint: String,
    val sent: TripCalendarSyncEvent, val previous: TripCalendarEventReceipt,
    val sentLocalRevisionKey: String, val nativeMode: String,
    val currentRevision: Long, val currentRevisionKey: String, val checkpointKey: String?,
)

/** Separate dormant explicit readback recovery, not a mutation approval or automatic caller.
 * Receipt completion is private and reachable only after two exact GETs under fresh authority.
 * No event/local revision change, no provider writes, no retry, no new journal admission. */
internal class RoomNativeSentPatchRecoveryRuntime(private val db: TravelDatabase,
    private val coordinator: GoogleCalendarConnectionCoordinator, private val account: String,
    private val session: VueltyGoogleCalendarSession) {
    private val dao get() = db.travelDao()
    private fun <T> authorized(binding: TripCalendarSyncBinding,
        action: (GoogleCalendarBinding, TripCalendarAccess) -> T): T? =
        coordinator.withEventAuthority(account, session, binding) { owner, access ->
            db.runInTransaction(Callable { action(owner, access) })
        }

    private fun read(binding: TripCalendarSyncBinding, origin: TripGoogleForegroundOrigin, eventUid: String,
        ownership: GoogleCalendarBinding, access: TripCalendarAccess): NativeSentPatchRecoveryReview? {
        if (!access.validFor(binding.tripUid) || access.stored != binding ||
            ownership.accountKey != binding.accountKey || ownership.calendarId != binding.calendarId ||
            origin.tripId != binding.tripUid || !validTripGoogleForegroundGeneration(origin.generation) ||
            dao.googleForegroundOrigin(binding.tripUid) != origin ||
            !NativeTripCalendarProjection.standalone(dao, binding.tripUid) ||
            !Regex("[A-Za-z0-9][A-Za-z0-9_.:@-]{0,127}").matches(eventUid)) return null
        val anchor = dao.readSyncAnchor(binding.tripUid) ?: return null
        val id = stableVueltyGoogleEventId(binding.tripUid, eventUid)
        if (dao.retiredCalendarMutationScope(retiredCalendarScope(binding.tripUid, binding.accountKey,
                binding.calendarId, id)) != null) return null
        val saved = dao.calendarMutationJournal(binding.tripUid, binding.accountKey, binding.calendarId, id)
            ?: return null
        if (saved.eventUid != eventUid || !validCalendarJournalRow(binding, saved)) return null
        val mode = saved.sourceMode?.takeIf(::validNativeCalendarMode) ?: return null
        val key = saved.pendingKey ?: return null
        val cells = saved.pendingPlanIntent ?: return null
        val pending = try { readPendingPlan(binding, cells) } catch (_: Exception) { return null }
        val prior = try { readStoredReceipt(binding, saved) } catch (_: Exception) { null } ?: return null
        // Only an already established, explicit native ordinary PLAN PATCH; never an ambiguous POST.
        val desired = TripCalendarSyncPlan.ordinaryPlanRequest(binding, pending.event, prior, pending.selectedScenario)
            ?: return null
        if (pending.selectedScenario != "ALL" || desired.method != TripCalendarHttpMethod.PATCH ||
            desired.headers != mapOf("If-Match" to prior.etag) || pending.event.eventUid != eventUid ||
            anchor.trip.revision <= pending.event.revision || anchor.trip.revision == Long.MAX_VALUE) return null
        val current = anchor.events.singleOrNull { it.id == eventUid } ?: return null
        // No base substitution: validate the latest actual row independently, including timing,
        // protection and exact native origin, even if it reverted to the old prior projection.
        val projection = NativeTripCalendarProjection.read(dao, binding, anchor, current, null, mode) ?: return null
        if (projection.mode != mode || projection.event.revision != anchor.trip.revision) return null

        val checkpoint = dao.calendarInboundCheckpoint(binding.tripUid, binding.accountKey, binding.calendarId)
        if (checkpoint != null && (checkpoint.tripId != binding.tripUid || checkpoint.accountKey != binding.accountKey ||
            checkpoint.calendarId != binding.calendarId || checkpoint.generation <= 0L ||
            checkpoint.generation == Long.MAX_VALUE || checkpoint.cursor.isBlank() || checkpoint.cursor.length > 4096 ||
            checkpoint.cursor.any(Char::isISOControl) || !Regex("[0-9a-f]{64}").matches(checkpoint.receiptKey) ||
            checkpoint.stagedNotices != null || checkpoint.stagedAtLocalKey != null)) return null
        val checkpointKey = checkpoint?.let { TripSyncPersistence.digest(listOf("native-sent-patch-checkpoint/1",
            it.tripId, it.accountKey, it.calendarId, it.cursor, it.generation.toString(), it.receiptKey)) }
        return NativeSentPatchRecoveryReview(binding, origin, ownership, key, pending.event, prior,
            pending.localRevisionKey, mode, anchor.trip.revision, projection.revisionKey, checkpointKey)
    }

    /** Explicit review is bound to the fresh selected account receipt and exact current local evidence. */
    fun review(binding: TripCalendarSyncBinding, origin: TripGoogleForegroundOrigin, eventUid: String,
        reviewedOwnership: GoogleCalendarBinding): NativeSentPatchRecoveryReview? =
        authorized(binding) { owner, access ->
            if (owner != reviewedOwnership) null else read(binding, origin, eventUid, owner, access)
        }

    /** Recompute every reservation/local/checkpoint/ownership witness. Only advance the receipt
     * to the exact sent event, NEVER the current row; a later edit stays a local difference. */
    private fun complete(review: NativeSentPatchRecoveryReview, observed: TripCalendarEventRead.Present,
        continueReview: () -> Boolean): Boolean {
        // Check first outside Room; the final in-transaction check is cancellation only.
        // continueReview must be side-effect-free and nonblocking (same contract as manual recovery).
        if (!continueReview()) return false
        return authorized(review.binding) { owner, access ->
            val binding = review.binding
            val id = stableVueltyGoogleEventId(binding.tripUid, review.sent.eventUid)
            if (read(binding, review.origin, review.sent.eventUid, owner, access) != review) return@authorized false
            val desired = TripCalendarSyncPlan.ordinaryPlanRequest(binding, review.sent, review.previous, "ALL")
                ?: return@authorized false
            val etag = observed.etag?.takeIf(::validVueltyCalendarEtag) ?: return@authorized false
            if (desired.method != TripCalendarHttpMethod.PATCH || observed.calendarId != binding.calendarId ||
                observed.eventId != id || observed.marker != id || observed.cancelled || observed.hasAttendees ||
                observed.recurring || !observed.defaultEvent || observed.projectedFields["status"] != "tentative" ||
                observed.projectedFields != desired.body - "id" || etag == review.previous.etag) return@authorized false
            val saved = dao.calendarMutationJournal(binding.tripUid, binding.accountKey, binding.calendarId, id)
                ?: return@authorized false
            val completed = saved.copy(receiptCells = receiptCells(review.sent), remoteEtag = etag,
                pendingKey = null, pendingPlanIntent = null)
            if (!validCalendarJournalRow(binding, completed) || !continueReview()) return@authorized false
            check(dao.updateCalendarMutationJournal(completed) == 1)
            true
        } ?: false
    }

    fun resolveAfterExplicitReadApproval(review: NativeSentPatchRecoveryReview, approved: Boolean,
        continueReview: () -> Boolean): TripCalendarMutationResult {
        if (!session.permitsExplicitMutation() || !approved || !continueReview()) return TripCalendarMutationResult.REVIEW
        return coordinator.withEventAuthority(account, session, review.binding) { owner, access ->
            val b = review.binding
            val sent = review.sent
            val id = stableVueltyGoogleEventId(b.tripUid, sent.eventUid)
            fun fresh() = continueReview() && owner == review.ownership &&
                this.review(b, review.origin, sent.eventUid, owner) == review
            if (!fresh()) return@withEventAuthority TripCalendarMutationResult.REVIEW
            val desired = TripCalendarSyncPlan.ordinaryPlanRequest(b, sent, review.previous, "ALL")
                ?.takeIf { it.method == TripCalendarHttpMethod.PATCH }
                ?: return@withEventAuthority TripCalendarMutationResult.REVIEW
            // Both GETs must use the exact verified selected owner and previously sent projection.
            val labels = try {
                TripCalendarCreateWire.decodeLabels(session.mirrorRead(owner, b, sent,
                    TripCalendarCreateWire.readLabels(b), ::fresh), b, owner)
            } catch (c: java.util.concurrent.CancellationException) { throw c }
              catch (_: Exception) { null } ?: return@withEventAuthority TripCalendarMutationResult.PENDING
            if (TripCalendarSyncPlan.planLabels(access, labels) != TripCalendarPlan.NoOp || !fresh())
                return@withEventAuthority TripCalendarMutationResult.PENDING
            val observed = try {
                TripCalendarCreateWire.decodeEvent(session.mirrorRead(owner, b, sent,
                    TripCalendarCreateWire.readEvent(b, id), ::fresh), b, id, desired) as? TripCalendarEventRead.Present
            } catch (c: java.util.concurrent.CancellationException) { throw c }
              catch (_: Exception) { null } ?: return@withEventAuthority TripCalendarMutationResult.PENDING
            if (!fresh()) return@withEventAuthority TripCalendarMutationResult.PENDING
            if (complete(review, observed, continueReview)) TripCalendarMutationResult.SAVED
            else TripCalendarMutationResult.PENDING
        } ?: TripCalendarMutationResult.REVIEW
    }
}
