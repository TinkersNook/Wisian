package tinkersnook.wisian

import java.io.File
import kotlin.math.abs
import kotlin.math.cos

/**
 * The bus stops and route lines near the map view, for drawing. A map's bus files can cover a country, so a small map's are read whole
 * and a big one's only for a window round the view, which is read again when the view moves out of it. Reading is off the main thread.
 */
object BusWindow {
    class View(val stops: List<BusStop>, val links: List<BusLink>)

    private val EMPTY = View(emptyList(), emptyList())
    private const val SMALL_BYTES = 1_500_000L
    private const val HALF_DEG_LAT = 0.22      // about 25 km each side of the window's centre
    private const val STOPS_HEADER = "#wisian-bus 1"
    private const val LINES_HEADER = "#wisian-busline 1"

    @Volatile var view: View = EMPTY; private set
    @Volatile private var map: File? = null
    @Volatile private var centre: DoubleArray? = null   // latitude, longitude the loaded window is centred on
    @Volatile private var loading = false
    @Volatile private var generation = 0
    private var changed: (() -> Unit)? = null

    /** Starts on [file]'s bus data ([redraw] is called when a window arrives). A small file is read now; a big one waits for [touch]. */
    fun use(file: File, redraw: () -> Unit) {
        generation++
        map = file
        changed = redraw
        centre = null
        val stops = BusData.fileFor(file)
        val lines = BusData.linesFor(file)
        view = if (stops.length() + lines.length() <= SMALL_BYTES) View(BusData.load(file), BusData.loadLines(file)) else EMPTY
        if (view !== EMPTY) centre = doubleArrayOf(0.0, 0.0)   // whole: never reloaded
    }

    fun clear() { generation++; map = null; view = EMPTY; centre = null }

    /** Called with the centre of the view while it is drawn: reads a new window when the view has moved far from the last one. */
    fun touch(lat: Double, lon: Double) {
        val file = map ?: return
        if (loading) return
        val c = centre
        if (c != null && (c[0] == 0.0 && c[1] == 0.0 || abs(lat - c[0]) < HALF_DEG_LAT / 2 && abs(lon - c[1]) < HALF_DEG_LAT / 2 / cos(Math.toRadians(lat)))) return
        loading = true
        val gen = generation
        Thread {
            try {
                val dLon = HALF_DEG_LAT / cos(Math.toRadians(lat))
                val v = read(file, lat - HALF_DEG_LAT, lon - dLon, lat + HALF_DEG_LAT, lon + dLon)
                if (gen == generation) { view = v; centre = doubleArrayOf(lat, lon); changed?.invoke() }
            } catch (_: Throwable) {
                if (gen == generation) { centre = doubleArrayOf(lat, lon) }   // not tried again until the view moves
            } finally { loading = false }
        }.apply { isDaemon = true; name = "bus-window"; priority = Thread.MIN_PRIORITY }.start()
    }

    /** The stops and route lines of [file] inside a box, read a line at a time. */
    private fun read(file: File, la0: Double, lo0: Double, la1: Double, lo1: Double): View {
        val stops = ArrayList<BusStop>()
        val links = ArrayList<BusLink>()
        stopRows(BusData.fileFor(file)) { la, lo, routes, name -> if (la in la0..la1 && lo in lo0..lo1) stops.add(BusStop(la, lo, routes, name)) }
        val lines = BusData.linesFor(file)
        if (lines.isFile) runCatching {
            lines.bufferedReader().useLines { seq ->
                val it = seq.iterator()
                if (!it.hasNext() || it.next() != LINES_HEADER) return@useLines
                while (it.hasNext()) {
                    val row = it.next()
                    // The first point decides whether the row is looked at, so most rows are not decoded.
                    val t1 = row.indexOf('\t'); val t2 = row.indexOf('\t', t1 + 1)
                    if (t1 < 0 || t2 < 0) continue
                    val la = (row.substring(t1 + 1, t2).toLongOrNull() ?: continue) / 1e5
                    val t3 = row.indexOf('\t', t2 + 1)
                    val lo = (row.substring(t2 + 1, if (t3 < 0) row.length else t3).toLongOrNull() ?: continue) / 1e5
                    if (la < la0 - 0.15 || la > la1 + 0.15 || lo < lo0 - 0.2 || lo > lo1 + 0.2) continue
                    val link = BusData.decodeLine(row) ?: continue
                    if (link.lat.indices.any { link.lat[it] in la0..la1 && link.lon[it] in lo0..lo1 }) links.add(link)
                }
            }
        }
        return View(stops, links)
    }

    /** Calls [each] for every stop row of [file]: latitude, longitude, route numbers, name. */
    private inline fun stopRows(file: File, crossinline each: (Double, Double, String, String) -> Unit) {
        if (!file.isFile) return
        runCatching {
            file.bufferedReader().useLines { seq ->
                val it = seq.iterator()
                if (!it.hasNext() || it.next() != STOPS_HEADER) return@useLines
                while (it.hasNext()) {
                    val row = it.next()
                    val t1 = row.indexOf('\t'); val t2 = row.indexOf('\t', t1 + 1); val t3 = row.indexOf('\t', t2 + 1)
                    if (t1 < 0 || t2 < 0) continue
                    val la = row.substring(0, t1).toDoubleOrNull() ?: continue
                    val lo = row.substring(t1 + 1, t2).toDoubleOrNull() ?: continue
                    each(la, lo, row.substring(t2 + 1, if (t3 < 0) row.length else t3), if (t3 < 0) "" else row.substring(t3 + 1))
                }
            }
        }
    }

    /** The bus stop of [file]'s data nearest ([lat], [lon]) within [reachM], or null. File work: call off the main thread. */
    fun stopNear(file: File, lat: Double, lon: Double, reachM: Double): BusStop? {
        val dLat = reachM / 111_320.0 * 1.2
        val dLon = dLat / cos(Math.toRadians(lat))
        var best: BusStop? = null
        var bestD = reachM
        stopRows(BusData.fileFor(file)) { la, lo, routes, name ->
            if (la in (lat - dLat)..(lat + dLat) && lo in (lon - dLon)..(lon + dLon)) {
                val d = tinkersnook.wisian.engine.Router.dist(lat, lon, la, lo)
                if (d <= bestD) { bestD = d; best = BusStop(la, lo, routes, name) }
            }
        }
        return best
    }
}
