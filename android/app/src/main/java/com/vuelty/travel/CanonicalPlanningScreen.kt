package com.vuelty.travel

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.isSystemInDarkTheme
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private enum class PlanPage { OVERVIEW, SCHEDULE, LODGING, BUDGET, CHECKLIST, ROUTE }
private class PlanWords(tag:String) {
    private val lang=Locale.forLanguageTag(tag).language.lowercase(Locale.ROOT)
    fun t(en:String,he:String,es:String)=when(lang){"he","iw"->he;"es"->es;else->en}
    fun page(p:PlanPage)=when(p){
        PlanPage.OVERVIEW->t("Overview","סקירה","Resumen")
        PlanPage.SCHEDULE->t("Schedule","לו״ז","Agenda")
        PlanPage.LODGING->t("Lodging","לינה","Alojamiento")
        PlanPage.BUDGET->t("Budget","תקציב","Presupuesto")
        PlanPage.CHECKLIST->t("Checklist","משימות","Pendientes")
        PlanPage.ROUTE->t("Route","מסלול","Ruta")
    }
    fun field(f:String)=when(f){
        "title"->t("Name","שם","Nombre")
        "destination"->t("Destination","יעד","Destino")
        "start_date"->t("Start date","תאריך התחלה","Fecha inicial")
        "end_date"->t("End date","תאריך סיום","Fecha final")
        "traveler_count"->t("Travelers","נוסעים","Viajeros")
        "budget_amount"->t("Trip budget","תקציב טיול","Presupuesto del viaje")
        "currency"->t("Currency (ISO)","מטבע (ISO)","Moneda (ISO)")
        "selected_scenario","scenario"->t("Route option","אפשרות מסלול","Opción de ruta")
        "category"->t("Category","קטגוריה","Categoría")
        "city"->t("City","עיר","Ciudad")
        "location"->t("Place","מקום","Lugar")
        "notes"->t("Notes","הערות","Notas")
        "activity_type"->t("Activity type","סוג פעילות","Tipo de actividad")
        "start_time"->t("Start time","שעת התחלה","Hora inicial")
        "end_time"->t("End time","שעת סיום","Hora final")
        "start_tz"->t("Start time zone","אזור זמן התחלה","Zona horaria inicial")
        "end_tz"->t("End time zone","אזור זמן סיום","Zona horaria final")
        "start_offset"->t("Start UTC offset","הפרש UTC התחלה","Desfase UTC inicial")
        "end_offset"->t("End UTC offset","הפרש UTC סיום","Desfase UTC final")
        "status"->t("Status","מצב","Estado")
        "time_precision"->t("Time certainty","ודאות השעה","Certeza horaria")
        "include_default"->t("Include in plan","כלול בתוכנית","Incluir en el plan")
        "check_in"->t("Check-in date","תאריך כניסה","Llegada")
        "check_out"->t("Check-out date","תאריך יציאה","Salida")
        "area"->t("Area","אזור","Zona")
        "quantity"->t("Quantity","כמות","Cantidad")
        "unit_price"->t("Unit price","מחיר ליחידה","Precio unitario")
        "exchange_rate_ils"->t("Recorded ILS rate","שער שקל שנרשם","Tipo ILS registrado")
        "actual_amount"->t("Actual amount","סכום בפועל","Importe real")
        "due_date"->t("Due date","תאריך יעד","Fecha límite")
        "deleted"->t("Remove from plan","הסר מהתוכנית","Quitar del plan")
        else->f
    }
    fun value(v:String)=when(v){
        "CONFIRMED"->t("Confirmed","מאושר","Confirmado")
        "PLAN"->t("Planned","מתוכנן","Planificado")
        "CANDIDATE"->t("Option","אפשרות","Opción")
        "CONDITIONAL"->t("Conditional","מותנה","Condicional")
        "PROPOSED"->t("Proposed","מוצע","Propuesto")
        "OPEN"->t("Open","פתוח","Abierto")
        "DONE"->t("Done","בוצע","Hecho")
        "BLOCKED"->t("Blocked","חסום","Bloqueado")
        "ESTIMATE"->t("Estimate","משוער","Estimado")
        "ACTUAL"->t("Actual","בפועל","Real")
        "REVIEW"->t("Needs review","דורש בדיקה","Por revisar")
        "STAY"->t("Lodging","לינה","Alojamiento")
        "TRANSIT"->t("Transport","תחבורה","Transporte")
        "SIGHTSEEING"->t("Sightseeing","טיול","Visita")
        "FOOD"->t("Food","אוכל","Comida")
        "SOCIAL"->t("Social","בילוי","Social")
        "OTHER"->t("Other","אחר","Otro")
        "ALL"->t("All routes","כל המסלולים","Todas las rutas")
        "true"->t("Yes","כן","Sí")
        "false"->t("No","לא","No")
        ""->t("Not set","לא נקבע","Sin definir")
        else->v
    }
    fun display(field:String,raw:String)=if(field in setOf("status","category","time_precision","include_default","deleted","scenario","selected_scenario")) value(raw) else raw.ifBlank { value("") }
    fun problem(p:CanonicalPlanProblem)=when(p){
        CanonicalPlanProblem.INVALID_FIELDS->t("Check dates, amounts and required fields.","בדוק תאריכים, סכומים ושדות נדרשים.","Revisa fechas, importes y campos obligatorios.")
        CanonicalPlanProblem.STALE_ROW->t("The plan changed. Reopen the item.","התוכנית השתנתה. פתח שוב את הפריט.","El plan cambió. Abre el elemento de nuevo.")
        CanonicalPlanProblem.NO_CHANGE->t("No changes.","אין שינויים.","Sin cambios.")
        CanonicalPlanProblem.PROTECTED_ROW->t("This item is protected.","הפריט מוגן.","El elemento está protegido.")
        CanonicalPlanProblem.OVERLAPPING_STAYS->t("Lodging dates overlap.","תאריכי הלינה חופפים.","Las fechas de alojamiento se solapan.")
        CanonicalPlanProblem.WORKBOOK_LIMIT->t("The plan exceeds its size limit.","התוכנית חורגת ממגבלת הגודל.","El plan excede su tamaño permitido.")
    }
    fun pending(p:TripSyncProjection)=when(p){
        TripSyncProjection.PENDING_TRIP_DETAILS->t("Trip details missing","חסרים פרטי הטיול","Faltan datos del viaje")
        TripSyncProjection.PENDING_LEGACY_TIMING->t("Time needs review","השעה דורשת בדיקה","Hora por revisar")
        TripSyncProjection.PENDING_EVENT_DETAILS->t("Details need review","הפרטים דורשים בדיקה","Datos por revisar")
        TripSyncProjection.PENDING_SCENARIO->t("Route needs review","המסלול דורש בדיקה","Ruta por revisar")
        TripSyncProjection.PENDING_PROTECTION->t("Protected change","שינוי מוגן","Cambio protegido")
        TripSyncProjection.PENDING_OVERLAP->t("Dates overlap","תאריכים חופפים","Fechas solapadas")
        TripSyncProjection.PENDING_LODGING_DETAILS->t("Lodging details missing","חסרים פרטי הלינה","Faltan datos del alojamiento")
        TripSyncProjection.PENDING_TOMBSTONE->t("Removal awaiting review","הסרה ממתינה לבדיקה","Retirada por revisar")
        else->null
    }
}

