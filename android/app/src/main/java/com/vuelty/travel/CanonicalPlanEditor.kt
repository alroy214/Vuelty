package com.vuelty.travel

import java.math.BigDecimal
import java.nio.charset.StandardCharsets

/** Canonical v4 UI boundary. A proposal is not a Room write, a booking, or a provider operation. */
internal enum class CanonicalPlanKind { TRIP, EVENT, STAY, BUDGET, CHECK }
internal data class CanonicalPlanAnchor(val tripUid: String, val revision: Long, val commitKey: String,
    val payloadHash: String, val projectionHash: String, val metadataFingerprint: String) {
    companion object {
        fun from(current: TripSyncCanonicalRead.Current) = current.state.let {
            CanonicalPlanAnchor(it.tripId, it.committedRevision, it.localCommitKey, it.payloadHash, it.projectionHash, it.metadataFingerprint)
        }
    }
}
internal data class CanonicalPlanForm(val kind: CanonicalPlanKind, val uid: String,
    val originalCells: Map<String,String>?, val cells: Map<String,String>, val deletionRequested: Boolean = false)
internal data class CanonicalPlanFieldChange(val field: String, val before: String?, val after: String)
internal sealed interface CanonicalPlanChange {
    data class Trip(val before: DriveSyncTrip, val after: DriveSyncTrip) : CanonicalPlanChange
    data class Event(val before: DriveSyncEvent?, val after: DriveSyncEvent) : CanonicalPlanChange
    data class Extra(val before: TripSyncExtras.Row?, val after: TripSyncExtras.Row) : CanonicalPlanChange
}
internal data class CanonicalPlanProposal(val anchor: CanonicalPlanAnchor, val changed: CanonicalPlanChange,
    val replacement: TripSyncIntegration.Workbook, val changes: List<CanonicalPlanFieldChange>,
    val needsProtectionReview: Boolean, val deletionRequested: Boolean)
internal enum class CanonicalPlanProblem { INVALID_FIELDS, STALE_ROW, NO_CHANGE, PROTECTED_ROW, OVERLAPPING_STAYS, WORKBOOK_LIMIT }
internal sealed interface CanonicalPlanReview {
    data class Ready(val proposal: CanonicalPlanProposal) : CanonicalPlanReview
    data class Blocked(val reason: CanonicalPlanProblem) : CanonicalPlanReview
}
internal sealed interface CanonicalPlanSaveResult {
    /** Only a committed canonical readback, supplied by an actual repository adapter, is success. */
    data class Verified(val readback: TripSyncCanonicalRead.Current) : CanonicalPlanSaveResult
    data object Pending : CanonicalPlanSaveResult
    data object Stale : CanonicalPlanSaveResult
    data object Blocked : CanonicalPlanSaveResult
}
internal interface CanonicalPlanActions {
    /** Do not supply true until the existing protected-review path can authorize this exact proposal. */
    val canReviewProtected: Boolean
    suspend fun submitReviewed(proposal: CanonicalPlanProposal): CanonicalPlanSaveResult
}

