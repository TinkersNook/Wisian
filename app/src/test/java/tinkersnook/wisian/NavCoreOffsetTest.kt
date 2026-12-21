package tinkersnook.wisian

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tinkersnook.wisian.engine.Mode
import tinkersnook.wisian.engine.NavCore
import tinkersnook.wisian.engine.OffsetSource

/** The phone-to-travel offset kept between rides: stored by mode and source, forgotten on request, bad values refused. */
class NavCoreOffsetTest {
    private val bike = Pair(Mode.BIKE, OffsetSource.GPS)

    @Test fun restoredOffsetIsKeptForNextTime() {
        val core = NavCore(Mode.BIKE)
        core.restoreMountOffset(Mode.BIKE, OffsetSource.GPS, 37.5)
        core.restoreMountOffset(Mode.CAR, OffsetSource.GPS, -90.0)
        val kept = core.mountOffsetState()
        assertEquals(37.5, kept[bike]!!, 1e-6)
        assertEquals(-90.0, kept[Pair(Mode.CAR, OffsetSource.GPS)]!!, 1e-6)
        assertEquals(2, kept.size)
    }

    @Test fun badValuesAreRefused() {
        val core = NavCore(Mode.BIKE)
        core.restoreMountOffset(Mode.BIKE, OffsetSource.GPS, Double.NaN)
        core.restoreMountOffset(Mode.BIKE, OffsetSource.GPS, 400.0)
        assertTrue(core.mountOffsetState().isEmpty())
    }

    @Test fun forgettingClearsWhatWasKept() {
        val core = NavCore(Mode.BIKE)
        core.restoreMountOffset(Mode.BIKE, OffsetSource.GPS, 20.0)
        core.restoreMountOffset(Mode.BIKE, OffsetSource.DEAD_RECKONING, 25.0)
        core.forgetMountOffset()
        assertTrue(core.mountOffsetState().isEmpty())
    }

    @Test fun sourcesAreKeptApart() {
        val core = NavCore(Mode.BIKE)
        core.restoreMountOffset(Mode.BIKE, OffsetSource.GPS, 20.0)
        core.restoreMountOffset(Mode.BIKE, OffsetSource.DEAD_RECKONING, 25.0)
        assertEquals(20.0, core.mountOffsetState()[bike]!!, 1e-6)
        assertEquals(25.0, core.mountOffsetState()[Pair(Mode.BIKE, OffsetSource.DEAD_RECKONING)]!!, 1e-6)
    }
}
