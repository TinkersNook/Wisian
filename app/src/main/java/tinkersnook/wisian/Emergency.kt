package tinkersnook.wisian

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Distress signal: flashes the screen (face up) or the torch (face down) and sounds a warble. Phone held upright does both.
 * One thread keeps the timing; stop() ends it and it puts the torch, volume and sensor back.
 */
object Emergency {
    /** Alternating on/off lengths in ms, starting with on, then repeating. */
    class Pattern(private val steps: LongArray) {
        private val total = steps.sum()
        fun isOn(t: Long): Boolean {
            var m = t % total
            var on = true
            for (s in steps) { if (m < s) return on; m -= s; on = !on }
            return false
        }

        /** Milliseconds from [t] until the next signal starts (0 while one is on). */
        fun untilOn(t: Long): Long {
            var m = t % total
            var on = true
            for (s in steps) {
                if (m < s) { return if (on) 0 else s - m }
                m -= s; on = !on
            }
            return 0
        }
    }

    /** [signals] signals (each the on/off steps [one], starting and ending on), [gap] ms between them, then [pause] ms before it all starts again. */
    private fun repeated(one: LongArray, signals: Int, gap: Long, pause: Long): Pattern {
        val steps = ArrayList<Long>()
        repeat(signals) { i -> steps.addAll(one.toList()); steps.add(if (i == signals - 1) pause else gap) }
        return Pattern(steps.toLongArray())
    }

    /** Six flashes or tones, 1 s on and 1 s off. */
    private val SIX_ONE = LongArray(11) { 1000L }
    /** S-O-S: three of 0.5 s on / 0.5 s off (1 s after the third), three of 1 s on / 1 s off, three of 0.5 s on / 0.5 s off. */
    private val SOS_ONE = longArrayOf(500, 500, 500, 500, 500, 1000, 1000, 1000, 1000, 1000, 1000, 1000, 500, 500, 500, 500, 500)

    /** The call for help: the signal, ten seconds' wait, the signal again, a minute's wait, and so on. */
    val SIX = repeated(SIX_ONE, 2, 10_000, 60_000)
    val SOS = repeated(SOS_ONE, 2, 10_000, 60_000)
    /** The answer to a call for help: three 0.5 s signals, one a second, then it stops by itself. */
    val THREE = Pattern(longArrayOf(500, 500, 500, 500, 500, 500))
    private const val THREE_MS = 3000L
    /** Strobe: 0.5 s on, 0.5 s off, without a break. */
    val STROBE = Pattern(longArrayOf(500, 500))

    const val UP = 0
    const val DOWN = 1
    const val UPRIGHT = 2

    var running by mutableStateOf(false); private set
    /** The screen should be white now. */
    var screenLit by mutableStateOf(false); private set
    var facing by mutableIntStateOf(UP); private set
    var hasTorch by mutableStateOf(true); private set
    /** Signal for help: the light (screen or torch) on or off, and which pattern: 0 SOS, 1 six flashes, 2 strobe. */
    var lightOn by mutableStateOf(true)
    var flashKind by mutableIntStateOf(1)
    /** Signal for help: the sound on or off, and which: 0 SOS, 1 six blasts, 2 siren. */
    var soundOn by mutableStateOf(true)
    var soundKind by mutableIntStateOf(1)
    /** The signal running: the response (not the call for help), and whether it has light and sound. */
    var replying by mutableStateOf(false); private set
    var runLight by mutableStateOf(true); private set
    /** Seconds until the next signal, while the wait is long enough to need saying (0 otherwise). */
    var nextInSec by mutableIntStateOf(0); private set
    private var runSound = true

    @Volatile private var thread: Thread? = null
    // Written by the sensor callback (main thread), read by the signal thread.
    @Volatile private var raw = UP
    @Volatile private var rawSince = 0L
    @Volatile private var seen = false

    /** Calls for help with what the Light and Sound settings say, or (with [reply]) answers with just the [light] or just the [sound]. */
    fun start(context: Context, reply: Boolean = false, light: Boolean = true, sound: Boolean = true) {
        if (running) return
        replying = reply
        runLight = if (reply) light else lightOn
        runSound = if (reply) sound else soundOn
        val app = context.applicationContext
        running = true
        thread = Thread { run(app) }.apply { isDaemon = true; name = "emergency"; start() }
    }

    fun stop() { running = false }

    private const val RATE = 44100

