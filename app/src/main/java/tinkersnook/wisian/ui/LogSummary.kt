package tinkersnook.wisian.ui

import kotlin.math.max
import org.json.JSONObject
import java.io.File
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** One logged GNSS fix. [simulated] fixes were hidden from the engine during a simulated outage. */
class TrackFix(val lat: Double, val lon: Double, val simulated: Boolean)

/**
 * What a log file shows at a glance. An outage is a stretch of 3 s or more without a usable GNSS fix,
 * real or simulated. [segments] covers the whole log as (fraction of duration, is outage), for the timeline bar.
 * [track] is the logged GNSS fixes in order, thinned for drawing. [sensorsOff] lists sensors switched off when
 * the log started.
 */
class LogSummary(
    val distanceM: Double?,
    val outages: Int,
    val blindS: Long,
    val segments: List<Pair<Float, Boolean>>,
    val track: List<TrackFix>,
    val sensorsOff: List<String>,
    val plannedName: String? = null,                          // where Directions was taking the traveller, when kept with the log
    val plannedMode: String? = null,
    val plannedRetrace: Boolean = false,
    val planned: List<Pair<Double, Double>> = emptyList(),    // the planned route
    val mode: String? = null,                                 // travel mode the log was recorded in
)

object LogSummaries {
    private const val OUTAGE_GAP_MS = 3000L
    private const val MAX_TRACK_FIXES = 1500
    private val cache = HashMap<String, LogSummary?>()

    @Synchronized
    fun get(file: File): LogSummary? {
        val key = file.name + ":" + file.length()
        if (cache.containsKey(key)) return cache[key]
        val summary = runCatching { parse(file) }.getOrNull()
        cache[key] = summary
        return summary
    }

    private fun timeOf(line: String): Long? {
        val i = line.indexOf("\"t\":")
        if (i < 0) return null
        var j = i + 4
        val start = j
        while (j < line.length && line[j].isDigit()) j++
        return line.substring(start, j).toLongOrNull()
    }

    private fun parse(file: File): LogSummary? {
        var first = -1L
        var last = -1L
        val fixes = ArrayList<DoubleArray>()   // t (ms), lat, lon, simulated (0 or 1)
        val off = ArrayList<String>()
        var plannedName: String? = null
        var plannedMode: String? = null
        var plannedRetrace = false
        var planned: List<Pair<Double, Double>> = emptyList()
        var mode: String? = null
        file.forEachLine { line ->
            if (line.contains("\"k\":\"header\"")) {
                val header = runCatching { JSONObject(line) }.getOrNull()
                mode = header?.optString("mode")?.ifEmpty { null }
                val array = header?.optJSONArray("sensorsOff")
                if (array != null) for (i in 0 until array.length()) off.add(array.getString(i))
                return@forEachLine
            }
            if (line.contains("\"what\":\"directions\"")) {
                // The last one wins: a new route replaces the one before it.
                runCatching {
                    val v = JSONObject(line).getJSONObject("value")
                    val route = v.getJSONArray("route")
                    planned = List(route.length()) { val p = route.getJSONArray(it); Pair(p.getDouble(0), p.getDouble(1)) }
                    plannedName = v.optString("name").ifEmpty { null }
                    plannedMode = v.optString("mode").ifEmpty { null }
                    plannedRetrace = v.optBoolean("retrace", false)
                }
            }
            val t = timeOf(line) ?: return@forEachLine
            if (first < 0) first = t
            last = t
            if (line.contains("\"k\":\"gnss\"")) {
                val o = JSONObject(line)
                if (o.optInt("valid", 0) != 0) {
                    fixes.add(doubleArrayOf(t.toDouble(), o.getDouble("lat"), o.getDouble("lon"), if (o.has("sim")) 1.0 else 0.0))
                }
            }
        }
        if (first !in 0..<last) return null
        val total = (last - first).toDouble()

        // Only fixes the engine could use count as GNSS coverage.
        val usable = fixes.filter { it[3] == 0.0 }
        val segments = ArrayList<Pair<Float, Boolean>>()
        var outages = 0
        var blindMs = 0L
        fun add(fromMs: Long, toMs: Long, outage: Boolean) {
            if (toMs <= fromMs) return
            segments.add(Pair(((toMs - fromMs) / total).toFloat(), outage))
            if (outage) {
                outages++
                blindMs += toMs - fromMs
            }
        }
        if (usable.isEmpty()) {
            add(first, last, true)
        } else {
            var cursor = first
            for (f in usable) {
                val t = f[0].toLong()
                add(cursor, t, t - cursor >= OUTAGE_GAP_MS)
                cursor = t
            }
            add(cursor, last, last - cursor >= OUTAGE_GAP_MS)
        }

        var distance = 0.0
        for (i in 1 until fixes.size) distance += metres(fixes[i - 1], fixes[i])

        val step = max(1, fixes.size / MAX_TRACK_FIXES)
        val track = ArrayList<TrackFix>()
        for (i in fixes.indices step step) track.add(TrackFix(fixes[i][1], fixes[i][2], fixes[i][3] != 0.0))
        return LogSummary(
            distanceM = if (fixes.size >= 2) distance else null,
            outages = outages,
            blindS = blindMs / 1000,
            segments = segments,
            track = track,
            sensorsOff = off,
            plannedName = plannedName, plannedMode = plannedMode, plannedRetrace = plannedRetrace, planned = planned,
            mode = mode,
        )
    }

