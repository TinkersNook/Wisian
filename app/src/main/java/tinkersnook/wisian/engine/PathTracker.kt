package tinkersnook.wisian.engine

import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Where the tracker puts the traveller: metres east and north of the engine's origin, how far out it may be (90%), the compass offset it found. */
class TrackerEstimate(val x: Double, val y: Double, val radiusM: Double, val offsetRad: Double, val confident: Boolean)

/**
 * Follows the traveller along the roads of the map when there is no GNSS: many guesses ("hypotheses") of which road
 * they are on and how far along it, each moving at the estimated speed, each weighted by how well the road's direction
 * agrees with the measured heading. Guesses that follow the road when the traveller turns, or carry on where the road ends,
 * lose weight, so the cloud settles on the roads that fit the turns made. Each guess also carries its own speed scale and
 * the angle between the phone and the direction of travel, so both are found as the cloud settles.
 * Positions are metres east and north of the engine's origin. Not thread safe; one thread drives it.
 */
class PathTracker(seed: Long = 7L) {
    private val rnd = Random(seed)

    // ---- the road graph: junction nodes, edges between them, each edge sampled every SAMPLE_M ----
    private var nodeCount = 0
    private var edgeCount = 0
    private var edgeA = IntArray(0)
    private var edgeB = IntArray(0)
    private var edgeLen = DoubleArray(0)
    private var edgeOff = IntArray(0)
    private var edgeCnt = IntArray(0)
    private var edgeOneway = IntArray(0)
    private var edgeKindW = DoubleArray(0)
    private var sx = DoubleArray(0)
    private var sy = DoubleArray(0)
    private var sh = DoubleArray(0)
    private var sEdge = IntArray(0)
    private var sIdx = IntArray(0)
    private var adj: Array<IntArray> = emptyArray()    // node -> codes (edge * 2 + 0 leaving along the edge, + 1 leaving against it)
    private var bridge: Array<IntArray> = emptyArray() // dead-end node -> other junctions within BRIDGE_M: a gap in the map's roads
    private var nodeXs = DoubleArray(0)
    private var nodeYs = DoubleArray(0)
    private var grid = HashMap<Long, IntArray>()
    private var netMode = Mode.BIKE

    // ---- the hypotheses ----
    private var n = 0
    private var pe = IntArray(0)
    private var pd = IntArray(0)
    private var ps = DoubleArray(0)
    private var psc = DoubleArray(0)
    private var po = DoubleArray(0)
    private var pw = DoubleArray(0)
    private var sinceEstimate = 0.0
    private var cached: TrackerEstimate? = null

    val active: Boolean get() = n > 0
    val roadCount: Int get() = edgeCount

    /** Builds the road graph from [ways] (converted to metres from ([lat0], [lon0])) for [mode], and moves the hypotheses onto it. */
    fun setNetwork(ways: List<RoadWay>, lat0: Double, lon0: Double, mode: Mode) {
        val carried = carryOver()
        build(ways, lat0, lon0, mode)
        if (n > 0) putOnNetwork(carried)
    }

    private class Carried(val x: DoubleArray, val y: DoubleArray, val heading: DoubleArray, val w: DoubleArray)

    private fun carryOver(): Carried? {
        if (n == 0 || edgeCount == 0) return null
        val x = DoubleArray(n); val y = DoubleArray(n); val h = DoubleArray(n)
        for (i in 0 until n) {
            val k = sampleAt(pe[i], ps[i])
            x[i] = sx[k]; y[i] = sy[k]; h[i] = if (pd[i] > 0) sh[k] else sh[k] + PI
        }
        return Carried(x, y, h, pw.copyOf(n))
    }

    private fun putOnNetwork(c: Carried?) {
        if (c == null || edgeCount == 0) { n = 0; return }
        var kept = 0
        for (i in 0 until n) {
            val k = nearestSample(c.x[i], c.y[i], CARRY_REACH_M)
            if (k < 0) { pw[i] = 0.0; continue }
            val e = sEdge[k]
            val forward = abs(MapMatcher.angleDiff(sh[k], c.heading[i])) < PI / 2
            pe[i] = e; pd[i] = if (forward) 1 else -1
            ps[i] = if (edgeCnt[e] <= 1) 0.0 else sIdx[k].toDouble() / (edgeCnt[e] - 1) * edgeLen[e]
            kept++
        }
        if (kept < max(5, n / 20)) { n = 0; cached = null; return }
        normalise()
        cached = null
    }

