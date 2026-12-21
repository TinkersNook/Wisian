package tinkersnook.wisian

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject
import java.io.File

/**
 * How each saved route is drawn and which group it is in, kept in the app's own storage. Routes are keyed by file name.
 * A route in a group shares the group's look; otherwise it has its own, or a default picked from its name.
 */
object RouteBook {
    /** Colour (ARGB) and thickness level (0 thin, 1 medium, 2 thick). */
    data class Look(val colour: Int, val width: Int)

    private class Entry(var look: Look, var group: String)

    private val DEFAULT_COLOURS = intArrayOf(0xFF0072B2.toInt(), 0xFFE69F00.toInt(), 0xFF009E73.toInt(), 0xFFCC79A7.toInt(), 0xFFD55E00.toInt(), 0xFF56B4E9.toInt(), 0xFFF0E442.toInt())
    private const val FILE = "route_styles.json"

    private val routes = HashMap<String, Entry>()
    private val groups = LinkedHashMap<String, Look>()
    private var loaded = false

    /** Bumped on every change, so screens and the map redraw. */
    var tick by mutableIntStateOf(0)
        private set

    private fun file() = File(MapStore.appContext().filesDir, FILE)

    @Synchronized
    fun load() {
        if (loaded) return
        loaded = true
        val o = runCatching { JSONObject(file().readText()) }.getOrNull() ?: return
        o.optJSONObject("groups")?.let { g -> for (k in g.keys()) groups[k] = readLook(g.getJSONObject(k)) }
        o.optJSONObject("routes")?.let { r ->
            for (k in r.keys()) {
                val e = r.getJSONObject(k)
                routes[k] = Entry(readLook(e), e.optString("group"))
            }
        }
        tick++
    }

    private fun readLook(o: JSONObject) = Look(o.optInt("colour"), o.optInt("width", 1).coerceIn(0, 2))

    private fun JSONObject.putLook(l: Look): JSONObject = put("colour", l.colour).put("width", l.width)

    private fun changed() {
        val o = JSONObject()
        o.put("groups", JSONObject().also { g -> for ((k, v) in groups) g.put(k, JSONObject().putLook(v)) })
        o.put("routes", JSONObject().also { r -> for ((k, v) in routes) r.put(k, JSONObject().putLook(v.look).put("group", v.group)) })
        runCatching { file().writeText(o.toString()) }
        tick++
    }

    private fun defaultLook(route: String) =
        Look(DEFAULT_COLOURS[(route.hashCode() and 0x7FFFFFFF) % DEFAULT_COLOURS.size], 1)

    fun defaultColour(route: String): Int = defaultLook(route).colour

    @Synchronized
    fun groupOf(route: String): String = routes[route]?.group?.takeIf { it in groups } ?: ""

    /** The look a route is drawn with: its group's, else its own, else a default. */
    @Synchronized
    fun look(route: String): Look = groups[groupOf(route)] ?: routes[route]?.look ?: defaultLook(route)

    @Synchronized
    fun groupLook(group: String): Look? = groups[group]

    @Synchronized
    fun groupNames(): List<String> = groups.keys.sortedBy { it.lowercase() }

    /** Sets the look of [route], or of its group when it has one. */
    @Synchronized
    fun setLook(route: String, look: Look) {
        val g = groupOf(route)
        if (g.isNotEmpty()) groups[g] = look else routes.getOrPut(route) { Entry(look, "") }.look = look
        changed()
    }

    @Synchronized
    fun setGroupLook(group: String, look: Look) {
        if (group in groups) { groups[group] = look; changed() }
    }

    /** Puts [route] in [group] (made from the route's current look when new); an empty [group] takes it out, keeping the look it had. */
    @Synchronized
    fun assign(route: String, group: String) {
        val current = look(route)
        val e = routes.getOrPut(route) { Entry(current, "") }
        if (group.isEmpty()) {
            e.look = current
            e.group = ""
        } else {
            if (group !in groups) groups[group] = current
            e.group = group
        }
        changed()
    }

    /** Removes [group]; its routes keep the look it gave them, outside any group. */
    @Synchronized
    fun removeGroup(group: String) {
        val look = groups[group] ?: return
        for (e in routes.values) if (e.group == group) { e.group = ""; e.look = look }
        groups.remove(group)
        changed()
    }

    @Synchronized
    fun renameGroup(old: String, new: String): Boolean {
        val name = new.trim()
        if (name.isEmpty() || (name != old && name in groups)) return false
        val look = groups.remove(old) ?: return false
        groups[name] = look
        for (e in routes.values) if (e.group == old) e.group = name
        changed()
        return true
    }

    @Synchronized
    fun renameRoute(old: String, new: String) {
        routes.remove(old)?.let { routes[new] = it }
        changed()
    }

    @Synchronized
    fun forget(route: String) {
        if (routes.remove(route) != null) changed()
    }
}
