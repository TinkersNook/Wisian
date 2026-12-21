package tinkersnook.wisian.engine

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * A route along the ways of a map: points from the start to the destination, its length in metres, and the name
 * of the way each leg (point i to point i + 1) follows, or null where the map gives none.
 */
class RoutePlan(val lat: DoubleArray, val lon: DoubleArray, val distanceM: Double, val names: Array<String?>) {
    val size: Int get() = lat.size
}

/** Where a position is against a route: metres along it, and metres to the side of it. */
class RouteFix(val alongM: Double, val offM: Double)

/** The next change of direction on a route: how far ahead, which way (degrees, positive to the right) and onto which way. */
class RouteCue(val distM: Double, val turnDeg: Double, val name: String?)

/**
 * Finds a route between two places over the ways of an offline map. Ways suited to the travel mode cost less, ways
 * it cannot use are left out, and one-way ways are followed except on foot. The start and the destination are placed
 * on the nearest usable way, so they need not be at a junction.
 */
/** Says whether a point lies on a route to favour, such as a signed national cycle route. */
fun interface RoutePreference {
    fun near(lat: Double, lon: Double): Boolean
}

object Router {
    const val SNAP_MAX_M = 1000.0    // furthest a start or destination may be from a usable way (the gap is drawn straight)

    /** Why the last [route] call found nothing, in words for the person; empty after a success. */
    var lastFailure: String = ""
        private set
    /** Short facts about the last failed search, to help work out what was wrong. */
    var lastReachM: Pair<Double, Double> = Pair(0.0, 0.0)   // metres of road joined up from the start and from the destination
        private set
    private const val M_PER_DEG = 111_320.0
    private const val AVOID_FACTOR = 4.0   // cost of a metre along a way to steer clear of, to find an alternative route

    /** Thrown inside a search that [route] was asked to abandon. */
    private class Cancelled : RuntimeException() {
        override fun fillInStackTrace(): Throwable = this
    }

    /**
     * The route over [ways], or null with [lastFailure] set. [cancelled] is polled during the search, which then
     * stops with [lastFailure] "cancelled", so a route nobody wants any more does not go on holding memory.
     */
    fun route(ways: List<RoadWay>, mode: Mode, fromLat: Double, fromLon: Double, toLat: Double, toLon: Double, prefer: RoutePreference? = null, paths: Boolean = true, avoid: RoutePreference? = null, blocked: RoutePreference? = null, cancelled: () -> Boolean = { false }): RoutePlan? {
        val session = open(ways, mode, (fromLat + toLat) / 2, prefer, paths, avoid, blocked, cancelled) ?: return null
        return session.route(fromLat, fromLon, toLat, toLon, cancelled)
    }

    /**
     * The network of [ways] built for [mode] once: it can be searched for a route, then made over for the other
     * setting of paths ([Session.reprice]) and searched again, without building it a second time. [midLat] is the
     * latitude of the trip. Null when [cancelled] stopped the building ([lastFailure] is "cancelled").
     */
    fun open(ways: List<RoadWay>, mode: Mode, midLat: Double, prefer: RoutePreference? = null, paths: Boolean = true, avoid: RoutePreference? = null, blocked: RoutePreference? = null, cancelled: () -> Boolean = { false }): Session? {
        lastFailure = ""; lastReachM = Pair(0.0, 0.0)
        return try {
            Session(Graph(ways, mode, midLat, if (mode == Mode.BIKE || mode.gaitBased) prefer else null, paths, avoid, blocked, cancelled), mode)
        } catch (e: Cancelled) {
            lastFailure = "cancelled"
            null
        }
    }

    class Session internal constructor(private val g: Graph, private val mode: Mode) {
        /** The route from the start to the destination over the network as it is priced now, or null with [lastFailure] set. */
        fun route(fromLat: Double, fromLon: Double, toLat: Double, toLon: Double, cancelled: () -> Boolean = { false }): RoutePlan? {
            lastFailure = ""; lastReachM = Pair(0.0, 0.0)
            g.cancelled = cancelled
            return try {
                g.reset()
                solve(fromLat, fromLon, toLat, toLon)
            } catch (e: Cancelled) {
                lastFailure = "cancelled"
                null
            }
        }

        /** Prices the network for the other setting of [paths]: ways for paths or the shortest way. */
        fun reprice(paths: Boolean) = g.reprice(paths)

        /**
         * A walker's route. [paths] false: the shortest way. True: the way that favours footpaths, quiet roads and cycle routes, unless that is
         * more than [FOOT_DETOUR] longer than the shortest way, when the preference is mixed in only as far as that allows, so a long walk is not
         * made much longer by it. The network is priced as the last search left it; call [reprice] before another kind of search.
         */
        fun routeFoot(paths: Boolean, fromLat: Double, fromLon: Double, toLat: Double, toLon: Double, cancelled: () -> Boolean = { false }): RoutePlan? {
            g.blend = 1.0
            g.reprice(false)
            val shortest = route(fromLat, fromLon, toLat, toLon, cancelled)
            if (!paths || shortest == null) return shortest
            val most = shortest.distanceM * (1.0 + FOOT_DETOUR)
            g.reprice(true)
            val full = route(fromLat, fromLon, toLat, toLon, cancelled)
            if (full != null && full.distanceM <= most) return full
            var best = shortest
            var lo = 0.0; var hi = 1.0
            repeat(5) {
                if (lastFailure == "cancelled") return best
                val mid = (lo + hi) / 2
                g.blend = mid
                g.reprice(true)
                val r = route(fromLat, fromLon, toLat, toLon, cancelled)
                if (r != null && r.distanceM <= most) { best = r; lo = mid } else hi = mid
            }
            g.blend = 1.0
            return best
        }

