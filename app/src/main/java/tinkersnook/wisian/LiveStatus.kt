package tinkersnook.wisian

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import tinkersnook.wisian.engine.LineStatus
import tinkersnook.wisian.engine.LineStatusFeed

/**
 * Live London line status (Underground, DLR, Overground, Elizabeth line, trams) from Transport for London, asked for
 * once a minute while a screen is watching and not otherwise. The request carries no position and no identity.
 */
object LiveStatus {
    private const val URL = "https://api.tfl.gov.uk/Line/Mode/tube,dlr,overground,elizabeth-line,tram/Status"
    private const val EVERY_MS = 60_000L
    private const val REFUSED_WAIT_MS = 300_000L
    private const val MAX_FAILS = 3

    /** The lines not running normally, most serious first; empty when all is well or there is no current answer. */
    var troubled by mutableStateOf<List<LineStatus>>(emptyList())
        private set

    /** When [troubled] was last confirmed by TfL, in milliseconds; 0 when there is no current answer. */
    var updatedAt by mutableLongStateOf(0L)
        private set

    private var watchers = 0
    private var thread: Thread? = null

    /** A screen starts showing London status: polling starts with the first and runs until the last stops watching. */
    @Synchronized fun watch() {
        watchers++
        if (thread == null) thread = Thread({ poll() }, "london-status").apply { isDaemon = true; start() }
    }

    @Synchronized fun unwatch() {
        watchers = (watchers - 1).coerceAtLeast(0)
        if (watchers == 0) { thread?.interrupt(); thread = null }
    }

    private fun poll() {
        var fails = 0
        try {
            while (!Thread.currentThread().isInterrupted) {
                var wait = EVERY_MS
                try {
                    val all = fetch()
                    troubled = LineStatusFeed.troubled(all)
                    updatedAt = System.currentTimeMillis()
                    fails = 0
                } catch (e: Refused) {
                    wait = REFUSED_WAIT_MS
                    fails = MAX_FAILS
                } catch (e: InterruptedException) {
                    throw e
                } catch (e: Exception) {
                    fails++
                }
                // Several misses in a row (offline, refused): a status that old is dropped rather than shown.
                if (fails >= MAX_FAILS) { troubled = emptyList(); updatedAt = 0L }
                Thread.sleep(wait)
            }
        } catch (e: InterruptedException) {
            // stopped by the last screen to stop watching
        }
    }

    private class Refused : Exception()

    private fun fetch(): List<LineStatus> {
        val c = SecureNet.open(URL)
        c.connectTimeout = 10_000
        c.readTimeout = 15_000
        c.setRequestProperty("Accept", "application/json")
        try {
            val code = c.responseCode
            if (code == 429 || code == 401 || code == 403) throw Refused()
            if (code != 200) throw java.io.IOException("TfL answered $code")
            val all = LineStatusFeed.parse(c.inputStream.bufferedReader().use { it.readText() })
            if (all.isEmpty()) throw java.io.IOException("TfL status could not be read")
            return all
        } finally {
            c.disconnect()
        }
    }
}
