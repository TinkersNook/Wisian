package tinkersnook.wisian.engine

import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max

/** A train route found on the station network: the line to draw, its changes, and the stations it stops at with the metres along the line. */
class NetRoute(
    val plan: RoutePlan,
    val changes: Int,
    val stations: IntArray,
    val alongM: DoubleArray,
    val costM: Double,
)

/**
 * The railway as a network of stations. Each link joins a station to the next station along the track (a train cannot
 * pass a station without stopping there for this purpose), plus walks between stations close together. A route can only
 * start, end, change line or turn back at a station, and every change is counted and costs CHANGE_COST_M.
 */
class StationNetwork(private val d: NetData) {
    /** Which links may be used and what each costs, for one search. */
    private class Prep(val ok: BooleanArray, val mult: DoubleArray)

    var failure: String = ""
        private set

    val stationCount: Int get() = d.lat.size
    fun name(s: Int): String = d.names[s]
    fun lat(s: Int): Double = d.lat[s]
    fun lon(s: Int): Double = d.lon[s]

    private val outStart = IntArray(d.lat.size + 1)
    private val outList = IntArray(d.hopCount)
    private val minLat = DoubleArray(d.hopCount)
    private val maxLat = DoubleArray(d.hopCount)
    private val minLon = DoubleArray(d.hopCount)
    private val maxLon = DoubleArray(d.hopCount)

    init {
        for (i in 0 until d.hopCount) outStart[d.hopFrom[i] + 1]++
        for (s in d.lat.indices) outStart[s + 1] += outStart[s]
        val fill = outStart.copyOf()
        for (i in 0 until d.hopCount) outList[fill[d.hopFrom[i]]++] = i
        for (h in 0 until d.hopCount) {
            var a = Double.MAX_VALUE; var b = -Double.MAX_VALUE; var c = Double.MAX_VALUE; var e = -Double.MAX_VALUE
            for (k in d.pathStart[h] until d.pathStart[h + 1]) {
                val la = d.pathLat[k] * 1e-6; val lo = d.pathLon[k] * 1e-6
                if (la < a) a = la; if (la > b) b = la; if (lo < c) c = lo; if (lo > e) e = lo
            }
            minLat[h] = a; maxLat[h] = b; minLon[h] = c; maxLon[h] = e
        }
    }

    private fun dm(la1: Double, lo1: Double, la2: Double, lo2: Double): Double =
        hypot((la1 - la2) * NetParams.M_PER_DEG, (lo1 - lo2) * NetParams.M_PER_DEG * cos(Math.toRadians((la1 + la2) / 2)))

    /** Index of the nearest station to a place within [maxM], or -1. Equal names are not merged. */
    fun stationNear(lat: Double, lon: Double, maxM: Double = 400.0): Int {
        var best = -1
        var bd = maxM
        for (i in d.lat.indices) {
            val m = dm(d.lat[i], d.lon[i], lat, lon)
            if (m <= bd) { bd = m; best = i }
        }
        return best
    }

    /** True when the station has track to board from. */
    fun hasTrack(s: Int): Boolean = d.hasTrack[s]

    /**
     * The cheapest route from station [from] to station [to]. [closed] stations are not stopped at or passed. [blocked]
     * track is not used. [avoid] track costs more, for an alternative route.
     */
    fun route(from: Int, to: Int, closed: BooleanArray?, blocked: RoutePreference?, avoid: RoutePreference?): NetRoute? {
        failure = ""
        if (!d.hasTrack[from]) { failure = "start"; return null }
        if (!d.hasTrack[to]) { failure = "destination"; return null }
        return search(from, to, prepare(from, to, closed, blocked, avoid), null)
    }

    private fun prepare(from: Int, to: Int, closed: BooleanArray?, blocked: RoutePreference?, avoid: RoutePreference?): Prep {
        val h = d.hopCount
        val ok = BooleanArray(h) { true }
        val mult = DoubleArray(h) { 1.0 }
        val shut = ArrayList<Int>()
        if (closed != null) for (c in closed.indices) if (closed[c] && c != from && c != to) shut.add(c)
        for (i in 0 until h) {
            if (closed != null && (closed[d.hopFrom[i]] && d.hopFrom[i] != from || closed[d.hopTo[i]] && d.hopTo[i] != to)) { ok[i] = false; continue }
            if (d.hopWalk[i]) continue
            if (shut.isNotEmpty() && passes(i, shut)) { ok[i] = false; continue }
            if (blocked != null && touches(i, blocked)) { ok[i] = false; continue }
            if (avoid != null && touchesMid(i, avoid)) mult[i] = NetParams.AVOID_FACTOR
        }
        return Prep(ok, mult)
    }

