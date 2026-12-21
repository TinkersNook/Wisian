package tinkersnook.wisian

import android.content.Context
import java.lang.ref.SoftReference
import java.nio.ByteBuffer

/**
 * Mast positions shipped with the app (assets/mastdata_gb.bin, built by make_mastdata.py from OpenCelliD, CC BY-SA 4.0).
 * Records are fixed width and sorted by area and cell, so one mast is found by binary search without loading a database.
 */
object MastData {
    class Entry(val lat: Double, val lon: Double, val rangeM: Int, val samples: Int)

    private const val FILE = "mastdata_gb.bin"
    private const val HEADER = 11
    private const val RECORD = 20
    const val LTE = 1

    /** The mast's remembered position, or null if the file has none for that country, area and cell. */
    fun lookup(context: Context, mcc: Int, area: Int, cell: Long, radio: Int = LTE): Entry? = runCatching {
        find(shipped(context), mcc, area, cell, radio)
    }.getOrNull()

    /** The data file is read into exactly one array and kept only while memory is spare, so a lookup never makes two copies of it. */
    private var held: SoftReference<ByteArray>? = null

    @Synchronized
    private fun shipped(context: Context): ByteArray {
        held?.get()?.let { return it }
        val bytes = context.assets.open(FILE).use { input ->
            val size = input.available()
            val out = ByteArray(size)
            var at = 0
            while (at < size) {
                val n = input.read(out, at, size - at)
                if (n < 0) break
                at += n
            }
            if (at == size) out else out.copyOf(at)
        }
        held = SoftReference(bytes)
        return bytes
    }

    fun find(bytes: ByteArray, mcc: Int, area: Int, cell: Long, radio: Int): Entry? {
        if (bytes.size < HEADER || bytes[0] != 'M'.code.toByte() || bytes[1] != 'A'.code.toByte()) return null
        val buf = ByteBuffer.wrap(bytes)
        if (buf.get(4).toInt() != 1 || (buf.getShort(5).toInt() and 0xFFFF) != mcc) return null
        val count = buf.getInt(7)
        val want = (area.toLong() shl 36) or cell
        var lo = 0
        var hi = count
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (buf.getLong(HEADER + mid * RECORD) < want) lo = mid + 1 else hi = mid
        }
        var i = lo
        while (i < count && buf.getLong(HEADER + i * RECORD) == want) {
            val at = HEADER + i * RECORD
            if (buf.get(at + 19).toInt() == radio) {
                return Entry(
                    buf.getInt(at + 8) / 1e5, buf.getInt(at + 12) / 1e5,
                    buf.getShort(at + 16).toInt() and 0xFFFF, buf.get(at + 18).toInt() and 0xFF,
                )
            }
            i++
        }
        return null
    }
}
