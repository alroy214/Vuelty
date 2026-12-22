package com.vuelty.travel

import android.util.AtomicFile
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import org.json.JSONException
import org.json.JSONObject

internal enum class TravelGuideKind(val templateNames: String) {
    Activities("see|do"), Lodging("sleep")
}

internal data class TravelGuidePage(val title: String, val description: String?, val key: String) {
    val source: URI get() = URI.create("https://en.wikivoyage.org/wiki/${key.split('/').joinToString("/", transform = ::guideEncode)}")
}

/** Explicit, reviewed operator links for exact listings; never infer hours or ticket availability. */
internal fun officialGuideVenueHours(page: TravelGuidePage, kind: TravelGuideKind, place: String): URI? {
    if (kind != TravelGuideKind.Activities) return null
    val key = page.key.replace('_', ' ')
    return when {
        key == "Kyoto/Higashiyama" && place == "Kiyomizu Temple" ->
            URI.create("https://www.kiyomizudera.or.jp/en/location/")
        key == "Barcelona/Ciutat Vella" && place == "Picasso Museum" ->
            URI.create("https://museupicassobcn.cat/en/plan-your-visit/buy-tickets-and-opening-hours")
        else -> null
    }
}

internal const val GUIDE_LISTING_LIMIT = 8
internal const val THIN_GUIDE_LISTING_LIMIT = 2
private val airportWord = Regex("""\bairports?\b""", RegexOption.IGNORE_CASE)

private fun cityGuideName(value: String): String = value.trim().replace('_', ' ')
    .replace(Regex("""\s+"""), " ")

/** Automatic suggestions need an exact saved-city guide or a direct district of that guide. */
internal fun matchesSavedActivityGuide(page: TravelGuidePage, destination: String): Boolean =
    page.key.count { it == '/' } <= 1 &&
        cityGuideName(page.key.substringBefore('/')).equals(cityGuideName(destination.substringBefore(',')),
            ignoreCase = true) &&
        !airportWord.containsMatchIn(cityGuideName(page.key.substringAfter('/'))) &&
        !airportWord.containsMatchIn(cityGuideName(page.title)) &&
        !airportWord.containsMatchIn(page.description.orEmpty())

/** Reuse only direct district subpages of the saved city's exact overview in the existing result set. */
internal fun districtGuideAlternatives(
    city: TravelGuidePage, pages: List<TravelGuidePage>, savedCity: String = city.title,
): List<TravelGuidePage> {
    if ('/' in city.key || !cityGuideName(city.key).equals(cityGuideName(savedCity), ignoreCase = true)) {
        return emptyList()
    }
    return pages.filter {
        it.key.count { character -> character == '/' } == 1 && it.key.substringBefore('/') == city.key &&
            !airportWord.containsMatchIn(cityGuideName(it.key.substringAfter('/'))) &&
            !airportWord.containsMatchIn(cityGuideName(it.title)) &&
            !airportWord.containsMatchIn(it.description.orEmpty())
    }.distinctBy(TravelGuidePage::key)
}

internal data class GuideListings(val names: List<String>, val revision: Long?)

internal class OnlineTravelGuide(private val read: (URI) -> String = ::readGuide) {
    fun search(destination: String): List<TravelGuidePage> {
        val query = destination.trim()
        require(query.length in 2..100 && query.none(Char::isISOControl))
        val city = query.substringBefore(',').trim()
        require(city.length >= 2)
        val uri = URI.create("https://en.wikivoyage.org/w/rest.php/v1/search/title?q=${guideEncode(city)}&limit=5")
        return decodeGuide { parseGuidePages(read(uri)) }
    }

    fun places(page: TravelGuidePage, kind: TravelGuideKind): List<String> = listings(page, kind).names

    fun listings(page: TravelGuidePage, kind: TravelGuideKind): GuideListings {
        val uri = URI.create("https://en.wikivoyage.org/w/api.php?action=parse&prop=wikitext%7Crevid&format=json&formatversion=2&page=${guideEncode(page.key)}")
        return decodeGuide {
            val article = JSONObject(read(uri)).getJSONObject("parse")
            val expected = page.title.replace('_', ' ')
            if (article.getString("title").replace('_', ' ') != expected)
                throw IOException("Selected travel guide did not match")
            GuideListings(parseGuidePlaces(article.getString("wikitext"), kind), positiveGuideRevision(article.opt("revid")))
        }
    }
}

private inline fun <T> decodeGuide(block: () -> T): T = try {
    block()
} catch (e: JSONException) {
    throw IOException("Invalid travel guide result", e)
}

internal fun parseGuidePages(json: String): List<TravelGuidePage> {
    val items = JSONObject(json).getJSONArray("pages")
    return (0 until minOf(5, items.length())).mapNotNull { i ->
        val o = items.optJSONObject(i) ?: return@mapNotNull null
        val key = o.optString("key")
        val title = o.optString("title")
        if (key.length !in 1..160 || key.any { it.isISOControl() || it in ":#?%\\|" } ||
            key.split('/').any { it.isBlank() || it == "." || it == ".." } ||
            title.length !in 1..160 || title.any(Char::isISOControl)
        ) return@mapNotNull null
        val description = o.optString("description", "").takeIf {
            it.length in 1..160 && it != "null" && it.none(Char::isISOControl)
        }
        TravelGuidePage(title, description, key)
    }.distinctBy(TravelGuidePage::key)
}

