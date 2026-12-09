package com.vuelty.travel

import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt

fun tripPageCount(start:LocalDate,end:LocalDate,daysPerPage:Int=4):Int{
    require(daysPerPage>0 && end>=start)
    return ((ChronoUnit.DAYS.between(start,end)+daysPerPage)/daysPerPage).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
}
fun proposedDrag(event:Event,visibleDays:List<LocalDate>,dayIndex:Int,dx:Float,dy:Float,columnPx:Float,hourPx:Float,trip:Trip):Event?{
    if(event.locked||columnPx<=0f||hourPx<=0f||!dx.isFinite()||!dy.isFinite()||dayIndex !in visibleDays.indices)return null
    val target=visibleDays[(dayIndex+(dx/columnPx).roundToInt()).coerceIn(0,visibleDays.lastIndex)]
    if(target !in trip.start..trip.end)return null
    val start=event.start.hour*60+event.start.minute
    val duration=event.end?.let{it.hour*60+it.minute-start}
    if(duration!=null&&duration<=0)return null
    val shift=((dy/hourPx*60)/15).roundToInt()*15
    val latest=if(duration==null)1439 else 1439-duration
    val minute=(start+shift).coerceIn(0,latest.coerceAtLeast(0))
    val time=LocalTime.of(minute/60,minute%60)
    return event.copy(date=target,start=time,end=duration?.let{time.plusMinutes(it.toLong())})
}