/** Review-only route. Not registered in ordinary navigation; only a real canonical repository adapter may supply actions. */
@Composable
internal fun CanonicalPlanningRoute(read:TripSyncCanonicalRead, actions:CanonicalPlanActions?, onClose:()->Unit,
    modifier:Modifier=Modifier, languageTag:String=Locale.getDefault().toLanguageTag()) {
    val w=remember(languageTag){PlanWords(languageTag)}
    val current=read as? TripSyncCanonicalRead.Current
    var page by remember { mutableStateOf(PlanPage.OVERVIEW) }
    val anchor=current?.let { CanonicalPlanAnchor.from(it) }
    var form by remember(anchor){mutableStateOf<CanonicalPlanForm?>(null)}
    var proposal by remember(anchor){mutableStateOf<CanonicalPlanProposal?>(null)}
    var problem by remember(anchor){mutableStateOf<String?>(null)}
    var busy by remember {mutableStateOf(false)}
    var result by remember(anchor?.tripUid) {mutableStateOf<String?>(null)}
    val recentRead by rememberUpdatedState(read)
    val recentActions by rememberUpdatedState(actions)
    val scope=rememberCoroutineScope()
    fun inspect(f:CanonicalPlanForm){
        val c=recentRead as? TripSyncCanonicalRead.Current ?: return
        when(val r=CanonicalPlanEditor.review(c,f)){
            is CanonicalPlanReview.Blocked->{problem=w.problem(r.reason);form=f}
            is CanonicalPlanReview.Ready->{proposal=r.proposal;problem=null;form=null}
        }
    }
    fun edit(kind:CanonicalPlanKind,uid:String){ if(!busy && actions!=null && current!=null){form=CanonicalPlanEditor.existing(current.workbook,kind,uid);problem=null;result=null} }
    fun add(kind:CanonicalPlanKind){ if(!busy && actions!=null && current!=null){form=CanonicalPlanEditor.new(current.workbook,kind,UUID.randomUUID().toString());problem=null;result=null} }
    Column(modifier.fillMaxSize().padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            Text(w.t("Trip plan","תוכנית הטיול","Plan de viaje"),style=MaterialTheme.typography.headlineSmall)
            TextButton(onClick=onClose,enabled=!busy){Text(w.t("Close","סגור","Cerrar"))}
        }
        if(current==null){
            Text(when(read){
                is TripSyncCanonicalRead.LegacyUnresolved->w.t("Review the original plan before editing.","יש לבדוק את התוכנית המקורית לפני עריכה.","Revisa el plan original antes de editar.")
                TripSyncCanonicalRead.Stale->w.t("The plan changed. Open it again.","התוכנית השתנתה. פתח אותה שוב.","El plan cambió. Ábrelo de nuevo.")
                TripSyncCanonicalRead.Invalid->w.t("The plan could not be read.","לא ניתן לקרוא את התוכנית.","No se pudo leer el plan.")
                else->w.t("No plan is available yet.","אין עדיין תוכנית זמינה.","Todavía no hay un plan disponible.")
            });return@Column
        }
        val book=current.workbook; val trip=book.core.trip
        Text(trip.title,style=MaterialTheme.typography.titleLarge)
        if(current.state.needsRemoteWrite) Text(w.t("Saved changes awaiting sync","שינויים ממתינים לסנכרון","Cambios pendientes de sincronizar"))
        result?.let{Text(it,style=MaterialTheme.typography.bodyMedium)}
        if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)){
            PlanPage.entries.forEach { p->FilterChip(selected=page==p,onClick={page=p},label={Text(w.page(p))}) }
        }
        val kind=when(page){PlanPage.SCHEDULE->CanonicalPlanKind.EVENT;PlanPage.LODGING->CanonicalPlanKind.STAY;PlanPage.BUDGET->CanonicalPlanKind.BUDGET;PlanPage.CHECKLIST->CanonicalPlanKind.CHECK;else->null}
        if(kind!=null && actions!=null) Button(onClick={add(kind)},enabled=!busy){Text(w.t("Add","הוסף","Añadir"))}
        var showAlternatives by remember(page,anchor){mutableStateOf(false)}
        if(page in listOf(PlanPage.SCHEDULE,PlanPage.LODGING,PlanPage.CHECKLIST)) Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Switch(checked=showAlternatives,onCheckedChange={showAlternatives=it})
            Text(w.t("Show other options","הצג אפשרויות נוספות","Mostrar otras opciones"))
        }
        LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            when(page){
                PlanPage.OVERVIEW->item{
                    val f=CanonicalPlanEditor.existing(book,CanonicalPlanKind.TRIP,trip.tripUid)!!
                    PlanCard(w,trip.destination,f.cells,CanonicalPlanKind.TRIP,actions!=null&&!busy,{edit(CanonicalPlanKind.TRIP,trip.tripUid)})
                    current.projection.values.mapNotNull(w::pending).groupingBy{it}.eachCount().forEach{(label,count)->Text(label+": "+count)}
                }
                PlanPage.SCHEDULE->{
                    val rows=book.core.events.filterNot{it.deleted}.filter{showAlternatives||CanonicalPlanEditor.activeEvent(it,trip.selectedScenario)}.sortedWith(compareBy({it.start.date},{it.start.time}))
                    if(rows.isEmpty()) item{Text(w.t("No activities in this view.","אין פעילויות בתצוגה זו.","No hay actividades en esta vista."))}
                    items(rows,key={it.eventUid}){e->
                        val f=CanonicalPlanEditor.existing(book,CanonicalPlanKind.EVENT,e.eventUid)!!
                        val hex=if(isSystemInDarkTheme())DriveTripSyncSchema.darkColor(e.category) else DriveTripSyncSchema.lightColor(e.category)
                        val color=Color(android.graphics.Color.parseColor(hex))
                        PlanCard(w,e.title,f.cells,CanonicalPlanKind.EVENT,actions!=null&&!busy,{edit(CanonicalPlanKind.EVENT,e.eventUid)},color,
                            listOfNotNull(if(e.locked)w.t("Protected","מוגן","Protegido")else null,if(CanonicalPlanEditor.needsTimingReview(e))w.t("Time needs review","השעה דורשת בדיקה","Hora por revisar")else null))
                    }
                }
                PlanPage.LODGING,PlanPage.BUDGET,PlanPage.CHECKLIST->{
                    val k=requireNotNull(kind);val ek=TripSyncExtras.Kind.valueOf(k.name)
                    if(k==CanonicalPlanKind.BUDGET) item{
                        canonicalBudgetTotals(book).forEach{total->
                            Text(total.currency,style=MaterialTheme.typography.titleMedium)
                            Text(w.value("ESTIMATE")+": "+total.estimate.toPlainString()+" · "+w.value("ACTUAL")+": "+total.actual.toPlainString())
                            if(total.review.signum()!=0)Text(w.value("REVIEW")+": "+total.review.toPlainString())
                        }
                    }
                    val rows=book.extras.rows(ek).filterNot{it.deleted}.filter{k==CanonicalPlanKind.BUDGET||showAlternatives||CanonicalPlanEditor.activeExtra(it,trip.selectedScenario)}
                    if(rows.isEmpty())item{Text(w.t("Nothing here yet.","אין כאן פריטים עדיין.","Todavía no hay elementos."))}
                    items(rows,key={it.uid}){row->
                        PlanCard(w,row.fields["title"]?:row.fields.getValue("city"),row.fields,k,actions!=null&&!busy,{edit(k,row.uid)},badges=if(row.protected)listOf(w.t("Protected","מוגן","Protegido"))else emptyList())
                        if(k==CanonicalPlanKind.CHECK && actions!=null&&row.fields["status"]!="DONE")TextButton(onClick={CanonicalPlanEditor.existing(book,k,row.uid)?.let{inspect(it.copy(cells=it.cells+("status" to "DONE"))) }},enabled=!busy){Text(w.t("Mark done","סמן כבוצע","Marcar hecho"))}
                    }
                }
                PlanPage.ROUTE->{
                    item{Text(w.field("selected_scenario")+": "+w.value(trip.selectedScenario),style=MaterialTheme.typography.titleMedium)}
                    items(CanonicalPlanEditor.scenarios(book),key={it}){scenario->
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text(w.value(scenario));if(actions!=null&&scenario!=trip.selectedScenario)TextButton(onClick={CanonicalPlanEditor.existing(book,CanonicalPlanKind.TRIP,trip.tripUid)?.let{inspect(it.copy(cells=it.cells+("selected_scenario" to scenario))) }},enabled=!busy){Text(w.t("Choose","בחר","Elegir"))}}
                    }
                    val days=book.core.events.filter{CanonicalPlanEditor.activeEvent(it,trip.selectedScenario)&&it.city.isNotBlank()}.groupBy{it.start.date}.toSortedMap().entries.toList()
                    items(days,key={it.key.toString()}){day->Text(day.key.toString()+": "+day.value.map{it.city}.distinct().joinToString(" → "))}
                }
            }
        }
    }
    form?.let { f-> PlanFormDialog(w,f,problem,onChange={form=it;problem=null},onCancel={form=null;problem=null},onReview={inspect(it)}) }
    proposal?.let { p->
        AlertDialog(onDismissRequest={if(!busy)proposal=null},title={Text(w.t("Review changes","בדוק שינויים","Revisar cambios"))},
            text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
                p.changes.forEach{change->Text(w.field(change.field)+": "+w.display(change.field,change.before.orEmpty())+" → "+w.display(change.field,change.after))}
                if(p.needsProtectionReview)Text(w.t("Protected plan change. Additional approval is required.","שינוי מוגן בתוכנית. נדרש אישור נוסף.","Cambio protegido. Requiere aprobación adicional."))
            }},
            confirmButton={Button(enabled=!busy && actions!=null && (!p.needsProtectionReview||actions.canReviewProtected),onClick={
                val now=recentRead as? TripSyncCanonicalRead.Current;val adapter=recentActions
                if(now==null||CanonicalPlanAnchor.from(now)!=p.anchor||adapter==null||p.needsProtectionReview&&!adapter.canReviewProtected){proposal=null;result=w.t("Plan changed. Review again.","התוכנית השתנתה. בדוק שוב.","El plan cambió. Revísalo otra vez.")}
                else {busy=true;scope.launch {
                    try {result=when(val r=adapter.submitReviewed(p)){
                        is CanonicalPlanSaveResult.Verified->if(CanonicalPlanEditor.verified(p,r.readback)) w.t("Saved locally","נשמר במכשיר","Guardado localmente") else w.t("Save not verified","השמירה טרם אומתה","Guardado sin verificar")
                        CanonicalPlanSaveResult.Pending->w.t("Awaiting confirmation","ממתין לאימות","Pendiente de confirmación")
                        CanonicalPlanSaveResult.Stale->w.t("Plan changed. Review again.","התוכנית השתנתה. בדוק שוב.","El plan cambió. Revísalo otra vez.")
                        CanonicalPlanSaveResult.Blocked->w.t("Could not save","לא ניתן לשמור","No se pudo guardar")
                    }}catch(c:CancellationException){throw c}catch(_:Exception){result=w.t("Save not verified","השמירה טרם אומתה","Guardado sin verificar")}finally{busy=false;proposal=null}
                }}
            }){Text(w.t("Save","שמור","Guardar"))}},dismissButton={TextButton(onClick={proposal=null},enabled=!busy){Text(w.t("Cancel","ביטול","Cancelar"))}})
    }
}

