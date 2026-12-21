package tinkersnook.wisian

import kotlin.math.floor
import kotlin.math.hypot
import tinkersnook.wisian.engine.RoadKind
import org.mapsforge.core.model.Tile
import org.mapsforge.core.util.MercatorProjection
import org.mapsforge.map.reader.MapFile
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import kotlin.math.cos
import kotlin.math.min

/**
 * The name index of a very large map (a whole country), built and kept on disk so that no phone has to hold it in memory.
 *
 * Building is in stages, each saved as it goes:
 *  1. Scan: the map is read in bands of tile rows; the road and place names of each band are appended to two spool files,
 *     and a small state file records how far the scan has got. After a crash, a close or a flat battery the scan carries on
 *     from the last finished band.
 *  2. Link: the spools are read in order (never all at once) and each road is given its nearest town; the roads are written to
 *     a record file, and every word of a road's name and town is noted in one of a few bucket files.
 *  3. Words: each bucket is sorted on its own, into the list of records that have a word starting with the same three letters.
 *
 * Places (towns, stations and the like) are few and go in the ordinary index file, read into memory. Roads stay on disk;
 * [Roads] looks up the records for one word and tests them, so a search reads only a small part of the files.
 */
object BigIndex {
    private const val ROWS_PER_BAND = 8
    private const val BUCKETS = 64
    private const val STATE_MAGIC = 0x57494231
    private const val OK_MAGIC = 0x57494232
    private const val PREFIX = 3
    private const val CAP = 20_000      // the most records one search reads closely: the nearest to the person

    private val TOWN_KINDS = setOf("city", "town", "village", "hamlet", "suburb")
    private val PLACE_KINDS = setOf("city", "town", "village", "hamlet", "suburb", "neighbourhood", "quarter", "locality")
    private val POI_VALUES = mapOf(
        "railway" to setOf("station", "halt"),
        "aeroway" to setOf("aerodrome"),
        "amenity" to setOf("hospital", "university", "college"),
        "tourism" to setOf("attraction", "museum", "zoo", "theme_park"),
    )

    private fun f(map: File, suffix: String) = File(map.path + suffix)

    /** True when the whole index of [map] (places and roads) is built for its current version. */
    fun ready(map: File): Boolean = runCatching {
        if (!PlaceIndex.isCurrent(map)) return@runCatching false
        if (!listOf(".roads", ".roads.post", ".roads.dir", ".roads.towns").all { f(map, it).isFile }) return@runCatching false
        DataInputStream(f(map, ".roads.ok").inputStream().buffered()).use { it.readInt() == OK_MAGIC && it.readLong() == map.length() && it.readLong() == map.lastModified() }
    }.getOrDefault(false)

    /** Progress of an unfinished build, 0 to 1, for showing at once on opening (0 when there is none). */
    fun savedProgress(map: File): Float = runCatching {
        DataInputStream(f(map, ".scan.state").inputStream().buffered()).use { i ->
            if (i.readInt() == STATE_MAGIC && i.readLong() == map.length() && i.readLong() == map.lastModified()) {
                val band = i.readInt(); val bands = i.readInt(); if (bands > 0) 0.8f * band / bands else 0f
            } else 0f
        }
    }.getOrDefault(0f)

    private fun poiWanted(tags: List<org.mapsforge.core.model.Tag>) = tags.any { POI_VALUES[it.key]?.contains(it.value) == true }

    private fun writeState(file: File, map: File, band: Int, bands: Int, roadsLen: Long, placesLen: Long) {
        val tmp = File(file.path + ".tmp")
        DataOutputStream(tmp.outputStream().buffered()).use {
            it.writeInt(STATE_MAGIC); it.writeLong(map.length()); it.writeLong(map.lastModified())
            it.writeInt(band); it.writeInt(bands); it.writeLong(roadsLen); it.writeLong(placesLen)
        }
        tmp.renameTo(file)
    }

    private fun truncate(file: File, length: Long) {
        if (!file.isFile) return
        if (file.length() > length) RandomAccessFile(file, "rw").use { it.setLength(length) }
        else if (file.length() < length) file.delete()    // shorter than the state says: the spool is damaged, start it again
    }

