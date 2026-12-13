package com.vuelty.travel

import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SelectedTripDayReviewTest {
    private val day = LocalDate.of(2026, 12, 10)
    private val zone = ZoneId.of("Europe/Paris")
    private val trip = Trip(
        id = "selected",
        title = "Current trip",
        destinations = "A user-entered destination",
        start = day.minusDays(1),
        end = day.plusDays(1),
    )
    private val workspace = CalendarWorkspace(trip, CalendarSnapshot(8, emptyList()), emptyList())
    private val request = ItineraryPreviewRequest.Loading(DayPreviewContext(trip.id, 8, day, zone))

    @Test fun actualSelectedDayKeepsItsLabelWithoutEvidence() {
        val result = selectedTripDayReview(trip.id, workspace, day)
        assertEquals(SelectedTripDay(trip.title, day), result.day)
        assertEquals(unavailable(ItineraryPresentation.Reason.EVIDENCE_MISSING), result.presentation)
    }

    @Test fun aRequestZoneIsNotProofOfTheCurrentZone() {
        val result = selectedTripDayReview(trip.id, workspace, day, request = request)
        assertEquals(unavailable(ItineraryPresentation.Reason.EVIDENCE_MISSING), result.presentation)
    }

    @Test fun wrongOrMissingWorkspaceDoesNotExposeAnotherTrip() {
        for (result in listOf(
            selectedTripDayReview("another-trip", workspace, day, zone, request),
            selectedTripDayReview(trip.id, null, day, zone, request),
        )) {
            assertNull(result.day)
            assertEquals(unavailable(ItineraryPresentation.Reason.CURRENT_DAY_MISSING), result.presentation)
        }
    }

    @Test fun demoAndDaysOutsideTripAreNotActualReviews() {
        val demoWorkspace = workspace.copy(trip = trip.copy(demo = true))
        for (result in listOf(
            selectedTripDayReview(trip.id, demoWorkspace, day, zone, request),
            selectedTripDayReview(trip.id, workspace, trip.end.plusDays(1), zone, request),
        )) {
            assertNull(result.day)
            assertEquals(unavailable(ItineraryPresentation.Reason.UNSUPPORTED_DAY), result.presentation)
        }
    }

    @Test fun calendarRevisionDayAndIndependentlyConfirmedZoneCanInvalidateRequest() {
        val changed = workspace.copy(calendar = workspace.calendar.copy(revision = 9))
        for (result in listOf(
            selectedTripDayReview(trip.id, changed, day, zone, request),
            selectedTripDayReview(trip.id, workspace, day.plusDays(1), zone, request),
            selectedTripDayReview(trip.id, workspace, day, ZoneOffset.UTC, request),
        )) {
            assertEquals(ItineraryPresentation.Stale, result.presentation)
        }
        assertEquals(ItineraryPresentation.Loading,
            selectedTripDayReview(trip.id, workspace, day, zone, request).presentation)
    }

    @Test fun storedDayReportsMissingZoneRatherThanMissingProviderEvidence() {
        val missing = renderStoredDayReview(trip.id, workspace, day, SelectedDayReviewData.ZoneMissing)
        assertEquals(SelectedTripDay(trip.title, day), missing.day)
        assertEquals(unavailable(ItineraryPresentation.Reason.DAY_ZONE_MISSING), missing.presentation)
        val current = SelectedDayReviewData.Current(TripTimelineSnapshot(trip, 8, emptyList()), zone)
        assertEquals(unavailable(ItineraryPresentation.Reason.EVIDENCE_MISSING),
            renderStoredDayReview(trip.id, workspace, day, current).presentation)
    }

    @Test fun storedDayRejectsAnotherRevisionAndShowsLocalReadFailuresHonestly() {
        val old = SelectedDayReviewData.Current(TripTimelineSnapshot(trip, 7, emptyList()), zone)
        assertEquals(ItineraryPresentation.Stale,
            renderStoredDayReview(trip.id, workspace, day, old).presentation)
        assertEquals(unavailable(ItineraryPresentation.Reason.LOCAL_READ_FAILED),
            renderStoredDayReview(trip.id, workspace, day, SelectedDayReviewData.Unavailable).presentation)
    }

    private fun unavailable(reason: ItineraryPresentation.Reason) =
        ItineraryPresentation.Unavailable(reason)
}
