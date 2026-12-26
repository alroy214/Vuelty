package com.vuelty.travel

import android.os.CancellationSignal
import android.text.BidiFormatter
import android.text.TextDirectionHeuristics
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import java.io.IOException
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal sealed interface LocalAskResult {
    data class Answer(val text: String, val searchUnavailable: Boolean = false) : LocalAskResult
    data class Grounded(val sources: List<LocalAskSource>, val note: String?) : LocalAskResult
    data class Unavailable(@androidx.annotation.StringRes val message: Int) : LocalAskResult
}

internal data class LocalAskSource(val title: String, val excerpt: String, val url: String)

/** Only the explicitly submitted text can cross the local engine boundary. */
internal suspend fun chosenIndependentAsk(
    enabled: Boolean, chosen: Boolean, raw: String, invoke: suspend (String) -> LocalAskResult,
): LocalAskResult {
    val prompt = raw.trim()
    if (!enabled || !chosen || prompt.isEmpty() || prompt.length > 180)
        return LocalAskResult.Unavailable(R.string.local_model_unavailable_build)
    return invoke(prompt)
}

private suspend fun askInstalledQwen(context: android.content.Context, prompt: String): LocalAskResult =
    withContext(Dispatchers.IO) {
        suspendCancellableCoroutine { continuation ->
            val signal = CancellationSignal()
            continuation.invokeOnCancellation { signal.cancel() }
            try {
                val result = EngineSelectedModelCaller.ask(context, true, true,
                    EngineCompanionBinding.Model.QWEN, prompt, signal)
                continuation.resume(if (result.status == EngineInferenceClientBinding.Status.ANSWER)
                    LocalAskResult.Answer(result.answer) else LocalAskResult.Unavailable(R.string.local_model_error))
            } catch (failure: Exception) {
                continuation.resumeWithException(failure)
            }
        }
    }

private sealed interface AssistantAnswer {
    data object None : AssistantAnswer
    data class Local(val result: LocalAskResult) : AssistantAnswer
    data object Planning : AssistantAnswer
    data object StartItinerary : AssistantAnswer
    data class ItineraryNeedsDayZone(val date: LocalDate) : AssistantAnswer
    data object ClarifyDate : AssistantAnswer
    data object OutsideTrip : AssistantAnswer
    data class InvalidRouteDate(val askedInHebrew: Boolean) : AssistantAnswer
    data class Plan(
        val day: LocalDate, val options: List<NantesDayOption>, val needsZone: Boolean,
        val requestedWindow: GuideDayWindowRequest.Window? = null,
        val requestedBreakMinutes: Long? = null,
        val datedClock: ZoneId? = null,
        val confirmedDatedClock: Boolean = false,
    ) : AssistantAnswer
    data object InvalidDayWindow : AssistantAnswer
    data class Draft(val value: CalendarAssistantDraft) : AssistantAnswer
    data class BreakDraft(val value: CalendarAssistantDraft, val displayedZone: ZoneId,
        val confirmedZone: Boolean) : AssistantAnswer
    data class MoveDraft(val value: CalendarAssistantDraft, val zone: ZoneId, val confirmed: Boolean) : AssistantAnswer
    data class GuideDraft(val value: CalendarAssistantDraft, val returnPlan: Plan? = null) : AssistantAnswer
    data class GuidePair(
        val draft: GuideDayOrderDraft, val returnPlan: Plan? = null, val suggestedBreak: GuideDayBreak? = null,
    ) : AssistantAnswer
    data object ClarifyDayBreak : AssistantAnswer
    data class GuideWeek(val draft: GuideWeekDraft) : AssistantAnswer
    data class Guide(val kind: TravelGuideKind) : AssistantAnswer
    data class Stay(val night: LocalDate) : AssistantAnswer
    data class WeekActivities(val draft: AssistantWeekActivities) : AssistantAnswer
    data class TimedGuideWeek(val days: List<LocalDate>, val window: GuideDayWindowRequest.Window) : AssistantAnswer
    data object InvalidWeekWindow : AssistantAnswer
    data class ParisWeekUnavailable(val range: AssistantHorizonRequest.Week) : AssistantAnswer
    data class WeekFree(val minutes: Long, val days: List<AssistantWeekFreeDay>) : AssistantAnswer
    data class Week(val days: List<AssistantDayGrid>) : AssistantAnswer
    data class Replan(val date: LocalDate, val changes: List<AssistantChange>) : AssistantAnswer
    data class Route(val checked: AssistantCheckedRoute, val saved: AssistantSavedRoute) : AssistantAnswer
    data class RouteChecklist(
        val saved: AssistantSavedRoute, val requestedReplan: Boolean, val expired: Boolean = false,
        val askedInHebrew: Boolean = false,
    ) : AssistantAnswer
}

