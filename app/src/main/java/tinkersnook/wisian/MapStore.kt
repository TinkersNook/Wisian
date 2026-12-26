package tinkersnook.wisian

import android.annotation.SuppressLint
import androidx.core.content.edit
import tinkersnook.wisian.ui.sizeText
import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.StatFs
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.mapsforge.map.reader.MapFile
import java.io.File
import java.util.concurrent.Executors
import tinkersnook.wisian.engine.Router

class MapEntry(val file: File, val sizeBytes: Long, val modifiedMs: Long, val sourceUrl: String?) {
    val name: String get() = file.name
}

/** A place to get maps from: one map link ("map"), a web list of maps ("list"). */
class SourceEntry(val kind: String, val name: String, val url: String, val sizeMb: Int) {
    val fileName: String get() = url.substringAfterLast('/').substringBefore('?')
}

class DownloadState(val name: String, val doneBytes: Long, val totalBytes: Long, val note: String)

/**
 * The maps on this phone (app storage, "maps" folder), the default one, and downloading, importing, updating and
 * deleting them. Downloads are made by the app itself: a dropped connection is retried and continues from the partial
 * file, it waits for Wi-Fi when told to, and if the app is closed it carries on the next time the app opens. A new copy always arrives as "name.part" beside the old map, is checked
 * as a readable map, and only then replaces it, so an interrupted update leaves the old map in use.
 */
@SuppressLint("StaticFieldLeak")   // holds only the application context
object MapStore {
    /** The sources shown under Offline maps. Any can be removed; "Add Source" adds more. */
    val sources = mutableStateListOf<SourceEntry>()

    val maps = mutableStateListOf<MapEntry>()
    var defaultName by mutableStateOf("")
    var download by mutableStateOf<DownloadState?>(null)
    var busyText by mutableStateOf("")                  // import or check in progress
    var cut by mutableStateOf<DownloadState?>(null)     // a regional map being cut from an installed one
    var message by mutableStateOf("")
    val updateInfo = mutableStateMapOf<String, String>()    // map name -> "Update available", "Up to date", ...

