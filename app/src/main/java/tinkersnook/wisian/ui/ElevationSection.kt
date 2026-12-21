package tinkersnook.wisian.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tinkersnook.wisian.DemStore
import tinkersnook.wisian.MapEntry
import tinkersnook.wisian.MapStore
import tinkersnook.wisian.NavRuntime

private const val TILE_GUESS_BYTES = 2_500_000L

/** What a map's elevation tiles amount to on this phone: whether it is complete, its size and newest date, or the tiles still to fetch. */
data class ElevationInfo(val has: Boolean, val bytes: Long, val modifiedMs: Long, val missing: Int)

fun elevationInfo(m: MapEntry): ElevationInfo {
    val area = MapStore.boundsOf(m) ?: return ElevationInfo(false, 0L, 0L, 0)
    val tiles = DemStore.tilesFor(area)
    val dir = DemStore.dir()
    val files = tiles.mapNotNull { (la, lo) ->
        val name = tinkersnook.wisian.Dem.tileName(la, lo)
        dir.listFiles { f -> f.name.substringBefore(".hgt") == name }?.firstOrNull()
    }
    return ElevationInfo(
        has = DemStore.coverage(area) == 2,
        bytes = files.sumOf { it.length() },
        modifiedMs = files.maxOfOrNull { it.lastModified() } ?: 0L,
        missing = tiles.size - files.size,
    )
}

/** The map whose elevation is downloading now, so its row shows the progress. */
private var downloadingFor by mutableStateOf<String?>(null)

/** The elevation state of every map on this phone, and the map whose delete is being confirmed. */
class ElevationState(val info: Map<String, ElevationInfo>, private val choosing: MutableState<MapEntry?>) {
    var deleting: MapEntry?
        get() = choosing.value
        set(v) { choosing.value = v }
}

@Composable
fun rememberElevation(): ElevationState {
    // Recalculated when a map is added, renamed or replaced, not only when the number of maps changes.
    val mapsKey = MapStore.maps.joinToString("|") { it.name + ":" + it.modifiedMs }
    val info by produceState(emptyMap(), DemStore.tiles, DemStore.version, mapsKey) {
        value = withContext(Dispatchers.Default) { MapStore.maps.associate { it.name to elevationInfo(it) } }
    }
    val choosing = remember { mutableStateOf<MapEntry?>(null) }
    if (DemStore.progress == null) downloadingFor = null
    return ElevationState(info, choosing)
}

/** One map's elevation line inside the Offline Maps card: its size and date, or the download still to do, with Delete, Confirm or Cancel at the right. */
@Composable
fun ElevationLine(m: MapEntry, state: ElevationState) {
    val running = DemStore.progress
    val i = state.info[m.name]
    val has = i?.has == true
    val busy = running != null && downloadingFor == m.name
    Column(Modifier.fillMaxWidth()) {
        // The button sits next to the word it acts on, away from the map's own Options button.
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Elevation")
            TextButton(
                enabled = busy || running == null,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                modifier = Modifier.height(36.dp),
                onClick = {
                    when {
                        busy -> DemStore.cancel()
                        has -> state.deleting = m
                        else -> {
                            val area = MapStore.boundsOf(m)
                            DemStore.message = if (area == null) "That map's area could not be read."
                            else DemStore.download(DemStore.tilesFor(area), NavRuntime.mapsWifiOnly)
                            if (DemStore.progress != null) downloadingFor = m.name
                        }
                    }
                },
            ) { Text(if (busy) "Cancel" else if (has) "Delete" else "Confirm", maxLines = 1) }
        }
        Hint(
            when {
                busy -> "Downloading · $running"
                i == null -> ""
                has -> sizeText(i.bytes) + " · " + dateText(i.modifiedMs)
                else -> "About " + sizeText(maxOf(1, i.missing) * TILE_GUESS_BYTES) + " to download"
            },
        )
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
}

/** The message about the last elevation download, shown once under the maps. */
@Composable
fun ElevationMessage() {
    DemStore.message?.let { Hint(it) }
}

/** The confirmation for deleting a map's elevation data; keeps tiles another map with elevation data also needs. */
@Composable
fun ElevationDialogs(state: ElevationState) {
    val m = state.deleting ?: return
    AlertDialog(
        onDismissRequest = { state.deleting = null },
        title = { Text("Delete elevation for " + m.name.removeSuffix(".map") + "?") },
        text = { Text("Hillshade and contours stop there until you download it again. Data that another map also uses is kept.") },
        dismissButton = {
            TextButton(onClick = {
                val area = MapStore.boundsOf(m)
                if (area != null) {
                    val others = MapStore.maps.filter { it.name != m.name && state.info[it.name]?.has == true }
                        .flatMap { o -> MapStore.boundsOf(o)?.let { DemStore.tilesFor(it) } ?: emptyList() }.toHashSet()
                    DemStore.deleteTiles(DemStore.tilesFor(area).filter { it !in others })
                }
                state.deleting = null
            }) { Text("Delete") }
        },
        confirmButton = { TextButton(onClick = { state.deleting = null }) { Text("Cancel") } },
    )
}
