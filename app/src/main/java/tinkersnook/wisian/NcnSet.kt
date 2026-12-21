package tinkersnook.wisian

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import tinkersnook.wisian.engine.RoutePreference

/**
 * The numbered cycle routes as a few flat arrays: each line is a run of points in [la] and [lo] (millionths of a degree, as in the
 * file), with the route number shared between the lines that carry it. Great Britain's routes are about 170,000 short lines, so
 * one object per line cost far more than the coordinates themselves.
 */
class NcnSet private constructor(
    private val refs: Array<String>,
    private val refOf: IntArray,
    private val regionalOf: BooleanArray,
    /** Where each line's points begin in [la] and [lo]; one more entry marks the end of the last line. */
    internal val start: IntArray,
    internal val la: IntArray,
    internal val lo: IntArray,
) {
    val count: Int get() = refOf.size
    val isEmpty: Boolean get() = refOf.isEmpty()
    val hasRegional: Boolean get() = regionalOf.any { it }

    private val minLa = IntArray(count)
    private val maxLa = IntArray(count)
    private val minLo = IntArray(count)
    private val maxLo = IntArray(count)

    init {
        for (i in 0 until count) {
            var a = Int.MAX_VALUE; var b = Int.MIN_VALUE; var c = Int.MAX_VALUE; var d = Int.MIN_VALUE
            for (p in start[i] until start[i + 1]) {
                val y = la[p]; val x = lo[p]
                if (y < a) a = y
                if (y > b) b = y
                if (x < c) c = x
                if (x > d) d = x
            }
            minLa[i] = a; maxLa[i] = b; minLo[i] = c; maxLo[i] = d
        }
    }

    fun ref(line: Int): String = refs[refOf[line]]
    fun regional(line: Int): Boolean = regionalOf[line]
    fun minLat(line: Int): Double = minLa[line] / SCALE
    fun maxLat(line: Int): Double = maxLa[line] / SCALE
    fun minLon(line: Int): Double = minLo[line] / SCALE
    fun maxLon(line: Int): Double = maxLo[line] / SCALE
    fun lat(point: Int): Double = la[point] / SCALE
    fun lon(point: Int): Double = lo[point] / SCALE

    /** Collects lines, then [build]s the set. Points are stored to a millionth of a degree (about 0.1 m). */
    class Builder {
        private val refs = ArrayList<String>()
        private val refIndex = HashMap<String, Int>()
        private var refOf = IntArray(1024)
        private var regionalOf = BooleanArray(1024)
        private var start = IntArray(1025)
        private var la = IntArray(1 shl 16)
        private var lo = IntArray(1 shl 16)
        var count = 0
            private set
        private var points = 0

        private fun room(more: Int) {
            if (count + 1 >= refOf.size) {
                val n = refOf.size * 2
                refOf = refOf.copyOf(n); regionalOf = regionalOf.copyOf(n); start = start.copyOf(n + 1)
            }
            if (points + more > la.size) {
                val n = max(la.size * 2, points + more)
                la = la.copyOf(n); lo = lo.copyOf(n)
            }
        }

        private fun open(ref: String, regional: Boolean, more: Int) {
            room(more)
            refOf[count] = refIndex.getOrPut(ref) { refs.add(ref); refs.size - 1 }
            regionalOf[count] = regional
            start[count] = points
        }

        private fun close() { count++; start[count] = points }

        /** Adds a line from degrees. */
        fun add(ref: String, regional: Boolean, lat: DoubleArray, lon: DoubleArray) {
            open(ref, regional, lat.size)
            for (i in lat.indices) { la[points] = (lat[i] * SCALE).roundToInt(); lo[points] = (lon[i] * SCALE).roundToInt(); points++ }
            close()
        }

        /** Adds a line of [set] as it is. */
        fun add(set: NcnSet, line: Int) {
            val from = set.start[line]; val to = set.start[line + 1]
            open(set.ref(line), set.regional(line), to - from)
            for (p in from until to) { la[points] = set.la[p]; lo[points] = set.lo[p]; points++ }
            close()
        }

        /** Starts a line read from a file (points in millionths), filled by [point]. */
        internal fun begin(ref: String, regional: Boolean, size: Int) = open(ref, regional, size)
        internal fun point(y: Int, x: Int) { la[points] = y; lo[points] = x; points++ }
        internal fun end() = close()

        fun build(): NcnSet = NcnSet(refs.toTypedArray(), refOf.copyOf(count), regionalOf.copyOf(count), start.copyOf(count + 1), la.copyOf(points), lo.copyOf(points))
    }

    companion object {
        private const val SCALE = 1e6
        val EMPTY: NcnSet = Builder().build()

        /** Writes the set in the route file format: per line a name (a leading ~ marks a regional route), then its points as steps. */
        fun write(f: File, set: NcnSet) {
            val tmp = File(f.path + ".tmp")
            DataOutputStream(tmp.outputStream().buffered()).use { o ->
                o.writeInt(set.count)
                for (i in 0 until set.count) {
                    o.writeUTF((if (set.regional(i)) "~" else "") + set.ref(i))
                    val from = set.start[i]; val to = set.start[i + 1]
                    o.writeInt(to - from)
                    var pa = 0; var po = 0
                    for (p in from until to) {
                        o.writeInt(set.la[p] - pa); o.writeInt(set.lo[p] - po)
                        pa = set.la[p]; po = set.lo[p]
                    }
                }
            }
            tmp.renameTo(f)
        }

        /** Reads a route file; empty when there is none. */
        fun read(f: File): NcnSet {
            if (!f.exists()) return EMPTY
            DataInputStream(f.inputStream().buffered()).use { i ->
                val b = Builder()
                repeat(i.readInt()) {
                    val stored = i.readUTF()
                    val m = i.readInt()
                    b.begin(stored.removePrefix("~"), stored.startsWith("~"), m)
                    var pa = 0; var po = 0
                    repeat(m) {
                        pa += i.readInt(); po += i.readInt()
                        b.point(pa, po)
                    }
                    b.end()
                }
                return b.build()
            }
        }
    }
}

