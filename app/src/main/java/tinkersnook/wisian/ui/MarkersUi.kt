package tinkersnook.wisian.ui

import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.graphics.withTranslation
import tinkersnook.wisian.Destination
import tinkersnook.wisian.Directions
import tinkersnook.wisian.Glyphs
import tinkersnook.wisian.Marker
import tinkersnook.wisian.MarkerArt
import tinkersnook.wisian.Markers
import tinkersnook.wisian.NavRuntime
import tinkersnook.wisian.engine.Router

/** A marker symbol filling [modifier], which should be square. */
@Composable
fun GlyphIcon(key: String, modifier: Modifier, colour: Color, cut: Color = Color.Transparent, filled: Boolean = false) {
    Canvas(modifier) { Glyphs.draw(this, key, this.size.width, colour, cut, filled) }
}

/** A marker as it appears on the map, fitted into [size]. */
@Composable
fun MarkerBadge(shape: String, background: Int, symbol: Int, glyph: String, size: Dp, filled: Boolean = false) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val r = w / (if (shape == "pin") 3.1f else 2.2f)
        drawIntoCanvas { c ->
            val n = c.nativeCanvas
            n.withTranslation(w / 2, if (shape == "pin") w * 0.97f else w / 2) {
                MarkerArt.draw(n, shape, background, symbol, glyph, r, false, filled)
            }
        }
    }
}

/** A row of colour choices ending in a custom colour, which opens the colour picker. */
@Composable
private fun Swatches(title: String, value: Int, onPick: (Int) -> Unit) {
    var custom by remember { mutableStateOf(false) }
    Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (c in Markers.SWATCHES) {
            val on = c == value
            Box(
                Modifier.size(40.dp).clip(CircleShape).background(Color(c))
                    .border(BorderStroke(if (on) 3.dp else 1.dp, if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline), CircleShape)
                    .clickable { onPick(c) },
            )
        }
        val isCustom = value !in Markers.SWATCHES
        Box(
            Modifier.size(40.dp).clip(CircleShape)
                .then(if (isCustom) Modifier.background(Color(value)) else Modifier.background(Brush.sweepGradient(listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red))))
                .border(BorderStroke(if (isCustom) 3.dp else 1.dp, if (isCustom) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline), CircleShape)
                .clickable { custom = true },
            contentAlignment = Alignment.Center,
        ) { if (!isCustom) Text("+", color = Color.White, fontWeight = FontWeight.Bold) }
    }
    if (custom) ColourPickerDialog(title, value, { onPick(it or 0xFF000000.toInt()); custom = false }, { custom = false })
}

/** The sheet for the marker being edited, else the sheet for the selected marker. */
@Composable
fun MarkerSheets() {
    val draft = Markers.draft
    val selected = Markers.find(Markers.selected)
    if (draft != null) MarkerEditSheet(draft)
    else if (selected != null) MarkerInfoSheet(selected)
}

