package tinkersnook.wisian

import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import kotlin.math.cos
import kotlin.math.max
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import android.os.SystemClock
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import tinkersnook.wisian.engine.Coordinates
import tinkersnook.wisian.engine.Mode
import tinkersnook.wisian.engine.NavState
import tinkersnook.wisian.engine.SensorKind
import tinkersnook.wisian.engine.Status
import java.util.Locale

/**
 * What the status area shows, rounded to the precision shown. The screen only redraws when one of these
 * values really changes, instead of every time the engine publishes a fresh status object.
 */
data class UiState(
    val noStart: Boolean,
    val stateName: String,
    val fromNetwork: Boolean = false,
    val errM: Int,
    val secsSinceFix: Int?,
    val distSinceFixM: Int,
    val quality: String,
    val headingSource: String,
    val speedTenths: Int,       // speed in tenths of a metre per second
    val headingDeg: Int?,       // heading in whole degrees, once known
    val stepCount: Int,
    val learnedCm: List<Int>,   // learned step lengths in centimetres (slow, medium, fast); -1 if not learned yet
)

/** A start position taken from the screen, applied by the service shortly after it starts. */
data class StartPosition(val lat: Double, val lon: Double, val confidenceM: Double, val headingDeg: Double?)

/** Live values shared between the sensing service and the screen. */
object NavRuntime {
    var running by mutableStateOf(false)
    var logging by mutableStateOf(false)
    @Volatile
    var status: Status? = null          // the engine's full status; not observed by the screen
    var ui by mutableStateOf<UiState?>(null)
    var message by mutableStateOf("")
    var satsUsed by mutableIntStateOf(0)
    var accuracyM by mutableStateOf<Double?>(null)
    var constellations by mutableStateOf("")
    var sensorsPresent by mutableStateOf("")
    var logFileName by mutableStateOf("")
    var markText by mutableStateOf("")            // confirmation shown under the Mark buttons
    var markCount by mutableIntStateOf(0)

    /**
     * Settings chosen on the screen. The service reads them when it starts, and a running
     * service is updated straight away. Call these instead of calling the service directly,
     * so a choice made before pressing Start is not lost.
     */
    var selectedMode by mutableStateOf(Mode.FOOT)
    /** A travel mode that seems to fit better than the selected one, offered on the map; null for none. */
    var modeSuggestion by mutableStateOf<Mode?>(null)
    var stepLengthM by mutableDoubleStateOf(0.80)

    /** Recalibrate limit per travel mode, in metres, and the slider range each mode offers. */
    val thresholds = mutableStateMapOf<Mode, Double>().apply { Mode.entries.forEach { put(it, defaultThreshold(it)) } }
    val limitMin = mutableStateMapOf<Mode, Double>().apply { Mode.entries.forEach { put(it, defaultRange(it).first) } }
    val limitMax = mutableStateMapOf<Mode, Double>().apply { Mode.entries.forEach { put(it, defaultRange(it).second) } }

    fun defaultThreshold(m: Mode): Double = when (m) {
        Mode.FOOT, Mode.BIKE, Mode.HORSE -> 50.0
        Mode.CAR, Mode.BUS, Mode.TRAIN -> 100.0
    }

    /** Smallest and largest limit, in metres, the slider offers for a mode. */
    fun defaultRange(m: Mode): Pair<Double, Double> = when (m) {
        Mode.FOOT -> Pair(5.0, 100.0)
        Mode.BIKE, Mode.HORSE -> Pair(10.0, 250.0)
        Mode.CAR, Mode.BUS, Mode.TRAIN -> Pair(25.0, 500.0)
    }

    fun thresholdFor(m: Mode): Double = thresholds[m] ?: defaultThreshold(m)

    /** The limit for the selected travel mode. */
    val recalThresholdM: Double get() = thresholdFor(selectedMode)

    fun setMode(m: Mode) {
        // The view scale follows the mode's recalibrate limit; rescale the zoom so the map keeps the size on screen.
        zoom = (zoom * (max(thresholdFor(m), 10.0) / max(thresholdFor(selectedMode), 10.0))).toFloat()
        selectedMode = m
        NavService.instance?.setMode(m)
        NavService.instance?.setRecalThreshold(thresholdFor(m))
    }

