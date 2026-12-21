package tinkersnook.wisian

import android.content.Context

/** Positions are not kept between runs; this removes any saved by an earlier version. */
object LastPosition {
    fun clear(context: Context) {
        val p = context.getSharedPreferences("last_position", Context.MODE_PRIVATE)
        if (p.all.isNotEmpty()) p.edit().clear().apply()
    }
}
