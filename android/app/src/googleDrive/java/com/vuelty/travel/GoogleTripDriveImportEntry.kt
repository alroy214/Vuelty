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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import java.util.concurrent.atomic.AtomicBoolean

private enum class DriveImportStep { IDLE, SOURCE, ACCOUNT, CONSENT, AUTHORIZING, RESOLUTION, READING, REVIEW, COMMITTING, LOCAL_SAVED }

/** Debug-only, explicit user actions. No implicit authorize, no token persisted or remote writes.
 * A successful result is accepted only for the current pending request and phase.
 */
internal fun googleTripDriveImportAvailable(): Boolean = true

@Composable
internal fun GoogleTripDriveImportEntry(context:Context,repository:TripRepository,enabled:Boolean,
    onWorkingChanged:(Boolean)->Unit,onImported:(String)->Unit) {
    val language=LocalConfiguration.current.locales[0].language
    fun word(en:String,he:String,es:String)=when(language){"iw","he"->he;"es"->es;else->en}
    val scope=rememberCoroutineScope()
    val latestEnabled by rememberUpdatedState(enabled)
    val latestWorking by rememberUpdatedState(onWorkingChanged)
    val latestImported by rememberUpdatedState(onImported)
    val coordinator=remember(context,repository) {
        GoogleTripDriveImport(repository){GoogleTripBindingStore.forApp(context)}
    }
    fun client()=Identity.getAuthorizationClient(context)
    val routes=remember(context){GoogleRememberedAccount.forApp(context)}
    var keepConnected by remember { mutableStateOf(false) }
    var rememberFailed by remember { mutableStateOf(false) }
    val alive=remember { AtomicBoolean(true) }
    var laneOwner by remember { mutableStateOf<Any?>(null) }
    var laneOpening by remember { mutableStateOf(false) }
    fun releaseLane(){laneOwner?.let{GoogleForegroundReadArbiter.releaseManual(it)};laneOwner=null}
    var step by remember { mutableStateOf(DriveImportStep.IDLE) }
    var pending by remember { mutableStateOf<GoogleTripPickerAuthorization?>(null) }
    var chosen by remember { mutableStateOf<GoogleTripReadContract.Mime?>(null) }
    var accountLabel by remember { mutableStateOf<String?>(null) }
    var review by remember { mutableStateOf<GoogleTripDriveImport.Review?>(null) }
    var savedUid by remember { mutableStateOf<String?>(null) }
    var generation by remember { mutableLongStateOf(0L) }
    var disposed by remember { mutableStateOf(false) }
    var cancelRead by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val readError=word("Could not read this Google file. Choose a valid trip workbook and try again.",
        "לא ניתן לקרוא את הקובץ מגוגל. יש לבחור חוברת טיול תקינה ולנסות שוב.",
        "No se pudo leer el archivo de Google. Elige un archivo de viaje válido y vuelve a intentarlo.")
    val commitError=word("Could not confirm the save. Refresh your trips before trying again.",
        "לא ניתן לאשר את השמירה. יש לרענן את הטיולים לפני ניסיון נוסף.",
        "No se pudo confirmar el guardado. Actualiza los viajes antes de intentarlo de nuevo.")
    fun reset(message:String?=null){
        pending?.cancel();pending=null;chosen=null;accountLabel=null;review=null;savedUid=null;keepConnected=false;rememberFailed=false
        generation++;step=DriveImportStep.IDLE;error=message;cancelRead=false
        releaseLane();latestWorking(false)
    }
    DisposableEffect(Unit){
        onDispose{
            disposed=true;alive.set(false);generation++;pending?.cancel();pending=null;accountLabel=null;latestWorking(false)
            val owner=laneOwner
            val job=scope.coroutineContext[Job]
            if(owner!=null){
                if(job==null)GoogleForegroundReadArbiter.releaseManual(owner)
                else job.invokeOnCompletion{GoogleForegroundReadArbiter.releaseManual(owner)}
            }
        }
    }
    LaunchedEffect(step){latestWorking(step!=DriveImportStep.IDLE)}
    fun current(g:Long,request:GoogleTripPickerAuthorization,expected:DriveImportStep)=
        !disposed&&generation==g&&pending===request&&step==expected
    fun active(g:Long,request:GoogleTripPickerAuthorization,expected:DriveImportStep)=
        latestEnabled&&current(g,request,expected)
    fun readResult(result:AuthorizationResult,request:GoogleTripPickerAuthorization,g:Long,expected:DriveImportStep){
        if(!active(g,request,expected))return
        step=DriveImportStep.READING
        scope.launch {
            try{
                val prepared=withContext(Dispatchers.IO){
                    val port=request.complete(result)
                    try{coordinator.prepare(port)}finally{port.close()}
                }
                if(!current(g,request,DriveImportStep.READING))return@launch
                if(!latestEnabled||cancelRead){reset();return@launch}
                pending=null;if(!keepConnected)accountLabel=null
                if(prepared==null)reset(readError)else{review=prepared;step=DriveImportStep.REVIEW}
            }catch(c:CancellationException){throw c}
             catch(_:Exception){if(current(g,request,DriveImportStep.READING))reset(if(cancelRead||!latestEnabled)null else readError)}
        }
    }
    val consent=rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()){returned->
        val request=pending
        if(request!=null&&step==DriveImportStep.RESOLUTION&&!disposed){
            val g=generation
            val data=returned.data
            if(!latestEnabled||returned.resultCode!=Activity.RESULT_OK||data==null)reset()
            else try{readResult(client().getAuthorizationResultFromIntent(data),request,g,DriveImportStep.RESOLUTION)}
                 catch(_:Exception){if(active(g,request,DriveImportStep.RESOLUTION))reset(readError)}
        }
    }
    val accountPicker=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){returned->
        if(step==DriveImportStep.ACCOUNT&&!disposed){
            val mime=chosen
            val data=returned.data
            val name=data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)
            val type=data?.getStringExtra(AccountManager.KEY_ACCOUNT_TYPE)
            if(!latestEnabled||returned.resultCode!=Activity.RESULT_OK||mime==null||name.isNullOrBlank()||type!="com.google")reset()
            else try{
                pending=GoogleTripPickerAuthorization.begin(Account(name,type),mime)
                accountLabel=name
                step=DriveImportStep.CONSENT
            }catch(_:Exception){reset(readError)}
        }
    }
    fun selectSource(mime:GoogleTripReadContract.Mime){
        if(!latestEnabled||disposed||step!=DriveImportStep.SOURCE)return
        chosen=mime;step=DriveImportStep.ACCOUNT
        try{
            accountPicker.launch(AccountPicker.newChooseAccountIntent(AccountPicker.AccountChooserOptions.Builder()
                .setAllowableAccountsTypes(listOf("com.google")).setAlwaysShowAccountPicker(true).build()))
        }catch(_:Exception){reset(readError)}
    }
    fun authorize(){
        val request=pending?:return
        val g=generation
        if(!active(g,request,DriveImportStep.CONSENT))return
        step=DriveImportStep.AUTHORIZING
        try{
            client().authorize(request.request()).addOnSuccessListener { result->
                if(active(g,request,DriveImportStep.AUTHORIZING)){
                    if(result.hasResolution()){
                        val resolution=result.pendingIntent
                        if(resolution==null)reset(readError)
                        else try{
                            step=DriveImportStep.RESOLUTION
                            consent.launch(IntentSenderRequest.Builder(resolution.intentSender).build())
                        }catch(_:Exception){reset(readError)}
                    }else readResult(result,request,g,DriveImportStep.AUTHORIZING)
                }else if(!disposed&&generation==g&&pending===request)reset()
            }.addOnFailureListener { if(current(g,request,DriveImportStep.AUTHORIZING))reset(if(latestEnabled)readError else null) }
             .addOnCanceledListener { if(current(g,request,DriveImportStep.AUTHORIZING))reset() }
        }catch(_:Exception){reset(readError)}
    }
    OutlinedButton(enabled=enabled&&step==DriveImportStep.IDLE&&!laneOpening,modifier=Modifier.fillMaxWidth()
        .testTag("trip-home-import-google"),onClick={
        if(latestEnabled&&step==DriveImportStep.IDLE&&!disposed){
            laneOpening=true;latestWorking(true)
            val owner=Any()
            scope.launch(start=CoroutineStart.UNDISPATCHED){
                try{
                    GoogleForegroundReadArbiter.acquireManual(owner)
                    if(disposed||!latestEnabled){GoogleForegroundReadArbiter.releaseManual(owner);latestWorking(false);return@launch}
                    laneOwner=owner
                    generation++;error=null;step=DriveImportStep.SOURCE
                }catch(c:CancellationException){GoogleForegroundReadArbiter.releaseManual(owner);throw c}
                 catch(_:Exception){GoogleForegroundReadArbiter.releaseManual(owner);latestWorking(false)}
                finally{laneOpening=false}
            }
        }
    }){Text(word("Choose a file in Google Drive","בחירת קובץ ב-Google Drive","Elegir un archivo en Google Drive"))}
    error?.let { Text(it,color=MaterialTheme.colorScheme.error) }
    when(step){
        DriveImportStep.SOURCE->AlertDialog(onDismissRequest={reset()},modifier=Modifier.testTag("google-trip-source-chooser"),
            title={Text(word("Choose file type","בחירת סוג קובץ","Elige el tipo de archivo"))},
            text={Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
                Text(word("Only the file you choose will be read.","רק הקובץ שתבחר ייקרא.","Solo se leerá el archivo que elijas."))
                GoogleTripReadContract.Mime.entries.forEach { mime->
                    val label=when(mime){
                        GoogleTripReadContract.Mime.SHEET->"Google Sheets"
                        GoogleTripReadContract.Mime.XLSX->"Excel (.xlsx)"
                        GoogleTripReadContract.Mime.CSV->"CSV"
                    }
                    OutlinedButton(enabled=enabled,modifier=Modifier.fillMaxWidth(),onClick={selectSource(mime)}){Text(label)}
                }
            }},confirmButton={},dismissButton={TextButton(modifier=Modifier.testTag("google-trip-source-cancel"),onClick={reset()}){Text(word("Cancel","ביטול","Cancelar"))}})
        DriveImportStep.CONSENT->AlertDialog(onDismissRequest={reset()},
            title={Text(word("Choose a Google file","בחירת קובץ מגוגל","Elige un archivo de Google"))},
            text={Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
                accountLabel?.let { Text(word("Selected account","חשבון שנבחר","Cuenta elegida")+": "+it) }
                Text(word("Google will ask you to choose one file. Vuelty will show its trip details before saving anything. The source will not be changed.",
                    "גוגל יבקש לבחור קובץ אחד. וולטי יציג את פרטי הטיול לפני שמירה. הקובץ המקורי לא ישתנה.",
                    "Google te pedirá que elijas un archivo. Vuelty mostrará los datos del viaje antes de guardar. El archivo original no cambiará."))
                Row { Checkbox(checked=keepConnected,onCheckedChange={keepConnected=it})
                    Text(word("Keep connected on this device","שמור את החיבור במכשיר זה","Mantener conexión en este dispositivo")) }
            }},
            confirmButton={TextButton(enabled=enabled,onClick={authorize()}){Text(word("Continue to Google","המשך ל-Google","Continuar a Google"))}},
            dismissButton={TextButton(onClick={reset()}){Text(word("Cancel","ביטול","Cancelar"))}})
        DriveImportStep.AUTHORIZING,DriveImportStep.RESOLUTION,DriveImportStep.ACCOUNT->
            Text(word("Waiting for the selected file…","ממתינה לקובץ שנבחר…","Esperando el archivo seleccionado…"))
        DriveImportStep.READING->Column {
            Text(if(cancelRead)word("Stopping…","עוצרת…","Deteniendo…")
                else word("Reading the selected file…","קוראת את הקובץ שנבחר…","Leyendo el archivo seleccionado…"))
            TextButton(enabled=!cancelRead,onClick={cancelRead=true;pending?.cancel()}){
                Text(word("Cancel","ביטול","Cancelar"))
            }
        }
        DriveImportStep.REVIEW,DriveImportStep.COMMITTING->review?.let { selected->
            NewTripImportReviewDialog(selected.local,enabled,step==DriveImportStep.COMMITTING,onConfirm={
                if(latestEnabled&&!disposed&&step==DriveImportStep.REVIEW&&review===selected){
                    val g=generation;step=DriveImportStep.COMMITTING
                    val name=accountLabel.takeIf { keepConnected }
                    val binding=selected.snapshot.binding;val route=GoogleRememberedRoute.drive(binding)
                    val enroll=if(name!=null)routes.beginExplicitEnrollment(route)else null
                    scope.launch{
                        val job=coroutineContext[Job]
                        try{
                            val (outcome,remembered)=withContext(Dispatchers.IO){
                                val result=coordinator.commit(selected,selected.local.approvalKey)
                                val kept=if(enroll!=null&&name!=null&&result==GoogleTripDriveImport.Result.LINKED_LOCAL)
                                    routes.remember(route,enroll,name){
                                        alive.get()&&job?.isActive==true&&GoogleTripBindingStore.forApp(context)
                                            .localEvidence(binding.tripUid,repository)==GoogleTripBindingStore.LocalEvidence.Matched(binding)
                                    }
                                    else enroll==null
                                result to kept
                            }
                            if(disposed||generation!=g)return@launch
                            val uid=selected.snapshot.binding.tripUid
                            when(outcome){
                                GoogleTripDriveImport.Result.LINKED_LOCAL->{
                                    if(remembered){reset();latestImported(uid)}
                                    else {rememberFailed=true;review=null;savedUid=uid;step=DriveImportStep.LOCAL_SAVED}
                                }
                                GoogleTripDriveImport.Result.SAVED_LOCAL_RECONNECT_REQUIRED->{
                                    review=null;savedUid=uid;step=DriveImportStep.LOCAL_SAVED
                                }
                                GoogleTripDriveImport.Result.REFUSED->reset(commitError)
                            }
                        }catch(c:CancellationException){throw c}
                         catch(_:Exception){if(!disposed&&generation==g)reset(commitError)}
                    }
                }
            },onCancel={if(step==DriveImportStep.REVIEW)reset()})
        }
        DriveImportStep.LOCAL_SAVED->AlertDialog(onDismissRequest={},
            title={Text(word("Trip saved on this device","הטיול נשמר במכשיר","Viaje guardado en este dispositivo"))},
            text={Text(if(rememberFailed)word("Your trip is saved. The connection could not be remembered on this device; reconnect later.",
                "הטיול נשמר. לא ניתן לשמור את החיבור במכשיר; התחבר מחדש בהמשך.",
                "Tu viaje está guardado. No se pudo recordar la conexión en este dispositivo; reconecta más tarde.")
                else word("The Google connection could not be confirmed. Your trip is saved; don't import it again.",
                "לא ניתן לאמת את החיבור לגוגל. הטיול נשמר; אין לייבא אותו שוב.",
                "No se pudo confirmar la conexión de Google. Tu viaje está guardado; no lo importes otra vez."))},
            confirmButton={TextButton(onClick={val uid=savedUid;if(uid!=null){reset();latestImported(uid)}}){Text(word("Open trip","פתיחת טיול","Abrir viaje"))}})
        DriveImportStep.IDLE->Unit
    }
}
