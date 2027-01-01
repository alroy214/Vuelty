package com.vuelty.travel

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/** Lossless, bounded full-trip CSV interchange. No storage, effects, or authorization.
 * Use the same canonical typed validation as Sheets/XLSX; style is reconstructed from category/color_hex.
 * Empty applicable cells follow that schema (nullable clock/end/amount vs literal empty text);
 * columns not applicable to a record kind must be empty. Text is never interpreted as a formula.
 */
internal object TripSyncCsv {
    const val MAX_BYTES = 5_000_000
    private const val MAX_LOGICAL_BYTES = DriveTripSyncSchema.MAX_TABLE_CHARS
    private const val MAX_ROWS = DriveTripSyncSchema.MAX_EVENTS + 2 // header + Trip + all kinds
    private const val MAX_FIELD = 8192
    private const val ESCAPE = "VUELTY_TEXT:"
    private const val MAX_WIRE_FIELD = MAX_FIELD + 12
    val header = listOf("record_kind", "schema_version", "trip_uid", "title", "start_date", "end_date",
        "destination", "traveler_count", "budget_amount", "currency", "selected_scenario", "event_uid",
        "start_time", "start_tz", "end_time", "end_tz", "category", "color_hex", "city", "location", "notes",
        "status", "time_precision", "scenario", "include_default", "revision", "activity_type", "start_offset",
        "end_offset", "locked", "deleted", "stay_uid", "check_in", "check_out", "area", "budget_uid",
        "quantity", "unit_price", "exchange_rate_ils", "actual_amount", "check_uid", "due_date")
    val lodgingHeader get() = header + TripSyncExtras.lodgingFields
    private const val TRIP = "Trip"
    private const val EVENT = "Event"
    private val kinds = linkedMapOf("Stay" to TripSyncExtras.Kind.STAY,
        "Budget" to TripSyncExtras.Kind.BUDGET, "Checklist" to TripSyncExtras.Kind.CHECK)
    private val columns = linkedMapOf(TRIP to DriveTripSyncSchema.tripHeaders,
        EVENT to DriveTripSyncSchema.eventHeaders).apply { kinds.forEach { (name, kind) -> put(name, kind.headers) } }
    init {
        require(header.size == header.toSet().size)
        require(header.toSet() == setOf("record_kind") + columns.values.flatten())
    }

