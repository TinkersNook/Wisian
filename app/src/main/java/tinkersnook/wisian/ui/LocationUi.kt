package tinkersnook.wisian.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import tinkersnook.wisian.Destination
import tinkersnook.wisian.Directions
import tinkersnook.wisian.Identity
import tinkersnook.wisian.LocationShare
import tinkersnook.wisian.Markers
import tinkersnook.wisian.NavRuntime
import tinkersnook.wisian.engine.Router

/** The sheets for sending the person's position and for a position that arrived. */
@Composable
fun LocationSheets() {
    LaunchedEffect(Unit) { Identity.load() }
    if (NavRuntime.sendSheet) SendPositionSheet()
    if (NavRuntime.emergencySheet) EmergencySheet()
    EmergencyFlash()
    NavRuntime.incoming?.let { ReceivedPositionSheet(it) }
    NavRuntime.hello?.let { HelloDialog(it) }
}

/** An introduction from someone: accepting remembers their name and key, and can send this phone's back. */
@Composable
private fun HelloDialog(h: LocationShare.Hello) {
    val context = LocalContext.current
    val name = h.name.ifBlank { "Someone" }
    fun accept() { Identity.remember(h.id, name, h.keyText) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { NavRuntime.hello = null },
        title = { Text("Hello from $name") },
        text = { Text("$name would like you to know their name, so their positions show a tick on your phone. Send yours back too?") },
        confirmButton = { androidx.compose.material3.TextButton(onClick = { accept(); NavRuntime.hello = null; LocationShare.sendHello(context, null) }) { Text("Accept and send mine") } },
        dismissButton = { androidx.compose.material3.TextButton(onClick = { accept(); NavRuntime.hello = null }) { Text("Accept only") } },
    )
}

/** How far the position is from the road and which way, e.g. "50m South of Pevensey Road, Polegate."; null when the map names no road or town near. */
fun placeLine(p: tinkersnook.wisian.Surroundings.Place, imperial: Boolean): String? {
    val tail = p.town
    val head = when {
        p.road == null -> null
        p.onRoad -> "On ${p.road}"
        else -> distanceText(p.roadDistM.toDouble(), imperial).replace(" ", "") + " " + p.bearingWords.replaceFirstChar { it.uppercase() } + " of " + p.road
    } ?: return tail?.replaceFirstChar { it.uppercase() }?.plus(".")
    return head + (if (tail != null) ", $tail" else "") + "."
}

