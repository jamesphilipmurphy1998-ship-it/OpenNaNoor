package com.example.opennanoor.airpods

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * Works out which way the AirPods are by turning on the spot: every signal reading is filed
 * under the compass heading the phone was facing, and the bearing is where the readings were
 * strongest. Direction is far more reliable than a distance estimated from signal strength.
 */
class DirectionFinder {
    data class Result(val bearingDeg: Float, val bins: Int, val contrastDb: Double)

    private class Sample(val rssi: Int, val at: Long)

    private val bins = Array(BINS) { ArrayDeque<Sample>() }

    fun reset() = bins.forEach { it.clear() }

    fun add(headingDeg: Float, rssi: Int, now: Long) {
        val i = (((headingDeg % 360 + 360) % 360) / (360f / BINS)).toInt() % BINS
        bins[i].addLast(Sample(rssi, now))
        while (bins[i].size > 6) bins[i].removeFirst()
    }

    /** Null until the phone has been turned through enough of a circle to say anything. */
    fun result(now: Long): Result? {
        val scores = DoubleArray(BINS) { Double.NaN }
        for (i in 0 until BINS) {
            val fresh = bins[i].filter { now - it.at < WINDOW_MS }.map { it.rssi }
            if (fresh.isNotEmpty()) scores[i] = fresh.sortedDescending().take(2).average()
        }
        val filled = scores.count { !it.isNaN() }
        if (filled < MIN_BINS) return null
        val max = scores.filter { !it.isNaN() }.max()
        val min = scores.filter { !it.isNaN() }.min()
        var sx = 0.0
        var sy = 0.0
        for (i in 0 until BINS) {
            if (scores[i].isNaN()) continue
            val w = exp((scores[i] - max) / 3.0)
            val a = Math.toRadians((i + 0.5) * 360.0 / BINS)
            sx += w * sin(a) // east
            sy += w * cos(a) // north
        }
        val bearing = Math.toDegrees(atan2(sx, sy)).let { (it + 360) % 360 }.toFloat()
        return Result(bearing, filled, max - min)
    }

    companion object {
        const val BINS = 12
        const val MIN_BINS = 6
        const val WINDOW_MS = 90_000L
    }
}

/** Compass heading (degrees, 0 = north) the phone is facing, or null if there's no sensor. */
@Composable
fun rememberHeading(): State<Float?> {
    val ctx = LocalContext.current
    val state = remember { mutableStateOf<Float?>(null) }
    DisposableEffect(Unit) {
        val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val sensor = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        val listener = object : SensorEventListener {
            private val r = FloatArray(9)
            override fun onSensorChanged(e: SensorEvent) {
                SensorManager.getRotationMatrixFromVector(r, e.values)
                // Phone flat (screen up): use the top edge. Held upright: use where the back points.
                val east: Float
                val north: Float
                if (kotlin.math.abs(r[8]) > 0.7f) { east = r[1]; north = r[4] } else { east = -r[2]; north = -r[5] }
                state.value = ((Math.toDegrees(atan2(east.toDouble(), north.toDouble())) + 360) % 360).toFloat()
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) = Unit
        }
        if (sensor != null) sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_GAME)
        onDispose { sm.unregisterListener(listener) }
    }
    return state
}
