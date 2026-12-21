package tinkersnook.wisian

import java.net.URL
import java.net.URLDecoder
import kotlin.math.ceil

/** One row of the Mapsforge download listing: a folder to open or a .map file. */
class CatalogueItem(val name: String, val url: String, val isFolder: Boolean, val sizeMb: Int, val sizeLabel: String, val date: String)

/** A map found by crawling a listing: [trail] is the folders it sits in, e.g. "Europe › United Kingdom". */
class IndexedMap(val trail: String, val item: CatalogueItem)

/** Browses the Mapsforge map server (an Apache directory listing) so maps can be picked from a list. */
object MapCatalogue {
    const val ROOT = "https://download.mapsforge.org/maps/v5/"
    private const val HOST = "https://download.mapsforge.org/"
    private const val MIRROR = "https://ftp-stud.hs-esslingen.de/pub/Mirrors/download.mapsforge.org/"

    private val rowPattern = Regex("<tr[^>]*>(.*?)</tr>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val hrefPattern = Regex("<a\\s+href=\"([^\"]+)\"", RegexOption.IGNORE_CASE)
    private val datePattern = Regex("(\\d{4}-\\d{2}-\\d{2}) \\d{2}:\\d{2}")
    private val sizePattern = Regex(">\\s*(\\d+(?:\\.\\d+)?[KMG]?|-)\\s*<")

    /** Folders first, then maps, each by name. Anything else in the listing is ignored. */
    fun parse(html: String, base: String): List<CatalogueItem> {
        val out = ArrayList<CatalogueItem>()
        for (row in rowPattern.findAll(html)) {
            val body = row.groupValues[1]
            val href = hrefPattern.find(body)?.groupValues?.get(1) ?: continue
            if (href.startsWith("?") || href.startsWith("#")) continue
            val full = runCatching { URL(URL(base), href).toString() }.getOrNull() ?: continue
            if (!full.startsWith(base) || full == base) continue   // parent links and other sites
            val isFolder = full.endsWith("/")
            if (!isFolder && !full.endsWith(".map") && !full.endsWith(".map.zip")) continue
            val name = URLDecoder.decode(full.trimEnd('/').substringAfterLast('/'), "UTF-8")
            val size = sizePattern.find(body.substringAfter(datePattern.find(body)?.value ?: ""))?.groupValues?.get(1) ?: "-"
            out.add(CatalogueItem(name, full, isFolder, if (isFolder) 0 else megabytes(size), if (isFolder) "" else size, datePattern.find(body)?.groupValues?.get(1) ?: ""))
        }
        return out.sortedWith(compareByDescending<CatalogueItem> { it.isFolder }.thenBy { it.name })
    }

    /** "1.5G" -> 1536, "323M" -> 323, "4.9M" -> 5. */
    fun megabytes(label: String): Int {
        val n = label.dropLast(1).toDoubleOrNull() ?: return 0
        return when (label.last()) {
            'G' -> (n * 1024).toInt()
            'M' -> ceil(n).toInt()
            'K' -> 1
            else -> 0
        }
    }

    /** "great-britain.map" -> "Great Britain"; "united-kingdom/" -> "United Kingdom". */
    fun pretty(name: String): String {
        if (name.startsWith("freizeitkarte_")) return prettyFreizeitkarte(name.removePrefix("freizeitkarte_").removeSuffix(".zip").removeSuffix(".map"))
        return name.removeSuffix(".map").split('-', '_').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
    }

    private val COUNTRY_CODES = mapOf(
        "alb" to "Albania", "and" to "Andorra", "aut" to "Austria", "bel" to "Belgium", "bgr" to "Bulgaria", "bih" to "Bosnia and Herzegovina",
        "blr" to "Belarus", "che" to "Switzerland", "cyp" to "Cyprus", "cze" to "Czechia", "deu" to "Germany", "dnk" to "Denmark",
        "esp" to "Spain", "est" to "Estonia", "fin" to "Finland", "fra" to "France", "fro" to "Faroe Islands", "gbr" to "Great Britain",
        "grc" to "Greece", "hrv" to "Croatia", "hun" to "Hungary", "imn" to "Isle of Man", "irl" to "Ireland", "isl" to "Iceland",
        "ita" to "Italy", "ltu" to "Lithuania", "lux" to "Luxembourg", "lva" to "Latvia", "mda" to "Moldova", "mkd" to "North Macedonia",
        "mlt" to "Malta", "mne" to "Montenegro", "nld" to "Netherlands", "nor" to "Norway", "pol" to "Poland", "prt" to "Portugal",
        "rou" to "Romania", "srb" to "Serbia", "svk" to "Slovakia", "svn" to "Slovenia", "swe" to "Sweden", "tur" to "Turkey", "ukr" to "Ukraine",
    )

