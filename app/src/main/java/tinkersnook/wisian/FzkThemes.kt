package tinkersnook.wisian

import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipInputStream

/**
 * The map styles that go with Freizeitkarte maps: a light and a dark theme, fetched once from the Freizeitkarte
 * server and unpacked under files/themes. Without them those maps are drawn with the built-in style.
 */
object FzkThemes {
    const val ROOT = "https://download.freizeitkarte-osm.de/android/latest/"
    private const val LIGHT = "freizeitkarte-v5"
    private const val DARK = "fzk-outdoor-dark-v5"

    private fun dir(): File = File(MapStore.appContext().filesDir, "themes").also { it.mkdirs() }

    /** True for a map file that came from Freizeitkarte. */
    fun isFzk(file: File): Boolean = file.name.startsWith("freizeitkarte_")

    /** The theme file for the light or dark map style, or null while it has not been fetched. */
    fun xml(dark: Boolean): File? {
        val id = if (dark) DARK else LIGHT
        val folder = File(dir(), id)
        val candidates = folder.walkTopDown().filter { it.isFile && it.extension == "xml" && looksLikeTheme(it) }.toList()
        return candidates.firstOrNull { it.nameWithoutExtension.equals(id, true) }
            ?: candidates.minByOrNull { it.path.length }
    }

    private fun looksLikeTheme(f: File): Boolean = runCatching {
        f.inputStream().use { input ->
            val buffer = ByteArray(2048)
            String(buffer, 0, maxOf(0, input.read(buffer)))
        }.contains("<rendertheme")
    }.getOrDefault(false)

    /** Fetches whichever of the two themes is missing. Blocking; returns false if one could not be fetched. */
    fun ensure(): Boolean {
        var ok = true
        for (id in listOf(LIGHT, DARK)) {
            if (xml(id == DARK) != null) continue
            ok = fetch(id) && ok
        }
        return ok
    }

    private fun fetch(id: String): Boolean = try {
        val target = File(dir(), id)
        val temp = File(dir(), "$id.tmp")
        temp.deleteRecursively(); temp.mkdirs()
        val c = SecureNet.open("$ROOT$id.zip")
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        if (c.responseCode != 200) throw java.io.IOException("server said " + c.responseCode)
        ZipInputStream(c.inputStream.buffered()).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                val out = File(temp, e.name)
                if (!out.canonicalPath.startsWith(temp.canonicalPath + File.separator)) continue   // never write outside the folder
                if (e.isDirectory) { out.mkdirs(); continue }
                out.parentFile?.mkdirs()
                FileOutputStream(out).use { zip.copyTo(it) }
            }
        }
        target.deleteRecursively()
        temp.renameTo(target)
    } catch (e: Exception) {
        false
    }
}
