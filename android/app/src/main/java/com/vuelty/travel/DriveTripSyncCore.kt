package com.vuelty.travel

import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Currency

/** Pure, bounded spreadsheet interchange. No file, network, Room, or permission side effects. */
internal object DriveTripSyncSchema {
    const val VERSION = "vuelty-sync-proposal/1"
    const val MAX_EVENTS = 500
    const val MAX_TABLE_CHARS = 2_000_000
    val tripHeaders = listOf("trip_uid", "title", "start_date", "end_date", "destination",
        "traveler_count", "budget_amount", "currency", "selected_scenario", "schema_version")
    val eventHeaders = listOf("schema_version", "trip_uid", "event_uid", "start_date", "start_time",
        "start_tz", "end_date", "end_time", "end_tz", "title", "category", "color_hex", "city",
        "location", "notes", "status", "time_precision", "scenario", "include_default", "revision",
        "activity_type", "start_offset", "end_offset", "locked", "deleted")

    private val keyPattern = Regex("[A-Za-z0-9][A-Za-z0-9_.:@-]{0,127}")
    private val datePattern = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
    private val timePattern = Regex("[0-9]{2}:[0-9]{2}")
    private val offsetPattern = Regex("[+-][0-9]{2}:[0-9]{2}")
    private val budgetPattern = Regex("[0-9]{1,12}(\\.[0-9]{1,6})?")
    private val timeFormat = DateTimeFormatter.ofPattern("HH:mm", java.util.Locale.ROOT)

    fun lightColor(category: Category): String = when (category) {
        Category.STAY -> "#6154A9"
        Category.TRANSIT -> "#1E63A3"
        Category.SIGHTSEEING -> "#086E66"
        Category.FOOD -> "#984E12"
        Category.SOCIAL -> "#98446E"
        Category.OTHER -> "#4B6669"
    }

    fun darkColor(category: Category): String = when (category) {
        Category.STAY -> "#C3B8FC"
        Category.TRANSIT -> "#90CCFF"
        Category.SIGHTSEEING -> "#74DFCD"
        Category.FOOD -> "#FFB681"
        Category.SOCIAL -> "#F5A9D0"
        Category.OTHER -> "#B3C8C9"
    }

    /** The container reader must supply literal cell values, not evaluated formulas. */
    fun decode(tripHeader: List<String>, tripCells: List<String>, eventHeader: List<String>,
               eventCells: List<List<String>>): DriveSyncSnapshot {
        require(eventCells.size <= MAX_EVENTS)
        validateHeader(tripHeader, tripHeaders)
        validateHeader(eventHeader, eventHeaders)
        require(tripCells.size == tripHeader.size && eventCells.all { it.size == eventHeader.size })
        val chars = tripCells.sumOf { it.length.toLong() } +
            eventCells.sumOf { row -> row.sumOf { it.length.toLong() } }
        require(chars <= MAX_TABLE_CHARS)
        val trip = decodeTrip(tripHeader.zip(tripCells).toMap())
        val rows = eventCells.map { decodeEvent(eventHeader.zip(it).toMap()) }
        return DriveSyncSnapshot(trip, rows).also(::validate)
    }

    private fun validateHeader(actual: List<String>, expected: List<String>) {
        require(actual.size == expected.size && actual.toSet() == expected.toSet()) {
            "Unknown, missing or duplicate sync columns"
        }
    }

    private fun decodeTrip(fields: Map<String, String>): DriveSyncTrip {
        fun f(name: String) = fields.getValue(name)
        require(f("schema_version") == VERSION)
        val budget = f("budget_amount").takeIf(String::isNotEmpty)?.let {
            require(budgetPattern.matches(it)); BigDecimal(it).stripTrailingZeros()
        }
        val travelers = requireNotNull(f("traveler_count").toIntOrNull()) { "Invalid traveler count" }
        require(Regex("[0-9]{1,2}").matches(f("traveler_count")))
        return DriveSyncTrip(f("trip_uid"), f("title"), parseDate(f("start_date")),
            parseDate(f("end_date")), f("destination"), travelers, budget,
            f("currency"), f("selected_scenario")).also(::validateTrip)
    }