/** Where a position is: the place in words, the latitude and longitude, and the map (grid) reference in Great Britain. */
@Composable
fun PositionCard(lat: Double, lon: Double, place: String? = null, heading: String? = null) {
    Column(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant, androidx.compose.foundation.shape.RoundedCornerShape(12.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (heading != null) {
            Text(heading, Modifier.fillMaxWidth(), textAlign = androidx.compose.ui.text.style.TextAlign.Center, style = MaterialTheme.typography.titleMedium)
            androidx.compose.material3.HorizontalDivider()
        }
        place?.takeIf { it.isNotEmpty() }?.let { Text(it.replaceFirstChar { c -> c.uppercase() }, style = MaterialTheme.typography.titleMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold) }
        Text("GPS: " + "%.6f, %.6f".format(java.util.Locale.US, lat, lon), fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
        tinkersnook.wisian.engine.GridRef.format(lat, lon)?.let { Text("MAP: $it", fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace) }
    }
}

/** The person's position now with the ways to send it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SendPositionSheet() {
    val context = LocalContext.current
    // The position is fixed when the sheet opens, so the road lookup is not restarted by every position update.
    val fix = androidx.compose.runtime.remember { LocationShare.current() }
    val h = NavRuntime.touchDp.dp
    // The road and the map picture are prepared in the background, often before the sheet is opened. Nothing here waits for them.
    LaunchedEffect(fix) { fix?.let { tinkersnook.wisian.SendPrep.ensure(it) } }
    val prep = tinkersnook.wisian.SendPrep.readyFor(fix)
    val place = prep?.place
    val picture = prep?.picture
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    // Sends at once with whatever the background preparation has finished: road name and picture if ready.
    fun send(how: (LocationShare.Fix, tinkersnook.wisian.Surroundings.Place?, android.graphics.Bitmap?) -> Unit) {
        val f = fix ?: return
        scope.launch {
            val now = tinkersnook.wisian.SendPrep.readyFor(f)
            how(f, now?.place, now?.picture)
            NavRuntime.sendSheet = false
        }
    }
    // The content scrolls only when it is taller than the sheet; otherwise a swipe up would fight the sheet's own drag and make it judder.
    val scroll = rememberScrollState()
    ModalBottomSheet(onDismissRequest = { NavRuntime.sendSheet = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp).verticalScroll(scroll, enabled = scroll.maxValue > 0), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Your position", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                EmergencyButton(Modifier.heightIn(min = 40.dp)) { NavRuntime.sendSheet = false; NavRuntime.emergencySheet = true }
            }
            if (fix == null) {
                Hint("There is no position yet. Hold the target button to set one, then send it.")
            } else {
                PositionCard(fix.lat, fix.lon, place?.let { placeLine(it, NavRuntime.imperial) })
                Hint(if (fix.estimated) "Estimated from the phone's sensors." else "From satellites.", Modifier.fillMaxWidth(), center = true)
                // The picture's space and the line above it keep their size while the picture is drawn, so the sheet does not change height.
                Hint(if (prep?.pictureDone != true) "Finding the road and drawing a map picture. You can send now without waiting." else " ")
                Box(Modifier.fillMaxWidth().aspectRatio(1.5f).clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))) {
                    if (picture != null) androidx.compose.foundation.Image(picture.asImageBitmap(), "Map of your position", Modifier.fillMaxSize())
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { send { f, p, pic -> LocationShare.sendMessage(context, f, p, pic) } }, Modifier.weight(1f).height(h)) { Text("Message", maxLines = 1) }
                    OutlinedButton(onClick = { send { f, p, _ -> LocationShare.sendSms(context, f, p) } }, Modifier.weight(1f).height(h)) { Text("Text (SMS)", maxLines = 1) }
                }
            }
        }
    }
}

/** A position that arrived: who it is from, where it is, and the ways to use it. Back closes it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReceivedPositionSheet(p: LocationShare.Incoming) {
    val est = NavRuntime.estimate()
    val h = NavRuntime.touchDp.dp
    val title = p.name.ifBlank { "Shared position" }
    ModalBottomSheet(onDismissRequest = { NavRuntime.incoming = null }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val ago = LocationShare.ago(p)
            Caption((if (p.nearby) "From a nearby phone" else "From a message") + if (ago.isNotEmpty()) " · $ago" else "")
            if (p.known) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(title, style = MaterialTheme.typography.titleLarge)
                    Box(Modifier.size(24.dp).clip(CircleShape).background(Color(0xFF2E7D32)), contentAlignment = Alignment.Center) { Text("✓", color = Color.White, fontSize = 15.sp) }
                }
                Hint("Known contact")
            } else {
                if (p.nearby) {
                    Text("Someone nearby", style = MaterialTheme.typography.titleLarge)
                    val called = if (p.name.isNotBlank()) "Someone called ${p.name}" else "Someone"
                    Text("$called is broadcasting their position and might need help. This is their location.", color = MaterialTheme.colorScheme.tertiary)
                } else {
                    // Sent in a message, so the person who sent it is already known from the message.
                    Text(p.name.ifBlank { "Shared position" }, style = MaterialTheme.typography.titleLarge)
                }
            }
            PositionCard(p.lat, p.lon)
            val within = if ((p.errM ?: 0) > 0) "Within about ${p.errM} m" + if (p.estimated) ", estimated." else "." else if (p.estimated) "Estimated." else ""
            if (within.isNotEmpty()) Hint(within)
            if (est != null) {
                val away = distanceText(Router.dist(est.first, est.second, p.lat, p.lon), NavRuntime.imperial)
                Text("$away away to the ${compassWord(Router.bearing(est.first, est.second, p.lat, p.lon))}")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { Directions.go(Destination(title, p.lat, p.lon)); NavRuntime.incoming = null }, Modifier.weight(1f).height(h)) { Text("Directions", maxLines = 1) }
                OutlinedButton(onClick = { Markers.draft = Markers.newAt(p.lat, p.lon).copy(name = p.name); NavRuntime.incoming = null }, Modifier.weight(1f).height(h)) { Text("Add marker", maxLines = 1) }
            }
        }
    }
}

/** The compass point nearest a bearing in degrees, in words, e.g. "north-east". */
private fun compassWord(deg: Double): String =
    listOf("north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west")[(((deg % 360 + 360) % 360 + 22.5) / 45).toInt() % 8]
