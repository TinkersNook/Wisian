package tinkersnook.wisian

import tinkersnook.wisian.ui.Routes
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Saved routes packed for another phone with their group, colour and thickness, and unpacked on arrival. */
object RouteShare {
    private fun dir(): File {
        val c = MapStore.appContext()
        return (c.getExternalFilesDir("routes") ?: File(c.filesDir, "routes")).also { it.mkdirs() }
    }

    /** The saved route files, by name. */
    fun files(): List<File> = dir().listFiles { f -> f.extension == "gpx" }?.sortedBy { it.name.lowercase() } ?: emptyList()

    fun toJson(names: Collection<String>): String {
        RouteBook.load()
        return JSONArray().also { a ->
            for (name in names) {
                val f = File(dir(), name)
                if (!f.isFile) continue
                val look = RouteBook.look(name)
                a.put(JSONObject().put("name", name).put("group", RouteBook.groupOf(name)).put("colour", look.colour).put("width", look.width).put("gpx", f.readText()))
            }
        }.toString()
    }

    private fun signature(lines: List<List<Pair<Double, Double>>>) = Triple(lines.size, lines.sumOf { it.size }, lines.first().first())

    /**
     * Saves the routes in [text] and returns how many were new. A route already saved (same line) is skipped, and a clashing
     * name gets a number, so nothing here is overwritten. A route whose group already exists takes that group's look.
     */
    fun receive(text: String): Int {
        val a = runCatching { JSONArray(text) }.getOrNull() ?: return 0
        RouteBook.load()
        val have = files().mapNotNull { f -> Routes.segments(runCatching { f.readText() }.getOrDefault("")).takeIf { it.isNotEmpty() }?.let { signature(it) } }.toMutableList()
        var added = 0
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            val gpx = o.optString("gpx")
            val lines = Routes.segments(gpx)
            if (lines.isEmpty() || signature(lines) in have) continue
            val base = File(o.optString("name", "Route")).nameWithoutExtension.ifBlank { "Route" }
            var file = File(dir(), "$base.gpx")
            var n = 2
            while (file.exists()) file = File(dir(), "$base ($n).gpx").also { n++ }
            file.writeText(gpx)
            have.add(signature(lines))
            RouteBook.setLook(file.name, RouteBook.Look(o.optInt("colour", RouteBook.defaultColour(file.name)), o.optInt("width", 1).coerceIn(0, 2)))
            val group = o.optString("group").trim()
            if (group.isNotEmpty()) RouteBook.assign(file.name, group)
            added++
        }
        if (added > 0) NavRuntime.routesTick++
        return added
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    /** A GPX document holding [markers] as waypoints (group as the type) and the saved routes [names] as tracks. */
    fun toGpx(markers: List<Marker>, names: Collection<String>): String {
        val sb = StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<gpx version=\"1.1\" creator=\"Wisian\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
        for (m in markers) {
            sb.append("<wpt lat=\"%.7f\" lon=\"%.7f\"><name>".format(java.util.Locale.US, m.lat, m.lon)).append(esc(m.title())).append("</name>")
            if (m.notes.isNotBlank()) sb.append("<desc>").append(esc(m.notes)).append("</desc>")
            if (m.group.isNotEmpty()) sb.append("<type>").append(esc(m.group)).append("</type>")
            sb.append("</wpt>\n")
        }
        for (name in names) {
            val f = File(dir(), name)
            if (!f.isFile) continue
            val text = runCatching { f.readText() }.getOrDefault("")
            // Saved routes are already in this app's GPX layout, so the track is copied as it is.
            val start = text.indexOf("<trk>")
            val end = text.lastIndexOf("</trk>")
            if (start in 0..<end) sb.append(text, start, end + 6).append('\n')
            else Routes.segments(text).takeIf { it.isNotEmpty() }?.let { sb.append(Routes.segmentsToGpx(f.nameWithoutExtension, it).substringAfter("<trk>").substringBeforeLast("</gpx>").let { t -> "<trk>$t" }) }
        }
        return sb.append("</gpx>\n").toString()
    }
}