    /** Exact versioned immutable receipt base uses the same canonical workbook decoder. */
    internal fun decodeStoredEventCells(cells:List<String>):DriveSyncEvent {
        require(cells.size==eventHeaders.size)
        return decodeEvent(eventHeaders.zip(cells).toMap())
    }

    private fun decodeEvent(fields: Map<String, String>): DriveSyncEvent {
        fun f(name: String) = fields.getValue(name)
        require(f("schema_version") == VERSION)
        val start = decodeEndpoint(f("start_date"), f("start_time"), f("start_tz"), f("start_offset"))
        val end = if (listOf(f("end_date"), f("end_time"), f("end_tz"), f("end_offset")).all(String::isEmpty)) null
        else decodeEndpoint(f("end_date"), f("end_time"), f("end_tz"), f("end_offset"))
        require(Regex("[0-9]{1,19}").matches(f("revision")))
        val revision = requireNotNull(f("revision").toLongOrNull()) { "Invalid event revision" }
        return DriveSyncEvent(f("trip_uid"), f("event_uid"), start, end, f("title"),
            Category.valueOf(f("category")), f("color_hex"), f("city"), f("location"), f("notes"),
            DriveSyncStatus.valueOf(f("status")), DriveSyncPrecision.valueOf(f("time_precision")),
            f("scenario"), parseBool(f("include_default")), revision, f("activity_type"),
            parseBool(f("locked")), parseBool(f("deleted"))).also(::validateEvent)
    }

    private fun decodeEndpoint(date: String, time: String, zone: String, offset: String): DriveSyncEndpoint {
        val clock = time.takeIf(String::isNotEmpty)?.let {
            require(timePattern.matches(it)); LocalTime.parse(it)
        }
        val iana = zone.takeIf(String::isNotEmpty)?.let {
            require(it in ZoneId.getAvailableZoneIds()); ZoneId.of(it)
        }
        val explicitOffset = offset.takeIf(String::isNotEmpty)?.let {
            require(offsetPattern.matches(it)); ZoneOffset.of(it)
        }
        return DriveSyncEndpoint(parseDate(date), clock, iana, explicitOffset).also(::validateEndpoint)
    }

    private fun parseDate(value: String): LocalDate {
        require(datePattern.matches(value)); return LocalDate.parse(value).also { require(it.year in 1..9999) }
    }

    private fun parseBool(value: String): Boolean = when (value) {
        "TRUE", "true" -> true
        "FALSE", "false" -> false
        else -> throw IllegalArgumentException("Invalid boolean")
    }

    fun encodeTrip(value: DriveSyncTrip): List<String> {
        validateTrip(value)
        return listOf(value.tripUid, value.title, value.startDate.toString(), value.endDate.toString(),
            value.destination, value.travelerCount.toString(), value.budgetAmount?.toPlainString().orEmpty(),
            value.currency, value.selectedScenario, VERSION)
    }

    fun encodeEvent(value: DriveSyncEvent): List<String> {
        validateEvent(value)
        fun clock(endpoint: DriveSyncEndpoint?) = endpoint?.time?.format(timeFormat).orEmpty()
        fun zone(endpoint: DriveSyncEndpoint?) = endpoint?.zone?.id.orEmpty()
        fun offset(endpoint: DriveSyncEndpoint?) = endpoint?.offset?.let {
            if (it == ZoneOffset.UTC) "+00:00" else it.id
        }.orEmpty()
        return listOf(VERSION, value.tripUid, value.eventUid, value.start.date.toString(), clock(value.start),
            zone(value.start), value.end?.date?.toString().orEmpty(), clock(value.end), zone(value.end),
            value.title, value.category.name, value.colorHex, value.city, value.location, value.notes,
            value.status.name, value.timePrecision.name, value.scenario, value.includeDefault.toString(),
            value.revision.toString(), value.activityType, offset(value.start), offset(value.end),
            value.locked.toString(), value.deleted.toString())
    }

