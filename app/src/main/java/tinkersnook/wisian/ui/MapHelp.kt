package tinkersnook.wisian.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tinkersnook.wisian.Area
import tinkersnook.wisian.engine.Mode
import tinkersnook.wisian.Directions
import tinkersnook.wisian.MapEntry
import tinkersnook.wisian.MapStore
import tinkersnook.wisian.NavRuntime
import kotlin.math.round

/** Help the person said "Not now" to during this run, so it is not offered again whichever map is open. */
private val dismissedHelp = HashSet<String>()

private fun covers(a: Area?, lat: Double, lon: Double) = a != null && lat in a.minLat..a.maxLat && lon in a.minLon..a.maxLon

/** A name for a regional map around a place: the last part of "Station, Town" (the town), without characters a file name cannot hold. */
private fun regionName(label: String): String {
    val part = label.substringAfterLast(',').trim().replace(Regex("[^\\p{L}\\p{N} -]"), "").trim()
    return if (part.isEmpty() || part.equals("this area", true) || part.equals("your position", true) || part.equals("dropped pin", true)) "Region" else part
}

/**
 * What to do about a place the open map does not cover: open an installed map that does, download a map, or cut a
 * regional map around the place (named after it, to edit). Shows the download while it runs.
 */
@Composable
fun MapHelp(place: Pair<Double, Double>, label: String, intro: String?, canCreate: Boolean, onDismiss: () -> Unit, alsoCover: Pair<Double, Double>?, saveSettings: () -> Unit, routeMap: Boolean = false, trip: Boolean = false) {
    val offer = Directions.wholeMapOffer
    if (offer != null) { WholeMapOffer(offer); return }
    var creating by remember { mutableStateOf(false) }
    val installed = MapStore.maps.toList()
    // With [trip], an installed map only counts when it holds the whole journey, not just the place.
    val box = if (trip) Directions.tripBox() else null
    val cover by produceState<MapEntry?>(null, round(place.first * 4), round(place.second * 4), installed.size, Directions.plan) {
        value = withContext(Dispatchers.IO) {
            installed.firstOrNull { m ->
                // A map cut along a trip is only offered while that trip is on.
                if (MapStore.isRouteMap(m.name) && !(Directions.destination != null && Directions.fitsTrip(m))) return@firstOrNull false
                val a = MapStore.boundsOf(m)
                if (box != null) covers(a, box[0], box[1]) && covers(a, box[2], box[3])
                else covers(a, place.first, place.second) && (alsoCover == null || covers(a, alsoCover.first, alsoCover.second))
            }
        }
    }
    val download = MapStore.download
    val cutting = MapStore.cut
    val job = download ?: cutting
    val heading = MaterialTheme.typography.titleSmall
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (intro != null) Text(intro, style = MaterialTheme.typography.bodyMedium)
        if (job != null || MapStore.busyText.isNotEmpty()) {
            Text(if (job != null) (if (download != null) "Downloading " else "Preparing ") + MapStore.title(job.name) else MapStore.busyText, style = MaterialTheme.typography.bodyMedium)
            if (job != null) {
                if (job.totalBytes > 0) Text(sizeText(job.doneBytes) + " of " + sizeText(job.totalBytes), style = MaterialTheme.typography.bodySmall)
                if (job.totalBytes > 0) LinearProgressIndicator(progress = { (job.doneBytes.toFloat() / job.totalBytes).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                TextButton(onClick = { if (download != null) MapStore.cancelDownload() else MapStore.cancelCut(); Directions.mapWorkCancelled() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Cancel") }
            }
        } else {
            val c = cover
            if (c != null) {
                Text("Open", style = heading)
                Button(onClick = { MapStore.setDefault(c); saveSettings(); onDismiss() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(MapStore.title(c.name)) }
            } else {
                val missing = MapStore.sources.filter { it.kind == "map" && MapStore.maps.none { m -> m.name == it.fileName } }
                if (missing.isNotEmpty()) Text("Download", style = heading)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (s in missing) {
                        val size = if (s.sizeMb >= 1000) " (%.1f GB)".format(s.sizeMb / 1000.0) else if (s.sizeMb > 0) " (" + s.sizeMb + " MB)" else ""
                        Button(
                            onClick = { MapStore.message = MapStore.startDownload(s.url, s.fileName, s.sizeMb.coerceAtLeast(100), NavRuntime.mapsWifiOnly) ?: "" },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) { Text(s.name.removeSuffix(" (Mapsforge)") + size) }
                    }
                }
                val source = missing.firstOrNull()
                val line = Directions.plan?.takeIf { directionsActive() }?.let { Pair(it.lat, it.lon) }
                    ?: alsoCover?.let { Pair(doubleArrayOf(place.first, it.first), doubleArrayOf(place.second, it.second)) }
                if (routeMap && line != null && source != null && Directions.wholeMapOffer == null) FilledTonalButton(
                    onClick = { Directions.startRouteMap(source.url, line.first, line.second, Directions.destination?.name ?: Directions.awaitingTo?.name ?: label) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text("Download route map") }
                if (canCreate) FilledTonalButton(onClick = { creating = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Create regional map") }
            }
            TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Not now") }
            if (MapStore.message.isNotEmpty()) Text(MapStore.message, style = MaterialTheme.typography.bodySmall)
        }
    }
    if (creating) RegionPicker(centre = place, suggestedName = regionName(label), onDismiss = { creating = false; onDismiss() })
}

/** A long trip is put to the person with the whole map as the better way to serve it; either choice goes on to the route. */
@Composable
private fun WholeMapOffer(offer: tinkersnook.wisian.SourceEntry) {
    var problem by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("This journey would be better served using the " + offer.name.removeSuffix(" (Mapsforge)") + " map (" + sizeText(offer.sizeMb * 1_048_576L) + ").", style = MaterialTheme.typography.bodyMedium)
        Button(
            onClick = {
                val r = MapStore.startDownload(offer.url, offer.fileName, offer.sizeMb.coerceAtLeast(100), NavRuntime.mapsWifiOnly)
                if (r == null) Directions.chooseWholeMap(true) else problem = r
            },
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) { Text("Download") }
        if (problem.isNotEmpty()) Text(problem, style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { Directions.chooseWholeMap(false) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Not now") }
    }
}

/** Where the open map falls short, what to tell the person, and how to dismiss the help; see [mapHelpNeed]. */
class MapHelpNeed(val place: Pair<Double, Double>, val label: String, val intro: String, val position: Boolean, val dismiss: () -> Unit)

/**
 * Non-null while Directions is on and the open map does not cover the place it goes to or the middle of the view
 * (the screen would be blank), and the help is not dismissed. The person's own position is never asked about: the target button opens the map that covers it.
 */
@Composable
fun mapHelpNeed(): MapHelpNeed? {
    val displayName = MapStore.defaultName
    val installed = MapStore.maps.toList()
    val bounds by produceState<Area?>(null, displayName, installed.size) {
        value = withContext(Dispatchers.IO) { installed.firstOrNull { it.name == displayName }?.let { MapStore.boundsOf(it) } }
    }
    val b = bounds
    val dest = if (directionsActive()) Directions.destination else null
    val box = if (dest != null) Directions.tripBox() else null
    // An installed map that holds the whole trip means nothing to ask: the open map is switched to it (Directions.ensureDisplayMap).
    val suitable by produceState(false, installed.size, dest, Directions.plan) {
        value = withContext(Dispatchers.IO) {
            box != null && installed.any { m -> MapStore.boundsOf(m)?.let { a -> covers(a, box[0], box[1]) && covers(a, box[2], box[3]) } == true }
        }
    }
    // A bus or train trip gets its map by itself (Directions.ensureDisplayMap): the card is held back a moment so it does not flash up first.
    val auto = NavRuntime.selectedMode == Mode.BUS || NavRuntime.selectedMode == Mode.TRAIN
    val settled by produceState(!auto, Directions.plan, installed.size) {
        value = !auto
        if (auto) { kotlinx.coroutines.delay(1500.milliseconds); value = true }
    }
    val region = MapStore.title(displayName)
    // While a map for the trip is being fetched or cut, that is what the card says, not that the open map falls short.
    val coming = MapStore.cut != null || MapStore.download != null
    val tripOut = b != null && box != null && !(covers(b, box[0], box[1]) && covers(b, box[2], box[3]))
    val viewOut = b != null && dest != null && NavRuntime.anchorValid && !covers(b, NavRuntime.viewLat, NavRuntime.viewLon)
    val need: MapHelpNeed? = when {
        tripOut && !suitable && dest != null && Directions.plan != null -> MapHelpNeed(Pair(dest.lat, dest.lon), dest.name, if (coming) "Getting a map for this route." else "$region does not cover that location.", false) {}
        viewOut && !suitable && Directions.plan != null -> MapHelpNeed(Pair(NavRuntime.viewLat, NavRuntime.viewLon), "this area", if (coming) "Getting a map for this route." else "$region does not cover that location.", false) {}
        else -> null
    }
    val key = need?.let { it.label + round(it.place.first) + "," + round(it.place.second) } ?: ""
    var dismissed by remember(key) { mutableStateOf(key in dismissedHelp) }
    if (need == null || dismissed || !settled || Directions.mapOffer != null || Directions.swapOffer != null) return null
    return MapHelpNeed(need.place, need.label, need.intro, need.position) { dismissedHelp.add(key); dismissed = true }
}

/** On the map, top: the help when the person's position is outside the open map and no directions are on screen (with directions it is in their card). */
@Composable
fun MapHelpCard(saveSettings: () -> Unit, modifier: Modifier = Modifier) {
    val need = mapHelpNeed()
    if (directionsActive() || need == null || !need.position) return
    Column(modifier.background(MaterialTheme.colorScheme.background.copy(alpha = 0.92f), RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 8.dp)) {
        MapHelp(need.place, need.label, need.intro, true, need.dismiss, null, saveSettings)
    }
}
