package tinkersnook.wisian

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import org.mapsforge.core.util.LatLongUtils
import org.mapsforge.core.util.MercatorProjection
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile

/** Random access to a Mapsforge .map file, on this phone or on a server that accepts range requests. */
interface RangeSource : Closeable {
    val length: Long

    override fun close() {}

    /** Reads exactly [len] bytes starting at [pos]. */
    fun read(pos: Long, len: Int): ByteArray

    /** Copies [len] bytes starting at [pos] to [out], stopping early if [cancelled] says so. */
    fun copyTo(pos: Long, len: Long, out: OutputStream, cancelled: () -> Boolean) {
        var done = 0L
        while (done < len && !cancelled()) {
            val n = minOf(CHUNK.toLong(), len - done).toInt()
            out.write(read(pos + done, n))
            done += n
        }
    }

    companion object {
        const val CHUNK = 512 * 1024
    }
}

class FileRangeSource(file: File) : RangeSource, Closeable {
    private val raf = RandomAccessFile(file, "r")
    override val length: Long = raf.length()

    override fun read(pos: Long, len: Int): ByteArray {
        val b = ByteArray(len)
        synchronized(raf) {
            raf.seek(pos)
            raf.readFully(b)
        }
        return b
    }

    override fun close() = raf.close()
}

/** A rectangle in degrees. */
class Area(val minLat: Double, val minLon: Double, val maxLat: Double, val maxLon: Double)

/** A strip [halfWidthM] metres either side of a line (a route as points, or a straight line between two places): the part of a map a journey needs. */
class Corridor(private val lats: DoubleArray, private val lons: DoubleArray, val halfWidthM: Double) {
    constructor(aLat: Double, aLon: Double, bLat: Double, bLon: Double, halfWidthM: Double) :
        this(doubleArrayOf(aLat, bLat), doubleArrayOf(aLon, bLon), halfWidthM)

    private val k0 = 111_320.0 * cos(Math.toRadians(lats.average()))

    /** The rectangle that holds the strip. */
    fun area(): Area {
        val dLat = halfWidthM / 111_320.0
        val dLon = halfWidthM / (111_320.0 * cos(Math.toRadians(lats.maxOf { abs(it) })))
        return Area(lats.min() - dLat, lons.min() - dLon, lats.max() + dLat, lons.max() + dLon)
    }

    /** True when a square tile of side [sideM] metres centred on the point reaches into the strip. */
    fun reaches(lat: Double, lon: Double, sideM: Double): Boolean {
        val px = (lon - lons[0]) * k0; val py = (lat - lats[0]) * 111_320.0
        val limit = halfWidthM + 0.7072 * sideM
        var best = Double.MAX_VALUE
        for (i in 0 until maxOf(1, lats.size - 1)) {
            val ax = (lons[i] - lons[0]) * k0; val ay = (lats[i] - lats[0]) * 111_320.0
            val j = minOf(i + 1, lats.size - 1)
            val bx = (lons[j] - lons[0]) * k0 - ax; val by = (lats[j] - lats[0]) * 111_320.0 - ay
            val len2 = bx * bx + by * by
            val t = if (len2 == 0.0) 0.0 else (((px - ax) * bx + (py - ay) * by) / len2).coerceIn(0.0, 1.0)
            best = minOf(best, hypot(px - ax - t * bx, py - ay - t * by))
            if (best <= limit) return true
        }
        return best <= limit
    }

    companion object {
        /** A corridor along a route, thinned to a point about every 1.5 km so tiles are tested quickly. */
        fun along(lat: DoubleArray, lon: DoubleArray, halfWidthM: Double): Corridor {
            val la = ArrayList<Double>(); val lo = ArrayList<Double>()
            for (i in lat.indices) {
                if (la.isEmpty() || i == lat.lastIndex || hypot((lat[i] - la.last()) * 111_320.0, (lon[i] - lo.last()) * 111_320.0 * cos(Math.toRadians(lat[i]))) >= 1500.0) { la.add(lat[i]); lo.add(lon[i]) }
            }
            return Corridor(la.toDoubleArray(), lo.toDoubleArray(), halfWidthM)
        }
    }
}

/** One zoom range of a map file: its tiles are stored at [base] zoom in [start, start + size). */
class MapInterval(val base: Int, val minZoom: Int, val maxZoom: Int, val start: Long, val size: Long)

