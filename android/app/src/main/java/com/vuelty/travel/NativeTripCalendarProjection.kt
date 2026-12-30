package com.vuelty.travel

import androidx.room.Entity
import androidx.room.ForeignKey
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

/** An actual explicitly created manual row, not a guess from its UUID or displayed text. */
@Entity(tableName="trip_calendar_native_origin",primaryKeys=["tripId","eventUid"],
    foreignKeys=[ForeignKey(entity=EventRow::class,parentColumns=["tripId","id"],
        childColumns=["tripId","eventUid"],onDelete=ForeignKey.CASCADE)])
data class TripCalendarNativeOrigin(val tripId:String,val eventUid:String,val generation:String)
internal fun validNativeCalendarMode(mode:String)=mode.startsWith("NATIVE:")&&
    runCatching{UUID.fromString(mode.removePrefix("NATIVE:")).toString()==mode.removePrefix("NATIVE:")}.getOrDefault(false)
private fun TripCalendarNativeOrigin.mode()="NATIVE:"+generation

internal sealed interface NativePlanTimingReview {
    data object Unavailable:NativePlanTimingReview
    data object NeedsZone:NativePlanTimingReview
    data object NeedsEnd:NativePlanTimingReview
    data object InvalidClock:NativePlanTimingReview
    data class Ready(val tripId:String,val event:Event,val revision:Long,val origin:TripCalendarNativeOrigin,
        val zone:ZoneId,val startOffsets:List<ZoneOffset>,val endOffsets:List<ZoneOffset>):NativePlanTimingReview {
        fun interval(startOffset:ZoneOffset,endOffset:ZoneOffset):TravelInterval?=runCatching{
            require(startOffset in startOffsets&&endOffset in endOffsets)
            val end=checkNotNull(event.end);require(end>event.start)
            val start=TravelEndpoint.resolve(event.date.atTime(event.start),zone,startOffset)
            val finish=TravelEndpoint.resolve(event.date.atTime(end),zone,endOffset)
            require(startOffset.totalSeconds%60==0&&endOffset.totalSeconds%60==0)
            TravelInterval(start,finish)
        }.getOrNull()
    }
}
internal data class NativeCalendarProjection(val event:TripCalendarSyncEvent,val mode:String,val revisionKey:String)

/** All callers hold a short Room transaction. No workbook identity/link is synthesized. */
internal object NativeTripCalendarProjection {
    fun standalone(dao:TravelDao,tripId:String)=dao.syncCanonicalState(tripId)==null&&dao.syncJournal(tripId)==null
    private fun EventRow.localEvent()=Event(id,title,LocalDate.parse(date),LocalTime.parse(start),end?.let(LocalTime::parse),
        Category.valueOf(category),location,notes,locked)
    private fun origin(dao:TravelDao,anchor:TripSyncAnchor,row:EventRow):TripCalendarNativeOrigin? {
        if(anchor.trip.demo||anchor.trip.revision<0||!standalone(dao,anchor.trip.id)||row.tripId!=anchor.trip.id||
            row.locked||row.id.startsWith("gcal-"))return null
        val value=dao.nativeCalendarOrigin(row.tripId,row.id)?:return null
        return value.takeIf{it.tripId==row.tripId&&it.eventUid==row.id&&validNativeCalendarMode(it.mode())}
    }
    fun timingReview(dao:TravelDao,tripId:String,expected:Event,revision:Long):NativePlanTimingReview { return try{
        val anchor=dao.readSyncAnchor(tripId)?:return NativePlanTimingReview.Unavailable
        val row=anchor.events.singleOrNull{it.id==expected.id}?:return NativePlanTimingReview.Unavailable
        val origin=origin(dao,anchor,row)?:return NativePlanTimingReview.Unavailable
        if(anchor.trip.revision!=revision||row.localEvent()!=expected||row.travelTiming!=null)
            return NativePlanTimingReview.Unavailable
        val zone=dao.readConfirmedDayZone(tripId,expected.date,revision)
        if(row.id in dao.nativeCalendarProtectedIds(anchor,row.id,expected.date,zone))return NativePlanTimingReview.Unavailable
        if(expected.end==null||expected.end<=expected.start)return NativePlanTimingReview.NeedsEnd
        if(zone==null)return NativePlanTimingReview.NeedsZone
        val starts=zone.rules.getValidOffsets(expected.date.atTime(expected.start)).filter{it.totalSeconds%60==0}
        val ends=zone.rules.getValidOffsets(expected.date.atTime(expected.end)).filter{it.totalSeconds%60==0}
        val ready=NativePlanTimingReview.Ready(tripId,expected,revision,origin,zone,starts,ends)
        if(expected.start.second!=0||expected.start.nano!=0||expected.end.second!=0||expected.end.nano!=0||
            starts.none{a->ends.any{b->ready.interval(a,b)!=null}})NativePlanTimingReview.InvalidClock else ready
    }catch(_:Exception){NativePlanTimingReview.Unavailable} }
    fun read(dao:TravelDao,binding:TripCalendarSyncBinding,anchor:TripSyncAnchor,row:EventRow,
        previous:TripCalendarEventReceipt?,storedMode:String?):NativeCalendarProjection? { return try{
        val origin=origin(dao,anchor,row)?:return null
        val mode=origin.mode();if(storedMode!=null&&storedMode!=mode)return null
        val actual=row.localEvent();val end=actual.end?:return null
        val zone=dao.readConfirmedDayZone(row.tripId,actual.date,anchor.trip.revision)?:return null
        if(row.id in dao.nativeCalendarProtectedIds(anchor,row.id,actual.date,zone)||end<=actual.start)return null
        val interval=(TravelIntervalStorage.decode(row.travelTiming) as? TravelIntervalStorage.Read.Resolved)?.interval?:return null
        if(interval.start.localTime!=actual.date.atTime(actual.start)||interval.end.localTime!=actual.date.atTime(end)||
            interval.start.zone!=zone||interval.end.zone!=zone)return null
        fun endpoint(e:TravelEndpoint)=TripCalendarSyncEndpoint(e.localTime.toLocalDate(),e.localTime.toLocalTime(),e.zone,e.offset)
        val fresh=TripCalendarSyncEvent(row.tripId,row.id,actual.title,endpoint(interval.start),endpoint(interval.end),
            actual.category,DriveTripSyncSchema.lightColor(actual.category),"",actual.location,actual.notes,
            "PLAN","CONFIRMED","ALL",true,anchor.trip.revision,"",false,false)
        val model=previous?.base?.takeIf{fresh.copy(revision=it.revision)==it}?:fresh
        if(previous!=null&&model!=previous.base&&model.revision<=previous.base.revision)return null
        if(TripCalendarSyncPlan.ordinaryPlanCreateRequest(binding,model,"ALL")==null)return null
        val key=TripSyncPersistence.digest(listOf("calendar-native-revision/1",mode,
            anchor.trip.id,anchor.trip.revision.toString(),anchor.metadataFingerprint,row.id,row.title,row.date,row.start,
            row.end,row.category,row.location,row.notes,row.locked.toString(),row.travelTiming,zone.id))
        NativeCalendarProjection(model,mode,key)
    }catch(_:Exception){null} }
}
