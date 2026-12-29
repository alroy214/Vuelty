package com.vuelty.travel

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.math.BigDecimal
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.Locale
import javax.net.ssl.HttpsURLConnection

internal const val VUELTY_SELECTED_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"
internal class GoogleSheetsReadFailure(val reason: String) : IOException(reason)
internal data class GoogleSheetsReadRequest(val uri: URI)
internal data class GoogleSheetsReadResponse(val status: Int, val body: JSONObject = JSONObject())
internal fun interface GoogleSheetsReadTransport {
    fun exchange(request: GoogleSheetsReadRequest, accessToken: String): GoogleSheetsReadResponse
}

/** A bounded read-only native-Sheets adapter. Call explicitly on an IO dispatcher after an actual
 * Android account/authorization flow and native Picker result. No account discovery, token storage,
 * background refresh, file writes, Calendar changes or production activation. Picker proof is not
 * supplied by this factory: the integrating UI must bind the actual result and current owner.
 * Google Drive verifies file access separately on every read. Sheets has no documented CAS across
 * collaborator edits; conditionalRemoteWrite MUST remain false. See transport integration notes.
 */
internal class GoogleSheetsReadSession private constructor(
    private val binding: TripSyncIntegration.Binding,
    private val transport: GoogleSheetsReadTransport,
    token: String,
) {
    @Volatile private var accessToken: String? = token
    fun disconnect() { accessToken = null }
    val conditionalRemoteWrite: Boolean get() = false

    data class Read(val remote: TripSyncIntegration.Remote, val binding: TripSyncIntegration.Binding,
        val driveVersion: String, val literalSha256: String)
    private data class Grid(val title: String, val id: Int, val rows: Int, val cols: Int)
    private data class Table(val grid: Grid, val header: List<String>, val rows: List<List<String>>)
    private val headers = linkedMapOf(
        "Trip" to DriveTripSyncSchema.tripHeaders,
        "Vuelty Sync" to DriveTripSyncSchema.eventHeaders,
        "Stays" to TripSyncExtras.Kind.STAY.headers,
        "Budget" to TripSyncExtras.Kind.BUDGET.headers,
        "Checklist" to TripSyncExtras.Kind.CHECK.headers,
    )

    private fun ensureCurrent(expectedToken: String, currentBinding: () -> TripSyncIntegration.Binding?) {
        demand(accessToken == expectedToken && currentBinding() == binding, "SELECTION_CHANGED")
    }
    @Synchronized fun readOnTap(currentBinding: () -> TripSyncIntegration.Binding?): Read {
        val token = accessToken ?: stop("DISCONNECTED")
        fun get(uri: URI): JSONObject {
            ensureCurrent(token, currentBinding)
            val response = try { transport.exchange(GoogleSheetsReadRequest(uri), token) }
                catch (e: GoogleSheetsReadFailure) { throw e }
                catch (_: IOException) { throw GoogleSheetsReadFailure("TRANSPORT_FAILED") }
            ensureCurrent(token, currentBinding)
            when (response.status) {
                200 -> Unit
                401 -> stop("AUTHORIZATION_EXPIRED")
                403, 404 -> stop("SELECTED_FILE_ACCESS_DENIED")
                429 -> stop("QUOTA_LIMIT")
                else -> stop("HTTP_READ_FAILED")
            }
            demand(response.body.toString().length <= MAX_RESPONSE, "RESPONSE_LIMIT")
            return response.body
        }
        try {
            val before = driveVersion(get(driveUri(binding.selectedFileId)))
            val metadata = get(sheetsUri(binding.selectedFileId, emptyList()))
            val grid = grids(metadata, allTabs = true)
            demand(grid.keys.containsAll(headers.keys), "REQUIRED_SHEET_MISSING")
            val owned = headers.keys.map { grid.getValue(it) }
            for (sheet in owned) demand(sheet.rows in 1..MAX_GRID_ROWS &&
                sheet.cols in headers.getValue(sheet.title).size..MAX_GRID_COLS, "OWNED_GRID_LIMIT")
            // Read the ENTIRE bounded grid of each owned sheet once, including all trailing columns
            // and rows, so a second data block cannot be silently truncated. Other tabs' values are absent.
            val raw = get(sheetsUri(binding.selectedFileId, owned.map {
                "'" + it.title + "'!A1:" + column(it.cols) + it.rows
            }))
            val actual = grids(raw, allTabs = false)
            demand(actual == owned.associateBy { it.title }, "SHEET_SHAPE_CHANGED")
            val tables = linkedMapOf<String, Table>()
            var aggregateRows = 0L; var aggregateBytes = 0L
            val sheets = raw.array("sheets")
            for (i in 0 until sheets.length()) {
                val sheet = sheets.objectAt(i)
                val title = sheet.obj("properties").string("title")
                val table = parseTable(sheet, actual.getValue(title), headers.getValue(title))
                demand(tables.put(title, table) == null, "DUPLICATE_SHEET")
                if (title != "Trip") aggregateRows += table.rows.size
                aggregateBytes += (listOf(table.header) + table.rows).sumOf { r ->
                    r.sumOf { it.toByteArray(Charsets.UTF_8).size.toLong() }
                }
            }
            demand(tables.keys == headers.keys && aggregateRows <= DriveTripSyncSchema.MAX_EVENTS &&
                aggregateBytes <= DriveTripSyncSchema.MAX_TABLE_CHARS, "WORKBOOK_LIMIT")
            val trip = tables.getValue("Trip"); val events = tables.getValue("Vuelty Sync")
            demand(trip.rows.size == 1, "TRIP_ROW_COUNT")
            val core = DriveTripSyncSchema.decode(trip.header, trip.rows.single(), events.header, events.rows)
            demand(core.trip.tripUid == binding.tripUid, "FOREIGN_TRIP")
            fun rows(title: String, kind: TripSyncExtras.Kind) = tables.getValue(title).let {
                TripSyncExtras.decode(kind, it.header, it.rows)
            }
            val extras = TripSyncExtras.validate(TripSyncExtras.Snapshot(core.trip.tripUid, core.trip.startDate,
                core.trip.endDate, rows("Stays", TripSyncExtras.Kind.STAY), rows("Budget", TripSyncExtras.Kind.BUDGET),
                rows("Checklist", TripSyncExtras.Kind.CHECK)))
            val digest = fingerprint(tables)
            // Drive version is monotonic, including invisible changes. It is a read fence, NOT a write precondition.
            val after = driveVersion(get(driveUri(binding.selectedFileId)))
            demand(before == after, "REMOTE_CHANGED_DURING_READ")
            ensureCurrent(token, currentBinding)
            return Read(TripSyncIntegration.Remote(binding.selectedFileId, binding.format, "drive:" + after + ":" + digest,
                TripSyncIntegration.Workbook(core, extras)), binding, after, digest)
        } catch (e: GoogleSheetsReadFailure) { throw e }
        catch (_: org.json.JSONException) { stop("INVALID_RESPONSE") }
        catch (_: RuntimeException) { stop("INVALID_WORKBOOK") }
    }

    private fun driveVersion(data: JSONObject): String {
        demand(data.string("id") == binding.selectedFileId && data.string("mimeType") == NATIVE_SHEET &&
            data.opt("trashed") == false && data.opt("isAppAuthorized") == true, "FILE_NOT_AUTHORIZED_NATIVE_SHEET")
        val version = data.string("version")
        demand(version.matches(Regex("[1-9][0-9]{0,18}")), "MISSING_DRIVE_VERSION")
        return version
    }
    private fun grids(root: JSONObject, allTabs: Boolean): Map<String, Grid> {
        demand(root.string("spreadsheetId") == binding.selectedFileId, "WRONG_SPREADSHEET")
        val list = root.array("sheets")
        demand(list.length() in 1..MAX_TABS, "SHEET_COUNT_LIMIT")
        val out = linkedMapOf<String, Grid>(); val ids = mutableSetOf<Int>(); val names = mutableSetOf<String>()
        for (i in 0 until list.length()) {
            val sheet = list.objectAt(i); val p = sheet.obj("properties")
            val title = p.string("title"); val id = p.int("sheetId")
            demand(title.length in 1..100 && id >= 0 && ids.add(id) && names.add(title.lowercase(Locale.ROOT)), "DUPLICATE_OR_INVALID_SHEET")
            if (title !in headers) {
                demand(allTabs && !sheet.has("data"), "UNEXPECTED_SHEET_DATA")
                continue
            }
            demand(p.string("sheetType") == "GRID", "UNSUPPORTED_SHEET_TYPE")
            val shape = p.obj("gridProperties")
            val rowCount = shape.int("rowCount"); val columnCount = shape.int("columnCount")
            demand(allTabs == !sheet.has("data"), "UNEXPECTED_GRID_DATA")
            out[title] = Grid(title, id, rowCount, columnCount)
        }
        return out
    }
    private fun parseTable(sheet: JSONObject, grid: Grid, header: List<String>): Table {
        val data = sheet.array("data")
        demand(data.length() == 1, "EXPECTED_ONE_GRID_RANGE")
        val block = data.objectAt(0)
        demand(block.intOrZero("startRow") == 0 && block.intOrZero("startColumn") == 0, "GRID_RANGE_SHIFTED")
        val rows = block.array("rowData")
        demand(rows.length() in 1..grid.rows, "ROW_RANGE_LIMIT")
        val result = mutableListOf<List<String>>(); var gap = false
        for (r in 0 until rows.length()) {
            val row = rows.objectAt(r)
            val values = if (row.has("values")) row.array("values") else JSONArray()
            demand(values.length() <= grid.cols, "COLUMN_RANGE_LIMIT")
            val cells = MutableList(header.size) { "" }
            for (c in 0 until values.length()) {
                val entry = values.objectAt(c)
                val text = literal(entry, if (c < header.size && r != 0) header[c] else null)
                demand(c < header.size || text.isEmpty(), "EXTRA_OWNED_COLUMN")
                if (c < header.size) cells[c] = text
            }
            if (r == 0) demand(cells == header, "EXACT_HEADER_REQUIRED")
            else if (cells.all(String::isEmpty)) gap = true
            else {
                demand(!gap && result.size < DriveTripSyncSchema.MAX_EVENTS, "GAP_OR_ROW_LIMIT")
                result += cells.toList()
            }
        }
        return Table(grid, header, result.toList())
    }
    private fun literal(cell: JSONObject, header: String?): String {
        demand(cell.keys().asSequence().all { it == "userEnteredValue" }, "UNEXPECTED_CELL_METADATA")
        if (!cell.has("userEnteredValue")) return ""
        val value = cell.obj("userEnteredValue")
        if (value.length() == 0) return ""
        demand(value.length() == 1, "MULTIPLE_CELL_VALUES")
        val kind = value.keys().next()
        val raw = value.opt(kind)
        val text = when (kind) {
            "stringValue" -> {
                demand(raw is String, "RAW_TEXT_REQUIRED")
                val s = raw as String
                demand(s.isEmpty() || header == null || header !in numeric && header !in bools, "RAW_NUMERIC_OR_BOOLEAN_REQUIRED")
                s
            }
            "boolValue" -> { demand(header != null && header in bools && raw is Boolean, "RAW_BOOLEAN_REQUIRED"); raw.toString() }
            "numberValue" -> {
                demand(header != null && header in numeric && raw is Number, "RAW_NUMERIC_REQUIRED")
                val n = BigDecimal(raw.toString()).stripTrailingZeros()
                demand(n.signum() >= 0 && n.precision() <= 15 && n.precision() - n.scale() <= 15 && n.scale() <= 6,
                    "NUMERIC_PRECISION_LIMIT")
                demand(header == null || header !in integers || n.scale() <= 0, "RAW_INTEGER_REQUIRED")
                n.toPlainString()
            }
            else -> stop("FORMULA_OR_UNSUPPORTED_CELL")
        }
        demand(text.length <= 8192 && '\u0000' !in text, "CELL_LIMIT")
        return text
    }
    private fun fingerprint(tables: Map<String, Table>): String {
        val hash = MessageDigest.getInstance("SHA-256")
        fun put(value: String) {
            val b = value.toByteArray(Charsets.UTF_8)
            hash.update(byteArrayOf((b.size ushr 24).toByte(), (b.size ushr 16).toByte(), (b.size ushr 8).toByte(), b.size.toByte()))
            hash.update(b)
        }
        put("vuelty-native-sheets-read/1"); put(binding.selectedFileId)
        for (title in headers.keys) {
            val t = tables.getValue(title)
            listOf(title, t.grid.id.toString(), t.grid.rows.toString(), t.grid.cols.toString(), t.rows.size.toString()).forEach(::put)
            t.header.forEach(::put); t.rows.forEach { it.forEach(::put) }
        }
        return hash.digest().joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }
    }
    companion object {
        private val id = Regex("[A-Za-z0-9_-]{1,200}")
        private val key = Regex("[A-Za-z0-9][A-Za-z0-9_.:@-]{0,127}")
        /** Only call with the exact Picker result, matching selection nonce and actual grant scopes.
         * No caller-supplied boolean proves authorization; the real Drive request verifies app authorization. */
        fun fromPickerConsent(binding: TripSyncIntegration.Binding, pickedFileId: String, pickerNonce: String,
            grantedScopes: Set<String>, accessToken: String,
            transport: GoogleSheetsReadTransport = GoogleSheetsHttps): GoogleSheetsReadSession {
            require(binding.format == TripSyncIntegration.Format.GOOGLE_SHEETS && id.matches(binding.selectedFileId) &&
                key.matches(binding.tripUid) && key.matches(binding.selectionNonce) && pickedFileId == binding.selectedFileId &&
                pickerNonce == binding.selectionNonce && grantedScopes == setOf(VUELTY_SELECTED_FILE_SCOPE))
            require(accessToken.isNotBlank() && accessToken.length <= 4096 && accessToken.none { it.isWhitespace() || it.isISOControl() })
            return GoogleSheetsReadSession(binding, transport, accessToken)
        }
    }
}

