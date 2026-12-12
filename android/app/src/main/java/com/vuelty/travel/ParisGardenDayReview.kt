package com.vuelty.travel

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.FilterChip
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Source and clock boundary; the ordinary composition uses the real fixed HTTPS origin. */
internal class ParisGardenReviewRuntime(
    val now: () -> Instant = Instant::now,
    val readHours: (LocalDate) -> PublishedParisGardenHours? = OfficialParisGardenHours()::read,
)

internal val LocalParisGardenReviewRuntime = staticCompositionLocalOf { ParisGardenReviewRuntime() }

private sealed interface GardenCheck {
    data object NotRequested : GardenCheck
    data object Loading : GardenCheck
    data object Unsupported : GardenCheck
    data class Read(
        val selection: SelectedTripDayReview,
        val checkedAt: Instant,
        val published: PublishedParisGardenHours,
    ) : GardenCheck
}

/** Review-only state. Removing this screen or changing its date/revision cancels and discards it. */
@Composable
internal fun ParisGardenDayReview(
    repository: TripRepository,
    workspace: CalendarWorkspace,
    day: LocalDate,
    data: SelectedDayReviewData,
    saving: Boolean,
    discovery: List<TitledDiscoveryOccurrence> = emptyList(),
    onApproved: (ReviewedGardenVisit) -> Unit,
    onPairApproved: (ReviewedParisWalkPair) -> Unit,
    onBack: () -> Unit,
) {
    val runtime = LocalParisGardenReviewRuntime.current
    val selectedTrip = workspace.trip.id
    val revision = workspace.calendar.revision
    val title = stringResource(R.string.itinerary_garden_title)
    val scope = rememberCoroutineScope()
    var result by remember(selectedTrip, day, revision) { mutableStateOf<GardenCheck>(GardenCheck.NotRequested) }
    var pending by remember(selectedTrip, day, revision) { mutableStateOf<ReviewedGardenVisit?>(null) }
    var length by remember(selectedTrip, day, revision) { mutableStateOf(ParisGardenVisitLength.STANDARD) }
    var walkingBudget by remember(selectedTrip, day, revision) { mutableStateOf(ParisWalkBudget.NO_LIMIT) }
    var checkTuileries by remember(selectedTrip, day, revision) { mutableStateOf(false) }
    val linkHandler = LocalUriHandler.current
    LaunchedEffect(result, runtime) {
        val read = result as? GardenCheck.Read ?: return@LaunchedEffect
        delay(Duration.between(runtime.now(), read.checkedAt.plusSeconds(600)).toMillis().coerceAtLeast(0))
        result = GardenCheck.NotRequested
    }
    val baseline = renderStoredDayReview(selectedTrip, workspace, day, data)
    val selection = when (val current = result) {
        GardenCheck.Loading -> baseline.copy(presentation = ItineraryPresentation.Loading)
        is GardenCheck.Read -> current.selection
        else -> baseline
    }
    val reviewed = result as? GardenCheck.Read
    val ready = selection.presentation as? ItineraryPresentation.Ready
    val approval = if (reviewed == null || ready == null) null
    else ReviewedGardenVisit.from(ready, reviewed.checkedAt, runtime.now())
    SelectedTripDayReviewScreen(
        selection, { if (!saving) onBack() },
        discovery = discovery,
        calendarQuestion = {
            SavedDayQuestionCard(repository, workspace, day, runtime.now) { slot ->
                ParisGardenFreeWindowCard(repository, workspace, day, slot, runtime, saving) { pending = it }
            }
        },
    ) {
        Column {
            Text(stringResource(R.string.itinerary_garden_scope))
            Text(stringResource(R.string.itinerary_garden_visit_length))
            Row {
                ParisGardenVisitLength.entries.forEach { choice ->
                    FilterChip(
                        selected = length == choice,
                        enabled = !saving && result != GardenCheck.Loading,
                        onClick = {
                            if (length != choice) {
                                length = choice
                                result = GardenCheck.NotRequested
                                pending = null
                            }
                        },
                        label = { Text(stringResource(R.string.itinerary_garden_visit_length_minutes, choice.minutes)) },
                    )
                }
            }
            TextButton(
                enabled = !saving && result != GardenCheck.Loading,
                onClick = {
                    val requestedLength = length
                    result = GardenCheck.Loading
                    scope.launch {
                        result = try {
                            withContext(Dispatchers.IO) {
                                readGardenReview(repository, workspace, day, title, runtime, requestedLength)
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            GardenCheck.Unsupported
                        }
                    }
                },
            ) { Text(stringResource(R.string.itinerary_garden_check)) }
            TextButton(onClick = {
                runCatching { linkHandler.openUri(parisGardenSource.toString()) }
            }) { Text(stringResource(R.string.itinerary_garden_source)) }
            when (result) {
                is GardenCheck.Read -> {
                    Text(stringResource(R.string.itinerary_garden_published_hours))
                    if (ready == null) Text(stringResource(R.string.itinerary_garden_length_does_not_fit_ui))
                }
                GardenCheck.Unsupported -> Text(stringResource(R.string.itinerary_garden_unavailable))
                else -> Unit
            }
            if (approval != null) {
                TextButton(enabled = !saving, onClick = { pending = approval }) {
                    Text(stringResource(R.string.itinerary_approve_review))
                }
            }
            if (saving) Text(stringResource(R.string.itinerary_approve_saving))
            ParisMonceauAlternativeCard(repository, workspace, day, saving) { pending = it }
            ParisPalaisRoyalAlternativeCard(repository, workspace, day, saving)
            ParisDirectedWalkCard(
                repository, workspace, day, approval, ParisWalkTarget.MONCEAU,
                reviewed?.published, length, saving, onPairApproved,
                budget = walkingBudget,
                onBudgetChange = { walkingBudget = it; checkTuileries = false },
                onCompareTuileries = { checkTuileries = true },
            )
            ParisDirectedWalkCard(
                repository, workspace, day, approval, saving = saving, budget = walkingBudget,
                comparisonRequested = checkTuileries, onComparisonConsumed = { checkTuileries = false },
            )
        }
    }
    pending?.let { approvedVisit ->
        val time = DateTimeFormatter.ofPattern("HH:mm")
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(stringResource(R.string.itinerary_approve_title)) },
            text = {
                Text(stringResource(
                    R.string.itinerary_approve_details, approvedVisit.event.title, workspace.trip.title,
                    approvedVisit.day.date.toString(), approvedVisit.timing.start.localTime.format(time),
                    approvedVisit.timing.end.localTime.format(time),
                ))
            },
            dismissButton = {
                TextButton(onClick = { pending = null }) { Text(stringResource(R.string.itinerary_approve_cancel)) }
            },
            confirmButton = {
                TextButton(
                    enabled = !saving,
                    onClick = {
                        pending = null
                        onApproved(approvedVisit)
                    },
                ) { Text(stringResource(R.string.itinerary_approve_confirm)) }
            },
        )
    }
}

