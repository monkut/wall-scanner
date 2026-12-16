package io.github.monkut.wallscanner.core

import kotlin.math.asin
import kotlin.math.atan2

/**
 * A wall's faces estimated from one scan (#74), for the climber to edit and confirm. Each face of the scan's
 * [WallSurface] gives its tilt (its normal against ARCore gravity, world +Y), its turn from the first face about
 * the vertical, and its size: the extent, in the face's own (u, v), of the points it owns on its surface, trimmed
 * of the stray [CROP] at each edge. Holds and clutter stand off the surface and are left out by [SURFACE_BAND].
 * The size carries ARCore's scale error (a few %) and covers only what the scan saw: hence the edit.
 */
object FaceEstimate {
    const val SURFACE_BAND = 0.05f
    const val CROP = 0.01f
    /** A face with fewer surface points is a sliver, not a panel. */
    const val MIN_POINTS = 500

    fun of(cloud: VoxelCloud, surface: WallSurface, name: (Int) -> String = { "Face ${it + 1}" }): List<WallFace> {
        val n = surface.faces.size
        val us = Array(n) { FloatArray(cloud.count) }
        val vs = Array(n) { FloatArray(cloud.count) }
        val counts = IntArray(n)
        val out = FloatArray(4)
        val xyz = cloud.xyz
        for (i in 0 until cloud.count) {
            surface.project(xyz[i * 3], xyz[i * 3 + 1], xyz[i * 3 + 2], out)
            if (out[2] < -SURFACE_BAND || out[2] > SURFACE_BAND) continue
            val f = out[3].toInt()
            val face = surface.faces[f]
            us[f][counts[f]] = face.toLocalU(out[0], out[1])
            vs[f][counts[f]] = face.toLocalV(out[0], out[1])
            counts[f]++
        }
        val first = surface.primary.plane
        return (0 until n).filter { counts[it] >= MIN_POINTS }.mapIndexed { k, f ->
            val p = surface.faces[f].plane
            WallFace(name(k), tilt(p), turn(first, p), span(us[f], counts[f]), span(vs[f], counts[f]))
        }
    }

    /** Degrees from vertical of a plane whose normal faces the climber: + overhang (the normal points down), − slab. */
    fun tilt(p: Plane): Float = Math.toDegrees(asin((-p.ny).coerceIn(-1f, 1f).toDouble())).toFloat()

    /** Degrees [p]'s normal turns about the vertical from [from]'s, counterclockwise seen from above, in −180..180. */
    fun turn(from: Plane, p: Plane): Float {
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
        return sorted[count - 1 - lo] - sorted[lo]
    }
}
