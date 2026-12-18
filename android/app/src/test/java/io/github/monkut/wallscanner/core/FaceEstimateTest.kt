package io.github.monkut.wallscanner.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** A wall's faces from a scan (#74), the phone-flat tilt, and the confirmed wall map that keeps them. */
class FaceEstimateTest {
    /** A vertical panel 3 m wide (x −1.5..1.5) and 2 m tall (y −1..1, z = 0) whose top, 1.5 m along its slope, overhangs by [deg]. */
    private fun overhang(deg: Double, noise: Float = 0.004f): VoxelCloud {
        val r = Math.toRadians(deg)
        val rnd = Random(3)
        val pts = ArrayList<Float>()
        var x = -1.5f
        while (x <= 1.5f) {
            var s = -1f
            while (s <= 2.5f) {
                val n = (rnd.nextFloat() - 0.5f) * 2 * noise
                if (s <= 1f) { pts += x; pts += s; pts += n }
                // Overhang: the top leans toward the climber (+z).
                else { val t = s - 1f; pts += x; pts += (1 + t * cos(r)).toFloat(); pts += (t * sin(r)).toFloat() + n }
                s += 0.01f
            }
            x += 0.01f
        }
        val count = pts.size / 3
        return VoxelCloud(count, pts.toFloatArray(), ByteArray(count * 3) { 120.toByte() }, IntArray(count) { 3 })
    }

    @Test
    fun aVerticalWallWithAnOverhangingTopGivesTwoFacesWithTheirTiltAndSize() {
        val cloud = overhang(30.0)
        val surface = Facets.find(cloud, WallFrame(Plane(0f, 0f, 0f, 0f, 0f, 1f))).surface
        val faces = FaceEstimate.of(cloud, surface)
        assertEquals(2, faces.size)
        assertEquals(0f, faces[0].tilt, 1f)
        assertEquals(30f, faces[1].tilt, 1.5f)
        assertEquals(0f, faces[1].turn, 1f)
        // The stray-point crop is given back: an evenly scanned 3 m panel reads 3 m, not 2% short.
        assertEquals(3f, faces[0].width, 0.03f)
        assertEquals(3f, faces[1].width, 0.03f)
        // 2 m vertical + 1.5 m along the overhang; the seam splits them within a few cm.
        assertEquals(2f, faces[0].height, 0.1f)
        assertEquals(1.5f, faces[1].height, 0.1f)
        assertEquals("Face 2", faces[1].name)
    }

    @Test
    fun aRoofIsMeasuredAcrossTheWallAndOutFromIt() {
        // Wall facing ARCore +X (where WallFrame's roof fallback, world Z, runs across the wall); a flat roof 3 m wide
        // (z −1.5..1.5) and 1.2 m deep (x 0..1.2) at y = 3, facing down.
        val wall = Plane(0f, 0f, 0f, 1f, 0f, 0f)
        val roof = Plane(0f, 3f, 0f, 0f, -1f, 0f)
        val a = FaceEstimate.sizeAxes(roof, wall)
        // Height (along) runs out from the wall (±x), width across it (±z).
        assertEquals(1f, kotlin.math.abs(a[3]), 1e-4f)
        assertEquals(1f, kotlin.math.abs(a[2]), 1e-4f)
        assertEquals(90f, FaceEstimate.tilt(roof), 1e-3f)
        assertEquals(0f, FaceEstimate.turn(wall, roof), 0f)
        // A vertical wall keeps height along world up.
        val v = FaceEstimate.sizeAxes(wall, wall)
        assertEquals(1f, v[4], 1e-4f)
    }

    @Test
    fun tiltIsPositiveForAnOverhangAndTurnCountsCounterclockwiseFromAbove() {
        val r = Math.toRadians(20.0)
        // Overhang: the normal toward the climber points down.
        assertEquals(20f, FaceEstimate.tilt(Plane(0f, 0f, 0f, 0f, -sin(r).toFloat(), cos(r).toFloat())), 1e-3f)
        assertEquals(-20f, FaceEstimate.tilt(Plane(0f, 0f, 0f, 0f, sin(r).toFloat(), cos(r).toFloat())), 1e-3f)
        val front = Plane(0f, 0f, 0f, 0f, 0f, 1f)
        assertEquals(90f, FaceEstimate.turn(front, Plane(0f, 0f, 0f, 1f, 0f, 0f)), 1e-3f)
        assertEquals(-90f, FaceEstimate.turn(front, Plane(0f, 0f, 0f, -1f, 0f, 0f)), 1e-3f)
    }

    @Test
    fun thePhoneFlatOnAnOverhangReadsItsTiltAndTheCalibrationRemovesTheZOffset() {
        val g = 9.80665f
        val r = Math.toRadians(25.0)
        // Screen on a 25° overhang, phone upright: gravity's reaction has +z (out of the screen = into the wall, which leans up).
        val ay = (g * cos(r)).toFloat(); val az = (g * sin(r)).toFloat()
        assertEquals(25f, Inclinometer.tilt(0f, ay, az), 1e-3f)
        val bias = 0.05f // ≈ 0.3°
        assertEquals(25f, Inclinometer.tilt(0f, ay, az + bias, Inclinometer.calibrate(g * 0.99f + bias, -g * 0.99f + bias)!!), 1e-3f)
        // Two readings without turning the phone over, a surface too steep, or an offset no sensor has: no calibration.
        assertNull(Inclinometer.calibrate(g, g))
        assertNull(Inclinometer.calibrate(g * 0.7f, -g * 0.7f))
        assertNull(Inclinometer.calibrate(g + 1.5f, -g + 1.5f))
        val (m, still) = Inclinometer.mean(List(100) { floatArrayOf(0f, ay + (it % 2) * 0.01f, az) })
        assertTrue(still)
        assertEquals(az, m[2], 1e-4f)
        assertFalse(Inclinometer.mean(List(100) { floatArrayOf(0f, ay + (it % 2) * 0.5f, az) }).second)
    }

    @Test
    fun aConfirmedMeasurementKeepsItsFacesThroughJson() {
        val faces = listOf(WallFace("Base", 0f, 0f, 4.55f, 1.82f), WallFace("Roof", 42.34f, -12.06f, 4.55f, 1.234f, tiltMeasured = true))
        val m = WallMeasurement.EMPTY.withFaces(faces, "2026-12-17T10:00:00+09:00", "20261217-095500").confirm("2026-12-17T12:00:00+09:00")
        assertTrue(m.valid)
        val back = WallMeasurement.fromJson(JSONObject(m.toJson().toString()))
        assertTrue(back.confirmed)
        assertEquals("20261217-095500", back.source)
        assertEquals(2, back.faces.size)
        assertEquals("Roof", back.faces[1].name)
        assertEquals(42.3f, back.faces[1].tilt, 1e-4f)
        assertEquals(-12.1f, back.faces[1].turn, 1e-4f)
        assertEquals(1.234f, back.faces[1].height, 1e-6f)
        assertTrue(back.faces[1].tiltMeasured)
        assertFalse(back.faces[0].tiltMeasured)
        // A draft is not confirmed; a face past the form's ranges makes it invalid; a turned face is a side wall.
        assertNull(WallMeasurement.fromJson(JSONObject(WallMeasurement.EMPTY.withFaces(faces, "t").toJson().toString())).confirmedAt)
        assertFalse(WallMeasurement(listOf(WallFace("Roof", 95f, 0f, 1f, 1f))).valid)
        assertTrue(WallFace("Side", 0f, 76f, 3f, 3f).side)
        assertFalse(WallFace("Kick", 20f, -12f, 3f, 1f).side)
    }
}
