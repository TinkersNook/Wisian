package tinkersnook.wisian

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.graphics.toArgb
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.layout.layout
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.content.edit
import androidx.core.graphics.drawable.toDrawable
import androidx.core.net.toUri
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tinkersnook.wisian.ui.AppActions
import tinkersnook.wisian.ui.AppTheme
import tinkersnook.wisian.ui.ConfigScreen
import tinkersnook.wisian.ui.MapsScreen
import tinkersnook.wisian.ui.LogsScreen
import tinkersnook.wisian.ui.NavScreen
import tinkersnook.wisian.ui.SensorsScreen
import tinkersnook.wisian.engine.Mode
import tinkersnook.wisian.engine.SensorKind
import java.io.File

/**
 * Hosts the five tabs (NAV, SENSORS, LOGS, MAPS, CONFIG), owns the permission request, the remembered
 * settings and the actions the screens ask for.
 */
class MainActivity : ComponentActivity(), AppActions {

    private lateinit var compass: CompassPreview

    private var darkSetter: ((Boolean) -> Unit)? = null

    private val permissionAutoStart =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            NavRuntime.permissionGranted = hasFineLocation()
            if (NavRuntime.permissionGranted) ensureSensing()
            else NavRuntime.message = "Precise location permission is needed to read satellites."
        }

    private val saveSettingsLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            if (uri != null) runCatching {
                contentResolver.openOutputStream(uri)?.use { it.write(SettingsFile.toJson(isDark()).toByteArray()) }
                NavRuntime.message = "Config saved."
            }.onFailure { NavRuntime.message = "Could not save config: ${it.message}" }
        }

    private val openSettingsLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) runCatching {
                val text = contentResolver.openInputStream(uri)?.use { String(it.readBytes()) } ?: error("empty")
                SettingsFile.apply(text)?.let { darkSetter?.invoke(it) }
                saveSettings()
                NavRuntime.message = "Config opened."
            }.onFailure { NavRuntime.message = "Not a settings file: ${it.message}" }
        }

    private val importMapLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) MapStore.importFrom(contentResolver, uri)
        }

    /** The file name the person sees for [uri], or null. */
    private fun displayName(uri: Uri): String? = runCatching {
        contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()

    /**
     * Reads each chosen GPX file: its tracks become saved routes, named after the file (a route of that name is replaced),
     * and its waypoints become markers. OsmAnd's list of recent map markers is skipped.
     */
    private val importGpxLauncher =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) {
                var routes = 0; var markers = 0; var already = 0; var histories = 0; var empty = 0
                Markers.load()
                for (uri in uris) runCatching {
                    val text = contentResolver.openInputStream(uri)?.use { String(it.readBytes()) } ?: error("empty")
                    val lines = tinkersnook.wisian.ui.Routes.segments(text)
                    if (MarkerImport.isMarkerHistory(text)) { histories++; return@runCatching }
                    val places = MarkerImport.parse(text)
                    if (lines.isEmpty() && places.isEmpty()) { empty++; return@runCatching }
                    if (lines.isNotEmpty()) {
                        val title = (displayName(uri) ?: "").removeSuffix(".gpx").removeSuffix(".GPX").trim()
                            .ifEmpty { tinkersnook.wisian.ui.Routes.titleOf(text) ?: "Route" }
                        val base = tinkersnook.wisian.ui.Routes.fileName(title)
                        var file = File(routesDir(), "$base.gpx")
                        var copy = 2
                        while (file.exists()) file = File(routesDir(), "$base ($copy).gpx").also { copy++ }
                        file.writeText(tinkersnook.wisian.ui.Routes.segmentsToGpx(title, lines.map { tinkersnook.wisian.ui.Routes.thin(it) }))
                        routes++
                    }
                    if (places.isNotEmpty()) {
                        val added = MarkerImport.add(places)
                        markers += added; already += places.size - added
                    }
                }.onFailure { empty++ }
                if (routes > 0) NavRuntime.routesTick++
                val parts = ArrayList<String>()
                if (routes > 0) parts.add(if (routes == 1) "1 route" else "$routes routes")
                if (markers > 0) parts.add(if (markers == 1) "1 marker" else "$markers markers")
                if (already > 0) parts.add("$already places already there")
                if (histories > 0) parts.add("skipped OsmAnd's recent markers list")
                if (empty > 0) parts.add(if (empty == 1) "1 file had nothing to import" else "$empty files had nothing to import")
                NavRuntime.message = (if (routes + markers > 0) "Imported " else "") + parts.joinToString("; ") + "."
            }
        }

    private val importLogLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) runCatching {
                val dir = getExternalFilesDir("logs") ?: filesDir
                val name = "imported-" + System.currentTimeMillis() + ".jsonl"
                contentResolver.openInputStream(uri)?.use { input -> File(dir, name).outputStream().use { input.copyTo(it) } }
                NavRuntime.message = "Log imported."
            }.onFailure { NavRuntime.message = "Could not import: ${it.message}" }
        }

    private fun isDark(): Boolean = getSharedPreferences("ui", MODE_PRIVATE).getBoolean("dark", true)

    /** Starts the sensing service if it is not running and permission allows. */
    private fun ensureSensing() {
        if (NavRuntime.running || NavService.instance != null || !hasFineLocation()) return
        runCatching { ContextCompat.startForegroundService(this, Intent(this, NavService::class.java)) }
            .onFailure { NavRuntime.message = "Could not start sensing: ${it.message}" }
    }

    @Volatile private var uiReady = false
    private var safeStart = false

    /** A position sent as a geo link opens the app and shows the position. */
    private fun handleLink(i: Intent?) {
        if (i?.action == Intent.ACTION_SEND && i.type == "text/plain") {
            if (LocationShare.receiveText(i.getStringExtra(Intent.EXTRA_TEXT))) i.removeExtra(Intent.EXTRA_TEXT)
            return
        }
        val uri = i?.data ?: return
        if (i.action == Intent.ACTION_VIEW && LocationShare.receive(uri)) i.data = null
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleLink(intent)
    }

    @SuppressLint("SourceLockedOrientationActivity")   // the screens are designed for portrait
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        StartTrace.mark("app code")
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        CrashGuard.install(this)
        val failedLast = CrashGuard.lastLaunchFailed()
        safeStart = failedLast
        compass = CompassPreview(this)
        MapSupport.init(application)
        MapStats.watch(window)
        SecureNet.init(this)
        AppUpdate.init(this)
        MapStore.init(this)
        RouteBook.load()
        if (failedLast) {
            // The last start crashed: drop the saved download so it is not restarted, and show why.
            MapStore.abandonDownload()
            MapStore.message = "The app closed last time it started, so the map download was stopped. Start it again from Offline maps. " +
                CrashGuard.lastCrashSummary()
        }
        if (!failedLast) Directions.resumePreparation()
        DemStore.init(this)
        NcnData.init(this)
        NavRuntime.permissionGranted = hasFineLocation()
        NavRuntime.sensorsPresent = sensorSummary()
        loadSettings()
        handleLink(intent)
        purgeOldLogs()
        val prefs = getSharedPreferences("ui", MODE_PRIVATE)
        // The welcome screen is for a fresh install; anyone who already has permission, settings or a map skips it.
        val firstRun = !prefs.getBoolean("first_run_done", false) && !NavRuntime.permissionGranted &&
            getSharedPreferences("settings", MODE_PRIVATE).all.isEmpty() && MapStore.maps.isEmpty()
        if (!firstRun) prefs.edit { putBoolean("first_run_done", true) }
        if (!firstRun) { if (!NavRuntime.permissionGranted) requestPermissions() else ensureSensing() }

        StartTrace.mark("set up")
        // Fill the window with the app's own background so nothing white shows before the first frame.
        setWindowFill(prefs.getBoolean("dark", true))
        // Hold the splash screen until every tab has been drawn, or 5 seconds at most.
        val content = findViewById<android.view.View>(android.R.id.content)
        content.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (!uiReady) return false
                content.viewTreeObserver.removeOnPreDrawListener(this)
                return true
            }
        })
        content.postDelayed({ uiReady = true }, 5000)
        content.postDelayed({ CrashGuard.launchSucceeded() }, 10_000)
        setContent {
            var dark by remember { mutableStateOf(prefs.getBoolean("dark", true)) }
            darkSetter = { dark = it; prefs.edit { putBoolean("dark", it) } }

            // The app's own background shows behind the status and navigation bars, with icons to match.
            DisposableEffect(dark, NavRuntime.palette) {
                setWindowFill(dark)
                val clear = android.graphics.Color.TRANSPARENT
                val style = if (dark) SystemBarStyle.dark(clear) else SystemBarStyle.light(clear, clear)
                this@MainActivity.enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                onDispose { }
            }

            var welcome by remember { mutableStateOf(firstRun) }
            AppTheme(dark) {
                Surface(Modifier.fillMaxSize()) {
                    if (welcome) {
                        LaunchedEffect(Unit) { uiReady = true }
                        tinkersnook.wisian.ui.FirstRunScreen(this@MainActivity) {
                            prefs.edit { putBoolean("first_run_done", true) }
                            welcome = false
                        }
                    } else {
                        MainScreen(dark) {
                            dark = it
                            prefs.edit { putBoolean("dark", it) }
                        }
                    }
                }
            }
        }
    }

    private fun setWindowFill(dark: Boolean) {
        val bg = tinkersnook.wisian.ui.Palettes.backdrop(NavRuntime.palette, dark).background
        window.setBackgroundDrawable(bg.toArgb().toDrawable())
    }

    override fun onStart() {
        super.onStart()
        Nearby.appVisible = true
        CrashGuard.watchMainThread()
        // Gets the road name and map picture for sending ready in the background.
        LocationShare.current()?.let { SendPrep.ensure(it) }
        NavRuntime.permissionGranted = hasFineLocation()
        ensureSensing()
        if (!safeStart) MapStore.poll()
        if (!safeStart && NavRuntime.mapAutoUpdate) MapStore.autoUpdate(NavRuntime.mapsWifiOnly)
        if (!safeStart) BusUpdate.autoUpdate(MapStore.maps.toList(), NavRuntime.mapsWifiOnly)
        if (!safeStart) AppUpdate.autoCheck(NavRuntime.mapsWifiOnly)
        if (!NavRuntime.running) compass.start()
    }

    /** The app was closed (swiped away from recent apps), not rebuilt for a rotation or theme change: end it completely. */
    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing && !isChangingConfigurations) AppExit.now()
    }

    override fun onStop() {
        compass.stop()
        CrashGuard.stopWatching()
        Nearby.appVisible = false
        if (NavRuntime.pauseInBackground && !Nearby.broadcasting) NavService.instance?.let { stopService(Intent(this, NavService::class.java)) }
        super.onStop()
    }

    // ---- settings ------------------------------------------------------
    private fun loadSettings() {
        val s = getSharedPreferences("settings", MODE_PRIVATE)
        NavRuntime.selectedMode = runCatching { Mode.valueOf(s.getString("mode", "FOOT") ?: "FOOT") }
            .getOrDefault(Mode.FOOT)
        NavRuntime.stepLengthM = s.getFloat("step", 0.80f).toDouble()
        for (m in Mode.entries) {
            val (dMin, dMax) = NavRuntime.defaultRange(m)
            val min = s.getFloat("min_" + m.name, dMin.toFloat()).toDouble()
            val max = s.getFloat("max_" + m.name, dMax.toFloat()).toDouble()
            NavRuntime.limitMin[m] = min
            NavRuntime.limitMax[m] = max
            NavRuntime.thresholds[m] = s.getFloat("thr_" + m.name, NavRuntime.defaultThreshold(m).toFloat())
                .toDouble().coerceIn(min, max)
        }
        NavRuntime.speedUnit = s.getInt("speed_unit", 0)
        NavRuntime.coordGrid = s.getBoolean("coord_grid", false)
        NavRuntime.palette = s.getInt("palette", 0).coerceIn(0, 5)
        val custom = (s.getString("custom_colors", null) ?: "").split(",").mapNotNull { it.trim().toIntOrNull() }
        if (custom.size == 4 || custom.size == 7) NavRuntime.customColors = tinkersnook.wisian.ui.Palettes.fullCustom(custom)
        NavRuntime.touchDp = s.getInt("touch_dp", 48).takeIf { it in listOf(48, 64, 80) } ?: 48
        NavRuntime.keepScreenOn = s.getBoolean("keep_screen_on", true)
        NavRuntime.keepDirections = s.getBoolean("keep_directions", false)
        NavRuntime.logKeepDays = s.getInt("log_keep_days", 0)
        NavRuntime.pauseInBackground = s.getBoolean("pause_bg", false)
        NavRuntime.roadMatching = s.getBoolean("road_matching", true)
        NavRuntime.gnssSnap = s.getInt("gnss_snap", 1).coerceIn(0, 2)
        NavRuntime.mapStyle = s.getInt("map_style", 2).coerceIn(0, 2)
        NavRuntime.mapsWifiOnly = s.getBoolean("maps_wifi_only", true)
        NavRuntime.mapAutoUpdate = s.getBoolean("map_auto", false)
        NavRuntime.hillshade = s.getBoolean("hillshade", false)
        NavRuntime.contours = s.getBoolean("contours", false)
        NavRuntime.showRoutes = s.getBoolean("show_routes", true)
        NavRuntime.showMarkers = s.getBoolean("show_markers", true)
        NavRuntime.hiddenRoutes = s.getStringSet("hidden_routes", emptySet())?.toSet() ?: emptySet()
        NavRuntime.tilt3d = s.getBoolean("tilt_3d", false)
        NavRuntime.headingUp = s.getBoolean("heading_up", false)
        NavRuntime.mapRot = 0f
        NavRuntime.glide3dFriction = s.getFloat("glide_3d_friction_v2", 0.6f).coerceIn(0.1f, 1.5f)
        NavRuntime.glide3dBoost = s.getFloat("glide_3d_boost_v2", 2f).coerceIn(0.5f, 3f)
        NavRuntime.footMode = s.getInt("foot_mode", 1).coerceIn(0, 2)
        NavRuntime.cycleMode = s.getInt("cycle_mode", 1).coerceIn(0, 2)
        NavRuntime.bridleMode = s.getInt("bridle_mode", 1).coerceIn(0, 2)
        NavRuntime.horsePaths = s.getBoolean("horse_paths", true)
        NavRuntime.railMode = s.getInt("rail_mode", 1).coerceIn(0, 2)
        NavRuntime.railColour = s.getInt("rail_colour", NavRuntime.railColour)
        NavRuntime.busMode = s.getInt("bus_mode", 1).coerceIn(0, 2)
        NavRuntime.busColour = s.getInt("bus_colour", NavRuntime.busColour)
        NavRuntime.railWidth = s.getInt("rail_w", 1).coerceIn(0, 2)
        NavRuntime.tubeMode = s.getInt("tube_mode", 1).coerceIn(0, 2)
        NavRuntime.fuelMode = s.getInt("fuel_mode", 2).coerceIn(0, 2)
        NavRuntime.fuelColour = s.getInt("fuel_colour", NavRuntime.fuelColour)
        NavRuntime.tubeColour = s.getInt("tube_colour", NavRuntime.tubeColour)
        NavRuntime.tubeWidth = s.getInt("tube_w", 1).coerceIn(0, 2)
        NavRuntime.bridleColour = s.getInt("bridle_colour", NavRuntime.bridleColour)
        NavRuntime.bridleWidth = s.getInt("bridle_w", 1).coerceIn(0, 2)
        NavRuntime.footPaths = s.getBoolean("foot_route_paths", true)
        NavRuntime.routeEffort = s.getInt("route_effort", 1).coerceIn(0, 2)
        NavRuntime.bikePaths = s.getBoolean("bike_paths", true)
        NavRuntime.voiceMask = s.getInt("voice_mask", 1 shl Mode.CAR.ordinal)
        NavRuntime.voiceName = s.getString("voice_name", "") ?: ""
        NavRuntime.voiceSpeed = s.getInt("voice_speed", 1).coerceIn(0, 2)
        NavRuntime.voicePitch = s.getInt("voice_pitch", 1).coerceIn(0, 2)
        NavRuntime.ncnMode = s.getInt("ncn_mode", 1).coerceIn(0, 2)
        NavRuntime.ncnMode = NavRuntime.cycleMode   // one switch now serves cycle paths and cycle routes
        NavRuntime.ncnColour = s.getInt("ncn_colour", NavRuntime.ncnColour)
        NavRuntime.ncnWidth = s.getInt("ncn_w", 1).coerceIn(0, 2)
        NavRuntime.footColour = s.getInt("foot_colour", NavRuntime.footColour)
        NavRuntime.cycleColour = s.getInt("cycle_colour", NavRuntime.cycleColour)
        NavRuntime.routeColour = s.getInt("route_colour", NavRuntime.routeColour)
        NavRuntime.contourColour = s.getInt("contour_colour", 0)
        NavRuntime.hillshadeColour = s.getInt("hillshade_colour", 0)
        NavRuntime.footWidth = s.getInt("foot_w", 1).coerceIn(0, 2)
        NavRuntime.cycleWidth = s.getInt("cycle_w", 1).coerceIn(0, 2)
        NavRuntime.routeWidth = s.getInt("route_w", 1).coerceIn(0, 2)
        NavRuntime.contourWidth = s.getInt("contour_w", 1).coerceIn(0, 2)
        Directions.loadSaved(s.getString("destinations", null))
        for (k in SensorKind.entries) NavRuntime.useSensor[k] = s.getBoolean("use_" + k.name, true)
    }

    override fun saveSettings() {
        getSharedPreferences("settings", MODE_PRIVATE).edit {
            putString("mode", NavRuntime.selectedMode.name)
            putFloat("step", NavRuntime.stepLengthM.toFloat())
            putInt("speed_unit", NavRuntime.speedUnit)
            putBoolean("coord_grid", NavRuntime.coordGrid)
            putInt("palette", NavRuntime.palette)
            putString("custom_colors", NavRuntime.customColors.joinToString(","))
            putInt("touch_dp", NavRuntime.touchDp)
            putBoolean("keep_screen_on", NavRuntime.keepScreenOn)
            putBoolean("keep_directions", NavRuntime.keepDirections)
            putInt("log_keep_days", NavRuntime.logKeepDays)
            putBoolean("pause_bg", NavRuntime.pauseInBackground)
            putBoolean("road_matching", NavRuntime.roadMatching)
            putInt("gnss_snap", NavRuntime.gnssSnap)
            putInt("map_style", NavRuntime.mapStyle)
            putBoolean("maps_wifi_only", NavRuntime.mapsWifiOnly)
            putBoolean("map_auto", NavRuntime.mapAutoUpdate)
            putBoolean("hillshade", NavRuntime.hillshade)
            putBoolean("contours", NavRuntime.contours)
            putBoolean("show_routes", NavRuntime.showRoutes)
            putBoolean("show_markers", NavRuntime.showMarkers)
            putStringSet("hidden_routes", NavRuntime.hiddenRoutes)
            putBoolean("tilt_3d", NavRuntime.tilt3d)
            putBoolean("heading_up", NavRuntime.headingUp)
            putFloat("glide_3d_friction_v2", NavRuntime.glide3dFriction)
            putFloat("glide_3d_boost_v2", NavRuntime.glide3dBoost)
            putInt("foot_mode", NavRuntime.footMode)
            putInt("cycle_mode", NavRuntime.cycleMode)
            putInt("bridle_mode", NavRuntime.bridleMode)
            putBoolean("horse_paths", NavRuntime.horsePaths)
            putInt("rail_mode", NavRuntime.railMode)
            putInt("rail_colour", NavRuntime.railColour)
            putInt("bus_mode", NavRuntime.busMode)
            putInt("bus_colour", NavRuntime.busColour)
            putInt("rail_w", NavRuntime.railWidth)
            putInt("tube_mode", NavRuntime.tubeMode)
            putInt("fuel_mode", NavRuntime.fuelMode)
            putInt("fuel_colour", NavRuntime.fuelColour)
            putInt("tube_colour", NavRuntime.tubeColour)
            putInt("tube_w", NavRuntime.tubeWidth)
            putInt("bridle_colour", NavRuntime.bridleColour)
            putInt("bridle_w", NavRuntime.bridleWidth)
            putBoolean("foot_route_paths", NavRuntime.footPaths)
            putInt("route_effort", NavRuntime.routeEffort)
            putBoolean("bike_paths", NavRuntime.bikePaths)
            putInt("voice_mask", NavRuntime.voiceMask)
            putString("voice_name", NavRuntime.voiceName)
            putInt("voice_speed", NavRuntime.voiceSpeed)
            putInt("voice_pitch", NavRuntime.voicePitch)
            putInt("ncn_mode", NavRuntime.ncnMode)
            putInt("ncn_colour", NavRuntime.ncnColour)
            putInt("ncn_w", NavRuntime.ncnWidth)
            putInt("foot_colour", NavRuntime.footColour)
            putInt("cycle_colour", NavRuntime.cycleColour)
            putInt("route_colour", NavRuntime.routeColour)
            putInt("contour_colour", NavRuntime.contourColour)
            putInt("hillshade_colour", NavRuntime.hillshadeColour)
            putInt("foot_w", NavRuntime.footWidth)
            putInt("cycle_w", NavRuntime.cycleWidth)
            putInt("route_w", NavRuntime.routeWidth)
            putInt("contour_w", NavRuntime.contourWidth)
            putString("destinations", Directions.savedToJson())
            putInt("contour_colour", NavRuntime.contourColour)
        for (m in Mode.entries) {
                putFloat("thr_" + m.name, NavRuntime.thresholdFor(m).toFloat())
                putFloat("min_" + m.name, (NavRuntime.limitMin[m] ?: 0.0).toFloat())
                putFloat("max_" + m.name, (NavRuntime.limitMax[m] ?: 0.0).toFloat())
        }
            for (k in SensorKind.entries) putBoolean("use_" + k.name, NavRuntime.useSensor[k] ?: true)
        }
    }

    override fun restoreDefaults(clearLearned: Boolean) {
        NavRuntime.setMode(Mode.FOOT)
        NavRuntime.setStepLength(0.80)
        for (m in Mode.entries) {
            val (lo, hi) = NavRuntime.defaultRange(m)
            NavRuntime.limitMin[m] = lo
            NavRuntime.limitMax[m] = hi
            NavRuntime.thresholds[m] = NavRuntime.defaultThreshold(m)
        }
        NavService.instance?.setRecalThreshold(NavRuntime.recalThresholdM)
        NavRuntime.speedUnit = 0
        NavRuntime.coordGrid = false
        NavRuntime.palette = 0
        NavRuntime.customColors = tinkersnook.wisian.ui.Palettes.customDefault
        NavRuntime.touchDp = 48
        NavRuntime.keepScreenOn = true
        NavRuntime.keepDirections = false
        NavRuntime.logKeepDays = 0
        NavRuntime.pauseInBackground = false
        NavRuntime.roadMatching = true
        NavRuntime.gnssSnap = 1
        NavRuntime.mapStyle = 2
        NavRuntime.mapsWifiOnly = true
        NavRuntime.mapAutoUpdate = false
        NavRuntime.hillshade = false
        NavRuntime.contours = false
        NavRuntime.showRoutes = true
        NavRuntime.showMarkers = true
        NavRuntime.hiddenRoutes = emptySet()
        NavRuntime.tilt3d = false
        NavRuntime.headingUp = false
        NavRuntime.footMode = 1
        NavRuntime.cycleMode = 1
        NavRuntime.bridleMode = 1
        NavRuntime.horsePaths = true
        NavRuntime.railMode = 1
        NavRuntime.railColour = 0xFFCC79A7.toInt()
        NavRuntime.busMode = 1
        NavRuntime.busColour = 0xFFE69F00.toInt()
        NavRuntime.railWidth = 1
        NavRuntime.tubeMode = 1
        NavRuntime.fuelMode = 2
        NavRuntime.fuelColour = 0xFFD55E00.toInt()
        NavRuntime.tubeColour = 0xFF9E4B86.toInt()
        NavRuntime.tubeWidth = 1
        NavRuntime.bridleColour = 0xFFF9A825.toInt()
        NavRuntime.bridleWidth = 1
        NavRuntime.footPaths = true
        NavRuntime.routeEffort = 1
        NavRuntime.bikePaths = true
        NavRuntime.voiceMask = 1 shl Mode.CAR.ordinal
        NavRuntime.voiceName = ""
        NavRuntime.voiceSpeed = 1
        NavRuntime.voicePitch = 1
        NavRuntime.ncnMode = 1
        NavRuntime.ncnColour = 0xFFFF6F00.toInt()
        NavRuntime.ncnWidth = 1
        NavRuntime.footColour = 0xFFE53935.toInt()
        NavRuntime.cycleColour = 0xFF1E88E5.toInt()
        NavRuntime.routeColour = 0xFFE040FB.toInt()
        NavRuntime.contourColour = 0
        NavRuntime.hillshadeColour = 0
        NavRuntime.footWidth = 1
        NavRuntime.cycleWidth = 1
        NavRuntime.routeWidth = 1
        NavRuntime.contourWidth = 1
        for (k in SensorKind.entries) {
            NavService.instance?.setUseSensor(k, true) ?: run { NavRuntime.useSensor[k] = true }
        }
        darkSetter?.invoke(true)
        if (clearLearned) {
            if (NavService.instance != null) {
                NavService.instance?.resetLearnedSteps()
            } else {
                getSharedPreferences("settings", MODE_PRIVATE).edit {
                    remove("vib_centres"); remove("vib_speeds")
                    remove("step_slow"); remove("step_medium"); remove("step_fast")
                    remove("horse_step_slow"); remove("horse_step_medium"); remove("horse_step_fast")
                }
            }
        }
        saveSettings()
        NavRuntime.message = "Defaults restored."
    }

    // ---- helpers -------------------------------------------------------
    private fun hasFineLocation() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun requestPermissions() {
        val wanted = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) wanted.add(Manifest.permission.POST_NOTIFICATIONS)
        permissionAutoStart.launch(wanted.toTypedArray())
    }

    private fun sensorSummary(): String {
        val sm = getSystemService(SENSOR_SERVICE) as SensorManager
        fun line(type: Int, label: String): String =
            "$label: " + (sm.getDefaultSensor(type)?.name ?: "not present")
        return listOf(
            line(Sensor.TYPE_ACCELEROMETER, "Accelerometer"),
            line(Sensor.TYPE_GYROSCOPE, "Gyroscope"),
            line(Sensor.TYPE_MAGNETIC_FIELD, "Magnetometer"),
            line(Sensor.TYPE_PRESSURE, "Barometer"),
        ).joinToString("\n")
    }

    // ---- AppActions ----------------------------------------------------
    override fun logFiles(): List<File> =
        getExternalFilesDir("logs")?.listFiles { f -> f.extension == "jsonl" }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()

    override fun shareLog(file: File) {
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(send, "Share log"))
    }

    override fun deleteLog(file: File): Boolean = file.delete()

    /** Deletes logs, and the KML/GeoJSON/GPX exported beside them, not changed within the keep period. */
    private fun purgeOldLogs() {
        val days = NavRuntime.logKeepDays
        val dir = getExternalFilesDir("logs") ?: return
        if (days <= 0) return
        Thread {
            val cutoff = System.currentTimeMillis() - days * 86_400_000L
            dir.listFiles { f -> f.extension == "jsonl" && f.lastModified() < cutoff }?.forEach { log ->
                for (ext in listOf("jsonl", "kml", "geojson", "gpx")) File(dir, log.nameWithoutExtension + "." + ext).delete()
            }
        }.apply { isDaemon = true; start() }
    }

    override fun exportGpx(file: File) {
        val gpx = tinkersnook.wisian.ui.LogSummaries.toGpx(file)
        if (gpx == null) {
            NavRuntime.message = "No satellite fixes in this log to export."
            return
        }
        val out = File(file.parentFile, file.nameWithoutExtension + ".gpx")
        out.writeText(gpx)
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", out)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/gpx+xml"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(send, "Export GPX"))
    }

    override fun shareText(title: String, text: String) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, title)
            putExtra(Intent.EXTRA_TEXT, text)
        }
        startActivity(Intent.createChooser(send, title))
    }

    override fun exportTrack(file: File, format: String) {
        val text = if (format == "kml") tinkersnook.wisian.ui.LogSummaries.toKml(file) else tinkersnook.wisian.ui.LogSummaries.toGeoJson(file)
        if (text == null) {
            NavRuntime.message = "No satellite fixes in this log to export."
            return
        }
        val ext = if (format == "kml") "kml" else "geojson"
        val out = File(file.parentFile, file.nameWithoutExtension + "." + ext)
        out.writeText(text)
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", out)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = if (format == "kml") "application/vnd.google-earth.kml+xml" else "application/geo+json"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(send, "Share " + ext.uppercase()))
    }

    private fun routesDir(): File = (getExternalFilesDir("routes") ?: File(filesDir, "routes")).also { it.mkdirs() }

    override fun routeFiles(): List<File> =
        routesDir().listFiles { f -> f.extension == "gpx" }?.sortedByDescending { it.lastModified() } ?: emptyList()

    override fun saveRoute(name: String, points: List<Pair<Double, Double>>): File? = runCatching {
        val base = tinkersnook.wisian.ui.Routes.fileName(name)
        var file = File(routesDir(), "$base.gpx")
        var n = 2
        while (file.exists()) file = File(routesDir(), "$base ($n).gpx").also { n++ }
        file.writeText(tinkersnook.wisian.ui.Routes.toGpx(name.trim().ifEmpty { "Route" }, tinkersnook.wisian.ui.Routes.thin(points)))
        NavRuntime.routesTick++
        file
    }.getOrNull()

    /** The FileProvider only covers the logs folder, so a route is copied there to be shared. */
    override fun shareRoute(file: File) {
        val dir = getExternalFilesDir("logs") ?: filesDir
        val copy = File(dir, file.name)
        file.copyTo(copy, overwrite = true)
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", copy)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/gpx+xml"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(send, "Export route"))
    }

    override fun deleteRoute(file: File): Boolean = file.delete().also {
        RouteBook.forget(file.name)
        NavRuntime.hiddenRoutes -= file.name
        NavRuntime.routesTick++
    }

    /** Renames a route file; false when the name is empty or already used by another route. */
    override fun renameRoute(file: File, name: String): Boolean {
        val target = File(routesDir(), tinkersnook.wisian.ui.Routes.fileName(name) + ".gpx")
        if (name.isBlank() || (target.exists() && target.name != file.name)) return false
        if (target.name == file.name || !file.renameTo(target)) return target.name == file.name
        RouteBook.renameRoute(file.name, target.name)
        if (file.name in NavRuntime.hiddenRoutes) NavRuntime.hiddenRoutes = NavRuntime.hiddenRoutes - file.name + target.name
        NavRuntime.routesTick++
        return true
    }

    override fun importRoute() = importGpxLauncher.launch(arrayOf("*/*"))

    override fun importMarkers() = importGpxLauncher.launch(arrayOf("*/*"))

    override fun exportRoutes(files: List<File>) {
        val names = files.map { it.name }
        shareGpx("Routes") { RouteShare.toGpx(emptyList(), names) }
    }

    override fun exportMarkers(markers: List<Marker>) {
        val copy = markers.toList()
        shareGpx("Markers") { RouteShare.toGpx(copy, emptyList()) }
    }

    /** Builds a GPX document off the main thread and hands it to the share sheet; the FileProvider only covers the logs folder, so it is written there. */
    private fun shareGpx(name: String, build: () -> String) {
        NavRuntime.message = "Preparing $name…"
        Thread {
            runCatching {
                val file = File(getExternalFilesDir("logs") ?: filesDir, "Wisian-$name.gpx")
                file.writeText(build())
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "application/gpx+xml"
                    putExtra(Intent.EXTRA_STREAM, FileProvider.getUriForFile(this@MainActivity, "$packageName.fileprovider", file))
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                runOnUiThread { NavRuntime.message = ""; startActivity(Intent.createChooser(send, "Export $name")) }
            }.onFailure { e -> runOnUiThread { NavRuntime.message = "Could not export: ${e.message}" } }
        }.start()
    }

    override fun importMap() = importMapLauncher.launch(arrayOf("*/*"))

    override fun openUrl(url: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) }
            .onFailure { NavRuntime.message = "No app can open that link." }
    }

    override fun importLog() = importLogLauncher.launch(arrayOf("*/*"))
    override fun exportSettings() = saveSettingsLauncher.launch("gnssbridge-config.json")

    override fun shareSettings() {
        runCatching {
            val dir = getExternalFilesDir("logs") ?: filesDir
            val file = File(dir, "gnssbridge-config.json")
            file.writeText(SettingsFile.toJson(isDark()))
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(send, "Share config"))
        }.onFailure { NavRuntime.message = "Could not share config: ${it.message}" }
    }
    override fun importSettings() = openSettingsLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))

    override fun openBatterySettings() {
        startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    }

    override fun openAppSettings() {
        startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)),
        )
    }

    override fun requestLocation() = requestPermissions()

    override fun resetMountOffset() {
        NavService.instance?.forgetMountOffset()
    }

    override fun resetLearnedSteps() {
        NavService.instance?.resetLearnedSteps()
    }

    // ---- screen --------------------------------------------------------
    @Composable
    private fun MainScreen(dark: Boolean, onDarkChange: (Boolean) -> Unit) {
        StartTrace.mark("first screen composing")
        val running = NavRuntime.running
        var tab by remember { mutableIntStateOf(0) }
        androidx.compose.runtime.SideEffect { NavRuntime.currentTab = tab }
        // The highlight moves at once on a tap; the screen itself changes a frame later, so a heavy screen cannot hold it back.
        var picked by remember { mutableIntStateOf(0) }
        val tabScope = androidx.compose.runtime.rememberCoroutineScope()
        LaunchedEffect(tab) { picked = tab }
        // Each tab is built once and kept, so switching only shows or hides it. All of them are built behind the splash
        // screen (one a frame, each time recorded by StartTrace), which goes once they have been drawn, so nothing is built while the app is in use.
        val built = remember { mutableStateListOf(true, false, false, false, false) }
        val focus = androidx.compose.ui.platform.LocalFocusManager.current
        LaunchedEffect(Unit) {
            androidx.compose.runtime.withFrameNanos { }
            StartTrace.mark("NAV built")
            for (i in intArrayOf(3, 4, 2, 1)) {
                built[i] = true
                androidx.compose.runtime.withFrameNanos { }
                StartTrace.mark(arrayOf("NAV", "SENSORS", "LOGS", "MAPS", "CONFIG")[i] + " built")
            }
            androidx.compose.runtime.withFrameNanos { }
            uiReady = true
            StartTrace.mark("screen drawn")
        }

        // A screen can ask for another tab (Retrace opens NAV).
        LaunchedEffect(NavRuntime.goToTab) {
            val want = NavRuntime.goToTab
            if (want in 0..4) { focus.clearFocus(); built[want] = true; tab = want }
            NavRuntime.goToTab = -1
        }

        // The compass preview runs only while sensing is not running; the engine takes over then.
        LaunchedEffect(running) {
            if (running) compass.stop() else compass.start()
        }

        // Follow the phone's Location switch (a tunnel is simulated by turning it off).
        LaunchedEffect(Unit) {
            val manager = getSystemService(LOCATION_SERVICE) as LocationManager
            while (true) {
                NavRuntime.locationOn = manager.isLocationEnabled
                delay(1000.milliseconds)
            }
        }

        // Keep the screen on, or not, as set in CONFIG.
        LaunchedEffect(NavRuntime.keepScreenOn) {
            if (NavRuntime.keepScreenOn) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }

        // Shown left to right: label, glyph and the index of the screen it opens (the screens below are numbered 0 to 4).
        val tabs = listOf(Triple("NAV", "⌖", 0), Triple("MAPS", "▦", 3), Triple("LOGS", "☰", 2), Triple("CONFIG", "⚙", 4), Triple("SENSORS", "◎", 1))
        Scaffold(
            bottomBar = {
                NavigationBar {
                    tabs.forEach { (name, _, i) ->
                        NavigationBarItem(
                            selected = picked == i,
                            onClick = {
                                focus.clearFocus()
                                picked = i
                                tabScope.launch {
                                    androidx.compose.runtime.withFrameNanos { }
                                    built[i] = true
                                    tab = i
                                }
                            },
                            icon = { tinkersnook.wisian.ui.TabIcon(i) },
                            label = { Text(name, maxLines = 1) },
                            alwaysShowLabel = true,
                            colors = NavigationBarItemDefaults.colors(
                                indicatorColor = MaterialTheme.colorScheme.primary,
                                selectedTextColor = MaterialTheme.colorScheme.primary,
                                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            ),
                        )
                    }
                }
            },
        ) { inner ->
            Box(Modifier.padding(inner).fillMaxSize()) {
                for (i in 0..4) {
                    if (!built[i]) continue
                    // A hidden tab keeps its state but takes no space, is not drawn and gets no touches.
                    val shown = tab == i
                    Box(Modifier.fillMaxSize().layout { m, c ->
                        val p = m.measure(c)
                        if (shown) layout(p.width, p.height) { p.place(0, 0) } else layout(0, 0) {}
                    }) {
                        when (i) {
                            0 -> NavScreen(dark, onDarkChange, this@MainActivity)
                            1 -> SensorsScreen(this@MainActivity)
                            2 -> LogsScreen(dark, this@MainActivity)
                            3 -> MapsScreen(this@MainActivity)
                            else -> ConfigScreen(dark, onDarkChange, this@MainActivity)
                        }
                    }
                }
                tinkersnook.wisian.ui.RouteScreen(this@MainActivity)
                tinkersnook.wisian.ui.MarkerScreen(this@MainActivity)
            }
        }
    }
}
