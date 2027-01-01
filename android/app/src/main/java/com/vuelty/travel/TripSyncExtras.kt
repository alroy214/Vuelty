package com.vuelty.travel

import java.math.BigDecimal
import java.time.LocalDate
import java.util.Currency

/** Pure companion to the trip/event contract. Does not perform booking, storage, or transport. */
internal object TripSyncExtras {
    const val VERSION = "vuelty-sync-proposal/1"
    // STAY-only extension; never modifies the version or exact cells of a legacy row.
    const val LODGING_VERSION = "vuelty-stay/2"
    val lodgingFields = listOf("lodging_name","lodging_address","lodging_reference")
    val lodgingHeaders get() = Kind.STAY.headers + lodgingFields
    const val MAX_ROWS = 500
    const val MAX_CHARS = 2_000_000L
    private val code = Regex("[A-Za-z0-9][A-Za-z0-9_.:@-]{0,127}")
    private val category = Regex("[A-Z][A-Z0-9_]{0,63}")
    private val decimal = Regex("[0-9]{1,12}(\\.[0-9]{1,6})?")
    private val date = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
    private val rev = Regex("[0-9]{1,19}")

    enum class Kind(val uid: String, val fields: List<String>) {
        STAY("stay_uid", listOf("check_in","check_out","city","area","scenario","status")),
        BUDGET("budget_uid", listOf("category","title","quantity","unit_price","currency",
            "exchange_rate_ils","actual_amount","status")),
        CHECK("check_uid", listOf("title","status","scenario","due_date","notes"));
        val headers get() = listOf("schema_version","trip_uid",uid) + fields + listOf("revision","deleted")
    }

    data class NativeLodging(val name: String,val address: String,val reference: String)

    data class Row(val kind: Kind, val tripUid: String, val uid: String,
        val fields: Map<String,String>, val revision: Long, val deleted: Boolean,
        val nativeLodging: NativeLodging? = null) {
        val protected get() = kind == Kind.STAY && fields["status"] == "CONFIRMED"
    }

    /** A native stay carries no implied workbook city, area, scenario or booking status.
     * Empty optional metadata cells denote unknown; the name/address/reference are literal.
     * This descriptor is interchange data, not permission to project or book a stay. */
    fun fromNativeStay(tripUid:String,stay:Stay,revision:Long,deleted:Boolean=false,
        city:String?=null,area:String?=null,scenario:String?=null,status:String?=null):Row = normalize(
        Row(Kind.STAY,tripUid,stay.id,mapOf(
            "check_in" to stay.checkIn.toString(),"check_out" to stay.checkOut.toString(),
            "city" to city.orEmpty(),"area" to area.orEmpty(),"scenario" to scenario.orEmpty(),
            "status" to status.orEmpty()),revision,deleted,NativeLodging(stay.name,stay.address,stay.reference)))

    /** V1 has no native identity/details to reconstruct. V2 tombstones are not live stays. */
    fun nativeStay(row:Row):Stay? = normalize(row).let { checked ->
        val lodging=checked.nativeLodging ?: return@let null
        if(checked.deleted)return@let null
        Stay(checked.uid,lodging.name,dateValue(checked.fields.getValue("check_in")),
            dateValue(checked.fields.getValue("check_out")),lodging.address,lodging.reference)
    }

    fun rowHeaders(row:Row):List<String> = if(row.nativeLodging!=null)lodgingHeaders else row.kind.headers

    fun tableHeaders(kind:Kind,rows:List<Row>):List<String> =
        if(kind==Kind.STAY&&rows.any{it.nativeLodging!=null})lodgingHeaders else kind.headers

    /** V1 rows inside a V2 table retain their own tag and empty extension columns. */
    fun encodeTableRow(row:Row,header:List<String>):List<String>{
        val canonical=rowHeaders(row)
        require(header==canonical || row.kind==Kind.STAY&&canonical==Kind.STAY.headers&&header==lodgingHeaders)
        return encode(row)+List(header.size-canonical.size){""}
    }

    /** Persisted rows use their own exact tag and width, rather than a mutable table header. */
    fun decodeStored(kind:Kind,rows:List<List<String>>):List<Row>{
        require(rows.size<=MAX_ROWS)
        val parsed=rows.map{cells->
            val header=if(kind==Kind.STAY&&cells.firstOrNull()==LODGING_VERSION)lodgingHeaders else kind.headers
            decode(kind,header,listOf(cells)).single()
        }
        require(parsed.map(Row::uid).distinct().size==parsed.size)
        require(rows.sumOf{row->row.sumOf{it.length.toLong()}}<=MAX_CHARS)
        require(parsed.sumOf{encodedChars(it)}<=MAX_CHARS)
        return parsed
    }