// New release-only public lookup never receives the rest of a saved destination.
private val publicPreviewCity = Regex("""[\p{L}][\p{L}\p{M} .’'\-]*""")
internal fun directAssistantGuideDestination(
    municipalEnabled: Boolean, publicPreviewEnabled: Boolean, demo: Boolean, destination: String,
): String? {
    if (demo) return null
    if (municipalEnabled) return destination.trim().takeIf(::canSearchOnlineTravelGuide)
    if (!publicPreviewEnabled || destination.length > 100 || destination.any(Char::isISOControl)) return null
    val city = destination.substringBefore(',').trim().replace(Regex(" +"), " ")
    return city.takeIf { it.length in 2..80 && publicPreviewCity.matches(it) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CalendarAssistantSheet(
    repository: TripRepository,
    workspace: CalendarWorkspace,
    day: LocalDate,
    nantes: NantesPreviewRuntime,
    sourceEnabled: Boolean,
    startItinerary: Boolean = false,
    onClose: () -> Unit,
    onOpenDay: (LocalDate) -> Unit,
    showing: Boolean,
    onOpenTravelEvent: (Event, Boolean, LocalDate) -> Unit,
    onApply: (List<AssistantChange>) -> Unit,
    onApplyWeek: (List<AssistantChange>) -> Unit,
    weekSaving: Boolean = false,
    publicPreviewGuideEnabled: Boolean = BuildConfig.NORMAL_PREVIEW_PUBLIC_GUIDE_ENABLED,
) {
    var input by remember(workspace.trip.id, day) { mutableStateOf("") }
    var answer by remember(workspace.trip.id, workspace.calendar.revision, day, startItinerary) {
        mutableStateOf<AssistantAnswer>(if (startItinerary) AssistantAnswer.StartItinerary else AssistantAnswer.None)
    }
    val scope = rememberCoroutineScope()
    val localAsk = rememberLocalTravelAsk()
    val legacyGroundedAsk = rememberLegacyGroundedAsk()
    val context = LocalContext.current
    val directGuideDestination = directAssistantGuideDestination(sourceEnabled, publicPreviewGuideEnabled,
        workspace.trip.demo, workspace.trip.destinations)
    val independentEnabled = !BuildConfig.LOCAL_TRAVEL_ENGINE_AVAILABLE &&
        context.packageName == "com.vuelty.travel.preview" && EngineInferenceClientBinding.enabled() &&
        EngineCompanionTrust.officialRelease() != null
    var independentChoice by remember(showing, workspace.trip.id, day) { mutableStateOf(false) }
    val legacyOnlineAvailable = BuildConfig.LOCAL_TRAVEL_ENGINE_AVAILABLE && "arm64-v8a" in android.os.Build.SUPPORTED_ABIS
    var onlineCity by remember(showing, workspace.trip.id, day) { mutableStateOf<String?>(null) }
    var onlineCityDraft by remember(showing, workspace.trip.id, day) { mutableStateOf("") }
    var onlineCityDialog by remember(showing, workspace.trip.id, day) { mutableStateOf(false) }
    var modelSettingsOpen by remember(showing, workspace.trip.id) { mutableStateOf(false) }
    var independentJob by remember { mutableStateOf<Job?>(null) }
    LaunchedEffect(showing, workspace.trip.id, day) {
        if (independentJob?.isActive == true) {
            independentJob?.cancel()
            answer = AssistantAnswer.None
        }
        independentJob = null
    }
    val openGuideSource = LocalUriHandler.current::openUri
    val keyboard = LocalSoftwareKeyboardController.current
    val breakTitle = stringResource(R.string.calendar_assistant_break)
    val paris = LocalParisGardenReviewRuntime.current
    val routes = LocalParisWalkReviewSources.current
    val parisWeek = LocalParisWeekEventFeed.current
    fun plan(date: LocalDate) {
        if (date !in workspace.trip.start..workspace.trip.end) {
            answer = AssistantAnswer.OutsideTrip
            return
        }
        answer = AssistantAnswer.Planning
        scope.launch {
            answer = try {
                withContext(Dispatchers.IO) { makeAssistantPlan(repository, workspace, date, nantes, sourceEnabled) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                AssistantAnswer.Plan(date, emptyList(), false)
            }
        }
    }
    fun week(range: AssistantHorizonRequest.Week) {
        if (!range.activities) {
            answer = AssistantAnswer.Week(assistantWeek(workspace, range.first))
            return
        }
        val nantesTrip = workspace.trip.destinations.trim().equals("Nantes, France", ignoreCase = true)
        val parisTrip = isExplicitParisFranceDestination(workspace.trip.destinations)
        answer = AssistantAnswer.Planning
        scope.launch {
            answer = try {
                // A requested date anchors the seven-day range. Past days are not scheduled.
                val first = range.first
                AssistantAnswer.WeekActivities(withContext(Dispatchers.IO) {
                    if (parisTrip) buildParisWeekActivities(repository, workspace, first, paris.now, parisWeek, sourceEnabled)
                    else buildAssistantWeekActivities(repository, workspace, first, nantes, sourceEnabled)
                })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (parisTrip && failure is IOException) AssistantAnswer.ParisWeekUnavailable(range)
                else AssistantAnswer.WeekActivities(AssistantWeekActivities(
                    assistantWeek(workspace, range.first), emptyList(), sourceEnabled && (nantesTrip || parisTrip), false, nantes.now(),
                ))
            }
        }
    }
    fun route(date: LocalDate) {
        val saved = savedAssistantRoute(workspace, date)
        if (!sourceEnabled || assistantParisPair(workspace, date) == null) {
            answer = AssistantAnswer.RouteChecklist(saved, requestedReplan = true)
            return
        }
        answer = AssistantAnswer.Planning
        scope.launch {
            answer = try {
                val checked = withContext(Dispatchers.IO) {
                    readCalendarAssistantRoute(repository, workspace, date, paris.now, routes)
                }
                if (checked == null) AssistantAnswer.RouteChecklist(saved, requestedReplan = true)
                else AssistantAnswer.Route(checked, saved)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                AssistantAnswer.RouteChecklist(saved, requestedReplan = true)
            }
        }
    }
    fun planGuideActivity(
        date: LocalDate, page: TravelGuidePage, title: String, timing: GuideActivityTiming,
        returnPlan: AssistantAnswer.Plan? = null,
    ) {
        val candidate = assistantGuideActivity(page, title, timing, workspace, date)
        val clock = returnPlan?.datedClock
        if (clock == null || candidate !is CalendarAssistantDraft.Ready) {
            answer = AssistantAnswer.GuideDraft(candidate, returnPlan)
        } else {
            answer = AssistantAnswer.Planning
            scope.launch {
                answer = try {
                    val result = withContext(Dispatchers.IO) {
                        val saved = repository.savedDayQuestionSnapshot(workspace.trip.id, date, workspace.calendar.revision)
                        val event = candidate.change.after
                        val duration = java.time.Duration.between(event.start, checkNotNull(event.end))
                        if (saved != null && saved.timeline.trip == workspace.trip &&
                            assistantSlotFitsClock(event, saved, clock, nantes.now(), duration)
                        ) candidate else CalendarAssistantDraft.Rejected.UnclearTiming
                    }
                    AssistantAnswer.GuideDraft(result, returnPlan)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    AssistantAnswer.GuideDraft(CalendarAssistantDraft.Rejected.UnclearTiming, returnPlan)
                }
            }
        }
    }
    fun planGuidePair(
        date: LocalDate, page: TravelGuidePage, first: String, second: String,
        timing: GuideActivityTiming.FreeSlot, secondMinutes: Long, travelBufferMinutes: Long, returnPlan: AssistantAnswer.Plan? = null,
    ) {
        val order = GuideDayOrder(page, date, timing.notBefore, GuideDayActivity(first, timing.minutes),
            GuideDayActivity(second, secondMinutes), travelBufferMinutes)
        answer = AssistantAnswer.Planning
        scope.launch {
            answer = try {
                withContext(Dispatchers.IO) {
                    val snapshot = repository.savedDayQuestionSnapshot(workspace.trip.id, date, workspace.calendar.revision)
                        ?: return@withContext AssistantAnswer.Draft(CalendarAssistantDraft.Rejected.UnclearTiming)
                    val instant = nantes.now()
                    val draft = fitGuideDayOrder(order, workspace, snapshot, instant,
                        snapshot.confirmedZone ?: ZoneId.systemDefault())
                    val pause = returnPlan?.requestedBreakMinutes?.let { duration ->
                        fitGuideDayBreak(draft, breakTitle, duration, workspace, snapshot, instant)
                    }
                    AssistantAnswer.GuidePair(draft, returnPlan, pause)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                AssistantAnswer.Draft(CalendarAssistantDraft.Rejected.UnclearTiming)
            }
        }
    }
    fun planGuideWeek(selection: GuideWeekSelection, days: Set<LocalDate>, floor: LocalTime? = null,
        confirmLocalDays: Boolean = false,
    ) {
        answer = AssistantAnswer.Planning
        scope.launch {
            answer = try {
                withContext(Dispatchers.IO) {
                    fun snapshot(date: LocalDate) =
                        repository.savedDayQuestionSnapshot(workspace.trip.id, date, workspace.calendar.revision)
                    if (!confirmLocalDays) {
                        AssistantAnswer.GuideWeek(assistantGuideWeek(selection, days, workspace, day,
                            nantes.now(), ZoneId.systemDefault(), floor, ::snapshot))
                    } else {
                        val snapshots = (selection.visits.map { it.date } + day).distinct().associateWith(::snapshot)
                        val missing = selection.visits.firstOrNull { snapshots[it.date]?.confirmedZone == null }
                        if (missing != null) AssistantAnswer.ItineraryNeedsDayZone(missing.date)
                        else AssistantAnswer.GuideWeek(assistantGuideWeek(selection, days, workspace, day,
                            nantes.now(), null, floor) { snapshots[it] })
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                AssistantAnswer.Draft(CalendarAssistantDraft.Rejected.UnclearTiming)
            }
        }
    }
    fun planGuideMultiDay(selection: GuideWeekSelection, days: List<LocalDate>) {
        answer = AssistantAnswer.Planning
        scope.launch {
            answer = try {
                AssistantAnswer.GuideWeek(withContext(Dispatchers.IO) {
                    assistantGuideMultiDay(selection, days, workspace, nantes.now()) {
                        repository.savedDayQuestionSnapshot(workspace.trip.id, it, workspace.calendar.revision)
                    }
                })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                AssistantAnswer.Draft(CalendarAssistantDraft.Rejected.UnclearTiming)
            }
        }
    }
    fun submit(raw: String) {
        if (raw.isBlank() || answer == AssistantAnswer.Planning) return
        keyboard?.hide()
        guideWeekWindowRequest(raw)?.let { request ->
            if (request !is GuideDayWindowRequest.Window) {
                answer = AssistantAnswer.InvalidWeekWindow
            } else {
                answer = AssistantAnswer.Planning
                scope.launch {
                    answer = try {
                        withContext(Dispatchers.IO) {
                            val snapshot = repository.savedDayQuestionSnapshot(workspace.trip.id, day, workspace.calendar.revision)
                                ?.takeIf { it.timeline.trip == workspace.trip }
                                ?: return@withContext AssistantAnswer.Draft(CalendarAssistantDraft.Rejected.UnclearTiming)
                            val now = nantes.now().atZone(snapshot.confirmedZone ?: ZoneId.systemDefault())
                            val first = maxOf(day, now.toLocalDate())
                            val days = assistantWeek(workspace, first).map { it.day }
                            if (days.isEmpty()) AssistantAnswer.OutsideTrip else AssistantAnswer.TimedGuideWeek(days, request)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        AssistantAnswer.Draft(CalendarAssistantDraft.Rejected.UnclearTiming)
                    }
                }
            }
            return
        }
        guideDayBreakRequest(raw)?.let { request ->
            answer = when {
                request !is GuideDayBreakRequest.Plan -> AssistantAnswer.ClarifyDayBreak
                day !in workspace.trip.start..workspace.trip.end -> AssistantAnswer.OutsideTrip
                else -> AssistantAnswer.Plan(day, emptyList(), false, request.window, requestedBreakMinutes = request.minutes)
            }
            return
        }
        datedGuideDayRequest(raw)?.let { request ->
            val window = request.time?.let { guideDayWindowRequest("Plan my day after $it") }
            if (request.time != null && window !is GuideDayWindowRequest.Window) {
                answer = AssistantAnswer.InvalidDayWindow
            } else {
                answer = AssistantAnswer.Planning
                scope.launch {
                    answer = try {
                        withContext(Dispatchers.IO) {
                            makeDatedGuideDayPlan(repository, workspace, day, request,
                                window as? GuideDayWindowRequest.Window, nantes.now(), ZoneId.systemDefault())
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        AssistantAnswer.Draft(CalendarAssistantDraft.Rejected.UnclearTiming)
                    }
                }
            }
            return
        }
        guideDayWindowRequest(raw)?.let { window ->
            answer = when {
                window !is GuideDayWindowRequest.Window -> AssistantAnswer.InvalidDayWindow
                day !in workspace.trip.start..workspace.trip.end -> AssistantAnswer.OutsideTrip
                else -> AssistantAnswer.Plan(day, emptyList(), false, window)
            }
            return
        }
        val explicitRouteDay = explicitSavedRouteDate(raw)
        if (explicitRouteDay == null && hasInvalidSavedRouteDate(raw)) {
            answer = AssistantAnswer.InvalidRouteDate(
                raw.any { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HEBREW },
            )
            return
        }
        if (explicitRouteDay != null || isSavedRouteQuestion(raw)) {
            val reviewDay = explicitRouteDay ?: day
            answer = if (reviewDay !in workspace.trip.start..workspace.trip.end) AssistantAnswer.OutsideTrip
                else AssistantAnswer.RouteChecklist(savedAssistantRoute(workspace, reviewDay), requestedReplan = false,
                    askedInHebrew = raw.any { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HEBREW })
            return
        }
        calendarAssistantGuideIntent(raw)?.let { kind ->
            answer = AssistantAnswer.Guide(kind)
            return
        }
        parseAssistantWeekFree(raw)?.let { request ->
            answer = AssistantAnswer.Planning
            scope.launch {
                answer = try {
                    val days = withContext(Dispatchers.IO) {
                        makeAssistantWeekFree(request, workspace, day, nantes.now(), ZoneId.systemDefault()) {
                            repository.savedDayQuestionSnapshot(workspace.trip.id, it, workspace.calendar.revision)
                        }
                    }
                    if (days == null) AssistantAnswer.Draft(CalendarAssistantDraft.Rejected.UnclearTiming)
                    else AssistantAnswer.WeekFree(request.minutes, days)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    AssistantAnswer.Draft(CalendarAssistantDraft.Rejected.UnclearTiming)
                }
            }
            return
        }
        val direct = calendarAssistantIntent(raw)
        // A break uses the trip calendar’s confirmed clock, if one is available for the selected day.
        // Never infer a trip time zone from a destination name or contact an online source.
        if (direct !is CalendarAssistantIntent.Move &&
            assistantHorizonRequest(raw, day, day) is AssistantHorizonRequest.Break
        ) {
            answer = AssistantAnswer.Planning
            scope.launch {
                answer = try {
                    withContext(Dispatchers.IO) {
                        makeAssistantBreak(repository, workspace, day, raw, breakTitle, nantes.now(), ZoneId.systemDefault())
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    AssistantAnswer.Draft(CalendarAssistantDraft.Rejected.UnclearTiming)
                }
            }
            return
        }
        if (direct is CalendarAssistantIntent.Move && direct.destination != MoveDestination.Selected) {
            answer = AssistantAnswer.Planning
            scope.launch {
                answer = try {
                    withContext(Dispatchers.IO) {
                        makeAssistantDatedMove(repository, workspace, day, direct, nantes.now(), ZoneId.systemDefault())
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    AssistantAnswer.Draft(CalendarAssistantDraft.Rejected.UnclearTiming)
                }
            }
            return
        }
        if (direct is CalendarAssistantIntent.Move || direct is CalendarAssistantIntent.Add) {
            answer = AssistantAnswer.Draft(assistantChange(direct, workspace, day))
            return
        }
        // The device date interprets “today”; it never sets the time zone of a trip or a booking.
        val now = nantes.now().atZone(ZoneId.systemDefault())
        val today = now.toLocalDate()
        fun earliest(date: LocalDate) = if (date == today) now.toLocalTime().plusMinutes(1)
            .withSecond(0).withNano(0).let { if (it < now.toLocalTime()) LocalTime.MAX else it }
            else LocalTime.MIDNIGHT
        val stayToday = now.withZoneSameInstant(nantesGardenZone).toLocalDate()
        when (val range = assistantHorizonRequest(raw, day, today, stayToday)) {
            AssistantHorizonRequest.ClarifyDate -> answer = AssistantAnswer.ClarifyDate
            is AssistantHorizonRequest.Day -> plan(range.date)
            is AssistantHorizonRequest.Stay -> answer = AssistantAnswer.Stay(range.night)
            is AssistantHorizonRequest.Week -> week(range)
            is AssistantHorizonRequest.Break -> answer = AssistantAnswer.ClarifyDate
            is AssistantHorizonRequest.Replan -> when {
                range.date < today || range.date !in workspace.trip.start..workspace.trip.end ->
                    answer = AssistantAnswer.OutsideTrip
                range.route -> route(range.date)
                else -> answer = AssistantAnswer.Replan(range.date,
                    assistantReplan(workspace, range.date, earliest(range.date)))
            }
            null -> when (val intent = calendarAssistantIntent(raw)) {
                CalendarAssistantIntent.Plan -> plan(day)
                null -> {
                    answer = AssistantAnswer.Planning
                    val choice = independentChoice
                    val selectedCity = onlineCity?.takeIf { legacyOnlineAvailable }
                    val request = scope.launch {
                        answer = AssistantAnswer.Local(try {
                            if (choice) chosenIndependentAsk(independentEnabled, choice, raw) {
                                askInstalledQwen(context.applicationContext, it)
                            } else if (selectedCity != null) legacyGroundedAsk(raw.trim(), selectedCity)
                            else localAsk(raw.trim())
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            LocalAskResult.Unavailable(R.string.local_model_error)
                        } catch (_: LinkageError) {
                            LocalAskResult.Unavailable(R.string.local_model_error)
                        })
                    }
                    independentJob = request
                }
                else -> answer = AssistantAnswer.Draft(assistantChange(intent, workspace, day))
            }
        }
    }
    val reviewScroll = rememberScrollState()
    if (!showing) return
    if (modelSettingsOpen) AiOfflineSettingsDialog { modelSettingsOpen = false }
    if (onlineCityDialog && legacyOnlineAvailable) {
        val validCity = legacyPublicDestination(onlineCityDraft)
        AlertDialog(onDismissRequest = { onlineCityDialog = false },
            title = { Text(stringResource(R.string.assistant_online_city_prompt)) },
            text = { OutlinedTextField(onlineCityDraft, { if (it.length <= 80) onlineCityDraft = it },
                label = { Text(stringResource(R.string.local_model_destination)) }, singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("local-travel-model-public-destination")) },
            confirmButton = { TextButton(enabled = validCity != null, onClick = {
                onlineCity = validCity; onlineCityDialog = false
            }) { Text(stringResource(android.R.string.ok)) } },
            dismissButton = { TextButton(onClick = { onlineCityDialog = false }) {
                Text(stringResource(android.R.string.cancel))
            } })
    }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onClose, sheetState = sheetState) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(reviewScroll).padding(horizontal = 20.dp)
                .padding(bottom = 24.dp).testTag("calendar-assistant-sheet"),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.calendar_assistant_open), style = MaterialTheme.typography.titleLarge)
                    Text(day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL)),
                        style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = onClose) { Text(stringResource(R.string.calendar_assistant_close)) }
            }
            val asking = answer == AssistantAnswer.Planning
            OutlinedTextField(
                input, { if (it.length <= (if (BuildConfig.LOCAL_TRAVEL_ENGINE_AVAILABLE) 600 else 180) && !asking) { input = it; answer = AssistantAnswer.None } },
                enabled = !asking, singleLine = true,
                label = { Text(stringResource(R.string.calendar_assistant_input)) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { submit(input) }),
                modifier = Modifier.fillMaxWidth().testTag("calendar-assistant-input"),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = input.isNotBlank() && !asking, onClick = { submit(input) },
                    modifier = Modifier.testTag("calendar-assistant-send")) {
                    Text(stringResource(R.string.calendar_assistant_send))
                }
            }
            if (independentEnabled) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = independentChoice, enabled = !asking,
                        onCheckedChange = { independentChoice = it },
                        modifier = Modifier.testTag("assistant-independent-qwen-choice"))
                    Text(stringResource(R.string.assistant_ai_local_short))
                }
            }
            if (legacyOnlineAvailable) {
                TextButton(enabled = !asking, onClick = {
                    if (onlineCity != null) onlineCity = null else { onlineCityDraft = ""; onlineCityDialog = true }
                }, modifier = Modifier.testTag("local-travel-model-online")) {
                    Text(if (onlineCity == null) stringResource(R.string.assistant_online_sources)
                        else stringResource(R.string.assistant_online_city_selected, onlineCity.orEmpty()) + " · " +
                            stringResource(R.string.assistant_online_stop))
                }
            }
            if ((context.packageName == "com.vuelty.travel.preview" || BuildConfig.LOCAL_TRAVEL_ENGINE_AVAILABLE) &&
                (answer == AssistantAnswer.None || answer is AssistantAnswer.Local)) {
                TextButton(enabled = !asking, onClick = { modelSettingsOpen = true },
                    modifier = Modifier.testTag("assistant-ai-settings")) {
                    Text(stringResource(R.string.assistant_ai_settings))
                }
            }
            when (val result = answer) {
                is AssistantAnswer.Local -> when (val local = result.result) {
                    is LocalAskResult.Answer -> {
                        if (local.searchUnavailable) Text(stringResource(R.string.local_model_search_error))
                        Text(local.text, modifier = Modifier.testTag("calendar-assistant-local-answer"))
                    }
                    is LocalAskResult.Grounded -> {
                        local.note?.let { Text(it) }
                        Text(stringResource(R.string.local_model_sources), style = MaterialTheme.typography.labelLarge)
                        local.sources.forEach { source ->
                            TextButton(onClick = { runCatching { openGuideSource(source.url) } }) { Text(source.title) }
                            Text(source.excerpt, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    is LocalAskResult.Unavailable -> {
                        Text(stringResource(local.message), modifier = Modifier.testTag("calendar-assistant-unavailable"))
                        Text(stringResource(R.string.calendar_assistant_examples))
                    }
                }
                AssistantAnswer.None -> {
                    if (input.isBlank()) {
                        TextButton(onClick = { submit("plan my day") },
                            modifier = Modifier.testTag("assistant-plan-suggestion")) {
                            Text(stringResource(R.string.calendar_assistant_plan))
                        }
                    }
                    if (input.isBlank()) Text(stringResource(R.string.calendar_assistant_examples))
                    if (input.isBlank() && directGuideDestination != null) {
                        TextButton(onClick = { submit("Find things to do") }) {
                            Text(stringResource(R.string.calendar_assistant_discover_activities))
                        }
                        TextButton(onClick = { submit("Find places to stay") }) {
                            Text(stringResource(R.string.calendar_assistant_discover_lodging))
                        }
                    }
                }
                AssistantAnswer.StartItinerary -> {
                    val trip = workspace.trip
                    val selected = day.coerceIn(trip.start, trip.end)
                    val initialOffset = java.time.temporal.ChronoUnit.DAYS.between(trip.start, selected) / 7 * 7
                    var windowStart by remember(trip.id, trip.start, trip.end, day) {
                        mutableStateOf(trip.start.plusDays(initialOffset))
                    }
                    val windowEnd = windowStart.plusDays(6).coerceAtMost(trip.end)
                    val planningDays = generateSequence(windowStart) {
                        if (it < windowEnd) it.plusDays(1) else null
                    }.toList()
                    val planDay = selected.coerceIn(windowStart, windowEnd)
                    val planningLabels = rememberCalendarDisplayDates()
                    Text("Start an itinerary for ${trip.destinations}", style = MaterialTheme.typography.titleMedium)
                    Text("Choose activities and dates, then review the proposed times before saving. The guide is not searched until you tap Find activities.")
                    if (!sourceEnabled || !canSearchOnlineTravelGuide(trip.destinations)) {
                        Text("The guide is unavailable for this destination. You can add times you already know in the calendar.")
                    } else {
                        Text("Offline? Open a saved guide if available, or add plans manually. Guide listings do not confirm opening hours, admission or travel time.")
                        if (trip.start.plusDays(6) < trip.end) {
                            Text(planningLabels.range(windowStart, windowEnd, showYear = true),
                                modifier = Modifier.testTag("itinerary-date-window"))
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                TextButton(enabled = windowStart > trip.start,
                                    onClick = { windowStart = windowStart.minusDays(7) },
                                    modifier = Modifier.testTag("itinerary-window-previous")) {
                                    Text(stringResource(R.string.itinerary_window_previous))
                                }
                                TextButton(enabled = windowEnd < trip.end,
                                    onClick = { windowStart = windowEnd.plusDays(1) },
                                    modifier = Modifier.testTag("itinerary-window-next")) {
                                    Text(stringResource(R.string.itinerary_window_next))
                                }
                            }
                        }
                        OnlineTravelGuideCard(trip.destinations, TravelGuideKind.Activities, planDay,
                            weekDays = planningDays,
                            onPlanWeek = { selection -> planGuideWeek(selection, planningDays.toSet(), confirmLocalDays = true) },
                            onPlanMultiDay = { selection -> planGuideMultiDay(selection, planningDays) },
                        ) { page, title, timing ->
                            run {
                                answer = AssistantAnswer.Planning
                                scope.launch {
                                    try {
                                        val saved = withContext(Dispatchers.IO) {
                                            repository.savedDayQuestionSnapshot(trip.id, planDay, workspace.calendar.revision)
                                        }
                                        val zone = saved?.confirmedZone
                                        if (zone == null) answer = AssistantAnswer.ItineraryNeedsDayZone(planDay)
                                        else planGuideActivity(planDay, page, title, timing, AssistantAnswer.Plan(
                                            planDay, emptyList(), false, datedClock = zone, confirmedDatedClock = true,
                                        ))
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (_: Exception) {
                                        answer = AssistantAnswer.Draft(CalendarAssistantDraft.Rejected.UnclearTiming)
                                    }
                                }
                            }
                        }
                    }
                }
                is AssistantAnswer.ItineraryNeedsDayZone -> {
                    Text("Confirm the destination time zone for ${result.date} before fitting activities.")
                    TextButton(onClick = { onOpenDay(result.date) }) { Text("Open this day") }
                    TextButton(onClick = { answer = AssistantAnswer.StartItinerary }) { Text("Back to itinerary setup") }
                }
                AssistantAnswer.Planning -> Text(stringResource(R.string.itinerary_preview_loading))
                AssistantAnswer.ClarifyDate -> Text(stringResource(R.string.calendar_assistant_one_date))
                AssistantAnswer.ClarifyDayBreak -> Text(stringResource(R.string.travel_guide_day_break_ask_clarify))
                AssistantAnswer.OutsideTrip -> Text(stringResource(R.string.calendar_assistant_outside_trip))
                is AssistantAnswer.InvalidRouteDate -> Text(stringResource(
                    if (result.askedInHebrew) R.string.calendar_assistant_route_invalid_date_he
                    else R.string.calendar_assistant_route_invalid_date,
                ))
                AssistantAnswer.InvalidDayWindow ->
                    Text(stringResource(R.string.travel_guide_day_window_invalid))
                is AssistantAnswer.Plan -> {
                    val guideAvailable = sourceEnabled && !workspace.trip.demo &&
                        canSearchOnlineTravelGuide(workspace.trip.destinations)
                    AssistantPlanSummary(workspace, result.day, result, guideAvailable)
                    if (guideAvailable) {
                        OnlineTravelGuideCard(workspace.trip.destinations, TravelGuideKind.Activities, result.day,
                            requestedWindow = result.requestedWindow,
                            onPlanPair = { page, first, second, timing, minutes, buffer ->
                                planGuidePair(result.day, page, first, second, timing, minutes, buffer,
                                    result.takeIf { it.requestedWindow != null || it.datedClock != null || it.requestedBreakMinutes != null })
                            }) {
                                page, title, timing -> planGuideActivity(result.day, page, title, timing,
                                    result.takeIf { it.requestedWindow != null || it.datedClock != null || it.requestedBreakMinutes != null })
                        }
                    } else if (result.requestedWindow != null) {
                        Text(stringResource(R.string.calendar_assistant_guide_unavailable))
                    }
                    if (result.requestedWindow == null && result.requestedBreakMinutes == null &&
                        result.datedClock == null && result.options.isEmpty()) {
                        TextButton(onClick = { onOpenDay(result.day) },
                            modifier = Modifier.testTag("assistant-plan-open-day")) {
                            Text(stringResource(R.string.calendar_assistant_week_free_open,
                                result.day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))))
                        }
                    }
                }
                is AssistantAnswer.Guide -> {
                    val destination = directGuideDestination
                    when {
                        (!sourceEnabled && !publicPreviewGuideEnabled) || workspace.trip.demo ->
                            Text(stringResource(R.string.calendar_assistant_guide_unavailable))
                        destination == null ->
                            Text(stringResource(R.string.calendar_assistant_week_no_destination))
                        else -> {
                            Text(stringResource(R.string.calendar_assistant_guide_for, destination))
                            OnlineTravelGuideCard(destination, result.kind, day,
                                onPlanPair = { page, first, second, timing, minutes, buffer ->
                                    planGuidePair(day, page, first, second, timing, minutes, buffer)
                                }) { page, title, timing ->
                                planGuideActivity(day, page, title, timing)
                            }
                        }
                    }
                }
                is AssistantAnswer.Stay -> {
                    val todayInNantes = nantes.now().atZone(nantesGardenZone).toLocalDate()
                    when {
                        !sourceEnabled || workspace.trip.demo ||
                            !workspace.trip.destinations.trim().equals("Nantes, France", ignoreCase = true) ->
                            Text(stringResource(R.string.calendar_assistant_stay_unsupported))
                        result.night < todayInNantes ||
                            result.night < workspace.trip.start || result.night >= workspace.trip.end ->
                            Text(stringResource(R.string.calendar_assistant_stay_outside))
                        workspace.stays.any { it.checkIn <= result.night && result.night < it.checkOut } ->
                            Text(stringResource(R.string.calendar_assistant_stay_covered))
                        else -> NantesNightSuggestionsCard(repository, workspace, result.night, nantes)
                    }
                    if (sourceEnabled && !workspace.trip.demo && result.night >= todayInNantes &&
                        result.night in workspace.trip.start..<workspace.trip.end &&
                        workspace.stays.none { it.checkIn <= result.night && result.night < it.checkOut }
                    ) OnlineTravelGuideCard(workspace.trip.destinations, TravelGuideKind.Lodging)
                }
                AssistantAnswer.InvalidWeekWindow ->
                    Text(stringResource(R.string.travel_guide_week_window_invalid))
                is AssistantAnswer.TimedGuideWeek -> {
                    val format = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
                    Text(stringResource(R.string.calendar_assistant_week_span,
                        result.days.first().format(format), result.days.last().format(format)),
                        style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.travel_guide_week_window_floor, result.window.notBefore.toString()))
                    result.window.minutesPerActivity?.let {
                        Text(stringResource(R.string.travel_guide_day_window_duration, it))
                    }
                    when {
                        result.days.size < 2 -> Text(stringResource(R.string.travel_guide_week_window_need_days))
                        !sourceEnabled || workspace.trip.demo ->
                            Text(stringResource(R.string.calendar_assistant_guide_unavailable))
                        !canSearchOnlineTravelGuide(workspace.trip.destinations) ->
                            Text(stringResource(R.string.calendar_assistant_week_no_destination))
                        else -> {
                            Text(stringResource(R.string.travel_guide_week_intro))
                            OnlineTravelGuideCard(workspace.trip.destinations, TravelGuideKind.Activities, result.days.first(),
                                weekDays = result.days, weekWindow = result.window,
                                onPlanWeek = { planGuideWeek(it, result.days.toSet(), result.window.notBefore) })
                        }
                    }
                }
                is AssistantAnswer.WeekActivities -> {
                    AssistantWeekActivitiesReview(result.draft, workspace.trip.destinations,
                        if (isExplicitParisFranceDestination(workspace.trip.destinations)) paris.now else nantes.now,
                        onApplyWeek, onDiscard = { answer = AssistantAnswer.None })
                    if (sourceEnabled && !workspace.trip.demo) {
                        val guideDates = result.draft.days.map { it.day }
                        if (guideDates.size >= 2) Text(stringResource(R.string.travel_guide_week_intro))
                        OnlineTravelGuideCard(workspace.trip.destinations, TravelGuideKind.Activities, day,
                            weekDays = guideDates,
                            onPlanWeek = { planGuideWeek(it, guideDates.toSet()) },
                            onPlanMultiDay = { planGuideMultiDay(it, guideDates) },
                            onPlanPair = { page, first, second, timing, minutes, buffer ->
                                planGuidePair(day, page, first, second, timing, minutes, buffer)
                            }) { page, title, timing ->
                            planGuideActivity(day, page, title, timing)
                        }
                    }
                }
                is AssistantAnswer.ParisWeekUnavailable -> {
                    Text(stringResource(R.string.calendar_assistant_paris_unavailable))
                    TextButton(onClick = { week(result.range) }) {
                        Text(stringResource(R.string.calendar_assistant_paris_retry))
                    }
                }
                is AssistantAnswer.Week -> AssistantWeekSummary(result.days)
                is AssistantAnswer.WeekFree -> AssistantWeekFreeSummary(result.minutes, result.days, onOpenDay)
                is AssistantAnswer.GuideDraft -> {
                    Text(stringResource(R.string.travel_guide_plan_unverified))
                    if (result.returnPlan?.requestedBreakMinutes != null) {
                        Text(stringResource(R.string.travel_guide_day_break_ask_single))
                    }
                    AssistantDraftReview(result.value, { change ->
                        val clock = result.returnPlan?.datedClock
                        if (clock != null && change.after.date.atTime(change.after.start).atZone(clock).toInstant() <= nantes.now()) {
                            answer = AssistantAnswer.GuideDraft(CalendarAssistantDraft.Rejected.UnclearTiming, result.returnPlan)
                        } else onApply(listOf(change))
                    }) {
                        answer = result.returnPlan ?: AssistantAnswer.Guide(TravelGuideKind.Activities)
                    }
                    if (result.value is CalendarAssistantDraft.Rejected) {
                        TextButton(onClick = { answer = result.returnPlan ?: AssistantAnswer.Guide(TravelGuideKind.Activities) }) {
                            Text(stringResource(R.string.travel_guide_choose_another))
                        }
                    }
                }
                is AssistantAnswer.GuidePair ->
                    AssistantGuideDayOrderReview(result.draft, repository, workspace, nantes.now, onApply,
                        result.returnPlan?.requestedBreakMinutes, result.suggestedBreak, openGuideSource) {
                        answer = result.returnPlan ?: AssistantAnswer.Guide(TravelGuideKind.Activities)
                    }
                is AssistantAnswer.BreakDraft -> {
                    if (result.value is CalendarAssistantDraft.Ready) {
                        Text(stringResource(if (result.confirmedZone) R.string.calendar_assistant_break_trip_clock
                            else R.string.calendar_assistant_break_device_clock, result.displayedZone.id))
                    }
                    AssistantDraftReview(result.value, { onApply(listOf(it)) }) { answer = AssistantAnswer.None }
                }
                is AssistantAnswer.MoveDraft -> {
                    if (result.value is CalendarAssistantDraft.Ready) {
                        Text(stringResource(if (result.confirmed) R.string.calendar_assistant_break_trip_clock
                            else R.string.calendar_assistant_break_device_clock, result.zone.id))
                        Text(stringResource(R.string.calendar_assistant_move_local_only))
                    }
                    AssistantDraftReview(result.value, { onApply(listOf(it)) }) { answer = AssistantAnswer.None }
                }
                is AssistantAnswer.GuideWeek -> AssistantGuideWeekReview(result.draft, repository, workspace, nantes.now, onApplyWeek, weekSaving, onOpenDay, openGuideSource) {
                    answer = AssistantAnswer.None
                }
                is AssistantAnswer.Draft -> AssistantDraftReview(result.value, { onApply(listOf(it)) }) {
                    answer = AssistantAnswer.None
                }
                is AssistantAnswer.Replan -> AssistantReplanReview(result, onApply) { answer = AssistantAnswer.None }
                is AssistantAnswer.Route -> AssistantRouteReview(result.checked, workspace, paris.now, onApply,
                    onDiscard = { answer = AssistantAnswer.None },
                    onExpired = { answer = AssistantAnswer.RouteChecklist(result.saved, requestedReplan = true, expired = true) })
                is AssistantAnswer.RouteChecklist -> {
                    if (result.requestedReplan) Text(stringResource(if (result.expired)
                        R.string.calendar_assistant_route_expired else R.string.calendar_assistant_route_not_verified))
                    AssistantRouteChecklist(result.saved, result.askedInHebrew, repository, workspace, onOpenTravelEvent)
                }
            }
        }
    }
}

