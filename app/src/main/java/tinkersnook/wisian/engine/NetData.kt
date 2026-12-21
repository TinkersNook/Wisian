package tinkersnook.wisian.engine

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Tuning of the station network: what a change costs and how track is followed between stations. */
internal object NetParams {
    const val CHANGE_COST_M = 40_000.0   // what a change of train costs in metres, so a route with fewer changes wins unless it is much longer
    const val WALK_FACTOR = 8.0          // a walk between stations counts this many times its length
    const val WALK_M = 700.0             // stations closer than this can be walked between
    const val LINE_REACH_M = 400.0       // furthest a named railway line may be from a station and still serve it
    const val TRACK_REACH_M = 150.0      // the same for track with no name
    const val PORTS = 8                  // most track points a station is joined to
    const val OTHER_LINE_EXTRA_M = 60.0  // a second line serves a station only if it is within this much further than the nearest line
    const val PORT_GAP_M = 30.0          // track points of one station closer than this count as one
    const val REVERSE_DOT = -0.5         // two directions whose product is below this are a turn back
    const val MAX_HOP_M = 60_000.0       // longest run of track between neighbouring stations
    const val AVOID_FACTOR = 4.0
    const val HEAD_M = 40.0              // track direction is taken over this far either side of a point
    const val SAMPLE_M = 40.0
    const val PORT_ZONE_M = 25.0         // track this close to where a station stands is the station, so a train cannot pass it on the next track
    const val CLOSED_M = 250.0           // track passing a closed station this close is not used either
    const val GAP_M = 1_200.0            // a gap this short between two ends of the same line is a tunnel the map left out
    const val STITCH_M = 4.0             // ways ending this close to another way are joined to it
    const val NAME_STITCH_M = 20.0       // the same for a way of the same line
    const val M_PER_DEG = 111_320.0

    /** A line name with any bracketed part dropped, so a branch of a line is the same line. */
    fun lineKey(name: String?): String {
        if (name == null) return ""
        val i = name.indexOf('(')
        return (if (i > 0) name.substring(0, i) else name).trim().lowercase()
    }
}

/**
 * The built railway: the stations and the links between neighbouring stations with the track of each (in millionths of
 * a degree). Links are stored from station to station; [pathStart] marks where each link's track points begin. Saved to
 * a file so a map's railway is read and built once.
 */
class NetData(
    val names: Array<String>, val lat: DoubleArray, val lon: DoubleArray, val hasTrack: BooleanArray,
    val hopFrom: IntArray, val hopTo: IntArray, val hopLen: DoubleArray, val hopLine: Array<String>, val hopWalk: BooleanArray,
    val hopDir: FloatArray, val pathStart: IntArray, val pathLat: IntArray, val pathLon: IntArray,
) {
    val hopCount: Int get() = hopFrom.size

    /** Writes the network to [file]; [stamp] identifies the map it was built from. */
    fun save(file: File, stamp: Long): Boolean = runCatching {
        val nameBytes = names.map { it.toByteArray(Charsets.UTF_8) }
        val lines = LinkedHashMap<String, Int>()
        for (l in hopLine) lines.getOrPut(l) { lines.size }
        val lineBytes = lines.keys.map { it.toByteArray(Charsets.UTF_8) }
        val h = hopCount; val s = names.size; val p = pathLat.size
        var size = 4 + 4 + 8 + 4 + 4 + 4 + 4
        for (b in nameBytes) size += 4 + b.size
        for (b in lineBytes) size += 4 + b.size
        size += s * 16 + s + h * (4 + 4 + 8 + 4 + 1 + 16 + 4) + 4 + p * 8
        val bb = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(MAGIC); bb.putInt(VERSION); bb.putLong(stamp); bb.putInt(s); bb.putInt(h); bb.putInt(p); bb.putInt(lines.size)
        for (b in nameBytes) { bb.putInt(b.size); bb.put(b) }
        for (b in lineBytes) { bb.putInt(b.size); bb.put(b) }
        for (i in 0 until s) { bb.putDouble(lat[i]); bb.putDouble(lon[i]) }
        for (i in 0 until s) bb.put(if (hasTrack[i]) 1 else 0)
        for (i in 0 until h) {
            bb.putInt(hopFrom[i]); bb.putInt(hopTo[i]); bb.putDouble(hopLen[i]); bb.putInt(lines[hopLine[i]]!!); bb.put(if (hopWalk[i]) 1 else 0)
            for (k in 0 until 4) bb.putFloat(hopDir[4 * i + k])
        }
        for (i in 0..h) bb.putInt(pathStart[i])
        bb.asIntBuffer().put(pathLat); bb.position(bb.position() + 4 * p)
        bb.asIntBuffer().put(pathLon); bb.position(bb.position() + 4 * p)
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.outputStream().use { it.write(bb.array(), 0, bb.position()) }
        file.delete()
        tmp.renameTo(file)
    }.getOrDefault(false)

    companion object {
        private const val MAGIC = 0x57534E32
        private const val VERSION = 3

        /** The network saved in [file] for the map with [stamp], or null when there is none, it is for another map or it cannot be read. */
        fun load(file: File, stamp: Long): NetData? = runCatching {
            if (!file.isFile) return@runCatching null
            val bb = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
            if (bb.getInt() != MAGIC || bb.getInt() != VERSION || bb.getLong() != stamp) return@runCatching null
            val s = bb.getInt(); val h = bb.getInt(); val p = bb.getInt(); val nl = bb.getInt()
            fun text(): String { val n = bb.getInt(); val b = ByteArray(n); bb.get(b); return String(b, Charsets.UTF_8) }
            val names = Array(s) { text() }
            val lines = Array(nl) { text() }
            val lat = DoubleArray(s); val lon = DoubleArray(s)
            for (i in 0 until s) { lat[i] = bb.getDouble(); lon[i] = bb.getDouble() }
            val has = BooleanArray(s) { bb.get().toInt() != 0 }
            val from = IntArray(h); val to = IntArray(h); val len = DoubleArray(h); val line = Array(h) { "" }; val walk = BooleanArray(h); val dir = FloatArray(4 * h)
            for (i in 0 until h) {
                from[i] = bb.getInt(); to[i] = bb.getInt(); len[i] = bb.getDouble(); line[i] = lines[bb.getInt()]; walk[i] = bb.get().toInt() != 0
                for (k in 0 until 4) dir[4 * i + k] = bb.getFloat()
            }
            val start = IntArray(h + 1) { bb.getInt() }
            val pLat = IntArray(p); bb.asIntBuffer().get(pLat); bb.position(bb.position() + 4 * p)
            val pLon = IntArray(p); bb.asIntBuffer().get(pLon); bb.position(bb.position() + 4 * p)
            NetData(names, lat, lon, has, from, to, len, line, walk, dir, start, pLat, pLon)
        }.getOrNull()
    }
}
