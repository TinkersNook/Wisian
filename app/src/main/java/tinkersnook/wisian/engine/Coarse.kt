package tinkersnook.wisian.engine

import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * A coarse picture of where the roads of a wide area are, kept as a grid of cells: a cell holds a point on the best road
 * through it, and two cells are linked where a road really passes from one to the other. It is far smaller than the roads
 * themselves, so a trip of any length can be planned over it, and the way it finds goes round water and other places no
 * road crosses. It guides the full-detail stages of a long trip; it is not a route to follow.
 *
 * [costs] gives, per road class number (0 until costs.size), what a metre along that class costs: a cell takes its cheapest class.
 */
class CoarseGrid(val south: Double, val west: Double, val north: Double, val east: Double, val cellM: Double, private val costs: DoubleArray) {
    private val dLat = cellM / M_PER_DEG
    private val cosMid = cos(Math.toRadians((south + north) / 2))
    private val dLon = cellM / (M_PER_DEG * cosMid)
    val ny = max(1, ceil((north - south) / dLat).toInt())
    val nx = max(1, ceil((east - west) / dLon).toInt())
    private val cls = ByteArray(nx * ny) { NONE }
    private val links = ByteArray(nx * ny)                 // bit d set: a road passes between this cell and neighbour d
    private val aimLa = FloatArray(nx * ny)               // a cell's road point as degrees north and east of the grid's south-west corner
    private val aimLo = FloatArray(nx * ny)
    private fun aimLat(i: Int) = south + aimLa[i]
    private fun aimLon(i: Int) = west + aimLo[i]

    /** Cells that hold a road. */
    var marked = 0
        private set

    private fun cellAt(lat: Double, lon: Double): Int {
        val cy = floor((lat - south) / dLat).toInt()
        val cx = floor((lon - west) / dLon).toInt()
        return if (cx !in 0..<nx || cy !in 0..<ny) -1 else cy * nx + cx
    }

    private fun dist(aLat: Double, aLon: Double, bLat: Double, bLon: Double) =
        hypot((bLat - aLat) * M_PER_DEG, (bLon - aLon) * M_PER_DEG * cosMid)

    private fun mark(cell: Int, lat: Double, lon: Double, c: Int) {
        val cur = cls[cell].toInt()
        if (cur == NONE.toInt()) { marked++; cls[cell] = c.toByte(); aimLa[cell] = (lat - south).toFloat(); aimLo[cell] = (lon - west).toFloat(); return }
        val better = costs[c] < costs[cur]
        if (better) cls[cell] = c.toByte()
        if (better || (c == cur && nearerCentre(cell, lat, lon))) { aimLa[cell] = (lat - south).toFloat(); aimLo[cell] = (lon - west).toFloat() }
    }

    private fun nearerCentre(cell: Int, lat: Double, lon: Double): Boolean {
        val cLat = south + ((cell / nx) + 0.5) * dLat
        val cLon = west + ((cell % nx) + 0.5) * dLon
        return dist(lat, lon, cLat, cLon) < dist(aimLat(cell), aimLon(cell), cLat, cLon)
    }

    /** Adds a road of class [c] along the line ([lat], [lon]). */
    fun addLine(lat: DoubleArray, lon: DoubleArray, c: Int) {
        var prev = -1
        for (i in lat.indices) {
            if (i == 0) {
                val cell = cellAt(lat[0], lon[0])
                if (cell >= 0) mark(cell, lat[0], lon[0], c)
                prev = cell
                continue
            }
            val len = dist(lat[i - 1], lon[i - 1], lat[i], lon[i])
            val steps = max(1, ceil(len / (cellM / 3)).toInt())
            for (s in 1..steps) {
                val t = s.toDouble() / steps
                val la = lat[i - 1] + t * (lat[i] - lat[i - 1])
                val lo = lon[i - 1] + t * (lon[i] - lon[i - 1])
                val cell = cellAt(la, lo)
                if (cell >= 0) mark(cell, la, lo, c)
                if (cell != prev && cell >= 0 && prev >= 0) link(prev, cell)
                prev = cell
            }
        }
    }

    private fun link(a: Int, b: Int) {
        val dx = (b % nx) - (a % nx); val dy = (b / nx) - (a / nx)
        if (dx !in -1..1 || dy !in -1..1) return
        val d = DIR.indexOfFirst { it[0] == dx && it[1] == dy }
        links[a] = (links[a].toInt() or (1 shl d)).toByte()
        links[b] = (links[b].toInt() or (1 shl (7 - d))).toByte()
    }

