package tinkersnook.wisian.engine

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Starter dead-reckoning engine, a Kotlin port of the tested Python core.
 *
 * Not a Kalman filter. Integrates the gyro rate about the vertical, a speed source and
 * a gravity-aligned heading, grows an estimated-error radius with distance travelled, and
 * accepts user-confirmed or GNSS position fixes. The device may be mounted at any angle.
 * Units: SI; lat/lon in degrees; time in seconds; magnetic field in microtesla.
 */

object Geo {
    const val EARTH_R = 6371000.0

    /** Metres east (first) and north (second) of the origin. */
    fun llToXy(lat: Double, lon: Double, lat0: Double, lon0: Double): Pair<Double, Double> {
        val y = Math.toRadians(lat - lat0) * EARTH_R
        val x = Math.toRadians(lon - lon0) * EARTH_R * cos(Math.toRadians(lat0))
        return Pair(x, y)
    }

    fun xyToLl(x: Double, y: Double, lat0: Double, lon0: Double): Pair<Double, Double> {
        val lat = lat0 + Math.toDegrees(y / EARTH_R)
        val lon = lon0 + Math.toDegrees(x / (EARTH_R * cos(Math.toRadians(lat0))))
        return Pair(lat, lon)
    }
}

enum class Mode(val driftFraction: Double) {
    // Error growth as a fraction of distance travelled. Hypotheses; tune from test data.
    FOOT(0.06), HORSE(0.06), BIKE(0.04), CAR(0.03), BUS(0.03), TRAIN(0.03);

    /** True when speed comes from the rider's or walker's own gait (steps or hoofbeats) rather than a vehicle. */
    val gaitBased: Boolean get() = this == FOOT || this == HORSE
}

enum class SensorKind { IMU, MAG, BARO, GNSS, SPEED, CELL }
enum class SpeedSource { NONE, SENSOR, HOLD, GNSS, STEPS, VIBRATION }
enum class HeadingSource { NONE, USER, COMPASS, GNSS }

/** What taught the phone-to-travel offset: the travel direction on GNSS, or (later) the road a track was matched to without it. */
enum class OffsetSource { GPS, DEAD_RECKONING }

/** The single status shown to the user. Highest in this list that applies wins. */
enum class NavState { NO_START, RECALIBRATE, DEAD_RECKONING, GNSS }

private fun norm(v: DoubleArray) = sqrt(v.sumOf { it * it })
private fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
private fun cross(a: DoubleArray, b: DoubleArray) = doubleArrayOf(
    a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]
)

private fun <T> ArrayDeque<T>.pushCapped(item: T, cap: Int) {
    addLast(item)
    while (size > cap) removeFirst()
}

private fun mean(items: Collection<DoubleArray>): DoubleArray {
    val m = DoubleArray(3)
    for (v in items) for (i in 0..2) m[i] += v[i]
    for (i in 0..2) m[i] /= items.size.toDouble()
    return m
}

/** Hard-iron offsets and per-axis scale for the magnetometer (microtesla). */
class MagCal {
    var offset = doubleArrayOf(0.0, 0.0, 0.0)
    var half = doubleArrayOf(1.0, 1.0, 1.0)   // half the min-to-max range seen on each axis
    var ok = false
    var rating = "none"

    val field: Double get() = half.sum() / 3.0

    fun apply(m: DoubleArray): DoubleArray {
        val f = field
        return DoubleArray(3) { (m[it] - offset[it]) * f / half[it] }
    }

    companion object {
        const val MIN_HALF_RANGE = 8.0   // an axis that moved less than this was not exercised
        const val MIN_SAMPLES = 200
    }
}

@Suppress("ArrayInDataClass")   // stepLearned is only read, never compared
data class Status(
    val state: NavState,
    val lat: Double = 0.0,
    val lon: Double = 0.0,
    val errM: Double = 0.0,
    val needRecal: Boolean = false,
    val fromNetwork: Boolean = false,   // still on the position taken from the mobile network
    val quality: String = "-",
    val message: String = "",
    val speed: Double = 0.0,
    val speedSource: SpeedSource = SpeedSource.NONE,
    val headingDeg: Double = 0.0,
    val headingSource: HeadingSource = HeadingSource.NONE,
    val distSinceFixM: Double = 0.0,
    val secsSinceFix: Double? = null,
    val relAltM: Double? = null,
    val stationary: Boolean = false,
    val compassDeg: Double? = null,
    val compassQuality: String = "",
    val magCalRating: String = "none",
    val stepCount: Int = 0,
    val stepLearned: DoubleArray = doubleArrayOf(Double.NaN, Double.NaN, Double.NaN),
    val x: Double = 0.0,
    val y: Double = 0.0,
    val coarseSecs: Double? = null,       // seconds since a mobile-network fix last corrected the position
    val speedGuess: Boolean = false,      // speed is read from the built-in table and has never been calibrated
    val matchKind: String? = null,        // kind of map way the position is snapped to, while it is
)

class NavCore(initialMode: Mode = Mode.CAR) {
    /** Changing mode restarts step counting; on foot, speed comes from steps instead of GNSS. */
    var mode: Mode = initialMode
        set(value) {
            if (value != field) {
                field = value
                steps.reset()
                if (offsetKnown) keptOffset(value)?.let { compassOffset = it; offsetLearned = false; offsetKept = true }
                trackerRoads()
                if (speedSrc == SpeedSource.STEPS) {
                    speed = 0.0
                    speedSrc = SpeedSource.NONE
                }
            }
        }

    val steps = StepDetector()

    /** Starting step length in metres, used until a pace has been learned from GNSS. */
    var stepLengthM = 0.70

    /** Learn step length from GNSS speed while satellites are good (on foot). */
    var learnStepLength = true
    private val learnedFoot = DoubleArray(3) { Double.NaN }    // slow, medium, fast walking
    private val learnedHorse = DoubleArray(3) { Double.NaN }   // slow, medium, fast paces of a horse
    private val learnedStep: DoubleArray get() = if (mode == Mode.HORSE) learnedHorse else learnedFoot
    private val stepRange: ClosedFloatingPointRange<Double> get() = if (mode == Mode.HORSE) 0.2..3.0 else 0.4..1.2

    /** Learned step lengths for slow, medium and fast paces on foot or, with [horse], on horseback; NaN until learned. */
    fun learnedStepLengths(horse: Boolean = false): DoubleArray = (if (horse) learnedHorse else learnedFoot).copyOf()

    /** Forget the learned step lengths, so the starting value is used again until new ones are learned. */
    fun clearLearnedStepLengths() {
        for (i in 0..2) { learnedFoot[i] = Double.NaN; learnedHorse[i] = Double.NaN }
    }

    /** Restore previously learned step lengths (slow, medium, fast); NaN or out-of-range values are ignored. */
    fun restoreLearnedStepLengths(values: DoubleArray, horse: Boolean = false) {
        val target = if (horse) learnedHorse else learnedFoot
        val range = if (horse) 0.2..3.0 else 0.4..1.2
        for (i in 0..2) if (i < values.size && values[i] in range) target[i] = values[i]
    }

    private fun paceBin(cadenceHz: Double) = when {
        cadenceHz < PACE_SLOW_MAX_HZ -> 0
        cadenceHz < PACE_MEDIUM_MAX_HZ -> 1
        else -> 2
    }

    private fun stepLengthAt(cadenceHz: Double): Double {
        val learned = learnedStep[paceBin(cadenceHz)]
        return if (learned.isNaN()) stepLengthM else learned
    }
    val use = SensorKind.entries.associateWith { true }.toMutableMap()
    var recalThresholdM = 50.0
    var declinationDeg = 0.0     // degrees east of true north; look it up for your area
    var magCal = MagCal()

    /** Device axis whose direction the compass reports: 0 = X (right edge), 1 = Y (top edge). */
    var compassAxis = 1

    private var origin: Pair<Double, Double>? = null
    private var x = 0.0
    private var y = 0.0
    private var heading = 0.0               // radians clockwise from north (direction of travel)
    private var speed = 0.0
    private var speedSrc = SpeedSource.NONE
    private var errAtFix = 0.0
    private var dist = 0.0                  // metres since the last fix
    private var err = 0.0
    private var speedErr = 0.0             // error from not knowing the speed, grows while the vehicle may be moving
    private var stillSince: Double? = null
    private var vehicleStill = false        // bike, car, bus: the IMU has been dead still for a few seconds
    private var quality = "-"
    private var message = ""
    private val gyroBias = DoubleArray(3)
    private var t: Double? = null
    private var tFix: Double? = null
    private var tGnss: Double? = null
    private var stillRun = false      // consecutive GNSS fixes taken while the phone was still
    private var stillVar = 0.0        // variance (m²) of the position averaged over that run
    private var roughStart = false   // the position came from the mobile network, so its roughness is expected until GNSS arrives
    private var tSpeed: Double? = null
    private var gnssSpeed = 0.0
    private var p0: Double? = null
    private var relAlt: Double? = null
    private val win = ArrayDeque<DoubleArray>()      // gx, gy, gz, |a|
    private val accBuf = ArrayDeque<DoubleArray>()
    private val vibWin = ArrayDeque<Double>()            // fast shaking of the accelerometer magnitude over the last ~2 s
    private val shakeFilter = ShakeFilter()              // drops slow movement (a hand moving up and down) before the shaking is measured
    private var vibCount = 0
    private var vibStd = 0.0                             // its standard deviation: how hard the phone is shaking
    private val gyroSq = ArrayDeque<Double>()            // squared turning rate over the same window
    private var rotRms = 0.0                             // how fast the phone is being turned, rad/s: a hand tilting or rocking it, not a mounted bike
    private val vibTrain = ArrayDeque<DoubleArray>()     // (ln shaking, GNSS speed) at accepted fixes
    private var vibModelAt = Double.NEGATIVE_INFINITY
    private var vibCentres = DoubleArray(0)
    private var vibSpeeds = DoubleArray(0)
    private var savedCentres = DoubleArray(0)            // table kept from an earlier ride
    private var savedSpeeds = DoubleArray(0)
    private var vibFromSaved = false
    private var vibFromDefault = false

