package tinkersnook.wisian.ui

import androidx.compose.runtime.Composable
import tinkersnook.wisian.Directions

/**
 * Bus mode's directions for the way shown, which update as the route is travelled. The route toggle (on the card and beside
 * the Directions button) steps through the other ways.
 */
@Composable
fun BusCard() {
    val o = Directions.busOptions.getOrNull(Directions.busChoice) ?: return
    JourneyLines(o.lines, o.at)
}