/**
 * A grid over the route segments so "is this point on a route" is answered without scanning them all. It reads the points of the
 * set where they are (nothing is copied), and keeps the grid cells in sorted order with the segments that pass through each.
 * Only the national routes count; a point that ends a line, or lies on a regional one, starts no segment.
 */
class NcnIndex(private val set: NcnSet, private val toleranceM: Double = 15.0) : RoutePreference {
    private val cell = 0.001   // degrees, about 110 m of latitude
    private val la = set.la
    private val lo = set.lo
    private val last: BooleanArray        // no segment starts at this point
    private val cellKeys: LongArray       // the cells that have segments, in order
    private val cellStart: IntArray       // where each cell's segments begin in [segs]; one more entry marks the end
    private val segs: IntArray            // segment numbers (a segment runs from point i to point i + 1)

    init {
        val points = la.size
        last = BooleanArray(points)
        for (line in 0 until set.count) {
            val from = set.start[line]; val to = set.start[line + 1]
            val skip = set.regional(line)
            for (p in from until to) last[p] = skip || p == to - 1
        }
        // Every cell a segment passes through, sampled finer than a cell; packed as cell number and segment so they sort together.
        var pairs = LongArray(1 shl 20)
        var n = 0
        for (i in 0 until points - 1) {
            if (last[i]) continue
            val y0 = la[i] / 1e6; val y1 = la[i + 1] / 1e6; val x0 = lo[i] / 1e6; val x1 = lo[i + 1] / 1e6
            val steps = (max(abs(y1 - y0), abs(x1 - x0)) / (cell / 2)).toInt() + 1
            var prev = -1L
            for (k in 0..steps) {
                val t = k.toDouble() / steps
                val key = cellKey(y0 + (y1 - y0) * t, x0 + (x1 - x0) * t)
                if (key < 0 || key == prev) continue
                prev = key
                if (n == pairs.size) pairs = pairs.copyOf(n * 2)
                pairs[n++] = (key shl 32) or i.toLong()
            }
        }
        java.util.Arrays.sort(pairs, 0, n)
        var cells = 0
        for (k in 0 until n) if (k == 0 || (pairs[k] ushr 32) != (pairs[k - 1] ushr 32)) cells++
        cellKeys = LongArray(cells); cellStart = IntArray(cells + 1); segs = IntArray(n)
        var c = -1
        for (k in 0 until n) {
            val key = pairs[k] ushr 32
            if (c < 0 || cellKeys[c] != key) { c++; cellKeys[c] = key; cellStart[c] = k }
            segs[k] = (pairs[k] and 0xFFFFFFFFL).toInt()
        }
        cellStart[cells] = n
    }

    /** The grid cell holding a point as one number, or -1 outside the area the routes are in (Great Britain and its islands). */
    private fun cellKey(la: Double, lo: Double): Long = keyOf(floor(la / cell).toLong(), floor(lo / cell).toLong())

    private fun keyOf(cy: Long, cx: Long): Long {
        val y = cy - CELL_Y0
        val x = cx + CELL_X0
        return if (y !in 0..<CELL_Y || x !in 0..<CELL_X) -1L else y * CELL_X + x
    }

    override fun near(lat: Double, lon: Double): Boolean {
        val kx = 111320.0 * cos(Math.toRadians(lat))
        val ky = 110540.0
        val y = floor(lat / cell).toLong(); val x = floor(lon / cell).toLong()
        for (dy in -1L..1L) for (dx in -1L..1L) {
            val key = keyOf(y + dy, x + dx)
            if (key < 0) continue
            val c = java.util.Arrays.binarySearch(cellKeys, key)
            if (c < 0) continue
            for (j in cellStart[c] until cellStart[c + 1]) {
                val id = segs[j]
                val ax = lo[id] / 1e6; val ay = la[id] / 1e6
                val px = (lon - ax) * kx; val py = (lat - ay) * ky
                val sx = (lo[id + 1] / 1e6 - ax) * kx; val sy = (la[id + 1] / 1e6 - ay) * ky
                val len2 = sx * sx + sy * sy
                val t = if (len2 < 1e-9) 0.0 else ((px * sx + py * sy) / len2).coerceIn(0.0, 1.0)
                if (hypot(px - sx * t, py - sy * t) <= toleranceM) return true
            }
        }
        return false
    }

    private companion object {
        const val CELL_Y0 = 49000L   // 49.0 degrees north
        const val CELL_Y = 12000L    // to 61.0
        const val CELL_X0 = 9000L    // 9.0 degrees west
        const val CELL_X = 12000L    // to 3.0 east
    }
}
