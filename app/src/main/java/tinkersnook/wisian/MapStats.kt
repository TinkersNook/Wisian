package tinkersnook.wisian

/**
 * Frame timing of the main map for each drawing method, gathered while the map is used so the methods can be compared
 * on a phone. A frame counts when the map was redrawn within 0.4 s of the previous one, i.e. while it was moving.
 */
object MapStats {
    val names = listOf("Live tiles", "Map off")

    /** Index of the drawing setting in use. */
    fun current(): Int = if (NavRuntime.mapOff) 1 else 0
    private val edges = doubleArrayOf(17.0, 25.0, 34.0, 50.0, 100.0)   // frame gap buckets in ms

    private class Mode {
        var frames = 0; var gapSum = 0.0; var gapWorst = 0.0
        var drawSum = 0.0; var drawWorst = 0.0
        val gaps = IntArray(edges.size + 1)
        var repaints = 0; var repaintSum = 0.0; var repaintWorst = 0.0
        var tiles = 0
        var viewFrames = 0; var gapFrames = 0; var missingSum = 0   // frames checked, frames with a tile in view not yet drawn, tiles missing in those
        val spent = DoubleArray(KINDS.size)       // ms spent in each part of our own code
        val counts = IntArray(KINDS.size)
        // Whole-app frames while the map was moving, from the system's frame timings (all in ms).
        var appFrames = 0; var appSlow = 0
        var total = 0.0; var uiWork = 0.0; var layout = 0.0; var draw = 0.0; var sync = 0.0; var command = 0.0; var gpu = 0.0; var swap = 0.0
    }

    /** Parts of our own code that are timed (ms) or counted. */
    const val TRACK_DRAW = 0; const val PAN_GESTURE = 1; const val VIEW_UPDATE = 2
    const val NAV_RECOMPOSE = 3; const val TRACK_RECOMPOSE = 4; const val MAP_RECOMPOSE = 5; const val OVERLAY_RECOMPOSE = 6
    private val KINDS = listOf("track drawing", "pan gesture", "view update", "NAV screen recomposed", "track recomposed", "map recomposed", "map buttons recomposed")

    private val modes = Array(names.size) { Mode() }

    /** Adds [ns] nanoseconds spent in [kind] to the current method; for the counted kinds pass 0 and it adds one. */
    @Synchronized fun spent(kind: Int, ns: Long) {
        val m = modes[current()]
        m.spent[kind] += ns / 1e6
        m.counts[kind]++
    }

    @Synchronized fun frame(mode: Int, gapMs: Double, drawMs: Double) {
        val m = modes[mode]
        lastMapFrame = System.nanoTime()
        m.frames++; m.gapSum += gapMs; m.drawSum += drawMs
        if (gapMs > m.gapWorst) m.gapWorst = gapMs
        if (drawMs > m.drawWorst) m.drawWorst = drawMs
        m.gaps[edges.indexOfFirst { gapMs <= it }.let { if (it < 0) edges.size else it }]++
    }

    @Synchronized fun repaint(mode: Int, ms: Double) {
        val m = modes[mode]
        m.repaints++; m.repaintSum += ms
        if (ms > m.repaintWorst) m.repaintWorst = ms
    }

    @Volatile private var lastMapFrame = 0L

    /** Starts recording the system's per-frame timings of [window] against the current drawing method. */
    fun watch(window: android.view.Window) {
        val thread = android.os.HandlerThread("frame-metrics").also { it.start() }
        window.addOnFrameMetricsAvailableListener({ _, fm, _ ->
            val now = System.nanoTime()
            if (now - lastMapFrame > 400_000_000L) return@addOnFrameMetricsAvailableListener
            fun ms(id: Int) = fm.getMetric(id) / 1e6
            record(
                current(), ms(android.view.FrameMetrics.TOTAL_DURATION),
                ms(android.view.FrameMetrics.INPUT_HANDLING_DURATION) + ms(android.view.FrameMetrics.ANIMATION_DURATION),
                ms(android.view.FrameMetrics.LAYOUT_MEASURE_DURATION), ms(android.view.FrameMetrics.DRAW_DURATION),
                ms(android.view.FrameMetrics.SYNC_DURATION), ms(android.view.FrameMetrics.COMMAND_ISSUE_DURATION),
                ms(android.view.FrameMetrics.GPU_DURATION), ms(android.view.FrameMetrics.SWAP_BUFFERS_DURATION),
            )
        }, android.os.Handler(thread.looper))
    }

    @Synchronized private fun record(mode: Int, total: Double, ui: Double, layout: Double, draw: Double, sync: Double, command: Double, gpu: Double, swap: Double) {
        val m = modes[mode]
        m.appFrames++
        if (total > 16.7) m.appSlow++
        m.total += total; m.uiWork += ui; m.layout += layout; m.draw += draw; m.sync += sync; m.command += command; m.gpu += gpu; m.swap += swap
    }

