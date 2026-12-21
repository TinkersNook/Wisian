package tinkersnook.wisian.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import tinkersnook.wisian.NavRuntime
import tinkersnook.wisian.engine.Mode

/** A small speaker mark, shown on a travel mode whose voice directions are on. */
@Composable
fun SpeakerBadge(modifier: Modifier = Modifier) {
    val colour = MaterialTheme.colorScheme.primary
    Canvas(modifier.size(14.dp)) {
        val u = size.width / 14f
        val s = Stroke(width = 1.6f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val body = Path().apply {
            moveTo(2f * u, 5f * u); lineTo(4.5f * u, 5f * u); lineTo(8f * u, 2f * u); lineTo(8f * u, 12f * u); lineTo(4.5f * u, 9f * u); lineTo(2f * u, 9f * u); close()
        }
        drawPath(body, colour, style = s)
        drawArc(colour, -60f, 120f, false, Offset(6.5f * u, 3.5f * u), Size(7f * u, 7f * u), style = s)
    }
}

/** Travel mode panel: this mode's voice switch, and a way to the phone's own voice settings. */
@Composable
fun VoiceForMode(mode: Mode, actions: AppActions) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Voice directions for " + modeLabel(mode))
            Caption("Says each turn as you go")
        }
        androidx.compose.material3.Switch(checked = NavRuntime.voiceOn(mode), onCheckedChange = { NavRuntime.setVoice(mode, it); actions.saveSettings() })
    }
    val context = androidx.compose.ui.platform.LocalContext.current
    OutlinedButton(onClick = {
        runCatching { context.startActivity(android.content.Intent("com.android.settings.TTS_SETTINGS").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }, modifier = Modifier.fillMaxWidth()) { Text("Add or change voices", maxLines = 1) }
}

private fun modeLabel(m: Mode) = when (m) {
    Mode.FOOT -> "Walking"
    Mode.BIKE -> "Cycling"
    Mode.CAR -> "Car"
    Mode.BUS -> "Bus"
    Mode.HORSE -> "Riding"
    Mode.TRAIN -> "Train"
}