    data class Snapshot(val tripUid: String, val first: LocalDate, val last: LocalDate,
        val stays: List<Row>, val budget: List<Row>, val checklist: List<Row>) {
        fun rows(kind: Kind) = when (kind) {
            Kind.STAY -> stays
            Kind.BUDGET -> budget
            Kind.CHECK -> checklist
        }
        fun activeStays(scenario: String): List<Row> {
            require(code.matches(scenario))
            return stays.filter { !it.deleted &&
                (it.nativeLodging==null || it.fields["status"].orEmpty().isNotEmpty()) &&
                (it.fields["scenario"] == "ALL" || it.fields["scenario"] == scenario) }
        }
        fun activeChecklist(scenario: String): List<Row> {
            require(code.matches(scenario))
            return checklist.filter { !it.deleted && (it.fields["scenario"] == "ALL" ||
                it.fields["scenario"] == scenario) }
        }
    }

    fun decode(kind: Kind, header: List<String>, cells: List<List<String>>): List<Row> {
        val extended=kind==Kind.STAY&&header.size==lodgingHeaders.size&&header.toSet()==lodgingHeaders.toSet()
        require(extended || header.size==kind.headers.size&&header.toSet()==kind.headers.toSet())
        // Reject an ambiguous empty/legacy-only V2 table rather than silently downgrade it on export.
        if(extended)require(cells.any{it.getOrNull(header.indexOf("schema_version"))==LODGING_VERSION})
        require(cells.size <= MAX_ROWS && cells.all { it.size == header.size })
        require(cells.sumOf { row -> row.sumOf { it.length.toLong() } } <= MAX_CHARS)
        return cells.map { values ->
            val map = header.zip(values).toMap()
            val version=map.getValue("schema_version")
            val lodging=when(version){
                VERSION -> {
                    if(extended)require(lodgingFields.all{map.getValue(it).isEmpty()})
                    null
                }
                LODGING_VERSION -> {
                    require(extended)
                    NativeLodging(map.getValue("lodging_name"),map.getValue("lodging_address"),map.getValue("lodging_reference"))
                }
                else -> error("Unknown extra row version")
            }
            val revision = map.getValue("revision")
            require(rev.matches(revision))
            val deleted = when(map.getValue("deleted")) {
                "true","TRUE" -> true
                "false","FALSE" -> false
                else -> throw IllegalArgumentException("Invalid deletion flag")
            }
            normalize(Row(kind,map.getValue("trip_uid"),map.getValue(kind.uid),
                kind.fields.associateWith { map.getValue(it) },revision.toLong(),deleted,lodging))
        }.also { require(it.map(Row::uid).distinct().size == it.size) }
    }
    fun encode(row: Row): List<String> = normalize(row).let { r ->
        val lodging=r.nativeLodging
        listOf(if(lodging==null)VERSION else LODGING_VERSION,r.tripUid,r.uid) +
            r.kind.fields.map(r.fields::getValue) + listOf(r.revision.toString(),r.deleted.toString()) +
            (lodging?.let{listOf(it.name,it.address,it.reference)} ?: emptyList())
    }

    private fun dateValue(v: String): LocalDate {
        require(date.matches(v))
        return LocalDate.parse(v)
    }

    private fun money(value: String, optional: Boolean = false, positive: Boolean = false): String {
        if (value.isEmpty() && optional) return ""
        require(decimal.matches(value))
        val n = BigDecimal(value)
        require(!positive || n.signum() > 0)
        return n.stripTrailingZeros().toPlainString()
    }

