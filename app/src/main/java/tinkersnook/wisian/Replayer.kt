package tinkersnook.wisian

import tinkersnook.wisian.engine.Mode
import tinkersnook.wisian.engine.NavCore
import tinkersnook.wisian.engine.NavState
import tinkersnook.wisian.engine.SensorKind
import org.json.JSONObject
import java.io.File
import kotlin.math.cos
import kotlin.math.hypot

/** A logged GNSS fix. [simulated] fixes were hidden from the engine during a simulated outage. */
class ReplayFix(val tMs: Long, val lat: Double, val lon: Double, val simulated: Boolean)

/** The replayed engine's position at a moment. [gnss] is true while the engine was on GNSS. */
class ReplayPoint(val tMs: Long, val lat: Double, val lon: Double, val gnss: Boolean, val errM: Double)

/**
 * A log replayed through the engine. [truth] is the logged GNSS track, [estimate] the engine's position once a
 * second. Max drift is the largest distance between the estimate and a good GNSS fix while the engine was not using
 * GNSS (simulated outage, or at least 3 s since its last fix).
 */
class ReplayResult(
    val startMs: Long,
    val endMs: Long,
    val truth: List<ReplayFix>,
    val estimate: List<ReplayPoint>,
    val maxDriftM: Double?,
    val maxDriftAtMs: Long?,
    val maxDriftLat: Double?,
    val maxDriftLon: Double?,
    val matchedPct: Int? = null,      // share of the estimate that was snapped to a way of the map
    val endHeadingDeg: Int? = null,   // the engine's heading at the last sample (for diagnosis)
    val roadCount: Int = 0,           // roads handed to the matcher (0: none)
    val headingTrace: String = "",     // heading in degrees at a few moments, with the heading the log gave at the start
) {
    val durationMs: Long get() = endMs - startMs

    /** Estimate at [tMs] (milliseconds since the log start): the latest point at or before it. */
    fun estimateAt(tMs: Long): ReplayPoint? = estimate.lastOrNull { it.tMs - startMs <= tMs } ?: estimate.firstOrNull()

    fun truthAt(tMs: Long): ReplayFix? = truth.lastOrNull { it.tMs - startMs <= tMs } ?: truth.firstOrNull()

    /** Distance in metres between the estimate and the latest GNSS fix at [tMs]. */
    fun apartM(tMs: Long): Double? {
        val e = estimateAt(tMs) ?: return null
        val g = truthAt(tMs) ?: return null
        return metres(e.lat, e.lon, g.lat, g.lon)
    }
}

/** A saved route as a replay with no GNSS to compare: points timed at a nominal [paceMps]. */
fun routeReplay(points: List<Pair<Double, Double>>, paceMps: Double): ReplayResult? {
    if (points.size < 2) return null
    val est = ArrayList<ReplayPoint>()
    var t = 0L
    est.add(ReplayPoint(0L, points[0].first, points[0].second, true, 0.0))
    for (i in 1 until points.size) {
        val d = metres(points[i - 1].first, points[i - 1].second, points[i].first, points[i].second)
        t += (d / paceMps * 1000).toLong().coerceAtLeast(1L)
        est.add(ReplayPoint(t, points[i].first, points[i].second, true, 0.0))
    }
    return ReplayResult(0L, t.coerceAtLeast(1L), emptyList(), est, null, null, null, null)
}

internal fun metres(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val k = cos(Math.toRadians((lat1 + lat2) / 2))
    return hypot((lat2 - lat1) * 111320.0, (lon2 - lon1) * 111320.0 * k)
}

/**
 * Runs the position engine over a log file, feeding it the logged sensor lines and events as the service did.
 * Learned step lengths and the bike speed table are not in the log, so a replay starts from defaults.
 */
object Replayer {
    /** The bike shaking table kept on the phone, so a replay moves the way the live engine would; null when none. */
    @Volatile
    var seedTable: Pair<DoubleArray, DoubleArray>? = null

    private const val GOOD_SATS = 4
    private const val GOOD_ACCURACY_M = 25.0
    private const val BLIND_AFTER_S = 3.0
    private const val SAMPLE_MS = 1000L
    private const val MAX_POINTS = 3000
    private const val REPLAY_ROAD_RADIUS_M = 3000.0

