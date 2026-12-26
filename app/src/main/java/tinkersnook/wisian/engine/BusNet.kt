package tinkersnook.wisian.engine

import java.util.PriorityQueue
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** One way a bus route runs: its number, where it is going, and the stops it calls at with the minutes from the first. */
class BusPattern(val route: String, val dest: String, val trips: Int, val stops: IntArray, val mins: IntArray)

/** A ride on one bus route from [board] to [alight] (stop numbers). */
class BusLeg(val route: String, val dest: String, val board: Int, val alight: Int, val minutes: Int, val everyMin: Int, val via: IntArray)

/** A journey: walk to [startStop], ride the [legs] (with walks between where a change is needed), walk from [endStop]. */
class BusTrip(val startStop: Int, val endStop: Int, val startWalkM: Double, val endWalkM: Double, val legs: List<BusLeg>, val minutes: Double)

/**
 * The bus stops of a map and how routes run between them, for planning a trip. Stops are numbered by their row in the
 * bus stop file. Buses are boarded, left and changed only at stops. Without live times the wait at a stop is half the
 * time between buses of that route there (from weekday journeys), and each boarding carries a small penalty so that
 * fewer changes win. Straight-line walking distances stand in for the walk.
 */
class BusNet(val lat: DoubleArray, val lon: DoubleArray, val names: Array<String>, val patterns: List<BusPattern>) {
    private val n = lat.size
    private val base = IntArray(patterns.size + 1)
    private val routeId = HashMap<String, Int>()
    private val perStop: Array<MutableList<Int>> = Array(n) { ArrayList() }     // stop -> ride nodes (pattern base + position) calling there
    private val frequency = HashMap<Long, Int>()                                // route and stop -> weekday journeys boarding there
    private val grid = HashMap<Long, MutableList<Int>>()
    private val mPerDegLat = 111320.0
    private val kLon = cos(lat.takeIf { it.isNotEmpty() }?.average()?.let { it * PI / 180 } ?: 0.9)

    init {
        for ((p, pat) in patterns.withIndex()) {
            base[p + 1] = base[p] + pat.stops.size
            val r = routeId.getOrPut(pat.route) { routeId.size }
            for ((i, s) in pat.stops.withIndex()) {
                perStop[s].add(base[p] + i)
                if (i < pat.stops.size - 1) frequency.merge(r.toLong() * n + s, pat.trips) { a, b -> a + b }
            }
        }
        for (s in 0 until n) grid.getOrPut(cell(lat[s], lon[s])) { ArrayList() }.add(s)
    }

    private fun cell(la: Double, lo: Double): Long = (floor(la * 300).toLong() shl 32) xor (floor(lo * 300).toLong() and 0xFFFFFFFFL)

    private fun metres(la1: Double, lo1: Double, la2: Double, lo2: Double): Double =
        hypot((la2 - la1) * mPerDegLat, (lo2 - lo1) * mPerDegLat * kLon)

    /** Stops within [radiusM] of a place, nearest first. */
    fun near(la: Double, lo: Double, radiusM: Double): List<Pair<Int, Double>> {
        val out = ArrayList<Pair<Int, Double>>()
        val ci = floor(la * 300).toLong(); val cj = floor(lo * 300).toLong()
        val reach = (radiusM / 370.0).toInt() + 1
        for (di in -reach..reach) for (dj in -reach..reach) {
            val list = grid[((ci + di) shl 32) xor ((cj + dj) and 0xFFFFFFFFL)] ?: continue
            for (s in list) {
                val d = metres(la, lo, lat[s], lon[s])
                if (d <= radiusM) out.add(Pair(s, d))
            }
        }
        out.sortBy { it.second }
        return out
    }

    /** Minutes between buses of [route] at [stop] on weekdays, or 0 when it does not leave from there. */
    fun everyMin(route: String, stop: Int): Int {
        val r = routeId[route] ?: return 0
        val t = frequency[r.toLong() * n + stop] ?: return 0
        return if (t <= 0) 0 else max(1, 720 / t)
    }

    /** The routes that leave from [stop], with how often, most frequent first. */
    fun servicesAt(stop: Int): List<Triple<String, String, Int>> {
        val seen = LinkedHashMap<String, Triple<String, String, Int>>()
        for (node in perStop[stop]) {
            val p = patternOf(node)
            val pat = patterns[p]
            val i = node - base[p]
            if (i >= pat.stops.size - 1) continue
            val key = pat.route + "\t" + pat.dest
            if (key !in seen) seen[key] = Triple(pat.route, pat.dest, everyMin(pat.route, stop))
        }
        return seen.values.sortedWith(compareBy({ it.third.takeIf { m -> m > 0 } ?: Int.MAX_VALUE }, { it.first }))
    }

