package tinkersnook.wisian

import java.io.File
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToLong

/** A bus stop and the route numbers (space separated, in order) that call there. */
class BusStop(val lat: Double, val lon: Double, val routes: String, val name: String)

/** One stretch of bus route (shared by the routes in [routes]) as latitude and longitude points. */
class BusLink(val routes: String, val lat: DoubleArray, val lon: DoubleArray)

/**
 * Bus stops with their route numbers, read from the file beside a map (the map's name plus ".bus"), which the
 * busexport tool builds from the bus timetables. File work: call off the main thread.
 */
object BusData {
    private const val HEADER = "#wisian-bus 1"
    private const val MAX_BYTES = 40L * 1024 * 1024
    private var cached: Triple<String, Long, List<BusStop>>? = null

    /** Lets go of the stop, route and network lists held in memory; each is read again when next needed. */
    fun dropCaches() { cached = null; cachedLines = null; cachedNet = null }

    /**
     * The map whose bus files [map] uses: itself when it has its own, else the sibling map (e.g. a regional one beside a
     * Great Britain map) with the largest bus file, so a big map shows the bus data a regional map has.
     */
    fun baseFor(map: File): File {
        if (File(map.parentFile, map.name + ".bus").isFile) return map
        val sibling = map.parentFile?.listFiles { f -> f.isFile && f.name.endsWith(".map.bus") }?.maxByOrNull { it.length() }
        return if (sibling != null) File(map.parentFile, sibling.name.removeSuffix(".bus")) else map
    }

    fun fileFor(map: File): File = baseFor(map).let { File(it.parentFile, it.name + ".bus") }

    /** True when a bus file sits beside [map]. */
    fun exists(map: File?): Boolean = map != null && fileFor(map).isFile

    /** The stops for [map], sorted by latitude; empty when there is no readable file. */
    @Synchronized
    fun load(map: File): List<BusStop> {
        val f = fileFor(map)
        if (!f.isFile || f.length() > MAX_BYTES) return emptyList()
        val have = cached
        if (have != null && have.first == f.path && have.second == f.lastModified()) return have.third
        val stops = runCatching {
            val out = ArrayList<BusStop>()
            f.bufferedReader().useLines { lines ->
                val it = lines.iterator()
                if (!it.hasNext() || it.next() != HEADER) return@useLines
                while (it.hasNext()) {
                    val p = it.next().split('\t')
                    if (p.size < 3) continue
                    val la = p[0].toDoubleOrNull() ?: continue
                    val lo = p[1].toDoubleOrNull() ?: continue
                    out.add(BusStop(la, lo, p[2], p.getOrElse(3) { "" }))
                }
            }
            out
        }.getOrDefault(emptyList())
        cached = Triple(f.path, f.lastModified(), stops)
        return stops
    }

    private var cachedLines: Triple<String, Long, List<BusLink>>? = null

    fun linesFor(map: File): File = baseFor(map).let { File(it.parentFile, it.name + ".bus.lines") }

    /**
     * The route lines for [map] from the file beside it (the map's name plus ".bus.lines"); empty when there is none. A row is
     * the route numbers, a tab, the first latitude and longitude in 1e-5 degrees, a tab, then the steps ("dlat,dlon") to each next point.
     */
    @Synchronized
    fun loadLines(map: File): List<BusLink> {
        val f = linesFor(map)
        if (!f.isFile || f.length() > MAX_BYTES) return emptyList()
        val have = cachedLines
        if (have != null && have.first == f.path && have.second == f.lastModified()) return have.third
        val links = runCatching {
            val out = ArrayList<BusLink>()
            f.bufferedReader().useLines { lines ->
                val it = lines.iterator()
                if (!it.hasNext() || it.next() != "#wisian-busline 1") return@useLines
                while (it.hasNext()) decodeLine(it.next())?.let { l -> out.add(l) }
            }
            out
        }.getOrDefault(emptyList())
        cachedLines = Triple(f.path, f.lastModified(), links)
        return links
    }

    /** One route-line row as a [BusLink], or null when it cannot be read. */
    internal fun decodeLine(row: String): BusLink? {
        val p = row.split('\t')
        if (p.size < 4) return null
        var la = p[1].toLongOrNull() ?: return null
        var lo = p[2].toLongOrNull() ?: return null
        val steps = p[3].split(' ').filter { s -> s.isNotEmpty() }
        val lats = DoubleArray(steps.size + 1); val lons = DoubleArray(steps.size + 1)
        lats[0] = la / 1e5; lons[0] = lo / 1e5
        for ((i, st) in steps.withIndex()) {
            val c = st.indexOf(',')
            val dy = st.substring(0, if (c < 0) 0 else c).toLongOrNull(); val dx = st.substring(c + 1).toLongOrNull()
            if (c < 0 || dy == null || dx == null) return null
            la += dy; lo += dx
            lats[i + 1] = la / 1e5; lons[i + 1] = lo / 1e5
        }
        return BusLink(p[0], lats, lons)
    }