private fun makeAssistantDatedMove(
    repository: TripRepository,
    workspace: CalendarWorkspace,
    selected: LocalDate,
    intent: CalendarAssistantIntent.Move,
    now: java.time.Instant,
    deviceZone: ZoneId,
): AssistantAnswer {
    val trip = workspace.trip
    val revision = workspace.calendar.revision
    val invalid = AssistantAnswer.Draft(CalendarAssistantDraft.Rejected.UnclearTiming)
    fun read(day: LocalDate) = repository.savedDayQuestionSnapshot(trip.id, day, revision)
        ?.takeIf { it.timeline.trip == trip }
    val source = read(selected) ?: return invalid
    val target = when (val destination = intent.destination) {
        MoveDestination.Selected -> selected
        MoveDestination.Today -> now.atZone(source.confirmedZone ?: deviceZone).toLocalDate()
        is MoveDestination.Date -> destination.value
    }
    if (target !in trip.start..trip.end) return AssistantAnswer.OutsideTrip
    val saved = if (target == selected) source else read(target) ?: return invalid
    val confirmed = saved.confirmedZone ?: source.confirmedZone
    val zone = confirmed ?: deviceZone
    if (target < now.atZone(zone).toLocalDate()) return AssistantAnswer.OutsideTrip
    val draft = assistantChange(intent, workspace, selected, moveTo = target)
    val value = if (draft is CalendarAssistantDraft.Ready) {
        val before = checkNotNull(draft.change.before)
        val duration = java.time.Duration.between(before.start, checkNotNull(before.end))
        if (assistantSlotFitsClock(draft.change.after, saved, zone, now, duration)) draft
        else CalendarAssistantDraft.Rejected.UnclearTiming
    } else draft
    return AssistantAnswer.MoveDraft(value, zone, confirmed != null)
}

