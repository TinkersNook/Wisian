package tinkersnook.wisian

import tinkersnook.wisian.engine.RoadKind
import tinkersnook.wisian.engine.RoadWay
import org.mapsforge.core.model.Tag
import org.mapsforge.core.model.Tile
import org.mapsforge.core.util.MercatorProjection
import org.mapsforge.map.datastore.MapReadResult
import org.mapsforge.map.reader.MapFile
import java.io.File
import kotlin.math.cos
import kotlin.math.hypot

/** A railway station or halt, as named in the map. */
class Station(val name: String, val lat: Double, val lon: Double)

/** Railway stations and track read from an offline map, for Train mode. File work: call off the main thread. */
object Stations {
    private const val ZOOM: Byte = 14
    private const val TILE_SIZE = 256
    private val NON_PASSENGER_SERVICE = setOf("yard", "siding", "spur")
    private val NON_PASSENGER_USAGE = setOf("industrial", "military", "test")
    private const val TRACK_LINK_M = 150.0     // furthest a station may be from the track and still join it

    /** A railway station or halt, other than a miniature railway's. */
    fun isStation(tags: List<Tag>): Boolean =
        tags.any { it.key == "railway" && (it.value == "station" || it.value == "halt") } &&
            tags.none { (it.key == "miniature" && it.value == "yes") || (it.key == "station" && it.value == "miniature") }

    /** True when `way` is track passengers can ride: railway track other than yards, sidings, spurs and industrial, military or test lines. */
    private fun passengerTrack(tags: List<Tag>): Boolean {
        val railway = tags.firstOrNull { it.key == "railway" }?.value ?: return false
        return RoadKind.fromRailway(railway) != null && tags.none { (it.key == "service" && it.value in NON_PASSENGER_SERVICE) || (it.key == "usage" && it.value in NON_PASSENGER_USAGE) }
    }

    /**
     * The named stations in one map tile. A station with no passenger track within [TRACK_LINK_M] (a model or miniature
     * railway's, or a museum's) is left out, unless it stands so near the tile's edge that its track may be in the next tile.
     * A station is the node tagged `railway=station` (or halt); where a building
     * tagged `building=train_station` with a name containing the station's name stands within 300 m, the station is
     * placed at that building, which is where the map draws the station symbol.
     */
    fun inTile(data: MapReadResult?, around: () -> List<MapReadResult?> = { emptyList() }): List<Station> {
        if (data == null) return emptyList()
        val halls = ArrayList<Station>()
        for (way in data.ways) {
            if (way.tags.none { it.key == "building" && it.value == "train_station" }) continue
            val name = way.tags.firstOrNull { it.key == "name" }?.value?.trim().orEmpty()
            val line = way.latLongs.firstOrNull { it.isNotEmpty() } ?: continue
            if (name.isNotEmpty()) halls.add(Station(name, line.sumOf { it.latitude } / line.size, line.sumOf { it.longitude } / line.size))
        }
        val out = ArrayList<Station>()
        var track: ArrayList<DoubleArray>? = null
        var beyondTrack: List<DoubleArray>? = null
        for (poi in data.pois) {
            if (!isStation(poi.tags)) continue
            val name = poi.tags.firstOrNull { it.key == "name" }?.value?.trim().orEmpty()
            if (name.isEmpty()) continue
            val la = poi.position.latitude; val lo = poi.position.longitude
            if (track == null) {
                track = trackOf(listOf(data))
            }
            if (!trackBeside(track, la, lo)) {
                // Near the tile's edge the track may lie in the next tile.
                if (!nearTileEdge(la, lo)) continue
                val beyond = beyondTrack ?: trackOf(around()).also { beyondTrack = it }
                if (!trackBeside(beyond, la, lo)) continue
            }
            val hall = halls.filter { it.name.contains(name, ignoreCase = true) }
                .minByOrNull { hypot((it.lat - la) * 111_320.0, (it.lon - lo) * 111_320.0 * cos(Math.toRadians(la))) }
                ?.takeIf { hypot((it.lat - la) * 111_320.0, (it.lon - lo) * 111_320.0 * cos(Math.toRadians(la))) <= 300.0 }
            out.add(Station(name, hall?.lat ?: la, hall?.lon ?: lo))
        }
        return out
    }

    /** The passenger track of [tiles] as polylines of latitude, longitude pairs. */
    private fun trackOf(tiles: List<MapReadResult?>): ArrayList<DoubleArray> {
        val out = ArrayList<DoubleArray>()
        for (data in tiles) if (data != null) for (way in data.ways) if (passengerTrack(way.tags)) for (line in way.latLongs) {
            out.add(DoubleArray(line.size * 2) { if (it % 2 == 0) line[it / 2].latitude else line[it / 2].longitude })
        }
        return out
    }

