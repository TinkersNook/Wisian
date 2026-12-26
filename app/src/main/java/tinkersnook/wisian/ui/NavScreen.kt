package tinkersnook.wisian.ui

import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import kotlin.math.cos
import kotlin.math.sin
import kotlin.time.Duration.Companion.milliseconds
import tinkersnook.wisian.engine.Mode
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import tinkersnook.wisian.Directions
import tinkersnook.wisian.RouteRecorder
import tinkersnook.wisian.NavRuntime
import tinkersnook.wisian.MapStore
import tinkersnook.wisian.NavService
import tinkersnook.wisian.StartPosition
import tinkersnook.wisian.engine.Coordinates
import tinkersnook.wisian.engine.StartRules


/**
 * NAV tab: status row, position fields, then the map filling the rest with the controls on top.
 * Each block reads only the values it shows, so a fast-changing value redraws its own block only.
 */
@Composable
fun NavScreen(dark: Boolean, onDarkChange: (Boolean) -> Unit, actions: AppActions) {
    androidx.compose.runtime.SideEffect { tinkersnook.wisian.MapStats.spent(tinkersnook.wisian.MapStats.NAV_RECOMPOSE, 0) }
    val colors = Palettes.colors(NavRuntime.palette, dark)
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        StatusRow(colors, actions)
        Fields()
        Box(
            Modifier.weight(1f).fillMaxWidth().clipToBounds().background(MaterialTheme.colorScheme.surfaceVariant).border(BorderStroke(1.dp, MaterialTheme.colorScheme.outline)),
        ) {
            val mapFile = MapStore.defaultFile()
            androidx.compose.runtime.LaunchedEffect(mapFile == null) {
                if (mapFile == null) { NavRuntime.minZoom = 0.1f; NavRuntime.anchorValid = false; NavRuntime.mapK = 1.0 }
            }
            val mapDark = if (mapFile != null) NavRuntime.mapStyle == 0 || (NavRuntime.mapStyle == 2 && dark) else dark
            androidx.compose.runtime.LaunchedEffect(Unit) { tinkersnook.wisian.Markers.load() }
            // The map and the track tilt together; the controls stay upright.
            TiltBox(NavRuntime.tilt3d, Modifier.fillMaxSize()) {
            if (mapFile != null) {
                MapBackground(mapFile, mapDark, Modifier.fillMaxSize())
            }
            TrackCanvas(colors, mapDark, Modifier.fillMaxSize())
            }
            MapOverlay(colors, actions)
            if (Directions.choosing) DirectionsChooser(Modifier.align(Alignment.BottomStart).padding(start = 10.dp, bottom = 10.dp, end = NavRuntime.touchDp.dp + 20.dp))
            BenchmarkBanner(Modifier.align(Alignment.TopCenter))
            BenchmarkRunner()
            MarkerSheets()
            StationSheet()
            BusStopSheet()
            LocationSheets()
        }
        DirectionsWatcher()
        // The result of a position check is not written under the map (it would move the layout); the target button scans while it runs.
        if (NavRuntime.message.isNotEmpty()) {
            val shown = NavRuntime.message
            androidx.compose.runtime.LaunchedEffect(shown) {
                kotlinx.coroutines.delay(8000.milliseconds)
                if (NavRuntime.message == shown) NavRuntime.message = ""
            }
        }
        if (NavRuntime.verifyNote.isNotEmpty()) {
            androidx.compose.runtime.LaunchedEffect(NavRuntime.verifyNote) {
                if (NavRuntime.verifyNote != "Checking the position…") {
                    kotlinx.coroutines.delay(8000.milliseconds)
                    NavRuntime.verifyNote = ""
                }
            }
        }
        if (MapStore.defaultFile() != null) Hint("Map data © OpenStreetMap contributors", Modifier.align(Alignment.End))
    }
}