    private fun normalize(row: Row): Row {
        require(code.matches(row.tripUid) && code.matches(row.uid) && row.revision >= 0)
        require(row.fields.keys == row.kind.fields.toSet())
        require(row.fields.values.all { it.length <= 8192 && '\u0000' !in it })
        row.nativeLodging?.let{
            require(row.kind==Kind.STAY && it.name.isNotBlank())
            fun validLiteral(value:String)=value.length<=8192 && value.codePoints().allMatch{cp->
                cp==0x9||cp==0xA||cp==0xD||cp in 0x20..0xD7FF||cp in 0xE000..0xFFFD||cp in 0x10000..0x10FFFF
            }
            require((listOf(it.name,it.address,it.reference)+row.fields.values).all(::validLiteral))
        }
        val f = row.fields.toMutableMap()
        fun value(key: String) = f.getValue(key)
        fun nonblank(key: String) { require(value(key).isNotBlank()) }
        when (row.kind) {
            Kind.STAY -> {
                require(dateValue(value("check_in")) < dateValue(value("check_out")))
                if(row.nativeLodging==null)nonblank("city")
                else require(value("city").isEmpty()||value("city").isNotBlank())
                require(code.matches(value("scenario")) || row.nativeLodging!=null&&value("scenario").isEmpty())
                require(value("status") in setOf("PLAN","CANDIDATE","CONFIRMED","CONDITIONAL") ||
                    row.nativeLodging!=null&&value("status").isEmpty())
            }
            Kind.BUDGET -> {
                require(category.matches(value("category")))
                nonblank("title")
                require(Regex("[A-Z]{3}").matches(value("currency")))
                Currency.getInstance(value("currency"))
                require(value("status") in setOf("ESTIMATE","ACTUAL","REVIEW"))
                f["quantity"] = money(value("quantity"))
                f["unit_price"] = money(value("unit_price"))
                f["exchange_rate_ils"] = money(value("exchange_rate_ils"), optional = true, positive = true)
                f["actual_amount"] = money(value("actual_amount"), optional = true)
                require(value("status") != "ACTUAL" || value("actual_amount").isNotEmpty())
            }
            Kind.CHECK -> {
                nonblank("title")
                require(value("status") in setOf("OPEN","DONE","BLOCKED"))
                require(code.matches(value("scenario")))
                if (value("due_date").isNotEmpty()) dateValue(value("due_date"))
            }
        }
        return row.copy(fields = f.toMap())
    }

    /** Keeps alternative rows separate. Overlap is surfaced for review, never resolved automatically. */
    fun validate(snapshot: Snapshot): Snapshot {
        require(code.matches(snapshot.tripUid) && snapshot.first <= snapshot.last)
        val all = Kind.entries.associateWith { kind ->
            val rows = snapshot.rows(kind)
            require(rows.size <= MAX_ROWS)
            require(rows.map(Row::uid).distinct().size == rows.size)
            require(rows.all { it.kind == kind && it.tripUid == snapshot.tripUid })
            require(rows.sumOf { row -> row.fields.values.sumOf { it.length.toLong() } } <= MAX_CHARS)
            rows.map(::normalize)
        }
        val stays = all.getValue(Kind.STAY)
        stays.filterNot(Row::deleted).forEach {
            require(dateValue(it.fields.getValue("check_in")) >= snapshot.first)
            require(dateValue(it.fields.getValue("check_out")) <= snapshot.last.plusDays(1))
        }
        val normalized = snapshot.copy(stays=stays,budget=all.getValue(Kind.BUDGET),checklist=all.getValue(Kind.CHECK))
        require(Kind.entries.sumOf { normalized.rows(it).size } <= MAX_ROWS)
        require(workbookChars(normalized) <= MAX_CHARS)
        return normalized
    }

    fun overlappingStays(snapshot: Snapshot, selectedScenario: String): List<Pair<String,String>> {
        val active = validate(snapshot).activeStays(selectedScenario).sortedBy(Row::uid)
        return active.flatMapIndexed { i, a -> active.drop(i+1).mapNotNull { b ->
            if (dateValue(a.fields.getValue("check_in")) < dateValue(b.fields.getValue("check_out")) &&
                dateValue(b.fields.getValue("check_in")) < dateValue(a.fields.getValue("check_out")))
                a.uid to b.uid else null
        } }
    }

    data class Conflict(val kind: Kind, val uid: String, val reason: String,
        val base: Row?, val local: Row?, val remote: Row?)
    data class Plan(val rows: List<Row>, val conflicts: List<Conflict>,
        val localWrites: Set<String>, val remoteWrites: Set<String>, val blockReason: String? = null) {
        val needsReview get() = conflicts.isNotEmpty() || blockReason != null
    }

    data class WorkbookPlan(val tables: Map<Kind, Plan>, val stayOverlaps: List<Pair<String,String>>,
        val blockReason: String?) {
        /** Adapters must not apply any table until the whole workbook review gate is clear. */
        val canApply get() = blockReason == null && stayOverlaps.isEmpty() && tables.values.none { it.needsReview }
        val needsReview get() = !canApply
    }

