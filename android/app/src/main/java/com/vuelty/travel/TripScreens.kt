package com.vuelty.travel

import android.content.Context
import android.app.DatePickerDialog
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.util.Locale

@Composable
fun TripHome(context: Context) {
    val repository=remember(context){TripRepository(context)}
    val preferences=remember(context){context.getSharedPreferences("trip_selection",Context.MODE_PRIVATE)}
    var trips by remember{mutableStateOf<List<Trip>?>(null)}
    var active by remember{mutableStateOf<Trip?>(null)}
    var draft by remember{mutableStateOf<Trip?>(null)}
    var deleting by remember{mutableStateOf<Trip?>(null)}
    var error by remember{mutableStateOf("")}
    var busy by remember{mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    fun select(trip:Trip?){active=trip;preferences.edit().putString("active",trip?.id).apply()}
    fun refresh(){
        scope.launch{
            busy=true
            try{
                val list=withContext(Dispatchers.IO){repository.migrateLegacy(loadLegacy(context));repository.trips()}
                trips=list
                active=list.firstOrNull{it.id==preferences.getString("active",null)}
                error=""
            }catch(e:Exception){error="Could not open saved trips. Your original data has not been deleted."}
            finally{busy=false}
        }
    }
    LaunchedEffect(Unit){refresh()}
    val current=active
    if(current!=null){
        BackHandler{select(null)}
        key(current.id){TripCalendar(context,repository,current,onTrips={select(null)})}
        return
    }
    Scaffold(topBar={},containerColor=MaterialTheme.colorScheme.background){padding->
        Column(Modifier.fillMaxSize().padding(padding).padding(horizontal=20.dp)){
            Row(Modifier.fillMaxWidth().padding(vertical=14.dp),verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){Text("vuelty.",fontSize=29.sp,fontWeight=FontWeight.Bold);Text("Your trips",color=MaterialTheme.colorScheme.onSurfaceVariant)}
                FilledTonalIconButton(onClick={draft=Trip(title="",destinations="",start=LocalDate.now(),end=LocalDate.now().plusDays(3))},enabled=trips!=null&&!busy){Icon(Icons.Default.Add,"Create trip")}
            }
            if(error.isNotBlank()){Text(error,color=MaterialTheme.colorScheme.error);TextButton(onClick={refresh()},enabled=!busy){Text("Retry")}}
            if(busy||trips==null){if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())}
            else {
                Button(onClick={draft=Trip(title="",destinations="",start=LocalDate.now(),end=LocalDate.now().plusDays(3))},modifier=Modifier.fillMaxWidth()){Text("Create a trip")}
                if(trips.orEmpty().isEmpty())Text("Start with a destination and dates. Your itinerary is saved on this device.",Modifier.padding(vertical=18.dp))
                LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(10.dp),contentPadding=PaddingValues(vertical=12.dp)){
                    items(trips.orEmpty(),key={it.id}){trip->
                        ElevatedCard(onClick={select(trip)},modifier=Modifier.fillMaxWidth()){
                            Row(Modifier.padding(14.dp),verticalAlignment=Alignment.CenterVertically){
                                Column(Modifier.weight(1f)){
                                    Text(trip.title,fontSize=19.sp,fontWeight=FontWeight.SemiBold)
                                    Text(trip.destinations)
                                    Text(trip.start.toString()+" – "+trip.end,style=MaterialTheme.typography.bodySmall)
                                    Text(if(trip.demo)"Sample / recovered preview" else trip.travelers.toString()+" traveler(s) · "+trip.pace,style=MaterialTheme.typography.labelSmall)
                                }
                                IconButton(onClick={draft=trip}){Icon(Icons.Default.Edit,"Edit trip")}
                                IconButton(onClick={deleting=trip}){Icon(Icons.Default.Delete,"Delete trip")}
                            }
                        }
                    }
                }
                TextButton(onClick={
                    scope.launch{
                        busy=true
                        try{val pair=withContext(Dispatchers.IO){val demo=repository.demo();demo to repository.trips()};trips=pair.second;select(pair.first)}
                        catch(e:Exception){error="Could not create sample trip."}finally{busy=false}
                    }
                },enabled=!busy){Text("Explore an optional sample trip")}
            }
        }
    }
    draft?.let{trip->
        TripEditor(trip,busy,onDismiss={if(!busy)draft=null},onSave={changed->
            if(!busy)scope.launch{
                busy=true
                try{
                    val existing=trips.orEmpty().any{it.id==changed.id}
                    val result=withContext(Dispatchers.IO){
                        val saved=if(existing)repository.edit(changed)else repository.create(changed)
                        saved to repository.trips()
                    }
                    if(result.first){trips=result.second;draft=null;select(changed)}
                    else error="Could not save trip. Check dates against existing events and stays."
                }catch(e:Exception){error="Could not save trip."}finally{busy=false}
            }
        },externalError=error)
    }
    deleting?.let{trip->
        AlertDialog(onDismissRequest={if(!busy)deleting=null},title={Text("Delete "+trip.title+"?")},text={Text("This permanently deletes the local trip, its events and accommodation. It does not cancel external reservations.")},
            confirmButton={TextButton(enabled=!busy,onClick={
                scope.launch{
                    busy=true
                    try{val list=withContext(Dispatchers.IO){check(repository.delete(trip.id));repository.trips()};trips=list;deleting=null}
                    catch(e:Exception){error="Could not delete trip."}finally{busy=false}
                }
            }){Text("Delete")}},dismissButton={TextButton(enabled=!busy,onClick={deleting=null}){Text("Cancel")}})
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun TripEditor(trip:Trip,busy:Boolean,onDismiss:()->Unit,onSave:(Trip)->Unit,externalError:String){
    val context=LocalContext.current
    var advanced by rememberSaveable(trip.id){mutableStateOf(false)}
    var title by remember(trip.id){mutableStateOf(trip.title)}
    var destinations by remember(trip.id){mutableStateOf(trip.destinations)}
    var start by remember(trip.id){mutableStateOf(trip.start.toString())}
    var end by remember(trip.id){mutableStateOf(trip.end.toString())}
    var travelers by remember(trip.id){mutableStateOf(trip.travelers.toString())}
    var budget by remember(trip.id){mutableStateOf(trip.budget)}
    var currency by remember(trip.id){mutableStateOf(trip.currency)}
    var interests by remember(trip.id){mutableStateOf(trip.interests)}
    var pace by remember(trip.id){mutableStateOf(trip.pace)}
    var error by remember(trip.id){mutableStateOf("")}
    ModalBottomSheet(onDismissRequest=onDismiss){
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp).navigationBarsPadding(),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text("Plan your trip",fontSize=24.sp,fontWeight=FontWeight.Bold)
            OutlinedTextField(destinations,{destinations=it},label={Text("Where are you going?")},placeholder={Text("e.g. Barcelona, Spain")},modifier=Modifier.fillMaxWidth())
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                OutlinedButton(onClick={val d=LocalDate.parse(start);DatePickerDialog(context,{_,y,m,day->val next=LocalDate.of(y,m+1,day);val duration=java.time.temporal.ChronoUnit.DAYS.between(LocalDate.parse(start),LocalDate.parse(end)).coerceAtLeast(0);start=next.toString();if(LocalDate.parse(end)<next)end=next.plusDays(duration).toString()},d.year,d.monthValue-1,d.dayOfMonth).show()},modifier=Modifier.weight(1f)){Column{Text("From",style=MaterialTheme.typography.labelSmall);Text(start)}}
                OutlinedButton(onClick={val d=LocalDate.parse(end);DatePickerDialog(context,{_,y,m,day->end=LocalDate.of(y,m+1,day).toString()},d.year,d.monthValue-1,d.dayOfMonth).show()},modifier=Modifier.weight(1f)){Column{Text("Until",style=MaterialTheme.typography.labelSmall);Text(end)}}
            }
            TextButton(onClick={advanced=!advanced}){Text(if(advanced)"Hide trip preferences" else "Trip preferences (optional)");Icon(if(advanced)Icons.Default.ExpandLess else Icons.Default.ExpandMore,null)}
            if(advanced){
            OutlinedTextField(title,{title=it},label={Text("Trip name (optional)")},modifier=Modifier.fillMaxWidth())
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
                val candidate=runCatching{trip.copy(title=title.trim().ifBlank{destinations.trim()},destinations=destinations.trim(),start=LocalDate.parse(start),end=LocalDate.parse(end),travelers=travelers.toInt(),budget=budget.trim(),currency=currency.trim(),interests=interests.trim(),pace=pace)}.getOrNull()
                if(candidate==null)error="Check the dates and number of travelers."
                else {error=validateTrip(candidate).orEmpty();if(error.isEmpty())onSave(candidate)}
            },modifier=Modifier.fillMaxWidth()){Text(if(busy)"Saving…" else "Create itinerary")}
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun StayEditor(stay:Stay,trip:Trip,stays:List<Stay>,busy:Boolean,onDismiss:()->Unit,onSave:(Stay)->Unit){
    var name by remember(stay.id){mutableStateOf(stay.name)}
    var start by remember(stay.id){mutableStateOf(stay.checkIn.toString())}
    var end by remember(stay.id){mutableStateOf(stay.checkOut.toString())}
    var address by remember(stay.id){mutableStateOf(stay.address)}
    var ref by remember(stay.id){mutableStateOf(stay.reference)}
    var error by remember(stay.id){mutableStateOf("")}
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
