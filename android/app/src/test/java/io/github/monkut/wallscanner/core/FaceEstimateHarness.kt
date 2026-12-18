package io.github.monkut.wallscanner.core

import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * Prints the faces (#74) the Wall map form would estimate from every capture pulled into the repo's git-ignored
 * `captures/` directory (`HARNESS_ONLY` = one capture id). A run with no pulled captures passes without doing
 * anything. One `FACES` line per face with `./gradlew … --tests '*FaceEstimateHarness' -i`.
 */
class FaceEstimateHarness {
    @Test
    fun estimatePulledCaptures() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "captures") }.firstOrNull { it.isDirectory } ?: return
        val only = System.getenv("HARNESS_ONLY")
        val captures = root.listFiles { f -> File(f, "points.ply").isFile && File(f, "frames.json").isFile && (only == null || f.name == only) }?.sortedBy { it.name } ?: return
        for (dir in captures) {
            val cloud = File(dir, "points.ply").inputStream().use { PlyReader.read(it) }
            val cameras = Regex(""""worldFromCamera":\{"r":\[[^\]]*\],"t":\[([^\]]*)\]""")
                .findAll(File(dir, "frames.json").readText())
                .map { m -> m.groupValues[1].split(',').map { it.trim().toFloat() }.toFloatArray() }
                .toList()
            val surface = SceneBuilder.surface(cloud, cameras)?.second
            if (surface == null) { println("FACES ${dir.name} no wall plane"); continue }
            for (f in FaceEstimate.of(cloud, surface)) {
                println(String.format(Locale.US, "FACES %s %s tilt %+.1f° turn %+.1f° %.2f × %.2f m", dir.name, f.name, f.tilt, f.turn, f.width, f.height))
            }
        }
    }
}
