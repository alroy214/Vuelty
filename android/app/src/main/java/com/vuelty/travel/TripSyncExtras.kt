package com.vuelty.travel

import java.math.BigDecimal
import java.time.LocalDate
import java.util.Currency

/** Pure companion to the trip/event contract. Does not perform booking, storage, or transport. */
internal object TripSyncExtras {
    const val VERSION = "vuelty-sync-proposal/1"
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

    data class Row(val kind: Kind, val tripUid: String, val uid: String,
        val fields: Map<String,String>, val revision: Long, val deleted: Boolean) {
        val protected get() = kind == Kind.STAY && fields["status"] == "CONFIRMED"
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
            return stays.filter { !it.deleted && (it.fields["scenario"] == "ALL" ||
                it.fields["scenario"] == scenario) }
        }
        fun activeChecklist(scenario: String): List<Row> {
            require(code.matches(scenario))
            return checklist.filter { !it.deleted && (it.fields["scenario"] == "ALL" ||
                it.fields["scenario"] == scenario) }
        }
    }

    fun decode(kind: Kind, header: List<String>, cells: List<List<String>>): List<Row> {
        require(header.size == kind.headers.size && header.toSet() == kind.headers.toSet())
        require(cells.size <= MAX_ROWS && cells.all { it.size == header.size })
        require(cells.sumOf { row -> row.sumOf { it.length.toLong() } } <= MAX_CHARS)
        return cells.map { values ->
            val map = header.zip(values).toMap()
            require(map.getValue("schema_version") == VERSION)
            val revision = map.getValue("revision")
            require(rev.matches(revision))
            val deleted = when(map.getValue("deleted")) {
                "true","TRUE" -> true
                "false","FALSE" -> false
                else -> throw IllegalArgumentException("Invalid deletion flag")
            }
            normalize(Row(kind,map.getValue("trip_uid"),map.getValue(kind.uid),
                kind.fields.associateWith { map.getValue(it) },revision.toLong(),deleted))
        }.also { require(it.map(Row::uid).distinct().size == it.size) }
    }
    fun encode(row: Row): List<String> = normalize(row).let { r ->
        listOf(VERSION,r.tripUid,r.uid) + r.kind.fields.map(r.fields::getValue) +
            listOf(r.revision.toString(),r.deleted.toString())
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
        val f = row.fields.toMutableMap()
        fun value(key: String) = f.getValue(key)
        fun nonblank(key: String) { require(value(key).isNotBlank()) }
        when (row.kind) {
            Kind.STAY -> {
                require(dateValue(value("check_in")) < dateValue(value("check_out")))
                nonblank("city")
                require(code.matches(value("scenario")))
                require(value("status") in setOf("PLAN","CANDIDATE","CONFIRMED","CONDITIONAL"))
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
        return snapshot.copy(stays=stays,budget=all.getValue(Kind.BUDGET),checklist=all.getValue(Kind.CHECK))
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
        val localWrites: Set<String>, val remoteWrites: Set<String>) {
        val needsReview get() = conflicts.isNotEmpty()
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
        require(ids.size <= MAX_ROWS)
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
        return Plan(out,conflicts,lw,rw)
    }
}
