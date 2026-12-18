package io.github.monkut.wallscanner.core

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2

/**
 * A wall's faces estimated from one scan (#74), for the climber to edit and confirm. Each face of the scan's
 * [WallSurface] gives its tilt (its normal against ARCore gravity, world +Y), its turn from the main face (the scan's primary plane) about
 * the vertical, and its size: the extent of the points it owns on its surface along [sizeAxes], trimmed of the
 * stray [CROP] at each edge. Holds and clutter stand off the surface and are left out by [SURFACE_BAND].
 * Faces come bottom to top, side walls last. The size carries ARCore's scale error (a few %) and covers only what the scan saw:
 * hence the edit.
 */
object FaceEstimate {
    const val SURFACE_BAND = 0.05f
    const val CROP = 0.01f
    /** A face with fewer surface points is a sliver, not a panel. */
    const val MIN_POINTS = 500

    fun of(cloud: VoxelCloud, surface: WallSurface, name: (Int) -> String = { "Face ${it + 1}" }): List<WallFace> {
        val n = surface.faces.size
        val axes = surface.faces.map { sizeAxes(it.plane, surface.primary.plane) }
        val us = Array(n) { FloatArray(cloud.count) }
        val vs = Array(n) { FloatArray(cloud.count) }
        val counts = IntArray(n)
        val sumY = DoubleArray(n)
        val out = FloatArray(4)
        val xyz = cloud.xyz
        for (i in 0 until cloud.count) {
            val x = xyz[i * 3]; val y = xyz[i * 3 + 1]; val z = xyz[i * 3 + 2]
            surface.project(x, y, z, out)
            if (out[2] < -SURFACE_BAND || out[2] > SURFACE_BAND) continue
            val f = out[3].toInt()
            val a = axes[f]
            us[f][counts[f]] = a[0] * x + a[1] * y + a[2] * z
            vs[f][counts[f]] = a[3] * x + a[4] * y + a[5] * z
            counts[f]++
            sumY[f] += y
        }
        val first = surface.primary.plane
        // Bottom to top (mean height of each face's surface points), the order the wall's profile chains them in; side walls after.
        return (0 until n).filter { counts[it] >= MIN_POINTS }
            .sortedWith(compareBy({ abs(turn(first, surface.faces[it].plane)) > WallFace.SIDE_TURN }, { sumY[it] / counts[it] }))
            .mapIndexed { k, f ->
                val p = surface.faces[f].plane
                WallFace(name(k), tilt(p).coerceIn(WallFace.TILT_RANGE), turn(first, p), span(us[f], counts[f]), span(vs[f], counts[f]))
            }
    }

    /**
     * The directions a face's width and height are measured along, as (across x, y, z, along x, y, z): height runs
     * up the face's slope (world up projected into it). On a roof, where that projection vanishes, it runs away from
     * the wall instead ([primary]'s normal projected into the face), so a roof's height is its depth out from the wall;
     * WallFrame's fallback (world Z) has nothing to do with the wall's direction.
     */
    fun sizeAxes(face: Plane, primary: Plane): FloatArray {
        fun inPlane(x: Float, y: Float, z: Float): FloatArray {
            val d = x * face.nx + y * face.ny + z * face.nz
            return floatArrayOf(x - d * face.nx, y - d * face.ny, z - d * face.nz)
        }
        var h = inPlane(0f, 1f, 0f)
        if (norm(h) < ROOF_UP) h = inPlane(primary.nx, primary.ny, primary.nz)
        val l = norm(h)
        h = floatArrayOf(h[0] / l, h[1] / l, h[2] / l)
        // across = along × normal: a unit vector in the plane, perpendicular to the height direction.
        val w = floatArrayOf(h[1] * face.nz - h[2] * face.ny, h[2] * face.nx - h[0] * face.nz, h[0] * face.ny - h[1] * face.nx)
        return floatArrayOf(w[0], w[1], w[2], h[0], h[1], h[2])
    }

    /** World up projected into a face shorter than this (the face is within ~6° of horizontal): measure it as a roof. */
    private const val ROOF_UP = 0.1f

    private fun norm(v: FloatArray): Float = kotlin.math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])

    /** Degrees from vertical of a plane whose normal faces the climber: + overhang (the normal points down), − slab. */
    fun tilt(p: Plane): Float = Math.toDegrees(asin((-p.ny).coerceIn(-1f, 1f).toDouble())).toFloat()

    /**
     * Degrees [p]'s normal turns about the vertical from [from]'s, counterclockwise seen from above, in −180..180;
     * 0 for a roof (a normal within ~6° of straight down has no direction worth reporting).
     */
    fun turn(from: Plane, p: Plane): Float {
        if (kotlin.math.hypot(p.nx, p.nz) < ROOF_UP) return 0f
        val a = atan2(from.nx.toDouble(), from.nz.toDouble())
        val b = atan2(p.nx.toDouble(), p.nz.toDouble())
        var d = Math.toDegrees(b - a)
        while (d > 180) d -= 360
        while (d < -180) d += 360
        return d.toFloat()
    }

    private fun span(values: FloatArray, count: Int): Float {
        val sorted = values.copyOf(count).also { it.sort() }
        val lo = (count * CROP).toInt()
        // The crop also takes its share of an evenly scanned panel's own edges: given back, or every size reads 2% short.
        return (sorted[count - 1 - lo] - sorted[lo]) / (1 - 2 * CROP)
    }
}
