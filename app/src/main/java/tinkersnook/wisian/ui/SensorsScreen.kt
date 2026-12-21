package tinkersnook.wisian.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.telephony.CellInfo
import android.telephony.CellInfoGsm
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.CellInfoTdscdma
import android.telephony.CellInfoWcdma
import android.telephony.TelephonyManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import kotlin.time.Duration.Companion.milliseconds
import tinkersnook.wisian.MastTable
import tinkersnook.wisian.SpeedStats
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import tinkersnook.wisian.NavRuntime
import tinkersnook.wisian.NavService
import tinkersnook.wisian.engine.SensorKind
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt

private fun fmt(v: Double, digits: Int = 2) = String.format(Locale.US, "%.${digits}f", v)

/** The phone's name for a sensor, from the summary text ("Barometer: not present"). */
private fun phoneSensor(label: String): String =
    NavRuntime.sensorsPresent.lines().firstOrNull { it.startsWith("$label:") }
        ?.substringAfter(": ") ?: "not present"

private val OFF_FOR_SECONDS = listOf(60, 180, 300, 600)

/** SENSORS tab: sensing status, then satellites, phone masts and the phone's own sensors, then the recalibrate limit. */
@Composable
fun SensorsScreen(actions: AppActions) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Title("Sensors")
        Panel("Sensing: " + if (NavRuntime.running) "Running" else "Not running") {
            Hint(
                (if (NavRuntime.pauseInBackground) "Starts with the app, pauses in the background." else "Starts with the app, keeps running in the background.") +
                    if (!NavRuntime.permissionGranted) " Precise location is not allowed yet." else "",
            )
            if (NavRuntime.sensorsSlowed) Hint("The phone is resting, so the turning, compass and pressure sensors are read more slowly to save battery. They speed up as soon as it moves.")
            if (!NavRuntime.locationOn) Hint("Phone location is switched off, so Android gives no satellite or phone mast information. Switch it on in the phone's settings.")
        }
        SensorPanel(actions, "Satellites", "Phone Location", SensorKind.GNSS) {
            OutageRow(NavRuntime.simRemainingS) { seconds ->
                NavRuntime.simRemainingS = seconds
                NavService.instance?.maskGnss(seconds)
            }
            Rule()
            if (NavRuntime.gnssPaused) {
                Value("-")
                Hint(if (!NavRuntime.locationOn) "Phone location is off, so there are no satellites to show." else "Paused while this source is off, to save battery. It starts again when switched on.")
            } else if (NavRuntime.running) {
                val used = NavRuntime.satsUsed
                val acc = NavRuntime.accuracyM
                val level = satelliteLevel(used, acc)
                Value(bars(level) + "  " + SATELLITE_WORDS[level])
                if (used > 0) Hint("$used satellites used" + (acc?.let { " · within " + fmt(it, 0) + " m" } ?: ""))
                if (NavRuntime.constellations.isNotEmpty()) Hint(NavRuntime.constellations.trim().replace(Regex("\\s{2,}"), " · "))
            } else {
                Value("-")
            }
        }
        MobilePanel(actions)
        SensorPanel(actions, "Compass", "Magnetometer", SensorKind.MAG) {
            NavRuntime.sensorTick
            val m = NavRuntime.liveMag
            if (NavRuntime.running && m != null) {
                Value(if (NavRuntime.compassNeedsCalibration) "Calibration: Needs Calibrating" else "Calibration: Good")
                Hint((if (NavRuntime.compassNeedsCalibration) "Move the phone in a figure of eight · " else "") + "${fmt(m[0], 1)} ${fmt(m[1], 1)} ${fmt(m[2], 1)} µT")
            } else {
                Value("-")
            }
            val mount = NavRuntime.mountOffsetDeg
            if (NavRuntime.running && mount != null) {
                Rule()
                Value("Mount: " + if (abs(mount) < 2) "straight" else "${abs(mount)}° " + if (mount > 0) "right" else "left")
                Hint("Worked out while satellites were good, so the compass still points the right way if they drop out.")
                OutlinedButton(onClick = { actions.resetMountOffset() }) { Text("Learn again") }
            }
        }
        SensorPanel(actions, "Speed", "Steps on foot, otherwise last satellite speed held", SensorKind.SPEED) {
            NavRuntime.sensorTick   // re-read every second so the figures stay current
            val mps = (NavRuntime.ui?.speedTenths ?: 0) / 10.0
            val mode = NavRuntime.selectedMode
            var confirmReset by remember { mutableStateOf(false) }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Value(speedText(mps, NavRuntime.speedUnit))
                Spacer(Modifier.weight(1f))
                Row(verticalAlignment = Alignment.CenterVertically) { ModeIcon(mode, 22.dp); Spacer(Modifier.padding(start = 6.dp)); Value(mode.name) }
            }
            Row(Modifier.fillMaxWidth()) {
                Caption("Average", Modifier.weight(1f))
                Value(SpeedStats.average(mode)?.let { speedText(it, NavRuntime.speedUnit) } ?: "-")
            }
            Row(Modifier.fillMaxWidth()) {
                Caption("Top speed", Modifier.weight(1f))
                Value(SpeedStats.top(mode)?.let { speedText(it, NavRuntime.speedUnit) } ?: "-")
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Hint("Kept for each travel mode", Modifier.weight(1f))
                OutlinedButton(onClick = { confirmReset = true }) { Text("Reset") }
            }
            if (confirmReset) {
                AlertDialog(
                    onDismissRequest = { confirmReset = false },
                    title = { Text("Reset ${mode.name} speeds?") },
                    text = { Text("Average and top speed for ${mode.name} start again. Other travel modes are not changed.") },
                    dismissButton = { TextButton(onClick = { SpeedStats.reset(mode); confirmReset = false }) { Text("Reset") } },
                    confirmButton = { TextButton(onClick = { confirmReset = false }) { Text("Cancel") } },
                )
            }
        }
        InertialPanel(actions)
        val baroPresent = phoneSensor("Barometer") != "not present"
        SensorPanel(actions, "Barometer", if (baroPresent) phoneSensor("Barometer") else "Not present on this phone", SensorKind.BARO, enabled = baroPresent) {
            NavRuntime.sensorTick
            val p = NavRuntime.livePressureHpa
            Value(if (!baroPresent) "NOT PRESENT" else if (NavRuntime.running && p != null) "${fmt(p)} hPa" else "-")
        }
    }
}

