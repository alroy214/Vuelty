package com.vuelty.travel

import org.junit.Assert.*
import org.junit.Test

class NewTripImportCodecTest {
    @Test fun actualHeaderOnlyXlsxAndCsvDiscoverExactUidAndApproveInitialTrip() {
        val binding=TripSyncIntegration.Binding("synthetic-trip","fixture-file",TripSyncIntegration.Format.XLSX,"fixture-nonce")
        val full=XlsxLiteralWorkbookFixture.syntheticFormulaFreeWorkbook()
        val read=TripWorkbookXlsx.read(binding,"fixture-v1",full)
        val empty=read.workbook.copy(core=read.workbook.core.copy(events=emptyList()),
            extras=read.workbook.extras.copy(stays=emptyList(),budget=emptyList(),checklist=emptyList()))
        val xlsx=TripWorkbookXlsx.export(read.identity,binding,"fixture-v1",full,empty).content
        for((b,book) in listOf(binding to TripWorkbookXlsx.decodeUnbound(xlsx),
            binding.copy(format=TripSyncIntegration.Format.CSV) to TripSyncCsv.decode(TripSyncCsv.encode(empty)))) {
            assertEquals(empty,book)
            val remote=TripSyncIntegration.Remote(b.selectedFileId,b.format,"fixture-v2",book)
            val proposal=checkNotNull(TripSyncIntegration.reviewNewEmpty(b,remote))
            assertTrue(proposal.needsLocalWrite);assertFalse(proposal.needsRemoteWrite)
            assertNotEquals(proposal.reviewKey,TripSyncIntegration.reviewNewEmpty(b,remote.copy(versionToken="changed"))!!.reviewKey)
            assertNull(TripSyncIntegration.reviewNewEmpty(b.copy(tripUid="other"),remote))
        }
    }
}
