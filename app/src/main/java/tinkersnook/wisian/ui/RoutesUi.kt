package tinkersnook.wisian.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import tinkersnook.wisian.NavRuntime
import tinkersnook.wisian.RouteRecorder
import tinkersnook.wisian.RouteBook
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** The saved routes: full screen over the map, opened from the Layers panel or by tapping a route on the map. */
@Composable
fun RouteScreen(actions: AppActions) {
    val open = NavRuntime.routeScreen ?: return
    LaunchedEffect(Unit) { RouteBook.load() }
    Dialog(onDismissRequest = { NavRuntime.routeScreen = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) { RouteList(actions, open) }
    }
}

private sealed class Ask {
    class RenameRoute(val file: File) : Ask()
    class RenameGroup(val group: String) : Ask()
    class PickGroup(val file: File) : Ask()
    class GroupCard(val file: File) : Ask()
    class DeleteRoute(val file: File) : Ask()
    class DeleteGroup(val group: String) : Ask()
}

/** Centres the map on a route and closes the route screen and the Layers sheet. */
private fun showRoute(file: File) {
    val points = Routes.parse(runCatching { file.readText() }.getOrDefault(""))
    if (points.isEmpty()) return
    NavRuntime.showPlace((points.minOf { it.first } + points.maxOf { it.first }) / 2, (points.minOf { it.second } + points.maxOf { it.second }) / 2)
    NavRuntime.routeScreen = null
    NavRuntime.layersOpen = false
}

