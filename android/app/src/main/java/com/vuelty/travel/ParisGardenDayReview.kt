package com.vuelty.travel

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface GardenCheck {
    data object NotRequested : GardenCheck
    data object Loading : GardenCheck
    data object Unsupported : GardenCheck
    data class Read(val selection: SelectedTripDayReview, val checkedAt: Instant) : GardenCheck
}

/** Review-only state. Removing this screen or changing its date/revision cancels and discards it. */
@Composable
internal fun ParisGardenDayReview(
    repository: TripRepository,
    workspace: CalendarWorkspace,
    day: LocalDate,
    data: SelectedDayReviewData,
    onBack: () -> Unit,
) {
    val selectedTrip = workspace.trip.id
    val revision = workspace.calendar.revision
    val title = stringResource(R.string.itinerary_garden_title)
    val scope = rememberCoroutineScope()
    var result by remember(selectedTrip, day, revision) { mutableStateOf<GardenCheck>(GardenCheck.NotRequested) }
    val linkHandler = LocalUriHandler.current
    LaunchedEffect(result) {
        val read = result as? GardenCheck.Read ?: return@LaunchedEffect
        delay(Duration.between(Instant.now(), read.checkedAt.plusSeconds(600)).toMillis().coerceAtLeast(0))
        result = GardenCheck.NotRequested
    }
    val baseline = renderStoredDayReview(selectedTrip, workspace, day, data)
    val selection = when (val current = result) {
        GardenCheck.Loading -> baseline.copy(presentation = ItineraryPresentation.Loading)
        is GardenCheck.Read -> current.selection
        else -> baseline
    }
    SelectedTripDayReviewScreen(selection, onBack) {
        Column {
            Text(stringResource(R.string.itinerary_garden_scope))
            TextButton(
                enabled = result != GardenCheck.Loading,
                onClick = {
                    result = GardenCheck.Loading
                    scope.launch {
                        result = try {
                            withContext(Dispatchers.IO) {
                                readGardenReview(repository, workspace, day, title)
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
                is GardenCheck.Read -> Text(stringResource(R.string.itinerary_garden_published_hours))
                GardenCheck.Unsupported -> Text(stringResource(R.string.itinerary_garden_unavailable))
                else -> Unit
            }
            ParisDirectedWalkCard(repository, workspace, day)
        }
    }
}

private fun readGardenReview(
    repository: TripRepository,
    workspace: CalendarWorkspace,
    day: LocalDate,
    title: String,
): GardenCheck {
    // Session-only confirmation accompanies the action; a contradictory stored zone wins.
    val current = repository.selectedDayReviewData(
        workspace.trip.id, day, workspace.calendar.revision, parisReviewZone,
    ) as? SelectedDayReviewData.Current ?: return GardenCheck.Unsupported
    if (current.zone != parisReviewZone || current.timeline.trip != workspace.trip || workspace.trip.demo) {
        return GardenCheck.Unsupported
    }
    val official = OfficialParisGardenHours().read(day) ?: return GardenCheck.Unsupported
    // Check the exact selected Room revision after the network wait as well.
    val rechecked = repository.selectedDayReviewData(
        workspace.trip.id, day, workspace.calendar.revision, parisReviewZone,
    )
    if (rechecked != current) return GardenCheck.Unsupported
    val now = Instant.now()
    val context = DayPreviewContext(workspace.trip.id, workspace.calendar.revision, day, current.zone)
    val batch = parisGardenEvidence(official, context, now, title) ?: return GardenCheck.Unsupported
    return GardenCheck.Read(
        selectedTripParisDayReview(workspace.trip.id, workspace, day, current.zone, current.timeline, batch, now),
        official.checkedAt,
    )
}
