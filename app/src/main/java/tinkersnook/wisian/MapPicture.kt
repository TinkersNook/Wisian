package tinkersnook.wisian

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.graphics.Typeface
import androidx.core.graphics.createBitmap
import tinkersnook.wisian.engine.RoadKind
import tinkersnook.wisian.engine.RoadWay
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max

/** Draws a small picture of the roads around a position from the offline map, with road names and the position marked. */
object MapPicture {
    private const val W = 720
    private const val H = 480
    private const val METRES_PER_DEGREE = 111_320.0

    private val BACKGROUND = Color.rgb(242, 239, 233)
    private val CASING = Color.rgb(170, 165, 151)
    private val MARKER = Color.rgb(217, 70, 20)
    private val AMBER = Color.rgb(255, 176, 32)
    private val INK = Color.rgb(40, 40, 40)

    private fun widthOf(kind: RoadKind) = when (kind) {
        RoadKind.MOTORWAY -> 11f
        RoadKind.TRUNK -> 10f
        RoadKind.PRIMARY -> 9f
        RoadKind.SECONDARY -> 8f
        RoadKind.TERTIARY -> 7f
        RoadKind.RESIDENTIAL -> 6f
        RoadKind.SERVICE -> 4f
        else -> 3f
    }

    private fun fillOf(kind: RoadKind) = when (kind) {
        RoadKind.MOTORWAY, RoadKind.TRUNK, RoadKind.PRIMARY -> Color.rgb(247, 194, 106)
        RoadKind.SECONDARY -> Color.rgb(251, 226, 154)
        else -> Color.WHITE
    }

    private fun isTrack(kind: RoadKind) = kind == RoadKind.TRACK || kind == RoadKind.CYCLEWAY || kind == RoadKind.PATH || kind == RoadKind.BRIDLEWAY || kind == RoadKind.FOOTWAY || kind == RoadKind.STEPS

    /**
     * The picture, or null when the map has no roads near the position. The area shown is set by the distance to the
     * nearest road, so that road and its name are in view; a large uncertainty circle may run off the edge. Does file work:
     * call off the main thread.
     */
    fun render(lat: Double, lon: Double, errM: Int, place: Surroundings.Place?, loaded: List<RoadWay>? = null): Bitmap? = runCatching {
        val map = MapStore.defaultFile() ?: return@runCatching null
        val spanM = if (place?.road != null) (place.roadDistM * 2.4 + 100).coerceIn(250.0, 900.0) else 400.0
        val ppm = W / spanM
        val reach = hypot(spanM, spanM * H / W) / 2 + 20
        val ways = (loaded ?: RoadSource.load(map, lat, lon, reach))?.takeIf { it.isNotEmpty() } ?: return@runCatching null
        val cosLat = cos(Math.toRadians(lat))
        fun x(lonDeg: Double) = (W / 2 + (lonDeg - lon) * METRES_PER_DEGREE * cosLat * ppm).toFloat()
        fun y(latDeg: Double) = (H / 2 - (latDeg - lat) * METRES_PER_DEGREE * ppm).toFloat()

        val bitmap = createBitmap(W, H)
        val canvas = Canvas(bitmap)
        canvas.drawColor(BACKGROUND)
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }

        val ordered = ways.sortedBy { widthOf(it.kind) }
        fun pathOf(w: RoadWay) = Path().also { p -> for (i in w.lat.indices) if (i == 0) p.moveTo(x(w.lon[i]), y(w.lat[i])) else p.lineTo(x(w.lon[i]), y(w.lat[i])) }

        // Casings first, then fills, so crossings join cleanly.
        for (w in ordered) {
            line.pathEffect = null
            line.color = CASING
            if (isTrack(w.kind)) { line.strokeWidth = 2.5f; line.pathEffect = DashPathEffect(floatArrayOf(10f, 7f), 0f); line.color = Color.rgb(138, 138, 138) }
            else line.strokeWidth = widthOf(w.kind) + 3f
            canvas.drawPath(pathOf(w), line)
        }
        for (w in ordered) {
            if (isTrack(w.kind)) continue
            line.pathEffect = null
            line.color = fillOf(w.kind)
            line.strokeWidth = widthOf(w.kind)
            canvas.drawPath(pathOf(w), line)
        }

