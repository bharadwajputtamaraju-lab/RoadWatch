package com.roadwatch.app.service

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import com.roadwatch.app.domain.model.SensitivityLevel
import com.roadwatch.app.domain.sensor.DrivingEventDetector
import kotlin.math.sqrt

/**
 * Hardware accelerometer + step-detector listener:
 * 1. Feeds linear acceleration (~16 Hz, <2 mW) to DrivingContextGate & DrivingEventDetector
 * 2. Tracks per-second peak G-force for the 1 Hz synchronized telemetry sidecar
 * 3. Listens to hardware TYPE_STEP_DETECTOR to detect when you park and walk away
 */
class DrivingSensorMonitor(
    context: Context,
    private val onLinearAccelSample: (ax: Float, ay: Float, az: Float, nowMs: Long) -> Unit = { _, _, _, _ -> },
    private val onWalkingStep: (nowMs: Long) -> Unit = {},
    private val canAutoTriggerProvider: () -> Boolean = { true },
    private val onEventDetected: (DrivingEventDetector.DetectedEvent) -> Unit
) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val linearAccelSensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
    private val rawAccelSensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val stepDetectorSensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)

    private val detector = DrivingEventDetector()
    private val gravity = FloatArray(3)
    private var usingRawFallback = false
    private var isListening = false

    @Volatile
    private var windowPeakG: Float = 0f

    fun consumePeakGForce(): Float {
        val peak = windowPeakG
        windowPeakG = 0f
        return peak
    }

    fun updateSensitivity(level: SensitivityLevel) {
        detector.setSensitivity(level)
    }

    fun start(sensitivity: SensitivityLevel) {
        detector.setSensitivity(sensitivity)
        if (isListening) return

        val accel = linearAccelSensor ?: rawAccelSensor
        if (accel != null) {
            usingRawFallback = (linearAccelSensor == null)
            detector.reset()
            sensorManager.registerListener(this, accel, SensorManager.SENSOR_DELAY_UI)
        }
        if (stepDetectorSensor != null) {
            runCatching {
                sensorManager.registerListener(this, stepDetectorSensor, SensorManager.SENSOR_DELAY_NORMAL)
            }
        }
        isListening = true
    }

    fun stop() {
        if (!isListening) return
        sensorManager.unregisterListener(this)
        windowPeakG = 0f
        isListening = false
    }

    override fun onSensorChanged(event: SensorEvent) {
        val now = System.currentTimeMillis()
        if (event.sensor.type == Sensor.TYPE_STEP_DETECTOR) {
            onWalkingStep(now)
            return
        }

        val ax: Float
        val ay: Float
        val az: Float

        if (usingRawFallback) {
            val alpha = 0.8f
            gravity[0] = alpha * gravity[0] + (1f - alpha) * event.values[0]
            gravity[1] = alpha * gravity[1] + (1f - alpha) * event.values[1]
            gravity[2] = alpha * gravity[2] + (1f - alpha) * event.values[2]
            ax = event.values[0] - gravity[0]
            ay = event.values[1] - gravity[1]
            az = event.values[2] - gravity[2]
        } else {
            ax = event.values[0]
            ay = event.values[1]
            az = event.values[2]
        }

        val g = sqrt(ax * ax + ay * ay + az * az) / DrivingEventDetector.GRAVITY_MS2
        if (g > windowPeakG) windowPeakG = g

        onLinearAccelSample(ax, ay, az, now)

        if (!canAutoTriggerProvider()) return

        val detected = detector.onLinearAcceleration(
            axMs2 = ax,
            ayMs2 = ay,
            azMs2 = az,
            timestampMillis = now
        )
        if (detected != null) {
            onEventDetected(detected)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