    fun routesFor(map: File): File = baseFor(map).let { File(it.parentFile, it.name + ".bus.routes") }

    private var cachedNet: Triple<String, Long, tinkersnook.wisian.engine.BusNet?>? = null

    /** The bus network for [map] from its stop and route files, or null when they are missing or unreadable. File work: call off the main thread. */
    @Synchronized
    fun net(map: File): tinkersnook.wisian.engine.BusNet? {
        val stops = fileFor(map)
        val routes = routesFor(map)
        if (!stops.isFile || !routes.isFile || stops.length() > MAX_BYTES || routes.length() > MAX_BYTES) return null
        // The buses that run today: weekday, Saturday or Sunday timetable.
        val day = when (java.util.Calendar.getInstance().get(java.util.Calendar.DAY_OF_WEEK)) { java.util.Calendar.SATURDAY -> 1; java.util.Calendar.SUNDAY -> 2; else -> 0 }
        val stamp = (stops.lastModified() + routes.lastModified()) * 3 + day
        val have = cachedNet
        if (have != null && have.first == stops.path && have.second == stamp) return have.third
        val net = runCatching {
            val rows = ArrayList<List<String>>()
            stops.bufferedReader().useLines { lines ->
                val it = lines.iterator()
                if (!it.hasNext() || it.next() != HEADER) return@useLines
                while (it.hasNext()) rows.add(it.next().split('\t'))
            }
            var routeRows = emptyList<String>()
            routes.bufferedReader().useLines { lines ->
                val it = lines.iterator()
                if (it.hasNext() && it.next() == "#wisian-busroutes 1") routeRows = it.asSequence().toList()
            }
            tinkersnook.wisian.engine.BusNet.parse(rows, routeRows, day)
        }.getOrNull()
        cachedNet = Triple(stops.path, stamp, net)
        return net
    }

    // ---- all the bus data on the phone, for planning a trip that is not tied to the open map ----

    private fun day(): Int = when (java.util.Calendar.getInstance().get(java.util.Calendar.DAY_OF_WEEK)) { java.util.Calendar.SATURDAY -> 1; java.util.Calendar.SUNDAY -> 2; else -> 0 }

    /** True when bus stop and route files are on the phone for any map in [dir]. */
    fun canPlanAny(dir: File?): Boolean = dir != null && BusClip.sourceMaps(dir).isNotEmpty()

    /**
     * Towns and villages by name from the bus stops' place names (the part after the last comma), for a place the installed maps do not
     * hold: each is at the middle of its stops. Nearest first; null when there is no bus data. Call off the main thread.
     */
    fun townsMatching(dir: File, query: String, lat: Double, lon: Double, limit: Int, cancelled: () -> Boolean = { false }): List<PlaceHit>? {
        val sources = BusClip.sourceMaps(dir)
        if (sources.isEmpty()) return null
        val words = PlaceIndex.queryWords(query).map { it.trim() }.filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        class Sum(var la: Double, var lo: Double, var n: Int, val name: String)
        val towns = HashMap<String, Sum>()
        for (src in sources) {
            runCatching {
                File(src.parentFile, src.name + ".bus").bufferedReader().useLines { seq ->
                    val it = seq.iterator()
                    if (!it.hasNext() || it.next() != HEADER) return@useLines
                    var n = 0
                    while (it.hasNext()) {
                        if (++n % 4096 == 0 && cancelled()) return@useLines
                        val row = it.next()
                        val t1 = row.indexOf('\t'); val t2 = row.indexOf('\t', t1 + 1); val t3 = row.indexOf('\t', t2 + 1)
                        if (t1 < 0 || t2 < 0 || t3 < 0) continue
                        val comma = row.lastIndexOf(", ")
                        if (comma < t3) continue
                        val town = row.substring(comma + 2).substringBefore(" (").trim()
                        if (town.isEmpty() || words.any { !town.contains(it, ignoreCase = true) }) continue
                        val la = row.substring(0, t1).toDoubleOrNull() ?: continue
                        val lo = row.substring(t1 + 1, t2).toDoubleOrNull() ?: continue
                        val e = towns.getOrPut(town.lowercase()) { Sum(0.0, 0.0, 0, town) }
                        e.la += la; e.lo += lo; e.n++
                    }
                }
            }
        }
        val entries = towns.values.map { PlaceEntry(it.name, false, it.la / it.n, it.lo / it.n, "") }
        return PlaceIndex.search(entries, query, lat, lon, limit)
    }

