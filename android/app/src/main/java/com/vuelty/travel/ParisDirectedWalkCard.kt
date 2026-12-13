package com.vuelty.travel

import androidx.compose.material3.AlertDialog
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class ParisWalkReviewSources(
    val route: (IgnRoutePoint, IgnRoutePoint) -> IgnWalkingRouteResult = IgnWalkingRouteAdapter()::route,
    val hours: (LocalDate, () -> Instant) -> TuileriesSeasonalHours? = ::readTuileriesSeasonalHours,
)

internal val LocalParisWalkReviewSources = staticCompositionLocalOf { ParisWalkReviewSources() }

private sealed interface WalkCheck {
    data object NotRequested : WalkCheck
    data object Loading : WalkCheck
    data object Unavailable : WalkCheck
    data class Ready(
        val evidence: ParisDirectedWalkReview,
        val first: ReviewedGardenVisit?,
        val twoStop: ParisTwoStopFeasibility?,
        val monceauHours: PublishedMonceauHours? = null,
        val approval: ReviewedParisWalkPair? = null,
    ) : WalkCheck
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ParisDirectedWalkCard(
    repository: TripRepository, workspace: CalendarWorkspace, day: LocalDate, first: ReviewedGardenVisit?,
    target: ParisWalkTarget = ParisWalkTarget.TUILERIES,
    nelsonHours: PublishedParisGardenHours? = null,
    nelsonLength: ParisGardenVisitLength = ParisGardenVisitLength.STANDARD,
    saving: Boolean = false,
    onPairApproved: ((ReviewedParisWalkPair) -> Unit)? = null,
    budget: ParisWalkBudget = ParisWalkBudget.NO_LIMIT,
    onBudgetChange: ((ParisWalkBudget) -> Unit)? = null,
    onCompareTuileries: (() -> Unit)? = null,
    comparisonRequested: Boolean = false,
    onComparisonConsumed: () -> Unit = {},
) {
    val selected = DayPreviewContext(workspace.trip.id, workspace.calendar.revision, day, parisReviewZone)
    val job = rememberCoroutineScope()
    val uri = LocalUriHandler.current
    val now = LocalParisGardenReviewRuntime.current.now
    val sources = LocalParisWalkReviewSources.current
    val needsBoth = target == ParisWalkTarget.MONCEAU
    val city = LocalMonceauHoursReader.current
    var result by remember(selected, target, nelsonHours, nelsonLength) { mutableStateOf<WalkCheck>(WalkCheck.NotRequested) }
    var pending by remember(selected, target, nelsonHours, nelsonLength, result, budget) { mutableStateOf(false) }
    LaunchedEffect(result, selected) {
        val ready = result as? WalkCheck.Ready ?: return@LaunchedEffect
        val read = ready.evidence
        val end = minOf(read.checkedAt.plusSeconds(600), day.plusDays(1).atStartOfDay(parisReviewZone).toInstant())
        ready.twoStop?.expiresAt?.takeIf { it < end }?.let {
            delay(Duration.between(now(), it).toMillis().coerceAtLeast(0))
            result = if (needsBoth) WalkCheck.NotRequested else ready.copy(twoStop = null)
            return@LaunchedEffect
        }
        delay(Duration.between(now(), end).toMillis().coerceAtLeast(0))
        result = WalkCheck.NotRequested
    }

    val destination = remember(selected, target) { BringIntoViewRequester() }
    val canCheck = !saving && result != WalkCheck.Loading &&
        (!needsBoth || nelsonHours?.isFreshForPair(selected, now()) == true)
    fun runCheck() {
        if (!canCheck || result == WalkCheck.Loading) return
        result = WalkCheck.Loading
        job.launch {
            result = try {
                withContext(Dispatchers.IO) {
                    if (needsBoth) {
                        if (nelsonHours == null) WalkCheck.Unavailable else
                            readSelectedMonceauPair(repository, workspace, selected, nelsonHours, nelsonLength,
                                now, city, sources.route)
                                ?: WalkCheck.Unavailable
                    } else {
                        val evidence = readSelectedWalk(repository, workspace, selected, now) { context, clock ->
                            readParisDirectedWalk(context, clock, route = sources.route)
                        }
                        if (evidence == null) WalkCheck.Unavailable else {
                            WalkCheck.Ready(evidence, first, first?.let {
                                readSelectedTwoStop(repository, workspace, selected, it, evidence, now, sources.hours)
                            })
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                WalkCheck.Unavailable
            }
        }
    }
    LaunchedEffect(comparisonRequested) {
        if (!comparisonRequested || needsBoth) return@LaunchedEffect
        // Consume the tap once. The card can reuse a still-current comparison without another read.
        onComparisonConsumed()
        val current = result as? WalkCheck.Ready
        val alreadyChecked = current != null && current.evidence.visibleAt(selected, now()) &&
            current.twoStop?.let { now() < it.expiresAt } == true &&
            sameFirstVisit(current.first, first)
        if (!alreadyChecked && first?.isFresh(now()) == true) runCheck()
        job.launch { destination.bringIntoView() }
    }

    Column(Modifier.bringIntoViewRequester(destination)) {
        Text(stringResource(if (needsBoth) R.string.itinerary_monceau_walk_title else R.string.itinerary_walk_title),
            style = MaterialTheme.typography.titleSmall)
        Text(stringResource(if (needsBoth) R.string.itinerary_monceau_walk_endpoints else R.string.itinerary_walk_endpoints))
        if (needsBoth && onBudgetChange != null) {
            Text(stringResource(R.string.itinerary_walk_budget_prompt))
            ParisWalkBudget.entries.chunked(2).forEach { choices ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    choices.forEach { choice ->
                        FilterChip(
                            selected = budget == choice,
                            enabled = !saving,
                            onClick = { onBudgetChange(choice) },
                            label = { Text(walkingBudgetLabel(choice)) },
                        )
                    }
                }
            }
        }
        if (needsBoth && nelsonHours == null) Text(stringResource(R.string.itinerary_monceau_walk_first_needed))
        TextButton(
            enabled = canCheck,
            onClick = ::runCheck,
        ) { Text(stringResource(if (needsBoth) R.string.itinerary_monceau_walk_check else R.string.itinerary_walk_check)) }

        when (val current = result) {
            WalkCheck.NotRequested -> Unit
            WalkCheck.Loading -> Text(stringResource(R.string.itinerary_walk_loading))
            WalkCheck.Unavailable -> Text(stringResource(if (needsBoth)
                R.string.itinerary_monceau_walk_unavailable else R.string.itinerary_walk_unavailable))
            is WalkCheck.Ready -> if (current.evidence.visibleAt(selected, now()) &&
                (!needsBoth || (nelsonHours?.isFreshForPair(selected, now()) == true &&
                    current.twoStop?.let { now() < it.expiresAt } == true))
            ) {
                val evidence = current.evidence
                val appliedBudget = budget
                val max = appliedBudget.maxMinutes
                val estimate = appliedBudget.estimateMinutes(evidence.durationSeconds)
                if (max != null && estimate != null && !appliedBudget.permits(evidence.durationSeconds)) {
                    Text(stringResource(R.string.itinerary_walk_budget_exceeded, estimate, max))
                    if (needsBoth && onCompareTuileries != null) {
                        if (first?.isFresh(now()) == true) {
                            TextButton(enabled = !saving, onClick = onCompareTuileries) {
                                Text(stringResource(R.string.itinerary_compare_tuileries_check))
                            }
                        } else {
                            Text(stringResource(R.string.itinerary_compare_tuileries_no_first))
                        }
                    }
                } else {
                    Text(stringResource(R.string.itinerary_walk_estimate, evidence.distanceMeters.roundToInt(),
                        ceil(evidence.durationSeconds / 60).toInt(), evidence.graphDate.toString()))
                    DirectedWalkSchematic(evidence.geometry, target)
                    Text(stringResource(R.string.itinerary_walk_limits))
                    val twoStop = current.twoStop
                    if (twoStop != null && (needsBoth || sameFirstVisit(current.first, first)) && now() < twoStop.expiresAt) {
                        val time = DateTimeFormatter.ofPattern("HH:mm").withZone(parisReviewZone)
                        Text(stringResource(R.string.itinerary_walk_sequence_title),
                            style = MaterialTheme.typography.titleSmall)
                        Text(stringResource(R.string.itinerary_walk_sequence_first,
                            time.format(twoStop.firstVisit.start), time.format(twoStop.firstVisit.endExclusive)))
                        Text(stringResource(R.string.itinerary_walk_sequence_leg, ceil(evidence.durationSeconds / 60).toInt()))
                        Text(stringResource(if (needsBoth) R.string.itinerary_monceau_walk_sequence_last
                            else R.string.itinerary_walk_sequence_last,
                            time.format(twoStop.secondVisit.start), time.format(twoStop.secondVisit.endExclusive)))
                        current.monceauHours?.let { hours ->
                            Text(stringResource(R.string.itinerary_monceau_walk_hours, time.format(hours.opening.start),
                                time.format(hours.opening.endExclusive), time.format(hours.opening.endExclusive.minusSeconds(900))))
                        }
                        Text(stringResource(if (needsBoth) R.string.itinerary_monceau_walk_limits
                            else R.string.itinerary_walk_two_stop_limits))
                        if (!needsBoth) Text(stringResource(R.string.itinerary_compare_tuileries_preview_only))
                        val approval = current.approval?.restrictedTo(appliedBudget)
                        if (approval != null && onPairApproved != null &&
                            workspace.calendar.events.none { it.id in reviewedParisWalkPairIds(day) }
                        ) {
                            TextButton(enabled = !saving, onClick = { pending = true }) {
                                Text(stringResource(R.string.itinerary_walk_review_add))
                            }
                            if (pending) {
                                AlertDialog(
                                    onDismissRequest = { pending = false },
                                    title = { Text(stringResource(R.string.itinerary_walk_add_title)) },
                                    text = {
                                        Column {
                                            Text(stringResource(
                                                R.string.itinerary_walk_add_details, workspace.trip.title, day.toString(),
                                                time.format(twoStop.firstVisit.start), time.format(twoStop.firstVisit.endExclusive),
                                                time.format(twoStop.walk.start), time.format(twoStop.walk.endExclusive),
                                                time.format(twoStop.secondVisit.start), time.format(twoStop.secondVisit.endExclusive),
                                            ))
                                            Text(stringResource(
                                                R.string.itinerary_walk_budget_summary, walkingBudgetLabel(appliedBudget),
                                            ))
                                        }
                                    },
                                    dismissButton = { TextButton(onClick = { pending = false }) {
                                        Text(stringResource(R.string.itinerary_approve_cancel))
                                    } },
                                    confirmButton = { TextButton(
                                        enabled = !saving,
                                        onClick = {
                                            pending = false
                                            onPairApproved(approval)
                                        },
                                    ) { Text(stringResource(R.string.itinerary_walk_add_confirm)) } },
                                )
                            }
                        }
                    } else if (current.first != null && sameFirstVisit(current.first, first)) {
                        Text(stringResource(R.string.itinerary_walk_two_stop_unavailable))
                    } else if (first != null) {
                        Text(stringResource(R.string.itinerary_walk_two_stop_recheck))
                    }
                    TextButton(onClick = { runCatching { uri.openUri(evidence.request.toString()) } }) {
                        Text(stringResource(R.string.itinerary_walk_ign_source))
                    }
                    TextButton(onClick = {
                        runCatching { uri.openUri((if (needsBoth) parisMonceauSource else tuileriesSeasonalSource).toString()) }
                    }) { Text(stringResource(if (needsBoth) R.string.itinerary_monceau_walk_city_source
                        else R.string.itinerary_walk_louvre_source)) }
                }
            }
        }
    }
}

@Composable
private fun walkingBudgetLabel(budget: ParisWalkBudget): String =
    budget.maxMinutes?.let { stringResource(R.string.itinerary_walk_budget_minutes, it) }
        ?: stringResource(R.string.itinerary_walk_budget_unlimited)

internal fun readSelectedWalk(
    repository: TripRepository,
    workspace: CalendarWorkspace,
    selected: DayPreviewContext,
    now: () -> Instant = Instant::now,
    source: (DayPreviewContext, () -> Instant) -> ParisDirectedWalkReview? =
        { context, clock -> readParisDirectedWalk(context, clock) },
): ParisDirectedWalkReview? {
    fun readDay() = repository.selectedDayReviewData(
        selected.tripId, selected.date, selected.revision, parisReviewZone,
    )
    val before = readDay() as? SelectedDayReviewData.Current ?: return null
    if (before.zone != parisReviewZone || before.timeline.trip != workspace.trip ||
        parisTripEvidenceScope(before.timeline.trip, selected.date, now()) != ParisTripEvidenceScope.ELIGIBLE
    ) return null
    val review = source(selected, now) ?: return null
    if (readDay() != before) return null
    return review.takeIf { it.visibleAt(selected, now()) }
}

private fun sameFirstVisit(first: ReviewedGardenVisit?, second: ReviewedGardenVisit?): Boolean =
    first != null && second != null && first.day == second.day &&
        first.checkedAt == second.checkedAt && first.timing == second.timing

private fun readSelectedTwoStop(
    repository: TripRepository,
    workspace: CalendarWorkspace,
    selected: DayPreviewContext,
    first: ReviewedGardenVisit,
    route: ParisDirectedWalkReview,
    now: () -> Instant,
    readHours: (LocalDate, () -> Instant) -> TuileriesSeasonalHours?,
): ParisTwoStopFeasibility? {
    fun readDay() = repository.selectedDayReviewData(
        selected.tripId, selected.date, selected.revision, parisReviewZone,
    )
    val before = readDay() as? SelectedDayReviewData.Current ?: return null
    if (before.zone != parisReviewZone || before.timeline.trip != workspace.trip ||
        parisTripEvidenceScope(before.timeline.trip, selected.date, now()) != ParisTripEvidenceScope.ELIGIBLE ||
        !first.isFresh(now()) || !route.visibleAt(selected, now())
    ) return null
    val hours = readHours(selected.date, now) ?: return null
    if (readDay() != before) return null
    return provisionalTwoStopFeasibility(selected, before.timeline, first, route, hours, now())
}

private fun readSelectedMonceauPair(
    repository: TripRepository,
    workspace: CalendarWorkspace,
    selected: DayPreviewContext,
    nelsonHours: PublishedParisGardenHours,
    nelsonLength: ParisGardenVisitLength,
    now: () -> Instant,
    readHours: (LocalDate) -> PublishedMonceauHours?,
    readRoute: (IgnRoutePoint, IgnRoutePoint) -> IgnWalkingRouteResult,
): WalkCheck.Ready? {
    fun readDay() = repository.selectedDayReviewData(
        selected.tripId, selected.date, selected.revision, parisReviewZone,
    )
    val before = readDay() as? SelectedDayReviewData.Current ?: return null
    if (before.zone != parisReviewZone || before.timeline.trip != workspace.trip ||
        !nelsonHours.isFreshForPair(selected, now()) ||
        parisTripEvidenceScope(before.timeline.trip, selected.date, now()) != ParisTripEvidenceScope.ELIGIBLE
    ) return null
    val hours = readHours(selected.date) ?: return null
    val clock = now()
    if (readDay() != before || !nelsonHours.isFreshForPair(selected, clock) || hours.date != selected.date ||
        hours.checkedAt.atZone(parisReviewZone).toLocalDate() != selected.date ||
        hours.checkedAt > clock || clock >= hours.checkedAt.plusSeconds(600) ||
        clock.plus(nelsonLength.duration).plusSeconds(30 * 60L) >= hours.opening.endExclusive.minusSeconds(900)
    ) return null
    val route = readParisDirectedWalk(selected, now, ParisWalkTarget.MONCEAU, readRoute) ?: return null
    if (readDay() != before) return null
    val approval = ReviewedParisWalkPair.from(
        selected, before.timeline, nelsonHours, nelsonLength, route, hours, now(),
    ) ?: return null
    return WalkCheck.Ready(route, null, approval.shown, hours, approval)
}