/** The parts of a map file header that cutting needs, with the raw bytes so the rest can be copied unchanged. */
class MapHeaderInfo(
    val raw: ByteArray,
    val debug: Boolean,
    val minLatE6: Int,
    val minLonE6: Int,
    val maxLatE6: Int,
    val maxLonE6: Int,
    val startPositionAt: Int,
    val countAt: Int,
    val intervals: List<MapInterval>,
)

/** The tiles of one zoom range that a cut keeps, and where they go in the new file. */
class SubPlan(
    val interval: MapInterval,
    val signature: ByteArray,
    val index: ByteArray,
    val rowStart: LongArray,
    val rowEnd: LongArray,
    val size: Long,
)

/** What a cut will do and exactly how big the new file will be. */
class ClipPlan(
    val header: MapHeaderInfo,
    val area: Area,
    val subs: List<SubPlan>,
    val headerBytes: Int,
    val totalBytes: Long,
    val tiles: Long,
)

/**
 * Cuts a smaller map out of a Mapsforge map file by copying whole tile blocks. A tile block holds its own data with
 * coordinates relative to the tile, so it can be moved as it is; only the header and each tile index are rewritten.
 * The size is known exactly from the index before anything is copied.
 */
object MapClip {
    private const val MAGIC = "mapsforge binary OSM"
    private const val OFFSET_MASK = 0x7FFFFFFFFFL
    private const val WATER = 0x8000000000L
    private const val INTERVAL_BYTES = 19
    private const val INDEX_SIGNATURE = 16

    private fun i16(b: ByteArray, p: Int) = ((b[p].toInt() and 0xFF) shl 8) or (b[p + 1].toInt() and 0xFF)
    private fun i32(b: ByteArray, p: Int) = (i16(b, p) shl 16) or i16(b, p + 2)
    private fun i64(b: ByteArray, p: Int) = (i32(b, p).toLong() shl 32) or (i32(b, p + 4).toLong() and 0xFFFFFFFFL)
    private fun put32(b: ByteArray, p: Int, v: Int) { for (i in 0 until 4) b[p + i] = (v ushr (24 - 8 * i)).toByte() }
    private fun put64(b: ByteArray, p: Int, v: Long) { for (i in 0 until 8) b[p + i] = (v ushr (56 - 8 * i)).toByte() }
    private fun i40(b: ByteArray, p: Int): Long {
        var v = 0L
        for (i in 0 until 5) v = (v shl 8) or (b[p + i].toLong() and 0xFF)
        return v
    }
    private fun put40(b: ByteArray, p: Int, v: Long) { for (i in 0 until 5) b[p + i] = (v ushr (32 - 8 * i)).toByte() }

    fun readHeader(src: RangeSource): MapHeaderInfo {
        val head = src.read(0, 24)
        if (String(head, 0, MAGIC.length, Charsets.ISO_8859_1) != MAGIC) throw IOException("not a Mapsforge map file")
        val remaining = i32(head, 20)
        if (remaining !in 70..1_000_000) throw IOException("damaged map header")
        val raw = head + src.read(24, remaining)
        val version = i32(raw, 24)
        if (version !in 3..5) throw IOException("map file version $version is not supported")
        if (i64(raw, 28) != src.length) throw IOException("the map file is incomplete")
        val minLat = i32(raw, 44)
        val minLon = i32(raw, 48)
        val maxLat = i32(raw, 52)
        val maxLon = i32(raw, 56)
        var p = 62                              // after the tile size
        fun vbe(): Int {
            var v = 0
            var shift = 0
            while (true) {
                val b = raw[p++].toInt() and 0xFF
                v = v or ((b and 0x7F) shl shift)
                if (b and 0x80 == 0) return v
                shift += 7
            }
        }
        fun skipString() { val n = vbe(); p += n }
        skipString()                            // projection name
        val flags = raw[p++].toInt() and 0xFF
        var startAt = -1
        if (flags and 0x40 != 0) { startAt = p; p += 8 }
        if (flags and 0x20 != 0) p += 1
        if (flags and 0x10 != 0) skipString()
        if (flags and 0x08 != 0) skipString()
        if (flags and 0x04 != 0) skipString()
        repeat(i16(raw, p).also { p += 2 }) { skipString() }    // POI tags
        repeat(i16(raw, p).also { p += 2 }) { skipString() }    // way tags
        val countAt = p
        val count = raw[p++].toInt() and 0xFF
        if (count < 1) throw IOException("map file has no zoom ranges")
        val list = ArrayList<MapInterval>()
        repeat(count) {
            list.add(MapInterval(raw[p].toInt(), raw[p + 1].toInt(), raw[p + 2].toInt(), i64(raw, p + 3), i64(raw, p + 11)))
            p += INTERVAL_BYTES
        }
        if (p != raw.size) throw IOException("unexpected map header layout")
        return MapHeaderInfo(raw, flags and 0x80 != 0, minLat, minLon, maxLat, maxLon, startAt, countAt, list)
    }

