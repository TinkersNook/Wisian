package tinkersnook.wisian.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.window.Dialog
import tinkersnook.wisian.NcnData
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import tinkersnook.wisian.DemStore
import tinkersnook.wisian.Directions
import tinkersnook.wisian.NavRuntime

private const val CONTOUR_AUTO = 0xFFB0763A.toInt()
private const val HILLSHADE_AUTO = 0xFF000000.toInt()

/**
 * The layers sheet on NAV, one compact row per layer: which paths, routes and relief are drawn over the map, with a
 * swatch that opens its colour and thickness. Theme is under CONFIG.
 */
@Composable
fun LayersPanel(actions: AppActions) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Markers")
                if (tinkersnook.wisian.Markers.list.isNotEmpty()) Hint(tinkersnook.wisian.Markers.list.count { it.id !in tinkersnook.wisian.Markers.hidden }.toString() + " of " + tinkersnook.wisian.Markers.list.size + " shown")
            }
            OutlinedButton(onClick = { NavRuntime.markerScreen = true }, Modifier.height(NavRuntime.touchDp.dp)) { Text("Manage", maxLines = 1) }
            Switch(checked = NavRuntime.showMarkers, onCheckedChange = { NavRuntime.showMarkers = it; actions.saveSettings() })
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val files = remember(NavRuntime.routesTick) { actions.routeFiles() }
            Column(Modifier.weight(1f)) {
                Text("Saved routes")
                if (files.isNotEmpty()) Hint(files.count { it.name !in NavRuntime.hiddenRoutes }.toString() + " of " + files.size + " shown")
            }
            OutlinedButton(onClick = { NavRuntime.routeScreen = "" }, Modifier.height(NavRuntime.touchDp.dp)) { Text("Manage", maxLines = 1) }
            Switch(checked = NavRuntime.showRoutes, onCheckedChange = { NavRuntime.showRoutes = it; actions.saveSettings() })
        }
        SectionDivider()
        TrailRow("Footpaths", NavRuntime.footMode, { NavRuntime.footMode = it; actions.saveSettings() }) {
            StyleSwatch("Footpaths", NavRuntime.footColour, 0xFFE53935.toInt(), NavRuntime.footWidth, 2.6f) { c, t ->
                NavRuntime.footColour = c; NavRuntime.footWidth = t; actions.saveSettings()
            }
        }
        TrailRow("Bridleways", NavRuntime.bridleMode, { NavRuntime.bridleMode = it; actions.saveSettings() }) {
            StyleSwatch("Bridleways", NavRuntime.bridleColour, 0xFFF9A825.toInt(), NavRuntime.bridleWidth, 2.6f) { c, t ->
                NavRuntime.bridleColour = c; NavRuntime.bridleWidth = t; actions.saveSettings()
            }
        }
        // Cycling: paths (square dots), regional routes (dashed) and national routes (solid) share one switch, colour and thickness.
        TrailRow("Cycling", NavRuntime.cycleMode, { NavRuntime.cycleMode = it; NavRuntime.ncnMode = it; actions.saveSettings() }) {
            StyleSwatch("Cycling", NavRuntime.cycleColour, 0xFF1E88E5.toInt(), NavRuntime.cycleWidth, 2.6f) { c, t ->
                NavRuntime.cycleColour = c; NavRuntime.cycleWidth = t; actions.saveSettings()
            }
        }
        CycleRoutesRow(actions)
        TrailRow("Fuel Stops", NavRuntime.fuelMode, { NavRuntime.fuelMode = it; actions.saveSettings() }) {
            StyleSwatch("Fuel Stops", NavRuntime.fuelColour, 0xFFD55E00.toInt(), null, 0f) { c, _ -> NavRuntime.fuelColour = c; actions.saveSettings() }
        }
        TrailRow("Bus Routes", NavRuntime.busMode, { NavRuntime.busMode = it; actions.saveSettings() }) {
            StyleSwatch("Bus Routes", NavRuntime.busColour, 0xFFE69F00.toInt(), null, 0f) { c, _ -> NavRuntime.busColour = c; actions.saveSettings() }
        }
        TrailRow("Railways", NavRuntime.railMode, { NavRuntime.railMode = it; actions.saveSettings() }) {
            StyleSwatch("Railways", NavRuntime.railColour, 0xFFCC79A7.toInt(), NavRuntime.railWidth, 2.6f) { c, t ->
                NavRuntime.railColour = c; NavRuntime.railWidth = t; actions.saveSettings()
            }
        }
        TrailRow("Underground", NavRuntime.tubeMode, { NavRuntime.tubeMode = it; actions.saveSettings(); Directions.tubeChanged() }) {
            StyleSwatch("Underground", NavRuntime.tubeColour, 0xFF9E4B86.toInt(), NavRuntime.tubeWidth, 2.6f) { c, t ->
                NavRuntime.tubeColour = c; NavRuntime.tubeWidth = t; actions.saveSettings()
            }
        }
        val haveElevation = DemStore.tiles > 0
        SwitchSwatchRow("Hillshade", NavRuntime.hillshade, haveElevation, { NavRuntime.hillshade = it; actions.saveSettings() }) {
            val shown = if (NavRuntime.hillshadeColour == 0) HILLSHADE_AUTO else NavRuntime.hillshadeColour
            StyleSwatch("Hillshade", shown, HILLSHADE_AUTO, null, 0f) { c, _ ->
                NavRuntime.hillshadeColour = if (c == HILLSHADE_AUTO) 0 else c; actions.saveSettings()
            }
        }
        SwitchSwatchRow("Contour lines", NavRuntime.contours, haveElevation, { NavRuntime.contours = it; actions.saveSettings() }) {
            val shown = if (NavRuntime.contourColour == 0) CONTOUR_AUTO else NavRuntime.contourColour
            StyleSwatch("Contour lines", shown, CONTOUR_AUTO, NavRuntime.contourWidth, 1.8f) { c, t ->
                NavRuntime.contourColour = if (c == CONTOUR_AUTO) 0 else c; NavRuntime.contourWidth = t; actions.saveSettings()
            }
        }
        if (!haveElevation) Hint("Hillshade and contour lines need elevation data. Download it under Maps.")
    }
}

