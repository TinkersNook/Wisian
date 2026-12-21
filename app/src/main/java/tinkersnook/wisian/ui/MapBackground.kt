package tinkersnook.wisian.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import kotlin.math.cos
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tinkersnook.wisian.Dem
import tinkersnook.wisian.Directions
import tinkersnook.wisian.DemStore
import tinkersnook.wisian.MapController
import tinkersnook.wisian.MapOptions
import tinkersnook.wisian.Markers
import tinkersnook.wisian.RouteBook
import tinkersnook.wisian.RouteLine
import tinkersnook.wisian.NavRuntime
import java.io.File
import kotlin.math.floor

private const val METRES_PER_DEGREE = 111320.0

/**
 * The offline map behind the track. It is centred on the estimate and scaled with the same metres-per-pixel the
 * track canvas uses, so the two always line up. [dark] picks the dark or standard map theme; the theme, hillshade,
 * contours and saved routes come from the layer settings.
 */
@Composable
fun MapBackground(file: File, dark: Boolean, modifier: Modifier = Modifier) {
    androidx.compose.runtime.SideEffect { tinkersnook.wisian.MapStats.spent(tinkersnook.wisian.MapStats.MAP_RECOMPOSE, 0) }
    val context = LocalContext.current
    val controller = remember(file.path) { MapController(context).also { tinkersnook.wisian.StartTrace.mark("map view created") } }
    var shown by remember(controller) { mutableStateOf(false) }
    var size by remember { mutableStateOf(IntSize.Zero) }

    DisposableEffect(controller) {
        onDispose {
            controller.destroy()
            NavRuntime.anchorValid = false
            NavRuntime.mapK = 1.0
        }
    }
    DisposableEffect(controller) {
        tinkersnook.wisian.MemoryCheck.viewSteps = listOf(
            "map tile cache" to { controller.purgeTiles() },
            "map overlays (trails, railway, bus)" to { controller.removeOverlays() },
        )
        tinkersnook.wisian.MemoryCheck.viewRestore = { controller.restoreOverlays() }
        onDispose { tinkersnook.wisian.MemoryCheck.viewSteps = emptyList(); tinkersnook.wisian.MemoryCheck.viewRestore = null }
    }
    val theme = NavRuntime.mapTheme
    val hillshade = NavRuntime.hillshade
    val contours = NavRuntime.contours
    val demVersion = DemStore.version
    val trails = NavRuntime.trailColours()
    val ncn = NavRuntime.ncnColourNow()
    val bridle = NavRuntime.bridleColourNow()
    val rail = NavRuntime.railColourNow()
    val bus = NavRuntime.busColourNow()
    val tube = NavRuntime.tubeColourNow()
    val fuel = NavRuntime.fuelColourNow()
    // What redraws the whole map, and what only swaps the layers over it. A change of travel mode alters only the second
    // (the trail, railway, bus and Underground colours follow the mode), so it leaves the base map alone. The fuel colour restyles the base map.
    val baseKey = listOf(file.lastModified(), dark, theme, hillshade, contours, demVersion, fuel, NavRuntime.tileThreads, NavRuntime.benchReload, NavRuntime.contourWidth, NavRuntime.contourColour, NavRuntime.hillshadeColour)
    val overlayKey = listOf(trails, ncn, bridle, rail, bus, tube, NavRuntime.tubeWidth, NavRuntime.railWidth, NavRuntime.ncnWidth, NavRuntime.footWidth, NavRuntime.cycleWidth, NavRuntime.bridleWidth)
    val applied = remember(controller) { arrayOfNulls<Any>(2) }
    val firstShow = remember(controller) { booleanArrayOf(true) }
    LaunchedEffect(controller, baseKey, overlayKey) {
        val options = MapOptions(
            theme, dark, hillshade, contours, DemStore.dir(), trails.first, trails.second,
            NavRuntime.widthFactor(NavRuntime.footWidth), NavRuntime.widthFactor(NavRuntime.cycleWidth),
            NavRuntime.contourColour, NavRuntime.widthFactor(NavRuntime.contourWidth), NavRuntime.hillshadeColour,
            ncn, NavRuntime.widthFactor(NavRuntime.cycleWidth),
            bridle, NavRuntime.widthFactor(NavRuntime.bridleWidth),
            rail, NavRuntime.widthFactor(NavRuntime.railWidth),
            bus, tube, NavRuntime.widthFactor(NavRuntime.tubeWidth), fuel,
        )
        if (shown && applied[0] == baseKey) {
            // Only the overlays changed: they are read off the main thread and swapped in; the map underneath is not redrawn.
            val overlays = withContext(Dispatchers.Default) { controller.prepareOverlays(file, options) }
            controller.setOverlays(overlays)
            applied[1] = overlayKey
            return@LaunchedEffect
        }
        shown = false
        applied[0] = null
        // The file, style and station list are read off the main thread so the screens can be built meanwhile; only the layers are put on screen here.
        val prepared = withContext(Dispatchers.Default) { controller.prepare(file, options) }
        shown = prepared != null && controller.attach(prepared)
        if (shown) { applied[0] = baseKey; applied[1] = overlayKey; tinkersnook.wisian.StartTrace.mark("map opened") }
        // A map newly opened over the person's position is centred on it, whatever view the previous map was left in.
        if (shown && firstShow[0]) {
            firstShow[0] = false
            NavRuntime.estimate()?.let { if (controller.covers(it.first, it.second)) { NavRuntime.panE = 0.0; NavRuntime.panN = 0.0 } }
        }
        NavRuntime.mapNote = if (shown) "" else "This map file could not be read. Try importing it again."
    }

    // Every saved route is read and its lines built off the main thread, hidden ones included, so showing one is only a filter.
    val routesOn = NavRuntime.showRoutes
    val routesTick = NavRuntime.routesTick
    val hiddenRoutes = NavRuntime.hiddenRoutes
    val routeBook = RouteBook.tick
    val allRoutes by produceState(emptyList(), routesOn, routesTick, routeBook, controller) {
        value = withContext(Dispatchers.Default) {
            val dir = context.getExternalFilesDir("routes")
            val lines = dir?.listFiles { f -> f.extension == "gpx" }?.flatMap { f ->
                val look = RouteBook.look(f.name)
                routeSegments(f).map { RouteLine(f.name, it, look.colour, NavRuntime.widthFactor(look.width)) }
            } ?: emptyList()
            controller.prepareRoutes(lines.map { RouteLine(it.name.removeSuffix(".gpx"), it.points, it.colour, it.width) })
            lines
        }
    }
    val routes = remember(allRoutes, routesOn, hiddenRoutes) { if (routesOn) allRoutes.filter { it.name !in hiddenRoutes } else emptyList() }
    LaunchedEffect(routes) { NavRuntime.routeLines = routes }
    LaunchedEffect(controller, shown, routes) { if (shown) controller.setRoutes(routes.map { RouteLine(it.name.removeSuffix(".gpx"), it.points, it.colour, it.width) }) }

    // The route being followed and its destination.
    val route = Directions.plan
    val destination = Directions.destination
    val other = Directions.other
    LaunchedEffect(controller, shown, route, destination, other) {
        if (shown) controller.setDirections(route, destination?.let { Pair(it.lat, it.lon) }, other)
    }

    // The person's markers, drawn above the routes.
    val markerSelected = Markers.selected
    val markerItems = Markers.shown()
    val markerScale = NavRuntime.touchDp / 48f
    LaunchedEffect(controller, shown, markerItems, markerSelected, markerScale) { if (shown) controller.setMarkers(markerItems, markerSelected, markerScale) }

    // Follow the estimate; before a start, sit on the map's own start view.
    val limit = NavRuntime.recalThresholdM
    val setting = NavRuntime.settingPosition
    val tilted = NavRuntime.tilt3d
    var lastView by remember(controller) { mutableStateOf(DoubleArray(3)) }

    /**
     * Moves the map to the position plus the pan. It does no waiting, so it runs at the start of every frame of the map
     * and the map stays in step with the track drawn over it. Returns the position the view is anchored to.
     */
    fun applyView(): Pair<Double, Double>? {
        if (!shown || size.width == 0) return null
        val zoom = NavRuntime.zoom
        val est = NavRuntime.estimate()
        val inside = est != null && controller.covers(est.first, est.second)
        NavRuntime.mapNote = ""   // a position outside the map is explained, with what to do about it, by the map help
        // No position yet: preview the typed coordinates if the map covers them, else the map's own start view.
        val preview = if (est == null) tinkersnook.wisian.engine.Coordinates.parseLatLon(NavRuntime.coordText)?.takeIf { controller.covers(it.first, it.second) } else null
        // While a position is being set the anchor stays put, so the map does not follow the marker as it is dragged.
        val held = if (setting && !inside) Pair(NavRuntime.refLat, NavRuntime.refLon) else null
        val at = (if (inside) est else held ?: preview ?: controller.startPosition()) ?: return null
        // Without a position the view is a preview, so show about a kilometre across rather than the track scale.
        // The pan is in track-canvas metres; the preview map is drawn at 8x that scale, so scale the pan to match.
        val k = if (est == null) 8.0 else 1.0
        // Setting a position switches between the preview scale and the track scale; rescale the zoom so the map
        // keeps the size the person chose.
        val prevK = NavRuntime.mapK
        val z = if (NavRuntime.anchorValid && prevK > 0.0 && prevK != k) (zoom * (k / prevK)).toFloat() else zoom
        if (z != zoom) NavRuntime.zoom = z
        val extraW = layoutExtraW()
        val extraH = layoutExtraH()
        val ppm = viewPixelsPerMetre(size.width.toFloat(), size.height.toFloat(), limit, z, extraW, extraH)
        // Allow zooming out until the map is about 100 km across (zoom 8); further out the file's coarse levels are too heavy to draw.
        val basePpm = viewPixelsPerMetre(size.width.toFloat(), size.height.toFloat(), limit, 1f, extraW, extraH)
        val mppAtZoom8 = cos(Math.toRadians(at.first)) * 40075016.686 / (controller.tileSizePx * 256.0)
        NavRuntime.minZoom = (k / (mppAtZoom8 * basePpm)).toFloat().coerceAtMost(0.1f)
        if (NavRuntime.zoom < NavRuntime.minZoom) NavRuntime.zoom = NavRuntime.minZoom
        val lat = at.first + NavRuntime.panN * k / METRES_PER_DEGREE
        val lon = at.second + NavRuntime.panE * k / (METRES_PER_DEGREE * cos(Math.toRadians(at.first)))
        NavRuntime.anchorLat = at.first
        NavRuntime.anchorLon = at.second
        NavRuntime.viewLat = lat
        NavRuntime.viewLon = lon
        NavRuntime.mapK = k
        NavRuntime.anchorValid = true
        val mpp = k / ppm
        val last = lastView
        if (last[0] != lat || last[1] != lon || last[2] != mpp.toDouble()) {
            last[0] = lat; last[1] = lon; last[2] = mpp.toDouble()
            controller.setView(lat, lon, mpp)
        }
        return at
    }

    // Each frame of the map first moves it to the current view.
    androidx.compose.runtime.SideEffect {
        controller.beforeDraw = { applyView() }
        NavRuntime.mapSync = { controller.redrawNow() }
    }
    DisposableEffect(controller) { onDispose { controller.beforeDraw = null; NavRuntime.mapSync = null } }

    LaunchedEffect(controller, shown, size, limit, setting, tilted, contours) {
        val scope = this
        lastView.fill(0.0)
        var demTile = ""
        snapshotFlow { listOf(NavRuntime.trackTick, NavRuntime.zoom, NavRuntime.coordText, NavRuntime.panE, NavRuntime.panN) }.collect {
            val t0 = System.nanoTime()
            val v0 = lastView[0]; val v1 = lastView[1]; val v2 = lastView[2]
            val at = applyView() ?: return@collect
            if (lastView[0] != v0 || lastView[1] != v1 || lastView[2] != v2) controller.redrawNow()
            tinkersnook.wisian.MapStats.spent(tinkersnook.wisian.MapStats.VIEW_UPDATE, System.nanoTime() - t0)
            // The elevation tile is read after the view has moved, so a fast pan or fling is never held up waiting for it.
            val tile = "${floor(at.first).toInt()},${floor(at.second).toInt()}"
            if (contours && tile != demTile) {
                demTile = tile
                scope.launch {
                    withContext(Dispatchers.Default) { Dem.grid(floor(at.first).toInt(), floor(at.second).toInt()) }
                    controller.redraw()
                }
            }
        }
    }

    // Keyed on the controller so a different map file gets its own view instead of the closed one.
    key(controller) {
        AndroidView(factory = { controller.surface }, modifier = modifier.onSizeChanged { size = it })
    }
}

private val routeSegmentCache = HashMap<String, Pair<Long, List<List<Pair<Double, Double>>>>>()

/** The thinned lines of a saved route, read from the file only when it is new or has changed. */
private fun routeSegments(file: File): List<List<Pair<Double, Double>>> {
    val stamp = file.lastModified()
    synchronized(routeSegmentCache) { routeSegmentCache[file.path]?.takeIf { it.first == stamp }?.let { return it.second } }
    val lines = Routes.segments(runCatching { file.readText() }.getOrDefault("")).map { Routes.simplify(Routes.thin(it), 2.0) }
    synchronized(routeSegmentCache) { routeSegmentCache[file.path] = Pair(stamp, lines) }
    return lines
}