    private fun search(from: Int, to: Int, prep: Prep, banned: Set<Int>?): NetRoute? {
        val h = d.hopCount
        val ok = if (banned == null) prep.ok else prep.ok.copyOf().also { for (b in banned) it[b] = false }
        val dist = DoubleArray(h) { Double.MAX_VALUE }
        val prev = IntArray(h) { -1 }
        val heap = MinHeap()
        for (k in outStart[from] until outStart[from + 1]) {
            val i = outList[k]
            if (!ok[i]) continue
            val c = cost(i, -1, prep.mult)
            dist[i] = c; heap.push(c, i)
        }
        var end = -1
        while (heap.isNotEmpty()) {
            val i = heap.pop()
            val at = heap.topKey
            if (at > dist[i]) continue
            if (d.hopTo[i] == to) { end = i; break }
            val via = d.hopTo[i]
            for (k in outStart[via] until outStart[via + 1]) {
                val j = outList[k]
                if (!ok[j]) continue
                if (d.hopTo[j] == d.hopFrom[i] && !d.hopWalk[j] && !d.hopWalk[i]) continue   // no turning straight back along the same track
                val c = at + cost(j, i, prep.mult)
                if (c < dist[j]) { dist[j] = c; prev[j] = i; heap.push(c, j) }
            }
        }
        if (end < 0) { failure = "joined"; return null }
        val seq = ArrayList<Int>()
        var i = end
        while (i >= 0) { seq.add(i); i = prev[i] }
        seq.reverse()
        return assemble(seq, dist[end])
    }

    /** The cost of taking link [i] after link [before] (-1 at the start). */
    private fun cost(i: Int, before: Int, mult: DoubleArray): Double {
        if (d.hopWalk[i]) return d.hopLen[i] * NetParams.WALK_FACTOR + NetParams.CHANGE_COST_M
        return d.hopLen[i] * mult[i] + (if (before >= 0 && isChange(before, i)) NetParams.CHANGE_COST_M else 0.0)
    }

    /** A change of train at a station: the line differs or the train would have to turn back. A walk before is already counted. */
    private fun isChange(a: Int, b: Int): Boolean {
        if (d.hopWalk[a] || d.hopWalk[b]) return false
        val la = d.hopLine[a]; val lb = d.hopLine[b]
        return (la.isNotEmpty() && lb.isNotEmpty() && la != lb) || d.hopDir[4 * a + 2] * d.hopDir[4 * b] + d.hopDir[4 * a + 3] * d.hopDir[4 * b + 1] < NetParams.REVERSE_DOT
    }

    /** True when the track of link [h] goes within CLOSED_M of one of the stations. */
    private fun passes(h: Int, stations: List<Int>): Boolean {
        for (c in stations) {
            val la = d.lat[c]; val lo = d.lon[c]
            val cl = cos(Math.toRadians(la))
            val dLat = NetParams.CLOSED_M / NetParams.M_PER_DEG
            val dLon = dLat / cl
            if (la < minLat[h] - dLat || la > maxLat[h] + dLat || lo < minLon[h] - dLon || lo > maxLon[h] + dLon) continue
            for (k in d.pathStart[h] until d.pathStart[h + 1]) {
                val dy = (d.pathLat[k] * 1e-6 - la) * NetParams.M_PER_DEG
                val dx = (d.pathLon[k] * 1e-6 - lo) * NetParams.M_PER_DEG * cl
                if (dx * dx + dy * dy < NetParams.CLOSED_M * NetParams.CLOSED_M) return true
            }
        }
        return false
    }

    private fun touches(h: Int, pref: RoutePreference): Boolean {
        for (k in d.pathStart[h] until d.pathStart[h + 1] - 1) {
            val la0 = d.pathLat[k] * 1e-6; val lo0 = d.pathLon[k] * 1e-6
            val la1 = d.pathLat[k + 1] * 1e-6; val lo1 = d.pathLon[k + 1] * 1e-6
            val steps = max(1, (dm(la0, lo0, la1, lo1) / NetParams.SAMPLE_M).toInt())
            for (t in 0..steps) {
                val f = t.toDouble() / steps
                if (pref.near(la0 + f * (la1 - la0), lo0 + f * (lo1 - lo0))) return true
            }
        }
        return false
    }