/** National and regional cycle routes: a download button until the data is on the phone (colour, thickness and switch are the Cycling row's). */
@Composable
private fun CycleRoutesRow(actions: AppActions) {
    var ask by remember { mutableStateOf(false) }
    var askRegional by remember { mutableStateOf(false) }
    if (NcnData.ready) {
        if (NcnData.regional) {
            Hint("Cycling: national routes are a solid line, regional routes dashed, cycle paths square dots.")
        } else {
            // Routes downloaded before regional ones were added: offer them once.
            val adding = NcnData.progress
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Regional routes are not on this phone yet.", Modifier.weight(1f))
                OutlinedButton(
                    onClick = { if (adding == null) askRegional = true else NcnData.cancel() },
                    modifier = Modifier.height(NavRuntime.touchDp.dp),
                ) { Text(adding ?: "Add (about 4 MB)", maxLines = 1) }
            }
            if (adding != null) Hint("Fetched in parts from a shared server, which can be slow. Tap the button to stop.")
            NcnData.error?.let { Hint(it) }
        }
        if (askRegional) {
            Dialog(onDismissRequest = { askRegional = false }) {
                Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Text("Add regional routes?", style = MaterialTheme.typography.headlineSmall)
                        Text("Regional cycle routes for Great Britain, a few MB. They are saved on the phone and work without signal. Needs a connection once.")
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Spacer(Modifier.weight(1f))
                            TextButton(onClick = { askRegional = false; NcnData.download(regionalOnly = true) { } }) { Text("Confirm") }
                            Spacer(Modifier.weight(1f))
                            TextButton(onClick = { askRegional = false }) { Text("Cancel") }
                        }
                    }
                }
            }
        }
        return
    }
    val busy = NcnData.progress
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("National and regional cycle routes", Modifier.weight(1f))
        OutlinedButton(
            onClick = { if (busy == null) ask = true else NcnData.cancel() },
            modifier = Modifier.weight(1.9f).height(NavRuntime.touchDp.dp),
        ) { Text(busy ?: "Download layer", maxLines = 1) }
    }
    if (busy != null) Hint("Fetched in parts from a shared server, which can be slow. Tap the button to stop.")
    NcnData.error?.let { Hint(it) }
    if (ask) {
        Dialog(onDismissRequest = { ask = false }) {
            Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text("Get cycle routes?", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "National and regional cycle routes for Great Britain, a few MB. They are saved on the phone and work " +
                            "without signal. Needs a connection once.",
                    )
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = {
                            ask = false
                            NcnData.download { NavRuntime.ncnMode = NavRuntime.cycleMode; actions.saveSettings() }
                        }) { Text("Confirm") }
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { ask = false }) { Text("Cancel") }
                    }
                }
            }
        }
    }
}

/** Off / On / Auto for a kind of path (Auto draws it for the matching travel mode), then its swatch. */
@Composable
private fun TrailRow(label: String, mode: Int, onMode: (Int) -> Unit, swatch: @Composable () -> Unit) {
    val height = NavRuntime.touchDp.dp
    // Modes are 0 off, 1 auto, 2 on; the buttons read Off, On, Auto.
    val order = listOf(0 to "Off", 2 to "On", 1 to "Auto")
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Row(Modifier.weight(1.9f), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            for ((value, text) in order) {
                val modifier = Modifier.weight(1f).height(height)
                val pad = PaddingValues(2.dp)
                val content: @Composable () -> Unit = { Text(text, Modifier.fillMaxWidth(), maxLines = 1, textAlign = TextAlign.Center) }
                if (mode == value) Button(onClick = { onMode(value) }, modifier = modifier, contentPadding = pad) { content() }
                else OutlinedButton(onClick = { onMode(value) }, modifier = modifier, contentPadding = pad) { content() }
            }
            swatch()
        }
    }
}

/** A switch with its swatch at the end of the row. */
@Composable
private fun SwitchSwatchRow(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit, swatch: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, enabled = enabled, onCheckedChange = onChange)
        swatch()
    }
}
