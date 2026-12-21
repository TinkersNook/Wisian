package tinkersnook.wisian.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import tinkersnook.wisian.NavRuntime

/**
 * MAPS tab, in three sections: the maps on the phone, getting more, and keeping them up to date. A running download
 * shows at the top whichever section is open. How the map looks is under CONFIG, and what is drawn over it is on the
 * layers button on NAV.
 */
@Composable
fun MapsScreen(actions: AppActions) {
    var section by rememberSaveable { mutableIntStateOf(0) }
    // Another screen can open this one on a section (the welcome screen opens Map sources).
    LaunchedEffect(NavRuntime.mapsSection) {
        if (NavRuntime.mapsSection in 0..2) { section = NavRuntime.mapsSection; NavRuntime.mapsSection = -1 }
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Title("Maps")
        MapsProgress()
        Segments(listOf("My maps", "Map Sources", "Updates"), section, byLength = true) { section = it }
        if (section == 2) UpdatesPanel(actions) else MapsPanel(actions, section)
        if (section == 0) {
            SharePanels()
        }
    }
}
