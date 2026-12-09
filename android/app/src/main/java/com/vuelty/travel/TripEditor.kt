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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.runtime.saveable.rememberSaveable
import java.time.LocalDate
import java.util.Locale

import android.app.DatePickerDialog
import androidx.compose.ui.platform.LocalContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun TripEditor(trip:Trip,busy:Boolean,onDismiss:()->Unit,onSave:(Trip)->Unit,externalError:String){
    val context=LocalContext.current
    var advanced by rememberSaveable(trip.id){mutableStateOf(false)}
    var title by rememberSaveable(trip.id){mutableStateOf(trip.title)}
    var destinations by rememberSaveable(trip.id){mutableStateOf(trip.destinations)}
    var start by rememberSaveable(trip.id){mutableStateOf(trip.start.toString())}
    var end by rememberSaveable(trip.id){mutableStateOf(trip.end.toString())}
    var travelers by rememberSaveable(trip.id){mutableStateOf(trip.travelers.toString())}
    var budget by rememberSaveable(trip.id){mutableStateOf(trip.budget)}
    var currency by rememberSaveable(trip.id){mutableStateOf(trip.currency)}
    var interests by rememberSaveable(trip.id){mutableStateOf(trip.interests)}
    var pace by rememberSaveable(trip.id){mutableStateOf(trip.pace)}
    var error by rememberSaveable(trip.id){mutableStateOf("")}
    ModalBottomSheet(onDismissRequest=onDismiss){
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp).navigationBarsPadding(),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text("Where to next?",style=MaterialTheme.typography.headlineMedium)
            Text("Choose a destination and dates to start your calendar.",color=VueltyColors.Secondary,style=MaterialTheme.typography.bodyMedium)
            OutlinedTextField(destinations,{destinations=it},label={Text("Destination")},placeholder={Text("e.g. Barcelona, Spain")},leadingIcon={Icon(Icons.Default.Place,null)},singleLine=true,modifier=Modifier.fillMaxWidth())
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
            },modifier=Modifier.fillMaxWidth().height(50.dp)){Text(if(busy)"Saving…" else "Start planning")}
        }
    }
}

