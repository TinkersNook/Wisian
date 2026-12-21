package tinkersnook.wisian.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.positionChanged
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import kotlin.math.abs
import kotlin.math.exp
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import tinkersnook.wisian.Directions
import tinkersnook.wisian.transitSymbolDp
import tinkersnook.wisian.MapStats
import tinkersnook.wisian.Marker
import tinkersnook.wisian.MarkerArt
import tinkersnook.wisian.MarkerLayer
import tinkersnook.wisian.Markers
import tinkersnook.wisian.NavRuntime
import tinkersnook.wisian.engine.StartRules
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

private val ConeColour = Color(0xFF22E0F0)
private const val FLING_FRICTION = 1.3f   // higher stops sooner
private const val FLING_FRICTION_3D = 1.0f  // tilted, across
private val LightMapDot = Color(0xFF4A2E8F)
private const val CONE_TAU_S = 0.12f   // how quickly the drawn cone follows the heading
private const val MARKER_LEAN_3D = 1.743f   // matches the upright symbols' stretch in the tilted view

/**
 * Pinch and drag as detectTransformGestures does, and when a one-finger drag is released, reports how fast it was
 * moving ([onFling], pixels per second) so the caller can let the map coast. [onStart] runs on every touch down.
 */
private suspend fun PointerInputScope.panZoomFling(onStart: () -> Unit, onGesture: (Offset, Float) -> Unit, onFling: (Offset) -> Unit) {
    awaitEachGesture {
        var zoom = 1f
        var pan = Offset.Zero
        var pastSlop = false
        var pinched = false
        val trail = FingerTrail()
        val slop = viewConfiguration.touchSlop
        awaitFirstDown(requireUnconsumed = false)
        onStart()
        do {
            val event = awaitPointerEvent()
            val cancelled = event.changes.any { it.isConsumed }
            if (!cancelled) {
                val zoomChange = event.calculateZoom()
                val panChange = event.calculatePan()
                if (!pastSlop) {
                    zoom *= zoomChange
                    pan += panChange
                    if (abs(1 - zoom) * event.calculateCentroidSize(useCurrent = false) > slop || pan.getDistance() > slop) pastSlop = true
                }
                if (pastSlop) {
                    if (zoomChange != 1f || panChange != Offset.Zero) onGesture(panChange, zoomChange)
                    if (event.changes.count { it.pressed } > 1) pinched = true
                    // Every sample the system batched into this event counts, so a slow frame does not lose the speed.
                    val first = event.changes[0]
                    for (h in first.historical) trail.add(h.uptimeMillis, h.position)
                    trail.add(first.uptimeMillis, first.position)
                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                }
            }
        } while (!cancelled && event.changes.any { it.pressed })
        if (pastSlop && !pinched) onFling(trail.velocity())
    }
}

/** The recent path of a finger, to tell how fast it was moving when it lifted. */
private class FingerTrail {
    private val t = LongArray(24)
    private val x = FloatArray(24)
    private val y = FloatArray(24)
    private var n = 0

    fun add(time: Long, p: Offset) {
        if (n > 0 && time <= t[(n - 1) % 24]) return
        t[n % 24] = time; x[n % 24] = p.x; y[n % 24] = p.y; n++
    }

    /** Pixels per second over the last 100 ms of movement; zero if there is too little to tell. */
    fun velocity(): Offset {
        if (n < 2) return Offset.Zero
        val last = (n - 1) % 24
        var from = last
        var k = n - 2
        while (k >= 0 && n - 1 - k < 24 && t[last] - t[k % 24] <= 100) { from = k % 24; k-- }
        val dt = t[last] - t[from]
        if (dt <= 0L) return Offset.Zero
        return Offset((x[last] - x[from]) / dt * 1000f, (y[last] - y[from]) / dt * 1000f)
    }
}

/** The file name of the saved route drawn under the point [at] of the map layer, if any. */
private fun routeAt(at: Offset, w: Float, h: Float, ppm: Float): String? {
    if (ppm <= 0f) return null
    val reach = 20f * android.content.res.Resources.getSystem().displayMetrics.density * NavRuntime.touchDp / 48f
    var best: String? = null
    var bestD = reach
    for (line in NavRuntime.routeLines) {
        var prev: Offset? = null
        for ((lat, lon) in line.points) {
            val q = Markers.pointToScreen(lat, lon, w, h, ppm)
            if (prev != null) {
                val d = segmentDistance(at, prev, q)
                if (d < bestD) { bestD = d; best = line.name }
            }
            prev = q
        }
    }
    return best
}

