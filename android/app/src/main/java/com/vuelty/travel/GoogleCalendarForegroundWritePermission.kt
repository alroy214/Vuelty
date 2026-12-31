package com.vuelty.travel

/** Dormant app-level consent for future ordinary updates of already established native PLAN
 * Calendar events only. This is not a Google scope, token, event mutation approval, session,
 * or provider caller; no existing read opt-in is migrated or elevated. */
internal class GoogleCalendarForegroundWritePermission(
    private val store:GoogleRememberedAccount,
    private val readPermission:GoogleForegroundPermission,
    private val verifiedBinding:()->GoogleCalendarBinding?,
) {
    internal data class Scope(val binding:TripCalendarSyncBinding,val origin:TripGoogleForegroundOrigin,
        val read:GoogleForegroundPermission.Access)
    internal class Access internal constructor(internal val scope:Scope,
        internal val route:GoogleRememberedRoute,internal val lease:GoogleRememberedAccount.Lease)
    internal class Enrollment internal constructor(internal val scope:Scope,
        internal val route:GoogleRememberedRoute,internal val saved:GoogleRememberedAccount.Enrollment)
    private val marker="foreground-calendar-native-plan-update-only"

    private fun route(scope:Scope):GoogleRememberedRoute? {
        val read=scope.read;val binding=scope.binding;val origin=scope.origin
        if(read.provider!=GoogleForegroundProvider.CALENDAR||read.tripUid!=binding.tripUid||
            origin.tripId!=binding.tripUid||origin.generation!=read.tripGeneration||
            !validTripGoogleForegroundGeneration(origin.generation)||
            GoogleCalendarConnectionCoordinator.accountKey(read.parentLease.account)!=binding.accountKey||
            !read.parent.matchesCalendarIdentity(binding.accountKey,binding.calendarId))return null
        // Never accept a different child even if a caller presents a genuinely current marker
        // from another provider/route with a fabricated internal Access wrapper.
        val expectedRead=GoogleRememberedRoute.foreground(read.parent,read.parentLease,
            GoogleForegroundProvider.CALENDAR,binding.tripUid,origin.generation)
        if(expectedRead.key!=read.child.key)return null
        return GoogleRememberedRoute.calendarPlanUpdate(read.parent,read.parentLease,read.child,
            read.permissionLease,binding.tripUid,origin.generation)
    }

    private fun readCurrent(scope:Scope,active:()->Boolean)=
        calendarLocalObservationCurrent(scope.binding,scope.origin,scope.read.parent,scope.read.parentLease,
            scope.read,readPermission,verifiedBinding,active)

    /** Default off. Only a separately saved writer marker and current exact read scope qualify. */
    fun load(scope:Scope,active:()->Boolean):Access? {
        val route=route(scope)?:return null
        if(!readCurrent(scope,active))return null
        val lease=store.load(route)?.takeIf{it.account==marker}?:return null
        val access=Access(scope,route,lease)
        return access.takeIf{current(it,active)}
    }

    fun current(access:Access,active:()->Boolean):Boolean {
        val route=route(access.scope)?:return false
        return route.key==access.route.key&&access.lease.account==marker&&readCurrent(access.scope,active)&&
            store.current(route,access.lease)&&readCurrent(access.scope,active)&&
            store.current(route,access.lease)&&active()
    }

    /** Only a revocation witness for an already fully admitted Access. No Room, coordinator,
     * encrypted-file reads or provider. Every network boundary separately checks current(). */
    internal fun transactionWitness(access:Access,active:()->Boolean):Boolean {
        val read=access.scope.read
        return active()&&store.unchangedEpoch(read.parent,read.parentLease)&&
            store.unchangedEpoch(read.child,read.permissionLease)&&
            store.unchangedEpoch(access.route,access.lease)&&active()
    }

    /** Capture this local epoch before presenting the separate explicit opt-in. An old approval
     * callback may not mint a new enrollment after the writer has been disabled. */
    fun beginExplicitEnrollment(scope:Scope,active:()->Boolean):Enrollment? {
        val route=route(scope)?:return null
        if(!readCurrent(scope,active)||store.load(route)!=null)return null
        return Enrollment(scope,route,store.beginExplicitEnrollment(route)).takeIf{readCurrent(scope,active)}
    }

    /** Invoke only after the separate explicit opt-in. No provider request or UI migration.
     * Read checks run outside the key-store lock; a raced read/parent generation retires this
     * exact derived route and cannot enable another generation. The approved callback represents
     * the explicit persistent consent and both callbacks must be side-effect-free/nonblocking;
     * the active lifetime is checked again at the store commit boundary. The enrollment epoch
     * is used unchanged, never renewed by a delayed callback. */
    fun enabledAfterExplicitApproval(enrollment:Enrollment,active:()->Boolean,approved:()->Boolean):Boolean {
        val scope=enrollment.scope
        val route=route(scope)?:return false
        if(route.key!=enrollment.route.key||!approved()||!readCurrent(scope,active)||
            store.load(route)!=null)return false
        val saved=store.remember(route,enrollment.saved,marker){approved()&&active()}
        return saved&&load(scope,active)!=null
    }

    /** Retire only the captured writer route, even if its read scope has since become stale.
     * The underlying read lease and all provider receipts remain unchanged. */
    fun disable(scope:Scope):Boolean=route(scope)?.let(store::forget)?:false
    fun disablePending(scope:Scope):Boolean=route(scope)?.let(store::forgetPending)?:false
}
