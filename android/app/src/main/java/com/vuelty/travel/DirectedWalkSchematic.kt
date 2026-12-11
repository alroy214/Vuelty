package com.vuelty.travel

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

internal data class RouteSchematicPoint(val east: Float, val south: Float)

/** Ordered IGN positions projected locally with equal east/north distance scale, not a basemap. */
internal fun projectParisRouteSchematic(geometry: List<IgnRoutePoint>): List<RouteSchematicPoint> {
    if (geometry.size !in 4..512) return emptyList()
    val first = geometry.first()
    val east = geometry.map { (it.longitude - first.longitude) * 73_200 }
    val north = geometry.map { (it.latitude - first.latitude) * 111_200 }
    if ((east + north).any { !it.isFinite() || it !in -4_000.0..4_000.0 }) return emptyList()
    val width = east.max() - east.min()
    val height = north.max() - north.min()
    val span = maxOf(width, height)
    if (span < 1.0) return emptyList()
    val centerE = (east.max() + east.min()) / 2
    val centerN = (north.max() + north.min()) / 2
    return geometry.indices.map { i ->
        RouteSchematicPoint(((east[i] - centerE) / span).toFloat(), ((centerN - north[i]) / span).toFloat())
    }
}

@Composable internal fun DirectedWalkSchematic(
    geometry: List<IgnRoutePoint>, target: ParisWalkTarget = ParisWalkTarget.TUILERIES,
) {
    val points = remember(geometry) { projectParisRouteSchematic(geometry) }
    if (points.isEmpty()) return
    val description = stringResource(if (target == ParisWalkTarget.MONCEAU)
        R.string.itinerary_monceau_walk_schematic_description else R.string.itinerary_walk_schematic_description)
    val colors = MaterialTheme.colorScheme
    Column {
        Text(stringResource(R.string.itinerary_walk_schematic_title), style = MaterialTheme.typography.titleSmall)
        Canvas(Modifier.fillMaxWidth().height(112.dp).semantics { contentDescription = description }) {
            drawRect(colors.surfaceVariant)
            val xSpan = points.maxOf { it.east } - points.minOf { it.east }
            val ySpan = points.maxOf { it.south } - points.minOf { it.south }
            val viewportWidth = (size.width - 28.dp.toPx()).coerceAtLeast(0f)
            val viewportHeight = (size.height - 28.dp.toPx()).coerceAtLeast(0f)
            if (viewportWidth <= 0f || viewportHeight <= 0f) return@Canvas
            val scale = minOf(viewportWidth / xSpan, viewportHeight / ySpan)
            fun pixel(p: RouteSchematicPoint) =
                Offset(center.x + p.east * scale, center.y + p.south * scale)
            points.zipWithNext().forEach { (from, to) ->
                drawLine(colors.primary, pixel(from), pixel(to), strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)
            }
            drawCircle(colors.primary, 5.dp.toPx(), pixel(points.first()))
            drawCircle(colors.surfaceVariant, 5.dp.toPx(), pixel(points.last()))
            drawCircle(colors.primary, 5.dp.toPx(), pixel(points.last()), style = Stroke(2.dp.toPx()))
        }
        Text(stringResource(R.string.itinerary_walk_schematic_start))
        Text(stringResource(if (target == ParisWalkTarget.MONCEAU)
            R.string.itinerary_monceau_walk_schematic_finish else R.string.itinerary_walk_schematic_finish))
    }
}
