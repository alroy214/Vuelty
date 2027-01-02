package com.vuelty.travel

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.runtime.saveable.rememberSaveable
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

@Composable
internal fun TripHome(context: Context, options: VueltyAppearanceBindings) {
    val repository = remember(context) { TripRepository(context) }
    TripHome(context, repository, options)
}

@Composable
internal fun TripHome(
    context: Context,
    repository: TripRepository,
    options: VueltyAppearanceBindings? = null,
) {
    var appearanceOpen by rememberSaveable { mutableStateOf(false) }
    var backupWorking by remember { mutableStateOf(false) }
    var importWorking by remember { mutableStateOf(false) }
    var driveImportWorking by remember { mutableStateOf(false) }
    var refreshBinding by remember { mutableStateOf<GoogleTripReadContract.Binding?>(null) }
    var refreshOpening by remember{mutableStateOf(false)}
    var refreshOwner by remember{mutableStateOf<Any?>(null)}
    var refreshTransferred by remember{mutableStateOf(false)}
    DisposableEffect(Unit){onDispose{if(!refreshTransferred)refreshOwner?.let{GoogleForegroundReadArbiter.releaseManual(it)}}}
    val refreshScope=rememberCoroutineScope()
    fun openLinkedRefresh(binding:GoogleTripReadContract.Binding){
        if(refreshOpening||refreshBinding!=null||refreshOwner!=null)return
        refreshOpening=true;refreshTransferred=false
        val owner=Any()
        refreshScope.launch(start=CoroutineStart.UNDISPATCHED){
            try{
                GoogleForegroundReadArbiter.acquireManual(owner)
                refreshOwner=owner;refreshBinding=binding
            }catch(c:CancellationException){GoogleForegroundReadArbiter.releaseManual(owner);throw c}
             catch(_:Exception){GoogleForegroundReadArbiter.releaseManual(owner)}
            finally{refreshOpening=false}
        }
    }
    val labels = rememberCalendarDisplayDates()
    val model:TripHomeViewModel=viewModel(factory=TripHomeViewModel.factory(context,repository))
    val ui by model.state.collectAsStateWithLifecycle()
    val trips=ui.trips
    val active=ui.active
    val draft=ui.draft
    val deleting=ui.deleting
    val error=ui.error
    val busy=ui.busy||importWorking||driveImportWorking||refreshBinding!=null||refreshOpening||refreshOwner!=null
    LaunchedEffect(model){model.load()}
    val current=active
    if(current!=null){
        BackHandler{model.select(null)}
        key(current.id){TripCalendar(context, repository, current, onBackupRestored = model::refresh, onTrips = { model.select(null) })}
        return
    }
    Scaffold(topBar={},containerColor=MaterialTheme.colorScheme.background){padding->
        Box(
            Modifier.fillMaxSize().padding(padding).testTag("trip-home-viewport"),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(Modifier.widthIn(max = 720.dp).fillMaxSize().testTag("trip-home-content").padding(horizontal = 20.dp)) {
                Row(Modifier.fillMaxWidth().padding(vertical=14.dp),verticalAlignment=Alignment.CenterVertically){
                    Column(Modifier.weight(1f)){Text("vuelty.",fontSize=29.sp,fontWeight=FontWeight.Bold);Text(stringResource(R.string.trip_home_heading),color=MaterialTheme.colorScheme.onSurfaceVariant)}
                    if (options != null) {
                        IconButton(onClick = { appearanceOpen = true }, enabled = !busy, modifier = Modifier.testTag("appearance-open")) {
                            Icon(Icons.Default.Settings, contentDescription = stringResource(R.string.appearance_open))
                        }
                    }
                }
                if(error.isNotBlank()){Text(localizedTravelEditorMessage(error),color=MaterialTheme.colorScheme.error);TextButton(onClick={model.refresh()},enabled=!busy){Text(stringResource(R.string.trip_home_retry))}}
                if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
                if(trips!=null){
                    Button(onClick={model.newTrip()}, enabled=!busy, modifier=Modifier.fillMaxWidth().testTag("trip-home-create")) {
                        Icon(Icons.Default.Add, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.trip_home_create))
                    }
                    NewTripImportEntry(context,repository,
                        enabled=!ui.busy && !driveImportWorking && refreshBinding==null && !refreshOpening && refreshOwner==null && draft==null && deleting==null && !appearanceOpen,
                        onWorkingChanged={importWorking=it},onImported=model::openImportedTrip)
                }
                if(!busy&&trips!=null) {
                    if(trips.orEmpty().isEmpty())Text(stringResource(R.string.trip_home_empty),Modifier.padding(vertical=18.dp))
                    LazyColumn(Modifier.weight(1f, fill = false),verticalArrangement=Arrangement.spacedBy(10.dp),contentPadding=PaddingValues(vertical=12.dp)){
                        items(trips.orEmpty(),key={it.id}){trip->
                            var optionsOpen by remember(trip.id) { mutableStateOf(false) }
                            ElevatedCard(onClick={model.select(trip)},modifier=Modifier.fillMaxWidth()){
                                Row(Modifier.padding(14.dp),verticalAlignment=Alignment.CenterVertically){
                                    Column(Modifier.weight(1f)){
                                        Text(trip.title,fontSize=19.sp,fontWeight=FontWeight.SemiBold)
                                        if (!trip.title.trim().equals(trip.destinations.trim(), ignoreCase = true)) {
                                            Text(trip.destinations, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        Text(labels.range(trip.start, trip.end, showYear = true), style = MaterialTheme.typography.bodySmall)
                                        Text(pluralStringResource(R.plurals.trip_home_travelers, trip.travelers, trip.travelers), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        if (trip.demo) Text(stringResource(R.string.trip_home_sample_label), style = MaterialTheme.typography.labelSmall)
                                    }
                                    Box {
                                        IconButton(onClick = { optionsOpen = true }) {
                                            Icon(Icons.Default.MoreVert, stringResource(R.string.trip_home_options, trip.title))
                                        }
                                        DropdownMenu(expanded = optionsOpen, onDismissRequest = { optionsOpen = false }) {
                                            if(optionsOpen&&!trip.demo)GoogleTripLinkedRefreshOption(context,repository,trip.id,
                                                enabled=!busy&&draft==null&&deleting==null&&!appearanceOpen,
                                                onSelect={binding->
                                                    if(!busy&&draft==null&&deleting==null&&!appearanceOpen&&binding.tripUid==trip.id){
                                                        optionsOpen=false;openLinkedRefresh(binding)
                                                    }
                                                })
                                            DropdownMenuItem(
                                                text = { Text(stringResource(R.string.trip_home_edit)) },
                                                leadingIcon = { Icon(Icons.Default.Edit, null) },
                                                onClick = { optionsOpen = false; model.editDraft(trip) },
                                            )
                                            DropdownMenuItem(
                                                text = { Text(stringResource(R.string.trip_home_delete)) },
                                                leadingIcon = { Icon(Icons.Default.Delete, null) },
                                                onClick = { optionsOpen = false; model.requestDelete(trip) },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (trips != null) {
                    TextButton(onClick={model.createSample()}, enabled=!busy){Text(stringResource(R.string.trip_home_optional_sample))}
                }
            }
        }
    }
    // A refresh hides the lazy list; keep the request and review outside it.
    refreshBinding?.let { binding -> key(binding.tripUid) {
        val owner=refreshOwner
        DisposableEffect(owner){if(owner!=null)refreshTransferred=true;onDispose{}}
        GoogleTripLinkedRefreshEntry(context,repository,binding,
            enabled=!ui.busy&&!importWorking&&draft==null&&deleting==null&&!appearanceOpen,
            onFinished={refreshBinding=null},
            onUpdated={uid->refreshBinding=null;model.openImportedTrip(uid)},
            onDisposed={
                if(owner!=null)GoogleForegroundReadArbiter.releaseManual(owner)
                if(refreshOwner===owner){refreshOwner=null;refreshTransferred=false}
            })
    }}
    if (appearanceOpen && options != null) {
        val connections: (@Composable () -> Unit)? = if (googleTripDriveImportAvailable()) {
            {
                GoogleTripDriveImportEntry(context, repository,
                    enabled = trips != null && !ui.busy && !importWorking && !backupWorking &&
                        refreshBinding == null && !refreshOpening && refreshOwner == null && draft == null && deleting == null,
                    onWorkingChanged = { driveImportWorking = it },
                    onImported = { uid ->
                        driveImportWorking = false
                        appearanceOpen = false
                        model.openImportedTrip(uid)
                    })
            }
        } else null
        VueltyAppearanceDialog(
            options,
            backupEntry = {
                // Keep the picker and restoration feedback mounted throughout the refresh.
                TripBackupEntry(
                    null, repository, onRestored = model::refresh, enabled = trips != null && !busy,
                    onWorkingChanged = { backupWorking = it },
                )
            },
            connectionsEntry = connections,
            dismissEnabled = !backupWorking && !driveImportWorking,
            dismiss = { appearanceOpen = false },
        )
    }
    draft?.let{trip->
        TripEditor(trip,busy,onDismiss={model.dismissDraft()},onSave={model.save(it)},externalError=error)
    }
    deleting?.let{trip->
        AlertDialog(onDismissRequest={model.dismissDelete()},title={Text(stringResource(R.string.trip_delete_title, trip.title))},text={Column{Text(stringResource(R.string.trip_delete_body));if(error.isNotBlank())Text(localizedTravelEditorMessage(error),color=MaterialTheme.colorScheme.error)}},
            confirmButton={TextButton(enabled=!busy,onClick={model.deleteConfirmed()}){Text(stringResource(R.string.trip_home_delete))}},
            dismissButton={TextButton(enabled=!busy,onClick={model.dismissDelete()}){Text(stringResource(android.R.string.cancel))}})
    }
}

@Composable
internal fun TripDestinationField(destination: String, enabled: Boolean, onDestination: (String) -> Unit) {
    OutlinedTextField(
        value = destination,
        onValueChange = onDestination,
        enabled = enabled,
        label = { Text(stringResource(R.string.trip_destinations_label)) },
        placeholder = { Text(stringResource(R.string.trip_destinations_example)) },
        leadingIcon = { Icon(Icons.Default.Place, contentDescription = null) },
        modifier = Modifier.fillMaxWidth(),
    )
    if (parisDaySourceEnabled && destination.isBlank()) {
        TextButton(
            enabled = enabled,
            onClick = {
                if (enabled && destination.isBlank()) onDestination(parisFranceDestination)
            },
        ) { Text(stringResource(R.string.trip_use_paris_france)) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun TripEditor(trip:Trip,busy:Boolean,onDismiss:()->Unit,onSave:(Trip)->Unit,externalError:String){
    var title by rememberSaveable(trip.id){mutableStateOf(trip.title)}
    var destinations by rememberSaveable(trip.id){mutableStateOf(trip.destinations)}
    var start by rememberSaveable(trip.id){mutableStateOf(trip.start.toString())}
    var end by rememberSaveable(trip.id){mutableStateOf(trip.end.toString())}
    var travelers by rememberSaveable(trip.id){mutableStateOf(trip.travelers.toString())}
    var budget by rememberSaveable(trip.id){mutableStateOf(trip.budget)}
    var currency by rememberSaveable(trip.id){mutableStateOf(trip.currency)}
    var interests by rememberSaveable(trip.id){mutableStateOf(trip.interests)}
    var pace by rememberSaveable(trip.id){mutableStateOf(trip.pace)}
    var showPreferences by rememberSaveable(trip.id) { mutableStateOf(trip.title.isNotBlank()) }
    var dateField by rememberSaveable(trip.id) { mutableStateOf<TripDateField?>(null) }
    var error by rememberSaveable(trip.id){mutableStateOf("")}
    val invalidTripFields = stringResource(R.string.trip_editor_invalid_dates_travelers)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().imePadding()
                .verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.trip_editor_title), fontSize = 24.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(onClick = onDismiss, enabled = !busy, modifier = Modifier.testTag("trip-editor-cancel")) {
                    Text(stringResource(android.R.string.cancel))
                }
            }
            TripDestinationField(destinations, enabled = !busy) { destinations = it }
            OutlinedTextField(
                title, { title = it }, label = { Text(stringResource(R.string.trip_editor_name)) }, modifier = Modifier.fillMaxWidth(),
                supportingText = if (title.isBlank()) {
                    { Text(stringResource(R.string.trip_name_default_destination)) }
                } else null,
            )
            TripDateInput(TripDateField.Start, start, !busy, { start = it }) { dateField = TripDateField.Start }
            TripDateInput(TripDateField.End, end, !busy, { end = it }) { dateField = TripDateField.End }
            val preferencesState = stringResource(
                if (showPreferences) R.string.trip_preferences_expanded else R.string.trip_preferences_collapsed
            )
            OutlinedButton(
                onClick = { showPreferences = !showPreferences },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().semantics { stateDescription = preferencesState },
            ) {
                Text(stringResource(R.string.trip_preferences_optional), Modifier.weight(1f))
                Icon(if (showPreferences) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
            }
            if (showPreferences) {
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){OutlinedTextField(travelers,{travelers=it},label={Text(stringResource(R.string.trip_editor_travelers))},modifier=Modifier.weight(1f));OutlinedTextField(currency,{currency=it.uppercase(Locale.ROOT)},label={Text(stringResource(R.string.trip_editor_currency))},modifier=Modifier.weight(1f))}
                OutlinedTextField(budget,{budget=it},label={Text(stringResource(R.string.trip_editor_budget))},modifier=Modifier.fillMaxWidth())
                OutlinedTextField(interests,{interests=it},label={Text(stringResource(R.string.trip_editor_interests))},modifier=Modifier.fillMaxWidth())
                Text(stringResource(R.string.trip_editor_pace))
                Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    listOf("Relaxed" to R.string.trip_editor_pace_relaxed, "Balanced" to R.string.trip_editor_pace_balanced,
                        "Intensive" to R.string.trip_editor_pace_intensive, "Social" to R.string.trip_editor_pace_social,
                        "Custom" to R.string.trip_editor_pace_custom).forEach{(p,label)->
                        FilterChip(selected=pace==p,onClick={pace=p},label={Text(stringResource(label))})
                    }
                }
            }
            if(error.isNotBlank()||externalError.isNotBlank())Text(localizedTravelEditorMessage(error.ifBlank{externalError}),color=MaterialTheme.colorScheme.error)
            Button(enabled=!busy,onClick={
                val destination = destinations.trim()
                val candidate = runCatching {
                    trip.copy(
                        title = title.trim().ifBlank { destination }, destinations = destination,
                        start = LocalDate.parse(start), end = LocalDate.parse(end),
                        travelers = travelers.toInt(), budget = budget.trim(), currency = currency.trim(),
                        interests = interests.trim(), pace = pace,
                    )
                }.getOrNull()
                if(candidate==null)error=invalidTripFields
                else {error=validateTrip(candidate).orEmpty();if(error.isEmpty())onSave(candidate)}
            },modifier=Modifier.fillMaxWidth()){Text(stringResource(if(busy) R.string.trip_editor_saving else R.string.trip_editor_save))}
        }
    }
    dateField?.let { field ->
        val draft = if (field == TripDateField.Start) start else end
        TripDatePicker(field, draft, onDismiss = { dateField = null }) {
            if (field == TripDateField.Start) start = it.toString() else end = it.toString()
            dateField = null
        }
    }
}

private enum class TripDateField(val label: Int, val pickLabel: Int) {
    Start(R.string.trip_setup_start, R.string.trip_setup_pick_start),
    End(R.string.trip_setup_end, R.string.trip_setup_pick_end),
    CheckIn(R.string.stay_editor_checkin, R.string.stay_editor_pick_checkin),
    CheckOut(R.string.stay_editor_checkout, R.string.stay_editor_pick_checkout),
}

@Composable
private fun TripDateInput(
    field: TripDateField, date: String, enabled: Boolean, onEdit: (String) -> Unit, onPick: () -> Unit,
) {
    OutlinedTextField(
        value = date,
        onValueChange = onEdit,
        enabled = enabled,
        label = { Text(stringResource(field.label)) },
        trailingIcon = {
            IconButton(onClick = onPick, enabled = enabled) {
                Icon(Icons.Default.CalendarMonth, stringResource(field.pickLabel))
            }
        },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TripDatePicker(
    field: TripDateField, draft: String, onDismiss: () -> Unit, onSelect: (LocalDate) -> Unit,
) {
    val initial = runCatching { LocalDate.parse(draft) }.getOrNull()?.takeIf { it.year in 1900..2100 }
    val state = rememberDatePickerState(
        initialSelectedDateMillis = initial?.atStartOfDay(ZoneOffset.UTC)?.toInstant()?.toEpochMilli(),
        yearRange = 1900..2100,
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                enabled = state.selectedDateMillis != null,
                modifier = Modifier.testTag("trip-date-confirm"),
                onClick = {
                    state.selectedDateMillis?.let {
                        onSelect(Instant.ofEpochMilli(it).atOffset(ZoneOffset.UTC).toLocalDate())
                    }
                },
            ) { Text(stringResource(android.R.string.ok)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("trip-date-cancel")) {
                Text(stringResource(android.R.string.cancel))
            }
        },
    ) {
        DatePicker(state = state, title = { Text(stringResource(field.pickLabel), Modifier.padding(24.dp)) })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun StayEditor(stay:Stay,trip:Trip,stays:List<Stay>,busy:Boolean,onDismiss:()->Unit,onSave:(Stay)->Unit){
    var name by rememberSaveable(stay.id){mutableStateOf(stay.name)}
    var start by rememberSaveable(stay.id){mutableStateOf(stay.checkIn.toString())}
    var end by rememberSaveable(stay.id){mutableStateOf(stay.checkOut.toString())}
    var address by rememberSaveable(stay.id){mutableStateOf(stay.address)}
    var ref by rememberSaveable(stay.id){mutableStateOf(stay.reference)}
    var error by rememberSaveable(stay.id){mutableStateOf("")}
    val invalidStayDates = stringResource(R.string.stay_editor_invalid_dates)
    var dateField by rememberSaveable(stay.id) { mutableStateOf<TripDateField?>(null) }
    ModalBottomSheet(onDismissRequest=onDismiss){
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp).navigationBarsPadding().imePadding(),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text(stringResource(R.string.stay_editor_title),fontSize=24.sp,fontWeight=FontWeight.Bold)
            OutlinedTextField(name,{name=it},label={Text(stringResource(R.string.stay_editor_name))},modifier=Modifier.fillMaxWidth())
            TripDateInput(TripDateField.CheckIn, start, !busy, { start = it }) { dateField = TripDateField.CheckIn }
            TripDateInput(TripDateField.CheckOut, end, !busy, { end = it }) { dateField = TripDateField.CheckOut }
            OutlinedTextField(address,{address=it},label={Text(stringResource(R.string.stay_editor_address))},modifier=Modifier.fillMaxWidth())
            OutlinedTextField(ref,{ref=it},label={Text(stringResource(R.string.stay_editor_ref))},modifier=Modifier.fillMaxWidth())
            if(error.isNotBlank())Text(localizedTravelEditorMessage(error),color=MaterialTheme.colorScheme.error)
            Button(enabled=!busy,onClick={
                val candidate=runCatching{stay.copy(name=name.trim(),checkIn=LocalDate.parse(start),checkOut=LocalDate.parse(end),address=address.trim(),reference=ref.trim())}.getOrNull()
                if(candidate==null)error=invalidStayDates else {error=validateStay(candidate,trip,stays).orEmpty();if(error.isEmpty())onSave(candidate)}
            },modifier=Modifier.fillMaxWidth()){Text(stringResource(R.string.stay_editor_save))}
        }
    }
    dateField?.let { field ->
        val draft = if (field == TripDateField.CheckIn) start else end
        TripDatePicker(field, draft, onDismiss = { dateField = null }) {
            if (field == TripDateField.CheckIn) start = it.toString() else end = it.toString()
            dateField = null
        }
    }
}

@Composable
internal fun localizedTravelEditorMessage(message: String): String {
    val resource = when (message) {
        "Enter a trip name." -> R.string.trip_validation_name
        "Enter at least one destination." -> R.string.trip_validation_destination
        "End date must not precede the start." -> R.string.trip_validation_end
        "Enter 1–99 travelers." -> R.string.trip_validation_travelers
        "Enter a nonnegative budget." -> R.string.trip_validation_budget
        "Enter a valid three-letter currency." -> R.string.trip_validation_currency
        "Choose a travel pace." -> R.string.trip_validation_pace
        "Enter accommodation name." -> R.string.stay_validation_name
        "Checkout must follow check-in." -> R.string.stay_validation_dates
        "Stay must be within the trip." -> R.string.stay_validation_within
        "This stay overlaps an existing stay." -> R.string.stay_validation_overlap
        "Could not open saved trips. Your original data has not been deleted." -> R.string.trip_error_open
        "Could not verify the trip save. Refresh before retrying." -> R.string.trip_error_save_check
        "Could not save trip. Check dates against existing events and stays." -> R.string.trip_error_save
        "Could not verify trip deletion. Refresh before retrying." -> R.string.trip_error_delete_check
        "Could not delete trip." -> R.string.trip_error_delete
        "Could not verify sample trip creation. Refresh before retrying." -> R.string.trip_error_sample_check
        "Enter a title." -> R.string.trip_calendar_validate_title
        "End must follow start (overnight support pending)." -> R.string.trip_calendar_validate_end
        "Possible duplicate. Edit the existing event instead." -> R.string.trip_calendar_validate_duplicate
        "This overlaps another scheduled event. Choose another time." -> R.string.trip_calendar_validate_overlap
        else -> null
    }
    return if (resource != null) stringResource(resource) else message
}