        private fun solve(fromLat: Double, fromLon: Double, toLat: Double, toLon: Double): RoutePlan? {
            val a = g.snap(fromLat, fromLon)
            if (a == null) { lastFailure = "start"; return null }
            val b = g.snap(toLat, toLon)
            if (b == null) { lastFailure = "destination"; return null }
            // A start or destination beside a small cut-off piece of road is moved to the nearest way of the main network.
            val (a2, b2) = g.joinedSnaps(a, b, fromLat, fromLon, toLat, toLon)
            val vs = g.addVirtual(a2)
            val vd = g.addVirtual(b2)
            if (mode == Mode.BIKE) { g.hopToCycleway(vs); g.hopToCycleway(vd) }
            if (a2.seg == b2.seg) g.connectOnSegment(vs, a2, vd, b2)
            val path = g.search(vs, vd)
            if (path == null) {
                lastFailure = "joined"
                lastReachM = Pair(g.reachM(vs), g.reachM(vd))
                return null
            }
            val lat = ArrayList<Double>()
            val lon = ArrayList<Double>()
            val names = ArrayList<String?>()
            fun add(la: Double, lo: Double, name: String?) {
                if (lat.isNotEmpty()) names.add(name)
                lat.add(la); lon.add(lo)
            }
            if (a2.offM > 1.0) add(fromLat, fromLon, null)
            for ((i, n) in path.nodes.withIndex()) add(g.nodeLat(n), g.nodeLon(n), if (i == 0) null else g.nameOf(path.edges[i - 1]))
            if (b2.offM > 1.0) add(toLat, toLon, null)
            val la = lat.toDoubleArray()
            val lo = lon.toDoubleArray()
            var d = 0.0
            for (i in 0 until la.size - 1) d += dist(la[i], lo[i], la[i + 1], lo[i + 1])
            return RoutePlan(la, lo, d, names.toTypedArray())
        }
    }

    /** Metres between two nearby points. */
    fun dist(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dy = (lat2 - lat1) * M_PER_DEG
        val dx = (lon2 - lon1) * M_PER_DEG * cos(Math.toRadians((lat1 + lat2) / 2))
        return hypot(dx, dy)
    }

    /** Direction from point 1 to point 2, degrees clockwise from north. */
    fun bearing(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dy = (lat2 - lat1) * M_PER_DEG
        val dx = (lon2 - lon1) * M_PER_DEG * cos(Math.toRadians((lat1 + lat2) / 2))
        return (Math.toDegrees(atan2(dx, dy)) + 360.0) % 360.0
    }

    /** Where ([lat], [lon]) is against [plan]: the nearest point on it, its distance along the route, and how far off it is. */
    fun locate(plan: RoutePlan, lat: Double, lon: Double): RouteFix {
        val cosLat = cos(Math.toRadians(lat))
        var bestOff = Double.MAX_VALUE
        var bestAlong = 0.0
        var before = 0.0
        for (i in 0 until plan.size - 1) {
            val ax = (plan.lon[i] - lon) * M_PER_DEG * cosLat
            val ay = (plan.lat[i] - lat) * M_PER_DEG
            val bx = (plan.lon[i + 1] - lon) * M_PER_DEG * cosLat
            val by = (plan.lat[i + 1] - lat) * M_PER_DEG
            val dx = bx - ax
            val dy = by - ay
            val len2 = dx * dx + dy * dy
            val t = if (len2 < 1e-9) 0.0 else ((-ax * dx - ay * dy) / len2).coerceIn(0.0, 1.0)
            val off = hypot(ax + t * dx, ay + t * dy)
            val len = sqrt2(len2)
            if (off < bestOff) { bestOff = off; bestAlong = before + t * len }
            before += len
        }
        return RouteFix(bestAlong, bestOff)
    }

    private fun sqrt2(v: Double) = sqrt(v)

    /** The next turn of more than [minTurnDeg] after [alongM], or null if the route runs straight to the end. */
    fun nextCue(plan: RoutePlan, alongM: Double, minTurnDeg: Double = 35.0): RouteCue? {
        val cum = DoubleArray(plan.size)
        for (i in 1 until plan.size) cum[i] = cum[i - 1] + dist(plan.lat[i - 1], plan.lon[i - 1], plan.lat[i], plan.lon[i])
        for (i in 1 until plan.size - 1) {
            if (cum[i] <= alongM + 5.0) continue
            val before = bearing(plan.lat[i - 1], plan.lon[i - 1], plan.lat[i], plan.lon[i])
            val after = bearing(plan.lat[i], plan.lon[i], plan.lat[i + 1], plan.lon[i + 1])
            val turn = ((after - before + 540.0) % 360.0) - 180.0
            if (abs(turn) >= minTurnDeg) return RouteCue(cum[i] - alongM, turn, plan.names[i].takeIf { it != plan.names[i - 1] })
        }
        return null
    }