    fun setRecalThreshold(metres: Double) {
        thresholds[selectedMode] = metres
        NavService.instance?.setRecalThreshold(metres)
    }

    /** Sets the slider range for a mode and keeps its limit inside it. */
    fun setLimitRange(m: Mode, min: Double, max: Double) {
        limitMin[m] = min
        limitMax[m] = max
        val current = thresholdFor(m)
        val clamped = current.coerceIn(min, max)
        if (clamped != current) {
            thresholds[m] = clamped
            if (m == selectedMode) NavService.instance?.setRecalThreshold(clamped)
        }
    }

    fun setStepLength(metres: Double) {
        stepLengthM = metres
        NavService.instance?.setStepLength(metres)
    }

    /** The phone reports that its compass needs calibrating (low accuracy). Move it in a figure of eight. */
    @Volatile var mountOffsetDeg: Int? = null        // degrees the phone points right of travel (negative: left), once learned
    var compassNeedsCalibration by mutableStateOf(false)

    // ---- live sensor values for the SENSORS tab (written by the service, shown when sensorTick changes) ----
    @Volatile var liveAccel: DoubleArray? = null     // m/s^2
    @Volatile var liveGyro: DoubleArray? = null      // rad/s
    @Volatile var liveMag: DoubleArray? = null       // microtesla
    @Volatile var livePressureHpa: Double? = null
    var sensorTick by mutableIntStateOf(0)

    // ---- track drawn on the NAV screen ----
    class TrackPoint(val x: Double, val y: Double, val gnss: Boolean)

    private val trackLock = Any()
    private val trackPoints = ArrayList<TrackPoint>()
    var trackTick by mutableIntStateOf(0)
    var trackExtentM by mutableIntStateOf(0)

    fun addTrackPoint(x: Double, y: Double, gnss: Boolean) {
        synchronized(trackLock) {
            trackPoints.add(TrackPoint(x, y, gnss))
            if (trackPoints.size > MAX_TRACK_POINTS) trackPoints.removeAt(0)
            var minX = x
            var maxX = x
            var minY = y
            var maxY = y
            for (p in trackPoints) {
                if (p.x < minX) minX = p.x
                if (p.x > maxX) maxX = p.x
                if (p.y < minY) minY = p.y
                if (p.y > maxY) maxY = p.y
            }
            trackExtentM = max(maxX - minX, maxY - minY).roundIntOrZero()
        }
        trackTick++
    }

    fun snapshotTrack(): List<TrackPoint> = synchronized(trackLock) { ArrayList(trackPoints) }

    fun clearTrack() {
        synchronized(trackLock) { trackPoints.clear() }
        trackExtentM = 0
        trackTick++
    }

    private const val MAX_TRACK_POINTS = 3000

    // ---- breadcrumbs of the current recording, in memory only, for finding the way back ----
    private val crumbLock = Any()
    private val crumbs = ArrayList<DoubleArray>()

    /** Adds a position to the breadcrumbs when it is at least 8 m from the last one. */
    fun addCrumb(lat: Double, lon: Double) {
        synchronized(crumbLock) {
            val last = crumbs.lastOrNull()
            if (last != null && tinkersnook.wisian.engine.Router.dist(last[0], last[1], lat, lon) < 8.0) return
            crumbs.add(doubleArrayOf(lat, lon))
            if (crumbs.size > MAX_CRUMBS) crumbs.removeAt(0)
        }
        crumbCount = crumbs.size
    }

    fun clearCrumbs() {
        synchronized(crumbLock) { crumbs.clear() }
        crumbCount = 0
    }

    var crumbCount by mutableIntStateOf(0)
    private const val MAX_CRUMBS = 6000

    /** A screen to switch to (0 NAV, 1 SENSORS, 2 LOGS, 3 MAPS, 4 CONFIG), or -1. The main screen takes it and resets it. */
    var goToTab by mutableIntStateOf(-1)
    var mapsSection by mutableIntStateOf(-1)         // section MAPS opens on: 0 My maps, 1 Map sources, 2 Updates; -1 leaves it as is

