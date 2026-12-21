package tinkersnook.wisian

import kotlin.math.roundToInt
import tinkersnook.wisian.engine.RoadKind
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile

/**
 * The roads read from each map tile, kept in files so a tile read before (by an earlier route, a reroute or an
 * earlier stage of a long one) is not decoded from the map again. Tiles are grouped in blocks of [BLOCK] by [BLOCK]
 * to keep the number of files small; a block file is a run of records, each one tile, added as tiles are read.
 * It is only a cache: anything unreadable is ignored and read from the map again.
 */
object RoadCache {
    private const val BLOCK = 16
    private const val MAX_BLOCKS_HELD = 24
    private const val MAX_BYTES = 400L * 1024 * 1024
    private const val VERSION = 1

    /** A road piece in a tile, as the map gives it: [raw] kind as drawn, [kind] as routed, coordinates in whole microdegrees. */
    class Way(val raw: RoadKind, val kind: RoadKind, val lat: DoubleArray, val lon: DoubleArray, val name: String?, val oneway: Int)

    private class Block(val file: File) {
        var bytes = ByteArray(0)
        var size = 0
        var saved = 0                 // bytes already in the file
        val at = IntArray(BLOCK * BLOCK * 2) { -1 }   // payload start and length of each tile, -1 where the tile is not here
        fun append(b: ByteArray, from: Int, n: Int) {
            if (size + n > bytes.size) bytes = bytes.copyOf(maxOf(size + n, bytes.size * 2, 4096))
            System.arraycopy(b, from, bytes, size, n)
            size += n
        }
    }

    private var dir: File? = null
    private var written = 0L
    private val held = object : LinkedHashMap<Long, Block>(32, 0.75f, true) {}

    /** Starts using the cache folder for [map] under [root]: caches of other maps are deleted, and the cache is trimmed to its size limit. */
    @Synchronized fun open(root: File, map: File) {
        val key = Integer.toHexString((map.path + "|" + map.length() + "|" + map.lastModified() + "|" + VERSION + "|" + RoadKind.entries.joinToString { it.name }).hashCode())
        val d = File(root, key)
        if (d == dir) return
        flush()
        held.clear()
        root.listFiles()?.forEach { if (it != d) it.deleteRecursively() }
        d.mkdirs()
        dir = d
        trim(d)
    }

    /** The roads of tile ([x], [y]), or null when it is not cached. */
    @Synchronized fun get(x: Int, y: Int): List<Way>? {
        val b = block(x, y) ?: return null
        val t = (y % BLOCK) * BLOCK + (x % BLOCK)
        val start = b.at[2 * t]
        if (start < 0) return null
        return runCatching { decode(b.bytes, start, b.at[2 * t + 1]) }.getOrNull()
    }

    /** Keeps the roads of tile ([x], [y]). */
    @Synchronized fun put(x: Int, y: Int, ways: List<Way>) {
        val b = block(x, y) ?: return
        val t = (y % BLOCK) * BLOCK + (x % BLOCK)
        if (b.at[2 * t] >= 0) return
        val payload = encode(ways)
        val head = ByteArray(5)
        head[0] = t.toByte()
        head[1] = (payload.size ushr 24).toByte(); head[2] = (payload.size ushr 16).toByte(); head[3] = (payload.size ushr 8).toByte(); head[4] = payload.size.toByte()
        b.append(head, 0, 5)
        val start = b.size
        b.append(payload, 0, payload.size)
        b.at[2 * t] = start; b.at[2 * t + 1] = payload.size
    }

    /** Writes what has been added to the files. */
    @Synchronized fun flush() {
        for (b in held.values) save(b)
        val d = dir
        if (d != null && written > 50L * 1024 * 1024) { written = 0; trim(d) }
    }

    private fun save(b: Block) {
        if (b.size == b.saved) return
        runCatching {
            b.file.parentFile?.mkdirs()
            RandomAccessFile(b.file, "rw").use { f ->
                f.setLength(b.saved.toLong())
                f.seek(b.saved.toLong())
                f.write(b.bytes, b.saved, b.size - b.saved)
            }
            written += b.size - b.saved
            b.saved = b.size
        }
    }

