package tinkersnook.wisian

import kotlin.math.abs
import kotlin.math.cos
import org.junit.Assert.assertTrue
import org.junit.Test
import tinkersnook.wisian.engine.Mode
import tinkersnook.wisian.engine.NavCore
import tinkersnook.wisian.engine.RoadKind
import tinkersnook.wisian.engine.RoadWay

/** With satellites, a fix is put on the road it lies along only as far as the snap setting allows. */
class NavCoreSnapTest {
    private val lat0 = 50.0
    private val mPerDegLat = 111_320.0

    /** Rides east along a road at latitude 50, fixes [offsetM] north of it with accuracy [accM]; returns how far north of the road the position shown ends. */
    private fun shownOffsetM(snap: Int, offsetM: Double, accM: Double): Double {
        val core = NavCore(Mode.BIKE)
        core.gnssSnap = snap
        core.setPosition(0.0, lat0, 0.0, 5.0)
        core.setRoadWays(listOf(RoadWay(1L, RoadKind.RESIDENTIAL, doubleArrayOf(lat0, lat0), doubleArrayOf(-0.05, 0.05))))
        val mPerDegLon = mPerDegLat * cos(Math.toRadians(lat0))
        var t = 0.0
        for (i in 1..30) {
            t += 1.0
            core.updateGnss(t, lat0 + offsetM / mPerDegLat, i * 5.0 / mPerDegLon, 12, accM, 5.0, 90.0, true)
        }
        return (core.status().lat - lat0) * mPerDegLat
    }

    @Test fun rawGpsIsShownAsItIs() {
        val d = shownOffsetM(0, 8.0, 6.0)
        assertTrue("offset $d", abs(d - 8.0) < 1.0)
    }

    @Test fun aGoodFixAlongTheRoadIsSnappedWhenSure() {
        val d = shownOffsetM(1, 8.0, 10.0)
        assertTrue("offset $d", abs(d) < 1.0)
    }

    @Test fun aVeryLooseFixIsLeftAloneWhenSure() {
        val d = shownOffsetM(1, 15.0, 70.0)
        assertTrue("offset $d", abs(d - 15.0) < 1.0)
    }

    @Test fun aLooseRunOnOneRoadIsSnappedWhenSure() {
        val d = shownOffsetM(1, 15.0, 22.0)
        assertTrue("offset $d", abs(d) < 1.0)
    }

    @Test fun aRoadOutsideTheAccuracyOfTheFixIsNotTakenWhenSure() {
        val d = shownOffsetM(1, 30.0, 6.0)
        assertTrue("offset $d", abs(d - 30.0) < 1.0)
    }

    @Test fun aLooseFixIsSnappedWhenAlways() {
        val d = shownOffsetM(2, 15.0, 22.0)
        assertTrue("offset $d", abs(d) < 1.0)
    }
}