    private fun encodedChars(row: Row): Long = encode(row).sumOf { it.length.toLong() }
    private fun headerChars(extended:Boolean=false): Long = Kind.entries.sumOf { kind ->
        kind.headers.sumOf { it.length.toLong() }
    } + (if(extended)lodgingFields.sumOf{it.length.toLong()}else 0L)
    private fun metadataChars(tripUid: String, first: LocalDate, last: LocalDate, selectedScenario: String = ""): Long =
        listOf(VERSION,tripUid,first.toString(),last.toString(),selectedScenario).sumOf { it.length.toLong() }
    private fun workbookChars(snapshot: Snapshot): Long = headerChars(snapshot.stays.any{it.nativeLodging!=null}) +
        metadataChars(snapshot.tripUid,snapshot.first,snapshot.last) +
        Kind.entries.sumOf { kind -> snapshot.rows(kind).sumOf(::encodedChars) }

    /** Only this whole-workbook plan may be offered to an adapter. It combines the table
     * merges with the selected scenario, date range and aggregate limits. */
    fun mergeWorkbook(base: Snapshot, local: Snapshot, remote: Snapshot,
        first: LocalDate, last: LocalDate, selectedScenario: String): WorkbookPlan {
        require(code.matches(selectedScenario) && first <= last)
        val b=validate(base); val l=validate(local); val r=validate(remote)
        require(b.tripUid == l.tripUid && b.tripUid == r.tripUid)
        val plans=Kind.entries.associateWith { kind -> merge(kind,b.tripUid,b.rows(kind),l.rows(kind),r.rows(kind)) }
        val conflicts=Kind.entries.associateWith { kind ->
            val original = listOf(b,l,r).map { it.rows(kind).associateBy(Row::uid) }
            val candidates = plans.getValue(kind).rows.associateBy(Row::uid)
            val ids=original.flatMap { it.keys }.toSet()
            ids.associateWith { id -> (original.mapNotNull { it[id] } + listOfNotNull(candidates[id])).maxOf(::encodedChars) }
        }
        val unionCount=conflicts.values.sumOf { it.size }
        val chars=headerChars(listOf(b,l,r).any{book->book.stays.any{it.nativeLodging!=null}}) +
            maxOf(metadataChars(b.tripUid,b.first,b.last),
            metadataChars(l.tripUid,l.first,l.last),metadataChars(r.tripUid,r.first,r.last),
            metadataChars(b.tripUid,first,last,selectedScenario)) + conflicts.values.sumOf { it.values.sum() }
        fun stop(reason: String, overlaps: List<Pair<String,String>> = emptyList(), discard: Boolean = false): WorkbookPlan =
            WorkbookPlan(plans.mapValues { (_,p) ->
                p.copy(rows=if(discard) emptyList() else p.rows,
                    localWrites=emptySet(),remoteWrites=emptySet(),blockReason=p.blockReason ?: reason)
            },overlaps,reason)
        if (unionCount > MAX_ROWS || chars > MAX_CHARS || plans.values.any { it.blockReason == "WORKBOOK_LIMIT" }) {
            // Preserve the original three snapshots at the caller; never return an applicable partial union.
            return stop("WORKBOOK_LIMIT",discard=true)
        }
        if (plans.values.any { it.needsReview }) return stop("UNRESOLVED_TABLE_CONFLICT")
        val merged=Snapshot(b.tripUid,first,last,plans.getValue(Kind.STAY).rows,
            plans.getValue(Kind.BUDGET).rows,plans.getValue(Kind.CHECK).rows)
        val checked=try { validate(merged) } catch (_: RuntimeException) { return stop("INVALID_COMBINED_WORKBOOK") }
        val overlaps=overlappingStays(checked,selectedScenario)
        if (overlaps.isNotEmpty()) return stop("OVERLAPPING_STAYS",overlaps)
        return WorkbookPlan(plans,emptyList(),null)
    }

    private fun same(a: Row?, b: Row?): Boolean =
        a?.copy(revision=0) == b?.copy(revision=0)

    private fun groups(kind: Kind): List<List<String>> = when(kind) {
        Kind.STAY -> listOf(listOf("check_in","check_out","scenario"),listOf("city","area"),
            listOf("status"))
        Kind.BUDGET -> listOf(listOf("category"),listOf("title"),
            listOf("quantity","unit_price","currency","exchange_rate_ils","actual_amount","status"))
        Kind.CHECK -> kind.fields.map { listOf(it) }
    }

