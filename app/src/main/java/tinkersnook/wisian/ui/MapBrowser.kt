package tinkersnook.wisian.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tinkersnook.wisian.CatalogueItem
import tinkersnook.wisian.IndexedMap
import tinkersnook.wisian.MapCatalogue
import tinkersnook.wisian.MapStore
import tinkersnook.wisian.NavRuntime

private fun sizeWords(label: String) = label.replace("G", " GB").replace("M", " MB").replace("K", " KB")

/** One row of a map list: a folder to open or a map to download. */
@Composable
private fun ListRow(title: String, sub: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp)) {
        Text(title)
        if (sub.isNotEmpty()) Hint(sub)
    }
    HorizontalDivider()
}

/**
 * A web list of maps. Folders open level by level (continent, country, region). Typing in the search box looks
 * through every folder under the list at once, so "Wales" is found from the top.
 */
@Composable
fun BrowseDialog(name: String, root: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val path = remember(root) { mutableStateListOf(Pair(name, root)) }
    var search by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf<Pair<String, CatalogueItem>?>(null) }
    var error by remember { mutableStateOf("") }
    val here = path.last()
    val q = search.trim()
    val searching = q.length >= 2

    val items by produceState<List<CatalogueItem>?>(null, here.second) {
        value = null
        value = withContext(Dispatchers.IO) { MapCatalogue.fetch(here.second) } ?: emptyList()
    }
    val index by produceState<List<IndexedMap>?>(null, root, searching) {
        if (searching && value == null) value = withContext(Dispatchers.IO) { MapCatalogue.crawl(root, context.cacheDir) }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(path.joinToString(" › ") { it.first }, maxLines = 2) },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    value = search, onValueChange = { search = it; error = "" }, singleLine = true,
                    label = { Text("Search all, e.g. Wales") }, modifier = Modifier.fillMaxWidth(),
                )
                if (searching) {
                    val hits = index?.filter {
                        it.item.name.contains(q, ignoreCase = true) || MapCatalogue.pretty(it.item.name).contains(q, ignoreCase = true) ||
                            it.trail.contains(q, ignoreCase = true)
                    }
                    when {
                        index == null -> Hint("Reading the lists (first time only, a few seconds)…")
                        index.isNullOrEmpty() -> FailedHint(root)
                        hits.isNullOrEmpty() -> Hint("Nothing matches \"$q\".")
                        else -> for (h in hits.take(60)) {
                            ListRow(
                                MapCatalogue.pretty(h.item.name),
                                (if (h.trail.isNotEmpty()) h.trail + " · " else "") + sizeWords(h.item.sizeLabel),
                            ) { pending = Pair(name, h.item) }
                        }
                    }
                } else {
                    when {
                        items == null -> Hint("Loading…")
                        items.isNullOrEmpty() -> FailedHint(root)
                        else -> for (item in items.orEmpty()) {
                            if (item.isFolder) ListRow(MapCatalogue.pretty(item.name) + "  ›", "") { path.add(Pair(MapCatalogue.pretty(item.name), item.url)) }
                            else ListRow(MapCatalogue.pretty(item.name), sizeWords(item.sizeLabel) + " · updated " + item.date) { pending = Pair(name, item) }
                        }
                    }
                }
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                Hint("Free space: " + sizeText(MapStore.freeBytes()) + ". Pick your country or region: bigger areas are bigger downloads.")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        confirmButton = {
            if (path.size > 1) TextButton(onClick = { path.removeAt(path.size - 1); search = "" }) { Text("Back") }
        },
    )

    pending?.let { (_, m) ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("Download " + MapCatalogue.pretty(m.name) + "?") },
            text = { Text("About " + sizeWords(m.sizeLabel) + ". " + if (NavRuntime.mapsWifiOnly) "It waits for Wi-Fi." else "It may use mobile data.") },
            dismissButton = {
                TextButton(onClick = {
                    val e = MapStore.startDownload(MapCatalogue.downloadUrl(m.url), m.name, m.sizeMb, NavRuntime.mapsWifiOnly)
                    pending = null
                    if (e == null) onDismiss() else error = e
                }) { Text("Download") }
            },
            confirmButton = { TextButton(onClick = { pending = null }) { Text("Cancel") } },
        )
    }
}

/** Shown when a list cannot be read: the reason, and large-type shortcuts that download the common UK maps in the browser. */
@Composable
private fun FailedHint(openUrl: String) {
    val context = LocalContext.current
    val other by produceState("Checking other sites…") { value = withContext(Dispatchers.IO) { MapCatalogue.probeOtherSites() } }
    fun browse(url: String) {
        runCatching {
            context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, url.toUri()).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
    Hint("Could not read the lists (" + MapCatalogue.lastError.ifEmpty { "no reply" } + "). " + other)
    Hint("Tap a map to download it in your browser, then come back and use Import Map.")
    val base = "https://download.mapsforge.org/maps/v5/europe/"
    ListRow("Great Britain", "England, Scotland and Wales together · 1.5 GB") { browse(base + "great-britain.map") }
    ListRow("England", "About 1.1 GB") { browse(base + "united-kingdom/england.map") }
    ListRow("Scotland", "") { browse(base + "united-kingdom/scotland.map") }
    ListRow("Wales", "") { browse(base + "united-kingdom/wales.map") }
    TextButton(onClick = { browse(openUrl) }) { Text("Other regions: open the full list") }
}