/** Offers the travel mode that fits how the phone is moving, when it differs from the one selected. */
@Composable
private fun ModeSuggestionCard(actions: AppActions, modifier: Modifier = Modifier) {
    val offer = NavRuntime.modeSuggestion ?: return
    val (doing, name) = if (offer == Mode.FOOT) "walking" to "Walking" else "cycling" to "Cycling"
    Column(
        modifier.background(MaterialTheme.colorScheme.background.copy(alpha = 0.92f), RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text("Looks like you're $doing. Switch to $name?", style = MaterialTheme.typography.bodyMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { NavRuntime.modeSuggestion = null; NavRuntime.setMode(offer); actions.saveSettings() }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Switch") }
            TextButton(onClick = { NavService.instance?.dismissModeSuggestion() }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Not now") }
        }
    }
}

/** One state at a time as a symbol, text and colour, so it never relies on colour alone. */
@Composable
private fun StatusRow(colors: StatusColors, actions: AppActions) {
    val running = NavRuntime.running
    val ui = NavRuntime.ui
    val sim = NavRuntime.simRemainingS
    val (label, symbol, color) = when {
        NavRuntime.settingPosition -> Triple("SET POSITION", "✛", MaterialTheme.colorScheme.primary)
        !running -> Triple("NOT RUNNING", "■", colors.notRunning)
        ui == null || ui.noStart -> Triple("NO POSITION", "○", colors.noStart)
        ui.stateName == "RECALIBRATE" -> Triple("CHECK POSITION", "▲", colors.recalibrate)
        ui.fromNetwork && NavRuntime.mastHeard && ui.stateName == "DEAD RECKONING" -> Triple("PHONE MAST", "◈", colors.deadReckoning)
        ui.stateName == "DEAD RECKONING" ->
            Triple("ESTIMATING" + (if (sim > 0) " (SIM " + durationText(sim.toLong()) + ")" else if (sim < 0) " (SATELLITES OFF)" else ""), "◆", colors.deadReckoning)
        else -> Triple("SATELLITES", "●", colors.gnss)
    }
    val speedMps = (NavRuntime.ui?.speedTenths ?: 0) / 10.0
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(symbol, color = color, fontSize = 20.sp)
        Text(label, Modifier.weight(1f), color = color, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, maxLines = 1)
        // Tapping the travel mode opens a small list to change it.
        var modeMenu by remember { mutableStateOf(false) }
        Box {
            Box(Modifier.clickable { modeMenu = true }.padding(horizontal = 6.dp, vertical = 2.dp)) { ModeIcon(NavRuntime.selectedMode, 28.dp) }
            DropdownMenu(expanded = modeMenu, onDismissRequest = { modeMenu = false }) {
                for (m in Mode.entries) {
                    DropdownMenuItem(
                        leadingIcon = { ModeIcon(m, 24.dp) },
                        text = { Text(m.name.lowercase().replaceFirstChar { it.uppercase() }, fontWeight = if (m == NavRuntime.selectedMode) FontWeight.Bold else FontWeight.Normal) },
                        onClick = { NavRuntime.setMode(m); actions.saveSettings(); modeMenu = false },
                    )
                }
            }
        }
        Text(speedText(speedMps, NavRuntime.speedUnit), fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
    }
}

/** Latitude/longitude and heading. They follow the estimate about once a second unless being edited. */
@Composable
private fun Fields() {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = NavRuntime.coordText,
            onValueChange = {
                NavRuntime.coordText = it
                NavRuntime.editing = true
                if (NavRuntime.settingPosition) {
                    Coordinates.parseLatLon(it)?.let { p ->
                        NavRuntime.setLat = p.first
                        NavRuntime.setLon = p.second
                        NavRuntime.panToTyped(p.first, p.second)
                    }
                }
            },
            label = { Text("Lat, long") },
            singleLine = true,
            modifier = Modifier.weight(2.5f),
        )
        OutlinedTextField(
            value = NavRuntime.headingText,
            onValueChange = {
                NavRuntime.headingText = it
                NavRuntime.editing = true
            },
            label = { Text("Heading", maxLines = 1) },
            suffix = if (NavRuntime.headingText.isEmpty()) null else ({ Text("°") }),   // an empty field keeps its label whole
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.weight(1f),
        )
    }
}

