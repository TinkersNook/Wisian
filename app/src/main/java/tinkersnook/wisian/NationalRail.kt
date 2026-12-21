package tinkersnook.wisian

import tinkersnook.wisian.engine.RoadKind
import tinkersnook.wisian.engine.RoadWay
import tinkersnook.wisian.engine.Router
import tinkersnook.wisian.engine.TrainTimetable
import java.io.File

/**
 * The national railway (main lines and stations of Great Britain) from the rail files the railnational tool publishes,
 * kept beside the maps. It is used for train trips that leave the loaded map. File work: call off the main thread.
 */
object NationalRail {
    class Data(val ways: List<RoadWay>, val stations: List<Station>)

    fun waysFile(dir: File) = File(dir, "national.rail.ways")
    fun stationsFile(dir: File) = File(dir, "national.rail.st")
    fun netFile(dir: File) = File(dir, "national.rail.net")
    fun timetableFile(dir: File) = File(dir, "national.rail.tt")
    fun tubeFile(dir: File) = File(dir, "national.rail.tube")

    private var timetableHeld: Triple<String, Long, TrainTimetable>? = null

    /** Lets go of the timetable held in memory; it is read again when next needed. */
    fun dropCaches() { timetableHeld = null }

    /** The train timetable beside the maps, kept in memory once read; null when there is none or it cannot be read. File work: call off the main thread. */
    fun timetable(dir: File): TrainTimetable? {
        val f = timetableFile(dir)
        if (!f.isFile) return null
        val key = f.lastModified() * 31 + f.length()
        timetableHeld?.let { if (it.first == dir.path && it.second == key) return it.third }
        val t = runCatching { TrainTimetable.read(f) }.getOrNull() ?: return null
        timetableHeld = Triple(dir.path, key, t)
        return t
    }

    fun ready(dir: File?): Boolean = dir != null && waysFile(dir).isFile && stationsFile(dir).isFile

    /** Identifies the files the saved network was built from. */
    fun stamp(dir: File): Long = (waysFile(dir).lastModified() * 31 + waysFile(dir).length()) * 31 + stationsFile(dir).length()

    private var listed: Triple<String, Long, List<Station>>? = null
    private var entries: Triple<String, Long, List<PlaceEntry>>? = null

    /** The stations, in the order of the file. */
    fun stations(dir: File): List<Station> {
        val key = stamp(dir)
        listed?.let { if (it.first == dir.path && it.second == key) return it.third }
        val out = ArrayList<Station>()
        runCatching {
            stationsFile(dir).forEachLine { line ->
                val p = line.split('\t')
                if (p.size >= 4 && p[0] == "S") {
                    val la = p[2].toDoubleOrNull(); val lo = p[3].toDoubleOrNull()
                    // The map sometimes holds the name with a translation after it ("London St. Pancras International fr Londres-St Pancras International").
                    val name = p[1].replace(Regex(" (fr|cy|gd|ga) [A-Z].*$"), "").trim()
                    if (la != null && lo != null && name.isNotBlank()) out.add(Station(name, la, lo))
                }
            }
        }
        out.sortWith(compareBy({ it.lat }, { it.lon }, { it.name }))
        listed = Triple(dir.path, key, out)
        return out
    }

    /** The place names of the stations, for searching. */
    fun entries(dir: File): List<PlaceEntry> {
        val key = stamp(dir)
        entries?.let { if (it.first == dir.path && it.second == key) return it.third }
        val list = stations(dir).map { PlaceEntry(it.name, false, it.lat, it.lon, "") }
        entries = Triple(dir.path, key, list)
        return list
    }

    /** The station nearest to a spot and within [reachM] of it, if there is one. */
    fun near(list: List<Station>, lat: Double, lon: Double, reachM: Double): Station? {
        var best: Station? = null
        var bestM = reachM
        for (s in list) {
            val d = Router.dist(lat, lon, s.lat, s.lon)
            if (d <= bestM) { bestM = d; best = s }
        }
        return best
    }

    /** The track and stations from the files, or null when they cannot be read. */
    fun read(dir: File): Data? = runCatching { Data(readWays(waysFile(dir)), stations(dir)) }.getOrNull()

    /** The Underground tunnels from their file (made by the railnational tool), for drawing Underground rides; null when there is none. */
    fun readTube(dir: File): List<RoadWay>? = if (tubeFile(dir).isFile) runCatching { readWays(tubeFile(dir)) }.getOrNull()?.takeIf { it.isNotEmpty() } else null

    private fun readWays(file: File): List<RoadWay> {
        val ways = ArrayList<RoadWay>()
        file.forEachLine { line ->
            val p = line.split('\t')
            if (p.size >= 3 && p[0] == "R") {
                val pts = p[2].split(';')
                val la = DoubleArray(pts.size); val lo = DoubleArray(pts.size)
                var ok = pts.size >= 2
                for ((i, s) in pts.withIndex()) {
                    val c = s.indexOf(',')
                    val a = if (c > 0) s.substring(0, c).toDoubleOrNull() else null
                    val b = if (c > 0) s.substring(c + 1).toDoubleOrNull() else null
                    if (a == null || b == null) { ok = false; break }
                    la[i] = a; lo[i] = b
                }
                if (ok) ways.add(RoadWay(ways.size.toLong(), RoadKind.RAIL, la, lo, p[1].ifEmpty { null }))
            }
        }
        return ways
    }
}
