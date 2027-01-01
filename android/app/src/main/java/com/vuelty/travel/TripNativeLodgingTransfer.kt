package com.vuelty.travel

import java.time.LocalDate
import java.io.IOException
import java.util.concurrent.CancellationException

/** Exactly the local SAF document boundary: checked XLSX IO failures and malformed input
 * cannot escape as an apparent success. Cancellation still propagates. */
internal inline fun <T> nativeLodgingDocumentOrNull(block:()->T):T? = try{block()}
    catch(e:CancellationException){throw e}
    catch(_:IOException){null}
    catch(_:RuntimeException){null}

/** Local document copy/review only. Never a linked-workbook merge, Google grant or provider write. */
internal object TripNativeLodgingTransfer {
    data class Source(val binding:TripSyncIntegration.Binding,val version:String,val sha256:String)
    enum class Block { INVALID_DOCUMENT_OR_TRIP, UNSUPPORTED_LODGING, CONFLICT, INCARNATION_REQUIRED, DOCUMENT_ONLY_LODGING }
    sealed interface ImportReview {
        data class Blocked(val reason:Block):ImportReview
        data class Ready(val approvalKey:String,val source:Source,val tripId:String,val revision:Long,
            val additions:List<Stay>,val unchanged:List<Stay>,val origin:TripGoogleForegroundOrigin?):ImportReview {
            val canCommit:Boolean get()=origin!=null&&additions.isNotEmpty()
        }
    }
    enum class Result { COMMITTED, NO_CHANGE, STALE, INVALID, BLOCKED }
    sealed interface ExportDecision {
        data class Blocked(val reason:Block):ExportDecision
    }
    data class ExportReview(val approvalKey:String,val source:Source,val tripId:String,val revision:Long,
        val workbook:TripSyncIntegration.Workbook,val origin:TripGoogleForegroundOrigin?):ExportDecision

    private val metadata=listOf("city","area","scenario","status")
    private fun valid(source:Source,anchor:TripSyncAnchor,book:TripSyncIntegration.Workbook):Boolean {
        val b=source.binding;val t=book.core.trip;val a=anchor.trip
        return !a.demo&&a.revision>=0&&b.tripUid==a.id&&t.tripUid==a.id&&
            b.format in setOf(TripSyncIntegration.Format.CSV,TripSyncIntegration.Format.XLSX)&&
            Regex("[A-Za-z0-9_-]{1,200}").matches(b.selectedFileId)&&
            Regex("[A-Za-z0-9][A-Za-z0-9_.:@-]{0,127}").matches(b.selectionNonce)&&
            source.version.isNotBlank()&&source.version.length<=512&&source.version.none(Char::isISOControl)&&
            Regex("[a-f0-9]{64}").matches(source.sha256)&&t.title==a.title&&t.destination==a.destinations&&
            t.startDate.toString()==a.start&&t.endDate.toString()==a.end&&t.travelerCount==a.travelers&&
            t.currency==a.currency&&t.budgetAmount?.toPlainString().orEmpty()==a.budget&&
            anchor.events.all{it.tripId==a.id}&&anchor.stays.all{it.tripId==a.id}
    }
    private fun model(row:StayRow)=Stay(row.id,row.name,LocalDate.parse(row.checkIn),LocalDate.parse(row.checkOut),
        row.address,row.reference)
    private fun trip(row:TripRow)=Trip(row.id,row.title,row.destinations,LocalDate.parse(row.start),
        LocalDate.parse(row.end),row.travelers,row.budget,row.currency,row.interests,row.pace,row.demo)
    private fun plain(row:TripSyncExtras.Row)=row.nativeLodging!=null&&!row.deleted&&
        metadata.all{row.fields[it].orEmpty().isEmpty()}
    private fun validOrigin(anchor:TripSyncAnchor,origin:TripGoogleForegroundOrigin?)=
        origin==null||origin.tripId==anchor.trip.id&&validTripGoogleForegroundGeneration(origin.generation)
    private fun payload(book:TripSyncIntegration.Workbook)=TripSyncPersistence.payloadHash(TripSyncPersistence.encode(book))
    private fun key(kind:String,source:Source,anchor:TripSyncAnchor,origin:TripGoogleForegroundOrigin?,
        inputHash:String,outputHash:String)=TripSyncPersistence.digest(listOf(kind,source.binding.tripUid,
        source.binding.selectedFileId,source.binding.format.name,source.binding.selectionNonce,source.version,source.sha256,
        anchor.trip.revision.toString(),TripSyncPersistence.anchorHash(anchor),origin?.generation,inputHash,outputHash))

