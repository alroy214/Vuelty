package com.vuelty.travel

/** Exact local identity and reviewed, complete persisted workbook. No provider grant is implied. */
internal data class TripFreshWorkbookSnapshot(val tripId:String,val generation:Long,
    val current:TripSyncCanonicalRead.Current,
    val workbook:TripSyncIntegration.Workbook=current.workbook,
    val revision:Long=current.state.committedRevision,val localWorkbookKey:String?=null)

/** This is a new XLSX or CSV copy, not changing an imported template, Room or Google Drive permissions. */
internal class TripFreshWorkbookExport(private val repository:TripRepository,
    private val documents:TripSafDocumentAccess,private val bindings:GoogleTripBindingStore?=null) {
    private fun snapshot(tripId:String):TripFreshWorkbookSnapshot? =
        if(bindings==null)repository.freshWorkbookSnapshot(tripId)
        else bindings.withChecklistBinding<TripFreshWorkbookSnapshot?>(tripId,{null}){binding->
            repository.freshWorkbookSnapshot(tripId,binding)
        }
    internal class Review internal constructor(internal val source:TripFreshWorkbookSnapshot,
        internal val approvalKey:String,val format:TripDocumentFormat,bytes:ByteArray,val contentSha256:String) {
        private val payload=bytes.clone()
        private val used=java.util.concurrent.atomic.AtomicBoolean(false)
        internal fun consume()=used.compareAndSet(false,true)
        internal fun bytes()=payload.clone()
        val tripTitle get()=source.workbook.core.trip.title
        val eventCount get()=source.workbook.core.events.size
        val stayCount get()=source.workbook.extras.stays.size
        val budgetCount get()=source.workbook.extras.budget.size
        val checklistCount get()=source.workbook.extras.checklist.size
        val includesLocalEdits get()=source.localWorkbookKey!=null
    }
    private fun key(source:TripFreshWorkbookSnapshot,format:TripDocumentFormat,sha:String)=TripSyncPersistence.digest(listOf(
        "fresh-workbook-copy/4",format.name,source.tripId,source.generation.toString(),
        source.revision.toString(),source.localWorkbookKey,
        TripSyncCanonical.priorKey(source.current.state),sha))
    fun prepare(tripId:String,format:TripDocumentFormat):Review? {
        val source=snapshot(tripId)?:return null
        val bytes=when(format){
            TripDocumentFormat.XLSX->TripWorkbookXlsx.createFresh(source.workbook)
            TripDocumentFormat.CSV->TripSyncCsv.encode(source.workbook).also { encoded->
                require(TripSyncCsv.encode(TripSyncCsv.decode(encoded)).contentEquals(encoded))
            }
        }
        val sha=TripSafBytes.hash(bytes)
        if(snapshot(tripId)!=source)return null
        return Review(source,key(source,format,sha),format,bytes,sha)
    }
    fun writeReviewed(review:Review,approvalKey:String,destination:TripCreatedDestination):TripSafBytes.Result {
        val bytes=review.bytes()
        if(destination.format!=review.format||approvalKey!=review.approvalKey||
            key(review.source,review.format,TripSafBytes.hash(bytes))!=approvalKey||
            TripSafBytes.hash(bytes)!=review.contentSha256)return TripSafBytes.Result.INVALID
        if(!review.consume())return TripSafBytes.Result.INVALID
        if(snapshot(review.source.tripId)!=review.source)return TripSafBytes.Result.STALE
        return documents.exportFresh(destination,bytes){
            snapshot(review.source.tripId)==review.source
        }
    }
}
