package tinkersnook.wisian.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import tinkersnook.wisian.NavRuntime
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Deep midnight purple, with violet as the accent. Status colours are separate (see Palettes). */
private val DarkScheme = darkColorScheme(
    primary = Color(0xFFB794F6), onPrimary = Color(0xFF1A0F2E),
    background = Color(0xFF0A0614), onBackground = Color(0xFFEDE7F6),
    surface = Color(0xFF0A0614), onSurface = Color(0xFFEDE7F6),
    surfaceVariant = Color(0xFF140D24), onSurfaceVariant = Color(0xFFA99BC0),
    surfaceContainer = Color(0xFF0A0614),
    secondaryContainer = Color(0xFF231640), onSecondaryContainer = Color(0xFFFFFFFF),
    outline = Color(0xFF43326A), outlineVariant = Color(0xFF2C2046),
)

private val LightScheme = lightColorScheme(
    primary = Color(0xFF5B3FA6), onPrimary = Color.White,
    background = Color(0xFFF6F2FB), onBackground = Color(0xFF1A1226),
    surface = Color(0xFFF6F2FB), onSurface = Color(0xFF1A1226),
    surfaceVariant = Color(0xFFEBE3F7), onSurfaceVariant = Color(0xFF5A4B72),
    surfaceContainer = Color(0xFFF6F2FB),
    secondaryContainer = Color(0xFFDCCFF2), onSecondaryContainer = Color(0xFF2A1A52),
    outline = Color(0xFF8B7BAA), outlineVariant = Color(0xFFD3C7E8),
)

/** The base scheme with the palette's background, panel and accent colours applied. */
@Composable
fun AppTheme(dark: Boolean, content: @Composable () -> Unit) {
    val b = Palettes.backdrop(NavRuntime.palette, dark)
    val text = if (b.background.luminance() > 0.5f) Color(0xFF1A1226) else Color(0xFFEDE7F6)
    val base = if (dark) DarkScheme else LightScheme
    val scheme = base.copy(
        primary = b.accent, onPrimary = if (b.accent.luminance() > 0.5f) Color(0xFF1A0F2E) else Color.White,
        background = b.background, surface = b.background, surfaceContainer = b.background,
        onBackground = text, onSurface = text,
        surfaceVariant = b.panel, onSurfaceVariant = text.copy(alpha = 0.7f),
        secondaryContainer = b.accent.copy(alpha = 0.3f), onSecondaryContainer = text,
        outline = b.accent.copy(alpha = 0.45f), outlineVariant = b.accent.copy(alpha = 0.22f),
    )
    MaterialTheme(colorScheme = scheme, content = content)
}

/** Small monospace uppercase caption. */
@Composable
fun Caption(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(
        text.uppercase(),
        modifier,
        color = color,
        fontFamily = FontFamily.Monospace,
        fontSize = 11.sp,
        letterSpacing = 1.sp,
    )
}

/** Small sentence-case hint text. */
@Composable
fun Hint(text: String, modifier: Modifier = Modifier, center: Boolean = false) {
    Text(
        text,
        modifier,
        textAlign = if (center) androidx.compose.ui.text.style.TextAlign.Center else null,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    )
}

/** Screen title. */
@Composable
fun Title(text: String) {
    Text(
        text.uppercase(),
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        style = MaterialTheme.typography.titleLarge,
    )
}

/** Large monospace value. */
@Composable
fun Value(text: String, modifier: Modifier = Modifier, color: Color = Color.Unspecified) {
    Text(
        text,
        modifier,
        color = color,
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        style = MaterialTheme.typography.titleMedium,
    )
}

/** A rounded card with a caption heading and a thin border. */
@Composable
fun Panel(title: String?, modifier: Modifier = Modifier, border: Color? = null, content: @Composable () -> Unit) {
    Card(
        modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        border = BorderStroke(1.dp, border ?: MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (title != null) Caption(title)
            content()
        }
    }
}

/** A thin dividing line inside a panel. */
@Composable
fun Rule() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(MaterialTheme.colorScheme.outlineVariant))
}

/** [c] moved towards black or white, as the background needs, until it reads at 4.5:1 or better against [bg]. */
private fun readableOn(c: Color, bg: Color): Color {
    val towards = if (bg.luminance() > 0.5f) Color.Black else Color.White
    var out = c
    repeat(10) {
        val hi = maxOf(out.luminance(), bg.luminance()) + 0.05f
        val lo = minOf(out.luminance(), bg.luminance()) + 0.05f
        if (hi / lo >= 4.5f) return out
        out = androidx.compose.ui.graphics.lerp(out, towards, 0.1f)
    }
    return out
}

/** The "urgent" accent from the chosen colour palette (its Estimating colour), kept readable on the background. */
@Composable
fun urgentColour(): Color {
    val bg = MaterialTheme.colorScheme.background
    return readableOn(Palettes.colors(NavRuntime.palette, bg.luminance() < 0.5f).deadReckoning, bg)
}

/** The "warning" accent from the chosen colour palette (its Check position colour), for actions that cannot be undone. */
@Composable
fun warningColour(): Color {
    val bg = MaterialTheme.colorScheme.background
    return readableOn(Palettes.colors(NavRuntime.palette, bg.luminance() < 0.5f).recalibrate, bg)
}
