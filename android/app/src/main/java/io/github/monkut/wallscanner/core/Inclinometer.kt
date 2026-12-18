package io.github.monkut.wallscanner.core

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * A panel's tilt from the phone held flat against it, screen side on the panel (#74): the back's camera bump would
 * tilt it by 1–1.5°. The accelerometer at rest reads gravity's reaction, straight up, in device axes (x right,
 * y up the screen, z out of the screen); with the screen on the panel, device +z points into the wall, so the
 * panel's tilt from vertical (+ overhang, − slab) is the angle of the reading out of the screen's plane.
 * 2026-11 captures, phone at rest: 0.04–0.1° noise per sample, ~0.005° over a 1 s mean; the z-axis offset
 * ([biasZ], m/s²) is the error that stays, ≈ 0.1–0.3°, and [calibrate] measures it.
 */
object Inclinometer {
    /** Mean readings steadier than this (m/s², per-axis standard deviation) come from a phone at rest. */
    const val MAX_STILL_STD = 0.05f
    /** A calibration reading lies within ~35° of level: |z| at least this (m/s²). */
    const val MIN_FLAT_Z = 8f
    /** The largest z offset taken for a sensor's (m/s², ≈ 3°); phones measured 0.02–0.05. */
    const val MAX_BIAS_Z = 0.5f

    fun tilt(ax: Float, ay: Float, az: Float, biasZ: Float = 0f): Float =
        Math.toDegrees(atan2((az - biasZ).toDouble(), sqrt((ax * ax + ay * ay).toDouble()))).toFloat()

    /**
     * The z-axis offset from two mean z readings on the same flat surface (any gentle slope): screen up reads
     * g·cos α + b, screen down −g·cos α + b, so their mean is b. Null when the readings are not a screen up and a
     * screen down one ([MIN_FLAT_Z]) or the offset is beyond any real sensor's ([MAX_BIAS_Z]): a phone not turned
     * over would otherwise store an offset of g and turn every later reading by tens of degrees.
     */
    fun calibrate(zScreenUp: Float, zScreenDown: Float): Float? {
        if (zScreenUp < MIN_FLAT_Z || zScreenDown > -MIN_FLAT_Z) return null
        return ((zScreenUp + zScreenDown) / 2).takeIf { abs(it) <= MAX_BIAS_Z }
    }

    /** Mean of (x, y, z) samples and whether they were still enough to use, as (mean, still). */
    fun mean(samples: List<FloatArray>): Pair<FloatArray, Boolean> {
        if (samples.isEmpty()) return FloatArray(3) to false
        val m = FloatArray(3)
        for (s in samples) for (k in 0..2) m[k] += s[k]
        for (k in 0..2) m[k] /= samples.size
        var still = true
        for (k in 0..2) {
            var v = 0f
            for (s in samples) v += (s[k] - m[k]) * (s[k] - m[k])
            if (sqrt(v / samples.size) > MAX_STILL_STD) still = false
        }
        return m to still
    }
}