internal object CanonicalPlanEditor {
    fun fields(kind: CanonicalPlanKind): List<String> = when (kind) {
        CanonicalPlanKind.TRIP -> listOf("title","destination","start_date","end_date","traveler_count","budget_amount","currency","selected_scenario")
        CanonicalPlanKind.EVENT -> listOf("title","category","city","location","notes","activity_type","start_date","start_time","start_tz","start_offset",
            "end_date","end_time","end_tz","end_offset","status","time_precision","scenario","include_default")
        else -> kind.extra().fields
    }
    private fun CanonicalPlanKind.extra() = TripSyncExtras.Kind.valueOf(name)
    private fun tripCells(trip: DriveSyncTrip) = DriveTripSyncSchema.tripHeaders.zip(DriveTripSyncSchema.encodeTrip(trip)).toMap()
    private fun eventCells(row: DriveSyncEvent) = DriveTripSyncSchema.eventHeaders.zip(DriveTripSyncSchema.encodeEvent(row)).toMap()
    private fun extraCells(row: TripSyncExtras.Row) = row.kind.headers.zip(TripSyncExtras.encode(row)).toMap()
    private fun rowCells(book: TripSyncIntegration.Workbook, kind: CanonicalPlanKind, uid: String): Map<String,String>? = when (kind) {
        CanonicalPlanKind.TRIP -> book.core.trip.takeIf { it.tripUid == uid }?.let(::tripCells)
        CanonicalPlanKind.EVENT -> book.core.events.singleOrNull { it.eventUid == uid }?.let(::eventCells)
        else -> book.extras.rows(kind.extra()).singleOrNull { it.uid == uid }?.let(::extraCells)
    }
    fun existing(book: TripSyncIntegration.Workbook, kind: CanonicalPlanKind, uid: String): CanonicalPlanForm? =
        rowCells(book,kind,uid)?.let { CanonicalPlanForm(kind,uid,it,it) }
    fun new(book: TripSyncIntegration.Workbook, kind: CanonicalPlanKind, uid: String): CanonicalPlanForm? {
        if (kind == CanonicalPlanKind.TRIP || rowCells(book,kind,uid)!=null) return null
        val trip = book.core.trip
        val header = if (kind == CanonicalPlanKind.EVENT) DriveTripSyncSchema.eventHeaders else kind.extra().headers
        val values = header.associateWith { "" }.toMutableMap()
        values += mapOf("schema_version" to DriveTripSyncSchema.VERSION, "trip_uid" to trip.tripUid, "revision" to "0", "deleted" to "false")
        when (kind) {
            CanonicalPlanKind.EVENT -> values += mapOf("event_uid" to uid,"category" to "OTHER","color_hex" to DriveTripSyncSchema.lightColor(Category.OTHER),
                "start_date" to trip.startDate.toString(),"status" to "CANDIDATE","time_precision" to "CANDIDATE","scenario" to trip.selectedScenario,
                "include_default" to "false","locked" to "false")
            CanonicalPlanKind.STAY -> values += mapOf("stay_uid" to uid,"check_in" to trip.startDate.toString(),"check_out" to trip.startDate.plusDays(1).toString(),"scenario" to trip.selectedScenario,"status" to "PLAN")
            CanonicalPlanKind.BUDGET -> values += mapOf("budget_uid" to uid,"category" to "OTHER","quantity" to "1","currency" to trip.currency,"status" to "ESTIMATE")
            CanonicalPlanKind.CHECK -> values += mapOf("check_uid" to uid,"status" to "OPEN","scenario" to trip.selectedScenario)
            else -> return null
        }
        return CanonicalPlanForm(kind,uid,null,values.toMap())
    }
    fun scenarios(book: TripSyncIntegration.Workbook): List<String> = buildSet {
        add("ALL"); add(book.core.trip.selectedScenario); book.core.events.filterNot { it.deleted }.forEach { add(it.scenario) }
        listOf(TripSyncExtras.Kind.STAY,TripSyncExtras.Kind.CHECK).forEach { kind ->
            book.extras.rows(kind).filterNot { it.deleted }.mapNotNull { it.fields["scenario"] }.forEach { add(it) }
        }
    }.sorted()
    fun activeEvent(event: DriveSyncEvent, scenario: String) = !event.deleted && event.includeDefault &&
        (event.scenario=="ALL" || event.scenario==scenario) && event.status in setOf(DriveSyncStatus.PLAN, DriveSyncStatus.CONFIRMED)
    fun activeExtra(row: TripSyncExtras.Row, scenario: String) = !row.deleted &&
        (row.kind==TripSyncExtras.Kind.BUDGET || row.fields["scenario"]=="ALL" || row.fields["scenario"]==scenario)
    fun needsTimingReview(row: DriveSyncEvent): Boolean = runCatching { row.start.resolved()==null || row.end?.resolved()==null }.getOrDefault(true)

