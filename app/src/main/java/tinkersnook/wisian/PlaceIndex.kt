package tinkersnook.wisian

import kotlin.math.abs
import kotlin.math.floor
import tinkersnook.wisian.engine.RoadKind
import org.mapsforge.core.model.Tag
import org.mapsforge.core.model.Tile
import org.mapsforge.core.util.MercatorProjection
import org.mapsforge.map.reader.MapFile
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.math.cos
import kotlin.math.hypot

/** One searchable name: a road or a place, with the nearest town or village for telling same-named roads apart. */
class PlaceEntry(
    val name: String, val isRoad: Boolean, val lat: Double, val lon: Double, val locality: String,
    /** The name and the locality in plain lower case with single spaces round every word, shared between entries, for word-start matching. */
    private val nameKey: String = PlaceIndex.keyOf(name),
    private val localityKey: String = PlaceIndex.keyOf(locality),
) {
    // The town is left off when the name already says it ("Birmingham New Street", not "Birmingham New Street, Birmingham").
    val title: String get() = if (locality.isEmpty() || says(name, locality)) name else "$name, $locality"

    private fun says(name: String, town: String): Boolean {
        // The town is already in the name ("Birmingham New Street"), the name is the town or part of it ("Bexhill" in "Bexhill-on-Sea"), or both start with the same word ("Brighton" and "Brighton and Hove").
        fun plain(x: String) = x.replace(Regex("\\(.*?\\)"), " ").lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()
        val n = plain(name); val t = plain(town)
        if (n.isEmpty() || t.isEmpty()) return false
        if (n.contains(t) || t.contains(n)) return true
        val nw = n.substringBefore(' '); val tw = t.substringBefore(' ')
        return nw == tw && nw.length >= 4
    }

    /** True when [word] (with a space in front) starts a word of the name or the locality. */
    fun matches(word: String): Boolean = nameKey.contains(word) || localityKey.contains(word)

    internal fun nameSearchText() = nameKey
    internal fun localitySearchText() = localityKey
}

/** A search result: the entry and its distance from the person in metres. */
class PlaceHit(val entry: PlaceEntry, val distM: Double)

/**
 * A list of the road and place names in an offline map, with their positions, built by reading the map once and kept
 * in a file beside it. Mapsforge maps have no name index of their own.
 */
object PlaceIndex {
    internal const val ZOOM: Byte = 14
    internal const val TILE_SIZE = 256
    private const val FORMAT = 2    // 1 (names stored per entry) is still read and then saved as 2
    internal const val LOCALITY_REACH_M = 6000.0

    /** A map this big (a whole country) is indexed by [BigIndex], on disk and in stages, not in memory. */
    private const val BIG_MAP_BYTES = 300L * 1024 * 1024
    fun isBig(map: File): Boolean = map.length() > BIG_MAP_BYTES

    internal val PLACE_KINDS = setOf("city", "town", "village", "hamlet", "suburb", "neighbourhood", "quarter", "locality", "isolated_dwelling")
    private val POI_KEYS = setOf("amenity", "shop", "tourism", "leisure", "historic", "railway", "natural", "office")

    /** The name of the nearest city, town or village (else the nearest smaller place) within [reachM] of a position, or null. Does file work. */
    fun townNear(map: File, lat: Double, lon: Double, reachM: Double): String? = runCatching {
        val dLat = reachM / 111_320.0
        val dLon = reachM / (111_320.0 * cos(Math.toRadians(lat)))
        val maxTile = Tile.getMaxTileNumber(ZOOM)
        val x0 = MercatorProjection.longitudeToTileX(lon - dLon, ZOOM).coerceIn(0, maxTile)
        val x1 = MercatorProjection.longitudeToTileX(lon + dLon, ZOOM).coerceIn(0, maxTile)
        val y0 = MercatorProjection.latitudeToTileY(lat + dLat, ZOOM).coerceIn(0, maxTile)
        val y1 = MercatorProjection.latitudeToTileY(lat - dLat, ZOOM).coerceIn(0, maxTile)
        val store = MapFile(map)
        try {
            val cl = cos(Math.toRadians(lat))
            var bestMain: Pair<Double, String>? = null
            var bestSmall: Pair<Double, String>? = null
            for (x in x0..x1) for (y in y0..y1) {
                val tile = Tile(x, y, ZOOM, TILE_SIZE)
                if (!store.supportsTile(tile)) continue
                val result = store.readNamedItems(tile) ?: continue
                for (poi in result.pois) {
                    val name = name(poi.tags) ?: continue
                    val place = poi.tags.firstOrNull { it.key == "place" }?.value ?: continue
                    if (place !in PLACE_KINDS) continue
                    val d = hypot((poi.position.latitude - lat) * 111_320.0, (poi.position.longitude - lon) * 111_320.0 * cl)
                    if (d > reachM) continue
                    if (place == "city" || place == "town" || place == "village") { if (bestMain == null || d < bestMain.first) bestMain = Pair(d, name) }
                    else if (bestSmall == null || d < bestSmall.first) bestSmall = Pair(d, name)
                }
            }
            (bestMain ?: bestSmall)?.second
        } finally {
            store.close()
        }
    }.getOrNull()