    /**
     * Bus stops anywhere in the bus data on the phone whose names have every word of [query] starting a word (as places are searched),
     * nearest first, one for each stop name; null when there is no bus data. Reads the files a line at a time: call off the main thread.
     */
    fun stopsMatching(dir: File, query: String, lat: Double, lon: Double, limit: Int, cancelled: () -> Boolean = { false }): List<PlaceHit>? {
        val sources = BusClip.sourceMaps(dir)
        if (sources.isEmpty()) return null
        val words = PlaceIndex.queryWords(query).map { it.trim() }.filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        // "Stop name, Place": when no stop has the place in its name (NaPTAN names a stop's locality by its own area, not the town people
        // say), the stops with that name are taken that lie near the town.
        val comma = query.lastIndexOf(',')
        val nameQuery = if (comma > 0) query.substring(0, comma) else query.trim().substringBeforeLast(' ', "")
        val placeQuery = if (comma > 0) query.substring(comma + 1).trim() else query.trim().substringAfterLast(' ', "")
        val nameWords = PlaceIndex.queryWords(nameQuery).map { it.trim() }.filter { it.isNotEmpty() }
        val looseWanted = nameWords.isNotEmpty() && placeQuery.length >= 3
        // One entry for each stop name, at the stop with the most routes.
        class Found(val lat: Double, val lon: Double, val routes: Int)
        val best = HashMap<String, Found>()
        val loose = HashMap<String, Found>()
        for (src in sources) {
            runCatching {
                File(src.parentFile, src.name + ".bus").bufferedReader().useLines { seq ->
                    val it = seq.iterator()
                    if (!it.hasNext() || it.next() != HEADER) return@useLines
                    var n = 0
                    while (it.hasNext()) {
                        if (++n % 4096 == 0 && cancelled()) return@useLines
                        val row = it.next()
                        val t1 = row.indexOf('\t'); val t2 = row.indexOf('\t', t1 + 1); val t3 = row.indexOf('\t', t2 + 1)
                        if (t1 < 0 || t2 < 0 || t3 < 0) continue
                        val name = row.substring(t3 + 1)
                        // A cheap test first; the exact word-start test is made on what passes.
                        val exact = words.all { name.contains(it, ignoreCase = true) }
                        if (!exact && !(looseWanted && nameWords.all { name.contains(it, ignoreCase = true) })) continue
                        val la = row.substring(0, t1).toDoubleOrNull() ?: continue
                        val lo = row.substring(t1 + 1, t2).toDoubleOrNull() ?: continue
                        val key = tinkersnook.wisian.engine.BusNet.plain(name)
                        val into = if (exact) best else loose
                        val old = into[key]
                        if (old == null && into.size >= 30_000) continue
                        if (old == null || t3 - t2 > old.routes) into[key] = Found(la, lo, t3 - t2)
                    }
                }
            }
        }
        fun entry(n: String, f: Found): PlaceEntry {
            val c = n.lastIndexOf(", ")
            return PlaceEntry(if (c > 0) n.substring(0, c) else n, false, f.lat, f.lon, if (c > 0) n.substring(c + 2) else "")
        }
        val strict = PlaceIndex.search(best.map { (n, f) -> entry(n, f) }, query, lat, lon, limit)
        if (strict.isNotEmpty()) return strict
        val town = if (loose.isEmpty()) null else townsMatching(dir, placeQuery, lat, lon, 1, cancelled)?.firstOrNull()?.entry
        val nearTown = if (town == null) emptyList() else loose.map { (n, f) -> PlaceHit(entry(n, f), tinkersnook.wisian.engine.Router.dist(f.lat, f.lon, town.lat, town.lon)) }
            .filter { it.distM <= 12_000.0 }.sortedBy { it.distM }.take(limit)
        return nearTown.ifEmpty { fuzzyStops(sources, words, lat, lon, limit, cancelled) }
    }