@Composable
private fun RouteList(actions: AppActions, open: String) {
    val tick = NavRuntime.routesTick
    val book = RouteBook.tick
    val files = remember(tick) { actions.routeFiles().sortedBy { it.name.lowercase() } }
    val lengths by produceState(emptyMap(), files) {
        value = withContext(Dispatchers.IO) { files.mapNotNull { f -> Routes.info(f)?.let { f.name to it.lengthM } }.toMap() }
    }
    var expanded by remember { mutableStateOf(open) }
    var openGroup by remember { mutableStateOf(RouteBook.groupOf(open).takeIf { it.isNotEmpty() }) }
    var ask by remember { mutableStateOf<Ask?>(null) }
    val hidden = NavRuntime.hiddenRoutes

    fun setShown(names: List<String>, on: Boolean) {
        NavRuntime.hiddenRoutes = if (on) hidden - names.toSet() else hidden + names
        actions.saveSettings()
    }

    val byGroup = files.groupBy { RouteBook.groupOf(it.name) }
    val groupNames = remember(book) { RouteBook.groupNames() }
    LaunchedEffect(groupNames) { if (openGroup != null && openGroup !in groupNames) openGroup = null }
    val touch = NavRuntime.touchDp.dp
    val group = openGroup

    Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (group == null) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Routes", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = { NavRuntime.routeScreen = null }) { Text("Close") }
            }
            Hint("Press and hold a name to rename it.")
        } else {
            val members = byGroup[group].orEmpty()
            val look = RouteBook.groupLook(group) ?: RouteBook.Look(RouteBook.defaultColour(group), 1)
            Row(Modifier.fillMaxWidth().heightIn(min = touch), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("‹", Modifier.clickable { openGroup = null }.padding(horizontal = 8.dp), style = MaterialTheme.typography.titleLarge)
                Text(group, Modifier.weight(1f).combinedClickable(onClick = {}, onLongClick = { ask = Ask.RenameGroup(group) }), style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                StyleSwatch("Routes in $group", look.colour, RouteBook.defaultColour(group), look.width, 4f) { c, t -> RouteBook.groupLook(group)?.let { RouteBook.setGroupLook(group, it.copy(colour = c, width = t)) } }
                Switch(checked = members.any { it.name !in hidden }, onCheckedChange = { setShown(members.map { m -> m.name }, it) }, enabled = members.isNotEmpty())
            }
            Hint("Press and hold the title to rename the group. Colour and thickness apply to every route in it.")
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (group == null) {
                if (files.isEmpty()) Hint("No saved routes. Import GPX below, or pick a log under Logs and press Save As Route.")
                if (groupNames.isNotEmpty()) SectionLabel("GROUPS")
                for (g in groupNames) {
                    val members = byGroup[g].orEmpty()
                    val look = RouteBook.groupLook(g) ?: RouteBook.Look(RouteBook.defaultColour(g), 1)
                    Row(Modifier.fillMaxWidth().heightIn(min = touch), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(1f).combinedClickable(onClick = { openGroup = g }, onLongClick = { ask = Ask.RenameGroup(g) })) {
                            Text(g, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                            Hint(members.size.toString() + (if (members.size == 1) " route" else " routes"))
                        }
                        Text("›", Modifier.clickable { openGroup = g }.padding(horizontal = 6.dp), style = MaterialTheme.typography.titleLarge)
                        StyleSwatch("Routes in $g", look.colour, RouteBook.defaultColour(g), look.width, 4f) { c, t -> RouteBook.groupLook(g)?.let { RouteBook.setGroupLook(g, it.copy(colour = c, width = t)) } }
                        Switch(checked = members.any { it.name !in hidden }, onCheckedChange = { setShown(members.map { m -> m.name }, it) }, enabled = members.isNotEmpty())
                    }
                }
                val single = byGroup[""].orEmpty()
                if (single.isNotEmpty()) { if (groupNames.isNotEmpty()) SectionDivider(); SectionLabel("ROUTES") }
                for (f in single) RouteRow(f, lengths[f.name], "", expanded == f.name, hidden, actions,
                    onToggle = { expanded = if (expanded == f.name) "" else f.name }, onShown = { setShown(listOf(f.name), it) }, onAsk = { ask = it })
            } else {
                val members = byGroup[group].orEmpty()
                if (members.isEmpty()) Hint("No routes in this group. Add one with Group: Add on a route.")
                for (f in members) RouteRow(f, lengths[f.name], group, expanded == f.name, hidden, actions,
                    onToggle = { expanded = if (expanded == f.name) "" else f.name }, onShown = { setShown(listOf(f.name), it) }, onAsk = { ask = it })
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (group == null) {
                OutlinedButton(onClick = { actions.importRoute() }, Modifier.weight(1f).height(touch)) { Text("Import GPX", maxLines = 1) }
                OutlinedButton(onClick = { actions.exportRoutes(files) }, Modifier.weight(1f).height(touch), enabled = files.isNotEmpty()) { Text("Export GPX", maxLines = 1) }
            } else {
                OutlinedButton(onClick = { actions.exportRoutes(byGroup[group].orEmpty()) }, Modifier.weight(1f).height(touch), enabled = byGroup[group].orEmpty().isNotEmpty()) { Text("Export GPX", maxLines = 1) }
                OutlinedButton(onClick = { ask = Ask.DeleteGroup(group) }, Modifier.weight(1f).height(touch)) { Text("Delete group", maxLines = 1) }
            }
        }
    }

    when (val a = ask) {
        null -> {}
        is Ask.RenameRoute -> NameDialog("Rename route", a.file.nameWithoutExtension, { actions.renameRoute(a.file, it).also { ok -> if (ok && expanded == a.file.name) expanded = Routes.fileName(it) + ".gpx" } }) { ask = null }
        is Ask.RenameGroup -> NameDialog("Rename group", a.group, { new ->
            RouteBook.renameGroup(a.group, new).also { ok -> if (ok && openGroup == a.group) openGroup = new.trim() }
        }) { ask = null }
        is Ask.GroupCard -> GroupCard(a.file, onSelect = { ask = Ask.PickGroup(a.file) }) { ask = null }
        is Ask.PickGroup -> AlertDialog(
            onDismissRequest = { ask = null },
            title = { Text("Choose a group") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (groupNames.isEmpty()) Text("There are no groups yet. Type a name and press New.")
                    for (g in groupNames) OutlinedButton(onClick = { RouteBook.assign(a.file.name, g); ask = null }, Modifier.fillMaxWidth()) { Text(g, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            },
            confirmButton = { TextButton(onClick = { ask = null }) { Text("Cancel") } },
        )
        is Ask.DeleteRoute -> {
            val g = RouteBook.groupOf(a.file.name)
            val last = g.isNotEmpty() && byGroup[g].orEmpty().size <= 1
            fun delete(withGroup: Boolean) {
                actions.deleteRoute(a.file)
                if (withGroup) RouteBook.removeGroup(g)
                if (expanded == a.file.name) expanded = ""
                ask = null
            }
            AlertDialog(
                onDismissRequest = { ask = null },
                title = { Text("Delete route?") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("\"" + a.file.nameWithoutExtension + "\" will be deleted from this phone." + if (last) " It is the last route in \"$g\"." else "")
                        if (last) {
                            OutlinedButton(onClick = { delete(true) }, Modifier.fillMaxWidth()) { Text("Delete route and group") }
                            OutlinedButton(onClick = { delete(false) }, Modifier.fillMaxWidth()) { Text("Delete route, keep group") }
                        } else {
                            OutlinedButton(onClick = { delete(false) }, Modifier.fillMaxWidth()) { Text("Delete") }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { ask = null }) { Text("Cancel") } },
            )
        }
        is Ask.DeleteGroup -> {
            val members = byGroup[a.group].orEmpty()
            AlertDialog(
                onDismissRequest = { ask = null },
                title = { Text("Delete \"" + a.group + "\"?") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(if (members.isEmpty()) "The group is empty." else "It has " + members.size + (if (members.size == 1) " route." else " routes."))
                        OutlinedButton(onClick = { RouteBook.removeGroup(a.group); ask = null }, Modifier.fillMaxWidth()) {
                            Text(if (members.isEmpty()) "Delete group" else "Delete group, keep routes")
                        }
                        if (members.isNotEmpty()) OutlinedButton(onClick = {
                            for (f in members) actions.deleteRoute(f)
                            RouteBook.removeGroup(a.group); ask = null
                        }, Modifier.fillMaxWidth()) { Text("Delete group and routes") }
                    }
                },
                confirmButton = { TextButton(onClick = { ask = null }) { Text("Cancel") } },
            )
        }
    }
}

/** A rule with space around it, between two sections. */
@Composable
internal fun SectionDivider() {
    Box(Modifier.fillMaxWidth().padding(vertical = 10.dp).height(1.dp).background(MaterialTheme.colorScheme.outlineVariant))
}

@Composable
internal fun SectionLabel(text: String) {
    Text(text, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/**
 * One route: name and length, Show (centre the map on it), its swatch when ungrouped, and a switch.
 * [group] is its group, empty when it has none. When [expanded] it also offers group, share, delete, review and, for a recorded route, resume.
 */
@Composable
private fun RouteRow(
    file: File, lengthM: Double?, group: String, expanded: Boolean, hidden: Set<String>, actions: AppActions,
    onToggle: () -> Unit, onShown: (Boolean) -> Unit, onAsk: (Ask) -> Unit,
) {
    val name = file.name
    // Reading the book's change count here makes the row redraw when its style or group changes.
    val look = RouteBook.tick.let { RouteBook.look(name) }
    val touch = NavRuntime.touchDp.dp
    val inGroup = group.isNotEmpty()
    Column(
        Modifier.fillMaxWidth()
            .then(if (expanded) Modifier.border(BorderStroke(1.dp, MaterialTheme.colorScheme.primary), RoundedCornerShape(12.dp)).padding(8.dp) else Modifier),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(Modifier.fillMaxWidth().heightIn(min = touch), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                Text(
                    file.nameWithoutExtension, Modifier.combinedClickable(onClick = onToggle, onLongClick = { onAsk(Ask.RenameRoute(file)) }),
                    maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,   // name and length together are no taller than the Show button
                )
                lengthM?.let { Hint(distanceText(it, NavRuntime.imperial)) }
            }
            OutlinedButton(onClick = { showRoute(file) }, Modifier.height(36.dp), contentPadding = PaddingValues(horizontal = 10.dp)) { Text("Show", maxLines = 1) }
            if (!inGroup) StyleSwatch(file.nameWithoutExtension, look.colour, RouteBook.defaultColour(name), look.width, 4f) { c, t -> RouteBook.setLook(name, RouteBook.look(name).copy(colour = c, width = t)) }
            Switch(checked = name !in hidden, onCheckedChange = onShown)
        }
        if (expanded) {
            // Group on the left, Share and Delete on the right.
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { onAsk(Ask.GroupCard(file)) }, Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text(if (inGroup) "Group: $group" else "Group: Add", Modifier.fillMaxWidth(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                IconBox(onClick = { actions.shareRoute(file) }, description = "Share ${file.nameWithoutExtension}") { ShareIcon(MaterialTheme.colorScheme.onSurface) }
                IconBox(onClick = { onAsk(Ask.DeleteRoute(file)) }, description = "Delete ${file.nameWithoutExtension}") { BinIcon(MaterialTheme.colorScheme.error) }
            }
            // What can be done with the route: a recorded one can also carry on recording. Review closes this screen and plays it in Logs.
            val recorded = remember(file, RouteRecorder.recording, NavRuntime.routesTick) { RouteRecorder.isRecorded(file) }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f).height(1.dp).background(MaterialTheme.colorScheme.outlineVariant))
                Text(if (recorded) "Recording" else "Route", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                Box(Modifier.weight(1f).height(1.dp).background(MaterialTheme.colorScheme.outlineVariant))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (recorded) OutlinedButton(
                    onClick = { resumeRecording(file) }, Modifier.weight(1f).height(40.dp), enabled = !RouteRecorder.recording,
                    colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(contentColor = recordColour()),
                ) { Text("Resume", maxLines = 1) }
                OutlinedButton(
                    onClick = { NavRuntime.reviewRoute = file.name; NavRuntime.goToTab = 2; NavRuntime.routeScreen = null; NavRuntime.layersOpen = false },
                    Modifier.weight(1f).height(40.dp),
                ) { Text("Review", maxLines = 1) }
            }
        }
    }
}

@Composable
internal fun IconBox(onClick: () -> Unit, description: String, content: @Composable () -> Unit) {
    Box(
        Modifier.size(NavRuntime.touchDp.dp).clickable(onClick = onClick).semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) { content() }
}

/** The usual three linked dots of a share button, drawn in code. */
@Composable
private fun ShareIcon(colour: Color) {
    Canvas(Modifier.size(24.dp)) {
        val w = size.width
        val a = Offset(w * 0.28f, w * 0.5f); val b = Offset(w * 0.72f, w * 0.26f); val c = Offset(w * 0.72f, w * 0.74f)
        val line = w * 0.07f
        drawLine(colour, a, b, line, StrokeCap.Round)
        drawLine(colour, a, c, line, StrokeCap.Round)
        for (p in listOf(a, b, c)) drawCircle(colour, w * 0.13f, p)
    }
}

/** Asks for a name; [onSave] returns false when it is not acceptable, which keeps the dialog open. */
@Composable
internal fun NameDialog(title: String, initial: String, onSave: (String) -> Boolean, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(initial) }
    var taken by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(text, { text = it; taken = false }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (taken) Hint("That name is already used.")
            }
        },
        // Material puts the dismiss button left of the confirm button, so the two are swapped to keep the accepting action on the left.
        dismissButton = { TextButton(onClick = { if (onSave(text)) onDismiss() else taken = true }) { Text("Save") } },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** A route's group: type a name and press New for a new group, Save to rename its group, Select to pick another, None to take it out. */
