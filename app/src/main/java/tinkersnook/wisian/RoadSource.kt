package tinkersnook.wisian

import tinkersnook.wisian.engine.RoadKind
import tinkersnook.wisian.engine.RoadWay
import org.mapsforge.core.model.Tile
import org.mapsforge.core.util.MercatorProjection
import org.mapsforge.map.reader.MapFile
import java.io.File
import kotlin.math.cos

/** Reads the ways of an offline map that a traveller can follow, for map matching. */
object RoadSource {
    private const val ZOOM: Byte = 15            // tiles about 0.8 km across at 51 degrees north
    private const val TILE_SIZE = 256
    private const val MAX_WAYS = 8000
    private const val BATCH_TILES = 32           // tiles read at once by loadBox

    /** The ways of [file] within [radiusM] of the point, or null if the map cannot be read. */
    fun load(file: File, lat: Double, lon: Double, radiusM: Double): List<RoadWay>? = runCatching {
        val dLat = radiusM / 111_320.0
        val dLon = radiusM / (111_320.0 * cos(Math.toRadians(lat)))
        val maxTile = Tile.getMaxTileNumber(ZOOM)
        val x0 = MercatorProjection.longitudeToTileX(lon - dLon, ZOOM).coerceIn(0, maxTile)
        val x1 = MercatorProjection.longitudeToTileX(lon + dLon, ZOOM).coerceIn(0, maxTile)
        val y0 = MercatorProjection.latitudeToTileY(lat + dLat, ZOOM).coerceIn(0, maxTile)
        val y1 = MercatorProjection.latitudeToTileY(lat - dLat, ZOOM).coerceIn(0, maxTile)
        val map = MapFile(file)
        try {
            val ways = ArrayList<RoadWay>()
            val seen = HashSet<Long>()        // a way crossing tiles is returned by each of them
            val cosLat = cos(Math.toRadians(lat))
            fun near(line: Array<org.mapsforge.core.model.LatLong>): Boolean = line.any {
                val dy = (it.latitude - lat) * 111_320.0
                val dx = (it.longitude - lon) * 111_320.0 * cosLat
                dx * dx + dy * dy <= radiusM * radiusM
            }
            // Nearest tiles first, so that the cap on the number of ways trims the far edge, not one side.
            val tiles = ArrayList<Pair<Int, Int>>()
            for (x in x0..x1) for (y in y0..y1) tiles.add(Pair(x, y))
            val cx = MercatorProjection.longitudeToTileX(lon, ZOOM)
            val cy = MercatorProjection.latitudeToTileY(lat, ZOOM)
            tiles.sortBy { (it.first - cx).toLong() * (it.first - cx) + (it.second - cy).toLong() * (it.second - cy) }
            for ((x, y) in tiles) {
                val tile = Tile(x, y, ZOOM, TILE_SIZE)
                if (!map.supportsTile(tile)) continue
                val result = map.readMapData(tile) ?: continue
                for (way in result.ways) {
                    val highway = way.tags.firstOrNull { it.key == "highway" }?.value ?: continue
                    val kind = RoadKind.fromHighway(highway) ?: continue
                    for (line in way.latLongs) {      // a way cut by the map writer has one block per piece
                        if (line.size < 2 || !near(line)) continue
                        if (!seen.add(wayKey(kind, line))) continue
                        ways.add(toWay(ways.size.toLong(), kind, way.tags, line))
                        if (ways.size >= MAX_WAYS) return@runCatching ways
                    }
                }
            }
            ways
        } finally {
            map.close()
        }
    }.getOrNull()

    /** Identifies a way crossing tiles: kind, size, first, middle and last points (ways sharing a start and a size are common). */
    private fun wayKey(kind: RoadKind, line: Array<org.mapsforge.core.model.LatLong>): Long {
        var h = kind.ordinal.toLong() * 31 + line.size
        for (p in arrayOf(line[0], line[line.size / 2], line[line.size - 1])) {
            h = h * 1_000_003L + java.lang.Double.doubleToLongBits(p.latitude)
            h = h * 1_000_003L + java.lang.Double.doubleToLongBits(p.longitude)
        }
        return h
    }

    private fun wayKey(kind: RoadKind, lat: DoubleArray, lon: DoubleArray): Long {
        var h = kind.ordinal.toLong() * 31 + lat.size
        for (i in intArrayOf(0, lat.size / 2, lat.size - 1)) {
            h = h * 1_000_003L + java.lang.Double.doubleToLongBits(lat[i])
            h = h * 1_000_003L + java.lang.Double.doubleToLongBits(lon[i])
        }
        return h
    }

