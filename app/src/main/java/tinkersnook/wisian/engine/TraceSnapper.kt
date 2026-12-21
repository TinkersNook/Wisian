package tinkersnook.wisian.engine

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max

/** The place on a way that the latest fix most likely came from, given the run of fixes before it. */
class TraceSnap(
    val wayId: Long,
    val x: Double,
    val y: Double,
    /** The best path's share of all the paths still alive, 0 to 1. */
    val posterior: Double,
    /** How many fixes the decision rests on. */
    val steps: Int,
    /** How many of the latest fixes the best path has on this same way. */
    val onWay: Int,
    /** The direction of the way at that place, radians clockwise from north (either way along it). */
    val bearing: Double,
)

/**
 * Puts a run of GNSS fixes on the most likely path along the ways of a map, instead of judging each fix alone. For each of the last few fixes it
 * holds the ways it could lie on (and "no way"); the score of a path is how well each fix fits its place and how well the distance along the ways
 * between one place and the next agrees with the distance between the fixes. The best path ends at the latest fix. A run of loose fixes that
 * fits one road together is therefore put on it, and a fix that fits two parallel roads equally is put on the one the earlier fixes ran along.
 */
class TraceSnapper(private val net: MapMatcher) {
    private class Node(val cand: MapMatcher.Cand?, var score: Double, val back: Int)
    private class Step(val t: Double, val x: Double, val y: Double, val sigma: Double, val nodes: List<Node>)

    private val window = ArrayDeque<Step>()

    fun reset() { window.clear() }

    /**
     * Adds a fix at time [t] seconds, position ([x], [y]) metres, with [sigma] metres of spread, travelling at [speed] m/s along [course]
     * (radians clockwise from north). Returns where the best path puts it, or null when the best path has it off every way.
     */
    fun step(t: Double, x: Double, y: Double, course: Double, speed: Double, sigma: Double, mode: Mode): TraceSnap? {
        val prev = window.lastOrNull()
        if (prev != null && (t - prev.t > MAX_GAP_S || t <= prev.t || hypot(x - prev.x, y - prev.y) > MAX_JUMP_M)) window.clear()
        val before = window.lastOrNull()
        val cands = net.candidates(x, y, max(3.0 * sigma, MIN_RADIUS_M), mode, MAX_CANDS)
        val headSigma = if (speed >= 2.0) HEAD_SIGMA else HEAD_SLOW_SIGMA
        val emit = cands.map { c ->
            val d = c.dist / sigma
            var lp = Math.log(c.weight) - d * d / 2.0
            if (speed >= MIN_COURSE_SPEED) {
                val diff = MapMatcher.undirectedDiff(course, c.bearing) / headSigma
                lp -= diff * diff / 2.0
            }
            lp
        }
        val nodes = ArrayList<Node>()
        if (before == null) {
            cands.forEachIndexed { i, c -> nodes.add(Node(c, emit[i], -1)) }
            nodes.add(Node(null, OFF_LOG, -1))
        } else {
            val dg = hypot(x - before.x, y - before.y)
            val beta = BETA_BASE_M + BETA_SIGMA * max(sigma, before.sigma)
            val limit = dg * 2.0 + 60.0
            // One search along the network per earlier place; the distance to each new place is read from it.
            val reach = before.nodes.map { p -> p.cand?.let { net.reachFrom(it, limit) } }
            fun link(pi: Int, c: MapMatcher.Cand?): Double {
                val p = before.nodes[pi]
                val r = reach[pi]
                return when {
                    p.cand == null && c == null -> -OFF_STAY
                    p.cand == null || c == null -> -OFF_SWITCH
                    r == null -> -NO_PATH
                    else -> net.along(r, c)?.let { -abs(it - dg) / beta } ?: -NO_PATH
                }
            }
            fun add(c: MapMatcher.Cand?, e: Double) {
                var bestI = 0
                var bestS = Double.NEGATIVE_INFINITY
                for (pi in before.nodes.indices) {
                    val s = before.nodes[pi].score + link(pi, c)
                    if (s > bestS) { bestS = s; bestI = pi }
                }
                nodes.add(Node(c, bestS + e, bestI))
            }
            cands.forEachIndexed { i, c -> add(c, emit[i]) }
            add(null, OFF_LOG)
        }
        val top = nodes.maxOf { it.score }
        for (n in nodes) n.score -= top
        window.addLast(Step(t, x, y, sigma, nodes))
        if (window.size > WINDOW) {
            window.removeFirst()
            // The oldest step no longer has anything behind it.
            val first = window.first()
            window[0] = Step(first.t, first.x, first.y, first.sigma, first.nodes.map { Node(it.cand, it.score, -1) })
        }
        return best()
    }

    private fun best(): TraceSnap? {
        val last = window.lastOrNull() ?: return null
        var bi = 0
        for (i in last.nodes.indices) if (last.nodes[i].score > last.nodes[bi].score) bi = i
        val c = last.nodes[bi].cand ?: return null
        val total = last.nodes.sumOf { exp(it.score) }
        // Walk back along the best path: how many of its latest places are on this same way.
        var onWay = 0
        var si = window.size - 1
        var ni = bi
        while (si >= 0) {
            val n = window[si].nodes[ni]
            if (n.cand?.wayId != c.wayId) break
            onWay++
            ni = n.back
            si--
            if (ni < 0) break
        }
        return TraceSnap(c.wayId, c.x, c.y, exp(last.nodes[bi].score) / total, window.size, onWay, c.bearing)
    }

    companion object {
        const val WINDOW = 12             // fixes held
        const val MAX_CANDS = 8           // ways kept for each fix
        const val MAX_GAP_S = 8.0         // a longer pause starts the run again
        const val MAX_JUMP_M = 250.0      // so does a jump of more than this between fixes
        const val MIN_RADIUS_M = 25.0     // ways are looked for at least this far from a fix
        const val MIN_COURSE_SPEED = 1.0  // m/s: below this the course of a fix means little
        const val HEAD_SIGMA = 0.6        // 34 degrees of difference between the course and the way is one spread
        const val HEAD_SLOW_SIGMA = 1.0
        const val OFF_LOG = -3.0          // a fix 2.4 spreads from a way fits "no way" as well as that way
        const val OFF_STAY = 0.2          // staying off the ways from one fix to the next
        const val OFF_SWITCH = 1.5        // joining or leaving the ways
        const val NO_PATH = 6.0           // two places no way joins within reach
        const val BETA_BASE_M = 4.0       // how much the distance along the ways may differ from the distance between the fixes
        const val BETA_SIGMA = 0.5        // ... plus this much of the fix spread
    }
}
