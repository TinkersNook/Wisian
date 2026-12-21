package tinkersnook.wisian.engine

import kotlin.math.cos
import kotlin.math.hypot

/**
 * A long route found in stages, so its length is limited by time and not by the phone's memory. Each stage is an
 * ordinary search over the ways of a modest area, from where the last stage ended to a point part-way to the
 * destination; the stages are joined end to end.
 */
object Staged {
    const val MIN_LEG_M = 8_000.0

    /** One stage's outcome from the caller's search: a plan, or why there is none ([memory] when the phone ran short). */
    class Leg(val plan: RoutePlan?, val failure: String = "", val memory: Boolean = false, val detail: String = "")

    /** [plan] is the whole route, or null with [failure] (cancelled, start, destination, memory, stage), the distance [coveredM] reached and, for a failure, [log]: what the last stage tried. */
    class Result(val plan: RoutePlan?, val failure: String = "", val coveredM: Double = 0.0, val log: String = "")

    private const val M_PER_DEG = 111_320.0
    /** Where a stage may aim, as a share of its length to the side of the straight line, tried in this order when the first aim finds no way. */
    private val SIDES = doubleArrayOf(0.0, 0.25, -0.25, 0.5, -0.5, 1.0, -1.0)
    /** With a corridor, the share of a stage by which the aim may be moved along it (backwards or forwards) when the first aim finds no way. */
    private val ALONG = doubleArrayOf(0.0, -0.2, 0.2, -0.4, 0.4, -0.6, 0.6, 1.0)
    private const val MIN_GAIN = 0.2   // a stage must bring the walker this share of its length nearer the destination
    private const val DETOUR = 1.6     // a stage whose way is this many times its straight length is going round something
    const val TRIM_M = 1_000.0         // a stage stops this far short of its aim: the aim may be up a side road or a one-way slip, a dead end for the next stage
    private val BACK_M = doubleArrayOf(500.0, 2_000.0, 6_000.0)   // when no stage can leave the point reached, the walk goes back this far along the way found and tries again

    private class Points {
        var lat = DoubleArray(4096)
        var lon = DoubleArray(4096)
        var names = arrayOfNulls<String>(4096)
        var size = 0
        fun add(la: Double, lo: Double, name: String?) {
            if (size == lat.size) { lat = lat.copyOf(size * 2); lon = lon.copyOf(size * 2); names = names.copyOf(size * 2) }
            lat[size] = la; lon[size] = lo; names[size] = name; size++
        }
    }

    /** A point [ahead] metres from ([fromLat], [fromLon]) towards ([toLat], [toLon]) and [aside] metres to the left of that line. */
    fun aim(fromLat: Double, fromLon: Double, toLat: Double, toLon: Double, ahead: Double, aside: Double): Pair<Double, Double> {
        val c = cos(Math.toRadians(fromLat))
        val dx = (toLon - fromLon) * M_PER_DEG * c
        val dy = (toLat - fromLat) * M_PER_DEG
        val l = hypot(dx, dy)
        if (l < 1e-6) return Pair(toLat, toLon)
        val ux = dx / l; val uy = dy / l
        val x = ux * ahead - uy * aside
        val y = uy * ahead + ux * aside
        return Pair(fromLat + y / M_PER_DEG, fromLon + x / (M_PER_DEG * c))
    }

    /**
     * A line to follow from the start to the destination, such as the main roads of the trip: stages aim at points on it,
     * so the way goes round water and other places a straight line cannot cross.
     */
    class Corridor(val lat: DoubleArray, val lon: DoubleArray, private val vertexAims: Boolean = false) {
        val cum = DoubleArray(lat.size).also { for (i in 1 until lat.size) it[i] = it[i - 1] + Router.dist(lat[i - 1], lon[i - 1], lat[i], lon[i]) }
        val length: Double get() = cum[cum.size - 1]