    // Speed scale (bike): a correction to the speed read from shaking, learned per mode. Whenever a good fix ends a
    // stretch of dead reckoning, the true distance from where the stretch began is compared with the one the engine
    // had worked out, and the scale moves towards the ratio. [scale, uncertainty]; uncertainty 0 means not calibrated.
    private val speedScales = HashMap<Mode, DoubleArray>()
    var learnSpeedScale = true
    private var stretchX = 0.0
    private var stretchY = 0.0
    private var drDx = 0.0
    private var drDy = 0.0
    private var stretchDist = 0.0
    private var scalableDist = 0.0
    private var tCoarse: Double? = null

    // ---- matching to the map's ways ----
    /** Snap the position and heading to roads and paths from the map while GNSS is out. */
    var roadMatching = true
    /** While satellites are good: 0 shows the fix as it is, 1 snaps it to a way only when it is sure, 2 snaps it whenever a way fits. */
    var gnssSnap = 1
    private val matcher = MapMatcher()
    private val traceSnap = TraceSnapper(matcher)
    private var fixAccM = 0.0                  // accuracy, course and speed of the fix last used
    private var fixCourse = 0.0
    private var fixSpeed = 0.0
    private var snapX = 0.0                    // the fix put on a way, and the fix it came from
    private var snapY = 0.0
    private var snapRawX = 0.0
    private var snapRawY = 0.0
    private var snapAt = Double.NEGATIVE_INFINITY
    private var snapWay = -1L
    private var snapHits = 0
    private var pendingWays: List<RoadWay>? = null
    private var tMatchStep = Double.NEGATIVE_INFINITY
    private val pathTracker = PathTracker()                // follows the map's roads with many hypotheses when there is no GNSS
    private var roadWays: List<RoadWay>? = null            // the ways last loaded, kept to rebuild the tracker's roads
    private var tTrackStep = Double.NEGATIVE_INFINITY
    private var trackerConfident = false                   // the hypotheses agree: the tracker, not the single-way matcher, steers
    private var offsetKept = false                         // the offset in use was kept from an earlier ride
    private var tMatched = Double.NEGATIVE_INFINITY
    private var matchedKind: String? = null
    private var mmWay = -1L
    private var mmHits = 0
    private var mmRun = 0.0                    // metres along the way with a steady bearing
    private var mmBearing = 0.0
    private val magBuf = ArrayDeque<DoubleArray>()
    private val magOkHist = ArrayDeque<Boolean>()
    private var calSamples: MutableList<DoubleArray>? = null
    private var headingSrc = HeadingSource.NONE
    private var rejects = 0
    private val track = ArrayDeque<DoubleArray>()   // recent accepted fixes: time, x, y (on foot only)
    private val magEma = DoubleArray(3)             // smoothed magnetometer reading
    private var magEmaValid = false
    private var magRefStrength = 0.0                // slow average of the field strength
    private var lastMagTime = 0.0
    private var compassOffset = 0.0                 // direction of travel minus phone azimuth, radians
    private var offsetKnown = false
    private var offsetLearned = false                   // the offset came from travel or a typed heading this ride, not a default or a kept one
    private val offsetByMode = HashMap<Pair<Mode, OffsetSource>, Double>()   // offsets learned or kept from earlier rides, radians
    private var pendingOffsetHeading: Double? = null

    /** On foot: take the walking direction from the step-by-step acceleration, whatever way the phone is carried. */
    var usePdrHeading = true
    var useVibrationSpeed = true         // bike: estimate speed from how hard the phone shakes when GNSS is lost
    var useCompassNudge = true
    var useBikeCompass = true            // bike: pull the gyro heading gently towards the compass
    private val horiz = ArrayDeque<DoubleArray>()          // recent horizontal acceleration: time, east, north
    private val gaitBuf = ArrayDeque<DoubleArray>()        // recent acceleration for the step rhythm: time, up, east, north
    private var gaitDisagree = 0                           // consecutive updates in which the step rhythm points against the heading
    private val gravityHistory = ArrayDeque<DoubleArray>() // time and unit gravity vector (device frame), every 0.25 s
    private var lastGravitySample = Double.NEGATIVE_INFINITY
    private var lastPdrUpdate = Double.NEGATIVE_INFINITY
    private var attitudeFrozenUntil = Double.NEGATIVE_INFINITY
    private var lastTime = 0.0

    // ---- helpers -------------------------------------------------------
    private fun drift(): Double {
        val frac = mode.driftFraction
        return when (speedSrc) {
            SpeedSource.HOLD, SpeedSource.GNSS -> frac * HOLD_SPEED_PENALTY
            SpeedSource.VIBRATION -> max(frac, scaleSigma().takeIf { it > 0.0 } ?: vibSourceSigma())
            else -> frac
        }
    }

    private fun scaleNow() = speedScales[mode]?.get(0) ?: 1.0
    private fun scaleSigma() = speedScales[mode]?.get(1) ?: 0.0

    /** Relative uncertainty of the speed from shaking, by where its table came from. */
    private fun vibSourceSigma() =
        if (vibFromDefault) VIB_DRIFT_DEFAULT_FRACTION else if (vibFromSaved) VIB_DRIFT_SAVED_FRACTION else VIB_DRIFT_FRACTION

    private fun startStretch(sx: Double, sy: Double) {
        stretchX = sx
        stretchY = sy
        drDx = 0.0
        drDy = 0.0
        stretchDist = 0.0
        scalableDist = 0.0
    }

    /** A good fix at ([fx], [fy]) ends the stretch of dead reckoning: move the speed scale towards what it showed. */
    private fun calibrateFromFix(fx: Double, fy: Double, accuracyM: Double) {
        if (!learnSpeedScale || mode != Mode.BIKE) return   // on foot the step length is learned from GNSS; car and bus read a speed sensor or hold GNSS speed
        val drChord = hypot(drDx, drDy)
        val trueChord = hypot(fx - stretchX, fy - stretchY)
        val minM = CAL_MIN_M
        if (scalableDist < minM || scalableDist < 0.7 * stretchDist) return
        if (drChord < minM * 0.7 || trueChord < minM * 0.4 || accuracyM > 0.3 * trueChord) return
        val ratio = (trueChord / drChord).coerceIn(0.4, 2.5)
        val prior = scaleSigma().takeIf { it > 0.0 } ?: vibSourceSigma()
        val noise2 = CAL_HEADING_NOISE * CAL_HEADING_NOISE + (accuracyM / trueChord) * (accuracyM / trueChord)
        val gain = prior * prior / (prior * prior + noise2)
        val scale = (scaleNow() * exp(gain * ln(ratio))).coerceIn(0.4, 2.5)
        speedScales[mode] = doubleArrayOf(scale, max(CAL_SIGMA_FLOOR, prior * sqrt(1.0 - gain)))
    }

    /** The speed scales learned so far, by mode: (scale, uncertainty). */
    fun speedScaleState(): Map<Mode, Pair<Double, Double>> = speedScales.mapValues { Pair(it.value[0], it.value[1]) }

    fun restoreSpeedScale(m: Mode, scale: Double, sigma: Double) {
        if (scale in 0.4..2.5 && sigma > 0.0) speedScales[m] = doubleArrayOf(scale, sigma)
    }

    fun clearSpeedScales() = speedScales.clear()

    /**
     * A mobile-network position (no Wi-Fi) with its stated accuracy, for when GNSS is out. It is blended with the
     * estimate by inverse variance, so it only pulls the position once dead reckoning has drifted further than the
     * fix is good for, and it bounds the error to about its own accuracy. Ignored while GNSS is good, when the
     * estimate is already better, or when it is far from the estimate. Fixes from one cell agree with each other, so
     * they are taken at most every [COARSE_EVERY_S], and the error after one is never below [COARSE_FLOOR] of its stated accuracy.
     */
    fun updateCoarseFix(now: Double, lat: Double, lon: Double, accuracyM: Double): Boolean {
        decisionErrBefore = err
        if (use[SensorKind.CELL] != true) return decide("cell_off", false)
        val o = origin ?: return decide("no_start", false)
        if (accuracyM <= 0.0 || accuracyM > COARSE_MAX_ACCURACY_M) return decide("accuracy_range", false)
        tick(now)
        if (tGnss?.let { now - it < GNSS_RECENT_S } == true) return decide("gnss_recent", false)
        if (tCoarse?.let { now - it < COARSE_EVERY_S } == true) return decide("too_soon", false)
        val (fx, fy) = Geo.llToXy(lat, lon, o.first, o.second)
        val e2 = err * err
        val a2 = accuracyM * accuracyM
        if (hypot(fx - x, fy - y) > 3.0 * sqrt(e2 + a2)) return decide("far", false)
        val gain = e2 / (e2 + a2)
        if (gain < 0.02) return decide("no_gain", false)
        x += gain * (fx - x)
        y += gain * (fy - y)
        errAtFix = max(sqrt(e2 * a2 / (e2 + a2)), COARSE_FLOOR * accuracyM)
        err = errAtFix
        dist = 0.0
        speedErr = 0.0
        tCoarse = now
        return decide("blended", true)
    }

    /** The ways of the map around the position, replacing the previous set. Kept until an origin exists. */
    fun setRoadWays(ways: List<RoadWay>) {
        roadWays = ways
        val o = origin
        if (o == null) pendingWays = ways else { matcher.setWays(ways, o.first, o.second); traceSnap.reset(); trackerRoads() }
    }

    /** Every mode that travels along the map's roads and paths; a train follows its own track data. */
    private fun followsNetwork() = mode != Mode.TRAIN

    /** Gives the tracker the roads for the travel mode, or nothing when it is not used for it. */
    private fun trackerRoads() {
        val w = roadWays; val o = origin
        if (w == null || o == null || !followsNetwork()) { dropTracker(); return }
        pathTracker.setNetwork(w, o.first, o.second, mode)
    }

