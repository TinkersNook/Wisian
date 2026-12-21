package tinkersnook.wisian.ui

import androidx.compose.runtime.mutableStateMapOf
import tinkersnook.wisian.Replayer
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/** What a log row shows. Computed in the background, one log at a time, and remembered between runs. */
class RowInfo(val blindS: Long, val outages: Int, val sensorsOff: List<String>, val maxDriftM: Double?, val hasGnss: Boolean, val planned: String? = null)

/**
 * Row details for the log list. [request] queues a file; the result appears in [info] (observed by the screen),
 * so opening the LOGS tab never waits for a log to be read. Results are saved next to the logs in index.json.
 */
object LogIndex {
    val info = mutableStateMapOf<String, RowInfo>()

    private val queued = HashSet<String>()
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "log-index").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
    private var loadedDir: String? = null

    fun key(file: File) = file.name + ":" + file.length()

    @Synchronized
    private fun ensureLoaded(dir: File) {
        if (loadedDir == dir.path) return
        loadedDir = dir.path
        runCatching {
            val o = JSONObject(File(dir, "index.json").readText())
            for (k in o.keys()) {
                val v = o.getJSONObject(k)
                val off = v.getJSONArray("off")
                info[k] = RowInfo(
                    v.getLong("b"), v.getInt("o"), List(off.length()) { off.getString(it) },
                    if (v.isNull("d")) null else v.getDouble("d"), v.getBoolean("g"),
                    if (v.has("p") && !v.isNull("p")) v.getString("p") else null,
                )
            }
        }
    }

    /** Queue [file] unless it is known or already queued. Safe to call from composition. */
    fun request(file: File, isRecording: Boolean) {
        if (isRecording) return
        val dir = file.parentFile ?: return
        val k = key(file)
        synchronized(this) {
            ensureLoaded(dir)
            if (info.containsKey(k) || !queued.add(k)) return
        }
        worker.execute {
            val summary = runCatching { LogSummaries.get(file) }.getOrNull()
            val replay = runCatching { Replayer.run(file) }.getOrNull()
            if (summary != null) {
                info[k] = RowInfo(
                    summary.blindS, summary.outages, summary.sensorsOff, replay?.maxDriftM,
                    replay?.truth?.isNotEmpty() ?: summary.track.isNotEmpty(),
                    summary.plannedName?.let { n -> (if (summary.plannedRetrace) "Retracing " else "") + n + (summary.plannedMode?.let { m -> " · " + modeWords(m) } ?: "") },
                )
                save(dir)
            }
            synchronized(this) { queued.remove(k) }
        }
    }

    @Synchronized
    private fun save(dir: File) {
        runCatching {
            val live = dir.listFiles { f -> f.extension == "jsonl" }?.map { key(it) }?.toSet() ?: emptySet()
            val o = JSONObject()
            for ((k, v) in info.toMap()) {
                if (k !in live) continue
                o.put(
                    k,
                    JSONObject().put("b", v.blindS).put("o", v.outages).put("off", JSONArray(v.sensorsOff))
                        .put("d", v.maxDriftM ?: JSONObject.NULL).put("g", v.hasGnss).put("p", v.planned ?: JSONObject.NULL),
                )
            }
            File(dir, "index.json").writeText(o.toString())
        }
    }
}

private fun modeWords(mode: String) = when (mode) {
    "FOOT" -> "on foot"
    "BIKE" -> "by bike"
    "BUS" -> "by bus"
    "CAR" -> "by car"
    "HORSE" -> "on horseback"
    else -> mode.lowercase()
}
