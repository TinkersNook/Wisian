package tinkersnook.wisian

import android.graphics.Color
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withTranslation
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sinh
import tinkersnook.wisian.engine.RoadKind
import org.mapsforge.core.graphics.Canvas
import org.mapsforge.core.graphics.Cap
import org.mapsforge.core.graphics.FontFamily
import org.mapsforge.core.graphics.FontStyle
import org.mapsforge.core.graphics.Join
import org.mapsforge.core.graphics.Paint
import org.mapsforge.core.graphics.Style
import org.mapsforge.core.model.BoundingBox
import org.mapsforge.core.model.Point
import org.mapsforge.core.model.Rotation
import org.mapsforge.core.model.Tile
import org.mapsforge.core.util.MercatorProjection
import org.mapsforge.map.android.graphics.AndroidGraphicFactory
import org.mapsforge.map.layer.Layer
import org.mapsforge.map.reader.MapFile
import java.io.File
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * The map area a layer has built its drawing for. The drawing is kept in pixels relative to [anchor], so while the view
 * only pans (or zooms within a level) it is drawn again shifted, not rebuilt.
 */
private class Cover {
    var box: BoundingBox? = null
        private set
    private var zoom: Byte = -1
    private var stamp = 0L
    var anchor = Point(0.0, 0.0)
        private set

    /** True if the drawing built for [stamp] at [zoomLevel] covers all of [view]. */
    fun holds(zoomLevel: Byte, view: BoundingBox, stamp: Long): Boolean {
        val b = box ?: return false
        return zoomLevel == zoom && stamp == this.stamp && view.minLatitude >= b.minLatitude && view.maxLatitude <= b.maxLatitude &&
            view.minLongitude >= b.minLongitude && view.maxLongitude <= b.maxLongitude
    }

    /** [view] widened by [margin] of its size on every side, so a pan does not need a rebuild at once. */
    fun grow(view: BoundingBox, margin: Double): BoundingBox {
        val dLat = (view.maxLatitude - view.minLatitude) * margin
        val dLon = (view.maxLongitude - view.minLongitude) * margin
        return BoundingBox(
            max(view.minLatitude - dLat, -85.0), max(view.minLongitude - dLon, -180.0),
            min(view.maxLatitude + dLat, 85.0), min(view.maxLongitude + dLon, 180.0),
        )
    }

    fun set(zoomLevel: Byte, built: BoundingBox, topLeft: Point, stamp: Long) {
        box = built; zoom = zoomLevel; anchor = topLeft; this.stamp = stamp
    }

    fun dx(topLeft: Point) = (anchor.x - topLeft.x).toFloat()
    fun dy(topLeft: Point) = (anchor.y - topLeft.y).toFloat()
}

/**
 * The map view as the surface draws it, for placing symbols: [zoom] is the integer zoom level, [sf] the exact scale factor,
 * ([cx], [cy]) the view centre in world pixels at that scale and [w] x [h] the surface size in pixels.
 */
class Projection(val zoom: Byte, private val sf: Double, private val tileSize: Int, private val cx: Double, private val cy: Double, val w: Float, val h: Float) {
    /** Surface x of the world pixel [px] given at integer zoom [at]. */
    fun x(px: Double, at: Byte) = (w / 2 + px * sf / (1L shl at.toInt()) - cx).toFloat()
    fun y(py: Double, at: Byte) = (h / 2 + py * sf / (1L shl at.toInt()) - cy).toFloat()
    fun lonX(lon: Double) = (w / 2 + worldX(lon, tileSize * sf) - cx).toFloat()
    fun latY(lat: Double) = (h / 2 + worldY(lat, tileSize * sf) - cy).toFloat()

    /** The zoom including the part between whole levels. */
    val zoomF: Float get() = (ln(sf) / ln(2.0)).toFloat()

    /** The longitude at surface x. */
    fun lonAt(x: Float): Double = (cx + x - w / 2) / (tileSize * sf) * 360.0 - 180.0

    /** The latitude at surface y. */
    fun latAt(y: Float): Double {
        val n = PI * (1.0 - 2.0 * (cy + y - h / 2) / (tileSize * sf))
        return Math.toDegrees(atan(sinh(n)))
    }

    /** True if a symbol reaching [r] pixels around ([x], [y]) can be on the surface. */
    fun near(x: Float, y: Float, r: Float) = x > -r && y > -r && x < w + r && y < h + r

    companion object {
        fun worldX(lon: Double, size: Double) = (lon + 180.0) / 360.0 * size
        fun worldY(lat: Double, size: Double): Double {
            val sin = sin(Math.toRadians(lat.coerceIn(-85.05, 85.05)))
            return (0.5 - ln((1 + sin) / (1 - sin)) / (4 * PI)) * size
        }
    }
}

/**
 * A layer whose symbols (names, badges, markers) stay upright and the same size when the map turns or zooms. The main
 * map draws them itself every frame over the shifted overlay bitmap, so [live] is set and [Layer.draw] leaves them out;
 * the small preview maps leave [live] off and get them from [Layer.draw].
 */
interface UprightLayer {
    var live: Boolean

    /** Draws the symbols on [c] at their places in [p]. [turn] is the degrees the map is turned on screen, [lean] stretches symbols vertically to offset a tilted view. */
    fun drawUpright(c: android.graphics.Canvas, p: Projection, turn: Float, lean: Float)
}

/**
 * Contour lines drawn from the on-device elevation tiles. The spacing follows the zoom (10, 20 or 50 m), the lines
 * are joined up and smoothed, every fifth line is heavier and carries its height. Nothing is drawn below zoom 11 or
 * where no tile is present.
 */
class ContourLayer(private val dark: Boolean, private val density: Float, colour: Int = 0, width: Float = 1f) : Layer(), UprightLayer {
    private val factory = AndroidGraphicFactory.INSTANCE
    private fun stroke(colour: Int, width: Float): Paint = factory.createPaint().apply {
        color = colour
        setStyle(Style.STROKE)
        strokeWidth = width
        setStrokeCap(Cap.ROUND)
        setStrokeJoin(Join.ROUND)
    }

    private val base = if (colour != 0) (170 shl 24) or (colour and 0xFFFFFF) else if (dark) Color.argb(150, 214, 170, 120) else Color.argb(170, 150, 90, 40)
    private val minor = stroke(base, 0.8f * density * width)
    private val major = stroke(base, 1.8f * density * width)
    private val textColour = if (colour != 0) (0xFF shl 24) or (colour and 0xFFFFFF) else if (dark) Color.rgb(232, 201, 160) else Color.rgb(122, 74, 30)
    private val halo = factory.createPaint().apply {
        color = if (dark) Color.argb(210, 30, 30, 30) else Color.argb(210, 242, 239, 233)
        setStyle(Style.STROKE)
        strokeWidth = 3f * density
        setTextSize(10.5f * density)
        setTypeface(FontFamily.DEFAULT, FontStyle.BOLD)
    }
    private val text = factory.createPaint().apply {
        color = textColour
        setStyle(Style.FILL)
        setTextSize(10.5f * density)
        setTypeface(FontFamily.DEFAULT, FontStyle.BOLD)
    }

    /** Contour segments of one elevation tile: level, then (row, column) of both ends in grid units. */
    private class Segs {
        var n = 0
        var level = IntArray(256)
        var c = FloatArray(1024)
        fun add(lv: Int, i1: Float, j1: Float, i2: Float, j2: Float) {
            if (n == level.size) { level = level.copyOf(n * 2); c = c.copyOf(n * 8) }
            level[n] = lv
            c[4 * n] = i1; c[4 * n + 1] = j1; c[4 * n + 2] = i2; c[4 * n + 3] = j2
            n++
        }
    }

