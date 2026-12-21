package tinkersnook.wisian

import tinkersnook.wisian.engine.Mode
import tinkersnook.wisian.engine.SensorKind
import org.json.JSONArray
import org.json.JSONObject

/** Settings as a JSON file, for backup or moving to another phone. Learned data and logs are not included. */
object SettingsFile {
    private const val FORMAT = 1

    fun toJson(dark: Boolean): String {
        val o = JSONObject()
        o.put("format", FORMAT)
        o.put("mode", NavRuntime.selectedMode.name)
        o.put("stepLengthM", NavRuntime.stepLengthM)
        o.put("speedUnit", NavRuntime.speedUnit)
        o.put("coordGrid", NavRuntime.coordGrid)
        o.put("palette", NavRuntime.palette)
        o.put("customColors", JSONArray(NavRuntime.customColors))
        o.put("touchDp", NavRuntime.touchDp)
        o.put("keepScreenOn", NavRuntime.keepScreenOn)
        o.put("keepDirections", NavRuntime.keepDirections)
        o.put("logKeepDays", NavRuntime.logKeepDays)
        o.put("pauseInBackground", NavRuntime.pauseInBackground)
        o.put("dark", dark)
        o.put("mapStyle", NavRuntime.mapStyle)
        o.put("mapsWifiOnly", NavRuntime.mapsWifiOnly)
        o.put("mapAutoUpdate", NavRuntime.mapAutoUpdate)
        o.put("hillshade", NavRuntime.hillshade)
        o.put("contours", NavRuntime.contours)
        o.put("showRoutes", NavRuntime.showRoutes)
        o.put("showMarkers", NavRuntime.showMarkers)
        o.put("tilt3d", NavRuntime.tilt3d)
        o.put("headingUp", NavRuntime.headingUp)
        o.put("markers", JSONArray(Markers.toJson()))
        o.put("footMode", NavRuntime.footMode)
        o.put("cycleMode", NavRuntime.cycleMode)
        o.put("bridleMode", NavRuntime.bridleMode)
        o.put("horsePaths", NavRuntime.horsePaths)
        o.put("railMode", NavRuntime.railMode)
        o.put("railColour", NavRuntime.railColour)
        o.put("busMode", NavRuntime.busMode)
        o.put("busColour", NavRuntime.busColour)
        o.put("railWidth", NavRuntime.railWidth)
        o.put("tubeMode", NavRuntime.tubeMode)
        o.put("fuelMode", NavRuntime.fuelMode)
        o.put("fuelColour", NavRuntime.fuelColour)
        o.put("tubeColour", NavRuntime.tubeColour)
        o.put("tubeWidth", NavRuntime.tubeWidth)
        o.put("bridleColour", NavRuntime.bridleColour)
        o.put("bridleWidth", NavRuntime.bridleWidth)
        o.put("footPaths", NavRuntime.footPaths)
        o.put("routeEffort", NavRuntime.routeEffort)
        o.put("bikePaths", NavRuntime.bikePaths)
        o.put("voiceMask", NavRuntime.voiceMask)
        o.put("voiceName", NavRuntime.voiceName)
        o.put("voiceSpeed", NavRuntime.voiceSpeed)
        o.put("voicePitch", NavRuntime.voicePitch)
        o.put("ncnMode", NavRuntime.ncnMode)
        o.put("ncnColour", NavRuntime.ncnColour)
        o.put("ncnWidth", NavRuntime.ncnWidth)
        o.put("footColour", NavRuntime.footColour)
        o.put("cycleColour", NavRuntime.cycleColour)
        o.put("routeColour", NavRuntime.routeColour)
        o.put("contourColour", NavRuntime.contourColour)
        o.put("hillshadeColour", NavRuntime.hillshadeColour)
        o.put("footWidth", NavRuntime.footWidth)
        o.put("cycleWidth", NavRuntime.cycleWidth)
        o.put("routeWidth", NavRuntime.routeWidth)
        o.put("contourWidth", NavRuntime.contourWidth)
        o.put("destinations", JSONArray(Directions.savedToJson()))
        val limits = JSONObject()
        for (m in Mode.entries) {
            limits.put(
                m.name,
                JSONObject().put("limitM", NavRuntime.thresholdFor(m))
                    .put("minM", NavRuntime.limitMin[m]).put("maxM", NavRuntime.limitMax[m]),
            )
        }
        o.put("limits", limits)
        val use = JSONObject()
        for (k in SensorKind.entries) use.put(k.name, NavRuntime.useSensor[k] ?: true)
        o.put("useSensor", use)
        return o.toString(2)
    }

