package com.vuelty.travel

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import org.json.JSONArray

/**
 * Durable, trip-scoped review journal. A draft is intentionally not a live calendar mutation
 * or a remotely executable outbox. No OAuth credentials are stored here.
 */
@Entity(tableName = "trip_sync_journal", foreignKeys = [ForeignKey(entity=TripRow::class,
    parentColumns=["id"],childColumns=["tripId"],onDelete=ForeignKey.CASCADE)])
internal data class TripSyncJournalRow(
    @PrimaryKey val tripId: String, val selectedFileId: String, val format: String,
    val selectionNonce: String, val reviewKey: String, val anchorHash: String,
    val sourceRevision: Long, val reservedRevision: Long, val remoteVersion: String,
    val localFingerprint: String, val remoteFingerprint: String, val baseFingerprint: String,
    val mergedFingerprint: String, val payloadHash: String,
    val needsLocalWrite: Boolean, val needsRemoteWrite: Boolean, val state: String,
    val priorCanonicalKey: String? = null, val canonicalLocalPayloadHash: String? = null
)

@Entity(tableName="trip_sync_draft_rows",primaryKeys=["tripId","section","rowUid"],
    foreignKeys=[ForeignKey(entity=TripSyncJournalRow::class,parentColumns=["tripId"],
        childColumns=["tripId"],onDelete=ForeignKey.CASCADE)])
internal data class TripSyncDraftRow(val tripId: String, val section: String, val rowUid: String, val cells: String)

internal data class TripSyncAnchor(val trip: TripRow, val events: List<EventRow>, val stays: List<StayRow>,
    val metadataFingerprint: String)
internal data class TripSyncDraftReview internal constructor(val originalAnchorHash: String,
    val originalRevision: Long, val localProjectionFingerprint: String,
    val proposal: TripSyncIntegration.Proposal, val approvalKey: String,
    val priorCanonicalKey: String? = null,val canonicalLocalPayloadHash: String? = null)
internal data class TripSyncStoredDraft(val journal: TripSyncJournalRow,val rows: List<TripSyncDraftRow>)
internal enum class TripSyncDraftResult { STAGED, ALREADY_STAGED, STALE, CONFLICT, INVALID }
internal sealed interface TripSyncDraftRead {
    data object Absent : TripSyncDraftRead
    data object Stale : TripSyncDraftRead
    data object Invalid : TripSyncDraftRead
    data class Waiting(val journal: TripSyncJournalRow,val workbook: TripSyncIntegration.Workbook) : TripSyncDraftRead
}

internal object TripSyncPersistence {
    const val WAITING = "WAITING_LOCAL_PROJECTION_AND_TRANSPORT"
    private val key = Regex("[a-z0-9]{64}")
    private const val MAX_ROW_BYTES=100_000
    // JSON escaping can expand safe literal cell payloads. Store rows individually to avoid
    // CursorWindow single-row limits; impose an additional total serialized-size ceiling.
    private const val MAX_PAYLOAD_BYTES=8_000_000L

    fun digest(values: Iterable<String?>): String {
        val d=MessageDigest.getInstance("SHA-256")
        for (value in values) {
            if(value==null) { d.update(0.toByte()); continue }
            d.update(1.toByte())
            val bytes=value.toByteArray(StandardCharsets.UTF_8)
            d.update(byteArrayOf((bytes.size ushr 24).toByte(),(bytes.size ushr 16).toByte(),
                (bytes.size ushr 8).toByte(),bytes.size.toByte()))
            d.update(bytes)
        }
        return d.digest().joinToString("") { "%02x".format(java.util.Locale.ROOT,it.toInt() and 255) }
    }

    /** Include all persisted calendar and stay fields; stay changes may not advance trip revision. */
    fun anchorHash(anchor: TripSyncAnchor): String = digest(buildList {
        val t=anchor.trip
        addAll(listOf("TRIP",t.id,t.title,t.destinations,t.start,t.end,t.travelers.toString(),t.budget,
            t.currency,t.interests,t.pace,t.demo.toString()))
        anchor.events.sortedBy(EventRow::id).forEach { e -> addAll(listOf("EVENT",e.tripId,e.id,e.title,e.date,
            e.start,e.end,e.category,e.location,e.notes,e.locked.toString(),e.travelTiming)) }
        anchor.stays.sortedBy(StayRow::id).forEach { s -> addAll(listOf("STAY",s.tripId,s.id,s.name,
            s.checkIn,s.checkOut,s.address,s.reference)) }
        add("ROOM_METADATA"); add(anchor.metadataFingerprint)
    })