    private fun metres(a: DoubleArray, b: DoubleArray): Double {
        val r = 6371000.0
        val p1 = Math.toRadians(a[1])
        val p2 = Math.toRadians(b[1])
        val dp = p2 - p1
        val dl = Math.toRadians(b[2] - a[2])
        val h = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * r * atan2(sqrt(h), sqrt(1 - h))
    }

    private fun coord(v: Double) = String.format(java.util.Locale.US, "%.7f", v)

    /** The logged fixes of a file as a KML path (Google Earth, Google My Maps), or null if there are none. */
    fun toKml(file: File): String? {
        val summary = get(file) ?: return null
        if (summary.track.isEmpty()) return null
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<kml xmlns=\"http://www.opengis.net/kml/2.2\"><Document>\n")
        sb.append("<name>").append(file.nameWithoutExtension).append("</name>\n<Placemark><name>").append(file.nameWithoutExtension)
            .append("</name><LineString><tessellate>1</tessellate><coordinates>\n")
        for (f in summary.track) sb.append(coord(f.lon)).append(',').append(coord(f.lat)).append(",0\n")
        sb.append("</coordinates></LineString></Placemark>\n</Document></kml>\n")
        return sb.toString()
    }

    /** The logged fixes of a file as a GeoJSON line (QGIS, geojson.io), or null if there are none. */
    fun toGeoJson(file: File): String? {
        val summary = get(file) ?: return null
        if (summary.track.isEmpty()) return null
        val sb = StringBuilder()
        sb.append("{\"type\":\"Feature\",\"properties\":{\"name\":\"").append(file.nameWithoutExtension)
            .append("\"},\"geometry\":{\"type\":\"LineString\",\"coordinates\":[")
        summary.track.forEachIndexed { i, f ->
            if (i > 0) sb.append(',')
            sb.append('[').append(coord(f.lon)).append(',').append(coord(f.lat)).append(']')
        }
        sb.append("]}}\n")
        return sb.toString()
    }

    /** The logged fixes of a file as a GPX track, or null if there are none. */
    fun toGpx(file: File): String? {
        val summary = get(file) ?: return null
        if (summary.track.isEmpty()) return null
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append("<gpx version=\"1.1\" creator=\"Wisian\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
        sb.append("<trk><name>").append(file.nameWithoutExtension).append("</name><trkseg>\n")
        for (f in summary.track) {
            sb.append("<trkpt lat=\"").append(String.format(java.util.Locale.US, "%.7f", f.lat))
                .append("\" lon=\"").append(String.format(java.util.Locale.US, "%.7f", f.lon)).append("\"/>\n")
        }
        sb.append("</trkseg></trk>\n</gpx>\n")
        return sb.toString()
    }
}

fun durationText(seconds: Long): String {
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    val s = seconds % 60
    return if (h > 0) "%dh %02dm".format(h, m) else "%d:%02d".format(m, s)
}
