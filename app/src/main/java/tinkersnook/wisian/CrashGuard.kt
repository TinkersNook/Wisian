package tinkersnook.wisian

import android.annotation.SuppressLint
import android.content.Context
import androidx.core.content.edit
import java.io.File

/**
 * Records why the app crashed and detects a launch that did not survive, so a bad saved state (such as a half-finished
 * download) cannot make the app restart in a loop.
 */
@SuppressLint("StaticFieldLeak", "ApplySharedPref")   // holds only the application context; the flags are committed so they survive a crash
object CrashGuard {
    private const val PREFS = "crash_guard"
    private lateinit var app: Context

    /** The stack trace of the last crash, kept in the maps folder so it can also be read from a file manager. */
    private fun file(): File = File(app.getExternalFilesDir(null) ?: app.filesDir, "last-crash.txt")

    fun install(context: Context) {
        app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching {
                file().writeText("Thread " + thread.name + "\n" + e.stackTraceToString().take(6000))
                app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit(commit = true) { putBoolean("crashed", true) }
            }
            previous?.uncaughtException(thread, e)
        }
    }

    /** True if the last run crashed shortly after it started. Clears the flag. */
    fun lastLaunchFailed(): Boolean {
        val p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val failed = p.getBoolean("crashed", false) && p.getBoolean("starting", false)
        p.edit(commit = true) { putBoolean("crashed", false); putBoolean("starting", true) }
        return failed
    }

    /** Called once the app has been running long enough to count as a good start. */
    fun launchSucceeded() {
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putBoolean("starting", false) }
    }

    fun clearLastCrash() { runCatching { file().delete(); stallFile().delete() } }

    private fun stallFile(): File = File(app.getExternalFilesDir(null) ?: app.filesDir, "last-freeze.txt")

    @Volatile private var watchId = 0
    @Volatile private var lastAnswer = 0L

    /**
     * Watches the main thread while the app is on screen: when it has not run for a few seconds, the place it is stuck is
     * written to last-freeze.txt (and rewritten every couple of seconds while the freeze lasts), so a freeze can be traced.
     */
    fun watchMainThread() {
        val id = ++watchId
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        val thread = android.os.Looper.getMainLooper().thread
        lastAnswer = android.os.SystemClock.uptimeMillis()
        Thread({
            val asked = java.util.concurrent.atomic.AtomicBoolean(false)
            while (watchId == id) {
                if (asked.compareAndSet(false, true)) main.post { lastAnswer = android.os.SystemClock.uptimeMillis(); asked.set(false) }
                val stuck = android.os.SystemClock.uptimeMillis() - lastAnswer
                if (stuck >= STALL_MS) {
                    runCatching {
                        stallFile().writeText("Main thread stuck for " + stuck / 1000 + " s at:\n" + thread.stackTrace.take(40).joinToString("\n") { "  at $it" })
                    }
                }
                try { Thread.sleep(if (stuck >= STALL_MS) 2000L else 1000L) } catch (_: InterruptedException) { break }
            }
        }, "freeze-watch").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }

    fun stopWatching() { watchId++ }

    private const val STALL_MS = 3000L

    /** Where the main thread was stuck the last time the app froze, for showing on screen, or empty. */
    fun lastFreeze(): String = runCatching { stallFile().takeIf { it.exists() }?.readText() ?: "" }.getOrDefault("")

    /** First lines of the last crash for showing on screen, or empty. */
    fun lastCrashSummary(): String =
        runCatching { file().takeIf { it.exists() }?.readLines()?.take(6)?.joinToString("\n") ?: "" }.getOrDefault("")
}
