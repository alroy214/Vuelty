package com.vuelty.travel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class PlannedOvernightReview(
    val marker: PlannedOvernightRead.Explicit,
    val zones: Map<LocalDate, ZoneId>,
) {
    internal val interval: TravelInterval? get() = resolveOvernightIcsExportTiming(marker, zones)
}

@Composable
internal fun PlannedOvernightReviewDialog(
    repository: TripRepository, tripId: String, event: Event, revision: Long, locale: Locale,
    saving: Boolean, save: (OvernightTimingChange) -> Unit, close: () -> Unit,
) {
    var draftOpen by remember(repository, tripId, event, revision) { mutableStateOf(false) }
    var view by remember(repository, tripId, event, revision) { mutableStateOf<PlannedOvernightReview?>(null) }
    var loaded by remember(repository, tripId, event, revision) { mutableStateOf(false) }
    LaunchedEffect(repository, tripId, event, revision) {
        view = try {
            withContext(Dispatchers.IO) { repository.overnightReview(tripId, event, revision) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        loaded = true
    }
    val original = view
    val minutePrecision = original?.interval?.let { interval ->
        listOf(interval.start.localTime, interval.end.localTime).all { it.second == 0 && it.nano == 0 }
    } == true
    if (draftOpen && original != null && minutePrecision) {
        PlannedOvernightTimingDraftDialog(repository, tripId, event, revision, original, locale, saving, save) {
            draftOpen = false
        }
        return
    }
    AlertDialog(
        modifier = Modifier.testTag("planned-overnight-review"),
        onDismissRequest = close,
        title = { Text(event.title) },
        text = {
            val plan = view
            when {
                !loaded -> Text(stringResource(R.string.overnight_review_loading))
                plan == null -> Text(stringResource(R.string.overnight_review_unavailable))
                else -> PlannedOvernightReviewContent(plan, locale)
            }
        },
        dismissButton = {
            if (minutePrecision) {
                TextButton(onClick = { draftOpen = true }, modifier = Modifier.testTag("planned-overnight-edit-draft")) {
                    Text(stringResource(R.string.overnight_draft_open))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = close, modifier = Modifier.testTag("planned-overnight-close")) {
                Text(stringResource(R.string.overnight_review_close))
            }
        },
    )
}

@Composable
private fun PlannedOvernightReviewContent(plan: PlannedOvernightReview, locale: Locale) {
    val formatter = remember(locale) {
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(locale)
    }
    val interval = plan.interval
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OvernightClock(R.string.overnight_review_start, "planned-overnight-start", plan.marker.start,
            plan.zones[plan.marker.start.toLocalDate()], interval?.start, formatter)
        OvernightClock(R.string.overnight_review_end, "planned-overnight-end", plan.marker.endExclusive,
            plan.zones[plan.marker.endExclusive.toLocalDate()], interval?.end, formatter)
        if (interval == null) {
            Text(stringResource(R.string.overnight_review_unresolved),
                modifier = Modifier.testTag("planned-overnight-unresolved"))
        }
    }
}

@Composable
private fun OvernightClock(
    heading: Int, tag: String, saved: LocalDateTime, zone: ZoneId?, resolved: TravelEndpoint?,
    formatter: DateTimeFormatter,
) {
    val zoneText = when {
        resolved != null -> "${resolved.zone.id} (UTC${if (resolved.offset.id == "Z") "+00:00" else resolved.offset.id})"
        zone != null -> zone.id
        else -> stringResource(R.string.overnight_review_zone_unknown)
    }
    Text(stringResource(heading, saved.format(formatter), zoneText), modifier = Modifier.testTag(tag))
}
