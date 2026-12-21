package tinkersnook.wisian.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import tinkersnook.wisian.Area
import tinkersnook.wisian.ClipPlan
import tinkersnook.wisian.RangeSource
import tinkersnook.wisian.DemStore
import tinkersnook.wisian.MapController
import tinkersnook.wisian.MapOptions
import tinkersnook.wisian.MapStore
import tinkersnook.wisian.NavRuntime
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin

/** Metres of ground across the equator, as used to turn a zoom into a map scale. */
private const val EQUATOR_M = 40075016.686

private fun worldX(lon: Double, mapSize: Double) = (lon + 180.0) / 360.0 * mapSize

private fun worldY(lat: Double, mapSize: Double): Double {
    val s = sin(Math.toRadians(lat.coerceIn(-85.0, 85.0)))
    return (0.5 - ln((1 + s) / (1 - s)) / (4 * PI)) * mapSize
}

private fun lonAt(x: Double, mapSize: Double) = x / mapSize * 360.0 - 180.0

private fun latAt(y: Double, mapSize: Double): Double {
    val n = PI - 2 * PI * y / mapSize
    return Math.toDegrees(atan(0.5 * (exp(n) - exp(-n))))
}

/**
 * MAPS: cut a regional map out of a map that is already on the phone. Pan and zoom the preview so the area you
 * want sits inside the frame (the part outside it is dimmed so you can see what surrounds it); the size of the new
 * map is worked out from the map's index and shown against the free space. Zooming out takes in a bigger area and a
 * bigger file. With [editName] set, the saved region is shown in the frame so its edges can be adjusted and the map
 * cut again, replacing it.
 */
@Composable
fun RegionPicker(editName: String? = null, preferFile: String? = null, centre: Pair<Double, Double>? = null, suggestedName: String? = null, onDismiss: () -> Unit) {
    val edit = editName?.let { MapStore.regionInfo(it) }
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    // Maps that can be cut from over the internet: the map sources not already on this phone.
    val online = MapStore.sources.filter { it.kind == "map" && MapStore.maps.none { m -> m.name == it.fileName } }
    // A choice is an installed map's file name, or the address of an online map.
    // Given a place, start from an installed map that covers it, else the first online map, so the frame opens on that place.
    val centreChoice = remember {
        centre?.let { c ->
            MapStore.maps.firstOrNull { m -> MapStore.boundsOf(m)?.let { a -> c.first in a.minLat..a.maxLat && c.second in a.minLon..a.maxLon } == true }?.name ?: online.firstOrNull()?.url
        }
    }
    var choice by remember {
        mutableStateOf(edit?.sourceName ?: centreChoice ?: online.firstOrNull { it.fileName == preferFile }?.url ?: MapStore.defaultName.ifEmpty { MapStore.maps.firstOrNull()?.name ?: online.firstOrNull()?.url ?: "" })
    }
    val isOnline = choice.startsWith("https://")
    val installed = MapStore.maps.firstOrNull { it.name == choice }?.file
    val choiceLabel = if (isOnline) (online.firstOrNull { it.url == choice }?.name ?: choice.substringAfterLast('/')) else choice.removeSuffix(".map")
    var name by remember { mutableStateOf(suggestedName ?: "Region") }
    var problem by remember { mutableStateOf("") }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().statusBarsPadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (editName != null) "Edit " + editName.removeSuffix(".map") else "Regional map", style = MaterialTheme.typography.titleLarge)
                Text(
                    "Pan and zoom until the area you want is inside the frame. Zoom out for a bigger area and a bigger file. The map is cut from " +
                        choiceLabel + (if (isOnline) " over the internet, so only the area you choose is downloaded" else "") +
                        (if (editName != null) " and replaces the old one." else "."),
                    style = MaterialTheme.typography.bodySmall,
                )
                if (editName == null && MapStore.maps.size + online.size > 1) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp)
                        for (m in MapStore.maps) {
                            if (m.name == choice) Button(onClick = { }, modifier = modifier) { Text(m.name.removeSuffix(".map"), maxLines = 1) }
                            else OutlinedButton(onClick = { choice = m.name }, modifier = modifier) { Text(m.name.removeSuffix(".map"), maxLines = 1) }
                        }
                        for (s in online) {
                            if (s.url == choice) Button(onClick = { }, modifier = modifier) { Text(s.name, maxLines = 1) }
                            else OutlinedButton(onClick = { choice = s.url }, modifier = modifier) { Text(s.name, maxLines = 1) }
                        }
                    }
                }
                if (editName != null && edit == null) {
                    Text("There is no record of where this map was cut from, so its area cannot be edited.")
                    TextButton(onClick = onDismiss) { Text("Close") }
                } else if (isOnline) {
                    key(choice) {
                        OnlinePicker(choice, dark, name, problem, { problem = it }, { name = it }, onDismiss, edit?.area, editName, Modifier.weight(1f), centre)
                    }
                } else if (installed == null) {
                    Text(
                        if (editName != null) "The map this region was cut from is no longer on this phone, so its area cannot be edited."
                        else "No map to cut from.",
                    )
                    TextButton(onClick = onDismiss) { Text("Close") }
                } else {
                    key(installed.path) {
                        PickerMap(
                            installed, { a -> MapStore.planCut(installed, a) }, { a, n, replace -> MapStore.startCut(installed, a, n, replace) },
                            dark, name, problem, { problem = it }, { name = it }, onDismiss,
                            editArea = edit?.area, fixedName = editName, modifier = Modifier.weight(1f), centre = centre,
                        )
                    }
                }
            }
        }
    }
}