    /** Bearing of the route ahead of [alongM], looking about [aheadM] metres on. */
    fun headingAhead(plan: RoutePlan, alongM: Double, aheadM: Double = 40.0): Double {
        var d = 0.0
        var startIdx = 0
        for (i in 0 until plan.size - 1) {
            val len = dist(plan.lat[i], plan.lon[i], plan.lat[i + 1], plan.lon[i + 1])
            if (d + len >= alongM) { startIdx = i; break }
            d += len
            startIdx = i
        }
        var endIdx = startIdx + 1
        var ahead = 0.0
        while (endIdx < plan.size - 1 && ahead < aheadM) {
            ahead += dist(plan.lat[endIdx], plan.lon[endIdx], plan.lat[endIdx + 1], plan.lon[endIdx + 1])
            endIdx++
        }
        return bearing(plan.lat[startIdx], plan.lon[startIdx], plan.lat[min(endIdx, plan.size - 1)], plan.lon[min(endIdx, plan.size - 1)])
    }

    /** How much longer than the shortest way a walker's route may be for favouring footpaths (a fraction). */
    private const val FOOT_DETOUR = 0.04

    private const val STITCH_M = 4.0
    private const val HOP_M = 12.0          // furthest a rider is taken across to a cycleway beside a road
    private const val HOP_COST_M = 12.0     // what a crossing costs, in metres of riding
    private const val MAX_HOPS = 60_000

    /**
     * How much each metre of a kind of way costs in a route (1 is neutral): faster roads are cheaper for vehicles, and on
     * foot every pavement or road is as good as a path, so the route stays on the direct way rather than hopping to side streets.
     */
    internal fun costFactor(mode: Mode, kind: RoadKind, paths: Boolean): Double = costOverride?.invoke(mode, kind, paths) ?: standardCost(mode, kind, paths)

    /** Replaces the cost of chosen kinds of way (null from it keeps the standard cost); only the route lab on a PC sets it. */
    @Volatile internal var costOverride: ((Mode, RoadKind, Boolean) -> Double?)? = null

    /** Replaces how much cheaper a way on a cycle route is (0.7 normally); only the route lab on a PC sets it. */
    @Volatile internal var preferOverride: Double? = null

    private fun standardCost(mode: Mode, kind: RoadKind, paths: Boolean): Double = when (mode) {
        // Footpaths: traffic-free ways are favoured over roads. Shortest: every way is as good as a road.
        Mode.FOOT -> if (paths) when (kind) {
            RoadKind.FOOTWAY, RoadKind.PATH, RoadKind.TRACK, RoadKind.CYCLEWAY -> 0.7
            RoadKind.SECONDARY -> 1.1
            RoadKind.PRIMARY -> 1.3
            RoadKind.TRUNK -> 1.5
            RoadKind.STEPS -> 1.6
            else -> 1.0
        } else when (kind) {
            RoadKind.STEPS -> 1.6
            else -> 1.0
        }
        // Cycle paths: cycleways are favoured over roads. Shortest: they cost the same as a quiet road.
        Mode.BIKE -> when (kind) {
            RoadKind.CYCLEWAY -> if (paths) 0.6 else 1.0
            RoadKind.SECONDARY -> if (paths) 1.1 else 1.0
            RoadKind.PRIMARY -> if (paths) 1.3 else 1.05
            RoadKind.TRUNK -> if (paths) 2.0 else 1.5
            RoadKind.FOOTWAY, RoadKind.OTHER -> if (paths) 1.6 else 1.3
            RoadKind.STEPS -> 4.0
            RoadKind.TRACK, RoadKind.PATH -> 1.0
            else -> 1.0
        }
        // Horse: bridleways are favoured over roads, and busy roads are avoided. Shortest: bridleways cost the same as a quiet road.
        Mode.HORSE -> when (kind) {
            RoadKind.BRIDLEWAY -> if (paths) 0.6 else 1.0
            RoadKind.TRACK -> if (paths) 0.8 else 1.0
            RoadKind.SERVICE, RoadKind.OTHER -> 1.1
            RoadKind.SECONDARY -> 1.5
            RoadKind.PRIMARY -> 2.5
            RoadKind.TRUNK -> 4.0
            else -> 1.0
        }
        // A car prefers the faster classes strongly enough that a motorway beats a shorter run of A road.
        Mode.CAR -> when (kind) {
            RoadKind.MOTORWAY -> 0.40
            RoadKind.TRUNK -> 0.50
            RoadKind.PRIMARY -> 0.62
            RoadKind.SECONDARY -> 0.78
            RoadKind.TERTIARY -> 1.0
            RoadKind.RESIDENTIAL -> 1.4
            RoadKind.SERVICE, RoadKind.OTHER -> 2.2
            else -> 3.0
        }
        Mode.BUS -> when (kind) {
            RoadKind.MOTORWAY -> 0.55
            RoadKind.TRUNK -> 0.65
            RoadKind.PRIMARY -> 0.75
            RoadKind.SECONDARY -> 0.85
            RoadKind.TERTIARY -> 1.0
            RoadKind.RESIDENTIAL -> 1.3
            RoadKind.SERVICE, RoadKind.OTHER -> 2.0
            else -> 3.0
        }
        // Trains are planned on the station network and the national track (StationNetwork, TrackGraph), not here.
        Mode.TRAIN -> 1.0
    }

