package tinkersnook.wisian.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToLong
import tinkersnook.wisian.AppUpdate
import tinkersnook.wisian.Benchmark
import tinkersnook.wisian.WISIAN_UPDATE
import tinkersnook.wisian.MapStats
import tinkersnook.wisian.NavRuntime
import tinkersnook.wisian.PictureBench
import tinkersnook.wisian.engine.Mode
import java.util.Locale
import kotlin.math.exp
import kotlin.math.ln

/** CONFIG tab: one scrolling screen. Changes apply straight away and are remembered. */
@Composable
fun ConfigScreen(dark: Boolean, onDarkChange: (Boolean) -> Unit, actions: AppActions) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Title("Config")
        TravelMode(actions)
        Panel("Button size") {
            Segments(listOf("48 px", "64 px", "80 px"), listOf(48, 64, 80).indexOf(NavRuntime.touchDp).coerceAtLeast(0)) {
                NavRuntime.touchDp = listOf(48, 64, 80)[it]
                actions.saveSettings()
            }
            Hint("Larger for gloves.")
        }
        Panel("Speed unit") {
            Segments(SPEED_UNIT_NAMES, NavRuntime.speedUnit) {
                NavRuntime.speedUnit = it
                actions.saveSettings()
            }
            Hint("mph shows distances in feet and miles. km/h and m/s show metres and kilometres.")
        }
        Panel("Position shown as") {
            Segments(listOf("Latitude, longitude", "Map reference"), if (NavRuntime.coordGrid) 1 else 0) {
                NavRuntime.chooseCoordGrid(it == 1)
                actions.saveSettings()
            }
            Hint("The map reference is the grid printed on Ordnance Survey maps, such as TQ 5937 0479, for Great Britain. Elsewhere latitude and longitude are shown. Either can be typed in the position box.")
        }
        Panel("Display") {
            SwitchRow("Dark mode", dark) { onDarkChange(it) }
            SwitchRow("Keep screen on", NavRuntime.keepScreenOn) {
                NavRuntime.keepScreenOn = it
                actions.saveSettings()
            }
            SwitchRow("Pause sensing in background", NavRuntime.pauseInBackground) {
                NavRuntime.pauseInBackground = it
                actions.saveSettings()
            }
        }
        MapLook(actions)
        StatusColours(dark, actions)
        RoadsAndPaths(actions)
        Panel("Config") {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val btn = Modifier.weight(1f).height(NavRuntime.touchDp.dp)
                val pad = PaddingValues(horizontal = 4.dp)
                OutlinedButton(onClick = { actions.exportSettings() }, modifier = btn, contentPadding = pad) { Text("Save Config", Modifier.fillMaxWidth(), maxLines = 1, textAlign = androidx.compose.ui.text.style.TextAlign.Center, fontSize = 14.sp) }
                OutlinedButton(onClick = { actions.importSettings() }, modifier = btn, contentPadding = pad) { Text("Open Config", Modifier.fillMaxWidth(), maxLines = 1, textAlign = androidx.compose.ui.text.style.TextAlign.Center, fontSize = 14.sp) }
                OutlinedButton(onClick = { actions.shareSettings() }, modifier = btn, contentPadding = pad) { Text("Share Config", Modifier.fillMaxWidth(), maxLines = 1, textAlign = androidx.compose.ui.text.style.TextAlign.Center, fontSize = 14.sp) }
            }
        }
        LogStorage(actions)
        RestoreDefaults(actions)
        UpdatePanel()
        Panel("Android") {
            Caption("Precise location: " + if (NavRuntime.permissionGranted) "allowed" else "not allowed")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { actions.openAppSettings() }) { Text("App settings") }
                OutlinedButton(onClick = { actions.openBatterySettings() }) { Text("Battery") }
            }
        }
        var taps by remember { mutableIntStateOf(0) }
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { Hint("Wisian " + AppUpdate.versionName() + " - " + WISIAN_UPDATE, Modifier.clickable { taps++ }) }
        if (taps >= 5) MapBenchmark(actions)
    }
}

/** How long logs are kept, and how much space they use now. */
@Composable
private fun LogStorage(actions: AppActions) {
    val keep = listOf(0, 30, 90, 365)
    val used = remember(NavRuntime.logKeepDays) { actions.logFiles().sumOf { it.length() } }
    Panel("Logs") {
            SwitchRow("Keep Directions with logs", NavRuntime.keepDirections) {
                NavRuntime.keepDirections = it
                actions.saveSettings()
            }
            Hint("When on, each log you record while following Directions keeps where you were going and the planned route, so you can see it under your track in Logs. Off by default; nothing is kept unless this is on.")
        Rule()
        Text("Delete logs older than")
        Segments(listOf("Never", "1 month", "3 months", "1 year"), keep.indexOf(NavRuntime.logKeepDays).coerceAtLeast(0)) {
            NavRuntime.logKeepDays = keep[it]
            actions.saveSettings()
        }
        Hint("Logs use " + sizeText(used) + " now. Checked each time the app opens. A deleted log cannot be brought back, so share any you want to keep first.")
    }
}