/** Distance from [p] to the segment [a]-[b]. */
private fun segmentDistance(p: Offset, a: Offset, b: Offset): Float {
    val dx = b.x - a.x; val dy = b.y - a.y
    val len2 = dx * dx + dy * dy
    val t = if (len2 == 0f) 0f else (((p.x - a.x) * dx + (p.y - a.y) * dy) / len2).coerceIn(0f, 1f)
    return hypot(p.x - (a.x + t * dx), p.y - (a.y + t * dy))
}

/** The marker whose pin is under the point [at] of the map layer, if any. The pin body sits above its map point on the screen. */
private fun markerAt(at: Offset, w: Float, h: Float, ppm: Float): Marker? {
    if (ppm <= 0f) return null
    val density = android.content.res.Resources.getSystem().displayMetrics.density * NavRuntime.touchDp / 48f
    val reach = 30f * density
    val radius = MarkerLayer.RADIUS_DP * density
    val turn = Math.toRadians(NavRuntime.mapRot.toDouble()).toFloat()
    var best: Marker? = null
    var bestD = reach
    for (m in Markers.shown()) {
        val p = Markers.toScreen(m, w, h, ppm)
        // The pin body stands upright on the screen, so on the turned map layer it sits at the turned offset from its point.
        val up = MarkerArt.lift(m.shape, radius) * (if (NavRuntime.tilt3d) MARKER_LEAN_3D else 1f)
        val bodyX = p.x - up * sin(turn); val bodyY = p.y - up * cos(turn)
        val d = min(hypot(at.x - bodyX, at.y - bodyY), hypot(at.x - p.x, at.y - p.y))
        if (d < bestD) { bestD = d; best = m }
    }
    return best
}

/** True when the point [at] is on the person's own position dot, which opens the send-my-location sheet. */
private fun onOwnPosition(at: Offset, w: Float, h: Float, ppm: Float): Boolean {
    if (ppm <= 0f) return false
    val here = NavRuntime.estimate() ?: return false
    val p = Markers.pointToScreen(here.first, here.second, w, h, ppm)
    return hypot(at.x - p.x, at.y - p.y) < 28f * android.content.res.Resources.getSystem().displayMetrics.density
}

/** Pixels per metre of the NAV view: the recalibrate ring spans about 36% of the short side at zoom 1. */
fun viewPixelsPerMetre(width: Float, height: Float, thresholdM: Double, zoom: Float, extraW: Float = 1f, extraH: Float = 1f): Float =
    (0.36f * min(width / extraW, height / extraH) / max(thresholdM, 10.0).toFloat() * zoom).coerceAtLeast(0.0001f)

/**
 * The NAV track view: the track around the current position, north up. Solid where GNSS gave the position,
 * dashed where it was dead reckoned. The inner dashed ring is the current error and the outer dotted ring is the
 * recalibrate limit. Zoom comes from [NavRuntime.zoom]. In set-position mode the marker can be dragged, and the
 * previous estimate stays as a faint ghost.
 *
 * Tapping a marker opens it; holding on empty map starts a new marker there. [mapDark] picks the dot's colours.
 *
 * The track is read inside the draw step, so only this canvas redraws as points arrive.
 */