    /**
     * Builds (or carries on building) the index of [map]. Returns the places for searching in memory, or null when [cancelled]
     * said stop. Throws IOException when the disk is full or cannot be written.
     */
    fun build(map: File, progress: (Float) -> Unit, cancelled: () -> Boolean): List<PlaceEntry>? {
        f(map, ".roads.ok").delete()
        if (!scan(map, progress, cancelled)) return null
        return link(map, progress, cancelled)
    }

    private fun scan(map: File, progress: (Float) -> Unit, cancelled: () -> Boolean): Boolean {
        val state = f(map, ".scan.state")
        val roadsSpool = f(map, ".scan.roads")
        val placesSpool = f(map, ".scan.places")
        var nextBand = 0
        var roadsLen = 0L
        var placesLen = 0L
        runCatching {
            DataInputStream(state.inputStream().buffered()).use { i ->
                if (i.readInt() == STATE_MAGIC && i.readLong() == map.length() && i.readLong() == map.lastModified()) {
                    nextBand = i.readInt(); i.readInt(); roadsLen = i.readLong(); placesLen = i.readLong()
                }
            }
        }
        if (nextBand == 0) { roadsSpool.delete(); placesSpool.delete(); roadsLen = 0; placesLen = 0 }
        truncate(roadsSpool, roadsLen); truncate(placesSpool, placesLen)
        if (!roadsSpool.isFile || !placesSpool.isFile) {
            // A spool that went missing cannot be carried on: start the scan again.
            if (nextBand != 0) { roadsSpool.delete(); placesSpool.delete(); nextBand = 0 }
        }
        val store = MapFile(map)
        try {
            val box = store.boundingBox()
            val maxTile = Tile.getMaxTileNumber(PlaceIndex.ZOOM)
            val x0 = MercatorProjection.longitudeToTileX(box.minLongitude, PlaceIndex.ZOOM).coerceIn(0, maxTile)
            val x1 = MercatorProjection.longitudeToTileX(box.maxLongitude, PlaceIndex.ZOOM).coerceIn(0, maxTile)
            val y0 = MercatorProjection.latitudeToTileY(box.maxLatitude, PlaceIndex.ZOOM).coerceIn(0, maxTile)
            val y1 = MercatorProjection.latitudeToTileY(box.minLatitude, PlaceIndex.ZOOM).coerceIn(0, maxTile)
            val bands = (y1 - y0) / ROWS_PER_BAND + 1
            if (nextBand >= bands) return true
            val roadsFile = FileOutputStream(roadsSpool, true)
            val placesFile = FileOutputStream(placesSpool, true)
            val roadsOut = DataOutputStream(BufferedOutputStream(roadsFile, 1 shl 16))
            val placesOut = DataOutputStream(BufferedOutputStream(placesFile, 1 shl 16))
            try {
                for (band in nextBand until bands) {
                    if (cancelled()) return false
                    progress(0.8f * band / bands)
                    val seenRoad = HashSet<String>()
                    val seenPlace = HashSet<String>()
                    val yStart = y0 + band * ROWS_PER_BAND
                    val yEnd = min(y1, yStart + ROWS_PER_BAND - 1)
                    for (y in yStart..yEnd) for (x in x0..x1) {
                        if (cancelled()) return false
                        val tile = Tile(x, y, PlaceIndex.ZOOM, PlaceIndex.TILE_SIZE)
                        if (!store.supportsTile(tile)) continue
                        val result = store.readNamedItems(tile) ?: continue
                        for (poi in result.pois) {
                            val name = PlaceIndex.name(poi.tags) ?: continue
                            val place = poi.tags.firstOrNull { it.key == "place" }?.value
                            val isPlace = place != null && place in PLACE_KINDS
                            if (!isPlace && !poiWanted(poi.tags)) continue
                            val la = poi.position.latitude; val lo = poi.position.longitude
                            if (!seenPlace.add(name + "|" + (la * 200).toInt() + "|" + (lo * 200).toInt())) continue
                            placesOut.writeInt((la * 1e6).toInt()); placesOut.writeInt((lo * 1e6).toInt()); placesOut.writeUTF(name)
                            placesOut.writeByte(if (place != null && place in TOWN_KINDS) 1 else 0)
                        }
                        for (way in result.ways) {
                            val name = PlaceIndex.name(way.tags) ?: continue
                            val highway = way.tags.firstOrNull { it.key == "highway" }?.value ?: continue
                            if (RoadKind.fromHighway(highway) == null) continue
                            val line = way.latLongs.firstOrNull() ?: continue
                            if (line.isEmpty()) continue
                            val at = way.labelPosition ?: line[line.size / 2]
                            if (!seenRoad.add(name + "|" + (at.latitude * 200).toInt() + "|" + (at.longitude * 200).toInt())) continue
                            roadsOut.writeInt((at.latitude * 1e6).toInt()); roadsOut.writeInt((at.longitude * 1e6).toInt()); roadsOut.writeUTF(name)
                        }
                    }
                    // The band is finished: make it safe on disk, then record that it is.
                    roadsOut.flush(); placesOut.flush()
                    roadsFile.fd.sync(); placesFile.fd.sync()
                    writeState(state, map, band + 1, bands, roadsSpool.length(), placesSpool.length())
                }
            } finally {
                runCatching { roadsOut.close() }
                runCatching { placesOut.close() }
            }
            return true
        } finally {
            store.close()
        }
    }