    /** A growable list of ints, unboxed. */
    private class IntList(capacity: Int = 1024) {
        var a = IntArray(capacity)
        var size = 0
        fun add(v: Int) { if (size == a.size) a = a.copyOf(size * 2); a[size++] = v }
        operator fun get(i: Int) = a[i]
        val indices: IntRange get() = IntRange(0, size - 1)
        fun isEmpty() = size == 0
    }

    /** A growable list of doubles, unboxed, that knows its smallest. */
    private class DoubleList(capacity: Int = 1024) {
        var a = DoubleArray(capacity)
        var size = 0
        var min = Double.MAX_VALUE
        fun add(v: Double) { if (size == a.size) a = a.copyOf(size * 2); a[size++] = v; if (v < min) min = v }
        operator fun get(i: Int) = a[i]
        fun recomputeMin() { var m = Double.MAX_VALUE; for (i in 0 until size) if (a[i] < m) m = a[i]; min = m }
    }

    /** Node numbers by point (an open-addressing table of longs, with no boxing); -1 where a point has none. */
    private class NodeIndex {
        private var keys = LongArray(1 shl 16)
        private var vals = IntArray(1 shl 16) { -1 }
        private var used = 0
        private fun slot(key: Long, mask: Int) = ((key * -7046029254386353131L) ushr 32).toInt() and mask
        operator fun get(key: Long): Int {
            val mask = keys.size - 1
            var i = slot(key, mask)
            while (vals[i] >= 0) { if (keys[i] == key) return vals[i]; i = (i + 1) and mask }
            return -1
        }
        fun put(key: Long, v: Int) {
            if (2 * (used + 1) > keys.size) grow()
            val mask = keys.size - 1
            var i = slot(key, mask)
            while (vals[i] >= 0) i = (i + 1) and mask
            keys[i] = key; vals[i] = v; used++
        }
        private fun grow() {
            val ok = keys; val ov = vals
            keys = LongArray(ok.size * 2); vals = IntArray(ok.size * 2) { -1 }
            val mask = keys.size - 1
            for (j in ok.indices) if (ov[j] >= 0) {
                var i = slot(ok[j], mask)
                while (vals[i] >= 0) i = (i + 1) and mask
                keys[i] = ok[j]; vals[i] = ov[j]
            }
        }
    }

    /** A binary min-heap of node numbers by estimated cost, in parallel arrays. */
    private class NodeHeap {
        private var keys = DoubleArray(1024)
        private var vals = IntArray(1024)
        var size = 0
            private set
        fun add(key: Double, v: Int) {
            if (size == keys.size) { keys = keys.copyOf(size * 2); vals = vals.copyOf(size * 2) }
            var i = size++
            while (i > 0) {
                val p = (i - 1) ushr 1
                if (keys[p] <= key) break
                keys[i] = keys[p]; vals[i] = vals[p]; i = p
            }
            keys[i] = key; vals[i] = v
        }
        /** Removes the cheapest and returns its node. */
        fun poll(): Int {
            val top = vals[0]
            val key = keys[--size]; val v = vals[size]
            var i = 0
            while (true) {
                var c = 2 * i + 1
                if (c >= size) break
                if (c + 1 < size && keys[c + 1] < keys[c]) c++
                if (keys[c] >= key) break
                keys[i] = keys[c]; vals[i] = vals[c]; i = c
            }
            if (size > 0) { keys[i] = key; vals[i] = v }
            return top
        }
    }

    internal class Snap(val seg: Int, val t: Double, val lat: Double, val lon: Double, val offM: Double)
    internal class Path(val nodes: IntArray, val edges: IntArray)

    /** A search graph over [ways]. [cancelled] is polled during the work and replaced for each search; [paths] says whether ways for paths are favoured ([reprice] changes it). */
    internal class Graph(ways: List<RoadWay>, private val mode: Mode, midLat: Double, private val prefer: RoutePreference?, private var paths: Boolean, private val avoid: RoutePreference? = null, private val blocked: RoutePreference? = null, var cancelled: () -> Boolean = { false }) {
        private fun checkCancelled() { if (cancelled()) throw Cancelled() }

        private val usePrefer: Boolean get() = paths && prefer != null
        /** How much of the walker's preference for paths is priced in, 0 (none) to 1 (all); see [Session.routeFoot]. */
        var blend = 1.0

