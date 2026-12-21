package tinkersnook.wisian

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tinkersnook.wisian.engine.StepDetector

/** Steps are read from the regular bounce of walking and running, and not from a phone tilted, rocked or tapped by hand. */
class StepDetectorTest {
    private val rate = 50.0

    /** Feeds [seconds] of bounce at [hz] with peaks of [peak] m/s^2 along gravity, then returns the largest cadence seen after [settle] seconds. */
    private fun cadenceFor(hz: Double, peak: Double, seconds: Double, settle: Double = 4.0): Double {
        val d = StepDetector()
        var most = 0.0
        var t = 0.0
        while (t < seconds) {
            d.update(t, doubleArrayOf(0.0, 0.0, 9.81 + peak * sin(2 * PI * hz * t)))
            if (t >= settle) most = maxOf(most, d.cadence(t))
            t += 1.0 / rate
        }
        return most
    }

    @Test fun walkingIsRead() {
        assertEquals(2.0, cadenceFor(2.0, 3.0, 10.0), 0.15)
        assertEquals(1.6, cadenceFor(1.6, 3.0, 10.0), 0.15)
    }

    @Test fun runningIsRead() {
        assertEquals(2.8, cadenceFor(2.8, 14.0, 10.0), 0.2)
    }

    @Test fun fastRockingByHandIsNotSteps() {
        assertEquals(0.0, cadenceFor(3.0, 3.0, 10.0), 1e-9)
        assertEquals(0.0, cadenceFor(2.7, 4.0, 10.0), 1e-9)
    }

    @Test fun unevenTapsAreNotSteps() {
        val d = StepDetector()
        val gaps = doubleArrayOf(0.35, 0.9, 0.5, 0.4, 0.95, 0.3, 0.7, 0.45, 0.35, 1.0, 0.5, 0.6)
        var next = 1.0
        var k = 0
        var most = 0.0
        var t = 0.0
        while (t < 12.0) {
            val tap = t >= next && t < next + 0.06
            if (tap && t + 1.0 / rate >= next + 0.06) { next += gaps[k % gaps.size]; k++ }
            d.update(t, doubleArrayOf(0.0, 0.0, 9.81 + if (tap) 6.0 else 0.0))
            most = maxOf(most, d.cadence(t))
            t += 1.0 / rate
        }
        assertEquals(0.0, most, 1e-9)
    }

    @Test fun aFewStepsAreNotAWalk() {
        val d = StepDetector()
        var most = 0.0
        var t = 0.0
        while (t < 8.0) {
            val bounce = if (t < 1.6) 3.0 * sin(2 * PI * 2.0 * t) else 0.0
            d.update(t, doubleArrayOf(0.0, 0.0, 9.81 + bounce))
            most = maxOf(most, d.cadence(t))
            t += 1.0 / rate
        }
        assertTrue("cadence $most", most == 0.0)
    }
}
