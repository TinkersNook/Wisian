package tinkersnook.wisian

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.BufferedReader
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.net.URLEncoder
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot

/**
 * National and regional cycle routes, stored on the phone as a simplified line set. The data comes from Overpass (OpenStreetMap)
 * once, or from an Overpass export the user imports, and is then used offline.
 */
object NcnData {
    private lateinit var file: File
    @Volatile private var lines: NcnSet = NcnSet.EMPTY
    @Volatile private var cancelled = false
    @Volatile private var remark = false   // the last parsed reply carried a server error remark

    /** True once route data is on the phone. */
    var ready by mutableStateOf(false)
        private set

    /** True once regional routes are on the phone too (the bundled copy holds national routes only). */
    var regional by mutableStateOf(false)
        private set

    /** Progress text while downloading, null otherwise. */
    var progress by mutableStateOf<String?>(null)
        private set

    /** Why the last download failed, null when there is nothing to report. */
    var error by mutableStateOf<String?>(null)
        private set

    fun init(context: Context) {
        file = File(context.filesDir, "ncn.bin")
        // A copy bundled with the app (assets/ncn.bin) is used when nothing has been downloaded yet.
        if (!file.exists()) runCatching { context.assets.open("ncn.bin").use { i -> file.outputStream().use { o -> i.copyTo(o) } } }
        // Read off the main thread; the routes appear on the map when they are ready.
        Thread({
            val read = runCatching { NcnSet.read(file) }.getOrDefault(NcnSet.EMPTY)
            lines = read
            regional = read.hasRegional
            ready = !read.isEmpty
        }, "ncn-read").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
    }

    /** The routing preference for [mode]: only bikes and walkers use it, so nothing is built for the others. */
    fun preferenceFor(mode: tinkersnook.wisian.engine.Mode): tinkersnook.wisian.engine.RoutePreference? =
        if (mode == tinkersnook.wisian.engine.Mode.BIKE || mode.gaitBased) preference() else null

    /** Routing preference for the cycle routes: true within about 15 m of one. Null until the routes are on the phone. */
    fun preference(): tinkersnook.wisian.engine.RoutePreference? {
        val now = lines
        if (now.isEmpty) return null
        synchronized(this) {
            if (indexFor !== now) { index = NcnIndex(now); indexFor = now }
            return index
        }
    }

    private var index: NcnIndex? = null
    private var indexFor: NcnSet? = null

    /** The routes to draw; empty until downloaded. */
    fun all(): NcnSet = lines

