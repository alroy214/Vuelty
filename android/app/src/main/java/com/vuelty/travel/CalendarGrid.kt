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

@Composable internal fun CalendarGrid(days:List<LocalDate>,events:List<Event>,stays:List<Stay>,trip:Trip,zoom:Float,onEvent:(Event)->Unit,onStay:(Stay)->Unit,onDay:(LocalDate)->Unit,onSlot:(LocalDate,LocalTime)->Unit,onDragging:(Boolean)->Unit,onMove:(Event)->Unit){
    val density=LocalDensity.current
    val shown=events.filter{it.date in days}
    val firstHour=0
    val lastHour=24
    val hours=24
    val rail=42.dp
    val scroll=rememberScrollState()
    val currentMove by rememberUpdatedState(onMove)
    val currentDragging by rememberUpdatedState(onDragging)
    var dragId by remember{mutableStateOf<String?>(null)}
    var dragDayIndex by remember{mutableIntStateOf(-1)}
    BoxWithConstraints(Modifier.fillMaxSize()){
        val colWidth=(maxWidth-rail)/days.size
        val hourHeight=52.dp*zoom
        val hourPx=with(density){hourHeight.toPx()}
        val colPx=with(density){colWidth.toPx()}
        var positioned by rememberSaveable{mutableStateOf(false)}
        LaunchedEffect(Unit){if(!positioned){scroll.scrollTo((hourPx*minOf(8,shown.minOfOrNull{it.start.hour}?:8)).roundToInt());positioned=true}}
        Column(Modifier.fillMaxSize()){
            Row(Modifier.fillMaxWidth().background(navy).height(44.dp),verticalAlignment=Alignment.CenterVertically){
                Box(Modifier.width(rail),contentAlignment=Alignment.Center){Text("Local",fontSize=10.sp,color=muted)}
                days.forEach{d->
                    Column(Modifier.width(colWidth).fillMaxHeight().clickable(enabled=d in trip.start..trip.end){onDay(d)},horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
                        Text(d.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT,Locale.getDefault()),color=muted,fontSize=10.sp,lineHeight=12.sp)
                        Text(d.dayOfMonth.toString(),style=MaterialTheme.typography.titleLarge,color=if(d in trip.start..trip.end)VueltyColors.Text else muted.copy(alpha=.65f))
                    }
                }
            }
            Row(Modifier.fillMaxWidth().height(30.dp).background(navy),verticalAlignment=Alignment.CenterVertically){
                Box(Modifier.width(rail),contentAlignment=Alignment.Center){Icon(Icons.Default.Hotel,"Stays",Modifier.size(15.dp),tint=muted)}
                var i=0
                while(i<days.size){
                    val d=days[i]
                    val stay=stays.firstOrNull{d>=it.checkIn&&d<it.checkOut}
                    var span=1
                    if(stay!=null)while(i+span<days.size&&days[i+span]>=stay.checkIn&&days[i+span]<stay.checkOut)span++
                    val label=stay
                    Box(Modifier.width(colWidth*span).fillMaxHeight().padding(horizontal=1.dp,vertical=2.dp)){
                        if(label!=null)Box(Modifier.fillMaxSize().clip(RoundedCornerShape(5.dp)).background(VueltyColors.Selection).clickable{onStay(label)}.padding(horizontal=4.dp),contentAlignment=Alignment.Center){
                            Text(label.name,fontSize=10.sp,lineHeight=12.sp,fontWeight=FontWeight.SemiBold,color=VueltyColors.Text,maxLines=1,overflow=TextOverflow.Ellipsis)
                        }
                    }
                    i+=span
                }
            }
            HorizontalDivider(color=slate)
            Row(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll,enabled=dragId==null)){
                Box(Modifier.width(rail).height(hourHeight*hours)){
                    (firstHour until lastHour).forEach{hr->Text("%02d:00".format(hr),fontSize=10.sp,lineHeight=12.sp,color=muted,modifier=Modifier.offset(y=hourHeight*(hr-firstHour)).padding(top=2.dp,end=4.dp).align(Alignment.TopEnd))}
                }
                days.forEachIndexed{dayIndex,d->
                    Box(Modifier.width(colWidth).height(hourHeight*hours).zIndex(if(dragDayIndex==dayIndex)1f else 0f).border(.5.dp,slate)){
                        Column{
                            repeat(hours*2){slot->
                                val t=LocalTime.of(firstHour+slot/2,(slot%2)*30)
                                Box(Modifier.fillMaxWidth().height(hourHeight/2).clickable(enabled=d in trip.start..trip.end){onSlot(d,t)}.semantics{contentDescription="Add event at $d $t"}){
                                    HorizontalDivider(color=if(slot%2==0)slate.copy(alpha=.65f) else slate.copy(alpha=.24f),thickness=.5.dp)
                                }
                            }
                        }
                        shown.filter{it.date==d}.forEach{e->
                            val start=e.start.minutes()
                            val end=e.end?.minutes()?:minOf(start+30,1440)
                            if(end>start){
                                val cardHeight=hourHeight*((end-start)/60f)
                                val short=cardHeight<42.dp||colWidth<54.dp
                                val c=e.category.tint()
                                var dragX by remember(e.id){mutableFloatStateOf(0f)}
                                var dragY by remember(e.id){mutableFloatStateOf(0f)}
                                var dragging by remember(e.id){mutableStateOf(false)}
                                val dragModifier=if(e.locked)Modifier else Modifier.pointerInput(e,days,hourPx,colPx){
                                    detectDragGesturesAfterLongPress(
                                        onDragStart={dragX=0f;dragY=0f;dragging=true;dragId=e.id;dragDayIndex=dayIndex;currentDragging(true)},
                                        onDragCancel={dragX=0f;dragY=0f;dragging=false;dragId=null;dragDayIndex=-1;currentDragging(false)},
                                        onDragEnd={
                                            val candidate=proposedDrag(e,days,dayIndex,dragX,dragY,colPx,hourPx,trip)
                                            dragX=0f;dragY=0f;dragging=false;dragId=null;dragDayIndex=-1;currentDragging(false)
                                            if(candidate!=null&&candidate!=e)currentMove(candidate)
                                        }
                                    ){change,amount->change.consume();dragX+=amount.x;dragY+=amount.y}
                                }
                                Box(Modifier.offset(y=hourHeight*((start-firstHour*60)/60f)).zIndex(if(dragging)2f else 0f).offset{IntOffset(if(dragging)dragX.roundToInt() else 0,if(dragging)dragY.roundToInt() else 0)}.padding(horizontal=1.dp).width(colWidth-2.dp).height(cardHeight).then(dragModifier).clip(RoundedCornerShape(7.dp)).background(c.copy(alpha=if(dragging).27f else .13f)).border(.8.dp,c.copy(alpha=.35f),RoundedCornerShape(7.dp)).clickable{onEvent(e)}){
                                    Row(Modifier.fillMaxSize()){
                                        Box(Modifier.width(3.dp).fillMaxHeight().background(c))
                                        Column(Modifier.weight(1f).padding(horizontal=4.dp,vertical=if(short)1.dp else 4.dp)){
                                        Text(e.title,fontSize=if(short)10.sp else 11.sp,lineHeight=if(short)11.sp else 13.sp,fontWeight=FontWeight.SemiBold,maxLines=if(short)1 else 3,overflow=TextOverflow.Ellipsis,color=VueltyColors.Text)
                                        if(!short)Text(if(dragging)(proposedDrag(e,days,dayIndex,dragX,dragY,colPx,hourPx,trip)?.start?:e.start).toString() else e.start.toString()+(e.end?.let{"–"+it}.orEmpty()),fontSize=9.sp,lineHeight=11.sp,color=VueltyColors.Secondary,maxLines=1,overflow=TextOverflow.Ellipsis)
                                        if(cardHeight>90.dp&&e.location.isNotBlank())Text(e.location,fontSize=10.sp,lineHeight=12.sp,color=VueltyColors.Secondary,maxLines=3,overflow=TextOverflow.Ellipsis,modifier=Modifier.padding(top=3.dp))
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
}
@Composable internal fun EventCard(e:Event,modifier:Modifier,onClick:()->Unit){
    val c=e.category.tint()
    Box(modifier.clip(RoundedCornerShape(10.dp)).background(c.copy(alpha=.13f)).border(1.dp,c.copy(alpha=.35f),RoundedCornerShape(10.dp)).clickable(onClick=onClick).padding(10.dp)){
        Column{Text(e.start.toString()+(e.end?.let{"–"+it}.orEmpty()),fontSize=10.sp,color=c,maxLines=1);Text(e.title,fontSize=12.sp,fontWeight=FontWeight.SemiBold,maxLines=3);if(e.location.isNotBlank())Text(e.location,color=muted,fontSize=10.sp,maxLines=1)}
    }
}
