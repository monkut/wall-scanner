package io.github.monkut.wallscanner.measure

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import io.github.monkut.wallscanner.Labels
import io.github.monkut.wallscanner.R
import io.github.monkut.wallscanner.core.WallFace
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The wall seen from the side (#74), so the climber can tell which face is which: the faces that are not side
 * walls ([WallFace.side]) chained bottom to top from the floor, each at its tilt (an overhang leans right, toward
 * the climber) and as long as its height, a dot at each fold, each face labelled with its name and angle. The
 * [selected] face is drawn in the accent colour. The total vertical height is marked on the left.
 */
class WallProfileView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    var faces: List<WallFace> = emptyList()
        set(value) { field = value; invalidate() }
    var selected: Int = -1
        set(value) { field = value; invalidate() }

    private val density = resources.displayMetrics.density
    private val wall = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.chalk); strokeWidth = 4 * density; strokeCap = Paint.Cap.ROUND
    }
    private val accent = Paint(wall).apply { color = ContextCompat.getColor(context, R.color.tape) }
    private val floor = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ContextCompat.getColor(context, R.color.hairline); strokeWidth = 2 * density }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ContextCompat.getColor(context, R.color.dust); textSize = 12 * density }
    private val labelSelected = Paint(label).apply { color = ContextCompat.getColor(context, R.color.tape) }
    private val empty = Paint(label).apply { textAlign = Paint.Align.CENTER }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val chain = faces.withIndex().filter { !it.value.side }
        if (chain.isEmpty()) {
            canvas.drawText(context.getString(R.string.measure_profile_empty), width / 2f, height / 2f, empty)
            return
        }
        // Fold points in metres: x toward the climber, y up.
        val xs = FloatArray(chain.size + 1); val ys = FloatArray(chain.size + 1)
        chain.forEachIndexed { k, (_, f) ->
            val r = Math.toRadians(f.tilt.toDouble())
            xs[k + 1] = xs[k] + (f.height * sin(r)).toFloat()
            ys[k + 1] = ys[k] + (f.height * cos(r)).toFloat()
        }
        val minX = min(0f, xs.min()); val maxX = max(0f, xs.max()); val maxY = max(0.5f, ys.max())
        val pad = 16 * density
        val labelRoom = 120 * density // labels sit right of the faces
        val dimRoom = 48 * density    // the height mark sits left of the floor
        val spanX = max(maxX - minX, 0.5f)
        val scale = min((width - 2 * pad - labelRoom - dimRoom) / spanX, (height - 2 * pad) / maxY)
        val ox = pad + dimRoom - minX * scale
        val oy = height - pad
        fun px(x: Float) = ox + x * scale
        fun py(y: Float) = oy - y * scale
        canvas.drawLine(pad + dimRoom - 8 * density, oy, px(maxX) + labelRoom * 0.6f, oy, floor)
        // Total vertical height, left of the wall.
        val dimX = pad + dimRoom / 2
        canvas.drawLine(dimX, py(0f), dimX, py(ys.last()), floor)
        canvas.save()
        canvas.rotate(-90f, dimX - 4 * density, py(ys.last() / 2))
        canvas.drawText("${Labels.metres(ys.last())} m", dimX - 4 * density - label.measureText("0.00 m") / 2, py(ys.last() / 2), label)
        canvas.restore()
        chain.forEachIndexed { k, (i, f) ->
            val paint = if (i == selected) accent else wall
            canvas.drawLine(px(xs[k]), py(ys[k]), px(xs[k + 1]), py(ys[k + 1]), paint)
            canvas.drawCircle(px(xs[k + 1]), py(ys[k + 1]), 3 * density, paint)
            val mx = max(px(xs[k]), px(xs[k + 1])) + 10 * density
            val my = py((ys[k] + ys[k + 1]) / 2) + label.textSize / 3
            canvas.drawText("${f.name} · ${Labels.tilt(context, f.tilt)}", mx, my, if (i == selected) labelSelected else label)
        }
    }
}