/** Movement and turning: the accelerometer and gyroscope, which the engine uses together, behind one switch. */
@Composable
private fun InertialPanel(actions: AppActions) {
    NavRuntime.sensorTick
    val a = NavRuntime.liveAccel
    val g = NavRuntime.liveGyro
    // A short run of acceleration sizes: steady means still.
    val sizes = remember { ArrayDeque<Double>() }
    if (NavRuntime.running && a != null) {
        sizes.addLast(sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2]))
        while (sizes.size > 6) sizes.removeFirst()
    }
    val spread = if (sizes.size < 3) 0.0 else {
        val mean = sizes.average()
        sqrt(sizes.sumOf { (it - mean) * (it - mean) } / sizes.size)
    }
    SensorPanel(actions, "Movement and Turning", "", SensorKind.IMU) {
        Rule()
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (NavRuntime.running && a != null) {
                    Value(if (spread > 0.2) "Moving" else "Still")
                    Caption("Accelerometer")
                    Hint("${fmt(a[0])} ${fmt(a[1])} ${fmt(a[2])}")
                } else {
                    Value("-")
                    Caption("Accelerometer")
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (NavRuntime.running && g != null) {
                    Value(if (sqrt(g[0] * g[0] + g[1] * g[1] + g[2] * g[2]) > 0.05) "Turning" else "Steady")
                    Caption("Gyroscope")
                    Hint("${fmt(g[0])} ${fmt(g[1])} ${fmt(g[2])}")
                } else {
                    Value("-")
                    Caption("Gyroscope")
                }
            }
        }
    }
}