    private fun dropTracker() {
        if (pathTracker.active) pathTracker.stop()
        trackerConfident = false
    }

    /** How many ways are loaded for matching. */
    fun roadWayCount(): Int = matcher.wayCount

    private var mmTravel = 0.0    // metres travelled since the last confirmed match

    private fun mapMatchReset() {
        mmWay = -1L
        mmHits = 0
        mmRun = 0.0
        matcher.remember(-1L)
    }

    /**
     * Once a second while GNSS is out and the vehicle is moving: if the position and heading fit one way of the map,
     * pull the position across to it (along-the-way position is left alone) and, on a straight stretch, turn the heading
     * toward the way's bearing. Open ground matches nothing and changes nothing.
     */
    private fun mapMatchStep(now: Double) {
        if (!roadMatching || origin == null || matcher.wayCount == 0) return
        if (trackerConfident) { mapMatchReset(); return }
        if (now - tMatchStep < MM_EVERY_S) return
        tMatchStep = now
        val gnssRecent = tGnss?.let { now - it < GNSS_RECENT_S } == true
        if (gnssRecent || headingSrc == HeadingSource.NONE || speed < MM_MIN_SPEED || vehicleStill) {
            mapMatchReset()
            return
        }
        mmTravel += speed * MM_EVERY_S
        val m = matcher.match(x, y, heading, err.coerceIn(MM_MIN_SIGMA_M, MM_MAX_SIGMA_M), MM_HEAD_SIGMA, mode, mmTravel)
        if (m == null) {
            mapMatchReset()
            return
        }
        if (m.wayId != mmWay) {
            mmWay = m.wayId
            mmHits = 0
            mmRun = 0.0
            mmBearing = m.bearing
        }
        mmHits++
        if (MapMatcher.undirectedDiff(m.bearing, mmBearing) > MM_STRAIGHT_TOL) mmRun = 0.0 else mmRun += speed * MM_EVERY_S
        mmBearing = m.bearing
        matcher.remember(m.wayId)
        if (mmHits < MM_CONFIRM) return
        mmTravel = 0.0
        val g = MM_POS_GAIN * m.posterior
        x += g * (m.snapX - x)
        y += g * (m.snapY - y)
        if (mmRun >= MM_STRAIGHT_M && abs(m.headingDiff) < MM_HEAD_MAX) {
            val turn = (m.headingDiff * MM_HEAD_GAIN).coerceIn(-MM_HEAD_STEP, MM_HEAD_STEP)
            heading = (heading - turn).mod(2 * PI)
        }
        tMatched = now
        matchedKind = m.kind.name
    }

    /**
     * Once a second while GNSS is out and a bike, car or bus is moving: the road tracker follows the roads of the map with
     * many hypotheses. When they agree it sets the position and its error, and trims the compass offset; when they do not
     * it only widens the error. GNSS coming back ends it; the next loss starts it again from the position then.
     */
    private fun trackerStep(now: Double) {
        val gnssRecent = tGnss?.let { now - it < GNSS_RECENT_S } == true
        if (!roadMatching || origin == null || !followsNetwork() || gnssRecent) { dropTracker(); return }
        if (now - tTrackStep < TRACK_EVERY_S) return
        val dt = min(2.0, now - tTrackStep)
        tTrackStep = now
        if (headingSrc == HeadingSource.NONE || vehicleStill || speed < MM_MIN_SPEED) return
        if (!pathTracker.active) {
            val offsetSd = if (offsetLearned) TRACK_OFFSET_SD_LEARNED else if (offsetKept) TRACK_OFFSET_SD_KEPT else TRACK_OFFSET_SD_UNKNOWN
            val scaleSd = if (speedSrc == SpeedSource.VIBRATION && vibFromDefault && scaleSigma() == 0.0) 0.25 else 0.15
            if (!pathTracker.start(x, y, err.coerceIn(15.0, 80.0), offsetSd, scaleSd)) return
        }
        pathTracker.step(dt, speed, heading)
        val est = pathTracker.estimate() ?: return
        trackerConfident = est.confident
        if (!est.confident) {
            errAtFix = max(errAtFix, min(est.radiusM, TRACK_MAX_ERR_M))
            return
        }
        x += TRACK_PULL * (est.x - x)
        y += TRACK_PULL * (est.y - y)
        errAtFix = max(est.radiusM, TRACK_MIN_ERR_M)
        dist = 0.0
        speedErr = 0.0
        // The cloud's own offset says how far the heading is out; turn the heading that way a little, and tell the cloud.
        val d = (-est.offsetRad * TRACK_OFFSET_GAIN).coerceIn(-TRACK_OFFSET_STEP, TRACK_OFFSET_STEP)
        heading = (heading + d).mod(2 * PI)
        pathTracker.shiftOffset(d)
        if (offsetKnown) {
            compassOffset += d
            if (est.radiusM <= TRACK_KEEP_OFFSET_M) offsetByMode[Pair(mode, OffsetSource.DEAD_RECKONING)] = compassOffset
        }
    }

    /** Advance position to time [now] using the current speed and heading. Returns the step in seconds. */
    private fun tick(now: Double): Double {
        val last = t
        if (last == null || origin == null) {
            t = now
            return 0.0
        }
        val dt = now - last
        t = now
        if (dt <= 0.0 || dt > 5.0) return 0.0
        val ts = tSpeed
        if (speedSrc == SpeedSource.SENSOR && ts != null && now - ts > SPEED_TIMEOUT_S) speedSrc = SpeedSource.HOLD
        if (mode == Mode.BIKE && useVibrationSpeed && speedSrc != SpeedSource.SENSOR && !vehicleStill &&
            !(tGnss?.let { now - it < GNSS_RECENT_S } ?: false)
        ) {
            refitVibration(now)
            vibrationSpeed()?.let { v ->
                // A phone turned hard by hand is not on a bike: its shaking says nothing of speed, so the speed is held as it is.
                if (rotRms <= VIB_ROTATION_LIMIT) speed += (shakeTarget(now, v) - speed) * min(1.0, dt)
                speedSrc = SpeedSource.VIBRATION
            }
        }
        val scalable = speedSrc == SpeedSource.VIBRATION || speedSrc == SpeedSource.STEPS
        val d = speed * dt * (if (scalable) scaleNow() else 1.0)
        x += d * sin(heading)
        y += d * cos(heading)
        drDx += d * sin(heading)
        drDy += d * cos(heading)
        stretchDist += d
        if (scalable) scalableDist += d
        dist += d
        if (!mode.gaitBased && speedSrc != SpeedSource.SENSOR && speedSrc != SpeedSource.VIBRATION && !vehicleStill) {
            speedErr += speedErrorRate(tFix?.let { now - it } ?: 0.0) * dt
        }
        err = hypot(hypot(errAtFix, drift() * dist), speedErr)
        return dt
    }

    /**
     * How fast the error grows from not knowing the speed (metres per second). Only a speed sensor (or step
     * counting on foot) knows it. A held GNSS speed goes wrong as the vehicle speeds up or slows down, so the
     * error grows as 0.15 x t^2 (from the train logs); with no speed at all the position cannot move, so it
     * grows at half the mode's top speed. It stops growing while the vehicle is dead still.
     */
    private fun speedErrorRate(sinceFixS: Double): Double {
        val vMax = maxSpeed()
        return if (speedSrc == SpeedSource.NONE) {
            0.5 * vMax
        } else {
            min(2.0 * HOLD_ACCEL_UNCERTAINTY * sinceFixS, vMax)
        }
    }

    /**
     * Bike: how hard the phone shakes rises with speed (bike log: 0.3 m/s^2 stopped, 2.6 at 1 m/s, 4.4 at 3,
     * 5.4 at 5). While GNSS is good, pairs of shaking and GNSS speed are collected; when GNSS is lost the speed
     * is read back from that table. This is what gets a ride that starts moving after a stop through a tunnel.
     */
    private fun refitVibration(now: Double) {
        if (now - vibModelAt < VIB_REFIT_S) return
        vibModelAt = now
        if (vibTrain.size < VIB_MIN_SAMPLES) {
            vibCentres = DoubleArray(0)
            return
        }
        val xs = vibTrain.map { it[0] }.sorted()
        val centres = ArrayList<Double>()
        val speeds = ArrayList<Double>()
        for (b in 0 until VIB_BINS) {
            val lo = xs[(xs.size - 1) * b / VIB_BINS]
            val hi = xs[(xs.size - 1) * (b + 1) / VIB_BINS]
            val members = vibTrain.filter { it[0] in lo..hi }
            if (members.size >= 3) {
                centres.add(members.map { it[0] }.sorted()[members.size / 2])
                speeds.add(members.map { it[1] }.sorted()[members.size / 2])
            }
        }
        for (i in 1 until speeds.size) if (speeds[i] < speeds[i - 1]) speeds[i] = speeds[i - 1]
        vibCentres = centres.toDoubleArray()
        vibSpeeds = speeds.toDoubleArray()
    }

    /**
     * The speed to move towards when GNSS is lost: the last GNSS speed at first, fading into the speed read from the
     * shaking [table] (time constant [VIB_HOLD_TAU_S]), so a surface the table was not learned on matters less in
     * the first minute. Shaking too faint to be riding means stopped. With no GNSS speed yet it is the table alone.
     * On the bike logs this beat the table alone at every length of loss from 30 s to 5 min.
     */
    private fun shakeTarget(now: Double, table: Double): Double {
        if (vibStd < VIB_STILL_STD) return 0.0
        val since = tGnss?.let { now - it } ?: return table
        val hold = exp(-max(0.0, since) / VIB_HOLD_TAU_S)
        return hold * gnssSpeed + (1.0 - hold) * table
    }

    private fun usableTable(c: DoubleArray, s: DoubleArray) =
        c.size >= 3 && c.size == s.size && s.last() - s.first() >= VIB_MIN_SPREAD_MPS