    private fun toWay(id: Long, kind: RoadKind, tags: List<org.mapsforge.core.model.Tag>, line: Array<org.mapsforge.core.model.LatLong>): RoadWay {
        var name: String? = null
        var oneway = 0
        var designated = false
        for (t in tags) when (t.key) {
            "bicycle" -> if (t.value == "designated") designated = true
            "ncn", "rcn", "lcn", "icn" -> designated = true
            "route" -> if (t.value == "bicycle") designated = true
            "name" -> name = t.value
            "oneway" -> oneway = when (t.value) { "yes", "true", "1" -> 1; "-1", "reverse" -> -1; else -> oneway }
            "junction" -> if (t.value == "roundabout" && oneway == 0) oneway = 1
        }
        // A path signed for bicycles or on a cycle route (the ways drawn as cycle paths on the map) is a cycleway as far as a bike route is concerned.
        val way = if (designated && (kind == RoadKind.FOOTWAY || kind == RoadKind.PATH || kind == RoadKind.TRACK)) RoadKind.CYCLEWAY else kind
        return RoadWay(id, way, DoubleArray(line.size) { line[it].latitude }, DoubleArray(line.size) { line[it].longitude }, name, oneway)
    }

    /**
     * The ways of `file` inside a box, for finding a route. Returns null if the map cannot be read, or the cancelled
     * check says stop. `progress` gets the share of tiles read, 0 to 1.
     */
    /** Set when the last [loadBox] stopped early because the phone was running short of memory. */
    @Volatile var lowMemory = false

    /** Why the last [loadBox] stopped early (ways read, memory in use), for the message shown when a long trip does not fit; empty when it read everything. */
    @Volatile var lastReport = ""

    private fun usedMb(): Long { val rt = Runtime.getRuntime(); return (rt.totalMemory() - rt.freeMemory()) / 1048576 }
    private fun maxMb(): Long = Runtime.getRuntime().maxMemory() / 1048576

    /** True when the app is using over 80% of the memory it may have, after letting unused memory be freed first. */
    private fun short(): Boolean {
        val rt = Runtime.getRuntime()
        fun used() = rt.totalMemory() - rt.freeMemory()
        if (used() <= rt.maxMemory() * 0.8) return false
        System.gc()
        return used() > rt.maxMemory() * 0.8
    }

    fun loadBox(
        file: File, south: Double, west: Double, north: Double, east: Double,
        progress: (Float) -> Unit = {}, cancelled: () -> Boolean = { false },
        tileWanted: (Double, Double) -> Boolean = { _, _ -> true },
        kindWanted: (RoadKind) -> Boolean = { true },
        kindWantedAt: (RoadKind, Double, Double) -> Boolean = { _, _, _ -> true },
        maxWays: Int = MAX_ROUTE_WAYS,
        memoryGuard: Boolean = false,
        useCache: Boolean = false,
    ): List<RoadWay>? = runCatching {
        lowMemory = false
        lastReport = ""
        val startMb = usedMb()
        val maxTile = Tile.getMaxTileNumber(ZOOM)
        val x0 = MercatorProjection.longitudeToTileX(west, ZOOM).coerceIn(0, maxTile)
        val x1 = MercatorProjection.longitudeToTileX(east, ZOOM).coerceIn(0, maxTile)
        val y0 = MercatorProjection.latitudeToTileY(north, ZOOM).coerceIn(0, maxTile)
        val y1 = MercatorProjection.latitudeToTileY(south, ZOOM).coerceIn(0, maxTile)
        val total = (x1 - x0 + 1).toLong() * (y1 - y0 + 1)
        val map = MapFile(file)
        if (useCache) runCatching { RoadCache.open(File(MapStore.appContext().cacheDir, "roads"), file) }
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(threads, MapSupport.backgroundThreads("roads"))
        try {
            val ways = ArrayList<RoadWay>()
            val seen = HashSet<Long>()
            // The tiles are read a few at a time on several threads and added in tile order, so the ways come out in the same order as one thread would give.
            val tiles = ArrayList<IntArray>()
            for (x in x0..x1) for (y in y0..y1) tiles.add(intArrayOf(x, y))
            var at = 0
            while (at < tiles.size) {
                if (cancelled()) return@runCatching null
                val batch = ArrayList<java.util.concurrent.Future<List<Piece>>>()
                while (at < tiles.size && batch.size < BATCH_TILES) {
                    val x = tiles[at][0]; val y = tiles[at][1]
                    at++
                    val centreLat = (MercatorProjection.tileYToLatitude(y.toLong(), ZOOM) + MercatorProjection.tileYToLatitude(y + 1L, ZOOM)) / 2
                    val centreLon = (MercatorProjection.tileXToLongitude(x.toLong(), ZOOM) + MercatorProjection.tileXToLongitude(x + 1L, ZOOM)) / 2
                    if (!tileWanted(centreLat, centreLon)) continue
                    batch.add(pool.submit(java.util.concurrent.Callable { readPieces(map, x, y, centreLat, centreLon, kindWanted, kindWantedAt, useCache) }))
                }
                for (f in batch) {
                    for (piece in f.get()) {
                        if (!seen.add(piece.key)) continue
                        ways.add(RoadWay(ways.size.toLong(), piece.kind, piece.lat, piece.lon, piece.name, piece.oneway))
                        if (ways.size >= maxWays) { lastReport = "stopped at " + ways.size + " ways, the most it keeps; " + at + " of " + tiles.size + " tiles"; return@runCatching ways }
                    }
                }
                progress(at.toFloat() / total)
                if (memoryGuard && short()) { lowMemory = true; lastReport = "memory " + usedMb() + " of " + maxMb() + " MB after " + ways.size + " ways (" + startMb + " MB in use before reading); " + at + " of " + tiles.size + " tiles"; return@runCatching ways }
            }
            progress(1f)
            ways
        } finally {
            pool.shutdownNow()
            map.close()
            if (useCache) RoadCache.flush()
        }
    }.getOrNull()