    /**
     * Downloads the Great Britain routes in the background, national then regional, or only the regional ones with
     * [regionalOnly] (the national routes already on the phone are kept). [onDone] runs on the worker thread after a success.
     */
    fun download(regionalOnly: Boolean = false, onDone: () -> Unit) {
        if (progress != null) return
        error = null
        cancelled = false
        progress = "Waiting for server… 0:00"
        val started = System.currentTimeMillis()
        val received = java.util.concurrent.atomic.AtomicLong()
        val running = java.util.concurrent.atomic.AtomicBoolean(true)
        val part = java.util.concurrent.atomic.AtomicInteger(1)
        val jobs = (if (regionalOnly) emptyList() else BANDS.map { it to false }) + BANDS.map { it to true }
        // Shows the wait, then the amount received, so a slow server is not mistaken for a stuck download.
        thread(name = "ncn-progress") {
            while (running.get()) {
                val secs = (System.currentTimeMillis() - started) / 1000
                val bytes = received.get()
                val p = if (bytes == 0L) "Waiting for server… %d:%02d".format(secs / 60, secs % 60)
                else "Downloading part %d of %d… %.1f MB".format(part.get(), jobs.size, bytes / 1e6)
                if (progress != null && !progress!!.startsWith("Saving")) progress = p
                Thread.sleep(500)
            }
        }
        thread(name = "ncn-download") {
            try {
                val all = NcnSet.Builder()
                val why = ArrayList<String>()
                // Great Britain is fetched in bands, so each request is small and the server answers well inside a minute.
                for ((i, job) in jobs.withIndex()) {
                    val (band, regionalJob) = job
                    part.set(i + 1)
                    var got = false
                    // Servers are tried in turn, then once more after a pause when they were all busy.
                    for (attempt in 0 until SERVERS.size * 2) {
                        if (cancelled) break
                        if (attempt == SERVERS.size) Thread.sleep(30000)
                        val server = SERVERS[attempt % SERVERS.size]
                        val host = server.substringAfter("://").substringBefore('/')
                        try {
                            val c = SecureNet.open(server + URLEncoder.encode(query(band, regionalJob), "UTF-8"))
                            c.setRequestProperty("User-Agent", "Wisian/1.0 (Android; cycle routes download)")
                            c.setRequestProperty("Accept", "*/*")
                            c.connectTimeout = 15000
                            c.readTimeout = 60000
                            // A server that is slow to deliver a band is dropped after 90 s and the next one is tried.
                            val watchdog = java.util.Timer(true)
                            watchdog.schedule(object : java.util.TimerTask() { override fun run() { c.disconnect() } }, 90000)
                            try {
                            val code = c.responseCode
                            if (code != 200) { why.add("$host: HTTP $code"); continue }
                            remark = false
                            val fresh = NcnSet.Builder()
                            c.inputStream.use { parse(CountingStream(it, received), fresh) }
                            if (remark) { why.add("$host: server busy"); continue }
                            val parsedBand = fresh.build()
                            for (k in 0 until parsedBand.count) all.add(parsedBand, k)
                            got = true
                            } finally { watchdog.cancel() }
                            break
                        } catch (e: Throwable) {
                            why.add("$host: " + (e.message ?: e.javaClass.simpleName).take(60))
                        }
                    }
                    if (!got) break
                    if (i == jobs.size - 1) why.clear()
                }
                if (cancelled) {
                    // Stopped by the user: nothing to report.
                } else if (why.isNotEmpty() || all.count == 0) {
                    error = "Could not download the routes (" + why.distinct().joinToString("; ") + "). Check the connection and try again."
                } else {
                    progress = "Saving…"
                    if (regionalOnly) {
                        // The national routes already on the phone are kept; the regional ones come from this download.
                        val kept = NcnSet.Builder()
                        for (i in 0 until lines.count) if (!lines.regional(i)) kept.add(lines, i)
                        val fresh = all.build()
                        for (i in 0 until fresh.count) kept.add(fresh, i)
                        save(kept.build())
                    } else save(all.build())
                    onDone()
                }
            } catch (e: Throwable) {
                error = "Could not download the routes (" + (e.message ?: e.javaClass.simpleName).take(80) + ")."
            } finally {
                running.set(false)
                progress = null
            }
        }
    }

    private class CountingStream(private val src: InputStream, private val count: java.util.concurrent.atomic.AtomicLong) : InputStream() {
        override fun read(): Int = src.read().also { if (it >= 0) count.incrementAndGet() }
        override fun read(b: ByteArray, off: Int, len: Int): Int = src.read(b, off, len).also { if (it > 0) count.addAndGet(it.toLong()) }
        override fun close() = src.close()
    }

    /** Stops a download in progress. */
    fun cancel() { cancelled = true }

    /** Replaces the stored routes with an Overpass export read from [input]. Returns false if it holds no routes. */
    fun import(input: InputStream): Boolean {
        val parsed = runCatching { NcnSet.Builder().also { parse(input, it) }.build() }.getOrDefault(NcnSet.EMPTY)
        if (parsed.isEmpty) return false
        save(parsed)
        return true
    }

    /** Removes the stored routes. */
    fun delete() {
        file.delete()
        lines = NcnSet.EMPTY
        ready = false
        regional = false
    }

    private fun save(parsed: NcnSet) {
        NcnSet.write(file, parsed)
        lines = parsed
        ready = !parsed.isEmpty
        regional = parsed.hasRegional
    }

