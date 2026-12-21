package tinkersnook.wisian.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import tinkersnook.wisian.Marker
import tinkersnook.wisian.Markers
import tinkersnook.wisian.NavRuntime

/** The saved markers: full screen over the map, opened from the Layers panel. */
@Composable
fun MarkerScreen(actions: AppActions) {
    if (!NavRuntime.markerScreen) return
    Dialog(onDismissRequest = { NavRuntime.markerScreen = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) { MarkerList(actions) }
    }
}

private sealed class MarkerAsk {
    class RenameMarker(val marker: Marker) : MarkerAsk()
    class RenameGroup(val group: String) : MarkerAsk()
    class DeleteMarker(val marker: Marker) : MarkerAsk()
    class DeleteGroup(val group: String) : MarkerAsk()
}

@Composable
private fun MarkerList(actions: AppActions) {
    val markers = Markers.list.toList()
    val hidden = Markers.hidden
    var expanded by remember { mutableLongStateOf(-1L) }
    var openGroup by remember { mutableStateOf<String?>(null) }
    var ask by remember { mutableStateOf<MarkerAsk?>(null) }
    val byGroup = markers.groupBy { it.group }
    val groups = Markers.groups()
    LaunchedEffect(groups) { if (openGroup != null && openGroup !in groups) openGroup = null }
    val touch = NavRuntime.touchDp.dp
    val group = openGroup

    Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (group == null) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Markers", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = { NavRuntime.markerScreen = false }) { Text("Close") }
            }
            Hint("Press and hold a name to rename it.")
        } else {
            val members = byGroup[group].orEmpty()
            Row(Modifier.fillMaxWidth().heightIn(min = touch), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("‹", Modifier.clickable { openGroup = null }.padding(horizontal = 8.dp), style = MaterialTheme.typography.titleLarge)
                Text(group, Modifier.weight(1f).combinedClickable(onClick = {}, onLongClick = { ask = MarkerAsk.RenameGroup(group) }), style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Switch(checked = members.any { it.id !in hidden }, onCheckedChange = { Markers.setShown(members.map { m -> m.id }, it) }, enabled = members.isNotEmpty())
            }
            Hint("Press and hold the title to rename the group. Symbol and colours are shared by every marker in it; change them by editing any marker.")
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (group == null) {
                if (markers.isEmpty()) Hint("No markers. Import GPX below.")
                if (groups.isNotEmpty()) SectionLabel("GROUPS")
                for (g in groups) {
                    val members = byGroup[g].orEmpty()
                    val look = members.first()
                    Row(Modifier.fillMaxWidth().heightIn(min = touch), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MarkerBadge(look.shape, look.background, look.colour, look.glyph, 28.dp, look.filled)
                        Column(Modifier.weight(1f).combinedClickable(onClick = { openGroup = g }, onLongClick = { ask = MarkerAsk.RenameGroup(g) })) {
                            Text(g, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                            Hint(members.size.toString() + (if (members.size == 1) " marker" else " markers"))
                        }
                        Text("›", Modifier.clickable { openGroup = g }.padding(horizontal = 6.dp), style = MaterialTheme.typography.titleLarge)
                        Switch(checked = members.any { it.id !in hidden }, onCheckedChange = { Markers.setShown(members.map { m -> m.id }, it) })
                    }
                }
                val single = byGroup[""].orEmpty().sortedBy { it.title().lowercase() }
                if (single.isNotEmpty()) { if (groups.isNotEmpty()) SectionDivider(); SectionLabel("MARKERS") }
                for (m in single) MarkerRow(m, expanded == m.id, m.id !in hidden, onToggle = { expanded = if (expanded == m.id) -1L else m.id }, onAsk = { ask = it })
            } else {
                val members = byGroup[group].orEmpty().sortedBy { it.title().lowercase() }
                if (members.isEmpty()) Hint("No markers in this group.")
                for (m in members) MarkerRow(m, expanded == m.id, m.id !in hidden, onToggle = { expanded = if (expanded == m.id) -1L else m.id }, onAsk = { ask = it })
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (group == null) {
                OutlinedButton(onClick = { actions.importMarkers() }, Modifier.weight(1f).height(touch)) { Text("Import GPX", maxLines = 1) }
                OutlinedButton(onClick = { actions.exportMarkers(markers) }, Modifier.weight(1f).height(touch), enabled = markers.isNotEmpty()) { Text("Export GPX", maxLines = 1) }
            } else {
                OutlinedButton(onClick = { actions.exportMarkers(byGroup[group].orEmpty()) }, Modifier.weight(1f).height(touch), enabled = byGroup[group].orEmpty().isNotEmpty()) { Text("Export GPX", maxLines = 1) }
                OutlinedButton(onClick = { ask = MarkerAsk.DeleteGroup(group) }, Modifier.weight(1f).height(touch)) { Text("Delete group", maxLines = 1) }
            }
        }
    }

    when (val a = ask) {
        null -> {}
        is MarkerAsk.RenameMarker -> NameDialog("Rename marker", a.marker.name, { new -> new.isNotBlank().also { ok -> if (ok) Markers.commit(a.marker.copy(name = new.trim())) } }) { ask = null }
        is MarkerAsk.RenameGroup -> NameDialog("Rename group", a.group, { new ->
            Markers.renameGroup(a.group, new).also { ok -> if (ok && openGroup == a.group) openGroup = new.trim() }
        }) { ask = null }
        is MarkerAsk.DeleteMarker -> AlertDialog(
            onDismissRequest = { ask = null },
            title = { Text("Delete marker?") },
            text = { Text("\"" + a.marker.title() + "\" will be deleted from this phone.") },
            dismissButton = { TextButton(onClick = { Markers.delete(a.marker.id); ask = null }) { Text("Delete") } },
            confirmButton = { TextButton(onClick = { ask = null }) { Text("Cancel") } },
        )
        is MarkerAsk.DeleteGroup -> {
            val count = byGroup[a.group].orEmpty().size
            AlertDialog(
                onDismissRequest = { ask = null },
                title = { Text("Delete \"" + a.group + "\"?") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(if (count == 0) "The group is empty." else "It has " + count + (if (count == 1) " marker." else " markers."))
                        OutlinedButton(onClick = { Markers.removeGroup(a.group, false); ask = null }, Modifier.fillMaxWidth()) { Text(if (count == 0) "Delete group" else "Delete group, keep markers") }
                        if (count > 0) OutlinedButton(onClick = { Markers.removeGroup(a.group, true); ask = null }, Modifier.fillMaxWidth()) { Text("Delete group and markers") }
                    }
                },
                confirmButton = { TextButton(onClick = { ask = null }) { Text("Cancel") } },
            )
        }
    }
}

