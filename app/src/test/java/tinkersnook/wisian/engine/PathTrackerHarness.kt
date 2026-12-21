package tinkersnook.wisian.engine

import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/** Synthetic road networks and rides, with no GNSS, to try the road tracker on. Used by PathTrackerTest. */
object PathTrackerHarness {
    class SimEdge(val a: Int, val b: Int, val xs: DoubleArray, val ys: DoubleArray) {
        val cum = DoubleArray(xs.size).also { for (i in 1 until xs.size) it[i] = it[i - 1] + hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1]) }
        val len: Double get() = cum.last()
        /** x, y and the heading (clockwise from north) at [s] metres along the edge. */
        fun at(s: Double): DoubleArray {
            val d = s.coerceIn(0.0, len); var k = 0
            while (k < xs.size - 2 && cum[k + 1] < d) k++
            val span = cum[k + 1] - cum[k]; val f = if (span < 1e-9) 0.0 else (d - cum[k]) / span
            return doubleArrayOf(xs[k] + f * (xs[k + 1] - xs[k]), ys[k] + f * (ys[k + 1] - ys[k]), atan2(xs[k + 1] - xs[k], ys[k + 1] - ys[k]))
        }
    }

    class SimNet(val nodes: List<DoubleArray>, val edges: List<SimEdge>) {
        val adj: List<MutableList<Int>> = List(nodes.size) { ArrayList<Int>() }.also { for ((i, e) in edges.withIndex()) { it[e.a].add(i * 2); it[e.b].add(i * 2 + 1) } }
    }

    const val LAT0 = 50.82
    const val LON0 = 0.26

    private fun bend(rnd: Random, ax: Double, ay: Double, bx: Double, by: Double, amp: Double): Pair<DoubleArray, DoubleArray> {
        val len = hypot(bx - ax, by - ay); val m = max(3, (len / 25).toInt())
        val nx = -(by - ay) / len; val ny = (bx - ax) / len
        val a1 = rnd.nextGaussian() * amp * len
        return Pair(DoubleArray(m + 1) { val t = it.toDouble() / m; ax + t * (bx - ax) + nx * a1 * sin(PI * t) },
            DoubleArray(m + 1) { val t = it.toDouble() / m; ay + t * (by - ay) + ny * a1 * sin(PI * t) })
    }

    /** A town: 24 by 24 blocks of about 400 feet, one in eight streets missing. */
    fun grid(rnd: Random): SimNet {
        val n = 24; val nodes = ArrayList<DoubleArray>()
        for (i in 0 until n) for (j in 0 until n) nodes.add(doubleArrayOf(i * 120 + rnd.nextGaussian() * 8, j * 120 + rnd.nextGaussian() * 8))
        val edges = ArrayList<SimEdge>()
        for (i in 0 until n) for (j in 0 until n) for (step in listOf(Pair(1, 0), Pair(0, 1))) {
            if (i + step.first < n && j + step.second < n && rnd.nextDouble() < 0.88) {
                val a = i * n + j; val b = (i + step.first) * n + j + step.second
                edges.add(SimEdge(a, b, doubleArrayOf(nodes[a][0], nodes[b][0]), doubleArrayOf(nodes[a][1], nodes[b][1])))
            }
        }
        return largest(SimNet(nodes, edges))
    }

    /** Random points joined to their nearest neighbours: lanes of uneven length with bends and dead ends. */
    fun lanes(rnd: Random, size: Double = 4000.0, count: Int = 330, maxLen: Double = 380.0, keep: Double = 0.7): SimNet {
        val pts = List(count) { doubleArrayOf(rnd.nextDouble() * size, rnd.nextDouble() * size) }
        val seen = HashSet<Long>(); val edges = ArrayList<SimEdge>()
        for (a in pts.indices) {
            val near = pts.indices.filter { it != a }.sortedBy { hypot(pts[it][0] - pts[a][0], pts[it][1] - pts[a][1]) }.take(3)
            for (b in near) {
                val lo = min(a, b); val hi = max(a, b)
                if (!seen.add(lo.toLong() * 100000 + hi)) continue
                if (hypot(pts[a][0] - pts[b][0], pts[a][1] - pts[b][1]) > maxLen || rnd.nextDouble() > keep) continue
                val (x, y) = bend(rnd, pts[lo][0], pts[lo][1], pts[hi][0], pts[hi][1], 0.05)
                edges.add(SimEdge(lo, hi, x, y))
            }
        }
        return largest(SimNet(pts, edges))
    }

    private fun largest(net: SimNet): SimNet {
        val comp = IntArray(net.nodes.size) { -1 }; var best = -1; var bestSize = 0; var c = 0
        for (s in net.nodes.indices) {
            if (comp[s] >= 0) continue
            val stack = ArrayDeque<Int>(); stack.add(s); comp[s] = c; var size = 0
            while (stack.isNotEmpty()) {
                val v = stack.removeLast(); size++
                for (code in net.adj[v]) { val e = net.edges[code / 2]; val w = if (code % 2 == 0) e.b else e.a; if (comp[w] < 0) { comp[w] = c; stack.add(w) } }
            }
            if (size > bestSize) { bestSize = size; best = c }
            c++
        }
        val remap = HashMap<Int, Int>(); val nodes = ArrayList<DoubleArray>()
        for (i in net.nodes.indices) if (comp[i] == best) { remap[i] = nodes.size; nodes.add(net.nodes[i]) }
        return SimNet(nodes, net.edges.filter { comp[it.a] == best }.map { SimEdge(remap[it.a]!!, remap[it.b]!!, it.xs, it.ys) })
    }

    /** The roads as map ways; ends shared between roads get the same numbers, as the map's shared nodes do. */
    fun ways(net: SimNet): List<RoadWay> {
        val nodeLl = net.nodes.map { Geo.xyToLl(it[0], it[1], LAT0, LON0) }
        return net.edges.mapIndexed { i, e ->
            val lat = DoubleArray(e.xs.size); val lon = DoubleArray(e.xs.size)
            for (k in e.xs.indices) { val p = Geo.xyToLl(e.xs[k], e.ys[k], LAT0, LON0); lat[k] = p.first; lon[k] = p.second }
            lat[0] = nodeLl[e.a].first; lon[0] = nodeLl[e.a].second
            lat[lat.size - 1] = nodeLl[e.b].first; lon[lon.size - 1] = nodeLl[e.b].second
            RoadWay(i.toLong(), RoadKind.RESIDENTIAL, lat, lon)
        }
    }

    class Ride(val x: DoubleArray, val y: DoubleArray, val speed: DoubleArray, val heading: DoubleArray, val offset: Double)

    /**
     * A ride along the roads, one second a sample. The speed wanders and stops at junctions; the speed read has a scale error
     * that changes now and then; the heading read has a fixed offset, a slow drift and noise.
     */
    fun ride(net: SimNet, rnd: Random, secs: Int, offsetSd: Double, headingNoise: Double, scaleSd: Double): Ride {
        var e = rnd.nextInt(net.edges.size); var d = if (rnd.nextBoolean()) 1 else -1; var s = (0.2 + 0.6 * rnd.nextDouble()) * net.edges[e].len
        val base = 3.0 + 2.5 * rnd.nextDouble(); var v = base; var stop = 0
        var scale = exp(rnd.nextGaussian() * scaleSd); var nextChange = 180 + 180 * rnd.nextDouble()
        val off = rnd.nextGaussian() * offsetSd; var drift = 0.0
        val xs = DoubleArray(secs); val ys = DoubleArray(secs); val vm = DoubleArray(secs); val hm = DoubleArray(secs)
        for (t in 0 until secs) {
            val vt: Double
            if (stop > 0) { stop--; vt = 0.0 } else { v += 0.15 * (base - v) + rnd.nextGaussian() * 0.35; v = v.coerceIn(1.0, 8.0); vt = v }
            if (t > nextChange) { scale *= exp(rnd.nextGaussian() * 0.15); nextChange = t + 180 + 180 * rnd.nextDouble() }
            s += d * vt
            var guard = 0
            while (guard++ < 10 && ((d > 0 && s >= net.edges[e].len) || (d < 0 && s <= 0))) {
                val len = net.edges[e].len; val node = if (d > 0) net.edges[e].b else net.edges[e].a; val exc = if (d > 0) s - len else -s
                val arrive = net.edges[e].at(if (d > 0) len else 0.0)[2] + if (d > 0) 0.0 else PI
                val opts = net.adj[node].filter { it / 2 != e }
                if (opts.isEmpty()) { d = -d; s = if (d > 0) exc else len - exc; continue }
                val w = opts.map { code ->
                    val ed = net.edges[code / 2]; val h = if (code % 2 == 0) ed.at(0.0)[2] else ed.at(ed.len)[2] + PI
                    exp(-0.5 * (MapMatcher.angleDiff(h, arrive) / 0.61).pow(2)) + 0.08
                }
                var r = rnd.nextDouble() * w.sum(); var pick = opts.last()
                for ((j, code) in opts.withIndex()) { r -= w[j]; if (r <= 0) { pick = code; break } }
                e = pick / 2; d = if (pick % 2 == 0) 1 else -1; s = if (d > 0) exc else net.edges[e].len - exc
                if (rnd.nextDouble() < 0.2 && vt > 0) stop = 4 + rnd.nextInt(12)
            }
            val p = net.edges[e].at(s); xs[t] = p[0]; ys[t] = p[1]
            drift += rnd.nextGaussian() * Math.toRadians(0.2)
            hm[t] = p[2] + (if (d > 0) 0.0 else PI) + off + drift + rnd.nextGaussian() * headingNoise
            vm[t] = if (vt == 0.0) 0.0 else vt * scale * (1 + rnd.nextGaussian() * 0.06)
        }
        return Ride(xs, ys, vm, hm, off)
    }

    /** How a tracked ride went: error in metres at 5, 10 and 30 minutes, the share of the time the true position was inside the circle, the offset error in degrees at the end. */
    class Result(val errAt5: Double, val errAt10: Double, val errAt30: Double, val inside: Double, val offsetErrDeg: Double)

    /** Tracks [r] from a start known to about 30 m; [offsetSd] is how unsure the heading's offset is told to be. */
    fun track(net: SimNet, r: Ride, rnd: Random, offsetSd: Double, tracker: PathTracker = PathTracker(rnd.nextLong())): Result {
        val secs = r.x.size
        tracker.setNetwork(ways(net), LAT0, LON0, Mode.BIKE)
        check(tracker.start(r.x[0] + rnd.nextGaussian() * 10, r.y[0] + rnd.nextGaussian() * 10, 30.0, offsetSd, 0.15)) { "no road near the start" }
        var inside = 0; var count = 0; var e5 = 0.0; var e10 = 0.0; var e30 = 0.0; var offErr = 0.0
        for (t in 1 until secs) {
            tracker.step(1.0, r.speed[t], r.heading[t])
            val est = tracker.estimate() ?: continue
            val err = hypot(est.x - r.x[t], est.y - r.y[t])
            if (t == 300) e5 = err
            if (t == 600) e10 = err
            if (t == secs - 1) { e30 = err; offErr = Math.toDegrees(abs(MapMatcher.angleDiff(est.offsetRad, r.offset))) }
            if (t >= 60) { count++; if (err <= est.radiusM) inside++ }
        }
        return Result(e5, e10, e30, inside.toDouble() / max(1, count), offErr)
    }

    private fun median(v: List<Double>) = v.sorted()[v.size / 2]

    @JvmStatic fun main(args: Array<String>) {
        val rides = args.getOrNull(0)?.toInt() ?: 6
        val nets = listOf<Pair<String, (Random) -> SimNet>>("grid" to { r -> grid(r) }, "village" to { r -> lanes(r) }, "rural" to { r -> lanes(r, 12000.0, 90, 3500.0, 0.6) })
        println("rides of 30 min with no GNSS: typical error in feet")
        for ((name, make) in nets) {
            for (loose in listOf(false, true)) {
                val res = ArrayList<Result>()
                for (i in 0 until rides) {
                    val rnd = Random(1000L * i + name.hashCode())
                    val net = make(rnd)
                    val ride = ride(net, rnd, 1800, if (loose) Math.toRadians(60.0) else Math.toRadians(4.0), Math.toRadians(if (loose) 14.0 else 8.0), 0.2)
                    res.add(track(net, ride, rnd, if (loose) Math.toRadians(120.0) else Math.toRadians(4.0)))
                }
                println("%-8s %-14s 5 min %5.0f  10 min %5.0f  30 min %5.0f   in circle %3.0f%%   offset error %4.1f deg".format(name, if (loose) "phone loose" else "phone mounted",
                    median(res.map { it.errAt5 }) / 0.3048, median(res.map { it.errAt10 }) / 0.3048, median(res.map { it.errAt30 }) / 0.3048,
                    100 * res.map { it.inside }.average(), median(res.map { it.offsetErrDeg })))
            }
        }
    }
}
