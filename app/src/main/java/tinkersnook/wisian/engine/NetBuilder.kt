package tinkersnook.wisian.engine

import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** One link found by the builder, between stations by index. */
internal class HopRec(
    val from: Int, val to: Int, val lenM: Double, val line: String, val walk: Boolean,
    val dir: FloatArray, val pLat: IntArray, val pLon: IntArray,
)

/**
 * Builds the station network from railway ways and stations. A large area is built in cells so the track held at
 * once stays small: each cell takes the stations in its core and the track round it, and keeps the links that start
 * at its core stations.
 */
object NetBuilder {
    private const val SINGLE_CELL_POINTS = 600_000   // track with at most this many points is built in one piece
    private const val CORE_LAT = 2.0
    private const val CORE_LON = 3.0
    private const val PAD_LAT = 0.55                // track this far beyond a cell's core is used, so links up to MAX_HOP_M long are found
    private const val PAD_LON = 1.1

    /** The network for [rails] and the stations, or null when [cancelled]. [progress] is told how far on it is, 0 to 1. */
    @Suppress("ConvertTwoComparisonsToRangeCheck")   // inner loops: a half-open Double range would allocate on every test
    fun build(
        rails: List<RoadWay>, names: List<String>, lats: DoubleArray, lons: DoubleArray,
        cancelled: () -> Boolean = { false }, progress: (Double) -> Unit = {},
        coreLat: Double = CORE_LAT, coreLon: Double = CORE_LON, singleMax: Int = SINGLE_CELL_POINTS,
    ): NetData? {
        val ns = names.size
        val hasTrack = BooleanArray(ns)
        val recs = ArrayList<HopRec>()
        var points = 0
        for (w in rails) points += w.lat.size
        if (ns > 0) {
            if (points <= singleMax) {
                val b = CellBuilder(rails, IntArray(rails.size) { it }, IntArray(ns) { it }, lats, lons, BooleanArray(ns) { true }, lats.average())
                b.run()
                recs.addAll(b.hops)
                for (i in 0 until ns) hasTrack[i] = b.trackAt[i]
            } else {
                val wMinLat = DoubleArray(rails.size); val wMaxLat = DoubleArray(rails.size); val wMinLon = DoubleArray(rails.size); val wMaxLon = DoubleArray(rails.size)
                for ((i, w) in rails.withIndex()) {
                    wMinLat[i] = w.lat.minOrNull() ?: 0.0; wMaxLat[i] = w.lat.maxOrNull() ?: 0.0
                    wMinLon[i] = w.lon.minOrNull() ?: 0.0; wMaxLon[i] = w.lon.maxOrNull() ?: 0.0
                }
                val la0 = lats.min(); val la1 = lats.max(); val lo0 = lons.min(); val lo1 = lons.max()
                val rows = floor((la1 - la0) / coreLat).toInt() + 1
                val cols = floor((lo1 - lo0) / coreLon).toInt() + 1
                var done = 0
                for (r in 0 until rows) for (c in 0 until cols) {
                    if (cancelled()) return null
                    val cl0 = la0 + r * coreLat; val cl1 = cl0 + coreLat; val co0 = lo0 + c * coreLon; val co1 = co0 + coreLon
                    val inCore = ArrayList<Int>(); val inPad = ArrayList<Int>()
                    for (s in 0 until ns) {
                        if (lats[s] >= cl0 - PAD_LAT && lats[s] < cl1 + PAD_LAT && lons[s] >= co0 - PAD_LON && lons[s] < co1 + PAD_LON) {
                            inPad.add(s)
                            if (lats[s] >= cl0 && lats[s] < cl1 && lons[s] >= co0 && lons[s] < co1) inCore.add(s)
                        }
                    }
                    if (inCore.isNotEmpty()) {
                        val ways = ArrayList<Int>()
                        for (i in rails.indices) if (wMaxLat[i] >= cl0 - PAD_LAT && wMinLat[i] < cl1 + PAD_LAT && wMaxLon[i] >= co0 - PAD_LON && wMinLon[i] < co1 + PAD_LON) ways.add(i)
                        val coreFlags = BooleanArray(inPad.size) { lats[inPad[it]] >= cl0 && lats[inPad[it]] < cl1 && lons[inPad[it]] >= co0 && lons[inPad[it]] < co1 }
                        val b = CellBuilder(rails, ways.toIntArray(), inPad.toIntArray(), lats, lons, coreFlags, (cl0 + cl1) / 2, doubleArrayOf(cl0 - PAD_LAT, cl1 + PAD_LAT, co0 - PAD_LON, co1 + PAD_LON))
                        b.run()
                        recs.addAll(b.hops)
                        for (k in inPad.indices) if (coreFlags[k]) hasTrack[inPad[k]] = b.trackAt[k]
                    }
                    done++
                    progress(done.toDouble() / (rows * cols))
                }
            }
        }
        if (cancelled()) return null
        // Walks between stations close together.
        val grid = CellGrid(0.01)
        for (s in 0 until ns) grid.addPoint(lats[s], lons[s], s)
        grid.build()
        val dummy = floatArrayOf(0f, 0f, 0f, 0f)
        val none = IntArray(0)
        for (a in 0 until ns) {
            if (!hasTrack[a]) continue
            val ci = grid.cellOf(lats[a]); val cj = grid.cellOf(lons[a])
            for (di in -1L..1L) for (dj in -1L..1L) {
                val c = grid.find(ci + di, cj + dj)
                if (c < 0) continue
                for (k in grid.start[c] until grid.start[c + 1]) {
                    val b = grid.items[k]
                    if (b == a || !hasTrack[b]) continue
                    val d = hypot((lats[a] - lats[b]) * NetParams.M_PER_DEG, (lons[a] - lons[b]) * NetParams.M_PER_DEG * cos(Math.toRadians(lats[a])))
                    if (d <= NetParams.WALK_M) recs.add(HopRec(a, b, d, "walk", true, dummy, none, none))
                }
            }
        }
        recs.sortWith(compareBy({ it.from }, { it.to }, { it.line }))
        val h = recs.size
        val start = IntArray(h + 1)
        for (i in 0 until h) start[i + 1] = start[i] + recs[i].pLat.size
        val pLat = IntArray(start[h]); val pLon = IntArray(start[h])
        val dir = FloatArray(4 * h)
        for ((i, r) in recs.withIndex()) {
            System.arraycopy(r.pLat, 0, pLat, start[i], r.pLat.size); System.arraycopy(r.pLon, 0, pLon, start[i], r.pLon.size)
            for (k in 0 until 4) dir[4 * i + k] = r.dir[k]
        }
        return NetData(
            names.toTypedArray(), lats.copyOf(), lons.copyOf(), hasTrack,
            IntArray(h) { recs[it].from }, IntArray(h) { recs[it].to }, DoubleArray(h) { recs[it].lenM }, Array(h) { recs[it].line }, BooleanArray(h) { recs[it].walk },
            dir, start, pLat, pLon,
        )
    }
}