private fun readGardenReview(
    repository: TripRepository,
    workspace: CalendarWorkspace,
    day: LocalDate,
    title: String,
    runtime: ParisGardenReviewRuntime,
    length: ParisGardenVisitLength,
): GardenCheck {
    // Session-only confirmation accompanies the action; a contradictory stored zone wins.
    val current = repository.selectedDayReviewData(
        workspace.trip.id, day, workspace.calendar.revision, parisReviewZone,
    ) as? SelectedDayReviewData.Current ?: return GardenCheck.Unsupported
    if (current.zone != parisReviewZone || current.timeline.trip != workspace.trip ||
        parisTripEvidenceScope(current.timeline.trip, day, runtime.now()) != ParisTripEvidenceScope.ELIGIBLE
    ) {
        return GardenCheck.Unsupported
    }
    val official = runtime.readHours(day) ?: return GardenCheck.Unsupported
    // Check the exact selected Room revision after the network wait as well.
    val rechecked = repository.selectedDayReviewData(
        workspace.trip.id, day, workspace.calendar.revision, parisReviewZone,
    )
    if (rechecked != current) return GardenCheck.Unsupported
    val now = runtime.now()
    val context = DayPreviewContext(workspace.trip.id, workspace.calendar.revision, day, current.zone)
    val batch = parisGardenEvidence(official, context, now, title, length) ?: return GardenCheck.Unsupported
    return GardenCheck.Read(
        selectedTripParisDayReview(workspace.trip.id, workspace, day, current.zone, current.timeline, batch, now),
        official.checkedAt, official,
    )
}