    private fun touchesMid(h: Int, pref: RoutePreference): Boolean {
        val k = (d.pathStart[h] + d.pathStart[h + 1]) / 2
        return pref.near(d.pathLat[k] * 1e-6, d.pathLon[k] * 1e-6)
    }

    private fun assemble(seq: List<Int>, costM: Double): NetRoute {
        val la = ArrayList<Double>(); val lo = ArrayList<Double>(); val nm = ArrayList<String?>()
        val stations = ArrayList<Int>(); val along = ArrayList<Double>()
        var acc = 0.0
        fun add(lat: Double, lon: Double, name: String?) {
            if (la.isNotEmpty()) {
                val m = dm(lat, lon, la.last(), lo.last())
                if (m < 0.5) return
                acc += m
                nm.add(name)
            }
            la.add(lat); lo.add(lon)
        }
        fun marker(s: Int, name: String?) = add(d.lat[s], d.lon[s], name)
        var changes = 0
        var before = -1
        val first = d.hopFrom[seq[0]]
        marker(first, null)
        stations.add(first); along.add(0.0)
        for (i in seq) {
            if (d.hopWalk[i]) {
                marker(d.hopFrom[i], null)
                marker(d.hopTo[i], "Walk to " + d.names[d.hopTo[i]])
                changes++
            } else {
                for (k in d.pathStart[i] until d.pathStart[i + 1]) add(d.pathLat[k] * 1e-6, d.pathLon[k] * 1e-6, null)
                if (before >= 0 && isChange(before, i)) changes++
            }
            stations.add(d.hopTo[i]); along.add(acc)
            before = i
        }
        val last = seq[seq.size - 1]
        if (!d.hopWalk[last]) marker(d.hopTo[last], null)
        val nameArr = Array(max(0, la.size - 1)) { nm[it] }
        return NetRoute(RoutePlan(la.toDoubleArray(), lo.toDoubleArray(), acc, nameArr), changes, stations.toIntArray(), along.toDoubleArray(), costM)
    }

    /** Up to [max] different routes, the cheapest first, none costing more than [ratio] times the cheapest. For comparison and testing. */
    fun routes(from: Int, to: Int, closed: BooleanArray?, max: Int, ratio: Double): List<NetRoute> {
        failure = ""
        if (!d.hasTrack[from]) { failure = "start"; return emptyList() }
        if (!d.hasTrack[to]) { failure = "destination"; return emptyList() }
        val prep = prepare(from, to, closed, null, null)
        val best = search(from, to, prep, null) ?: return emptyList()
        val found = ArrayList<NetRoute>()
        found.add(best)
        val queue = ArrayList<Pair<NetRoute, Set<Int>>>()
        queue.add(Pair(best, emptySet()))
        val tried = HashSet<Set<Int>>()
        var qi = 0
        while (qi < queue.size && qi < 60) {
            val (r, ban) = queue[qi++]
            for (h in routeHops(r)) {
                if (d.hopWalk[h]) continue
                val b = ban + h
                if (!tried.add(b)) continue
                val alt = search(from, to, prep, b) ?: continue
                if (alt.costM > best.costM * ratio) continue
                queue.add(Pair(alt, b))
                if (found.none { similar(it, alt) }) found.add(alt)
            }
        }
        return found.sortedBy { it.costM }.take(max)
    }

    /** Two routes are the same journey when most of their stations are shared. */
    private fun similar(a: NetRoute, b: NetRoute): Boolean {
        val sa = a.stations.toSet(); val sb = b.stations.toSet()
        val common = sa.count { it in sb }
        return common >= 0.8 * max(sa.size, sb.size)
    }

    private fun routeHops(r: NetRoute): List<Int> {
        val out = ArrayList<Int>()
        for (k in 0 until r.stations.size - 1) {
            val a = r.stations[k]; val b = r.stations[k + 1]
            var bestH = -1
            for (q in outStart[a] until outStart[a + 1]) {
                val h = outList[q]
                if (d.hopTo[h] == b && (bestH < 0 || d.hopLen[h] < d.hopLen[bestH])) bestH = h
            }
            if (bestH >= 0) out.add(bestH)
        }
        return out
    }
}