    /** Metadata is read in the same Room transaction. Only its digest leaves the DAO.
     * Conservatively includes unknown metadata so a newly introduced source cannot silently
     * evade the review gate. External stores are not captured, hence the draft remains WAITING. */
    fun metadataFingerprint(rows: List<MetaRow>): String = digest(rows.sortedBy(MetaRow::key)
        .flatMap { listOf(it.key,it.value) })

    private fun approvalKey(anchorHash: String, revision: Long, proposal: TripSyncIntegration.Proposal,
        priorCanonicalKey: String?, canonicalLocalPayloadHash: String?): String =
        digest(listOf("vuelty-sync-anchor-review/2",anchorHash,revision.toString(),proposal.localFingerprint,
            proposal.reviewKey,priorCanonicalKey,canonicalLocalPayloadHash))

    fun review(anchor: TripSyncAnchor, binding: TripSyncIntegration.Binding,
        base: TripSyncIntegration.Base, local: TripSyncIntegration.Local,
        remote: TripSyncIntegration.Remote,priorCanonicalKey: String? = null,
        canonicalLocalPayloadHash: String? = null): TripSyncDraftReview? {
        if((priorCanonicalKey==null)!=(canonicalLocalPayloadHash==null))return null
        if(anchor.trip.demo || anchor.trip.revision!=local.tripRevision || anchor.trip.id!=binding.tripUid) return null
        val result=TripSyncIntegration.review(binding,anchor.trip.revision,base,local,remote)
        val proposal=(result as? TripSyncIntegration.Review.Required)?.proposal ?: return null
        val hash=anchorHash(anchor)
        return TripSyncDraftReview(hash,anchor.trip.revision,proposal.localFingerprint,proposal,
            approvalKey(hash,anchor.trip.revision,proposal,priorCanonicalKey,canonicalLocalPayloadHash),
            priorCanonicalKey,canonicalLocalPayloadHash)
    }

    /** An exact absent-trip synthetic anchor is constructed only by the DAO's new-trip transaction.
     * Empty canonical books require a distinct initial-creation approval, not an ordinary sync edit. */
    fun reviewNewEmpty(anchor:TripSyncAnchor,binding:TripSyncIntegration.Binding,
        remote:TripSyncIntegration.Remote):TripSyncDraftReview? {
        if(anchor.trip.demo||anchor.trip.revision!=0L||anchor.trip.id!=binding.tripUid||
            anchor.events.isNotEmpty()||anchor.stays.isNotEmpty())return null
        val proposal=TripSyncIntegration.reviewNewEmpty(binding,remote)?:return null
        val hash=anchorHash(anchor)
        return TripSyncDraftReview(hash,0,proposal.localFingerprint,proposal,
            approvalKey(hash,0,proposal,null,null))
    }

    fun encode(workbook: TripSyncIntegration.Workbook): List<TripSyncDraftRow> {
        DriveTripSyncSchema.validate(workbook.core)
        val extras=TripSyncExtras.validate(workbook.extras)
        val trip=workbook.core.trip
        require(extras.tripUid == trip.tripUid && extras.first == trip.startDate && extras.last == trip.endDate)
        fun row(section: String,uid: String,cells: List<String>): TripSyncDraftRow {
            val json=JSONArray().also { a -> cells.forEach { a.put(it) } }.toString()
            return TripSyncDraftRow(trip.tripUid,section,uid,json)
        }
        val rows=buildList {
            add(row("TRIP",trip.tripUid,DriveTripSyncSchema.encodeTrip(trip)))
            workbook.core.events.forEach { add(row("EVENT",it.eventUid,DriveTripSyncSchema.encodeEvent(it))) }
            TripSyncExtras.Kind.entries.forEach { kind ->
                extras.rows(kind).forEach { add(row(kind.name,it.uid,TripSyncExtras.encode(it))) }
            }
        }.sortedWith(compareBy(TripSyncDraftRow::section,TripSyncDraftRow::rowUid))
        validateBounds(rows)
        return rows
    }

    private fun validateBounds(rows: List<TripSyncDraftRow>) {
        require(rows.size in 1..501 && rows.map { it.section to it.rowUid }.distinct().size == rows.size)
        val sizes=rows.map { it.cells.toByteArray(StandardCharsets.UTF_8).size }
        require(sizes.all { it <= MAX_ROW_BYTES } && sizes.sumOf { it.toLong() } <= MAX_PAYLOAD_BYTES)
    }