    /** The marked cell whose road point is nearest ([lat], [lon]) within [maxM], or -1. */
    private fun nearestMarked(lat: Double, lon: Double, maxM: Double): Int {
        val c = cellAt(lat, lon)
        if (c < 0) return -1
        val r = ceil(maxM / cellM).toInt()
        val cx = c % nx; val cy = c / nx
        var best = -1; var bd = maxM
        for (y in max(0, cy - r)..minOf(ny - 1, cy + r)) for (x in max(0, cx - r)..minOf(nx - 1, cx + r)) {
            val i = y * nx + x
            if (cls[i] == NONE) continue
            val d = dist(lat, lon, aimLat(i), aimLon(i))
            if (d < bd) { bd = d; best = i }
        }
        return best
    }

    /** The cell path found by [route]: its road points, from the start to the destination, and what it covered. */
    class Path(val lat: DoubleArray, val lon: DoubleArray, val cells: Int, val lengthM: Double)

    /**
     * The cheapest way over the cells from the road point nearest the start to the one nearest the destination (each looked
     * for within [snapM]), as the points on the roads along it; null when the roads do not join up, or [cancelled] stopped it.
     */
    fun route(fromLat: Double, fromLon: Double, toLat: Double, toLon: Double, snapM: Double, cancelled: () -> Boolean = { false }): Path? {
        val s = nearestMarked(fromLat, fromLon, snapM)
        val e = nearestMarked(toLat, toLon, snapM)
        if (s < 0 || e < 0) return null
        val n = nx * ny
        val g = DoubleArray(n) { Double.MAX_VALUE }
        val prev = IntArray(n) { -1 }
        val done = BooleanArray(n)
        var cheapest = Double.MAX_VALUE
        for (c in costs) if (c < cheapest) cheapest = c
        val heap = Heap()
        g[s] = 0.0
        heap.push(dist(aimLat(s), aimLon(s), aimLat(e), aimLon(e)) * cheapest, s)
        var pops = 0
        while (heap.size > 0) {
            if (++pops and 4095 == 0 && cancelled()) return null
            val i = heap.pop()
            if (done[i]) continue
            done[i] = true
            if (i == e) break
            val x = i % nx; val y = i / nx
            val mask = links[i].toInt()
            for (d in 0 until 8) {
                if (mask and (1 shl d) == 0) continue
                val j = (y + DIR[d][1]) * nx + (x + DIR[d][0])
                if (j !in 0..<n || done[j]) continue
                val step = dist(aimLat(i), aimLon(i), aimLat(j), aimLon(j)) * costs[cls[j].toInt()]
                val ng = g[i] + step
                if (ng < g[j]) {
                    g[j] = ng; prev[j] = i
                    heap.push(ng + dist(aimLat(j), aimLon(j), aimLat(e), aimLon(e)) * cheapest, j)
                }
            }
        }
        if (!done[e]) return null
        var count = 0
        var at = e
        while (at != -1) { count++; at = prev[at] }
        val la = DoubleArray(count + 2); val lo = DoubleArray(count + 2)
        la[0] = fromLat; lo[0] = fromLon
        at = e
        for (k in count downTo 1) { la[k] = aimLat(at); lo[k] = aimLon(at); at = prev[at] }
        la[count + 1] = toLat; lo[count + 1] = toLon
        var length = 0.0
        for (k in 1 until la.size) length += dist(la[k - 1], lo[k - 1], la[k], lo[k])
        return Path(la, lo, count, length)
    }

    private class Heap {
        private var keys = DoubleArray(1024)
        private var vals = IntArray(1024)
        var size = 0
            private set
        fun push(k: Double, v: Int) {
            if (size == keys.size) { keys = keys.copyOf(size * 2); vals = vals.copyOf(size * 2) }
            var i = size++
            while (i > 0) {
                val p = (i - 1) ushr 1
                if (keys[p] <= k) break
                keys[i] = keys[p]; vals[i] = vals[p]; i = p
            }
            keys[i] = k; vals[i] = v
        }
        fun pop(): Int {
            val top = vals[0]
            size--
            if (size > 0) {
                val k = keys[size]; val v = vals[size]
                var i = 0
                while (true) {
                    var c = 2 * i + 1
                    if (c >= size) break
                    if (c + 1 < size && keys[c + 1] < keys[c]) c++
                    if (keys[c] >= k) break
                    keys[i] = keys[c]; vals[i] = vals[c]; i = c
                }
                keys[i] = k; vals[i] = v
            }
            return top
        }
    }

