package tinkersnook.wisian.engine

import kotlin.math.atan2
import kotlin.math.sqrt

object Coordinates {
    private val token = Regex("""[NSEWnsew]\s*[+-]?\d+(?:\.\d+)?|[+-]?\d+(?:\.\d+)?\s*[NSEWnsew]?""")

    /**
     * Reads a latitude and longitude in decimal degrees as copied from a maps app, such as
     * "51.5034, -0.1276", "51.5034 -0.1276", "51.5034°N 0.1276°W" or "N 51.5034 W 0.1276", or an Ordnance Survey grid reference such as "TQ 5937 0479".
     * Returns (latitude, longitude), or null if the text is not a valid pair.
     */
    fun parseLatLon(text: String): Pair<Double, Double>? {
        GridRef.parse(text)?.let { return it }
        val cleaned = text.replace("°", " ").replace(Regex("[()\\[\\]]"), " ")
        val tokens = token.findAll(cleaned).map { it.value.trim() }.toList()
        if (tokens.size != 2) return null
        val values = DoubleArray(2)
        val letters = CharArray(2)
        for ((i, t) in tokens.withIndex()) {
            letters[i] = t.firstOrNull { it.isLetter() }?.uppercaseChar() ?: ' '
            val number = t.filter { it.isDigit() || it == '.' || it == '-' || it == '+' }.toDoubleOrNull() ?: return null
            values[i] = if (letters[i] == 'S' || letters[i] == 'W') -kotlin.math.abs(number) else number
        }
        val latIndex = if (letters[0] == ' ' && letters[1] == ' ') 0
        else if ((letters[0] in "NS" && letters[1] in "EW ") || (letters[0] == ' ' && letters[1] in "EW")) 0
        else if ((letters[0] in "EW" && letters[1] in "NS ") || (letters[0] == ' ' && letters[1] in "NS")) 1
        else return null
        val lat = values[latIndex]
        val lon = values[1 - latIndex]
        return if (lat in -90.0..90.0 && lon in -180.0..180.0) Pair(lat, lon) else null
    }
}

/** Rules for the start-position fields on the screen. */
object StartRules {
    /** A heading entry: [value] is null when empty; [valid] is false when the text is not 0 to 360. */
    data class Heading(val value: Double?, val valid: Boolean)

    fun parseHeading(text: String): Heading {
        val t = text.trim()
        if (t.isEmpty()) return Heading(null, true)
        val v = t.toDoubleOrNull() ?: return Heading(null, false)
        return if (v in 0.0..360.0) Heading(v % 360.0, true) else Heading(null, false)
    }

}

/** Tilt-compensated compass maths, shared by the live screen and the position engine's tests. */
object CompassMath {
    /**
     * Azimuth in degrees clockwise from north of the phone's [axis] (0 = right edge, 1 = top edge),
     * from an accelerometer reading (gravity) and a magnetometer reading in the phone's own axes.
     * Returns null if the readings cannot give a direction (no gravity, or the field is vertical).
     */
    fun azimuth(accel: DoubleArray, mag: DoubleArray, axis: Int = 1, declinationDeg: Double = 0.0): Double? {
        val an = sqrt(accel[0] * accel[0] + accel[1] * accel[1] + accel[2] * accel[2])
        val mn = sqrt(mag[0] * mag[0] + mag[1] * mag[1] + mag[2] * mag[2])
        if (an < 1.0 || mn < 1e-6) return null
        val a = doubleArrayOf(accel[0] / an, accel[1] / an, accel[2] / an)
        val h = doubleArrayOf(
            mag[1] * a[2] - mag[2] * a[1], mag[2] * a[0] - mag[0] * a[2], mag[0] * a[1] - mag[1] * a[0],
        )
        val hn = sqrt(h[0] * h[0] + h[1] * h[1] + h[2] * h[2])
        if (hn < 1e-3 * mn) return null
        val east = doubleArrayOf(h[0] / hn, h[1] / hn, h[2] / hn)
        val north = doubleArrayOf(
            a[1] * east[2] - a[2] * east[1], a[2] * east[0] - a[0] * east[2], a[0] * east[1] - a[1] * east[0],
        )
        return (Math.toDegrees(atan2(east[axis], north[axis])) + declinationDeg + 360.0) % 360.0
    }
}
