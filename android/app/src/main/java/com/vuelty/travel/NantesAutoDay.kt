package com.vuelty.travel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.net.URI
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val VISIT_MINUTES = 30
private const val RESULT_LIFETIME_SECONDS = 600L

internal fun canPlanNantesActivity(day: LocalDate, now: Instant): Boolean =
    isNantesGardenDateReviewed(day) && day >= now.atZone(nantesGardenZone).toLocalDate()

internal enum class NantesCandidate(val label: String, val published: URI) {
    Botanical("Jardin des Plantes", nantesGardenPublishedSource),
    Moat("Jardin des douves du Château", nantesMoatPublishedSource),
}

internal data class NantesCandidateHours(val candidate: NantesCandidate, val hours: NantesGardenHours)
internal data class NantesDayOption(val candidate: NantesCandidate, val slot: SavedDayAvailability.Slot)

internal fun nantesDayOptions(
    day: LocalDate,
    snapshot: SavedDayQuestionSnapshot,
    now: Instant,
    available: List<NantesCandidateHours>,
): List<NantesDayOption> {
    if (snapshot.confirmedZone != nantesGardenZone || now.atZone(nantesGardenZone).toLocalDate() > day) return emptyList()
    val minimum = if (now.atZone(nantesGardenZone).toLocalDate() == day) {
        now.atZone(nantesGardenZone).plusMinutes(1).withSecond(0).withNano(0).takeIf { it.toLocalDate() == day }
            ?.toLocalTime() ?: return emptyList()
    } else LocalTime.MIDNIGHT
    return available.mapNotNull { (candidate, hours) ->
        val question = SavedDayQuestion.FreeAfter(VISIT_MINUTES, maxOf(minimum, hours.opensAt))
        val slot = findSavedDayAvailability(question, day, snapshot, now) as? SavedDayAvailability.Slot
            ?: return@mapNotNull null
        if (slot.end > day.atTime(hours.closesAt).atZone(nantesGardenZone)) return@mapNotNull null
        NantesDayOption(candidate, slot)
    }.sortedWith(compareBy({ it.slot.start.toInstant() }, { it.candidate.ordinal }))
}

internal sealed interface NantesAutoState {
    data object Ready : NantesAutoState
    data object Loading : NantesAutoState
    data object NoOption : NantesAutoState
    data class Options(val options: List<NantesDayOption>, val expires: Instant) : NantesAutoState
}

/** One opt-in fetch for a selected, revision-bound day. No itinerary or booking writes. */
@Composable
internal fun NantesAutoDayCard(
    repository: TripRepository,
    context: DayPreviewContext,
    trip: Trip,
    runtime: NantesPreviewRuntime,
) {
    if (context.zone != nantesGardenZone || !trip.destinations.trim().equals("Nantes, France", ignoreCase = true) ||
        trip.demo || !canPlanNantesActivity(context.date, runtime.now())
    ) return
    var state by remember(repository, context, trip, runtime) { mutableStateOf<NantesAutoState>(NantesAutoState.Ready) }
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current
    LaunchedEffect(state, runtime) {
        val ready = state as? NantesAutoState.Options ?: return@LaunchedEffect
        delay(Duration.between(runtime.now(), ready.expires).toMillis().coerceAtLeast(0L))
        state = NantesAutoState.Ready
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(enabled = state != NantesAutoState.Loading, onClick = {
            state = NantesAutoState.Loading
            scope.launch {
                state = try {
                    withContext(Dispatchers.IO) { loadNantesDayOptions(repository, context, trip, runtime) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    NantesAutoState.NoOption
                }
            }
        }) { Text(stringResource(R.string.nantes_auto_day_action)) }
        when (val result = state) {
            NantesAutoState.Ready -> Unit
            NantesAutoState.Loading -> Text(stringResource(R.string.itinerary_preview_loading))
            NantesAutoState.NoOption -> Text(stringResource(R.string.nantes_auto_day_no_option))
            is NantesAutoState.Options -> {
                Text(stringResource(R.string.nantes_auto_day_note))
                result.options.forEach { option ->
                    Text(stringResource(R.string.nantes_auto_day_option, option.candidate.label,
                        option.slot.start.toLocalTime().toString(), option.slot.end.toLocalTime().toString()))
                    androidx.compose.material3.TextButton(onClick = {
                        runCatching { uriHandler.openUri(option.candidate.published.toString()) }
                    }) { Text(stringResource(R.string.nantes_garden_open_source)) }
                }
            }
        }
    }
}

internal fun loadNantesDayOptions(
    repository: TripRepository,
    context: DayPreviewContext,
    trip: Trip,
    runtime: NantesPreviewRuntime,
): NantesAutoState {
    fun readCurrent(): SavedDayQuestionSnapshot? =
        repository.savedDayQuestionSnapshot(context.tripId, context.date, context.revision)?.takeIf {
            it.timeline.trip == trip && it.confirmedZone == context.zone
        }
    val before = readCurrent() ?: return NantesAutoState.NoOption
    val checked = runtime.now()
    if (checked.atZone(context.zone).toLocalDate() > context.date) return NantesAutoState.NoOption
    val available = listOfNotNull(
        runtime.readGardenHours(context.date)?.let { NantesCandidateHours(NantesCandidate.Botanical, it) },
        runtime.readMoatGardenHours(context.date)?.let { NantesCandidateHours(NantesCandidate.Moat, it) },
    )
    val now = runtime.now()
    if (readCurrent() != before || now < checked || now >= checked.plusSeconds(RESULT_LIFETIME_SECONDS)) {
        return NantesAutoState.NoOption
    }
    val options = nantesDayOptions(context.date, before, now, available)
    val first = options.firstOrNull() ?: return NantesAutoState.NoOption
    return NantesAutoState.Options(options, minOf(checked.plusSeconds(RESULT_LIFETIME_SECONDS), first.slot.start.toInstant()))
}
