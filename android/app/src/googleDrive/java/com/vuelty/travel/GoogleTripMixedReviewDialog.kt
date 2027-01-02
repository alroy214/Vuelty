package com.vuelty.travel

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

/** Read-only sibling of linked refresh review. No approval/apply control or callback. */
@Composable
internal fun GoogleTripMixedReviewDialog(compared:GoogleTripMixedReconciliation.SelectedRead.Compared,onClose:()->Unit){
    val language=LocalConfiguration.current.locales[0].language
    fun word(en:String,he:String,es:String)=when(language){"iw","he"->he;"es"->es;else->en}
    fun status(value:String)=when(value){
        "OPEN"->word("To do","לביצוע","Pendiente")
        "DONE"->word("Done","בוצע","Hecho")
        "BLOCKED"->word("Blocked","חסום","Bloqueado")
        "ESTIMATE"->word("Estimated","משוער","Estimado")
        "ACTUAL"->word("Actual","בפועל","Real")
        "REVIEW"->word("Needs review","נדרשת בדיקה","Por revisar")
        "PLAN"->word("Planned","מתוכנן","Planeado")
        "CANDIDATE"->word("Suggestion","הצעה","Sugerencia")
        "CONFIRMED"->word("Confirmed","מאושר","Confirmado")
        "CONDITIONAL"->word("Conditional","מותנה","Condicional")
        "PROPOSED"->word("Proposed","מוצע","Propuesto")
        else->value
    }
    fun label(field:String)=when(field){
        "title"->word("Name","שם","Nombre")
        "status"->word("Status","מצב","Estado")
        "scenario"->word("Plan","תוכנית","Plan")
        "due_date"->word("Due date","תאריך יעד","Fecha límite")
        "notes"->word("Notes","הערות","Notas")
        "category"->word("Category","קטגוריה","Categoría")
        "quantity"->word("Quantity","כמות","Cantidad")
        "unit_price"->word("Unit price","מחיר ליחידה","Precio unitario")
        "currency"->word("Currency","מטבע","Moneda")
        "exchange_rate_ils"->word("Exchange rate (ILS)","שער חליפין (ש״ח)","Tipo de cambio (ILS)")
        "actual_amount"->word("Actual amount","סכום בפועל","Importe real")
        "check_in"->word("Check-in","כניסה","Entrada")
        "check_out"->word("Check-out","יציאה","Salida")
        "city"->word("City","עיר","Ciudad")
        "area"->word("Area","אזור","Zona")
        else->word("Detail","פרט","Detalle")
    }
    fun display(field:String,value:String?):String=if(value.isNullOrBlank())word("Not set","לא נקבע","Sin definir")
        else if(field=="status")status(value) else if(field=="scenario"&&value=="ALL")word("All plans","כל התוכניות","Todos los planes") else value
    fun rowName(row:TripSyncExtras.Row)=row.nativeLodging?.name?.takeIf(String::isNotBlank)?:
        row.fields["title"]?.takeIf(String::isNotBlank)?:listOf(row.fields["city"],row.fields["area"])
            .filterNotNull().filter(String::isNotBlank).joinToString(" · ").ifBlank{
                if(row.kind==TripSyncExtras.Kind.STAY)word("Accommodation","לינה","Alojamiento")
                else word("Item","פריט","Elemento")
            }
    fun held(reason:TripWorkbookReconciliation.Reason)=when(reason){
        TripWorkbookReconciliation.Reason.REMOTE_TOUCHED_ROW->word("The same item changed in both places. Review it separately.",
            "אותו פריט השתנה בשני המקומות. יש לבדוק אותו בנפרד.","El mismo elemento cambió en ambos lugares. Revísalo por separado.")
        TripWorkbookReconciliation.Reason.REMOTE_DELETION->word("An item was removed from the file. A separate review is required.",
            "פריט הוסר מהקובץ. נדרשת בדיקה נפרדת.","Se eliminó un elemento del archivo. Hace falta una revisión aparte.")
        TripWorkbookReconciliation.Reason.SCENARIO_CHANGED->word("The selected plan changed in the file.",
            "התוכנית שנבחרה השתנתה בקובץ.","El plan elegido cambió en el archivo.")
        TripWorkbookReconciliation.Reason.NOT_NEWER->word("No newer file version was found.",
            "לא נמצאה גרסה חדשה יותר של הקובץ.","No se encontró una versión más reciente del archivo.")
        TripWorkbookReconciliation.Reason.HISTORY_REVERSED->word("Saved edits were reversed. The earlier changes still need review.",
            "השינויים שנשמרו בוטלו. עדיין יש לבדוק את השינויים הקודמים.","Se revirtieron los cambios guardados. Aún hay que revisar los cambios anteriores.")
        else->word("The file and local changes could not be compared safely.",
            "לא ניתן היה להשוות בבטחה בין הקובץ לשינויים המקומיים.","No se pudieron comparar de forma segura el archivo y los cambios locales.")
    }
    AlertDialog(onDismissRequest=onClose,modifier=Modifier.testTag("trip-google-mixed-review"),
        title={Text(word("Review Google file changes","בדיקת שינויים בקובץ בגוגל","Revisar cambios del archivo de Google"))},
        text={Column(Modifier.heightIn(max=480.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text(word("Review only. Nothing was changed on this device or in Google.",
                "בדיקה בלבד. דבר לא השתנה במכשיר או בגוגל.","Solo revisión. No se cambió nada en el dispositivo ni en Google."))
            @Composable fun remoteChanges(){
                fun yesNo(value:Boolean)=if(value)word("Yes","כן","Sí")else word("No","לא","No")
                Text(word("Changes in Google file","שינויים בקובץ בגוגל","Cambios en el archivo de Google"),style=MaterialTheme.typography.titleMedium)
                @Composable fun changed(name:String,a:String?,b:String?){
                    if(a!=b)Text(name+": "+display("",a)+" → "+display("",b))
                }
                val a=compared.baseline.core.trip;val b=compared.incoming.core.trip
                changed(word("Name","שם","Nombre"),a.title,b.title)
                changed(word("Destination","יעד","Destino"),a.destination,b.destination)
                changed(word("Start date","תאריך התחלה","Fecha de inicio"),a.startDate.toString(),b.startDate.toString())
                changed(word("End date","תאריך סיום","Fecha de fin"),a.endDate.toString(),b.endDate.toString())
                changed(word("Travelers","נוסעים","Viajeros"),a.travelerCount.toString(),b.travelerCount.toString())
                changed(word("Budget","תקציב","Presupuesto"),a.budgetAmount?.toPlainString(),b.budgetAmount?.toPlainString())
                changed(word("Currency","מטבע","Moneda"),a.currency,b.currency)
                changed(word("Selected plan","תוכנית שנבחרה","Plan elegido"),display("scenario",a.selectedScenario),display("scenario",b.selectedScenario))
                for(kind in TripSyncExtras.Kind.entries){
                    val previous=compared.baseline.extras.rows(kind).associateBy{it.uid}
                    val incoming=compared.incoming.extras.rows(kind).associateBy{it.uid}
                    for(uid in (previous.keys+incoming.keys).sorted()){
                        val old=previous[uid];val next=incoming[uid]
                        if(old?.copy(revision=0)==next?.copy(revision=0))continue
                        Text(rowName(checkNotNull(next?:old)),style=MaterialTheme.typography.titleSmall)
                        for(field in kind.fields){
                            val left=old?.fields?.get(field);val right=next?.fields?.get(field)
                            if(left!=right)Text(label(field)+": "+display(field,left)+" → "+display(field,right))
                        }
                        if(kind==TripSyncExtras.Kind.STAY){
                            val left=old?.nativeLodging;val right=next?.nativeLodging
                            if((left!=null)!=(right!=null))changed(word("Accommodation details","פרטי לינה","Datos del alojamiento"),
                                if(left!=null)word("Present","קיימים","Presentes")else null,
                                if(right!=null)word("Present","קיימים","Presentes")else null)
                            changed(word("Accommodation name","שם מקום הלינה","Nombre del alojamiento"),left?.name,right?.name)
                            changed(word("Address","כתובת","Dirección"),left?.address,right?.address)
                            changed(word("Booking reference","מספר הזמנה","Referencia de reserva"),left?.reference,right?.reference)
                        }
                        changed(word("Removed from file","הוסר מהקובץ","Eliminado del archivo"),
                            old?.deleted?.let{yesNo(it)},next?.deleted?.let{yesNo(it)})

                    }
                }
                for(event in linkedEventChanges(compared.baseline.core.events,compared.incoming.core.events)){
                    Text(event.after?.title?:event.before?.title.orEmpty(),style=MaterialTheme.typography.titleSmall)
                    fun details(row:DriveSyncEvent):String {
                        fun part(name:String,value:String?)=name+": "+display("",value)
                        fun endpoint(name:String,ep:DriveSyncEndpoint?)=listOf(
                            part(name+" "+word("date","תאריך","fecha"),ep?.date?.toString()),
                            part(name+" "+word("time","שעה","hora"),ep?.time?.toString()),
                            part(name+" "+word("time zone","אזור זמן","zona horaria"),ep?.zone?.id),
                            part(name+" "+word("UTC offset","הפרש מ-UTC","desfase UTC"),ep?.offset?.id))
                        return (listOf(part(word("Name","שם","Nombre"),row.title))+
                            endpoint(word("Start","התחלה","Inicio"),row.start)+
                            endpoint(word("End","סיום","Fin"),row.end)+listOf(
                            part(word("Status","מצב","Estado"),status(row.status.name)),
                            part(word("Timing","דיוק זמן","Precisión horaria"),status(row.timePrecision.name)),
                            part(word("Plan","תוכנית","Plan"),display("scenario",row.scenario)),
                            part(word("Included in default plan","כלול בתוכנית ברירת המחדל","Incluido en el plan predeterminado"),yesNo(row.includeDefault)),
                            part(word("Activity type","סוג פעילות","Tipo de actividad"),row.activityType),
                            part(word("Protected","מוגן","Protegido"),yesNo(row.locked)),
                            part(word("Removed from file","הוסר מהקובץ","Eliminado del archivo"),yesNo(row.deleted)),
                            part(word("City","עיר","Ciudad"),row.city),part(word("Location","מיקום","Ubicación"),row.location),
                            part(word("Notes","הערות","Notas"),row.notes))).joinToString(" · ")
                    }
                    event.before?.let{LinkedEventVersion(word("Before","לפני","Antes"),it,details(it),language,"mixed-event-before")}
                    event.after?.let{LinkedEventVersion(word("After","אחרי","Después"),it,details(it),language,"mixed-event-after")}
                }
            }
            when(val result=compared.review){
                is TripWorkbookReconciliation.Review.Held->{
                    Text(held(result.reason),Modifier.testTag("trip-google-mixed-conflict"))
                    // Held V2 lodging/protected events still deserve an honest external
                    // comparison of the exact selected read; no merged proposal is invented.
                    if(result.reason in setOf(TripWorkbookReconciliation.Reason.MERGE_HELD,
                        TripWorkbookReconciliation.Reason.REMOTE_TOUCHED_ROW,TripWorkbookReconciliation.Reason.REMOTE_DELETION,
                        TripWorkbookReconciliation.Reason.SCENARIO_CHANGED)&&
                        compared.baseline.core.trip.tripUid==compared.incoming.core.trip.tripUid)remoteChanges()
                }
                is TripWorkbookReconciliation.Review.Ready->{
                    val plan=result.plan
                    val merged=plan.proposal.merged
                    Text(word("Saved local edits","שינויים מקומיים שנשמרו","Cambios locales guardados"),style=MaterialTheme.typography.titleMedium)
                    for(key in plan.touched.sortedWith(compareBy({it.kind.name},{it.uid}))){
                        val after=merged.extras.rows(key.kind).single{it.uid==key.uid}
                        val old=compared.baseline.extras.rows(key.kind).single{it.uid==key.uid}
                        Text(rowName(after),Modifier.testTag("trip-google-mixed-local-item"),style=MaterialTheme.typography.titleSmall)
                        if(key !in plan.pending)Text(word("Reverted; previous edits still need review","בוטל; יש לבדוק את השינויים הקודמים","Revertido; aún hay que revisar cambios anteriores"))
                        else if(key.kind==TripSyncExtras.Kind.CHECK)
                            Text(display("status",old.fields["status"])+" → "+display("status",after.fields["status"]))
                        else {
                            Text(label("status")+": "+display("status",old.fields["status"])+" → "+display("status",after.fields["status"]))
                            Text(label("actual_amount")+": "+display("actual_amount",old.fields["actual_amount"])+" → "+
                                display("actual_amount",after.fields["actual_amount"])+" "+after.fields["currency"])
                        }
                    }
                    remoteChanges()
                    Text(word("These changes have not been applied.","השינויים האלה לא הוחלו.","Estos cambios no se han aplicado."))
                }
            }
        }},confirmButton={TextButton(onClick=onClose,modifier=Modifier.testTag("trip-google-mixed-close")){
            Text(word("Close","סגירה","Cerrar"))
        }})
}
