package tinkersnook.wisian.engine

import java.util.PriorityQueue
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * The railway track as a plain graph of its points, for drawing the way a train runs between two stations. Ways that meet
 * (to within a few metres) are joined, and the short gap where the map leaves out a tunnel is bridged at extra cost. A place
 * is snapped to the nearest point along the track, not to the nearest vertex, so a station on a long straight stretch starts
 * the line where the station is.
 */
class TrackGraph(rails: List<RoadWay>, private val stitchM: Double = STITCH_M, interchangeM: Double = 0.0) {
    private val gaps = HashSet<Long>()
    private val stitched = HashSet<Long>()   // short links made to join a way end to the track beside it
    /** Links between tracks used by the last route found (for tests). */
    @Volatile var linksCrossed = 0
    private var lat = DoubleArray(1024)
    private var lon = DoubleArray(1024)
    private var n = 0
    private var lineAt = IntArray(0)
    private val table: IntArray
    private val mask: Int

    private lateinit var adjStart: IntArray
    private lateinit var adjTo: IntArray
    private lateinit var adjCost: FloatArray

    // The track segments, for finding the nearest one to a place.
    private var segA = IntArray(0)
    private var segB = IntArray(0)
    private lateinit var cellKeys: LongArray
    private lateinit var cellSegs: IntArray

    init {
        var points = 0
        for (w in rails) points += w.lat.size
        var size = 1024
        while (size < points * 2) size = size shl 1
        table = IntArray(size) { -1 }
        mask = size - 1
        val ea = IntList(); val eb = IntList()
        val lineKeys = HashMap<String, Int>()
        for (w in rails) {
            var prev = -1
            val lk = if (interchangeM > 0) lineKeys.getOrPut(lineOf(w.name)) { lineKeys.size } else 0
            for (i in w.lat.indices) {
                val id = node(w.lat[i], w.lon[i])
                if (interchangeM > 0) { if (lineAt.size <= id) lineAt = lineAt.copyOf(max(id + 1, lineAt.size * 2)).also { java.util.Arrays.fill(it, lineAt.size, it.size, -1) }; if (lineAt[id] < 0) lineAt[id] = lk }
                if (prev >= 0 && id != prev) { ea.add(prev); eb.add(id) }
                prev = id
            }
        }
        stitch(ea, eb)
        if (interchangeM > 0) interchanges(ea, eb, interchangeM)
        val m = ea.size
        segA = ea.toArray(); segB = eb.toArray()
        val deg = IntArray(n + 1)
        for (i in 0 until m) { deg[segA[i]]++; deg[segB[i]]++ }
        adjStart = IntArray(n + 1)
        for (i in 0 until n) adjStart[i + 1] = adjStart[i] + deg[i]
        adjTo = IntArray(adjStart[n]); adjCost = FloatArray(adjStart[n])
        val fill = adjStart.copyOf()
        for (i in 0 until m) {
            val a = segA[i]; val b = segB[i]
            val d = dist(a, b).toFloat()
            adjTo[fill[a]] = b; adjCost[fill[a]++] = d
            adjTo[fill[b]] = a; adjCost[fill[b]++] = d
        }
        indexSegments()
    }

    private fun dist(a: Int, b: Int) = dm(lat[a], lon[a], lat[b], lon[b])

    private fun key(la: Double, lo: Double): Long = ((la * 1e5).roundToLong()) * 4_000_003L + (lo * 1e5).roundToLong()

    private fun node(la: Double, lo: Double): Int {
        val k = key(la, lo)
        var h = ((k * -7046029254386353131L) ushr 33).toInt() and mask
        while (true) {
            val v = table[h]
            if (v < 0) {
                if (n == lat.size) { lat = lat.copyOf(n * 2); lon = lon.copyOf(n * 2) }
                lat[n] = la; lon[n] = lo; table[h] = n
                return n++
            }
            if (key(lat[v], lon[v]) == k) return v
            h = (h + 1) and mask
        }
    }

