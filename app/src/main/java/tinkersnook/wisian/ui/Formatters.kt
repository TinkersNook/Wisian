package tinkersnook.wisian.ui

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

val SPEED_UNIT_NAMES = listOf("mph", "km/h", "m/s")

private const val FEET_PER_METRE = 3.28084
private const val METRES_PER_MILE = 1609.344

fun speedText(metresPerSecond: Double, unit: Int): String = when (unit) {
    0 -> String.format(Locale.US, "%.1f mph", metresPerSecond * 2.23694)
    1 -> String.format(Locale.US, "%.1f km/h", metresPerSecond * 3.6)
    else -> String.format(Locale.US, "%.1f m/s", metresPerSecond)
}

/** A distance for display. [imperial] uses feet below 1000 ft and miles above. */
fun distanceText(metres: Double, imperial: Boolean): String =
    if (imperial) {
        val feet = metres * FEET_PER_METRE
        if (feet < 1000.0) String.format(Locale.US, "%.0f ft", feet)
        else String.format(Locale.US, "%.2f mi", metres / METRES_PER_MILE)
    } else {
        if (metres < 1000.0) String.format(Locale.US, "%.0f m", metres)
        else String.format(Locale.US, "%.2f km", metres / 1000.0)
    }

/**
 * A distance split for a narrow place: the number, and the unit to show under it. Whole feet or metres below 1000, then
 * miles or kilometres to one decimal above 1 (so at most "999.9") and two below 1.
 */
fun distanceParts(metres: Double, imperial: Boolean): Pair<String, String> {
    val big = if (imperial) metres / METRES_PER_MILE else metres / 1000.0
    val small = if (imperial) metres * FEET_PER_METRE else metres
    val smallLimit = 1000.0
    return when {
        small < smallLimit -> Pair(String.format(Locale.US, "%.0f", small), if (imperial) "ft" else "m")
        big > 1.0 -> Pair(String.format(Locale.US, "%.1f", big.coerceAtMost(999.9)), if (imperial) "mi" else "km")
        else -> Pair(String.format(Locale.US, "%.2f", big), if (imperial) "mi" else "km")
    }
}

/** Whole feet or metres, for limits and sliders. */
fun limitText(metres: Double, imperial: Boolean): String =
    if (imperial) String.format(Locale.US, "%.0f ft", metres * FEET_PER_METRE)
    else String.format(Locale.US, "%.0f m", metres)

fun lengthUnitName(imperial: Boolean) = if (imperial) "ft" else "m"

/** A typed length in feet or metres, returned in metres; null if it is not a number. */
fun parseLength(text: String, imperial: Boolean): Double? {
    val v = text.trim().replace(',', '.').toDoubleOrNull() ?: return null
    return if (imperial) v / FEET_PER_METRE else v
}

/** A length in feet or metres as plain editable text. */
fun editableLength(metres: Double, imperial: Boolean, digits: Int = 0): String =
    String.format(Locale.US, "%.${digits}f", if (imperial) metres * FEET_PER_METRE else metres)

fun sizeText(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
    bytes < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    else -> String.format(Locale.US, "%.1f GB", bytes / (1024.0 * 1024.0 * 1024.0))
}

fun dateText(millis: Long): String =
    SimpleDateFormat("d MMM HH:mm", Locale.getDefault()).format(Date(millis))

/** What the screens ask the activity to do. */
interface AppActions {
    fun logFiles(): List<File>
    fun shareLog(file: File)
    fun exportGpx(file: File)
    fun shareText(title: String, text: String)
    fun exportTrack(file: File, format: String)   // "kml" or "geojson"
    fun deleteLog(file: File): Boolean
    fun importLog()
    fun importMap()
    fun openUrl(url: String)
    fun routeFiles(): List<File>
    fun saveRoute(name: String, points: List<Pair<Double, Double>>): File?
    fun shareRoute(file: File)
    fun deleteRoute(file: File): Boolean
    fun renameRoute(file: File, name: String): Boolean
    fun importRoute()
    fun importMarkers()
    fun exportRoutes(files: List<File>)
    fun exportMarkers(markers: List<tinkersnook.wisian.Marker>)
    fun saveSettings()
    fun exportSettings()
    fun shareSettings()
    fun importSettings()
    fun restoreDefaults(clearLearned: Boolean)
    fun openBatterySettings()
    fun openAppSettings()
    fun resetLearnedSteps()
    fun resetMountOffset()
    fun requestLocation()
}
