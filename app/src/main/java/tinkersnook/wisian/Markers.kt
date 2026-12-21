package tinkersnook.wisian

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.cos

/**
 * A place the person marked on the map. [glyph] is a key of [Glyphs] drawn in [colour] (ARGB); [shape] is the badge it
 * sits in (one of [MarkerArt.SHAPES]) and [background] the badge's ARGB colour, unused when the shape is "none". [filled]
 * draws the symbol solid rather than as an outline. A marker in a [group] shares its symbol, colours and badge with the
 * group's other markers; an empty [group] means none.
 */
data class Marker(
    val id: Long,
    val lat: Double,
    val lon: Double,
    val name: String = "",
    val notes: String = "",
    val glyph: String = "pin",
    val colour: Int = Markers.WHITE,
    val shape: String = "pin",
    val background: Int = Markers.COLOURS[0],
    val filled: Boolean = false,
    val group: String = "",
) {
    /** The name, or the symbol's name when none was given. */
    fun title(): String = name.ifBlank { Glyphs.names[glyph] ?: "Marker" }
}

/** The person's map markers, kept in a file in the app's own storage so they work offline. */
object Markers {
    const val WHITE = 0xFFFFFFFF.toInt()
    /** The colours offered for symbols and backgrounds, before a custom one. */
    val SWATCHES = intArrayOf(0xFFE53935.toInt(), 0xFFFB8C00.toInt(), 0xFFFDD835.toInt(), 0xFF43A047.toInt(), 0xFF00ACC1.toInt(), 0xFF1E88E5.toInt(), 0xFF8E24AA.toInt(), 0xFF8D6E63.toInt(), WHITE, 0xFF212121.toInt())
    val COLOURS = intArrayOf(0xFFE53935.toInt(), 0xFFFB8C00.toInt(), 0xFFFDD835.toInt(), 0xFF43A047.toInt(), 0xFF00ACC1.toInt(), 0xFF1E88E5.toInt(), 0xFF8E24AA.toInt(), 0xFF8D6E63.toInt())
    private const val METRES_PER_DEGREE = 111320.0
    private const val FILE = "markers.json"
    private const val HIDDEN_FILE = "markers_hidden.json"

    val list = mutableStateListOf<Marker>()
    /** The marker whose details are showing. */
    var selected by mutableStateOf<Long?>(null)
    /** The marker being edited: a new one until it is saved. */
    var draft by mutableStateOf<Marker?>(null)
    /** Markers left off the map, by id. */
    var hidden by mutableStateOf<Set<Long>>(emptySet())
        private set
    private var loaded = false

    private fun file() = File(MapStore.appContext().filesDir, FILE)
    private fun hiddenFile() = File(MapStore.appContext().filesDir, HIDDEN_FILE)

    @Synchronized
    fun load() {
        if (loaded) return
        loaded = true
        runCatching { JSONArray(hiddenFile().readText()) }.getOrNull()?.let { a -> hidden = (0 until a.length()).map { a.getLong(it) }.toSet() }
        val text = runCatching { file().readText() }.getOrNull() ?: return
        fromJson(text, replace = true)
    }

    private fun save() {
        val text = toJson()
        Thread { runCatching { file().writeText(text) } }.start()
    }

    /** The markers as JSON; only those with an id in [only] when given. */
    fun toJson(only: Set<Long>? = null): String = JSONArray().also { a ->
        for ((id, lat, lon, name, notes, glyph, colour, shape, background, filled, group) in list) if (only == null || id in only) a.put(JSONObject().put("id", id).put("lat", lat).put("lon", lon).put("name", name).put("notes", notes).put("glyph", glyph).put("colour", colour).put("shape", shape).put("bg", background).put("filled", filled).put("group", group))
    }.toString()

