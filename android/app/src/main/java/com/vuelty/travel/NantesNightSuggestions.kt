package com.vuelty.travel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.unit.dp
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val LocalNantesHotelReader = staticCompositionLocalOf<(LocalDate) -> List<NantesHotelListing>?> {
    ::readNantesHotelListings
}

internal fun needsNantesStay(workspace: CalendarWorkspace, night: LocalDate, today: LocalDate): Boolean =
    !workspace.trip.demo && workspace.trip.destinations.trim().equals("Nantes, France", ignoreCase = true) &&
        night >= today && night >= workspace.trip.start && night < workspace.trip.end &&
        workspace.stays.none { it.checkIn <= night && night < it.checkOut }

private sealed interface NightSuggestions {
    data object Ready : NightSuggestions
    data object Loading : NightSuggestions
    data object Changed : NightSuggestions
    data object Unavailable : NightSuggestions
    data class Choices(val rows: List<NantesHotelListing>, val expiresAt: Instant) : NightSuggestions
}

@Composable
internal fun NantesNightSuggestionsCard(
    repository: CalendarWorkspaceRepository,
    workspace: CalendarWorkspace,
    night: LocalDate,
    runtime: NantesPreviewRuntime,
) {
    val today = runtime.now().atZone(nantesGardenZone).toLocalDate()
    if (!needsNantesStay(workspace, night, today)) return
    val reader = LocalNantesHotelReader.current
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    var state by remember(repository, workspace, night, runtime, reader) {
        mutableStateOf<NightSuggestions>(NightSuggestions.Ready)
    }
    LaunchedEffect(state) {
        val choices = state as? NightSuggestions.Choices ?: return@LaunchedEffect
        delay(Duration.between(runtime.now(), choices.expiresAt).toMillis().coerceAtLeast(0L))
        state = NightSuggestions.Ready
    }
    val dates = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.nantes_night_title, dates.format(night), dates.format(night.plusDays(1))),
            style = MaterialTheme.typography.titleMedium)
        OutlinedButton(enabled = state != NightSuggestions.Loading, onClick = {
            state = NightSuggestions.Loading
            scope.launch {
                state = try {
                    withContext(Dispatchers.IO) { findNantesNightOptions(repository, workspace, night, runtime, reader) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    NightSuggestions.Unavailable
                }
            }
        }) { Text(stringResource(R.string.nantes_night_check)) }
        when (val current = state) {
            NightSuggestions.Ready -> Unit
            NightSuggestions.Loading -> Text(stringResource(R.string.itinerary_preview_loading))
            NightSuggestions.Changed -> Text(stringResource(R.string.nantes_night_changed))
            NightSuggestions.Unavailable -> Text(stringResource(R.string.nantes_night_unavailable))
            is NightSuggestions.Choices -> {
                Text(stringResource(R.string.nantes_night_note))
                current.rows.forEach { hotel ->
                    Text(stringResource(R.string.nantes_night_hotel, hotel.name, hotel.stars),
                        style = MaterialTheme.typography.titleSmall)
                    Text(hotel.address)
                }
                TextButton(onClick = {
                    runCatching { uriHandler.openUri(nantesHotelRegistrySource.toString()) }
                }) { Text(stringResource(R.string.nantes_night_source)) }
            }
        }
    }
}

private fun findNantesNightOptions(
    repository: CalendarWorkspaceRepository,
    workspace: CalendarWorkspace,
    night: LocalDate,
    runtime: NantesPreviewRuntime,
    reader: (LocalDate) -> List<NantesHotelListing>?,
): NightSuggestions {
    val checkedAt = runtime.now()
    val localToday = checkedAt.atZone(nantesGardenZone).toLocalDate()
    fun current() = repository.workspace(workspace.trip.id).let {
        it == workspace && needsNantesStay(it, night, runtime.now().atZone(nantesGardenZone).toLocalDate())
    }
    if (!current()) return NightSuggestions.Changed
    val results = reader(localToday)
    val now = runtime.now()
    val expiry = minOf(checkedAt.plusSeconds(600), localToday.plusDays(1).atStartOfDay(nantesGardenZone).toInstant())
    if (!current() || now < checkedAt || now >= expiry) return NightSuggestions.Changed
    if (results.isNullOrEmpty()) return NightSuggestions.Unavailable
    return NightSuggestions.Choices(results.take(4), expiry)
}
