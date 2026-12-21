package tinkersnook.wisian.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import tinkersnook.wisian.MapStore
import tinkersnook.wisian.MapSuggest
import tinkersnook.wisian.NavRuntime
import tinkersnook.wisian.SuggestedMap
import tinkersnook.wisian.engine.Mode

private const val LARGE_MAP_MB = 300

private enum class MapStep { IDLE, LOCATING, SUGGEST, CHOOSE, STARTED }

/** Shown once, the first time the app opens: allow location, say how you travel, get a map. [onDone] leaves it for good. */
@Composable
fun FirstRunScreen(actions: AppActions, onDone: () -> Unit) {
    var locationSkipped by remember { mutableStateOf(false) }
    var modeChosen by remember { mutableStateOf(false) }
    var step by remember { mutableStateOf(MapStep.IDLE) }
    var suggestion by remember { mutableStateOf<SuggestedMap?>(null) }
    var problem by remember { mutableStateOf("") }
    var picker by remember { mutableStateOf(false) }
    val touch = NavRuntime.touchDp.dp

    // Once location is allowed the app looks for a position by itself.
    LaunchedEffect(NavRuntime.permissionGranted) {
        if (NavRuntime.permissionGranted && step == MapStep.IDLE) step = MapStep.LOCATING
    }

    // Looks for a position for up to a minute, then suggests the map that covers it or asks the person to choose.
    LaunchedEffect(step) {
        if (step != MapStep.LOCATING) return@LaunchedEffect
        var waited = 0L
        while (NavRuntime.estimate() == null && waited < 60_000L) { delay(500.milliseconds); waited += 500 }
        val here = NavRuntime.estimate()
        suggestion = here?.let { MapSuggest.forPosition(it.first, it.second) }
        step = if (suggestion != null) MapStep.SUGGEST else MapStep.CHOOSE
    }

    Column(
        Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Title("Welcome")

        Panel(null) {
            if (NavRuntime.permissionGranted) Value("✓  Location allowed")
            else {
                Value("1  Allow location")
                Hint("Lets the phone see satellites and phone masts. The app works with no signal at all once it has a start position.")
                // Skip stays changeable: Allow can still be chosen afterwards, as with the travel mode.
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { locationSkipped = false; actions.requestLocation() }, Modifier.weight(1f).height(touch)) { Text("Allow") }
                    if (locationSkipped) Button(onClick = { locationSkipped = true }, Modifier.weight(1f).height(touch)) { Text("Skip") }
                    else OutlinedButton(onClick = { locationSkipped = true }, Modifier.weight(1f).height(touch)) { Text("Skip") }
                }
            }
        }

        Panel(null) {
            if (modeChosen) Value("✓  Travelling by " + modeWord(NavRuntime.selectedMode))
            else {
                Value("2  How do you travel?")
                Hint("You can change this any time from the top of the Nav screen.")
            }
            Segments(listOf("Foot", "Horse", "Bike", "Car", "Bus", "Train"), if (modeChosen) NavRuntime.selectedMode.ordinal else -1) {
                NavRuntime.selectedMode = Mode.entries[it]
                modeChosen = true
                actions.saveSettings()
            }
        }

        Panel(null) {
            Value("3  Get a map")
            val chooseMap = { NavRuntime.mapsSection = 1; NavRuntime.goToTab = 3; onDone() }
            when (step) {
                MapStep.IDLE ->
                    if (locationSkipped) OutlinedButton(onClick = chooseMap, modifier = Modifier.fillMaxWidth().height(touch)) { Text("Choose a map") }
                    else Hint("Allow location so the app can suggest your map")
                MapStep.LOCATING -> Hint(if (NavRuntime.locationOn) "Finding where you are…" else "Location is off, so the phone cannot find where you are.")
                MapStep.SUGGEST -> {
                    val map = suggestion
                    if (map != null) {
                        fun downloadAll() {
                            val error = MapStore.startDownload(map.url, map.file, map.sizeMb, NavRuntime.mapsWifiOnly)
                            if (error == null) { problem = ""; step = MapStep.STARTED } else problem = error
                        }
                        val size = sizeText(map.sizeMb * 1_048_576L)
                        val pad = PaddingValues(horizontal = 8.dp)
                        if (map.sizeMb > LARGE_MAP_MB) {
                            // A large country: the area picker comes first, so only the part needed is downloaded.
                            Hint("This looks like " + map.name + ". The whole country is about " + size + " and Wi-Fi is best. Choose just the area you need, or download all of it.")
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = {
                                        if (MapStore.sources.none { it.kind == "map" && it.fileName == map.file }) MapStore.addSource(map.name + " (Mapsforge)", map.url)
                                        picker = true
                                    },
                                    modifier = Modifier.weight(1f).height(touch), contentPadding = pad,
                                ) { Text("Region Map", maxLines = 1) }
                                OutlinedButton(onClick = { downloadAll() }, Modifier.weight(1f).height(touch), contentPadding = pad) { Text("Country Map", maxLines = 1) }
                            }
                            TextButton(onClick = chooseMap, Modifier.fillMaxWidth()) { Text("Not right? Choose another map") }
                        } else {
                            Hint("This looks like " + map.name + " (about " + size + "). Download this map so it works without signal? Wi-Fi is best.")
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { downloadAll() }, modifier = Modifier.weight(1f).height(touch), contentPadding = pad) { Text("Download") }
                                OutlinedButton(onClick = chooseMap, modifier = Modifier.weight(1f).height(touch), contentPadding = pad) { Text("Choose another") }
                            }
                        }
                    }
                }
                MapStep.CHOOSE -> {
                    Hint("The phone could not find where you are. Pick a map from the list on the Maps screen.")
                    OutlinedButton(onClick = chooseMap, modifier = Modifier.fillMaxWidth().height(touch)) { Text("Choose a map") }
                }
                // Progress and any error show here, so they are seen before leaving the welcome screen.
                MapStep.STARTED -> MapsProgress(framed = false)
            }
            if (problem.isNotEmpty()) Hint(problem)
        }

        if (picker) {
            val suggested = suggestion
            RegionPicker(preferFile = suggested?.file, onDismiss = {
                picker = false
                // Choosing an area starts the download, which carries on from the Maps screen.
                if (MapStore.cut != null || MapStore.download != null) step = MapStep.STARTED
            })
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = onDone, modifier = Modifier.height(touch)) { Text("Done") }
        }
    }
}

private fun modeWord(m: Mode): String = when (m) {
    Mode.FOOT -> "foot"
    Mode.BIKE -> "bike"
    Mode.CAR -> "car"
    Mode.BUS -> "bus"
    Mode.HORSE -> "horse"
    Mode.TRAIN -> "train"
}