    fun review(current: TripSyncCanonicalRead.Current, form: CanonicalPlanForm): CanonicalPlanReview {
        val book=current.workbook
        val original=rowCells(book,form.kind,form.uid)
        if (original != form.originalCells || book.core.trip.tripUid!=current.state.tripId) return CanonicalPlanReview.Blocked(CanonicalPlanProblem.STALE_ROW)
        if (original?.get("deleted")=="true") return CanonicalPlanReview.Blocked(CanonicalPlanProblem.PROTECTED_ROW)
        val baseline=original ?: new(book,form.kind,form.uid)?.cells ?: return CanonicalPlanReview.Blocked(CanonicalPlanProblem.STALE_ROW)
        val editable=fields(form.kind)
        if (form.cells.keys != baseline.keys || baseline.keys.any { it !in editable && baseline[it]!=form.cells[it] } ||
            (form.deletionRequested && (original==null || form.kind==CanonicalPlanKind.TRIP))) return CanonicalPlanReview.Blocked(CanonicalPlanProblem.INVALID_FIELDS)
        if (!form.deletionRequested && original!=null && editable.all { baseline[it]==form.cells[it] }) return CanonicalPlanReview.Blocked(CanonicalPlanProblem.NO_CHANGE)
        val cells=form.cells.toMutableMap()
        if (form.deletionRequested) cells["deleted"]="true"
        if (form.kind!=CanonicalPlanKind.TRIP && original!=null) {
            val revision=original.getValue("revision").toLongOrNull() ?: return CanonicalPlanReview.Blocked(CanonicalPlanProblem.INVALID_FIELDS)
            if (revision==Long.MAX_VALUE) return CanonicalPlanReview.Blocked(CanonicalPlanProblem.INVALID_FIELDS)
            cells["revision"]=(revision+1).toString()
        }
        val changed: CanonicalPlanChange
        val replacement: TripSyncIntegration.Workbook
        try {
            when (form.kind) {
                CanonicalPlanKind.TRIP -> {
                    val after=DriveTripSyncSchema.decode(DriveTripSyncSchema.tripHeaders,
                        DriveTripSyncSchema.tripHeaders.map(cells::getValue),DriveTripSyncSchema.eventHeaders,emptyList()).trip
                    changed=CanonicalPlanChange.Trip(book.core.trip,after)
                    replacement=book.copy(core=book.core.copy(trip=after),extras=book.extras.copy(first=after.startDate,last=after.endDate))
                }
                CanonicalPlanKind.EVENT -> {
                    cells["color_hex"]=DriveTripSyncSchema.lightColor(Category.valueOf(cells.getValue("category")))
                    val after=DriveTripSyncSchema.decode(DriveTripSyncSchema.tripHeaders,DriveTripSyncSchema.encodeTrip(book.core.trip),
                        DriveTripSyncSchema.eventHeaders,listOf(DriveTripSyncSchema.eventHeaders.map(cells::getValue))).events.single()
                    changed=CanonicalPlanChange.Event(book.core.events.singleOrNull { it.eventUid==form.uid },after)
                    replacement=book.copy(core=book.core.copy(events=replace(book.core.events,after) { it.eventUid }))
                }
                else -> {
                    val kind=form.kind.extra(); val after=TripSyncExtras.decode(kind,kind.headers,listOf(kind.headers.map(cells::getValue))).single()
                    changed=CanonicalPlanChange.Extra(book.extras.rows(kind).singleOrNull { it.uid==form.uid },after)
                    val rows=replace(book.extras.rows(kind),after) { it.uid }
                    replacement=book.copy(extras=when(kind){
                        TripSyncExtras.Kind.STAY -> book.extras.copy(stays=rows)
                        TripSyncExtras.Kind.BUDGET -> book.extras.copy(budget=rows)
                        TripSyncExtras.Kind.CHECK -> book.extras.copy(checklist=rows)
                    })
                }
            }
            DriveTripSyncSchema.validate(replacement.core); TripSyncExtras.validate(replacement.extras)
        } catch (_: Exception) { return CanonicalPlanReview.Blocked(CanonicalPlanProblem.INVALID_FIELDS) }
        val trip=replacement.core.trip
        if (TripSyncExtras.overlappingStays(replacement.extras,trip.selectedScenario).isNotEmpty()) return CanonicalPlanReview.Blocked(CanonicalPlanProblem.OVERLAPPING_STAYS)
        if (!bounded(replacement)) return CanonicalPlanReview.Blocked(CanonicalPlanProblem.WORKBOOK_LIMIT)
        val afterCells=rowCells(replacement,form.kind,form.uid) ?: return CanonicalPlanReview.Blocked(CanonicalPlanProblem.INVALID_FIELDS)
        val changes=(editable + if (form.deletionRequested) listOf("deleted") else emptyList()).mapNotNull { field ->
            val before=original?.get(field);val after=afterCells.getValue(field)
            if (before==after || before==null && after.isBlank()) null else CanonicalPlanFieldChange(field,before,after)
        }
        if (changes.isEmpty()) return CanonicalPlanReview.Blocked(CanonicalPlanProblem.NO_CHANGE)
        val protected=when(changed) {
            is CanonicalPlanChange.Trip -> changed.before.selectedScenario != changed.after.selectedScenario ||
                changed.before.startDate != changed.after.startDate || changed.before.endDate != changed.after.endDate
            is CanonicalPlanChange.Event -> listOfNotNull(changed.before,changed.after).any { it.locked || it.status==DriveSyncStatus.CONFIRMED } ||
                (changed.before?.status in setOf(DriveSyncStatus.CANDIDATE,DriveSyncStatus.CONDITIONAL) && changed.after.status==DriveSyncStatus.PLAN)
            is CanonicalPlanChange.Extra -> listOfNotNull(changed.before,changed.after).any { it.protected }
        } || form.deletionRequested
        return CanonicalPlanReview.Ready(CanonicalPlanProposal(CanonicalPlanAnchor.from(current),changed,replacement,changes,protected,form.deletionRequested))
    }
    private fun <T> replace(rows:List<T>, value:T, identity:(T)->String):List<T> = if(rows.any { identity(it)==identity(value) })
        rows.map { if(identity(it)==identity(value))value else it } else rows+value
    private fun bounded(book:TripSyncIntegration.Workbook):Boolean {
        val extras=TripSyncExtras.Kind.entries.flatMap { book.extras.rows(it) }
        if(book.core.events.size+extras.size>DriveTripSyncSchema.MAX_EVENTS) return false
        val cells=DriveTripSyncSchema.tripHeaders+DriveTripSyncSchema.eventHeaders+TripSyncExtras.Kind.entries.flatMap { it.headers }+
            DriveTripSyncSchema.encodeTrip(book.core.trip)+book.core.events.flatMap(DriveTripSyncSchema::encodeEvent)+extras.flatMap(TripSyncExtras::encode)
        return cells.sumOf { it.length.toLong() }<=DriveTripSyncSchema.MAX_TABLE_CHARS &&
            cells.sumOf { it.toByteArray(StandardCharsets.UTF_8).size.toLong() }<=DriveTripSyncSchema.MAX_TABLE_CHARS
    }
    /** Never label callback success until the returned canonical snapshot matches the full reviewed proposal. */
    fun verified(proposal: CanonicalPlanProposal, readback: TripSyncCanonicalRead.Current): Boolean {
        val expected=proposal.replacement; val actual=readback.workbook
        if(readback.state.tripId!=proposal.anchor.tripUid || readback.state.committedRevision<=proposal.anchor.revision ||
            !actual.core.trip.sameContent(expected.core.trip) || readback.state.localCommitKey==proposal.anchor.commitKey ||
            actual.extras.tripUid!=expected.extras.tripUid || actual.extras.first!=expected.extras.first || actual.extras.last!=expected.extras.last)return false
        val a=actual.core.events.associateBy(DriveSyncEvent::eventUid); val b=expected.core.events.associateBy(DriveSyncEvent::eventUid)
        if(a.keys!=b.keys||b.any { (uid,row)->!row.sameContent(a[uid]) || a.getValue(uid).revision<row.revision })return false
        return TripSyncExtras.Kind.entries.all { kind ->
            val ae=actual.extras.rows(kind).associateBy { it.uid }; val be=expected.extras.rows(kind).associateBy { it.uid }
            ae.keys==be.keys && be.all { (uid,row)->ae[uid]?.let { it.copy(revision=0)==row.copy(revision=0)&&it.revision>=row.revision }==true }
        }
    }
}
internal data class CanonicalBudgetTotal(val currency:String,val estimate:BigDecimal,val actual:BigDecimal,val review:BigDecimal)
internal fun canonicalBudgetTotals(book:TripSyncIntegration.Workbook):List<CanonicalBudgetTotal> = book.extras.budget.filterNot { it.deleted }
    .groupBy { it.fields.getValue("currency") }.toSortedMap().map { (currency,rows)->
        fun sum(status:String)=rows.filter { it.fields["status"]==status }.fold(BigDecimal.ZERO) { amount,row->
            val f=row.fields; amount+if(status=="ACTUAL")BigDecimal(f.getValue("actual_amount"))
            else BigDecimal(f.getValue("quantity")).multiply(BigDecimal(f.getValue("unit_price")))
        }
        CanonicalBudgetTotal(currency,sum("ESTIMATE"),sum("ACTUAL"),sum("REVIEW"))
    }
