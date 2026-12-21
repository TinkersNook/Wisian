package tinkersnook.wisian.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import tinkersnook.wisian.Directions
import tinkersnook.wisian.LiveStatus
import tinkersnook.wisian.engine.LineStatusFeed
import java.text.DateFormat
import java.util.Date

/** Train mode's directions from the timetable: the summary, then the steps still to do, which update as the journey is travelled. */
@Composable
fun TrainCard() {
    val lines = Directions.itinerary
    if (lines.isEmpty()) return
    Text(lines.first(), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
    LondonNow(Directions.stops.any { LineStatusFeed.inLondon(it.first.lat, it.first.lon) })
    Spacer(Modifier.height(4.dp))
    StepList(lines.drop(1), Directions.itineraryAt.drop(1))
}

/**
 * For a journey through London: the London lines not running normally right now, refreshed each minute while shown.
 * Nothing shows when all is well or there is no current answer. Tapping a line shows TfL's explanation.
 */
@Composable
private fun LondonNow(london: Boolean) {
    if (london) DisposableEffect(Unit) { LiveStatus.watch(); onDispose { LiveStatus.unwatch() } }
    val list = LiveStatus.troubled
    if (!london || LiveStatus.updatedAt == 0L || list.isEmpty()) return
    var open by remember { mutableStateOf<String?>(null) }
    Spacer(Modifier.height(4.dp))
    Text("London now", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
    for (l in list.take(8)) {
        Column(Modifier.clickable { open = if (open == l.id) null else l.id }) {
            Text(l.label + ": " + l.text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
            if (open == l.id && l.reason.isNotEmpty()) Hint(l.reason)
        }
    }
    Hint("Updated " + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(LiveStatus.updatedAt)) + " · Powered by TfL Open Data")
}
