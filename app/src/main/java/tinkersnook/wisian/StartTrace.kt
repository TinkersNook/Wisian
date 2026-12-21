package tinkersnook.wisian

import android.os.Process
import android.os.SystemClock

/** Times of the last start-up steps, counted from when the system started the app, so a slow start can be traced to a step. */
object StartTrace {
    private val marks = LinkedHashMap<String, Long>()

    /** Records [label] the first time it is reached in this run. */
    @Synchronized fun mark(label: String) {
        if (label !in marks) marks[label] = SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()
    }

    /** "app code 0.4 s · set up 1.2 s · screen drawn 6.8 s · map drawn 7.9 s", or empty before anything is recorded. */
    @Synchronized fun summary(): String =
        marks.entries.joinToString(" · ") { it.key + " " + ((it.value + 50) / 100 / 10.0) + " s" }
}
