package tinkersnook.wisian

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import androidx.core.content.edit
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt
import tinkersnook.wisian.engine.Mode
import tinkersnook.wisian.engine.NavCore
import tinkersnook.wisian.engine.NavState
import tinkersnook.wisian.engine.OffsetSource
import tinkersnook.wisian.engine.SensorKind
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executor

/**
 * Reads the phone's sensors and GNSS on a background thread, feeds the position engine,
 * and (when logging is on) writes every sample to a JSONL file.
 *
 * All timestamps use the elapsed-realtime clock, so sensor and GNSS lines line up.
 */
class NavService : Service() {

    companion object {
        @Volatile
        var instance: NavService? = null

        private const val CHANNEL_ID = "nav_sensing"
        private const val NOTIFICATION_ID = 1
        const val ACTION_BROADCAST_TICK = "tinkersnook.wisian.BROADCAST_TICK"
        private const val ACTION_STOP_BROADCAST = "tinkersnook.wisian.STOP_BROADCAST"
        private const val IMU_PERIOD_US = 20_000       // 50 Hz
        private const val MAG_PERIOD_US = 50_000       // 20 Hz
        private const val BARO_PERIOD_US = 200_000     // 5 Hz
        // Slower rates while the phone has rested for STILL_AFTER_MS; the accelerometer stays at full rate to catch the first movement.
        private const val IMU_SLOW_US = 100_000        // gyroscope 10 Hz
        private const val MAG_SLOW_US = 200_000        // 5 Hz
        private const val BARO_SLOW_US = 1_000_000     // 1 Hz
        private const val STILL_AFTER_MS = 10_000L
        private const val MOVE_GYRO_RADS = 0.08        // turning faster than this counts as movement
        private const val MOVE_ACCEL_STD = 0.35        // spread of acceleration size (m/s²), loose as some phones are noisy at rest
        private const val WAKE_ACCEL_JUMP = 1.2        // one reading this far from the resting level wakes at once
        private const val MOVE_SPEED_MS = 0.3
        private const val PUBLISH_MS = 200L
        private const val HIDDEN_PUBLISH_STEPS = 5   // off screen: one run a second
        private const val BATTERY_LOG_EVERY_N_PUBLISHES = 1500   // about every 5 minutes
        private const val ESTIMATE_LOG_EVERY_N_PUBLISHES = 50   // about every 10 s while recording
        private const val AUTO_START_RETRIES = 5
        private val AUTO_START_DELAYS_MS = longArrayOf(1000L, 2000L, 4000L, 8000L, 15000L, 30000L)
        private const val CELL_EVERY_MS = 5000L
        private const val LOCATE_WATCH_MS = 5000L
        private const val LOCATE_MAX_MS = 92_000L
        private const val ROAD_RADIUS_M = 1500.0
        private const val ROAD_RELOAD_M = 500.0
        private const val CELL_MIN_ACCURACY_M = 150f   // network fixes finer than this are Wi-Fi based, which is not used
        private const val FRESH_FIX_MAX_AGE_S = 20.0   // a satellite or mast position older than this is not used by the target button
        private const val REMEMBERED_MAX_AGE_S = 600.0   // a remembered network position older than this is not used to start
        private const val START_NETWORK_MAX_M = 3000.0 // the roughest network position a first start may use
        private const val START_DELAY_MS = 1500L
        private const val SAVE_EVERY_N_PUBLISHES = 150   // about every 30 seconds
        private const val SAVE_POSITION_EVERY_N_PUBLISHES = 75   // about every 15 seconds
        private const val SAVE_POSITION_MAX_ERR_M = 200.0
        private const val LEARN_MAST_EVERY_N_PUBLISHES = 100
        private const val MAST_CHECK_EVERY_N_PUBLISHES = 25
        private const val DECLINATION_EVERY_N_PUBLISHES = 50   // about every 20 seconds
        private const val LEARN_MAST_MAX_ERR_M = 30.0
        private const val MAST_FAR_MIN_M = 20_000.0
        private const val START_FROM_MAST_ERR_M = 500.0   // the doubt when starting from a mast's remembered position
        private const val TRACK_EVERY_N_PUBLISHES = 5    // about once a second
        private const val LOG_MAST_EVERY_MS = 5000L
        private const val LOG_SATS_EVERY_MS = 2000L
        private const val LOG_SENSOR_US = 100_000   // 10 a second
        private val LOG_ONLY_SENSORS = listOf(
            Sensor.TYPE_ROTATION_VECTOR to "rot", Sensor.TYPE_GRAVITY to "grav",
            Sensor.TYPE_LIGHT to "light", Sensor.TYPE_PROXIMITY to "prox",
            Sensor.TYPE_STEP_DETECTOR to "step", Sensor.TYPE_STEP_COUNTER to "stepcount",   // need the physical activity permission
        )
    }

    private val core = NavCore(Mode.CAR)
    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    private lateinit var sensorManager: SensorManager
    private lateinit var locationManager: LocationManager
    private val gnssExecutor = Executor { handler.post(it) }

    @Volatile
    private var logger: JsonlLogger? = null
    @Volatile
    private var simUntilMs = 0L        // GNSS is hidden from the engine until then; Long.MAX_VALUE means until switched on
    private var cellOffUntilMs = 0L    // same for mobile-network fixes