    /**
     * The named places that are not roads within [reachM] of a position, read straight from the map tiles round it
     * (no saved index needed). Does file work: call off the main thread.
     */
    fun placesNear(map: File, lat: Double, lon: Double, reachM: Double): List<PlaceEntry> = runCatching {
        val dLat = reachM / 111_320.0
        val dLon = reachM / (111_320.0 * cos(Math.toRadians(lat)))
        val maxTile = Tile.getMaxTileNumber(ZOOM)
        val x0 = MercatorProjection.longitudeToTileX(lon - dLon, ZOOM).coerceIn(0, maxTile)
        val x1 = MercatorProjection.longitudeToTileX(lon + dLon, ZOOM).coerceIn(0, maxTile)
        val y0 = MercatorProjection.latitudeToTileY(lat + dLat, ZOOM).coerceIn(0, maxTile)
        val y1 = MercatorProjection.latitudeToTileY(lat - dLat, ZOOM).coerceIn(0, maxTile)
        val store = MapFile(map)
        try {
            val cl = cos(Math.toRadians(lat))
            val out = ArrayList<PlaceEntry>()
            val seen = HashSet<String>()
            for (x in x0..x1) for (y in y0..y1) {
                val tile = Tile(x, y, ZOOM, TILE_SIZE)
                if (!store.supportsTile(tile)) continue
                val result = store.readNamedItems(tile) ?: continue
                for (poi in result.pois) {
                    val name = name(poi.tags) ?: continue
                    val place = poi.tags.firstOrNull { it.key == "place" }?.value
                    if (!(place != null && place in PLACE_KINDS) && poi.tags.none { it.key in POI_KEYS }) continue
                    val d = hypot((poi.position.latitude - lat) * 111_320.0, (poi.position.longitude - lon) * 111_320.0 * cl)
                    if (d > reachM || !seen.add(name + "|" + (poi.position.latitude * 200).toInt() + "|" + (poi.position.longitude * 200).toInt())) continue
                    out.add(PlaceEntry(name, false, poi.position.latitude, poi.position.longitude, ""))
                }
            }
            out
        } finally {
            store.close()
        }
    }.getOrDefault(emptyList())

    fun fileFor(map: File) = File(map.path + ".names")

    /** True when an index for the current version of [map] is saved. */
    fun isCurrent(map: File): Boolean = runCatching {
        DataInputStream(fileFor(map).inputStream().buffered()).use { it.readInt() in 1..FORMAT && it.readLong() == map.length() && it.readLong() == map.lastModified() }
    }.getOrDefault(false)

