package com.vuelty.travel

internal enum class GoogleForegroundProvider { DRIVE, CALENDAR }

/** Distinct encrypted marker, never an Account. Parent route and durable local trip lifetimes are exact. */
internal class GoogleForegroundPermission(private val store:GoogleRememberedAccount,
    private val currentOrigin:(String)->TripGoogleForegroundOrigin?) {
    internal class Access internal constructor(
        internal val parent:GoogleRememberedRoute,internal val parentLease:GoogleRememberedAccount.Lease,
        internal val child:GoogleRememberedRoute,internal val permissionLease:GoogleRememberedAccount.Lease,
        internal val provider:GoogleForegroundProvider,internal val tripUid:String,internal val tripGeneration:String,
    )
    private val marker="foreground-read-only"
    private fun origin(tripUid:String)=currentOrigin(tripUid)?.takeIf{it.tripId==tripUid&&validTripGoogleForegroundGeneration(it.generation)}
    private fun child(parent:GoogleRememberedRoute,lease:GoogleRememberedAccount.Lease,
        provider:GoogleForegroundProvider,tripUid:String,generation:String)=
        GoogleRememberedRoute.foreground(parent,lease,provider,tripUid,generation)
    // Never hold the key-store lock while opening Room. Native inbound stage already owns a DB transaction.
    fun load(parent:GoogleRememberedRoute,lease:GoogleRememberedAccount.Lease,
        provider:GoogleForegroundProvider,tripUid:String):Access? {
        val expected=origin(tripUid)?:return null
        val route=child(parent,lease,provider,tripUid,expected.generation)
        val access=store.whileCurrent(parent,lease){
            store.load(route)?.takeIf{it.account==marker}?.let{
                Access(parent,lease,route,it,provider,tripUid,expected.generation)}
        }
        return access?.takeIf{origin(tripUid)==expected}
    }
    fun current(access:Access):Boolean {
        if(origin(access.tripUid)?.generation!=access.tripGeneration)return false
        val valid=store.whileCurrent(access.parent,access.parentLease){
            access.permissionLease.account==marker&&store.current(access.child,access.permissionLease)
        }==true
        return valid&&origin(access.tripUid)?.generation==access.tripGeneration
    }
    fun enabledAfterExplicitApproval(parent:GoogleRememberedRoute,lease:GoogleRememberedAccount.Lease,
        provider:GoogleForegroundProvider,expected:TripGoogleForegroundOrigin,approved:()->Boolean):Boolean {
        if(origin(expected.tripId)!=expected)return false
        val route=child(parent,lease,provider,expected.tripId,expected.generation)
        val saved=store.whileCurrent(parent,lease){
            if(!approved())false else if(store.load(route)?.account==marker)true
            else store.remember(route,store.beginExplicitEnrollment(route),marker,approved)
        }==true
        // An incarnation changed during encryption can never use this old AAD.
        return saved&&origin(expected.tripId)==expected
    }
    /** Only the captured selected incarnation is retired, never an unseen replacement trip. */
    fun disable(parent:GoogleRememberedRoute,lease:GoogleRememberedAccount.Lease,
        provider:GoogleForegroundProvider,expected:TripGoogleForegroundOrigin):Boolean =
        store.forget(child(parent,lease,provider,expected.tripId,expected.generation))
    fun disablePending(parent:GoogleRememberedRoute,lease:GoogleRememberedAccount.Lease,
        provider:GoogleForegroundProvider,expected:TripGoogleForegroundOrigin):Boolean =
        store.forgetPending(child(parent,lease,provider,expected.tripId,expected.generation))
}

/** Selected-trip local Calendar observation only. The caller supplies the current verified *local*
 * binding lookup and active lifetime check; neither may authorize, reconnect or call a provider.
 * A refreshed calendar receipt with the same selected route is fine; neither the parent nor
 * child permission generation nor the trip incarnation may change. Run off the UI thread. */
internal fun calendarLocalObservationCurrent(binding:TripCalendarSyncBinding,origin:TripGoogleForegroundOrigin,
    parent:GoogleRememberedRoute,lease:GoogleRememberedAccount.Lease,access:GoogleForegroundPermission.Access,
    permission:GoogleForegroundPermission,verifiedBinding:()->GoogleCalendarBinding?,active:()->Boolean):Boolean {
    if(!active()||access.provider!=GoogleForegroundProvider.CALENDAR||access.tripUid!=binding.tripUid||
        origin.tripId!=binding.tripUid||origin.generation!=access.tripGeneration||
        access.parent.key!=parent.key||access.parentLease!==lease||
        GoogleCalendarConnectionCoordinator.accountKey(lease.account)!=binding.accountKey||
        !permission.current(access))return false
    val current=verifiedBinding()?:return false
    if(current.accountKey!=binding.accountKey||current.calendarId!=binding.calendarId||
        current.verifiedAtEpochMillis==null||current.etag?.let(::validVueltyCalendarEtag)!=true||
        GoogleRememberedRoute.calendar(current).key!=parent.key)return false
    return active()&&permission.current(access)&&active()
}
