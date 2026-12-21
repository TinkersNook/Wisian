package tinkersnook.wisian.ui

import androidx.compose.ui.graphics.Color
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import tinkersnook.wisian.NavRuntime

/** Colours for the four navigation states plus "not running". Every state also has a symbol and text. */
class StatusColors(
    val notRunning: Color,
    val noStart: Color,
    val recalibrate: Color,
    val deadReckoning: Color,
    val gnss: Color,
)

object Palettes {
    const val CUSTOM = 5

    val names = listOf(
        "Standard", "Deutan (red/green safe)", "Protan (red/green safe)",
        "Tritan (blue/yellow safe)", "Monochrome", "Custom",
    )

    /** The seven custom colours (ARGB): GNSS, dead reckoning, recalibrate, not running, background, panel, accent. */
    val customDefault = listOf(
        0xFF4FC3F7.toInt(), 0xFFFFD54F.toInt(), 0xFFFF8A65.toInt(), 0xFFB0BEC5.toInt(),
        0xFF0A0614.toInt(), 0xFF140D24.toInt(), 0xFFB794F6.toInt(),
    )

    fun colors(index: Int, dark: Boolean): StatusColors = when (index) {
        1 -> if (dark) {
            StatusColors(c(0x9E9E9E), c(0xBDBDBD), c(0xFF5FA2), c(0xFFB74D), c(0x64B5F6))
        } else {
            StatusColors(c(0x757575), c(0x9E9E9E), c(0xC2185B), c(0xE65100), c(0x1565C0))
        }
        2 -> if (dark) {
            StatusColors(c(0x9E9E9E), c(0xBDBDBD), c(0xFFFFFF), c(0xFFB300), c(0x26C6DA))
        } else {
            StatusColors(c(0x757575), c(0x9E9E9E), c(0x000000), c(0xB36B00), c(0x00838F))
        }
        3 -> if (dark) {
            StatusColors(c(0x9E9E9E), c(0xBDBDBD), c(0xFF6E6E), c(0xF48FB1), c(0x4DD0E1))
        } else {
            StatusColors(c(0x757575), c(0x9E9E9E), c(0xC62828), c(0xAD1457), c(0x00838F))
        }
        4 -> if (dark) {
            StatusColors(c(0x808080), c(0xA0A0A0), c(0xFFFFFF), c(0xD0D0D0), c(0xE8E8E8))
        } else {
            StatusColors(c(0x808080), c(0x606060), c(0x000000), c(0x303030), c(0x101010))
        }
        CUSTOM -> custom(NavRuntime.customColors)
        else -> if (dark) {
            StatusColors(c(0x9E9E9E), c(0xBDBDBD), c(0xEF5350), c(0xFFB300), c(0x66BB6A))
        } else {
            StatusColors(c(0x757575), c(0x9E9E9E), c(0xC62828), c(0xEF6C00), c(0x2E7D32))
        }
    }

    /** A stored custom list of 4 (older) or 7 colours, always returned as 7. */
    fun fullCustom(values: List<Int>): List<Int> =
        if (values.size >= 7) values.take(7) else values.take(4).let { it + customDefault.drop(it.size) }

    /** Background, panel and accent colours that go with a palette, for `dark` or light mode. */
    class Backdrop(val background: Color, val panel: Color, val accent: Color)

    fun backdrop(index: Int, dark: Boolean): Backdrop = when (index) {
        4 -> if (dark) Backdrop(c(0x000000), c(0x151515), c(0xE0E0E0)) else Backdrop(c(0xFFFFFF), c(0xEFEFEF), c(0x202020))
        CUSTOM -> fullCustom(NavRuntime.customColors).let { Backdrop(Color(it[4]), Color(it[5]), Color(it[6])) }
        else -> if (dark) Backdrop(c(0x0A0614), c(0x140D24), c(0xB794F6)) else Backdrop(c(0xF6F2FB), c(0xEBE3F7), c(0x5B3FA6))
    }

    fun custom(values: List<Int>): StatusColors {
        val v = fullCustom(values)
        return StatusColors(Color(v[3]), Color(v[3]), Color(v[2]), Color(v[1]), Color(v[0]))
    }

    /** Relative luminance of an sRGB colour, 0 (black) to 1 (white). */
    private fun luminance(argb: Int): Double {
        fun channel(shift: Int): Double {
            val s = ((argb shr shift) and 0xFF) / 255.0
            return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }

    private fun contrast(a: Int, b: Int): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    /**
     * A warning when two of the custom colours are close in brightness, since viewers with red/green colour
     * blindness then rely on the symbol and text alone. Returns null when they are well separated.
     */
    fun checkCustom(values: List<Int>): String? {
        if (values.size < 4) return null
        val names = listOf("Satellites", "Estimating", "Check position", "Not running")
        for (i in 0 until 4) {
            for (j in i + 1 until 4) {
                if (contrast(values[i], values[j]) < 1.3) {
                    return "${names[i]} and ${names[j]} are close in brightness. Symbols and text still tell " +
                        "them apart, but a stronger difference in brightness would help."
                }
            }
        }
        return null
    }

    private fun c(rgb: Int) = Color(0xFF000000.toInt() or rgb)
}
