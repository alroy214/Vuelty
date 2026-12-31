package com.vuelty.travel

import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.net.ssl.HttpsURLConnection
import org.json.JSONObject

internal const val VUELTY_GOOGLE_CALENDAR_SCOPE = "https://www.googleapis.com/auth/calendar.app.created"

internal enum class GoogleCalendarMethod { GET, POST, PATCH }
internal data class GoogleCalendarRequest(
    val method: GoogleCalendarMethod,
    val uri: URI,
    val body: JSONObject? = null,
    val freshMirror: Boolean = false,
    val deadlineNanos: Long? = null,
    val ifMatch:String? = null,
)
internal data class GoogleCalendarResponse(val status: Int, val body: JSONObject = JSONObject())
internal fun interface GoogleCalendarTransport {
    fun exchange(request: GoogleCalendarRequest, accessToken: String): GoogleCalendarResponse
}

internal class GoogleCalendarFailure(val status: Int) : IOException("Google Calendar HTTP $status")

/** Provider foundation for #20. Call from IO only; no account discovery, token storage or background work. */
internal class VueltyGoogleCalendarSession private constructor(
    private var accessToken: String?,
    private val transport: GoogleCalendarTransport,
    private val continueAccess: () -> Boolean = { true },
    private val foregroundReadOnly: Boolean = false,
    private val writer: ForegroundCalendarWriteAuthority? = null,
) {
    /** A separate automatically retained read session must never become manual mutation authority. */
    internal fun permitsExplicitMutation():Boolean = !foregroundReadOnly && writer==null
    internal fun foregroundCandidate():NativeCalendarForegroundUpdateCandidate? = writer?.candidate
    internal fun foregroundTransactionWitness():Boolean = writer?.transactionWitness()==true
    // The proof is minted only from actual transport replies inside this private session. This
    // consumer is lock-free and only accepts the same exact store, intent, snapshot and receipt.
    internal fun consumeForegroundReadbackProof(store:RoomTripCalendarMutationStore,intent:TripCalendarMutationIntent,
        expected:TripCalendarMutationSnapshot,receipt:TripCalendarEventReceipt):Boolean =
        writer?.consumeReadback(store,intent,expected,receipt)==true
    // Only an actual calendars.insert response from this session can establish the destination.
    private var calendarId: String? = null
    private var creationAttempted = false
    private var cursor: String? = null
    private var verifiedReceiptEtag: String? = null
    private var eventAuthorityReceipt: GoogleCalendarBinding? = null

    @Synchronized
    fun createCalendarAfterApproval(approved: Boolean): String = createCalendar(approved, null)

    /** First release calendar creation includes the six app category labels in the same approved POST. */
    @Synchronized
    internal fun createCalendarWithCategoryLabelsAfterApproval(approved: Boolean): String =
        createCalendar(approved, TripCalendarSyncPlan.calendarCategoryLabels())

    private fun createCalendar(approved: Boolean, labels: List<TripCalendarLabel>?): String {
        check(permitsExplicitMutation()) { "Foreground Calendar session is read-only" }
        check(approved) { "Calendar creation needs approval" }
        calendarId?.let { return it }
        check(!creationAttempted) { "Calendar creation outcome is uncertain; do not retry automatically" }
        check(accessToken != null) { "Disconnected" }
        creationAttempted = true
        val body = JSONObject().put("summary", "Vuelty")
        labels?.let { palette ->
            body.put("labelProperties", JSONObject().put("eventLabels", org.json.JSONArray(palette.map { JSONObject(it.json()) })))
        }
        val calendar = call(GoogleCalendarMethod.POST, "/calendars?fields=id", body, freshMirror = labels != null).ok()
        val created = calendar.optString("id").takeIf(::validVueltyCalendarId)
            ?: throw IOException("No secondary calendar returned")
        calendarId = created
        return created
    }

    @Synchronized
    internal fun reconnectAfterApproval(id: String, approved: Boolean) {
        check(approved) { "Calendar reconnection needs approval" }
        require(validVueltyCalendarId(id))
        check(calendarId == null)
        val read = call(GoogleCalendarMethod.GET, "/calendars/${googleSegment(id)}?fields=id").ok()
        if (read.optString("id") != id) throw IOException("Unexpected calendar identity")
        calendarId = id
    }

    /** Release receipt path: GET only the exact locally bound secondary calendar. */
    @Synchronized
    internal fun verifyCalendarReceiptAfterApproval(id: String, approved: Boolean): String {
        check(approved) { "Calendar verification needs approval" }
        require(validVueltyCalendarId(id))
        check(calendarId == null || calendarId == id) { "Unexpected existing destination" }
        val read = call(GoogleCalendarMethod.GET, "/calendars/${googleSegment(id)}?fields=id,etag").ok()
        if (read.opt("id") != id) throw IOException("Unexpected calendar identity")
        val etag = (read.opt("etag") as? String)?.takeIf(::validVueltyCalendarEtag)
            ?: throw IOException("Missing or invalid calendar ETag")
        calendarId = id
        verifiedReceiptEtag = etag
        eventAuthorityReceipt = null
        return etag
    }

    @Synchronized
    internal fun recordEventAuthorityReceipt(receipt:GoogleCalendarBinding) {
        check(accessToken!=null && calendarId==receipt.calendarId && receipt.verifiedAtEpochMillis!=null &&
            verifiedReceiptEtag==receipt.etag && receipt.etag?.let(::validVueltyCalendarEtag)==true)
        eventAuthorityReceipt=receipt
    }

    @Synchronized
    internal fun <T> withEventAuthorityReceipt(receipt:GoogleCalendarBinding, action:()->T):T? =
        if(accessToken!=null && continueAccess() && calendarId==receipt.calendarId && eventAuthorityReceipt==receipt)action() else null

    private fun requireMirrorAuthority(receipt: GoogleCalendarBinding, binding: TripCalendarSyncBinding,
        event: TripCalendarSyncEvent) {
        if (accessToken == null || eventAuthorityReceipt != receipt || calendarId != binding.calendarId ||
            receipt.accountKey != binding.accountKey || receipt.calendarId != binding.calendarId ||
            binding.tripUid != event.tripUid) throw IOException("Calendar authority changed")
    }

    /** Read only bound calendar metadata or the exact selected deterministic event. */
    @Synchronized
    internal fun mirrorRead(receipt: GoogleCalendarBinding, binding: TripCalendarSyncBinding,
        event: TripCalendarSyncEvent, request: TripCalendarRequestPlan,continueReview:()->Boolean={true}): GoogleCalendarResponse {
        requireMirrorAuthority(receipt, binding, event)
        val remoteId = stableVueltyGoogleEventId(binding.tripUid, event.eventUid)
        if (request != TripCalendarCreateWire.readLabels(binding) && request != TripCalendarCreateWire.readEvent(binding, remoteId))
            throw IOException("Unsupported calendar mirror read")
        if(!continueReview())throw IOException("Calendar review stopped")
        return exchangeRemembered(GoogleCalendarRequest(GoogleCalendarMethod.GET,
            URI.create("https://www.googleapis.com" + request.path), freshMirror = true), checkNotNull(accessToken))
    }

    /** Lock coordinator before session, verify the actual durable reservation inside the only new write entry. */
    internal fun mirrorInsert(coordinator: GoogleCalendarConnectionCoordinator, account: String,
        intent: TripCalendarMutationIntent, expected: TripCalendarMutationSnapshot,
        store: RoomTripCalendarMutationStore): GoogleCalendarResponse =
        coordinator.withEventAuthority(account, this, intent.binding) { receipt,access ->
            if (!permitsExplicitMutation()) throw IOException("Foreground Calendar session is read-only")
            requireMirrorAuthority(receipt,intent.binding,intent.event)
            if (receipt != intent.ownership || access != intent.access || intent.previous != null ||
                !TripCalendarSyncPlan.isExactConfirmedMirrorCreate(intent.binding,intent.event,intent.request) ||
                !store.confirmReservedForWire(intent,expected)) throw IOException("Reservation changed")
            exchangeRemembered(GoogleCalendarRequest(GoogleCalendarMethod.POST,
                URI.create("https://www.googleapis.com" + intent.request.path),JSONObject(intent.request.body),freshMirror = true),
                checkNotNull(accessToken))
        } ?: throw IOException("Calendar authority changed")



    /** Single exact explicitly approved ordinary PLAN POST/PATCH. No other write entry or scope. */
    internal fun planWrite(coordinator:GoogleCalendarConnectionCoordinator,account:String,
        intent:TripCalendarMutationIntent,expected:TripCalendarMutationSnapshot,
        store:RoomTripCalendarMutationStore,continueReview:()->Boolean):GoogleCalendarResponse =
        coordinator.withEventAuthority(account,this,intent.binding){receipt,access->
            if(writer==null&&!permitsExplicitMutation())
                throw IOException("Foreground Calendar session is read-only")
            if(writer!=null&&!writer.allows(intent,expected))
                throw IOException("Calendar mutation not authorized")
            requireMirrorAuthority(receipt,intent.binding,intent.event)
            if(receipt!=intent.ownership||access!=intent.access||
                TripCalendarSyncPlan.ordinaryPlanRequest(intent.binding,intent.event,intent.previous,intent.selectedScenario)!=intent.request||
                !store.confirmReservedForWire(intent,expected))throw IOException("Reservation changed")
            val method=when(intent.request.method){
                TripCalendarHttpMethod.POST->GoogleCalendarMethod.POST
                TripCalendarHttpMethod.PATCH->GoogleCalendarMethod.PATCH
                else->throw IOException("Unsupported plan mutation")
            }
            if(!continueReview())throw IOException("Calendar review stopped")
            val request=GoogleCalendarRequest(method,URI.create("https://www.googleapis.com"+intent.request.path),
                JSONObject(intent.request.body),freshMirror=true,ifMatch=intent.request.headers["If-Match"])
            val token=checkNotNull(accessToken)
            if(writer==null)exchangeRemembered(request,token)
            else {
                if(!store.claimFreshWriterReservation(intent,expected)||!writer.claimWire(intent,expected))
                    throw IOException("Foreground write already consumed or not reserved")
                if(!writer.allowsWire(request)||!continueAccess())
                    throw IOException("Foreground Calendar authority changed")
                // Last slow step is the exact Room revalidation. Its authorized wrapper checks
                // full consent before opening Room. Only a lock-free revocation witness follows;
                // no permission/DAO/keystore lookup can advance the local source before dispatch.
                if(!store.confirmReservedForWire(intent,expected)||!writer.transactionWitness())
                    throw IOException("Reservation changed")
                transport.exchange(request,token).also {
                    if(!continueAccess())throw IOException("Connection no longer remembered")
                    writer.recordPatchReply(store,intent,expected,it)
                }
            }
        }?:throw IOException("Calendar authority changed")

    /** Only exact receipt-bound, metadata-only list GET. The lease CAS and account are checked immediately before wire. */
    internal fun inboundList(coordinator:GoogleCalendarConnectionCoordinator,account:String,journal:RoomTripCalendarInboundJournal,
        lease:TripCalendarInboundLease,revision:Long,syncToken:String?,pageToken:String?,deadlineNanos:Long,continueReview:()->Boolean):GoogleCalendarResponse =
        coordinator.withEventAuthority(account,this,lease.binding){receipt,access->
            if(receipt!=lease.ownership||access!=lease.access||journal.readLeaseReceipts(lease,revision)==null)
                throw IOException("Calendar review changed")
            val plan=(TripCalendarSyncPlan.listChanges(access,syncToken,pageToken) as? TripCalendarPlan.Request)?.request
                ?:throw IOException("Invalid list request")
            if(plan.method!=TripCalendarHttpMethod.GET||plan.body.isNotEmpty()||plan.headers.isNotEmpty())
                throw IOException("Invalid list request")
            if(!continueReview())throw IOException("Calendar review stopped")
            exchangeRemembered(GoogleCalendarRequest(GoogleCalendarMethod.GET,
                URI.create("https://www.googleapis.com"+plan.path),freshMirror=true,deadlineNanos=deadlineNanos),checkNotNull(accessToken))
        }?:throw IOException("Calendar authority changed")

    /** Only an actually established receipt ID, with a newer strong list version, can be read in detail. */
    internal fun inboundReadEvent(coordinator:GoogleCalendarConnectionCoordinator,account:String,journal:RoomTripCalendarInboundJournal,
        lease:TripCalendarInboundLease,revision:Long,remoteId:String,observedEtag:String,deadlineNanos:Long,continueReview:()->Boolean):GoogleCalendarResponse =
        coordinator.withEventAuthority(account,this,lease.binding){receipt,access->
            if(receipt!=lease.ownership||access!=lease.access||!validVueltyCalendarEtag(observedEtag))
                throw IOException("Calendar review changed")
            val known=journal.readLeaseReceipts(lease,revision)?.get(remoteId)?:throw IOException("Event ownership changed")
            if(known.etag==observedEtag)throw IOException("Unchanged event")
            val request=TripCalendarInboundWire.readEvent(lease.binding,remoteId)
            if(!continueReview())throw IOException("Calendar review stopped")
            exchangeRemembered(GoogleCalendarRequest(GoogleCalendarMethod.GET,
                URI.create("https://www.googleapis.com"+request.path),freshMirror=true,deadlineNanos=deadlineNanos),checkNotNull(accessToken))
        }?:throw IOException("Calendar authority changed")

    @Synchronized
    internal fun resumeReviewFrom(storedCursor: String?) {
        check(accessToken != null && calendarId != null) { "No bound calendar" }
        cursor = storedCursor
    }

    @Synchronized
    internal fun verifiedCalendarId(): String? = calendarId.takeIf { accessToken != null }

    @Synchronized
    fun disconnect() {
        accessToken = null
        calendarId = null
        cursor = null
        verifiedReceiptEtag = null
        eventAuthorityReceipt = null
    }

    /**
     * Read Google changes only. Caller gets additions and tombstones for review; never edits local
     * events. Commit the cursor only after every page is validated; 410 re-lists only the cloud copy.
     */
    @Synchronized
    fun readChangesAfterApproval(
        approved: Boolean, stage: (GoogleCalendarChanges) -> Unit = {},
    ): GoogleCalendarChanges {
        check(approved) { "Read needs approval" }
        val initial = cursor
        return try {
            pages(initial)
        } catch (failure: GoogleCalendarFailure) {
            if (failure.status != 410 || initial == null) throw failure
            pages(null)
        }.also {
            // Never advance past data the caller could not safely stage for review.
            stage(it)
            cursor = it.cursor
        }
    }

    /**
     * Insert a deliberately selected local visit. No export for locked/booked entries; no attendee,
     * notes, trip title, location or invitation. A conflicting cloud edit stays untouched.
     */
    @Synchronized
    fun publishAfterApproval(approval: GoogleCalendarVisit, currentRevision: Long): GoogleCalendarPublish {
        check(permitsExplicitMutation()) { "Foreground Calendar session is read-only" }
        if (approval.revision != currentRevision) return GoogleCalendarPublish.STALE
        val directory = eventPath()
        val body = approval.json()
        val response = call(GoogleCalendarMethod.POST, "$directory?sendUpdates=none&fields=id", body)
        if (response.status != 409) {
            val inserted = response.ok()
            if (inserted.optString("id") != approval.id) throw IOException("Unexpected event identity")
            return GoogleCalendarPublish.INSERTED
        }
        val existing = call(GoogleCalendarMethod.GET, "$directory/${approval.id}" +
            "?fields=id,status,summary,start(dateTime),end(dateTime),extendedProperties(private)").ok()
        return if (approval.isSameGoogleCopy(existing)) GoogleCalendarPublish.ALREADY_PRESENT
        else GoogleCalendarPublish.CONFLICT
    }

    private fun pages(initial: String?): GoogleCalendarChanges {
        val entries = linkedMapOf<String, GoogleCalendarChange>()
        val seen = hashSetOf<String>()
        val directory = eventPath()
        var page: String? = null
        repeat(12) {
            val query = buildString {
                append("?showDeleted=true&singleEvents=false&maxResults=100")
                append("&fields=items(id,etag,status,summary,start,end,recurrence,recurringEventId,extendedProperties(private/vueltyEvent)),nextPageToken,nextSyncToken")
                if (initial != null) append("&syncToken=${googleSegment(initial)}")
                page?.let { append("&pageToken=${googleSegment(it)}") }
            }
            val body = call(GoogleCalendarMethod.GET, directory + query).ok()
            val items = body.optJSONArray("items")
            if (items != null && items.length() > 100) throw IOException("Unexpected page size")
            if (items != null) for (i in 0 until items.length()) {
                val row = items.getJSONObject(i)
                val id = row.optString("id").takeIf { it.length in 1..1024 }
                    ?: throw IOException("Missing remote event ID")
                entries[id] = GoogleCalendarChange(
                    id = id, cancelled = row.optString("status") == "cancelled",
                    etag = row.optional("etag"), title = row.optional("summary"),
                    start = row.optJSONObject("start")?.optional("dateTime"),
                    end = row.optJSONObject("end")?.optional("dateTime"),
                    recurring = (row.optJSONArray("recurrence")?.length() ?: 0) > 0 ||
                        row.optional("recurringEventId") != null,
                    vueltyMarker = row.optJSONObject("extendedProperties")?.optJSONObject("private")
                        ?.optional("vueltyEvent")?.takeIf { it == id && isVueltyGoogleLinkMarker(it) },
                )
            }
            page = body.optional("nextPageToken")
            if (page == null) {
                val next = body.optional("nextSyncToken") ?: throw IOException("Missing sync checkpoint")
                return GoogleCalendarChanges(entries.values.toList(), initial == null, next, checkNotNull(calendarId))
            }
            if (!seen.add(checkNotNull(page))) throw IOException("Repeated sync page")
        }
        throw IOException("Calendar response too large")
    }

    private fun eventPath() = "/calendars/${googleSegment(checkNotNull(calendarId) { "No Vuelty calendar" })}/events"

    private fun call(method: GoogleCalendarMethod, path: String, body: JSONObject? = null, freshMirror: Boolean = false): GoogleCalendarResponse {
        check(continueAccess()) { "Connection no longer remembered" }
        return exchangeRemembered(GoogleCalendarRequest(method, URI.create(GOOGLE_API + path), body, freshMirror),
            checkNotNull(accessToken) { "Disconnected" })
    }
    /** All direct transport entry points must pass the same remembered lease immediately before wire.
     * A disconnection after transmission leaves the existing durable mutation pending, never retried. */
    private fun exchangeRemembered(request:GoogleCalendarRequest,token:String):GoogleCalendarResponse {
        if(writer!=null){
            // PATCH cannot use this generic exchange: it has the separate final Room gate.
            if(request.method!=GoogleCalendarMethod.GET||!writer.allowsWire(request))
                throw IOException("Foreground Calendar session permits exact selected reads only")
            // Consume the PATCH acknowledgement at exact event readback admission, before
            // full permission checks or transport. Failure/cancellation cannot leave a retryable
            // proof seed; a later direct event GET is denied on this writer session.
            val finishReadback=writer.beginReadback(request)
            if(!continueAccess())throw IOException("Connection no longer remembered")
            return transport.exchange(request,token).also {
                if(!continueAccess())throw IOException("Connection no longer remembered")
                finishReadback(it)
            }
        }
        check(permitsExplicitMutation()||request.method==GoogleCalendarMethod.GET) { "Foreground Calendar session is read-only" }
        check(continueAccess()) { "Connection no longer remembered" }
        return transport.exchange(request,token).also { check(continueAccess()) }
    }

    companion object {
        fun fromGoogleConsent(result: Set<String>, token: String, transport: GoogleCalendarTransport = GoogleCalendarHttps):
            VueltyGoogleCalendarSession {
            require(result == setOf(VUELTY_GOOGLE_CALENDAR_SCOPE)) { "Expected only the Vuelty calendar scope" }
            require(token.isNotBlank() && token.length <= 4096 && token.none { it.isWhitespace() || it.isISOControl() })
            return VueltyGoogleCalendarSession(token, transport)
        }
        internal fun fromRetainedConsent(result:Set<String>,token:String,continueAccess:()->Boolean,
            transport:GoogleCalendarTransport=GoogleCalendarHttps):VueltyGoogleCalendarSession {
            require(result==setOf(VUELTY_GOOGLE_CALENDAR_SCOPE))
            require(token.isNotBlank()&&token.length<=4096&&token.none{it.isWhitespace()||it.isISOControl()})
            check(continueAccess())
            return VueltyGoogleCalendarSession(token,transport,continueAccess)
        }
        /** Automatic foreground authorization uses this factory only. Manual retained dialog
         * remains a separate explicitly approved session; no wider Google grant is requested. */
        internal fun fromForegroundReadConsent(result:Set<String>,token:String,continueAccess:()->Boolean,
            transport:GoogleCalendarTransport=GoogleCalendarHttps):VueltyGoogleCalendarSession {
            require(result==setOf(VUELTY_GOOGLE_CALENDAR_SCOPE))
            require(token.isNotBlank()&&token.length<=4096&&token.none{it.isWhitespace()||it.isISOControl()})
            check(continueAccess())
            return VueltyGoogleCalendarSession(token,transport,continueAccess,foregroundReadOnly=true)
        }

        /** Existing exact Calendar OAuth scope only. No account picker, broader scope, new route,
         * or general manual authority. Candidate is derived locally from an admitted writer lease. */
        internal fun fromForegroundWriterConsent(result:Set<String>,token:String,
            permission:GoogleCalendarForegroundWritePermission,
            access:GoogleCalendarForegroundWritePermission.Access,
            candidate:NativeCalendarForegroundUpdateCandidate,active:()->Boolean,
            transport:GoogleCalendarTransport=GoogleCalendarHttps):VueltyGoogleCalendarSession {
            require(result==setOf(VUELTY_GOOGLE_CALENDAR_SCOPE))
            require(token.isNotBlank()&&token.length<=4096&&token.none{it.isWhitespace()||it.isISOControl()})
            val authority=ForegroundCalendarWriteAuthority(permission,access,candidate,active)
            check(authority.current())
            return VueltyGoogleCalendarSession(token,transport,authority::current,writer=authority)
        }

    }
}

