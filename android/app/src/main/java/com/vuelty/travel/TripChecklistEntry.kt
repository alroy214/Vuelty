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
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Existing active trip, imported checklist only. Never contacts a provider. */
@Composable
internal fun TripChecklistEntry(context:Context,repository:TripRepository,tripId:String,revision:Long,
    enabled:Boolean,onChanged:()->Unit,bindingStore:GoogleTripBindingStore?=null,rememberedStore:GoogleRememberedAccount?=null) {
    key(tripId) {
        val language=LocalConfiguration.current.locales[0].language
        fun word(en:String,he:String,es:String)=when(language){"iw","he"->he;"es"->es;else->en}
        val service=remember(context,repository,bindingStore){TripMixedWorkbookLocal(repository,bindingStore?:GoogleTripBindingStore.forApp(context))}
        val routes=remember(context,rememberedStore){rememberedStore?:GoogleRememberedAccount.forApp(context)}
        val scope=rememberCoroutineScope()
        val currentEnabled by rememberUpdatedState(enabled)
        val currentChanged by rememberUpdatedState(onChanged)
        var state by remember{mutableStateOf<TripMixedWorkbookLocalStorage.State>(TripMixedWorkbookLocalStorage.State.Unavailable)}
        var opened by remember{mutableStateOf(false)}
        var review by remember{mutableStateOf<TripWorkbookCausalReplay.Review.Ready?>(null)}
        var saving by remember{mutableStateOf(false)}
        var failure by remember{mutableStateOf(false)}
        var route by remember{mutableStateOf<GoogleRememberedRoute?>(null)}
        var forgetReview by remember{mutableStateOf(false)}
        var forgetFailed by remember{mutableStateOf(false)}
        val alive=remember{AtomicBoolean(true)}
        val permit=remember{AtomicBoolean(enabled)}
        SideEffect{permit.set(enabled)}
        DisposableEffect(Unit){onDispose{alive.set(false);permit.set(false)}}
        suspend fun load():TripMixedWorkbookLocalStorage.State=try{withContext(Dispatchers.IO){service.read(tripId)}}
            catch(c:CancellationException){throw c}
            catch(_:Exception){TripMixedWorkbookLocalStorage.State.Held}
        suspend fun refreshRoute(){route=try{withContext(Dispatchers.IO){
            service.rememberedRoute(tripId)?.takeIf{routes.load(it)!=null||routes.forgetPending(it)}
        }}catch(c:CancellationException){throw c}catch(_:Exception){null}}
        LaunchedEffect(revision){state=load();refreshRoute()}
        val value=(state as? TripMixedWorkbookLocalStorage.State.Ready)?.snapshot
        val visible=value?.view?.workbook?.extras?.checklist?.filter{!it.deleted}.orEmpty()
        if(visible.isNotEmpty()||state==TripMixedWorkbookLocalStorage.State.Held||value?.operations?.any{it.row.kind==TripSyncExtras.Kind.CHECK}==true)
            TextButton(enabled=enabled&&!saving,onClick={opened=true;failure=false;scope.launch{state=load();refreshRoute()}},
                modifier=Modifier.testTag("trip-checklist-open")){
                Text(word("Checklist","רשימת משימות","Lista de tareas"))
            }
        if(opened)AlertDialog(onDismissRequest={if(!saving){opened=false;review=null;forgetReview=false}},
            title={Text(word("Checklist","רשימת משימות","Lista de tareas"))},
            text={Column(Modifier.heightIn(max=360.dp).verticalScroll(rememberScrollState())){
                if(state==TripMixedWorkbookLocalStorage.State.Held||failure)
                    Text(word("Changes need review. No cloud changes made.","השינויים דורשים בדיקה. הקובץ בענן לא שונה.",
                        "Los cambios requieren revisión. No se modificó el archivo en la nube."),modifier=Modifier.testTag("trip-checklist-held"))
                if(value?.operations?.any{it.row.kind==TripSyncExtras.Kind.CHECK}==true)
                    Text(word("Saved locally. Workbook not updated.","נשמר במכשיר. הקובץ לא עודכן.","Guardado localmente. El archivo no se actualizó."),modifier=Modifier.testTag("trip-checklist-pending"))
                if(value==null&&state!=TripMixedWorkbookLocalStorage.State.Held)
                    Text(word("No checklist available.","אין רשימת משימות זמינה.","No hay lista de tareas disponible."))
                visible.forEach{row->
                    val complete=row.fields["status"]=="DONE"
                    val active=row.fields["scenario"] in setOf("ALL",value?.base?.current?.workbook?.core?.trip?.selectedScenario)
                    Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                        Checkbox(modifier=Modifier.testTag("trip-checklist-row-"+row.uid),checked=complete,enabled=currentEnabled&&active&&!saving&&review==null&&!forgetReview&&row.fields["status"] in setOf("OPEN","DONE"),
                            onCheckedChange={checked->
                                if(value!=null&&currentEnabled){
                                    saving=true;failure=false
                                    scope.launch{
                                        try{
                                            val proposed=withContext(Dispatchers.Default){TripMixedWorkbookLocalStorage.review(value,
                                                TripWorkbookCausalReplay.RowKey(TripSyncExtras.Kind.CHECK,row.uid),TripWorkbookCausalReplay.Change.Checklist(checked))}
                                            if(alive.get()&&permit.get())review=proposed as? TripWorkbookCausalReplay.Review.Ready
                                            failure=proposed==TripWorkbookCausalReplay.Review.Held
                                        }catch(c:CancellationException){throw c}catch(_:Exception){failure=true}
                                        finally{saving=false}
                                    }
                                }
                            })
                        Column(Modifier.weight(1f)){
                            Text(row.fields["title"].orEmpty())
                            listOf(row.fields["due_date"].orEmpty(),row.fields["notes"].orEmpty()).filter(String::isNotBlank).forEach{Text(it)}
                            if(row.fields["status"]=="BLOCKED")Text(word("Blocked","חסום","Bloqueado"))
                            if(!active)Text(word("Alternative (view only)","חלופה (לצפייה בלבד)","Alternativa (solo lectura)"))
                        }
                    }
                }
                review?.let{draft->
                    val reviewedCells=draft.operation.editedCells
                    val proposed=if(reviewedCells[4]=="DONE")word("Completed","הושלמה","Completada")else word("Open","פתוחה","Pendiente")
                    Text(reviewedCells[3]+": "+proposed,modifier=Modifier.testTag("trip-checklist-reviewed-item"))
                    Text(word("Save this change on this device only?","לשמור שינוי זה במכשיר בלבד?","¿Guardar este cambio solo en este dispositivo?"))
                    Row {
                        TextButton(modifier=Modifier.testTag("trip-checklist-cancel"),enabled=!saving,onClick={review=null}){Text(word("Cancel","ביטול","Cancelar"))}
                        TextButton(modifier=Modifier.testTag("trip-checklist-save"),enabled=currentEnabled&&!saving,onClick={
                            saving=true;failure=false
                            val allowed=AtomicBoolean(true)
                            scope.launch{
                                try{
                                    val result=withContext(Dispatchers.IO){service.commit(tripId,draft){alive.get()&&permit.get()&&allowed.get()}}
                                    failure=result!=TripChecklistLocalStorage.Commit.SAVED
                                    review=null;state=load()
                                    if(result==TripChecklistLocalStorage.Commit.SAVED)currentChanged()
                                }catch(c:CancellationException){allowed.set(false);throw c}
                                catch(_:Exception){failure=true;review=null;state=load()}
                                finally{saving=false}
                            }
                        }){Text(word("Save","שמירה","Guardar"))}
                    }
                }
                if(route!=null&&review==null){
                    if(forgetReview){
                        Text(word("Forget remembered account? Local checklist changes stay on this device.",
                            "לשכוח את החשבון השמור? השינויים המקומיים יישארו במכשיר.",
                            "¿Olvidar la cuenta recordada? Los cambios locales permanecen en este dispositivo."))
                        Row{
                            TextButton(enabled=!saving,onClick={forgetReview=false}){Text(word("Cancel","ביטול","Cancelar"))}
                            TextButton(modifier=Modifier.testTag("trip-checklist-forget-confirm"),enabled=!saving,onClick={
                                val exact=route
                                saving=true
                                scope.launch{
                                    try{
                                        // Recheck source identity, never infer a route from a missing/corrupt binding.
                                        val removed=withContext(Dispatchers.IO){
                                            val current=service.rememberedRoute(tripId)
                                            exact!=null&&current?.key==exact.key&&routes.forget(exact)
                                        }
                                        forgetFailed=!removed;forgetReview=false;refreshRoute();state=load()
                                    }catch(c:CancellationException){throw c}
                                    catch(_:Exception){forgetFailed=true;forgetReview=false}
                                    finally{saving=false}
                                }
                            }){Text(word("Forget","שכח","Olvidar"))}
                        }
                    }else TextButton(modifier=Modifier.testTag("trip-checklist-forget"),enabled=!saving,onClick={forgetReview=true}){
                        Text(word("Forget remembered account","שכח חשבון שמור","Olvidar cuenta recordada"))
                    }
                }
                if(forgetFailed)Text(word("Could not forget the remembered account.","לא ניתן לשכוח את החשבון השמור.","No se pudo olvidar la cuenta recordada."))
            }},
            confirmButton={TextButton(modifier=Modifier.testTag("trip-checklist-close"),enabled=!saving,onClick={opened=false;review=null;forgetReview=false}){Text(word("Close","סגירה","Cerrar"))}})
    }
}