    fun validate(snapshot: DriveSyncSnapshot) {
        validateTrip(snapshot.trip)
        require(snapshot.events.size <= MAX_EVENTS)
        require(snapshot.events.map { it.eventUid }.distinct().size == snapshot.events.size) { "Duplicate event ID" }
        snapshot.events.forEach { row ->
            validateEvent(row)
            require(row.tripUid == snapshot.trip.tripUid) { "Different trip" }
            require(row.start.date in snapshot.trip.startDate..snapshot.trip.endDate)
            require(row.end == null || row.end.date in snapshot.trip.startDate.minusDays(1)..snapshot.trip.endDate.plusDays(1))
        }
        require(encodeTrip(snapshot.trip).sumOf { it.length.toLong() } +
            snapshot.events.sumOf { row -> encodeEvent(row).sumOf { it.length.toLong() } } <= MAX_TABLE_CHARS)
    }

    fun validateTrip(value: DriveSyncTrip) {
        require(keyPattern.matches(value.tripUid) && keyPattern.matches(value.selectedScenario))
        bounded(value.title, 256, true); bounded(value.destination, 512, true)
        require(value.startDate.year in 1..9999 && value.endDate.year in 1..9999 &&
            ChronoUnit.DAYS.between(value.startDate, value.endDate) in 0..3660)
        require(value.travelerCount in 1..99)
        require(value.budgetAmount == null || budgetPattern.matches(value.budgetAmount.toPlainString()))
        require(Regex("[A-Z]{3}").matches(value.currency))
        Currency.getInstance(value.currency)
    }

    fun validateEvent(value: DriveSyncEvent) {
        require(keyPattern.matches(value.tripUid) && keyPattern.matches(value.eventUid) && keyPattern.matches(value.scenario))
        bounded(value.title, 512, true); bounded(value.city, 256); bounded(value.location, 1024)
        bounded(value.notes, 4096); bounded(value.activityType, 128)
        require(value.colorHex == lightColor(value.category)) { "Category color does not match schema" }
        require(value.revision >= 0)
        validateEndpoint(value.start); value.end?.let(::validateEndpoint)
        val start = value.start.resolved(); val end = value.end?.resolved()
        if (start != null && end != null) TravelInterval(start, end)
        else if (value.end != null) {
            // Without two authoritative endpoints an interval is unresolved, not guessed.
            if (value.end.zone == value.start.zone && value.end.time != null && value.start.time != null) {
                require(value.end.date.atTime(value.end.time).isAfter(value.start.date.atTime(value.start.time)))
            }
        }
        if (value.locked) require(value.status == DriveSyncStatus.CONFIRMED &&
            value.timePrecision == DriveSyncPrecision.CONFIRMED) { "Unconfirmed row cannot be marked locked" }
        if (value.timePrecision == DriveSyncPrecision.CONFIRMED) {
            require(start != null && end != null) { "Confirmed timing requires both explicit valid offsets" }
        }
    }

    private fun validateEndpoint(value: DriveSyncEndpoint) {
        require(value.date.year in 1..9999)
        require(value.time == null || value.time.second == 0 && value.time.nano == 0)
        require(value.zone == null || value.zone.id in ZoneId.getAvailableZoneIds())
        require(value.offset == null || value.offset.totalSeconds % 60 == 0)
        require(value.offset == null || value.time != null && value.zone != null)
        if (value.time != null && value.zone != null) {
            val valid = value.zone.rules.getValidOffsets(value.date.atTime(value.time))
            require(valid.isNotEmpty()) { "Skipped civil time" }
            if (value.offset != null) require(value.offset in valid) { "Invalid civil offset" }
        }
    }

    private fun bounded(value: String, limit: Int, required: Boolean = false) {
        require(value.length <= limit && (!required || value.isNotBlank()))
        require(value.none { it.isISOControl() && it != '\n' && it != '\t' }) { "Unsupported text control" }
    }
}

