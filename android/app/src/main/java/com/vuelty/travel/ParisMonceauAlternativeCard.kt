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
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import java.time.Duration
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val LocalMonceauHoursReader = staticCompositionLocalOf<(LocalDate) -> PublishedMonceauHours?> {
    OfficialParcMonceauHours()::read
}

private sealed interface MonceauCheck {
    data object Idle : MonceauCheck
    data object Loading : MonceauCheck
    data object Unavailable : MonceauCheck
    data class Ready(val slot: DayPreviewActivity, val hours: PublishedMonceauHours,
        val approval: ReviewedGardenVisit?) : MonceauCheck
}

@Composable internal fun ParisMonceauAlternativeCard(
    repository: TripRepository, workspace: CalendarWorkspace, day: LocalDate, saving: Boolean,
    onReview: (ReviewedGardenVisit) -> Unit,
) {
    val now = LocalParisGardenReviewRuntime.current.now
    val read = LocalMonceauHoursReader.current
    val uri = LocalUriHandler.current
    val title = stringResource(R.string.itinerary_monceau_title)
    val job = rememberCoroutineScope()
    val scope = DayPreviewContext(workspace.trip.id, workspace.calendar.revision, day, parisReviewZone)
    var result by remember(scope) { mutableStateOf<MonceauCheck>(MonceauCheck.Idle) }
    LaunchedEffect(result, scope) {
        val ready = result as? MonceauCheck.Ready ?: return@LaunchedEffect
        val expires = minOf(ready.hours.checkedAt.plusSeconds(600), ready.slot.startsAt.toInstant(),
            day.plusDays(1).atStartOfDay(parisReviewZone).toInstant())
        delay(Duration.between(now(), expires).toMillis().coerceAtLeast(0))
        result = MonceauCheck.Idle
    }
    Column {
        Text(title, style = MaterialTheme.typography.titleSmall)
        Text(stringResource(R.string.itinerary_monceau_scope))
        TextButton(
            enabled = !saving && result != MonceauCheck.Loading,
            onClick = {
                result = MonceauCheck.Loading
                job.launch {
                    result = try {
                        withContext(Dispatchers.IO) {
                            fun readDay() = repository.selectedDayReviewData(
                                scope.tripId, scope.date, scope.revision, parisReviewZone,
                            )
                            val snapshot = readDay() as? SelectedDayReviewData.Current
                            if (snapshot == null || snapshot.zone != parisReviewZone ||
                                snapshot.timeline.trip != workspace.trip ||
                                parisTripEvidenceScope(snapshot.timeline.trip, day, now()) != ParisTripEvidenceScope.ELIGIBLE
                            ) return@withContext MonceauCheck.Unavailable
                            val hours = read(day) ?: return@withContext MonceauCheck.Unavailable
                            if (readDay() != snapshot) return@withContext MonceauCheck.Unavailable
                            val batch = monceauEvidence(hours, scope, now(), title)
                                ?: return@withContext MonceauCheck.Unavailable
                            val selection = selectedTripParisDayReview(scope.tripId, workspace, day, scope.zone,
                                snapshot.timeline, batch, now())
                            val proposal = selection.presentation as? ItineraryPresentation.Ready
                                ?: return@withContext MonceauCheck.Unavailable
                            val slot = proposal.stops.singleOrNull()?.activity ?: return@withContext MonceauCheck.Unavailable
                            MonceauCheck.Ready(slot, hours, ReviewedGardenVisit.fromMonceau(proposal, hours, now()))
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        MonceauCheck.Unavailable
                    }
                }
            },
        ) { Text(stringResource(R.string.itinerary_monceau_check)) }
        when (val current = result) {
            MonceauCheck.Idle -> Unit
            MonceauCheck.Loading -> Text(stringResource(R.string.itinerary_preview_loading))
            MonceauCheck.Unavailable -> Text(stringResource(R.string.itinerary_monceau_unavailable))
            is MonceauCheck.Ready -> {
                val time = DateTimeFormatter.ofPattern("HH:mm").withZone(parisReviewZone)
                Text(stringResource(R.string.itinerary_monceau_times,
                    time.format(current.slot.startsAt), time.format(current.slot.endsAt)))
                Text(stringResource(R.string.itinerary_monceau_hours,
                    time.format(current.hours.opening.start), time.format(current.hours.opening.endExclusive)))
                current.approval?.takeIf { it.isFresh(now()) }?.let { approval ->
                    TextButton(enabled = !saving, onClick = { onReview(approval) }) {
                        Text(stringResource(R.string.itinerary_monceau_review))
                    }
                }
            }
        }
        TextButton(onClick = { runCatching { uri.openUri(parisMonceauSource.toString()) } }) {
            Text(stringResource(R.string.itinerary_monceau_source))
        }
    }
}