/** One marker: its badge and name, Show (centre the map on it and close Layers), a switch; when [expanded] also Edit on the left and delete on the right. */
@Composable
private fun MarkerRow(m: Marker, expanded: Boolean, shown: Boolean, onToggle: () -> Unit, onAsk: (MarkerAsk) -> Unit) {
    val touch = NavRuntime.touchDp.dp
    Column(
        Modifier.fillMaxWidth()
            .then(if (expanded) Modifier.border(BorderStroke(1.dp, MaterialTheme.colorScheme.primary), RoundedCornerShape(12.dp)).padding(8.dp) else Modifier),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(Modifier.fillMaxWidth().heightIn(min = touch), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (m.group.isEmpty()) MarkerBadge(m.shape, m.background, m.colour, m.glyph, 28.dp, m.filled)
            Text(m.title(), Modifier.weight(1f).combinedClickable(onClick = onToggle, onLongClick = { onAsk(MarkerAsk.RenameMarker(m)) }), maxLines = 1, overflow = TextOverflow.Ellipsis)
            OutlinedButton(onClick = { NavRuntime.showPlace(m.lat, m.lon); NavRuntime.markerScreen = false; NavRuntime.layersOpen = false }, Modifier.height(36.dp), contentPadding = PaddingValues(horizontal = 10.dp)) { Text("Show", maxLines = 1) }
            Switch(checked = shown, onCheckedChange = { Markers.setShown(listOf(m.id), it) })
        }
        if (expanded) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = { Markers.draft = m }, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("Edit", maxLines = 1) }
                IconBox(onClick = { onAsk(MarkerAsk.DeleteMarker(m)) }, description = "Delete ${m.title()}") { BinIcon(MaterialTheme.colorScheme.error) }
            }
        }
    }
}