    private fun e6(v: Double) = (v * 1_000_000.0).roundToInt()

    /**
     * Works out what cutting [want] from [src] keeps. Only the header and the part of each tile index inside the area
     * are read. [keepBases] limits the zoom ranges kept (by base zoom); null keeps all. With a [corridor] (whose area is [want])
     * only the tiles reaching the strip keep their data; the others stay in the index as empty tiles.
     */
    fun plan(src: RangeSource, want: Area, keepBases: Set<Int>? = null, corridor: Corridor? = null): ClipPlan {
        val h = readHeader(src)
        val minLatE6 = maxOf(e6(want.minLat), h.minLatE6)
        val minLonE6 = maxOf(e6(want.minLon), h.minLonE6)
        val maxLatE6 = minOf(e6(want.maxLat), h.maxLatE6)
        val maxLonE6 = minOf(e6(want.maxLon), h.maxLonE6)
        if (minLatE6 >= maxLatE6 || minLonE6 >= maxLonE6) throw IOException("that area is outside the map")
        val nMinLat = LatLongUtils.microdegreesToDegrees(minLatE6)
        val nMinLon = LatLongUtils.microdegreesToDegrees(minLonE6)
        val nMaxLat = LatLongUtils.microdegreesToDegrees(maxLatE6)
        val nMaxLon = LatLongUtils.microdegreesToDegrees(maxLonE6)
        val oMinLat = LatLongUtils.microdegreesToDegrees(h.minLatE6)
        val oMinLon = LatLongUtils.microdegreesToDegrees(h.minLonE6)
        val oMaxLat = LatLongUtils.microdegreesToDegrees(h.maxLatE6)
        val oMaxLon = LatLongUtils.microdegreesToDegrees(h.maxLonE6)

        val kept = h.intervals.filter { keepBases == null || it.base in keepBases }
        if (kept.isEmpty()) throw IOException("no zoom range to keep")
        val headerBytes = h.countAt + 1 + kept.size * INTERVAL_BYTES
        var total = headerBytes.toLong()
        var tiles = 0L
        val subs = ArrayList<SubPlan>()
        for (iv in kept) {
            val z = iv.base.toByte()
            val oLeft = MercatorProjection.longitudeToTileX(oMinLon, z)
            val oRight = MercatorProjection.longitudeToTileX(oMaxLon, z)
            val oTop = MercatorProjection.latitudeToTileY(oMaxLat, z)
            val oBottom = MercatorProjection.latitudeToTileY(oMinLat, z)
            val oW = (oRight - oLeft + 1).toLong()
            val blocks = oW * (oBottom - oTop + 1)
            val left = MercatorProjection.longitudeToTileX(nMinLon, z)
            val right = MercatorProjection.longitudeToTileX(nMaxLon, z)
            val top = MercatorProjection.latitudeToTileY(nMaxLat, z)
            val bottom = MercatorProjection.latitudeToTileY(nMinLat, z)
            val w = right - left + 1
            val rows = bottom - top + 1
            if (w < 1 || rows < 1 || left < oLeft || top < oTop || right > oRight || bottom > oBottom) throw IOException("tile grid mismatch")
            val sigLen = if (h.debug) INDEX_SIGNATURE else 0
            val signature = if (h.debug) src.read(iv.start, INDEX_SIGNATURE) else ByteArray(0)
            val indexStart = iv.start + sigLen

            val firstPos = (top - oTop) * oW + (left - oLeft)
            val lastPos = (bottom - oTop) * oW + (right - oLeft)
            val endPos = minOf(lastPos + 1, blocks - 1)
            val count = (endPos - firstPos + 1).toInt()
            val chunk = readIndex(src, indexStart + firstPos * 5, count)
            fun entry(pos: Long) = i40(chunk, ((pos - firstPos) * 5).toInt())

            val n = w * rows
            val index = ByteArray(n * 5)
            val baseOff = sigLen.toLong() + n * 5L
            val segStart = ArrayList<Long>()
            val segEnd = ArrayList<Long>()
            val baseSideM = 40_075_016.0 / (1L shl iv.base)
            var cum = 0L
            for (r in 0 until rows) {
                val p0 = (top + r - oTop) * oW + (left - oLeft)
                val start = entry(p0) and OFFSET_MASK
                val end = if (p0 + w <= blocks - 1) entry(p0 + w) and OFFSET_MASK else iv.size
                if (end !in start..iv.size) throw IOException("the map index is damaged")
                val tileY = top + r
                val centreLat = (MercatorProjection.tileYToLatitude(tileY.toLong(), z) + MercatorProjection.tileYToLatitude(tileY + 1L, z)) / 2
                val sideM = baseSideM * cos(Math.toRadians(centreLat))
                var from = -1L
                var to = -1L
                for (c in 0 until w) {
                    val e = entry(p0 + c)
                    val o = e and OFFSET_MASK
                    val next = if (c + 1 < w) entry(p0 + c + 1) and OFFSET_MASK else end
                    if (o !in start..end || next !in o..end) throw IOException("the map index is damaged")
                    val centreLon = (MercatorProjection.tileXToLongitude((left + c).toLong(), z) + MercatorProjection.tileXToLongitude(left + c + 1L, z)) / 2
                    if (corridor == null || corridor.reaches(centreLat, centreLon, sideM)) {
                        put40(index, (r * w + c) * 5, (e and WATER) or (baseOff + cum))
                        cum += next - o
                        if (to == o) to = next else { if (from >= 0) { segStart.add(from); segEnd.add(to) }; from = o; to = next }
                    } else {
                        put40(index, (r * w + c) * 5, baseOff + cum)   // an empty tile: it has the same offset as the next one
                    }
                }
                if (from >= 0) { segStart.add(from); segEnd.add(to) }
            }
            val size = baseOff + cum
            subs.add(SubPlan(iv, signature, index, segStart.toLongArray(), segEnd.toLongArray(), size))
            total += size
            tiles += n
        }
        return ClipPlan(h, Area(nMinLat, nMinLon, nMaxLat, nMaxLon), subs, headerBytes, total, tiles)
    }

