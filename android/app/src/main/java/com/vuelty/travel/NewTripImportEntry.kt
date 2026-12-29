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
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Real local document picker → exact read-only review → one explicit local commit.
 * Local SAF remains unchanged; a debug-only provider entry can reuse the same review.
 * No remote write to the user's source document. */
@Composable
internal fun NewTripImportEntry(context:Context,repository:TripRepository,enabled:Boolean,
    onWorkingChanged:(Boolean)->Unit,onImported:(String)->Unit) {
    val language=LocalConfiguration.current.locales[0].language
    fun word(en:String,he:String,es:String)=when(language){"iw","he"->he;"es"->es;else->en}
    val api=remember(context,repository) {
        val documents=TripSafDocuments(context)
        documents to TripSafImportExport(documents,repository,TripSafLocalCodecs.all)
    }
    val scope=rememberCoroutineScope()
    val latestEnabled by rememberUpdatedState(enabled)
    val latestWorking by rememberUpdatedState(onWorkingChanged)
    val latestImported by rememberUpdatedState(onImported)
    var picking by remember { mutableStateOf(false) }
    var driveWorking by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var selection by remember { mutableStateOf<TripSafImportExport.NewImport?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val unavailable=word("Could not import this file. Choose a valid trip workbook not already linked.",
        "לא ניתן לייבא את הקובץ. יש לבחור חוברת טיול תקינה שאינה מקושרת כבר.",
        "No se pudo importar. Elige un archivo de viaje válido que no esté vinculado.")
    val verify=word("Could not confirm import. Refresh your trips before trying again.",
        "לא ניתן לאשר את הייבוא. יש לרענן את הטיולים לפני ניסיון נוסף.",
        "No se pudo confirmar la importación. Actualiza los viajes antes de intentarlo de nuevo.")
    LaunchedEffect(picking,busy,selection,driveWorking) { latestWorking(picking||busy||selection!=null||driveWorking) }
    DisposableEffect(Unit) { onDispose { latestWorking(false) } }
    val pickers=rememberTripDocumentPickers(onSource={ picked ->
        picking=false
        if(picked!=null&&latestEnabled&&!busy&&!driveWorking&&selection==null) {
            busy=true;error=null
            scope.launch {
                try {
                    selection=withContext(Dispatchers.IO) {
                        api.second.prepareNewImport(api.first.read(picked))
                    }
                    if(selection==null)error=unavailable
                } catch(c:CancellationException){throw c}
                  catch(_:Exception){error=unavailable}
                finally { busy=false }
            }
        }
    },onDestination={})
    OutlinedButton(onClick={ if(latestEnabled&&!picking&&!busy&&!driveWorking&&selection==null){
        error=null;picking=true;latestWorking(true)
        try{pickers.open()}catch(_:Exception){picking=false;latestWorking(false);error=unavailable}
    }},enabled=enabled&&!picking&&!busy&&!driveWorking&&selection==null,
        modifier=Modifier.fillMaxWidth().testTag("trip-home-import-workbook")) {
        Text(word("Import Excel or CSV","ייבוא Excel או CSV","Importar Excel o CSV"))
    }
    error?.let { Text(it,color=MaterialTheme.colorScheme.error) }
    GoogleTripDriveImportEntry(context,repository,enabled&&!picking&&!busy&&selection==null,
        onWorkingChanged={working -> driveWorking=working;if(working)latestWorking(true)},
        onImported=latestImported)
    val selected=selection
    if(selected!=null){
        val review=selected.review
        val trip=review.draft.proposal.merged.core.trip
        NewTripImportReviewDialog(review,enabled,busy,onConfirm={
            if(latestEnabled&&!busy&&selection===selected){
                busy=true;error=null
                scope.launch {
                    try{
                        val committed=withContext(Dispatchers.IO){
                            api.second.commitReviewedNewImport(selected,review.approvalKey)
                        }
                        selection=null
                        if(committed==TripSyncCanonicalResult.COMMITTED)latestImported(trip.tripUid)
                        else error=verify
                    }catch(c:CancellationException){throw c}
                     catch(_:Exception){selection=null;error=verify}
                    finally{busy=false}
                }
            }
        },onCancel={if(!busy)selection=null})
    }
}

/** Same exact per-row review UI for local and provider-selected import. No writes here. */
@Composable
internal fun NewTripImportReviewDialog(review:NewTripImportReview,enabled:Boolean,busy:Boolean,
    onConfirm:()->Unit,onCancel:()->Unit,refresh:Boolean=false,previous:TripSyncIntegration.Workbook?=null) {
    val language=LocalConfiguration.current.locales[0].language
    fun word(en:String,he:String,es:String)=when(language){"iw","he"->he;"es"->es;else->en}
    val book=review.draft.proposal.merged
    val trip=book.core.trip
    val projections=review.projection.rows.associate { (it.section to it.rowUid) to TripSyncProjection.valueOf(it.projection) }
    val pending=projections.values.count { it.name.startsWith("PENDING_") }
    fun outcome(section:String,id:String):String=when(projections.getValue(section to id)){
        TripSyncProjection.CANONICAL -> word("Saved in the plan","יישמר בתוכנית","Se guardará en el plan")
        TripSyncProjection.PROJECTED_EVENT -> if(refresh)word("Will appear in calendar","יופיע ביומן","Aparecerá en el calendario") else word("Added to calendar","יתווסף ליומן","Se añadirá al calendario")
        TripSyncProjection.PENDING_TRIP_DETAILS -> word("Saved in the plan; trip details need review","יישמר בתוכנית; יש לבדוק את פרטי הטיול","Se guardará en el plan; revisa los datos del viaje")
        TripSyncProjection.PENDING_LEGACY_TIMING -> word("Not added to calendar; existing timing needs review","לא יתווסף ליומן; יש לבדוק את השעה הקיימת","No se añadirá; revisa el horario existente")
        TripSyncProjection.PENDING_EVENT_DETAILS -> word("Not added to calendar; dates, times or time zones need review","לא יתווסף ליומן; יש לבדוק תאריכים, שעות או אזורי זמן","No se añadirá; revisa fechas, horas o zonas horarias")
        TripSyncProjection.PENDING_SCENARIO -> word("Not added to calendar; not in the selected plan","לא יתווסף ליומן; אינו בתוכנית שנבחרה","No se añadirá; no pertenece al plan elegido")
        TripSyncProjection.PENDING_CANDIDATE -> word("Not added to calendar; still a suggestion","לא יתווסף ליומן; עדיין בגדר הצעה","No se añadirá; sigue siendo una sugerencia")
        TripSyncProjection.PENDING_PROTECTION -> word("Not added to calendar; confirmed or protected details need review","לא יתווסף ליומן; יש לבדוק פרטים מאושרים או מוגנים","No se añadirá; revisa los datos confirmados o protegidos")
        TripSyncProjection.PENDING_OVERLAP -> word("Not added to calendar; possible scheduling conflict","לא יתווסף ליומן; התנגשות אפשרית בלוח הזמנים","No se añadirá; posible conflicto de horario")
        TripSyncProjection.PENDING_LODGING_DETAILS -> word("Saved in the plan; accommodation details need review","יישמר בתוכנית; יש לבדוק פרטי לינה","Se guardará en el plan; revisa el alojamiento")
        TripSyncProjection.PENDING_TOMBSTONE -> word("Marked removed in the file; not added","מסומן כמוסר בקובץ; לא יתווסף","Marcado como eliminado en el archivo; no se añadirá")
    }
    fun status(value:String):String=when(value){
        "PLAN" -> word("Planned","מתוכנן","Planeado")
        "CONFIRMED" -> word("Confirmed","מאושר","Confirmado")
        "CANDIDATE" -> word("Suggestion","הצעה","Sugerencia")
        "CONDITIONAL" -> word("Conditional","מותנה","Condicional")
        "PROPOSED" -> word("Proposed","מוצע","Propuesto")
        "ESTIMATE" -> word("Estimated","משוער","Estimado")
        "ACTUAL" -> word("Actual","בפועל","Real")
        "REVIEW" -> word("Needs review","נדרשת בדיקה","Por revisar")
        "OPEN" -> word("To do","לביצוע","Pendiente")
        "DONE" -> word("Done","בוצע","Hecho")
        "BLOCKED" -> word("Blocked","חסום","Bloqueado")
        else -> value
    }
    fun scenario(value:String)=if(value=="ALL")word("All plans","כל התוכניות","Todos los planes") else value
    fun endpoint(value:DriveSyncEndpoint?):String=if(value==null)word("Not set","לא נקבע","Sin definir") else
        listOf(value.date.toString(),value.time?.toString()?:word("Time not set","לא נקבעה שעה","Hora sin definir"),
            value.zone?.id?:word("Time zone not set","לא נקבע אזור זמן","Zona horaria sin definir"),
            value.offset?.id.orEmpty()).filter(String::isNotBlank).joinToString(" · ")
    fun removed(deleted:Boolean)=if(deleted)word("Marked removed","מסומן כמוסר","Marcado como eliminado") else ""
    AlertDialog(onDismissRequest={if(!busy)onCancel()},
        title={Text(if(refresh)word("Review trip changes","בדיקת שינויים בטיול","Revisar cambios del viaje")
            else word("Review imported trip","בדיקת הטיול לייבוא","Revisar viaje importado"))},
        text={
            Column(Modifier.heightIn(max=480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(trip.title,style=MaterialTheme.typography.titleLarge)
                Text(trip.destination)
                Text("${trip.startDate} – ${trip.endDate}")
                Text(word("Travelers","נוסעים","Viajeros")+": "+trip.travelerCount)
                trip.budgetAmount?.let { Text(word("Budget","תקציב","Presupuesto")+": "+it.toPlainString()+" "+trip.currency) }
                Text(word("Trip ID","מזהה טיול","ID del viaje")+": "+trip.tripUid)
                Text(word("Selected plan","תוכנית שנבחרה","Plan elegido")+": "+scenario(trip.selectedScenario))
                Text(outcome("TRIP",trip.tripUid))
                Text(word("Events","אירועים","Eventos")+": "+book.core.events.size+
                    " · "+word("Stays","לינה","Alojamientos")+": "+book.extras.stays.size+
                    " · "+word("Budget items","סעיפי תקציב","Gastos")+": "+book.extras.budget.size+
                    " · "+word("Checklist","משימות","Lista")+": "+book.extras.checklist.size)
                if(refresh&&previous!=null){
                    @Composable fun beforeAfter(label:String,old:String?,new:String?){
                        if(old==new)return
                        val notSet=word("Not set","לא נקבע","Sin definir")
                        Text(label+": "+(old?.takeIf(String::isNotBlank)?:notSet)+" → "+(new?.takeIf(String::isNotBlank)?:notSet))
                    }
                    val oldTrip=previous.core.trip
                    if(!oldTrip.sameContent(trip)){
                        Text(word("Trip details changed","פרטי הטיול השתנו","Cambiaron los datos del viaje"),style=MaterialTheme.typography.titleMedium)
                        beforeAfter(word("Name","שם","Nombre"),oldTrip.title,trip.title)
                        beforeAfter(word("Destination","יעד","Destino"),oldTrip.destination,trip.destination)
                        beforeAfter(word("Start date","תאריך התחלה","Fecha de inicio"),oldTrip.startDate.toString(),trip.startDate.toString())
                        beforeAfter(word("End date","תאריך סיום","Fecha de fin"),oldTrip.endDate.toString(),trip.endDate.toString())
                        beforeAfter(word("Travelers","נוסעים","Viajeros"),oldTrip.travelerCount.toString(),trip.travelerCount.toString())
                        val oldBudget=oldTrip.budgetAmount?.stripTrailingZeros()?.toPlainString()?.plus(" "+oldTrip.currency)
                        val newBudget=trip.budgetAmount?.stripTrailingZeros()?.toPlainString()?.plus(" "+trip.currency)
                        beforeAfter(word("Budget","תקציב","Presupuesto"),oldBudget,newBudget)
                        beforeAfter(word("Currency","מטבע","Moneda"),oldTrip.currency,trip.currency)
                        beforeAfter(word("Selected plan","תוכנית שנבחרה","Plan elegido"),scenario(oldTrip.selectedScenario),scenario(trip.selectedScenario))
                    }
                    fun extraLabel(field:String)=when(field){
                        "check_in"->word("Check-in","כניסה","Entrada")
                        "check_out"->word("Check-out","יציאה","Salida")
                        "city"->word("City","עיר","Ciudad")
                        "area"->word("Area","אזור","Zona")
                        "scenario"->word("Plan","תוכנית","Plan")
                        "status"->word("Status","מצב","Estado")
                        "category"->word("Category","קטגוריה","Categoría")
                        "title"->word("Name","שם","Nombre")
                        "quantity"->word("Quantity","כמות","Cantidad")
                        "unit_price"->word("Unit price","מחיר ליחידה","Precio unitario")
                        "currency"->word("Currency","מטבע","Moneda")
                        "exchange_rate_ils"->word("Exchange rate (ILS)","שער חליפין (ש״ח)","Tipo de cambio (ILS)")
                        "actual_amount"->word("Actual amount","סכום בפועל","Importe real")
                        "due_date"->word("Due date","תאריך יעד","Fecha límite")
                        "notes"->word("Notes","הערות","Notas")
                        else->error("Unknown reviewed field")
                    }
                    fun extraValue(field:String,value:String?):String?=when(field){
                        "status"->value?.let(::status)
                        "scenario"->value?.let(::scenario)
                        else->value
                    }
                    TripSyncExtras.Kind.entries.forEach { kind ->
                        val before=previous.extras.rows(kind).associateBy{it.uid}
                        val after=book.extras.rows(kind).associateBy{it.uid}
                        val section=kind.name
                        (before.keys+after.keys).sorted().forEach { uid ->
                            val old=before[uid];val next=after[uid]
                            if(old?.copy(revision=0)!=next?.copy(revision=0)){
                                val label=when(kind){
                                    TripSyncExtras.Kind.STAY->word("Stay","לינה","Alojamiento")
                                    TripSyncExtras.Kind.BUDGET->word("Budget item","סעיף תקציב","Gasto")
                                    TripSyncExtras.Kind.CHECK->word("Checklist","משימה","Tarea")
                                }
                                val identity=(next?:old)?.fields.orEmpty()
                                val name=identity["title"]?:listOf(identity["city"],identity["area"]).filterNotNull().filter(String::isNotBlank).joinToString(" · ")
                                Text(label+": "+name,style=MaterialTheme.typography.titleSmall)
                                if(old==null)Text(word("Added in source","נוסף בקובץ","Añadido en el archivo"))
                                else if(next==null)Text(word("Not present in the updated file","אינו מופיע בקובץ המעודכן","No aparece en el archivo actualizado"))
                                kind.fields.forEach{field->beforeAfter(extraLabel(field),
                                    extraValue(field,old?.fields?.get(field)),extraValue(field,next?.fields?.get(field)))}
                                if(old?.deleted!=next?.deleted&&next?.deleted==true)Text(word("Marked removed in the file","מסומן כמוסר בקובץ","Marcado como eliminado en el archivo"))
                                next?.let { Text(outcome(section,it.uid)) }
                            }
                        }
                    }
                    val changes=linkedEventChanges(previous.core.events,book.core.events)
                    Text(word("Event changes","שינויים באירועים","Cambios de eventos"),style=MaterialTheme.typography.titleMedium)
                    if(changes.isEmpty())Text(word("No event changes","אין שינויים באירועים","Sin cambios de eventos"))
                    changes.forEach { change ->
                        val before=change.before; val after=change.after
                        val label=when(change.kind){
                            LinkedEventChangeKind.ADDED->word("Added in source","נוסף בקובץ","Añadido en el archivo")
                            LinkedEventChangeKind.CHANGED->word("Changed in source","שונה בקובץ","Modificado en el archivo")
                            LinkedEventChangeKind.REMOVED->word("Removed in source","הוסר בקובץ","Eliminado en el archivo")
                        }
                        Text(label+": "+(after?.title?:before?.title.orEmpty()),style=MaterialTheme.typography.titleSmall)
                        fun details(row:DriveSyncEvent)=listOf(row.title,endpoint(row.start),endpoint(row.end),
                            status(row.status.name),status(row.timePrecision.name),scenario(row.scenario),
                            row.city,row.location,row.notes,row.activityType,
                            if(row.locked)word("Protected","מוגן","Protegido")else "",
                            if(!row.includeDefault)word("Excluded from default plan","לא נכלל בתוכנית ברירת המחדל","Excluido del plan predeterminado")else "",
                            removed(row.deleted)).filter(String::isNotBlank).joinToString(" · ")
                        before?.let{LinkedEventVersion(word("Before","לפני","Antes"),it,details(it),language,"trip-refresh-event-before")}
                        after?.let{LinkedEventVersion(word("After","אחרי","Después"),it,details(it),language,"trip-refresh-event-after")}
                        if(after==null)Text(word("Not present in the updated file; calendar removal is not implied.",
                            "אינו מופיע בקובץ המעודכן; אין בכך אישור להסרה מהיומן.",
                            "No aparece en el archivo actualizado; no implica eliminarlo del calendario."))
                        else Text(outcome("EVENT",after.eventUid))
                    }
                }
                book.core.events.forEach { row ->
                    Text(row.title,style=MaterialTheme.typography.titleSmall)
                    Text(word("Start","התחלה","Inicio")+": "+endpoint(row.start))
                    Text(word("End","סיום","Fin")+": "+endpoint(row.end))
                    Text(listOf(status(row.status.name),status(row.timePrecision.name),scenario(row.scenario),
                        if(row.locked)word("Protected","מוגן","Protegido")else "",
                        if(!row.includeDefault)word("Excluded from default plan","לא נכלל בתוכנית ברירת המחדל","Excluido del plan predeterminado")else "",
                        removed(row.deleted),row.city,row.location,if(refresh)linkedCategoryLabel(row.category,language)else row.colorHex).filter(String::isNotBlank).joinToString(" · "))
                    Text(outcome("EVENT",row.eventUid))
                }
                book.extras.stays.forEach { row ->
                    Text(word("Stay","לינה","Alojamiento")+": "+
                        listOf(row.fields["city"],row.fields["area"]).filterNotNull().filter(String::isNotBlank).joinToString(" · "),
                        style=MaterialTheme.typography.titleSmall)
                    Text(listOf(row.fields.getValue("check_in"),row.fields.getValue("check_out"),
                        status(row.fields.getValue("status")),scenario(row.fields.getValue("scenario")),removed(row.deleted))
                        .filter(String::isNotBlank).joinToString(" · "))
                    Text(outcome("STAY",row.uid))
                }
                book.extras.budget.forEach { row ->
                    Text(word("Budget item","סעיף תקציב","Gasto")+": "+row.fields.getValue("title"),style=MaterialTheme.typography.titleSmall)
                    Text(listOf(row.fields.getValue("quantity")+" × "+row.fields.getValue("unit_price")+" "+row.fields.getValue("currency"),
                        row.fields.getValue("actual_amount").takeIf(String::isNotBlank)?.let{word("Actual","בפועל","Real")+": "+it+" "+row.fields.getValue("currency")}.orEmpty(),
                        status(row.fields.getValue("status")),removed(row.deleted)).filter(String::isNotBlank).joinToString(" · "))
                    Text(outcome("BUDGET",row.uid))
                }
                book.extras.checklist.forEach { row ->
                    Text(word("Checklist","משימה","Tarea")+": "+row.fields.getValue("title"),style=MaterialTheme.typography.titleSmall)
                    Text(listOf(status(row.fields.getValue("status")),scenario(row.fields.getValue("scenario")),
                        row.fields.getValue("due_date"),removed(row.deleted)).filter(String::isNotBlank).joinToString(" · "))
                    Text(outcome("CHECK",row.uid))
                }
                if(pending>0)Text(if(refresh)word(
                    "$pending items need review. They will be preserved in the updated plan.",
                    "$pending פריטים דורשים בדיקה. הם יישמרו בתוכנית המעודכנת.",
                    "$pending elementos necesitan revisión. Se conservarán en el plan actualizado.")
                    else word(
                    "$pending items need review. They will be preserved in the imported plan.",
                    "$pending פריטים דורשים בדיקה. הם יישמרו בתוכנית המיובאת.",
                    "$pending elementos necesitan revisión. Se conservarán en el plan importado."))
                Text(if(refresh)word("Only the existing local trip will change. The Google file is not modified.",
                    "רק הטיול המקומי הקיים ישתנה. הקובץ בגוגל לא ישתנה.",
                    "Solo cambiará el viaje local existente. El archivo de Google no se modifica.")
                    else word("A new local trip will be created. Your original file is not changed.",
                    "ייווצר טיול מקומי חדש. הקובץ המקורי לא ישתנה.",
                    "Se creará un viaje local nuevo. El archivo original no se modifica."))
            }
        },confirmButton={
            TextButton(enabled=enabled&&!busy,modifier=Modifier.testTag(if(refresh)"trip-refresh-confirm"else "trip-import-confirm"),
                onClick=onConfirm){Text(if(refresh)word("Apply to trip","עדכון הטיול","Aplicar al viaje")
                    else word("Create trip","יצירת טיול","Crear viaje"))}
        },dismissButton={TextButton(enabled=!busy,onClick=onCancel){
            Text(word("Cancel","ביטול","Cancelar"))
        }})
}
