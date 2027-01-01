package com.vuelty.travel

import java.io.IOException
import java.time.LocalDate
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class TripNativeLodgingDocumentBoundaryTest {
    @Test fun checkedXlsxReadAndShapeMigrationRefuseBeforeAnyMutationOrCopy(){
        val binding=TripSyncIntegration.Binding("synthetic-trip","fixture-file",
            TripSyncIntegration.Format.XLSX,"fixture-nonce")
        val codec=TripSafLocalCodecs.Xlsx
        val malformed=byteArrayOf(1,2,3,4)
        // Prove this is really the checked Java parser failure, not an artificial exception.
        assertTrue(runCatching{codec.decode(binding,"v1",malformed)}.exceptionOrNull() is IOException)
        var mutation=0
        assertNull(nativeLodgingDocumentOrNull{
            codec.decode(binding,"v1",malformed)
            mutation++
        })
        assertEquals(0,mutation)
        assertArrayEquals(byteArrayOf(1,2,3,4),malformed)

        val original=XlsxLiteralWorkbookFixture.syntheticWorkbook()
        val saved=original.clone()
        val book=codec.decode(binding,"v1",original)
        val stay=Stay("native-added","Hotel",LocalDate.of(2031,6,2),LocalDate.of(2031,6,3),"Address","Ref")
        val replacement=book.copy(extras=book.extras.copy(stays=book.extras.stays+
            TripSyncExtras.fromNativeStay(binding.tripUid,stay,1)))
        assertTrue(runCatching{codec.encodeFromTemplate(binding,"v1",original,replacement)}
            .exceptionOrNull() is IOException)
        var copy=0
        assertNull(nativeLodgingDocumentOrNull{
            codec.encodeFromTemplate(binding,"v1",original,replacement)
            copy++
        })
        assertEquals(0,copy)
        assertArrayEquals(saved,original)
        assertEquals(book,codec.decode(binding,"v1",original))
        assertTrue(runCatching{nativeLodgingDocumentOrNull<Unit>{throw CancellationException("cancel")}}
            .exceptionOrNull() is CancellationException)
    }
}
