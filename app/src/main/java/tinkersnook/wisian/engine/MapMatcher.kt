package tinkersnook.wisian.engine

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Map highway classes that matter for matching. */
enum class RoadKind {
    MOTORWAY, TRUNK, PRIMARY, SECONDARY, TERTIARY, RESIDENTIAL, SERVICE, TRACK, CYCLEWAY, PATH, FOOTWAY, STEPS, OTHER, BRIDLEWAY, RAIL;

    companion object {
        /** The class for an OpenStreetMap `highway` value, or null if it is not a way to travel along. */
        fun fromHighway(value: String): RoadKind? = when (value) {
            "motorway", "motorway_link" -> MOTORWAY
            "trunk", "trunk_link" -> TRUNK
            "primary", "primary_link" -> PRIMARY
            "secondary", "secondary_link" -> SECONDARY
            "tertiary", "tertiary_link" -> TERTIARY
            "residential", "unclassified", "living_street" -> RESIDENTIAL
            "service" -> SERVICE
            "track" -> TRACK
            "cycleway" -> CYCLEWAY
            "path" -> PATH
            "bridleway" -> BRIDLEWAY
            "footway", "pedestrian" -> FOOTWAY
            "steps" -> STEPS
            "road" -> OTHER
            else -> null
        }

        /** The class for an OpenStreetMap `railway` value that trains run on, or null for anything else (stations, platforms, disused track). */
        fun fromRailway(value: String): RoadKind? = when (value) {
            "rail", "light_rail", "subway", "preserved" -> RAIL
            else -> null
        }
    }
}

/** A way from the map: a polyline of latitude/longitude points. */
/** [oneway] is 1 when the way can be travelled only from its first point to its last, -1 for the reverse, 0 for both ways. */
class RoadWay(val id: Long, val kind: RoadKind, val lat: DoubleArray, val lon: DoubleArray, val name: String? = null, val oneway: Int = 0)

/**
 * The way the position was matched to. [bearing] is the direction of travel along it, radians clockwise from north.
 * ([snapX], [snapY]) is the position itself when it is past the end of the matched segment, so nothing pulls it back.
 */
class MatchResult(
    val wayId: Long,
    val kind: RoadKind,
    val snapX: Double,
    val snapY: Double,
    val bearing: Double,
    val headingDiff: Double,
    val posterior: Double,
)

/**
 * Snaps an estimated position and heading to the ways of a map. Each way within reach scores by how close it is and
 * how well its direction agrees with the heading, weighted by how likely that kind of way is for the travel mode.
 * "Not on any known way" is a hypothesis too, so open ground, or a path missing from the map, gives no match. The
 * result is the best way's share of all the hypotheses; parallel ways close together share it, so a lone way is
 * needed for a confident match. Positions are metres east and north of the engine's origin.
 */
class MapMatcher {
    private var ax = DoubleArray(0)
    private var ay = DoubleArray(0)
    private var bx = DoubleArray(0)
    private var by = DoubleArray(0)
    private var seg = IntArray(0)          // index into [kinds] and [ids] for each segment
    private var kinds = emptyList<RoadKind>()
    private var ids = LongArray(0)
    var lastWayId = -1L
        private set

    val wayCount: Int get() = ids.size

    // Road graph: a node is a point shared by ways (or a way's own vertex); lets the matcher tell which ways join.
    private var nodeA = IntArray(0)
    private var nodeB = IntArray(0)
    private var adj = emptyList<MutableList<IntArray>>()   // node -> (neighbour node, length in cm)
    private var nodeWays = emptyList<MutableSet<Int>>()    // node -> ways through it
    private var lastSeg = -1
    private var lastX = 0.0
    private var lastY = 0.0

    /** Replaces the ways, converting them to metres from ([lat0], [lon0]). */
    fun setWays(ways: List<RoadWay>, lat0: Double, lon0: Double) {
        var n = 0
        for (w in ways) n += max(0, w.lat.size - 1)
        ax = DoubleArray(n); ay = DoubleArray(n); bx = DoubleArray(n); by = DoubleArray(n); seg = IntArray(n)
        ids = LongArray(ways.size) { ways[it].id }
        kinds = ways.map { it.kind }
        var s = 0
        for ((wi, w) in ways.withIndex()) {
            for (i in 0 until w.lat.size - 1) {
                val a = Geo.llToXy(w.lat[i], w.lon[i], lat0, lon0)
                val b = Geo.llToXy(w.lat[i + 1], w.lon[i + 1], lat0, lon0)
                ax[s] = a.first; ay[s] = a.second; bx[s] = b.first; by[s] = b.second; seg[s] = wi
                s++
            }
        }
        buildGraph()
    }

