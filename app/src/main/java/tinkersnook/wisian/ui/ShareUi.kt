package tinkersnook.wisian.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.ContactsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import tinkersnook.wisian.Identity
import tinkersnook.wisian.LocationShare
import tinkersnook.wisian.MapStore
import tinkersnook.wisian.Markers
import tinkersnook.wisian.RouteBook
import tinkersnook.wisian.RouteShare
import tinkersnook.wisian.NavRuntime
import tinkersnook.wisian.Share


/** On the Maps screen: sharing files with a phone next to you, sending the person's position, and the name others see. */
@Composable
fun SharePanels() {
    LaunchedEffect(Unit) { Identity.load() }
    var sending by remember { mutableStateOf(false) }
    var receiving by remember { mutableStateOf(false) }
    var nearby by remember { mutableStateOf(false) }
    var pasted by remember { mutableStateOf<String?>(null) }
    // Only changes when the first position arrives, so the panel is not redrawn with every position update.
    val known by remember { androidx.compose.runtime.derivedStateOf { LocationShare.current() != null } }
    // With a position and the Maps screen open, the road and map picture are made ready for sending.
    LaunchedEffect(known) { if (known) LocationShare.current()?.let { tinkersnook.wisian.SendPrep.ensure(it) } }
    val context = LocalContext.current
    val h = NavRuntime.touchDp.dp
    Panel("Share · maps, markers, bus data, train data, the app") {
        Hint("To a phone next to you. Calm, planned. No internet needed.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { sending = true }, Modifier.weight(1f).height(h)) { Text("Share", maxLines = 1) }
            OutlinedButton(onClick = { receiving = true }, Modifier.weight(1f).height(h)) { Text("Receive", maxLines = 1) }
        }
    }
    val urgent = urgentColour()
    Panel(null, border = urgent.copy(alpha = 0.5f)) {
        Caption("Send my location · urgent, small", color = urgent)
        Hint("Tell someone where you are, even with no signal. You can also tap your own position on the map.")
        Button(
            onClick = { NavRuntime.sendSheet = true }, Modifier.fillMaxWidth().height(h),
            enabled = known,
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.surface, contentColor = urgent, disabledContainerColor = MaterialTheme.colorScheme.surface, disabledContentColor = urgent),
            border = androidx.compose.foundation.BorderStroke(1.dp, urgent.copy(alpha = if (known) 0.8f else 0.4f)),
        ) { Text(if (known) "Send my location" else "Waiting on location") }
        EmergencyButton(Modifier.fillMaxWidth().height(h)) { NavRuntime.emergencySheet = true }
        OutlinedButton(onClick = { nearby = true }, Modifier.fillMaxWidth().height(h)) { Text("Nearby phones") }
        OutlinedButton(onClick = { pasted = openFromClipboard(context) }, Modifier.fillMaxWidth().height(h)) { Text("Open a link I was sent") }
        Hint(pasted ?: "If the link in a message does not open this app, copy the message, then tap this.")
    }
    NamePanel()
    ContactsPanel()
    if (sending) SendDialog { sending = false }
    if (receiving) ReceiveDialog { receiving = false }
    if (nearby) NearbyDialog { nearby = false }
}

/** Takes a position or an introduction from a message copied to the clipboard; returns what to tell the person. */
private fun openFromClipboard(context: android.content.Context): String {
    val clip = context.getSystemService(android.content.ClipboardManager::class.java).primaryClip
    val text = (0 until (clip?.itemCount ?: 0)).joinToString("\n") { clip!!.getItemAt(it).coerceToText(context) }
    return if (LocationShare.receiveText(text)) "" else "There is no Wisian link on the clipboard. Copy the whole message first, then try again."
}

