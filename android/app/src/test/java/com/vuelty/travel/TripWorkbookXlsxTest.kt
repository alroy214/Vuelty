package com.vuelty.travel

import org.junit.Assert.*
import org.junit.Test

class TripWorkbookXlsxTest {
    private val binding=TripSyncIntegration.Binding("synthetic-trip","fixture-file",
        TripSyncIntegration.Format.XLSX,"fixture-nonce")

    @Test fun typedSchemaRoundTripAndExactSourceIdentity() {
        val bytes=XlsxLiteralWorkbookFixture.syntheticWorkbook()
        val read=TripWorkbookXlsx.read(binding,"fixture-version",bytes)
        val book=read.workbook
        assertEquals("Visit",book.core.events.single().title)
        assertEquals("ALL",book.extras.stays.single().fields["scenario"])
        assertEquals("4.5",book.extras.budget.single().fields["unit_price"])
        assertEquals("=literal not a formula",book.extras.checklist.single().fields["title"])
        val updated=book.copy(core=book.core.copy(events=listOf(book.core.events.single().copy(title="Edited"))),
            extras=book.extras.copy(budget=listOf(book.extras.budget.single().let { it.copy(fields=it.fields+("unit_price" to "5.25")) })))
        val exported=TripWorkbookXlsx.export(read.identity,binding,"fixture-version",bytes,updated)
        val result=TripWorkbookXlsx.read(binding,"fixture-version",exported.content)
        assertEquals("Edited",result.workbook.core.events.single().title)
        assertEquals("5.25",result.workbook.extras.budget.single().fields["unit_price"])
        assertEquals(read.identity,exported.previous)
        assertTrue(exported.formulaCachesMayBeStale)
        assertEquals(exported.replacementSha256,result.identity.contentSha256)
        assertThrows(RuntimeException::class.java) {
            TripWorkbookXlsx.export(read.identity,binding,"different-token",bytes,updated)
        }
        assertThrows(RuntimeException::class.java) {
            TripWorkbookXlsx.export(read.identity,binding.copy(selectedFileId="other-file"),"fixture-version",bytes,updated)
        }
        assertThrows(RuntimeException::class.java) {
            TripWorkbookXlsx.export(read.identity,binding,"fixture-version",exported.content,updated)
        }
    }
}