    private fun buildGraph() {
        val index = HashMap<Pair<Double, Double>, Int>()
        val adjL = ArrayList<MutableList<IntArray>>()
        val nw = ArrayList<MutableSet<Int>>()
        fun node(x: Double, y: Double): Int = index.getOrPut(Pair(x, y)) { adjL.add(ArrayList()); nw.add(HashSet()); adjL.size - 1 }
        nodeA = IntArray(ax.size); nodeB = IntArray(ax.size)
        for (s in ax.indices) {
            val a = node(ax[s], ay[s]); val b = node(bx[s], by[s])
            nodeA[s] = a; nodeB[s] = b
            val len = (hypot(bx[s] - ax[s], by[s] - ay[s]) * 100).toInt()
            adjL[a].add(intArrayOf(b, len)); adjL[b].add(intArrayOf(a, len))
            nw[a].add(seg[s]); nw[b].add(seg[s])
        }
        adj = adjL; nodeWays = nw
        lastSeg = -1
    }

    /**
     * Ways that can be reached from the last confident match by travelling at most [reachM] along the network,
     * or null when there is no last match to measure from.
     */
    private fun reachableWays(reachM: Double): BooleanArray? {
        if (lastSeg !in ax.indices) return null
        val ok = BooleanArray(ids.size)
        ok[seg[lastSeg]] = true
        val limit = (reachM * 100).toLong()
        val dist = HashMap<Int, Long>()
        val pq = java.util.PriorityQueue<LongArray>(compareBy { it[0] })
        val da = (hypot(lastX - ax[lastSeg], lastY - ay[lastSeg]) * 100).toLong()
        val db = (hypot(lastX - bx[lastSeg], lastY - by[lastSeg]) * 100).toLong()
        pq.add(longArrayOf(da, nodeA[lastSeg].toLong())); pq.add(longArrayOf(db, nodeB[lastSeg].toLong()))
        while (pq.isNotEmpty()) {
            val c = pq.poll() ?: break
            val n = c[1].toInt()
            if (c[0] > limit) break
            if (dist.containsKey(n)) continue
            dist[n] = c[0]
            for (w in nodeWays[n]) ok[w] = true
            for (e in adj[n]) if (!dist.containsKey(e[0])) pq.add(longArrayOf(c[0] + e[1], e[0].toLong()))
        }
        return ok
    }

    fun clear() {
        setWays(emptyList(), 0.0, 0.0)
        lastWayId = -1L
    }

    /**
     * The best way for a position ([x], [y]) with standard deviation [sigmaPos] metres, travelling along [heading]
     * (radians clockwise from north) with standard deviation [sigmaHead] radians, or null if no way is a confident match.
     */
    fun match(x: Double, y: Double, heading: Double, sigmaPos: Double, sigmaHead: Double, mode: Mode, travelledM: Double = -1.0): MatchResult? {
        if (ax.isEmpty()) return null
        val reachable = if (travelledM >= 0.0) reachableWays(travelledM * REACH_MARGIN + REACH_SLACK_M + sigmaPos) else null
        val sp2 = sigmaPos * sigmaPos + ROAD_SIGMA_M * ROAD_SIGMA_M
        val sh2 = sigmaHead * sigmaHead + ROAD_BEARING_SIGMA * ROAD_BEARING_SIGMA
        val reach = 3.0 * sqrt(sp2)
        // Per way, the best segment the position projects onto; a segment it has passed the end of counts only
        // when no segment of that way has it alongside, and then never pulls the position.
        val n = ids.size
        val best = DoubleArray(n)
        val bestSeg = IntArray(n) { -1 }
        val bestT = DoubleArray(n)
        val capBest = DoubleArray(n)
        val capSeg = IntArray(n) { -1 }
        for (s in ax.indices) {
            val w = weight(mode, kinds[seg[s]])
            if (w <= 0.0) continue
            val dx = bx[s] - ax[s]
            val dy = by[s] - ay[s]
            val len2 = dx * dx + dy * dy
            if (len2 < 1e-6) continue
            val tRaw = ((x - ax[s]) * dx + (y - ay[s]) * dy) / len2
            val t = tRaw.coerceIn(0.0, 1.0)
            val d = hypot(x - (ax[s] + t * dx), y - (ay[s] + t * dy))
            if (d > reach) continue
            val diff = undirectedDiff(heading, atan2(dx, dy))
            var score = w * exp(-d * d / (2.0 * sp2)) * exp(-diff * diff / (2.0 * sh2))
            val wi = seg[s]
            if (ids[wi] == lastWayId) score *= STICKY
            if (reachable != null && !reachable[wi]) score *= UNREACHABLE
            if (tRaw in 0.0..1.0) {
                if (score > best[wi]) { best[wi] = score; bestSeg[wi] = s; bestT[wi] = t }
            } else if (score > capBest[wi]) {
                capBest[wi] = score; capSeg[wi] = s
            }
        }
        var total = OFF_NETWORK
        var top = -1
        var topScore = 0.0
        var topIsCap = false
        for (wi in 0 until n) {
            val cap = bestSeg[wi] < 0
            val score = if (cap) capBest[wi] else best[wi]
            if (score <= 0.0) continue
            total += score
            if (score > topScore) { top = wi; topScore = score; topIsCap = cap }
        }
        if (top < 0) return null
        val posterior = topScore / total
        if (posterior < MIN_POSTERIOR) return null
        val s = if (topIsCap) capSeg[top] else bestSeg[top]
        val dx = bx[s] - ax[s]
        val dy = by[s] - ay[s]
        val forward = atan2(dx, dy)
        val along = if (abs(angleDiff(heading, forward)) <= PI / 2) forward else forward + PI
        lastSeg = s
        lastX = if (topIsCap) x else ax[s] + bestT[top] * dx
        lastY = if (topIsCap) y else ay[s] + bestT[top] * dy
        return MatchResult(
            ids[top], kinds[top],
            if (topIsCap) x else ax[s] + bestT[top] * dx,
            if (topIsCap) y else ay[s] + bestT[top] * dy,
            along.mod(2 * PI), angleDiff(heading, along), posterior,
        )
    }

