package tinkersnook.wisian

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToLong

/** Says where a position is in words, from the default offline map: the road it is on or the nearest one, and a landmark. */
object Surroundings {
    private const val ROAD_REACH_M = 300.0
    private const val LANDMARK_REACH_M = 400.0

    /** Where a position is: the nearest named road, whether the position is on it, and a landmark. */
    class Place(
        val road: String?, val roadDistM: Int, val onRoad: Boolean, val bearing: String, val landmark: String?,
        /** The point on the road nearest the position, or NaN when there is no road. */
        val roadLat: Double = Double.NaN, val roadLon: Double = Double.NaN,
    ) {
        /** The town or village the position is in, when the map names one near it. */
        var town: String? = null

        /** The direction the position lies from the road, in words, e.g. "north-west". */
        val bearingWords: String
            get() = mapOf("N" to "north", "NE" to "north-east", "E" to "east", "SE" to "south-east", "S" to "south", "SW" to "south-west", "W" to "west", "NW" to "north-west")[bearing].orEmpty()

        /** A phrase such as "on Church Lane, near Old Windmill" or "80 m W of Church Lane, near Old Windmill". */
        val text: String
            get() = listOfNotNull(
                road?.let { if (onRoad) "on $it" else "$roadDistM m $bearing of $it" },
                landmark?.let { "near $it" },
            ).joinToString(", ")
    }

    /**
     * The road and landmark close to a position, or null when the map has nothing named nearby. The road counts as
     * "on" only when the position is within its accuracy of the road. Does file work: call off the main thread.
     */
    fun find(lat: Double, lon: Double, errM: Int, ways: List<tinkersnook.wisian.engine.RoadWay>? = null): Place? = runCatching {
        val map = MapStore.defaultFile() ?: return@runCatching null
        val road = nearestRoad(map, lat, lon, ways)
        val landmark = nearestLandmark(map, lat, lon)
        if (road == null && landmark == null) return@runCatching null
        val onRoad = max(15, errM.coerceAtMost(40))
        Place(
            road?.name, road?.let { roundTo10(it.distM) } ?: 0, road != null && road.distM <= onRoad,
            road?.let { compass(it.bearingDeg) } ?: "", landmark, road?.footLat ?: Double.NaN, road?.footLon ?: Double.NaN,
        ).also { it.town = PlaceIndex.townNear(map, lat, lon, PlaceIndex.LOCALITY_REACH_M) }
    }.getOrNull()

    private fun roundTo10(m: Double) = ((m / 10.0).roundToLong() * 10).toInt().coerceAtLeast(10)

    /** The nearest named road: its name, the distance to it, and the direction the position lies from it (degrees clockwise from north). */
    private class RoadFix(val name: String, val distM: Double, val bearingDeg: Double, val footLat: Double, val footLon: Double)

    private fun compass(deg: Double) = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")[(((deg % 360 + 360) % 360 + 22.5) / 45).toInt() % 8]

    private fun nearestRoad(map: java.io.File, lat: Double, lon: Double, preloaded: List<tinkersnook.wisian.engine.RoadWay>?): RoadFix? {
        val ways = preloaded ?: RoadSource.load(map, lat, lon, ROAD_REACH_M) ?: return null
        val cl = cos(Math.toRadians(lat))
        var best: RoadFix? = null
        for (w in ways) {
            val name = w.name?.takeIf { it.isNotBlank() } ?: continue
            for (i in 0 until w.lat.size - 1) {
                // Metres east and north of the segment start.
                val px = (lon - w.lon[i]) * 111_320.0 * cl; val py = (lat - w.lat[i]) * 111_320.0
                val dx = (w.lon[i + 1] - w.lon[i]) * 111_320.0 * cl; val dy = (w.lat[i + 1] - w.lat[i]) * 111_320.0
                val len2 = dx * dx + dy * dy
                val t = if (len2 == 0.0) 0.0 else ((px * dx + py * dy) / len2).coerceIn(0.0, 1.0)
                val ex = px - t * dx; val ey = py - t * dy
                val d = hypot(ex, ey)
                if (best == null || d < best.distM) best = RoadFix(
                    name, d, Math.toDegrees(atan2(ex, ey)),
                    w.lat[i] + t * (w.lat[i + 1] - w.lat[i]), w.lon[i] + t * (w.lon[i + 1] - w.lon[i]),
                )
            }
        }
        return best?.takeIf { it.distM <= ROAD_REACH_M }
    }

    class Landmark(val name: String, val lat: Double, val lon: Double)

    private const val NEAR_READ_M = 900.0
    private var nearFor: java.io.File? = null
    private var nearLat = 0.0
    private var nearLon = 0.0
    private var near: List<PlaceEntry> = emptyList()

    /** The places around a position, read once from the map and reused for lookups within a few hundred metres. */
    private fun placesAround(map: java.io.File, lat: Double, lon: Double, reachM: Double): List<PlaceEntry> = synchronized(this) {
        val moved = hypot((lat - nearLat) * 111_320.0, (lon - nearLon) * 111_320.0 * cos(Math.toRadians(lat)))
        if (nearFor != map || moved + reachM > NEAR_READ_M) {
            near = PlaceIndex.placesNear(map, lat, lon, NEAR_READ_M)
            nearFor = map; nearLat = lat; nearLon = lon
        }
        near
    }

    /** The named places that are not roads within [reachM] (up to 400 m) of a position, nearest first. Does file work: call off the main thread. */
    fun landmarksNear(lat: Double, lon: Double, reachM: Double): List<Landmark> = runCatching {
        val map = MapStore.defaultFile() ?: return@runCatching emptyList()
        val cl = cos(Math.toRadians(lat))
        placesAround(map, lat, lon, reachM.coerceAtMost(NEAR_READ_M))
            .map { it to hypot((it.lat - lat) * 111_320.0, (it.lon - lon) * 111_320.0 * cl) }
            .filter { it.second <= reachM }
            .sortedBy { it.second }
            .map { Landmark(it.first.name, it.first.lat, it.first.lon) }
    }.getOrDefault(emptyList())

    private fun nearestLandmark(map: java.io.File, lat: Double, lon: Double): String? =
        landmarksNear(lat, lon, LANDMARK_REACH_M).firstOrNull()?.name
}