@Composable
private fun TravelMode(actions: AppActions) {
    var editing by remember { mutableStateOf(false) }
    val mode = NavRuntime.selectedMode
    val imperial = NavRuntime.imperial
    val min = NavRuntime.limitMin[mode] ?: 5.0
    val max = NavRuntime.limitMax[mode] ?: 100.0
    // Log scale, so small values get fine control.
    val span = ln(max / min).coerceAtLeast(0.001)
    fun toT(v: Double) = (ln(v.coerceIn(min, max) / min) / span).toFloat()
    fun toValue(t: Float) = (min * exp(span * t)).roundToLong().toDouble()
    var t by remember(mode, min, max) { mutableFloatStateOf(toT(NavRuntime.thresholdFor(mode))) }

    Panel("Travel mode") {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (m in Mode.entries) {
                val on = mode == m
                Box(
                    Modifier.weight(1f).height(NavRuntime.touchDp.dp + 16.dp)
                        .border(BorderStroke(if (on) 2.dp else 1.dp, if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant), RoundedCornerShape(12.dp))
                        .clickable {
                            NavRuntime.setMode(m)
                            actions.saveSettings()
                        },
                ) {
                    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        ModeIcon(m, 28.dp)
                        Text(m.name, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    }
                    if (NavRuntime.voiceOn(m)) SpeakerBadge(Modifier.align(Alignment.TopEnd).padding(5.dp))
                }
            }
        }
        Rule()
        VoiceForMode(mode, actions)
        Rule()
        if (mode == Mode.FOOT) {
            Caption("Long walks")
            Segments(listOf("Quick", "Balanced", "Thorough"), NavRuntime.routeEffort) {
                NavRuntime.routeEffort = it
                actions.saveSettings()
            }
            Hint("For walks of over about 90 miles. Quick gives the first route found, in a few minutes. Balanced then looks for shortcuts, which takes longer but can save many miles. Thorough keeps looking until it finds no more, and can take much longer again. Shorter walks are always searched fully.")
            Rule()
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Caption("Check Position drift at", Modifier.weight(1f))
            Value(limitText(toValue(t), imperial))
        }
        Slider(
            value = t,
            onValueChange = { t = it },
            onValueChangeFinished = {
                NavRuntime.setRecalThreshold(toValue(t))
                actions.saveSettings()
            },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(Modifier.fillMaxWidth()) {
            Caption(limitText(min, imperial), Modifier.weight(1f))
            Caption("default " + limitText(NavRuntime.defaultThreshold(mode), imperial), Modifier.weight(2f))
            Caption(limitText(max, imperial))
        }
        Hint("Drift ${String.format(Locale.US, "%.0f", mode.driftFraction * 100)}% of distance travelled.")
        Rule()
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Range for ${mode.name}")
                Hint(limitText(min, imperial) + " – " + limitText(max, imperial))
            }
            TextButton(onClick = { editing = true }) { Text("Edit") }
        }
    }
    if (editing) LimitRangeDialog(mode, actions) { editing = false }
}

