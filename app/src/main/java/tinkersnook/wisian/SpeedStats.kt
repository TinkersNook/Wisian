package tinkersnook.wisian

import android.annotation.SuppressLint
import android.content.Context
import androidx.core.content.edit
import tinkersnook.wisian.engine.Mode

/** Average moving speed and top speed for each travel mode, kept between runs. */
@SuppressLint("StaticFieldLeak")   // holds only the application context
object SpeedStats {
    private class Stat(var distM: Double = 0.0, var movingS: Double = 0.0, var topMps: Double = 0.0)

    private const val PREFS = "speed_stats"
    private const val MOVING_MPS = 0.5
    private lateinit var app: Context
    private val stats = Mode.entries.associateWith { Stat() }

    /** The fastest believable speed per mode, so one bad GNSS reading cannot set the top speed. */
    private fun cap(m: Mode) = when (m) {
        Mode.FOOT -> 10.0
        Mode.BIKE -> 25.0
        Mode.CAR -> 75.0
        Mode.BUS -> 40.0
        Mode.HORSE -> 20.0
        Mode.TRAIN -> 90.0
    }

    fun load(context: Context) {
        app = context.applicationContext
        val p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        for ((m, s) in stats) {
            s.distM = p.getFloat("dist_" + m.name, 0f).toDouble()
            s.movingS = p.getFloat("time_" + m.name, 0f).toDouble()
            s.topMps = p.getFloat("top_" + m.name, 0f).toDouble()
        }
    }

    /** Adds [dtS] seconds at [mps] to the mode's totals; stops and impossible speeds are ignored. */
    fun update(mode: Mode, mps: Double, dtS: Double) {
        if (mps !in MOVING_MPS..cap(mode)) return
        val s = stats.getValue(mode)
        s.distM += mps * dtS
        s.movingS += dtS
        if (mps > s.topMps) s.topMps = mps
    }

    /** Average speed over moving time, or null before any movement. */
    fun average(mode: Mode): Double? = stats.getValue(mode).let { if (it.movingS < 5.0) null else it.distM / it.movingS }

    fun top(mode: Mode): Double? = stats.getValue(mode).topMps.takeIf { it > 0.0 }

    fun reset(mode: Mode) {
        val s = stats.getValue(mode)
        s.distM = 0.0
        s.movingS = 0.0
        s.topMps = 0.0
        save()
    }

    fun save() {
        if (!::app.isInitialized) return
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
        for ((m, s) in stats) {
                putFloat("dist_" + m.name, s.distM.toFloat()).putFloat("time_" + m.name, s.movingS.toFloat()).putFloat("top_" + m.name, s.topMps.toFloat())
        }
        }
    }
}
