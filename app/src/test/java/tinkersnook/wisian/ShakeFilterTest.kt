package tinkersnook.wisian

import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tinkersnook.wisian.engine.ShakeFilter

/** Slow movement (a hand moving up and down) is dropped; fast vibration (a bike on a path) is kept. */
class ShakeFilterTest {
    private fun std(freqHz: Double, rateHz: Double, base: Double = 9.8, rms: Double = 3.0): Double {
        val f = ShakeFilter()
        val out = ArrayList<Double>()
        val n = (rateHz * 20).toInt()
        for (i in 0 until n) {
            val t = i / rateHz
            val y = f.apply(t, base + rms * sqrt(2.0) * sin(2 * PI * freqHz * t))
            if (t > 4.0) out.add(y)
        }
        val m = out.average()
        return sqrt(out.sumOf { (it - m) * (it - m) } / out.size)
    }

    @Test fun handMovementIsDropped() {
        assertTrue(std(1.5, 50.0) < 0.6)
        assertTrue(std(2.0, 50.0) < 1.0)
    }

    @Test fun roadVibrationIsKept() {
        assertTrue(std(10.0, 50.0) > 2.7)
        assertTrue(std(20.0, 50.0) > 2.8)
    }

    @Test fun constantGravityGivesNothing() {
        assertEquals(0.0, std(0.0, 50.0), 0.01)
    }

    @Test fun otherSampleRateWorks() {
        assertTrue(std(1.5, 25.0) < 0.6)
        assertTrue(std(8.0, 25.0) > 2.5)
    }
}
