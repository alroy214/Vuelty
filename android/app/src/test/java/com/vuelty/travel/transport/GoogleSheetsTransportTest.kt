package com.vuelty.travel

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GoogleSheetsTransportTest {
    private val binding = TripSyncIntegration.Binding("fixture-trip", "fixture-file", TripSyncIntegration.Format.GOOGLE_SHEETS, "fixture-nonce")
    private val heads = linkedMapOf("Trip" to DriveTripSyncSchema.tripHeaders, "Vuelty Sync" to DriveTripSyncSchema.eventHeaders,
        "Stays" to TripSyncExtras.Kind.STAY.headers, "Budget" to TripSyncExtras.Kind.BUDGET.headers, "Checklist" to TripSyncExtras.Kind.CHECK.headers)
    private fun obj(vararg fields: Pair<String, Any>) = JSONObject().apply { fields.forEach { put(it.first, it.second) } }
    private fun arr(values: List<Any>) = JSONArray().apply { values.forEach { put(it) } }
    private fun cell(value: Any) = obj("userEnteredValue" to obj((when (value) {
        is Boolean -> "boolValue"; is Number -> "numberValue"; else -> "stringValue"
    }) to value))
    private fun row(values: List<Any>) = obj("values" to arr(values.map(::cell)))
    private fun drive(version: String = "7", authorized: Boolean = true) = obj("id" to "fixture-file",
        "mimeType" to "application/vnd.google-apps.spreadsheet", "trashed" to false, "isAppAuthorized" to authorized, "version" to version)
    private fun fixture(data: Boolean, title: String = "Fixture trip", mutateTrip: (JSONArray) -> Unit = {}): JSONObject {
        val sheets = heads.entries.mapIndexed { i, (name, header) ->
            val sheet = obj("properties" to obj("sheetId" to i, "title" to name, "sheetType" to "GRID",
                "gridProperties" to obj("rowCount" to 4, "columnCount" to header.size + 1)))
            if (data) {
                val rows = JSONArray().put(row(header))
                if (name == "Trip") {
                    val vals = listOf("fixture-trip", title, "2027-02-01", "2027-02-02", "Madrid", 2, 31.5, "EUR", "DEFAULT", DriveTripSyncSchema.VERSION)
                    val trip = row(vals); mutateTrip(trip.getJSONArray("values")); rows.put(trip)
                }
                sheet.put("data", JSONArray().put(obj("rowData" to rows)))
            }
            sheet
        }
        return obj("spreadsheetId" to "fixture-file", "sheets" to arr(sheets))
    }
    private class Fake(val replies: List<GoogleSheetsReadResponse>) : GoogleSheetsReadTransport {
        val calls = mutableListOf<GoogleSheetsReadRequest>()
        override fun exchange(request: GoogleSheetsReadRequest, accessToken: String): GoogleSheetsReadResponse {
            assertEquals("synthetic-token", accessToken); calls += request
            return replies[calls.lastIndex]
        }
    }
    private fun ok(value: JSONObject) = GoogleSheetsReadResponse(200, value)
    private fun fake(raw: JSONObject = fixture(true), before: JSONObject = drive(), after: JSONObject = drive()): Fake = Fake(listOf(ok(before), ok(fixture(false)), ok(raw), ok(after)))
    private fun session(transport: Fake) = GoogleSheetsReadSession.fromPickerConsent(binding, binding.selectedFileId,
        binding.selectionNonce, setOf(VUELTY_SELECTED_FILE_SCOPE), "synthetic-token", transport)
    private fun expect(reason: String, block: () -> Unit) { try { block(); fail("Expected " + reason) }
        catch (e: GoogleSheetsReadFailure) { assertEquals(reason, e.reason) } }
    @Test fun fourReadsExactPathAndStableDigest() {
        val f = fake(); val s = session(f); val result = s.readOnTap { binding }
        assertEquals(4, f.calls.size); assertEquals(binding, result.binding); assertEquals("7", result.driveVersion)
        assertEquals("fixture-trip", result.remote.workbook.core.trip.tripUid); assertEquals("Fixture trip", result.remote.workbook.core.trip.title)
        assertEquals("drive:7:" + result.literalSha256, result.remote.versionToken); assertTrue(result.literalSha256.matches(Regex("[0-9a-f]{64}")))
        assertFalse(s.conditionalRemoteWrite)
        assertEquals(result.literalSha256, session(fake()).readOnTap { binding }.literalSha256)
        assertNotEquals(result.literalSha256, session(fake(fixture(true, "Edited"))).readOnTap { binding }.literalSha256)
        assertEquals(listOf("www.googleapis.com", "sheets.googleapis.com", "sheets.googleapis.com", "www.googleapis.com"), f.calls.map { it.uri.host })
        assertEquals(listOf("/drive/v3/files/fixture-file", "/v4/spreadsheets/fixture-file", "/v4/spreadsheets/fixture-file", "/drive/v3/files/fixture-file"), f.calls.map { it.uri.path })
        assertFalse(f.calls[1].uri.query.contains("ranges=")); assertTrue(f.calls[2].uri.query.contains("userEnteredValue")); assertEquals(5, f.calls[2].uri.query.split('&').count { it.startsWith("ranges=") })
        assertTrue(f.calls.none { it.uri.toString().contains("synthetic-token") })
    }
    @Test fun selectionAndPermissionFailBeforeReading() {
        val f = fake(); val s = session(f)
        expect("SELECTION_CHANGED") { s.readOnTap { null } }; assertTrue(f.calls.isEmpty())
        s.disconnect(); expect("DISCONNECTED") { s.readOnTap { binding } }; assertTrue(f.calls.isEmpty())
        for (scope in listOf(emptySet(), setOf(VUELTY_SELECTED_FILE_SCOPE, "broad"))) {
            try { GoogleSheetsReadSession.fromPickerConsent(binding, "fixture-file", "fixture-nonce", scope, "synthetic-token", f); fail() }
            catch (_: IllegalArgumentException) { }
        }
        try { GoogleSheetsReadSession.fromPickerConsent(binding, "other-file", "fixture-nonce", setOf(VUELTY_SELECTED_FILE_SCOPE), "synthetic-token", f); fail() }
        catch (_: IllegalArgumentException) { }
        val denied = fake(before = drive(authorized = false)); expect("FILE_NOT_AUTHORIZED_NATIVE_SHEET") { session(denied).readOnTap { binding } }; assertEquals(1, denied.calls.size)
    }
    @Test fun remoteVersionChangeAndQuotaAreNotSilentRetries() {
        val changed = fake(after = drive("8")); expect("REMOTE_CHANGED_DURING_READ") { session(changed).readOnTap { binding } }; assertEquals(4, changed.calls.size)
        val quota = Fake(listOf(GoogleSheetsReadResponse(429))); expect("QUOTA_LIMIT") { session(quota).readOnTap { binding } }; assertEquals(1, quota.calls.size)
    }
    @Test fun rawFormulaWrongTypesAndExtraCellsFailClosed() {
        val formula = fake(fixture(true) { it.put(5, obj("userEnteredValue" to obj("formulaValue" to "=1+1"))) })
        expect("FORMULA_OR_UNSUPPORTED_CELL") { session(formula).readOnTap { binding } }
        val text = fake(fixture(true) { it.put(5, cell("2")) }); expect("RAW_NUMERIC_OR_BOOLEAN_REQUIRED") { session(text).readOnTap { binding } }
        val extra = fake(fixture(true) { it.put(cell("unowned")) }); expect("EXTRA_OWNED_COLUMN") { session(extra).readOnTap { binding } }
        val wrongTrip = fake(fixture(true) { it.put(0, cell("other-trip")) }); expect("FOREIGN_TRIP") { session(wrongTrip).readOnTap { binding } }
    }
}
