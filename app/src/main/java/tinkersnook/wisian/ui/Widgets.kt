package tinkersnook.wisian.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.material3.LocalContentColor
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.hypot
import tinkersnook.wisian.NavRuntime
import tinkersnook.wisian.engine.Mode

/**
 * The horse head and neck in profile, facing right, as closed outlines in a 24 x 24 box (x, y pairs): the head and mane,
 * the forelock, and the clear spaces inside them (ear, eye, nostril, mouth). Traced from a drawing, then simplified.
 */
private val HORSE_OUTLINES: Array<FloatArray> = arrayOf(
    floatArrayOf(
        15.63f, 5.16f, 16.2f, 5.75f, 17f, 7.38f, 17.49f, 7.87f, 18.18f, 8.33f, 18.98f, 8.61f, 19.65f, 8.66f, 20.35f, 8.51f,
        21.04f, 8.1f, 20.06f, 8.17f, 19.24f, 7.87f, 18.54f, 7.12f, 17.67f, 5.65f, 16.71f, 4.9f, 16.04f, 4.65f,
    ),
    floatArrayOf(
        16.17f, 1.06f, 15.48f, 1.37f, 14.63f, 1.94f, 14.09f, 2.46f, 13.49f, 3.25f, 12.05f, 3.1f, 10.56f, 3.15f, 9.22f, 3.49f,
        7.98f, 4.08f, 7.16f, 4.65f, 5.3f, 6.29f, 3.32f, 7.3f, 2.6f, 7.81f, 1.98f, 8.59f, 1.62f, 9.46f, 2.26f, 8.84f,
        2.78f, 8.51f, 3.7f, 8.12f, 6.13f, 7.43f, 7.03f, 6.96f, 7.9f, 6.32f, 7.44f, 7.02f, 6.54f, 7.79f, 5.53f, 8.33f,
        3.11f, 9.39f, 2.57f, 9.77f, 1.75f, 10.7f, 1.28f, 11.78f, 1.13f, 12.89f, 1.72f, 11.88f, 2.67f, 11.01f, 3.58f, 10.49f,
        5.64f, 9.59f, 6.87f, 8.69f, 6.36f, 9.54f, 5.79f, 10.11f, 3.14f, 11.81f, 1.77f, 13.12f, 1.31f, 13.94f, 1.05f, 14.82f,
        1f, 15.72f, 1.15f, 16.6f, 1.41f, 17.32f, 1.54f, 16.01f, 2.11f, 14.87f, 3.04f, 13.92f, 5.38f, 12.12f, 6.05f, 11.34f,
        6.59f, 10.44f, 6.31f, 12.06f, 5.79f, 13.43f, 5.15f, 14.51f, 3.6f, 16.52f, 3.09f, 17.55f, 3.86f, 17.4f, 4.94f, 17.45f,
        5.82f, 17.68f, 7.03f, 18.22f, 8.37f, 19.07f, 9.6f, 20.05f, 10.51f, 20.9f, 11.97f, 22.55f, 12.46f, 22.91f, 12.95f, 22.81f,
        13.26f, 22.32f, 13.39f, 21.67f, 13.47f, 20.23f, 13.37f, 18.53f, 12.75f, 16.55f, 10.71f, 12.86f, 10.35f, 11.37f, 10.38f, 10.49f,
        10.61f, 9.57f, 11.02f, 8.77f, 11.56f, 8.15f, 11.2f, 9.26f, 11.15f, 10.54f, 11.46f, 11.63f, 11.87f, 12.32f, 12.75f, 13.12f,
        13.21f, 13.35f, 13.96f, 13.53f, 14.45f, 13.53f, 15.09f, 13.38f, 15.71f, 13.02f, 16.17f, 12.55f, 16.12f, 12.89f, 15.86f, 13.35f,
        15.43f, 13.76f, 14.83f, 14.05f, 15.58f, 14.74f, 17.23f, 15.72f, 18.16f, 16.52f, 18.49f, 17.09f, 18.78f, 18.3f, 19.14f, 18.81f,
        19.63f, 19.05f, 20.42f, 19.07f, 19.88f, 18.74f, 19.5f, 18.27f, 19.29f, 17.81f, 19.21f, 17.24f, 20.3f, 18.48f, 20.84f, 18.74f,
        21.4f, 18.76f, 21.76f, 18.63f, 22.05f, 18.38f, 22.82f, 16.96f, 22.95f, 16.55f, 22.95f, 16.03f, 22.72f, 15.46f, 21.51f, 14.13f,
        20.09f, 12.12f, 19.11f, 10.36f, 18.57f, 8.97f, 17.67f, 8.61f, 16.71f, 7.84f, 15.43f, 5.8f, 14.99f, 5.6f, 14.5f, 5.6f,
        15.45f, 4.7f, 15.81f, 4.18f, 16.12f, 3.49f, 16.3f, 2.4f,
    ),
    floatArrayOf(
        20.84f, 15.39f, 21.17f, 15.39f, 21.4f, 15.52f, 21.09f, 15.59f, 20.96f, 15.77f, 20.99f, 15.98f, 21.48f, 16.83f, 21.43f, 17.11f,
        21.17f, 17.29f, 20.58f, 17.09f, 20.3f, 16.75f, 20.19f, 16.42f, 20.35f, 15.75f,
    ),
    floatArrayOf(
        14.52f, 8.84f, 15.76f, 8.87f, 16.35f, 9.05f, 16.71f, 9.41f, 17.15f, 10.31f, 17.02f, 10.39f, 16.48f, 10.06f, 15.92f, 10.08f,
        15.53f, 9.95f,
    ),
    floatArrayOf(
        15.74f, 1.94f, 15.71f, 2.94f, 15.35f, 3.92f, 14.78f, 4.62f, 14.06f, 5.11f, 14.06f, 4f, 14.4f, 3.15f, 14.99f, 2.43f,
    ),
)