/** Mobile network: the switches, then what the phone can hear of the masts around it. */
@Composable
private fun MobilePanel(actions: AppActions) {
    val context = LocalContext.current
    // Read only while this screen is open.
    // The tab stays alive while hidden, so the reads run only while it is on screen.
    val onScreen = NavRuntime.currentTab == 1
    val cells by produceState(CellSnapshot(), onScreen) {
        while (onScreen) {
            value = withContext(Dispatchers.IO) { readCells(context) }
            delay(3000.milliseconds)
        }
    }
    val rangeM by produceState<Double?>(null, onScreen) {
        while (onScreen) {
            value = withContext(Dispatchers.IO) { NavService.instance?.mastRangeM() }
            delay(5000.milliseconds)
        }
    }
    val known by produceState(0, onScreen) {
        while (onScreen) {
            value = MastTable.count(context)
            delay(5000.milliseconds)
        }
    }
    SensorPanel(actions, "Phone Masts", "Mobile Network", SensorKind.CELL) {
        OutageRow(NavRuntime.cellOffRemainingS) { seconds ->
            NavRuntime.cellOffRemainingS = seconds
            NavService.instance?.maskCell(seconds)
        }
        Rule()
        if (NavRuntime.cellPaused) Hint("Network position is paused while this source is off, to save battery. The signal shown below is still read.")
        if (!NavRuntime.locationOn) Hint("Phone location is off, so Android hides which masts are heard. Only the signal strength is shown.")
        if (cells.note.isNotEmpty()) {
            Hint(cells.note)
        } else {
            val best = cells.towers.maxOfOrNull { it.second } ?: 0
            Value(bars(best))
            Hint((if (cells.connected) "Connected" else "Not connected") + (if (cells.tech.isNotEmpty()) " · " + cells.tech else ""))
            val away = cells.distanceM
            if (cells.limited) Hint("Which masts are heard, and how far, needs Location switched on. Android hides it otherwise.")
            else if (away != null) Hint("Approx. " + distanceText(away, NavRuntime.imperial) + " from mast")
            else rangeM?.let { Hint("Position within about " + distanceText(it, NavRuntime.imperial)) }
            Row(Modifier.fillMaxWidth()) {
                Caption("Known masts", Modifier.weight(1f))
                Value(known.toString())
            }
            if (!cells.limited) cells.towers.take(5).forEachIndexed { i, t ->
                Row(Modifier.fillMaxWidth()) {
                    Caption("Mast ${i + 1} · ${t.first}", Modifier.weight(1f))
                    Text(bars(t.second))
                }
            }
        }
        if (NavRuntime.netAtMs != 0L) {
            NavRuntime.sensorTick   // re-read every second so the age stays current
            val ageS = ((android.os.SystemClock.uptimeMillis() - NavRuntime.netAtMs) / 1000L).coerceAtLeast(0L)
            val acc = NavRuntime.netAccM
            Hint("Network position: within " + distanceText(acc, NavRuntime.imperial) + (if (acc < 150.0) " (Wi-Fi helped)" else "") + ", " + durationText(ageS) + " ago")
        }
    }
}

private val SATELLITE_WORDS = listOf("None", "Weak", "Fair", "Good", "Excellent")

/** Satellite signal as 0 to 4 bars from how many satellites are used and how close the position is held. */
private fun satelliteLevel(used: Int, accuracyM: Double?): Int = when {
    used < 1 -> 0
    used >= 9 && accuracyM != null && accuracyM <= 6.0 -> 4
    used >= 6 && accuracyM != null && accuracyM <= 15.0 -> 3
    used >= 4 && (accuracyM == null || accuracyM <= 50.0) -> 2
    else -> 1
}

private fun bars(level: Int): String = "▮".repeat(level.coerceIn(0, 4)) + "▯".repeat(4 - level.coerceIn(0, 4))

/** What the phone can hear of the mobile network: masts as (generation, signal 0 to 4), and whether it is connected. */
private class CellSnapshot(
    val connected: Boolean = false,
    val tech: String = "",
    val towers: List<Pair<String, Int>> = emptyList(),
    val note: String = "",
    val distanceM: Double? = null,   // from the serving mast, worked out from the timing advance when the phone gives it
    val limited: Boolean = false,    // only the signal strength is known: Android withholds which masts are heard
)

private fun techOf(c: CellInfo): String = when (c) {
    is CellInfoNr -> "5G"
    is CellInfoLte -> "4G"
    is CellInfoWcdma, is CellInfoTdscdma -> "3G"
    is CellInfoGsm -> "2G"
    else -> ""
}

