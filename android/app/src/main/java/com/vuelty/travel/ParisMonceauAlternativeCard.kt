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

internal val LocalPalaisRoyalHoursReader = staticCompositionLocalOf<(LocalDate) -> PublishedPalaisRoyalHours?> {
    OfficialPalaisRoyalHours()::read
}

private data class AlternativeLabels(val title: Int, val scope: Int, val check: Int, val unavailable: Int,
    val times: Int, val hours: Int, val source: Int)
private val monceauLabels = AlternativeLabels(R.string.itinerary_monceau_title, R.string.itinerary_monceau_scope,
    R.string.itinerary_monceau_check, R.string.itinerary_monceau_unavailable, R.string.itinerary_monceau_times,
    R.string.itinerary_monceau_hours, R.string.itinerary_monceau_source)
private val palaisLabels = AlternativeLabels(R.string.itinerary_palais_title, R.string.itinerary_palais_scope,
    R.string.itinerary_palais_check, R.string.itinerary_palais_unavailable, R.string.itinerary_palais_times,
    R.string.itinerary_palais_hours, R.string.itinerary_palais_source)
private data class PreparedAlternative(val checkedAt: java.time.Instant, val opening: ItineraryTimeWindow,
    val batch: ReviewedParisEvidenceBatch,
    val approve: ((ItineraryPresentation.Ready, java.time.Instant) -> ReviewedGardenVisit?)? = null)

private sealed interface AlternativeCheck {
    data object Idle : AlternativeCheck
    data object Loading : AlternativeCheck
    data object Unavailable : AlternativeCheck
    data class Ready(val slot: DayPreviewActivity, val hours: PreparedAlternative,
        val approval: ReviewedGardenVisit?) : AlternativeCheck
}

@Composable internal fun ParisMonceauAlternativeCard(
    repository: TripRepository, workspace: CalendarWorkspace, day: LocalDate, saving: Boolean,
    onReview: (ReviewedGardenVisit) -> Unit,
) {
    val read = LocalMonceauHoursReader.current
    ParisSingleVisitAlternativeCard(repository, workspace, day, saving, parisMonceauSource, monceauLabels, onReview) {
        scopedDate, scope, now, title ->
        val hours = read(scopedDate) ?: return@ParisSingleVisitAlternativeCard null
        val batch = monceauEvidence(hours, scope, now(), title) ?: return@ParisSingleVisitAlternativeCard null
        PreparedAlternative(hours.checkedAt, hours.opening, batch) { proposal, clock ->
            ReviewedGardenVisit.fromMonceau(proposal, hours, clock)
        }
    }
}

@Composable internal fun ParisPalaisRoyalAlternativeCard(
    repository: TripRepository, workspace: CalendarWorkspace, day: LocalDate, saving: Boolean,
) {
    val read = LocalPalaisRoyalHoursReader.current
    // No save/review callback by design. This source candidate cannot produce a Room approval.
    ParisSingleVisitAlternativeCard(repository, workspace, day, saving, parisPalaisRoyalSource, palaisLabels, null) {
        scopedDate, scope, now, title ->
        val hours = read(scopedDate) ?: return@ParisSingleVisitAlternativeCard null
        val batch = palaisRoyalEvidence(hours, scope, now(), title) ?: return@ParisSingleVisitAlternativeCard null
        PreparedAlternative(hours.checkedAt, hours.opening, batch)
    }
}

@Composable private fun ParisSingleVisitAlternativeCard(
    repository: TripRepository, workspace: CalendarWorkspace, day: LocalDate, saving: Boolean,
    source: java.net.URI, labels: AlternativeLabels, onReview: ((ReviewedGardenVisit) -> Unit)?,
    read: (LocalDate, DayPreviewContext, () -> java.time.Instant, String) -> PreparedAlternative?,
) {
    val now = LocalParisGardenReviewRuntime.current.now
    val uri = LocalUriHandler.current
    val title = stringResource(labels.title)
    val job = rememberCoroutineScope()
    val scope = DayPreviewContext(workspace.trip.id, workspace.calendar.revision, day, parisReviewZone)
    var result by remember(scope) { mutableStateOf<AlternativeCheck>(AlternativeCheck.Idle) }
    LaunchedEffect(result, scope) {
        val ready = result as? AlternativeCheck.Ready ?: return@LaunchedEffect
        val expires = minOf(ready.hours.checkedAt.plusSeconds(600), ready.slot.startsAt.toInstant(),
            day.plusDays(1).atStartOfDay(parisReviewZone).toInstant())
        delay(Duration.between(now(), expires).toMillis().coerceAtLeast(0))
        result = AlternativeCheck.Idle
    }
    Column {
        Text(title, style = MaterialTheme.typography.titleSmall)
        Text(stringResource(labels.scope))
        TextButton(
            enabled = !saving && result != AlternativeCheck.Loading,
            onClick = {
                result = AlternativeCheck.Loading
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
                            ) return@withContext AlternativeCheck.Unavailable
                            val hours = read(day, scope, now, title) ?: return@withContext AlternativeCheck.Unavailable
                            if (readDay() != snapshot) return@withContext AlternativeCheck.Unavailable
                            val selection = selectedTripParisDayReview(scope.tripId, workspace, day, scope.zone,
                                snapshot.timeline, hours.batch, now())
                            val proposal = selection.presentation as? ItineraryPresentation.Ready
                                ?: return@withContext AlternativeCheck.Unavailable
                            val slot = proposal.stops.singleOrNull()?.activity ?: return@withContext AlternativeCheck.Unavailable
                            AlternativeCheck.Ready(slot, hours, hours.approve?.invoke(proposal, now()))
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        AlternativeCheck.Unavailable
                    }
                }
            },
        ) { Text(stringResource(labels.check)) }
        when (val current = result) {
            AlternativeCheck.Idle -> Unit
            AlternativeCheck.Loading -> Text(stringResource(R.string.itinerary_preview_loading))
            AlternativeCheck.Unavailable -> Text(stringResource(labels.unavailable))
            is AlternativeCheck.Ready -> {
                val time = DateTimeFormatter.ofPattern("HH:mm").withZone(parisReviewZone)
                Text(stringResource(labels.times,
                    time.format(current.slot.startsAt), time.format(current.slot.endsAt)))
                Text(stringResource(labels.hours,
                    time.format(current.hours.opening.start), time.format(current.hours.opening.endExclusive)))
                current.approval?.takeIf { it.isFresh(now()) }?.let { approval ->
                    TextButton(enabled = !saving && onReview != null, onClick = { onReview?.invoke(approval) }) {
                        Text(stringResource(R.string.itinerary_monceau_review))
                    }
                }
            }
        }
        TextButton(onClick = { runCatching { uri.openUri(source.toString()) } }) {
            Text(stringResource(labels.source))
        }
    }
}