    // Ways of the default map around the position, for map matching; reloaded after moving ROAD_RELOAD_M.
    private val roadExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var roadLoading = false
    private var roadKey = ""
    private var roadLat = Double.NaN
    private var roadLon = Double.NaN
    private var started = false
    private var lastAccel: DoubleArray? = null
    private var lastLocation: Location? = null
    private var lastNetworkFix: Location? = null
    private var satsUsed = 0
    private var gnssCallback: GnssStatus.Callback? = null
    private var locationGranted = false
    private var gpsOn = false
    private var netOn = false
    private var modeReceiver: android.content.BroadcastReceiver? = null
    private var slowRates = false
    private var lastMoveMs = 0L
    private var gyroPeak = 0.0       // largest turn rate since the last check
    private var accelMean = 9.81
    private var accelVar = 0.0
    private var lastLoggedState: NavState? = null
    private val advisor by lazy { tinkersnook.wisian.engine.ModeAdvisor(NavRuntime.selectedMode) }
    private var lastSatsLogMs = 0L
    private var lastMastWhere = ""
    private var publishCount = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        thread = HandlerThread("nav-sensors").also { it.start() }
        handler = Handler(thread.looper)
        sensorManager = getSystemService(SENSOR_SERVICE) as SensorManager
        locationManager = getSystemService(LOCATION_SERVICE) as LocationManager
        SensorKind.entries.forEach {
            core.use[it] = NavRuntime.useSensor[it] ?: true
        }
        SpeedStats.load(applicationContext)
        MastTable.migrate(applicationContext)
        core.mode = NavRuntime.selectedMode
        core.recalThresholdM = NavRuntime.recalThresholdM
        core.stepLengthM = NavRuntime.stepLengthM
        val saved = getSharedPreferences("settings", MODE_PRIVATE)
        core.restoreLearnedStepLengths(
            doubleArrayOf(
                saved.getFloat("step_slow", -1f).toDouble(),
                saved.getFloat("step_medium", -1f).toDouble(),
                saved.getFloat("step_fast", -1f).toDouble(),
            )
        )
        core.restoreLearnedStepLengths(
            doubleArrayOf(
                saved.getFloat("horse_step_slow", -1f).toDouble(),
                saved.getFloat("horse_step_medium", -1f).toDouble(),
                saved.getFloat("horse_step_fast", -1f).toDouble(),
            ), horse = true
        )
        core.restoreVibrationTable(textToDoubles(saved.getString("vib_centres", null)), textToDoubles(saved.getString("vib_speeds", null)))
        for (m in Mode.entries) {
            saved.getString("speed_scale_" + m.name, null)?.split(",")?.mapNotNull { it.toDoubleOrNull() }
                ?.takeIf { it.size == 2 }?.let { core.restoreSpeedScale(m, it[0], it[1]) }
            for (src in OffsetSource.entries) {
                val key = "mount_offset_" + m.name + "_" + src.name
                if (saved.contains(key)) core.restoreMountOffset(m, src, saved.getFloat(key, 0f).toDouble())
            }
        }
        Replayer.seedTable = textToDoubles(saved.getString("vib_centres", null)).takeIf { it.isNotEmpty() }
            ?.let { Pair(it, textToDoubles(saved.getString("vib_speeds", null))) }
        LastPosition.clear(applicationContext)
        autoStartAttempt(0)
    }

    /** On launch, takes a position from the shipped or learned data for the mast without a tap; retries while the phone reads its mast. */
    private fun autoStartAttempt(n: Int) {
        handler.postDelayed({
            if (core.isStarted || NavRuntime.pendingStart != null) return@postDelayed
            if (startFromRememberedMast()) return@postDelayed
            if (n < AUTO_START_RETRIES) autoStartAttempt(n + 1)
        }, AUTO_START_DELAYS_MS[n.coerceAtMost(AUTO_START_DELAYS_MS.size - 1)])
    }

    private fun doublesToText(v: DoubleArray) = v.joinToString(",") { "%.4f".format(Locale.US, it) }
    private fun textToDoubles(t: String?) = (t ?: "").split(",").mapNotNull { it.trim().toDoubleOrNull() }.toDoubleArray()

    /** Remember the step lengths learned so far, so the next walk starts from them. */
    private fun saveLearnedSteps() {
        val l = core.learnedStepLengths()
        fun v(x: Double) = if (x.isNaN()) -1f else x.toFloat()
        val h = core.learnedStepLengths(horse = true)
        getSharedPreferences("settings", MODE_PRIVATE).edit {
            putFloat("step_slow", v(l[0])); putFloat("step_medium", v(l[1])); putFloat("step_fast", v(l[2]))
            putFloat("horse_step_slow", v(h[0])); putFloat("horse_step_medium", v(h[1])); putFloat("horse_step_fast", v(h[2]))
            for ((m, s) in core.speedScaleState()) putString("speed_scale_" + m.name, String.format(Locale.US, "%.4f,%.4f", s.first, s.second))
            for ((k, deg) in core.mountOffsetState()) putFloat("mount_offset_" + k.first.name + "_" + k.second.name, deg.toFloat())
        }
        core.vibrationTable()?.let { (c, s) ->
            getSharedPreferences("settings", MODE_PRIVATE).edit {
                putString("vib_centres", doublesToText(c)); putString("vib_speeds", doublesToText(s))
            }
            Replayer.seedTable = Pair(c, s)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startInForeground()
        if (intent?.action == ACTION_BROADCAST_TICK) Handler(mainLooper).post { Nearby.onAlarm() }
        if (intent?.action == ACTION_STOP_BROADCAST) Handler(mainLooper).post { Nearby.stopBroadcast() }
        if (!started) {
            started = true
            NavRuntime.clearTrack()
            NavRuntime.markText = ""
            NavRuntime.markCount = 0
            handler.post {
                registerListeners()
                handler.post(publisher)
                // Wait a moment so the phone's motion window has filled, which lets a still start rate A.
                handler.postDelayed({ applyPendingStart() }, START_DELAY_MS)
            }
            NavRuntime.running = true
        }
        return START_NOT_STICKY
    }

    private fun startInForeground() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Navigation sensing", NotificationManager.IMPORTANCE_LOW)
        )
        startForeground(NOTIFICATION_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
    }

    private fun buildNotification(): Notification {
        val b = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setOngoing(true)
            .setContentIntent(android.app.PendingIntent.getActivity(
                this, 0, packageManager.getLaunchIntentForPackage(packageName), android.app.PendingIntent.FLAG_IMMUTABLE))
        if (Nearby.broadcasting) {
            val stop = android.app.PendingIntent.getService(
                this, 1, Intent(this, NavService::class.java).setAction(ACTION_STOP_BROADCAST), android.app.PendingIntent.FLAG_IMMUTABLE)
            b.setContentTitle("Broadcasting your position")
                .setContentText("Phones nearby can see where you are")
                .addAction(Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel), "Stop", stop).build())
        } else {
            b.setContentTitle("Navigation sensors running").setContentText("Reading motion and satellite data")
        }
        return b.build()
    }

    /** Updates the notification when a broadcast starts. */
    fun refreshNotification() {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification())
    }

    /** A broadcast has ended: the notification reverts, and the service stops if it was only kept alive for the broadcast. */
    fun broadcastEnded() {
        refreshNotification()
        if (NavRuntime.pauseInBackground && !Nearby.appVisible) stopSelf()
    }

    // ---- registration --------------------------------------------------
    @SuppressLint("MissingPermission")
    private fun registerListeners() {
        val present = mutableListOf<String>()
        fun register(type: Int, label: String, periodUs: Int) {
            val sensor = sensorManager.getDefaultSensor(type)
            if (sensor == null) {
                present.add("$label: not present")
            } else {
                sensorManager.registerListener(sensorListener, sensor, periodUs, handler)
                present.add("$label: ${sensor.name}")
            }
        }
        register(Sensor.TYPE_ACCELEROMETER, "Accelerometer", IMU_PERIOD_US)
        register(Sensor.TYPE_GYROSCOPE, "Gyroscope", IMU_PERIOD_US)
        register(Sensor.TYPE_MAGNETIC_FIELD, "Magnetometer", MAG_PERIOD_US)
        register(Sensor.TYPE_PRESSURE, "Barometer", BARO_PERIOD_US)
        NavRuntime.sensorsPresent = present.joinToString("\n")

        val granted = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        locationGranted = granted
        lastMoveMs = nowMs()
        if (granted) {
            syncProviders()
            if (modeReceiver == null) watchLocationSwitch()
            val callback = object : GnssStatus.Callback() {
                override fun onSatelliteStatusChanged(status: GnssStatus) {
                    var used = 0
                    val counts = sortedMapOf<String, Int>()
                    for (i in 0 until status.satelliteCount) {
                        if (status.usedInFix(i)) {
                            used++
                            val name = constellationName(status.getConstellationType(i))
                            counts[name] = (counts[name] ?: 0) + 1
                        }
                    }
                    satsUsed = used
                    NavRuntime.satsUsed = used
                    NavRuntime.constellations = counts.entries.joinToString("   ") { "${it.key} ${it.value}" }
                    logSatellites(status)
                }
            }
            gnssCallback = callback
            locationManager.registerGnssStatusCallback(gnssExecutor, callback)
        } else {
            NavRuntime.message = "Location permission missing: no satellite data."
        }
    }

    private fun constellationName(type: Int) = when (type) {
        GnssStatus.CONSTELLATION_GPS -> "GPS"
        GnssStatus.CONSTELLATION_GLONASS -> "GLONASS"
        GnssStatus.CONSTELLATION_GALILEO -> "Galileo"
        GnssStatus.CONSTELLATION_BEIDOU -> "BeiDou"
        GnssStatus.CONSTELLATION_QZSS -> "QZSS"
        GnssStatus.CONSTELLATION_SBAS -> "SBAS"
        else -> "Other"
    }

    // ---- callbacks (all run on the nav-sensors thread) -------------------
    private val sensorListener = object : SensorEventListener {
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
            if (sensor?.type == Sensor.TYPE_MAGNETIC_FIELD) {
                NavRuntime.compassNeedsCalibration = accuracy <= SensorManager.SENSOR_STATUS_ACCURACY_LOW
                logEvent("mag_accuracy", accuracy)
            }
        }

        override fun onSensorChanged(e: SensorEvent) {
            val t = e.timestamp / 1e9
            val ms = e.timestamp / 1_000_000L
            val v = e.values
            when (e.sensor.type) {
                Sensor.TYPE_ACCELEROMETER -> {
                    lastAccel = doubleArrayOf(v[0].toDouble(), v[1].toDouble(), v[2].toDouble())
                    val size = sqrt((v[0] * v[0] + v[1] * v[1] + v[2] * v[2]).toDouble())
                    val off = size - accelMean
                    accelMean += 0.02 * off
                    accelVar += 0.02 * (off * off - accelVar)
                    if (slowRates && abs(off) > WAKE_ACCEL_JUMP) { lastMoveMs = nowMs(); setSlowRates(false) }
                }
                Sensor.TYPE_GYROSCOPE -> {
                    val a = lastAccel ?: return
                    val g = doubleArrayOf(v[0].toDouble(), v[1].toDouble(), v[2].toDouble())
                    gyroPeak = maxOf(gyroPeak, sqrt(g[0] * g[0] + g[1] * g[1] + g[2] * g[2]))
                    NavRuntime.liveAccel = a
                    NavRuntime.liveGyro = g
                    core.updateImu(t, a, g)
                    advisor.accel(t, a)
                    log {
                        JSONObject().put("t", ms).put("k", "imu").put("a", array(a, 1000.0)).put("g", array(g, 10000.0))
                    }
                }
                Sensor.TYPE_MAGNETIC_FIELD -> {
                    val m = doubleArrayOf(v[0].toDouble(), v[1].toDouble(), v[2].toDouble())
                    NavRuntime.liveMag = m
                    core.updateMag(t, m)
                    NavRuntime.mountOffsetDeg = core.mountOffsetDeg?.roundToInt()
                    log { JSONObject().put("t", ms).put("k", "mag").put("m", array(m, 100.0)) }
                }
                Sensor.TYPE_PRESSURE -> {
                    val pascals = v[0] * 100.0
                    NavRuntime.livePressureHpa = v[0].toDouble()
                    core.updateBaro(t, pascals)
                    log { JSONObject().put("t", ms).put("k", "baro").put("p", pascals) }
                }
            }
        }
    }

    private val locationListener = LocationListener { location ->
        lastLocation = location
        val t = location.elapsedRealtimeNanos / 1e9
        val ms = location.elapsedRealtimeNanos / 1_000_000L
        val accuracy = if (location.hasAccuracy()) location.accuracy.toDouble() else 99.0
        val speed = if (location.hasSpeed()) location.speed.toDouble() else 0.0
        val course = if (location.hasBearing()) location.bearing.toDouble() else 0.0
        if (!core.isStarted && core.use[SensorKind.GNSS] == true && nowMs() >= simUntilMs && NavCore.canConfirmFromGnss(satsUsed, accuracy, true)) {
            // No position yet: take it from the first good GNSS fix.
            val heading = if (location.hasBearing() && speed >= 2.0) course else null
            val confidence = maxOf(3.0, accuracy)
            core.setPosition(t, location.latitude, location.longitude, confidence, heading)
            logEvent(
                "position_reset",
                JSONObject().put("lat", location.latitude).put("lon", location.longitude)
                    .put("confM", confidence).put("heading", heading ?: JSONObject.NULL).put("source", "gnss")
            )
        }
        val simulated = nowMs() < simUntilMs
        if (!simulated) {
            val used = core.updateGnss(t, location.latitude, location.longitude, satsUsed, accuracy, speed, course, true)
            logDecision("gnss", ms, satsUsed, accuracy, used)
        }
        NavRuntime.accuracyM = accuracy
        if (!simulated && location.hasSpeed() && satsUsed >= 4 && accuracy <= 30.0) {
            val before = advisor.suggestion
            advisor.fix(t, speed)
            if (advisor.suggestion != before) noteSuggestion()
        }
        log {
            // During a simulated outage the real fix is still logged, flagged "sim", as ground truth.
            JSONObject().put("t", ms).put("k", "gnss")
                .put("lat", location.latitude).put("lon", location.longitude)
                .put("sats", satsUsed).put("acc", accuracy)
                .put("spd", speed).put("crs", course).put("valid", 1)
                .put("alt", if (location.hasAltitude()) location.altitude else JSONObject.NULL)
                .put("vacc", if (location.hasVerticalAccuracy()) location.verticalAccuracyMeters.toDouble() else JSONObject.NULL)
                .put("sacc", if (location.hasSpeedAccuracy()) location.speedAccuracyMetersPerSecond.toDouble() else JSONObject.NULL)
                .put("bacc", if (location.hasBearingAccuracy()) location.bearingAccuracyDegrees.toDouble() else JSONObject.NULL)
                .apply { if (simulated) put("sim", 1) }
        }
    }

    /**
     * Mobile-network positions, the fallback when GNSS is out. Android blends towers with Wi-Fi in this provider and
     * cannot be asked for towers alone, so only fixes as rough as a tower gives are used.
     */
    private val networkListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            if (location.hasAccuracy()) {
                NavRuntime.netAccM = location.accuracy.toDouble()
                NavRuntime.netAtMs = SystemClock.uptimeMillis()
            }
            if (location.hasAccuracy()) lastNetworkFix = location
            val line = JSONObject().put("t", location.elapsedRealtimeNanos / 1_000_000L).put("k", "net")
                .put("lat", location.latitude).put("lon", location.longitude)
                .put("acc", if (location.hasAccuracy()) location.accuracy.toDouble() else JSONObject.NULL)
                .put("provider", location.provider ?: "")
                .put("ageS", (SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos) / 1e9)
            logger?.log(line)
            locateLog?.log(line)
            startFromNetwork(location)
            if (!location.hasAccuracy() || location.accuracy < CELL_MIN_ACCURACY_M) return
            val t = location.elapsedRealtimeNanos / 1e9
            val accuracy = location.accuracy.toDouble()
            val masked = nowMs() < cellOffUntilMs
            if (!masked) {
                val used = core.updateCoarseFix(t, location.latitude, location.longitude, accuracy)
                logDecision("network", location.elapsedRealtimeNanos / 1_000_000L, 0, accuracy, used)
                NavRuntime.cellLat = location.latitude
                NavRuntime.cellLon = location.longitude
                NavRuntime.cellAccM = accuracy
            }
            log {
                // A masked fix is still logged, flagged "sim", so a replay can compare against it.
                JSONObject().put("t", location.elapsedRealtimeNanos / 1_000_000L).put("k", "cell")
                    .put("lat", location.latitude).put("lon", location.longitude).put("acc", accuracy)
                    .apply { if (masked) put("sim", 1) }
            }
        }
    }

    /**
     * With no position yet and the person looking for one, takes a start from a network position of any accuracy, since
     * indoors it may be all there is. Its stated accuracy becomes the starting uncertainty, and the first good GNSS fix replaces it.
     */
    private fun startFromNetwork(location: Location) {
        if (core.isStarted) return
        val why = when {
            !NavRuntime.locating -> "not scanning"
            nowMs() < cellOffUntilMs -> "mobile network switched off"
            core.use[SensorKind.CELL] != true -> "mobile network not in use"
            !location.hasAccuracy() -> "no accuracy given"
            location.accuracy > START_NETWORK_MAX_M -> "too rough (" + location.accuracy.roundToLong() + " m)"
            else -> null
        }
        if (why != null) {
            if (NavRuntime.locating) locateNote("net_start_skipped", why)
            return
        }
        val accuracy = location.accuracy.toDouble()
        // Stamped now: a remembered fix may be minutes old, but the position is being set now.
        val t = SystemClock.elapsedRealtimeNanos() / 1e9
        val confidence = maxOf(10.0, accuracy)
        core.setPosition(t, location.latitude, location.longitude, confidence, null, fromNetwork = true)
        logEvent(
            "position_reset",
            JSONObject().put("lat", location.latitude).put("lon", location.longitude)
                .put("confM", confidence).put("heading", JSONObject.NULL).put("source", "network")
        )
    }

    /**
     * Asks the network provider for a position now, for the locate button, without waiting for the next scheduled one.
     * A recent remembered network position is used if there is no new one. Everything about the attempt (what the phone
     * offers, what it answered and when) goes to a locate_*.jsonl file in the logs, whether or not logging is on.
     */
    fun locateNow() {
        handler.post {
            NavRuntime.networkNote = ""
            startLocateLog()
            if (!core.isStarted && startFromRememberedMast()) {
                endLocateLog("started from a remembered position")
                return@post
            }
            val granted = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                locateNote("ask", "no precise location permission")
                return@post
            }
            // Only the network provider: the fused one is built from GNSS and the network provider and adds nothing.
            val provider = LocationManager.NETWORK_PROVIDER.takeIf { it in locationManager.allProviders && locationManager.isProviderEnabled(it) }
            if (provider == null) {
                locateNote("ask", "this phone has no network location provider (it needs Google Play services or another network-location app)")
                return@post
            }
            val remembered = runCatching { locationManager.getLastKnownLocation(provider) }.getOrNull()
            val ageS = if (remembered == null) Double.MAX_VALUE else (SystemClock.elapsedRealtimeNanos() - remembered.elapsedRealtimeNanos) / 1e9
            locateNote("ask", "$provider, remembered " + (if (remembered == null) "none" else ageS.roundToLong().toString() + " s old"))
            if (remembered != null && ageS < REMEMBERED_MAX_AGE_S) networkListener.onLocationChanged(remembered)
            val asked = runCatching {
                locationManager.getCurrentLocation(provider, null, { r -> handler.post(r) }) { location ->
                    if (location != null) {
                        locateNote("answer", "$provider gave a position")
                        networkListener.onLocationChanged(location)
                    } else {
                        locateNote("answer", "$provider gave nothing")
                    }
                }
            }
            if (asked.isFailure) locateNote("ask", "request failed: " + asked.exceptionOrNull()?.message)
        }
    }

    private var locateLog: JsonlLogger? = null
    private var locateStartMs = 0L

    private val passiveListener = LocationListener { location ->
        locateLog?.log(
            JSONObject().put("t", nowMs()).put("k", "passive").put("provider", location.provider ?: "")
                .put("acc", if (location.hasAccuracy()) location.accuracy.toDouble() else JSONObject.NULL)
                .put("ageS", (SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos) / 1e9),
        )
    }

    /** One line of the locate file, and the same line in the nav log if that is running. */
    private fun locateNote(what: String, value: String) {
        locateLog?.log(JSONObject().put("t", nowMs()).put("k", "locate").put("what", what).put("value", value))
        logEvent("locate", "$what: $value")
    }

    /** Starts a new locate file with a report of what the phone offers, then watches the attempt until it ends. */
    private fun startLocateLog() {
        endLocateLog("another attempt started")
        val dir = getExternalFilesDir("logs") ?: filesDir
        val l = JsonlLogger(dir, "locate")
        l.start(JSONObject().put("k", "header").put("kind", "locate").put("app", appName()).put("startedUtc", java.time.Instant.now().toString()))
        locateLog = l
        locateStartMs = nowMs()
        l.log(JSONObject().put("t", nowMs()).put("k", "report").put("value", locateReport()))
        if (locationManager.allProviders.contains(LocationManager.PASSIVE_PROVIDER) &&
            checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        ) {
            runCatching { locationManager.requestLocationUpdates(LocationManager.PASSIVE_PROVIDER, 0L, 0f, passiveListener, thread.looper) }
        }
        handler.postDelayed(locateWatch, LOCATE_WATCH_MS)
    }

    private val locateWatch = object : Runnable {
        override fun run() {
            val l = locateLog ?: return
            val elapsed = nowMs() - locateStartMs
            l.log(JSONObject().put("t", nowMs()).put("k", "tick").put("sats", satsUsed).put("seenS", elapsed / 1000))
            if (core.isStarted) {
                val st = core.status()
                endLocateLog("position known" + (if (st.fromNetwork) ", from the network" else "") + " after " + elapsed / 1000 + " s")
            } else if (!NavRuntime.locating || elapsed > LOCATE_MAX_MS) {
                endLocateLog("no position found after " + elapsed / 1000 + " s")
            } else {
                handler.postDelayed(this, LOCATE_WATCH_MS)
            }
        }
    }

    private fun endLocateLog(outcome: String) {
        val l = locateLog ?: return
        handler.removeCallbacks(locateWatch)
        runCatching { locationManager.removeUpdates(passiveListener) }
        l.log(JSONObject().put("t", nowMs()).put("k", "outcome").put("value", outcome))
        locateLog = null
        Thread { l.stop() }.start()
    }

    /** What the phone offers for finding a position without GNSS: providers, settings, radios, masts and satellites. */
    private fun locateReport(): JSONObject {
        fun pkg(name: String) = runCatching {
            if (packageManager.getApplicationInfo(name, 0).enabled) "installed, enabled" else "installed, disabled"
        }.getOrDefault("not found (or hidden from apps)")
        val o = JSONObject()
        o.put("providers", JSONArray(locationManager.allProviders.map { it + (if (locationManager.isProviderEnabled(it)) " on" else " off") }))
        o.put("locationSwitchOn", runCatching { locationManager.isLocationEnabled }.getOrNull() ?: JSONObject.NULL)
        o.put("preciseLocationPermission", checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED)
        o.put("approxLocationPermission", checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED)
        o.put("googlePlayServices", pkg("com.google.android.gms"))
        o.put("microgNetworkLocation", pkg("org.microg.nlp"))
        o.put("qualcommLocation", pkg("com.qualcomm.location"))
        o.put("airplaneMode", runCatching { android.provider.Settings.Global.getInt(contentResolver, android.provider.Settings.Global.AIRPLANE_MODE_ON, 0) == 1 }.getOrNull() ?: JSONObject.NULL)
        runCatching {
            val wifi = applicationContext.getSystemService(WIFI_SERVICE) as android.net.wifi.WifiManager
            o.put("wifiOn", wifi.isWifiEnabled)
            o.put("wifiScanningAlwaysOn", @Suppress("DEPRECATION") wifi.isScanAlwaysAvailable)   // deprecated with no replacement; diagnostic only
            o.put("wifiNetworksSeen", runCatching { wifi.scanResults.size }.getOrNull() ?: JSONObject.NULL)
        }
        runCatching {
            val cm = getSystemService(CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
            val caps = cm.getNetworkCapabilities(cm.activeNetwork)
            val via = ArrayList<String>()
            if (caps != null) {
                if (caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)) via.add("wifi")
                if (caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR)) via.add("mobile")
                if (caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) via.add("vpn")
                o.put("internetWorks", caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED))
            }
            o.put("connection", via.joinToString("+").ifEmpty { "none" })
        }
        runCatching {
            val tm = getSystemService(TELEPHONY_SERVICE) as android.telephony.TelephonyManager
            o.put("operator", tm.networkOperator + " " + tm.networkOperatorName)
            val masts = mastsJson(tm.allCellInfo)
            o.put("masts", masts)
            servingMast()?.let { m ->
                MastData.lookup(applicationContext, m.mcc.toIntOrNull() ?: 0, m.area, m.cell)?.let {
                    o.put("servingMastInShippedData", JSONObject().put("lat", it.lat).put("lon", it.lon).put("rangeM", it.rangeM).put("samples", it.samples))
                } ?: o.put("servingMastInShippedData", "not found")
                MastTable.lookup(applicationContext, m.key)?.let {
                    o.put("servingMastLearned", JSONObject().put("lat", it.lat).put("lon", it.lon).put("n", it.n))
                } ?: o.put("servingMastLearned", "not yet")
            }
            o.put("mastsHeard", masts.length())
            o.put("mastsWithFullId", (0 until masts.length()).count { val m = masts.getJSONObject(it); m.optLong("cell", 0L) > 0L && m.optInt("area", 0) > 0 })
        }
        o.put("gnssSatellitesUsed", satsUsed)
        o.put("gnssConstellations", NavRuntime.constellations)
        return o
    }

    /** Every mast the phone can hear, with its identity and signal. */
    private fun mastsJson(cells: List<android.telephony.CellInfo>?): JSONArray {
        val masts = JSONArray()
        for (c in cells ?: emptyList()) {
            val m = JSONObject().put("registered", c.isRegistered)
            when (c) {
                is android.telephony.CellInfoLte -> m.put("type", "LTE").put("mcc", c.cellIdentity.mccString).put("mnc", c.cellIdentity.mncString)
                    .put("area", c.cellIdentity.tac).put("cell", c.cellIdentity.ci).put("pci", c.cellIdentity.pci)
                    .put("freq", c.cellIdentity.earfcn).put("dbm", c.cellSignalStrength.dbm)
                    .put("timingAdvance", c.cellSignalStrength.timingAdvance.let { if (it == Int.MAX_VALUE) JSONObject.NULL else it })
                is android.telephony.CellInfoNr -> {
                    val id = c.cellIdentity as android.telephony.CellIdentityNr
                    m.put("type", "NR").put("mcc", id.mccString).put("mnc", id.mncString).put("area", id.tac).put("cell", id.nci)
                        .put("pci", id.pci).put("freq", id.nrarfcn).put("dbm", c.cellSignalStrength.dbm)
                }
                is android.telephony.CellInfoWcdma -> m.put("type", "WCDMA").put("mcc", c.cellIdentity.mccString).put("mnc", c.cellIdentity.mncString)
                    .put("area", c.cellIdentity.lac).put("cell", c.cellIdentity.cid).put("pci", c.cellIdentity.psc)
                    .put("freq", c.cellIdentity.uarfcn).put("dbm", c.cellSignalStrength.dbm)
                is android.telephony.CellInfoGsm -> m.put("type", "GSM").put("mcc", c.cellIdentity.mccString).put("mnc", c.cellIdentity.mncString)
                    .put("area", c.cellIdentity.lac).put("cell", c.cellIdentity.cid).put("pci", c.cellIdentity.bsic)
                    .put("freq", c.cellIdentity.arfcn).put("dbm", c.cellSignalStrength.dbm)
                else -> m.put("type", "other")
            }
            masts.put(m)
        }
        return masts
    }

    /** True when a counter that counts in publish steps has reached a multiple of [n] during this run, which covers [step] steps. */
    private fun due(n: Int, step: Int) = publishCount % n < step

    /** Writes the battery level and charging state to the log, for working out what a run cost. */
    private fun logBattery() {
        val bm = getSystemService(BATTERY_SERVICE) as android.os.BatteryManager
        logEvent("battery", JSONObject().put("pct", bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)).put("charging", bm.isCharging).put("screenOn", Nearby.appVisible))
    }

    private val publisher = object : Runnable {
        override fun run() {
            // With the app off screen nothing is drawn, so the engine's view is refreshed once a second; the counters below still count in 200 ms steps.
            val step = if (Nearby.appVisible) 1 else HIDDEN_PUBLISH_STEPS
            val status = core.status()
            NavRuntime.publish(status)
            updateMasks()
            checkStillness(status.speed)
            updateRoads(status)
            NavRuntime.sensorTick++
            if (status.state != lastLoggedState) {
                // Gaining or losing satellites shows in the log, which marks a tunnel without any button press.
                lastLoggedState = status.state
                logEvent("state", status.state.name)
            }
            if (due(TRACK_EVERY_N_PUBLISHES, step) && status.state != NavState.NO_START) {
                NavRuntime.addTrackPoint(status.x, status.y, status.state == NavState.GNSS)
                RouteRecorder.add(status.lat, status.lon)
                if (NavRuntime.logging) NavRuntime.addCrumb(status.lat, status.lon)
            }
            if (status.state != NavState.NO_START) SpeedStats.update(core.mode, status.speed, step * PUBLISH_MS / 1000.0)
            if (due(SAVE_POSITION_EVERY_N_PUBLISHES, step)) noteVerifiedMast(status)
            if (due(LEARN_MAST_EVERY_N_PUBLISHES, step)) learnMast(status)
            if (due(MAST_CHECK_EVERY_N_PUBLISHES, step)) NavRuntime.mastHeard = core.use[SensorKind.CELL] != false && servingMast() != null
            if (status.state != NavState.NO_START && due(DECLINATION_EVERY_N_PUBLISHES, step)) updateDeclination(status)
            if (due(BATTERY_LOG_EVERY_N_PUBLISHES, step)) logBattery()
            if (logger != null && status.state != NavState.NO_START && due(ESTIMATE_LOG_EVERY_N_PUBLISHES, step)) {
                // Where the engine puts itself and why, so drift can be traced without a fix in the log.
                logEvent(
                    "estimate",
                    JSONObject().put("lat", status.lat).put("lon", status.lon).put("errM", status.errM.roundOrZero()).put("state", status.state.name)
                        .put("speed", (status.speed * 100).roundOrZero() / 100.0).put("speedSource", status.speedSource.name)
                        .put("secsSinceFix", status.secsSinceFix?.roundOrZero() ?: JSONObject.NULL)
                        .put("gnssOn", gpsOn).put("netOn", netOn).put("mastHeard", NavRuntime.mastHeard)
                        .put("mode", core.mode.name).put("heading", status.headingDeg.roundOrZero()).put("headingSource", status.headingSource.name)
                        .put("steps", status.stepCount).put("stationary", status.stationary).put("matched", status.matchKind ?: JSONObject.NULL),
                )
            }
            val saveDue = due(SAVE_EVERY_N_PUBLISHES, step)
            publishCount += step
            if (saveDue) {
                saveLearnedSteps()
                SpeedStats.save()
            }
            handler.postDelayed(this, step * PUBLISH_MS)
        }
    }

    /** How far off a start from the shipped data for this mast could be: its reported range, wider when few reports back it. */
    private fun shippedDoubtM(range: Int, samples: Int) = maxOf(START_FROM_MAST_ERR_M, range.toDouble(), if (samples < 3) 2000.0 else 0.0)

    /** The range, in metres, the phone's position can be given to from the current mast alone, or null if the mast is not known. */
    fun mastRangeM(): Double? {
        val mast = servingMast() ?: return null
        val d = MastData.lookup(applicationContext, mast.mcc.toIntOrNull() ?: 0, mast.area, mast.cell)
            ?: return if (MastTable.lookup(applicationContext, mast.key) != null) START_FROM_MAST_ERR_M else null
        return shippedDoubtM(d.rangeM, d.samples)
    }

    private class RememberedStart(val lat: Double, val lon: Double, val errM: Double, val source: String, val message: String, val ageMin: Long)

    private class Mast(val mcc: String, val area: Int, val cell: Long) {
        val key get() = MastTable.key(mcc, area, cell)
    }

    /** The mast the phone is connected to, if its full ID is readable. */
    private fun servingMast(): Mast? = runCatching {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return@runCatching null
        if (!locationManager.isLocationEnabled) return@runCatching null
        val tm = getSystemService(TELEPHONY_SERVICE) as android.telephony.TelephonyManager
        val lte = tm.allCellInfo?.firstOrNull { it.isRegistered && it is android.telephony.CellInfoLte } as? android.telephony.CellInfoLte
            ?: return@runCatching null
        val id = lte.cellIdentity
        if (id.ci == android.telephony.CellInfo.UNAVAILABLE || id.tac == android.telephony.CellInfo.UNAVAILABLE) null
        else Mast(id.mccString ?: "", id.tac, id.ci.toLong())
    }.getOrNull()?.takeIf { it.mcc.isNotEmpty() && it.cell > 0L }

    /** While GNSS holds a sure position, records it against the serving mast when the shipped data does not have that mast; drops the record once it does. */
    private fun learnMast(status: tinkersnook.wisian.engine.Status) {
        if (status.state != NavState.GNSS || status.errM > LEARN_MAST_MAX_ERR_M) return
        val m = servingMast() ?: return
        if (MastData.lookup(applicationContext, m.mcc.toIntOrNull() ?: 0, m.area, m.cell) != null) MastTable.forget(applicationContext, m.key)
        else MastTable.learn(applicationContext, m.key, status.lat, status.lon)
    }

    /** While the position is still reasonably sure, the serving mast is the one it was checked on. Nothing about the position is kept. */
    private fun noteVerifiedMast(status: tinkersnook.wisian.engine.Status) {
        if (status.state == NavState.NO_START || status.errM > SAVE_POSITION_MAX_ERR_M) return
        servingMast()?.let { verifiedMastKey = it.key }
    }

    /** The mast the phone was on when the position was last set from a mast or saved as sure. */
    @Volatile private var verifiedMastKey: String? = null

    /**
     * The target button, tapped while the position rests on a mast: checks that the phone is still on the mast the
     * position came from. A different mast means the phone has moved, so the position restarts from the new one,
     * unless dead reckoning is holding a tight position.
     */
    /**
     * The target button's rule: a fresh satellite fix, or failing that a fresh phone-mast fix while the position is not already held by
     * satellites, replaces the held position. Returns false when neither is available, so the held position (a manual one, or dead reckoning) stays.
     */
    fun useLatestFix(): Boolean {
        if (!NavRuntime.locationOn || !core.isStarted) return false
        val now = SystemClock.elapsedRealtimeNanos()
        val gnss = lastLocation?.takeIf { (now - it.elapsedRealtimeNanos) / 1e9 <= FRESH_FIX_MAX_AGE_S && NavCore.canConfirmFromGnss(satsUsed, if (it.hasAccuracy()) it.accuracy.toDouble() else 99.0, true) }
        val net = lastNetworkFix?.takeIf { (now - it.elapsedRealtimeNanos) / 1e9 <= FRESH_FIX_MAX_AGE_S && core.use[SensorKind.CELL] == true && nowMs() >= cellOffUntilMs }
        val held = NavRuntime.ui?.stateName == "GNSS"
        val fix = gnss ?: net?.takeIf { !held } ?: return false
        val accuracy = if (fix.hasAccuracy()) fix.accuracy.toDouble() else 99.0
        val confidence = if (fix === gnss) maxOf(3.0, accuracy) else maxOf(10.0, accuracy)
        // Already where the fix says: nothing to move.
        NavRuntime.estimate()?.let { (la, lo) ->
            val dy = (fix.latitude - la) * 111_320.0
            val dx = (fix.longitude - lo) * 111_320.0 * cos(Math.toRadians(la))
            if (hypot(dx, dy) <= maxOf(accuracy, 10.0)) return true
        }
        handler.post {
            core.setPosition(now / 1e9, fix.latitude, fix.longitude, confidence, null, fromNetwork = fix !== gnss)
            Directions.openMapForPosition(Pair(fix.latitude, fix.longitude))
            logEvent("position_reset", JSONObject().put("lat", fix.latitude).put("lon", fix.longitude).put("confM", confidence).put("heading", JSONObject.NULL).put("source", if (fix === gnss) "target_gnss" else "target_network"))
        }
        return true
    }

    /** True when the data puts [mast] much further from ([lat], [lon]) than a mast reaches, so the phone cannot be where that position says. */
    private fun mastFarFrom(mast: Mast, lat: Double, lon: Double): Boolean {
        val d = MastData.lookup(applicationContext, mast.mcc.toIntOrNull() ?: 0, mast.area, mast.cell)
        val (mLat, mLon, reachM) = if (d != null) Triple(d.lat, d.lon, shippedDoubtM(d.rangeM, d.samples))
        else MastTable.lookup(applicationContext, mast.key)?.let { Triple(it.lat, it.lon, START_FROM_MAST_ERR_M) } ?: return false
        val dy = (mLat - lat) * 111_320.0
        val dx = (mLon - lon) * 111_320.0 * cos(Math.toRadians(lat))
        return hypot(dx, dy) > maxOf(MAST_FAR_MIN_M, 4.0 * reachM)
    }

    fun verifyPosition() {
        handler.post {
            NavRuntime.verifyNote = "Checking the position…"
            startLocateLog()
            val st = core.status()
            val mast = servingMast()
            val known = verifiedMastKey
            val outcome: String
            when {
                mast == null -> {
                    NavRuntime.verifyNote = ""
                    outcome = "mast unreadable"
                }
                mastFarFrom(mast, st.lat, st.lon) && startFromRememberedMast() -> {
                    // Whatever held the position (one set by hand, or dead reckoning), the phone is not there.
                    NavRuntime.verifyNote = ""
                    Directions.openMapForPosition(lastStartAt)
                    outcome = "position far from the mast, restarted from it"
                }
                mast.key == known -> {
                    NavRuntime.verifyNote = ""
                    outcome = "same mast"
                }
                !st.fromNetwork && st.errM < 300.0 -> {
                    NavRuntime.verifyNote = ""
                    verifiedMastKey = mast.key
                    outcome = "new mast, position kept"
                }
                startFromRememberedMast() -> { NavRuntime.verifyNote = ""; Directions.openMapForPosition(lastStartAt); outcome = "new mast, position restarted" }
                else -> {
                    NavRuntime.verifyNote = ""
                    outcome = "new mast unknown"
                }
            }
            locateNote("verify", outcome)
            endLocateLog("verified: $outcome")
            NavRuntime.locating = false
        }
    }

    /** Sets the offset between magnetic and true north for here, from Android's built-in model (no network). */
    private fun updateDeclination(status: tinkersnook.wisian.engine.Status) {
        core.declinationDeg = android.hardware.GeomagneticField(
            status.lat.toFloat(), status.lon.toFloat(), 0f, System.currentTimeMillis(),
        ).declination.toDouble()
    }

    /**
     * With no position, starts from what is known about the mast the phone is on now: the shipped mast data, else the positions learned on this mast.
     * Returns true if a start was made.
     */
    /** Where the last start from a mast was put; the position the screen reads is only published a moment later. */
    @Volatile private var lastStartAt: Pair<Double, Double>? = null

    private fun startFromRememberedMast(): Boolean {
        val mast = servingMast() ?: return false
        val t = SystemClock.elapsedRealtimeNanos() / 1e9
        val shipped by lazy { MastData.lookup(applicationContext, mast.mcc.toIntOrNull() ?: 0, mast.area, mast.cell) }
        val learned = MastTable.lookup(applicationContext, mast.key)
        val start: RememberedStart = when {
            shipped != null -> shipped!!.let {
                MastTable.forget(applicationContext, mast.key)
                val doubt = shippedDoubtM(it.rangeM, it.samples)
                RememberedStart(it.lat, it.lon, doubt, "mast_data",
                    "Started from the area of the phone mast, rough until satellites are found.", -1L)
            }
            learned != null ->
                RememberedStart(learned.lat, learned.lon, START_FROM_MAST_ERR_M, "mast_table",
                    "Started from the area of this phone mast, rough until satellites are found.", -1L)
            else -> return false
        }
        core.setPosition(t, start.lat, start.lon, start.errM, null, fromNetwork = true)
        verifiedMastKey = mast.key
        lastStartAt = Pair(start.lat, start.lon)
        locateNote(
            "start",
            "from ${start.source}" + (if (start.ageMin >= 0) " (${start.ageMin} min old)" else "") +
                " at ${"%.5f".format(Locale.US, start.lat)}, ${"%.5f".format(Locale.US, start.lon)}, rough to ${start.errM.roundToLong()} m",
        )
        logEvent("position_reset", JSONObject().put("lat", start.lat).put("lon", start.lon).put("confM", start.errM).put("heading", JSONObject.NULL).put("source", start.source))
        return true
    }

    private fun applyPendingStart() {
        val p = NavRuntime.pendingStart ?: return
        NavRuntime.pendingStart = null
        core.setPosition(nowSec(), p.lat, p.lon, p.confidenceM, p.headingDeg)
        logEvent(
            "position_reset",
            JSONObject().put("lat", p.lat).put("lon", p.lon).put("confM", p.confidenceM)
                .put("heading", p.headingDeg ?: JSONObject.NULL).put("source", "start")
        )
    }

    // ---- logging -------------------------------------------------------
    /** A log holds every source, whether or not the engine is set to use it; a replay follows the switches recorded with it. */
    private inline fun log(build: () -> JSONObject) {
        val l = logger ?: return
        l.log(build())
    }

    /** Sensors only the log wants, read while one is being recorded. */
    private val logSensorListener = object : SensorEventListener {
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

        override fun onSensorChanged(e: SensorEvent) {
            val kind = LOG_ONLY_SENSORS.firstOrNull { it.first == e.sensor.type }?.second ?: return
            log {
                JSONObject().put("t", e.timestamp / 1_000_000L).put("k", kind)
                    .put("v", array(DoubleArray(minOf(e.values.size, 5)) { e.values[it].toDouble() }, 10000.0))
            }
        }
    }

    private fun startLogSources() {
        for ((type, _) in LOG_ONLY_SENSORS) {
            sensorManager.getDefaultSensor(type)?.let { sensorManager.registerListener(logSensorListener, it, LOG_SENSOR_US, handler) }
        }
        lastMastWhere = ""
        handler.post(mastLogger)
    }

    private fun stopLogSources() {
        sensorManager.unregisterListener(logSensorListener)
        handler.removeCallbacks(mastLogger)
    }

    /** The masts in range every few seconds, asked for afresh, and where the serving one is believed to be when that changes. */
    private val mastLogger = object : Runnable {
        @SuppressLint("MissingPermission")
        override fun run() {
            if (logger == null) return
            if (locationGranted) runCatching {
                val tm = getSystemService(TELEPHONY_SERVICE) as android.telephony.TelephonyManager
                tm.requestCellInfoUpdate(gnssExecutor, object : android.telephony.TelephonyManager.CellInfoCallback() {
                    override fun onCellInfo(cells: MutableList<android.telephony.CellInfo>) {
                        log { JSONObject().put("t", nowMs()).put("k", "masts").put("list", mastsJson(cells)) }
                        logMastPosition()
                    }
                })
            }
            handler.postDelayed(this, LOG_MAST_EVERY_MS)
        }
    }

    private fun logMastPosition() {
        val m = servingMast() ?: return
        val shipped = MastData.lookup(applicationContext, m.mcc.toIntOrNull() ?: 0, m.area, m.cell)
        val learned = MastTable.lookup(applicationContext, m.key)
        val o = JSONObject().put("key", m.key)
        shipped?.let { o.put("lat", it.lat).put("lon", it.lon).put("rangeM", it.rangeM).put("samples", it.samples).put("from", "data") }
            ?: learned?.let { o.put("lat", it.lat).put("lon", it.lon).put("from", "learned") }
        val text = o.toString()
        if (text == lastMastWhere) return
        lastMastWhere = text
        logEvent("mast_position", o)
    }

    private fun logSatellites(status: GnssStatus) {
        if (logger == null || nowMs() - lastSatsLogMs < LOG_SATS_EVERY_MS) return
        lastSatsLogMs = nowMs()
        log {
            val list = JSONArray()
            for (i in 0 until status.satelliteCount) {
                list.put(JSONArray()
                    .put(constellationName(status.getConstellationType(i))).put(status.getSvid(i))
                    .put((status.getCn0DbHz(i) * 10).roundToInt() / 10.0)
                    .put(status.getElevationDegrees(i).roundToInt()).put(status.getAzimuthDegrees(i).roundToInt())
                    .put(if (status.usedInFix(i)) 1 else 0))
            }
            JSONObject().put("t", nowMs()).put("k", "sats").put("list", list)
        }
    }

    private fun noteSuggestion() {
        NavRuntime.modeSuggestion = advisor.suggestion
        logEvent("mode_suggestion", advisor.suggestion?.name ?: "none")
    }

    fun dismissModeSuggestion() {
        handler.post {
            advisor.dismiss()
            logEvent("mode_suggestion", "dismissed")
            NavRuntime.modeSuggestion = null
        }
    }

    /** Values rounded to 1/[scale]: the sensors are no finer than that, and the log is much smaller. */
    private fun array(v: DoubleArray, scale: Double? = null) = JSONArray().apply { v.forEach { put(if (scale == null) it else (it * scale).roundOrZero() / scale) } }

    private fun nowMs() = SystemClock.elapsedRealtimeNanos() / 1_000_000L

    private fun nowSec() = SystemClock.elapsedRealtimeNanos() / 1e9

    /** One line per candidate position: its source and stated accuracy, the held uncertainty before and after, and the verdict. */
    private fun logDecision(source: String, ms: Long, sats: Int, accuracy: Double, used: Boolean) {
        logger?.log(
            JSONObject().put("t", ms).put("k", "decision").put("src", source).put("sats", sats)
                .put("acc", (accuracy * 10).roundOrZero() / 10.0).put("errBefore", (core.decisionErrBefore * 10).roundOrZero() / 10.0)
                .put("errAfter", (core.status().errM * 10).roundOrZero() / 10.0).put("used", used).put("why", core.decision)
        )
    }

    private fun logEvent(what: String, value: Any) {
        logger?.log(JSONObject().put("t", nowMs()).put("k", "event").put("what", what).put("value", value))
    }

    private fun sensorInfo(type: Int, role: String): JSONObject {
        val s = sensorManager.getDefaultSensor(type) ?: return JSONObject().put("role", role).put("present", false)
        return JSONObject().put("role", role).put("present", true).put("name", s.name).put("vendor", s.vendor)
            .put("maxRange", s.maximumRange.toDouble()).put("resolution", s.resolution.toDouble())
            .put("minDelayUs", s.minDelay).put("powerMa", s.power.toDouble())
    }

    private fun buildHeader(): JSONObject {
        val utc = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        return JSONObject().put("k", "header").put("app", appName())
            .put("startedUtc", utc.format(Date()))
            .put("manufacturer", Build.MANUFACTURER).put("model", Build.MODEL)
            .put("android", Build.VERSION.RELEASE).put("sdk", Build.VERSION.SDK_INT)
            .put("clock", "elapsedRealtime, t in milliseconds")
            .put("mode", core.mode.name).put("recalThresholdM", core.recalThresholdM)
            .put("stepLengthM", core.stepLengthM)
            .put("sensorsOff", JSONArray().apply {
                SensorKind.entries.filter { core.use[it] == false }.forEach { put(it.name.lowercase()) }
            })
            .put("sensors", JSONArray()
                .put(sensorInfo(Sensor.TYPE_ACCELEROMETER, "accelerometer"))
                .put(sensorInfo(Sensor.TYPE_GYROSCOPE, "gyroscope"))
                .put(sensorInfo(Sensor.TYPE_MAGNETIC_FIELD, "magnetometer"))
                .put(sensorInfo(Sensor.TYPE_PRESSURE, "barometer"))
                .apply { for ((type, kind) in LOG_ONLY_SENSORS) put(sensorInfo(type, kind)) })
    }

    private fun appName() = "Wisian " + AppUpdate.versionName() + " - " + WISIAN_UPDATE

    // ---- controls (called from the screen) -------------------------------
    fun startLogging() {
        handler.post {
            if (logger != null) return@post
            val dir = getExternalFilesDir("logs") ?: filesDir
            val l = JsonlLogger(dir)
            val file = l.start(buildHeader())
            logger = l
            syncProviders()
            startLogSources()
            NavRuntime.logging = true
            NavRuntime.logFileName = file.name
            logEvent("logging", true)
            logBattery()
            NavRuntime.clearCrumbs()
            logDirections()
            // Make the log self-contained: record where the engine thinks it is as logging begins.
            val st = core.status()
            if (st.state != NavState.NO_START) {
                logEvent(
                    "position_reset",
                    JSONObject().put("lat", st.lat).put("lon", st.lon).put("confM", st.errM)
                        .put("heading", st.headingDeg).put("source", "snapshot")
                )
            }
        }
    }

    /** Writes the destination and planned route of Directions into the log, when that is switched on and a route is active. */
    fun logDirections() {
        if (!NavRuntime.keepDirections || logger == null) return
        val plan = Directions.plan ?: return
        val dest = Directions.destination ?: return
        val pts = JSONArray()
        // At most about 300 points of the route.
        val step = max(1, plan.size / 300)
        for (i in 0 until plan.size step step) pts.put(JSONArray().put(plan.lat[i]).put(plan.lon[i]))
        pts.put(JSONArray().put(plan.lat[plan.size - 1]).put(plan.lon[plan.size - 1]))
        logEvent(
            "directions",
            JSONObject().put("name", dest.name).put("mode", NavRuntime.selectedMode.name).put("retrace", Directions.retracing).put("route", pts),
        )
    }

    /** Called when Directions has a new route, so a recording in progress keeps it. */
    fun noteDirections() { handler.post { logDirections() } }

    fun stopLogging() {
        handler.post {
            val l = core.learnedStepLengths()
            logEvent("step_learned", JSONArray().apply { l.forEach { put(if (it.isNaN()) -1.0 else it) } })
            logBattery()
            logEvent("logging", false)
            stopLogSources()
            logger?.stop()
            logger = null
            syncProviders()
            NavRuntime.logging = false
        }
    }

    fun setUseSensor(kind: SensorKind, on: Boolean) {
        NavRuntime.useSensor[kind] = on
        handler.post {
            core.use[kind] = on
            logEvent("use_" + kind.name.lowercase(), on)
            syncProviders()
        }
    }

    fun setMode(mode: Mode) {
        handler.post {
            core.mode = mode
            logEvent("mode", mode.name)
            advisor.setMode(mode)
            NavRuntime.modeSuggestion = advisor.suggestion
        }
    }

    fun setStepLength(metres: Double) {
        handler.post {
            core.stepLengthM = metres
            logEvent("step_length_m", metres)
        }
    }

    /** Forget the learned phone angle; it is worked out again from the next travel. */
    fun forgetMountOffset() {
        handler.post {
            core.forgetMountOffset()
            getSharedPreferences("settings", MODE_PRIVATE).edit {
                for (m in Mode.entries) for (src in OffsetSource.entries) remove("mount_offset_" + m.name + "_" + src.name)
            }
            NavRuntime.mountOffsetDeg = null
        }
    }

    /** Forget the learned step lengths (the starting step length is used again until new ones are learned). */
    fun resetLearnedSteps() {
        handler.post {
            core.clearLearnedStepLengths()
            core.clearVibrationTable()
            core.clearSpeedScales()
            getSharedPreferences("settings", MODE_PRIVATE).edit {
                remove("vib_centres")
                remove("vib_speeds")
                for (m in Mode.entries) remove("speed_scale_" + m.name)
            }
            Replayer.seedTable = null
            saveLearnedSteps()
            logEvent("step_learned_reset", true)
        }
    }

    fun setRecalThreshold(metres: Double) {
        handler.post {
            core.recalThresholdM = metres
            logEvent("threshold_m", metres)
        }
    }

    /** Requests the receivers again from scratch, so they start cleanly after the phone's Location switch is turned on. */
    @SuppressLint("MissingPermission")
    private fun restartProviders() {
        if (!locationGranted) return
        runCatching { locationManager.removeUpdates(locationListener) }
        runCatching { locationManager.removeUpdates(networkListener) }
        gpsOn = false
        netOn = false
        gnssCallback?.let { runCatching { locationManager.unregisterGnssStatusCallback(it) }; runCatching { locationManager.registerGnssStatusCallback(gnssExecutor, it) } }
        syncProviders()
    }

    /** Follows the phone's Location switch: turning it on restarts the receivers at once; turning it off leaves the position as it is. */
    private fun watchLocationSwitch() {
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val on = runCatching { locationManager.isLocationEnabled }.getOrDefault(true)
                NavRuntime.locationOn = on
                // The position held stays when Location goes off: dead reckoning carries on from it until a fix corrects it.
                if (on) handler.post { restartProviders() }
            }
        }
        modeReceiver = receiver
        androidx.core.content.ContextCompat.registerReceiver(this, receiver, android.content.IntentFilter(LocationManager.MODE_CHANGED_ACTION), androidx.core.content.ContextCompat.RECEIVER_EXPORTED)
    }

    /**
     * Runs the satellite and mobile-network receivers only while they are wanted: switched on and not hidden by a test
     * outage. While a log is recording they keep running, so the real fixes are still logged as ground truth.
     */
    @SuppressLint("MissingPermission")
    private fun syncProviders() {
        if (!locationGranted) return
        val recording = logger != null
        val wantGps = recording || (core.use[SensorKind.GNSS] != false && nowMs() >= simUntilMs)
        val wantNet = recording || (core.use[SensorKind.CELL] != false && nowMs() >= cellOffUntilMs)
        if (wantGps && !gpsOn) {
            runCatching { locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, locationListener, thread.looper) }
            gpsOn = true
        } else if (!wantGps && gpsOn) {
            locationManager.removeUpdates(locationListener)
            gpsOn = false
            satsUsed = 0
            NavRuntime.satsUsed = 0
            NavRuntime.constellations = ""
        }
        if (wantNet && !netOn) {
            if (locationManager.allProviders.contains(LocationManager.NETWORK_PROVIDER)) {
                runCatching { locationManager.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, CELL_EVERY_MS, 0f, networkListener, thread.looper) }
            }
            netOn = true
        } else if (!wantNet && netOn) {
            locationManager.removeUpdates(networkListener)
            netOn = false
        }
        NavRuntime.gnssPaused = !gpsOn
        NavRuntime.cellPaused = !netOn
    }

    /**
     * Slows the gyroscope, compass and barometer after the phone has rested for a while, and restores full rate on
     * movement. Never while recording, so logs keep the full rate. [speed] is the engine's speed in m/s.
     */
    private fun checkStillness(speed: Double) {
        val now = nowMs()
        val std = sqrt(accelVar)
        val moving = gyroPeak > MOVE_GYRO_RADS || std > MOVE_ACCEL_STD || speed > MOVE_SPEED_MS || logger != null
        gyroPeak = 0.0
        if (moving) lastMoveMs = now
        setSlowRates(!moving && now - lastMoveMs > STILL_AFTER_MS)
        NavRuntime.sensorsSlowed = slowRates
    }

    private fun setSlowRates(slow: Boolean) {
        if (slow == slowRates) return
        slowRates = slow
        fun again(type: Int, us: Int) {
            val sensor = sensorManager.getDefaultSensor(type) ?: return
            sensorManager.unregisterListener(sensorListener, sensor)
            sensorManager.registerListener(sensorListener, sensor, us, handler)
        }
        again(Sensor.TYPE_GYROSCOPE, if (slow) IMU_SLOW_US else IMU_PERIOD_US)
        again(Sensor.TYPE_MAGNETIC_FIELD, if (slow) MAG_SLOW_US else MAG_PERIOD_US)
        again(Sensor.TYPE_PRESSURE, if (slow) BARO_SLOW_US else BARO_PERIOD_US)
    }

    /**
     * Hides GNSS from the engine for [seconds] (-1: until switched on, 0: on), as if in a tunnel. The receiver keeps
     * running and real fixes are logged flagged "sim" as ground truth.
     */
    fun maskGnss(seconds: Int) {
        handler.post {
            simUntilMs = maskUntil(seconds)
            syncProviders()
            NavRuntime.simRemainingS = seconds
            logEvent(if (seconds == 0) "sim_outage_end" else "sim_outage", seconds)
        }
    }

    /** The same for mobile-network fixes. */
    fun maskCell(seconds: Int) {
        handler.post {
            cellOffUntilMs = maskUntil(seconds)
            syncProviders()
            NavRuntime.cellOffRemainingS = seconds
            logEvent(if (seconds == 0) "cell_on" else "cell_off", seconds)
        }
    }

    private fun maskUntil(seconds: Int): Long = when {
        seconds > 0 -> nowMs() + seconds * 1000L
        seconds < 0 -> Long.MAX_VALUE
        else -> 0L
    }

    private fun updateRoads(status: tinkersnook.wisian.engine.Status) {
        core.roadMatching = NavRuntime.roadMatching
        core.gnssSnap = NavRuntime.gnssSnap
        if (!NavRuntime.roadMatching || roadLoading || status.state == NavState.NO_START) return
        val file = MapStore.defaultFile() ?: return
        val key = file.path + file.lastModified()
        if (key == roadKey && !roadLat.isNaN()) {
            val dy = (status.lat - roadLat) * 111_320.0
            val dx = (status.lon - roadLon) * 111_320.0 * cos(Math.toRadians(status.lat))
            if (hypot(dx, dy) < ROAD_RELOAD_M) return
        }
        roadLoading = true
        val lat = status.lat
        val lon = status.lon
        roadExecutor.execute {
            val ways = RoadSource.load(file, lat, lon, ROAD_RADIUS_M)
            handler.post {
                roadLoading = false
                roadKey = key
                roadLat = lat
                roadLon = lon
                if (ways != null) core.setRoadWays(ways)
            }
        }
    }

    private fun updateMasks() {
        if (simUntilMs in 1 until Long.MAX_VALUE) {
            val left = simUntilMs - nowMs()
            if (left <= 0L) { simUntilMs = 0L; NavRuntime.simRemainingS = 0; logEvent("sim_outage_end", 0) }
            else NavRuntime.simRemainingS = ((left + 999L) / 1000L).toInt()
        }
        if (cellOffUntilMs in 1 until Long.MAX_VALUE) {
            val left = cellOffUntilMs - nowMs()
            if (left <= 0L) { cellOffUntilMs = 0L; NavRuntime.cellOffRemainingS = 0; logEvent("cell_on", 0) }
            else NavRuntime.cellOffRemainingS = ((left + 999L) / 1000L).toInt()
        }
        syncProviders()
    }

    /**
     * Sets the position from coordinates the user knows: a start with no satellites, or a
     * recalibration at a landmark. A null [headingDeg] keeps the current heading (or uses the
     * compass if it is calibrated).
     */
    fun setKnownPosition(lat: Double, lon: Double, confidenceM: Double, headingDeg: Double?) {
        handler.post {
            core.setPosition(nowSec(), lat, lon, confidenceM, headingDeg)
            NavRuntime.editing = false
            logEvent(
                "position_reset",
                JSONObject().put("lat", lat).put("lon", lon).put("confM", confidenceM)
                    .put("heading", headingDeg ?: JSONObject.NULL).put("source", "user")
            )
        }
    }

    /** Records a user marker (for example a tunnel entry) in the log. */
    fun mark(label: String) {
        handler.post {
            logger?.log(JSONObject().put("t", nowMs()).put("k", "mark").put("label", label))
            NavRuntime.markCount += 1
            val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
            NavRuntime.markText = "Marked $label at $time (mark ${NavRuntime.markCount})" +
                if (logger == null) ". Not saved: logging is off." else ""
        }
    }

    // ---- shutdown --------------------------------------------------------
    /** Swiping the app away from recent apps stops sensing, closes the log and ends the app. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        stopSelf()
        AppExit.now()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        RouteRecorder.stop()
        if (Nearby.broadcasting) Nearby.stopBroadcast()
        saveLearnedSteps()
        SpeedStats.save()
        modeReceiver?.let { runCatching { unregisterReceiver(it) } }
        modeReceiver = null
        sensorManager.unregisterListener(sensorListener)
        stopLogSources()
        locationManager.removeUpdates(locationListener)
        locationManager.removeUpdates(networkListener)
        roadExecutor.shutdown()
        gnssCallback?.let { locationManager.unregisterGnssStatusCallback(it) }
        endLocateLog("app closed")
        handler.removeCallbacksAndMessages(null)
        logger?.stop()
        logger = null
        thread.quitSafely()
        instance = null
        NavRuntime.running = false
        NavRuntime.logging = false
        NavRuntime.modeSuggestion = null
        NavRuntime.status = null
        NavRuntime.message = ""
        NavRuntime.simRemainingS = 0
        NavRuntime.cellOffRemainingS = 0
        NavRuntime.cellAccM = 0.0
        NavRuntime.offChoice = 0
        NavRuntime.liveAccel = null
        NavRuntime.liveGyro = null
        NavRuntime.liveMag = null
        NavRuntime.livePressureHpa = null
        NavRuntime.satsUsed = 0
        NavRuntime.constellations = ""
        NavRuntime.netAtMs = 0L
        NavRuntime.mastHeard = false
        NavRuntime.gnssPaused = false
        NavRuntime.cellPaused = false
        NavRuntime.sensorsSlowed = false
        super.onDestroy()
    }
}
