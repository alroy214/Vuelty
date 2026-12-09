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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.style.TextOverflow
import java.time.format.DateTimeFormatter
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.runtime.saveable.rememberSaveable
import java.time.LocalDate
import java.util.Locale

@Composable
internal fun TripHome(context: Context, darkMode: Boolean, onDarkModeChange: (Boolean) -> Unit) {
    var showAppearance by rememberSaveable { mutableStateOf(false) }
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
    Scaffold(containerColor=VueltyColors.Background){padding->
        BoxWithConstraints(Modifier.fillMaxSize().padding(padding)){
            val contentWidth=if(maxWidth>720.dp)720.dp else maxWidth
            LazyColumn(
                Modifier.align(Alignment.TopCenter).width(contentWidth).fillMaxHeight(),
                contentPadding=PaddingValues(horizontal=20.dp,vertical=22.dp),
                verticalArrangement=Arrangement.spacedBy(14.dp)
            ){
                item{
                    Row(Modifier.fillMaxWidth(), verticalAlignment=Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            VueltyWordmark()
                            Text("Your travel workspace",style=MaterialTheme.typography.bodyMedium,color=VueltyColors.Secondary)
                        }
                        IconButton(onClick={showAppearance=true}) {
                            Icon(Icons.Default.Settings, contentDescription="Appearance settings")
                        }
                    }
                }
                item{
                    Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large)
                        .background(Brush.linearGradient(listOf(VueltyColors.Selection,VueltyColors.Surface)))
                        .padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
                        Icon(Icons.Default.Explore,null,tint=VueltyColors.Accent,modifier=Modifier.size(28.dp))
                        Text("Where to next?",style=MaterialTheme.typography.headlineMedium)
                        Text("Start with a destination. Make the trip yours.",style=MaterialTheme.typography.bodyMedium,color=VueltyColors.Secondary)
                        Button(onClick={model.newTrip()},enabled=trips!=null&&!busy,modifier=Modifier.fillMaxWidth().height(50.dp)){
                            Icon(Icons.Default.Add,null);Spacer(Modifier.width(8.dp));Text("Plan a trip")
                        }
                    }
                }
                if(error.isNotBlank())item{
                    VueltyPanel{Text(error,color=MaterialTheme.colorScheme.error);TextButton(onClick={model.refresh()},enabled=!busy){Text("Retry")}}
                }
                if(busy||trips==null)item{if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())}
                else{
                    item{
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                            Text("Your trips",style=MaterialTheme.typography.titleLarge,modifier=Modifier.weight(1f))
                            Text("${trips.size} saved",style=MaterialTheme.typography.labelMedium,color=VueltyColors.Secondary)
                        }
                    }
                    if(trips.isEmpty())item{
                        VueltyPanel{
                            Text("A fresh start",style=MaterialTheme.typography.titleMedium)
                            Text("Trips, stays and calendar events you create are saved on this device.",color=VueltyColors.Secondary,style=MaterialTheme.typography.bodyMedium)
                        }
                    }
                    items(trips,key={it.id}){trip->
                        val dateFormat=DateTimeFormatter.ofPattern("MMM d, yyyy",Locale.getDefault())
                        var menu by remember{mutableStateOf(false)}
                        Surface(onClick={model.select(trip)},shape=MaterialTheme.shapes.medium,
                            color=VueltyColors.Surface,border=BorderStroke(1.dp,VueltyColors.Line)){
                            Row(Modifier.fillMaxWidth().padding(14.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
                                Box(Modifier.size(48.dp).clip(RoundedCornerShape(14.dp)).background(VueltyColors.Selection),contentAlignment=Alignment.Center){
                                    Icon(Icons.Default.Place,null,tint=VueltyColors.Accent)
                                }
                                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)){
                                    Text(trip.title,style=MaterialTheme.typography.titleMedium,maxLines=2,overflow=TextOverflow.Ellipsis)
                                    if(trip.destinations!=trip.title)Text(trip.destinations,style=MaterialTheme.typography.bodySmall,color=VueltyColors.Secondary,maxLines=1,overflow=TextOverflow.Ellipsis)
                                    Text(trip.start.format(dateFormat)+" – "+trip.end.format(dateFormat),style=MaterialTheme.typography.bodySmall,color=VueltyColors.Secondary)
                                    Text(if(trip.demo)"Sample itinerary" else trip.travelers.toString()+" traveler(s) · "+trip.pace,style=MaterialTheme.typography.labelSmall,color=VueltyColors.Accent)
                                }
                                Box{
                                    IconButton(onClick={menu=true}){Icon(Icons.Default.MoreVert,"Trip actions")}
                                    DropdownMenu(expanded=menu,onDismissRequest={menu=false}){
                                        DropdownMenuItem(text={Text("Edit trip")},onClick={menu=false;model.editDraft(trip)},leadingIcon={Icon(Icons.Default.Edit,null)})
                                        DropdownMenuItem(text={Text("Delete trip")},onClick={menu=false;model.requestDelete(trip)},leadingIcon={Icon(Icons.Default.Delete,null)})
                                    }
                                }
                            }
                        }
                    }
                    item{TextButton(onClick={model.createSample()},enabled=!busy){Text("Explore a sample itinerary")}}
                }
            }
        }
    }
    if(showAppearance) {
        AlertDialog(
            onDismissRequest={showAppearance=false},
            title={Text("Appearance")},
            text={
                Row(Modifier.fillMaxWidth(), verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text("Dark mode", style=MaterialTheme.typography.titleMedium)
                        Text("Use a dark theme in Vuelty", style=MaterialTheme.typography.bodyMedium)
                    }
                    Switch(checked=darkMode, onCheckedChange=onDarkModeChange,
                        modifier=Modifier.semantics { contentDescription="Dark mode" })
                }
            },
            confirmButton={TextButton(onClick={showAppearance=false}){Text("Done")}},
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