        /** The point [m] metres along the corridor; with [vertexAims] the nearest of its own points, which are known to be on roads. */
        fun at(m: Double): Pair<Double, Double> {
            if (m <= 0.0) return Pair(lat[0], lon[0])
            if (m >= length) return Pair(lat[lat.size - 1], lon[lon.size - 1])
            var lo = 0; var hi = cum.size - 1
            while (hi - lo > 1) { val mid = (lo + hi) ushr 1; if (cum[mid] <= m) lo = mid else hi = mid }
            val t = (m - cum[lo]) / maxOf(1e-9, cum[hi] - cum[lo])
            if (vertexAims) { val v = if (t < 0.5) lo else hi; return Pair(lat[v], lon[v]) }
            return Pair(lat[lo] + t * (lat[hi] - lat[lo]), lon[lo] + t * (lon[hi] - lon[lo]))
        }

        /** The distance along the corridor of its point nearest ([la], [lo]), looked for between [fromM] - [backM] and [fromM] + [aheadM]. */
        fun along(la: Double, lo: Double, fromM: Double, backM: Double, aheadM: Double): Double {
            var a = 0; var b = cum.size - 1
            while (a < b) { val mid = (a + b) ushr 1; if (cum[mid] < fromM - backM) a = mid + 1 else b = mid }
            var best = Double.MAX_VALUE; var at = fromM
            var i = a
            while (i < cum.size && cum[i] <= fromM + aheadM) {
                val d = Router.dist(la, lo, lat[i], lon[i])
                if (d < best) { best = d; at = cum[i] }
                i++
            }
            return at
        }
    }

