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

@Composable
fun TripHome(context: Context) {
    val repository=remember(context){TripRepository(context)}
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
        key(current.id){TripCalendar(context,repository,current,onTrips={model.select(null)})}
        return
    }
    Scaffold(topBar={},containerColor=MaterialTheme.colorScheme.background){padding->
        Column(Modifier.fillMaxSize().padding(padding).padding(horizontal=20.dp)){
            Row(Modifier.fillMaxWidth().padding(vertical=14.dp),verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){Text("vuelty.",fontSize=29.sp,fontWeight=FontWeight.Bold);Text("Your trips",color=MaterialTheme.colorScheme.onSurfaceVariant)}
                FilledTonalIconButton(onClick={model.newTrip()},enabled=trips!=null&&!busy){Icon(Icons.Default.Add,"Create trip")}
            }
            if(error.isNotBlank()){Text(error,color=MaterialTheme.colorScheme.error);TextButton(onClick={model.refresh()},enabled=!busy){Text("Retry")}}
            if(busy||trips==null){if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())}
            else {
                Button(onClick={model.newTrip()},modifier=Modifier.fillMaxWidth()){Text("Create a trip")}
                if(trips.orEmpty().isEmpty())Text("Start with a destination and dates. Your itinerary is saved on this device.",Modifier.padding(vertical=18.dp))
                LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(10.dp),contentPadding=PaddingValues(vertical=12.dp)){
                    items(trips.orEmpty(),key={it.id}){trip->
                        ElevatedCard(onClick={model.select(trip)},modifier=Modifier.fillMaxWidth()){
                            Row(Modifier.padding(14.dp),verticalAlignment=Alignment.CenterVertically){
                                Column(Modifier.weight(1f)){
                                    Text(trip.title,fontSize=19.sp,fontWeight=FontWeight.SemiBold)
                                    Text(trip.destinations)
                                    Text(trip.start.toString()+" – "+trip.end,style=MaterialTheme.typography.bodySmall)
                                    Text(if(trip.demo)"Sample / recovered preview" else trip.travelers.toString()+" traveler(s) · "+trip.pace,style=MaterialTheme.typography.labelSmall)
                                }
                                IconButton(onClick={model.editDraft(trip)}){Icon(Icons.Default.Edit,"Edit trip")}
                                IconButton(onClick={model.requestDelete(trip)}){Icon(Icons.Default.Delete,"Delete trip")}
                            }
                        }
                    }
                }
                TextButton(onClick={model.createSample()},enabled=!busy){Text("Explore an optional sample trip")}
            }
        }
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