    private data class Key(val level: Int, val i: Int, val j: Int)
    private class Label(val x: Float, val y: Float, val dx: Float, val dy: Float, val d: Float, val text: String)

    /** The labels of one build, in pixels relative to [anchor] (a point at integer zoom [zoom]). */
    private class LabelSet(val items: List<Label>, val anchor: Point, val zoom: Byte)

    private val cover = Cover()
    private var minorPath = android.graphics.Path()
    private var majorPath = android.graphics.Path()
    @Volatile private var labels = LabelSet(emptyList(), Point(0.0, 0.0), 0)
    @Volatile override var live = false
    private val minorPaint by lazy { AndroidGraphicFactory.getPaint(minor) }
    private val majorPaint by lazy { AndroidGraphicFactory.getPaint(major) }

    /** Identifies the elevation tiles over [box] and the unit, so the lines are rebuilt when either changes. */
    private fun stampOf(box: BoundingBox): Long {
        var h = if (NavRuntime.imperial) 1L else 0L
        for (lat in floor(box.minLatitude).toInt()..floor(box.maxLatitude).toInt()) {
            for (lon in floor(box.minLongitude).toInt()..floor(box.maxLongitude).toInt()) {
                h = h * 31 + System.identityHashCode(Dem.grid(lat, lon))
            }
        }
        return h
    }

    override fun draw(box: BoundingBox, zoomLevel: Byte, canvas: Canvas, topLeft: Point, rotation: Rotation) {
        if (zoomLevel < 11) return
        val held = cover.box?.let { cover.holds(zoomLevel, box, stampOf(it)) } == true
        if (!held) {
            val built = cover.grow(box, 0.3)
            build(built, zoomLevel, topLeft)
            cover.set(zoomLevel, built, topLeft, stampOf(built))
        }
        val dx = cover.dx(topLeft); val dy = cover.dy(topLeft)
        val c = AndroidGraphicFactory.getCanvas(canvas)
        c.withTranslation(dx, dy) {
            c.drawPath(minorPath, minorPaint)
            c.drawPath(majorPath, majorPaint)
        }
        if (live) return
        val ox = dx.toInt(); val oy = dy.toInt()
        for (l in labels.items) {
            val half = text.getTextWidth(l.text) / 2f
            val x1 = (l.x - l.dx * half).toInt() + ox; val y1 = (l.y - l.dy * half).toInt() + oy
            val x2 = (l.x + l.dx * half).toInt() + ox; val y2 = (l.y + l.dy * half).toInt() + oy
            canvas.drawTextRotated(l.text, x1, y1, x2, y2, halo)
            canvas.drawTextRotated(l.text, x1, y1, x2, y2, text)
        }
    }

    /** Builds the lines and labels for [box] in pixels relative to [topLeft]. */
    private fun build(box: BoundingBox, zoomLevel: Byte, topLeft: Point) {
        val mapSize = MercatorProjection.getMapSize(zoomLevel, displayModel.tileSize)
        val intervalM = if (zoomLevel >= 15) 10 else if (zoomLevel >= 13) 20 else 50
        val indexEvery = intervalM * 5
        val minorPath = android.graphics.Path()
        val majorPath = android.graphics.Path()
        val cell = 300f * density                     // one label at most per cell of the map, per height
        val labels = HashMap<Triple<Int, Long, Long>, Label>()
        val feet = NavRuntime.imperial
        for (lat in floor(box.minLatitude).toInt()..floor(box.maxLatitude).toInt()) {
            for (lon in floor(box.minLongitude).toInt()..floor(box.maxLongitude).toInt()) {
                val g = Dem.grid(lat, lon) ?: continue
                val steps = (g.n - 1).toDouble()
                val stride = Contours.strideFor(mapSize / 360.0 / steps)
                val i0 = floor((lat + 1 - min(box.maxLatitude, lat + 1.0)) * steps).toInt() - stride
                val i1 = ceil((lat + 1 - max(box.minLatitude, lat.toDouble())) * steps).toInt()
                val j0 = floor((max(box.minLongitude, lon.toDouble()) - lon) * steps).toInt() - stride
                val j1 = ceil((min(box.maxLongitude, lon + 1.0) - lon) * steps).toInt()
                val a0 = max(0, i0 / stride * stride)
                val b0 = max(0, j0 / stride * stride)
                val segs = Segs()
                Contours.run(g, a0, i1, b0, j1, stride, intervalM) { level, ri1, cj1, ri2, cj2 -> segs.add(level, ri1, cj1, ri2, cj2) }
                chain(segs) { level, gi, gj, count, closed ->
                    val xs = FloatArray(count) { px(lon + gj[it] / steps, mapSize, topLeft) }
                    val ys = FloatArray(count) { py(lat + 1 - gi[it] / steps, mapSize, topLeft) }
                    val line = smooth(xs, ys, closed)
                    val isIndex = level % indexEvery == 0
                    val path = if (isIndex) majorPath else minorPath
                    path.moveTo(line.first[0], line.second[0])
                    for (k in 1 until line.first.size) path.lineTo(line.first[k], line.second[k])
                    if (isIndex) collectLabels(level, line.first, line.second, closed, topLeft, cell, feet, labels)
                }
            }
        }
        this.minorPath = minorPath
        this.majorPath = majorPath
        this.labels = LabelSet(labels.values.toList(), topLeft, zoomLevel)
    }

    private val liveText by lazy { android.graphics.Paint(AndroidGraphicFactory.getPaint(text)).apply { textAlign = android.graphics.Paint.Align.CENTER } }
    private val liveHalo by lazy { android.graphics.Paint(AndroidGraphicFactory.getPaint(halo)).apply { textAlign = android.graphics.Paint.Align.CENTER } }

    /** Height labels, each along its line but turned to read left to right on the screen. */
    override fun drawUpright(c: android.graphics.Canvas, p: Projection, turn: Float, lean: Float) {
        val set = labels
        if (set.items.isEmpty() || p.zoom < 11) return
        val reach = 40f * density
        val baseline = -(liveText.ascent() + liveText.descent()) / 2f
        for (l in set.items) {
            val x = p.x(set.anchor.x + l.x, set.zoom); val y = p.y(set.anchor.y + l.y, set.zoom)
            if (!p.near(x, y, reach)) continue
            var along = Math.toDegrees(atan2(l.dy.toDouble(), l.dx.toDouble())).toFloat() + turn
            along = ((along + 540f) % 360f) - 180f
            if (along > 90f) along -= 180f else if (along < -90f) along += 180f
            c.withTranslation(x, y) {
                c.rotate(-turn)
                c.scale(1f, lean)
                c.rotate(along)
                c.drawText(l.text, 0f, baseline, liveHalo)
                c.drawText(l.text, 0f, baseline, liveText)
            }
        }
    }

