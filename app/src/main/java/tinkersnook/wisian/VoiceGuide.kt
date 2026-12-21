package tinkersnook.wisian

import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import tinkersnook.wisian.engine.Mode
import tinkersnook.wisian.engine.RoutePlan
import tinkersnook.wisian.engine.Router
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Spoken directions: says each turn twice as it comes up (a warning, then the turn), and when a route is found, lost
 * or finished. Speaks only for the travel modes switched on in [NavRuntime.voiceOn]; with no speech engine on the
 * phone it stays silent.
 */
object VoiceGuide {
    private var tts: TextToSpeech? = null
    private var ready = false
    private var failed = false
    private val waiting = ArrayList<String>()
    private var focus: AudioFocusRequest? = null

    private var cueAt = -1.0       // metres along the route where the turn being followed is
    private var stage = 0
    private var quietUntil = 0L    // cue announcements wait until a route announcement has been said

    /** The voices of the speech engine in the phone's language, as (name, label), once the engine is up. */
    var voices by mutableStateOf<List<Pair<String, String>>>(emptyList())
        private set

    private class Reach(val farM: Double, val nearM: Double)

    /** How far ahead of a turn it is announced, by how fast the mode travels. */
    private fun reach(mode: Mode) = when (mode) {
        Mode.FOOT -> Reach(80.0, 25.0)
        Mode.BIKE -> Reach(150.0, 40.0)
        Mode.CAR -> Reach(500.0, 150.0)
        Mode.BUS -> Reach(400.0, 120.0)
        Mode.HORSE -> Reach(100.0, 30.0)
        Mode.TRAIN -> Reach(800.0, 200.0)
    }

    /** Forgets the turn being followed, for a new route. */
    fun reset() { cueAt = -1.0; stage = 0 }

    /** A route has been found. */
    fun routeFound(mode: Mode, distanceM: Double, imperial: Boolean) {
        reset()
        if (!NavRuntime.voiceOn(mode)) return
        val mps = when (mode) { Mode.FOOT -> 1.4; Mode.HORSE -> 1.8; Mode.BIKE -> 4.2; Mode.TRAIN -> 20.0; else -> 9.0 }
        val minutes = (distanceM / mps / 60.0).roundToInt().coerceAtLeast(1)
        quietUntil = System.currentTimeMillis() + 6000
        say("Route found. " + spokenDistance(distanceM, imperial, 10.0) + ", about " + (if (minutes < 90) "$minutes minutes" else "${minutes / 60} hours ${minutes % 60} minutes") + ".")
    }

    /** The traveller has left the route and a new one is being found. */
    fun rerouting(mode: Mode) {
        reset()
        if (NavRuntime.voiceOn(mode)) say("Finding a new route.")
    }

    fun arrived(mode: Mode, name: String) {
        reset()
        if (NavRuntime.voiceOn(mode)) say("You have arrived at $name.")
    }

    /** Called with each new position along the route: speaks the next turn when it is near enough. */
    fun onRoute(mode: Mode, plan: RoutePlan, alongM: Double, imperial: Boolean) {
        if (!NavRuntime.voiceOn(mode)) return
        if (System.currentTimeMillis() < quietUntil) return
        val cue = Router.nextCue(plan, alongM) ?: return
        // The same turn as before unless it has moved by more than the position's wobble.
        val at = alongM + cue.distM
        if (abs(at - cueAt) > 30.0) { cueAt = at; stage = 0 }
        val r = reach(mode)
        val onto = cue.name?.let { " onto $it" } ?: ""
        if (cue.distM <= r.nearM) {
            if (stage < 2) { stage = 2; say(turnWords(cue.turnDeg).replaceFirstChar { it.uppercase() } + onto + ".") }
        } else if (cue.distM <= r.farM && stage < 1) {
            stage = 1
            say("In " + spokenDistance(cue.distM, imperial, 50.0) + ", " + turnWords(cue.turnDeg) + onto + ".")
        }
    }