internal fun parseGuidePlaces(wiki: String, kind: TravelGuideKind): List<String> {
    if (wiki.length > 320_000) return emptyList()
    val listing = Regex("""(?im)^\s*\*\s*\{\{\s*(?:${kind.templateNames})\s*\|""")
    val nameField = Regex("""(?im)^\s*\|?\s*name\s*=\s*([^|{}<>\[\]\r\n]+)""")
    return listing.findAll(wiki).take(60).mapNotNull { hit ->
        val from = hit.range.last + 1
        val prefix = wiki.substring(from, minOf(from + 800, wiki.length))
            .substringBefore("}}").substringBefore("{{")
        nameField.find(prefix)?.groupValues?.get(1)?.trim()?.takeIf {
            it.length in 2..100 && it.none(Char::isISOControl)
        }
    }.distinctBy { it.lowercase() }.take(GUIDE_LISTING_LIMIT).toList()
}

private fun guideEncode(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

internal fun readGuide(uri: URI): String {
    require(uri.scheme == "https" && uri.rawAuthority == "en.wikivoyage.org")
    val c = uri.toURL().openConnection() as HttpURLConnection
    try {
        c.instanceFollowRedirects = false
        c.connectTimeout = 4_000
        c.readTimeout = 4_000
        c.setRequestProperty("Accept", "application/json")
        c.setRequestProperty("User-Agent", "Vuelty/0.3 (https://github.com/alroy214/Vuelty)")
        if (c.responseCode != 200 || !c.contentType.orEmpty().startsWith("application/json", ignoreCase = true))
            throw IOException("Travel guide unavailable")
        return c.inputStream.bufferedReader().use { reader ->
            val deadline = System.nanoTime() + 6_000_000_000L
            val result = StringBuilder()
            val buffer = CharArray(4096)
            while (true) {
                if (System.nanoTime() - deadline >= 0) throw IOException("Travel guide timeout")
                val count = reader.read(buffer)
                if (count < 0) break
                if (result.length + count > 450_000) throw IOException("Travel guide response too large")
                result.append(buffer, 0, count)
            }
            result.toString()
        }
    } finally {
        c.disconnect()
    }
}

private val savedTravelGuideDiskLock = Any()

private fun positiveGuideRevision(value: Any?): Long? = when (value) {
    is Int -> value.toLong().takeIf { it > 0 }
    is Long -> value.takeIf { it > 0 }
    else -> null
}

internal data class SavedTravelGuide(
    val page: TravelGuidePage, val places: List<String>, val fetchedAt: Instant, val revision: Long? = null,
)

/** An app-private, bounded, read-only souvenir of an explicitly opened public guide. */
internal class SavedTravelGuideStore(
    private val directory: File,
    private val now: () -> Instant = Instant::now,
) {
    private fun file(kind: TravelGuideKind) = AtomicFile(File(directory, "travel-guide-${kind.name}.json"))

    private fun key(destination: String): String = MessageDigest.getInstance("SHA-256")
        .digest(destination.trim().lowercase(java.util.Locale.ROOT).toByteArray(StandardCharsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    fun load(destination: String, kind: TravelGuideKind): SavedTravelGuide? = synchronized(savedTravelGuideDiskLock) {
        try {
            val data = file(kind).openRead().use { input ->
                val limit = 8192
                val bytes = ByteArray(limit + 1)
                var used = 0
                while (used < bytes.size) {
                    val count = input.read(bytes, used, bytes.size - used)
                    if (count < 0) break
                    used += count
                }
                if (used > limit) null else JSONObject(String(bytes, 0, used, StandardCharsets.UTF_8))
            }
            data?.let {
                if (it.optString("destination") != key(destination)) return@synchronized null
                val fetched = Instant.ofEpochMilli(it.getLong("fetched"))
                val instant = now()
                if (fetched > instant || fetched.plus(Duration.ofDays(30)) <= instant) return@synchronized null
                val page = parseGuidePages(JSONObject().put("pages", JSONArray().put(it.getJSONObject("page"))).toString())
                    .singleOrNull()?.takeIf { candidate -> matchesSavedActivityGuide(candidate, destination) } ?: return@synchronized null
                val entries = it.getJSONArray("places")
                if (entries.length() !in 1..GUIDE_LISTING_LIMIT) return@synchronized null
                val places = (0 until entries.length()).map { index ->
                    entries.getString(index).takeIf { name -> name.length in 2..100 && name.none(Char::isISOControl) }
                        ?: return@synchronized null
                }
                SavedTravelGuide(page, places, fetched, positiveGuideRevision(it.opt("revision")))
            }
        } catch (_: IOException) {
            null
        } catch (_: JSONException) {
            null
        }
    }

    fun save(destination: String, kind: TravelGuideKind, page: TravelGuidePage, places: List<String>, revision: Long? = null): SavedTravelGuide? = synchronized(savedTravelGuideDiskLock) {
        if (!matchesSavedActivityGuide(page, destination) || places.size !in 1..GUIDE_LISTING_LIMIT ||
            places.any { it.length !in 2..100 || it.any(Char::isISOControl) }
        ) return@synchronized null
        val fetched = now()
        val data = JSONObject().put("destination", key(destination)).put("fetched", fetched.toEpochMilli())
            .put("page", JSONObject().put("key", page.key).put("title", page.title))
            .put("places", JSONArray(places))
        val validRevision = revision?.takeIf { it > 0 }
        if (validRevision != null) data.put("revision", validRevision)
        val disk = file(kind)
        try {
            directory.mkdirs()
            val stream = disk.startWrite()
            try {
                stream.write(data.toString().toByteArray(StandardCharsets.UTF_8))
                disk.finishWrite(stream)
                SavedTravelGuide(page, places, fetched, validRevision)
            } catch (_: IOException) {
                disk.failWrite(stream)
                null
            }
        } catch (_: IOException) {
            null
        }
    }
}