    /**
     * Reads Overpass XML (`out geom`): each relation's way members become lines labelled with the relation's `ref`.
     * Lines are simplified to about 5 m and added to [out].
     */
    internal fun parse(input: InputStream, out: NcnSet.Builder) {
        val reader = BufferedReader(InputStreamReader(input, Charsets.UTF_8), 1 shl 16)
        val pending = ArrayList<Pair<DoubleArray, DoubleArray>>()
        var la = DoubleArray(64)
        var lo = DoubleArray(64)
        var n = 0
        var inWay = false
        var ref = ""
        var rcn = false
        fun endWay() {
            if (inWay && n >= 2) pending.add(Pair(la.copyOf(n), lo.copyOf(n)))
            inWay = false
            n = 0
        }
        for (raw in reader.lineSequence()) {
            val s = raw.trim()
            if (s.startsWith("<remark")) remark = true
            when {
                s.startsWith("<relation") -> { pending.clear(); ref = ""; rcn = false; n = 0; inWay = false }
                s.startsWith("<member") -> { endWay(); inWay = s.contains("type=\"way\"") }
                s.startsWith("</member") -> endWay()
                s.startsWith("<nd ") && inWay -> {
                    val a = attr(s, "lat")?.toDoubleOrNull()
                    val b = attr(s, "lon")?.toDoubleOrNull()
                    if (a != null && b != null) {
                        if (n == la.size) { la = la.copyOf(n * 2); lo = lo.copyOf(n * 2) }
                        la[n] = a; lo[n] = b; n++
                    }
                }
                s.startsWith("<tag ") && attr(s, "k") == "ref" -> ref = attr(s, "v") ?: ""
                s.startsWith("<tag ") && attr(s, "k") == "network" -> rcn = attr(s, "v") == "rcn"
                s.startsWith("</relation") -> {
                    endWay()
                    for ((a, b) in pending) simplify(a, b)?.let { out.add(ref, rcn, it.first, it.second) }
                    pending.clear()
                }
            }
        }
    }

    private fun attr(tag: String, name: String): String? {
        val key = "$name=\""
        val i = tag.indexOf(key)
        if (i < 0) return null
        val j = tag.indexOf('"', i + key.length)
        return if (j < 0) null else tag.substring(i + key.length, j)
    }

    /** Douglas-Peucker to about 5 m; null if fewer than two points remain. */
    internal fun simplify(lat: DoubleArray, lon: DoubleArray): Pair<DoubleArray, DoubleArray>? {
        val n = lat.size
        if (n < 2) return null
        val kx = 111320.0 * cos(Math.toRadians(lat[0]))
        val ky = 110540.0
        val keep = BooleanArray(n)
        keep[0] = true; keep[n - 1] = true
        val stack = ArrayDeque<IntArray>()
        stack.add(intArrayOf(0, n - 1))
        while (stack.isNotEmpty()) {
            val (a, b) = stack.removeLast()
            var worst = 0.0
            var at = -1
            val ax = lon[a] * kx; val ay = lat[a] * ky
            val dx = lon[b] * kx - ax; val dy = lat[b] * ky - ay
            val len = hypot(dx, dy)
            for (i in a + 1 until b) {
                val px = lon[i] * kx - ax; val py = lat[i] * ky - ay
                val d = if (len < 1e-9) hypot(px, py) else abs(px * dy - py * dx) / len
                if (d > worst) { worst = d; at = i }
            }
            if (at >= 0 && worst > TOLERANCE_M) {
                keep[at] = true
                stack.add(intArrayOf(a, at)); stack.add(intArrayOf(at, b))
            }
        }
        val idx = (0 until n).filter { keep[it] }
        return Pair(DoubleArray(idx.size) { lat[idx[it]] }, DoubleArray(idx.size) { lon[idx[it]] })
    }

    private const val TOLERANCE_M = 5.0
    // Latitude bands covering Great Britain, south to north, as south/north pairs; each spans the full longitude range.
    private val BANDS = listOf(49.8 to 51.2, 51.2 to 52.3, 52.3 to 53.4, 53.4 to 54.6, 54.6 to 56.0, 56.0 to 57.6, 57.6 to 60.9)

    private fun query(band: Pair<Double, Double>, regional: Boolean): String {
        val box = "${band.first},-8.7,${band.second},1.9"
        val network = if (regional) "rcn" else "ncn"
        return "[out:xml][timeout:50];relation[\"route\"=\"bicycle\"][\"network\"=\"$network\"]($box);out geom($box);"
    }

    private val SERVERS = listOf(
        "https://overpass.private.coffee/api/interpreter?data=",
        "https://overpass.atownsend.org.uk/api/interpreter?data=",
        "https://overpass-api.de/api/interpreter?data=",
    )
}