    /** Applies a settings file. Returns the dark-mode choice if present, or throws if the file is not a settings file. */
    fun apply(text: String): Boolean? {
        val o = JSONObject(text)
        require(o.has("format") && o.has("mode")) { "Not a Wisian settings file" }
        runCatching { Mode.valueOf(o.getString("mode")) }.getOrNull()?.let { NavRuntime.setMode(it) }
        o.optDouble("stepLengthM", Double.NaN).takeIf { !it.isNaN() && it in 0.3..1.2 }?.let { NavRuntime.setStepLength(it) }
        NavRuntime.speedUnit = o.optInt("speedUnit", NavRuntime.speedUnit).coerceIn(0, 2)
        NavRuntime.coordGrid = o.optBoolean("coordGrid", NavRuntime.coordGrid)
        NavRuntime.palette = o.optInt("palette", NavRuntime.palette).coerceIn(0, 5)
        o.optJSONArray("customColors")?.let { a ->
            if (a.length() == 4 || a.length() == 7) NavRuntime.customColors = tinkersnook.wisian.ui.Palettes.fullCustom(List(a.length()) { a.getInt(it) })
        }
        NavRuntime.touchDp = o.optInt("touchDp", NavRuntime.touchDp).takeIf { it in listOf(48, 64, 80) } ?: 48
        NavRuntime.keepScreenOn = o.optBoolean("keepScreenOn", NavRuntime.keepScreenOn)
        NavRuntime.keepDirections = o.optBoolean("keepDirections", NavRuntime.keepDirections)
        NavRuntime.logKeepDays = o.optInt("logKeepDays", NavRuntime.logKeepDays).takeIf { it in listOf(0, 30, 90, 365) } ?: 0
        NavRuntime.pauseInBackground = o.optBoolean("pauseInBackground", NavRuntime.pauseInBackground)
        NavRuntime.mapStyle = o.optInt("mapStyle", NavRuntime.mapStyle).coerceIn(0, 2)
        NavRuntime.mapsWifiOnly = o.optBoolean("mapsWifiOnly", NavRuntime.mapsWifiOnly)
        NavRuntime.mapAutoUpdate = o.optBoolean("mapAutoUpdate", NavRuntime.mapAutoUpdate)
        NavRuntime.hillshade = o.optBoolean("hillshade", NavRuntime.hillshade)
        NavRuntime.contours = o.optBoolean("contours", NavRuntime.contours)
        NavRuntime.showRoutes = o.optBoolean("showRoutes", NavRuntime.showRoutes)
        NavRuntime.showMarkers = o.optBoolean("showMarkers", NavRuntime.showMarkers)
        NavRuntime.tilt3d = o.optBoolean("tilt3d", false)
        NavRuntime.headingUp = o.optBoolean("headingUp", false)
        o.optJSONArray("markers")?.let { Markers.fromJson(it.toString(), replace = false) }
        NavRuntime.footMode = o.optInt("footMode", NavRuntime.footMode).coerceIn(0, 2)
        NavRuntime.cycleMode = o.optInt("cycleMode", NavRuntime.cycleMode).coerceIn(0, 2)
        NavRuntime.bridleMode = o.optInt("bridleMode", NavRuntime.bridleMode).coerceIn(0, 2)
        NavRuntime.horsePaths = o.optBoolean("horsePaths", true)
        NavRuntime.railMode = o.optInt("railMode", 1).coerceIn(0, 2)
        NavRuntime.railColour = o.optInt("railColour", NavRuntime.railColour)
        NavRuntime.busMode = o.optInt("busMode", 1).coerceIn(0, 2)
        NavRuntime.busColour = o.optInt("busColour", NavRuntime.busColour)
        NavRuntime.railWidth = o.optInt("railWidth", 1).coerceIn(0, 2)
        NavRuntime.tubeMode = o.optInt("tubeMode", 1).coerceIn(0, 2)
        NavRuntime.fuelMode = o.optInt("fuelMode", 2).coerceIn(0, 2)
        NavRuntime.fuelColour = o.optInt("fuelColour", NavRuntime.fuelColour)
        NavRuntime.tubeColour = o.optInt("tubeColour", NavRuntime.tubeColour)
        NavRuntime.tubeWidth = o.optInt("tubeWidth", 1).coerceIn(0, 2)
        NavRuntime.bridleColour = o.optInt("bridleColour", NavRuntime.bridleColour)
        NavRuntime.bridleWidth = o.optInt("bridleWidth", 1).coerceIn(0, 2)
        NavRuntime.footPaths = o.optBoolean("footPaths", true)
        NavRuntime.routeEffort = o.optInt("routeEffort", 1).coerceIn(0, 2)
        NavRuntime.bikePaths = o.optBoolean("bikePaths", true)
        NavRuntime.voiceMask = o.optInt("voiceMask", NavRuntime.voiceMask)
        NavRuntime.voiceName = o.optString("voiceName", "")
        NavRuntime.voiceSpeed = o.optInt("voiceSpeed", 1).coerceIn(0, 2)
        NavRuntime.voicePitch = o.optInt("voicePitch", 1).coerceIn(0, 2)
        NavRuntime.ncnMode = o.optInt("ncnMode", 1).coerceIn(0, 2)
        NavRuntime.ncnMode = NavRuntime.cycleMode
        NavRuntime.ncnColour = o.optInt("ncnColour", NavRuntime.ncnColour)
        NavRuntime.ncnWidth = o.optInt("ncnWidth", 1).coerceIn(0, 2)
        NavRuntime.footColour = o.optInt("footColour", NavRuntime.footColour)
        NavRuntime.cycleColour = o.optInt("cycleColour", NavRuntime.cycleColour)
        NavRuntime.routeColour = o.optInt("routeColour", NavRuntime.routeColour)
        NavRuntime.contourColour = o.optInt("contourColour", 0)
        NavRuntime.hillshadeColour = o.optInt("hillshadeColour", 0)
        NavRuntime.footWidth = o.optInt("footWidth", 1).coerceIn(0, 2)
        NavRuntime.cycleWidth = o.optInt("cycleWidth", 1).coerceIn(0, 2)
        NavRuntime.routeWidth = o.optInt("routeWidth", 1).coerceIn(0, 2)
        NavRuntime.contourWidth = o.optInt("contourWidth", 1).coerceIn(0, 2)
        o.optJSONArray("destinations")?.let { Directions.loadSaved(it.toString()) }
        o.optJSONObject("limits")?.let { limits ->
            for (m in Mode.entries) {
                val l = limits.optJSONObject(m.name) ?: continue
                val min = l.optDouble("minM", Double.NaN)
                val max = l.optDouble("maxM", Double.NaN)
                if (!min.isNaN() && !max.isNaN() && min >= 1.0 && max > min) NavRuntime.setLimitRange(m, min, max)
                val v = l.optDouble("limitM", Double.NaN)
                if (!v.isNaN()) {
                    NavRuntime.thresholds[m] = v.coerceIn(NavRuntime.limitMin[m] ?: v, NavRuntime.limitMax[m] ?: v)
                }
            }
            NavService.instance?.setRecalThreshold(NavRuntime.recalThresholdM)
        }
        o.optJSONObject("useSensor")?.let { u ->
            for (k in SensorKind.entries) if (u.has(k.name)) {
                val on = u.getBoolean(k.name)
                NavService.instance?.setUseSensor(k, on) ?: run { NavRuntime.useSensor[k] = on }
            }
        }
        return if (o.has("dark")) o.getBoolean("dark") else null
    }
}
