package tinkersnook.wisian.engine

import kotlin.math.PI
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Keeps the fast shaking of an accelerometer signal and drops slow movement. A second-order Butterworth
 * high-pass at [cutoffHz]: road and path vibration is well above it, while a hand or body moving
 * up and down is below it. Safe at any sample rate; the coefficients follow the time between samples.
 */
class ShakeFilter(private val cutoffHz: Double = 5.0) {
    private var designDt = 0.0
    private var b0 = 0.0
    private var b1 = 0.0
    private var b2 = 0.0
    private var a1 = 0.0
    private var a2 = 0.0
    private var x1 = 0.0
    private var x2 = 0.0
    private var y1 = 0.0
    private var y2 = 0.0
    private var lastT = Double.NaN

    /** The fast part of [x], a sample taken at time [t] (seconds). The first sample, and the first after a gap, gives 0. */
    fun apply(t: Double, x: Double): Double {
        val dt = t - lastT
        lastT = t
        if (dt.isNaN() || dt <= 0.0 || dt > 0.5) {
            x1 = x; x2 = x; y1 = 0.0; y2 = 0.0
            return 0.0
        }
        if (designDt == 0.0 || dt > designDt * 1.25 || dt < designDt * 0.8) design(dt)
        val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
        x2 = x1; x1 = x
        y2 = y1; y1 = y
        return y
    }

    private fun design(dt: Double) {
        designDt = dt
        val k = tan(PI * cutoffHz * dt)
        val q = sqrt(2.0)
        val n = 1.0 / (1.0 + q * k + k * k)
        b0 = n; b1 = -2.0 * n; b2 = n
        a1 = 2.0 * (k * k - 1.0) * n
        a2 = (1.0 - q * k + k * k) * n
    }

    fun reset() {
        lastT = Double.NaN
        designDt = 0.0
        x1 = 0.0; x2 = 0.0; y1 = 0.0; y2 = 0.0
    }
}