private fun makeAssistantBreak(
    repository: TripRepository,
    workspace: CalendarWorkspace,
    selected: LocalDate,
    raw: String,
    title: String,
    now: java.time.Instant,
    deviceZone: ZoneId,
): AssistantAnswer {
    val trip = workspace.trip
    val revision = workspace.calendar.revision
    val invalid = AssistantAnswer.Draft(CalendarAssistantDraft.Rejected.UnclearTiming)
    val selectedDay = repository.savedDayQuestionSnapshot(trip.id, selected, revision)
        ?.takeIf { it.timeline.trip == trip } ?: return invalid
    val referenceZone = selectedDay.confirmedZone ?: deviceZone
    val today = now.atZone(referenceZone).toLocalDate()
    val request = assistantHorizonRequest(raw, selected, today) as? AssistantHorizonRequest.Break
        ?: return AssistantAnswer.ClarifyDate
    if (request.date !in trip.start..trip.end) return AssistantAnswer.OutsideTrip
    val target = if (request.date == selected) selectedDay else
        repository.savedDayQuestionSnapshot(trip.id, request.date, revision)
            ?.takeIf { it.timeline.trip == trip } ?: return invalid
    val confirmedZone = target.confirmedZone ?: selectedDay.confirmedZone
    val displayedZone = confirmedZone ?: deviceZone
    val targetNow = now.atZone(displayedZone)
    if (request.date < targetNow.toLocalDate()) return AssistantAnswer.OutsideTrip
    val earliest = if (request.date == targetNow.toLocalDate())
        targetNow.toLocalTime().plusMinutes(1).withSecond(0).withNano(0)
            .let { if (it < targetNow.toLocalTime()) LocalTime.MAX else it }
        else LocalTime.MIDNIGHT
    val draft = assistantBreak(request, workspace, title, earliest)
    val value = if (draft is CalendarAssistantDraft.Ready &&
        !assistantBreakFitsClock(draft.change.after, target, displayedZone, now, request.minutes)) {
        CalendarAssistantDraft.Rejected.UnclearTiming
    } else draft
    return AssistantAnswer.BreakDraft(value, displayedZone, confirmedZone != null)
}

