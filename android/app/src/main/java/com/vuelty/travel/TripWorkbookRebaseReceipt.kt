package com.vuelty.travel

import androidx.room.Entity
import androidx.room.ForeignKey
import org.json.JSONArray

/** Local audit belongs to one neutral Room incarnation, never to a provider or recycled trip UID.
 * No remote write intent, account credential or permission is created by either table. */
@Entity(tableName="trip_workbook_rebase_receipt", primaryKeys=["generation","sourceRevision"],
    foreignKeys=[ForeignKey(entity=TripLocalIncarnation::class,parentColumns=["generation"],
        childColumns=["generation"],onDelete=ForeignKey.CASCADE)])
internal data class TripWorkbookRebaseReceipt(
    val generation:Long,val sourceRevision:Long,val tripId:String,
    val canonicalBefore:String,val journalBefore:String,val priorVersion:String,val freshVersion:String,
    val approvalKey:String,val priorCanonicalKey:String,val oldHistoryDigest:String,
    val incomingPayloadHash:String,val mergedPayloadHash:String,val archivedRows:Int
)

@Entity(tableName="trip_workbook_rebase_archive",primaryKeys=["generation","sourceRevision","kind","ordinal"],
    foreignKeys=[ForeignKey(entity=TripWorkbookRebaseReceipt::class,parentColumns=["generation","sourceRevision"],
        childColumns=["generation","sourceRevision"],onDelete=ForeignKey.CASCADE)])
internal data class TripWorkbookRebaseArchive(
    val generation:Long,val sourceRevision:Long,val kind:String,val ordinal:Int,
    val section:String?,val rowUid:String?,val operationRevision:Long?,
    val cells:String,val projection:String?,val legacyAnchorHash:String?
)

internal enum class TripWorkbookRebaseResult { REBASED_LOCAL_PENDING_REMOTE, STALE, BLOCKED, CANCELED }

internal object TripWorkbookRebaseEvidence {
    // Bounded append-only history: no automatic pruning, even when the ceiling is reached.
    const val MAX_RECEIPTS=16
    const val MAX_ARCHIVE_ROWS=3000
    const val MAX_ARCHIVE_BYTES=32_000_000L
    private fun json(vararg fields:Any?)=JSONArray().also{a->fields.forEach{a.put(it?.toString()?:org.json.JSONObject.NULL)}}.toString()
    fun canonical(c:TripSyncCanonicalState)=json(c.tripId,c.selectedFileId,c.format,c.selectionNonce,c.sourceReviewKey,
        c.localCommitKey,c.sourceRevision,c.committedRevision,c.anchorHash,c.payloadHash,c.projectionHash,
        c.metadataFingerprint,c.remoteVersion,c.needsRemoteWrite,c.state)
    fun journal(j:TripSyncJournalRow)=json(j.tripId,j.selectedFileId,j.format,j.selectionNonce,j.reviewKey,j.anchorHash,
        j.sourceRevision,j.reservedRevision,j.remoteVersion,j.localFingerprint,j.remoteFingerprint,j.baseFingerprint,
        j.mergedFingerprint,j.payloadHash,j.needsLocalWrite,j.needsRemoteWrite,j.state,j.priorCanonicalKey,j.canonicalLocalPayloadHash)
    fun historyDigest(rows:List<TripChecklistOperationRow>)=TripSyncPersistence.digest(rows.flatMap{
        listOf(it.tripId,it.revision.toString(),it.payload)
    })
    fun rows(generation:Long,revision:Long,canonical:List<TripSyncCanonicalRow>,
        draft:List<TripSyncDraftRow>,history:List<TripChecklistOperationRow>):List<TripWorkbookRebaseArchive> = buildList {
        canonical.forEachIndexed{i,row->add(TripWorkbookRebaseArchive(generation,revision,"CANONICAL",i,
            row.section,row.rowUid,null,row.cells,row.projection,row.legacyAnchorHash))}
        draft.forEachIndexed{i,row->add(TripWorkbookRebaseArchive(generation,revision,"DRAFT",i,
            row.section,row.rowUid,null,row.cells,null,null))}
        history.forEachIndexed{i,row->add(TripWorkbookRebaseArchive(generation,revision,"OPERATION",i,
            null,null,row.revision,row.payload,null,null))}
    }
    fun bytes(rows:List<TripWorkbookRebaseArchive>)=rows.sumOf{r->
        listOfNotNull(r.section,r.rowUid,r.cells,r.projection,r.legacyAnchorHash).sumOf{
            it.toByteArray(Charsets.UTF_8).size.toLong()
        }
    }
}