        /** Cost of a metre along a favoured route: a strong pull for a bike, a gentle one on foot. */
        private val preferFactor = preferOverride ?: 0.7
        private val cosLat = cos(Math.toRadians(midLat))
        private val names = ArrayList<String?>()
        private val wayName = IntList()
        private val wayKind = ArrayList<RoadKind>()
        // Nodes
        private var nLat = DoubleArray(1024)
        private var nLon = DoubleArray(1024)
        private var nCount = 0
        private var head = IntArray(1024) { -1 }
        private var nDeg = IntArray(1024)        // how many ways touch the node
        private var nLast = IntArray(1024) { -1 }
        // Edges
        private var eTo = IntArray(4096)
        private var eNext = IntArray(4096)
        private var eCost = DoubleArray(4096)
        private var eName = IntArray(4096)
        private var eFrom = IntArray(4096)
        private var eWay = IntArray(4096)         // the way whose cost the edge carries, or -1 for a fixed cost
        private var eFlag = ByteArray(4096)       // 1: on a favoured route, 2: on a way to avoid
        private var eCount = 0
        private var baseNodes = 0                 // nodes and edges of the network itself, before any search adds its own
        private var baseEdges = 0
        // Segments for snapping
        private val segA = IntList()
        private val segB = IntList()
        private val segWay = IntList()
        private val wayFwd = ArrayList<Boolean>()
        private val wayBack = ArrayList<Boolean>()
        private val wayPenalty = DoubleList()
        private val wayCycle = ArrayList<Boolean>()
        private val cycleNodes = java.util.BitSet()

        private val endNode = IntList()
        private val endWay = IntList()

        // Declared before init, which uses them.
        private val onlyCycle: (Int) -> Boolean = { s -> wayCycle[segWay[s]] }
        private val notCycle: (Int) -> Boolean = { s -> !wayCycle[segWay[s]] }

        // ---- a grid of segments, so nearby ones are found without looking at them all ----
        private val cellM = 150.0
        private var gMinLat = 0.0
        private var gMinLon = 0.0
        private var gCellLat = 0.0
        private var gCellLon = 0.0
        private var gW = 1
        private var gH = 1
        private var gEntries = LongArray(0)      // cell number in the high half, segment in the low half; sorted


        init {
            readWays(ways)
            buildGrid()
            stitch()
            if (mode == Mode.BIKE) hopLinks()
            baseNodes = nCount; baseEdges = eCount
        }

        private fun readWays(ways: List<RoadWay>) {
            val index = NodeIndex()   // points within 0.1 m are one junction
            val nameIndex = HashMap<String, Int>()
            var count = 0
            for (w in ways) {
                if ((++count and 255) == 0) checkCancelled()
                val weight = MapMatcher.weight(mode, w.kind)
                if (weight <= 0.0 || w.lat.size < 2) continue
                val penalty = costFactor(mode, w.kind, paths)
                val oneway = if (mode.gaitBased) 0 else w.oneway
                val wi = wayFwd.size
                wayFwd.add(oneway >= 0); wayBack.add(oneway <= 0); wayPenalty.add(penalty); wayCycle.add(w.kind == RoadKind.CYCLEWAY); wayKind.add(w.kind)
                val nm = w.name?.takeIf { it.isNotBlank() }
                wayName.add(if (nm == null) -1 else nameIndex.getOrPut(nm) { names.add(nm); names.size - 1 })
                var prev = -1
                var first = -1
                for (i in w.lat.indices) {
                    val key = ((w.lat[i] * 1e6).roundToLong() shl 32) xor ((w.lon[i] * 1e6).roundToLong() and 0xFFFFFFFFL)
                    var n = index[key]
                    if (n < 0) { n = newNode(w.lat[i], w.lon[i]); index.put(key, n) }
                    if (nLast[n] != wi) { nLast[n] = wi; nDeg[n]++ }
                    if (w.kind == RoadKind.CYCLEWAY) cycleNodes.set(n)
                    if (first < 0) first = n
                    if (prev >= 0 && prev != n) {
                        segA.add(prev); segB.add(n); segWay.add(wi)
                        link(prev, n, wi)
                    }
                    prev = n
                }
                if (first >= 0) { endNode.add(first); endWay.add(wi); if (prev != first) { endNode.add(prev); endWay.add(wi) } }
            }
        }

        private fun cellX(lon: Double) = ((lon - gMinLon) / gCellLon).toInt().coerceIn(0, gW - 1)
        private fun cellY(lat: Double) = ((lat - gMinLat) / gCellLat).toInt().coerceIn(0, gH - 1)

        private fun buildGrid() {
            if (segA.isEmpty()) return
            var minLat = Double.MAX_VALUE; var minLon = Double.MAX_VALUE; var maxLat = -Double.MAX_VALUE; var maxLon = -Double.MAX_VALUE
            for (i in 0 until nCount) {
                if (nLat[i] < minLat) minLat = nLat[i]; if (nLat[i] > maxLat) maxLat = nLat[i]
                if (nLon[i] < minLon) minLon = nLon[i]; if (nLon[i] > maxLon) maxLon = nLon[i]
            }
            gMinLat = minLat; gMinLon = minLon
            gCellLat = cellM / M_PER_DEG
            gCellLon = cellM / (M_PER_DEG * cosLat)
            gW = ((maxLon - minLon) / gCellLon).toInt() + 1
            gH = ((maxLat - minLat) / gCellLat).toInt() + 1
            if (gW.toLong() * gH > Int.MAX_VALUE) { gW = 1; gH = 1 }
            var count = 0
            for (s in segA.indices) count += 1 + (len(segA[s], segB[s]) / (cellM / 2)).toInt()
            val list = LongArray(count)
            var k = 0
            for (s in segA.indices) {
                if ((s and 4095) == 0) checkCancelled()
                val a = segA[s]; val b = segB[s]
                val steps = 1 + (len(a, b) / (cellM / 2)).toInt()
                for (j in 0 until steps) {
                    val t = if (steps == 1) 0.5 else j.toDouble() / (steps - 1)
                    val cell = cellY(nLat[a] + t * (nLat[b] - nLat[a])).toLong() * gW + cellX(nLon[a] + t * (nLon[b] - nLon[a]))
                    list[k++] = (cell shl 32) or s.toLong()
                }
            }
            list.sort()
            gEntries = list
        }

