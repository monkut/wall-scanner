package io.github.monkut.wallscanner

import android.app.Activity
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import io.github.monkut.wallscanner.core.Inclinometer
import io.github.monkut.wallscanner.core.WallFace

/**
 * Measures a panel's tilt with the phone pressed flat against it, screen side on the panel (#74). The screen is
 * hidden while it measures, so the reading is timed: a [COUNTDOWN_MS] countdown to press the phone on, a beep,
 * [RECORD_MS] of accelerometer samples, a second beep. [calibrate] measures the z-axis offset once, screen up then
 * screen down on any flat surface, and keeps it for every later reading.
 */
class TiltMeter(private val activity: Activity) {
    private val sensors = activity.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val accel: Sensor? = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())

    val available: Boolean get() = accel != null
    val calibrated: Boolean get() = prefs.contains(KEY_BIAS_Z)
    private val biasZ: Float get() = prefs.getFloat(KEY_BIAS_Z, 0f)

    /** Asks for one reading of the panel; [onTilt] gets degrees from vertical (+ overhang, − slab) when the climber keeps it. */
    fun measure(onTilt: (Float) -> Unit) {
        val text = TextView(activity).apply { setPadding(48, 24, 48, 0) }
        text.setText(if (calibrated) R.string.tilt_instructions else R.string.tilt_instructions_uncalibrated)
        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.measure_tilt)
            .setView(text)
            .setPositiveButton(R.string.tilt_start, null)
            .setNeutralButton(R.string.tilt_calibrate) { _, _ -> calibrate() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        var tilt: Float? = null
        var cancel: () -> Unit = {}
        dialog.setOnDismissListener { cancel() }
        val start = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        start.setOnClickListener {
            tilt?.let { onTilt(it); dialog.dismiss(); return@setOnClickListener }
            start.isEnabled = false
            cancel = record(text, R.string.tilt_press_on) { mean, still ->
                start.isEnabled = true
                if (mean == null || !still) {
                    text.setText(R.string.tilt_moved)
                    start.setText(R.string.tilt_start)
                    return@record
                }
                // A flat roof reads 90°: kept inside what a face can hold.
                val t = Inclinometer.tilt(mean[0], mean[1], mean[2], biasZ).coerceIn(WallFace.TILT_RANGE)
                tilt = t
                text.text = activity.getString(if (calibrated) R.string.tilt_result else R.string.tilt_result_uncalibrated, Labels.degrees(t))
                start.setText(R.string.tilt_use)
            }
        }
    }

    /** Two timed readings on one flat surface, screen up then screen down; their mean z is the offset. */
    fun calibrate() {
        val text = TextView(activity).apply { setPadding(48, 24, 48, 0); setText(R.string.tilt_calibrate_up) }
        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.tilt_calibrate)
            .setView(text)
            .setPositiveButton(R.string.tilt_start, null)
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        val start = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        var up: Float? = null
        var cancel: () -> Unit = {}
        // Cancel mid-reading drops it: a calibration is saved only when both readings finish with the dialog open.
        dialog.setOnDismissListener { cancel() }
        start.setOnClickListener {
            start.isEnabled = false
            cancel = record(text, if (up == null) R.string.tilt_lay_up else R.string.tilt_lay_down) { mean, still ->
                start.isEnabled = true
                if (mean == null || !still) { text.setText(R.string.tilt_moved); return@record }
                val first = up
                if (first == null) {
                    up = mean[2]
                    text.setText(R.string.tilt_calibrate_down)
                    return@record
                }
                val bias = Inclinometer.calibrate(first, mean[2])
                if (bias == null) {
                    // Not screen up then screen down (the phone was not turned over, or the surface is too steep): start over.
                    up = null
                    text.setText(R.string.tilt_calibrate_failed)
                    return@record
                }
                prefs.edit().putFloat(KEY_BIAS_Z, bias).apply()
                dialog.dismiss()
                android.widget.Toast.makeText(activity, R.string.tilt_calibrated, android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    /**
     * Counts down in [text] with [prompt], then records; [done] gets the mean sample and whether the phone stayed
     * still. Returns a cancel that stops the countdown, the sensor and the beeps, and drops the result.
     */
    private fun record(text: TextView, prompt: Int, done: (FloatArray?, Boolean) -> Unit): () -> Unit {
        val sensor = accel ?: run { done(null, false); return {} }
        val samples = ArrayList<FloatArray>()
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) { samples.add(event.values.copyOf(3)) }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        val tone = runCatching { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 80) }.getOrNull()
        var released = false
        fun release() {
            if (released) return
            released = true
            sensors.unregisterListener(listener)
            handler.postDelayed({ tone?.release() }, 400)
        }
        var left = (COUNTDOWN_MS / 1000).toInt()
        val finish = Runnable {
            tone?.startTone(ToneGenerator.TONE_PROP_ACK, 200)
            release()
            // The screen went away under the dialog (a configuration change): nothing is left to show the reading in.
            if (activity.isDestroyed) return@Runnable
            val (mean, still) = Inclinometer.mean(samples)
            done(mean.takeIf { samples.size >= MIN_SAMPLES }, still)
        }
        val tick = object : Runnable {
            override fun run() {
                if (left > 0) {
                    text.text = activity.getString(prompt, left)
                    left--
                    handler.postDelayed(this, 1000)
                    return
                }
                text.setText(R.string.tilt_hold_still)
                tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 150)
                sensors.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_GAME)
                handler.postDelayed(finish, RECORD_MS)
            }
        }
        tick.run()
        return {
            handler.removeCallbacks(tick)
            handler.removeCallbacks(finish)
            release()
        }
    }

    companion object {
        const val COUNTDOWN_MS = 3000L
        const val RECORD_MS = 2000L
        /** SENSOR_DELAY_GAME gives ~50 samples a second; fewer means the sensor stalled. */
        const val MIN_SAMPLES = 40
        private const val PREFS = "tilt_meter"
        private const val KEY_BIAS_Z = "biasZ"
    }
}
