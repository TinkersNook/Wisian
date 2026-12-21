package tinkersnook.wisian

import org.junit.Assert.assertTrue
import org.junit.Test
import tinkersnook.wisian.engine.Mode
import tinkersnook.wisian.engine.NavCore

/** On a bike without GNSS the speed comes from shaking, but not while the phone is being turned about by hand. */
class NavCoreRotationTest {
    private fun speedAfterShaking(turnRate: Double): Double {
        val core = NavCore(Mode.BIKE)
        core.setPosition(0.0, 50.0, 0.0, 5.0)
        var t = 0.0
        var i = 0
        while (t < 10.0) {
            t += 0.02
            val sign = if (i++ % 2 == 0) 1.0 else -1.0
            core.updateImu(t, doubleArrayOf(0.0, 0.0, 9.81 + 3.0 * sign), doubleArrayOf(0.0, 0.0, turnRate))
        }
        return core.status().speed
    }

    @Test fun shakingOnAMountedPhoneIsSpeed() {
        val v = speedAfterShaking(0.3)
        assertTrue("speed $v", v > 1.0)
    }

    @Test fun shakingWhileTurnedByHandIsNot() {
        val v = speedAfterShaking(3.0)
        assertTrue("speed $v", v < 0.1)
    }
}
