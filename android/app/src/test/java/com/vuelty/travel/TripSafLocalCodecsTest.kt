package com.vuelty.travel

import org.junit.Assert.*
import org.junit.Test

class TripSafLocalCodecsTest {
    @Test fun bothFormatsExposeSameReviewedWorkbook() {
        val xlsxBinding = TripSyncIntegration.Binding("synthetic-trip", "fixture-file",
            TripSyncIntegration.Format.XLSX, "fixture-nonce")
        val csvBinding = xlsxBinding.copy(format = TripSyncIntegration.Format.CSV)
        val original = XlsxLiteralWorkbookFixture.syntheticWorkbook()
        val xlsx = TripSafLocalCodecs.Xlsx
        val csv = TripSafLocalCodecs.Csv
        val workbook = xlsx.decode(xlsxBinding, "fixture-version", original)
        val csvBytes = TripSyncCsv.encode(workbook)
        val decoded = csv.decode(csvBinding, "fixture-version", csvBytes)
        assertArrayEquals(csvBytes, TripSyncCsv.encode(decoded))
        val changed = decoded.copy(core = decoded.core.copy(events =
            decoded.core.events.map { it.copy(title = "Reviewed change") }))
        val exportedXlsx = xlsx.encodeFromTemplate(xlsxBinding, "fixture-version", original, changed)
        val exportedCsv = csv.encodeFromTemplate(csvBinding, "fixture-version", csvBytes, changed)
        assertArrayEquals(exportedCsv, TripSyncCsv.encode(xlsx.decode(xlsxBinding, "fixture-version", exportedXlsx)))
        assertTrue(runCatching { csv.decode(xlsxBinding, "fixture-version", csvBytes) }.isFailure)
        assertTrue(runCatching { csv.decode(csvBinding.copy(tripUid = "another-trip"), "fixture-version", csvBytes) }.isFailure)
        assertTrue(runCatching { xlsx.decode(csvBinding, "fixture-version", original) }.isFailure)
    }
}