/** Exact local candidate and already granted writer Access. All full checks are outside Room. */
private class ForegroundCalendarWriteAuthority(
    private val permission:GoogleCalendarForegroundWritePermission,
    private val access:GoogleCalendarForegroundWritePermission.Access,
    val candidate:NativeCalendarForegroundUpdateCandidate,
    private val active:()->Boolean,
) {
    init {
        require(candidate.binding==access.scope.binding&&candidate.origin==access.scope.origin&&
            candidate.remoteId==stableVueltyGoogleEventId(candidate.binding.tripUid,candidate.eventUid)&&
            validNativeCalendarMode(candidate.sourceMode)&&validVueltyCalendarEtag(candidate.priorEtag)&&
            candidate.manualBoundary?.let{writerCandidateAfterManualBoundary(candidate,it,access.lease.generation)}!=false)
    }
    fun current()=permission.current(access,active)
    fun transactionWitness()=permission.transactionWitness(access,active)
    private val wireClaimed=java.util.concurrent.atomic.AtomicBoolean(false)
    /** A session can consume one PATCH only, after the mutation store independently consumes
     * its exact fresh reservation witness. Never authorize a restarted pending intent. */
    fun claimWire(intent:TripCalendarMutationIntent,expected:TripCalendarMutationSnapshot):Boolean =
        allows(intent,expected)&&wireClaimed.compareAndSet(false,true)
    private data class PatchAck(val store:RoomTripCalendarMutationStore,val intent:TripCalendarMutationIntent,
        val expected:TripCalendarMutationSnapshot,val tag:String)
    private data class ReadbackProof(val ack:PatchAck,val receipt:TripCalendarEventReceipt)
    private val acknowledged=java.util.concurrent.atomic.AtomicReference<PatchAck?>(null)
    private val proved=java.util.concurrent.atomic.AtomicReference<ReadbackProof?>(null)
    /** Only called by the actual one-shot PATCH exchange, after successful return and current scope. */
    fun recordPatchReply(store:RoomTripCalendarMutationStore,intent:TripCalendarMutationIntent,
        expected:TripCalendarMutationSnapshot,response:GoogleCalendarResponse) {
        val reply=TripCalendarCreateWire.reply(response)
        val tag=reply.etag?.takeIf(::validVueltyCalendarEtag)?:return
        if(reply.status !in 200..299||reply.eventId!=candidate.remoteId||reply.marker!=candidate.remoteId||
            tag==candidate.priorEtag)return
        acknowledged.compareAndSet(null,PatchAck(store,intent,expected,tag))
    }
    /** Admit the one exact post-PATCH event GET. Transfer the ACK before any slow checks or
     * wire call. Success alone can invoke the private completion; a failed/malformed read,
     * revoked scope or lost PATCH reply leaves no ACK to mint proof on another attempt.
     * Earlier exact prewrite GET and non-event metadata GETs never create proof. */
    fun beginReadback(request:GoogleCalendarRequest):(GoogleCalendarResponse)->Unit {
        val exact=URI.create("https://www.googleapis.com"+
            TripCalendarCreateWire.readEvent(candidate.binding,candidate.remoteId).path)
        if(request.method!=GoogleCalendarMethod.GET||request.uri!=exact||!wireClaimed.get())return {}
        val ack=acknowledged.getAndSet(null)?:throw IOException("Foreground readback already consumed or not acknowledged")
        return {response->recordReadback(ack,response)}
    }
    private fun recordReadback(ack:PatchAck,response:GoogleCalendarResponse) {
        val intent=ack.intent
        val read=TripCalendarCreateWire.decodeEvent(response,intent.binding,intent.remoteId,intent.request)
            as? TripCalendarEventRead.Present?:return
        if(read.calendarId!=intent.binding.calendarId||read.eventId!=intent.remoteId||read.marker!=intent.remoteId||
            read.cancelled||read.hasAttendees||read.recurring||!read.defaultEvent||
            read.projectedFields["status"]!="tentative"||read.projectedFields!=intent.request.body-"id"||
            read.etag!=ack.tag)return
        proved.compareAndSet(null,ReadbackProof(ack,TripCalendarEventReceipt(intent.binding,intent.event,intent.remoteId,ack.tag)))
    }
    fun consumeReadback(store:RoomTripCalendarMutationStore,intent:TripCalendarMutationIntent,
        expected:TripCalendarMutationSnapshot,receipt:TripCalendarEventReceipt):Boolean {
        val proof=proved.get()?:return false
        return proof.ack.store===store&&proof.ack.intent==intent&&proof.ack.expected==expected&&
            proof.receipt==receipt&&proved.compareAndSet(proof,null)
    }
    fun allows(intent:TripCalendarMutationIntent,expected:TripCalendarMutationSnapshot):Boolean =
        intent.binding==candidate.binding&&intent.event.eventUid==candidate.eventUid&&
            intent.remoteId==candidate.remoteId&&intent.event.status=="PLAN"&&intent.selectedScenario=="ALL"&&
            expected.sourceMode==candidate.sourceMode&&expected.localRevisionKey==candidate.localRevisionKey&&
            intent.previous?.etag==candidate.priorEtag&&intent.request.method==TripCalendarHttpMethod.PATCH&&
            intent.request.headers==mapOf("If-Match" to candidate.priorEtag)&&current()
    fun allowsWire(request:GoogleCalendarRequest):Boolean {
        val host="https://www.googleapis.com"
        val calendar="/calendar/v3/calendars/"+googleSegment(candidate.binding.calendarId)
        return when(request.method){
            GoogleCalendarMethod.GET -> request.body==null&&request.ifMatch==null&&
                request.uri in setOf(URI.create(host+calendar+"?fields=id,etag"),
                    URI.create(host+TripCalendarCreateWire.readLabels(candidate.binding).path),
                    URI.create(host+TripCalendarCreateWire.readEvent(candidate.binding,candidate.remoteId).path))
            GoogleCalendarMethod.PATCH -> wireClaimed.get()&&request.freshMirror&&request.ifMatch==candidate.priorEtag&&
                request.uri==URI.create(host+calendar+"/events/"+googleSegment(candidate.remoteId)+
                    "?eventLabelVersion=1&sendUpdates=none")
            else -> false
        }
    }
}