/** The name sent with positions and shares, and a way to introduce it to a contact picked from the phone's own list. */
@Composable
private fun NamePanel() {
    val context = LocalContext.current
    val h = NavRuntime.touchDp.dp
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        if (result.resultCode != Activity.RESULT_OK || uri == null) return@rememberLauncherForActivityResult
        // The picked contact comes with a one-off right to read it; nothing else in the contacts is reachable.
        val number = runCatching {
            context.contentResolver.query(uri, arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull()
        LocationShare.sendHello(context, number)
    }
    Panel("Share your name/alias") {
        OutlinedTextField(
            value = Identity.alias, onValueChange = { Identity.rename(it) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("Your name") },
        )
        if (Identity.alias.isBlank()) Hint("Type a name above so people know who it is from.", Modifier)
        else Hint("People you share with remember it and show a tick next to it. Filled in from the phone's name where it has one.")
        val named = Identity.alias.isNotBlank()
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { LocationShare.sendHello(context, null) }, enabled = named, modifier = Modifier.weight(1f).height(h)) { Text("Message", maxLines = 1) }
            OutlinedButton(
                onClick = { pick.launch(Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI)) },
                enabled = named, modifier = Modifier.weight(1f).height(h),
            ) { Text("Text (SMS)", maxLines = 1) }
        }
        Hint("Message offers the messaging apps on this phone, which are more private. Text works with no internet; others could read it. Text opens the phone's own contact list; this app never sees your contacts.")
    }
}

private fun mb(bytes: Long) = if (bytes >= 1_000_000) "${bytes / 1_000_000} MB" else "<1 MB"

@Composable
internal fun FullScreen(onClose: () -> Unit, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { content() }
    }
}

