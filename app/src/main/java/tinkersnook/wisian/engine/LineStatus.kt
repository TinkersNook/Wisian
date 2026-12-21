package tinkersnook.wisian.engine

/** One London line's current status from Transport for London's line status feed. */
class LineStatus(val id: String, val name: String, val mode: String, val severity: Int, val text: String, val reason: String) {
    /** The line as a traveller says it: "Piccadilly line", "DLR", "Tram". */
    val label: String
        get() = if (name.contains("line", true) || name.equals("DLR", true) || name.contains("tram", true)) name else "$name line"
}

/** Reads TfL's line status feed and picks out the lines that are not running normally. Pure data, no Android. */
object LineStatusFeed {
    /** Severity levels that need no mention: Good Service, No Issues, Information. */
    private val QUIET = setOf(10, 18, 19)

    /** Severity levels from the most to the least serious, so the worst problem on a line leads. */
    private val ORDER = listOf(1, 2, 20, 16, 3, 6, 5, 11, 7, 15, 0, 9, 17, 14, 12, 8, 13, 4)

    private fun rank(severity: Int): Int = ORDER.indexOf(severity).let { if (it < 0) ORDER.size else it }

    /** Every line in [json] with its worst status; an empty list when the text is not the feed. */
    fun parse(json: String): List<LineStatus> {
        val root = runCatching { Json(json).value() }.getOrNull() as? List<*> ?: return emptyList()
        val out = ArrayList<LineStatus>()
        for (line in root) {
            val m = line as? Map<*, *> ?: continue
            val id = m["id"] as? String ?: continue
            val statuses = (m["lineStatuses"] as? List<*>)?.mapNotNull { it as? Map<*, *> } ?: continue
            val worst = statuses.minByOrNull { rank((it["statusSeverity"] as? Double)?.toInt() ?: 10) } ?: continue
            val sev = (worst["statusSeverity"] as? Double)?.toInt() ?: continue
            out.add(LineStatus(id, m["name"] as? String ?: id, m["modeName"] as? String ?: "", sev, worst["statusSeverityDescription"] as? String ?: "", (worst["reason"] as? String ?: "").trim()))
        }
        return out
    }

    /** The lines of [all] with a problem, the most serious first. */
    fun troubled(all: List<LineStatus>): List<LineStatus> =
        all.filter { it.severity !in QUIET }.sortedWith(compareBy({ rank(it.severity) }, { it.name }))

    /** Whether a point lies within Greater London, to the nearest few miles. */
    fun inLondon(lat: Double, lon: Double): Boolean = lat in 51.28..51.70 && lon in -0.52..0.33

    /** A small reader for JSON text: objects, arrays, strings, numbers (as Double), true, false and null. */
    private class Json(private val s: String) {
        private var i = 0

        fun value(): Any? {
            skip()
            return when (val c = s[i]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> str()
                't' -> { i += 4; true }
                'f' -> { i += 5; false }
                'n' -> { i += 4; null }
                else -> if (c == '-' || c.isDigit()) num() else error("unexpected $c")
            }
        }

        private fun skip() { while (i < s.length && s[i].isWhitespace()) i++ }

        private fun obj(): Map<String, Any?> {
            val m = HashMap<String, Any?>()
            i++; skip()
            if (s[i] == '}') { i++; return m }
            while (true) {
                skip(); val k = str(); skip()
                check(s[i++] == ':')
                m[k] = value(); skip()
                if (s[i] == ',') { i++; continue }
                check(s[i++] == '}'); return m
            }
        }

        private fun arr(): List<Any?> {
            val l = ArrayList<Any?>()
            i++; skip()
            if (s[i] == ']') { i++; return l }
            while (true) {
                l.add(value()); skip()
                if (s[i] == ',') { i++; continue }
                check(s[i++] == ']'); return l
            }
        }

        private fun str(): String {
            check(s[i++] == '"')
            val b = StringBuilder()
            while (s[i] != '"') {
                var c = s[i++]
                if (c == '\\') {
                    c = s[i++]
                    when (c) {
                        'n' -> b.append('\n'); 't' -> b.append('\t'); 'r' -> b.append('\r'); 'b' -> b.append('\b'); 'f' -> b.append('\u000c')
                        'u' -> { b.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                        else -> b.append(c)
                    }
                } else b.append(c)
            }
            i++
            return b.toString()
        }

        private fun num(): Double {
            val st = i
            while (i < s.length && (s[i].isDigit() || s[i] in "+-.eE")) i++
            return s.substring(st, i).toDouble()
        }
    }
}