    /** Joins the segments that share an end into lines, and calls [out] with each line's points in grid units. */
    private fun chain(s: Segs, out: (Int, FloatArray, FloatArray, Int, Boolean) -> Unit) {
        val at = HashMap<Key, ArrayList<Int>>()
        fun key(seg: Int, end: Int) = Key(s.level[seg], java.lang.Float.floatToRawIntBits(s.c[4 * seg + 2 * end]), java.lang.Float.floatToRawIntBits(s.c[4 * seg + 2 * end + 1]))
        for (k in 0 until s.n) { for (e in 0..1) at.getOrPut(key(k, e)) { ArrayList(2) }.add(k) }
        val used = BooleanArray(s.n)
        val gi = ArrayList<Float>()
        val gj = ArrayList<Float>()
        for (start in 0 until s.n) {
            if (used[start]) continue
            used[start] = true
            val fi = ArrayList<Float>(); val fj = ArrayList<Float>()
            fi.add(s.c[4 * start]); fj.add(s.c[4 * start + 1]); fi.add(s.c[4 * start + 2]); fj.add(s.c[4 * start + 3])
            fun extend(li: ArrayList<Float>, lj: ArrayList<Float>) {
                while (true) {
                    val k = Key(s.level[start], java.lang.Float.floatToRawIntBits(li.last()), java.lang.Float.floatToRawIntBits(lj.last()))
                    val next = at[k]?.firstOrNull { !used[it] } ?: break
                    used[next] = true
                    val end = if (key(next, 0) == k) 1 else 0
                    li.add(s.c[4 * next + 2 * end]); lj.add(s.c[4 * next + 2 * end + 1])
                }
            }
            extend(fi, fj)
            val closed = fi.size > 3 && fi.first() == fi.last() && fj.first() == fj.last()
            gi.clear(); gj.clear()
            if (!closed) {
                // Carry on backwards from the first point, then put that part in front.
                val bi = arrayListOf(fi[0]); val bj = arrayListOf(fj[0])
                extend(bi, bj)
                for (k in bi.size - 1 downTo 1) { gi.add(bi[k]); gj.add(bj[k]) }
            }
            gi.addAll(fi); gj.addAll(fj)
            if (gi.size >= 2) out(s.level[start], gi.toFloatArray(), gj.toFloatArray(), gi.size, closed)
        }
    }

    /** Two rounds of corner cutting, which rounds off the steps of the elevation grid. */
    private fun smooth(xs: FloatArray, ys: FloatArray, closed: Boolean): Pair<FloatArray, FloatArray> {
        var x = xs; var y = ys
        repeat(2) {
            val n = x.size
            if (n < 3) return Pair(x, y)
            val nx = ArrayList<Float>(n * 2); val ny = ArrayList<Float>(n * 2)
            val last = if (closed) n - 1 else n - 1          // a closed line repeats its first point at the end
            if (!closed) { nx.add(x[0]); ny.add(y[0]) }
            for (k in 0 until last) {
                val b = k + 1
                nx.add(0.75f * x[k] + 0.25f * x[b]); ny.add(0.75f * y[k] + 0.25f * y[b])
                nx.add(0.25f * x[k] + 0.75f * x[b]); ny.add(0.25f * y[k] + 0.75f * y[b])
            }
            if (!closed) { nx.add(x[n - 1]); ny.add(y[n - 1]) } else { nx.add(nx[0]); ny.add(ny[0]) }
            x = nx.toFloatArray(); y = ny.toFloatArray()
        }
        return Pair(x, y)
    }

    /** Keeps, for each map cell, the point of the line nearest the cell's middle as the place for its height label. */
    private fun collectLabels(level: Int, x: FloatArray, y: FloatArray, closed: Boolean, tl: Point, cell: Float, feet: Boolean, into: HashMap<Triple<Int, Long, Long>, Label>) {
        val n = x.size
        if (n < 8) return
        val label = (if (feet) (level * 3.28084f).roundToInt() else level).toString()
        val width = text.getTextWidth(label).toFloat()
        val cum = FloatArray(n)
        for (k in 1 until n) cum[k] = cum[k - 1] + hypot(x[k] - x[k - 1], y[k] - y[k - 1])
        val total = cum[n - 1]
        if (total < width * 2.5f) return
        for (k in 3 until n - 3 step 2) {
            if (!closed && (cum[k] < width || total - cum[k] < width)) continue
            val ax = (x[k] + tl.x).toFloat(); val ay = (y[k] + tl.y).toFloat()
            val cx = floor(ax / cell).toLong(); val cy = floor(ay / cell).toLong()
            val d = hypot(ax - (cx + 0.5f) * cell, ay - (cy + 0.5f) * cell)
            val key = Triple(level, cx, cy)
            val old = into[key]
            if (old != null && old.d <= d) continue
            var dx = x[k + 3] - x[k - 3]; var dy = y[k + 3] - y[k - 3]
            val len = hypot(dx, dy)
            if (len < 1f) continue
            dx /= len; dy /= len
            if (dx < 0) { dx = -dx; dy = -dy }       // text reads left to right
            into[key] = Label(x[k], y[k], dx, dy, d, label)
        }
    }

    private fun px(lon: Double, mapSize: Long, tl: Point) = (MercatorProjection.longitudeToPixelX(lon, mapSize) - tl.x).toFloat()
    private fun py(lat: Double, mapSize: Long, tl: Point) = (MercatorProjection.latitudeToPixelY(lat, mapSize) - tl.y).toFloat()
}

/** A destination pin: a red dot with a white ring at a point, the same size on screen at every zoom. */
class PinLayer(private val lat: Double, private val lon: Double, private val density: Float) : Layer() {
    private val factory = AndroidGraphicFactory.INSTANCE
    private val fill: Paint = factory.createPaint().apply { color = Color.rgb(229, 57, 53); setStyle(Style.FILL) }
    private val ring: Paint = factory.createPaint().apply { color = Color.WHITE; setStyle(Style.STROKE); strokeWidth = 3f * density }

    override fun draw(box: BoundingBox, zoomLevel: Byte, canvas: Canvas, topLeft: Point, rotation: Rotation) {
        val mapSize = MercatorProjection.getMapSize(zoomLevel, displayModel.tileSize)
        val x = (MercatorProjection.longitudeToPixelX(lon, mapSize) - topLeft.x).toInt()
        val y = (MercatorProjection.latitudeToPixelY(lat, mapSize) - topLeft.y).toInt()
        canvas.drawCircle(x, y, (11f * density).toInt(), fill)
        canvas.drawCircle(x, y, (11f * density).toInt(), ring)
    }
}

/** The `railway` values drawn as railway lines: running lines, not stations, platforms, or disused and abandoned track. */
val RAIL_VALUES = setOf("rail", "light_rail", "subway", "tram", "narrow_gauge", "funicular", "monorail", "preserved")

/** The kinds of way drawn as footpaths, as cycle paths and as bridleways. */
val FOOT_TRAIL_KINDS = setOf(RoadKind.FOOTWAY, RoadKind.PATH, RoadKind.BRIDLEWAY, RoadKind.STEPS)
val BRIDLE_TRAIL_KINDS = setOf(RoadKind.BRIDLEWAY)
val CYCLE_TRAIL_KINDS = setOf(RoadKind.CYCLEWAY, RoadKind.TRACK)
private val CYCLE_ROUTE_KEYS = setOf("ncn", "rcn", "lcn", "icn")

/**
 * Footpaths or cycle paths of the offline map, drawn in one chosen colour above the map. The ways are read from the
 * map file tile by tile in the background and kept for a while; a tile shows once it has loaded. Nothing is drawn
 * below zoom 14, where there would be too many.
 */
