package tinkersnook.wisian

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tinkersnook.wisian.engine.BusNet
import tinkersnook.wisian.engine.JourneySteps
import tinkersnook.wisian.engine.BusTrip
import tinkersnook.wisian.engine.CoarseGrids
import tinkersnook.wisian.engine.MapMatcher
import tinkersnook.wisian.engine.Mode
import tinkersnook.wisian.engine.RoadKind
import tinkersnook.wisian.engine.RoadWay
import tinkersnook.wisian.engine.RoutePlan
import tinkersnook.wisian.engine.RoutePreference
import tinkersnook.wisian.engine.NetBuilder
import tinkersnook.wisian.engine.NetData
import tinkersnook.wisian.engine.NetRoute
import tinkersnook.wisian.engine.StationNetwork
import tinkersnook.wisian.engine.Staged
import tinkersnook.wisian.engine.TrackGraph
import tinkersnook.wisian.engine.TrainTimetable
import tinkersnook.wisian.engine.Router
import tinkersnook.wisian.ui.distanceText
import tinkersnook.wisian.ui.sizeText
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

/** A place to go to, by name. */
class Destination(val name: String, val lat: Double, val lon: Double)

/** One way to make a bus journey: the route to draw, what to tell the rider (in order), and a short label for choosing it. */
/** A bus stop tapped on the map, with the routes that leave from it (route, destination, minutes between buses). */
class BusStopCard(val name: String, val lat: Double, val lon: Double, val services: List<Triple<String, String, Int>>)

/** One way by bus: its route, the steps in [lines] (the first is the stop boarded at) and, for each, the metres along [plan] at which it starts. */
class BusOption(val plan: RoutePlan, val lines: List<String>, val label: String, val at: List<Double> = emptyList(), val arrives: Long = Long.MAX_VALUE,
    val running: Boolean = true, val missed: String = "")   // [missed]: the route that cannot be caught today

/**
 * Directions: finds a route from the estimate to a destination over the roads and paths of the default offline map,
 * keeps it while travelling, finds another when the traveller leaves it, and looks places up in the map's name index.
 */
object Directions {
    private const val STAGED_WALK_M = 150_000.0 // on foot or horseback a trip this long is found in stages: main roads alone do not join up for a walker
    private const val STAGED_M = 400_000.0      // by car or bike, from here (and when the whole trip does not fit the phone) it is found in stages too
    private const val STAGE_LEG_M = 50_000.0    // length of one stage
    /** The most passes a walker's staged route is searched again in windows to shorten it (see [Staged.polishAll]), for the Config choices Quick, Balanced and Thorough; and the share of its length that two passes in a row must each save for the search to go on. */
    private val POLISH_PASSES = intArrayOf(0, 3, 8)
    private const val POLISH_MIN_GAIN = 0.0025
    private const val LONG_M = 30_000.0        // from here a route takes a while to find, and the search stays narrow to save memory
    private const val LONG_MAX_WAYS = 250_000
    private const val GUIDE_SHARE = 0.15f         // the share of the progress bar for reading the main roads before the stages begin
    private const val GUIDE_MARGIN = 0.25      // the picture of the roads for a long trip reaches this share of the distance between the two places beyond the box round them
    private const val GUIDE_SNAP_M = 40_000.0  // the guide starts and ends at roads this near the two places
    private const val NEAR_END_M = 3_000.0     // on a long trip, every road is read within this distance of the start and the destination
    private const val NATIONAL_MAX_RANGE_M = 1_000_000.0 // furthest trip by train when the national railway is on the phone
    private const val TRAIN_MAX_RANGE_M = 400_000.0 // furthest trip by train: only the railway is read, which is far less than the roads
    private const val AT_STATION_M = 150.0         // a destination this close to a station is that station
    private const val STATION_REACH_M = 8_000.0     // furthest a station may be from the position or the destination
    private const val ARRIVED_M = 25.0
    private const val STATION_CLOSED_M = 250.0         // track this close to a closed station cannot be used
    private const val SECTION_TRIM_M = 100.0           // the ends of a closed stretch are left open, so the stations either side still work
    private const val OFF_ROUTE_S = 6_000L
    private const val ROUTE_START_TRIM_M = 91.4       // a saved route that begins at the person leaves out its first 300 feet
    private const val RESTART_JUMP_M = 150.0      // a position set further than this beyond where the person could have travelled starts the search again

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // ---- what the screens show ----
    var destination by mutableStateOf<Destination?>(null)
    /** True from the start of a new trip until the open map is known to cover it; no directions card shows meanwhile. */
    var deciding by mutableStateOf(false)
    var plan by mutableStateOf<RoutePlan?>(null)
    /** How many times [swap] has been used; the toggle icons turn by it so the card and the map show the same state. */
    var swapCount by mutableIntStateOf(0)
    var sameRoute by mutableStateOf(false)        // both settings were tried and gave the same route
    var other by mutableStateOf<RoutePlan?>(null) // the route the other shortest/paths setting gives, kept for an instant switch; null when it is the same route
    var busy by mutableStateOf(false)
    var progress by mutableFloatStateOf(0f)            // share of the map read while finding a route
    var preparing by mutableStateOf(false)        // Train mode: the railway is being worked out from the map (first run on a map only)
    var prepProgress by mutableFloatStateOf(0f)        // share of that done, 0 to 1
    var prepared by mutableStateOf(false)         // the railway was worked out during the route being found
    var report by mutableStateOf<String?>(null)   // diagnostic account of the last bike route
    var note by mutableStateOf("")                // what is happening, or why there is no route
    var leftM by mutableDoubleStateOf(0.0)              // distance still to go
    var alongM by mutableDoubleStateOf(0.0)             // distance already travelled along the route
    var choosing by mutableStateOf(false)         // choosing a place on the map
    var chooseNote by mutableStateOf("")          // why the chosen place could not be used as the start
    var panelExpanded by mutableStateOf(true)     // the directions card is open (true) or folded down to the destination and distance
    var waiting by mutableStateOf(false)          // destination chosen, waiting for the position to be known
    var retracing by mutableStateOf(false)        // following a recorded track backwards rather than a route over the map
    val saved = mutableStateListOf<Destination>()
    var startStation by mutableStateOf<Destination?>(null)  // Train mode: the station to start from, instead of the nearest to the position
    var startAboard by mutableStateOf(false)                // Train mode: already on the train or at the station, so no walk to the start station
    var stops by mutableStateOf<List<Pair<Station, Double>>>(emptyList())  // Train mode: the stations the route passes, with the metres along it
    var pickingStart by mutableStateOf(false)               // Train mode: waiting for a station to be tapped as the start
    var stationCard by mutableStateOf<Station?>(null)       // a station tapped on the map, offering start and destination
    var pickingBlocked by mutableStateOf(false)             // Train mode: waiting for a station that cannot be used to be tapped
    var closedStations by mutableStateOf<List<Station>>(emptyList())   // Train mode: stations marked closed for this journey
    private var closedSections: List<List<Pair<Double, Double>>> = emptyList()   // Train mode: stretches of track marked closed for this journey
    var disruptions by mutableIntStateOf(0)                    // how many stations and stretches are closed
    var changes by mutableIntStateOf(0)                        // Train mode: changes of train on the route shown
    var busStopCard by mutableStateOf<BusStopCard?>(null)   // a bus stop tapped on the map: its routes, and start or destination
    var busOptions by mutableStateOf<List<BusOption>>(emptyList())   // Bus mode: the ways found, the quickest first
    var busChoice by mutableIntStateOf(0)                      // Bus mode: which of them is shown
    private var otherChanges = 0
    var itinerary by mutableStateOf<List<String>>(emptyList())   // Train mode, from the timetable: the summary line, then each train, ride and walk
    var itineraryAt: List<Double> = emptyList()                  // metres along the route at which each of those lines begins
    private var otherItinerary: List<String> = emptyList()
    private var otherItineraryAt: List<Double> = emptyList()
    private var otherStops: List<Pair<Station, Double>> = emptyList()
    private var typicalNote = ""                                    // shown on the journey when its times may be out of date or services may differ
    private var noTrains = ""   // set when no trains run on the day of travel
    private var timetableStale = ""                              // why the timetable was not used, when it was on the phone

    // ---- the name index of the default map ----
    var entries by mutableStateOf<List<PlaceEntry>?>(null)
    var roads by mutableStateOf<BigIndex.Roads?>(null)   // the roads of a very large map, searched on disk
    var indexProgress by mutableFloatStateOf(-1f)      // -1 not started, 0 to 1 while building, 2 ready
    var indexFailed by mutableStateOf(false)
    var indexDiskFull by mutableStateOf(false)   // the index could not be written: no room, or the storage failed
    private var indexFor = ""
    var indexLowMemory by mutableStateOf(false)
        private set
    private var indexJob: Job? = null

    private var routeJob: Job? = null
    private var offSince = 0L
    private var routeFrom: Pair<Double, Double>? = null   // where the current route was worked out from, and how uncertain that position was
    private var routeErrM = 0.0
    private var routeAtMs = 0L                // when that search began
    private var cacheWays: List<RoadWay>? = null
    private var cacheFile = ""
    private var cacheBox = DoubleArray(4)         // south, west, north, east
    private var cacheMode: Mode? = null
    private var routeMode: Mode? = null           // travel mode the current route or search was made for

    /** The map Directions uses: the one picked in the Directions sheet while it is still installed, else the default. */
    var chosenName by mutableStateOf("")
    fun activeFile(): File? = MapStore.maps.firstOrNull { it.name == chosenName }?.file ?: MapStore.defaultFile()

    fun chooseMap(entry: MapEntry) {
        chosenName = entry.name
        MapStore.setDefault(entry)   // the map on screen follows, so what is searched and routed is what is shown
        cacheWays = null
        ensureIndex(entry.file)
    }

    /** Title of the whole-country map whose search is being prepared now, else null. */
    val searchPreparing: String?
        get() = if (indexProgress in 0f..1f && indexJob?.isActive == true && !indexFailed && !indexDiskFull && !indexLowMemory)
            activeFile()?.takeIf { PlaceIndex.isBig(it) }?.let { MapStore.title(it.name) } else null

    /**
     * A whole-country map just installed: its search is prepared in the background, so the first search needs no
     * wait. Only the map Directions uses is prepared, as one name index is held at a time.
     */
    fun prepareInBackground(file: File) {
        if (PlaceIndex.isBig(file) && activeFile()?.path == file.path) ensureIndex(file)
    }

    /** At start: carries on a preparation that was interrupted, and only then; a map never searched is left alone. */
    fun resumePreparation() {
        val file = activeFile() ?: return
        if (PlaceIndex.isBig(file) && !BigIndex.ready(file) && BigIndex.savedProgress(file) > 0f) ensureIndex(file)
    }

    /** Loads or builds the name index of [file], once; searching waits for [entries]. */
    fun ensureIndex(file: File) {
        if (indexFor == file.path && (indexProgress >= 2f || indexJob?.isActive == true)) return
        indexFor = file.path
        indexFailed = false
        entries = null
        roads = null
        indexProgress = 0f
        indexJob?.cancel()
        indexLowMemory = false
        indexDiskFull = false
        indexJob = scope.launch {
            try {
                if (PlaceIndex.isBig(file)) {
                    // A whole-country map: built on disk in stages that carry on after an interruption, searched from disk.
                    indexProgress = BigIndex.savedProgress(file)
                    val places = (if (BigIndex.ready(file)) PlaceIndex.load(file) else null)
                        ?: BigIndex.build(file, { indexProgress = it }, { !isActive })
                    if (places == null) { indexFailed = isActive; indexProgress = -1f; indexFor = ""; return@launch }
                    roads = BigIndex.open(file)
                    entries = places; indexProgress = 2f
                    return@launch
                }
                val loaded = PlaceIndex.load(file)
                if (loaded != null) {
                    entries = loaded; indexProgress = 2f
                    return@launch
                }
                val built = PlaceIndex.build(file, { indexProgress = it }, { !isActive })
                if (built == null) { indexFailed = isActive; indexProgress = -1f; indexFor = ""; return@launch }
                entries = built; indexProgress = 2f
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                entries = null; indexProgress = -1f; indexFor = ""
                if (e is OutOfMemoryError) indexLowMemory = true else if (e is java.io.IOException) indexDiskFull = true else indexFailed = true
            }
        }
    }

    /** Places and roads matching [query], nearest first; on a very large map the roads come from the disk index. */
    fun searchAll(query: String, lat: Double, lon: Double, limit: Int = 8): List<PlaceHit> {
        val list = entries ?: return emptyList()
        val base = PlaceIndex.search(list, query, lat, lon, limit)
        val more = roads?.search(query, lat, lon, limit) ?: return base
        return PlaceIndex.rank(base + more, query).distinctBy { it.entry.title }.take(limit)
    }

    /** Towns by name from the bus data, for a place no installed map holds. Does file work: call off the main thread. */
    fun townsFromBusData(query: String, lat: Double, lon: Double, limit: Int = 4): List<PlaceHit> {
        val dir = activeFile()?.parentFile ?: return emptyList()
        return BusData.townsMatching(dir, query, lat, lon, limit) ?: emptyList()
    }

    // The saved name index of the other installed map last searched (one, so memory stays small).
    private var otherKey = ""
    private var otherEntries: List<PlaceEntry>? = null
    private var otherRoads: BigIndex.Roads? = null

    /**
     * Places and roads in the saved name indexes of the installed maps other than the open one (a map never indexed is skipped),
     * nearest first. File work: call off the main thread.
     */
    @Synchronized
    fun otherMaps(query: String, lat: Double, lon: Double, limit: Int = 8): List<PlaceHit> {
        if (query.trim().length < 3) return emptyList()
        val open = activeFile()?.path
        val out = ArrayList<PlaceHit>()
        for (m in MapStore.maps.sortedBy { it.file.length() }) {
            val f = m.file
            if (f.path == open || !f.isFile) continue
            try {
                val key = f.path + "|" + f.lastModified()
                if (key != otherKey) {
                    otherEntries = null; otherRoads = null; otherKey = ""
                    val list = PlaceIndex.load(f) ?: continue
                    otherEntries = list
                    otherRoads = if (PlaceIndex.isBig(f) && BigIndex.ready(f)) BigIndex.open(f) else null
                    otherKey = key
                }
                otherEntries?.let { out += PlaceIndex.search(it, query, lat, lon, limit) }
                otherRoads?.let { out += it.search(query, lat, lon, limit) }
            } catch (e: Throwable) {
                otherEntries = null; otherRoads = null; otherKey = ""
                if (e !is OutOfMemoryError) continue
            }
        }
        return PlaceIndex.rank(out, query).distinctBy { it.entry.title }.take(limit)
    }

