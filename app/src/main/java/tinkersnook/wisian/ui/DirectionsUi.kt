package tinkersnook.wisian.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlin.math.roundToLong
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import tinkersnook.wisian.Destination
import tinkersnook.wisian.Directions
import tinkersnook.wisian.MapStore
import tinkersnook.wisian.NavRuntime
import tinkersnook.wisian.PlaceHit
import tinkersnook.wisian.PlaceIndex
import tinkersnook.wisian.engine.BusNet
import tinkersnook.wisian.engine.Mode
import tinkersnook.wisian.engine.RoutePlan
import tinkersnook.wisian.engine.Router
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

private val POINTS = listOf("north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west")
private fun compassWord(deg: Double) = POINTS[((deg + 22.5) / 45.0).toInt() % 8]

/** For a train journey, how many changes the route shown has. */
private fun changeWords(): String {
    if (NavRuntime.selectedMode != Mode.TRAIN) return ""
    val n = Directions.changes
    return if (n == 0) ", no changes" else if (n == 1) ", 1 change" else ", $n changes"
}

private fun travelWords(mode: Mode) = when (mode) {
    Mode.FOOT -> "on foot"
    Mode.BIKE -> "by bike"
    Mode.CAR -> "by car"
    Mode.BUS -> "by bus"
    Mode.HORSE -> "on horseback"
    Mode.TRAIN -> "by train"
}

/** Rough time for [metres] at a typical speed for the travel mode; a car's average rises with the trip, as long trips use faster roads. */
private fun timeText(metres: Double, mode: Mode): String {
    val mps = when (mode) {
        Mode.FOOT -> 1.4; Mode.HORSE -> 1.8; Mode.BIKE -> 4.2; Mode.TRAIN -> 20.0
        Mode.CAR -> 9.0 + 15.0 * min(1.0, metres / 150_000.0)
        else -> 9.0
    }
    val minutes = max1((metres / mps / 60.0).roundToInt())
    return if (minutes < 90) "$minutes min" else "${minutes / 60} h ${minutes % 60} min"
}

private fun max1(v: Int) = if (v < 1) 1 else v

private fun turnWords(turn: Double): String = when {
    abs(turn) >= 150 -> "turn back"
    abs(turn) >= 100 -> if (turn > 0) "turn sharp right" else "turn sharp left"
    abs(turn) >= 60 -> if (turn > 0) "turn right" else "turn left"
    else -> if (turn > 0) "bear right" else "bear left"
}

/** What to do next, from the route and how far along it the traveller is. */
private fun instruction(plan: RoutePlan, alongM: Double, imperial: Boolean): String {
    val cue = Router.nextCue(plan, alongM)
    val then = cue?.let { turnWords(it.turnDeg) + (it.name?.let { n -> " onto $n" } ?: "") + " in " + distanceText(it.distM, imperial) }
    return if (alongM < 15.0) {
        val head = Router.headingAhead(plan, alongM)
        "Head " + compassWord(head) + " (" + head.roundToInt() + "°)" + (then?.let { ", then $it" } ?: ".")
    } else then?.replaceFirstChar { it.uppercase() } ?: "Keep going to the destination."
}

/** The Directions button: an arrow that turns. */
@Composable
fun DirectionsIcon(colour: Color) {
    Canvas(Modifier.size(24.dp)) {
        val w = size.width
        val stroke = Stroke(width = w * 0.075f, cap = androidx.compose.ui.graphics.StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round)
        drawPath(Path().apply { moveTo(w * 0.3f, w * 0.88f); lineTo(w * 0.3f, w * 0.5f); quadraticTo(w * 0.3f, w * 0.33f, w * 0.47f, w * 0.33f); lineTo(w * 0.75f, w * 0.33f) }, colour, style = stroke)
        drawPath(Path().apply { moveTo(w * 0.58f, w * 0.16f); lineTo(w * 0.75f, w * 0.33f); lineTo(w * 0.58f, w * 0.5f) }, colour, style = stroke)
    }
}

/**
 * Icon of the route toggle: the route in use as a solid line and the other as a dotted one, in the map's own colours.
 * The two lines mirror each other through the centre, so an odd [swaps] turns the icon half a circle and they trade places.
 */
@Composable
fun RouteToggleIcon(swaps: Int) {
    Canvas(Modifier.size(30.dp).graphicsLayer { rotationZ = if (swaps % 2 == 0) 0f else 180f }) {
        val w = size.width
        val solid = Color(0xFF4FC3F7)
        val width = w * 0.1f
        val round = androidx.compose.ui.graphics.StrokeCap.Round
        drawPath(
            Path().apply { moveTo(w * 0.2f, w * 0.8f); cubicTo(w * 0.2f, w * 0.35f, w * 0.45f, w * 0.2f, w * 0.8f, w * 0.2f) },
            solid, style = Stroke(width = width, cap = round),
        )
        drawPath(
            Path().apply { moveTo(w * 0.8f, w * 0.2f); cubicTo(w * 0.8f, w * 0.65f, w * 0.55f, w * 0.8f, w * 0.2f, w * 0.8f) },
            solid, style = Stroke(width = width, cap = round, pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(0.5f, width * 1.9f))),
        )
        drawCircle(solid, w * 0.09f, Offset(w * 0.2f, w * 0.8f))
        drawCircle(solid, w * 0.09f, Offset(w * 0.8f, w * 0.2f))
    }
}

