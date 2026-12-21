package tinkersnook.wisian

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser

/**
 * Marker symbols: drawings on a 24 x 24 grid, each in an outline and a filled style, grouped for the picker. A [Shape]
 * is one path, stroked (`width`, none if 0) and optionally filled with [fill]. `cut` outlines it in the background colour
 * first so overlapping shapes stay apart, `mask` fills it with the background colour first so what is behind it does not
 * show through, `bg` draws it in the background colour (a hole in a filled symbol) and `turn` rotates it about the centre.
 * Generated from the symbol sheet; keys are stored with each marker, so never rename one.
 */
object Glyphs {
    class Shape(val d: String, val fill: Boolean = false, val width: Float = 1.8f, val cut: Boolean = false, val turn: Float = 0f, val bg: Boolean = false, val mask: Boolean = false)

    private fun s(d: String, fill: Boolean = false, width: Float = 1.8f, cut: Boolean = false, turn: Float = 0f, bg: Boolean = false, mask: Boolean = false) = Shape(d, fill, width, cut, turn, bg, mask)

    val groups: List<Pair<String, List<String>>> = listOf(
        "Location" to listOf("pin", "flag", "circle", "square", "triangle", "star", "sign", "fork", "bridge", "tap", "water"),
        "Activities" to listOf("food", "tent", "bike", "mtb", "fire", "cave", "climb", "ladder", "archery"),
        "Trees" to listOf("conifer", "round", "oak", "bare", "mixed"),
        "Hazards" to listOf("rocks", "treefall", "drown", "noswim", "flood", "warn"),
        "Weather" to listOf("sun", "overcast", "cloud", "rain", "storm", "snow"),
    )

    val names: Map<String, String> = mapOf(
        "pin" to "Place",
        "flag" to "Flag",
        "circle" to "Circle",
        "square" to "Square",
        "triangle" to "Triangle",
        "star" to "Star",
        "sign" to "Signpost",
        "fork" to "Fork in the path",
        "bridge" to "Bridge",
        "tap" to "Water tap",
        "water" to "Water",
        "food" to "Food or picnic",
        "tent" to "Camping",
        "bike" to "Cycling",
        "mtb" to "Mountain biking",
        "fire" to "Campfire",
        "cave" to "Cave",
        "climb" to "Climbing",
        "ladder" to "Ladder",
        "archery" to "Archery",
        "conifer" to "Conifer",
        "round" to "Round tree",
        "oak" to "Oak",
        "bare" to "Bare tree",
        "mixed" to "Mixed woodland",
        "rocks" to "Falling rocks",
        "treefall" to "Falling trees",
        "drown" to "Deep water",
        "noswim" to "No swimming",
        "flood" to "Flooding",
        "warn" to "Warning",
        "sun" to "Sunny",
        "overcast" to "Overcast",
        "cloud" to "Cloudy",
        "rain" to "Rain",
        "storm" to "Storm",
        "snow" to "Snow",
    )

