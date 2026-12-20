package com.vuelty.travel

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
internal fun SelectedTripDayReviewScreen(
    selection: SelectedTripDayReview,
    onBack: () -> Unit,
    calendarQuestion: (@Composable () -> Unit)? = null,
    discovery: List<TitledDiscoveryOccurrence> = emptyList(),
    plannerContent: (@Composable () -> Unit)? = null,
    sourceContent: (@Composable () -> Unit)? = null,
) {
    BackHandler(onBack = onBack)
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 12.dp)) {
            TextButton(onClick = onBack) {
                Text(stringResource(R.string.itinerary_preview_back_to_schedule))
            }
            DayItineraryPreview(
                state = selection.presentation,
                selectedTripDay = selection.day,
                modifier = Modifier.weight(1f),
                calendarQuestion = if (selection.day != null) calendarQuestion else null,
                discovery = if (selection.day != null) discovery else emptyList(),
                sourceContent = sourceContent,
                plannerContent = if (selection.day != null) plannerContent else null,
            )
        }
    }
}

/** Read-only surface. No saved state or refresh/write callback. */
@Composable
internal fun DayItineraryPreview(
    current: DayPreviewContext?,
    request: ItineraryPreviewRequest?,
    modifier: Modifier = Modifier,
) {
    // Deliberately recheck current context at render, rather than retaining old ready content.
    DayItineraryPreview(state = presentDayItinerary(current, request), modifier = modifier)
}

@Composable
internal fun DayItineraryPreview(
    state: ItineraryPresentation,
    selectedTripDay: SelectedTripDay? = null,
    modifier: Modifier = Modifier,
    calendarQuestion: (@Composable () -> Unit)? = null,
    discovery: List<TitledDiscoveryOccurrence> = emptyList(),
    sourceContent: (@Composable () -> Unit)? = null,
    plannerContent: (@Composable () -> Unit)? = null,
) {
    LazyColumn(
        modifier = modifier.fillMaxSize().testTag("selected-day-review-list"),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text(stringResource(R.string.itinerary_preview_title), Modifier.semantics { heading() },
                style = MaterialTheme.typography.headlineSmall)
            selectedTripDay?.let { selected ->
                val date = selected.date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL))
                Text(
                    stringResource(R.string.itinerary_preview_selected_day, selected.tripTitle, date),
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            Text(stringResource(R.string.itinerary_preview_read_only), style = MaterialTheme.typography.bodyMedium)
        }
        if (plannerContent != null) item { plannerContent() }
        if (calendarQuestion != null) item { calendarQuestion() }
        if (discovery.isNotEmpty()) item { SelectedDayDiscoveryCard(discovery) }
        if (sourceContent != null) item { sourceContent() }
        when (state) {
            ItineraryPresentation.Loading -> item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.itinerary_preview_loading))
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
            ItineraryPresentation.Stale -> item { Text(stringResource(R.string.itinerary_preview_stale)) }
            is ItineraryPresentation.Unavailable -> {
                item { Text(stringResource(state.reason.message())) }
                if (state.sourcedVisits.isNotEmpty()) item { SourcedVisitLinks(state.sourcedVisits) }
            }
            is ItineraryPresentation.Ready -> {
                item {
                    val date = state.day.date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL))
                    Text(stringResource(R.string.itinerary_preview_day, date, state.day.zone.id),
                        style = MaterialTheme.typography.titleMedium)
                }
                itemsIndexed(state.stops, key = { _, stop -> stop.activity.occurrenceId }) { index, stop ->
                    PreviewStop(index, stop)
                }
                item {
                    Text(stringResource(R.string.itinerary_preview_route_note),
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun SourcedVisitLinks(visits: List<SourcedVisit>) {
    val uriHandler = LocalUriHandler.current
    Column {
        Text(
            stringResource(R.string.itinerary_preview_sources_without_route),
            Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleSmall,
        )
        visits.forEach { visit ->
            TextButton(onClick = { uriHandler.openUri(visit.source.toString()) }) { Text(visit.name) }
        }
    }
}

@Composable
private fun PreviewStop(index: Int, stop: ItineraryPresentation.Stop) {
    val time = DateTimeFormatter.ofPattern("HH:mm XXX")
    val activity = stop.activity
    val availability = when (activity.admission) {
        ProposalAdmission.AVAILABILITY_VERIFIED -> R.string.itinerary_preview_verified
        ProposalAdmission.WALK_IN_NOT_GUARANTEED -> R.string.itinerary_preview_walk_in
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stop.name ?: stringResource(R.string.itinerary_preview_unnamed_stop, index + 1),
                Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.itinerary_preview_time_range,
                activity.startsAt.format(time), activity.endsAt.format(time)))
            Text(stringResource(availability), style = MaterialTheme.typography.bodySmall)
        }
    }
}

private fun ItineraryPresentation.Reason.message(): Int = when (this) {
    ItineraryPresentation.Reason.CURRENT_DAY_MISSING -> R.string.itinerary_preview_day_missing
    ItineraryPresentation.Reason.EVIDENCE_MISSING -> R.string.itinerary_preview_evidence_missing
    ItineraryPresentation.Reason.DAY_ZONE_MISSING -> R.string.itinerary_preview_zone_missing
    ItineraryPresentation.Reason.LOCAL_READ_FAILED -> R.string.itinerary_preview_local_read_failed
    ItineraryPresentation.Reason.UNSUPPORTED_DAY -> R.string.itinerary_preview_unsupported
    ItineraryPresentation.Reason.BOOKING_TIME_UNKNOWN -> R.string.itinerary_preview_booking_time
    ItineraryPresentation.Reason.BOOKING_PLACE_UNKNOWN -> R.string.itinerary_preview_booking_place
    ItineraryPresentation.Reason.ROUTE_UNKNOWN -> R.string.itinerary_preview_route_unknown
    ItineraryPresentation.Reason.NO_VERIFIED_ACTIVITIES -> R.string.itinerary_preview_no_verified
}