    private class Spooled(val name: String, val lat: Int, val lon: Int, val town: Boolean)

    private fun codeOf(word: String): Int = (word[0].code * 31 + word[1].code) * 31 + word[2].code

    private fun words(key: String): List<String> = key.trim().split(' ').filter { it.length >= PREFIX }

    private fun link(map: File, progress: (Float) -> Unit, cancelled: () -> Boolean): List<PlaceEntry>? {
        // The places are few: read them, with the towns that give a road its locality.
        val spooled = ArrayList<Spooled>()
        val seen = HashSet<String>()
        runCatching {
            DataInputStream(BufferedInputStream(FileInputStream(f(map, ".scan.places")), 1 shl 16)).use { input ->
                while (true) {
                    val la = input.readInt(); val lo = input.readInt(); val name = input.readUTF(); val town = input.readByte().toInt() == 1
                    if (seen.add(name + "|" + (la / 1e6 * 200).toInt() + "|" + (lo / 1e6 * 200).toInt())) spooled.add(Spooled(name, la, lo, town))
                }
            }
        }.onFailure { if (it !is EOFException) throw it }
        val towns = spooled.filter { it.town }
        val tName = Array(towns.size) { towns[it].name }
        val tKey = Array(towns.size) { PlaceIndex.keyOf(towns[it].name) }
        val tLat = DoubleArray(towns.size) { towns[it].lat / 1e6 }
        val tLon = DoubleArray(towns.size) { towns[it].lon / 1e6 }
        fun cell(lat: Double, lon: Double) = (floor(lat * 10).toLong() shl 32) xor (floor(lon * 10).toLong() and 0xFFFFFFFFL)
        val grid = HashMap<Long, ArrayList<Int>>()
        for (i in towns.indices) grid.getOrPut(cell(tLat[i], tLon[i])) { ArrayList() }.add(i)
        fun nearestTown(lat: Double, lon: Double, skip: String?): Int {
            var best = -1
            var bestD = PlaceIndex.LOCALITY_REACH_M
            val cl = cos(Math.toRadians(lat))
            val ci = floor(lat * 10).toLong(); val cj = floor(lon * 10).toLong()
            for (di in -1L..1L) for (dj in -1L..1L) {
                val list = grid[((ci + di) shl 32) xor ((cj + dj) and 0xFFFFFFFFL)] ?: continue
                for (t in list) {
                    if (tName[t] == skip) continue
                    val d = hypot((tLat[t] - lat) * 111_320.0, (tLon[t] - lon) * 111_320.0 * cl)
                    if (d < bestD) { bestD = d; best = t }
                }
            }
            return best
        }
        val places = ArrayList<PlaceEntry>(spooled.size)
        for (p in spooled) {
            val t = nearestTown(p.lat / 1e6, p.lon / 1e6, p.name)
            places.add(PlaceEntry(p.name, false, p.lat / 1e6, p.lon / 1e6, if (t >= 0) tName[t] else ""))
        }
        if (cancelled()) return null

        // The roads, one after another from the spool.
        val recTmp = f(map, ".roads.tmp")
        val bucketFiles = Array(BUCKETS) { f(map, ".scan.b$it") }
        val buckets = Array(BUCKETS) { DataOutputStream(BufferedOutputStream(FileOutputStream(bucketFiles[it]), 1 shl 13)) }
        val roadsSpool = f(map, ".scan.roads")
        val total = roadsSpool.length().coerceAtLeast(1L)
        try {
            DataOutputStream(BufferedOutputStream(FileOutputStream(recTmp), 1 shl 16)).use { rec ->
                val fis = FileInputStream(roadsSpool)
                DataInputStream(BufferedInputStream(fis, 1 shl 16)).use { input ->
                    var offset = 0L
                    var n = 0
                    val codes = HashSet<Int>()
                    try {
                        while (offset < Int.MAX_VALUE - 1_000_000L) {
                            val la = input.readInt(); val lo = input.readInt(); val name = input.readUTF()
                            if (++n % 8192 == 0) {
                                if (cancelled()) return null
                                progress(0.8f + 0.15f * (fis.channel.position().toFloat() / total))
                            }
                            val town = nearestTown(la / 1e6, lo / 1e6, name)
                            val nb = name.take(100).toByteArray(Charsets.UTF_8)
                            rec.writeInt(la); rec.writeInt(lo); rec.writeInt(town); rec.writeShort(nb.size); rec.write(nb)
                            val start = offset.toInt()
                            offset += 12 + 2 + nb.size
                            codes.clear()
                            for (w in words(PlaceIndex.keyOf(name))) codes.add(codeOf(w))
                            if (town >= 0) for (w in words(tKey[town])) codes.add(codeOf(w))
                            for (c in codes) buckets[c % BUCKETS].writeLong((c.toLong() shl 32) or start.toLong())
                        }
                    } catch (_: EOFException) {
                    }
                }
            }
        } finally {
            for (b in buckets) runCatching { b.close() }
        }

        // Each bucket on its own: the offsets of the records for each three-letter start, in order.
        val postTmp = f(map, ".roads.post.tmp")
        val dirCodes = ArrayList<Int>()
        val dirStarts = ArrayList<Int>()
        val dirCounts = ArrayList<Int>()
        var postPos = 0
        DataOutputStream(BufferedOutputStream(FileOutputStream(postTmp), 1 shl 16)).use { post ->
            for (b in 0 until BUCKETS) {
                if (cancelled()) return null
                progress(0.95f + 0.05f * b / BUCKETS)
                val pairs = (bucketFiles[b].length() / 8).toInt()
                if (pairs == 0) continue
                val all = LongArray(pairs)
                DataInputStream(BufferedInputStream(FileInputStream(bucketFiles[b]), 1 shl 16)).use { input -> for (i in 0 until pairs) all[i] = input.readLong() }
                all.sort()
                var i = 0
                while (i < pairs) {
                    val code = (all[i] ushr 32).toInt()
                    var j = i
                    var count = 0
                    var last = -1
                    while (j < pairs && (all[j] ushr 32).toInt() == code) {
                        val off = (all[j] and 0xFFFFFFFFL).toInt()
                        if (off != last) { post.writeInt(off); count++; last = off }
                        j++
                    }
                    dirCodes.add(code); dirStarts.add(postPos); dirCounts.add(count)
                    postPos += count
                    i = j
                }
            }
        }
        val order = dirCodes.indices.sortedBy { dirCodes[it] }
        val dirTmp = f(map, ".roads.dir.tmp")
        DataOutputStream(dirTmp.outputStream().buffered()).use { out ->
            out.writeInt(order.size)
            for (k in order) { out.writeInt(dirCodes[k]); out.writeInt(dirStarts[k]); out.writeInt(dirCounts[k]) }
        }
        val townsTmp = f(map, ".roads.towns.tmp")
        DataOutputStream(townsTmp.outputStream().buffered()).use { out ->
            out.writeInt(towns.size)
            for (i in towns.indices) { out.writeUTF(tName[i]); out.writeUTF(tKey[i]) }
        }
        PlaceIndex.save(map, places)
        for ((tmp, name) in listOf(recTmp to ".roads", postTmp to ".roads.post", dirTmp to ".roads.dir", townsTmp to ".roads.towns")) {
            f(map, name).delete()
            if (!tmp.renameTo(f(map, name))) throw java.io.IOException("could not save the search index")
        }
        DataOutputStream(f(map, ".roads.ok").outputStream().buffered()).use { it.writeInt(OK_MAGIC); it.writeLong(map.length()); it.writeLong(map.lastModified()) }
        // The work files are no longer needed.
        for (b in bucketFiles) b.delete()
        f(map, ".scan.roads").delete(); f(map, ".scan.places").delete(); f(map, ".scan.state").delete()
        progress(1f)
        return places
    }