    private fun build(ways: List<RoadWay>, lat0: Double, lon0: Double, mode: Mode) {
        netMode = mode
        val use = ArrayList<RoadWay>()
        for (w in ways) if (w.lat.size >= 2 && MapMatcher.weight(mode, w.kind) > 0.0) use.add(w)
        // A vertex is a junction when it is the end of a way or is used twice (by two ways, or twice by one).
        val count = HashMap<Pair<Double, Double>, Int>()
        val xs = ArrayList<DoubleArray>(); val ys = ArrayList<DoubleArray>()
        for (w in use) {
            val x = DoubleArray(w.lat.size); val y = DoubleArray(w.lat.size)
            for (i in w.lat.indices) {
                val p = Geo.llToXy(w.lat[i], w.lon[i], lat0, lon0); x[i] = p.first; y[i] = p.second
                val key = Pair(p.first, p.second)
                count[key] = (count[key] ?: 0) + 1
            }
            xs.add(x); ys.add(y)
        }
        val nodeIndex = HashMap<Pair<Double, Double>, Int>()
        val nodeX = ArrayList<Double>(); val nodeY = ArrayList<Double>()
        fun node(x: Double, y: Double): Int = nodeIndex.getOrPut(Pair(x, y)) { nodeX.add(x); nodeY.add(y); nodeX.size - 1 }
        val ea = ArrayList<Int>(); val eb = ArrayList<Int>(); val eOne = ArrayList<Int>(); val eW = ArrayList<Double>()
        val polys = ArrayList<DoubleArray>()   // x0, y0, x1, y1, ...
        for ((wi, w) in use.withIndex()) {
            val x = xs[wi]; val y = ys[wi]
            var start = 0
            for (i in 1 until x.size) {
                val isJunction = i == x.size - 1 || (count[Pair(x[i], y[i])] ?: 0) >= 2
                if (!isJunction) continue
                if (i > start) {
                    val poly = DoubleArray((i - start + 1) * 2)
                    for (k in start..i) { poly[(k - start) * 2] = x[k]; poly[(k - start) * 2 + 1] = y[k] }
                    ea.add(node(x[start], y[start])); eb.add(node(x[i], y[i])); eOne.add(w.oneway); eW.add(MapMatcher.weight(mode, w.kind)); polys.add(poly)
                }
                start = i
            }
        }
        nodeCount = nodeX.size
        edgeCount = ea.size
        edgeA = ea.toIntArray(); edgeB = eb.toIntArray(); edgeOneway = eOne.toIntArray(); edgeKindW = eW.toDoubleArray()
        edgeLen = DoubleArray(edgeCount); edgeCnt = IntArray(edgeCount); edgeOff = IntArray(edgeCount)
        var total = 0
        val cnts = IntArray(edgeCount)
        for (e in 0 until edgeCount) {
            val p = polys[e]; var len = 0.0
            for (k in 0 until p.size / 2 - 1) len += hypot(p[k * 2 + 2] - p[k * 2], p[k * 2 + 3] - p[k * 2 + 1])
            edgeLen[e] = len
            cnts[e] = max(2, (len / SAMPLE_M).toInt() + 1)
            edgeOff[e] = total; total += cnts[e]; edgeCnt[e] = cnts[e]
        }
        sx = DoubleArray(total); sy = DoubleArray(total); sh = DoubleArray(total); sEdge = IntArray(total); sIdx = IntArray(total)
        for (e in 0 until edgeCount) {
            val p = polys[e]; val m = p.size / 2
            val cum = DoubleArray(m)
            for (k in 1 until m) cum[k] = cum[k - 1] + hypot(p[k * 2] - p[k * 2 - 2], p[k * 2 + 1] - p[k * 2 - 1])
            var seg = 0
            for (j in 0 until edgeCnt[e]) {
                val d = if (edgeCnt[e] == 1) 0.0 else edgeLen[e] * j / (edgeCnt[e] - 1)
                while (seg < m - 2 && cum[seg + 1] < d) seg++
                val span = cum[seg + 1] - cum[seg]
                val f = if (span <= 1e-9) 0.0 else ((d - cum[seg]) / span).coerceIn(0.0, 1.0)
                val k = edgeOff[e] + j
                sx[k] = p[seg * 2] + f * (p[seg * 2 + 2] - p[seg * 2]); sy[k] = p[seg * 2 + 1] + f * (p[seg * 2 + 3] - p[seg * 2 + 1])
                sh[k] = atan2(p[seg * 2 + 2] - p[seg * 2], p[seg * 2 + 3] - p[seg * 2 + 1]); sEdge[k] = e; sIdx[k] = j
            }
        }
        val lists = Array(nodeCount) { ArrayList<Int>() }
        for (e in 0 until edgeCount) { lists[edgeA[e]].add(e * 2); lists[edgeB[e]].add(e * 2 + 1) }
        adj = Array(nodeCount) { lists[it].toIntArray() }
        nodeXs = nodeX.toDoubleArray(); nodeYs = nodeY.toDoubleArray()
        bridge = findBridges()
        grid = HashMap()
        val cells = HashMap<Long, ArrayList<Int>>()
        for (k in sx.indices) cells.getOrPut(cell(sx[k], sy[k])) { ArrayList() }.add(k)
        for ((key, v) in cells) grid[key] = v.toIntArray()
    }