internal data class GoogleCalendarChange(
    val id: String, val cancelled: Boolean, val etag: String?, val title: String?, val start: String?, val end: String?,
    val recurring: Boolean = false,
    val vueltyMarker: String? = null,
)
internal data class GoogleCalendarChanges(
    val entries: List<GoogleCalendarChange>, val fullSnapshot: Boolean, internal val cursor: String,
    internal val sourceCalendarId: String? = null,
)
internal enum class GoogleCalendarPublish { INSERTED, ALREADY_PRESENT, CONFLICT, STALE }

internal class GoogleCalendarVisit private constructor(
    val id: String, val revision: Long, private val title: String,
    private val start: OffsetDateTime, private val end: OffsetDateTime, private val zone: ZoneId,
) {
    internal fun matchesApprovedVisit(other: GoogleCalendarVisit): Boolean =
        id == other.id && revision == other.revision && title == other.title &&
            start == other.start && end == other.end && zone == other.zone

    internal fun json() = JSONObject()
        .put("id", id)
        .put("summary", title)
        .put("start", JSONObject().put("dateTime", GOOGLE_TIME.format(start)).put("timeZone", zone.id))
        .put("end", JSONObject().put("dateTime", GOOGLE_TIME.format(end)).put("timeZone", zone.id))
        .put("extendedProperties", JSONObject().put("private", JSONObject().put("vueltyEvent", id)))

    internal fun isSameGoogleCopy(row: JSONObject): Boolean =
        row.optString("id") == id && row.optString("status") != "cancelled" && row.optString("summary") == title &&
            row.optJSONObject("extendedProperties")?.optJSONObject("private")?.optString("vueltyEvent") == id &&
            row.optJSONObject("start").instant() == start.toInstant() && row.optJSONObject("end").instant() == end.toInstant()

    companion object {
        fun approved(
            event: EventRow, exactCalendarRevision: Long, confirmedZone: ZoneId?, selected: Boolean,
        ): GoogleCalendarVisit? {
            if (!selected || exactCalendarRevision < 0 || confirmedZone == null || event.locked ||
                event.travelTiming != null || event.category != Category.SIGHTSEEING.name || event.title.isBlank() || event.title.length > 240 ||
                event.tripId.isBlank() || event.id.isBlank() || event.id.startsWith(GOOGLE_INBOUND_ID_PREFIX) || event.end == null) return null
            val start = toOffset(event.date, event.start, confirmedZone) ?: return null
            val end = toOffset(event.date, event.end, confirmedZone) ?: return null
            if (end <= start) return null
            return GoogleCalendarVisit(stableVueltyGoogleEventId(event.tripId, event.id), exactCalendarRevision,
                event.title, start, end, confirmedZone)
        }
    }
}

