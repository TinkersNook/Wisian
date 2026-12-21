package tinkersnook.wisian

import java.io.File

/** Bus stop, route and route-line rows (after their file headers) joined from several maps' bus files. */
class BusRows(val stops: List<String>, val routes: List<String>, val lines: List<String>)

/**
 * Joins the bus files of several maps, optionally keeping only what lies inside an area: stops inside the area, the routes
 * between them (a route that leaves the area is kept as the pieces inside it, stops renumbered) and the route lines clipped
 * the same way. Stops and routes that two maps share are kept once. File work: call off the main thread.
 */
object BusClip {
    const val STOPS = "#wisian-bus 1"
    const val ROUTES = "#wisian-busroutes 1"
    const val LINES = "#wisian-busline 1"

    /** Marks a map whose bus files were made from other maps' (by [build]), so they are not counted twice when all are joined. */
    fun markerFor(map: File): File = File(map.parentFile, map.name + ".bus.cut")

    /** The map whose bus files cover the whole country; when it has them, they are all the bus data there is. */
    const val COUNTRY_MAP = "great-britain.map"

    /**
     * The bus data sets in [dir] that are source data (not made by [build]), each as the name its files share ("great-britain.map" for
     * great-britain.map.bus and so on). The map itself need not be on the phone: bus data stands alone. The country's set, when there is one,
     * is all the bus data there is.
     */
    fun sourceMaps(dir: File): List<File> {
        val all = dir.listFiles { f -> f.isFile && f.name.endsWith(".bus") }
            ?.map { File(dir, it.name.removeSuffix(".bus")) }
            ?.filter { File(dir, it.name + ".bus.routes").isFile && !markerFor(it).exists() }
            ?.sortedBy { it.name } ?: emptyList()
        return all.firstOrNull { it.name == COUNTRY_MAP }?.let { listOf(it) } ?: all
    }

    /** The rows of [sources] inside the area; null when cancelled or nothing is kept. */
    fun merge(sources: List<File>, inside: (Double, Double) -> Boolean, cancelled: () -> Boolean = { false }): BusRows? {
        val stops = ArrayList<String>()
        val have = HashMap<String, Int>()
        val routes = ArrayList<String>()
        val seenRoutes = HashSet<String>()
        val lines = LinkedHashSet<String>()
        for (src in sources) {
            if (cancelled()) return null
            val dir = src.parentFile ?: continue
            val stopFile = File(dir, src.name + ".bus")
            val renumber = IntArray(rowCount(stopFile)) { -1 }
            readRows(stopFile, STOPS) { n, row ->
                val p = row.split('\t')
                val la = p.getOrNull(0)?.toDoubleOrNull(); val lo = p.getOrNull(1)?.toDoubleOrNull()
                if (la != null && lo != null && p.size >= 3 && n < renumber.size && inside(la, lo)) {
                    val key = p[0] + "\t" + p[1] + "\t" + p[2]
                    renumber[n] = have.getOrPut(key) { stops.add(row); stops.size - 1 }
                }
            }
            readRows(File(dir, src.name + ".bus.routes"), ROUTES) { _, row ->
                val p = row.split('\t')
                if (p.size >= 4) {
                    var run = ArrayList<IntArray>()
                    fun flush() {
                        if (run.size >= 2) {
                            val from = run[0][1]
                            // The same route over the same stops from another map is the same service.
                            val same = p[0] + "\t" + p[1] + "\t" + run.joinToString(" ") { it[0].toString() }
                            if (seenRoutes.add(same)) routes.add(p[0] + "\t" + p[1] + "\t" + p[2] + "\t" + run.joinToString(" ") { it[0].toString() + ":" + (it[1] - from) })
                        }
                        run = ArrayList()
                    }
                    for (x in p[3].split(' ')) {
                        val c = x.indexOf(':')
                        val s = x.substring(0, if (c < 0) 0 else c).toIntOrNull()
                        val m = x.substring(c + 1).toIntOrNull()
                        val now = if (c < 0 || s == null || m == null || s !in renumber.indices) -1 else renumber[s]
                        if (now >= 0 && m != null) run.add(intArrayOf(now, m)) else flush()
                    }
                    flush()
                }
            }
            val linesFile = File(dir, src.name + ".bus.lines")
            if (linesFile.isFile) readRows(linesFile, LINES) { _, row -> clipLine(row, inside, lines) }
        }
        return if (stops.isEmpty() || routes.isEmpty()) null else BusRows(stops, routes, lines.toList())
    }

