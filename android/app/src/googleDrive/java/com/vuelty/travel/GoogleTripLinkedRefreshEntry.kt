package com.vuelty.travel

import android.accounts.Account
import android.accounts.AccountManager
import android.app.Activity
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.AccountPicker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import java.util.concurrent.atomic.AtomicBoolean

@Composable
internal fun GoogleTripLinkedRefreshOption(context:Context,repository:TripRepository,tripUid:String,
    enabled:Boolean,onSelect:(GoogleTripReadContract.Binding)->Unit) {
    val language=LocalConfiguration.current.locales[0].language
    fun word(en:String,he:String,es:String)=when(language){"iw","he"->he;"es"->es;else->en}
    // Local only, no provider client and no account chooser on composition.
    val evidence by produceState<GoogleTripBindingStore.LocalEvidence?>(null,repository,tripUid){
        value=withContext(Dispatchers.IO){
            try{GoogleTripBindingStore.forApp(context).localEvidence(tripUid,repository)}
            catch(c:CancellationException){throw c}catch(_:Exception){null}
        }
    }
    val selected=evidence
    when(selected){
        is GoogleTripBindingStore.LocalEvidence.Matched -> DropdownMenuItem(
            text={Text(word("Refresh from Google","רענון מ-Google","Actualizar desde Google"))},
            modifier=Modifier.testTag("trip-google-refresh-option"),
            enabled=enabled,onClick={if(enabled&&evidence==selected)onSelect(selected.binding)})
        is GoogleTripBindingStore.LocalEvidence.ReconnectRequired -> DropdownMenuItem(
            text={Text(word("Google connection needs review","יש לבדוק את החיבור לגוגל","Revisa la conexión de Google"))},
            enabled=false,onClick={})
        else->Unit
    }
}

private enum class RefreshStep { INTRO,ACCOUNT,CONSENT,AUTHORIZING,RESOLUTION,READING,REVIEW,COMMITTING,RESULT }

/** Dialog lives outside the trip list. Explicit action at each external/commit step;
 * no account token, selected email, or in-flight operation survives disposal. */
