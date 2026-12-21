package tinkersnook.wisian

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.core.graphics.withSave
import androidx.core.graphics.withTranslation

/**
 * Draws a marker: its symbol, in a pin, circle, square or triangle badge, or on its own ("none"). Used for the pins on
 * the map and the previews in the marker screens. The origin is the marker's point: a pin stands on it, the other
 * shapes are centred on it. Sizes are in units of the badge radius `r`.
 */
object MarkerArt {
    val SHAPES = listOf("none", "pin", "circle", "square", "triangle")
    val SHAPE_NAMES = mapOf("none" to "None", "pin" to "Pin", "circle" to "Circle", "square" to "Square", "triangle" to "Triangle")

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; color = 0xFFFFFFFF.toInt() }
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; color = 0x99FFFFFF.toInt() }
    private val clear = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR)
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }

    /** How far above the marker's point the badge's centre sits. */
    fun lift(shape: String, r: Float): Float = if (shape == "pin") 1.9f * r else 0f

    /** The badge outline, centred at [cy] below the origin, or null for no badge. */
    private fun outline(shape: String, r: Float, cy: Float): Path? = when (shape) {
        "pin" -> Path().apply {
            addCircle(0f, cy, r, Path.Direction.CW)
            val tip = Path().apply { moveTo(0f, 0f); lineTo(-0.8f * r, cy + 0.6f * r); lineTo(0.8f * r, cy + 0.6f * r); close() }
            op(tip, Path.Op.UNION)
        }
        "circle" -> Path().apply { addCircle(0f, cy, r, Path.Direction.CW) }
        "square" -> Path().apply { addRoundRect(RectF(-0.9f * r, cy - 0.9f * r, 0.9f * r, cy + 0.9f * r), 0.25f * r, 0.25f * r, Path.Direction.CW) }
        "triangle" -> Path().apply { moveTo(0f, cy - 1.1f * r); lineTo(1.0f * r, cy + 0.8f * r); lineTo(-1.0f * r, cy + 0.8f * r); close() }
        else -> null
    }

    /** Draws the marker with radius [r] at the origin of [c]. [selected] adds a halo. */
    fun draw(c: Canvas, shape: String, background: Int, symbol: Int, glyph: String, r: Float, selected: Boolean, filled: Boolean = false) {
        val cy = -lift(shape, r)
        val path = outline(shape, r, cy)
        if (path != null) {
            if (selected) { halo.strokeWidth = 0.4f * r; c.drawPath(path, halo) }
            fill.color = background
            c.drawPath(path, fill)
            ring.strokeWidth = 0.14f * r
            c.drawPath(path, ring)
        }
        val g = when (shape) { "none" -> 2.1f * r; "triangle" -> 0.95f * r; "square" -> 1.35f * r; "circle" -> 1.3f * r; else -> 1.45f * r }
        val gy = if (shape == "triangle") cy + 0.25f * r else cy
        c.withTranslation(-g / 2, gy - g / 2) {
            c.scale(g / 24f, g / 24f)
            // With no badge the symbol stands alone: the cut-outs in a filled symbol are cleared to see-through.
            val layer = if (path == null) c.saveLayer(null, null) else -1
            val holeMode = if (path == null) clear else null
            for ((s, p) in Glyphs.androidShapes(glyph, filled)) {
                c.withSave {
                    if (s.turn != 0f) c.rotate(s.turn, 12f, 12f)
                    val main = if (s.bg) background else symbol
                    ink.xfermode = null
                    if (s.mask) { ink.style = Paint.Style.FILL; ink.color = background; ink.xfermode = holeMode; c.drawPath(p, ink); ink.xfermode = null }
                    if (s.cut) { ink.style = Paint.Style.STROKE; ink.color = background; ink.strokeWidth = s.width; ink.xfermode = holeMode; c.drawPath(p, ink); ink.xfermode = null }
                    if (s.bg) ink.xfermode = holeMode
                    if (s.fill) { ink.style = Paint.Style.FILL; ink.color = main; c.drawPath(p, ink) }
                    if (!s.cut && s.width > 0f) { ink.style = Paint.Style.STROKE; ink.color = main; ink.strokeWidth = s.width; c.drawPath(p, ink) }
                    ink.xfermode = null
                }
            }
            if (layer >= 0) c.restoreToCount(layer)
        }
    }
}
