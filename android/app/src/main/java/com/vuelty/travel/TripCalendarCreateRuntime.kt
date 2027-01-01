package com.vuelty.travel

import java.io.IOException
import java.net.URLEncoder
import java.time.OffsetDateTime
import org.json.JSONArray
import org.json.JSONObject

/** Real provider boundary for one explicitly selected, confirmed canonical event.
 * Explicit UI only; no scheduler. No PATCH, DELETE or list calls. */
internal object TripCalendarCreateWire {
    private fun segment(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
    private fun calendar(binding: TripCalendarSyncBinding) = "/calendar/v3/calendars/" + segment(binding.calendarId)
    fun readLabels(binding: TripCalendarSyncBinding) = TripCalendarRequestPlan(TripCalendarHttpMethod.GET,
        calendar(binding) + "?fields=" + segment("id,etag,labelProperties(eventLabels(id,name,backgroundColor))"))
    fun readEvent(binding: TripCalendarSyncBinding, remoteId: String) = TripCalendarRequestPlan(TripCalendarHttpMethod.GET,
        calendar(binding) + "/events/" + segment(remoteId) + "?fields=" + segment(
            "id,etag,status,summary,start,end,location,description,eventLabelId,eventType,attendees,recurrence,recurringEventId,extendedProperties(private)"))

    private fun JSONObject.string(name: String): String? = opt(name) as? String
    private fun JSONObject.objectOrNull(name: String): JSONObject? = opt(name) as? JSONObject
    private fun JSONObject.arrayAbsentOrEmpty(name: String): Boolean = !has(name) || (opt(name) as? JSONArray)?.length() == 0
    private fun JSONObject.emptyOrString(name: String): String? = if (!has(name)) "" else string(name)

    fun decodeLabels(response: GoogleCalendarResponse, binding: TripCalendarSyncBinding,
        receipt: GoogleCalendarBinding): TripCalendarLabelRead? = try {
        if (response.status != 200 || response.body.string("id") != binding.calendarId ||
            response.body.string("etag") != receipt.etag || receipt.etag?.let(::validVueltyCalendarEtag) != true) null
        else {
            val body = response.body
            val props = if (body.has("labelProperties")) body.getJSONObject("labelProperties") else JSONObject()
            val arr = if (props.has("eventLabels")) props.getJSONArray("eventLabels") else JSONArray()
            if (arr.length() > 200) null else {
                val labels = (0 until arr.length()).map { index ->
                    val item = arr.getJSONObject(index)
                    TripCalendarLabel(item.string("id") ?: throw IOException("Invalid label ID"),
                        item.emptyOrString("name") ?: throw IOException("Invalid label name"),
                        item.string("backgroundColor") ?: throw IOException("Invalid label color"))
                }
                if (labels.map { it.id }.distinct().size != labels.size) null
                else TripCalendarLabelRead(binding.calendarId, receipt.etag, labels)
            }
        }
    } catch (_: Exception) { null }

    /** A 404 is only used following the verified calendar metadata GET. Never infer absence from a list. */
    fun decodeEvent(response: GoogleCalendarResponse, binding: TripCalendarSyncBinding, remoteId: String,
        intended: TripCalendarRequestPlan): TripCalendarEventRead? {
        if (response.status == 404) return TripCalendarEventRead.Absent(binding.calendarId, remoteId)
        if (response.status != 200) return null
        val row = response.body
        val id = row.string("id") ?: return null
        val etag = row.string("etag")?.takeIf(::validVueltyCalendarEtag) ?: return null
        val status = row.string("status") ?: return null
        val properties = row.objectOrNull("extendedProperties")?.objectOrNull("private") ?: return null
        val marker = properties.string("vueltyEvent")
        val privateFields = mutableMapOf<String, String>()
        for (key in properties.keys()) privateFields[key] = properties.string(key) ?: return null
        fun endpoint(name: String): Map<String, String>? {
            val point = row.objectOrNull(name) ?: return null
            if (point.has("date")) return null
            val actual = point.string("dateTime") ?: return null
            val zone = point.string("timeZone") ?: return null
            val wanted = intended.body[name] as? Map<*, *> ?: return null
            val wantedTime = wanted["dateTime"] as? String ?: return null
            val wantedZone = wanted["timeZone"] as? String ?: return null
            val sameTime = runCatching { OffsetDateTime.parse(actual).toInstant() == OffsetDateTime.parse(wantedTime).toInstant() }.getOrDefault(false)
            return mapOf("dateTime" to if (sameTime && zone == wantedZone) wantedTime else actual, "timeZone" to zone)
        }
        val fields = mapOf("summary" to (row.string("summary") ?: return null),
            "start" to (endpoint("start") ?: return null), "end" to (endpoint("end") ?: return null),
            "location" to (row.emptyOrString("location") ?: return null),
            "description" to (row.emptyOrString("description") ?: return null),
            "eventLabelId" to (row.string("eventLabelId") ?: return null),
            "status" to status, "extendedProperties" to mapOf("private" to privateFields))
        val defaultEvent = !row.has("eventType") || row.string("eventType") == "default"
        val recurring = !row.arrayAbsentOrEmpty("recurrence") || row.has("recurringEventId")
        return TripCalendarEventRead.Present(binding.calendarId, id, etag, marker, status == "cancelled",
            !row.arrayAbsentOrEmpty("attendees"), recurring, defaultEvent, fields)
    }

    fun reply(response: GoogleCalendarResponse): TripCalendarMutationReply = TripCalendarMutationReply(response.status,
        response.body.string("id"), response.body.string("etag"),
        response.body.objectOrNull("extendedProperties")?.objectOrNull("private")?.string("vueltyEvent"))
}

/** Use from IO only: coordinator/session ownership is held through the one event operation;
 * database transactions are short and never span a provider call. */
internal class RoomTripCalendarCreateRuntime(private val db: TravelDatabase,
    private val coordinator: GoogleCalendarConnectionCoordinator, private val account: String,
    private val session: VueltyGoogleCalendarSession) {
    fun reviewChoices(binding: TripCalendarSyncBinding, workspaceRevision: Long, receipt: GoogleCalendarBinding): TripCalendarCreateChoices =
        RoomTripCalendarMutationStore(db,coordinator,account,session).reviewCreateChoices(binding,workspaceRevision,receipt)

    fun createAfterApproval(approval: TripCalendarCreateApproval,continueReview:()->Boolean={true}): TripCalendarMutationResult =
        if(!session.permitsExplicitMutation())TripCalendarMutationResult.REVIEW
        else if(approval.recoveryKey!=null)RoomTripCalendarPlanRuntime(db,coordinator,account,session).recoverAfterApproval(approval,continueReview)
        else if(approval.event.status=="PLAN")RoomTripCalendarPlanRuntime(db,coordinator,account,session).saveAfterApproval(approval,continueReview)
        else coordinator.withEventAuthority(account, session, approval.binding) { receipt, access ->
            if (receipt != approval.ownership) return@withEventAuthority TripCalendarMutationResult.REVIEW
            val binding=approval.binding
            val exactApproved=approval.event
            val remoteId = stableVueltyGoogleEventId(binding.tripUid, exactApproved.eventUid)
            val store = RoomTripCalendarMutationStore(db, coordinator, account, session)
            val expected = store.snapshot(binding, remoteId)
            if (expected.pending) return@withEventAuthority TripCalendarMutationResult.PENDING
            if (expected.current != exactApproved || expected.ownership != receipt || expected.access != access ||
                expected.selectedScenario == null || expected.localRevisionKey != approval.localRevisionKey ||
                expected.receipt?.base?.let { it != exactApproved } == true) return@withEventAuthority TripCalendarMutationResult.REVIEW
            val intended = TripCalendarSyncPlan.confirmedMirrorCreateRequest(binding, exactApproved)
                ?: return@withEventAuthority TripCalendarMutationResult.REVIEW
            val labels = try { TripCalendarCreateWire.decodeLabels(session.mirrorRead(receipt, binding,
                exactApproved, TripCalendarCreateWire.readLabels(binding)), binding, receipt) }
                catch (_: IOException) { null } ?: return@withEventAuthority TripCalendarMutationResult.REVIEW
            if (TripCalendarSyncPlan.planLabels(access,labels) != TripCalendarPlan.NoOp) return@withEventAuthority TripCalendarMutationResult.REVIEW
            val get = TripCalendarCreateWire.readEvent(binding, remoteId)
            val observed = try { TripCalendarCreateWire.decodeEvent(session.mirrorRead(receipt, binding,
                exactApproved, get), binding, remoteId, intended) }
                catch (_: IOException) { null } ?: return@withEventAuthority TripCalendarMutationResult.REVIEW
            val prior = expected.receipt
            val decision = TripCalendarMergeDecision(exactApproved, prior?.etag, protectedApproved = true, baseEvent = prior?.base)
            val port = object : TripCalendarMutationPort {
                override fun exchange(intent: TripCalendarMutationIntent): TripCalendarMutationReply {
                    if (intent.request != intended || !store.confirmReservedForWire(intent, expected)) throw IOException("Reservation changed")
                    return TripCalendarCreateWire.reply(session.mirrorInsert(coordinator,account,intent,expected,store))
                }
                override fun readExact(intent: TripCalendarMutationIntent, request: TripCalendarRequestPlan,
                    maxResponseBytes: Int): TripCalendarEventRead? {
                    if (request != get || maxResponseBytes != 1_048_576 || !store.confirmReservedForWire(intent, expected)) return null
                    return TripCalendarCreateWire.decodeEvent(session.mirrorRead(receipt, binding, exactApproved, get),
                        binding, remoteId, intended)
                }
            }
            TripCalendarReceiptMutation.apply(receipt, receipt, access, expected.selectedScenario, exactApproved,
                exactApproved, decision, observed, labels, store, port, requiredSnapshot=expected)
        } ?: TripCalendarMutationResult.REVIEW
}
