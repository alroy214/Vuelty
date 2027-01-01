package com.vuelty.travel

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

/** Explicit Android document picker. Drive DocumentsProvider may supply an XLSX/CSV blob,
 * but this is not account linking, native Sheets, durable URI permission or remote live sync.
 * A screen must call the launchers in response to a deliberate user action. */
internal enum class TripDocumentFormat(val mime:String,val extension:String) {
    XLSX("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet","xlsx"),
    CSV("text/csv","csv");
    fun accepts(mime:String?):Boolean = mime==this.mime ||
        (this==CSV && mime=="application/csv")
}
internal class TripDocumentPickers(val open:()->Unit,val create:(TripDocumentFormat,String)->Unit)
internal class TripPickedSource internal constructor(internal val uri:Uri)
internal class TripCreatedDestination internal constructor(internal val uri:Uri,val format:TripDocumentFormat) {
    private var consumed=false
    @Synchronized internal fun consume():Boolean {
        if(consumed)return false
        consumed=true;return true
    }
}

@Composable
internal fun rememberTripDocumentPickers(onSource:(TripPickedSource?)->Unit,
    onDestination:(TripCreatedDestination?)->Unit):TripDocumentPickers {
    val open=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){
        onSource(it?.let(::TripPickedSource))
    }
    val createXlsx=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(TripDocumentFormat.XLSX.mime)){
        onDestination(it?.let { uri -> TripCreatedDestination(uri,TripDocumentFormat.XLSX) })
    }
    val createCsv=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(TripDocumentFormat.CSV.mime)){
        onDestination(it?.let { uri -> TripCreatedDestination(uri,TripDocumentFormat.CSV) })
    }
    return TripDocumentPickers(
        {open.launch(arrayOf(TripDocumentFormat.XLSX.mime,TripDocumentFormat.CSV.mime,"application/csv"))},
        {format,title ->
            // Do not leak the trip title by default; caller supplies a visible proposed filename.
            require(title.matches(Regex("[A-Za-z0-9][A-Za-z0-9_. -]{0,100}"))&&!title.contains(".."))
            val name=if(title.endsWith("."+format.extension,ignoreCase=true))title else title+"."+format.extension
            if(format==TripDocumentFormat.XLSX)createXlsx.launch(name) else createCsv.launch(name)
        })
}

/** ContentResolver only; no broad storage permission, directory traversal, persisted grant,
 * account ID, token, upload API, auto-export, or logging of private URIs. Call from a background thread. */
internal interface TripSafDocumentAccess {
    fun read(picked:TripPickedSource):TripSafDocuments.Source
    fun unchanged(source:TripSafDocuments.Source):Boolean
    fun exportNew(source:TripSafDocuments.Source,destination:TripCreatedDestination,payload:ByteArray):TripSafBytes.Result
    /** Explicit new-file choice with no selected source document. Existing adapters fail closed. */
    fun exportFresh(destination:TripCreatedDestination,payload:ByteArray,stillCurrent:()->Boolean):TripSafBytes.Result =
        TripSafBytes.Result.INVALID
}