    /** For each dead end, the junctions of other roads within [BRIDGE_M]: where the map's roads have a small gap a rider can cross. */
    private fun findBridges(): Array<IntArray> {
        val cells = HashMap<Long, ArrayList<Int>>()
        for (v in 0 until nodeCount) cells.getOrPut(cell(nodeXs[v], nodeYs[v])) { ArrayList() }.add(v)
        return Array(nodeCount) { v ->
            if (adj[v].size != 1) return@Array IntArray(0)
            val ownEdge = adj[v][0] / 2
            val ci = floor(nodeXs[v] / CELL_M).toLong(); val cj = floor(nodeYs[v] / CELL_M).toLong()
            val found = ArrayList<Int>()
            for (a in -1..1) for (b in -1..1) for (u in cells[cellKey(ci + a, cj + b)] ?: continue) {
                if (u == v || adj[u].isEmpty()) continue
                if (edgeA[ownEdge] == u || edgeB[ownEdge] == u) continue
                if (hypot(nodeXs[u] - nodeXs[v], nodeYs[u] - nodeYs[v]) <= BRIDGE_M) found.add(u)
            }
            found.toIntArray()
        }
    }

    private fun cell(x: Double, y: Double): Long = cellKey(floor(x / CELL_M).toLong(), floor(y / CELL_M).toLong())
    private fun cellKey(i: Long, j: Long): Long = (i shl 32) xor (j and 0xffffffffL)

    private fun sampleAt(e: Int, s: Double): Int {
        val c = edgeCnt[e]
        val idx = if (c <= 1 || edgeLen[e] <= 0.0) 0 else Math.round(s / edgeLen[e] * (c - 1)).toInt().coerceIn(0, c - 1)
        return edgeOff[e] + idx
    }

    /** Index of the road sample nearest ([x], [y]) within [reach] metres, or -1. */
    private fun nearestSample(x: Double, y: Double, reach: Double): Int {
        val ci = floor(x / CELL_M).toLong(); val cj = floor(y / CELL_M).toLong()
        val span = (reach / CELL_M).toInt() + 1
        var best = -1; var bd = reach * reach
        for (i in -span..span) for (j in -span..span) {
            val list = grid[cellKey(ci + i, cj + j)] ?: continue
            for (k in list) {
                val d = (sx[k] - x) * (sx[k] - x) + (sy[k] - y) * (sy[k] - y)
                if (d < bd) { bd = d; best = k }
            }
        }
        return best
    }

    private fun gauss(): Double = rnd.nextGaussian()

    private fun normalise() {
        var t = 0.0
        for (i in 0 until n) t += pw[i]
        if (t <= 1e-300) { for (i in 0 until n) pw[i] = 1.0 / n } else for (i in 0 until n) pw[i] /= t
    }

