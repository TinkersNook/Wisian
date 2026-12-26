package tinkersnook.wisian.ui

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tinkersnook.wisian.BusUpdate
import tinkersnook.wisian.Directions
import kotlin.math.roundToInt
import tinkersnook.wisian.MapEntry
import tinkersnook.wisian.MapStore
import tinkersnook.wisian.SourceEntry
import androidx.compose.material3.Button
import tinkersnook.wisian.NavRuntime

/** MAPS: the maps and elevation data on this phone. Download, import, set the default, update and delete. */
@Composable
fun MapsPanel(actions: AppActions, section: Int) {
    var confirmDelete by remember { mutableStateOf<MapEntry?>(null) }
    var addDialog by remember { mutableStateOf(false) }
    var browse by remember { mutableStateOf<SourceEntry?>(null) }
    var confirmMap by remember { mutableStateOf<SourceEntry?>(null) }
    var picker by remember { mutableStateOf(false) }
    var editRegion by remember { mutableStateOf<String?>(null) }
    val download = MapStore.download
    val touch = NavRuntime.touchDp.dp
    val pad = PaddingValues(horizontal = 8.dp)

    // Save a copy of a map to a place the person picks, e.g. Downloads, so it can be backed up or sent on.
    var saving by remember { mutableStateOf<MapEntry?>(null) }
    var options by remember { mutableStateOf<MapEntry?>(null) }
    var renaming by remember { mutableStateOf<MapEntry?>(null) }
    val appContext = LocalContext.current.applicationContext
    val saveTo = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val m = saving
        saving = null
        if (uri == null || m == null) return@rememberLauncherForActivityResult
        MapStore.message = "Saving a copy of ${m.name.removeSuffix(".map")}…"
        Thread {
            val ok = runCatching { appContext.contentResolver.openOutputStream(uri)?.use { out -> m.file.inputStream().use { it.copyTo(out) } } != null }.getOrDefault(false)
            MapStore.message = if (ok) "Saved a copy of ${m.name.removeSuffix(".map")}." else "Could not save the copy."
        }.start()
    }
    options?.let { m ->
        var text by remember(m) { mutableStateOf(m.name.removeSuffix(".map")) }
        var error by remember(m) { mutableStateOf("") }
        val regional = MapStore.regionInfo(m.name) != null
        val idle = MapStore.cut == null && download == null
        AlertDialog(
            onDismissRequest = { options = null },
            title = { Text("Map options") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(value = text, onValueChange = { text = it; error = "" }, singleLine = true, label = { Text("Name") }, modifier = Modifier.fillMaxWidth())
                    if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    FilledTonalButton(onClick = { options = null; saving = m; saveTo.launch(m.name) }, Modifier.fillMaxWidth().height(touch)) { Text("Save copy") }
                    if (regional) FilledTonalButton(onClick = { options = null; editRegion = m.name }, enabled = idle, modifier = Modifier.fillMaxWidth().height(touch)) { Text("Edit area") }
                    OutlinedButton(
                        onClick = { options = null; confirmDelete = m }, modifier = Modifier.fillMaxWidth().height(touch),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                    ) { Text("Delete map") }
                }
            },
            // Save on the left, Close on the right.
            dismissButton = {
                TextButton(onClick = {
                    if (text.trim() == m.name.removeSuffix(".map")) options = null
                    else { val e = MapStore.rename(m, text); if (e == null) options = null else error = e }
                }) { Text("Save") }
            },
            confirmButton = { TextButton(onClick = { options = null }) { Text("Close") } },
        )
    }
    val elevation = rememberElevation()
    Panel(if (section == 0) "On this phone" else null) {
        val ctx = LocalContext.current
        if (androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.INTERNET) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            Text(
                "Internet permission is missing, so maps cannot be listed or downloaded. In AndroidManifest.xml, above <application, add: <uses-permission android:name=\"android.permission.INTERNET\" /> then run again.",
                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
            )
        }
        if (section == 0) {
        if (MapStore.maps.isEmpty()) Hint("No maps yet. Open Map sources above to download one, or import a .map file.")
        for (m in MapStore.maps) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                RadioButton(selected = MapStore.defaultName == m.name, onClick = { MapStore.setDefault(m); actions.saveSettings() })
                Column(Modifier.weight(1f)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        // Tap to use this map, press and hold to rename it.
                        Text(
                            m.name.removeSuffix(".map"), Modifier.weight(1f).heightIn(min = 48.dp).wrapContentHeight(Alignment.CenterVertically).pointerInput(m) {
                                detectTapGestures(onTap = { MapStore.setDefault(m); actions.saveSettings() }, onLongPress = { renaming = m })
                            },
                            maxLines = 2,
                        )
                        TextButton(onClick = { options = m }, modifier = Modifier.width(96.dp)) { Text("Options") }
                    }
                    Hint(
                        sizeText(m.sizeBytes) + " · " + dateText(m.modifiedMs) +
                            (MapStore.updateInfo[m.name]?.let { " · $it" } ?: ""),
                    )
                    ElevationLine(m, elevation)
                    val canUpdate = m.sourceUrl != null && !NavRuntime.mapAutoUpdate
                    if (canUpdate) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Spacer(Modifier.weight(1f))
                            val available = MapStore.updateInfo[m.name] == "Update available"
                            TextButton(
                                enabled = download == null,
                                onClick = {
                                    if (available) MapStore.startUpdate(m, NavRuntime.mapsWifiOnly)?.let { MapStore.message = it }
                                    else MapStore.checkUpdate(m)
                                },
                            ) { Text(if (available) "Update" else "Update Check") }
                        }
                    }
                }
            }
        }
        if (MapStore.maps.isNotEmpty()) Hint("Press and hold a map's name to rename it.")
        if (MapStore.maps.isNotEmpty()) { Rule(); BusesLine(); Rule(); TrainsLine() }
        ElevationMessage()
        }
        if (section == 1) {
        val canCut = (MapStore.maps.isNotEmpty() || MapStore.sources.any { it.kind == "map" }) && MapStore.cut == null && download == null
        OutlinedButton(enabled = canCut, onClick = { picker = true }, modifier = Modifier.fillMaxWidth().height(touch), contentPadding = pad) { Text("Select Regional Map Area", maxLines = 1) }
        // Where maps come from: tap one to get a map or open its list; the red cross removes it.
        for (src in MapStore.sources) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    enabled = src.kind != "map" || download == null,
                    onClick = {
                        when (src.kind) {
                            "map" -> confirmMap = src
                            else -> browse = src
                        }
                    },
                    modifier = Modifier.weight(1f).heightIn(min = touch), contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Text(
                        src.name + when {
                            src.kind != "map" -> "  ›"
                            else -> ""
                        },
                        Modifier.fillMaxWidth(),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Start,
                        maxLines = 2,
                    )
                }
                androidx.compose.foundation.layout.Box(
                    Modifier.size(touch).pointerInput(src) {
                        detectTapGestures(
                            onTap = { android.widget.Toast.makeText(ctx, "Press and hold to remove", android.widget.Toast.LENGTH_SHORT).show() },
                            onLongPress = { MapStore.removeSource(src) },
                        )
                    },
                    contentAlignment = Alignment.Center,
                ) { BinIcon(MaterialTheme.colorScheme.error) }
            }
        }
        if (MapStore.missingDefaults()) {
            TextButton(onClick = { MapStore.restoreDefaults() }) { Text("Restore default sources") }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { addDialog = true }, modifier = Modifier.weight(1f).height(touch), contentPadding = pad) { Text("Add Source", maxLines = 1) }
            Button(onClick = { actions.importMap() }, modifier = Modifier.weight(1f).height(touch), contentPadding = pad) { Text("Import Map", maxLines = 1) }
        }
        }
        Rule()
        Hint("Free space: " + sizeText(MapStore.freeBytes()) + ". Maps are kept in the app's own storage and go when the app is uninstalled.")
    }

    if (picker) RegionPicker(onDismiss = { picker = false })
    editRegion?.let { RegionPicker(editName = it, onDismiss = { editRegion = null }) }
    ElevationDialogs(elevation)
    renaming?.let { m ->
        var text by remember(m) { mutableStateOf(m.name.removeSuffix(".map")) }
        var error by remember(m) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Rename map") },
            text = {
                Column {
                    OutlinedTextField(value = text, onValueChange = { text = it; error = "" }, singleLine = true, label = { Text("Name") })
                    if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    val e = MapStore.rename(m, text)
                    if (e == null) renaming = null else error = e
                }) { Text("Rename") }
            },
            confirmButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } },
        )
    }
    browse?.let { BrowseDialog(it.name, it.url, onDismiss = { browse = null }) }
    if (addDialog) AddSourceDialog(onDismiss = { addDialog = false })
    confirmMap?.let { src ->
        AlertDialog(
            onDismissRequest = { confirmMap = null },
            title = { Text("Download " + src.name + "?") },
            text = {
                Text(
                    (if (src.sizeMb > 0) "About " + sizeText(src.sizeMb * 1_048_576L) + ". " else "") +
                        if (NavRuntime.mapsWifiOnly) "It waits for Wi-Fi." else "It may use mobile data.",
                )
            },
            dismissButton = {
                TextButton(onClick = {
                    MapStore.message = MapStore.startDownload(src.url, src.fileName, src.sizeMb.coerceAtLeast(100), NavRuntime.mapsWifiOnly) ?: ""
                    confirmMap = null
                }) { Text("Download") }
            },
            confirmButton = { TextButton(onClick = { confirmMap = null }) { Text("Cancel") } },
        )
    }

    confirmDelete?.let { m ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete map?") },
            text = { Text(m.name.removeSuffix(".map") + " will be removed from this phone.") },
            dismissButton = { TextButton(onClick = { MapStore.delete(m); confirmDelete = null }) { Text("Delete") } },
            confirmButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
        )
    }
}

