package tinkersnook.wisian

import android.annotation.SuppressLint
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.security.MessageDigest

/**
 * Bus stops and routes for the maps on this phone, fetched from a web address the person sets (a folder holding the
 * files the busexport tool publishes, with its manifest.json). Each map's files are named after the map and sit beside it.
 */
@SuppressLint("StaticFieldLeak")   // holds only the application context
object BusUpdate {
    /** The address of the folder holding manifest.json, rail.json and the data files: the one chosen, else Wisian's own. */
    var source by mutableStateOf(DEFAULT_SOURCE)
        private set
    /** Whether the data on the phone is refreshed on its own when the app opens (once a few hours have passed). */
    var auto by mutableStateOf(true)
        private set
    var busy by mutableStateOf("")
        private set
    var message by mutableStateOf("")
    /** What the last update was for ("bus", "train" or "both"), so the Buses and Trains lines in Maps each show only their own messages. */
    var messageKind by mutableStateOf("")
    /** Counts up when files on the phone change, so lists showing them redraw. */
    var changed by mutableIntStateOf(0)
        private set

    const val DEFAULT_SOURCE = "https://tinkersnook.github.io/Wisian-Data/"
    private const val AUTO_GAP_MS = 6L * 3_600_000L

    private lateinit var app: Context
    private val prefs get() = app.getSharedPreferences("bus", Context.MODE_PRIVATE)

    fun init(context: Context) {
        app = context.applicationContext
        source = prefs.getString("source", "").orEmpty().ifBlank { DEFAULT_SOURCE }
        auto = prefs.getBoolean("auto", true)
    }

    fun saveSource(address: String) {
        source = address.trim()
        prefs.edit { putString("source", source) }
    }

    fun saveAuto(on: Boolean) {
        auto = on
        prefs.edit { putBoolean("auto", on) }
    }

    /** False when downloads must wait for Wi-Fi ([wifiOnly]) and the phone is on mobile data. */
    fun mayUse(wifiOnly: Boolean): Boolean = !(wifiOnly && Wifi.onMobileData(app))

    /**
     * When the app opens: refreshes the train and bus data already on the phone from the data address, at most once every few hours,
     * and on Wi-Fi unless [wifiOnly] is off. Only files that changed are fetched; a failed or offline check is silent and tried again next time.
     */
    fun autoUpdate(maps: List<MapEntry>, wifiOnly: Boolean) {
        if (!auto || busy.isNotEmpty() || maps.isEmpty()) return
        if (System.currentTimeMillis() - prefs.getLong("last_auto", 0L) < AUTO_GAP_MS) return
        if (!mayUse(wifiOnly)) return
        val dir = maps.first().file.parentFile ?: return
        val trains = hasTrains(dir)
        val buses = BusClip.sourceMaps(dir).isNotEmpty() || DataShare.busFiles(dir).isNotEmpty()
        if (trains || buses) update(maps, buses, trains, quiet = true)
    }

    /** Called after bus or train files were put on the phone by other means, so lists showing them redraw. */
    fun refresh() { changed++ }

    /** True when bus stops for [map] are on the phone. */
    fun has(map: File): Boolean = BusData.exists(map)

    /** Size and date of the bus files beside [map], or empty when there are none. */
    fun summary(map: File, size: (Long) -> String, date: (Long) -> String): String {
        val stops = BusData.fileFor(map).takeIf { it.isFile } ?: return ""
        val lines = BusData.linesFor(map).takeIf { it.isFile }
        return size(stops.length() + (lines?.length() ?: 0L)) + " · " + date(stops.lastModified()) + if (lines == null) " · stops only" else ""
    }

    /** What bus data is on the phone whichever maps are (it stands alone): "Great Britain · 68 MB · 21 Nov"; empty when there is none. */
    fun dataSummary(dir: File, size: (Long) -> String, date: (Long) -> String): String {
        val sets = BusClip.sourceMaps(dir)
        if (sets.isEmpty()) return ""
        val files = sets.flatMap { s -> listOf(".bus", ".bus.routes", ".bus.lines").map { File(dir, s.name + it) } }.filter { it.isFile }
        val names = sets.joinToString(", ") { MapStore.title(it.name) }
        return names + " · " + size(files.sumOf { it.length() }) + " · " + date(files.maxOf { it.lastModified() })
    }