    /**
     * Routes from the start to the destination in stages of about [legM] metres. [leg] finds one stage; [progress]
     * is told the distance reached and the length in all; [cancelled] stops the work. With a [corridor] the stages
     * follow it, otherwise they aim along the straight line to the destination.
     */
    fun route(
        fromLat: Double, fromLon: Double, toLat: Double, toLon: Double, legM: Double,
        leg: (Double, Double, Double, Double) -> Leg,
        progress: (Double, Double) -> Unit = { _, _ -> },
        cancelled: () -> Boolean = { false },
        corridor: Corridor? = null,
        trimM: Double = TRIM_M,
    ): Result {
        val acc = Points()
        val total = corridor?.length ?: Router.dist(fromLat, fromLon, toLat, toLon)
        var curLat = fromLat; var curLon = fromLon
        var pos = 0.0   // metres reached: along the corridor, or from the start towards the destination
        fun posOf(la: Double, lo: Double, from: Double, len: Double) =
            corridor?.along(la, lo, from, 5_000.0, 3 * len) ?: (total - Router.dist(la, lo, toLat, toLon))
        var len = legM
        var first = true
        var stages = 0
        val maxStages = 4 * (total / legM).toInt() + 50
        val tries = if (corridor != null) ALONG else SIDES
        var advances = 0
        var backs = 0
        val backed = StringBuilder()
        val tried = StringBuilder()
        fun log() = "stage ${advances + 1} from " + "%.4f, %.4f".format(curLat, curLon) + " at " + (pos / 1000).toInt() + " km of " + (total / 1000).toInt() + " km (" + (if (corridor != null) "main-road guide" else "straight line") + "); " + backed + "aims " + tried
        while (true) {
            if (++stages > maxStages) return Result(null, "stage", pos, "too many stages; " + log())
            if (cancelled()) return Result(null, "cancelled", pos)
            tried.setLength(0)
            progress(pos, total)
            val last = total - pos <= len * 1.5
            var advanced = false
            var memory = false
            var failure = ""
            for (shift in if (last) tries.copyOf(1) else tries) {
                val aim = if (last) Pair(toLat, toLon)
                    else corridor?.at(pos + len * (1 + shift)) ?: aim(curLat, curLon, toLat, toLon, len, shift * len)
                val r = leg(curLat, curLon, aim.first, aim.second)
                val label = "%+.1f".format(shift) + " (" + "%.3f, %.3f".format(aim.first, aim.second) + ") "
                if (r.memory) { memory = true; tried.append(label).append("memory; "); break }
                val p = r.plan
                if (p == null) {
                    if (r.failure == "cancelled") return Result(null, "cancelled", pos)
                    failure = r.failure
                    tried.append(label).append(r.failure.ifEmpty { "no route" }).append(if (r.detail.isEmpty()) "; " else " [" + r.detail + "]; ")
                    continue
                }
                if (last) {
                    for (i in 0 until p.size) if (i > 0 || acc.size == 0) acc.add(p.lat[i], p.lon[i], if (i == 0) null else p.names[i - 1])
                    return finish(acc)
                }
                // The stage's last point may be the aim itself, off the road: the next stage starts from the point before it.
                if (p.size < 3) { failure = "stage"; tried.append(label).append("route too short; "); continue }
                var keep = p.size - 1
                // A stage that goes far round (a river or an estuary between) is followed for one stage's length only; the next aims at the destination again from there.
                val detour = p.distanceM > DETOUR * Router.dist(curLat, curLon, aim.first, aim.second) + 2_000.0
                if (detour) {
                    var along = 0.0
                    keep = 1
                    while (keep < p.size - 2 && along < len) { along += Router.dist(p.lat[keep - 1], p.lon[keep - 1], p.lat[keep], p.lon[keep]); keep++ }
                }
                var trimmed = 0.0
                val trim = minOf(trimM, 0.1 * p.distanceM)
                while (keep > 2 && trimmed < trim) { trimmed += Router.dist(p.lat[keep - 2], p.lon[keep - 2], p.lat[keep - 1], p.lon[keep - 1]); keep-- }
                val endLat = p.lat[keep - 1]; val endLon = p.lon[keep - 1]
                val reached = posOf(endLat, endLon, pos, len)
                if (!detour && reached - pos < MIN_GAIN * len) { failure = "stage"; tried.append(label).append("route of ").append((p.distanceM / 1000).toInt()).append(" km gained only ").append(((reached - pos) / 1000).toInt()).append(" km; "); continue }
                val mark = acc.size
                for (i in 0 until keep) if (i > 0 || acc.size == 0) acc.add(p.lat[i], p.lon[i], if (i == 0) null else p.names[i - 1])
                if (acc.size == mark) { failure = "stage"; tried.append(label).append("nothing to add; "); continue }
                curLat = endLat; curLon = endLon
                pos = if (corridor != null) maxOf(pos, reached) else reached
                first = false
                advanced = true
                advances++
                backs = 0
                backed.setLength(0)
                break
            }
            if (memory) {
                if (len / 2 < MIN_LEG_M) return Result(null, "memory", pos, log())
                len /= 2
                continue
            }
            if (!advanced && !first && !(last && failure == "destination") && backs < BACK_M.size && acc.size > 1) {
                // Nothing leaves this point (it may be on a dead-end ramp): go back along the way found and start again from there.
                var gone = 0.0
                var i = acc.size - 1
                while (i > 0 && gone < BACK_M[backs]) { gone += Router.dist(acc.lat[i - 1], acc.lon[i - 1], acc.lat[i], acc.lon[i]); i-- }
                acc.size = i + 1
                curLat = acc.lat[i]; curLon = acc.lon[i]
                pos = maxOf(0.0, pos - gone)
                backed.append("went back ").append(gone.toInt()).append(" m; ")
                backs++
                continue
            }
            if (!advanced) {
                val kind = if (first && failure == "start") "start" else if (last && failure == "destination") "destination" else "stage"
                return Result(null, kind, pos, log())
            }
        }
    }