/** Choose what to send, then show the Wi-Fi code for the other phone. Closing stops sharing. */
@Composable
private fun SendDialog(onClose: () -> Unit) {
    val context = LocalContext.current
    val h = NavRuntime.touchDp.dp
    LaunchedEffect(Unit) { MapStore.refresh(); Markers.load(); Share.clearChoice(); Share.withApp = false }
    DisposableEffect(Unit) { onDispose { Share.stop() } }
    val permission = if (Build.VERSION.SDK_INT >= 33) "android.permission.NEARBY_WIFI_DEVICES" else Manifest.permission.ACCESS_FINE_LOCATION
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) Share.start() else Share.message = "Sharing needs permission to use Wi-Fi nearby."
    }
    val viaLan = withLocalNetwork()
    fun startWifi() = viaLan {
        if (ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED) Share.start() else ask.launch(permission)
    }
    FullScreen(onClose) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Title("Share")
            if (Share.running) {
                var step by remember { mutableIntStateOf(1) }
                var byHand by remember { mutableStateOf(false) }
                LaunchedEffect(Share.joined) { if (Share.joined && Share.withApp) step = 2 }
                if (Share.onNetwork) {
                    Panel("Show this to the other phone") {
                        Share.pageQr?.let { QrImage(it, Modifier.align(Alignment.CenterHorizontally)) }
                        Text("Both phones must be on this same Wi-Fi network. On the other phone open Maps, tap Receive and point the camera here." + if (Share.withApp) " A phone without the app can point its own camera here and tap the link to get it." else "")
                        Hint("Nothing is joined or changed on either phone's Wi-Fi. Only a phone that has scanned this code can fetch what you chose. If the other phone cannot connect, the network may keep phones apart (guest networks do): use Mobile Wi-Fi instead.")
                    }
                } else {
                if (step == 1) {
                    Panel(if (Share.withApp) "Step 1 of 2 · Join the Wi-Fi" else "Show this to the other phone") {
                        Share.qr?.let { QrImage(it, Modifier.align(Alignment.CenterHorizontally)) }
                        Text(if (Share.withApp) "Point the other phone's camera here and tap Join. If it already has the app, open Maps, tap Receive and point the camera here instead." else "On the other phone open Maps, tap Receive and point the camera here.")
                        if (Share.withApp) {
                            TextButton(onClick = { byHand = !byHand }) { Text(if (byHand) "Hide" else "Camera won't scan?") }
                            if (byHand && Share.ssid.isNotEmpty()) {
                                Text("In the other phone's Wi-Fi settings, pick this network and type the password.")
                                Text("Network:  ${Share.ssid}", fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
                                Text("Password: ${Share.password}", fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
                            }
                            Hint("If the phone says there is no internet, choose to stay connected.")
                        }
                    }
                } else {
                    Share.pageQr?.let {
                        Panel("Step 2 of 2 · Get the app") {
                            QrImage(it, Modifier.align(Alignment.CenterHorizontally))
                            Text("Point the other phone's camera here and tap the link. Then tap Download and install.")
                            Hint("Or type ${Share.address} into its browser. Android asks once to allow installing from the browser.")
                        }
                    }
                }
                Hint(if (step == 1 && Share.withApp) "This moves on by itself when the other phone has joined. If it does not, tap Next." else "Waiting for the other phone… Your phone has made a private Wi-Fi link, only for this. It closes when you finish.")
                if (Share.withApp) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (step == 1) Button(onClick = { step = 2 }, Modifier.weight(1f).height(h)) { Text("Next", maxLines = 1) }
                    else Button(onClick = { step = 1 }, Modifier.weight(1f).height(h)) { Text("Back", maxLines = 1) }
                    OutlinedButton(onClick = onClose, Modifier.weight(1f).height(h)) { Text("Finish", maxLines = 1) }
                }
                }
            } else {
                // The app and the maps or markers are sent separately: choosing one clears the other.
                var wantApp by remember { mutableStateOf(false) }
                Panel("What to send") {
                    for (m in MapStore.maps) {
                        CheckRow("Map: ${m.name.removeSuffix(".map")}", mb(m.sizeBytes), m.name in Share.maps) { on -> if (on) { Share.maps.add(m.name); wantApp = false } else Share.maps.remove(m.name) }
                    }
                    val markerChoices = Markers.list.map { Choice(it.id, it.title(), it.group) }
                    Choose("Markers", markerChoices, Share.markerIds) { wantApp = false }
                    val routeChoices = remember { RouteBook.load(); RouteShare.files().map { Choice(it.name, it.nameWithoutExtension, RouteBook.groupOf(it.name)) } }
                    Choose("Routes", routeChoices, Share.routeNames) { wantApp = false }
                    val busFiles = remember { tinkersnook.wisian.DataShare.busFiles(MapStore.dir()) }
                    val trainFiles = remember { tinkersnook.wisian.DataShare.trainFiles(MapStore.dir()) }
                    if (busFiles.isNotEmpty()) {
                        CheckRow("Bus data", mb(busFiles.sumOf { it.length() }), Share.withBus) { on -> Share.withBus = on; if (on) wantApp = false }
                    }
                    if (trainFiles.isNotEmpty()) {
                        CheckRow("Train data", mb(trainFiles.sumOf { it.length() }), Share.withTrains) { on -> Share.withTrains = on; if (on) wantApp = false }
                    }
                    CheckRow("The app, to install or update it", mb(java.io.File(context.applicationInfo.sourceDir).length()), wantApp) { on ->
                        wantApp = on
                        if (on) Share.clearChoice()
                    }
                    if (wantApp) {
                        if (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_TEST_ONLY != 0) {
                            Text("This copy of the app was installed straight from Android Studio, so another phone will refuse to install it.", color = MaterialTheme.colorScheme.error)
                        }
                        // The copy shared is the installed file; Android Studio's quick updates leave it older than the running app.
                        val stale = runCatching {
                            val installed = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
                            installed - java.io.File(context.applicationInfo.sourceDir).lastModified() > 120_000L
                        }.getOrDefault(false)
                        if (stale) Text("The app file on this phone is older than the version running. Install it again with the install command first, or the other phone will get the old version.", color = MaterialTheme.colorScheme.error)
                        Text("How should it reach the other phone?")
                        Button(onClick = { Share.clearChoice(); Share.withApp = true; startWifi() }, enabled = !Share.starting, modifier = Modifier.fillMaxWidth().height(h)) { Text("Wireless", maxLines = 1) }
                        OutlinedButton(onClick = { Share.clearChoice(); Share.withApp = true; viaLan { Share.startOnNetwork() } }, enabled = !Share.starting, modifier = Modifier.fillMaxWidth().height(h)) { Text("On my Wi-Fi network", maxLines = 1) }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { Share.shareAppQuick(context) }, Modifier.weight(1f).height(h)) { Text("Quick Share", maxLines = 1) }
                            OutlinedButton(onClick = { Share.shareAppBluetooth(context) }, Modifier.weight(1f).height(h)) { Text("Bluetooth", maxLines = 1) }
                        }
                        Hint("Wireless: two codes to scan, quickest. On my Wi-Fi network: one code, when both phones are on the same Wi-Fi. Quick Share: pick the other phone from this phone's own share list. Bluetooth: some phones refuse app files, so use Wireless or Quick Share if it fails. Maps and markers can be sent once the other phone has the app.")
                    } else {
                        Hint("Mobile Wi-Fi makes a private Wi-Fi link between the two phones; My Wi-Fi uses the network both are already on. Keep both phones close and this screen on. Large maps take a few minutes. Groups, colours and thickness go with them. Nothing on the other phone is replaced: places within 10 feet of one it has are skipped, and a group it already has keeps its look.")
                    }
                    if (Share.message.isNotEmpty()) Text(Share.message, color = MaterialTheme.colorScheme.tertiary)
                    if (!wantApp) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { startWifi() },
                                enabled = !Share.starting && (Share.maps.isNotEmpty() || Share.withMarkers || Share.withRoutes || Share.withData), modifier = Modifier.weight(1f).height(h),
                            ) { Text(if (Share.starting) "Starting…" else "Mobile Wi-Fi", maxLines = 1) }
                            OutlinedButton(
                                onClick = { viaLan { Share.startOnNetwork() } },
                                enabled = !Share.starting && (Share.maps.isNotEmpty() || Share.withMarkers || Share.withRoutes || Share.withData), modifier = Modifier.weight(1f).height(h),
                            ) { Text("My Wi-Fi", maxLines = 1) }
                        }
                    }
                    OutlinedButton(onClick = onClose, Modifier.fillMaxWidth().height(h)) { Text("Cancel", maxLines = 1) }
                }
            }
            if (Share.running) {
                if (Share.message.isNotEmpty()) Text(Share.message, color = MaterialTheme.colorScheme.tertiary)
                if (!Share.withApp || Share.onNetwork) OutlinedButton(onClick = onClose, Modifier.fillMaxWidth().height(h)) { Text("Finish", maxLines = 1) }
            }
        }
    }
}

