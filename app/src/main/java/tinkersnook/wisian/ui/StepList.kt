package tinkersnook.wisian.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import tinkersnook.wisian.Directions

/**
 * The steps of a journey still to do: the one being done now, then those after it. Steps already done drop off as the
 * route is travelled (a step starts [at] metres along the route). The card scrolls a long list, from the current step.
 */
@Composable
fun StepList(steps: List<String>, at: List<Double>) {
    var now = 0
    // The first of the last steps reached, so a heading is not passed over by the turn that starts at the same place.
    if (at.size == steps.size) for (i in steps.indices) if (at[i] <= Directions.alongM && at[i] > at[now]) now = i
    key(now) {
        Column {
            for (i in now until steps.size) {
                if (i == now) Text(steps[i], fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
                else Hint(steps[i])
            }
        }
    }
}
