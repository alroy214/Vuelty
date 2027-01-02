package com.vuelty.travel

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Deliberate export of an exact canonical trip only; no implicit template, sync or upload. */
@Composable
internal fun TripFreshWorkbookEntry(context:Context,repository:TripRepository,tripId:String,enabled:Boolean,
    documentAccess:TripSafDocumentAccess?=null) {
    key(tripId) {
        val language=LocalConfiguration.current.locales[0].language
        fun word(en:String,he:String,es:String)=when(language){"iw","he"->he;"es"->es;else->en}
        val documents=remember(context,documentAccess){documentAccess?:TripSafDocuments(context)}
        val bindings=remember(context){GoogleTripBindingStore.forApp(context)}
        val exporter=remember(documents,repository,bindings){TripFreshWorkbookExport(repository,documents,bindings)}
        val scope=rememberCoroutineScope()
        val latestEnabled by rememberUpdatedState(enabled)
        var choosing by remember{mutableStateOf(false)}
        var review by remember{mutableStateOf<TripFreshWorkbookExport.Review?>(null)}
        var saving by remember{mutableStateOf<TripFreshWorkbookExport.Review?>(null)}
        var busy by remember{mutableStateOf(false)}
        var status by remember{mutableStateOf<String?>(null)}
        val unavailable=word("This trip is not ready for a complete file export.",
            "הטיול עדיין לא מוכן לייצוא מלא.","Este viaje aún no está listo para exportarlo completo.")
        val changed=word("The trip changed. Review the export again.",
            "הטיול השתנה. יש לבדוק את הייצוא מחדש.","El viaje cambió. Revisa la exportación de nuevo.")
        val uncertain=word("Could not verify the saved file. Check it before trying again.",
            "לא ניתן לאמת את הקובץ שנשמר. יש לבדוק לפני ניסיון נוסף.","No se pudo verificar el archivo guardado. Revísalo antes de volver a intentarlo.")
        val pickers=rememberTripDocumentPickers(onSource={},onDestination={destination->
            val selected=saving;saving=null;review=null
            if(destination!=null&&selected!=null&&latestEnabled&&!busy){
                busy=true
                scope.launch {
                    try{
                        val result=withContext(Dispatchers.IO){exporter.writeReviewed(selected,selected.approvalKey,destination)}
                        status=when(result){
                            TripSafBytes.Result.EXPORTED->word("File saved.","הקובץ נשמר.","Archivo guardado.")
                            TripSafBytes.Result.STALE->changed
                            TripSafBytes.Result.INVALID,TripSafBytes.Result.DESTINATION_NOT_EMPTY->
                                word("Choose a new empty file.","יש לבחור קובץ חדש וריק.","Elige un archivo nuevo y vacío.")
                            TripSafBytes.Result.UNCERTAIN->uncertain
                        }
                    }catch(c:CancellationException){throw c}
                    catch(_:Exception){status=uncertain}
                    finally{busy=false}
                }
            }else if(destination!=null&&selected!=null)status=changed
        })
        fun prepare(format:TripDocumentFormat){
            if(!latestEnabled||busy||review!=null||saving!=null)return
            choosing=false;status=null;busy=true
            scope.launch {
                try{
                    val candidate=withContext(Dispatchers.IO){exporter.prepare(tripId,format)}
                    if(!latestEnabled)status=changed
                    else if(candidate==null)status=unavailable
                    else review=candidate
                }catch(c:CancellationException){throw c}
                catch(_:Exception){status=unavailable}
                finally{busy=false}
            }
        }
        TextButton(enabled=enabled&&!busy&&review==null&&saving==null&&!choosing,
            modifier=Modifier.testTag("trip-fresh-xlsx-open"),onClick={
                if(!latestEnabled||busy||review!=null||saving!=null)return@TextButton
                status=null;choosing=true
            }){Text(word("Export trip (Excel / CSV)","ייצוא טיול (Excel / CSV)","Exportar viaje (Excel / CSV)"))}
        if(choosing)AlertDialog(onDismissRequest={choosing=false},title={Text(word("File format","סוג קובץ","Formato de archivo"))},
            text={Column{
                TextButton(enabled=enabled,modifier=Modifier.testTag("trip-fresh-format-xlsx"),
                    onClick={prepare(TripDocumentFormat.XLSX)}){Text("Excel (.xlsx)")}
                TextButton(enabled=enabled,modifier=Modifier.testTag("trip-fresh-format-csv"),
                    onClick={prepare(TripDocumentFormat.CSV)}){Text("CSV (.csv)")}
            }},confirmButton={TextButton(onClick={choosing=false}){Text(word("Cancel","ביטול","Cancelar"))}})
        status?.let{Text(it,Modifier.testTag("trip-fresh-xlsx-status").semantics{liveRegion=LiveRegionMode.Polite})}
        if(busy)AlertDialog(onDismissRequest={},title={Text(word("Preparing file","הכנת קובץ","Preparando el archivo"))},
            text={LinearProgressIndicator(Modifier.fillMaxWidth())},confirmButton={})
        val selected=review
        if(selected!=null&&saving==null&&!busy)AlertDialog(onDismissRequest={review=null},
            title={Text(word("Export trip","ייצוא טיול","Exportar viaje"))},
            text={Column{
                Text(selected.tripTitle)
                if(selected.includesLocalEdits)Text(word("Includes changes saved on this device.",
                    "כולל שינויים שנשמרו במכשיר.","Incluye cambios guardados en este dispositivo."))
                Text(if(selected.format==TripDocumentFormat.XLSX)"Excel (.xlsx)" else "CSV (.csv)")
                Text(word("Event rows: ${selected.eventCount} · Stays: ${selected.stayCount}",
                    "שורות אירועים: ${selected.eventCount} · לינה: ${selected.stayCount}",
                    "Filas de eventos: ${selected.eventCount} · Alojamiento: ${selected.stayCount}"))
                Text(word("Budget: ${selected.budgetCount} · Checklist: ${selected.checklistCount}",
                    "תקציב: ${selected.budgetCount} · משימות: ${selected.checklistCount}",
                    "Presupuesto: ${selected.budgetCount} · Lista: ${selected.checklistCount}"))
            }},
            confirmButton={TextButton(enabled=enabled,modifier=Modifier.testTag("trip-fresh-xlsx-confirm"),onClick={
                if(!latestEnabled||busy||review!==selected||saving!=null)return@TextButton
                saving=selected
                try{pickers.create(selected.format,"Vuelty-trip")}
                catch(_:Exception){saving=null;review=null;status=unavailable}
            }){Text(word("Save new file","שמירת קובץ חדש","Guardar archivo nuevo"))}},
            dismissButton={TextButton(onClick={review=null}){Text(word("Cancel","ביטול","Cancelar"))}})
    }
}