    /**
     * Speed read from the shaking table: this ride's table once it has enough GNSS pairs, otherwise the one kept
     * from an earlier ride (same bike, mount and kind of surface), otherwise a built-in table, so a ride that has
     * never had GNSS still moves; it is a rough guide until a ride on GNSS teaches this bike's own.
     */
    private fun vibrationSpeed(): Double? {
        if (vibStd <= 0.0) return null
        val live = usableTable(vibCentres, vibSpeeds)
        val saved = usableTable(savedCentres, savedSpeeds)
        val centres = if (live) vibCentres else if (saved) savedCentres else DEFAULT_VIB_CENTRES
        val speeds = if (live) vibSpeeds else if (saved) savedSpeeds else DEFAULT_VIB_SPEEDS
        vibFromSaved = !live
        vibFromDefault = !live && !saved
        val x = ln(vibStd + 1e-3)
        if (x <= centres.first()) return speeds.first()
        if (x >= centres.last()) return speeds.last()
        var i = 1
        while (centres[i] < x) i++
        val f = (x - centres[i - 1]) / max(1e-9, centres[i] - centres[i - 1])
        return speeds[i - 1] + f * (speeds[i] - speeds[i - 1])
    }

    /** This ride's shaking table (log shaking, speed), to be kept for the next ride; null until it is useful. */
    fun vibrationTable(): Pair<DoubleArray, DoubleArray>? =
        if (usableTable(vibCentres, vibSpeeds)) Pair(vibCentres.copyOf(), vibSpeeds.copyOf()) else null

    /** Restore a table kept from an earlier ride. It is used until this ride has enough GNSS pairs of its own. */
    fun restoreVibrationTable(centres: DoubleArray, speeds: DoubleArray) {
        if (usableTable(centres, speeds)) {
            savedCentres = centres.copyOf()
            savedSpeeds = speeds.copyOf()
        }
    }

    /** Forget the shaking tables (this ride's and the kept one). */
    fun clearVibrationTable() {
        vibTrain.clear()
        vibCentres = DoubleArray(0)
        vibSpeeds = DoubleArray(0)
        savedCentres = DoubleArray(0)
        savedSpeeds = DoubleArray(0)
    }

    /**
     * Bike, car, bus: a vehicle that moves always vibrates (train logs: never below 0.05 m/s^2 at 5 m/s or more),
     * so a few seconds of dead-still IMU means it has stopped. The held speed is dropped so the position stops
     * creeping, and the error stops growing.
     */
    private fun updateVehicleStill(now: Double) {
        if (mode.gaitBased || speedSrc == SpeedSource.SENSOR || win.size < 25) {
            stillSince = null
            vehicleStill = false
            return
        }
        val n = win.size.toDouble()
        val meanG = DoubleArray(3) { i -> win.sumOf { it[i] } / n }
        val stdG = DoubleArray(3) { i -> sqrt(win.sumOf { (it[i] - meanG[i]).pow(2) } / n) }
        val meanA = win.sumOf { it[3] } / n
        val stdA = sqrt(win.sumOf { (it[3] - meanA).pow(2) } / n)
        // At a crawl a hand-held phone is only a little less steady than a resting vehicle: accept a looser still there.
        val crawl = speed < SLOW_SPEED_MPS
        val accLimit = if (crawl) HELD_STILL_ACC else VEHICLE_STILL_ACC
        val gyroLimit = if (crawl) HELD_STILL_GYRO else VEHICLE_STILL_GYRO
        if (stdA < accLimit && stdG.max() < gyroLimit) {
            val since = stillSince ?: now.also { stillSince = it }
            if (now - since >= VEHICLE_STILL_S && !vehicleStill) {
                vehicleStill = true
                speed = 0.0
            }
        } else {
            stillSince = null
            vehicleStill = false
        }
    }

    private fun maxSpeed() = when (mode) {
        Mode.FOOT -> 3.0
        Mode.BIKE -> 10.0
        Mode.CAR -> 35.0
        Mode.BUS -> 30.0
        Mode.HORSE -> 15.0
        Mode.TRAIN -> 60.0
    }

    /** True once a start position has been set (by the user or from GNSS). */
    val isStarted: Boolean get() = origin != null

    /** Forgets the position, so the status reads "no start" until one is set again. */
    fun clearPosition() { origin = null; pendingWays = roadWays; matcher.clear(); traceSnap.reset(); mapMatchReset(); dropTracker() }

    fun isStationary(): Boolean {
        if (win.size < 25) return false
        val n = win.size.toDouble()
        val meanG = DoubleArray(3) { i -> win.sumOf { it[i] } / n }
        val stdG = DoubleArray(3) { i -> sqrt(win.sumOf { (it[i] - meanG[i]).pow(2) } / n) }
        val meanA = win.sumOf { it[3] } / n
        val stdA = sqrt(win.sumOf { (it[3] - meanA).pow(2) } / n)
        if (speed > 0.5) return false   // a smooth cruise looks still to an IMU; trust the speed source
        val biasOffset = norm(DoubleArray(3) { meanG[it] - gyroBias[it] })
        return stdG.max() < 0.03 && stdA < 0.25 && biasOffset < 0.05
    }

    // ---- sensor inputs -------------------------------------------------
    fun updateImu(now: Double, a: DoubleArray, g: DoubleArray) {
        val dt = tick(now)
        if (use[SensorKind.IMU] != true) return
        win.pushCapped(doubleArrayOf(g[0], g[1], g[2], norm(a)), 50)
        updateVehicleStill(now)
        accBuf.pushCapped(a.copyOf(), 50)
        vibWin.pushCapped(shakeFilter.apply(now, norm(a)), VIB_WINDOW)
        gyroSq.pushCapped(g[0] * g[0] + g[1] * g[1] + g[2] * g[2], VIB_WINDOW)
        if (++vibCount % 10 == 0 && vibWin.size >= VIB_WINDOW / 2) {
            val m = vibWin.sum() / vibWin.size
            vibStd = sqrt(vibWin.sumOf { (it - m) * (it - m) } / vibWin.size)
            rotRms = sqrt(gyroSq.sum() / max(1, gyroSq.size))
        }
        if (mode.gaitBased) {
            steps.update(now, a)
            if (usePdrHeading) trackWalkingDirection(now, a)
            val cadence = steps.cadence(now)
            speed = cadence * stepLengthAt(cadence)
            speedSrc = SpeedSource.STEPS
        }
        if (isStationary()) {
            for (i in 0..2) gyroBias[i] += 0.02 * (g[i] - gyroBias[i])   // slow auto-zero
            if (speedSrc != SpeedSource.SENSOR) speed = 0.0
        } else if (dt > 0.0 && !(mode.gaitBased && usePdrHeading && now < attitudeFrozenUntil)) {
            // Yaw rate is the gyro component along the vertical, so any mounting angle works.
            val gm = mean(accBuf)
            val gn = norm(gm)
            if (gn > 1e-6) {
                val up = doubleArrayOf(gm[0] / gn, gm[1] / gn, gm[2] / gn)
                val rateAnticlockwise = dot(doubleArrayOf(g[0] - gyroBias[0], g[1] - gyroBias[1], g[2] - gyroBias[2]), up)
                heading = (heading - rateAnticlockwise * dt).mod(2 * PI)
            }
        }
        trackerStep(now)
        mapMatchStep(now)
    }

    fun updateMag(now: Double, raw: DoubleArray) {
        tick(now)
        if (use[SensorKind.MAG] != true) return
        val samples = calSamples
        if (samples != null) {
            samples.add(raw.copyOf())
            return
        }
        val m = if (magCal.ok) magCal.apply(raw) else raw
        if (!magEmaValid) {
            for (i in 0..2) magEma[i] = m[i]
            magRefStrength = norm(m)
            magEmaValid = true
        } else {
            // Low-pass filters with fixed time constants: alpha = dt / (tau + dt), the same at any sensor rate.
            val dtm = (now - lastMagTime).coerceIn(0.001, 0.5)
            val alpha = dtm / (MAG_TAU_S + dtm)
            for (i in 0..2) magEma[i] += alpha * (m[i] - magEma[i])
            magRefStrength += dtm / (MAG_REF_TAU_S + dtm) * (norm(m) - magRefStrength)
        }
        lastMagTime = now
        if (magCal.ok) {
            magOkHist.pushCapped(abs(norm(m) / magCal.field - 1.0) <= FIELD_TOLERANCE, 20)
            magBuf.pushCapped(m, 20)
        }
        if (origin != null && use[SensorKind.IMU] == true) {
            if (mode.gaitBased || (mode == Mode.BIKE && useBikeCompass)) nudgeHeadingToCompass() else provisionalHeadingFromCompass()
        }
    }

    /**
     * Before the heading is known (no typed heading, no GNSS course yet), fill it from the compass
     * while the phone is still, assuming its top edge points the way you will travel. A GNSS course
     * replaces it as soon as you are moving. Not used once a heading has been typed or learned.
     */
    private fun provisionalHeadingFromCompass() {
        if (headingSrc != HeadingSource.NONE && headingSrc != HeadingSource.COMPASS) return
        if (!isStationary()) return
        val az = phoneAzimuth() ?: return
        heading = (az + compassOffset).mod(2 * PI)
        headingSrc = HeadingSource.COMPASS
    }

    /**
     * Azimuth of the phone's [compassAxis] in radians clockwise from true north, from gravity and
     * the smoothed magnetic field. Works while walking and without a calibration wizard, because
     * Android already corrects the magnetometer; returns null if the field looks disturbed.
     */
    private fun phoneAzimuth(): Double? {
        val axes = worldAxes() ?: return null
        val east = axes[1]
        val north = axes[2]
        return (atan2(east[compassAxis], north[compassAxis]) + Math.toRadians(declinationDeg)).mod(2 * PI)
    }