private const val NATIVE_SHEET = "application/vnd.google-apps.spreadsheet"
private const val MAX_GRID_ROWS = 1200
private const val MAX_GRID_COLS = 64
private const val MAX_TABS = 64
private const val MAX_RESPONSE = 8 * 1024 * 1024
private val numeric = setOf("traveler_count", "budget_amount", "revision", "quantity", "unit_price", "exchange_rate_ils", "actual_amount")
private val integers = setOf("traveler_count", "revision")
private val bools = setOf("include_default", "locked", "deleted")
private fun stop(reason: String): Nothing = throw GoogleSheetsReadFailure(reason)
private fun demand(ok: Boolean, reason: String) { if (!ok) stop(reason) }
private fun JSONObject.obj(name: String) = opt(name) as? JSONObject ?: stop("EXPECTED_OBJECT")
private fun JSONObject.array(name: String) = opt(name) as? JSONArray ?: stop("EXPECTED_ARRAY")
private fun JSONArray.objectAt(index: Int) = opt(index) as? JSONObject ?: stop("EXPECTED_OBJECT")
private fun JSONObject.string(name: String) = opt(name) as? String ?: stop("EXPECTED_STRING")
private fun JSONObject.int(name: String): Int {
    val n = opt(name) as? Number ?: stop("EXPECTED_INTEGER")
    val i = n.toLong(); demand(i in 0..Int.MAX_VALUE.toLong() && n.toDouble() == i.toDouble(), "EXPECTED_INTEGER")
    return i.toInt()
}
private fun JSONObject.intOrZero(name: String) = if (has(name)) int(name) else 0
private fun column(number: Int): String {
    var n = number; var out = ""
    while (n > 0) { n--; out = ('A' + (n % 26)).toString() + out; n /= 26 }
    return out
}
private fun encoded(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
private const val PROPERTIES = "properties(sheetId,title,sheetType,gridProperties(rowCount,columnCount))"
private fun driveUri(id: String) = URI.create("https://www.googleapis.com/drive/v3/files/" + id +
    "?fields=" + encoded("id,mimeType,trashed,isAppAuthorized,version"))
private fun sheetsUri(id: String, ranges: List<String>): URI {
    val fields = if (ranges.isEmpty()) "spreadsheetId,sheets(" + PROPERTIES + ")"
        else "spreadsheetId,sheets(" + PROPERTIES + ",data(startRow,startColumn,rowData(values(userEnteredValue))))"
    val query = "fields=" + encoded(fields) + ranges.joinToString("") { "&ranges=" + encoded(it) }
    return URI.create("https://sheets.googleapis.com/v4/spreadsheets/" + id + "?" + query)
}
private object GoogleSheetsHttps : GoogleSheetsReadTransport {
    override fun exchange(request: GoogleSheetsReadRequest, accessToken: String): GoogleSheetsReadResponse {
        val uri = request.uri
        require(uri.scheme == "https" && uri.fragment == null && uri.userInfo == null &&
            ((uri.rawAuthority == "www.googleapis.com" && uri.rawPath.matches(Regex("/drive/v3/files/[A-Za-z0-9_-]{1,200}"))) ||
             (uri.rawAuthority == "sheets.googleapis.com" && uri.rawPath.matches(Regex("/v4/spreadsheets/[A-Za-z0-9_-]{1,200}")))))
        val connection = uri.toURL().openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false; connection.useCaches = false
            connection.connectTimeout = 8_000; connection.readTimeout = 8_000
            connection.requestMethod = "GET"
            connection.setRequestProperty("Authorization", "Bearer " + accessToken)
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Cache-Control", "no-cache")
            val status = connection.responseCode
            if (status != 200) return GoogleSheetsReadResponse(status)
            val bytes = connection.inputStream.use { input ->
                val out = ByteArrayOutputStream(); val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer); if (count < 0) break
                    demand(out.size() + count <= MAX_RESPONSE, "RESPONSE_LIMIT")
                    out.write(buffer, 0, count)
                }
                out.toByteArray()
            }
            val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(bytes)).toString()
            return GoogleSheetsReadResponse(status, JSONObject(text))
        } finally { connection.disconnect() }
    }
}