    /** Keep where the traveller was going, and the planned route, in each log recorded while following Directions. */
    var keepDirections by mutableStateOf(false)

    /** Logs older than this many days are deleted when the app opens; 0 keeps them for ever. */
    var logKeepDays by mutableIntStateOf(0)

    // ---- display and units (remembered between runs) ----
    var speedUnit by mutableIntStateOf(0)         // 0 mph, 1 km/h, 2 m/s; mph also means feet and miles
    val imperial: Boolean get() = speedUnit == 0
    var palette by mutableIntStateOf(0)           // 0 standard, 1 deutan, 2 protan, 3 tritan, 4 monochrome, 5 custom
    var customColors by mutableStateOf(tinkersnook.wisian.ui.Palettes.customDefault)
    var touchDp by mutableIntStateOf(48)          // 48, 64 or 80: size of buttons
    var keepScreenOn by mutableStateOf(true)
    var mapStyle by mutableIntStateOf(2)             // map theme: 0 dark, 1 light, 2 follow the app
    var mapsWifiOnly by mutableStateOf(true)      // map downloads wait for Wi-Fi
    var mapAutoUpdate by mutableStateOf(false)    // check weekly when the app opens, update on Wi-Fi
    /** Short note about the map (e.g. position outside it); empty when all is well. */
    var mapNote by mutableStateOf("")
    var networkNote by mutableStateOf("")         // why the last locate attempt found no network position, shown with the "No position yet" message
    var locating by mutableStateOf(false)         // NAV centre button is waiting for a first position
    val mapTheme: Int get() = 0                   // the standard map style only; light or dark comes from mapStyle
    var hillshade by mutableStateOf(false)
    var contours by mutableStateOf(false)
    var showRoutes by mutableStateOf(true)        // saved routes drawn on the map
    var showMarkers by mutableStateOf(true)       // markers drawn on the map
    var hiddenRoutes by mutableStateOf<Set<String>>(emptySet())   // saved routes left off the map, by file name
    var tilt3d by mutableStateOf(false)           // the map tilted to look ahead
    var sendSheet by mutableStateOf(false)        // the send-my-location sheet is open
    var emergencySheet by mutableStateOf(false)  // the Emergency sheet is open
    var coordGrid by mutableStateOf(false)       // the position box shows the map (grid) reference instead of latitude and longitude
    var hello by mutableStateOf<LocationShare.Hello?>(null)         // an introduction that arrived and is waiting to be accepted
    var incoming by mutableStateOf<LocationShare.Incoming?>(null)   // a position that arrived and is showing
    var phoneHeading by mutableStateOf<Int?>(null)   // the phone's own compass heading, only while the engine has none
    var headingUp by mutableStateOf(false)        // the map turns so the way ahead is up; off keeps north up
    var mapRot by mutableFloatStateOf(0f)              // degrees the map is turned clockwise on screen: minus the smoothed heading while heading-up, else 0
    var visibleW = 0f                             // size in pixels of the map area on screen, set by the layout
    var visibleH = 0f
    @Volatile var mapZoomLevel = 0.0              // map zoom level as last set, to decide when marker names show
    @Volatile var viewPpm = 1f                    // pixels per metre of the NAV view as last drawn, for the benchmark
    var benchReload by mutableIntStateOf(0)          // bumped by the benchmark to reload the map
    var glide3dFriction by mutableFloatStateOf(0.6f)   // developer: friction of an up/down fling in 3D, lower glides further
    var glide3dBoost by mutableFloatStateOf(2f)        // developer: speed multiplier of an up/down fling in 3D
    var tileThreads by mutableIntStateOf(0)          // benchmark only: tile-drawing threads, 0 for automatic
    var mapOff by mutableStateOf(false)           // benchmark only: draw no map, to time everything else
    var footMode by mutableIntStateOf(1)             // footpaths on the map: 0 off, 1 auto (drawn when travelling on foot), 2 on
    var cycleMode by mutableIntStateOf(1)            // cycle paths: 0 off, 1 auto (drawn when on a bike), 2 on
    var bridleMode by mutableIntStateOf(1)           // bridleways: 0 off, 1 auto (drawn when on a horse), 2 on
    var horsePaths by mutableStateOf(true)        // riding directions: false shortest, true favour bridleways
    var footPaths by mutableStateOf(true)         // walking directions: false shortest, true favour footpaths
    var routeEffort by mutableIntStateOf(1)          // long walks, found in stages: 0 quick (as found), 1 balanced (checked for shortcuts), 2 thorough (checked until nothing more is found)
    var bikePaths by mutableStateOf(true)         // cycling directions: false shortest, true favour cycle paths
    var voiceMask by mutableIntStateOf(1 shl Mode.CAR.ordinal)  // travel modes whose turns are spoken: one bit per mode, driving on to start with
    var voiceName by mutableStateOf("")           // the speech engine's voice for directions; empty for its default
    var voiceSpeed by mutableIntStateOf(1)           // 0 slower, 1 normal, 2 faster
    var voicePitch by mutableIntStateOf(1)           // 0 lower, 1 normal, 2 higher
    fun voiceOn(mode: Mode): Boolean = voiceMask and (1 shl mode.ordinal) != 0
    fun setVoice(mode: Mode, on: Boolean) { voiceMask = if (on) voiceMask or (1 shl mode.ordinal) else voiceMask and (1 shl mode.ordinal).inv() }
    var ncnMode by mutableIntStateOf(1)              // National Cycle Network routes: 0 off, 1 auto (drawn when on a bike), 2 on
    var ncnColour by mutableIntStateOf(0xFFFF6F00.toInt())
    var ncnWidth by mutableIntStateOf(1)
    var footColour by mutableIntStateOf(0xFFE53935.toInt())
    var cycleColour by mutableIntStateOf(0xFF1E88E5.toInt())
    var bridleColour by mutableIntStateOf(0xFFF9A825.toInt())
    var railMode by mutableIntStateOf(1)             // railways: 0 off, 1 auto (drawn in Train mode), 2 on
    var railColour by mutableIntStateOf(0xFFCC79A7.toInt())
    var busMode by mutableIntStateOf(1)              // bus stops and route numbers: 0 off, 1 auto (drawn in Bus mode), 2 on
    var busColour by mutableIntStateOf(0xFFE69F00.toInt())
    var railWidth by mutableIntStateOf(1)
    var fuelColour by mutableIntStateOf(0xFFD55E00.toInt())
    var fuelMode by mutableIntStateOf(2)             // Petrol and charging symbols on the map: 0 off, 1 auto (driving only), 2 on
    var tubeMode by mutableIntStateOf(1)             // Underground: 0 off (directions walk instead), 1 auto (drawn in Train mode), 2 on
    var tubeColour by mutableIntStateOf(0xFF9E4B86.toInt())
    var tubeWidth by mutableIntStateOf(1)
    var routeColour by mutableIntStateOf(0xFFE040FB.toInt())
    var contourColour by mutableIntStateOf(0)        // 0: automatic, a brown that suits the map's light or dark
    var hillshadeColour by mutableIntStateOf(0)      // 0: the default shadow colour (black)
    var footWidth by mutableIntStateOf(1)            // line thickness levels: 0 thin, 1 medium, 2 thick
    var cycleWidth by mutableIntStateOf(1)
    var bridleWidth by mutableIntStateOf(1)
    var routeWidth by mutableIntStateOf(1)
    var contourWidth by mutableIntStateOf(1)

