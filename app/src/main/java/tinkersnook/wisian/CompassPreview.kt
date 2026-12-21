package tinkersnook.wisian

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import tinkersnook.wisian.engine.CompassMath
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Reads the phone's compass while the screen is open and sensing is not running, so the heading
 * field can fill in before Start sensing. It needs no satellites and no location permission.
 * Assumes the top edge of the phone points the way you will travel.
 *
 * Smoothing: the accelerometer and magnetometer vectors are low-pass filtered with a fixed time constant
 * (alpha = dt / (tau + dt), so it behaves the same at any sensor rate), and the resulting heading is
 * averaged as a unit vector so that 359 and 1 degrees average to 0, not 180. The screen is told only when the
 * heading has moved by a couple of degrees, so a still phone causes no redrawing.
 */
class CompassPreview(context: Context) : SensorEventListener {
    private val sensors = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val accel = DoubleArray(3)
    private val mag = DoubleArray(3)
    private var haveAccel = false
    private var haveMag = false
    private var lastAccelNs = 0L
    private var lastMagNs = 0L
    private var fieldReference = 0.0
    private var lastPublishMs = 0L
    private var lastPublishedDeg = Double.NaN
    private var sinSmooth = 0.0
    private var cosSmooth = 0.0
    private var haveHeading = false
    private var active = false
    private var useRotationVector = false
    private val rotationMatrix = FloatArray(9)
    private var rotationHeadingDeg = Double.NaN
    private var magAccuracy = SensorManager.SENSOR_STATUS_ACCURACY_HIGH
    private var headingAccuracyRad = 0.0

    fun start() {
        if (active) return
        sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
        sensors.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)?.let {
            sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
        // The phone's own fused orientation (accelerometer, magnetometer and gyroscope together) is smoother and
        // quicker to react than anything built from the first two alone. Keep the plain method as a fallback.
        val fused = sensors.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        useRotationVector = fused != null
        if (fused != null) sensors.registerListener(this, fused, SensorManager.SENSOR_DELAY_UI)
        active = true
    }

    fun stop() {
        if (!active) return
        sensors.unregisterListener(this)
        active = false
        haveAccel = false
        haveMag = false
        haveHeading = false
        rotationHeadingDeg = Double.NaN
        lastPublishedDeg = Double.NaN
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        if (sensor?.type == Sensor.TYPE_MAGNETIC_FIELD) {
            magAccuracy = accuracy
            updateCalibrationHint()
        }
    }

    /** Low reported accuracy, or a wide heading error from the fused sensor, means the compass wants a figure of eight. */
    private fun updateCalibrationHint() {
        NavRuntime.compassNeedsCalibration =
            magAccuracy <= SensorManager.SENSOR_STATUS_ACCURACY_LOW || headingAccuracyRad > WIDE_HEADING_ERROR_RAD
    }

    override fun onSensorChanged(e: SensorEvent) {
        when (e.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> {
                smooth(accel, e.values, e.timestamp - lastAccelNs, !haveAccel)
                lastAccelNs = e.timestamp
                haveAccel = true
            }
            Sensor.TYPE_MAGNETIC_FIELD -> {
                smooth(mag, e.values, e.timestamp - lastMagNs, !haveMag)
                lastMagNs = e.timestamp
                haveMag = true
                val strength = sqrt(mag[0] * mag[0] + mag[1] * mag[1] + mag[2] * mag[2])
                fieldReference = if (fieldReference == 0.0) strength else fieldReference + 0.01 * (strength - fieldReference)
            }
            Sensor.TYPE_ROTATION_VECTOR -> {
                // Same azimuth Android's own compass reports: the direction of the phone's top edge.
                val v = if (e.values.size > 4) e.values.copyOf(4) else e.values
                SensorManager.getRotationMatrixFromVector(rotationMatrix, v)
                rotationHeadingDeg = if (abs(rotationMatrix[7]) > 0.9f) {
                    Double.NaN   // top edge pointing at the sky or ground: no direction
                } else {
                    Math.toDegrees(atan2(rotationMatrix[1].toDouble(), rotationMatrix[4].toDouble()))
                }
                headingAccuracyRad = if (e.values.size > 4 && e.values[4] >= 0f) e.values[4].toDouble() else 0.0
                updateCalibrationHint()
            }
            else -> return
        }
        if (useRotationVector) {
            if (e.sensor.type != Sensor.TYPE_ROTATION_VECTOR) return
        } else if (!haveAccel || !haveMag) {
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (now - lastPublishMs < CHECK_MS) return
        lastPublishMs = now
        val strength = sqrt(mag[0] * mag[0] + mag[1] * mag[1] + mag[2] * mag[2])
        if (haveMag && fieldReference > 0.0 && abs(strength / fieldReference - 1.0) > FIELD_TOLERANCE) return   // disturbed field
        val degrees = (if (useRotationVector) rotationHeadingDeg.takeUnless { it.isNaN() } else CompassMath.azimuth(accel, mag, 1))
            ?: return

        // Average the heading as a unit vector, so the wrap at north does not cause jumps.
        val radians = Math.toRadians(degrees)
        if (!haveHeading) {
            sinSmooth = sin(radians)
            cosSmooth = cos(radians)
            haveHeading = true
        } else {
            sinSmooth += HEADING_ALPHA * (sin(radians) - sinSmooth)
            cosSmooth += HEADING_ALPHA * (cos(radians) - cosSmooth)
        }
        val smoothed = (Math.toDegrees(atan2(sinSmooth, cosSmooth)) + 360.0) % 360.0
        val moved = if (lastPublishedDeg.isNaN()) 360.0 else abs(((smoothed - lastPublishedDeg + 540.0) % 360.0) - 180.0)
        if (moved >= MIN_CHANGE_DEG) {
            lastPublishedDeg = smoothed
            NavRuntime.onCompassReading(smoothed)
        }
    }

    /** Exponential low-pass with a time constant: alpha = dt / (tau + dt). */
    private fun smooth(target: DoubleArray, values: FloatArray, dtNs: Long, first: Boolean) {
        val dt = (dtNs / 1e9).coerceIn(0.001, 0.5)
        val alpha = dt / (TAU_S + dt)
        for (i in 0..2) target[i] = if (first) values[i].toDouble() else target[i] + alpha * (values[i] - target[i])
    }

    private companion object {
        const val TAU_S = 0.25            // time constant of the sensor smoothing
        const val CHECK_MS = 200L         // how often a heading is worked out
        const val HEADING_ALPHA = 0.4     // extra smoothing of the heading itself, per check
        const val MIN_CHANGE_DEG = 2.0    // the screen is only told when the heading has moved this much
        const val FIELD_TOLERANCE = 0.25
        const val WIDE_HEADING_ERROR_RAD = 0.35   // about 20 degrees
    }
}
