package com.vuelty.travel

import android.os.Bundle
import android.content.Context
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.runtime.saveable.rememberSaveable
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.abs
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.coroutines.launch
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.zIndex
import androidx.compose.ui.platform.LocalContext
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import java.time.temporal.ChronoUnit
import androidx.compose.ui.unit.IntOffset

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun TripCalendar(ctx:Context,repository:TripRepository,initialTrip:Trip,onTrips:()->Unit){
    val model:CalendarViewModel=viewModel(key="calendar:"+initialTrip.id,factory=CalendarViewModel.factory(initialTrip.id,repository))
    val ui by model.state.collectAsStateWithLifecycle()
    LaunchedEffect(model){model.load()}
    val workspace=ui.workspace
    if(workspace==null||ui.loadError){
        Column(Modifier.fillMaxSize().background(navy).systemBarsPadding().padding(24.dp)){
            if(ui.loadError){Text(ui.notice?:"Could not open this trip.",color=MaterialTheme.colorScheme.error);Button(onClick={model.load()},enabled=!ui.busy){Text("Retry")}}
            else LinearProgressIndicator(Modifier.fillMaxWidth())
            TextButton(onClick=onTrips,enabled=!ui.busy){Text("Your trips")}
        }
        return
    }
    val trip=workspace.trip
    val snapshot=workspace.calendar
    val stays=workspace.stays
    val events=snapshot.events
    val busy=ui.busy
    var stayDraft by remember{mutableStateOf<Stay?>(null)}
    var stayDelete by remember{mutableStateOf<Stay?>(null)}
    var tab by rememberSaveable(trip.id){mutableIntStateOf(0)}
    var timeline by rememberSaveable(trip.id){mutableStateOf(false)}
    var selectedDayOffset by rememberSaveable(trip.id){mutableLongStateOf(0L)}
    val day=trip.start.plusDays(selectedDayOffset).coerceIn(trip.start,trip.end)
    val pageCount=tripPageCount(trip.start,trip.end)
    val pager=rememberPagerState(initialPage=(selectedDayOffset/4).toInt().coerceIn(0,pageCount-1)){pageCount}
    val firstDay=trip.start.plusDays(pager.currentPage*4L)
    val scope=rememberCoroutineScope()
    var zoom by rememberSaveable(trip.id){mutableFloatStateOf(1f)}
    var pinching by remember{mutableStateOf(false)}
    var moving by remember{mutableStateOf(false)}
    LaunchedEffect(pager.settledPage,timeline){if(!timeline&&day !in firstDay..firstDay.plusDays(3))selectedDayOffset=pager.settledPage*4L}
    var moveProposal by remember{mutableStateOf<Event?>(null)}
    var detail by remember{mutableStateOf<Event?>(null)}
    var edit by remember{mutableStateOf<Event?>(null)}
    var sheet by remember{mutableStateOf("")}
    var input by rememberSaveable(trip.id){mutableStateOf("")}
    var notice by remember{mutableStateOf("")}
    fun commit(change:CalendarChangeSet,action:CalendarAction,date:LocalDate?=null){
        if(change.upserts.any{it.date !in workspace.trip.start..workspace.trip.end}){notice="Choose a date inside your trip.";return}
        model.apply(change,action,date)
    }
    fun newEvent(date:LocalDate=day,time:LocalTime=LocalTime.of(12,0)){
        if(date !in trip.start..trip.end){notice="Choose a date inside your trip.";return}
        edit=Event(title="",date=date,start=time,end=time.plusHours(1).takeIf{it>time},category=Category.SIGHTSEEING)
    }
    val visibleDays=(0L..3L).map{firstDay.plusDays(it)}
    fun selectDay(date:LocalDate){selectedDayOffset=ChronoUnit.DAYS.between(trip.start,date.coerceIn(trip.start,trip.end))}
    fun page(delta:Long){
        if(timeline)selectDay(day.plusDays(delta))
        else scope.launch{pager.animateScrollToPage((pager.currentPage+delta.toInt()).coerceIn(0,pageCount-1))}
    }
    fun toggleTimeline(){
        if(timeline){
            scope.launch{pager.scrollToPage((selectedDayOffset/4).toInt().coerceIn(0,pageCount-1));timeline=false}
        }else{selectDay(day.coerceIn(firstDay,visibleDays.last().coerceAtMost(trip.end)));timeline=true}
    }
    fun openMap(location:String){
        try{ctx.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("geo:0,0?q="+Uri.encode(location))))}
        catch(e:Exception){notice="No navigation application is available."}
    }
    LaunchedEffect(ui.completion,ui.notice,ui.busy){
        if(!ui.busy){
            ui.completion?.let{completed->
                when(completed.action){
                    CalendarAction.MOVE->moveProposal=null
                    CalendarAction.EDIT->{completed.date?.let{date->selectDay(date);tab=0;scope.launch{pager.scrollToPage((ChronoUnit.DAYS.between(trip.start,date)/4).toInt().coerceIn(0,pageCount-1))}};edit=null}
                    CalendarAction.DELETE,CalendarAction.HISTORY->sheet=""
                    CalendarAction.SAVE_STAY->stayDraft=null
                    CalendarAction.DELETE_STAY->stayDelete=null
                }
            }
            ui.notice?.let{notice=it}
            if(ui.notice!=null||ui.completion!=null)model.consumeFeedback()
        }
    }
    LaunchedEffect(notice){if(notice.isNotBlank()){android.widget.Toast.makeText(ctx,notice,android.widget.Toast.LENGTH_SHORT).show();notice=""}}
    Scaffold(containerColor=navy,bottomBar={
        Surface(color=navy,shadowElevation=0.dp){
            Row(Modifier.fillMaxWidth().navigationBarsPadding().height(54.dp),verticalAlignment=Alignment.CenterVertically){
                listOf("Schedule","Stays","Places","Import").forEachIndexed{i,label->
                    val selected=tab==i
                    Column(Modifier.weight(1f).fillMaxHeight().clickable(role=Role.Tab){tab=i},horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
                        Icon(when(i){0->Icons.Default.CalendarMonth;1->Icons.Default.Hotel;2->Icons.Default.Map;else->Icons.Default.AutoAwesome},null,Modifier.size(21.dp),tint=if(selected)Color(0xFFA5B4FC)else muted)
                        Text(label,fontSize=10.sp,lineHeight=12.sp,color=if(selected)Color(0xFFA5B4FC)else muted,fontWeight=if(selected)FontWeight.SemiBold else FontWeight.Normal)
                    }
                }
            }
        }
    }){padding->
        Column(Modifier.fillMaxSize().padding(padding)){
            if(tab!=0){
                Row(Modifier.fillMaxWidth().padding(horizontal=12.dp,vertical=4.dp),verticalAlignment=Alignment.CenterVertically){
                    IconButton(onClick=onTrips,enabled=!busy){Icon(Icons.Default.ArrowBack,"Your trips")};Text(trip.title,fontSize=20.sp,fontWeight=FontWeight.Bold,maxLines=1,overflow=TextOverflow.Ellipsis)
                }
            }
            when(tab){
                0->{
                    Row(Modifier.fillMaxWidth().height(50.dp).padding(start=14.dp,end=4.dp),verticalAlignment=Alignment.CenterVertically){
                        Column(Modifier.weight(1f).clickable(enabled=!busy,onClick=onTrips)){
                            Row(verticalAlignment=Alignment.CenterVertically){Text(trip.title,fontWeight=FontWeight.Bold,fontSize=18.sp,maxLines=1,overflow=TextOverflow.Ellipsis);Icon(Icons.Default.ArrowDropDown,"Trip settings",Modifier.size(18.dp),tint=muted)}
                            Text(if(trip.demo)"Sample itinerary" else trip.start.toString()+" – "+trip.end,color=muted,fontSize=10.sp,lineHeight=12.sp)
                        }
                        IconButton(onClick={tab=1},modifier=Modifier.size(44.dp)){Icon(Icons.Default.Hotel,"Accommodation",Modifier.size(21.dp))}
                        FilledTonalIconButton(onClick={newEvent()},modifier=Modifier.size(40.dp)){Icon(Icons.Default.Add,"Add event")}
                    }
                    HorizontalDivider(color=slate)
                    Row(Modifier.fillMaxWidth().height(42.dp).padding(horizontal=4.dp),verticalAlignment=Alignment.CenterVertically){
                        IconButton(onClick={page(-1)},modifier=Modifier.size(36.dp)){Icon(Icons.Default.ChevronLeft,"Previous dates",Modifier.size(20.dp))}
                        val dateFormat=DateTimeFormatter.ofPattern("MMM d",Locale.ENGLISH)
                        Text(if(timeline)day.format(dateFormat) else firstDay.format(dateFormat)+" – "+visibleDays.last().coerceAtMost(trip.end).format(dateFormat),fontSize=13.sp,fontWeight=FontWeight.SemiBold,modifier=Modifier.weight(1f))
                        IconButton(onClick={page(1)},modifier=Modifier.size(36.dp)){Icon(Icons.Default.ChevronRight,"Next dates",Modifier.size(20.dp))}
                        TextButton(onClick={toggleTimeline()},contentPadding=PaddingValues(horizontal=8.dp,vertical=0.dp)){Text(if(timeline)"Day" else "4 days",fontSize=12.sp);Icon(Icons.Default.ArrowDropDown,null,Modifier.size(16.dp))}
                        IconButton(onClick={sheet="History:undo"},enabled=ui.canUndo&&!busy,modifier=Modifier.size(36.dp)){Icon(Icons.Default.Undo,"Undo",Modifier.size(18.dp))}
                        IconButton(onClick={sheet="History:redo"},enabled=ui.canRedo&&!busy,modifier=Modifier.size(36.dp)){Icon(Icons.Default.Redo,"Redo",Modifier.size(18.dp))}
                    }
                    if(timeline){
                        Column(Modifier.weight(1f).padding(horizontal=10.dp).verticalScroll(rememberScrollState())){
                            Text(day.format(DateTimeFormatter.ofPattern("EEEE, MMMM d",Locale.ENGLISH)),fontSize=14.sp,color=muted,modifier=Modifier.padding(vertical=10.dp))
                            events.filter{it.date==day}.sortedBy{it.start}.forEach{e->EventCard(e,Modifier.fillMaxWidth().padding(vertical=4.dp).heightIn(min=64.dp)){detail=e}}
                            if(events.none{it.date==day})Text("No events",color=muted)
                        }
                    }else{
                        Box(Modifier.weight(1f).fillMaxWidth().pointerInput(trip.id){
                            awaitEachGesture{
                                awaitFirstDown(requireUnconsumed=false,pass=PointerEventPass.Initial)
                                try{
                                    do{
                                        val event=awaitPointerEvent(PointerEventPass.Initial)
                                        if(event.changes.count{it.pressed}>=2){
                                            pinching=true
                                            val factor=event.calculateZoom()
                                            if(factor.isFinite()&&factor>0f)zoom=(zoom*factor).coerceIn(.65f,2.8f)
                                        }
                                        if(pinching)event.changes.forEach{it.consume()}
                                    }while(event.changes.any{it.pressed})
                                }finally{pinching=false}
                            }
                        }){
                            HorizontalPager(state=pager,modifier=Modifier.fillMaxSize(),userScrollEnabled=!moving&&!pinching,key={it}){index->
                                val dates=(0L..3L).map{trip.start.plusDays(index*4L+it)}
                                CalendarGrid(dates,events,stays,trip,zoom,{detail=it},{stayDraft=it},
                                    onDay={if(it in trip.start..trip.end){selectDay(it);timeline=true}},
                                    onSlot={d,t->if(d in trip.start..trip.end){selectDay(d);newEvent(d,t)}},
                                    onDragging={moving=it},onMove={candidate->
                                        val problem=validate(candidate,events)
                                        if(problem!=null)notice=problem else moveProposal=candidate
                                    })
                            }
                        }
                        Row(Modifier.fillMaxWidth().height(38.dp).padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically){
                            Spacer(Modifier.weight(1f))
                            IconButton(onClick={zoom=(zoom/1.2f).coerceAtLeast(.65f)},modifier=Modifier.size(34.dp)){Icon(Icons.Default.ZoomOut,"Zoom out",Modifier.size(19.dp))}
                            Text("${(zoom*100).roundToInt()}%",fontSize=11.sp,color=muted)
                            IconButton(onClick={zoom=(zoom*1.2f).coerceAtMost(2.8f)},modifier=Modifier.size(34.dp)){Icon(Icons.Default.ZoomIn,"Zoom in",Modifier.size(19.dp))}
                        }
                    }
                }
                1->{
                    Column(Modifier.fillMaxSize().padding(12.dp).verticalScroll(rememberScrollState())){
                        Row(verticalAlignment=Alignment.CenterVertically){Text("Accommodation",fontSize=22.sp,fontWeight=FontWeight.Bold,modifier=Modifier.weight(1f));Button(enabled=!busy,onClick={stayDraft=Stay(name="",checkIn=day,checkOut=day.plusDays(1))}){Text("+ Stay")}}
                        if(stays.isEmpty())Text("No stays yet. Add your hotel or hostel to see it on the calendar.",color=muted,modifier=Modifier.padding(vertical=12.dp))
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
                    Text("Trip places",fontSize=24.sp,fontWeight=FontWeight.Bold,modifier=Modifier.padding(horizontal=12.dp));Text("Your saved accommodation and activities",color=muted,modifier=Modifier.padding(horizontal=12.dp))
                    Column(Modifier.verticalScroll(rememberScrollState())){
                        stays.filter{it.address.isNotBlank()}.forEach{stay->ListItem(headlineContent={Text(stay.name)},supportingContent={Text(stay.address)},leadingContent={Icon(Icons.Default.Hotel,null)},trailingContent={IconButton(onClick={openMap(stay.address)}){Icon(Icons.Default.Directions,"Directions")}})}
                        events.sortedWith(compareBy({it.date},{it.start})).filter{it.location.isNotBlank()}.forEach{e->ListItem(headlineContent={Text(e.title)},supportingContent={Text(e.location)},leadingContent={Icon(Icons.Default.LocationOn,null,tint=e.category.tint())},trailingContent={IconButton(onClick={openMap(e.location)}){Icon(Icons.Default.Directions,"Directions")}},modifier=Modifier.clickable{detail=e})}
                        if(stays.none{it.address.isNotBlank()}&&events.none{it.location.isNotBlank()})Text("Add locations to activities or stays to see them here.",color=muted,modifier=Modifier.padding(12.dp))
                    }
                }
                else->{
                    Text("Import travel text",fontSize=24.sp,fontWeight=FontWeight.Bold);Text("Offline text parser",color=Color(0xFF5EEAD4));Spacer(Modifier.height(12.dp))
                    OutlinedTextField(input,{input=it},label={Text("Paste booking text")},placeholder={Text("Train to Vienna tomorrow at 14:00")},modifier=Modifier.fillMaxWidth(),minLines=3)
                    val parsed=remember(input,day){parseText(input,day)}
                    if(parsed!=null){Text("Review proposed event",Modifier.padding(vertical=12.dp));EventCard(parsed,Modifier.fillMaxWidth().height(90.dp)){edit=parsed};Text("Arrival not supplied. Review before saving.",color=muted,fontSize=12.sp);Button(onClick={edit=parsed}){Text("Review & add")}}
                    else Text("Enter a title, explicit date or today/tomorrow, and HH:mm.",color=muted)
                    Text("Relative dates use the selected trip day: "+day,color=muted,fontSize=12.sp)
                }
            }

        }
    }
    moveProposal?.let{candidate->
        val revision=remember(candidate){snapshot.revision}
        AlertDialog(onDismissRequest={moveProposal=null},title={Text("Move event?")},text={Text(candidate.title+"\n"+candidate.date+" · "+candidate.start)},confirmButton={TextButton(onClick={commit(CalendarChangeSet(revision,upserts=listOf(candidate)),CalendarAction.MOVE)}){Text("Move")}},dismissButton={TextButton(onClick={moveProposal=null}){Text("Cancel")}})
    }
    detail?.let{e->
        ModalBottomSheet(onDismissRequest={detail=null}){
            Column(Modifier.fillMaxWidth().padding(20.dp).navigationBarsPadding()){
                Text(e.category.name,color=e.category.tint());Text(e.title,fontSize=26.sp,fontWeight=FontWeight.Bold)
                Text(e.date.toString()+" · "+e.start+" – "+(e.end?:"End unknown"));Text(e.location)
                if(e.locked)Text("Protected calendar event",color=muted)
                Text("No authentic ticket attached",Modifier.padding(vertical=14.dp),color=muted)
                Row{Button(onClick={detail=null;edit=e}){Text("Edit")};Spacer(Modifier.width(8.dp));OutlinedButton(onClick={detail=null;sheet="Delete:"+e.id}){Text("Delete")}}
            }
        }
    }
    edit?.let{e->
        val revision=remember(e.id){snapshot.revision}
        EventEditor(e,events,onClose={edit=null},onSave={changed->
        if(e.locked&&changed!=e){edit=null;detail=null;notice="Protected event: changes not applied."}
        else commit(CalendarChangeSet(revision,upserts=listOf(changed)),CalendarAction.EDIT,changed.date)
    })}
    if(sheet.isNotEmpty()){
        val revision=remember(sheet){snapshot.revision}
        ModalBottomSheet(onDismissRequest={sheet=""}){
            Column(Modifier.fillMaxWidth().padding(20.dp).navigationBarsPadding()){
                when{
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