/** The source of an online map, opened the first time it is needed. */
private class RemoteHolder(val url: String) {
    val source: RangeSource by lazy { MapStore.openRemote(url) }
}

/**
 * A map on a server: first a small overview of it is built, once, for choosing the area (a few MB, kept for next
 * time); then the picker runs on that, measuring and cutting the chosen area straight from the server.
 */
@Composable
private fun OnlinePicker(
    url: String,
    dark: Boolean,
    name: String,
    problem: String,
    setProblem: (String) -> Unit,
    setName: (String) -> Unit,
    onDismiss: () -> Unit,
    editArea: Area?,
    fixedName: String?,
    modifier: Modifier,
    centre: Pair<Double, Double>?,
) {
    var overviewFile by remember(url) { mutableStateOf(MapStore.overviewFor(url)) }
    var failure by remember(url) { mutableStateOf("") }
    var attempt by remember(url) { mutableIntStateOf(0) }
    val building = MapStore.overview
    LaunchedEffect(url, attempt) {
        if (overviewFile != null) return@LaunchedEffect
        failure = ""
        MapStore.buildOverview(url, NavRuntime.mapsWifiOnly) { f, error ->
            if (f != null) overviewFile = f else failure = error ?: "The overview could not be made."
        }
    }
    val file = overviewFile
    if (file == null) {
        Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)) {
            if (failure.isEmpty()) {
                Text("Getting a small overview of the map (a few MB) so you can choose the area.")
                val total = building?.totalBytes ?: -1L
                if (total > 0) LinearProgressIndicator(progress = { ((building?.doneBytes ?: 0L).toFloat() / total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                else LinearProgressIndicator(Modifier.fillMaxWidth())
            } else {
                Text(failure, color = MaterialTheme.colorScheme.error)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { attempt++ }) { Text("Try again") }
                    OutlinedButton(onClick = onDismiss) { Text("Cancel") }
                }
            }
        }
    } else {
        val remote = remember(url) { RemoteHolder(url) }
        PickerMap(
            file, { a -> MapStore.planCut(remote.source, a) }, { a, n, replace -> MapStore.startCutOnline(url, a, n, NavRuntime.mapsWifiOnly, replace) },
            dark, name, problem, setProblem, setName, onDismiss, editArea, fixedName, modifier, centre,
        )
    }
}

