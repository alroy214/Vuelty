package com.vuelty.travel

import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ManualTransportFaresTest {
    @Test fun onlyTwoValidSameCurrencyTotalsForTheSameGroupProducePerTravelerPrices() {
        val result = checkNotNull(compareManualTransportFares("eur", "3", "100,00", "0"))
        assertEquals("EUR", result.currency.currencyCode)
        assertEquals(BigDecimal("33.33"), result.first)
        assertEquals(BigDecimal("0.00"), result.second)
        assertNull(compareManualTransportFares("EUR", "3", "100", ""))
        assertNull(compareManualTransportFares("EUR", "0", "100", "90"))
        assertNull(compareManualTransportFares("USD/EUR", "3", "100", "90"))
        assertNull(compareManualTransportFares("JPY", "3", "100.50", "90"))
        assertNull(compareManualTransportFares("EUR", "3", "1,000.00", "90"))
    }
    @Test fun groupTotalDeterminesTheCheaperOptionEvenWhenPerTravelerValuesRoundEqual() {
        val fares = checkNotNull(compareManualTransportFares("EUR", "3", "10.01", "10.02"))
        assertEquals(fares.first, fares.second)
        assertEquals(1, fares.cheaperOption)
        assertEquals(BigDecimal("0.01"), fares.groupDifference)
        val reversed = checkNotNull(compareManualTransportFares("EUR", "3", "10.02", "10.01"))
        assertEquals(2, reversed.cheaperOption)
        assertEquals(BigDecimal("0.01"), reversed.groupDifference)
        val tie = checkNotNull(compareManualTransportFares("EUR", "3", "10.0", "10.00"))
        assertNull(tie.cheaperOption)
        assertEquals(0, tie.groupDifference.signum())
    }
}