    /**
     * Joins a way that ends within a few metres of another way, at that point of the other way (splitting it there), and
     * bridges the gap of a tunnel left out of the map: two loose ends close together with nothing joining them.
     */
    private fun stitch(ea: IntList, eb: IntList) {
        val degree = IntArray(n)
        val nb1 = IntArray(n) { -1 }; val nb2 = IntArray(n) { -1 }
        for (i in ea.indices) {
            val a = ea[i]; val b = eb[i]
            degree[a]++; degree[b]++
            if (nb1[a] < 0) nb1[a] = b else nb2[a] = b
            if (nb1[b] < 0) nb1[b] = a else nb2[b] = a
        }
        // A loose end has one way, or two ways leaving it the same side (a V: the ways start there, neither carries on through it).
        val ends = (0 until n).filter { v ->
            degree[v] == 1 || (degree[v] == 2 && nb2[v] >= 0 && run {
                val kx = cos(Math.toRadians(lat[v]))
                val ux = (lon[nb1[v]] - lon[v]) * kx; val uy = lat[nb1[v]] - lat[v]
                val wx = (lon[nb2[v]] - lon[v]) * kx; val wy = lat[nb2[v]] - lat[v]
                val lu = hypot(ux, uy); val lw = hypot(wx, wy)
                lu > 0 && lw > 0 && (ux * wx + uy * wy) / (lu * lw) > -0.34
            })
        }
        val ky = NetParams.M_PER_DEG
        // The segments by place, to find the nearest one to each loose end.
        val cell = 0.0005
        val pairs = LongList()
        for (i in ea.indices) {
            val a = ea[i]; val b = eb[i]
            val y0 = floor(min(lat[a], lat[b]) / cell).toLong(); val y1 = floor(max(lat[a], lat[b]) / cell).toLong()
            val x0 = floor(min(lon[a], lon[b]) / cell).toLong(); val x1 = floor(max(lon[a], lon[b]) / cell).toLong()
            if ((y1 - y0 + 1) * (x1 - x0 + 1) > 400) continue
            for (y in y0..y1) for (x in x0..x1) pairs.add((((y * 100_000L + x) and 0xFFFFFFFFFFL) shl 24) or i.toLong())
        }
        val arr = pairs.toArray(); arr.sort()
        val keys = LongArray(arr.size) { arr[it] ushr 24 }
        val segs = IntArray(arr.size) { (arr[it] and 0xFFFFFF).toInt() }
        val splits = HashMap<Int, ArrayList<DoubleArray>>()   // segment to [t, loose end]
        val joins = ArrayList<IntArray>()
        val r = (stitchM / (cell * ky)).toInt() + 1
        for (e in ends) {
            var best = -1; var bd = stitchM; var bt = 0.0
            val cy = floor(lat[e] / cell).toLong(); val cx = floor(lon[e] / cell).toLong()
            val kx = ky * cos(Math.toRadians(lat[e]))
            for (dy in -r..r) for (dx in -r..r) {
                val c = ((cy + dy) * 100_000L + (cx + dx)) and 0xFFFFFFFFFFL
                var l = 0; var h = keys.size
                while (l < h) { val m = (l + h) ushr 1; if (keys[m] < c) l = m + 1 else h = m }
                var j = l
                while (j < keys.size && keys[j] == c) {
                    val sg = segs[j]; j++
                    val a = ea[sg]; val b = eb[sg]
                    if (a == e || b == e) continue
                    val ax = (lon[a] - lon[e]) * kx; val ay = (lat[a] - lat[e]) * ky
                    val bx = (lon[b] - lon[e]) * kx; val by = (lat[b] - lat[e]) * ky
                    val dxs = bx - ax; val dys = by - ay
                    val len2 = dxs * dxs + dys * dys
                    val t = if (len2 < 1e-9) 0.0 else (-(ax * dxs + ay * dys) / len2).coerceIn(0.0, 1.0)
                    val d = hypot(ax + t * dxs, ay + t * dys)
                    if (d < bd) { bd = d; best = sg; bt = t }
                }
            }
            if (best < 0) continue
            val len = dist(ea[best], eb[best])
            if (bt * len < 2.0) joins.add(intArrayOf(e, ea[best]))
            else if ((1 - bt) * len < 2.0) joins.add(intArrayOf(e, eb[best]))
            else splits.getOrPut(best) { ArrayList() }.add(doubleArrayOf(bt, e.toDouble()))
            degree[e]++
        }
        for (j in joins) { ea.add(j[0]); eb.add(j[1]); stitched.add(pairKey(j[0], j[1])) }
        for ((sg, list) in splits) {
            list.sortBy { it[0] }
            val a = ea[sg]; val b = eb[sg]
            var from = a
            var first = true
            for (sp in list) {
                val t = sp[0]
                val p = node(lat[a] + (lat[b] - lat[a]) * t, lon[a] + (lon[b] - lon[a]) * t)
                if (p != from) { if (first) { eb.set(sg, p); first = false } else { ea.add(from); eb.add(p) }; from = p }
                ea.add(sp[1].toInt()); eb.add(p); stitched.add(pairKey(sp[1].toInt(), p))
            }
            if (first) { /* every split fell on an end of the segment */ } else { ea.add(from); eb.add(b) }
        }
        // Loose ends left, close to another loose end: a tunnel (or a stretch) left out of the map. Dear to cross, so real track is preferred.
        // Ends that were stitched to the parallel track beside them (up and down lines) are still loose ends of their stretch.
        val now = IntArray(n)
        for (i in ea.indices) { now[ea[i]]++; now[eb[i]]++ }
        val left = (ends + degree.indices.filter { degree[it] == 1 }).distinct().filter { it < n && now[it] <= 3 }
        val grid = HashMap<Long, ArrayList<Int>>()
        val gc = 0.01
        for (e in left) grid.getOrPut(cellOf(lat[e], lon[e], gc)) { ArrayList() }.add(e)
        for (e in left) {
            var best = -1; var bd = GAP_M
            val cy = floor(lat[e] / gc).toLong(); val cx = floor(lon[e] / gc).toLong()
            for (dy in -1..1) for (dx in -1..1) for (o in grid[(cy + dy) * 100_000L + (cx + dx)] ?: emptyList()) {
                if (o != e) { val d = dist(e, o); if (d < bd && d > stitchM) { bd = d; best = o } }
            }
            if (best >= 0) { ea.add(e); eb.add(best); gaps.add(pairKey(e, best)) }
        }
    }

