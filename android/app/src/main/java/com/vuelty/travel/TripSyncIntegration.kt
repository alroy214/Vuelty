package com.vuelty.travel

import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Inert integration boundary for the reviewed schema planners. No Room, Drive, OAuth, network,
 * file writer, or calendar callback is invoked. All real effects are intentionally absent.
 */
internal object TripSyncIntegration {
    enum class Format { GOOGLE_SHEETS, XLSX, CSV }
    data class Binding(val tripUid: String, val selectedFileId: String, val format: Format,
        val selectionNonce: String)
    data class Workbook(val core: DriveSyncSnapshot, val extras: TripSyncExtras.Snapshot)
    data class Local(val tripRevision: Long, val workbook: Workbook)
    data class Remote(val selectedFileId: String, val format: Format, val versionToken: String, val workbook: Workbook)
    data class Base(val binding: Binding, val workbook: Workbook)

    // Actual application needs to prove these capabilities before a single write intent can be issued.
    // A caller-supplied true value is not evidence; integration must derive them from verified adapters.
    data class Capabilities(val exactFileAuthorization: Boolean = false,
        val losslessRoomProjection: Boolean = false, val transactionalLocalRevision: Boolean = false,
        val conditionalRemoteWrite: Boolean = false, val durableOutbox: Boolean = false,
        val recoverAmbiguousWrite: Boolean = false, val preserveOtherSheets: Boolean = false) {
        fun missing(): Set<String> = buildSet {
            if (!exactFileAuthorization) add("SELECTED_FILE_AUTHORIZATION")
            if (!losslessRoomProjection) add("LOSSLESS_ROOM_PROJECTION")
            if (!transactionalLocalRevision) add("ROOM_TRANSACTION")
            if (!conditionalRemoteWrite) add("REMOTE_COMPARE_AND_WRITE")
            if (!durableOutbox) add("DURABLE_OUTBOX")
            if (!recoverAmbiguousWrite) add("AMBIGUOUS_WRITE_READBACK")
            if (!preserveOtherSheets) add("PRESERVE_OTHER_SHEETS")
        }
    }

    data class Proposal internal constructor(
        val binding: Binding, val localRevision: Long, val localFingerprint: String,
        val remoteVersion: String, val remoteFingerprint: String, val baseFingerprint: String,
        val merged: Workbook, val mergedFingerprint: String, val reviewKey: String,
        val needsLocalWrite: Boolean, val needsRemoteWrite: Boolean
    )

    sealed interface Review {
        data class Blocked(val reasons: Set<String>) : Review
        data class NoChange(val fingerprint: String) : Review
        data class Required(val proposal: Proposal) : Review
    }

    sealed interface Stage {
        data class Blocked(val reasons: Set<String>) : Stage
        /** This is a prepare-only descriptor, not a commit or an authorized transport call. */
        data class Prepared(val intent: Proposal) : Stage
    }

    private val id = Regex("[A-Za-z0-9_-]{1,200}")
    private val stableKey = Regex("[A-Za-z0-9][A-Za-z0-9_.:@-]{0,127}")

    private fun validBinding(binding: Binding): Boolean =
        stableKey.matches(binding.tripUid) && id.matches(binding.selectedFileId) &&
            stableKey.matches(binding.selectionNonce)

    private fun validRemote(remote: Remote): Boolean =
        id.matches(remote.selectedFileId) && remote.versionToken.isNotBlank() && remote.versionToken.length <= 512 &&
            remote.versionToken.none(Char::isISOControl)

    private fun encodeRows(w: Workbook): Map<String,List<String>> = buildMap {
        put("Trip",DriveTripSyncSchema.encodeTrip(w.core.trip))
        w.core.events.forEach { row -> put("Event/"+row.eventUid,DriveTripSyncSchema.encodeEvent(row)) }
        TripSyncExtras.Kind.entries.forEach { kind -> w.extras.rows(kind).forEach { row ->
            put(kind.name+"/"+row.uid,TripSyncExtras.encode(row))
        } }
    }