    /**
     * The roads the map holds for a low [zoom] inside a box: a map file keeps fewer ways for a lower zoom level, the main roads only, so
     * a wide area is read in few tiles. [onWay] gets the class and line of each road. Returns the number of tiles that held a road, or -1
     * when [cancelled] stopped the read or the map cannot be read.
     */
    fun skeleton(
        file: File, south: Double, west: Double, north: Double, east: Double, zoom: Int,
        progress: (Float) -> Unit, cancelled: () -> Boolean, onWay: (RoadKind, DoubleArray, DoubleArray) -> Unit,
    ): Int = runCatching {
        val z = zoom.toByte()
        val maxTile = Tile.getMaxTileNumber(z)
        val x0 = MercatorProjection.longitudeToTileX(west, z).coerceIn(0, maxTile)
        val x1 = MercatorProjection.longitudeToTileX(east, z).coerceIn(0, maxTile)
        val y0 = MercatorProjection.latitudeToTileY(north, z).coerceIn(0, maxTile)
        val y1 = MercatorProjection.latitudeToTileY(south, z).coerceIn(0, maxTile)
        val total = (x1 - x0 + 1).toLong() * (y1 - y0 + 1)
        val map = MapFile(file)
        try {
            var read = 0L
            var held = 0
            for (x in x0..x1) for (y in y0..y1) {
                if (cancelled()) return@runCatching -1
                val tile = Tile(x, y, z, TILE_SIZE)
                val result = if (map.supportsTile(tile)) map.readMapData(tile) else null
                var any = false
                if (result != null) for (way in result.ways) {
                    val highway = way.tags.firstOrNull { it.key == "highway" }?.value ?: continue
                    val kind = RoadKind.fromHighway(highway) ?: continue
                    for (line in way.latLongs) {
                        if (line.size < 2) continue
                        onWay(kind, DoubleArray(line.size) { line[it].latitude }, DoubleArray(line.size) { line[it].longitude })
                        any = true
                    }
                }
                if (any) held++
                if (++read % 16L == 0L) progress(read.toFloat() / total)
            }
            progress(1f)
            held
        } finally {
            map.close()
        }
    }.getOrDefault(-1)

    /** A way read from a tile, before it is numbered. [key] identifies it when several tiles return it. */
    private class Piece(val key: Long, val kind: RoadKind, val lat: DoubleArray, val lon: DoubleArray, val name: String?, val oneway: Int)

    /**
     * The ways a traveller can follow in one tile. With [cache] the tile's roads of every kind are kept in [RoadCache]
     * (and taken from it when it has them) and the kinds wanted are chosen afterwards; without it only those wanted are decoded.
     */
    private fun readPieces(
        map: MapFile, x: Int, y: Int, centreLat: Double, centreLon: Double,
        kindWanted: (RoadKind) -> Boolean, kindWantedAt: (RoadKind, Double, Double) -> Boolean, cache: Boolean,
    ): List<Piece> {
        var ways: List<RoadCache.Way>? = if (cache) RoadCache.get(x, y) else null
        if (ways == null) {
            val tile = Tile(x, y, ZOOM, TILE_SIZE)
            if (!map.supportsTile(tile)) return emptyList()
            val result = map.readMapData(tile) ?: return emptyList()
            val decoded = ArrayList<RoadCache.Way>()
            for (way in result.ways) {
                val highway = way.tags.firstOrNull { it.key == "highway" }?.value ?: continue
                val kind = RoadKind.fromHighway(highway) ?: continue
                if (!cache && (!kindWanted(kind) || !kindWantedAt(kind, centreLat, centreLon))) continue
                for (line in way.latLongs) {
                    if (line.size < 2) continue
                    val w = toWay(0L, kind, way.tags, line)
                    decoded.add(RoadCache.Way(kind, w.kind, w.lat, w.lon, w.name, w.oneway))
                }
            }
            if (cache) RoadCache.put(x, y, decoded)
            ways = decoded
        }
        val out = ArrayList<Piece>()
        for (w in ways) {
            if (!kindWanted(w.raw) || !kindWantedAt(w.raw, centreLat, centreLon)) continue
            out.add(Piece(wayKey(w.raw, w.lat, w.lon), w.kind, w.lat, w.lon, w.name, w.oneway))
        }
        return out
    }

    /** The area [file] covers: south, west, north, east, or null if it cannot be read. */
    fun bounds(file: File): DoubleArray? = runCatching {
        val map = MapFile(file)
        try { val b = map.boundingBox(); doubleArrayOf(b.minLatitude, b.minLongitude, b.maxLatitude, b.maxLongitude) } finally { map.close() }
    }.getOrNull()

    private const val MAX_ROUTE_WAYS = 600_000
}
