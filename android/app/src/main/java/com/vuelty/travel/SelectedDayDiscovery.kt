package com.vuelty.travel

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import java.time.Duration
import java.time.Instant

internal data class TitledDiscoveryOccurrence(val title: String, val occurrence: ReadOnlyDiscoveryOccurrence)

/** Already qualified public evidence. This is a presentation input, not a provider or a planner. */
internal data class SelectedDayDiscoveryInput(
    val scope: DayPreviewContext,
    val checkedAt: Instant,
    val expiresAt: Instant,
    val occurrences: List<TitledDiscoveryOccurrence>,
)

// No default endpoint, bundled sample, IO, or empty feature when no trusted caller supplies a batch.
internal val LocalSelectedDayDiscoveryInput = staticCompositionLocalOf<SelectedDayDiscoveryInput?> { null }

private val maxDisclosureAge = Duration.ofHours(24)
private const val MAX_DISCOVERY_BATCH = 64
private const val MAX_VISIBLE_DISCOVERY = 8

internal fun selectVisibleDiscovery(
    input: SelectedDayDiscoveryInput?, scope: DayPreviewContext?, now: Instant,
): List<TitledDiscoveryOccurrence> {
    if (input == null || scope == null || input.scope != scope ||
        now < input.checkedAt || now >= input.expiresAt ||
        Duration.between(input.checkedAt, input.expiresAt) > maxDisclosureAge ||
        input.occurrences.size !in 1..MAX_DISCOVERY_BATCH
    ) return emptyList()
    val visible = input.occurrences.filter { (title, event) ->
        val cutoff = event.ticketCutoff
        title.isNotBlank() && title.length <= 120 && title.none { it.isISOControl() } &&
            event.key.occurrenceId.isNotBlank() && event.key.venueId.isNotBlank() &&
            event.key.localDate == scope.date && event.key.zone == scope.zone &&
            event.startsAt.atZone(scope.zone).toLocalDate() == scope.date &&
            event.endsAt.atZone(scope.zone).toLocalDate() == scope.date &&
            event.startsAt < event.endsAt && event.endsAt > now &&
            (cutoff == null || (cutoff.atZone(scope.zone).toLocalDate() == scope.date &&
                cutoff > event.startsAt && cutoff <= event.endsAt))
    }
    // A repeated key might contain contradictory details. Don't choose one by accident.
    return visible.groupBy { it.occurrence.key }.values.mapNotNull { it.singleOrNull() }
        .sortedBy { it.occurrence.startsAt }.take(MAX_VISIBLE_DISCOVERY)
}

@Composable
internal fun rememberVisibleDiscovery(
    input: SelectedDayDiscoveryInput?, scope: DayPreviewContext?, clock: () -> Instant,
): List<TitledDiscoveryOccurrence> {
    var now by remember(input, scope, clock) { mutableStateOf(clock()) }
    val visible = selectVisibleDiscovery(input, scope, now)
    val next = if (input == null || visible.isEmpty()) null
        else minOf(input.expiresAt, visible.minOf { it.occurrence.endsAt })
    LaunchedEffect(next, clock) {
        if (next != null) {
            kotlinx.coroutines.delay(Duration.between(clock(), next).toMillis().coerceAtLeast(1))
            now = maxOf(clock(), next)
        }
    }
    return visible
}