    /** Up, east and north as unit vectors in the phone's axes, or null if the field or gravity are unusable. */
    private fun worldAxes(): Array<DoubleArray>? {
        if (!magEmaValid || accBuf.size < 25 || magRefStrength <= 0.0) return null
        if (abs(norm(magEma) / magRefStrength - 1.0) > FIELD_TOLERANCE) return null
        val am = mean(accBuf)
        val an = norm(am)
        if (an < 1.0) return null
        val up = doubleArrayOf(am[0] / an, am[1] / an, am[2] / an)
        val h = cross(magEma, up)
        val hn = norm(h)
        if (hn < 1e-6 * norm(magEma)) return null
        val east = doubleArrayOf(h[0] / hn, h[1] / hn, h[2] / hn)
        return arrayOf(up, east, cross(up, east))
    }

    /**
     * Walking direction from the way the body accelerates with each step. Its horizontal acceleration
     * swings back and forth along the direction of travel, and this works wherever the phone is carried
     * (hand, pocket, bag). Gravity gives "horizontal", the compass gives the world direction. The axis is
     * known up to a 180 degree flip, which is settled by staying close to the current heading. While the
     * phone is moved to a new carrying position the heading is held, because the gyro would then be
     * turning the phone, not the walker.
     */
    private fun trackWalkingDirection(now: Double, a: DoubleArray) {
        lastTime = now
        // Has the phone's tilt changed a lot over the last second? Then it is being moved: hold the heading.
        if (now - lastGravitySample >= 0.25 && accBuf.size >= 25) {
            lastGravitySample = now
            val am = mean(accBuf)
            val an = norm(am)
            if (an > 1.0) {
                val g = doubleArrayOf(now, am[0] / an, am[1] / an, am[2] / an)
                while (gravityHistory.isNotEmpty() && now - gravityHistory.first()[0] > 1.1) gravityHistory.removeFirst()
                val old = gravityHistory.firstOrNull()
                if (old != null && now - old[0] >= 0.9) {
                    val cosAngle = (old[1] * g[1] + old[2] * g[2] + old[3] * g[3]).coerceIn(-1.0, 1.0)
                    if (acos(cosAngle) > ATTITUDE_MOVE_RAD) {
                        attitudeFrozenUntil = now + ATTITUDE_HOLD_S
                    }
                }
                gravityHistory.addLast(g)
            }
        }
        val axes = worldAxes() ?: return
        horiz.addLast(doubleArrayOf(now, dotv(a, axes[1]), dotv(a, axes[2])))
        while (horiz.isNotEmpty() && now - horiz.first()[0] > PDR_WINDOW_S) horiz.removeFirst()
        gaitBuf.addLast(doubleArrayOf(now, dotv(a, axes[0]), dotv(a, axes[1]), dotv(a, axes[2])))
        while (gaitBuf.isNotEmpty() && now - gaitBuf.first()[0] > GAIT_WINDOW_S) gaitBuf.removeFirst()
        if (now - lastPdrUpdate < PDR_UPDATE_S) return
        lastPdrUpdate = now
        if (now < attitudeFrozenUntil || headingSrc == HeadingSource.NONE || origin == null) return
        if (steps.cadence(now) <= 0.0 || horiz.size < 100) return
        checkGaitDirection(now)

        val n = horiz.size.toDouble()
        val me = horiz.sumOf { it[1] } / n
        val mn = horiz.sumOf { it[2] } / n
        var sxx = 0.0
        var syy = 0.0
        var sxy = 0.0
        for (h in horiz) {
            val e = h[1] - me
            val nn = h[2] - mn
            sxx += e * e
            syy += nn * nn
            sxy += e * nn
        }
        val trace = sxx + syy
        if (trace / n < PDR_MIN_POWER) return
        val confidence = hypot(sxx - syy, 2 * sxy) / trace
        if (confidence < PDR_MIN_CONFIDENCE) return
        val phi = 0.5 * atan2(2 * sxy, sxx - syy)                 // axis angle from east, anticlockwise
        var candidate = (PI / 2 - phi).mod(2 * PI)                // azimuth of the axis, clockwise from north
        var diff = (candidate - heading + PI).mod(2 * PI) - PI
        if (abs(diff) > PI / 2) {                                  // pick the end of the axis nearest the heading
            candidate = (candidate + PI).mod(2 * PI)
            diff = (candidate - heading + PI).mod(2 * PI) - PI
        }
        if (abs(diff) > PDR_MAX_CORRECTION_RAD) return
        heading = (heading + PDR_GAIN * confidence * diff).mod(2 * PI)
    }

    /**
     * The step rhythm tells forwards from backwards: when walking, the push forward comes a fixed part of the
     * way through each bounce (about 110 degrees later in the cycle), whichever way the walker faces. From
     * that, the direction of travel follows to within about 45 degrees. If it keeps pointing against the
     * heading, the heading has been given the wrong way round (a wrong start heading, or a turn the gyro
     * missed) and is replaced. It is used only when the rhythm is strong and clean, as it is when the phone is
     * held out in front; other ways of carrying give a different phase and are ignored.
     */
    private fun checkGaitDirection(now: Double) {
        val az = gaitAzimuth(now) ?: return    // no clear rhythm: the count carries on, not reset
        val diff = abs((az - heading + PI).mod(2 * PI) - PI)
        if (diff <= GAIT_FLIP_RAD) {
            gaitDisagree = 0
            return
        }
        gaitDisagree++
        if (gaitDisagree < GAIT_CONFIRM) return
        gaitDisagree = 0
        heading = az
        pendingOffsetHeading = heading   // the compass offset is learned again from the corrected heading
        flipsByGait++
    }

    /** Number of times the step rhythm reversed the heading (for logs and tests). */
    var flipsByGait = 0
        private set

    /** Direction of travel (radians clockwise from north) from the step rhythm, or null when it is not clear enough. */
    private fun gaitAzimuth(now: Double): Double? {
        if (gaitBuf.size < 300 || now - gaitBuf.first()[0] < GAIT_WINDOW_S - 0.5) return null
        val cadence = steps.cadence(now)
        if (cadence <= 0.0) return null
        val n = gaitBuf.size
        var mu = 0.0; var me = 0.0; var mn = 0.0
        for (g in gaitBuf) { mu += g[1]; me += g[2]; mn += g[3] }
        mu /= n; me /= n; mn /= n
        val t0 = gaitBuf.first()[0]
        var bestV = 0.0; var bu = 0.0; var bv = 0.0; var bae = 0.0; var bai = 0.0; var bne = 0.0; var bni = 0.0
        var f = cadence - 0.25
        while (f <= cadence + 0.25) {
            val w = 2 * PI * f
            var vr = 0.0; var vi = 0.0; var er = 0.0; var ei = 0.0; var nr = 0.0; var ni = 0.0
            for (g in gaitBuf) {
                val c = cos(w * (g[0] - t0))
                val sn = -sin(w * (g[0] - t0))
                val u = g[1] - mu; val e = g[2] - me; val nn = g[3] - mn
                vr += u * c; vi += u * sn; er += e * c; ei += e * sn; nr += nn * c; ni += nn * sn
            }
            val amp = hypot(vr, vi)
            if (amp > bestV) { bestV = amp; bu = vr; bv = vi; bae = er; bai = ei; bne = nr; bni = ni }
            f += 0.025
        }
        if (bestV <= 0.0) return null
        // amplitude of the horizontal swing relative to the bounce, and its phase against the bounce
        val horizAmp = sqrt(bae * bae + bai * bai + bne * bne + bni * bni)
        if (horizAmp / bestV < GAIT_MIN_RATIO) return null
        val v2 = bestV * bestV
        val rot = -Math.toRadians(GAIT_PHASE_DEG)
        val cr = cos(rot); val sr = sin(rot)
        // b = A * conj(V) / |V|^2 for east and north, then rotated by -110 degrees: real part is the forward vector
        fun part(ar: Double, ai: Double): Pair<Double, Double> {
            val re = (ar * bu + ai * bv) / v2
            val im = (ai * bu - ar * bv) / v2
            return Pair(re * cr - im * sr, re * sr + im * cr)
        }
        val e = part(bae, bai)
        val nn = part(bne, bni)
        val real = hypot(e.first, nn.first)
        val imag = hypot(e.second, nn.second)
        if (real <= 0.0 || real / hypot(real, imag) < GAIT_MIN_QUALITY) return null
        return atan2(e.first, nn.first).mod(2 * PI)
    }

    private fun dotv(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]

    /**
     * On foot, a gyro on its own drifts when the phone is held and swung in the hand. Pull the
     * heading gently towards the compass, using the learned offset between the phone's direction
     * and the direction of travel (zero until learned: the phone points the way you walk).
     */
    private fun nudgeHeadingToCompass() {
        if (!useCompassNudge && headingSrc != HeadingSource.NONE) return
        if (usePdrHeading && lastTime < attitudeFrozenUntil) return
        // With the phone upright in a pocket its top edge points at the sky, so it has no useful direction.
        val axes = worldAxes() ?: return
        if (abs(axes[0][compassAxis]) > COMPASS_AXIS_MAX_TILT) return
        val az = phoneAzimuth() ?: return
        pendingOffsetHeading?.let {
            compassOffset = (it - az + PI).mod(2 * PI) - PI
            offsetKnown = true
            offsetLearned = true
            pendingOffsetHeading = null
        }
        if (!offsetKnown) {
            compassOffset = keptOffset(mode) ?: 0.0   // the offset kept for this mode, else the phone's top edge is taken as forward
            offsetKept = keptOffset(mode) != null
            offsetKnown = true
        }
        if (headingSrc == HeadingSource.NONE) {
            heading = (az + compassOffset).mod(2 * PI)   // heading unknown: take the compass straight away
            headingSrc = HeadingSource.COMPASS
            return
        }
        val diff = (az + compassOffset - heading + PI).mod(2 * PI) - PI
        // On foot a large error is corrected faster, so the heading catches up after a turn.
        val gain = if (mode == Mode.BIKE) COMPASS_GAIN_BIKE else min(COMPASS_GAIN_MAX, COMPASS_GAIN * (1.0 + abs(diff) / Math.toRadians(5.0)))
        heading = (heading + gain * diff).mod(2 * PI)
    }

