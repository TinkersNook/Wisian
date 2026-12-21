package tinkersnook.wisian.engine

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * The Ordnance Survey National Grid (Great Britain), as printed on paper maps: "TQ 5937 0479" is a 10 m square of the map.
 * Conversion is the OS transverse-Mercator series with a seven-parameter datum shift, good to a few metres.
 */
object GridRef {
    private const val LETTERS = "ABCDEFGHJKLMNOPQRSTUVWXYZ"   // no I
    private const val DEG = PI / 180.0

    private class Ellipsoid(val a: Double, val b: Double) {
        val e2 = 1 - (b * b) / (a * a)
    }
    private val wgs84 = Ellipsoid(6378137.0, 6356752.314245)
    private val airy = Ellipsoid(6377563.396, 6356256.909)

    // WGS84 to OSGB36: translation (m), scale (ppm), rotation (arc seconds).
    private val shift = doubleArrayOf(-446.448, 125.157, -542.060, 20.4894, -0.1502, -0.2470, -0.8421)

    private const val F0 = 0.9996012717
    private const val phi0 = 49.0 * DEG
    private const val lam0 = -2.0 * DEG
    private const val N0 = -100000.0
    private const val E0 = 400000.0

    /** True when the position is in Great Britain, where the grid is used. */
    fun covers(lat: Double, lon: Double) = lat in 49.7..61.0 && lon in -8.7..2.0

    /** Easting and northing in metres for a WGS84 position, or null outside Great Britain. */
    fun toGrid(lat: Double, lon: Double): Pair<Double, Double>? {
        if (!covers(lat, lon)) return null
        val (la, lo) = datum(lat * DEG, lon * DEG, wgs84, airy, 1.0)
        val (e, n) = project(la, lo)
        return if (e in 0.0..699_999.0 && n in 0.0..1_299_999.0) Pair(e, n) else null
    }

    /** The reference for a position, e.g. "TQ 5937 0479" ([digits] per half: 5 is 1 m, 4 is 10 m), or null outside Great Britain. */
    fun format(lat: Double, lon: Double, digits: Int = 4): String? {
        val (e, n) = toGrid(lat, lon) ?: return null
        val e100 = floor(e / 100000).toInt()
        val n100 = floor(n / 100000).toInt()
        // Indexes into the 25 letters, which leave out I.
        val l1 = (19 - n100) - (19 - n100) % 5 + (e100 + 10) / 5
        val l2 = (19 - n100) * 5 % 25 + e100 % 5
        if (l1 !in LETTERS.indices || l2 !in LETTERS.indices) return null
        val cut = 10.0.pow(5 - digits)
        val ee = (floor((e % 100000) / cut).toInt()).toString().padStart(digits, '0')
        val nn = (floor((n % 100000) / cut).toInt()).toString().padStart(digits, '0')
        return "${LETTERS[l1]}${LETTERS[l2]} $ee $nn"
    }

    /** A reference such as "TQ 5937 0479", "TQ59370479" or "TQ 593 047" as a latitude and longitude (the middle of its square), or null. */
    fun parse(text: String): Pair<Double, Double>? {
        val m = Regex("""^\s*([A-HJ-Za-hj-z])\s*([A-HJ-Za-hj-z])\s*([0-9\s]+)$""").find(text) ?: return null
        val digits = m.groupValues[3].replace(Regex("\\s+"), "")
        // Two numbers of the same length (a space between them is allowed but not needed).
        val parts = m.groupValues[3].trim().split(Regex("\\s+"))
        val half = if (parts.size == 2 && parts[0].length == parts[1].length) parts[0].length else if (parts.size == 1 && digits.length % 2 == 0) digits.length / 2 else return null
        if (half !in 1..5) return null
        val l1 = LETTERS.indexOf(m.groupValues[1].uppercase()[0])
        val l2 = LETTERS.indexOf(m.groupValues[2].uppercase()[0])
        val e100 = ((l1 - 2) % 5 + 5) % 5 * 5 + l2 % 5
        val n100 = (19 - (l1 / 5) * 5) - l2 / 5
        if (n100 !in 0..12) return null
        val cell = 10.0.pow(5 - half)
        val e = e100 * 100000.0 + digits.substring(0, half).toLong() * cell + cell / 2
        val n = n100 * 100000.0 + digits.substring(half).toLong() * cell + cell / 2
        val (la, lo) = unproject(e, n)
        val (lat, lon) = datum(la, lo, airy, wgs84, -1.0)
        val out = Pair(lat / DEG, lon / DEG)
        return if (covers(out.first, out.second)) out else null
    }

