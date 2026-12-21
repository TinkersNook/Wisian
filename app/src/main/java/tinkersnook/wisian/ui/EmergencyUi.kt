package tinkersnook.wisian.ui

import android.content.Intent
import android.view.ViewGroup
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.net.toUri
import tinkersnook.wisian.Emergency
import tinkersnook.wisian.LocationShare
import tinkersnook.wisian.NavRuntime
import tinkersnook.wisian.SendPrep

private val Orange = Color(0xFFFF9A3D)
private val OnOrange = Color(0xFF2B1600)

/** Orange, not red: stands out without alarming and reads for colour-blind eyes. */
@Composable
fun EmergencyButton(modifier: Modifier = Modifier, onClick: () -> Unit) {
    Button(onClick, modifier, colors = ButtonDefaults.buttonColors(containerColor = Orange, contentColor = OnOrange)) { Text("Emergency", maxLines = 1) }
}

/** Position first, then the distress signal, and the way to the phone's dialler. Closing it leaves a running signal going until Stop. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EmergencySheet() {
    val context = LocalContext.current
    val h = NavRuntime.touchDp.dp
    val fix = remember { LocationShare.current() }
    LaunchedEffect(fix) { fix?.let { SendPrep.ensure(it) } }
    val place = SendPrep.readyFor(fix)?.place
    val scroll = rememberScrollState()
    ModalBottomSheet(onDismissRequest = { NavRuntime.emergencySheet = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp).verticalScroll(scroll, enabled = scroll.maxValue > 0), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Emergency", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                // The dialler opens with the number typed in; the person presses call. No call permission is needed.
                Button(
                    onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_DIAL, "tel:999".toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } },
                    Modifier.heightIn(min = h), colors = ButtonDefaults.buttonColors(containerColor = Orange, contentColor = OnOrange),
                ) { Text("Call 999", maxLines = 1) }
            }
            if (fix == null) Hint("There is no position yet. Hold the target button to set one.")
            else {
                PositionCard(fix.lat, fix.lon, place?.let { placeLine(it, NavRuntime.imperial) }, heading = "Your Position")
                Hint(if (fix.estimated) "Estimated from the phone's sensors." else "From satellites.", Modifier.fillMaxWidth(), center = true)
            }

            // Calling for help: the big button is the card's heading.
            Column(
                Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp)).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = { Emergency.start(context) }, Modifier.fillMaxWidth().height(maxOf(h, 60.dp)), enabled = Emergency.lightOn || Emergency.soundOn,
                    colors = ButtonDefaults.buttonColors(containerColor = Orange, contentColor = OnOrange),
                ) { Text("Signal for Help", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) }
                Row(Modifier.heightIn(min = h), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Light"); Switch(Emergency.lightOn, { Emergency.lightOn = it })
                }
                if (Emergency.lightOn) Segments(listOf("SOS", "6 Flashes", "Strobe"), Emergency.flashKind, byLength = true) { Emergency.flashKind = it }
                Row(Modifier.heightIn(min = h), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Sound"); Switch(Emergency.soundOn, { Emergency.soundOn = it })
                }
                if (Emergency.soundOn) Segments(listOf("SOS", "6 Blasts", "Siren"), Emergency.soundKind, byLength = true) { Emergency.soundKind = it }
                Hint("Each signal is sent twice, ten seconds apart, then a minute's wait and again. Strobe is 0.5 s on, 0.5 s off until stopped. Screen up flashes the screen, screen down the torch.")
            }

            // Answering someone else's call: each button answers with just its own signal.
            Column(
                Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp)).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Respond", Modifier.fillMaxWidth(), textAlign = TextAlign.Center, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                if (Emergency.running && Emergency.replying) Hint("Answering…", Modifier.fillMaxWidth(), center = true)
                Row(Modifier.heightIn(min = h), verticalAlignment = Alignment.CenterVertically) {
                    Text("Light", Modifier.weight(1f)); Answer("3 Flashes") { Emergency.start(context, reply = true, light = true, sound = false) }
                }
                Row(Modifier.heightIn(min = h), verticalAlignment = Alignment.CenterVertically) {
                    Text("Sound", Modifier.weight(1f)); Answer("3 Blasts") { Emergency.start(context, reply = true, light = false, sound = true) }
                }
                Hint("Answers a call for help you have seen or heard: three flashes or blasts, one a second, then it stops.")
            }
        }
    }
}

/** An orange button that starts one kind of answer. */
@Composable
private fun Answer(label: String, onClick: () -> Unit) {
    Button(onClick, Modifier.height(maxOf(NavRuntime.touchDp.dp, 52.dp)), colors = ButtonDefaults.buttonColors(containerColor = Orange, contentColor = OnOrange)) { Text(label, maxLines = 1) }
}

/** The signal itself: a full-screen window that is white while a flash is on, at full brightness, with Stop always showing. */
@Composable
fun EmergencyFlash() {
    if (!Emergency.running) return
    // An answer is the torch (and sound) alone: no full-screen window, so nothing bright or in the way. Without a torch it needs the screen.
    if (Emergency.replying && Emergency.hasTorch) return
    Dialog(onDismissRequest = { Emergency.stop() }, properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        val view = LocalView.current
        SideEffect {
            (view.parent as? DialogWindowProvider)?.window?.let { w ->
                w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                w.attributes = w.attributes.also { it.screenBrightness = if (Emergency.replying && Emergency.hasTorch) -1f else 1f }
            }
        }
        val lit = Emergency.screenLit
        val fg = if (lit) Color.Black else Color.White
        Box(Modifier.fillMaxSize().background(if (lit) Color.White else Color.Black), contentAlignment = Alignment.Center) {
            Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(24.dp)) {
                val light = Emergency.runLight
                Text(
                    if (Emergency.replying) {
                        "Answering: three signals.\n" + if (!light) "Sound only." else if (Emergency.hasTorch) "The torch is flashing." else "This phone has no torch, so the screen is flashing."
                    } else {
                        "Calling for help.\n" + (if (!light) "Light is off: sound only." else when (Emergency.facing) {
                            Emergency.UP -> "Screen up: the screen is flashing.\nTurn the phone over for the torch."
                            Emergency.DOWN -> if (Emergency.hasTorch) "Screen down: the torch is flashing.\nTurn the phone over for the screen." else "This phone has no torch, so the screen is flashing."
                            else -> "Held upright: screen and torch."
                        }) + if (Emergency.nextInSec > 0) "\nNext signal in ${Emergency.nextInSec} s." else ""
                    },
                    Modifier.fillMaxWidth(), color = fg, textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium,
                )
                Button(
                    onClick = { Emergency.stop() }, Modifier.fillMaxWidth(0.7f).height(64.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Orange, contentColor = OnOrange),
                ) { Text("Stop", style = MaterialTheme.typography.titleLarge) }
            }
        }
    }
}
