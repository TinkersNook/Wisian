package tinkersnook.wisian

import android.util.Xml
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import org.xmlpull.v1.XmlPullParser

/**
 * A waypoint read from a GPX file, e.g. an OsmAnd favourite: [category] is its group (the GPX `type`), [colour] its ARGB
 * colour or 0, [icon] the app's own icon name and [background] its badge shape ("circle", "square"), both possibly empty.
 */
class Waypoint(
    val lat: Double, val lon: Double, val name: String, val notes: String, val category: String, val colour: Int,
    val icon: String = "", val background: String = "",
)

/** Reads waypoints from GPX files (OsmAnd favourites and most other apps' places) into the app's markers. */
object MarkerImport {
    private const val MAX = 5000
    const val SAME_PLACE_M = 3.0
    private val markerList = Regex("""<metadata>\s*<name>Markers_\d{4}-\d{2}-\d{2}(_\d+)?</name>""")

    /** True for OsmAnd's export of its recent map markers: a history of addresses and positions, not saved places. */
    fun isMarkerHistory(gpx: String): Boolean = markerList.containsMatchIn(gpx)

    /** The `wpt` entries of [gpx]; tracks and routes are ignored. Returns an empty list when the text is not GPX. */
    fun parse(gpx: String): List<Waypoint> {
        val out = ArrayList<Waypoint>()
        runCatching {
            val p = Xml.newPullParser()
            p.setInput(gpx.reader())
            var lat = 0.0; var lon = 0.0; var inWpt = false
            var name = ""; var notes = ""; var category = ""; var colour = 0; var icon = ""; var background = ""
            while (p.next() != XmlPullParser.END_DOCUMENT && out.size < MAX) {
                if (p.eventType == XmlPullParser.START_TAG) {
                    val tag = p.name.substringAfter(':')
                    when {
                        tag == "wpt" -> {
                            lat = p.getAttributeValue(null, "lat")?.toDoubleOrNull() ?: Double.NaN
                            lon = p.getAttributeValue(null, "lon")?.toDoubleOrNull() ?: Double.NaN
                            inWpt = true; name = ""; notes = ""; category = ""; colour = 0; icon = ""; background = ""
                        }
                        inWpt && tag == "name" -> name = p.nextText().trim()
                        inWpt && (tag == "desc" || (tag == "cmt" && notes.isEmpty())) -> notes = p.nextText().trim()
                        inWpt && tag == "type" -> category = p.nextText().trim()
                        inWpt && tag == "color" -> colour = parseColour(p.nextText())
                        inWpt && tag == "icon" -> icon = p.nextText().trim()
                        inWpt && tag == "background" -> background = p.nextText().trim()
                    }
                } else if (p.eventType == XmlPullParser.END_TAG && p.name.substringAfter(':') == "wpt" && inWpt) {
                    inWpt = false
                    if (!lat.isNaN() && !lon.isNaN() && lat in -90.0..90.0 && lon in -180.0..180.0) {
                        out.add(Waypoint(lat, lon, name, notes, category, colour, icon, background))
                    }
                }
            }
        }
        return out
    }

    private fun parseColour(text: String): Int {
        val t = text.trim().removePrefix("#")
        val v = t.toLongOrNull(16) ?: return 0
        return when (t.length) {
            6 -> (0xFF000000L or v).toInt()
            8 -> v.toInt()
            else -> 0
        }
    }

    // Words in an icon name (or, with no icon, the place's name) and the symbol each stands for, first match wins.
    private val symbolWords = listOf(
        "archery" to "archery", "bridge" to "bridge", "drinking_water" to "tap", "water_tap" to "tap", "tap" to "tap",
        "camp" to "tent", "picnic" to "food", "restaurant" to "food", "cafe" to "food", "food" to "food",
        "firepit" to "fire", "fire" to "fire", "cycling" to "bike", "bicycle" to "bike", "mtb" to "mtb",
        "cave" to "cave", "climb" to "climb", "danger" to "warn", "warning" to "warn", "flag" to "flag", "star" to "star",
        "conifer" to "conifer", "tree" to "round", "viewpoint" to "pin",
    )

    /** The symbol for a waypoint with the app icon [icon], or, when that is empty, for one called [name]; "pin" when nothing fits. */
    fun symbolFor(icon: String, name: String): String {
        val text = icon.ifEmpty { name }.lowercase()
        val whole = if (icon.isNotEmpty()) text else text.split(Regex("[^a-z]+")).joinToString(" ", " ", " ")
        for ((word, glyph) in symbolWords) {
            val hit = if (icon.isNotEmpty()) text.contains(word) else whole.contains(" $word ") || whole.contains(" ${word}s ")
            if (hit) return glyph
        }
        return "pin"
    }

    /** White or near-black, whichever reads better on [background]. */
    private fun symbolOn(background: Int): Int {
        fun lin(c: Int): Double { val v = c / 255.0; return if (v <= 0.03928) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4) }
        val l = 0.2126 * lin((background shr 16) and 0xFF) + 0.7152 * lin((background shr 8) and 0xFF) + 0.0722 * lin(background and 0xFF)
        return if (l > 0.35) 0xFF212121.toInt() else Markers.WHITE
    }

    /**
     * Adds [points] as markers and returns how many were added. A waypoint within a few metres of an existing marker is
     * skipped, so markers already there, and any edited since, are never changed. A category becomes a group: it joins an
     * existing group of that name, or starts one looking as the file said.
     */
    fun add(points: List<Waypoint>): Int {
        val made = ArrayList<Marker>()
        var seq = 0L
        fun near(m: Marker, w: Waypoint) = distanceM(m.lat, m.lon, w.lat, w.lon) < SAME_PLACE_M
        for (w in points) {
            if (Markers.list.any { near(it, w) } || made.any { near(it, w) }) continue
            // A category joins the group of that name, whether saved before or made earlier in this file.
            val look = if (w.category.isEmpty()) null else Markers.groupLook(w.category) ?: made.firstOrNull { it.group == w.category }
            val background = if (w.colour != 0) w.colour else 0xFF1E88E5.toInt()
            val base = Markers.newAt(w.lat, w.lon).copy(id = System.currentTimeMillis() * 1000 + seq++, name = w.name, notes = w.notes, group = w.category)
            made.add(
                if (look != null) base.copy(glyph = look.glyph, colour = look.colour, shape = look.shape, background = look.background, filled = look.filled)
                else base.copy(
                    glyph = symbolFor(w.icon, w.name), shape = if (w.background == "square") "square" else "circle",
                    background = background, colour = symbolOn(background), filled = false,
                )
            )
        }
        Markers.commitAll(made)
        return made.size
    }

    fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dn = (lat2 - lat1) * 111320.0
        val de = (lon2 - lon1) * 111320.0 * cos(Math.toRadians((lat1 + lat2) / 2))
        return hypot(dn, de)
    }
}
