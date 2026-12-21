package tinkersnook.wisian

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import tinkersnook.wisian.engine.Coordinates

/** The ways a person may type or paste a position. */
class CoordinatesTest {
    private fun check(text: String, lat: Double, lon: Double) {
        val p = Coordinates.parseLatLon(text)
        assertNotNull(text, p)
        assertEquals(text, lat, p!!.first, 1e-6)
        assertEquals(text, lon, p.second, 1e-6)
    }

    @Test fun plainDecimalPairs() {
        check("51.5034, -0.1276", 51.5034, -0.1276)
        check("51.5034 -0.1276", 51.5034, -0.1276)
        check("50.825500, 0.264600", 50.8255, 0.2646)
    }

    @Test fun compassLetters() {
        check("51.5034°N 0.1276°W", 51.5034, -0.1276)
        check("N 51.5034 W 0.1276", 51.5034, -0.1276)
    }

    @Test fun gridReference() {
        assertNotNull(Coordinates.parseLatLon("TQ 5937 0479"))
    }

    @Test fun notAPosition() {
        assertNull(Coordinates.parseLatLon("hello"))
        assertNull(Coordinates.parseLatLon("95.0, 0.0"))
        assertNull(Coordinates.parseLatLon("51.5"))
    }
}