    /** What bus data is on the phone, as [dataSummary]; for stops without routes just their size and date. Empty when there is none. */
    fun busSummary(dir: File, size: (Long) -> String, date: (Long) -> String): String {
        dataSummary(dir, size, date).let { if (it.isNotEmpty()) return it }
        val files = DataShare.busFiles(dir)
        if (files.isEmpty()) return ""
        return size(files.sumOf { it.length() }) + " · " + date(files.maxOf { it.lastModified() }) + " · stops only"
    }

    /** Removes all bus data (every map's stops, routes and lines, and those made for cut maps) to free the space. */
    fun deleteBuses(dir: File) {
        BusWindow.clear()
        dir.listFiles { f -> f.isFile && (DataShare.isBus(f.name) || f.name.endsWith(".bus.cut") || f.name.endsWith(".bus.times")) }?.forEach { it.delete() }
        changed++
    }

    private fun trainFiles(dir: File) = listOf(NationalRail.waysFile(dir), NationalRail.stationsFile(dir), NationalRail.timetableFile(dir), NationalRail.tubeFile(dir))

    /** True when national train files are on the phone. */
    fun hasTrains(dir: File): Boolean = trainFiles(dir).any { it.isFile }

    /** Size and date of the national train files, or empty when there are none. */
    fun trainsSummary(dir: File, size: (Long) -> String, date: (Long) -> String): String {
        val present = trainFiles(dir).filter { it.isFile }
        if (present.isEmpty()) return ""
        return size(present.sumOf { it.length() }) + " · " + date(present.maxOf { it.lastModified() }) + (timetableDays(dir)?.let { " · times for $it" } ?: "")
    }

    /** The days the train timetable holds, such as "14–20 Dec", read from its first line; null when it has none. */
    private fun timetableDays(dir: File): String? = runCatching {
        val head = NationalRail.timetableFile(dir).takeIf { it.isFile }?.bufferedReader()?.use { it.readLine() }?.split('\t') ?: return null
        if (head.size < 4 || head[0] != "H") return null
        val first = java.time.LocalDate.parse(head[2])
        val last = first.plusDays(head[3].toLong() - 1)
        val f = java.time.format.DateTimeFormatter.ofPattern("d MMM", java.util.Locale.UK)
        when {
            last == first -> first.format(f)
            last.month == first.month -> first.dayOfMonth.toString() + "–" + last.format(f)
            else -> first.format(f) + "–" + last.format(f)
        }
    }.getOrNull()

    /** Removes the national train files (and the network saved from them) to free the space. */
    fun deleteTrains(dir: File) {
        (trainFiles(dir) + NationalRail.netFile(dir)).forEach { it.delete() }
        changed++
    }

    /** Gets the bus files for [maps] that the manifest lists and that differ from what is on the phone. Runs in the background. */
    fun update(maps: List<MapEntry>, buses: Boolean = true, trains: Boolean = false, quiet: Boolean = false) {
        messageKind = if (buses && trains) "both" else if (buses) "bus" else "train"
        // One address per line (or separated by spaces or commas): the first is used, the others are back-ups.
        val bases = source.split('\n', ' ', ',', '\t').map { it.trim() }.filter { it.isNotEmpty() }.map { if (it.endsWith("/")) it else "$it/" }
        if (bases.isEmpty()) { message = "Enter the data address first."; return }
        if (bases.any { !it.startsWith("https://") }) { message = "Data addresses must start with https://"; return }
        if (busy.isNotEmpty()) return
        busy = if (buses) "Checking for bus data…" else "Checking for train data…"
        message = ""
        Thread {
            try {
                // The first address whose list can be read is the one used; a file it cannot give comes from the next.
                var manifest: JSONObject? = null
                var failure: Exception? = null
                var first = 0
                for ((k, b) in bases.withIndex()) {
                    try { manifest = JSONObject(fetchText(b + "manifest.json")); first = k; break } catch (e: Exception) { if (failure == null) failure = e }
                }
                val listed = manifest ?: throw (failure ?: java.io.IOException("no address could be reached"))
                val order = bases.drop(first) + bases.take(first)
                val files = listed.getJSONArray("files")
                var got = 0
                var found = 0
                for (m in if (buses) maps else emptyList()) {
                    for (i in 0 until files.length()) {
                        val e = files.getJSONObject(i)
                        if (!e.optString("map").equals(m.name, ignoreCase = true)) continue
                        found++
                        val name = m.name + e.getString("name").removePrefix(e.optString("map"))
                        val dest = File(m.file.parentFile, name)
                        val sum = e.optString("sha256")
                        if (dest.isFile && sum.isNotEmpty() && sha256(dest) == sum) continue
                        busy = "Getting $name"
                        val rel = URLEncoder.encode(e.getString("name"), "UTF-8").replace("+", "%20")
                        var last: Exception? = null
                        var done = false
                        for (b in order) {
                            try { download(b + rel, dest, sum); done = true; break } catch (x: Exception) { last = x }
                        }
                        if (!done) throw last ?: java.io.IOException("could not get $name")
                        got++
                    }
                }
                val railGot = if (trains) maps.firstOrNull()?.file?.parentFile?.let { updateRail(order, it) } ?: 0 else 0
                val busText = if (!buses) "" else if (found == 0) "The list has no bus data for these maps." else if (got == 0) "Bus data is up to date." else "Bus data updated."
                val trainText = if (!trains) "" else if (railGot > 0) "Train data updated." else "Train data is up to date."
                message = if (quiet) "" else listOf(busText, trainText).filter { it.isNotEmpty() }.joinToString(" ")
                if (quiet) prefs.edit { putLong("last_auto", System.currentTimeMillis()) }
            } catch (e: Exception) {
                message = if (quiet) "" else "Could not get the data: " + (if (e is java.io.IOException) SecureNet.explain(e) else e.message ?: e.toString())
            } finally {
                busy = ""
                changed++
            }
        }.start()
    }

