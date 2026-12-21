package tinkersnook.wisian

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.Executors
import kotlin.math.cos
import kotlin.math.hypot

/**
 * Gets the road name and the map picture ready before the person asks to send their position, so sending is instant.
 * The road comes first (it is quick); the picture follows. Sending never waits for the picture.
 */
object SendPrep {
    /** What is ready for the position at [lat], [lon]. */
    class Ready(
        val lat: Double, val lon: Double, val errM: Int, val at: Long,
        val place: Surroundings.Place? = null,
        val picture: Bitmap? = null, val pictureDone: Boolean = false,
    )

    private const val FRESH_MS = 10 * 60_000L
    private const val SAME_PLACE_M = 40.0
    private const val ROAD_AND_PICTURE_REACH_M = 600.0

    var state by mutableStateOf<Ready?>(null)
        private set

    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "send-prep").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
    @Volatile private var running = false

    private fun near(s: Ready, lat: Double, lon: Double) =
        hypot((s.lat - lat) * 111_320.0, (s.lon - lon) * 111_320.0 * cos(Math.toRadians(lat))) <= SAME_PLACE_M

    /** What is ready for [f], or null when nothing has been prepared for about this place. */
    fun readyFor(f: LocationShare.Fix?): Ready? =
        f?.let { state?.takeIf { s -> near(s, f.lat, f.lon) && System.currentTimeMillis() - s.at < FRESH_MS } }

    /** Starts preparing for [f] unless that is already done or under way. */
    fun ensure(f: LocationShare.Fix) {
        if (readyFor(f) != null || running) return
        running = true
        state = Ready(f.lat, f.lon, f.errM, System.currentTimeMillis())
        worker.execute {
            try {
                val map = MapStore.defaultFile()
                // The ways are read once and used for both the road name and the picture.
                val ways = map?.let { RoadSource.load(it, f.lat, f.lon, ROAD_AND_PICTURE_REACH_M) }
                val place = Surroundings.find(f.lat, f.lon, f.errM, ways)
                val first = state ?: return@execute
                state = Ready(first.lat, first.lon, first.errM, first.at, place)
                val picture = MapPicture.render(f.lat, f.lon, f.errM, place, ways)
                state = Ready(first.lat, first.lon, first.errM, first.at, place, picture, true)
            } finally {
                running = false
            }
        }
    }
}