    private fun patternOf(node: Int): Int {
        var lo = 0; var hi = patterns.size - 1
        while (lo < hi) { val mid = (lo + hi + 1) / 2; if (base[mid] <= node) lo = mid else hi = mid - 1 }
        return lo
    }

    private class Item(val node: Int, val cost: Double) : Comparable<Item> {
        override fun compareTo(other: Item) = cost.compareTo(other.cost)
    }

    private class Search(val dist: DoubleArray, val prev: IntArray)

    /** The cheapest cost to every stop and ride node from a place, walking to stops near it; null when no stop is within reach. */
    private fun search(fromLa: Double, fromLo: Double, banStops: Set<Int>, banRoutes: Set<String>): Search? {
        val total = n + base[patterns.size]
        val dist = DoubleArray(total) { Double.MAX_VALUE }
        val prev = IntArray(total) { -1 }
        val queue = PriorityQueue<Item>()
        var any = false
        for ((s, d) in near(fromLa, fromLo, START_REACH_M)) {
            if (s in banStops) continue
            val t = d * DETOUR / WALK_M_PER_MIN
            any = true
            if (t < dist[s]) { dist[s] = t; queue.add(Item(s, t)) }
        }
        if (!any) return null
        while (queue.isNotEmpty()) {
            val cur = queue.poll() ?: break
            if (cur.cost > dist[cur.node]) continue
            val u = cur.node
            fun relax(v: Int, c: Double) {
                if (c < dist[v]) { dist[v] = c; prev[v] = u; queue.add(Item(v, c)) }
            }
            if (u < n) {
                for ((s, d) in near(lat[u], lon[u], CHANGE_WALK_M)) if (s != u && s !in banStops) relax(s, cur.cost + d * DETOUR / WALK_M_PER_MIN)
                for (node in perStop[u]) {
                    val p = patternOf(node)
                    val pat = patterns[p]
                    val i = node - base[p]
                    if (i >= pat.stops.size - 1 || pat.route in banRoutes) continue
                    val every = everyMin(pat.route, u)
                    relax(n + node, cur.cost + min(max(every / 2.0, 2.0), 60.0) + BOARD_PENALTY)
                }
            } else {
                val node = u - n
                val p = patternOf(node)
                val pat = patterns[p]
                val i = node - base[p]
                relax(pat.stops[i], cur.cost)
                if (i < pat.stops.size - 1) relax(u + 1, cur.cost + max(1, pat.mins[i + 1] - pat.mins[i]))
            }
        }
        return Search(dist, prev)
    }

    /**
     * When no trip can be made: the stop from a place that is nearest to another place, and how far (metres) it is from there,
     * to say how far by bus gets you. Null when no stop is within reach of the start.
     */
    fun closestReach(fromLa: Double, fromLo: Double, toLa: Double, toLo: Double): Pair<Int, Double>? {
        val found = search(fromLa, fromLo, emptySet(), emptySet()) ?: return null
        var best = -1
        var bestD = Double.MAX_VALUE
        for (s in 0 until n) {
            if (found.dist[s] == Double.MAX_VALUE) continue
            val d = metres(lat[s], lon[s], toLa, toLo)
            if (d < bestD) { bestD = d; best = s }
        }
        return if (best < 0) null else Pair(best, bestD)
    }

    /**
     * The quickest trip from one place to another, or null when no route joins them. [banStops] cannot be boarded at
     * or walked to from the start; [banRoutes] are not used at all.
     */
    fun plan(fromLa: Double, fromLo: Double, toLa: Double, toLo: Double, banStops: Set<Int> = emptySet(), banRoutes: Set<String> = emptySet()): BusTrip? {
        val found = search(fromLa, fromLo, banStops, banRoutes) ?: return null
        val dist = found.dist
        val prev = found.prev
        var best = -1
        var bestCost = Double.MAX_VALUE
        for ((s, d) in near(toLa, toLo, START_REACH_M)) {
            if (dist[s] == Double.MAX_VALUE) continue
            val c = dist[s] + d * DETOUR / WALK_M_PER_MIN
            if (c < bestCost) { bestCost = c; best = s }
        }
        if (best < 0) return null
        // Back along the way found: stops reached on foot or by alighting, and the bus nodes ridden.
        val path = ArrayList<Int>()
        var at = best
        while (at >= 0) { path.add(at); at = prev[at] }
        path.reverse()
        val legs = ArrayList<BusLeg>()
        var k = 0
        while (k < path.size) {
            val node = path[k]
            if (node >= n && (k == 0 || path[k - 1] < n)) {
                var j = k
                while (j + 1 < path.size && path[j + 1] >= n && path[j + 1] == path[j] + 1) j++
                val p = patternOf(node - n)
                val pat = patterns[p]
                val i0 = node - n - base[p]
                val i1 = path[j] - n - base[p]
                legs.add(BusLeg(pat.route, pat.dest, pat.stops[i0], pat.stops[i1], pat.mins[i1] - pat.mins[i0], everyMin(pat.route, pat.stops[i0]), pat.stops.copyOfRange(i0, i1 + 1)))
                k = j + 1
            } else k++
        }
        if (legs.isEmpty()) return null
        return BusTrip(legs.first().board, legs.last().alight, metres(fromLa, fromLo, lat[legs.first().board], lon[legs.first().board]),
            metres(lat[legs.last().alight], lon[legs.last().alight], toLa, toLo), legs, bestCost)
    }