class TrailLayer(
    file: File,
    private val kinds: Set<RoadKind>,
    colour: Int,
    density: Float,
    widthFactor: Float,
    /** Draws railway lines (the ways tagged `railway`) instead of the road [kinds]. */
    private val rail: Boolean = false,
    /** With [rail]: only the Underground (`railway=subway`); without it the railway layer leaves the Underground out. */
    private val tubeOnly: Boolean = false,
    /** With [tubeOnly]: the Underground tunnels from the national tunnel file (`lat` and `lon` per line), used instead of the map's own ways when given. */
    tunnels: List<Pair<DoubleArray, DoubleArray>>? = null,
    private val onLoaded: () -> Unit,
) : Layer() {
    private class Line(val lat: DoubleArray, val lon: DoubleArray)
    private val fixed: List<Line>? = tunnels?.map { Line(it.first, it.second) }

    // Railway is sparse, so it is read in larger tiles and drawn from further out than footpaths and cycle paths.
    private val readZoom: Byte = if (rail) 14 else 15
    private val minZoom: Byte = if (tubeOnly) 12 else if (rail) 13 else 14
    private val maxVisible = if (tubeOnly) 260 else if (rail) 100 else 36
    private val maxBuild = if (rail) 220L else 100L
    private val maxTiles = if (rail) 400 else 160

    private val factory = AndroidGraphicFactory.INSTANCE
    private val paint: Paint = factory.createPaint().apply {
        color = colour
        setStyle(Style.STROKE)
        strokeWidth = 2.6f * density * widthFactor
        // Cycle paths are square dots (as much line as gap, the width of the line); other trails are solid.
        if (!rail && kinds === CYCLE_TRAIL_KINDS) {
            setStrokeCap(Cap.BUTT)
            setDashPathEffect(floatArrayOf(2.6f * density * widthFactor, 2.6f * density * widthFactor))
        } else setStrokeCap(Cap.ROUND)
        setStrokeJoin(Join.ROUND)
    }
    /** Opened on the worker thread, so adding the layer never waits on the map file; null until then, and when it cannot be read. */
    @Volatile private var map: MapFile? = null
    private val tiles = object : LinkedHashMap<Long, List<Line>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, List<Line>>?) = size > maxTiles
    }
    private val asked = HashSet<Long>()
    private val worker = java.util.concurrent.Executors.newSingleThreadExecutor(MapSupport.backgroundThreads("map-trails"))
    @Volatile private var closed = false

    init {
        worker.execute {
            val m = runCatching { MapFile(file) }.getOrNull()
            if (closed) { runCatching { m?.close() }; return@execute }
            map = m
            if (m != null) onLoaded()
        }
    }
    /** Counts finished tile reads, so the cached drawing is rebuilt when new ways arrive. */
    @Volatile private var loads = 0L
    private val cover = Cover()
    private var path = android.graphics.Path()
    private val androidPaint by lazy { AndroidGraphicFactory.getPaint(paint) }

    private fun tileCount(b: BoundingBox): Long {
        val maxTile = Tile.getMaxTileNumber(readZoom)
        val x0 = MercatorProjection.longitudeToTileX(b.minLongitude, readZoom).coerceIn(0, maxTile)
        val x1 = MercatorProjection.longitudeToTileX(b.maxLongitude, readZoom).coerceIn(0, maxTile)
        val y0 = MercatorProjection.latitudeToTileY(b.maxLatitude, readZoom).coerceIn(0, maxTile)
        val y1 = MercatorProjection.latitudeToTileY(b.minLatitude, readZoom).coerceIn(0, maxTile)
        return (x1 - x0 + 1).toLong() * (y1 - y0 + 1)
    }

    override fun draw(box: BoundingBox, zoomLevel: Byte, canvas: Canvas, topLeft: Point, rotation: Rotation) {
        if (map == null || zoomLevel < minZoom || tileCount(box) > maxVisible) return   // nothing until the file is open
        if (!cover.holds(zoomLevel, box, loads)) {
            val wide = cover.grow(box, 0.15)
            val built = if (tileCount(wide) <= maxBuild) wide else box
            val seen = loads
            build(built, zoomLevel, topLeft)
            cover.set(zoomLevel, built, topLeft, seen)
        }
        val c = AndroidGraphicFactory.getCanvas(canvas)
        c.withTranslation(cover.dx(topLeft), cover.dy(topLeft)) {
            c.drawPath(path, androidPaint)
        }
    }

    /** Builds the path of the ways over [box] in pixels relative to [topLeft]; tiles not yet read are requested. */
    private fun build(box: BoundingBox, zoomLevel: Byte, topLeft: Point) {
        val maxTile = Tile.getMaxTileNumber(readZoom)
        val x0 = MercatorProjection.longitudeToTileX(box.minLongitude, readZoom).coerceIn(0, maxTile)
        val x1 = MercatorProjection.longitudeToTileX(box.maxLongitude, readZoom).coerceIn(0, maxTile)
        val y0 = MercatorProjection.latitudeToTileY(box.maxLatitude, readZoom).coerceIn(0, maxTile)
        val y1 = MercatorProjection.latitudeToTileY(box.minLatitude, readZoom).coerceIn(0, maxTile)
        val mapSize = MercatorProjection.getMapSize(zoomLevel, displayModel.tileSize)
        val path = android.graphics.Path()
        for (x in x0..x1) {
            for (y in y0..y1) {
                val key = (x.toLong() shl 32) or y.toLong()
                val lines = synchronized(tiles) { tiles[key] }
                if (lines == null) {
                    request(x, y, key)
                    continue
                }
                for (line in lines) {
                    for (i in line.lat.indices) {
                        val px = (MercatorProjection.longitudeToPixelX(line.lon[i], mapSize) - topLeft.x).toFloat()
                        val py = (MercatorProjection.latitudeToPixelY(line.lat[i], mapSize) - topLeft.y).toFloat()
                        if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
                    }
                }
            }
        }
        this.path = path
    }

    private fun request(x: Int, y: Int, key: Long) {
        synchronized(asked) { if (!asked.add(key) || closed) return }
        worker.execute {
            val lines = read(x, y)
            if (closed) return@execute
            synchronized(tiles) { tiles[key] = lines }
            synchronized(asked) { asked.remove(key) }
            loads++
            onLoaded()
        }
    }

    private fun read(x: Int, y: Int): List<Line> = runCatching {
        val m = map ?: return emptyList()
        val tile = Tile(x, y, readZoom, TILE_SIZE)
        if (fixed != null) {
            val bb = tile.boundingBox
            return fixed.filter { l ->
                var a = 90.0; var b = -90.0; var c = 180.0; var d = -180.0
                for (i in l.lat.indices) { if (l.lat[i] < a) a = l.lat[i]; if (l.lat[i] > b) b = l.lat[i]; if (l.lon[i] < c) c = l.lon[i]; if (l.lon[i] > d) d = l.lon[i] }
                b >= bb.minLatitude && a <= bb.maxLatitude && d >= bb.minLongitude && c <= bb.maxLongitude
            }
        }
        if (!m.supportsTile(tile)) return emptyList()
        val out = ArrayList<Line>()
        for (way in m.readMapData(tile)?.ways ?: emptyList()) {
            if (rail) {
                val railway = way.tags.firstOrNull { it.key == "railway" }?.value ?: continue
                if (railway !in RAIL_VALUES || (railway == "subway") != tubeOnly) continue
                val track = way.latLongs.firstOrNull() ?: continue
                if (track.size >= 2) out.add(Line(DoubleArray(track.size) { track[it].latitude }, DoubleArray(track.size) { track[it].longitude }))
                continue
            }
            val highway = way.tags.firstOrNull { it.key == "highway" }?.value ?: continue
            val kind = RoadKind.fromHighway(highway) ?: continue
            // Cycle paths also take ways the map marks as part of a numbered cycle route or as designated for bicycles,
            // when the map carries those tags (standard Mapsforge maps do not).
            val cycleMarked = kinds === CYCLE_TRAIL_KINDS && way.tags.any {
                (it.key in CYCLE_ROUTE_KEYS && it.value != "no") || (it.key == "bicycle" && it.value == "designated") ||
                    (it.key == "route" && it.value == "bicycle")
            }
            if (kind !in kinds && !cycleMarked) continue
            val ring = way.latLongs.firstOrNull() ?: continue
            if (ring.size < 2) continue
            out.add(Line(DoubleArray(ring.size) { ring[it].latitude }, DoubleArray(ring.size) { ring[it].longitude }))
        }
        out
    }.getOrDefault(emptyList())

    override fun onDestroy() {
        closed = true
        worker.shutdownNow()
        runCatching { map?.close() }
        super.onDestroy()
    }

    private companion object {
        const val TILE_SIZE = 256
    }
}

