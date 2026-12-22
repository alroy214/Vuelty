package com.vuelty.travel

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.time.LocalDate
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import org.json.JSONObject

internal val nantesHotelRegistrySource = URI.create(
    "https://www.data.gouv.fr/datasets/hebergements-touristiques-classes-en-france",
)
private val nantesHotelRegistryRequest = URI.create(
    "https://tabular-api.data.gouv.fr/api/resources/3ce290bf-07ec-4d63-b12b-d0496193a535/data/" +
        "?COMMUNE__exact=NANTES&TYPOLOGIE+%C3%89TABLISSEMENT__exact=H%C3%94TEL+DE+TOURISME" +
        "&DATE+DE+CLASSEMENT__sort=desc&page_size=8",
)
private const val HOTEL_PAGE_SIZE = 8
private const val HOTEL_PAGE_LIMIT = 24_576
private val hotelStars = Regex("([1-5]) étoile(?:s)?")
private val hotelDate = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
private val nantesHotelPostcodes = setOf("44000", "44100", "44200", "44300")

internal data class NantesHotelListing(val name: String, val address: String, val stars: Int, val classifiedOn: LocalDate)

/** A bounded registry sample. Classification is neither a rating nor a booking signal. */
internal fun parseNantesHotelListings(raw: String, today: LocalDate): List<NantesHotelListing>? {
    if (raw.length > HOTEL_PAGE_LIMIT) return null
    return runCatching {
        val page = JSONObject(raw)
        val meta = page.getJSONObject("meta")
        val rows = page.getJSONArray("data")
        val total = meta.opt("total") as? Int ?: return null
        if (meta.opt("page") != 1 || meta.opt("page_size") != HOTEL_PAGE_SIZE || total < 0 ||
            rows.length() != minOf(HOTEL_PAGE_SIZE, total)
        ) return null
        val listings = linkedMapOf<Pair<String, String>, NantesHotelListing>()
        for (index in 0 until rows.length()) {
            val row = rows.optJSONObject(index) ?: continue
            if (row.opt("COMMUNE") != "NANTES" || row.opt("TYPOLOGIE ÉTABLISSEMENT") != "HÔTEL DE TOURISME" ||
                row.opt("classement prorogé") != false
            ) continue
            val postcode = row.opt("CODE POSTAL") as? String ?: continue
            if (postcode !in nantesHotelPostcodes) continue
            val name = printableHotelText(row, "NOM COMMERCIAL", 100) ?: continue
            val street = printableHotelText(row, "ADRESSE", 120) ?: continue
            val stars = (row.opt("CLASSEMENT") as? String)?.let(hotelStars::matchEntire)?.groupValues?.get(1)?.toInt() ?: continue
            val dateText = (row.opt("DATE DE CLASSEMENT") as? String)?.takeIf(hotelDate::matches) ?: continue
            val date = runCatching { LocalDate.parse(dateText) }.getOrNull() ?: continue
            if (date > today || today >= date.plusYears(5)) continue
            val address = "$street, $postcode Nantes"
            val key = name.lowercase(Locale.ROOT) to address.lowercase(Locale.ROOT)
            val previous = listings[key]
            if (previous == null || date > previous.classifiedOn) listings[key] = NantesHotelListing(name, address, stars, date)
        }
        listings.values.toList().takeIf { it.isNotEmpty() || total == 0 }
    }.getOrNull()
}

private fun printableHotelText(row: JSONObject, key: String, limit: Int): String? {
    val text = row.opt(key) as? String ?: return null
    if (text.any { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() || it == '�' }) return null
    return text.trim().takeIf { it.length in 2..limit && it.any(Char::isLetter) }
}

/** Blocking public read. Call from an IO dispatcher only on explicit request. */
internal fun readNantesHotelListings(today: LocalDate): List<NantesHotelListing>? {
    return try {
        val connection = nantesHotelRegistryRequest.toURL().openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 4_000
            connection.readTimeout = 4_000
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Accept-Encoding", "identity")
            if (connection.responseCode != 200 || connection.contentLength > HOTEL_PAGE_LIMIT ||
                !connection.contentType.orEmpty().substringBefore(';').trim().equals("application/json", true)
            ) return null
            connection.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                val deadline = System.nanoTime() + 8_000_000_000L
                while (true) {
                    if (System.nanoTime() - deadline >= 0L) return null
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (out.size() + count > HOTEL_PAGE_LIMIT) return null
                    out.write(buffer, 0, count)
                }
                val raw = Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(out.toByteArray())).toString()
                parseNantesHotelListings(raw, today)
            }
        } finally {
            connection.disconnect()
        }
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }
}
