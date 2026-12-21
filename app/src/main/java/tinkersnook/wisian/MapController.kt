package tinkersnook.wisian

import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withSave
import kotlin.math.pow
import kotlin.math.sqrt
import org.mapsforge.core.model.LatLong
import org.mapsforge.map.android.graphics.AndroidGraphicFactory
import org.mapsforge.map.android.util.AndroidUtil
import org.mapsforge.map.android.view.MapView
import org.mapsforge.map.layer.cache.TileCache
import org.mapsforge.map.layer.hills.AdaptiveClasyHillShading
import org.mapsforge.map.layer.hills.DemFolderFS
import org.mapsforge.map.layer.hills.HillsRenderConfig
import org.mapsforge.map.layer.hills.MemoryCachingHgtReaderTileSource
import org.mapsforge.map.layer.overlay.Polyline
import org.mapsforge.core.graphics.Style
import org.mapsforge.map.layer.renderer.TileRendererLayer
import org.mapsforge.map.reader.MapFile
import org.mapsforge.map.rendertheme.internal.MapsforgeThemes
import java.io.File
import kotlin.math.cos
import kotlin.math.ln

/** One-time setup the map library needs. */
object MapSupport {
    private var ready = false

    fun init(app: Application) {
        if (ready) return
        AndroidGraphicFactory.createInstance(app)
        applyThreads()
        ready = true
    }

    /**
     * Sets the number of tile-drawing threads for maps shown from now on: the chosen number, or by default half the
     * cores (the library's default is cores + 1), always leaving two for the screen's own threads.
     */
    fun applyThreads() {
        val cores = Runtime.getRuntime().availableProcessors()
        val auto = (cores / 2).coerceAtLeast(2).coerceAtMost((cores - 2).coerceAtLeast(1))
        org.mapsforge.core.util.Parameters.NUMBER_OF_THREADS = if (NavRuntime.tileThreads > 0) NavRuntime.tileThreads else auto
    }

    /** Threads for background work that should yield to the threads drawing the screen. */
    fun backgroundThreads(name: String): java.util.concurrent.ThreadFactory = java.util.concurrent.ThreadFactory { r ->
        Thread({ android.os.Process.setThreadPriority(BACKGROUND_NICE); r.run() }, name).apply { isDaemon = true }
    }
    private const val BACKGROUND_NICE = 5
}

/** What the map draws: theme (0 standard, 1 cycling, 2 motorbike), dark variant, hillshade, contours. */
data class MapOptions(
    val theme: Int,
    val dark: Boolean,
    val hillshade: Boolean,
    val contours: Boolean,
    val demDir: File,
    val footColour: Int = 0,           // footpaths drawn in this colour; 0 for none
    val cycleColour: Int = 0,          // cycle paths likewise
    val footWidth: Float = 1f,         // thickness multipliers
    val cycleWidth: Float = 1f,
    val contourColour: Int = 0,        // 0 for the automatic colour
    val contourWidth: Float = 1f,
    val hillshadeColour: Int = 0,      // 0 for the default shadow colour
    val ncnColour: Int = 0,            // National Cycle Network routes in this colour; 0 for none
    val ncnWidth: Float = 1f,
    val bridleColour: Int = 0,         // bridleways in this colour; 0 for none
    val bridleWidth: Float = 1f,
    val railColour: Int = 0,           // railway lines in this colour; 0 for none
    val railWidth: Float = 1f,
    val busColour: Int = 0,            // bus stops with their route numbers in this colour; 0 for none
    val tubeColour: Int = 0,           // Underground tunnels in this colour; 0 for none
    val tubeWidth: Float = 1f,
    val fuelColour: Int = 1,           // petrol stations and charging points: 1 the style's own symbols, 0 none, else drawn in this (opaque) colour
)

/**
 * A Mapsforge map view that draws one .map file and is driven from outside: it never pans on touch. The caller sets
 * the centre and the scale in metres per pixel so the track drawn above it lines up.
 */
@SuppressLint("ClickableViewAccessibility")   // the map view ignores touches: the app pans and zooms it itself
class MapController(context: Context, cacheTiles: Int = 0, private val flat: Boolean = false) {
    /**
     * The main map (default cache) shows a shifted bitmap while moving; the small preview maps draw directly. A [flat] map
     * (north up, never tilted or turned, whatever the main map is doing) is drawn the first way too, with a cache of [cacheTiles].
     */
    private val snapshots = cacheTiles <= 0 || flat
    val view = MapView(context)
    private val tileSize = view.model.displayModel.tileSize
    private val cache: TileCache = org.mapsforge.map.layer.cache.InMemoryTileCache(
        if (cacheTiles > 0) cacheTiles
        else AndroidUtil.getMinimumCacheSize(context, tileSize, view.model.frameBufferModel.overdrawFactor, 4f) * 2,
    )
    private var layer: TileRendererLayer? = null
    private var store: MapFile? = null
    private var lastFile: File? = null
    private var lastOverlays: Overlays? = null
    private var contourLayer: ContourLayer? = null
    private val trailLayers = ArrayList<org.mapsforge.map.layer.Layer>()
    private var hills: HillsRenderConfig? = null
    private val routeLines = ArrayList<Polyline>()
    private var routeLabels: RouteLabelLayer? = null
    private val directionLayers = ArrayList<org.mapsforge.map.layer.Layer>()
    private var markerLayer: MarkerLayer? = null

