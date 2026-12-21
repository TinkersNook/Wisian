package tinkersnook.wisian.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import tinkersnook.wisian.NavRuntime
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot

/** How much larger than the visible area the map is laid out when tilted, so the far edge still fills the screen. */
const val TILT_EXTRA_W = 1.4f
const val TILT_EXTRA_H = 2.2f
private const val TILT_DEGREES = 55f
/** How far the camera is from the map, as a multiple of the map's height: nearer gives a stronger perspective. */
private const val CAMERA_HEIGHTS = 1.6f
/** Heading-up, flat: how far below the middle the position sits, as a fraction of the map's height, to show more of the way ahead. */
private const val TURN_SHIFT = 0.14f
/** How quickly the map follows the heading while heading-up (seconds), and the smallest heading change that turns it (degrees). */
private const val TURN_TAU_S = 0.35f
private const val TURN_DEADBAND_DEG = 2f

private fun tiltedW() = NavRuntime.visibleW * (if (NavRuntime.tilt3d) TILT_EXTRA_W else 1f)
private fun tiltedH() = NavRuntime.visibleH * (if (NavRuntime.tilt3d) TILT_EXTRA_H else 1f)

/** Pixels the position sits below the middle of the map area: heading-up and flat only. */
fun turnShift(): Float = if (NavRuntime.headingUp && !NavRuntime.tilt3d) TURN_SHIFT * NavRuntime.visibleH else 0f

/** Side in pixels of the square layer that turns: wide enough to cover the (tilted) map area at any angle. */
private fun turnSide() = hypot(tiltedW(), tiltedH()) + 2 * turnShift()

private fun layerW() = if (NavRuntime.headingUp) turnSide() else tiltedW()
private fun layerH() = if (NavRuntime.headingUp) turnSide() else tiltedH()

/** The layout scale of the map and track across and down: larger while tilted or turning. Zoom is measured against the visible area. */
fun layoutExtraW(): Float = if (NavRuntime.visibleW > 0f) layerW() / NavRuntime.visibleW else if (NavRuntime.tilt3d) TILT_EXTRA_W else 1f
fun layoutExtraH(): Float = if (NavRuntime.visibleH > 0f) layerH() / NavRuntime.visibleH else if (NavRuntime.tilt3d) TILT_EXTRA_H else 1f

/** Degrees to add to [from] to reach [to] by the shorter way round. */
private fun turnBy(to: Float, from: Float) = ((to - from + 540f) % 360f) - 180f

/**
 * Holds the map and the track so they tilt and turn together, looking ahead over the map. The tilt is about the centre;
 * the turn is [NavRuntime.mapRot] about the position, on a square layer so the corners never show. The structure is the
 * same flat, tilted or turned, so switching never reloads the map. Touches are mapped back through both by Compose.
 */
@Composable
fun TiltBox(on: Boolean, modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    // Heading-up: the map eases towards minus the heading, ignoring small changes. Otherwise it eases back to north up.
    val engineHeading = NavRuntime.ui?.headingDeg
    val headingUp = NavRuntime.headingUp
    // With no engine heading yet (no position), the phone's own compass turns the map about the middle of the map area.
    PhoneHeadingWhile(headingUp && engineHeading == null)
    val heading = engineHeading ?: NavRuntime.phoneHeading
    LaunchedEffect(headingUp, heading) {
        val goal = if (headingUp) -(heading ?: return@LaunchedEffect).toFloat() else 0f
        var d = turnBy(goal, NavRuntime.mapRot)
        if (headingUp && abs(d) < TURN_DEADBAND_DEG) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (abs(d) >= 0.2f) {
            val now = withFrameNanos { it }
            val dt = ((now - last) / 1e9f).coerceIn(0f, 0.1f)
            last = now
            NavRuntime.mapRot = (NavRuntime.mapRot + d * (1f - exp(-dt / TURN_TAU_S)) + 360f) % 360f
            NavRuntime.mapSync?.invoke()
            d = turnBy(goal, NavRuntime.mapRot)
        }
        NavRuntime.mapRot = (goal + 360f) % 360f
        NavRuntime.mapSync?.invoke()
    }
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        NavRuntime.visibleW = constraints.maxWidth.toFloat()
        NavRuntime.visibleH = constraints.maxHeight.toFloat()
        val dens = LocalDensity.current
        Box(
            Modifier.requiredSize(with(dens) { tiltedW().toDp() }, with(dens) { tiltedH().toDp() }).graphicsLayer {
                rotationX = if (on) TILT_DEGREES else 0f
                cameraDistance = size.height / dens.density * CAMERA_HEIGHTS
                transformOrigin = TransformOrigin.Center
            },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier.requiredSize(with(dens) { layerW().toDp() }, with(dens) { layerH().toDp() }).graphicsLayer {
                    rotationZ = NavRuntime.mapRot
                    translationY = turnShift()
                    transformOrigin = TransformOrigin.Center
                },
                content = content,
            )
        }
    }
}
