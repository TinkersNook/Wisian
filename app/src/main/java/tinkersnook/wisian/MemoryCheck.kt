package tinkersnook.wisian

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import tinkersnook.wisian.engine.Mode

/**
 * A check for where the phone's memory goes. It plans the chosen destination by car, bike, foot and horse (each twice, stopping in
 * between), noting the memory after each, then lets go of the big stores one at a time and notes how much each gave back.
 */
object MemoryCheck {
    var report by mutableStateOf("")
    var running by mutableStateOf(false)

    /** Steps that need the map view, set by the map screen: a name and what lets go of that part. */
    @Volatile var viewSteps: List<Pair<String, () -> Unit>> = emptyList()
    /** Puts back what [viewSteps] took off the map. */
    @Volatile var viewRestore: (() -> Unit)? = null

    private fun settle(): Long {
        repeat(2) { System.gc(); Runtime.getRuntime().runFinalization() }
        val rt = Runtime.getRuntime()
        return (rt.totalMemory() - rt.freeMemory()) / 1048576
    }

    private fun line(text: String) { report += text + "\n" }

    private fun nativeText(): String {
        val info = android.os.Debug.MemoryInfo()
        android.os.Debug.getMemoryInfo(info)
        return "app heap " + info.dalvikPss / 1024 + " MB, native " + info.nativePss / 1024 + " MB (as the system counts it)"
    }

    /** Writes the app's whole memory to a file beside the maps' app folder, for finding what fills it; returns the path, or a reason. */
    fun saveHeap(context: android.content.Context, name: String = "heap.hprof"): String {
        val dir = context.getExternalFilesDir(null) ?: return "No folder to save in."
        val file = java.io.File(dir, name)
        return try {
            System.gc()
            android.os.Debug.dumpHprofData(file.path)
            "Saved " + file.length() / 1048576 + " MB: " + file.path
        } catch (e: Exception) {
            "Could not save: " + (e.message ?: e.javaClass.simpleName)
        }
    }

    /** The test destination used when none has been chosen: far enough that the road search is at its biggest from the south coast. */
    private val testDestination = Destination("Birmingham New Street, Birmingham", 52.4778, -1.8985)

    /** Lists what the newest saved memory dump is made of, and keeps the list beside it as a text file. */
    suspend fun readDump(context: android.content.Context) {
        if (running) return
        running = true
        try {
            val dir = context.getExternalFilesDir(null)
            val file = dir?.listFiles { f -> f.name.endsWith(".hprof") }?.maxByOrNull { it.lastModified() }
            if (file == null) { report = "No saved memory dump found."; return }
            report = "Reading " + file.name + " (" + file.length() / 1048576 + " MB). This can take a few minutes…\n"
            val text = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { HeapSummary.summarise(file) }
            runCatching { java.io.File(file.parentFile, file.nameWithoutExtension + ".txt").writeText(text) }
            report = file.name + ":\n" + text
        } finally { running = false }
    }

    suspend fun run(context: android.content.Context) {
        val dest = Directions.destination ?: testDestination
        if (running) return
        running = true
        report = ""
        val first = NavRuntime.selectedMode
        var failureSaved = false
        try {
            line("Memory the app may use: " + Runtime.getRuntime().maxMemory() / 1048576 + " MB. In use now: " + settle() + " MB; " + nativeText())
            line("This takes about 20 minutes and the report fills in as it goes. Copy it when the last line says Finished.")
            line("Destination: " + dest.name)
            rounds@ for (round in 1..2) for (mode in listOf(Mode.CAR, Mode.BIKE, Mode.FOOT, Mode.HORSE)) {
                Directions.stop()
                NavRuntime.selectedMode = mode
                delay(400.milliseconds)
                val before = settle()
                // The memory left once the first route is stopped is what the next trip has to share the phone with, so it is saved for reading.
                if (round == 1 && mode == Mode.BIKE) {
                    line("Memory dump with the first route stopped ($before MB in use): " + saveHeap(context, "heap-after-route.hprof"))
                    context.getExternalFilesDir(null)?.let { dir ->
                        val dump = java.io.File(dir, "heap-after-route.hprof")
                        if (dump.isFile) line(kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { HeapSummary.summarise(dump, holders = false) })
                    }
                }
                val t0 = System.currentTimeMillis()
                Directions.go(dest)
                if (!Directions.busy && Directions.waiting) { line("Your position is not set, so no route can start. Set it, then run this again."); break@rounds }
                var waited = 0
                while (Directions.busy && waited < 1200) { delay(500.milliseconds); waited++ }
                // Lets the map settle on the route (it moves to show it) before the memory is read.
                delay((if (Directions.plan != null) 4000 else 300).milliseconds)
                val seconds = (System.currentTimeMillis() - t0) / 1000
                val p = Directions.plan
                val outcome = if (p != null) "found, " + (p.distanceM / 1000).toInt() + " km" else Directions.note.replace('\n', ' ').take(220)
                line("Round $round, ${mode.name.lowercase()}: $outcome. $seconds s" + (if (p != null && Directions.timing.isNotEmpty()) " (${Directions.timing})" else "") + ". In use before $before MB, after " + settle() + " MB.")
                // The first "too big" is also saved and listed: what is in memory then shows what a failed read leaves behind.
                if (!failureSaved && p == null && outcome.startsWith("This trip is too big")) {
                    failureSaved = true
                    line("Memory dump after that failure: " + saveHeap(context, "heap-after-failure.hprof"))
                    context.getExternalFilesDir(null)?.let { dir ->
                        val dump = java.io.File(dir, "heap-after-failure.hprof")
                        if (dump.isFile) line(kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { HeapSummary.summarise(dump, 25, holders = false) })
                    }
                }
            }
            line("")
            line("Letting go of stores one at a time (MB in use after each):")
            val start = settle()
            var was = start
            fun step(name: String, action: () -> Unit) {
                runCatching(action)
                val now = settle()
                line("  $name: " + (was - now) + " MB freed, now $now MB")
                was = now
            }
            step("elevation cache") { Dem.clearCache() }
            step("bus and timetable data") { BusData.dropCaches(); NationalRail.dropCaches(); BusWindow.clear() }
            step("place names and train network") { Directions.freeMemory() }
            step("the route and its lines") { Directions.stop() }
            for ((name, action) in viewSteps) step(name, action)
            line("Still held after all of these: $was MB (the app, its screens and the system's own share).")
            line("Total freed: " + (start - was) + " MB.")
            viewRestore?.invoke()
        } finally {
            NavRuntime.selectedMode = first
            line("Finished.")
            running = false
        }
    }
}
