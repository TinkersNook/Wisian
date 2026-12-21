package tinkersnook.wisian.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import tinkersnook.wisian.NavRuntime
import tinkersnook.wisian.ReplayResult
import tinkersnook.wisian.engine.Mode
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

/** Colour and thickness of a log's track. */
class LineStyle(val colour: Color, val widthDp: Float)

/** The Footpaths, Cycle paths, Bridleways, Railways or Saved routes colour and thickness (Layers) for the travel mode a log was recorded in. */
fun logLineStyle(modeName: String?): LineStyle {
    val mode = runCatching { Mode.valueOf(modeName ?: "") }.getOrDefault(NavRuntime.selectedMode)
    val (colour, level) = when (mode) {
        Mode.FOOT -> Pair(NavRuntime.footColour, NavRuntime.footWidth)
        Mode.BIKE -> Pair(NavRuntime.cycleColour, NavRuntime.cycleWidth)
        Mode.HORSE -> Pair(NavRuntime.bridleColour, NavRuntime.bridleWidth)
        Mode.TRAIN -> Pair(NavRuntime.railColour, NavRuntime.railWidth)
        else -> Pair(NavRuntime.routeColour, NavRuntime.routeWidth)
    }
    return LineStyle(Color(colour), 4f * NavRuntime.widthFactor(level))
}

/** The colour of a planned route, as on the NAV map. */
internal val PlannedColour = Color(0xFF4FC3F7)

/** Metre coordinates of a replay around its own centre, so drawing only scales and offsets. */
private class ReplayGeo(r: ReplayResult) {
    val lat0: Double
    val lon0: Double
    val k: Double
    val centreX: Double
    val centreY: Double
    val span: Double

    init {
        val lats = r.truth.map { it.lat } + r.estimate.map { it.lat }
        val lons = r.truth.map { it.lon } + r.estimate.map { it.lon }
        lat0 = if (lats.isEmpty()) 0.0 else lats.average()
        lon0 = if (lons.isEmpty()) 0.0 else lons.average()
        k = cos(Math.toRadians(lat0))
        val xs = lons.map { (it - lon0) * k * 111320.0 }
        val ys = lats.map { (it - lat0) * 111320.0 }
        val minX = xs.minOrNull() ?: 0.0
        val maxX = xs.maxOrNull() ?: 0.0
        val minY = ys.minOrNull() ?: 0.0
        val maxY = ys.maxOrNull() ?: 0.0
        centreX = (minX + maxX) / 2
        centreY = (minY + maxY) / 2
        span = max(max(maxX - minX, maxY - minY), 20.0)
    }
}

/**
 * Replay view at [tMs] (milliseconds since the log start). The logged GNSS track is solid (faint for the part still
 * to come), the engine's dead-reckoned stretches are dashed, and a line joins the estimate to the GNSS fix at that
 * moment. The ring marks where the drift was largest.
 */