        /** Calls [visit] with each segment indexed in cell ([cx], [cy]). */
        private inline fun inCell(cx: Int, cy: Int, visit: (Int) -> Unit) {
            if (cx < 0 || cy < 0 || cx >= gW || cy >= gH) return
            val key = (cy.toLong() * gW + cx) shl 32
            var lo = 0; var hi = gEntries.size
            while (lo < hi) { val mid = (lo + hi) ushr 1; if (gEntries[mid] < key) lo = mid + 1 else hi = mid }
            var i = lo
            while (i < gEntries.size && (gEntries[i] and -0x100000000L) == key) { visit((gEntries[i] and 0xFFFFFFFFL).toInt()); i++ }
        }

        /** The segment nearest ([lat], [lon]) among those not of way [exceptWay], within [maxM]: segment, position along it, distance. */
        private fun nearest(lat: Double, lon: Double, maxM: Double, exceptWay: Int, biased: Boolean = false, only: ((Int) -> Boolean)? = null): Snap? {
            if (segA.isEmpty()) return null
            val cx0 = cellX(lon); val cy0 = cellY(lat)
            var best = Double.MAX_VALUE; var bs = -1; var bt = 0.0
            // A bike's start or destination leans towards a cycleway beside a road: distance is weighed by the way's cost.
            val scale = if (biased) (if (wayPenalty.size == 0) 1.0 else wayPenalty.min).coerceAtMost(1.0) else 1.0
            val maxRing = (maxM / cellM).toInt() + 1
            for (r in 0..maxRing) {
                for (dy in -r..r) for (dx in -r..r) {
                    if (maxOf(abs(dx), abs(dy)) != r) continue
                    inCell(cx0 + dx, cy0 + dy) { s ->
                        if ((exceptWay < 0 || segWay[s] != exceptWay) && (only == null || only(s))) {
                            val a = segA[s]; val b = segB[s]
                            val ax = (nLon[a] - lon) * M_PER_DEG * cosLat
                            val ay = (nLat[a] - lat) * M_PER_DEG
                            val bx = (nLon[b] - lon) * M_PER_DEG * cosLat
                            val by = (nLat[b] - lat) * M_PER_DEG
                            val ex = bx - ax; val ey = by - ay
                            val l2 = ex * ex + ey * ey
                            val t = if (l2 < 1e-9) 0.0 else ((-ax * ex - ay * ey) / l2).coerceIn(0.0, 1.0)
                            val d = hypot(ax + t * ex, ay + t * ey) * (if (biased) wayPenalty[segWay[s]] else 1.0)
                            if (d < best) { best = d; bs = s; bt = t }
                        }
                    }
                }
                // Anything in a ring further out is at least this far away.
                if (bs >= 0 && best <= r * cellM * scale) break
            }
            if (bs < 0) return null
            val a = segA[bs]; val b = segB[bs]
            val px = nLat[a] + bt * (nLat[b] - nLat[a]); val py = nLon[a] + bt * (nLon[b] - nLon[a])
            val real = dist(lat, lon, px, py)
            if (real > maxM) return null
            return Snap(bs, bt, px, py, real)
        }

        private fun joinBoth(a: Int, b: Int, wi: Int) {
            val c = len(a, b) * wayPenalty[wi]
            addEdge(a, b, c, -1, wi); addEdge(b, a, c, -1, wi)
        }

        /**
         * Map files cut and round ways, so pieces meet end to end or end to side without sharing a point. An end that
         * no other way touches is joined to a way passing within [STITCH_M] metres; an end that already touches one
         * way is also joined to the nearest point of any other way that ends within [STITCH_M] metres of it.
         */
        private fun stitch() {
            for (i in endNode.indices) {
                if ((i and 255) == 0) checkCancelled()
                val n = endNode[i]
                val wi = endWay[i]
                val hit = nearest(nLat[n], nLon[n], STITCH_M, wi) ?: continue
                val a = segA[hit.seg]; val b = segB[hit.seg]
                val nearA = len(n, a) <= STITCH_M && len(n, a) <= len(n, b)
                val nearB = !nearA && len(n, b) <= STITCH_M
                if (nDeg[n] > 1) {
                    // Already part of the network: only weld to a vertex, never to the side of a way.
                    val v = if (nearA) a else if (nearB) b else continue
                    if (v != n) joinBoth(n, v, wi)
                    continue
                }
                if (nearA) joinBoth(n, a, wi)
                else if (nearB) joinBoth(n, b, wi)
                else { joinBoth(n, a, wi); joinBoth(n, b, wi) }
            }
        }

