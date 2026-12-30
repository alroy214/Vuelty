package com.vuelty.travel

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.ZoneOffset

/** Local-only explicit timing review; no provider session or network is involved. */
@Composable
internal fun NativePlanTimingEntry(repository:TripRepository,tripId:String,event:Event,revision:Long,
    onSave:(NativePlanTimingReview.Ready,ZoneOffset,ZoneOffset)->Unit){
    var state by remember(repository,tripId,event,revision){mutableStateOf<NativePlanTimingReview>(NativePlanTimingReview.Unavailable)}
    var open by remember(repository,tripId,event,revision){mutableStateOf(false)}
    LaunchedEffect(repository,tripId,event,revision){
        state=withContext(Dispatchers.IO){repository.nativePlanTimingReview(tripId,event,revision)}
    }
    when(val current=state){
        NativePlanTimingReview.Unavailable -> Unit
        NativePlanTimingReview.NeedsZone -> Text(stringResource(R.string.native_calendar_timing_zone_required))
        NativePlanTimingReview.NeedsEnd -> Text(stringResource(R.string.native_calendar_timing_end_required))
        NativePlanTimingReview.InvalidClock -> Text(stringResource(R.string.native_calendar_timing_invalid))
        is NativePlanTimingReview.Ready -> {
            TextButton(onClick={open=true},modifier=Modifier.testTag("native-plan-timing-review")){
                Text(stringResource(R.string.native_calendar_timing_review))
            }
            if(open){
                var start by remember(current){mutableStateOf(current.startOffsets.singleOrNull())}
                var end by remember(current){mutableStateOf(current.endOffsets.singleOrNull())}
                val a=start;val b=end
                val interval=if(a!=null&&b!=null)current.interval(a,b)else null
                AlertDialog(onDismissRequest={open=false},
                    title={Text(stringResource(R.string.native_calendar_timing_review))},
                    text={Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
                        Text(current.event.title)
                        Text(current.event.date.toString()+" · "+current.zone.id)
                        Text(stringResource(R.string.native_calendar_timing_start,current.event.start.toString()))
                        current.startOffsets.forEach{offset->Row{
                            RadioButton(selected=start==offset,onClick={start=offset})
                            Text(offset.id)
                        }}
                        Text(stringResource(R.string.native_calendar_timing_end,current.event.end.toString()))
                        current.endOffsets.forEach{offset->Row{
                            RadioButton(selected=end==offset,onClick={end=offset})
                            Text(offset.id)
                        }}
                        Text(stringResource(R.string.native_calendar_timing_local_only))
                    }},
                    confirmButton={TextButton(enabled=interval!=null,onClick={
                        if(a!=null&&b!=null&&interval!=null){open=false;onSave(current,a,b)}
                    },modifier=Modifier.testTag("native-plan-timing-save")){Text(stringResource(R.string.native_calendar_timing_save))}},
                    dismissButton={TextButton(onClick={open=false}){Text(stringResource(android.R.string.cancel))}})
            }
        }
    }
}