@Composable
private fun PickerMap(
    source: java.io.File,
    planCut: (Area) -> ClipPlan,
    startCut: (Area, String, Boolean) -> String?,
    dark: Boolean,
    name: String,
    problem: String,
    setProblem: (String) -> Unit,
    setName: (String) -> Unit,
    onDismiss: () -> Unit,
    editArea: Area?,
    fixedName: String?,
    modifier: Modifier,
    centre: Pair<Double, Double>? = null,
) {
    val ctx = LocalContext.current
    val controller = remember(source.path) { MapController(ctx, cacheTiles = 16) }
    DisposableEffect(controller) { onDispose { controller.destroy(clearCache = false) } }
    var shown by remember(controller) { mutableStateOf(false) }
    var viewSize by remember { mutableStateOf(IntSize.Zero) }
    var lat by remember(controller) { mutableDoubleStateOf(0.0) }
    var lon by remember(controller) { mutableDoubleStateOf(0.0) }
    var zoom by remember(controller) { mutableDoubleStateOf(7.0) }
    var placed by remember(controller) { mutableStateOf(false) }
    var estimate by remember { mutableStateOf("Measuring…") }
    var tooBig by remember { mutableStateOf(false) }
    var ready by remember { mutableStateOf(false) }

    LaunchedEffect(controller) {
        // Opening and styling the map is done off the main thread; only the attaching is done on it.
        val prepared = withContext(kotlinx.coroutines.Dispatchers.Default) { controller.prepare(source, MapOptions(0, dark, hillshade = false, contours = false, demDir = DemStore.dir())) }
        shown = prepared != null && controller.attach(prepared)
        if (!shown) setProblem("That map could not be read.")
    }

    // The scale in world pixels across the whole map at this zoom.
    val mapSize = controller.tileSizePx * 2.0.pow(zoom)

    // First view: the whole map, centred.
    LaunchedEffect(shown, viewSize) {
        if (!shown || viewSize.width == 0 || placed) return@LaunchedEffect
        val b = controller.bounds() ?: return@LaunchedEffect
        if (editArea != null) {
            // Fit the saved region inside the frame.
            lat = (editArea.minLat + editArea.maxLat) / 2
            lon = (editArea.minLon + editArea.maxLon) / 2
            val frameW = viewSize.width.toDouble()
            val frameH = viewSize.height.toDouble()
            val spanX = (editArea.maxLon - editArea.minLon) / 360.0
            val spanY = worldY(editArea.minLat, 1.0) - worldY(editArea.maxLat, 1.0)
            val ms = minOf(frameW / spanX.coerceAtLeast(1e-9), frameH / spanY.coerceAtLeast(1e-9))
            zoom = (ln(ms / controller.tileSizePx) / ln(2.0)).coerceIn(MIN_ZOOM, MAX_ZOOM)
            placed = true
            return@LaunchedEffect
        }
        // Start on the given centre (a destination), else the current position, else the typed one, else the map's own start, at a size that draws quickly.
        val est = NavRuntime.estimate()
        val typed = tinkersnook.wisian.engine.Coordinates.parseLatLon(NavRuntime.coordText)
        val at = (centre?.takeIf { controller.covers(it.first, it.second) } ?: est?.takeIf { controller.covers(it.first, it.second) } ?: typed?.takeIf { controller.covers(it.first, it.second) }
            ?: controller.startPosition()) ?: Pair((b.minLat + b.maxLat) / 2, (b.minLon + b.maxLon) / 2)
        lat = at.first
        lon = at.second
        zoom = START_ZOOM
        placed = true
    }

    // The area in view.
    fun visibleArea(): Area {
        val ms = controller.tileSizePx * 2.0.pow(zoom)
        val cx = worldX(lon, ms)
        val cy = worldY(lat, ms)
        val hw = viewSize.width / 2.0
        val hh = viewSize.height / 2.0
        return Area(latAt(cy + hh, ms), lonAt(cx - hw, ms), latAt(cy - hh, ms), lonAt(cx + hw, ms))
    }

    // Show the map where the view is.
    LaunchedEffect(shown, viewSize, lat, lon, zoom, placed) {
        if (!shown || !placed || viewSize.width == 0 || zoom < RENDER_ZOOM) return@LaunchedEffect
        controller.setView(lat, lon, cos(Math.toRadians(lat)) * EQUATOR_M / mapSize)
        controller.redraw()
    }

    // Work out the size once the view has stopped moving.
    LaunchedEffect(shown, viewSize, lat, lon, zoom, placed) {
        if (!shown || !placed || viewSize.width == 0) return@LaunchedEffect
        ready = false
        estimate = "Measuring…"
        delay(400.milliseconds)
        val area = visibleArea()
        val result = withContext(Dispatchers.IO) { runCatching { planCut(area) } }
        val plan = result.getOrNull()
        if (plan == null) {
            val why = result.exceptionOrNull()?.message ?: ""
            estimate = if ("outside" in why) "This part is outside the map. Pan back over it." else "Could not measure this area: $why"
            tooBig = true
        } else {
            val free = MapStore.freeBytes()
            tooBig = plan.totalBytes * 11 / 10 > free
            estimate = "About " + sizeText(plan.totalBytes) + " · free space " + sizeText(free) +
                if (tooBig) ". Too big: zoom in." else ""
            ready = true
        }
    }

    val frame = MaterialTheme.colorScheme.primary
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // The map view is the area that gets cut: a fixed-shape rectangle, the same for a new map and an edit.
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            Box(
                Modifier.aspectRatio(FRAME_ASPECT.toFloat()).clip(RoundedCornerShape(14.dp))
                    .border(BorderStroke(3.dp, frame), RoundedCornerShape(14.dp))
                    .onSizeChanged { viewSize = it }
                    .pointerInput(controller) {
                        detectTransformGestures { _, pan, zoomChange, _ ->
                            if (!placed) return@detectTransformGestures
                            val ms = controller.tileSizePx * 2.0.pow(zoom)
                            val cx = worldX(lon, ms) - pan.x
                            val cy = worldY(lat, ms) - pan.y
                            val newZoom = (zoom + ln(zoomChange.toDouble()) / ln(2.0)).coerceIn(MIN_ZOOM, MAX_ZOOM)
                            lon = lonAt(cx, ms).coerceIn(-179.9, 179.9)
                            lat = latAt(cy, ms).coerceIn(-84.0, 84.0)
                            zoom = newZoom
                        }
                    },
            ) {
                key(controller) {
                    AndroidView(factory = { controller.surface }, modifier = Modifier.fillMaxSize())
                }
            }
        }
        Text(estimate, color = if (tooBig) MaterialTheme.colorScheme.error else Color.Unspecified, style = MaterialTheme.typography.bodyMedium)
        if (problem.isNotEmpty()) Text(problem, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        if (fixedName == null) {
            OutlinedTextField(
                value = name,
                onValueChange = setName,
                label = { Text("Name for the new map") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f).heightIn(min = NavRuntime.touchDp.dp)) { Text("Cancel") }
            Button(
                enabled = ready && !tooBig,
                onClick = {
                    val error = startCut(visibleArea(), fixedName ?: name, fixedName != null)
                    if (error == null) onDismiss() else setProblem(error)
                },
                modifier = Modifier.weight(1f).heightIn(min = NavRuntime.touchDp.dp),
            ) { Text(if (fixedName != null) "Replace" else "Create") }
        }
    }
}

/** Width over height of the cut area (and of the map view that shows it). */
private const val FRAME_ASPECT = 4.0 / 3.0

/** The widest view: further out the map file's coarse levels are very large blocks that are slow and heavy to draw. */
private const val MIN_ZOOM = 8.0
private const val MAX_ZOOM = 15.0
private const val RENDER_ZOOM = MIN_ZOOM
private const val START_ZOOM = 9.0
