package tinkersnook.wisian

import java.io.IOException

/**
 * A Mapsforge map file on a web server, read with range requests so only the parts that are wanted are downloaded.
 * A server that ignores range requests would send the whole file, so that is detected at the start and refused.
 */
class HttpRangeSource private constructor(private val url: String, override val length: Long) : RangeSource {

    override fun read(pos: Long, len: Int): ByteArray {
        val out = ByteArray(len)
        var got = 0
        while (got < len) {
            var attempt = 0
            while (true) {
                try {
                    got += fetch(pos + got, out, got, len - got)
                    break
                } catch (e: IOException) {
                    if (++attempt >= TRIES) throw e
                    Thread.sleep(500L * attempt)
                }
            }
        }
        return out
    }

    private fun fetch(start: Long, into: ByteArray, at: Int, want: Int): Int {
        val c = SecureNet.open(url)
        var ok = false
        try {
            c.connectTimeout = 15000
            c.readTimeout = 30000
            c.setRequestProperty("Range", "bytes=$start-${start + want - 1}")
            if (c.responseCode != 206) throw IOException("the server answered " + c.responseCode + " to a partial request")
            var n = 0
            c.inputStream.use { input ->
                while (n < want) {
                    val r = input.read(into, at + n, want - n)
                    if (r < 0) break
                    n += r
                }
            }
            if (n == 0) throw IOException("the server sent nothing")
            ok = true
            return n
        } finally {
            if (!ok) c.disconnect()   // a fully read answer leaves the connection free for the next request
        }
    }

    companion object {
        private const val TRIES = 3

        /** Opens the first of [urls] that answers a range request properly. Throws an IOException saying why none did. */
        fun open(urls: List<String>): HttpRangeSource {
            val reasons = ArrayList<String>()
            for (u in urls) {
                try {
                    return probe(u)
                } catch (e: Exception) {
                    reasons.add(hostOf(u) + ": " + (if (e is IOException) e.message else SecureNet.explain(e)))
                }
            }
            throw IOException("no server would send part of the map (" + reasons.joinToString("; ") + ")")
        }

        private fun hostOf(u: String) = u.substringAfter("://").substringBefore('/')

        private fun probe(url: String): HttpRangeSource {
            val c = SecureNet.open(url)
            try {
                c.connectTimeout = 15000
                c.readTimeout = 30000
                c.setRequestProperty("Range", "bytes=0-23")
                val code = c.responseCode
                if (code != 206) throw IOException(if (code == 200) "it does not allow partial downloads" else "it answered $code")
                // "bytes 0-23/123456789": the last number is the file size.
                val total = c.getHeaderField("Content-Range")?.substringAfter('/')?.trim()?.toLongOrNull()
                    ?: throw IOException("it did not say how big the file is")
                c.inputStream.use { it.readBytes() }
                return HttpRangeSource(url, total)
            } finally {
                c.disconnect()
            }
        }
    }
}