    fun payloadHash(rows: List<TripSyncDraftRow>): String {
        validateBounds(rows)
        return digest(rows.sortedWith(compareBy(TripSyncDraftRow::section,TripSyncDraftRow::rowUid))
            .flatMap { listOf(it.tripId,it.section,it.rowUid,it.cells) })
    }

    fun decode(tripId: String, rows: List<TripSyncDraftRow>): TripSyncIntegration.Workbook {
        validateBounds(rows)
        require(rows.all { it.tripId==tripId && it.section in setOf("TRIP","EVENT","STAY","BUDGET","CHECK") })
        fun cells(row: TripSyncDraftRow): List<String> {
            val array=JSONArray(row.cells)
            return List(array.length()) { i -> array.get(i) as? String ?: throw IllegalArgumentException("Invalid cell") }
        }
        val trip=rows.single { it.section=="TRIP" }
        require(trip.rowUid==tripId)
        val events=rows.filter { it.section=="EVENT" }
        val core=DriveTripSyncSchema.decode(DriveTripSyncSchema.tripHeaders,cells(trip),
            DriveTripSyncSchema.eventHeaders,events.map { row ->
                cells(row).also { require(it[2]==row.rowUid) }
            })
        require(core.trip.tripUid==tripId)
        fun extra(kind: TripSyncExtras.Kind)=TripSyncExtras.decode(kind,kind.headers,
            rows.filter { it.section==kind.name }.map { row ->
                cells(row).also { require(it[2]==row.rowUid) }
            })
        val extras=TripSyncExtras.validate(TripSyncExtras.Snapshot(tripId,core.trip.startDate,core.trip.endDate,
            extra(TripSyncExtras.Kind.STAY),extra(TripSyncExtras.Kind.BUDGET),extra(TripSyncExtras.Kind.CHECK)))
        return TripSyncIntegration.Workbook(core,extras)
    }

    fun prepare(anchor: TripSyncAnchor, reviewed: TripSyncDraftReview): TripSyncStoredDraft {
        val proposal=reviewed.proposal
        require(reviewed.originalAnchorHash==anchorHash(anchor) && reviewed.originalRevision==anchor.trip.revision &&
            reviewed.localProjectionFingerprint==proposal.localFingerprint &&
            reviewed.approvalKey==approvalKey(reviewed.originalAnchorHash,reviewed.originalRevision,proposal,
                reviewed.priorCanonicalKey,reviewed.canonicalLocalPayloadHash))
        require(!anchor.trip.demo && anchor.trip.revision in 0L until Long.MAX_VALUE)
        require(anchor.trip.id==proposal.binding.tripUid && anchor.trip.revision==proposal.localRevision)
        require(listOf(proposal.reviewKey,proposal.localFingerprint,proposal.remoteFingerprint,
            proposal.baseFingerprint,proposal.mergedFingerprint).all { key.matches(it) })
        val rows=encode(proposal.merged)
        require(rows.all { it.tripId==anchor.trip.id })
        val journal=TripSyncJournalRow(anchor.trip.id,proposal.binding.selectedFileId,proposal.binding.format.name,
            proposal.binding.selectionNonce,reviewed.approvalKey,reviewed.originalAnchorHash,anchor.trip.revision,
            anchor.trip.revision+1,proposal.remoteVersion,proposal.localFingerprint,proposal.remoteFingerprint,
            proposal.baseFingerprint,proposal.mergedFingerprint,payloadHash(rows),proposal.needsLocalWrite,
            proposal.needsRemoteWrite,WAITING,reviewed.priorCanonicalKey,reviewed.canonicalLocalPayloadHash)
        return TripSyncStoredDraft(journal,rows)
    }

    fun read(anchor: TripSyncAnchor, stored: TripSyncStoredDraft): TripSyncDraftRead {
        val j=stored.journal
        if(anchor.trip.demo || anchor.trip.id!=j.tripId || anchor.trip.revision!=j.reservedRevision ||
            anchorHash(anchor)!=j.anchorHash) return TripSyncDraftRead.Stale
        return try {
            require(j.state==WAITING && j.sourceRevision in 0L until Long.MAX_VALUE &&
                j.reservedRevision==j.sourceRevision+1)
            require(j.format in TripSyncIntegration.Format.entries.map { it.name })
            require(payloadHash(stored.rows)==j.payloadHash)
            TripSyncDraftRead.Waiting(j,decode(j.tripId,stored.rows))
        } catch (_: Exception) { TripSyncDraftRead.Invalid }
    }
}
