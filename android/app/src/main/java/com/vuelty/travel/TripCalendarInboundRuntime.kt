package com.vuelty.travel

import java.io.IOException
import java.net.URLEncoder
import org.json.JSONArray
import org.json.JSONObject

/** Private metadata list and receipt-specific details. No mutation, no background request. */
internal object TripCalendarInboundWire {
    private fun segment(value:String)=URLEncoder.encode(value,"UTF-8").replace("+","%20")
    private fun token(value:Any?):String?=(value as? String)?.takeIf{
        it.isNotBlank()&&it.length<=4096&&it.none(Char::isISOControl)
    }
    internal data class Meta(val id:String,val etag:String?,val status:String)
    internal data class Page(val rows:List<Meta>,val nextPageToken:String?,val nextSyncToken:String?)
    fun readEvent(binding:TripCalendarSyncBinding,remoteId:String)=TripCalendarRequestPlan(TripCalendarHttpMethod.GET,
        "/calendar/v3/calendars/"+segment(binding.calendarId)+"/events/"+segment(remoteId)+
            "?maxAttendees=1&fields="+segment("id,etag,status,summary,start(dateTime,timeZone,date),end(dateTime,timeZone,date),location,description,eventLabelId,eventType,attendees(self,responseStatus),attendeesOmitted,recurrence,recurringEventId,extendedProperties(private)"))
    fun decodePage(response:GoogleCalendarResponse):Page? {
        if(response.status!=200)return null
        return try{
            val body=response.body
            val items=body.opt("items") as? JSONArray ?:return null
            if(items.length()>100)return null
            val nextPage=if(body.has("nextPageToken"))token(body.opt("nextPageToken"))?:return null else null
            val nextSync=if(body.has("nextSyncToken"))token(body.opt("nextSyncToken"))?:return null else null
            if((nextPage==null)==(nextSync==null))return null
            val rows=(0 until items.length()).map { i->
                val item=items.getJSONObject(i)
                val id=(item.opt("id") as? String)?.takeIf{Regex("[A-Za-z0-9_-]{1,1024}").matches(it)}?:return null
                val status=(item.opt("status") as? String)?.takeIf{it in setOf("confirmed","tentative","cancelled")}?:return null
                val tag=if(item.has("etag"))(item.opt("etag") as? String)?.takeIf(::validVueltyCalendarEtag)?:return null else null
                if(status!="cancelled"&&tag==null)return null
                Meta(id,tag,status)
            }
            if(rows.map{it.id}.distinct().size!=rows.size)return null
            Page(rows,nextPage,nextSync)
        }catch(_:Exception){null}
    }

    /** Exact list row and fresh matching detail only. No 404/changed version is inferred as deletion.
     * A structurally valid identity whose projection is unsupported is staged as an identity warning. */
    fun decodeKnown(response:GoogleCalendarResponse,binding:TripCalendarSyncBinding,meta:Meta,
        known:TripCalendarInboundReadReceipt):TripCalendarEventRead.Present? {
        if(response.status!=200||meta.status=="cancelled"||meta.etag==null||meta.etag==known.etag)return null
        val body=response.body
        if(body.opt("id")!=meta.id||body.opt("etag")!=meta.etag||body.opt("status")!=meta.status)return null
        val intended=TripCalendarSyncPlan.confirmedMirrorCreateRequest(binding,known.base)?:return null
        val decoded=try{TripCalendarCreateWire.decodeEvent(response,binding,meta.id,intended) as? TripCalendarEventRead.Present}
            catch(_:Exception){null}
        if(decoded==null)return TripCalendarEventRead.Present(binding.calendarId,meta.id,meta.etag,null,
            false,false,false,false,emptyMap())
        return if(body.has("attendeesOmitted")&&body.opt("attendeesOmitted")!=false)decoded.copy(hasAttendees=true) else decoded
    }
}

internal sealed interface TripCalendarInboundRefresh {
    data class Notices(val pending:TripCalendarInboundPending):TripCalendarInboundRefresh
    data object Unchanged:TripCalendarInboundRefresh
    data object Unavailable:TripCalendarInboundRefresh
}

/** Explicit request on IO. No caller-supplied transport URL/IDs, no remote changes, no auto-retry.
 * Durable cursor advances only through the existing reviewed Room transaction. */