internal fun isVueltyGoogleLinkMarker(id: String): Boolean =
    id.length == 67 && id.startsWith("ca1") && id.drop(3).all { it in '0'..'9' || it in 'a'..'f' }

internal fun stableVueltyGoogleEventId(tripId: String, eventId: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
        .digest("${tripId.length}:$tripId$eventId".toByteArray(Charsets.UTF_8))
    // Hex is contained in Google's base32hex alphabet. Do not export the local IDs themselves.
    return "ca1" + digest.joinToString("") { "%02x".format(it.toInt() and 255) }
}

private fun toOffset(date: String, time: String, zone: ZoneId): OffsetDateTime? {
    val local = runCatching { LocalDateTime.parse("${date}T$time") }.getOrNull() ?: return null
    val offset = zone.rules.getValidOffsets(local).singleOrNull() ?: return null
    return OffsetDateTime.of(local, offset)
}

private fun JSONObject?.instant() = this?.optional("dateTime")?.let {
    runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull()
}
private fun JSONObject.optional(field: String) = optString(field, "").takeIf { it.isNotBlank() && it != "null" }
internal fun validVueltyCalendarId(id: String): Boolean =
    id.length in 1..300 && id != "primary" && id.all { it.isLetterOrDigit() || it in "_.@-" } &&
        id.endsWith("@group.calendar.google.com")

