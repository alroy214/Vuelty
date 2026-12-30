package com.vuelty.travel

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test
import com.vuelty.travel.TripSyncIntegration.Binding
import com.vuelty.travel.TripSyncIntegration.Format
import com.vuelty.travel.TripSyncIntegration.Workbook
import com.vuelty.travel.TripSyncIntegration.Local
import com.vuelty.travel.TripSyncIntegration.Remote
import com.vuelty.travel.TripSyncIntegration.Base
import com.vuelty.travel.TripSyncIntegration.Capabilities
import com.vuelty.travel.TripSyncIntegration.Review
import com.vuelty.travel.TripSyncIntegration.Stage
import com.vuelty.travel.TripSyncExtras.Kind

class TripSyncIntegrationTest {
    private val uid="synthetic-trip"
    private val day=LocalDate.of(2031,6,1)
    private val trip=DriveSyncTrip(uid,"Synthetic",day,day.plusDays(7),"City",2,null,"EUR","ALL")
    private val start=DriveSyncEndpoint(day,LocalTime.of(10,0),ZoneId.of("Europe/Paris"),ZoneOffset.ofHours(2))
    private val end=start.copy(time=LocalTime.of(11,0))
    private val event=DriveSyncEvent(uid,"event-1",start,end,"Visit",Category.SIGHTSEEING,
        DriveTripSyncSchema.lightColor(Category.SIGHTSEEING),"City","","",DriveSyncStatus.PLAN,
        DriveSyncPrecision.PROPOSED,"ALL",true,1,"visit",false,false)
    private val check=TripSyncExtras.Row(Kind.CHECK,uid,"check-1",mapOf("title" to "Prepare",
        "status" to "OPEN","scenario" to "ALL","due_date" to "","notes" to ""),1,false)
    private val binding=Binding(uid,"synthetic-file",Format.GOOGLE_SHEETS,"nonce-1")
    private fun book(e: List<DriveSyncEvent> = listOf(event),checks: List<TripSyncExtras.Row> = listOf(check)) =
        Workbook(DriveSyncSnapshot(trip,e),TripSyncExtras.Snapshot(uid,day,trip.endDate,emptyList(),emptyList(),checks))
    private fun local(w: Workbook=book(), revision: Long=7) = Local(revision,w)
    private fun remote(w: Workbook=book(),token: String="revision-1",file: String=binding.selectedFileId) =
        Remote(file,binding.format,token,w)
    private fun review(l: Local=local(),r: Remote=remote(),b: Base=Base(binding,book())) =
        TripSyncIntegration.review(binding,7,b,l,r)
    private fun approved()=Capabilities(true,true,true,true,true,true,true)

    @Test fun unchangedWorkbookRequestsNoWrite() {
        assertTrue(review() is Review.NoChange)
        assertTrue(review(local(book(listOf(event.copy(revision=2))))) is Review.NoChange)
    }

    @Test fun combinedIndependentEditsProduceOnlyReviewedProposal() {
        val l=local(book(listOf(event.copy(title="Edited locally"))))
        val r=remote(book(checks=listOf(check.copy(fields=check.fields+("notes" to "Edited remotely")))))
        val review=review(l,r) as Review.Required
        val p=review.proposal
        assertTrue(p.needsLocalWrite && p.needsRemoteWrite)
        assertEquals("Edited locally",p.merged.core.events.single().title)
        assertEquals("Edited remotely",p.merged.extras.checklist.single().fields["notes"])
        assertEquals(64,p.reviewKey.length)
        val blocked=TripSyncIntegration.stage(p.reviewKey,p,binding,Base(binding,book()),l,r) as Stage.Blocked
        assertTrue("DURABLE_OUTBOX" in blocked.reasons)
        val prepared=TripSyncIntegration.stage(p.reviewKey,p,binding,Base(binding,book()),l,r,approved())
        assertEquals(Stage.Prepared(p),prepared) // descriptor only; no transport or storage invocation
    }

    @Test fun mixedConflictStopsAllOtherwiseValidWrites() {
        val l=local(book(listOf(event.copy(title="Left title")),
            listOf(check.copy(fields=check.fields+("notes" to "Safe local edit")))))
        val r=remote(book(listOf(event.copy(title="Right title"))))
        val bad=review(l,r) as Review.Blocked
        assertEquals(setOf("CORE_CONFLICT"),bad.reasons)
        val leftCheck=check.copy(fields=check.fields+("title" to "Left"))
        val rightCheck=check.copy(fields=check.fields+("title" to "Right"))
        val l2=local(book(listOf(event.copy(title="Safe local edit")),listOf(leftCheck)))
        val r2=remote(book(checks=listOf(rightCheck)))
        assertTrue("EXTRAS_CONFLICT" in (review(l2,r2) as Review.Blocked).reasons)
    }

    @Test fun exactFileAndTripLevelRevisionAreRequired() {
        assertEquals(setOf("SELECTED_FILE_MISMATCH"),(review(r=remote(file="other-file")) as Review.Blocked).reasons)
        assertEquals(setOf("STALE_LOCAL_TRIP_REVISION"),(review(l=local(revision=8)) as Review.Blocked).reasons)
        val foreign=Base(binding.copy(selectionNonce="different"),book())
        assertEquals(setOf("SELECTED_FILE_MISMATCH"),(review(b=foreign) as Review.Blocked).reasons)
    }

    @Test fun staleReviewAndSameRevisionContentChangeBlocksStage() {
        val l=local(book(listOf(event.copy(title="Changed locally"))))
        val r=remote()
        val p=(review(l,r) as Review.Required).proposal
        val b=Base(binding,book())
        assertEquals(Stage.Blocked(setOf("REVIEW_STALE")),
            TripSyncIntegration.stage(p.reviewKey,p,binding,b,l,remote(token="revision-2"),approved()))
        val altered=local(book(listOf(event.copy(title="Changed again"))))
        assertEquals(Stage.Blocked(setOf("REVIEW_STALE")),
            TripSyncIntegration.stage(p.reviewKey,p,binding,b,altered,r,approved()))
        assertEquals(Stage.Blocked(setOf("APPROVAL_MISMATCH")),
            TripSyncIntegration.stage("other-key",p,binding,b,l,r,approved()))
    }

    @Test fun unionAcrossEventAndExtraTablesCannotExceedLimit() {
        val empty=book(emptyList(),emptyList())
        val l=local(book(List(260) { event.copy(eventUid="e-$it") },emptyList()))
        val r=remote(book(emptyList(),List(260) { check.copy(uid="c-$it") }))
        assertEquals(setOf("WORKBOOK_LIMIT"),(review(l,r,Base(binding,empty)) as Review.Blocked).reasons)
    }
}
