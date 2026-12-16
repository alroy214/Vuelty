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

@Composable
fun TripHome(
    context: Context,
    darkMode: Boolean = false,
    onDarkModeChange: ((Boolean) -> Unit)? = null,
) {
    val repository = remember(context) { TripRepository(context) }
    TripHome(context, repository, darkMode, onDarkModeChange)
}

@Composable
internal fun TripHome(
    context: Context,
    repository: TripRepository,
    darkMode: Boolean = false,
    onDarkModeChange: ((Boolean) -> Unit)? = null,
) {
    var appearanceOpen by rememberSaveable { mutableStateOf(false) }
    val labels = rememberCalendarDisplayDates()
    val model:TripHomeViewModel=viewModel(factory=TripHomeViewModel.factory(context,repository))
    val ui by model.state.collectAsStateWithLifecycle()
    val trips=ui.trips
    val active=ui.active
    val draft=ui.draft
    val deleting=ui.deleting
    val error=ui.error
    val busy=ui.busy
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
                    Column(Modifier.weight(1f)){Text("vuelty.",fontSize=29.sp,fontWeight=FontWeight.Bold);Text("Your trips",color=MaterialTheme.colorScheme.onSurfaceVariant)}
                    if (onDarkModeChange != null) {
                        IconButton(onClick = { appearanceOpen = true }, modifier = Modifier.testTag("appearance-open")) {
                            Icon(Icons.Default.Settings, contentDescription = stringResource(R.string.appearance_open))
                        }
                    }
                    FilledTonalIconButton(onClick={model.newTrip()},enabled=trips!=null&&!busy){Icon(Icons.Default.Add,"Create trip")}
                }
                if(error.isNotBlank()){Text(error,color=MaterialTheme.colorScheme.error);TextButton(onClick={model.refresh()},enabled=!busy){Text("Retry")}}
                if(busy||trips==null){if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())}
                else {
                    Button(onClick={model.newTrip()},modifier=Modifier.fillMaxWidth()){Text("Create a trip")}
                    TripBackupEntry(null, repository, onRestored = model::refresh)
                    if(trips.orEmpty().isEmpty())Text("Start with a destination and dates. Your itinerary is saved on this device.",Modifier.padding(vertical=18.dp))
                    LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(10.dp),contentPadding=PaddingValues(vertical=12.dp)){
                        items(trips.orEmpty(),key={it.id}){trip->
                            var optionsOpen by remember(trip.id) { mutableStateOf(false) }
                            ElevatedCard(onClick={model.select(trip)},modifier=Modifier.fillMaxWidth()){
                                Row(Modifier.padding(14.dp),verticalAlignment=Alignment.CenterVertically){
                                    Column(Modifier.weight(1f)){
                                        Text(trip.title,fontSize=19.sp,fontWeight=FontWeight.SemiBold)
                                        Text(trip.destinations)
                                        Text(labels.range(trip.start, trip.end, showYear = true), style = MaterialTheme.typography.bodySmall)
                                        Text(if(trip.demo)"Sample / recovered preview" else trip.travelers.toString()+" traveler(s) · "+trip.pace,style=MaterialTheme.typography.labelSmall)
                                    }
                                    Box {
                                        IconButton(onClick = { optionsOpen = true }) {
                                            Icon(Icons.Default.MoreVert, stringResource(R.string.trip_home_options, trip.title))
                                        }
                                        DropdownMenu(expanded = optionsOpen, onDismissRequest = { optionsOpen = false }) {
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
                    TextButton(onClick={model.createSample()},enabled=!busy){Text("Explore an optional sample trip")}
                }
            }
        }
    }
    if (appearanceOpen && onDarkModeChange != null) {
        AlertDialog(
            onDismissRequest = { appearanceOpen = false },
            title = { Text(stringResource(R.string.appearance_title)) },
            text = {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.appearance_dark_mode), Modifier.weight(1f))
                    Switch(
                        checked = darkMode,
                        onCheckedChange = onDarkModeChange,
                        modifier = Modifier.testTag("appearance-dark-mode")
                            .semantics { contentDescription = context.getString(R.string.appearance_dark_mode) },
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { appearanceOpen = false }) { Text(stringResource(R.string.appearance_done)) }
            },
        )
    }
    draft?.let{trip->
        TripEditor(trip,busy,onDismiss={model.dismissDraft()},onSave={model.save(it)},externalError=error)
    }
    deleting?.let{trip->
        AlertDialog(onDismissRequest={model.dismissDelete()},title={Text("Delete "+trip.title+"?")},text={Column{Text("This permanently deletes the local trip, its events and accommodation. It does not cancel external reservations.");if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)}},
            confirmButton={TextButton(enabled=!busy,onClick={model.deleteConfirmed()}){Text("Delete")}},
            dismissButton={TextButton(enabled=!busy,onClick={model.dismissDelete()}){Text("Cancel")}})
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
                Text("Plan your trip", fontSize = 24.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(onClick = onDismiss, enabled = !busy, modifier = Modifier.testTag("trip-editor-cancel")) {
                    Text(stringResource(android.R.string.cancel))
                }
            }
            TripDestinationField(destinations, enabled = !busy) { destinations = it }
            OutlinedTextField(
                title, { title = it }, label = { Text("Trip name") }, modifier = Modifier.fillMaxWidth(),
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
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){OutlinedTextField(travelers,{travelers=it},label={Text("Travelers")},modifier=Modifier.weight(1f));OutlinedTextField(currency,{currency=it.uppercase(Locale.ROOT)},label={Text("Currency")},modifier=Modifier.weight(1f))}
                OutlinedTextField(budget,{budget=it},label={Text("Budget (optional)")},modifier=Modifier.fillMaxWidth())
                OutlinedTextField(interests,{interests=it},label={Text("Interests (optional)")},modifier=Modifier.fillMaxWidth())
                Text("Travel pace")
                Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    listOf("Relaxed","Balanced","Intensive","Social","Custom").forEach{p->FilterChip(selected=pace==p,onClick={pace=p},label={Text(p)})}
                }
            }
            if(error.isNotBlank()||externalError.isNotBlank())Text(error.ifBlank{externalError},color=MaterialTheme.colorScheme.error)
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
                if(candidate==null)error="Check the dates and number of travelers."
                else {error=validateTrip(candidate).orEmpty();if(error.isEmpty())onSave(candidate)}
            },modifier=Modifier.fillMaxWidth()){Text(if(busy)"Saving…" else "Open trip calendar")}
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
    ModalBottomSheet(onDismissRequest=onDismiss){
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp).navigationBarsPadding(),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text("Accommodation",fontSize=24.sp,fontWeight=FontWeight.Bold)
            OutlinedTextField(name,{name=it},label={Text("Hotel / hostel name")},modifier=Modifier.fillMaxWidth())
            OutlinedTextField(start,{start=it},label={Text("Check-in (YYYY-MM-DD)")},modifier=Modifier.fillMaxWidth())
            OutlinedTextField(end,{end=it},label={Text("Checkout (YYYY-MM-DD)")},modifier=Modifier.fillMaxWidth())
            OutlinedTextField(address,{address=it},label={Text("Address")},modifier=Modifier.fillMaxWidth())
            OutlinedTextField(ref,{ref=it},label={Text("Reservation reference (optional)")},modifier=Modifier.fillMaxWidth())
            if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
            Button(enabled=!busy,onClick={
                val candidate=runCatching{stay.copy(name=name.trim(),checkIn=LocalDate.parse(start),checkOut=LocalDate.parse(end),address=address.trim(),reference=ref.trim())}.getOrNull()
                if(candidate==null)error="Check dates." else {error=validateStay(candidate,trip,stays).orEmpty();if(error.isEmpty())onSave(candidate)}
            },modifier=Modifier.fillMaxWidth()){Text("Save stay")}
        }
    }
}
