package com.vuelty.travel

import java.io.IOException
import java.net.URI
import java.time.Clock
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import javax.net.ssl.HttpsURLConnection
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import org.json.JSONArray
import org.json.JSONObject

/** WGS84. GeoJSON and IGN query parameters both put longitude first. */
internal data class IgnRoutePoint(val longitude: Double, val latitude: Double) {
    init {
        require(longitude in -180.0..180.0 && latitude in -90.0..90.0)
    }

    // A conservative rollout envelope for metropolitan Paris, not the French API coverage map.
    internal fun inPilotArea() = longitude in 2.10..2.65 && latitude in 48.68..49.05
}

internal sealed interface IgnWalkingRouteResult {
    data class Available(
        val distanceMeters: Double,
        val estimatedDurationSeconds: Double,
        val geometry: List<IgnRoutePoint>,
        val source: URI,
        val attribution: String,
        val resourceVersion: String,
        val retrievedAt: Instant
    ) : IgnWalkingRouteResult

    /**
     * A geometrically valid provider leg leaves an unverified endpoint gap. No
     * duration or geometry is exposed as planner evidence for this result.
     */
    data class EndpointGap(val startMeters: Double, val endMeters: Double) : IgnWalkingRouteResult

    data class Deferred(val retryAt: Instant, val providerRateLimited: Boolean) : IgnWalkingRouteResult
    data object OutsidePilot : IgnWalkingRouteResult
    data object Unavailable : IgnWalkingRouteResult
}

internal data class IgnRouteHttpResponse(
    val status: Int,
    val body: String = "",
    val retryAfter: String? = null
)

/** Shared by default within this process, not a distributed per-IP rate limiter. */
internal class IgnRouteRequestGate {
    private var next: Instant = Instant.MIN
    private var cooldown: Instant = Instant.MIN

    @Synchronized
    fun reserve(now: Instant): IgnWalkingRouteResult.Deferred? {
        if (now < cooldown) return IgnWalkingRouteResult.Deferred(cooldown, true)
        if (now < next) return IgnWalkingRouteResult.Deferred(next, false)
        next = now.plusMillis(200) // Stricter of the two published IGN rate limits: 5/s/IP.
        return null
    }

    @Synchronized
    fun defer(until: Instant): Instant {
        cooldown = maxOf(until, cooldown)
        return cooldown
    }
}

