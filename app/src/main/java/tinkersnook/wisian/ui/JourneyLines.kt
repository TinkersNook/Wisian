package tinkersnook.wisian.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * A train or bus journey: the summary and times, a line, then the steps still to do. [lines] holds an empty entry where the
 * times end and the steps begin; [at] gives the metres along the route at which each line applies.
 */
@Composable
fun JourneyLines(lines: List<String>, at: List<Double>) {
    val split = lines.indexOf("")
    val head = if (split < 0) lines.take(1) else lines.take(split)
    for (line in head) {
        if ('\t' in line) Row(Modifier.fillMaxWidth()) {
            // The changes on the left, the journey time on the right.
            Text(line.substringBefore('\t'), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
            Text(line.substringAfter('\t'), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
        }
        else Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
    }
    if (split >= 0) HorizontalDivider(Modifier.padding(vertical = 6.dp), thickness = 2.dp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)) else Spacer(Modifier.height(4.dp))
    val from = if (split < 0) 1 else split + 1
    StepList(lines.drop(from), at.drop(from))
}
