package tinkersnook.wisian.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import tinkersnook.wisian.NavRuntime
import tinkersnook.wisian.RouteRecorder
import tinkersnook.wisian.NavService

/** Starts recording the route travelled, or ends the recording. Needs a position, which is explained when there is none. */
fun toggleRecording() {
    if (RouteRecorder.recording) { RouteRecorder.stop(); return }
    if (NavRuntime.estimate() == null || NavService.instance == null) {
        NavRuntime.message = "Recording needs your position. Turn location on, or set your position, then try again."
        return
    }
    if (!RouteRecorder.start()) NavRuntime.message = "The route could not be recorded. The phone may be out of space."
}

/** Resumes a recorded route and goes to the map. */
fun resumeRecording(file: java.io.File) {
    if (RouteRecorder.recording) RouteRecorder.stop()
    if (NavRuntime.estimate() == null || NavService.instance == null) {
        NavRuntime.message = "Recording needs your position. Turn location on, or set your position, then try again."
        return
    }
    if (RouteRecorder.start(file)) { NavRuntime.goToTab = 0; NavRuntime.routeScreen = null; NavRuntime.layersOpen = false }
    else NavRuntime.message = "That route could not be resumed."
}

/** The colour of a recording: the palette's dead-reckoning orange, readable on the current background. */
@Composable
fun recordColour(): Color {
    val bg = MaterialTheme.colorScheme.background
    return Palettes.colors(NavRuntime.palette, bg.luminance() < 0.5f).deadReckoning
}

/** The button right of Layers: a ring and dot in the accent colour like the other buttons; while recording the centre is a solid orange circle. Tapping it starts or ends the recording. */
@Composable
fun RecordButton(recordingColour: Color, idleColour: Color, size: androidx.compose.ui.unit.Dp, fill: Color, border: Color) {
    val on = RouteRecorder.recording
    Box(
        Modifier.size(size).clip(RoundedCornerShape(12.dp)).background(fill)
            .border(BorderStroke(1.dp, border), RoundedCornerShape(12.dp))
            .clickable { toggleRecording() }
            .semantics { contentDescription = if (on) "Recording the route. Tap to stop" else "Record the route" },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(26.dp)) {
            val w = this.size.width
            val c = Offset(w / 2, w / 2)
            drawCircle(idleColour, w * 0.36f, c, style = Stroke(width = w * 0.09f))
            if (on) drawCircle(recordingColour, w * 0.25f, c) else drawCircle(idleColour, w * 0.15f, c)
        }
    }
}

private fun minutesText(minutes: Int): String = when {
    minutes < 1 -> "Under a minute"
    minutes < 90 -> "$minutes min"
    else -> "${minutes / 60} h ${minutes % 60} min"
}

/** On the map while recording, like the directions card: the distance so far and how long. The route is written to Routes as it goes. */
@Composable
fun RecordingCard(modifier: Modifier = Modifier) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(1000); now = System.currentTimeMillis() } }
    val (number, unit) = distanceParts(RouteRecorder.distanceM, NavRuntime.imperial)
    val minutes = ((now - RouteRecorder.startedMs) / 60_000L).toInt().coerceAtLeast(0)
    Column(
        modifier.background(MaterialTheme.colorScheme.background.copy(alpha = 0.7f), RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Recording route", Modifier.weight(1f))
            Column(Modifier.padding(start = 10.dp), horizontalAlignment = Alignment.End) {
                Text(number, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, softWrap = false, style = MaterialTheme.typography.titleMedium)
                Text(unit, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Hint(minutesText(minutes) + (if (minutes >= 1) " so far. " else ". ") + "Saved to Routes as you go. Tap the button to stop.")
    }
}

/** After a recording ends: the route's name to change if wanted, and Keep (Update for a resumed route) or Discard. The route is already saved, so nothing is lost by leaving it. */
@Composable
fun RecordFinishCard(actions: AppActions, modifier: Modifier = Modifier) {
    val fin = RouteRecorder.finishing ?: return
    var name by remember(fin) { mutableStateOf(fin.file.nameWithoutExtension) }
    var taken by remember(fin) { mutableStateOf(false) }
    val touch = NavRuntime.touchDp.dp
    Column(
        modifier.background(MaterialTheme.colorScheme.background.copy(alpha = 0.92f), RoundedCornerShape(12.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedTextField(name, { name = it; taken = false }, singleLine = true, modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Route name" })
        if (taken) Hint("That name is already used.")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { if (name.isBlank() || actions.renameRoute(fin.file, name.trim())) RouteRecorder.keep() else taken = true },
                Modifier.weight(1f).height(touch),
            ) { Text(if (fin.resumed) "Update" else "Keep", maxLines = 1) }
            OutlinedButton(onClick = { RouteRecorder.discard { actions.deleteRoute(it) } }, Modifier.weight(1f).height(touch)) { Text("Discard", maxLines = 1) }
        }
    }
}
