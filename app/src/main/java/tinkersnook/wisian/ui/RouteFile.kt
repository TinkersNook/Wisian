package tinkersnook.wisian.ui

import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sqrt

/** A saved route: a named line of points, kept as a GPX file so other apps can read it. */
class RouteInfo(val file: File, val name: String, val points: Int, val lengthM: Double)

object Routes {
    private const val MIN_SPACING_M = 4.0

    /** Drops points closer than a few metres to the last kept one; the first and last always stay. */
    fun thin(points: List<Pair<Double, Double>>): List<Pair<Double, Double>> {
        if (points.size < 3) return points
        val out = ArrayList<Pair<Double, Double>>()
        out.add(points.first())
        for (i in 1 until points.size - 1) {
            val last = out.last()
            val k = cos(Math.toRadians(last.first))
            if (hypot((points[i].first - last.first) * 111320.0, (points[i].second - last.second) * 111320.0 * k) >= MIN_SPACING_M) out.add(points[i])
        }
        out.add(points.last())
        return out
    }

    /** Drops points that lie within [tolM] metres of the line between the points kept either side, so long routes draw fast. */
    fun simplify(p: List<Pair<Double, Double>>, tolM: Double): List<Pair<Double, Double>> {
        val n = p.size
        if (n < 3) return p
        val k = cos(Math.toRadians(p[n / 2].first))
        val x = DoubleArray(n) { p[it].second * 111320.0 * k }
        val y = DoubleArray(n) { p[it].first * 111320.0 }
        val keep = BooleanArray(n)
        keep[0] = true; keep[n - 1] = true
        val stack = java.util.ArrayDeque<IntArray>()
        stack.add(intArrayOf(0, n - 1))
        while (stack.isNotEmpty()) {
            val (a, b) = stack.removeLast()
            val dx = x[b] - x[a]; val dy = y[b] - y[a]
            val len = sqrt(dx * dx + dy * dy)
            var far = -1.0; var at = -1
            for (i in a + 1 until b) {
                val d = if (len == 0.0) hypot(x[i] - x[a], y[i] - y[a]) else abs(dy * (x[i] - x[a]) - dx * (y[i] - y[a])) / len
                if (d > far) { far = d; at = i }
            }
            if (far > tolM && at > 0) { keep[at] = true; stack.add(intArrayOf(a, at)); stack.add(intArrayOf(at, b)) }
        }
        return p.filterIndexed { i, _ -> keep[i] }
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    fun toGpx(name: String, points: List<Pair<Double, Double>>): String = segmentsToGpx(name, listOf(points))

    /** A GPX document with one track holding a segment per line in [segments]. */
    fun segmentsToGpx(name: String, segments: List<List<Pair<Double, Double>>>): String {
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append("<gpx version=\"1.1\" creator=\"Wisian\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
        sb.append("<trk><name>").append(esc(name)).append("</name>\n")
        for (seg in segments) {
            sb.append("<trkseg>\n")
            for ((lat, lon) in seg) sb.append(String.format(Locale.US, "<trkpt lat=\"%.7f\" lon=\"%.7f\"/>\n", lat, lon))
            sb.append("</trkseg>\n")
        }
        sb.append("</trk>\n</gpx>\n")
        return sb.toString()
    }

    private val pointPattern = Regex("""<(?:trkpt|rtept)\s+lat="([-0-9.]+)"\s+lon="([-0-9.]+)"""")
    private val namePattern = Regex("""<name>(.*?)</name>""")
    private val trackSegment = Regex("""<trkseg>(.*?)</trkseg>""", RegexOption.DOT_MATCHES_ALL)
    private val routeLine = Regex("""<rte>(.*?)</rte>""", RegexOption.DOT_MATCHES_ALL)

    private fun pointsOf(block: String): List<Pair<Double, Double>> =
        pointPattern.findAll(block).mapNotNull {
            val lat = it.groupValues[1].toDoubleOrNull()
            val lon = it.groupValues[2].toDoubleOrNull()
            if (lat != null && lon != null) Pair(lat, lon) else null
        }.toList()

    /**
     * The lines in a GPX document, one per track segment. Route points (an app's planned line, which OsmAnd stores beside
     * the recorded track) are used only when there are no track points. Lines of fewer than two points are dropped.
     */
    fun segments(text: String): List<List<Pair<Double, Double>>> {
        val tracks = trackSegment.findAll(text).map { pointsOf(it.groupValues[1]) }.filter { it.size >= 2 }.toList()
        if (tracks.isNotEmpty()) return tracks
        return routeLine.findAll(text).map { pointsOf(it.groupValues[1]) }.filter { it.size >= 2 }.toList()
    }

    /** All the lines of [text] joined into one list of points. */
    fun parse(text: String): List<Pair<Double, Double>> = segments(text).flatten()

    /** The first <name> in a GPX document, unescaped, or null. */
    fun titleOf(text: String): String? =
        namePattern.find(text)?.groupValues?.get(1)?.replace("&lt;", "<")?.replace("&gt;", ">")?.replace("&amp;", "&")?.trim()?.ifEmpty { null }

    fun info(file: File): RouteInfo? = runCatching {
        val text = file.readText()
        val lines = segments(text)
        var len = 0.0
        for (pts in lines) for (i in 1 until pts.size) {
            val k = cos(Math.toRadians(pts[i].first))
            len += hypot((pts[i].first - pts[i - 1].first) * 111320.0, (pts[i].second - pts[i - 1].second) * 111320.0 * k)
        }
        RouteInfo(file, titleOf(text) ?: file.nameWithoutExtension, lines.sumOf { it.size }, len)
    }.getOrNull()

    /** A file-safe version of a route name. */
    fun fileName(name: String): String =
        name.trim().replace(Regex("[^A-Za-z0-9 _.-]"), "_").ifEmpty { "route" }
}
