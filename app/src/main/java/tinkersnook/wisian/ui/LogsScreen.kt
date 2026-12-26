package tinkersnook.wisian.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.background
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Slider
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tinkersnook.wisian.ReplayResult
import tinkersnook.wisian.Replays
import tinkersnook.wisian.RouteBook
import tinkersnook.wisian.NavRuntime
import tinkersnook.wisian.routeReplay
import tinkersnook.wisian.NavService
import java.io.File

/**
 * LOGS tab. The top part stays put (selected log's replay, key, buttons); the list below scrolls.
 * Replay reruns the position engine over the log and compares it with the logged GNSS track.
 */
@Composable
fun LogsScreen(dark: Boolean, actions: AppActions) {
    val colors = Palettes.colors(NavRuntime.palette, dark)
    var files by remember { mutableStateOf(actions.logFiles()) }
    var selected by remember { mutableStateOf<File?>(null) }
    var confirmDelete by remember { mutableStateOf<File?>(null) }
    var confirmDeleteAll by remember { mutableStateOf(false) }
    var showRoutes by remember { mutableStateOf(false) }
    var selectedRoute by remember { mutableStateOf<File?>(null) }
    var fromRoutesScreen by remember { mutableStateOf(false) }   // the Routes view was opened by Review on the Layers routes screen
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var compare by remember { mutableStateOf(true) }
    var backwards by remember { mutableStateOf(false) }
    var big by remember { mutableStateOf(false) }       // the map fills the screen above the playback controls
    var showPlanned by remember { mutableStateOf(true) }
    var saveDialog by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    val recording = NavRuntime.logging
    val recordingName = NavRuntime.logFileName
    // The tab stays alive while hidden; its map, playback and polling run only while it is on screen.
    val onScreen = NavRuntime.currentTab == 2

    // The saved routes listed in the Routes view, with their lengths worked out off the main thread.
    val routeTick = NavRuntime.routesTick
    val routeFiles = remember(routeTick) { actions.routeFiles().sortedBy { it.name.lowercase() } }
    val routeLengths by produceState(emptyMap<String, Double>(), routeFiles, showRoutes) {
        value = if (showRoutes) withContext(Dispatchers.IO) { routeFiles.mapNotNull { f -> Routes.info(f)?.let { f.name to it.lengthM } }.toMap() } else emptyMap()
    }

    // The route screen's Review opens a saved route here.
    LaunchedEffect(NavRuntime.reviewRoute) {
        val name = NavRuntime.reviewRoute ?: return@LaunchedEffect
        selectedRoute = actions.routeFiles().firstOrNull { it.name == name }
        showRoutes = selectedRoute != null
        fromRoutesScreen = showRoutes
        NavRuntime.reviewRoute = null
        listState.scrollToItem(0)
    }

    // Refresh the list now and then (a recording grows, an import adds a file).
    LaunchedEffect(onScreen) {
        while (onScreen) {
            files = withContext(Dispatchers.IO) { actions.logFiles() }
            delay(2000.milliseconds)
        }
    }
    // Nothing is opened until one is picked: a log just recorded would otherwise be replayed at once, while sensing carries on.
    val current = selected?.takeIf { it.exists() }
    val summaryKey = current?.path + ":" + (if (current != null && current.name == recordingName && recording) 0L else current?.length())
    val summary by produceState<LogSummary?>(null, summaryKey) {
        value = null
        if (current != null && !(recording && current.name == recordingName)) value = withContext(Dispatchers.Default) { LogSummaries.get(current) }
    }

    // Replay of the selected log, computed off the main thread.
    val replayKey = current?.path + ":" + (if (current != null && current.name == recordingName && recording) 0L else current?.length())
    var replay by remember { mutableStateOf<ReplayResult?>(null) }
    var loading by remember { mutableStateOf(false) }
    var pos by remember { mutableLongStateOf(0L) }
    var playing by remember { mutableStateOf(false) }
    var speed by remember { mutableIntStateOf(1) }
    LaunchedEffect(onScreen) { if (!onScreen) playing = false }
    LaunchedEffect(replayKey, showRoutes, selectedRoute?.path) {
        replay = null
        pos = 0L
        playing = false
        if (showRoutes) {
            val rf = selectedRoute?.takeIf { it.exists() } ?: return@LaunchedEffect
            loading = true
            replay = withContext(Dispatchers.Default) {
                routeReplay(Routes.parse(runCatching { rf.readText() }.getOrDefault("")), routePace(NavRuntime.selectedMode))
            }
            if (backwards) replay?.let { pos = it.durationMs }
            loading = false
            return@LaunchedEffect
        }
        if (current == null || (recording && current.name == recordingName)) return@LaunchedEffect
        loading = true
        replay = withContext(Dispatchers.Default) { Replays.get(current) }
        if (backwards) replay?.let { pos = it.durationMs }     // backwards starts from the end of the trail
        loading = false
    }
    LaunchedEffect(playing, speed, replay, backwards) {
        val r = replay ?: return@LaunchedEffect
        while (isActive && playing) {
            delay(50.milliseconds)
            pos += if (backwards) -50L * speed else 50L * speed
            if (pos >= r.durationMs) {
                pos = r.durationMs
                playing = false
            }
            if (pos <= 0L) {
                pos = 0L
                playing = false
            }
        }
    }

    val touch = NavRuntime.touchDp.dp
    val canSave = current != null && (summary?.track?.isNotEmpty() == true || replay != null)
    // The installed map under the track, framed the way the track canvases frame it.
    val frame = remember(replay, summary, showRoutes) {
        val r = replay
        val sm = summary
        when {
            r != null -> trackFrame(r.truth.map { Pair(it.lat, it.lon) } + r.estimate.map { Pair(it.lat, it.lon) })
            !showRoutes && sm != null -> trackFrame(sm.track.map { Pair(it.lat, it.lon) })
            else -> null
        }
    }
    val view = remember(replay, summary, showRoutes) { LogView() }

    // Playing backwards, the map centres on the end of the trail it will play from; otherwise the whole trail shows.
    LaunchedEffect(backwards, replay, summary) {
        val f = frame ?: return@LaunchedEffect
        if (!backwards) { view.reset(); return@LaunchedEffect }
        val r = replay
        val end: Pair<Double, Double>? = when {
            r != null -> (r.estimate.lastOrNull()?.let { Pair(it.lat, it.lon) } ?: r.truth.lastOrNull()?.let { Pair(it.lat, it.lon) })
            else -> summary?.track?.lastOrNull()?.let { Pair(it.lat, it.lon) }
        }
        if (end != null) view.centreOn(f, end.first, end.second)
    }

    // The map with the track or replay on it. [outer] sizes it.
    val mapBox: @Composable (Modifier) -> Unit = { outer ->
        Box(
            outer.border(BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), RoundedCornerShape(14.dp))
                .clip(RoundedCornerShape(14.dp)),   // nothing drawn when zoomed or panned leaves the box
        ) {
                    val r = replay
                    val sm = summary
                    if (frame != null && !loading && onScreen) LogMapBehind(frame, view, Modifier.fillMaxSize().clip(RoundedCornerShape(14.dp)))
                    val plan = if (showPlanned && !showRoutes) (sm?.planned ?: emptyList()) else emptyList()
                    if (!loading) {
                        // A saved route under review has the colour and thickness it is given in Layers.
                        val line = selectedRoute?.takeIf { showRoutes }?.let { f -> RouteBook.look(f.name).let { LineStyle(Color(it.colour), 4f * NavRuntime.widthFactor(it.width)) } } ?: logLineStyle(sm?.mode)
                        if (r != null) ReplayCanvas(r, pos, colors, Modifier.fillMaxSize(), compare, view, plan, line) else if (!showRoutes) LogTrackCanvas(sm, colors, Modifier.fillMaxSize(), view, plan, line)
                    }
                    if (frame != null) Box(Modifier.fillMaxSize().logGestures(view, frame.spanM))
                    val note = when {
                        loading -> "Processing log file…"
                        showRoutes && r == null -> "Tap a route below to review it"
                        r != null && r.estimate.isEmpty() && r.truth.isNotEmpty() -> "No start for the engine in this log: showing the satellite track only"
                        r != null && r.truth.isEmpty() && r.estimate.isEmpty() -> "Nothing to draw in this log"
                        !showRoutes && r == null && sm != null && sm.track.isEmpty() -> "No satellite track in this log"
                        r != null && r.truth.isEmpty() && (frame?.spanM ?: 0.0) <= 20.0 -> "No satellite fixes in this log and the replayed position never moved, so there is no trail to draw"
                        else -> null
                    }
                    if (!showRoutes && sm?.plannedName != null && showPlanned) {
                        Text(
                            (if (sm.plannedRetrace) "Retracing " else "") + sm.plannedName + (sm.plannedMode?.let { " · " + modeWords(it) } ?: ""),
                            Modifier.align(Alignment.TopStart).padding(10.dp).background(MaterialTheme.colorScheme.background.copy(alpha = 0.7f), RoundedCornerShape(12.dp)).padding(horizontal = 10.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.bodySmall, maxLines = 1,
                        )
                    }
                    // On its own background so it can be read over a map.
                    if (note != null) Text(
                        note,
                        Modifier.align(if (r != null && r.truth.isEmpty() && r.estimate.isNotEmpty()) Alignment.BottomCenter else Alignment.Center).padding(24.dp)
                            .background(MaterialTheme.colorScheme.background, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 8.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    // Bottom right, clear of the map's own controls: enlarges the map or puts it back.
                    Box(
                        Modifier.align(Alignment.BottomEnd).padding(8.dp).size(40.dp)
                            .background(MaterialTheme.colorScheme.background.copy(alpha = 0.62f), RoundedCornerShape(10.dp))
                            .border(BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), RoundedCornerShape(10.dp))
                            .clickable { big = !big },
                        contentAlignment = Alignment.Center,
                    ) { EnlargeIcon(big, MaterialTheme.colorScheme.primary, Modifier.size(24.dp)) }
        }
    }
    val caption = (if (showRoutes) selectedRoute?.nameWithoutExtension else current?.nameWithoutExtension) ?: "Nothing selected"
    val controls: @Composable (Boolean) -> Unit = { compact ->
        ReplayControls(
                replay, pos, playing, speed, NavRuntime.imperial, compare, routeReview = showRoutes,
                onPos = { pos = it }, onPlaying = { playing = it }, onSpeed = { speed = it }, onCompare = { compare = it },
                backwards = backwards,
                onBackwards = {
                    backwards = it
                    playing = false
                    // Backwards from the start begins at the end of the trail; forwards from the end begins at the start.
                    replay?.let { r -> if (it && pos <= 0L) pos = r.durationMs else if (!it && pos >= r.durationMs) pos = 0L }
                },
                compact = compact,
                hasPlanned = !showRoutes && summary?.planned?.isNotEmpty() == true, showPlanned = showPlanned, onShowPlanned = { showPlanned = it },
            )
    }
    if (big) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                mapBox(Modifier.padding(top = 10.dp).fillMaxSize())
                Caption(caption, Modifier.align(Alignment.TopCenter).background(MaterialTheme.colorScheme.background).padding(horizontal = 8.dp))
            }
            controls(true)
        }
        return
    }
    // Android's step counter needs the physical activity permission; a log is recorded with or without it.
    val context = androidx.compose.ui.platform.LocalContext.current
    val askSteps = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { NavService.instance?.startLogging() }
    fun record() {
        val steps = android.Manifest.permission.ACTIVITY_RECOGNITION
        if (context.checkSelfPermission(steps) == android.content.pm.PackageManager.PERMISSION_GRANTED) NavService.instance?.startLogging()
        else askSteps.launch(steps)
    }
    // One scrolling page: player first, then the list, so the list never scrolls inside a sliver of space.
    LazyColumn(
        Modifier.fillMaxSize(),
        state = listState,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                if (recording) {
                    Button(onClick = { NavService.instance?.stopLogging() }, modifier = Modifier.weight(1f).height(touch)) { Text("Stop", maxLines = 1) }
                } else {
                    Button(
                        enabled = NavRuntime.running,
                        onClick = { record() },
                        modifier = Modifier.weight(1f).height(touch),
                    ) { Text("Record New", maxLines = 1) }
                }
                Button(onClick = { actions.importLog() }, modifier = Modifier.weight(1f).height(touch)) { Text("Import", maxLines = 1) }
            }
        }
        item {
            Box(Modifier.fillMaxWidth()) {
                mapBox(Modifier.padding(top = 10.dp).fillMaxWidth().aspectRatio(4f / 3f))
                Caption(caption, Modifier.align(Alignment.TopCenter).background(MaterialTheme.colorScheme.background).padding(horizontal = 8.dp))
            }
        }
        item { controls(false) }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!showRoutes) {
                    // The estimate where there is one, as it fills in where satellites were missing; otherwise the satellite track.
                    OutlinedButton(enabled = canSave, onClick = { saveDialog = true }, modifier = Modifier.weight(1f).height(touch)) { Text("Save As Route", maxLines = 1) }
                    OutlinedButton(onClick = { showRoutes = true; fromRoutesScreen = false }, modifier = Modifier.weight(1f).height(touch)) { Text("Routes", maxLines = 1) }
                } else {
                    // Reached from a route's Review on the Layers routes screen, Back returns there with that route open.
                    OutlinedButton(
                        onClick = {
                            if (fromRoutesScreen) {
                                fromRoutesScreen = false
                                val back = selectedRoute?.name ?: ""
                                NavRuntime.layersOpen = true
                                NavRuntime.goToTab = 0
                                // The routes screen opens a moment after Layers, so it sits on top of it.
                                scope.launch { delay(350.milliseconds); NavRuntime.routeScreen = back }
                            }
                            showRoutes = false
                        },
                        modifier = Modifier.fillMaxWidth().height(touch),
                    ) { Text(if (fromRoutesScreen) "Back to routes" else "Back to logs", maxLines = 1) }
                }
            }
        }
        item { Rule() }
        if (notice.isNotEmpty()) item { Hint(notice) }
        if (!showRoutes && files.isNotEmpty()) {
            item {
                // Count and size on the left, the destructive action apart on the right in the warning colour.
                Panel(null) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            files.size.toString() + (if (files.size == 1) " log" else " logs") + " · " + sizeText(files.sumOf { it.length() }),
                            Modifier.weight(1f), maxLines = 1, style = MaterialTheme.typography.titleMedium,
                        )
                        OutlinedButton(
                            onClick = { confirmDeleteAll = true },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                            colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(contentColor = warningColour()),
                            border = BorderStroke(1.dp, warningColour().copy(alpha = 0.6f)),
                        ) { Text("Delete all", maxLines = 1) }
                    }
                }
            }
        }
        if (showRoutes) {
            if (routeFiles.isEmpty()) item { Hint("No saved routes. Record one with the button beside Layers, or open a log and press Save As Route.") }
            items(routeFiles, key = { it.path }) { f ->
                RouteReviewRow(f, routeLengths[f.name], f.path == selectedRoute?.path) {
                    selectedRoute = f
                    scope.launch { listState.animateScrollToItem(0) }   // back to the player, ready to play
                }
            }
        }
        if (!showRoutes) {
            if (files.isEmpty()) item { Hint("No logs yet. Press Record New while sensing runs.") }
            items(files, key = { it.path }) { f ->
                LogRow(
                    f, f.path == current?.path, recording && f.name == recordingName, actions,
                    onSelect = { selected = f; showRoutes = false }, onDelete = { confirmDelete = f },
                )
            }
        }
    }

    if (saveDialog && current != null) {
        SaveRouteDialog(
            defaultName = current.nameWithoutExtension,
            canSave = replay?.estimate?.isNotEmpty() == true || summary?.track?.isNotEmpty() == true,
            onDismiss = { saveDialog = false },
            onSave = { name ->
                val pts = replay?.estimate?.takeIf { it.size >= 2 }?.map { Pair(it.lat, it.lon) } ?: summary?.track?.map { Pair(it.lat, it.lon) }
                val saved = if (pts != null && pts.size >= 2) actions.saveRoute(name, pts) else null
                notice = if (saved != null) "Saved route \"" + name.trim() + "\"." else "Could not save the route."
                saveDialog = false
            },
        )
    }

    if (confirmDeleteAll) {
        // The log being recorded is kept; exports saved beside a log go with it. Saved routes are not touched.
        val deletable = files.filter { !(recording && it.name == recordingName) }
        AlertDialog(
            onDismissRequest = { confirmDeleteAll = false },
            title = { Text("Delete all logs?") },
            text = { Text("This deletes " + deletable.size + (if (deletable.size == 1) " log" else " logs") + " (" + sizeText(deletable.sumOf { it.length() }) + ") from this phone. Saved routes are kept. This cannot be undone.") },
            dismissButton = {
                TextButton(onClick = {
                    for (f in deletable) {
                        actions.deleteLog(f)
                        for (ext in listOf("kml", "geojson", "gpx")) File(f.parentFile, f.nameWithoutExtension + "." + ext).delete()
                    }
                    if (selected != null && deletable.any { it.path == selected?.path }) selected = null
                    files = actions.logFiles()
                    confirmDeleteAll = false
                }) { Text("Delete all") }
            },
            confirmButton = { TextButton(onClick = { confirmDeleteAll = false }) { Text("Cancel") } },
        )
    }

    confirmDelete?.let { f ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete log?") },
            text = { Text(f.nameWithoutExtension) },
            dismissButton = {
                TextButton(onClick = {
                    actions.deleteLog(f)
                    if (selected?.path == f.path) selected = null
                    files = actions.logFiles()
                    confirmDelete = null
                }) { Text("Delete") }
            },
            confirmButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun LogRow(
    file: File,
    isSelected: Boolean,
    isRecording: Boolean,
    actions: AppActions,
    onSelect: () -> Unit,
    onDelete: () -> Unit,
) {
    var exportMenu by remember { mutableStateOf(false) }
    LogIndex.request(file, isRecording)
    val row = if (isRecording) null else LogIndex.info[LogIndex.key(file)]
    val border = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
    Row(
        Modifier.fillMaxWidth().border(BorderStroke(1.dp, border), RoundedCornerShape(12.dp))
            .clickable(onClick = onSelect).padding(14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(file.nameWithoutExtension + if (isRecording) "  ● REC" else "")
            Hint(dateText(file.lastModified()) + " · " + sizeText(file.length()))
            val imperial = NavRuntime.imperial
            if (row != null) {
                Hint(
                    (if (row.blindS == 0L && row.hasGnss) "Satellites throughout" else "No satellites for " + durationText(row.blindS) + " · " + row.outages + (if (row.outages == 1) " outage" else " outages")) +
                        " · " + when {
                            row.maxDriftM != null -> "max drift " + distanceText(row.maxDriftM, imperial)
                            !row.hasGnss -> "no satellites to compare"
                            else -> "no outage to measure"
                        },
                )
                if (row.sensorsOff.isNotEmpty()) Hint("Sensors off: " + row.sensorsOff.joinToString(", "))
                if (row.planned != null) Hint(row.planned)
            } else if (!isRecording) {
                Hint("Reading…")
            }
        }
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val pad = PaddingValues(horizontal = 14.dp)
            OutlinedButton(enabled = !isRecording, onClick = onDelete, contentPadding = pad) { Text("Delete") }
            Box {
                OutlinedButton(onClick = { exportMenu = true }, contentPadding = pad) { Text("Share") }
                DropdownMenu(expanded = exportMenu, onDismissRequest = { exportMenu = false }) {
                    DropdownMenuItem(text = { Text("GPX Track/Route") }, onClick = { exportMenu = false; actions.exportGpx(file) })
                    DropdownMenuItem(text = { Text("KML (Google Earth)") }, onClick = { exportMenu = false; actions.exportTrack(file, "kml") })
                    DropdownMenuItem(text = { Text("GeoJSON") }, onClick = { exportMenu = false; actions.exportTrack(file, "geojson") })
                    DropdownMenuItem(text = { Text("Raw Log") }, onClick = { exportMenu = false; actions.shareLog(file) })
                }
            }
        }
    }
}