    /** The line a way belongs to: its name up to "Line" (so the two directions of one line count as one), else the whole name. */
    private fun lineOf(name: String?): String {
        if (name == null) return ""
        val i = name.indexOf(" Line")
        return if (i > 0) name.substring(0, i) else name.substringBefore(" (")
    }

    /**
     * Lines of the Underground cross at their stations without sharing a point: each point is linked to the nearest point
     * of every other line within [maxM], at the cost of a gap so a change of line is used only when it saves distance.
     */
    private fun interchanges(ea: IntList, eb: IntList, maxM: Double) {
        if (lineAt.size < n) lineAt = lineAt.copyOf(n).also { java.util.Arrays.fill(it, lineAt.size, n, -1) }
        val cell = 0.002
        val grid = HashMap<Long, ArrayList<Int>>()
        for (v in 0 until n) grid.getOrPut(floor(lat[v] / cell).toLong() * 100_000L + floor(lon[v] / cell).toLong()) { ArrayList() }.add(v)
        val span = (maxM / (cell * NetParams.M_PER_DEG)).toInt() + 1
        val added = HashSet<Long>()
        for (v in 0 until n) {
            val cy = floor(lat[v] / cell).toLong(); val cx = floor(lon[v] / cell).toLong()
            val bestOf = HashMap<Int, Int>(); val bestD = HashMap<Int, Double>()
            for (dy in -span..span) for (dx in -span..span) {
                val l = grid[(cy + dy) * 100_000L + (cx + dx)] ?: continue
                for (o in l) {
                    val g = lineAt[o]; if (g == lineAt[v]) continue
                    val d = dist(v, o)
                    if (d < maxM && d < (bestD[g] ?: Double.MAX_VALUE)) { bestD[g] = d; bestOf[g] = o }
                }
            }
            for (o in bestOf.values) if (added.add(pairKey(v, o))) { ea.add(v); eb.add(o); gaps.add(pairKey(v, o)) }
        }
    }

    private fun pairKey(a: Int, b: Int): Long = (min(a, b).toLong() shl 32) or max(a, b).toLong()

    private fun cellOf(la: Double, lo: Double, cell: Double): Long = floor(la / cell).toLong() * 100_000L + floor(lo / cell).toLong()

