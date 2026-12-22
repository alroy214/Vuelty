package com.vuelty.travel

import java.net.URI
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.ceil
import kotlin.math.hypot

private val parisEvidenceZone = ZoneId.of("Europe/Paris")
private val maximumParisEvidenceAge = Duration.ofHours(24)

internal data class ParisVisitEvidence(
    val date: LocalDate,
    val occurrenceId: String,
    val placeId: String,
    val opening: ItineraryTimeWindow,
    /** Ordinary public-entry window, after applying any date-specific exceptions. */
    val walkIn: ItineraryTimeWindow?,
    val officialSource: URI,
    val checkedAt: Instant
)

internal data class ParisAccessAnchor(val placeId: String, val point: IgnRoutePoint, val mapSource: URI)

internal data class ParisWalkEvidence(
    val from: ParisAccessAnchor,
    val to: ParisAccessAnchor,
    val result: IgnWalkingRouteResult,
    val request: URI,
    val validDuring: ItineraryTimeWindow,
    /** Independent mapping review: no uncovered street crossing at either snapped endpoint. */
    val endpointContinuityVerified: Boolean
)

internal data class ParisPlannerWalk(val input: ProposalRouteEvidence, val provenance: ParisWalkEvidence)
internal data class ParisPlannerVisit(val input: ProposalActivity, val provenance: ParisVisitEvidence)

/** Zero transfer only at the exact same place, within known public entry and freshness. */
internal fun ParisPlannerVisit.reviewedStay(now: Instant): ProposalRouteEvidence? {
    val entry = provenance.walkIn ?: return null
    val freshUntil = provenance.checkedAt.freshUntil(now) ?: return null
    val start = maxOf(now, entry.start)
    val end = minOf(entry.endExclusive, freshUntil)
    if (start >= end) return null
    return ProposalRouteEvidence(input.placeId, input.placeId, Duration.ZERO,
        ItineraryTimeWindow(start, end), input.sourceRef)
}

/** Converts only already reviewed evidence; no network calls or calendar writes. */
internal fun ParisVisitEvidence.plannerVisit(
    context: DayPreviewContext,
    proposedWindow: ItineraryTimeWindow,
    now: Instant
): ParisPlannerVisit? {
    val day = context.parisDay() ?: return null
    val entry = walkIn ?: return null
    val freshUntil = checkedAt.freshUntil(now) ?: return null
    if (date != context.date || occurrenceId.isBlank() || placeId.isBlank() ||
        (!officialSource.trustedHttps(venueHosts) && officialSource != parisPalaisRoyalSource) ||
        !day.contains(opening) || !opening.contains(entry) ||
        !entry.contains(proposedWindow) || proposedWindow.start < now || proposedWindow.endExclusive > freshUntil
    ) return null
    return ParisPlannerVisit(
        ProposalActivity(
            occurrenceId, placeId, proposedWindow, officialSource.toString(),
            CandidateOpeningHours.Known(listOf(opening)), listOf(entry), ProposalAdmission.WALK_IN_NOT_GUARANTEED
        ),
        this
    )
}