    /** Reads markers from [text]; with [replace] the current ones are dropped, otherwise only unseen ids are added. */
    fun fromJson(text: String, replace: Boolean) {
        val items = parseJson(text) ?: return
        if (replace) list.clear()
        for (m in items) if (list.none { it.id == m.id }) list.add(m)
        if (!replace) save()
    }

    /**
     * Adds the markers in [text] sent by another phone and returns how many were added. Nothing here is changed: a place
     * within a few metres of an existing marker is skipped, and a marker whose group already exists takes that group's look.
     */
    fun receive(text: String): Int {
        val incoming = parseJson(text) ?: return 0
        val made = ArrayList<Marker>()
        var seq = 0L
        for (m in incoming) {
            if (list.any { MarkerImport.distanceM(it.lat, it.lon, m.lat, m.lon) < MarkerImport.SAME_PLACE_M } ||
                made.any { MarkerImport.distanceM(it.lat, it.lon, m.lat, m.lon) < MarkerImport.SAME_PLACE_M }) continue
            val look = if (m.group.isEmpty()) null else groupLook(m.group) ?: made.firstOrNull { it.group == m.group }
            val fresh = m.copy(id = System.currentTimeMillis() * 1000 + seq++)
            made.add(if (look != null) fresh.copy(glyph = look.glyph, colour = look.colour, shape = look.shape, background = look.background, filled = look.filled) else fresh)
        }
        commitAll(made)
        return made.size
    }

    private fun parseJson(text: String): List<Marker>? {
        val a = runCatching { JSONArray(text) }.getOrNull() ?: return null
        return (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            if (!o.has("lat") || !o.has("lon")) return@mapNotNull null
            val glyph = o.optString("glyph", "pin").takeIf { Glyphs.has(it) } ?: "pin"
            // Markers saved before shapes existed were a coloured pin with a white symbol.
            val m = if (o.has("shape")) Marker(0, 0.0, 0.0, "", "", glyph, o.optInt("colour", WHITE), o.optString("shape", "pin").takeIf { it in MarkerArt.SHAPES } ?: "pin", o.optInt("bg", COLOURS[0]))
            else Marker(0, 0.0, 0.0, "", "", glyph, WHITE, "pin", o.optInt("colour", COLOURS[0]))
            m.copy(filled = o.optBoolean("filled", false), group = o.optString("group").trim(), id = o.optLong("id", System.nanoTime() + i), lat = o.getDouble("lat"), lon = o.getDouble("lon"), name = o.optString("name"), notes = o.optString("notes"))
        }
    }

    /** The markers that are drawn on the map. */
    fun shown(): List<Marker> = if (NavRuntime.showMarkers) list.filter { it.id !in hidden } else emptyList()

    /** Shows or hides the markers with these ids. */
    fun setShown(ids: Collection<Long>, on: Boolean) {
        hidden = if (on) hidden - ids.toSet() else hidden + ids
        saveHidden()
    }

    private fun saveHidden() {
        val text = JSONArray().also { a -> hidden.forEach { a.put(it) } }.toString()
        Thread { runCatching { hiddenFile().writeText(text) } }.start()
    }

    /** Renames a group for all its markers; false when the name is empty or already a group. */
    fun renameGroup(old: String, new: String): Boolean {
        val name = new.trim()
        if (name.isEmpty() || (name != old && name in groups())) return false
        for (k in list.indices) if (list[k].group == old) list[k] = list[k].copy(group = name)
        save()
        return true
    }

    /** Removes a group: its markers keep their look outside any group, or are deleted too. */
    fun removeGroup(group: String, deleteMarkers: Boolean) {
        if (deleteMarkers) {
            val ids = list.filter { it.group == group }.map { it.id }.toSet()
            list.removeAll { it.group == group }
            if (selected in ids) selected = null
            if (ids.isNotEmpty()) { hidden = hidden - ids; saveHidden() }
        } else {
            for (k in list.indices) if (list[k].group == group) list[k] = list[k].copy(group = "")
        }
        save()
    }

