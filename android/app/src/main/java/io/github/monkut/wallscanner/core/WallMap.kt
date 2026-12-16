package io.github.monkut.wallscanner.core

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.ceil
import kotlin.math.roundToInt

/** How the T-nut holes sit on a sheet: rows aligned, or every other row shifted by half a pitch. */
enum class TNutPattern(val id: String) {
    SQUARE("square"), STAGGERED("staggered");

    companion object {
        fun fromId(id: String?): TNutPattern = entries.firstOrNull { it.id == id } ?: SQUARE
    }
}

/**
 * One planar face of a wall (#74): a panel between folds. [tilt] is degrees from vertical (+ overhang, − slab),
 * [turn] the degrees the face's normal turns about the vertical from the first face's (counterclockwise seen from
 * above), [width] across and [height] along its slope, in metres. Estimated from a scan, then edited by hand.
 */
class WallFace(val name: String, val tilt: Float, val turn: Float, val width: Float, val height: Float) {
    val valid: Boolean get() = name.isNotBlank() && tilt in TILT_RANGE && turn in TURN_RANGE && width in SIZE_RANGE && height in SIZE_RANGE

    fun toJson(): JSONObject = JSONObject().put("name", name)
        .put("tilt", deci(tilt)).put("turn", deci(turn))
        .put("width", WallMap.mm(width)).put("height", WallMap.mm(height))

    companion object {
        val TILT_RANGE = -89f..89f
        val TURN_RANGE = -180f..180f
        /** A face can be a narrow strip between two folds. */
        val SIZE_RANGE = 0.1f..30f

        /** Angles are stored to a tenth of a degree. */
        private fun deci(v: Float): Double = (v * 10).roundToInt() / 10.0

        fun fromJson(o: JSONObject): WallFace = WallFace(
            o.optString("name"), o.optDouble("tilt", 0.0).toFloat(), o.optDouble("turn", 0.0).toFloat(),
            o.getDouble("width").toFloat(), o.getDouble("height").toFloat(),
        )
    }
}

/** One plywood sheet of the map: its rectangle in wall metres, cut to the wall. */
class Sheet(val u0: Float, val v0: Float, val u1: Float, val v1: Float)

/**
 * A gym wall's map, entered by hand (#8 phase 4): its size, the plywood sheets it is built from and the T-nut
 * lattice on each sheet. Wall coordinates are metres from the wall's bottom-left corner, u across and v up.
 * Sheets tile from that corner, [sheetWidth] × [sheetHeight] as mounted (a 910 × 1820 sheet standing is 0.91
 * wide; lying, 1.82), and the lattice repeats per sheet: the first hole [offsetU] across and [offsetV] up from
 * the sheet's bottom-left corner, then every [pitch]; a [TNutPattern.STAGGERED] sheet shifts every other row by
 * half a pitch. The holes are not extractable from the scan images (#8). [faces] are the wall's panels with their
 * angle and size (#74); a map with [confirmedAt] set is confirmed and locked: a wall that changes is deleted and
 * registered again.
 */
class WallMap(
    val width: Float,
    val height: Float,
    val sheetWidth: Float,
    val sheetHeight: Float,
    val pitch: Float,
    val pattern: TNutPattern,
    val offsetU: Float,
    val offsetV: Float,
    val faces: List<WallFace> = emptyList(),
    /** When the climber confirmed the map (ISO time, JST); null while it can still be edited. */
    val confirmedAt: String? = null,
) {
    val confirmed: Boolean get() = confirmedAt != null

    val columns: Int get() = ceil(width / sheetWidth - EPS).toInt()
    val rows: Int get() = ceil(height / sheetHeight - EPS).toInt()

    val valid: Boolean
        get() = width in SIZE_RANGE && height in SIZE_RANGE && sheetWidth > 0f && sheetHeight > 0f &&
            pitch in PITCH_RANGE && offsetU in 0f..pitch && offsetV in 0f..pitch && faces.all { it.valid }

    /** The sheets row by row from the bottom-left corner, the last column and row cut to the wall. */
    fun sheets(): List<Sheet> = (0 until rows).flatMap { r ->
        (0 until columns).map { c ->
            Sheet(c * sheetWidth, r * sheetHeight, minOf((c + 1) * sheetWidth, width), minOf((r + 1) * sheetHeight, height))
        }
    }

    /** Every T-nut hole on the wall as (u, v), sheet by sheet, bottom row first. */
    fun holes(): List<FloatArray> {
        val out = ArrayList<FloatArray>()
        for (s in sheets()) {
            var row = 0
            var v = s.v0 + offsetV
            while (v < s.v1 - EPS) {
                var u = s.u0 + offsetU + if (pattern == TNutPattern.STAGGERED && row % 2 == 1) pitch / 2 else 0f
                while (u < s.u1 - EPS) {
                    out.add(floatArrayOf(u, v))
                    u += pitch
                }
                v += pitch
                row++
            }
        }
        return out
    }

    fun toJson(): JSONObject = JSONObject()
        .put("width", mm(width)).put("height", mm(height))
        .put("sheetWidth", mm(sheetWidth)).put("sheetHeight", mm(sheetHeight))
        .put("pitch", mm(pitch)).put("pattern", pattern.id)
        .put("offsetU", mm(offsetU)).put("offsetV", mm(offsetV))
        .apply { if (faces.isNotEmpty()) put("faces", JSONArray(faces.map { it.toJson() })) }
        .apply { if (confirmedAt != null) put("confirmedAt", confirmedAt) }

    /** The same map with [faces]. */
    fun withFaces(faces: List<WallFace>) = WallMap(width, height, sheetWidth, sheetHeight, pitch, pattern, offsetU, offsetV, faces, confirmedAt)

    /** The same map, confirmed (locked) at [at]. */
    fun confirm(at: String) = WallMap(width, height, sheetWidth, sheetHeight, pitch, pattern, offsetU, offsetV, faces, at)

    companion object {
        private const val EPS = 1e-4f
        val SIZE_RANGE = 0.5f..30f
        val PITCH_RANGE = 0.05f..0.5f

        /** Sheet sizes as (short side, long side) in metres: the JIS 3 × 6 shaku sheet and the 4 × 8 ft sheet. */
        val SHEET_JIS = 0.91f to 1.82f
        val SHEET_4X8 = 1.22f to 2.44f

        /** What a new map's form starts from: JIS sheets standing, a 20 cm square grid, first hole 10 cm in. */
        val DEFAULT = WallMap(4f, 4f, SHEET_JIS.first, SHEET_JIS.second, 0.2f, TNutPattern.SQUARE, 0.1f, 0.1f)

        /** Stored to the millimetre. */
        internal fun mm(v: Float): Double = (v * 1000).roundToInt() / 1000.0

        fun fromJson(o: JSONObject): WallMap = WallMap(
            o.getDouble("width").toFloat(), o.getDouble("height").toFloat(),
            o.getDouble("sheetWidth").toFloat(), o.getDouble("sheetHeight").toFloat(),
            o.getDouble("pitch").toFloat(), TNutPattern.fromId(o.optString("pattern")),
            o.optDouble("offsetU", 0.0).toFloat(), o.optDouble("offsetV", 0.0).toFloat(),
            o.optJSONArray("faces")?.let { arr -> (0 until arr.length()).map { WallFace.fromJson(arr.getJSONObject(it)) } } ?: emptyList(),
            o.optString("confirmedAt").takeIf { it.isNotEmpty() },
        )
    }
}