/** Controls drawn over the map. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun MapOverlay(colors: StatusColors, actions: AppActions) {
    androidx.compose.runtime.SideEffect { tinkersnook.wisian.MapStats.spent(tinkersnook.wisian.MapStats.OVERLAY_RECOMPOSE, 0) }
    var directionsOpen by remember { mutableStateOf(false) }
    var directionsSearch by remember { mutableStateOf(false) }   // opened by press and hold: the search box takes focus
    val touch = NavRuntime.touchDp.dp
    val setting = NavRuntime.settingPosition
    val accent = MaterialTheme.colorScheme.primary
    val controlFill = MaterialTheme.colorScheme.background.copy(alpha = 0.85f)
    val controlBorder = MaterialTheme.colorScheme.outline

    // While setting a position, the coordinates follow whatever is at the middle of the map.
    androidx.compose.runtime.LaunchedEffect(setting) {
        if (setting) androidx.compose.runtime.snapshotFlow { NavRuntime.viewLat to NavRuntime.viewLon }.collect { NavRuntime.syncSetFromView() }
    }

    // The first position of a run opens the map that covers it, so the map starts where the person is.
    val positionKnown = NavRuntime.estimate() != null
    androidx.compose.runtime.LaunchedEffect(positionKnown) { if (positionKnown) Directions.openMapAtFirstFix() }

    // Switching Location on centres the view on the position at once: the held one if there is one, otherwise a scan starts and centres on the first position found.
    var wasOn by remember { mutableStateOf(NavRuntime.locationOn) }
    androidx.compose.runtime.LaunchedEffect(NavRuntime.locationOn) {
        val on = NavRuntime.locationOn
        if (on && !wasOn && !NavRuntime.settingPosition) {
            if (NavRuntime.estimate() != null) {
                NavRuntime.panE = 0.0
                NavRuntime.panN = 0.0
                Directions.openMapForPosition()
            } else {
                NavRuntime.locating = true
                NavService.instance?.locateNow()
            }
        }
        wasOn = on
    }

    // While scanning, wait for the first position, then centre on it; give up after 90 s.
    androidx.compose.runtime.LaunchedEffect(NavRuntime.locating) {
        if (!NavRuntime.locating) return@LaunchedEffect
        var waited = 0L
        while (NavRuntime.locating && NavRuntime.estimate() == null && waited < 90_000L) {
            kotlinx.coroutines.delay(250.milliseconds)
            waited += 250
        }
        if (NavRuntime.locating) {
            if (NavRuntime.estimate() != null) {
                NavRuntime.panE = 0.0
                NavRuntime.panN = 0.0
                Directions.openMapForPosition()
            } else {
                NavRuntime.message = if (NavRuntime.locationOn) "No position yet. Hold the target button to set one."
                else "Location is off, so the phone cannot find your position. Turn it on, or hold the target button to set one."
            }
            NavRuntime.locating = false
        }
    }

    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize().padding(10.dp)) {
        // The room above the three buttons at the bottom left (route toggle, Directions, Layers): the card stops there, whatever size the phone and the button size setting make them.
        val cardRoom = (maxHeight - (touch * 3 + 24.dp + 8.dp)).coerceAtLeast(96.dp)
        Compass(colors, Modifier.align(Alignment.TopEnd).offset(y = 3.dp)) { NavRuntime.headingUp = !NavRuntime.headingUp; actions.saveSettings() }
        // Flat or tilted map, under the compass and the same size as it whatever the button size is set to.
        Box(
            Modifier.align(Alignment.TopEnd).padding(top = 68.dp).size(56.dp).clip(RoundedCornerShape(16.dp)).background(controlFill)
                .border(BorderStroke(1.dp, controlBorder), RoundedCornerShape(16.dp)).clickable { NavRuntime.tilt3d = !NavRuntime.tilt3d; actions.saveSettings() },
            contentAlignment = Alignment.Center,
        ) { Text(if (NavRuntime.tilt3d) "2D" else "3D", color = accent, fontWeight = FontWeight.Bold, fontSize = 16.sp) }
        // Temporary: the map zoom level, to judge where routes and trails are best seen.
        var zoomShown by remember { mutableDoubleStateOf(NavRuntime.mapZoomLevel) }
        val navShown = NavRuntime.currentTab == 0
        androidx.compose.runtime.LaunchedEffect(navShown) { while (navShown) { zoomShown = NavRuntime.mapZoomLevel; kotlinx.coroutines.delay(250.milliseconds) } }
        Text("z %.1f".format(zoomShown), color = accent, fontSize = 13.sp, modifier = Modifier.align(Alignment.TopEnd).padding(top = 128.dp, end = 8.dp))

        // The pin marks the middle of the map, which sits lower than the middle of the area while the map turns.
        if (Directions.choosing) ChoosePin(Modifier.align(Alignment.Center).offset(y = with(LocalDensity.current) { turnShift().toDp() }))

        // A map added while a trip waits for one lets the trip carry on.
        androidx.compose.runtime.LaunchedEffect(MapStore.maps.size) { Directions.mapsChanged() }
        androidx.compose.runtime.LaunchedEffect(Directions.destination, Directions.plan, MapStore.maps.size) { Directions.ensureDisplayMap() }

        // Across the top, clear of the compass: the message when no directions are on screen (no route found, arrival), or where to and what next while
        // following Directions or a retrace.
        Column(Modifier.align(Alignment.TopStart).fillMaxWidth().padding(end = 76.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (!setting && !Directions.choosing) ModeSuggestionCard(actions, Modifier)
            if (!directionsActive() && !setting && !Directions.choosing) InfoCard(Modifier, cardRoom)
            if (directionsActive() && !setting) DirectionsPanel(actions, Modifier, cardRoom)
            if (RouteRecorder.recording && !directionsActive() && !setting && !Directions.choosing) RecordingCard(Modifier)
            if (RouteRecorder.finishing != null && !directionsActive() && !setting && !Directions.choosing) RecordFinishCard(actions, Modifier)
            if (!setting && !Directions.choosing) MapHelpCard({ actions.saveSettings() }, Modifier)
            if (!setting && !Directions.choosing && !directionsActive() && !RouteRecorder.recording) AppUpdateCard(Modifier)
        }

        // Stop sits between Layers and minus while following Directions or a retrace. Recording is ended by its own button.
        if (directionsActive() && !setting && !Directions.choosing) {
            Box(
                Modifier.align(Alignment.BottomCenter).height(touch).widthIn(min = 88.dp).clip(RoundedCornerShape(12.dp)).background(controlFill)
                    .border(BorderStroke(1.dp, controlBorder), RoundedCornerShape(12.dp)).clickable { Directions.stop() }.padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center,
            ) { Text("Stop", color = accent) }
        }

        // Directions above Layers. Both are hidden while a position is being set or a destination chosen, when the bottom has other buttons.
        if (!setting && !Directions.choosing) {
            Column(Modifier.align(Alignment.BottomStart), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // Flips between the shortest route and the paths route while one is followed (the other shows as a dotted line); by bus it steps through the ways found.
                if (directionsActive() && (Directions.other != null || Directions.busOptions.size > 1) && !Directions.busy && !Directions.retracing) {
                    var busSteps by remember { mutableIntStateOf(0) }
                    Box(
                        Modifier.size(touch).clip(RoundedCornerShape(12.dp)).background(controlFill)
                            .border(BorderStroke(1.dp, controlBorder), RoundedCornerShape(12.dp))
                            .clickable {
                                busSteps++
                                // By bus the toggle steps through the ways found, each drawn on the map in turn.
                                if (Directions.busOptions.size > 1) Directions.showBus((Directions.busChoice + 1) % Directions.busOptions.size)
                                else { Directions.swap(); actions.saveSettings() }
                            },
                        contentAlignment = Alignment.Center,
                    ) { RouteToggleIcon(if (Directions.busOptions.size > 1) busSteps else Directions.swapCount) }
                }
                Box(
                    Modifier.size(touch).clip(RoundedCornerShape(12.dp)).background(controlFill)
                        .border(BorderStroke(1.dp, controlBorder), RoundedCornerShape(12.dp))
                        .combinedClickable(onClick = { directionsSearch = false; directionsOpen = true }, onLongClick = { directionsSearch = true; directionsOpen = true }),
                    contentAlignment = Alignment.Center,
                ) { DirectionsIcon(accent) }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(
                        Modifier.size(touch).clip(RoundedCornerShape(12.dp)).background(controlFill)
                            .border(BorderStroke(1.dp, controlBorder), RoundedCornerShape(12.dp)).clickable { NavRuntime.layersOpen = true },
                        contentAlignment = Alignment.Center,
                    ) {
                        Canvas(Modifier.size(24.dp)) {
                            val w = size.width
                            val h = size.height
                            for (k in 0..2) {
                                val dy = k * h * 0.25f
                                val path = Path().apply {
                                    moveTo(w / 2, h * 0.12f + dy)
                                    lineTo(w * 0.92f, h * 0.34f + dy)
                                    lineTo(w / 2, h * 0.56f + dy)
                                    lineTo(w * 0.08f, h * 0.34f + dy)
                                    close()
                                }
                                if (k == 0) drawPath(path, accent, style = Stroke(2.5f))
                                else drawPath(Path().apply { moveTo(w * 0.08f, h * 0.34f + dy); lineTo(w / 2, h * 0.56f + dy); lineTo(w * 0.92f, h * 0.34f + dy) }, accent, style = Stroke(2.5f))
                            }
                        }
                    }
                    RecordButton(colors.deadReckoning, accent, touch, controlFill, controlBorder)
                }
            }
        }
        if (directionsOpen) DirectionsSheet(actions, focusSearch = directionsSearch) { directionsOpen = false }
        if (NavRuntime.layersOpen) {
            BottomPanel(onDismiss = { NavRuntime.layersOpen = false }) {
                Column(
                    Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text("Layers", style = MaterialTheme.typography.titleLarge)
                    LayersPanel(actions)
                }
            }
        }

        // Zoom column: reticle, plus, minus, evenly spaced.
        Column(Modifier.align(Alignment.BottomEnd), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                Modifier.size(touch).clip(RoundedCornerShape(12.dp)).background(controlFill)
                    .border(BorderStroke(1.dp, controlBorder), RoundedCornerShape(12.dp))
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onTap = {
                                // Without a position a tap scans for one; with one it centres the view, and if already centred it checks the position is current.
                                val known = NavRuntime.estimate() != null
                                val moved = NavRuntime.panE != 0.0 || NavRuntime.panN != 0.0
                                when {
                                    NavRuntime.locating -> NavRuntime.locating = false      // tap again to stop
                                    !known -> {
                                        NavRuntime.locating = true
                                        NavService.instance?.locateNow()
                                    }
                                    else -> {
                                        // A fresh satellite or mast position replaces the held one; without one the held position (manual or dead reckoning) is centred.
                                        val fixed = NavService.instance?.useLatestFix() == true
                                        val held = !fixed && NavRuntime.ui?.stateName != "GNSS"
                                        if (moved) { NavRuntime.panE = 0.0; NavRuntime.panN = 0.0 }
                                        if (held) NavService.instance?.verifyPosition()   // a held position is checked against the mast
                                        // A position set by hand or carried by dead reckoning is asked to be replaced by the phone's own.
                                        if (held && NavRuntime.locationOn) {
                                            NavService.instance?.locateNow()
                                        }
                                        Directions.openMapForPosition()
                                    }
                                }
                            },
                            onLongPress = { if (!NavRuntime.settingPosition) NavRuntime.beginSetPosition() },
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (NavRuntime.locating || NavRuntime.verifyNote == "Checking the position…") {
                    RadarScan(accent)
                } else {
                    Canvas(Modifier.size(24.dp)) {
                        val c = Offset(size.width / 2, size.height / 2)
                        drawCircle(accent, radius = size.width * 0.28f, center = c, style = Stroke(2.5f))
                        drawLine(accent, Offset(c.x, 0f), Offset(c.x, size.height), 2.5f)
                        drawLine(accent, Offset(0f, c.y), Offset(size.width, c.y), 2.5f)
                    }
                }
            }
            ZoomButton("+", touch) { NavRuntime.zoom = (NavRuntime.zoom * 1.5f).coerceAtMost(30f) }
            ZoomButton("−", touch) { NavRuntime.zoom = (NavRuntime.zoom / 1.5f).coerceAtLeast(NavRuntime.minZoom) }
        }

        if (setting) SetButtons(Modifier.align(Alignment.BottomStart).padding(end = touch + 20.dp), touch)
    }
}

/** Radar sweep shown in place of the crosshair while a first position is being found. */
@Composable
private fun RadarScan(colour: Color) {
    if (NavRuntime.currentTab != 0) return   // the tab stays alive while hidden; nothing animates then
    val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "radar")
    val sweep by t.animateFloat(
        0f, 360f,
        androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(1800, easing = androidx.compose.animation.core.LinearEasing)),
        label = "sweep",
    )
    val ping by t.animateFloat(
        0f, 1f,
        androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(1800, easing = androidx.compose.animation.core.LinearEasing)),
        label = "ping",
    )
    Canvas(Modifier.size(30.dp)) {
        val c = Offset(size.width / 2, size.height / 2)
        val r = size.width / 2 - 1f
        drawCircle(colour.copy(alpha = 0.7f), r, c, style = Stroke(2f))
        drawCircle(colour.copy(alpha = 0.35f), r * 0.55f, c, style = Stroke(1.5f))
        drawLine(colour.copy(alpha = 0.3f), Offset(c.x, c.y - r), Offset(c.x, c.y + r), 1.5f)
        drawLine(colour.copy(alpha = 0.3f), Offset(c.x - r, c.y), Offset(c.x + r, c.y), 1.5f)
        // Fading wedge trailing the sweep line, and a ping ring that grows and fades.
        drawArc(colour.copy(alpha = 0.45f), sweep - 70f, 70f, true, Offset(c.x - r, c.y - r), androidx.compose.ui.geometry.Size(2 * r, 2 * r))
        val a = Math.toRadians(sweep.toDouble())
        drawLine(colour, c, Offset(c.x + (r * cos(a)).toFloat(), c.y + (r * sin(a)).toFloat()), 2.5f)
        drawCircle(colour.copy(alpha = (1f - ping) * 0.8f), r * ping, c, style = Stroke(1.5f))
    }
}