    private fun bytes(value: String): ByteArray {
        val encoded = StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(value))
        return ByteArray(encoded.remaining()).also { encoded.get(it) }
    }
    private fun text(raw: ByteArray): String {
        require(raw.size in 1..MAX_BYTES) { "CSV byte limit" }
        return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(raw)).toString().removePrefix("\uFEFF")
    }
    // Prefix literal dangerous cells, including whitespace/control/format + a potential formula,
    // full-width formula introducers and a literal existing escape marker. Excel sees ordinary text.
    // Signed offsets are also escaped and restored as typed offsets. Prefix never executes a formula.
    private fun needsEscape(value: String): Boolean {
        val first = value.firstOrNull() ?: return false
        return value.startsWith(ESCAPE) || first in "=+-@＝＋－＠'" || first.isWhitespace() ||
            first.isISOControl() || Character.getType(first) == Character.FORMAT.toInt() || Character.isSpaceChar(first)
    }
    private fun safe(value: String): String {
        require(value.length <= MAX_FIELD && '\u0000' !in value) { "CSV field limit or NUL" }
        return if (needsEscape(value)) ESCAPE + value else value
    }
    private fun restore(value: String): String {
        val decoded = if (value.startsWith(ESCAPE)) value.removePrefix(ESCAPE) else value
        require(safe(decoded) == value) { "Unescaped formula-like or malformed escaped cell" }
        return decoded
    }
    private fun quote(value: String) = "\"" + value.replace("\"", "\"\"") + "\""

    private fun union(wireHeader:List<String>,kind: String, fields: List<String>, values: List<String>): List<String> {
        require(fields.size == values.size)
        val cells = fields.zip(values).toMap()
        return wireHeader.map { if (it == "record_kind") kind else cells[it].orEmpty() }
    }
    private fun rows(workbook: TripSyncIntegration.Workbook,wireHeader:List<String>): List<List<String>> {
        DriveTripSyncSchema.validate(workbook.core)
        val extras = TripSyncExtras.validate(workbook.extras)
        val trip = workbook.core.trip
        require(trip.tripUid == extras.tripUid && trip.startDate == extras.first && trip.endDate == extras.last)
        require(workbook.core.events.size + kinds.values.sumOf { extras.rows(it).size } <= DriveTripSyncSchema.MAX_EVENTS)
        return buildList {
            add(union(wireHeader,TRIP, DriveTripSyncSchema.tripHeaders, DriveTripSyncSchema.encodeTrip(trip.normalized())))
            workbook.core.events.sortedBy { it.eventUid }.forEach {
                add(union(wireHeader,EVENT, DriveTripSyncSchema.eventHeaders, DriveTripSyncSchema.encodeEvent(it)))
            }
            kinds.forEach { (name, kind) -> extras.rows(kind).sortedBy { it.uid }.forEach {
                add(union(wireHeader,name,TripSyncExtras.rowHeaders(it),TripSyncExtras.encode(it)))
            } }
        }
    }
    private fun bound(wireHeader:List<String>,rows: List<List<String>>) {
        require(rows.size in 1 until MAX_ROWS)
        val count = wireHeader.sumOf { bytes(it).size.toLong() } + rows.sumOf { row ->
            require(row.size == wireHeader.size)
            row.sumOf { value ->
                require(value.length <= MAX_FIELD && '\u0000' !in value)
                bytes(value).size.toLong()
            }
        }
        require(count <= MAX_LOGICAL_BYTES) { "CSV logical workbook limit" }
    }

    /** Deterministic UTF-8 BOM and CRLF, RFC4180 quotes/doubled quotes; all cells are literals. */
    fun encode(workbook: TripSyncIntegration.Workbook): ByteArray {
        val wireHeader=if(workbook.extras.stays.any{it.nativeLodging!=null})lodgingHeader else header
        val rows = rows(workbook,wireHeader)
        bound(wireHeader,rows)
        val result = buildString {
            append('\uFEFF')
            append(wireHeader.joinToString(",", transform = ::quote)); append("\r\n")
            rows.forEach { row -> append(row.joinToString(",") { quote(safe(it)) }); append("\r\n") }
        }
        return bytes(result).also { require(it.size <= MAX_BYTES) }
    }

    /** Strict quote framing, CRLF or LF records, optional UTF-8 BOM, preserved quoted multiline cells.
     * A bare CR outside quotes, stray quote, trailing junk or empty physical row is rejected.
     * Core schema intentionally rejects CR inside its textual fields instead of silently normalizing it.
     */
    private fun parse(raw: String): List<List<String>> {
        val out = mutableListOf<List<String>>()
        val row = mutableListOf<String>()
        val field = StringBuilder()
        var state = 0 // 0 starting field; 1 unquoted; 2 quoted; 3 just closed quote
        var width=lodgingHeader.size
        fun append(ch: Char) {
            require(ch != '\u0000' && field.length < MAX_WIRE_FIELD) { "CSV field limit or NUL" }
            field.append(ch)
        }
        fun finishField() {
            require(row.size < width) { "Too many CSV columns" }
            row.add(field.toString()); field.setLength(0); state = 0
        }
        fun finishRow() {
            finishField()
            if(out.isEmpty()){
                require(row==header||row==lodgingHeader){"Exact CSV header required"}
                width=row.size
            }
            require(row.size == width && out.size < MAX_ROWS) { "CSV record width/count" }
            out.add(row.toList()); row.clear()
        }
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (state == 2) {
                if (ch == '"') {
                    if (i + 1 < raw.length && raw[i + 1] == '"') { append('"'); i += 2; continue }
                    state = 3
                } else append(ch)
                i++; continue
            }
            when (ch) {
                '"' -> { require(state == 0) { "Stray CSV quote" }; state = 2 }
                ',' -> finishField()
                '\r' -> { require(i + 1 < raw.length && raw[i + 1] == '\n') { "Bare CSV CR" }; finishRow(); i++ }
                '\n' -> finishRow()
                else -> { require(state != 3) { "Trailing data after CSV quote" }; append(ch); state = 1 }
            }
            i++
        }
        require(state != 2) { "Unclosed CSV quote" }
        if (state != 0 || row.isNotEmpty()) finishRow()
        require(out.isNotEmpty()) { "Exact CSV header required" }
        return out
    }

    /** Imports one literal workbook; no partial results or implicit event booking. */
    fun decode(raw: ByteArray): TripSyncIntegration.Workbook {
        val parsed=parse(text(raw))
        val wireHeader=parsed.first()
        val all=parsed.drop(1).map{row->row.map(::restore)}
        bound(wireHeader,all)
        val byKind = linkedMapOf<String, MutableList<List<String>>>()
        all.forEach { row ->
            val fields = wireHeader.zip(row).toMap()
            val kind = fields.getValue("record_kind")
            val standard = requireNotNull(columns[kind]) { "Unknown CSV record kind" }
            val applicable=if(kind=="Stay"&&wireHeader==lodgingHeader)TripSyncExtras.lodgingHeaders else standard
            val version=fields.getValue("schema_version")
            require(version==DriveTripSyncSchema.VERSION ||
                kind=="Stay"&&wireHeader==lodgingHeader&&version==TripSyncExtras.LODGING_VERSION)
            require(wireHeader.all { it == "record_kind" || it in applicable || fields.getValue(it).isEmpty() }) {
                "Unexpected nonempty CSV cell for record kind"
            }
            byKind.getOrPut(kind) { mutableListOf() }.add(applicable.map(fields::getValue))
        }
        val trip = requireNotNull(byKind[TRIP]).single()
        val core = DriveTripSyncSchema.decode(DriveTripSyncSchema.tripHeaders, trip,
            DriveTripSyncSchema.eventHeaders, byKind[EVENT].orEmpty())
        fun extra(name: String): List<TripSyncExtras.Row> {
            val kind = kinds.getValue(name)
            val fields=if(name=="Stay"&&wireHeader==lodgingHeader)TripSyncExtras.lodgingHeaders else kind.headers
            return TripSyncExtras.decode(kind,fields,byKind[name].orEmpty())
        }
        val extras = TripSyncExtras.validate(TripSyncExtras.Snapshot(core.trip.tripUid, core.trip.startDate,
            core.trip.endDate, extra("Stay"), extra("Budget"), extra("Checklist")))
        return TripSyncIntegration.Workbook(core, extras)
    }
}