/** The size of a bus stop or station symbol in dp at a map zoom: 15 at zoom 14, growing to 28 at zoom 18 and above. Taps use it too. */
fun transitSymbolDp(zoom: Float): Float = (15f + (zoom - 14f) / 4f * (28f - 15f)).coerceIn(15f, 28f)

/**
 * Bus stops and railway stations drawn with the map style's own symbols above every route line (the style's own copies of
 * these symbols are removed so none is drawn twice). The places come from the bus data and the national station list, which
 * are already in memory, so nothing is read while the map moves. Upright, from zoom 14, growing with the zoom (see transitSymbolDp).
 * Bus stops at zoom 14 are thinned so that none overlaps another; railway stations carry their name from zoom 14.
 */
class TransitLayer(private val withBus: Boolean, stations: List<Station>, private val density: Float) : Layer(), UprightLayer {
    @Volatile override var live = false

    // The bus stops come from the window round the view (BusWindow) and are sorted again when a new window arrives.
    private var busLat = DoubleArray(0)
    private var busLon = DoubleArray(0)
    private var busFrom: BusWindow.View? = null
    private val stnLat: DoubleArray
    private val stnLon: DoubleArray
    private val stnName: Array<String>

    init {
        val t = stations.sortedBy { it.lat }
        stnLat = DoubleArray(t.size) { t[it].lat }; stnLon = DoubleArray(t.size) { t[it].lon }; stnName = Array(t.size) { t[it].name }
    }

    private val size = (MAX_DP * density).toInt()   // the bitmaps are made at the largest size and drawn smaller
    private val bitmaps = arrayOfNulls<android.graphics.Bitmap>(2)
    private val tried = BooleanArray(2)
    private val textFill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 13f * density; isFakeBoldText = true }
    private val textEdge = android.graphics.Paint(textFill).apply { style = android.graphics.Paint.Style.STROKE; strokeWidth = 4f * density; color = 0xDD000000.toInt() }
    private val picture = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG)
    private val plain = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val taken = HashSet<Long>()

    /** The style's own symbol for [kind] (0 bus stop, 1 station) as a bitmap; null when it cannot be read or comes out empty. */
    private fun symbol(kind: Int): android.graphics.Bitmap? {
        if (tried[kind]) return bitmaps[kind]
        tried[kind] = true
        try {
            MapStore.appContext().assets.open(SYMBOLS[kind]).use { input ->
                val svg = com.caverock.androidsvg.SVG.getFromInputStream(input)
                // The picture is scaled to fill the bitmap: the file's own view box, or else its stated size (580), is shown whole.
                // (Left at its stated size the file draws 580 pixels wide and only its empty corner lands on the bitmap.)
                val w = svg.documentWidth.takeIf { it > 0f } ?: 580f
                val h = svg.documentHeight.takeIf { it > 0f } ?: 580f
                if (svg.documentViewBox == null) svg.setDocumentViewBox(0f, 0f, w, h)
                svg.setDocumentWidth("100%")
                svg.setDocumentHeight("100%")
                val bmp = createBitmap(size, size)
                svg.renderToCanvas(android.graphics.Canvas(bmp), android.graphics.RectF(0f, 0f, size.toFloat(), size.toFloat()))
                val px = IntArray(size * size)
                bmp.getPixels(px, 0, size, 0, 0, size, size)
                if (px.any { it ushr 24 != 0 }) bitmaps[kind] = bmp   // an empty picture is not used
            }
        } catch (_: Throwable) { }
        return bitmaps[kind]
    }

    override fun draw(box: BoundingBox, zoomLevel: Byte, canvas: Canvas, topLeft: Point, rotation: Rotation) {}

    /** The first index of [lat] (sorted ascending) that is not below [v]. */
    private fun from(lat: DoubleArray, v: Double): Int {
        var lo = 0; var hi = lat.size
        while (lo < hi) { val m = (lo + hi) ushr 1; if (lat[m] < v) lo = m + 1 else hi = m }
        return lo
    }

    private val dst = android.graphics.RectF()

    /** Draws the symbol for [kind] centred on ([x], [y]), [side] pixels across. */
    private fun mark(c: android.graphics.Canvas, kind: Int, x: Float, y: Float, side: Float) {
        val half = side / 2f
        val b = symbol(kind)
        if (b != null) { dst.set(x - half, y - half, x + half, y + half); c.drawBitmap(b, null, dst, picture); return }
        plain.style = android.graphics.Paint.Style.FILL; plain.color = if (kind == 0) 0xFF1565C0.toInt() else 0xFFD32F2F.toInt()
        c.drawCircle(x, y, half * 0.7f, plain)
        plain.style = android.graphics.Paint.Style.STROKE; plain.strokeWidth = 2f * density; plain.color = Color.WHITE
        c.drawCircle(x, y, half * 0.7f, plain)
    }

    override fun drawUpright(c: android.graphics.Canvas, p: Projection, turn: Float, lean: Float) {
        try { drawStops(c, p) } catch (_: Throwable) { }   // a failure here must not stop the overlays drawn after it
    }

    private fun drawStops(c: android.graphics.Canvas, p: Projection) {
        if (p.zoom < MIN_ZOOM) return
        if (withBus) {
            BusWindow.touch(p.latAt(p.h / 2), p.lonAt(p.w / 2))
            val v = BusWindow.view
            if (v !== busFrom) {
                val b = v.stops.sortedBy { it.lat }
                busLat = DoubleArray(b.size) { b[it].lat }; busLon = DoubleArray(b.size) { b[it].lon }
                busFrom = v
            }
        }
        // Only the band of latitudes on the surface (and a margin, for a turned or tilted view) is looked at.
        val reach = max(p.w, p.h) * 0.8f
        val south = p.latAt(p.h / 2 + reach); val north = p.latAt(p.h / 2 - reach)
        // The symbols grow with the zoom (transitSymbolDp).
        val side = transitSymbolDp(p.zoomF.toFloat()) * density
        val half = side / 2f
        taken.clear()
        val cell = side * 1.3f
        var i = from(busLat, south)
        var shown = 0
        while (i < busLat.size && busLat[i] <= north && shown < MAX_DRAWN) {
            val x = p.lonX(busLon[i]); val y = p.latY(busLat[i])
            i++
            if (!p.near(x, y, 60f * density)) continue
            if (p.zoom < THIN_ZOOM) {
                val key = (floor((x / cell).toDouble()).toLong() shl 32) xor (floor((y / cell).toDouble()).toLong() and 0xFFFFFFFFL)
                if (!taken.add(key)) continue
            }
            mark(c, 0, x, y, side); shown++
        }
        var j = from(stnLat, south)
        while (j < stnLat.size && stnLat[j] <= north) {
            val x = p.lonX(stnLon[j]); val y = p.latY(stnLat[j])
            val k = j++
            if (!p.near(x, y, 60f * density)) continue
            mark(c, 1, x, y, side)
            c.drawText(stnName[k], x + half + 3f * density, y + textFill.textSize / 3f, textEdge)
            c.drawText(stnName[k], x + half + 3f * density, y + textFill.textSize / 3f, textFill)
        }
    }

    private companion object {
        val SYMBOLS = arrayOf("symbols/transport/bus_stop.svg", "symbols/transport/train_station2.svg")
        const val MIN_ZOOM = 14
        const val MAX_DP = 28f
        const val THIN_ZOOM = 15
        const val MAX_DRAWN = 600
    }
}

