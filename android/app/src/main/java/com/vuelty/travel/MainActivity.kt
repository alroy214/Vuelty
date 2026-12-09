package com.vuelty.travel

import android.os.Bundle
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.*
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
private fun load(ctx:Context):List<Event> = runCatching {
    val raw=ctx.getSharedPreferences("vuelty",0).getString("events",null)?:return demoEvents()
    val arr=JSONArray(raw)
    (0 until arr.length()).map { val o=arr.getJSONObject(it); Event(o.getString("id"),o.getString("title"),LocalDate.parse(o.getString("date")),LocalTime.parse(o.getString("start")),o.getString("end").takeIf{it.isNotBlank()}?.let{LocalTime.parse(it)},Category.valueOf(o.getString("category")),o.getString("location"),o.getString("notes"),o.getBoolean("locked")) }
}.getOrElse{demoEvents()}
class MainActivity:ComponentActivity(){
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState);enableEdgeToEdge()
        setContent{MaterialTheme(colorScheme=darkColorScheme(primary=Color(0xFF818CF8),background=navy,surface=slate,onSurface=Color.White)){Vuelty(this)}}
    }
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun Vuelty(ctx:Context){
    var events by remember{mutableStateOf(load(ctx))}
    var tab by remember{mutableIntStateOf(0)}
    var timeline by remember{mutableStateOf(false)}
    var day by remember{mutableStateOf(referenceDate)}
    var detail by remember{mutableStateOf<Event?>(null)}
    var edit by remember{mutableStateOf<Event?>(null)}
    var sheet by remember{mutableStateOf("")}
    var input by remember{mutableStateOf("")}
    var notice by remember{mutableStateOf("")}
    var undo by remember{mutableStateOf<List<Event>?>(null)}
    fun commit(next:List<Event>){
        val arr=JSONArray();next.forEach{arr.put(it.json())}
        if(ctx.getSharedPreferences("vuelty",0).edit().putString("events",arr.toString()).commit()){undo=events;events=next;notice="Saved on this device"}else notice="Save failed"
    }
    fun newEvent(){edit=Event(title="",date=day,start=LocalTime.of(12,0),end=LocalTime.of(13,0),category=Category.SIGHTSEEING)}
    val referenceDays=(0L..3L).map{referenceDate.plusDays(it)}
    val days=(referenceDays+events.map{it.date}).distinct().sorted()
    Scaffold(containerColor=navy,bottomBar={
        NavigationBar(containerColor=slate){
            listOf("Schedule","Explore","Map","AI Import").forEachIndexed{i,label->
                NavigationBarItem(selected=tab==i,onClick={tab=i},icon={Icon(when(i){0->Icons.Default.CalendarMonth;1->Icons.Default.Explore;2->Icons.Default.Map;else->Icons.Default.AutoAwesome},null)},label={Text(label,fontSize=11.sp)})
            }
        }
    }){padding->
        Column(Modifier.fillMaxSize().padding(padding).padding(horizontal=12.dp)){
            Row(Modifier.fillMaxWidth().padding(vertical=12.dp),verticalAlignment=Alignment.CenterVertically){
                Box(Modifier.size(32.dp).background(Brush.linearGradient(listOf(Color(0xFF3B82F6),Color(0xFF8B5CF6))),RoundedCornerShape(10.dp)),contentAlignment=Alignment.Center){Text("V",fontSize=22.sp,fontWeight=FontWeight.Black,color=Color.White)}
                Spacer(Modifier.width(8.dp));Text("vuelty.",fontSize=24.sp,fontWeight=FontWeight.Bold);Spacer(Modifier.weight(1f))
                IconButton(onClick={sheet="Travel Wallet"}){Icon(Icons.Default.AccountBalanceWallet,"Travel Wallet")}
                IconButton(onClick={sheet="Trip settings"}){Icon(Icons.Default.Settings,"Trip settings")}
            }
            when(tab){
                0->{
                    Row(verticalAlignment=Alignment.CenterVertically){Column(Modifier.weight(1f)){Text("Prague → Berlin",fontWeight=FontWeight.Bold,fontSize=20.sp);Text("Jun 5–8 · Reference itinerary",color=muted,fontSize=12.sp)};Button(onClick={newEvent()}){Text("+ Add")}}
                    Row(Modifier.padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically){
                        FilterChip(!timeline,{timeline=false},{Text("4-Day Grid")});Spacer(Modifier.width(6.dp));FilterChip(timeline,{timeline=true},{Text("Day Timeline")});Spacer(Modifier.weight(1f))
                        IconButton(onClick={undo?.let{commit(it)}},enabled=undo!=null){Icon(Icons.Default.Undo,"Undo")}
                    }
                    if(timeline){
                        Row(Modifier.horizontalScroll(rememberScrollState())){days.forEach{d->FilterChip(day==d,{day=d},{Text(d.toString())});Spacer(Modifier.width(4.dp))}}
                        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())){events.filter{it.date==day}.sortedBy{it.start}.forEach{e->EventCard(e,Modifier.fillMaxWidth().padding(vertical=4.dp).heightIn(min=76.dp)){detail=e}}}
                    }else{Box(Modifier.weight(1f)){CalendarGrid(referenceDays,events,{detail=it},{sheet=it})}}
                    ElevatedCard(onClick={sheet="Co-Pilot"},modifier=Modifier.fillMaxWidth().padding(vertical=8.dp),colors=CardDefaults.elevatedCardColors(containerColor=slate)){
                        Row(Modifier.padding(12.dp),verticalAlignment=Alignment.CenterVertically){Icon(Icons.Default.AutoAwesome,null,tint=Color(0xFFA78BFA));Spacer(Modifier.width(8.dp));Column{Text("3 smart route tips found",fontWeight=FontWeight.SemiBold);Text("Better train · Hostel event · Shorter walk",fontSize=11.sp,color=muted)}}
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
            if(notice.isNotBlank())Text(notice,color=muted,fontSize=12.sp)
        }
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
    edit?.let{e->EventEditor(e,events,onClose={edit=null},onSave={changed->
        if(e.locked&&changed!=e){edit=null;detail=null;notice="Protected event: changes not applied."}
        else{commit(events.filterNot{it.id==changed.id}+changed);day=changed.date;tab=0;timeline=changed.date !in referenceDays;edit=null}
    })}
    if(sheet.isNotEmpty()){
        ModalBottomSheet(onDismissRequest={sheet=""}){
            Column(Modifier.fillMaxWidth().padding(20.dp).navigationBarsPadding()){
                when{
                    sheet.startsWith("Delete:")->{val id=sheet.substringAfter(":");Text("Delete calendar event?",fontSize=22.sp);Text("This does not cancel any external reservation.");Button(onClick={commit(events.filterNot{it.id==id});sheet=""}){Text("Confirm deletion")}}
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
@Composable private fun CalendarGrid(days:List<LocalDate>,events:List<Event>,onEvent:(Event)->Unit,onStay:(String)->Unit){
    val h=52.dp
    Row(Modifier.fillMaxSize().horizontalScroll(rememberScrollState()).verticalScroll(rememberScrollState())){
        Column(Modifier.width(44.dp)){Spacer(Modifier.height(86.dp));(10..22).forEach{Text(it.toString()+":00",fontSize=10.sp,color=muted,modifier=Modifier.height(h))}}
        Column{
            Row{days.forEach{d->Column(Modifier.width(88.dp).height(42.dp),horizontalAlignment=Alignment.CenterHorizontally){Text(d.dayOfWeek.name.take(3),color=muted,fontSize=11.sp);Text(d.dayOfMonth.toString(),fontWeight=FontWeight.Bold,fontSize=19.sp)}}}
            Row(Modifier.height(44.dp)){
                Box(Modifier.width(264.dp).padding(2.dp).background(Category.STAY.tint().copy(alpha=.25f),RoundedCornerShape(6.dp)).clickable{onStay("Onefam Prague")}.padding(8.dp)){Text("Onefam Prague",fontSize=12.sp)}
                Box(Modifier.width(88.dp).padding(2.dp).background(Category.STAY.tint().copy(alpha=.25f),RoundedCornerShape(6.dp)).clickable{onStay("Berlin Hostel")}.padding(4.dp)){Text("Berlin Hostel",fontSize=11.sp)}
            }
            Row{
                days.forEach{d->
                    Box(Modifier.width(88.dp).height(h*12).border(1.dp,slate)){
                        Column{repeat(12){HorizontalDivider(color=slate);Spacer(Modifier.height(h-1.dp))}}
                        events.filter{it.date==d}.forEach{e->
                            val start=e.start.minutes().coerceIn(600,1320)
                            val end=(e.end?.minutes()?:start+30).coerceIn(start,1320)
                            if(e.start.minutes()<1320&&end>600){
                                EventCard(e,Modifier.offset(y=h*((start-600)/60f)).padding(horizontal=2.dp).width(84.dp).height((h*((end-start)/60f)).coerceAtLeast(24.dp))){onEvent(e)}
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