    /**
     * Shortens a route built in stages. Each stage is the best way to a point on the guide, and those points are not always on the best way overall,
     * so windows of about [windowM] metres, starting [offsetM] along the route, are searched again between their own end points; a window's new way
     * replaces the old one when it is shorter. Call it again with another offset to cover the places the windows ended before.
     */
    fun polish(
        plan: RoutePlan, windowM: Double, offsetM: Double,
        leg: (Double, Double, Double, Double) -> Leg,
        progress: (Double, Double) -> Unit = { _, _ -> },
        cancelled: () -> Boolean = { false },
    ): RoutePlan {
        val n = plan.size
        if (n < 4 || plan.distanceM < 1.5 * windowM) return plan
        val cum = DoubleArray(n)
        for (i in 1 until n) cum[i] = cum[i - 1] + Router.dist(plan.lat[i - 1], plan.lon[i - 1], plan.lat[i], plan.lon[i])
        val total = cum[n - 1]
        // The windows' end points, as indexes of the route's points. With an offset the first piece, from the start, is kept as it is.
        val ends = ArrayList<Int>()
        ends.add(0)
        var m = if (offsetM > 0.0) offsetM else windowM
        var at = 0
        while (m < total - 0.5 * windowM) {
            while (at < n - 1 && cum[at] < m) at++
            if (at > ends[ends.size - 1]) ends.add(at)
            m += windowM
        }
        ends.add(n - 1)
        val firstSearched = if (offsetM > 0.0) 1 else 0
        val out = Points()
        out.add(plan.lat[0], plan.lon[0], null)
        for (k in 0 until ends.size - 1) {
            if (cancelled()) return plan
            val ia = ends[k]; val ib = ends[k + 1]
            progress(cum[ia], total)
            var replaced = false
            if (k >= firstSearched && ib - ia >= 3) {
                val r = leg(plan.lat[ia], plan.lon[ia], plan.lat[ib], plan.lon[ib]).plan
                if (r != null && r.size >= 3 && r.distanceM < cum[ib] - cum[ia] - 1.0) {
                    for (i in 1 until r.size - 1) out.add(r.lat[i], r.lon[i], r.names[i - 1])
                    out.add(plan.lat[ib], plan.lon[ib], r.names[r.size - 2])
                    replaced = true
                }
            }
            if (!replaced) for (i in ia + 1..ib) out.add(plan.lat[i], plan.lon[i], plan.names[i - 1])
        }
        return finish(out).plan ?: plan
    }

    /** The windows of successive polish passes, as shares of the base window: its length and where the first starts. Each pass covers the places the others' windows ended. */
    private class Step(val window: Double, val offset: Double)
    private val POLISH_STEPS = listOf(Step(1.0, 0.5), Step(1.0, 0.0), Step(1.0, 0.25), Step(2.0, 0.5), Step(2.0, 0.0), Step(1.0, 0.75), Step(2.0, 0.25), Step(2.0, 0.75))

    /**
     * Polishes a route in up to [maxPasses] passes of [polish] (windows of [windowM] and of twice that, at different offsets), and stops when two
     * passes in a row each shorten it by less than the share [minGain] of its length: one pass can find little where the next finds a lot.
     * [progress] is told the share of the passes done (of [maxPasses]).
     */
    fun polishAll(
        plan: RoutePlan, windowM: Double, maxPasses: Int, minGain: Double,
        leg: (Double, Double, Double, Double) -> Leg,
        progress: (Double) -> Unit = {},
        cancelled: () -> Boolean = { false },
    ): RoutePlan {
        var p = plan
        var small = 0
        for (pass in 0 until minOf(maxPasses, POLISH_STEPS.size)) {
            val step = POLISH_STEPS[pass]
            val before = p.distanceM
            p = polish(p, step.window * windowM, step.offset * step.window * windowM, leg, { done, all -> progress((pass + done / all) / maxPasses) }, cancelled)
            if (cancelled()) break
            small = if (before - p.distanceM < minGain * before) small + 1 else 0
            if (small >= 2) break
        }
        return p
    }

    private fun finish(acc: Points): Result {
        val la = acc.lat.copyOf(acc.size); val lo = acc.lon.copyOf(acc.size)
        var d = 0.0
        for (i in 0 until la.size - 1) d += Router.dist(la[i], lo[i], la[i + 1], lo[i + 1])
        return Result(RoutePlan(la, lo, d, Array(maxOf(0, acc.size - 1)) { acc.names[it + 1] }))
    }
}
