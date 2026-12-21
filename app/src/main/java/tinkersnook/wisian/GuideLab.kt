package tinkersnook.wisian

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tinkersnook.wisian.engine.Mode
import tinkersnook.wisian.ui.distanceText

/**
 * A quick test of the line that long trips follow. Reading the main roads for the trip takes about ten seconds, against minutes
 * for the whole trip, and the trip found is about 2% longer than that line, so the length of the line says how good a trip will be.
 * It makes the line on foot several ways (trunk roads dearer, smaller cells, motorways let in), tries the footway on the old Severn
 * Bridge with an ordinary search between Aust and Chepstow, and ends with the whole trip found three ways (as now, shortest way, and a finer guide).
 */
object GuideLab {
    var report by mutableStateOf("")
    var running by mutableStateOf(false)

    private val severnEast = Pair(51.6096, -2.6217)   // Aust, at the east end of the old Severn Bridge
    private val severnWest = Pair(51.6419, -2.6761)   // Chepstow
    private val grOats = Destination("John O Groats", 58.6373, -3.0689)

    private fun line(text: String) { report += text + "\n" }

    suspend fun run() {
        if (running || Directions.busy) return
        running = true
        report = ""
        try {
            val file = Directions.activeFile()
            val from = NavRuntime.estimate()
            if (file == null) { line("No map is open."); return }
            if (from == null) { line("Your position is not set, so no guide can start. Set it, then run this again."); return }
            val to = Directions.destination ?: grOats
            line("Guide test on foot from your position to " + to.name + ". Each line is the guide's length, its points, and the seconds it took.")
            line("This takes about ten minutes and the report fills in as it goes. Copy it when the last line says Finished.")
            val variants = listOf(
                "As used now (on foot every road class costs the same; cells of 2 km)" to Directions.GuideTune(),
                "Cells of 1 km (follows the roads more closely, so reads longer)" to Directions.GuideTune(floorM = 1_000.0),
            )
            for ((name, tune) in variants) {
                line("")
                line(name + ":")
                val text = withContext(Dispatchers.Default) { Directions.guideTest(file, from, to, Mode.FOOT, tune) { false } }
                line("  " + text)
            }
            line("")
            line("Old Severn Bridge, Aust to Chepstow, by an ordinary search (about 5 mi if the footway is on the map and can be walked; none if it is not):")
            for (mode in listOf(Mode.FOOT, Mode.BIKE)) {
                val metres = withContext(Dispatchers.Default) { runCatching { Directions.shortTest(file, severnEast, severnWest, mode) { false } }.getOrNull() }
                line("  " + mode.name.lowercase() + ": " + (if (metres == null) "no way found" else distanceText(metres, NavRuntime.imperial)))
            }
            val keep = NavRuntime.footPaths
            try {
                val trips = listOf(
                    Triple("Whole trip as it is found now (footpaths favoured)", true, Directions.GuideTune()),
                    Triple("Whole trip, shortest way (footpaths not favoured)", false, Directions.GuideTune()),
                    Triple("Whole trip, footpaths favoured, guide with cells of 1 km", true, Directions.GuideTune(floorM = 1_000.0)),
                )
                for ((name, paths, tune) in trips) {
                    line("")
                    line(name + ":")
                    NavRuntime.footPaths = paths
                    line("  " + withContext(Dispatchers.Default) { runCatching { Directions.tripTest(file, from, to, Mode.FOOT, tune) { false } }.getOrElse { "failed: " + (it.message ?: it.javaClass.simpleName) } })
                }
            } finally { NavRuntime.footPaths = keep }
        } finally {
            line("Finished.")
            running = false
        }
    }
}
