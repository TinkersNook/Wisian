package tinkersnook.wisian

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Saving the bus and train data on the phone as one zip, and putting such a zip back, so it can be backed up or passed
 * to another phone the way maps can. The data sits beside the maps: each map's bus stops, bus routes and railway files,
 * and the national railway and timetable files. File work: call off the main thread.
 */
object DataShare {
    private const val MAX_ENTRY = 300L * 1024 * 1024

    /** True for a file name that is bus or train data (and so is saved and accepted back). */
    fun isData(name: String): Boolean =
        !name.contains('/') && !name.contains('\\') && !name.startsWith(".") &&
            (name.endsWith(".bus") || name.endsWith(".bus.lines") || name.endsWith(".bus.routes") || name.endsWith(".bus.times") ||
                name.contains(".rail.") || name.endsWith(".rail") || name.startsWith("national.rail."))

    /** True for a bus data file: a map's stops, routes or route lines. Everything else that [isData] accepts is train data. */
    fun isBus(name: String): Boolean = isData(name) && (name.endsWith(".bus") || name.endsWith(".bus.lines") || name.endsWith(".bus.routes") || name.endsWith(".bus.times"))

    /** The bus and train files in [dir]. */
    fun files(dir: File): List<File> = dir.listFiles { f -> f.isFile && isData(f.name) }?.sortedBy { it.name } ?: emptyList()

    /** Only the bus data files in [dir]. */
    fun busFiles(dir: File): List<File> = files(dir).filter { isBus(it.name) }

    /** Only the train data files in [dir] (railway, stations, timetable, tunnels). */
    fun trainFiles(dir: File): List<File> = files(dir).filter { !isBus(it.name) }

    /** Writes every data file in [dir] to [out] as a zip; returns how many files went in. */
    fun export(dir: File, out: OutputStream): Int {
        var n = 0
        ZipOutputStream(out.buffered()).use { zip ->
            for (f in files(dir)) {
                zip.putNextEntry(ZipEntry(f.name).also { it.time = f.lastModified() })
                f.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
                n++
            }
        }
        return n
    }

    /** Puts the data files from the zip in [input] into [dir], replacing those with the same name; anything else in the zip is ignored. Returns how many files were put in. */
    fun import(dir: File, input: InputStream): Int {
        var n = 0
        ZipInputStream(input.buffered()).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                if (e.isDirectory || !isData(e.name)) continue
                val tmp = File(dir, e.name + ".part")
                var size = 0L
                tmp.outputStream().use { o ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val r = zip.read(buf)
                        if (r < 0) break
                        size += r
                        if (size > MAX_ENTRY) { tmp.delete(); throw java.io.IOException("a file in the zip is too large") }
                        o.write(buf, 0, r)
                    }
                }
                val dest = File(dir, e.name)
                if (!tmp.renameTo(dest)) { dest.delete(); tmp.renameTo(dest) }
                if (e.time > 0) dest.setLastModified(e.time)
                n++
            }
        }
        return n
    }
}