    private fun indexSegments() {
        val cell = SEG_CELL
        val pairs = LongList()
        for (i in segA.indices) {
            val a = segA[i]; val b = segB[i]
            val y0 = floor(min(lat[a], lat[b]) / cell).toLong(); val y1 = floor(max(lat[a], lat[b]) / cell).toLong()
            val x0 = floor(min(lon[a], lon[b]) / cell).toLong(); val x1 = floor(max(lon[a], lon[b]) / cell).toLong()
            if ((y1 - y0 + 1) * (x1 - x0 + 1) > 400) continue   // a gap bridge across a wide area is not a place to snap to
            if (gaps.contains(pairKey(a, b))) continue
            for (y in y0..y1) for (x in x0..x1) pairs.add((((y * 100_000L + x) and 0xFFFFFFFFFFL) shl 24) or i.toLong())
        }
        val arr = pairs.toArray()
        arr.sort()
        cellKeys = LongArray(arr.size) { arr[it] ushr 24 }
        cellSegs = IntArray(arr.size) { (arr[it] and 0xFFFFFF).toInt() }
    }

    private class Snap(val seg: Int, val lat: Double, val lon: Double, val offM: Double)

    /** The nearest point on the track within [reachM] of the place. */
    private fun snap(la: Double, lo: Double, reachM: Double): Snap? {
        val r = (reachM / (SEG_CELL * NetParams.M_PER_DEG)).toInt() + 1
        val cy = floor(la / SEG_CELL).toLong(); val cx = floor(lo / SEG_CELL).toLong()
        var best: Snap? = null
        for (dy in -r..r) for (dx in -r..r) {
            val c = ((cy + dy) * 100_000L + (cx + dx)) and 0xFFFFFFFFFFL
            var l = 0; var h = cellKeys.size
            while (l < h) { val m = (l + h) ushr 1; if (cellKeys[m] < c) l = m + 1 else h = m }
            var j = l
            while (j < cellKeys.size && cellKeys[j] == c) {
                val s = cellSegs[j]; j++
                val a = segA[s]; val b = segB[s]
                val ky = NetParams.M_PER_DEG; val kx = NetParams.M_PER_DEG * cos(Math.toRadians(la))
                val ax = (lon[a] - lo) * kx; val ay = (lat[a] - la) * ky
                val bx = (lon[b] - lo) * kx; val by = (lat[b] - la) * ky
                val dxs = bx - ax; val dys = by - ay
                val len2 = dxs * dxs + dys * dys
                val t = if (len2 < 1e-9) 0.0 else (-(ax * dxs + ay * dys) / len2).coerceIn(0.0, 1.0)
                val px = ax + t * dxs; val py = ay + t * dys
                val d = hypot(px, py)
                if (d <= reachM && (best == null || d < best.offM)) best = Snap(s, la + py / ky, lo + px / kx, d)
            }
        }
        return best
    }

    /** Up to [limit] places on the track within [reachM], nearest first and at least 40 m apart (a station often has several tracks or lines beside it). */
    private fun snapAll(la: Double, lo: Double, reachM: Double, limit: Int): List<Snap> {
        val r = (reachM / (SEG_CELL * NetParams.M_PER_DEG)).toInt() + 1
        val cy = floor(la / SEG_CELL).toLong(); val cx = floor(lo / SEG_CELL).toLong()
        val found = ArrayList<Snap>()
        val seen = HashSet<Int>()
        for (dy in -r..r) for (dx in -r..r) {
            val c = ((cy + dy) * 100_000L + (cx + dx)) and 0xFFFFFFFFFFL
            var l = 0; var h = cellKeys.size
            while (l < h) { val m = (l + h) ushr 1; if (cellKeys[m] < c) l = m + 1 else h = m }
            var j = l
            while (j < cellKeys.size && cellKeys[j] == c) {
                val sg = cellSegs[j]; j++
                if (!seen.add(sg)) continue
                val a = segA[sg]; val b = segB[sg]
                val ky = NetParams.M_PER_DEG; val kx = NetParams.M_PER_DEG * cos(Math.toRadians(la))
                val ax = (lon[a] - lo) * kx; val ay = (lat[a] - la) * ky
                val bx = (lon[b] - lo) * kx; val by = (lat[b] - la) * ky
                val dxs = bx - ax; val dys = by - ay
                val len2 = dxs * dxs + dys * dys
                val t = if (len2 < 1e-9) 0.0 else (-(ax * dxs + ay * dys) / len2).coerceIn(0.0, 1.0)
                val px = ax + t * dxs; val py = ay + t * dys
                val d = hypot(px, py)
                if (d <= reachM) found.add(Snap(sg, la + py / ky, lo + px / kx, d))
            }
        }
        found.sortBy { it.offM }
        val out = ArrayList<Snap>()
        for (f in found) {
            if (out.size >= limit) break
            if (out.none { dm(it.lat, it.lon, f.lat, f.lon) < 40.0 }) out.add(f)
        }
        return out
    }

