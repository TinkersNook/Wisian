package tinkersnook.wisian.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import tinkersnook.wisian.NavRuntime

private val STYLE_COLOURS = listOf(
    0xFFC8A46A, 0xFFFFD54F, 0xFFFF8A65, 0xFFE53935, 0xFFF48FB1, 0xFFB794F6,
    0xFF4FC3F7, 0xFF1E88E5, 0xFF66BB6A, 0xFFE8E4F4, 0xFF9E9E9E, 0xFF222222,
).map { it.toInt() }

/**
 * A swatch that shows how a layer is drawn (a line of its colour and thickness, or a shadow for [thickness] null)
 * and opens the style dialog.
 */
@Composable
fun StyleSwatch(
    label: String,
    colour: Int,
    defaultColour: Int,
    thickness: Int?,
    baseDp: Float,
    onApply: (colour: Int, thickness: Int) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val size = NavRuntime.touchDp.dp
    Box(
        Modifier.size(size)
            .border(BorderStroke(1.dp, MaterialTheme.colorScheme.outline), RoundedCornerShape(8.dp))
            .clickable { open = true }
            .semantics { contentDescription = "$label colour and thickness" },
        contentAlignment = Alignment.Center,
    ) {
        LineSample(colour, thickness, baseDp, Modifier.fillMaxWidth().height(size * 0.5f))
    }
    if (open) LayerStyleDialog(label, colour, defaultColour, thickness, baseDp, onApply) { open = false }
}

/** A line in [colour] at the chosen [thickness] level, or a soft shadow when [thickness] is null. */
@Composable
private fun LineSample(colour: Int, thickness: Int?, baseDp: Float, modifier: Modifier) {
    Canvas(modifier) {
        val pad = 10.dp.toPx()
        if (thickness == null) {
            drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Color(colour).copy(alpha = 0.85f))), Offset(pad, size.height * 0.2f), androidx.compose.ui.geometry.Size(size.width - 2 * pad, size.height * 0.6f))
        } else {
            drawLine(Color(colour), Offset(pad, size.height / 2), Offset(size.width - pad, size.height / 2), strokeWidth = baseDp * NavRuntime.widthFactor(thickness) * density, cap = StrokeCap.Round)
        }
    }
}

/** Colour and, for lines, thickness of one map layer. "Use this" is on the left, as everywhere in the app. */
@Composable
fun LayerStyleDialog(
    title: String,
    colour: Int,
    defaultColour: Int,
    thickness: Int?,
    baseDp: Float,
    onApply: (colour: Int, thickness: Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var c by remember { mutableIntStateOf(colour) }
    var t by remember { mutableIntStateOf(thickness ?: 1) }
    var more by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Colour", style = MaterialTheme.typography.labelMedium)
                for (row in STYLE_COLOURS.chunked(6)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (p in row) {
                            val selected = (p and 0xFFFFFF) == (c and 0xFFFFFF)
                            Box(
                                Modifier.weight(1f).height(40.dp)
                                    .background(Color(p), CircleShape)
                                    .border(
                                        if (selected) BorderStroke(3.dp, MaterialTheme.colorScheme.primary) else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                        CircleShape,
                                    )
                                    .clickable { c = p }
                                    .semantics { contentDescription = ColourNames.of(p) },
                            )
                        }
                    }
                }
                OutlinedButton(onClick = { more = true }, Modifier.fillMaxWidth().height(NavRuntime.touchDp.dp)) { Text("More colours...") }
                if (thickness != null) {
                    Text("Thickness", style = MaterialTheme.typography.labelMedium)
                    Segments(listOf("Thin", "Medium", "Thick"), t) { t = it }
                }
                Box(Modifier.fillMaxWidth().height(56.dp).background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp))) {
                    LineSample(c, thickness?.let { t }, baseDp, Modifier.fillMaxSize())
                }
                TextButton(onClick = { c = defaultColour; t = 1 }) { Text("Back to default") }
            }
        },
        // Material places dismissButton left of confirmButton, so the two are swapped to put the accepting action on the left.
        dismissButton = {
            TextButton(onClick = { onApply(c, t); onDismiss() }) { Text("Use this") }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
    if (more) ColourPickerDialog(title, c, { c = it }, { more = false })
}
