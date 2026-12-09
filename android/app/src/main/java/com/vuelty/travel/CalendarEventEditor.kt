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
@Composable internal fun EventEditor(e:Event,events:List<Event>,onClose:()->Unit,onSave:(Event)->Unit){
    val context=LocalContext.current
    var title by rememberSaveable(e.id){mutableStateOf(e.title)}
    var date by rememberSaveable(e.id){mutableStateOf(e.date.toString())}
    var start by rememberSaveable(e.id){mutableStateOf(e.start.toString())}
    var end by rememberSaveable(e.id){mutableStateOf(e.end?.toString().orEmpty())}
    var category by rememberSaveable(e.id){mutableStateOf(e.category)}
    var location by rememberSaveable(e.id){mutableStateOf(e.location)}
    var notes by rememberSaveable(e.id){mutableStateOf(e.notes)}
    var error by rememberSaveable(e.id){mutableStateOf("")}
    val draft=runCatching{e.copy(title=title,date=LocalDate.parse(date),start=LocalTime.parse(start),end=end.takeIf{it.isNotBlank()}?.let{LocalTime.parse(it)},category=category,location=location,notes=notes)}.getOrNull()
    ModalBottomSheet(onDismissRequest=onClose){
        Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()).navigationBarsPadding()){
            Text(if(e.title.isBlank())"New event" else "Edit event",fontSize=22.sp,fontWeight=FontWeight.Bold)
            OutlinedTextField(title,{title=it},label={Text("Title")},modifier=Modifier.fillMaxWidth())
            OutlinedButton(onClick={
                val d=LocalDate.parse(date)
                DatePickerDialog(context,{_,year,month,dayOfMonth->date=LocalDate.of(year,month+1,dayOfMonth).toString()},d.year,d.monthValue-1,d.dayOfMonth).show()
            },modifier=Modifier.fillMaxWidth()){Icon(Icons.Default.CalendarMonth,null);Spacer(Modifier.width(8.dp));Text(LocalDate.parse(date).format(DateTimeFormatter.ofPattern("EEE, MMM d, yyyy",Locale.getDefault())))}
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically){
                OutlinedButton(onClick={val t=LocalTime.parse(start);TimePickerDialog(context,{_,h,m->start=LocalTime.of(h,m).toString()},t.hour,t.minute,true).show()},modifier=Modifier.weight(1f)){Text("Start  "+start)}
                OutlinedButton(onClick={val t=LocalTime.parse(end.ifBlank{start});TimePickerDialog(context,{_,h,m->end=LocalTime.of(h,m).toString()},t.hour,t.minute,true).show()},modifier=Modifier.weight(1f)){Text(if(end.isBlank())"Set end" else "End  "+end)}
                if(end.isNotBlank())IconButton(onClick={end=""}){Icon(Icons.Default.Close,"Clear end time")}
            }
            Row(Modifier.horizontalScroll(rememberScrollState())){Category.entries.forEach{c->FilterChip(category==c,{category=c},{Text(c.name)});Spacer(Modifier.width(4.dp))}}
            OutlinedTextField(location,{location=it},label={Text("Location")},modifier=Modifier.fillMaxWidth())
            OutlinedTextField(notes,{notes=it},label={Text("Notes")},modifier=Modifier.fillMaxWidth())
            if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
            Button(onClick={if(draft==null)error="Check date and time formats." else{val problem=validate(draft,events);if(problem!=null)error=problem else onSave(draft)}},modifier=Modifier.fillMaxWidth().padding(top=12.dp)){Text("Save event")}
        }
    }
}
