package com.vuelty.travel

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class LodgingOperation { IMPORT, EXPORT }
private sealed interface LodgingReview {
    data class Import(val selection:TripSafImportExport.NativeLodgingImport):LodgingReview
    data class Export(val selection:TripSafImportExport.NativeLodgingExport.Ready):LodgingReview
}

/** Active-trip local document transfer. Picker/approval state is deliberately not saved across
 * disposal/recreation. Only a reviewed, explicitly selected source and newly created copy can write. */
@Composable
internal fun TripNativeLodgingEntry(context:Context,repository:TripRepository,tripId:String,
    enabled:Boolean,onImported:()->Unit,documentAccess:TripSafDocumentAccess?=null) {
    key(tripId) {
        val language=LocalConfiguration.current.locales[0].language
        fun word(en:String,he:String,es:String)=when(language){"iw","he"->he;"es"->es;else->en}
        val documents=remember(context,documentAccess){documentAccess?:TripSafDocuments(context)}
        val transfer=remember(documents,repository){TripSafImportExport(documents,repository,TripSafLocalCodecs.all)}
        val scope=rememberCoroutineScope()
        val latestEnabled by rememberUpdatedState(enabled)
        val latestImported by rememberUpdatedState(onImported)
        var menu by remember{mutableStateOf(false)}
        var opening by remember{mutableStateOf<LodgingOperation?>(null)}
        var saving by remember{mutableStateOf<LodgingReview.Export?>(null)}
        var review by remember{mutableStateOf<LodgingReview?>(null)}
        var busy by remember{mutableStateOf(false)}
        var status by remember{mutableStateOf<String?>(null)}
        val unavailable=word("This file cannot be reviewed for this trip.","לא ניתן לבדוק את הקובץ עבור טיול זה.","No se puede revisar este archivo para este viaje.")
        val stale=word("The file or trip changed. Review again.","הקובץ או הטיול השתנו. יש לבדוק מחדש.","El archivo o el viaje cambió. Revisa de nuevo.")
        val uncertain=word("Could not verify the result. Check before trying again.","לא ניתן לאמת את התוצאה. יש לבדוק לפני ניסיון נוסף.","No se pudo verificar el resultado. Compruébalo antes de intentar de nuevo.")
        fun blocked(reason:TripNativeLodgingTransfer.Block)=when(reason){
            TripNativeLodgingTransfer.Block.INVALID_DOCUMENT_OR_TRIP->unavailable
            TripNativeLodgingTransfer.Block.UNSUPPORTED_LODGING->word("The file contains lodging details that need separate review.","בקובץ יש פרטי לינה הדורשים בדיקה נפרדת.","El archivo contiene alojamientos que necesitan revisión por separado.")
            TripNativeLodgingTransfer.Block.CONFLICT->word("Lodging conflicts with the trip. No changes made.","הלינה מתנגשת עם הטיול. לא בוצעו שינויים.","El alojamiento entra en conflicto con el viaje. No hubo cambios.")
            TripNativeLodgingTransfer.Block.INCARNATION_REQUIRED->word("Reopen this trip before importing.","יש לפתוח את הטיול מחדש לפני הייבוא.","Vuelve a abrir este viaje antes de importar.")
            TripNativeLodgingTransfer.Block.DOCUMENT_ONLY_LODGING->word("The file contains lodging not saved in this trip. Review it before exporting.","בקובץ יש לינה שאינה שמורה בטיול. יש לבדוק לפני הייצוא.","El archivo contiene alojamientos no guardados en el viaje. Revísalos antes de exportar.")
        }
        fun work(verify:Boolean=false,refreshOnUncertain:Boolean=false,action:suspend ()->Unit){
            busy=true;status=null
            scope.launch {
                try{action()}
                catch(c:CancellationException){throw c}
                catch(_:Exception){review=null;status=if(verify)uncertain else unavailable;if(refreshOnUncertain)latestImported()}
                finally{busy=false}
            }
        }
        val pickers=rememberTripDocumentPickers(onSource={picked->
            val operation=opening;opening=null
            if(picked!=null&&operation!=null&&latestEnabled&&!busy&&review==null&&saving==null){
                work {
                    val result=withContext(Dispatchers.IO){
                        val source=documents.read(picked)
                        when(operation){
                            LodgingOperation.IMPORT->transfer.prepareNativeLodgingImport(source,tripId)?.let{LodgingReview.Import(it)}
                            LodgingOperation.EXPORT->transfer.prepareNativeLodgingExportCopy(source,tripId)
                        }
                    }
                    if(!latestEnabled)status=stale
                    else when(result){
                        is LodgingReview.Import->{
                            when(val plan=result.selection.review){
                                is TripNativeLodgingTransfer.ImportReview.Blocked->status=blocked(plan.reason)
                                is TripNativeLodgingTransfer.ImportReview.Ready->review=result
                            }
                        }
                        is TripSafImportExport.NativeLodgingExport.Ready->review=LodgingReview.Export(result)
                        is TripSafImportExport.NativeLodgingExport.Blocked->status=blocked(result.reason)
                        else->status=unavailable
                    }
                }
            }
        },onDestination={destination->
            val selected=saving;saving=null
            if(destination!=null&&selected!=null&&latestEnabled&&!busy&&review===selected){
                review=null
                work(verify=true){
                    val result=withContext(Dispatchers.IO){
                        transfer.exportReviewedNativeLodgingCopy(selected.selection,selected.selection.approvalKey,destination)
                    }
                    status=when(result){
                        TripSafBytes.Result.EXPORTED->word("Copy saved.","העותק נשמר.","Copia guardada.")
                        TripSafBytes.Result.STALE->stale
                        TripSafBytes.Result.DESTINATION_NOT_EMPTY,TripSafBytes.Result.INVALID->word("Choose a new empty file. The original was not written.","יש לבחור קובץ חדש וריק. הקובץ המקורי לא נכתב.","Elige un archivo nuevo y vacío. No se escribió en el original.")
                        TripSafBytes.Result.UNCERTAIN->uncertain
                    }
                }
            }else if(selected!=null){review=null;if(destination!=null)status=stale}
        })
        fun pick(operation:LodgingOperation){
            if(!latestEnabled||busy||opening!=null||saving!=null||review!=null)return
            menu=false;status=null;opening=operation
            try{pickers.open()}catch(_:Exception){opening=null;status=unavailable}
        }
        TextButton(enabled=enabled&&!busy&&opening==null&&saving==null&&review==null,
            modifier=Modifier.testTag("trip-lodging-transfer-open"),onClick={status=null;menu=true}){
            Text(word("Lodging import / export","ייבוא וייצוא לינה","Importar / exportar alojamiento"))
        }
        status?.let{Text(it,Modifier.testTag("trip-lodging-transfer-status").semantics{liveRegion=LiveRegionMode.Polite})}
        if(menu)AlertDialog(onDismissRequest={menu=false},
            title={Text(word("Lodging","לינה","Alojamiento"))},
            text={Column{
                Text(word("Choose an Excel or CSV file for this trip.","יש לבחור קובץ Excel או CSV עבור הטיול.","Elige un archivo Excel o CSV de este viaje."))
                TextButton(enabled=enabled,modifier=Modifier.testTag("trip-lodging-import"),onClick={pick(LodgingOperation.IMPORT)}){
                    Text(word("Import lodging","ייבוא לינה","Importar alojamiento"))
                }
                TextButton(enabled=enabled,modifier=Modifier.testTag("trip-lodging-export"),onClick={pick(LodgingOperation.EXPORT)}){
                    Text(word("Export lodging to a copy","ייצוא לינה לעותק","Exportar alojamiento a una copia"))
                }
            }},
            confirmButton={TextButton(onClick={menu=false}){Text(word("Cancel","ביטול","Cancelar"))}})
        if(busy)AlertDialog(onDismissRequest={},title={Text(word("Checking","בודקת","Comprobando"))},
            text={LinearProgressIndicator(Modifier.fillMaxWidth())},confirmButton={})
        val selected=review
        if(selected!=null&&!busy&&saving==null){
            val plan=(selected as? LodgingReview.Import)?.selection?.review as? TripNativeLodgingTransfer.ImportReview.Ready
            val export=(selected as? LodgingReview.Export)?.selection
            val stays=plan?.additions?:export?.review?.workbook?.extras?.stays?.mapNotNull(TripSyncExtras::nativeStay).orEmpty()
            val canConfirm=enabled&&(export!=null||plan?.canCommit==true)
            AlertDialog(onDismissRequest={review=null},
                title={Text(if(export!=null)word("Review lodging copy","בדיקת עותק הלינה","Revisar copia de alojamiento")
                    else word("Review lodging import","בדיקת ייבוא לינה","Revisar importación de alojamiento"))},
                text={Column(Modifier.heightIn(max=340.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)){
                    if(plan!=null){
                        Text(word("New: ${plan.additions.size} · Unchanged: ${plan.unchanged.size}","חדשים: ${plan.additions.size} · ללא שינוי: ${plan.unchanged.size}","Nuevos: ${plan.additions.size} · Sin cambios: ${plan.unchanged.size}"),
                            Modifier.testTag("trip-lodging-review-count"))
                        Text(word("Only new lodging is added. Existing stays and the file stay unchanged.","רק לינה חדשה תתווסף. הלינה הקיימת והקובץ לא ישתנו.","Solo se añadirá alojamiento nuevo. Se conservarán los existentes y el archivo."))
                    }else Text(word("Saved stays: ${stays.size}","מקומות לינה שמורים: ${stays.size}","Alojamientos guardados: ${stays.size}"),Modifier.testTag("trip-lodging-review-count"))
                    stays.forEach{stay->
                        Text(stay.name,style=MaterialTheme.typography.titleSmall)
                        Text("${stay.checkIn} – ${stay.checkOut}")
                        if(stay.address.isNotBlank())Text(stay.address)
                        if(stay.reference.isNotBlank())Text(stay.reference)
                    }
                    if(export!=null)Text(word("Choose a new file. The selected original is not overwritten.","יש לבחור קובץ חדש. הקובץ המקורי לא יידרס.","Elige un archivo nuevo. No se sobrescribirá el original."))
                }},
                confirmButton={TextButton(enabled=canConfirm,modifier=Modifier.testTag("trip-lodging-review-confirm"),onClick={
                    if(!latestEnabled||busy||review!==selected)return@TextButton
                    if(export!=null){
                        saving=selected as LodgingReview.Export
                        try{pickers.create(export.source.format,"Vuelty-lodging-copy")}
                        catch(_:Exception){saving=null;review=null;status=unavailable}
                    }else if(plan?.canCommit==true&&selected is LodgingReview.Import){
                        review=null
                        work(verify=true,refreshOnUncertain=true){
                            val result=withContext(Dispatchers.IO){transfer.commitReviewedNativeLodgingImport(selected.selection,plan.approvalKey)}
                            status=when(result){
                                TripNativeLodgingTransfer.Result.COMMITTED->word("Lodging added.","הלינה נוספה.","Alojamiento añadido.")
                                TripNativeLodgingTransfer.Result.NO_CHANGE->word("No new lodging.","אין לינה חדשה.","No hay alojamiento nuevo.")
                                TripNativeLodgingTransfer.Result.STALE->stale
                                TripNativeLodgingTransfer.Result.INVALID,TripNativeLodgingTransfer.Result.BLOCKED->unavailable
                            }
                            if(result==TripNativeLodgingTransfer.Result.COMMITTED)latestImported()
                        }
                    }
                }){Text(if(export!=null)word("Choose new file","בחירת קובץ חדש","Elegir archivo nuevo")
                    else word("Add lodging","הוספת לינה","Añadir alojamiento"))}},
                dismissButton={TextButton(modifier=Modifier.testTag("trip-lodging-review-cancel"),onClick={review=null}){
                    Text(word("Close","סגירה","Cerrar"))
                }})
        }
    }
}