    /** Plan per table. Missing rows, protected stays and tombstone changes require explicit review. */
    fun merge(kind: Kind, tripUid: String, base: List<Row>, local: List<Row>, remote: List<Row>): Plan {
        require(code.matches(tripUid))
        fun index(rows: List<Row>): Map<String,Row> {
            require(rows.size <= MAX_ROWS && rows.all { it.kind == kind && it.tripUid == tripUid })
            require(rows.map(Row::uid).distinct().size == rows.size)
            return rows.map(::normalize).associateBy(Row::uid)
        }
        val b=index(base); val l=index(local); val r=index(remote)
        val ids=(b.keys+l.keys+r.keys).sorted()
        if(kind==Kind.STAY && (b.values+l.values+r.values).any{it.nativeLodging!=null}){
            // Codec admission is not approval for merging, native projection or transport.
            return Plan(emptyList(),ids.map{id->Conflict(kind,id,"LODGING_V2_REVIEW_REQUIRED",b[id],l[id],r[id])},
                emptySet(),emptySet(),"LODGING_V2_REVIEW_REQUIRED")
        }
        fun limitPlan(): Plan = Plan(emptyList(),ids.map { id ->
            Conflict(kind,id,"WORKBOOK_LIMIT",b[id],l[id],r[id])
        },emptySet(),emptySet(),"WORKBOOK_LIMIT")
        val inputChars=ids.sumOf { id -> listOfNotNull(b[id],l[id],r[id]).maxOf(::encodedChars) }
        if (ids.size > MAX_ROWS || inputChars + kind.headers.sumOf { it.length.toLong() } > MAX_CHARS)
            return limitPlan()
        val out=mutableListOf<Row>()
        val conflicts=mutableListOf<Conflict>()
        val lw=mutableSetOf<String>(); val rw=mutableSetOf<String>()
        for (id in ids) {
            val x=b[id]; val y=l[id]; val z=r[id]
            fun conflict(reason: String) { conflicts.add(Conflict(kind,id,reason,x,y,z)) }
            if (x != null && (y == null || z == null)) { conflict("MISSING_ROW"); continue }
            if (x == null && y != null && z != null && !same(y,z)) { conflict("ID_COLLISION"); continue }
            if (x != null && ((y != null && y.revision < x.revision) || (z != null && z.revision < x.revision))) {
                conflict("STALE_REVISION"); continue
            }
            val localChanged = !same(x,y)
            val remoteChanged = !same(x,z)
            if ((localChanged || remoteChanged) &&
                listOfNotNull(x,y,z).any { it.protected || it.deleted }) {
                conflict("PROTECTED_OR_TOMBSTONE"); continue
            }
            val seed = y ?: z ?: continue
            var result = seed
            if (same(y,z)) {
                result = checkNotNull(y ?: z).copy(revision=maxOf(y?.revision ?: 0,z?.revision ?: 0))
            } else if (!localChanged || y == null) {
                result=checkNotNull(z)
            } else if (!remoteChanged || z == null) {
                result=checkNotNull(y)
            } else {
                val ancestor=checkNotNull(x)
                val values=mutableMapOf<String,String>()
                var divergent=false
                for (group in groups(kind)) {
                    val before=group.map(ancestor.fields::getValue)
                    val left=group.map(y.fields::getValue)
                    val right=group.map(z.fields::getValue)
                    val chosen=when {
                        left==right -> left
                        left==before -> right
                        right==before -> left
                        else -> { divergent=true; left }
                    }
                    group.zip(chosen).forEach { (k,v) -> values[k]=v }
                }
                if (divergent) { conflict("OVERLAPPING_EDIT"); continue }
                result=seed.copy(fields=values.toMap(),revision=maxOf(y.revision,z.revision))
            }
            val needL=!same(y,result); val needR=!same(z,result)
            if (needL && needR) {
                if (result.revision == Long.MAX_VALUE) { conflict("REVISION_EXHAUSTED"); continue }
                result=result.copy(revision=result.revision+1)
            } else {
                result=result.copy(revision=maxOf(result.revision,y?.revision ?: 0,z?.revision ?: 0))
            }
            val normalized=try { normalize(result) } catch (_: RuntimeException) {
                conflict("INVALID_MERGED_ROW"); continue
            }
            out.add(normalized)
            if (needL) lw.add(id)
            if (needR) rw.add(id)
        }
        val candidateIndex=out.associateBy(Row::uid)
        val combinedChars=ids.sumOf { id -> listOfNotNull(b[id],l[id],r[id],candidateIndex[id]).maxOf(::encodedChars) }
        if (combinedChars + kind.headers.sumOf { it.length.toLong() } > MAX_CHARS) return limitPlan()
        return Plan(out,conflicts,lw,rw)
    }
}