internal enum class DriveSyncStatus { CONFIRMED, PLAN, CANDIDATE, CONDITIONAL }
internal enum class DriveSyncPrecision { CONFIRMED, PROPOSED, CANDIDATE }
internal data class DriveSyncEndpoint(val date: LocalDate, val time: LocalTime?, val zone: ZoneId?, val offset: ZoneOffset?) {
    fun resolved(): TravelEndpoint? {
        val clock = time ?: return null; val iana = zone ?: return null; val explicit = offset ?: return null
        return TravelEndpoint.resolve(LocalDateTime.of(date, clock), iana, explicit)
    }
}
internal data class DriveSyncTrip(val tripUid: String, val title: String, val startDate: LocalDate,
    val endDate: LocalDate, val destination: String, val travelerCount: Int, val budgetAmount: BigDecimal?,
    val currency: String, val selectedScenario: String) {
    fun normalized() = copy(budgetAmount = budgetAmount?.stripTrailingZeros())
    fun sameContent(other: DriveSyncTrip) = normalized() == other.normalized()
}
internal data class DriveSyncEvent(val tripUid: String, val eventUid: String, val start: DriveSyncEndpoint,
    val end: DriveSyncEndpoint?, val title: String, val category: Category, val colorHex: String, val city: String,
    val location: String, val notes: String, val status: DriveSyncStatus, val timePrecision: DriveSyncPrecision,
    val scenario: String, val includeDefault: Boolean, val revision: Long, val activityType: String,
    val locked: Boolean, val deleted: Boolean) {
    /** Revision is transport metadata, not a semantic edit. */
    fun sameContent(other: DriveSyncEvent?) = other != null && copy(revision = 0) == other.copy(revision = 0)
}
internal data class DriveSyncSnapshot(val trip: DriveSyncTrip, val events: List<DriveSyncEvent>)

internal enum class DriveSyncConflictKind { BOTH_CHANGED, MISSING_ROW, ID_COLLISION, PROTECTED_CHANGE,
    EXPLICIT_TOMBSTONE, INVALID_COMBINATION, REVISION_EXHAUSTED, STALE_REVISION, TRIP_RANGE_CHANGED, WORKBOOK_LIMIT }
internal data class DriveSyncEventConflict(val eventUid: String, val kind: DriveSyncConflictKind,
    val fields: Set<String>, val base: DriveSyncEvent?, val local: DriveSyncEvent?, val remote: DriveSyncEvent?)
internal data class DriveSyncCandidate(val row: DriveSyncEvent, val needsLocalWrite: Boolean,
    val needsRemoteWrite: Boolean, val baseChanged: Boolean)
internal data class DriveSyncTripConflict(val fields: Set<String>, val base: DriveSyncTrip,
    val local: DriveSyncTrip, val remote: DriveSyncTrip)
/** Review plan only. No result authorizes a write or advances a saved base. */
internal data class DriveSyncMergePlan(val trip: DriveSyncTrip?, val tripConflict: DriveSyncTripConflict?,
    val tripNeedsLocalWrite: Boolean, val tripNeedsRemoteWrite: Boolean, val tripBaseChanged: Boolean,
    val candidates: List<DriveSyncCandidate>, val conflicts: List<DriveSyncEventConflict>) {
    val needsReview get() = tripConflict != null || tripNeedsLocalWrite || tripNeedsRemoteWrite || conflicts.isNotEmpty() ||
        candidates.any { it.needsLocalWrite || it.needsRemoteWrite }
}

