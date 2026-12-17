package io.github.monkut.wallscanner.measure

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import io.github.monkut.wallscanner.Labels
import io.github.monkut.wallscanner.R
import io.github.monkut.wallscanner.TiltMeter
import io.github.monkut.wallscanner.core.WallFace
import io.github.monkut.wallscanner.core.WallMeasurement
import io.github.monkut.wallscanner.io.CaptureStore
import io.github.monkut.wallscanner.io.LocationStore
import io.github.monkut.wallscanner.io.WallStore
import io.github.monkut.wallscanner.scan.ScanActivity
import java.io.File
import kotlin.concurrent.thread

/**
 * Measure wall (#74): a gym wall's faces, its own input apart from route scans. The side profile shows which face is
 * which (tap a face in the list to highlight and edit it); faces come from a measurement scan, an earlier scan of the
 * wall, or by hand, and every edit is saved as the draft at once. Confirm locks the wall: the screen then only shows
 * it, and a wall that changes is deleted and registered again.
 */
class WallMeasureActivity : AppCompatActivity() {
    private lateinit var locationId: String
    private lateinit var wallId: String
    private var measurement = WallMeasurement.EMPTY
    private lateinit var profile: WallProfileView
    private lateinit var tiltMeter: TiltMeter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_wall_measure)
        locationId = intent.getStringExtra(EXTRA_LOCATION) ?: ""
        wallId = intent.getStringExtra(EXTRA_WALL) ?: run { finish(); return }
        profile = findViewById(R.id.profile)
        tiltMeter = TiltMeter(this)
        findViewById<View>(R.id.btnScanMeasure).setOnClickListener { handleScan() }
        findViewById<View>(R.id.btnEarlierScan).setOnClickListener { handleEarlierScan() }
        findViewById<View>(R.id.btnAddFace).setOnClickListener { handleEditFace(-1) }
        findViewById<View>(R.id.btnConfirm).setOnClickListener { handleConfirm() }
    }

    override fun onResume() {
        super.onResume()
        measurement = WallStore.readMeasurement(this, wallId) ?: WallMeasurement.EMPTY
        bind()
    }

    private fun bind() {
        val location = LocationStore.get(this, locationId)
        val wall = location.wall(wallId)
        findViewById<TextView>(R.id.wallTitle).text = wall?.name ?: getString(R.string.measure_wall)
        val faces = measurement.faces
        findViewById<TextView>(R.id.wallMeta).text = Labels.join(
            this, location.name,
            if (faces.isEmpty()) getString(R.string.measure_not_measured) else resources.getQuantityString(R.plurals.wall_faces_count, faces.size, faces.size),
            if (measurement.confirmed) getString(R.string.wall_map_confirmed) else if (faces.isEmpty()) "" else getString(R.string.measure_draft),
        )
        profile.faces = faces
        profile.selected = -1
        val sides = faces.filter { it.side }.joinToString { it.name }
        findViewById<TextView>(R.id.profileHint).text =
            if (sides.isEmpty()) getString(R.string.measure_profile_hint) else getString(R.string.measure_profile_hint_sides, sides)
        val list = findViewById<ViewGroup>(R.id.faceList)
        list.removeAllViews()
        if (faces.isEmpty()) {
            list.addView(TextView(this).apply {
                setText(R.string.measure_empty)
                setTextColor(ContextCompat.getColor(this@WallMeasureActivity, R.color.dust))
                setPadding(0, 16, 0, 16)
            })
        }
        faces.forEachIndexed { i, f ->
            val row = LayoutInflater.from(this).inflate(R.layout.item_measure_face, list, false)
            row.findViewById<TextView>(R.id.faceTitle).text = f.name
            row.findViewById<TextView>(R.id.faceDetail).text = Labels.join(
                this, Labels.tilt(this, f.tilt),
                getString(R.string.measure_face_size, Labels.metres(f.width), Labels.metres(f.height)),
                if (f.side) getString(R.string.measure_face_turn, Labels.degrees(f.turn)) else "",
                getString(if (f.tiltMeasured) R.string.measure_tilt_by_phone else R.string.measure_tilt_by_scan),
            )
            if (measurement.confirmed) row.isClickable = false
            else row.setOnClickListener { handleEditFace(i) }
            list.addView(row)
        }
        val locked = measurement.confirmed
        findViewById<View>(R.id.editButtons).visibility = if (locked) View.GONE else View.VISIBLE
        findViewById<View>(R.id.btnConfirm).apply { visibility = if (locked) View.GONE else View.VISIBLE; isEnabled = faces.isNotEmpty() }
        findViewById<TextView>(R.id.lockedText).apply {
            visibility = if (locked) View.VISIBLE else View.GONE
            text = getString(R.string.wall_map_locked, Labels.isoDateTime(this@WallMeasureActivity, measurement.confirmedAt ?: ""))
        }
    }

    /** Saves [faces] as the draft (an estimate names its [source] scan) and redraws. */
    private fun save(faces: List<WallFace>, source: String = measurement.source) {
        val next = measurement.withFaces(faces, CaptureStore.nowIso(), source)
        if (!WallStore.writeMeasurement(this, wallId, next)) {
            Toast.makeText(this, R.string.measure_locked, Toast.LENGTH_LONG).show()
            return
        }
        measurement = next
        bind()
    }

    /** [then] at once when there are no faces to lose, else after the climber agrees to replace them. */
    private fun confirmReplace(then: () -> Unit) {
        if (measurement.faces.isEmpty()) { then(); return }
        AlertDialog.Builder(this)
            .setMessage(R.string.measure_replace)
            .setPositiveButton(R.string.measure_replace_yes) { _, _ -> then() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** A new measurement scan of this wall; its Finish opens this screen again with the new faces. */
    private fun handleScan() = confirmReplace {
        startActivity(
            Intent(this, ScanActivity::class.java)
                .putExtra(ScanActivity.EXTRA_MEASURE, true)
                .putExtra(ScanActivity.EXTRA_LOCATION, locationId)
                .putExtra(ScanActivity.EXTRA_WALL, wallId)
        )
        finish()
    }

    /** Faces from an earlier scan of the wall: its measurement scans and its route scans that did not drift. */
    private fun handleEarlierScan() {
        val busy = AlertDialog.Builder(this).setMessage(R.string.finding_wall_scans).setCancelable(false).show()
        thread(name = "wall-scans") {
            val scans = runCatching { CaptureStore.wallScans(this, wallId) }.getOrDefault(emptyList())
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                busy.dismiss()
                if (scans.isEmpty()) {
                    Toast.makeText(this, R.string.measure_no_scans, Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                val measured = WallStore.scansDir(this, wallId)
                val labels = scans.map {
                    getString(if (it.parentFile == measured) R.string.measure_scan_kind_measure else R.string.measure_scan_kind_route, Labels.captureDate(this, it.name))
                }
                var index = 0
                AlertDialog.Builder(this)
                    .setTitle(R.string.estimate_faces_pick)
                    .setSingleChoiceItems(labels.toTypedArray(), index) { _, which -> index = which }
                    .setPositiveButton(R.string.estimate_faces) { _, _ -> confirmReplace { estimate(scans[index]) } }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }
    }

    private fun estimate(dir: File) {
        val busy = AlertDialog.Builder(this).setMessage(R.string.estimating_faces).setCancelable(false).show()
        thread(name = "estimate-faces") {
            val faces = runCatching { CaptureStore.estimateFaces(dir) { getString(R.string.face_default_name, it + 1) } }.getOrNull()
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                busy.dismiss()
                if (faces.isNullOrEmpty()) {
                    Toast.makeText(this, R.string.estimate_faces_failed, Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                save(faces, dir.name)
                Toast.makeText(this, getString(R.string.estimate_faces_done, faces.size, Labels.captureDate(this, dir.name)), Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Edit face [index] (−1: a new face at the top); Measure tilt reads it with the phone flat on the panel. */
    private fun handleEditFace(index: Int) {
        val face = measurement.faces.getOrNull(index)
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_face, null)
        val name = view.findViewById<EditText>(R.id.faceName)
        val tilt = view.findViewById<EditText>(R.id.faceTilt)
        val turn = view.findViewById<EditText>(R.id.faceTurn)
        val width = view.findViewById<EditText>(R.id.faceWidth)
        val height = view.findViewById<EditText>(R.id.faceHeight)
        // The tilt counts as the phone's reading while the field still holds that reading.
        var measuredText: String? = face?.takeIf { it.tiltMeasured }?.let { Labels.degrees(it.tilt) }
        name.setText(face?.name ?: getString(R.string.face_default_name, measurement.faces.size + 1))
        if (face != null) {
            tilt.setText(Labels.degrees(face.tilt))
            turn.setText(Labels.degrees(face.turn))
            width.setText(Labels.metres(face.width))
            height.setText(Labels.metres(face.height))
        }
        view.findViewById<View>(R.id.btnMeasureTilt).apply {
            isEnabled = tiltMeter.available
            setOnClickListener { tiltMeter.measure { measuredText = Labels.degrees(it); tilt.setText(measuredText) } }
        }
        profile.selected = index
        val builder = AlertDialog.Builder(this)
            .setTitle(if (face == null) R.string.add_face else R.string.edit_face)
            .setView(view)
            .setPositiveButton(R.string.save, null)
            .setNegativeButton(android.R.string.cancel, null)
        if (face != null) builder.setNeutralButton(R.string.remove_face) { _, _ -> save(measurement.faces.filterIndexed { i, _ -> i != index }) }
        val dialog = builder.show()
        dialog.setOnDismissListener { profile.selected = -1 }
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setTextColor(ContextCompat.getColor(this, R.color.danger))
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val edited = WallFace(
                name.text.toString().trim(),
                number(tilt) ?: Float.NaN, number(turn) ?: 0f, number(width) ?: Float.NaN, number(height) ?: Float.NaN, tilt.text.toString().trim() == measuredText,
            )
            if (!edited.valid) {
                Toast.makeText(this, R.string.face_invalid, Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            save(if (face == null) measurement.faces + edited else measurement.faces.mapIndexed { i, f -> if (i == index) edited else f })
            dialog.dismiss()
        }
    }

    private fun handleConfirm() {
        if (measurement.faces.isEmpty() || !measurement.valid) return
        val wallName = LocationStore.get(this, locationId).wall(wallId)?.name ?: ""
        AlertDialog.Builder(this)
            .setTitle(R.string.wall_map_confirm)
            .setMessage(getString(R.string.wall_map_confirm_message, wallName))
            .setPositiveButton(R.string.wall_map_confirm) { _, _ ->
                val confirmed = measurement.confirm(CaptureStore.nowIso())
                if (WallStore.writeMeasurement(this, wallId, confirmed)) measurement = confirmed
                bind()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** The field's number ("4.2", "4,2", "-12"), null when blank or not one. */
    private fun number(field: EditText): Float? = field.text.toString().trim().replace(',', '.').toFloatOrNull()

    companion object {
        private const val EXTRA_LOCATION = "location"
        private const val EXTRA_WALL = "wall"

        fun intent(context: Context, locationId: String, wallId: String): Intent =
            Intent(context, WallMeasureActivity::class.java).putExtra(EXTRA_LOCATION, locationId).putExtra(EXTRA_WALL, wallId)
    }
}
