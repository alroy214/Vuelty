package com.vuelty.travel

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal data class SelectedTripDay(val tripTitle: String, val date: LocalDate)

internal sealed interface SelectedDayReviewData {
    data object Loading : SelectedDayReviewData
    data object Stale : SelectedDayReviewData
    data object Unavailable : SelectedDayReviewData
    data object ZoneMissing : SelectedDayReviewData
    data class Current(val timeline: TripTimelineSnapshot, val zone: ZoneId) : SelectedDayReviewData
}

internal fun renderStoredDayReview(
    selectedTripId: String, workspace: CalendarWorkspace, date: LocalDate, data: SelectedDayReviewData,
): SelectedTripDayReview {
    val selection = selectedTripDayReview(selectedTripId, workspace, date)
    if (selection.day == null) return selection
    val state = when (data) {
        SelectedDayReviewData.Loading -> ItineraryPresentation.Loading
        SelectedDayReviewData.Stale -> ItineraryPresentation.Stale
        SelectedDayReviewData.Unavailable ->
            ItineraryPresentation.Unavailable(ItineraryPresentation.Reason.LOCAL_READ_FAILED)
        SelectedDayReviewData.ZoneMissing ->
            ItineraryPresentation.Unavailable(ItineraryPresentation.Reason.DAY_ZONE_MISSING)
        is SelectedDayReviewData.Current -> if (
            data.timeline.trip != workspace.trip || data.timeline.revision != workspace.calendar.revision
        ) ItineraryPresentation.Stale else return selectedTripDayReview(selectedTripId, workspace, date, data.zone)
    }
    return selection.copy(presentation = state)
}

internal data class SelectedTripDayReview(
    val day: SelectedTripDay?,
    val presentation: ItineraryPresentation,
)

/**
 * The calendar selection and revision are authoritative for display. A provider request does not
 * supply the current day or zone. Until an independently confirmed zone and matching evidence are
 * available, retain the selected-day label but never show a proposal.
 */
internal fun selectedTripDayReview(
    selectedTripId: String,
    workspace: CalendarWorkspace?,
    date: LocalDate,
    confirmedZone: ZoneId? = null,
    request: ItineraryPreviewRequest? = null,
): SelectedTripDayReview {
    if (workspace == null || workspace.trip.id != selectedTripId || workspace.calendar.revision < 0) {
        return SelectedTripDayReview(null, ItineraryPresentation.Unavailable(
            ItineraryPresentation.Reason.CURRENT_DAY_MISSING
        ))
    }
    val trip = workspace.trip
    if (trip.demo || date !in trip.start..trip.end) {
        return SelectedTripDayReview(null, ItineraryPresentation.Unavailable(
            ItineraryPresentation.Reason.UNSUPPORTED_DAY
        ))
    }
    val selectedDay = SelectedTripDay(trip.title, date)
    if (confirmedZone == null) {
        return SelectedTripDayReview(selectedDay, ItineraryPresentation.Unavailable(
            ItineraryPresentation.Reason.EVIDENCE_MISSING
        ))
    }
    val current = DayPreviewContext(trip.id, workspace.calendar.revision, date, confirmedZone)
    return SelectedTripDayReview(selectedDay, presentDayItinerary(current, request))
}

/** Connect reviewed caller data to the mounted calendar review; neither batch nor timeline sets the zone. */
internal fun selectedTripParisDayReview(
    selectedTripId: String,
    workspace: CalendarWorkspace?,
    date: LocalDate,
    confirmedZone: ZoneId?,
    timeline: TripTimelineSnapshot?,
    batch: ReviewedParisEvidenceBatch?,
    now: Instant,
): SelectedTripDayReview {
    val request = if (workspace != null && confirmedZone != null &&
        workspace.trip.id == selectedTripId && selectedTripId.isNotBlank() &&
        workspace.calendar.revision >= 0 && timeline?.trip == workspace.trip
    ) {
        val scope = DayPreviewContext(selectedTripId, workspace.calendar.revision, date, confirmedZone)
        reviewParisDayRequest(timeline, scope, batch, now)
    } else null
    return selectedTripDayReview(selectedTripId, workspace, date, confirmedZone, request)
}
