package com.vuelty.travel

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GoogleRememberedAccountTest {
    private val account="fixture@example.invalid"
    private val binding=GoogleTripReadContract.Binding("a".repeat(64),"fixture-file",GoogleTripReadContract.Mime.CSV,
        "nonce","fixture-trip","1","revision","b".repeat(64))

    @Test fun encryptedRouteReopensOnlyExactIdentityAndForgetInvalidatesStaleEnrollment(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val dir=File(context.cacheDir,"remembered-"+UUID.randomUUID()).apply{check(mkdir())}
        val key=SecretKeySpec(ByteArray(32){7},"AES")
        val route=GoogleRememberedRoute.drive(binding)
        try{
            val first=GoogleRememberedAccount.fixture(dir){key}
            val empty=first.beginExplicitEnrollment(route)
            assertNull(first.load(route))
            assertFalse(first.remember(route,empty,account){false})
            assertTrue(first.remember(route,empty,account){true})
            val encrypted=dir.listFiles()!!.single()
            val original=encrypted.readBytes()
            assertFalse(original.toString(Charsets.UTF_8).contains(account))
            val reopened=GoogleRememberedAccount.fixture(dir){key}
            val lease=checkNotNull(reopened.load(route))
            assertEquals(account,lease.account)
            assertTrue(reopened.current(route,lease))
            assertTrue(reopened.current(GoogleRememberedRoute.drive(binding.copy(version="2")),lease))
            val other=GoogleRememberedRoute.drive(binding.copy(tripUid="other-trip"))
            assertNull(reopened.load(other))
            File(dir,"google-route-${other.key}.bin").writeBytes(original)
            assertNull(reopened.load(other)) // transplanted ciphertext fails contextual AAD
            assertNull(GoogleRememberedAccount.fixture(dir){SecretKeySpec(ByteArray(32){9},"AES")}.load(route))
            val pending=reopened.beginExplicitEnrollment(route)
            assertTrue(reopened.forget(route));assertFalse(reopened.current(route,lease))
            assertFalse(first.remember(route,pending,account){true})
            assertNull(first.load(route))
            val next=first.beginExplicitEnrollment(route)
            assertTrue(first.remember(route,next,account){true})
            assertFalse(original.contentEquals(encrypted.readBytes()))
            encrypted.writeBytes(encrypted.readBytes().also { it[it.lastIndex]=(it.last().toInt() xor 1).toByte() })
            assertNull(reopened.load(route))
        }finally{dir.deleteRecursively()}
    }

    @Test fun actualAndroidKeyStoreReopensSyntheticCalendarRouteAndForgetLeavesReceipt(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val receipt=GoogleCalendarBinding(GoogleCalendarConnectionCoordinator.accountKey(account),
            "fixture-${UUID.randomUUID()}@group.calendar.google.com","\"calendar-etag\"",123L)
        val route=GoogleRememberedRoute.calendar(receipt)
        val a=GoogleRememberedAccount.forApp(context)
        try{
            assertNull(a.load(route))
            assertTrue(a.remember(route,a.beginExplicitEnrollment(route),account){true})
            val b=GoogleRememberedAccount.forApp(context)
            val lease=checkNotNull(b.load(route))
            assertEquals(account,lease.account)
            assertTrue(b.current(GoogleRememberedRoute.calendar(receipt.copy(etag="\"next\"",verifiedAtEpochMillis=456L)),lease))
            assertTrue(b.forget(route));assertNull(a.load(route))
            assertEquals(account,lease.account)
            assertNotNull(receipt.calendarId)
        }finally{a.forget(route)}
    }
    @Test fun failedForgetBlocksResumeAndSuccessfulKeyRetirementSurvivesFileFailure(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val dir=File(context.cacheDir,"remembered-forget-"+UUID.randomUUID()).apply{check(mkdir())}
        val route=GoogleRememberedRoute.drive(binding.copy(selectionNonce="forget-"+UUID.randomUUID()))
        var key:javax.crypto.SecretKey?=SecretKeySpec(ByteArray(32){8},"AES")
        var permitKeyRetirement=false
        fun store()=GoogleRememberedAccount.fixtureRevocation(dir,{key},{
            if(permitKeyRetirement){key=null;true}else false
        },{false}) // synthetic durable file failure: old ciphertext remains unchanged
        try{
            val first=store()
            assertTrue(first.remember(route,first.beginExplicitEnrollment(route),account){true})
            val lease=checkNotNull(first.load(route))
            val old=dir.listFiles()!!.single().readBytes()
            assertFalse(first.forget(route))
            assertTrue(first.forgetPending(route))
            assertNull(store().load(route))
            assertFalse(first.current(route,lease))
            assertNull(first.whileCurrent(route,lease){error("must not run stale commit")})
            assertFalse(store().remember(route,store().beginExplicitEnrollment(route),account){true})
            assertArrayEquals(old,dir.listFiles()!!.single().readBytes())
            permitKeyRetirement=true
            assertTrue(first.forget(route))
            assertFalse(first.forgetPending(route))
            assertArrayEquals(old,dir.listFiles()!!.single().readBytes())
            assertNull(store().load(route)) // actual old ciphertext cannot be opened with retired key
        }finally{dir.deleteRecursively()}
    }
    @Test fun perTripForegroundPermissionDefaultsOffAndCannotFollowAccountOrAnotherTrip(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val dir=File(context.cacheDir,"foreground-permission-"+UUID.randomUUID()).apply{check(mkdir())}
        val key=SecretKeySpec(ByteArray(32){6},"AES")
        val parent=GoogleRememberedRoute.drive(binding.copy(selectionNonce="auto-"+UUID.randomUUID()))
        try{
            val store=GoogleRememberedAccount.fixture(dir){key}
            assertTrue(store.remember(parent,store.beginExplicitEnrollment(parent),account){true})
            val lease=checkNotNull(store.load(parent))
            val origins=mutableMapOf("trip-a" to TripGoogleForegroundOrigin("trip-a",UUID.randomUUID().toString()),
                "trip-b" to TripGoogleForegroundOrigin("trip-b",UUID.randomUUID().toString()))
            val permissions=GoogleForegroundPermission(store){origins[it]}
            val provider=GoogleForegroundProvider.DRIVE
            val firstOrigin=checkNotNull(origins["trip-a"])
            assertNull(permissions.load(parent,lease,provider,"trip-a"))
            assertFalse(permissions.enabledAfterExplicitApproval(parent,lease,provider,firstOrigin){false})
            assertTrue(permissions.enabledAfterExplicitApproval(parent,lease,provider,firstOrigin){true})
            val access=checkNotNull(permissions.load(parent,lease,provider,"trip-a"))
            assertTrue(permissions.current(access))
            val reopened=GoogleForegroundPermission(GoogleRememberedAccount.fixture(dir){key}){origins[it]}
            assertTrue(reopened.current(checkNotNull(reopened.load(parent,lease,provider,"trip-a"))))
            assertNull(reopened.load(parent,lease,provider,"trip-b"))
            assertNull(reopened.load(parent,lease,GoogleForegroundProvider.CALENDAR,"trip-a"))
            assertTrue(reopened.disable(parent,lease,provider,firstOrigin))
            assertFalse(permissions.current(access));assertTrue(store.current(parent,lease))
            assertTrue(permissions.enabledAfterExplicitApproval(parent,lease,provider,firstOrigin){true})
            val second=checkNotNull(permissions.load(parent,lease,provider,"trip-a"))
            origins.remove("trip-a")
            assertFalse(permissions.current(second));assertNull(permissions.load(parent,lease,provider,"trip-a"))
            val newOrigin=TripGoogleForegroundOrigin("trip-a",UUID.randomUUID().toString())
            origins["trip-a"]=newOrigin
            assertFalse(permissions.enabledAfterExplicitApproval(parent,lease,provider,firstOrigin){true})
            assertNull(permissions.load(parent,lease,provider,"trip-a"))
            assertTrue(permissions.enabledAfterExplicitApproval(parent,lease,provider,newOrigin){true})
            val newAccess=checkNotNull(permissions.load(parent,lease,provider,"trip-a"))
            assertTrue(permissions.disable(parent,lease,provider,firstOrigin))
            assertTrue(permissions.current(newAccess))
            assertTrue(store.forget(parent));assertFalse(permissions.current(second));assertFalse(permissions.current(newAccess))
            assertTrue(store.remember(parent,store.beginExplicitEnrollment(parent),account){true})
            val renewed=checkNotNull(store.load(parent))
            assertNotEquals(lease.generation,renewed.generation)
            assertNull(permissions.load(parent,renewed,provider,"trip-a"))
        }finally{dir.deleteRecursively()}
    }

    @Test fun localCalendarObservationRequiresExactCurrentReadLeaseRouteAndTripOrigin(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val dir=File(context.cacheDir,"local-calendar-observation-"+UUID.randomUUID()).apply{check(mkdir())}
        val key=SecretKeySpec(ByteArray(32){7},"AES")
        val owner=GoogleCalendarBinding(GoogleCalendarConnectionCoordinator.accountKey(account),
            "local-calendar@group.calendar.google.com","\"owner-etag\"",100L)
        val parent=GoogleRememberedRoute.calendar(owner)
        val selected=TripCalendarSyncBinding("local-trip",owner.accountKey,checkNotNull(owner.calendarId))
        try{
            val store=GoogleRememberedAccount.fixture(dir){key}
            assertTrue(store.remember(parent,store.beginExplicitEnrollment(parent),account){true})
            val lease=checkNotNull(store.load(parent))
            val origin=TripGoogleForegroundOrigin(selected.tripUid,UUID.randomUUID().toString())
            var liveOrigin:TripGoogleForegroundOrigin?=origin
            val permission=GoogleForegroundPermission(store){uid->liveOrigin?.takeIf{it.tripId==uid}}
            assertNull(permission.load(parent,lease,GoogleForegroundProvider.CALENDAR,selected.tripUid))
            assertTrue(permission.enabledAfterExplicitApproval(parent,lease,GoogleForegroundProvider.CALENDAR,origin){true})
            val access=checkNotNull(permission.load(parent,lease,GoogleForegroundProvider.CALENDAR,selected.tripUid))
            var active=true;var verified:GoogleCalendarBinding?=owner;var reads=0
            fun current(binding:TripCalendarSyncBinding=selected,expected:TripGoogleForegroundOrigin=origin,
                exactAccess:GoogleForegroundPermission.Access=access)=calendarLocalObservationCurrent(binding,expected,
                parent,lease,exactAccess,permission,{reads++;verified},{active})
            assertTrue(current())
            verified=owner.copy(etag="\"refreshed-etag\"",verifiedAtEpochMillis=101L)
            assertTrue(current())
            verified=owner.copy(calendarId="different-calendar@group.calendar.google.com")
            assertFalse(current())
            verified=owner
            assertFalse(current(selected.copy(accountKey="0".repeat(64))))
            assertFalse(current(selected.copy(tripUid="other-trip")))
            val readsBefore=reads;active=false
            assertFalse(current());assertEquals(readsBefore,reads)
            active=true
            // An offline/lifecycle transition while the local binding lookup is in progress
            // invalidates its result; no cached permission can make the old token current.
            assertFalse(calendarLocalObservationCurrent(selected,origin,parent,lease,access,permission,
                {active=false;owner},{active}))
            active=true
            assertTrue(permission.enabledAfterExplicitApproval(parent,lease,GoogleForegroundProvider.DRIVE,origin){true})
            val drive=checkNotNull(permission.load(parent,lease,GoogleForegroundProvider.DRIVE,selected.tripUid))
            assertFalse(current(exactAccess=drive))
            assertTrue(permission.disable(parent,lease,GoogleForegroundProvider.CALENDAR,origin))
            assertFalse(current())
            assertTrue(permission.enabledAfterExplicitApproval(parent,lease,GoogleForegroundProvider.CALENDAR,origin){true})
            val renewed=checkNotNull(permission.load(parent,lease,GoogleForegroundProvider.CALENDAR,selected.tripUid))
            assertFalse(current());assertTrue(current(exactAccess=renewed))
            liveOrigin=origin.copy(generation=UUID.randomUUID().toString())
            assertFalse(current(exactAccess=renewed))
            assertTrue(store.forget(parent));assertFalse(current(exactAccess=renewed))
        }finally{dir.deleteRecursively()}
    }


    @Test fun calendarPlanWriterOptInIsSeparateAndNeverFollowsReadOrTripGeneration(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val dir=File(context.cacheDir,"calendar-writer-permission-"+UUID.randomUUID()).apply{check(mkdir())}
        val key=SecretKeySpec(ByteArray(32){8},"AES")
        val owner=GoogleCalendarBinding(GoogleCalendarConnectionCoordinator.accountKey(account),
            "write-fixture@group.calendar.google.com","\"owner-etag\"",100L)
        val parent=GoogleRememberedRoute.calendar(owner)
        val binding=TripCalendarSyncBinding("writer-trip",owner.accountKey,checkNotNull(owner.calendarId))
        try{
            val routes=GoogleRememberedAccount.fixture(dir){key}
            assertTrue(routes.remember(parent,routes.beginExplicitEnrollment(parent),account){true})
            val parentLease=checkNotNull(routes.load(parent))
            val origin=TripGoogleForegroundOrigin(binding.tripUid,UUID.randomUUID().toString())
            var liveOrigin:TripGoogleForegroundOrigin?=origin
            val readPermission=GoogleForegroundPermission(routes){uid->liveOrigin?.takeIf{it.tripId==uid}}
            var selected:GoogleCalendarBinding?=owner
            var active=true
            val writer=GoogleCalendarForegroundWritePermission(routes,readPermission){selected}
            assertNull(readPermission.load(parent,parentLease,GoogleForegroundProvider.CALENDAR,binding.tripUid))
            assertTrue(readPermission.enabledAfterExplicitApproval(parent,parentLease,GoogleForegroundProvider.CALENDAR,origin){true})
            val read=checkNotNull(readPermission.load(parent,parentLease,GoogleForegroundProvider.CALENDAR,binding.tripUid))
            val scope=GoogleCalendarForegroundWritePermission.Scope(binding,origin,read)
            assertTrue(readPermission.enabledAfterExplicitApproval(parent,parentLease,GoogleForegroundProvider.DRIVE,origin){true})
            val drive=checkNotNull(readPermission.load(parent,parentLease,GoogleForegroundProvider.DRIVE,binding.tripUid))
            val forged=GoogleForegroundPermission.Access(drive.parent,drive.parentLease,drive.child,drive.permissionLease,
                GoogleForegroundProvider.CALENDAR,drive.tripUid,drive.tripGeneration)
            assertNull(writer.beginExplicitEnrollment(scope.copy(read=forged)){active})
            assertNull(writer.load(scope){active})
            val denied=checkNotNull(writer.beginExplicitEnrollment(scope){active})
            assertFalse(writer.enabledAfterExplicitApproval(denied,{active}){false})
            assertNull(writer.load(scope){active})
            // Test-only callback injects dismissal at the store's own pre-write approval check.
            val dismissed=checkNotNull(writer.beginExplicitEnrollment(scope){active})
            var approvalChecks=0
            assertFalse(writer.enabledAfterExplicitApproval(dismissed,{active}){
                if(++approvalChecks==2)active=false
                true
            })
            assertEquals(2,approvalChecks);active=true
            assertNull(writer.load(scope){active})
            val stale=checkNotNull(writer.beginExplicitEnrollment(scope){active})
            assertTrue(writer.disable(scope))
            assertFalse(writer.enabledAfterExplicitApproval(stale,{active}){true})
            assertNull(writer.load(scope){active})
            val initial=checkNotNull(writer.beginExplicitEnrollment(scope){active})
            assertTrue(writer.enabledAfterExplicitApproval(initial,{active}){true})
            val first=checkNotNull(writer.load(scope){active})
            assertNotEquals(read.child.key,first.route.key)
            assertTrue(writer.current(first){active});assertTrue(readPermission.current(read))
            val reopenedRoutes=GoogleRememberedAccount.fixture(dir){key}
            val reopenedRead=GoogleForegroundPermission(reopenedRoutes){uid->liveOrigin?.takeIf{it.tripId==uid}}
            val reopenedWriter=GoogleCalendarForegroundWritePermission(reopenedRoutes,reopenedRead){selected}
            val reopenedLease=checkNotNull(reopenedRoutes.load(parent))
            val reopenedAccess=checkNotNull(reopenedRead.load(parent,reopenedLease,GoogleForegroundProvider.CALENDAR,binding.tripUid))
            val reopenedScope=GoogleCalendarForegroundWritePermission.Scope(binding,origin,reopenedAccess)
            assertTrue(reopenedWriter.current(checkNotNull(reopenedWriter.load(reopenedScope){active})){active})
            active=false
            assertFalse(writer.current(first){active});assertNull(writer.load(scope){active})
            active=true
            selected=owner.copy(etag="\"renewed-etag\"",verifiedAtEpochMillis=101L)
            assertTrue(writer.current(first){active})
            selected=owner.copy(calendarId="different-calendar@group.calendar.google.com")
            assertFalse(writer.current(first){active})
            assertNull(writer.load(scope.copy(binding=binding.copy(calendarId=checkNotNull(selected?.calendarId)))){active})
            selected=owner
            val wrong=scope.copy(binding=binding.copy(calendarId="different-calendar@group.calendar.google.com"))
            assertFalse(writer.disable(wrong));assertTrue(writer.current(first){active})
            assertTrue(writer.disable(scope))
            assertFalse(writer.current(first){active});assertTrue(readPermission.current(read))
            assertNull(writer.load(scope){active})
            assertFalse(writer.enabledAfterExplicitApproval(initial,{active}){true})
            assertTrue(writer.enabledAfterExplicitApproval(checkNotNull(writer.beginExplicitEnrollment(scope){active}),{active}){true})
            val second=checkNotNull(writer.load(scope){active})
            assertNotEquals(first.lease.generation,second.lease.generation)
            assertFalse(writer.current(first){active})
            assertTrue(readPermission.disable(parent,parentLease,GoogleForegroundProvider.CALENDAR,origin))
            assertFalse(writer.current(second){active})
            assertTrue(readPermission.enabledAfterExplicitApproval(parent,parentLease,GoogleForegroundProvider.CALENDAR,origin){true})
            val newRead=checkNotNull(readPermission.load(parent,parentLease,GoogleForegroundProvider.CALENDAR,binding.tripUid))
            val newScope=scope.copy(read=newRead)
            assertNull(writer.load(newScope){active})
            assertTrue(writer.enabledAfterExplicitApproval(checkNotNull(writer.beginExplicitEnrollment(newScope){active}),{active}){true})
            val third=checkNotNull(writer.load(newScope){active})
            assertNotEquals(second.route.key,third.route.key)
            liveOrigin=origin.copy(generation=UUID.randomUUID().toString())
            assertFalse(writer.current(third){active})
            assertTrue(readPermission.enabledAfterExplicitApproval(parent,parentLease,GoogleForegroundProvider.CALENDAR,checkNotNull(liveOrigin)){true})
            val recreatedRead=checkNotNull(readPermission.load(parent,parentLease,GoogleForegroundProvider.CALENDAR,binding.tripUid))
            val recreated=scope.copy(origin=checkNotNull(liveOrigin),read=recreatedRead)
            assertNull(writer.load(recreated){active})
            assertTrue(routes.forget(parent));assertFalse(writer.current(third){active})
            assertTrue(routes.remember(parent,routes.beginExplicitEnrollment(parent),account){true})
            val newParentLease=checkNotNull(routes.load(parent))
            assertTrue(readPermission.enabledAfterExplicitApproval(parent,newParentLease,GoogleForegroundProvider.CALENDAR,checkNotNull(liveOrigin)){true})
            val enrolled=checkNotNull(readPermission.load(parent,newParentLease,GoogleForegroundProvider.CALENDAR,binding.tripUid))
            assertNull(writer.load(recreated.copy(read=enrolled)){active})
        }finally{dir.deleteRecursively()}
    }


    @Test fun ambiguousRememberWriteCannotRestorePriorEpochWitness() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val dir=File(context.cacheDir,"remember-epoch-race-"+UUID.randomUUID()).apply{check(mkdir())}
        val route=GoogleRememberedRoute.drive(binding.copy(selectionNonce="epoch-"+UUID.randomUUID()))
        val actual=SecretKeySpec(ByteArray(32){4},"AES")
        val wrong=SecretKeySpec(ByteArray(32){5},"AES")
        var inject=false;var failedReadbacks=0
        val store=GoogleRememberedAccount.fixture(dir){create->
            if(!create&&inject){failedReadbacks++;wrong}else actual
        }
        try {
            assertTrue(store.remember(route,store.beginExplicitEnrollment(route),account){true})
            val old=checkNotNull(store.load(route));assertTrue(store.unchangedEpoch(route,old))
            val oldBytes=dir.listFiles()!!.single().readBytes()
            val enrollment=store.beginExplicitEnrollment(route)
            inject=true
            // Durable ciphertext is written using the actual key, but verification decrypt uses
            // wrong key and reports failure. Prior epoch must already be invalidated.
            assertFalse(store.remember(route,enrollment,account){true})
            assertEquals(1,failedReadbacks)
            assertFalse(store.unchangedEpoch(route,old))
            assertFalse(oldBytes.contentEquals(dir.listFiles()!!.single().readBytes()))
            inject=false
            assertFalse(store.current(route,old))
            assertFalse(store.remember(route,enrollment,account){true})
            val next=store.beginExplicitEnrollment(route)
            assertTrue(store.remember(route,next,account){true})
            val renewed=checkNotNull(store.load(route))
            assertTrue(store.current(route,renewed));assertTrue(store.unchangedEpoch(route,renewed))
            assertFalse(store.unchangedEpoch(route,old))
        }finally{dir.deleteRecursively()}
    }

    @Test fun writerRevocationDuringSecondVerifiedBindingLookupInvalidatesExactAccess(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val dir=File(context.cacheDir,"calendar-writer-race-"+UUID.randomUUID()).apply{check(mkdir())}
        val key=SecretKeySpec(ByteArray(32){9},"AES")
        val owner=GoogleCalendarBinding(GoogleCalendarConnectionCoordinator.accountKey(account),
            "write-race@group.calendar.google.com","\"owner-etag\"",100L)
        val parent=GoogleRememberedRoute.calendar(owner)
        val binding=TripCalendarSyncBinding("writer-race-trip",owner.accountKey,checkNotNull(owner.calendarId))
        val origin=TripGoogleForegroundOrigin(binding.tripUid,UUID.randomUUID().toString())
        try{
            val routes=GoogleRememberedAccount.fixture(dir){key}
            assertTrue(routes.remember(parent,routes.beginExplicitEnrollment(parent),account){true})
            val lease=checkNotNull(routes.load(parent))
            val readPermission=GoogleForegroundPermission(routes){uid->origin.takeIf{it.tripId==uid}}
            assertTrue(readPermission.enabledAfterExplicitApproval(parent,lease,GoogleForegroundProvider.CALENDAR,origin){true})
            val read=checkNotNull(readPermission.load(parent,lease,GoogleForegroundProvider.CALENDAR,binding.tripUid))
            val scope=GoogleCalendarForegroundWritePermission.Scope(binding,origin,read)
            var lookups=0
            var inject=false
            lateinit var writer:GoogleCalendarForegroundWritePermission
            writer=GoogleCalendarForegroundWritePermission(routes,readPermission){
                if(inject && ++lookups==2)assertTrue(writer.disable(scope))
                owner
            }
            assertTrue(writer.enabledAfterExplicitApproval(checkNotNull(writer.beginExplicitEnrollment(scope){true}),{true}){true})
            val first=checkNotNull(writer.load(scope){true})
            assertTrue(writer.current(first){true})
            // The second verifiedBinding lookup happens after the first exact writer lease check.
            inject=true
            assertFalse(writer.current(first){true})
            assertEquals(2,lookups)
            inject=false
            assertTrue(readPermission.current(read))
            assertNull(writer.load(scope){true})
            assertTrue(writer.enabledAfterExplicitApproval(checkNotNull(writer.beginExplicitEnrollment(scope){true}),{true}){true})
            val next=checkNotNull(writer.load(scope){true})
            assertNotEquals(first.lease.generation,next.lease.generation)
            assertFalse(writer.current(first){true})
            assertTrue(writer.current(next){true})
        }finally{dir.deleteRecursively()}
    }
}