        /** Joins node [n] to the nearest point of a way chosen by [only] within [HOP_M], at the cost of a short crossing. */
        private fun hop(n: Int, exceptWay: Int, only: (Int) -> Boolean) {
            val hit = nearest(nLat[n], nLon[n], HOP_M, exceptWay, false, only) ?: return
            if (hit.offM < 0.5) return
            val v = addVirtual(hit)
            val c = len(n, v) + HOP_COST_M
            addEdge(n, v, c, -1); addEdge(v, n, c, -1)
        }

        /**
         * A cycleway beside a road is joined to the road network only where the map says so, but a rider can cross to
         * it at any side road or along its length. Cycleway points are joined to a road within [HOP_M], and road
         * junctions to a cycleway within [HOP_M], each at the cost of a short crossing.
         */
        private fun hopLinks() {
            if (cycleNodes.isEmpty) return
            val before = nCount
            var made = 0
            for (s in segA.indices) {
                if ((s and 255) == 0) checkCancelled()
                if (!wayCycle[segWay[s]]) continue
                for (n in intArrayOf(segA[s], segB[s])) {
                    if (made >= MAX_HOPS) return
                    hop(n, segWay[s], notCycle); made++
                }
            }
            for (n in 0 until before) {
                if ((n and 255) == 0) checkCancelled()
                if (made >= MAX_HOPS) return
                if (nDeg[n] >= 2 && !cycleNodes.get(n)) { hop(n, -1, onlyCycle); made++ }
            }
        }

        /** The start or destination node [v] may cross to a cycleway close by. */
        fun hopToCycleway(v: Int) { if (!cycleNodes.isEmpty) hop(v, -1, onlyCycle) }

        /** How far the roads and paths reach from node `from`, following the ways as allowed, as words. */
        /** Snaps of the start and destination that lie in the same connected piece, the larger one, when they would not otherwise. */
        fun joinedSnaps(a: Snap, b: Snap, fromLat: Double, fromLon: Double, toLat: Double, toLon: Double): Pair<Snap, Snap> {
            val parent = IntArray(nCount) { it }
            fun find(x: Int): Int { var r = x; while (parent[r] != r) { parent[r] = parent[parent[r]]; r = parent[r] }; return r }
            for (n in 0 until nCount) { if ((n and 4095) == 0) checkCancelled(); var e = head[n]; while (e >= 0) { val ra = find(n); val rb = find(eTo[e]); if (ra != rb) parent[ra] = rb; e = eNext[e] } }
            val ca = find(segA[a.seg]); val cb = find(segA[b.seg])
            if (ca == cb) return Pair(a, b)
            val size = IntArray(nCount)
            for (n in 0 until nCount) size[find(n)]++
            return if (size[ca] >= size[cb]) {
                Pair(a, nearest(toLat, toLon, SNAP_MAX_M, -1, mode == Mode.BIKE) { find(segA[it]) == ca } ?: b)
            } else {
                Pair(nearest(fromLat, fromLon, SNAP_MAX_M, -1, mode == Mode.BIKE) { find(segA[it]) == cb } ?: a, b)
            }
        }

        fun reachM(from: Int): Double {
            val seen = BooleanArray(nCount)
            val stack = IntArray(nCount)
            var sp = 0
            stack[sp++] = from; seen[from] = true
            var metres = 0.0
            while (sp > 0) {
                val n = stack[--sp]
                var e = head[n]
                while (e >= 0) {
                    val m = eTo[e]
                    if (!seen[m]) { seen[m] = true; metres += len(n, m); stack[sp++] = m }
                    e = eNext[e]
                }
            }
            return metres
        }

        private fun newNode(la: Double, lo: Double): Int {
            if (nCount == nLat.size) {
                nLat = nLat.copyOf(nCount * 2); nLon = nLon.copyOf(nCount * 2); head = head.copyOf(nCount * 2).also { for (i in nCount until it.size) it[i] = -1 }
                nDeg = nDeg.copyOf(nCount * 2); nLast = nLast.copyOf(nCount * 2).also { for (i in nCount until it.size) it[i] = -1 }
            }
            nLat[nCount] = la; nLon[nCount] = lo
            return nCount++
        }

        private fun addEdge(a: Int, b: Int, cost: Double, name: Int, way: Int = -1, flag: Int = 0) {
            if (eCount == eTo.size) {
                val n = eCount * 2
                eTo = eTo.copyOf(n); eNext = eNext.copyOf(n); eCost = eCost.copyOf(n); eName = eName.copyOf(n)
                eFrom = eFrom.copyOf(n); eWay = eWay.copyOf(n); eFlag = eFlag.copyOf(n)
            }
            eTo[eCount] = b; eCost[eCount] = cost; eName[eCount] = name; eFrom[eCount] = a; eWay[eCount] = way; eFlag[eCount] = flag.toByte()
            eNext[eCount] = head[a]; head[a] = eCount++
        }

        /** Takes away the nodes and edges that searches have added, leaving the network itself. */
        fun reset() {
            for (e in eCount - 1 downTo baseEdges) head[eFrom[e]] = eNext[e]
            for (n in baseNodes until nCount) head[n] = -1
            eCount = baseEdges; nCount = baseNodes
        }