    /**
     * Starts the hypotheses on the roads within [radiusM] of ([x], [y]), both ways along each. [offsetSdRad] is how unsure the
     * phone-to-travel angle is (the heading handed to [step] is taken to be right to within it); [scaleSd] how unsure the speed is,
     * as a fraction. Returns false when no road is that near, and nothing is tracked.
     */
    fun start(x: Double, y: Double, radiusM: Double, offsetSdRad: Double, scaleSd: Double): Boolean {
        cached = null
        n = 0
        if (edgeCount == 0) return false
        val ci = floor(x / CELL_M).toLong(); val cj = floor(y / CELL_M).toLong()
        var reach = max(radiusM, 15.0)
        var near = IntArray(0)
        for (attempt in 0 until 3) {
            val span = (reach / CELL_M).toInt() + 1
            val found = ArrayList<Int>()
            for (i in -span..span) for (j in -span..span) {
                val list = grid[cellKey(ci + i, cj + j)] ?: continue
                for (k in list) if (hypot(sx[k] - x, sy[k] - y) <= reach) found.add(k)
            }
            if (found.isNotEmpty()) { near = found.toIntArray(); break }
            reach *= 2.0
        }
        if (near.isEmpty()) return false
        n = PARTICLES
        pe = IntArray(n); pd = IntArray(n); ps = DoubleArray(n); psc = DoubleArray(n); po = DoubleArray(n); pw = DoubleArray(n) { 1.0 / PARTICLES }
        for (i in 0 until n) {
            val k = near[rnd.nextInt(near.size)]
            val e = sEdge[k]
            pe[i] = e; pd[i] = if (rnd.nextBoolean()) 1 else -1
            ps[i] = if (edgeCnt[e] <= 1) 0.0 else sIdx[k].toDouble() / (edgeCnt[e] - 1) * edgeLen[e]
            psc[i] = exp(gauss() * scaleSd)
            po[i] = gauss() * offsetSdRad
        }
        sinceEstimate = ESTIMATE_EVERY_S
        return true
    }

    fun stop() { n = 0; cached = null }

    /** Moves every hypothesis [dt] seconds at [speed] (metres per second) and weights it by [heading] (radians clockwise from north). */
    fun step(dt: Double, speed: Double, heading: Double) {
        if (n == 0 || dt <= 0.0) return
        if (speed > 0.0) {
            for (i in 0 until n) {
                psc[i] = (psc[i] * exp(gauss() * SCALE_WALK * sqrt(dt))).coerceIn(0.5, 2.0)
                move(i, speed * dt * psc[i] * (1.0 + gauss() * SPEED_NOISE))
            }
        }
        for (i in 0 until n) {
            po[i] += gauss() * OFFSET_WALK * sqrt(dt)
            val k = sampleAt(pe[i], ps[i])
            val hp = if (pd[i] > 0) sh[k] else sh[k] + PI
            val diff = MapMatcher.angleDiff(heading - po[i], hp)
            pw[i] *= exp(-0.5 * HEAD_TEMPER * (diff / HEAD_SIGMA) * (diff / HEAD_SIGMA)) + WEIGHT_FLOOR
        }
        normalise()
        var sq = 0.0
        for (i in 0 until n) sq += pw[i] * pw[i]
        if (1.0 / sq < n / 2.0) resample()
        sinceEstimate += dt
    }

    /** Advances hypothesis [i] [ds] metres along its road, choosing a road at each junction passed. */
    private fun move(i: Int, ds: Double) {
        var e = pe[i]; var d = pd[i]; var s = ps[i] + d * ds
        var guard = 0
        while (guard++ < 12) {
            val len = edgeLen[e]
            val beyond = if (d > 0) s - len else -s      // metres past the end of the road in the direction of travel
            if (beyond < 0.0) break
            val node = if (d > 0) edgeB[e] else edgeA[e]
            val code = choose(node, e, headingAt(e, d, if (d > 0) len else 0.0))
            if (code < 0) {                              // a dead end: turn round
                d = -d
                s = if (d > 0) beyond else len - beyond
            } else {
                e = code / 2; d = if (code % 2 == 0) 1 else -1
                s = if (d > 0) beyond else edgeLen[e] - beyond
            }
        }
        pe[i] = e; pd[i] = d; ps[i] = s.coerceIn(0.0, edgeLen[e])
    }