internal fun ParisWalkEvidence.plannerWalk(context: DayPreviewContext, now: Instant): ParisPlannerWalk? {
    val day = context.parisDay() ?: return null
    val route = result as? IgnWalkingRouteResult.Available ?: return null
    val freshUntil = route.retrievedAt.freshUntil(now) ?: return null
    if (!endpointContinuityVerified || from.placeId.isBlank() || to.placeId.isBlank() ||
        from.placeId == to.placeId || from.point == to.point ||
        !from.point.inPilotArea() || !to.point.inPilotArea() ||
        !from.mapSource.trustedHttps(ignHosts) || !to.mapSource.trustedHttps(ignHosts) ||
        !route.source.trustedHttps(ignHosts) || route.attribution.isBlank() || route.resourceVersion.isBlank() ||
        !request.matchesRoute(from.point, to.point) || route.geometry.size < 2 ||
        !route.estimatedDurationSeconds.isFinite() || route.estimatedDurationSeconds <= 0 ||
        route.estimatedDurationSeconds >= 86_400 || !route.distanceMeters.isFinite() ||
        route.distanceMeters <= 0 || route.geometry.any { !it.inPilotArea() }
    ) return null
    val first = route.geometry.first()
    val last = route.geometry.last()
    val firstDistance = localMeters(from.point, first)
    val lastDistance = localMeters(to.point, last)
    if (firstDistance >= 10 || lastDistance >= 10 || first == last ||
        firstDistance + lastDistance >= localMeters(from.point, last) + localMeters(to.point, first)
    ) return null

    // Only use the intersection of the caller-reviewed interval, this Paris day and the freshness window.
    val start = maxOf(day.start, validDuring.start, now)
    val end = minOf(day.endExclusive, validDuring.endExclusive, freshUntil)
    val duration = Duration.ofMillis(ceil(route.estimatedDurationSeconds * 1_000).toLong())
    if (start >= end || duration > Duration.between(start, end)) return null
    return ParisPlannerWalk(
        ProposalRouteEvidence(from.placeId, to.placeId, duration, ItineraryTimeWindow(start, end), request.toString()),
        copy(result = route.copy(geometry = route.geometry.toList()))
    )
}

private val venueHosts = setOf("www.paris.fr", "paris.fr", "www.louvre.fr", "louvre.fr",
    "petitpalais.paris.fr", "www.petitpalais.paris.fr", "api-www.louvre.fr")
private val ignHosts = setOf("data.geopf.fr", "cartes.gouv.fr")

private fun URI.trustedHttps(hosts: Set<String>) =
    scheme == "https" && host in hosts && userInfo == null && port == -1 && fragment == null

private fun URI.matchesRoute(from: IgnRoutePoint, to: IgnRoutePoint): Boolean {
    if (!trustedHttps(setOf("data.geopf.fr")) || path != "/navigation/itineraire") return false
    val fields = query?.split('&')?.map { it.split('=', limit = 2) } ?: return false
    if (fields.any { it.size != 2 } || fields.map { it.first() }.distinct().size != fields.size) return false
    val params = fields.associate { it.first() to it.last() }
    fun point(name: String, p: IgnRoutePoint): Boolean {
        val values = params[name]?.split(',') ?: return false
        return values.size == 2 && values[0].toDoubleOrNull() == p.longitude &&
            values[1].toDoubleOrNull() == p.latitude
    }
    return params.keys == setOf("resource", "start", "end", "profile", "optimization", "geometryFormat",
        "getSteps", "crs", "distanceUnit", "timeUnit") &&
        params["resource"] == "bdtopo-osrm" && params["profile"] == "pedestrian" &&
        params["optimization"] == "fastest" && params["geometryFormat"] == "geojson" &&
        params["getSteps"] == "false" && params["crs"] == "EPSG:4326" &&
        params["distanceUnit"] == "meter" && params["timeUnit"] == "second" &&
        point("start", from) && point("end", to)
}

private fun DayPreviewContext.parisDay(): ItineraryTimeWindow? = if (zone != parisEvidenceZone) null else
    ItineraryTimeWindow(date.atStartOfDay(zone).toInstant(), date.plusDays(1).atStartOfDay(zone).toInstant())

private fun Instant.freshUntil(now: Instant): Instant? {
    if (this > now || Duration.between(this, now) >= maximumParisEvidenceAge) return null
    return runCatching { plus(maximumParisEvidenceAge) }.getOrNull()
}

// Local scale only, used for the ~10m threshold within the Paris pilot envelope.
private fun localMeters(a: IgnRoutePoint, b: IgnRoutePoint) =
    hypot((a.longitude - b.longitude) * 73_200, (a.latitude - b.latitude) * 111_200)
