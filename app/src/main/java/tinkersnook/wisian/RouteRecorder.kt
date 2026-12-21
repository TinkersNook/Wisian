package tinkersnook.wisian

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import tinkersnook.wisian.engine.Router
import tinkersnook.wisian.ui.Routes

/**
 * Records the route travelled into a GPX file in Routes, writing each point as it is reached, so the file is complete whenever it is looked at
 * and an interruption loses nothing. Only the last point is held in memory. A recorded route can be resumed: the new points carry on from its
 * last one in the same line. When a recording ends it waits for the person to keep it, under the name they choose, or discard it.
 */
object RouteRecorder {
    private const val MIN_SPACING_M = 8.0
    private const val TRAILER = "</trkseg>\n</trk>\n</gpx>\n"
    private const val RECORDED_TAG = "<type>recorded</type>"

    var recording by mutableStateOf(false)
        private set
    var distanceM by mutableDoubleStateOf(0.0)
        private set
    var startedMs by mutableLongStateOf(0L)      // when this recording, or this resumption, began
        private set

    /** A recording that has ended and awaits the person's choice. [resumed]: it carried on an earlier route, so discarding removes only the new part. */
    class Finish(val file: File, val resumed: Boolean)

    var finishing by mutableStateOf<Finish?>(null)
        private set

    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "route-recorder").also { it.isDaemon = true } }
    private var out: RandomAccessFile? = null
    private var file: File? = null
    private var fresh = false
    private var points = 0
    private var resumeOffset = 0L     // where the new part of a resumed route begins in its file
    private var lastLat = Double.NaN
    private var lastLon = Double.NaN

    private fun dir(): File {
        val ctx = MapStore.appContext()
        return (ctx.getExternalFilesDir("routes") ?: File(ctx.filesDir, "routes")).also { it.mkdirs() }
    }

    /** True for a route this recorder wrote, which can be resumed. */
    fun isRecorded(f: File): Boolean = runCatching {
        f.inputStream().use { s ->
            val buf = ByteArray(600)
            val n = s.read(buf)
            n > 0 && String(buf, 0, n).contains(RECORDED_TAG)
        }
    }.getOrDefault(false)

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    /** Starts a new recording, or carries on with [resume]. False when it cannot be started (no space, or [resume] is not a recording of this app). */
    fun start(resume: File? = null): Boolean {
        if (recording) return false
        finishing = null
        return try {
            val target: File
            if (resume != null) {
                if (!isRecorded(resume)) return false
                val raf = RandomAccessFile(resume, "rw")
                val tail = ByteArray(minOf(raf.length(), 400L).toInt())
                raf.seek(raf.length() - tail.size)
                raf.readFully(tail)
                val text = String(tail)
                if (!text.endsWith(TRAILER)) { raf.close(); return false }
                val last = Regex("""<trkpt\s+lat="([-0-9.]+)"\s+lon="([-0-9.]+)"""").findAll(text).lastOrNull()
                lastLat = last?.groupValues?.get(1)?.toDoubleOrNull() ?: Double.NaN
                lastLon = last?.groupValues?.get(2)?.toDoubleOrNull() ?: Double.NaN
                distanceM = Routes.info(resume)?.lengthM ?: 0.0
                resumeOffset = raf.length() - TRAILER.length
                out = raf
                target = resume
                fresh = false
            } else {
                // Named by the day and the first free number for it, so two routes of one day can be told apart.
                val day = SimpleDateFormat("d MMM", Locale.getDefault()).format(Date())
                var n = 1
                while (File(dir(), Routes.fileName("$day route $n") + ".gpx").exists()) n++
                val title = "$day route $n"
                val f = File(dir(), Routes.fileName(title) + ".gpx")
                val head = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
                    "<gpx version=\"1.1\" creator=\"Wisian\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n" +
                    "<trk><name>" + esc(title) + "</name>" + RECORDED_TAG + "\n<trkseg>\n"
                f.writeText(head + TRAILER)
                out = RandomAccessFile(f, "rw")
                target = f
                lastLat = Double.NaN; lastLon = Double.NaN
                distanceM = 0.0
                fresh = true
            }
            file = target
            points = 0
            startedMs = System.currentTimeMillis()
            recording = true
            NavRuntime.routesTick++
            true
        } catch (e: IOException) {
            out = null
            false
        }
    }

    /** Adds the position to the recording when it is a few metres from the last one; the first point of a resumed recording joins the last of the earlier one. */
    fun add(lat: Double, lon: Double) {
        if (!recording) return
        val d = if (lastLat.isNaN()) 0.0 else Router.dist(lastLat, lastLon, lat, lon)
        if (!lastLat.isNaN() && d < MIN_SPACING_M) return
        distanceM += d
        lastLat = lat; lastLon = lon
        points++
        val raf = out ?: return
        val line = String.format(Locale.US, "<trkpt lat=\"%.7f\" lon=\"%.7f\"/>\n", lat, lon) + TRAILER
        io.execute {
            try {
                raf.seek(raf.length() - TRAILER.length)
                raf.write(line.toByteArray())
            } catch (e: IOException) {
                recording = false
                NavRuntime.message = "Recording stopped: the route could not be written. The phone may be out of space."
            }
        }
    }

    /** Ends the recording. A new one that never got a point is not kept; any other waits in [finishing] to be kept or discarded. */
    fun stop() {
        if (!recording && out == null) return
        recording = false
        val raf = out
        val f = file
        val empty = fresh && points == 0
        finishing = if (f != null && points > 0) Finish(f, !fresh) else null
        out = null; file = null
        lastLat = Double.NaN; lastLon = Double.NaN
        io.execute {
            runCatching { raf?.close() }
            if (empty) f?.delete()
            NavRuntime.routesTick++
        }
    }

    /** Keeps the finished recording as it is (the caller has renamed the file if the person asked). */
    fun keep() { finishing = null }

    /** Discards the finished recording: a new route is deleted through [delete]; a resumed one goes back to how it was before it was resumed. */
    fun discard(delete: (File) -> Unit) {
        val fin = finishing ?: return
        finishing = null
        if (!fin.resumed) { delete(fin.file); return }
        val offset = resumeOffset
        io.execute {
            runCatching {
                RandomAccessFile(fin.file, "rw").use { r ->
                    r.setLength(offset)
                    r.seek(offset)
                    r.write(TRAILER.toByteArray())
                }
            }
            NavRuntime.routesTick++
        }
    }
}