    /**
     * Reads [map] and saves its index. Returns the entries, or null if the map cannot be read or [cancelled] said stop.
     * [progress] gets the share of tiles read, 0 to 1.
     */
    fun build(map: File, progress: (Float) -> Unit, cancelled: () -> Boolean): List<PlaceEntry>? = runCatching {
        val store = MapFile(map)
        try {
            val box = store.boundingBox()
            val maxTile = Tile.getMaxTileNumber(ZOOM)
            val x0 = MercatorProjection.longitudeToTileX(box.minLongitude, ZOOM).coerceIn(0, maxTile)
            val x1 = MercatorProjection.longitudeToTileX(box.maxLongitude, ZOOM).coerceIn(0, maxTile)
            val y0 = MercatorProjection.latitudeToTileY(box.maxLatitude, ZOOM).coerceIn(0, maxTile)
            val y1 = MercatorProjection.latitudeToTileY(box.minLatitude, ZOOM).coerceIn(0, maxTile)
            val total = (x1 - x0 + 1).toLong() * (y1 - y0 + 1)
            val roads = HashMap<String, Triple<String, Double, Double>>()    // one entry per road name and 500 m square
            val places = ArrayList<PlaceEntry>()
            val towns = ArrayList<PlaceEntry>()
            val seenPlace = HashSet<String>()
            var done = 0L
            for (x in x0..x1) for (y in y0..y1) {
                if (cancelled()) return@runCatching null
                done++
                if (done % 32L == 0L) progress(done.toFloat() / total * 0.9f)
                val tile = Tile(x, y, ZOOM, TILE_SIZE)
                if (!store.supportsTile(tile)) continue
                val result = store.readNamedItems(tile) ?: continue
                for (poi in result.pois) {
                    val name = name(poi.tags) ?: continue
                    val place = poi.tags.firstOrNull { it.key == "place" }?.value
                    val isTown = place != null && place in PLACE_KINDS
                    if (!isTown && poi.tags.none { it.key in POI_KEYS }) continue
                    val key = name + "|" + (poi.position.latitude * 200).toInt() + "|" + (poi.position.longitude * 200).toInt()
                    if (!seenPlace.add(key)) continue
                    val entry = PlaceEntry(name, false, poi.position.latitude, poi.position.longitude, "")
                    places.add(entry)
                    if (isTown) towns.add(entry)
                }
                for (way in result.ways) {
                    val name = name(way.tags) ?: continue
                    val highway = way.tags.firstOrNull { it.key == "highway" }?.value ?: continue
                    if (RoadKind.fromHighway(highway) == null) continue
                    val line = way.latLongs.firstOrNull() ?: continue
                    if (line.isEmpty()) continue
                    val mid = way.labelPosition ?: line[line.size / 2]
                    roads.putIfAbsent(name + "|" + (mid.latitude * 200).toInt() + "|" + (mid.longitude * 200).toInt(), Triple(name, mid.latitude, mid.longitude))
                }
            }
            // Each road gets the nearest town or village, found through a grid of the towns.
            val grid = HashMap<Long, MutableList<PlaceEntry>>()
            fun cell(lat: Double, lon: Double) = (floor(lat * 10).toLong() shl 32) xor (floor(lon * 10).toLong() and 0xFFFFFFFFL)
            for (t in towns) grid.getOrPut(cell(t.lat, t.lon)) { ArrayList() }.add(t)
            val entries = ArrayList<PlaceEntry>(roads.size + places.size)
            var linked = 0
            val toLink = (roads.size + places.size).coerceAtLeast(1)
            for ((name, la, lo) in roads.values) {
                if (++linked % 4096 == 0) { if (cancelled()) return@runCatching null; progress(0.9f + 0.099f * linked / toLink) }
                var best: PlaceEntry? = null
                var bestD = LOCALITY_REACH_M
                val cl = cos(Math.toRadians(la))
                val ci = floor(la * 10).toLong()
                val cj = floor(lo * 10).toLong()
                for (di in -1L..1L) for (dj in -1L..1L) {
                    val list = grid[((ci + di) shl 32) xor ((cj + dj) and 0xFFFFFFFFL)] ?: continue
                    for (t in list) {
                        val d = hypot((t.lat - la) * 111_320.0, (t.lon - lo) * 111_320.0 * cl)
                        if (d < bestD) { bestD = d; best = t }
                    }
                }
                entries.add(PlaceEntry(name, true, la, lo, best?.name ?: ""))
            }
            for (p in places) {
                if (++linked % 4096 == 0) { if (cancelled()) return@runCatching null; progress(0.9f + 0.099f * linked / toLink) }
                var best = ""
                var bestD = LOCALITY_REACH_M
                val cl = cos(Math.toRadians(p.lat))
                val ci = floor(p.lat * 10).toLong()
                val cj = floor(p.lon * 10).toLong()
                for (di in -1L..1L) for (dj in -1L..1L) {
                    val list = grid[((ci + di) shl 32) xor ((cj + dj) and 0xFFFFFFFFL)] ?: continue
                    for (t in list) {
                        val d = hypot((t.lat - p.lat) * 111_320.0, (t.lon - p.lon) * 111_320.0 * cl)
                        if (d < bestD && t.name != p.name) { bestD = d; best = t.name }
                    }
                }
                entries.add(PlaceEntry(p.name, false, p.lat, p.lon, best))
            }
            save(map, entries)
            progress(1f)
            entries
        } finally {
            store.close()
        }
    }.onFailure { if (it is OutOfMemoryError) throw it }.getOrNull()

    internal fun name(tags: List<Tag>): String? = tags.firstOrNull { it.key == "name" }?.value?.trim()?.takeIf { it.isNotEmpty() }