@Composable
private fun ZoomButton(text: String, size: androidx.compose.ui.unit.Dp, onClick: () -> Unit) {
    val accent = MaterialTheme.colorScheme.primary
    val controlFill = MaterialTheme.colorScheme.background.copy(alpha = 0.85f)
    val controlBorder = MaterialTheme.colorScheme.outline
    Box(
        Modifier.size(size).clip(RoundedCornerShape(12.dp)).background(controlFill)
            .border(BorderStroke(1.dp, controlBorder), RoundedCornerShape(12.dp)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(text, fontSize = 24.sp, color = accent) }
}

/** Set position on the left, Cancel on the right, left of the zoom column. */
@Composable
private fun SetButtons(modifier: Modifier, touch: androidx.compose.ui.unit.Dp) {
    val pad = PaddingValues(horizontal = 8.dp)
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            onClick = { applySetPosition() },
            modifier = Modifier.weight(1f).height(touch),
            contentPadding = pad,
        ) { Text("Set position", maxLines = 1) }
        OutlinedButton(
            onClick = { NavRuntime.cancelSetPosition() },
            modifier = Modifier.width(96.dp).height(touch),
            contentPadding = pad,
            colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(containerColor = MaterialTheme.colorScheme.background),
        ) { Text("Cancel", maxLines = 1) }
    }
}