    /** The eight tiles round tile ([x], [y]), for a station near an edge. */
    fun neighbours(map: MapFile, x: Int, y: Int): List<MapReadResult?> {
        val max = Tile.getMaxTileNumber(ZOOM)
        val out = ArrayList<MapReadResult?>()
        for (dx in -1..1) for (dy in -1..1) {
            if (dx == 0 && dy == 0) continue
            val tile = Tile((x + dx).coerceIn(0, max), (y + dy).coerceIn(0, max), ZOOM, TILE_SIZE)
            if (map.supportsTile(tile)) out.add(runCatching { map.readMapData(tile) }.getOrNull())
        }
        return out
    }

    /** True when one of the polylines in [track] (latitude, longitude pairs) has a point within [TRACK_LINK_M] of the position. */
    private fun trackBeside(track: List<DoubleArray>?, la: Double, lo: Double): Boolean {
        if (track == null) return false
        val cl = cos(Math.toRadians(la))
        for (a in track) {
            var i = 0
            while (i < a.size) {
                if (hypot((a[i] - la) * 111_320.0, (a[i + 1] - lo) * 111_320.0 * cl) <= TRACK_LINK_M) return true
                i += 2
            }
        }
        return false
    }

    /** True when the position is within [TRACK_LINK_M] of the edge of its tile. */
    private fun nearTileEdge(la: Double, lo: Double): Boolean {
        val x = MercatorProjection.longitudeToTileX(lo, ZOOM); val y = MercatorProjection.latitudeToTileY(la, ZOOM)
        val west = MercatorProjection.tileXToLongitude(x.toLong(), ZOOM); val east = MercatorProjection.tileXToLongitude(x + 1L, ZOOM)
        val north = MercatorProjection.tileYToLatitude(y.toLong(), ZOOM); val south = MercatorProjection.tileYToLatitude(y + 1L, ZOOM)
        val cl = cos(Math.toRadians(la))
        return minOf(lo - west, east - lo) * 111_320.0 * cl <= TRACK_LINK_M || minOf(la - south, north - la) * 111_320.0 <= TRACK_LINK_M
    }

    private fun tileRange(map: MapFile, south: Double, west: Double, north: Double, east: Double): IntArray {
        val maxTile = Tile.getMaxTileNumber(ZOOM)
        return intArrayOf(
            MercatorProjection.longitudeToTileX(west, ZOOM).coerceIn(0, maxTile), MercatorProjection.longitudeToTileX(east, ZOOM).coerceIn(0, maxTile),
            MercatorProjection.latitudeToTileY(north, ZOOM).coerceIn(0, maxTile), MercatorProjection.latitudeToTileY(south, ZOOM).coerceIn(0, maxTile),
        )
    }

    /** The named stations within [reachM] of a position, nearest first; a station mapped more than once counts once. */
    fun near(file: File, lat: Double, lon: Double, reachM: Double): List<Station> = runCatching {
        val dLat = reachM / 111_320.0
        val cl = cos(Math.toRadians(lat))
        val dLon = reachM / (111_320.0 * cl)
        val map = MapFile(file)
        try {
            val r = tileRange(map, lat - dLat, lon - dLon, lat + dLat, lon + dLon)
            val found = ArrayList<Pair<Double, Station>>()
            for (x in r[0]..r[1]) for (y in r[2]..r[3]) {
                val tile = Tile(x, y, ZOOM, TILE_SIZE)
                if (!map.supportsTile(tile)) continue
                for (st in inTile(map.readMapData(tile)) { neighbours(map, x, y) }) {
                    val d = hypot((st.lat - lat) * 111_320.0, (st.lon - lon) * 111_320.0 * cl)
                    if (d <= reachM) found.add(Pair(d, st))
                }
            }
            found.sortBy { it.first }
            val out = ArrayList<Station>()
            for ((_, s) in found) if (out.none { it.name == s.name && hypot((it.lat - s.lat) * 111_320.0, (it.lon - s.lon) * 111_320.0 * cl) < 300.0 }) out.add(s)
            out
        } finally {
            map.close()
        }
    }.getOrDefault(emptyList())