    /** "gbr" -> "Great Britain"; "fra+northeast" -> "France northeast"; "alps_east" -> "Alps east". */
    private fun prettyFreizeitkarte(code: String): String {
        val head = code.substringBefore('+')
        val tail = code.substringAfter('+', "").replace('_', ' ').replace('-', ' ').trim()
        val place = COUNTRY_CODES[head] ?: head.split('_', '-').joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }
        return if (tail.isEmpty()) place else "$place $tail"
    }

    /** The same file on the other of the two servers (main site and mirror), or null for any other address. */
    fun alternate(url: String): String? = when {
        url.startsWith(HOST) -> MIRROR + url.removePrefix(HOST)
        url.startsWith(MIRROR) -> HOST + url.removePrefix(MIRROR)
        else -> null
    }

    /** Big files come from the mirror the Mapsforge site itself points to. */
    fun downloadUrl(url: String): String = if (url.startsWith(HOST)) MIRROR + url.removePrefix(HOST) else url

    /** Why the last listing request failed, for showing to the user. */
    @Volatile var lastError: String = ""

    private fun get(url: String): List<CatalogueItem>? = try {
        val c = SecureNet.open(url)
        c.connectTimeout = 15000
        c.readTimeout = 20000
        if (c.responseCode != 200) {
            lastError = "server said " + c.responseCode
            null
        } else {
            parse(c.inputStream.bufferedReader().use { it.readText() }, url)
        }
    } catch (e: Exception) {
        lastError = SecureNet.explain(e).take(400)
        null
    }

    /**
     * After the lists could not be read, says why as far as it can: first whether the phone is connected at all (no
     * traffic), then whether either map server answers a headers-only request, then whether a neutral site does.
     */
    fun probeOtherSites(): String {
        if (SecureNet.hasConnection() == false) return "Not connected to Wi-Fi or mobile data."
        if (SecureNet.answers(ROOT) || SecureNet.answers(MIRROR + "maps/v5/")) return "The map servers answer now, so the failure may have been temporary. Try again."
        return if (SecureNet.answers("https://example.com/")) "Your connection works, but neither map server answers. They may be down, or something is blocking them."
        else "Connected, but nothing answers. A firewall, VPN or the phone's settings may be blocking the app."
    }

    /** Reads one listing, trying the main site then its mirror; null if neither can be reached. Blocking. */
    fun fetch(url: String): List<CatalogueItem>? =
        get(url) ?: if (url.startsWith(HOST)) get(MIRROR + url.removePrefix(HOST)) else null

    /**
     * Reads every listing under [root] (up to [maxDepth] folders deep) and returns every map found, so a search can
     * cover all regions at once. Blocking: call off the main thread. Cached in [cache] for a week.
     */
    fun crawl(root: String, cache: java.io.File?, maxDepth: Int = 3): List<IndexedMap> {
        readCache(root, cache)?.let { return it }
        val found = java.util.Collections.synchronizedList(ArrayList<IndexedMap>())
        val pool = java.util.concurrent.Executors.newFixedThreadPool(6)
        try {
            var level = listOf(Pair(root, ""))
            repeat(maxDepth) {
                val next = java.util.Collections.synchronizedList(ArrayList<Pair<String, String>>())
                pool.invokeAll(level.map { (url, trail) ->
                    java.util.concurrent.Callable {
                        for (i in fetch(url).orEmpty()) {
                            if (i.isFolder) next.add(Pair(i.url, if (trail.isEmpty()) pretty(i.name) else trail + " › " + pretty(i.name)))
                            else found.add(IndexedMap(trail, i))
                        }
                    }
                })
                level = next
            }
        } finally {
            pool.shutdown()
        }
        val out = found.toList()
        if (out.isNotEmpty()) writeCache(root, cache, out)
        return out
    }

    private fun cacheKey(root: String) = root.hashCode().toString()

    private fun readCache(root: String, cache: java.io.File?): List<IndexedMap>? = runCatching {
        val f = java.io.File(cache ?: return null, "maps-" + cacheKey(root) + ".txt")
        if (!f.isFile || System.currentTimeMillis() - f.lastModified() > 7L * 24 * 3600 * 1000) return null
        f.readLines().mapNotNull { line ->
            val p = line.split("\t")
            if (p.size < 6) null else IndexedMap(p[0], CatalogueItem(p[1], p[2], false, p[4].toIntOrNull() ?: 0, p[3], p[5]))
        }.takeIf { it.isNotEmpty() }
    }.getOrNull()

    private fun writeCache(root: String, cache: java.io.File?, list: List<IndexedMap>) {
        runCatching {
            java.io.File(cache ?: return, "maps-" + cacheKey(root) + ".txt").writeText(
                list.joinToString("\n") { listOf(it.trail, it.item.name, it.item.url, it.item.sizeLabel, it.item.sizeMb, it.item.date).joinToString("\t") },
            )
        }
    }
}
