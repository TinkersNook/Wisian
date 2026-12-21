package tinkersnook.wisian.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import tinkersnook.wisian.LocationShare
import tinkersnook.wisian.Nearby
import tinkersnook.wisian.NavRuntime
import tinkersnook.wisian.engine.Router


/** Broadcast the person's position to phones nearby, or look for positions they are broadcasting. */
@Composable
internal fun NearbyDialog(onClose: () -> Unit) {
    val context = LocalContext.current
    var tab by remember { mutableIntStateOf(0) }
    val permission = if (Build.VERSION.SDK_INT >= 33) "android.permission.NEARBY_WIFI_DEVICES" else Manifest.permission.ACCESS_FINE_LOCATION
    var after by remember { mutableStateOf<(() -> Unit)?>(null) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) after?.invoke() else Nearby.status = "This needs permission to use Wi-Fi nearby."
        after = null
    }
    fun withPermission(go: () -> Unit) {
        if (ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED) go() else { after = go; ask.launch(permission) }
    }
    DisposableEffect(Unit) { onDispose { if (Nearby.looking) Nearby.stopLooking() } }
    FullScreen(onClose) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Title("Nearby phones")
            Segments(listOf("Broadcast", "Look for phones"), tab) { tab = it }
            if (tab == 0) BroadcastTab(::withPermission) else LookTab(::withPermission, onClose)
            if (Nearby.status.isNotEmpty()) Text(Nearby.status, color = MaterialTheme.colorScheme.tertiary)
            OutlinedButton(onClick = onClose, Modifier.fillMaxWidth().height(NavRuntime.touchDp.dp)) { Text("Close") }
        }
    }
}

@Composable
private fun SwitchRow(title: String, hint: String, on: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text(title); Hint(hint) }
        Switch(on, onChange, enabled = enabled)
    }
}

@Composable
private fun RadioRow(label: String, selected: Boolean, enabled: Boolean, onSelect: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onSelect), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected, onSelect, enabled = enabled)
        Text(label)
    }
}

@Composable
private fun BroadcastTab(withPermission: (() -> Unit) -> Unit) {
    val h = NavRuntime.touchDp.dp
    val idle = !Nearby.broadcasting
    Panel(null) {
        Caption("Who can see it", color = urgentColour())
        SwitchRow("Contacts", "Phones that have your name and key", Nearby.contacts, idle) { Nearby.contacts = it }
        SwitchRow("Group", "Phones with the same code", Nearby.group, idle) { Nearby.group = it }
        if (Nearby.group) {
            CodeField("Group code", idle)
        }
        SwitchRow("Anyone nearby", "Any phone with the app", Nearby.anyone, idle) { Nearby.anyone = it }
        Hint("The position is scrambled unless Anyone nearby is on: Contacts can read it with your key, a Group with its code. With Anyone nearby on, any phone running this app can read it.")
    }
    Panel("How long") {
        RadioRow("Once, for 10 minutes", Nearby.mode == Nearby.ONCE, idle) { Nearby.mode = Nearby.ONCE }
        RadioRow("Until I stop it", Nearby.mode == Nearby.UNTIL_STOPPED, idle) { Nearby.mode = Nearby.UNTIL_STOPPED }
        RadioRow("Beacon · 10 min on, 10 off", Nearby.mode == Nearby.BEACON, idle) { Nearby.mode = Nearby.BEACON }
        Hint("The beacon waits longer between broadcasts as the battery drops: 30 minutes below 50%, 60 below 25%. Broadcasting keeps going with the screen off or the app in the background. A notification shows while it is on, with Stop on it. It ends if the phone closes the app.")
    }
    if (Nearby.broadcasting) {
        val wait = Nearby.beaconWaitMinutes()
        Text(if (wait > 0) "Beacon resting. On air again in about $wait min." else "Broadcasting your position now.")
        Button(onClick = { Nearby.stopBroadcast() }, Modifier.fillMaxWidth().height(h), colors = ButtonDefaults.buttonColors(containerColor = urgentColour(), contentColor = MaterialTheme.colorScheme.background)) { Text("Stop broadcasting") }
    } else {
        Button(onClick = { withPermission { Nearby.startBroadcast() } }, Modifier.fillMaxWidth().height(h), colors = ButtonDefaults.buttonColors(containerColor = urgentColour(), contentColor = MaterialTheme.colorScheme.background)) { Text("Start broadcasting") }
    }
}

@Composable
private fun LookTab(withPermission: (() -> Unit) -> Unit, onClose: () -> Unit) {
    val h = NavRuntime.touchDp.dp
    if (Nearby.group || Nearby.groupCode.isNotEmpty()) {
        CodeField("Group code (if you have one)", true)
    }
    if (Nearby.looking) {
        Text("Looking for phones nearby…")
        OutlinedButton(onClick = { Nearby.stopLooking() }, Modifier.fillMaxWidth().height(h)) { Text("Stop looking") }
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { withPermission { Nearby.startLooking(10) } }, Modifier.weight(1f).height(h)) { Text("Look for phones", maxLines = 1) }
            OutlinedButton(onClick = { withPermission { Nearby.startLooking(60) } }, Modifier.weight(1f).height(h)) { Text("Keep looking for 1 hour", maxLines = 2) }
        }
    }
    if (Nearby.heard.isEmpty()) Hint("Nothing heard yet. Phones in Wi-Fi range that are broadcasting appear here.")
    val est = NavRuntime.estimate()
    for (hd in Nearby.heard) {
        val p = hd.position
        Panel(null, Modifier.clickable { NavRuntime.incoming = p; onClose() }) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (p.known) p.name.ifBlank { "Known contact" } else if (p.name.isNotBlank()) "${p.name} (not known)" else "Someone nearby", style = MaterialTheme.typography.titleMedium)
                if (p.known) Box(Modifier.size(22.dp).clip(CircleShape).background(Color(0xFF2E7D32)), contentAlignment = Alignment.Center) { Text("✓", color = Color.White, fontSize = 14.sp) }
            }
            val away = est?.let { distanceText(Router.dist(it.first, it.second, p.lat, p.lon), NavRuntime.imperial) }
            Hint(listOfNotNull(LocationShare.ago(p).ifEmpty { null }, away?.let { "$it away" }).joinToString(" · "))
        }
    }
}

/** The group code: any letters and numbers, with a note when it is easy to guess and a button that makes a strong random one. */
@Composable
private fun CodeField(label: String, enabled: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(
            value = Nearby.groupCode, onValueChange = { Nearby.groupCode = it.filter { c -> c.isLetterOrDigit() }.uppercase().take(16) },
            label = { Text(label) }, singleLine = true, enabled = enabled, modifier = Modifier.fillMaxWidth(),
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { Nearby.groupCode = Nearby.suggestCode() }, enabled = enabled) { Text("Suggest a code") }
            val weak = Nearby.groupCode.isNotEmpty() && Nearby.codeIsWeak(Nearby.groupCode)
            Hint(
                if (weak) "Easy to guess: it only keeps out casual listeners. Suggest a code makes a strong one." else "Everyone in the group needs the same code.",
                Modifier.weight(1f),
            )
        }
    }
}