/**
 * The network of one cell. From the track point each core station stands on, the track is followed in both directions,
 * refusing sharp turns, until another station is reached.
 */
internal class CellBuilder(
    private val rails: List<RoadWay>, private val wayIds: IntArray,
    private val stIds: IntArray, allLat: DoubleArray, allLon: DoubleArray,
    private val core: BooleanArray, centreLat: Double,
    /** South, north, west and east of the track the cell may use; links stop at its edge, where the stations beyond are not known. */
    private val limit: DoubleArray? = null,
) {
    private val cosL = cos(Math.toRadians(centreLat))
    private val nS = stIds.size
    private val lats = DoubleArray(nS) { allLat[stIds[it]] }
    private val lons = DoubleArray(nS) { allLon[stIds[it]] }
    private val stX = DoubleArray(nS)
    private val stY = DoubleArray(nS)
    private val nW = wayIds.size
    private val wayLine = Array(nW) { NetParams.lineKey(rails[wayIds[it]].name) }
    private val wLat = Array(nW) { rails[wayIds[it]].lat.copyOf() }
    private val wLon = Array(nW) { rails[wayIds[it]].lon.copyOf() }

    /** The links from this cell's core stations, with stations numbered as in the whole list. */
    val hops = ArrayList<HopRec>()
    /** For each station of the cell, whether track it can be boarded from was found. */
    val trackAt = BooleanArray(nS)

    private var nNodes = 0
    private val nodeLat: DoubleArray
    private val nodeLon: DoubleArray
    private val nodeX: DoubleArray
    private val nodeY: DoubleArray
    private val nodeIds: LongIntMap
    private var nEdges = 0
    private val eTo: IntArray
    private val eLen: DoubleArray
    private val eHx: DoubleArray
    private val eHy: DoubleArray
    private val eWay: IntArray
    private val eNext: IntArray
    private val head: IntArray
    private val ports = ArrayList<IntArray>()
    private var psHead = IntArray(0)          // per track point, the first of the stations standing on it
    private var psNext = IntArray(16)
    private var psStation = IntArray(16)
    private var psCount = 0

    init {
        var total = 0
        for (w in wLat) total += w.size
        nodeLat = DoubleArray(total); nodeLon = DoubleArray(total); nodeX = DoubleArray(total); nodeY = DoubleArray(total)
        nodeIds = LongIntMap(total + 16)
        eTo = IntArray(2 * total); eLen = DoubleArray(2 * total); eHx = DoubleArray(2 * total); eHy = DoubleArray(2 * total)
        eWay = IntArray(2 * total); eNext = IntArray(2 * total)
        head = IntArray(total) { -1 }
        for (i in 0 until nS) { stX[i] = xOf(lons[i]); stY[i] = yOf(lats[i]) }
    }

    fun run(): CellBuilder {
        stitch()
        val wayNodes = buildTrack()
        bridgeGaps()
        psHead = IntArray(nNodes) { -1 }
        findPorts(wayNodes)
        widenPorts()
        findHops()
        return this
    }

    private fun xOf(lon: Double) = lon * NetParams.M_PER_DEG * cosL
    private fun yOf(lat: Double) = lat * NetParams.M_PER_DEG

    private fun pointKey(la: Double, lo: Double) = ((la * 1e6).roundToLong() shl 32) xor ((lo * 1e6).roundToLong() and 0xFFFFFFFFL)

    private fun nodeAt(la: Double, lo: Double): Int {
        val key = pointKey(la, lo)
        val have = nodeIds.get(key, -1)
        if (have >= 0) return have
        val n = nNodes++
        nodeLat[n] = la; nodeLon[n] = lo; nodeX[n] = xOf(lo); nodeY[n] = yOf(la)
        nodeIds.put(key, n)
        return n
    }

    private fun addEdge(a: Int, b: Int, wi: Int, hx: Double, hy: Double) {
        val e = nEdges++
        eTo[e] = b; eLen[e] = hypot(nodeX[b] - nodeX[a], nodeY[b] - nodeY[a]); eHx[e] = hx; eHy[e] = hy; eWay[e] = wi
        eNext[e] = head[a]; head[a] = e
    }

    private fun psAdd(node: Int, s: Int) {
        var i = psHead[node]
        while (i >= 0) { if (psStation[i] == s) return; i = psNext[i] }
        if (psCount == psStation.size) { psStation = psStation.copyOf(psCount * 2); psNext = psNext.copyOf(psCount * 2) }
        psStation[psCount] = s; psNext[psCount] = psHead[node]; psHead[node] = psCount++
    }

    /**
     * Map files cut and round ways, so pieces meet end to end or end to side without sharing a point. A way end that no
     * other way shares a point with is moved onto a vertex of another way within STITCH_M metres, or added as a vertex
     * to the side of a way passing that close. Ways of two different named lines are never joined this way.
     */
    private fun stitch() {
        // Segment s of the flat list runs from point segIdx[s] to the next of way segWay[s].
        var segTotal = 0
        for (w in wLat) segTotal += max(0, w.size - 1)
        val segWay = IntArray(segTotal); val segIdx = IntArray(segTotal)
        val grid = CellGrid(0.0005)
        val shared = LongIntMap(segTotal + 16)
        val lastWay = LongIntMap(segTotal + 16)
        var sc = 0
        for (wi in 0 until nW) {
            val la = wLat[wi]; val lo = wLon[wi]
            if (la.size < 2) continue
            for (i in la.indices) {
                val pk = pointKey(la[i], lo[i])
                if (lastWay.get(pk, -1) != wi) { lastWay.put(pk, wi); shared.put(pk, shared.get(pk, 0) + if (i == 0 || i == la.size - 1) 1 else 100) }
            }
            for (i in 0 until la.size - 1) {
                val c0 = grid.cellOf(min(la[i], la[i + 1])); val c1 = grid.cellOf(max(la[i], la[i + 1]))
                val d0 = grid.cellOf(min(lo[i], lo[i + 1])); val d1 = grid.cellOf(max(lo[i], lo[i + 1]))
                if ((c1 - c0 + 1) * (d1 - d0 + 1) > 400) continue
                segWay[sc] = wi; segIdx[sc] = i
                for (ci in c0..c1) for (cj in d0..d1) grid.add(ci, cj, sc)
                sc++
            }
        }
        grid.build()
        class Ins(val seg: Int, val t: Double, val lat: Double, val lon: Double)
        val inserts = HashMap<Int, MutableList<Ins>>()
        for (wi in 0 until nW) {
            val la = wLat[wi]; val lo = wLon[wi]
            if (la.size < 2) continue
            for (end in intArrayOf(0, la.size - 1)) {
                val joined = shared.get(pointKey(la[end], lo[end]), 0)   // 1 free end, 2 two ends meeting, 100 or more: a way passes through
                if (joined > 2) continue
                val px = xOf(lo[end]); val py = yOf(la[end])
                val ci = grid.cellOf(la[end]); val cj = grid.cellOf(lo[end])
                var bd = if (joined == 1) NetParams.NAME_STITCH_M else NetParams.STITCH_M; var bw = -1; var bs = -1; var bt = 0.0; var lim = NetParams.STITCH_M
                val line = wayLine[wi]
                for (di in -1L..1L) for (dj in -1L..1L) {
                    val c = grid.find(ci + di, cj + dj)
                    if (c < 0) continue
                    for (k in grid.start[c] until grid.start[c + 1]) {
                        val e = grid.items[k]
                        val w2 = segWay[e]; val sg = segIdx[e]
                        if (w2 == wi) continue
                        if (line.isNotEmpty() && wayLine[w2].isNotEmpty() && wayLine[w2] != line) continue
                        val ax = xOf(wLon[w2][sg]); val ay = yOf(wLat[w2][sg]); val bx = xOf(wLon[w2][sg + 1]); val by = yOf(wLat[w2][sg + 1])
                        if (hypot(ax - px, ay - py) < 0.2 || hypot(bx - px, by - py) < 0.2) continue   // a way that already has this point
                        val dx = bx - ax; val dy = by - ay
                        val l2 = dx * dx + dy * dy
                        val t = if (l2 < 1e-9) 0.0 else (((px - ax) * dx + (py - ay) * dy) / l2).coerceIn(0.0, 1.0)
                        val d = hypot(ax + t * dx - px, ay + t * dy - py)
                        val l = if (joined == 1 && line.isNotEmpty() && wayLine[w2] == line) NetParams.NAME_STITCH_M else NetParams.STITCH_M
                        if (d <= l && d < bd) { bd = d; bw = w2; bs = sg; bt = t; lim = l }
                    }
                }
                if (bw < 0) continue
                val a = hypot(xOf(wLon[bw][bs]) - px, yOf(wLat[bw][bs]) - py)
                val b = hypot(xOf(wLon[bw][bs + 1]) - px, yOf(wLat[bw][bs + 1]) - py)
                if (a <= lim && a <= b) { la[end] = wLat[bw][bs]; lo[end] = wLon[bw][bs] }
                else if (b <= lim) { la[end] = wLat[bw][bs + 1]; lo[end] = wLon[bw][bs + 1] }
                else inserts.getOrPut(bw) { ArrayList() }.add(Ins(bs, bt, la[end], lo[end]))
            }
        }
        for ((w2, list) in inserts) {
            list.sortWith(compareBy({ it.seg }, { it.t }))
            val la = ArrayList<Double>(); val lo = ArrayList<Double>()
            var k = 0
            for (i in wLat[w2].indices) {
                la.add(wLat[w2][i]); lo.add(wLon[w2][i])
                while (k < list.size && list[k].seg == i) { la.add(list[k].lat); lo.add(list[k].lon); k++ }
            }
            wLat[w2] = la.toDoubleArray(); wLon[w2] = lo.toDoubleArray()
        }
    }

    /** Joins the track points of every way with segments both ways, each with its direction of travel taken over HEAD_M either side. */
    private fun buildTrack(): Array<IntArray> {
        val out = Array(nW) { IntArray(0) }
        for (wi in 0 until nW) {
            val n = wLat[wi].size
            if (n < 2) continue
            val ids = IntArray(n) { nodeAt(wLat[wi][it], wLon[wi][it]) }
            out[wi] = ids
            val cum = DoubleArray(n)
            for (i in 1 until n) cum[i] = cum[i - 1] + hypot(nodeX[ids[i]] - nodeX[ids[i - 1]], nodeY[ids[i]] - nodeY[ids[i - 1]])
            for (i in 0 until n - 1) {
                if (ids[i] == ids[i + 1]) continue
                var j = i
                while (j > 0 && cum[i] - cum[j] < NetParams.HEAD_M) j--
                var k = i + 1
                while (k < n - 1 && cum[k] - cum[i + 1] < NetParams.HEAD_M) k++
                var dx = nodeX[ids[k]] - nodeX[ids[j]]
                var dy = nodeY[ids[k]] - nodeY[ids[j]]
                var l = hypot(dx, dy)
                if (l < 1e-6) { dx = nodeX[ids[i + 1]] - nodeX[ids[i]]; dy = nodeY[ids[i + 1]] - nodeY[ids[i]]; l = hypot(dx, dy) }
                if (l < 1e-6) continue
                dx /= l; dy /= l
                addEdge(ids[i], ids[i + 1], wi, dx, dy)
                addEdge(ids[i + 1], ids[i], wi, -dx, -dy)
            }
        }
        return out
    }

    /**
     * Tunnels and other stretches the map leaves out show as a gap between two ends of one line. A free end is joined
     * to the nearest free end of the same line within GAP_M when the track runs on straight towards it from both sides.
     */
    @Suppress("ConvertTwoComparisonsToRangeCheck")   // inner loop: a half-open Double range would allocate on every test
    private fun bridgeGaps() {
        var count = 0
        for (v in 0 until nNodes) { val e = head[v]; if (e >= 0 && eNext[e] < 0) count++ }
        val ends = IntArray(count)
        count = 0
        for (v in 0 until nNodes) { val e = head[v]; if (e >= 0 && eNext[e] < 0) ends[count++] = v }
        for (a in ends) {
            val ea = head[a]
            if (eNext[ea] >= 0) continue   // already joined
            val line = wayLine[eWay[ea]]
            if (line.isEmpty()) continue
            val ax = -eHx[ea]; val ay = -eHy[ea]
            var best = -1
            var bd = NetParams.GAP_M
            for (b in ends) {
                if (b == a || eNext[head[b]] >= 0) continue
                val eb = head[b]
                if (wayLine[eWay[eb]] != line) continue
                val dx = nodeX[b] - nodeX[a]; val dy = nodeY[b] - nodeY[a]
                val d = hypot(dx, dy)
                if (d < 1.0 || d >= bd) continue
                if (d >= 30.0) {
                    if (ax * dx / d + ay * dy / d < 0.9) continue
                    if (eHx[eb] * dx / d + eHy[eb] * dy / d < 0.9) continue
                }
                bd = d; best = b
            }
            if (best < 0) continue
            val dx = nodeX[best] - nodeX[a]; val dy = nodeY[best] - nodeY[a]
            val d = hypot(dx, dy)
            addEdge(a, best, eWay[ea], dx / d, dy / d)
            addEdge(best, a, eWay[ea], -dx / d, -dy / d)
        }
    }

    /** For each station, the nearest track point of each railway line within reach, the nearest few kept. */
    private fun findPorts(wayNodes: Array<IntArray>) {
        val grid = CellGrid(0.004)
        for (s in 0 until nS) grid.addPoint(lats[s], lons[s], s)
        grid.build()
        val best = Array(nS) { HashMap<String, DoubleArray>() }   // line -> [distance, node]
        for (wi in 0 until nW) {
            val ids = wayNodes[wi]
            if (ids.isEmpty()) continue
            val line = wayLine[wi].ifEmpty { "#$wi" }
            val reach = if (wayLine[wi].isEmpty()) NetParams.TRACK_REACH_M else NetParams.LINE_REACH_M
            for (i in ids.indices) {
                val ci = grid.cellOf(nodeLat[ids[i]]); val cj = grid.cellOf(nodeLon[ids[i]])
                for (di in -1L..1L) for (dj in -1L..1L) {
                    val c = grid.find(ci + di, cj + dj)
                    if (c < 0) continue
                    for (k in grid.start[c] until grid.start[c + 1]) {
                        val s = grid.items[k]
                        val d = hypot(nodeX[ids[i]] - stX[s], nodeY[ids[i]] - stY[s])
                        if (d > reach) continue
                        val cur = best[s][line]
                        if (cur == null) best[s][line] = doubleArrayOf(d, ids[i].toDouble())
                        else if (d < cur[0]) { cur[0] = d; cur[1] = ids[i].toDouble() }
                    }
                }
            }
        }
        for (s in 0 until nS) {
            val chosen = ArrayList<Int>()
            val sorted = best[s].values.sortedBy { it[0] }
            for (c in sorted) {
                val n = c[1].toInt()
                if (chosen.size >= NetParams.PORTS) break
                // A line much further away than the nearest is another line passing by, not one serving the station.
                if (c[0] > sorted[0][0] + NetParams.OTHER_LINE_EXTRA_M) break
                if (chosen.any { hypot(nodeX[it] - nodeX[n], nodeY[it] - nodeY[n]) < NetParams.PORT_GAP_M }) continue
                chosen.add(n)
            }
            ports.add(chosen.toIntArray())
            for (n in chosen) psAdd(n, s)
            if (core[s]) trackAt[s] = chosen.isNotEmpty()
        }
    }

    /** Track on the other side of a station's platform, within PORT_ZONE_M of where it stands, also counts as the station. */
    private fun widenPorts() {
        val grid = CellGrid(0.0005)
        for (v in 0 until nNodes) grid.addPoint(nodeLat[v], nodeLon[v], v)
        grid.build()
        for (s in 0 until nS) {
            for (p in ports[s]) {
                val ci = grid.cellOf(nodeLat[p]); val cj = grid.cellOf(nodeLon[p])
                for (di in -1L..1L) for (dj in -1L..1L) {
                    val c = grid.find(ci + di, cj + dj)
                    if (c < 0) continue
                    for (k in grid.start[c] until grid.start[c + 1]) {
                        val v = grid.items[k]
                        if (v == p || hypot(nodeX[v] - nodeX[p], nodeY[v] - nodeY[p]) > NetParams.PORT_ZONE_M) continue
                        psAdd(v, s)
                    }
                }
            }
        }
    }

    /** Follows the track both ways from each core station's track points to the next stations. */
    private fun findHops() {
        val stamp = IntArray(nEdges)
        val dist = DoubleArray(nEdges)
        val prev = IntArray(nEdges)
        var run = 0
        val lineIds = HashMap<String, Int>()
        val found = LongIntMap(256)   // (from, to, line) -> index into local
        val local = ArrayList<HopRec>()
        val heap = MinHeap()
        for (s in 0 until nS) {
            if (!core[s]) continue
            for (p in ports[s]) {
                run++
                heap.clear()
                var e0 = head[p]
                while (e0 >= 0) {
                    stamp[e0] = run; dist[e0] = eLen[e0]; prev[e0] = -1
                    heap.push(eLen[e0], e0)
                    e0 = eNext[e0]
                }
                while (heap.isNotEmpty()) {
                    val e = heap.pop()
                    val d = heap.topKey
                    if (d > dist[e] || stamp[e] != run) continue
                    if (d > NetParams.MAX_HOP_M) break
                    val v = eTo[e]
                    if (limit != null && (nodeLat[v] < limit[0] || nodeLat[v] > limit[1] || nodeLon[v] < limit[2] || nodeLon[v] > limit[3])) continue
                    var other = false
                    var i = psHead[v]
                    while (i >= 0) {
                        val t = psStation[i]
                        if (t != s) { other = true; addHop(s, t, e, d, prev, lineIds, found, local) }
                        i = psNext[i]
                    }
                    if (other) continue
                    var e2 = head[v]
                    while (e2 >= 0) {
                        if (eHx[e] * eHx[e2] + eHy[e] * eHy[e2] >= NetParams.REVERSE_DOT) {
                            val nd = d + eLen[e2]
                            if (stamp[e2] != run || nd < dist[e2]) {
                                stamp[e2] = run; dist[e2] = nd; prev[e2] = e
                                heap.push(nd, e2)
                            }
                        }
                        e2 = eNext[e2]
                    }
                }
            }
        }
        hops.addAll(local)
    }

    private fun addHop(s: Int, t: Int, last: Int, d: Double, prev: IntArray, lineIds: HashMap<String, Int>, found: LongIntMap, local: ArrayList<HopRec>) {
        // The segments of the run, back from the last.
        val segs = ArrayList<Int>()
        var e = last
        while (e >= 0) { segs.add(e); e = prev[e] }
        segs.reverse()
        // The line most of the run is on.
        val byLine = HashMap<String, Double>()
        for (g in segs) byLine.merge(wayLine[eWay[g]], eLen[g], Double::plus)
        var line = ""
        var most = 0.0
        for ((k, v) in byLine) if (k.isNotEmpty() && v > most) { most = v; line = k }
        val id = lineIds.getOrPut(line) { lineIds.size }
        val key = (s.toLong() shl 40) xor (t.toLong() shl 16) xor id.toLong()
        val old = found.get(key, -1)
        if (old >= 0 && local[old].lenM <= d) return
        val first = segs[0]; val lastE = segs[segs.size - 1]
        val pLat = IntArray(segs.size + 1); val pLon = IntArray(segs.size + 1)
        val st = eTo[first xor 1]
        pLat[0] = (nodeLat[st] * 1e6).roundToInt(); pLon[0] = (nodeLon[st] * 1e6).roundToInt()
        for (i in segs.indices) { val n = eTo[segs[i]]; pLat[i + 1] = (nodeLat[n] * 1e6).roundToInt(); pLon[i + 1] = (nodeLon[n] * 1e6).roundToInt() }
        val hop = HopRec(stIds[s], stIds[t], d, line, false, floatArrayOf(eHx[first].toFloat(), eHy[first].toFloat(), eHx[lastE].toFloat(), eHy[lastE].toFloat()), pLat, pLon)
        if (old >= 0) local[old] = hop else { found.put(key, local.size); local.add(hop) }
    }
}