    /** Bike, car, bus: while moving with good GNSS, learn the offset between the phone's top edge and the direction of travel. */
    private fun learnMountOffset(courseDeg: Double) {
        val axes = worldAxes() ?: return
        if (abs(axes[0][compassAxis]) > COMPASS_AXIS_MAX_TILT) return
        val az = phoneAzimuth() ?: return
        val course = Math.toRadians(courseDeg)
        compassOffset = if (!offsetLearned) {   // the first reading of the ride replaces a default or a kept offset
            (course - az + PI).mod(2 * PI) - PI
        } else {
            val diff = (course - az - compassOffset + PI).mod(2 * PI) - PI
            ((compassOffset + BIKE_OFFSET_GAIN * diff) + PI).mod(2 * PI) - PI
        }
        offsetKnown = true
        offsetLearned = true
        offsetByMode[Pair(mode, OffsetSource.GPS)] = compassOffset
        offsetKept = false
    }

    /** The offset kept for [m], from GPS if there is one, else from dead reckoning on the map. */
    private fun keptOffset(m: Mode): Double? = offsetByMode[Pair(m, OffsetSource.GPS)] ?: offsetByMode[Pair(m, OffsetSource.DEAD_RECKONING)]

    /** The offsets learned or restored, in degrees by mode and source, to be kept for the next ride. */
    fun mountOffsetState(): Map<Pair<Mode, OffsetSource>, Double> = offsetByMode.mapValues { Math.toDegrees(it.value) }

    /** Restore an offset kept from an earlier ride, in degrees. It is used until travel on GPS replaces it. */
    fun restoreMountOffset(m: Mode, source: OffsetSource, deg: Double) {
        if (deg.isFinite() && abs(deg) <= 180.0) offsetByMode[Pair(m, source)] = Math.toRadians(deg)
    }

    /** Degrees the phone's top edge points to the right of the direction of travel (negative: left), once learned. */
    val mountOffsetDeg: Double? get() = if (offsetLearned) -Math.toDegrees(compassOffset) else null

    /** Forgets the learned phone angle so it is worked out again. */
    fun forgetMountOffset() {
        offsetByMode.clear()
        compassOffset = 0.0
        offsetKnown = false
        offsetLearned = false
    }

    fun updateBaro(now: Double, pressurePa: Double) {
        tick(now)
        if (use[SensorKind.BARO] != true) return
        val base = p0 ?: pressurePa.also { p0 = it }
        relAlt = 44330.0 * (1.0 - (pressurePa / base).pow(1.0 / 5.255))
    }

    /**
     * `accuracyM` is Android's horizontal accuracy (68 percent radius); `sats` the satellites used
     * in the fix. Returns true if the fix was accepted.
     */
    /** Why the latest fix was used or not, and the position's uncertainty (m) before it, for the log. */
    var decision = ""
        private set
    var decisionErrBefore = 0.0
        private set

    private fun decide(reason: String, used: Boolean): Boolean {
        decision = reason
        return used
    }

    fun updateGnss(
        now: Double, lat: Double, lon: Double, sats: Int, accuracyM: Double,
        speedMps: Double, courseDeg: Double, valid: Boolean,
    ): Boolean {
        // A fix is also used when it is finer than the position's current uncertainty, even if it would not pass the
        // normal gate: a loose early fix beats a mast position, and fixes then tighten it as they improve.
        decisionErrBefore = err
        val finerThanHeld = sats >= GNSS_FINER_MIN_SATS && accuracyM < err
        val normalGate = sats >= GNSS_MIN_SATS && accuracyM <= GNSS_MAX_ACCURACY_M
        // While still, a fix up to three times as loose as the held position is averaged in by weight rather than ignored.
        val stillComparable = sats >= GNSS_FINER_MIN_SATS && accuracyM <= 3.0 * err && isStationary()
        if (use[SensorKind.GNSS] != true) return decide("gnss_off", false)
        if (!valid) return decide("invalid", false)
        if (!finerThanHeld && !normalGate && !stillComparable) {
            // Not used for the position, but satellites are clearly alive: keep the GNSS state and the still average going.
            if (sats >= GNSS_FINER_MIN_SATS) {
                tick(now)
                tGnss = now
            }
            return decide("gate", false)
        }
        val o = origin ?: return decide("no_start", false)   // a start position must be set first
        tick(now)
        val (fx, fy) = Geo.llToXy(lat, lon, o.first, o.second)
        val gate = max(25.0, 3.0 * err)
        val jumped = hypot(fx - x, fy - y) > gate
        if (jumped) {
            rejects += 1
            if (rejects < 3) return decide("jump_wait", false)   // possible multipath; accept only if it persists
        }
        rejects = 0
        // While the phone is still, fixes that wander are noise around one spot: average them, weighted by
        // accuracy, instead of following each one. A persistent jump, or any movement, starts afresh.
        val still = isStationary()
        var px = fx
        var py = fy
        var fixErr = max(3.0, accuracyM)
        val recent = tGnss?.let { now - it < GNSS_RECENT_S } ?: false   // after a gap the old average no longer holds
        if (still && stillRun && recent && !jumped) {
            val r = fixErr * fixErr
            val p = 1.0 / (1.0 / stillVar + 1.0 / r)
            val gain = p / r
            px = x + gain * (fx - x)
            py = y + gain * (fy - y)
            stillVar = max(p, STILL_MIN_SIGMA_M * STILL_MIN_SIGMA_M)
            fixErr = sqrt(stillVar)
        } else {
            stillVar = fixErr * fixErr
        }
        stillRun = still
        calibrateFromFix(px, py, accuracyM)
        startStretch(px, py)
        x = px
        y = py
        errAtFix = fixErr
        err = errAtFix
        speedErr = 0.0
        dist = 0.0
        tGnss = now
        tFix = now
        gnssSpeed = speedMps
        if (mode == Mode.BIKE && vibStd > 0.0) vibTrain.pushCapped(doubleArrayOf(ln(vibStd + 1e-3), speedMps), VIB_TRAIN_MAX)
        val stepsOwnSpeed = mode.gaitBased && use[SensorKind.IMU] == true
        if (stepsOwnSpeed) {
            if (learnStepLength) learnStepLengthFromGnss(now, speedMps, accuracyM)
            blendHeadingFromTrack(now)
        } else if (speedMps >= 2.0 && accuracyM <= GNSS_SPEED_MAX_ACCURACY_M) {
            heading = Math.toRadians(courseDeg).mod(2 * PI)
            headingSrc = HeadingSource.GNSS
            val mounted = (mode == Mode.BIKE && useBikeCompass) || mode == Mode.CAR || mode == Mode.BUS
            if (mounted && speedMps >= BIKE_OFFSET_MIN_SPEED_MPS) learnMountOffset(courseDeg)
        }
        // The speed of a loose fix (indoors, under cover) is noise; it would move a still phone and grow its error.
        if (speedSrc != SpeedSource.SENSOR && !stepsOwnSpeed) {
            speed = if (speedMps >= 0.5 && accuracyM <= GNSS_SPEED_MAX_ACCURACY_M) speedMps else 0.0
            speedSrc = SpeedSource.GNSS
        }
        fixAccM = accuracyM; fixCourse = Math.toRadians(courseDeg).mod(2 * PI); fixSpeed = speedMps
        gnssSnapStep(now)
        return decide(if (normalGate) "accepted" else if (finerThanHeld) "accepted_finer" else "accepted_still", true)
    }

    /**
     * With satellites, puts the fix on the way of the map it lies along, for what is shown and recorded; the position the engine works from is left as the fix.
     * The latest fixes are judged together (TraceSnapper): a run that fits one way is put on it even when each fix alone is too loose, and a fix beside two
     * parallel ways goes to the one the run has been on. Snapping only when sure takes the run's best way when it clearly stands out and has held for two fixes;
     * snapping always takes it whenever it has even odds. Before a run of fixes has built up, and when the run puts a fix on no way, each fix is judged alone:
     * snapping only when sure takes a good fix, a way inside the fix's own accuracy that fits the course on two fixes running; snapping always takes any way that fits.
     */
    private fun gnssSnapStep(now: Double) {
        if (!roadMatching || gnssSnap == 0 || origin == null || matcher.wayCount == 0) { snapAt = Double.NEGATIVE_INFINITY; snapWay = -1L; snapHits = 0; traceSnap.reset(); return }
        // Too slow for the course to mean anything: the last snap stands while the position stays near it.
        if (fixSpeed < SNAP_MIN_SPEED) return
        val sigma = max(fixAccM, SNAP_MIN_SIGMA_M).coerceAtMost(MM_MAX_SIGMA_M)
        val run = if (fixAccM <= SNAP_TRACE_ACC_M) traceSnap.step(now, x, y, fixCourse, fixSpeed, sigma, mode) else { traceSnap.reset(); null }
        if (run != null && run.steps >= SNAP_TRACE_STEPS && gnssSnap == 1) {
            if (run.posterior >= SNAP_TRACE_SURE && run.onWay >= SNAP_TRACE_ON_WAY) takeSnap(run.x, run.y, run.wayId, now) else snapAt = Double.NEGATIVE_INFINITY
            return
        }
        if (run != null && gnssSnap == 2 && run.posterior >= SNAP_TRACE_ALWAYS) { takeSnap(run.x, run.y, run.wayId, now); return }
        // Too loose a fix for judging alone: no snap.
        if (fixAccM > (if (gnssSnap == 1) SNAP_SURE_ACC_M else SNAP_ALWAYS_ACC_M)) { snapAt = Double.NEGATIVE_INFINITY; snapHits = 0; return }
        val m = matcher.match(x, y, fixCourse, sigma, MM_HEAD_SIGMA, mode)
        if (m == null) { snapAt = Double.NEGATIVE_INFINITY; snapWay = -1L; snapHits = 0; return }
        if (m.wayId != snapWay) { snapWay = m.wayId; snapHits = 0 }
        snapHits++
        matcher.remember(m.wayId)
        val off = hypot(m.snapX - x, m.snapY - y)
        val fits = if (gnssSnap == 1) {
            m.posterior >= SNAP_SURE_POSTERIOR && snapHits >= SNAP_SURE_HITS && abs(m.headingDiff) <= SNAP_SURE_HEAD && off <= max(fixAccM, SNAP_MIN_SIGMA_M)
        } else {
            abs(m.headingDiff) <= SNAP_ALWAYS_HEAD
        }
        if (!fits) { snapAt = Double.NEGATIVE_INFINITY; return }
        takeSnap(m.snapX, m.snapY, m.wayId, now)
    }

