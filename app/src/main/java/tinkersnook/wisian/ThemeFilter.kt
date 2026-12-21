package tinkersnook.wisian

import org.mapsforge.map.rendertheme.XmlRenderTheme
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

/**
 * A map style with the symbols for petrol stations and charging points (Fuel Stops) recoloured to the layer colour, using
 * the style's own symbols and places. They also show from zoom 12 and are always drawn rather than dropped when crowded.
 * The built-in styles can also lose their bus stop (1) and station (2) symbols, which the app draws itself above the route lines.
 * Works on the built-in styles and on the Freizeitkarte styles.
 */
object ThemeFilter {
    private val FUEL = setOf("fuel", "charging_station")
    private val BUS = setOf("bus_stop", "bus_station")
    private val RAIL = setOf("station", "halt", "tram_stop", "train_station", "light_rail", "subway")
    private val cache = HashMap<String, ByteArray>()

    /**
     * [base] with the fuel symbols in [fuel] (0 removes them). [key] names the style for keeping the result; [dropTransit] is 1 to drop bus stops, 2 for stations, 3 for both; [themeDir] is
     * the folder of an external style (whose symbols are in it), null for a built-in one. [base] itself when its style
     * cannot be read or has nothing to change.
     */
    fun restyle(base: XmlRenderTheme, key: String, fuel: Int, themeDir: File?, dropTransit: Int): XmlRenderTheme {
        val full = "$key/$fuel/$dropTransit"
        val bytes = synchronized(cache) {
            cache[full] ?: runCatching {
                restyleXml(base.renderThemeAsStream.use { it.readBytes() }, fuel, dropTransit) { path, colour -> recolouredSymbol(path, colour, themeDir) }
            }.getOrNull()?.also { if (cache.size > 12) cache.clear(); cache[full] = it }
        } ?: return base
        return Filtered(base, bytes)
    }

    /**
     * The style [xml] with the fuel symbols changed as described at [restyle]; null when nothing changes. [symbol] gives the
     * file to use for a style symbol path (such as "symbols/transport/fuel.svg") in a colour, or null to keep the symbol.
     */
    fun restyleXml(xml: ByteArray, fuel: Int, dropTransit: Int, symbol: (String, Int) -> String?): ByteArray? {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(ByteArrayInputStream(xml))
        val rules = doc.getElementsByTagName("rule")
        val drop = ArrayList<Element>()
        var changed = false
        for (i in 0 until rules.length) {
            val r = rules.item(i) as Element
            val values = r.getAttribute("v").split('|')
            if ((((dropTransit and 1) != 0 && values.any { it in BUS }) || ((dropTransit and 2) != 0 && values.any { it in RAIL })) && hasSymbol(r)) { drop.add(r); changed = true; continue }
            val keys = r.getAttribute("k").split('|')
            if (("amenity" !in keys && "*" !in keys) || values.none { it in FUEL }) continue
            val symbols = ArrayList<Element>()
            var hasCaption = false
            val kids = r.childNodes
            for (j in 0 until kids.length) {
                val e = kids.item(j) as? Element ?: continue
                if (e.tagName == "symbol") symbols.add(e)
                if (e.tagName == "caption") hasCaption = true
            }
            if (symbols.isEmpty()) continue
            if (fuel == 0) { drop.add(r); changed = true; continue }
            if (fuel == 1) continue
            // Shown from zoom 12 (the rule that adds the name at close range keeps its own zoom).
            if (!hasCaption && (r.getAttribute("zoom-min").toIntOrNull() ?: 0) > 12) { r.setAttribute("zoom-min", "12"); changed = true }
            for (s in symbols) {
                val src = s.getAttribute("src")
                val file = when {
                    src.startsWith("jar:") -> symbol(src.removePrefix("jar:"), fuel)
                    src.startsWith("file:") -> symbol(src.removePrefix("file:").trimStart('/'), fuel)
                    else -> null
                }
                if (file != null) { s.setAttribute("src", "file:$file"); changed = true }
                s.setAttribute("display", "always")
            }
            val caps = r.getElementsByTagName("caption")
            for (c in 0 until caps.length) {
                val cap = caps.item(c) as Element
                if (!cap.getAttribute("stroke").equals("#f1eee9", true)) cap.setAttribute("stroke", hex(fuel))
            }
        }
        if (!changed) return null
        for (r in drop) r.parentNode?.removeChild(r)
        val out = ByteArrayOutputStream()
        TransformerFactory.newInstance().newTransformer().transform(DOMSource(doc), StreamResult(out))
        return out.toByteArray()
    }

    private fun hasSymbol(r: Element): Boolean {
        val kids = r.childNodes
        for (j in 0 until kids.length) if ((kids.item(j) as? Element)?.tagName == "symbol") return true
        return false
    }

    private fun hex(c: Int) = "#%06x".format(c and 0xFFFFFF)

    /** The SVG [text] with every colour but white turned into [colour], and pale ones into a pale shade of it. */
    fun recolourSvg(text: String, colour: Int): String {
        val r = (colour shr 16) and 255; val g = (colour shr 8) and 255; val b = colour and 255
        val pale = "#%02x%02x%02x".format((r + 255 * 3) / 4, (g + 255 * 3) / 4, (b + 255 * 3) / 4)
        return Regex("#[0-9a-fA-F]{6}\b").replace(text) { m ->
            val v = m.value.substring(1).toInt(16)
            val lum = (((v shr 16) and 255) * 299 + ((v shr 8) and 255) * 587 + (v and 255) * 114) / 1000
            when { v == 0xFFFFFF -> m.value; lum > 190 -> pale; else -> hex(colour) }
        }
    }

    /**
     * Writes the style symbol at [path] in [colour] and returns the file's path; null when it cannot be found. The symbol
     * comes from the style's own folder ([themeDir]) or, for a built-in style, from the app's assets.
     */
    private fun recolouredSymbol(path: String, colour: Int, themeDir: File?): String? = runCatching {
        val context = MapStore.appContext()
        val dir = File(context.filesDir, "symbols").also { it.mkdirs() }
        val out = File(dir, (themeDir?.name.orEmpty() + "_" + path.replace('/', '_')).removeSuffix(".svg") + "-" + hex(colour).substring(1) + ".svg")
        if (!out.isFile) {
            val bytes = if (themeDir != null) File(themeDir, path).readBytes() else context.assets.open(path).use { it.readBytes() }
            out.writeText(recolourSvg(bytes.toString(Charsets.UTF_8), colour))
        }
        out.absolutePath
    }.getOrNull()

    private class Filtered(base: XmlRenderTheme, private val bytes: ByteArray) : XmlRenderTheme by base {
        override fun getRenderThemeAsStream(): InputStream = ByteArrayInputStream(bytes)
    }
}