    /** Finds a route from the estimate to [to] and shows it. [rerouting] keeps the old route on show meanwhile. */
    fun go(to: Destination, rerouting: Boolean = false, switching: Boolean = false, retried: Boolean = false) {
        awaitingTo = null
        deciding = false
        val file = activeFile()
        // By train a start station chosen on the map stands in for a position that is not known yet.
        val chosenStart = startStation?.let { Pair(it.lat, it.lon) }
        // By bus a stop chosen on the map is where the journey starts; by train it stands in for a position that is not known yet.
        val from = if (NavRuntime.selectedMode == Mode.BUS && chosenStart != null) chosenStart
            else NavRuntime.estimate() ?: (if (NavRuntime.selectedMode == Mode.TRAIN) chosenStart else null)
        if (file == null) { note = "Directions need an offline map. Download one under Maps."; return }
        if (from == null) {
            routeJob?.cancel()
            busy = false; plan = null; destination = to; waiting = true
            note = "Waiting for your position. The route starts once it is set." +
                (if (NavRuntime.selectedMode == Mode.TRAIN) " Or tap a station on the map and choose Start here." else if (NavRuntime.selectedMode == Mode.BUS) " Or tap a bus stop on the map and choose Start here." else "")
            return
        }
        waiting = false
        retracing = false
        val straightM = Router.dist(from.first, from.second, to.lat, to.lon)
        val long = straightM > LONG_M && NavRuntime.selectedMode != Mode.TRAIN && NavRuntime.selectedMode != Mode.BUS
        val trainRange = if (NationalRail.ready(file.parentFile)) NATIONAL_MAX_RANGE_M else TRAIN_MAX_RANGE_M
        if (NavRuntime.selectedMode == Mode.TRAIN && straightM > trainRange) {
            note = "That is " + distanceText(straightM, NavRuntime.imperial) + " away, further than train directions reach from here (about " + distanceText(trainRange, NavRuntime.imperial) + ")." +
                (if (trainRange < NATIONAL_MAX_RANGE_M) " Download the national railway data under Maps to go further." else "")
            return
        }
        if (destination == null) clearDisruptions()
        // The earlier search, which may still be working out the other route, is stopped and waited for before the next starts.
        val previous = routeJob
        previous?.cancel()
        // The place names are not needed while a long route is worked out, and the phone's memory is.
        if (long || retried) {
            // Data kept from earlier journeys is read again when needed; a long road search gets the memory.
            freeMemory()
            Dem.clearCache()
            BusData.dropCaches(); NationalRail.dropCaches()
            System.gc()
        }
        destination = to
        mapOffer = null; swapOffer = null; offerOther = null; wholeMapOffer = null
        // Switching between shortest and paths keeps the old route showing until the new one is found.
        if (!rerouting && !switching) { plan = null; leftM = 0.0; alongM = 0.0 }
        other = null; sameRoute = false
        if (!rerouting) { busOptions = emptyList(); busChoice = 0 }
        busy = true
        // A new trip shows no card until it is known whether the open map covers it, so a card for the search is not replaced a moment later by the card for fetching a map.
        deciding = !rerouting && !switching
        progress = 0f
        preparing = false; prepared = false
        // What the card says while searching; the same text stays up whatever the search is doing, with the bar showing how far it has got.
        val finding = (if (rerouting && !switching) "Finding a new route…" else "Finding the best route…") +
            (if (long) " This can take a few minutes. Keep the app open." else "")
        note = if (deciding) "" else finding
        offSince = 0L
        routeFrom = from; routeErrM = (NavRuntime.ui?.errM ?: 0).toDouble()
        routeAtMs = System.currentTimeMillis()
        val mode = NavRuntime.selectedMode
        routeMode = mode
        routeJob = scope.launch {
            previous?.join()
            if (long || retried) System.gc()
            val title = mapTitle(file)
            fun fail(text: String) {
                if (!isActive) return
                deciding = false
                busy = false
                if (!rerouting && !switching) { destination = null; plan = null }
                // A train reroute that finds nothing drops the old route so the closed stations are not silently ignored.
                else if (rerouting && !switching && mode == Mode.TRAIN) { plan = null; other = null }
                note = text
            }
            // Out of memory: the place names are dropped and the search is tried once more before giving up.
            fun outOfMemory() {
                if (!retried) { go(to, rerouting, switching, retried = true); return }
                val rt = Runtime.getRuntime()
                fail("The phone ran out of memory (" + (rt.totalMemory() - rt.freeMemory()) / 1048576 + " of " + rt.maxMemory() / 1048576 + " MB). Close other apps, or restart this one, and try again.")
            }
            try {
                val bounds = RoadSource.bounds(file)
                if (bounds == null) { fail("This map could not be read. Try importing it again."); return@launch }
                // By train with the national railway on the phone, either end may be outside the map.
                val national = mode == Mode.TRAIN && NationalRail.ready(file.parentFile)
                // By bus the trip is planned on all the bus data on the phone, whichever map is open; a map is only needed to show it.
                val busData = mode == Mode.BUS && BusData.canPlanAny(file.parentFile)
                if (mode == Mode.BUS && !busData) { fail("There is no bus data on this phone. Get it under Maps, in the Buses line of a map."); return@launch }
                val otherTrip = !rerouting && !switching && !MapStore.fitsTrip(file.name, from.first, from.second, to.lat, to.lon)
                if (!national && !busData && (otherTrip || !inside(bounds, from.first, from.second) || !inside(bounds, to.lat, to.lon))) {
                    val startOut = !inside(bounds, from.first, from.second)
                    val both = MapStore.maps.firstOrNull { m -> m.file != file && MapStore.fitsTrip(m.name, from.first, from.second, to.lat, to.lon) && RoadSource.bounds(m.file)?.let { inside(it, from.first, from.second) && inside(it, to.lat, to.lon) } == true }
                    if (both != null) {
                        // An installed map that covers the whole route is switched to without asking.
                        swapOffer = both; swapTo = to
                        busy = false
                        deciding = false
                        acceptSwap()
                    } else {
                        mapOffer = if (startOut) Destination("your position", from.first, from.second) else to
                        awaitingTo = to
                        offerOther = if (startOut) Pair(to.lat, to.lon) else from
                        // No map on the phone covers it: one along the route is fetched, and the trip carries on when it arrives.
                        val started = autoRouteMap(from.first, from.second, to)
                        fail(if (started) "Finding the way and getting a map along it. The trip carries on when it arrives." else MapStore.title(file.name) + " does not cover that route.")
                    }
                    return@launch
                }
                if (deciding) { deciding = false; note = finding }
                if (mode == Mode.BUS) {
                    val result = busJourney(file, from, to) { !isActive }
                    if (!isActive) return@launch
                    if (result.options.isEmpty()) { fail(result.problem); return@launch }
                    busy = false
                    busOptions = result.options
                    busChoice = 0
                    showBus(0)
                    note = ""
                    VoiceGuide.routeFound(mode, result.options[0].plan.distanceM, NavRuntime.imperial)
                    NavService.instance?.noteDirections()
                    return@launch
                }
                if (mode == Mode.TRAIN) {
                    val journey = trainJourney(file, from, to, title) { !isActive }
                    if (!isActive) return@launch
                    val made = journey.plan
                    if (made == null) { fail(journey.problem); return@launch }
                    busy = false
                    plan = made
                    other = journey.other
                    sameRoute = journey.same
                    stops = journey.stops
                    itinerary = journey.lines
                    itineraryAt = journey.lineAt
                    otherItinerary = journey.otherLines
                    otherItineraryAt = journey.otherLineAt
                    otherStops = journey.otherStops
                    changes = journey.changes
                    otherChanges = journey.otherChanges
                    leftM = made.distanceM
                    alongM = 0.0
                    note = ""
                    VoiceGuide.routeFound(mode, made.distanceM, NavRuntime.imperial)
                    NavService.instance?.noteDirections()
                    return@launch
                }
                // The roads along the way first; if they do not join up, the whole area between and round the two places.
                var found: RoutePlan? = null
                var failure = ""
                var detail = ""
                var usedSession: Router.Session? = null
                var stageNote = ""
                var readMs = 0L
                var routeMs = 0L
                // A long trip keeps the main roads away from both ends; when that is still too much for the phone it keeps fewer classes of road.
                val tiers = if (long) listOf(RoadKind.TERTIARY, RoadKind.SECONDARY, RoadKind.PRIMARY, RoadKind.TRUNK) else listOf(null)
                // A long car trip begins with fewer classes of road (it is on main roads and motorways away from the ends anyway), instead of filling the phone's memory first.
                var tier = if (!long || mode != Mode.CAR) 0 else if (straightM > 200_000.0) 2 else if (straightM > 100_000.0) 1 else 0
                var wide = false
                // A very long trip, or one that does not fit the phone's memory whole, is found stage by stage.
                var staged = long && straightM > (if (mode.gaitBased) STAGED_WALK_M else STAGED_M)
                while (true) {
                    if (!isActive) return@launch
                    if (staged) break
                    progress = 0f
                    // The roads are read, and used, inside [attempt]; none is handed back unless a route was found, so a failed read leaves nothing in memory for the next.
                    val r = attempt(file, from, to, mode, wide, tiers[tier], long) { !isActive }
                    when (r.status) {
                        ATTEMPT_MEMORY_ERROR -> { outOfMemory(); return@launch }
                        ATTEMPT_UNREADABLE -> { fail("This map could not be read. Try importing it again."); return@launch }
                        ATTEMPT_TOO_BIG -> {
                            if (tier < tiers.size - 1) { tier++; System.gc(); continue }
                            staged = true; break
                        }
                    }
                    readMs += r.readMs
                    routeMs += r.routeMs
                    found = r.plan
                    if (found != null) { usedSession = r.session; break }
                    failure = r.failure
                    detail = r.detail
                    // The main roads of a long trip may not join up (a river or estuary crossed only by minor roads): it is then found in stages, which follow a guide.
                    if (failure == "joined" && long) { staged = true; break }
                    if (failure != "joined") break
                    wide = true
                }
                if (staged && isActive) {
                    note = finding
                    // One bar for the whole search: the first part is reading the main roads, the rest is the stages.
                    val s = stagedRoute(file, from, to, mode, { !isActive }) { done, all ->
                        progress = (GUIDE_SHARE + (1f - GUIDE_SHARE) * (done / all).toFloat()).coerceIn(0f, 1f)
                    }
                    stageNote = stageLog
                    found = s.plan
                    failure = s.failure
                    detail = distanceText(s.coveredM, NavRuntime.imperial)
                }
                if (!isActive) return@launch
                val result = found
                if (result == null) {
                    fail(
                        when (failure) {
                            "start" -> "There is no road or path near your position in $title."
                            "destination" -> "There is no road or path within " + distanceText(1000.0, NavRuntime.imperial) + " of that spot in $title. Try a spot on or near a road."
                            "stage" -> "The route could not be carried on past about $detail of the trip with the map on the phone: it may not reach the road there, or have a gap such as water with no crossing on it. A map covering the whole trip, or routing it in two parts, gets past it.\n\n$stageNote"
                            "memory" -> "The phone ran short of memory even in small stages. Close other apps, or restart this one, and try again.\n\n$stageNote"
                            else -> (if (long) "No route found along the way. Only main roads are used away from the two ends, so try a start or destination nearer a main road, or route it in two parts." else "No route found between here and there in $title. The map may not join them up; another map may.") + (if (detail.isEmpty()) "" else "\n$detail")
                        },
                    )
                } else {
                    busy = false
                    timing = if (staged) "found in stages; " + stageNote.lineSequence().first() else "map read " + (if (readMs >= 1000) "%.1f s".format(readMs / 1000.0) else "$readMs ms") + ", routed in $routeMs ms"
                    plan = result
                    leftM = result.distanceM
                    alongM = 0.0
                    note = ""
                    VoiceGuide.routeFound(mode, result.distanceM, NavRuntime.imperial)
                    // The other setting's route, over the same network priced the other way, so switching needs no new search.
                    val mode2 = mode
                    val alt = if (mode2 == Mode.FOOT || mode2 == Mode.BIKE || mode2 == Mode.HORSE) usedSession?.let {
                        if (mode2 == Mode.FOOT) it.routeFoot(!NavRuntime.pathsFor(mode2), from.first, from.second, to.lat, to.lon) { !isActive }
                        else {
                            it.reprice(!NavRuntime.pathsFor(mode2))
                            it.route(from.first, from.second, to.lat, to.lon, cancelled = { !isActive })
                        }
                    } else null
                    if (isActive && alt != null) {
                        if (sameWay(alt, result)) sameRoute = true else other = alt
                    }
                    NavService.instance?.noteDirections()
                }
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                deciding = false
                if (e is OutOfMemoryError) outOfMemory() else fail("Finding the route failed: " + (e.message ?: e.javaClass.simpleName))
            }
        }
    }

    /** True when [a] and [b] run along the same line: same length and every point of one within 3 m of the other. */
    private fun sameWay(a: RoutePlan, b: RoutePlan): Boolean {
        if (abs(a.distanceM - b.distanceM) > 3.0) return false
        fun near(x: RoutePlan, y: RoutePlan): Boolean {
            for (i in 0 until x.size) {
                var best = Double.MAX_VALUE
                for (k in 0 until y.size - 1) {
                    val d = lineDistance(x.lat[i], x.lon[i], Pair(y.lat[k], y.lon[k]), Pair(y.lat[k + 1], y.lon[k + 1]))
                    if (d < best) best = d
                    if (best <= 3.0) break
                }
                if (best > 3.0) return false
            }
            return true
        }
        return near(a, b) && near(b, a)
    }

    /** The railway of a whole map as a station network, with its stations in the network's order. [how] says where it came from and how long it took. */
    internal class Area(val file: File, val stamp: Long, val net: StationNetwork, val stations: List<Station>, val how: String)
    private var area: Area? = null

    private const val READ_SHARE = 0.25   // share of the railway preparation spent reading the map

    /** True while a staged trip runs, so the stages' own map reads leave the bar alone. */
    @Volatile private var inStages = false

    /** How the last route was found (for the Memory check; not shown on the card). */
    var timing by mutableStateOf("")

    /**
     * The railway of the map: the one in memory, else the file saved beside the map, else built from the map (read, built,
     * then saved for next time). [rebuild] skips the saved copy. Null when the map cannot be read or [cancelled].
     */
    internal fun railNetwork(file: File, rebuild: Boolean = false, cancelled: () -> Boolean): Area? {
        val stamp = file.lastModified() * 31 + file.length()
        val have = area
        if (!rebuild && have != null && have.file == file && have.stamp == stamp) return have
        fun stationsOf(net: StationNetwork) = List(net.stationCount) { Station(net.name(it), net.lat(it), net.lon(it)) }
        val saved = File(file.parentFile, file.name + ".rail")
        val t0 = System.currentTimeMillis()
        if (!rebuild) NetData.load(saved, stamp)?.let { data ->
            val net = StationNetwork(data)
            return Area(file, stamp, net, stationsOf(net), "loaded from the saved file in ${System.currentTimeMillis() - t0} ms").also { area = it }
        }
        preparing = true; prepProgress = 0f
        val read: Pair<List<RoadWay>, List<Station>>
        val stations: List<Station>
        val data: NetData
        val t1: Long
        val t2: Long
        try {
            read = Stations.readRailway(file, { prepProgress = (it * READ_SHARE).toFloat() }, cancelled) ?: return null
            t1 = System.currentTimeMillis()
            stations = read.second
            data = NetBuilder.build(
                read.first, stations.map { it.name }, DoubleArray(stations.size) { stations[it].lat }, DoubleArray(stations.size) { stations[it].lon }, cancelled,
                { prepProgress = (READ_SHARE + it * (1 - READ_SHARE)).toFloat() },
            ) ?: return null
            t2 = System.currentTimeMillis()
        } finally {
            preparing = false
        }
        prepared = true
        val kept = data.save(saved, stamp)
        val t3 = System.currentTimeMillis()
        val net = StationNetwork(data)
        val how = "read ${(t1 - t0) / 1000.0} s, built ${(t2 - t1) / 1000.0} s, " + (if (kept) "saved in ${t3 - t2} ms" else "not saved")
        return Area(file, stamp, net, stationsOf(net), how).also { area = it }
    }

    private class BusResult(val options: List<BusOption>, val problem: String = "")

    /** Shows way [i] of the bus journeys found: its route on the map and its directions on the card. */
    fun showBus(i: Int) {
        val o = busOptions.getOrNull(i) ?: return
        busChoice = i
        plan = o.plan
        leftM = o.plan.distanceM
        alongM = 0.0
        offSince = 0L
    }

    /** A walk between two places over the map's paths and roads; a straight line where the map cannot route it, null when they are close. */
    private fun walkPlan(file: File, a: Pair<Double, Double>, b: Pair<Double, Double>, cancelled: () -> Boolean): RoutePlan? {
        val d = Router.dist(a.first, a.second, b.first, b.second)
        if (d < 40.0) return null
        // A walk outside the open map is a straight line: there are no paths to route on.
        val bounds = RoadSource.bounds(file)
        if (bounds == null || !inside(bounds, a.first, a.second) || !inside(bounds, b.first, b.second)) return RoutePlan(doubleArrayOf(a.first, b.first), doubleArrayOf(a.second, b.second), d, arrayOf(null))
        val ways = waysFor(file, a, Destination("", b.first, b.second), Mode.FOOT, false, null, cancelled)
        val routed = ways?.let { Router.route(it, Mode.FOOT, a.first, a.second, b.first, b.second, null, true) }
        return routed ?: RoutePlan(doubleArrayOf(a.first, b.first), doubleArrayOf(a.second, b.second), d, arrayOf(null))
    }

    /** The parts joined end to end into one route; a part that begins within a metre of where the last ended shares that point. */
    private fun joinPlans(parts: List<RoutePlan?>): RoutePlan {
        val lat = ArrayList<Double>(); val lon = ArrayList<Double>(); val names = ArrayList<String?>()
        var total = 0.0
        for (p in parts.filterNotNull()) {
            val skip = if (lat.isNotEmpty() && Router.dist(lat.last(), lon.last(), p.lat[0], p.lon[0]) < 1.0) 1 else 0
            if (lat.isNotEmpty() && skip == 0) names.add(null)
            for (i in skip until p.size) { lat.add(p.lat[i]); lon.add(p.lon[i]) }
            for (i in 0 until p.size - 1) names.add(p.names[i])
            total += p.distanceM
        }
        return RoutePlan(lat.toDoubleArray(), lon.toDoubleArray(), total, names.toTypedArray())
    }

    private fun minutesWalking(metres: Double) = max(1, (metres * BusNet.DETOUR / BusNet.WALK_M_PER_MIN).roundToInt())

    private fun minutesText(m: Int) = if (m < 90) "$m min" else "${m / 60} h ${m % 60} min"

    /** Minutes to walk a route: its length at walking pace, allowing for detours when it is only a straight line. */
    private fun walkMinutes(p: RoutePlan) = if (p.size == 2 && p.names.all { it == null }) minutesWalking(p.distanceM)
        else max(1, (p.distanceM / BusNet.WALK_M_PER_MIN).roundToInt())

    private fun stationName(name: String) = if (name.endsWith(" station", ignoreCase = true)) name else "$name station"

