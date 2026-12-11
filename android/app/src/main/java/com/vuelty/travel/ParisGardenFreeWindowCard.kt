package com.vuelty.travel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface GardenGapCheck {
    data object Waiting : GardenGapCheck
    data object Loading : GardenGapCheck
    data object Unavailable : GardenGapCheck
    data class Fit(val visit: DayPreviewActivity, val checkedAt: Instant, val approval: ReviewedGardenVisit?) : GardenGapCheck
}

@Composable
internal fun ParisGardenFreeWindowCard(
    repository: TripRepository, workspace: CalendarWorkspace, day: LocalDate,
    slot: SavedDayAvailability.Slot, runtime: ParisGardenReviewRuntime, saving: Boolean,
    onReview: (ReviewedGardenVisit) -> Unit,
) {
    val length = ParisGardenVisitLength.STANDARD
    if (slot.minutes.toLong() < length.minutes || slot.start.zone != parisReviewZone ||
        parisTripEvidenceScope(workspace.trip, day, runtime.now()) != ParisTripEvidenceScope.ELIGIBLE
    ) return
    val scope = rememberCoroutineScope()
    val title = stringResource(R.string.itinerary_garden_title)
    var check by remember(workspace.trip.id, workspace.calendar.revision, day, slot) {
        mutableStateOf<GardenGapCheck>(GardenGapCheck.Waiting)
    }
    LaunchedEffect(check, runtime) {
        val fit = check as? GardenGapCheck.Fit ?: return@LaunchedEffect
        val until = minOf(fit.checkedAt.plusSeconds(600), fit.visit.startsAt.toInstant())
        delay(Duration.between(runtime.now(), until).toMillis().coerceAtLeast(0))
        check = GardenGapCheck.Waiting
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(enabled = !saving && check != GardenGapCheck.Loading, onClick = {
            check = GardenGapCheck.Loading
            scope.launch {
                check = try {
                    withContext(Dispatchers.IO) { checkGardenGap(repository, workspace, day, slot, title, runtime) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    GardenGapCheck.Unavailable
                }
            }
        }) { Text(stringResource(R.string.itinerary_ask_gap_garden)) }
        Text(stringResource(R.string.itinerary_ask_gap_garden_scope), style = MaterialTheme.typography.bodySmall)
        when (val result = check) {
            GardenGapCheck.Waiting -> Unit
            GardenGapCheck.Loading -> Text(stringResource(R.string.itinerary_preview_loading))
            GardenGapCheck.Unavailable -> Text(stringResource(R.string.itinerary_ask_gap_garden_unavailable))
            is GardenGapCheck.Fit -> {
                val clock = DateTimeFormatter.ofPattern("HH:mm XXX")
                Text(stringResource(
                    R.string.itinerary_ask_gap_garden_fit,
                    result.visit.startsAt.format(clock), result.visit.endsAt.format(clock),
                ))
                result.approval?.takeIf { it.isFresh(runtime.now()) }?.let { approval ->
                    TextButton(enabled = !saving, onClick = { onReview(approval) }) {
                        Text(stringResource(R.string.itinerary_ask_gap_garden_review))
                    }
                }
            }
        }
    }
}

private fun checkGardenGap(
    repository: TripRepository, workspace: CalendarWorkspace, day: LocalDate,
    slot: SavedDayAvailability.Slot, title: String, runtime: ParisGardenReviewRuntime,
): GardenGapCheck {
    val trip = workspace.trip
    val revision = workspace.calendar.revision
    val before = repository.savedDayQuestionSnapshot(trip.id, day, revision) ?: return GardenGapCheck.Unavailable
    val start = slot.start.toInstant()
    val end = slot.end.toInstant()
    if (before.timeline.trip != trip || before.confirmedZone != parisReviewZone ||
        slot.start.zone != parisReviewZone || slot.end.zone != parisReviewZone ||
        slot.start.toLocalDate() != day || start >= end ||
        end > day.plusDays(1).atStartOfDay(parisReviewZone).toInstant() || end <= runtime.now() ||
        parisTripEvidenceScope(trip, day, runtime.now()) != ParisTripEvidenceScope.ELIGIBLE
    ) return GardenGapCheck.Unavailable
    val official = runtime.readHours(day) ?: return GardenGapCheck.Unavailable
    // Check trip, day zone, revision and actual entries again after fetching, before showing a fit.
    if (repository.savedDayQuestionSnapshot(trip.id, day, revision) != before) return GardenGapCheck.Unavailable
    val now = runtime.now()
    if (parisTripEvidenceScope(trip, day, now) != ParisTripEvidenceScope.ELIGIBLE) return GardenGapCheck.Unavailable
    val context = DayPreviewContext(trip.id, revision, day, parisReviewZone)
    val gap = ItineraryTimeWindow(start, end)
    val batch = parisGardenEvidence(official, context, now, title, within = gap)
        ?: return GardenGapCheck.Unavailable
    val reviewed = selectedTripParisDayReview(trip.id, workspace, day, parisReviewZone, before.timeline, batch, now)
    val ready = reviewed.presentation as? ItineraryPresentation.Ready ?: return GardenGapCheck.Unavailable
    val activity = ready.stops.singleOrNull()?.activity ?: return GardenGapCheck.Unavailable
    if (activity.startsAt.toInstant() < start || activity.endsAt.toInstant() > end) return GardenGapCheck.Unavailable
    return GardenGapCheck.Fit(activity, official.checkedAt, ReviewedGardenVisit.fromConfirmedGap(ready, official, gap, now))
}