    companion object {
        private const val M_PER_DEG = 111_320.0
        private const val NONE: Byte = 127
        private const val MAX_CELLS = 1_500_000
        /** Neighbour directions; direction 7 - d is the opposite of d. */
        private val DIR = arrayOf(intArrayOf(-1, -1), intArrayOf(0, -1), intArrayOf(1, -1), intArrayOf(-1, 0), intArrayOf(1, 0), intArrayOf(-1, 1), intArrayOf(0, 1), intArrayOf(1, 1))

        /** A grid over the box with cells of about [floorM] (2 km by default), larger when the box is so wide that it would need over 1.5 million cells. */
        fun over(south: Double, west: Double, north: Double, east: Double, costs: DoubleArray, floorM: Double = 2_000.0): CoarseGrid =
            CoarseGrid(south, west, north, east, cellFor(south, west, north, east, floorM), costs)

        /** The cell size [over] uses for the box. */
        fun cellFor(south: Double, west: Double, north: Double, east: Double, floorM: Double = 2_000.0): Double {
            val cosMid = cos(Math.toRadians((south + north) / 2))
            val areaM2 = (north - south) * M_PER_DEG * (east - west) * M_PER_DEG * cosMid
            return max(floorM, sqrt(areaM2 / MAX_CELLS))
        }
    }
}

/**
 * The same area as several grids laid a quarter of a cell apart, filled together. Whether a thin link (a lone road over a ridge or a
 * crossing) joins two cells depends on where the cell edges fall, so one grid can miss a way that another finds; the shortest way over
 * any of them is the guide. The number of grids is kept down so that all of them together stay within [maxCells] cells.
 */
class CoarseGrids(south: Double, west: Double, north: Double, east: Double, costs: DoubleArray, floorM: Double = 2_000.0, wanted: Int = 16, maxCells: Double = 1_500_000.0) {
    private val grids: List<CoarseGrid>

    init {
        val cell = CoarseGrid.cellFor(south, west, north, east, floorM)
        val dLat = cell / M_PER_DEG
        val dLon = cell / (M_PER_DEG * cos(Math.toRadians((south + north) / 2)))
        val cells = ceil((north - south) / dLat) * ceil((east - west) / dLon)
        val n = (maxCells / max(1.0, cells)).toInt().coerceIn(1, max(1, min(wanted, SHIFTS.size)))
        grids = List(n) { k -> CoarseGrid(south - SHIFTS[k][0] * dLat / 4, west - SHIFTS[k][1] * dLon / 4, north, east, cell, costs) }
    }

    /** How many grids there are. */
    val count: Int get() = grids.size
    val nx: Int get() = grids[0].nx
    val ny: Int get() = grids[0].ny
    val cellM: Double get() = grids[0].cellM
    val marked: Int get() = grids[0].marked

    fun addLine(lat: DoubleArray, lon: DoubleArray, c: Int) { for (g in grids) g.addLine(lat, lon, c) }

    /** The shortest of the grids' ways (see [CoarseGrid.route]); null when none joins up. */
    fun route(fromLat: Double, fromLon: Double, toLat: Double, toLon: Double, snapM: Double, cancelled: () -> Boolean = { false }): CoarseGrid.Path? {
        var best: CoarseGrid.Path? = null
        for (g in grids) {
            val p = g.route(fromLat, fromLon, toLat, toLon, snapM, cancelled)
            if (p != null && (best == null || p.lengthM < best.lengthM)) best = p
            if (cancelled()) return null
        }
        return best
    }

    companion object {
        private const val M_PER_DEG = 111_320.0
        /** Shifts in quarters of a cell (south, west): the first four are half a cell apart, so a few grids already differ most. */
        private val SHIFTS = arrayOf(
            intArrayOf(0, 0), intArrayOf(2, 2), intArrayOf(0, 2), intArrayOf(2, 0), intArrayOf(1, 1), intArrayOf(3, 3), intArrayOf(1, 3), intArrayOf(3, 1),
            intArrayOf(0, 1), intArrayOf(1, 0), intArrayOf(2, 3), intArrayOf(3, 2), intArrayOf(0, 3), intArrayOf(3, 0), intArrayOf(1, 2), intArrayOf(2, 1),
        )
    }
}
