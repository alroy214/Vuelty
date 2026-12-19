package com.vuelty.travel

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Currency
import java.util.Locale

internal data class ManualTransportFares(val currency: Currency, val first: BigDecimal, val second: BigDecimal)

/** Both totals are user-entered, in one explicitly selected currency, for the same party. */
internal fun compareManualTransportFares(
    currencyCode: String, travelers: String, first: String, second: String,
): ManualTransportFares? {
    val code = currencyCode.trim().uppercase(Locale.ROOT)
    if (!Regex("[A-Z]{3}").matches(code)) return null
    val currency = runCatching { Currency.getInstance(code) }.getOrNull() ?: return null
    val scale = currency.defaultFractionDigits
    if (scale !in 0..4) return null
    val count = travelers.trim().toIntOrNull()?.takeIf { it in 1..999 } ?: return null

    fun perTraveler(input: String): BigDecimal? {
        val text = input.trim()
        if (!Regex("[0-9]{1,12}([.,][0-9]{1,4})?").matches(text)) return null
        val total = text.replace(',', '.').toBigDecimalOrNull() ?: return null
        if (total.scale() > scale) return null
        return total.divide(BigDecimal.valueOf(count.toLong()), scale, RoundingMode.HALF_UP)
    }

    return ManualTransportFares(currency, perTraveler(first) ?: return null, perTraveler(second) ?: return null)
}
