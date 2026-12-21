package tinkersnook.wisian

import kotlin.math.cos
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tinkersnook.wisian.engine.Geo
import tinkersnook.wisian.engine.Mode
import tinkersnook.wisian.engine.PathTracker
import tinkersnook.wisian.engine.RoadKind
import tinkersnook.wisian.engine.RoadWay

/** The road tracker carries on over a small gap between two roads of the map, and still turns round at a real dead end. */
class PathTrackerGapTest {
    private val lat0 = 50.0
    private val lon0 = 0.0
    private val mPerDegLat = 111_320.0
    private val mPerDegLon = mPerDegLat * cos(Math.toRadians(lat0))

    private fun eastWay(id: Long, fromM: Double, toM: Double) =
        RoadWay(id, RoadKind.CYCLEWAY, doubleArrayOf(lat0, lat0), doubleArrayOf(fromM / mPerDegLon, toM / mPerDegLon))

    /** Rides east at 4 m/s for [seconds] from 20 m along the first road; returns the mean eastward position in metres. */
    private fun ridden(ways: List<RoadWay>, seconds: Int): Double {
        val t = PathTracker(seed = 3L)
        t.setNetwork(ways, lat0, lon0, Mode.BIKE)
        val start = Geo.llToXy(lat0, 20.0 / mPerDegLon, lat0, lon0)
        assertTrue(t.start(start.first, start.second, 15.0, 0.1, 0.1))
        repeat(seconds) { t.step(1.0, 4.0, Math.PI / 2) }
        val est = t.estimate()
        assertNotNull(est)
        return est!!.x
    }

    @Test fun crossesAGapOfFourteenMetres() {
        val x = ridden(listOf(eastWay(1L, 0.0, 110.0), eastWay(2L, 124.0, 400.0)), 40)
        assertTrue("reached $x m", x > 150.0)
    }

    @Test fun turnsRoundAtARealDeadEnd() {
        val x = ridden(listOf(eastWay(1L, 0.0, 110.0)), 40)
        assertTrue("stayed on the road, at $x m", x in 0.0..111.0)
    }

    @Test fun doesNotCrossAWideGap() {
        val x = ridden(listOf(eastWay(1L, 0.0, 110.0), eastWay(2L, 190.0, 400.0)), 40)
        assertTrue("stayed before the gap, at $x m", x <= 111.0)
    }
}
