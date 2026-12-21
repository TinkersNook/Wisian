package tinkersnook.wisian.engine

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Detects walking steps from accelerometer samples, whatever angle the phone is held at.
 *
 * Gravity is tracked with a slow low-pass filter; the acceleration along it, minus gravity,
 * is the vertical bounce of walking. Steps are peaks in that bounce, at least [MIN_INTERVAL_S]
 * apart. Cadence is the steps per second of the most recent regular burst of steps. A burst must hold at least
 * [MIN_BURST_STEPS] steps whose strides are even to within [MAX_IRREGULARITY], and walking rates stop at [WALK_MAX_CADENCE_HZ]:
 * faster than that only counts when the bounce is as big as a run's, so a phone tilted, rocked or tapped by hand is not read as steps.
 */
class StepDetector {
    var stepCount = 0
        private set

    /** Time of the latest step, or negative infinity before the first. */
    var lastStepTime = Double.NEGATIVE_INFINITY
        private set

    private var gravity: DoubleArray? = null
    private var lastT = Double.NaN
    private var smooth = 0.0
    private var prev1 = 0.0
    private var prev2 = 0.0
    private var prevT = 0.0
    private val recent = ArrayDeque<Double>()
    private val recentPeaks = ArrayDeque<Double>()

    fun reset() {
        stepCount = 0
        lastStepTime = Double.NEGATIVE_INFINITY
        gravity = null
        lastT = Double.NaN
        smooth = 0.0
        prev1 = 0.0
        prev2 = 0.0
        recent.clear()
        recentPeaks.clear()
    }

    /** Feed one accelerometer sample (m/s^2, device frame). Returns true if a step was detected. */
    fun update(t: Double, a: DoubleArray): Boolean {
        val dt = if (lastT.isNaN()) 0.02 else (t - lastT).coerceIn(0.002, 0.2)
        lastT = t

        val g = gravity ?: a.copyOf().also { gravity = it }
        val ag = dt / (GRAVITY_TAU_S + dt)
        for (i in 0..2) g[i] += ag * (a[i] - g[i])
        val gn = sqrt(g[0] * g[0] + g[1] * g[1] + g[2] * g[2])
        if (gn < 1.0) return false
        val vertical = (a[0] * g[0] + a[1] * g[1] + a[2] * g[2]) / gn - gn

        smooth += (1.0 - exp(-2.0 * PI * SMOOTH_HZ * dt)) * (vertical - smooth)

        // A peak is a sample higher than both neighbours; it is judged one sample late.
        var step = false
        if (prev1 > prev2 && prev1 >= smooth && prev1 > PEAK_THRESHOLD && prevT - lastStepTime >= MIN_INTERVAL_S) {
            lastStepTime = prevT
            stepCount++
            recent.addLast(prevT)
            recentPeaks.addLast(prev1)
            while (recent.size > 8) { recent.removeFirst(); recentPeaks.removeFirst() }
            step = true
        }
        prev2 = prev1
        prev1 = smooth
        prevT = t
        return step
    }

    /** Steps per second over the latest regular burst, or 0.0 when not walking. */
    fun cadence(now: Double): Double {
        if (now - lastStepTime > WALKING_TIMEOUT_S) return 0.0
        val first = recent.indexOfFirst { now - it <= BURST_WINDOW_S }
        if (first < 0) return 0.0
        val times = recent.drop(first)
        if (times.size < MIN_BURST_STEPS) return 0.0
        // A foot's step and the other's are rarely alike when the phone is in a pocket, so the time of two steps (a stride) is judged, not of one.
        val gaps = times.zipWithNext { a, b -> b - a }
        val strides = (0 until gaps.size - 1).filter { gaps[it] in MIN_INTERVAL_S..MAX_INTERVAL_S && gaps[it + 1] in MIN_INTERVAL_S..MAX_INTERVAL_S }
            .map { gaps[it] + gaps[it + 1] }
        if (strides.size < MIN_BURST_STEPS - 2) return 0.0
        if (strides.max() / strides.min() > MAX_IRREGULARITY) return 0.0
        val hz = 2.0 / strides.sorted()[strides.size / 2]
        if (hz > WALK_MAX_CADENCE_HZ && recentPeaks.drop(first).average() < RUN_MIN_PEAK) return 0.0
        return hz.coerceIn(MIN_CADENCE_HZ, MAX_CADENCE_HZ)
    }

    companion object {
        const val GRAVITY_TAU_S = 1.0
        const val SMOOTH_HZ = 3.5
        const val PEAK_THRESHOLD = 0.7      // m/s^2 of vertical bounce
        const val MIN_INTERVAL_S = 0.30
        const val MAX_INTERVAL_S = 1.0
        const val WALKING_TIMEOUT_S = 1.0   // no step for this long means stopped
        const val BURST_WINDOW_S = 3.5
        const val MIN_BURST_STEPS = 5
        const val MAX_IRREGULARITY = 1.3    // longest stride (two steps) over shortest within a burst
        const val WALK_MAX_CADENCE_HZ = 2.4 // above this only a run's big bounce counts
        const val RUN_MIN_PEAK = 6.0        // m/s^2 mean bounce of a run's steps
        const val MIN_CADENCE_HZ = 1.0
        const val MAX_CADENCE_HZ = 3.0
    }
}