private fun makeDatedGuideDayPlan(
    repository: TripRepository,
    workspace: CalendarWorkspace,
    selected: LocalDate,
    request: DatedGuideDayRequest,
    window: GuideDayWindowRequest.Window?,
    now: java.time.Instant,
    deviceClock: ZoneId,
): AssistantAnswer {
    val trip = workspace.trip
    val revision = workspace.calendar.revision
    val invalid = AssistantAnswer.Draft(CalendarAssistantDraft.Rejected.UnclearTiming)
    fun read(date: LocalDate) = repository.savedDayQuestionSnapshot(trip.id, date, revision)
        ?.takeIf { it.timeline.trip == trip }
    val selectedSnapshot = read(selected) ?: return invalid
    val referenceClock = selectedSnapshot.confirmedZone ?: deviceClock
    val relative = request.target.equals("tomorrow", ignoreCase = true) || request.target == "מחר"
    val date = if (relative) now.atZone(referenceClock).toLocalDate().plusDays(1) else
        runCatching { LocalDate.parse(request.target) }.getOrNull() ?: return AssistantAnswer.ClarifyDate
    if (date !in trip.start..trip.end) return AssistantAnswer.OutsideTrip
    val target = if (date == selected) selectedSnapshot else read(date) ?: return invalid
    val confirmed = target.confirmedZone
    val zone = confirmed ?: deviceClock
    if (date < now.atZone(zone).toLocalDate()) return AssistantAnswer.OutsideTrip
    return AssistantAnswer.Plan(date, emptyList(), false, window, datedClock = zone, confirmedDatedClock = confirmed != null)
}

private fun makeAssistantPlan(
    repository: TripRepository,
    workspace: CalendarWorkspace,
    day: LocalDate,
    nantes: NantesPreviewRuntime,
    sourceEnabled: Boolean,
): AssistantAnswer.Plan {
    if (!sourceEnabled || !workspace.trip.destinations.trim().equals("Nantes, France", ignoreCase = true) ||
        !canPlanNantesActivity(day, nantes.now())
    ) return AssistantAnswer.Plan(day, emptyList(), false)
    val snapshot = repository.savedDayQuestionSnapshot(workspace.trip.id, day, workspace.calendar.revision)
        ?: return AssistantAnswer.Plan(day, emptyList(), false)
    if (snapshot.confirmedZone == null) return AssistantAnswer.Plan(day, emptyList(), true)
    if (snapshot.confirmedZone != nantesGardenZone) return AssistantAnswer.Plan(day, emptyList(), false)
    val context = DayPreviewContext(workspace.trip.id, workspace.calendar.revision, day, nantesGardenZone)
    val options = loadNantesDayOptions(repository, context, workspace.trip, nantes) as? NantesAutoState.Options
    return AssistantAnswer.Plan(day, options?.options.orEmpty(), false)
}

@Composable
private fun AssistantPlanSummary(workspace: CalendarWorkspace, day: LocalDate, plan: AssistantAnswer.Plan, guideAvailable: Boolean) {
    if (plan.datedClock != null || plan.requestedBreakMinutes != null) {
        Text(stringResource(R.string.travel_guide_day_target, day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL))),
            style = MaterialTheme.typography.titleMedium)
    }
    plan.datedClock?.let { zone ->
        Text(stringResource(if (plan.confirmedDatedClock) R.string.travel_guide_day_trip_clock
            else R.string.travel_guide_day_device_clock, zone.id))
    }
    val events = workspace.calendar.events.filter { it.date == day }
    if (events.isEmpty()) Text(stringResource(R.string.calendar_assistant_empty))
    else Text(stringResource(R.string.calendar_assistant_events, events.size, events.count(Event::locked)))
    val window = plan.requestedWindow
    // A plain empty-day response should offer the next action, not an entire midnight-to-midnight gap.
    if (events.isEmpty() && window == null && plan.requestedBreakMinutes == null && plan.datedClock == null &&
        plan.options.isEmpty()) {
        when {
            workspace.trip.destinations.isBlank() -> Text(stringResource(R.string.calendar_assistant_week_no_destination))
            plan.needsZone -> Text(stringResource(R.string.calendar_assistant_needs_time))
            !guideAvailable -> Text(stringResource(R.string.calendar_assistant_no_activity))
            else -> Text(stringResource(R.string.calendar_assistant_guide_for, workspace.trip.destinations))
        }
        return
    }
    if (plan.requestedBreakMinutes != null) {
        Text(stringResource(R.string.travel_guide_day_break_ask_intent, plan.requestedBreakMinutes))
    }
    when {
        window != null -> {
            Text(stringResource(R.string.travel_guide_day_window_floor, window.notBefore.toString()))
            window.minutesPerActivity?.let {
                Text(stringResource(R.string.travel_guide_day_window_duration, it))
            }
        }
        plan.options.isNotEmpty() -> {
            Text(stringResource(R.string.calendar_assistant_found))
            plan.options.forEach {
                Text(stringResource(R.string.nantes_auto_day_option, it.candidate.label,
                    it.slot.start.toLocalTime().toString(), it.slot.end.toLocalTime().toString()))
            }
            Text(stringResource(R.string.nantes_auto_day_note))
        }
        plan.needsZone -> Text(stringResource(R.string.calendar_assistant_needs_time))
        else -> Text(stringResource(R.string.calendar_assistant_no_activity))
    }
    if (workspace.eventsWithTimingRecord.isEmpty()) {
        val windows = assistantWindows(day, events).mapNotNull { gap ->
            val start = if (window == null) gap.from else maxOf(gap.from, window.notBefore)
            if (gap.until != null && gap.until <= start) null else gap.copy(from = start)
        }
        if (windows.isNotEmpty()) Text(stringResource(R.string.calendar_assistant_windows))
        windows.forEach {
            Text(stringResource(R.string.calendar_assistant_window, it.from.toString(),
                it.until?.toString() ?: "24:00"))
        }
    }
    Text(stringResource(R.string.calendar_assistant_no_changes))
}

@Composable
private fun AssistantDraftReview(
    draft: CalendarAssistantDraft,
    onApply: (AssistantChange) -> Unit,
    onDiscard: () -> Unit,
) {
    when (draft) {
        is CalendarAssistantDraft.Rejected -> Text(stringResource(when (draft) {
            CalendarAssistantDraft.Rejected.NotFound -> R.string.calendar_assistant_not_found
            CalendarAssistantDraft.Rejected.Ambiguous -> R.string.calendar_assistant_ambiguous
            CalendarAssistantDraft.Rejected.Protected -> R.string.calendar_assistant_protected
            CalendarAssistantDraft.Rejected.NoRoom -> R.string.calendar_assistant_conflict
            CalendarAssistantDraft.Rejected.UnclearTiming -> R.string.calendar_assistant_unclear
        }))
        is CalendarAssistantDraft.Ready -> {
            val change = draft.change
            Text(stringResource(R.string.calendar_assistant_review), style = MaterialTheme.typography.titleMedium)
            change.before?.let {
                if (it.date != change.after.date) Text(it.date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL)))
                Text(stringResource(R.string.calendar_assistant_before, it.title, it.start.toString(), it.end.toString()))
            }
            val after = change.after
            Text(after.date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL)))
            Text(stringResource(R.string.calendar_assistant_after, after.title, after.start.toString(), after.end.toString()))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onDiscard) { Text(stringResource(R.string.calendar_assistant_discard)) }
                Button(onClick = { onApply(change) }) { Text(stringResource(R.string.calendar_assistant_apply)) }
            }
        }
    }
}