    private lateinit var app: Context
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "map-store").apply { isDaemon = true } }
    private const val PART = ".part"
    private const val MAX_OVERVIEW_BYTES = 60L * 1024 * 1024
    private const val WEEK_MS = 7L * 24 * 3600 * 1000

    private val prefs get() = app.getSharedPreferences("maps", Context.MODE_PRIVATE)

    fun addSource(name: String, address: String) {
        val addr = address.trim()
        val isMap = addr.substringBefore('?').let { it.endsWith(".map") || it.endsWith(".zip") }
        val entry = SourceEntry(if (isMap) "map" else "list", name.trim(), if (isMap || addr.endsWith("/")) addr else "$addr/", 0)
        sources.add(entry)
        saveSources()
        if (isMap) worker.execute {
            val mb = headLength(addr)?.let { (it / 1_048_576L).toInt().coerceAtLeast(1) } ?: return@execute
            val i = sources.indexOf(entry)
            if (i >= 0) { sources[i] = SourceEntry(entry.kind, entry.name, entry.url, mb); saveSources() }
        }
    }

    /** What looking at a source address found: whether it is usable, and a sentence saying so. */
    class SourceCheck(val ok: Boolean, val text: String)

    /** Looks at [address] before it is added: a link to one map or zip, or a page that lists maps. Blocking; call off the main thread. */
    fun checkSource(address: String): SourceCheck {
        val addr = address.trim()
        if (!addr.startsWith("https://")) return SourceCheck(false, "The link must start with https://")
        val path = addr.substringBefore('?')
        if (path.endsWith(".map") || path.endsWith(".zip")) {
            return try {
                val c = SecureNet.open(addr)
                c.connectTimeout = 15_000
                c.readTimeout = 15_000
                c.setRequestProperty("Range", "bytes=0-0")     // asks for one byte: tells the size and whether a download can resume
                val code = c.responseCode
                val total = c.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull()
                    ?: c.contentLengthLong.takeIf { code == 200 && it > 0 } ?: -1L
                c.disconnect()
                if (code != 200 && code != 206) return SourceCheck(false, "The server answered $code for that link, so there is no map to download from it.")
                val size = if (total > 0) ", about " + sizeText(total) else ""
                val kind = if (path.endsWith(".zip")) "a zipped map (it is unpacked after downloading, so about twice the size is needed for a while)" else "a map"
                val resume = if (code == 206) "" else " This server cannot continue an interrupted download, so a dropped connection starts it again."
                SourceCheck(true, "Found $kind$size.$resume")
            } catch (e: Exception) {
                SourceCheck(false, "Could not reach it: " + SecureNet.explain(e))
            }
        }
        val items = MapCatalogue.fetch(if (addr.endsWith("/")) addr else "$addr/")
            ?: return SourceCheck(false, "Could not read that page (" + MapCatalogue.lastError.ifEmpty { "no reply" } + "). Check the address.")
        val folders = items.count { it.isFolder }
        val maps = items.size - folders
        if (items.isEmpty()) return SourceCheck(false, "The page opened, but no map files or folders could be read from it. It may not be a plain file listing: try a direct link to a .map or .zip file instead.")
        return SourceCheck(true, "Found " + (if (folders > 0) "$folders folders" else "") + (if (folders > 0 && maps > 0) " and " else "") + (if (maps > 0) "$maps maps" else "") + ".")
    }

    fun removeSource(s: SourceEntry) {
        sources.remove(s)
        saveSources()
    }

    private const val ALL_COUNTRIES = "All Countries (Mapsforge)"

    fun appContext(): Context = app

    /** A map's file name as a title: "great-britain.map" becomes "Great Britain". */
    fun title(fileName: String): String = fileName.removeSuffix(".map").split('-', '_').joinToString(" ") { w -> w.trim().replaceFirstChar { it.uppercase() } }

    private fun defaults() = listOf(
        SourceEntry("map", "Great Britain (Mapsforge)", "https://ftp-stud.hs-esslingen.de/pub/Mirrors/download.mapsforge.org/maps/v5/europe/great-britain.map", 1500),
        SourceEntry("list", ALL_COUNTRIES, MapCatalogue.ROOT, 0),
    )

    /** True when one of the built-in sources has been removed. */
    fun missingDefaults(): Boolean = defaults().any { d -> sources.none { it.kind == d.kind && it.url == d.url } }

    /** Puts back any built-in source that was removed, ahead of the user's own. */
    fun restoreDefaults() {
        val missing = defaults().filter { d -> sources.none { it.kind == d.kind && it.url == d.url } }
        sources.addAll(0, missing)
        saveSources()
    }

    private fun saveSources() {
        prefs.edit { putString("source_list", sources.joinToString("\n") { listOf(it.kind, it.name.replace("|", " "), it.url, it.sizeMb).joinToString("|") }) }
    }

    private fun loadSources() {
        sources.clear()
        if (!prefs.getBoolean("sources_seeded", false)) {
            sources.add(SourceEntry("map", "Great Britain (Mapsforge)", "https://ftp-stud.hs-esslingen.de/pub/Mirrors/download.mapsforge.org/maps/v5/europe/great-britain.map", 1500))
            sources.add(SourceEntry("list", ALL_COUNTRIES, MapCatalogue.ROOT, 0))
            (prefs.getString("sources", "") ?: "").lines().filter { it.contains("|") }
                .forEach { sources.add(SourceEntry("list", it.substringBefore("|"), it.substringAfter("|"), 0)) }
            saveSources()
            prefs.edit { putBoolean("sources_seeded", true); putBoolean("fzk_removed", true) }
            return
        }
        (prefs.getString("source_list", "") ?: "").lines().map { it.split("|") }.filter { it.size >= 4 }
            .filter { it[0] != "oam" }
            .forEach {
                // The Mapsforge list was once named "Mapsforge: all countries and regions".
                val name = if (it[0] == "list" && it[2] == MapCatalogue.ROOT) ALL_COUNTRIES else it[1]
                sources.add(SourceEntry(it[0], name, it[2], it[3].toIntOrNull() ?: 0))
            }
        // Freizeitkarte is no longer a built-in source: it is taken out of lists that have it, once. A person may add it again by hand.
        if (!prefs.getBoolean("fzk_removed", false)) {
            sources.removeAll { it.url == FzkThemes.ROOT }
            prefs.edit { putBoolean("fzk_removed", true) }
        }
        saveSources()
    }

    private fun headLength(url: String): Long? = runCatching {
        val c = SecureNet.open(url)
        c.requestMethod = "HEAD"
        c.connectTimeout = 10_000
        c.readTimeout = 10_000
        c.contentLengthLong.takeIf { it > 0 }
    }.getOrNull()

    fun init(context: Context) {
        app = context.applicationContext
        defaultName = prefs.getString("default", "") ?: ""
        BusUpdate.init(app)
        loadSources()
        refresh()
        // A Freizeitkarte map already on the phone without its styles (imported by hand, or fetched offline): try again.
        worker.execute { maps.firstOrNull { it.name.startsWith("freizeitkarte_") }?.let { fetchFzkStyles(it.name); busyText = "" } }
    }

    fun dir(): File = (app.getExternalFilesDir("maps") ?: File(app.filesDir, "maps")).also { it.mkdirs() }

    fun refresh() {
        val found = dir().listFiles { f -> f.isFile && f.name.endsWith(".map") }
            ?.sortedBy { it.name.lowercase() }
            ?.map { MapEntry(it, it.length(), it.lastModified(), prefs.getString("src_" + it.name, null)) }
            ?: emptyList()
        maps.clear()
        maps.addAll(found)
        if (defaultName.isEmpty() || found.none { it.name == defaultName }) {
            defaultName = found.firstOrNull()?.name ?: ""
            prefs.edit { putString("default", defaultName) }
        }
    }

    /** The map the NAV screen draws, or null if there is none. */
    fun defaultFile(): File? = maps.firstOrNull { it.name == defaultName }?.file

    /** Makes [entry] the map on screen, with the view back on the person's position when that is inside it. */
    fun setDefault(entry: MapEntry) {
        NavRuntime.panE = 0.0; NavRuntime.panN = 0.0
        defaultName = entry.name
        prefs.edit { putString("default", entry.name) }
    }

    fun freeBytes(): Long = runCatching { StatFs(dir().path).availableBytes }.getOrDefault(0L)

    // ---- download ----------------------------------------------------------
    /** Starts a download; returns an error message, or null if it started. */
    @Volatile private var dlThread: Thread? = null
    @Volatile private var dlCancelled = false

    fun startDownload(url: String, fileName: String, approxMb: Int, wifiOnly: Boolean): String? {
        if (download != null) return "A download is already running."
        if (!url.startsWith("https://")) return "The link must start with https://"
        val name = when {
            fileName.endsWith(".map") -> fileName
            fileName.endsWith(".zip") -> fileName.removeSuffix(".zip").let { if (it.endsWith(".map")) it else "$it.map" }
            else -> "$fileName.map"
        }
        val part = File(dir(), name + PART)
        if (prefs.getString("part_url", null) != url) part.delete()      // a partial file from another link cannot be continued
        // A zipped map is unpacked beside the zip, so it needs room for both.
        val factor = if (url.substringBefore('?').endsWith(".zip")) 26L else 12L
        val needBytes = approxMb.toLong().coerceAtLeast(100L) * 1_048_576L * factor / 10 - part.length()
        if (freeBytes() < needBytes) return "Not enough free space: needs about ${needBytes / 1_048_576} MB."
        prefs.edit { putString("dl_name", name); putString("dl_url", url); putString("part_url", url) }
        download = DownloadState(name, part.length(), -1L, "Starting")
        message = ""
        launchDownload(name, url)
        return null
    }

    /** Carries on a download the app was running when it closed, from the partial file. Call when a download is shown. */
    fun poll() {
        val name = prefs.getString("dl_name", null)
        val url = prefs.getString("dl_url", null)
        if (name == null || url == null) {
            if (dlThread?.isAlive != true) download = null
            return
        }
        if (dlThread?.isAlive != true) {
            download = DownloadState(name, File(dir(), name + PART).length(), -1L, "Resuming")
            launchDownload(name, url)
        }
    }

    private fun launchDownload(name: String, url: String) {
        if (dlThread?.isAlive == true) return
        dlCancelled = false
        dlThread = Thread({
            try {
                runDownload(name, url)
            } catch (e: Throwable) {
                // Never let a download take the app down; forget it so it is not restarted on every launch.
                message = "Download stopped: " + (e.message ?: e.javaClass.simpleName)
                clearDownload()
            }
        }, "map-download").apply { isDaemon = true; start() }
    }

    /**
     * Downloads [url] into name.part, continuing from what is already there. If a connection drops it retries, and
     * alternates between the main site and its mirror. On a certificate problem it gives up after a few tries and says why.
     */
    private fun runDownload(name: String, url: String) {
        val part = File(dir(), name + PART)
        val sources = listOfNotNull(url, MapCatalogue.alternate(url))
        var failures = 0
        var total = -1L
        while (!dlCancelled) {
            if (NavRuntime.mapsWifiOnly) {
                val metered = isMetered()
                if (metered == null) {
                    message = "Wi-Fi only needs one more line in AndroidManifest.xml, above <application: <uses-permission android:name=\"android.permission.ACCESS_NETWORK_STATE\" /> (or turn Wi-Fi only off in Offline maps)."
                    clearDownload()
                    return
                }
                if (metered) {
                    download = DownloadState(name, part.length(), total, "Waiting for Wi-Fi")
                    try { Thread.sleep(3000) } catch (ex: InterruptedException) { }
                    continue
                }
            }
            try {
                val have = part.length()
                val c = SecureNet.open(sources[failures % sources.size])
                c.connectTimeout = 20_000
                c.readTimeout = 30_000
                if (have > 0) c.setRequestProperty("Range", "bytes=$have-")
                val code = c.responseCode
                if (code == 416 && have > 0) {          // the partial file is already the whole map
                    c.disconnect()
                    finishDownload(name, url)
                    return
                }
                if (code != 200 && code != 206) throw java.io.IOException("the server said $code")
                val resumed = code == 206
                val start = if (resumed) have else 0L
                val length = c.contentLengthLong
                total = if (length > 0) start + length else -1L
                var done = start
                var shown = 0L
                c.inputStream.use { input ->
                    java.io.FileOutputStream(part, resumed).use { out ->
                        val buffer = ByteArray(64 * 1024)
                        while (!dlCancelled) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            done += n
                            val now = System.currentTimeMillis()
                            if (now - shown > 500) {
                                shown = now
                                download = DownloadState(name, done, total, "Downloading")
                            }
                        }
                    }
                }
                if (dlCancelled) break
                if (total > 0 && done < total) throw java.io.IOException("connection closed early")
                finishDownload(name, url)
                return
            } catch (e: Exception) {
                if (dlCancelled) break
                failures++
                val secure = e is javax.net.ssl.SSLException
                if (failures >= (if (secure) 4 else 30)) {
                    message = "Download stopped: " + SecureNet.explain(e) + ". Start it again to carry on from where it got to."
                    clearDownload()
                    return
                }
                download = DownloadState(name, part.length(), total, if (secure) "Cannot connect securely, retrying" else "Connection lost, retrying")
                try { Thread.sleep(minOf(30_000L, 2_000L * failures)) } catch (ex: InterruptedException) { }
            }
        }
        part.delete()
    }

    /** True on mobile data, false on Wi-Fi, null if the phone will not say (the network-state permission is missing). */
    private fun isMetered(): Boolean? = try {
        Wifi.onMobileData(app)
    } catch (e: SecurityException) { null }

    private fun clearDownload() {
        prefs.edit { remove("dl_name"); remove("dl_url") }
        download = null
    }

    // ---- regional maps ---------------------------------------------------------
    @Volatile private var cutCancelled = false

    /** Works out what cutting [area] out of [source] would give, without writing anything. Call off the main thread. */
    fun planCut(source: File, area: Area): ClipPlan = FileRangeSource(source).use { MapClip.plan(it, area) }

    /** The same for a map on a server. */
    fun planCut(source: RangeSource, area: Area): ClipPlan = MapClip.plan(source, area)

    /** Starts cutting [area] out of the installed map [source] into a new map called [name]. Returns an error, or null if it started. */
    fun startCut(source: File, area: Area, name: String, replace: Boolean = false): String? =
        startCutFrom({ FileRangeSource(source) }, source.name, area, name, replace)

    /** Cuts [area] straight from the map at [url] on a server, downloading only that area. Returns an error, or null if it started. */
    fun startCutOnline(url: String, area: Area, name: String, wifiOnly: Boolean, replace: Boolean = false, corridor: Corridor? = null, routeEnds: DoubleArray? = null, accept: ((Long) -> Boolean)? = null): String? {
        if (wifiOnly && isMetered() == true) return "Mobile data downloads are off. Switch on Download over mobile data, or connect to Wi-Fi."
        return startCutFrom({ openRemote(url) }, url, area, name, replace, corridor, routeEnds, accept)
    }

    /**
     * False for a map cut along one trip (its two ends are remembered) when [fromLat],[fromLon] to [toLat],[toLon] is another trip; true for every other map.
     * A strip map's rectangle can hold both ends of a trip it does not follow.
     */
    fun fitsTrip(name: String, fromLat: Double, fromLon: Double, toLat: Double, toLon: Double): Boolean {
        val e = prefs.getString("routemap_$name", null)?.split(',')?.mapNotNull { it.toDoubleOrNull() } ?: return true
        if (e.size != 4) return true
        fun near(a: Double, b: Double, c: Double, d: Double) = Router.dist(a, b, c, d) < 15_000.0
        return (near(e[0], e[1], fromLat, fromLon) && near(e[2], e[3], toLat, toLon)) || (near(e[0], e[1], toLat, toLon) && near(e[2], e[3], fromLat, fromLon))
    }

    /** The biggest map on offer, set after a map arrives when the maps on the phone add up to half its size or more (it would cover them all); null when not. Offered once per map added. */
    var wholeOffer by mutableStateOf<SourceEntry?>(null)

    private fun checkWholeOffer() {
        val whole = sources.filter { it.kind == "map" && it.sizeMb > 0 }.maxByOrNull { it.sizeMb }
        wholeOffer = if (whole == null || maps.any { it.name == whole.fileName } || maps.sumOf { it.sizeBytes } * 2 < whole.sizeMb * 1_048_576L) null else whole
    }

    fun wholeOfferText(whole: SourceEntry): String =
        "Your maps add up to " + sizeText(maps.sumOf { it.sizeBytes }) + ". The " + whole.name.removeSuffix(" (Mapsforge)") + " map (" + sizeText(whole.sizeMb * 1_048_576L) + ") would cover them all."

    /** True for a map cut along one trip, which is only for that trip. */
    fun isRouteMap(name: String): Boolean = prefs.contains("routemap_$name")

    /** Removes the maps cut along trips from the map [name] now installed, which covers them; returns their titles. */
    private fun removeRouteMapsCoveredBy(name: String): List<String> {
        val gone = maps.filter { m -> m.name != name && isRouteMap(m.name) && prefs.getString("region_" + m.name, null)?.substringBefore('|')?.substringAfterLast('/')?.substringBefore('?') == name }
        if (gone.isEmpty()) return emptyList()
        val wasDefault = gone.any { it.name == defaultName }
        for (m in gone) {
            listOf(".bus", ".bus.routes", ".bus.lines", ".bus.cut", ".bus.times").forEach { File(dir(), m.name + it).delete() }
            delete(m)
        }
        if (wasDefault) maps.firstOrNull { it.name == name }?.let { setDefault(it) }
        return gone.map { title(it.name) }
    }

    // ---- route guide: the main roads of a trip, for planning a route before the map for it exists --------------------
    /** A small map of main roads to plan on, and the zoom they are read at. */
    class GuideMap(val file: File, val zoom: Int)

    private const val GUIDE_ZOOM = 10
    private const val MAX_GUIDE_BYTES = 60L * 1024 * 1024
    const val GUIDE_MIN_MAX_BYTES = MAX_GUIDE_BYTES

    private fun guideDir() = File(dir(), "guide").also { it.mkdirs() }

    /** Shows the card's progress for [label] while a route guide is made, and clears any earlier Cancel. */
    fun beginGuide(label: String) { cutCancelled = false; cut = DownloadState(label, 0L, -1L, "Planning the route") }

    fun endGuide() { cut = null }

    fun guideCancelled(): Boolean = cutCancelled

    /** The main-road zoom range of [area] cut from the map at [url] into a temporary file (delete it after use); null when it is too big or cannot be had. Call off the main thread. */
    fun guideCut(url: String, area: Area, wifiOnly: Boolean, label: String, maxBytes: Long? = null): GuideMap? {
        if (wifiOnly && isMetered() == true) return null
        val target = File(guideDir(), "route-guide.map")
        val part = File(target.path + PART)
        try {
            openRemote(url).use { src ->
                val h = MapClip.readHeader(src)
                val iv = h.intervals.firstOrNull { GUIDE_ZOOM in it.minZoom..it.maxZoom } ?: return null
                val plan = MapClip.plan(src, area, setOf(iv.base))
                if (plan.totalBytes > (maxBytes ?: MAX_GUIDE_BYTES) || freeBytes() < plan.totalBytes * 2) return null
                part.delete()
                var shown = 0L
                val finished = part.outputStream().buffered(256 * 1024).use { out ->
                    MapClip.write(plan, src, out, { written ->
                        val now = System.currentTimeMillis()
                        if (now - shown > 400) { shown = now; cut = DownloadState(label, written, plan.totalBytes, "Planning the route") }
                    }, { cutCancelled })
                }
                target.delete()
                if (finished && isReadableMap(part) && part.renameTo(target)) return GuideMap(target, GUIDE_ZOOM)
            }
        } catch (e: Throwable) {
            // The overview is tried next.
        } finally {
            part.delete()
        }
        return null
    }

    /** The overview of the map at [url] (made once and kept) with the zoom its roads are read at; null when it cannot be had. Call off the main thread. */
    fun overviewGuide(url: String, wifiOnly: Boolean): GuideMap? {
        val got = arrayOfNulls<File>(1)
        got[0] = overviewFor(url)
        if (got[0] == null) {
            val latch = java.util.concurrent.CountDownLatch(1)
            buildOverview(url, wifiOnly) { f, _ -> got[0] = f; latch.countDown() }
            latch.await(10, java.util.concurrent.TimeUnit.MINUTES)
        }
        val file = got[0] ?: return null
        val zoom = runCatching { FileRangeSource(file).use { src -> MapClip.readHeader(src).intervals.minByOrNull { it.base }?.maxZoom } }.getOrNull() ?: return null
        return GuideMap(file, zoom)
    }

    private fun startCutFrom(open: () -> RangeSource, sourceKey: String, area: Area, name: String, replace: Boolean, corridor: Corridor? = null, routeEnds: DoubleArray? = null, accept: ((Long) -> Boolean)? = null): String? {
        if (cut != null || download != null) return "Another download or cut is running."
        val clean = name.trim().replace(Regex("[^A-Za-z0-9 _.-]"), "_").removeSuffix(".map")
        if (clean.isEmpty()) return "Give the regional map a name."
        val fileName = "$clean.map"
        if (!replace && File(dir(), fileName).exists()) return "A map called $clean already exists."
        cutCancelled = false
        cut = DownloadState(fileName, 0L, -1L, "Measuring")
        Thread({
            val part = File(dir(), fileName + PART)
            try {
                open().use { src ->
                    val plan = MapClip.plan(src, area, null, corridor)
                    cut = DownloadState(fileName, 0L, plan.totalBytes, "Preparing")
                    if (accept != null && !accept(plan.totalBytes)) return@use
                    if (freeBytes() < plan.totalBytes * 11 / 10) {
                        message = "Not enough free space: the regional map needs " + (plan.totalBytes / 1_048_576L) + " MB."
                        return@use
                    }
                    part.delete()
                    var shown = 0L
                    val finished = part.outputStream().buffered(256 * 1024).use { out ->
                        MapClip.write(plan, src, out, { done ->
                            val now = System.currentTimeMillis()
                            if (now - shown > 400) {
                                shown = now
                                cut = DownloadState(fileName, done, plan.totalBytes, "Cutting")
                            }
                        }, { cutCancelled })
                    }
                    // Bus data for the new map from the maps already here, ready before the map appears so a waiting trip finds it.
                    val box = plan.area
                    val target = File(dir(), fileName)
                    val busFiles = listOf(".bus", ".bus.routes", ".bus.lines", ".bus.cut", ".bus.times").map { File(dir(), fileName + it) }
                    if (finished) { busFiles.forEach { it.delete() }; BusClip.build(target, { la, lo -> corridor?.reaches(la, lo, 0.0) ?: (la in box.minLat..box.maxLat && lo in box.minLon..box.maxLon) }, { cutCancelled }) }
                    if (finished && installPart(fileName, null)) {
                        prefs.edit {
                            putString("region_$fileName", listOf(sourceKey, plan.area.minLat, plan.area.minLon, plan.area.maxLat, plan.area.maxLon).joinToString("|"))
                            if (routeEnds != null) putString("routemap_$fileName", routeEnds.joinToString(",")) else remove("routemap_$fileName")
                        }
                    } else {
                        part.delete()
                        busFiles.forEach { it.delete() }
                        if (cutCancelled) message = "Cutting cancelled."
                    }
                }
            } catch (e: Throwable) {
                part.delete()
                message = "Could not cut the map: " + (e.message ?: e.javaClass.simpleName)
            } finally {
                cut = null
            }
        }, "map-cut").apply { isDaemon = true; start() }
        return null
    }

    // ---- regional maps cut from a server ------------------------------------------
    /** Where to try for the map at [url]: that address, then the main Mapsforge server for the same file. */
    fun mirrorsFor(url: String): List<String> {
        val tail = url.substringAfter("/maps/v5/", "")
        return if (tail.isEmpty()) listOf(url) else listOf(url, "https://download.mapsforge.org/maps/v5/$tail").distinct()
    }

    /** Opens the map at [url] for reading parts of it. Call off the main thread. */
    fun openRemote(url: String): HttpRangeSource = HttpRangeSource.open(mirrorsFor(url))

    /** Progress of building an overview map, or null. */
    var overview by mutableStateOf<DownloadState?>(null)

    private fun overviewDir() = File(dir(), "overview").also { it.mkdirs() }

    private fun overviewFile(url: String) = File(overviewDir(), url.substringAfterLast('/').substringBefore('?'))

    /** The overview already built for the map at [url], or null. */
    fun overviewFor(url: String): File? = overviewFile(url).takeIf { it.isFile && isReadableMap(it) }

    /**
     * Builds a small overview of the map at [url] for choosing an area: the whole map's coarsest zoom range only,
     * a few megabytes, cut from the server. It is kept and reused. [done] is called on the main thread with the file,
     * or with a reason it could not be made.
     */
    fun buildOverview(url: String, wifiOnly: Boolean, done: (File?, String?) -> Unit) {
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        overviewFor(url)?.let { done(it, null); return }
        if (overview != null) { done(null, "An overview is already being made."); return }
        if (wifiOnly && isMetered() == true) {
            done(null, "Mobile data downloads are off. Switch on Download over mobile data, or connect to Wi-Fi.")
            return
        }
        val name = url.substringAfterLast('/').substringBefore('?')
        overview = DownloadState(name, 0L, -1L, "Connecting")
        Thread({
            val target = overviewFile(url)
            val part = File(target.path + PART)
            var result: File? = null
            var error: String? = null
            try {
                openRemote(url).use { src ->
                    val h = MapClip.readHeader(src)
                    val coarsest = h.intervals.minOf { it.base }
                    val whole = Area(h.minLatE6 / 1e6, h.minLonE6 / 1e6, h.maxLatE6 / 1e6, h.maxLonE6 / 1e6)
                    val plan = MapClip.plan(src, whole, setOf(coarsest))
                    if (plan.totalBytes > MAX_OVERVIEW_BYTES) throw java.io.IOException("the overview would be too big (" + plan.totalBytes / 1_048_576L + " MB)")
                    part.delete()
                    var shown = 0L
                    val finished = part.outputStream().buffered(256 * 1024).use { out ->
                        MapClip.write(plan, src, out, { written ->
                            val now = System.currentTimeMillis()
                            if (now - shown > 300) { shown = now; overview = DownloadState(name, written, plan.totalBytes, "Overview") }
                        }, { false })
                    }
                    if (finished && isReadableMap(part) && part.renameTo(target)) result = target
                    else { part.delete(); error = "the overview was not a readable map" }
                }
            } catch (e: Throwable) {
                part.delete()
                error = e.message ?: e.javaClass.simpleName
            } finally {
                overview = null
            }
            main.post { done(result, error?.let { "Could not get the overview: $it" }) }
        }, "map-overview").apply { isDaemon = true; start() }
    }

    fun cancelCut() { cutCancelled = true }

    /** Where a regional map was cut from and the area it covers. */
    class RegionInfo(val sourceName: String, val area: Area)

    fun regionInfo(mapName: String): RegionInfo? {
        val p = (prefs.getString("region_$mapName", null) ?: return null).split("|")
        if (p.size < 5) return null
        val d = p.drop(1).map { it.toDoubleOrNull() ?: return null }
        return RegionInfo(p[0], Area(d[0], d[1], d[2], d[3]))
    }

    /** Renames a map file and carries its source, update date and region record across. Returns an error or null. */
    fun rename(entry: MapEntry, newName: String): String? {
        if (cut != null || download != null) return "Wait for the running download or cut to finish."
        val clean = newName.trim().replace(Regex("[^A-Za-z0-9 _.-]"), "_").removeSuffix(".map")
        if (clean.isEmpty()) return "Give the map a name."
        val newFile = "$clean.map"
        if (newFile == entry.name) return null
        if (File(dir(), newFile).exists()) return "A map called $clean already exists."
        if (!entry.file.renameTo(File(dir(), newFile))) return "Could not rename the map."
        val all = prefs.all
        prefs.edit {
            for (key in listOf("src_", "date_", "region_")) {
                val v = all[key + entry.name] ?: continue
                remove(key + entry.name)
                when (v) {
                    is String -> putString(key + newFile, v)
                    is Long -> putLong(key + newFile, v)
                }
            }
            // Regional maps cut from this one now point at its new name.
            for ((k, v) in all) {
                if (k.startsWith("region_") && v is String && v.startsWith(entry.name + "|")) putString(k, newFile + v.substring(entry.name.length))
            }
            if (defaultName == entry.name) {
                defaultName = newFile
                putString("default", newFile)
            }
        }
        updateInfo.remove(entry.name)
        refresh()
        return null
    }

    /** Forgets a saved download and its partial file without starting anything. */
    fun abandonDownload() {
        val name = prefs.getString("dl_name", null)
        if (name != null) File(dir(), name + PART).delete()
        prefs.edit { remove("part_url") }
        clearDownload()
    }

    fun cancelDownload() {
        val name = prefs.getString("dl_name", "") ?: ""
        dlCancelled = true
        File(dir(), name + PART).delete()
        prefs.edit { remove("part_url") }
        clearDownload()
        message = "Download cancelled."
    }

    private fun finishDownload(name: String, url: String?) {
        clearDownload()
        busyText = "Checking $name"
        worker.execute {
            try {
                if (url != null && url.substringBefore('?').endsWith(".zip")) {
                    busyText = "Unpacking $name"
                    if (!unpackPart(name)) { busyText = ""; return@execute }
                }
                val ok = installPart(name, url)
                if (ok && url != null) rememberServerDate(name, url)
            } catch (e: Throwable) {
                File(dir(), name + PART).delete()
                message = "Could not install $name: " + (e.message ?: e.javaClass.simpleName)
            }
            busyText = ""
        }
    }

    /** A Freizeitkarte map is drawn with its own styles; fetches them if they are not on the phone yet. */
    private fun fetchFzkStyles(name: String) {
        if (!name.startsWith("freizeitkarte_") || FzkThemes.xml(false) != null && FzkThemes.xml(true) != null) return
        busyText = "Getting the map style"
        if (!FzkThemes.ensure()) message = "$name is ready, but its map style could not be fetched, so it is drawn in the standard style."
    }

    /** Replaces name.part, a zip, with the .map inside it. Returns false, with a message, if there is none. */
    private fun unpackPart(name: String): Boolean {
        val part = File(dir(), name + PART)
        val out = File(dir(), "$name.unz")
        try {
            var found = false
            java.util.zip.ZipInputStream(part.inputStream().buffered()).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    if (e.isDirectory || !e.name.endsWith(".map")) continue
                    java.io.FileOutputStream(out).use { zip.copyTo(it) }
                    found = true
                    break
                }
            }
            part.delete()
            if (!found) { out.delete(); message = "$name did not contain a map and was discarded."; return false }
            return out.renameTo(part)
        } catch (e: Exception) {
            part.delete(); out.delete()
            message = "Could not unpack $name: " + (e.message ?: e.javaClass.simpleName)
            return false
        }
    }

    /** Checks name.part is a readable map and swaps it in for any old copy. */
    private fun installPart(name: String, url: String?): Boolean {
        val part = File(dir(), name + PART)
        if (!part.exists() || !isReadableMap(part)) {
            part.delete()
            message = "$name was not a readable map and was discarded."
            return false
        }
        val target = File(dir(), name)
        val old = File(dir(), "$name.old")
        old.delete()
        if (target.exists()) target.renameTo(old)
        if (!part.renameTo(target)) {
            old.renameTo(target)
            message = "Could not install $name."
            return false
        }
        old.delete()
        if (url != null) prefs.edit { putString("src_$name", url) }
        updateInfo.remove(name)
        message = ""
        refresh()
        if (defaultName.isEmpty()) defaultName = name
        fetchFzkStyles(name)
        val removed = if (url != null) removeRouteMapsCoveredBy(name) else emptyList()
        if (removed.isNotEmpty()) message = (if (removed.size == 1) removed[0] + " was" else removed.dropLast(1).joinToString(", ") + " and " + removed.last() + " were") + " removed, as this map covers " + (if (removed.size == 1) "it." else "them.")
        checkWholeOffer()
        Directions.prepareInBackground(target)
        // A new map gets its bus data (and the national rail data) from the data address when keeping data up to date is on and the connection allows it.
        maps.firstOrNull { it.name == name }?.let { if (BusUpdate.auto && BusUpdate.source.isNotBlank() && BusUpdate.mayUse(NavRuntime.mapsWifiOnly)) BusUpdate.update(listOf(it), buses = true, trains = it.file.parentFile?.let { dir -> !BusUpdate.hasTrains(dir) } ?: false) }
        return true
    }

    private val boundsCache = HashMap<String, Area?>()

    /** The area a map covers, read once from its header. Call off the main thread. */
    @Synchronized
    fun boundsOf(m: MapEntry): Area? = boundsCache.getOrPut(m.name + "|" + m.modifiedMs) {
        runCatching {
            val f = MapFile(m.file)
            val box = f.boundingBox()
            f.close()
            Area(box.minLatitude, box.minLongitude, box.maxLatitude, box.maxLongitude)
        }.getOrNull()
    }

    private fun isReadableMap(file: File): Boolean = runCatching {
        val m = MapFile(file)
        val ok = m.boundingBox() != null
        m.close()
        ok
    }.getOrDefault(false)

    // ---- import --------------------------------------------------------------
    fun importFrom(resolver: ContentResolver, uri: Uri) {
        val display = runCatching {
            resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull() ?: "imported.map"
        val name = display.replace(Regex("[^A-Za-z0-9 _.-]"), "_")
        val zipped = name.lowercase().endsWith(".zip")
        if (!zipped && !name.endsWith(".map")) {
            message = "That is not a .map or .zip file."
            return
        }
        if (busyText.isNotEmpty()) return
        busyText = "Importing $name"
        worker.execute {
            var target = name
            try {
                if (zipped) {
                    // A zip from OpenAndroMaps holds the .map beside other files: take the first .map.
                    resolver.openInputStream(uri)?.use { raw ->
                        java.util.zip.ZipInputStream(raw).use { z ->
                            var entry = z.nextEntry
                            while (entry != null && !(entry.name.endsWith(".map") && !entry.isDirectory)) entry = z.nextEntry
                            if (entry == null) error("no .map file inside the zip")
                            target = entry.name.substringAfterLast('/').replace(Regex("[^A-Za-z0-9 _.-]"), "_")
                            File(dir(), target + PART).also { it.delete() }.outputStream().use { z.copyTo(it) }
                        }
                    } ?: error("cannot open")
                } else {
                    val part = File(dir(), name + PART)
                    part.delete()
                    resolver.openInputStream(uri)?.use { input -> part.outputStream().use { input.copyTo(it) } }
                        ?: error("cannot open")
                }
                installPart(target, null)
            } catch (e: Exception) {
                File(dir(), target + PART).delete()
                message = "Import failed: ${e.message}"
            }
            busyText = ""
        }
    }

    fun delete(entry: MapEntry) {
        entry.file.delete()
        prefs.edit { remove("src_" + entry.name); remove("date_" + entry.name); remove("region_" + entry.name); remove("routemap_" + entry.name) }
        updateInfo.remove(entry.name)
        refresh()
    }

    // ---- updates -------------------------------------------------------------
    private fun headDate(url: String): Long? = runCatching {
        val c = SecureNet.open(url)
        c.requestMethod = "HEAD"
        c.connectTimeout = 10_000
        c.readTimeout = 10_000
        c.instanceFollowRedirects = true
        val d = c.lastModified
        c.disconnect()
        if (d > 0) d else null
    }.getOrNull()

    private fun rememberServerDate(name: String, url: String) {
        headDate(url)?.let { prefs.edit { putLong("date_$name", it) } }
    }

    /** Asks the map's source whether it has a newer file. The answer appears in [updateInfo]. */
    fun checkUpdate(entry: MapEntry, then: ((String) -> Unit)? = null) {
        val url = entry.sourceUrl
        if (url == null) {
            updateInfo[entry.name] = "Imported file: no source to check"
            return
        }
        updateInfo[entry.name] = "Checking…"
        worker.execute {
            val server = headDate(url)
            val known = prefs.getLong("date_" + entry.name, 0L)
            val result = when {
                server == null -> "Could not check"
                known == 0L -> if (server > entry.modifiedMs) "Update available" else "Up to date"
                server > known -> "Update available"
                else -> "Up to date"
            }
            updateInfo[entry.name] = result
            then?.invoke(result)
        }
    }

    /** Downloads a new copy beside the old one. */
    fun startUpdate(entry: MapEntry, wifiOnly: Boolean): String? {
        val url = entry.sourceUrl ?: return "No source known for this map."
        return startDownload(url, entry.name, (entry.sizeBytes / 1_048_576L).toInt(), wifiOnly)
    }

    /**
     * Automatic updates: at most once a week, when the app opens, check each map with a known source and start
     * the download for any that is newer. A Wi-Fi-only download waits for Wi-Fi.
     */
    fun autoUpdate(wifiOnly: Boolean) {
        val last = prefs.getLong("last_auto", 0L)
        if (System.currentTimeMillis() - last < WEEK_MS || download != null) return
        prefs.edit { putLong("last_auto", System.currentTimeMillis()) }
        for (e in maps.toList()) {
            if (e.sourceUrl == null) continue
            checkUpdate(e) { result ->
                if (result == "Update available" && download == null) startUpdate(e, wifiOnly)
            }
        }
    }
}
