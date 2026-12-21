package tinkersnook.wisian

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tinkersnook.wisian.engine.Mode
import tinkersnook.wisian.engine.NavCore
import tinkersnook.wisian.engine.NavState

/** A position can be set, dropped (Location switched off on a mast start) and set again somewhere else. */
class NavCorePositionTest {
    @Test fun noPositionUntilOneIsSet() {
        val core = NavCore(Mode.FOOT)
        assertFalse(core.isStarted)
        assertEquals(NavState.NO_START, core.status().state)
    }

    @Test fun setPositionIsReadBack() {
        val core = NavCore(Mode.FOOT)
        core.setPosition(100.0, 50.0716, -5.7017, 5.0)
        assertTrue(core.isStarted)
        assertEquals(50.0716, core.status().lat, 1e-5)
        assertEquals(-5.7017, core.status().lon, 1e-5)
    }

    @Test fun clearedPositionIsGone() {
        val core = NavCore(Mode.FOOT)
        core.setPosition(100.0, 50.8255, 0.2646, 500.0, null, fromNetwork = true)
        assertTrue(core.status().fromNetwork)
        core.clearPosition()
        assertFalse(core.isStarted)
        assertEquals(NavState.NO_START, core.status().state)
    }

    @Test fun positionSetAfterClearingStartsFromTheNewPlace() {
        val core = NavCore(Mode.FOOT)
        core.setPosition(100.0, 50.8255, 0.2646, 500.0, null, fromNetwork = true)
        core.clearPosition()
        core.setPosition(200.0, 50.0716, -5.7017, 5.0)
        assertEquals(50.0716, core.status().lat, 1e-5)
        assertEquals(-5.7017, core.status().lon, 1e-5)
        assertFalse(core.status().fromNetwork)
    }
}