    /** Multiplier for a line thickness level. */
    fun widthFactor(level: Int): Float = when (level) { 0 -> 0.6f; 2 -> 1.7f; else -> 1f }

    /** Colours for footpaths and cycle paths to draw now (0 for none), following the switches and the travel mode. */
    fun trailColours(): Pair<Int, Int> = Pair(
        if (footMode == 2 || (footMode == 1 && selectedMode == Mode.FOOT)) footColour else 0,
        if (cycleMode == 2 || (cycleMode == 1 && selectedMode == Mode.BIKE)) cycleColour else 0,
    )

    /** Colour for bridleways to draw now; 0 for none. */
    fun bridleColourNow(): Int = if (bridleMode == 2 || (bridleMode == 1 && selectedMode == Mode.HORSE)) bridleColour else 0

    /** Colour for railway lines to draw now; 0 for none. */
    fun railColourNow(): Int = if (railMode == 2 || (railMode == 1 && selectedMode == Mode.TRAIN)) railColour else 0

    /** Colour for the Fuel Stops layer (petrol stations and charging points) to draw now; 0 for none. */
    fun fuelColourNow(): Int = if (fuelMode == 2 || (fuelMode == 1 && selectedMode == Mode.CAR)) fuelColour else 0

    /** Colour for the Underground to draw now; 0 for none. */
    fun tubeColourNow(): Int = if (tubeMode == 2 || (tubeMode == 1 && selectedMode == Mode.TRAIN)) tubeColour else 0