/** Follows each new estimate along the route. */
@Composable
fun DirectionsWatcher() {
    val tick = NavRuntime.trackTick
    val known = NavRuntime.estimate() != null
    val mode = NavRuntime.selectedMode
    LaunchedEffect(mode) { Directions.onModeChanged(mode) }
    LaunchedEffect(tick, known) {
        NavRuntime.estimate()?.let { Directions.onPosition(it.first, it.second) }
    }
}

/** The pin at the centre of the map while the destination is being chosen. */
@Composable
fun ChoosePin(modifier: Modifier = Modifier) {
    Canvas(modifier.size(30.dp, 38.dp).offset(y = (-19).dp)) {
        val w = size.width
        val h = size.height
        val pin = Path().apply {
            moveTo(w / 2, h)
            cubicTo(w * 0.1f, h * 0.62f, 0f, h * 0.45f, 0f, h * 0.34f)
            cubicTo(0f, h * 0.12f, w * 0.22f, 0f, w / 2, 0f)
            cubicTo(w * 0.78f, 0f, w, h * 0.12f, w, h * 0.34f)
            cubicTo(w, h * 0.45f, w * 0.9f, h * 0.62f, w / 2, h)
            close()
        }
        drawPath(pin, Color(0xFFE53935))
        drawPath(pin, Color.White, style = Stroke(width = 2.dp.toPx()))
        drawCircle(Color.White, w * 0.17f, Offset(w / 2, h * 0.34f))
    }
}