    /**
     * Gets the national rail files (listed in rail.json beside manifest.json) into [dir] when they differ from those on the phone.
     * Returns how many were fetched; the national railway is optional, so an address without rail.json gives 0.
     */
    private fun updateRail(order: List<String>, dir: File): Int {
        var listed: JSONObject? = null
        for (b in order) { try { listed = JSONObject(fetchText(b + "rail.json")); break } catch (_: Exception) { } }
        val files = listed?.optJSONArray("files") ?: return 0
        val allowed = setOf(NationalRail.waysFile(dir).name, NationalRail.stationsFile(dir).name, NationalRail.timetableFile(dir).name, NationalRail.tubeFile(dir).name)
        var got = 0
        for (i in 0 until files.length()) {
            val e = files.getJSONObject(i)
            val name = e.optString("name")
            if (name !in allowed) continue
            val dest = File(dir, name)
            val sum = e.optString("sha256")
            if (dest.isFile && sum.isNotEmpty() && sha256(dest) == sum) continue
            busy = "Getting $name"
            val rel = URLEncoder.encode(name, "UTF-8").replace("+", "%20")
            var last: Exception? = null
            var done = false
            for (b in order) {
                try { download(b + rel, dest, sum); done = true; break } catch (x: Exception) { last = x }
            }
            if (!done) throw last ?: java.io.IOException("could not get $name")
            got++
        }
        return got
    }

    private fun fetchText(url: String): String {
        val c = SecureNet.open(url)
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        try {
            if (c.responseCode != 200) throw java.io.IOException("the server answered ${c.responseCode} for $url")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    /** Downloads [url] beside [dest] as a partial file, checks it against [sum] when given, then replaces [dest]. */
    private fun download(url: String, dest: File, sum: String) {
        val part = File(dest.parentFile, dest.name + ".part")
        val c = SecureNet.open(url)
        c.connectTimeout = 15_000
        c.readTimeout = 60_000
        try {
            if (c.responseCode != 200) throw java.io.IOException("the server answered ${c.responseCode} for $url")
            c.inputStream.use { input -> part.outputStream().use { input.copyTo(it) } }
        } finally {
            c.disconnect()
        }
        if (sum.isNotEmpty() && sha256(part) != sum) {
            part.delete()
            throw java.io.IOException("${dest.name} did not arrive intact")
        }
        dest.delete()
        if (!part.renameTo(dest)) { part.delete(); throw java.io.IOException("could not save ${dest.name}") }
    }

    private fun sha256(f: File): String {
        val d = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) { val n = input.read(buf); if (n < 0) break; d.update(buf, 0, n) }
        }
        return d.digest().joinToString("") { "%02x".format(it) }
    }
}
