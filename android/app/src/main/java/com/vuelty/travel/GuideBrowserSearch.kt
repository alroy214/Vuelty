package com.vuelty.travel

import java.net.URLEncoder

internal data class GuideBrowserSearchLinks(val google: String, val reddit: String)

private val guideBrowserPlace = Regex("""[\p{L}\p{M}][\p{L}\p{M} .’'\-]*""")

/** An external search uses only the leading place name, never trip or calendar data. */
internal fun guideBrowserSearchLinks(destination: String, kind: TravelGuideKind): GuideBrowserSearchLinks? {
    if (destination.any(Char::isISOControl)) return null
    val city = destination.substringBefore(',').trim()
    if (city.length !in 2..80 || !guideBrowserPlace.matches(city)) return null
    val category = when (kind) {
        TravelGuideKind.Activities -> "things to do"
        TravelGuideKind.Lodging -> "places to stay"
    }
    val query = URLEncoder.encode("$city $category", "UTF-8").replace("+", "%20")
    return GuideBrowserSearchLinks(
        google = "https://www.google.com/search?q=$query",
        reddit = "https://www.reddit.com/search/?q=$query",
    )
}