    /** Run at the start of every frame of the map, to move it to the current view; set by the screen that owns the pan and zoom. */
    var beforeDraw: (() -> Unit)? = null
    private val density = context.resources.displayMetrics.density

    /** The view that goes on screen. It draws the map layers straight onto its own canvas each frame. */
    val surface: android.view.View = TileSurface(context)
    // Dark whenever the app is, from the first frame: a pale surface while a map or route opens would blind someone with night-adapted eyes.
    private var surfaceBackground = if ((context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES) 0xFF1E1E1E.toInt() else 0xFFEEEEEE.toInt()

    /**
     * Draws the map. The main map ([snapshots]) draws the tile layer straight onto the screen each frame (tiles are
     * ready-made bitmaps, so a tile shows as soon as it is rendered, and tiles beyond the screen are requested ahead).
     * The other layers (contours, trails, routes, markers) are painted into a transparent bitmap larger than the screen
     * on a background thread; while the view moves that bitmap is only shifted and scaled. A fresh one is painted when
     * the view nears its edge, the zoom changes much, or those layers change. The other maps paint every layer straight
     * onto the screen each frame.
     */
    private inner class TileSurface(c: Context) : android.view.View(c) {
        private var until = 0L

        /**
         * The painted bitmap and the view it was painted for: map scale and the centre in world pixels at that scale.
         * The bitmap covers [logicalW] x [logicalH] surface pixels at [q] of full resolution.
         */
        private inner class Shot(
            val bitmap: android.graphics.Bitmap, val sf: Double, val cx: Double, val cy: Double, val surfaceW: Int, val surfaceH: Int,
            val q: Float, val logicalW: Int, val logicalH: Int,
        )

        private var front: Shot? = null
        private var previous: android.graphics.Bitmap? = null
        private val pool = ArrayList<android.graphics.Bitmap>()
        private var rendering = false
        private var doneAt = 0L
        private var released = false
        @Volatile private var dirty = true
        private val renderer = java.util.concurrent.Executors.newSingleThreadExecutor(MapSupport.backgroundThreads("map-overlay"))
        private val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
        private val matrix = android.graphics.Matrix()

        /** Asks for a frame; the legacy maps also keep repainting for a few seconds so late tiles appear. */
        fun kick(now: Boolean = false) {
            if (!snapshots) until = android.os.SystemClock.uptimeMillis() + 8000
            if (now) invalidate() else postInvalidateOnAnimation()
        }

        /** The layers or tiles changed: the bitmap is repainted soon. */
        fun changed() {
            dirty = true
            kick()
        }

        fun release() {
            released = true
            renderer.shutdownNow()
            front = null; previous = null; pool.clear()
        }

        private fun worldX(lon: Double, size: Double) = Projection.worldX(lon, size)
        private fun worldY(lat: Double, size: Double) = Projection.worldY(lat, size)

        /** Extra bitmap around the screen, as a fraction of its size on each side; the tilted or turned layout is already large. */
        private fun margin() = if (!flat && (NavRuntime.tilt3d || NavRuntime.headingUp)) 0.1 else 0.4

        /** The share of full resolution the overlay bitmap of [bw] x [bh] surface pixels is painted at, so a very large one stays within [MAX_OVERLAY_PX]. */
        private fun overlayScale(bw: Int, bh: Int): Float {
            val px = bw.toLong() * bh
            return if (px <= MAX_OVERLAY_PX) 1f else sqrt(MAX_OVERLAY_PX.toDouble() / px).toFloat()
        }

        /** Paints the overlay [layers] around [pos] at map scale [sf] onto the transparent [bmp], which holds the surface's pixels at [q] of full size. */
        private fun paintInto(bmp: android.graphics.Bitmap, pos: org.mapsforge.core.model.MapPosition, sf: Double, layers: List<org.mapsforge.map.layer.Layer>, q: Float) {
            val canvas = android.graphics.Canvas(bmp)
            bmp.eraseColor(0)
            canvas.scale(q, q)
            val z = pos.zoomLevel
            val s = (sf / 2.0.pow(z.toDouble())).toFloat()
            val bw = (bmp.width / q).toInt(); val bh = (bmp.height / q).toInt()
            val vw = (bw / s).toInt().coerceAtLeast(1)
            val vh = (bh / s).toInt().coerceAtLeast(1)
            val dim = org.mapsforge.core.model.Dimension(vw, vh)
            val topLeft = org.mapsforge.map.util.MapPositionUtil.getTopLeftPoint(pos, dim, tileSize)
            val box = org.mapsforge.map.util.MapPositionUtil.getBoundingBox(pos, org.mapsforge.core.model.Rotation.NULL_ROTATION, tileSize, dim, 0.5f, 0.5f)
            canvas.withSave {
                markerLayer?.drawScale = s
                canvas.scale(s, s, bw / 2f, bh / 2f)
                canvas.translate((bw - vw) / 2f, (bh - vh) / 2f)
                val gc = AndroidGraphicFactory.createGraphicContext(canvas)
                for (l in layers) if (l.isVisible) l.draw(box, z, gc, topLeft, org.mapsforge.core.model.Rotation.NULL_ROTATION)
                gc.destroy()
            }
        }

        /** A bitmap of the size [w] x [h] that is neither on screen nor the one just replaced. */
        private fun spareBitmap(w: Int, h: Int): android.graphics.Bitmap {
            pool.removeAll { it.width != w || it.height != h }
            pool.firstOrNull { it !== front?.bitmap && it !== previous }?.let { return it }
            return createBitmap(w, h).also { pool.add(it) }
        }

        private fun render(sync: Boolean) {
            if (rendering || released) return
            val mvp = view.model.mapViewPosition
            val pos = mvp.mapPosition
            val sf = mvp.scaleFactor
            val m = margin()
            val bw = (width * (1 + 2 * m)).toInt(); val bh = (height * (1 + 2 * m)).toInt()
            val q = overlayScale(bw, bh)
            val size = tileSize * sf
            val cx = worldX(pos.latLong.longitude, size); val cy = worldY(pos.latLong.latitude, size)
            val layers = ArrayList<org.mapsforge.map.layer.Layer>()
            for (l in view.layerManager.layers) if (l !== layer) layers.add(l)
            val bmp = spareBitmap((bw * q).toInt().coerceAtLeast(1), (bh * q).toInt().coerceAtLeast(1))
            val sw = width; val sh = height
            dirty = false
            if (sync) {
                val t0 = System.nanoTime()
                runCatching { paintInto(bmp, pos, sf, layers, q) }
                MapStats.repaint(MapStats.current(), (System.nanoTime() - t0) / 1e6)
                previous = front?.bitmap
                front = Shot(bmp, sf, cx, cy, sw, sh, q, bw, bh)
                return
            }
            rendering = true
            renderer.execute {
                val t0 = System.nanoTime()
                val ok = try { paintInto(bmp, pos, sf, layers, q); true } catch (e: Throwable) { false }
                MapStats.repaint(MapStats.current(), (System.nanoTime() - t0) / 1e6)
                post {
                    rendering = false
                    if (ok && !released) {
                        previous = front?.bitmap
                        front = Shot(bmp, sf, cx, cy, sw, sh, q, bw, bh)
                    } else dirty = true
                    doneAt = android.os.SystemClock.uptimeMillis()
                    invalidate()
                }
            }
        }

        private var lastFrame = 0L

        override fun onDraw(c: android.graphics.Canvas) {
            if (snapshots && !flat && layer != null) StartTrace.mark("map drawn")
            val t0 = System.nanoTime()
            val mode = MapStats.current()
            paintFrame(c)
            if (snapshots && !flat) {
                val gap = (t0 - lastFrame) / 1e6
                if (lastFrame != 0L && gap < 400) MapStats.frame(mode, gap, (System.nanoTime() - t0) / 1e6)
                lastFrame = t0
            }
        }

        private fun paintFrame(c: android.graphics.Canvas) {
            // Take the latest view just before drawing, so the map and the track drawn over it always agree.
            beforeDraw?.invoke()
            c.drawColor(surfaceBackground)
            if (width < 2 || height < 2) return
            if (snapshots && !flat && NavRuntime.mapOff) return      // the benchmark's baseline: no map at all
            if (!snapshots) { drawDirect(c, null, 1f); return }
            layer?.let { drawDirect(c, it, if (flat) 1.2f else if (NavRuntime.tilt3d || NavRuntime.headingUp) 1.25f else 1.7f) }
            val mvp = view.model.mapViewPosition
            val pos = mvp.mapPosition
            val sf = mvp.scaleFactor
            var f = front
            val m = margin()
            if (f == null || f.surfaceW != width || f.surfaceH != height || f.logicalW != (width * (1 + 2 * m)).toInt()) {
                if (rendering) return
                render(sync = true)
                f = front
            }
            f ?: return
            val size = tileSize * sf
            val cx = worldX(pos.latLong.longitude, size); val cy = worldY(pos.latLong.latitude, size)
            val k = sf / f.sf
            // Where the bitmap's centre falls on the screen now.
            val sx = (width / 2.0 + f.cx * k - cx).toFloat()
            val sy = (height / 2.0 + f.cy * k - cy).toFloat()
            matrix.reset()
            matrix.postTranslate(-f.bitmap.width / 2f, -f.bitmap.height / 2f)
            matrix.postScale((k / f.q).toFloat(), (k / f.q).toFloat())
            matrix.postTranslate(sx, sy)
            c.drawBitmap(f.bitmap, matrix, paint)
            drawUpright(c, pos.zoomLevel, sf, cx, cy)
            // Repaint before the bitmap's edge reaches the screen, when the scale has drifted, or when something changed.
            val halfW = (k * f.logicalW / 2).toFloat(); val halfH = (k * f.logicalH / 2).toFloat()
            val keepX = (0.5 * k * (f.logicalW - f.surfaceW) / 2).toFloat()
            val keepY = (0.5 * k * (f.logicalH - f.surfaceH) / 2).toFloat()
            val near = sx - halfW > -keepX || sx + halfW < width + keepX || sy - halfH > -keepY || sy + halfH < height + keepY
            // Changes wait a moment between repaints so they do not hog the processor.
            val now = android.os.SystemClock.uptimeMillis()
            if (near || k !in 0.8..1.25 || (dirty && now - doneAt >= REPAINT_GAP_MS)) render(sync = false)
            else if (dirty) postInvalidateDelayed(REPAINT_GAP_MS)
        }

        /** Draws the layers' upright symbols over the overlay bitmap, counter-turned so they stay upright, and leaned to stand up in a tilted view. */
        private fun drawUpright(c: android.graphics.Canvas, zoom: Byte, sf: Double, cx: Double, cy: Double) {
            var p: Projection? = null
            for (l in view.layerManager.layers) {
                if (l !is UprightLayer || !l.isVisible) continue
                val proj = p ?: Projection(zoom, sf, tileSize, cx, cy, width.toFloat(), height.toFloat()).also { p = it }
                l.drawUpright(c, proj, if (flat) 0f else NavRuntime.mapRot, if (!flat && NavRuntime.tilt3d) LEAN_3D else 1f)
            }
        }

        /** Draws [only] (or every layer when null) onto [c]; the layer is asked for tiles over [reach] times the screen. */
        private fun drawDirect(c: android.graphics.Canvas, only: org.mapsforge.map.layer.Layer?, reach: Float) {
            try {
                val mvp = view.model.mapViewPosition
                val pos = mvp.mapPosition
                val z = pos.zoomLevel
                val s = (mvp.scaleFactor / 2.0.pow(z.toDouble())).toFloat()
                val vw = (width / s).toInt().coerceAtLeast(1)
                val vh = (height / s).toInt().coerceAtLeast(1)
                val dim = org.mapsforge.core.model.Dimension(vw, vh)
                val topLeft = org.mapsforge.map.util.MapPositionUtil.getTopLeftPoint(pos, dim, tileSize)
                val wide = org.mapsforge.core.model.Dimension((vw * reach).toInt(), (vh * reach).toInt())
                val box = org.mapsforge.map.util.MapPositionUtil.getBoundingBox(pos, org.mapsforge.core.model.Rotation.NULL_ROTATION, tileSize, wide, 0.5f, 0.5f)
                c.withSave {
                    markerLayer?.drawScale = s
                    c.scale(s, s, width / 2f, height / 2f)
                    c.translate((width - vw) / 2f, (height - vh) / 2f)
                    val gc = AndroidGraphicFactory.createGraphicContext(c)
                    if (only != null) { if (only.isVisible) only.draw(box, z, gc, topLeft, org.mapsforge.core.model.Rotation.NULL_ROTATION) }
                    else for (l in view.layerManager.layers) if (l.isVisible) l.draw(box, z, gc, topLeft, org.mapsforge.core.model.Rotation.NULL_ROTATION)
                    gc.destroy()
                }
                if (only != null && Benchmark.running) countMissingTiles(pos, z, dim, topLeft)
            } catch (e: Throwable) {
                // A failed frame leaves the plain background; the next repaint tries again.
            }
            if (android.os.SystemClock.uptimeMillis() < until) postInvalidateDelayed(150)
        }

        private val createJob: java.lang.reflect.Method? by lazy {
            runCatching {
                var k: Class<*>? = (layer as Any?)?.javaClass
                var found: java.lang.reflect.Method? = null
                while (k != null && found == null) {
                    found = k.declaredMethods.firstOrNull { it.name == "createJob" && it.parameterTypes.size == 1 && it.parameterTypes[0] == org.mapsforge.core.model.Tile::class.java }
                    k = k.superclass
                }
                found?.also { it.isAccessible = true }
            }.getOrNull()
        }

        /** Counts the tiles in view that are not in the tile cache yet, for the benchmark's measure of pop-in. */
        private fun countMissingTiles(pos: org.mapsforge.core.model.MapPosition, z: Byte, dim: org.mapsforge.core.model.Dimension, topLeft: org.mapsforge.core.model.Point) {
            val make = createJob ?: return
            val visible = org.mapsforge.map.util.MapPositionUtil.getBoundingBox(pos, org.mapsforge.core.model.Rotation.NULL_ROTATION, tileSize, dim, 0.5f, 0.5f)
            var missing = 0
            for (p in org.mapsforge.map.util.LayerUtil.getTilePositions(visible, z, topLeft, tileSize)) {
                val job = make.invoke(layer, p.tile) as org.mapsforge.map.layer.queue.Job
                if (!cache.containsKey(job)) missing++
            }
            MapStats.visibleTiles(missing)
        }
    }

    private val tileObserver = org.mapsforge.map.model.common.Observer {
        if (snapshots) MapStats.tile(MapStats.current())
        surface.postInvalidateOnAnimation()
    }

    init {
        // A finished tile is announced by the cache; repaint so it shows without waiting for the next change.
        cache.addObserver(tileObserver)
        view.isClickable = false
        view.setOnTouchListener { _, _ -> true }
        view.mapScaleBar.isVisible = false
        view.setBuiltInZoomControls(false)
    }

    /** The Underground layer's thickness, which an Underground stretch of a route is drawn at. */
    private var tubeThickness = 1f

    /** The layers drawn over the base map (trails, railway, bus, Underground, cycle routes): what a change of travel mode alters. Read by [prepareOverlays]. */
    class Overlays internal constructor(
        internal val o: MapOptions, internal val stationList: List<Station>, internal val hasBusData: Boolean, internal val showBus: Boolean,
        internal val tunnels: List<Pair<DoubleArray, DoubleArray>>?, internal val ncnLimit: DoubleArray?,
    )

    /** What [attach] puts on screen: the map file opened, its style and hillshade set-up, and the [overlays], all read by [prepare]. */
    class Prepared internal constructor(
        internal val file: File, internal val o: MapOptions, internal val map: MapFile,
        internal val theme: org.mapsforge.map.rendertheme.XmlRenderTheme, internal val cfg: HillsRenderConfig?,
        internal val overlays: Overlays,
    )

    /** Shows [file] with the chosen theme and layers. Returns false if the file cannot be read. */
    fun show(file: File, o: MapOptions): Boolean = prepare(file, o)?.let { attach(it) } ?: false

    /** The slow part of [show] (opening the file, restyling the style, reading the station list); it touches no view, so it can run off the main thread. Null if the file cannot be read. */
    fun prepare(file: File, o: MapOptions): Prepared? {
        val map = runCatching { MapFile(file) }.getOrNull() ?: return null
        // A Freizeitkarte map is drawn with its own theme once that is fetched; otherwise the built-in styles.
        val own = if (FzkThemes.isFzk(file)) FzkThemes.xml(o.dark)?.let { f -> runCatching { org.mapsforge.map.rendertheme.ExternalRenderTheme(f) }.getOrNull() } else null
        val builtIn: org.mapsforge.map.rendertheme.XmlRenderTheme = own ?: when (o.theme) {
            1 -> MapsforgeThemes.BIKER
            2 -> MapsforgeThemes.MOTORIDER
            else -> if (o.dark) MapsforgeThemes.DARK else MapsforgeThemes.DEFAULT
        }
        // The style's own fuel and charging symbols, recoloured to the Fuel Stops colour.
        // The built-in styles also lose their bus stop and station symbols where the app draws those itself (from the bus data and the station list).
        val hasBusData = own == null && BusData.exists(file)
        val haveStations = own == null && NationalRail.ready(file.parentFile)
        // The style's own stop and station symbols go whenever Wisian has the data; ours are drawn only while their layer is on
        // (Auto: bus stops in Bus mode, stations in Train mode).
        val drop = (if (hasBusData) 1 else 0) or (if (haveStations && NationalRail.stations(file.parentFile!!).isNotEmpty()) 2 else 0)
        val theme = if (o.fuelColour == 1 && own != null) builtIn
        else ThemeFilter.restyle(builtIn, (if (own != null) "fzk" else "t${o.theme}") + (if (o.dark) "d" else "l"), o.fuelColour, if (own != null) FzkThemes.xml(o.dark)?.parentFile else null, drop)
        val cfg = if (o.hillshade) {
            HillsRenderConfig(
                MemoryCachingHgtReaderTileSource(DemFolderFS(o.demDir), AdaptiveClasyHillShading(), AndroidGraphicFactory.INSTANCE),
            ).indexOnThread().also { if (o.hillshadeColour != 0) it.setColor(o.hillshadeColour or 0xFF000000.toInt()) }
        } else null
        return Prepared(file, o, map, theme, cfg, prepareOverlays(file, o))
    }

    /** The slow part of [setOverlays]; touches no view, so it can run off the main thread. */
    fun prepareOverlays(file: File, o: MapOptions): Overlays {
        val own = FzkThemes.isFzk(file)
        val hasBusData = !own && BusData.exists(file)
        val stationList = if (!own && o.railColour != 0 && NationalRail.ready(file.parentFile)) NationalRail.stations(file.parentFile!!) else emptyList()
        val tunnels = if (o.tubeColour != 0) NationalRail.readTube(file.parentFile ?: file)?.map { Pair(it.lat, it.lon) } else null
        val ncnLimit = if (o.ncnColour != 0) RoadSource.bounds(file) else null
        return Overlays(o, stationList, hasBusData, o.busColour != 0 && BusData.exists(file), tunnels, ncnLimit)
    }

    /** Puts a map made by [prepare] on screen (main thread). */
    fun attach(p: Prepared): Boolean {
        val o = p.o; val map = p.map; val theme = p.theme; val cfg = p.cfg
        MapSupport.applyThreads()
        clearLayer()
        cache.purge()
        // Shown while tiles render, so it matches the theme instead of flashing white at night.
        val background = if (o.dark) 0xFF1E1E1E.toInt() else 0xFFF2EFE9.toInt()
        view.model.displayModel.backgroundColor = background
        surfaceBackground = background
        val l = if (cfg != null) {
            AndroidUtil.createTileRendererLayer(cache, view.model.mapViewPosition, map, theme, false, true, false, cfg)
        } else {
            AndroidUtil.createTileRendererLayer(cache, view.model.mapViewPosition, map, theme, false, true, false)
        }
        view.layerManager.layers.add(0, l)
        if (o.contours) {
            val c = ContourLayer(o.dark && o.theme == 0, density, o.contourColour, o.contourWidth).also { it.live = snapshots }
            view.layerManager.layers.add(1, c)
            contourLayer = c
        }
        addOverlays(p.file, p.overlays)
        lastOverlays = p.overlays
        raiseMarkers()
        store = map
        lastFile = p.file
        layer = l
        hills = cfg
        view.layerManager.redrawLayers()
        (surface as TileSurface).changed()
        return true
    }

    /** Puts the overlay layers on screen above the base map (main thread). */
    private fun addOverlays(file: File, ov: Overlays) {
        val o = ov.o; val showBus = ov.showBus; val hasBusData = ov.hasBusData; val stationList = ov.stationList
        tubeThickness = o.tubeWidth
        for ((kinds, colour, width) in listOf(Triple(FOOT_TRAIL_KINDS, o.footColour, o.footWidth), Triple(CYCLE_TRAIL_KINDS, o.cycleColour, o.cycleWidth), Triple(BRIDLE_TRAIL_KINDS, o.bridleColour, o.bridleWidth))) {
            if (colour == 0) continue
            val t = TrailLayer(file, kinds, colour, density, width) { surface.post { redraw() } }
            view.layerManager.layers.add(t)
            trailLayers.add(t)
        }
        if (o.railColour != 0) {
            val t = TrailLayer(file, emptySet(), o.railColour, density, o.railWidth, rail = true, onLoaded = { surface.post { redraw() } })
            view.layerManager.layers.add(t)
            trailLayers.add(t)
        }
        if (o.tubeColour != 0) {
            val t = TrailLayer(file, emptySet(), o.tubeColour, density, o.tubeWidth, rail = true, tubeOnly = true, tunnels = ov.tunnels, onLoaded = { surface.post { redraw() } })
            view.layerManager.layers.add(t)
            trailLayers.add(t)
        }
        // Bus stops and routes are read for the part of the map in view, so a country's bus data does not slow the map.
        if (showBus) {
            BusWindow.use(file) { surface.post { redraw() } }
            val b = BusLayer(o.busColour, density).also { it.live = snapshots }
            view.layerManager.layers.add(b)
            trailLayers.add(b)
        } else BusWindow.clear()
        if (o.ncnColour != 0) {
            val n = NcnLayer(NcnData.all(), o.ncnColour, density, o.ncnWidth, ov.ncnLimit).also { it.live = snapshots }
            view.layerManager.layers.add(n)
            trailLayers.add(n)
        }
        // Bus stops and stations in the built-in styles are drawn here, above every route line.
        if ((showBus && hasBusData) || stationList.isNotEmpty()) {
            val t = TransitLayer(showBus && hasBusData, stationList, density).also { it.live = snapshots }
            view.layerManager.layers.add(t)
            trailLayers.add(t)
        }
    }

    /** Replaces the overlay layers only, leaving the base map as it is (main thread); a change of travel mode needs no more than this. */
    fun setOverlays(ov: Overlays) {
        val file = store?.let { lastFile } ?: return
        clearOverlays()
        addOverlays(file, ov)
        lastOverlays = ov
        raiseMarkers()
        view.layerManager.redrawLayers()
        (surface as TileSurface).changed()
    }

    /** For the memory check: empties the tile cache. */
    fun purgeTiles() { cache.purge() }

    /** For the memory check: takes the overlay layers off. */
    fun removeOverlays() { clearOverlays(); view.layerManager.redrawLayers() }

    /** For the memory check: puts back the overlay layers last shown. */
    fun restoreOverlays() { lastOverlays?.let { setOverlays(it) } }

    private fun clearOverlays() {
        for (t in trailLayers) {
            view.layerManager.layers.remove(t)
            t.onDestroy()
        }
        trailLayers.clear()
    }

    private val routePolylines = HashMap<RouteLine, Polyline>()
    private val routeLinesLock = Any()

    private fun polylineOf(r: RouteLine): Polyline = synchronized(routeLinesLock) {
        routePolylines.getOrPut(r) {
            val paint = AndroidGraphicFactory.INSTANCE.createPaint().apply {
                color = (220 shl 24) or (r.colour and 0xFFFFFF)
                setStyle(Style.STROKE)
                strokeWidth = 4f * density * r.width
            }
            Polyline(paint, AndroidGraphicFactory.INSTANCE).also { line -> line.latLongs.addAll(r.points.map { LatLong(it.first, it.second) }) }
        }
    }

    /** Builds the lines for [routes] ahead of time (safe off the main thread) and drops those no longer wanted. */
    fun prepareRoutes(routes: List<RouteLine>) {
        val keep = routes.filter { it.points.size >= 2 }
        for (r in keep) polylineOf(r)
        synchronized(routeLinesLock) { routePolylines.keys.retainAll(keep.toSet()) }
    }

    /** Draws saved routes as lines above the map, each in its own colour and thickness and named along the line; an empty list clears them. */
    fun setRoutes(routes: List<RouteLine>) {
        val wanted = routes.filter { it.points.size >= 2 }
        val lines = wanted.map { polylineOf(it) }
        val layers = view.layerManager.layers
        routeLines.filter { it !in lines }.forEach { layers.remove(it) }
        routeLines.retainAll(lines.toSet())
        for (line in lines) if (line !in routeLines) { layers.add(line); routeLines.add(line) }
        routeLabels?.let { layers.remove(it) }
        routeLabels = null
        if (wanted.isNotEmpty()) {
            val labels = RouteLabelLayer(wanted, density).also { it.live = snapshots }
            layers.add(labels)
            routeLabels = labels
        }
        raiseMarkers()
        view.layerManager.redrawLayers()
        (surface as TileSurface).changed()
    }

    /** Draws the route being followed and its destination above the map, with [other] (the alternative route) as a dotted line in the same colour beneath; null clears them. */
    fun setDirections(route: tinkersnook.wisian.engine.RoutePlan?, destination: Pair<Double, Double>?, other: tinkersnook.wisian.engine.RoutePlan? = null) {
        directionLayers.forEach { view.layerManager.layers.remove(it) }
        directionLayers.clear()
        if (route != null && other != null && other.size >= 2) {
            val ghost = AndroidGraphicFactory.INSTANCE.createPaint().apply {
                color = (235 shl 24) or 0x4FC3F7
                setStyle(Style.STROKE)
                strokeWidth = 3.5f * density
                setStrokeCap(org.mapsforge.core.graphics.Cap.ROUND)
                setDashPathEffect(floatArrayOf(2f * density, 7f * density))
            }
            val dotted = Polyline(ghost, AndroidGraphicFactory.INSTANCE)
            dotted.latLongs.addAll(List(other.size) { LatLong(other.lat[it], other.lon[it]) })   // one copy: the list copies itself on every single add
            view.layerManager.layers.add(dotted)
            directionLayers.add(dotted)
        }
        if (route != null && route.size >= 2) {
            fun paintFor(style: Int) = AndroidGraphicFactory.INSTANCE.createPaint().apply {
                val dashed = style != 0
                color = (235 shl 24) or 0x4FC3F7
                setStyle(Style.STROKE)
                val w = if (style == 2) 2.6f * density * tubeThickness else 5f * density
                strokeWidth = w
                setStrokeCap(if (dashed) org.mapsforge.core.graphics.Cap.BUTT else org.mapsforge.core.graphics.Cap.ROUND)
                setStrokeJoin(org.mapsforge.core.graphics.Join.ROUND)
                if (style == 1) setDashPathEffect(floatArrayOf(12f * density, 9f * density))
                if (style == 2) setDashPathEffect(floatArrayOf(w, w))
            }
            // Walking is solid, the train or bus dashed and the Underground dotted, so each can be told apart.
            fun onTrain(i: Int) = route.names.getOrNull(i)?.let { if (it.startsWith("the train to") || it.startsWith("the bus ")) 1 else if (it.startsWith("Underground to")) 2 else 0 } ?: 0
            var from = 0
            while (from < route.size - 1) {
                val train = onTrain(from)
                var to = from + 1
                while (to < route.size - 1 && onTrain(to) == train) to++
                val line = Polyline(paintFor(train), AndroidGraphicFactory.INSTANCE)
                line.latLongs.addAll(List(to - from + 1) { LatLong(route.lat[from + it], route.lon[from + it]) })
                view.layerManager.layers.add(line)
                directionLayers.add(line)
                from = to
            }
        }
        if (destination != null) {
            val pin = PinLayer(destination.first, destination.second, density)
            view.layerManager.layers.add(pin)
            directionLayers.add(pin)
        }
        raiseMarkers()
        view.layerManager.redrawLayers()
        (surface as TileSurface).changed()
    }

    /** Keeps the journey's route above the layers (bus, railway, trails) added after it, and the markers above both. */
    private fun raiseMarkers() {
        for (l in directionLayers.toList()) { view.layerManager.layers.remove(l); view.layerManager.layers.add(l) }
        markerLayer?.let { view.layerManager.layers.remove(it); view.layerManager.layers.add(it) }
    }

    /** Draws the person's markers above everything else; [selected] gets a halo and [scale] grows the pins with the button size. */
    fun setMarkers(items: List<Marker>, selected: Long?, scale: Float = 1f) {
        markerLayer?.let { view.layerManager.layers.remove(it) }
        markerLayer = null
        if (items.isNotEmpty()) {
            val l = MarkerLayer(items, selected, density * scale).also { it.live = snapshots }
            view.layerManager.layers.add(l)
            markerLayer = l
        }
        view.layerManager.redrawLayers()
        (surface as TileSurface).changed()
    }

    /** Asks for a frame within the current one, so a pan step shows in the same frame as the views drawn over the map. */
    fun redrawNow() {
        (surface as TileSurface).kick(now = true)
    }

    /** Redraws after elevation data has loaded in the background. */
    fun redraw() {
        view.layerManager.redrawLayers()
        (surface as TileSurface).changed()
    }

    /**
     * Where the map opens when there is no position yet. A map that covers a whole country opens on a city in it
     * ([DefaultViews]), because the middle of its area can be open sea; any other map opens on its own start view.
     */
    fun startPosition(): Pair<Double, Double>? = store?.let { s ->
        val box = s.boundingBox()
        val big = box != null && (box.maxLatitude - box.minLatitude > 4.0 || box.maxLongitude - box.minLongitude > 4.0)
        (if (big) DefaultViews.within(box.minLatitude, box.minLongitude, box.maxLatitude, box.maxLongitude) else null)
            ?: (s.startPosition() ?: box?.centerPoint)?.let { Pair(it.latitude, it.longitude) }
    }

    /** Pixels in one map tile; the world is this wide times two to the power of the zoom. */
    val tileSizePx: Int get() = tileSize

    /** The area the open map file covers, or null if no map is open. */
    fun bounds(): Area? = store?.boundingBox()?.let { Area(it.minLatitude, it.minLongitude, it.maxLatitude, it.maxLongitude) }

    /** True when the point lies inside the area this map file covers. */
    fun covers(lat: Double, lon: Double): Boolean = store?.boundingBox()?.contains(lat, lon) ?: false

    /** Centres on [lat], [lon] with [metresPerPixel] at that latitude. */
    fun setView(lat: Double, lon: Double, metresPerPixel: Double) {
        if (metresPerPixel <= 0.0) return
        val mapSize = cos(Math.toRadians(lat)) * EQUATOR_M / metresPerPixel
        // Below zoom 8 the map file's coarse levels are huge blocks that can run the app out of memory, so never draw there.
        val zoom = (ln(mapSize / tileSize) / ln(2.0)).coerceIn(MIN_DRAW_ZOOM, 20.0)
        NavRuntime.mapZoomLevel = zoom
        val mvp = view.model.mapViewPosition
        mvp.center = LatLong(lat, lon)
        mvp.setZoom(zoom, false)
    }

    private fun clearLayer() {
        layer?.let {
            view.layerManager.layers.remove(it)
            it.onDestroy()
        }
        contourLayer?.let { view.layerManager.layers.remove(it) }
        contourLayer = null
        clearOverlays()
        hills?.interruptAndDestroy()
        hills = null
        store?.close()
        layer = null
        store = null
    }

    /** Releases the map. [clearCache] also drops the shared symbol cache; leave it off when another map stays on screen. */
    fun destroy(clearCache: Boolean = true) {
        cache.removeObserver(tileObserver)
        (surface as TileSurface).release()
        clearLayer()
        view.destroyAll()
        if (clearCache) AndroidGraphicFactory.clearResourceMemoryCache()
    }

    private companion object {
        const val EQUATOR_M = 40075016.686
        const val MIN_DRAW_ZOOM = 8.0
        const val REPAINT_GAP_MS = 120L
        /** The most pixels the overlay bitmap is painted with; a larger one (tilted and turned) is painted at a lower resolution. */
        const val MAX_OVERLAY_PX = 6_000_000L
        /** Vertical stretch of upright symbols in a tilted view, undoing the tilt's foreshortening: 1 / cos(55 degrees). */
        const val LEAN_3D = 1.743f
    }
}