    internal fun save(map: File, entries: List<PlaceEntry>) {
        val tmp = File(map.path + ".names.tmp")
        // Each distinct name and locality is written once, with its search form, and entries refer to them by number.
        val ids = HashMap<String, Int>()
        val table = ArrayList<Pair<String, String>>()
        fun id(text: String, key: String) = ids.getOrPut(text) { table.add(Pair(text, key)); table.size - 1 }
        val nameIds = IntArray(entries.size)
        val localityIds = IntArray(entries.size)
        for ((i, e) in entries.withIndex()) { nameIds[i] = id(e.name, e.nameSearchText()); localityIds[i] = id(e.locality, e.localitySearchText()) }
        DataOutputStream(tmp.outputStream().buffered(1 shl 16)).use { out ->
            out.writeInt(FORMAT); out.writeLong(map.length()); out.writeLong(map.lastModified())
            out.writeInt(table.size)
            for ((text, key) in table) { out.writeUTF(text); out.writeUTF(key) }
            out.writeInt(entries.size)
            for ((i, e) in entries.withIndex()) {
                out.writeInt(nameIds[i]); out.writeInt(localityIds[i]); out.writeBoolean(e.isRoad)
                out.writeInt((e.lat * 1e6).toInt()); out.writeInt((e.lon * 1e6).toInt())
            }
        }
        tmp.renameTo(fileFor(map))
    }

    /** The saved index of [map], or null if there is none for its current version. */
    fun load(map: File): List<PlaceEntry>? = runCatching {
        if (!isCurrent(map)) return@runCatching null
        var old = false
        val list = DataInputStream(fileFor(map).inputStream().buffered(1 shl 16)).use { input ->
            val format = input.readInt(); input.readLong(); input.readLong()
            if (format == 1) {
                old = true
                val n = input.readInt()
                val list = ArrayList<PlaceEntry>(n)
                val shared = HashMap<String, String>()
                val keys = HashMap<String, String>()
                fun key(t: String) = keys.getOrPut(t) { keyOf(t) }
                repeat(n) {
                    val name = input.readUTF().let { shared.getOrPut(it) { it } }; val road = input.readBoolean()
                    val la = input.readInt() / 1e6; val lo = input.readInt() / 1e6
                    val loc = input.readUTF().let { shared.getOrPut(it) { it } }
                    list.add(PlaceEntry(name, road, la, lo, loc, key(name), key(loc)))
                }
                list
            } else {
                val t = input.readInt()
                val texts = arrayOfNulls<String>(t)
                val keys = arrayOfNulls<String>(t)
                for (i in 0 until t) { texts[i] = input.readUTF(); keys[i] = input.readUTF() }
                val n = input.readInt()
                val list = ArrayList<PlaceEntry>(n)
                repeat(n) {
                    val ni = input.readInt(); val li = input.readInt(); val road = input.readBoolean()
                    val la = input.readInt() / 1e6; val lo = input.readInt() / 1e6
                    list.add(PlaceEntry(texts[ni]!!, road, la, lo, texts[li]!!, keys[ni]!!, keys[li]!!))
                }
                list
            }
        }
        // An index saved by an earlier version is saved again in the faster form.
        if (old) runCatching { save(map, list) }
        list
    }.getOrNull()

    private val ABBREVIATIONS = mapOf("rd" to "road", "ln" to "lane", "dr" to "drive", "cl" to "close", "ct" to "court", "pl" to "place", "gdns" to "gardens", "grn" to "green", "pk" to "park", "sq" to "square", "mt" to "mount")
    private val MARKS = Regex("\\p{M}+")
    private val NOT_WORD = Regex("[^\\p{L}\\p{N}]+")

    /** " word word " in lower case without accents, so "cafe" finds "Café". */
    internal fun keyOf(text: String): String =
        " " + NOT_WORD.replace(MARKS.replace(java.text.Normalizer.normalize(text.lowercase(), java.text.Normalizer.Form.NFD), ""), " ").trim() + " "

    /**
     * Entries whose name has every word of `query` starting a word (so "high st bex" finds "High Street, Bexhill-on-Sea"),
     * nearest to (`lat`, `lon`) first. Same-named entries close together count once.
     */
    /** The words of a query as " word" (abbreviations spelt out), as they are matched. */
    internal fun queryWords(query: String): List<String> =
        keyOf(query).trim().split(' ').filter { it.isNotEmpty() }.map { " " + (ABBREVIATIONS[it] ?: it) }

