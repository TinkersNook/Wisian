package tinkersnook.wisian

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.graphics.createBitmap
import org.mapsforge.core.model.Tile
import org.mapsforge.core.util.MercatorProjection
import org.mapsforge.map.android.graphics.AndroidGraphicFactory
import org.mapsforge.map.layer.cache.InMemoryTileCache
import org.mapsforge.map.layer.renderer.DatabaseRenderer
import org.mapsforge.map.layer.renderer.RendererJob
import org.mapsforge.map.model.DisplayModel
import org.mapsforge.map.reader.MapFile
import org.mapsforge.map.rendertheme.internal.MapsforgeThemes
import org.mapsforge.map.rendertheme.rule.RenderThemeFuture
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.cos

/**
 * Developer timing of the ways to draw the map picture for Send my location at the phone's current position. The first
 * is the app's own drawing, timed stage by stage; the others draw with the map engine that draws the NAV map, at two
 * zoom levels and with and without labels. The report lists times and the pictures are saved in the logs folder.
 */
object PictureBench {
    var running by mutableStateOf(false)
        private set
    var report by mutableStateOf("")
        private set

    private const val RUNS = 3

    fun start() {
        if (running) return
        running = true
        report = "Timing the map picture. Leave the phone alone for about a minute."
        Thread {
            val text = try { run() } catch (e: Throwable) { "Failed: $e" }
            report = text
            runCatching { File(logs(), "picture-bench.txt").writeText(text) }
            running = false
        }.apply { name = "picture-bench"; start() }
    }