    /** The outline style. */
    private val outlineStyle: Map<String, List<Shape>> = mapOf(
        "pin" to listOf(s("M12 21s-6-5.5-6-10a6 6 0 0 1 12 0c0 4.5-6 10-6 10z"), s("M10 11a2 2 0 1 0 4 0a2 2 0 1 0 -4 0z")),
        "flag" to listOf(s("M6 21V4M6 4h11l-2 4 2 4H6")),
        "circle" to listOf(s("M5.5 12a6.5 6.5 0 1 0 13 0a6.5 6.5 0 1 0 -13 0z")),
        "square" to listOf(s("M7 5.5h10a1.5 1.5 0 0 1 1.5 1.5v10a1.5 1.5 0 0 1 -1.5 1.5h-10a1.5 1.5 0 0 1 -1.5 -1.5v-10a1.5 1.5 0 0 1 1.5 -1.5z")),
        "triangle" to listOf(s("M12 5l7.5 13h-15z")),
        "star" to listOf(s("M12 3.5l2.6 5.6 6 .7-4.5 4.1 1.3 6-5.4-3.1-5.4 3.1 1.3-6L3.4 9.8l6-.7z")),
        "sign" to listOf(s("M12 3v18M9 21h6"), s("M4 6h13l3 3.5-3 3.5H4z", fill = true)),
        "fork" to listOf(s("M12 21v-8M12 13L7 8M12 13l5-5M7 8v4M7 8h4M17 8v4M17 8h-4")),
        "bridge" to listOf(s("M2 7h20v10H17.2a5.2 5.2 0 0 0 -10.4 0H2z")),
        "tap" to listOf(
            s("M10 3h6M13 3v4"), s("M5 7h11a3 3 0 0 1 3 3v2h-3v-2H5z"),
            s("M17.5 15.5c1.2 1.5 1.8 2.5 1.8 3.4a1.8 1.8 0 0 1 -3.6 0c0-.9.6-1.9 1.8-3.4z"),
        ),
        "water" to listOf(s("M3 9c2.2-2 3.8-2 6 0s3.8 2 6 0 3.8-2 6 0"), s("M3 14c2.2-2 3.8-2 6 0s3.8 2 6 0 3.8-2 6 0"), s("M3 19c2.2-2 3.8-2 6 0s3.8 2 6 0 3.8-2 6 0")),
        "archery" to listOf(
            s("M2.5 14.5a7 7 0 1 0 14 0a7 7 0 1 0 -14 0z"), s("M6 14.5a3.5 3.5 0 1 0 7 0a3.5 3.5 0 1 0 -7 0z"),
            s("M9.5 14.5L20.5 3.5", width = 4f, cut = true), s("M9.5 14.5L20.5 3.5"),
            s("M19.4 4.6l2.4.3M19.4 4.6l-.3-2.4M17.2 6.8l2.4.3M17.2 6.8l-.3-2.4"),
            s("M8.7 14.5a.8.8 0 1 0 1.6 0a.8.8 0 1 0 -1.6 0z", fill = true),
        ),
        "food" to listOf(s("M8 3v7M6 3v5a2 2 0 0 0 4 0V3M8 10v11M17 3v18"), s("M17 3c-3 2-3 7.5 0 9z", fill = true)),
        "tent" to listOf(s("M3 20L12 5l9 15zM10 20l2-5 2 5")),
        "bike" to listOf(s("M2.5 15.5a3.5 3.5 0 1 0 7 0a3.5 3.5 0 1 0 -7 0z"), s("M14.5 15.5a3.5 3.5 0 1 0 7 0a3.5 3.5 0 1 0 -7 0z"), s("M6 15.5l3.5-7h6.5l2 7M9.5 8.5l2 7 4.5-7M8 7.5h3M15 6.5l2 .5")),
        "mtb" to listOf(s("M2.8 12a3.2 3.2 0 1 0 6.4 0a3.2 3.2 0 1 0 -6.4 0z"), s("M14.8 12a3.2 3.2 0 1 0 6.4 0a3.2 3.2 0 1 0 -6.4 0z"), s("M6 12l3.3-6.2h6.2l2.5 6.2M9.3 5.8l2 6.2 4.2-6.2M7.8 4.8h3M14.8 3.8l2 .6M2 20.5l3-2 3 2 3-2 3 2 3-2 3 2 2-1.5")),
        "fire" to listOf(s("M12 3c1 4 5 5 5 10a5 5 0 0 1-10 0c0-2 1-3 2-4 0 2 1 3 2 3 0-4 1-6 1-9zM5 21h14")),
        "cave" to listOf(s("M3 20c0-9 4-14 9-14s9 5 9 14M8 20c0-4 1.5-7 4-7s4 3 4 7M2 20h20")),
        "climb" to listOf(s("M3 20l7-12 5 8 2-3 4 7zM10 8V3l4 1.5-4 1.5")),
        "ladder" to listOf(s("M8 3v18M16 3v18M8 7h8M8 12h8M8 17h8")),
        "conifer" to listOf(s("M12 3l6 8h-3l5 7H4l5-7H6zM12 18v3")),
        "round" to listOf(s("M12 3a4 4 0 0 1 3.8 2.8A4 4 0 0 1 18 13h-5v8h-2v-8H6a4 4 0 0 1 1.5-7.2A4 4 0 0 1 12 3z")),
        "oak" to listOf(s("M3 11a4 4 0 0 1 3-6 4 4 0 0 1 6-2 4 4 0 0 1 6 2 4 4 0 0 1 3 6c0 2.5-3 3.5-6 3.5H6c-3 0-3-1-3-3.5zM12 14.5V21M9 21h6M12 18l-3-2.5M12 18l3-2.5")),
        "bare" to listOf(s("M12 21V10M12 16l-4-4M12 13l5-5M12 10l-3-4M12 10l2-4")),
        "mixed" to listOf(s("M7 3.5l3.5 5.5H9l3 4.5H2L5 9H3.5zM7 13.5V20M17 8a3.5 3.5 0 0 1 3.5 3.5A3.5 3.5 0 0 1 17 15a3.5 3.5 0 0 1-3.5-3.5A3.5 3.5 0 0 1 17 8zM17 15v5M2 20h20")),
        "rocks" to listOf(s("M2 6l20 15H2z"), s("M4 2l1.5 2M9 2.5l1.5 2M14 4l1.5 2"), s("M7 7l3-1.5 3 1.5 1 3-2 2.5-3.5-.5-1.5-2.5z", mask = true), s("M15.5 12.5l3-1.5 3 1.5.5 3-2 2.5-3.5-.5-1.5-2.5z", mask = true)),
        "treefall" to listOf(s("M12 4l5 7h-2.5l4 6H5.5l4-6H7zM12 17v3", turn = 35f), s("M3 21h18")),
        "drown" to listOf(s("M10 6.5a2 2 0 1 0 4 0a2 2 0 1 0 -4 0z"), s("M7.5 11l4.5-1.5 4.5 1.5M3 16c2-2 4-2 6 0s4 2 6 0 4-2 6 0M3 20c2-2 4-2 6 0s4 2 6 0 4-2 6 0")),
        "noswim" to listOf(s("M2.5 12a9.5 9.5 0 1 0 19 0a9.5 9.5 0 1 0 -19 0z"), s("M6.2 8.5a1.8 1.8 0 1 0 3.6 0a1.8 1.8 0 1 0 -3.6 0z", fill = true), s("M8.5 11l5 1.5 3-3.5M4.5 15.5c1.8-1.3 3.5-1.3 5.2 0s3.5 1.3 5.2 0 3.5-1.3 5.2 0M4.5 19c1.8-1.3 3.5-1.3 5.2 0"), s("M6.06 17.94L17.94 6.06", width = 2.2f)),
        "flood" to listOf(s("M5 11l7-6 7 6M7 10v3M17 10v3M3 14.5c2-1.5 4-1.5 6 0s4 1.5 6 0 4-1.5 6 0M3 18c2-1.5 4-1.5 6 0s4 1.5 6 0 4-1.5 6 0M3 21.5c2-1.5 4-1.5 6 0s4 1.5 6 0 4-1.5 6 0")),
        "warn" to listOf(s("M12 4l9 16H3zM12 10v4.5M12 17.2v.1")),
        "sun" to listOf(s("M8 12a4 4 0 1 0 8 0a4 4 0 1 0 -8 0z"), s("M12 2.5v3M12 18.5v3M2.5 12h3M18.5 12h3M5.3 5.3l2.1 2.1M16.6 16.6l2.1 2.1M18.7 5.3l-2.1 2.1M7.4 16.6l-2.1 2.1")),
        "overcast" to listOf(s("M6 8.5a3 3 0 1 0 6 0a3 3 0 1 0 -6 0z"), s("M9 2.5v1.2M3 8.5h1.2M4.8 4.3l.9.9M13.2 4.3l-.9.9M7 20a3.5 3.5 0 0 1 0-7 4.5 4.5 0 0 1 8.5 1A3 3 0 0 1 16 20z")),
        "cloud" to listOf(s("M7 19a4 4 0 0 1 0-8 5 5 0 0 1 9.5 1.5A3.3 3.3 0 0 1 17 19z")),
        "rain" to listOf(s("M7 15a4 4 0 0 1 0-8 5 5 0 0 1 9.5 1.5A3.3 3.3 0 0 1 17 15zM8 18l-1 3M12 18l-1 3M16 18l-1 3")),
        "storm" to listOf(s("M7 14a4 4 0 0 1 0-8 5 5 0 0 1 9.5 1.5A3.3 3.3 0 0 1 17 14zM12.5 14l-2.5 4h4l-2.5 4")),
        "snow" to listOf(s("M7 14a4 4 0 0 1 0-8 5 5 0 0 1 9.5 1.5A3.3 3.3 0 0 1 17 14zM8 17.5v.1M12 19v.1M16 17.5v.1M10 21v.1M14 21v.1")),
    )