/** Search, choose on the map, and saved destinations. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DirectionsSheet(actions: AppActions, focusSearch: Boolean = false, onDismiss: () -> Unit) {
    val file = Directions.activeFile()
    LaunchedEffect(file?.path) { file?.let { Directions.ensureIndex(it) } }
    var query by remember { mutableStateOf("") }
    var pickingMap by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<Destination?>(null) }
    var searching by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    val searchFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (focusSearch) { delay(250.milliseconds); runCatching { searchFocus.requestFocus() } } }   // after the sheet has opened
    val est = NavRuntime.estimate()
    val imperial = NavRuntime.imperial
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.imePadding().padding(horizontal = 16.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Directions", style = MaterialTheme.typography.titleLarge)
            if (file == null) {
                Hint("Directions need an offline map. Download one under Maps.")
                return@Column
            }
            val title = Directions.mapTitle(file)
            if (est == null) {
                Hint("Your start is not set, so no distances can be shown. Set your start location; you can still choose a destination now and the route begins once it is set.")
                OutlinedButton(onClick = { onDismiss(); NavRuntime.beginSetPosition() }, modifier = Modifier.fillMaxWidth()) { Text("Set start location") }
            }
            // Results (or saved destinations) in a box of limited height, anchored to its bottom, nearest the search box.
            val entries = Directions.entries
            // Short while the keyboard is up, so the search box stays in sight; with the keyboard down the list takes the space it left.
            val keyboardUp = WindowInsets.isImeVisible
            val roomDp = with(LocalDensity.current) { (LocalWindowInfo.current.containerSize.height * 0.5f).toDp() }
            Column(
                Modifier.fillMaxWidth().heightIn(max = if (keyboardUp) 140.dp else roomDp).verticalScroll(rememberScrollState(), reverseScrolling = true),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (query.isBlank()) {
                    if (Directions.saved.isNotEmpty()) {
                        Text("SAVED DESTINATIONS · HOLD A NAME TO RENAME", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        // Nearest last, so it sits against the search box like the search results.
                        val here = est
                        val ordered = if (here == null) Directions.saved.toList().asReversed() else Directions.saved.sortedByDescending { Router.dist(here.first, here.second, it.lat, it.lon) }
                        for (d in ordered) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f).pressAndHold(onClick = { Directions.go(d); onDismiss() }, onHold = { renaming = d }).padding(vertical = 8.dp)) {
                                    Text(d.name, fontWeight = FontWeight.Medium)
                                    if (est != null) Text(distanceText(Router.dist(est.first, est.second, d.lat, d.lon), imperial) + " away", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                TextButton(onClick = { Directions.saved.remove(d); actions.saveSettings() }) { Text("Remove") }
                            }
                        }
                    }
                } else when {
                    Directions.indexLowMemory -> Hint("There is not enough memory to search this map. Close other apps, or restart this one, and try again.")
                    Directions.indexDiskFull -> Hint("The search index for this map could not be saved. Free some storage and open Directions again: it carries on from where it stopped.")
                    Directions.indexFailed -> Hint("This map could not be read for searching. Try importing it again.")
                    entries == null -> {
                        val big = Directions.activeFile()?.let { PlaceIndex.isBig(it) } == true
                        Hint(
                            (if (big) "Preparing search for $title, " else "Loading the place names of $title, ") + (Directions.indexProgress.coerceIn(0f, 1f) * 100).roundToInt() + "%. " +
                                (if (big) "This is done once, and carries on while the app is open or from where it stopped when the app is opened again." else "It takes a moment each time the app is opened."),
                        )
                        LinearProgressIndicator(progress = { Directions.indexProgress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    }
                    else -> {
                        // Without a position no distance is shown; the middle of the map only breaks ties between equal matches.
                        val from = est ?: if (NavRuntime.anchorValid) Pair(NavRuntime.viewLat, NavRuntime.viewLon) else Pair(NavRuntime.refLat, NavRuntime.refLon)
                        val fromLat = (from.first * 1000).roundToLong() / 1000.0
                        val fromLon = (from.second * 1000).roundToLong() / 1000.0
                        // Searched off the main thread, a moment after the last key press.
                        val train = NavRuntime.selectedMode == Mode.TRAIN
                        val bus = NavRuntime.selectedMode == Mode.BUS
                        val found by produceState<List<PlaceHit>?>(null, query, entries, Directions.roads, fromLat, fromLon, train, bus) {
                            delay(300.milliseconds)
                            // By train, stations come before other places (a wider search first, so they are not crowded out).
                            value = withContext(Dispatchers.Default) {
                                val here = if (train) Directions.stationsFirst(PlaceIndex.search(entries, query, fromLat, fromLon, 300), query, fromLat, fromLon).take(8)
                                else if (bus) Directions.busStopsFirst(Directions.searchAll(query, fromLat, fromLon), query, fromLat, fromLon).take(8)
                                else Directions.searchAll(query, fromLat, fromLon)
                                // Few matches in this map: the other installed maps are searched too, so the right map need not be the open one.
                                if (here.size >= 4) here else {
                                    val all = (here + Directions.otherMaps(query, fromLat, fromLon)).distinctBy { it.entry.title }
                                    // By car, bike or on foot: towns, then streets. A town no installed map holds is taken from the bus data's place names.
                                    if (train || bus) all.take(8) else {
                                        val ordered = PlaceIndex.rank(all, query)
                                        (if (ordered.any { !it.entry.isRoad }) ordered else Directions.townsFromBusData(query, fromLat, fromLon) + ordered).take(8)
                                    }
                                }
                            }
                        }
                        val hits = found ?: emptyList()
                        if (found == null) Hint("Searching…")
                        else if (hits.isEmpty()) {
                            if (bus && !Directions.busDataPresent) {
                                Text("There is no bus data on this phone.")
                                Hint("Get it under Maps (Update bus and train data), or put the bus files in the maps folder with install-debug.ps1.")
                            } else if (bus) {
                                Text("No bus stop or place called “" + query.trim() + "” was found.")
                                Hint("Check the spelling (a stop is named like “Railway Approach, Worthing”), or choose it on the map.")
                            } else {
                                Text("“" + query.trim() + "” was not found on this phone.")
                                Hint("Check the spelling, or choose it on the map. A town, station or bus stop is found wherever it is; a street needs a map that holds it (Swap Map below).")
                            }
                            if (Directions.roads != null) Hint("Type at least three letters of a street or place name.")
                        }
                        for (h in hits.asReversed()) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Column(
                                    Modifier.weight(1f).clickable {
                                        Directions.go(Destination(h.entry.title, h.entry.lat, h.entry.lon))
                                        onDismiss()
                                    }.padding(vertical = 8.dp),
                                ) {
                                    Text(h.entry.title, fontWeight = FontWeight.Medium)
                                    Text((if (h.entry.isRoad) "Road" else if (h.entry in Directions.stationEntries) "Station" else if (h.entry in Directions.busStopEntries) "Bus stop" else "Place") + (if (est != null) " · " + distanceText(h.distM, imperial) + " away" else ""), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                // Look at the place first: the map moves to it with the pin on it, and Go here / Cancel are the usual choosing buttons.
                                if (NavRuntime.anchorValid) OutlinedButton(
                                    onClick = { NavRuntime.showPlace(h.entry.lat, h.entry.lon); Directions.choosing = true; onDismiss() },
                                    modifier = Modifier.height(36.dp), contentPadding = PaddingValues(horizontal = 10.dp),
                                ) { Text("Show on map", maxLines = 1) }
                            }
                        }
                    }
                }
            }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("Where to?") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                modifier = Modifier.fillMaxWidth().focusRequester(searchFocus).onFocusChanged { searching = it.isFocused },
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(
                    onClick = { Directions.choosing = true; onDismiss() },
                    modifier = Modifier.height(NavRuntime.touchDp.dp),
                ) { Text("Choose on map", maxLines = 1) }
                Spacer(Modifier.weight(1f))
                OutlinedButton(onClick = { pickingMap = true }, modifier = Modifier.height(NavRuntime.touchDp.dp)) { Text("Swap Map", maxLines = 1) }
            }
            // A map being downloaded or cut from the Swap Map choices: progress here, as in the directions card.
            val job = MapStore.download ?: MapStore.cut
            if (job != null) {
                Text((if (MapStore.download != null) "Downloading " else "Preparing ") + MapStore.title(job.name), style = MaterialTheme.typography.bodyMedium)
                if (job.totalBytes > 0) LinearProgressIndicator(progress = { (job.doneBytes.toFloat() / job.totalBytes).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                TextButton(onClick = { if (MapStore.download != null) MapStore.cancelDownload() else MapStore.cancelCut() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Cancel") }
            } else if (MapStore.message.isNotEmpty()) Hint(MapStore.message)
            Hint(if (NavRuntime.selectedMode == Mode.BUS) "Searching the bus stops on this phone, and the places in $title" else "Searching $title")
        }
    }
    renaming?.let { RenameDialog(it, actions) { renaming = null } }
    if (creating) RegionPicker(centre = est ?: Pair(NavRuntime.refLat, NavRuntime.refLon), suggestedName = "Region", onDismiss = { creating = false })
    if (pickingMap) {
        AlertDialog(
            onDismissRequest = { pickingMap = false },
            title = { Text("Swap Map") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    for (m in MapStore.maps.toList()) {
                        Row(Modifier.fillMaxWidth().clickable { Directions.chooseMap(m); pickingMap = false }, verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = m.file == file, onClick = { Directions.chooseMap(m); pickingMap = false })
                            Text(Directions.mapTitle(m.file))
                        }
                    }
                    Hint("A bigger map reaches further. Searching a map for the first time takes a while.")
                    // Another map: the country map, or a region around the start (the position, else the middle of the view).
                    val missing = MapStore.sources.filter { it.kind == "map" && MapStore.maps.none { m -> m.name == it.fileName } }
                    if (missing.isNotEmpty()) Text("Download", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                    for (src in missing) {
                        val size = if (src.sizeMb >= 1000) " (%.1f GB)".format(src.sizeMb / 1000.0) else if (src.sizeMb > 0) " (" + src.sizeMb + " MB)" else ""
                        Button(
                            onClick = { MapStore.message = MapStore.startDownload(src.url, src.fileName, src.sizeMb.coerceAtLeast(100), NavRuntime.mapsWifiOnly) ?: ""; pickingMap = false },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) { Text(src.name.removeSuffix(" (Mapsforge)") + size, maxLines = 1) }
                    }
                    FilledTonalButton(onClick = { creating = true; pickingMap = false }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Create regional map") }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { pickingMap = false }) { Text("Cancel") } },
        )
    }
}

/** While a place is chosen, over the bottom of the map left of the zoom column: the road and distance, Cancel, then under a "Set as" line the Start (Train and Bus) and Destination buttons. */
@Composable
fun DirectionsChooser(modifier: Modifier = Modifier) {
    val touch = NavRuntime.touchDp.dp
    val imperial = NavRuntime.imperial
    val pad = PaddingValues(horizontal = 8.dp)
    val back = MaterialTheme.colorScheme.background
    val road by produceState<String?>(null, NavRuntime.viewLat, NavRuntime.viewLon, Directions.entries) {
        delay(250.milliseconds)
        value = withContext(Dispatchers.Default) { Directions.roadNear(NavRuntime.viewLat, NavRuntime.viewLon)?.title }
    }
    LaunchedEffect(NavRuntime.viewLat, NavRuntime.viewLon) { Directions.chooseNote = "" }
    val est = NavRuntime.estimate()
    val away = est?.let { distanceText(Router.dist(it.first, it.second, NavRuntime.viewLat, NavRuntime.viewLon), imperial) + " away" }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        val problem = Directions.chooseNote
        Text(
            problem.ifEmpty { listOfNotNull(road, away).joinToString(", ").ifEmpty { "Move the map so the pin is on the place" } },
            Modifier.background(back, RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 4.dp),
            style = MaterialTheme.typography.bodySmall, maxLines = 2, textAlign = TextAlign.Center,
        )
        OutlinedButton(
            onClick = { Directions.choosing = false; Directions.chooseNote = "" },
            modifier = Modifier.fillMaxWidth(0.6f).heightIn(min = touch), contentPadding = pad,
            colors = ButtonDefaults.outlinedButtonColors(containerColor = back),
        ) { Text("Cancel", maxLines = 1) }
        // "Set as" runs across the middle, over the two choices it applies to.
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface)
            Text("Set as", Modifier.background(back, RoundedCornerShape(10.dp)).padding(horizontal = 8.dp, vertical = 2.dp), style = MaterialTheme.typography.labelLarge)
            HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface)
        }
        // Starting from a chosen place is for Train and Bus, where the start can be a station or stop rather than the position.
        val canStart = NavRuntime.selectedMode == Mode.TRAIN || NavRuntime.selectedMode == Mode.BUS
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (canStart) OutlinedButton(
                onClick = { Directions.startNear(NavRuntime.viewLat, NavRuntime.viewLon) },
                modifier = Modifier.weight(1f).heightIn(min = touch), contentPadding = pad,
                colors = ButtonDefaults.outlinedButtonColors(containerColor = back),
            ) { Text("Start", maxLines = 1) }
            Button(
                onClick = {
                    Directions.choosing = false
                    Directions.go(Destination(road ?: "Dropped pin", NavRuntime.viewLat, NavRuntime.viewLon))
                    NavRuntime.panE = 0.0; NavRuntime.panN = 0.0
                },
                modifier = Modifier.weight(1f).heightIn(min = touch), contentPadding = pad,
            ) { Text("Destination", maxLines = 1) }
        }
    }
}

