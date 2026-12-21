package tinkersnook.wisian

import android.content.Context
import androidx.core.content.edit

/**
 * Where the phone was each time it was served by a mast that the shipped mast data (MastData) does not have, learned from good GNSS fixes and kept as a
 * running mean per mast, with no times and no order. It only fills the gap until a shipped update has the mast, and an entry is dropped once it does.
 */
object MastTable {
    data class Entry(val lat: Double, val lon: Double, val n: Int)

    private const val PREFS = "mast_table"
    private const val MAX_WEIGHT = 50   // older fixes fade, so a moved mast or a changed sector is picked up

    /** The network code is left out: masts shared by two networks are reported under either, with the same area and cell. */
    fun key(mcc: String, area: Int, cell: Long) = "$mcc-$area-$cell"

    /** Entries saved by update 94 had the network code in the key; moves them to the new key, keeping the better-sampled one. */
    fun migrate(context: Context) {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        p.edit {
            for ((k, v) in p.all) {
                val parts = k.split("-")
                if (parts.size != 4) continue
                val nk = "${parts[0]}-${parts[2]}-${parts[3]}"
                val moved = parse(v as? String)
                val existing = parse(p.getString(nk, null))
                if (moved != null && (existing == null || moved.n > existing.n)) putString(nk, v as String)
                remove(k)
            }
        }
    }

    fun learn(context: Context, key: String, lat: Double, lon: Double) {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val old = parse(p.getString(key, null))
        val next = if (old == null) Entry(lat, lon, 1) else {
            val w = 1.0 / minOf(old.n + 1, MAX_WEIGHT)
            Entry(old.lat + (lat - old.lat) * w, old.lon + (lon - old.lon) * w, old.n + 1)
        }
        p.edit { putString(key, "${next.lat},${next.lon},${next.n}") }
    }

    fun lookup(context: Context, key: String): Entry? =
        parse(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(key, null))

    /** Drops what was learned for a mast the shipped data now has. */
    fun forget(context: Context, key: String) {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (p.contains(key)) p.edit { remove(key) }
    }

    fun count(context: Context): Int = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all.size

    private fun parse(s: String?): Entry? {
        val f = s?.split(",") ?: return null
        if (f.size != 3) return null
        return runCatching { Entry(f[0].toDouble(), f[1].toDouble(), f[2].toInt()) }.getOrNull()
    }
}
