package io.github.monkut.wallscanner.core

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * One planar face of a wall (#74): a panel between folds. [tilt] is degrees from vertical (+ overhang, − slab),
 * [turn] the degrees the face's normal turns about the vertical from the wall's main face's (counterclockwise seen from
 * above), [width] across and [height] along its slope, in metres. [tiltMeasured]: the tilt was read with the phone
 * flat on the panel (≈ 0.3°) rather than estimated from a scan.
 */
class WallFace(
    val name: String, val tilt: Float, val turn: Float, val width: Float, val height: Float, val tiltMeasured: Boolean = false,
) {
    val valid: Boolean get() = name.isNotBlank() && tilt in TILT_RANGE && turn in TURN_RANGE && width in SIZE_RANGE && height in SIZE_RANGE

    /** Faces turned further than this from the first are side walls (a corner), not part of its profile. */
    val side: Boolean get() = kotlin.math.abs(turn) > SIDE_TURN

    fun toJson(): JSONObject = JSONObject().put("name", name)
        .put("tilt", deci(tilt)).put("turn", deci(turn))
        .put("width", WallMap.mm(width)).put("height", WallMap.mm(height))
        .apply { if (tiltMeasured) put("tiltMeasured", true) }

    companion object {
        val TILT_RANGE = -89f..89f
        val TURN_RANGE = -180f..180f
        /** A face can be a narrow strip between two folds. */
        val SIZE_RANGE = 0.1f..30f
        const val SIDE_TURN = 30f

        /** Angles are stored to a tenth of a degree. */
        private fun deci(v: Float): Double = (v * 10).roundToInt() / 10.0

        fun fromJson(o: JSONObject): WallFace = WallFace(
            o.optString("name"), o.optDouble("tilt", 0.0).toFloat(), o.optDouble("turn", 0.0).toFloat(),
            o.getDouble("width").toFloat(), o.getDouble("height").toFloat(), o.optBoolean("tiltMeasured", false),
        )
    }
}

/**
 * A gym wall's measured shape (#74), its own input apart from route scans: the faces, bottom to top and left to
 * right as the climber lists them, from a measurement scan ([source], the scan's id) and hand edits. A measurement
 * with [confirmedAt] is locked: a wall that changes is deleted and registered again.
 */
class WallMeasurement(
    val faces: List<WallFace>,
    val source: String = "",
    /** When the faces were last estimated or edited (ISO time, JST). */
    val updatedAt: String = "",
    /** When the climber confirmed it (ISO time, JST); null while it can still be edited. */
    val confirmedAt: String? = null,
) {
    val confirmed: Boolean get() = confirmedAt != null
    val valid: Boolean get() = faces.all { it.valid }

    fun withFaces(faces: List<WallFace>, at: String, source: String = this.source) = WallMeasurement(faces, source, at, confirmedAt)

    fun confirm(at: String) = WallMeasurement(faces, source, updatedAt, at)

    fun toJson(): JSONObject = JSONObject()
        .put("faces", JSONArray(faces.map { it.toJson() }))
        .apply { if (source.isNotEmpty()) put("source", source) }
        .apply { if (updatedAt.isNotEmpty()) put("updatedAt", updatedAt) }
        .apply { if (confirmedAt != null) put("confirmedAt", confirmedAt) }

    companion object {
        val EMPTY = WallMeasurement(emptyList())

        fun fromJson(o: JSONObject): WallMeasurement = WallMeasurement(
            o.optJSONArray("faces")?.let { arr -> (0 until arr.length()).map { WallFace.fromJson(arr.getJSONObject(it)) } } ?: emptyList(),
            o.optString("source"), o.optString("updatedAt"),
            o.optString("confirmedAt").takeIf { it.isNotEmpty() },
        )
    }
}
