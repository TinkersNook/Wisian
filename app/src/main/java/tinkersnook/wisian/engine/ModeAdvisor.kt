package tinkersnook.wisian.engine

/**
 * Notices a travel mode that no longer fits: walking while in Bike mode, or cycling while in Foot mode.
 * A change of mode needs a stop, so an offer is only made soon after moving off again.
 * Fed accelerometer samples and satellite speeds on one clock, in seconds. It only suggests; the mode is the user's choice.
 */
class ModeAdvisor(initial: Mode) {
    /** The mode to offer, or null. */
    var suggestion: Mode? = null
        private set

    private var mode = initial
    private var cameFromBike = false
    private val steps = StepDetector()
    private val window = ArrayDeque<Pair<Double, Boolean>>()   // time, whether that moment fitted the other mode
    private var contrarySince = Double.NaN
    private var quietUntil = Double.NEGATIVE_INFINITY
    private var armed = true                                    // false after "Not now" until the evidence has stopped once
    private var refusedRide = false                             // "Not now" to cycling by someone who has not been on a bike: likely a passenger
    private var lastT = 0.0
    private var stopped = true
    private var movedOffAt = 0.0

    fun setMode(m: Mode) {
        if (m == mode) return
        cameFromBike = mode == Mode.BIKE && m == Mode.FOOT
        mode = m
        clear()
        armed = true
        refusedRide = false
        quietUntil = Double.NEGATIVE_INFINITY
    }

    fun accel(t: Double, a: DoubleArray) {
        if (mode == Mode.BIKE || mode == Mode.FOOT) steps.update(t, a)
    }

    /** A satellite fix good enough to trust its speed. */
    fun fix(t: Double, speedMps: Double) {
        lastT = t
        if (speedMps < STOP_SPEED) {
            stopped = true
            window.clear()
            if (suggestion == Mode.BIKE) withdrawIfLasting(t, true)   // standing is not cycling
            return
        }
        if (stopped) {
            stopped = false
            movedOffAt = t
        }
        val walking = mode == Mode.BIKE && speedMps in WALK_SPEED && steps.cadence(t) in WALK_CADENCE
        // Faster than a walking rhythm with a run's bounce is a runner, not a rider.
        val riding = mode == Mode.FOOT && !refusedRide && steps.cadence(t) <= RUN_CADENCE &&
            speedMps in (if (cameFromBike) RIDE_SPEED else RIDE_SPEED_UNPROMPTED)
        val match = walking || riding
        if (window.isNotEmpty() && t - window.last().first > MAX_GAP_S) window.clear()
        window.addLast(t to match)
        val need = if (mode == Mode.BIKE) WALK_FOR_S else RIDE_FOR_S
        while (window.size > 1 && t - window[1].first >= need) window.removeFirst()
        val full = t - window.first().first >= need
        val share = window.count { it.second }.toDouble() / window.size

        if (full && share <= 0.2) armed = true
        if (suggestion == null) {
            if (armed && t >= quietUntil && t - movedOffAt <= AFTER_STOP_S && full && share >= 0.8) suggestion = if (mode == Mode.BIKE) Mode.FOOT else Mode.BIKE
            return
        }
        // Withdrawn once the speed has said otherwise for a while: riding off again, or stopping.
        val contrary = if (suggestion == Mode.FOOT) speedMps > RIDE_SPEED.start else speedMps < WALK_SPEED.endInclusive
        withdrawIfLasting(t, contrary)
    }

    private fun withdrawIfLasting(t: Double, contrary: Boolean) {
        if (!contrary) contrarySince = Double.NaN
        else if (contrarySince.isNaN()) contrarySince = t
        else if (t - contrarySince >= WITHDRAW_S) clear()
    }

    /** "Not now": silent for a while, and until this spell is over. */
    fun dismiss() {
        if (suggestion == Mode.BIKE && !cameFromBike) refusedRide = true
        clear()
        armed = false
        quietUntil = lastT + QUIET_S
    }

    private fun clear() {
        suggestion = null
        window.clear()
        contrarySince = Double.NaN
    }

    private companion object {
        val WALK_SPEED = 0.6..2.2          // m/s, about 1.3 to 5 mph
        val RIDE_SPEED = 3.0..12.0         // m/s, about 7 to 27 mph, after being on the bike
        val RIDE_SPEED_UNPROMPTED = 3.5..9.0   // about 8 to 20 mph, when not: narrower, to leave vehicles out
        const val RUN_CADENCE = 2.4        // steps per second
        val WALK_CADENCE = 1.3..2.6        // steps per second
        const val WALK_FOR_S = 5.0
        const val RIDE_FOR_S = 4.0
        const val WITHDRAW_S = 6.0
        const val QUIET_S = 300.0
        const val MAX_GAP_S = 5.0
        const val STOP_SPEED = 0.6         // m/s
        const val AFTER_STOP_S = 60.0      // how long after moving off a change is looked for
    }
}
