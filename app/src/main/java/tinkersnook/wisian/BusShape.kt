package tinkersnook.wisian

import java.util.PriorityQueue
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * The way a bus really runs between two stops: the route lines (from the operator's timetable data) of that route number
 * joined end to end from one stop to the next, so a drawn journey follows the roads and not a straight line.
 */
object BusShape {
    private const val M = 111_320.0

    class Path(val lat: DoubleArray, val lon: DoubleArray)

    private fun isRoute(links: String, route: String): Boolean {
        var from = 0
        while (true) {
            val at = links.indexOf(route, from)
            if (at < 0) return false
            val end = at + route.length
            if ((at == 0 || links[at - 1] == ' ') && (end == links.length || links[end] == ' ')) return true
            from = at + 1
        }
    }

    /**
     * Points from ([aLat],[aLon]) to ([bLat],[bLon]) along the lines of [route], or null when they do not join up. Tried
     * strictly first; then with gaps of up to 150 m between pieces forgiven and a wider search; then along the lines of any
     * route, so a stretch the route's own data lacks still follows a road a bus runs on.
     */
    fun follow(links: List<BusLink>, route: String, aLat: Double, aLon: Double, bLat: Double, bLon: Double): Path? =
        attempt(links, route, aLat, aLon, bLat, bLon, 15.0, 80.0, 250.0, 0.0)
            ?: attempt(links, route, aLat, aLon, bLat, bLon, 150.0, 120.0, 600.0, 0.3)
            ?: attempt(links, null, aLat, aLon, bLat, bLon, 150.0, 120.0, 600.0, 0.3)

    /** One try: pieces whose ends are within [joinM] are one line, a stop may be [snapM] from the line, the search reaches [padM] (and [padShare] of the distance between the stops) round the stops. A null [route] takes every route's lines. */
    private fun attempt(links: List<BusLink>, route: String?, aLat: Double, aLon: Double, bLat: Double, bLon: Double, joinM: Double, snapM: Double, padM: Double, padShare: Double): Path? {
        val cosLat = cos(Math.toRadians((aLat + bLat) / 2))
        val reach = hypot((bLon - aLon) * M * cosLat, (bLat - aLat) * M)
        if (route == null && reach > 4000.0) return null   // every route's lines over a long way would be too many to search
        val pad = min(max(padM, padShare * reach), 4000.0)
        val padLat = pad / M; val padLon = pad / (M * cosLat)
        val s = min(aLat, bLat) - padLat; val n = max(aLat, bLat) + padLat
        val w = min(aLon, bLon) - padLon; val e = max(aLon, bLon) + padLon
        // Nodes are the points of the pieces that lie in the search box; each piece joins its neighbouring points.
        val nLat = ArrayList<Double>(); val nLon = ArrayList<Double>()
        val adj = ArrayList<ArrayList<Pair<Int, Double>>>()
        val ends = ArrayList<Int>()
        val seen = HashMap<Long, Int>()
        fun node(la: Double, lo: Double): Int {
            val key = ((la * 1e5).roundToLong() shl 32) xor ((lo * 1e5).roundToLong() and 0xFFFFFFFFL)
            return seen.getOrPut(key) { nLat.add(la); nLon.add(lo); adj.add(ArrayList()); nLat.size - 1 }
        }
        fun d(i: Int, j: Int) = hypot((nLon[i] - nLon[j]) * M * cosLat, (nLat[i] - nLat[j]) * M)
        fun join(i: Int, j: Int) { if (i == j) return; val len = d(i, j); adj[i].add(Pair(j, len)); adj[j].add(Pair(i, len)) }
        for (l in links) {
            if (route != null && !isRoute(l.routes, route)) continue
            var prev = -1
            for (k in l.lat.indices) {
                val la = l.lat[k]; val lo = l.lon[k]
                if (la !in s..n || lo !in w..e) { prev = -1; continue }
                val cur = node(la, lo)
                if (prev >= 0) join(prev, cur)
                if (k == 0 || k == l.lat.size - 1) ends.add(cur)
                prev = cur
            }
        }
        if (nLat.isEmpty()) return null
        // Pieces that meet end to end are joined even when their ends are a few metres apart.
        for (i in ends.indices) for (j in i + 1 until ends.size) if (ends[i] != ends[j] && d(ends[i], ends[j]) <= joinM) join(ends[i], ends[j])
        fun nearest(la: Double, lo: Double): Int {
            var best = -1; var bd = snapM
            for (i in nLat.indices) {
                val dd = hypot((nLon[i] - lo) * M * cosLat, (nLat[i] - la) * M)
                if (dd < bd) { bd = dd; best = i }
            }
            return best
        }
        val from = nearest(aLat, aLon); val to = nearest(bLat, bLon)
        if (from < 0 || to < 0) return null
        val dist = DoubleArray(nLat.size) { Double.MAX_VALUE }
        val back = IntArray(nLat.size) { -1 }
        val queue = PriorityQueue<Pair<Int, Double>>(compareBy { it.second })
        dist[from] = 0.0; queue.add(Pair(from, 0.0))
        while (queue.isNotEmpty()) {
            val (u, du) = queue.poll() ?: break
            if (du > dist[u]) continue
            if (u == to) break
            for ((v, len) in adj[u]) {
                val nd = du + len
                if (nd < dist[v]) { dist[v] = nd; back[v] = u; queue.add(Pair(v, nd)) }
            }
        }
        if (dist[to] == Double.MAX_VALUE) return null
        val straight = hypot((bLon - aLon) * M * cosLat, (bLat - aLat) * M)
        if (dist[to] > 3.0 * straight + 300.0) return null
        val ids = ArrayList<Int>()
        var at = to
        while (at >= 0) { ids.add(at); at = back[at] }
        ids.reverse()
        val la = ArrayList<Double>(); val lo = ArrayList<Double>()
        la.add(aLat); lo.add(aLon)
        for (i in ids) { la.add(nLat[i]); lo.add(nLon[i]) }
        la.add(bLat); lo.add(bLon)
        return Path(la.toDoubleArray(), lo.toDoubleArray())
    }
}