    /**
     * The best track between a place and another when each may be reached from several nearby tracks (the Underground: lines
     * that are not joined, such as the Waterloo and City). Tries each pair of the [candidates] nearest and keeps the shortest.
     */
    fun routeAny(la1: Double, lo1: Double, la2: Double, lo2: Double, reachM: Double, detour: Double, candidates: Int = 4): RoutePlan? {
        val a = snapAll(la1, lo1, reachM, candidates)
        val b = snapAll(la2, lo2, reachM, candidates)
        var best: RoutePlan? = null
        for (s in a) for (e in b) {
            val r = routeBetween(s, e, detour) ?: continue
            if (best == null || r.distanceM < best.distanceM) best = r
        }
        return best
    }

    /**
     * The track from the place ([la1], [lo1]) to the place ([la2], [lo2]) as a line, or null when either is further than
     * [reachM] from track, or no track joins them (or the way is much longer than it should be).
     */
    fun route(la1: Double, lo1: Double, la2: Double, lo2: Double, reachM: Double = 250.0, detour: Double = 2.5): RoutePlan? {
        val s = snap(la1, lo1, reachM) ?: return null
        val e = snap(la2, lo2, reachM) ?: return null
        return routeBetween(s, e, detour)
    }

    /**
     * The track through a run of stations in order, one line per hop (null where no track joins two stations). A station is
     * often beside several tracks (the lines of different services run side by side, and the nearest may be another service's),
     * so the track point used for each station is chosen along the whole run, to make the total way shortest; consecutive hops
     * share the point where they meet.
     */
    fun routeChain(points: List<Pair<Double, Double>>, reachM: Double = 250.0, detour: Double = 2.5, candidates: Int = CHAIN_CANDIDATES): List<RoutePlan?> {
        val n = points.size
        if (n < 2) return emptyList()
        val cand = points.map { snapAll(it.first, it.second, reachM, candidates) }
        val unjoined = 1e7
        val cost = Array(n) { DoubleArray(cand[it].size) }
        val from = Array(n) { IntArray(cand[it].size) { -1 } }
        val plans = HashMap<Long, RoutePlan?>()
        for (i in 1 until n) {
            for (c in cand[i].indices) {
                var best = Double.MAX_VALUE; var bp = -1
                for (p in cand[i - 1].indices) {
                    val r = routeBetween(cand[i - 1][p], cand[i][c], detour)
                    plans[(i.toLong() shl 40) or (p.toLong() shl 20) or c.toLong()] = r
                    val total = cost[i - 1][p] + (r?.distanceM ?: unjoined) + cand[i][c].offM
                    if (total < best) { best = total; bp = p }
                }
                cost[i][c] = if (bp < 0) unjoined else best
                from[i][c] = bp
            }
        }
        val out = arrayOfNulls<RoutePlan>(n - 1)
        var c = cost[n - 1].indices.minByOrNull { cost[n - 1][it] } ?: -1
        for (i in n - 1 downTo 1) {
            val p = if (c >= 0) from[i][c] else -1
            if (p >= 0) out[i - 1] = plans[(i.toLong() shl 40) or (p.toLong() shl 20) or c.toLong()]
            c = if (p >= 0) p else (cost[i - 1].indices.minByOrNull { cost[i - 1][it] } ?: -1)
        }
        return out.toList()
    }

