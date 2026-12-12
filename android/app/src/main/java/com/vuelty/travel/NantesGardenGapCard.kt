package com.vuelty.travel

import android.widget.Toast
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import java.time.Duration
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val VISIT_MINUTES = 30L
private const val FRESH_SECONDS = 600L

internal data class NantesOutdoorVisit(val start: ZonedDateTime, val end: ZonedDateTime, val checked: Instant)

internal fun fitNantesGardenGap(
    context: DayPreviewContext, slot: SavedDayAvailability.Slot, hours: NantesGardenHours, now: Instant,
): NantesOutdoorVisit? {
    if (context.zone != nantesGardenZone || !isNantesGardenDateReviewed(context.date) ||
        slot.start.zone != context.zone || slot.end.zone != context.zone ||
        slot.start.toLocalDate() != context.date || slot.end.toLocalDate() != context.date ||
        slot.minutes < VISIT_MINUTES || slot.start.toInstant() <= now
    ) return null
    val open = context.date.atTime(hours.opensAt).atZone(context.zone)
    val close = context.date.atTime(hours.closesAt).atZone(context.zone)
    val start = maxOf(open, slot.start)
    val end = start.plusMinutes(VISIT_MINUTES)
    return NantesOutdoorVisit(start, end, now).takeIf { end <= close && end <= slot.end }
}

@Composable
internal fun NantesGardenGapCard(
    repository: TripRepository, workspace: CalendarWorkspace, context: DayPreviewContext,
    slot: SavedDayAvailability.Slot, runtime: NantesPreviewRuntime,
) {
    val trip = workspace.trip
    if (!isNantesGardenDateReviewed(context.date) || context.zone != nantesGardenZone ||
        !trip.destinations.trim().equals("Nantes, France", ignoreCase = true) ||
        slot.minutes < VISIT_MINUTES
    ) return
    var result by remember(trip, context, slot, runtime) { mutableStateOf<NantesOutdoorVisit?>(null) }
    var attempted by remember(trip, context, slot, runtime) { mutableStateOf(false) }
    var checking by remember(trip, context, slot, runtime) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current
    val androidContext = LocalContext.current
    LaunchedEffect(result, runtime) {
        val fit = result ?: return@LaunchedEffect
        val expiry = minOf(fit.checked.plusSeconds(FRESH_SECONDS), fit.start.toInstant())
        delay(Duration.between(runtime.now(), expiry).toMillis().coerceAtLeast(0L))
        result = null
    }
    Column {
        TextButton(enabled = !checking, onClick = {
            checking = true
            attempted = true
            result = null
            scope.launch {
                try {
                    result = withContext(Dispatchers.IO) {
                        checkNantesGardenGap(repository, workspace, context, slot, runtime)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    result = null
                } finally {
                    checking = false
                }
            }
        }) {
            Text(stringResource(if (checking) R.string.itinerary_preview_loading else R.string.nantes_garden_check_gap))
        }
        if (attempted && !checking) {
            val fit = result
            if (fit == null) Text(stringResource(R.string.nantes_garden_gap_unverified))
            else {
                val format = DateTimeFormatter.ofPattern("HH:mm XXX")
                Text(stringResource(R.string.nantes_garden_gap_fit, fit.start.format(format), fit.end.format(format)))
                Text(stringResource(R.string.nantes_garden_gap_limits))
                TextButton(onClick = {
                    runCatching { uriHandler.openUri(nantesGardenPublishedSource.toString()) }
                        .onFailure {
                            Toast.makeText(androidContext, R.string.nantes_garden_open_failed, Toast.LENGTH_SHORT).show()
                        }
                }) { Text(stringResource(R.string.nantes_garden_open_source)) }
            }
        }
    }
}

private fun checkNantesGardenGap(
    repository: TripRepository, workspace: CalendarWorkspace, context: DayPreviewContext,
    slot: SavedDayAvailability.Slot, runtime: NantesPreviewRuntime,
): NantesOutdoorVisit? {
    val trip = workspace.trip
    if (trip.demo || trip.id != context.tripId || workspace.calendar.revision != context.revision ||
        !trip.destinations.trim().equals("Nantes, France", ignoreCase = true) ||
        context.date !in trip.start..trip.end || context.zone != nantesGardenZone || slot.start.toInstant() <= runtime.now()
    ) return null
    val before = repository.savedDayQuestionSnapshot(trip.id, context.date, context.revision) ?: return null
    if (before.confirmedZone != context.zone || before.timeline.trip != trip) return null
    val hours = runtime.readGardenHours(context.date) ?: return null
    if (repository.savedDayQuestionSnapshot(trip.id, context.date, context.revision) != before) return null
    return fitNantesGardenGap(context, slot, hours, runtime.now())
}
