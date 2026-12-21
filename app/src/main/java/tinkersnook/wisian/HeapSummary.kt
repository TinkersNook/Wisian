package tinkersnook.wisian

import java.io.BufferedInputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream

/** Reads a heap dump (.hprof) and lists what the memory is made of, by class: objects, bytes and the largest single arrays. */
object HeapSummary {
    private class In(file: File) {
        private val s = BufferedInputStream(FileInputStream(file), 1 shl 16)
        var pos = 0L
        private val b8 = ByteArray(8)
        fun fill(n: Int) { var g = 0; while (g < n) { val r = s.read(b8, g, n - g); if (r < 0) throw EOFException(); g += r }; pos += n }
        fun u1(): Int { val r = s.read(); if (r < 0) throw EOFException(); pos++; return r }
        fun u2(): Int { fill(2); return ((b8[0].toInt() and 255) shl 8) or (b8[1].toInt() and 255) }
        fun u4(): Long { fill(4); return ((b8[0].toLong() and 255) shl 24) or ((b8[1].toLong() and 255) shl 16) or ((b8[2].toLong() and 255) shl 8) or (b8[3].toLong() and 255) }
        fun u8(): Long { fill(8); var v = 0L; for (i in 0 until 8) v = (v shl 8) or (b8[i].toLong() and 255); return v }
        fun skip(n: Long) { var left = n; while (left > 0) { val k = s.skip(left); if (k <= 0) { if (s.read() < 0) throw EOFException(); pos++; left-- } else { pos += k; left -= k } } }
        fun bytes(n: Int): ByteArray { val a = ByteArray(n); var g = 0; while (g < n) { val r = s.read(a, g, n - g); if (r < 0) throw EOFException(); g += r }; pos += n; return a }
        fun close() = s.close()
    }

    private const val BIG_ARRAY = 64 * 1024L
    private val primName = arrayOf("", "", "object", "", "boolean", "char", "float", "double", "byte", "short", "int", "long")
    private const val HOPS = 4

    private class Tally { var count = 0L; var bytes = 0L }

    /** Object id -> class id for every instance, in two flat arrays (open addressing), so the elements of large arrays can be named. */
    private class Owners {
        private var ids = LongArray(1 shl 20)
        private var cls = LongArray(1 shl 20)
        private var n = 0
        private fun slot(id: Long, mask: Int, a: LongArray): Int { var h = ((id * -7046029254386353131L) ushr 40).toInt() and mask; while (a[h] != 0L && a[h] != id) h = (h + 1) and mask; return h }
        fun put(id: Long, c: Long) {
            if (n * 2 >= ids.size) grow()
            val h = slot(id, ids.size - 1, ids)
            if (ids[h] == 0L) n++
            ids[h] = id; cls[h] = c
        }
        fun get(id: Long): Long { val h = slot(id, ids.size - 1, ids); return if (ids[h] == id) cls[h] else 0L }
        private fun grow() {
            val oi = ids; val oc = cls
            ids = LongArray(oi.size * 2); cls = LongArray(oi.size * 2)
            for (i in oi.indices) if (oi[i] != 0L) { val h = slot(oi[i], ids.size - 1, ids); ids[h] = oi[i]; cls[h] = oc[i] }
        }
    }

    /** An array of objects over [BIG_ARRAY] bytes: its size and a few of its elements, to name what it holds. */
    private class Held(val bytes: Long, val sample: LongArray, val id: Long)

    /** What refers to a large array: the referring object's id (0 for a root or static field) and a description of it. */
    private class Holder(val id: Long, val what: String)