/** The strength and generation of the connection, which Android gives without Location. */
private fun readSignal(context: Context): CellSnapshot {
    val ss = (context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager).signalStrength
        ?: return CellSnapshot(note = "No mobile network found. Check there is a SIM and flight mode is off.")
    val parts = ss.cellSignalStrengths
    if (parts.isEmpty()) return CellSnapshot(note = "No mobile network found. Check there is a SIM and flight mode is off.")
    fun tech(p: android.telephony.CellSignalStrength) = when (p) {
        is android.telephony.CellSignalStrengthNr -> 5
        is android.telephony.CellSignalStrengthLte -> 4
        is android.telephony.CellSignalStrengthWcdma, is android.telephony.CellSignalStrengthTdscdma, is android.telephony.CellSignalStrengthCdma -> 3
        is android.telephony.CellSignalStrengthGsm -> 2
        else -> 0
    }
    val best = parts.maxByOrNull { tech(it) }
    val gen = best?.let { tech(it) } ?: 0
    return CellSnapshot(
        connected = ss.level > 0, tech = if (gen > 0) gen.toString() + "G" else "",
        towers = listOf(Pair(if (gen > 0) gen.toString() + "G" else "", ss.level)), limited = true,
    )
}

@Suppress("MissingPermission")
private fun readCells(context: Context): CellSnapshot {
    val canSeeMasts = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED && NavRuntime.locationOn
    return try {
        if (!canSeeMasts) return readSignal(context)
        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
        val cells = tm.allCellInfo ?: emptyList()
        if (cells.isEmpty()) {
            readSignal(context)
        } else {
            val towers = cells.map { Pair(techOf(it), runCatching { it.cellSignalStrength.level }.getOrDefault(0)) }
                .sortedByDescending { it.second }
            val served = cells.filter { it.isRegistered }
            // Timing advance steps are about 78 m of distance from the mast; the middle of the step is used.
            val ta = (served.firstOrNull { it is CellInfoLte } as? CellInfoLte)?.cellSignalStrength?.timingAdvance
            val away = if (ta != null && ta != CellInfo.UNAVAILABLE && ta >= 0) (ta + 0.5) * 78.12 else null
            CellSnapshot(connected = served.isNotEmpty(), tech = served.maxOfOrNull { techOf(it) } ?: "", towers = towers, distanceM = away)
        }
    } catch (e: SecurityException) {
        CellSnapshot(note = "Not available on this phone.")
    }
}

/** The On/Off button then the timed buttons, which switch a source off for that long. */
@Composable
private fun OutageRow(remaining: Int, onSet: (Int) -> Unit) {
    val on = remaining == 0
    val size = Modifier.height(NavRuntime.touchDp.dp)
    val pad = PaddingValues(4.dp)
    if (remaining > 0) Hint("Off for " + durationText(remaining.toLong()) + " more")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (on) {
            Button(onClick = { onSet(-1) }, modifier = size.weight(1f), contentPadding = pad) { Text("On", maxLines = 1) }
        } else {
            OutlinedButton(onClick = { onSet(0) }, modifier = size.weight(1f), contentPadding = pad) { Text("Off", maxLines = 1) }
        }
        for (s in OFF_FOR_SECONDS) {
            OutlinedButton(onClick = { onSet(s) }, modifier = size.weight(1f), contentPadding = pad) { Text((s / 60).toString() + "m", maxLines = 1) }
        }
    }
}

@Composable
private fun SensorPanel(actions: AppActions, title: String, subtitle: String, kind: SensorKind, enabled: Boolean = true, content: @Composable () -> Unit) {
    val service = NavService.instance
    Panel(null) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title)
                if (subtitle.isNotEmpty()) Hint(subtitle)
            }
            Caption("Use", Modifier.padding(end = 8.dp))
            Switch(
                checked = enabled && (NavRuntime.useSensor[kind] ?: true),
                enabled = enabled,
                onCheckedChange = {
                    if (service != null) service.setUseSensor(kind, it) else NavRuntime.useSensor[kind] = it
                    actions.saveSettings()
                },
            )
        }
        content()
    }
}
