package com.vuelty.travel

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
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface WalkCheck {
    data object NotRequested : WalkCheck
    data object Loading : WalkCheck
    data object Unavailable : WalkCheck
    data class Ready(val evidence: ParisDirectedWalkReview) : WalkCheck
}

@Composable
internal fun ParisDirectedWalkCard(repository: TripRepository, workspace: CalendarWorkspace, day: LocalDate) {
    val selected = DayPreviewContext(workspace.trip.id, workspace.calendar.revision, day, parisReviewZone)
    val job = rememberCoroutineScope()
    val uri = LocalUriHandler.current
    var result by remember(selected) { mutableStateOf<WalkCheck>(WalkCheck.NotRequested) }
    LaunchedEffect(result, selected) {
        val read = (result as? WalkCheck.Ready)?.evidence ?: return@LaunchedEffect
        val end = minOf(read.checkedAt.plusSeconds(600), day.plusDays(1).atStartOfDay(parisReviewZone).toInstant())
        delay(Duration.between(Instant.now(), end).toMillis().coerceAtLeast(0))
        result = WalkCheck.NotRequested
    }
    Column {
        Text(stringResource(R.string.itinerary_walk_title), style = MaterialTheme.typography.titleSmall)
        Text(stringResource(R.string.itinerary_walk_endpoints))
        TextButton(
            enabled = result != WalkCheck.Loading,
            onClick = {
                result = WalkCheck.Loading
                job.launch {
                    result = try {
                        withContext(Dispatchers.IO) {
                            readSelectedWalk(repository, workspace, selected)?.let { WalkCheck.Ready(it) }
                                ?: WalkCheck.Unavailable
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        WalkCheck.Unavailable
                    }
                }
            },
        ) { Text(stringResource(R.string.itinerary_walk_check)) }

        when (val current = result) {
            WalkCheck.NotRequested -> Unit
            WalkCheck.Loading -> Text(stringResource(R.string.itinerary_walk_loading))
            WalkCheck.Unavailable -> Text(stringResource(R.string.itinerary_walk_unavailable))
            is WalkCheck.Ready -> if (current.evidence.visibleAt(selected, Instant.now())) {
                val evidence = current.evidence
                Text(stringResource(R.string.itinerary_walk_estimate, evidence.distanceMeters.roundToInt(),
                    ceil(evidence.durationSeconds / 60).toInt(), evidence.graphDate.toString()))
                Text(stringResource(R.string.itinerary_walk_limits))
                TextButton(onClick = { runCatching { uri.openUri(evidence.request.toString()) } }) {
                    Text(stringResource(R.string.itinerary_walk_ign_source))
                }
                TextButton(onClick = {
                    runCatching { uri.openUri(parisRivoliOfficialEntrance.toString()) }
                }) { Text(stringResource(R.string.itinerary_walk_louvre_source)) }
            }
        }
    }
}

internal fun readSelectedWalk(
    repository: TripRepository,
    workspace: CalendarWorkspace,
    selected: DayPreviewContext,
    now: () -> Instant = Instant::now,
    source: (DayPreviewContext, () -> Instant) -> ParisDirectedWalkReview? =
        { context, clock -> readParisDirectedWalk(context, clock) },
): ParisDirectedWalkReview? {
    fun readDay() = repository.selectedDayReviewData(
        selected.tripId, selected.date, selected.revision, parisReviewZone,
    )
    val before = readDay() as? SelectedDayReviewData.Current ?: return null
    if (before.zone != parisReviewZone || before.timeline.trip != workspace.trip ||
        before.timeline.trip.demo
    ) return null
    val review = source(selected, now) ?: return null
    if (readDay() != before) return null
    return review.takeIf { it.visibleAt(selected, now()) }
}