@Composable
private fun AssistantGuideDayOrderReview(
    original: GuideDayOrderDraft, repository: TripRepository, workspace: CalendarWorkspace,
    now: () -> java.time.Instant, onApply: (List<AssistantChange>) -> Unit,
    requestedBreakMinutes: Long?, suggestedBreak: GuideDayBreak?,
    openGuideSource: (String) -> Unit, onDiscard: () -> Unit,
) {
    var draft by remember(original) { mutableStateOf(original) }
    var selected by remember(original) { mutableStateOf(original.changes.map { it.after.title }.toSet()) }
    var busy by remember(original) { mutableStateOf(false) }
    var expired by remember(original) { mutableStateOf(false) }
    var noRoom by remember(original) { mutableStateOf(false) }
    var breakOpen by remember(original) { mutableStateOf(requestedBreakMinutes != null) }
    var breakMinutes by remember(original) { mutableStateOf(requestedBreakMinutes?.toString().orEmpty()) }
    var breakSlot by remember(original) { mutableStateOf(suggestedBreak) }
    var breakNotFit by remember(original) { mutableStateOf(requestedBreakMinutes != null && suggestedBreak == null) }
    var handoffOpen by remember(original) { mutableStateOf(false) }
    var refitOpen by remember(original) { mutableStateOf(false) }
    var refitTime by remember(original) { mutableStateOf("") }
    var refitNoRoom by remember(original) { mutableStateOf(false) }
    var previousVisits by remember(original) { mutableStateOf(emptyList<AssistantChange>()) }
    var previousBreak by remember(original) { mutableStateOf<GuideDayBreak?>(null) }
    val breakTitle = stringResource(R.string.calendar_assistant_break)
    val scope = rememberCoroutineScope()
    Text(original.order.date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL)))
    Text(stringResource(R.string.travel_guide_plan_unverified))
    if (draft.changes.isNotEmpty() && draft.order.travelBufferMinutes > 0) {
        Text(stringResource(R.string.travel_guide_travel_buffer_review, draft.order.travelBufferMinutes))
    }
    if (draft.order.restMinutes > 0) {
        Text("Minimum rest before the second activity: ${draft.order.restMinutes} min")
    }
    if (draft.changes.isEmpty()) Text(stringResource(R.string.travel_guide_plan_pair_no_room))
    else {
        if (previousVisits.isNotEmpty()) {
            Text(stringResource(R.string.travel_guide_day_delay_comparison), style = MaterialTheme.typography.titleSmall)
        }
        draft.changes.forEach { change ->
            val event = change.after
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Checkbox(checked = event.title in selected, enabled = !busy && !expired,
                    onCheckedChange = {
                        selected = if (it) selected + event.title else selected - event.title
                        if (!it && event.title == draft.changes.last().after.title) {
                            breakSlot = null
                            breakOpen = false
                            breakNotFit = false
                        }
                    },
                    modifier = Modifier.testTag("guide-day-choice-${event.title}"))
                Column {
                    Text("${event.start}–${event.end} · ${event.title}")
                    previousVisits.firstOrNull { it.after.title == event.title }?.after?.let { old ->
                        Text(stringResource(R.string.travel_guide_day_delay_previous,
                            old.start.toString(), old.end.toString()), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        val selectedVisits = draft.changes.map { it.after }.filter { it.title in selected }
        if (selectedVisits.isNotEmpty()) {
            TextButton(onClick = { handoffOpen = !handoffOpen }) {
                Text(stringResource(if (handoffOpen) R.string.travel_guide_day_hide_checks else R.string.travel_guide_day_show_checks))
            }
            if (handoffOpen) GuideDayHandoff(draft, selectedVisits, workspace.calendar.events, openGuideSource)
        }
        val finalVisit = draft.changes.last().after.title
        if (finalVisit in selected) {
            if (breakSlot == null) {
                if (!breakOpen) {
                    TextButton(enabled = !busy && !expired, onClick = { breakOpen = true }) {
                        Text(stringResource(R.string.travel_guide_day_add_break, finalVisit))
                    }
                } else {
                    val duration = breakMinutes.toLongOrNull()?.takeIf { it in 5..180 &&
                        breakMinutes.all { char -> char in '0'..'9' } }
                    OutlinedTextField(breakMinutes, { if (it.length <= 3) {
                        breakMinutes = it
                        breakNotFit = false
                    } }, enabled = !busy && !expired, singleLine = true,
                        label = { Text(stringResource(R.string.travel_guide_day_break_minutes)) },
                        modifier = Modifier.testTag("guide-day-break-minutes"))
                    TextButton(enabled = duration != null && !busy && !expired, onClick = {
                        val minutes = duration ?: return@TextButton
                        val planned = draft
                        busy = true
                        breakNotFit = false
                        scope.launch {
                            try {
                                val snapshot = withContext(Dispatchers.IO) {
                                    repository.savedDayQuestionSnapshot(workspace.trip.id, planned.order.date,
                                        workspace.calendar.revision)
                                }
                                if (snapshot == null || !original.isFresh(now())) expired = true
                                else {
                                    breakSlot = fitGuideDayBreak(planned, breakTitle, minutes, workspace, snapshot, now())
                                    breakNotFit = breakSlot == null
                                }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                expired = true
                            } finally {
                                busy = false
                            }
                        }
                    }) { Text(stringResource(R.string.travel_guide_day_review_break)) }
                }
            } else {
                breakSlot?.change?.after?.let { event ->
                    Text(stringResource(R.string.travel_guide_day_break_slot, event.start.toString(), event.end.toString()))
                    previousBreak?.change?.after?.let { old ->
                        Text(stringResource(R.string.travel_guide_day_delay_previous,
                            old.start.toString(), old.end.toString()), style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(enabled = !busy && !expired, onClick = { breakSlot = null; breakOpen = false }) {
                        Text(stringResource(R.string.travel_guide_day_remove_break))
                    }
                }
            }
            if (breakNotFit) Text(stringResource(R.string.travel_guide_day_break_no_room))
        }
        if (!refitOpen) {
            TextButton(enabled = !busy && !expired, onClick = {
                refitTime = ""
                refitNoRoom = false
                refitOpen = true
            }) { Text(stringResource(R.string.travel_guide_day_delay_action)) }
        } else {
            val firstStart = draft.changes.first().after.start
            val exact = (guideActivityTiming(refitTime, "5", true) as? GuideActivityTiming.FreeSlot)
                ?.notBefore?.takeIf { it > firstStart }
            OutlinedTextField(refitTime, { if (it.length <= 5) {
                refitTime = it
                refitNoRoom = false
            } }, enabled = !busy && !expired, singleLine = true,
                label = { Text(stringResource(R.string.travel_guide_plan_not_before)) },
                supportingText = { Text(stringResource(R.string.travel_guide_day_delay_after, firstStart.toString())) },
                modifier = Modifier.testTag("guide-day-refit-time"))
            if (refitNoRoom) Text(stringResource(R.string.travel_guide_day_delay_no_room))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(enabled = !busy, onClick = { refitOpen = false; refitNoRoom = false }) {
                    Text(stringResource(R.string.travel_guide_week_cancel_edit))
                }
                TextButton(enabled = exact != null && !busy && !expired, onClick = {
                    val earliest = exact ?: return@TextButton
                    val planned = draft
                    val pause = breakSlot
                    busy = true
                    refitNoRoom = false
                    scope.launch {
                        try {
                            val replacement = withContext(Dispatchers.IO) {
                                val saved = repository.savedDayQuestionSnapshot(workspace.trip.id, planned.order.date,
                                    workspace.calendar.revision) ?: return@withContext null
                                val instant = now()
                                val moved = fitGuideDayOrder(planned.order.copy(notBefore = earliest),
                                    workspace, saved, instant, planned.zone)
                                val movedBreak = pause?.let {
                                    val event = it.change.after
                                    val duration = java.time.Duration.between(event.start, checkNotNull(event.end)).toMinutes()
                                    fitGuideDayBreak(moved, breakTitle, duration, workspace, saved, instant)
                                }
                                moved to movedBreak
                            }
                            if (replacement == null || !original.isFresh(now())) expired = true
                            else if (replacement.first.changes.isEmpty() || (pause != null && replacement.second == null)) {
                                refitNoRoom = true
                            } else {
                                previousVisits = planned.changes
                                previousBreak = pause
                                draft = replacement.first
                                breakSlot = replacement.second
                                refitOpen = false
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            expired = true
                        } finally {
                            busy = false
                        }
                    }
                }) { Text(stringResource(R.string.travel_guide_day_delay_refit)) }
            }
        }
        GuidePaceCompare(
            draft, repository, workspace, now,
            enabled = selected.size == 2 && !busy && !expired && breakSlot == null && !breakOpen && !refitOpen,
            originalFresh = original::isFresh,
        ) { replacement ->
            previousVisits = emptyList()
            previousBreak = null
            draft = replacement
        }
        TextButton(enabled = !busy && !expired && breakSlot == null && !refitOpen, onClick = {
            val instant = now()
            if (!original.isFresh(instant)) {
                expired = true
            } else {
                busy = true
                noRoom = false
                val target = draft.order.reversed()
                scope.launch {
                    try {
                        val replacement = withContext(Dispatchers.IO) {
                            val snapshot = repository.savedDayQuestionSnapshot(workspace.trip.id, target.date,
                                workspace.calendar.revision) ?: return@withContext null
                            fitGuideDayOrder(target, workspace, snapshot, now(), draft.zone)
                        }
                        if (replacement == null || !original.isFresh(now())) expired = true
                        else if (replacement.changes.isEmpty()) noRoom = true
                        else {
                            previousVisits = emptyList()
                            previousBreak = null
                            draft = replacement
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        expired = true
                    } finally {
                        busy = false
                    }
                }
            }
        }) { Text(stringResource(R.string.travel_guide_day_reverse)) }
    }
    if (noRoom) Text(stringResource(R.string.travel_guide_day_reverse_no_room))
    if (expired) Text(stringResource(R.string.calendar_assistant_week_expired))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = onDiscard) { Text(stringResource(R.string.calendar_assistant_discard)) }
        if (draft.changes.isNotEmpty()) Button(enabled = selected.isNotEmpty() && !busy && !expired && !refitOpen, onClick = {
            val instant = now()
            val extra = breakSlot.takeIf { draft.changes.last().after.title in selected }
            if (!original.isFresh(instant) || selected.any { (draft.starts[it] ?: java.time.Instant.MIN) <= instant } ||
                extra?.startsAt?.let { it <= instant } == true
            ) {
                expired = true
            } else onApply(draft.changes.filter { it.after.title in selected } + listOfNotNull(extra?.change))
        }) { Text(stringResource(R.string.calendar_assistant_apply)) }
    }
}

@Composable
private fun GuideDayHandoff(
    draft: GuideDayOrderDraft, visits: List<Event>, saved: List<Event>, openGuideSource: (String) -> Unit,
) {
    Text(stringResource(R.string.travel_guide_day_handoff_source_note), style = MaterialTheme.typography.bodySmall)
    visits.forEach { visit ->
        Text(stringResource(R.string.travel_guide_day_handoff_place, visit.title))
    }
    TextButton(onClick = { openGuideSource(draft.order.page.source.toString()) }) {
        Text(stringResource(R.string.travel_guide_open, draft.order.page.title))
    }
    visits.zipWithNext().forEach { (first, second) ->
        Text(stringResource(R.string.travel_guide_day_handoff_leg, first.title, second.title))
        val end = first.end
        val firstStart = draft.starts[first.title]
        val secondStart = draft.starts[second.title]
        if (end != null && firstStart != null && secondStart != null) {
            val firstEnd = firstStart.plus(java.time.Duration.between(first.start, end))
            val gap = java.time.Duration.between(firstEnd, secondStart).toMinutes()
            if (gap >= 0) Text(stringResource(R.string.travel_guide_day_handoff_gap, gap),
                style = MaterialTheme.typography.bodySmall)
            saved.filter { event ->
                event.date == first.date && (event.locked || event.category in setOf(Category.TRANSIT, Category.STAY)) &&
                    event.start < second.start && (event.end?.takeIf { it > event.start } ?: LocalTime.MAX) > end
            }.sortedBy(Event::start).forEach { event ->
                val bookingEnd = event.end?.takeIf { it > event.start }
                Text(if (bookingEnd == null) stringResource(R.string.travel_guide_day_handoff_booking_no_end,
                    event.start.toString(), event.title)
                else stringResource(R.string.travel_guide_day_handoff_booking, event.start.toString(),
                    bookingEnd.toString(), event.title), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun AssistantGuideWeekReview(
    draft: GuideWeekDraft, repository: TripRepository, workspace: CalendarWorkspace, now: () -> java.time.Instant,
    onApply: (List<AssistantChange>) -> Unit, saving: Boolean, onOpenDay: (LocalDate) -> Unit,
    openGuideSource: (String) -> Unit, onDiscard: () -> Unit,
) {
    var options by remember(draft) { mutableStateOf(draft.options) }
    var selected by remember(draft) { mutableStateOf(draft.options.map { it.change.after.id }.toSet()) }
    var expired by remember(draft) { mutableStateOf(false) }
    var editing by remember(draft) { mutableStateOf<String?>(null) }
    var busy by remember(draft) { mutableStateOf(false) }
    var noRoom by remember(draft) { mutableStateOf(false) }
    var swapNoRoom by remember(draft) { mutableStateOf(false) }
    var start by remember(draft) { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()
    val uiLocale = LocalConfiguration.current.locales[0] ?: java.util.Locale.getDefault()
    val hebrew = uiLocale.language in setOf("he", "iw")
    val format = DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(uiLocale)
    Text(stringResource(R.string.travel_guide_week_review), style = MaterialTheme.typography.titleMedium)
    draft.requestedFloor?.let { Text(stringResource(R.string.travel_guide_week_window_floor, it.toString())) }
    if (draft.stale) {
        Text(stringResource(R.string.calendar_assistant_week_expired))
        TextButton(onClick = onDiscard) { Text(stringResource(R.string.calendar_assistant_discard)) }
        return
    }
    if (draft.multiDay) Text(
        stringResource(R.string.guide_review_day_coverage, selected.size, options.size + draft.unplanned.size),
        modifier = Modifier.testTag("guide-multi-coverage"),
    )
    if (draft.multiDay) draft.unplanned.forEach { skipped ->
        val why = when (skipped.reason) {
            GuideUnplannedReason.NotSelected -> if (hebrew) R.string.travel_guide_skipped_no_activity_hebrew
                else R.string.travel_guide_skipped_no_activity
            GuideUnplannedReason.ConfirmZone -> if (hebrew) R.string.travel_guide_skipped_zone_hebrew
                else R.string.travel_guide_skipped_zone
            GuideUnplannedReason.NoFit -> if (hebrew) R.string.travel_guide_skipped_no_fit_hebrew
                else R.string.travel_guide_skipped_no_fit
        }

        val detail = listOfNotNull(skipped.date.format(format), skipped.selectedListing, stringResource(why))
            .joinToString(" · ")
        Text(detail, modifier = Modifier.testTag("guide-multi-skipped-${skipped.date}"))
        if (skipped.reason == GuideUnplannedReason.ConfirmZone) {
            TextButton(
                enabled = !saving && !busy,
                onClick = { onOpenDay(skipped.date) },
                modifier = Modifier.testTag("guide-multi-open-zone-day-${skipped.date}"),
            ) { Text(stringResource(R.string.guide_review_open_day_discards)) }
        }
    }
    if (options.isEmpty()) {
        Text(stringResource(R.string.travel_guide_week_no_room))
    } else {
        Text(stringResource(R.string.travel_guide_plan_unverified))
        if (!draft.multiDay && options.size == 2 && !expired) {
            TextButton(enabled = !busy && editing == null, onClick = {
                val proposed = options
                busy = true
                swapNoRoom = false
                scope.launch {
                    try {
                        val result = withContext(Dispatchers.IO) {
                            swapGuideWeekVisits(draft, proposed, workspace, now()) { date ->
                                repository.savedDayQuestionSnapshot(workspace.trip.id, date, workspace.calendar.revision)
                            }
                        }
                        if (!draft.isFresh(now())) {
                            expired = true
                        } else when (result) {
                            GuideWeekSwap.Stale -> expired = true
                            GuideWeekSwap.NoRoom -> swapNoRoom = true
                            is GuideWeekSwap.Ready -> options = result.options
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        expired = true
                    } finally {
                        busy = false
                    }
                }
            }) { Text(stringResource(R.string.travel_guide_week_swap_dates)) }
            if (swapNoRoom) Text(stringResource(R.string.travel_guide_week_swap_no_room))
        }
        options.forEach { option ->
            val event = option.change.after
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Checkbox(checked = event.id in selected, enabled = !busy && !expired,
                    onCheckedChange = { selected = if (it) selected + event.id else selected - event.id },
                    modifier = Modifier.testTag("guide-week-visit-${event.date}"))
                Column {
                    Text(event.date.format(format))
                    Text(stringResource(R.string.nantes_auto_day_option, event.title,
                        event.start.toString(), event.end.toString()))
                    Text(option.zone.id, style = MaterialTheme.typography.bodySmall)
                    if (editing == event.id) {
                        Text(stringResource(R.string.travel_guide_week_edit_same_day))
                        OutlinedTextField(start, {
                            if (it.length <= 5) {
                                start = it
                                noRoom = false
                            }
                        }, singleLine = true, enabled = !busy,
                            label = { Text(stringResource(R.string.travel_guide_plan_not_before)) },
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { focus.clearFocus(); keyboard?.hide() }),
                            modifier = Modifier.testTag("guide-week-edit-time"))
                        if (noRoom) Text(stringResource(R.string.travel_guide_week_edit_no_room))
                        val earliest = guideActivityTiming(start, option.visit.timing.minutes.toString(), true)
                            as? GuideActivityTiming.FreeSlot
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            TextButton(enabled = !busy, onClick = { editing = null; noRoom = false }) {
                                Text(stringResource(R.string.travel_guide_week_cancel_edit))
                            }
                            Button(enabled = earliest != null && !busy && !expired, onClick = {
                                if (earliest != null) {
                                    busy = true
                                    noRoom = false
                                    scope.launch {
                                        try {
                                            val result = withContext(Dispatchers.IO) {
                                                val snapshot = repository.savedDayQuestionSnapshot(workspace.trip.id,
                                                    event.date, option.change.revision)
                                                refitGuideWeekOption(draft, option, earliest.notBefore, workspace, snapshot, now())
                                            }
                                            when (result) {
                                                GuideWeekRefit.Stale -> { editing = null; expired = true }
                                                GuideWeekRefit.NoRoom -> noRoom = true
                                                is GuideWeekRefit.Ready -> {
                                                    options = options.map { if (it.change.after.id == event.id) result.option else it }
                                                    editing = null
                                                }
                                            }
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } catch (_: Exception) {
                                            editing = null
                                            expired = true
                                        } finally {
                                            busy = false
                                        }
                                    }
                                }
                            }) { Text(stringResource(R.string.travel_guide_week_refit)) }
                        }
                    } else if (!expired) {
                        TextButton(enabled = editing == null && !busy, onClick = {
                            start = event.start.toString()
                            editing = event.id
                            noRoom = false
                            swapNoRoom = false
                        }, modifier = Modifier.testTag("guide-week-edit-${event.date}")) {
                            Text(stringResource(R.string.travel_guide_week_change_time))
                        }
                    }
                }
            }
        }
    }
    if (draft.multiDay) {
        val savedSources = options.filter { it.change.after.id in selected }.mapNotNull { option ->
            option.visit.cachedListingAt?.let { option.page to it }
        }.distinctBy { (page, fetchedAt) -> page.source to fetchedAt }
        savedSources.forEach { (page, fetchedAt) ->
            val localDate = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
                .withLocale(uiLocale).withZone(java.time.ZoneOffset.UTC).format(fetchedAt)
            Text(stringResource(R.string.guide_review_cached_source, page.title, localDate),
                modifier = Modifier.testTag("guide-review-cached-source"))
            TextButton(
                enabled = !saving && !busy,
                onClick = { openGuideSource(page.source.toString()) },
                modifier = Modifier.testTag("guide-review-open-cached-source"),
            ) { Text(stringResource(R.string.travel_guide_open, page.title)) }
        }
    }
    if (expired) Text(stringResource(R.string.calendar_assistant_week_expired))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = onDiscard) { Text(stringResource(R.string.calendar_assistant_discard)) }
        if (options.isNotEmpty()) Button(enabled = selected.isNotEmpty() && !expired && editing == null && !busy && !saving, onClick = {
            val instant = now()
            val changes = options.filter { it.change.after.id in selected }
            if (!draft.isFresh(instant) || changes.any { it.startsAt <= instant }) expired = true
            else onApply(changes.map { it.change })
        }) { Text(stringResource(R.string.travel_guide_week_apply)) }
    }
}

@Composable
private fun AssistantWeekActivitiesReview(
    draft: AssistantWeekActivities,
    destination: String,
    now: () -> java.time.Instant,
    onApply: (List<AssistantChange>) -> Unit,
    onDiscard: () -> Unit,
) {
    Text(stringResource(R.string.calendar_assistant_week_review), style = MaterialTheme.typography.titleMedium)
    if (draft.days.isEmpty()) {
        Text(stringResource(R.string.calendar_assistant_outside_trip))
        return
    }
    val format = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
    Text(stringResource(R.string.calendar_assistant_week_span,
        draft.days.first().day.format(format), draft.days.last().day.format(format)))
    if (draft.options.isEmpty()) {
        when {
            !draft.supported && destination.isBlank() ->
                Text(stringResource(R.string.calendar_assistant_week_no_destination))
            !draft.supported -> Text(stringResource(R.string.calendar_assistant_week_no_source, destination))
            draft.missingLocalTime -> Text(stringResource(R.string.calendar_assistant_needs_time))
            else -> Text(stringResource(R.string.calendar_assistant_week_no_activity))
        }
        return
    }
    var selected by remember(draft) { mutableStateOf(draft.options.map { it.change.after.id }.toSet()) }
    var expired by remember(draft) { mutableStateOf(false) }
    val uri = LocalUriHandler.current
    Text(stringResource(R.string.calendar_assistant_week_activity_note))
    draft.options.forEach { option ->
        val event = option.change.after
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val label = stringResource(R.string.nantes_auto_day_option, event.title, event.start.toString(), event.end.toString())
            Checkbox(checked = event.id in selected,
                onCheckedChange = { selected = if (it) selected + event.id else selected - event.id },
                modifier = Modifier.testTag("week-option-${option.key}"))
            Column {
                Text(event.date.format(format))
                Text(label)
                TextButton(onClick = { runCatching { uri.openUri(option.published.toString()) } }) {
                    Text(stringResource(R.string.nantes_garden_open_source))
                }
            }
        }
    }
    if (expired) Text(stringResource(R.string.calendar_assistant_week_expired))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = onDiscard) { Text(stringResource(R.string.calendar_assistant_discard)) }
        Button(enabled = selected.isNotEmpty() && !expired, onClick = {
            val instant = now()
            val accepted = draft.options.filter { it.change.after.id in selected }
            if (!draft.isFresh(instant) || accepted.any { it.startsAt <= instant }) expired = true
            else onApply(accepted.map { it.change })
        }) { Text(stringResource(R.string.calendar_assistant_week_add)) }
    }
}

@Composable
private fun AssistantWeekSummary(days: List<AssistantDayGrid>) {
    if (days.isEmpty()) {
        Text(stringResource(R.string.calendar_assistant_outside_trip))
        return
    }
    Text(stringResource(R.string.calendar_assistant_week_review), style = MaterialTheme.typography.titleMedium)
    val date = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
    days.forEach { item ->
        Text(item.day.format(date), style = MaterialTheme.typography.titleSmall)
        Text(stringResource(R.string.calendar_assistant_events, item.events.size, item.events.count(Event::locked)))
        item.choices.firstOrNull()?.let { gap ->
            Text(stringResource(R.string.calendar_assistant_window, gap.from.toString(), gap.until?.toString() ?: "24:00"))
        }
    }
    Text(stringResource(R.string.calendar_assistant_no_changes))
}

@Composable
private fun AssistantWeekFreeSummary(
    minutes: Long,
    days: List<AssistantWeekFreeDay>,
    onOpenDay: (LocalDate) -> Unit,
) {
    if (days.isEmpty()) {
        Text(stringResource(R.string.calendar_assistant_week_free_no_days))
        return
    }
    Text(stringResource(R.string.calendar_assistant_week_free_title, minutes),
        style = MaterialTheme.typography.titleMedium)
    Text(stringResource(R.string.calendar_assistant_week_free_local))
    val dateFormat = DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL)
    days.forEach { day ->
        val label = day.date.format(dateFormat)
        Text(label, style = MaterialTheme.typography.titleSmall)
        if (day.slot != null) {
            Text(stringResource(R.string.calendar_assistant_week_free_slot, day.slot.first.toString(),
                day.slot.second.toString(), day.zone.id))
            if (day.usesDeviceClock) Text(stringResource(R.string.calendar_assistant_week_free_device_clock))
        } else Text(stringResource(R.string.calendar_assistant_week_free_no_slot))
        TextButton(onClick = { onOpenDay(day.date) },
            modifier = Modifier.testTag("assistant-week-open-${day.date}")) {
            Text(stringResource(R.string.calendar_assistant_week_free_open, label))
        }
    }
}

@Composable
private fun AssistantReplanReview(
    plan: AssistantAnswer.Replan,
    onApply: (List<AssistantChange>) -> Unit,
    onDiscard: () -> Unit,
) {
    Text(plan.date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL)))
    if (plan.changes.isEmpty()) {
        Text(stringResource(R.string.calendar_assistant_no_replan))
        return
    }
    Text(stringResource(R.string.calendar_assistant_review), style = MaterialTheme.typography.titleMedium)
    plan.changes.forEach {
        val original = checkNotNull(it.before)
        Text(stringResource(R.string.calendar_assistant_moved, original.title, original.start.toString(),
            it.after.start.toString(), it.after.end.toString()))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = onDiscard) { Text(stringResource(R.string.calendar_assistant_discard)) }
        Button(onClick = { onApply(plan.changes) }) { Text(stringResource(R.string.calendar_assistant_apply)) }
    }
}