        drawAccuracy(canvas, errM, ppm)
        if (place?.road != null && !place.onRoad && !place.roadLat.isNaN()) drawGap(canvas, place, x(place.roadLon), y(place.roadLat))
        drawNames(canvas, ordered, place?.road, ::x, ::y)
        drawLandmarks(canvas, lat, lon, spanM, ::x, ::y)
        drawMarker(canvas)
        drawFurniture(canvas, spanM, ppm)
        bitmap
    }.getOrNull()

    private fun drawAccuracy(canvas: Canvas, errM: Int, ppm: Double) {
        if (errM <= 0) return
        val r = (errM * ppm).toFloat().coerceIn(8f, H * 0.45f)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(60, 255, 176, 32); style = Paint.Style.FILL }
        val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AMBER; style = Paint.Style.STROKE; strokeWidth = 3f }
        canvas.drawCircle(W / 2f, H / 2f, r, fill)
        canvas.drawCircle(W / 2f, H / 2f, r, edge)
    }

    /** A dashed line from the nearest point on the road to the position, with the distance and direction. */
    private fun drawGap(canvas: Canvas, place: Surroundings.Place, fromX: Float, fromY: Float) {
        val dash = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = MARKER; style = Paint.Style.STROKE; strokeWidth = 4f; pathEffect = DashPathEffect(floatArrayOf(12f, 8f), 0f)
        }
        canvas.drawLine(fromX, fromY, W / 2f, H / 2f, dash)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = MARKER; textSize = 24f; typeface = Typeface.DEFAULT_BOLD }
        val halo = Paint(text).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 7f }
        val label = "${place.roadDistM} m ${place.bearing}"
        val mx = (fromX + W / 2f) / 2 + 12f
        val my = (fromY + H / 2f) / 2 - 6f
        canvas.drawText(label, mx, my, halo)
        canvas.drawText(label, mx, my, text)
    }

    private fun drawMarker(canvas: Canvas) {
        val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.FILL }
        val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = MARKER; style = Paint.Style.FILL }
        canvas.drawCircle(W / 2f, H / 2f, 15f, ring)
        canvas.drawCircle(W / 2f, H / 2f, 10f, dot)
    }

    /** Road names along the roads, the larger roads first, one label per name and none on top of another. */
    private fun drawNames(canvas: Canvas, ways: List<RoadWay>, nearest: String?, x: (Double) -> Float, y: (Double) -> Float) {
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = INK; textSize = 25f; typeface = Typeface.DEFAULT_BOLD }
        val halo = Paint(text).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 7f; strokeJoin = Paint.Join.ROUND }
        val frame = RectF(8f, 8f, W - 8f, H - 40f)
        val placed = ArrayList<Pair<Float, Float>>()
        val byName = ways.filter { !it.name.isNullOrBlank() }.groupBy { it.name!! }
        class Candidate(val name: String, val kind: RoadKind, val points: List<Pair<Float, Float>>, val length: Float)
        val candidates = byName.mapNotNull { (name, group) ->
            // The longest visible run of any way with this name.
            var best: Candidate? = null
            for (w in group) {
                val run = visibleRun(w, frame, x, y)
                val len = (1 until run.size).sumOf { i -> hypot(run[i].first - run[i - 1].first, run[i].second - run[i - 1].second).toDouble() }.toFloat()
                if (run.size >= 2 && (best == null || len > best.length)) best = Candidate(name, w.kind, run, len)
            }
            best
        }.sortedByDescending { (if (it.name == nearest) 100000f else 0f) + widthOf(it.kind) * 1000 + it.length }
        for (c in candidates) {
            if (placed.size >= 10) break
            val name = c.name
            val pts = c.points.let { if (it.last().first < it.first().first) it.reversed() else it }
            val path = Path().also { p -> pts.forEachIndexed { i, pt -> if (i == 0) p.moveTo(pt.first, pt.second) else p.lineTo(pt.first, pt.second) } }
            val length = PathMeasure(path, false).length
            val width = text.measureText(name)
            val mid = FloatArray(2)
            PathMeasure(path, false).getPosTan(length / 2, mid, null)
            val fits = length >= width + 24f
            // The nearest road's name is always shown: across the road when it is too short to run along it.
            if (!fits && name != nearest) continue
            if (name != nearest && placed.any { hypot(it.first - mid[0], it.second - mid[1]) < width * 0.7f + 30f }) continue
            if (fits) {
                val offset = (length - width) / 2
                canvas.drawTextOnPath(name, path, offset, -8f, halo)
                canvas.drawTextOnPath(name, path, offset, -8f, text)
            } else {
                val left = (mid[0] - width / 2).coerceIn(10f, W - 10f - width)
                canvas.drawText(name, left, mid[1] - 10f, halo)
                canvas.drawText(name, left, mid[1] - 10f, text)
            }
            placed.add(mid[0] to mid[1])
        }
    }

    /** The longest stretch of [w] inside [frame], as points a few pixels apart (a long straight way may have no node inside the picture). */
    private fun visibleRun(w: RoadWay, frame: RectF, x: (Double) -> Float, y: (Double) -> Float): List<Pair<Float, Float>> {
        var best = emptyList<Pair<Float, Float>>()
        var current = ArrayList<Pair<Float, Float>>()
        fun flush() {
            if (current.size > best.size) best = current
            current = ArrayList()
        }
        for (i in 0 until w.lat.size - 1) {
            val x0 = x(w.lon[i]); val y0 = y(w.lat[i]); val x1 = x(w.lon[i + 1]); val y1 = y(w.lat[i + 1])
            val steps = max(1, (hypot(x1 - x0, y1 - y0) / 8f).toInt())
            for (k in 0..steps) {
                val px = x0 + (x1 - x0) * k / steps; val py = y0 + (y1 - y0) * k / steps
                if (frame.contains(px, py)) current.add(px to py) else flush()
            }
        }
        flush()
        return best
    }

    /** The few nearest named places that are not roads, as a dot and a name. */
    private fun drawLandmarks(canvas: Canvas, lat: Double, lon: Double, spanM: Double, x: (Double) -> Float, y: (Double) -> Float) {
        val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(110, 90, 60); style = Paint.Style.FILL }
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(90, 70, 40); textSize = 22f; typeface = Typeface.DEFAULT }
        val halo = Paint(text).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 6f }
        val used = ArrayList<RectF>()
        val frame = RectF(10f, 10f, W - 10f, H - 44f)
        var shown = 0
        for (l in Surroundings.landmarksNear(lat, lon, spanM / 2)) {
            if (shown >= 4) break
            val px = x(l.lon); val py = y(l.lat)
            val w = text.measureText(l.name)
            val box = RectF(px + 8f, py - 20f, px + 8f + w, py + 6f)
            if (!frame.contains(box) || used.any { RectF.intersects(it, box) }) continue
            if (hypot(px - W / 2f, py - H / 2f) < 40f) continue
            canvas.drawCircle(px, py, 5f, dot)
            canvas.drawText(l.name, box.left, py, halo)
            canvas.drawText(l.name, box.left, py, text)
            used.add(box); shown++
        }
    }

    /** Scale bar, north arrow and the map's credit. */
    private fun drawFurniture(canvas: Canvas, spanM: Double, ppm: Double) {
        val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = INK; strokeWidth = 4f; style = Paint.Style.STROKE }
        val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = INK; textSize = 22f; typeface = Typeface.DEFAULT_BOLD }
        val credit = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(90, 90, 90); textSize = 17f }
        // A round length that is about a sixth of the picture.
        val target = spanM / 6
        val nice = listOf(10.0, 20.0, 50.0, 100.0, 200.0, 500.0, 1000.0).lastOrNull { it <= target * 1.5 } ?: 10.0
        val len = (nice * ppm).toFloat()
        val baseY = H - 16f
        canvas.drawLine(14f, baseY, 14f + len, baseY, bar)
        canvas.drawLine(14f, baseY - 8f, 14f, baseY, bar)
        canvas.drawLine(14f + len, baseY - 8f, 14f + len, baseY, bar)
        val scaleText = if (nice >= 1000) "${(nice / 1000).toInt()} km" else "${nice.toInt()} m"
        canvas.drawText(scaleText, 14f + len + 10f, baseY, label)
        val note = "Map data © OpenStreetMap contributors"
        canvas.drawText(note, W - 10f - credit.measureText(note), H - 8f, credit)
        // North is always up.
        val arrow = Path().apply { moveTo(W - 34f, 14f); lineTo(W - 24f, 44f); lineTo(W - 34f, 36f); lineTo(W - 44f, 44f); close() }
        canvas.drawPath(arrow, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = INK })
        canvas.drawText("N", W - 34f - label.measureText("N") / 2, 70f, label)
    }
}