/** Sets the smallest and largest recalibration limit the slider offers for a travel mode. */
@Composable
private fun LimitRangeDialog(m: Mode, actions: AppActions, onClose: () -> Unit) {
    val imperial = NavRuntime.imperial
    var lo by remember(m) { mutableStateOf(editableLength(NavRuntime.limitMin[m] ?: 5.0, imperial)) }
    var hi by remember(m) { mutableStateOf(editableLength(NavRuntime.limitMax[m] ?: 100.0, imperial)) }
    val loM = parseLength(lo, imperial)
    val hiM = parseLength(hi, imperial)
    val ok = loM != null && hiM != null && loM >= 1.0 && hiM > loM * 1.5
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("${m.name} range (${lengthUnitName(imperial)})") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(lo, { lo = it }, label = { Text("Smallest") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                OutlinedTextField(hi, { hi = it }, label = { Text("Largest") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                if (!ok) Hint("Smallest at least 1 m (3 ft); largest at least 1.5 × smallest.")
            }
        },
        dismissButton = {
            TextButton(enabled = ok, onClick = {
                NavRuntime.setLimitRange(m, loM!!, hiM!!)
                actions.saveSettings()
                onClose()
            }) { Text("OK") }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Cancel") } },
    )
}

private fun shortName(n: String) = n.substringBefore(" (")

@Composable
private fun StatusColours(dark: Boolean, actions: AppActions) {
    Panel("Status colours") {
        Palettes.names.forEachIndexed { i, name ->
            val c = Palettes.colors(i, dark)
            val pick = {
                NavRuntime.palette = i
                actions.saveSettings()
            }
            Row(Modifier.fillMaxWidth().clickable { pick() }, verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = NavRuntime.palette == i, onClick = { pick() })
                Text(name, Modifier.weight(1f))
                val b = Palettes.backdrop(i, dark)
                for (color in listOf(b.background, b.accent, c.gnss, c.deadReckoning, c.recalibrate, c.noStart)) {
                    Box(Modifier.padding(start = 3.dp).size(18.dp).background(color).border(BorderStroke(1.dp, MaterialTheme.colorScheme.outline)))
                }
            }
        }
        Hint("Each scheme sets the background and accent as well as the status colours. Every status also has a symbol and text.")
        if (NavRuntime.palette == Palettes.CUSTOM) CustomEditor(actions)
    }
}

@Composable
private fun CustomEditor(actions: AppActions) {
    Rule()
    Caption("Custom colours")
    Hint("Tap a colour to change it. Custom background colours apply in both light and dark mode.")
    val labels = listOf("Satellites", "Estimating", "Check position", "Not running", "Background", "Panel", "Accent")
    labels.forEachIndexed { i, label ->
        ColourChoice(label, Palettes.fullCustom(NavRuntime.customColors)[i]) { argb ->
            NavRuntime.customColors = Palettes.fullCustom(NavRuntime.customColors).toMutableList().also { l -> l[i] = argb }
            actions.saveSettings()
        }
    }
    Palettes.checkCustom(NavRuntime.customColors)?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    Caption("Start from")
    for (rowIndexes in (0..4).chunked(3)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (i in rowIndexes) {
                OutlinedButton(
                    onClick = {
                        val c = Palettes.colors(i, true)
                        val b = Palettes.backdrop(i, true)
                        NavRuntime.customColors = listOf(
                            c.gnss.toArgb(), c.deadReckoning.toArgb(), c.recalibrate.toArgb(), c.notRunning.toArgb(),
                            b.background.toArgb(), b.panel.toArgb(), b.accent.toArgb(),
                        )
                        actions.saveSettings()
                    },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp),
                ) { Text(shortName(Palettes.names[i]), maxLines = 1) }
            }
            // keeps the buttons of a short last row the same width as the rest
            repeat(3 - rowIndexes.size) { Box(Modifier.weight(1f)) }
        }
    }
    OutlinedButton(onClick = {
        NavRuntime.customColors = Palettes.customDefault
        actions.saveSettings()
    }) { Text("Reset custom") }
}

