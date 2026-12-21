package tinkersnook.wisian.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import tinkersnook.wisian.AppUpdate

/** On the map, top: a newer Wisian is ready, the update is on its way, or it did not go through. Nothing shows when there is nothing to act on. */
@Composable
fun AppUpdateCard(modifier: Modifier = Modifier) {
    val busy = AppUpdate.busy
    val failure = AppUpdate.failure
    val offer = AppUpdate.offer
    if (busy.isEmpty() && failure.isEmpty() && offer.isEmpty()) return
    Column(
        modifier.background(MaterialTheme.colorScheme.background.copy(alpha = 0.92f), RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        when {
            busy.isNotEmpty() -> {
                Text(busy, style = MaterialTheme.typography.bodyMedium)
                if (AppUpdate.progress > 0f) LinearProgressIndicator(progress = { AppUpdate.progress }, modifier = Modifier.fillMaxWidth())
            }
            failure.isNotEmpty() -> {
                Text(failure, style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = { AppUpdate.failure = "" }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Close") }
            }
            else -> {
                Text("Wisian $offer is available.", style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { AppUpdate.install() }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Update") }
                    TextButton(onClick = { AppUpdate.dismiss() }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Not now") }
                }
            }
        }
    }
}

/** CONFIG: the version in use, whether to look for updates by itself, and a button to look now. */
@Composable
fun UpdatePanel() {
    val version = remember { AppUpdate.versionName() }
    Panel("Updates") {
        Text("Wisian $version", style = MaterialTheme.typography.bodyMedium)
        SwitchRow("Check for updates", AppUpdate.auto) { AppUpdate.saveAuto(it) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { AppUpdate.checkForUpdate() }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Check now") }
            if (AppUpdate.available.isNotEmpty() && AppUpdate.busy.isEmpty()) {
                Button(onClick = { AppUpdate.install() }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Update to " + AppUpdate.available) }
            }
        }
        val line = AppUpdate.busy.ifEmpty { AppUpdate.failure.ifEmpty { AppUpdate.checked } }
        if (line.isNotEmpty()) Text(line, style = MaterialTheme.typography.bodyMedium)
        Hint("Checked about once a day, on Wi-Fi unless Download over mobile data is on in Maps. The first time, Android asks you to allow Wisian to install updates.")
    }
}