// The saved-route card supports Hebrew while the rest of the assistant still uses its default copy.
@androidx.annotation.StringRes
private fun savedRouteLabel(@androidx.annotation.StringRes id: Int, hebrew: Boolean): Int {
    if (!hebrew) return id
    return when (id) {
        R.string.calendar_assistant_route_saved_title -> R.string.calendar_assistant_route_saved_title_hebrew
        R.string.calendar_assistant_route_saved_note -> R.string.calendar_assistant_route_saved_note_hebrew
        R.string.calendar_assistant_route_too_few_stops -> R.string.calendar_assistant_route_too_few_stops_hebrew
        R.string.calendar_assistant_route_stop -> R.string.calendar_assistant_route_stop_hebrew
        R.string.calendar_assistant_route_stop_range -> R.string.calendar_assistant_route_stop_range_hebrew
        R.string.calendar_assistant_route_saved_location -> R.string.calendar_assistant_route_saved_location_hebrew
        R.string.calendar_assistant_route_travel_timing -> R.string.calendar_assistant_route_travel_timing_hebrew
        R.string.calendar_assistant_route_protected -> R.string.calendar_assistant_route_protected_hebrew
        R.string.calendar_assistant_route_leg_directions -> R.string.calendar_assistant_route_leg_directions_hebrew
        R.string.calendar_assistant_route_scheduled_gap -> R.string.calendar_assistant_route_scheduled_gap_hebrew
        R.string.calendar_assistant_route_scheduled_gap_busy -> R.string.calendar_assistant_route_scheduled_gap_busy_hebrew
        R.string.calendar_assistant_route_scheduled_gap_uncertain -> R.string.calendar_assistant_route_scheduled_gap_uncertain_hebrew
        R.string.calendar_assistant_route_leg_location -> R.string.calendar_assistant_route_leg_location_hebrew
        R.string.calendar_assistant_route_leg_time -> R.string.calendar_assistant_route_leg_time_hebrew
        R.string.calendar_assistant_route_leg_overlap -> R.string.calendar_assistant_route_leg_overlap_hebrew
        R.string.calendar_assistant_route_leg_old -> R.string.calendar_assistant_route_leg_old_hebrew
        R.string.calendar_assistant_route_truncated -> R.string.calendar_assistant_route_truncated_hebrew
        else -> id
    }
}

