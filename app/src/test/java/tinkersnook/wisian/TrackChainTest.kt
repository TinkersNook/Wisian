package tinkersnook.wisian

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tinkersnook.wisian.engine.RoadKind
import tinkersnook.wisian.engine.RoadWay
import tinkersnook.wisian.engine.TrackGraph

/** A station between two tracks takes the track the train runs on, not just the nearest one. */
class TrackChainTest {
    // A main line due east, and a short dead-end spur beside it that leaves the main line at 0.005 degrees.
    private fun graph(): TrackGraph {
        // Points every 0.001 degrees (about 70 m), as in the real track data.
        val lons = DoubleArray(31) { it * 0.001 }
        val main = RoadWay(1, RoadKind.RAIL, DoubleArray(31) { 52.0 }, lons)
        val spurLon = doubleArrayOf(0.005) + DoubleArray(11) { 0.005 + it * 0.001 }
        val spur = RoadWay(2, RoadKind.RAIL, doubleArrayOf(52.0) + DoubleArray(11) { 52.0005 }, spurLon)
        return TrackGraph(listOf(main, spur))
    }

    private val stations = listOf(Pair(52.0, 0.0), Pair(52.00042, 0.010), Pair(52.0, 0.030))

    @Test fun middleStationBesideTheSpurStaysOnTheMainLine() {
        val hops = graph().routeChain(stations)
        assertTrue(hops.size == 2)
        for (h in hops) {
            assertNotNull(h)
            for (i in 0 until h!!.size) assertTrue("left the main line", h.lat[i] < 52.0001)
        }
    }

    @Test fun chainIsShorterThanNearestTrackPerHop() {
        val g = graph()
        val chain = g.routeChain(stations).sumOf { it!!.distanceM }
        val nearest = g.route(stations[0].first, stations[0].second, stations[1].first, stations[1].second)!!.distanceM +
            g.route(stations[1].first, stations[1].second, stations[2].first, stations[2].second)!!.distanceM
        assertTrue("chain $chain nearest $nearest", chain < nearest - 300.0)
    }

    @Test fun stationsFarFromTrackGiveNoRoute() {
        val hops = graph().routeChain(listOf(Pair(52.5, 0.0), Pair(52.5, 0.03)))
        assertTrue(hops.size == 1 && hops[0] == null)
    }
}