    /** Colour for the bus stops and their route numbers to draw now (where the map has a bus file); 0 for none. */
    fun busColourNow(): Int = if (busMode == 2 || (busMode == 1 && selectedMode == Mode.BUS)) busColour else 0

    /** Colour for the National Cycle Network routes to draw now; 0 for none (switched off, not on a bike, or not downloaded). */
    fun ncnColourNow(): Int =
        if (NcnData.ready && (ncnMode == 2 || (ncnMode == 1 && selectedMode == Mode.BIKE))) cycleColour else 0

    /** Whether directions for [mode] favour paths over the shortest way (foot, bike and horse only). */
    fun pathsFor(mode: Mode): Boolean = when (mode) { Mode.FOOT -> footPaths; Mode.BIKE -> bikePaths; Mode.HORSE -> horsePaths; else -> false }

    @Volatile var routeLines: List<RouteLine> = emptyList()   // the saved routes on the map, for tapping them
    var markerScreen by mutableStateOf(false)   // the markers screen is open
    var layersOpen by mutableStateOf(false)     // the Layers sheet on NAV is open
    var currentTab by mutableIntStateOf(0)      // the tab on screen: 0 NAV, 1 SENSORS, 2 LOGS, 3 MAPS, 4 CONFIG (other tabs stay alive but hidden)
    var reviewRoute by mutableStateOf<String?>(null)   // a saved route to open for review on the LOGS tab (file name)
    var routeScreen by mutableStateOf<String?>(null)   // route screen open: null closed, else the route file name to expand (empty for none)
    var routesTick by mutableIntStateOf(0)           // bumped when saved routes change
    var pauseInBackground by mutableStateOf(false)   // stop sensing when the app is not on screen

    // ---- source masks: seconds left, 0 when the source is on, -1 when it is off until switched back on ----
    var simRemainingS by mutableIntStateOf(0)        // GNSS
    var gnssPaused by mutableStateOf(false)       // the satellite receiver is stopped (switched off, hidden, and not recording)
    var cellPaused by mutableStateOf(false)       // the mobile-network position is stopped the same way
    var sensorsSlowed by mutableStateOf(false)    // gyroscope, compass and barometer on slower rates while the phone rests
    var cellOffRemainingS by mutableIntStateOf(0)    // mobile-network position
    var offChoice by mutableIntStateOf(0)            // how long a source stays off when switched off: index into the SENSORS presets
    var roadMatching by mutableStateOf(true)      // snap to roads and paths of the default map while GNSS is out
    var gnssSnap by mutableIntStateOf(1)          // with GNSS: 0 raw fixes, 1 snap when sure, 2 always snap
    var cellLat by mutableDoubleStateOf(0.0)            // latest mobile-network position, valid when cellAccM > 0
    var cellLon by mutableDoubleStateOf(0.0)
    var netAccM by mutableDoubleStateOf(0.0)            // accuracy of the latest network-provider fix of any kind, 0 if none yet
    var netAtMs by mutableLongStateOf(0L)             // when it arrived (uptime ms)
    var cellAccM by mutableDoubleStateOf(0.0)