internal class TripSafDocuments(private val context:Context,private val resolver:ContentResolver=context.contentResolver):TripSafDocumentAccess {
    private fun documentId(uri:Uri):String {
        require(uri.scheme==ContentResolver.SCHEME_CONTENT&& !uri.authority.isNullOrBlank()&&
            DocumentsContract.isDocumentUri(context,uri)&&!DocumentsContract.isTreeUri(uri))
        val id=DocumentsContract.getDocumentId(uri)
        require(id.isNotBlank()&&id.length<=4096)
        return "saf-"+TripSafBytes.hash((uri.authority+"\u0000"+id).toByteArray(Charsets.UTF_8))
    }
    private fun format(uri:Uri):TripDocumentFormat {
        documentId(uri)
        return TripDocumentFormat.entries.singleOrNull { it.accepts(resolver.getType(uri)) }
            ?: throw IOException("UNSUPPORTED_DOCUMENT_TYPE")
    }
    private class ResolverAccess(private val resolver:ContentResolver):TripSafBytes.Access {
        override fun version(document:String):String {
            val uri=Uri.parse(document)
            val size=DocumentsContract.Document.COLUMN_SIZE
            val modified=DocumentsContract.Document.COLUMN_LAST_MODIFIED
            val type=DocumentsContract.Document.COLUMN_MIME_TYPE
            return resolver.query(uri,arrayOf(size,modified,type),null,null,null)?.use { cursor ->
                if(!cursor.moveToFirst())throw IOException("DOCUMENT_UNAVAILABLE")
                fun value(name:String):String?=cursor.getColumnIndex(name).takeIf { it>=0 && !cursor.isNull(it) }
                    ?.let(cursor::getString)
                val length=value(size)?.toLongOrNull()
                if(length!=null&&(length<0||length>TripSafBytes.MAX_BYTES))throw IOException("DOCUMENT_LIMIT")
                TripSafBytes.hash(listOf(value(size),value(modified),value(type)).joinToString("\u0000"){
                    it ?: "unknown"
                }.toByteArray(Charsets.UTF_8))
            }?:throw IOException("DOCUMENT_UNAVAILABLE")
        }
        override fun read(document:String):InputStream=resolver.openInputStream(Uri.parse(document))
            ?:throw IOException("DOCUMENT_UNAVAILABLE")
        override fun writeNew(document:String):OutputStream=resolver.openOutputStream(Uri.parse(document),"w")
            ?:throw IOException("DESTINATION_UNAVAILABLE")
    }
    private val access=ResolverAccess(resolver)
    internal class Source internal constructor(internal val uri:Uri,val selectedFileId:String,
        val format:TripDocumentFormat,internal val snapshot:TripSafBytes.Snapshot,val selectionNonce:String) {
        val sourceVersion:String get()=snapshot.version+":"+snapshot.sha256
        val contentSha256:String get()=snapshot.sha256
        fun bytes():ByteArray=snapshot.bytes()
    }
    override fun read(picked:TripPickedSource):Source {
        val uri=picked.uri
        val kind=format(uri)
        val snap=TripSafBytes.capture(access,uri.toString())
        require(snap.bytes().isNotEmpty()&&format(uri)==kind)
        return Source(uri,documentId(uri),kind,snap,UUID.randomUUID().toString())
    }
    override fun unchanged(source:Source):Boolean = try {
        source.selectedFileId==documentId(source.uri)&&source.format==format(source.uri)&&
            source.snapshot.matches(TripSafBytes.capture(access,source.uri.toString()))
    }catch(_:Exception){false}

    override fun exportFresh(destination:TripCreatedDestination,payload:ByteArray,
        stillCurrent:()->Boolean):TripSafBytes.Result {
        if(!destination.consume())return TripSafBytes.Result.INVALID
        return try {
            if(format(destination.uri)!=destination.format)return TripSafBytes.Result.STALE
            val doc=TripSafBytes.capture(access,destination.uri.toString())
            TripSafBytes.exportFresh(access,doc,payload){stillCurrent()}
        }catch(_:Exception){TripSafBytes.Result.STALE}
    }

    /** Write only a freshly created, explicitly picked empty distinct file, never selected original.
     * A provider can change between operations: no same-file CAS is claimed and write ambiguity is
     * terminal, not an invitation to retry or delete. */
    override fun exportNew(source:Source,destination:TripCreatedDestination,payload:ByteArray):TripSafBytes.Result {
        if(!destination.consume())return TripSafBytes.Result.INVALID
        return try {
            if(!unchanged(source)||source.selectedFileId==documentId(destination.uri)||
                format(destination.uri)!=destination.format)return TripSafBytes.Result.STALE
            val newDoc=TripSafBytes.capture(access,destination.uri.toString())
            TripSafBytes.exportNew(access,source.snapshot,newDoc,payload)
        }catch(_:Exception){TripSafBytes.Result.STALE}
    }
}

/** Exact reviewed local container codec boundary. XLSX and CSV adapters register separately;
 * no CSV parsing/schema guess, no pretending a native Google Sheet is a file export. */
internal interface TripLocalDocumentCodec {
    val fileFormat:TripDocumentFormat
    val bindingFormat:TripSyncIntegration.Format
    fun decodeUnbound(bytes:ByteArray):TripSyncIntegration.Workbook? = null
    fun decode(binding:TripSyncIntegration.Binding,observedVersion:String,bytes:ByteArray):TripSyncIntegration.Workbook
    fun encodeFromTemplate(binding:TripSyncIntegration.Binding,observedVersion:String,source:ByteArray,
        replacement:TripSyncIntegration.Workbook):ByteArray
}

/** Real repository bridge: Stage and local commit are distinct, explicit reviewed operations.
 * A first import requires a matching empty trip or a genuinely reviewed local/base projection; caller cannot present legacy
 * rows as a fabricated baseline. Existing canonical continuation is obtained from repository.
 * New export is a separate user confirmation + CreateDocument choice, never an import side effect. */