    /** A place on a way near a position: its segment, how far along that segment (0 to 1), the point, and what the way is. */
    class Cand(
        val seg: Int, val t: Double, val x: Double, val y: Double, val wayId: Long, val kind: RoadKind,
        val weight: Double, val dist: Double, val bearing: Double,
    )

    /** The nearest place on each way within [radiusM] of ([x], [y]) that is open to [mode], the [limit] nearest of them. */
    fun candidates(x: Double, y: Double, radiusM: Double, mode: Mode, limit: Int): List<Cand> {
        val n = ids.size
        val bestD = DoubleArray(n) { Double.MAX_VALUE }
        val bestS = IntArray(n) { -1 }
        val bestT = DoubleArray(n)
        for (s in ax.indices) {
            val wi = seg[s]
            if (weight(mode, kinds[wi]) <= 0.0) continue
            val dx = bx[s] - ax[s]
            val dy = by[s] - ay[s]
            val len2 = dx * dx + dy * dy
            if (len2 < 1e-6) continue
            val t = (((x - ax[s]) * dx + (y - ay[s]) * dy) / len2).coerceIn(0.0, 1.0)
            val d = hypot(x - (ax[s] + t * dx), y - (ay[s] + t * dy))
            if (d <= radiusM && d < bestD[wi]) { bestD[wi] = d; bestS[wi] = s; bestT[wi] = t }
        }
        return (0 until n).filter { bestS[it] >= 0 }.sortedBy { bestD[it] }.take(limit).map { wi ->
            val s = bestS[wi]
            val t = bestT[wi]
            Cand(s, t, ax[s] + t * (bx[s] - ax[s]), ay[s] + t * (by[s] - ay[s]), ids[wi], kinds[wi], weight(mode, kinds[wi]), bestD[wi], atan2(bx[s] - ax[s], by[s] - ay[s]))
        }
    }

    /** Distances along the network from a place, to the ends of every segment reached within a limit. */
    class Reach internal constructor(internal val from: Cand, internal val dist: HashMap<Int, Double>)

    /** The network distances from [a] (metres along the ways) as far as [limitM]. */
    fun reachFrom(a: Cand, limitM: Double): Reach {
        val dist = HashMap<Int, Double>()
        val len = hypot(bx[a.seg] - ax[a.seg], by[a.seg] - ay[a.seg])
        val pq = java.util.PriorityQueue<DoubleArray>(compareBy { it[0] })
        pq.add(doubleArrayOf(a.t * len, nodeA[a.seg].toDouble())); pq.add(doubleArrayOf((1.0 - a.t) * len, nodeB[a.seg].toDouble()))
        while (pq.isNotEmpty()) {
            val c = pq.poll() ?: break
            if (c[0] > limitM) break
            val node = c[1].toInt()
            if (dist.containsKey(node)) continue
            dist[node] = c[0]
            for (e in adj[node]) if (!dist.containsKey(e[0])) pq.add(doubleArrayOf(c[0] + e[1] / 100.0, e[0].toDouble()))
        }
        return Reach(a, dist)
    }

    /** The distance along the ways from the start of [r] to [b], or null when [b] was not reached. */
    fun along(r: Reach, b: Cand): Double? {
        val len = hypot(bx[b.seg] - ax[b.seg], by[b.seg] - ay[b.seg])
        var best = if (r.from.seg == b.seg) abs(b.t - r.from.t) * len else Double.MAX_VALUE
        r.dist[nodeA[b.seg]]?.let { best = min(best, it + b.t * len) }
        r.dist[nodeB[b.seg]]?.let { best = min(best, it + (1.0 - b.t) * len) }
        return if (best == Double.MAX_VALUE) null else best
    }

