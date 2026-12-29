package com.vuelty.travel

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal enum class PlanTransferDirection { IMPORT, EXPORT }
internal enum class PlanTransferFormat { XLSX, CSV, GOOGLE_SHEETS }
internal data class PlanTransferContext(val tripUid:String,val anchor:CanonicalPlanAnchor?)
internal data class PlanTransferRequest(val context:PlanTransferContext,val direction:PlanTransferDirection,val format:PlanTransferFormat)
/** A single explicit selection only. It must not perform an automatic export/import, create a second trip, select a different file or report synchronization. */
internal fun interface PlanTransferLauncher { suspend fun open(request:PlanTransferRequest):PlanTransferLaunchResult }
internal enum class PlanTransferLaunchResult { OPENED, CANCELLED, UNAVAILABLE, STALE, FAILED }
/** Supply a real reviewed handler only for formats that are operational on this device. Null means unavailable. */
internal data class PlanTransferActions(
    val importExcel:PlanTransferLauncher?=null,val importCsv:PlanTransferLauncher?=null,
    val exportExcel:PlanTransferLauncher?=null,val exportCsv:PlanTransferLauncher?=null,
    val connectExistingSheet:PlanTransferLauncher?=null
) {
    fun launcher(direction:PlanTransferDirection,format:PlanTransferFormat,context:PlanTransferContext):PlanTransferLauncher? {
        if(context.tripUid.isBlank()||context.anchor?.tripUid?.let{it!=context.tripUid}==true)return null
        if(direction==PlanTransferDirection.EXPORT&&context.anchor==null)return null
        return when(format){
            PlanTransferFormat.XLSX->if(direction==PlanTransferDirection.IMPORT)importExcel else exportExcel
            PlanTransferFormat.CSV->if(direction==PlanTransferDirection.IMPORT)importCsv else exportCsv
            PlanTransferFormat.GOOGLE_SHEETS->connectExistingSheet
        }
    }
    fun formats(direction:PlanTransferDirection,context:PlanTransferContext)=PlanTransferFormat.entries.filter { launcher(direction,it,context)!=null }
}
/** Validate the exact reviewed trip selection again after opening the format chooser. No stale or unavailable callback is invoked. */
internal suspend fun launchPlanTransfer(request:PlanTransferRequest,current:PlanTransferContext?,actions:PlanTransferActions?):PlanTransferLaunchResult {
    if(request.context!=current)return PlanTransferLaunchResult.STALE
    val launch=actions?.launcher(request.direction,request.format,request.context)?:return PlanTransferLaunchResult.UNAVAILABLE
    return launch.open(request)
}
private class TransferWords(tag:String){
    private val language=Locale.forLanguageTag(tag).language.lowercase(Locale.ROOT)
    fun t(en:String,he:String,es:String)=when(language){"he","iw"->he;"es"->es;else->en}
    fun title(direction:PlanTransferDirection)=if(direction==PlanTransferDirection.IMPORT)t("Import","ייבוא","Importar")else t("Export","ייצוא","Exportar")
    fun title(format:PlanTransferFormat)=when(format){
        PlanTransferFormat.XLSX->"Excel (.xlsx)"
        PlanTransferFormat.CSV->"CSV (.csv)"
        PlanTransferFormat.GOOGLE_SHEETS->"Google Sheets"
    }
    fun description(format:PlanTransferFormat)=when(format){
        PlanTransferFormat.XLSX->t("Full plan, colors and layout","תוכנית מלאה, צבעים ועיצוב","Plan completo, colores y formato")
        PlanTransferFormat.CSV->t("Full data and color values; no formatting","כל הנתונים וערכי הצבע, ללא עיצוב","Todos los datos y valores de color; sin formato")
        PlanTransferFormat.GOOGLE_SHEETS->t("Connect an existing sheet for sync","חבר גיליון קיים לסנכרון","Conectar una hoja existente para sincronizar")
    }
    fun result(r:PlanTransferLaunchResult):String?=when(r){
        PlanTransferLaunchResult.CANCELLED,PlanTransferLaunchResult.OPENED->null
        PlanTransferLaunchResult.STALE->t("The plan changed. Try again.","התוכנית השתנתה. נסה שוב.","El plan cambió. Inténtalo de nuevo.")
        PlanTransferLaunchResult.UNAVAILABLE->t("This option is not available.","האפשרות אינה זמינה.","Esta opción no está disponible.")
        PlanTransferLaunchResult.FAILED->t("Could not open the file selection.","לא ניתן לפתוח בחירת קובץ.","No se pudo abrir la selección de archivo.")
    }
}
/** Separate review-only entry point. No picker, permission, file I/O or cloud call is made here. Its caller supplies working launchers. */
@Composable
internal fun CanonicalPlanTransferControls(context:PlanTransferContext?,actions:PlanTransferActions?,modifier:Modifier=Modifier,
    languageTag:String=Locale.getDefault().toLanguageTag(),enabled:Boolean=true){
    if(context==null||actions==null)return
    val w=remember(languageTag){TransferWords(languageTag)}
    val latestContext by rememberUpdatedState(context)
    val latestActions by rememberUpdatedState(actions)
    val latestEnabled by rememberUpdatedState(enabled)
    val scope=rememberCoroutineScope()
    var chooser by remember(context){mutableStateOf<PlanTransferDirection?>(null)}
    var busy by remember {mutableStateOf(false)}
    var message by remember(context){mutableStateOf<String?>(null)}
    val directions=PlanTransferDirection.entries.filter{actions.formats(it,context).isNotEmpty()}
    if(directions.isEmpty())return
    Column(modifier,verticalArrangement=Arrangement.spacedBy(6.dp)){
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            directions.forEach{direction->OutlinedButton(onClick={chooser=direction;message=null},enabled=enabled&&!busy){Text(w.title(direction))}}
        }
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        message?.let{Text(it,style=MaterialTheme.typography.bodyMedium)}
    }
    chooser?.let{direction->
        val formats=actions.formats(direction,context)
        AlertDialog(onDismissRequest={if(!busy)chooser=null},title={Text(w.title(direction))},text={
            Column(verticalArrangement=Arrangement.spacedBy(10.dp)){
                formats.forEach{format->OutlinedButton(modifier=Modifier.fillMaxWidth(),enabled=enabled&&!busy,onClick={
                    if(!latestEnabled||busy)return@OutlinedButton
                    chooser=null;busy=true;message=null
                    val request=PlanTransferRequest(context,direction,format)
                    scope.launch{
                        try{message=w.result(launchPlanTransfer(request,latestContext,latestActions))}
                        catch(c:CancellationException){throw c}catch(_:Exception){message=w.result(PlanTransferLaunchResult.FAILED)}finally{busy=false}
                    }
                }){Column(Modifier.fillMaxWidth()){
                    Text(w.title(format),style=MaterialTheme.typography.titleSmall)
                    Text(w.description(format),style=MaterialTheme.typography.bodySmall)
                }}}
            }
        },confirmButton={},dismissButton={TextButton(onClick={chooser=null},enabled=!busy){Text(w.t("Cancel","ביטול","Cancelar"))}})
    }
}