/** Runs an action once Wisian may reach devices on the local network, which Android 17 asks the user to allow. */
@Composable
private fun withLocalNetwork(): (() -> Unit) -> Unit {
    val context = LocalContext.current
    val permission = "android.permission.ACCESS_LOCAL_NETWORK"
    var waiting by remember { mutableStateOf<(() -> Unit)?>(null) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) waiting?.invoke() else Share.message = "Sharing needs permission to reach devices on your network."
        waiting = null
    }
    return { action ->
        if (Build.VERSION.SDK_INT < 37 || ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED) action()
        else { waiting = action; ask.launch(permission) }
    }
}

private class Choice<T>(val key: T, val label: String, val group: String)

/** A tick for everything of one kind, with a list to choose a group or single items. */
@Composable
private fun <T> Choose(title: String, items: List<Choice<T>>, chosen: androidx.compose.runtime.snapshots.SnapshotStateList<T>, onPicked: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    val all = items.isNotEmpty() && items.all { it.key in chosen }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(all, { on -> chosen.clear(); if (on) { chosen.addAll(items.map { it.key }); onPicked() } }, enabled = items.isNotEmpty())
        Text("$title (${items.count { it.key in chosen }} of ${items.size})", Modifier.weight(1f))
        if (items.isNotEmpty()) TextButton(onClick = { open = !open }) { Text(if (open) "Hide" else "Choose", maxLines = 1) }
    }
    if (!open) return
    Column(Modifier.padding(start = 24.dp)) {
        for (g in items.map { it.group }.filter { it.isNotEmpty() }.distinct().sortedBy { it.lowercase() }) {
            val members = items.filter { it.group == g }
            CheckRow("Group: $g", "${members.size}", members.all { it.key in chosen }) { on ->
                chosen.removeAll(members.map { it.key }.toSet())
                if (on) { chosen.addAll(members.map { it.key }); onPicked() }
            }
            Column(Modifier.padding(start = 24.dp)) { for (m in members) ChoiceRow(m, chosen, onPicked) }
        }
        for (m in items.filter { it.group.isEmpty() }) ChoiceRow(m, chosen, onPicked)
    }
}

@Composable
private fun <T> ChoiceRow(m: Choice<T>, chosen: androidx.compose.runtime.snapshots.SnapshotStateList<T>, onPicked: () -> Unit) {
    CheckRow(m.label, "", m.key in chosen) { on -> if (on) { chosen.add(m.key); onPicked() } else chosen.remove(m.key) }
}