    /** [holders] also finds what refers to the largest arrays, which reads the dump four more times. */
    fun summarise(file: File, top: Int = 40, holders: Boolean = true): String {
        val out = StringBuilder()
        val strings = HashMap<Long, String>()
        val className = HashMap<Long, Long>()        // class object -> name string
        val tally = HashMap<Long, Tally>()           // class object, or -type for a primitive array
        val big = ArrayList<Triple<Long, Long, String>>()   // size, id, description
        val owners = Owners()
        val held = ArrayList<Held>()
        var bad = ""
        fun add(key: Long, bytes: Long) { val t = tally.getOrPut(key) { Tally() }; t.count++; t.bytes += bytes }
        fun nameOf(cid: Long) = (strings[className[cid]] ?: "?").replace('/', '.')

        /** One read of the whole dump. The first pass counts everything; later passes only look for what refers to the ids in [watch]. */
        fun pass(first: Boolean, watch: Set<Long>, found: HashMap<Long, Holder>) {
            val inp = In(file)
            try {
                // Header: "JAVA PROFILE 1.0.x", a zero byte, the size of an id, a timestamp.
                var c: Int
                do c = inp.u1() while (c != 0)
                val idSize = inp.u4().toInt()
                inp.u8()
                fun id(): Long = if (idSize == 4) inp.u4() else inp.u8()
                val primSize = intArrayOf(0, 0, idSize, 0, 1, 2, 4, 8, 1, 2, 4, 8)
                fun root(kind: Int, extra: Long) {
                    val r = id()
                    if (!first && r in watch) found.putIfAbsent(r, Holder(0L, "a root (0x" + kind.toString(16) + ")"))
                    inp.skip(extra)
                }
                while (true) {
                    val tag = try { inp.u1() } catch (e: EOFException) { break }
                    inp.u4()
                    val length = inp.u4()
                    val end = inp.pos + length
                    when (tag) {
                        0x01 -> {
                            val sid = id()
                            val n = (length - idSize).toInt()
                            if (first && n in 0..300) strings[sid] = String(inp.bytes(n), Charsets.UTF_8) else inp.skip(n.toLong())
                        }
                        0x02 -> { inp.u4(); val cid = id(); inp.u4(); val nid = id(); if (first) className[cid] = nid }
                        0x0C, 0x1C -> {
                            while (inp.pos < end) {
                                when (val st = inp.u1()) {
                                    0xFF, 0x05, 0x07, 0x89, 0x8A, 0x8B, 0x8C, 0x8D, 0x90 -> root(st, 0L)
                                    0xC3 -> root(st, 9L)
                                    0x01 -> root(st, idSize.toLong())
                                    0x02, 0x03, 0x08, 0x8E -> root(st, 8L)
                                    0x04, 0x06 -> root(st, 4L)
                                    0xFE -> inp.skip(4L + idSize)
                                    0x20 -> {
                                        val cid = id()
                                        inp.skip(4L + 6L * idSize + 4)
                                        val cp = inp.u2()
                                        for (i in 0 until cp) { inp.u2(); val t = inp.u1(); inp.skip(primSize[t].toLong()) }
                                        val sc = inp.u2()
                                        for (i in 0 until sc) {
                                            val field = id(); val t = inp.u1()
                                            if (t == 2) {
                                                val v = id()
                                                if (!first && v in watch) found.putIfAbsent(v, Holder(0L, "static " + nameOf(cid) + "." + (strings[field] ?: "?")))
                                            } else inp.skip(primSize[t].toLong())
                                        }
                                        val fc = inp.u2()
                                        inp.skip(fc * (idSize + 1L))
                                    }
                                    0x21 -> {
                                        val oid = id()
                                        inp.skip(4L)
                                        val cid = id()
                                        val nb = inp.u4()
                                        if (first) {
                                            inp.skip(nb)
                                            add(cid, nb + 16)
                                            owners.put(oid, cid)
                                        } else {
                                            // Field values are packed, so every position is tested for an id from the watch list.
                                            val data = inp.bytes(nb.toInt())
                                            var i = 0
                                            while (i + idSize <= data.size) {
                                                var v = 0L
                                                for (k in 0 until idSize) v = (v shl 8) or (data[i + k].toLong() and 255)
                                                if (v != 0L && v in watch) found.putIfAbsent(v, Holder(oid, nameOf(cid)))
                                                i++
                                            }
                                        }
                                    }
                                    0x22 -> {
                                        val oid = id()
                                        inp.skip(4L)
                                        val num = inp.u4()
                                        val acid = id()
                                        val b = num * idSize + 16
                                        if (first) {
                                            if (b > BIG_ARRAY) {
                                                val take = minOf(num, 40L).toInt()
                                                val sample = LongArray(take) { id() }
                                                inp.skip((num - take) * idSize)
                                                held.add(Held(b, sample, oid))
                                            } else inp.skip(num * idSize)
                                            add(acid, b)
                                            if (b > 3_000_000) big.add(Triple(b, oid, (strings[className[acid]] ?: "?") + "[" + num + "]"))
                                        } else {
                                            repeat(num.toInt()) {
                                                val v = id()
                                                if (v != 0L && v in watch) found.putIfAbsent(v, Holder(oid, nameOf(acid) + " (array)"))
                                            }
                                        }
                                    }
                                    0x23 -> {
                                        val oid = id()
                                        inp.skip(4L)
                                        val num = inp.u4()
                                        val t = inp.u1()
                                        val b = num * primSize[t] + 16
                                        inp.skip(num * primSize[t])
                                        if (first) {
                                            add(-t.toLong(), b)
                                            if (b > 3_000_000) big.add(Triple(b, oid, primName[t] + "[" + num + "]"))
                                        }
                                    }
                                    else -> { if (first) bad = "Stopped at an unknown record type 0x" + st.toString(16) + "."; inp.skip(maxOf(0L, end - inp.pos)) }
                                }
                            }
                        }
                        else -> inp.skip(length)
                    }
                    if (inp.pos < end) inp.skip(end - inp.pos)
                }
            } finally { inp.close() }
        }

        try {
            pass(true, emptySet(), HashMap())
            val rows = tally.entries.map { e ->
                val name = if (e.key <= 0) primName[(-e.key).toInt().coerceIn(0, 11)] + "[]" else nameOf(e.key)
                Triple(e.value.bytes, e.value.count, name)
            }.sortedByDescending { it.first }
            out.append("Total ").append(rows.sumOf { it.first } / 1048576).append(" MB in ").append(rows.sumOf { it.second }).append(" objects\n")
            out.append("MB / objects / class\n")
            for ((b, c, n) in rows.take(top)) out.append(b / 1048576).append(" MB / ").append(c).append(" / ").append(n).append('\n')
            out.append("The app's own classes:\n")
            for ((b, c, n) in rows.filter { it.third.startsWith("tinkersnook.") }.take(25)) out.append(b / 1048576).append(" MB / ").append(c).append(" / ").append(n).append('\n')
            big.sortByDescending { it.first }
            val top8 = big.take(8)
            out.append("Largest single arrays:\n")
            for ((b, _, d) in top8) out.append(b / 1048576).append(" MB ").append(d).append('\n')
            // What the large arrays of objects hold, by the class of the elements sampled from each (weighted by the array's size).
            val byHeld = HashMap<String, Tally>()
            for (h in held) {
                val names = h.sample.filter { it != 0L }.map { nameOf(owners.get(it)) }
                val name = if (names.isEmpty()) "(only empty slots in the sample)" else names.groupingBy { it }.eachCount().maxByOrNull { it.value }!!.key
                val t = byHeld.getOrPut(name) { Tally() }
                t.count++; t.bytes += h.bytes
            }
            out.append("Object arrays over ").append(BIG_ARRAY / 1024).append(" KB, by what they hold (MB / arrays / elements):\n")
            for ((name, t) in byHeld.entries.sortedByDescending { it.value.bytes }.take(10)) out.append(t.bytes / 1048576).append(" MB / ").append(t.count).append(" / ").append(name).append('\n')
            // What refers to each of the largest arrays, and what refers to that, a few steps up.
            if (holders) {
                out.append("What holds the largest arrays (each step is what refers to the one before):\n")
                // The largest arrays of primitives, and the three largest arrays of objects (by what they hold) when those are smaller.
                val starts = top8.map { Pair(it.third, it.second) } + held.sortedByDescending { it.bytes }.take(3).map { h ->
                    Pair((h.bytes / 1024).toString() + " KB array of " + (h.sample.firstOrNull { it != 0L }?.let { nameOf(owners.get(it)) } ?: "empty slots"), h.id)
                }
                val chains = starts.map { StringBuilder(it.first) }
                val current = starts.map { it.second }.toMutableList()
                for (hop in 0 until HOPS) {
                    val watch = current.filter { it != 0L }.toHashSet()
                    if (watch.isEmpty()) break
                    val found = HashMap<Long, Holder>()
                    pass(false, watch, found)
                    for (i in current.indices) {
                        if (current[i] == 0L) continue
                        val h = found[current[i]]
                        if (h == null) { chains[i].append(" <- nothing found"); current[i] = 0L } else { chains[i].append(" <- ").append(h.what); current[i] = h.id }
                    }
                }
                for (ch in chains) out.append(ch).append('\n')
            }
            if (bad.isNotEmpty()) out.append(bad).append('\n')
        } catch (e: Exception) {
            out.append("Could not read it: ").append(e.javaClass.simpleName).append(' ').append(e.message ?: "")
        }
        return out.toString()
    }
}