    private fun validWorkbook(w: Workbook): Workbook {
        DriveTripSyncSchema.validate(w.core)
        val extras=TripSyncExtras.validate(w.extras)
        val trip=w.core.trip
        require(trip.tripUid == extras.tripUid && trip.startDate == extras.first && trip.endDate == extras.last)
        return w.copy(core=w.core.copy(trip=trip.normalized()),extras=extras)
    }

    private fun digest(values: Iterable<String>): String {
        val d=MessageDigest.getInstance("SHA-256")
        values.forEach { v ->
            val bytes=v.toByteArray(StandardCharsets.UTF_8)
            d.update(byteArrayOf((bytes.size ushr 24).toByte(),(bytes.size ushr 16).toByte(),
                (bytes.size ushr 8).toByte(), bytes.size.toByte()))
            d.update(bytes)
        }
        return d.digest().joinToString("") { "%02x".format(java.util.Locale.ROOT,it.toInt() and 255) }
    }

    private fun fingerprint(w: Workbook): String = digest(buildList {
        val rows=encodeRows(w).toSortedMap()
        rows.forEach { (key,values) ->
            add(key); add(values.size.toString()); addAll(values)
        }
    })

    // The aggregate budget counts the largest version of each row, including conflict/preserved rows.
    // Bound UTF-8 bytes too, not just UTF-16 characters. The container reader must independently
    // enforce ZIP expansion, formula/external-reference and raw input bounds before this stage.
    private fun bounded(vararg books: Workbook): Boolean {
        val all=books.map(::encodeRows)
        val keys=all.flatMap { it.keys }.toSet()
        val headers=DriveTripSyncSchema.tripHeaders+DriveTripSyncSchema.eventHeaders+
            TripSyncExtras.Kind.entries.flatMap { it.headers }+
            (if(books.any{book->book.extras.stays.any{it.nativeLodging!=null}})TripSyncExtras.lodgingFields else emptyList())
        val chars=headers.sumOf { it.length.toLong() } + keys.sumOf { key ->
            key.length.toLong() + all.mapNotNull { it[key] }.maxOf { row -> row.sumOf { it.length.toLong() } }
        }
        val bytes=headers.sumOf { it.toByteArray(StandardCharsets.UTF_8).size.toLong() } + keys.sumOf { key ->
            key.toByteArray(StandardCharsets.UTF_8).size.toLong() + all.mapNotNull { it[key] }.maxOf { row ->
                row.sumOf { it.toByteArray(StandardCharsets.UTF_8).size.toLong() }
            }
        }
        return keys.size-1 <= DriveTripSyncSchema.MAX_EVENTS && chars <= DriveTripSyncSchema.MAX_TABLE_CHARS &&
            bytes <= DriveTripSyncSchema.MAX_TABLE_CHARS
    }