@Composable
fun TrackCanvas(colors: StatusColors, mapDark: Boolean, modifier: Modifier = Modifier) {
    androidx.compose.runtime.SideEffect { MapStats.spent(MapStats.TRACK_RECOMPOSE, 0) }
    val setColour = MaterialTheme.colorScheme.primary
    val pixelsPerMetre = remember { floatArrayOf(1f) }   // shared with the drag handler
    val setting = NavRuntime.settingPosition
    // The cone eases towards the engine's heading every frame, so it turns smoothly and promptly between the engine's updates.
    val targetHeading = NavRuntime.ui?.headingDeg
    var shownHeading by remember { mutableFloatStateOf(Float.NaN) }
    LaunchedEffect(targetHeading) {
        val target = targetHeading?.toFloat() ?: return@LaunchedEffect
        if (shownHeading.isNaN()) { shownHeading = target; return@LaunchedEffect }
        var last = withFrameNanos { it }
        while (true) {
            val d = ((target - shownHeading + 540f) % 360f) - 180f
            if (abs(d) < 0.3f) { shownHeading = target; break }
            val now = withFrameNanos { it }
            val dt = ((now - last) / 1e9f).coerceIn(0f, 0.1f)
            last = now
            shownHeading = (shownHeading + d * (1f - exp(-dt / CONE_TAU_S)) + 360f) % 360f
        }
    }
    val choosing = Directions.choosing
    Canvas(
        modifier.pointerInput(setting, choosing) {
            // Markers: a tap on a pin opens it; holding on bare map drops a new one. Not while a position or destination is being picked.
            if (!setting && !choosing) {
                detectTapGestures(
                    onTap = { at ->
                        val w = size.width.toFloat(); val h = size.height.toFloat()
                        val marker = markerAt(at, w, h, pixelsPerMetre[0])
                        if (marker != null) Markers.selected = marker.id
                        else if (onOwnPosition(at, w, h, pixelsPerMetre[0])) NavRuntime.sendSheet = true
                        else {
                            val route = routeAt(at, w, h, pixelsPerMetre[0])
                            if (route != null) NavRuntime.routeScreen = route
                            else if (NavRuntime.mapZoomLevel >= 13.9 && pixelsPerMetre[0] > 0f) {
                                // A tap near a station or bus stop (drawn from zoom 14) offers it as a start or destination.
                                val p = Markers.fromScreen(at.x, at.y, w, h, pixelsPerMetre[0])
                                // Without a position the map is a wider preview, so a screen distance is worth mapK times as many metres.
                                val scale = if (NavRuntime.anchorValid) NavRuntime.mapK else 1.0
                                // The reach is the symbol's own size plus a fingertip margin, so it shrinks on the map as the symbols do when zoomed in.
                                val reachDp = transitSymbolDp(NavRuntime.mapZoomLevel.toFloat()) / 2f + 14f
                                Directions.lookupStation(p.first, p.second, (reachDp * density / pixelsPerMetre[0]).coerceAtLeast(12f) * scale)
                            }
                        }
                    },
                    onLongPress = { at ->
                        val hit = markerAt(at, size.width.toFloat(), size.height.toFloat(), pixelsPerMetre[0])
                        if (hit != null) Markers.selected = hit.id
                        else if (pixelsPerMetre[0] > 0f) {
                            val p = Markers.fromScreen(at.x, at.y, size.width.toFloat(), size.height.toFloat(), pixelsPerMetre[0])
                            Markers.draft = Markers.newAt(p.first, p.second)
                        }
                    },
                )
            }
        }.pointerInput(Unit) {
            run {
                // Pinch to zoom, drag to pan with a fling on release; the target button brings the view back to the position.
                coroutineScope {
                    var fling: Job? = null
                    panZoomFling(
                        onStart = { fling?.cancel() },
                        onGesture = { pan, zoom ->
                            val t0 = System.nanoTime()
                            NavRuntime.coordsTyped = false
                            val ppm = pixelsPerMetre[0]
                            if (ppm > 0f) {
                                NavRuntime.panE -= pan.x / ppm
                                NavRuntime.panN += pan.y / ppm
                            }
                            NavRuntime.zoom = (NavRuntime.zoom * zoom).coerceIn(NavRuntime.minZoom, 30f)
                            NavRuntime.mapSync?.invoke()
                            MapStats.spent(MapStats.PAN_GESTURE, System.nanoTime() - t0)
                        },
                        onFling = { v ->
                            fling = launch {
                                // Across and up/down glide separately: tilted, the far part of the map is squeezed vertically, so up/down glides further.
                                val tilted = NavRuntime.tilt3d
                                launch {
                                    var last = 0f
                                    AnimationState(0f, v.x).animateDecay(exponentialDecay(if (tilted) FLING_FRICTION_3D else FLING_FRICTION)) {
                                        val d = value - last
                                        last = value
                                        val ppm = pixelsPerMetre[0]
                                        if (ppm > 0f) { NavRuntime.panE -= d / ppm; NavRuntime.mapSync?.invoke() }
                                    }
                                }
                                launch {
                                    var last = 0f
                                    AnimationState(0f, if (tilted) v.y * NavRuntime.glide3dBoost else v.y).animateDecay(exponentialDecay(if (tilted) NavRuntime.glide3dFriction else FLING_FRICTION)) {
                                        val d = value - last
                                        last = value
                                        val ppm = pixelsPerMetre[0]
                                        if (ppm > 0f) { NavRuntime.panN += d / ppm; NavRuntime.mapSync?.invoke() }
                                    }
                                }
                            }
                        },
                    )
                }
            }
        },
    ) {
        if (NavRuntime.trackTick < 0) return@Canvas
        val drawStart = System.nanoTime()
        val points = NavRuntime.snapshotTrack()
        val errM = (NavRuntime.ui?.errM ?: 0).toDouble()
        val headingDeg = NavRuntime.ui?.headingDeg?.let { if (shownHeading.isNaN()) it.toFloat() else shownHeading }
        val thresholdM = NavRuntime.recalThresholdM
        val setMode = NavRuntime.settingPosition

        val ppm = viewPixelsPerMetre(size.width, size.height, thresholdM, NavRuntime.zoom, layoutExtraW(), layoutExtraH())
        pixelsPerMetre[0] = ppm
        NavRuntime.viewPpm = ppm
        val centre = Offset(size.width / 2 - NavRuntime.panE.toFloat() * ppm, size.height / 2 + NavRuntime.panN.toFloat() * ppm)
        val here = points.lastOrNull()
        fun screen(x: Double, y: Double) = if (here == null) centre else Offset(
            centre.x + (x - here.x).toFloat() * ppm,
            centre.y - (y - here.y).toFloat() * ppm,
        )

        val solid = Path()
        val dashed = Path()
        for (i in 1 until points.size) {
            val a = screen(points[i - 1].x, points[i - 1].y)
            val b = screen(points[i].x, points[i].y)
            val path = if (points[i].gnss && points[i - 1].gnss) solid else dashed
            path.moveTo(a.x, a.y)
            path.lineTo(b.x, b.y)
        }
        val width = 3.dp.toPx()
        val dash = PathEffect.dashPathEffect(floatArrayOf(14f, 10f))
        val dots = PathEffect.dashPathEffect(floatArrayOf(1f, 14f))

        clipRect(0f, 0f, size.width, size.height) {
            drawPath(solid, colors.gnss, style = Stroke(width))
            drawPath(dashed, colors.deadReckoning, style = Stroke(width, pathEffect = dash))

            if (here != null) {
                val fade = if (setMode) 0.4f else 1f
                val dotColour = if (here.gnss) colors.gnss else colors.deadReckoning
                if (!setMode && headingDeg != null) {
                    val len = 190.dp.toPx()
                    val half = 62.dp.toPx()
                    val cone = Path().apply {
                        moveTo(centre.x, centre.y)
                        lineTo(centre.x - half, centre.y - len)
                        lineTo(centre.x + half, centre.y - len)
                        close()
                    }
                    rotate(headingDeg, centre) { drawPath(cone, ConeColour.copy(alpha = 0.28f)) }
                }
                drawCircle(
                    colors.recalibrate, (thresholdM * ppm).toFloat(), centre,
                    style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, pathEffect = dots), alpha = fade,
                )
                // The error ring is left out once the error reaches the recalibrate limit, and comes back when it is smaller again.
                if (errM < thresholdM) drawCircle(
                    colors.deadReckoning, max((errM * ppm).toFloat(), 4.dp.toPx()), centre,
                    style = Stroke(3.dp.toPx(), cap = StrokeCap.Round, pathEffect = dash), alpha = fade,
                )
                drawCircle(dotColour.copy(alpha = 0.25f * fade), 14.dp.toPx(), centre)
                // White on a dark map; dark with a white ring on a light one, where plain white would vanish.
                if (mapDark) drawCircle(Color.White.copy(alpha = fade), 8.dp.toPx(), centre)
                else {
                    drawCircle(Color.White.copy(alpha = fade), 10.dp.toPx(), centre)
                    drawCircle(LightMapDot.copy(alpha = fade), 7.5.dp.toPx(), centre)
                }
            }

            if (setMode) {
                // The marker stays at the middle of the map; the map moves under it like choosing a destination.
                val at = Offset(size.width / 2, size.height / 2)
                val typed = StartRules.parseHeading(NavRuntime.headingText).value
                val heading = (typed ?: headingDeg?.toDouble() ?: 0.0).toFloat()
                val len = 190.dp.toPx()
                val half = 62.dp.toPx()
                val cone = Path().apply {
                    moveTo(at.x, at.y)
                    lineTo(at.x - half, at.y - len)
                    lineTo(at.x + half, at.y - len)
                    close()
                }
                rotate(heading, at) {
                    drawPath(cone, ConeColour.copy(alpha = 0.28f))
                    drawLine(setColour, at, Offset(at.x, at.y - 62.dp.toPx()), strokeWidth = 4.dp.toPx(), cap = StrokeCap.Round)
                    val head = Path().apply {
                        moveTo(at.x, at.y - 76.dp.toPx())
                        lineTo(at.x - 10.dp.toPx(), at.y - 58.dp.toPx())
                        lineTo(at.x + 10.dp.toPx(), at.y - 58.dp.toPx())
                        close()
                    }
                    drawPath(head, setColour)
                }
                drawCircle(setColour.copy(alpha = 0.5f), 30.dp.toPx(), at, style = Stroke(2.dp.toPx()))
                drawCircle(Color.White, 10.dp.toPx(), at)
                drawCircle(setColour, 10.dp.toPx(), at, style = Stroke(4.dp.toPx()))
            }
        }
        MapStats.spent(MapStats.TRACK_DRAW, System.nanoTime() - drawStart)
    }
}