    private fun run(app: Context) {
        val cm = app.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
        val torchId = runCatching {
            cm?.cameraIdList?.firstOrNull {
                val c = cm.getCameraCharacteristics(it)
                c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true && c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            }
        }.getOrNull()
        hasTorch = torchId != null
        var torch = false
        fun setTorch(on: Boolean) {
            if (on == torch || torchId == null) return
            if (runCatching { cm?.setTorchMode(torchId, on) }.isSuccess) torch = on
        }

        // Orientation from gravity along the screen's normal: positive is screen up. A change counts after a second.
        var stable = UP
        var stableSet = false
        raw = UP; rawSince = SystemClock.elapsedRealtime(); seen = false
        val sm = app.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                val z = e.values[2]
                val r = when { z > 6f -> UP; z < -6f -> DOWN; abs(z) < 4f -> UPRIGHT; else -> raw }
                if (r != raw || !seen) { raw = r; rawSince = SystemClock.elapsedRealtime() }
                seen = true
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sm.registerListener(listener, it, SensorManager.SENSOR_DELAY_NORMAL) }

        val audio = app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val oldVolume = runCatching { audio?.getStreamVolume(AudioManager.STREAM_ALARM) }.getOrNull()
        var track: AudioTrack? = null
        val buf = ShortArray(RATE / 20)
        var gain = 0f
        var phase = 0.0
        var lfo = 0.0
        try {
            val t0 = SystemClock.elapsedRealtime()
            while (running) {
                val now = SystemClock.elapsedRealtime()
                val t = now - t0
                if (!stableSet && seen) { stable = raw; facing = stable; stableSet = true }
                if (raw != stable && now - rawSince >= 1000) { stable = raw; facing = stable }
                val reply = replying
                if (reply && t >= THREE_MS) break
                val pattern = if (reply) THREE else when (flashKind) { 0 -> SOS; 2 -> STROBE; else -> SIX }
                val on = runLight && pattern.isOn(t)
                // A response is always from the torch (a bright screen in the eyes of whoever is looking at you would blind them);
                // a call for help follows the way the phone is turned. Without a torch, the screen.
                screenLit = on && (torchId == null || (!reply && stable != DOWN))
                setTorch(on && torchId != null && (reply || stable != UP))
                nextInSec = if (reply || pattern === STROBE) 0 else ((pattern.untilOn(t) + 999) / 1000).toInt().let { if (it > 2) it else 0 }

                if (runSound) {
                    if (track == null) {
                        // The alarm volume is raised to the maximum while a signal sounds and put back afterwards.
                        runCatching {
                            audio?.let { a -> a.getStreamMaxVolume(AudioManager.STREAM_ALARM).let { m -> a.setStreamVolume(AudioManager.STREAM_ALARM, m, 0) } }
                        }
                        val min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
                        track = runCatching {
                            AudioTrack.Builder()
                                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                                .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                                .setBufferSizeInBytes(maxOf(min, buf.size * 2))
                                .setTransferMode(AudioTrack.MODE_STREAM).build().also { it.play() }
                        }.getOrNull()
                    }
                    val siren = !reply && soundKind == 2
                    val active = siren || (if (reply) THREE else if (soundKind == 1) SIX else SOS).isOn(t)
                    val rate = if (siren) 0.02f else 0.01f   // the blasts start and stop within a millisecond or two, without a click
                    for (i in buf.indices) {
                        gain += ((if (active) 1f else 0f) - gain) * rate
                        val s: Double
                        if (siren) {
                            // The siren warbles fast around 3 kHz, where hearing is most sensitive.
                            lfo += 2 * PI * 8.0 / RATE
                            phase += 2 * PI * (3000 + 500 * sin(lfo)) / RATE
                            s = sin(phase)
                        } else {
                            // The blasts are a hard-edged 3 kHz square tone: the band where hearing is most sensitive, phone speakers are strongest
                            // and wind and traffic noise is weak, and a square wave puts about 2 dB more into the fundamental than a sine of the same peak.
                            phase += 2 * PI * 3000.0 / RATE
                            s = if (sin(phase) >= 0.0) 1.0 else -1.0
                        }
                        buf[i] = (s * gain * 0.9 * Short.MAX_VALUE).toInt().coerceIn(-32768, 32767).toShort()
                    }
                    track?.write(buf, 0, buf.size)  // blocks about 50 ms, which paces the loop
                } else {
                    Thread.sleep(50)
                }
            }
        } finally {
            running = false
            screenLit = false
            nextInSec = 0
            setTorch(false)
            sm?.unregisterListener(listener)
            runCatching { track?.stop(); track?.release() }
            if (oldVolume != null) runCatching { audio?.setStreamVolume(AudioManager.STREAM_ALARM, oldVolume, 0) }
            thread = null
        }
    }
}