    /** All selected stays are explicit additions/no-ops. Whole selection blocks on a legacy,
     * protected/alternative/tombstoned row or collision; never reinterprets those rows. */
    fun reviewImport(anchor:TripSyncAnchor,origin:TripGoogleForegroundOrigin?,source:Source,
        book:TripSyncIntegration.Workbook):ImportReview {
        fun blocked(reason:Block)=ImportReview.Blocked(reason)
        return try {
            if(!valid(source,anchor,book)||!validOrigin(anchor,origin))return blocked(Block.INVALID_DOCUMENT_OR_TRIP)
            val hash=payload(book)
            val native=anchor.stays.map(::model)
            val fixed=native.associateBy(Stay::id)
            require(fixed.size==native.size)
            val additions=mutableListOf<Stay>();val unchanged=mutableListOf<Stay>()
            for(row in book.extras.stays.sortedBy(TripSyncExtras.Row::uid)){
                if(!plain(row))return blocked(Block.UNSUPPORTED_LODGING)
                val stay=checkNotNull(TripSyncExtras.nativeStay(row))
                val prior=fixed[stay.id]
                if(prior!=null){
                    if(prior!=stay)return blocked(Block.CONFLICT)
                    unchanged+=stay
                }else{
                    if(validateStay(stay,trip(anchor.trip),native+additions)!=null)return blocked(Block.CONFLICT)
                    additions+=stay
                }
            }
            if(additions.isNotEmpty()&&origin==null)return blocked(Block.INCARNATION_REQUIRED)
            if(additions.isNotEmpty()&&anchor.trip.revision==Long.MAX_VALUE)return blocked(Block.CONFLICT)
            ImportReview.Ready(key("native-stay-local-import/1",source,anchor,origin,hash,hash),
                source,anchor.trip.id,anchor.trip.revision,additions.toList(),unchanged.toList(),origin)
        }catch(_:RuntimeException){blocked(Block.INVALID_DOCUMENT_OR_TRIP)}
    }

    /** Project actual Room stays into a *separate copy* of the selected workbook. All other
     * cells are retained. A same-ID workbook row must already carry exactly equal native details;
     * never silently replace/convert a V1 row or manufacture booking metadata. */
    fun reviewExport(anchor:TripSyncAnchor,origin:TripGoogleForegroundOrigin?,source:Source,
        template:TripSyncIntegration.Workbook):ExportDecision {
        fun blocked(reason:Block)=ExportDecision.Blocked(reason)
        return try{
            if(!valid(source,anchor,template)||!validOrigin(anchor,origin))return blocked(Block.INVALID_DOCUMENT_OR_TRIP)
            val input=payload(template)
            val native=anchor.stays.map(::model)
            require(native.map(Stay::id).distinct().size==native.size)
            require(native.all{validateStay(it,trip(anchor.trip),native)==null})
            val rows=template.extras.stays.associateBy(TripSyncExtras.Row::uid).toMutableMap()
            // A V2 document-only lodging is not part of the actual native snapshot. Refuse
            // the whole copy rather than silently retain, drop or relabel that record.
            val nativeIds=native.map(Stay::id).toSet()
            if(rows.values.any{it.nativeLodging!=null&&it.uid !in nativeIds})return blocked(Block.DOCUMENT_ONLY_LODGING)
            for(stay in native.sortedBy(Stay::id)){
                val prior=rows[stay.id]
                if(prior==null)rows[stay.id]=TripSyncExtras.fromNativeStay(anchor.trip.id,stay,anchor.trip.revision)
                else if(!plain(prior)||TripSyncExtras.nativeStay(prior)!=stay)return blocked(Block.CONFLICT)
            }
            val output=template.copy(extras=template.extras.copy(stays=rows.values.sortedBy(TripSyncExtras.Row::uid)))
            val digest=payload(output)
            ExportReview(key("native-stay-local-export-copy/1",source,anchor,origin,input,digest),
                source,anchor.trip.id,anchor.trip.revision,output,origin)
        }catch(_:RuntimeException){blocked(Block.INVALID_DOCUMENT_OR_TRIP)}
    }
}