    fun run(file: File): ReplayResult? {
        val core = NavCore(Mode.FOOT)
        core.roadMatching = NavRuntime.roadMatching
        core.gnssSnap = NavRuntime.gnssSnap
        seedTable?.let { core.restoreVibrationTable(it.first, it.second) }
        val truth = ArrayList<ReplayFix>()
        val estimate = ArrayList<ReplayPoint>()
        var headEnd: Int? = null
        val trace = StringBuilder()
        var first = -1L
        var last = -1L
        var nextSample = Long.MIN_VALUE
        var maxDrift = -1.0
        var maxAt = 0L
        var maxLat = 0.0
        var maxLon = 0.0
        var matchedSamples = 0
        val loggedHeading = arrayOf("none")

        fun sampleIfDue(kind: String, tMs: Long) {
            if ((kind == "imu" || kind == "gnss") && tMs >= nextSample && core.isStarted) {
                val st = core.status()
                if (st.state != NavState.NO_START) {
                    estimate.add(ReplayPoint(tMs, st.lat, st.lon, st.state == NavState.GNSS, st.errM))
                    if (st.matchKind != null) matchedSamples++
                    val hd = ((st.headingDeg % 360.0 + 360.0) % 360.0).toInt()
                    headEnd = hd
                    if (estimate.size in setOf(1, 2, 5, 10, 30, 60, 120, 300)) trace.append(if (trace.isEmpty()) "" else ", ").append(hd)
                    nextSample = tMs + SAMPLE_MS
                }
            }
        }

        val fast = DoubleArray(7)
        file.forEachLine { line ->
            if (line.isBlank()) return@forEachLine
            val fastKind = fastSensorLine(line, fast)
            if (fastKind != 0) {
                val tMs = fast[0].toLong()
                if (first < 0) first = tMs
                if (tMs > last) last = tMs
                val now = tMs / 1000.0
                if (fastKind == 1) {
                    core.updateImu(now, doubleArrayOf(fast[1], fast[2], fast[3]), doubleArrayOf(fast[4], fast[5], fast[6]))
                    sampleIfDue("imu", tMs)
                } else {
                    core.updateMag(now, doubleArrayOf(fast[1], fast[2], fast[3]))
                }
                return@forEachLine
            }
            val o = runCatching { JSONObject(line) }.getOrNull() ?: return@forEachLine
            val kind = o.optString("k")
            if (kind == "header") {
                applyHeader(core, o)
                return@forEachLine
            }
            if (!o.has("t")) return@forEachLine
            val tMs = o.optLong("t", -1L)
            if (tMs < 0) return@forEachLine
            if (first < 0) first = tMs
            if (tMs > last) last = tMs
            val now = tMs / 1000.0
            when (kind) {
                "imu" -> {
                    val a = o.optJSONArray("a")
                    val g = o.optJSONArray("g")
                    if (a != null && g != null) core.updateImu(now, triple(a), triple(g))
                }
                "mag" -> o.optJSONArray("m")?.let { core.updateMag(now, triple(it)) }
                "baro" -> core.updateBaro(now, o.optDouble("p"))
                "gnss" -> {
                    if (o.optInt("valid", 0) == 0) return@forEachLine
                    val lat = o.optDouble("lat")
                    val lon = o.optDouble("lon")
                    val sats = o.optInt("sats", 0)
                    val acc = o.optDouble("acc", 99.0)
                    val sim = o.has("sim")
                    truth.add(ReplayFix(tMs, lat, lon, sim))
                    if (core.isStarted && sats >= GOOD_SATS && acc <= GOOD_ACCURACY_M) {
                        val st = core.status()
                        val blind = sim || (st.secsSinceFix ?: Double.MAX_VALUE) >= BLIND_AFTER_S
                        if (st.state != NavState.NO_START && blind) {
                            val d = metres(st.lat, st.lon, lat, lon)
                            if (d > maxDrift) {
                                maxDrift = d
                                maxAt = tMs
                                maxLat = lat
                                maxLon = lon
                            }
                        }
                    }
                    if (!sim) core.updateGnss(now, lat, lon, sats, acc, o.optDouble("spd", 0.0), o.optDouble("crs", 0.0), true)
                }
                "cell" -> if (!o.has("sim")) core.updateCoarseFix(now, o.optDouble("lat"), o.optDouble("lon"), o.optDouble("acc", 99999.0))
                "event" -> applyEvent(core, now, o, loggedHeading)
            }
            sampleIfDue(kind, tMs)
        }
        if (first !in 0..<last) return null
        val thinned = if (estimate.size > MAX_POINTS) {
            val step = (estimate.size + MAX_POINTS - 1) / MAX_POINTS
            estimate.filterIndexed { i, _ -> i % step == 0 }
        } else {
            estimate
        }
        val drift = maxDrift >= 0.0
        return ReplayResult(
            first, last, truth, thinned,
            if (drift) maxDrift else null, if (drift) maxAt else null,
            if (drift) maxLat else null, if (drift) maxLon else null,
            if (estimate.isEmpty()) null else 100 * matchedSamples / estimate.size,
            headEnd, core.roadWayCount(), "log " + loggedHeading[0] + "; " + trace,
        )
    }