    /** The filled style; a symbol with no entry here looks the same filled. */
    private val filledStyle: Map<String, List<Shape>> = mapOf(
        "pin" to listOf(s("M12 21s-6-5.5-6-10a6 6 0 0 1 12 0c0 4.5-6 10-6 10z", fill = true), s("M9.6 11a2.4 2.4 0 1 0 4.8 0a2.4 2.4 0 1 0 -4.8 0z", fill = true, width = 0f, bg = true)),
        "flag" to listOf(s("M6 21V3.5M6 4h11l-2 4 2 4H6z", fill = true)),
        "circle" to listOf(s("M5.5 12a6.5 6.5 0 1 0 13 0a6.5 6.5 0 1 0 -13 0z", fill = true)),
        "square" to listOf(s("M7 5.5h10a1.5 1.5 0 0 1 1.5 1.5v10a1.5 1.5 0 0 1 -1.5 1.5h-10a1.5 1.5 0 0 1 -1.5 -1.5v-10a1.5 1.5 0 0 1 1.5 -1.5z", fill = true)),
        "triangle" to listOf(s("M12 5l7.5 13h-15z", fill = true)),
        "star" to listOf(s("M12 3.5l2.6 5.6 6 .7-4.5 4.1 1.3 6-5.4-3.1-5.4 3.1 1.3-6L3.4 9.8l6-.7z", fill = true)),
        "bridge" to listOf(s("M2 7h20v10H17.2a5.2 5.2 0 0 0 -10.4 0H2z", fill = true)),
        "tap" to listOf(
            s("M10 3h6M13 3v4"), s("M5 7h11a3 3 0 0 1 3 3v2h-3v-2H5z", fill = true),
            s("M17.5 15.5c1.2 1.5 1.8 2.5 1.8 3.4a1.8 1.8 0 0 1 -3.6 0c0-.9.6-1.9 1.8-3.4z", fill = true),
        ),
        "tent" to listOf(s("M3 20L12 5l9 15z", fill = true), s("M10 20l2-5 2 5z", fill = true, width = 0f, bg = true)),
        "fire" to listOf(s("M12 3c1 4 5 5 5 10a5 5 0 0 1-10 0c0-2 1-3 2-4 0 2 1 3 2 3 0-4 1-6 1-9z", fill = true), s("M5 21h14")),
        "cave" to listOf(s("M3 20c0-9 4-14 9-14s9 5 9 14z", fill = true), s("M8 20c0-4 1.5-7 4-7s4 3 4 7z", fill = true, width = 0f, bg = true), s("M2 20h20")),
        "climb" to listOf(s("M3 20l7-12 5 8 2-3 4 7z", fill = true), s("M10 8V3l4 1.5-4 1.5", fill = true)),
        "conifer" to listOf(s("M12 3l6 8h-3l5 7H4l5-7H6z", fill = true), s("M12 18v3")),
        "round" to listOf(s("M12 3a4 4 0 0 1 3.8 2.8A4 4 0 0 1 18 13h-5v8h-2v-8H6a4 4 0 0 1 1.5-7.2A4 4 0 0 1 12 3z", fill = true)),
        "oak" to listOf(s("M3 11a4 4 0 0 1 3-6 4 4 0 0 1 6-2 4 4 0 0 1 6 2 4 4 0 0 1 3 6c0 2.5-3 3.5-6 3.5H6c-3 0-3-1-3-3.5z", fill = true), s("M12 14.5V21M9 21h6"), s("M12 18l-3-2.5M12 18l3-2.5", bg = true)),
        "mixed" to listOf(s("M7 3.5l3.5 5.5H9l3 4.5H2L5 9H3.5z", fill = true), s("M7 13.5V20"), s("M13.5 11.5a3.5 3.5 0 1 0 7 0a3.5 3.5 0 1 0 -7 0z", fill = true), s("M17 15v5M2 20h20")),
        "rocks" to listOf(s("M2 6l20 15H2z", fill = true), s("M4 2l1.5 2M9 2.5l1.5 2M14 4l1.5 2"), s("M7 7l3-1.5 3 1.5 1 3-2 2.5-3.5-.5-1.5-2.5zM15.5 12.5l3-1.5 3 1.5.5 3-2 2.5-3.5-.5-1.5-2.5z", fill = true, width = 1.2f, cut = true)),
        "treefall" to listOf(s("M12 4l5 7h-2.5l4 6H5.5l4-6H7z", fill = true, turn = 35f), s("M12 17v3", turn = 35f), s("M3 21h18")),
        "noswim" to listOf(s("M2.5 12a9.5 9.5 0 1 0 19 0a9.5 9.5 0 1 0 -19 0z", fill = true), s("M6.2 8.5a1.8 1.8 0 1 0 3.6 0a1.8 1.8 0 1 0 -3.6 0z", fill = true, bg = true), s("M8.5 11l5 1.5 3-3.5M4.5 15.5c1.8-1.3 3.5-1.3 5.2 0s3.5 1.3 5.2 0 3.5-1.3 5.2 0M4.5 19c1.8-1.3 3.5-1.3 5.2 0", bg = true), s("M6.06 17.94L17.94 6.06", width = 2.2f, bg = true)),
        "flood" to listOf(s("M5 11l7-6 7 6z", fill = true), s("M7 11v2M17 11v2M3 14.5c2-1.5 4-1.5 6 0s4 1.5 6 0 4-1.5 6 0M3 18c2-1.5 4-1.5 6 0s4 1.5 6 0 4-1.5 6 0M3 21.5c2-1.5 4-1.5 6 0s4 1.5 6 0 4-1.5 6 0")),
        "warn" to listOf(s("M12 4l9 16H3z", fill = true), s("M12 10v4.5M12 17.2v.1", width = 2f, bg = true)),
        "sun" to listOf(s("M7.5 12a4.5 4.5 0 1 0 9 0a4.5 4.5 0 1 0 -9 0z", fill = true), s("M12 2.5v3M12 18.5v3M2.5 12h3M18.5 12h3M5.3 5.3l2.1 2.1M16.6 16.6l2.1 2.1M18.7 5.3l-2.1 2.1M7.4 16.6l-2.1 2.1")),
        "overcast" to listOf(s("M6 8.5a3 3 0 1 0 6 0a3 3 0 1 0 -6 0z", fill = true), s("M9 2.5v1.2M3 8.5h1.2M4.8 4.3l.9.9M13.2 4.3l-.9.9"), s("M7 20a3.5 3.5 0 0 1 0-7 4.5 4.5 0 0 1 8.5 1A3 3 0 0 1 16 20z", fill = true, width = 1.2f, cut = true)),
        "cloud" to listOf(s("M7 19a4 4 0 0 1 0-8 5 5 0 0 1 9.5 1.5A3.3 3.3 0 0 1 17 19z", fill = true)),
        "rain" to listOf(s("M7 15a4 4 0 0 1 0-8 5 5 0 0 1 9.5 1.5A3.3 3.3 0 0 1 17 15z", fill = true), s("M8 18l-1 3M12 18l-1 3M16 18l-1 3")),
        "storm" to listOf(s("M7 14a4 4 0 0 1 0-8 5 5 0 0 1 9.5 1.5A3.3 3.3 0 0 1 17 14z", fill = true), s("M12.5 14l-2.5 4h4l-2.5 4", fill = true)),
        "snow" to listOf(s("M7 14a4 4 0 0 1 0-8 5 5 0 0 1 9.5 1.5A3.3 3.3 0 0 1 17 14z", fill = true), s("M8 17.5v.1M12 19v.1M16 17.5v.1M10 21v.1M14 21v.1", width = 2.4f)),
    )