    // ---- NAV map view and set-position mode ----
    var zoom by mutableFloatStateOf(1f)
    var minZoom by mutableFloatStateOf(0.1f)           // how far the NAV view may zoom out; the map sets it so the map never draws below its safe level
    /** Asks the map for a frame at once; set by the map view and called after each pan step so the map and the track move together. */
    var mapSync: (() -> Unit)? = null
    var panE by mutableDoubleStateOf(0.0)               // how far the view is panned from the position, metres east
    var panN by mutableDoubleStateOf(0.0)               // and north
    var settingPosition by mutableStateOf(false)
    var setLat by mutableDoubleStateOf(0.0)
    var setLon by mutableDoubleStateOf(0.0)
    var refLat by mutableDoubleStateOf(0.0)          // where the marker offset is measured from
    var refLon by mutableDoubleStateOf(0.0)
    var haveRef by mutableStateOf(false)
    private var savedCoordText = ""

    // Published by the map view: the point it is anchored on before panning, the point at its centre, and how many
    // times the track scale it is drawn at (a preview with no position is drawn larger). Invalid with no map.
    var anchorValid by mutableStateOf(false)
    var anchorLat by mutableDoubleStateOf(0.0)
    var anchorLon by mutableDoubleStateOf(0.0)
    var viewLat by mutableDoubleStateOf(0.0)
    var viewLon by mutableDoubleStateOf(0.0)
    var mapK by mutableDoubleStateOf(1.0)

    /** Metres per degree of latitude. */
    private const val M_PER_DEG = 111320.0

    /** The estimate's position, or null before a start. */
    fun estimate(): Pair<Double, Double>? {
        val s = status ?: return null
        return if (s.state == NavState.NO_START) null else Pair(s.lat, s.lon)
    }

    /** Enters set-position mode with the marker at the centre of the view (the estimate, unless the view was panned). */
    fun beginSetPosition() {
        val anchor = if (anchorValid) Pair(anchorLat, anchorLon) else null
        val base = anchor ?: estimate() ?: Coordinates.parseLatLon(coordText) ?: Pair(0.0, 0.0)
        val start = if (anchorValid) Pair(viewLat, viewLon) else base
        savedCoordText = coordText
        setLat = start.first
        setLon = start.second
        refLat = base.first
        refLon = base.second
        haveRef = true
        coordText = coordString(setLat, setLon)
        if (headingText.isEmpty()) {
            status?.let { if (it.headingSource.name != "NONE") headingText = String.format(Locale.US, "%.0f", it.headingDeg) }
        }
        editing = true
        settingPosition = true
    }

    /** Leaves set-position mode; unless [keep], the coordinates go back to what they were. The view re-centres. */
    fun cancelSetPosition(keep: Boolean = false) {
        if (settingPosition && !keep) coordText = savedCoordText
        settingPosition = false
        coordsTyped = false
        editing = false
        haveRef = false
        panE = 0.0
        panN = 0.0
    }

    /** True after coordinates were typed while setting a position, so the field is not rewritten until the map is moved by hand. */
    var coordsTyped = false

    /** While setting a position the marker sits at the middle of the map: its coordinates follow the map's centre. */
    fun syncSetFromView() {
        if (!settingPosition || !anchorValid) return
        setLat = viewLat
        setLon = viewLon
        if (!coordsTyped) coordText = coordString(setLat, setLon)
    }

    /** Moves the map so that a place is at its middle. */
    fun showPlace(lat: Double, lon: Double) {
        if (!anchorValid) return
        panN = (lat - anchorLat) * M_PER_DEG / mapK
        panE = (lon - anchorLon) * M_PER_DEG * cos(Math.toRadians(anchorLat)) / mapK
    }

    /** Moves the map so that typed coordinates are under the marker. */
    fun panToTyped(lat: Double, lon: Double) {
        if (!anchorValid) return
        panN = (lat - anchorLat) * M_PER_DEG / mapK
        panE = (lon - anchorLon) * M_PER_DEG * cos(Math.toRadians(anchorLat)) / mapK
        coordsTyped = true
    }

    // ---- position fields ----
    var permissionGranted by mutableStateOf(false)
    var locationOn by mutableStateOf(true)      // phone location services
    /** A position as the position box shows it: the grid reference when chosen and in Great Britain, otherwise latitude and longitude. */
    fun coordString(lat: Double, lon: Double): String =
        (if (coordGrid) tinkersnook.wisian.engine.GridRef.format(lat, lon) else null) ?: String.format(Locale.US, "%.6f, %.6f", lat, lon)

