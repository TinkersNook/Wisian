package tinkersnook.wisian.engine

import kotlin.math.floor

/** A map from a long to an int without boxing, open addressing. */
internal class LongIntMap(initial: Int = 64) {
    private var cap = 16
    private var keys: LongArray
    private var vals: IntArray
    private var used: BooleanArray
    var size = 0
        private set

    init {
        while (cap < initial * 2) cap = cap shl 1
        keys = LongArray(cap); vals = IntArray(cap); used = BooleanArray(cap)
    }

    private fun slot(k: Long): Int {
        var h = k * -7046029254386353131L
        h = h xor (h ushr 32)
        return h.toInt() and (cap - 1)
    }

    fun get(k: Long, none: Int): Int {
        var i = slot(k)
        while (used[i]) { if (keys[i] == k) return vals[i]; i = (i + 1) and (cap - 1) }
        return none
    }

    fun put(k: Long, v: Int) {
        if (size * 2 >= cap) grow()
        var i = slot(k)
        while (used[i]) { if (keys[i] == k) { vals[i] = v; return }; i = (i + 1) and (cap - 1) }
        used[i] = true; keys[i] = k; vals[i] = v; size++
    }

    private fun grow() {
        val ok = keys; val ov = vals; val ou = used
        cap = cap shl 1
        keys = LongArray(cap); vals = IntArray(cap); used = BooleanArray(cap)
        size = 0
        for (i in ok.indices) if (ou[i]) put(ok[i], ov[i])
    }
}

/** Items filed under the square cells of a grid, found again by cell once [build] has been called. */
internal class CellGrid(private val cell: Double) {
    private val index = LongIntMap(1024)
    private var cellOf = IntArray(1024)
    private var idOf = IntArray(1024)
    private var n = 0
    private var cells = 0
    var start = IntArray(1)
        private set
    var items = IntArray(0)
        private set

    fun cellOf(v: Double): Long = floor(v / cell).toLong()
    private fun key(ci: Long, cj: Long) = (ci shl 32) xor (cj and 0xFFFFFFFFL)

    fun add(ci: Long, cj: Long, id: Int) {
        val k = key(ci, cj)
        var c = index.get(k, -1)
        if (c < 0) { c = cells++; index.put(k, c) }
        if (n == cellOf.size) { cellOf = cellOf.copyOf(n * 2); idOf = idOf.copyOf(n * 2) }
        cellOf[n] = c; idOf[n] = id; n++
    }

    fun addPoint(lat: Double, lon: Double, id: Int) = add(cellOf(lat), cellOf(lon), id)

    fun build() {
        start = IntArray(cells + 1)
        for (i in 0 until n) start[cellOf[i] + 1]++
        for (c in 0 until cells) start[c + 1] += start[c]
        val fill = start.copyOf()
        items = IntArray(n)
        for (i in 0 until n) items[fill[cellOf[i]]++] = idOf[i]
    }

    /** The slot of a cell (its items run from start`slot` to start[slot + 1]), or -1 when nothing is filed there. */
    fun find(ci: Long, cj: Long): Int = index.get(key(ci, cj), -1)
}

/** A binary heap of ints ordered by a double. */
internal class MinHeap {
    private var keys = DoubleArray(256)
    private var items = IntArray(256)
    var size = 0
        private set
    var topKey = 0.0
        private set

    fun clear() { size = 0 }
    fun isNotEmpty() = size > 0

    fun push(k: Double, v: Int) {
        if (size == keys.size) { keys = keys.copyOf(size * 2); items = items.copyOf(size * 2) }
        var i = size++
        while (i > 0) {
            val p = (i - 1) shr 1
            if (keys[p] <= k) break
            keys[i] = keys[p]; items[i] = items[p]; i = p
        }
        keys[i] = k; items[i] = v
    }

    /** Removes the smallest and returns its item; its key is then [topKey]. */
    fun pop(): Int {
        val out = items[0]
        topKey = keys[0]
        size--
        if (size > 0) {
            val k = keys[size]; val v = items[size]
            var i = 0
            while (true) {
                var c = 2 * i + 1
                if (c >= size) break
                if (c + 1 < size && keys[c + 1] < keys[c]) c++
                if (keys[c] >= k) break
                keys[i] = keys[c]; items[i] = items[c]; i = c
            }
            keys[i] = k; items[i] = v
        }
        return out
    }
}