/**
 * Bus route lines (from zoom 14) and bus stops as dots, each labelled with the route numbers that call there once the view is
 * close enough. Upright and the same size at every zoom. Stops are drawn from zoom 15.
 */
class BusLayer(colour: Int, private val density: Float) : Layer(), UprightLayer {
    @Volatile override var live = false

    private val lineEdge = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x99000000.toInt(); style = android.graphics.Paint.Style.STROKE; strokeWidth = 5.5f * density
        strokeCap = android.graphics.Paint.Cap.ROUND; strokeJoin = android.graphics.Paint.Join.ROUND
    }
    private val linePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = (colour and 0x00FFFFFF) or 0xCC000000.toInt(); style = android.graphics.Paint.Style.STROKE; strokeWidth = 3.4f * density
        strokeCap = android.graphics.Paint.Cap.ROUND; strokeJoin = android.graphics.Paint.Join.ROUND
    }
    private val linePath = android.graphics.Path()
    private val textFill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 13f * density; isFakeBoldText = true }
    private val textEdge = android.graphics.Paint(textFill).apply { style = android.graphics.Paint.Style.STROKE; strokeWidth = 4f * density; color = 0xDD000000.toInt() }

    override fun draw(box: BoundingBox, zoomLevel: Byte, canvas: Canvas, topLeft: Point, rotation: Rotation) {}

    /** The route numbers that fit in about [LABEL_CHARS] characters, with how many more there are. */
    private fun label(routes: String): String {
        if (routes.length <= LABEL_CHARS) return routes
        val all = routes.split(' ')
        val sb = StringBuilder()
        var shown = 0
        for (r in all) {
            if (sb.isNotEmpty() && sb.length + 1 + r.length > LABEL_CHARS) break
            if (sb.isNotEmpty()) sb.append(' ')
            sb.append(r); shown++
        }
        return if (shown < all.size) sb.append(" +").append(all.size - shown).toString() else sb.toString()
    }

    /** Adds the pieces of route line that reach the surface to [linePath]. */
    private fun addLines(p: Projection, links: List<BusLink>) {
        linePath.rewind()
        val margin = 60f * density
        for (k in links) {
            val n = k.lat.size
            val x0 = p.lonX(k.lon[0]); val y0 = p.latY(k.lat[0])
            val xe = p.lonX(k.lon[n - 1]); val ye = p.latY(k.lat[n - 1])
            if (!p.near(x0, y0, margin) && !p.near(xe, ye, margin) && !p.near((x0 + xe) / 2, (y0 + ye) / 2, margin)) continue
            linePath.moveTo(x0, y0)
            for (i in 1 until n) linePath.lineTo(p.lonX(k.lon[i]), p.latY(k.lat[i]))
        }
    }

    override fun drawUpright(c: android.graphics.Canvas, p: Projection, turn: Float, lean: Float) {
        if (p.zoom < LINE_ZOOM) return
        BusWindow.touch(p.latAt(p.h / 2), p.lonAt(p.w / 2))
        val window = BusWindow.view
        val stops = window.stops
        val links = window.links
        // While bus directions are shown, their own route is the line to see: the route lines would cover it.
        if (links.isNotEmpty() && !(Directions.busOptions.isNotEmpty() && Directions.plan != null)) {
            addLines(p, links)
            c.drawPath(linePath, lineEdge)
            c.drawPath(linePath, linePaint)
        }
        if (p.zoom < MIN_ZOOM) return
        for (s in stops) {
            val x = p.lonX(s.lon)
            val y = p.latY(s.lat)
            if (!p.near(x, y, 90f * density)) continue
            // The stop itself is the map style's own bus stop symbol; only the route numbers are added, beside it.
            if (p.zoom >= LABEL_ZOOM && s.routes.isNotEmpty()) {
                val text = label(s.routes)
                c.drawText(text, x + 14f * density, y + textFill.textSize / 3f, textEdge)
                c.drawText(text, x + 14f * density, y + textFill.textSize / 3f, textFill)
            }
        }
    }

    private companion object {
        const val LINE_ZOOM = 14
        const val MIN_ZOOM = 15
        const val LABEL_ZOOM = 17
        const val LABEL_CHARS = 18
    }
}

/**
 * National Cycle Network routes drawn as one coloured line, each route labelled with its number in a badge. Nothing is
 * drawn for lines outside the view; points closer than about 2 px are skipped.
 */
