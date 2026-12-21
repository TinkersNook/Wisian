package tinkersnook.wisian

import java.io.File
import java.util.Locale
import java.util.zip.ZipFile
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sqrt

/** One 1°×1° elevation tile in metres. Row 0 is the north edge, column 0 the west edge; NaN marks missing data. */
class HgtGrid(val lat: Int, val lon: Int, val n: Int, val h: FloatArray) {
    /** Bilinear elevation at a position inside this tile, or null where data is missing. */
    fun elevation(la: Double, lo: Double): Float? {
        val y = (lat + 1 - la) * (n - 1)
        val x = (lo - lon) * (n - 1)
        val i = floor(y).toInt().coerceIn(0, n - 2)
        val j = floor(x).toInt().coerceIn(0, n - 2)
        val fy = (y - i).toFloat().coerceIn(0f, 1f)
        val fx = (x - j).toFloat().coerceIn(0f, 1f)
        val a = h[i * n + j]; val b = h[i * n + j + 1]; val c = h[(i + 1) * n + j]; val d = h[(i + 1) * n + j + 1]
        val v = a * (1 - fx) * (1 - fy) + b * fx * (1 - fy) + c * (1 - fx) * fy + d * fx * fy
        return if (v.isNaN()) null else v
    }
}

/** Reads and caches SRTM .hgt tiles (plain or zipped) from the app's elevation folder. */
object Dem {
    private const val VOID = -32768
    private const val CACHE_TILES = 4

    @Volatile var dir: File? = null
    private val cache = object : LinkedHashMap<String, HgtGrid?>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, HgtGrid?>?) = size > CACHE_TILES
    }

    fun tileName(lat: Int, lon: Int): String =
        bandName(lat) + (if (lon >= 0) "E" else "W") + String.format(Locale.US, "%03d", abs(lon))

    fun bandName(lat: Int): String = (if (lat >= 0) "N" else "S") + String.format(Locale.US, "%02d", abs(lat))

    fun clearCache() = synchronized(cache) { cache.clear() }

    /** The tile whose south-west corner is ([lat], [lon]) degrees, or null if it is not on the device. */
    fun grid(lat: Int, lon: Int): HgtGrid? {
        val name = tileName(lat, lon)
        synchronized(cache) {
            if (cache.containsKey(name)) return cache[name]
        }
        val g = load(name, lat, lon)
        synchronized(cache) { cache[name] = g }
        return g
    }

    fun elevation(lat: Double, lon: Double): Float? =
        grid(floor(lat).toInt(), floor(lon).toInt())?.elevation(lat, lon)

    private fun load(name: String, lat: Int, lon: Int): HgtGrid? {
        val d = dir ?: return null
        val bytes = runCatching {
            val raw = File(d, "$name.hgt")
            val zip = File(d, "$name.hgt.zip")
            when {
                raw.isFile -> raw.readBytes()
                zip.isFile -> ZipFile(zip).use { z ->
                    val e = z.entries().asSequence().firstOrNull { it.name.lowercase().endsWith(".hgt") } ?: return null
                    z.getInputStream(e).use { it.readBytes() }
                }
                else -> null
            }
        }.getOrNull() ?: return null
        return parse(bytes, lat, lon)
    }

    /** Decodes big-endian 16-bit samples of a square tile and lightly smooths them (the 90 m data is noisy). */
    fun parse(bytes: ByteArray, lat: Int, lon: Int): HgtGrid? {
        val n = sqrt((bytes.size / 2).toDouble()).toInt()
        if (n < 3 || n * n * 2 != bytes.size) return null
        val raw = FloatArray(n * n)
        for (k in raw.indices) {
            val v = ((bytes[2 * k].toInt() shl 8) or (bytes[2 * k + 1].toInt() and 0xFF)).toShort().toInt()
            raw[k] = if (v == VOID) Float.NaN else v.toFloat()
        }
        return HgtGrid(lat, lon, n, smooth(raw, n))
    }

    /** 3×3 mean that ignores missing samples. */
    fun smooth(src: FloatArray, n: Int): FloatArray {
        val out = FloatArray(n * n)
        for (i in 0 until n) for (j in 0 until n) {
            if (src[i * n + j].isNaN()) { out[i * n + j] = Float.NaN; continue }
            var sum = 0f
            var cnt = 0
            for (di in -1..1) for (dj in -1..1) {
                val a = i + di; val b = j + dj
                if (a < 0 || b < 0 || a >= n || b >= n) continue
                val v = src[a * n + b]
                if (!v.isNaN()) { sum += v; cnt++ }
            }
            out[i * n + j] = sum / cnt
        }
        return out
    }
}
