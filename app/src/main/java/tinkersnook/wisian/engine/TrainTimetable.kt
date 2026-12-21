package tinkersnook.wisian.engine

import java.io.File
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max

/**
 * The train timetable (national.rail.tt, made by the ttbuild tool from the Darwin timetable): stations, the trains
 * with their calling times, and the short links (walks, Underground) between stations. Pure data and search, no
 * Android: [plan] finds the earliest ways between stations from a given time, by the number of trains taken
 * (a round-based connection scan). Times are minutes after midnight of [firstDay]; a train's day offsets say on
 * which days it runs.
 */
class TrainTimetable private constructor(
    val firstDay: LocalDate,
    val days: Int,
    val crs: Array<String>,
    val names: Array<String>,
    val lat: DoubleArray,
    val lon: DoubleArray,
    private val tripFirst: IntArray,      // first stop of each train in the flat stop arrays; one extra at the end
    private val tripToc: IntArray,
    private val tripDayStart: IntArray,   // run days of each train in [dayList]; one extra at the end
    private val dayList: IntArray,
    private val stopStn: IntArray,
    private val stopArr: IntArray,        // NONE at a first stop
    private val stopDep: IntArray,        // NONE at a last stop
    private val linkA: IntArray,
    private val linkB: IntArray,
    private val linkMin: IntArray,
    private val linkKind: CharArray,
) {
    val count: Int get() = crs.size
    val tripCount: Int get() = tripToc.size

    /** One part of a journey: a train ([kind] 'T', with the stations it calls at between [from] and [to]) or a walk ('W') or Underground ride ('U') between stations. */
    class Leg(val kind: Char, val from: Int, val to: Int, val dep: Int, val arr: Int, val calling: IntArray)

    class Itinerary(val legs: List<Leg>, val walkInMin: Int, val walkOutMin: Int) {
        val dep: Int get() = (legs.firstOrNull { it.kind == 'T' } ?: legs.first()).dep
        val arr: Int get() = legs.last().arr
        /** Changes of train; each Underground ride or walk between stations, including one at the end, counts as one more. */
        val changes: Int get() = if (legs.none { it.kind == 'T' }) 0 else legs.size - 1
    }

    /** The last day offset with a full day of trains (the header can promise more days than the file holds); -1 when none. */
    val lastFullDay: Int by lazy {
        val per = IntArray(days)
        for (d in dayList) if (d in 0 until days) per[d]++
        val max = per.maxOrNull() ?: 0
        var last = -1
        for (d in 0 until days) if (per[d] * 4 >= max && max > 0) last = d
        last
    }

    /** The day offsets with a full day of trains (the first day of a file made part way through a day holds only the tail of it). */
    val fullDays: List<Int> by lazy {
        val per = IntArray(days)
        for (d in dayList) if (d in 0 until days) per[d]++
        val max = per.maxOrNull() ?: 0
        (0 until days).filter { max > 0 && per[it] * 4 >= max }
    }

    /** Minutes after midnight of [firstDay] at which the trains in the file run out. */
    val coveredEnd: Int get() = (lastFullDay + 1) * 1440

    /** The last day the file has trains for. */
    val lastDate: LocalDate get() = firstDay.plusDays(maxOf(lastFullDay, 0).toLong())

    /** The day [date] as an offset from [firstDay], or -1 when the timetable does not cover it. */
    fun dayOf(date: LocalDate): Int {
        val d = (date.toEpochDay() - firstDay.toEpochDay()).toInt()
        return if (d in 0 until days) d else -1
    }

    /**
     * Ways from the [origins] (each with the minutes of walking to reach it) to the [dests] (each with the minutes of walking
     * on from it), leaving no earlier than [start] (stations flagged in [blocked] cannot be boarded or left), one for each number of trains up to [maxTrains] that arrives earlier than
     * any with fewer; the fewest trains first. Empty when nothing runs in the next [horizonMin] minutes.
     */
    fun plan(origins: IntArray, originWalk: IntArray, dests: IntArray, destWalk: IntArray, start: Int, maxTrains: Int = 5, horizonMin: Int = 20 * 60, blocked: BooleanArray? = null, tube: Boolean = true): List<Itinerary> {
        val n = count
        // With the Underground off, each Underground link becomes a walk between the same two stations.
        effMin = if (tube) linkMin else IntArray(linkMin.size) { i -> if (linkKind[i] == 'U') walkMinutes(linkA[i], linkB[i], linkMin[i]) else linkMin[i] }
        effKind = if (tube) linkKind else CharArray(linkKind.size) { i -> if (linkKind[i] == 'U') 'W' else linkKind[i] }
        // Trains running in the window, as one connection for each pair of calls, in order of departure.
        var inst = 0
        var conns = 0
        val instTrip = IntArray(tripCount * 2 + 16)
        val instBase = IntArray(instTrip.size)
        var cap = instTrip.size
        var tripArr = instTrip; var baseArr = instBase
        val end = start + horizonMin
        for (t in 0 until tripCount) {
            val f = tripFirst[t]; val l = tripFirst[t + 1] - 1
            val first = stopDep[f]; val last = stopArr[l]
            if (first == NONE || last == NONE) continue
            for (di in tripDayStart[t] until tripDayStart[t + 1]) {
                val b = dayList[di] * 1440
                if (b + last < start || b + first > end) continue
                if (inst == cap) { cap *= 2; tripArr = tripArr.copyOf(cap); baseArr = baseArr.copyOf(cap) }
                tripArr[inst] = t; baseArr[inst] = b; inst++
                conns += l - f
            }
        }
        val cDep = IntArray(conns); val cArr = IntArray(conns); val cFrom = IntArray(conns); val cTo = IntArray(conns); val cInst = IntArray(conns); val cPos = IntArray(conns)
        var c = 0
        for (i in 0 until inst) {
            val t = tripArr[i]; val b = baseArr[i]
            for (p in tripFirst[t] until tripFirst[t + 1] - 1) {
                val d = stopDep[p]; val a = stopArr[p + 1]
                if (d == NONE || a == NONE) continue
                cDep[c] = b + d; cArr[c] = b + a; cFrom[c] = stopStn[p]; cTo[c] = stopStn[p + 1]; cInst[c] = i; cPos[c] = p
                c++
            }
        }
        conns = c
        val order = LongArray(conns) { (cDep[it].toLong() shl 32) or it.toLong() }
        order.sort()

        val arrAt = Array(maxTrains + 1) { IntArray(n) { INF } }
        val kind = Array(maxTrains + 1) { ByteArray(n) }           // how the label was made in that round
        val board = Array(maxTrains + 1) { IntArray(n) }            // train: the connection boarded; link: the station left
        val alight = Array(maxTrains + 1) { IntArray(n) }           // train: the connection left at
        val via = ByteArray(n)   // how each station's latest label was reached: 0 start, 1 by train, 2 by walk or ride
        for (o in origins.indices) {
            val s = origins[o]; val t = start + originWalk[o]
            if (t < arrAt[0][s]) { arrAt[0][s] = t; kind[0][s] = ORIGIN }
        }
        applyLinks(arrAt[0], kind[0], board[0], via, origins)
        val out = ArrayList<Itinerary>()
        var bestSoFar = INF
        val onboard = IntArray(inst)
        for (k in 1..maxTrains) {
            val prev = arrAt[k - 1]
            val cur = arrAt[k]
            System.arraycopy(prev, 0, cur, 0, n)
            val prevVia = via.copyOf()
            java.util.Arrays.fill(onboard, -1)
            for (o in order) {
                val ci = (o and 0xFFFFFFFFL).toInt()
                val d = cDep[ci]
                val inI = cInst[ci]
                var on = onboard[inI]
                if (on < 0 || prev[cFrom[ci]] < prev[cFrom[onboard[inI]]]) {
                    // A train can be boarded at several stops that are reached; the one reached soonest (the shortest walk from the start) is used.
                    if (blocked != null && blocked[cFrom[ci]]) continue
                    val a = prev[cFrom[ci]]
                    if (a == INF) continue
                    if (a + (when (prevVia[cFrom[ci]].toInt()) { 1 -> MIN_CHANGE; 2 -> MIN_BOARD; else -> 0 }) > d) continue
                    on = ci; onboard[inI] = ci
                }
                val to = cTo[ci]
                if (cArr[ci] < cur[to] && (blocked == null || !blocked[to])) {
                    cur[to] = cArr[ci]; kind[k][to] = TRAIN; board[k][to] = on; alight[k][to] = ci
                    via[to] = 1
                }
            }
            applyLinks(cur, kind[k], board[k], via, null)
            // The best way to finish with this many trains.
            var bestArr = INF; var bestD = -1
            for (j in dests.indices) {
                val a = cur[dests[j]]
                if (a != INF && a + destWalk[j] < bestArr) { bestArr = a + destWalk[j]; bestD = j }
            }
            if (bestD >= 0 && bestArr < bestSoFar) {
                bestSoFar = bestArr
                out.add(build(k, dests[bestD], origins, originWalk, destWalk[bestD], kind, board, alight, cDep, cArr, cFrom, cTo, cInst, cPos, baseArr, tripArr))
            }
        }
        return out
    }

    /** Links out from stations reached by train (or the starting ones): the walk or ride is one more label, not a train. */
    private fun applyLinks(cur: IntArray, kind: ByteArray, board: IntArray, via: ByteArray, origins: IntArray?) {
        val snap = cur.copyOf()
        for (i in linkA.indices) {
            for (dir in 0..1) {
                val a = if (dir == 0) linkA[i] else linkB[i]
                val b = if (dir == 0) linkB[i] else linkA[i]
                if (snap[a] == INF) continue
                val fromOk = if (origins != null) kind[a] == ORIGIN else (kind[a] == TRAIN)
                if (!fromOk) continue
                val t = snap[a] + effMin[i]
                if (t < cur[b]) { cur[b] = t; kind[b] = if (effKind[i] == 'U') UNDERGROUND else WALK; board[b] = a; via[b] = 2 }
            }
        }
    }

    private fun build(
        k: Int, dest: Int, origins: IntArray, originWalk: IntArray, walkOut: Int,
        kind: Array<ByteArray>, board: Array<IntArray>, alight: Array<IntArray>,
        cDep: IntArray, cArr: IntArray, cFrom: IntArray, cTo: IntArray, cInst: IntArray, cPos: IntArray, baseArr: IntArray, tripArr: IntArray,
    ): Itinerary {
        val legs = ArrayList<Leg>()
        var s = dest
        var r = k
        var walkIn: Int
        while (true) {
            while (r > 0 && kind[r][s] == NOKIND) r--
            val kd = kind[r][s]
            if (kd == ORIGIN || kd == NOKIND) { walkIn = originWalk[origins.indexOf(s).coerceAtLeast(0)]; break }
            if (kd == TRAIN) {
                val bc = board[r][s]; val ac = alight[r][s]
                val p0 = cPos[bc]; val p1 = cPos[ac] + 1
                val cs = IntArray(p1 - p0 + 1) { stopStn[p0 + it] }
                legs.add(Leg('T', cFrom[bc], cTo[ac], cDep[bc], cArr[ac], cs))
                s = cFrom[bc]; r -= 1
            } else {
                val a = board[r][s]
                // A link starts from where its station was reached in this same round; the times are those of the labels.
                legs.add(Leg(if (kd == UNDERGROUND) 'U' else 'W', a, s, 0, 0, intArrayOf(a, s)))
                s = a
            }
        }
        legs.reverse()
        // Times for the links: they start when the leg before arrives and take their minutes.
        for (i in legs.indices) {
            val l = legs[i]
            if (l.kind == 'T') continue
            val minutes = linkMinutes(l.from, l.to)
            val before = if (i > 0) legs[i - 1].arr else if (legs.size > 1) legs[1].dep - minutes else 0
            legs[i] = Leg(l.kind, l.from, l.to, before, before + minutes, l.calling)
        }
        return Itinerary(legs, walkIn, walkOut)
    }

    private var effMin: IntArray = linkMin
    private var effKind: CharArray = linkKind

    /** Minutes to walk between two stations on foot, a third as far again as the crow flies at 75 m a minute; [fallback] when a position is missing. */
    private fun walkMinutes(a: Int, b: Int, fallback: Int): Int {
        if (lat[a].isNaN() || lat[b].isNaN()) return fallback * 3
        return max(2, ceil(Router.dist(lat[a], lon[a], lat[b], lon[b]) * 1.3 / 75.0).toInt())
    }

    private fun linkMinutes(a: Int, b: Int): Int {
        for (i in linkA.indices) if ((linkA[i] == a && linkB[i] == b) || (linkA[i] == b && linkB[i] == a)) return effMin[i]
        return 0
    }

    /** The stations whose position is within [reachM] of the point, nearest first, at most [limit]. */
    fun near(la: Double, lo: Double, reachM: Double, limit: Int): List<Int> {
        val dLat = reachM / 111_320.0
        val cos = cos(Math.toRadians(la))
        val list = ArrayList<Pair<Int, Double>>()
        for (i in 0 until count) {
            if (lat[i].isNaN()) continue
            if (abs(lat[i] - la) > dLat) continue
            val d = Router.dist(la, lo, lat[i], lon[i])
            if (d <= reachM) list.add(Pair(i, d))
        }
        if (cos < 0.0) return emptyList()
        list.sortBy { it.second }
        return list.take(limit).map { it.first }
    }

    companion object {
        const val NONE = Int.MIN_VALUE
        const val INF = Int.MAX_VALUE / 2
        const val MIN_CHANGE = 5   // minutes to change trains at a station
        const val MIN_BOARD = 3    // minutes to spare to board after a walk or ride between stations
        private const val NOKIND: Byte = 0
        private const val ORIGIN: Byte = 1
        private const val TRAIN: Byte = 2
        private const val WALK: Byte = 3
        private const val UNDERGROUND: Byte = 4

        /** Reads the file; null when it is missing or not a timetable. */
        fun read(file: File): TrainTimetable? {
            if (!file.isFile) return null
            var first: LocalDate? = null
            var dayCount = 0
            val crs = ArrayList<String>(); val names = ArrayList<String>(); val la = ArrayList<Double>(); val lo = ArrayList<Double>()
            val tocList = ArrayList<String>(); val tocIndex = HashMap<String, Int>()
            val tripFirst = IntList(); val tripToc = IntList(); val dayStart = IntList(); val dayList = IntList()
            val sStn = IntList(); val sArr = IntList(); val sDep = IntList()
            val lA = IntList(); val lB = IntList(); val lM = IntList(); val lK = ArrayList<Char>()
            file.bufferedReader(Charsets.UTF_8, 1 shl 16).use { r ->
                while (true) {
                    val line = r.readLine() ?: break
                    if (line.length < 3) continue
                    when (line[0]) {
                        'H' -> {
                            val p = line.split('\t')
                            if (p.size >= 4) { first = runCatching { LocalDate.parse(p[2]) }.getOrNull(); dayCount = p[3].toIntOrNull() ?: 0 }
                        }
                        'S' -> {
                            val p = line.split('\t')
                            crs.add(p.getOrElse(1) { "" }); names.add(p.getOrElse(2) { "" })
                            la.add(p.getOrNull(3)?.toDoubleOrNull() ?: Double.NaN); lo.add(p.getOrNull(4)?.toDoubleOrNull() ?: Double.NaN)
                        }
                        'T' -> {
                            val t1 = line.indexOf('\t', 2); if (t1 < 0) continue
                            val t2 = line.indexOf('\t', t1 + 1); if (t2 < 0) continue
                            tripFirst.add(sStn.size)
                            dayStart.add(dayList.size)
                            var i = 2
                            while (i < t1) {
                                var j = line.indexOf(',', i); if (j !in 0..t1) j = t1
                                dayList.add(line.substring(i, j).toInt()); i = j + 1
                            }
                            val toc = line.substring(t1 + 1, t2)
                            tripToc.add(tocIndex.getOrPut(toc) { tocList.add(toc); tocList.size - 1 })
                            i = t2 + 1
                            val len = line.length
                            while (i < len) {
                                var e = line.indexOf(';', i); if (e < 0) e = len
                                val c1 = line.indexOf(',', i); val c2 = line.indexOf(',', c1 + 1)
                                val stn = line.substring(i, c1).toInt()
                                val a = if (c2 - c1 > 1) line.substring(c1 + 1, c2).toInt() else NONE
                                val d = if (e - c2 > 1) line.substring(c2 + 1, e).toInt() else a
                                sStn.add(stn); sArr.add(a); sDep.add(d)
                                i = e + 1
                            }
                        }
                        'L' -> {
                            val p = line.split('\t')
                            if (p.size >= 5) { lA.add(p[1].toInt()); lB.add(p[2].toInt()); lM.add(p[3].toInt()); lK.add(p[4][0]) }
                        }
                    }
                }
            }
            val f = first ?: return null
            if (crs.isEmpty() || tripToc.size == 0 || dayCount <= 0) return null
            tripFirst.add(sStn.size); dayStart.add(dayList.size)
            return TrainTimetable(
                f, dayCount, crs.toTypedArray(), names.toTypedArray(), la.toDoubleArray(), lo.toDoubleArray(),
                tripFirst.toArray(), tripToc.toArray(), dayStart.toArray(), dayList.toArray(), sStn.toArray(), sArr.toArray(), sDep.toArray(),
                lA.toArray(), lB.toArray(), lM.toArray(), lK.toCharArray(),
            )
        }
    }

    private class IntList {
        private var a = IntArray(1024)
        var size = 0
            private set
        fun add(v: Int) { if (size == a.size) a = a.copyOf(size * 2); a[size++] = v }
        fun toArray(): IntArray = a.copyOf(size)
    }
}