@Composable
internal fun GoogleTripLinkedRefreshEntry(context:Context,repository:TripRepository,binding:GoogleTripReadContract.Binding,
    enabled:Boolean,onFinished:()->Unit,onUpdated:(String)->Unit,
    store:GoogleTripBindingStore=remember(context){GoogleTripBindingStore.forApp(context)},
    onDisposed:()->Unit={}) {
    val language=LocalConfiguration.current.locales[0].language
    fun word(en:String,he:String,es:String)=when(language){"iw","he"->he;"es"->es;else->en}
    val scope=rememberCoroutineScope()
    val latestEnabled by rememberUpdatedState(enabled)
    val latestFinished by rememberUpdatedState(onFinished)
    val latestUpdated by rememberUpdatedState(onUpdated)
    val coordinator=remember(repository,store){GoogleTripLinkedRefresh(repository,store)}
    fun client()=Identity.getAuthorizationClient(context)
    val routes=remember(context){GoogleRememberedAccount.forApp(context)}
    val route=remember(binding){GoogleRememberedRoute.drive(binding)}
    var remembered by remember(binding){mutableStateOf<GoogleRememberedAccount.Lease?>(null)}
    var routeReady by remember(binding){mutableStateOf(false)}
    var forgetFailed by remember(binding){mutableStateOf(false)}
    var keepConnected by remember(binding){mutableStateOf(false)}
    var retainedAttempt by remember { mutableStateOf(false) }
    var activeRoute by remember { mutableStateOf<GoogleRememberedAccount.Lease?>(null) }
    var enrollment by remember { mutableStateOf<GoogleRememberedAccount.Enrollment?>(null) }
    var attempt by remember { mutableStateOf(AtomicBoolean(false)) }
    LaunchedEffect(binding){
        remembered=withContext(Dispatchers.IO){routes.load(route)}
        forgetFailed=routes.forgetPending(route)
        routeReady=true
    }
    var step by remember { mutableStateOf(RefreshStep.INTRO) }
    var pending by remember { mutableStateOf<GoogleTripPickerAuthorization?>(null) }
    var accountLabel by remember { mutableStateOf<String?>(null) }
    var review by remember { mutableStateOf<GoogleTripLinkedRefresh.Read.Review?>(null) }
    var generation by remember { mutableLongStateOf(0L) }
    var disposed by remember { mutableStateOf(false) }
    var cancelRead by remember { mutableStateOf(false) }
    var resultMessage by remember { mutableStateOf("") }
    var updated by remember { mutableStateOf(false) }
    val readError=word("Could not refresh the linked file. Check your connection and choose the original account and file.",
        "לא ניתן לרענן את הקובץ המקושר. בדוק את החיבור ובחר בחשבון ובקובץ המקוריים.",
        "No se pudo actualizar el archivo vinculado. Comprueba la conexión y elige la cuenta y el archivo originales.")
    val conflict=word("The connection or trip changed. Nothing was updated. Review the link and try again.",
        "החיבור או הטיול השתנו. לא בוצע עדכון. בדוק את הקישור ונסה שוב.",
        "La conexión o el viaje cambiaron. No se actualizó nada. Revisa el vínculo e inténtalo de nuevo.")
    fun clear(){attempt.set(false);pending?.cancel();pending=null;accountLabel=null;review=null;generation++
        enrollment=null;activeRoute=null;retainedAttempt=false;keepConnected=false}
    fun finish(){if(!disposed){clear();latestFinished()}}
    fun showResult(message:String,saved:Boolean=false){clear();resultMessage=message;updated=saved;step=RefreshStep.RESULT}
    val latestDisposed by rememberUpdatedState(onDisposed)
    DisposableEffect(Unit){onDispose{
        disposed=true;attempt.set(false);generation++;pending?.cancel();pending=null;accountLabel=null
        val job=scope.coroutineContext[Job]
        if(job==null)latestDisposed() else job.invokeOnCompletion{
            android.os.Handler(android.os.Looper.getMainLooper()).post{latestDisposed()}
        }
    }}
    fun current(g:Long,request:GoogleTripPickerAuthorization,expected:RefreshStep)=
        !disposed&&generation==g&&pending===request&&step==expected
    fun active(g:Long,request:GoogleTripPickerAuthorization,expected:RefreshStep)=
        latestEnabled&&current(g,request,expected)
    fun readResult(result:AuthorizationResult,request:GoogleTripPickerAuthorization,g:Long,expected:RefreshStep){
        if(!active(g,request,expected))return
        step=RefreshStep.READING
        val gate=attempt;val retained=activeRoute;val enroll=enrollment;val name=accountLabel
        scope.launch {
            val job=coroutineContext[Job]
            try{
                val prepared=withContext(Dispatchers.IO){
                    // Re-check local authority before provider self/selected read.
                    fun stillBound()=gate.get()&&job?.isActive==true&&
                        coordinator.localEvidence(binding.tripUid)==GoogleTripBindingStore.LocalEvidence.Matched(binding)&&
                        (retained==null||routes.current(route,retained))
                    if(!stillBound())GoogleTripLinkedRefresh.Read.Blocked
                    else {
                        val port=request.complete(result)
                        val value=try{coordinator.readAfterExplicitAuthorization(binding,port)}finally{port.close()}
                        if(!stillBound())GoogleTripLinkedRefresh.Read.Blocked
                        else {
                            if(enroll!=null&&name!=null&&(value is GoogleTripLinkedRefresh.Read.Review||value==GoogleTripLinkedRefresh.Read.Unchanged)){
                                check(routes.remember(route,enroll,name,::stillBound))
                            }
                            value
                        }
                    }
                }
                if(!current(g,request,RefreshStep.READING))return@launch
                if(!latestEnabled||cancelRead){finish();return@launch}
                pending=null;accountLabel=null
                when(prepared){
                    GoogleTripLinkedRefresh.Read.Unavailable->showResult(readError)
                    GoogleTripLinkedRefresh.Read.Blocked->showResult(conflict)
                    GoogleTripLinkedRefresh.Read.WaitingRemote->showResult(word(
                        "Changes need separate review. No update was made.",
                        "השינויים דורשים בדיקה נפרדת. לא בוצע עדכון.",
                        "Los cambios requieren una revisión aparte. No se actualizó nada."))
                    GoogleTripLinkedRefresh.Read.Unchanged->showResult(word(
                        "No changes to your trip. Nothing was updated.",
                        "אין שינויים בטיול. לא בוצע עדכון.",
                        "No hay cambios en tu viaje. No se actualizó nada."))
                    is GoogleTripLinkedRefresh.Read.Review->{review=prepared;step=RefreshStep.REVIEW}
                }
            }catch(c:CancellationException){throw c}
             catch(_:Exception){if(current(g,request,RefreshStep.READING)){if(cancelRead||!latestEnabled)finish()else showResult(readError)}}
        }
    }
    val consent=rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()){returned->
        val request=pending
        if(request!=null&&step==RefreshStep.RESOLUTION&&!disposed){
            val g=generation;val data=returned.data
            if(!latestEnabled||returned.resultCode!=Activity.RESULT_OK||data==null)finish()
            else try{readResult(client().getAuthorizationResultFromIntent(data),request,g,RefreshStep.RESOLUTION)}
                 catch(_:Exception){if(active(g,request,RefreshStep.RESOLUTION))showResult(readError)}
        }
    }
    val accountPicker=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){returned->
        if(step==RefreshStep.ACCOUNT&&!disposed){
            val data=returned.data
            val name=data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)
            val type=data?.getStringExtra(AccountManager.KEY_ACCOUNT_TYPE)
            if(!latestEnabled||returned.resultCode!=Activity.RESULT_OK||name.isNullOrBlank()||type!="com.google")finish()
            else try{
                pending=GoogleTripPickerAuthorization.begin(Account(name,type),binding.mime,binding)
                accountLabel=name;step=RefreshStep.CONSENT
            }catch(_:Exception){showResult(readError)}
        }
    }
    fun chooseAccount(){
        if(!latestEnabled||disposed||step!=RefreshStep.INTRO||forgetFailed)return
        attempt.set(false);attempt=AtomicBoolean(true);retainedAttempt=false;activeRoute=null;enrollment=null
        generation++;val g=generation;step=RefreshStep.ACCOUNT
        scope.launch {
            val evidence=withContext(Dispatchers.IO){coordinator.localEvidence(binding.tripUid)}
            if(disposed||g!=generation||step!=RefreshStep.ACCOUNT)return@launch
            if(!latestEnabled){finish();return@launch}
            if(evidence!=GoogleTripBindingStore.LocalEvidence.Matched(binding)){showResult(conflict);return@launch}
            try{accountPicker.launch(AccountPicker.newChooseAccountIntent(AccountPicker.AccountChooserOptions.Builder()
                .setAllowableAccountsTypes(listOf("com.google")).setAlwaysShowAccountPicker(true).build()))}
            catch(_:Exception){showResult(readError)}
        }
    }
    fun authorize(){
        val request=pending?:return;val g=generation
        if(!active(g,request,RefreshStep.CONSENT))return
        if(keepConnected&&!retainedAttempt)enrollment=routes.beginExplicitEnrollment(route)
        step=RefreshStep.AUTHORIZING
        try{
            client().authorize(request.request()).addOnSuccessListener { result->
                if(active(g,request,RefreshStep.AUTHORIZING)){
                    if(result.hasResolution()){
                        if(retainedAttempt){
                            showResult(word("Google needs you to reconnect. Choose the original account in the connection screen.",
                                "נדרש חיבור מחדש לגוגל. בחר את החשבון המקורי במסך החיבור.",
                                "Google necesita reconectar. Elige la cuenta original en la pantalla de conexión."))
                            return@addOnSuccessListener
                        }
                        val resolution=result.pendingIntent
                        if(resolution==null)showResult(readError)
                        else try{step=RefreshStep.RESOLUTION;consent.launch(IntentSenderRequest.Builder(resolution.intentSender).build())}
                        catch(_:Exception){showResult(readError)}
                    }else readResult(result,request,g,RefreshStep.AUTHORIZING)
                }else if(!disposed&&generation==g&&pending===request)finish()
            }.addOnFailureListener { if(current(g,request,RefreshStep.AUTHORIZING))showResult(readError) }
             .addOnCanceledListener { if(current(g,request,RefreshStep.AUTHORIZING))finish() }
        }catch(_:Exception){showResult(readError)}
    }
    fun refreshRemembered(){
        val lease=remembered?:return
        if(!latestEnabled||disposed||step!=RefreshStep.INTRO||forgetFailed)return
        attempt.set(false);val gate=AtomicBoolean(true);attempt=gate
        generation++;val g=generation;step=RefreshStep.ACCOUNT
        scope.launch {
            fun stillBound()=gate.get()&&routes.current(route,lease)&&
                coordinator.localEvidence(binding.tripUid)==GoogleTripBindingStore.LocalEvidence.Matched(binding)
            try{
                val valid=withContext(Dispatchers.IO){stillBound()}
                if(disposed||g!=generation||step!=RefreshStep.ACCOUNT||!latestEnabled)return@launch
                if(!valid){showResult(conflict);return@launch}
                retainedAttempt=true;activeRoute=lease;accountLabel=lease.account
                pending=GoogleTripPickerAuthorization.beginRetained(Account(lease.account,"com.google"),binding,::stillBound)
                step=RefreshStep.CONSENT;authorize()
            }catch(c:CancellationException){throw c}
             catch(_:Exception){if(!disposed&&g==generation)showResult(readError)}
        }
    }
    fun forgetRemembered(){
        if(disposed||step!=RefreshStep.INTRO||!routeReady)return
        attempt.set(false);routeReady=false
        scope.launch {
            val removed=withContext(Dispatchers.IO){routes.forget(route)}
            if(!disposed){
                routeReady=true;forgetFailed=!removed
                if(removed)remembered=null
            }
        }
    }
    when(step){
        RefreshStep.INTRO->AlertDialog(onDismissRequest={finish()},modifier=Modifier.testTag("trip-google-refresh-intro"),
            title={Text(word("Refresh linked trip","רענון טיול מקושר","Actualizar viaje vinculado"))},
            text={Column {
                if(forgetFailed){
                    Text(word("Could not forget the connection. No remembered refresh will run. Try again.",
                        "לא ניתן לשכוח את החיבור. רענון מהחיבור השמור לא יופעל. נסה שוב.",
                        "No se pudo olvidar la conexión. No se realizará una actualización recordada. Inténtalo de nuevo."))
                    TextButton(enabled=routeReady,onClick={forgetRemembered()}){Text(word("Try forgetting again","נסה לשכוח שוב","Volver a olvidar"))}
                }else if(remembered!=null) {
                    Text(word("Your original account and workbook are remembered on this device. Review changes before applying them.",
                        "החיבור לחשבון ולקובץ המקוריים שמור במכשיר. בדוק שינויים לפני החלתם.",
                        "La cuenta y el archivo originales se recuerdan en este dispositivo. Revisa los cambios antes de aplicarlos."))
                    TextButton(enabled=enabled&&routeReady,onClick={chooseAccount()}){Text(word("Reconnect original account","חיבור מחדש לחשבון המקורי","Reconectar cuenta original"))}
                    TextButton(enabled=routeReady,onClick={forgetRemembered()}){Text(word("Forget connection on this device","שכח את החיבור במכשיר","Olvidar conexión en este dispositivo"))}
                }else Text(word("Choose the original Google account and file. Review changes before applying them. The file will not be changed.",
                    "בחר את החשבון והקובץ המקוריים בגוגל. בדוק שינויים לפני העדכון. הקובץ לא ישתנה.",
                    "Elige la cuenta y el archivo originales de Google. Revisa los cambios antes de aplicarlos. El archivo no se modificará."))
            }},
            confirmButton={TextButton(enabled=enabled&&routeReady&&!forgetFailed,onClick={if(remembered!=null)refreshRemembered()else chooseAccount()}){
                Text(if(remembered!=null)word("Check for changes","בדוק שינויים","Buscar cambios")else word("Choose account","בחירת חשבון","Elegir cuenta"))}},
            dismissButton={TextButton(modifier=Modifier.testTag("trip-google-refresh-cancel"),onClick={finish()}){Text(word("Cancel","ביטול","Cancelar"))}})
        RefreshStep.CONSENT->AlertDialog(onDismissRequest={finish()},
            title={Text(word("Choose the linked Google file","בחר את הקובץ המקושר בגוגל","Elige el archivo vinculado de Google"))},
            text={Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
                accountLabel?.let{Text(word("Selected account","החשבון שנבחר","Cuenta elegida")+": "+it)}
                Text(word("Only the original linked file can be used. Nothing is saved without your confirmation.",
                    "אפשר להשתמש רק בקובץ המקושר המקורי. דבר לא יישמר ללא אישורך.",
                    "Solo se puede usar el archivo original vinculado. No se guardará nada sin tu confirmación."))
                Row { Checkbox(checked=keepConnected,onCheckedChange={keepConnected=it})
                    Text(word("Keep connected on this device","שמור את החיבור במכשיר זה","Mantener conexión en este dispositivo")) }
            }},
            confirmButton={TextButton(enabled=enabled,onClick={authorize()}){Text(word("Continue to Google","המשך ל-Google","Continuar a Google"))}},
            dismissButton={TextButton(onClick={finish()}){Text(word("Cancel","ביטול","Cancelar"))}})
        RefreshStep.ACCOUNT,RefreshStep.AUTHORIZING,RefreshStep.RESOLUTION,RefreshStep.READING ->
            AlertDialog(onDismissRequest={},title={Text(if(cancelRead)word("Stopping…","עוצרת…","Deteniendo…")
                else word("Waiting for the linked file…","ממתינה לקובץ המקושר…","Esperando el archivo vinculado…"))},
                text={LinearProgressIndicator(Modifier.fillMaxWidth())},confirmButton={},
                dismissButton={TextButton(enabled=!cancelRead,onClick={
                    if(step==RefreshStep.READING){attempt.set(false);cancelRead=true;pending?.cancel()}else finish()
                }){Text(word("Cancel","ביטול","Cancelar"))}})
        RefreshStep.REVIEW,RefreshStep.COMMITTING->review?.let { selected->
            GoogleTripLinkedRefreshReview(selected,enabled,step==RefreshStep.COMMITTING,onApprove={key->
                if(latestEnabled&&!disposed&&step==RefreshStep.REVIEW&&review===selected&&key==selected.local.review.approvalKey){
                    val g=generation;step=RefreshStep.COMMITTING
                    scope.launch {
                        try{
                            val gate=attempt;val retained=activeRoute
                            // A retained review may have been open while collaborators edited the workbook.
                            // One explicitly approved fresh exact readback; never repeat a picker or launch consent automatically.
                            val fresh=retained?.let{lease->readRetainedGoogleTrip(context,coordinator,binding,lease){
                                gate.get()&&routes.current(route,lease)
                            }}
                            val outcome=withContext(Dispatchers.IO){
                                if(!gate.get())GoogleTripLinkedRefresh.Commit.REFUSED
                                else if(retained!=null&&((fresh as? RetainedDriveRead.Checked)?.result!=selected))
                                    GoogleTripLinkedRefresh.Commit.REFUSED
                                else if(retained!=null)routes.whileCurrent(route,retained){
                                    if(gate.get())coordinator.apply(selected,key)else GoogleTripLinkedRefresh.Commit.REFUSED
                                }?:GoogleTripLinkedRefresh.Commit.REFUSED
                                else coordinator.apply(selected,key)}
                            if(disposed||generation!=g)return@launch
                            when(outcome){
                                GoogleTripLinkedRefresh.Commit.REFUSED->showResult(conflict)
                                GoogleTripLinkedRefresh.Commit.UPDATED_LOCAL->showResult(word(
                                    "Your local trip was updated.","הטיול המקומי עודכן.","Se actualizó tu viaje local."),true)
                                GoogleTripLinkedRefresh.Commit.UPDATED_LOCAL_RECONNECT_REQUIRED->showResult(word(
                                    "Your local trip was saved, but the Google link needs review. Do not import again.",
                                    "הטיול המקומי נשמר, אך יש לבדוק את הקישור לגוגל. אין לייבא שוב.",
                                    "Guardamos tu viaje local, pero revisa el vínculo de Google. No lo importes otra vez."),true)
                            }
                        }catch(c:CancellationException){throw c}
                         catch(_:Exception){if(!disposed&&generation==g)showResult(word(
                             "Could not confirm the save. Refresh your trips before retrying.",
                             "לא ניתן לאמת את השמירה. רענן את הטיולים לפני ניסיון נוסף.",
                             "No se pudo confirmar el guardado. Actualiza tus viajes antes de reintentar."))}
                    }
                }
            },onCancel={if(step==RefreshStep.REVIEW)finish()})
        }
        RefreshStep.RESULT->AlertDialog(onDismissRequest={if(!updated)finish()},
            title={Text(word("Trip refresh","רענון הטיול","Actualización del viaje"))},
            text={Text(resultMessage)},confirmButton={TextButton(onClick={
                if(!disposed){if(updated){clear();latestUpdated(binding.tripUid)}else finish()}
            }){Text(if(updated)word("Open trip","פתיחת הטיול","Abrir viaje")else word("Close","סגירה","Cerrar"))}})
    }
}