    /** One frame of the benchmark's check for tiles in view that are not ready: [missing] is how many. */
    @Synchronized fun visibleTiles(missing: Int) {
        val m = modes[current()]
        m.viewFrames++
        if (missing > 0) { m.gapFrames++; m.missingSum += missing }
    }

    @Synchronized fun tile(mode: Int) { modes[mode].tiles++ }

    @Synchronized fun clear() { for (i in modes.indices) modes[i] = Mode() }

    /** The phone, the thread count and the layer settings that affect speed. */
    fun header(): String {
        val sb = StringBuilder()
        sb.append("Map drawing test, ").append(android.os.Build.MODEL).append(", Android ").append(android.os.Build.VERSION.RELEASE)
            .append(", ").append(Runtime.getRuntime().availableProcessors()).append(" cores, ")
            .append(org.mapsforge.core.util.Parameters.NUMBER_OF_THREADS).append(if (NavRuntime.tileThreads == 0) " tile threads (automatic)\n" else " tile threads (chosen)\n")
        sb.append("3D ").append(if (NavRuntime.tilt3d) "on" else "off")
            .append(", heading up ").append(if (NavRuntime.headingUp) "on" else "off")
            .append(", contours ").append(if (NavRuntime.contours) "on" else "off")
            .append(", hillshade ").append(if (NavRuntime.hillshade) "on" else "off")
            .append(", cycle routes ").append(if (NavRuntime.ncnMode != 0) "on" else "off")
            .append(", foot paths ").append(if (NavRuntime.footMode != 0) "on" else "off")
            .append(", cycle paths ").append(if (NavRuntime.cycleMode != 0) "on" else "off")
            .append(", saved routes ").append(if (NavRuntime.showRoutes) "on" else "off").append('\n')
        return sb.toString()
    }

    /** One block of text per method that has frames, led by [header] unless it is left out. */
    @Synchronized fun report(withHeader: Boolean = true): String {
        val sb = StringBuilder()
        if (withHeader) sb.append(header())
        var any = false
        for (i in modes.indices) {
            val m = modes[i]
            if (m.frames == 0) continue
            any = true
            val avg = m.gapSum / m.frames
            fun pct(from: Int) = 100.0 * m.gaps.drop(from).sum() / m.frames
            sb.append('\n').append(names[i]).append(": ").append(m.frames).append(" frames\n")
            sb.append("  frame gap avg %.1f ms (%.0f fps), worst %.0f ms\n".format(avg, 1000.0 / avg, m.gapWorst))
            sb.append("  slower than 25 ms: %.0f%%, than 50 ms: %.0f%%, than 100 ms: %.0f%%\n".format(pct(2), pct(4), pct(5)))
            sb.append("  drawing on screen avg %.1f ms, worst %.0f ms\n".format(m.drawSum / m.frames, m.drawWorst))
            if (m.repaints > 0) sb.append("  background repaints %d, avg %.0f ms, worst %.0f ms\n".format(m.repaints, m.repaintSum / m.repaints, m.repaintWorst))
            sb.append("  tiles finished: ").append(m.tiles).append('\n')
            if (m.viewFrames > 0) sb.append("  frames with map tiles missing in view: %.0f%% (avg %.1f tiles when missing)\n".format(100.0 * m.gapFrames / m.viewFrames, if (m.gapFrames > 0) m.missingSum.toDouble() / m.gapFrames else 0.0))
            sb.append("  our code: ")
            for (k in 0..2) sb.append("%s %.1f ms avg (%d calls), ".format(KINDS[k], if (m.counts[k] > 0) m.spent[k] / m.counts[k] else 0.0, m.counts[k]))
            sb.append('\n').append("  recompositions: ")
            for (k in 3..6) sb.append("%s %d, ".format(KINDS[k], m.counts[k]))
            sb.append('\n')
            if (m.appFrames > 0) {
                val n = m.appFrames.toDouble()
                sb.append("  system frames %d, over 16.7 ms: %.0f%%, avg total %.1f ms\n".format(m.appFrames, 100.0 * m.appSlow / n, m.total / n))
                sb.append("  UI thread: input+animation %.1f, layout %.1f, draw %.1f ms\n".format(m.uiWork / n, m.layout / n, m.draw / n))
                sb.append("  render thread: sync %.1f, commands %.1f, swap %.1f ms; GPU %.1f ms\n".format(m.sync / n, m.command / n, m.swap / n, m.gpu / n))
            }
        }
        if (!any) sb.append("\nNo results yet. Move the map for about 20 seconds with each method.\n")
        return sb.toString()
    }
}