    fun search(entries: List<PlaceEntry>, query: String, lat: Double, lon: Double, limit: Int = 8): List<PlaceHit> {
        val words = queryWords(query)
        if (words.isEmpty()) return emptyList()
        val cl = cos(Math.toRadians(lat))
        val hits = ArrayList<PlaceHit>()
        for (e in entries) {
            var all = true
            for (w in words) if (!e.matches(w)) { all = false; break }
            if (all) hits.add(PlaceHit(e, hypot((e.lat - lat) * 111_320.0, (e.lon - lon) * 111_320.0 * cl)))
        }
        val out = ArrayList<PlaceHit>()
        for (h in rank(hits, query)) {
            if (out.any { it.entry.title == h.entry.title }) continue
            out.add(h)
            if (out.size >= limit) break
        }
        return out.ifEmpty { fuzzy(entries, words, lat, lon, limit) }
    }

    /**
     * Places before roads, so "Salisbury" is the place and not a road that has it in its name; then a name that is the whole query before one that
     * starts with it or only contains it; then the nearer first. A road is found by typing more of its name ("Salisbury Road").
     */
    fun rank(hits: List<PlaceHit>, query: String): List<PlaceHit> {
        val q = queryWords(query).joinToString("") + " "
        fun tier(h: PlaceHit): Int { val n = h.entry.nameSearchText(); return if (n == q) 0 else if (n.startsWith(q)) 1 else 2 }
        return hits.sortedWith(compareBy<PlaceHit>({ it.entry.isRoad }, { tier(it) }, { it.distM }))
    }

    /** The edit distance between [a] and [b] when it is at most [max], else max + 1. */
    internal fun editDistance(a: String, b: String, max: Int): Int {
        if (abs(a.length - b.length) > max) return max + 1
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            var low = cur[0]
            for (j in 1..b.length) {
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
                if (cur[j] < low) low = cur[j]
            }
            if (low > max) return max + 1
            prev = cur
        }
        return prev[b.length]
    }

    /** How well the name's words match the query's: 0 is perfect; null when too poor. A word may be misspelt, cut short or missing (one, the place). */
    internal fun fuzzyCost(nameWords: List<String>, query: List<String>): Double? {
        var cost = 0.0
        var missing = 0
        for (q in query) {
            var best = 9.0
            for (t in nameWords) {
                val c = when {
                    t == q -> 0.0
                    q.length >= 3 && t.startsWith(q) -> 0.3
                    t.length >= 4 && q.startsWith(t) -> 0.6
                    q.length >= 4 -> { val d = editDistance(q, t, if (q.length >= 7) 2 else 1); if (d <= (if (q.length >= 7) 2 else 1)) d.toDouble() else 9.0 }
                    else -> 9.0
                }
                if (c < best) best = c
                if (best == 0.0) break
            }
            if (best >= 9.0) { if (++missing > 1 || query.size < 2) return null; cost += 2.0 } else cost += best
        }
        return if (cost <= 2.6) cost else null
    }

    /**
     * When nothing matches exactly: entries whose words are close to the query's (misspelt by a letter or two, cut short, in any order, or one
     * word missing), best first and nearer to ([lat], [lon]) among equals.
     */
    private fun fuzzy(entries: List<PlaceEntry>, queryWords: List<String>, lat: Double, lon: Double, limit: Int): List<PlaceHit> {
        val q = queryWords.map { it.trim() }.filter { it.length >= 2 }
        if (q.isEmpty() || q.sumOf { it.length } < 4) return emptyList()
        val starts = q.filter { it.length >= 3 }.map { " " + it.take(3) }
        val cl = cos(Math.toRadians(lat))
        class Close(val e: PlaceEntry, val cost: Double, val distM: Double)
        val close = ArrayList<Close>()
        for (e in entries) {
            val name = e.nameSearchText(); val place = e.localitySearchText()
            // A cheap look for the start of any query word first.
            if (starts.isNotEmpty() && starts.none { name.contains(it) || place.contains(it) }) continue
            val words = (name.trim().split(' ') + place.trim().split(' ')).filter { it.isNotEmpty() }
            val cost = fuzzyCost(words, q) ?: continue
            close.add(Close(e, cost, hypot((e.lat - lat) * 111_320.0, (e.lon - lon) * 111_320.0 * cl)))
        }
        close.sortWith(compareBy({ it.cost }, { it.distM }))
        val out = ArrayList<PlaceHit>()
        for (c in close) {
            if (out.any { it.entry.title == c.e.title }) continue
            out.add(PlaceHit(c.e, c.distM))
            if (out.size >= limit) break
        }
        return out
    }
}
