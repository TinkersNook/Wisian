package tinkersnook.wisian.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import tinkersnook.wisian.Benchmark
import tinkersnook.wisian.MapStats
import tinkersnook.wisian.NavRuntime
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

private const val RUN_SECONDS = 25.0
private const val PULSE_SECONDS = 1.6          // one flick and the pause after it
private const val MOVING_SHARE = 0.75          // the part of a pulse in which the map moves
private const val PEAK_PX_PER_S = 1400.0
private val WOBBLE_DEGREES = doubleArrayOf(0.0, 25.0, 0.0, -25.0)

/**
 * Drives the benchmark from the NAV screen: for each step it sets the drawing method and thread count, reloads the map
 * with empty tile caches, then pans it along the same route (flicks heading east with a little drift, and one zoom
 * in and out) while the frame timings are recorded. It restores the earlier settings and shows the results in Config.
 */
@Composable
fun BenchmarkRunner() {
    val view = LocalView.current
    DisposableEffect(Benchmark.running) {
        view.keepScreenOn = Benchmark.running
        onDispose { view.keepScreenOn = false }
    }
    LaunchedEffect(Benchmark.startToken) {
        if (!Benchmark.running) return@LaunchedEffect
        val savedOff = NavRuntime.mapOff
        val savedThreads = NavRuntime.tileThreads
        val zoom0 = NavRuntime.zoom
        val steps = Benchmark.steps()
        val out = StringBuilder("Map drawing benchmark, ")
            .append(android.os.Build.MODEL).append(", Android ").append(android.os.Build.VERSION.RELEASE)
            .append(", ").append(Runtime.getRuntime().availableProcessors()).append(" cores\n")
            .append(MapStats.header().trimEnd().lines().last()).append("\n")
            .append(RUN_SECONDS.toInt()).append(" s of scripted panning per step, map reloaded with empty tile caches before each\n")
        delay(1200.milliseconds)   // the NAV tab is brought up
        try {
            for ((i, step) in steps.withIndex()) {
                if (Benchmark.cancelled) break
                Benchmark.status = "Step " + (i + 1) + " of " + steps.size + ": " + step.label()
                NavRuntime.mapOff = step.mode == 1
                NavRuntime.tileThreads = step.threads
                NavRuntime.panE = 0.0; NavRuntime.panN = 0.0; NavRuntime.zoom = zoom0
                NavRuntime.benchReload++
                delay(3000.milliseconds)   // the map reloads and settles
                MapStats.clear()
                pan(zoom0)
                out.append("\n== ").append(step.label()).append(" ==\n").append(MapStats.report(withHeader = false))
            }
        } finally {
            NavRuntime.mapOff = savedOff
            NavRuntime.tileThreads = savedThreads
            NavRuntime.panE = 0.0; NavRuntime.panN = 0.0; NavRuntime.zoom = zoom0
            NavRuntime.benchReload++
            Benchmark.report = out.toString() + if (Benchmark.cancelled) "\nCancelled.\n" else ""
            Benchmark.running = false
            NavRuntime.goToTab = 4
        }
    }
}

/** Flicks the map east for [RUN_SECONDS], with a zoom in and out part way, one step per frame. */
private suspend fun pan(zoom0: Float) {
    var last = withFrameNanos { it }
    val t0 = last
    while (!Benchmark.cancelled) {
        val now = withFrameNanos { it }
        val t = (now - t0) / 1e9
        if (t >= RUN_SECONDS) break
        val dt = ((now - last) / 1e9).coerceIn(0.0, 0.1)
        last = now
        val pulse = floor(t / PULSE_SECONDS).toInt()
        val u = (t % PULSE_SECONDS) / PULSE_SECONDS
        val speed = if (u < MOVING_SHARE) PEAK_PX_PER_S * sin(PI * u / MOVING_SHARE).let { it * it } else 0.0
        val angle = Math.toRadians(WOBBLE_DEGREES[pulse % WOBBLE_DEGREES.size])
        val ppm = NavRuntime.viewPpm
        if (ppm > 0f) {
            // A finger drag of (x, y) pixels pans the map by -x / ppm east and y / ppm north; flicking left moves the view east.
            NavRuntime.panE += speed * cos(angle) * dt / ppm
            NavRuntime.panN += speed * sin(angle) * dt / ppm
        }
        // One zoom in over seconds 9 to 10 and back out over 17 to 18.
        val zoomFactor = 1.0 + 0.5 * (smooth((t - 9.0)) - smooth((t - 17.0)))
        NavRuntime.zoom = (zoom0 * zoomFactor).toFloat().coerceAtLeast(NavRuntime.minZoom)
        NavRuntime.mapSync?.invoke()
    }
}

private fun smooth(x: Double): Double { val c = x.coerceIn(0.0, 1.0); return c * c * (3 - 2 * c) }

/** A strip over the map while the benchmark runs; tapping it cancels. */
@Composable
fun BenchmarkBanner(modifier: Modifier = Modifier) {
    if (!Benchmark.running) return
    Box(modifier.padding(12.dp).background(MaterialTheme.colorScheme.background.copy(alpha = 0.92f), RoundedCornerShape(12.dp)).clickable { Benchmark.cancelled = true }.padding(horizontal = 14.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(Benchmark.status + ". Leave the phone alone. Tap here to cancel.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onBackground)
        }
    }
}
