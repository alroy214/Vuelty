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
