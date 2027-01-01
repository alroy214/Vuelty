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

    @Test fun localObservationLifetimeCannotReviveAndManualDismissalDoesNotIssueProviderTicket(){
        val gate=GoogleForegroundLocalObservationGate()
        val eligible=GoogleForegroundEnvironment("trip-one",true,true,false)
        val running=GoogleForegroundTransition().observe(eligible)
        val first=checkNotNull(gate.observe(running.environment))
        assertTrue(gate.current(first))
        val retried=running.retry(GoogleForegroundProvider.CALENDAR)
        assertSame(first,gate.observe(retried.environment))
        val manual=retried.observe(eligible.copy(manualOwner=true))
        assertNull(gate.observe(manual.environment));assertFalse(gate.current(first))
        val dismissed=manual.observe(eligible)
        assertNull(dismissed.drive);assertNull(dismissed.calendar)
        val second=checkNotNull(gate.observe(dismissed.environment))
        assertNotSame(first,second);assertTrue(gate.current(second))
        val offline=dismissed.observe(eligible.copy(validatedNetwork=false))
        assertNull(gate.observe(offline.environment));assertFalse(gate.current(second))
        val resumed=offline.observe(eligible)
        val third=checkNotNull(gate.observe(resumed.environment));assertNotSame(second,third)
        assertNull(gate.observe(eligible.copy(resumed=false)));assertFalse(gate.current(third))
        val fourth=checkNotNull(gate.observe(eligible));assertNotSame(first,fourth)
        val another=checkNotNull(gate.observe(eligible.copy(tripUid="trip-two")))
        assertFalse(gate.current(fourth));assertTrue(gate.current(another))
    }

    @Test fun workbookLocalObservationSurvivesOfflineAndRetiresOnManualOrTripBoundary(){
        val gate=GoogleWorkbookLocalObservationGate()
        val offline=GoogleForegroundEnvironment("trip-one",true,false,false)
        val first=checkNotNull(gate.observe(offline))
        assertTrue(gate.current(first))
        assertNull(GoogleForegroundTransition().observe(offline).drive)
        assertSame(first,gate.observe(offline.copy(validatedNetwork=true)))
        assertSame(first,gate.observe(offline))
        assertNull(gate.observe(offline.copy(manualOwner=true)))
        assertFalse(gate.current(first))
        assertNull(gate.observe(offline.copy(manualOwner=true,validatedNetwork=true)))
        val resumed=checkNotNull(gate.observe(offline))
        assertNotSame(first,resumed)
        assertNull(gate.observe(offline.copy(resumed=false)))
        assertFalse(gate.current(resumed))
        val reopened=checkNotNull(gate.observe(offline))
        val switched=checkNotNull(gate.observe(offline.copy(tripUid="trip-two")))
        assertFalse(gate.current(reopened));assertTrue(gate.current(switched))
        assertNull(gate.observe(offline.copy(tripUid=null)))
        assertFalse(gate.current(switched))
    }
    @Test fun workbookDirtyAndUnknownStatusCannotExposeUnsafeProviderAction(){
        val card=GoogleForegroundCard(GoogleForegroundProvider.DRIVE,true,false,false,
            GoogleForegroundStatus.WAITING,{}, {}, {})
        assertTrue(card.workbookActionsHeld)
        assertTrue(card.copy(workbookLocalStatus=TripWorkbookLocalOutboxStatus.Unavailable).workbookActionsHeld)
        assertTrue(card.copy(workbookLocalStatus=TripWorkbookLocalOutboxStatus.HeldForReview).workbookActionsHeld)
        assertTrue(card.copy(workbookLocalStatus=TripWorkbookLocalOutboxStatus.Pending("id","base","local","version")).workbookActionsHeld)
        assertFalse(card.copy(workbookLocalStatus=TripWorkbookLocalOutboxStatus.Unchanged).workbookActionsHeld)
        assertFalse(card.copy(optedIn=false).workbookActionsHeld)
        assertFalse(card.copy(provider=GoogleForegroundProvider.CALENDAR).workbookActionsHeld)
    }

    @Test fun localAttentionDoesNotClaimRemoteSuccessOrFollowDriveOrDisabledCalendar(){
        val base=GoogleForegroundCard(GoogleForegroundProvider.CALENDAR,true,false,false,
            GoogleForegroundStatus.UNCHANGED,{}, {}, {})
        assertFalse(base.needsAttention);assertFalse(base.reviewAvailable)
        val changed=base.copy(localOutboxStatus=TripCalendarLocalOutboxStatus.ChangesToReview(2))
        assertEquals(GoogleForegroundStatus.UNCHANGED,changed.status)
        assertTrue(changed.needsAttention);assertTrue(changed.reviewAvailable)
        assertEquals(GoogleForegroundLocalAttention.CHANGES,changed.localAttention)
        assertFalse(changed.copy(optedIn=false).needsAttention)
        assertNull(changed.copy(forgetFailed=true).localAttention)
        assertNull(changed.copy(provider=GoogleForegroundProvider.DRIVE).localAttention)
        for(result in listOf(TripCalendarLocalOutboxStatus.NoLocalChanges,TripCalendarLocalOutboxStatus.NoEstablishedMirrors,
            TripCalendarLocalOutboxStatus.Unavailable)){
            assertFalse(base.copy(localOutboxStatus=result).needsAttention)
        }
        assertEquals(GoogleForegroundLocalAttention.PENDING,base.copy(localOutboxStatus=TripCalendarLocalOutboxStatus.Held(
            TripCalendarLocalOutboxStatus.Reason.PENDING_MUTATION)).localAttention)
        assertEquals(GoogleForegroundLocalAttention.INBOUND,base.copy(localOutboxStatus=TripCalendarLocalOutboxStatus.Held(
            TripCalendarLocalOutboxStatus.Reason.INBOUND_REVIEW)).localAttention)
        assertEquals(GoogleForegroundLocalAttention.HELD,base.copy(localOutboxStatus=TripCalendarLocalOutboxStatus.Held(
            TripCalendarLocalOutboxStatus.Reason.ROW_UNAVAILABLE)).localAttention)
        assertTrue(changed.copy(status=GoogleForegroundStatus.RECONNECT).needsAttention)
        assertEquals(GoogleForegroundStatus.RECONNECT,changed.copy(status=GoogleForegroundStatus.RECONNECT).status)
    }

    @Test fun writerSingleAdmissionHoldsFailureAndOnlyNewExplicitGenerationResetsIt(){
        val gate=GoogleCalendarWriterAdmission()
        assertTrue(gate.begin("first"));assertFalse(gate.begin("first"))
        gate.complete("first",true);assertTrue(gate.begin("first"))
        gate.complete("first",false)
        assertTrue(gate.held("first"));assertFalse(gate.begin("first"))
        assertTrue(gate.begin("second"));assertFalse(gate.held("second"))
        gate.complete("first",false);assertFalse(gate.held("second"))
        gate.complete("second",true);assertTrue(gate.begin("second"))
    }

}