    private fun headingAt(e: Int, d: Int, s: Double): Double {
        val k = sampleAt(e, s)
        return if (d > 0) sh[k] else sh[k] + PI
    }

    /** The road to take on leaving [node] after arriving by [edge] heading [arrive]: straight on is likelier; -1 at a dead end. */
    private fun choose(node: Int, edge: Int, arrive: Double): Int {
        val opts = adj[node]
        var total = 0.0
        var count = 0
        val w = DoubleArray(opts.size)
        for ((j, code) in opts.withIndex()) {
            val e = code / 2
            if (e == edge) continue
            val leaving = code % 2 == 0
            if ((netMode == Mode.CAR || netMode == Mode.BUS) && edgeOneway[e] != 0 && (edgeOneway[e] == 1) != leaving) continue
            val h = if (leaving) sh[edgeOff[e]] else sh[edgeOff[e] + edgeCnt[e] - 1] + PI
            val diff = MapMatcher.angleDiff(h, arrive)
            w[j] = (exp(-0.5 * (diff / TURN_SIGMA) * (diff / TURN_SIGMA)) + TURN_FLOOR) * edgeKindW[e]
            total += w[j]; count++
        }
        if (count == 0 || total <= 0.0) return crossGap(node, edge, arrive)
        var r = rnd.nextDouble() * total
        var last = -1
        for ((j, code) in opts.withIndex()) {
            if (w[j] <= 0.0) continue
            last = code
            r -= w[j]
            if (r <= 0.0) return code
        }
        return last
    }

    /** At a dead end, the road to take on the far side of a small gap in the map ahead; -1 when there is none and the traveller must turn round. */
    private fun crossGap(node: Int, edge: Int, arrive: Double): Int {
        if (bridge[node].isEmpty() || rnd.nextDouble() > BRIDGE_CROSS_P) return -1
        var best = -1; var total = 0.0
        val ws = ArrayList<Pair<Int, Double>>()
        for (b in bridge[node]) {
            val toward = atan2(nodeXs[b] - nodeXs[node], nodeYs[b] - nodeYs[node])
            if (abs(MapMatcher.angleDiff(toward, arrive)) > PI / 2) continue
            for (code in adj[b]) {
                val e = code / 2
                if (e == edge) continue
                val leaving = code % 2 == 0
                if ((netMode == Mode.CAR || netMode == Mode.BUS) && edgeOneway[e] != 0 && (edgeOneway[e] == 1) != leaving) continue
                val h = if (leaving) sh[edgeOff[e]] else sh[edgeOff[e] + edgeCnt[e] - 1] + PI
                val diff = MapMatcher.angleDiff(h, arrive)
                if (abs(diff) > BRIDGE_TURN_MAX) continue
                val w = (exp(-0.5 * (diff / TURN_SIGMA) * (diff / TURN_SIGMA)) + TURN_FLOOR) * edgeKindW[e]
                ws.add(Pair(code, w)); total += w
            }
        }
        if (ws.isEmpty() || total <= 0.0) return -1
        var r = rnd.nextDouble() * total
        for ((code, w) in ws) { best = code; r -= w; if (r <= 0.0) return code }
        return best
    }

    private fun resample() {
        val ne = IntArray(n); val nd = IntArray(n); val ns = DoubleArray(n); val nsc = DoubleArray(n); val no = DoubleArray(n)
        var c = pw[0]; var j = 0
        val u0 = rnd.nextDouble() / n
        for (i in 0 until n) {
            val u = u0 + i.toDouble() / n
            while (u > c && j < n - 1) { j++; c += pw[j] }
            ne[i] = pe[j]; nd[i] = pd[j]
            ns[i] = (ps[j] + gauss() * ROUGHEN_M).coerceIn(0.0, edgeLen[pe[j]])
            nsc[i] = (psc[j] * exp(gauss() * 0.02)).coerceIn(0.5, 2.0)
            no[i] = po[j] + gauss() * 0.006
        }
        pe = ne; pd = nd; ps = ns; psc = nsc; po = no
        for (i in 0 until n) pw[i] = 1.0 / n
    }

    /** The caller has turned the heading it hands in by [deltaRad]: every hypothesis's offset follows, so the match is unchanged. */
    fun shiftOffset(deltaRad: Double) {
        for (i in 0 until n) po[i] += deltaRad
        cached = null
    }

