package com.vuelty.travel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private data class LodgingComparisonSource(
    val page: TravelGuidePage,
    val places: List<String>,
    val fetchedAt: Instant?,
    val revision: Long?,
)

internal val LocalOnlineTravelGuide = staticCompositionLocalOf { OnlineTravelGuide() }
internal val LocalSavedTravelGuideStore = staticCompositionLocalOf<SavedTravelGuideStore?> { null }

internal fun canSearchOnlineTravelGuide(destination: String): Boolean {
    val lookup = destination.trim()
    return lookup.length in 2..100 && lookup.substringBefore(',').trim().length >= 2 &&
        lookup.none(Char::isISOControl)
}

internal data class GuideBrowserSearchLinks(val query: String, val google: String, val reddit: String)

private val guideBrowserCity = Regex("""[\p{L}][\p{L}\p{M} .’'\-]*""")

/** Only city text explicitly entered in the external search form is accepted. */
internal fun guideBrowserSearchLinks(cityInput: String, kind: TravelGuideKind): GuideBrowserSearchLinks? {
    if (cityInput.any(Char::isISOControl)) return null
    val city = cityInput.trim().replace(Regex(" +"), " ")
    if (city.length !in 2..80 || !guideBrowserCity.matches(city)) return null
    val category = when (kind) {
        TravelGuideKind.Activities -> "things to do"
        TravelGuideKind.Lodging -> "places to stay"
    }
    val query = "$city $category"
    val encoded = URLEncoder.encode(query, "UTF-8").replace("+", "%20")
    return GuideBrowserSearchLinks(
        query = query,
        google = "https://www.google.com/search?q=$encoded",
        reddit = "https://www.reddit.com/search/?q=$encoded",
    )
}

@Composable
private fun ExternalGuideSearch(kind: TravelGuideKind) {
    var show by remember { mutableStateOf(false) }
    TextButton(onClick = { show = !show }, modifier = Modifier.testTag("guide-browser-search-toggle")) {
        Text(stringResource(if (show) R.string.guide_browser_search_hide else R.string.guide_browser_search_show))
    }
    if (!show) return
    // Deliberately blank: do not carry any saved trip, calendar or guide data into this form.
    var city by remember { mutableStateOf("") }
    var unavailable by remember { mutableStateOf(false) }
    val links = LocalUriHandler.current
    val search = guideBrowserSearchLinks(city, kind)
    OutlinedTextField(
        value = city,
        onValueChange = { if (it.length <= 80) { city = it; unavailable = false } },
        label = { Text(stringResource(R.string.guide_browser_search_city)) },
        supportingText = { Text(stringResource(R.string.guide_browser_search_note)) },
        singleLine = true,
        isError = city.isNotBlank() && search == null,
        modifier = Modifier.testTag("guide-browser-search-city"),
    )
    if (search != null) {
        Text(stringResource(R.string.guide_browser_search_query, search.query),
            modifier = Modifier.testTag("guide-browser-search-query"))
        fun open(url: String) {
            unavailable = false
            try { links.openUri(url) } catch (_: IllegalArgumentException) { unavailable = true }
        }
        TextButton(onClick = { open(search.google) }, modifier = Modifier.testTag("guide-browser-search-google")) {
            Text(stringResource(R.string.guide_browser_search_google))
        }
        TextButton(onClick = { open(search.reddit) }, modifier = Modifier.testTag("guide-browser-search-reddit")) {
            Text(stringResource(R.string.guide_browser_search_reddit))
        }
    }
    if (unavailable) Text(stringResource(R.string.guide_browser_search_unavailable))
}

internal fun guideListingRevisionUri(revision: Long?): String? = revision?.takeIf { it > 0 }
    ?.let { "https://en.wikivoyage.org/wiki/Special:PermanentLink/$it" }

@Composable
private fun GuideSourceCredit(page: TravelGuidePage, revision: Long?) {
    val links = LocalUriHandler.current
    TextButton(onClick = { links.openUri(page.source.toString()) }) {
        Text(stringResource(R.string.travel_guide_open, page.title))
    }
    if (revision != null) guideListingRevisionUri(revision)?.let { uri ->
        TextButton(onClick = { links.openUri(uri) }) {
            Text(stringResource(R.string.travel_guide_source_revision, revision))
        }
    }
    TextButton(onClick = { links.openUri("https://en.wikivoyage.org/wiki/Wikivoyage:Copyleft") }) {
        Text(stringResource(R.string.travel_guide_attribution))
    }
}