    private fun takeSnap(sx: Double, sy: Double, wayId: Long, now: Double) {
        snapX = sx; snapY = sy; snapRawX = x; snapRawY = y; snapAt = now
        snapWay = wayId
        matcher.remember(wayId)
    }

    /** The snapped position to show now, or null: it holds while the fix it came from stays near, and, when slowed to a stop, for a while. */
    private fun snapped(now: Double?): DoubleArray? {
        if (now == null || snapAt == Double.NEGATIVE_INFINITY) return null
        if (hypot(x - snapRawX, y - snapRawY) > SNAP_HOLD_M) return null
        val age = now - snapAt
        if (age < SNAP_FRESH_S || (fixSpeed < SNAP_MIN_SPEED && age < SNAP_STOPPED_HOLD_S)) return doubleArrayOf(snapX, snapY)
        return null
    }

    /**
     * The step length changes with pace, terrain and the person. While satellites are good and you walk
     * steadily, GNSS speed divided by cadence gives the step length for that pace; each pace (slow, medium,
     * fast) keeps its own value, nudged towards each new measurement.
     */
    private fun learnStepLengthFromGnss(now: Double, speedMps: Double, accuracyM: Double) {
        if (speedMps < LEARN_MIN_SPEED_MPS || accuracyM > LEARN_MAX_ACCURACY_M) return
        val cadence = steps.cadence(now)
        if (cadence <= 0.0 || now - steps.lastStepTime > 0.6) return
        val measured = speedMps / cadence
        if (measured !in stepRange) return
        val bin = paceBin(cadence)
        val current = learnedStep[bin].let { if (it.isNaN()) stepLengthM else it }
        learnedStep[bin] = current + LEARN_GAIN * (measured - current)
    }

    /**
     * GNSS course is unreliable at walking pace, so on foot the heading is nudged towards the
     * direction of travel over the last several seconds, while steps show the user is walking.
     */
    private fun blendHeadingFromTrack(now: Double) {
        track.addLast(doubleArrayOf(now, x, y))
        while (track.size > 1 && now - track.first()[0] > TRACK_KEEP_S) track.removeFirst()
        if (now - steps.lastStepTime > 3.0) return
        val ref = track.lastOrNull { now - it[0] >= TRACK_MIN_S } ?: return
        val dx = x - ref[1]
        val dy = y - ref[2]
        if (hypot(dx, dy) < TRACK_MIN_M) return
        val course = atan2(dx, dy)
        phoneAzimuth()?.let { az ->
            if (!offsetKnown) {
                compassOffset = (course - az + PI).mod(2 * PI) - PI
                offsetKnown = true
            } else {
                compassOffset += OFFSET_GAIN * ((course - (az + compassOffset) + PI).mod(2 * PI) - PI)
            }
            offsetLearned = true
        }
        val diff = (course - heading + PI).mod(2 * PI) - PI
        val gain = if (headingSrc == HeadingSource.NONE) 1.0 else TRACK_GAIN
        heading = (heading + gain * diff).mod(2 * PI)
        headingSrc = HeadingSource.GNSS
    }

    // ---- compass -------------------------------------------------------
    /**
     * Tilt-compensated heading of the device's [compassAxis], degrees clockwise from true north.
     * Needs the device still so that the accelerometer measures gravity only.
     */
    fun compassHeading(): Pair<Double?, String> {
        if (use[SensorKind.MAG] != true) return Pair(null, "off")
        if (!magCal.ok) return Pair(null, "uncalibrated")
        if (magBuf.size < 5 || accBuf.size < 25) return Pair(null, "no data")
        if (!isStationary()) return Pair(null, "needs still")
        if (!magOkHist.all { it }) return Pair(null, "interference")
        val b = mean(magBuf)
        val am = mean(accBuf)
        val an = norm(am)
        val a = doubleArrayOf(am[0] / an, am[1] / an, am[2] / an)
        val h = cross(b, a)
        val hn = norm(h)
        if (hn < 1e-6 * magCal.field) return Pair(null, "no horizontal field")
        val east = doubleArrayOf(h[0] / hn, h[1] / hn, h[2] / hn)
        val north = cross(a, east)
        val heading = Math.toDegrees(atan2(east[compassAxis], north[compassAxis])) + declinationDeg
        return Pair(heading.mod(360.0), "ok")
    }

    // ---- user actions --------------------------------------------------
    /** Confirm a known position. Returns (quality, message). */
    fun setPosition(now: Double, lat: Double, lon: Double, confidenceM: Double, headingDeg: Double? = null, fromNetwork: Boolean = false): Pair<String, String> {
        if (origin == null) origin = Pair(lat, lon)
        tick(now)
        val o = origin!!
        pendingWays?.let { matcher.setWays(it, o.first, o.second); traceSnap.reset(); pendingWays = null; trackerRoads() }
        val (px, py) = Geo.llToXy(lat, lon, o.first, o.second)
        if (confidenceM <= CAL_MANUAL_MAX_CONF_M) calibrateFromFix(px, py, confidenceM)
        startStretch(px, py)
        x = px
        y = py
        errAtFix = max(0.5, confidenceM)
        err = errAtFix
        roughStart = fromNetwork
        speedErr = 0.0
        dist = 0.0
        tFix = now
        t = now
        rejects = 0
        p0 = null
        relAlt = null
        track.clear()
        if (headingDeg != null) {
            heading = Math.toRadians(headingDeg).mod(2 * PI)
            headingSrc = HeadingSource.USER
            val az = phoneAzimuth()
            if (az != null) {
                compassOffset = (heading - az + PI).mod(2 * PI) - PI
                offsetKnown = true
                offsetLearned = true
                pendingOffsetHeading = null
            } else {
                pendingOffsetHeading = heading   // learned when the compass has data
            }
        } else {
            val (compass, _) = compassHeading()
            if (compass != null) {
                heading = Math.toRadians(compass).mod(2 * PI)
                headingSrc = HeadingSource.COMPASS
            }
        }
        if (use[SensorKind.IMU] == true && isStationary()) {
            for (i in 0..2) gyroBias[i] = win.sumOf { it[i] } / win.size
            if (speedSrc != SpeedSource.SENSOR) speed = 0.0
            quality = "A"
            message = "Position reset and sensors calibrated."
            if (headingSrc == HeadingSource.NONE) message += " Heading unknown: set it or start moving."
        } else if (use[SensorKind.IMU] == true && win.size >= 25) {
            quality = "C"
            message = "Moving or vibrating: position reset only, sensor calibration skipped."
        } else {
            quality = "C"
            message = "Position reset only (no stable IMU data)."
        }
        return Pair(quality, message)
    }

    // ---- outputs -------------------------------------------------------
    fun status(): Status {
        val o = origin ?: return Status(NavState.NO_START, message = "Set a start position.")
        val now = t
        val gnssRecent = tGnss != null && now != null && now - tGnss!! < GNSS_RECENT_S
        val shown = if (gnssRecent) snapped(now) else null
        val showX = shown?.get(0) ?: x
        val showY = shown?.get(1) ?: y
        val (lat, lon) = Geo.xyToLl(showX, showY, o.first, o.second)
        if (gnssRecent) roughStart = false
        // A deliberately rough start (from the network) is not a drift problem until the error grows well past where it began.
        val needRecal = err > (if (roughStart) max(recalThresholdM, errAtFix * 2) else recalThresholdM)
        val state = when {
            needRecal -> NavState.RECALIBRATE
            gnssRecent -> NavState.GNSS
            else -> NavState.DEAD_RECKONING
        }
        val (compass, compassQuality) = compassHeading()
        return Status(
            state = state, lat = lat, lon = lon, errM = err, needRecal = needRecal, fromNetwork = roughStart && !needRecal,
            quality = quality, message = message, speed = speed, speedSource = speedSrc,
            headingDeg = Math.toDegrees(heading).mod(360.0), headingSource = headingSrc,
            distSinceFixM = dist,
            secsSinceFix = if (now != null && tFix != null) now - tFix!! else null,
            relAltM = relAlt, stationary = isStationary(),
            compassDeg = compass, compassQuality = compassQuality,
            magCalRating = if (magCal.ok) magCal.rating else "none",
            stepCount = steps.stepCount,
            stepLearned = learnedStep.copyOf(),
            x = showX, y = showY,
            coarseSecs = if (now != null && tCoarse != null) now - tCoarse!! else null,
            matchKind = if (now != null && now - tMatched < MM_SHOW_S) matchedKind else null,
            speedGuess = speedSrc == SpeedSource.VIBRATION && vibFromDefault && scaleSigma() == 0.0,
        )
    }