/**
 * A saved log's logged GNSS fixes: solid where they were used, dotted where they were hidden from the engine
 * during a simulated outage. The first hidden fix is ringed and the first fix after it is filled.
 */
@Composable
fun LogTrackCanvas(summary: LogSummary?, colors: StatusColors, modifier: Modifier = Modifier, view: LogView? = null, planned: List<Pair<Double, Double>> = emptyList(), line: LineStyle? = null) {
    Canvas(modifier) {
        val track = summary?.track
        if (track == null || track.size < 2) return@Canvas
        val lat0 = track.sumOf { it.lat } / track.size
        val lon0 = track.sumOf { it.lon } / track.size
        val k = cos(Math.toRadians(lat0))
        fun xOf(f: TrackFix) = (f.lon - lon0) * k * 111320.0
        fun yOf(f: TrackFix) = (f.lat - lat0) * 111320.0
        var minX = xOf(track[0]); var maxX = minX
        var minY = yOf(track[0]); var maxY = minY
        for (f in track) {
            minX = min(minX, xOf(f)); maxX = max(maxX, xOf(f))
            minY = min(minY, yOf(f)); maxY = max(maxY, yOf(f))
        }
        val span = max(max(maxX - minX, maxY - minY), 20.0)
        val pad = 28.dp.toPx()
        val ppm = ((min(size.width, size.height) - 2 * pad) / span).toFloat() * (view?.zoom ?: 1f)
        val cx = ((minX + maxX) / 2 + (view?.panE ?: 0.0)).toFloat()
        val cy = ((minY + maxY) / 2 + (view?.panN ?: 0.0)).toFloat()
        fun screen(f: TrackFix) = Offset(
            size.width / 2 + (xOf(f).toFloat() - cx) * ppm,
            size.height / 2 - (yOf(f).toFloat() - cy) * ppm,
        )

        // The planned route, wide and faint under everything else.
        if (planned.size >= 2) {
            val pp = Path()
            planned.forEachIndexed { i, q -> val o = Offset(size.width / 2 + (((q.second - lon0) * k * 111320.0).toFloat() - cx) * ppm, size.height / 2 - (((q.first - lat0) * 111320.0).toFloat() - cy) * ppm); if (i == 0) pp.moveTo(o.x, o.y) else pp.lineTo(o.x, o.y) }
            drawPath(pp, PlannedColour.copy(alpha = 0.4f), style = Stroke(9.dp.toPx(), cap = StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
            drawPath(pp, PlannedColour.copy(alpha = 0.9f), style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
        }
        val solid = Path()
        val dotted = Path()
        for (i in 1 until track.size) {
            val a = screen(track[i - 1])
            val b = screen(track[i])
            val path = if (track[i].simulated || track[i - 1].simulated) dotted else solid
            path.moveTo(a.x, a.y)
            path.lineTo(b.x, b.y)
        }
        val width = (line?.widthDp ?: 4f).dp.toPx()
        val lineColour = line?.colour ?: colors.gnss
        drawPath(solid, Color.Black.copy(alpha = 0.35f), style = Stroke(width + 3.dp.toPx(), cap = StrokeCap.Round))
        drawPath(solid, lineColour, style = Stroke(width, cap = StrokeCap.Round))
        drawPath(
            dotted, lineColour.copy(alpha = 0.7f),
            style = Stroke(width, cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(2f, width * 3.5f))),
        )
        val firstSim = track.indexOfFirst { it.simulated }
        if (firstSim >= 0) {
            val at = screen(track[firstSim])
            drawCircle(Color.White, 7.dp.toPx(), at, style = Stroke(3.dp.toPx()))
            val back = (firstSim until track.size).firstOrNull { !track[it].simulated }
            if (back != null) drawCircle(lineColour, 7.dp.toPx(), screen(track[back]))
        }
    }
}
