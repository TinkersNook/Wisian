package tinkersnook.wisian

import android.annotation.SuppressLint
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.util.zip.ZipFile
import kotlin.concurrent.thread
import kotlin.math.floor

/** Elevation tiles on the device: download, count and delete. Tiles feed hillshading and contour lines. */
@SuppressLint("StaticFieldLeak")   // holds only the application context
object DemStore {
    private const val BASE = "https://download.mapsforge.org/maps/dem/dem3"
    private const val MIRROR = "https://ftp-stud.hs-esslingen.de/pub/Mirrors/download.mapsforge.org/maps/dem/dem3"
    private const val GB_NEED_BYTES = 400L * 1024 * 1024
    private const val MAX_FAILS = 3

    private lateinit var app: Context

    var tiles by mutableIntStateOf(0)
    var bytes by mutableLongStateOf(0L)
    /** Bumped when the set of tiles on the device changes, so the map can rebuild. */
    var version by mutableIntStateOf(0)
    var progress by mutableStateOf<String?>(null)
    var message by mutableStateOf<String?>(null)
    @Volatile private var cancelled = false

    fun init(context: Context) {
        app = context.applicationContext
        Dem.dir = File(app.filesDir, "dem").also { it.mkdirs() }
        refresh()
    }

    fun dir(): File = Dem.dir ?: File(app.filesDir, "dem").also { it.mkdirs() }

    fun refresh() {
        val files = dir().listFiles { f -> f.name.endsWith(".hgt.zip") || f.name.endsWith(".hgt") } ?: emptyArray()
        tiles = files.size
        bytes = files.sumOf { it.length() }
    }

    /** The elevation tiles that cover [area]; those over sea are skipped when downloading. */
    fun tilesFor(area: Area): List<Pair<Int, Int>> =
        (floor(area.minLat).toInt()..floor(area.maxLat - 1e-9).toInt()).flatMap { la ->
            (floor(area.minLon).toInt()..floor(area.maxLon - 1e-9).toInt()).map { lo -> Pair(la, lo) }
        }

    /** How much of [area] the tiles on this phone cover: 0 none, 1 some, 2 all. */
    fun coverage(area: Area): Int {
        val files = dir().list() ?: return 0
        val have = files.map { it.substringBefore(".hgt") }.toHashSet()
        var all = 0
        var found = 0
        for (la in floor(area.minLat).toInt()..floor(area.maxLat - 1e-9).toInt()) {
            for (lo in floor(area.minLon).toInt()..floor(area.maxLon - 1e-9).toInt()) {
                all++
                if (Dem.tileName(la, lo) in have) found++
            }
        }
        return if (found == 0) 0 else if (found == all) 2 else 1
    }

    fun cancel() { cancelled = true }

    /** Deletes the given elevation tiles only. */
    fun deleteTiles(list: List<Pair<Int, Int>>) {
        val names = list.map { Dem.tileName(it.first, it.second) }.toHashSet()
        dir().listFiles()?.forEach { if (it.name.substringBefore(".hgt") in names) it.delete() }
        Dem.clearCache()
        refresh()
        version++
    }

    /** The 3×3 block of tiles around a position. */
    fun around(lat: Double, lon: Double): List<Pair<Int, Int>> {
        val la = floor(lat).toInt()
        val lo = floor(lon).toInt()
        return (-1..1).flatMap { dy -> (-1..1).map { dx -> Pair(la + dy, lo + dx) } }
    }

    /** Starts a background download. Returns a reason if it cannot start. */
    @SuppressLint("UsableSpace")   // a plain free-space check is enough for a 400 MB download
    fun download(list: List<Pair<Int, Int>>, wifiOnly: Boolean): String? {
        if (progress != null) return "A download is already running."
        if (wifiOnly) {
            val metered = isMetered() ?: return "Wi-Fi only needs one more line in AndroidManifest.xml, above <application: <uses-permission android:name=\"android.permission.ACCESS_NETWORK_STATE\" /> (or turn Wi-Fi only off in Offline maps)."
            if (metered) return "Waiting for Wi-Fi: mobile data downloads are off in Offline maps."
        }
        if (list.size > 20 && dir().usableSpace < GB_NEED_BYTES) return "Not enough free space (about 400 MB needed)."
        cancelled = false
        progress = "Starting…"
        message = null
        thread(name = "dem-download") {
            var done = 0
            var got = 0
            var missing = 0
            var fails = 0
            for ((lat, lon) in list) {
                if (cancelled) break
                done++
                progress = "Tile $done of ${list.size}"
                val name = Dem.tileName(lat, lon)
                val target = File(dir(), "$name.hgt.zip")
                if (target.exists()) continue
                when (fetchWithMirror("${Dem.bandName(lat)}/$name.hgt.zip", target)) {
                    Fetch.OK -> { got++; fails = 0 }
                    Fetch.NONE -> missing++
                    Fetch.FAIL -> { fails++; if (fails >= MAX_FAILS) break }
                }
            }
            Dem.clearCache()
            refresh()
            version++
            message = when {
                cancelled -> "Stopped. $got tiles added."
                fails >= MAX_FAILS -> "Download failed after $got tiles. Check the connection and try again."
                else -> "$got tiles added" + (if (missing > 0) " ($missing over sea or not available)." else ".")
            }
            progress = null
        }
        return null
    }

    private enum class Fetch { OK, NONE, FAIL }

    /** The main site first; if it fails (not if it says the tile does not exist), the mirror, whose answer counts only when it delivers the tile. */
    private fun fetchWithMirror(path: String, target: File): Fetch {
        val first = fetch("$BASE/$path", target)
        if (first != Fetch.FAIL) return first
        return if (fetch("$MIRROR/$path", target) == Fetch.OK) Fetch.OK else Fetch.FAIL
    }

    private fun fetch(url: String, target: File): Fetch {
        val part = File(target.path + ".part")
        return try {
            val c = SecureNet.open(url)
            c.connectTimeout = 15000
            c.readTimeout = 30000
            if (c.responseCode == 404) return Fetch.NONE
            if (c.responseCode != 200) return Fetch.FAIL
            c.inputStream.use { input -> part.outputStream().use { input.copyTo(it) } }
            val valid = runCatching { ZipFile(part).use { z -> z.entries().asSequence().any { it.name.lowercase().endsWith(".hgt") } } }.getOrDefault(false)
            if (valid && part.renameTo(target)) Fetch.OK else { part.delete(); Fetch.FAIL }
        } catch (e: Exception) {
            part.delete()
            Fetch.FAIL
        }
    }

    /** True on mobile data, false on Wi-Fi, null if the phone will not say (the network-state permission is missing). */
    private fun isMetered(): Boolean? = try {
        Wifi.onMobileData(app)
    } catch (e: SecurityException) { null }
}