/** Scrubber, play/pause, speeds, and what the replay shows at this moment. */
@Composable
private fun ReplayControls(
    replay: ReplayResult?,
    pos: Long,
    playing: Boolean,
    speed: Int,
    imperial: Boolean,
    compare: Boolean,
    routeReview: Boolean,
    onPos: (Long) -> Unit,
    onPlaying: (Boolean) -> Unit,
    onSpeed: (Int) -> Unit,
    onCompare: (Boolean) -> Unit,
    backwards: Boolean,
    onBackwards: (Boolean) -> Unit,
    hasPlanned: Boolean,
    showPlanned: Boolean,
    onShowPlanned: (Boolean) -> Unit,
    compact: Boolean = false,
) {
    val duration = replay?.durationMs ?: 0L
    val hasTruth = replay?.truth?.isNotEmpty() == true
    val apart = if (compare) replay?.apartM(pos) else null
    val est = replay?.estimateAt(pos)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Slider(
            value = if (duration > 0) (pos.toFloat() / duration) else 0f,
            onValueChange = { onPos((it * duration).toLong()) },
            enabled = replay != null && duration > 0,
            modifier = Modifier.weight(1f),
        )
        Caption(durationText(pos / 1000) + " / " + durationText(duration / 1000))
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Button(
            enabled = replay != null && duration > 0,
            onClick = {
                if (!playing && !backwards && pos >= duration) onPos(0L)
                if (!playing && backwards && pos <= 0L) onPos(duration)
                onPlaying(!playing)
            },
            modifier = Modifier.weight(1.5f).height(NavRuntime.touchDp.dp),
            contentPadding = PaddingValues(horizontal = 8.dp),
        ) { Text(if (playing) "Pause" else "Play", maxLines = 1) }
        for (s in listOf(1, 2, 4, 8, 16)) {
            val on = s == speed
            val pad = PaddingValues(horizontal = 2.dp)
            val mod = Modifier.weight(1f).height(NavRuntime.touchDp.dp)
            if (on) Button(onClick = { onSpeed(s) }, modifier = mod, contentPadding = pad) { Text("${s}x", maxLines = 1) }
            else OutlinedButton(onClick = { onSpeed(s) }, modifier = mod, contentPadding = pad) { Text("${s}x", maxLines = 1) }
        }
    }
    SwitchRow("Play backwards", backwards) { onBackwards(it) }
    if (!compact && hasTruth) SwitchRow("Compare with satellites", compare) { onCompare(it) }
    if (!compact && hasPlanned) SwitchRow("Show planned route", showPlanned) { onShowPlanned(it) }
    if (!compact && replay != null && !routeReview) {
        Hint(
            when {
                !hasTruth || !compare ->
                    (if (est != null) "Estimate error ±" + distanceText(est.errM, imperial) else "") + (if (!hasTruth) " · no satellites in this log" else "") + matchText(replay) + (if (!hasTruth) endText(replay, imperial) else "")
                else ->
                    (if (apart != null) "Estimate ${distanceText(apart, imperial)} from satellites" else "") +
                        (if (est != null) " · error ±" + distanceText(est.errM, imperial) else "") +
                        " · max drift " + (replay.maxDriftM?.let { distanceText(it, imperial) + " at " + durationText((replay.maxDriftAtMs!! - replay.startMs) / 1000) } ?: "none") + matchText(replay)
            },
        )
    }
    }
}

