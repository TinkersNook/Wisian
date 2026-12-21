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

/** CONFIG: updates found automatically (how often) or by hand, on Wi-Fi or also mobile data, and the update itself when one is ready. */
@Composable
fun UpdatePanel() {
    val days = listOf(1, 7, 30)
    Panel("Updates") {
        SwitchRow("Check for updates", AppUpdate.auto) { AppUpdate.saveAuto(it) }
        if (AppUpdate.auto) {
            Segments(listOf("Daily", "Weekly", "Monthly"), days.indexOf(AppUpdate.everyDays).coerceAtLeast(0)) { AppUpdate.saveEvery(days[it]) }
        } else {
            OutlinedButton(onClick = { AppUpdate.checkForUpdate() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Check for updates") }
        }
        Caption("Use")
        Segments(listOf("Wi-Fi", "Wi-Fi or mobile data"), if (AppUpdate.viaMobile) 1 else 0, byLength = true) { AppUpdate.saveMobile(it == 1) }
        if (AppUpdate.available.isNotEmpty() && AppUpdate.busy.isEmpty()) {
            Button(onClick = { AppUpdate.install() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Update to " + AppUpdate.available) }
        }
        val line = AppUpdate.busy.ifEmpty { AppUpdate.failure.ifEmpty { AppUpdate.checked } }
        if (line.isNotEmpty()) Text(line, style = MaterialTheme.typography.bodyMedium)
        Hint("The first time, Android asks you to allow Wisian to install updates.")
    }
}