/** A travel mode drawn as an icon in [colour]: walker, bicycle, motorbike with rider, or car, side on. */
@Composable
fun ModeIcon(m: Mode, size: Dp, colour: Color = LocalContentColor.current) {
    Canvas(Modifier.size(size).graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)) {
        val u = this.size.width / 24f
        fun line(width: Float, vararg p: Float, close: Boolean = false) {
            val path = Path().apply {
                moveTo(p[0] * u, p[1] * u)
                for (k in 1 until p.size / 2) lineTo(p[2 * k] * u, p[2 * k + 1] * u)
                if (close) close()
            }
            drawPath(path, colour, style = Stroke(width * u, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        fun ring(x: Float, y: Float, r: Float, width: Float) = drawCircle(colour, r * u, Offset(x * u, y * u), style = Stroke(width * u))
        fun dot(x: Float, y: Float, r: Float) = drawCircle(colour, r * u, Offset(x * u, y * u))
        when (m) {
            Mode.FOOT -> {
                line(2.2f, 13.5f, 8.5f, 11.5f, 14f, 8.5f, 21f)
                line(2.2f, 11.5f, 14f, 15f, 17.5f, 15.5f, 21.5f)
                line(2.2f, 13.5f, 8.5f, 16.5f, 12f)
                line(2.2f, 13.5f, 8.5f, 10f, 10.5f, 8.5f, 13.5f)
                dot(14.5f, 4.3f, 2.2f)
            }
            Mode.BIKE -> {
                ring(5f, 16f, 4f, 1.8f); ring(19f, 16f, 4f, 1.8f)
                line(1.8f, 5f, 16f, 9.2f, 8.8f, 15.3f, 8.8f, 11f, 16f, 5f, 16f)
                line(1.8f, 9.2f, 8.8f, 11f, 16f)
                line(1.8f, 15.3f, 8.8f, 19f, 16f)
                line(1.8f, 15.3f, 8.8f, 14.6f, 6f, 17.4f, 6f)
                line(2.4f, 7.6f, 7.4f, 10.8f, 7.4f)
            }
            Mode.BUS -> {
                // A single-decker in side view facing right: body with a row of windows and a door, wheels cut out of the body.
                val body = Path().apply {
                    fillType = PathFillType.EvenOdd
                    moveTo(4f * u, 4f * u); lineTo(19f * u, 4f * u); quadraticTo(22f * u, 4f * u, 22f * u, 7f * u); lineTo(22f * u, 18f * u)
                    lineTo(2f * u, 18f * u); lineTo(2f * u, 6f * u); quadraticTo(2f * u, 4f * u, 4f * u, 4f * u); close()
                    for (x in listOf(3.6f, 7.4f, 11.2f)) {
                        moveTo(x * u, 6.2f * u); lineTo((x + 3f) * u, 6.2f * u); lineTo((x + 3f) * u, 11f * u); lineTo(x * u, 11f * u); close()
                    }
                    moveTo(15.2f * u, 6.2f * u); lineTo(17.2f * u, 6.2f * u); lineTo(17.2f * u, 15f * u); lineTo(15.2f * u, 15f * u); close()
                    moveTo(18.6f * u, 6.2f * u); lineTo(20.4f * u, 6.2f * u); lineTo(20.4f * u, 11.6f * u); lineTo(18.6f * u, 11.6f * u); close()
                }
                drawPath(body, colour)
                for (x in listOf(6.5f, 17.5f)) {
                    drawCircle(Color.Black, 3.3f * u, Offset(x * u, 18f * u), blendMode = BlendMode.Clear)
                    dot(x, 18f, 2.5f)
                }
            }
            Mode.HORSE -> {
                // A horse's head and neck in profile: the outlines in HORSE_OUTLINES filled with the even-odd rule, so the ear, eye,
                // nostril and mouth are clear. Rounded along curves; a vertex that turns sharply (ear and forelock tips) stays a corner.
                val path = Path().apply {
                    fillType = PathFillType.EvenOdd
                    for (o in HORSE_OUTLINES) {
                        val n = o.size / 2
                        fun x(i: Int) = o[2 * ((i % n + n) % n)] * u
                        fun y(i: Int) = o[2 * ((i % n + n) % n) + 1] * u
                        fun sharp(i: Int): Boolean {
                            val ax = x(i) - x(i - 1); val ay = y(i) - y(i - 1); val bx = x(i + 1) - x(i); val by = y(i + 1) - y(i)
                            val la = hypot(ax.toDouble(), ay.toDouble()); val lb = hypot(bx.toDouble(), by.toDouble())
                            return la > 0 && lb > 0 && (ax * bx + ay * by) / (la * lb) < 0.5
                        }
                        moveTo((x(0) + x(1)) / 2, (y(0) + y(1)) / 2)
                        for (i in 1..n) {
                            val mx = (x(i) + x(i + 1)) / 2; val my = (y(i) + y(i + 1)) / 2
                            if (sharp(i)) { lineTo(x(i), y(i)); lineTo(mx, my) } else quadraticTo(x(i), y(i), mx, my)
                        }
                        close()
                    }
                }
                drawPath(path, colour)
            }
            Mode.TRAIN -> {
                // A train front-on: body with two windows, headlights, and two rails below.
                val body = Path().apply {
                    fillType = PathFillType.EvenOdd
                    moveTo(6f * u, 3f * u); lineTo(18f * u, 3f * u); quadraticTo(20f * u, 3f * u, 20f * u, 5f * u); lineTo(20f * u, 16f * u)
                    quadraticTo(20f * u, 18f * u, 18f * u, 18f * u); lineTo(6f * u, 18f * u); quadraticTo(4f * u, 18f * u, 4f * u, 16f * u)
                    lineTo(4f * u, 5f * u); quadraticTo(4f * u, 3f * u, 6f * u, 3f * u); close()
                    moveTo(6.4f * u, 5.4f * u); lineTo(17.6f * u, 5.4f * u); lineTo(17.6f * u, 11f * u); lineTo(6.4f * u, 11f * u); close()
                }
                drawPath(body, colour)
                dot(8f, 14.6f, 1.3f); dot(16f, 14.6f, 1.3f)
                line(2f, 8f, 18f, 5.5f, 22f)
                line(2f, 16f, 18f, 18.5f, 22f)
                line(1.6f, 3.5f, 21f, 20.5f, 21f)
            }
            Mode.CAR -> {
                // Drawn facing left, then mirrored so the car faces right like the other modes.
                scale(-1f, 1f, Offset(this.size.width / 2, this.size.height / 2)) {
                    val body = Path().apply {
                        fillType = PathFillType.EvenOdd
                        moveTo(2f * u, 16.2f * u); lineTo(2f * u, 13.6f * u); quadraticTo(2f * u, 12.4f * u, 3.3f * u, 12.1f * u)
                        lineTo(7f * u, 11f * u); lineTo(9.6f * u, 7.7f * u); quadraticTo(10.1f * u, 7.1f * u, 10.9f * u, 7.1f * u)
                        lineTo(15.1f * u, 7.1f * u); quadraticTo(16.2f * u, 7.1f * u, 16.8f * u, 8f * u)
                        lineTo(18.8f * u, 11.1f * u); lineTo(20.8f * u, 11.9f * u); quadraticTo(22f * u, 12.3f * u, 22f * u, 13.6f * u)
                        lineTo(22f * u, 16.2f * u); close()
                        moveTo(10.6f * u, 8.7f * u); lineTo(9f * u, 11f * u); lineTo(12.4f * u, 11f * u); lineTo(12.4f * u, 8.7f * u); close()
                        moveTo(13.9f * u, 8.7f * u); lineTo(13.9f * u, 11f * u); lineTo(17.1f * u, 11f * u); lineTo(15.7f * u, 8.9f * u)
                        quadraticTo(15.5f * u, 8.7f * u, 15.1f * u, 8.7f * u); close()
                    }
                    drawPath(body, colour)
                    // Wheels sit in a clear gap cut out of the body.
                    for (x in listOf(6.8f, 17.2f)) {
                        drawCircle(Color.Black, 3.25f * u, Offset(x * u, 16.6f * u), blendMode = BlendMode.Clear)
                        dot(x, 16.6f, 2.5f)
                    }
                }
            }
        }
    }
}

/** A row of buttons where one is selected (none when [selected] is -1). Equal widths, or by label length with [byLength]. */
@Composable
fun Segments(labels: List<String>, selected: Int, enabled: Boolean = true, byLength: Boolean = false, onSelect: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        labels.forEachIndexed { i, label ->
            val modifier = Modifier.weight(if (byLength) label.length + 4f else 1f).height(NavRuntime.touchDp.dp)
            val pad = PaddingValues(4.dp)
            if (i == selected) {
                Button(onClick = { onSelect(i) }, enabled = enabled, modifier = modifier, contentPadding = pad) { Text(label, Modifier.fillMaxWidth(), maxLines = 1, softWrap = false, textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
            } else {
                OutlinedButton(onClick = { onSelect(i) }, enabled = enabled, modifier = modifier, contentPadding = pad) { Text(label, Modifier.fillMaxWidth(), maxLines = 1, softWrap = false, textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
            }
        }
    }
}

@Composable
fun SwitchRow(label: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, enabled = enabled, onCheckedChange = onChange)
    }
}

/** A small bin (delete) icon drawn in code, so no icon library is needed. */
@Composable
fun BinIcon(colour: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(24.dp)) {
        val w = size.width
        val stroke = Stroke(width = w * 0.085f, cap = StrokeCap.Round)
        // Lid and handle.
        drawLine(colour, Offset(w * 0.16f, w * 0.26f), Offset(w * 0.84f, w * 0.26f), strokeWidth = stroke.width, cap = StrokeCap.Round)
        drawLine(colour, Offset(w * 0.38f, w * 0.26f), Offset(w * 0.38f, w * 0.14f), strokeWidth = stroke.width, cap = StrokeCap.Round)
        drawLine(colour, Offset(w * 0.38f, w * 0.14f), Offset(w * 0.62f, w * 0.14f), strokeWidth = stroke.width, cap = StrokeCap.Round)
        drawLine(colour, Offset(w * 0.62f, w * 0.14f), Offset(w * 0.62f, w * 0.26f), strokeWidth = stroke.width, cap = StrokeCap.Round)
        // Body.
        drawRoundRect(colour, Offset(w * 0.24f, w * 0.34f), Size(w * 0.52f, w * 0.52f), CornerRadius(w * 0.08f), style = stroke)
        // Slats.
        drawLine(colour, Offset(w * 0.42f, w * 0.47f), Offset(w * 0.42f, w * 0.72f), strokeWidth = stroke.width, cap = StrokeCap.Round)
        drawLine(colour, Offset(w * 0.58f, w * 0.47f), Offset(w * 0.58f, w * 0.72f), strokeWidth = stroke.width, cap = StrokeCap.Round)
    }
}