    /** Chooses how the position box shows a position, keeping the position it shows. */
    fun chooseCoordGrid(on: Boolean) {
        val keep = Coordinates.parseLatLon(coordText)
        coordGrid = on
        (if (settingPosition || coordsTyped) keep else estimate())?.let { coordText = coordString(it.first, it.second) }
    }

    var coordText by mutableStateOf("")
    var headingText by mutableStateOf("")
    var accuracyText by mutableStateOf("5")
    var editing by mutableStateOf(false)        // the user is typing: stop overwriting the fields
    @Volatile
    var pendingStart: StartPosition? = null

    /** What the position or speed rests on when it is not plain GNSS or a calibrated estimate; empty when nothing needs saying. */
    var basisNote by mutableStateOf("")

    /** Whether the phone can read a mobile mast right now (false in airplane mode or with no signal). */
    var mastHeard by mutableStateOf(false)

    /** The result of the last target-button position check, shown under the map for a few seconds. */
    var verifyNote by mutableStateOf("")

    /** Called a few times a second by the service. Updates the screen state only when something shown has changed. */
    fun publish(s: Status) {
        status = s
        val note = when {
            s.state == NavState.NO_START -> ""
            s.state != NavState.GNSS && s.matchKind != null -> "Matched to a " + s.matchKind.lowercase() + " on the map."
            s.state != NavState.GNSS && (s.coarseSecs ?: Double.MAX_VALUE) < 90.0 -> "Mobile network fix in use: position is rough."
            s.state != NavState.GNSS && s.speedGuess -> "Speed is a rough guess: no shaking table learned for this bike yet."
            else -> ""
        }
        if (note != basisNote) basisNote = note
        val next = UiState(
            noStart = s.state == NavState.NO_START,
            stateName = s.state.name.replace('_', ' '),
            fromNetwork = s.fromNetwork,
            errM = s.errM.roundIntOrZero(),
            secsSinceFix = s.secsSinceFix?.toInt(),
            distSinceFixM = s.distSinceFixM.roundIntOrZero(),
            quality = s.quality,
            headingSource = s.headingSource.name.lowercase(),
            speedTenths = (s.speed * 10.0).roundIntOrZero(),
            headingDeg = if (s.headingSource.name == "NONE") null else s.headingDeg.roundIntOrZero() % 360,
            stepCount = s.stepCount,
            learnedCm = s.stepLearned.map { if (it.isNaN()) -1 else (it * 100.0).roundIntOrZero() },
        )
        if (next != ui) ui = next
        applyLiveStatus(s)
    }

    private var lastFieldUpdate = 0L

    /**
     * While sensing runs, the fields follow the engine's current position, error and heading (once a second),
     * unless the user is typing a position of their own.
     */
    fun applyLiveStatus(s: Status) {
        if (!running || editing || s.state == NavState.NO_START) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastFieldUpdate < FIELD_UPDATE_MS) return
        lastFieldUpdate = now
        coordText = coordString(s.lat, s.lon)
        accuracyText = String.format(Locale.US, "%.1f", s.errM)
        headingText = if (s.headingSource.name == "NONE") "" else String.format(Locale.US, "%.0f", s.headingDeg)
    }

    private const val FIELD_UPDATE_MS = 1000L

    /** A compass reading from the screen's own preview, used while sensing is not running. */
    fun onCompassReading(degrees: Double) {
        if (running || editing) return
        headingText = String.format(Locale.US, "%.0f", degrees)
    }

    /** Per-sensor switch: a sensor that is on feeds the position engine and is written to the log. */
    val useSensor = mutableStateMapOf<SensorKind, Boolean>().apply { SensorKind.entries.forEach { put(it, true) } }
}

/** Rounds like Math.round, so a NaN from the engine reads as 0 instead of throwing. */
fun Double.roundOrZero(): Long = if (isNaN()) 0L else roundToLong()

fun Double.roundIntOrZero(): Int = if (isNaN()) 0 else roundToInt()