class NcnLayer(
    private val routes: NcnSet,
    private val colour: Int,
    private val density: Float,
    widthFactor: Float,
    /** The area the open map covers (south, west, north, east); routes and badges are drawn only inside it. */
    private val limit: DoubleArray? = null,
) : Layer(), UprightLayer {
    private val factory = AndroidGraphicFactory.INSTANCE
    private val line: Paint = factory.createPaint().apply {
        color = colour
        setStyle(Style.STROKE)
        strokeWidth = 2.6f * density * widthFactor
        setStrokeCap(Cap.ROUND)
        setStrokeJoin(Join.ROUND)
    }
    // Regional routes: the same colour and width, dashed.
    private val lightColour = colour
    private val dashed: Paint = factory.createPaint().apply {
        color = lightColour
        setStyle(Style.STROKE)
        strokeWidth = 2.6f * density * widthFactor
        setStrokeCap(Cap.BUTT)
        setStrokeJoin(Join.ROUND)
        setDashPathEffect(floatArrayOf(2.6f * 4 * density * widthFactor, 2.6f * 2 * density * widthFactor))
    }
    /** A route's badge: its number or name, shown short, with its half width and height in pixels (a circle for a number, a pill for a longer name). */
    private class Badge(val ref: String, val x: Int, val y: Int, val regional: Boolean, val shown: String, val halfW: Float, val halfH: Float)

    /** The badges of one build, in pixels relative to [anchor] (a point at integer zoom [zoom]). */
    private class BadgeSet(val items: List<Badge>, val anchor: Point, val zoom: Byte)
    private companion object {
        const val BADGE_CHARS = 14   // longer names are cut short
        const val ROUND_CHARS = 4    // up to this many characters a badge is a circle
    }

    private val cover = Cover()
    private var path = android.graphics.Path()
    private var regionalPath = android.graphics.Path()
    @Volatile private var placed = BadgeSet(emptyList(), Point(0.0, 0.0), 0)
    /** The map's area in the pixels the paths are built in; null when it is not limited. */
    @Volatile private var clip: android.graphics.RectF? = null
    @Volatile override var live = false
    private val linePaint by lazy { AndroidGraphicFactory.getPaint(line) }
    private val dashedPaint by lazy { AndroidGraphicFactory.getPaint(dashed) }

    override fun draw(box: BoundingBox, zoomLevel: Byte, canvas: Canvas, topLeft: Point, rotation: Rotation) {
        if (!cover.holds(zoomLevel, box, 0)) {
            val built = cover.grow(box, 0.3)
            build(built, zoomLevel, topLeft)
            cover.set(zoomLevel, built, topLeft, 0)
        }
        val dx = cover.dx(topLeft); val dy = cover.dy(topLeft)
        val c = AndroidGraphicFactory.getCanvas(canvas)
        c.withTranslation(dx, dy) {
            clip?.let { c.clipRect(it) }
            c.drawPath(regionalPath, dashedPaint)
            c.drawPath(path, linePaint)
        }
        if (live) return
        val ox = dx.toInt(); val oy = dy.toInt()
        for (b in placed.items) {
            c.withTranslation((b.x + ox).toFloat(), (b.y + oy).toFloat()) { paintBadge(c, b) }
        }
    }

    private val badgeFill by lazy { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(18, 14, 30) } }
    private fun ringPaint(regional: Boolean) = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE; strokeWidth = 2f * density; color = if (regional) lightColour else colour
    }
    private val solidRing by lazy { ringPaint(false) }
    private val regionalRing by lazy { ringPaint(true) }
    private fun labelPaint(regional: Boolean) = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 12f * density; typeface = android.graphics.Typeface.DEFAULT_BOLD; textAlign = android.graphics.Paint.Align.CENTER; color = if (regional) lightColour else colour
    }
    private val solidLabel by lazy { labelPaint(false) }
    private val regionalLabel by lazy { labelPaint(true) }

    /** The route number badges, round and upright. */
    override fun drawUpright(c: android.graphics.Canvas, p: Projection, turn: Float, lean: Float) {
        val set = placed
        if (set.items.isEmpty()) return
        for (b in set.items) {
            val x = p.x(set.anchor.x + b.x, set.zoom); val y = p.y(set.anchor.y + b.y, set.zoom)
            if (!p.near(x, y, max(b.halfW, b.halfH) * lean)) continue
            c.withTranslation(x, y) {
                c.rotate(-turn)
                c.scale(1f, lean)
                paintBadge(c, b)
            }
        }
    }

    /** One badge centred on the origin: filled, ringed and labelled. */
    private fun paintBadge(c: android.graphics.Canvas, b: Badge) {
        val label = if (b.regional) regionalLabel else solidLabel
        val edge = if (b.regional) regionalRing else solidRing
        if (b.halfW == b.halfH) {
            c.drawCircle(0f, 0f, b.halfH, badgeFill)
            c.drawCircle(0f, 0f, b.halfH, edge)
        } else {
            c.drawRoundRect(-b.halfW, -b.halfH, b.halfW, b.halfH, b.halfH, b.halfH, badgeFill)
            c.drawRoundRect(-b.halfW, -b.halfH, b.halfW, b.halfH, b.halfH, b.halfH, edge)
        }
        c.drawText(b.shown, 0f, -(label.ascent() + label.descent()) / 2f, label)
    }

    /** A badge for [ref] at ([x], [y]): the same height whatever it says, long names cut short. */
    private fun badgeAt(ref: String, x: Int, y: Int, regional: Boolean): Badge {
        val shown = if (ref.length > BADGE_CHARS) ref.take(BADGE_CHARS - 1).trimEnd() + "\u2026" else ref
        val label = if (regional) regionalLabel else solidLabel
        val half = label.textSize / 2f + 5f * density
        val textHalf = label.measureText(shown) / 2f + 5f * density
        return if (shown.length <= ROUND_CHARS) Badge(ref, x, y, regional, shown, max(half, textHalf), max(half, textHalf))
        else Badge(ref, x, y, regional, shown, textHalf + 2f * density, half)
    }

    /** Builds the route lines and badges over [box] in pixels relative to [topLeft]. */
    private fun build(box: BoundingBox, zoomLevel: Byte, topLeft: Point) {
        val mapSize = MercatorProjection.getMapSize(zoomLevel, displayModel.tileSize)
        val path = android.graphics.Path()
        val regionalPath = android.graphics.Path()
        val badges = ArrayList<Badge>()
        val minStep = 2f * density
        val lim = limit
        val clipBox = lim?.let {
            android.graphics.RectF(
                (MercatorProjection.longitudeToPixelX(it[1], mapSize) - topLeft.x).toFloat(), (MercatorProjection.latitudeToPixelY(it[2], mapSize) - topLeft.y).toFloat(),
                (MercatorProjection.longitudeToPixelX(it[3], mapSize) - topLeft.x).toFloat(), (MercatorProjection.latitudeToPixelY(it[0], mapSize) - topLeft.y).toFloat(),
            )
        }
        for (r in 0 until routes.count) {
            if (lim != null && (routes.maxLat(r) < lim[0] || routes.minLat(r) > lim[2] || routes.maxLon(r) < lim[1] || routes.minLon(r) > lim[3])) continue
            if (routes.maxLat(r) < box.minLatitude || routes.minLat(r) > box.maxLatitude || routes.maxLon(r) < box.minLongitude || routes.minLon(r) > box.maxLongitude) continue
            var lastX = 0f
            var lastY = 0f
            var started = false
            val target = if (routes.regional(r)) regionalPath else path
            val from = routes.start[r]
            val last = routes.start[r + 1] - 1
            for (p in from..last) {
                val x = (MercatorProjection.longitudeToPixelX(routes.lon(p), mapSize) - topLeft.x).toFloat()
                val y = (MercatorProjection.latitudeToPixelY(routes.lat(p), mapSize) - topLeft.y).toFloat()
                if (!started) {
                    target.moveTo(x, y); started = true; lastX = x; lastY = y
                } else if (p == last || abs(x - lastX) + abs(y - lastY) >= minStep) {
                    target.lineTo(x, y); lastX = x; lastY = y
                }
            }
            val m = from + (last + 1 - from) / 2
            val ref = routes.ref(r)
            if (ref.isNotEmpty() && last > from && box.contains(routes.lat(m), routes.lon(m)) && (lim == null || (routes.lat(m) in lim[0]..lim[2] && routes.lon(m) in lim[1]..lim[3]))) {
                badges.add(badgeAt(ref, (MercatorProjection.longitudeToPixelX(routes.lon(m), mapSize) - topLeft.x).toInt(), (MercatorProjection.latitudeToPixelY(routes.lat(m), mapSize) - topLeft.y).toInt(), routes.regional(r)))
            }
        }
        // One badge per route per stretch of map, and none over another: national numbers are placed first, then regional ones, then names.
        val placed = ArrayList<Badge>()
        val gap = (170f * density).toInt()
        val pad = 3f * density
        for (b in badges.sortedWith(compareBy<Badge>({ it.regional }, { it.shown.length > ROUND_CHARS }, { it.shown.length }))) {
            if (placed.any { it.ref == b.ref && it.regional == b.regional && abs(it.x - b.x) < gap && abs(it.y - b.y) < gap }) continue
            if (placed.any { abs(it.x - b.x) < it.halfW + b.halfW + pad && abs(it.y - b.y) < it.halfH + b.halfH + pad }) continue
            placed.add(b)
        }
        this.path = path
        this.regionalPath = regionalPath
        this.clip = clipBox
        this.placed = BadgeSet(placed, topLeft, zoomLevel)
    }
}

