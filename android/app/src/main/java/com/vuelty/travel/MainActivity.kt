package com.vuelty.travel

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.ui.platform.LocalConfiguration
import com.alroy.foundation.preferences.PreferencePolicy
import com.alroy.foundation.preferences.PreferencePolicy.ColorMode
import com.alroy.foundation.appearance.PersonalPalette
import com.alroy.foundation.appearance.customizedColors

import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import android.os.Bundle
import android.content.Context
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.Role
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder

import kotlin.math.roundToInt
import kotlin.math.abs
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter

private fun LocalTime.minutes()=hour*60+minute
internal fun loadLegacy(ctx:Context):List<Event>? {
    val raw=ctx.getSharedPreferences("vuelty",0).getString("events",null)?:return null
    val arr=JSONArray(raw)
    return (0 until arr.length()).map { val o=arr.getJSONObject(it); Event(o.getString("id"),o.getString("title"),LocalDate.parse(o.getString("date")),LocalTime.parse(o.getString("start")),o.getString("end").takeIf{it.isNotBlank()}?.let{LocalTime.parse(it)},Category.valueOf(o.getString("category")),o.getString("location"),o.getString("notes"),o.getBoolean("locked")) }
}
private val vueltyLanguageOptions = listOf(
    VueltyAppearanceOption("", R.string.appearance_language_system),
    VueltyAppearanceOption("en", R.string.appearance_language_english),
    VueltyAppearanceOption("he", R.string.appearance_language_hebrew),
    VueltyAppearanceOption("es", R.string.appearance_language_spanish),
)

class MainActivity:ComponentActivity(){
    private var showSystemUpdate by mutableStateOf(false)

    private fun consumeUpdateNotice(intent: Intent): Boolean {
        if (packageName != "com.vuelty.travel.preview" || intent.action != VueltyAutomaticUpdates.openAction) {
            return false
        }
        setIntent(Intent(intent).setAction(null))
        return true
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (consumeUpdateNotice(intent)) showSystemUpdate = true
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("vuelty.systemUpdateOpen", showSystemUpdate)
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(localizedVueltyContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState); DemoSeed.longTrip = intent.getBooleanExtra("vuelty_long_sample", false)
        val fromNotification = consumeUpdateNotice(intent)
        showSystemUpdate = fromNotification || savedInstanceState?.getBoolean("vuelty.systemUpdateOpen") == true
        val appearance = AppearancePreferences(this)
        setContent {
            var settings by remember { mutableStateOf(appearance.settings) }
            var swatches by remember { mutableStateOf(appearance.customColors) }
            val systemDark = isSystemInDarkTheme()
            val dark = PreferencePolicy.resolveDarkTheme(settings.theme, systemDark)
            val configuration = LocalConfiguration.current
            val activeLanguage = remember(configuration) { currentVueltyLanguage(this) }
            val wallpaperActive = PreferencePolicy.useDynamicColors(
                if (settings.dynamic) ColorMode.DYNAMIC else ColorMode.APP,
                android.os.Build.VERSION.SDK_INT,
            )
            val base = when {
                android.os.Build.VERSION.SDK_INT >= 31 && wallpaperActive && dark -> dynamicDarkColorScheme(this)
                android.os.Build.VERSION.SDK_INT >= 31 && wallpaperActive -> dynamicLightColorScheme(this)
                dark -> vueltyDarkScheme
                else -> vueltyLightScheme
            }
            val palette = customizedColors(base, settings.appearance, wallpaperActive)
            LaunchedEffect(dark) { setAppearanceBars(dark) }
            VueltyPreviewUpdateHost {
                VueltyAppearance(dark, palette) {
                    TripHome(
                        this,
                        VueltyAppearanceBindings(
                            settings = settings,
                            change = { update ->
                                val next = update(settings)
                                appearance.settings = next
                                settings = next
                            },
                            personalPalette = PersonalPalette(
                                colors = swatches,
                                add = { color ->
                                    appearance.customColors = listOf(color) + swatches
                                    swatches = appearance.customColors
                                },
                                remove = { color ->
                                    appearance.customColors = swatches.filterNot { it == color }
                                    swatches = appearance.customColors
                                },
                            ),
                            languageOptions = vueltyLanguageOptions,
                            activeLanguage = activeLanguage,
                            selectLanguage = { setVueltyLanguage(this, it) },
                        ),
                    )
                    if (showSystemUpdate) VueltySystemUpdateDialog { showSystemUpdate = false }
                }
            }
        }
    }