        /** Prices every way, and so every edge, for [newPaths]. */
        fun reprice(newPaths: Boolean) {
            reset()
            paths = newPaths
            for (i in 0 until wayPenalty.size) {
                val c = costFactor(mode, wayKind[i], paths)
                wayPenalty.a[i] = if (blend < 1.0 && mode == Mode.FOOT && paths && wayKind[i] != RoadKind.STEPS) 1.0 + blend * (c - 1.0) else c
            }
            wayPenalty.recomputeMin()
            for (e in 0 until eCount) {
                val w = eWay[e]
                if (w < 0) continue
                var c = len(eFrom[e], eTo[e]) * wayPenalty[w]
                val f = eFlag[e].toInt()
                if (usePrefer && (f and 1) != 0) c *= preferFactor
                if ((f and 2) != 0) c *= AVOID_FACTOR
                eCost[e] = c
            }
        }

        private fun len(a: Int, b: Int) = dist(nLat[a], nLon[a], nLat[b], nLon[b])

        /** True when [blocked] holds any point along the edge, which may be long: it is looked at every 40 m. */
        private fun blockedAlong(a: Int, b: Int): Boolean {
            val steps = max(1, ceil(len(a, b) / 40.0).toInt())
            for (i in 0..steps) {
                val t = i.toDouble() / steps
                if (blocked!!.near(nLat[a] + t * (nLat[b] - nLat[a]), nLon[a] + t * (nLon[b] - nLon[a]))) return true
            }
            return false
        }

        private fun link(a: Int, b: Int, wi: Int) {
            // Track closed by a disruption is not part of the graph.
            if (blocked != null && blockedAlong(a, b)) return
            var c = len(a, b) * wayPenalty[wi]
            var flag = 0
            if (prefer != null && prefer.near((nLat[a] + nLat[b]) / 2, (nLon[a] + nLon[b]) / 2)) flag = 1
            if (avoid != null && avoid.near((nLat[a] + nLat[b]) / 2, (nLon[a] + nLon[b]) / 2)) flag = flag or 2
            if (usePrefer && (flag and 1) != 0) c *= preferFactor
            if ((flag and 2) != 0) c *= AVOID_FACTOR
            if (wayFwd[wi]) addEdge(a, b, c, wayName[wi], wi, flag)
            if (wayBack[wi]) addEdge(b, a, c, wayName[wi], wi, flag)
        }

        fun nodeLat(n: Int) = nLat[n]
        fun nodeLon(n: Int) = nLon[n]
        fun nameOf(edge: Int): String? = eName[edge].let { if (it < 0) null else names[it] }

        fun snap(lat: Double, lon: Double): Snap? = nearest(lat, lon, SNAP_MAX_M, -1, mode == Mode.BIKE)

        /** A node at the snapped point, joined to both ends of its segment as the way allows. */
        fun addVirtual(s: Snap): Int {
            val v = newNode(s.lat, s.lon)
            val a = segA[s.seg]; val b = segB[s.seg]; val wi = segWay[s.seg]
            val pen = wayPenalty[wi]; val nm = wayName[wi]
            if (wayFwd[wi]) { addEdge(a, v, len(a, v) * pen, nm, wi); addEdge(v, b, len(v, b) * pen, nm, wi) }
            if (wayBack[wi]) { addEdge(b, v, len(b, v) * pen, nm, wi); addEdge(v, a, len(v, a) * pen, nm, wi) }
            return v
        }

        /** Start and destination on the same segment: joined directly, in the direction the way allows. */
        fun connectOnSegment(vs: Int, a: Snap, vd: Int, b: Snap) {
            val wi = segWay[a.seg]
            val c = len(vs, vd) * wayPenalty[wi]
            val forward = b.t >= a.t
            if ((forward && wayFwd[wi]) || (!forward && wayBack[wi])) addEdge(vs, vd, c, wayName[wi], wi)
        }

        /** The shortest path. */
        fun search(from: Int, to: Int): Path? {
            val g = DoubleArray(nCount) { Double.MAX_VALUE }
            val prevNode = IntArray(nCount) { -1 }
            val prevEdge = IntArray(nCount) { -1 }
            val done = BooleanArray(nCount)
            val open = NodeHeap()
            var pops = 0
            g[from] = 0.0
            val hScale = min(1.0, if (wayPenalty.size == 0) 1.0 else wayPenalty.min) * (if (usePrefer) preferFactor else 1.0)   // keeps the estimate under the true cost
            open.add(len(from, to) * hScale, from)
            while (open.size > 0) {
                if ((++pops and 4095) == 0) checkCancelled()
                val n = open.poll()
                if (done[n]) continue
                done[n] = true
                if (n == to) break
                var e = head[n]
                while (e >= 0) {
                    val m = eTo[e]
                    val ng = g[n] + eCost[e]
                    if (!done[m] && ng < g[m]) {
                        g[m] = ng; prevNode[m] = n; prevEdge[m] = e
                        open.add(ng + len(m, to) * hScale, m)
                    }
                    e = eNext[e]
                }
            }
            if (g[to] == Double.MAX_VALUE) return null
            val nodes = ArrayList<Int>()
            val edges = ArrayList<Int>()
            var n = to
            while (n != -1) { nodes.add(n); if (prevEdge[n] >= 0) edges.add(prevEdge[n]); n = prevNode[n] }
            nodes.reverse(); edges.reverse()
            return Path(nodes.toIntArray(), edges.toIntArray())
        }
    }
}