    /**
     * Stops whose names are close to the query: words in any order, misspelt by a letter or two, cut short, or one word missing. Best
     * matches first, nearer to ([lat], [lon]) among equals. Call off the main thread.
     */
    private fun fuzzyStops(sources: List<File>, query: List<String>, lat: Double, lon: Double, limit: Int, cancelled: () -> Boolean): List<PlaceHit> {
        val q = query.map { it.filter { c -> c.isLetterOrDigit() }.lowercase() }.filter { it.length >= 2 }
        if (q.isEmpty() || q.sumOf { it.length } < 4) return emptyList()
        val starts = q.filter { it.length >= 3 }.map { it.take(3) }
        class Cand(val name: String, val lat: Double, val lon: Double, val cost: Double)
        val found = HashMap<String, Cand>()
        for (src in sources) {
            runCatching {
                File(src.parentFile, src.name + ".bus").bufferedReader().useLines { seq ->
                    val it = seq.iterator()
                    if (!it.hasNext() || it.next() != HEADER) return@useLines
                    var n = 0
                    while (it.hasNext()) {
                        if (++n % 4096 == 0 && cancelled()) return@useLines
                        val row = it.next()
                        val t1 = row.indexOf('\t'); val t2 = row.indexOf('\t', t1 + 1); val t3 = row.indexOf('\t', t2 + 1)
                        if (t1 < 0 || t2 < 0 || t3 < 0) continue
                        val raw = row.substring(t3 + 1)
                        // Most rows are dropped by a cheap look for the start of any query word.
                        if (starts.isNotEmpty() && starts.none { raw.contains(it, ignoreCase = true) }) continue
                        val words = tinkersnook.wisian.engine.BusNet.plain(raw).lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { w -> w.isNotEmpty() }
                        val cost = PlaceIndex.fuzzyCost(words, q) ?: continue
                        val la = row.substring(0, t1).toDoubleOrNull() ?: continue
                        val lo = row.substring(t1 + 1, t2).toDoubleOrNull() ?: continue
                        val key = tinkersnook.wisian.engine.BusNet.plain(raw)
                        val old = found[key]
                        if (old == null || cost < old.cost) found[key] = Cand(key, la, lo, cost)
                    }
                }
            }
        }
        return found.values.map { c ->
            val k = c.name.lastIndexOf(", ")
            Triple(c, PlaceEntry(if (k > 0) c.name.substring(0, k) else c.name, false, c.lat, c.lon, if (k > 0) c.name.substring(k + 2) else ""), tinkersnook.wisian.engine.Router.dist(lat, lon, c.lat, c.lon))
        }.sortedWith(compareBy({ it.first.cost }, { it.third })).take(limit).map { PlaceHit(it.second, it.third) }
    }

    private class All(val stamp: String, val net: tinkersnook.wisian.engine.BusNet?, val links: List<BusLink>)
    private var cachedAll: All? = null

    /**
     * The bus data along a trip from [from] to [to], read from the bus files in [dir] a line at a time and keeping only what lies in a
     * strip along the trip, so the whole country's data never has to fit in memory. Kept until the files, the day or the trip change.
     */
    private fun allFor(dir: File, from: Pair<Double, Double>, to: Pair<Double, Double>): All? {
        val sources = BusClip.sourceMaps(dir)
        if (sources.isEmpty()) return null
        val day = day()
        val stamp = sources.joinToString("|") { it.name + fileFor(it).lastModified() + routesFor(it).length() + linesFor(it).lastModified() } +
            "#" + day + "#" + listOf(from.first, from.second, to.first, to.second).joinToString(",") { (it * 20).roundToLong().toString() }
        cachedAll?.let { if (it.stamp == stamp) return it }
        val half = (0.3 * hypot((to.first - from.first) * 111_320.0, (to.second - from.second) * 111_320.0 * cos(Math.toRadians(from.first)))).coerceIn(15_000.0, 60_000.0)
        val strip = Corridor(from.first, from.second, to.first, to.second, half)
        val made = runCatching {
            val rows = BusClip.merge(sources, { la, lo -> strip.reaches(la, lo, 0.0) })
            if (rows == null) All(stamp, tinkersnook.wisian.engine.BusNet(DoubleArray(0), DoubleArray(0), emptyArray(), emptyList()), emptyList())
            else All(stamp, tinkersnook.wisian.engine.BusNet.parse(rows.stops.map { it.split('\t') }, rows.routes, day), rows.lines.mapNotNull { decodeLine(it) })
        }.getOrDefault(All(stamp, null, emptyList()))
        cachedAll = made
        return made
    }

    /** The bus network along a trip, or null when there is no bus data or it cannot be read. File work: call off the main thread. */
    @Synchronized
    fun netAll(dir: File, from: Pair<Double, Double>, to: Pair<Double, Double>): tinkersnook.wisian.engine.BusNet? = allFor(dir, from, to)?.net

    /** The route lines along the same trip, for drawing the way a bus runs. */
    @Synchronized
    fun linesAll(dir: File, from: Pair<Double, Double>, to: Pair<Double, Double>): List<BusLink> = allFor(dir, from, to)?.links ?: emptyList()
}
