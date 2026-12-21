package tinkersnook.wisian.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import tinkersnook.wisian.BusUpdate
import tinkersnook.wisian.MapStore

/** The bus data in the Maps list, once for all maps (it is used whichever map is open): its size and date, with buttons to get, update or delete it. */
@Composable
fun BusesLine() {
    val tick = BusUpdate.changed
    val first = MapStore.maps.firstOrNull() ?: return
    val dir = first.file.parentFile ?: return
    val summary = remember(tick, MapStore.maps.size) { BusUpdate.busSummary(dir, ::sizeText, ::dateText) }
    val has = summary.isNotEmpty()
    val working = BusUpdate.busy.isNotEmpty()
    val mine = BusUpdate.messageKind == "bus" || BusUpdate.messageKind == "both"
    var confirm by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Buses")
            TextButton(
                enabled = !working,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                modifier = Modifier.height(36.dp),
                onClick = { BusUpdate.update(MapStore.maps.toList(), buses = true, trains = false) },
            ) { Text(if (has) "Update" else "Get", maxLines = 1) }
            if (has) TextButton(
                enabled = !working,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                modifier = Modifier.height(36.dp),
                onClick = { confirm = true },
            ) { Text("Delete", maxLines = 1) }
        }
        Hint(
            (if (has) summary else "Not on this phone") +
                (if (working && mine) "\n" + BusUpdate.busy else "") + (if (!working && mine && BusUpdate.message.isNotEmpty()) "\n" + BusUpdate.message else ""),
        )
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Delete bus data?") },
        text = { Text("Bus journeys will not work until it is fetched again. Your maps are not affected.") },
        dismissButton = { TextButton(onClick = { BusUpdate.deleteBuses(dir); confirm = false }) { Text("Delete") } },
        confirmButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
    )
}

/** The national train data (railway, stations and timetable) in the Maps list: its size and date, with buttons to get, update or delete it. */
@Composable
fun TrainsLine() {
    val tick = BusUpdate.changed
    val first = MapStore.maps.firstOrNull() ?: return
    val dir = first.file.parentFile ?: return
    val has = remember(tick, MapStore.maps.size) { BusUpdate.hasTrains(dir) }
    val working = BusUpdate.busy.isNotEmpty()
    val mine = BusUpdate.messageKind == "train" || BusUpdate.messageKind == "both"
    var confirm by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Trains")
            TextButton(
                enabled = !working,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                modifier = Modifier.height(36.dp),
                onClick = { BusUpdate.update(listOf(first), buses = false, trains = true) },
            ) { Text(if (has) "Update" else "Get", maxLines = 1) }
            if (has) TextButton(
                enabled = !working,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                modifier = Modifier.height(36.dp),
                onClick = { confirm = true },
            ) { Text("Delete", maxLines = 1) }
        }
        Hint(
            (if (has) BusUpdate.trainsSummary(dir, ::sizeText, ::dateText) else "Not on this phone") +
                (if (working && mine) "\n" + BusUpdate.busy else "") + (if (!working && mine && BusUpdate.message.isNotEmpty()) "\n" + BusUpdate.message else ""),
        )
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Delete train data?") },
        text = { Text("Train journeys will not work until it is fetched again. Your maps are not affected.") },
        dismissButton = { TextButton(onClick = { BusUpdate.deleteTrains(dir); confirm = false }) { Text("Delete") } },
        confirmButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
    )
}