    fun newAt(lat: Double, lon: Double) = Marker(System.currentTimeMillis(), lat, lon)

    /** The names of the saved groups, in alphabetical order. */
    fun groups(): List<String> = list.map { it.group }.filter { it.isNotEmpty() }.distinct().sortedBy { it.lowercase() }

    /** A marker that carries the look of [group], or null when no marker is in it. */
    fun groupLook(group: String): Marker? = if (group.isEmpty()) null else list.firstOrNull { it.group == group }

    /** Stores the edited marker, replacing the one with the same id; the rest of its group takes on its look. */
    fun commit(m: Marker) {
        put(m)
        save()
    }

    /** Stores several markers with a single save to the file. */
    fun commitAll(markers: List<Marker>) {
        for (m in markers) put(m)
        save()
    }

    private fun put(m: Marker) {
        val i = list.indexOfFirst { it.id == m.id }
        if (i >= 0) list[i] = m else list.add(m)
        if (m.group.isNotEmpty()) {
            for (k in list.indices) {
                val o = list[k]
                if (o.group == m.group && o.id != m.id) list[k] = o.copy(glyph = m.glyph, colour = m.colour, shape = m.shape, background = m.background, filled = m.filled)
            }
        }
    }

    fun delete(id: Long) {
        list.removeAll { it.id == id }
        if (selected == id) selected = null
        if (id in hidden) { hidden = hidden - id; saveHidden() }
        save()
    }

    fun find(id: Long?): Marker? = if (id == null) null else list.firstOrNull { it.id == id }

    /** Where [m] is on a map view [w] x [h] pixels with [pixelsPerMetre] (track scale), centred on the view position. */
    fun toScreen(m: Marker, w: Float, h: Float, pixelsPerMetre: Float) = pointToScreen(m.lat, m.lon, w, h, pixelsPerMetre)

    /** Where the point [lat], [lon] is on the same view. */
    fun pointToScreen(lat: Double, lon: Double, w: Float, h: Float, pixelsPerMetre: Float): androidx.compose.ui.geometry.Offset {
        val k = if (NavRuntime.anchorValid) NavRuntime.mapK else 1.0
        val east = (lon - NavRuntime.viewLon) * METRES_PER_DEGREE * cos(Math.toRadians(NavRuntime.viewLat))
        val north = (lat - NavRuntime.viewLat) * METRES_PER_DEGREE
        return androidx.compose.ui.geometry.Offset(w / 2 + (east / k).toFloat() * pixelsPerMetre, h / 2 - (north / k).toFloat() * pixelsPerMetre)
    }

    /** The latitude and longitude under the screen point ([x], [y]); the inverse of [toScreen]. */
    fun fromScreen(x: Float, y: Float, w: Float, h: Float, pixelsPerMetre: Float): Pair<Double, Double> {
        val k = if (NavRuntime.anchorValid) NavRuntime.mapK else 1.0
        val east = (x - w / 2) / pixelsPerMetre * k
        val north = -(y - h / 2) / pixelsPerMetre * k
        val lat = NavRuntime.viewLat + north / METRES_PER_DEGREE
        val lon = NavRuntime.viewLon + east / (METRES_PER_DEGREE * cos(Math.toRadians(NavRuntime.viewLat)))
        return Pair(lat, lon)
    }

    /** Text for sharing: name, notes, coordinates and a map link anyone can open. */
    fun shareText(m: Marker): String {
        val c = "%.6f, %.6f".format(m.lat, m.lon)
        val grid = tinkersnook.wisian.engine.GridRef.format(m.lat, m.lon)?.let { "Map reference: $it" }.orEmpty()
        return listOf(m.title(), m.notes, c, grid, "https://www.openstreetmap.org/?mlat=%.6f&mlon=%.6f#map=17/%.6f/%.6f".format(m.lat, m.lon, m.lat, m.lon))
            .filter { it.isNotBlank() }.joinToString("\n")
    }
}
