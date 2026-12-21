package tinkersnook.wisian.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlin.math.pow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tinkersnook.wisian.DemStore
import tinkersnook.wisian.MapController
import tinkersnook.wisian.MapOptions
import tinkersnook.wisian.MapStore
import tinkersnook.wisian.NavRuntime
import tinkersnook.wisian.RoadSource
import kotlin.math.cos
import kotlin.math.max

private const val METRES_PER_DEGREE = 111320.0
private const val EQUATOR_M = 40075016.686
private const val MAX_SPAN_ZOOM = 8.0

/** How a log's map and track are viewed: zoom, and the pan from the track's centre in metres east and north. */
class LogView {
    var zoom by mutableFloatStateOf(1f)
    var panE by mutableDoubleStateOf(0.0)
    var panN by mutableDoubleStateOf(0.0)

    fun reset() {
        zoom = 1f
        panE = 0.0
        panN = 0.0
    }

    /** Centres the view on a position, zoomed in at least a little so the move shows. */
    fun centreOn(frame: TrackFrame, lat: Double, lon: Double) {
        zoom = max(zoom, 2f)
        panE = (lon - frame.lon) * cos(Math.toRadians(frame.lat)) * METRES_PER_DEGREE
        panN = (lat - frame.lat) * METRES_PER_DEGREE
    }
}

/** Pinch to zoom and drag to pan [view]; double tap resets. [spanM] is the metres the track fills at zoom 1. */
fun Modifier.logGestures(view: LogView, spanM: Double): Modifier = this
    .pointerInput(view) { detectTapGestures(onDoubleTap = { view.reset() }) }
    .pointerInput(view, spanM) {
        detectTransformGestures { _, pan, zoomChange, _ ->
            val base = (minOf(size.width, size.height) - 2 * 28.dp.toPx()) / spanM
            val ppm = base * view.zoom
            if (ppm > 0.0) {
                view.panE -= pan.x / ppm
                view.panN += pan.y / ppm
            }
            view.zoom = (view.zoom * zoomChange).coerceIn(0.2f, 60f)
        }
    }

/** The centre of a track and the metres across its longer side (at least 20). */
class TrackFrame(val lat: Double, val lon: Double, val spanM: Double)

/** The frame around [points] (latitude, longitude), or null when there are none. */
fun trackFrame(points: List<Pair<Double, Double>>): TrackFrame? {
    if (points.isEmpty()) return null
    val minLat = points.minOf { it.first }
    val maxLat = points.maxOf { it.first }
    val minLon = points.minOf { it.second }
    val maxLon = points.maxOf { it.second }
    val lat = (minLat + maxLat) / 2
    val widthM = (maxLon - minLon) * cos(Math.toRadians(lat)) * METRES_PER_DEGREE
    val heightM = (maxLat - minLat) * METRES_PER_DEGREE
    return TrackFrame(lat, (minLon + maxLon) / 2, max(max(widthM, heightM), 20.0))
}

/**
 * The installed map under a log's track, scaled so [frame] fills the box the same way the track canvases do (28 dp
 * margin). The default map is tried first, then the others; with none covering the track a note says so.
 */
@Composable
fun LogMapBehind(frame: TrackFrame, view: LogView, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val mapDark = NavRuntime.mapStyle == 0 || (NavRuntime.mapStyle == 2 && dark)
    val files = MapStore.maps.map { it.file }.sortedBy { if (it == MapStore.defaultFile()) 0 else 1 }
    val controller = remember { MapController(context, cacheTiles = 32, flat = true) }
    DisposableEffect(controller) { onDispose { controller.destroy(clearCache = false) } }
    var size by remember { mutableStateOf(IntSize.Zero) }
    // Null while looking, "" when a map covers the track, otherwise the note to show.
    var note by remember { mutableStateOf<String?>(null) }

    val trails = NavRuntime.trailColours()
    val ncn = NavRuntime.ncnColourNow()
    val bridle = NavRuntime.bridleColourNow()
    LaunchedEffect(controller, files.map { it.path }, frame.lat, frame.lon, mapDark, trails, ncn, bridle) {
        note = null
        if (files.isEmpty()) { note = "No offline map installed, so no map is shown"; return@LaunchedEffect }
        // The first map, the default first, whose area holds the track; its header is read off the main thread, and only that map is opened.
        val covering = withContext(Dispatchers.Default) {
            files.firstOrNull { f -> RoadSource.bounds(f)?.let { b -> frame.lat >= b[0] && frame.lat <= b[2] && frame.lon >= b[1] && frame.lon <= b[3] } == true }
        }
        if (covering != null) {
            val options = MapOptions(NavRuntime.mapTheme, mapDark, hillshade = false, contours = false, demDir = DemStore.dir(), footColour = trails.first, trails.second, NavRuntime.widthFactor(NavRuntime.footWidth), NavRuntime.widthFactor(NavRuntime.cycleWidth), 0, 1f, 0, ncn, NavRuntime.widthFactor(NavRuntime.cycleWidth), bridle, NavRuntime.widthFactor(NavRuntime.bridleWidth))
            // Opening the file and restyling it is the slow part, so it is done off the main thread; only the attaching is done on it.
            val prepared = withContext(Dispatchers.Default) { controller.prepare(covering, options) }
            if (prepared != null && controller.attach(prepared) && controller.covers(frame.lat, frame.lon)) { note = ""; return@LaunchedEffect }
        }
        note = "No installed map covers this log"
    }

    val padPx = with(density) { 28.dp.toPx() }
    val ppm = if (size.width == 0) 0.0 else (minOf(size.width, size.height) - 2 * padPx) / frame.spanM
    val mpp = if (ppm > 0.0) 1.0 / (ppm * view.zoom) else 0.0
    val cosLat = cos(Math.toRadians(frame.lat))
    val tooWide = mpp > 0.0 && mpp > cos(Math.toRadians(frame.lat)) * EQUATOR_M / (controller.tileSizePx * 2.0.pow(MAX_SPAN_ZOOM))
    LaunchedEffect(controller, note, size, frame.lat, frame.lon, frame.spanM, view.zoom, view.panE, view.panN) {
        if (note != "" || mpp <= 0.0 || tooWide) return@LaunchedEffect
        controller.setView(frame.lat + view.panN / METRES_PER_DEGREE, frame.lon + view.panE / (METRES_PER_DEGREE * cosLat), mpp)
        controller.redraw()
    }

    Box(modifier.onSizeChanged { size = it }) {
        key(controller) {
            AndroidView(factory = { controller.surface }, modifier = Modifier.fillMaxSize())
        }
        val message = when {
            note == null -> null
            note != "" -> note
            tooWide -> "This log covers too large an area to draw the map"
            else -> null
        }
        if (message != null) {
            Text(
                message,
                Modifier.align(Alignment.BottomCenter).padding(8.dp).background(MaterialTheme.colorScheme.background.copy(alpha = 0.8f)).padding(horizontal = 8.dp, vertical = 2.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