internal fun validVueltyCalendarEtag(etag: String): Boolean =
    etag.length in 2..256 && etag.first() == '"' && etag.last() == '"' &&
        etag.substring(1, etag.lastIndex).all { it.code == 0x21 || it.code in 0x23..0x7e }

private fun googleSegment(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
private fun GoogleCalendarResponse.ok(): JSONObject {
    if (status !in 200..299) throw GoogleCalendarFailure(status)
    return body
}

private val GOOGLE_TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ssXXX", java.util.Locale.ROOT)
private const val GOOGLE_API = "https://www.googleapis.com/calendar/v3"
private object GoogleCalendarHttps : GoogleCalendarTransport {
    override fun exchange(request: GoogleCalendarRequest, accessToken: String): GoogleCalendarResponse {
        val uri = request.uri
        require(uri.scheme == "https" && uri.rawAuthority == "www.googleapis.com" &&
            uri.rawPath.startsWith("/calendar/v3/calendars") && uri.fragment == null)
        if(request.method==GoogleCalendarMethod.PATCH){
            require(request.freshMirror&&request.body!=null&&!request.body.has("id")&&
                request.ifMatch?.let(::validVueltyCalendarEtag)==true&&
                Regex("/calendar/v3/calendars/[^/]+/events/ca1[0-9a-f]{64}").matches(uri.rawPath)&&
                uri.rawQuery=="eventLabelVersion=1&sendUpdates=none")
        }else require(request.ifMatch==null)
        val deadline=request.deadlineNanos
        require(deadline==null||request.method==GoogleCalendarMethod.GET&&request.freshMirror&&request.body==null)
        fun timeout():Int {
            val remaining=deadline?.let { it-System.nanoTime() }
            if(remaining!=null&&remaining<=0L)throw IOException("Calendar review timed out")
            return if(remaining==null)8_000 else minOf(8_000L,maxOf(1L,remaining/1_000_000L)).toInt()
        }
        val connection = uri.toURL().openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = timeout()
            connection.readTimeout = timeout()
            connection.requestMethod = request.method.name
            if (request.freshMirror) {
                connection.useCaches = false
                connection.setRequestProperty("Cache-Control", "no-cache")
            }
            connection.setRequestProperty("Authorization", "Bearer $accessToken")
            request.ifMatch?.let{connection.setRequestProperty("If-Match",it)}
            request.body?.let {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                val bytes = it.toString().toByteArray(Charsets.UTF_8)
                if (request.freshMirror) connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { out -> out.write(bytes) }
            }
            val status = connection.responseCode
            timeout()
            if (status !in 200..299) return GoogleCalendarResponse(status)
            val payload = connection.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8_192)
                while (true) {
                    timeout()
                    val count = input.read(buffer)
                    timeout()
                    if (count < 0) break
                    if (out.size() + count > 1_048_576) throw IOException("Calendar response too large")
                    out.write(buffer, 0, count)
                }
                out.toString("UTF-8")
            }
            val body = try { if (payload.isBlank()) JSONObject() else JSONObject(payload) }
                catch (failure: org.json.JSONException) {
                    if (request.freshMirror) throw IOException("Invalid calendar response", failure)
                    throw failure
                }
            return GoogleCalendarResponse(status, body)
        } finally {
            connection.disconnect()
        }
    }
}