    fun remember(wayId: Long) { lastWayId = wayId }

    companion object {
        const val ROAD_SIGMA_M = 6.0                     // how far a rider is from the way's centre line
        const val ROAD_BEARING_SIGMA = 0.14              // 8 degrees: ways bend within a segment
        const val OFF_NETWORK = 0.12                     // weight of "on no known way", against 1 for a perfect match
        const val STICKY = 1.5                           // the current way is favoured, so a junction does not flip the match
        const val UNREACHABLE = 0.1                      // score factor for a way that cannot be reached from the last match in the distance travelled
        const val REACH_MARGIN = 2.0                     // reach allowed beyond the distance travelled, for speed and step errors
        const val REACH_SLACK_M = 20.0                   // plus this much, and the position spread
        const val MIN_POSTERIOR = 0.25                   // low on purpose: the pull is scaled by this share, so a doubtful match moves the position little

        /** Signed difference [a] - [b] folded to (-pi, pi]. */
        fun angleDiff(a: Double, b: Double): Double {
            var d = (a - b).mod(2 * PI)
            if (d > PI) d -= 2 * PI
            return d
        }

        /** Angle between two directions ignoring which way along the line, 0..pi/2. */
        fun undirectedDiff(a: Double, b: Double): Double {
            val d = abs(angleDiff(a, b))
            return min(d, PI - d)
        }

        /** How likely each kind of way is for a travel mode; 0 excludes it. */
        fun weight(mode: Mode, kind: RoadKind): Double = when (mode) {
            Mode.FOOT -> when (kind) {
                RoadKind.FOOTWAY, RoadKind.PATH, RoadKind.BRIDLEWAY, RoadKind.TRACK, RoadKind.RESIDENTIAL -> 1.0
                RoadKind.SERVICE, RoadKind.TERTIARY -> 0.8
                RoadKind.CYCLEWAY -> 0.7
                RoadKind.SECONDARY, RoadKind.STEPS, RoadKind.OTHER -> 0.5
                RoadKind.PRIMARY -> 0.4
                RoadKind.TRUNK -> 0.2
                RoadKind.MOTORWAY, RoadKind.RAIL -> 0.0
            }
            Mode.BIKE -> when (kind) {
                RoadKind.CYCLEWAY, RoadKind.RESIDENTIAL -> 1.0
                RoadKind.PATH, RoadKind.BRIDLEWAY, RoadKind.TRACK, RoadKind.TERTIARY -> 0.9
                RoadKind.SERVICE, RoadKind.SECONDARY -> 0.8
                RoadKind.PRIMARY -> 0.6
                RoadKind.FOOTWAY, RoadKind.OTHER -> 0.5
                RoadKind.TRUNK -> 0.2
                RoadKind.STEPS -> 0.1
                RoadKind.MOTORWAY, RoadKind.RAIL -> 0.0
            }
            // Horse: bridleways and tracks, then quiet roads. Footpaths, cycleways and steps are not open to horses.
            Mode.HORSE -> when (kind) {
                RoadKind.BRIDLEWAY, RoadKind.TRACK -> 1.0
                RoadKind.RESIDENTIAL, RoadKind.SERVICE, RoadKind.TERTIARY -> 0.8
                RoadKind.OTHER -> 0.5
                RoadKind.SECONDARY -> 0.4
                RoadKind.PRIMARY -> 0.2
                RoadKind.TRUNK -> 0.1
                RoadKind.PATH, RoadKind.CYCLEWAY, RoadKind.FOOTWAY, RoadKind.STEPS, RoadKind.MOTORWAY, RoadKind.RAIL -> 0.0
            }
            Mode.CAR, Mode.BUS -> when (kind) {
                RoadKind.MOTORWAY, RoadKind.TRUNK, RoadKind.PRIMARY, RoadKind.SECONDARY, RoadKind.TERTIARY, RoadKind.RESIDENTIAL -> 1.0
                RoadKind.SERVICE, RoadKind.OTHER -> 0.6
                RoadKind.TRACK -> 0.3
                RoadKind.CYCLEWAY, RoadKind.PATH, RoadKind.BRIDLEWAY, RoadKind.FOOTWAY, RoadKind.STEPS, RoadKind.RAIL -> 0.0
            }
            // Train: only railway track.
            Mode.TRAIN -> if (kind == RoadKind.RAIL || kind == RoadKind.FOOTWAY) 1.0 else 0.0
        }
    }
}