@Composable
fun ReplayCanvas(result: ReplayResult, tMs: Long, colors: StatusColors, modifier: Modifier = Modifier, compare: Boolean = true, view: LogView? = null, planned: List<Pair<Double, Double>> = emptyList(), line: LineStyle = logLineStyle(null)) {
    val geo = remember(result) { ReplayGeo(result) }
    val truthPoints = if (compare) result.truth else emptyList()
    Canvas(modifier) {
        val pad = 28.dp.toPx()
        val zoom = view?.zoom ?: 1f
        val panE = view?.panE ?: 0.0
        val panN = view?.panN ?: 0.0
        val ppm = ((min(size.width, size.height) - 2 * pad) / geo.span).toFloat() * zoom
        fun screen(lat: Double, lon: Double) = Offset(
            size.width / 2 + (((lon - geo.lon0) * geo.k * 111320.0 - geo.centreX - panE).toFloat()) * ppm,
            size.height / 2 - (((lat - geo.lat0) * 111320.0 - geo.centreY - panN).toFloat()) * ppm,
        )
        val now = result.startMs + tMs

        // The planned route, wide and faint under everything else.
        if (planned.size >= 2) {
            val pp = Path()
            planned.forEachIndexed { i, q -> val o = screen(q.first, q.second); if (i == 0) pp.moveTo(o.x, o.y) else pp.lineTo(o.x, o.y) }
            drawPath(pp, PlannedColour.copy(alpha = 0.4f), style = Stroke(9.dp.toPx(), cap = StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
            drawPath(pp, PlannedColour.copy(alpha = 0.9f), style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
        }


        val w = line.widthDp.dp.toPx()
        val round = StrokeCap.Round
        // The main line is the engine's estimate, or the satellite track where there is no estimate.
        val mainAll = Path()
        val mainDone = Path()
        if (result.estimate.isNotEmpty()) {
            for (i in 1 until result.estimate.size) {
                val a = result.estimate[i - 1]; val b = result.estimate[i]
                val p0 = screen(a.lat, a.lon); val p1 = screen(b.lat, b.lon)
                mainAll.moveTo(p0.x, p0.y); mainAll.lineTo(p1.x, p1.y)
                if (b.tMs <= now) { mainDone.moveTo(p0.x, p0.y); mainDone.lineTo(p1.x, p1.y) }
            }
        } else {
            for (i in 1 until result.truth.size) {
                val a = result.truth[i - 1]; val b = result.truth[i]
                val p0 = screen(a.lat, a.lon); val p1 = screen(b.lat, b.lon)
                mainAll.moveTo(p0.x, p0.y); mainAll.lineTo(p1.x, p1.y)
                if (b.tMs <= now) { mainDone.moveTo(p0.x, p0.y); mainDone.lineTo(p1.x, p1.y) }
            }
        }
        // A dark halo keeps the line readable over the map; the part still to come is faint.
        drawPath(mainAll, Color.Black.copy(alpha = 0.35f), style = Stroke(w + 3.dp.toPx(), cap = round))
        drawPath(mainAll, line.colour.copy(alpha = 0.35f), style = Stroke(w, cap = round))
        drawPath(mainDone, line.colour, style = Stroke(w, cap = round))

        // The satellite track to compare with, dotted.
        if (truthPoints.isNotEmpty() && result.estimate.isNotEmpty()) {
            val dots = PathEffect.dashPathEffect(floatArrayOf(1f, w * 2.5f))
            val satAll = Path()
            val satDone = Path()
            for (i in 1 until truthPoints.size) {
                val a = truthPoints[i - 1]; val b = truthPoints[i]
                val p0 = screen(a.lat, a.lon); val p1 = screen(b.lat, b.lon)
                satAll.moveTo(p0.x, p0.y); satAll.lineTo(p1.x, p1.y)
                if (b.tMs <= now) { satDone.moveTo(p0.x, p0.y); satDone.lineTo(p1.x, p1.y) }
            }
            drawPath(satAll, line.colour.copy(alpha = 0.35f), style = Stroke(w, cap = round, pathEffect = dots))
            drawPath(satDone, line.colour, style = Stroke(w, cap = round, pathEffect = dots))
        }

        // Where the estimate was not using satellites, dashed in the estimating colour.
        val dr = Path()
        for (i in 1 until result.estimate.size) {
            val a = result.estimate[i - 1]; val b = result.estimate[i]
            if (b.tMs > now || b.gnss) continue
            val p0 = screen(a.lat, a.lon); val p1 = screen(b.lat, b.lon)
            dr.moveTo(p0.x, p0.y); dr.lineTo(p1.x, p1.y)
        }
        drawPath(dr, colors.deadReckoning, style = Stroke(w, cap = round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f))))

        val lat = if (compare) result.maxDriftLat else null
        val lon = if (compare) result.maxDriftLon else null
        if (lat != null && lon != null) drawCircle(Color.White, 9.dp.toPx(), screen(lat, lon), style = Stroke(2.dp.toPx()))

        val e = result.estimateAt(tMs)
        val g = if (compare) result.truthAt(tMs) else null
        if (e != null && g != null) {
            val pe = screen(e.lat, e.lon)
            val pg = screen(g.lat, g.lon)
            drawLine(Color.White.copy(alpha = 0.7f), pg, pe, 2.dp.toPx())
            drawCircle(colors.gnss, 6.dp.toPx(), pg, style = Stroke(2.dp.toPx()))
            drawCircle(if (e.gnss) colors.gnss else colors.deadReckoning, 7.dp.toPx(), pe)
        } else if (e != null) {
            drawCircle(colors.deadReckoning, 7.dp.toPx(), screen(e.lat, e.lon))
        }
    }
}