    private fun turnWords(turn: Double): String = when {
        abs(turn) >= 150 -> "turn around"
        abs(turn) >= 100 -> if (turn > 0) "turn sharp right" else "turn sharp left"
        abs(turn) >= 60 -> if (turn > 0) "turn right" else "turn left"
        else -> if (turn > 0) "bear right" else "bear left"
    }

    /** A distance as it is said: yards or metres to the nearest [step] below a kilometre or mile, then one decimal place. */
    private fun spokenDistance(metres: Double, imperial: Boolean, step: Double): String {
        if (imperial) {
            if (metres < 1000.0) return "${roundTo(metres * 1.0936, step)} yards"
            val miles = metres / 1609.344
            return "%.1f miles".format(java.util.Locale.US, miles)
        }
        if (metres < 1000.0) return "${roundTo(metres, step)} metres"
        return "%.1f kilometres".format(java.util.Locale.US, metres / 1000.0)
    }

    private fun roundTo(v: Double, step: Double) = ((v / step).roundToInt() * step).roundToInt().coerceAtLeast(step.roundToInt())

    /** Speaks [text] now, replacing anything still being said. */
    private fun say(text: String) {
        if (failed) return
        val engine = tts
        if (engine == null) {
            waiting.add(text)
            start()
            return
        }
        if (!ready) { waiting.add(text); return }
        speak(engine, text)
    }

    private fun start() {
        if (tts != null) return
        val context = MapStore.appContext()
        tts = TextToSpeech(context) { status ->
            if (status != TextToSpeech.SUCCESS) { failed = true; waiting.clear(); return@TextToSpeech }
            val engine = tts ?: return@TextToSpeech
            engine.setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
            )
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) { release() }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) { release() }
            })
            ready = true
            listVoices(engine)
            applySettings(engine)
            waiting.lastOrNull()?.let { speak(engine, it) }
            waiting.clear()
        }
    }

    private fun listVoices(engine: TextToSpeech) {
        val language = java.util.Locale.getDefault().language
        val all = runCatching { engine.voices.orEmpty() }.getOrDefault(emptySet())
            .filter { !it.features.orEmpty().contains("notInstalled") }
        val found = all.filter { it.locale.language == language }.ifEmpty { all }
            .sortedWith(compareBy({ it.isNetworkConnectionRequired }, { it.name }))
        voices = found.mapIndexed { i, v ->
            val where = v.locale.country.takeIf { it.isNotEmpty() }?.let { c -> ", $c" } ?: ""
            v.name to "Voice ${i + 1}$where" + if (v.isNetworkConnectionRequired) " (needs internet)" else ""
        }
    }

    /** Applies the speed and pitch; the voice is the phone's own choice. */
    private fun applySettings(engine: TextToSpeech) {
        runCatching {
            engine.setSpeechRate(floatArrayOf(0.8f, 1.0f, 1.3f)[NavRuntime.voiceSpeed.coerceIn(0, 2)])
            engine.setPitch(floatArrayOf(0.75f, 1.0f, 1.25f)[NavRuntime.voicePitch.coerceIn(0, 2)])
        }
    }

    /** Says an example turn with the settings now chosen, whether or not voice is on for the current mode. */
    fun test(imperial: Boolean) {
        say("In " + spokenDistance(300.0, imperial, 50.0) + ", turn left onto Station Road.")
    }

    private fun speak(engine: TextToSpeech, text: String) {
        applySettings(engine)
        val audio = MapStore.appContext().getSystemService(android.content.Context.AUDIO_SERVICE) as AudioManager
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .build()
        focus = request
        runCatching { audio.requestAudioFocus(request) }
        engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "nav")
    }

    /** Hands the audio back so music returns to full volume. */
    private fun release() {
        val request = focus ?: return
        focus = null
        runCatching { (MapStore.appContext().getSystemService(android.content.Context.AUDIO_SERVICE) as AudioManager).abandonAudioFocusRequest(request) }
    }
}