internal object DriveTripSyncMerge {
    /** Missing rows are never deletion. All conflicts retain the original three versions. */
    fun plan(base: DriveSyncSnapshot, local: DriveSyncSnapshot, remote: DriveSyncSnapshot): DriveSyncMergePlan {
        listOf(base, local, remote).forEach(DriveTripSyncSchema::validate)
        require(base.trip.tripUid == local.trip.tripUid && base.trip.tripUid == remote.trip.tripUid)
        val tripConflicts = linkedSetOf<String>()
        val trip = mergeTrip(base.trip.normalized(), local.trip.normalized(), remote.trip.normalized(), tripConflicts)
        val tripValid = runCatching { DriveTripSyncSchema.validateTrip(trip) }.isSuccess
        if (!tripValid) tripConflicts += "trip_metadata"
        val chosenTrip = trip.takeIf { tripConflicts.isEmpty() }
        val b = base.events.associateBy { it.eventUid }
        val l = local.events.associateBy { it.eventUid }
        val r = remote.events.associateBy { it.eventUid }
        val candidates = mutableListOf<DriveSyncCandidate>(); val conflicts = mutableListOf<DriveSyncEventConflict>()
        for (id in (b.keys + l.keys + r.keys).sorted()) {
            val old = b[id]; val left = l[id]; val right = r[id]
            fun reject(kind: DriveSyncConflictKind, fields: Set<String> = emptySet()) {
                conflicts += DriveSyncEventConflict(id, kind, fields, old, left, right)
            }
            val fields = linkedSetOf<String>()
            val merged = if (old == null) {
                if (left != null && right != null && !left.sameContent(right)) {
                    reject(DriveSyncConflictKind.ID_COLLISION); continue
                }
                checkNotNull(left ?: right)
            } else {
                if (left == null || right == null) { reject(DriveSyncConflictKind.MISSING_ROW); continue }
                if ((left.revision < old.revision && !left.sameContent(old)) ||
                    (right.revision < old.revision && !right.sameContent(old))) {
                    reject(DriveSyncConflictKind.STALE_REVISION, setOf("revision")); continue
                }
                mergeEvent(old, left, right, fields)
            }
            if (fields.isNotEmpty()) { reject(DriveSyncConflictKind.BOTH_CHANGED, fields); continue }
            val diffLeft = !merged.sameContent(left); val diffRight = !merged.sameContent(right)
            val semanticChange = !merged.sameContent(old)
            // All new/changed lock state and all changes to a protected row need external review.
            if ((semanticChange || diffLeft || diffRight) && listOfNotNull(old, left, right).any { it.locked }) {
                reject(DriveSyncConflictKind.PROTECTED_CHANGE, setOf("locked")); continue
            }
            // A deleted row, even an identical new tombstone on both sides, must be explicitly approved.
            if ((semanticChange || diffLeft || diffRight) && listOfNotNull(old, left, right).any { it.deleted }) {
                reject(DriveSyncConflictKind.EXPLICIT_TOMBSTONE, setOf("deleted")); continue
            }
            if (runCatching { DriveTripSyncSchema.validateEvent(merged) }.isFailure) {
                reject(DriveSyncConflictKind.INVALID_COMBINATION); continue
            }
            if (chosenTrip != null && (merged.start.date !in chosenTrip.startDate..chosenTrip.endDate ||
                merged.end != null && merged.end.date !in chosenTrip.startDate.minusDays(1)..chosenTrip.endDate.plusDays(1))) {
                reject(DriveSyncConflictKind.TRIP_RANGE_CHANGED); continue
            }
            val highest = listOfNotNull(old, left, right).maxOf { it.revision }
            // Mint a new row revision only when the merged content must be written to both sides.
            // A user editing a spreadsheet cell may not increment row metadata. The accepted base
            // content and external conditional file revision, not this counter alone, establish freshness.
            val increment = semanticChange && left != null && right != null && diffLeft && diffRight
            if (semanticChange && (diffLeft || diffRight) && highest == Long.MAX_VALUE) {
                reject(DriveSyncConflictKind.REVISION_EXHAUSTED); continue
            }
            val revision = if (increment) highest + 1 else highest
            // Cosmetic revision differences alone do not trigger synchronization loops.
            candidates += DriveSyncCandidate(merged.copy(revision = revision), diffLeft, diffRight, semanticChange)
        }
        // Validate the whole candidate workbook, not just each independently valid input.
        // Keep conflict rows accounted for using their largest original representation.
        val union = b.keys + l.keys + r.keys
        val candidateById = candidates.associateBy { it.row.eventUid }
        val rowChars = union.sumOf { id ->
            listOfNotNull(b[id], l[id], r[id], candidateById[id]?.row).maxOf { row ->
                DriveTripSyncSchema.encodeEvent(row).sumOf { it.length.toLong() }
            }
        }
        val tripChars = listOfNotNull(base.trip, local.trip, remote.trip, chosenTrip).maxOf {
            DriveTripSyncSchema.encodeTrip(it).sumOf { cell -> cell.length.toLong() }
        }
        val exceedsBounds = union.size > DriveTripSyncSchema.MAX_EVENTS ||
            rowChars + tripChars > DriveTripSyncSchema.MAX_TABLE_CHARS
        val invalidCombined = chosenTrip != null && runCatching {
            DriveTripSyncSchema.validate(DriveSyncSnapshot(chosenTrip, candidates.map { it.row }))
        }.isFailure
        if (exceedsBounds || invalidCombined) {
            val field = if (exceedsBounds) "workbook_limits" else "workbook_combination"
            tripConflicts += field
            for (candidate in candidates) {
                val id = candidate.row.eventUid
                conflicts += DriveSyncEventConflict(id,
                    if (exceedsBounds) DriveSyncConflictKind.WORKBOOK_LIMIT else DriveSyncConflictKind.INVALID_COMBINATION,
                    setOf(field), b[id], l[id], r[id])
            }
            return DriveSyncMergePlan(null, DriveSyncTripConflict(tripConflicts, base.trip, local.trip, remote.trip),
                false, false, false, emptyList(), conflicts)
        }
        return DriveSyncMergePlan(chosenTrip,
            if (tripConflicts.isEmpty()) null else DriveSyncTripConflict(tripConflicts, base.trip, local.trip, remote.trip),
            chosenTrip != null && !chosenTrip.sameContent(local.trip),
            chosenTrip != null && !chosenTrip.sameContent(remote.trip),
            chosenTrip != null && !chosenTrip.sameContent(base.trip), candidates, conflicts)
    }