    /**
     * Writes bus files beside [target] (a map not yet given any) from the other maps' bus files, for the part of them inside the
     * new map; true when it found stops and routes to keep.
     */
    fun build(target: File, inside: (Double, Double) -> Boolean, cancelled: () -> Boolean = { false }): Boolean {
        val dir = target.parentFile ?: return false
        if (File(dir, target.name + ".bus").isFile) return false
        val rows = merge(sourceMaps(dir).filter { it.name != target.name }, inside, cancelled) ?: return false
        write(File(dir, target.name + ".bus"), STOPS, rows.stops)
        write(File(dir, target.name + ".bus.routes"), ROUTES, rows.routes)
        if (rows.lines.isNotEmpty()) write(File(dir, target.name + ".bus.lines"), LINES, rows.lines)
        runCatching { markerFor(target).writeText("made from the bus files of other maps") }
        return true
    }

    /** The parts of one route-line row that lie inside the area, as rows of the same form. */
    private fun clipLine(row: String, inside: (Double, Double) -> Boolean, out: MutableSet<String>) {
        val p = row.split('\t')
        if (p.size < 4) return
        var la = p[1].toLongOrNull() ?: return
        var lo = p[2].toLongOrNull() ?: return
        val lats = ArrayList<Long>(); val lons = ArrayList<Long>()
        lats.add(la); lons.add(lo)
        for (s in p[3].split(' ')) {
            if (s.isEmpty()) continue
            val c = s.indexOf(',')
            val dy = s.substring(0, if (c < 0) 0 else c).toLongOrNull(); val dx = s.substring(c + 1).toLongOrNull()
            if (c < 0 || dy == null || dx == null) return
            la += dy; lo += dx
            lats.add(la); lons.add(lo)
        }
        var start = -1
        for (i in 0..lats.size) {
            val ok = i < lats.size && inside(lats[i] / 1e5, lons[i] / 1e5)
            if (ok && start < 0) start = i
            if (!ok && start >= 0) {
                if (i - start >= 2) {
                    val steps = (start + 1 until i).joinToString(" ") { "${lats[it] - lats[it - 1]},${lons[it] - lons[it - 1]}" }
                    out.add(p[0] + "\t" + lats[start] + "\t" + lons[start] + "\t" + steps)
                }
                start = -1
            }
        }
    }

    /** Calls [each] with the row number (from 0, after the header) and text of every row of [file], when its first line is [header]. */
    private fun readRows(file: File, header: String, each: (Int, String) -> Unit) {
        runCatching {
            file.bufferedReader().useLines { seq ->
                val it = seq.iterator()
                if (!it.hasNext() || it.next() != header) return@useLines
                var n = 0
                while (it.hasNext()) each(n++, it.next())
            }
        }
    }

    private fun rowCount(file: File): Int {
        var n = 0
        readRows(file, STOPS) { _, _ -> n++ }
        return n
    }

    /** Writes the rows to [dest] through a partial file, and only if nothing has appeared there meanwhile. */
    private fun write(dest: File, header: String, rows: Collection<String>) {
        val part = File(dest.parentFile, dest.name + ".part")
        part.bufferedWriter().use { w -> w.write(header); w.write("\n"); for (r in rows) { w.write(r); w.write("\n") } }
        if (dest.exists() || !part.renameTo(dest)) part.delete()
    }
}