@Composable
private fun CheckRow(label: String, size: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onChange, enabled = enabled)
        Text(label, Modifier.weight(1f))
        Text(size, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
    }
}

/** A QR code in black on white with the quiet border scanners need. */
@Composable
private fun QrImage(code: tinkersnook.wisian.QrCode, modifier: Modifier = Modifier) {
    Box(modifier.clip(RoundedCornerShape(10.dp)).background(Color.White).padding(10.dp)) {
        Canvas(Modifier.size(240.dp)) {
            val n = code.size + 8
            val cell = size.width / n
            for (y in 0 until code.size) for (x in 0 until code.size) {
                if (code.dark(x, y)) drawRect(Color.Black, Offset((x + 4) * cell, (y + 4) * cell), Size(cell + 0.5f, cell + 0.5f))
            }
        }
    }
}

/** Point the camera at the sender's code; the maps and markers it offers arrive here. */
@Composable
private fun ReceiveDialog(onClose: () -> Unit) {
    val context = LocalContext.current
    val h = NavRuntime.touchDp.dp
    var camera by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var finished by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { camera = it }
    LaunchedEffect(Unit) { Share.message = "" }
    val viaLan = withLocalNetwork()
    LaunchedEffect(camera) { if (camera) viaLan {} }
    FullScreen(onClose) {
        Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Title("Receive")
            if (!camera) {
                Text("The camera is used only to read the other phone's code.")
                Button(onClick = { ask.launch(Manifest.permission.CAMERA) }, Modifier.fillMaxWidth().height(h)) { Text("Allow camera") }
            } else if (!finished) {
                Box(Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(14.dp)).border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp))) {
                    QrScanner(Modifier.fillMaxSize()) { text ->
                        if (Share.receiving) return@QrScanner
                        val join = Share.parseJoin(text)
                        val lan = if (join == null) Share.parseLan(text) else null
                        if (join != null) Share.receive(join) { finished = true }
                        else if (lan != null) Share.receiveLan(lan) { finished = true }
                        else Share.message = "That is not a sharing code."
                    }
                }
                Text(Share.message.ifEmpty { "Point the camera at the code on the other phone. Hold it steady about a hand's length away; tap the picture to focus." })
                Hint("A code for a private Wi-Fi link makes your phone ask once to join it: say yes, and normal internet comes back afterwards. A code for a shared Wi-Fi network needs both phones on that network.")
            } else {
                Text(Share.message)
                Box(Modifier.weight(1f))
            }
            OutlinedButton(onClick = onClose, Modifier.fillMaxWidth().height(h)) { Text(if (finished) "Done" else "Cancel") }
        }
    }
}

/** The phones this one has met while sharing: rename how they show here, or forget them. */
@Composable
private fun ContactsPanel() {
    if (Identity.contacts.isEmpty()) return
    var renaming by remember { mutableStateOf<Identity.Contact?>(null) }
    var forgetting by remember { mutableStateOf<Identity.Contact?>(null) }
    Panel("Phones you know") {
        for (c in Identity.contacts.toList()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(c.name, Modifier.weight(1f))
                TextButton(onClick = { renaming = c }) { Text("Rename") }
                TextButton(onClick = { forgetting = c }) { Text("Forget") }
            }
        }
        Hint("Their positions show a tick. Renaming only changes how they appear on this phone.")
    }
    renaming?.let { c ->
        var text by remember(c.id) { mutableStateOf(c.name) }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Rename") },
            text = { OutlinedTextField(value = text, onValueChange = { text = it.take(24) }, singleLine = true) },
            confirmButton = { TextButton(onClick = { Identity.renameContact(c.id, text); renaming = null }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } },
        )
    }
    forgetting?.let { c ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { forgetting = null },
            title = { Text("Forget ${c.name}?") },
            text = { Text("Their positions will show as from someone unknown until you share names again.") },
            confirmButton = { TextButton(onClick = { Identity.forget(c.id); forgetting = null }) { Text("Forget") } },
            dismissButton = { TextButton(onClick = { forgetting = null }) { Text("Cancel") } },
        )
    }
}