/** A station tapped on the map: start the train journey from it, go to it, or avoid it for this journey. */
@Composable
fun StationSheet() {
    val station = Directions.stationCard ?: return
    val train = NavRuntime.selectedMode == Mode.TRAIN
    val journey = train && Directions.destination != null && !Directions.retracing
    val closed = Directions.isClosed(station)
    AlertDialog(
        onDismissRequest = { Directions.stationCard = null; Directions.pickingBlocked = false },
        title = { Text(station.name) },
        text = {
            Column {
                Text(if (closed) "Railway station, avoided for this journey" else "Railway station")
                // Actions down the left, Cancel on the right and away from them.
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.Start) {
                        val tall = Modifier.heightIn(min = 48.dp)
                        if (journey && (closed || Directions.pickingBlocked)) {
                            TextButton(onClick = { if (closed) Directions.reopenStation(station) else Directions.closeStation(station) }, modifier = tall) { Text(if (closed) "Reopen Station" else "Avoid Station", maxLines = 1) }
                        } else {
                            if (train) TextButton(onClick = { Directions.startFrom(station) }, modifier = tall) { Text("Set as Start Location", maxLines = 1) }
                            TextButton(onClick = {
                                Directions.stationCard = null
                                Directions.go(Destination(station.name, station.lat, station.lon))
                                NavRuntime.panE = 0.0; NavRuntime.panN = 0.0
                            }, modifier = tall) { Text("Set as Destination", maxLines = 1) }
                            if (journey) TextButton(onClick = { Directions.closeStation(station) }, modifier = tall) { Text("Avoid Station", maxLines = 1) }
                        }
                    }
                    TextButton(onClick = { Directions.stationCard = null; Directions.pickingBlocked = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel", maxLines = 1) }
                }
            }
        },
        confirmButton = {},
    )
}