@Composable
private fun AssistantRouteChecklist(
    route: AssistantSavedRoute, askedInHebrew: Boolean, repository: TripRepository,
    workspace: CalendarWorkspace, onOpenTravelEvent: (Event, Boolean, LocalDate) -> Unit,
) {
    val revision = workspace.calendar.revision
    val tripId = workspace.trip.id
    var arrivals by remember(repository, tripId, route.date, revision) {
        mutableStateOf<List<Pair<Event, TravelEndpoint>>>(emptyList())
    }
    LaunchedEffect(repository, tripId, route.date, revision) {
        arrivals = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            repository.savedTransitArrivals(tripId, route.date, revision)
        }
    }
    val uiLocale = LocalConfiguration.current.locales[0] ?: java.util.Locale.getDefault()
    val hebrew = askedInHebrew || uiLocale.language == "he" || uiLocale.language == "iw"
    val locale = if (hebrew && uiLocale.language != "he" && uiLocale.language != "iw")
        java.util.Locale.forLanguageTag("he") else uiLocale
    val direction = if (hebrew) LayoutDirection.Rtl else LocalLayoutDirection.current
    CompositionLocalProvider(LocalLayoutDirection provides direction) {
        Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.Start) {
            SavedRouteText(route, locale, hebrew, onOpenTravelEvent)
            if (arrivals.isNotEmpty()) {
                Text(stringResource(if (hebrew) R.string.calendar_assistant_route_arrivals_hebrew
                    else R.string.calendar_assistant_route_arrivals), style = MaterialTheme.typography.titleMedium)
                arrivals.forEach { (event, arrival) ->
                    TextButton(
                        modifier = Modifier.testTag("saved-route-arrival-${event.id}"),
                        onClick = { onOpenTravelEvent(event, hebrew, route.date) },
                    ) {
                        val clock = arrival.localTime.toLocalTime().toString()
                        val title = if (hebrew) stringResource(
                            R.string.calendar_assistant_route_stop_hebrew,
                            savedRouteRtlClock("$clock (${arrival.zone.id})"), savedRouteRtlText(event.title),
                        ) else stringResource(
                            R.string.calendar_assistant_route_arrival_entry,
                            event.title, clock, arrival.zone.id,
                        )
                        Text(title)
                    }
                }
            }
        }
    }
}

// The route card selects Hebrew even when the rest of the UI is English. Use that
// paragraph direction for inserted place names, and keep start/end clocks together.
private fun savedRouteRtlText(value: String): String =
    BidiFormatter.getInstance(true).unicodeWrap(value)

private fun savedRouteRtlClock(value: String): String =
    BidiFormatter.getInstance(true).unicodeWrap(value, TextDirectionHeuristics.LTR)

@Composable
private fun SavedRouteText(route: AssistantSavedRoute, locale: java.util.Locale, hebrew: Boolean, onOpenTravelEvent: (Event, Boolean, LocalDate) -> Unit) {
    Text(stringResource(savedRouteLabel(R.string.calendar_assistant_route_saved_title, hebrew)), style = MaterialTheme.typography.titleMedium)
    Text(route.date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale)))
    Text(stringResource(savedRouteLabel(R.string.calendar_assistant_route_saved_note, hebrew)))
    if (route.stops.size < 2) Text(stringResource(savedRouteLabel(R.string.calendar_assistant_route_too_few_stops, hebrew)))
    route.stops.forEachIndexed { index, stop ->
        val event = stop.event
        if (stop.fromPrevious != null) {
            val compared = stop.overlappingEvent ?: route.stops.getOrNull(index - 1)?.event
            val label = when (stop.fromPrevious) {
                AssistantSavedLeg.DirectionsMissing -> R.string.calendar_assistant_route_leg_directions
                AssistantSavedLeg.LocationMissing -> R.string.calendar_assistant_route_leg_location
                AssistantSavedLeg.TimeUnclear -> R.string.calendar_assistant_route_leg_time
                AssistantSavedLeg.ScheduleOverlap -> R.string.calendar_assistant_route_leg_overlap
                AssistantSavedLeg.SavedWalkNeedsRecheck -> R.string.calendar_assistant_route_leg_old
            }
            if (compared != null) {
                val from = if (hebrew) savedRouteRtlText(compared.title) else compared.title
                val to = if (hebrew) savedRouteRtlText(event.title) else event.title
                Text(stringResource(savedRouteLabel(label, hebrew), from, to), style = MaterialTheme.typography.bodySmall)
            }
            stop.historicalWalk?.let { history ->
                val paris = history.checkedAt.atZone(parisReviewZone)
                Text(stringResource(if (hebrew) R.string.saved_walk_historical_he else R.string.saved_walk_historical),
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("saved-walk-historical"))
                Text(stringResource(if (hebrew) R.string.saved_walk_checked_he else R.string.saved_walk_checked,
                    paris.toLocalDate().toString(), paris.toLocalTime().withSecond(0).withNano(0).toString()),
                    style = MaterialTheme.typography.bodySmall)
                Text(stringResource(if (hebrew) R.string.saved_walk_graph_he else R.string.saved_walk_graph,
                    history.graphDate.toString()), style = MaterialTheme.typography.bodySmall)
            }
            stop.scheduledGapMinutes?.let { minutes ->
                val label = when {
                    stop.gapIncludesAppointment -> R.string.calendar_assistant_route_scheduled_gap_busy
                    stop.gapIncludesUncertainAppointment -> R.string.calendar_assistant_route_scheduled_gap_uncertain
                    else -> R.string.calendar_assistant_route_scheduled_gap
                }
                Text(stringResource(savedRouteLabel(label, hebrew), minutes), style = MaterialTheme.typography.bodySmall)
            }
        }
        val stopTitle = when {
            hebrew -> {
                val range = stop.displayEnd?.let { "${event.start}–$it" } ?: event.start.toString()
                stringResource(R.string.calendar_assistant_route_stop_hebrew,
                    savedRouteRtlClock(range), savedRouteRtlText(event.title))
            }
            stop.displayEnd != null -> stringResource(R.string.calendar_assistant_route_stop_range,
                event.start.toString(), stop.displayEnd.toString(), event.title)
            else -> stringResource(R.string.calendar_assistant_route_stop, event.start.toString(), event.title)
        }
        Text(stopTitle, style = MaterialTheme.typography.titleSmall)
        val savedLocation = event.location.trim()
        if (savedLocation.isNotEmpty() && !savedLocation.equals(event.title.trim(), ignoreCase = true)) {
            val location = if (hebrew) savedRouteRtlText(savedLocation) else savedLocation
            Text(stringResource(savedRouteLabel(R.string.calendar_assistant_route_saved_location, hebrew), location),
                style = MaterialTheme.typography.bodySmall)
        }
        if (stop.hasTravelTiming) TextButton(
            modifier = Modifier.testTag("saved-route-travel-${event.id}"),
            onClick = { onOpenTravelEvent(event, hebrew, route.date) },
        ) {
            Text(stringResource(savedRouteLabel(R.string.calendar_assistant_route_travel_timing, hebrew)))
        }
        if (stop.protected) Text(stringResource(savedRouteLabel(R.string.calendar_assistant_route_protected, hebrew)),
            style = MaterialTheme.typography.bodySmall)
    }
    if (route.trimmed) Text(stringResource(savedRouteLabel(R.string.calendar_assistant_route_truncated, hebrew)))
}

@Composable
private fun AssistantRouteReview(
    result: AssistantCheckedRoute,
    workspace: CalendarWorkspace,
    now: () -> java.time.Instant,
    onApply: (List<AssistantChange>) -> Unit,
    onDiscard: () -> Unit,
    onExpired: () -> Unit,
) {
    val uri = LocalUriHandler.current
    Text(stringResource(R.string.calendar_assistant_route_minutes, result.pair.first.title,
        result.pair.second.title, result.minutes), style = MaterialTheme.typography.titleMedium)
    Text(stringResource(R.string.calendar_assistant_route_caveat))
    val language = LocalConfiguration.current.locales[0]?.language
    Text(
        stringResource(
            if (language == "he" || language == "iw") R.string.calendar_assistant_route_graph_date_hebrew
            else R.string.calendar_assistant_route_graph_date,
            result.evidence.graphDate.toString(),
        ),
        style = MaterialTheme.typography.bodySmall,
    )
    TextButton(onClick = { runCatching { uri.openUri(result.evidence.request.toString()) } }) {
        Text(stringResource(R.string.calendar_assistant_route_source))
    }
    when (val fit = result.fit) {
        AssistantRouteFit.ExistingSchedule -> Text(stringResource(R.string.calendar_assistant_route_fits))
        AssistantRouteFit.NoSafeMove -> Text(stringResource(R.string.calendar_assistant_route_conflict))
        is AssistantRouteFit.Proposed -> AssistantDraftReview(CalendarAssistantDraft.Ready(fit.change), {
            val current = now()
            if (result.evidence.visibleAt(result.evidence.scope, current) &&
                fitAssistantRoute(result.pair, workspace, result.evidence.scope.zone, current, result.minutes) == fit
            ) onApply(listOf(it))
            else onExpired()
        }, onDiscard)
    }
}
