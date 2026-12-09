package com.vuelty.travel

import android.os.Bundle
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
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

private val navy=Color(0xFF0F172A)
private val slate=Color(0xFF1E293B)
private val muted=Color(0xFF94A3B8)
private fun Category.tint()=when(this){Category.STAY->Color(0xFF6366F1);Category.TRANSIT->Color(0xFF3B82F6);Category.SIGHTSEEING->Color(0xFF14B8A6);Category.FOOD->Color(0xFFD97706);Category.SOCIAL->Color(0xFFC026D3);Category.OTHER->muted}
private fun LocalTime.minutes()=hour*60+minute
private fun Event.json()=JSONObject().put("id",id).put("title",title).put("date",date.toString()).put("start",start.toString()).put("end",end?.toString()?:"").put("category",category.name).put("location",location).put("notes",notes).put("locked",locked)
private fun load(ctx:Context):List<Event> {
    val raw=ctx.getSharedPreferences("vuelty",0).getString("events",null)?:return demoEvents()
    val arr=JSONArray(raw)
    return (0 until arr.length()).map { val o=arr.getJSONObject(it); Event(o.getString("id"),o.getString("title"),LocalDate.parse(o.getString("date")),LocalTime.parse(o.getString("start")),o.getString("end").takeIf{it.isNotBlank()}?.let{LocalTime.parse(it)},Category.valueOf(o.getString("category")),o.getString("location"),o.getString("notes"),o.getBoolean("locked")) }
}
class MainActivity:ComponentActivity(){
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState);enableEdgeToEdge()
        setContent{MaterialTheme(colorScheme=darkColorScheme(primary=Color(0xFF818CF8),background=navy,surface=slate,onSurface=Color.White)){Vuelty(this)}}
    }
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun Vuelty(ctx:Context){
    val prefs=remember(ctx){ctx.getSharedPreferences("vuelty",0)}
    val loaded=remember(ctx){runCatching{CalendarStore(CalendarSnapshot(prefs.getLong("revision",0),load(ctx)),{next->
        val arr=JSONArray();next.events.forEach{arr.put(it.json())}
        val encoded=arr.toString()
        prefs.edit().putString("events",encoded).putLong("revision",next.revision).commit() &&
            prefs.getString("events",null)==encoded && prefs.getLong("revision",-1)==next.revision
    })}}
    if(loaded.isFailure){
        Column(Modifier.fillMaxSize().background(navy).systemBarsPadding().padding(24.dp)){
            Text("Calendar could not be loaded",fontSize=22.sp,fontWeight=FontWeight.Bold)
            Text("Your saved data has not been overwritten.",color=muted)
        }
        return
    }
    val store=loaded.getOrThrow()
    var snapshot by remember{mutableStateOf(store.snapshot)}
    val events=snapshot.events
    var tab by remember{mutableIntStateOf(0)}
    var timeline by rememberSaveable{mutableStateOf(false)}
    var day by remember{mutableStateOf(referenceDate)}
    var firstDay by remember{mutableStateOf(referenceDate)}
    var moveProposal by remember{mutableStateOf<Event?>(null)}
    var detail by remember{mutableStateOf<Event?>(null)}
    var edit by remember{mutableStateOf<Event?>(null)}
    var sheet by remember{mutableStateOf("")}
    var input by remember{mutableStateOf("")}
    var notice by remember{mutableStateOf("")}
    fun report(result:CalendarResult):Boolean = when(result){
        is CalendarResult.Applied->{snapshot=result.snapshot;notice="Saved on this device";true}
        is CalendarResult.Rejected->{notice=result.reason;false}
    }
    fun commit(change:CalendarChangeSet)=report(store.apply(change))
    fun newEvent(){edit=Event(title="",date=day,start=LocalTime.of(12,0),end=LocalTime.of(13,0),category=Category.SIGHTSEEING)}
    val visibleDays=(0L..3L).map{firstDay.plusDays(it)}
    fun page(delta:Long){if(timeline){day=day.plusDays(delta);firstDay=day}else{firstDay=firstDay.plusDays(delta*4);day=firstDay}}
    LaunchedEffect(notice){if(notice.isNotBlank()){android.widget.Toast.makeText(ctx,notice,android.widget.Toast.LENGTH_SHORT).show();notice=""}}
    Scaffold(containerColor=navy,bottomBar={
        Surface(color=navy,shadowElevation=0.dp){
            Row(Modifier.fillMaxWidth().navigationBarsPadding().height(54.dp),verticalAlignment=Alignment.CenterVertically){
                listOf("Schedule","Explore","Map","AI Import").forEachIndexed{i,label->
                    val selected=tab==i
                    Column(Modifier.weight(1f).fillMaxHeight().clickable(role=Role.Tab){tab=i},horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
                        Icon(when(i){0->Icons.Default.CalendarMonth;1->Icons.Default.Explore;2->Icons.Default.Map;else->Icons.Default.AutoAwesome},null,Modifier.size(21.dp),tint=if(selected)Color(0xFFA5B4FC)else muted)
                        Text(label,fontSize=10.sp,lineHeight=12.sp,color=if(selected)Color(0xFFA5B4FC)else muted,fontWeight=if(selected)FontWeight.SemiBold else FontWeight.Normal)
                    }
                }
            }
        }
    }){padding->
        Column(Modifier.fillMaxSize().padding(padding)){
            if(tab!=0){
                Row(Modifier.fillMaxWidth().padding(horizontal=12.dp,vertical=4.dp),verticalAlignment=Alignment.CenterVertically){
                    Text("vuelty.",fontSize=22.sp,fontWeight=FontWeight.Bold);Spacer(Modifier.weight(1f))
                    IconButton(onClick={sheet="Travel Wallet"}){Icon(Icons.Default.AccountBalanceWallet,"Travel Wallet")}
                    IconButton(onClick={sheet="Trip settings"}){Icon(Icons.Default.Settings,"Trip settings")}
                }
            }
            when(tab){
                0->{
                    Row(Modifier.fillMaxWidth().height(50.dp).padding(start=14.dp,end=4.dp),verticalAlignment=Alignment.CenterVertically){
                        Column(Modifier.weight(1f).clickable{sheet="Trip settings"}){
                            Row(verticalAlignment=Alignment.CenterVertically){Text("Prague → Berlin",fontWeight=FontWeight.Bold,fontSize=18.sp,maxLines=1,overflow=TextOverflow.Ellipsis);Icon(Icons.Default.ArrowDropDown,"Trip settings",Modifier.size(18.dp),tint=muted)}
                            Text("Reference itinerary · June 2023",color=muted,fontSize=10.sp,lineHeight=12.sp)
                        }
                        IconButton(onClick={sheet="Travel Wallet"},modifier=Modifier.size(44.dp)){Icon(Icons.Default.AccountBalanceWallet,"Travel Wallet",Modifier.size(21.dp))}
                        FilledTonalIconButton(onClick={newEvent()},modifier=Modifier.size(40.dp)){Icon(Icons.Default.Add,"Add event")}
                    }
                    HorizontalDivider(color=slate)
                    Row(Modifier.fillMaxWidth().height(42.dp).padding(horizontal=4.dp),verticalAlignment=Alignment.CenterVertically){
                        IconButton(onClick={page(-1)},modifier=Modifier.size(36.dp)){Icon(Icons.Default.ChevronLeft,"Previous dates",Modifier.size(20.dp))}
                        val dateFormat=DateTimeFormatter.ofPattern("MMM d",Locale.ENGLISH)
                        Text(if(timeline)day.format(dateFormat) else firstDay.format(dateFormat)+" – "+visibleDays.last().format(dateFormat),fontSize=13.sp,fontWeight=FontWeight.SemiBold,modifier=Modifier.weight(1f))
                        IconButton(onClick={page(1)},modifier=Modifier.size(36.dp)){Icon(Icons.Default.ChevronRight,"Next dates",Modifier.size(20.dp))}
                        TextButton(onClick={timeline=!timeline;if(!timeline)firstDay=day},contentPadding=PaddingValues(horizontal=8.dp,vertical=0.dp)){Text(if(timeline)"Day" else "4 days",fontSize=12.sp);Icon(Icons.Default.ArrowDropDown,null,Modifier.size(16.dp))}
                        IconButton(onClick={sheet="History:undo"},enabled=store.canUndo,modifier=Modifier.size(36.dp)){Icon(Icons.Default.Undo,"Undo",Modifier.size(18.dp))}
                        IconButton(onClick={sheet="History:redo"},enabled=store.canRedo,modifier=Modifier.size(36.dp)){Icon(Icons.Default.Redo,"Redo",Modifier.size(18.dp))}
                    }
                    if(timeline){
                        Column(Modifier.weight(1f).padding(horizontal=10.dp).verticalScroll(rememberScrollState())){
                            Text(day.format(DateTimeFormatter.ofPattern("EEEE, MMMM d",Locale.ENGLISH)),fontSize=14.sp,color=muted,modifier=Modifier.padding(vertical=10.dp))
                            events.filter{it.date==day}.sortedBy{it.start}.forEach{e->EventCard(e,Modifier.fillMaxWidth().padding(vertical=4.dp).heightIn(min=64.dp)){detail=e}}
                            if(events.none{it.date==day})Text("No events",color=muted)
                        }
                    }else{
                        Box(Modifier.weight(1f)){
                            CalendarGrid(visibleDays,events,{detail=it},{sheet=it},
                                onDay={day=it;timeline=true},onSlot={d,t->day=d;edit=Event(title="",date=d,start=t,end=if(t==LocalTime.of(23,30))null else t.plusHours(1).takeIf{it>t},category=Category.SIGHTSEEING)},
                                onPage={page(it)},onMove={candidate->
                                    val problem=validate(candidate,events)
                                    if(problem!=null)notice=problem else moveProposal=candidate
                                })
                        }
                    }
                    HorizontalDivider(color=slate)
                    Row(Modifier.fillMaxWidth().height(36.dp).clickable{sheet="Co-Pilot"}.padding(horizontal=14.dp),verticalAlignment=Alignment.CenterVertically){
                        Icon(Icons.Default.AutoAwesome,null,Modifier.size(17.dp),tint=Color(0xFFA78BFA));Spacer(Modifier.width(7.dp))
                        Text("3 smart route tips",fontSize=12.sp,fontWeight=FontWeight.SemiBold,color=Color(0xFFD6CCFF));Spacer(Modifier.weight(1f))
                        Text("Review",fontSize=11.sp,color=muted);Icon(Icons.Default.ChevronRight,null,Modifier.size(16.dp),tint=muted)
                    }
                }
                1->{
                    Text("Explore",fontSize=24.sp,fontWeight=FontWeight.Bold);Text("Sample discoveries · not live listings",color=muted)
                    listOf("Hostel group dinner","Prague walking tour","Berlin salsa social").forEach{title->ElevatedCard(onClick={edit=Event(title=title,date=day,start=LocalTime.of(19,0),end=null,category=Category.SOCIAL)},modifier=Modifier.fillMaxWidth().padding(vertical=6.dp)){Column(Modifier.padding(16.dp)){Text(title,fontWeight=FontWeight.Bold);Text("Preview & add",color=muted)}}}
                }
                2->{
                    Text("Map",fontSize=24.sp,fontWeight=FontWeight.Bold);Text("Route list · live maps pending",color=muted)
                    Column(Modifier.verticalScroll(rememberScrollState())){events.sortedWith(compareBy({it.date},{it.start})).filter{it.location.isNotBlank()}.forEach{e->ListItem(headlineContent={Text(e.title)},supportingContent={Text(e.location)},leadingContent={Icon(Icons.Default.LocationOn,null,tint=e.category.tint())},modifier=Modifier.clickable{detail=e})}}
                }
                else->{
                    Text("AI Import",fontSize=24.sp,fontWeight=FontWeight.Bold);Text("On-Device AI · Free & Offline",color=Color(0xFF5EEAD4));Spacer(Modifier.height(12.dp))
                    OutlinedTextField(input,{input=it},label={Text("Paste booking text")},placeholder={Text("Train to Vienna tomorrow at 14:00")},modifier=Modifier.fillMaxWidth(),minLines=3)
                    val parsed=remember(input){parseText(input,LocalDate.now())}
                    if(parsed!=null){Text("Review proposed event",Modifier.padding(vertical=12.dp));EventCard(parsed,Modifier.fillMaxWidth().height(90.dp)){edit=parsed};Text("Arrival not supplied. Review before saving.",color=muted,fontSize=12.sp);Button(onClick={edit=parsed}){Text("Review & add")}}
                    else Text("Enter a title, explicit date or today/tomorrow, and HH:mm.",color=muted)
                    Spacer(Modifier.height(16.dp));Text("Cloud Gemini Pro · not connected",color=muted)
                }
            }

        }
    }
    moveProposal?.let{candidate->
        val revision=remember(candidate){snapshot.revision}
        AlertDialog(onDismissRequest={moveProposal=null},title={Text("Move event?")},text={Text(candidate.title+"\\n"+candidate.date+" · "+candidate.start)},confirmButton={TextButton(onClick={if(commit(CalendarChangeSet(revision,upserts=listOf(candidate))))moveProposal=null}){Text("Move")}},dismissButton={TextButton(onClick={moveProposal=null}){Text("Cancel")}})
    }
    detail?.let{e->
        ModalBottomSheet(onDismissRequest={detail=null}){
            Column(Modifier.fillMaxWidth().padding(20.dp).navigationBarsPadding()){
                Text(e.category.name,color=e.category.tint());Text(e.title,fontSize=26.sp,fontWeight=FontWeight.Bold)
                Text(e.date.toString()+" · "+e.start+" – "+(e.end?:"End unknown"));Text(e.location)
                if(e.locked)Text("Protected demo event · not a verified reservation",color=muted)
                Text("No authentic ticket attached",Modifier.padding(vertical=14.dp),color=muted)
                Row{Button(onClick={detail=null;edit=e}){Text("Edit")};Spacer(Modifier.width(8.dp));OutlinedButton(onClick={detail=null;sheet="Delete:"+e.id}){Text("Delete")}}
            }
        }
    }
    edit?.let{e->
        val revision=remember(e.id){snapshot.revision}
        EventEditor(e,events,onClose={edit=null},onSave={changed->
        if(e.locked&&changed!=e){edit=null;detail=null;notice="Protected event: changes not applied."}
        else if(commit(CalendarChangeSet(revision,upserts=listOf(changed)))){day=changed.date;tab=0;if(changed.date !in visibleDays)firstDay=changed.date;edit=null}
    })}
    if(sheet.isNotEmpty()){
        val revision=remember(sheet){snapshot.revision}
        ModalBottomSheet(onDismissRequest={sheet=""}){
            Column(Modifier.fillMaxWidth().padding(20.dp).navigationBarsPadding()){
                when{
                    sheet.startsWith("Delete:")->{val id=sheet.substringAfter(":");Text("Delete calendar event?",fontSize=22.sp);Text("This does not cancel any external reservation.");if(events.any{it.id==id&&it.locked})Text("This event is protected. Confirm to remove it from your local calendar.");Button(onClick={if(commit(CalendarChangeSet(revision,deletes=setOf(id),authorizedProtectedIds=setOf(id))))sheet=""}){Text("Confirm deletion")}}
                    sheet.startsWith("History:")->{val isUndo=sheet.endsWith("undo");Text(if(isUndo)"Undo last change?" else "Redo last change?",fontSize=22.sp);Text("This may restore or remove previously changed protected events. No external reservations are changed.");Button(onClick={if(report(if(isUndo)store.undo(revision,true)else store.redo(revision,true)))sheet=""}){Text(if(isUndo)"Undo" else "Redo")}}
                    sheet=="Travel Wallet"->{Text("Travel Wallet",fontSize=24.sp,fontWeight=FontWeight.Bold);Text("Available offline · demo trip");Text("Onefam Prague · Jun 5–7\nBerlin Hostel · Jun 8",Modifier.padding(vertical=16.dp));Text("No verified addresses or booking codes imported.",color=muted)}
                    sheet=="Co-Pilot"->{Text("Smart Co-Pilot",fontSize=24.sp,fontWeight=FontWeight.Bold);Text("On-Device AI · Free & Offline",color=Color(0xFF5EEAD4));Text("Better train\nCompare departures before changing protected bookings.\n\nHostel event\nAdd a sample social event.\n\nShorter walk\nLive route data required.",Modifier.padding(vertical=14.dp));Button(onClick={sheet="";edit=Event(title="Hostel social event",date=referenceDate.plusDays(2),start=LocalTime.of(16,0),end=LocalTime.of(17,0),category=Category.SOCIAL)}){Text("Preview hostel event")}}
                    sheet=="Trip settings"->{Text("Trip settings",fontSize=24.sp);Text("Local-only prototype · reference dates June 2023\nNo live bookings or cloud sync.")}
                    else->{Text(sheet,fontSize=24.sp,fontWeight=FontWeight.Bold);Text("Sample accommodation · no verified booking\nLocal-language address and social feed pending.",Modifier.padding(vertical=16.dp))}
                }
                TextButton(onClick={sheet=""}){Text("Close")}
            }
        }
    }
}
@Composable private fun EventCard(e:Event,modifier:Modifier,onClick:()->Unit){
    val c=e.category.tint()
    Box(modifier.background(c.copy(alpha=.23f),RoundedCornerShape(7.dp)).border(1.dp,c.copy(alpha=.65f),RoundedCornerShape(7.dp)).clickable(onClick=onClick).padding(5.dp)){
        Column{Text(e.start.toString()+(e.end?.let{"–"+it}.orEmpty()),fontSize=10.sp,color=c,maxLines=1);Text(e.title,fontSize=12.sp,fontWeight=FontWeight.SemiBold,maxLines=3);if(e.location.isNotBlank())Text(e.location,color=muted,fontSize=10.sp,maxLines=1)}
    }
}
@Composable private fun CalendarGrid(days:List<LocalDate>,events:List<Event>,onEvent:(Event)->Unit,onStay:(String)->Unit,onDay:(LocalDate)->Unit,onSlot:(LocalDate,LocalTime)->Unit,onPage:(Long)->Unit,onMove:(Event)->Unit){
    val density=LocalDensity.current
    var zoom by rememberSaveable{mutableFloatStateOf(1f)}
    val shown=events.filter{it.date in days}
    val firstHour=minOf(10,shown.minOfOrNull{it.start.hour}?:10)
    val lastHour=maxOf(22,shown.maxOfOrNull{e->e.end?.let{it.hour+if(it.minute>0)1 else 0}?:minOf(24,e.start.hour+1)}?:22).coerceAtMost(24)
    val hours=lastHour-firstHour
    val rail=36.dp
    val scroll=rememberScrollState()
    val currentPage by rememberUpdatedState(onPage)
    val currentMove by rememberUpdatedState(onMove)
    BoxWithConstraints(Modifier.fillMaxSize()){
        val colWidth=(maxWidth-rail)/4
        val hourHeight=((maxHeight-80.dp)/hours).coerceIn(40.dp,64.dp)*zoom
        val hourPx=with(density){hourHeight.toPx()}
        val colPx=with(density){colWidth.toPx()}
        Column(Modifier.fillMaxSize()){
            Row(Modifier.fillMaxWidth().background(navy).height(44.dp).pointerInput(Unit){
                var dx=0f
                detectHorizontalDragGestures(onDragStart={dx=0f},onDragEnd={if(abs(dx)>60f)currentPage(if(dx<0)1L else -1L)}){change,amount->change.consume();dx+=amount}
            },verticalAlignment=Alignment.CenterVertically){
                Box(Modifier.width(rail),contentAlignment=Alignment.Center){Text("Local",fontSize=8.sp,color=muted)}
                days.forEach{d->
                    Column(Modifier.width(colWidth).fillMaxHeight().clickable{onDay(d)},horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
                        Text(d.dayOfWeek.name.take(3),color=muted,fontSize=10.sp,lineHeight=12.sp)
                        Text(d.dayOfMonth.toString(),fontWeight=FontWeight.SemiBold,fontSize=18.sp,lineHeight=20.sp)
                    }
                }
            }
            Row(Modifier.fillMaxWidth().height(30.dp).background(navy),verticalAlignment=Alignment.CenterVertically){
                Box(Modifier.width(rail),contentAlignment=Alignment.Center){Icon(Icons.Default.Hotel,"Stays",Modifier.size(15.dp),tint=muted)}
                var i=0
                while(i<days.size){
                    val d=days[i]
                    val stay=when(d){referenceDate,referenceDate.plusDays(1),referenceDate.plusDays(2)->"Onefam Prague";referenceDate.plusDays(3)->"Berlin Hostel";else->null}
                    var span=1
                    if(stay=="Onefam Prague")while(i+span<days.size&&days[i+span] in referenceDate..referenceDate.plusDays(2))span++
                    val label=stay
                    Box(Modifier.width(colWidth*span).fillMaxHeight().padding(horizontal=1.dp,vertical=2.dp)){
                        if(label!=null)Box(Modifier.fillMaxSize().clip(RoundedCornerShape(5.dp)).background(Color(0xFF403A80)).clickable{onStay(label)}.padding(horizontal=4.dp),contentAlignment=Alignment.Center){
                            Text(label,fontSize=10.sp,lineHeight=12.sp,fontWeight=FontWeight.SemiBold,color=Color(0xFFE0E7FF),maxLines=1,overflow=TextOverflow.Ellipsis)
                        }
                    }
                    i+=span
                }
            }
            HorizontalDivider(color=slate)
            Row(Modifier.weight(1f).fillMaxWidth().pointerInput(Unit){
                awaitEachGesture{
                    awaitFirstDown(requireUnconsumed=false)
                    do{
                        val event=awaitPointerEvent()
                        if(event.changes.count{it.pressed}>=2){
                            zoom=(zoom*event.calculateZoom()).coerceIn(.75f,2f)
                            event.changes.forEach{if(it.pressed)it.consume()}
                        }
                    }while(event.changes.any{it.pressed})
                }
            }.verticalScroll(scroll)){
                Box(Modifier.width(rail).height(hourHeight*hours)){
                    (firstHour until lastHour).forEach{hr->Text("%02d:00".format(hr),fontSize=9.sp,lineHeight=11.sp,color=muted,modifier=Modifier.offset(y=hourHeight*(hr-firstHour)).padding(top=2.dp,end=4.dp).align(Alignment.TopEnd))}
                }
                days.forEachIndexed{dayIndex,d->
                    Box(Modifier.width(colWidth).height(hourHeight*hours).border(.5.dp,slate)){
                        Column{
                            repeat(hours*2){slot->
                                val t=LocalTime.of(firstHour+slot/2,(slot%2)*30)
                                Box(Modifier.fillMaxWidth().height(hourHeight/2).clickable{onSlot(d,t)}.semantics{contentDescription="Add event at $d $t"}){
                                    HorizontalDivider(color=if(slot%2==0)slate else slate.copy(alpha=.35f),thickness=.5.dp)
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
                                var dragX by remember(e.id){mutableFloatStateOf(0f)}
                                var dragY by remember(e.id){mutableFloatStateOf(0f)}
                                var dragging by remember(e.id){mutableStateOf(false)}
                                val dragModifier=if(e.locked)Modifier else Modifier.pointerInput(e,days,hourPx,colPx){
                                    detectDragGesturesAfterLongPress(
                                        onDragStart={dragX=0f;dragY=0f;dragging=true},
                                        onDragCancel={dragX=0f;dragY=0f;dragging=false},
                                        onDragEnd={
                                            val targetDay=(dayIndex+(dragX/colPx).roundToInt()).coerceIn(0,days.lastIndex)
                                            val shift=((dragY/hourPx*60)/15).roundToInt()*15
                                            val duration=e.end?.let{it.minutes()-start}
                                            val latest=if(duration==null)1439 else 1439-duration
                                            val newStart=(start+shift).coerceIn(0,latest.coerceAtLeast(0))
                                            val newTime=LocalTime.of(newStart/60,newStart%60)
                                            val candidate=e.copy(date=days[targetDay],start=newTime,end=duration?.let{newTime.plusMinutes(it.toLong())})
                                            dragX=0f;dragY=0f;dragging=false
                                            if(candidate!=e)currentMove(candidate)
                                        }
                                    ){change,amount->change.consume();dragX+=amount.x;dragY+=amount.y}
                                }
                                Box(Modifier.offset(y=hourHeight*((start-firstHour*60)/60f)).padding(horizontal=1.dp).width(colWidth-2.dp).height(cardHeight).then(dragModifier).clip(RoundedCornerShape(5.dp)).background(c.copy(alpha=if(dragging).45f else .25f)).border(.8.dp,c.copy(alpha=.75f),RoundedCornerShape(5.dp)).clickable{onEvent(e)}.padding(horizontal=4.dp,vertical=if(short)1.dp else 4.dp)){
                                    Column{
                                        Text(e.title,fontSize=if(short)10.sp else 11.sp,lineHeight=if(short)11.sp else 13.sp,fontWeight=FontWeight.SemiBold,maxLines=if(short)1 else 3,overflow=TextOverflow.Ellipsis,color=Color(0xFFF1F5F9))
                                        if(!short)Text(e.start.toString()+(e.end?.let{"–"+it}.orEmpty()),fontSize=9.sp,lineHeight=11.sp,color=Color(0xFFCBD5E1),maxLines=1,overflow=TextOverflow.Ellipsis)
                                        if(cardHeight>90.dp&&e.location.isNotBlank())Text(e.location,fontSize=10.sp,lineHeight=12.sp,color=Color(0xFFB6C3D7),maxLines=3,overflow=TextOverflow.Ellipsis,modifier=Modifier.padding(top=3.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun EventEditor(e:Event,events:List<Event>,onClose:()->Unit,onSave:(Event)->Unit){
    var title by remember(e.id){mutableStateOf(e.title)}
    var date by remember(e.id){mutableStateOf(e.date.toString())}
    var start by remember(e.id){mutableStateOf(e.start.toString())}
    var end by remember(e.id){mutableStateOf(e.end?.toString().orEmpty())}
    var category by remember(e.id){mutableStateOf(e.category)}
    var location by remember(e.id){mutableStateOf(e.location)}
    var notes by remember(e.id){mutableStateOf(e.notes)}
    var error by remember(e.id){mutableStateOf("")}
    val draft=runCatching{e.copy(title=title,date=LocalDate.parse(date),start=LocalTime.parse(start),end=end.takeIf{it.isNotBlank()}?.let{LocalTime.parse(it)},category=category,location=location,notes=notes)}.getOrNull()
    ModalBottomSheet(onDismissRequest=onClose){
        Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()).navigationBarsPadding()){
            Text("Event editor",fontSize=24.sp,fontWeight=FontWeight.Bold)
            OutlinedTextField(title,{title=it},label={Text("Title")},modifier=Modifier.fillMaxWidth())
            OutlinedTextField(date,{date=it},label={Text("Date (YYYY-MM-DD)")},modifier=Modifier.fillMaxWidth())
            Row{OutlinedTextField(start,{start=it},label={Text("Start")},modifier=Modifier.weight(1f));Spacer(Modifier.width(8.dp));OutlinedTextField(end,{end=it},label={Text("End (optional)")},modifier=Modifier.weight(1f))}
            Row(Modifier.horizontalScroll(rememberScrollState())){Category.entries.forEach{c->FilterChip(category==c,{category=c},{Text(c.name)});Spacer(Modifier.width(4.dp))}}
            OutlinedTextField(location,{location=it},label={Text("Location")},modifier=Modifier.fillMaxWidth())
            OutlinedTextField(notes,{notes=it},label={Text("Notes")},modifier=Modifier.fillMaxWidth())
            Text("Live preview",Modifier.padding(top=12.dp),color=muted);draft?.let{EventCard(it,Modifier.fillMaxWidth().height(80.dp)) {}}
            if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
            Button(onClick={if(draft==null)error="Check date and time formats." else{val problem=validate(draft,events);if(problem!=null)error=problem else onSave(draft)}},modifier=Modifier.fillMaxWidth().padding(top=12.dp)){Text("Save event")}
        }
    }
}