/** Sends the marker position and heading to the engine, or keeps them for the start if sensing is not up yet. */
private fun applySetPosition() {
    val coords = Coordinates.parseLatLon(NavRuntime.coordText) ?: Pair(NavRuntime.setLat, NavRuntime.setLon)
    val heading = StartRules.parseHeading(NavRuntime.headingText)
    if (!heading.valid) {
        NavRuntime.message = "Heading must be 0 to 360."
        return
    }
    val service = NavService.instance
    if (service != null) {
        service.setKnownPosition(coords.first, coords.second, 5.0, heading.value)
    } else {
        NavRuntime.pendingStart = StartPosition(coords.first, coords.second, 5.0, heading.value)
        NavRuntime.message = "Position kept; used when sensing starts."
    }
    NavRuntime.cancelSetPosition(keep = true)
}

/**
 * The ring takes the status colour and the pointer shows the heading. With north up the N sits at the top and the pointer
 * turns; with the map turned (heading-up) the pointer stays up and the N moves round the ring to where north is. A tap
 * switches between the two ([onTap]).
 */
@Composable
private fun Compass(colors: StatusColors, modifier: Modifier, onTap: () -> Unit) {
    val ui = NavRuntime.ui
    val color = when {
        !NavRuntime.running -> colors.notRunning
        ui == null || ui.noStart -> colors.noStart
        ui.stateName == "RECALIBRATE" -> colors.recalibrate
        ui.stateName == "DEAD RECKONING" -> colors.deadReckoning
        else -> colors.gnss
    }
    val heading = (ui?.headingDeg ?: NavRuntime.phoneHeading ?: 0).toFloat()
    val controlFill = MaterialTheme.colorScheme.background.copy(alpha = 0.6f)
    val description = if (NavRuntime.headingUp) "Compass. The map follows your heading. Tap for north up." else "Compass. North is up. Tap to turn the map with your heading."
    Box(modifier.size(56.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxSize().clip(RoundedCornerShape(28.dp)).background(controlFill).clickable(onClick = onTap).semantics { contentDescription = description })
        Canvas(Modifier.fillMaxSize()) {
            // The ring has a gap where the N sits, at the top with north up.
            val r = size.minDimension / 2 - 2f
            rotate(NavRuntime.mapRot) {
                drawArc(
                    color, startAngle = -72f, sweepAngle = 324f, useCenter = false,
                    topLeft = Offset(size.width / 2 - r, size.height / 2 - r), size = androidx.compose.ui.geometry.Size(2 * r, 2 * r),
                    style = Stroke(3f),
                )
            }
            rotate(heading + NavRuntime.mapRot) {
                val c = Offset(size.width / 2, size.height / 2)
                val p = Path().apply {
                    moveTo(c.x, c.y - 11.dp.toPx())
                    lineTo(c.x + 5.dp.toPx(), c.y + 8.dp.toPx())
                    lineTo(c.x, c.y + 4.dp.toPx())
                    lineTo(c.x - 5.dp.toPx(), c.y + 8.dp.toPx())
                    close()
                }
                drawPath(p, color)
            }
        }
        // The N sits in the gap on the rim, like a text box label, and stays upright as it moves round with north.
        Text(
            "N",
            Modifier.align(Alignment.Center).graphicsLayer {
                val rim = 28.dp.toPx()
                val a = Math.toRadians(NavRuntime.mapRot.toDouble())
                translationX = (rim * sin(a)).toFloat()
                translationY = (-rim * cos(a)).toFloat()
            },
            fontSize = 11.sp, color = MaterialTheme.colorScheme.onBackground, fontWeight = FontWeight.Bold,
        )
    }
}
