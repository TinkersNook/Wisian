package tinkersnook.wisian

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * An automatic run of the map drawing test: for each setting the map is reloaded with empty tile caches and moved
 * along the same scripted route, and the frame timings are collected into one report. The route is driven from the
 * NAV screen (see BenchmarkRunner).
 */
object Benchmark {
    class Step(val mode: Int, val threads: Int) {
        fun label(): String = MapStats.names[mode] + if (mode == 0) ", $threads tile threads" else ""
    }

    var running by mutableStateOf(false)
    var status by mutableStateOf("")
    var report by mutableStateOf("")
    var startToken by mutableIntStateOf(0)
    @Volatile var cancelled = false

    /** Live tiles with a range of thread counts for this phone, then no map at all as the baseline. */
    fun steps(): List<Step> {
        val cores = Runtime.getRuntime().availableProcessors()
        val counts = (2..(cores - 1).coerceIn(2, 6)).toList()
        return counts.map { Step(0, it) } + Step(1, 0)
    }

    fun start() {
        if (running) return
        report = ""
        cancelled = false
        running = true
        NavRuntime.goToTab = 0
        startToken++
    }
}