    private fun setAppearanceBars(darkMode: Boolean) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(
                android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT
            ) { darkMode },
            navigationBarStyle = SystemBarStyle.auto(0xE6FFFFFF.toInt(), 0x801B1B1B.toInt()) { darkMode }
        )
    }
}
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable fun TripCalendar(ctx: Context, repository: TripRepository, trip: Trip, onBackupRestored: () -> Unit = {}, onTrips: () -> Unit){
    val model:CalendarViewModel=viewModel(key="calendar:"+trip.id,factory=CalendarViewModel.factory(trip.id,repository))
    val ui by model.state.collectAsStateWithLifecycle()
    val gardenRuntime = LocalParisGardenReviewRuntime.current
    LaunchedEffect(model){model.load()}
    val workspace=ui.workspace
    var showDayReview by rememberSaveable(trip.id) { mutableStateOf(false) }
    var showAssistant by remember(trip.id) { mutableStateOf(false) }
    var startItinerary by remember(trip.id) { mutableStateOf(false) }
    val gridState = key(trip.id) { rememberSaveableStateHolder() }
    if(workspace==null||ui.loadError){
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).systemBarsPadding().padding(24.dp)){
            if(ui.loadError){Text(ui.notice?:"Could not open this trip.",color=MaterialTheme.colorScheme.error);Button(onClick={model.load()},enabled=!ui.busy){Text("Retry")}}
            else LinearProgressIndicator(Modifier.fillMaxWidth())
            TextButton(onClick=onTrips,enabled=!ui.busy){Text("Your trips")}
        }
        return
    }
    val snapshot=workspace.calendar
    val stays=workspace.stays
    val events=snapshot.events
    val busy=ui.busy
    val foreground=rememberGoogleForegroundController(trip.id)
    val foregroundSupported=!trip.demo&&BuildConfig.NORMAL_PREVIEW_PUBLIC_GUIDE_ENABLED
    val driveSyncCard=rememberGoogleDriveForeground(ctx,repository,trip.id,foregroundSupported&&googleDriveForegroundSupported(),foreground){model.load()}
    val calendarSyncCard=rememberGoogleCalendarForeground(ctx,trip.id,foregroundSupported&&googleCalendarForegroundSupported(),foreground)
    val syncCards=listOfNotNull(driveSyncCard,calendarSyncCard)
    GoogleForegroundLifecycle(ctx,foreground,foregroundSupported&&syncCards.any{it.optedIn&&!it.forgetFailed})
    var syncPanel by remember(trip.id){mutableStateOf(false)}
    var stayDraft by remember{mutableStateOf<Stay?>(null)}
    var stayDelete by remember{mutableStateOf<Stay?>(null)}
    var tab by rememberSaveable(trip.id){mutableIntStateOf(0)}
    var calendarSurface by rememberSaveable(trip.id) { mutableStateOf("auto") }
    var windowDays by rememberSaveable(trip.id) { mutableIntStateOf(4) }
    var rangeExplicit by rememberSaveable(trip.id) { mutableStateOf(false) }
    var dayDetail by rememberSaveable(trip.id) { mutableStateOf(false) }
    var layoutMenuOpen by remember(trip.id) { mutableStateOf(false) }
    var windowMenuOpen by remember(trip.id) { mutableStateOf(false) }
    var customRangeText by rememberSaveable(trip.id) { mutableStateOf("") }
    val resolvedSurface = if (calendarSurface == "auto") automaticCalendarSurface(windowDays) else calendarSurface
    val view = when {
        dayDetail -> CalendarDisplay.DAY
        resolvedSurface in setOf("month", "compact", "long") -> CalendarDisplay.MONTH
        resolvedSurface == "agenda" -> CalendarDisplay.WEEK
        else -> CalendarDisplay.FOUR_DAYS
    }
    fun openDayDetail() { dayDetail = true }
    val dateSaver=remember{androidx.compose.runtime.saveable.Saver<LocalDate,Long>(save={it.toEpochDay()},restore={LocalDate.ofEpochDay(it)})}
    var day by rememberSaveable(trip.id,stateSaver=dateSaver){mutableStateOf(trip.start)}
    var dateJumpOpen by rememberSaveable(trip.id) { mutableStateOf(false) }
    var tripOptionsOpen by remember(trip.id) { mutableStateOf(false) }
    var transportCompareDate by remember(trip.id) { mutableStateOf<LocalDate?>(null) }
    var clockRequest by remember(trip.id) { mutableStateOf<TripDayClockRequest?>(null) }
    var moveProposal by remember{mutableStateOf<Event?>(null)}
    var resizeProposal by remember(trip.id) { mutableStateOf<Pair<Long, Event>?>(null) }
    var detail by remember{mutableStateOf<Event?>(null)}
    var routeDetailHebrew by remember(trip.id) { mutableStateOf<Boolean?>(null) }
    var routeDetailOriginDay by remember(trip.id) { mutableStateOf<LocalDate?>(null) }
    fun closeDetail() {
        detail = null
        routeDetailHebrew = null
        routeDetailOriginDay = null
    }
    var edit by remember{mutableStateOf<Event?>(null)}
    var manualNewEditor by remember(trip.id){mutableStateOf<Pair<String,Long>?>(null)}
    var reviewedVisitEdit by remember { mutableStateOf<Event?>(null) }
    var sheet by remember{mutableStateOf("")}
    var notice by remember{mutableStateOf("")}
    fun commit(change:CalendarChangeSet,action:CalendarAction,date:LocalDate?=null){
        if(change.upserts.any{it.date !in workspace.trip.start..workspace.trip.end}){notice="Choose a date inside your trip.";return}
        model.apply(change,action,date)
    }
    fun commitManualEdit(revision: Long, event: Event, action: CalendarAction) {
        if (event.date !in workspace.trip.start..workspace.trip.end) {
            notice = "Choose a date inside your trip."
            return
        }
        val change = CalendarChangeSet(revision, upserts = listOf(event))
        if (snapshot.events.any { it.id == event.id }) {
            model.applyManualClockEdit(change, action, event.date.takeIf { action == CalendarAction.EDIT }) { next, protected ->
                repository.persistManualClockEdit(trip.id, event.id, next, protected)
            }
        } else if(action==CalendarAction.EDIT&&manualNewEditor==(event.id to revision)&&BuildConfig.GOOGLE_CALENDAR_PREVIEW_ENABLED) {
            model.applyManualClockEdit(change,action,event.date){next,protected->
                repository.persistManualNativePlanCreation(trip.id,event,revision,next,protected)
            }
        } else commit(change, action, event.date)
    }
    fun newEvent(date:LocalDate=day,time:LocalTime=LocalTime.of(12,0)){
        if(date !in trip.start..trip.end){notice="Choose a date inside your trip.";return}
        val created=Event(title="",date=date,start=time,end=time.plusHours(1).takeIf{it>time},category=Category.SIGHTSEEING)
        manualNewEditor=created.id to snapshot.revision
        edit=created
    }
    val span = calendarPageSpan(windowDays, view == CalendarDisplay.FOUR_DAYS).toLong()
    // A window is a trip-anchored page, not a rolling range around the selected day.
    fun windowAnchor(date: LocalDate): LocalDate {
        val offset = date.coerceIn(trip.start, trip.end).toEpochDay() - trip.start.toEpochDay()
        return trip.start.plusDays(offset / span * span)
    }
    val windowStart = windowAnchor(day)
    val lastWindowStart = windowAnchor(trip.end)
    // Grid range controls the viewport even when a trip ends before the last column.
    val selectedRange = (0L until span).map(windowStart::plusDays)
    val visibleDays = selectedRange.takeWhile { !it.isAfter(trip.end) }
    // Preserve the default trip-only view until the traveler actually chooses a span.
    val gridDays = if (rangeExplicit) selectedRange else visibleDays
    val week = visibleDays
    val labels = rememberCalendarDisplayDates()
    val calendarLocale = labels.locale
    fun label(en: String, he: String, es: String): String = when (calendarLocale.language) {
        "he", "iw" -> he
        "es" -> es
        else -> en
    }
    fun rangeLabel(count: Int): String = if (count == 1) label("1 day", "יום אחד", "1 día")
        else label("$count days", "$count ימים", "$count días")
    val gridLabel = label("Calendar", "לוח שנה", "Calendario")
    val agendaLabel = label("Agenda", "סדר יום", "Agenda")
    val detailsLabel = label("Day details", "פרטי יום", "Detalles del día")
    val viewLabel = label("View", "תצוגה", "Vista")
    val rangeTitle = label("Date range", "טווח תאריכים", "Intervalo de fechas")
    val autoLabel = label("Automatic", "אוטומטי", "Automático")
    val compactLabel = label("Compact", "קומפקטי", "Compacto")
    val longLabel = label("Multi-month", "מספר חודשים", "Varios meses")
    val customRangeLabel = label("Custom number of days", "מספר ימים לבחירה", "Número de días personalizado")
    fun chooseRange(count: Int) {
        require(count in 1..MAX_CALENDAR_RANGE_DAYS)
        windowDays = count
        rangeExplicit = true
        // The independently chosen presentation remains selected. Auto adapts via resolvedSurface.
        windowMenuOpen = false
    }
    if (windowMenuOpen) {
        val count = customRangeText.toIntOrNull()?.takeIf { it in 1..MAX_CALENDAR_RANGE_DAYS }
        AlertDialog(onDismissRequest = { windowMenuOpen = false }, title = { Text(rangeTitle) },
            modifier = Modifier.testTag("calendar-range-dialog"),
            text = {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(1, 4, 7).forEach { preset ->
                            FilterChip(selected = preset == windowDays, onClick = { chooseRange(preset) },
                                modifier = Modifier.weight(1f).testTag("calendar-range-$preset"),
                                label = { Text(rangeLabel(preset), maxLines = 1, overflow = TextOverflow.Ellipsis) })
                        }
                    }
                    OutlinedTextField(customRangeText, { value ->
                        customRangeText = value.filter { it in '0'..'9' }.take(3)
                    }, label = { Text(customRangeLabel) }, supportingText = { Text("1–$MAX_CALENDAR_RANGE_DAYS") },
                        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth().testTag("calendar-custom-range-input"))
                }
            }, confirmButton = { TextButton(onClick = { count?.let(::chooseRange) }, enabled = count != null,
                modifier = Modifier.testTag("calendar-custom-range-apply")) { Text(label("Apply", "החלה", "Aplicar")) } },
            dismissButton = { TextButton(onClick = { windowMenuOpen = false }) { Text(stringResource(android.R.string.cancel)) } })
    }
    fun pageTarget(delta: Long): LocalDate = when (view) {
        CalendarDisplay.DAY -> day.plusDays(delta).coerceIn(trip.start, trip.end)
        CalendarDisplay.FOUR_DAYS, CalendarDisplay.WEEK -> windowStart.plusDays(delta * span)
            .coerceIn(trip.start, lastWindowStart).let { if (it == windowStart) day else it }
        CalendarDisplay.MONTH -> if (resolvedSurface == "month") stepCalendarMonth(trip.start, trip.end, day, delta)
            else windowStart.plusDays(delta * span).coerceIn(trip.start, lastWindowStart)
                .let { if (it == windowStart) day else it }
    }
    fun page(delta: Long) {
        day = pageTarget(delta)
    }
    val calendarRtl = false // day columns run left-to-right in both locales
    val pageFromSurface by rememberUpdatedState<(Long) -> Unit> { page(it) }; fun pageWeek(delta: Long) { val target = windowStart.plusDays(delta * 7); if (target < trip.start || target > lastWindowStart) { page(delta); return }; windowDays = 7; rangeExplicit = true; day = target }; val pageWeekFromSurface by rememberUpdatedState<(Long) -> Unit> { pageWeek(it) }
    fun openMap(location:String){
        try{ctx.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("geo:0,0?q="+Uri.encode(location))))}
        catch(e:Exception){notice="No navigation application is available."}
    }
    LaunchedEffect(ui.completion,ui.notice,ui.busy){
        if(!ui.busy){
            ui.completion?.let{completed->
                when(completed.action){
                    CalendarAction.OVERNIGHT->closeDetail()
                    CalendarAction.GUIDE_WEEK->{completed.date?.let{day=it;tab=0};showAssistant=false}
                    CalendarAction.MOVE->moveProposal=null
                    CalendarAction.RESIZE->resizeProposal=null
                    CalendarAction.EDIT->{completed.date?.let{day=it;tab=0};edit=null;manualNewEditor=null}
                    CalendarAction.DELETE,CalendarAction.HISTORY,CalendarAction.REVIEWED_WALK_REMOVE->sheet=""
                    CalendarAction.SAVE_STAY->stayDraft=null
                    CalendarAction.DELETE_STAY->stayDelete=null
                    CalendarAction.REVIEWED_VISIT,CalendarAction.REVIEWED_WALK_ADD,CalendarAction.BOOKING_TEXT_ADD->{
                        completed.date?.let{day=it;tab=0}
                        showDayReview=false
                    }
                    CalendarAction.REVIEWED_VISIT_EDIT -> reviewedVisitEdit = null
                }
            }
            ui.notice?.let{notice=it}
            if(ui.notice!=null||ui.completion!=null)model.consumeFeedback()
        }
    }
    LaunchedEffect(notice){if(notice.isNotBlank()){android.widget.Toast.makeText(ctx,notice,android.widget.Toast.LENGTH_SHORT).show();notice=""}}
    if (showDayReview) {
        key(repository, trip.id, day, snapshot.revision) {
            val data by produceState<SelectedDayReviewData>(SelectedDayReviewData.Loading) {
                value = try {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        repository.selectedDayReviewData(trip.id, day, snapshot.revision)
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    SelectedDayReviewData.Unavailable
                }
            }
            val confirmed = data as? SelectedDayReviewData.Current
            val discoveryScope = confirmed?.takeIf {
                it.timeline.trip == workspace.trip && it.timeline.revision == snapshot.revision &&
                    !workspace.trip.demo && day in workspace.trip.start..workspace.trip.end
            }?.let { DayPreviewContext(workspace.trip.id, snapshot.revision, day, it.zone) }
            val discovery = rememberVisibleDiscovery(LocalSelectedDayDiscoveryInput.current, discoveryScope, gardenRuntime.now)
            val evidenceScope = parisTripEvidenceScope(workspace.trip, day, gardenRuntime.now())
            if (parisDaySourceEnabled && evidenceScope == ParisTripEvidenceScope.ELIGIBLE &&
                (data == SelectedDayReviewData.ZoneMissing ||
                    (data as? SelectedDayReviewData.Current)?.zone == parisReviewZone)
            ) {
                ParisGardenDayReview(
                    repository, workspace, day, data, saving = busy, discovery = discovery,
                    onApproved = { approval ->
                        model.applyReviewedGardenVisit(approval) {
                            repository.appendReviewedGardenVisit(it, gardenRuntime.now())
                        }
                    },
                    onPairApproved = { approval ->
                        model.applyReviewedWalkPair(approval) {
                            repository.appendReviewedParisWalkPair(approval, gardenRuntime.now())
                        }
                    },
                    onBack = { showDayReview = false },
                )
            } else {
                SelectedTripDayReviewScreen(
                    selection = renderStoredDayReview(trip.id, workspace, day, data),
                    onBack = { showDayReview = false },
                    calendarQuestion = {
                        val nantes = LocalNantesPreviewRuntime.current
                        SavedDayQuestionCard(
                            repository, workspace, day, gardenRuntime.now,
                            freeWindowContent = if (!parisDaySourceEnabled || discoveryScope == null) null else {
                                { slot ->
                                    NantesGardenGapCard(repository, workspace, discoveryScope, slot, nantes, busy) { approval ->
                                        model.applyReviewedNantesGardenSlot(approval) {
                                            repository.appendReviewedNantesGardenSlot(approval, workspace.trip, nantes.now())
                                        }
                                    }
                                }
                            },
                        )
                    },
                    discovery = discovery,
                    plannerContent = if (parisDaySourceEnabled && !workspace.trip.demo &&
                        workspace.trip.destinations.trim().equals("Nantes, France", ignoreCase = true) &&
                        (data == SelectedDayReviewData.ZoneMissing || discoveryScope?.zone == nantesGardenZone)
                    ) {
                        {
                            val nantes = LocalNantesPreviewRuntime.current
                            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                if (discoveryScope != null) {
                                    NantesAutoDayCard(repository, discoveryScope, workspace.trip, nantes)
                                } else if (data == SelectedDayReviewData.ZoneMissing &&
                                    canPlanNantesActivity(day, nantes.now())
                                ) {
                                    val failure = stringResource(R.string.nantes_auto_day_zone_changed)
                                    Text(stringResource(R.string.nantes_auto_day_zone_explanation))
                                    OutlinedButton(enabled = !busy, onClick = {
                                        val selectedDate = day
                                        model.confirmPlannerZone(selectedDate, snapshot.revision, failure) {
                                            repository.setConfirmedDayZone(workspace.trip.id, selectedDate,
                                                snapshot.revision, nantesGardenZone.id)
                                        }
                                    }) { Text(stringResource(R.string.nantes_auto_day_confirm_zone)) }
                                }
                                NantesNightSuggestionsCard(repository, workspace, day, nantes)
                            }
                        }
                    } else null,
                    sourceContent = if (!parisDaySourceEnabled) null else {
                        {
                            val nantesPreview = LocalNantesPreviewRuntime.current
                            if (nantesPreview.canCheck(discoveryScope, workspace.trip.destinations)) {
                                NantesPreviewCard(discoveryScope, workspace.trip.destinations, nantesPreview)
                            } else when (evidenceScope) {
                                ParisTripEvidenceScope.UNSUPPORTED_DESTINATION ->
                                    Text(stringResource(R.string.itinerary_paris_unsupported_destination))
                                ParisTripEvidenceScope.UNSUPPORTED_DAY ->
                                    Text(stringResource(R.string.itinerary_paris_unsupported_day))
                                ParisTripEvidenceScope.ELIGIBLE -> Unit
                            }
                        }
                    },
                )
            }
        }
        return
    }
    if (showAssistant) {
        CalendarAssistantSheet(repository, workspace, day, LocalNantesPreviewRuntime.current, parisDaySourceEnabled,
            startItinerary = startItinerary,
            onClose = { showAssistant = false },
            onOpenDay = { date ->
                if (!busy && date in workspace.trip.start..workspace.trip.end) {
                    day = date
                    openDayDetail()
                    showAssistant = false
                }
            },
            showing = routeDetailHebrew == null,
            onOpenTravelEvent = { requested, hebrew, originDay ->
                if (!busy && requested.date in workspace.trip.start..workspace.trip.end &&
                    requested.id in workspace.eventsWithTimingRecord
                ) {
                    events.singleOrNull { it == requested }?.let { current ->
                        routeDetailHebrew = hebrew
                        routeDetailOriginDay = originDay
                        detail = current
                    }
                }
            },
            weekSaving = busy,
            onApplyWeek = { changes ->
                val events = changes.map { it.after }
                if (!busy && events.isNotEmpty() &&
                    changes.all { it.before == null && it.revision == snapshot.revision } &&
                    events.none { event -> snapshot.events.any { it.id == event.id } }
                ) {
                    commit(CalendarChangeSet(snapshot.revision, upserts = events),
                        CalendarAction.GUIDE_WEEK, events.minOf { it.date })
                }
            },
            onApply = { changes ->
                val after = changes.map { it.after }
                val target = after.map { it.date }.distinct().singleOrNull()
                if (!busy && target != null && target in workspace.trip.start..workspace.trip.end &&
                    changes.all { it.revision == snapshot.revision }
                ) {
                    commit(CalendarChangeSet(snapshot.revision, upserts = after), CalendarAction.EDIT, target)
                    showAssistant = false
                }
            },
        )
    }
    clockRequest?.let { request ->
        val current = request.tripId == workspace.trip.id && request.revision == snapshot.revision &&
            request.date in workspace.trip.start..workspace.trip.end && !busy
        var load by remember(request) { mutableStateOf<TripDayClockLoad>(TripDayClockLoad.Loading) }
        LaunchedEffect(request) {
            val loaded = try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    repository.savedDayQuestionSnapshot(request.tripId, request.date, request.revision)
                        ?.let { TripDayClockLoad.Current(it.confirmedZone) } ?: TripDayClockLoad.Unavailable
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                TripDayClockLoad.Unavailable
            }
            load = loaded
        }
        val failure = stringResource(R.string.trip_day_clock_failed)
        TripDayClockDialog(request, load, current, onDismiss = { clockRequest = null }) { zone ->
            if (current && clockRequest == request) {
                clockRequest = null
                model.confirmPlannerZone(request.date, request.revision, failure) {
                    repository.setConfirmedDayZone(request.tripId, request.date, request.revision, zone.id)
                }
            }
        }
    }
    transportCompareDate?.let { date ->
        TransportComparisonDialog(date, onDismiss = { transportCompareDate = null })
    }
    if (dateJumpOpen) {
        CalendarDateJump(trip.start, trip.end, day, onDismiss = { dateJumpOpen = false }) {
            day = it
            dateJumpOpen = false
        }
    }
    Scaffold(containerColor=MaterialTheme.colorScheme.background,bottomBar={
        Surface(color=MaterialTheme.colorScheme.background,shadowElevation=0.dp){
            Row(
                Modifier.fillMaxWidth().navigationBarsPadding().height(54.dp).selectableGroup(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                listOf(label("Schedule", "יומן", "Calendario"), label("Stays", "לינה", "Alojamientos"),
                    label("Places", "מקומות", "Lugares"), label("Import", "ייבוא", "Importar")).forEachIndexed { index, label ->
                    val selected = tab == index
                    val foreground = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    Box(
                        Modifier.weight(1f).fillMaxHeight().testTag("trip-tab-$index")
                            .selectable(selected = selected, role = Role.Tab, onClick = { tab = index }),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (selected) {
                            Box(
                                Modifier.align(Alignment.TopCenter).padding(top = 4.dp).size(width = 20.dp, height = 3.dp)
                                    .background(foreground, RoundedCornerShape(50))
                                    .testTag("trip-tab-indicator"),
                            )
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            val icon = when (index) {
                                0 -> Icons.Default.CalendarMonth
                                1 -> Icons.Default.Hotel
                                2 -> Icons.Default.Map
                                else -> Icons.Default.AutoAwesome
                            }
                            Icon(icon, null, Modifier.size(21.dp), tint = foreground)
                            Text(label, fontSize = 10.sp, lineHeight = 12.sp, color = foreground,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
                        }
                    }
                }
            }
        }
    }){padding->
        Column(Modifier.fillMaxSize().padding(padding).then(
            if (tab == 0) Modifier.semantics { testTagsAsResourceId = true } else Modifier
        )){
            if(syncCards.any{it.needsAttention}){
                TextButton(enabled=!busy,onClick={syncPanel=true},modifier=Modifier.fillMaxWidth().testTag("google-foreground-review-banner")){
                    Text(stringResource(R.string.google_foreground_attention))
                }
            }
            if(tab!=0){
                Row(Modifier.fillMaxWidth().padding(horizontal=12.dp,vertical=4.dp),verticalAlignment=Alignment.CenterVertically){
                    IconButton(onClick=onTrips,enabled=!busy){Icon(Icons.Default.ArrowBack,"Your trips")};Text(trip.title,fontSize=20.sp,fontWeight=FontWeight.Bold,maxLines=1,overflow=TextOverflow.Ellipsis)
                }
            }
            when(tab){
                0->{
                    Row(Modifier.fillMaxWidth().height(50.dp).padding(start=14.dp,end=4.dp),verticalAlignment=Alignment.CenterVertically){
                        Column(Modifier.weight(1f).clickable(enabled=!busy,onClick=onTrips)){
                            Text(trip.title,fontWeight=FontWeight.Bold,fontSize=18.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                            Text(if(trip.demo) "Sample itinerary" else labels.range(trip.start, trip.end, showYear = true),
                                color=MaterialTheme.colorScheme.onSurfaceVariant,fontSize=10.sp,lineHeight=12.sp,
                                maxLines=1,overflow=TextOverflow.Ellipsis)
                        }
                        if (!trip.demo) Box {
                            IconButton(onClick = { tripOptionsOpen = true }, enabled = !busy,
                                modifier = Modifier.size(44.dp).testTag("trip-day-clock-settings")) {
                                Icon(Icons.Default.ArrowDropDown, stringResource(R.string.trip_day_clock_settings))
                            }
                            DropdownMenu(expanded = tripOptionsOpen, onDismissRequest = { tripOptionsOpen = false }) {
                                DropdownMenuItem(text = { Text(stringResource(R.string.trip_day_clock_menu_item)) },
                                    enabled = !busy && day in workspace.trip.start..workspace.trip.end,
                                    onClick = {
                                        tripOptionsOpen = false
                                        clockRequest = TripDayClockRequest(workspace.trip.id, day, snapshot.revision)
                                    })
                                DropdownMenuItem(text = { Text(stringResource(R.string.transport_compare_title)) },
                                    modifier = Modifier.testTag("transport-compare-open"),
                                    enabled = !busy && day in workspace.trip.start..workspace.trip.end,
                                    onClick = {
                                        tripOptionsOpen = false
                                        transportCompareDate = day
                                    })
                            }
                        }
                        FilledTonalIconButton(onClick={newEvent()},modifier=Modifier.size(40.dp)){Icon(Icons.Default.Add,stringResource(R.string.trip_calendar_add_event))}
                    }
                    HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant)
                    Row(Modifier.fillMaxWidth().height(42.dp).padding(horizontal=4.dp)
                        .testTag("calendar-week-navigation").pageFromCalendarSurface(calendarRtl) { if (view == CalendarDisplay.WEEK) pageWeekFromSurface(it) else pageFromSurface(it) },
                        verticalAlignment=Alignment.CenterVertically){
                        IconButton(onClick={page(-1)},enabled=pageTarget(-1)!=day,modifier=Modifier.size(36.dp)){Icon(Icons.Default.ChevronLeft,stringResource(R.string.calendar_previous_dates),Modifier.size(20.dp))}
                        Row(
                            Modifier.weight(1f).fillMaxHeight().testTag("calendar-date-jump")
                                .clickable(role = Role.Button, onClickLabel = stringResource(R.string.calendar_jump_to_date)) {
                                    dateJumpOpen = true
                                },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                when (view) {
                                    CalendarDisplay.DAY -> labels.shortDate(day)
                                    CalendarDisplay.FOUR_DAYS -> labels.range(gridDays.first(), gridDays.last())
                                    CalendarDisplay.WEEK -> labels.range(week.first(), week.last(), showYear = true)
                                    CalendarDisplay.MONTH -> if (resolvedSurface == "month") day.format(DateTimeFormatter.ofPattern("LLLL uuuu", calendarLocale))
                                        else labels.range(gridDays.first(), gridDays.last(), showYear = true)
                                },
                                fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                            )
                            Icon(Icons.Default.ArrowDropDown, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick={page(1)},enabled=pageTarget(1)!=day,modifier=Modifier.size(36.dp)){Icon(Icons.Default.ChevronRight,stringResource(R.string.calendar_next_dates),Modifier.size(20.dp))}
                        IconButton(onClick={sheet="History:undo"},enabled=ui.canUndo&&!busy,modifier=Modifier.size(36.dp)){Icon(Icons.Default.Undo,stringResource(R.string.trip_calendar_undo),Modifier.size(18.dp))}
                        IconButton(onClick={sheet="History:redo"},enabled=ui.canRedo&&!busy,modifier=Modifier.size(36.dp)){Icon(Icons.Default.Redo,stringResource(R.string.trip_calendar_redo),Modifier.size(18.dp))}
                    }
                    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Box {
                            val selectedView = when (view) {
                                CalendarDisplay.WEEK -> agendaLabel
                                CalendarDisplay.MONTH -> when (resolvedSurface) {
                                    "compact" -> compactLabel
                                    "long" -> longLabel
                                    else -> stringResource(R.string.calendar_month)
                                }
                                CalendarDisplay.DAY -> detailsLabel
                                CalendarDisplay.FOUR_DAYS -> gridLabel
                            }
                            FilterChip(selected = layoutMenuOpen, onClick = { layoutMenuOpen = true },
                                modifier = Modifier.testTag("calendar-view-mode"),
                                label = { Text("$viewLabel: $selectedView") },
                                trailingIcon = { Icon(Icons.Default.ArrowDropDown, null) })
                            DropdownMenu(expanded = layoutMenuOpen, onDismissRequest = { layoutMenuOpen = false }) {
                                listOf("auto" to autoLabel, "grid" to gridLabel, "agenda" to agendaLabel,
                                    "compact" to compactLabel, "long" to longLabel, "day" to detailsLabel,
                                    "month" to stringResource(R.string.calendar_month)).forEach { (surface, text) ->
                                    val chosen = if (surface == "day") dayDetail else !dayDetail && calendarSurface == surface
                                    DropdownMenuItem(text = { Text(text) },
                                        trailingIcon = { if (chosen) Icon(Icons.Default.Check, null) },
                                        modifier = Modifier.testTag("calendar-view-$surface"),
                                        onClick = {
                                            if (surface == "day") {
                                                openDayDetail()
                                            } else {
                                                calendarSurface = surface
                                                dayDetail = false
                                            }
                                            layoutMenuOpen = false
                                        })
                                }
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        if (view != CalendarDisplay.DAY) Box {
                            FilterChip(selected = windowMenuOpen, onClick = {
                                customRangeText = windowDays.toString()
                                windowMenuOpen = true
                            },
                                modifier = Modifier.testTag("calendar-date-range").semantics {
                                    contentDescription = rangeTitle
                                },
                                label = { Text(rangeLabel(windowDays)) },
                                trailingIcon = { Icon(Icons.Default.ArrowDropDown, null) })
                        }
                    }
                    val canUseActions = !workspace.trip.demo && day in workspace.trip.start..workspace.trip.end
                    val scheduleActions: @Composable (Float?, ((Float) -> Unit)?) -> Unit = { scale, changeScale ->
                        CompactScheduleActions(
                            showActions = canUseActions, showItinerary = events.isEmpty(), busy = busy,
                            selectedDay = labels.shortDay(day),
                            startLabel = label("Start itinerary", "התחלת מסלול", "Crear itinerario"),
                            onAsk = { startItinerary = false; showAssistant = true },
                            onReview = { showDayReview = true },
                            onItinerary = { startItinerary = true; showAssistant = true },
                            zoom = scale, onZoom = changeScale,
                        )
                    }
                    if (view != CalendarDisplay.FOUR_DAYS && canUseActions) scheduleActions(null, null)
                    if (view == CalendarDisplay.MONTH && resolvedSurface != "month") {
                        CalendarRangeOverview(
                            gridDays.first(), gridDays.last(), day, trip.start..trip.end, events, stays, labels,
                            multiMonth = resolvedSurface == "long", modifier = Modifier.weight(1f), onPage = { delta -> pageFromSurface(delta) },
                        ) { selectedDate ->
                            day = selectedDate
                            openDayDetail()
                        }
                    } else if (view == CalendarDisplay.MONTH) {
                        CalendarMonthOverview(
                            tripMonthRows(trip.start, trip.end, day, calendarLocale),
                            day,
                            events,
                            stays,
                            labels,
                            Modifier.weight(1f),
                            onPage = { delta -> pageFromSurface(delta) },
                        ) { selectedDate ->
                            day = selectedDate
                            openDayDetail()
                        }
                    } else if (view == CalendarDisplay.WEEK) {
                        key(week.first()) {
                            val revision = snapshot.revision
                            var arrivals by remember(repository, trip.id, week, revision) {
                                mutableStateOf<Map<LocalDate, List<Pair<Event, TravelEndpoint>>>?>(null)
                            }
                            LaunchedEffect(repository, trip.id, week, revision) {
                                arrivals = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                    repository.savedTransitArrivalsByDay(trip.id, week.toSet(), revision)
                                }
                            }
                            CalendarWeekAgenda(week, day, events, calendarLocale, Modifier.weight(1f),
                                arrivals = arrivals, stays = stays, onPage = { delta -> pageWeekFromSurface(delta) }, overnight = workspace.plannedOvernight,
                                revision = revision, onOpenDay = {
                                    day = it
                                    openDayDetail()
                                }, onEvent = { detail = it }, onArrival = { event, displayedDay ->
                                    if (!busy) events.singleOrNull { it == event }?.let { current ->
                                        routeDetailHebrew = false
                                        routeDetailOriginDay = displayedDay
                                        detail = current
                                    }
                                })
                        }
                    } else if (view == CalendarDisplay.DAY) {
                        Column(Modifier.weight(1f).fillMaxWidth().testTag("calendar-day-body")
                            .pageFromCalendarSurface(calendarRtl) { pageFromSurface(it) }
                            .padding(horizontal=10.dp).verticalScroll(rememberScrollState())){
                            Text(labels.longDay(day),fontSize=14.sp,color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(vertical=10.dp))
                            val dayStays = stays.filter { day >= it.checkIn && day < it.checkOut }
                            dayStays.forEach { stay ->
                                ListItem(
                                    headlineContent = { Text(stay.name) },
                                    supportingContent = {
                                        Text(stringResource(R.string.calendar_day_stay_dates,
                                            labels.shortDate(stay.checkIn), labels.shortDate(stay.checkOut)))
                                    },
                                    leadingContent = { Icon(Icons.Default.Hotel, null) },
                                    modifier = Modifier.testTag("calendar-day-stay-${stay.id}"),
                                )
                            }
                            val dayEvents = events.filter { it.date == day }.sortedBy { it.start }
                            dayEvents.forEach { event ->
                                EventCard(event, Modifier.fillMaxWidth().padding(vertical = 4.dp).heightIn(min = 64.dp)) {
                                    detail = event
                                }
                            }
                            workspace.plannedOvernight?.let { occupancy ->
                                events.forEach { event ->
                                    occupancy.continuationOn(event.id, day, snapshot.revision)?.let { segment ->
                                        val last = if (segment.endExclusive.toLocalDate() == day) {
                                            segment.endExclusive.toLocalTime().toString()
                                        } else {
                                            "24:00"
                                        }
                                        TextButton(
                                            enabled = !busy, onClick = { detail = event },
                                            modifier = Modifier.testTag("overnight-continuation-${event.id}"),
                                        ) {
                                            Text(stringResource(overnightContinuationLabel(calendarLocale),
                                                event.title, segment.start.toLocalTime().toString(), last))
                                        }
                                    }
                                }
                            }
                            var arrivals by remember(repository, trip.id, day, snapshot.revision) {
                                mutableStateOf<List<Pair<Event, TravelEndpoint>>?>(null)
                            }
                            LaunchedEffect(repository, trip.id, day, snapshot.revision) {
                                arrivals = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                    repository.savedTransitArrivals(trip.id, day, snapshot.revision)
                                }
                            }
                            val savedArrivals = arrivals
                            if (!savedArrivals.isNullOrEmpty()) {
                                Text(stringResource(R.string.calendar_assistant_route_arrivals),
                                    style = MaterialTheme.typography.titleSmall)
                                savedArrivals.forEach { (event, arrival) ->
                                    TextButton(
                                        enabled = !busy,
                                        modifier = Modifier.testTag("calendar-day-arrival-${event.id}"),
                                        onClick = {
                                            events.singleOrNull { it == event }?.let { current ->
                                                routeDetailHebrew = false
                                                routeDetailOriginDay = day
                                                detail = current
                                            }
                                        },
                                    ) {
                                        Text(stringResource(R.string.calendar_assistant_route_arrival_entry,
                                            event.title, arrival.localTime.toLocalTime().toString(), arrival.zone.id))
                                    }
                                }
                            }
                            if (dayEvents.isEmpty() && savedArrivals?.isEmpty() == true) {
                                Text("No events", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }else{
                        Box(Modifier.weight(1f)){
                            gridState.SaveableStateProvider("four-day-grid") {
                                val revision = snapshot.revision
                                var arrivalCounts by remember(repository, trip.id, visibleDays, revision) {
                                    mutableStateOf<Map<LocalDate, Int>>(emptyMap())
                                }
                                LaunchedEffect(repository, trip.id, visibleDays, revision) {
                                    arrivalCounts = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                        repository.savedTransitArrivalsByDay(trip.id, visibleDays.toSet(), revision)
                                            .mapValues { (_, arrivals) -> arrivals.size }
                                    }
                                }
                                CalendarGrid(gridDays,day,events,stays,trip,{detail=it},{stayDraft=it},
                                    arrivalCounts = arrivalCounts,
                                    onDay={if(it in trip.start..trip.end){day=it;openDayDetail()}},onSlot={d,t->if(d in trip.start..trip.end){day=d;newEvent(d,t)}},
                                    onPage={page(it)},onMove={candidate->
                                        val problem=validate(candidate,events)
                                        if(problem!=null)notice=problem else moveProposal=candidate
                                    },
                                    timingRecords = workspace.eventsWithTimingRecord,
                                    toolbar = scheduleActions,
                                    onResize = { candidate ->
                                        val issue = validate(candidate, events)
                                        if (issue != null) notice = issue
                                        else resizeProposal = snapshot.revision to candidate
                                    })
                            }
                        }
                    }
                }
                1->{
                    Column(Modifier.fillMaxSize().padding(12.dp).verticalScroll(rememberScrollState())){
                        Row(verticalAlignment=Alignment.CenterVertically){Text("Accommodation",fontSize=22.sp,fontWeight=FontWeight.Bold,modifier=Modifier.weight(1f));Button(enabled=!busy,onClick={stayDraft=Stay(name="",checkIn=day,checkOut=day.plusDays(1))}){Text("+ Stay")}}
                        if(stays.isEmpty())Text("No stays yet. Add your hotel or hostel to see it on the calendar.",color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(vertical=12.dp))
                        stays.forEach{stay->
                            ElevatedCard(modifier=Modifier.fillMaxWidth().padding(vertical=5.dp)){
                                Column(Modifier.padding(12.dp)){
                                    Text(stay.name,fontWeight=FontWeight.SemiBold,fontSize=18.sp)
                                    Text(stay.checkIn.toString()+" – "+stay.checkOut)
                                    if(stay.address.isNotBlank())Text(stay.address)
                                    if(stay.reference.isNotBlank())Text("Reservation: "+stay.reference)
                                    Row{
                                        TextButton(onClick={stayDraft=stay},enabled=!busy){Text("Edit")}
                                        TextButton(onClick={stayDelete=stay},enabled=!busy){Text("Delete")}
                                        if(stay.address.isNotBlank())TextButton(onClick={openMap(stay.address)}){Text("Directions")}
                                    }
                                }
                            }
                        }
                    }
                }
                2->{
                    Text("Trip places",fontSize=24.sp,fontWeight=FontWeight.Bold,modifier=Modifier.padding(horizontal=12.dp));Text("Your saved accommodation and activities",color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(horizontal=12.dp))
                    Column(Modifier.verticalScroll(rememberScrollState())){
                        stays.filter{it.address.isNotBlank()}.forEach{stay->ListItem(headlineContent={Text(stay.name)},supportingContent={Text(stay.address)},leadingContent={Icon(Icons.Default.Hotel,null)},trailingContent={IconButton(onClick={openMap(stay.address)}){Icon(Icons.Default.Directions,"Directions")}})}
                        events.sortedWith(compareBy({it.date},{it.start})).filter{it.location.isNotBlank()}.forEach{e->ListItem(headlineContent={Text(e.title)},supportingContent={Text(e.location)},leadingContent={Icon(Icons.Default.LocationOn,null,tint=e.category.tint())},trailingContent={IconButton(onClick={openMap(e.location)}){Icon(Icons.Default.Directions,"Directions")}},modifier=Modifier.clickable{detail=e})}
                        if(stays.none{it.address.isNotBlank()}&&events.none{it.location.isNotBlank()})Text("Add locations to activities or stays to see them here.",color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(12.dp))
                    }
                }
                else->{
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        if(syncCards.isNotEmpty())TextButton(enabled=!busy,onClick={syncPanel=true}){
                            Text(stringResource(R.string.google_foreground_title))
                        }
                        if (!trip.demo) GoogleCalendarConnectEntry(workspace, busy,
                            readDayZones = { dates, revision ->
                                dates.mapNotNull { date ->
                                    repository.confirmedDayZone(trip.id, date, revision)?.let { date to it }
                                }.toMap()
                            },
                            onApply = { approval ->
                                if (!busy && approval.trip == workspace.trip && approval.revision == snapshot.revision) {
                                    model.applyGoogleCalendarInbound(approval) { next ->
                                        repository.persistGoogleCalendarInbound(approval, next)
                                    }
                                }
                            }, readOutboundVisit = repository::readGoogleCalendarOutbound,
                            foreground=foreground.takeIf{foregroundSupported})
                        if (!trip.demo) {
                            OfflineTripWalletEntry(trip.id, calendarLocale)
                            TripIcsExportEntry(trip.id, repository)
                            TripNativeLodgingEntry(ctx,repository,trip.id,!busy,onImported={model.load()})
                            TripChecklistEntry(ctx,repository,trip.id,snapshot.revision,!busy,onChanged={model.load()})
                            TripBudgetEntry(ctx,repository,trip.id,snapshot.revision,!busy,onChanged={model.load()})
                            TripFreshWorkbookEntry(ctx,repository,trip.id,!busy)
                            TripBackupEntry(trip.id, repository, onBackupRestored)
                        }
                        BookingTextPreview(workspace, busy, scrollContent = false) { approval ->
                            model.applyImportedBooking(approval, repository::appendImportedBooking)
                        }
                    }
                }
            }

        }
    }
    if(syncPanel&&syncCards.isNotEmpty())AlertDialog(onDismissRequest={syncPanel=false},
        title={Text(stringResource(R.string.google_foreground_title))},
        text={Column(Modifier.heightIn(max=420.dp).verticalScroll(rememberScrollState())){
            syncCards.forEach{card->GoogleForegroundStatusCard(card.copy(open={
                syncPanel=false
                if(card.provider==GoogleForegroundProvider.CALENDAR)tab=3
                card.open()
            }))}
        }},
        confirmButton={TextButton(onClick={syncPanel=false}){Text(stringResource(android.R.string.ok))}})
    resizeProposal?.let { (revision, event) ->
        val stale = snapshot.revision != revision
        AlertDialog(
            onDismissRequest = { if (!busy) resizeProposal = null },
            title = { Text(stringResource(R.string.calendar_resize_title)) },
            text = {
                if (stale) Text(stringResource(R.string.calendar_resize_stale))
                else Text(stringResource(R.string.calendar_resize_details,
                    event.title, event.date.toString(), event.start.toString(), event.end.toString()))
            },
            confirmButton = {
                TextButton(enabled = !busy && !stale, onClick = {
                    model.applyLocalResize(CalendarChangeSet(revision, upserts = listOf(event))) { next ->
                        repository.persistLocalResize(trip.id, event.id, next)
                    }
                }) { Text(stringResource(R.string.calendar_resize_confirm)) }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { resizeProposal = null }) { Text("Cancel") }
            },
        )
    }
    moveProposal?.let{candidate->
        val revision=remember(candidate){snapshot.revision}
        AlertDialog(onDismissRequest={moveProposal=null},title={Text("Move event?")},text={Text(candidate.title+"\n"+candidate.date+" · "+candidate.start)},confirmButton={TextButton(onClick={commitManualEdit(revision, candidate, CalendarAction.MOVE)}){Text("Move")}},dismissButton={TextButton(onClick={moveProposal=null}){Text("Cancel")}})
    }
    detail?.let{e->
        if (routeDetailHebrew == null && workspace.plannedOvernight?.markedEvents?.containsKey(e.id) == true) {
            PlannedOvernightReviewDialog(repository, trip.id, e, snapshot.revision, calendarLocale,
                busy, { model.applyOvernightTiming(it, repository) }, ::closeDetail)
        } else ModalBottomSheet(onDismissRequest=::closeDetail){
            Column(Modifier.fillMaxWidth().padding(20.dp).navigationBarsPadding()){
                Text(eventCategoryLabel(e.category),color=e.category.tint());Text(e.title,fontSize=26.sp,fontWeight=FontWeight.Bold)
                val hasTimingRecord = e.id in workspace.eventsWithTimingRecord
                val canRecordCompletion = routeDetailHebrew == null && !workspace.trip.demo &&
                    !hasTimingRecord && canRecordEventCompletion(e)
                if (!hasTimingRecord) {
                    if (canRecordCompletion) Text(eventCompletionText(CompletionLabel.CURRENT, e.date, e.start,
                        e.end ?: eventCompletionText(CompletionLabel.CURRENT_UNKNOWN)))
                    else Text(labels.fullDate(e.date) + " · " + e.start + " – " + (e.end ?: stringResource(R.string.trip_calendar_unknown_end)))
                }
                if (e.location.isNotBlank()) Text(e.location)
                if (hasTimingRecord) {
                    var timing by remember(repository, trip.id, e, snapshot.revision) { mutableStateOf<TravelInterval?>(null) }
                    var checked by remember(repository, trip.id, e, snapshot.revision) { mutableStateOf(false) }
                    LaunchedEffect(repository, trip.id, e, snapshot.revision) {
                        timing = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            repository.savedTravelTiming(trip.id, e, snapshot.revision)
                        }
                        checked = true
                    }
                    if (timing == null) {
                        val hebrew = routeDetailHebrew == true
                        val message = when {
                            !checked && hebrew -> R.string.calendar_travel_timing_checking_hebrew
                            !checked -> R.string.calendar_travel_timing_checking
                            hebrew -> R.string.calendar_travel_timing_unverified_hebrew
                            else -> R.string.calendar_travel_timing_unverified
                        }
                        Text(stringResource(message), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    timing?.let { interval ->
                        Text(stringResource(R.string.calendar_assistant_route_departure_timing,
                            interval.start.localTime.toString(), interval.start.zone.id, interval.start.offset.id))
                        Text(stringResource(R.string.calendar_assistant_route_arrival_timing,
                            interval.end.localTime.toString(), interval.end.zone.id, interval.end.offset.id))
                        val arrivalDay = interval.end.localTime.toLocalDate()
                        val routeHebrew = routeDetailHebrew
                        val openDeparture = routeDetailOriginDay == arrivalDay
                        val destination = if (openDeparture) e.date else arrivalDay
                        if (routeHebrew != null && arrivalDay > e.date &&
                            destination in workspace.trip.start..workspace.trip.end
                        ) {
                            val actionTag = if (openDeparture) "open-route-departure-day" else "open-route-arrival-day"
                            val actionLabel = when {
                                openDeparture && routeHebrew -> R.string.calendar_assistant_route_open_departure_day_hebrew
                                openDeparture -> R.string.calendar_assistant_route_open_departure_day
                                routeHebrew -> R.string.calendar_assistant_route_open_arrival_day_hebrew
                                else -> R.string.calendar_assistant_route_open_arrival_day
                            }
                            TextButton(enabled = !busy, modifier = Modifier.testTag(actionTag),
                                onClick = {
                                    day = destination
                                    openDayDetail()
                                    showAssistant = false
                                    closeDetail()
                                },
                            ) { Text(stringResource(actionLabel)) }
                        }
                    }
                }
                if(BuildConfig.GOOGLE_CALENDAR_PREVIEW_ENABLED&&routeDetailHebrew==null&&!hasTimingRecord&&!busy){
                    val timingFailure=stringResource(R.string.native_calendar_timing_stale)
                    NativePlanTimingEntry(repository,trip.id,e,snapshot.revision){approval,startOffset,endOffset->
                        model.confirmPlannerZone(e.date,approval.revision,timingFailure){
                            repository.saveNativePlanTiming(approval,startOffset,endOffset)
                        }
                    }
                }
                if (canRecordCompletion) {
                    EventCompletionEntry(repository, trip.id, e, snapshot.revision)
                }
                if(e.locked)Text(stringResource(R.string.trip_calendar_locked),color=MaterialTheme.colorScheme.onSurfaceVariant)
                val paired = e.id in reviewedParisWalkPairIds(e.date)
                if ((paired || isNantesReviewedEvent(e.id) || reviewedVenueForEventId(e.id)?.eventId(e.date) == e.id) && e.notes.isNotBlank()) {
                    Text(stringResource(R.string.itinerary_saved_visit_source_heading), fontWeight = FontWeight.SemiBold)
                    Text(e.notes, Modifier.heightIn(max = 160.dp).verticalScroll(rememberScrollState()))
                }
                val fromRoute = routeDetailHebrew
                if (fromRoute != null) {
                    TextButton(onClick = ::closeDetail,
                        modifier = Modifier.testTag(if (showAssistant) "return-to-saved-route" else "close-day-arrival"),
                    ) {
                        val label = when {
                            !showAssistant -> R.string.calendar_assistant_close
                            fromRoute -> R.string.calendar_assistant_route_return_hebrew
                            else -> R.string.calendar_assistant_route_return
                        }
                        Text(stringResource(label))
                    }
                }
                if (fromRoute != null) {
                    // Route detail is read-only; ordinary calendar detail still exposes actions.
                } else if (paired) {
                    Text(stringResource(R.string.itinerary_walk_saved_group))
                    OutlinedButton(enabled = !busy, onClick = { detail = null; sheet = "DeleteWalk:${e.date}" }) {
                        Text(stringResource(R.string.itinerary_walk_remove_open))
                    }
                } else if (isNantesReviewedEvent(e.id)) {
                    OutlinedButton(onClick = { detail = null; sheet = "Delete:" + e.id }) { Text("Delete") }
                } else Row {
                    if (!e.locked) {
                        Button(onClick = {
                            detail = null
                            manualNewEditor=null
                            if (reviewedVenueForEventId(e.id) != null) reviewedVisitEdit = e else edit = e
                        }, modifier = Modifier.testTag("calendar-event-edit")) { Text("Edit") }
                        Spacer(Modifier.width(8.dp))
                    }
                    OutlinedButton(onClick = { detail = null; sheet = "Delete:" + e.id }) { Text("Delete") }
                }
            }
        }
    }
    reviewedVisitEdit?.let { event ->
        val revision = remember(event.id) { snapshot.revision }
        ReviewedVisitTimeEditor(event, busy, onClose = { reviewedVisitEdit = null }) { start, end ->
            model.applyReviewedGardenEdit(event.date, revision, start, end) { first, last ->
                repository.editReviewedGardenVisit(trip.id, event.id, revision, event.date, first, last)
            }
        }
    }
    edit?.let{e->
        val revision=remember(e.id){snapshot.revision}
        EventEditor(e,events,workspace.trip.start..workspace.trip.end,onClose={edit=null;manualNewEditor=null},onSave={changed->
        if(e.locked&&changed!=e){edit=null;manualNewEditor=null;detail=null;notice="Protected event: changes not applied."}
        else commitManualEdit(revision, changed, CalendarAction.EDIT)
    })}
    if(sheet.isNotEmpty()){
        val revision=remember(sheet){snapshot.revision}
        ModalBottomSheet(onDismissRequest={sheet=""}){
            Column(Modifier.fillMaxWidth().padding(20.dp).navigationBarsPadding()){
                when{
                    sheet.startsWith("DeleteWalk:") -> {
                        val savedDay = LocalDate.parse(sheet.substringAfter(":"))
                        Text(stringResource(R.string.itinerary_walk_remove_title), fontSize = 22.sp)
                        Text(stringResource(R.string.itinerary_walk_remove_details))
                        Button(enabled = !busy, onClick = {
                            model.removeReviewedWalkPair(savedDay, revision) {
                                repository.removeReviewedParisWalkPair(trip.id, savedDay, revision)
                            }
                        }) { Text(stringResource(R.string.itinerary_walk_remove_confirm)) }
                    }
                    sheet.startsWith("Delete:")->{val id=sheet.substringAfter(":");Text("Delete calendar event?",fontSize=22.sp);Text("This does not cancel any external reservation.");if(events.any{it.id==id&&it.locked})Text("This event is protected. Confirm to remove it from your local calendar.");Button(onClick={commit(CalendarChangeSet(revision,deletes=setOf(id),authorizedProtectedIds=setOf(id)),CalendarAction.DELETE)}){Text("Confirm deletion")}}
                    sheet.startsWith("History:")->{val isUndo=sheet.endsWith("undo");Text(if(isUndo)"Undo last change?" else "Redo last change?",fontSize=22.sp);Text("This may restore or remove previously changed protected events. No external reservations are changed.");Button(onClick={model.history(revision,isUndo)}){Text(if(isUndo)"Undo" else "Redo")}}
                    else->Text("Calendar action")
                }
                TextButton(onClick={sheet=""}){Text("Close")}
            }
        }
    }
    stayDraft?.let{stay->StayEditor(stay,trip,stays,busy,onDismiss={if(!busy)stayDraft=null},onSave={model.saveStay(it)})}
    stayDelete?.let{stay->AlertDialog(onDismissRequest={if(!busy)stayDelete=null},title={Text("Remove "+stay.name+"?")},text={Text("Only the local stay is removed. Your reservation is not cancelled.")},confirmButton={TextButton(enabled=!busy,onClick={
        model.deleteStay(stay.id)
    }){Text("Remove")}},dismissButton={TextButton(enabled=!busy,onClick={stayDelete=null}){Text("Cancel")}})}

}
@Composable internal fun EventCard(e:Event,modifier:Modifier,onClick:()->Unit){
    val c=e.category.tint()
    Box(modifier.background(c.copy(alpha=.23f),RoundedCornerShape(7.dp)).border(1.dp,c.copy(alpha=.65f),RoundedCornerShape(7.dp)).clickable(onClick=onClick).padding(5.dp)){
        Column{Text(e.start.toString()+(e.end?.let{"–"+it}.orEmpty()),fontSize=10.sp,color=MaterialTheme.colorScheme.onSurface,maxLines=1);Text(e.title,fontSize=12.sp,fontWeight=FontWeight.SemiBold,maxLines=3);if(e.location.isNotBlank())Text(e.location,color=MaterialTheme.colorScheme.onSurface,fontSize=10.sp,maxLines=1)}
    }
}
@Composable
private fun CalendarDateJump(
    start: LocalDate, end: LocalDate, selected: LocalDate,
    onDismiss: () -> Unit, onSelect: (LocalDate) -> Unit,
) {
    val count = (end.toEpochDay() - start.toEpochDay() + 1L).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
    val initial = (selected.toEpochDay() - start.toEpochDay()).coerceIn(0L, count - 1L).toInt()
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = initial)
    val labels = rememberCalendarDisplayDates()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.calendar_jump_to_date)) },
        text = {
            LazyColumn(Modifier.heightIn(max = 320.dp).testTag("calendar-date-options"), state = listState) {
                items(count) { index ->
                    val date = start.plusDays(index.toLong())
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .testTag("calendar-date-option-$date")
                            .selectable(selected = date == selected, role = Role.RadioButton) { onSelect(date) }
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(labels.fullDate(date))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}

@Composable
private fun CalendarHourJump(currentHour: Int, onDismiss: () -> Unit, onSelect: (Int) -> Unit) {
    val list = rememberLazyListState(initialFirstVisibleItemIndex = currentHour)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.calendar_jump_to_hour)) },
        text = {
            LazyColumn(Modifier.heightIn(max = 320.dp).testTag("calendar-hour-options"), state = list) {
                items(24) { hour ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .testTag("calendar-hour-option-$hour")
                            .selectable(selected = hour == currentHour, role = Role.RadioButton) { onSelect(hour) }
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("%02d:00".format(hour))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CompactScheduleActions(
    showActions: Boolean, showItinerary: Boolean, busy: Boolean, selectedDay: String,
    startLabel: String, onAsk: () -> Unit, onReview: () -> Unit, onItinerary: () -> Unit,
    zoom: Float?, onZoom: ((Float) -> Unit)?,
) {
    val ask: @Composable (Modifier) -> Unit = { modifier ->
        Button(onClick = onAsk, enabled = !busy, modifier = modifier.testTag("calendar-assistant-open")) {
            Icon(Icons.Default.AutoAwesome, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.calendar_assistant_open), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    val review: @Composable (Modifier) -> Unit = { modifier ->
        TextButton(onClick = onReview, enabled = !busy,
            modifier = modifier.testTag("calendar-review-selected-day")) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.itinerary_preview_open), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(selectedDay, style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
    val itinerary: @Composable (Modifier) -> Unit = { modifier ->
        TextButton(onClick = onItinerary, enabled = !busy,
            modifier = modifier.testTag("start-trip-itinerary")) {
            Text(startLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    val zoomActions: @Composable () -> Unit = {
        if (zoom != null && onZoom != null) CalendarZoomControls(zoom, modifier = Modifier, onZoom = onZoom)
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 8.dp).testTag("calendar-compact-actions")) {
        if (maxWidth >= 600.dp) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (showActions) {
                    ask(Modifier)
                    review(Modifier)
                    if (showItinerary) itinerary(Modifier)
                }
                zoomActions()
            }
        } else {
            Column(Modifier.fillMaxWidth()) {
                if (showActions) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    ask(Modifier.weight(1f))
                    review(Modifier.weight(1f))
                }
                if ((showActions && showItinerary) || zoom != null) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.End) {
                        if (showActions && showItinerary) itinerary(Modifier.weight(1f))
                        zoomActions()
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
/**
 * Rendering-only adjacent page shown while the proven swipe offset moves the current
 * grid. Fully inert: no gesture detectors, no clickable/scrollable children, no
 * SideEffect writes, semantics cleared. The offset is read only inside the
 * graphicsLayer lambda, so drag frames do not recompose this content.
 */
@Composable private fun CalendarAdjacentPreview(
    days: List<LocalDate>, events: List<Event>, stays: List<Stay>, trip: Trip,
    direction: Int, widthPx: Float, railDp: Float, colWidthDp: Float,
    hourHeightDp: Float, hours: Int, firstHour: Int,
    arrivalCounts: Map<LocalDate, Int>, scrollPx: () -> Int, selectedDay: LocalDate,
    weekday: (LocalDate) -> String, dayNumber: (LocalDate) -> String
) {
    val scheme = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxSize().clearAndSetSemantics {}
            .graphicsLayer { translationX = calendarSwipeOffsetXPx() + direction * widthPx }
            .background(scheme.background)
    ) {
        Row(Modifier.fillMaxWidth().height(44.dp)) {
            Spacer(Modifier.width(railDp.dp))
            days.forEach { d ->
                Column(
                    Modifier.width(colWidthDp.dp).fillMaxHeight().background(when { d == selectedDay -> scheme.primaryContainer; d !in trip.start..trip.end -> scheme.surfaceVariant.copy(alpha = 0.45f); else -> scheme.background }),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(weekday(d), fontSize = 11.sp, color = scheme.onSurfaceVariant)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(dayNumber(d), fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                        val arrivals = arrivalCounts[d] ?: 0
                        if (arrivals > 0) Text(" ✈$arrivals", fontSize = 10.sp, color = scheme.onSurfaceVariant)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().height(30.dp)) {
            Spacer(Modifier.width(railDp.dp))
            days.forEach { d ->
                Box(Modifier.width(colWidthDp.dp).fillMaxHeight().padding(2.dp)) {
                    val stay = stays.firstOrNull { !d.isBefore(it.checkIn) && d.isBefore(it.checkOut) }
                    if (stay != null) Box(
                        Modifier.fillMaxSize().background(scheme.secondaryContainer, RoundedCornerShape(6.dp))
                            .padding(horizontal = 4.dp), contentAlignment = Alignment.CenterStart
                    ) { Text(stay.name, fontSize = 9.sp, maxLines = 1, color = scheme.onSecondaryContainer) }
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(scheme.outlineVariant))
        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
            Row(
                Modifier.fillMaxWidth().height((hourHeightDp * hours).dp)
                    .graphicsLayer { translationY = -scrollPx().toFloat() }
            ) {
                Column(Modifier.width(railDp.dp)) {
                    repeat(hours) { h ->
                        Box(Modifier.fillMaxWidth().height(hourHeightDp.dp)) {
                            Text(
                                "%02d:00".format(firstHour + h), fontSize = 10.sp,
                                color = scheme.onSurfaceVariant,
                                modifier = Modifier.align(Alignment.TopEnd).padding(end = 4.dp)
                            )
                        }
                    }
                }
                days.forEach { d ->
                    Box(Modifier.width(colWidthDp.dp).fillMaxHeight()) {
                        Column(Modifier.fillMaxSize()) {
                            repeat(hours) {
                                Box(Modifier.fillMaxWidth().height(hourHeightDp.dp)) {
                                    Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(1.dp).background(scheme.outlineVariant))
                                }
                            }
                        }
                        Box(Modifier.align(Alignment.TopStart).width(1.dp).fillMaxHeight().background(scheme.outlineVariant))
                        events.filter { it.date == d && it.date in trip.start..trip.end }.forEach { e ->
                            val top = ((e.start.minutes() - firstHour * 60) / 60f * hourHeightDp).coerceAtLeast(0f)
                            val dur = ((e.end?.minutes() ?: (e.start.minutes() + 60)) - e.start.minutes()).coerceAtLeast(30)
                            val cardH = (dur / 60f * hourHeightDp).coerceAtLeast(24f)
                            val tint = e.category.tint()
                            Box(
                                Modifier.offset(y = top.dp).padding(horizontal = 2.dp)
                                    .width((colWidthDp - 4f).dp).height(cardH.dp)
                                    .background(tint.copy(alpha = .28f), RoundedCornerShape(6.dp))
                                    .border(1.dp, tint, RoundedCornerShape(6.dp)).padding(4.dp)
                            ) {
                                Text(e.title, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, maxLines = 2)
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)@Composable private fun CalendarGrid(days:List<LocalDate>,selectedDay:LocalDate,events:List<Event>,stays:List<Stay>,trip:Trip,onEvent:(Event)->Unit,onStay:(Stay)->Unit,onDay:(LocalDate)->Unit,onSlot:(LocalDate,LocalTime)->Unit,onPage:(Long)->Unit,onMove:(Event)->Unit,
    timingRecords: Set<String>, arrivalCounts: Map<LocalDate, Int>, onResize: (Event) -> Unit,
    toolbar: @Composable (Float?, ((Float) -> Unit)?) -> Unit,
){
    val density=LocalDensity.current
    val labels = rememberCalendarDisplayDates()
    var zoom by rememberSaveable { mutableFloatStateOf(CALENDAR_ZOOM_DEFAULT) }
    val shown=events.filter{it.date in days && it.date in trip.start..trip.end}
    val firstHour=0
    val lastHour=24
    val hours=lastHour-firstHour
    val initialHour=minOf(10,shown.minOfOrNull{it.start.hour}?:10)
    val rail=36.dp
    val currentPage by rememberUpdatedState(onPage)
    val rtl = false // day columns run left-to-right in both locales
    val currentMove by rememberUpdatedState(onMove)
    val currentResize by rememberUpdatedState(onResize)
    BoxWithConstraints(Modifier.fillMaxSize()){
        val colWidth = with(density) {
            // Round down per column so the complete selected range fits the physical viewport.
            kotlin.math.floor((maxWidth - rail).toPx().coerceAtLeast(0f) / days.size.coerceAtLeast(1)).toDp()
        }
        val hourHeight=((maxHeight-80.dp)/12).coerceIn(40.dp,64.dp)*zoom
        val hourPx=with(density){hourHeight.toPx()}
        // Initial focus is separate from the full scroll range; user scroll is retained.
        val scroll=rememberScrollState(initial=(hourPx*initialHour).roundToInt())
        val scope = rememberCoroutineScope()
        var pendingZoomAnchor by remember { mutableStateOf<CalendarZoomAnchor?>(null) }
        val updateZoom: (Float, Float) -> Unit = { next, focalY ->
            if (next != zoom) {
                pendingZoomAnchor = pendingZoomAnchor
                    ?: CalendarZoomAnchor.capture(scroll.value, focalY, hourPx)
                zoom = next
            }
        }
        val applyPinchZoom by rememberUpdatedState<(Float, Float) -> Unit> { factor, focalY ->
            updateZoom(scaleCalendarZoom(zoom, factor), focalY)
        }
        LaunchedEffect(zoom, hourPx) {
            val anchor = pendingZoomAnchor ?: return@LaunchedEffect
            // Let the resized content establish its new scroll range before restoring the hour.
            withFrameNanos { }
            scroll.scrollTo(anchor.offsetAt(hourPx))
            pendingZoomAnchor = null
        }
        var hourJumpOpen by remember { mutableStateOf(false) }
        if (hourJumpOpen) {
            val currentHour = (scroll.value / hourPx).toInt().coerceIn(firstHour, lastHour - 1)
            CalendarHourJump(currentHour, { hourJumpOpen = false }) { hour ->
                hourJumpOpen = false
                scope.launch { scroll.scrollTo(calendarZoomAnchorOffset(hour.toFloat(), hourPx)) }
            }
        }
        val colPx=with(density){colWidth.toPx()}
        var dragPreview by remember(trip.id, days, hourPx, colPx) { mutableStateOf<Event?>(null) }
        Column(Modifier.fillMaxSize()){
            toolbar(zoom) { updateZoom(it, 0f) }
                        val canPage = remember(days, trip) { { direction: Long -> days.map { it.plusDays(direction * days.size) }.any { it in trip.start..trip.end } } }
            Box(Modifier.weight(1f).clipToBounds()) {
                val previewWidthPx = with(density) { (rail + colWidth * days.size).toPx() }
                listOf(-1, 1).forEach { direction ->
                    val neighborDays = days.map { it.plusDays((direction * days.size).toLong()) }
                    run {
                        CalendarAdjacentPreview(
                            days = neighborDays, events = events, stays = stays, trip = trip,
                            direction = if (rtl) -direction else direction, widthPx = previewWidthPx,
                            railDp = rail.value, colWidthDp = colWidth.value,
                            hourHeightDp = hourHeight.value, hours = hours, firstHour = firstHour,
                            arrivalCounts = arrivalCounts, scrollPx = { scroll.value }, selectedDay = selectedDay,
                            weekday = { labels.weekday(it) }, dayNumber = { labels.dayNumber(it) }
                        )
                    }
                }
                Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().height(44.dp)
                .testTag("calendar-grid-dates").pageFromCalendarSurface(rtl, canPage) { currentPage(it) }.background(MaterialTheme.colorScheme.background),
                verticalAlignment=Alignment.CenterVertically){
                val jumpLabel = stringResource(R.string.calendar_jump_to_hour)
                Box(
                    Modifier.width(rail).fillMaxHeight().testTag("calendar-hour-jump")
                        .clickable(role = Role.Button, onClickLabel = jumpLabel) { hourJumpOpen = true },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Default.Schedule, contentDescription = jumpLabel, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                }
                days.forEach{d->
                    val withinTrip = d in trip.start..trip.end
                    val selected = withinTrip && d == selectedDay
                    val fullDate = labels.fullDate(d)
                    val count = arrivalCounts[d] ?: 0
                    val description = when {
                        !withinTrip -> stringResource(R.string.calendar_outside_trip, fullDate)
                        count > 0 -> stringResource(R.string.calendar_grid_date_arrivals, fullDate, count)
                        else -> fullDate
                    }
                    Column(
                        Modifier.width(colWidth).fillMaxHeight()
                            .padding(horizontal = 3.dp, vertical = 2.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                            .selectable(selected, enabled = withinTrip, role = Role.Tab, onClick = { onDay(d) })
                            .semantics { contentDescription = description }
                            .testTag("calendar-grid-date-$d"),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(labels.weekday(d), color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 10.sp, lineHeight = 12.sp)
                        val dayColor = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                            else if (!withinTrip) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onBackground
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(labels.dayNumber(d), color = dayColor,
                                fontWeight = FontWeight.SemiBold, fontSize = 18.sp, lineHeight = 20.sp)
                            if (count > 0) {
                                Icon(Icons.Default.Train, contentDescription = null,
                                    modifier = Modifier.size(13.dp).testTag("calendar-grid-arrival-$d"), tint = dayColor)
                            }
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().height(30.dp)
                .testTag("calendar-grid-stays").pageFromCalendarSurface(rtl, canPage) { currentPage(it) }.background(MaterialTheme.colorScheme.background),
                verticalAlignment=Alignment.CenterVertically){
                Box(Modifier.width(rail),contentAlignment=Alignment.Center){Icon(Icons.Default.Hotel,stringResource(R.string.calendar_stays_label),Modifier.size(15.dp),tint=MaterialTheme.colorScheme.onSurfaceVariant)}
                var i=0
                while(i<days.size){
                    val d=days[i]
                    val stay=stays.firstOrNull{d in trip.start..trip.end && d>=it.checkIn&&d<it.checkOut}
                    var span=1
                    if(stay!=null)while(i+span<days.size && days[i+span] in trip.start..trip.end &&
                        days[i+span]>=stay.checkIn&&days[i+span]<stay.checkOut)span++
                    val label=stay
                    Box(Modifier.width(colWidth*span).fillMaxHeight().padding(horizontal=1.dp,vertical=2.dp)){
                        if(label!=null)Box(Modifier.fillMaxSize().clip(RoundedCornerShape(5.dp)).background(MaterialTheme.colorScheme.primaryContainer).clickable{onStay(label)}.padding(horizontal=4.dp),contentAlignment=Alignment.Center){
                            Text(label.name,fontSize=10.sp,lineHeight=12.sp,fontWeight=FontWeight.SemiBold,color=MaterialTheme.colorScheme.onPrimaryContainer,maxLines=1,overflow=TextOverflow.Ellipsis)
                        }
                    }
                    i+=span
                }
            }
            HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant)
            Row(Modifier.weight(1f).fillMaxWidth().testTag("calendar-grid-body").pointerInput(Unit){
                awaitEachGesture{
                    awaitFirstDown(requireUnconsumed=false)
                    var focalY: Float? = null
                    do{
                        val event=awaitPointerEvent()
                        if(event.changes.count{it.pressed}>=2){
                            val centroid = event.calculateCentroid()
                            if (centroid != Offset.Unspecified) {
                                val anchor = focalY ?: centroid.y.coerceIn(0f, size.height.toFloat())
                                focalY = anchor
                                applyPinchZoom(event.calculateZoom(), anchor)
                            }
                            event.changes.forEach{if(it.pressed)it.consume()}
                        } else {
                            focalY = null
                        }
                    }while(event.changes.any{it.pressed})
                }
            }.pageFromCalendarSurface(rtl, canPage) { currentPage(it) }.background(MaterialTheme.colorScheme.background).verticalScroll(scroll)){
                Box(Modifier.width(rail).height(hourHeight*hours)){
                    (firstHour until lastHour).forEach{hr->Text("%02d:00".format(hr),fontSize=9.sp,lineHeight=11.sp,color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.offset(y=hourHeight*(hr-firstHour)).padding(top=2.dp,end=4.dp).align(Alignment.TopEnd))}
                }
                days.forEachIndexed{dayIndex,d->
                    val withinTrip = d in trip.start..trip.end
                    Box(Modifier.width(colWidth).height(hourHeight*hours)
                        .border(.5.dp,MaterialTheme.colorScheme.outlineVariant)){
                        Column {
                            repeat(hours*2){slot->
                                val t=LocalTime.of(firstHour+slot/2,(slot%2)*30)
                                val slotLabel = stringResource(R.string.calendar_slot_add_event, labels.fullDate(d), t.toString())
                                val slotAction = if (withinTrip) Modifier.clickable{onSlot(d,t)}
                                    .testTag("calendar-grid-slot-$d-$t")
                                    .semantics{contentDescription=slotLabel} else Modifier
                                Box(Modifier.fillMaxWidth().height(hourHeight/2).then(slotAction)){
                                    HorizontalDivider(color=if(slot%2==0)MaterialTheme.colorScheme.outlineVariant else MaterialTheme.colorScheme.outlineVariant.copy(alpha=.35f),thickness=.5.dp)
                                }
                            }
                        }
                        shown.filter{it.date==d}.forEach{e->
                            val start=e.start.minutes()
                            val end=e.end?.minutes()?:minOf(start+30,1440)
                            if(end>start){
                                val cardHeight=hourHeight*((end-start)/60f)
                                val short=cardHeight<42.dp
                                val c=e.category.tint()
                                var dragging by remember(e.id) { mutableStateOf(false) }
                                val dragModifier = if (e.locked || isReviewedParisWalkPairEvent(e.id) ||
                                    isNantesReviewedEvent(e.id) || reviewedVenueForEventId(e.id) != null
                                ) Modifier else Modifier.pointerInput(e, days, hourPx, colPx) {
                                    var dx = 0f
                                    var dy = 0f
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = {
                                            dx = 0f
                                            dy = 0f
                                            dragging = true
                                            dragPreview = snappedCalendarDrag(e, days, dayIndex, dx, dy, colPx, hourPx)
                                                ?.takeIf { it.date in trip.start..trip.end }
                                        },
                                        onDragCancel = {
                                            dragPreview = null
                                            dragging = false
                                        },
                                        onDragEnd = {
                                            val candidate = snappedCalendarDrag(e, days, dayIndex, dx, dy, colPx, hourPx)
                                                ?.takeIf { it.date in trip.start..trip.end }
                                            dragPreview = null
                                            dragging = false
                                            if (candidate != null && candidate != e) currentMove(candidate)
                                        },
                                    ) { change, amount ->
                                        change.consume()
                                        dx += amount.x
                                        dy += amount.y
                                        dragPreview = snappedCalendarDrag(e, days, dayIndex, dx, dy, colPx, hourPx)
                                                ?.takeIf { it.date in trip.start..trip.end }
                                    }
                                }
                                Box(Modifier.offset(y=hourHeight*((start-firstHour*60)/60f)).padding(horizontal=1.dp).width(colWidth-2.dp).height(cardHeight).then(dragModifier).clip(RoundedCornerShape(5.dp)).background(c.copy(alpha=if(dragging).40f else .25f)).border(.8.dp,c.copy(alpha=.75f),RoundedCornerShape(5.dp)).clickable{onEvent(e)}.padding(horizontal=4.dp,vertical=if(short)1.dp else 4.dp)){
                                    Column{
                                        Text(e.title,fontSize=if(short)10.sp else 11.sp,lineHeight=if(short)11.sp else 13.sp,fontWeight=FontWeight.SemiBold,maxLines=if(short)1 else 3,overflow=TextOverflow.Ellipsis,color=MaterialTheme.colorScheme.onSurface)
                                        if(!short)Text(e.start.toString()+(e.end?.let{"–"+it}.orEmpty()),fontSize=9.sp,lineHeight=11.sp,color=MaterialTheme.colorScheme.onSurface,maxLines=1,overflow=TextOverflow.Ellipsis)
                                        if(cardHeight>90.dp&&e.location.isNotBlank())Text(e.location,fontSize=10.sp,lineHeight=12.sp,color=MaterialTheme.colorScheme.onSurface,maxLines=3,overflow=TextOverflow.Ellipsis,modifier=Modifier.padding(top=3.dp))
                                    }
                                    if (!trip.demo && cardHeight >= 32.dp &&
                                        canResizeLocalCalendarEvent(e, e.id in timingRecords)
                                    ) {
                                        val resizeLabel = stringResource(R.string.calendar_resize_handle, e.title)
                                        Box(
                                            Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(14.dp)
                                                .testTag("calendar-resize-${e.id}")
                                                .semantics { contentDescription = resizeLabel }
                                                .pointerInput(e, hourPx) {
                                                    var dy = 0f
                                                    detectVerticalDragGestures(
                                                        onDragStart = { dy = 0f },
                                                        onDragCancel = { dy = 0f },
                                                        onDragEnd = {
                                                            snappedCalendarResizeEnd(e, dy / hourPx * 60f)?.let {
                                                                currentResize(e.copy(end = it))
                                                            }
                                                            dy = 0f
                                                        },
                                                        onVerticalDrag = { change, amount -> change.consume(); dy += amount },
                                                    )
                                                },
                                            contentAlignment = Alignment.BottomCenter,
                                        ) {
                                            Box(Modifier.width(20.dp).height(3.dp).background(c, RoundedCornerShape(2.dp)))
                                        }
                                    }
                                }
                            }
                        }
                        dragPreview?.takeIf { it.date == d }?.let { candidate ->
                            val offset = candidate.start.minutes() - firstHour * 60
                            val duration = (candidate.end?.minutes() ?: minOf(candidate.start.minutes() + 30, 1440)) -
                                candidate.start.minutes()
                            Box(
                                Modifier.offset(y = hourHeight * (offset / 60f))
                                    .fillMaxWidth().height(hourHeight * (duration / 60f)).zIndex(1f)
                                    .padding(horizontal = 1.dp)
                                    .background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(5.dp))
                                    .border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(5.dp)),
                            )
                        }
                    }
                }
            }
        }
        }}
        dragPreview?.let { candidate ->
            Box(
                Modifier.align(Alignment.BottomCenter).padding(8.dp).testTag("calendar-drag-preview")
                    .background(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.shapes.medium),
            ) {
                Text(
                    if (candidate.end == null) stringResource(R.string.calendar_drag_preview_start,
                        candidate.date.toString(), candidate.start.toString())
                    else stringResource(R.string.calendar_drag_preview_range,
                        candidate.date.toString(), candidate.start.toString(), candidate.end.toString()),
                    Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun EventEditor(
    e: Event, events: List<Event>, allowedDates: ClosedRange<LocalDate>,
    onClose: () -> Unit, onSave: (Event) -> Unit,
) {
    val editorFocus = LocalFocusManager.current
    val editorKeyboard = LocalSoftwareKeyboardController.current
    var title by remember(e.id){mutableStateOf(e.title)}
    var date by remember(e.id){mutableStateOf(e.date.toString())}
    var start by remember(e.id){mutableStateOf(e.start.toString())}
    var end by remember(e.id){mutableStateOf(e.end?.toString().orEmpty())}
    var category by remember(e.id){mutableStateOf(e.category)}
    var location by remember(e.id){mutableStateOf(e.location)}
    var notes by remember(e.id){mutableStateOf(e.notes)}
    var error by remember(e.id){mutableStateOf("")}
    var picker by remember(e.id) { mutableStateOf<EventPickerField?>(null) }
    val dateLabel = stringResource(R.string.event_picker_date)
    val startLabel = stringResource(R.string.event_picker_start)
    val endLabel = stringResource(R.string.event_picker_end)
    val draft=runCatching{e.copy(title=title,date=LocalDate.parse(date),start=LocalTime.parse(start),end=end.takeIf{it.isNotBlank()}?.let{LocalTime.parse(it)},category=category,location=location,notes=notes)}.getOrNull()
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().imePadding()
                .verticalScroll(rememberScrollState()).padding(16.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.trip_calendar_event_editor), fontSize = 24.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(onClick = onClose) { Text(stringResource(android.R.string.cancel)) }
            }
            OutlinedTextField(
                title, { title = it }, label = { Text(stringResource(R.string.trip_calendar_event_title)) }, singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { editorFocus.clearFocus(); editorKeyboard?.hide() }),
                modifier = Modifier.fillMaxWidth().testTag("event-edit-title"),
            )
            OutlinedTextField(
                date, { date = it }, label = { Text(stringResource(R.string.trip_calendar_event_date)) },
                modifier = Modifier.fillMaxWidth().testTag("event-edit-date"),
                trailingIcon = {
                    IconButton(onClick = { picker = EventPickerField.DATE }, enabled = !e.locked,
                        modifier = Modifier.testTag("event-picker-open-date")) {
                        Icon(Icons.Default.DateRange, dateLabel)
                    }
                },
            )
            Row {
                OutlinedTextField(
                    start, { start = it }, label = { Text(stringResource(R.string.trip_calendar_event_start)) },
                    modifier = Modifier.weight(1f).testTag("event-edit-start"),
                    trailingIcon = {
                        IconButton(onClick = { picker = EventPickerField.START }, enabled = !e.locked,
                            modifier = Modifier.testTag("event-picker-open-start")) {
                            Icon(Icons.Default.Schedule, startLabel)
                        }
                    },
                )
                Spacer(Modifier.width(8.dp))
                OutlinedTextField(
                    end, { end = it }, label = { Text(stringResource(R.string.trip_calendar_event_end)) },
                    modifier = Modifier.weight(1f).testTag("event-edit-end"),
                    trailingIcon = {
                        IconButton(onClick = { picker = EventPickerField.END }, enabled = !e.locked,
                            modifier = Modifier.testTag("event-picker-open-end")) {
                            Icon(Icons.Default.Schedule, endLabel)
                        }
                    },
                )
            }
            if (end.isNotBlank() && !e.locked) {
                TextButton(
                    onClick = { end = ""; error = "" },
                    modifier = Modifier.align(Alignment.End).testTag("event-edit-clear-end"),
                ) { Text(stringResource(R.string.event_clear_optional_end)) }
            }
            Row(Modifier.horizontalScroll(rememberScrollState())){Category.entries.forEach{c->FilterChip(category==c,{category=c},{Text(eventCategoryLabel(c))});Spacer(Modifier.width(4.dp))}}
            OutlinedTextField(location,{location=it},label={Text(stringResource(R.string.trip_calendar_event_location))},modifier=Modifier.fillMaxWidth())
            OutlinedTextField(notes,{notes=it},label={Text(stringResource(R.string.trip_calendar_event_notes))},modifier=Modifier.fillMaxWidth())
            if(error.isNotBlank())Text(localizedTravelEditorMessage(error),color=MaterialTheme.colorScheme.error)
            val invalidEventTime = stringResource(R.string.trip_calendar_invalid_time)
            Button(onClick={if(draft==null)error=invalidEventTime else{val problem=validate(draft,events);if(problem!=null)error=problem else onSave(draft)}},modifier=Modifier.fillMaxWidth().padding(top=12.dp)){Text(stringResource(R.string.trip_calendar_event_save))}
        }
    }
    picker?.let { field ->
        EventEditorPicker(
            field, fieldLabel = when (field) {
                EventPickerField.DATE -> dateLabel
                EventPickerField.START -> startLabel
                EventPickerField.END -> endLabel
            },
            draftDate = date, fallbackDate = e.date, draftStart = start, draftEnd = end,
            fallbackStart = e.start, dates = allowedDates, onDismiss = { picker = null },
            onDate = { date = it.toString(); error = ""; picker = null },
            onTime = {
                if (field == EventPickerField.START) start = it.toString() else end = it.toString()
                error = ""; picker = null
            },
        )
    }
}

@Composable
private fun eventCategoryLabel(category: Category): String = stringResource(when (category) {
    Category.STAY -> R.string.trip_calendar_category_stay
    Category.TRANSIT -> R.string.trip_calendar_category_transit
    Category.SIGHTSEEING -> R.string.trip_calendar_category_sightseeing
    Category.FOOD -> R.string.trip_calendar_category_food
    Category.SOCIAL -> R.string.trip_calendar_category_social
    Category.OTHER -> R.string.trip_calendar_category_other
})