/** Name, distance and notes, with the ways to use the marker: go there, share, edit, delete. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MarkerInfoSheet(m: Marker) {
    val context = LocalContext.current
    var confirmDelete by remember { mutableStateOf(false) }
    val est = NavRuntime.estimate()
    val scale = NavRuntime.touchDp / 48f
    val away = est?.let { distanceText(Router.dist(it.first, it.second, m.lat, m.lon), NavRuntime.imperial) + " away · " } ?: ""
    ModalBottomSheet(onDismissRequest = { Markers.selected = null }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                MarkerBadge(m.shape, m.background, m.colour, m.glyph, (56 * scale).dp, m.filled)
                Column(Modifier.weight(1f)) {
                    Text(m.title(), style = MaterialTheme.typography.titleLarge)
                    Hint(away + "%.5f, %.5f".format(m.lat, m.lon))
                }
            }
            if (m.notes.isNotBlank()) Text(m.notes)
            val h = NavRuntime.touchDp.dp
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { Directions.go(Destination(m.title(), m.lat, m.lon)); Markers.selected = null }, Modifier.weight(1f).height(h)) { Text("Directions", maxLines = 1) }
                OutlinedButton(onClick = {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, Markers.shareText(m)).putExtra(Intent.EXTRA_SUBJECT, m.title())
                    runCatching { context.startActivity(Intent.createChooser(send, "Share marker")) }
                }, Modifier.weight(1f).height(h)) { Text("Share", maxLines = 1) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { Markers.draft = m }, Modifier.weight(1f).height(h)) { Text("Edit", maxLines = 1) }
                OutlinedButton(onClick = { confirmDelete = true }, Modifier.weight(1f).height(h)) { Text("Delete", maxLines = 1) }
            }
        }
    }
    if (confirmDelete) {
        Dialog(onDismissRequest = { confirmDelete = false }) {
            Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text("Delete this marker?", style = MaterialTheme.typography.headlineSmall)
                    Text(m.title())
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { confirmDelete = false; Markers.delete(m.id) }) { Text("Delete") }
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { confirmDelete = false }) { Text("Cancel") }
                    }
                }
            }
        }
    }
}

/** Name, notes, group, shape, colours and symbol, with a preview. Nothing is stored until Save. */
@Composable
private fun MarkerEditSheet(m: Marker) {
    var name by remember(m.id) { mutableStateOf(m.name) }
    var notes by remember(m.id) { mutableStateOf(m.notes) }
    var glyph by remember(m.id) { mutableStateOf(m.glyph) }
    var symbol by remember(m.id) { mutableIntStateOf(m.colour) }
    var background by remember(m.id) { mutableIntStateOf(m.background) }
    var shape by remember(m.id) { mutableStateOf(m.shape) }
    var filled by remember(m.id) { mutableStateOf(m.filled) }
    var group by remember(m.id) { mutableStateOf(m.group) }
    val groups = Markers.groups()
    val isNew = Markers.find(m.id) == null
    // A full-screen dialog rather than a sheet: a swipe or a tap outside cannot close it and throw away what was typed.
    // Back leaves it, back to the map.
    Dialog(
        onDismissRequest = { Markers.draft = null; Markers.selected = null },
        properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = false, usePlatformDefaultWidth = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(if (isNew) "New marker" else "Edit marker", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    MarkerBadge(shape, background, symbol, glyph, 64.dp, filled)
                }
                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
                OutlinedTextField(notes, { notes = it }, Modifier.fillMaxWidth(), label = { Text("Description") }, minLines = 2, maxLines = 5)
                Text("GROUP (OPTIONAL)", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                @Composable
                fun Choice(label: String, on: Boolean, look: Marker?, onClick: () -> Unit) {
                    Row(
                        Modifier.clip(RoundedCornerShape(20.dp))
                            .border(BorderStroke(if (on) 2.dp else 1.dp, if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant), RoundedCornerShape(20.dp))
                            .clickable(onClick = onClick).heightIn(min = NavRuntime.touchDp.dp).padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (look != null) MarkerBadge(look.shape, look.background, look.colour, look.glyph, 28.dp, look.filled)
                        Text(label, maxLines = 1)
                    }
                }
                // None and the new-group name share a row; the groups already made follow.
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Choice("None", group.isBlank(), null) { group = "" }
                    // Typing a new name makes a new group; typing an existing name joins it and takes its look.
                    Box(
                        Modifier.weight(1f).heightIn(min = NavRuntime.touchDp.dp).clip(RoundedCornerShape(20.dp))
                            .border(BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), RoundedCornerShape(20.dp)).padding(horizontal = 14.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        androidx.compose.foundation.text.BasicTextField(
                            group, {
                                group = it
                                Markers.groupLook(it.trim())?.let { l -> glyph = l.glyph; symbol = l.colour; shape = l.shape; background = l.background; filled = l.filled }
                            },
                            Modifier.fillMaxWidth(), singleLine = true,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                            cursorBrush = androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.primary),
                        )
                        if (group.isEmpty()) Text("Group name", color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                }
                if (groups.isNotEmpty()) FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (g in groups) Choice(g, group.trim() == g, Markers.groupLook(g)) {
                        group = g
                        Markers.groupLook(g)?.let { l -> glyph = l.glyph; symbol = l.colour; shape = l.shape; background = l.background; filled = l.filled }
                    }
                }
                if (group.isNotBlank() && Markers.groupLook(group.trim()).let { it != null && it.id != m.id }) Hint("Changing the symbol or colours here changes every marker in " + group.trim() + ".")
                Text("SHAPE", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (sh in MarkerArt.SHAPES) {
                        val on = sh == shape
                        Column(
                            Modifier.weight(1f).clip(RoundedCornerShape(9.dp))
                                .border(BorderStroke(if (on) 2.dp else 1.dp, if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant), RoundedCornerShape(9.dp))
                                .clickable { shape = sh }.padding(vertical = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            MarkerBadge(sh, background, symbol, glyph, 44.dp, filled)
                            Text(MarkerArt.SHAPE_NAMES.getValue(sh), style = MaterialTheme.typography.labelSmall, maxLines = 1)
                        }
                    }
                }
                Text("SYMBOL STYLE", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).border(BorderStroke(1.dp, MaterialTheme.colorScheme.outline), RoundedCornerShape(12.dp))) {
                    for ((label, value) in listOf("Outline" to false, "Filled" to true)) {
                        Box(
                            Modifier.weight(1f).height(NavRuntime.touchDp.dp)
                                .background(if (filled == value) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                                .clickable { filled = value },
                            contentAlignment = Alignment.Center,
                        ) { Text(label, color = if (filled == value) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
                Swatches("SYMBOL COLOUR", symbol) { symbol = it }
                if (shape != "none") Swatches("BACKGROUND COLOUR", background) { background = it }
                Text("SYMBOL", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val columns = if (NavRuntime.touchDp >= 64) 6 else 8
                // Each choice is drawn on the badge colour; with no badge it has no backing at all, only the screen's own colour behind it.
                val surface = MaterialTheme.colorScheme.surface
                val backing = if (shape != "none") Color(background) else Color.Transparent
                val cut = if (shape != "none") Color(background) else surface
                for ((group, keys) in Glyphs.groups) {
                    Text(group, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    for (row in keys.chunked(columns)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            for (k in row) {
                                val on = k == glyph
                                Box(
                                    Modifier.weight(1f).heightIn(max = 64.dp).aspectRatio(1f).clip(RoundedCornerShape(9.dp)).background(backing)
                                        .border(BorderStroke(if (on) 3.dp else 1.dp, if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant), RoundedCornerShape(9.dp))
                                        .clickable { glyph = k },
                                    contentAlignment = Alignment.Center,
                                ) { GlyphIcon(k, Modifier.fillMaxSize(0.72f), Color(symbol), cut, filled) }
                            }
                            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
                val h = NavRuntime.touchDp.dp
                Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        Markers.commit(m.copy(name = name.trim(), notes = notes.trim(), glyph = glyph, colour = symbol, shape = shape, background = background, filled = filled, group = group.trim()))
                        Markers.draft = null
                    }, Modifier.weight(1f).height(h)) { Text("Save", maxLines = 1) }
                    OutlinedButton(onClick = { Markers.draft = null }, Modifier.weight(1f).height(h)) { Text("Cancel", maxLines = 1) }
                }
            }
        }
    }
}
