package com.vuelty.travel

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class GoogleForegroundTriggerTest {
    @Test fun actualForegroundNetworkTripAndManualRetryEdgesOnly(){
        val offline=GoogleForegroundEnvironment("trip-one",true,false,false)
        val initial=GoogleForegroundTransition().observe(offline)
        assertNull(initial.drive);assertNull(initial.calendar)
        val connected=offline.copy(validatedNetwork=true)
        val first=initial.observe(connected)
        assertNotNull(first.drive);assertNotNull(first.calendar)
        assertEquals(first,first.observe(connected))
        val retry=first.retry(GoogleForegroundProvider.DRIVE)
        assertNotEquals(first.drive,retry.drive);assertEquals(first.calendar,retry.calendar)
        val cancelled=retry.cancel(GoogleForegroundProvider.DRIVE)
        assertNull(cancelled.drive);assertEquals(retry.calendar,cancelled.calendar)
        assertEquals(cancelled,cancelled.observe(connected))
        val stopped=cancelled.observe(connected.copy(resumed=false))
        assertNull(stopped.drive);assertNull(stopped.calendar);assertEquals(stopped,stopped.retry(GoogleForegroundProvider.DRIVE))
        val resumed=stopped.observe(connected)
        assertNotEquals(first.drive,resumed.drive)
        val switched=resumed.observe(connected.copy(tripUid="trip-two"))
        assertEquals("trip-two",switched.drive!!.tripUid)
        assertNotEquals(resumed.calendar,switched.calendar)
        val dropped=switched.observe(switched.environment.copy(validatedNetwork=false))
        assertNull(dropped.drive)
        val reconnected=dropped.observe(dropped.environment.copy(validatedNetwork=true))
        assertNotEquals(switched.drive,reconnected.drive)
    }
    @Test fun manualOwnershipConsumesCoincidentNetworkEdgesAndNeverRestartsOnDismissal(){
        val env=GoogleForegroundEnvironment("trip-one",true,true,false)
        val running=GoogleForegroundTransition().observe(env)
        val manual=running.observe(env.copy(manualOwner=true))
        assertNull(manual.drive);assertNull(manual.calendar)
        val off=manual.observe(manual.environment.copy(validatedNetwork=false))
        val on=off.observe(off.environment.copy(validatedNetwork=true))
        assertNull(on.drive)
        val dismissed=on.observe(env)
        assertNull(dismissed.drive);assertNull(dismissed.calendar)
        assertEquals(dismissed,dismissed.observe(env))
        assertNotNull(dismissed.retry(GoogleForegroundProvider.CALENDAR).calendar)
        assertNotNull(dismissed.observe(env.copy(validatedNetwork=false)).observe(env).drive)
    }
    @Test fun staleOrResolvingAuthorizationNeverAllowsAutomaticProviderRead(){
        val scope="https://www.googleapis.com/auth/drive.file"
        for((active,resolution,scopes,serverCode) in listOf(
            listOf(false,false,listOf(scope),false),listOf(true,true,listOf(scope),false),
            listOf(true,false,listOf(scope,"foreign"),false),listOf(true,false,listOf(scope),true)
        )){
            @Suppress("UNCHECKED_CAST")
            assertNotEquals(GoogleForegroundAuthDisposition.AUTHORIZED,foregroundAuthDisposition(
                active as Boolean,resolution as Boolean,scopes as List<String>,scope,serverCode as Boolean))
        }
        assertEquals(GoogleForegroundAuthDisposition.AUTHORIZED,foregroundAuthDisposition(true,false,listOf(scope),scope,false))
    }
    @Test fun lateCancellationDiscardsResultAndManualLaneWaitsForPriorRead()=runBlocking {
        var allowed=true
        val entered=CompletableDeferred<Unit>();val finish=CompletableDeferred<Unit>()
        val read=async(start=CoroutineStart.UNDISPATCHED){
            GoogleForegroundReadArbiter.read({allowed}){entered.complete(Unit);finish.await();42}
        }
        entered.await()
        allowed=false
        val token=Any();val manual=async(start=CoroutineStart.UNDISPATCHED){
            GoogleForegroundReadArbiter.acquireManual(token);true
        }
        assertFalse(manual.isCompleted)
        finish.complete(Unit)
        assertNull(read.await());assertTrue(manual.await())
        GoogleForegroundReadArbiter.releaseManual(token)
        assertNull(GoogleForegroundReadArbiter.read({false}){error("stale work")})
        assertEquals(7,GoogleForegroundReadArbiter.read({true}){7})
    }
}