    private fun dayMonth(d: java.time.LocalDate) = d.dayOfMonth.toString() + " " + d.month.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.UK)

    /**
     * A trip by bus. Buses are boarded, left and changed only at stops: a walk to the stop, the bus along its stops (with a
     * walk between stops where a change is needed), then a walk from the last stop to the destination. Up to three ways are
     * offered: the quickest, one boarding at another stop, and one on another route number. Without live times, waits are
     * worked out from how often each route runs.
     */
    private fun busJourney(file: File, from: Pair<Double, Double>, to: Destination, cancelled: () -> Boolean): BusResult {
        val dir = file.parentFile ?: return BusResult(emptyList(), "There is no bus data on this phone. Get it under Maps, in the Buses line of a map.")
        val net = BusData.netAll(dir, from, Pair(to.lat, to.lon)) ?: return BusResult(emptyList(), "The bus data on this phone could not be read. Get it again under Maps.")
        val timer = System.currentTimeMillis()
        val trips = net.options(from.first, from.second, to.lat, to.lon)
        if (trips.isEmpty()) {
            // Say what is missing: bus data for the area, a stop near the place, or a route joining the two.
            val a = startName(from)
            val b = to.name.ifEmpty { "your destination" }
            val ends = listOf(a to from, b to Pair(to.lat, to.lon))
            val noData = ends.firstOrNull { net.near(it.second.first, it.second.second, 10_000.0).isEmpty() }
            val noStop = ends.firstOrNull { net.near(it.second.first, it.second.second, BusNet.START_REACH_M).isEmpty() }
            val reach = net.closestReach(from.first, from.second, to.lat, to.lon)
            return BusResult(emptyList(), when {
                noData != null -> "The bus data on this phone has no stops near ${noData.first}. Get it under Maps, in the Buses line."
                noStop != null -> "There is no bus stop within " + distanceText(BusNet.START_REACH_M, NavRuntime.imperial) + " of ${noStop.first}."
                reach != null -> "No bus route joins $a to $b. By bus from $a you can get as far as ${BusNet.plain(net.names[reach.first])}, " + distanceText(reach.second, NavRuntime.imperial) + " from $b."
                else -> "No bus route joins $a to $b."
            })
        }
        val options = ArrayList<BusOption>()
        val budget = RoadBudget()
        fun addAll(found: List<BusTrip>) {
            for ((n, t) in found.withIndex()) {
                if (cancelled()) break
                budget.counting = options.isEmpty() && n == 0
                options.add(busOption(file, net, t, from, to, budget, cancelled))
            }
        }
        addAll(trips)
        // When none of those can be caught today, other routes are tried in place of the ones missed.
        val without = HashSet<String>()
        var tries = 0
        while (!cancelled() && tries++ < 4 && options.none { it.running } && without.addAll(options.map { it.missed }.filter { it.isNotEmpty() }))
            addAll(net.options(from.first, from.second, to.lat, to.lon, without = without))
        timing = "planned in ${System.currentTimeMillis() - timer} ms" + if (budget.straight > 0) ", ${budget.straight} of ${budget.hops} bus hops straight" else ""
        // Only ways that run are offered, the first to arrive leading; with none, one card says so.
        return BusResult(options.filter { it.running }.sortedBy { it.arrives }.ifEmpty { options.take(1) })
    }

    /** What to call the place a bus trip starts from: the stop or station chosen, else the nearest town, else "your position". */
    private fun startName(from: Pair<Double, Double>): String {
        startStation?.let { if (Router.dist(it.lat, it.lon, from.first, from.second) < 1.0) return it.name }
        val town = MapStore.maps.firstNotNullOfOrNull { m ->
            RoadSource.bounds(m.file)?.takeIf { inside(it, from.first, from.second) }?.let { PlaceIndex.townNear(m.file, from.first, from.second, 8000.0) }
        }
        return town ?: "your position"
    }

    /** Road routing for the stretches of a bus trip its route lines do not cover, shared by the options of one search: what was routed is kept, and the time and map reads are limited. */
    private class RoadBudget {
        val until = System.currentTimeMillis() + 20_000L
        var reads = 0
        val found = HashMap<Long, BusShape.Path>()
        val tried = HashSet<Long>()
        var counting = true
        var hops = 0
        var straight = 0
    }

    /**
     * A bus keeps to roads. Hops between stops that the route lines do not cover (shape null) are routed over the open map's roads
     * (as a car) when the map holds both stops, so they are not drawn as a straight line across country. Consecutive uncovered hops
     * share one read of the map. Hops stay straight when the map lacks the roads, the way found is far longer than the straight line,
     * or the [budget] is used up.
     */
    private fun roadHops(file: File, net: BusNet, via: IntArray, hops: Array<BusShape.Path?>, budget: RoadBudget, cancelled: () -> Boolean) {
        if (via.size < 2) return
        fun key(h: Int) = via[h - 1].toLong() * net.lat.size + via[h]
        for (h in 1 until via.size) if (hops[h] == null) hops[h] = budget.found[key(h)]
        if (hops.none { it == null }) return
        val bounds = RoadSource.bounds(file) ?: return
        fun hopM(h: Int) = Router.dist(net.lat[via[h - 1]], net.lon[via[h - 1]], net.lat[via[h]], net.lon[via[h]])
        fun wanted(h: Int): Boolean {
            if (hops[h] != null || key(h) in budget.tried) return false
            val p = via[h - 1]; val i = via[h]
            return inside(bounds, net.lat[p], net.lon[p]) && inside(bounds, net.lat[i], net.lon[i]) && hopM(h) in 30.0..25_000.0
        }
        var h = 1
        while (h < via.size) {
            if (!wanted(h)) { h++; continue }
            if (cancelled() || budget.reads >= 12 || System.currentTimeMillis() > budget.until) return
            // A run of such hops, up to 30 km along, is read from the map once.
            var end = h; var span = 0.0
            while (end < via.size && wanted(end) && (end == h || span + hopM(end) <= 30_000.0)) { span += hopM(end); end++ }
            val a = Pair(net.lat[via[h - 1]], net.lon[via[h - 1]]); val z = Pair(net.lat[via[end - 1]], net.lon[via[end - 1]])
            val long = Router.dist(a.first, a.second, z.first, z.second) > 6_000.0
            budget.reads++
            val ways = runCatching { waysFor(file, a, Destination("", z.first, z.second), Mode.CAR, !long, if (long) RoadKind.TERTIARY else null, cancelled) }.getOrNull()
            for (k in h until end) {
                budget.tried.add(key(k))
                if (ways == null || cancelled()) continue
                val p = via[k - 1]; val i = via[k]
                val s = Pair(net.lat[p], net.lon[p]); val e = Pair(net.lat[i], net.lon[i])
                val r = Router.route(ways, Mode.CAR, s.first, s.second, e.first, e.second, null, false) ?: continue
                if (r.size < 2 || r.distanceM > 2.5 * hopM(k) + 300.0) continue
                val la = ArrayList<Double>(); val lo = ArrayList<Double>()
                la.add(s.first); lo.add(s.second)
                for (q in 0 until r.size) {
                    if (Router.dist(la.last(), lo.last(), r.lat[q], r.lon[q]) < 1.0) continue
                    la.add(r.lat[q]); lo.add(r.lon[q])
                }
                if (Router.dist(la.last(), lo.last(), e.first, e.second) >= 1.0) { la.add(e.first); lo.add(e.second) }
                val path = BusShape.Path(la.toDoubleArray(), lo.toDoubleArray())
                hops[k] = path
                budget.found[key(k)] = path
            }
            h = end
        }
    }

    private fun busOption(file: File, net: BusNet, trip: BusTrip, from: Pair<Double, Double>, to: Destination, budget: RoadBudget, cancelled: () -> Boolean): BusOption {
        fun stop(i: Int) = Pair(net.lat[i], net.lon[i])
        val parts = ArrayList<RoutePlan?>()
        var cum = 0.0
        val links = file.parentFile?.let { BusData.linesAll(it, from, Pair(to.lat, to.lon)) } ?: BusData.loadLines(file)
        val firstBoard = trip.legs.first().board
        fun name(i: Int) = BusNet.plain(net.names[i])
        val walkIn = walkPlan(file, from, stop(firstBoard), cancelled)
        parts.add(walkIn)
        cum += walkIn?.distanceM ?: 0.0
        val first = trip.legs.first()
        val rideAt = ArrayList<Double>()      // metres along the route where each ride begins
        for ((k, leg) in trip.legs.withIndex()) {
            val dest = leg.dest.ifEmpty { name(leg.alight) }
            if (k > 0) {
                val before = trip.legs[k - 1].alight
                if (before != leg.board) {
                    parts.add(RoutePlan(doubleArrayOf(net.lat[before], net.lat[leg.board]), doubleArrayOf(net.lon[before], net.lon[leg.board]), Router.dist(net.lat[before], net.lon[before], net.lat[leg.board], net.lon[leg.board]), arrayOf(null)))
                    cum += parts.last()?.distanceM ?: 0.0
                }
            }
            rideAt.add(cum)
            val label = "the bus ${leg.route} to $dest"
            // Between stops the bus follows its route line, so the drawn route keeps to the roads.
            val la = ArrayList<Double>(); val lo = ArrayList<Double>()
            val hops = arrayOfNulls<BusShape.Path>(leg.via.size)
            for (k2 in 1 until leg.via.size) {
                val p = leg.via[k2 - 1]; val i = leg.via[k2]
                hops[k2] = BusShape.follow(links, leg.route, net.lat[p], net.lon[p], net.lat[i], net.lon[i])
            }
            roadHops(file, net, leg.via, hops, budget, cancelled)
            if (budget.counting) { budget.hops += leg.via.size - 1; budget.straight += (1 until leg.via.size).count { hops[it] == null } }
            for ((k2, i) in leg.via.withIndex()) {
                if (k2 == 0) { la.add(net.lat[i]); lo.add(net.lon[i]); continue }
                val shape = hops[k2]
                if (shape != null) for (q in 1 until shape.lat.size) { la.add(shape.lat[q]); lo.add(shape.lon[q]) }
                else { la.add(net.lat[i]); lo.add(net.lon[i]) }
            }
            val lat = la.toDoubleArray(); val lon = lo.toDoubleArray()
            var length = 0.0
            for (i in 1 until lat.size) length += Router.dist(lat[i - 1], lon[i - 1], lat[i], lon[i])
            parts.add(RoutePlan(lat, lon, length, Array(lat.size - 1) { label }))
            cum += length
        }
        val last = trip.legs.last().alight
        // A bus stop chosen as the destination is the end of the ride, on whichever side of the road the bus calls.
        val stopName = name(last)
        val atStop = to.name.isNotEmpty() && (stopName.equals(to.name, true) || stopName.substringBefore(", ").equals(to.name, true))
        val walkOut = if (atStop) null else walkPlan(file, stop(last), Pair(to.lat, to.lon), cancelled)
        parts.add(walkOut)

        // Today's departures for each ride in turn, each after the one before has arrived, with time to change.
        val today = java.time.ZonedDateTime.now(java.time.ZoneId.of("Europe/London"))
        val nowMin = today.hour * 60 + today.minute
        val rides = file.parentFile?.let { dir ->
            BusTimes.find(dir, trip.legs.map { BusRide(it.route, net.lat[it.board], net.lon[it.board], net.lat[it.alight], net.lon[it.alight]) }, listOf(today.toLocalDate()))
        }?.firstOrNull()
        val walkMin = walkIn?.let { walkMinutes(it) } ?: 0
        val deps = IntArray(trip.legs.size)
        val later = ArrayList<Int>()
        var timed = false
        var missed = ""
        if (rides != null) {
            var ready = walkMin + nowMin
            var all = true
            for ((k, leg) in trip.legs.withIndex()) {
                val dep = rides.getOrNull(k)?.departures?.firstOrNull { it >= ready }
                if (dep == null) { all = false; missed = leg.route; break }
                deps[k] = dep
                ready = dep + leg.minutes + 5
            }
            if (all) {
                timed = true
                // Leave no earlier than needed: each bus is the last one that still catches the next.
                for (k in trip.legs.size - 2 downTo 0) deps[k] = rides[k]?.departures?.lastOrNull { it + trip.legs[k].minutes + 5 <= deps[k + 1] } ?: deps[k]
                // Later departures of the first bus that still make every change.
                fun connects(start: Int): Boolean {
                    var at = start + trip.legs.first().minutes + 5
                    for (k in 1 until trip.legs.size) at = (rides[k]?.departures?.firstOrNull { it >= at } ?: return false) + trip.legs[k].minutes + 5
                    return true
                }
                rides[0]?.departures?.let { times -> later.addAll(times.filter { it > deps[0] && connects(it) }.take(2)) }
            }
        }
        val outOfDate = rides?.firstNotNullOfOrNull { it?.outOfDate }
        // The files cover every ride today and none can be made: the card says only that.
        val noService = if (timed || outOfDate != null || rides == null || rides.any { it == null }) ""
            else if (rides.any { it?.departures.isNullOrEmpty() }) "No buses are running today." else "No more buses today."

        val lines = ArrayList<String>()
        val at = ArrayList<Double>()
        fun line(text: String, where: Double) { lines.add(text); at.add(max(where, at.lastOrNull() ?: 0.0)) }
        fun bus(k: Int) = "Bus " + trip.legs[k].route
        fun every(k: Int) = if (outOfDate == null && rides != null) "" else
            BusNet.everyText(trip.legs[k].everyMin).let { if (it.isEmpty()) "" else ", " + it.replaceFirst("every", "about every") }
        val changes = trip.legs.size - 1
        val arrive = if (timed) deps.last() + trip.legs.last().minutes else 0
        val changed = changesText(changes).replaceFirstChar { it.uppercase() }
        // Where and when the journey starts and ends, its length and changes, then anything to know about it.
        line(if (timed) JourneySteps.clock(deps.first()) + " " + name(firstBoard) + ", " + bus(0) else bus(0) + " from " + name(firstBoard) + every(0), 0.0)
        if (timed) line(JourneySteps.clock(arrive) + " " + stopName, 0.0)
        if (timed && later.isNotEmpty()) line("Later: " + later.joinToString(", ") { JourneySteps.clock(it) }, 0.0)
        line(if (timed) minutesText(arrive - deps.first()) + "\t" + changed else changed + "\t", 0.0)
        if (outOfDate != null) line("Times may have changed since " + dayMonth(outOfDate) + ".", 0.0)
        if (JourneySteps.holidayPeriod(today.toLocalDate())) line("Holiday services may differ.", 0.0)
        line("", 0.0)
        val dist = { m: Double -> distanceText(m, NavRuntime.imperial) }
        val destName = to.name.ifEmpty { "your destination" }
        if (walkIn != null) {
            val leave = if (timed) JourneySteps.leaveBy(deps.first(), walkMin) else null
            if (leave != null) line(if (leave <= nowMin) "Leave now" else "Leave by: " + JourneySteps.clock(leave), 0.0)
            line(minutesText(walkMin) + " walk to " + name(firstBoard) + " stop:", 0.0)
            for (step in JourneySteps.walk(walkIn, 0.0, dist)) line(step.text, step.at)
            line("Arrive at " + name(firstBoard) + " stop", walkIn.distanceM)
        }
        for ((k, leg) in trip.legs.withIndex()) {
            val dest = leg.dest.ifEmpty { name(leg.alight) }
            val count = leg.via.size - 1
            // A change gives its bus its time, or how often it comes.
            val which = if (k == 0) bus(k) else if (timed) "the " + JourneySteps.clock(deps[k]) + " " + bus(k) else bus(k) + every(k).let { if (it.isEmpty()) "" else "$it," }
            val rideText = which + " to " + dest + ", get off at " + name(leg.alight) + (if (count > 1) " (" + count + " stops)" else "")
            if (k > 0) {
                val before = trip.legs[k - 1].alight
                line("At " + name(before) + (if (name(before) != name(leg.board)) ", walk to " + name(leg.board) + " and" else ",") + " change to " + rideText, rideAt[k - 1] + 60.0 + 1.0)
            } else line(rideText, rideAt[0] + if (walkIn == null) 0.0 else 60.0)
        }
        if (walkOut != null) {
            line("From " + stopName + " walk " + minutesText(walkMinutes(walkOut)) + " to " + destName + ":", cum)
            for (step in JourneySteps.walk(walkOut, cum, dist)) line(step.text, step.at)
            line("Arrive at " + destName, cum + walkOut.distanceM)
        }
        val label = first.route + " · Runs " + BusNet.everyText(first.everyMin).ifEmpty { "to the timetable" }
        if (noService.isNotEmpty()) return BusOption(joinPlans(parts), listOf(noService), label, listOf(0.0), running = false, missed = missed)
        return BusOption(joinPlans(parts), lines, label, at, if (timed) arrive.toLong() else Long.MAX_VALUE)
    }

    private class Journey(val plan: RoutePlan?, val problem: String = "", val other: RoutePlan? = null, val same: Boolean = false, val stops: List<Pair<Station, Double>> = emptyList(), val changes: Int = 0, val otherChanges: Int = 0, val lines: List<String> = emptyList(), val otherLines: List<String> = emptyList(), val otherStops: List<Pair<Station, Double>> = emptyList(), val lineAt: List<Double> = emptyList(), val otherLineAt: List<Double> = emptyList())

    /**
     * A trip by train. Trains are boarded, left and changed only at stations: a walk to the starting station (the one
     * chosen, else the nearest; no walk when already aboard), the railway between stations (with walks between
     * stations close together where a change is needed), then a walk from the last station to the destination.
     * A walk the map cannot route is a straight line. An alternative route steering clear of the main one is kept
     * for an instant switch.
     */
    private fun trainJourney(file: File, from: Pair<Double, Double>, to: Destination, title: String, cancelled: () -> Boolean): Journey {
        val dir = file.parentFile
        timetableStale = ""
        // The timetable, when the phone has it and it covers today: real trains, times and changes.
        if (dir != null && NationalRail.timetableFile(dir).isFile) {
            val timed = timedJourney(file, dir, from, to, cancelled)
            if (timed != null) return timed
        }
        val made = trainJourneyByTrack(file, from, to, title, cancelled)
        return made
    }

    private fun clock(t: Int, startDay: Int): String = "%02d:%02d".format((t % 1440) / 60, t % 60) + if (t / 1440 > startDay) " (next day)" else ""

    private fun changesText(n: Int) = if (n == 0) "no changes" else if (n == 1) "1 change" else "$n changes"

    /**
     * A trip by train from the timetable: the stations near the start and the destination, the trains running from now
     * (a change needs a few minutes; between London terminals the Underground is allowed for), the fewest changes unless
     * the quickest is much sooner, with the quickest kept as the other way. Null when the timetable cannot be used (the
     * track planner then runs), a Journey with the reason when it can but nothing is found.
     */
    private fun timedJourney(file: File, dir: File, from: Pair<Double, Double>, to: Destination, cancelled: () -> Boolean): Journey? {
        if (closedSections.isNotEmpty()) return null
        val tt = NationalRail.timetable(dir) ?: return null
        val now = java.time.ZonedDateTime.now(java.time.ZoneId.of("Europe/London"))
        val today = now.toLocalDate()
        var day = tt.dayOf(today)
        typicalNote = ""
        noTrains = ""
        var standIn = false
        if (day < 0 || day * 1440 + now.hour * 60 + now.minute >= tt.coveredEnd) {
            // The trains on this phone are for other days: the same weekday in them stands in, failing that a day of the nearest kind (a weekday, then Saturday, then Sunday), and the journey says so.
            fun kind(d: java.time.DayOfWeek) = when (d) { java.time.DayOfWeek.SATURDAY -> 1; java.time.DayOfWeek.SUNDAY -> 2; else -> 0 }
            fun dow(i: Int) = tt.firstDay.plusDays(i.toLong()).dayOfWeek
            val full = tt.fullDays
            val order = when (kind(today.dayOfWeek)) { 0 -> listOf(0, 1, 2); 1 -> listOf(1, 2, 0); else -> listOf(2, 1, 0) }
            val use = full.lastOrNull { dow(it) == today.dayOfWeek } ?: order.firstNotNullOfOrNull { k -> full.lastOrNull { kind(dow(it)) == k } }
            if (use == null) {
                timetableStale = "train times on this phone are for " + tt.firstDay + " (" + tt.days + " days) and not today: update the rail data"
                return null
            }
            day = use
            standIn = true
            // Times hold until the next national timetable change.
            if (JourneySteps.railChangeBetween(tt.lastDate, today)) typicalNote = "Times may have changed since " + dayMonth(tt.lastDate) + "."
        }
        val holiday = if (JourneySteps.holidayPeriod(today)) "Holiday services may differ." else ""
        typicalNote = (typicalNote + " " + holiday).trim()
        val start = day * 1440 + now.hour * 60 + now.minute
        val reach = distanceText(STATION_REACH_M, NavRuntime.imperial)
        fun walkMin(la: Double, lo: Double, i: Int) = minutesWalking(Router.dist(la, lo, tt.lat[i], tt.lon[i]))
        val chosen = startStation
        val planned = chosen != null && (NavRuntime.estimate() == null || Router.dist(from.first, from.second, chosen.lat, chosen.lon) > STATION_REACH_M)
        val noWalkIn = startAboard || planned
        val origins: IntArray
        val originWalk: IntArray
        if (chosen != null) {
            val close = tt.near(chosen.lat, chosen.lon, 500.0, 5)
            val i = close.firstOrNull { tt.names[it] == chosen.name } ?: close.firstOrNull() ?: return null
            origins = intArrayOf(i)
            originWalk = intArrayOf(if (noWalkIn) 0 else walkMin(from.first, from.second, i))
        } else {
            val c = tt.near(from.first, from.second, STATION_REACH_M, 3)
            if (c.isEmpty()) return Journey(null, "There is no station within $reach of you. Tap a station on the map and choose Start here.")
            val use = if (startAboard) c.take(1) else c
            origins = use.toIntArray()
            originWalk = IntArray(use.size) { if (startAboard) 0 else walkMin(from.first, from.second, use[it]) }
        }
        // The walk to each starting station follows the paths, so a train is only offered when it can be reached.
        if (!noWalkIn) for (k in origins.indices) {
            val i = origins[k]
            if (tt.lat[i].isNaN()) continue
            val w = runCatching { walkPlan(file, from, Pair(tt.lat[i], tt.lon[i]), cancelled) }.getOrNull() ?: continue
            originWalk[k] = walkMinutes(w)
        }
        val near = tt.near(to.lat, to.lon, STATION_REACH_M, 3)
        if (near.isEmpty()) return Journey(null, "There is no station within $reach of that place. Choose a station, or a town with one.")
        // A destination that is a station is reached at that station, not at a neighbouring one with a walk.
        val atStation = near.firstOrNull { tt.names[it] == to.name || Router.dist(to.lat, to.lon, tt.lat[it], tt.lon[it]) < AT_STATION_M }
        val dests = if (atStation != null) intArrayOf(atStation) else near.toIntArray()
        val destWalk = IntArray(dests.size) { walkMin(to.lat, to.lon, dests[it]) }
        if (origins.size == 1 && dests.size == 1 && origins[0] == dests[0]) return Journey(null, "You are already at the nearest station to there. Choose a place with another station.")
        val blocked = closedStations.takeIf { it.isNotEmpty() }?.let { closed -> BooleanArray(tt.count) { i -> !tt.lat[i].isNaN() && closed.any { it.name == tt.names[i] && Router.dist(it.lat, it.lon, tt.lat[i], tt.lon[i]) < 400.0 } } }
        val results = tt.plan(origins, originWalk, dests, destWalk, start, blocked = blocked, tube = NavRuntime.tubeMode != 0)
        if (cancelled()) return null
        if (results.isEmpty()) {
            val a = tt.names[origins[0]]; val b = tt.names[dests[0]]
            val cut = start + 20 * 60 > tt.coveredEnd
            return Journey(null, "No train found from $a to $b" + (if (cut) " before the train times on this phone run out (end of " + tt.lastDate.dayOfMonth + " " + tt.lastDate.month.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.UK) + "). Update the rail data (Maps, Keeping maps up to date) for later trains" else " in the next 20 hours of the timetable") + (if (closedStations.isNotEmpty()) " without " + closedStations.joinToString(" or ") { it.name } else "") + ".")
        }
        // To a station, only trains that arrive there: not a neighbouring station and a walk.
        val trainEnds = if (atStation != null) results.filter { it.legs.last().kind == 'T' }.ifEmpty { results } else results
        // A way that needs 10 minutes more walking than another that gets there within 15 minutes of it is not offered.
        fun walking(r: TrainTimetable.Itinerary) = r.walkInMin + r.walkOutMin
        fun finish(r: TrainTimetable.Itinerary) = r.arr + r.walkOutMin
        val ways = trainEnds.filter { r -> trainEnds.none { o -> walking(o) + 10 <= walking(r) && finish(o) <= finish(r) + 15 } }.ifEmpty { trainEnds }
        val fastest = ways.minByOrNull { it.arr }!!
        val fewest = ways.minWithOrNull(compareBy({ it.changes }, { it.arr }))!!
        val main = ways.filter { it.arr <= fastest.arr + 20 }.minWithOrNull(compareBy({ it.changes }, { it.arr }))!!
        // The other way: fewer changes if there is a way with fewer, else a quicker one.
        val alt = if (fewest.changes < main.changes) fewest else if (fastest.arr < main.arr) fastest else null
        // The departures after this one, so a missed train has an answer.
        val later = ArrayList<Int>()
        var after = main.dep
        while (later.size < 2) {
            val next = tt.plan(intArrayOf(main.legs.first().from), IntArray(1), dests, destWalk, after + 1, blocked = blocked, tube = NavRuntime.tubeMode != 0).minByOrNull { it.dep } ?: break
            if (next.dep <= after || next.dep > main.dep + 180 || cancelled()) break
            after = next.dep
            later.add(after)
        }
        // Nothing left to catch today: the card says only that. A train before 03:00 belongs to the day before, and no trains run on
        // Christmas Day or Boxing Day, whatever times are standing in for them.
        fun serviceDay(t: Int) = Math.floorDiv(t - 180, 1440)
        if (main.legs.any { it.kind == 'T' }) {
            val christmas = standIn && today.monthValue == 12 && today.dayOfMonth in 25..26
            if (christmas) noTrains = "No trains are running today."
            else if (serviceDay(main.dep) > day) {
                val earlier = tt.plan(origins, originWalk, dests, destWalk, day * 1440 + 180, blocked = blocked, tube = NavRuntime.tubeMode != 0).minByOrNull { it.dep }
                noTrains = if (earlier != null && serviceDay(earlier.dep) == day) "No more trains today." else "No trains are running today."
            }
        }
        val a = timedRoute(tt, main, file, from, to, noWalkIn, day, later, cancelled)
        // Another way by train is offered only when it too leaves today.
        val b = alt?.takeIf { noTrains.isEmpty() && serviceDay(it.dep) <= day }?.let { timedRoute(tt, it, file, from, to, noWalkIn, day, emptyList(), cancelled) }
        timing = ""
        return Journey(a.plan, "", b?.plan, false, a.stops, main.changes, if (b == null) 0 else alt?.changes ?: 0, a.lines, b?.lines ?: emptyList(), b?.stops ?: emptyList(), a.at, b?.at ?: emptyList())
    }

    private class TimedRoute(val plan: RoutePlan, val stops: List<Pair<Station, Double>>, val lines: List<String>, val at: List<Double>)

    private var trackGraphHeld: Pair<Long, TrackGraph>? = null

    /** The national railway track as a graph for drawing train legs, made once from the rail files; null when there are none. */
    private fun trackGraph(dir: File?): TrackGraph? {
        if (dir == null || !NationalRail.ready(dir)) return null
        val stamp = NationalRail.stamp(dir)
        trackGraphHeld?.let { if (it.first == stamp) return it.second }
        val data = NationalRail.read(dir) ?: return null
        val g = runCatching { TrackGraph(data.ways) }.getOrNull() ?: return null
        trackGraphHeld = Pair(stamp, g)
        return g
    }

    private var tubeGraphHeld: Pair<Long, TrackGraph?>? = null

    /** The Underground tunnels as a graph for drawing Underground rides; null when the phone has no tunnel file. */
    private fun tubeGraph(dir: File?): TrackGraph? {
        if (dir == null || !NationalRail.tubeFile(dir).isFile) return null
        val f = NationalRail.tubeFile(dir)
        val stamp = f.lastModified() * 31 + f.length()
        tubeGraphHeld?.let { if (it.first == stamp) return it.second }
        val g = NationalRail.readTube(dir)?.let { w -> runCatching { TrackGraph(w, interchangeM = 150.0) }.getOrNull() }
        tubeGraphHeld = Pair(stamp, g)
        return g
    }

    private fun timedRoute(tt: TrainTimetable, itin: TrainTimetable.Itinerary, file: File, from: Pair<Double, Double>, to: Destination, noWalkIn: Boolean, day: Int, later: List<Int>, cancelled: () -> Boolean): TimedRoute {
        val track = trackGraph(file.parentFile)
        val tubeTrack = if (itin.legs.any { it.kind == 'U' }) tubeGraph(file.parentFile) else null
        fun at(i: Int) = Pair(tt.lat[i], tt.lon[i])
        fun walk(a: Pair<Double, Double>, b: Pair<Double, Double>): RoutePlan? =
            runCatching { walkPlan(file, a, b, cancelled) }.getOrNull()
                ?: Router.dist(a.first, a.second, b.first, b.second).let { d -> if (d < 40.0) null else RoutePlan(doubleArrayOf(a.first, b.first), doubleArrayOf(a.second, b.second), d, arrayOf(null)) }
        // One hop between two calling stations: a train along the railway when the track joins them, a walk by the walking router, else straight.
        fun hop(a: Int, b: Int, kind: Char, label: String): RoutePlan {
            val straight = RoutePlan(doubleArrayOf(tt.lat[a], tt.lat[b]), doubleArrayOf(tt.lon[a], tt.lon[b]), Router.dist(tt.lat[a], tt.lon[a], tt.lat[b], tt.lon[b]), arrayOf(label))
            if (kind == 'W') {
                val w = walk(at(a), at(b)) ?: return straight
                return RoutePlan(w.lat, w.lon, w.distanceM, Array(w.size - 1) { label })
            }
            if (kind == 'U') {
                // The Underground between two stations along the tunnels, when the tunnel file has them; else straight.
                val u = tubeTrack?.let { g -> runCatching { g.routeAny(tt.lat[a], tt.lon[a], tt.lat[b], tt.lon[b], 450.0, 2.0) }.getOrNull() } ?: return straight
                return RoutePlan(u.lat, u.lon, u.distanceM, Array(u.size - 1) { label })
            }
            if (track == null || kind != 'T') return straight
            val r = runCatching { track.route(tt.lat[a], tt.lon[a], tt.lat[b], tt.lon[b]) }.getOrNull() ?: return straight
            return RoutePlan(r.lat, r.lon, r.distanceM, Array(r.size - 1) { label })
        }
        val firstStn = itin.legs.first().from
        val lastStn = itin.legs.last().to
        val walkIn = if (noWalkIn || tt.lat[firstStn].isNaN()) null else walk(from, at(firstStn))
        val walkOut = if (tt.lat[lastStn].isNaN()) null else walk(at(lastStn), Pair(to.lat, to.lon))
        // The line is built point by point so that the metres along it, for the stations and for each step, are exact.
        val lat = ArrayList<Double>(); val lon = ArrayList<Double>(); val names = ArrayList<String?>()
        var cum = 0.0
        fun add(p: RoutePlan?) {
            if (p == null) return
            for (i in 0 until p.size) {
                if (i == 0 && lat.isNotEmpty() && Router.dist(lat.last(), lon.last(), p.lat[0], p.lon[0]) < 1.0) continue
                if (lat.isNotEmpty()) { cum += Router.dist(lat.last(), lon.last(), p.lat[i], p.lon[i]); names.add(if (i == 0) null else p.names[i - 1]) }
                lat.add(p.lat[i]); lon.add(p.lon[i])
            }
        }
        add(walkIn)
        val stops = ArrayList<Pair<Station, Double>>()
        val lines = ArrayList<String>(); val starts = ArrayList<Double>()
        fun line(text: String, at: Double) { lines.add(text); starts.add(max(at, starts.lastOrNull() ?: 0.0)) }
        fun station(i: Int) = stationName(tt.names[i])
        val dist = { m: Double -> distanceText(m, NavRuntime.imperial) }
        val destName = to.name.ifEmpty { "your destination" }
        val rides = itin.legs.filter { it.kind == 'T' }
        val dep = rides.firstOrNull()?.dep ?: itin.dep
        val arr = rides.lastOrNull()?.arr ?: itin.arr
        // Where and when the journey starts and ends, its length and changes, then anything to know about it.
        val changed = changesText(itin.changes).replaceFirstChar { it.uppercase() }
        if (rides.isNotEmpty()) {
            line(clock(dep, day) + " " + station(rides.first().from), 0.0)
            line(clock(arr, day) + " " + station(rides.last().to), 0.0)
        }
        if (later.isNotEmpty()) line("Later: " + later.joinToString(", ") { clock(it, day) }, 0.0)
        line(minutesText(arr - dep) + "\t" + changed, 0.0)
        if (typicalNote.isNotEmpty()) line(typicalNote, 0.0)
        line("", 0.0)
        // The walk to the first station.
        val walkedIn = walkIn?.distanceM ?: 0.0
        if (walkIn != null) {
            val minutes = walkMinutes(walkIn)
            val now = java.time.ZonedDateTime.now(java.time.ZoneId.of("Europe/London"))
            val leave = JourneySteps.leaveBy(dep, minutes)
            line(if (leave <= day * 1440 + now.hour * 60 + now.minute) "Leave now" else "Leave by: " + clock(leave, day), 0.0)
            line(minutesText(minutes) + " walk to " + station(firstStn) + ":", 0.0)
            for (step in JourneySteps.walk(walkIn, 0.0, dist)) line(step.text, step.at)
            line("Arrive at " + station(firstStn), walkedIn)
        }
        for ((n, leg) in itin.legs.withIndex()) {
            val ids = leg.calling.filter { !tt.lat[it].isNaN() }
            val label = when (leg.kind) { 'T' -> "the train to " + tt.names[leg.to]; 'U' -> "Underground to " + tt.names[leg.to]; else -> "Walk to " + tt.names[leg.to] }
            val legStart = cum
            // A train's stations are matched to the track together, so a station between parallel tracks takes the one the train runs on.
            val trackHops = if (leg.kind == 'T' && track != null && ids.size >= 2)
                runCatching { track.routeChain(ids.map { Pair(tt.lat[it], tt.lon[it]) }) }.getOrNull() else null
            if (ids.size >= 2) {
                for (k in ids.indices) {
                    if (k > 0) {
                        val chained = trackHops?.getOrNull(k - 1)
                        add(if (chained != null) RoutePlan(chained.lat, chained.lon, chained.distanceM, Array(chained.size - 1) { label }) else hop(ids[k - 1], ids[k], leg.kind, label))
                    }
                    val nm = tt.names[ids[k]]
                    if (stops.none { s -> s.first.name == nm && abs(s.second - cum) < 400.0 }) stops.add(Pair(Station(nm, tt.lat[ids[k]], tt.lon[ids[k]]), cum))
                }
            }
            val count = leg.calling.size - 1
            val ride = if (count > 1) ", " + count + " stops" else ""
            // A step for a ride begins once the ride is under way, leaving the step before it on show at the station.
            val at = legStart + if (n == 0 && walkIn == null) 0.0 else 60.0
            when (leg.kind) {
                'T' -> line((if (n > 0) "At " + station(leg.from) + ", change to the " + clock(leg.dep, day) + " train to " else "Train to ") + station(leg.to) + ride, at)
                'U' -> line("Underground from " + station(leg.from) + " to " + station(leg.to) + ", about " + minutesText(leg.arr - leg.dep), at)
                else -> line("Walk from " + station(leg.from) + " to " + station(leg.to) + ", about " + minutesText(leg.arr - leg.dep), at)
            }
        }
        // The walk from the last station.
        if (walkOut != null) {
            line("From " + station(lastStn) + " walk " + minutesText(walkMinutes(walkOut)) + " to " + destName + ":", cum)
            for (step in JourneySteps.walk(walkOut, cum, dist)) line(step.text, step.at)
        }
        add(walkOut)
        line("Arrive at " + destName, cum)
        stops.sortBy { s -> s.second }
        val plan = RoutePlan(lat.toDoubleArray(), lon.toDoubleArray(), cum, names.toTypedArray())
        return if (noTrains.isEmpty()) TimedRoute(plan, stops, lines, starts) else TimedRoute(plan, stops, listOf(noTrains), listOf(0.0))
    }

    /** A trip by train from the railway track alone, with no timetable: the way and an estimate of the changes. */
    private fun trainJourneyByTrack(file: File, from: Pair<Double, Double>, to: Destination, title: String, cancelled: () -> Boolean): Journey {
        val first = trainJourneyOn(file, from, to, title, cancelled, null)
        val dir = file.parentFile
        // A trip the map cannot make (a station outside it, or track that does not join up) is tried on the national railway.
        if (first.plan != null || cancelled() || !NationalRail.ready(dir)) return first
        val national = nationalNetwork(dir!!, cancelled) ?: return first
        return trainJourneyOn(file, from, to, "Great Britain", cancelled, national)
    }

    private var nationalArea: Area? = null

    /** The national railway as a station network: the one in memory, else the file saved beside the maps, else built from the rail files. */
    private fun nationalNetwork(dir: File, cancelled: () -> Boolean): Area? {
        val stamp = NationalRail.stamp(dir)
        val have = nationalArea
        if (have != null && have.file == NationalRail.waysFile(dir) && have.stamp == stamp) return have
        fun stationsOf(net: StationNetwork) = List(net.stationCount) { Station(net.name(it), net.lat(it), net.lon(it)) }
        val saved = NationalRail.netFile(dir)
        val t0 = System.currentTimeMillis()
        NetData.load(saved, stamp)?.let { data ->
            val net = StationNetwork(data)
            return Area(NationalRail.waysFile(dir), stamp, net, stationsOf(net), "loaded from the saved file in ${System.currentTimeMillis() - t0} ms").also { nationalArea = it }
        }
        preparing = true; prepProgress = 0f
        val data: NetData
        try {
            val read = NationalRail.read(dir) ?: return null
            val st = read.stations
            data = NetBuilder.build(
                read.ways, st.map { it.name }, DoubleArray(st.size) { st[it].lat }, DoubleArray(st.size) { st[it].lon }, cancelled,
                { prepProgress = it.toFloat() },
            ) ?: return null
        } finally {
            preparing = false
        }
        prepared = true
        val kept = data.save(saved, stamp)
        val net = StationNetwork(data)
        return Area(NationalRail.waysFile(dir), stamp, net, stationsOf(net), "built in ${(System.currentTimeMillis() - t0) / 1000.0} s, " + (if (kept) "saved" else "not saved")).also { nationalArea = it }
    }

    /** [national] is the network to route on, else the map's own railway. */
    private fun trainJourneyOn(file: File, from: Pair<Double, Double>, to: Destination, title: String, cancelled: () -> Boolean, national: Area?): Journey {
        fun nearest(lat: Double, lon: Double): Station? =
            if (national != null) {
                // The nearest station with railway track beside it (a miniature railway's station is passed over).
                national.stations.map { Pair(it, Router.dist(lat, lon, it.lat, it.lon)) }.filter { it.second <= STATION_REACH_M }.sortedBy { it.second }
                    .firstOrNull { val i = national.net.stationNear(it.first.lat, it.first.lon, 150.0); i >= 0 && national.net.hasTrack(i) }?.first
            } else Stations.near(file, lat, lon, STATION_REACH_M).firstOrNull()
        val reach = distanceText(STATION_REACH_M, NavRuntime.imperial)
        val origin = startStation?.let { Station(it.name, it.lat, it.lon) }
            ?: nearest(from.first, from.second)
            ?: return Journey(null, "There is no station within $reach of you. Tap a station on the map and choose Start here.")
        val end = nearest(to.lat, to.lon)
            ?: return Journey(null, "There is no station within $reach of that place. Choose a station, or a town with one.")
        if (closedStations.any { it.name == end.name }) return Journey(null, "${end.name} is being avoided. Choose another station, or reopen it by tapping it on the map.")
        if (origin.name == end.name && Router.dist(origin.lat, origin.lon, end.lat, end.lon) < 300.0) return Journey(null, "You are already at the nearest station to there. Choose a place with another station.")
        val timer = System.currentTimeMillis()
        val area = national ?: railNetwork(file, false, cancelled) ?: return Journey(null, "This map could not be read. Try importing it again.")
        val net = area.net
        val listed = area.stations
        val loadMs = System.currentTimeMillis() - timer
        val oi = net.stationNear(origin.lat, origin.lon, 150.0)
        val ei = net.stationNear(end.lat, end.lon, 150.0)
        if (oi < 0 || !net.hasTrack(oi)) return Journey(null, "${origin.name} has no railway track in this map.")
        if (ei < 0 || !net.hasTrack(ei)) return Journey(null, "${end.name} has no railway track in this map.")
        // Closed stations cannot be boarded, left or changed at, and the track round them cannot be used (the start and end excepted).
        val closed = closedStations
        val closedFlags = BooleanArray(listed.size) { i -> closed.any { it.name == listed[i].name && Router.dist(it.lat, it.lon, listed[i].lat, listed[i].lon) < 400.0 } }
        val blocked = blockedBy(emptyList())
        fun walk(a: Pair<Double, Double>, b: Pair<Double, Double>): RoutePlan? {
            val d = Router.dist(a.first, a.second, b.first, b.second)
            if (d < 40.0) return null
            val ways = runCatching { waysFor(file, a, Destination("", b.first, b.second), Mode.FOOT, false, null, cancelled) }.getOrNull()
            val routed = ways?.let { Router.route(it, Mode.FOOT, a.first, a.second, b.first, b.second, null, true) }
            return routed ?: RoutePlan(doubleArrayOf(a.first, b.first), doubleArrayOf(a.second, b.second), d, arrayOf(null))
        }
        // A start station chosen from far away is a plan made from that station: there is no walk to it from here.
        val planned = startStation != null && (NavRuntime.estimate() == null || Router.dist(from.first, from.second, origin.lat, origin.lon) > STATION_REACH_M)
        val walkIn = if (startAboard || planned) null else walk(from, Pair(origin.lat, origin.lon))
        val walkOut = walk(Pair(end.lat, end.lon), Pair(to.lat, to.lon))
        var failure = ""
        var builtChanges = 0
        var routed: NetRoute? = null
        var cleanAlong = DoubleArray(0)
        fun build(avoid: RoutePreference?): RoutePlan? {
            val found = net.route(oi, ei, closedFlags, blocked, avoid)
            if (found == null) { failure = net.failure; return null }
            routed = found
            builtChanges = found.changes
            val label = "the train to ${end.name}"
            // The line between stations is drawn as for timetabled trains (the station network's own geometry can jump from one line to another).
            val cleaned = cleanTrack(found, listed, file.parentFile, label) { a, b -> walk(a, b) }
            cleanAlong = cleaned?.second ?: found.alongM
            val track = cleaned?.first ?: found.plan
            val named = if (cleaned != null) track else RoutePlan(track.lat, track.lon, track.distanceM, Array(track.size - 1) { i -> track.names[i]?.takeIf { it.startsWith("Walk to ") } ?: label })
            val lat = ArrayList<Double>(); val lon = ArrayList<Double>(); val names = ArrayList<String?>()
            var total = 0.0
            for (p in listOfNotNull(walkIn, named, walkOut)) {
                val skip = if (lat.isNotEmpty() && Router.dist(lat.last(), lon.last(), p.lat[0], p.lon[0]) < 1.0) 1 else 0
                if (lat.isNotEmpty() && skip == 0) names.add(null)
                for (i in skip until p.size) { lat.add(p.lat[i]); lon.add(p.lon[i]) }
                for (i in 0 until p.size - 1) names.add(p.names[i])
                total += p.distanceM
            }
            return RoutePlan(lat.toDoubleArray(), lon.toDoubleArray(), total, names.toTypedArray())
        }
        val routeStart = System.currentTimeMillis()
        val main = build(null) ?: return Journey(
            null,
            if (failure == "joined" && closedStations.isNotEmpty()) "No other railway found from ${origin.name} to ${end.name} without ${closedStations.joinToString(" or ") { it.name }}. The map may not join the remaining tracks up."
            else if (failure == "joined" || failure.isEmpty()) "No railway found from ${origin.name} to ${end.name} in $title, even with walks between stations. The map may not join them up."
            else "There is no railway near ${if (failure == "start") origin.name else end.name}.",
        )
        val mainRoute = routed!!
        val mainAlong = cleanAlong
        timing = (if (loadMs > 50) "railway " + area.how + ", " else "") + "routed in ${System.currentTimeMillis() - routeStart} ms"
        // The alternative steers clear of the main route's track; it is kept only when it is a different route of sensible length.
        val used = HashSet<Long>()
        fun cellOf(la: Double, lo: Double) = (floor(la * 4000).toLong() shl 32) xor (floor(lo * 4000).toLong() and 0xFFFFFFFFL)
        for (i in 0 until main.size) used.add(cellOf(main.lat[i], main.lon[i]))
        val avoid = RoutePreference { la, lo ->
            val ci = floor(la * 4000).toLong(); val cj = floor(lo * 4000).toLong()
            var hit = false
            for (di in -1L..1L) for (dj in -1L..1L) if (!hit && ((ci + di) shl 32 xor ((cj + dj) and 0xFFFFFFFFL)) in used) hit = true
            hit
        }
        val mainChanges = builtChanges
        val alt = build(avoid)
        val differs = alt != null && alt.distanceM <= main.distanceM * 2.5 && !(alt.size == main.size && abs(alt.distanceM - main.distanceM) < 1.0)
        // The stations the route stops at, with the distance along it, so the next one can be offered as a place to start again.
        val offset = walkIn?.distanceM ?: 0.0
        val stops = ArrayList<Pair<Station, Double>>()
        for (k in mainRoute.stations.indices) {
            val st = listed[mainRoute.stations[k]]
            val at = offset + mainAlong[k]
            if (stops.none { it.first.name == st.name && abs(it.second - at) < 400.0 }) stops.add(Pair(st, at))
        }
        stops.sortBy { it.second }
        return Journey(main, "", if (differs) alt else null, alt != null && !differs, stops, mainChanges, builtChanges)
    }

    /**
     * The route of [found] drawn the way timetabled trains are: along the national track between each pair of its stations,
     * a walk by the walking router, else a straight line; with the metres along it for each station.
     * Null when there is no national track data, which leaves the network's own line.
     */
    private fun cleanTrack(found: NetRoute, listed: List<Station>, dir: File?, label: String, walk: (Pair<Double, Double>, Pair<Double, Double>) -> RoutePlan?): Pair<RoutePlan, DoubleArray>? {
        val g = trackGraph(dir) ?: return null
        val plan = found.plan
        val n = found.stations.size
        if (n < 2 || plan.size < 2) return null
        // Which stretches are walks between stations is read from the network's own route.
        val cum = DoubleArray(plan.size)
        for (i in 1 until plan.size) cum[i] = cum[i - 1] + Router.dist(plan.lat[i - 1], plan.lon[i - 1], plan.lat[i], plan.lon[i])
        val index = IntArray(n) { k ->
            var best = 0
            for (i in 0 until plan.size) if (abs(cum[i] - found.alongM[k]) < abs(cum[best] - found.alongM[k])) best = i
            best
        }
        val lat = ArrayList<Double>(); val lon = ArrayList<Double>(); val names = ArrayList<String?>()
        val mark = IntArray(n)   // the vertex each station is at
        fun bearingDot(a: Int, la: Double, lo: Double): Double {
            // Cosine of the angle between the step a-1 to a and the step from a to the new point (-1 is a turn straight back).
            val k = cos(Math.toRadians(lat[a]))
            val x1 = (lon[a] - lon[a - 1]) * k; val y1 = lat[a] - lat[a - 1]
            val x2 = (lo - lon[a]) * k; val y2 = la - lat[a]
            val n1 = hypot(x1, y1); val n2 = hypot(x2, y2)
            return if (n1 < 1e-12 || n2 < 1e-12) 0.0 else (x1 * x2 + y1 * y2) / (n1 * n2)
        }
        fun add(la: Double, lo: Double, name: String?) {
            if (lat.isNotEmpty() && Router.dist(lat.last(), lon.last(), la, lo) < 0.5) return
            // A line that runs out along the track and straight back (into a station's own stub of track, or past a station and
            // back) is cut at its turning point, so the route does not backtrack to change track.
            while (lat.size >= 2 && names.last() == name && bearingDot(lat.size - 1, la, lo) < -0.95) {
                lat.removeAt(lat.size - 1); lon.removeAt(lon.size - 1); names.removeAt(names.size - 1)
                for (q in 0 until n) if (mark[q] > lat.size - 1) mark[q] = lat.size - 1
            }
            if (lat.isNotEmpty()) {
                if (Router.dist(lat.last(), lon.last(), la, lo) < 0.5) return
                names.add(name)
            }
            lat.add(la); lon.add(lo)
        }
        val first = listed[found.stations[0]]
        add(first.lat, first.lon, null)
        for (k in 1 until n) {
            val a = listed[found.stations[k - 1]]; val b = listed[found.stations[k]]
            val walkName = (index[k - 1] until index[k]).firstNotNullOfOrNull { plan.names[it]?.takeIf { nm -> nm.startsWith("Walk to ") } }
            if (walkName != null) {
                val w = walk(Pair(a.lat, a.lon), Pair(b.lat, b.lon))
                if (w != null) for (i in 0 until w.size) add(w.lat[i], w.lon[i], walkName) else add(b.lat, b.lon, walkName)
            } else {
                val seg = runCatching { g.route(a.lat, a.lon, b.lat, b.lon) }.getOrNull()
                if (seg != null) for (i in 0 until seg.size) add(seg.lat[i], seg.lon[i], label)
            }
            add(b.lat, b.lon, label)
            mark[k] = lat.size - 1
        }
        val cum2 = DoubleArray(lat.size)
        for (i in 1 until lat.size) cum2[i] = cum2[i - 1] + Router.dist(lat[i - 1], lon[i - 1], lat[i], lon[i])
        val along = DoubleArray(n) { cum2[mark[it].coerceIn(0, lat.size - 1)] }
        val total = if (lat.isEmpty()) 0.0 else cum2.last()
        if (lat.size < 2) return null
        return Pair(RoutePlan(lat.toDoubleArray(), lon.toDoubleArray(), total, names.toTypedArray()), along)
    }

    /** Track that cannot be used: the closed stretches, and the ground round each closed station. Null when nothing is closed. */
    private fun blockedBy(stations: List<Station>): RoutePreference? {
        val sections = closedSections
        if (sections.isEmpty() && stations.isEmpty()) return null
        fun key(ci: Long, cj: Long) = (ci shl 32) xor (cj and 0xFFFFFFFFL)
        val cells = HashSet<Long>()
        for (s in sections) for ((lat, lon) in s) cells.add(key(floor(lat * 3000).toLong(), floor(lon * 3000).toLong()))
        return RoutePreference { la, lo ->
            val ci = floor(la * 3000).toLong(); val cj = floor(lo * 3000).toLong()
            var hit = false
            for (di in -1L..1L) for (dj in -1L..1L) if (!hit && key(ci + di, cj + dj) in cells) hit = true
            hit || stations.any { Router.dist(la, lo, it.lat, it.lon) <= STATION_CLOSED_M }
        }
    }

    private fun countDisruptions() { disruptions = closedStations.size + closedSections.size }

    /** Marks [station] closed for this journey and finds the route again without it. */
    fun closeStation(station: Station) {
        if (closedStations.none { it.name == station.name }) closedStations = closedStations + station
        pickingBlocked = false; stationCard = null; busStopCard = null
        countDisruptions()
        reroute()
    }

    /** Opens a closed station again and finds the route again. */
    fun reopenStation(station: Station) {
        closedStations = closedStations.filter { it.name != station.name }
        pickingBlocked = false; stationCard = null; busStopCard = null
        countDisruptions()
        reroute()
    }

    fun isClosed(station: Station): Boolean = closedStations.any { it.name == station.name }

    /** Forgets every closed station and stretch, and finds the route again if one is set. */
    fun clearDisruptionsAndReroute() {
        clearDisruptions()
        reroute()
    }

    /** Disruptions belong to one journey: they are cleared when it ends. */
    private fun clearDisruptions() {
        closedStations = emptyList(); closedSections = emptyList(); disruptions = 0; pickingBlocked = false
    }

    /** The Underground setting changed: a train route on screen is worked out again with or without it. */
    fun tubeChanged() { if (NavRuntime.selectedMode == Mode.TRAIN) reroute() }

    private fun reroute() {
        destination?.let { if (!waiting && !retracing && NavRuntime.selectedMode == Mode.TRAIN) go(it, rerouting = plan != null) }
    }

    /** Marks the track from the next station on [p] to the one after as closed, apart from its ends near the stations. */
    private fun closeSectionAhead(p: RoutePlan) {
        val next = stops.firstOrNull { it.second > alongM + 30.0 } ?: return
        var from = alongM + SECTION_TRIM_M
        var to = next.second - SECTION_TRIM_M
        if (to <= from) { val mid = (alongM + next.second) / 2; from = mid - 10.0; to = mid + 10.0 }
        val pts = ArrayList<Pair<Double, Double>>()
        var d = 0.0
        for (i in 0 until p.size - 1) {
            val seg = Router.dist(p.lat[i], p.lon[i], p.lat[i + 1], p.lon[i + 1])
            val s0 = d; val s1 = d + seg
            if (seg > 0.0 && s1 >= from && s0 <= to) {
                var x = max(from, s0)
                val b = min(to, s1)
                while (x <= b) {
                    val t = (x - s0) / seg
                    pts.add(Pair(p.lat[i] + t * (p.lat[i + 1] - p.lat[i]), p.lon[i] + t * (p.lon[i + 1] - p.lon[i])))
                    x += 10.0
                }
            }
            d = s1
        }
        if (pts.isEmpty()) return
        closedSections = closedSections + listOf(pts)
        countDisruptions()
    }

    /** The entries of the last [stationsFirst] result that are stations, so they can be labelled as such. */
    @Volatile var stationEntries: Set<PlaceEntry> = emptySet()

    /** [hits] as stations, then other places, then roads, each group in its own order. Does file work: call off the main thread. */
    fun stationsFirst(hits: List<PlaceHit>, query: String = "", lat: Double = 0.0, lon: Double = 0.0): List<PlaceHit> {
        val file = activeFile() ?: return hits
        // Only places can be stations; roads are never checked.
        val candidates = hits.filter { !it.entry.isRoad }
        val flags = Stations.areStations(file, candidates.map { Triple(it.entry.name, it.entry.lat, it.entry.lon) })
        val stations = candidates.filterIndexed { i, _ -> flags[i] }
        // Stations of the national railway that the map does not show (a station is named once, whichever file it comes from).
        val dir = file.parentFile
        val national = if (query.isNotBlank() && NationalRail.ready(dir)) {
            PlaceIndex.search(NationalRail.entries(dir!!), query, lat, lon, 6)
                .filter { n -> stations.none { it.entry.name.equals(n.entry.name, ignoreCase = true) && Router.dist(it.entry.lat, it.entry.lon, n.entry.lat, n.entry.lon) < 2000.0 } }
        } else emptyList()
        stationEntries = (stations + national).map { it.entry }.toSet()
        return stations + national + candidates.filterIndexed { i, _ -> !flags[i] } + hits.filter { it.entry.isRoad }
    }

    /** False when the last bus stop search found no bus data on the phone at all. */
    @Volatile var busDataPresent = true

    /** The entries of the last [busStopsFirst] result that are bus stops, so they can be labelled as such. */
    @Volatile var busStopEntries: Set<PlaceEntry> = emptySet()

    /** Bus stops matching [query] (a stop is one entry whichever side of the road), then [hits]. Does file work: call off the main thread. */
    fun busStopsFirst(hits: List<PlaceHit>, query: String, lat: Double, lon: Double): List<PlaceHit> {
        val dir = activeFile()?.parentFile ?: return hits
        // All the bus data on the phone, not just the open map's: a stop in Worthing is found with the South East map open.
        val stops = BusData.stopsMatching(dir, query, lat, lon, 6).also { busDataPresent = it != null } ?: return hits
        busStopEntries = stops.map { it.entry }.toSet()
        return stops + hits.filter { h -> stops.none { it.entry.name == h.entry.name && Router.dist(it.entry.lat, it.entry.lon, h.entry.lat, h.entry.lon) < 150.0 } }
    }

    /** Looks for a station or bus stop within [reachM] of a tapped spot and offers the nearer one, as a start or destination. */
    fun lookupStation(lat: Double, lon: Double, reachM: Double) {
        val file = activeFile() ?: return
        scope.launch {
            // Only what is drawn can be tapped: stations with the Railways layer on, stops with the Bus layer on.
            val station = if (NavRuntime.railColourNow() != 0) Stations.near(file, lat, lon, reachM).firstOrNull() else null
            val stop = if (NavRuntime.busColourNow() != 0) busStopAt(file, lat, lon, reachM) else null
            val stationAt = station?.let { Router.dist(lat, lon, it.lat, it.lon) } ?: Double.MAX_VALUE
            if (station != null && stationAt <= (stop?.second ?: Double.MAX_VALUE)) stationCard = station
            else if (stop != null) busStopCard = stop.first
        }
    }

    /** The bus stop nearest a tapped spot, with the routes that call there, and how far it is; null when none is within [reachM]. */
    private fun busStopAt(file: File, lat: Double, lon: Double, reachM: Double): Pair<BusStopCard, Double>? {
        // From the bus data round the spot (all the maps' data), never a whole country's network.
        val dir = file.parentFile
        val net = if (dir != null && BusData.canPlanAny(dir)) BusData.netAll(dir, Pair(lat, lon), Pair(lat + 0.001, lon)) else BusData.net(file)
        if (net != null) {
            val hit = net.near(lat, lon, reachM).firstOrNull() ?: return null
            return Pair(BusStopCard(BusNet.plain(net.names[hit.first]), net.lat[hit.first], net.lon[hit.first], net.servicesAt(hit.first).distinctBy { it.first }), hit.second)
        }
        val stop = BusWindow.stopNear(file, lat, lon, reachM) ?: return null
        return Pair(BusStopCard(BusNet.plain(stop.name), stop.lat, stop.lon, stop.routes.split(' ').filter { it.isNotEmpty() }.map { Triple(it, "", 0) }), Router.dist(lat, lon, stop.lat, stop.lon))
    }

    /** Starts the journey from the station (Train) or stop (Bus) nearest a place chosen on the map; says so in the chooser when there is none close. */
    fun startNear(lat: Double, lon: Double) {
        val file = activeFile() ?: return
        val bus = NavRuntime.selectedMode == Mode.BUS
        scope.launch {
            if (bus) {
                val stop = busStopAt(file, lat, lon, 400.0)
                if (stop == null) { chooseNote = "No bus stop within 400 m of the pin. Move the pin closer to one."; return@launch }
                choosing = false; chooseNote = ""
                startFromStop(stop.first)
            } else {
                val st = Stations.near(file, lat, lon, 1500.0).firstOrNull()
                if (st == null) { chooseNote = "No station within " + distanceText(1500.0, NavRuntime.imperial) + " of the pin. Move the pin closer to one."; return@launch }
                choosing = false; chooseNote = ""
                startFrom(st)
            }
            NavRuntime.panE = 0.0; NavRuntime.panN = 0.0
        }
    }

    /** Starts the bus journey from a stop chosen on the map. */
    fun startFromStop(c: BusStopCard) {
        startStation = Destination(c.name, c.lat, c.lon)
        busStopCard = null
        destination?.let { go(it, rerouting = plan != null) }
    }

    /** Starts the journey from [station] instead of the nearest one, and finds the route again if one is set. */
    fun startFrom(station: Station) {
        startStation = Destination(station.name, station.lat, station.lon)
        startAboard = false; pickingStart = false
        stationCard = null
        // Waiting for a position, the chosen station is enough to plan from.
        destination?.let { if (!retracing && (!waiting || NavRuntime.selectedMode == Mode.TRAIN)) go(it, rerouting = plan != null) }
    }

    /**
     * Starts again from the station the person is at (within 250 m of the position); there is no walk to it. With
     * [closeAhead] the route ahead on the main route is taken as unusable, so the new route avoids it.
     */
    fun startAtCurrent(closeAhead: Boolean = false) {
        val file = activeFile() ?: return
        val here = NavRuntime.estimate() ?: run { note = "Waiting for your position."; return }
        scope.launch {
            val st = Stations.near(file, here.first, here.second, 250.0).firstOrNull()
            if (st == null) { note = "You are not at a station. Choose the nearest station, or tap one on the map."; return@launch }
            if (closeAhead) plan?.let { closeSectionAhead(it) }
            startStation = Destination(st.name, st.lat, st.lon); startAboard = true; pickingStart = false; pickingBlocked = false
            destination?.let { if (!waiting && !retracing) go(it, rerouting = plan != null) }
        }
    }

    /** Switches to the kept route of the other shortest/paths setting, and keeps the one just left. */
    fun swap() {
        val now = plan ?: return
        val next = other ?: return
        val mode = NavRuntime.selectedMode
        if (mode == Mode.FOOT) NavRuntime.footPaths = !NavRuntime.footPaths else if (mode == Mode.BIKE) NavRuntime.bikePaths = !NavRuntime.bikePaths else if (mode == Mode.HORSE) NavRuntime.horsePaths = !NavRuntime.horsePaths
        plan = next
        other = now
        swapCount++
        val c = changes; changes = otherChanges; otherChanges = c
        val il = itinerary; itinerary = otherItinerary; otherItinerary = il
        val ia = itineraryAt; itineraryAt = otherItineraryAt; otherItineraryAt = ia
        if (otherStops.isNotEmpty()) { val st = stops; stops = otherStops; otherStops = st }
        val at = NavRuntime.estimate()
        val fix = at?.let { Router.locate(next, it.first, it.second) }
        alongM = fix?.alongM ?: 0.0
        leftM = max(0.0, next.distanceM - alongM)
        offSince = 0L
    }

    /** Lets go of the place names, road index and the train and Underground networks held in memory; each is read again when next needed. */
    fun freeMemory() {
        entries = null; roads = null; indexProgress = -1f; indexFor = ""; indexJob?.cancel(); cacheWays = null
        area = null; trackGraphHeld = null; tubeGraphHeld = null
    }

    /** Finds the route again when the travel mode has changed since it was made. */
    fun onModeChanged(mode: Mode) {
        val dest = destination ?: return
        if (waiting || retracing || routeMode == null || routeMode == mode) return
        // The old route belongs to the old mode (a train or bus line is drawn dashed and straight between stops), so it leaves the screen now.
        routeJob?.cancel()
        plan = null; other = null; sameRoute = false; leftM = 0.0; alongM = 0.0
        busOptions = emptyList(); busChoice = 0
        stops = emptyList(); itinerary = emptyList(); itineraryAt = emptyList(); otherItinerary = emptyList(); otherItineraryAt = emptyList(); otherStops = emptyList(); changes = 0; otherChanges = 0
        go(dest, rerouting = false)
    }

    private fun inside(b: DoubleArray, lat: Double, lon: Double) = lat >= b[0] && lat <= b[2] && lon >= b[1] && lon <= b[3]

    /** Metres from ([lat], [lon]) to the straight line from [a] to [b]. */
    private fun lineDistance(lat: Double, lon: Double, a: Pair<Double, Double>, b: Pair<Double, Double>): Double {
        val cl = cos(Math.toRadians(lat))
        val bx = (b.second - a.second) * 111_320.0 * cl; val by = (b.first - a.first) * 111_320.0
        val px = (lon - a.second) * 111_320.0 * cl; val py = (lat - a.first) * 111_320.0
        val l2 = bx * bx + by * by
        val t = if (l2 < 1e-9) 0.0 else ((px * bx + py * by) / l2).coerceIn(0.0, 1.0)
        return hypot(px - t * bx, py - t * by)
    }

    /** The usable ways for the trip: `wide` is the whole area between and round the two places, otherwise a strip along the line. */
    private const val ATTEMPT_DONE = 0
    private const val ATTEMPT_TOO_BIG = 1
    private const val ATTEMPT_UNREADABLE = 2
    private const val ATTEMPT_MEMORY_ERROR = 3

    /** One read of the roads and one search over them. [session] is set only when a route was found: the network built for it, which the other route is searched over next. */
    private class Attempt(
        val status: Int, val plan: RoutePlan? = null, val session: Router.Session? = null,
        val failure: String = "", val detail: String = "", val readMs: Long = 0L, val routeMs: Long = 0L,
    )

    /** The network over the ways read for a trip; [status] is [ATTEMPT_DONE] when [session] was opened (null if cancelled). */
    private class Opened(val status: Int, val session: Router.Session? = null, val readMs: Long = 0L, val searchStart: Long = 0L)

    /** Reads the ways and builds the network over them. The ways are let go when this returns, so the search runs without them in memory. */
    private fun open(file: File, from: Pair<Double, Double>, to: Destination, mode: Mode, wide: Boolean, limit: RoadKind?, long: Boolean, cancelled: () -> Boolean): Opened {
        val readStart = System.currentTimeMillis()
        val ways = try {
            waysFor(file, from, to, mode, wide, limit, cancelled)
        } catch (e: OutOfMemoryError) {
            return Opened(ATTEMPT_MEMORY_ERROR)
        } ?: return Opened(ATTEMPT_UNREADABLE)
        if (long && (RoadSource.lowMemory || ways.size >= LONG_MAX_WAYS)) return Opened(ATTEMPT_TOO_BIG)
        val searchStart = System.currentTimeMillis()
        val session = Router.open(ways, mode, (from.first + to.lat) / 2, NcnData.preferenceFor(mode), NavRuntime.pathsFor(mode), cancelled = cancelled)
        return Opened(ATTEMPT_DONE, session, searchStart - readStart, searchStart)
    }

    private fun attempt(file: File, from: Pair<Double, Double>, to: Destination, mode: Mode, wide: Boolean, limit: RoadKind?, long: Boolean, cancelled: () -> Boolean): Attempt {
        val opened = open(file, from, to, mode, wide, limit, long, cancelled)
        if (opened.status != ATTEMPT_DONE) return Attempt(opened.status)
        val session = opened.session
        val found = if (mode == Mode.FOOT) session?.routeFoot(NavRuntime.pathsFor(mode), from.first, from.second, to.lat, to.lon, cancelled) else session?.route(from.first, from.second, to.lat, to.lon, cancelled)
        val readMs = opened.readMs
        val routeMs = System.currentTimeMillis() - opened.searchStart
        if (found != null) return Attempt(ATTEMPT_DONE, found, session, readMs = readMs, routeMs = routeMs)
        val reach = Router.lastReachM
        val detail = "From here " + distanceText(reach.first, NavRuntime.imperial) + " of roads and paths join up; from there " + distanceText(reach.second, NavRuntime.imperial) + "."
        return Attempt(ATTEMPT_DONE, failure = Router.lastFailure, detail = detail, readMs = readMs, routeMs = routeMs)
    }

    /** What the last staged trip tried, for the card when it fails: how the main-road guide was looked for, and what the last stage did. */
    private var stageLog = ""

    /** The trip in stages of [STAGE_LEG_M], each an ordinary search over the roads of a modest area. [progress] is told the distance reached and the length in all. */
    private fun stagedRoute(file: File, from: Pair<Double, Double>, to: Destination, mode: Mode, cancelled: () -> Boolean, tune: GuideTune = GuideTune(), progress: (Double, Double) -> Unit): Staged.Result {
        val guideLog = StringBuilder()
        val corridor = corridorFor(file, from, to, mode, cancelled, guideLog, tune)
        inStages = true
        val legFn = { aLat: Double, aLon: Double, bLat: Double, bLon: Double ->
            val start = Pair(aLat, aLon)
            val end = Destination(to.name, bLat, bLon)
            try {
                var r = attempt(file, start, end, mode, false, null, false, cancelled)
                if (r.status == ATTEMPT_DONE && r.plan == null && r.failure == "joined") r = attempt(file, start, end, mode, true, null, false, cancelled)
                when (r.status) {
                    ATTEMPT_MEMORY_ERROR -> Staged.Leg(null, memory = true)
                    ATTEMPT_UNREADABLE -> Staged.Leg(null, "unreadable")
                    else -> Staged.Leg(r.plan, r.failure, detail = r.detail)
                }
            } catch (e: OutOfMemoryError) {
                Staged.Leg(null, memory = true)
            }
        }
        val passes = if (mode == Mode.FOOT) POLISH_PASSES[NavRuntime.routeEffort.coerceIn(0, 2)] else 0
        val stageShare = if (passes > 0) 0.6 else 1.0
        val result = try {
            val staged = Staged.route(from.first, from.second, to.lat, to.lon, STAGE_LEG_M, legFn, { done, all -> progress(done * stageShare, all) }, cancelled, corridor)
            val built = staged.plan
            // A walker's route is then shortened: windows of it are searched again between their own points, as many passes as keep gaining.
            if (built == null || passes == 0) staged else {
                note = "Shortening the route… This can take a few minutes. Keep the app open."
                val plan = Staged.polishAll(built, STAGE_LEG_M, passes, POLISH_MIN_GAIN, legFn, { done -> progress(stageShare + (1 - stageShare) * done, 1.0) }, cancelled)
                Staged.Result(plan, staged.failure, staged.coveredM, staged.log)
            }
        } finally { inStages = false }
        cacheWays = null
        stageLog = "Main-road guide: " + guideLog.toString().trim() + "\n" + result.log
        return result
    }

    /** Settings of the main-road guide that the guide test varies: the smallest cell, a cost for motorways (null: left out), and whether every class costs the same (null: on foot only). */
    internal class GuideTune(val floorM: Double = 2_000.0, val motorwayCost: Double? = null, val flat: Boolean? = null, val grids: Int = 16, val multi: Boolean = true)

    /** For the guide test: the guide of a trip made with [tune], as its length, points and time, then the guide's own account of the read. */
    internal fun guideTest(file: File, from: Pair<Double, Double>, to: Destination, mode: Mode, tune: GuideTune, cancelled: () -> Boolean): String {
        val log = StringBuilder()
        val started = System.currentTimeMillis()
        val guide = corridorFor(file, from, to, mode, cancelled, log, tune)
        val seconds = (System.currentTimeMillis() - started) / 1000
        val what = if (guide == null) "no guide" else distanceText(guide.length, NavRuntime.imperial) + " in " + guide.lat.size + " points"
        return "$what, $seconds s. " + log.toString().trim()
    }

    /** For the guide test: the whole trip as it would be found now, as its length and the time it took, or why none was found. */
    internal fun tripTest(file: File, from: Pair<Double, Double>, to: Destination, mode: Mode, tune: GuideTune, cancelled: () -> Boolean): String {
        val started = System.currentTimeMillis()
        val result = stagedRoute(file, from, to, mode, cancelled, tune) { _, _ -> }
        val seconds = (System.currentTimeMillis() - started) / 1000
        return (result.plan?.let { distanceText(it.distanceM, NavRuntime.imperial) } ?: ("no trip found (" + result.failure + ")")) + ", $seconds s"
    }

    /** For the guide test: the length in metres of an ordinary search between two near places, or null if none is found. */
    internal fun shortTest(file: File, from: Pair<Double, Double>, to: Pair<Double, Double>, mode: Mode, cancelled: () -> Boolean): Double? =
        attempt(file, from, Destination("", to.first, to.second), mode, false, null, false, cancelled).plan?.distanceM

    /**
     * A line for the stages to follow, so the way goes round water and other places a straight line cannot cross. It is found over a coarse
     * picture of the roads ([CoarseGrids]) made from what the map holds for a low zoom, which is only the main roads and is quick to read. The picture
     * covers the whole area round the two places, as a trip can go hundreds of kilometres from the straight line between them (Cornwall to Scotland
     * goes round the Bristol Channel and the Irish Sea), and holds the classes of road the travel mode may use. Null when none joins the two places up.
     * Each attempt is noted in [log].
     */
    private fun corridorFor(file: File, from: Pair<Double, Double>, to: Destination, mode: Mode, cancelled: () -> Boolean, log: StringBuilder, tune: GuideTune = GuideTune(), zooms: List<Int> = listOf(10, 12)): Staged.Corridor? {
        val map = RoadSource.bounds(file)
        if (map == null) { log.append("map unreadable; "); return null }
        val s = min(from.first, to.lat); val n = max(from.first, to.lat)
        val w = min(from.second, to.lon); val e = max(from.second, to.lon)
        val marginM = max(20_000.0, GUIDE_MARGIN * Router.dist(s, w, n, e))
        val south = max(map[0], s - marginM / 111_320.0); val north = min(map[2], n + marginM / 111_320.0)
        val dLon = marginM / (111_320.0 * cos(Math.toRadians((s + n) / 2)))
        val west = max(map[1], w - dLon); val east = min(map[3], e + dLon)
        val classes = listOf(RoadKind.MOTORWAY, RoadKind.TRUNK, RoadKind.PRIMARY, RoadKind.SECONDARY, RoadKind.TERTIARY, RoadKind.RESIDENTIAL)
        val usable = BooleanArray(classes.size) { MapMatcher.weight(mode, classes[it]) > 0.0 || (tune.motorwayCost != null && classes[it] == RoadKind.MOTORWAY) }
        // The guide costs a metre of each class as the stages do, but as for the shortest way: it holds only main roads, which a preference for
        // footpaths or cycle paths cannot tell apart, so that preference would only send it a long way round for quieter roads. The stages, which
        // see the paths, still favour them. A vehicle's guide follows how likely each class is for it.
        val motor = mode == Mode.CAR || mode == Mode.BUS
        // On foot a trunk road costs no more than another in the guide: walkers do use them (the A9 on the way to John o' Groats), and costing them 1.5 made the guide 26 miles longer.
        val flat = tune.flat ?: (mode == Mode.FOOT)
        val costs = DoubleArray(classes.size) {
            val own = tune.motorwayCost
            when {
                own != null && classes[it] == RoadKind.MOTORWAY -> own
                flat -> 1.0
                motor -> 1.0 / max(0.34, MapMatcher.weight(mode, classes[it]))
                else -> Router.costFactor(mode, classes[it], false)
            }
        }
        // Zoom 10 holds the main roads down to tertiary on the usual map file; 12 adds the minor ones where those do not join up.
        // The guide is made on grids laid half a cell apart as well, and the shortest is kept: where two ways round are almost level, where
        // the grid falls would otherwise decide which a start a few hundred yards away is given.
        val shifts = if (tune.multi) listOf(Pair(0.0, 0.0), Pair(0.5, 0.0), Pair(0.0, 0.5), Pair(0.5, 0.5)) else listOf(Pair(0.0, 0.0))
        val cosMid = cos(Math.toRadians((s + n) / 2))
        for (zoom in zooms) {
            var best: Staged.Corridor? = null
            log.append("zoom $zoom: ")
            for ((k, shift) in shifts.withIndex()) {
                if (cancelled()) return null
                val started = System.currentTimeMillis()
                val grid = CoarseGrids(south - shift.first * tune.floorM / 111_320.0, west - shift.second * tune.floorM / (111_320.0 * cosMid), north, east, costs, tune.floorM, tune.grids)
                var roads = 0
                val tiles = RoadSource.skeleton(file, south, west, north, east, zoom, { progress = (k + it) / shifts.size * GUIDE_SHARE }, cancelled) { kind, la, lo ->
                    val c = classes.indexOf(kind)
                    if (c >= 0 && usable[c]) { grid.addLine(la, lo, c); roads++ }
                }
                if (cancelled()) return null
                val seconds = (System.currentTimeMillis() - started) / 1000
                if (tiles < 0) { log.append("map unreadable; "); break }
                if (k == 0) {
                    log.append(tiles).append(" tiles, ").append(roads).append(" roads, ").append(grid.marked).append(" of ").append(grid.nx * grid.ny).append(" cells of ")
                        .append(distanceText(grid.cellM, NavRuntime.imperial)).append(", ").append(grid.count).append(" grids, ").append(seconds).append(" s; ")
                }
                val path = grid.route(from.first, from.second, to.lat, to.lon, GUIDE_SNAP_M, cancelled)
                if (path == null) { log.append("no path on this guide; "); continue }
                val guide = Staged.Corridor(path.lat, path.lon, true)
                log.append("guide ").append(distanceText(guide.length, NavRuntime.imperial)).append(" in ").append(path.cells).append(" cells; ")
                val kept = best
                if (kept == null || guide.length < kept.length) best = guide
            }
            if (best != null) return best
        }
        return null
    }

    private fun waysFor(file: File, from: Pair<Double, Double>, to: Destination, mode: Mode, wide: Boolean, limit: RoadKind?, cancelled: () -> Boolean): List<RoadWay>? {
        val s = min(from.first, to.lat); val n = max(from.first, to.lat)
        val w = min(from.second, to.lon); val e = max(from.second, to.lon)
        val cached = cacheWays
        if (wide && cached != null && cacheFile == file.path && cacheMode == mode && s >= cacheBox[0] && w >= cacheBox[1] && n <= cacheBox[2] && e <= cacheBox[3]) return cached
        val straight = Router.dist(from.first, from.second, to.lat, to.lon)
        val long = limit != null
        val marginM = if (wide) max(1500.0, 0.25 * Router.dist(s, w, n, e)) else if (long) min(max(5000.0, 0.06 * straight), 20000.0) else max(1500.0, 0.15 * straight)
        val dLat = marginM / 111_320.0
        val dLon = marginM / (111_320.0 * cos(Math.toRadians((s + n) / 2)))
        val box = doubleArrayOf(s - dLat, w - dLon, n + dLat, e + dLon)
        val a = Pair(from.first, from.second); val b = Pair(to.lat, to.lon)
        val ways = RoadSource.loadBox(
            file, box[0], box[1], box[2], box[3], { if (!inStages) progress = it }, cancelled,
            tileWanted = { la, lo -> wide || lineDistance(la, lo, a, b) <= marginM + 600.0 },
            kindWanted = { MapMatcher.weight(mode, it) > 0.0 },
            // On a long trip only the main roads are kept away from both ends, which keeps the search small enough for the phone.
            kindWantedAt = { kind, la, lo ->
                limit == null || kind <= limit ||
                    Router.dist(la, lo, from.first, from.second) < NEAR_END_M || Router.dist(la, lo, to.lat, to.lon) < NEAR_END_M
            },
            maxWays = if (long) LONG_MAX_WAYS else 600_000,
            memoryGuard = long,
            useCache = !long,   // the main-road reads of a long trip cover too much to keep
        ) ?: return null
        if (wide) { cacheWays = ways; cacheFile = file.path; cacheBox = box; cacheMode = mode }
        return ways
    }

    fun stop() {
        routeJob?.cancel()
        busOptions = emptyList(); busChoice = 0; mapOffer = null; swapOffer = null; awaitingTo = null; wholeMapOffer = null
        busy = false; waiting = false; deciding = false; retracing = false; plan = null; other = null; sameRoute = false; destination = null; note = ""; leftM = 0.0; alongM = 0.0; choosing = false; startStation = null; startAboard = false; pickingStart = false; stops = emptyList(); itinerary = emptyList(); itineraryAt = emptyList(); otherItinerary = emptyList(); otherItineraryAt = emptyList(); otherStops = emptyList(); changes = 0; otherChanges = 0
        clearDisruptions()
    }

    /** The place a regional map is offered for (arrived somewhere no map on this phone covers); null when there is no offer. */
    var mapOffer by mutableStateOf<Destination?>(null)

    /** The whole map offered while a map along the route is not worth cutting; null when there is no such offer. */
    var wholeMapOffer by mutableStateOf<SourceEntry?>(null)

    /** The other end of the trip a [mapOffer] was made for, when one map must cover both; null for a place offer alone. */
    var offerOther: Pair<Double, Double>? = null

    /** The rectangle the trip needs on a map (minLat, minLon, maxLat, maxLon): the route if there is one, else the two ends; null with no destination. */
    fun tripBox(): DoubleArray? {
        val p = plan
        if (p != null && p.lat.isNotEmpty()) return doubleArrayOf(p.lat.min(), p.lon.min(), p.lat.max(), p.lon.max())
        val to = destination ?: return null
        val from = NavRuntime.estimate() ?: return doubleArrayOf(to.lat, to.lon, to.lat, to.lon)
        return doubleArrayOf(min(from.first, to.lat), min(from.second, to.lon), max(from.first, to.lat), max(from.second, to.lon))
    }

    /** False for a map cut along a trip when it was made for other places than this trip's two ends. */
    fun fitsTrip(m: MapEntry): Boolean {
        val to = destination ?: return true
        val p = plan?.takeIf { it.lat.isNotEmpty() }
        val from = if (p != null) Pair(p.lat.first(), p.lon.first()) else NavRuntime.estimate() ?: return true
        val end = if (p != null) Pair(p.lat.last(), p.lon.last()) else Pair(to.lat, to.lon)
        return MapStore.fitsTrip(m.name, from.first, from.second, end.first, end.second)
    }

    /** The plan a map along the route was last started for, so one is not started again for the same plan. */
    private var routeMapFor: RoutePlan? = null

    /** A trip this long (straight line) is put to the person with the whole map as an alternative to a map along the route. */
    private const val LONG_TRIP_M = 300_000.0

    /**
     * Opens an installed map that covers the whole trip when the open map does not, so the journey is never shown on a blank map.
     * When none does, a bus or train journey (planned without a map) gets a map cut along its route from the online map.
     */
    fun ensureDisplayMap() {
        scope.launch {
            val box = tripBox() ?: return@launch
            fun holds(b: DoubleArray?) = b != null && box[0] >= b[0] && box[2] <= b[2] && box[1] >= b[1] && box[3] <= b[3]
            val open = MapStore.maps.firstOrNull { it.name == MapStore.defaultName }
            if (open != null && holds(RoadSource.bounds(open.file))) return@launch
            val m = MapStore.maps.firstOrNull { holds(RoadSource.bounds(it.file)) && fitsTrip(it) }
            if (m != null) { MapStore.setDefault(m); return@launch }
            val p = plan ?: return@launch
            val to = destination ?: return@launch
            if (NavRuntime.selectedMode != Mode.BUS && NavRuntime.selectedMode != Mode.TRAIN) return@launch
            if (routeMapFor === p || p.lat.size < 2) return@launch
            routeMapFor = p
            autoRouteMap(p.lat.first(), p.lon.first(), to, p.lat, p.lon)
        }
    }

    /**
     * Starts a map along a route (or the line between two places) from the first online map source, unless one is already coming.
     * False when there is no source to cut it from.
     */
    fun autoRouteMap(fromLat: Double, fromLon: Double, to: Destination, lat: DoubleArray? = null, lon: DoubleArray? = null): Boolean {
        if (MapStore.cut != null || MapStore.download != null) return true
        val source = MapStore.sources.firstOrNull { it.kind == "map" } ?: return false
        startRouteMap(source.url, lat ?: doubleArrayOf(fromLat, to.lat), lon ?: doubleArrayOf(fromLon, to.lon), to.name)
        return true
    }

    /**
     * Cuts a map that follows the route (named "Start to Destination") from the online map at [sourceUrl]; the trip carries on when it arrives.
     * Given only the two ends, the way between them is found first on the main roads of the online map, so the map covers the road route and not the straight line.
     */
    fun startRouteMap(sourceUrl: String, lat: DoubleArray, lon: DoubleArray, toName: String) {
        if (lat.size < 2) return
        scope.launch {
            val start = MapStore.maps.firstNotNullOfOrNull { m ->
                RoadSource.bounds(m.file)?.takeIf { inside(it, lat.first(), lon.first()) }?.let { PlaceIndex.townNear(m.file, lat.first(), lon.first(), 8000.0) }
            } ?: "Start"
            fun safe(s: String) = s.replace(Regex("[^\\p{L}\\p{N} -]"), "").trim()
            val end = safe(toName.substringAfterLast(',')).ifEmpty { "Destination" }
            val label = safe(start).ifEmpty { "Start" } + " to " + end
            var line = Pair(lat, lon)
            var guided = lat.size > 2
            val toLat = lat.last(); val toLon = lon.last()
            // The whole map is only ever offered, never required: declining it carries on with a map along the route.
            val whole = MapStore.sources.firstOrNull { it.url == sourceUrl && it.kind == "map" && it.sizeMb > 0 && MapStore.maps.none { m -> m.name == it.fileName } }
            val wholeBytes = (whole?.sizeMb ?: 0) * 1_048_576L
            var carryOn = false
            fun offerWhole() {
                val src = whole ?: return
                wholeChoice = 0
                wholeMapOffer = src
                if (note.startsWith("Finding the way and getting a map")) note = ""
                if (mapOffer == null) { mapOffer = Destination(toName, toLat, toLon); offerOther = Pair(lat.first(), lon.first()) }
            }
            if (whole != null && Router.dist(lat.first(), lon.first(), toLat, toLon) > LONG_TRIP_M) {
                offerWhole()
                if (!withContext(Dispatchers.IO) { awaitWholeChoice() }) return@launch
                carryOn = true
            }
            if (!guided) {
                MapStore.beginGuide(label)
                try {
                    val found = guideLine(sourceUrl, Pair(lat.first(), lon.first()), Pair(lat.last(), lon.last()), label, if (whole != null) maxOf(wholeBytes / 10, MapStore.GUIDE_MIN_MAX_BYTES) else null)
                    if (found != null) { line = found; guided = true }
                } finally { MapStore.endGuide() }
                if (MapStore.guideCancelled()) { MapStore.message = "Cancelled."; return@launch }
            }
            val straight = Router.dist(line.first.first(), line.second.first(), line.first.last(), line.second.last())
            // Without a road route to follow the strip is wide, since the road way round water and hills can lie far from the straight line.
            val half = if (guided) (0.1 * straight).coerceIn(15_000.0, 40_000.0) else (0.25 * straight).coerceIn(25_000.0, 60_000.0)
            val corridor = Corridor.along(line.first, line.second, half)
            // A map along the way that would be half the size of the whole map or more is also put to the person, who can still carry on.
            val check: (Long) -> Boolean = { bytes ->
                if (carryOn || bytes * 2 < wholeBytes) true
                else { offerWhole(); awaitWholeChoice() }
            }
            val accept = if (whole == null) null else check
            val ends = doubleArrayOf(line.first.first(), line.second.first(), toLat, toLon)
            MapStore.message = MapStore.startCutOnline(sourceUrl, corridor.area(), label, NavRuntime.mapsWifiOnly, true, corridor, ends, accept) ?: ""
        }
    }

    /** The person cancelled the map being prepared or downloaded for the trip: the trip is dropped with its card, not left waiting behind an offer. */
    fun mapWorkCancelled() {
        if (awaitingTo == null && !note.startsWith("Finding the way and getting a map")) return
        wholeMapOffer = null; mapOffer = null; offerOther = null; awaitingTo = null; busy = false; deciding = false; note = ""
    }

    /** What was chosen on the whole-map offer: 0 not yet, 1 download it, 2 carry on with a map along the route. */
    @Volatile private var wholeChoice = 0

    fun chooseWholeMap(download: Boolean) {
        wholeChoice = if (download) 1 else 2
        wholeMapOffer = null
    }

    /** Waits for the whole-map choice; true to carry on with a map along the route, false when the whole map was chosen or the trip was dropped. Call off the main thread. */
    private fun awaitWholeChoice(): Boolean {
        while (true) {
            val c = wholeChoice
            if (c != 0) return c == 2
            if (wholeMapOffer == null || MapStore.guideCancelled()) return false
            Thread.sleep(50)
        }
    }

    /**
     * The way from [from] to [to] on the main roads of the online map at [url]: first on a cut of its main-road zoom range along the trip, then
     * on its small overview. The line starts and ends at the two places. Null when neither gives a way, or for a mode planned without roads.
     */
    private fun guideLine(url: String, from: Pair<Double, Double>, to: Pair<Double, Double>, label: String, maxBytes: Long? = null): Pair<DoubleArray, DoubleArray>? {
        val mode = NavRuntime.selectedMode
        if (mode == Mode.BUS || mode == Mode.TRAIN) return null
        val dest = Destination("", to.first, to.second)
        val cancelled = { MapStore.guideCancelled() }
        val s = min(from.first, to.first); val n = max(from.first, to.first)
        val w = min(from.second, to.second); val e = max(from.second, to.second)
        val marginM = max(20_000.0, GUIDE_MARGIN * Router.dist(s, w, n, e))
        val dLon = marginM / (111_320.0 * cos(Math.toRadians((s + n) / 2)))
        val area = tinkersnook.wisian.Area(s - marginM / 111_320.0, w - dLon, n + marginM / 111_320.0, e + dLon)
        fun lineOn(g: MapStore.GuideMap): Pair<DoubleArray, DoubleArray>? {
            val c = corridorFor(g.file, from, dest, mode, cancelled, StringBuilder(), GuideTune(multi = false), listOf(g.zoom)) ?: return null
            return Pair(doubleArrayOf(from.first) + c.lat + doubleArrayOf(to.first), doubleArrayOf(from.second) + c.lon + doubleArrayOf(to.second))
        }
        val wifi = NavRuntime.mapsWifiOnly
        val cut = MapStore.guideCut(url, area, wifi, label, maxBytes)
        if (cut != null) {
            try { lineOn(cut)?.let { return it } } finally { cut.file.delete() }
        }
        if (cancelled()) return null
        return MapStore.overviewGuide(url, wifi)?.let { lineOn(it) }
    }

    /** The destination of a trip that failed for lack of a map covering it; the trip is tried again when a map is added. */
    var awaitingTo: Destination? = null
        private set

    /** Called when the set of maps changes: carries on with a trip that was waiting for a map covering both ends. */
    fun mapsChanged() {
        val to = awaitingTo ?: return
        val from = NavRuntime.estimate() ?: return
        scope.launch {
            fun holds(m: MapEntry) = RoadSource.bounds(m.file)?.let { inside(it, from.first, from.second) && inside(it, to.lat, to.lon) } == true
            val m = MapStore.maps.firstOrNull { holds(it) && MapStore.fitsTrip(it.name, from.first, from.second, to.lat, to.lon) } ?: MapStore.maps.firstOrNull { holds(it) } ?: return@launch
            awaitingTo = null
            chooseMap(m)
            MapStore.setDefault(m)
            go(to)
        }
    }

    /** An installed map that covers both ends of a trip the Directions map does not; offered as one tap. */
    var swapOffer by mutableStateOf<MapEntry?>(null)
    private var swapTo: Destination? = null

    fun acceptSwap() {
        val m = swapOffer ?: return
        val to = swapTo
        swapOffer = null; note = ""
        chooseMap(m)
        if (to != null) go(to)
    }

    private var firstFixHandled = false

    /** On the first position of a run, opens the installed map that covers it when the open one does not, so the map starts where the person is. */
    fun openMapAtFirstFix() {
        if (firstFixHandled) return
        firstFixHandled = true
        openMapForPosition()
    }

    /** Opens an installed map that covers the person's position when the open one does not; for the target button, which takes the view to where they are. */
    fun openMapForPosition(at: Pair<Double, Double>? = null) {
        if ((destination != null && !choosing && (plan != null || busy || waiting)) || choosing) return   // directions are on screen, or a place is being chosen
        val here = at ?: NavRuntime.estimate() ?: return
        scope.launch {
            val open = MapStore.maps.firstOrNull { it.name == MapStore.defaultName }
            if (open != null && RoadSource.bounds(open.file)?.let { inside(it, here.first, here.second) } == true) return@launch
            // A map cut along a trip is never offered for a position: it is only for that trip.
            val m = MapStore.maps.filter { c -> !MapStore.isRouteMap(c.name) && RoadSource.bounds(c.file)?.let { inside(it, here.first, here.second) } == true }.minByOrNull { it.file.length() } ?: return@launch
            if (m.name == open?.name) return@launch
            MapStore.setDefault(m)
            NavRuntime.panE = 0.0; NavRuntime.panN = 0.0
        }
    }

    private fun offerMapAt(dest: Destination) {
        scope.launch {
            val covered = MapStore.maps.any { m -> RoadSource.bounds(m.file)?.let { inside(it, dest.lat, dest.lon) } == true }
            if (!covered) mapOffer = dest
        }
    }

    /** Called with each new estimate: follows the route, spots arrival and leaving the route. */
    fun onPosition(lat: Double, lon: Double) {
        if (waiting) { destination?.let { go(it) }; return }
        if (restartFromNewStart(lat, lon)) return
        val p = plan ?: return
        val dest = destination ?: return
        if (busy && note.startsWith("Finding")) return
        // A route planned from a start station far from here is not followed: the position is not on it, so it is not rerouted either.
        val chosen = startStation
        if (chosen != null && !startAboard && NavRuntime.selectedMode == Mode.TRAIN && Router.dist(lat, lon, chosen.lat, chosen.lon) > STATION_REACH_M) {
            alongM = 0.0; leftM = p.distanceM; offSince = 0L
            return
        }
        val fix = Router.locate(p, lat, lon)
        alongM = fix.alongM
        leftM = max(0.0, p.distanceM - fix.alongM)
        val direct = Router.dist(lat, lon, dest.lat, dest.lon)
        if (direct < ARRIVED_M || leftM < ARRIVED_M) {
            note = if (retracing) "You are back at the start." else "You have arrived at " + dest.name + "."
            VoiceGuide.arrived(NavRuntime.selectedMode, if (retracing) "the start" else dest.name)
            retracing = false
            plan = null; destination = null
            clearDisruptions()
            offerMapAt(dest)
            return
        }
        VoiceGuide.onRoute(NavRuntime.selectedMode, p, fix.alongM, NavRuntime.imperial)
        val tolerance = max(40.0, min(150.0, (NavRuntime.ui?.errM ?: 0) * 1.5))
        if (retracing) return      // a recorded track is followed as it is; there is no road network to find another way over
        // A position still within the uncertainty of the one the route was worked out from would give the same route again.
        val origin = routeFrom
        val unsure = origin != null && Router.dist(lat, lon, origin.first, origin.second) <= max(routeErrM, tolerance)
        if (fix.offM > tolerance && !unsure) {
            val now = System.currentTimeMillis()
            if (offSince == 0L) offSince = now
            else if (now - offSince >= OFF_ROUTE_S && !busy) { VoiceGuide.rerouting(NavRuntime.selectedMode); go(dest, rerouting = true) }
        } else {
            offSince = 0L
        }
    }

    /**
     * A search, or a map fetched for it, that began from an earlier start is begun again when the position has since been set where the person could not have travelled to,
     * or fixed much more closely; otherwise it carries on from a start that was wrong.
     */
    private fun restartFromNewStart(lat: Double, lon: Double): Boolean {
        val mode = NavRuntime.selectedMode
        if (mode == Mode.TRAIN || mode == Mode.BUS || startStation != null || retracing || choosing || plan != null) return false
        val dest = destination ?: awaitingTo ?: return false
        if (!busy && awaitingTo == null) return false
        val origin = routeFrom ?: return false
        val moved = Router.dist(lat, lon, origin.first, origin.second)
        val errM = (NavRuntime.ui?.errM ?: 0).toDouble()
        val reachM = (System.currentTimeMillis() - routeAtMs) / 1000.0 * (if (mode.gaitBased) 3.0 else 40.0)
        val jumped = moved > reachM + routeErrM + RESTART_JUMP_M
        val sharper = errM * 2 <= routeErrM && moved > max(errM, RESTART_JUMP_M)
        if (!jumped && !sharper) return false
        if (awaitingTo != null && MapStore.cut != null) MapStore.cancelCut()
        go(dest)
        return true
    }

    /** The route on screen as saved to Routes: which route it is, and the file it went to. */
    var savedRouteKey by mutableStateOf("")
    private var savedRouteFile: File? = null

    private fun routeKey(p: RoutePlan, d: Destination, mode: Mode) = "%.5f,%.5f,%s,%d".format(Locale.US, d.lat, d.lon, mode.name, p.distanceM.roundToInt())

    /** True when the route on screen has been saved to Routes. */
    fun routeSaved(): Boolean {
        val p = plan ?: return false
        val d = destination ?: return false
        return savedRouteKey == routeKey(p, d, NavRuntime.selectedMode) && savedRouteFile?.exists() == true
    }

    /** The name a route is saved under: "Bike to Skegness, Seacroft". */
    private fun routeTitle(d: Destination, mode: Mode): String =
        when (mode) { Mode.FOOT -> "Walk"; Mode.BIKE -> "Bike"; Mode.CAR -> "Car"; Mode.HORSE -> "Ride"; Mode.BUS -> "Bus"; Mode.TRAIN -> "Train" } + " to " + d.name

    /**
     * The points of the route on screen. A route that starts at the person's own position leaves out its first stretch,
     * so a saved route never shows where they were when they asked for it.
     */
    private fun routePointsForSaving(p: RoutePlan, mode: Mode): List<Pair<Double, Double>> {
        val all = List(p.size) { Pair(p.lat[it], p.lon[it]) }
        val fromHere = startStation == null && mode != Mode.BUS && mode != Mode.TRAIN
        if (!fromHere || p.distanceM < 3 * ROUTE_START_TRIM_M) return all
        var along = 0.0
        for (i in 1 until all.size) {
            along += Router.dist(all[i - 1].first, all[i - 1].second, all[i].first, all[i].second)
            if (along >= ROUTE_START_TRIM_M) return all.subList(i, all.size)
        }
        return all
    }

    /** Saves the route on screen to Routes, or takes it out again when it has been saved; [save] and [remove] are the Routes screen's own file actions. */
    fun toggleRouteSaved(save: (String, List<Pair<Double, Double>>) -> File?, remove: (File) -> Unit) {
        val p = plan ?: return
        val d = destination ?: return
        val mode = NavRuntime.selectedMode
        if (routeSaved()) {
            savedRouteFile?.let { remove(it) }
            savedRouteKey = ""; savedRouteFile = null
            return
        }
        val file = save(routeTitle(d, mode), routePointsForSaving(p, mode)) ?: return
        savedRouteFile = file
        savedRouteKey = routeKey(p, d, mode)
    }

    /** Saves the destination of the current route under [name]. */
    fun saveCurrent(name: String) {
        val d = destination ?: return
        saved.removeAll { abs(it.lat - d.lat) < 1e-5 && abs(it.lon - d.lon) < 1e-5 }
        val kept = Destination(name.trim().ifEmpty { d.name }, d.lat, d.lon)
        saved.add(0, kept)
        destination = kept   // the card shows the saved name
    }

    /** Gives a saved destination a new name (the one being followed too); an empty name keeps the old one. */
    fun rename(d: Destination, name: String) {
        val n = name.trim()
        if (n.isEmpty()) return
        val i = saved.indexOf(d)
        if (i < 0) return
        val renamed = Destination(n, d.lat, d.lon)
        saved[i] = renamed
        if (destination === d) destination = renamed
    }

    fun isSaved(d: Destination?): Boolean = d != null && saved.any { abs(it.lat - d.lat) < 1e-5 && abs(it.lon - d.lon) < 1e-5 }

    /** Name of the road nearest ([lat], [lon]) within 100 m, from the name index, or null. */
    fun roadNear(lat: Double, lon: Double): PlaceEntry? {
        val list = entries ?: return null
        val cl = cos(Math.toRadians(lat))
        var best: PlaceEntry? = null
        var bestD = 100.0
        for (e in list) {
            if (!e.isRoad) continue
            val d = hypot((e.lat - lat) * 111_320.0, (e.lon - lon) * 111_320.0 * cl)
            if (d < bestD) { bestD = d; best = e }
        }
        return best
    }

    /** A map file's name as a person would say it: "england_south-east.map" becomes "England south east". */
    fun mapTitle(file: File): String =
        file.nameWithoutExtension.replace('_', ' ').replace('-', ' ').trim().replaceFirstChar { it.uppercase() }

    fun savedToJson(): String {
        val a = JSONArray()
        for (d in saved) a.put(JSONObject().put("name", d.name).put("lat", d.lat).put("lon", d.lon))
        return a.toString()
    }

    fun loadSaved(json: String?) {
        if (json.isNullOrEmpty()) return
        runCatching {
            val a = JSONArray(json)
            val list = ArrayList<Destination>()
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                list.add(Destination(o.getString("name"), o.getDouble("lat"), o.getDouble("lon")))
            }
            saved.clear(); saved.addAll(list)
        }
    }
}