    fun review(binding: Binding, expectedLocalRevision: Long, base: Base, local: Local, remote: Remote): Review {
        fun blocked(reason: String)=Review.Blocked(setOf(reason))
        if (!validBinding(binding) || binding != base.binding || !validRemote(remote) ||
            remote.selectedFileId != binding.selectedFileId || remote.format != binding.format)
            return blocked("SELECTED_FILE_MISMATCH")
        if (expectedLocalRevision < 0 || local.tripRevision != expectedLocalRevision)
            return blocked("STALE_LOCAL_TRIP_REVISION")
        if (expectedLocalRevision == Long.MAX_VALUE) return blocked("LOCAL_REVISION_EXHAUSTED")
        val books=try { listOf(base.workbook,local.workbook,remote.workbook).map(::validWorkbook) }
            catch (_: RuntimeException) { return blocked("INVALID_WORKBOOK") }
        val (b,l,r)=books
        if (books.any { it.core.trip.tripUid != binding.tripUid }) return blocked("FOREIGN_TRIP")
        if (!bounded(b,l,r)) return blocked("WORKBOOK_LIMIT")
        val core=DriveTripSyncMerge.plan(b.core,l.core,r.core)
        val trip=core.trip
        if (trip == null || core.tripConflict != null || core.conflicts.isNotEmpty())
            return blocked("CORE_CONFLICT")
        val extras=TripSyncExtras.mergeWorkbook(b.extras,l.extras,r.extras,trip.startDate,trip.endDate,trip.selectedScenario)
        if (!extras.canApply) return Review.Blocked(setOf("EXTRAS_CONFLICT",extras.blockReason ?: "REVIEW_REQUIRED"))
        val merged=try { validWorkbook(Workbook(DriveSyncSnapshot(trip,core.candidates.map { it.row }),
            TripSyncExtras.Snapshot(trip.tripUid,trip.startDate,trip.endDate,
                extras.tables.getValue(TripSyncExtras.Kind.STAY).rows,extras.tables.getValue(TripSyncExtras.Kind.BUDGET).rows,
                extras.tables.getValue(TripSyncExtras.Kind.CHECK).rows))) }
            catch (_: RuntimeException) { return blocked("INVALID_MERGED_WORKBOOK") }
        if (!bounded(b,l,r,merged)) return blocked("WORKBOOK_LIMIT")
        val localWrite=core.tripNeedsLocalWrite || core.candidates.any { it.needsLocalWrite } ||
            extras.tables.values.any { it.localWrites.isNotEmpty() }
        val remoteWrite=core.tripNeedsRemoteWrite || core.candidates.any { it.needsRemoteWrite } ||
            extras.tables.values.any { it.remoteWrites.isNotEmpty() }
        val mergedHash=fingerprint(merged)
        val baseHash=fingerprint(b); val localHash=fingerprint(l); val remoteHash=fingerprint(r)
        // Side revision metadata alone is not a semantic write. A synchronized semantic change
        // observed on both sides may still need a durable baseline update; require review for that.
        if (!localWrite && !remoteWrite && !core.tripBaseChanged &&
            core.candidates.none { it.baseChanged } &&
            TripSyncExtras.Kind.entries.all { kind ->
                b.extras.rows(kind).associate { it.uid to it.copy(revision=0) } ==
                    merged.extras.rows(kind).associate { it.uid to it.copy(revision=0) }
            }) return Review.NoChange(mergedHash)
        val key=digest(listOf(binding.tripUid,binding.selectedFileId,binding.format.name,binding.selectionNonce,
            local.tripRevision.toString(),localHash,remote.versionToken,remoteHash,baseHash,mergedHash,
            localWrite.toString(),remoteWrite.toString()))
        return Review.Required(Proposal(binding,local.tripRevision,localHash,remote.versionToken,remoteHash,
            baseHash,merged,mergedHash,key,localWrite,remoteWrite))
    }

    /** First import only: an empty canonical workbook is still a real trip creation.
     * The ordinary synchronization review continues to return NoChange for equal workbooks. */
    fun reviewNewEmpty(binding:Binding, remote:Remote): Proposal? {
        if(!validBinding(binding)||!validRemote(remote)||remote.selectedFileId!=binding.selectedFileId||
            remote.format!=binding.format)return null
        val w=try { validWorkbook(remote.workbook) } catch(_:RuntimeException){return null}
        if(w.core.trip.tripUid!=binding.tripUid||w.core.events.isNotEmpty()||
            TripSyncExtras.Kind.entries.any { w.extras.rows(it).isNotEmpty() }||!bounded(w))return null
        val hash=fingerprint(w)
        val key=digest(listOf("new-empty-trip/1",binding.tripUid,binding.selectedFileId,binding.format.name,
            binding.selectionNonce,remote.versionToken,hash))
        return Proposal(binding,0,hash,remote.versionToken,hash,hash,w,hash,key,true,false)
    }

    /** Review is tied to exact file, trip-level revision, base, remote token and all encoded cells.
     * Adapter must then durably enqueue before any conditional write; there is deliberately no writer. */
    fun stage(approvedReviewKey: String, previous: Proposal, binding: Binding, base: Base,
        local: Local, remote: Remote, capabilities: Capabilities = Capabilities()): Stage {
        val missing=capabilities.missing()
        if (missing.isNotEmpty()) return Stage.Blocked(missing)
        if (approvedReviewKey != previous.reviewKey) return Stage.Blocked(setOf("APPROVAL_MISMATCH"))
        val current=review(binding,previous.localRevision,base,local,remote)
        if (current !is Review.Required || current.proposal != previous)
            return Stage.Blocked(setOf("REVIEW_STALE"))
        return Stage.Prepared(current.proposal)
    }
}