    /**
     * Reads an accelerometer/gyro ("imu") or magnetometer ("mag") line without building a JSON object, since
     * these make up almost the whole log. Returns 1 for imu (values t, a, g), 2 for mag (t, m), 0 when the line
     * is something else or not in the expected form (the caller then parses it as JSON).
     */
    private fun fastSensorLine(line: String, out: DoubleArray): Int {
        if (!line.startsWith("{\"t\":")) return 0
        val kind = when {
            line.contains("\"k\":\"imu\"") -> 1
            line.contains("\"k\":\"mag\"") -> 2
            else -> return 0
        }
        val want = if (kind == 1) 7 else 4
        var n = 0
        var i = 5
        var inString = false
        val len = line.length
        while (i < len && n < want) {
            val c = line[i]
            if (c == '"') {
                inString = !inString
                i++
            } else if (!inString && (c == '-' || c == '.' || c in '0'..'9')) {
                var j = i + 1
                while (j < len && (line[j] == '.' || line[j] == '-' || line[j] == '+' || line[j] == 'e' || line[j] == 'E' || line[j] in '0'..'9')) j++
                out[n++] = line.substring(i, j).toDoubleOrNull() ?: return 0
                i = j
            } else {
                i++
            }
        }
        return if (n == want) kind else 0
    }

    private fun triple(a: org.json.JSONArray) = doubleArrayOf(a.optDouble(0), a.optDouble(1), a.optDouble(2))

    private fun applyHeader(core: NavCore, h: JSONObject) {
        runCatching { Mode.valueOf(h.optString("mode")) }.getOrNull()?.let { core.mode = it }
        if (h.has("recalThresholdM")) core.recalThresholdM = h.optDouble("recalThresholdM")
        if (h.has("stepLengthM")) core.stepLengthM = h.optDouble("stepLengthM")
        val off = h.optJSONArray("sensorsOff")
        if (off != null) {
            for (i in 0 until off.length()) {
                runCatching { SensorKind.valueOf(off.getString(i).uppercase()) }.getOrNull()?.let { core.use[it] = false }
            }
        }
    }

    private fun applyEvent(core: NavCore, now: Double, o: JSONObject, loggedHeading: Array<String>) {
        val what = o.optString("what")
        when {
            what == "position_reset" -> {
                val v = o.optJSONObject("value") ?: return
                val heading = if (v.isNull("heading")) null else v.optDouble("heading")
                loggedHeading[0] = heading?.toInt()?.toString() ?: "none"
                core.setPosition(now, v.optDouble("lat"), v.optDouble("lon"), v.optDouble("confM", 5.0), heading, fromNetwork = v.optString("source") == "network")
                if (NavRuntime.roadMatching) {
                    MapStore.defaultFile()?.let { f -> RoadSource.load(f, v.optDouble("lat"), v.optDouble("lon"), REPLAY_ROAD_RADIUS_M)?.let { core.setRoadWays(it) } }
                }
            }
            what == "mode" -> runCatching { Mode.valueOf(o.optString("value")) }.getOrNull()?.let { core.mode = it }
            what == "threshold_m" -> core.recalThresholdM = o.optDouble("value")
            what == "step_length_m" -> core.stepLengthM = o.optDouble("value")
            what == "step_learned_reset" -> {
                core.clearLearnedStepLengths()
                core.clearVibrationTable()
            }
            what.startsWith("use_") ->
                runCatching { SensorKind.valueOf(what.removePrefix("use_").uppercase()) }.getOrNull()
                    ?.let { core.use[it] = o.optBoolean("value", true) }
        }
    }
}

/** Replays are kept for the last few logs viewed; a replay of a long log takes a few seconds. */
object Replays {
    private val cache = object : LinkedHashMap<String, ReplayResult?>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ReplayResult?>?) = size > 4
    }

    @Synchronized
    fun get(file: File): ReplayResult? {
        val key = file.path + ":" + file.length() + ":" + (Replayer.seedTable?.first?.size ?: 0) + ":" + NavRuntime.roadMatching + ":" + NavRuntime.gnssSnap + ":" + (MapStore.defaultFile()?.let { it.path + it.lastModified() } ?: "")
        if (cache.containsKey(key)) return cache[key]
        val result = runCatching { Replayer.run(file) }.getOrNull()
        cache[key] = result
        return result
    }
}