/** Name and address of a new source: a link to one .map or .zip file, or a web page that lists maps. The address is checked first. */
@Composable
private fun AddSourceDialog(onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var checking by remember { mutableIntStateOf(0) }          // counts the Add taps; each one starts a check
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf("") }          // why the last check failed; the button then adds anyway
    LaunchedEffect(checking) {
        if (checking == 0) return@LaunchedEffect
        busy = true
        val result = withContext(Dispatchers.IO) { MapStore.checkSource(address) }
        busy = false
        if (result.ok) {
            MapStore.addSource(name, address)
            MapStore.message = "Added " + name.trim() + ". " + result.text
            onDismiss()
        } else problem = result.text
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add source") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, label = { Text("Name") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(
                    value = address, onValueChange = { address = it; problem = "" }, singleLine = true, label = { Text("Address / link (https://…)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth(),
                )
                Hint("A link ending in .map or .zip is one map. Any other address is treated as a web page that lists maps.")
                if (busy) Hint("Checking the address…")
                if (problem.isNotEmpty()) Text(problem, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        },
        dismissButton = {
            TextButton(
                enabled = !busy && name.isNotBlank() && address.trim().startsWith("https://"),
                onClick = {
                    if (problem.isEmpty()) checking++
                    else { MapStore.addSource(name, address); onDismiss() }
                },
            ) { Text(if (problem.isEmpty()) "Add" else "Add anyway") }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** MAPS: how maps and elevation data are kept up to date, and where the map data comes from. */
/** Running downloads and the last message, shown at the top of the MAPS tab whichever section is open. */
@Composable
fun MapsProgress(framed: Boolean = true) {
    val download = MapStore.download
    // Watch a running download.
    LaunchedEffect(download != null) {
        while (true) {
            MapStore.poll()
            if (MapStore.download == null) break
            delay(1000.milliseconds)
        }
    }
    if (download == null && MapStore.cut == null && MapStore.busyText.isEmpty() && MapStore.message.isEmpty() && MapStore.wholeOffer == null && Directions.searchPreparing == null) return
    if (framed) Panel(null) { ProgressBody(download) } else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { ProgressBody(download) }
}

@Composable
private fun ProgressBody(download: tinkersnook.wisian.DownloadState?) {
    run {
        if (download != null) {
            val total = download.totalBytes
            if (total > 0) {
                LinearProgressIndicator(progress = { (download.doneBytes.toFloat() / total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Hint(
                    download.name + " · " + download.note +
                        (if (total > 0) " · " + sizeText(download.doneBytes) + " of " + sizeText(total) else ""),
                    Modifier.weight(1f),
                )
                TextButton(onClick = { MapStore.cancelDownload() }) { Text("Cancel") }
            }
        }
        MapStore.cut?.let { c ->
            if (c.totalBytes > 0) {
                LinearProgressIndicator(progress = { (c.doneBytes.toFloat() / c.totalBytes).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Hint(
                    c.name.removeSuffix(".map") + " · " + c.note + (if (c.totalBytes > 0) " · " + sizeText(c.doneBytes) + " of " + sizeText(c.totalBytes) else ""),
                    Modifier.weight(1f),
                )
                TextButton(onClick = { MapStore.cancelCut() }) { Text("Cancel") }
            }
        }
        if (MapStore.busyText.isNotEmpty()) Hint(MapStore.busyText + "…")
        Directions.searchPreparing?.let { name ->
            LinearProgressIndicator(progress = { Directions.indexProgress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            Hint("Preparing search for " + name + ", " + (Directions.indexProgress.coerceIn(0f, 1f) * 100).roundToInt() + "%. It carries on while the app is open.")
        }
        if (MapStore.message.isNotEmpty()) Text(MapStore.message, style = MaterialTheme.typography.bodySmall)
        val whole = MapStore.wholeOffer
        if (whole != null && download == null && MapStore.cut == null && MapStore.maps.none { it.name == whole.fileName }) {
            Text(MapStore.wholeOfferText(whole), style = MaterialTheme.typography.bodyMedium)
            Button(
                onClick = { MapStore.wholeOffer = null; MapStore.message = MapStore.startDownload(whole.url, whole.fileName, whole.sizeMb.coerceAtLeast(100), NavRuntime.mapsWifiOnly) ?: "" },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) { Text("Download " + whole.name.removeSuffix(" (Mapsforge)") + " (" + sizeText(whole.sizeMb * 1_048_576L) + ")") }
            TextButton(onClick = { MapStore.wholeOffer = null }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Not now") }
        }
    }
}

@Composable
fun UpdatesPanel(actions: AppActions) {
    Panel("Keeping maps up to date") {
        Segments(listOf("Manual", "Automatic"), if (NavRuntime.mapAutoUpdate) 1 else 0) {
            NavRuntime.mapAutoUpdate = it == 1
            actions.saveSettings()
        }
        Hint("Automatic checks about once a week when the app opens and downloads a newer map when allowed. The old map stays in use until the new one is complete and checked.")
        SwitchRow("Download over mobile data", !NavRuntime.mapsWifiOnly) {
            NavRuntime.mapsWifiOnly = !it
            actions.saveSettings()
        }
        Hint("Applies to maps, elevation, bus and train data.")
        Rule()
        Caption("Bus and train data")
        var dataAuto by remember { mutableStateOf(BusUpdate.auto) }
        SwitchRow("Keep bus and train data up to date", dataAuto) { dataAuto = it; BusUpdate.saveAuto(it) }
        Hint("When the app opens, checks for newer bus and train data (the train times are renewed daily) and fetches what changed. Only data already on this phone is refreshed.")
        var busAddress by remember { mutableStateOf(BusUpdate.source) }
        OutlinedTextField(
            value = busAddress, onValueChange = { busAddress = it; BusUpdate.saveSource(it) }, minLines = 1, maxLines = 3,
            label = { Text("Data address") }, modifier = Modifier.fillMaxWidth(),
        )
        Hint("Wisian's own data address is filled in. Change it only to use data you host yourself. Put a second address on the next line as a back-up; it is used when the first cannot be reached.")
        OutlinedButton(
            enabled = BusUpdate.busy.isEmpty() && MapStore.maps.isNotEmpty(),
            onClick = { BusUpdate.update(MapStore.maps.toList(), buses = true, trains = true) },
            modifier = Modifier.fillMaxWidth().height(NavRuntime.touchDp.dp),
        ) { Text(BusUpdate.busy.ifEmpty { "Update bus and train data" }, maxLines = 1) }
        if (BusUpdate.message.isNotEmpty()) Hint(BusUpdate.message)
        Hint("Bus data: Bus Open Data Service, Traveline National Dataset and NaPTAN, Open Government Licence v3.0.")
        Rule()
        Caption("About map data")
        Hint("Map data © OpenStreetMap contributors. Elevation: SRTM 90 m tiles from download.mapsforge.org, coarse on flat ground. Train times: National Rail.")
        Hint("Cell tower data from OpenCellID, licensed under CC BY-SA 4.0.")
        tinkersnook.wisian.StartTrace.summary().takeIf { it.isNotEmpty() }?.let { Hint("Last start-up: $it") }
        Rule()
        Caption("Memory check")
        Hint("For tracing the \"too big for this phone's memory\" message. Needs your position set. It plans a far trip (your chosen destination, or Birmingham New Street) by car, bike, foot and horse, each twice, notes the memory after each, saves a memory dump after the first route and lists what it holds, then frees the big stores one at a time to show which holds it. It takes several minutes: keep the app open on this screen, and restart the app afterwards.")
        val memoryScope = androidx.compose.runtime.rememberCoroutineScope()
        val heapContext = LocalContext.current
        OutlinedButton(
            enabled = !tinkersnook.wisian.MemoryCheck.running,
            onClick = { memoryScope.launch { tinkersnook.wisian.MemoryCheck.run(heapContext) } },
            modifier = Modifier.fillMaxWidth().height(NavRuntime.touchDp.dp),
        ) { Text(if (tinkersnook.wisian.MemoryCheck.running) "Running…" else "Run memory check", maxLines = 1) }
        var heapNote by remember { mutableStateOf("") }
        TextButton(enabled = !tinkersnook.wisian.MemoryCheck.running, onClick = { memoryScope.launch { tinkersnook.wisian.MemoryCheck.readDump(heapContext) } }) { Text("List what the saved memory dump holds") }
        TextButton(onClick = { heapNote = "Saving…"; heapNote = tinkersnook.wisian.MemoryCheck.saveHeap(heapContext) }) { Text("Save a memory dump (for me to read)") }
        if (heapNote.isNotEmpty()) Hint(heapNote)
        if (tinkersnook.wisian.MemoryCheck.report.isNotEmpty()) {
            Text(tinkersnook.wisian.MemoryCheck.report, style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { actions.shareText("Memory check", tinkersnook.wisian.MemoryCheck.report) }) { Text("Share") }
        }
        Rule()
        Caption("Route guide test")
        Hint("For checking the line long walking trips follow. Needs your position set. It makes that line for your chosen destination (or John o' Groats) several ways, in about a minute each, and tries the footway of the old Severn Bridge.")
        OutlinedButton(
            enabled = !tinkersnook.wisian.GuideLab.running,
            onClick = { memoryScope.launch { tinkersnook.wisian.GuideLab.run() } },
            modifier = Modifier.fillMaxWidth().height(NavRuntime.touchDp.dp),
        ) { Text(if (tinkersnook.wisian.GuideLab.running) "Running…" else "Run guide test", maxLines = 1) }
        if (tinkersnook.wisian.GuideLab.report.isNotEmpty()) {
            Text(tinkersnook.wisian.GuideLab.report, style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { actions.shareText("Route guide test", tinkersnook.wisian.GuideLab.report) }) { Text("Share") }
        }
        var crash by remember { mutableStateOf(tinkersnook.wisian.CrashGuard.lastCrashSummary()) }
        var freeze by remember { mutableStateOf(tinkersnook.wisian.CrashGuard.lastFreeze()) }
        if (crash.isNotEmpty()) {
            Text("Last crash:\n$crash", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { tinkersnook.wisian.CrashGuard.clearLastCrash(); crash = ""; freeze = "" }) { Text("Clear crash note") }
        }
        if (freeze.isNotEmpty()) {
            Text("Last freeze:\n$freeze", style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { actions.shareText("Wisian freeze", freeze) }) { Text("Share") }
            TextButton(onClick = { tinkersnook.wisian.CrashGuard.clearLastCrash(); crash = ""; freeze = "" }) { Text("Clear freeze note") }
        }

    }
}
