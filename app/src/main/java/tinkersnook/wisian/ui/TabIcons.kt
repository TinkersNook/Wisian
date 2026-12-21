package tinkersnook.wisian.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.sin

/** The five tab icons, drawn at one size and stroke weight so they look alike; kind is the tab's number (0 NAV, 3 MAPS, 2 LOGS, 4 CONFIG, 1 SENSORS). */
@Composable
fun TabIcon(kind: Int) {
    val colour = LocalContentColor.current
    Canvas(Modifier.size(24.dp)) {
        val w = size.width
        val sw = w * 0.09f
        val stroke = Stroke(width = sw, cap = StrokeCap.Round)
        val c = Offset(w / 2, w / 2)
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) =
            drawLine(colour, Offset(w * x1, w * y1), Offset(w * x2, w * y2), strokeWidth = sw, cap = StrokeCap.Round)
        when (kind) {
            0 -> {   // crosshair
                drawCircle(colour, w * 0.27f, c, style = stroke)
                line(0.5f, 0.08f, 0.5f, 0.3f); line(0.5f, 0.7f, 0.5f, 0.92f)
                line(0.08f, 0.5f, 0.3f, 0.5f); line(0.7f, 0.5f, 0.92f, 0.5f)
            }
            3 -> {   // map: square with a grid
                drawRoundRect(colour, Offset(w * 0.13f, w * 0.13f), Size(w * 0.74f, w * 0.74f), CornerRadius(w * 0.08f), style = stroke)
                line(0.38f, 0.13f, 0.38f, 0.87f); line(0.62f, 0.13f, 0.62f, 0.87f)
                line(0.13f, 0.38f, 0.87f, 0.38f); line(0.13f, 0.62f, 0.87f, 0.62f)
            }
            2 -> {   // list
                line(0.15f, 0.27f, 0.85f, 0.27f); line(0.15f, 0.5f, 0.85f, 0.5f); line(0.15f, 0.73f, 0.85f, 0.73f)
            }
            4 -> {   // cog: toothed outline round a hole
                val outline = androidx.compose.ui.graphics.Path()
                val teeth = 6
                val root = w * 0.33f
                val tip = w * 0.47f
                var first = true
                fun add(radius: Float, deg: Double) {
                    val a = Math.toRadians(deg)
                    val x = c.x + radius * cos(a).toFloat(); val y = c.y + radius * sin(a).toFloat()
                    if (first) { outline.moveTo(x, y); first = false } else outline.lineTo(x, y)
                }
                for (i in 0 until teeth) {
                    val mid = i * 360.0 / teeth
                    add(root, mid - 21.0); add(tip, mid - 15.0); add(tip, mid + 15.0); add(root, mid + 21.0)
                    add(root, mid + 30.0)
                }
                outline.close()
                drawPath(outline, colour, style = Stroke(width = sw * 0.9f, join = androidx.compose.ui.graphics.StrokeJoin.Round))
                drawCircle(colour, w * 0.15f, c, style = stroke)
            }
            else -> {   // two rings
                drawCircle(colour, w * 0.38f, c, style = stroke)
                drawCircle(colour, w * 0.16f, c, style = stroke)
            }
        }
    }
}
