package com.vuelty.travel

/** One coherent read of the trip, calendar revision, events, and stays. */
data class CalendarWorkspace(val trip:Trip,val calendar:CalendarSnapshot,val stays:List<Stay>,
    val eventsWithTimingRecord: Set<String> = emptySet(),
    val plannedOvernight: PlannedOvernightOccupancy? = null,
    val bookingSchedule: BookingScheduleRead? = null,
)

/** Blocking domain-facing boundary. Invoke from a dedicated IO dispatcher. */
interface CalendarWorkspaceRepository {
    fun workspace(id:String):CalendarWorkspace
    fun stays(id:String):List<Stay>
    /** Approval is for specific protected IDs in the prior revision, not for any later change. */
    fun persist(id:String,snapshot:CalendarSnapshot,authorizedProtectedIds:Set<String> = emptySet()):Boolean
    fun saveStay(id:String,stay:Stay):Boolean
    fun deleteStay(id:String,stayId:String):Boolean
}