    /** Removes the index files of [map] (when the map is deleted or replaced). */
    fun delete(map: File) {
        for (s in listOf(".roads", ".roads.post", ".roads.dir", ".roads.towns", ".roads.ok", ".roads.tmp", ".roads.post.tmp", ".roads.dir.tmp", ".roads.towns.tmp", ".scan.state", ".scan.roads", ".scan.places")) f(map, s).delete()
        for (b in 0 until BUCKETS) f(map, ".scan.b$b").delete()
    }

    /** Opens the finished road index of [map] for searching, or null if it is not there or cannot be read. */
    fun open(map: File): Roads? = runCatching {
        if (!ready(map)) return@runCatching null
        fun mapped(file: File): MappedByteBuffer = RandomAccessFile(file, "r").use { it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.length()) }
        val rec = mapped(f(map, ".roads"))
        val post = mapped(f(map, ".roads.post"))
        val (codes, starts, counts) = DataInputStream(f(map, ".roads.dir").inputStream().buffered()).use { input ->
            val n = input.readInt()
            val c = IntArray(n); val s = IntArray(n); val k = IntArray(n)
            for (i in 0 until n) { c[i] = input.readInt(); s[i] = input.readInt(); k[i] = input.readInt() }
            Triple(c, s, k)
        }
        val names = DataInputStream(f(map, ".roads.towns").inputStream().buffered()).use { input ->
            val n = input.readInt()
            val a = ArrayList<String>(n); val b = ArrayList<String>(n)
            for (i in 0 until n) { a.add(input.readUTF()); b.add(input.readUTF()) }
            Pair(a.toTypedArray(), b.toTypedArray())
        }
        Roads(rec, post, codes, starts, counts, names.first, names.second)
    }.getOrNull()

    /** The roads of a finished index, read from the files only as a search needs them. */
    class Roads internal constructor(
        private val rec: MappedByteBuffer,
        private val post: MappedByteBuffer,
        private val codes: IntArray,
        private val starts: IntArray,
        private val counts: IntArray,
        private val townNames: Array<String>,
        private val townKeys: Array<String>,
    ) {
        /** Roads whose name or town has every word of [query] starting a word, nearest to ([lat], [lon]) first. */
        fun search(query: String, lat: Double, lon: Double, limit: Int = 8): List<PlaceHit> {
            // The rarest word of three letters or more says which records to test; a shorter word cannot be looked up.
            var best = -1
            var bestCount = Int.MAX_VALUE
            for (w in PlaceIndex.queryWords(query)) {
                val t = w.trim()
                if (t.length < PREFIX) continue
                val k = java.util.Arrays.binarySearch(codes, codeOf(t))
                if (k < 0) return emptyList()
                if (counts[k] < bestCount) { best = k; bestCount = counts[k] }
            }
            if (best < 0) return emptyList()
            val n = counts[best]
            val s = starts[best]
            val offsets = IntArray(n) { post.getInt((s + it) * 4) }
            val chosen = if (n <= CAP) offsets else {
                // Too many to test closely: those nearest the person.
                val cl = cos(Math.toRadians(lat))
                val keys = LongArray(n) { i ->
                    val la = rec.getInt(offsets[i]) / 1e6 - lat
                    val lo = (rec.getInt(offsets[i] + 4) / 1e6 - lon) * cl
                    (java.lang.Float.floatToIntBits((la * la + lo * lo).toFloat()).toLong() shl 32) or i.toLong()
                }
                keys.sort()
                IntArray(CAP) { offsets[(keys[it] and 0xFFFFFFFFL).toInt()] }
            }
            val list = ArrayList<PlaceEntry>(chosen.size)
            for (off in chosen) {
                val la = rec.getInt(off) / 1e6
                val lo = rec.getInt(off + 4) / 1e6
                val town = rec.getInt(off + 8)
                val len = rec.getShort(off + 12).toInt() and 0xFFFF
                val bytes = ByteArray(len) { rec.get(off + 14 + it) }
                val name = String(bytes, Charsets.UTF_8)
                if (town in townNames.indices) list.add(PlaceEntry(name, true, la, lo, townNames[town], PlaceIndex.keyOf(name), townKeys[town]))
                else list.add(PlaceEntry(name, true, la, lo, ""))
            }
            return PlaceIndex.search(list, query, lat, lon, limit)
        }
    }
}