    /** For each (name, latitude, longitude), whether a station of that name stands there. One pass over the map. */
    fun areStations(file: File, items: List<Triple<String, Double, Double>>): List<Boolean> = runCatching {
        val map = MapFile(file)
        try {
            val cache = HashMap<Long, List<Station>>()
            items.map { (name, la, lo) ->
                val x = MercatorProjection.longitudeToTileX(lo, ZOOM); val y = MercatorProjection.latitudeToTileY(la, ZOOM)
                val stations = cache.getOrPut((x.toLong() shl 32) or y.toLong()) {
                    val tile = Tile(x, y, ZOOM, TILE_SIZE)
                    if (!map.supportsTile(tile)) emptyList()
                    else inTile(map.readMapData(tile)) { neighbours(map, x, y) }
                }
                stations.any { it.name.equals(name, ignoreCase = true) && hypot((it.lat - la) * 111_320.0, (it.lon - lo) * 111_320.0 * cos(Math.toRadians(la))) < 400.0 }
            }
        } finally {
            map.close()
        }
    }.getOrDefault(items.map { false })

    /** Track and stations found in one tile of a map. */
    private class TileFind {
        class Raw(val lat: DoubleArray, val lon: DoubleArray, val name: String?)
        val ways = ArrayList<Raw>()
        val stations = ArrayList<Station>()
    }

    /** Adds the passenger railway track and the stations of one tile to [into]. */
    private fun readTile(map: MapFile, x: Int, y: Int, into: TileFind) {
        val tile = Tile(x, y, ZOOM, TILE_SIZE)
        if (!map.supportsTile(tile)) return
        val data = map.readMapData(tile) ?: return
        into.stations.addAll(inTile(data) { neighbours(map, x, y) })
        for (way in data.ways) {
            if (!passengerTrack(way.tags)) continue
            val name = way.tags.firstOrNull { it.key == "name" }?.value
            for (line in way.latLongs) {
                if (line.size < 2) continue
                into.ways.add(TileFind.Raw(DoubleArray(line.size) { line[it].latitude }, DoubleArray(line.size) { line[it].longitude }, name))
            }
        }
    }

    /**
     * All the railway track and stations of a map, read in one pass over its tiles by several threads. [progress] is told
     * how far on it is, 0 to 1. Null when the map cannot be read or [cancelled].
     */
    fun readRailway(file: File, progress: (Double) -> Unit, cancelled: () -> Boolean): Pair<List<RoadWay>, List<Station>>? = runCatching {
        val map = MapFile(file)
        try {
            val box = map.boundingBox()
            val r = tileRange(map, box.minLatitude, box.minLongitude, box.maxLatitude, box.maxLongitude)
            val cols = (r[1] - r[0] + 1).toLong()
            val total = cols * (r[3] - r[2] + 1)
            val next = java.util.concurrent.atomic.AtomicLong(0)
            val done = java.util.concurrent.atomic.AtomicLong(0)
            val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
            val parts = List(threads) { TileFind() }
            val pool = java.util.concurrent.Executors.newFixedThreadPool(threads, MapSupport.backgroundThreads("rail"))
            try {
                val jobs = parts.map { part ->
                    pool.submit {
                        while (!cancelled()) {
                            val i = next.getAndIncrement()
                            if (i >= total) break
                            readTile(map, r[0] + (i % cols).toInt(), r[2] + (i / cols).toInt(), part)
                            val d = done.incrementAndGet()
                            if (d % 200L == 0L) progress(d.toDouble() / total)
                        }
                    }
                }
                for (j in jobs) j.get()
            } finally {
                pool.shutdownNow()
            }
            if (cancelled()) return@runCatching null
            // A way crossing tiles turns up in each of them, so equal pieces are kept once.
            val seen = HashSet<Long>()
            val ways = ArrayList<RoadWay>()
            for (part in parts) for (w in part.ways) {
                val n = w.lat.size; val m = n / 2
                var h = n.toLong()
                for (v in doubleArrayOf(w.lat[0], w.lon[0], w.lat[m], w.lon[m], w.lat[n - 1], w.lon[n - 1])) h = h * 1_000_003L + java.lang.Double.doubleToLongBits(v)
                if (seen.add(h)) ways.add(RoadWay(ways.size.toLong(), RoadKind.RAIL, w.lat, w.lon, w.name))
            }
            val seenStations = HashSet<String>()
            val stations = ArrayList<Station>()
            for (part in parts) for (st in part.stations) if (seenStations.add(st.name + "|" + st.lat + "|" + st.lon)) stations.add(st)
            stations.sortWith(compareBy({ it.lat }, { it.lon }, { it.name }))
            Pair(ways, stations)
        } finally {
            map.close()
        }
    }.getOrNull()
}
