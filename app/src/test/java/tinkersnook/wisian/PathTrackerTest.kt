package tinkersnook.wisian

import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tinkersnook.wisian.engine.Mode
import tinkersnook.wisian.engine.PathTracker
import tinkersnook.wisian.engine.PathTrackerHarness as H

/** The road tracker keeps a ride on the right roads with no GNSS, tells honestly how sure it is, and survives the roads being reloaded. */
class PathTrackerTest {
    private fun run(make: (Random) -> H.SimNet, seed: Long, loose: Boolean): H.Result {
        val rnd = Random(seed)
        val net = make(rnd)
        val ride = H.ride(net, rnd, 1800, if (loose) Math.toRadians(60.0) else Math.toRadians(4.0), Math.toRadians(if (loose) 14.0 else 8.0), 0.2)
        return H.track(net, ride, rnd, if (loose) Math.toRadians(120.0) else Math.toRadians(4.0))
    }

    @Test fun townRideStaysOnTrack() {
        for (seed in 1L..2L) {
            val r = run({ H.grid(it) }, seed, false)
            assertTrue("30 min error ${r.errAt30} m", r.errAt30 < 150.0)
            assertTrue("in circle ${r.inside}", r.inside > 0.75)
        }
    }

    @Test fun laneRideStaysOnTrack() {
        for (seed in 1L..2L) {
            val r = run({ H.lanes(it) }, seed, false)
            assertTrue("30 min error ${r.errAt30} m", r.errAt30 < 150.0)
            assertTrue("in circle ${r.inside}", r.inside > 0.75)
        }
    }

    @Test fun phoneAtAnyAngleStillFindsItsWay() {
        val r = run({ H.grid(it) }, 3L, true)
        assertTrue("30 min error ${r.errAt30} m", r.errAt30 < 250.0)
    }

    @Test fun roadsReloadedMidRideKeepTheTrack() {
        val rnd = Random(5L)
        val net = H.lanes(rnd)
        val ride = H.ride(net, rnd, 600, Math.toRadians(4.0), Math.toRadians(8.0), 0.2)
        val tracker = PathTracker(9L)
        tracker.setNetwork(H.ways(net), H.LAT0, H.LON0, Mode.BIKE)
        assertTrue(tracker.start(ride.x[0], ride.y[0], 30.0, Math.toRadians(4.0), 0.15))
        for (t in 1 until 300) tracker.step(1.0, ride.speed[t], ride.heading[t])
        val before = tracker.estimate()!!
        tracker.setNetwork(H.ways(net), H.LAT0, H.LON0, Mode.BIKE)
        assertTrue(tracker.active)
        val after = tracker.estimate()!!
        assertEquals(before.x, after.x, 60.0)
        assertEquals(before.y, after.y, 60.0)
        for (t in 300 until 600) tracker.step(1.0, ride.speed[t], ride.heading[t])
        val end = tracker.estimate()!!
        assertTrue(Math.hypot(end.x - ride.x[599], end.y - ride.y[599]) < 150.0)
    }

    @Test fun nothingIsTrackedWithNoRoadNearby() {
        val rnd = Random(7L)
        val net = H.lanes(rnd)
        val tracker = PathTracker(1L)
        tracker.setNetwork(H.ways(net), H.LAT0, H.LON0, Mode.BIKE)
        assertFalse(tracker.start(-50000.0, -50000.0, 30.0, 0.1, 0.15))
        assertFalse(tracker.active)
        assertTrue(tracker.estimate() == null)
    }

    @Test fun roadsNotOpenToTheModeAreIgnored() {
        val rnd = Random(8L)
        val net = H.grid(rnd)
        val tracker = PathTracker(1L)
        tracker.setNetwork(H.ways(net), H.LAT0, H.LON0, Mode.TRAIN)   // residential streets carry no train
        assertEquals(0, tracker.roadCount)
        tracker.setNetwork(H.ways(net), H.LAT0, H.LON0, Mode.BIKE)
        assertTrue(tracker.roadCount > 0)
    }
}
