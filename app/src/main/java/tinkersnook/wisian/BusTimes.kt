package tinkersnook.wisian

import java.io.File
import java.math.BigInteger
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** One ride to find departures for: the route number and the positions of the boarding and leaving stops. */
class BusRide(val route: String, val fromLat: Double, val fromLon: Double, val toLat: Double, val toLon: Double)

/**
 * A ride's departures today from its boarding stop, in minutes after midnight and in order. [outOfDate] is the date the
 * timetable was made when it no longer reaches today; [departures] is then empty.
 */
class BusDepartures(val departures: List<Int>, val outOfDate: LocalDate? = null)

/**
 * Departure times from the ".bus.times" file beside a map, whose lines pair with the rows of the ".bus.routes" file.
 * File work: call off the main thread.
 */
object BusTimes {
    private const val NEAR = 0.0001   // degrees within which two stop positions are the same stop

    /** For each of [dates], the departures for each of [rides]; null for a ride the files say nothing about. */
    fun find(dir: File, rides: List<BusRide>, dates: List<LocalDate>): List<List<BusDepartures?>> {
        val found = Array(dates.size) { Array(rides.size) { sortedSetOf<Int>() } }
        val known = BooleanArray(rides.size)
        var old: LocalDate? = null
        // The smallest files first, so a trip a regional map covers never reads the whole country's.
        for (map in BusClip.sourceMaps(dir).sortedBy { File(dir, it.name + ".bus.routes").length() }) {
            if (known.all { it }) break
            val times = File(dir, map.name + ".bus.times")
            val stops = File(dir, map.name + ".bus")
            val routes = File(dir, map.name + ".bus.routes")
            if (!times.isFile || !stops.isFile || !routes.isFile) continue
            runCatching {
                // Which stop rows of this file are each ride's two ends.
                val from = Array(rides.size) { HashSet<Int>() }
                val to = Array(rides.size) { HashSet<Int>() }
                stops.bufferedReader().useLines { lines ->
                    for ((n, row) in lines.drop(1).withIndex()) {
                        val a = row.indexOf('\t'); val b = row.indexOf('\t', a + 1)
                        if (a < 0 || b < 0) continue
                        val la = row.substring(0, a).toDoubleOrNull() ?: continue
                        val lo = row.substring(a + 1, b).toDoubleOrNull() ?: continue
                        for ((k, r) in rides.withIndex()) {
                            if (Math.abs(la - r.fromLat) < NEAR && Math.abs(lo - r.fromLon) < NEAR) from[k].add(n)
                            if (Math.abs(la - r.toLat) < NEAR && Math.abs(lo - r.toLon) < NEAR) to[k].add(n)
                        }
                    }
                }
                // Route rows that call at both ends in that order: row number -> (ride, minutes to the boarding stop).
                val wanted = HashMap<Int, ArrayList<Pair<Int, Int>>>()
                routes.bufferedReader().useLines { lines ->
                    for ((n, row) in lines.drop(1).withIndex()) {
                        val route = row.substringBefore('\t')
                        for ((k, r) in rides.withIndex()) {
                            if (route != r.route) continue
                            var board = -1
                            for (pair in row.substringAfterLast('\t').split(' ')) {
                                val stop = pair.substringBefore(':').toIntOrNull() ?: continue
                                if (board < 0 && stop in from[k]) board = pair.substringAfter(':').toIntOrNull() ?: -1
                                else if (board >= 0 && stop in to[k]) { wanted.getOrPut(n) { ArrayList() }.add(Pair(k, board)); break }
                            }
                        }
                    }
                }
                times.bufferedReader().use { reader ->
                    val head = reader.readLine()?.split('\t') ?: return@use
                    if (head.size < 3 || head[0] != "#wisian-bustimes 1") return@use
                    val first = LocalDate.parse(head[1])
                    val days = dates.map { ChronoUnit.DAYS.between(first, it).toInt() }
                    val length = head[2].toInt()
                    if (days.first() >= length) { old = first; return@use }
                    val sets = ArrayList<BigInteger>()
                    var row = 0
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.startsWith("D\t")) { sets.add(BigInteger(line.substring(2), 16)); continue }
                        for ((k, offset) in wanted[row] ?: emptyList<Pair<Int, Int>>()) {
                            known[k] = true
                            for (part in line.split(';')) {
                                val set = part.substringBefore(':').toIntOrNull() ?: continue
                                // Departures after midnight belong to the day before, so yesterday's run into this morning.
                                val dates1 = sets.getOrNull(set) ?: continue
                                var t = 0
                                for (d in part.substringAfter(':').split(',')) {
                                    t += d.toIntOrNull() ?: break
                                    for ((n, day) in days.withIndex()) {
                                        if (day in 0 until length && dates1.testBit(day)) found[n][k].add(t + offset)
                                        if (day in 1..length && t + offset >= 1440 && dates1.testBit(day - 1)) found[n][k].add(t + offset - 1440)
                                    }
                                }
                            }
                        }
                        row++
                    }
                }
            }
        }
        return dates.indices.map { n -> rides.indices.map { k -> if (known[k]) BusDepartures(found[n][k].toList()) else old?.let { BusDepartures(emptyList(), it) } } }
    }
}
