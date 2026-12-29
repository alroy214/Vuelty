package com.vuelty.travel

import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class CanonicalPlanEditorTest {
    private val day=LocalDate.of(2030,4,12)
    private fun endpoint(hour:Int)=DriveSyncEndpoint(day,LocalTime.of(hour,0),ZoneId.of("Etc/UTC"),ZoneOffset.UTC)
    private val trip=DriveSyncTrip("test-trip","Synthetic trip",day,day.plusDays(3),"Test city",1,null,"EUR","A")
    private val event=DriveSyncEvent(trip.tripUid,"event-1",endpoint(9),endpoint(10),"Walk",Category.SIGHTSEEING,DriveTripSyncSchema.lightColor(Category.SIGHTSEEING),"Test city","Park","",DriveSyncStatus.PLAN,DriveSyncPrecision.CONFIRMED,"A",true,4,"VISIT",false,false)
    private val extras=TripSyncExtras.Snapshot(trip.tripUid,trip.startDate,trip.endDate,emptyList(),emptyList(),emptyList())
    private val state=TripSyncCanonicalState(trip.tripUid,"fixture","XLSX","nonce","review","commit-1",1,1,"anchor","payload","projection","version",true,"LOCAL_ONLY")
    private fun current(e:DriveSyncEvent=event)=TripSyncCanonicalRead.Current(state,TripSyncIntegration.Workbook(DriveSyncSnapshot(trip,listOf(e)),extras),emptyMap())
    private fun review(c:TripSyncCanonicalRead.Current,f:CanonicalPlanForm)= (CanonicalPlanEditor.review(c,f) as CanonicalPlanReview.Ready).proposal
    private fun row(c:TripSyncCanonicalRead.Current)=requireNotNull(CanonicalPlanEditor.existing(c.workbook,CanonicalPlanKind.EVENT,event.eventUid))

    @Test fun editedCategoryAndTitlePreserveIdentityAndTime(){
        val c=current();val f=row(c);val proposal=review(c,f.copy(cells=f.cells+mapOf("title" to "Museum","category" to "OTHER")))
        val e=proposal.replacement.core.events.single()
        assertEquals(event.eventUid,e.eventUid);assertEquals(event.start,e.start);assertEquals(event.end,e.end)
        assertEquals("Museum",e.title);assertEquals(5L,e.revision);assertEquals(DriveTripSyncSchema.lightColor(Category.OTHER),e.colorHex)
        assertFalse(proposal.needsProtectionReview);assertEquals(event,c.workbook.core.events.single())
    }
    @Test fun blankDraftAndAlteredIdentityFailClosed(){
        val c=current();val f=requireNotNull(CanonicalPlanEditor.new(c.workbook,CanonicalPlanKind.EVENT,"new-event"))
        assertTrue(CanonicalPlanEditor.review(c,f) is CanonicalPlanReview.Blocked)
        val tampered=row(c).let{it.copy(cells=it.cells+("event_uid" to "other"))}
        assertTrue(CanonicalPlanEditor.review(c,tampered) is CanonicalPlanReview.Blocked)
    }
    @Test fun wrongUtcOffsetAndStaleEditAreRejected(){
        val c=current();val f=row(c)
        assertTrue(CanonicalPlanEditor.review(c,f.copy(cells=f.cells+("start_offset" to "+05:00"))) is CanonicalPlanReview.Blocked)
        val other=current(event.copy(title="Updated",revision=5))
        assertEquals(CanonicalPlanReview.Blocked(CanonicalPlanProblem.STALE_ROW),CanonicalPlanEditor.review(other,f.copy(cells=f.cells+("title" to "Old draft"))))
    }
    @Test fun selectingRouteDoesNotDeleteOrConfirmAlternatives(){
        val c=current();val f=requireNotNull(CanonicalPlanEditor.existing(c.workbook,CanonicalPlanKind.TRIP,trip.tripUid))
        val p=review(c,f.copy(cells=f.cells+("selected_scenario" to "B")))
        assertEquals("B",p.replacement.core.trip.selectedScenario);assertEquals(listOf(event),p.replacement.core.events)
        assertTrue(p.needsProtectionReview);assertFalse(CanonicalPlanEditor.activeEvent(event,"B"))
        assertFalse(CanonicalPlanEditor.activeEvent(event.copy(status=DriveSyncStatus.CANDIDATE),"A"))
        assertFalse(CanonicalPlanEditor.activeEvent(event.copy(status=DriveSyncStatus.CONDITIONAL),"A"))
    }
    @Test fun confirmedAndDeletionRequireProtectionReview(){
        val c=current(event.copy(status=DriveSyncStatus.CONFIRMED));val f=row(c)
        assertTrue(review(c,f.copy(cells=f.cells+("title" to "Change"))).needsProtectionReview)
        val p=review(c,f.copy(deletionRequested=true));assertTrue(p.needsProtectionReview);assertTrue(p.deletionRequested)
        assertTrue(p.replacement.core.events.single().deleted);assertEquals(event.eventUid,p.replacement.core.events.single().eventUid)
    }
    @Test fun exactRepositoryReadbackRequiredBeforeSuccess(){
        val c=current();val f=row(c);val p=review(c,f.copy(cells=f.cells+("title" to "New")))
        assertFalse(CanonicalPlanEditor.verified(p,c))
        val newer=state.copy(committedRevision=2,localCommitKey="commit-2")
        val verified=TripSyncCanonicalRead.Current(newer,p.replacement,emptyMap())
        assertTrue(CanonicalPlanEditor.verified(p,verified))
        assertFalse(CanonicalPlanEditor.verified(p,verified.copy(workbook=p.replacement.copy(core=p.replacement.core.copy(events=listOf(event))))))
        assertFalse(CanonicalPlanEditor.verified(p,verified.copy(state=newer.copy(localCommitKey=state.localCommitKey))))
    }
    @Test fun budgetTotalsNeverMixCurrencies(){
        fun budget(id:String,cur:String,status:String,qty:String,price:String,actual:String)=TripSyncExtras.Row(TripSyncExtras.Kind.BUDGET,trip.tripUid,id,
            mapOf("category" to "OTHER","title" to "Fixture","quantity" to qty,"unit_price" to price,"currency" to cur,"exchange_rate_ils" to "","actual_amount" to actual,"status" to status),1,false)
        val b=extras.copy(budget=listOf(budget("b1","EUR","ESTIMATE","2","5",""),budget("b2","USD","ACTUAL","1","3","4"),budget("b3","USD","REVIEW","1","7","")))
        val totals=canonicalBudgetTotals(TripSyncIntegration.Workbook(DriveSyncSnapshot(trip,listOf(event)),b)).associateBy{it.currency}
        assertEquals(BigDecimal("10"),totals.getValue("EUR").estimate);assertEquals(BigDecimal("4"),totals.getValue("USD").actual)
        assertEquals(BigDecimal("7"),totals.getValue("USD").review)
    }
}