@Composable
private fun GroupCard(file: File, onSelect: () -> Unit, onDismiss: () -> Unit) {
    val old = RouteBook.groupOf(file.name)
    var text by remember { mutableStateOf(old) }
    var taken by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Group") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(text, { text = it; taken = false }, singleLine = true, modifier = Modifier.fillMaxWidth(), label = { Text("Group name") })
                if (taken) Hint("That name is already used.")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { RouteBook.assign(file.name, ""); onDismiss() }, Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 6.dp)) { Text("None", maxLines = 1) }
                    OutlinedButton(onClick = {
                        val name = text.trim()
                        if (name.isNotEmpty() && name !in RouteBook.groupNames()) { RouteBook.assign(file.name, name); onDismiss() } else taken = true
                    }, Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 6.dp)) { Text("New", maxLines = 1) }
                    OutlinedButton(onClick = onSelect, Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 6.dp)) { Text("Select", maxLines = 1) }
                }
            }
        },
        // Material puts the dismiss button left of the confirm button, so the two are swapped to keep the accepting action on the left.
        dismissButton = {
            TextButton(onClick = {
                val name = text.trim()
                val ok = when {
                    name.isEmpty() || name == old -> true
                    old.isNotEmpty() -> RouteBook.renameGroup(old, name)
                    name in RouteBook.groupNames() -> false
                    else -> { RouteBook.assign(file.name, name); true }
                }
                if (ok) onDismiss() else taken = true
            }) { Text("Save") }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
