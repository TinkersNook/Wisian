package tinkersnook.wisian

import android.os.Handler
import android.os.Looper
import android.os.Process

/** Ends the app completely when it is swiped away from recent apps, so nothing is left running in the background. */
object AppExit {
    private const val SETTLE_MS = 500L
    private var pending = false

    /** Stops sharing, then ends the process after a short wait so logs and routes finish writing. */
    fun now() {
        if (pending) return
        pending = true
        runCatching { Share.stop() }
        Handler(Looper.getMainLooper()).postDelayed({ Process.killProcess(Process.myPid()) }, SETTLE_MS)
    }
}