    private val parsed = HashMap<String, List<Path>>()

    private fun list(key: String, filled: Boolean): List<Shape> =
        (if (filled) filledStyle[key] else null) ?: outlineStyle[key] ?: outlineStyle.getValue("pin")

    private fun paths(key: String, filled: Boolean): List<Path> = parsed.getOrPut(key + if (filled) "+" else "") {
        list(key, filled).map { PathParser().parsePathString(it.d).toPath() }
    }

    fun has(key: String) = outlineStyle.containsKey(key)

    /** Draws [key] into a square of [px] pixels at the scope's origin, in [colour]; [cutColour] is the colour behind it. */
    fun draw(scope: DrawScope, key: String, px: Float, colour: Color, cutColour: Color, filled: Boolean = false) {
        val shapes = list(key, filled)
        val ps = paths(key, filled)
        val u = px / 24f
        with(scope) {
            scale(u, u, Offset.Zero) {
                for (i in shapes.indices) {
                    val sh = shapes[i]
                    val style = Stroke(sh.width, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    val body: DrawScope.() -> Unit = {
                        val main = if (sh.bg) cutColour else colour
                        if (sh.mask) drawPath(ps[i], cutColour)
                        if (sh.cut) drawPath(ps[i], cutColour, style = style)
                        if (sh.fill) drawPath(ps[i], main)
                        if (!sh.cut && sh.width > 0f) drawPath(ps[i], main, style = style)
                    }
                    if (sh.turn != 0f) rotate(sh.turn, Offset(12f, 12f), body) else body()
                }
            }
        }
    }

    /** The symbol as Android paths with their style, for drawing straight onto the map canvas. */
    fun androidShapes(key: String, filled: Boolean = false): List<Pair<Shape, android.graphics.Path>> {
        val shapes = list(key, filled)
        val ps = paths(key, filled)
        return shapes.indices.map { shapes[it] to ps[it].asAndroidPath() }
    }
}
