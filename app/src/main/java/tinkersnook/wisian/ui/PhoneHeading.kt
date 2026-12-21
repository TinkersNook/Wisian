package tinkersnook.wisian.ui

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import tinkersnook.wisian.NavRuntime
import kotlin.math.abs

/**
 * The way the phone points from its own compass, in degrees from magnetic north, for turning the map before the engine has
 * a heading (no position yet). Listens only while [needed], and clears the value when it stops.
 */
@Composable
fun PhoneHeadingWhile(needed: Boolean) {
    val context = LocalContext.current
    DisposableEffect(needed) {
        val manager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val sensor = manager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        val listener = object : SensorEventListener {
            private val rotation = FloatArray(9)
            private val remapped = FloatArray(9)
            private val angles = FloatArray(3)
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
            override fun onSensorChanged(event: SensorEvent) {
                SensorManager.getRotationMatrixFromVector(rotation, event.values)
                // Held upright, the way it points is out of the back of the phone, not along its top edge.
                val matrix = if (abs(rotation[7]) > 0.7f) {
                    SensorManager.remapCoordinateSystem(rotation, SensorManager.AXIS_X, SensorManager.AXIS_Z, remapped)
                    remapped
                } else rotation
                SensorManager.getOrientation(matrix, angles)
                val degrees = ((Math.toDegrees(angles[0].toDouble()) + 360.0) % 360.0).toInt()
                if (NavRuntime.phoneHeading != degrees) NavRuntime.phoneHeading = degrees
            }
        }
        if (needed && sensor != null) manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
        onDispose {
            manager.unregisterListener(listener)
            NavRuntime.phoneHeading = null
        }
    }
}
