package tinkersnook.wisian.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import tinkersnook.wisian.NavRuntime

/** Plain-language names for colours, so nothing on screen shows a colour code. */
object ColourNames {
    /** A short everyday name for an ARGB colour, such as "Dark blue", "Light green" or "Orange". */
    fun of(argb: Int): String {
        val (h, s, v) = hsv(argb)
        if (v < 0.1f) return "Black"
        if (s < 0.12f) {
            return when {
                v > 0.9f -> "White"
                v > 0.65f -> "Light grey"
                v > 0.35f -> "Grey"
                else -> "Dark grey"
            }
        }
        val base = when {
            h !in 12f..<345f -> if (s < 0.5f && v > 0.8f) "Pink" else "Red"
            h < 40f -> if (v < 0.6f) "Brown" else "Orange"
            h < 65f -> "Yellow"
            h < 90f -> "Lime"
            h < 150f -> "Green"
            h < 190f -> "Teal"
            h < 205f -> "Sky blue"
            h < 255f -> "Blue"
            h < 285f -> "Purple"
            h < 330f -> "Magenta"
            else -> "Pink"
        }
        if (base == "Brown" || base == "Pink") return base
        return when {
            v < 0.45f -> "Dark " + base.replaceFirstChar { it.lowercase() }
            s < 0.45f && v > 0.8f -> "Light " + base.replaceFirstChar { it.lowercase() }
            else -> base
        }
    }

    /** Hue (0 to 360), saturation and brightness (0 to 1) of an ARGB colour. */
    fun hsv(argb: Int): Triple<Float, Float, Float> {
        val r = ((argb shr 16) and 0xFF) / 255f
        val g = ((argb shr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        val d = max - min
        val h = when {
            d == 0f -> 0f
            max == r -> 60f * (((g - b) / d) % 6f)
            max == g -> 60f * ((b - r) / d + 2f)
            else -> 60f * ((r - g) / d + 4f)
        }
        return Triple(if (h < 0f) h + 360f else h, if (max == 0f) 0f else d / max, max)
    }

    /** The opaque ARGB colour for a hue (0 to 360), saturation and brightness (0 to 1). */
    fun fromHsv(h: Float, s: Float, v: Float): Int {
        val c = v * s
        val x = c * (1f - kotlin.math.abs((h / 60f) % 2f - 1f))
        val m = v - c
        val (r, g, b) = when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        fun ch(f: Float) = ((f + m) * 255f).roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(r) shl 16) or (ch(g) shl 8) or ch(b)
    }
}

private val PRESETS = listOf(
    0xFFE53935, 0xFFFB8C00, 0xFFFDD835, 0xFF7CB342, 0xFF43A047, 0xFF00897B,
    0xFF00ACC1, 0xFF1E88E5, 0xFF3949AB, 0xFF8E24AA, 0xFFD81B60, 0xFFF48FB1,
    0xFF8D6E63, 0xFFFFFFFF, 0xFFB0BEC5, 0xFF78909C, 0xFF37474F, 0xFF000000,
).map { it.toInt() }

/** A row showing a colour as a swatch with its name; tapping it opens the colour picker. */
@Composable
fun ColourChoice(label: String, value: Int, onPick: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clickable { open = true },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier.size(NavRuntime.touchDp.dp - 8.dp)
                .background(Color(value), RoundedCornerShape(8.dp))
                .border(BorderStroke(1.dp, MaterialTheme.colorScheme.outline), RoundedCornerShape(8.dp)),
        )
        Text(label, Modifier.weight(1f))
        Text(ColourNames.of(value), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (open) ColourPickerDialog(label, value, { onPick(it) }) { open = false }
}

/** Pick a colour from a grid of common ones, then adjust its shade, strength and brightness if wanted. */
@Composable
fun ColourPickerDialog(title: String, initial: Int, onPick: (Int) -> Unit, onDismiss: () -> Unit) {
    val start = remember { ColourNames.hsv(initial) }
    var hue by remember { mutableFloatStateOf(start.first) }
    var sat by remember { mutableFloatStateOf(start.second) }
    var bright by remember { mutableFloatStateOf(start.third) }
    val colour = ColourNames.fromHsv(hue, sat, bright)
    // Material places dismissButton left of confirmButton, so the two are swapped to put the accepting action on the left.
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(
                        Modifier.weight(1f).height(48.dp)
                            .background(Color(colour), RoundedCornerShape(8.dp))
                            .border(BorderStroke(1.dp, MaterialTheme.colorScheme.outline), RoundedCornerShape(8.dp)),
                    )
                    Text(ColourNames.of(colour), Modifier.weight(1f))
                }
                for (rowColours in PRESETS.chunked(6)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (c in rowColours) {
                            Box(
                                Modifier.weight(1f).height(36.dp)
                                    .background(Color(c), RoundedCornerShape(8.dp))
                                    .border(BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), RoundedCornerShape(8.dp))
                                    .clickable {
                                        val t = ColourNames.hsv(c)
                                        hue = t.first
                                        sat = t.second
                                        bright = t.third
                                    },
                            )
                        }
                    }
                }
                Text("Shade", style = MaterialTheme.typography.labelMedium)
                Slider(value = hue, onValueChange = { hue = it }, valueRange = 0f..359f)
                Text("Strength", style = MaterialTheme.typography.labelMedium)
                Slider(value = sat, onValueChange = { sat = it }, valueRange = 0f..1f)
                Text("Brightness", style = MaterialTheme.typography.labelMedium)
                Slider(value = bright, onValueChange = { bright = it }, valueRange = 0f..1f)
            }
        },
        dismissButton = { TextButton(onClick = { onPick(colour); onDismiss() }) { Text("Use this colour") } },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