    /** Opens the share sheet with the report and the pictures from the last run, so they can be sent from the phone. */
    fun share(context: android.content.Context) {
        val files = listOf("picture-bench.txt", "picture-bench-own.png", "picture-bench-engine-z17.jpg", "picture-bench-engine-z16.jpg")
            .map { File(logs(), it) }.filter { it.exists() }
        if (files.isEmpty()) return
        val uris = ArrayList(files.map { androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".fileprovider", it) })
        val send = android.content.Intent(android.content.Intent.ACTION_SEND_MULTIPLE).setType("*/*")
            .putParcelableArrayListExtra(android.content.Intent.EXTRA_STREAM, uris)
            .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { context.startActivity(android.content.Intent.createChooser(send, "Picture timing files").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    private fun logs(): File = MapStore.appContext().let { it.getExternalFilesDir("logs") ?: it.filesDir }

    private class Timed<T>(val value: T, val ms: Long)

    private inline fun <T> timed(block: () -> T): Timed<T> {
        val t = System.nanoTime()
        val v = block()
        return Timed(v, (System.nanoTime() - t) / 1_000_000)
    }

    private fun run(): String {
        val f = LocationShare.current() ?: return "No position yet. Wait for a position, then try again."
        val map = MapStore.defaultFile() ?: return "There is no default map."
        val sb = StringBuilder()
        sb.append("Map picture timing\n")
        sb.append(android.os.Build.MANUFACTURER).append(' ').append(android.os.Build.MODEL).append(", ")
            .append(Runtime.getRuntime().availableProcessors()).append(" cores\n")
        sb.append("Map ").append(map.name).append(", ").append(map.length() / 1_000_000).append(" MB\n")
        sb.append("Position %.5f, %.5f, within %d m\n\n".format(java.util.Locale.US, f.lat, f.lon, f.errM))
        ownDrawing(f, map, sb)
        engineDrawing(f, map, sb, "Map engine, zoom 17, labels on", 17, true, "picture-bench-engine-z17.jpg")
        engineDrawing(f, map, sb, "Map engine, zoom 17, labels on (again)", 17, true, null)
        engineDrawing(f, map, sb, "Map engine, zoom 17, labels off", 17, false, null)
        engineDrawing(f, map, sb, "Map engine, zoom 16, labels on", 16, true, "picture-bench-engine-z16.jpg")
        sb.append("\nPictures saved in the logs folder: picture-bench-own.png, picture-bench-engine-z17.jpg, picture-bench-engine-z16.jpg\n")
        return sb.toString()
    }

    /** The app's own drawing: each stage timed, three runs (the first is the slowest, as nothing is cached). */
    private fun ownDrawing(f: LocationShare.Fix, map: File, sb: StringBuilder) {
        sb.append("Own drawing, stage by stage (ms)\n")
        var last: Bitmap? = null
        for (run in 1..RUNS) {
            val total = System.nanoTime()
            val w600 = timed { RoadSource.load(map, f.lat, f.lon, 600.0) }
            val w300 = timed { RoadSource.load(map, f.lat, f.lon, 300.0) }
            val place = timed { Surroundings.find(f.lat, f.lon, f.errM, w600.value) }
            val names = timed { Surroundings.landmarksNear(f.lat, f.lon, 300.0) }
            val draw = timed { MapPicture.render(f.lat, f.lon, f.errM, place.value, w600.value) }
            val png = timed { ByteArrayOutputStream().also { draw.value?.compress(Bitmap.CompressFormat.PNG, 100, it) }.size() }
            last = draw.value ?: last
            sb.append("  run $run: read 600 m ${w600.ms} (${w600.value?.size ?: 0} ways), read 300 m ${w300.ms} (${w300.value?.size ?: 0}), ")
                .append("road+place ${place.ms}, places ${names.ms}, draw ${draw.ms}, PNG ${png.ms} (${png.value / 1024} KB), ")
                .append("all ${(System.nanoTime() - total) / 1_000_000}\n")
        }
        last?.let { b -> runCatching { File(logs(), "picture-bench-own.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } } }
        sb.append('\n')
    }

    /** Nine tiles (3 x 3) around the position drawn by the NAV map's own tile renderer, one after another and then three at a time. */
    private fun engineDrawing(f: LocationShare.Fix, map: File, sb: StringBuilder, title: String, zoom: Int, labels: Boolean, save: String?) {
        sb.append(title).append(" (ms)\n")
        try {
            val z = zoom.toByte()
            val start = System.nanoTime()
            val store = MapFile(map)
            val display = DisplayModel()
            val theme = RenderThemeFuture(AndroidGraphicFactory.INSTANCE, MapsforgeThemes.DEFAULT, display)
            val themeTime = timed { Thread(theme).apply { start() }; theme.get() }
            val renderer = DatabaseRenderer(store, AndroidGraphicFactory.INSTANCE, InMemoryTileCache(1), null, labels, false, null)
            val size = display.tileSize
            val cx = MercatorProjection.longitudeToTileX(f.lon, z)
            val cy = MercatorProjection.latitudeToTileY(f.lat, z)
            val max = Tile.getMaxTileNumber(z)
            val tiles = ArrayList<Triple<Int, Int, Tile>>()
            for (dy in -1..1) for (dx in -1..1) tiles.add(Triple(dx, dy, Tile((cx + dx).coerceIn(0, max), (cy + dy).coerceIn(0, max), z, size)))
            fun render(t: Tile) = renderer.executeJob(RendererJob(t, store, theme, display, 1f, false, false))

            val each = tiles.map { timed { render(it.third) } }
            val sequential = each.sumOf { it.ms }
            val ground = 40_075_016.0 * cos(Math.toRadians(f.lat)) / (1L shl zoom)
            sb.append("  theme ${themeTime.ms}, tile $size px = ${ground.toInt()} m wide, first tile ${each.first().ms}, ")
                .append("median tile ${each.map { it.ms }.sorted()[each.size / 2]}, nine tiles one by one $sequential\n")

            val pool = Executors.newFixedThreadPool(3)
            val parallel = timed { pool.invokeAll(tiles.map { t -> Callable { render(t.third) } }).map { it.get() } }
            pool.shutdown()
            sb.append("  nine tiles three at a time ${parallel.ms}")

            val stitch = timed {
                val out = createBitmap(size * 3, size * 3)
                val canvas = Canvas(out)
                parallel.value.forEachIndexed { i, tb ->
                    if (tb != null) {
                        canvas.drawBitmap(AndroidGraphicFactory.getBitmap(tb), ((i % 3) * size).toFloat(), ((i / 3) * size).toFloat(), null)
                        tb.decrementRefCount()
                    }
                }
                out
            }
            sb.append(", join ${stitch.ms}, start to finish ${(System.nanoTime() - start) / 1_000_000}\n")
            if (save != null) runCatching { File(logs(), save).outputStream().use { stitch.value.compress(Bitmap.CompressFormat.JPEG, 85, it) } }
            theme.decrementRefCount()
            store.close()
        } catch (e: Throwable) {
            sb.append("  failed: ").append(e).append('\n')
        }
        sb.append('\n')
    }
}