@Composable
private fun OfficialVenueHoursLink(page: TravelGuidePage, kind: TravelGuideKind, place: String) {
    val uri = officialGuideVenueHours(page, kind, place) ?: return
    val links = LocalUriHandler.current
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0].language
    val label = if (locale == "he" || locale == "iw") R.string.travel_guide_official_venue_hours_hebrew
        else R.string.travel_guide_official_venue_hours
    TextButton(onClick = { links.openUri(uri.toString()) }, modifier = Modifier.testTag("guide-official-venue-hours")) {
        Text(stringResource(label, place))
    }
}

@Composable
internal fun OnlineTravelGuideCard(
    destination: String,
    kind: TravelGuideKind,
    planDay: LocalDate? = null,
    onPlanPair: ((TravelGuidePage, String, String, GuideActivityTiming.FreeSlot, Long, Long) -> Unit)? = null,
    requestedWindow: GuideDayWindowRequest.Window? = null,
    weekDays: List<LocalDate> = emptyList(),
    weekWindow: GuideDayWindowRequest.Window? = null,
    onPlanWeek: ((GuideWeekSelection) -> Unit)? = null,
    onPlanMultiDay: ((GuideWeekSelection) -> Unit)? = null,
    onPlan: ((TravelGuidePage, String, GuideActivityTiming) -> Unit)? = null,
) {
    if (!canSearchOnlineTravelGuide(destination)) return
    val lookup = destination.trim()
    val scope = rememberCoroutineScope()
    val guide = LocalOnlineTravelGuide.current
    val links = LocalUriHandler.current
    val context = LocalContext.current
    val suppliedStore = LocalSavedTravelGuideStore.current
    val store = remember(context, suppliedStore) {
        suppliedStore ?: SavedTravelGuideStore(context.applicationContext.noBackupFilesDir)
    }
    var savedGuide by remember(lookup, kind, store) { mutableStateOf<SavedTravelGuide?>(null) }
    // Restore only the disclosure state; reload the guide from the private cache.
    var savedGuideOpen by key(lookup, kind) { rememberSaveable { mutableStateOf(false) } }
    LaunchedEffect(lookup, kind, store) {
        savedGuide = withContext(Dispatchers.IO) { store.load(lookup, kind) }
    }
    var pages by remember(lookup, kind) { mutableStateOf<List<TravelGuidePage>?>(null) }
    var selected by remember(lookup, kind) { mutableStateOf<TravelGuidePage?>(null) }
    var places by remember(lookup, kind) { mutableStateOf<List<String>?>(null) }
    var revision by remember(lookup, kind) { mutableStateOf<Long?>(null) }
    var reviewedPlace by remember(lookup, kind) { mutableStateOf<String?>(null) }
    var listingsFetchedAt by remember(lookup, kind) { mutableStateOf<Instant?>(null) }
    var compareLodging by remember(lookup, kind) { mutableStateOf<LodgingComparisonSource?>(null) }
    var suggestBuffer by remember(lookup, planDay, requestedWindow) { mutableStateOf("") }
    var suggestWeek by remember(lookup, kind) { mutableStateOf(false) }
    var multiDay by remember(lookup, kind) { mutableStateOf(false) }
    var cachedMultiDay by remember(lookup, kind, store) { mutableStateOf<SavedTravelGuide?>(null) }
    var busy by remember(lookup, kind) { mutableStateOf(false) }
    var failed by remember(lookup, kind) { mutableStateOf(false) }
    fun choose(page: TravelGuidePage) {
        busy = true
        failed = false
        selected = page
        revision = null
        listingsFetchedAt = null
        reviewedPlace = null
        suggestWeek = false
        places = null
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val listings = guide.listings(page, kind)
                    val fetchedAt = Instant.now()
                    val cached = store.save(lookup, kind, page, listings.names, listings.revision)
                    Triple(listings, cached, fetchedAt)
                }
                places = result.first.names
                revision = result.first.revision
                listingsFetchedAt = result.third
                result.second?.let { savedGuide = it }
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
            listingsFetchedAt = null
            reviewedPlace = null
            suggestWeek = false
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
        key(lookup, kind) { ExternalGuideSearch(kind) }
        if (!busy && places == null) savedGuide?.let { cached ->
            TextButton(onClick = { savedGuideOpen = !savedGuideOpen }) {
                Text(stringResource(if (savedGuideOpen) R.string.travel_guide_saved_hide
                    else R.string.travel_guide_saved_open))
            }
            if (savedGuideOpen) {
                Text(stringResource(R.string.travel_guide_saved_date,
                    cached.fetchedAt.atZone(java.time.ZoneOffset.UTC).toLocalDate().toString()),
                    style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.travel_guide_saved_read_only), style = MaterialTheme.typography.bodySmall)
                cached.places.forEach { place ->
                    Text(place)
                    OfficialVenueHoursLink(cached.page, kind, place)
                }
                if (kind == TravelGuideKind.Activities && onPlanMultiDay != null &&
                    weekDays.distinct().size in 1..7 && matchesSavedActivityGuide(cached.page, lookup)
                ) {
                    Text("Saved listing names can be used offline. Opening hours, admission, prices and travel times are not verified.")
                    TextButton(onClick = { cachedMultiDay = cached }) { Text("Plan with saved activities") }
                }
                if (kind == TravelGuideKind.Lodging && cached.places.distinct().size >= 2) {
                    TextButton(onClick = {
                        compareLodging = LodgingComparisonSource(
                            cached.page, cached.places.distinct(), cached.fetchedAt, cached.revision,
                        )
                    }) {
                        Text(lodgingString(R.string.guide_lodging_compare))
                    }
                }
                GuideSourceCredit(cached.page, cached.revision)
            }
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
                    val minutes = requestedWindow?.minutesPerActivity
                    if (kind == TravelGuideKind.Activities && onPlanPair != null && minutes != null && requestedWindow != null) {
                        val suggestions = firstGuideDaySuggestions(found)
                        if (suggestions.size == 2) {
                            Text(stringResource(R.string.travel_guide_day_suggest_note), style = MaterialTheme.typography.bodySmall)
                            GuideTravelBufferField(suggestBuffer, { suggestBuffer = it })
                            val buffer = guideTravelBuffer(suggestBuffer)
                            TextButton(enabled = buffer != null, onClick = {
                                onPlanPair(page, suggestions[0], suggestions[1],
                                    GuideActivityTiming.FreeSlot(requestedWindow.notBefore, minutes), minutes,
                                    checkNotNull(buffer))
                            }) { Text(stringResource(R.string.travel_guide_day_suggest)) }
                        } else {
                            Text(stringResource(R.string.travel_guide_day_suggest_too_few),
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (kind == TravelGuideKind.Activities && onPlanWeek != null &&
                        weekDays.distinct().size >= 2 && matchesSavedActivityGuide(page, lookup) &&
                        firstGuideDaySuggestions(found).size == 2
                    ) {
                        TextButton(onClick = { suggestWeek = true }) {
                            Text(stringResource(R.string.travel_guide_week_suggest))
                        }
                    }
                    if (kind == TravelGuideKind.Activities && onPlanMultiDay != null && weekDays.distinct().size in 3..7 &&
                        matchesSavedActivityGuide(page, lookup)
                    ) {
                        TextButton(onClick = { multiDay = true }) { Text("Plan across several days") }
                    }
                    if (kind == TravelGuideKind.Lodging && found.distinct().size >= 2) {
                        TextButton(onClick = {
                            compareLodging = LodgingComparisonSource(
                                page, found.distinct(), listingsFetchedAt, revision,
                            )
                        }) { Text(lodgingString(R.string.guide_lodging_compare)) }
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
            GuideSourceCredit(page, revision)
        }
    }
    compareLodging?.let { (page, choices, fetchedAt, revision) ->
        GuideLodgingComparison(page, choices, fetchedAt, revision, onDismiss = { compareLodging = null })
    }
    cachedMultiDay?.let { cached ->
        if (onPlanMultiDay != null) {
            GuideMultiDayDialog(cached.page, cached.places.distinct(), weekDays.distinct(), onDismiss = { cachedMultiDay = null }) { selection ->
                cachedMultiDay = null
                onPlanMultiDay(selection.copy(visits = selection.visits.map { it.copy(cachedListingAt = cached.fetchedAt) }))
            }
        }
    }
    if (multiDay && onPlanMultiDay != null) {
        val page = selected
        val candidates = places.orEmpty().map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (page != null && matchesSavedActivityGuide(page, lookup) && candidates.isNotEmpty()) {
            GuideMultiDayDialog(page, candidates, weekDays.distinct(), onDismiss = { multiDay = false }) {
                multiDay = false
                onPlanMultiDay(it)
            }
        }
    }
    if (suggestWeek && onPlanWeek != null) {
        val page = selected
        val suggestions = firstGuideDaySuggestions(places.orEmpty())
        val days = weekDays.distinct()
        if (page != null && matchesSavedActivityGuide(page, lookup) && suggestions.size == 2 && days.size >= 2) {
            GuideWeekSuggestionDialog(page, suggestions, days, weekWindow, onDismiss = { suggestWeek = false }) {
                suggestWeek = false
                onPlanWeek(it)
            }
        }
    }
    selected?.let { page ->
        reviewedPlace?.let { place ->
            var start by remember(page, place, planDay, requestedWindow) {
                mutableStateOf((weekWindow ?: requestedWindow)?.notBefore?.toString().orEmpty())
            }
            var end by remember(page, place, planDay) { mutableStateOf("") }
            var duration by remember(page, place, planDay, requestedWindow) {
                mutableStateOf((weekWindow ?: requestedWindow)?.minutesPerActivity?.toString().orEmpty())
            }
            var findFreeSlot by remember(page, place, planDay) { mutableStateOf(false) }
            var pairBuffer by remember(page, place, planDay) { mutableStateOf("") }
            val buffer = guideTravelBuffer(pairBuffer)
            var pairing by remember(page, place, planDay) { mutableStateOf(false) }
            var second by remember(page, place, planDay) { mutableStateOf<String?>(null) }
            var secondDuration by remember(page, place, planDay, requestedWindow) {
                mutableStateOf((weekWindow ?: requestedWindow)?.minutesPerActivity?.toString().orEmpty())
            }
            var inWeek by remember(page, place, planDay, weekWindow) { mutableStateOf(weekWindow != null) }
            var firstDate by remember(page, place, weekDays) { mutableStateOf<LocalDate?>(null) }
            var secondDate by remember(page, place, weekDays) { mutableStateOf<LocalDate?>(null) }
            val alternatives = places.orEmpty().filterNot { it.equals(place, ignoreCase = true) }
            val free = findFreeSlot || pairing || inWeek || requestedWindow != null
            val timing = guideActivityTiming(start, if (free) duration else end, free)
            val secondMinutes = guideActivityTiming(start, secondDuration, true)
                .let { (it as? GuideActivityTiming.FreeSlot)?.minutes }
            val activeWindow = if (inWeek) weekWindow else requestedWindow
            val earlierThanRequested = activeWindow != null && timing is GuideActivityTiming.FreeSlot &&
                timing.notBefore < activeWindow.notBefore
            val valid = timing != null && !earlierThanRequested && (!pairing || buffer != null) && (!(pairing || inWeek) || (second != null && secondMinutes != null)) &&
                (!inWeek || (firstDate != null && secondDate != null && firstDate != secondDate))
            val canPlan = kind == TravelGuideKind.Activities && planDay != null &&
                (onPlan != null || (weekWindow != null && onPlanWeek != null))
            AlertDialog(
                onDismissRequest = { reviewedPlace = null },
                title = { Text(place) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.travel_guide_listing_source, page.title))
                        Text(stringResource(detailNotice))
                        OfficialVenueHoursLink(page, kind, place)
                        if (inWeek && !valid) Text(stringResource(when {
                            firstDate == null -> R.string.travel_guide_week_need_first
                            timing == null -> R.string.travel_guide_week_need_timing
                            second == null -> R.string.travel_guide_week_need_second
                            secondDate == null || firstDate == secondDate -> R.string.travel_guide_week_need_second_day
                            else -> R.string.travel_guide_week_need_second_duration
                        }), style = MaterialTheme.typography.bodySmall)
                        if (canPlan && planDay != null) {
                            if (inWeek) Text(stringResource(R.string.travel_guide_week_instructions))
                            else Text(stringResource(R.string.travel_guide_plan_day,
                                planDay.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL))))
                            if (!pairing && !inWeek && requestedWindow == null) {
                                TextButton(onClick = { findFreeSlot = !findFreeSlot }) {
                                    Text(stringResource(if (findFreeSlot) R.string.travel_guide_plan_exact
                                        else R.string.travel_guide_plan_find_slot))
                                }
                            }
                            if (!inWeek && onPlanPair != null && alternatives.isNotEmpty()) {
                                TextButton(onClick = { pairing = !pairing }) {
                                    Text(stringResource(if (pairing) R.string.travel_guide_plan_one
                                        else R.string.travel_guide_plan_two))
                                }
                            }
                            if (onPlanWeek != null && weekWindow == null && weekDays.size >= 2 && alternatives.isNotEmpty()) {
                                TextButton(onClick = { inWeek = !inWeek; pairing = false }) {
                                    Text(stringResource(if (inWeek) R.string.travel_guide_plan_one else R.string.travel_guide_week_two))
                                }
                            }
                            if (inWeek) GuideWeekDates(R.string.travel_guide_week_first_day, "first", weekDays,
                                firstDate, secondDate) { firstDate = it }
                            OutlinedTextField(start, { if (it.length <= 5) start = it }, singleLine = true,
                                label = { Text(stringResource(if (free) R.string.travel_guide_plan_not_before
                                    else R.string.travel_guide_plan_start)) },
                                modifier = Modifier.testTag("guide-activity-start"))
                            if (earlierThanRequested && activeWindow != null) {
                                Text(stringResource(R.string.travel_guide_day_window_floor, activeWindow.notBefore.toString()))
                            }
                            if (free) {
                                OutlinedTextField(duration, { if (it.length <= 4) duration = it }, singleLine = true,
                                    label = { Text(stringResource(R.string.travel_guide_plan_duration)) },
                                    modifier = Modifier.testTag("guide-activity-duration"))
                            } else {
                                OutlinedTextField(end, { if (it.length <= 5) end = it }, singleLine = true,
                                    label = { Text(stringResource(R.string.travel_guide_plan_end)) },
                                    modifier = Modifier.testTag("guide-activity-end"))
                            }
                            if (pairing || inWeek) {
                                Text(stringResource(R.string.travel_guide_plan_pick_second))
                                alternatives.forEach { other ->
                                    TextButton(onClick = { second = other },
                                        modifier = Modifier.testTag("guide-activity-second-$other")) {
                                        Text(if (second == other) "✓ $other" else other)
                                    }
                                }
                                if (inWeek) GuideWeekDates(R.string.travel_guide_week_second_day, "second", weekDays,
                                    secondDate, firstDate) { secondDate = it }
                                OutlinedTextField(secondDuration, { if (it.length <= 4) secondDuration = it },
                                    singleLine = true,
                                    label = { Text(stringResource(R.string.travel_guide_plan_second_duration)) },
                                    modifier = Modifier.testTag("guide-activity-second-duration"))
                                if (pairing) GuideTravelBufferField(pairBuffer, { pairBuffer = it })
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
                                if (inWeek && timing is GuideActivityTiming.FreeSlot) {
                                    val other = second
                                    val firstDay = firstDate
                                    val secondDay = secondDate
                                    if (other != null && secondMinutes != null && firstDay != null && secondDay != null) {
                                        onPlanWeek?.invoke(GuideWeekSelection(page, listOf(
                                            GuideWeekVisit(place, firstDay, timing),
                                            GuideWeekVisit(other, secondDay, timing.copy(minutes = secondMinutes)))))
                                    }
                                } else if (pairing && timing is GuideActivityTiming.FreeSlot) {
                                    val other = second
                                    if (other != null && secondMinutes != null) {
                                        onPlanPair?.invoke(page, place, other, timing, secondMinutes, checkNotNull(buffer))
                                    }
                                } else onPlan?.invoke(page, place, timing)
                            }
                        }) { Text(stringResource(when {
                            inWeek -> R.string.travel_guide_week_review
                            pairing -> R.string.travel_guide_plan_review_two
                            else -> R.string.travel_guide_plan_review
                        })) }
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
private fun GuideWeekSuggestionDialog(
    page: TravelGuidePage,
    suggestions: List<String>,
    days: List<LocalDate>,
    window: GuideDayWindowRequest.Window?,
    onDismiss: () -> Unit,
    onReview: (GuideWeekSelection) -> Unit,
) {
    var firstDate by remember(page, suggestions, days) { mutableStateOf<LocalDate?>(null) }
    var secondDate by remember(page, suggestions, days) { mutableStateOf<LocalDate?>(null) }
    var start by remember(page, suggestions, days, window) { mutableStateOf(window?.notBefore?.toString().orEmpty()) }
    var firstMinutes by remember(page, suggestions, days, window) { mutableStateOf(window?.minutesPerActivity?.toString().orEmpty()) }
    var secondMinutes by remember(page, suggestions, days, window) { mutableStateOf(window?.minutesPerActivity?.toString().orEmpty()) }
    val one = guideActivityTiming(start, firstMinutes, true) as? GuideActivityTiming.FreeSlot
    val two = guideActivityTiming(start, secondMinutes, true) as? GuideActivityTiming.FreeSlot
    val respectsFloor = window == null || (one != null && one.notBefore >= window.notBefore)
    val first = firstDate?.takeIf { it in days }
    val second = secondDate?.takeIf { it in days && it != first }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.travel_guide_week_suggest)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.travel_guide_week_suggest_note))
                if (window != null) Text(stringResource(R.string.travel_guide_week_window_floor, window.notBefore.toString()))
                OutlinedTextField(start, { if (it.length <= 5) start = it }, singleLine = true,
                    label = { Text(stringResource(R.string.travel_guide_plan_not_before)) },
                    modifier = Modifier.testTag("guide-week-auto-start"))
                Text(suggestions[0], style = MaterialTheme.typography.titleSmall)
                GuideWeekDates(R.string.travel_guide_week_first_day, "auto-first", days, firstDate, secondDate) {
                    firstDate = it
                }
                OutlinedTextField(firstMinutes, { if (it.length <= 4) firstMinutes = it }, singleLine = true,
                    label = { Text(stringResource(R.string.travel_guide_plan_duration)) },
                    modifier = Modifier.testTag("guide-week-auto-first-minutes"))
                Text(suggestions[1], style = MaterialTheme.typography.titleSmall)
                GuideWeekDates(R.string.travel_guide_week_second_day, "auto-second", days, secondDate, firstDate) {
                    secondDate = it
                }
                OutlinedTextField(secondMinutes, { if (it.length <= 4) secondMinutes = it }, singleLine = true,
                    label = { Text(stringResource(R.string.travel_guide_plan_second_duration)) },
                    modifier = Modifier.testTag("guide-week-auto-second-minutes"))
            }
        },
        confirmButton = {
            TextButton(enabled = first != null && second != null && one != null && two != null && respectsFloor, onClick = {
                if (first != null && second != null && one != null && two != null && respectsFloor) {
                    onReview(GuideWeekSelection(page, listOf(
                        GuideWeekVisit(suggestions[0], first, one), GuideWeekVisit(suggestions[1], second, two))))
                }
            }) { Text(stringResource(R.string.travel_guide_week_review)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.travel_guide_close_listing)) }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GuideWeekDates(
    label: Int, tag: String, days: List<LocalDate>, selected: LocalDate?, unavailable: LocalDate?,
    onSelect: (LocalDate) -> Unit,
) {
    Text(stringResource(label))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        days.forEach { date ->
            FilterChip(selected = date == selected, enabled = date != unavailable, onClick = { onSelect(date) },
                label = { Text(date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))) },
                modifier = Modifier.testTag("guide-week-$tag-$date"))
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


@Composable
private fun GuideTravelBufferField(value: String, onChange: (String) -> Unit) {
    OutlinedTextField(value, { if (it.length <= 4) onChange(it) }, singleLine = true,
        label = { Text(stringResource(R.string.travel_guide_travel_buffer_label)) },
        supportingText = { Text(stringResource(R.string.travel_guide_travel_buffer_hint)) },
        isError = guideTravelBuffer(value) == null,
        modifier = Modifier.testTag("guide-activity-travel-buffer"))
}