    private fun routeBetween(s: Snap, e: Snap, detour: Double): RoutePlan? {
        val straight = dm(s.lat, s.lon, e.lat, e.lon)
        if (s.seg == e.seg) return RoutePlan(doubleArrayOf(s.lat, e.lat), doubleArrayOf(s.lon, e.lon), straight, arrayOfNulls(1))
        val dist = HashMap<Int, Double>(); val prev = HashMap<Int, Int>()
        val pq = PriorityQueue<DoubleArray>(compareBy { it[0] })   // [estimate, cost, node]
        fun h(node: Int) = dm(lat[node], lon[node], e.lat, e.lon)
        fun seed(sg: Int, snap: Snap) {
            for (node in intArrayOf(segA[sg], segB[sg])) {
                val c = dm(snap.lat, snap.lon, lat[node], lon[node])
                if (c < (dist[node] ?: Double.MAX_VALUE)) { dist[node] = c; prev[node] = -1; pq.add(doubleArrayOf(c + h(node), c, node.toDouble())) }
            }
        }
        seed(s.seg, s)
        val ends = intArrayOf(segA[e.seg], segB[e.seg])
        var best = Double.MAX_VALUE; var bestEnd = -1
        val limit = straight * (detour + 0.5) + 3000.0
        while (pq.isNotEmpty()) {
            val top = pq.poll() ?: break
            val node = top[2].toInt(); val c = top[1]
            if (c > (dist[node] ?: Double.MAX_VALUE)) continue
            if (top[0] >= best) break
            if (c > limit) break
            if (node == ends[0] || node == ends[1]) {
                val total = c + dm(lat[node], lon[node], e.lat, e.lon)
                if (total < best) { best = total; bestEnd = node }
            }
            for (k in adjStart[node] until adjStart[node + 1]) {
                val to = adjTo[k]
                var w = adjCost[k].toDouble() * (if (gaps.isNotEmpty() && gaps.contains(pairKey(node, to))) GAP_FACTOR else 1.0)
                // Moving over to the track beside costs a fixed amount, so a line stays on one track unless crossing saves more.
                if (adjCost[k] > LINK_MIN_M && stitched.contains(pairKey(node, to))) w += LINK_COST_M
                val nc = c + w
                if (nc < (dist[to] ?: Double.MAX_VALUE)) { dist[to] = nc; prev[to] = node; pq.add(doubleArrayOf(nc + h(to), nc, to.toDouble())) }
            }
        }
        if (bestEnd < 0) return null
        val path = ArrayList<Int>()
        var at = bestEnd
        while (at >= 0) { path.add(at); at = prev[at] ?: -1 }
        path.reverse()
        val la = ArrayList<Double>(); val lo = ArrayList<Double>()
        la.add(s.lat); lo.add(s.lon)
        var crossed = 0
        for (i in 1 until path.size) if (stitched.contains(pairKey(path[i - 1], path[i])) && dist(path[i - 1], path[i]) > LINK_MIN_M) crossed++
        linksCrossed = crossed
        for (node in path) { la.add(lat[node]); lo.add(lon[node]) }
        la.add(e.lat); lo.add(e.lon)
        var total = 0.0
        for (i in 1 until la.size) total += dm(la[i - 1], lo[i - 1], la[i], lo[i])
        if (total > straight * detour + 1500.0) return null
        return RoutePlan(la.toDoubleArray(), lo.toDoubleArray(), total, arrayOfNulls(la.size - 1))
    }

    private fun dm(la1: Double, lo1: Double, la2: Double, lo2: Double): Double =
        hypot((la1 - la2) * NetParams.M_PER_DEG, (lo1 - lo2) * NetParams.M_PER_DEG * cos(Math.toRadians((la1 + la2) / 2)))

    private class IntList {
        private var a = IntArray(1024)
        var size = 0
            private set
        fun add(v: Int) { if (size == a.size) a = a.copyOf(size * 2); a[size++] = v }
        operator fun get(i: Int) = a[i]
        val indices: IntRange get() = IntRange(0, size - 1)
        fun set(i: Int, v: Int) { a[i] = v }
        fun toArray(): IntArray = a.copyOf(size)
    }

    private class LongList {
        private var a = LongArray(1024)
        var size = 0
            private set
        fun add(v: Long) { if (size == a.size) a = a.copyOf(size * 2); a[size++] = v }
        fun toArray(): LongArray = a.copyOf(size)
    }

    private companion object {
        const val STITCH_M = 25.0
        const val GAP_M = 1_200.0
        const val GAP_FACTOR = 3.0
        const val LINK_COST_M = 80.0   // what changing to the parallel track costs, in metres of track
        const val LINK_MIN_M = 3.0     // a link shorter than this is a real junction, not a change of track
        const val SEG_CELL = 0.005
        const val CHAIN_CANDIDATES = 3   // tracks tried at each station when choosing the way through a run of stations
    }
}
