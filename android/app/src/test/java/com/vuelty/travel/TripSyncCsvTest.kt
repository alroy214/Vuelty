package com.vuelty.travel

import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class TripSyncCsvTest {
    private val first = LocalDate.of(2031, 6, 1)
    private val last = first.plusDays(5)
    private val id = "trip_001"
    private val trip = DriveSyncTrip(id, "=Trip", first, last, "Madrid / תל אביב", 2,
        BigDecimal("123.4500"), "EUR", "ALT_A")
    private val endpoint = DriveSyncEndpoint(first, LocalTime.of(9,0), ZoneId.of("Europe/Paris"), ZoneOffset.ofHours(2))
    private fun event(uid: String, notes: String = "Plain") = DriveSyncEvent(id, uid, endpoint,
        endpoint.copy(time=LocalTime.of(10,0)), "Museum", Category.SIGHTSEEING,
        DriveTripSyncSchema.lightColor(Category.SIGHTSEEING), "City", "Location", notes,
        DriveSyncStatus.CONFIRMED, DriveSyncPrecision.CONFIRMED, "ALL", true, 7, "walk", true, false)
    private val unresolved = DriveSyncEvent(id, "unresolved", DriveSyncEndpoint(first.plusDays(3),null,null,null),
        null, "Alternative", Category.OTHER, DriveTripSyncSchema.lightColor(Category.OTHER), "", "", "",
        DriveSyncStatus.CONDITIONAL, DriveSyncPrecision.CANDIDATE, "ALT_B", false, 11, "", false, true)
    private val stay = TripSyncExtras.Row(TripSyncExtras.Kind.STAY,id,"stay_001",mapOf(
        "check_in" to first.toString(),"check_out" to first.plusDays(1).toString(),"city" to "City",
        "area" to "VUELTY_TEXT:literal","scenario" to "ALT_A","status" to "CONFIRMED"),3,false)
    private val budget = TripSyncExtras.Row(TripSyncExtras.Kind.BUDGET,id,"budget_001",mapOf(
        "category" to "FOOD","title" to "'Meals","quantity" to "2.00","unit_price" to "4.50",
        "currency" to "EUR","exchange_rate_ils" to "4.125","actual_amount" to "",
        "status" to "ESTIMATE"),4,false)
    private fun checklist(notes: String) = TripSyncExtras.Row(TripSyncExtras.Kind.CHECK,id,"check_001",mapOf(
        "title" to "＠Prepare","status" to "OPEN","scenario" to "ALL","due_date" to "",
        "notes" to notes),8,false)
    private fun workbook(eventNotes: String = "Plain", checkNotes: String = "Plain") =
        TripSyncIntegration.Workbook(DriveSyncSnapshot(trip,listOf(unresolved,event("evt_001", eventNotes))),
            TripSyncExtras.Snapshot(id,first,last,listOf(stay),listOf(budget),listOf(checklist(checkNotes))))
    private fun simpleText() = TripSyncCsv.encode(workbook()).toString(Charsets.UTF_8)
    private fun bad(raw: String) = assertTrue(runCatching { TripSyncCsv.decode(raw.toByteArray(Charsets.UTF_8)) }.isFailure)
    private fun simpleChange(record: String, column: String, replacement: String): String {
        return simpleText().split("\r\n").joinToString("\r\n") { line ->
            if (line.startsWith("\"" + record + "\",")) {
                val cells = line.split(",").toMutableList()
                assertEquals(TripSyncCsv.header.size,cells.size)
                cells[TripSyncCsv.header.indexOf(column)] = "\"" + replacement + "\""
                cells.joinToString(",")
            } else line
        }
    }

    @Test fun allFiveKindsAndExactTypedDataRoundTrip() {
        val original = workbook(" \t=SUM(1,2)\nשלום, \"quoted\" 🌍", "line 1\r\nline 2, \"quoted\"")
        val encoded = TripSyncCsv.encode(original)
        val asText = encoded.toString(Charsets.UTF_8)
        assertTrue(asText.startsWith("\uFEFF\"record_kind\","))
        assertTrue(asText.endsWith("\r\n"))
        assertTrue(asText.contains("\"VUELTY_TEXT:=Trip\""))
        assertTrue(asText.contains("\"VUELTY_TEXT:+02:00\""))
        assertTrue(asText.contains("\"VUELTY_TEXT:VUELTY_TEXT:literal\""))
        assertTrue(asText.contains("\"VUELTY_TEXT:＠Prepare\""))
        assertTrue(asText.contains("\"\"quoted\"\""))
        val decoded=TripSyncCsv.decode(encoded)
        assertEquals(original.core.trip.normalized(), decoded.core.trip)
        assertEquals(original.core.events.sortedBy { it.eventUid }, decoded.core.events)
        assertEquals(TripSyncExtras.validate(original.extras), decoded.extras)
        assertArrayEquals(encoded,TripSyncCsv.encode(decoded))
        val unresolvedRead=decoded.core.events.single { it.eventUid=="unresolved" }
        assertNull(unresolvedRead.start.time)
        assertNull(unresolvedRead.start.zone)
        assertNull(unresolvedRead.start.offset)
        assertNull(unresolvedRead.end)
        assertFalse(unresolvedRead.includeDefault)
        assertTrue(unresolvedRead.deleted)
        assertEquals("",decoded.extras.budget.single().fields["actual_amount"])
        assertEquals("",decoded.extras.checklist.single().fields["due_date"])
        assertEquals(7L,decoded.core.events.single { it.eventUid=="evt_001" }.revision)
        assertTrue(decoded.core.events.single { it.eventUid=="evt_001" }.locked)
    }

    @Test fun bomOptionalAndLfRecordsOrNoTrailingNewlineAreAccepted() {
        val canonical=simpleText()
        val noBom=canonical.removePrefix("\uFEFF")
        assertArrayEquals(TripSyncCsv.encode(workbook()),TripSyncCsv.encode(
            TripSyncCsv.decode(noBom.replace("\r\n","\n").trimEnd('\n').toByteArray(Charsets.UTF_8))))
        bad("\uFEFF"+canonical) // second BOM outside a field is not valid
    }

    @Test fun malformedFramingHeaderOrTypedSchemaNeverPartiallyImports() {
        val canonical=simpleText()
        bad(canonical.replaceFirst("\"record_kind\"", "\"unknown_header\""))
        bad(canonical.replaceFirst("\"record_kind\"", "\"trip_uid\""))
        bad(canonical.replaceFirst("\"Trip\"", "\"Unknown\""))
        bad(canonical.replaceFirst("vuelty-sync-proposal/1","vuelty-sync-proposal/2"))
        bad(canonical.replaceFirst("\"record_kind\",", "\"record_kind\"x,"))
        bad(canonical.replaceFirst("\r\n", "\r"))
        bad(canonical.dropLast(2)+"\"")
        bad(canonical+"\r\n")
        bad(simpleChange("Trip","event_uid","forbidden"))
        bad(simpleChange("Event","locked","maybe"))
        bad(simpleChange("Stay","check_out","2031-05-31"))
        bad(simpleChange("Budget","currency","ZZZ"))
        bad(simpleChange("Checklist","trip_uid","foreign_trip"))
        bad(canonical+canonical.split("\r\n")[1]+"\r\n") // second Trip
        bad(canonical+canonical.split("\r\n").first { it.startsWith("\"Event\",") }+"\r\n") // duplicate event UID
        assertTrue(runCatching { TripSyncCsv.decode(byteArrayOf(0xC3.toByte(),0x28)) }.isFailure)
    }

    @Test fun formulaLikeOrSpoofedEscapeCellsAreRejectedOnImport() {
        bad(simpleText().replaceFirst("VUELTY_TEXT:=Trip","=Trip"))
        bad(simpleText().replaceFirst("VUELTY_TEXT:+02:00","+02:00"))
        bad(simpleText().replaceFirst("VUELTY_TEXT:VUELTY_TEXT:literal","VUELTY_TEXT:literal"))
        bad(simpleChange("Trip","title","VUELTY_TEXT:ordinary"))
        for (value in listOf("=1+1","+1","-1","@foo","\t=1"," \u200B=1","＝1","VUELTY_TEXT:literal","'text")) {
            val original=workbook(value,value)
            val restored=TripSyncCsv.decode(TripSyncCsv.encode(original))
            assertEquals(value,restored.core.events.single { it.eventUid=="evt_001" }.notes)
            assertEquals(value,restored.extras.checklist.single().fields["notes"])
        }
    }

    @Test fun limitsRejectRawOversizeWideFieldAndAggregateRecordOverflow() {
        assertTrue(runCatching { TripSyncCsv.decode(ByteArray(TripSyncCsv.MAX_BYTES+1)) }.isFailure)
        bad(simpleChange("Checklist","notes","x".repeat(8193)))
        val source=workbook()
        val tooMany=source.copy(core=source.core.copy(events=(1..500).map { event("evt_"+it) }))
        assertTrue(runCatching { TripSyncCsv.encode(tooMany) }.isFailure)
        val heavy=source.copy(core=source.core.copy(events=(1..490).map { event("evt_"+it,"🌍".repeat(2000)) }))
        assertTrue(runCatching { TripSyncCsv.encode(heavy) }.isFailure) // UTF-8/logical aggregate cap
        assertTrue(runCatching { TripSyncCsv.encode(workbook("\uD800")) }.isFailure) // malformed UTF-16
    }
}