    private fun block(x: Int, y: Int): Block? {
        val d = dir ?: return null
        val bx = x / BLOCK; val by = y / BLOCK
        val key = bx.toLong() shl 32 or by.toLong()
        held[key]?.let { return it }
        val b = Block(File(d, bx.toString() + "_" + by))
        if (b.file.isFile) runCatching {
            val data = b.file.readBytes()
            b.bytes = data; b.size = data.size
            var p = 0
            while (p + 5 <= data.size) {
                val t = data[p].toInt() and 0xFF
                val n = ((data[p + 1].toInt() and 0xFF) shl 24) or ((data[p + 2].toInt() and 0xFF) shl 16) or ((data[p + 3].toInt() and 0xFF) shl 8) or (data[p + 4].toInt() and 0xFF)
                if (n < 0 || p + 5 + n > data.size) break
                b.at[2 * t] = p + 5; b.at[2 * t + 1] = n
                p += 5 + n
            }
            b.size = p          // anything after the last whole record is dropped, and written over when more is added
            b.saved = p
        }
        held[key] = b
        while (held.size > MAX_BLOCKS_HELD) {
            val eldest = held.entries.iterator().next()
            save(eldest.value)
            held.remove(eldest.key)
        }
        return b
    }

    private fun trim(d: File) {
        val files = d.listFiles() ?: return
        var total = files.sumOf { it.length() }
        if (total <= MAX_BYTES) return
        for (f in files.sortedBy { it.lastModified() }) {
            if (total <= MAX_BYTES * 8 / 10) break
            total -= f.length()
            f.delete()
        }
    }

    // ---- records ----

    private fun zigzag(v: Int) = (v shl 1) xor (v shr 31)
    private fun unzigzag(v: Int) = (v ushr 1) xor -(v and 1)

    private fun ByteArrayOutputStream.varint(v0: Int) {
        var v = v0
        while (v and 0x7F.inv() != 0) { write((v and 0x7F) or 0x80); v = v ushr 7 }
        write(v)
    }

    private fun encode(ways: List<Way>): ByteArray {
        val o = ByteArrayOutputStream(256)
        o.varint(ways.size)
        for (w in ways) {
            o.write(w.raw.ordinal); o.write(w.kind.ordinal)
            o.write(if (w.oneway > 0) 1 else if (w.oneway < 0) 2 else 0)
            val nm = w.name?.toByteArray(Charsets.UTF_8)
            o.varint(nm?.size?.plus(1) ?: 0)
            if (nm != null) o.write(nm, 0, nm.size)
            o.varint(w.lat.size)
            var pa = 0; var po = 0
            for (i in w.lat.indices) {
                val a = (w.lat[i] * 1e6).roundToInt(); val b = (w.lon[i] * 1e6).roundToInt()
                o.varint(zigzag(a - pa)); o.varint(zigzag(b - po))
                pa = a; po = b
            }
        }
        return o.toByteArray()
    }

    private fun decode(data: ByteArray, start: Int, length: Int): List<Way> {
        var p = start
        val end = start + length
        fun varint(): Int {
            var shift = 0; var v = 0
            while (true) {
                if (p >= end) throw IllegalStateException()
                val b = data[p++].toInt()
                v = v or ((b and 0x7F) shl shift)
                if (b and 0x80 == 0) return v
                shift += 7
            }
        }
        val kinds = RoadKind.entries
        val n = varint()
        val out = ArrayList<Way>(n)
        repeat(n) {
            val raw = kinds[data[p++].toInt()]; val kind = kinds[data[p++].toInt()]
            val ow = when (data[p++].toInt()) { 1 -> 1; 2 -> -1; else -> 0 }
            val nl = varint()
            val name = if (nl == 0) null else String(data, p, nl - 1, Charsets.UTF_8).also { p += nl - 1 }
            val count = varint()
            val lat = DoubleArray(count); val lon = DoubleArray(count)
            var a = 0; var b = 0
            for (i in 0 until count) {
                a += unzigzag(varint()); b += unzigzag(varint())
                lat[i] = a / 1_000_000.0; lon[i] = b / 1_000_000.0
            }
            out.add(Way(raw, kind, lat, lon, name, ow))
        }
        if (p != end) throw IllegalStateException()
        return out
    }
}
