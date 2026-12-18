package io.github.monkut.wallscanner.io

import android.content.Context
import io.github.monkut.wallscanner.core.FaceEstimate
import io.github.monkut.wallscanner.core.PlyReader
import io.github.monkut.wallscanner.core.SceneBuilder
import io.github.monkut.wallscanner.core.WallFace
import io.github.monkut.wallscanner.core.WallMap
import io.github.monkut.wallscanner.core.WallMeasurement
import org.json.JSONObject
import java.io.File

/**
 * A gym wall's model on disk, `files/walls/<wallId>/wall.json` (`{ version, map?, measurement? }`): the
 * hand-entered [WallMap] (#8 phase 4) and the measured [WallMeasurement] (#74), each written without touching the
 * other. Measurement scans live beside it in `scans/<timestamp>/` (a capture's files: points.ply, frames.json,
 * scan.log), out of the captures list and the logbook. Removed with the wall ([LocationStore.removeWall]).
 */
object WallStore {
    const val FILE = "wall.json"
    private const val VERSION = 1

    fun dir(context: Context, wallId: String): File = File(File(context.filesDir, "walls"), wallId)

    /** Where the wall's measurement scans are kept. */
    fun scansDir(context: Context, wallId: String): File = File(dir(context, wallId), "scans")

    /** The wall's map, or null when none has been set up (or the file is unreadable). */
    fun readMap(context: Context, wallId: String): WallMap? =
        runCatching { read(context, wallId)?.optJSONObject("map")?.let(WallMap::fromJson) }.getOrNull()

    fun writeMap(context: Context, wallId: String, map: WallMap) = write(context, wallId, "map", map.toJson())

    /** The wall's measurement, or null when it has never been measured (or the file is unreadable). */
    fun readMeasurement(context: Context, wallId: String): WallMeasurement? =
        runCatching { read(context, wallId)?.optJSONObject("measurement")?.let(WallMeasurement::fromJson) }.getOrNull()

    /** Refuses to overwrite a confirmed measurement: a changed wall is deleted and registered again. */
    fun writeMeasurement(context: Context, wallId: String, measurement: WallMeasurement): Boolean {
        if (readMeasurement(context, wallId)?.confirmed == true) return false
        write(context, wallId, "measurement", measurement.toJson())
        return true
    }

    /** The wall's measurement scans with a point cloud, newest first. */
    fun scans(context: Context, wallId: String): List<File> =
        scansDir(context, wallId).listFiles { f -> File(f, CaptureStore.PLY_FILE).exists() }?.sortedByDescending { it.name } ?: emptyList()

    /** The wall's faces as measurement scan [dir] saw them ([FaceEstimate]); null without a wall plane. Call off the main thread. */
    fun estimateFaces(dir: File, name: (Int) -> String): List<WallFace>? {
        val cloud = File(dir, CaptureStore.PLY_FILE).takeIf { it.exists() }?.inputStream()?.use { PlyReader.read(it) } ?: return null
        val surface = SceneBuilder.surface(cloud, CaptureStore.readCameraPositions(dir))?.second ?: return null
        return FaceEstimate.of(cloud, surface, name)
    }

    fun remove(context: Context, wallId: String) {
        dir(context, wallId).deleteRecursively()
    }

    private fun read(context: Context, wallId: String): JSONObject? {
        val file = File(dir(context, wallId), FILE)
        if (!file.exists()) return null
        return runCatching { JSONObject(file.readText()) }.getOrNull()
    }

    private fun write(context: Context, wallId: String, key: String, value: JSONObject) {
        val dir = dir(context, wallId).apply { mkdirs() }
        val o = read(context, wallId) ?: JSONObject()
        // Written whole, then renamed over the old file: a kill mid-write leaves the old file, never half of one
        // (an unreadable file would read as "no map, not confirmed" and lose the other key on the next write).
        val tmp = File(dir, "$FILE.tmp")
        tmp.writeText(o.put("version", VERSION).put(key, value).toString(2))
        if (!tmp.renameTo(File(dir, FILE))) error("could not replace ${File(dir, FILE)}")
    }
}
