package tinkersnook.wisian

import kotlin.math.cos
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tinkersnook.wisian.engine.Geo
import tinkersnook.wisian.engine.Mode
import tinkersnook.wisian.engine.PathTracker
import tinkersnook.wisian.engine.RoadKind
import tinkersnook.wisian.engine.RoadWay

/** The road tracker follows the kinds of way each travel mode may use: footpaths on foot, cycleways by bike, bridleways on horseback, roads by car. */
class PathTrackerModesTest {
    private val lat0 = 50.0
    private val mPerDegLon = 111_320.0 * cos(Math.toRadians(lat0))

    private fun canStartOn(kind: RoadKind, mode: Mode): Boolean {
        val way = RoadWay(1L, kind, doubleArrayOf(lat0, lat0), doubleArrayOf(0.0, 300.0 / mPerDegLon))
        val t = PathTracker(seed = 1L)
        t.setNetwork(listOf(way), lat0, 0.0, mode)
        val p = Geo.llToXy(lat0, 50.0 / mPerDegLon, lat0, 0.0)
        return t.start(p.first, p.second, 15.0, 0.1, 0.1)
    }

    @Test fun footTracksFootpaths() = assertTrue(canStartOn(RoadKind.FOOTWAY, Mode.FOOT))
    @Test fun bikeTracksCycleways() = assertTrue(canStartOn(RoadKind.CYCLEWAY, Mode.BIKE))
    @Test fun horseTracksBridleways() = assertTrue(canStartOn(RoadKind.BRIDLEWAY, Mode.HORSE))
    @Test fun carTracksRoads() = assertTrue(canStartOn(RoadKind.SECONDARY, Mode.CAR))
    @Test fun horseIsNotPutOnFootpaths() = assertFalse(canStartOn(RoadKind.FOOTWAY, Mode.HORSE))
    @Test fun carIsNotPutOnFootpaths() = assertFalse(canStartOn(RoadKind.FOOTWAY, Mode.CAR))
}