    /** Where the traveller most likely is, how far out (90%), and the offset found; null when nothing is tracked. */
    fun estimate(): TrackerEstimate? {
        if (n == 0) return null
        cached?.let { if (sinceEstimate < ESTIMATE_EVERY_S) return it }
        sinceEstimate = 0.0
        val px = DoubleArray(n); val py = DoubleArray(n)
        for (i in 0 until n) { val k = sampleAt(pe[i], ps[i]); px[i] = sx[k]; py[i] = sy[k] }
        // The densest spot: the hypothesis with the most weight within DENSITY_M of it, found through a coarse grid.
        val cells = HashMap<Long, ArrayList<Int>>()
        for (i in 0 until n) cells.getOrPut(cell(px[i], py[i])) { ArrayList() }.add(i)
        var best = 0; var bestW = -1.0
        for (i in 0 until n) {
            val ci = floor(px[i] / CELL_M).toLong(); val cj = floor(py[i] / CELL_M).toLong()
            var w = 0.0
            for (a in -2..2) for (b in -2..2) {
                val list = cells[cellKey(ci + a, cj + b)] ?: continue
                for (m in list) if (hypot(px[m] - px[i], py[m] - py[i]) <= DENSITY_M) w += pw[m]
            }
            if (w > bestW) { bestW = w; best = i }
        }
        var cx = 0.0; var cy = 0.0; var cw = 0.0; var oo = 0.0
        for (i in 0 until n) if (hypot(px[i] - px[best], py[i] - py[best]) < CORE_M) { cx += pw[i] * px[i]; cy += pw[i] * py[i]; oo += pw[i] * po[i]; cw += pw[i] }
        if (cw <= 0.0) { cx = px[best]; cy = py[best]; cw = 1.0; oo = po[best] }
        cx /= cw; cy /= cw; oo /= cw
        val order = (0 until n).sortedBy { hypot(px[it] - cx, py[it] - cy) }
        var acc = 0.0; var r90 = 0.0
        for (i in order) { acc += pw[i]; r90 = hypot(px[i] - cx, py[i] - cy); if (acc >= 0.9) break }
        val result = TrackerEstimate(cx, cy, r90 * CIRCLE_GROWTH + CIRCLE_FLOOR_M, oo, confident = cw >= CONFIDENT_SHARE && r90 <= CONFIDENT_RADIUS_M)
        cached = result
        return result
    }

    companion object {
        const val PARTICLES = 600
        const val SAMPLE_M = 10.0
        const val CELL_M = 50.0
        const val CARRY_REACH_M = 40.0         // a hypothesis further than this from the new roads is dropped when the roads are reloaded
        const val BRIDGE_M = 30.0              // a dead end this near another road's end is taken to be a gap in the map, not the end of the way
        const val BRIDGE_CROSS_P = 0.7         // share of hypotheses that cross a gap; the rest turn round, as at a real dead end
        const val BRIDGE_TURN_MAX = 1.2217     // 70 degrees: the road across a gap must roughly continue the way in
        const val SPEED_NOISE = 0.05
        const val SCALE_WALK = 0.008           // per root second: how fast a hypothesis's speed scale may wander
        const val OFFSET_WALK = 0.0004         // per root second, radians
        const val HEAD_SIGMA = 0.5236          // 30 degrees
        const val HEAD_TEMPER = 0.3            // weighs the heading softly so the cloud keeps its spread (an honest circle)
        const val WEIGHT_FLOOR = 0.02
        const val TURN_SIGMA = 0.7854          // 45 degrees: straight on is likelier than a sharp turn
        const val TURN_FLOOR = 0.05
        const val ROUGHEN_M = 10.0             // spread added along the road when resampling
        const val ESTIMATE_EVERY_S = 1.0
        const val DENSITY_M = 80.0
        const val CORE_M = 150.0
        const val CIRCLE_GROWTH = 1.3          // the 90% circle was a little tight when the phone is carried loose
        const val CIRCLE_FLOOR_M = 10.0
        const val CONFIDENT_SHARE = 0.6        // share of the weight near the densest spot
        const val CONFIDENT_RADIUS_M = 300.0
    }
}
