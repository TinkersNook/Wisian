package tinkersnook.wisian

import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Writes one JSON object per line to a new file in [dir], named by UTC start time.
 * Lines are queued and written by a background thread so sensor callbacks never block on disk.
 */
class JsonlLogger(private val dir: File, private val prefix: String = "nav") {
    private val queue = LinkedBlockingQueue<String>()
    private var thread: Thread? = null

    @Volatile
    private var running = false

    /** Creates the file, writes [header] as the first line and starts the writer. */
    fun start(header: JSONObject): File {
        dir.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val file = File(dir, "${prefix}_${stamp.format(Date())}.jsonl")
        queue.clear()
        queue.put(header.toString())
        running = true
        thread = Thread { writeLoop(file) }.also { it.start() }
        return file
    }

    fun log(line: JSONObject) {
        if (running) queue.put(line.toString())
    }

    /** Stops accepting lines, writes what is queued and closes the file. */
    fun stop() {
        running = false
        thread?.join(3000)
        thread = null
    }

    private fun writeLoop(file: File) {
        file.bufferedWriter().use { out ->
            var lastFlush = System.currentTimeMillis()
            while (running || queue.isNotEmpty()) {
                val line = queue.poll(200, TimeUnit.MILLISECONDS)
                if (line != null) {
                    out.write(line)
                    out.newLine()
                }
                val now = System.currentTimeMillis()
                if (now - lastFlush > 1000) {
                    out.flush()
                    lastFlush = now
                }
            }
        }
    }
}
