package com.vuelty.travel

/** One coherent read of the trip, calendar revision, events, and stays. */
data class CalendarWorkspace(val trip:Trip,val calendar:CalendarSnapshot,val stays:List<Stay>)

/** Blocking domain-facing boundary. Invoke from a dedicated IO dispatcher. */
interface CalendarWorkspaceRepository {
    fun workspace(id:String):CalendarWorkspace
    fun stays(id:String):List<Stay>
    fun persist(id:String,snapshot:CalendarSnapshot):Boolean
    fun saveStay(id:String,stay:Stay):Boolean
    fun deleteStay(id:String,stayId:String):Boolean
}
