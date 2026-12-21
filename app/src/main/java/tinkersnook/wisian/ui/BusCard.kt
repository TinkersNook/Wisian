package tinkersnook.wisian.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import tinkersnook.wisian.Directions

/**
 * Bus mode's directions for the way shown: the route number and where it is boarded, how often it runs, then the steps still
 * to do, which update as the route is travelled. The route toggle (on the card and beside the Directions button) steps through the other ways.
 */
@Composable
fun BusCard() {
    val o = Directions.busOptions.getOrNull(Directions.busChoice) ?: return
    Text(o.label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
    // The road or place the bus is boarded at stands out from the lines under it.
    Text(o.lines.first(), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
    Spacer(Modifier.height(4.dp))
    StepList(o.lines.drop(1), o.at.drop(1))
}
