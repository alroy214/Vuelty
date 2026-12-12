package com.vuelty.travel

import android.widget.Toast
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import java.time.Duration
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface NantesGapStatus {
    data object Ready : NantesGapStatus
    data object Checking : NantesGapStatus
    data object Unverified : NantesGapStatus
    data object Expired : NantesGapStatus
    data object WindowStarted : NantesGapStatus
    data class Verified(val approval: ReviewedNantesGardenSlot) : NantesGapStatus
}

@Composable
internal fun NantesGardenGapCard(
    repository: TripRepository, workspace: CalendarWorkspace, context: DayPreviewContext,
    slot: SavedDayAvailability.Slot, runtime: NantesPreviewRuntime,
    saving: Boolean, onApproved: (ReviewedNantesGardenSlot) -> Unit,
) {
    val trip = workspace.trip
    if (!isNantesGardenDateReviewed(context.date) || context.zone != nantesGardenZone ||
        !trip.destinations.trim().equals("Nantes, France", ignoreCase = true) ||
        slot.minutes < NANTES_GARDEN_VISIT_MINUTES
    ) return
    var status by remember(trip, context, slot, runtime) { mutableStateOf<NantesGapStatus>(NantesGapStatus.Ready) }
    var reviewing by remember(trip, context, slot, runtime) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current
    val androidContext = LocalContext.current
    LaunchedEffect(status, runtime) {
        when (val current = status) {
            is NantesGapStatus.Verified -> {
                val expiry = nantesGardenEvidenceExpiry(current.approval.visit.checked, slot.start.toInstant())
                val now = runtime.now()
                delay(Duration.between(now, expiry).toMillis().coerceAtLeast(0L))
                status = if (expiry == slot.start.toInstant() || runtime.now() >= slot.start.toInstant()) {
                    NantesGapStatus.WindowStarted
                } else {
                    NantesGapStatus.Expired
                }
            }
            NantesGapStatus.Expired -> {
                reviewing = false
                delay(Duration.between(runtime.now(), slot.start.toInstant()).toMillis().coerceAtLeast(0L))
                status = NantesGapStatus.WindowStarted
            }
            else -> { reviewing = false }
        }
    }
    Column {
        val actionLabel = when (status) {
            NantesGapStatus.Checking -> R.string.itinerary_preview_loading
            NantesGapStatus.Expired, NantesGapStatus.Unverified, is NantesGapStatus.Verified ->
                R.string.nantes_garden_recheck_gap
            else -> R.string.nantes_garden_check_gap
        }
        if (status != NantesGapStatus.WindowStarted) {
            TextButton(enabled = status != NantesGapStatus.Checking && !saving, onClick = {
                if (runtime.now() >= slot.start.toInstant()) {
                    status = NantesGapStatus.WindowStarted
                } else {
                    status = NantesGapStatus.Checking
                    scope.launch {
                        try {
                            val fit = withContext(Dispatchers.IO) {
                                checkNantesGardenGap(repository, workspace, context, slot, runtime)
                            }
                            status = when {
                                runtime.now() >= slot.start.toInstant() -> NantesGapStatus.WindowStarted
                                fit == null -> NantesGapStatus.Unverified
                                else -> NantesGapStatus.Verified(fit)
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            status = NantesGapStatus.Unverified
                        }
                    }
                }
            }) { Text(stringResource(actionLabel)) }
        }
        when (val current = status) {
            NantesGapStatus.Unverified -> Text(stringResource(R.string.nantes_garden_gap_unverified))
            NantesGapStatus.Expired -> Text(stringResource(R.string.nantes_garden_gap_expired))
            NantesGapStatus.WindowStarted -> Text(stringResource(R.string.nantes_garden_gap_window_started))
            is NantesGapStatus.Verified -> {
                val fit = current.approval.visit
                val format = DateTimeFormatter.ofPattern("HH:mm XXX")
                Text(stringResource(R.string.nantes_garden_gap_fit, fit.start.format(format), fit.end.format(format)))
                Text(stringResource(R.string.nantes_garden_gap_limits))
                TextButton(enabled = !saving, onClick = { reviewing = true }) {
                    Text(stringResource(R.string.nantes_garden_review_save))
                }
                if (reviewing) {
                    AlertDialog(
                        onDismissRequest = { reviewing = false },
                        title = { Text(stringResource(R.string.nantes_garden_confirm_title)) },
                        text = {
                            Text(stringResource(R.string.nantes_garden_confirm_body,
                                context.date.toString(), fit.start.format(format), fit.end.format(format)))
                        },
                        confirmButton = {
                            TextButton(enabled = !saving, onClick = {
                                reviewing = false
                                val clickedAt = runtime.now()
                                when {
                                    clickedAt >= slot.start.toInstant() ->
                                        status = NantesGapStatus.WindowStarted
                                    current.approval.stillMatches(context, clickedAt) ->
                                        onApproved(current.approval)
                                    else -> status = NantesGapStatus.Expired
                                }
                            }) { Text(stringResource(R.string.nantes_garden_confirm_save)) }
                        },
                        dismissButton = {
                            TextButton(onClick = { reviewing = false }) {
                                Text(stringResource(android.R.string.cancel))
                            }
                        },
                    )
                }
                TextButton(onClick = {
                    runCatching { uriHandler.openUri(nantesGardenPublishedSource.toString()) }
                        .onFailure {
                            Toast.makeText(androidContext, R.string.nantes_garden_open_failed, Toast.LENGTH_SHORT).show()
                        }
                }) { Text(stringResource(R.string.nantes_garden_open_source)) }
            }
            else -> Unit
        }
    }
}

private fun checkNantesGardenGap(
    repository: TripRepository, workspace: CalendarWorkspace, context: DayPreviewContext,
    slot: SavedDayAvailability.Slot, runtime: NantesPreviewRuntime,
): ReviewedNantesGardenSlot? {
    val trip = workspace.trip
    if (trip.demo || trip.id != context.tripId || workspace.calendar.revision != context.revision ||
        !trip.destinations.trim().equals("Nantes, France", ignoreCase = true) ||
        context.date !in trip.start..trip.end || context.zone != nantesGardenZone || slot.start.toInstant() <= runtime.now()
    ) return null
    val before = repository.savedDayQuestionSnapshot(trip.id, context.date, context.revision) ?: return null
    if (before.confirmedZone != context.zone || before.timeline.trip != trip) return null
    val hours = runtime.readGardenHours(context.date) ?: return null
    if (repository.savedDayQuestionSnapshot(trip.id, context.date, context.revision) != before) return null
    return ReviewedNantesGardenSlot.freeze(context, slot, hours, runtime.now())
}