    /** Latitude and longitude in radians moved between ellipsoids by the seven-parameter shift ([sign] -1 undoes it). */
    private fun datum(phi: Double, lam: Double, from: Ellipsoid, to: Ellipsoid, sign: Double): Pair<Double, Double> {
        val nu = from.a / sqrt(1 - from.e2 * sin(phi).pow(2))
        val x = nu * cos(phi) * cos(lam)
        val y = nu * cos(phi) * sin(lam)
        val z = nu * (1 - from.e2) * sin(phi)
        val tx = shift[0] * sign; val ty = shift[1] * sign; val tz = shift[2] * sign
        val s = shift[3] * 1e-6 * sign
        val rx = shift[4] / 3600 * DEG * sign; val ry = shift[5] / 3600 * DEG * sign; val rz = shift[6] / 3600 * DEG * sign
        val x2 = tx + (1 + s) * x - rz * y + ry * z
        val y2 = ty + rz * x + (1 + s) * y - rx * z
        val z2 = tz - ry * x + rx * y + (1 + s) * z
        val p = hypot(x2, y2)
        var ph = atan2(z2, p * (1 - to.e2))
        repeat(10) {
            val n2 = to.a / sqrt(1 - to.e2 * sin(ph).pow(2))
            ph = atan2(z2 + to.e2 * n2 * sin(ph), p)
        }
        return Pair(ph, atan2(y2, x2))
    }

    private fun meridian(phi: Double): Double {
        val n = (airy.a - airy.b) / (airy.a + airy.b)
        val d = phi - phi0
        val s = phi + phi0
        return airy.b * F0 * ((1 + n + 5.0 / 4 * n * n + 5.0 / 4 * n.pow(3)) * d -
            (3 * n + 3 * n * n + 21.0 / 8 * n.pow(3)) * sin(d) * cos(s) +
            (15.0 / 8 * n * n + 15.0 / 8 * n.pow(3)) * sin(2 * d) * cos(2 * s) -
            35.0 / 24 * n.pow(3) * sin(3 * d) * cos(3 * s))
    }

    private fun project(phi: Double, lam: Double): Pair<Double, Double> {
        val sn = sin(phi); val cs = cos(phi); val t = tan(phi)
        val nu = airy.a * F0 / sqrt(1 - airy.e2 * sn * sn)
        val rho = airy.a * F0 * (1 - airy.e2) / (1 - airy.e2 * sn * sn).pow(1.5)
        val eta2 = nu / rho - 1
        val dl = lam - lam0
        val i = meridian(phi) + N0
        val ii = nu / 2 * sn * cs
        val iii = nu / 24 * sn * cs.pow(3) * (5 - t * t + 9 * eta2)
        val iiia = nu / 720 * sn * cs.pow(5) * (61 - 58 * t * t + t.pow(4))
        val iv = nu * cs
        val v = nu / 6 * cs.pow(3) * (nu / rho - t * t)
        val vi = nu / 120 * cs.pow(5) * (5 - 18 * t * t + t.pow(4) + 14 * eta2 - 58 * t * t * eta2)
        return Pair(E0 + iv * dl + v * dl.pow(3) + vi * dl.pow(5), i + ii * dl.pow(2) + iii * dl.pow(4) + iiia * dl.pow(6))
    }

    private fun unproject(e: Double, n: Double): Pair<Double, Double> {
        var phi = (n - N0) / (airy.a * F0) + phi0
        var m = meridian(phi)
        var guard = 0
        while (abs(n - N0 - m) >= 0.00001 && guard++ < 20) {
            phi += (n - N0 - m) / (airy.a * F0)
            m = meridian(phi)
        }
        val sn = sin(phi); val cs = cos(phi); val t = tan(phi); val sec = 1 / cs
        val nu = airy.a * F0 / sqrt(1 - airy.e2 * sn * sn)
        val rho = airy.a * F0 * (1 - airy.e2) / (1 - airy.e2 * sn * sn).pow(1.5)
        val eta2 = nu / rho - 1
        val vii = t / (2 * rho * nu)
        val viii = t / (24 * rho * nu.pow(3)) * (5 + 3 * t * t + eta2 - 9 * t * t * eta2)
        val ix = t / (720 * rho * nu.pow(5)) * (61 + 90 * t * t + 45 * t.pow(4))
        val x = sec / nu
        val xi = sec / (6 * nu.pow(3)) * (nu / rho + 2 * t * t)
        val xii = sec / (120 * nu.pow(5)) * (5 + 28 * t * t + 24 * t.pow(4))
        val xiia = sec / (5040 * nu.pow(7)) * (61 + 662 * t * t + 1320 * t.pow(4) + 720 * t.pow(6))
        val de = e - E0
        return Pair(phi - vii * de.pow(2) + viii * de.pow(4) - ix * de.pow(6),
            lam0 + x * de - xi * de.pow(3) + xii * de.pow(5) - xiia * de.pow(7))
    }
}