/** A bus stop tapped on the map: the routes that leave from it, and where to go or start from it. */
@Composable
fun BusStopSheet() {
    val card = Directions.busStopCard ?: return
    AlertDialog(
        onDismissRequest = { Directions.busStopCard = null },
        title = { Text(card.name) },
        text = {
            Column {
                if (card.services.isEmpty()) Text("No routes are listed for this stop.")
                for ((route, dest, every) in card.services.take(6)) {
                    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.width(52.dp).background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(8.dp)).padding(vertical = 6.dp),
                            contentAlignment = Alignment.Center,
                        ) { Text(route, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimaryContainer, maxLines = 1) }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            if (dest.isNotEmpty()) Text(dest.replace(" (adj)", "").replace("(adj) ", ""), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                            if (every > 0) Text(BusNet.everyText(every), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.Start) {
                        if (NavRuntime.selectedMode == Mode.BUS) TextButton(onClick = { Directions.startFromStop(card) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Set as Start Location", maxLines = 1) }
                        TextButton(onClick = {
                            Directions.busStopCard = null
                            Directions.go(Destination(card.name, card.lat, card.lon))
                            NavRuntime.panE = 0.0; NavRuntime.panN = 0.0
                        }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Set as Destination", maxLines = 1) }
                    }
                    TextButton(onClick = { Directions.busStopCard = null }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel", maxLines = 1) }
                }
            }
        },
        confirmButton = {},
    )
}

/** On the map, top left: the message when there are no directions on screen (no route found, arrival, a map to create, a map problem), until dismissed. */
@Composable
fun InfoCard(modifier: Modifier = Modifier, maxHeight: androidx.compose.ui.unit.Dp = androidx.compose.ui.unit.Dp.Unspecified) {
    if (directionsActive()) return
    val offer = Directions.mapOffer
    val swap = Directions.swapOffer
    val note = Directions.note
    val mapNote = NavRuntime.mapNote
    // What the target button and the position checks found, for a few seconds (NavScreen clears them).
    val position = listOf(NavRuntime.message, NavRuntime.verifyNote.takeIf { it != "Checking the position…" } ?: "").filter { it.isNotEmpty() }
    if (offer == null && swap == null && note.isEmpty() && mapNote.isEmpty() && position.isEmpty()) return
    // The search log that follows a failed long trip is kept behind Details, so the message and its button stay in view.
    val cut = note.indexOf("\n\nMain-road guide:")
    val message = if (cut >= 0) note.substring(0, cut) else note
    val details = if (cut >= 0) note.substring(cut).trim() else ""
    var showDetails by remember(note) { mutableStateOf(false) }
    Column(
        modifier.heightIn(max = maxHeight).background(MaterialTheme.colorScheme.background.copy(alpha = 0.85f), RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (message.isNotEmpty()) Text(message, style = MaterialTheme.typography.bodyMedium)
        if (details.isNotEmpty()) {
            TextButton(onClick = { showDetails = !showDetails }, modifier = Modifier.heightIn(min = 48.dp)) { Text(if (showDetails) "Hide details" else "Details", maxLines = 1) }
            if (showDetails) Text(details, style = MaterialTheme.typography.bodySmall)
        }
        if (mapNote.isNotEmpty()) Text(mapNote, style = MaterialTheme.typography.bodyMedium)
        for (line in position) Text(line, style = MaterialTheme.typography.bodyMedium)
        if (swap != null) Button(onClick = { Directions.acceptSwap() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Swap to " + MapStore.title(swap.name), maxLines = 1) }
        if (offer != null && swap == null) MapHelp(Pair(offer.lat, offer.lon), offer.name, if (note.isEmpty()) (if (MapStore.cut != null || MapStore.download != null) "Getting a map for this route." else MapStore.title(MapStore.defaultName) + " does not cover that location.") else null, Directions.offerOther == null && (NavRuntime.selectedMode == Mode.BUS || NavRuntime.selectedMode == Mode.TRAIN), { Directions.note = ""; Directions.mapOffer = null; Directions.wholeMapOffer = null }, Directions.offerOther, {}, true)
        }
        if (offer == null || swap != null) TextButton(onClick = { Directions.note = ""; Directions.mapOffer = null; Directions.swapOffer = null; NavRuntime.mapNote = ""; NavRuntime.message = ""; NavRuntime.verifyNote = "" }, modifier = Modifier.heightIn(min = 48.dp)) { Text(if (swap != null) "Not now" else "OK", maxLines = 1) }
    }
}

/** True while a route or a retrace is being followed, found, or waiting for a position. */
fun directionsActive(): Boolean = Directions.destination != null && !Directions.choosing && !Directions.deciding && (Directions.plan != null || Directions.busy || Directions.waiting)

/** On the map, top left: where to, how far, and what to do next, over a see-through background so the map shows through. */
@Composable
fun DirectionsPanel(actions: AppActions, modifier: Modifier = Modifier, maxHeight: androidx.compose.ui.unit.Dp = androidx.compose.ui.unit.Dp.Unspecified) {
    if (!directionsActive()) return
    val plan = Directions.plan
    val dest = Directions.destination ?: return
    val imperial = NavRuntime.imperial
    var saving by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<Destination?>(null) }
    var listing by remember { mutableStateOf(false) }
    var rerouting by remember { mutableStateOf(false) }
    // Tap to fold the card down to the destination and distance, no taller than the compass, or open it out again.
    val help = mapHelpNeed()   // the open map does not cover the view or the destination: the help takes the place of the directions text
    val expanded = Directions.panelExpanded || help != null   // kept in Directions, so the card comes back as it was after choosing a place
    // Choosing a station on the map needs the prompt, so the card opens out for it.
    if (Directions.pickingStart || Directions.pickingBlocked) Directions.panelExpanded = true
    // The card is no taller than [maxHeight] (the room above the buttons at the bottom left); the directions text scrolls inside it.
    Column(
        modifier.heightIn(max = maxHeight).background(MaterialTheme.colorScheme.background.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
            .clickable { Directions.panelExpanded = !Directions.panelExpanded }.padding(horizontal = 12.dp, vertical = if (expanded) 8.dp else 4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                (if (Directions.retracing) "Retracing " else "") + dest.name, Modifier.weight(1f),
                maxLines = if (expanded) 2 else 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
            Text(if (expanded) "▴" else "▾", Modifier.padding(start = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = MaterialTheme.typography.headlineMedium.fontSize)
            if (plan != null) {
                val (number, unit) = distanceParts(Directions.leftM, imperial)
                Column(Modifier.padding(start = 10.dp), horizontalAlignment = Alignment.End) {
                    Text(number, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, softWrap = false, style = MaterialTheme.typography.titleMedium)
                    Text(unit, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        val mode = NavRuntime.selectedMode
        // Folded, only the glyph row below shows.
        if (expanded) Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        // The reroute options take the place of the directions text until one is chosen or the glyph is tapped again.
        val optionsShown = NavRuntime.selectedMode == Mode.TRAIN && !Directions.retracing && (rerouting || Directions.pickingStart || Directions.pickingBlocked)
        when {
            help != null -> Column(Modifier.padding(top = 10.dp)) { MapHelp(help.place, help.label, help.intro, help.position || NavRuntime.selectedMode == Mode.BUS, help.dismiss, null, { actions.saveSettings() }, NavRuntime.selectedMode == Mode.TRAIN || NavRuntime.selectedMode == Mode.BUS, !help.position) }
            optionsShown -> {}
            Directions.waiting -> Hint(Directions.note)
            plan != null && !Directions.busy && NavRuntime.selectedMode == Mode.BUS && Directions.busOptions.isNotEmpty() -> BusCard()
            plan != null && !Directions.busy && NavRuntime.selectedMode == Mode.TRAIN && Directions.itinerary.isNotEmpty() -> {
                TrainCard()
                Hint(instruction(plan, Directions.alongM, imperial))
            }
            plan != null && !Directions.busy ->
                Hint("About " + timeText(Directions.leftM, NavRuntime.selectedMode) + " " + travelWords(NavRuntime.selectedMode) + changeWords() + ". " + instruction(plan, Directions.alongM, imperial))
            else -> {
                // Train mode's first run on a map has a line of its own; one bar runs under both steps.
                val preparing = Directions.preparing
                if (preparing || Directions.prepared) Hint((if (preparing) "● " else "✓ ") + "First run: analysing map")
                Hint((if (preparing) "○ " else "● ") + (if (preparing) "Finding a route" else Directions.note.ifEmpty { "Finding a route…" }))
                when {
                    preparing -> LinearProgressIndicator(progress = { Directions.prepProgress * 0.95f }, modifier = Modifier.fillMaxWidth())
                    Directions.prepared -> LinearProgressIndicator(progress = { 0.95f }, modifier = Modifier.fillMaxWidth())
                    NavRuntime.selectedMode == Mode.TRAIN -> LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    else -> LinearProgressIndicator(progress = { Directions.progress }, modifier = Modifier.fillMaxWidth())
                }
            }
        }
        if (mode == Mode.TRAIN && !Directions.retracing) {
            if (Directions.pickingStart) Hint("Tap a station on the map, then choose Start here.")
            else if (Directions.pickingBlocked) Hint("Tap the station that cannot be used, then choose Avoid station.")
            else if (rerouting) {
                // The options take the place of the directions until one is chosen or the glyph is tapped again.
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { Hint("Reroute from:") }
                    if (Directions.disruptions > 0) TextButton(onClick = { rerouting = false; Directions.clearDisruptionsAndReroute() }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) { Text("Clear " + Directions.disruptions, maxLines = 1) }
                }
                val options = listOf(
                    "Current station" to { Directions.startAtCurrent(closeAhead = true) },
                    "Pick station on map" to { Directions.pickingStart = true },
                    "Avoid station" to { Directions.pickingBlocked = true },
                )
                for ((label, action) in options) TextButton(onClick = { rerouting = false; action() }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) { Text(label, maxLines = 1) }
            }
        }
        if (plan != null && !Directions.busy && !Directions.retracing && Directions.other == null && Directions.sameRoute && (mode == Mode.FOOT || mode == Mode.BIKE || mode == Mode.HORSE)) {
            Hint("Shortest and " + (when (mode) { Mode.FOOT -> "footpaths"; Mode.HORSE -> "bridleways"; else -> "cycle paths" }) + " give the same route here.")
        }
        }
        // Save destination, save route, the train reroute options, the route toggle and the voice switch share the card's width equally.
        if (help == null) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (plan != null && !Directions.retracing) {
                val saved = Directions.isSaved(dest)
                GlyphButton(if (saved) "Saved destinations" else "Save destination", onClick = { if (saved) listing = true else saving = true }) { c -> bookmarkGlyph(c, saved) }
            }
            // Saves the route on screen to Routes; tapped again it takes it out.
            if (plan != null && !Directions.retracing && !Directions.busy) {
                val routeSaved = Directions.routeSaved()
                val cut = MaterialTheme.colorScheme.onPrimary
                GlyphButton(if (routeSaved) "Route saved. Tap to remove it from Routes" else "Save route", onClick = { Directions.toggleRouteSaved({ n, pts -> actions.saveRoute(n, pts) }, { f -> actions.deleteRoute(f) }) }) { c -> routeSaveGlyph(c, routeSaved, cut) }
            }
            if (plan != null && mode == Mode.TRAIN && !Directions.retracing) {
                GlyphButton("Start the journey again from another station", onClick = { rerouting = !rerouting; Directions.pickingStart = false; if (rerouting) Directions.panelExpanded = true }) { c -> rerouteGlyph(c) }
            }
            // The route toggle, as on the map: swaps between the shortest and the paths route while the other is kept as a dotted line.
            val canSwap = plan != null && mode != Mode.BUS && Directions.other != null && !Directions.busy && !Directions.retracing
            if (canSwap) SwapButton(actions)
            if (plan != null && mode == Mode.BUS && Directions.busOptions.size > 1 && !Directions.retracing) {
                // The route toggle on the card: steps through the ways found, showing which of how many is drawn.
                var swaps by remember { mutableIntStateOf(0) }
                val n = Directions.busOptions.size
                Row(
                    Modifier.weight(1.4f).heightIn(min = 32.dp).clickable { swaps++; Directions.showBus((Directions.busChoice + 1) % n) }
                        .semantics { contentDescription = "Show the next way by bus. Showing ${Directions.busChoice + 1} of $n" },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    val colour = MaterialTheme.colorScheme.primary
                    Canvas(Modifier.size(22.dp)) { routeCycleGlyph(colour) }
                    Text("${Directions.busChoice + 1}/$n", modifier = Modifier.padding(start = 6.dp), color = colour, maxLines = 1, softWrap = false)
                }
            }
            if (plan != null) {
                val spoken = NavRuntime.voiceOn(mode)
                GlyphButton(if (spoken) "Voice on. Tap to turn off" else "Voice off. Tap to turn on", onClick = { NavRuntime.setVoice(mode, !spoken); actions.saveSettings() }) { c -> speakerGlyph(c, spoken) }
            }
        }
    }
    if (listing) {
        // Everything saved, so it can be checked and anything no longer needed removed.
        val here = NavRuntime.estimate()
        AlertDialog(
            onDismissRequest = { listing = false },
            title = { Text("Saved destinations") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (Directions.saved.isEmpty()) Text("Nothing is saved.")
                    for (d in Directions.saved.toList()) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).pressAndHold(onClick = {}, onHold = { renaming = d })) {
                                Text(d.name, fontWeight = FontWeight.Medium)
                                if (here != null) Text(distanceText(Router.dist(here.first, here.second, d.lat, d.lon), imperial) + " away", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            TextButton(onClick = { Directions.saved.remove(d); actions.saveSettings() }) { Text("Remove") }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { listing = false }) { Text("Close") } },
        )
    }
    renaming?.let { RenameDialog(it, actions) { renaming = null } }
    if (saving) {
        var name by remember { mutableStateOf(dest.name) }
        AlertDialog(
            onDismissRequest = { saving = false },
            title = { Text("Save destination") },
            text = { OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
            // Material places dismissButton left of confirmButton, so the two are swapped to put the accepting action on the left.
            dismissButton = { TextButton(onClick = { Directions.saveCurrent(name); actions.saveSettings(); saving = false }) { Text("Use this") } },
            confirmButton = { TextButton(onClick = { saving = false }) { Text("Cancel") } },
        )
    }
}

/** Press and hold as well as tap. */
private fun Modifier.pressAndHold(onClick: () -> Unit, onHold: () -> Unit): Modifier =
    this.combinedClickable(onClick = onClick, onLongClick = onHold)

/** Renames a saved destination. */
@Composable
private fun RenameDialog(d: Destination, actions: AppActions, onDone: () -> Unit) {
    var name by remember { mutableStateOf(d.name) }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text("Rename destination") },
        text = { OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
        // Material places dismissButton left of confirmButton, so the two are swapped to put the accepting action on the left.
        dismissButton = { TextButton(onClick = { Directions.rename(d, name); actions.saveSettings(); onDone() }) { Text("Rename") } },
        confirmButton = { TextButton(onClick = onDone) { Text("Cancel") } },
    )
}

/** The card's route toggle: shows the other route (shortest or paths) in place of this one. */
@Composable
private fun RowScope.SwapButton(actions: AppActions) {
    Box(
        Modifier.weight(1f).height(32.dp)
            .clickable { Directions.swap(); actions.saveSettings() }
            .semantics { contentDescription = "Show the other route. The one not shown is dotted on the map" },
        contentAlignment = Alignment.Center,
    ) { RouteToggleIcon(Directions.swapCount) }
}

/** A tap target for a glyph; [description] is what spoken-feedback tools read out. */
@Composable
private fun RowScope.GlyphButton(description: String, enabled: Boolean = true, onClick: () -> Unit, draw: androidx.compose.ui.graphics.drawscope.DrawScope.(Color) -> Unit) {
    val colour = MaterialTheme.colorScheme.primary
    Box(
        Modifier.weight(1f).height(32.dp)
            .clickable(enabled = enabled, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(22.dp)) { draw(colour) }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.glyphStroke() = Stroke(
    width = 1.4f * size.width / 14f, cap = androidx.compose.ui.graphics.StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round,
)

/** A bookmark, outlined, or filled once the destination is saved. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.bookmarkGlyph(c: Color, filled: Boolean) {
    val u = size.width / 14f
    val p = Path().apply {
        moveTo(3.5f * u, 2f * u); lineTo(10.5f * u, 2f * u); lineTo(10.5f * u, 12f * u); lineTo(7f * u, 9.3f * u); lineTo(3.5f * u, 12f * u); close()
    }
    if (filled) drawPath(p, c)
    drawPath(p, c, style = glyphStroke())
}

/** A page with a route line on it: empty when the route is not saved, solid with the line cut out of it when it is. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.routeSaveGlyph(c: Color, saved: Boolean, cut: Color) {
    val u = size.width / 14f
    val page = Path().apply { moveTo(3f * u, 1.5f * u); lineTo(8f * u, 1.5f * u); lineTo(11f * u, 4.5f * u); lineTo(11f * u, 12.5f * u); lineTo(3f * u, 12.5f * u); close() }
    val line = Path().apply { moveTo(5f * u, 10.6f * u); cubicTo(6f * u, 8f * u, 7.2f * u, 10.2f * u, 9f * u, 7.8f * u) }
    val fold = Path().apply { moveTo(8f * u, 1.5f * u); lineTo(8f * u, 4.5f * u); lineTo(11f * u, 4.5f * u) }
    if (saved) drawPath(page, c)
    drawPath(page, c, style = glyphStroke())
    val ink = if (saved) cut else c
    drawPath(fold, ink, style = glyphStroke())
    drawPath(line, ink, style = glyphStroke())
    drawCircle(ink, 0.9f * u, Offset(5f * u, 10.6f * u))
}

/** A circular arrow: starting the journey again from elsewhere. */
/** The route toggle's two ways, one solid and one dotted, in the colour of the other glyphs. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.routeCycleGlyph(c: Color) {
    val w = size.width
    val width = w * 0.1f
    val round = androidx.compose.ui.graphics.StrokeCap.Round
    drawPath(Path().apply { moveTo(w * 0.2f, w * 0.8f); cubicTo(w * 0.2f, w * 0.35f, w * 0.45f, w * 0.2f, w * 0.8f, w * 0.2f) }, c, style = Stroke(width = width, cap = round))
    drawPath(
        Path().apply { moveTo(w * 0.8f, w * 0.2f); cubicTo(w * 0.8f, w * 0.65f, w * 0.55f, w * 0.8f, w * 0.2f, w * 0.8f) },
        c, style = Stroke(width = width, cap = round, pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(0.5f, width * 1.9f))),
    )
    drawCircle(c, w * 0.09f, Offset(w * 0.2f, w * 0.8f))
    drawCircle(c, w * 0.09f, Offset(w * 0.8f, w * 0.2f))
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.rerouteGlyph(c: Color) {
    val u = size.width / 14f
    drawArc(c, -60f, 280f, false, Offset(2f * u, 2f * u), androidx.compose.ui.geometry.Size(10f * u, 10f * u), style = glyphStroke())
    val head = Path().apply {
        moveTo(4.46f * u, 2.26f * u); lineTo(4.7f * u, 5.08f * u); lineTo(1.64f * u, 2.5f * u); close()
    }
    drawPath(head, c)
    drawCircle(c, 1.6f * u, Offset(7f * u, 7f * u))
}

/** A speaker: solid with two sound waves when the voice is on, an outline with a cross when it is off. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.speakerGlyph(c: Color, on: Boolean) {
    val u = size.width / 14f
    val body = Path().apply {
        moveTo(1.5f * u, 5f * u); lineTo(4f * u, 5f * u); lineTo(7.5f * u, 2f * u); lineTo(7.5f * u, 12f * u); lineTo(4f * u, 9f * u); lineTo(1.5f * u, 9f * u); close()
    }
    if (on) {
        drawPath(body, c)
        drawPath(body, c, style = glyphStroke())
        drawArc(c, -50f, 100f, false, Offset(4.6f * u, 4.1f * u), androidx.compose.ui.geometry.Size(5.8f * u, 5.8f * u), style = glyphStroke())
        drawArc(c, -47f, 94f, false, Offset(2f * u, 1.5f * u), androidx.compose.ui.geometry.Size(11f * u, 11f * u), style = glyphStroke())
    } else {
        drawPath(body, c, style = glyphStroke())
        drawLine(c, Offset(9.8f * u, 5f * u), Offset(13f * u, 9f * u), strokeWidth = 1.4f * u, cap = androidx.compose.ui.graphics.StrokeCap.Round)
        drawLine(c, Offset(13f * u, 5f * u), Offset(9.8f * u, 9f * u), strokeWidth = 1.4f * u, cap = androidx.compose.ui.graphics.StrokeCap.Round)
    }
}