internal class RoomTripCalendarInboundRuntime(private val db:TravelDatabase,
    private val coordinator:GoogleCalendarConnectionCoordinator,private val account:String,
    private val session:VueltyGoogleCalendarSession){
    private val journal get()=RoomTripCalendarInboundJournal(db,coordinator,account,session)
    fun refreshAfterApproval(binding:TripCalendarSyncBinding,workspaceRevision:Long,
        receipt:GoogleCalendarBinding,approved:Boolean,continueReview:()->Boolean={true}):TripCalendarInboundRefresh {
        if(!approved||!continueReview())return TripCalendarInboundRefresh.Unavailable
        val journal=journal
        val existing=coordinator.withEventAuthority(account,session,binding){owner,_->
            if(owner!=receipt)null else journal.pending(binding)
        }
        if(existing!=null)return TripCalendarInboundRefresh.Notices(existing)
        val lease=journal.begin(binding)?:return TripCalendarInboundRefresh.Unavailable
        if(lease.ownership!=receipt)return TripCalendarInboundRefresh.Unavailable
        val known=journal.readLeaseReceipts(lease,workspaceRevision)?:return TripCalendarInboundRefresh.Unavailable
        val deadline=System.nanoTime()+45_000_000_000L
        var detailCount=0
        fun withinBudget(){ if(!continueReview()||System.nanoTime()-deadline>=0)throw IOException("Calendar review stopped") }
        fun pages(initial:String?):List<TripCalendarInboundPage>{
            val out=mutableListOf<TripCalendarInboundPage>();val seen=mutableSetOf<String>();val tokens=mutableSetOf<String>()
            var page:String?=null
            repeat(12){
                withinBudget()
                val request=(TripCalendarSyncPlan.listChanges(lease.access,initial,page) as? TripCalendarPlan.Request)?.request
                    ?:throw IOException("Invalid review page")
                val list=session.inboundList(coordinator,account,journal,lease,workspaceRevision,initial,page,deadline,continueReview)
                withinBudget()
                if(list.status==410&&initial!=null){out.add(TripCalendarInboundPage.Gone(request));return out}
                val decoded=TripCalendarInboundWire.decodePage(list)?:throw IOException("Invalid review page")
                val observed=mutableListOf<TripCalendarEventRead.Present>()
                for(meta in decoded.rows){
                    if(!seen.add(meta.id))throw IOException("Repeated event ID")
                    val prior=known[meta.id]?:continue
                    if(meta.status=="cancelled"){
                        observed.add(TripCalendarEventRead.Present(binding.calendarId,meta.id,meta.etag,null,true,
                            false,false,true,emptyMap()))
                    }else if(meta.etag!=prior.etag){
                        withinBudget()
                        if(++detailCount>256)throw IOException("Calendar review limit")
                        val tag=meta.etag?:throw IOException("Missing event version")
                        val response=session.inboundReadEvent(coordinator,account,journal,lease,workspaceRevision,meta.id,tag,deadline,continueReview)
                        withinBudget()
                        observed.add(TripCalendarInboundWire.decodeKnown(response,binding,meta,prior)
                            ?:throw IOException("Event changed during review"))
                    }
                    // Same strong ETag: no detail GET and no manufactured projection. No absence inference.
                }
                out.add(TripCalendarInboundPage.Data(request,binding.calendarId,observed,decoded.nextPageToken,decoded.nextSyncToken))
                page=decoded.nextPageToken
                if(page==null)return out
                if(!tokens.add(checkNotNull(page)))throw IOException("Repeated page token")
            }
            throw IOException("Calendar review limit")
        }
        return try{
            val first=pages(lease.initialCursor)
            val full=if(first.last() is TripCalendarInboundPage.Gone)pages(null)else null
            withinBudget()
            if(journal.readLeaseReceipts(lease,workspaceRevision)!=known)return TripCalendarInboundRefresh.Unavailable
            withinBudget()
            when(journal.stage(lease,first,full,workspaceRevision,continueReview)){
                TripCalendarInboundStage.STAGED->journal.pending(binding)?.let{TripCalendarInboundRefresh.Notices(it)}
                    ?:TripCalendarInboundRefresh.Unavailable
                TripCalendarInboundStage.ADVANCED->TripCalendarInboundRefresh.Unchanged
                else->TripCalendarInboundRefresh.Unavailable
            }
        }catch(_:IOException){TripCalendarInboundRefresh.Unavailable}
    }
}