    private fun <T> pick(name: String, base: T, local: T, remote: T, conflicts: MutableSet<String>): T = when {
        local == remote -> local
        local == base -> remote
        remote == base -> local
        else -> { conflicts += name; local }
    }

    private fun mergeTrip(b: DriveSyncTrip, l: DriveSyncTrip, r: DriveSyncTrip, f: MutableSet<String>): DriveSyncTrip {
        fun <T> p(name: String, a: T, x: T, y: T) = pick(name, a, x, y, f)
        // A money amount is meaningless without its currency: never combine independent edits.
        val budget = p("budget_money", b.budgetAmount to b.currency,
            l.budgetAmount to l.currency, r.budgetAmount to r.currency)
        return b.copy(title = p("title", b.title, l.title, r.title),
            startDate = p("start_date", b.startDate, l.startDate, r.startDate),
            endDate = p("end_date", b.endDate, l.endDate, r.endDate),
            destination = p("destination", b.destination, l.destination, r.destination),
            travelerCount = p("traveler_count", b.travelerCount, l.travelerCount, r.travelerCount),
            budgetAmount = budget.first,
            currency = budget.second,
            selectedScenario = p("selected_scenario", b.selectedScenario, l.selectedScenario, r.selectedScenario))
    }

    private fun mergeEvent(b: DriveSyncEvent, l: DriveSyncEvent, r: DriveSyncEvent, f: MutableSet<String>): DriveSyncEvent {
        fun <T> p(name: String, a: T, x: T, y: T) = pick(name, a, x, y, f)
        // A civil endpoint and its explicit zone/offset must move together to avoid fabricating timing.
        val category = p("category", b.category, l.category, r.category)
        return b.copy(start = p("start_endpoint", b.start, l.start, r.start), end = p("end_endpoint", b.end, l.end, r.end),
            title = p("title", b.title, l.title, r.title), category = category, colorHex = DriveTripSyncSchema.lightColor(category),
            city = p("city", b.city, l.city, r.city), location = p("location", b.location, l.location, r.location),
            notes = p("notes", b.notes, l.notes, r.notes), status = p("status", b.status, l.status, r.status),
            timePrecision = p("time_precision", b.timePrecision, l.timePrecision, r.timePrecision),
            scenario = p("scenario", b.scenario, l.scenario, r.scenario),
            includeDefault = p("include_default", b.includeDefault, l.includeDefault, r.includeDefault),
            activityType = p("activity_type", b.activityType, l.activityType, r.activityType),
            locked = p("locked", b.locked, l.locked, r.locked), deleted = p("deleted", b.deleted, l.deleted, r.deleted))
    }
}