/** Blocking, opt-in client. Call off the main thread. Does not retry, cache or log requests. */
internal class IgnWalkingRouteAdapter(
    private val clock: Clock = Clock.systemUTC(),
    private val gate: IgnRouteRequestGate = sharedIgnRouteGate,
    private val get: (URI) -> IgnRouteHttpResponse = ::readIgnWalkingRoute
) {
    fun route(start: IgnRoutePoint, end: IgnRoutePoint): IgnWalkingRouteResult {
        if (!start.inPilotArea() || !end.inPilotArea()) return IgnWalkingRouteResult.OutsidePilot
        if (start == end) return IgnWalkingRouteResult.Unavailable
        gate.reserve(clock.instant())?.let { return it }
        val response = try {
            get(ignPedestrianRequest(start, end))
        } catch (_: IOException) {
            return IgnWalkingRouteResult.Unavailable
        }
        val received = clock.instant()
        if (response.status == 429) {
            val until = maxOf(received.plusSeconds(5), retryTime(response.retryAfter, received))
            return IgnWalkingRouteResult.Deferred(gate.defer(until), true)
        }
        if (response.status != 200 || response.body.length > maximumBodyBytes) {
            return IgnWalkingRouteResult.Unavailable
        }
        return try {
            validate(JSONObject(response.body), start, end, received)
        } catch (_: IllegalArgumentException) {
            IgnWalkingRouteResult.Unavailable
        } catch (_: org.json.JSONException) {
            IgnWalkingRouteResult.Unavailable
        }
    }

    private fun validate(
        data: JSONObject,
        start: IgnRoutePoint,
        end: IgnRoutePoint,
        received: Instant
    ): IgnWalkingRouteResult {
        require(data.getString("resource") == resource && data.getString("profile") == "pedestrian")
        require(data.getString("crs") == "EPSG:4326")
        require(data.getString("distanceUnit") == "meter" && data.getString("timeUnit") == "second")
        val version = data.getString("resourceVersion")
        require(version.isNotBlank() && version.length <= 80)
        val distance = (data.get("distance") as? Number)?.toDouble()
        val duration = (data.get("duration") as? Number)?.toDouble()
        require(distance != null && duration != null && distance.isFinite() && duration.isFinite())
        require(distance > 0 && duration > 0)
        val geometry = data.getJSONObject("geometry")
        require(geometry.getString("type") == "LineString")
        val coordinates = geometry.getJSONArray("coordinates")
        require(coordinates.length() in 2..10_000)
        val points = List(coordinates.length()) { coordinates.getJSONArray(it).point() }
        require(points.all(IgnRoutePoint::inPilotArea))
        val first = points.first()
        val last = points.last()
        // The road graph may snap an endpoint. Never treat a disconnected or reversed route as valid.
        val startMiss = distanceMeters(start, first)
        val endMiss = distanceMeters(end, last)
        require(first != last)
        require(startMiss + endMiss < distanceMeters(start, last) + distanceMeters(end, first))
        // Distance is a coarse coverage guard, not proof of step-free access, a legal
        // crossing, or the same sidewalk. Never synthesize the missing connector.
        if (startMiss > maximumPilotSnapMeters || endMiss > maximumPilotSnapMeters) {
            return IgnWalkingRouteResult.EndpointGap(startMiss, endMiss)
        }
        return IgnWalkingRouteResult.Available(
            distance, duration, points, documentation, "IGN Géoplateforme · BD TOPO®", version, received
        )
    }

    private fun JSONArray.point(): IgnRoutePoint {
        require(length() == 2)
        val longitude = (get(0) as? Number)?.toDouble()
        val latitude = (get(1) as? Number)?.toDouble()
        require(longitude != null && latitude != null)
        return IgnRoutePoint(longitude, latitude)
    }

    private fun retryTime(header: String?, from: Instant): Instant {
        val field = header?.trim() ?: return from
        field.toLongOrNull()?.takeIf { it >= 0 }?.let {
            return runCatching { from.plusSeconds(it) }.getOrDefault(Instant.MAX)
        }
        return runCatching {
            ZonedDateTime.parse(field, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()
        }.getOrDefault(from)
    }

    private companion object {
        const val resource = "bdtopo-osrm"
        val documentation = URI(
            "https://cartes.gouv.fr/aide/fr/guides-utilisateur/utiliser-les-services-de-la-geoplateforme/calcul-itineraire/"
        )
    }
}

internal fun ignPedestrianRequest(start: IgnRoutePoint, end: IgnRoutePoint): URI = URI(
    "https://data.geopf.fr/navigation/itineraire?resource=bdtopo-osrm" +
        "&start=${start.longitude},${start.latitude}&end=${end.longitude},${end.latitude}" +
        "&profile=pedestrian&optimization=fastest&geometryFormat=geojson&getSteps=false" +
        "&crs=EPSG:4326&distanceUnit=meter&timeUnit=second"
)

private val sharedIgnRouteGate = IgnRouteRequestGate()
private const val maximumPilotSnapMeters = 10.0
private const val maximumBodyBytes = 512_000

private fun distanceMeters(a: IgnRoutePoint, b: IgnRoutePoint): Double {
    val aLat = Math.toRadians(a.latitude)
    val bLat = Math.toRadians(b.latitude)
    val deltaLon = Math.toRadians(b.longitude - a.longitude)
    val h = sin((aLat - bLat) / 2).let { it * it } + cos(aLat) * cos(bLat) *
        sin(deltaLon / 2).let { it * it }
    return 12_742_000 * asin(sqrt(h.coerceIn(0.0, 1.0)))
}

private fun readIgnWalkingRoute(url: URI): IgnRouteHttpResponse {
    val connection = url.toURL().openConnection() as HttpsURLConnection
    try {
        connection.instanceFollowRedirects = false
        connection.useCaches = false // In particular, never share the upstream private route response.
        connection.connectTimeout = 7_000
        connection.readTimeout = 7_000
        connection.setRequestProperty("Accept", "application/json")
        val code = connection.responseCode
        if (code != 200) return IgnRouteHttpResponse(code, retryAfter = connection.getHeaderField("Retry-After"))
        if (connection.contentType?.substringBefore(';')?.trim() != "application/json") {
            throw IOException("Unexpected IGN route response type")
        }
        if (connection.contentLength > maximumBodyBytes) throw IOException("IGN route response is too large")
        val body = connection.inputStream.use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8_192)
            while (true) {
                val count = input.read(buffer)
                if (count == -1) break
                if (output.size() + count > maximumBodyBytes) throw IOException("IGN route response is too large")
                output.write(buffer, 0, count)
            }
            output.toString(Charsets.UTF_8.name())
        }
        return IgnRouteHttpResponse(code, body)
    } finally {
        connection.disconnect()
    }
}
