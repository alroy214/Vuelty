package com.vuelty.travel

import android.content.Context
import org.json.JSONArray
import java.time.LocalDate
import java.time.LocalTime

internal fun loadLegacy(ctx:Context):List<Event>? {
    val raw=ctx.getSharedPreferences("vuelty",0).getString("events",null)?:return null
    val arr=JSONArray(raw)
    return (0 until arr.length()).map { val o=arr.getJSONObject(it); Event(o.getString("id"),o.getString("title"),LocalDate.parse(o.getString("date")),LocalTime.parse(o.getString("start")),o.getString("end").takeIf{it.isNotBlank()}?.let{LocalTime.parse(it)},Category.valueOf(o.getString("category")),o.getString("location"),o.getString("notes"),o.getBoolean("locked")) }
}