@Composable private fun PlanCard(w:PlanWords,title:String,fields:Map<String,String>,kind:CanonicalPlanKind,editable:Boolean,onEdit:()->Unit,
    color:Color?=null,badges:List<String> = emptyList()){
    Card(Modifier.fillMaxWidth()){
        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                color?.let{Box(Modifier.size(16.dp).background(it))}
                Text(title,style=MaterialTheme.typography.titleMedium)
            }
            badges.forEach{Text(it,color=MaterialTheme.colorScheme.tertiary)}
            CanonicalPlanEditor.fields(kind).filter{it!="title"}.forEach{field->fields[field]?.takeIf{it.isNotBlank()}?.let{Text(w.field(field)+": "+w.display(field,it),style=MaterialTheme.typography.bodyMedium)}}
            if(editable) TextButton(onClick=onEdit){Text(w.t("Edit","ערוך","Editar"))}
        }
    }
}

private fun choices(kind:CanonicalPlanKind,field:String):List<String>? = when(field){
    "status"->when(kind){CanonicalPlanKind.BUDGET->listOf("ESTIMATE","ACTUAL","REVIEW");CanonicalPlanKind.CHECK->listOf("OPEN","DONE","BLOCKED");else->listOf("PLAN","CANDIDATE","CONDITIONAL","CONFIRMED")}
    "category"->if(kind==CanonicalPlanKind.EVENT)Category.entries.map{it.name}else null
    "time_precision"->listOf("CONFIRMED","PROPOSED","CANDIDATE")
    "include_default"->listOf("true","false")
    else->null
}
@Composable private fun PlanFormDialog(w:PlanWords,f:CanonicalPlanForm,error:String?,onChange:(CanonicalPlanForm)->Unit,onCancel:()->Unit,onReview:(CanonicalPlanForm)->Unit){
    AlertDialog(onDismissRequest=onCancel,title={Text(w.t("Edit plan","עריכת תוכנית","Editar plan"))},
        text={Column(Modifier.heightIn(max=440.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
            CanonicalPlanEditor.fields(f.kind).forEach{field->
                val options=choices(f.kind,field);val value=f.cells[field].orEmpty()
                if(options!=null){Text(w.field(field),style=MaterialTheme.typography.labelMedium);Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    options.forEach{option->FilterChip(selected=value==option,onClick={onChange(f.copy(cells=f.cells+(field to option)))},label={Text(w.value(option))})}
                }}else OutlinedTextField(value=value,onValueChange={onChange(f.copy(cells=f.cells+(field to it)))},label={Text(w.field(field))},modifier=Modifier.fillMaxWidth(),singleLine=field!="notes",
                    placeholder=when{field.endsWith("_date")||field in listOf("check_in","check_out")->{ { Text("YYYY-MM-DD") } };field.endsWith("_time")->{ { Text("HH:mm") } };field.endsWith("_tz")->{ { Text("Europe/Paris") } };field.endsWith("_offset")->{ { Text("+00:00") } };else->null})
            }
            if(f.originalCells!=null&&f.kind!=CanonicalPlanKind.TRIP) Row{Checkbox(checked=f.deletionRequested,onCheckedChange={onChange(f.copy(deletionRequested=it))});Text(w.field("deleted"))}
            error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
        }},confirmButton={Button(onClick={onReview(f)}){Text(w.t("Review","בדוק שינויים","Revisar"))}},dismissButton={TextButton(onClick=onCancel){Text(w.t("Cancel","ביטול","Cancelar"))}})
}