/** Name for a new route, saved from the filled-in path where there is one, otherwise the satellite track. */
@Composable
private fun SaveRouteDialog(defaultName: String, canSave: Boolean, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by remember { mutableStateOf(defaultName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Save as route") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                androidx.compose.material3.OutlinedTextField(
                    value = name, onValueChange = { name = it }, label = { Text("Name") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Hint("Saves the filled-in path where there is one, otherwise the satellite track.")
            }
        },
        dismissButton = {
            TextButton(enabled = name.isNotBlank() && canSave, onClick = { onSave(name) }) { Text("Save") }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Nominal speed for reviewing a route, in metres per second, by travel mode. */
private fun routePace(mode: tinkersnook.wisian.engine.Mode): Double = when (mode) {
    tinkersnook.wisian.engine.Mode.FOOT -> 1.4
    tinkersnook.wisian.engine.Mode.HORSE -> 1.8
    tinkersnook.wisian.engine.Mode.BIKE -> 5.0
    tinkersnook.wisian.engine.Mode.CAR, tinkersnook.wisian.engine.Mode.BUS -> 13.0
    tinkersnook.wisian.engine.Mode.TRAIN -> 25.0
}

/** How much of the replay was snapped to the map, when any was. */
private fun matchText(replay: ReplayResult): String {
    val pct = replay.matchedPct ?: return ""
    return if (pct > 0) " · snapped to map $pct%" else ""
}

/** Where the estimate finishes relative to where it starts, e.g. " · ends 950 m E of the start". */
private fun endText(replay: ReplayResult, imperial: Boolean): String {
    val first = replay.estimate.firstOrNull() ?: return ""
    val last = replay.estimate.lastOrNull() ?: return ""
    val dy = (last.lat - first.lat) * 111_320.0
    val dx = (last.lon - first.lon) * 111_320.0 * cos(Math.toRadians(first.lat))
    val metres = hypot(dx, dy)
    if (metres < 5.0) return ""
    val bearing = (Math.toDegrees(atan2(dx, dy)) + 360.0) % 360.0
    val names = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
    return " · ends " + distanceText(metres, imperial) + " " + names[((bearing + 22.5) / 45.0).toInt() % 8] + " of the start" + headingText(replay) + " · " + replay.roadCount + " roads read"
}

/** The heading the log gave, then the engine's heading after 1, 2, 5, 10, 30, 60, 120 and 300 s, in degrees (diagnosis). */
private fun headingText(replay: ReplayResult): String =
    if (replay.headingTrace.isEmpty()) "" else " (heading " + replay.headingTrace + ", end " + replay.endHeadingDeg + ")"

private fun modeWords(mode: String) = when (mode) {
    "FOOT" -> "on foot"
    "BIKE" -> "by bike"
    "BUS" -> "by bus"
    "CAR" -> "by car"
    "HORSE" -> "on horseback"
    else -> mode.lowercase()
}

/**
 * Four corner brackets: at the outer corners to go full screen, turned in towards the middle to return to normal size.
 */
@Composable
private fun EnlargeIcon(shrink: Boolean, colour: Color, modifier: Modifier) {
    Canvas(modifier) {
        val s = size.minDimension
        val w = 2.5.dp.toPx()
        val cap = StrokeCap.Square
        val arm = s * 0.26f
        // Each bracket is a corner point with one arm along x and one along y; (sx, sy) says which way the arms run.
        fun bracket(corner: Offset, sx: Float, sy: Float) {
            drawLine(colour, corner, Offset(corner.x + sx * arm, corner.y), w, cap)
            drawLine(colour, corner, Offset(corner.x, corner.y + sy * arm), w, cap)
        }
        if (!shrink) {
            val m = s * 0.1f
            bracket(Offset(m, m), 1f, 1f)
            bracket(Offset(s - m, m), -1f, 1f)
            bracket(Offset(m, s - m), 1f, -1f)
            bracket(Offset(s - m, s - m), -1f, -1f)
        } else {
            val lo = s * 0.4f
            val hi = s * 0.6f
            bracket(Offset(lo, lo), -1f, -1f)
            bracket(Offset(hi, lo), 1f, -1f)
            bracket(Offset(lo, hi), -1f, 1f)
            bracket(Offset(hi, hi), 1f, 1f)
        }
    }
}

/** One saved route in the Routes view: its name and length; tapping it reviews it in the player. */
@Composable
private fun RouteReviewRow(file: File, lengthM: Double?, selected: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = NavRuntime.touchDp.dp)
            .border(BorderStroke(1.dp, if (selected) MaterialTheme.colorScheme.primary else Color.Transparent), RoundedCornerShape(12.dp))
            .clickable(onClick = onSelect).padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(file.nameWithoutExtension, Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
            lengthM?.let { Hint(distanceText(it, NavRuntime.imperial)) }
        }
    }
}