/** A saved route as drawn on the map: its name, points, colour and thickness factor. */
class RouteLine(val name: String, val points: List<Pair<Double, Double>>, val colour: Int, val width: Float) {
    // Equal when drawn the same from the same point list (compared by identity, so it stays cheap).
    override fun equals(other: Any?) = other is RouteLine && other.points === points && other.name == name && other.colour == colour && other.width == width
    override fun hashCode() = 31 * (31 * System.identityHashCode(points) + name.hashCode()) + colour
}

/**
 * Route names laid along their lines, turned to read left to right whichever way the map is turned. Each name sits at fixed
 * distances along its route, so panning moves the labels with the map instead of re-choosing where they go.
 */
class RouteLabelLayer(private val lines: List<RouteLine>, private val density: Float) : Layer(), UprightLayer {
    @Volatile override var live = false

    private val textFill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 12f * density; textAlign = android.graphics.Paint.Align.CENTER }
    private val textEdge = android.graphics.Paint(textFill).apply { style = android.graphics.Paint.Style.STROKE; strokeWidth = 3f * density; color = 0xDD000000.toInt() }

    /** Distance along each route to each of its points, in metres. */
    private val along: List<DoubleArray> = lines.map { l ->
        val d = DoubleArray(l.points.size)
        for (i in 1 until d.size) {
            val (la0, lo0) = l.points[i - 1]
            val (la1, lo1) = l.points[i]
            val dx = (lo1 - lo0) * cos(Math.toRadians((la0 + la1) / 2)) * 111_320.0
            val dy = (la1 - la0) * 110_540.0
            d[i] = d[i - 1] + hypot(dx, dy)
        }
        d
    }

    override fun draw(box: BoundingBox, zoomLevel: Byte, canvas: Canvas, topLeft: Point, rotation: Rotation) {}

    override fun drawUpright(c: android.graphics.Canvas, p: Projection, turn: Float, lean: Float) {
        if (p.zoom < LABEL_ZOOM) return
        // About one name per screen width of route at any zoom, changing only when the zoom level does.
        val gap = SPACING_AT_LABEL_ZOOM_M / (1 shl (p.zoom - LABEL_ZOOM))
        for ((index, l) in lines.withIndex()) {
            val n = l.points.size
            val dist = along[index]
            val total = dist[n - 1]
            if (n < 2 || total <= 0.0 || l.name.isBlank()) continue
            val step = min(gap, total)
            var at = step / 2
            while (at < total) {
                drawLabel(c, p, turn, l, dist, at)
                at += step
            }
        }
    }

    private fun drawLabel(c: android.graphics.Canvas, p: Projection, turn: Float, l: RouteLine, dist: DoubleArray, at: Double) {
        var i = java.util.Arrays.binarySearch(dist, at)
        if (i < 0) i = -i - 1
        i = i.coerceIn(1, dist.size - 1)
        val span = dist[i] - dist[i - 1]
        val t = if (span > 0.0) ((at - dist[i - 1]) / span) else 0.0
        val (la0, lo0) = l.points[i - 1]
        val (la1, lo1) = l.points[i]
        val x = p.lonX(lo0 + (lo1 - lo0) * t)
        val y = p.latY(la0 + (la1 - la0) * t)
        if (!p.near(x, y, 0f)) return
        // The direction comes from a few points either side, so a tiny segment does not swing the text.
        val a = l.points[max(i - 3, 0)]
        val b = l.points[min(i + 2, l.points.size - 1)]
        var angle = Math.toDegrees(atan2((p.latY(b.first) - p.latY(a.first)).toDouble(), (p.lonX(b.second) - p.lonX(a.second)).toDouble())).toFloat()
        var onScreen = (angle + turn) % 360f
        if (onScreen > 180f) onScreen -= 360f
        if (onScreen < -180f) onScreen += 360f
        if (onScreen > 90f || onScreen < -90f) angle += 180f
        c.withTranslation(x, y) {
            c.rotate(angle)
            val up = -(2f * density * l.width * 4f / 2f + 4f * density)
            c.drawText(l.name, 0f, up, textEdge)
            c.drawText(l.name, 0f, up, textFill)
        }
    }

    companion object {
        private const val LABEL_ZOOM = 12
        private const val SPACING_AT_LABEL_ZOOM_M = 20_000.0
    }
}

/**
 * The person's markers, drawn by [MarkerArt] with their name beneath. Markers keep their size at every zoom
 * ([drawScale] is the map's own scaling, undone here).
 */
class MarkerLayer(private val items: List<Marker>, private val selected: Long?, private val density: Float) : Layer(), UprightLayer {
    @Volatile override var live = false

    /** Set by the map view each frame: the factor the canvas is scaled by between zoom levels. */
    @Volatile var drawScale = 1f

    private val textFill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 12f * density; textAlign = android.graphics.Paint.Align.CENTER }
    private val textEdge = android.graphics.Paint(textFill).apply { style = android.graphics.Paint.Style.STROKE; strokeWidth = 3f * density; color = 0xDD000000.toInt() }

    override fun draw(box: BoundingBox, zoomLevel: Byte, canvas: Canvas, topLeft: Point, rotation: Rotation) {
        if (items.isEmpty() || live) return
        val c = AndroidGraphicFactory.getCanvas(canvas)
        val mapSize = MercatorProjection.getMapSize(zoomLevel, displayModel.tileSize)
        val inv = 1f / drawScale
        val r = RADIUS_DP * density
        for ((id, lat, lon, name, _, glyph, colour, shape, background, filled) in items) {
            val x = (MercatorProjection.longitudeToPixelX(lon, mapSize) - topLeft.x).toFloat()
            val y = (MercatorProjection.latitudeToPixelY(lat, mapSize) - topLeft.y).toFloat()
            c.withTranslation(x, y) {
                c.scale(inv, inv)
                MarkerArt.draw(c, shape, background, colour, glyph, r, id == selected, filled)
                if (zoomLevel >= LABEL_ZOOM && name.isNotBlank()) {
                    val ty = (if (shape == "pin") 0.2f * r else 1.15f * r) + textFill.textSize
                    c.drawText(name, 0f, ty, textEdge)
                    c.drawText(name, 0f, ty, textFill)
                }
            }
        }
    }

    /** The pins and names, upright and at their own size whatever the map's turn, tilt and zoom. */
    override fun drawUpright(c: android.graphics.Canvas, p: Projection, turn: Float, lean: Float) {
        if (items.isEmpty()) return
        val r = RADIUS_DP * density
        val reach = max(3.2f * r * lean, 90f * density)
        for ((id, lat, lon, name, _, glyph, colour, shape, background, filled) in items) {
            val x = p.lonX(lon); val y = p.latY(lat)
            if (!p.near(x, y, reach)) continue
            c.withTranslation(x, y) {
                c.rotate(-turn)
                c.scale(1f, lean)
                MarkerArt.draw(c, shape, background, colour, glyph, r, id == selected, filled)
                if (p.zoom >= LABEL_ZOOM && name.isNotBlank()) {
                    val ty = (if (shape == "pin") 0.2f * r else 1.15f * r) + textFill.textSize
                    c.drawText(name, 0f, ty, textEdge)
                    c.drawText(name, 0f, ty, textFill)
                }
            }
        }
    }

    companion object {
        const val RADIUS_DP = 15f   // at the 48 dp button size; scaled with the button size
        private const val LABEL_ZOOM = 13
    }
}
