package tinkersnook.wisian.engine

/** Release tags and version names such as "v1.0.1" and "1.0", compared number by number. */
object AppVersion {
    private val lead = Regex("^\\d+(\\.\\d+)*")

    /** The numbers at the start of a tag or version name ("v1.0.1-beta" gives 1, 0, 1); empty when it does not start with a number. */
    fun numbers(text: String): List<Int> {
        val t = text.trim().removePrefix("v").removePrefix("V")
        val m = lead.find(t) ?: return emptyList()
        return m.value.split('.').map { it.toIntOrNull() ?: return emptyList() }
    }

    /** True when [tag] names a higher version than [installed]; false when either has no readable number. */
    fun isNewer(tag: String, installed: String): Boolean {
        val a = numbers(tag)
        val b = numbers(installed)
        if (a.isEmpty() || b.isEmpty()) return false
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /** The release tag in the address a "latest release" download link redirects to (.../releases/download/v1.0.1/Wisian.apk); null for any other address. */
    fun tagFromDownloadAddress(address: String): String? {
        val marker = "/releases/download/"
        val at = address.indexOf(marker)
        if (at < 0) return null
        val tag = address.substring(at + marker.length).substringBefore('/').substringBefore('?')
        return tag.ifEmpty { null }
    }

    /** The tag without a leading "v", for showing to a person. */
    fun display(tag: String): String = tag.trim().removePrefix("v").removePrefix("V")
}