internal class TripSafImportExport(private val documents:TripSafDocumentAccess,private val repo:TripRepository,
    codecs:List<TripLocalDocumentCodec>) {
    private val codecs=codecs.associateBy(TripLocalDocumentCodec::fileFormat).also { require(it.size==codecs.size) }
    internal class ImportReview internal constructor(val source:TripSafDocuments.Source,
        val draft:TripSyncDraftReview,internal val anchor:TripSyncAnchor,internal val binding:TripSyncIntegration.Binding,
        internal val base:TripSyncIntegration.Base,internal val local:TripSyncIntegration.Local,
        internal val remote:TripSyncIntegration.Remote)
    internal class NewImport internal constructor(val source:TripSafDocuments.Source,val review:NewTripImportReview)
    internal class ExportReview internal constructor(val source:TripSafDocuments.Source,
        val tripId:String,val expectedRevision:Long,val expectedPayloadHash:String,
        val approvalKey:String,internal val bytes:ByteArray,internal val contentSha256:String)

    private fun binding(source:TripSafDocuments.Source,tripId:String,codec:TripLocalDocumentCodec,nonce:String=source.selectionNonce)=
        TripSyncIntegration.Binding(tripId,source.selectedFileId,codec.bindingFormat,nonce)

    /** No preexisting placeholder trip and no write during document inspection. */
    fun prepareNewImport(source:TripSafDocuments.Source):NewImport? {
        if(!documents.unchanged(source))return null
        val codec=codecs[source.format]?:return null
        val bytes=source.bytes()
        val discovered=codec.decodeUnbound(bytes)?:return null
        val bound=binding(source,discovered.core.trip.tripUid,codec)
        val remote=TripSyncIntegration.Remote(bound.selectedFileId,bound.format,source.sourceVersion,
            codec.decode(bound,source.sourceVersion,bytes))
        if(remote.workbook!=discovered)return null
        return repo.prepareNewTripImport(bound,remote)?.let { NewImport(source,it) }
    }

    /** Explicitly confirm the displayed preview, including pending/nonprojected rows. */
    fun commitReviewedNewImport(selection:NewImport,approvalKey:String):TripSyncCanonicalResult {
        if(approvalKey!=selection.review.approvalKey || !documents.unchanged(selection.source))
            return TripSyncCanonicalResult.STALE
        val fresh=prepareNewImport(selection.source)?.review ?: return TripSyncCanonicalResult.STALE
        if(fresh.approvalKey!=approvalKey)return TripSyncCanonicalResult.STALE
        return repo.commitReviewedNewTripImport(fresh.binding,fresh.remote,approvalKey)
    }

    /** An actual reviewed canonical continuation, not a guessed representation of legacy rows.
     * Initial empty-trip import is distinct; nonempty legacy conversion waits for its own review UI. */
    fun prepareExistingImport(source:TripSafDocuments.Source,tripId:String):ImportReview? {
        if(!documents.unchanged(source))return null
        val codec=codecs[source.format]?:return null
        val context=repo.canonicalContinuation(tripId)?:return null
        val anchor=repo.syncAnchor(tripId)?:return null
        val current=repo.canonicalSync(tripId) as? TripSyncCanonicalRead.Current ?:return null
        val state=current.state
        if(state.selectedFileId!=source.selectedFileId||state.format!=codec.bindingFormat.name)return null
        val bound=binding(source,tripId,codec,state.selectionNonce)
        val remote=TripSyncIntegration.Remote(bound.selectedFileId,bound.format,source.sourceVersion,
            codec.decode(bound,source.sourceVersion,source.bytes()))
        val base=TripSyncIntegration.Base(bound,context.base)
        val local=TripSyncIntegration.Local(anchor.trip.revision,context.local)
        val draft=repo.prepareSyncDraftReview(anchor,bound,base,local,remote)?:return null
        return ImportReview(source,draft,anchor,bound,base,local,remote)
    }

    /** Initial import is available for a real, empty local trip with matching visible identity.
     * Existing data needs explicit legacy conversion; no synthetic event/stay baseline is accepted. */
    fun prepareEmptyTripImport(source:TripSafDocuments.Source,tripId:String):ImportReview? {
        if(!documents.unchanged(source))return null
        val codec=codecs[source.format]?:return null
        val anchor=repo.syncAnchor(tripId)?:return null
        if(anchor.trip.demo||anchor.events.isNotEmpty()||anchor.stays.isNotEmpty()||
            repo.canonicalSync(tripId) !is TripSyncCanonicalRead.LegacyUnresolved)return null
        val bound=binding(source,tripId,codec)
        val book=codec.decode(bound,source.sourceVersion,source.bytes())
        val t=book.core.trip; val actual=anchor.trip
        if(t.tripUid!=actual.id||t.title!=actual.title||t.destination!=actual.destinations||
            t.startDate.toString()!=actual.start||t.endDate.toString()!=actual.end||
            t.travelerCount!=actual.travelers||t.currency!=actual.currency||
            t.budgetAmount?.toPlainString().orEmpty()!=actual.budget||t.selectedScenario!="ALL")return null
        val empty=TripSyncIntegration.Workbook(DriveSyncSnapshot(t,emptyList()),
            TripSyncExtras.Snapshot(t.tripUid,t.startDate,t.endDate,emptyList(),emptyList(),emptyList()))
        val base=TripSyncIntegration.Base(bound,empty)
        val local=TripSyncIntegration.Local(actual.revision,empty)
        val remote=TripSyncIntegration.Remote(bound.selectedFileId,bound.format,source.sourceVersion,book)
        val draft=repo.prepareSyncDraftReview(anchor,bound,base,local,remote)?:return null
        return ImportReview(source,draft,anchor,bound,base,local,remote)
    }

    fun stageReviewedImport(review:ImportReview,approvalKey:String):TripSyncDraftResult {
        if(approvalKey!=review.draft.approvalKey||!documents.unchanged(review.source))
            return TripSyncDraftResult.STALE
        return repo.stageReviewedSyncDraft(review.anchor,review.binding,review.base,review.local,review.remote,approvalKey)
    }
    fun prepareLocalCommit(tripId:String):TripSyncCanonicalReview=repo.prepareCanonicalSync(tripId)
    fun commitReviewedImport(review:ImportReview,localApprovalKey:String):TripSyncCanonicalResult {
        if(!documents.unchanged(review.source))return TripSyncCanonicalResult.STALE
        val actual=repo.prepareCanonicalSync(review.binding.tripUid) as? TripSyncCanonicalReview.Ready
            ?:return TripSyncCanonicalResult.BLOCKED
        if(actual.approvalKey!=localApprovalKey||actual.journal.reviewKey!=review.draft.approvalKey)
            return TripSyncCanonicalResult.INVALID
        return repo.commitReviewedCanonicalSync(review.binding.tripUid,localApprovalKey)
    }

    /** Local-only selected-document lodging review. The future UI must display the exact
     * additions and unchanged native fields, and explain BLOCKED reasons, before confirmation. */
    internal class NativeLodgingImport internal constructor(val source:TripSafDocuments.Source,
        val review:TripNativeLodgingTransfer.ImportReview)
    internal sealed interface NativeLodgingExport {
        data class Blocked(val reason:TripNativeLodgingTransfer.Block):NativeLodgingExport
        class Ready internal constructor(val source:TripSafDocuments.Source,
            val review:TripNativeLodgingTransfer.ExportReview,val approvalKey:String,
            internal val bytes:ByteArray,internal val contentSha256:String):NativeLodgingExport
    }

    private fun nativeLodgingSource(source:TripSafDocuments.Source,tripId:String,codec:TripLocalDocumentCodec)=
        TripNativeLodgingTransfer.Source(binding(source,tripId,codec),source.sourceVersion,source.contentSha256)

    fun prepareNativeLodgingImport(source:TripSafDocuments.Source,tripId:String):NativeLodgingImport? {
        if(!documents.unchanged(source))return null
        val codec=codecs[source.format]?:return null
        val exact=nativeLodgingSource(source,tripId,codec)
        return nativeLodgingDocumentOrNull {
            val book=codec.decode(exact.binding,exact.version,source.bytes())
            NativeLodgingImport(source,repo.prepareNativeLodgingImport(tripId,exact,book))
        }
    }

    fun commitReviewedNativeLodgingImport(selection:NativeLodgingImport,approvalKey:String):TripNativeLodgingTransfer.Result {
        val prior=selection.review as? TripNativeLodgingTransfer.ImportReview.Ready
            ?:return TripNativeLodgingTransfer.Result.BLOCKED
        if(prior.approvalKey!=approvalKey||!documents.unchanged(selection.source))
            return TripNativeLodgingTransfer.Result.STALE
        val codec=codecs[selection.source.format]?:return TripNativeLodgingTransfer.Result.INVALID
        val exact=nativeLodgingSource(selection.source,prior.tripId,codec)
        if(exact!=prior.source)return TripNativeLodgingTransfer.Result.STALE
        return nativeLodgingDocumentOrNull {
            val book=codec.decode(exact.binding,exact.version,selection.source.bytes())
            repo.commitReviewedNativeLodgingImport(prior.tripId,exact,book,approvalKey)
        }?:TripNativeLodgingTransfer.Result.BLOCKED
    }

    /** Read real native stays and encode a separate copy, never the source. XLSX shape migration
     * is intentionally still refused by the existing literal template codec. */
    fun prepareNativeLodgingExportCopy(source:TripSafDocuments.Source,tripId:String):NativeLodgingExport? {
        if(!documents.unchanged(source))return null
        val codec=codecs[source.format]?:return null
        val exact=nativeLodgingSource(source,tripId,codec)
        return nativeLodgingDocumentOrNull {
            val book=codec.decode(exact.binding,exact.version,source.bytes())
            val decision=repo.prepareNativeLodgingExport(tripId,exact,book)
            val review=when(decision){
                is TripNativeLodgingTransfer.ExportDecision.Blocked->return NativeLodgingExport.Blocked(decision.reason)
                is TripNativeLodgingTransfer.ExportReview->decision
            }
            val bytes=codec.encodeFromTemplate(exact.binding,exact.version,source.bytes(),review.workbook)
            val sha=TripSafBytes.hash(bytes)
            val key=TripSyncPersistence.digest(listOf("native-stay-copy-bytes/1",review.approvalKey,sha))
            NativeLodgingExport.Ready(source,review,key,bytes.clone(),sha)
        }
    }
    fun exportReviewedNativeLodgingCopy(selection:NativeLodgingExport.Ready,approvalKey:String,
        destination:TripCreatedDestination):TripSafBytes.Result {
        if(approvalKey!=selection.approvalKey||destination.format!=selection.source.format||
            TripSafBytes.hash(selection.bytes)!=selection.contentSha256)return TripSafBytes.Result.INVALID
        val fresh=prepareNativeLodgingExportCopy(selection.source,selection.review.tripId) as? NativeLodgingExport.Ready
            ?:return TripSafBytes.Result.STALE
        if(fresh.review!=selection.review||fresh.approvalKey!=approvalKey||
            !fresh.bytes.contentEquals(selection.bytes))return TripSafBytes.Result.STALE
        return documents.exportNew(selection.source,destination,selection.bytes)
    }

    /** Preserve all non-owned workbook content through the reviewed codec. Output a separate copy.
     * Never use an old canonical snapshot after local edits. */
    fun prepareExportCopy(source:TripSafDocuments.Source,tripId:String):ExportReview? {
        if(!documents.unchanged(source))return null
        val codec=codecs[source.format]?:return null
        val current=repo.canonicalSync(tripId) as? TripSyncCanonicalRead.Current ?:return null
        val state=current.state
        val bound=binding(source,tripId,codec,state.selectionNonce)
        if(state.selectedFileId!=bound.selectedFileId||state.format!=bound.format.name)return null
        val bytes=codec.encodeFromTemplate(bound,source.sourceVersion,source.bytes(),current.workbook)
        val sha=TripSafBytes.hash(bytes)
        val key=TripSyncPersistence.digest(listOf("saf-export-copy/1",source.selectedFileId,source.selectionNonce,
            source.sourceVersion,tripId,state.committedRevision.toString(),state.payloadHash,sha))
        return ExportReview(source,tripId,state.committedRevision,state.payloadHash,key,bytes.clone(),sha)
    }
    fun exportReviewedCopy(review:ExportReview,approvalKey:String,destination:TripCreatedDestination):TripSafBytes.Result {
        if(approvalKey!=review.approvalKey||review.source.format!=destination.format||
            TripSafBytes.hash(review.bytes)!=review.contentSha256)return TripSafBytes.Result.INVALID
        val current=repo.canonicalSync(review.tripId) as? TripSyncCanonicalRead.Current ?:return TripSafBytes.Result.STALE
        if(current.state.committedRevision!=review.expectedRevision||current.state.payloadHash!=review.expectedPayloadHash||
            !documents.unchanged(review.source))return TripSafBytes.Result.STALE
        return documents.exportNew(review.source,destination,review.bytes)
    }
}