    companion object {
        // Built-in shaking table (log shaking, speed in m/s): from one bike ride on GNSS; speeds are capped at its top, 5.7 m/s.
        val DEFAULT_VIB_CENTRES = doubleArrayOf(-1.288, 0.431, 1.404, 1.575, 1.699, 1.832)
        val DEFAULT_VIB_SPEEDS = doubleArrayOf(0.0, 0.26, 3.39, 4.0, 5.07, 5.66)
        const val VIB_ROTATION_LIMIT = 2.0     // rad/s turning (over about 2 s) above which shaking is not read as speed
        const val VIB_WINDOW = 100             // accelerometer samples (about 2 s) behind the shaking measure
        const val VIB_BINS = 6
        const val VIB_MIN_SAMPLES = 30         // GNSS pairs needed before the table is used
        const val VIB_TRAIN_MAX = 200
        const val VIB_REFIT_S = 5.0
        const val VIB_MIN_SPREAD_MPS = 1.0     // the table must tell some speeds apart
        const val VIB_HOLD_TAU_S = 40.0        // the last GNSS speed fades into the shaking table over about this long
        const val VIB_STILL_STD = 0.8          // m/s^2, shaking below this is a stopped bike (stopped: 0.3 to 0.6, riding at 1 m/s: 2.4)
        const val VIB_DRIFT_DEFAULT_FRACTION = 0.5  // the same, using the built-in table (never checked on other surfaces)
        const val CAL_MIN_M = 150.0                 // dead-reckoned distance needed before a fix can calibrate the speed scale
        const val CAL_HEADING_NOISE = 0.2           // relative noise of the distance ratio from heading error
        const val CAL_SIGMA_FLOOR = 0.2
        const val CAL_MANUAL_MAX_CONF_M = 15.0      // a position set by hand calibrates only when it claims to be this good
        const val COARSE_MAX_ACCURACY_M = 5000.0
        const val STILL_MIN_SIGMA_M = 4.0   // the averaged position of a still phone is never claimed better than this
        const val COARSE_EVERY_S = 20.0
        const val COARSE_FLOOR = 0.7
        const val VIB_DRIFT_SAVED_FRACTION = 0.3  // the same, using the table kept from an earlier ride
        const val VIB_DRIFT_FRACTION = 0.2     // error as a fraction of distance when speed comes from shaking
        const val VEHICLE_STILL_ACC = 0.03     // m/s^2, accelerometer noise below which a vehicle is taken as still
        const val VEHICLE_STILL_GYRO = 0.02    // rad/s
        const val HELD_STILL_ACC = 0.10        // m/s^2, still limit below SLOW_SPEED_MPS
        const val HELD_STILL_GYRO = 0.03       // rad/s
        const val SLOW_SPEED_MPS = 2.0
        const val GNSS_SPEED_MAX_ACCURACY_M = 20.0   // GNSS speed and course are trusted only from fixes this good
        const val VEHICLE_STILL_S = 3.0        // seconds of that before it counts
        const val HOLD_ACCEL_UNCERTAINTY = 0.15   // m/s^2, error growth (x t^2) with a held speed
        const val HOLD_SPEED_PENALTY = 2.0   // drift multiplier when speed is a held GNSS value
        const val SPEED_TIMEOUT_S = 3.0      // speed sensor considered lost after this long
        const val GNSS_MIN_SATS = 4
        const val GNSS_MAX_ACCURACY_M = 25.0
        const val GNSS_FINER_MIN_SATS = 3
        const val GNSS_RECENT_S = 5.0
        const val MM_EVERY_S = 1.0             // map matching runs once a second
        const val TRACK_EVERY_S = 1.0          // the road tracker steps once a second
        const val TRACK_PULL = 0.5             // share of the way the position moves to the tracker's each second
        const val TRACK_MIN_ERR_M = 10.0       // the error is never set below this from the tracker
        const val TRACK_MAX_ERR_M = 3000.0
        const val TRACK_OFFSET_GAIN = 0.05     // share of the tracker's offset applied to the heading each second
        const val TRACK_OFFSET_STEP = 0.009    // at most half a degree a second
        const val TRACK_OFFSET_SD_LEARNED = 0.087   // 5 degrees: the offset was learned on GNSS this ride
        const val TRACK_OFFSET_SD_KEPT = 0.21       // 12 degrees: kept from an earlier ride
        const val TRACK_OFFSET_SD_UNKNOWN = 2.1     // 120 degrees: nothing known, the tracker finds it from the roads
        const val TRACK_KEEP_OFFSET_M = 150.0  // the offset is kept for next time only when the tracker is this sure
        const val MM_MIN_SPEED = 0.8           // m/s: below this the heading means little
        const val MM_MIN_SIGMA_M = 10.0        // position spread assumed when matching, limited so a large error
        const val MM_MAX_SIGMA_M = 80.0        // still looks only a sensible distance for a way
        const val MM_HEAD_SIGMA = 0.35         // 20 degrees
        const val MM_CONFIRM = 3               // consecutive seconds on the same way before it acts
        const val MM_POS_GAIN = 0.5            // share of the cross-way offset removed each second, times the match confidence
        const val MM_STRAIGHT_M = 30.0         // metres of steady bearing before the heading is corrected
        const val MM_STRAIGHT_TOL = 0.2        // 11 degrees between seconds still counts as steady
        const val MM_HEAD_MAX = 0.6            // 35 degrees: further out than this is not a heading error
        const val MM_HEAD_GAIN = 0.1
        const val MM_HEAD_STEP = 0.035         // at most 2 degrees a second
        const val MM_SHOW_S = 3.0
        const val SNAP_MIN_SPEED = 1.0         // m/s: below this the course of a fix means little
        const val SNAP_MIN_SIGMA_M = 5.0       // spread assumed for a fix when matching it to a way
        const val SNAP_SURE_ACC_M = 20.0       // snapping only when sure takes fixes at least this good
        const val SNAP_ALWAYS_ACC_M = 100.0    // snapping always ignores fixes looser than this
        const val SNAP_SURE_POSTERIOR = 0.6    // how far the best way must stand out from the others and from open ground
        const val SNAP_SURE_HITS = 2           // fixes running on the same way before it is trusted
        const val SNAP_SURE_HEAD = 0.5         // 29 degrees: the course must fit the way this closely
        const val SNAP_ALWAYS_HEAD = 1.0       // 57 degrees
        const val SNAP_TRACE_ACC_M = 60.0      // fixes up to this loose join the run of fixes judged together
        const val SNAP_TRACE_STEPS = 4         // fixes in the run before its judgement replaces that of a single fix
        const val SNAP_TRACE_SURE = 0.75       // share of the best path among all, to snap only when sure
        const val SNAP_TRACE_ON_WAY = 2        // fixes the best path has run on the same way
        const val SNAP_TRACE_ALWAYS = 0.5      // share of the best path to snap always
        const val SNAP_HOLD_M = 25.0           // a snap is dropped when the position moves this far from the fix it was made from
        const val SNAP_FRESH_S = 3.0           // a snap is shown this long after the fix it came from
        const val SNAP_STOPPED_HOLD_S = 300.0  // and while stopped, this long
        const val FIELD_TOLERANCE = 0.25     // compass distrusted if the field strength is off by more than this
        const val TRACK_KEEP_S = 20.0        // on foot: how long accepted fixes are remembered
        const val TRACK_MIN_S = 8.0          // on foot: minimum baseline for a track heading
        const val TRACK_MIN_M = 12.0         // on foot: minimum distance moved over that baseline
        const val TRACK_GAIN = 0.05          // on foot: share of the heading error corrected per fix
        const val COMPASS_GAIN_BIKE = 0.003   // bike: gentler, the field is noisier next to a frame and a shaking mount
        const val BIKE_OFFSET_GAIN = 0.1
        const val BIKE_OFFSET_MIN_SPEED_MPS = 3.0
        const val COMPASS_GAIN_MAX = 0.08    // on foot: ceiling for the faster correction of a large heading error
        const val COMPASS_GAIN = 0.01        // on foot: share of the heading error corrected per magnetometer sample
        const val OFFSET_GAIN = 0.2          // on foot: how fast the phone-to-travel offset follows the GNSS track
        const val PDR_GAIN = 0.35            // on foot: share of the heading error corrected per update, times confidence
        const val PDR_MIN_CONFIDENCE = 0.35  // on foot: how one-directional the acceleration must be (0 to 1)
        const val PDR_WINDOW_S = 3.0         // on foot: acceleration window for the walking direction
        const val GAIT_WINDOW_S = 8.0        // on foot: window for the step rhythm
        const val GAIT_PHASE_DEG = 110.0     // on foot: phase of the forward push against the vertical bounce
        const val GAIT_MIN_RATIO = 0.3       // on foot: smallest horizontal swing relative to the bounce that is trusted
        const val GAIT_MIN_QUALITY = 0.85    // on foot: how cleanly the swing has the expected phase (0 to 1)
        val GAIT_FLIP_RAD = Math.toRadians(100.0)   // on foot: this far from the heading counts as the wrong way round
        const val GAIT_CONFIRM = 8           // on foot: updates in a row that must agree before the heading is replaced
        const val PDR_UPDATE_S = 1.0         // on foot: how often the walking direction is applied
        const val PDR_MIN_POWER = 0.15       // on foot: minimum horizontal acceleration power (m/s^2 squared)
        val PDR_MAX_CORRECTION_RAD = Math.toRadians(80.0)   // on foot: ignore walking-direction readings further than this from the heading
        val ATTITUDE_MOVE_RAD = Math.toRadians(25.0)        // on foot: tilt change over a second that means the phone is being moved
        const val ATTITUDE_HOLD_S = 2.0      // on foot: how long the heading is held after the phone is moved
        const val COMPASS_AXIS_MAX_TILT = 0.5 // on foot: compass used only if the phone's top edge is within 30 degrees of horizontal
        const val PACE_SLOW_MAX_HZ = 1.7     // below this cadence is slow walking
        const val PACE_MEDIUM_MAX_HZ = 2.1   // below this is medium; above is fast
        const val LEARN_MIN_SPEED_MPS = 0.8  // learn step length only when moving at least this fast
        const val LEARN_MAX_ACCURACY_M = 10.0
        const val LEARN_GAIN = 0.1           // share of each new measurement taken into the learned step length
        const val MAG_TAU_S = 0.4            // time constant of the magnetometer smoothing
        const val MAG_REF_TAU_S = 20.0       // time constant of the slow field-strength average used to spot disturbance

        /** Stricter limits for confirming a start position from GNSS. */
        const val CONFIRM_MIN_SATS = 4
        const val CONFIRM_MAX_ACCURACY_M = 50.0

        fun canConfirmFromGnss(sats: Int, accuracyM: Double, valid: Boolean) =
            valid && sats >= CONFIRM_MIN_SATS && accuracyM <= CONFIRM_MAX_ACCURACY_M
    }
}
