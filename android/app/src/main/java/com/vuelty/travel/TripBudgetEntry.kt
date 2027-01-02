package com.vuelty.travel

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Edit only the actual expense of an existing imported budget row; no provider calls. */
@Composable
internal fun TripBudgetEntry(context:Context,repository:TripRepository,tripId:String,revision:Long,
    enabled:Boolean,onChanged:()->Unit,bindingStore:GoogleTripBindingStore?=null) {
    key(tripId) {
        val language=LocalConfiguration.current.locales[0].language
        fun word(en:String,he:String,es:String)=when(language){"iw","he"->he;"es"->es;else->en}
        val service=remember(context,repository,bindingStore){TripMixedWorkbookLocal(repository,bindingStore?:GoogleTripBindingStore.forApp(context))}
        val scope=rememberCoroutineScope()
        val changed by rememberUpdatedState(onChanged)
        var state by remember{mutableStateOf<TripMixedWorkbookLocalStorage.State>(TripMixedWorkbookLocalStorage.State.Unavailable)}
        var opened by remember{mutableStateOf(false)}
        var rowId by remember{mutableStateOf<String?>(null)}
        var amount by remember{mutableStateOf("")}
        var review by remember{mutableStateOf<TripWorkbookCausalReplay.Review.Ready?>(null)}
        var saving by remember{mutableStateOf(false)}
        var failure by remember{mutableStateOf(false)}
        val alive=remember{AtomicBoolean(true)};val permit=remember{AtomicBoolean(enabled)}
        SideEffect{permit.set(enabled)}
        DisposableEffect(Unit){onDispose{alive.set(false);permit.set(false)}}
        suspend fun readState()=try{withContext(Dispatchers.IO){service.read(tripId)}}
            catch(c:CancellationException){throw c}catch(_:Exception){TripMixedWorkbookLocalStorage.State.Held}
        LaunchedEffect(revision){state=readState()}
        val snapshot=(state as? TripMixedWorkbookLocalStorage.State.Ready)?.snapshot
        val budget=snapshot?.view?.workbook?.extras?.budget?.filterNot{it.deleted}.orEmpty()
        var totals by remember{mutableStateOf<Map<String,TripBudgetActualReview.CurrencyTotals>?>(null)}
        LaunchedEffect(snapshot){totals=withContext(Dispatchers.Default){snapshot?.view?.workbook?.let(TripBudgetActualReview::totals)}}
        if(budget.isNotEmpty()||state==TripMixedWorkbookLocalStorage.State.Held)TextButton(enabled=enabled&&!saving,onClick={opened=true;failure=false;scope.launch{state=readState()}},
            modifier=Modifier.testTag("trip-budget-open")){Text(word("Budget","תקציב","Presupuesto"))}
        if(opened)AlertDialog(onDismissRequest={if(!saving){opened=false;rowId=null;review=null}},
            title={Text(word("Budget","תקציב","Presupuesto"))},
            text={Column(Modifier.heightIn(max=380.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
                if(state==TripMixedWorkbookLocalStorage.State.Held||failure)Text(word("Changes need review. No cloud changes made.","השינויים דורשים בדיקה. הקובץ בענן לא שונה.","Los cambios requieren revisión. El archivo no se modificó."),modifier=Modifier.testTag("trip-budget-held"))
                if(snapshot?.operations?.any{it.row.kind==TripSyncExtras.Kind.BUDGET}==true)Text(word("Saved locally. Workbook not updated.","נשמר במכשיר. הקובץ לא עודכן.","Guardado localmente. El archivo no se actualizó."))
                totals?.forEach{(currency,total)->
                    Text(word("$currency · Actual ${total.recordedActual.toPlainString()} · Estimate ${total.openEstimate.toPlainString()}",
                        "$currency · בפועל ${total.recordedActual.toPlainString()} · משוער ${total.openEstimate.toPlainString()}",
                        "$currency · Real ${total.recordedActual.toPlainString()} · Estimado ${total.openEstimate.toPlainString()}"))
                    if(total.needsReview>0)Text(word("Needs review: ${total.needsReview}","דורש בדיקה: ${total.needsReview}","Por revisar: ${total.needsReview}"))
                }
                budget.forEach{row->
                    val f=row.fields;val status=f.getValue("status")
                    Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                        Column(Modifier.weight(1f)){
                            Text(f.getValue("title"))
                            Text(when(status){"ACTUAL"->f.getValue("actual_amount")+" "+f.getValue("currency")
                                "ESTIMATE"->java.math.BigDecimal(f.getValue("quantity")).multiply(java.math.BigDecimal(f.getValue("unit_price"))).stripTrailingZeros().toPlainString()+" "+f.getValue("currency")+" · "+word("Estimated","משוער","Estimado")
                                else->word("Needs review","דורש בדיקה","Por revisar")})
                        }
                        if(status in setOf("ESTIMATE","ACTUAL"))TextButton(enabled=enabled&&!saving&&review==null,onClick={rowId=row.uid;amount=f.getValue("actual_amount");failure=false},
                            modifier=Modifier.testTag("trip-budget-edit-"+row.uid)){Text(word("Record actual","סכום בפועל","Importe real"))}
                    }
                }
                val selected=budget.singleOrNull{it.uid==rowId}
                if(selected!=null&&review==null){
                    OutlinedTextField(value=amount,onValueChange={if(it.length<=19){amount=it;failure=false}},
                        label={Text(word("Actual amount (${selected.fields["currency"]})","סכום בפועל (${selected.fields["currency"]})","Importe real (${selected.fields["currency"]})"))},
                        singleLine=true,enabled=enabled&&!saving,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal),modifier=Modifier.testTag("trip-budget-amount"))
                    Row {
                        TextButton(onClick={rowId=null;failure=false},enabled=!saving){Text(word("Cancel","ביטול","Cancelar"))}
                        TextButton(enabled=enabled&&!saving,onClick={
                            if(snapshot!=null){
                                val normalized=amount.replace(',','.')
                                val key=TripWorkbookCausalReplay.RowKey(TripSyncExtras.Kind.BUDGET,selected.uid)
                                saving=true;failure=false
                                scope.launch{
                                    try{
                                        when(val result=withContext(Dispatchers.Default){TripMixedWorkbookLocalStorage.review(snapshot,key,TripWorkbookCausalReplay.Change.BudgetActual(normalized))}){
                                            is TripWorkbookCausalReplay.Review.Ready->if(alive.get()&&permit.get())review=result
                                            TripWorkbookCausalReplay.Review.NoChange->{rowId=null;failure=false}
                                            TripWorkbookCausalReplay.Review.Held->failure=true
                                        }
                                    }catch(c:CancellationException){throw c}catch(_:Exception){failure=true}
                                    finally{saving=false}
                                }
                            }
                        },modifier=Modifier.testTag("trip-budget-review")){Text(word("Review","בדיקה","Revisar"))}
                    }
                }
                review?.let{draft->
                    val row=TripSyncExtras.decodeStored(TripSyncExtras.Kind.BUDGET,listOf(draft.operation.editedCells)).single()
                    Text(row.fields.getValue("title")+": "+row.fields.getValue("actual_amount")+" "+row.fields.getValue("currency"))
                    Text(word("Save this change on this device only?","לשמור את השינוי במכשיר בלבד?","¿Guardar solo en este dispositivo?"))
                    Row {
                        TextButton(enabled=!saving,onClick={review=null}){Text(word("Cancel","ביטול","Cancelar"))}
                        TextButton(enabled=enabled&&!saving,onClick={
                            saving=true;failure=false;val allowed=AtomicBoolean(true)
                            scope.launch{
                                try{
                                    val result=withContext(Dispatchers.IO){service.commit(tripId,draft){alive.get()&&permit.get()&&allowed.get()}}
                                    failure=result!=TripChecklistLocalStorage.Commit.SAVED;review=null;rowId=null;state=readState()
                                    if(result==TripChecklistLocalStorage.Commit.SAVED)changed()
                                }catch(c:CancellationException){allowed.set(false);throw c}
                                catch(_:Exception){failure=true;review=null;rowId=null;state=readState()}
                                finally{saving=false}
                            }
                        },modifier=Modifier.testTag("trip-budget-save")){Text(word("Save","שמירה","Guardar"))}
                    }
                }
            }},confirmButton={TextButton(enabled=!saving,onClick={opened=false;rowId=null;review=null}){Text(word("Close","סגירה","Cerrar"))}})
    }
}
