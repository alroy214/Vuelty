package com.vuelty.travel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

internal val LocalOnlineTravelGuide = staticCompositionLocalOf { OnlineTravelGuide() }

internal fun canSearchOnlineTravelGuide(destination: String): Boolean {
    val lookup = destination.trim()
    return lookup.length in 2..100 && lookup.substringBefore(',').trim().length >= 2 &&
        lookup.none(Char::isISOControl)
}

@Composable
internal fun OnlineTravelGuideCard(
    destination: String,
    kind: TravelGuideKind,
    planDay: LocalDate? = null,
    onPlanPair: ((TravelGuidePage, String, String, GuideActivityTiming.FreeSlot, Long) -> Unit)? = null,
    onPlan: ((TravelGuidePage, String, GuideActivityTiming) -> Unit)? = null,
) {
    if (!canSearchOnlineTravelGuide(destination)) return
    val lookup = destination.trim()
    val scope = rememberCoroutineScope()
    val guide = LocalOnlineTravelGuide.current
    val links = LocalUriHandler.current
    var pages by remember(lookup, kind) { mutableStateOf<List<TravelGuidePage>?>(null) }
    var selected by remember(lookup, kind) { mutableStateOf<TravelGuidePage?>(null) }
    var places by remember(lookup, kind) { mutableStateOf<List<String>?>(null) }
    var reviewedPlace by remember(lookup, kind) { mutableStateOf<String?>(null) }
    var busy by remember(lookup, kind) { mutableStateOf(false) }
    var failed by remember(lookup, kind) { mutableStateOf(false) }
    fun choose(page: TravelGuidePage) {
        busy = true
        failed = false
        selected = page
        reviewedPlace = null
        places = null
        scope.launch {
            try {
                places = withContext(Dispatchers.IO) { guide.places(page, kind) }
            } catch (_: IOException) {
                failed = true
            } finally {
                busy = false
            }
        }
    }
    val results = pages.orEmpty()
    val detailNotice = if (kind == TravelGuideKind.Lodging) R.string.travel_guide_lodging_verify
        else R.string.travel_guide_verify
    val districts = selected?.takeIf { !busy && places?.size?.let { size -> size <= THIN_GUIDE_LISTING_LIMIT } == true }
        ?.let { districtGuideAlternatives(it, results, lookup.substringBefore(',')) }.orEmpty()
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        TextButton(enabled = !busy, onClick = {
            busy = true
            failed = false
            selected = null
            reviewedPlace = null
            places = null
            pages = null
            scope.launch {
                try {
                    pages = withContext(Dispatchers.IO) { guide.search(lookup) }
                } catch (_: IOException) {
                    failed = true
                } finally {
                    busy = false
                }
            }
        }) {
            Text(stringResource(if (kind == TravelGuideKind.Activities)
                R.string.travel_guide_find_activities else R.string.travel_guide_find_lodging))
        }
        if (busy) Text(stringResource(R.string.itinerary_preview_loading))
        if (failed && selected == null) Text(stringResource(R.string.travel_guide_unavailable))
        if (!busy && pages != null && districts.isEmpty()) {
            if (results.isEmpty()) Text(stringResource(R.string.travel_guide_no_destination, lookup))
            else Text(stringResource(R.string.travel_guide_choose_destination, lookup))
            results.forEach { page -> GuideChoice(page, onClick = { choose(page) }) }
        }
        selected?.let { page ->
            val found = places
            if (failed && !busy) {
                Text(stringResource(R.string.travel_guide_listings_unavailable, page.title))
                TextButton(onClick = { choose(page) }) {
                    Text(stringResource(R.string.travel_guide_retry_listings))
                }
            }
            if (!busy && found != null) {
                if (found.isNotEmpty()) {
                    Text(stringResource(detailNotice), style = MaterialTheme.typography.bodySmall)
                    if (found.size == GUIDE_LISTING_LIMIT) {
                        Text(stringResource(R.string.travel_guide_shortlist, GUIDE_LISTING_LIMIT),
                            style = MaterialTheme.typography.bodySmall)
                    }
                    found.forEach { place ->
                        TextButton(onClick = { reviewedPlace = place }) { Text(place) }
                    }
                } else if (districts.isEmpty()) {
                    Text(stringResource(R.string.travel_guide_no_listings))
                }
                if (districts.isNotEmpty()) {
                    val message = if (found.isEmpty()) R.string.travel_guide_try_district
                        else R.string.travel_guide_few_try_district
                    Text(stringResource(message, page.title), style = MaterialTheme.typography.titleSmall)
                    districts.forEach { district -> GuideChoice(district, onClick = { choose(district) }) }
                    TextButton(onClick = {
                        selected = null
                        places = null
                    }) { Text(stringResource(R.string.travel_guide_choose_another)) }
                }
            }
            TextButton(onClick = { links.openUri(page.source.toString()) }) {
                Text(stringResource(R.string.travel_guide_open, page.title))
            }
        }
    }
    selected?.let { page ->
        reviewedPlace?.let { place ->
            var start by remember(page, place, planDay) { mutableStateOf("") }
            var end by remember(page, place, planDay) { mutableStateOf("") }
            var duration by remember(page, place, planDay) { mutableStateOf("") }
            var findFreeSlot by remember(page, place, planDay) { mutableStateOf(false) }
            var pairing by remember(page, place, planDay) { mutableStateOf(false) }
            var second by remember(page, place, planDay) { mutableStateOf<String?>(null) }
            var secondDuration by remember(page, place, planDay) { mutableStateOf("") }
            val alternatives = places.orEmpty().filterNot { it.equals(place, ignoreCase = true) }
            val free = findFreeSlot || pairing
            val timing = guideActivityTiming(start, if (free) duration else end, free)
            val secondMinutes = guideActivityTiming(start, secondDuration, true)
                .let { (it as? GuideActivityTiming.FreeSlot)?.minutes }
            val valid = timing != null && (!pairing || (second != null && secondMinutes != null))
            val canPlan = kind == TravelGuideKind.Activities && planDay != null && onPlan != null
            AlertDialog(
                onDismissRequest = { reviewedPlace = null },
                title = { Text(place) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.travel_guide_listing_source, page.title))
                        Text(stringResource(detailNotice))
                        if (canPlan && planDay != null) {
                            Text(stringResource(R.string.travel_guide_plan_day,
                                planDay.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL))))
                            if (!pairing) {
                                TextButton(onClick = { findFreeSlot = !findFreeSlot }) {
                                    Text(stringResource(if (findFreeSlot) R.string.travel_guide_plan_exact
                                        else R.string.travel_guide_plan_find_slot))
                                }
                            }
                            if (onPlanPair != null && alternatives.isNotEmpty()) {
                                TextButton(onClick = { pairing = !pairing }) {
                                    Text(stringResource(if (pairing) R.string.travel_guide_plan_one
                                        else R.string.travel_guide_plan_two))
                                }
                            }
                            OutlinedTextField(start, { if (it.length <= 5) start = it }, singleLine = true,
                                label = { Text(stringResource(if (free) R.string.travel_guide_plan_not_before
                                    else R.string.travel_guide_plan_start)) },
                                modifier = Modifier.testTag("guide-activity-start"))
                            if (free) {
                                OutlinedTextField(duration, { if (it.length <= 4) duration = it }, singleLine = true,
                                    label = { Text(stringResource(R.string.travel_guide_plan_duration)) },
                                    modifier = Modifier.testTag("guide-activity-duration"))
                            } else {
                                OutlinedTextField(end, { if (it.length <= 5) end = it }, singleLine = true,
                                    label = { Text(stringResource(R.string.travel_guide_plan_end)) },
                                    modifier = Modifier.testTag("guide-activity-end"))
                            }
                            if (pairing) {
                                Text(stringResource(R.string.travel_guide_plan_pick_second))
                                alternatives.forEach { other ->
                                    TextButton(onClick = { second = other },
                                        modifier = Modifier.testTag("guide-activity-second-$other")) {
                                        Text(if (second == other) "✓ $other" else other)
                                    }
                                }
                                OutlinedTextField(secondDuration, { if (it.length <= 4) secondDuration = it },
                                    singleLine = true,
                                    label = { Text(stringResource(R.string.travel_guide_plan_second_duration)) },
                                    modifier = Modifier.testTag("guide-activity-second-duration"))
                            }
                            TextButton(onClick = { links.openUri(page.source.toString()) }) {
                                Text(stringResource(R.string.travel_guide_open, page.title))
                            }
                        }
                    }
                },
                confirmButton = {
                    if (canPlan) {
                        TextButton(enabled = valid, onClick = {
                            if (valid && timing != null) {
                                reviewedPlace = null
                                if (pairing && timing is GuideActivityTiming.FreeSlot) {
                                    val other = second
                                    if (other != null && secondMinutes != null) {
                                        onPlanPair?.invoke(page, place, other, timing, secondMinutes)
                                    }
                                } else onPlan?.invoke(page, place, timing)
                            }
                        }) { Text(stringResource(if (pairing) R.string.travel_guide_plan_review_two
                            else R.string.travel_guide_plan_review)) }
                    } else {
                        TextButton(onClick = { links.openUri(page.source.toString()) }) {
                            Text(stringResource(R.string.travel_guide_open, page.title))
                        }
                    }
                },
                dismissButton = {
                    TextButton(onClick = { reviewedPlace = null }) {
                        Text(stringResource(R.string.travel_guide_close_listing))
                    }
                }
            )
        }
    }
}

@Composable
private fun GuideChoice(page: TravelGuidePage, onClick: () -> Unit) {
    TextButton(onClick = onClick) {
        Column {
            Text(page.title)
            page.description?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}