    /**
     * Up to [count] different ways to make a trip: the quickest, then one that boards at another stop, then one that uses
     * another route number, each kept only when not far slower than the quickest.
     */
    fun options(fromLa: Double, fromLo: Double, toLa: Double, toLo: Double, count: Int = 3, without: Set<String> = emptySet()): List<BusTrip> {
        val first = plan(fromLa, fromLo, toLa, toLo, banRoutes = without) ?: return emptyList()
        val out = arrayListOf(first)
        fun add(t: BusTrip?) {
            if (t == null || out.size >= count) return
            if (t.minutes > first.minutes * 1.6 + 10) return
            if (out.any { it.legs.first().route == t.legs.first().route && it.startStop == t.startStop }) return
            out.add(t)
        }
        add(plan(fromLa, fromLo, toLa, toLo, banStops = setOf(first.startStop), banRoutes = without))
        add(plan(fromLa, fromLo, toLa, toLo, banRoutes = without + first.legs.first().route))
        return out
    }

    companion object {
        /** A stop's name as riders say it: without the bracketed side-of-road mark, "Shopping Centre, Langney (o/s)" -> "Shopping Centre, Langney". */
        fun plain(name: String): String = name.substringBefore(" (")

        /** How often a bus runs: every so many minutes, hours and minutes while that is under 4 hours, else buses a day (the data counts 07:00-19:00). */
        fun everyText(everyMin: Int): String {
            if (everyMin <= 0) return ""
            if (everyMin <= 60) return "every $everyMin min"
            if (everyMin <= 240) return "every " + (everyMin / 60) + " h" + (if (everyMin % 60 != 0) " " + (everyMin % 60) + " min" else "")
            val perDay = (720.0 / everyMin).roundToInt().coerceAtLeast(1)
            return "$perDay a day"
        }
        const val WALK_M_PER_MIN = 78.0          // 4.7 km/h
        const val DETOUR = 1.3                   // a walk is longer than the straight line
        const val START_REACH_M = 1000.0         // furthest stop walked to at either end
        const val CHANGE_WALK_M = 300.0          // furthest walk between stops to change bus
        const val BOARD_PENALTY = 3.0            // minutes for each boarding, so that fewer changes win

        /** Builds the network for one kind of day from the rows of the bus stop file (after its header) and of the routes file (after its header). */
        fun parse(stopRows: List<List<String>>, routeRows: List<String>, day: Int = 0): BusNet {
            val la = DoubleArray(stopRows.size) { stopRows[it][0].toDouble() }
            val lo = DoubleArray(stopRows.size) { stopRows[it][1].toDouble() }
            val names = Array(stopRows.size) { stopRows[it].getOrElse(3) { "" } }
            val pats = ArrayList<BusPattern>()
            for (row in routeRows) {
                val p = row.split('\t')
                if (p.size < 4) continue
                // The journeys a day (07:00-19:00) as "weekday,Saturday,Sunday"; [day] picks which (0, 1, 2). An older file has one number.
                val counts = p[2].split(',').mapNotNull { it.toIntOrNull() }
                if (counts.isEmpty()) continue
                val trips = if (counts.size >= 3) counts[day.coerceIn(0, 2)] else counts[0]
                if (trips <= 0) continue
                val pairs = p[3].split(' ').mapNotNull { x ->
                    val c = x.indexOf(':')
                    val s = x.substring(0, if (c < 0) 0 else c).toIntOrNull()
                    val m = x.substring(c + 1).toIntOrNull()
                    if (c < 0 || s == null || m == null || s !in stopRows.indices) null else Pair(s, m)
                }
                if (pairs.size >= 2) pats.add(BusPattern(p[0], p[1], trips, IntArray(pairs.size) { pairs[it].first }, IntArray(pairs.size) { pairs[it].second }))
            }
            return BusNet(la, lo, names, pats)
        }
    }
}