/** Developer: runs the map benchmark and shows or copies its report. Opened by tapping the version line five times. */
@Composable
private fun MapBenchmark(actions: AppActions) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var report by remember { mutableStateOf(MapStats.report()) }
    Panel("Developer: map benchmark") {
        val frictions = listOf(1.0f, 0.8f, 0.6f, 0.45f, 0.3f, 0.2f)
        val boosts = listOf(1.0f, 1.3f, 1.6f, 2.0f, 2.5f)
        Caption("3D up/down glide friction (lower glides further)")
        Segments(frictions.map { it.toString() }, frictions.indexOfFirst { kotlin.math.abs(it - NavRuntime.glide3dFriction) < 0.01f }.coerceAtLeast(0)) { NavRuntime.glide3dFriction = frictions[it]; actions.saveSettings() }
        Caption("3D up/down flick speed (times)")
        Segments(boosts.map { it.toString() }, boosts.indexOfFirst { kotlin.math.abs(it - NavRuntime.glide3dBoost) < 0.01f }.coerceAtLeast(0)) { NavRuntime.glide3dBoost = boosts[it]; actions.saveSettings() }
        OutlinedButton(onClick = { Benchmark.start() }, enabled = !Benchmark.running, modifier = Modifier.fillMaxWidth().height(NavRuntime.touchDp.dp)) {
            Text(if (Benchmark.running) "Benchmark running" else "Run benchmark (about " + (Benchmark.steps().size * 29 / 60 + 1) + " minutes)", maxLines = 1)
        }
        Hint("Moves the map by itself along the same route for each setting, starting each time with empty tile caches, and shows the results here. Set the layers and 2D or 3D first, and leave the phone alone while it runs.")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val btn = Modifier.weight(1f).height(NavRuntime.touchDp.dp)
            val pad = PaddingValues(horizontal = 4.dp)
            OutlinedButton(onClick = { Benchmark.report = ""; report = MapStats.report() }, modifier = btn, contentPadding = pad) { Text("Show results", Modifier.fillMaxWidth(), maxLines = 1, fontSize = 14.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
            OutlinedButton(onClick = {
                val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("Map benchmark", Benchmark.report.ifEmpty { MapStats.report() }))
            }, modifier = btn, contentPadding = pad) { Text("Copy", Modifier.fillMaxWidth(), maxLines = 1, fontSize = 14.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
            OutlinedButton(onClick = { MapStats.clear(); Benchmark.report = ""; report = MapStats.report() }, modifier = btn, contentPadding = pad) { Text("Clear", Modifier.fillMaxWidth(), maxLines = 1, fontSize = 14.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
        }
        Caption(Benchmark.report.ifEmpty { report })
        OutlinedButton(onClick = { PictureBench.start() }, enabled = !PictureBench.running, modifier = Modifier.fillMaxWidth().height(NavRuntime.touchDp.dp)) {
            Text(if (PictureBench.running) "Timing the map picture" else "Time the map picture", maxLines = 1)
        }
        Hint("Times each way of drawing the Send my location picture at the current position (about a minute) and saves the pictures in the logs folder. Needs a position.")
        if (PictureBench.report.isNotEmpty()) {
            OutlinedButton(onClick = {
                val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("Map picture timing", PictureBench.report))
            }, modifier = Modifier.fillMaxWidth().height(NavRuntime.touchDp.dp)) { Text("Copy picture timing", maxLines = 1) }
            OutlinedButton(onClick = { PictureBench.share(context) }, modifier = Modifier.fillMaxWidth().height(NavRuntime.touchDp.dp)) { Text("Share timing and pictures", maxLines = 1) }
            Caption(PictureBench.report)
        }
    }
}

/** How the map is drawn overall: light, dark or following the app. What is drawn over it is chosen from the layers button on NAV. */
@Composable
private fun MapLook(actions: AppActions) {
    Panel("Map look") {
        Caption("Theme")
        Segments(listOf("Dark", "Light", "Follow app"), NavRuntime.mapStyle) {
            NavRuntime.mapStyle = it
            actions.saveSettings()
        }
    }
}

@Composable
private fun RoadsAndPaths(actions: AppActions) {
    Panel("Roads and paths") {
        SwitchRow("Snap to roads and paths", NavRuntime.roadMatching) {
            NavRuntime.roadMatching = it
            actions.saveSettings()
        }
        Hint("While there are no satellites, the position is pulled onto a road or path of the default map when it fits the heading. Open ground changes nothing.")
        Text("With GPS", style = MaterialTheme.typography.titleMedium)
        // One choice per line, so each label reads in full; the line under them explains the one chosen.
        val gpsChoices = listOf(
            "Raw GPS" to "Each fix is shown as it is.",
            "Snap when sure" to "A good fix, or a run of fixes that clearly follows one road or path, is put on it. A doubtful one is left alone.",
            "Always snap" to "Every fix that fits a nearby road or path is put on it, on the one the fixes before it were on.",
        )
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            gpsChoices.forEachIndexed { i, (label, _) ->
                val modifier = Modifier.fillMaxWidth().height(NavRuntime.touchDp.dp)
                val choose = { NavRuntime.gnssSnap = i; actions.saveSettings() }
                if (i == NavRuntime.gnssSnap) androidx.compose.material3.Button(onClick = choose, enabled = NavRuntime.roadMatching, modifier = modifier) { Text(label, maxLines = 1) }
                else OutlinedButton(onClick = choose, enabled = NavRuntime.roadMatching, modifier = modifier) { Text(label, maxLines = 1) }
            }
        }
        Hint(gpsChoices[NavRuntime.gnssSnap.coerceIn(0, 2)].second + " The map and the route you record follow this.")
    }
}

@Composable
private fun RestoreDefaults(actions: AppActions) {
    var confirm by remember { mutableStateOf(false) }
    var clearLearned by remember { mutableStateOf(false) }
    Panel("Restore defaults") {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { clearLearned = !clearLearned }) {
            Checkbox(checked = clearLearned, onCheckedChange = { clearLearned = it })
            Text("Also clear what the app has learned")
        }
        OutlinedButton(onClick = { confirm = true }, modifier = Modifier.fillMaxWidth().height(NavRuntime.touchDp.dp)) { Text("Restore defaults") }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Restore defaults?") },
            text = { Text("All settings return to their starting values. Logs are kept.") },
            dismissButton = { TextButton(onClick = { actions.restoreDefaults(clearLearned); confirm = false }) { Text("Restore") } },
            confirmButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
        )
    }
}
