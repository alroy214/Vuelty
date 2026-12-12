package com.vuelty.travel

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Test

class NantesGardenEvidenceTest {
    private val checked = Instant.parse("2026-12-13T08:00:00Z")

    @Test fun evidenceExpiresAfterTenMinutesWhenWindowIsLater() {
        assertEquals(checked.plusSeconds(600), nantesGardenEvidenceExpiry(checked, checked.plusSeconds(3600)))
    }

    @Test fun windowStartWinsWhenSoonerOrExactlyAtExpiry() {
        for (seconds in listOf(90L, 600L)) {
            val start = checked.plusSeconds(seconds)
            assertEquals(start, nantesGardenEvidenceExpiry(checked, start))
        }
    }
}