    private fun readIndex(src: RangeSource, pos: Long, entries: Int): ByteArray {
        val total = entries * 5
        val out = ByteArray(total)
        var done = 0
        while (done < total) {
            val n = minOf(4 * 1024 * 1024, total - done)
            System.arraycopy(src.read(pos + done, n), 0, out, done, n)
            done += n
        }
        return out
    }

    /** The new file's header: the old one with the new bounds, size, start view and zoom ranges. */
    private fun newHeader(plan: ClipPlan): ByteArray {
        val h = plan.header
        val raw = h.raw
        val out = ByteArray(plan.headerBytes)
        System.arraycopy(raw, 0, out, 0, h.countAt)
        put32(out, 20, plan.headerBytes - 24)
        put64(out, 28, plan.totalBytes)
        put32(out, 44, e6(plan.area.minLat))
        put32(out, 48, e6(plan.area.minLon))
        put32(out, 52, e6(plan.area.maxLat))
        put32(out, 56, e6(plan.area.maxLon))
        if (h.startPositionAt >= 0) {
            put32(out, h.startPositionAt, e6((plan.area.minLat + plan.area.maxLat) / 2))
            put32(out, h.startPositionAt + 4, e6((plan.area.minLon + plan.area.maxLon) / 2))
        }
        out[h.countAt] = plan.subs.size.toByte()
        var p = h.countAt + 1
        var start = plan.headerBytes.toLong()
        for (s in plan.subs) {
            out[p] = s.interval.base.toByte()
            out[p + 1] = s.interval.minZoom.toByte()
            out[p + 2] = s.interval.maxZoom.toByte()
            put64(out, p + 3, start)
            put64(out, p + 11, s.size)
            start += s.size
            p += INTERVAL_BYTES
        }
        return out
    }

    /** Writes the cut map to [out], reporting the bytes written so far. Returns false if [cancelled] stopped it. */
    fun write(plan: ClipPlan, src: RangeSource, out: OutputStream, progress: (Long) -> Unit, cancelled: () -> Boolean): Boolean {
        var written = 0L
        val counting = object : OutputStream() {
            override fun write(b: Int) { out.write(b); written++ }
            override fun write(b: ByteArray, off: Int, len: Int) {
                out.write(b, off, len)
                written += len
                progress(written)
            }
        }
        counting.write(newHeader(plan))
        for (s in plan.subs) {
            if (s.signature.isNotEmpty()) counting.write(s.signature)
            counting.write(s.index)
            for (r in s.rowStart.indices) {
                if (cancelled()) return false
                src.copyTo(s.interval.start + s.rowStart[r], s.rowEnd[r] - s.rowStart[r], counting, cancelled)
            }
        }
        return !cancelled() && written == plan.totalBytes
    }
}
