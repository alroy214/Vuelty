package com.vuelty.travel

import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.hypot

internal val parisRivoliOfficialEntrance =
    URI("https://www.louvre.fr/visiter/horaires-tarifs")
private const val ignOrtho =
    "https://data.geopf.fr/wmts?SERVICE=WMTS&VERSION=1.0.0&REQUEST=GetTile" +
        "&LAYER=ORTHOIMAGERY.ORTHOPHOTOS&STYLE=normal&FORMAT=image%2Fjpeg&TILEMATRIXSET=PM&TILEMATRIX=19"
private val sauval = ParisAccessAnchor(
    "paris:nelson-mandela:sauval", IgnRoutePoint(2.342577, 48.862258),
    URI(ignOrtho + "&TILEROW=180357&TILECOL=265555"),
)
private val rivoli = ParisAccessAnchor(
    "paris:tuileries:rivoli-rue-du-29-juillet", IgnRoutePoint(2.330183, 48.864231),
    URI(ignOrtho + "&TILEROW=180353&TILECOL=265537"),
)

private val vanDyck = ParisAccessAnchor(
    "paris:monceau:avenue-van-dyck-approach", IgnRoutePoint(2.309907, 48.878181),
    URI("https://data.geopf.fr/wms-r?service=WMS&request=GetMap&version=1.3.0" +
        "&layers=GEOGRAPHICALGRIDSYSTEMS.PLANIGNV2&styles=&crs=EPSG%3A3857" +
        "&bbox=257060.22199102072%2C6254149.773812364%2C257210.22199102072%2C6254299.773812364" +
        "&width=600&height=600&format=image%2Fpng"),
)

// The two local network segments were independently mapped to the named
// public approaches. A changed snap or departure/arrival segment means
// their mapping no longer applies; distance alone cannot establish continuity.
private val reviewedStart = listOf(
    IgnRoutePoint(2.342493, 48.862278), IgnRoutePoint(2.342488, 48.862269),
)
private val reviewedEnd = listOf(
    IgnRoutePoint(2.330249, 48.864192), IgnRoutePoint(2.330172, 48.864217),
)

private val reviewedMonceauStart = listOf(
    IgnRoutePoint(2.342493, 48.862278), IgnRoutePoint(2.342607, 48.862486),
)
private val reviewedMonceauEnd = listOf(
    IgnRoutePoint(2.310037, 48.87793), IgnRoutePoint(2.30991, 48.878182),
)

internal enum class ParisWalkTarget(val maxMeters: Double, val maxSeconds: Double) {
    TUILERIES(2_500.0, 2_700.0), MONCEAU(4_500.0, 4_500.0),
}

internal data class ParisDirectedWalkReview(
    val scope: DayPreviewContext,
    val checkedAt: Instant,
    val distanceMeters: Double,
    val durationSeconds: Double,
    val graphDate: LocalDate,
    val request: URI,
    val geometry: List<IgnRoutePoint> = emptyList(),
    val target: ParisWalkTarget = ParisWalkTarget.TUILERIES,
) {
    fun visibleAt(current: DayPreviewContext, now: Instant): Boolean =
        current == scope && now.atZone(parisReviewZone).toLocalDate() == scope.date &&
            now >= checkedAt && now < checkedAt.plusSeconds(600)
}

/** One approval, one public direction; no coordinates, event IDs or trip data supplied by the app user. */
internal fun readParisDirectedWalk(
    scope: DayPreviewContext,
    now: () -> Instant,
    target: ParisWalkTarget = ParisWalkTarget.TUILERIES,
    route: (IgnRoutePoint, IgnRoutePoint) -> IgnWalkingRouteResult = IgnWalkingRouteAdapter()::route,
): ParisDirectedWalkReview? {
    if (scope.zone != parisReviewZone || scope.date != now().atZone(parisReviewZone).toLocalDate()) return null
    val destination = if (target == ParisWalkTarget.MONCEAU) vanDyck else rivoli
    val startSegment = if (target == ParisWalkTarget.MONCEAU) reviewedMonceauStart else reviewedStart
    val endSegment = if (target == ParisWalkTarget.MONCEAU) reviewedMonceauEnd else reviewedEnd
    val result = route(sauval.point, destination.point) as? IgnWalkingRouteResult.Available ?: return null
    val checked = now()
    if (scope.date != checked.atZone(parisReviewZone).toLocalDate() ||
        result.retrievedAt > checked || checked > result.retrievedAt.plusSeconds(30) ||
        result.geometry.size !in 4..512 || result.distanceMeters !in 1.0..target.maxMeters ||
        result.estimatedDurationSeconds !in 1.0..target.maxSeconds ||
        !nearReviewedSegment(result.geometry.take(2), startSegment) ||
        !nearReviewedSegment(result.geometry.takeLast(2), endSegment)
    ) return null

    val graphDate = runCatching { LocalDate.parse(result.resourceVersion) }.getOrNull() ?: return null
    if (ChronoUnit.DAYS.between(graphDate, scope.date) !in 0..7) return null
    val endOfDay = scope.date.plusDays(1).atStartOfDay(scope.zone).toInstant()
    if (checked >= endOfDay) return null
    val request = ignPedestrianRequest(sauval.point, destination.point)
    val reviewed = ParisWalkEvidence(
        sauval, destination, result, request, ItineraryTimeWindow(checked, endOfDay),
        endpointContinuityVerified = true,
    ).plannerWalk(scope, checked) ?: return null
    return ParisDirectedWalkReview(scope, checked, result.distanceMeters, result.estimatedDurationSeconds,
        graphDate, reviewed.provenance.request, result.geometry.toList(), target)
}

private fun nearReviewedSegment(points: List<IgnRoutePoint>, reviewed: List<IgnRoutePoint>): Boolean =
    points.zip(reviewed).all { (point, published) ->
        hypot((point.longitude - published.longitude) * 73_200, (point.latitude - published.latitude) * 111_200) < 1.5
    }

internal fun pinnedMonceauWalkRequest(): URI = ignPedestrianRequest(sauval.point, vanDyck.point)

/** Require the fixed public route and both previously reviewed approach segments for local approval. */
internal fun isPinnedMonceauWalk(route: ParisDirectedWalkReview): Boolean =
    route.target == ParisWalkTarget.MONCEAU &&
        route.request == pinnedMonceauWalkRequest() &&
        route.geometry.size in 4..512 &&
        route.distanceMeters in 1.0..ParisWalkTarget.MONCEAU.maxMeters &&
        route.durationSeconds in 1.0..ParisWalkTarget.MONCEAU.maxSeconds &&
        ChronoUnit.DAYS.between(route.graphDate, route.scope.date) in 0..7 &&
        nearReviewedSegment(route.geometry.take(2), reviewedMonceauStart) &&
        nearReviewedSegment(route.geometry.takeLast(2), reviewedMonceauEnd)
